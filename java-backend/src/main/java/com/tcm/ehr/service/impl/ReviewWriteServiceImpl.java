package com.tcm.ehr.service.impl;

import com.tcm.ehr.common.nlp.EntityNormalizer;

import com.tcm.ehr.common.api.Result;


import com.tcm.ehr.common.api.ApiCode;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import com.tcm.ehr.service.IReviewWriteService;
import com.tcm.ehr.common.qc.QcRuleStore;
import com.tcm.ehr.common.api.ConcurrentOperationException;
import com.tcm.ehr.common.api.ForbiddenException;
import com.tcm.ehr.common.api.ResourceNotFoundException;
import com.tcm.ehr.common.qc.QcScorer;
import com.tcm.ehr.common.infra.RecordFilter;
import com.tcm.ehr.common.web.RequestUtils;
import com.tcm.ehr.common.infra.StructuredDataMeta;
import com.tcm.ehr.common.infra.ReviewTaskUtil;
import com.tcm.ehr.domain.dto.ReviewDTO;
import com.tcm.ehr.domain.po.Record;
import com.tcm.ehr.domain.po.ReviewTask;
import com.tcm.ehr.domain.vo.ReviewResultVO;
import com.tcm.ehr.domain.vo.ScoreResultVO;
import com.tcm.ehr.mapper.RecordMapper;
import com.tcm.ehr.mapper.ReviewTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

        /**
         * 复核提交的写库段。
         *
         * 归一与写库分开两处：「ES 归一 + 写库」同处一个 {@code @Transactional} 方法时，
         * 归一要走 ES 网络往返，期间数据库连接一直被占着，ES 一慢连接池就被拖住。
         * 故归一在事务外先做（见 {@link ReviewServiceImpl#review}），本类只承载事务内的读改写。
         *
         * 语义不变：归一失败发生在进入本类之前，异常照旧上抛（ES 不可用 → 503）且零写入；
         * 权限、隔离、防丢更新的读时指纹校验都仍在事务内原位。
         */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReviewWriteServiceImpl implements IReviewWriteService {

    private final RecordMapper recordMapper;
    private final ReviewTaskMapper reviewTaskMapper;
    private final ObjectMapper objectMapper;
    private final QcRuleStore qcRuleStore;

    /** 事务内完成「校验 → 回写结构化数据 → 自动重算 → 任务流转」。 */
    @Transactional(rollbackFor = Exception.class)
    public ReviewResultVO review(String recordId, ReviewDTO dto) {
        Record r = recordMapper.selectById(recordId);
        if (r == null) {
            throw new ResourceNotFoundException(ApiCode.ENTITY_NOT_FOUND, "病历不存在");
        }
        // 1. 设计约束 8：不能复核别组病历。写操作用 ForbiddenException
        if (!RecordFilter.canAccess(r)) {
            throw new ForbiddenException("无权复核该病历");
        }
        // 2. 已隔离（无效）的病历不许复核：复核会用当前数据重算，把「无效」翻回「合格」，
        // 等于一道越权之外的旁路把隔离结论撤销掉。隔离是终态，要改只能重新导入 / 清洗
        if ("无效".equals(r.getGrade())) {
            throw new ForbiddenException("该病历已被隔离（无效），不能复核");
        }

        List<ReviewTask> tasks = reviewTaskMapper.selectList(new QueryWrapper<ReviewTask>()
                .eq("record_id", recordId).eq("is_obsolete", 0).eq("status", "pending"));
        if (tasks.isEmpty()) {
            // 3. 统一抛 ResourceNotFoundException：返回 null 会让 Controller 再造一个错误码，
            // 同一条"资源不存在"就有 1006/2003 两个说法，且 data 为 null
            throw new ResourceNotFoundException(ApiCode.ENTITY_NOT_FOUND, "复核记录不存在或状态已完结");
        }
        ReviewTask task = tasks.get(0);

        // 4. 乐观并发校验：提交带回的读时指纹与服务端当前不一致，
        // 说明在你读取之后有人改过这条病历（复核修正 / 清洗 / 批量解析都会写 structured_data），
        // 此时继续会让本次人工修正悄悄覆盖对方的修改 —— 即登记在案的 lost update。
        // 指纹为空表示调用方不参与校验（兼容旧客户端）；非空必须严格相等。
        if (dto != null && dto.getFingerprint() != null && !dto.getFingerprint().isBlank()) {
            String current = ReviewTaskUtil.fingerprint(r.getStructuredData(), r.getScore(), r.getGrade());
            if (!current.equals(dto.getFingerprint())) {
                throw new ConcurrentOperationException("该病历已被其他人修改或复核，请刷新后重试");
            }
        }

        // 5. 人工修正（可选）：correctedData 已在事务外由 EntityNormalizer 归一
        // （见 ReviewServiceImpl#review），这里只负责序列化与回写。
        if (dto != null && dto.getCorrectedData() != null) {
            Map<String, Object> corrected = dto.getCorrectedData();

            String json;
            try {
                json = objectMapper.writeValueAsString(corrected);
            } catch (JacksonException e) {
                throw new IllegalArgumentException("修正数据格式错误");
            }
            // 6. 打「人工修改」标记（由后端写，前端传不进来 —— 否则这个标记可自报，就失去意义）。
            // 不打这个标记的话：前端 buildCorrected 只组装 9 个实体键、不含 _meta，
            // 写回时 _meta 连同「依据哪一版词典」的溯源信息一起丢失。
            json = StructuredDataMeta.stampManual(objectMapper, json,
                    RequestUtils.currentUsername());
            recordMapper.updateStructuredData(recordId, json);
            r.setStructuredData(json);
        }

        // 7. 自动重算（判定地基仍是规则）
        // 规则必须按当前组织取：用进程内基线 get 会与质控页的 getFor(组织) 分叉，
        // 表现为「同一条病历复核后的分级与质控页不一致」。
        // 「重复」标志从上一次写库的评分结果里读回：恒传 false 等于复核一次就把批量扣掉的
        // 「重复数据」-5 分抹掉（85 分的重复病历一点通过就变 90 分合格）
        ScoreResultVO sr = QcScorer.score(asMap(r.getStructuredData()), r,
                duplicateFromQcResults(r.getQcResults()),
                qcRuleStore.getFor(RequestUtils.currentOrgId()));
        // 7.1 「只保存不裁定」的记录状态：分数照常重算，但任务还没结案，病历不能算「已完成」。
        // 无条件按分级推导状态的话，保存后 80 分（合格）的记录会写成 status=completed，
        // 而复核任务仍是 pending —— 病历列表说「已复核」、复核队列说「待复核」。
        boolean saveOnly = dto != null && Boolean.TRUE.equals(dto.getSaveOnly())
                && !"无效".equals(sr.getGrade());
        String status;
        if (saveOnly) {
            status = "reviewing";
        } else {
            status = switch (sr.getGrade()) {
                case "合格" -> "completed";
                case "待复核" -> "reviewing";
                default -> "invalid";
            };
        }
        try {
            recordMapper.updateScoreFields(recordId, sr.getScore(), sr.getGrade(), status,
                    objectMapper.writeValueAsString(sr));
        } catch (JacksonException e) {
            throw new IllegalStateException("评分结果写入失败", e);
        }
        // 8. 「有人复核过」与判定结果分开记：只保存/仍待复核也要置位，
        // 否则列表上的「人工复核」标记会漏掉复核员看过但没结案的那批
        recordMapper.markReviewed(recordId);

        // 9. 任务流转：仍待复核 → 保持 pending 并刷新；判为无效 → 与批量路径同一约定作废；否则完成
        ReviewResultVO result = new ReviewResultVO();
        result.setScore(sr.getScore());
        collectIssues(result, sr);
        // 10. 只保存不裁定：「保存修改」必须真的保存，也不能借保存把任务结掉。
        // 「无效」是数据得出的结论而非草稿，这一档照常作废任务（否则会留下
        // 「grade=无效 + 任务 pending」的组合，下一次提交被上面的 403 直接锁死）。
        if (saveOnly) {
            task.setScore(sr.getScore());
            task.setIssueType(issueType(sr));
            reviewTaskMapper.updateById(task);
            result.setStatus("待复核");
            result.setSavedOnly(true);
            log.info("[复核] 病历 {} 已保存修正（{} 分），任务保持待复核", recordId, sr.getScore());
            return result;
        }
        if ("待复核".equals(sr.getGrade())) {
            task.setStatus("pending");
            task.setScore(sr.getScore());
            task.setIssueType(issueType(sr));
            reviewTaskMapper.updateById(task);
            result.setStatus("待复核");
        } else if ("无效".equals(sr.getGrade())) {
            // 11. 判无效时统一写 obsolete/is_obsolete=1：批量路径与复核路径若一处写 completed、
            // 一处写作废，同一个结论两种终态，按任务表统计复核工作量时不可比
            task.setScore(sr.getScore());
            task.setStatus("obsolete");
            task.setIsObsolete(1);
            task.setReviewedBy(RequestUtils.currentUsername());
            task.setCompletedTime(LocalDateTime.now().withNano(0));
            reviewTaskMapper.updateById(task);
            result.setStatus("无效");
        } else {
            task.setStatus("completed");
            task.setScore(sr.getScore());
            task.setReviewedBy(RequestUtils.currentUsername());
            task.setCompletedTime(LocalDateTime.now().withNano(0));
            reviewTaskMapper.updateById(task);
            result.setStatus("已完成");
        }
        log.info("[复核] 病历 {} 复核完成：{}（{} 分）", recordId, result.getStatus(), sr.getScore());
        return result;
    }

    /** 把扣分明细与逻辑冲突展开成对外的 errors。 */
    private void collectIssues(ReviewResultVO result, ScoreResultVO sr) {
        for (ScoreResultVO.Deduction d : sr.getDeductions()) {
            result.getErrors().add(new ReviewResultVO.ErrorItem(d.getType(), d.getReason()));
        }
        for (String c : sr.getLogicConflicts()) {
            result.getErrors().add(new ReviewResultVO.ErrorItem("逻辑冲突", c));
        }
    }

    /** 事务内完成「复核不通过」：原因选填 + 复用清洗隔离语义，不物理删除、不新建状态机。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public ReviewResultVO reject(String recordId, ReviewDTO dto) {
        Record r = recordMapper.selectById(recordId);
        if (r == null) {
            throw new ResourceNotFoundException(ApiCode.ENTITY_NOT_FOUND, "病历不存在");
        }
        if (!RecordFilter.canAccess(r)) {
            throw new ForbiddenException("无权裁定该病历复核不通过");
        }
        if (QcScorer.GRADE_INVALID.equals(r.getGrade()) || "invalid".equals(r.getStatus())) {
            throw new ForbiddenException("该病历已复核不通过（无效），无需重复操作");
        }
        List<ReviewTask> tasks = reviewTaskMapper.selectList(new QueryWrapper<ReviewTask>()
                .eq("record_id", recordId).eq("is_obsolete", 0).eq("status", "pending"));
        if (tasks.isEmpty()) {
            throw new ResourceNotFoundException(ApiCode.ENTITY_NOT_FOUND, "复核记录不存在或状态已完结");
        }
        // 指纹约定与复核提交一致：非空才校验，避免调用方漏传时误伤；非空就必须严格相等。
        if (dto != null && dto.getFingerprint() != null && !dto.getFingerprint().isBlank()) {
            String current = ReviewTaskUtil.fingerprint(r.getStructuredData(), r.getScore(), r.getGrade());
            if (!current.equals(dto.getFingerprint())) {
                throw new ConcurrentOperationException("该病历已被其他人修改或复核，请刷新后重试");
            }
        }

        // 1. 隔离：status/grade 一起置无效，与清洗路径同一列同一取值（保留物理记录与历史分数）
        recordMapper.updateCleanFields(recordId,
                r.getGender(), r.getAge(), r.getPattern(), r.getPrescription(),
                "invalid", QcScorer.GRADE_INVALID);
        // 2. 作废未办结任务：completed_time 记作作废时刻，审计可追溯
        reviewTaskMapper.obsoleteActive(recordId, LocalDateTime.now().withNano(0));
        // 3. 「人工复核」标记：不通过也是人看过并下的结论，列表要能看出来
        recordMapper.markReviewed(recordId);

        ReviewResultVO vo = new ReviewResultVO();
        vo.setStatus("无效");
        vo.setScore(r.getScore() == null ? 0 : r.getScore());
        String reason = dto == null || dto.getComment() == null ? "" : dto.getComment().trim();
        log.info("[复核不通过] 病历 {} 已按无效隔离，复核任务作废，原因：{}", recordId, reason);
        return vo;
    }

    /** 由评分结果推出问题类型 */
    private String issueType(ScoreResultVO vo) {
        // 1. 从重到轻取第一项：逻辑冲突 > 缺失字段 > 评分不达标
        if (!vo.getLogicConflicts().isEmpty()) {
            return "逻辑冲突";
        }
        if (vo.getDeductions().stream().anyMatch(d -> "核心字段缺失".equals(d.getType()))) {
            return "缺失字段";
        }
        return "评分不达标";
    }

    /** 复核重算用的「重复」标志：从上一次写入数据库的评分结果里读回。 */
    private boolean duplicateFromQcResults(String qcResults) {
        if (qcResults == null || qcResults.isBlank()) {
            return false;
        }
        try {
            ScoreResultVO prev = objectMapper.readValue(qcResults, ScoreResultVO.class);
            return prev.getDeductions() != null && prev.getDeductions().stream()
                    .anyMatch(d -> "重复数据".equals(d.getType()));
        } catch (Exception e) {
            log.warn("[复核] qc_results 解析失败，重复标志按 false 处理：{}", e.getMessage());
            return false;
        }
    }

    /** 解析结构化数据；空或坏 JSON 返回空 map（复核时按"未结构化"继续，不中断） */
    private Map<String, Object> asMap(String json) {
        // 1. 空值给 null
        if (json == null || json.isBlank()) {
            return null;
        }
        // 2. 坏 JSON 也给 null：复核要能继续走完，不能因为一条脏数据卡住复核员。
        // 但必须留痕：null 在下游表示「没有结构化数据」，
        // 与「数据坏了」混淆会让脏数据一直不被发现
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (JacksonException e) {
            log.warn("[复核] structured_data 解析失败，按「无结构化数据」处理：{}", e.getOriginalMessage());
            return null;
        }
    }
}

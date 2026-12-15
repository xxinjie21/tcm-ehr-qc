package com.tcm.ehr.service.impl;

import com.tcm.ehr.common.infra.StatsCache;

import com.tcm.ehr.common.api.Result;


import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import com.tcm.ehr.common.qc.QcRuleSet;
import com.tcm.ehr.common.qc.QcRuleStore;
import com.tcm.ehr.common.qc.LogicChecker;
import com.tcm.ehr.common.qc.QcScorer;
import com.tcm.ehr.common.infra.RecordFilter;
import com.tcm.ehr.common.infra.RecordKeyset;
import com.tcm.ehr.common.infra.RecordUtil;
import com.tcm.ehr.common.web.RequestUtils;
import com.tcm.ehr.domain.dto.QcScoreDTO;
import com.tcm.ehr.domain.dto.FiltersDTO;
import com.tcm.ehr.domain.po.Record;
import com.tcm.ehr.domain.vo.DeductionStatsVO;
import com.tcm.ehr.domain.vo.QcBatchResultVO;
import com.tcm.ehr.domain.vo.QcRulesVO;
import com.tcm.ehr.domain.vo.ScoreResultVO;
import com.tcm.ehr.mapper.RecordMapper;
import com.tcm.ehr.mapper.ReviewTaskMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.tcm.ehr.common.qc.QcRuleDescriber;
import com.tcm.ehr.service.IQcService;
import java.time.Duration;

        /**
         * 质控服务实现。
         *
         * - 判定地基 = 规则引擎（QcScorer + LogicChecker），规则来自 {@link QcRuleStore}；
         * - 批量重算：不在本类的请求线程里跑，改由 QcBatchServiceImpl
         * 以 qc_task 表 + 固定并发 1 的 worker 执行；本类只保留单条处理
         * {@link #processOne}，分页取数、进度写入数据库、取消与防重都在那边。
         * - review_tasks 重复执行不会产生重复记录（查询过滤 is_obsolete=0）。
         */
@Slf4j
@Service
@RequiredArgsConstructor
public class QcServiceImpl extends ServiceImpl<RecordMapper, Record> implements IQcService {

    private static final int BATCH_PAGE_SIZE = 1000;
    /** 复核时限：N 个工作日（跳周末）。DDL 注释、seed 脚本与设计文档都写 7 个工作日 */
    private static final int REVIEW_DEADLINE_WORKDAYS = 7;
    /**
     * 扣分聚合的扫描上限：40000。触顶时置 truncated 标记：这是「真的超过上限」，
     * 而不是把前 3000 条当成全部。
     */
    private static final int MAX_SCAN_RECORDS = 40000;
    /** 回退子集的分批回查大小：只对「库内没有 qc_results」的记录做，故通常很小 */
    private static final int FALLBACK_CHUNK = 500;

    private final ReviewTaskMapper reviewTaskMapper;
    private final ObjectMapper objectMapper;
    private final QcRuleStore ruleStore;
    /** 扣分统计缓存（性能审查：进质控页即全库扫描，导入后未重算时退化到 4.9s） */
    private final StatsCache statsCache;

    /** 扣分统计缓存基准 TTL：60 ± 10s（数据仅质控重算 / 导入后变化） */
    private static final Duration DEDUCTION_TTL = Duration.ofSeconds(60);

    // ------------------------------------------------------------------ 评分

    /** 单条评分，只读（不写回 records，也不生成复核任务）。 */
    @Override
    public ScoreResultVO score(QcScoreDTO dto) {
        // 1. 载入原始病历
        Record raw = loadRaw(dto == null ? null : dto.getRecordId());
        // 2. 取请求内联的结构化数据
        // 两者都缺 → 参数错误，不落到空评分
        if (raw == null) {
            // 3. 文案只说用户看得懂的事：直接抛字段名 structuredData / recordId 时，
            // 这两个 key 只会出现在接口契约里，界面用户无从对应
            throw new IllegalArgumentException("请提供病历标识，或直接提交已抽取的结构化数据（两者至少给一项）");
        }
        // 4. 组装数据并评分（只读：不写回 records，也不生成复核任务）
        // 优先用请求内联的 structuredData —— 复核页「复核后预估」走的就是这条路，
        // 把「医生改完的字段」交给服务端按同一套规则算，前端不再自己加减分。
        // 内联为空时回落到库里那份，与原行为一致。
        Map<String, Object> data = asMap(dto.getStructuredData(), raw == null ? null : raw.getStructuredData());
        return QcScorer.score(data, raw, false, ruleStore.getFor(RequestUtils.currentOrgId()));
    }

    /** 处理单条：现算评分 → 回写 records → 重复执行也不会重复建复核任务 → 计入分级统计。 */
    @Transactional(rollbackFor = Exception.class)
    public void processOne(Record r, QcBatchResultVO result, Set<String> seenHash, QcRuleSet rules) throws Exception {
        // 1. 批内按 21 字段文本哈希判重（与导入去重、清洗去重同约定）
        String hash = RecordUtil.textHash(r);
        boolean duplicate = !seenHash.add(hash);

        // 2. 现算评分：读当前规则集，规则改完重算即生效
        Map<String, Object> data = asMap(null, r.getStructuredData());
        ScoreResultVO vo = QcScorer.score(data, r, duplicate, rules);

        // 3. 回写评分字段与 qc_results（暂存可溯源）
        String status = switch (vo.getGrade()) {
            case QcScorer.GRADE_QUALIFIED -> "completed";
            case QcScorer.GRADE_PENDING -> "reviewing";
            default -> "invalid";
        };
        baseMapper.updateScoreFields(r.getId(), vo.getScore(), vo.getGrade(), status,
                objectMapper.writeValueAsString(vo));

        // 4. 复核任务重复执行不会产生重复记录维护
        upsertReviewTask(r, vo);

        // 5. 计入分级统计
        switch (vo.getGrade()) {
            case QcScorer.GRADE_QUALIFIED -> result.setQualified(result.getQualified() + 1);
            case QcScorer.GRADE_PENDING -> result.setPendingReview(result.getPendingReview() + 1);
            default -> result.setInvalid(result.getInvalid() + 1);
        }
    }

    /** 复核任务重复执行不会产生重复记录：待复核则新增/更新，否则把该病历未作废的任务置为作废。 */
    private void upsertReviewTask(Record r, ScoreResultVO vo) {
        LocalDateTime now = LocalDateTime.now().withNano(0);
        if (QcScorer.GRADE_PENDING.equals(vo.getGrade())) {
            // 1. 原子 upsert：已有活跃行就刷新，没有就新建。
            // 时限在 Java 侧按「N 个工作日（跳周末）」算好再传：写死在 SQL 里用
            // INTERVAL 7 DAY 是自然日，与 DDL 注释、seed 脚本、设计文档的「7 个工作日」
            // 都不符，addWorkdays 也就成了死代码。
            // 复核任务打组织标记——写入时打标，避免查询期 JOIN（QueryWrapper 不便于 JOIN）
            LocalDateTime deadline = addWorkdays(now, REVIEW_DEADLINE_WORKDAYS);
            reviewTaskMapper.upsertPending(r.getId(), r.getOrgId(), vo.getScore(),
                    issueType(vo), now, deadline);
        } else {
            // 2. 已达标则把未作废任务作废而不是删除，历史复核轨迹要留
            reviewTaskMapper.obsoleteActive(r.getId(), now);
        }
    }

    /** 问题类型取最"重"的一项：逻辑冲突 > 缺失字段 > 评分不达标 */
    private String issueType(ScoreResultVO vo) {
        // 1. 从重到轻取第一项命中：逻辑冲突 > 缺失字段 > 评分不达标
        // 只报一项是因为复核列表要按类型分组，混着报没法分派
        if (!vo.getLogicConflicts().isEmpty()) {
            return "逻辑冲突";
        }
        if (vo.getDeductions().stream().anyMatch(d -> "核心字段缺失".equals(d.getType()))) {
            return "缺失字段";
        }
        return "评分不达标";
    }

    /** 顺延 N 个工作日（跳过周末），用作复核时限 */
    private LocalDateTime addWorkdays(LocalDateTime start, int days) {
        LocalDateTime d = start;
        int added = 0;
        // 1. 逐日推进，只在工作日计数；周末不消耗额度
        while (added < days) {
            d = d.plusDays(1);
            DayOfWeek w = d.getDayOfWeek();
            if (w != DayOfWeek.SATURDAY && w != DayOfWeek.SUNDAY) {
                added++;
            }
        }
        return d.withNano(0);
    }

    // ------------------------------------------------------------------ 规则

    /** 读取当前生效的质控规则，只读。 */
    @Override
    public QcRulesVO rules() {
        return buildRulesVO();
    }

    /** 覆盖当前质控规则，并返回覆盖后的视图。 */
    @Override
    public QcRulesVO updateRules(QcRuleSet rules) {
        ruleStore.updateFor(RequestUtils.currentOrgId(), rules);
        return buildRulesVO();
    }

    /** 恢复内置默认规则，并返回恢复后的视图。 */
    @Override
    public QcRulesVO resetRules() {
        ruleStore.resetFor(RequestUtils.currentOrgId());
        return buildRulesVO();
    }

    /** 组装：规则 + 自然语言描述 + 目录 + 告警（单一来源） */
    private QcRulesVO buildRulesVO() {
        // 1. 规则本体与加载告警直接来自 store，保证前端看到的和评分用的是同一份
        QcRulesVO vo = new QcRulesVO(ruleStore.getFor(RequestUtils.currentOrgId()), ruleStore.warnings());
        // 2. 自然语言描述与字段目录同源生成，规则一改文案跟着改
        vo.setDescriptions(QcRuleDescriber.describe(ruleStore.getFor(RequestUtils.currentOrgId())));
        vo.setCatalogElements(QcRuleDescriber.catalogElements());
        vo.setCatalogFormats(QcRuleDescriber.catalogFormats());
        // 3. 一致性那行的摘要由规则数据拼装下发 —— 前端写死过一次「（证候 → 中药 / 舌象 / 脉象）」，
        // 而规则里没有舌象/脉象，改规则也不改文案
        vo.setConsistencySummary(QcRuleDescriber.consistencySummary(ruleStore.getFor(RequestUtils.currentOrgId())));
        return vo;
    }

    // ------------------------------------------------------------------ 扣分聚合

    /** 扣分聚合统计，只读。 */
    @Override
    public DeductionStatsVO deductionStats(FiltersDTO filters) {
        // 1. 性能审查：本接口每次进质控页都全库扫描；导入后未重算时回退子集=全库、退化到 4.9s。
        // 加 60s 短 TTL 缓存（javadoc 早已点名此手段）；失效用 StatsCache 全局版本段，任一写入即作废。
        return statsCache.getOrLoad("deduction", filters, DEDUCTION_TTL,
                () -> deductionStatsFromDb(filters), DeductionStatsVO.class);
    }

    /** 扣分统计现算主体（不含缓存）。缓存包装见 {@link #deductionStats(FiltersDTO)}。 */
    private DeductionStatsVO deductionStatsFromDb(FiltersDTO filters) {
        // 1. 初始化聚合容器：按类型、按条目、等级分布
        DeductionStatsVO vo = new DeductionStatsVO();
        Map<String, int[]> byType = new LinkedHashMap<>();
        Map<String, int[]> byItem = new LinkedHashMap<>();
        Map<String, Integer> gradeDist = new LinkedHashMap<>();
        // 2. 案例取样容器：维度 → 该维度扣分最高的一条病历
        Map<String, DeductionStatsVO.Sample> bestByType = new LinkedHashMap<>();
        // 2. 慢路径待回查的 id：库内没有可用的 qc_results
        List<String> fallbackIds = new ArrayList<>();
        int scanned = 0;
        int totalPoints = 0;
        // 3. 游标分页扫描：每页 1000 条，最多扫 MAX_SCAN_RECORDS 条。
        // 用 keyset 而不是 offset：offset 每页「ORDER BY ... LIMIT offset,1000」都要重排一次
        // 剩余全表（4 万行 × 41 页，每页 O(全表)），扫完 4 万行 4.9s；游标锚定上一页末条
        // (visit_time, id) 后只做区间扫描（配 idx_records_org_vt_id 后 216ms，约 22 倍）。
        // id 为主键唯一 → (visit_time, id) 严格全序，不漏行不重复。
        // 前提：visit_time 非空（与既有排序/分页约定一致，见 RecordFilter 注释）。
        LocalDateTime cursorVt = null;
        String cursorId = null;
        boolean firstPage = true;
        while (true) {
            // 4. ⚠️ 每页从 RecordFilter.build 重建 wrapper：QueryWrapper.and 是原地追加，
            // 复用同一个实例会在 41 页后把 WHERE 条件累加成 40 多个（逐页越扫越慢、结果还错）。
            // build 已自带 ORDER BY visit_time DESC, id ASC（RecordFilter.java:315）。
            QueryWrapper<Record> pageWrapper = RecordFilter.build(RequestUtils.currentOrgId(), filters);
            // 5. 主扫描只取必要列（见方法注释的「两段式扫描」）。
            // visit_time 必取：下一页的 keyset 锚点就是「本页末条的 visit_time + id」，
            // 不取它 last.getVisitTime 恒为 null，锚点条件退化成 `visit_time < NULL`（恒不成立），
            // 第二页永远查空 —— 结果是只统计了前 1000 份而界面还显示「未截断」。
            pageWrapper.select("id", "grade", "qc_results", "visit_time");
            if (!firstPage) {
                // 6. keyset 条件：取 「上一页末条 (cursorVt, cursorId) 之后」的全序区间，
                // 并用 (visit_time, id) 双键避免「visit_time 相同跳过 / 重复」。
                RecordKeyset.anchorAfter(pageWrapper, cursorVt, cursorId);
            }
            List<Record> records = baseMapper.selectList(pageWrapper.last("LIMIT " + BATCH_PAGE_SIZE));
            if (records.isEmpty()) {
                break;
            }
            for (Record r : records) {
                // 7. 触顶即置截断标记，停止本页剩余累计
                if (scanned >= MAX_SCAN_RECORDS) {
                    vo.setTruncated(true);
                    break;
                }
                // 8. 计入扫描数并累计等级分布（未评分的归入「未评分」）
                scanned++;
                gradeDist.merge(r.getGrade() == null ? "未评分" : r.getGrade(), 1, Integer::sum);
                // 9. 快路径：qc_results 命中即直接聚合，无需任何原始列
                ScoreResultVO sr = readStoredScore(r);
                if (sr != null) {
                    totalPoints += accumulate(sr, byType, byItem);
                    collectSample(r, sr, bestByType);
                } else {
                    // 10. 慢路径：记下 id，等主扫描结束后回查整行再算
                    fallbackIds.add(r.getId());
                }
            }
            if (vo.isTruncated() || records.size() < BATCH_PAGE_SIZE) {
                break;
            }
            // 11. 记下上一页末条作为下一页锚点（取「末条」不是「首条」，且必含 id）
            Record last = records.get(records.size() - 1);
            cursorVt = last.getVisitTime();
            cursorId = last.getId();
            firstPage = false;
        }
        // 12. 慢路径：分批回查整行（含 structured_data 与 19 个原始列）后现算并聚合
        for (int i = 0; i < fallbackIds.size(); i += FALLBACK_CHUNK) {
            List<String> chunk = fallbackIds.subList(i, Math.min(i + FALLBACK_CHUNK, fallbackIds.size()));
            List<Record> full = baseMapper.selectList(new QueryWrapper<Record>().select().in("id", chunk));
            for (Record r : full) {
                ScoreResultVO sr = scoreOf(r);
                if (sr != null && sr.getDeductions() != null) {
                    totalPoints += accumulate(sr, byType, byItem);
                    collectSample(r, sr, bestByType);
                }
            }
        }
        // 13. 组装类型聚合结果
        for (Map.Entry<String, int[]> e : byType.entrySet()) {
            vo.getByType().add(new DeductionStatsVO.ByType(e.getKey(), e.getValue()[0], e.getValue()[1]));
        }
        // 14. 组装条目明细，按分值降序取前 20
        List<DeductionStatsVO.ByItem> items = new ArrayList<>();
        for (Map.Entry<String, int[]> e : byItem.entrySet()) {
            String[] k = e.getKey().split("\\|", 2);
            items.add(new DeductionStatsVO.ByItem(k[0], k.length > 1 ? k[1] : "", e.getValue()[0], e.getValue()[1]));
        }
        items.sort((a, b) -> Integer.compare(b.getPoints(), a.getPoints()));
        vo.setByItem(new ArrayList<>(items.subList(0, Math.min(20, items.size()))));
        // 15. P5.2：明细被截断时告知前端，避免“为什么只看到 20 条”的隔屏疑问
        vo.setItemsTruncated(items.size() > 20);
        // 16. 典型案例：每维度一条，登记号打码后随统计一起下发
        vo.setSamples(withMaskedRegistrationNo(bestByType.values()));
        // 16. 回填扫描条数、总分与等级分布
        vo.setScanned(scanned);
        // 17. 范围内总数：与扫描同一筛选约定，只做一次 count（不走 ORDER BY），
        // 供界面写「扫描 1000 份（占 2.9%）」，避免和列表「共 34182 条」并列时被读成打架
        long rangeTotal = baseMapper.selectCount(RecordFilter.build(RequestUtils.currentOrgId(), filters));
        vo.setRangeTotal(rangeTotal);;
        vo.setTotalPoints(totalPoints);
        vo.setGradeDist(gradeDist);
        // 17. 复核闭环：整改后是否真的变好，由「已复核病历的达标率与均分」给出
        vo.setClosure(closureOf(filters));
        return vo;
    }

    /**
     * 每维度留一条扣分最高的病历，作为该维度的代表案例。
     *
     * <p>比较的是单条明细的分值，不是整份病历的总扣分：案例要说明「这一类的错有多重」，
     * 拿总分会被其他维度的扣分带偏。</p>
     */
    private void collectSample(Record r, ScoreResultVO sr,
                               Map<String, DeductionStatsVO.Sample> best) {
        if (sr.getDeductions() == null) {
            return;
        }
        // 1. 逐条比较：同维度内只留分更高的那条，分相同保留先扫到的（顺序稳定）
        for (ScoreResultVO.Deduction d : sr.getDeductions()) {
            DeductionStatsVO.Sample cur = best.get(d.getType());
            if (cur != null && d.getPoints() <= cur.getPoints()) {
                continue;
            }
            DeductionStatsVO.Sample s = new DeductionStatsVO.Sample();
            s.setType(d.getType());
            s.setItem(d.getItem());
            s.setPoints(d.getPoints());
            s.setReason(d.getReason());
            s.setRecordId(r.getId());
            s.setGrade(sr.getGrade());
            best.put(d.getType(), s);
        }
    }

    /** 案例补登记号：一次小查询取回，打码后下发，不把完整编号摊在统计页。 */
    private List<DeductionStatsVO.Sample> withMaskedRegistrationNo(
            Collection<DeductionStatsVO.Sample> samples) {
        List<DeductionStatsVO.Sample> out = new ArrayList<>(samples);
        if (out.isEmpty()) {
            return out;
        }
        // 1. 只取 id 与登记号两列：案例最多几条，读完整行没有意义
        List<String> ids = new ArrayList<>();
        for (DeductionStatsVO.Sample s : out) {
            ids.add(s.getRecordId());
        }
        Map<String, String> noById = new HashMap<>();
        for (Record r : baseMapper.selectList(new QueryWrapper<Record>()
                .select("id", "registration_no").in("id", ids))) {
            noById.put(r.getId(), r.getRegistrationNo());
        }
        // 2. 打码后按扣分降序排，界面从上到下就是「错得最重的排最前」
        for (DeductionStatsVO.Sample s : out) {
            s.setRegistrationNo(maskRegistrationNo(noById.get(s.getRecordId())));
        }
        out.sort((a, b) -> Integer.compare(b.getPoints(), a.getPoints()));
        return out;
    }

    /** 登记号打码：保留前 4 位与后 4 位，中间固定 ****。 */
    private String maskRegistrationNo(String no) {
        if (no == null || no.isBlank()) {
            return "";
        }
        String v = no.trim();
        // 太短的编号打码后几乎没有信息量，整段隐去
        if (v.length() <= 8) {
            return "****";
        }
        return v.substring(0, 4) + "****" + v.substring(v.length() - 4);
    }

    /** 复核闭环：本范围内已复核病历的达标率与均分。 */
    private DeductionStatsVO.Closure closureOf(FiltersDTO filters) {
        DeductionStatsVO.Closure c = new DeductionStatsVO.Closure();
        // 1. 已复核份数与其中达标份数：两次 count，不载入任何行
        QueryWrapper<Record> reviewed = RecordFilter.build(RequestUtils.currentOrgId(), filters);
        reviewed.eq("reviewed", 1);
        c.setReviewed(baseMapper.selectCount(reviewed));
        QueryWrapper<Record> qualified = RecordFilter.build(RequestUtils.currentOrgId(), filters);
        qualified.eq("reviewed", 1).eq("grade", QcScorer.GRADE_QUALIFIED);
        c.setQualified(baseMapper.selectCount(qualified));
        // 2. 达标率：没有复核样本时给 0，界面据此隐藏百分比而不是显示 0%
        c.setRate(c.getReviewed() == 0 ? 0
                : (int) Math.round(c.getQualified() * 100.0 / c.getReviewed()));
        // 3. 均分对比：已复核病历 vs 本范围，说明整改后的水位
        c.setAvgReviewed(avgScore(filters, true));
        c.setAvgRange(avgScore(filters, false));
        return c;
    }

    /** 平均分；reviewedOnly=true 时只算已人工复核的病历。 */
    private int avgScore(FiltersDTO filters, boolean reviewedOnly) {
        QueryWrapper<Record> w = RecordFilter.build(RequestUtils.currentOrgId(), filters);
        if (reviewedOnly) {
            w.eq("reviewed", 1);
        }
        w.select("ROUND(AVG(score))");
        List<Object> v = baseMapper.selectObjs(w);
        // 无数据时 AVG 返回 null；未评分的行 score 为 NULL，AVG 会自动跳过
        return v.isEmpty() || v.get(0) == null ? 0 : ((Number) v.get(0)).intValue();
    }

    /** 按「类型」与「类型|条目」两级累计扣分次数与分值。 */
    private int accumulate(ScoreResultVO sr, Map<String, int[]> byType, Map<String, int[]> byItem) {
        int points = 0;
        for (ScoreResultVO.Deduction d : sr.getDeductions()) {
            points += d.getPoints();
            int[] a = byType.computeIfAbsent(d.getType(), k -> new int[2]);
            a[0]++;
            a[1] += d.getPoints();
            int[] b = byItem.computeIfAbsent(d.getType() + "|" + d.getItem(), k -> new int[2]);
            b[0]++;
            b[1] += d.getPoints();
        }
        return points;
    }

    /** 快路径：只读库内已存的 qc_results；没有或解析失败返回 {@code null}（交慢路径现算）。 */
    private ScoreResultVO readStoredScore(Record r) {
        if (r.getQcResults() == null || r.getQcResults().isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(r.getQcResults(), ScoreResultVO.class);
        } catch (Exception e) {
            // 1. 写入数据库格式异常则退回现算（走慢路径）；不抛是因为单条脏数据不该中断整批重算，
            // 但必须留痕：否则「脏数据有多少」在日志里完全不可见
            log.warn("[质控] 病历 {} 的 qc_results 解析失败，退回现算：{}", r.getId(), e.getMessage());
            return null;
        }
    }

    /** 取该病历的评分结果：优先读 qc_results，缺失则按当前规则现算（需整行 Record） */
    private ScoreResultVO scoreOf(Record r) {
        // 1. 优先读库内已存评分：历史统计要与当初的判定一致，不能按新规则重算
        ScoreResultVO stored = readStoredScore(r);
        if (stored != null) {
            return stored;
        }
        // 2. 没有存值就按当前规则现算；算不出来返回 null，由调用侧跳过这一条
        try {
            return QcScorer.score(asMap(null, r.getStructuredData()), r, false, ruleStore.getFor(RequestUtils.currentOrgId()));
        } catch (Exception e) {
            // 3. 现算失败：调用侧把该条当「算不出来」跳过。不抛，但必须留痕 ——
            // 悄悄 return null 会让「评分缺失」与「确实算不出」在上层完全无法区分
            log.warn("[质控] 病历 {} 现算评分失败，该条将不计分：{}", r.getId(), e.getMessage());
            return null;
        }
    }

    // ------------------------------------------------------------------ 辅助

    /** 按 ID 取病历；ID 为空返回 null（由上层转 400/404）。 */
    private Record loadRaw(String recordId) {
        if (recordId == null || recordId.isBlank()) {
            return null;
        }
        Record r = baseMapper.selectById(recordId);
        return RecordFilter.canAccess(r) ? r : null;
    }

    /** 结构化数据：优先用入参对象，否则解析 JSON；空/坏数据返回 null 交由评分按"未结构化"处理 */
    private Map<String, Object> asMap(Object inline, String json) {
        // 1. 入参对象优先，JSON 文本后备
        Object src = inline != null ? inline : json;
        if (src == null) {
            return null;
        }
        try {
            // 2. 文本走 JSON 解析，对象走类型转换
            if (src instanceof String s) {
                return s.isBlank() ? null : objectMapper.readValue(s, new TypeReference<Map<String, Object>>() {
                });
            }
            return objectMapper.convertValue(src, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception e) {
            // 3. 解析失败返回 null，由评分按「未结构化」处理（会扣分），必须留痕：
            // 否则「病历没结构化」与「JSON 坏了」两种原因在结果里看不出区别
            log.warn("[质控] 结构化数据解析失败，按「未结构化」计分：{}", e.getMessage());
            return null;
        }
    }

    /** 按字段名取原始列值（空白视作无值），字段名由规则集配置 */
    private String rawValue(Record r, String field) {
        // 1. 取值与空白约定都在 RecordUtil.column 一处：质控与打分两条路径共用同一份 switch，
        // 免得各自的 case 集合不同 —— 少一个 case 时规则引用该字段会悄悄返回 null，
        // 看上去像"病历没填"。
        return RecordUtil.column(r, field);
    }
}

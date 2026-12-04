package com.tcm.ehr.service.impl;

import com.tcm.ehr.common.utils.excel.ExcelSheetImporter;
import com.tcm.ehr.common.utils.excel.ExcelHeaderFields;
import com.tcm.ehr.common.utils.excel.ExcelCellParser;
import com.tcm.ehr.common.cache.StatsCacheInvalidator;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import tools.jackson.databind.ObjectMapper;
import com.tcm.ehr.common.utils.TextUtil;
import com.tcm.ehr.common.exception.ForbiddenException;
import com.tcm.ehr.common.utils.DistLock;
import com.tcm.ehr.common.utils.RecordFilter;
import com.tcm.ehr.common.utils.RecordUtil;
import com.tcm.ehr.common.utils.ReviewTaskUtil;
import com.tcm.ehr.common.utils.RequestUtils;
import com.tcm.ehr.common.utils.StructuredDataMeta;
import com.tcm.ehr.domain.dto.CreateRecordDTO;
import com.tcm.ehr.domain.dto.DeleteRecordsDTO;
import com.tcm.ehr.domain.dto.FiltersDTO;
import com.tcm.ehr.domain.dto.SearchDTO;
import com.tcm.ehr.domain.po.Record;
import com.tcm.ehr.domain.vo.CreateRecordVO;
import com.tcm.ehr.domain.vo.DeleteRecordsVO;
import com.tcm.ehr.domain.vo.ImportPreviewVO;
import com.tcm.ehr.domain.vo.ImportSummaryVO;
import com.tcm.ehr.domain.vo.ImportTaskVO;
import com.tcm.ehr.domain.vo.RawRecordVO;
import com.tcm.ehr.domain.vo.SearchVO;
import com.tcm.ehr.mapper.RecordMapper;
import com.tcm.ehr.service.IRecordService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.stereotype.Service;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 病历数据服务实现：Excel 批量导入 + 单条新增。
 *
 * - 解析：POI {@link WorkbookFactory}（兼容 .xlsx / .xls）；表头中文名 → 21 字段；
 * - 去重：复用 {@link RecordUtil#textHash}（21 字段固定顺序 MD5），与数据清洗同口径；
 *     并写入 text_hash 列，DB 侧 uk_records_org_text_hash 兜底并发重复；
 * - 导入同步执行：接口返回即本轮完成，status 直接为「已完成」。
 *
 * 进度查询已删除：原「内存 Map 记 taskId + 查进度」的那套状态存储与
 * {@code GET /api/records/import/{taskId}/status} 端点已在 P5.11 移除（导入是同步的，
 * 内存进度表没有任何读取方）。进度由前端按文件逐个统计，不再向服务端要状态。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RecordServiceImpl extends ServiceImpl<RecordMapper, Record> implements IRecordService {

    private final ObjectMapper objectMapper;
    private final com.tcm.ehr.service.INlpBatchService nlpBatchService;
    private final com.tcm.ehr.mapper.ReviewTaskMapper reviewTaskMapper;
    /** 写回结构化数据时打词典版本戳（与解析链路同口径，保证可追溯） */
    private final com.tcm.ehr.service.IDictionaryTermStore termStore;

    /** 原始 21 字段：修改接口允许改的就是这一组；其余键（orgId / score / grade …）提交即 400 */
    private static final Set<String> ORIGINAL_FIELDS = Set.of(
            "registrationNo", "outpatientNo", "gender", "age", "visitCount",
            "westernDiagnosis", "tcmDiagnosis", "presentIllness", "chiefComplaint", "selfReport",
            "inspection", "pulse", "tongue", "physicalExam", "pattern", "prescription",
            "followUp", "treatmentEffect", "department", "doctorId", "visitTime");
    private static final int MAX_FILES = 20;

    /** 单个文本字段的修改上限（列是 TEXT，64KB；留足多字节字符的余量） */
    private static final int MAX_TEXT_LEN = 20000;

    /**
     * 年龄允许的写法：纯数字、纯「岁」、「岁+月」、「月」。
     *
     * <p>库里两种写法并存——纯数字 500 条（新建/导入规整过的），
     * 「32岁1月」这类 HIS 原文写法 3.3 万条。只认数字时，那 3.3 万条病历
     * 连改一个错字都保存不了（报「年龄需为 0~150 的数值」）。</p>
     */
    private static final java.util.regex.Pattern AGE_PATTERN =
            java.util.regex.Pattern.compile("^(\\d{1,3}(?:\\.\\d+)?)(?:岁(?:\\d{1,2}月)?|月)?$");

    /** 有列宽限制的短字段（与 database-init.sql 的 VARCHAR 宽度一致） */
    private static final Map<String, Integer> TEXT_LIMITS = Map.of(
            "registrationNo", 50, "outpatientNo", 50, "gender", 10, "age", 20,
            "department", 50, "doctorId", 50);

    /** 字段标识 → 中文名（复用导入表头的唯一映射，避免再维护一份标签表） */
    private static final Map<String, String> FIELD_LABELS = ExcelHeaderFields.MAP.entrySet().stream()
            .collect(java.util.stream.Collectors.toMap(Map.Entry::getValue, Map.Entry::getKey, (a, b) -> a));

    /** 接诊时间可接受的输入格式（前端 datetime 控件给的是 ISO，兼容手填的空格写法） */
    private static final DateTimeFormatter[] TIME_FORMATS = {
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    };

    /** 21 列表头中文名 → 字段标识 已随批次 13 · 13.3 搬到 {@link ExcelHeaderFields} */

    
    

    /**
     * Excel 批量导入病历（同步执行，返回即本轮完成）。
     *
     * 逐文件校验扩展名、大小（≤50MB）与必需列「登记号」「接诊时间」，逐行映射为 21 字段；
     * 缺列、解析失败、门诊号为空的行计入失败明细，不影响其余行。去重先按登记号预取库内病历哈希、
     * 再与本批内哈希比对（与数据清洗同口径的 21 字段文本哈希），命中的按重复记失败。落库走
     * saveBatch 一次批量插入。导入是同步的，
     * autoExtract 且有成功记录时，另行提交后台 NLP 批解析任务，导入本身不阻塞等待。
     *
     * @param files 上传的 Excel 文件数组（最多 20 个）
     * @param autoExtract 是否在导入后自动提交结构化解析任务
     * @return 任务 ID、导入摘要（总数 / 成功 / 失败明细）与自动解析任务 ID（未提交为 null）
     * @throws IllegalArgumentException 未上传文件或文件数超过上限时抛出
     */
    @Override
    public ImportTaskVO importRecords(MultipartFile[] files, boolean autoExtract) {
        // 1. 入参校验：至少一个文件，且不超过单次上限
        if (files == null || files.length == 0) {
            throw new IllegalArgumentException("请上传至少一个文件");
        }
        if (files.length > MAX_FILES) {
            throw new IllegalArgumentException("单次最多上传 " + MAX_FILES + " 个文件");
        }

        // 2. 任务 ID：仅作本次请求的回执标识（P5.11：导入是同步的，不再维护内存进度表）
        String taskId = UUID.randomUUID().toString();

        // 3. 初始化导入摘要与批内去重容器
        ImportSummaryVO summary = new ImportSummaryVO();
        List<Record> toInsert = new ArrayList<>();
        Map<String, String> regNoSource = new HashMap<>();

        // 4. 预取本批登记号对应的库内病历哈希，用于跨批去重（不必全表扫描）
        Set<String> batchRegNos = new HashSet<>();

        List<Object[]> parsedRows = new ArrayList<>(); // [Record, filename]

        // 4. 逐文件处理（P3.4：单文件解析抽到 parseFile）
        for (MultipartFile file : files) {
            ExcelSheetImporter.importFile(file, summary, parsedRows, batchRegNos);
        }

        // 5. 库内已存在哈希（按登记号预筛，避免全表扫描）
        Set<String> existingHash = existingHashFor(batchRegNos);

        // 6. 逐行去重并收进待插入列表（P3.4 拆出 dedupeAndCollect）
        dedupeAndCollect(parsedRows, existingHash, summary, toInsert);

        // 7. 批量落库并回填成功数（P3.4 拆出 insertRecords）
        insertRecords(summary, toInsert);

        // 9. 导入后自动结构化解析（用户开关，默认关）：投后台批任务，导入本身不阻塞
        String autoTaskId = null;
        if (autoExtract && !toInsert.isEmpty()) {
            try {
                var task = nlpBatchService.submitIds(
                        toInsert.stream().map(Record::getId).toList(), RequestUtils.currentUsername());
                autoTaskId = task == null ? null : task.getId();
            } catch (Exception e) {
                log.warn("[病历导入] 自动解析未提交：{}", e.getMessage());
            }
        }

        // 8. 回填任务状态、摘要与返回体
        ImportTaskVO vo = new ImportTaskVO();
        vo.setTaskId(taskId);
        vo.setSummary(summary);
        vo.setAutoExtractTaskId(autoTaskId);
        log.info("[病历导入] task={} 文件={} 行={} 成功={} 失败={}",
                taskId, files.length, summary.getTotal(), summary.getSuccess(), summary.getFailed());
        // 11. 导入写了 structured_data / pattern 等 → 统计词频已过期，主动失效（B1）
        if (summary.getSuccess() > 0) {
            StatsCacheInvalidator.invalidateStats();
        }
        return vo;
    }

    /** 逐行去重（库内哈希 + 批内哈希双查）后收进待插入列表；重复记失败明细（P3.4 从 importRecords 抽出） */
    private void dedupeAndCollect(List<Object[]> parsedRows, Set<String> existingHash,
                                  ImportSummaryVO summary, List<Record> toInsert) {
        Set<String> seenHash = new HashSet<>();
        for (Object[] item : parsedRows) {
            Record r = (Record) item[0];
            String filename = (String) item[1];
            String hash = RecordUtil.textHash(r);
            if (existingHash.contains(hash) || !seenHash.add(hash)) {
                summary.setFailed(summary.getFailed() + 1);
                summary.getFailures().add(new ImportSummaryVO.Failure(filename,
                        "重复病历（21 字段完全一致）：登记号 " + r.getRegistrationNo()));
                continue;
            }
            r.setId(UUID.randomUUID().toString());
            // 1. 新建病历入组织（否则是无组织病历，导入者导完自己也看不到）
            r.setOrgId(RequestUtils.currentOrgId());
            // 2. 去重兜底：写 text_hash 让 DB 的 uk_records_org_text_hash 生效。
            // 不写的话该列恒 NULL，唯一键形同虚设（批次 4 随 DDL 一起补的代码路径）
            // P2-2：复用上面那次 textHash。两次调用之间只改了 id / orgId，而 textHash 的 21 个字段
            // （登记号 … 医生ID、就诊次数、接诊时间）**不含 id 与 orgId**，故结果必然相同；
            // 导入 4 万行时这一处就省掉 4 万次 MD5。
            r.setTextHash(hash);
            toInsert.add(r);
        }
    }

    /** 库内已存在哈希（按登记号 + 本组预筛，避免全表扫描）。 */
    private Set<String> existingHashFor(Set<String> batchRegNos) {
        Set<String> existingHash = new HashSet<>();
        if (batchRegNos == null || batchRegNos.isEmpty()) {
            return existingHash;
        }
        // 1. § 6.3 缺点 12：查重必须限定本组。否则组 A 已有登记号 X，组 B 导入同号会被判为重复，
        // 两个组无法使用相同登记号。
        List<Record> existing = baseMapper.selectList(
                new QueryWrapper<Record>()
                        .in("registration_no", batchRegNos)
                        .eq("org_id", RequestUtils.currentOrgId()));
        for (Record r : existing) {
            existingHash.add(RecordUtil.textHash(r));
        }
        return existingHash;
    }

    /**
     * 预演明细最多回多少行。
     *
     * <p>取 200 而不是全量：预演的用途是「让用户看出这批数据有没有问题」，
     * 不是给一个可滚动的全本查看器。4 万行的 JSON 回浏览器既慢又没人看，
     * 真要逐行核对有「病历查询」页。</p>
     */
    private static final int PREVIEW_LIMIT = 200;

    /** 预演表里的接诊时间只要分钟精度，秒没有信息量 */
    private static final DateTimeFormatter PREVIEW_TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    /**
     * 导入预演（只读）。
     *
     * <p>与 {@link #importRecords} 的差别只有一处：算出每一行是「可入库 / 重复 / 失败」之后就返回，
     * 不建实体 ID、不写库、不提交 NLP。解析与查重调用的是同一批方法，所以预演结论对真导入有效。</p>
     */
    @Override
    public ImportPreviewVO previewImport(MultipartFile[] files) {
        // 1. 入参校验与真实导入同口径，避免「预览能过、导入报错」
        if (files == null || files.length == 0) {
            throw new IllegalArgumentException("请上传至少一个文件");
        }
        if (files.length > MAX_FILES) {
            throw new IllegalArgumentException("单次最多上传 " + MAX_FILES + " 个文件");
        }

        // 2. 只跑到解析：行级失败（门诊号为空 / 接诊时间解析不出）照样进 summary 的失败明细
        ImportSummaryVO summary = new ImportSummaryVO();
        List<Object[]> parsedRows = new ArrayList<>();
        Set<String> batchRegNos = new HashSet<>();
        for (MultipartFile file : files) {
            ExcelSheetImporter.importFile(file, summary, parsedRows, batchRegNos);
        }

        // 3. 查重：库内哈希按登记号预筛 + 本批内哈希，与导入时的 dedupeAndCollect 同一套判定
        Set<String> existingHash = existingHashFor(batchRegNos);
        List<ImportPreviewVO.Row> dupRows = new ArrayList<>();
        List<ImportPreviewVO.Row> okRows = new ArrayList<>();
        Set<String> seenHash = new HashSet<>();
        for (Object[] item : parsedRows) {
            Record r = (Record) item[0];
            String hash = RecordUtil.textHash(r);
            ImportPreviewVO.Row row = toPreviewRow((String) item[1], r);
            if (existingHash.contains(hash)) {
                row.setStatus("dup");
                row.setReason("库内已有 21 字段完全一致的病历");
                dupRows.add(row);
            } else if (!seenHash.add(hash)) {
                row.setStatus("dup");
                row.setReason("本批内重复（同一份表里出现两次）");
                dupRows.add(row);
            } else {
                row.setStatus("ok");
                okRows.add(row);
            }
        }

        // 4. 失败行独立成组：文件级失败（空 / 缺列）没有行数据，也照样列出来让用户看见
        List<ImportPreviewVO.Row> invalidRows = new ArrayList<>();
        for (ImportSummaryVO.Failure failure : summary.getFailures()) {
            invalidRows.add(toPreviewRow(failure));
        }

        // 5. 计数与明细：问题行放前面，正常行补齐到上限
        ImportPreviewVO vo = new ImportPreviewVO();
        vo.setFiles(files.length);
        vo.setTotal(summary.getTotal());
        vo.setOk(okRows.size());
        vo.setDup(dupRows.size());
        vo.setInvalid(summary.getFailed());
        List<ImportPreviewVO.Row> rows = new ArrayList<>();
        rows.addAll(invalidRows);
        rows.addAll(dupRows);
        rows.addAll(okRows);
        vo.setTruncated(rows.size() > PREVIEW_LIMIT);
        vo.setRows(new ArrayList<>(rows.subList(0, Math.min(rows.size(), PREVIEW_LIMIT))));
        return vo;
    }

    /** 解析成功的一行 → 预演明细 */
    private ImportPreviewVO.Row toPreviewRow(String filename, Record r) {
        ImportPreviewVO.Row row = new ImportPreviewVO.Row();
        row.setFilename(filename);
        row.setRegistrationNo(r.getRegistrationNo());
        row.setOutpatientNo(r.getOutpatientNo());
        row.setGender(r.getGender());
        row.setAge(r.getAge());
        row.setDepartment(r.getDepartment());
        row.setVisitTime(r.getVisitTime() == null ? null : r.getVisitTime().format(PREVIEW_TIME_FMT));
        return row;
    }

    /**
     * 失败明细 → 预演明细。
     *
     * <p>失败行带的是「字段标识 → 文本」原始值（{@code ExcelSheetImporter#dumpRow}），
     * 这里按同一组标识取前几列，缺的字段留 null 而不是补空串 —— 用户要能一眼看出「这行缺了什么」。</p>
     */
    private ImportPreviewVO.Row toPreviewRow(ImportSummaryVO.Failure failure) {
        ImportPreviewVO.Row row = new ImportPreviewVO.Row();
        row.setFilename(failure.getFilename());
        row.setStatus("invalid");
        row.setReason(failure.getReason());
        Map<String, String> raw = failure.getRow();
        if (raw != null) {
            row.setRegistrationNo(raw.get("registrationNo"));
            row.setOutpatientNo(raw.get("outpatientNo"));
            row.setGender(raw.get("gender"));
            row.setAge(raw.get("age"));
            row.setDepartment(raw.get("department"));
            row.setVisitTime(raw.get("visitTime"));
        }
        return row;
    }

    /**
     * 批量落库并回填成功数。
     *
     * 并发导入同一份文件时，上面的「先查后插」会双双通过，其中一个撞
     * uk_records_org_text_hash —— 整批抛出去会让「已入库的前若干行」与回执对不上
     * （用户看到失败，库里却已有数据）。这里退化为逐行插入：撞键的行计入失败明细，
     * 其余行照常入库，成功数与库内实际新增一致。
     */
    private void insertRecords(ImportSummaryVO summary, List<Record> toInsert) {
        if (toInsert.isEmpty()) {
            return;
        }
        try {
            saveBatch(toInsert);
            summary.setSuccess(toInsert.size());
        } catch (DataIntegrityViolationException e) {
            log.warn("[病历导入] 批量插入撞唯一键，退化为逐行插入并逐行记失败: {}", e.getMessage());
            int inserted = 0;
            for (Record r : toInsert) {
                try {
                    baseMapper.insert(r);
                    inserted++;
                } catch (DataIntegrityViolationException dup) {
                    summary.setFailed(summary.getFailed() + 1);
                    summary.getFailures().add(new ImportSummaryVO.Failure("(并发导入)",
                            "重复病历（撞唯一键）：登记号 " + r.getRegistrationNo()));
                }
            }
            summary.setSuccess(inserted);
        }
    }

    /**
     * 仅重传失败行：把前端（可能已编辑）回传的字段键值表当病历重新入库，复用导入同一套去重 / 插入口径。
     *
     * 失败明细里的 row 就是回传载荷；用户改正后点「重传失败行」即走这里。
     * 永久失败（如仍缺少门诊号 / 日期仍无法解析）会再次计入失败，不会静默丢。
     */
    @Override
    public ImportSummaryVO importRows(List<Map<String, String>> rows) {
        if (rows == null || rows.isEmpty()) {
            throw new IllegalArgumentException("没有需要重传的失败行");
        }
        ImportSummaryVO summary = new ImportSummaryVO();
        List<Record> toInsert = new ArrayList<>();
        List<Object[]> parsedRows = new ArrayList<>(); // [Record, filename]
        Set<String> batchRegNos = new HashSet<>();

        for (Map<String, String> fields : rows) {
            summary.setTotal(summary.getTotal() + 1);
            try {
                Record r = ExcelSheetImporter.fromFields(fields);
                if (TextUtil.isBlank(r.getRegistrationNo())) {
                    throw new IllegalArgumentException("登记号为空");
                }
                if (TextUtil.isBlank(r.getOutpatientNo())) {
                    throw new IllegalArgumentException("门诊号为空");
                }
                ExcelSheetImporter.requireParsedVisitTime(r, fields.get("visitTime"));
                batchRegNos.add(r.getRegistrationNo());
                parsedRows.add(new Object[]{r, "(重传)"});
            } catch (Exception e) {
                summary.setFailed(summary.getFailed() + 1);
                summary.getFailures().add(new ImportSummaryVO.Failure("(重传)", e.getMessage(), fields));
            }
        }

        Set<String> existingHash = existingHashFor(batchRegNos);
        dedupeAndCollect(parsedRows, existingHash, summary, toInsert);
        insertRecords(summary, toInsert);
        if (summary.getSuccess() > 0) {
            StatsCacheInvalidator.invalidateStats();
        }
        log.info("[病历重传] 行={} 成功={} 失败={}", summary.getTotal(), summary.getSuccess(), summary.getFailed());
        return summary;
    }

    /**
     * 单条新增病历。
     *
     * 仅做「登记号 / 门诊号非空」的必填校验，不做重复校验；主键由服务端生成 UUID，
     * 21 个原始字段原样落库。
     *
     * @param dto 新增请求，登记号与门诊号必填
     * @return 新病历 ID
     * @throws IllegalArgumentException 登记号或门诊号为空时抛出
     */
    @Override
    public CreateRecordVO createRecord(CreateRecordDTO dto) {
        // 1. 必填校验：登记号
        if (dto == null || TextUtil.isBlank(dto.getRegistrationNo())) {
            throw new IllegalArgumentException("请填写登记号");
        }
        // 2. 必填校验：门诊号
        if (TextUtil.isBlank(dto.getOutpatientNo())) {
            throw new IllegalArgumentException("请填写门诊号");
        }
        // 3. 组装病历实体：主键由服务端生成，21 个原始字段原样落库；入本组
        Record r = new Record();
        r.setId(UUID.randomUUID().toString());
        r.setOrgId(RequestUtils.currentOrgId());
        r.setRegistrationNo(dto.getRegistrationNo());
        r.setOutpatientNo(dto.getOutpatientNo());
        // 空串归一成 null：DTO 放行空串只为「未填别报错」，落库仍按「没填」存，不写进一个空字符串
        r.setGender(TextUtil.isBlank(dto.getGender()) ? null : dto.getGender().trim());
        r.setAge(dto.getAge());
        r.setVisitCount(dto.getVisitCount());
        r.setWesternDiagnosis(dto.getWesternDiagnosis());
        r.setTcmDiagnosis(dto.getTcmDiagnosis());
        r.setPresentIllness(dto.getPresentIllness());
        r.setChiefComplaint(dto.getChiefComplaint());
        r.setSelfReport(dto.getSelfReport());
        r.setInspection(dto.getInspection());
        r.setPulse(dto.getPulse());
        r.setTongue(dto.getTongue());
        r.setPhysicalExam(dto.getPhysicalExam());
        r.setPattern(dto.getPattern());
        r.setPrescription(dto.getPrescription());
        r.setFollowUp(dto.getFollowUp());
        r.setTreatmentEffect(dto.getTreatmentEffect());
        r.setDepartment(dto.getDepartment());
        r.setDoctorId(dto.getDoctorId());
        r.setVisitTime(dto.getVisitTime());
        // 3.1 初始状态：新入库的病历还没跑质控。写 pending 而不是留空 ——
        //     status 的取值集是 pending/reviewing/completed/invalid，留空等于第四个「看不见」的值
        r.setStatus("pending");
        // 4. 去重兜底：与导入同口径算 text_hash，让唯一键能拦住重复单条新增
        r.setTextHash(RecordUtil.textHash(r));
        // 5. 落库
        baseMapper.insert(r);

        // 5. 只回传新病历 ID
        CreateRecordVO vo = new CreateRecordVO();
        vo.setId(r.getId());
        // 8. 新增病历后统计词频过期 → 主动失效（B1）
        StatsCacheInvalidator.invalidateStats();
        return vo;
    }

    /**
     * 查询单条原始病历（含结构化数据与质控结果），只读。
     *
     * 先按组织数据域校验：不满足即拒绝而非返回空。
     * 病历不存在时返回 null。
     *
     * @param recordId 病历 ID
     * @return 原始病历视图；不存在时为 null
     * @throws ForbiddenException 访问非本组织病历时抛出
     */
    @Override
    public RawRecordVO getRawRecord(String recordId) {
        // 1. 按 id 取病历，不存在返回 null（由上层转 404）
        Record r = baseMapper.selectById(recordId);
        if (r == null) {
            return null;
        }
        // 2. § 6.3 缺点 4：查后校验组。无组 / 不属于当前组统一归“不存在”（404）：
        // 遏免“存在但看不到”被用作情报（可探测别组病历 ID）
        if (!RecordFilter.canAccess(r)) {
            return null;
        }
        // 2. 组装视图：21 个原始字段 + 结构化数据 + 评分结果
        RawRecordVO vo = new RawRecordVO();
        vo.setId(r.getId());
        vo.setRegistrationNo(r.getRegistrationNo());
        vo.setOutpatientNo(r.getOutpatientNo());
        vo.setGender(r.getGender());
        vo.setAge(r.getAge());
        vo.setVisitCount(r.getVisitCount());
        vo.setWesternDiagnosis(r.getWesternDiagnosis());
        vo.setTcmDiagnosis(r.getTcmDiagnosis());
        vo.setPresentIllness(r.getPresentIllness());
        vo.setChiefComplaint(r.getChiefComplaint());
        vo.setSelfReport(r.getSelfReport());
        vo.setInspection(r.getInspection());
        vo.setPulse(r.getPulse());
        vo.setTongue(r.getTongue());
        vo.setPhysicalExam(r.getPhysicalExam());
        vo.setPattern(r.getPattern());
        vo.setPrescription(r.getPrescription());
        vo.setFollowUp(r.getFollowUp());
        vo.setTreatmentEffect(r.getTreatmentEffect());
        vo.setDepartment(r.getDepartment());
        vo.setDoctorId(r.getDoctorId());
        vo.setVisitTime(r.getVisitTime());
        vo.setStructuredData(r.getStructuredData());
        vo.setScore(r.getScore());
        vo.setGrade(r.getGrade());
        vo.setStatus(r.getStatus());
        // 4. 复核提交的乐观并发校验：读时算指纹，提交时比对（批次 25.15）
        vo.setFingerprint(ReviewTaskUtil.fingerprint(r.getStructuredData(), r.getScore(), r.getGrade()));
        return vo;
    }

    /**
     * 更新病历：结构化数据，或 21 个原始字段里的任意几项（部分更新语义）。
     *
     * 请求体只认两类键：{@code structuredData} 与原始字段名（登记号 / 主诉 / 草药 …）。
     * orgId、score、grade 这类派生或权限字段不在白名单里，提交即 400 —— 免得顺手改掉不该改的列。
     *
     * 原文按「提交了哪几列就 SET 哪几列」写库，并同步重算 text_hash（它参与去重唯一键）。
     * 不做整行回写：解析 / 质控在后台并发跑，整行回写会把人家刚写好的结果盖成旧值。
     *
     * @param recordId 病历 ID
     * @param body     structuredData 与（或）要改的原始字段
     * @throws IllegalArgumentException 病历不存在、含不可写字段、校验不通过或改完与已有病历重复时抛出
     */
    @Transactional(rollbackFor = Exception.class)
    @Override
    public void updateRecord(String recordId, Map<String, Object> body) {
        // 1. 取病历，不存在即拒绝
        Record r = baseMapper.selectById(recordId);
        if (r == null) {
            throw new IllegalArgumentException("病历不存在");
        }
        // 2. § 6.3 缺点 5：不能改别组病历。用 ForbiddenException 而不是 404：
        // 这是写操作，攻击者看到的应是「不许」而不是「不存在」。
        if (!RecordFilter.canAccess(r)) {
            throw new ForbiddenException("无权修改该病历");
        }
        if (body == null || body.isEmpty()) {
            throw new IllegalArgumentException("请提交要修改的内容");
        }
        // 3. 分出「真的变了」的原文列：逐个校验；没变的列既不写库也不刷统计
        Map<String, Object> changed = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : body.entrySet()) {
            String key = entry.getKey();
            if ("structuredData".equals(key)) {
                continue;
            }
            if (!ORIGINAL_FIELDS.contains(key)) {
                throw new IllegalArgumentException("不支持的字段：" + key);
            }
            Object next = normalizeField(key, entry.getValue());
            if (!Objects.equals(currentValue(r, key), next)) {
                changed.put(key, next);
            }
        }
        Object sd = body.get("structuredData");
        // 3.5 人工修正优先（方案 A）：结构化数据一旦被人工复核改过，自动解析结果不得覆盖。
        //     否则解析页点一次「写回结构化数据」，人工修正连同 manuallyEdited 标记一起被冲掉，
        //     后面再「排除人工补过的数据算准确率」也就无从谈起。
        if (sd != null && Boolean.TRUE.equals(r.getManuallyEdited())) {
            throw new IllegalArgumentException("该病历已被人工复核修正，自动解析结果不再覆盖；如需调整请走复核页");
        }
        if (sd == null && changed.isEmpty()) {
            throw new IllegalArgumentException("没有可保存的修改");
        }
        // 4. 原文有改动：先把新值合并进实体（重算 text_hash 用），再只 SET 改动列
        if (!changed.isEmpty()) {
            changed.forEach((k, v) -> setField(r, k, v));
            r.setTextHash(RecordUtil.textHash(r));
            UpdateWrapper<Record> uw = new UpdateWrapper<Record>().eq("id", recordId);
            changed.forEach((k, v) -> uw.set(snakeCase(k), v));
            uw.set("text_hash", r.getTextHash());
            try {
                baseMapper.update(null, uw);
            } catch (DataIntegrityViolationException dup) {
                // 唯一键 uk_records_org_text_hash：改完与同组另一条 21 字段全一致
                throw new IllegalArgumentException("修改后与已有病历完全重复（21 个字段全一致），请核对");
            }
        }
        // 5. 结构化数据：原逻辑不变（打词典版本戳 → 落库）
        if (sd != null) {
            writeStructuredData(recordId, sd);
        }
        // 6. 统计词频过期：提交后再失效，避免并发读按旧数据回填（W2）
        DistLock.afterCommit(StatsCacheInvalidator::invalidateStats);
    }

    /**
     * 写结构化数据：序列化 → 打当前词典版本戳 → 落库。
     *
     * 这条路径是解析页的「写回结构化数据」：内容来自模型抽取 / 规则兜底，是模型产出，
     * 不是人工修正 —— 打 manuallyEdited 会让「评估模型准确率时排除人工补过的数据」
     * 这个唯一用途失真，而且清洗会按方案 A 永久跳过该病历。
     * 人工修改标记只由复核路径（correctedData）写，见 ReviewServiceImpl。
     */
    private void writeStructuredData(String recordId, Object sd) {
        String json;
        try {
            json = objectMapper.writeValueAsString(sd);
        } catch (Exception e) {
            throw new IllegalArgumentException("structuredData 格式错误");
        }
        json = StructuredDataMeta.stamp(objectMapper, json,
                termStore.effectiveDictVersion(RequestUtils.currentOrgId()),
                termStore.effectiveTermCount(RequestUtils.currentOrgId()));
        baseMapper.updateStructuredData(recordId, json);
    }

    /** 取某列的当前值：文本列走 RecordUtil.column（空白视作无值），就诊次数与接诊时间单独取 */
    private static Object currentValue(Record r, String key) {
        return switch (key) {
            case "visitCount" -> r.getVisitCount();
            case "visitTime" -> r.getVisitTime();
            default -> RecordUtil.column(r, key);
        };
    }

    /** 把校验后的值合进实体内存副本：只用于重算 text_hash，落库走第 4 步的按列 SET */
    private static void setField(Record r, String key, Object v) {
        switch (key) {
            case "registrationNo" -> r.setRegistrationNo((String) v);
            case "outpatientNo" -> r.setOutpatientNo((String) v);
            case "gender" -> r.setGender((String) v);
            case "age" -> r.setAge((String) v);
            case "visitCount" -> r.setVisitCount((Integer) v);
            case "westernDiagnosis" -> r.setWesternDiagnosis((String) v);
            case "tcmDiagnosis" -> r.setTcmDiagnosis((String) v);
            case "presentIllness" -> r.setPresentIllness((String) v);
            case "chiefComplaint" -> r.setChiefComplaint((String) v);
            case "selfReport" -> r.setSelfReport((String) v);
            case "inspection" -> r.setInspection((String) v);
            case "pulse" -> r.setPulse((String) v);
            case "tongue" -> r.setTongue((String) v);
            case "physicalExam" -> r.setPhysicalExam((String) v);
            case "pattern" -> r.setPattern((String) v);
            case "prescription" -> r.setPrescription((String) v);
            case "followUp" -> r.setFollowUp((String) v);
            case "treatmentEffect" -> r.setTreatmentEffect((String) v);
            case "department" -> r.setDepartment((String) v);
            case "doctorId" -> r.setDoctorId((String) v);
            case "visitTime" -> r.setVisitTime((LocalDateTime) v);
            default -> { }
        }
    }

    /**
     * 单个原文列的入参校验与规整。
     *
     * 空白一律存 null（与清洗同口径，避免「空串」和「没填」被当成两种状态）；
     * 登记号 / 门诊号是业务主键，不允许清空。
     */
    private static Object normalizeField(String key, Object raw) {
        if ("visitCount".equals(key)) {
            if (raw == null || String.valueOf(raw).isBlank()) {
                return null;
            }
            int n = parseInt(raw, "就诊次数需为不小于 1 的整数");
            if (n < 1) {
                throw new IllegalArgumentException("就诊次数需为不小于 1 的整数");
            }
            return n;
        }
        if ("visitTime".equals(key)) {
            return parseTime(raw);
        }
        String s = raw == null ? null : String.valueOf(raw).trim();
        if (s == null || s.isEmpty()) {
            if ("registrationNo".equals(key) || "outpatientNo".equals(key)) {
                throw new IllegalArgumentException("请填写" + label(key));
            }
            return null;
        }
        if ("gender".equals(key) && !Set.of("男", "女", "未知的性别").contains(s)) {
            throw new IllegalArgumentException("性别只能选「男」「女」或「未知的性别」");
        }
        if ("age".equals(key)) {
            // 既接受数值，也接受 HIS 原文的「32岁」「32岁1月」；界限仍按首个数值 0~150 判
            java.util.regex.Matcher m = AGE_PATTERN.matcher(s);
            if (!m.matches()) {
                throw new IllegalArgumentException("年龄需为 0~150 的数值，或「32岁」「32岁1月」这类写法");
            }
            double d = Double.parseDouble(m.group(1));
            if (d < 0 || d > 150) {
                throw new IllegalArgumentException("年龄需为 0~150 的数值");
            }
        }
        int max = TEXT_LIMITS.getOrDefault(key, MAX_TEXT_LEN);
        if (s.length() > max) {
            throw new IllegalArgumentException(label(key) + "不超过 " + max + " 字");
        }
        return s;
    }

    private static int parseInt(Object raw, String message) {
        try {
            return Integer.parseInt(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(message);
        }
    }

    /** 接诊时间：空 → null；只给日期按当天 00:00:00；其余按登记的几种格式解析 */
    private static LocalDateTime parseTime(Object raw) {
        if (raw == null || String.valueOf(raw).isBlank()) {
            return null;
        }
        String s = String.valueOf(raw).trim();
        if (s.length() == 10) {
            s = s + "T00:00:00";
        }
        for (DateTimeFormatter f : TIME_FORMATS) {
            try {
                return LocalDateTime.parse(s, f);
            } catch (DateTimeParseException ignored) {
                // 换下一种格式再试
            }
        }
        throw new IllegalArgumentException("接诊时间格式不正确，应为 yyyy-MM-dd HH:mm:ss");
    }

    /** 驼峰 → 下划线列名（21 个字段全符合该规则，不必再维护一份列名表） */
    private static String snakeCase(String key) {
        return key.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(Locale.ROOT);
    }

    /** 字段中文名：复用导入表头的唯一映射，避免再维护一份标签表 */
    private static String label(String key) {
        return FIELD_LABELS.getOrDefault(key, key);
    }

    /**
     * 按 id 删除。
     *
     * 事务加在这个 public 方法上，不能加在 private 的 doDelete 上 ——
     * 后者只被同类自调用，注解不经过代理、等于没加
     * （fk_review_record 存在，先删 review_tasks 再删 records，中途失败会留下孤儿状态）。
     */
    @Transactional(rollbackFor = Exception.class)
    @Override
    public DeleteRecordsVO deleteRecords(DeleteRecordsDTO dto) {
        // 1. 批次13 · 13.3：删除逻辑抽到 RecordDeleter（防误删守卫、数据域过滤、分块、外键顺序都在那边）。
        // 事务仍留在本方法上：加在被调用方或私有方法上不经过代理，等于没加。
        DeleteRecordsVO vo = deleter().deleteByIds(dto);
        if (vo.getDeletedCount() > 0) {
            // 2. W2：失效必须落在**事务提交之后**。本方法带 @Transactional，提交前清缓存会让
            // 并发读按「删除前的旧数据」现算并回填，提交后统计就持着已删病历直到 TTL 到期
            // （最长 60s）—— 用户对「删了 4 万条图表数字没变」最敏感。
            // afterCommit 在无活动事务时立即执行，故单测直调路径行为不变。
            com.tcm.ehr.common.utils.DistLock.afterCommit(
                    com.tcm.ehr.common.cache.StatsCacheInvalidator::invalidateStats); // 删除 → 词频过期（B1）
        }
        return vo;
    }

    /**
     * 取删除器。
     *
     * 用继承来的 baseMapper **字段**而不是 {@code getBaseMapper()}：后者在 mapper 为 null 时
     * 自己就抛 MybatisPlusException，而那会让「防误删守卫先于任何 mapper 访问」这条设计失效
     * （守卫用例期望 IllegalArgumentException，实测拿到的是 MybatisPlusException）。读字段不抛异常，
     * 守卫得以在真正需要 mapper 之前先判并拒绝。
     */
    private RecordDeleter deleter() {
        return new RecordDeleter(baseMapper, reviewTaskMapper);
    }

    /**
     * 按当前数据域筛出可访问的病历 id、分块删除、以及「是否有筛选条件」的判定，
     * 都已随批次 13 · 13.3 一起搬到 {@link RecordDeleter}。
     *
     * 保留这两个入口在此类，是因为它们是 IRecordService 的接口方法，
     * 而且事务必须加在这里的 public 方法上（见上）。
     */
    @Transactional(rollbackFor = Exception.class, timeout = 60)
    @Override
    public DeleteRecordsVO deleteByFilter(FiltersDTO filters) {
        // 1. 性能审查 A4：整个游标分批删除在一个事务内（all-or-nothing）。timeout=60s 是防呆：
        // 4 万条删除 + 连带 review_tasks 的单事务，长于 innodb_lock_wait_timeout(默认50s) 就先被
        // 锁等待坑掉；超时只保护「误操作长时间锁表」，不是对条数的限制。
        DeleteRecordsVO vo = deleter().deleteByFilter(filters);
        if (vo.getDeletedCount() > 0) {
            // 2. W2：同上，失效移到事务提交之后
            com.tcm.ehr.common.utils.DistLock.afterCommit(
                    com.tcm.ehr.common.cache.StatsCacheInvalidator::invalidateStats); // 范围删除 → 词频过期（B1）
        }
        return vo;
    }

    /**
     * 分页检索病历列表，只读。
     *
     * 分页参数非法时回退为第 1 页 / 每页 20 条；查询条件统一经 {@link RecordFilter} 组装
     * （先数据域、后用户筛选取交集），不手写 where。列表项摘要取主诉，缺失时依次回退中医诊断、
     * 西医诊断，超过 40 字截断。
     *
     * @param dto 检索请求（分页 + 筛选），可为 null
     * @return 命中总数与当前页列表项
     */
    @Override
    public SearchVO searchRecords(SearchDTO dto) {
        // 1. 分页参数非法时回退为第 1 页 / 每页 20 条
        int page = dto != null && dto.getPage() != null && dto.getPage() > 0 ? dto.getPage() : 1;
        int size = dto != null && dto.getPageSize() != null && dto.getPageSize() > 0 ? dto.getPageSize() : 20;
        // 2. 数据域 → 用户筛选，取交集（统一走 RecordFilter，禁止手写 where）
        QueryWrapper<Record> wrapper = RecordFilter.build(RequestUtils.currentOrgId(), dto);
        // 3. ⚠️ 列投影（性能审查 P1-2）：列表项只消费 id/grade/visitTime/gender/age/score/
        //    summarize 三字段回退链（主诉→中医诊断→西医诊断）/manually_edited（人工标记列），
        //    其余 21 个 TEXT 列 + 2 个 JSON 列不拉进堆（每行省 ~5KB）。
        //    P1-2#2 落地后列表**彻底不再触碰 structured_data**：人工标记改读标量列
        //    （manually_edited 是 STORED 生成列，与 _meta.manuallyEdited 同源）。
        //    列名与 RecordFilter / Record 实体列一致，改动时同步维护 RecordColumnNameGuardTest 的列名守卫。
        wrapper.select("id", "grade", "visit_time", "gender", "age", "score",
                "chief_complaint", "tcm_diagnosis", "western_diagnosis", "manually_edited", "reviewed");
        // 2. 分页查询（条件已含数据域与用户筛选）
        Page<Record> p = baseMapper.selectPage(new Page<>(page, size), wrapper);
        // 3. 组装返回：总数与当前页列表项
        SearchVO vo = new SearchVO();
        vo.setTotal(p.getTotal());
        for (Record r : p.getRecords()) {
            // 6. 人工标记读标量列（性能审查 P1-2#2）：列表不再为读这一个布尔值解析 ~3.7KB JSON
            boolean manual = Boolean.TRUE.equals(r.getManuallyEdited());
            SearchVO.Item item = new SearchVO.Item(r.getId(), summarize(r), r.getGrade(),
                    r.getVisitTime(), r.getGender(), r.getAge(), r.getScore(), manual);
            // 7. 复核标记同样读标量列：复核通过但没改字时，只有这个标记能说明「人看过」
            item.setReviewed(Boolean.TRUE.equals(r.getReviewed()));
            vo.getRecords().add(item);
        }
        return vo;
    }

    /**
     * 只统计筛选范围内的病历总数（与 {@link #searchRecords} 同一 wrapper 口径）。
     *
     * 性能审查 P1-5：原「只取 total」用 {@code pageSize=1} 走 SELECT —— 即便只回 1 行，
     * 后端仍会对 4 万行做一次 filesort/读全表；改成 selectCount 后是纯 COUNT。
     */
    @Override
    public long countMatched(SearchDTO dto) {
        // 1. 数据域 + 用户筛选，统一走 RecordFilter（与 searchRecords 完全相同，禁止手写 where）
        QueryWrapper<Record> wrapper = RecordFilter.build(RequestUtils.currentOrgId(), dto);
        // 2. COUNT 不需要排序键：MySQL 对 `SELECT COUNT(*) ... ORDER BY` 直接忽略排序（聚合只出一行，
        // 不产生 filesort），故这里照用 build 不会多扫；不带 status 的等值条件也无额外代价。
        return baseMapper.selectCount(wrapper);
    }

    private String summarize(Record r) {
        // 1. 主诉优先，缺了依次回退中医诊断、西医诊断
        String s = r.getChiefComplaint();
        if (TextUtil.isBlank(s)) {
            s = r.getTcmDiagnosis();
        }
        if (TextUtil.isBlank(s)) {
            s = r.getWesternDiagnosis();
        }
        if (s == null) {
            return "";
        }
        // 2. 去空白并截到 40 字：列表页只放得下一行
        s = s.trim();
        return s.length() > 40 ? s.substring(0, 40) + "…" : s;
    }

    // ============ 解析辅助 ============


    /**
     * 接诊时间解析、单元格取文本等「Excel 单元格 → 值」的逻辑，已随批次 13 · 13.3
     * 搬到 {@link ExcelCellParser}（它不碰数据库、也不含业务规则，是内聚的一小块）。
     */

}

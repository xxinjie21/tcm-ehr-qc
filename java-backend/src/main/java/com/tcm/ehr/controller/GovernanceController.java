package com.tcm.ehr.controller;

import com.tcm.ehr.common.exception.ApiCode;
import com.tcm.ehr.common.domain.Result;
import com.tcm.ehr.domain.dto.CleanDTO;
import com.tcm.ehr.domain.dto.ExportDTO;
import com.tcm.ehr.domain.dto.NormalizeDTO;
import com.tcm.ehr.service.IGovernanceService;
import com.tcm.ehr.common.utils.OperationLogger;
import com.tcm.ehr.common.utils.RecordFilter;
import com.tcm.ehr.domain.vo.CleanResultVO;
import com.tcm.ehr.domain.vo.CleanTaskVO;
import com.tcm.ehr.service.ICleanBatchService;
import org.springframework.web.bind.annotation.PathVariable;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import jakarta.validation.Valid;
import java.util.Map;

/**
 * 数据清洗：术语标准化、批量清洗、标准数据集导出与预览、清洗状态统计。
 *
 * 清洗只规整与标记，不填充医生未书写的内容，也不删除病历。
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class GovernanceController {

    private final IGovernanceService governanceService;
    private final OperationLogger operationLogger;
    private final ICleanBatchService cleanBatchService;


    /**
     * 把一个术语归一到标准写法。
     *
     * 【权限：登录即可】未命中词典时原样返回；type 非法返回 400 + code=4001。
     *
     * @param dto type=术语类型；term=待归一术语
     * @return standardTerm=标准词（未命中时为原文）；level=命中层级（0=未命中）
     */
    @PostMapping("/governance/normalize")
    public Result<Map<String, Object>> normalize(@Valid @RequestBody NormalizeDTO dto) {
        // 1. 术语必填（错误体下沉：抛 BusinessException 由 GlobalExceptionHandler 统一出口）
        if (dto.term() == null || dto.term().isBlank()) {
            throw new com.tcm.ehr.common.exception.BusinessException(ApiCode.BAD_REQUEST, "请输入术语");
        }
        // 2. 类型必须是词典类之一（与词表单一来源一致）
        if (dto.type() == null || !com.tcm.ehr.common.config.EntityTypes.dictKeys().contains(dto.type())) {
            throw new com.tcm.ehr.common.exception.BusinessException(ApiCode.INVALID_ARGUMENT, "术语类型非法");
        }
        // 3. 归一（未命中时 standardTerm 原样返回、level 为 0）
        var r = governanceService.normalize(dto.type(), dto.term());
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("standardTerm", r.standardTerm());
        data.put("level", r.level());
        return Result.ok(data);
    }

    /**
     * 对指定范围执行清洗。
     *
     * 【权限：登录即可】五步流水线：去重（只标记）→ 字段清理 → 空值规整 → 脏数据隔离 → 术语归一。
     *
     * @param dto recordIds=限定病历集合；filters=范围条件，二选一
     * @return total/deduped/repaired/isolated/normalized=各步处理条数
     */
    @PostMapping("/governance/clean")
    public Result<CleanResultVO> clean(@Valid @RequestBody CleanDTO dto) {
        // 1. 跑清洗流水线 2. 留痕：把操作范围写清，事后才知道动了哪些病历
        CleanResultVO result = governanceService.clean(dto.getRecordIds(), dto.getFilters(),
                Boolean.TRUE.equals(dto.getSkipNormalize()));
        operationLogger.log("数据清洗", RecordFilter.describe(dto == null ? null : dto.getFilters()), "共" + result.getTotal() + "条，去重" + result.getDeduped()
                + "，隔离" + result.getIsolated() + "，归一" + result.getNormalized());
        return Result.ok(result);
    }

    /**
     * 提交数据清洗任务（异步）。
     *
     * 【权限：登录即可】提交即返回任务 ID，进度走 {@code GET /api/governance/clean/batch/{id}}，
     * 取消走 {@code POST /api/governance/clean/batch/{id}/cancel}。
     * 相比同步接口：可看真实进度、可中途停止、关页面不影响执行。
     *
     * {@code skipNormalize=true} 时跳过第 5 步术语归一（最耗时的一步）。
     */
    @PostMapping("/governance/clean/batch")
    public Result<CleanTaskVO> submitCleanBatch(@Valid @RequestBody(required = false) CleanDTO dto) {
        return Result.ok("已提交，后台清洗中", cleanBatchService.submit(dto));
    }

    /**
     * 查清洗任务进度。
     *
     * 【权限：登录即可】只读，不改变任务状态；任务不存在时返回空体而非 404。
     *
     * @param id 清洗任务 ID
     * @return 任务的 done/total/success/failed 与当前状态
     */
    @GetMapping("/governance/clean/batch/{id}")
    public Result<CleanTaskVO> cleanBatchStatus(@PathVariable String id) {
        return Result.ok(cleanBatchService.status(id));
    }

    /** 最近清洗任务列表（按创建时间倒序，最多 20 条） */
    @GetMapping("/governance/clean/batch")
    public Result<java.util.List<CleanTaskVO>> cleanBatchList() {
        return Result.ok(cleanBatchService.list());
    }

    /**
     * 请求取消清洗任务。
     *
     * 【权限：登录即可】只发取消信号，终态由执行方落 —— 见 {@code CleanBatchService#cancel} 的注释。
     */
    @PostMapping("/governance/clean/batch/{id}/cancel")
    public Result<CleanTaskVO> cancelCleanBatch(@PathVariable String id) {
        return Result.ok("已取消", cleanBatchService.cancel(id));
    }

    /**
     * 导出标准数据集。
     *
     * 【权限：登录即可】只导出质控合格且已清洗的病历；范围内无合格数据时返回 400 + code=2001。
     *
     * @param dto format=csv/json；filters=范围条件
     * @return 文件流（带 UTF-8 文件名的附件）
     */
    @PostMapping("/export/dataset")
    public ResponseEntity<byte[]> export(@Valid @RequestBody ExportDTO dto) throws IOException {
        // 1. 取导出件；null = 范围内无合格病历
        IGovernanceService.ExportedFile file = governanceService.export(dto);
        if (file == null) {
            // 2. 被拒也要留痕：谁在什么时候试图导出过
            operationLogger.log("数据集导出", RecordFilter.describe(dto == null ? null : dto.getFilters()),
                    "被拒：筛选范围内无合格病历");
            // 3. 错误体下沉：抛 BusinessException（code=2001 + 400），出口在 GlobalExceptionHandler
            throw new com.tcm.ehr.common.exception.BusinessException(ApiCode.EXPORT_NO_QUALIFIED_RECORD,
                    "质控未通过，禁止导出数据集（筛选范围内无合格病历）");
        }
        // 3. 成功也留痕（对象记文件名）
        operationLogger.log("数据集导出", file.filename(), null);
        // 4. 文件名做 URL 编码：中文名不编码会让部分浏览器存成乱码
        String encoded = URLEncoder.encode(file.filename(), StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded)
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(file.content());
    }

    /**
     * 预览导出结果。
     *
     * 【权限：登录即可】只返回条数与样本，不生成文件。
     *
     * @param dto format=csv/json；filters=范围条件
     * @return total=命中条数；sample=前 10 条样本
     */
    @PostMapping("/export/dataset/preview")
    public Result<Map<String, Object>> preview(@Valid @RequestBody ExportDTO dto) {
        return Result.ok(governanceService.previewDataset(dto));
    }

    /**
     * 查询清洗状态统计。
     *
     * 【权限：登录即可】
     *
     * @return qualified=质控合格数；pendingGovern=待清洗数；governedCount=已清洗数
     */
    @GetMapping("/governance/stats")
    public Result<Map<String, Object>> governanceStats() {
        return Result.ok(governanceService.governanceStats());
    }
}

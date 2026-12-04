package com.tcm.ehr.controller;

import com.tcm.ehr.common.web.GlobalExceptionHandler;
import com.tcm.ehr.common.api.BusinessException;


import com.tcm.ehr.common.api.ApiCode;
import com.tcm.ehr.common.api.Result;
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
         * 清洗只整理与标记，不填充医生未书写的内容，也不删除病历。
         *
         * <pre>
         * 前端页面：清洗与导出 /governance（清洗卡、导出卡）
         * 数据表：records、clean_task、operation_log
         * 接口一览（方法 / 请求 / 路径）：
         *   normalize                     POST   /api/governance/normalize
         *   clean                         POST   /api/governance/clean
         *   submitCleanBatch              POST   /api/governance/clean/batch
         *   cleanBatchStatus              GET    /api/governance/clean/batch/{id}
         *   cleanBatchList                GET    /api/governance/clean/batch
         *   cancelCleanBatch              POST   /api/governance/clean/batch/{id}/cancel
         *   export                        POST   /api/export/dataset
         *   preview                       POST   /api/export/dataset/preview
         *   governanceStats               GET    /api/governance/stats
         * </pre>
         */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class GovernanceController {

    private final IGovernanceService governanceService;
    private final OperationLogger operationLogger;
    private final ICleanBatchService cleanBatchService;


    /** 对一条术语做归一：给出它对应的标准词和依据 */
    @PostMapping("/governance/normalize")
    public Result<Map<String, Object>> normalize(@Valid @RequestBody NormalizeDTO dto) {
        // 1. 术语必填（错误体下沉：抛 BusinessException 由 GlobalExceptionHandler 统一出口）
        if (dto.term() == null || dto.term().isBlank()) {
            throw new com.tcm.ehr.common.api.BusinessException(ApiCode.BAD_REQUEST, "请输入术语");
        }
        // 2. 类型必须是词典类之一（与词表单一来源一致）
        if (dto.type() == null || !com.tcm.ehr.common.entity.EntityTypes.dictKeys().contains(dto.type())) {
            throw new com.tcm.ehr.common.api.BusinessException(ApiCode.INVALID_ARGUMENT, "术语类型非法");
        }
        // 3. 归一（未命中时 standardTerm 原样返回、level 为 0）
        var r = governanceService.normalize(dto.type(), dto.term());
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("standardTerm", r.standardTerm());
        data.put("level", r.level());
        return Result.ok(data);
    }

    /** 清洗选中的病历：统一术语、整理格式 */
    @PostMapping("/governance/clean")
    public Result<CleanResultVO> clean(@Valid @RequestBody CleanDTO dto) {
        // 1. 跑清洗流水线 2. 留痕：把操作范围写清，事后才知道动了哪些病历
        CleanResultVO result = governanceService.clean(dto.getRecordIds(), dto.getFilters(),
                Boolean.TRUE.equals(dto.getSkipNormalize()));
        operationLogger.log("数据清洗", RecordFilter.describe(dto == null ? null : dto.getFilters()), "共" + result.getTotal() + "条，去重" + result.getDeduped()
                + "，隔离" + result.getIsolated() + "，归一" + result.getNormalized());
        return Result.ok(result);
    }

    /** 提交一批清洗任务，后台慢慢跑 */
    @PostMapping("/governance/clean/batch")
    public Result<CleanTaskVO> submitCleanBatch(@Valid @RequestBody(required = false) CleanDTO dto) {
        return Result.ok("已提交，后台清洗中", cleanBatchService.submit(dto));
    }

    /** 查某个清洗任务跑到哪一步了 */
    @GetMapping("/governance/clean/batch/{id}")
    public Result<CleanTaskVO> cleanBatchStatus(@PathVariable String id) {
        return Result.ok(cleanBatchService.status(id));
    }

    /** 列出本组织提交过的清洗任务 */
    @GetMapping("/governance/clean/batch")
    public Result<java.util.List<CleanTaskVO>> cleanBatchList() {
        return Result.ok(cleanBatchService.list());
    }

    /** 取消一个还没跑完的清洗任务 */
    @PostMapping("/governance/clean/batch/{id}/cancel")
    public Result<CleanTaskVO> cancelCleanBatch(@PathVariable String id) {
        return Result.ok("已取消", cleanBatchService.cancel(id));
    }

    /** 把数据集导出成文件给用户下载 */
    @PostMapping("/export/dataset")
    public ResponseEntity<byte[]> export(@Valid @RequestBody ExportDTO dto) throws IOException {
        // 1. 取导出件；null = 范围内无合格病历
        IGovernanceService.ExportedFile file = governanceService.export(dto);
        if (file == null) {
            // 2. 被拒也要留痕：谁在什么时候试图导出过
            operationLogger.log("数据集导出", RecordFilter.describe(dto == null ? null : dto.getFilters()),
                    "被拒：筛选范围内无合格病历");
            // 3. 错误体下沉：抛 BusinessException（code=2001 + 400），出口在 GlobalExceptionHandler
            throw new com.tcm.ehr.common.api.BusinessException(ApiCode.EXPORT_NO_QUALIFIED_RECORD,
                    "质控未通过，禁止导出数据集（筛选范围内无合格病历）");
        }
        // 4. 成功也留痕（对象记文件名）
        operationLogger.log("数据集导出", file.filename(), null);
        // 5. 文件名做 URL 编码：中文名不编码会让部分浏览器存成乱码
        String encoded = URLEncoder.encode(file.filename(), StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded)
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(file.content());
    }

    /** 导出前先看前几条长什么样 */
    @PostMapping("/export/dataset/preview")
    public Result<Map<String, Object>> preview(@Valid @RequestBody ExportDTO dto) {
        return Result.ok(governanceService.previewDataset(dto));
    }

    /** 清洗和导出的总体数字，给页面顶部用 */
    @GetMapping("/governance/stats")
    public Result<Map<String, Object>> governanceStats() {
        return Result.ok(governanceService.governanceStats());
    }
}

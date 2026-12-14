package com.tcm.ehr.controller;

import com.tcm.ehr.common.api.ApiCode;
import org.springframework.web.bind.annotation.RequestMapping;
import com.tcm.ehr.common.api.Result;
import com.tcm.ehr.common.api.BusinessException;
import com.tcm.ehr.common.api.ResourceNotFoundException;
import com.tcm.ehr.common.concurrency.AsyncTaskRegistry;
import com.tcm.ehr.common.concurrency.NlpAsyncTasks;
import com.tcm.ehr.common.infra.OperationLogger;
import com.tcm.ehr.common.nlp.PythonNlpClient;
import com.tcm.ehr.common.infra.RecordFilter;
import com.tcm.ehr.common.web.RequestUtils;
import com.tcm.ehr.domain.dto.NlpBatchDTO;
import jakarta.validation.Valid;
import com.tcm.ehr.domain.dto.NlpExtractDTO;
import com.tcm.ehr.domain.vo.NlpExtractVO;
import com.tcm.ehr.domain.vo.NlpHealthVO;
import com.tcm.ehr.domain.vo.NlpTaskVO;
import com.tcm.ehr.domain.vo.NlpTasksVO;
import com.tcm.ehr.service.INlpBatchService;
import com.tcm.ehr.service.INlpExtractService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;
import com.tcm.ehr.domain.po.NlpTask;

/**
 * NLP 接口：单条文本抽取 + 批量异步解析任务。
 *
 * 抽取转发到 Python 服务（:8001）。上游未启动、模型不可用或 {@code nlp.enabled=false} 时
 * 退回简单处理返回空 8 类并带 unavailableReason，不阻塞主流程。
 *
 * 返回前统一做术语归一：content=标准词、sourceText=归一前原文，命中层级随实体返回；
 * 无词典的类型只保留原文。清洗链路仍保留一次后备补归一，两者重复执行不会产生重复记录不会重复计数。
 *
 * <pre>
 * 前端页面：结构化解析 /nlp-extract（单条抽取 + 批量任务）
 * 数据表：nlp_task、nlp_task_item、records
 * 接口一览（方法 / 请求 / 路径）：
 *   extract                       POST   /api/nlp/extract
 *   submitExtractAsync            POST   /api/nlp/extract/async
 *   extractAsyncResult            GET    /api/nlp/extract/async/{taskId}
 *   health                        GET    /api/nlp/health
 *   submitBatch                   POST   /api/nlp/extract/batch
 *   submitNormalizeOnlyBatch      POST   /api/nlp/extract/batch/normalize-only
 *   batchStatus                   GET    /api/nlp/extract/batch/{id}
 *   cancelBatch                   POST   /api/nlp/extract/batch/{id}/cancel
 *   retryFailed                   POST   /api/nlp/extract/batch/{id}/retry-failed
 *   batchList                     GET    /api/nlp/extract/batch
 * </pre>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/nlp")
public class NlpController {

    private final PythonNlpClient nlpClient;
    /** 抽取 + 降级 + 归一的业务流程在服务里，controller 只做转发 */
    private final INlpExtractService extractService;
    private final INlpBatchService nlpBatchService;
    private final OperationLogger operationLogger;
    private final NlpAsyncTasks nlpAsyncTasks;

    /** 取待抽取文本并判空：空文本回 400，其余情况一律走降级而不是报错 */
    private static String requireText(NlpExtractDTO dto) {
        String text = dto == null ? null : dto.text();
        if (text == null || text.isBlank()) {
            throw new BusinessException(ApiCode.BAD_REQUEST, "请输入待抽取文本");
        }
        return text;
    }

    /** 对一段文本做实体抽取，当场返回结果 */
    @PostMapping("/extract")
    public Result<NlpExtractVO> extract(@Valid @RequestBody NlpExtractDTO dto) {
        return Result.ok(extractService.extract(requireText(dto)));
    }

    /** 提交一个抽取任务，先返回任务号，后台跑 */
    @PostMapping("/extract/async")
    public ResponseEntity<Result<Map<String, String>>> submitExtractAsync(
            @Valid @RequestBody NlpExtractDTO dto) {
        String text = requireText(dto);
        String taskId = nlpAsyncTasks.submit(() -> extractService.extract(text));
        return ResponseEntity.accepted().body(Result.ok(Map.of("taskId", taskId)));
    }

    /** 用任务号查抽取结果 */
    @GetMapping("/extract/async/{taskId}")
    public Result<Map<String, Object>> extractAsyncResult(@PathVariable String taskId) {
        AsyncTaskRegistry.Snapshot<NlpExtractVO> s = nlpAsyncTasks.get(taskId);
        if (s == null) {
            throw new ResourceNotFoundException("任务不存在或已过期");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("state", s.state().name());
        data.put("reply", s.reply());
        data.put("error", s.error());
        return Result.ok(data);
    }

    /** 探一下 NLP 服务是否正常 */
    @GetMapping("/health")
    public Result<NlpHealthVO> health() {
        return Result.ok(nlpClient.probe());
    }

    // ------------------------------------------------------------------ 批量解析（后台队列）

    /** 提交批量抽取任务：按筛选条件把病历一批一批送去抽取 */
    @PostMapping("/extract/batch")
    public Result<NlpTaskVO> submitBatch(@Valid @RequestBody(required = false) NlpBatchDTO dto) {
        // 1. 提交即返回（异步任务）；dto 可空 = 全库范围
        NlpTaskVO vo = nlpBatchService.submit(dto, RequestUtils.currentUsername());
        // 2. 留痕：把操作范围写进日志，便于事后核对这次解析动了哪些病历
        operationLogger.log("批量解析", RecordFilter.describe(dto == null ? null : dto.getFilters()),
                "提交任务，计划 " + vo.getTotal() + " 条");
        return Result.ok("已提交，后台解析中", vo);
    }

    /** 提交只做归一、不重新抽取的批量任务 */
    @PostMapping("/extract/batch/normalize-only")
    public Result<NlpTaskVO> submitNormalizeOnlyBatch(@Valid @RequestBody(required = false) NlpBatchDTO dto) {
        // 1. 强制模式为仅归一（前端无需知道该字段）
        NlpBatchDTO batch = dto == null ? new NlpBatchDTO() : dto;
        batch.setMode(NlpTask.MODE_NORMALIZE_ONLY);
        NlpTaskVO vo = nlpBatchService.submit(batch, RequestUtils.currentUsername());
        // 2. 留痕
        operationLogger.log("批量归一", RecordFilter.describe(batch.getFilters()),
                "提交任务，计划 " + vo.getTotal() + " 条");
        return Result.ok("已提交，后台归一处理中", vo);
    }

    /** 查批量抽取任务跑到哪一步了 */
    @GetMapping("/extract/batch/{id}")
    public Result<NlpTaskVO> batchStatus(@PathVariable String id) {
        // 1. 取任务；2. 不存在回 404（前端轮询时据此停止轮询）
        NlpTaskVO vo = nlpBatchService.get(id);
        if (vo == null) {
            throw new ResourceNotFoundException(ApiCode.NOT_FOUND, "任务不存在");
        }
        return Result.ok(vo);
    }

    /** 取消批量抽取任务 */
    @PostMapping("/extract/batch/{id}/cancel")
    public Result<NlpTaskVO> cancelBatch(@PathVariable String id) {
        return Result.ok("已取消", nlpBatchService.cancel(id));
    }

    /** 只把失败的病历重新跑一遍 */
    @PostMapping("/extract/batch/{id}/retry-failed")
    public Result<NlpTaskVO> retryFailed(@PathVariable String id) {
        NlpTaskVO vo = nlpBatchService.retryFailed(id, RequestUtils.currentUsername());
        operationLogger.log("批量解析-重试失败", "原任务 " + id, "重试失败 " + vo.getTotal() + " 条");
        return Result.ok("已提交，后台重试失败记录", vo);
    }

    /** 列出本组织提交过的批量抽取任务 */
    @GetMapping("/extract/batch")
    public Result<NlpTasksVO> batchList() {
        return Result.ok(nlpBatchService.list());
    }
}

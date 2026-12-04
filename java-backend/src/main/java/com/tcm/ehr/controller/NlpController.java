package com.tcm.ehr.controller;

import com.tcm.ehr.common.exception.ApiCode;
import org.springframework.web.bind.annotation.RequestMapping;
import com.tcm.ehr.common.domain.Result;
import com.tcm.ehr.common.exception.BusinessException;
import com.tcm.ehr.common.exception.ResourceNotFoundException;
import com.tcm.ehr.common.utils.AsyncTaskRegistry;
import com.tcm.ehr.common.utils.EntityNormalizer;
import com.tcm.ehr.common.utils.NlpAsyncTasks;
import com.tcm.ehr.common.utils.OperationLogger;
import com.tcm.ehr.common.utils.PythonNlpClient;
import com.tcm.ehr.common.utils.RecordFilter;
import com.tcm.ehr.common.utils.RequestUtils;
import com.tcm.ehr.domain.dto.NlpBatchDTO;
import jakarta.validation.Valid;
import com.tcm.ehr.domain.dto.NlpExtractDTO;
import com.tcm.ehr.domain.vo.NlpExtractVO;
import com.tcm.ehr.domain.vo.NlpHealthVO;
import com.tcm.ehr.domain.vo.NlpTaskVO;
import com.tcm.ehr.domain.vo.NlpTasksVO;
import com.tcm.ehr.service.INlpBatchService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

        /**
         * NLP 接口：单条文本抽取 + 批量异步解析任务。
         *
         * 抽取转发到 Python 服务（:8001）。上游未启动、模型不可用或 {@code nlp.enabled=false} 时
         * 退回简单处理返回空 9 类并带 unavailableReason，不阻塞主流程。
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
@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/nlp")
public class NlpController {

    private final PythonNlpClient nlpClient;
    private final EntityNormalizer entityNormalizer;
    private final INlpBatchService nlpBatchService;
    private final OperationLogger operationLogger;
    private final NlpAsyncTasks nlpAsyncTasks;

    /** 与 {@link PythonNlpClient} 读同一配置项，仅用于区分"没开"与"连不上" */
    @Value("${nlp.enabled:false}")
    private boolean nlpEnabled;

    /** 对一段文本做实体抽取，当场返回结果 */
    @PostMapping("/extract")
    public Result<NlpExtractVO> extract(@Valid @RequestBody NlpExtractDTO dto) {
        // 1. 取待抽取文本，为空回 400（其余情况一律退回简单处理）
        String text = dto == null ? null : dto.text();
        if (text == null || text.isBlank()) {
            throw new BusinessException(ApiCode.BAD_REQUEST, "请输入待抽取文本");
        }
        return Result.ok(doExtract(text));
    }

    /** 提交一个抽取任务，先返回任务号，后台跑 */
    @PostMapping("/extract/async")
    public ResponseEntity<Result<Map<String, String>>> submitExtractAsync(
            @Valid @RequestBody NlpExtractDTO dto) {
        String text = dto == null ? null : dto.text();
        if (text == null || text.isBlank()) {
            throw new BusinessException(ApiCode.BAD_REQUEST, "请输入待抽取文本");
        }
        String taskId = nlpAsyncTasks.submit(() -> doExtract(text));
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

    /** 真正去调 NLP 服务做抽取；服务没返回就给一个空结果 */
    private NlpExtractVO doExtract(String text) {
        // 1. 转发 Python 抽取服务
        NlpExtractVO vo = nlpClient.extract(text);
        // 2. 上游不可用 → 退回简单处理为空 9 类并标注原因，供页面显示退回简单处理横幅
        if (vo == null) {
            // 3. 具体原因见 PythonNlpClient 的启动/调用日志，这里只记规模与判定结果，便于对账
            String reason = nlpEnabled
                    ? NlpExtractVO.REASON_UNREACHABLE
                    : NlpExtractVO.REASON_DISABLED;
            log.debug("[NLP] 抽取降级为空 9 类（textLength={}，reason={}），术语归一无可归内容",
                    text.length(), reason);
            NlpExtractVO empty = NlpExtractVO.empty();
            empty.setUnavailableReason(reason);
            return empty;
        }
        // 4. 服务可用但模型未加载 → 规则后备结果照常返回，只标记少了模型那一半
        if (!vo.isModelAvailable()) {
            vo.setUnavailableReason(NlpExtractVO.REASON_MODEL_MISSING);
        }
        // 5. 术语归一
        EntityNormalizer.NormStat stat = entityNormalizer.normalize(vo);
        // 6. G2：把「因否定语境被拦下、没有归一」的累计条数取出来写进日志，
        // 让「归一率下降」能和「护栏拦了多少」对账（drain 后清零，属本次抽取的增量）。
        int negatedSkipped = entityNormalizer.drainNegatedSkip();
        log.debug("[NLP] 抽取完成并归一：命中 {} 条（精确 {} / 包含 {} / 模糊 {}），否定护栏拦下 {} 条",
                stat.hit(), stat.exact(), stat.contain(), stat.fuzzy(), negatedSkipped);
        return vo;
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
        batch.setMode(com.tcm.ehr.domain.po.NlpTask.MODE_NORMALIZE_ONLY);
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

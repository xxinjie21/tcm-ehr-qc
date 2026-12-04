package com.tcm.ehr.controller;

import com.tcm.ehr.common.exception.ApiCode;
import com.tcm.ehr.common.domain.Result;
import com.tcm.ehr.common.exception.BusinessException;
import com.tcm.ehr.common.exception.ResourceNotFoundException;
import com.tcm.ehr.common.utils.AiAsyncTasks;
import com.tcm.ehr.common.utils.AsyncTaskRegistry;
import com.tcm.ehr.common.utils.RateLimiter;
import com.tcm.ehr.common.utils.RequestUtils;
import com.tcm.ehr.domain.dto.AiQueryDTO;
import com.tcm.ehr.domain.vo.AiReplyVO;
import com.tcm.ehr.service.IAiService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

        /**
         * AI 消费端接口：质控解读、复核预检、术语补词。
         *
         * <p>对外只有异步一条路：提交拿任务号、轮询取结果。读病历受组织数据域约束；
         * LLM 不可用时退回简单处理为规则输出，不阻塞也不外泄底层异常。</p>
         *
         * <pre>
         * 前端页面：病历详情「AI 解读」、复核页「AI 预检」、词典导入「AI 补词」
         * 数据表：读 records、user_llm_config；任务态写 Redis
         * 接口一览（方法 / 请求 / 路径）：
         *   submitAsync                   POST   /api/ai/async/{kind}
         *   asyncResult                   GET    /api/ai/async/{taskId}
         * </pre>
         */
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
public class AiController {

    private final IAiService aiService;
    private final AiAsyncTasks aiAsyncTasks;
    private final RateLimiter rateLimiter;

    /**
     * AI 接口限流：每用户 {@value #AI_RATE_LIMIT} 次 / {@value #AI_RATE_WINDOW_MINUTES} 分钟。
     *
     * 为什么只限 AI、不限登录与词典导入：AI 链路是「登录即可」且每次请求都可能
     * 产生一次真实的大模型调用（有成本），不限的话一个账号就能把额度打光。
     * 另两处刻意不加，避免同一件事做两遍：登录已有「连续失败 N 次锁定」的独立机制
     * （AuthServiceImpl），再叠一层限流只是换个名字的同一个闸门；
     * 词典导入是管理员专属接口（{@code POST /api/dictionary/import}），不存在自助滥用面。
     *
     * 限额取 60 次 / 5 分钟：AI 调用都由人手点击触发，正常使用远达不到；
     * 撞上这个数的只可能是脚本化滥用。Redis 不可用时 {@link RateLimiter} 放行（fail-open），
     * 不让一次 Redis 抖动把 AI 全打成 429。
     */
    private static final int AI_RATE_LIMIT = 60;
    private static final int AI_RATE_WINDOW_MINUTES = 5;

    /** 先看这个用户今天的 AI 调用次数，超了就拒绝 */
    private void guardAiRate() {
        rateLimiter.check("ai", RequestUtils.currentUserId(), AI_RATE_LIMIT,
                Duration.ofMinutes(AI_RATE_WINDOW_MINUTES), "AI 请求过于频繁，请稍后再试");
    }

    /** 提交一个 AI 任务（解读、复核或术语建议），马上返回任务号，后台慢慢跑 */
    @PostMapping("/async/{kind}")
    public ResponseEntity<Result<Map<String, String>>> submitAsync(@PathVariable String kind,
                                                                  @Valid @RequestBody AiQueryDTO dto) {
        if (!List.of("interpret", "review", "termsuggest").contains(kind)) {
            throw new BusinessException(ApiCode.BAD_REQUEST, "不支持的 AI 动作");
        }
        // 1. 与同步接口同一套必填校验：缺参数当场 400，不丢进任务里让用户等一轮才知道。
        // termsuggest 不看病历，校验的是待规范词表；interpret / review 必填 recordId。
        if ("termsuggest".equals(kind)) {
            if (dto == null || dto.getTerms() == null || dto.getTerms().isEmpty()) {
                throw new BusinessException(ApiCode.BAD_REQUEST, "请提供待规范的术语");
            }
        } else if (dto == null || dto.getRecordId() == null || dto.getRecordId().isBlank()) {
            throw new BusinessException(ApiCode.BAD_REQUEST, "未指定病历");
        }
        // 2. 限流放在真正的开销之前：参数非法（400）不计额度，避免「打错字」被算成滥用
        guardAiRate();
        String taskId = aiAsyncTasks.submit(() -> {
            AiReplyVO r = switch (kind) {
                case "interpret" -> aiService.interpret(dto);
                case "termsuggest" -> aiService.suggestTerms(dto);
                default -> aiService.review(dto);
            };
            if (r == null) {
                // 3. 同步路径这里回 404；异步路径只能把结论放进任务结果，所以显式失败，
                // 让前端显示「病历不存在」而不是一个空回复。
                // termsuggest 恒不返回 null，故不会走到这里。
                throw new IllegalArgumentException("病历不存在");
            }
            return r;
        });
        return ResponseEntity.accepted().body(Result.ok(Map.of("taskId", taskId)));
    }

    /** 用任务号查 AI 任务跑完没有，跑完了一起返回结果 */
    @GetMapping("/async/{taskId}")
    public Result<Map<String, Object>> asyncResult(@PathVariable String taskId) {
        AsyncTaskRegistry.Snapshot<AiReplyVO> s = aiAsyncTasks.get(taskId);
        if (s == null) {
            throw new ResourceNotFoundException("任务不存在或已过期");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("state", s.state().name());
        data.put("reply", s.reply());
        data.put("error", s.error());
        return Result.ok(data);
    }
}

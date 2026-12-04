package com.tcm.ehr.service.impl;

import com.tcm.ehr.common.api.ApiCode;
import com.tcm.ehr.common.api.BusinessException;
import com.tcm.ehr.common.api.ResourceNotFoundException;
import com.tcm.ehr.common.concurrency.AiAsyncTasks;
import com.tcm.ehr.common.concurrency.AsyncTaskRegistry;
import com.tcm.ehr.common.concurrency.RateLimiter;
import com.tcm.ehr.common.web.RequestUtils;
import com.tcm.ehr.domain.dto.AiQueryDTO;
import com.tcm.ehr.domain.vo.AiReplyVO;
import com.tcm.ehr.service.IAiService;
import com.tcm.ehr.service.IAiTaskService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 异步任务提交与状态查询的实现。
 *
 * <p>本类只管「这次调用该不该放行、放给哪个动作、任务号是多少」；
 * 真正的 LLM 调用与规则后备在 {@link IAiService}。</p>
 */
@Service
@RequiredArgsConstructor
public class AiTaskServiceImpl implements IAiTaskService {

    /** 允许的三种动作；新增动作必须同时扩这里和下面的 switch */
    private static final List<String> KINDS = List.of("interpret", "review", "termsuggest");

    /**
     * AI 接口限流：每用户 {@value #RATE_LIMIT} 次 / {@value #RATE_WINDOW_MINUTES} 分钟。
     *
     * <p>为什么只限 AI、不限登录与词典导入：AI 链路「登录即可」，每次请求都可能产生
     * 一次真实的大模型调用（有成本），不限的话一个账号能把额度打光。
     * 登录已有「连续失败 N 次锁定」的独立机制，词典导入是管理员专属接口，
     * 都不存在自助滥用面，再叠一层只是同一个闸门换个名字。</p>
     *
     * <p>限额取 60 次 / 5 分钟：AI 调用都由人手点击触发，正常使用远达不到。
     * Redis 不可用时 {@link RateLimiter} 放行（fail-open），
     * 不让一次 Redis 抖动把 AI 全打成 429。</p>
     */
    private static final int RATE_LIMIT = 60;
    private static final int RATE_WINDOW_MINUTES = 5;

    private final IAiService aiService;
    private final AiAsyncTasks aiAsyncTasks;
    private final RateLimiter rateLimiter;

    @Override
    public String submit(String kind, AiQueryDTO dto) {
        if (!KINDS.contains(kind)) {
            throw new BusinessException(ApiCode.BAD_REQUEST, "不支持的 AI 动作");
        }
        // 1. 必填校验放在提交之前：缺参数当场 400，不丢进任务里让用户等一轮才知道。
        // termsuggest 不看病历，校验的是待规范词表；interpret / review 必填 recordId。
        if ("termsuggest".equals(kind)) {
            if (dto == null || dto.getTerms() == null || dto.getTerms().isEmpty()) {
                throw new BusinessException(ApiCode.BAD_REQUEST, "请提供待规范的术语");
            }
        } else if (dto == null || dto.getRecordId() == null || dto.getRecordId().isBlank()) {
            throw new BusinessException(ApiCode.BAD_REQUEST, "未指定病历");
        }
        // 2. 限流放在真正的开销之前：参数非法（400）不计额度，避免「打错字」被算成滥用
        guardRate();
        return aiAsyncTasks.submit(() -> run(kind, dto));
    }

    @Override
    public Map<String, Object> result(String taskId) {
        AsyncTaskRegistry.Snapshot<AiReplyVO> s = aiAsyncTasks.get(taskId);
        if (s == null) {
            throw new ResourceNotFoundException("任务不存在或已过期");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("state", s.state().name());
        data.put("reply", s.reply());
        data.put("error", s.error());
        return data;
    }

    /** 把动作分发到对应的业务方法；null 结果显式失败，让前端看到「病历不存在」而不是空回复 */
    private AiReplyVO run(String kind, AiQueryDTO dto) {
        AiReplyVO reply = switch (kind) {
            case "interpret" -> aiService.interpret(dto);
            case "termsuggest" -> aiService.suggestTerms(dto);
            default -> aiService.review(dto);
        };
        if (reply == null) {
            // 同步路径这里回 404；异步路径只能把结论放进任务结果，所以显式失败。
            // termsuggest 恒不返回 null，故不会走到这里。
            throw new IllegalArgumentException("病历不存在");
        }
        return reply;
    }

    /** 按用户维度限流，超限抛 429 */
    private void guardRate() {
        rateLimiter.check("ai", RequestUtils.currentUserId(), RATE_LIMIT,
                Duration.ofMinutes(RATE_WINDOW_MINUTES), "AI 请求过于频繁，请稍后再试");
    }
}

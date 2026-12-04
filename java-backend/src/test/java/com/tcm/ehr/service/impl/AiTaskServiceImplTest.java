package com.tcm.ehr.service.impl;

import com.tcm.ehr.common.api.BusinessException;
import com.tcm.ehr.common.api.ResourceNotFoundException;
import com.tcm.ehr.common.concurrency.AiAsyncTasks;
import com.tcm.ehr.common.concurrency.AsyncTaskRegistry;
import com.tcm.ehr.common.concurrency.RateLimiter;
import com.tcm.ehr.domain.dto.AiQueryDTO;
import com.tcm.ehr.domain.vo.AiReplyVO;
import com.tcm.ehr.service.IAiService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AI 任务提交的校验顺序（2026-12-04 从 Controller 下沉后补的锁）。
 *
 * <p>锁的是「哪个先发生」：动作非法 → 必填缺失 → 限流 → 提交。
 * 顺序错了会出现「打错字也扣额度」或「参数非法却先占了并发槽位」这类用户可感知的问题。</p>
 */
class AiTaskServiceImplTest {

    private AiAsyncTasks aiAsyncTasks;
    private RateLimiter rateLimiter;
    private AiTaskServiceImpl svc;

    @BeforeEach
    void setUp() {
        aiAsyncTasks = mock(AiAsyncTasks.class);
        rateLimiter = mock(RateLimiter.class);
        svc = new AiTaskServiceImpl(mock(IAiService.class), aiAsyncTasks, rateLimiter);
    }

    private static AiQueryDTO withRecord(String recordId) {
        AiQueryDTO dto = new AiQueryDTO();
        dto.setRecordId(recordId);
        return dto;
    }

    @Test
    @DisplayName("不支持的动作 → 400，且不触限流、不提交任务")
    void unknownKindRejectedBeforeAnything() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> svc.submit("deleteAll", withRecord("r1")));

        assertEquals(400, e.getCode());
        assertEquals("不支持的 AI 动作", e.getMessage());
        verify(rateLimiter, never()).check(anyString(), any(), anyInt(), any(), anyString());
        verify(aiAsyncTasks, never()).submit(any());
    }

    @Test
    @DisplayName("interpret 缺 recordId → 400，且不消耗限流额度")
    void interpretRequiresRecordIdBeforeRateLimit() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> svc.submit("interpret", withRecord("  ")));

        assertEquals(400, e.getCode());
        assertEquals("未指定病历", e.getMessage());
        verify(rateLimiter, never()).check(anyString(), any(), anyInt(), any(), anyString());
    }

    @Test
    @DisplayName("termsuggest 缺 terms → 400（它不看病历）")
    void termsuggestRequiresTerms() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> svc.submit("termsuggest", new AiQueryDTO()));

        assertEquals(400, e.getCode());
        assertEquals("请提供待规范的术语", e.getMessage());
    }

    @Test
    @DisplayName("参数合法 → 先限流再提交，返回任务号")
    void validRequestLimitsThenSubmits() {
        when(aiAsyncTasks.submit(any())).thenReturn("task-1");

        String taskId = svc.submit("review", withRecord("r1"));

        assertEquals("task-1", taskId);
        verify(rateLimiter).check(anyString(), any(), anyInt(), any(), anyString());
        verify(aiAsyncTasks).submit(any());
    }

    @Test
    @DisplayName("任务不存在 → 404，不是空 Map")
    void unknownTaskIs404() {
        when(aiAsyncTasks.get(anyString())).thenReturn(null);
        assertThrows(ResourceNotFoundException.class, () -> svc.result("nope"));
    }

    @Test
    @DisplayName("查任务态：state / reply / error 三项齐全（值为空也要有键）")
    void taskSnapshotExposesThreeFields() {
        AsyncTaskRegistry.Snapshot<AiReplyVO> snapshot =
                new AsyncTaskRegistry.Snapshot<>(AsyncTaskRegistry.State.DONE, null, null);
        when(aiAsyncTasks.get("task-1")).thenReturn(snapshot);

        Map<String, Object> out = svc.result("task-1");

        assertEquals("DONE", out.get("state"));
        assertTrue(out.containsKey("reply"));
        assertTrue(out.containsKey("error"));
    }

    @Test
    @DisplayName("三种动作都认得（interpret / review / termsuggest）")
    void allThreeKindsAccepted() {
        when(aiAsyncTasks.submit(any())).thenReturn("t");
        AiQueryDTO terms = new AiQueryDTO();
        terms.setTerms(List.of("咳嗽"));

        assertEquals("t", svc.submit("interpret", withRecord("r1")));
        assertEquals("t", svc.submit("review", withRecord("r1")));
        assertEquals("t", svc.submit("termsuggest", terms));
    }
}

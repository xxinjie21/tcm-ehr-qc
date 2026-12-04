package com.tcm.ehr.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.tcm.ehr.common.concurrency.DistLock;
import com.tcm.ehr.domain.po.CleanTask;
import com.tcm.ehr.mapper.CleanTaskMapper;
import com.tcm.ehr.service.IGovernanceService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 清洗批任务的重启 / 停机语义（与质控重算、批解析同一口径）。
 *
 * <p>批次 16.2 起 {@code QUEUED} 就是持久化的「待认领队列」：进程走了任务还在，
 * 由本实例下次启动或另一个实例认领续跑。所以两条断言都围绕「别再一刀切标中断」：</p>
 * <ul>
 *   <li>启动兜底只标 {@code RUNNING} → {@code INTERRUPTED}（执行栈已丢的那批）；</li>
 *   <li>停机完全不碰库（{@code QUEUED} 留给后来者认领）。</li>
 * </ul>
 */
class CleanBatchServiceTest {

    private static CleanBatchService newService(CleanTaskMapper taskMapper) {
        return new CleanBatchService(taskMapper, mock(IGovernanceService.class),
                mock(DistLock.class), new ObjectMapper());
    }

    private static ThreadPoolTaskExecutor pool() {
        ThreadPoolTaskExecutor t = new ThreadPoolTaskExecutor();
        t.setCorePoolSize(1);
        t.setMaxPoolSize(1);
        t.setThreadNamePrefix("clean-test-");
        t.initialize();
        return t;
    }

    @Test
    @DisplayName("启动兜底只标 RUNNING 为已中断，不动 QUEUED")
    void initMarksOnlyRunningAsInterrupted() {
        CleanTaskMapper taskMapper = mock(CleanTaskMapper.class);
        when(taskMapper.update(any(), any())).thenReturn(1);

        CleanBatchService svc = newService(taskMapper);
        ThreadPoolTaskExecutor pool = pool();
        ReflectionTestUtils.setField(svc, "cleanBatchExecutor", pool);
        try {
            svc.init();
        } finally {
            svc.shutdown();
            pool.shutdown();
        }

        @SuppressWarnings("unchecked")
        ArgumentCaptor<UpdateWrapper<CleanTask>> captor = ArgumentCaptor.forClass(UpdateWrapper.class);
        org.mockito.Mockito.verify(taskMapper).update(any(), captor.capture());
        UpdateWrapper<CleanTask> wrapper = captor.getValue();
        String where = wrapper.getSqlSegment();
        List<Object> bound = new ArrayList<>(wrapper.getParamNameValuePairs().values());

        assertTrue(where.contains("status"), "where 应带 status 条件：" + where);
        assertTrue(bound.contains(CleanTask.RUNNING), "只该筛运行中的任务：" + bound);
        assertTrue(bound.contains(CleanTask.INTERRUPTED), "set 应标记为已中断：" + bound);
        assertFalse(bound.contains(CleanTask.QUEUED), "排队中的任务必须留着被认领，不能被标中断：" + bound);
    }

    @Test
    @DisplayName("停机不再补标 QUEUED：完全不写库")
    void shutdownLeavesQueuedTasksForLaterClaim() {
        CleanTaskMapper taskMapper = mock(CleanTaskMapper.class);
        CleanBatchService svc = newService(taskMapper);
        ReflectionTestUtils.setField(svc, "workers", Executors.newSingleThreadExecutor());

        svc.shutdown();

        org.mockito.Mockito.verify(taskMapper, org.mockito.Mockito.never()).update(any(), any());
    }
}

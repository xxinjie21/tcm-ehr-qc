package com.tcm.ehr.common.concurrency;

import com.tcm.ehr.common.infra.RedisKeys;

import com.tcm.ehr.domain.vo.NlpExtractVO;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

/**
 * 单条 NLP 抽取的异步任务登记（AI-18）。
 *
 * 行为全部来自 {@link AsyncTaskRegistry}；本类只钉住三件事：共享层 key 前缀
 * {@code tcm:ehr:task:nlp:}、结果载荷类型 {@link NlpExtractVO}、以及 Spring 组装的线程池
 * nlpAsyncExecutor（见 AsyncConfig）。
 *
 * 为什么单条抽取也异步：一次抽取要串行完成「转发 Python（{@code nlp.timeout=30000ms}）
 * + ES 术语归一」，同步返回会把 Tomcat 请求线程占住最长 30 秒。
 * 与 AI 三个端点一样取「提交拿任务号 + 轮询」，全项目一套约定。
 */
@Component
public class NlpAsyncTasks extends AsyncTaskRegistry<NlpExtractVO> {

    public NlpAsyncTasks(@Qualifier("nlpAsyncExecutor") ThreadPoolTaskExecutor executor) {
        super(RedisKeys.PREFIX + "task:nlp:", NlpExtractVO.class, executor);
    }
}

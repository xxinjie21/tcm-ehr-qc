package com.tcm.ehr.service;

import com.tcm.ehr.domain.vo.NlpExtractVO;

/**
 * 单条文本抽取的业务流程：转发 Python 服务 → 判定降级原因 → 术语归一 → 记对账日志。
 *
 * <p>为什么从 Controller 搬出来：这一段是「按什么顺序做、每种失败怎么标」的业务判断，
 * 不是参数绑定。Controller 只该做「取文本、判空、包 Result」。</p>
 *
 * <p>批量任务走 {@link INlpBatchService}，两者共用同一套归一与降级口径，但不共用任务表。</p>
 */
public interface INlpExtractService {

    /**
     * 对一段文本做抽取与归一。
     *
     * <p>上游不可用时不抛异常，返回空 9 类并带 unavailableReason
     * （REASON_DISABLED / REASON_UNREACHABLE / REASON_MODEL_MISSING），
     * 让页面显示「已退回简单处理」而不是报错。</p>
     *
     * @param text 待抽取文本，调用方保证非空
     */
    NlpExtractVO extract(String text);
}

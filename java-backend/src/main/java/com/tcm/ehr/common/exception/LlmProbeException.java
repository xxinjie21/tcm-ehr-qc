package com.tcm.ehr.common.exception;

        /**
         * LLM 连通性探测失败。
         *
         * 与 {@link com.tcm.ehr.common.utils.LlmClient#chat} 的「失败时不报错、退回低配处理」刻意相反：探测接口的意义
         * 就是把失败原因告诉用户，所以这里要把原因抛出来。消息在抛出前已脱敏
         * （抹掉 api-key 明文、截断到 300 字），可直接展示。
         */
public class LlmProbeException extends RuntimeException {

    public LlmProbeException(String message) {
        super(message);
    }
}

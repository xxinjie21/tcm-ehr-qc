package com.tcm.ehr.domain.vo;

import lombok.Data;

        /**
         * LLM 当前生效配置。
         *
         * 常规读取只回掩码：apiKeyMask 形如 {@code sk-****abcd}；
         * 真实密钥仅在小眼睛点击时由 /api/llm/config/api-key 按需返回当前用户自己，前端不得写入 localStorage。
         * apiKeySet 用于让弹窗提示「已配置 / 未配置」。
         */
@Data
public class LlmConfigVO {

    private boolean enabled;

    /** ollama | openai */
    private String provider;

    private String baseUrl;

    /** api-key 掩码；未配置为空串 */
    private String apiKeyMask;

    /** 是否已配置 api-key */
    private boolean apiKeySet;

    private String model;

    private Double temperature;

    private int timeout;

    /** 当前是否已按生效配置组装成功（enabled 且参数合法） */
    private boolean available;

    /** 病历解读是否用 LLM（原始开关值；是否真正生效还取决于 enabled） */
    private boolean interpretEnabled;

    /** 复核意见是否用 LLM（原始开关值；是否真正生效还取决于 enabled） */
    private boolean reviewEnabled;

    /** 术语建议是否用 LLM（原始开关值；是否真正生效还取决于 enabled） */
    private boolean termSuggestEnabled;
}

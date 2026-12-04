package com.tcm.ehr.domain.po;

import com.tcm.ehr.common.auth.LlmSecretCipher;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

        /**
         * 用户私有 LLM 配置（对应 user_llm_config 表）。
         *
         * 每人一行：配置含三方通道密钥，是「用户自己的 LLM 设置」，
         * 不是系统级设置 —— 所以这里按 user_id 主键存，不做「全局一份」。
         *
         * {@link #apiKey} 存 AES-256-GCM 密文（Base64），明文永不写入数据库；
         * 读取时由 LlmSecretCipher 解密。解密失败按「未配置密钥」处理。
         *
         * 对应表：user_llm_config（用户模型配置表（开关、通道、模型、超时、功能开关））
         * 对应页面：模型设置弹窗 LlmConfigDialog
         */
@Data
@TableName("user_llm_config")
public class UserLlmConfig {

    @TableId(type = IdType.INPUT)
    /** 配置归属用户（主键，一人一份） */
    private String userId;

    /** 是否启用 LLM；关闭后 AI 功能退回规则模板 */
    private Boolean enabled;

    /** ollama | openai */
    private String provider;

    /** 模型服务地址（OpenAI 兼容） */
    private String baseUrl;

    /** 加密后的 api-key（Base64）；未配置为 null */
    private String apiKey;

    /** 模型名 */
    private String model;

    /** 采样温度 */
    private Double temperature;

    /** 单次调用超时（秒） */
    private Integer timeout;

    /** 分功能的局部开关，缺省为开启。分别对应：病历解读 / 复核意见 / 术语建议。 */
    private Boolean interpretEnabled;

    /** 复核预检是否启用模型 */
    private Boolean reviewEnabled;

    /** 词典补词是否启用模型 */
    private Boolean termSuggestEnabled;

    /** 配置最后保存时间 */
    private LocalDateTime updateTime;
}

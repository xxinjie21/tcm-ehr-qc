package com.tcm.ehr.service.impl;

import com.tcm.ehr.common.utils.TextUtil;
import com.tcm.ehr.common.config.LlmConfig;
import com.tcm.ehr.common.config.LlmConfigStore;
import com.tcm.ehr.common.utils.RequestUtils;
import com.tcm.ehr.common.exception.LlmProbeException;
import com.tcm.ehr.common.utils.LlmClient;
import com.tcm.ehr.domain.dto.LlmConfigDTO;
import com.tcm.ehr.domain.vo.LlmConfigVO;
import com.tcm.ehr.domain.vo.LlmTestVO;
import com.tcm.ehr.service.ILlmConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * LLM 运行时配置实现。
 *
 * 参数合并口径：DTO 中为 null / 空串的字段一律沿用当前值，前端弹窗可以只提交改过的项。
 * 唯一的例外是 api-key —— 空串与「回传的掩码」都视为「不修改」，因为用户看不到明文，
 * 无法区分「没改」与「想清空」。
 *
 * 探测超时：前端 axios 超时为 30 秒，探测本身再收紧到 20 秒，
 * 避免用户配置了 60 秒超时后「测试连接」被前端先行中断、只看到一句网络异常。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LlmConfigServiceImpl implements ILlmConfigService {

    /** 探测超时上限（毫秒） */
    private static final int PROBE_TIMEOUT_MS = 20000;

    private final LlmConfigStore store;
    private final LlmClient llmClient;

    /**
     * 读取当前生效配置。常规读取只回掩码；明文仅通过 {@link #revealApiKey()} 按需回传当前用户自己。
     *
     * @return 配置视图对象，含 available（模型是否可用）
     */
    @Override
    public LlmConfigVO get() {
        return toVO(store.getFor(RequestUtils.currentUserId()));
    }

    /**
     * 查看当前用户自己的真实密钥：只在前端小眼睛点击时调用，不打印日志、不接收 userId。
     *
     * @return 当前用户生效的明文密钥；未配置返回空串
     */
    @Override
    public String revealApiKey() {
        String key = store.getFor(RequestUtils.currentUserId()).apiKey();
        return key == null ? "" : key;
    }

    /**
     * 保存配置：与当前值合并、校验后写入内存 Store，并触发 ChatClient 重建。
     *
     * @param dto 只提交改过的字段即可；apiKey 为空串或回传掩码表示不修改
     * @return 保存后的配置（API Key 仍为掩码）
     * @throws IllegalArgumentException 开启 openai 通道却没填 API Key，或参数超出取值范围
     */
    @Override
    public LlmConfigVO update(LlmConfigDTO dto) {
        // 1. 与当前配置合并：只提交改过的字段，其余沿用当前值
        LlmConfig next = merge(dto, store.getFor(RequestUtils.currentUserId()));
        // 2. 参数校验：开启 openai 通道必须填 API Key
        if (next.enabled() && LlmConfig.PROVIDER_OPENAI.equals(next.provider()) && TextUtil.isBlank(next.apiKey())) {
            throw new IllegalArgumentException("选择 openai 通道时必须填写 API Key");
        }
        // 3. 写入当前用户那一行（密钥加密落库；触发 ChatClient 重建），回掩码视图
        store.saveFor(RequestUtils.currentUserId(), next);
        return toVO(next);
    }

    /**
     * 连通性探测：用合并后的参数试调一次模型，不落盘、不改当前配置。
     *
     * 探测固定按「启用」执行 —— 用户点测试连接就是要验证这套参数能不能用；
     * 超时收紧到 {@link #PROBE_TIMEOUT_MS}，避免前端 30 秒超时先行中断后只看到一句网络异常。
     *
     * @return 通道、模型名、往返耗时与截断到 200 字的模型回复
     * @throws IllegalArgumentException openai 通道缺少 API Key
     * @throws LlmProbeException 探测失败（消息已脱敏，映射为 HTTP 502 + code=1009）
     */
    @Override
    public LlmTestVO test(LlmConfigDTO dto) {
        // 1. 与当前配置合并（不落盘、不改当前配置）
        LlmConfig cfg = merge(dto, store.getFor(RequestUtils.currentUserId()));
        // 2. 参数校验：openai 通道必须填 API Key
        if (LlmConfig.PROVIDER_OPENAI.equals(cfg.provider()) && TextUtil.isBlank(cfg.apiKey())) {
            throw new IllegalArgumentException("选择 openai 通道时必须填写 API Key");
        }
        // 3. 探测固定为「启用」：用户点测试连接就是要验证这套参数能不能用
        LlmConfig probeCfg = new LlmConfig(true, cfg.provider(), cfg.baseUrl(), cfg.apiKey(),
                cfg.model(), cfg.temperature(), Math.min(cfg.timeout(), PROBE_TIMEOUT_MS));

        // 3. 计时并试调一次模型，失败即脱敏后抛探测异常
        long start = System.currentTimeMillis();
        String reply;
        try {
            reply = llmClient.probe(probeCfg);
        } catch (Exception e) {
            String reason = sanitize(e.getMessage(), cfg.apiKey());
            log.warn("[LLM] 连通性探测失败：provider={}，{}", probeCfg.provider(), reason);
            throw new LlmProbeException("连接失败：" + reason);
        }

        // 4. 回填通道、模型名、耗时与截断到 200 字的回复
        LlmTestVO vo = new LlmTestVO();
        vo.setProvider(probeCfg.provider());
        vo.setModel(TextUtil.isBlank(probeCfg.model()) ? "(通道默认)" : probeCfg.model());
        vo.setLatencyMs(System.currentTimeMillis() - start);
        vo.setReply(reply.length() > 200 ? reply.substring(0, 200) + "…" : reply);
        return vo;
    }

    // ------------------------------------------------------------------ 内部

    /** DTO 合并到当前配置；只做参数层面的合法性归一，不做业务校验 */
    private LlmConfig merge(LlmConfigDTO dto, LlmConfig cur) {
        // 1. DTO 为空就保持原配置（不改任何字段）
        if (dto == null) {
            return cur;
        }
        // 2. 逐字段「DTO 给了就用新值，否则沿用当前值」——部分提交是页面常态
        boolean enabled = dto.getEnabled() == null ? cur.enabled() : dto.getEnabled();

        String provider = TextUtil.isBlank(dto.getProvider()) ? cur.provider() : dto.getProvider();
        String normProvider = LlmConfig.normalizeProvider(provider);
        if (normProvider == null) {
            throw new IllegalArgumentException("通道只能选 ollama 或 openai");
        }

        Double temperature = dto.getTemperature() == null ? cur.temperature() : dto.getTemperature();
        // 3. 参数合法性校验：范围写死在代码里，不接受前端传的范围
        if (temperature != null && (temperature < 0 || temperature > 2)) {
            throw new IllegalArgumentException("温度需在 0~2 之间");
        }

        int timeout = dto.getTimeout() == null || dto.getTimeout() <= 0 ? cur.timeout() : dto.getTimeout();
        if (timeout < 1000 || timeout > 300000) {
            throw new IllegalArgumentException("超时需在 1000~300000 毫秒之间");
        }

        // 4. 密钥单独走 resolveApiKey：回传的掩码不该被当成新密钥存下来
        // 三个功能开关同样「给了才改」：前端只提交用户拨过的那一个
        return new LlmConfig(enabled, normProvider,
                dto.getBaseUrl() == null ? cur.baseUrl() : dto.getBaseUrl().trim(),
                resolveApiKey(dto.getApiKey(), cur.apiKey()),
                dto.getModel() == null ? cur.model() : dto.getModel().trim(),
                temperature, timeout,
                dto.getInterpretEnabled() == null ? cur.interpretEnabled() : dto.getInterpretEnabled(),
                dto.getReviewEnabled() == null ? cur.reviewEnabled() : dto.getReviewEnabled(),
                dto.getTermSuggestEnabled() == null ? cur.termSuggestEnabled() : dto.getTermSuggestEnabled());
    }

    /** 空串 / 回传的掩码 = 不修改，其余视为新密钥 */
    private String resolveApiKey(String incoming, String existing) {
        // 1. 空串 = 没改密钥
        if (TextUtil.isBlank(incoming)) {
            return existing;
        }
        // 2. 回传值等于当前密钥的掩码 = 页面没动它，也算没改
        String v = incoming.trim();
        return v.equals(mask(existing)) ? existing : v;
    }

    private LlmConfigVO toVO(LlmConfig cfg) {
        // 1. 逐字段搬运；密钥只回掩码与"是否已设置"，绝不回明文
        LlmConfigVO vo = new LlmConfigVO();
        vo.setEnabled(cfg.enabled());
        vo.setProvider(cfg.provider());
        vo.setBaseUrl(cfg.baseUrl());
        vo.setApiKeySet(!TextUtil.isBlank(cfg.apiKey()));
        vo.setApiKeyMask(mask(cfg.apiKey()));
        vo.setModel(cfg.model());
        vo.setTemperature(cfg.temperature());
        vo.setTimeout(cfg.timeout());
        // 2. 功能开关：回传原始值（不按总开关掩盖）——弹窗能把用户的选择原样带回，
        //    总开关关着时前端自行置灰；是否真正生效由后端 featureEnabled 再判一次
        vo.setInterpretEnabled(cfg.interpretEnabled());
        vo.setReviewEnabled(cfg.reviewEnabled());
        vo.setTermSuggestEnabled(cfg.termSuggestEnabled());
        vo.setAvailable(llmClient.isAvailable());
        return vo;
    }

    /** 掩码：保留通道前缀（如 sk-）与末 4 位，形如 {@code sk-****abcd} */
    private String mask(String key) {
        // 1. 没设密钥就给空串
        if (TextUtil.isBlank(key)) {
            return "";
        }
        String k = key.trim();
        // 2. 短密钥整体打码：留末 4 位等于没打
        if (k.length() <= 8) {
            return "****";
        }
        // 3. 保留 sk- 之类的通道前缀与末 4 位，其余打码
        String head = k.startsWith("sk-") ? "sk-" : k.substring(0, 3);
        return head + "****" + k.substring(k.length() - 4);
    }

    /** 异常信息脱敏：三方 SDK 常把密钥回显在错误里（如 "Incorrect API key: sk-xxx"） */
    private String sanitize(String message, String apiKey) {
        // 1. 空消息给一句通用文案，别把 null 甩给前端
        if (message == null || message.isBlank()) {
            return "无法连接模型服务";
        }
        String out = message;
        // 2. 把消息里出现的密钥明文换成掩码
        if (!TextUtil.isBlank(apiKey)) {
            out = out.replace(apiKey.trim(), mask(apiKey));
        }
        // 3. 截到 300 字：SDK 错误常带整段请求体
        return out.length() > 300 ? out.substring(0, 300) + "…" : out;
    }
}

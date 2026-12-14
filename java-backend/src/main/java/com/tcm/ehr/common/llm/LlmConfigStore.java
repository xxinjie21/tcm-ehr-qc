package com.tcm.ehr.common.llm;

import com.tcm.ehr.common.qc.QcRuleStore;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.tcm.ehr.common.auth.LlmSecretCipher;
import com.tcm.ehr.domain.po.UserLlmConfig;
import com.tcm.ehr.mapper.UserLlmConfigMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Paths;
import java.util.Map;
import java.io.InputStream;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.dao.DuplicateKeyException;

/**
 * 模型配置：系统基线 + 每人一份私有配置，保存即生效。
 *
 * 基线：启动时以 {@link LlmProperties}（application.yml 的 llm 段）为准，
 * 再用可选的 {@code classpath:llm-config.json}（若打包了）覆盖非密钥字段 —— 只读，不回写。
 *
 * 私有配置：user_llm_config 每人一行，密钥经
 * {@link LlmSecretCipher} 以 AES-256-GCM 加密写入数据库；用户没配则回落到基线。
 *
 * ⚠️ 保存个人配置绝不回写全局文件：那等于把一个人的密钥变成所有人的默认值。
 *
 * 版本机制：{@link #versionFor(String)} 供 LlmClient 判断是否需要重建客户端，
 * 版本变化即丢弃已组装的 ChatClient，实现「保存即生效、无需重启」。
 */
@Slf4j
@Component
public class LlmConfigStore {

    private final ObjectMapper mapper;
    /** 用户私有配置（每人一行，含加密密钥） */
    private final UserLlmConfigMapper userMapper;
    /** 密钥加解密 */
    private final LlmSecretCipher cipher;

    /** 「配置 + 版本」一次性发布。 */
    private record Snapshot(LlmConfig config, long version) {
    }

    private volatile Snapshot snapshot;

    /** 单用户解析结果的缓存上限：每次 LLM 调用都会解析，命中 DB 没必要，但也不能无限长 */
    private static final int CACHE_MAX = 200;
    /**
     * 单用户解析结果缓存：键 = {@code userId@版本串}。
     *
     * 版本进键就不用自己写「比对版本 + 手动逐出」：版本一变就是另一把键，
     * 旧条目交给 Caffeine 按容量淘汰（与 QcRuleStore / 词典缓存同一做法）。
     */
    private final Cache<String, LlmConfig> perUser = Caffeine.newBuilder()
            .maximumSize(CACHE_MAX)
            .build();

    public LlmConfigStore(LlmProperties props, ObjectMapper mapper,
                          UserLlmConfigMapper userMapper, LlmSecretCipher cipher) {
        this.mapper = mapper;
        this.userMapper = userMapper;
        this.cipher = cipher;
        this.snapshot = new Snapshot(load(props), 0);
    }

    /** 取某个用户生效的配置：用户行覆盖基线，用户没配则用基线。 */
    public LlmConfig getFor(String userId) {
        return resolveFor(userId).config();
    }

    /** 「生效配置 + 配置版本串」的组合（AI-1）。 */
    public record Resolved(LlmConfig config, String version) {
    }

    /** 一次查询同时返回生效配置与配置版本串（AI-1）。 */
    public Resolved resolveFor(String userId) {
        if (userId == null || userId.isBlank()) {
            return new Resolved(get(), String.valueOf(version()));
        }
        UserLlmConfig row = userMapper.selectById(userId);
        String ver = versionOf(row);
        return new Resolved(perUser.get(userId + "@" + ver, k -> merge(row)), ver);
    }

    /** 保存某个用户的配置（密钥加密写入数据库）。 */
    public void saveFor(String userId, LlmConfig cfg) {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("缺少用户上下文，无法保存 LLM 配置");
        }
        UserLlmConfig row = new UserLlmConfig();
        row.setUserId(userId);
        row.setEnabled(cfg.enabled());
        row.setProvider(cfg.provider());
        row.setBaseUrl(cfg.baseUrl());
        row.setModel(cfg.model());
        row.setTemperature(cfg.temperature());
        row.setTimeout(cfg.timeout());
        row.setInterpretEnabled(cfg.interpretEnabled());
        row.setReviewEnabled(cfg.reviewEnabled());
        row.setTermSuggestEnabled(cfg.termSuggestEnabled());
        boolean newKey = cfg.apiKey() != null && !cfg.apiKey().isBlank();
        if (newKey) {
            row.setApiKey(cipher.encrypt(cfg.apiKey()));
        }
        UserLlmConfig existing = userMapper.selectById(userId);
        if (existing == null) {
            try {
                userMapper.insert(row);
            } catch (DuplicateKeyException e) {
                // 1. B6：check-then-act 的窗口 —— 并发下两个请求都判定「没有行」并同时 insert，
                // 一个撞主键。撞键说明行已被另一个请求建好，退化为更新，而不是给用户一个 500。
                log.warn("[LLM] 用户 {} 的配置行并发创建撞主键，改为更新", userId);
                UserLlmConfig fresh = userMapper.selectById(userId);
                if (!newKey && fresh != null && fresh.getApiKey() != null) {
                    row.setApiKey(fresh.getApiKey());
                }
                userMapper.updateById(row);
            }
        } else {
            if (!newKey && existing.getApiKey() != null) {
                // 2. 显式回填原密文：apiKey 传空 = 「不修改」。
                // 刻意不依赖 MyBatis-Plus 对 null 字段「跳过」的默认策略 —— 那是隐式契约，
                // 一旦字段策略调整或换成别的写法，用户的密钥就会被悄悄清空。
                row.setApiKey(existing.getApiKey());
            }
            userMapper.updateById(row);
        }
        // 2. 丢掉该用户所有版本的条目：键是 userId@版本，按前缀删（版本虽会变，但保存后立刻清理
        // 能让内存里不留旧配置，代价只有一次 O(缓存条目数) 的扫描，上限 200）
        perUser.asMap().keySet().removeIf(k -> k.startsWith(userId + "@"));
        // 3. 用户行变了，基线版本也要推进：versionFor 把两者拼在一起，不推进的话
        // 同秒内的两次保存会得到同一个版本串，缓存与 LlmClient 都不会重建
        Snapshot prev = snapshot;
        snapshot = new Snapshot(prev.config(), prev.version() + 1);
    }

    /** 某个用户的配置版本串，供 LlmClient 判断是否重建客户端。 */
    public String versionFor(String userId) {
        return resolveFor(userId).version();
    }

    /** 用户行的版本指纹。 */
    private String versionOf(UserLlmConfig row) {
        long v = version();
        if (row == null) {
            return v + ":none";
        }
        return v + ":"
                + (row.getUpdateTime() == null ? "" : row.getUpdateTime().toString())
                + "|" + row.getEnabled() + "|" + row.getProvider() + "|" + row.getBaseUrl()
                + "|" + row.getModel() + "|" + row.getTemperature() + "|" + row.getTimeout()
                + "|" + (row.getApiKey() == null ? 0 : row.getApiKey().length())
                + "|" + row.getInterpretEnabled()
                + "|" + row.getReviewEnabled() + "|" + row.getTermSuggestEnabled();
    }

    /** 取用户行配置值，未配置时回落基线。 */
    private static boolean resolveFlag(Boolean userValue, boolean baseline) {
        return userValue == null ? baseline : userValue;
    }

    /** 用户行覆盖基线；用户没配就返回基线本身 */
    private LlmConfig merge(UserLlmConfig row) {
        if (row == null) {
            return get();
        }
        LlmConfig base = get();
        return new LlmConfig(
                row.getEnabled() != null && row.getEnabled(),
                row.getProvider() != null ? row.getProvider() : base.provider(),
                row.getBaseUrl() != null ? row.getBaseUrl() : base.baseUrl(),
                cipher.decrypt(row.getApiKey()),
                row.getModel() != null ? row.getModel() : base.model(),
                row.getTemperature() != null ? row.getTemperature() : base.temperature(),
                row.getTimeout() != null ? row.getTimeout() : base.timeout(),
                resolveFlag(row.getInterpretEnabled(), base.interpretEnabled()),
                resolveFlag(row.getReviewEnabled(), base.reviewEnabled()),
                resolveFlag(row.getTermSuggestEnabled(), base.termSuggestEnabled()));
    }

    /** 当前生效配置 */
    public LlmConfig get() {
        return snapshot.config();
    }

    /** 配置版本号；每次保存个人配置自增（见 {@link #saveFor}）。仅类内消费（{@link #versionOf}） */
    private long version() {
        return snapshot.version();
    }

    // ------------------------------------------------------------------ 内部

    /** 基线（yml）叠加已写入数据库的非密钥字段 */
    private LlmConfig load(LlmProperties p) {
        LlmConfig base = LlmConfig.from(p);
        Map<String, Object> m = readFile(p.getConfigFile());
        // 1. 没有写入数据库文件就纯用 yml 基线
        if (m == null) {
            return base;
        }
        // 2. 逐字段覆盖；类型不符或缺失时回落到基线值
        // apiKey 恒取基线（yml）——写入数据库文件里没有密钥，也不该有
        return new LlmConfig(
                m.get("enabled") instanceof Boolean b ? b : base.enabled(),
                m.get("provider") != null ? String.valueOf(m.get("provider")) : base.provider(),
                m.get("baseUrl") != null ? String.valueOf(m.get("baseUrl")) : base.baseUrl(),
                base.apiKey(),
                m.get("model") != null ? String.valueOf(m.get("model")) : base.model(),
                m.get("temperature") instanceof Number n ? n.doubleValue() : base.temperature(),
                m.get("timeout") instanceof Number n ? n.intValue() : base.timeout(),
                m.get("interpretEnabled") instanceof Boolean b ? b : base.interpretEnabled(),
                m.get("reviewEnabled") instanceof Boolean b ? b : base.reviewEnabled(),
                m.get("termSuggestEnabled") instanceof Boolean b ? b : base.termSuggestEnabled());
    }

    /** 读取配置文件为 Map，失败返回空 */
    private Map<String, Object> readFile(String path) {
        try {
            if (path == null || path.isBlank()) {
                return null;
            }
            // 1. 支持 classpath:（默认，随 jar 发布）与文件系统路径
            Resource res = path.startsWith("classpath:")
                    ? new ClassPathResource(path.substring("classpath:".length()))
                    : new FileSystemResource(Paths.get(path));
            // 1. 文件不存在是正常状态（还没保存过/未打包基线），不是错误
            if (!res.exists()) {
                return null;
            }
            try (InputStream in = res.getInputStream()) {
                return mapper.readValue(in, new TypeReference<Map<String, Object>>() {
                });
            }
        } catch (Exception e) {
            // 2. 坏了就用 yml 基线继续跑，不让配置问题拦住服务启动
            log.warn("[LLM] 读取运行时配置失败（用 yml 基线）: {}", e.getMessage());
            return null;
        }
    }

}

package com.tcm.ehr.common.cache;

import com.tcm.ehr.common.entity.QcGrades;
import com.tcm.ehr.common.utils.RecordFilter;
import com.tcm.ehr.common.utils.RecordUtil;
import com.tcm.ehr.common.utils.RedisKeys;
import com.tcm.ehr.common.utils.RequestUtils;
import com.tcm.ehr.domain.dto.FiltersDTO;
import com.tcm.ehr.domain.vo.StatsAllVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * 统计缓存：结果放 Redis 一小会儿（60s 抖动），避免每个请求扫全库。
 *
 * 三个入口：
 * 1. wordFreq：只缓存 /stats/all 的词频分布，按数据域分片，命中率最高。
 * 2. getOrLoad：通用入口，报告、看板扩展、扣分分布都走它。
 * 3. getOrLoadSwr：给「算一次要好几秒」的报告用，过期后先给旧值，后台悄悄重算。
 *
 * 过期怎么防三种典型问题：
 * - 防雪崩：过期时间在 60 秒上下随机浮动 10 秒。如果都定 60 秒，就会在同一秒集体失效，
 *   数据库瞬间被打满。
 * - 防穿透：查出来是空也存 10 秒，这样反复查一个不存在的条件不会每次都打到数据库。
 * - 防击穿：同一个 key 失效时，用 Redis 锁只放一个请求去现算，其余等它的结果；
 *   锁 10 秒自动释放，不会死锁。
 *
 * 失效靠版本号，不靠 KEYS 扫描：每个 key 带版本号段，数据变了只把版本号加一，
 * 新请求自然读到新 key，老 key 到期自动消失。这样不用全库扫 key，
 * 也不会出现「旧值写回新 key」的冲突。
 *
 * 过滤条件必须先过白名单，不在白名单里的直接现算；否则任意条件都会生成新 key，缓存永远不命中。
 *
 * Redis 挂了不影响页面：读写缓存的异常都吞掉，直接走现算。统计数据宁可慢一点，也要能打开。
 *
 * SWR 怎么工作：值本身的过期时间拉长到 10 倍，另外用一个「新鲜标记」记基准时间。
 * 标记过期后值还在，于是立刻返回旧值，同时后台重算，用户不用等。
 * 但一旦有写操作，版本号变了，新旧 key 都读不到，只能现算 —— 绝不把写之前的旧数字端出去。
 */
@Slf4j
@Component
public class StatsCache {

    private static final String KEY_PREFIX = RedisKeys.PREFIX + "cache:stats:";
    /** 版本号 key 的固定段：{@code ...:cache:stats:ver:{scope}}，与数据 key 的 {@code {scope}:v{n}} 段不重名 */
    private static final String VERSION_SEGMENT = "ver:";
    /**
     * 通用 kind（report/extra/overview/deduction）的全局版本段：任一写入都自增它 ⇒ 全部 kind 失效。
     *
     * 作用域与「数据实际所属 org」无关，故管理员写入落别组也不会漏失效（见 {@link #getOrLoad}）。
     */
    private static final String GLOBAL_SCOPE = "GLOBAL";
    /** 视角作用域段：管理员「看全部」 */
    private static final String ALL_SCOPE = "ALL";
    /** 视角作用域段：无组（fail-closed，查不到任何数据） */
    private static final String NO_GROUP_SCOPE = "NONE";
    /** 同一时刻只跑一次锁 key 前缀 */
    private static final String LOCK_PREFIX = RedisKeys.PREFIX + "cache:stats:lock:";

    /** TTL 基准与抖动幅度：固定 60s 会让一批 key 在同一秒集中过期 */
    private static final Duration TTL_BASE = Duration.ofSeconds(60);
    private static final int TTL_JITTER_SECONDS = 10;
    /** 空值缓存 TTL */
    private static final Duration NULL_TTL = Duration.ofSeconds(10);
    /** 同一时刻只跑一次锁的存活时间：只覆盖一次 loader 的合理耗时 */
    private static final Duration LOCK_TTL = Duration.ofSeconds(10);
    /** 跟随者等待领跑者的时长；等不到就自己算（不做无限等待） */
    private static final long FOLLOWER_WAIT_MS = 100L;
    /**
     * 空值哨兵：JSON 无法表达「无值」，且真实结果一定是对象。用一个带引号的字面量，
     * 与任何真实序列化结果都不会相撞。
     */
    private static final String NULL_SENTINEL = "\"__NULL__\"";

    /** SWR 新鲜标记 key 的后缀：{@code {dataKey}:fresh}，存在 = 值新鲜 */
    private static final String FRESH_SUFFIX = ":fresh";
    /**
     * SWR 硬过期倍率：dataKey 的 TTL = 基准 ×该值（180s → 30min）。
     *
     * 它是「后台重算迟迟不成功」的上界 —— 旧值最多被端出这么久，之后 dataKey 也过期，
     * 回落成阻塞现算（宁可让用户等一次，也不能无限期用旧数）。
     */
    private static final long SWR_HARD_FACTOR = 10L;

    /** 白名单：日期必须是 yyyy-MM-dd；自由文本限字符集与长度；分级限枚举 */
    private static final Pattern DATE_RE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern TEXT_RE = Pattern.compile("[\\u4e00-\\u9fa5A-Za-z0-9_\\-（）()]{1,40}");
    /**
     * 分级白名单：直接引用 {@link QcGrades} 的三个常量，不再自维护一份。
     *
     * 原先这里独立写死三个中文字面量，与打分侧是两份「事实」—— 若分级取值调整，
     * 缓存白名单会把新值判为非法而直接绕过缓存（悄悄降低命中率），且不会有人察觉。
     * 常量定义后来从打分逻辑挪到了最底层 {@code entity} 包，本类因此不必再依赖质控打分类。
     */
    private static final Set<String> GRADES = Set.of(
            QcGrades.QUALIFIED, QcGrades.PENDING, QcGrades.INVALID);

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    /**
     * SWR 后台重算池：**声明在 AsyncConfig（{@code statsRefreshExecutor}）**，本类只注入。
     *
     * 参数与取舍见该 Bean：1~2 线程、有界队列 16、满则丢弃（DiscardPolicy）。有界而非无界：
     * 重算很贵（报告 ~5s），不能因为一次热点集中过期就把任务堆爆内存；丢弃的只是「这次刷新机会」，
     * 下次读还会再触发，不会丢数据。生命周期随容器（Bean 上 destroyMethod = shutdownNow）。
     */
    private final ExecutorService refreshPool;

    /** 实际提交后台重算的执行器；非 final 仅为测试可注入同步执行器（见 {@link #setRefreshExecutorForTest}） */
    private Executor refreshExecutor;

    public StatsCache(StringRedisTemplate redis, ObjectMapper objectMapper,
                      @Qualifier("statsRefreshExecutor") ExecutorService refreshPool) {
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.refreshPool = refreshPool;
        this.refreshExecutor = refreshPool;
    }

    /** 词频分布专用：先读缓存，没命中或读失败就让 loader 现算，再写回缓存 */
    public StatsAllVO wordFreq(FiltersDTO filters, Supplier<StatsAllVO> loader) {
        String scope = scope();
        // 1. ① 白名单外的过滤条件不缓存：否则 key 空间无界、命中率趋零
        if (!cacheable(filters)) {
            return loader.get();
        }
        String key = keyOf(scope, currentVersion(scope), filters);
        String json = readQuietly(key);
        if (json != null) {
            if (NULL_SENTINEL.equals(json)) {
                return null;
            }
            StatsAllVO cached = parseQuietly(json, StatsAllVO.class);
            if (cached != null) {
                return cached;
            }
        }
        // 2. ② 同一时刻只跑一次：同一 key 失效瞬间只让一个请求现算
        return loadSingleFlight(key, TTL_BASE, loader, StatsAllVO.class);
    }

    /** 通用统计缓存：报告 / 看板扩展 / 指标卡 / 扣分分布等聚合都走这里。 */
    public <T> T getOrLoad(String kind, Object keyParams, Duration baseTtl,
                           Supplier<T> loader, Class<T> type) {
        return getOrLoad(kind, keyParams, null, baseTtl, loader, type);
    }

    /** 同 {@link #getOrLoad(String, Object, Duration, Supplier, Class)}，额外用 salt 参与 key。 */
    public <T> T getOrLoad(String kind, Object keyParams, String salt, Duration baseTtl,
                           Supplier<T> loader, Class<T> type) {
        if (keyParams instanceof FiltersDTO f && !cacheable(f)) {
            return loader.get();
        }
        String key = cacheKey(kind, scope(), keyParams, salt);
        String json = readQuietly(key);
        if (json != null) {
            if (NULL_SENTINEL.equals(json)) {
                return null;
            }
            T cached = parseQuietly(json, type);
            if (cached != null) {
                return cached;
            }
        }
        return loadSingleFlight(key, baseTtl, loader, type);
    }

    /** 同 {@link #getOrLoad(String, Object, String, Duration, Supplier, Class)}，但时间到期后。 */
    public <T> T getOrLoadSwr(String kind, Object keyParams, String salt, Duration baseTtl,
                              Supplier<T> loader, Class<T> type) {
        return getOrLoadSwr(kind, keyParams, salt, scope(), baseTtl, loader, type);
    }

    /** 同 {@link #getOrLoadSwr(String, Object, String, Duration, Supplier, Class)}，但**视角段显式给定**。 */
    public <T> T getOrLoadSwr(String kind, Object keyParams, String salt, String viewScope,
                              Duration baseTtl, Supplier<T> loader, Class<T> type) {
        if (keyParams instanceof FiltersDTO f && !cacheable(f)) {
            return loader.get();
        }
        String key = cacheKey(kind, viewScope, keyParams, salt);
        String json = readQuietly(key);
        if (json != null) {
            boolean sentinel = NULL_SENTINEL.equals(json);
            T cached = sentinel ? null : parseQuietly(json, type);
            if (sentinel || cached != null) {
                if (readQuietly(freshKey(key)) != null) {
                    return cached; // 新鲜：直接命中
                }
                // 1. 陈旧（时间到期，数据未改）：先返回旧值，后台同一时刻只跑一次重算，本请求不等
                refreshAsync(key, baseTtl, loader, type);
                return cached;
            }
            // 2. 反序列化失败（比如类结构改过了）就当没命中，走下面的排队现算
        }
        return loadSingleFlight(key, baseTtl, loader, type, true);
    }

    /** 通用统计缓存 key：{@code {前缀}{kind}:v{全局版本}:{视角}:{参数摘要}[:{salt}]} */
    private String cacheKey(String kind, String viewScope, Object keyParams, String salt) {
        return KEY_PREFIX + kind + ":v" + currentVersion(GLOBAL_SCOPE) + ":" + viewScope
                + ":" + digestOf(keyParams)
                + (salt == null || salt.isBlank() ? "" : ":" + salt);
    }

    /** 拼出新鲜度标记的缓存键 */
    private static String freshKey(String key) {
        return key + FRESH_SUFFIX;
    }

    /** 使「当前数据域 + ALL + 全局」三个版本号立即失效（任一写入都调它） */
    public void invalidateForWrite() {
        bumpVersion(scope());
        bumpVersion(ALL_SCOPE);
        bumpVersion(GLOBAL_SCOPE);
    }

    // ------------------------------------------------------------ 同一时刻只跑一次

    private <T> T loadSingleFlight(String key, Duration baseTtl, Supplier<T> loader, Class<T> type) {
        return loadSingleFlight(key, baseTtl, loader, type, false);
    }

    /** @param swr 命中回填时是否同时写 SWR 新鲜标记（见 {@link #getOrLoadSwr}） */
    private <T> T loadSingleFlight(String key, Duration baseTtl, Supplier<T> loader, Class<T> type,
                                   boolean swr) {
        String lockKey = LOCK_PREFIX + key;
        boolean leader;
        try {
            leader = Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(lockKey, "1", LOCK_TTL));
        } catch (Exception e) {
            // 1. Redis 不可用：不参与同一时刻只跑一次，直接现算（缓存只是加速项，不能因此报错）
            return loader.get();
        }
        if (leader) {
            try {
                return computeAndCache(key, baseTtl, loader, type, swr);
            } finally {
                deleteQuietly(lockKey);
            }
        }
        // 2. 跟随者：让出一点时间给领跑者算完，再读一次缓存；仍没有就自己算（不无限等待）
        try {
            Thread.sleep(FOLLOWER_WAIT_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        String json = readQuietly(key);
        if (NULL_SENTINEL.equals(json)) {
            return null;
        }
        T cached = parseQuietly(json, type);
        return cached != null ? cached : computeAndCache(key, baseTtl, loader, type, swr);
    }

    /** 后台同一时刻只跑一次重算（SWR 专用）：不占用请求线程，任何失败都只记日志。 */
    private <T> void refreshAsync(String key, Duration baseTtl, Supplier<T> loader, Class<T> type) {
        try {
            refreshExecutor.execute(() -> {
                String lockKey = LOCK_PREFIX + key;
                boolean leader;
                try {
                    leader = Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(lockKey, "1", LOCK_TTL));
                } catch (Exception e) {
                    return; // Redis 不可用：本次不刷新，下次读再触发
                }
                if (!leader) {
                    return; // 别的请求/实例正在算，避免重复
                }
                long t0 = System.nanoTime();
                try {
                    computeAndCache(key, baseTtl, loader, type, true);
                    log.debug("[统计缓存] 后台重算完成 {} ms，key={}",
                            (System.nanoTime() - t0) / 1_000_000, key);
                } catch (Exception e) {
                    // 1. 绝不能影响任何请求；旧值留到硬 TTL 到期再回落阻塞现算
                    log.warn("[统计缓存] 后台重算失败（保留旧值，下次读再试）: {}", e.getMessage());
                } finally {
                    deleteQuietly(lockKey);
                }
            });
        } catch (Exception e) {
            // 2. 池满（DiscardPolicy）/ 已关闭：不报错、直接跳过，下次读再触发
            log.debug("[统计缓存] 后台重算任务被拒（池满/关闭），下次读再试: {}", e.getMessage());
        }
    }

    /** 读缓存，未命中则现算并回填 */
    private <T> T computeAndCache(String key, Duration baseTtl, Supplier<T> loader, Class<T> type) {
        return computeAndCache(key, baseTtl, loader, type, false);
    }

    /** 读缓存，可开启过期后先返回旧值再刷新 */
    private <T> T computeAndCache(String key, Duration baseTtl, Supplier<T> loader, Class<T> type,
                                  boolean swr) {
        T vo = loader.get();
        try {
            if (vo == null) {
                // 1. 空值缓存：区分「查过且为空」与「没查过」，避免同一空查询反复穿透。
                // SWR 下标记与值同寿命：空值不适用「先端旧空值」那套，过期就一起没。
                redis.opsForValue().set(key, NULL_SENTINEL, NULL_TTL);
                if (swr) {
                    redis.opsForValue().set(freshKey(key), "1", NULL_TTL);
                }
            } else {
                redis.opsForValue().set(key, objectMapper.writeValueAsString(vo),
                        swr ? hardTtl(baseTtl) : ttl(baseTtl));
                if (swr) {
                    redis.opsForValue().set(freshKey(key), "1", ttl(baseTtl));
                }
            }
        } catch (Exception e) {
            log.debug("[统计缓存] 写失效，下次现算: {}", e.getMessage());
        }
        return vo;
    }

    /** 带抖动的 TTL：base ± 10s */
    private static Duration ttl(Duration base) {
        int jitter = ThreadLocalRandom.current().nextInt(-TTL_JITTER_SECONDS, TTL_JITTER_SECONDS + 1);
        return base.plusSeconds(jitter);
    }

    /** SWR 硬过期：基准 ×{@link #SWR_HARD_FACTOR}（同样带抖动，避免同秒集中过期） */
    private static Duration hardTtl(Duration base) {
        return ttl(base.multipliedBy(SWR_HARD_FACTOR));
    }

    /** 测试用：替换后台重算执行器（可注入 {@code Runnable::run} 同步执行，让断言确定性） */
    void setRefreshExecutorForTest(Executor executor) {
        this.refreshExecutor = executor;
    }

    // ------------------------------------------------------------ 读写与版本

    private String readQuietly(String key) {
        try {
            return redis.opsForValue().get(key);
        } catch (Exception e) {
            log.debug("[统计缓存] 读失效，走现算: {}", e.getMessage());
            return null;
        }
    }

    /** JSON 反序列化，失败返回 null */
    private <T> T parseQuietly(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (Exception e) {
            log.debug("[统计缓存] 反序列化失败，走现算: {}", e.getMessage());
            return null;
        }
    }

    /** 删除缓存键，失败忽略 */
    private void deleteQuietly(String key) {
        try {
            redis.delete(key);
        } catch (Exception e) {
            log.debug("[统计缓存] 释放单飞锁失败（锁自带 TTL 兜底）: {}", e.getMessage());
        }
    }

    /** 读作用域当前版本号；键不存在或 Redis 不可用一律按 0（数据 key 仍有 TTL 后备） */
    private long currentVersion(String scope) {
        try {
            String v = redis.opsForValue().get(versionKey(scope));
            return v == null ? 0L : Long.parseLong(v);
        } catch (Exception e) {
            log.debug("[统计缓存] 读版本号失败，按 0 处理: {}", e.getMessage());
            return 0L;
        }
    }

    /** 失效 = 版本号自增（替代原先的 KEYS + DEL）。 */
    private void bumpVersion(String scope) {
        try {
            redis.opsForValue().increment(versionKey(scope));
        } catch (Exception e) {
            log.warn("[统计缓存] 版本号自增失败，TTL 兜底: {}", e.getMessage());
        }
    }

    /** 拼出版本号缓存键 */
    private static String versionKey(String scope) {
        return KEY_PREFIX + VERSION_SEGMENT + scope;
    }

    /** 视角作用域段（**必须进 key**）：{@code ALL} / 组标识 / {@code NONE}。 */
    public static String viewScope(boolean viewAllOrgs, String domainOrgId) {
        if (viewAllOrgs) {
            return ALL_SCOPE;
        }
        if (domainOrgId == null || domainOrgId.isBlank()) {
            return NO_GROUP_SCOPE;
        }
        return normalizeScope(domainOrgId);
    }

    /** 当前请求的视角段；后台线程（无请求上下文）恒为 {@code NONE} */
    private static String scope() {
        return viewScope(RequestUtils.viewAllOrgs(), RecordFilter.domainOrgId());
    }

    /** orgId → Redis key 作用域段：鉴权哨兵含控制符，不能直接做 key；同一 org 必落同一 token。 */
    private static String normalizeScope(String org) {
        return org.replaceAll("[^A-Za-z0-9_-]", "_");
    }

    /** 过滤条件是否在白名单内。 */
    private static boolean cacheable(FiltersDTO f) {
        if (f == null) {
            return true;
        }
        if (!textOk(f.getDepartment())) {
            return false;
        }
        if (f.getGrade() != null && !f.getGrade().isBlank() && !GRADES.contains(f.getGrade())) {
            return false;
        }
        List<String> range = f.getDateRange();
        if (range != null) {
            if (range.size() > 2) {
                return false;
            }
            for (String d : range) {
                if (d != null && !d.isBlank() && !DATE_RE.matcher(d).matches()) {
                    return false;
                }
            }
        }
        return true;
    }

    /** 判断文本是否可安全入缓存键 */
    private static boolean textOk(String s) {
        return s == null || s.isBlank() || TEXT_RE.matcher(s).matches();
    }

    /** 按范围、版本与筛选条件生成缓存键 */
    private String keyOf(String scope, long version, FiltersDTO filters) {
        // 1. 词频专用 key：{scope}:v{n}:all:{md5}（按数据域分片，命中率更高；与通用 kind 各走各的版本段）
        return KEY_PREFIX + scope + ":v" + version + ":all:" + digestOf(filters);
    }

    /** 参数 → md5 摘要（决定 key 的命中范围）。 */
    private String digestOf(Object params) {
        try {
            String json = params == null ? "null" : objectMapper.writeValueAsString(params);
            return RecordUtil.md5Hex(json);
        } catch (Exception e) {
            return "";
        }
    }
}


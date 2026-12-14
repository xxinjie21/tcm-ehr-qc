package com.tcm.ehr.common.concurrency;

import com.tcm.ehr.common.infra.RedisKeys;

import com.tcm.ehr.common.api.RateLimitedException;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RRateLimiter;
import org.redisson.api.RateType;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 接口限流 / 防刷（ / R12）。
 *
 * 实现用 Redisson {@link RRateLimiter}，不自写 Lua：限流是通用能力，Redisson 已提供
 * 经过验证的实现（见 docs/开发指南.md 第十一章）。
 * 对外三条契约：key 前缀、Redis 不可用即放行、身份为空即放行。
 *
 * 语义是滑动窗口，不是令牌桶：acquire 脚本把每次许可记进 ZSET（score = 时刻），
 * 取用时先 zrangebyscore 淘汰「早于 now − interval」的许可并把额度加回，
 * 故任意 interval 内最多 rate 次。rate=3 / interval=5s 时连打 4 次得
 * {@code true,true,true,false}；t=3s 再打仍 {@code false}；t=6s 才 {@code true}。
 *
 * 每次调用都要重设 rate 与 TTL，两件事都不能省：
 * ① trySetRate 内部是 hsetnx，只在配置缺失时写入，
 * 不会重置已消耗的额度 —— 所以每次调用是重复执行不会产生重复记录的、安全的；
 * 反过来它也不会更新已存在的配置，因此若不设 TTL，改了限额（如 60 → 30）
 * 对老 key 永远不生效，必须手工删 key。② Redisson 只在「key 自身有 TTL」时
 * 才把 TTL 传给内部子 key（脚本里的 {@code if ttl > 0}），而 trySetRate
 * 不设 TTL → key 的 {@code ttlMs = -1}（永不过期）。故这里补一次
 * {@link RRateLimiter#expire(Duration)}，让「窗口内无请求即回收」成立，
 * 否则每个 (scope, identity) 都会在 Redis 里永久留痕。
 *
 * 退回简单处理方向：fail-open（Redis 不可用即放行）。限流是「防滥用」的增强项，
 * 不是业务正确性的前提；把它做成 fail-closed 会让一次 Redis 抖动把登录、导入、AI 全打成 429 ——
 * 可用性代价远大于它挡掉的那点滥用。这与 DistLock 的 fail-closed 相反，
 * 因为锁保护的是「并发写入会写出坏数据」，而限流保护的是「别打太狠」。
 *
 * 身份为空即放行：拿不到可归因的身份（如未登录且无用户名）时不计数，
 * 否则所有匿名请求会共用同一个桶，一个人能把所有人挡在门外。
 */
@Slf4j
@Component
public class RateLimiter {

    private final RedissonClient redisson;

    public RateLimiter(RedissonClient redisson) {
        this.redisson = redisson;
    }

    /** 记一次请求并判断是否放行。 */
    public boolean allow(String scope, String identity, int limit, Duration window) {
        if (identity == null || identity.isBlank() || limit <= 0) {
            return true;
        }
        String key = RedisKeys.PREFIX + "rl:" + scope + ":" + identity;
        try {
            RRateLimiter limiter = redisson.getRateLimiter(key);
            // 1. 顺序有意：先写配置（缺失才写，不重置额度），再补 TTL，最后取许可。
            // TTL 放在 acquire 之前，acquire 脚本才能读到正的 pttl 并把 TTL 传播给内部子 key。
            limiter.trySetRate(RateType.OVERALL, limit, window);
            limiter.expire(window);
            return limiter.tryAcquire();
        } catch (Exception e) {
            // 2. 见类注释：fail-open。限流不能成为「Redis 一抖全站 429」的原因。
            log.warn("[限流] Redis 不可用，放行 scope={} id={}: {}", scope, identity, e.getMessage());
            return true;
        }
    }

    /** 与 {@link #allow} 同义，但超限时抛 {@link RateLimitedException}（429）。 */
    public void check(String scope, String identity, int limit, Duration window, String message) {
        if (!allow(scope, identity, limit, window)) {
            log.info("[限流] 拒绝 scope={} id={}（{} 内超过 {} 次）", scope, identity, window, limit);
            throw new RateLimitedException(message);
        }
    }
}


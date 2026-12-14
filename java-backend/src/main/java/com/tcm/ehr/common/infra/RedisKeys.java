package com.tcm.ehr.common.infra;

/**
 * 本项目 Redis key 的统一前缀。
 *
 * 所有 key 都以 {@code tcm:ehr:} 开头：令牌版本 / 登录失败计数 / 提交锁 / 词典重建锁 /
 * 启动探活 / 看板词频缓存都走这一套前缀，{@code INFO keyspace} 里本项目的 key 一眼可辨，
 * 也不会与同一个 Redis 库里的其它应用重名。
 *
 * 库号只配一处：StringRedisTemplate 与 RedissonClient 都读
 * {@code spring.data.redis.*}（见 RedissonConfig），缓存与分布式锁自动同库，
 * 不需要在 yml 里维护第二份地址配置。
 *
 * 新增 key 一律写 {@code RedisKeys.PREFIX + "业务段:..."}，不写字面量前缀。
 */
public final class RedisKeys {

    /** 统一前缀 */
    public static final String PREFIX = "tcm:ehr:";

    private RedisKeys() {
    }
}

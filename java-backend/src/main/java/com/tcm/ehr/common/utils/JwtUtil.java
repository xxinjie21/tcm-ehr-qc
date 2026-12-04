package com.tcm.ehr.common.utils;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.time.Duration;
import java.util.Date;
import java.util.concurrent.ThreadLocalRandom;

        /**
         * JWT 令牌工具：登录时签发，请求校验时解析出用户身份与角色。
         *
         * 令牌失效机制：JWT 本身无状态、签发后 24h 内一直有效，
         * 改密码或退出登录都不会让已发出去的令牌立刻作废。这里给每个用户维护一个
         * 令牌版本号（{@code tcm:ehr:auth:ver:{userId}}，存 Redis）：签发时把当前版本写进
         * 令牌的 ver claim，请求时比对——版本对不上即视为失效。
         *
         * 用版本号而不是「黑名单存 jti」：黑名单只增不减、Redis 内存无界；版本号
         * 每个用户只有一个整数，退出登录 / 改密码时 INCR 一次就作废该用户全部旧令牌。
         *
         * 可用性取舍（与 JwtInterceptor 对组织解析同一约定）：Redis 不可用时
         * 校验退回简单处理为「只看签名与有效期」，不抛异常——一次 Redis 抖动不该把全站打成 500。
         */
@Component
public class JwtUtil {

    /** 令牌版本号的 Redis key 前缀 */
    static final String VER_KEY = RedisKeys.PREFIX + "auth:ver:";

    /**
     * 版本号 TTL 相对令牌寿命的富余量：1 小时。
     *
     * 不变式是「版本号 key 的存活时间 &gt; 令牌寿命」——见 {@link #versionTtl}。
     */
    private static final long VER_TTL_SLACK_HOURS = 1;

    /** 版本号 TTL 的随机抖动上限（分钟，0 表示不加）：避免批量登出的一批 key 同时过期 */
    private static final int VER_TTL_JITTER_MINUTES = 10;

    /** 签名密钥（6 要求至少 32 字节） */
    @Value("${jwt.secret}")
    private String secret;

    /** 令牌有效期，默认 24 小时 */
    @Value("${jwt.expire-hours:24}")
    private long expireHours;

    private final StringRedisTemplate redis;

    /**
     * 派生好的签名 Key 缓存。
     *
     * secret 由 {@code @Value} 注入后不再变化，而验签是每请求热路径 ——
     * 每次重建都要重算一次字节数组并做长度校验，纯浪费。volatile 而非
     * {@code @PostConstruct}：注入顺序与首次使用之间不必建立额外约定，懒初始化即可。
     */
    private volatile Key cachedKey;

    public JwtUtil(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** 由配置密钥派生 HS256 签名 Key（首次派生后缓存；派生失败不缓存，下次仍抛同样异常） */
    private Key getKey() {
        Key k = cachedKey;
        if (k == null) {
            k = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
            cachedKey = k;
        }
        return k;
    }

    /** 签发令牌。 */
    public String generateToken(String userId, String username, String role) {
        Date now = new Date();
        // 1. 过期时间 = 当前时间 + 配置的有效期
        Date expiry = new Date(now.getTime() + expireHours * 3600 * 1000);
        // 2. 先把版本号 key 的存活时间续到覆盖这张令牌（见 anchorVersion），
        // 否则「从未作废过」的用户没有 key，等它将来过期后计数会从 1 重新开始，
        // 让更早的 ver=1 旧令牌重新匹配上 —— 也就是「作废被撤销」。
        anchorVersion(userId);
        // 3. 装载身份信息后签名；ver claim 让「退出登录 / 改密码」能作废旧令牌
        return Jwts.builder()
                .setSubject(userId)
                .claim("username", username)
                .claim("role", role)
                .claim("ver", currentVersion(userId))
                .setIssuedAt(now)
                .setExpiration(expiry)
                .signWith(getKey(), SignatureAlgorithm.HS256)
                .compact();
    }

    /** 解析令牌并校验签名与有效期，取出载荷。 */
    public Claims parseToken(String token) {
        return Jwts.parserBuilder()
                .setSigningKey(getKey())
                .build()
                .parseClaimsJws(token)
                .getBody();
    }

    /** 解析令牌并一次性完成「签名 / 有效期 / 令牌版本」三项校验。 */
    public Claims parseAndVerify(String token) {
        try {
            Claims claims = parseToken(token);
            // 1. 令牌版本与当前版本不一致 = 已被退出登录 / 改密码作废
            if (!versionMatches(claims.getSubject(), claims.get("ver"))) {
                return null;
            }
            return claims;
        } catch (Exception e) {
            // 2. 过期 / 签名不符 / 格式非法一律视为不可用；由拦截器统一回 401
            return null;
        }
    }

    // ------------------------------------------------------------ 令牌版本

    /**
     * 取用户当前令牌版本；无记录（从未作废过）时返回 "0"。
     *
     * Redis 不可用返回 {@code "0"}：此时签发的令牌带 ver=0，而校验也退回简单处理为
     * 「不比对版本」，自洽。见 {@link #versionMatches}。
     */
    String currentVersion(String userId) {
        try {
            String v = redis.opsForValue().get(VER_KEY + userId);
            return v == null ? "0" : v;
        } catch (Exception e) {
            return "0";
        }
    }

    /** 把该用户的版本号 key 续期到「覆盖本次签发的令牌」，不存在则落占位值 {@code "0"}。 */
    private void anchorVersion(String userId) {
        String key = VER_KEY + userId;
        try {
            // 1. ① key 已存在（作废过）：只续期，保持「key 比任何在飞的令牌活得久」
            if (Boolean.TRUE.equals(redis.expire(key, versionTtl()))) {
                return;
            }
            // 2. ② key 不存在（从未作废过）：落占位值 "0"，让计数有起点
            redis.opsForValue().setIfAbsent(key, "0", versionTtl());
        } catch (Exception e) {
            // 3. 退回简单处理：不写占位不影响本次登录，校验仍按「无 key = 未作废」处理
            org.slf4j.LoggerFactory.getLogger(JwtUtil.class)
                    .debug("[Auth] 令牌版本号占位写入失败 userId={}: {}", userId, e.getMessage());
        }
    }

    /** 版本号 key 的 TTL：{@code expireHours + 1} 小时，再加 0–10 分钟随机抖动。 */
    private Duration versionTtl() {
        int jitterMinutes = ThreadLocalRandom.current().nextInt(0, VER_TTL_JITTER_MINUTES + 1);
        return Duration.ofHours(expireHours + VER_TTL_SLACK_HOURS).plusMinutes(jitterMinutes);
    }

    /** 作废该用户全部已签发的令牌：令牌版本 +1。 */
    public void revokeAll(String userId) {
        try {
            String key = VER_KEY + userId;
            // 1. 原子自增 + 续期（INCR + PEXPIRE 一段脚本），key 不存在时 INCR 直接建成 1，
            // 与原来的「null + 1」语义一致。
            // 2. TTL 与签发路径同约定（含抖动）：作废同样会把 key 的存活时间推到
            // 「覆盖此刻所有在飞的令牌」之后，批量登出时也不会一批 key 同时过期。
            RedisLua.incrWithTtl(redis, key, versionTtl());
        } catch (Exception e) {
            // 3. Redis 不可用时无法作废；令牌仍在有效期内可继续用。退回简单处理记录，不抛异常阻断登出。
            org.slf4j.LoggerFactory.getLogger(JwtUtil.class)
                    .warn("[Auth] Redis 不可用，令牌作废失败 userId={}: {}", userId, e.getMessage());
        }
    }

    /**
     * 令牌里的版本是否等于当前版本。
     *
     * Redis 不可用时返回 {@code true}（退回简单处理放行）：否则一次 Redis 抖动会让
     * 全站所有已登录用户瞬间被踢下线。安全与可用性在此明确取舍为「可用优先」。
     */
    boolean versionMatches(String userId, Object verClaim) {
        try {
            String current = redis.opsForValue().get(VER_KEY + userId);
            if (current == null) {
                // 从未作废过：任何带 ver 的令牌都应视为有效
                return true;
            }
            String tokenVer = verClaim == null ? "0" : String.valueOf(verClaim);
            return current.equals(tokenVer);
        } catch (Exception e) {
            // 退回简单处理放行是「可用优先」的取舍，但它同时意味着**已作废的令牌在此期间仍可用**。
            return true;
        }
    }
}

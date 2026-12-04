package com.tcm.ehr.common;

import com.tcm.ehr.common.infra.RedisKeys;
import com.tcm.ehr.common.infra.StatsCache;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 结构守护：两条「一处定义、各处引用」的铁律，靠测试而不是靠评审记住。
 *
 * <p>1. <b>线程池只有一个出处</b>（{@code AsyncConfig}）。散落的手写池没人统一关停，
 * 也没人统一设成可丢弃/有界，长跑进程里就是慢泄漏。本轮已经把 StatsCache / ReportWarmup
 * 的自建池收口过一次，这条测试防的是下一次。</p>
 *
 * <p>2. <b>Redis 键前缀字面量只有一个出处</b>（{@code RedisKeys.PREFIX}）。键不带前缀，
 * 共用实例上的 {@code INFO keyspace} 就分不清哪些是本项目的，清库时也无从下手。
 * 只查带引号的字面量，注释里为了讲清键结构写的 {@code tcm:ehr:...} 不算。</p>
 */
class StructureGuardTest {

    private static final Pattern POOL = Pattern.compile("new ThreadPoolExecutor\\(|Executors\\.new");
    private static final Pattern KEY_PREFIX = Pattern.compile("\"tcm:ehr:");

    @Test
    @DisplayName("线程池只能在 AsyncConfig 里创建，其它类一律注入")
    void threadPoolsOnlyInAsyncConfig() throws IOException {
        List<String> offenders = scan(POOL, "common/config/AsyncConfig.java");
        assertTrue(offenders.isEmpty(),
                "线程池统一由 AsyncConfig 提供（含可丢弃池），不要在业务类里自己 new：\n" + String.join("\n", offenders));
    }

    @Test
    @DisplayName("Redis 键前缀字面量只能在 RedisKeys 里出现")
    void redisKeyPrefixOnlyInRedisKeys() throws IOException {
        List<String> offenders = scan(KEY_PREFIX, "common/infra/RedisKeys.java");
        assertTrue(offenders.isEmpty(),
                "Redis 键必须用 RedisKeys.PREFIX 拼，不要写字面量：\n" + String.join("\n", offenders));
    }

    private static List<String> scan(Pattern pattern, String allowedSuffix) throws IOException {
        Path root = Path.of("src", "main", "java");
        assertTrue(Files.isDirectory(root), "找不到 " + root.toAbsolutePath() + "（测试的工作目录应是 java-backend）");

        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String rel = root.relativize(f).toString().replace('\\', '/');
                if (rel.endsWith(allowedSuffix)) {
                    continue;
                }
                String text = Files.readString(f, StandardCharsets.UTF_8);
                Matcher m = pattern.matcher(text);
                while (m.find()) {
                    int line = (int) text.substring(0, m.start()).chars().filter(c -> c == '\n').count() + 1;
                    offenders.add(rel + ":" + line + " → " + m.group());
                }
            }
        }
        return offenders;
    }
}

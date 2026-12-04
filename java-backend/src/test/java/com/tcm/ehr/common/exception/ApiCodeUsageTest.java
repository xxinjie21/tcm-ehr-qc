package com.tcm.ehr.common.exception;

import com.tcm.ehr.common.api.ResourceNotFoundException;
import com.tcm.ehr.common.api.ApiCode;
import com.tcm.ehr.common.api.BusinessException;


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
 * 错误码出处守护：{@code src/main/java} 里不得再出现"硬编码的业务码字面量"。
 *
 * <p>为什么需要这条测试：{@link ApiCode} 建好之后，真正会让它白建的是**下一个人**顺手写
 * {@code new BusinessException(4001, ...)}。评审只能管住当次改动，测试能管住以后每一次编译。
 * 扫的是源码文本而不是字节码，因为要拦的正是"还没被调用起来"的那一行。</p>
 *
 * <p>只查三种构造形态（本项目所有业务码都从这三处出口）：
 * {@code BusinessException(数字}、{@code ResourceNotFoundException(数字}、
 * {@code error(HttpStatus.X, 数字}。HTTP 状态本身（{@code HttpStatus.BAD_REQUEST}）不在此列。</p>
 */
class ApiCodeUsageTest {

    /** 允许出现数字码的文件：常量表自身，与「异常类自己的默认码」 */
    private static final List<String> ALLOWED = List.of(
            "common/exception/ApiCode.java",
            "common/exception/ResourceNotFoundException.java");

    private static final Pattern HARDCODED = Pattern.compile(
            "(?:BusinessException|ResourceNotFoundException)\\(\\s*\\d"
                    + "|error\\(HttpStatus\\.[A-Z_]+,\\s*\\d");

    @Test
    @DisplayName("main 源码里不得硬编码业务错误码，一律取 ApiCode 常量")
    void noHardcodedCodes() throws IOException {
        Path root = Path.of("src", "main", "java");
        assertTrue(Files.isDirectory(root), "找不到 " + root.toAbsolutePath() + "（测试的工作目录应是 java-backend）");

        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String rel = root.relativize(f).toString().replace('\\', '/');
                if (ALLOWED.stream().anyMatch(rel::endsWith)) {
                    continue;
                }
                String text = Files.readString(f, StandardCharsets.UTF_8);
                Matcher m = HARDCODED.matcher(text);
                while (m.find()) {
                    int line = (int) text.substring(0, m.start()).chars().filter(c -> c == '\n').count() + 1;
                    offenders.add(rel + ":" + line + " → " + m.group());
                }
            }
        }
        assertTrue(offenders.isEmpty(),
                "业务错误码必须取 ApiCode 常量（新增含义就加常量，不要写字面量）：\n" + String.join("\n", offenders));
    }
}

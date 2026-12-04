package com.tcm.ehr.common.utils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

        /**
         * 摘要工具：MessageDigest → 小写十六进制串。
         *
         * {@link RecordUtil#md5Hex}（病历去重哈希）与 ReviewTaskUtil.fingerprint
         * （复核读时指纹）原各写一份「取 MessageDigest → digest → HexFormat → NoSuchAlgorithmException
         * 后备」，统一到此处一处实现。
         *
         * 刻意不用 Spring 的 DigestUtils 统一：它只有 MD5 系列、没有 SHA-256
         * （javap 实证），覆盖不了复核指纹那一路。
         */
public final class DigestUtil {

    private DigestUtil() {
    }

    /** 对 {@code UTF-8} 编码的文本求摘要，返回小写十六进制串。 */
    public static String hex(String algorithm, String text) {
        try {
            MessageDigest md = MessageDigest.getInstance(algorithm);
            return HexFormat.of().formatHex(md.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(algorithm + " 算法不可用", e);
        }
    }
}

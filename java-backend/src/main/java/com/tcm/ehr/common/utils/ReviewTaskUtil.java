package com.tcm.ehr.common.utils;

import java.time.LocalDateTime;

        /**
         * 复核任务工具。
         *
         * 无后台定时任务：超时仅由前端/出参计算属性做视觉提醒，不自动流转任务状态。
         *
         * 读时指纹：复核页读病历详情时由服务端按本类算一个内容哈希，
         * 提交时原样带回；写库前重算比对，不一致即 409 —— 防的是「甲读、乙读、甲先提交、
         * 乙后提交把甲的修正悄悄覆盖」的 lost update。
         */
public final class ReviewTaskUtil {

    private ReviewTaskUtil() {
    }

    /** 是否已超复核截止时间（deadlineTime 为空视为未超时） */
    public static boolean isOverdue(LocalDateTime deadlineTime) {
        return deadlineTime != null && LocalDateTime.now().isAfter(deadlineTime);
    }

    /** 复核提交的读时指纹。 */
    public static String fingerprint(String structuredData, Integer score, String grade) {
        String raw = (structuredData == null ? "" : structuredData) + "\u0000"
                + (score == null ? "" : score) + "\u0000"
                + (grade == null ? "" : grade);
        return DigestUtil.hex("SHA-256", raw);
    }
}

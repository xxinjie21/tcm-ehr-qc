package com.tcm.ehr.common.utils;

import com.tcm.ehr.domain.po.Record;

        /**
         * 病历公共工具。
         *
         * 原始文本去重哈希约定由数据清洗（GovernanceServiceImpl）与病历导入
         * （RecordServiceImpl）共用，避免两处各写一份导致去重标准漂移。
         */
public final class RecordUtil {

    private RecordUtil() {
    }

    /** 按属性名取病历的列值（空白视作无值）。 */
    public static String column(Record r, String field) {
        if (r == null || field == null) {
            return null;
        }
        String v = switch (field) {
            case "registrationNo" -> r.getRegistrationNo();
            case "outpatientNo" -> r.getOutpatientNo();
            case "gender" -> r.getGender();
            case "age" -> r.getAge();
            case "westernDiagnosis" -> r.getWesternDiagnosis();
            case "tcmDiagnosis" -> r.getTcmDiagnosis();
            case "presentIllness" -> r.getPresentIllness();
            case "chiefComplaint" -> r.getChiefComplaint();
            case "selfReport" -> r.getSelfReport();
            case "inspection" -> r.getInspection();
            case "pulse" -> r.getPulse();
            case "tongue" -> r.getTongue();
            case "physicalExam" -> r.getPhysicalExam();
            case "pattern" -> r.getPattern();
            case "prescription" -> r.getPrescription();
            case "followUp" -> r.getFollowUp();
            case "treatmentEffect" -> r.getTreatmentEffect();
            // 1. 这两个 case 原先只有 QcScorer 那份有（本次统一的由来）
            case "department" -> r.getDepartment();
            case "doctorId" -> r.getDoctorId();
            default -> null;
        };
        // 2. 空白视作无值，避免把空格当内容做存在性判断
        return v == null || v.isBlank() ? null : v.trim();
    }

    /** 原始文本哈希（21 字段固定顺序拼接 → MD5(UTF-8) 32 位十六进制），用于去重。 */
    public static String textHash(Record r) {
        StringBuilder sb = new StringBuilder(256);
        appendField(sb, r.getRegistrationNo());
        appendField(sb, r.getOutpatientNo());
        appendField(sb, r.getGender());
        appendField(sb, r.getAge());
        appendField(sb, r.getWesternDiagnosis());
        appendField(sb, r.getTcmDiagnosis());
        appendField(sb, r.getPresentIllness());
        appendField(sb, r.getChiefComplaint());
        appendField(sb, r.getSelfReport());
        appendField(sb, r.getInspection());
        appendField(sb, r.getPulse());
        appendField(sb, r.getTongue());
        appendField(sb, r.getPhysicalExam());
        appendField(sb, r.getPattern());
        appendField(sb, r.getPrescription());
        appendField(sb, r.getFollowUp());
        appendField(sb, r.getTreatmentEffect());
        appendField(sb, r.getDepartment());
        appendField(sb, r.getDoctorId());
        appendField(sb, r.getVisitCount() == null ? null : String.valueOf(r.getVisitCount()));
        // 1. 接诊时间先截到秒再参与哈希：visit_time 列是 DATETIME（无小数秒），
        // 直接 toString 会把亚秒带上，于是「入库前算的哈希」与「从库读回重算的哈希」
        // 不相等 —— 去重预筛失效，还会撞唯一键
        appendField(sb, r.getVisitTime() == null ? null : r.getVisitTime().withNano(0).toString());
        return md5Hex(sb.toString());
    }

    /**
     * 追加一个字段：{@code 长度:值;}。长度前缀保证拼接严格可逆 ——值里含分隔符（{@code :} / {@code ;}）
     * 也不会造成字段边界串扰。
     */
    private static void appendField(StringBuilder sb, String s) {
        String v = nvl(s);
        sb.append(v.length()).append(':').append(v).append(';');
    }

    /** MD5(UTF-8) → 32 位小写十六进制 */
    public static String md5Hex(String s) {
        return DigestUtil.hex("MD5", s);
    }

    /** null 转空串并去空白 */
    private static String nvl(String s) {
        return s == null ? "" : s.trim();
    }
}

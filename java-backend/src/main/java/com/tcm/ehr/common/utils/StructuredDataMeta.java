package com.tcm.ehr.common.utils;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

        /**
         * 结构化数据写入数据库前的元信息打点。
         *
         * 在 structured_data JSON 顶层写入保留键 _meta，记录该份结构化数据
         * 依据哪一版术语词典产生，供前端展示"参照词典版本 xxx"（可追溯）。
         *
         * 为什么安全：所有下游消费者（StatsServiceImpl / QcScorer）都按
         * 指定 key 取实体（如 {@code data.get("patternList")}），不遍历全 key，故 _meta
         * 不会被当成实体或词频统计进去；前端 StructuredDataCard 也按固定分区渲染。
         */
public final class StructuredDataMeta {

    /** 保留键 */
    public static final String META_KEY = "_meta";

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private StructuredDataMeta() {
    }

    /** 人工修改标记的字段名（true） */
    public static final String KEY_MANUAL = "manuallyEdited";
    /** 人工修改的操作人 */
    public static final String KEY_EDITED_BY = "editedBy";
    /** 人工修改的时间 */
    public static final String KEY_EDITED_AT = "editedAt";

    /** 给结构化数据 JSON 打上词典版本元信息（自动流程：抽取 / 清洗）。 */
    public static String stamp(ObjectMapper mapper, String json, String dictVersion,
                               Integer dictTermCount) {
        // 1. 没内容或没版本号就不打点，原样返回
        if (json == null || json.isBlank() || dictVersion == null || dictVersion.isBlank()) {
            return json;
        }
        try {
            // 2. 解析后塞 _meta（版本 + 打点时刻 + 词条数），再序列化回去
            Map<String, Object> data = mapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
            data.put(META_KEY, metaOf(dictVersion, dictTermCount));
            return mapper.writeValueAsString(data);
        } catch (Exception e) {
            // 3. 打点失败原样返回：宁可没有版本信息，也不能弄丢结构化数据本身
            return json;
        }
    }

    /** 给已解析的结构化数据 Map 打上词典版本元信息（自动流程：抽取 / 清洗）。 */
    public static String stamp(ObjectMapper mapper, Map<String, Object> data, String dictVersion,
                               Integer dictTermCount) {
        // 1. 没有数据就没有可打点的对象
        if (data == null) {
            return null;
        }
        try {
            // 2. 有版本号才塞 _meta；没有就只把已解析的结构原样序列化回去
            if (dictVersion != null && !dictVersion.isBlank()) {
                data.put(META_KEY, metaOf(dictVersion, dictTermCount));
            }
            return mapper.writeValueAsString(data);
        } catch (Exception e) {
            // 3. 序列化失败返回 null：调用方跳过回写，绝不把 null 当结构化数据写入数据库
            return null;
        }
    }

    /** 给结构化数据 JSON 打上人工修改标记（人工流程：复核提交 / 手工改结构化数据）。 */
    public static String stampManual(ObjectMapper mapper, String json, String editedBy) {
        if (json == null || json.isBlank()) {
            return json;
        }
        try {
            Map<String, Object> data = mapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
            data.put(META_KEY, metaOfManual(editedBy));
            return mapper.writeValueAsString(data);
        } catch (Exception e) {
            // 1. 打点失败不能丢数据：宁可没有人工修改标记
            return json;
        }
    }

    /** 词典版本元信息（版本串 + 打点时刻 + 可选词条数）；组装逻辑只此一处 */
    private static Map<String, Object> metaOf(String dictVersion, Integer dictTermCount) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("dictVersion", dictVersion);
        meta.put("dictCapturedAt", LocalDateTime.now().withNano(0).format(TS));
        if (dictTermCount != null) {
            meta.put("dictTermCount", dictTermCount);
        }
        return meta;
    }

    /** 人工修改元信息（三要素）；stampManual 用，替换而非合并整个 _meta */
    private static Map<String, Object> metaOfManual(String editedBy) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put(KEY_MANUAL, true);
        meta.put(KEY_EDITED_BY, editedBy);
        meta.put(KEY_EDITED_AT, LocalDateTime.now().withNano(0).format(TS));
        return meta;
    }

    /** 读出这份结构化数据是否含人工修改。 */
    public static boolean isManuallyEdited(ObjectMapper mapper, String json) {
        if (json == null || json.isBlank()) {
            return false;
        }
        try {
            Map<String, Object> data = mapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
            Object metaObj = data.get(META_KEY);
            if (!(metaObj instanceof Map<?, ?> meta)) {
                return false;
            }
            return asBoolean(meta.get(KEY_MANUAL));
        } catch (Exception e) {
            return false;
        }
    }

    /** JSON 里的 true / 1 / "true" 都算真（不同序列化器可能写出数字或字符串） */
    private static boolean asBoolean(Object v) {
        if (v instanceof Boolean b) {
            return b;
        }
        if (v instanceof Number n) {
            return n.intValue() != 0;
        }
        return v != null && Boolean.parseBoolean(String.valueOf(v));
    }
}

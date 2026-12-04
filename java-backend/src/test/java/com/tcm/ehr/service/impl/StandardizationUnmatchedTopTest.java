package com.tcm.ehr.service.impl;

import com.tcm.ehr.common.entity.NormLevel;

import tools.jackson.databind.ObjectMapper;
import com.tcm.ehr.domain.po.Record;
import com.tcm.ehr.domain.vo.StandardizationReportVO;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 批次 2（2026-10-05）：未归一词表缺口 TOP-N 明细（{@code unmatched.top}）的行为约束。
 *
 * <p>为什么要有这层测试：{@code top} 是给前端「先补哪几个词」用的输入。若它把
 * 「抽取碎片」「错放的脉象舌象」也混进来，用户照着补就会把噪声写进词典 —— 比没有这个入口更糟。
 * 因此这里锁死三件事：① 只收「词表缺口」一类；② 按出现次数降序；③ 最多 15 条。</p>
 *
 * <p>实现方式：{@code unmatched(...)} 是私有方法，用反射直接调用；服务是构造注入（无无参构造），
 * 故用 Mockito 造实例（Objenesis 绕过构造），再按字段类型反射注入 ObjectMapper。
 * 词表缺口项一律用**合成长词**（不含医学关键字、长度超过碎片阈值），避免猜测体征关键字表。</p>
 */
class StandardizationUnmatchedTopTest {

    private static final String LONG_PREFIX = "测试词甲乙丙丁戊";

    @Test
    void topKeepsOnlyDictionaryGapOrderedByCountCappedAtFifteen() throws Exception {
        StandardizationReportServiceImpl svc = Mockito.mock(StandardizationReportServiceImpl.class);
        ObjectMapper mapper = injectObjectMapper(svc);

        // 16 个不同的长词（=> 词表缺口），出现次数依次 16,15,...,1；另加 1 个短碎片（应被排除）
        List<Record> records = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            records.add(recordWithRepeats(LONG_PREFIX + String.format("%02d", i), 16 - i));
        }
        records.add(recordWithRepeats("短", 9));

        StandardizationReportVO.UnmatchedBreakdown b =
                invokeUnmatched(svc, rowsOf(mapper, records), Collections.emptySet());

        Map<String, Integer> top = b.getTop();
        assertNotNull(top, "top 不应为 null");
        assertEquals(15, top.size(), "上限应为 15（16 个缺口词只保留 15 个）");

        List<String> keys = new ArrayList<>(top.keySet());
        assertEquals(LONG_PREFIX + "00", keys.get(0), "应按次数降序，最高频在最前");
        assertEquals(16, top.get(LONG_PREFIX + "00"), "最高频项次数应为 16");
        assertEquals(2, top.get(LONG_PREFIX + "14"), "第 15 名次数应为 2");
        assertFalse(top.containsKey(LONG_PREFIX + "15"), "第 16 名应被上限截掉");

        assertFalse(top.containsKey("短"), "抽取碎片不得进入可行动清单");
        assertTrue(b.getTotal() > 0, "总未归一条数应照常统计（碎片计入 total）");
        assertTrue(b.getFragment() > 0, "碎片应计入 fragment 分项");
        assertEquals(136, b.getDictionaryGap(), "缺口分项应为 16+15+...+1 = 136");
    }

    @Test
    void unmatchedTopSeparatesInferredHits() throws Exception {
        // 复用本文件既有的反射夹具：injectObjectMapper / rowsOf / invokeUnmatched
        StandardizationReportServiceImpl svc = Mockito.mock(StandardizationReportServiceImpl.class);
        ObjectMapper mapper = injectObjectMapper(svc);

        // symptoms：① 未命中(normLevel=null) ② L1 精确命中 ③ L2 包含命中
        Record r = new Record();
        r.setStructuredData("{\"symptoms\":["
                + "{\"content\":\"词表外长词甲乙丙丁戊\",\"normLevel\":null},"
                + "{\"content\":\"带下\",\"normLevel\":1},"
                + "{\"content\":\"带下量多\",\"normLevel\":2}]}");

        StandardizationReportVO.UnmatchedBreakdown b =
                invokeUnmatched(svc, rowsOf(mapper, List.of(r)), Collections.emptySet());

        // 未命中只统计 normLevel==null 的那条（L1/L2 都是命中，不算未命中）
        assertEquals(1, b.getTotal(), "只有 normLevel=null 计入未命中");
        assertTrue(b.getTop().containsKey("词表外长词甲乙丙丁戊"), "真正的词表缺口才进 TopN");
        assertFalse(b.getTop().containsKey("带下量多"), "L2 推断命中不得混进词表缺口清单");
        // G3：新增 inferred（与 top 同型的 Map），承接「靠 L2/L3 猜中」的实体，供别名补录
        assertNotNull(b.getInferred(), "G3：inferred 不应为 null");
        assertEquals(1, b.getInferred().getOrDefault("带下量多", 0),
                "L2 命中应单列到 inferred，且带出现次数：" + b.getInferred());
        assertFalse(b.getInferred().containsKey("带下"), "L1 精确命中不进 inferred（无需人工确认）");
    }

    // ---------- 辅助 ----------

    private static Record recordWithRepeats(String content, int times) {
        StringBuilder items = new StringBuilder();
        for (int i = 0; i < times; i++) {
            if (items.length() > 0) {
                items.append(',');
            }
            items.append("{\"content\":\"").append(content).append("\",\"normLevel\":null}");
        }
        Record r = new Record();
        r.setStructuredData("{\"symptoms\":[" + items + "]}");
        return r;
    }

    /** 服务用 ObjectMapper 解析 structuredData；按类型找到并注入，免依赖字段名。返回注入的实例供测试造行。 */
    @Test
    void topExcludesInquirySentences() throws Exception {
        // 复现真实数据的频次结构：问诊整句频次远高于真实症状缺口
        // 实测前 8 名被 大便日一行(469)/大便成形(410)/小便色略黄(216) 占满，
        // 而「上下楼梯特别疼」这类真症状词排在 84 名之后 —— 只取前 8 的待办里永远看不到。
        StandardizationReportServiceImpl svc = Mockito.mock(StandardizationReportServiceImpl.class);
        ObjectMapper mapper = injectObjectMapper(svc);

        List<Record> records = new ArrayList<>();
        // 高频问诊整句（不应进「最该先补」）
        records.add(recordWithRepeats("大便日一行", 12));
        records.add(recordWithRepeats("大便成形", 10));
        records.add(recordWithRepeats("小便色略黄", 9));
        records.add(recordWithRepeats("夜寐一般", 8));
        records.add(recordWithRepeats("饮水多", 7));
        // 低频真实症状缺口（应进「最该先补」，即便频次被问诊整句压过）
        records.add(recordWithRepeats("上下楼梯特别疼", 2));
        records.add(recordWithRepeats("膝盖酸酸的没力气", 1));

        StandardizationReportVO.UnmatchedBreakdown b =
                invokeUnmatched(svc, rowsOf(mapper, records), Collections.emptySet());

        Map<String, Integer> top = b.getTop();
        // ① 问诊整句一律不得进入可行动清单
        assertFalse(top.containsKey("大便日一行"), "问诊整句「大便日一行」不是症状词表缺口，不得进 top");
        assertFalse(top.containsKey("大便成形"), "「大便成形」是二便问诊描述，不得进 top");
        assertFalse(top.containsKey("小便色略黄"), "「小便色略黄」是小便问诊描述，不得进 top");
        assertFalse(top.containsKey("夜寐一般"), "「夜寐一般」是睡眠问诊描述，不得进 top");
        assertFalse(top.containsKey("饮水多"), "「饮水多」是饮水问诊描述，不得进 top");
        // ② 真实症状缺口必须可见（不被问诊整句挤掉）
        assertEquals(2, top.size(), "top 应只剩两条真实症状缺口");
        assertEquals(2, top.get("上下楼梯特别疼"), "真实症状缺口应进 top 且保留次数");
        assertTrue(top.containsKey("膝盖酸酸的没力气"), "低频真实症状缺口也应可见");
        // ③ 分项计数（2026-10-21 口径变更）：问诊整句不再计入 dictionaryGap，
        //    而是单列到 inquiryFragment —— 让「词表缺口」只含真正该补的词，
        //    否则报告会声称「词表缺 N 条」，而补词表根本解决不了问诊那批。
        //    本用例 5 个问诊词共 12+10+9+8+7 = 46 条，2 个真症状缺口 2+1 = 3 条。
        assertEquals(3, b.getDictionaryGap(), "dictionaryGap 只剩两条真症状缺口（2+1=3）");
        assertEquals(46, b.getInquiryFragment(),
                "问诊整句应单列到 inquiryFragment（12+10+9+8+7=46），不再混进词表缺口");
        // ④ 分项之和必须仍等于未归一总数（拆桶不能丢数据）
        assertEquals(b.getTotal(),
                b.getDictionaryGap() + b.getInquiryFragment() + b.getProcessDesc()
                        + b.getMisrouted() + b.getPhysicalSign() + b.getFragment(),
                "各分项之和必须等于 total —— 拆桶只改归属，不得丢失或重复计数");
    }

    private static ObjectMapper injectObjectMapper(StandardizationReportServiceImpl svc) throws Exception {
        ObjectMapper mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        for (Class<?> c = StandardizationReportServiceImpl.class; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (ObjectMapper.class.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    f.set(svc, mapper);
                    return mapper;
                }
            }
        }
        throw new IllegalStateException("未找到 ObjectMapper 字段");
    }

    /**
     * 构造报告行：解析口径与生产入口（{@code toRows}）一致 —— 每条 structured_data 只解析一次。
     *
     * <p>A1/T2 之后 {@code unmatched} 收的是 {@code Row} 而不是 {@code Record}，故这里要先成行。</p>
     */
    @SuppressWarnings("unchecked")
    private static List<StandardizationReportServiceImpl.Row> rowsOf(ObjectMapper mapper, List<Record> records)
            throws Exception {
        List<StandardizationReportServiceImpl.Row> rows = new ArrayList<>(records.size());
        for (Record r : records) {
            String sd = r.getStructuredData();
            Map<String, Object> parsed = (sd == null || sd.isBlank()) ? null : mapper.readValue(sd, Map.class);
            rows.add(new StandardizationReportServiceImpl.Row(r, parsed, null));
        }
        return rows;
    }

    private static StandardizationReportVO.UnmatchedBreakdown invokeUnmatched(
            StandardizationReportServiceImpl svc, List<StandardizationReportServiceImpl.Row> rows,
            Set<String> symptomTerms) throws Exception {
        Method m = StandardizationReportServiceImpl.class
                .getDeclaredMethod("unmatched", List.class, Set.class);
        m.setAccessible(true);
        return (StandardizationReportVO.UnmatchedBreakdown) m.invoke(svc, rows, symptomTerms);
    }
}

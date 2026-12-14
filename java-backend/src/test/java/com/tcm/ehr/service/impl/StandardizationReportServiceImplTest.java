package com.tcm.ehr.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.tcm.ehr.common.infra.StatsCache;
import com.tcm.ehr.domain.dto.FiltersDTO;
import com.tcm.ehr.domain.po.Record;
import com.tcm.ehr.domain.vo.StandardizationReportVO;
import com.tcm.ehr.mapper.RecordMapper;
import com.tcm.ehr.service.IDictionaryTermStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import java.time.LocalDateTime;
import java.util.function.Supplier;

/**
 * 标准化质量报告的分类逻辑测试。
 *
 *
 * 报告的价值全在「把未归一拆成四类并各自归责」上：碎片/错放是抽取侧的责任，
 *
 * dictionaryGap 才是补词表能解决的。混在一起看会误判成「词表不够」，
 * 于是把力气花在对的地方 —— 这是本测试要守住的核心。
 */
class StandardizationReportServiceImplTest {

    private RecordMapper recordMapper;
    private StatsCache statsCache;
    private StandardizationReportServiceImpl svc;
    /** 缓存 loader 的实际产物（stub 直通时记下），供预热用例断言「真的算了数」 */
    private Object lastCachedValue;

    @BeforeEach
    void setUp() {
        recordMapper = mock(RecordMapper.class);
        // 词表读路径 mock 成空，让本测试专注乙类的四类拆分；
        // 甲类词典质量依赖真实词表，不在本测试范围
        IDictionaryTermStore termStore = mock(IDictionaryTermStore.class);
        when(termStore.readEffectiveAll(any())).thenReturn(Map.of());
        // 直通 StatsCache：getOrLoadSwr 直接调 loader（绕过 Redis），让本测试聚焦报告计算逻辑
        // （报告走 SWR 变体：陈旧时后台重算，这里同步直通，验证的仍是同一份现算体）
        // 参数位置：kind, keyParams, salt, viewScope, baseTtl, loader, type ⇒ loader 在下标 5
        statsCache = mock(StatsCache.class);
        when(statsCache.getOrLoadSwr(any(), any(), any(), any(), any(), any(), any()))
                .thenAnswer(inv -> {
                    Object value = ((Supplier<?>) inv.getArgument(5)).get();
                    lastCachedValue = value;
                    return value;
                });
        svc = new StandardizationReportServiceImpl(recordMapper, termStore,
                new tools.jackson.databind.ObjectMapper(), statsCache);

        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setAttribute("currentUserId", "u-1");
        req.setAttribute("currentOrgId", "org-A");
        req.setAttribute("currentOrgRole", "member");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));
    }

    @AfterEach
    void clear() {
        RequestContextHolder.resetRequestAttributes();
    }

    private static String entity(String content, String sourceText, boolean normalized) {
        String norm = normalized ? ",\"normLevel\":1" : "";
        return "{\"content\":\"" + content + "\",\"sourceText\":\"" + sourceText + "\"" + norm + "}";
    }

    private void givenRecords(String structuredData) {
        Record r = new Record();
        r.setId("r1");
        r.setOrgId("org-A");
        r.setScore(95);
        r.setStructuredData(structuredData);
        r.setQcResults("{\"score\":95,\"deductions\":[{\"type\":\"术语未标准化\",\"points\":5}]}");
        // 归一率类统计只看质控合格病历（2026-10-21 口径修正），测试数据须显式标合格
        r.setGrade("合格");
        r.setChiefComplaint("失眠3月");
        r.setSelfReport("我这两天睡不着，浑身没力气");
        when(recordMapper.selectList(any())).thenReturn(new ArrayList<>(List.of(r)));
    }

    /** 造一条带接诊时间的病历，用于时间维度测试 */
    private static Record recordAt(String id, String visitTime) {
        Record r = new Record();
        r.setId(id);
        r.setOrgId("org-A");
        r.setScore(95);
        r.setStructuredData("{\"symptoms\":[]}");
        r.setQcResults("{\"score\":95,\"deductions\":[]}");
        r.setGrade("合格");
        r.setVisitTime(LocalDateTime.parse(visitTime.replace(" ", "T")));
        return r;
    }

    private void givenTimedRecords(Record... records) {
        when(recordMapper.selectList(any())).thenReturn(new ArrayList<>(List.of(records)));
    }

    @Test
    @DisplayName("未归一实体被拆成四类，且 dictionaryGap 只归词表侧")
    void unmatchedSplitIntoFourBuckets() {
        givenRecords("{\"symptoms\":["
                + entity("双", "双", false) + ","                    // 碎片（1 字，无主）
                + entity("脉细数", "脉细数", false) + ","            // 分类错放
                + entity("腹部压痛", "腹部压痛", false) + ","        // 体征错放
                + entity("神疲乏力", "神疲乏力", false) + ","        // 词表缺口
                + entity("发热", "发热", true) + "]}");               // 已归一，不计入

        StandardizationReportVO.UnmatchedBreakdown b = svc.report().getUnmatched();

        assertEquals(4, b.getTotal(), "只统计未归一的 4 条，已归一的发热不计入");
        assertEquals(1, b.getFragment(), "「双」孤字 → 抽取碎片");
        assertEquals(1, b.getMisrouted(), "「脉细数」以脉开头 → 分类错放");
        assertEquals(1, b.getPhysicalSign(), "「腹部压痛」含压痛 → 体征错放");
        assertEquals(1, b.getDictionaryGap(), "「神疲乏力」是标准词但词表没有 → 词表缺口");
    }

    @Test
    @DisplayName("两字体征「压痛」归体征错放，不因字少被误判成抽取碎片")
    void twoCharPhysicalSignIsNotFragment() {
        // 「压痛」只有 2 个字，按「长度 ≤ 2 = 碎片」判会归错责：
        // 它其实被完整抽出来了，只是放错了数组，该修的是分类路由而非抽取截断
        givenRecords("{\"symptoms\":[" + entity("压痛", "压痛", false) + "]}");

        StandardizationReportVO.UnmatchedBreakdown b = svc.report().getUnmatched();

        assertEquals(1, b.getPhysicalSign(), "「压痛」是具名体征，应归体征错放");
        assertEquals(0, b.getFragment(), "不应因字少被误判成抽取碎片");
    }

    @Test
    @DisplayName("体征优先于脉/舌判定（压痛不会被误归为分类错放）")
    void physicalSignBeatsMisroute() {
        givenRecords("{\"symptoms\":["
                + entity("脉压痛", "脉压痛", false) + "]}");

        StandardizationReportVO.UnmatchedBreakdown b = svc.report().getUnmatched();

        assertEquals(1, b.getPhysicalSign(), "含「压痛」应归体征错放");
        assertEquals(0, b.getMisrouted(), "不应同时计入分类错放");
    }

    @Test
    @DisplayName("无前缀舌脉要素归分类错放，但前缀撞车的真症状不能误判")
    void prefixlessPulseTongueIsMisroutedButOverlappingPrefixesAreNot() {
        // 尺/寸/关、尖/根/苔 是脉诊三部与舌诊专名，症状域不会出现，且不限字数；
        // 但 关节/尺肤/苔藓/尖锐 是首字撞上的症状域真词，一律不能误判
        givenRecords("{\"symptoms\":["
                + entity("尺沉", "尺沉", false) + ","
                + entity("寸浮", "寸浮", false) + ","
                + entity("尖红", "尖红", false) + ","
                + entity("苔薄白", "苔薄白", false) + ","
                + entity("根部略厚腻", "根部略厚腻", false) + ","
                + entity("关节痛", "关节痛", false) + ","
                + entity("关节屈伸不利", "关节屈伸不利", false) + ","
                + entity("尺肤热", "尺肤热", false) + ","
                + entity("苔藓", "苔藓", false) + ","
                + entity("尖锐声", "尖锐声", false) + "]}");

        StandardizationReportVO.UnmatchedBreakdown b = svc.report().getUnmatched();

        assertEquals(5, b.getMisrouted(), "省略前缀的脉舌要素（含 3 字以上）应归分类错放");
        assertEquals(4, b.getDictionaryGap(),
                "关节痛/关节屈伸不利/尺肤热/尖锐声 是规范症状，应归词表缺口而非错放");
        assertEquals(1, b.getFragment(), "「苔藓」只有 2 字落入碎片桶，但绝不能算错放");
    }

    /** 含非汉字的抽取噪声（「关尺>寸」这类夹了比较符号的）不算错放，与抽取侧同口径 */
    @Test
    @DisplayName("夹了比较符号的抽取噪声不算脉/舌错放")
    void noisyContentWithSymbolIsNotMisrouted() {
        givenRecords("{\"symptoms\":[" + entity("关尺>寸", "关尺>寸", false) + "]}");

        StandardizationReportVO.UnmatchedBreakdown b = svc.report().getUnmatched();

        assertEquals(0, b.getMisrouted(), "非汉字噪声不是舌脉要素，算错放会让报告数字虚高");
    }

    @Test
    @DisplayName("可归一实体归一率：排除抽取缺陷，词表缺口算失败")
    void normalizableRateExcludesExtractionDefectsOnly() {
        // 2026-10-21 口径修正：原断言「词表里没有的不进分母」会让分子恒等于分母（恒 100%），
        // 该指标失去意义。现改为「只排除抽取缺陷」—— 词表缺口是最该被看到的失败，须留在分母。
        givenRecords("{\"symptoms\":["
                + entity("发热", "发热", true) + ","                    // 已归一
                + entity("神疲乏力", "神疲乏力", false) + ","           // 未归一（词表缺口）
                + entity("不受按", "不受按", false) + ","               // 抽取缺陷：脉诊手法
                + entity("大便日一行", "大便日一行", false) + "]}");   // 抽取缺陷：问诊整句

        StandardizationReportVO.NormalizableRate r = svc.report().getNormalizable();

        assertEquals(2, r.getDenominator(),
                "分母应为 2 —— 两条抽取缺陷不计入症状，词表缺口的「神疲乏力」必须留下");
        assertEquals(1, r.getNumerator(), "分子应为 1（只有「发热」归一了）");
        assertTrue(r.getDenominator() > r.getNumerator(),
                "该指标必须有区分度 —— 恒等（100%）说明口径错了，等于没算");
    }

    @Test
    @DisplayName("质控封顶率：术语未标准化扣满 5 分计为封顶")
    void cappedDetected() {
        givenRecords("{\"symptoms\":[]}");

        StandardizationReportVO.ScoreDistribution d = svc.report().getScore();

        assertEquals(1, d.getTotal());
        assertEquals(1, d.getCapped(), "扣分 5 分撞 cap → 封顶");
        assertEquals(95, d.getMin());
        assertEquals(95, d.getMax());
    }

    @Test
    @DisplayName("报告带免责声明（防止被当成科研级准确率外传）")
    void disclaimerPresent() {
        givenRecords("{\"symptoms\":[]}");

        StandardizationReportVO vo = svc.report();

        assertNotNull(vo.getDisclaimer());
        assertTrue(vo.getDisclaimer().contains("不代表真实病历"),
                "声明必须点明乙类不等于真实病历准确率");
        assertNotNull(vo.getGeneratedAt());
    }

    // ------------------------------------------------------------ 时间维度

    /**
     * 抓取传给 mapper 的 QueryWrapper，验证「导入时间是否真的下推到 SQL」。
     *
     * <p>mock 的 selectList 不做真实过滤，所以 Java 侧筛没筛只能靠 wrapper 判断 ——
     * 这正是要断言的：importRange 必须落在 create_time 条件上（与病历列表 / Qc 页同口径），
     * 而不是被 withoutVisitRange 之类的手段悄悄丢掉（2026-10-17 之前正是如此：
     * 接口接了参数、DTO 有字段，但报告这条路径从没透传）。</p>
     */
    private String capturedSql() {
        ArgumentCaptor<QueryWrapper<Record>> captor = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(recordMapper).selectList(captor.capture());
        return captor.getValue().getCustomSqlSegment();
    }

    // ------------------------------------------------------------ 预热（2026-10-28）

    /**
     * 预热跑在后台线程：那里没有 RequestContextHolder。这条断言守住两件事 ——
     * ① 落 key 的视角必须是「ALL」（写成本地视角就是替组员算，跨组织会串数据）；
     * ② 无上下文时不能 fallback 成 fail-closed 的空集（否则预热会把一份空报告写进缓存，
     * 比不预热更糟：用户看到的是 0）。
     */
    @Test
    @DisplayName("预热：按「看全部」视角落 key，且无请求上下文也照常算出全量数字")
    void warmUpAllViewUsesAllScopeWithoutRequestContext() {
        givenRecords("{\"symptoms\":[" + entity("发热", "发热", true) + "]}");
        // 模拟后台线程：JwtInterceptor 不在这条线程上，RequestUtils 一律读到 "unknown"
        RequestContextHolder.resetRequestAttributes();

        svc.warmUpAllView();

        ArgumentCaptor<String> scope = ArgumentCaptor.forClass(String.class);
        verify(statsCache).getOrLoadSwr(any(), any(), any(), scope.capture(), any(), any(), any());
        assertEquals("ALL", scope.getValue(),
                "预热的 key 视角只能是 ALL —— 真实请求的视角段由 StatsCache#viewScope 同源产生");
        assertFalse(capturedSql().contains("org_id"),
                "无请求上下文时不得拼出 org_id 条件：那会 fail-closed 成空集，回填出一份 0 报告");
        StandardizationReportVO vo = (StandardizationReportVO) lastCachedValue;
        int total = vo.getCoverage().stream()
                .mapToInt(StandardizationReportVO.TypeCoverage::getTotal).sum();
        assertEquals(1, total, "预热必须真的算出全量数据（不是空报告）");
    }

    @Test
    @DisplayName("导入区间生效：条件下推到 SQL（create_time），并回显到 range")
    void importRangePushedToSqlAndEchoed() {
        givenTimedRecords(recordAt("a", "2024-03-15 09:00:00"));

        FiltersDTO f = new FiltersDTO();
        f.setImportRange(List.of("2026-10-17", "2026-10-17"));
        StandardizationReportVO vo = svc.report(f);

        assertEquals("2026-10-17", vo.getRange().getImportStart(),
                "导入区间要回显 —— 页面与 CSV 都靠它显示口径");
        assertEquals("2026-10-17", vo.getRange().getImportEnd());
        assertTrue(capturedSql().contains("create_time"),
                "importRange 必须落到 create_time 条件上（下推 SQL），不是 Java 侧再筛一遍");
    }

    @Test
    @DisplayName("导入区间只给一端：按「未给」处理，不下推 SQL、不回显")
    void oneSidedImportRangeIgnored() {
        givenTimedRecords(recordAt("a", "2024-03-15 09:00:00"));

        FiltersDTO f = new FiltersDTO();
        f.setImportRange(List.of("2026-10-17", ""));
        StandardizationReportVO vo = svc.report(f);

        assertNull(vo.getRange().getImportStart(), "只给一端不算区间，不应回显");
        assertFalse(capturedSql().contains("create_time"),
                "未生效的区间不该拼进 SQL —— 否则用户看到记录变少却找不到原因");
    }

    @Test
    @DisplayName("接诊时间与导入时间可同时生效：两个维度都回显，互不覆盖")
    void bothTimeDimensionsApplyTogether() {
        givenTimedRecords(recordAt("a", "2024-03-15 09:00:00"));

        FiltersDTO f = new FiltersDTO();
        f.setDateRange(List.of("2024-01-01", "2024-12-31"));
        f.setImportRange(List.of("2026-10-01", "2026-10-31"));
        StandardizationReportVO vo = svc.report(f);

        assertEquals("2024-01-01", vo.getRange().getStart(), "接诊时间维度不丢");
        assertEquals("2026-10-01", vo.getRange().getImportStart(), "导入时间维度不丢");
        assertTrue(capturedSql().contains("create_time"), "导入时间照常下推 SQL");
    }

    @Test
    @DisplayName("上下界都给：按接诊时间过滤，且排除数正确")
    void filtersByVisitTimeWhenBothBoundsGiven() {
        givenTimedRecords(
                recordAt("a", "2024-03-15 09:00:00"),
                recordAt("b", "2024-06-20 09:00:00"),
                recordAt("c", "2025-01-10 09:00:00"));

        StandardizationReportVO vo = svc.report("2024-01-01", "2024-12-31");

        assertEquals(2, vo.getRange().getRecords(), "只应保留 2024 年的两条");
        assertEquals(1, vo.getRange().getExcluded(), "被排除的就是 2025 那一条");
        assertEquals("2024-01-01", vo.getRange().getStart());
        assertEquals("2024-12-31", vo.getRange().getEnd());
    }

    @Test
    @DisplayName("只给一端不算区间：按「未给」处理，返回全部（这条曾写错，返回了 131 条）")
    void oneSidedRangeIsIgnored() {
        givenTimedRecords(
                recordAt("a", "2024-03-15 09:00:00"),
                recordAt("b", "2025-01-10 09:00:00"));

        // 只给 start：若被当成有效过滤，会只剩 2024 之后的部分；
        // 项目口径（与 StatsController 一致）是「两端同时给才生效」
        StandardizationReportVO vo = svc.report("2024-01-01", null);

        assertEquals(2, vo.getRange().getRecords(),
                "只给一端应视为不限，返回全部 —— 否则用户看到记录变少却找不到原因");
        assertEquals(0, vo.getRange().getExcluded());
        assertNull(vo.getRange().getStart(), "未生效的区间不应回显");
    }

    @Test
    @DisplayName("按月分组：各组条数之和等于区间内总数")
    void byMonthSumsToRange() {
        givenTimedRecords(
                recordAt("a", "2024-03-15 09:00:00"),
                recordAt("b", "2024-03-20 09:00:00"),
                recordAt("c", "2024-04-10 09:00:00"));

        StandardizationReportVO vo = svc.report(null, null);

        int sum = vo.getByMonth().stream()
                .mapToInt(StandardizationReportVO.MonthlyBucket::getRecords).sum();
        assertEquals(vo.getRange().getRecords(), sum, "按月求和必须等于总数，否则有记录被静默丢弃");
        assertEquals(2, vo.getByMonth().size(), "2024-03 与 2024-04 共两组");
        // 2024-03 有 2 条，2024-04 有 1 条 —— 分组不能把同月拆散
        StandardizationReportVO.MonthlyBucket mar = vo.getByMonth().stream()
                .filter(b -> "2024-03".equals(b.getMonth())).findFirst().orElseThrow();
        assertEquals(2, mar.getRecords());
    }

    @Test
    @DisplayName("接诊时间为空的病历不被丢弃，归入「未知」组")
    void nullVisitTimeGoesToUnknownBucket() {
        Record noTime = new Record();
        noTime.setId("x");
        noTime.setOrgId("org-A");
        noTime.setScore(95);
        noTime.setStructuredData("{\"symptoms\":[]}");
        noTime.setGrade("合格");
        givenTimedRecords(recordAt("a", "2024-03-15 09:00:00"), noTime);

        StandardizationReportVO vo = svc.report(null, null);

        boolean hasUnknown = vo.getByMonth().stream()
                .anyMatch(b -> "未知".equals(b.getMonth()));
        assertTrue(hasUnknown, "没有接诊时间的病历要单独成组，不能静默丢掉");
        int sum = vo.getByMonth().stream()
                .mapToInt(StandardizationReportVO.MonthlyBucket::getRecords).sum();
        assertEquals(2, sum, "未知组的记录也必须计入");
    }


    // ------------------------------------------------------------ 数据集形态

    /** 造若干条只带主诉的病历，用于模板塌缩度测试 */
    private void givenChiefs(String... chiefs) {
        List<Record> list = new ArrayList<>();
        for (int i = 0; i < chiefs.length; i++) {
            Record r = new Record();
            r.setId("c" + i);
            r.setOrgId("org-A");
            r.setScore(95);
            r.setStructuredData("{\"symptoms\":[]}");
            r.setGrade("合格");
            r.setChiefComplaint(chiefs[i]);
            list.add(r);
        }
        when(recordMapper.selectList(any())).thenReturn(list);
    }

    @Test
    @DisplayName("主诉里的数字被归一成 N，只剩病程月数不同的病历塌缩成同一模板")
    void chiefComplaintNumbersCollapseIntoTemplates() {
        // 「失眠3月」与「失眠12月」去掉数字后都是「失眠N月」→ 1 个模板；
        // 「咳嗽2周」去掉数字后是「咳嗽N周」→ 第 2 个模板。
        // 这正是 RegexCache 承接的那次逐行替换的语义。
        givenChiefs("失眠3月", "失眠12月", "咳嗽2周");

        StandardizationReportVO.DatasetShape s = svc.report().getDataset();

        assertEquals(3, s.getRecordCount());
        assertEquals(2, s.getChiefComplaintTemplates(),
                "病程月数不同不算不同模板，单位不同才算");
    }

    // ------------------------------------------------------------ 解析成行（并行）

    /**
     * 2026-10-28：{@code toRows} 在 ≥512 行时改走并行解析，此行数门槛的意义是
     * 「大表收益、小表不做无谓调度」。
     *
     * <p>并行最怕的不是慢，而是<b>错位</b>：行序一旦和入参不一致，rangeOf 取的首末接诊时间、
     * 以及任何依赖行序的下游都会静默给出错误结论。故这里逐行钉住「第 i 行 == 第 i 条记录」，
     * 同时确认 structured_data / qc_results 都被解析了（并行路径不能只是把 null 塞进去）。</p>
     */
    @Test
    @DisplayName("并行解析（≥512 行）与入参同序，且两条 JSON 都真被解析")
    void parallelParseKeepsRowOrder() {
        int n = 600; // > PARALLEL_PARSE_MIN
        List<Record> records = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            Record r = new Record();
            r.setId("p" + i);
            r.setChiefComplaint("主诉" + i);
            r.setGrade("合格");
            r.setStructuredData("{\"symptoms\":[{\"content\":\"症状" + i + "\"}]}");
            r.setQcResults("{\"score\":" + i + "}");
            records.add(r);
        }

        List<StandardizationReportServiceImpl.Row> rows = svc.toRows(records);

        assertEquals(n, rows.size(), "并行解析不能丢行/多行");
        for (int i = 0; i < n; i++) {
            StandardizationReportServiceImpl.Row row = rows.get(i);
            assertEquals("p" + i, records.get(i).getId());
            assertEquals("主诉" + i, row.chiefComplaint, "第 " + i + " 行错位（并行归并没保序）");
            assertNotNull(row.structured, "第 " + i + " 行 structured_data 未解析");
            assertEquals("症状" + i,
                    ((Map<?, ?>) row.symptoms.get(0)).get("content"),
                    "第 " + i + " 行解析到的不是自己那条 JSON");
            assertEquals(i, ((Number) row.qc.get("score")).intValue(), "qc_results 也须解析");
        }
    }

    @Test
    @DisplayName("主诉为空/空白的病历不计入模板，但仍计入总数")
    void blankChiefComplaintSkippedButCounted() {
        givenChiefs("失眠3月", "   ", null);

        StandardizationReportVO.DatasetShape s = svc.report().getDataset();

        assertEquals(3, s.getRecordCount(), "空白主诉的病历仍属于数据集");
        assertEquals(1, s.getChiefComplaintTemplates(), "空主诉不产生模板");
    }
}

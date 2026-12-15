package com.tcm.ehr.common.qc;


import com.tcm.ehr.common.entity.NormLevel;

import com.tcm.ehr.domain.vo.ScoreResultVO;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.util.LinkedHashMap;

/** 未归一口径：normLevel=0 也是「未命中」，不能因为写了 0 就免罚。 */
class QcScorerUnnormalizedTest {

    /** 开启术语标准化计分的规则：出厂默认不计分，这些用例专门测该项的算法。 */
    private static QcRuleSet scoredRules() {
        QcRuleSet r = QcRuleSet.defaults();
        r.getStandardization().setEnabled(true);
        return r;
    }

    private static Map<String, Object> ent(String content, Integer level) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("content", content);
        if (level != null) m.put("normLevel", level);
        return m;
    }

    @Test
    void levelZeroCountsAsUnnormalized() {
        Map<String, Object> data = Map.of("symptoms", List.of(ent("腰酸痛", 0), ent("痛经", null)));
        ScoreResultVO vo = QcScorer.score(data, null, false, scoredRules());
        assertTrue(vo.getDeductions().stream().anyMatch(d -> d.getType().equals("术语未标准化")),
                "normLevel=0 也必须计入未命中：" + vo.getDeductions());
        assertTrue(vo.getDeductions().stream()
                        .filter(d -> d.getType().equals("术语未标准化")).findFirst().orElseThrow()
                        .getReason().contains("2"),
                "两条未命中都要算进 reason");
    }

    @Test
    void hitLevelsAreNotPenalized() {
        Map<String, Object> data = Map.of("symptoms", List.of(ent("带下", 1), ent("腹痛", 2), ent("脉弦细", 3)));
        assertTrue(QcScorer.score(data, null, false, scoredRules()).getDeductions().stream()
                .noneMatch(d -> d.getType().equals("术语未标准化")));
    }

    @Test
    void reasonBreaksDownByType() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("symptoms", List.of(ent("腰酸痛", null)));
        data.put("herbs", List.of(ent("细胞角蛋白", null)));
        // reason 里带具体词名（只写「症状 1」时复核员还得回原文翻是哪个词），
        // 每类最多列 6 个、超出用「等」收尾。这里断言完整句式，是把「哪一类几条、分别是哪些词」
        // 这个口径钉死 —— 改格式必须同步改这条测试，不能悄悄漂。
        assertEquals("有 2 个实体未命中标准词典（症状 1：腰酸痛 / 中药 1：细胞角蛋白）",
                QcScorer.score(data, null, false, scoredRules()).getDeductions().stream()
                        .filter(d -> d.getType().equals("术语未标准化")).findFirst().orElseThrow().getReason());
    }

    @Test
    void reasonListsAtMostSixNamesPerType() {
        List<Map<String, Object>> many = List.of(
                ent("词一", null), ent("词二", null), ent("词三", null),
                ent("词四", null), ent("词五", null), ent("词六", null), ent("词七", null));
        Map<String, Object> data = Map.of("symptoms", many);
        String reason = QcScorer.score(data, null, false, scoredRules()).getDeductions().stream()
                .filter(d -> d.getType().equals("术语未标准化")).findFirst().orElseThrow().getReason();

        assertTrue(reason.contains("症状 7"), "条数照实写：" + reason);
        assertTrue(reason.contains("词六"), "前 6 个词都要列出：" + reason);
        assertTrue(reason.contains("等"), "超出 6 个用「等」收尾：" + reason);
        assertTrue(!reason.contains("词七"), "第 7 个词不再列（避免 reason 撑爆）：" + reason);
    }
}

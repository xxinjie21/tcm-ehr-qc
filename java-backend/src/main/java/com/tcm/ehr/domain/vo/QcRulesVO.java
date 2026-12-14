package com.tcm.ehr.domain.vo;

import com.tcm.ehr.common.qc.QcRuleSet;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

        /** 质控规则读/写响应：规则集 + 自然语言描述 + 目录 + 告警。 */
@Data
public class QcRulesVO {

    private QcRuleSet rules;
    /** 自然语言描述（与规则同源，供标准面板/配置弹窗直接展示） */
    private List<String> descriptions = new ArrayList<>();

    /**
     * 一致性规则的构成摘要，如「0 条」（出厂默认）或某组织配了规则时的「3 条（中药 3）」。
     *
     * 给质控标准面板那行用。由规则数据拼出来、不由前端写死：写死的话改了规则文案也不变，
     * 还会印出实际不存在的构成（如舌象/脉象）。
     */
    private String consistencySummary = "";
    /** 可选要素目录（用户只选中文名） */
    private List<QcRuleSet.Element> catalogElements = new ArrayList<>();
    /** 格式模板目录 */
    private List<QcRuleSet.FormatRule> catalogFormats = new ArrayList<>();
    private List<String> warnings = new ArrayList<>();

    public QcRulesVO() {
    }

    public QcRulesVO(QcRuleSet rules, List<String> warnings) {
        this.rules = rules;
        this.warnings = warnings == null ? new ArrayList<>() : warnings;
    }
}

package com.tcm.ehr.domain.vo;

import com.tcm.ehr.common.qc.QcScorer;

import lombok.Data;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

        /**
         * 范围扣分维度聚合：把范围内各病历的扣分明细按维度/明细汇总。
         *
         * 数据优先读 records.qc_results（已算过），缺失则按当前规则现算；
         * 扫描上限取 QcServiceImpl.MAX_SCAN_RECORDS（3000 条），超限 {@code truncated=true}。
         */
@Data
public class DeductionStatsVO {

    /** 实际扫描病历数 */
    private int scanned;
    /**
     * 当前筛选范围内的病历总数。
     *
     * <p>与 {@link #scanned} 同一个筛选约定，只按 count 查一次，不载入数据。
     * scored 未截断时两者相等，界面就没必要再写一个百分比。</p>
     */
    private long rangeTotal;
    /** 是否因上限被截断 */
    private boolean truncated;
    /** 本范围扣分总点数 */
    private int totalPoints;
    /**
     * 按维度汇总（核心字段缺失 / 逻辑冲突 / 格式错误 / 术语未标准化 / 重复数据，
     * 与 QcScorer 产出的五类扣分一一对应）
     */
    private List<ByType> byType = new ArrayList<>();
    /** 按明细项（维度+item）汇总，按扣分降序，取前 N */
    private List<ByItem> byItem = new ArrayList<>();
    /** 明细是否被截断（仅保留按分值降序的前 20 条）—— P5.2 */
    private boolean itemsTruncated;
    /** 分级分布 */
    private Map<String, Integer> gradeDist = new LinkedHashMap<>();
    /**
     * 典型错漏案例：每类扣分只留一条扣分最高的病历。
     *
     * <p>取样口径固定在服务端：同一维度内取单条扣分最大的明细，扣分相同则保留先扫到的一条
     * （游标顺序稳定，同一范围重复查询给同一批例子）。界面不自行挑案例。</p>
     */
    private List<Sample> samples = new ArrayList<>();
    /** 复核闭环：本范围内已人工复核的病历达标情况与均分 */
    private Closure closure = new Closure();

    @Data
    public static class ByType {
        private String type;
        private int count;
        private int points;

        public ByType(String type, int count, int points) {
            this.type = type;
            this.count = count;
            this.points = points;
        }
    }

    @Data
    public static class ByItem {
        private String type;
        private String item;
        private int count;
        private int points;

        public ByItem(String type, String item, int count, int points) {
            this.type = type;
            this.item = item;
            this.count = count;
            this.points = points;
        }
    }

    /**
     * 一条典型错漏案例：扣分证据 + 可点开的病历。
     *
     * <p>证据直接取该条扣分的原因文案（要素名、冲突描述、未命中的具体词、非法值），
     * 所以案例讲的是「这份病历哪处错、扣几分」，不需要另存原文片段。</p>
     */
    @Data
    public static class Sample {
        /** 扣分维度：核心字段缺失 / 逻辑冲突 / 格式错误 / 术语未标准化 / 重复数据 */
        private String type;
        /** 维度下的具体项：要素名、规则名或字段名 */
        private String item;
        /** 该条明细扣分 */
        private int points;
        /** 扣分原因，即案例证据 */
        private String reason;
        /** 病历 ID：界面按它打开扣分明细 */
        private String recordId;
        /** 登记号打码（保留前 4 位与后 4 位），不把完整编号摊在统计页 */
        private String registrationNo;
        /** 该病历当前分级 */
        private String grade;
    }

    /** 复核闭环：用「复核过的病历里多少份达标」说明整改效果。 */
    @Data
    public static class Closure {
        /** 本范围内已人工复核的病历份数 */
        private long reviewed;
        /** 其中当前分级为合格的份数 */
        private long qualified;
        /** 达标率（百分比取整；无复核样本时为 0） */
        private int rate;
        /** 已复核病历的平均分 */
        private int avgReviewed;
        /** 本范围平均分：与已复核均分并排看，判断两条水位差多少 */
        private int avgRange;
    }
}

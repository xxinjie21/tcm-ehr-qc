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
}

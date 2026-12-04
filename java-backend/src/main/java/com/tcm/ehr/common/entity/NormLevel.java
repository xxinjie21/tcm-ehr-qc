package com.tcm.ehr.common.entity;

import com.tcm.ehr.common.qc.QcScorer;
import com.tcm.ehr.common.nlp.EsTermNormalizer;

/**
 * 术语归一命中层级：{@code NormalizeResult.level} 的取值范围，以及「算不算命中」的判定。
 *
 * <p>为什么放在最底层的 entity 包：这份层级既被归一器（{@code EsTermNormalizer}，nlp 侧）产生，
 * 又被质控打分（{@code QcScorer}，qc 侧）消费——打分要按「精确/包含/模糊」三档判断某个实体
 * 是否算归一成功。留在 nlp 里会让打分反向依赖解析，故提到这里，两边都朝下取用。</p>
 *
 * <p>为什么是 int 常量而不是枚举：{@code level} 随 record 一起在 JSON 里流转（库里、接口里都是数字），
 * 改成枚举会动契约字段的表示形式。常量值一字未改：0/1/2/3。</p>
 */
public final class NormLevel {

    /** 未命中词典（standardTerm 回填原文） */
    public static final int NONE = 0;
    /** 一级：标准词或别名精确相等 */
    public static final int EXACT = 1;
    /** 二级：双向包含（"咽喉痛" 与 "咽痛"） */
    public static final int CONTAIN = 2;
    /** 三级：Dice 相似度达阈值 */
    public static final int FUZZY = 3;

    /**
     * level 是否落在「命中」区间（精确 ~ 模糊）。
     *
     * @param level 归一结果里的层级；越界值（含负数）一律视为未命中
     */
    public static boolean isHit(int level) {
        return level >= EXACT && level <= FUZZY;
    }

    private NormLevel() {
    }
}

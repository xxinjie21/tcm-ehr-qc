package com.tcm.ehr.common.entity;

import com.tcm.ehr.common.qc.QcScorer;

import com.tcm.ehr.common.infra.StatsCache;

/**
 * 质控分级常量：库里存的值、前端比对的值、导出写进表格的值，全以这三个字面量为准。
 *
 * <p>这三个字符串是**对外契约**，改字就等于改数据语义（历史病历里存的是旧值，前端也按字面量比较）。
 * 所以这里只做「搬家」——把原本住在 {@code QcScorer} 里的三个常量挪到最底层的 entity 包，
 * 让缓存层（{@code StatsCache}）也能引用，而不必反向依赖质控打分逻辑。</p>
 *
 * <p>取值来源：{@code QcScorer} 原 {@code GRADE_*} 常量，一个字符都没动。</p>
 */
public final class QcGrades {

    /** 合格：必填项齐、格式与一致性均无扣分 */
    public static final String QUALIFIED = "合格";

    /** 待复核：命中扣分项，需人工再看一眼 */
    public static final String PENDING = "待复核";

    /** 无效：关键字段缺失到无法判定，不计入合格率 */
    public static final String INVALID = "无效";

    private QcGrades() {
    }
}

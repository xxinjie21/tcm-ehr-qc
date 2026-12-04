package com.tcm.ehr.common.entity;

import com.tcm.ehr.common.qc.QcRuleStore;
import com.tcm.ehr.common.nlp.EntityNormalizer;
import com.tcm.ehr.common.nlp.EsTermNormalizer;

import java.util.Set;

/**
 * 归一取词契约：术语归一层需要「组织规则」提供两件事，本接口只描述这两件，不关心规则存在哪。
 *
 * <p>为什么要有这个接口：{@code EntityNormalizer}、{@code EsTermNormalizer} 都在 <b>nlp</b> 侧，
 * 而规则的真实来源是 <b>qc</b> 侧的 {@code QcRuleStore}（读组织级质控规则）。直接持有具体类会让
 * 「解析」反向依赖「质控」，包依赖成环。把这两个方法提到最底层的 entity 包，两边都朝下依赖，环就断了。</p>
 *
 * <p>为什么是两个方法而不是一个：两个使用点问的问题不一样，缺一个就断不干净。</p>
 * <ul>
 *   <li>{@link #normalizationTypes} —— {@code EntityNormalizer} 问「哪些类型要参与归一」</li>
 *   <li>{@link #dictScope} —— {@code EsTermNormalizer} 问「这个类型该取哪一层词典」</li>
 * </ul>
 *
 * <p>实现类只有一个（{@code QcRuleStore}），两个方法签名与它现成的 public 方法完全一致，
 * 因此实现侧只是加一句 {@code implements}，方法体一行不用改。</p>
 */
public interface NormalizationScope {

    /**
     * 某组织参与词形归一的实体类型。
     *
     * @param orgId 组织 id；null 或空表示用出厂并集
     * @return 不可变集合，调用方不必再拷贝
     */
    Set<String> normalizationTypes(String orgId);

    /**
     * 某类型在某组织该用哪一层词典。
     *
     * @param orgId 组织 id，null 按空串处理
     * @param type  实体类型 key（disease / symptom / herb …）
     * @return 取词层标识；读不到配置时实现方回落到出厂并集
     */
    String dictScope(String orgId, String type);
}

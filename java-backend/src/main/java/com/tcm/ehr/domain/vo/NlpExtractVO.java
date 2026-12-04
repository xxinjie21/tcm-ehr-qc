package com.tcm.ehr.domain.vo;

import com.tcm.ehr.common.nlp.EntityNormalizer;

import com.tcm.ehr.common.entity.NormLevel;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

        /**
         * NLP 抽取结果。9 类实体 + modelAvailable（服务/模型是否可用，false 表示退回简单处理结果）
         * + unavailableReason（退回简单处理原因）。
         */
@Data
public class NlpExtractVO {

    /** 退回简单处理原因：抽取总开关未开启（服务端配置，页面上无法自助打开） */
    public static final String REASON_DISABLED = "DISABLED";

    /** 退回简单处理原因：开关已开但抽取服务连不上（未启动 / 中途停止 / 返回非 200 / 调用异常） */
    public static final String REASON_UNREACHABLE = "SERVICE_UNREACHABLE";

    /** 退回简单处理原因：服务在跑但模型未加载，本次仅规则后备（舌象 / 脉象 / 病因） */
    public static final String REASON_MODEL_MISSING = "MODEL_MISSING";

    private List<Entity> diseases = new ArrayList<>();
    private List<Entity> symptoms = new ArrayList<>();
    private List<Entity> tongueList = new ArrayList<>();
    private List<Entity> pulseList = new ArrayList<>();
    private List<Entity> patternList = new ArrayList<>();
    private List<Entity> causeList = new ArrayList<>();
    private List<Entity> formulaList = new ArrayList<>();
    private List<Herb> herbs = new ArrayList<>();
    /**
     * 问诊子项（任务 8·方案 A）：二便 / 睡眠 / 饮食 / 喜好 / 卧位 / 精神 / 面色 的整句。
     *
     * 抽取侧（python-nlp）把这类从 symptoms 挪进来；本字段不参与归一 / 质控 / 统计，
     * 在 EntityNormalizer.normalizeMap 里原样透传，只为保留临床信息不被误判为症状未归一。
     */
    private List<Entity> inquiry = new ArrayList<>();
    private boolean modelAvailable;

    /**
     * 是否因文本过长被截断（Python 侧 NER 的 token 上限为 510）。
     *
     * 截断时模型只看得到前 510 个 token，尾部实体悄悄丢失而响应照样说
     * {@code modelAvailable=true} —— 调用方无从判断「结果不完整」。
     * 规则后备（舌象 / 脉象 / 病因）始终用全文，所以这个标记只说明
     * 模型那条路没看全。（审查报告 L11）
     */
    private boolean truncated;

    /**
     * 退回简单处理原因（{@link #REASON_DISABLED} / {@link #REASON_UNREACHABLE} / {@link #REASON_MODEL_MISSING}）；
     * 正常有产出时为 {@code null}。
     *
     * 之前只下发一个 modelAvailable 布尔值，「功能没开」与「服务挂了」在前端
     * 无法区分，页面横幅只能写成「未开启，或抽取服务暂时不可用」，用户看不出该找谁、也不知道
     * 能不能自助解决。这里把判定结果显式下发，前端即可按原因给不同的结论与下一步。
     */
    private String unavailableReason;

    /** 退回简单处理空结果（服务未启动 / nlp.enabled=false） */
    public static NlpExtractVO empty() {
        return new NlpExtractVO();
    }

    /**
     * 实体（结构同附录A Entity）。归一后 content=标准术语、sourceText=归一前原文，两者构成「归一前后对照」
     * ；未命中词典时 content 保持原文、normLevel 为空。
     */
    @Data
    public static class Entity {
        private String content;
        private String sourceText;
        private Double confidence;
        private String source;
        /** 归一命中层级：1=精确 / 2=包含 / 3=模糊；未归一或未命中为 null */
        private Integer normLevel;
    }

    @Data
    public static class Herb {
        private String name;
        private String dosage;
        private String sourceText;
        private Double confidence;
        private String source;
        /** 归一命中层级：1=精确 / 2=包含 / 3=模糊；未归一或未命中为 null */
        private Integer normLevel;
    }
}

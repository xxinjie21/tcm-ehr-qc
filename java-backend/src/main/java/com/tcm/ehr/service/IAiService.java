package com.tcm.ehr.service;

import com.tcm.ehr.domain.dto.AiQueryDTO;
import com.tcm.ehr.domain.vo.AiReplyVO;

        /**
         * AI 消费端：质控解读、复核预检、术语补词。
         *
         * 规则先出结论，LLM 只做叙述增强；LLM 不可用时退回简单处理为规则输出，不阻塞主流程。
         */
public interface IAiService {

    /**
     * 生成质控解读。
     *
     * @param dto recordId=病历ID；query=关注点，可空
     * @return 解读结果；病历不存在返回 {@code null}，由 Controller 转 404
     */
    AiReplyVO interpret(AiQueryDTO dto);

    /**
     * 生成复核预检意见。
     *
     * @param dto recordId=病历ID
     * @return 预检结果；病历不存在返回 {@code null}
     */
    AiReplyVO review(AiQueryDTO dto);

    /**
     * 为一批待规范术语给出补词建议（termsuggest）。
     *
     * 先按字面相似度从现有词表召回候选，再让 LLM 在候选约束下判断
     * 「挂别名 / 新建标准词 / 忽略」。只出候选，不写入数据库 ——
     * 录入必须由人工确认，归一链路不消费本结果。
     *
     * @param dto terms=待规范原文（必填）；termType=术语类型，留空按 symptom
     * @return 建议列表；LLM 不可用时退回简单处理为「仅召回候选」，恒不返回 {@code null}
     */
    AiReplyVO suggestTerms(AiQueryDTO dto);
}

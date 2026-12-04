package com.tcm.ehr.service.impl;

import com.tcm.ehr.common.nlp.EntityNormalizer;
import com.tcm.ehr.common.nlp.PythonNlpClient;
import com.tcm.ehr.domain.vo.NlpExtractVO;
import com.tcm.ehr.service.INlpExtractService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 单条抽取流程的实现：转发、判降级、归一、记日志。
 *
 * <p>降级三种原因必须区分，因为前端横幅文案不同：
 * 没开（nlp.enabled=false）、连不上（进程没起）、模型没加载（服务起了但权重没加载）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NlpExtractServiceImpl implements INlpExtractService {

    private final PythonNlpClient nlpClient;
    private final EntityNormalizer entityNormalizer;

    /** 与 {@link PythonNlpClient} 读同一配置项，仅用于区分「没开」与「连不上」 */
    @Value("${nlp.enabled:false}")
    private boolean nlpEnabled;

    /** 单测用：直接指定开启状态，避免为一个配置项起 Spring 上下文 */
    void setNlpEnabledForTest(boolean enabled) {
        this.nlpEnabled = enabled;
    }

    @Override
    public NlpExtractVO extract(String text) {
        // 1. 转发 Python 抽取服务
        NlpExtractVO vo = nlpClient.extract(text);
        // 2. 上游不可用 → 退回空的 9 类并标注原因，供页面显示「已退回简单处理」横幅
        if (vo == null) {
            // 3. 具体原因见 PythonNlpClient 的启动/调用日志，这里只记规模与判定结果，便于对账
            String reason = nlpEnabled
                    ? NlpExtractVO.REASON_UNREACHABLE
                    : NlpExtractVO.REASON_DISABLED;
            log.debug("[NLP] 抽取降级为空 9 类（textLength={}，reason={}），术语归一无可归内容",
                    text.length(), reason);
            NlpExtractVO empty = NlpExtractVO.empty();
            empty.setUnavailableReason(reason);
            return empty;
        }
        // 4. 服务可用但模型未加载 → 规则后备结果照常返回，只标记少了模型那一半
        if (!vo.isModelAvailable()) {
            vo.setUnavailableReason(NlpExtractVO.REASON_MODEL_MISSING);
        }
        // 5. 术语归一
        EntityNormalizer.NormStat stat = entityNormalizer.normalize(vo);
        // 6. 把「因否定语境被拦下、没有归一」的累计条数写进日志，
        // 让「归一率下降」能和「护栏拦了多少」对账（drain 后清零，属本次抽取的增量）
        int negatedSkipped = entityNormalizer.drainNegatedSkip();
        log.debug("[NLP] 抽取完成并归一：命中 {} 条（精确 {} / 包含 {} / 模糊 {}），否定护栏拦下 {} 条",
                stat.hit(), stat.exact(), stat.contain(), stat.fuzzy(), negatedSkipped);
        return vo;
    }
}

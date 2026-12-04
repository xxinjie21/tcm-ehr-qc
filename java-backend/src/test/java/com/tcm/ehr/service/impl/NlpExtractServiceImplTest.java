package com.tcm.ehr.service.impl;

import com.tcm.ehr.common.nlp.EntityNormalizer;
import com.tcm.ehr.common.nlp.EsTermNormalizer;
import com.tcm.ehr.common.nlp.PythonNlpClient;
import com.tcm.ehr.domain.vo.NlpExtractVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 单条抽取的降级口径（2026-12-04 从 Controller 下沉后补的锁）。
 *
 * <p>锁的是「三种降级原因不能混」：前端横幅文案按原因分三种，
 * 混成一种就会出现「服务没开」被显示成「模型加载失败」这类误导。
 * 另外锁住「上游挂了也要回 200 + 空 9 类」，不能把抽取失败变成 500。</p>
 */
class NlpExtractServiceImplTest {

    private PythonNlpClient client;
    private EsTermNormalizer termNormalizer;

    @BeforeEach
    void setUp() {
        client = mock(PythonNlpClient.class);
        // 归一器用替身：本类只关心降级判定，归一细节由 EntityNormalizer 自己的测试覆盖
        termNormalizer = mock(EsTermNormalizer.class);
    }

    private NlpExtractServiceImpl service(boolean enabled) {
        NlpExtractServiceImpl svc = new NlpExtractServiceImpl(client,
                new EntityNormalizer(termNormalizer, new tools.jackson.databind.ObjectMapper()));
        svc.setNlpEnabledForTest(enabled);
        return svc;
    }

    @Test
    @DisplayName("没开 NLP（enabled=false）→ 空 9 类 + REASON_DISABLED")
    void disabledNlpDegradesWithDisabledReason() {
        when(client.extract(anyString())).thenReturn(null);

        NlpExtractVO vo = service(false).extract("发热三天");

        assertFalse(vo.isModelAvailable());
        assertEquals(NlpExtractVO.REASON_DISABLED, vo.getUnavailableReason());
        assertTrue(vo.getDiseases().isEmpty());
        assertTrue(vo.getSymptoms().isEmpty());
        assertTrue(vo.getHerbs().isEmpty());
    }

    @Test
    @DisplayName("开了但连不上（client 返回 null）→ REASON_UNREACHABLE")
    void unreachableNlpDegradesWithUnreachableReason() {
        when(client.extract(anyString())).thenReturn(null);

        NlpExtractVO vo = service(true).extract("发热三天");

        assertFalse(vo.isModelAvailable());
        assertEquals(NlpExtractVO.REASON_UNREACHABLE, vo.getUnavailableReason());
    }

    @Test
    @DisplayName("服务通但模型没加载 → 规则结果照常返回，只标 REASON_MODEL_MISSING")
    void modelMissingKeepsRuleFallbackResult() {
        NlpExtractVO fromPython = NlpExtractVO.empty();
        fromPython.setModelAvailable(false);
        fromPython.getSymptoms().add(entity("咽痛"));
        when(client.extract(anyString())).thenReturn(fromPython);
        when(termNormalizer.normalize(eq("symptom"), anyString(), eq("咽痛")))
                .thenReturn(new EsTermNormalizer.NormalizeResult("咽喉痛", 3));

        NlpExtractVO vo = service(true).extract("咽痛");

        // 不能因为少了模型就把规则后备结果丢掉
        assertEquals(1, vo.getSymptoms().size());
        assertEquals(NlpExtractVO.REASON_MODEL_MISSING, vo.getUnavailableReason());
        assertEquals("咽喉痛", vo.getSymptoms().get(0).getContent());
        assertEquals("咽痛", vo.getSymptoms().get(0).getSourceText());
    }

    @Test
    @DisplayName("正常抽取：不标降级原因，且做了术语归一")
    void healthyExtractNormalizesAndHasNoReason() {
        NlpExtractVO fromPython = NlpExtractVO.empty();
        fromPython.setModelAvailable(true);
        fromPython.getHerbs().add(herb("双花"));
        when(client.extract(anyString())).thenReturn(fromPython);
        when(termNormalizer.normalize(eq("herb"), anyString(), eq("双花")))
                .thenReturn(new EsTermNormalizer.NormalizeResult("金银花", 1));

        NlpExtractVO vo = service(true).extract("双花");

        assertNull(vo.getUnavailableReason());
        assertEquals("金银花", vo.getHerbs().get(0).getName());
        assertEquals("双花", vo.getHerbs().get(0).getSourceText());
        assertEquals(Integer.valueOf(1), vo.getHerbs().get(0).getNormLevel());
    }

    private static NlpExtractVO.Entity entity(String text) {
        NlpExtractVO.Entity e = new NlpExtractVO.Entity();
        e.setContent(text);
        e.setSourceText(text);
        e.setSource("model");
        return e;
    }

    private static NlpExtractVO.Herb herb(String name) {
        NlpExtractVO.Herb h = new NlpExtractVO.Herb();
        h.setName(name);
        h.setSourceText(name);
        h.setSource("model");
        return h;
    }
}

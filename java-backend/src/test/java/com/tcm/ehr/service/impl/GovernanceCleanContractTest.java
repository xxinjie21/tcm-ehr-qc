package com.tcm.ehr.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.tcm.ehr.common.nlp.EsTermNormalizer;
import com.tcm.ehr.domain.dto.FiltersDTO;
import com.tcm.ehr.domain.po.Record;
import com.tcm.ehr.domain.vo.CleanResultVO;
import com.tcm.ehr.mapper.RecordMapper;
import com.tcm.ehr.mapper.ReviewTaskMapper;
import com.tcm.ehr.service.IDictionaryTermStore;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.junit.jupiter.api.Assertions;

/**
 * 清洗的两个口径（M3 / M7）。
 *
 * M3：常规路径**不能**回写 status/grade —— 那两列取自循环外的快照，清洗是同步长任务，
 * 期间并发的质控重算 / 人工复核会被静默回退。
 * M7：清洗改了参与哈希的四列后必须回写 text_hash —— 不回写则库里存的哈希与行内容永久不一致，
 * 导入的判重预筛（按内容现算）再也认不出该病历，同一份数据会重新进库。
 */
class GovernanceCleanContractTest {

    private Record cleanableRecord() {
        Record r = new Record();
        r.setId("r-1");
        r.setOrgId("org-A");
        r.setGrade("合格");
        r.setStatus("completed");
        // 核心文本非空 → 不触发「无法修复」隔离分支
        r.setChiefComplaint("头晕");
        // 带空白 → trim 后四列都变，哈希必然变化
        r.setGender(" 男 ");
        r.setPattern(" 肝郁 ");
        r.setTextHash("old-hash");
        return r;
    }

    private GovernanceServiceImpl service(RecordMapper mapper) {
        GovernanceServiceImpl svc = new GovernanceServiceImpl(
                mock(EsTermNormalizer.class), new ObjectMapper(),
                mock(IDictionaryTermStore.class),
                mock(ReviewTaskMapper.class));
        ReflectionTestUtils.setField(svc, "baseMapper", mapper);
        return svc;
    }

    @Test
    void cleanKeepsGradeAndRewritesTextHash() {
        RecordMapper mapper = mock(RecordMapper.class);
        // clean 走 keyset 游标分页（selectList + LIMIT），不再用 offset 分页（selectPage）。
        // ⚠️ 游标把「取完」定义为取到空页 / 不满一页 ⇒ 替身要「第一次给一条、第二次给空页」；
        // 若每次都返回同一条非空页，迭代器会一直认为还有数据，测试会死循环。
        when(mapper.selectCount(any())).thenReturn(1L);
        when(mapper.selectList(any()))
                .thenReturn(List.of(cleanableRecord()), List.of());

        CleanResultVO vo = service(mapper).clean(List.of("r-1"), null);

        // M3：常规路径不碰 status/grade；只有真隔离时才写
        verify(mapper, never()).updateCleanFields(anyString(), any(), any(), any(), any(), any(), any());
        // 字段确实被 trim 落库
        verify(mapper).updateCleanFieldsWithoutStatus(eq("r-1"), eq("男"), any(), eq("肝郁"), any());
        // M7：四列变了 → 必须回写新哈希，且不能仍是旧值
        verify(mapper).updateTextHash(eq("r-1"), anyString());
        verify(mapper, never()).updateTextHash(anyString(), eq("old-hash"));

        Assertions.assertEquals(1, vo.getTotal());
    }

    @Test
    void cleanScopeForcesQualifiedEvenIfCallerAsksOtherwise() {
        RecordMapper mapper = mock(RecordMapper.class);
        when(mapper.selectCount(any())).thenReturn(0L);
        when(mapper.selectList(any())).thenReturn(List.of());

        // 调用方显式要「待复核」也应被忽略：清洗只作用于「合格」
        FiltersDTO filters = new FiltersDTO();
        filters.setGrade("待复核");
        service(mapper).clean(null, filters);

        ArgumentCaptor<QueryWrapper<Record>> captor = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(mapper).selectCount(captor.capture());
        QueryWrapper<Record> wrapper = captor.getValue();
        assertTrue(wrapper.getSqlSegment().toUpperCase().contains("GRADE"),
                "清洗条件必须带分级收窄：" + wrapper.getSqlSegment());
        assertTrue(wrapper.getParamNameValuePairs().containsValue("合格"),
                "清洗范围必须落到「合格」：" + wrapper.getParamNameValuePairs());
    }

    /**
     * 导入时间必须跟着清洗范围一起走。
     *
     * <p>2026-12-03 全链路实操：页面选「导入今天」时确认框按 2 条算，实际清了全库未清洗的 25 条 ——
     * {@code qualifiedScope} 逐项搬条件时漏了 {@code importRange}。这条用例钉住它：
     * 只要入参带导入时间，清洗的 WHERE 里就必须出现 create_time。</p>
     */
    @Test
    void cleanScopeKeepsImportRange() {
        RecordMapper mapper = mock(RecordMapper.class);
        when(mapper.selectCount(any())).thenReturn(0L);
        when(mapper.selectList(any())).thenReturn(List.of());

        FiltersDTO filters = new FiltersDTO();
        filters.setImportRange(List.of("2026-12-03", "2026-12-03"));
        service(mapper).clean(null, filters);

        ArgumentCaptor<QueryWrapper<Record>> captor = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(mapper).selectCount(captor.capture());
        QueryWrapper<Record> wrapper = captor.getValue();
        assertTrue(wrapper.getSqlSegment().contains("create_time"),
                "清洗范围必须带导入时间：" + wrapper.getSqlSegment());
        assertTrue(wrapper.getParamNameValuePairs().containsValue("2026-12-03 00:00:00")
                        || wrapper.getParamNameValuePairs().containsValue("2026-12-03"),
                "导入时间的两端要落到参数里：" + wrapper.getParamNameValuePairs());
    }
}

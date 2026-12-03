package com.tcm.ehr.service.impl;

import com.tcm.ehr.common.exception.ForbiddenException;
import com.tcm.ehr.common.utils.RequestUtils;
import com.tcm.ehr.domain.po.Record;
import com.tcm.ehr.mapper.RecordMapper;
import com.tcm.ehr.service.IDictionaryTermStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 修改接口的字段白名单守护（原 RecordOriginalFieldsReadOnlyTest 的继任者）。
 *
 * 约定变更（2026-12-02）：原文原先只读；病例数据页要能修正脏数据后，改成
 * 「21 个原始字段 + structuredData 可改，其余键一律 400」。可改不等于随便改：
 * ① orgId / score / grade 这类派生或权限列提交即拒；
 * ② 改原文必须重算 text_hash（它参与去重唯一键），且不得顺手写结构化数据；
 * ③ 没改动的值不产生 UPDATE（原样回传整张表单不该写库）。
 */
class RecordOriginalFieldsUpdateTest {

    private RecordMapper recordMapper;
    private RecordServiceImpl svc;

    @BeforeEach
    void setUp() {
        recordMapper = mock(RecordMapper.class);
        Record existing = new Record();
        existing.setId("r-1");
        existing.setOrgId("org-A");
        existing.setStatus("已完成");
        existing.setRegistrationNo("R001");
        existing.setOutpatientNo("O001");
        existing.setGender("男");
        existing.setAge("40");
        existing.setPrescription("原处方");
        when(recordMapper.selectById("r-1")).thenReturn(existing);

        IDictionaryTermStore termStore = mock(IDictionaryTermStore.class);
        when(termStore.effectiveDictVersion(anyString())).thenReturn("v-test");
        when(termStore.effectiveTermCount(anyString())).thenReturn(0);
        svc = new RecordServiceImpl(new ObjectMapper(), null, null, termStore);
        ReflectionTestUtils.setField(svc, "baseMapper", recordMapper);

        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setAttribute(RequestUtils.ATTR_USER_ID, "u-1");
        req.setAttribute(RequestUtils.ATTR_USERNAME, "alice");
        req.setAttribute(RequestUtils.ATTR_ROLE, "用户");
        req.setAttribute(RequestUtils.ATTR_ORG_ID, "org-A");
        req.setAttribute(RequestUtils.ATTR_ORG_ROLE, RequestUtils.ORG_ROLE_MEMBER);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));
    }

    @AfterEach
    void clear() {
        RequestContextHolder.resetRequestAttributes();
    }

    private Map<String, Object> bodyWith(String key, Object value) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (key != null) {
            body.put(key, value);
        }
        return body;
    }

    @Test
    @DisplayName("原文可以改：按列写库，且不会顺带写结构化数据")
    void originalFieldIsWritable() {
        assertDoesNotThrow(() -> svc.updateRecord("r-1", bodyWith("prescription", "黄芪 30g")));

        verify(recordMapper).update(isNull(), any());
        verify(recordMapper, never()).updateStructuredData(anyString(), anyString());
    }

    @Test
    @DisplayName("结构化数据单独提交仍可写：只走 updateStructuredData")
    void structuredDataAloneIsAccepted() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("structuredData", Map.of("symptoms", List.of()));

        assertDoesNotThrow(() -> svc.updateRecord("r-1", body));

        verify(recordMapper).updateStructuredData(anyString(), anyString());
        verify(recordMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("白名单外的字段（orgId）被拒，且没有发生任何写库")
    void fieldOutsideWhitelistIsRejected() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> svc.updateRecord("r-1", bodyWith("orgId", "org-B")));

        assertEquals("不支持的字段：orgId", e.getMessage());
        verify(recordMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("别组病历拒绝修改（403），不静默放行")
    void otherOrgRecordIsForbidden() {
        Record other = new Record();
        other.setId("r-2");
        other.setOrgId("org-B");
        when(recordMapper.selectById("r-2")).thenReturn(other);

        assertThrows(ForbiddenException.class,
                () -> svc.updateRecord("r-2", bodyWith("prescription", "黄芪 30g")));
    }

    @Test
    @DisplayName("提交的值与原值一致 ⇒ 不写库（防止整表单回传产生空 UPDATE）")
    void unchangedValueWritesNothing() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> svc.updateRecord("r-1", bodyWith("prescription", "原处方")));

        assertEquals("没有可保存的修改", e.getMessage());
        verify(recordMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("登记号 / 门诊号不允许被清空：它们是病历的业务主键")
    void requiredFieldCannotBeCleared() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> svc.updateRecord("r-1", bodyWith("registrationNo", "   ")));

        assertEquals("请填写登记号", e.getMessage());
        verify(recordMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("空体拒绝，且不落库")
    void emptyBodyIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> svc.updateRecord("r-1", new LinkedHashMap<>()));

        verify(recordMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("人工复核改过的病历：自动解析结果不得覆盖，且不落库")
    void cannotOverwriteManuallyEditedStructuredData() {
        Record edited = new Record();
        edited.setId("r-3");
        edited.setOrgId("org-A");
        edited.setManuallyEdited(true);
        when(recordMapper.selectById("r-3")).thenReturn(edited);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("structuredData", Map.of("symptoms", List.of()));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> svc.updateRecord("r-3", body));

        assertEquals("该病历已被人工复核修正，自动解析结果不再覆盖；如需调整请走复核页", e.getMessage());
        verify(recordMapper, never()).updateStructuredData(anyString(), anyString());
    }

    @Test
    @DisplayName("病历不存在时拒绝，而不是静默成功")
    void missingRecordIsRejected() {
        when(recordMapper.selectById("不存在")).thenReturn(null);

        assertThrows(IllegalArgumentException.class,
                () -> svc.updateRecord("不存在", bodyWith("prescription", "黄芪 30g")));
    }

    @Test
    @DisplayName("年龄允许 HIS 原文写法「32岁1月」：库中 3.3 万条是这个格式，否则一个字都改不了")
    void ageWithUnitSuffixIsAccepted() {
        Record r = new Record();
        r.setId("r-age");
        r.setOrgId("org-A");
        r.setStatus("已完成");
        r.setRegistrationNo("R009");
        r.setOutpatientNo("O009");
        r.setAge("32岁1月");
        when(recordMapper.selectById("r-age")).thenReturn(r);

        assertDoesNotThrow(() -> svc.updateRecord("r-age", bodyWith("age", "33岁2月")));
        verify(recordMapper).update(isNull(), any());
    }

    @Test
    @DisplayName("年龄纯数字与「N岁」都接受，越界与非数字仍拒绝")
    void ageBoundsStillEnforced() {
        Record r = new Record();
        r.setId("r-age2");
        r.setOrgId("org-A");
        r.setStatus("已完成");
        r.setRegistrationNo("R010");
        r.setOutpatientNo("O010");
        r.setAge("40");
        when(recordMapper.selectById("r-age2")).thenReturn(r);

        assertDoesNotThrow(() -> svc.updateRecord("r-age2", bodyWith("age", "41岁")));
        assertThrows(IllegalArgumentException.class,
                () -> svc.updateRecord("r-age2", bodyWith("age", "151")));
        assertThrows(IllegalArgumentException.class,
                () -> svc.updateRecord("r-age2", bodyWith("age", "四十岁")));
    }
}

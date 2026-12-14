package com.tcm.ehr.controller;

import com.tcm.ehr.common.api.Result;


import com.tcm.ehr.common.web.GlobalExceptionHandler;
import com.tcm.ehr.common.infra.OperationLogger;
import com.tcm.ehr.service.IDictArchiveService;
import com.tcm.ehr.service.IDictionaryFileService;
import com.tcm.ehr.service.IDictionaryLintService;
import com.tcm.ehr.service.IDictionaryService;
import com.tcm.ehr.service.IDictionaryWriteService;
import com.tcm.ehr.service.impl.DictionaryWriteServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.tcm.ehr.common.api.BusinessException;

/**
 * 词典接口的错误出口契约（2026-12-03 收口回归）。
 *
 * <p>控制器把错误码收敛到一处：不手拼 {@code ResponseEntity.badRequest().body(Result.error(...))}，
 * 错误码与 HTTP 状态的对应关系只在这一处定义。所有错误一律抛
 * {@link BusinessException}，由 {@link GlobalExceptionHandler}
 * 出货。本类钉住「对外可见的响应不变」：</p>
 *
 * <ul>
 *   <li>非法术语类型：HTTP 400 + code 4001；</li>
 *   <li>空词表：HTTP 400 + code 4001 + 原提示语；</li>
 *   <li>整层乐观锁冲突：HTTP 409 + code 4091 + 原提示语。</li>
 * </ul>
 */
@DisplayName("DictionaryController：错误出口（4001 / 4091）")
class DictionaryControllerErrorExitTest {

    private MockMvc mockMvc;
    private IDictionaryService dictionaryService;

    @BeforeEach
    void setUp() {
        dictionaryService = Mockito.mock(IDictionaryService.class);
        IDictArchiveService archiveService = Mockito.mock(IDictArchiveService.class);
        IDictionaryLintService lintService = Mockito.mock(IDictionaryLintService.class);
        IDictionaryFileService fileService = Mockito.mock(IDictionaryFileService.class);
        OperationLogger operationLogger = Mockito.mock(OperationLogger.class);

        // 写入编排已下沉到 service：这里用真实编排实现 + 替身数据层，
        // 保证「空词表 / 版本冲突」仍然是真实业务规则抛出来的，而不是替身写死的
        IDictionaryWriteService writeService = new DictionaryWriteServiceImpl(
                dictionaryService, archiveService, fileService, operationLogger);
        DictionaryController controller = new DictionaryController(
                dictionaryService, archiveService, lintService, writeService, operationLogger);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    /** 组长身份 + 本组织：让 requireDictWrite 放行，从而走到被断言的校验点 */
    private static MockHttpServletRequestBuilder asOrgOwner(MockHttpServletRequestBuilder req) {
        return req.requestAttr("currentOrgId", "org1")
                .requestAttr("currentOrgRole", "owner")
                .requestAttr("currentUsername", "tester");
    }

    @Test
    @DisplayName("非法术语类型 → 400 + code 4001")
    void unknownTypeIs400WithCode4001() throws Exception {
        mockMvc.perform(get("/api/dictionary/terms").param("type", "不存在的类型"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(4001))
                .andExpect(jsonPath("$.msg").value("术语类型非法"));
    }

    @Test
    @DisplayName("空词表 → 400 + code 4001（提示语不变）")
    void emptyEntriesIs400() throws Exception {
        String body = """
                {"type":"disease","layer":"org","entries":[],"expectedVersion":"v1"}
                """;
        mockMvc.perform(asOrgOwner(post("/api/dictionary/terms/batch"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(4001))
                .andExpect(jsonPath("$.msg").value("词表为空：至少保留 1 条"));
    }

    @Test
    @DisplayName("整层乐观锁冲突 → 409 + code 4091（提示语不变）")
    void versionConflictIs409WithCode4091() throws Exception {
        when(dictionaryService.currentVersion(anyString(), anyString())).thenReturn("v2");
        String body = """
                {"type":"disease","layer":"org","entries":[{"standardTerm":"感冒","aliases":[]}],
                 "expectedVersion":"v1"}
                """;
        mockMvc.perform(asOrgOwner(post("/api/dictionary/terms/batch"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(4091))
                .andExpect(jsonPath("$.msg").value("词典已被他人修改，请刷新后重试"));
    }
}

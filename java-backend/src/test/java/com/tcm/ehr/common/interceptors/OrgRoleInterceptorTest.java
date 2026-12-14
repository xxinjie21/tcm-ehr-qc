package com.tcm.ehr.common.interceptors;

import com.tcm.ehr.common.auth.OrgRoleInterceptor;

import com.tcm.ehr.common.auth.RequireOrgRole;
import com.tcm.ehr.common.web.RequestUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 组内角色注解的多角色放行契约：成员只读名单可读，写接口仍只放组长，
 * 跨组织路径依旧拒绝（不因放开只读而放松归属校验）。
 */
class OrgRoleInterceptorTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new ProbeController())
                .addInterceptors(new OrgRoleInterceptor(new ObjectMapper()))
                .build();
    }

    @Test
    void memberCanReadOwnOrgMembers() throws Exception {
        mockMvc.perform(get("/api/orgs/{id}/members", "org-a")
                        .requestAttr(RequestUtils.ATTR_ORG_ID, "org-a")
                        .requestAttr(RequestUtils.ATTR_ORG_ROLE, "member"))
                .andExpect(status().isOk());
    }

    @Test
    void memberCannotManageMembers() throws Exception {
        mockMvc.perform(get("/api/orgs/{id}/members/manage", "org-a")
                        .requestAttr(RequestUtils.ATTR_ORG_ID, "org-a")
                        .requestAttr(RequestUtils.ATTR_ORG_ROLE, "member"))
                .andExpect(status().isForbidden());
    }

    @Test
    void ownerCanReadAndManage() throws Exception {
        mockMvc.perform(get("/api/orgs/{id}/members", "org-a")
                        .requestAttr(RequestUtils.ATTR_ORG_ID, "org-a")
                        .requestAttr(RequestUtils.ATTR_ORG_ROLE, "owner"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/orgs/{id}/members/manage", "org-a")
                        .requestAttr(RequestUtils.ATTR_ORG_ID, "org-a")
                        .requestAttr(RequestUtils.ATTR_ORG_ROLE, "owner"))
                .andExpect(status().isOk());
    }

    @Test
    void otherOrgPathStillRejected() throws Exception {
        mockMvc.perform(get("/api/orgs/{id}/members", "org-b")
                        .requestAttr(RequestUtils.ATTR_ORG_ID, "org-a")
                        .requestAttr(RequestUtils.ATTR_ORG_ROLE, "member"))
                .andExpect(status().isForbidden());
    }

    @RestController
    static class ProbeController {
        @RequireOrgRole(value = {"owner", "member"}, pathVar = "id")
        @GetMapping("/api/orgs/{id}/members")
        public String members() { return "ok"; }

        @RequireOrgRole(value = "owner", pathVar = "id")
        @GetMapping("/api/orgs/{id}/members/manage")
        public String manage() { return "ok"; }
    }
}

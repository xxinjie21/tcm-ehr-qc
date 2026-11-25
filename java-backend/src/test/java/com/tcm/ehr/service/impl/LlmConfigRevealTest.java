package com.tcm.ehr.service.impl;

import com.tcm.ehr.common.config.LlmConfig;
import com.tcm.ehr.common.config.LlmConfigStore;
import com.tcm.ehr.common.config.LlmProperties;
import com.tcm.ehr.common.utils.LlmClient;
import com.tcm.ehr.common.utils.LlmSecretCipher;
import com.tcm.ehr.domain.po.UserLlmConfig;
import com.tcm.ehr.mapper.UserLlmConfigMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/** 密钥显隐契约：查看接口只回当前用户自己的明文，不串用户。 */
class LlmConfigRevealTest {

    private static final String KEY_A = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";
    private static final String SALT = "9f2c7a41b3e58d60";
    private static final String CFG = "target/no-such-llm-config-reveal-test.json";

    private LlmConfigServiceImpl service;
    private LlmConfigStore store;

    @BeforeEach
    void setUp() {
        Map<String, UserLlmConfig> rows = new ConcurrentHashMap<>();
        UserLlmConfigMapper mapper = org.mockito.Mockito.mock(UserLlmConfigMapper.class);
        org.mockito.Mockito.when(mapper.selectById(org.mockito.ArgumentMatchers.any()))
                .thenAnswer(inv -> {
                    Object id = inv.getArgument(0);
                    return rows.get(String.valueOf(id));
                });
        org.mockito.Mockito.when(mapper.insert(org.mockito.ArgumentMatchers.any(UserLlmConfig.class)))
                .thenAnswer(inv -> {
                    UserLlmConfig r = inv.getArgument(0);
                    rows.put(r.getUserId(), r);
                    return 1;
                });
        org.mockito.Mockito.when(mapper.updateById(org.mockito.ArgumentMatchers.any(UserLlmConfig.class)))
                .thenAnswer(inv -> {
                    UserLlmConfig r = inv.getArgument(0);
                    rows.put(r.getUserId(), r);
                    return 1;
                });

        LlmProperties p = new LlmProperties();
        p.setProvider("ollama");
        p.setConfigFile(CFG);
        LlmSecretCipher cipher = new LlmSecretCipher(KEY_A, SALT);
        store = new LlmConfigStore(p, new ObjectMapper(), mapper, cipher);
        service = new LlmConfigServiceImpl(store, org.mockito.Mockito.mock(LlmClient.class));
    }

    private void loginAs(String userId) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setAttribute("currentUserId", userId);
        req.setAttribute("currentUsername", userId);
        req.setAttribute("currentRole", "用户");
        req.setAttribute("currentOrgId", "");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));
    }

    @Test
    void revealReturnsOnlyCurrentUsersPlainKey() {
        loginAs("u-a");
        store.saveFor("u-a", new LlmConfig(true, "openai", "https://a.example/v1", "sk-a", "m-a", 0.2D, 30000));
        assertEquals("sk-a", service.revealApiKey(), "点眼睛应看到本人真实密钥，不是掩码");

        loginAs("u-b");
        assertNotEquals("sk-a", service.revealApiKey(), "B 不能拿到 A 的密钥");
    }
}

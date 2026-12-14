package com.tcm.ehr.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.tcm.ehr.domain.po.OperationLog;
import com.tcm.ehr.domain.po.Organization;
import com.tcm.ehr.domain.po.OrganizationMember;
import com.tcm.ehr.domain.po.User;
import com.tcm.ehr.mapper.OperationLogMapper;
import com.tcm.ehr.mapper.OrgMapper;
import com.tcm.ehr.mapper.OrgMemberMapper;
import com.tcm.ehr.mapper.UserMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 日志可见范围：管理员看全部 / 组长看本组成员与自己 / 其余人只看自己。
 *
 * <p>这属于<b>数据可见性</b>而非展示逻辑：判错一档就是越权读别人的操作记录，
 * 必须逐档锁死，不能靠「前端本来就看不到」兜底。</p>
 */
class LogServiceImplTest {

    private OperationLogMapper logMapper;
    private OrgMapper orgMapper;
    private OrgMemberMapper memberMapper;
    private UserMapper userMapper;
    private LogServiceImpl service;

    /** 捕获 page() 实际下发的 wrapper —— 可见范围就藏在这个对象里 */
    private QueryWrapper<OperationLog> capturedWrapper;

    @BeforeEach
    void setUp() {
        logMapper = mock(OperationLogMapper.class);
        orgMapper = mock(OrgMapper.class);
        memberMapper = mock(OrgMemberMapper.class);
        userMapper = mock(UserMapper.class);
        service = new LogServiceImpl(logMapper, orgMapper, memberMapper, userMapper);

        capturedWrapper = null;
        // selectPage 默认返回 null 会让 page() NPE，这里统一给一个空页。
        // 用 thenAnswer 顺手把 wrapper 记下来：ArgumentCaptor 只在 verify() 时回填，
        // 放在 stubbing() 里捕获永远是 null。
        when(logMapper.selectPage(any(), any())).thenAnswer(inv -> {
            capturedWrapper = inv.getArgument(1);
            return new Page<>(1, 10);
        });
        when(orgMapper.selectBatchIds(any())).thenReturn(List.of());
        when(memberMapper.selectList(any())).thenReturn(List.of());
        when(userMapper.selectBatchIds(any())).thenReturn(List.of());
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    private void loginAs(String role, String orgId, String orgRole, String username) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setAttribute("currentUserId", "u-1");
        req.setAttribute("currentUsername", username);
        req.setAttribute("currentRole", role);
        req.setAttribute("currentOrgId", orgId == null ? "" : orgId);
        req.setAttribute("currentOrgRole", orgRole);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));
    }

    /** 跑一次 page() 并把下发的 wrapper 渲染出来（渲染后参数表才会填充） */
    private QueryWrapper<OperationLog> wrapperAfterPage() {
        service.page(null, null, null, null, null, 1, 10);
        QueryWrapper<OperationLog> w = capturedWrapper;
        assertTrue(w != null, "selectPage 未被调用");
        w.getSqlSegment();
        return w;
    }

    /** 造一个组内成员：organization_members 一行 + users 一行 */
    private void orgHasMembers(String orgId, String... usernames) {
        List<OrganizationMember> rows = new ArrayList<>();
        List<User> users = new ArrayList<>();
        for (int i = 0; i < usernames.length; i++) {
            OrganizationMember m = new OrganizationMember();
            m.setOrgId(orgId);
            m.setUserId("u-" + i);
            rows.add(m);

            User u = new User();
            u.setId("u-" + i);
            u.setUsername(usernames[i]);
            users.add(u);
        }
        when(memberMapper.selectList(any())).thenReturn(rows);
        when(userMapper.selectBatchIds(any())).thenReturn(users);
    }

    // ------------------------------------------------------------------ 可见范围

    /** 管理员：无条件，能看到全部组织的日志 */
    @Test
    void adminSeesAllOrgs() {
        loginAs("管理员", "", null, "admin");
        String sql = wrapperAfterPage().getSqlSegment();
        assertFalse(sql.contains("org_id"), "管理员不应带组织过滤：" + sql);
        assertFalse(sql.contains("operator"), "管理员不应带操作人过滤：" + sql);
    }

    /** 组长：本组成员 + 自己，看不到组外账号（如管理员）的记录 */
    @Test
    void ownerSeesGroupMembersAndSelf() {
        loginAs("用户", "g1", "owner", "owner1");
        orgHasMembers("g1", "member1", "member2");

        QueryWrapper<OperationLog> w = wrapperAfterPage();
        String sql = w.getSqlSegment();
        Map<String, Object> vals = w.getParamNameValuePairs();
        assertTrue(sql.contains("operator"), "组长应按操作人集合过滤：" + sql);
        assertFalse(sql.contains("org_id"), "按人取范围后不再叠加组织条件：" + sql);
        assertTrue(vals.containsValue("member1"), vals.toString());
        assertTrue(vals.containsValue("member2"), vals.toString());
        assertTrue(vals.containsValue("owner1"), "组长本人的记录也要能看到：" + vals);
    }

    /** 组员：只看自己，且不按组织放宽 */
    @Test
    void memberSeesOnlySelf() {
        loginAs("用户", "g1", "member", "member1");
        QueryWrapper<OperationLog> w = wrapperAfterPage();
        String sql = w.getSqlSegment();
        Map<String, Object> vals = w.getParamNameValuePairs();
        assertFalse(sql.contains("org_id"), "组员不应按组织过滤（换组后旧记录仍要可见）：" + sql);
        assertTrue(sql.contains("operator"), "组员只能看自己：" + sql);
        assertTrue(vals.containsValue("member1"), vals.toString());
    }

    /** 无组织：只能看自己，且不能带组织过滤（没有组织可依） */
    @Test
    void noOrgSeesOnlySelf() {
        loginAs("用户", "", null, "nobody");
        QueryWrapper<OperationLog> w = wrapperAfterPage();
        String sql = w.getSqlSegment();
        assertFalse(sql.contains("org_id"), "无组织时不应按组织过滤：" + sql);
        assertTrue(sql.contains("operator"), "无组织时只能看自己：" + sql);
        assertTrue(w.getParamNameValuePairs().containsValue("nobody"), w.getParamNameValuePairs().toString());
    }

    /** 独立操作人与时间范围筛选真实下发到 SQL（管理员无范围收窄，只看这两项） */
    @Test
    void operatorAndTimeRangeFiltersAreApplied() {
        loginAs("管理员", "", null, "admin");
        service.page(null, null, "alice", "2026-01-01 00:00:00", "2026-01-31 23:59:59", 1, 10);
        QueryWrapper<OperationLog> w = capturedWrapper;
        assertTrue(w != null, "selectPage 未被调用");
        String sql = w.getSqlSegment();
        Map<String, Object> vals = w.getParamNameValuePairs();
        assertTrue(sql.contains("operator"), "应带独立操作人条件：" + sql);
        assertTrue(sql.contains("log_time"), "应带时间范围条件：" + sql);
        assertTrue(vals.containsValue("alice"), vals.toString());
        assertTrue(vals.containsValue("2026-01-01 00:00:00"), vals.toString());
        assertTrue(vals.containsValue("2026-01-31 23:59:59"), vals.toString());
    }

    // ------------------------------------------------------------------ 类型下拉

    /** 类型下拉与列表同一套范围：组员只统计自己的操作类型 */
    @Test
    void actionsFollowSameVisibilityForMember() {
        loginAs("用户", "g1", "member", "member1");
        when(logMapper.selectObjs(any())).thenAnswer(inv -> {
            capturedWrapper = inv.getArgument(0);
            return List.of("词典导入");
        });

        List<String> actions = service.actions();

        assertEquals(List.of("词典导入"), actions);
        QueryWrapper<OperationLog> w = capturedWrapper;
        assertTrue(w != null, "selectObjs 未被调用");
        w.getSqlSegment();
        assertTrue(w.getSqlSelect().toUpperCase().contains("DISTINCT"), "应去重：" + w.getSqlSelect());
        assertTrue(w.getParamNameValuePairs().containsValue("member1"), w.getParamNameValuePairs().toString());
    }

    // ------------------------------------------------------------------ 所属组织列

    /** 「所属组织」列：org_id 解析成组织名；查不到的给「—」而不是空串 */
    @Test
    void fillsOrgNameAndUsesDashWhenUnknown() {
        Organization org = new Organization();
        org.setId("g1");
        org.setName("针灸组");
        when(orgMapper.selectBatchIds(any())).thenReturn(List.of(org));

        Page<OperationLog> page = new Page<>(1, 10);
        page.setRecords(List.of(log("g1"), log("g-deleted")));
        when(logMapper.selectPage(any(), any())).thenAnswer(inv -> page);

        Map<String, Object> res = service.page(null, null, null, null, null, 1, 10);

        @SuppressWarnings("unchecked")
        List<OperationLog> rows = (List<OperationLog>) res.get("list");
        assertEquals("针灸组", rows.get(0).getOrgName());
        assertEquals("—", rows.get(1).getOrgName(),
                "组织已删的日志要显示「—」，空串会被误读成「查到了但没值」");
    }

    private OperationLog log(String orgId) {
        OperationLog l = new OperationLog();
        l.setOperator("u1");
        l.setOrgId(orgId);
        return l;
    }

    // ------------------------------------------------------------------ 导出

    /** 导出 CSV 带上「所属组织」列，否则导出与页面对不上 */
    @Test
    void csvContainsOrgColumn() {
        Organization org = new Organization();
        org.setId("g1");
        org.setName("针灸组");
        when(orgMapper.selectBatchIds(any())).thenReturn(List.of(org));
        when(logMapper.selectList(any())).thenReturn(List.of(log("g1")));

        String csv = new String(service.exportCsv(null, null, null, null, null), StandardCharsets.UTF_8);

        assertTrue(csv.contains("所属组织"), csv);
        assertTrue(csv.contains("针灸组"), csv);
    }
}

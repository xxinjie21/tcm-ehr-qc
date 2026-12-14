package com.tcm.ehr.service.impl;

import com.tcm.ehr.common.api.Result;


import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.tcm.ehr.domain.po.OrganizationMember;
import com.tcm.ehr.domain.po.OperationLog;
import com.tcm.ehr.common.web.RequestUtils;
import com.tcm.ehr.mapper.OrgMapper;
import com.tcm.ehr.mapper.OrgMemberMapper;
import com.tcm.ehr.mapper.OperationLogMapper;
import com.tcm.ehr.mapper.UserMapper;
import com.tcm.ehr.service.ILogService;
import com.tcm.ehr.domain.po.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.tcm.ehr.domain.po.Organization;
import java.util.LinkedHashSet;
import java.util.Set;

        /**
         * 操作日志审计实现：读 operation_log 做分页筛选与导出。
         * 可见范围三档 —— 管理员全部 / 组长（本组成员 + 自己）/ 其余人只有自己。
         */
@Slf4j
@Service
@RequiredArgsConstructor
public class LogServiceImpl implements ILogService {

    /** 页面展示用的时间格式 */
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 本实体的 Mapper，统一命名为 baseMapper（附录 A.1 #21） */
    private final OperationLogMapper baseMapper;
    private final OrgMapper orgMapper;
    private final OrgMemberMapper memberMapper;
    private final UserMapper userMapper;

    /** 分页查询操作日志。 */
    @Override
    public Map<String, Object> page(String action, String keyword, String operator,
                                    String startTime, String endTime, int page, int size) {
        // 1. 分页参数后备为 1（非法分页会让 SQL 报错），条件走统一 wrapper
        Page<OperationLog> p = baseMapper.selectPage(
                new Page<>(Math.max(page, 1), Math.max(size, 1)),
                buildWrapper(action, keyword, operator, startTime, endTime));
        // 2. 固定顺序装 total / list，前端按 key 取
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", p.getTotal());
        // 3. 「所属组」列展示用：库里只有 org_id，这里解析成组织名
        fillOrgNames(p.getRecords());
        result.put("list", p.getRecords());
        return result;
    }

    /** 按对象查活动流（对标 D3）。 */
    @Override
    public Map<String, Object> pageByObject(String objectType, String objectId, int page, int size) {
        QueryWrapper<OperationLog> w = buildWrapper(null, null, null, null, null)
                .eq("object_type", objectType == null ? null : objectType.trim())
                .eq("object_id", objectId == null ? null : objectId.trim())
                .orderByDesc("log_time");
        Page<OperationLog> p = baseMapper.selectPage(
                new Page<>(Math.max(page, 1), Math.max(size, 1)), w);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", p.getTotal());
        fillOrgNames(p.getRecords());
        result.put("list", p.getRecords());
        return result;
    }

    /** 取全部操作类型，供筛选下拉框使用。 */
    @Override
    public List<String> actions() {
        // 1. 与列表同一套可见范围：下拉里出现的类型只能是「列表里真能看到」的那些，
        //    否则「存在 X 操作」本身就是泄漏
        QueryWrapper<OperationLog> w = new QueryWrapper<>();
        applyVisibility(w);
        // 2. 去重后按字典序，前端直接渲染
        w.select("DISTINCT action").isNotNull("action").orderByAsc("action");
        List<String> out = new ArrayList<>();
        for (Object v : baseMapper.selectObjs(w)) {
            if (v != null) {
                out.add(String.valueOf(v));
            }
        }
        return out;
    }

    /** 按条件取全部日志（不分页），供导出使用。 */
    @Override
    public List<OperationLog> listForExport(String action, String keyword, String operator,
                                            String startTime, String endTime) {
        List<OperationLog> rows = baseMapper.selectList(
                buildWrapper(action, keyword, operator, startTime, endTime));
        fillOrgNames(rows);
        return rows;
    }

    /** 导出日志为 CSV 字节流。 */
    @Override
    public byte[] exportCsv(String action, String keyword, String operator,
                            String startTime, String endTime) {
        return csvBytes(listForExport(action, keyword, operator, startTime, endTime));
    }


    /** 生成带 UTF-8 BOM 的 CSV 字节（Excel 正确识别中文） */
    private byte[] csvBytes(List<OperationLog> rows) {
        // 1. 写表头
        StringBuilder sb = new StringBuilder();
        sb.append("操作时间,操作人,角色,所属组织,操作类型,操作对象,详情\n");
        // 2. 逐条拼行（字段值按 CSV 规则转义）
        for (OperationLog l : rows) {
            sb.append(csv(l.getLogTime() == null ? "" : l.getLogTime().format(TS))).append(',')
                    .append(csv(l.getOperator())).append(',')
                    .append(csv(l.getRole())).append(',')
                    .append(csv(l.getOrgName())).append(',')
                    .append(csv(l.getAction())).append(',')
                    .append(csv(l.getTarget())).append(',')
                    .append(csv(l.getDetail())).append('\n');
        }
        // 3. 前置 UTF-8 BOM 后返回
        byte[] body = sb.toString().getBytes(StandardCharsets.UTF_8);
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] out = new byte[bom.length + body.length];
        System.arraycopy(bom, 0, out, 0, bom.length);
        System.arraycopy(body, 0, out, bom.length, body.length);
        return out;
    }

    /** 批量把 orgId 解析成组织名回填到 orgName。 */
    private void fillOrgNames(List<OperationLog> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        // 1. 去重收集本页出现过的组织 ID
        Set<String> ids = new LinkedHashSet<>();
        for (OperationLog l : rows) {
            if (l.getOrgId() != null && !l.getOrgId().isBlank()) {
                ids.add(l.getOrgId());
            }
        }
        if (ids.isEmpty()) {
            for (OperationLog l : rows) {
                l.setOrgName("—");
            }
            return;
        }
        // 2. 一次性取回 id -> 名称
        Map<String, String> nameById = new HashMap<>();
        for (Organization o
                : orgMapper.selectBatchIds(ids)) {
            nameById.put(o.getId(), o.getName());
        }
        // 3. 回填；解析不到给「—」
        for (OperationLog l : rows) {
            String name = l.getOrgId() == null ? null : nameById.get(l.getOrgId());
            l.setOrgName(name == null || name.isBlank() ? "—" : name);
        }
    }

    /** 组装筛选条件：可见范围 + 类型 / 关键字 / 操作人 / 时间范围 */
    private QueryWrapper<OperationLog> buildWrapper(String action, String keyword,
                                                    String operator, String startTime,
                                                    String endTime) {
        QueryWrapper<OperationLog> w = new QueryWrapper<>();
        // 1. 先按身份圈定可见范围（page / listForExport / exportCsv 共用这一处）
        applyVisibility(w);
        // 2. 操作类型精确匹配
        if (action != null && !action.isBlank()) {
            w.eq("action", action.trim());
        }
        // 3. 关键字三列任一命中
        if (keyword != null && !keyword.isBlank()) {
            String k = keyword.trim();
            w.and(q -> q.like("operator", k).or().like("target", k).or().like("detail", k));
        }
        // 4. 独立操作人：与可见范围叠加。成员传别人的名字不会越权 ——
        // 上面已按 operator=自己收窄，这里再 eq 只会得到空集。
        if (operator != null && !operator.isBlank()) {
            w.eq("operator", operator.trim());
        }
        // 5. 时间范围闭区间。入参是 'YYYY-MM-DD HH:mm:ss'，与 MySQL datetime 可直接比较；
        // 只给一端也生效（排查「某天之后」这类问题）。
        if (startTime != null && !startTime.isBlank()) {
            w.ge("log_time", startTime.trim());
        }
        if (endTime != null && !endTime.isBlank()) {
            w.le("log_time", endTime.trim());
        }
        // 6. 时间倒序
        w.orderByDesc("log_time");
        return w;
    }

    /**
     * 按当前身份圈定日志可见范围：管理员全部 / 组长看本组成员与自己 / 其余人只看自己。
     * 列表、导出、类型下拉都调用本方法，避免三处口径各写一遍而漂移。
     */
    private void applyVisibility(QueryWrapper<OperationLog> w) {
        // 1. 管理员不受限
        if (RequestUtils.isAdmin()) {
            return;
        }
        String self = RequestUtils.currentUsername();
        // 2. 组长：本组织全部成员的用户名 + 自己
        String orgId = RequestUtils.currentOrgId();
        if (orgId != null && !orgId.isBlank() && RequestUtils.isOrgOwner()) {
            Set<String> operators = memberUsernames(orgId);
            operators.add(self);
            w.in("operator", operators);
            return;
        }
        // 3. 组员与无组织账号：只有自己的记录
        w.eq("operator", self);
    }

    /** 取某组织的成员用户名集合（organization_members → users，两次查询） */
    private Set<String> memberUsernames(String orgId) {
        // 1. 组织成员表只有 user_id，先收 id
        Set<String> userIds = new LinkedHashSet<>();
        for (OrganizationMember m : memberMapper.selectList(
                new QueryWrapper<OrganizationMember>().eq("org_id", orgId))) {
            if (m.getUserId() != null && !m.getUserId().isBlank()) {
                userIds.add(m.getUserId());
            }
        }
        // 2. 一次 IN 取回用户名（日志表只存用户名，没有 user_id 列）
        Set<String> names = new LinkedHashSet<>();
        if (!userIds.isEmpty()) {
            for (User u : userMapper.selectBatchIds(userIds)) {
                if (u.getUsername() != null && !u.getUsername().isBlank()) {
                    names.add(u.getUsername());
                }
            }
        }
        return names;
    }

    /** CSV 字段转义：含逗号 / 引号 / 换行时用引号包裹，内部引号翻倍 */
    private String csv(String s) {
        // 1. null 给空串（CSV 里空字段就是空）
        if (s == null) {
            return "";
        }
        // 2. 内部引号翻倍
        String v = s.replace("\"", "\"\"");
        // 3. 含分隔符或换行才加引号包裹
        if (v.contains(",") || v.contains("\n") || v.contains("\"")) {
            return "\"" + v + "\"";
        }
        return v;
    }
}

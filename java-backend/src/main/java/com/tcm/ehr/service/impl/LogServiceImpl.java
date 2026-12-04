package com.tcm.ehr.service.impl;

import com.tcm.ehr.common.api.Result;


import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.tcm.ehr.domain.po.OrganizationMember;
import com.tcm.ehr.domain.po.OperationLog;
import com.tcm.ehr.common.web.RequestUtils;
import com.tcm.ehr.mapper.OrgMapper;
import com.tcm.ehr.mapper.OperationLogMapper;
import com.tcm.ehr.service.ILogService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

        /**
         * 操作日志审计实现：读 operation_log 做分页筛选与导出。规则调整后：归档文件与 purge 均已删，
         * 现在只剩「读库 + 导 CSV」。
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
        // 1. 成员不能从下拉看到别人的操作类型。
        // 三档可见范围见 buildWrapper；这里要单独传给硬编码 SQL（不能复用 wrapper）。
        String orgId = RequestUtils.currentOrgId();
        String operator = RequestUtils.currentUsername();
        if (RequestUtils.isAdmin()) {
            return baseMapper.selectDistinctActions(null, null);
        }
        if (orgId != null && !orgId.isBlank()
                && RequestUtils.currentOrgRole().equals(OrganizationMember.ROLE_OWNER)) {
            return baseMapper.selectDistinctActions(orgId, null);
        }
        return baseMapper.selectDistinctActions(orgId, operator);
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
        java.util.Set<String> ids = new java.util.LinkedHashSet<>();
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
        for (com.tcm.ehr.domain.po.Organization o
                : orgMapper.selectBatchIds(ids)) {
            nameById.put(o.getId(), o.getName());
        }
        // 3. 回填；解析不到给「—」
        for (OperationLog l : rows) {
            String name = l.getOrgId() == null ? null : nameById.get(l.getOrgId());
            l.setOrgName(name == null || name.isBlank() ? "—" : name);
        }
    }

    /** 组装筛选条件：类型 / 关键字 / 操作人 / 时间范围 + 规则调整后的三档可见性范围 */
    private QueryWrapper<OperationLog> buildWrapper(String action, String keyword,
                                                    String operator, String startTime,
                                                    String endTime) {
        QueryWrapper<OperationLog> w = new QueryWrapper<>();
        // 1. 规则调整后四档范围：管理员全部 / 组长本组 /
        // 成员本组织自己 / 无组织自己（一次覆盖 page、listForExport、exportCsv）
        String orgId = RequestUtils.currentOrgId();
        String self = RequestUtils.currentUsername();
        if (RequestUtils.isAdmin()) {
            // 2. 管理员：无条件（看全部）
        } else if (orgId != null && !orgId.isBlank()) {
            w.eq("org_id", orgId);
            if (OrganizationMember.ROLE_MEMBER.equals(RequestUtils.currentOrgRole())) {
                // 3. 成员：只看自己在本组织内的操作
                w.eq("operator", self);
            }
            // 4. 所有者：本组织全员操作
        } else {
            // 5. 无组织：只能看自己
            w.eq("operator", self);
        }
        // 6. 操作类型精确匹配
        if (action != null && !action.isBlank()) {
            w.eq("action", action.trim());
        }
        // 7. 关键字三列任一命中
        if (keyword != null && !keyword.isBlank()) {
            String k = keyword.trim();
            w.and(q -> q.like("operator", k).or().like("target", k).or().like("detail", k));
        }
        // 8. 独立操作人：与三档范围叠加。成员传别人的名字不会越权 ——
        // 上面已按 operator=自己收窄，这里再 eq 只会得到空集。
        if (operator != null && !operator.isBlank()) {
            w.eq("operator", operator.trim());
        }
        // 9. 时间范围闭区间。入参是 'YYYY-MM-DD HH:mm:ss'，与 MySQL datetime 可直接比较；
        // 只给一端也生效（排查「某天之后」这类问题）。
        if (startTime != null && !startTime.isBlank()) {
            w.ge("log_time", startTime.trim());
        }
        if (endTime != null && !endTime.isBlank()) {
            w.le("log_time", endTime.trim());
        }
        // 10. 时间倒序
        w.orderByDesc("log_time");
        return w;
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

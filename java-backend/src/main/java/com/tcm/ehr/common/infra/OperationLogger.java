package com.tcm.ehr.common.infra;

import com.tcm.ehr.common.auth.JwtInterceptor;

import com.tcm.ehr.common.web.RequestUtils;


import com.tcm.ehr.domain.po.OperationLog;
import com.tcm.ehr.mapper.OperationLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 操作日志：关键操作（清洗 / 导出 / 词典导入 / 词典回滚 / 人工复核 / 批量重算）
 * 只入库，写 operation_log 表，是审计页 {@code GET /api/logs} 的唯一数据源。
 *
 * 规则调整后不再落文件：原「文件 + 库」双写已删，配置项 {@code log.operation-file}
 * 与 {@code logs/operation.log} 一并作废（{@code logs/} 目录此后后端零引用，
 * {@code .gitignore} 里的 {@code logs/} 保留无害）。
 *
 * 规则调整后不记 IP（PIPL 最小必要）。
 *
 * 已知代价（用户已同意）：入库失败时没有文件后备，仅打 WARN。该条操作在审计页缺失。
 *
 * 操作人 / 角色取自 JwtInterceptor 写入的 request 属性（见 {@link RequestUtils}）。
 * ⚠️ 后台线程（异步任务）读不到线程绑定的 request 属性，会取到 {@code "unknown"}；
 * 异步任务须用 {@link #log(String, String, String, String, String)} 显式传提交时捕获的操作人与角色。
 *
 * <p>为什么不做成 {@code @OperationLog} 注解 + 切面（审计日志的常见做法）：三处硬约束，
 * 注解在本项目覆盖不了，强行改会丢审计语义——
 * <ul>
 *   <li>被拒路径也要留痕：导出被拒时先写日志再抛异常，{@code @AfterReturning} 不会执行；</li>
 *   <li>明细来自局部量："共 N 条，去重 M 条"是业务算出来的，不在入参也不总在返回值里；</li>
 *   <li>本类在 Service 内部被自调用（词典归档、批量重算），Spring 代理不拦截自调用。</li>
 * </ul>
 * 因此保持显式调用：写法只有一种，日志点与业务判断同一处，改业务就能看到日志要不要跟着改。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OperationLogger {

    /** 库字段长度上限（与 database-init.sql 对齐），超长截断，避免插入失败丢整条 */
    private static final int MAX_OPERATOR = 50;
    private static final int MAX_ROLE = 20;
    private static final int MAX_ACTION = 50;
    private static final int MAX_TARGET = 255;
    /** 与库列 object_type 对齐 */
    private static final int MAX_OBJECT_TYPE = 32;
    /** 与库列 object_id 对齐 */
    private static final int MAX_OBJECT_ID = 64;

    private final OperationLogMapper operationLogMapper;

    /** 记录一条关键操作。 */
    public void log(String action, String target, String detail) {
        // 1. 从当前请求取操作人上下文（脱离 Web 请求时各字段为 "unknown"）
        log(action, target, detail, RequestUtils.currentUsername(), RequestUtils.currentRole());
    }

    /** 记录一条关键操作，操作人与角色由调用方指定。 */
    public void log(String action, String target, String detail, String operator, String role) {
        // 1. 同步任务（如导入 / 清洗）由本重载走请求线程，组从 RequestUtils 取；
        // 异步任务（批量重算）用 6 参重载显式传组快照
        groupLog(action, target, detail, operator, role, RequestUtils.currentOrgId(), null, null);
    }

    /** 记录一条关键操作，操作人 / 角色 / 组由调用方指定。 */
    public void log(String action, String target, String detail, String operator, String role, String orgId) {
        groupLog(action, target, detail, operator, role, orgId, null, null);
    }

    /** 记录一条**对象级**操作（对标 D3「活动流 / 变更审计」）。 */
    public void logOnObject(String action, String target, String detail,
                            String objectType, String objectId) {
        groupLog(action, target, detail, RequestUtils.currentUsername(), RequestUtils.currentRole(),
                RequestUtils.currentOrgId(), objectType, objectId);
    }

    /** 写一条操作日志，含对象标识与组织 */
    private void groupLog(String action, String target, String detail, String operator, String role, String orgId,
                          String objectType, String objectId) {
        // 1. 截断到秒：库列 DATETIME(0) 对小数秒是四舍五入，不截断会让同一操作在不同出口相差 1 秒
        LocalDateTime now = LocalDateTime.now().withNano(0);
        // 2. 对象标识成对使用：只有类型没 ID（或反之）一律视为没有对象，不写半截数据
        boolean hasObject = objectType != null && !objectType.isBlank()
                && objectId != null && !objectId.isBlank();
        insertDb(now, operator, role, action, target, detail,
                orgId == null || orgId.isBlank() ? null : orgId.trim(),
                hasObject ? objectType.trim() : null,
                hasObject ? objectId.trim() : null);
    }

    /** 入库（审计页唯一数据源）；失败仅告警，不阻塞业务 */
    private void insertDb(LocalDateTime now, String operator, String role,
                          String action, String target, String detail, String orgId,
                          String objectType, String objectId) {
        try {
            // 1. 各字段按列宽截断：超长会撞库列长度限制
            OperationLog row = new OperationLog();
            row.setLogTime(now);
            row.setOperator(cut(operator, MAX_OPERATOR));
            row.setRole(cut(role, MAX_ROLE));
            row.setAction(cut(action, MAX_ACTION));
            row.setObjectType(cut(objectType, MAX_OBJECT_TYPE));
            row.setObjectId(cut(objectId, MAX_OBJECT_ID));
            row.setTarget(cut(target, MAX_TARGET));
            row.setOrgId(orgId);
            // 2. 明细列不截断（TEXT 列），只去首尾空白
            row.setDetail(detail == null ? null : detail.trim());
            operationLogMapper.insert(row);
        } catch (Exception e) {
            // 3. 入库失败只告警，不该因此中断业务（代价：审计页缺该条，用户已知悉）
            log.warn("[操作日志] 入库失败（不影响业务）: {}", e.getMessage());
        }
    }

    /** 按上限截断文本 */
    private static String cut(String s, int max) {
        // 1. null 保持 null（区分"没值"与"空串"）
        if (s == null) {
            return null;
        }
        // 2. 超长则截断到上限
        String text = s.trim();
        return text.length() <= max ? text : text.substring(0, max);
    }
}

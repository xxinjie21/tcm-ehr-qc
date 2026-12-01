package com.tcm.ehr.domain.po;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 课题组。对应 organizations 表。
 *
 * 状态机（批次 6 起取消审核，只剩三态）：active ↔ stopped
 * （管理员停用，只挡登录、数据保留）→ archived（管理员手动，前提「除所有者外没有成员」）。
 *
 * code 有 UNIQUE 约束，被拒时改写为 {@code rej_<orgId>_<原code>} 释放编码，
 * 否则一次拒绝会让该编码被永久占死。
 */
@Data
@TableName("organizations")
public class Organization {

    public static final String ACTIVE = "active";
    public static final String STOPPED = "stopped";
    /**
     * 归档：管理员手动，前提「除所有者外没有成员」。
     *
     * <p>2026-12-02：口径从「成员数必须为 0」改过来 —— 所有者自己就是一条成员行又不能被移除，
     * 原来的条件让这个状态永远进不去，而建组配额（3 个）的提示又让人「先归档」。</p>
     */
    public static final String ARCHIVED = "archived";


    private String id;
    /** 组唯一编码；申请时即校验，防抢占 */
    private String code;
    private String name;
    /** 用途说明（可选） */
    private String purpose;
    private String status;

    /**
     * 所有者用户 ID（批次 4 加列）。
     *
     * 冗余展示字段：权威是 {@code organization_members.role=owner}，
     * 两者在任何写路径下都同事务更新（批次 6 的创建 / 转让 / 改派）。
     */
    private String ownerUserId;
    /** 申请人（= 首任组长） */
    // ⚠️ 批次 6 去审核：appliedBy / reviewedBy / reviewedAt / rejectReason 四列
    //    已在批次 4 的 DDL 里删除，实体字段同步移除。留着会被 MyBatis 拼进 SELECT，
    //    报 Unknown column —— 这正是「DDL 删了、实体没删」那类不一致。
    private LocalDateTime createTime;
}

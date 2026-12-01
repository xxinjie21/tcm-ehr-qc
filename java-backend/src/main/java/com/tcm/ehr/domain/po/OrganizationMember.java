package com.tcm.ehr.domain.po;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 课题组成员。对应 organization_members 表。
 *
 * 组内角色刻意与 users.role 分开：后者是系统级（管理员/用户），
 * 前者是组内级（组长/组员），作用域不同，混在一张表上就无法表达「既是组长又是组员」。
 *
 * isPrimary 当前恒为 1（一人一组由应用层约束），但必须带上：
 * 查组 SQL 少了它，多组场景下取到哪组取决于 SQL 返回顺序，
 * 会让同一用户在不同请求看到不同数据。
 */
@Data
@TableName("organization_members")
public class OrganizationMember {

    public static final String ROLE_OWNER = "owner";
    public static final String ROLE_MEMBER = "member";

    private String id;
    private String orgId;
    private String userId;
    /**
     * owner=组长 / member=组员。
     *
     * 2026-12-01 起写权限只由 role 与 users.role 决定，原有的两个成员级授权位
     * （can_write_dictionary / can_write_qc_rules）连同表列一并删除 ——
     * 保留空列会让「授权位是否生效」长期处于说不清的状态。
     */
    private String role;

    /** 主组标记，预留一人多组 */
    private Integer isPrimary;
    private LocalDateTime createTime;
}

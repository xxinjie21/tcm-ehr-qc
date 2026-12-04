package com.tcm.ehr.domain.po;

import com.tcm.ehr.common.infra.RecordFilter;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

        /**
         * 用户表 users。对应表：users（系统账号表（用户名、BCrypt 密码、系统角色、状态））对应页面：
         * 登录页 /login、注册页 /register、我的课题组 /my-org、组织管理 /orgs
         */
@Data
@TableName("users")
public class User {

    /** 生效账号：可以是「无组织」状态（未加入组织时可见范围由 RecordFilter fail-closed 后备） */
    public static final String STATUS_ACTIVE = "active";
    public static final String STATUS_DISABLED = "disabled";

    @TableId(value = "id", type = IdType.ASSIGN_UUID)
    /** 用户主键 */
    private String id;
    /** 登录名，全局唯一（唯一索引后备并发注册） */
    private String username;
    /** BCrypt 哈希，永不存明文 */
    private String password;
    /** 系统级角色：管理员 / 用户（组长、组员、待分配池都是「用户」） */
    private String role;
    /** 注册时间 */
    private LocalDateTime createTime;
    /** active=有生效组 / disabled=停用 */
    private String status;
}

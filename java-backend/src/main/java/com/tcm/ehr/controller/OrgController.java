package com.tcm.ehr.controller;

import com.tcm.ehr.common.api.ForbiddenException;


import com.tcm.ehr.common.auth.RequireOrgRole;
import com.tcm.ehr.common.auth.RequireRole;
import com.tcm.ehr.common.infra.OperationLogger;
import com.tcm.ehr.common.web.RequestUtils;
import com.tcm.ehr.common.api.Result;
import com.tcm.ehr.domain.dto.OrgDTOs;
import com.tcm.ehr.domain.vo.OrgVOs;
import com.tcm.ehr.service.IOrgService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

        /**
         * 课题组（阶段2 R5）。
         *
         * 权限分三层：
         * - 我的组：登录即可（无组也能看自己是待分配池还是审批中）；
         * - 管理 / 审批：仅管理员（{@link RequireRole}）；
         * - 成员名单：本组成员均可查看（只读），路径 orgId 必须等于当前组；
         * - 成员管理（拉人 / 移除 / 转让）：组长 + 路径 orgId 必须等于当前组
         *       （{@link RequireOrgRole("owner")}，拦截器二次后备）。
         *
         * 错误码统一走既有约定：参数/状态非法 → 400；资源不存在 → 404（1006）；
         * 越权 → 403（由拦截器与 ForbiddenException 出口）。
         *
         * <pre>
         * 前端页面：我的课题组 /my-org、组织管理 /orgs
         * 数据表：organizations、organization_members、users
         * 接口一览（方法 / 请求 / 路径）：
         *   myOrgs                        GET    /api/orgs/mine
         *   switchOrg                     POST   /api/orgs/{id}/switch
         *   createOrg                     POST   /api/orgs
         *   archive                       POST   /api/orgs/{id}/archive
         *   reassignOwner                 POST   /api/orgs/{id}/reassign-owner
         *   searchUsers                   GET    /api/orgs/users
         *   memberCandidates              GET    /api/orgs/{id}/member-candidates
         * </pre>
         */
@RestController
@RequiredArgsConstructor
public class OrgController {

    private final IOrgService orgService;

    // 1.1. 组织 / 权限三条写路径同样写审计日志，与其余写入方保持一致
    private final OperationLogger operationLogger;

    /** 当前在哪个组织、我在里面是什么角色 */
    @GetMapping({"/api/my-org", "/api/my-group"})
    public Result<OrgVOs.MyOrgVO> myOrg() {
        return Result.ok(orgService.myOrg());
    }

    // ----------------------------------------------------------- 多组织（登录即可）

    /** 我加入了哪些组织 */
    @GetMapping("/api/orgs/mine")
    public Result<List<OrgVOs.MyOrgItem>> myOrgs() {
        return Result.ok(orgService.myOrgs());
    }

    /** 切换当前组织 */
    @PostMapping("/api/orgs/{id}/switch")
    public Result<Void> switchOrg(@PathVariable String id) {
        orgService.switchOrg(id);
        return Result.ok("已切换组织", null);
    }

    // ----------------------------------------------------------- 管理员

    /** 看所有组织，可以按状态筛 */
    @RequireRole(roles = {"管理员"})
    @GetMapping({"/api/orgs", "/api/groups"})
    public Result<List<OrgVOs.OrgInfo>> listOrgs(
            @RequestParam(required = false) String status) {
        return Result.ok(orgService.listOrgs(status));
    }

    /** 新建组织，建的人就是这个组织的负责人 */
    @PostMapping("/api/orgs")
    public Result<OrgVOs.OrgInfo> createOrg(@Valid @RequestBody OrgDTOs.CreateOrgRequest body) {
        return Result.ok("已创建，你是该组织所有者", orgService.createOrg(body, RequestUtils.currentUserId()));
    }

    /** 改组织名称和说明 */
    @RequireRole(roles = {"管理员"})
    @PutMapping({"/api/orgs/{id}", "/api/groups/{id}"})
    public Result<Void> updateOrg(@PathVariable String id, @Valid @RequestBody OrgDTOs.UpdateGroupRequest body) {
        orgService.updateOrg(id, body);
        return Result.ok("已更新", null);
    }

    /** 归档组织：以后不再使用，但数据留着 */
    @RequireRole(roles = {"管理员"})
    @PostMapping("/api/orgs/{id}/archive")
    public Result<Void> archive(@PathVariable String id, @Valid @RequestBody OrgDTOs.ArchiveOrgRequest body) {
        orgService.archive(id, body.getReason());
        return Result.ok("已归档", null);
    }

    /** 把组织换个负责人 */
    @RequireRole(roles = {"管理员"})
    @PostMapping("/api/orgs/{id}/reassign-owner")
    public Result<Void> reassignOwner(@PathVariable String id,
                                      @Valid @RequestBody OrgDTOs.TransferOwnerRequest body) {
        orgService.reassignOwner(id, body.getNewOwnerUserId());
        return Result.ok("已改派所有者", null);
    }

    /** 按关键词找人，用于添加成员 */
    @GetMapping("/api/orgs/users")
    public Result<List<OrgVOs.UserBriefVO>> searchUsers(@RequestParam String keyword) {
        return Result.ok(orgService.searchUsers(keyword));
    }

    /** 停用组织：成员暂时不能用了 */
    @RequireRole(roles = {"管理员"})
    @PostMapping({"/api/orgs/{id}/stop", "/api/groups/{id}/stop"})
    public Result<Void> stop(@PathVariable String id) {
        orgService.stop(id);
        // 停用会一次性锁掉全组成员的写入口，属于影响面最大的管理动作之一，必须留痕
        operationLogger.logOnObject("组织停用", id, "停用后该组织成员无法再访问业务数据", "organization", id);
        return Result.ok("已停用", null);
    }

    /** 恢复被停用的组织 */
    @RequireRole(roles = {"管理员"})
    @PostMapping({"/api/orgs/{id}/activate", "/api/groups/{id}/activate"})
    public Result<Void> activate(@PathVariable String id) {
        orgService.activate(id);
        operationLogger.logOnObject("组织恢复", id, "恢复后该组织成员可重新访问业务数据", "organization", id);
        return Result.ok("已恢复", null);
    }

    // ----------------------------------------------------------- 所有者（本组织）

    /** 列出组织成员 */
    @RequireOrgRole(value = {"owner", "member"}, pathVar = "id")
    @GetMapping({"/api/orgs/{id}/members", "/api/groups/{id}/members"})
    public Result<List<OrgVOs.MemberInfo>> members(@PathVariable String id) {
        return Result.ok(orgService.members(id));
    }

    /** 列出还能加进组织的用户 */
    @RequireRole(roles = {"管理员"})
    @GetMapping("/api/orgs/{id}/member-candidates")
    public Result<List<OrgVOs.MemberInfo>> memberCandidates(@PathVariable String id) {
        return Result.ok(orgService.membersForAdmin(id));
    }

    /** 把某个人加成组织成员 */
    @RequireOrgRole(value = "owner", pathVar = "id")
    @PostMapping({"/api/orgs/{id}/members", "/api/groups/{id}/members"})
    public Result<Void> addMember(@PathVariable String id, @Valid @RequestBody OrgDTOs.AddMemberRequest body) {
        orgService.addMember(id, body.getUserId());
        return Result.ok("已加入", null);
    }

    /** 把某个人移出组织 */
    @RequireOrgRole(value = "owner", pathVar = "id")
    @DeleteMapping({"/api/orgs/{id}/members/{userId}", "/api/groups/{id}/members/{userId}"})
    public Result<Void> removeMember(@PathVariable String id, @PathVariable String userId) {
        orgService.removeMember(id, userId);
        operationLogger.log("移除成员", id, "移除成员 " + userId);
        return Result.ok("已移除", null);
    }

    /** 把负责人身份转给别人 */
    @RequireOrgRole(value = "owner", pathVar = "id")
    @PutMapping({"/api/orgs/{id}/members/{userId}/transfer-owner", "/api/groups/{id}/members/{userId}/transfer-owner"})
    public Result<Void> transferOwner(@PathVariable String id, @PathVariable String userId,
                                      @Valid @RequestBody OrgDTOs.TransferOwnerRequest body) {
        orgService.transferOwner(id, body.getNewOwnerUserId());
        operationLogger.log("转让所有权", id, "新所有者 " + body.getNewOwnerUserId());
        return Result.ok("所有者已转让", null);
    }

    /** 自己退出组织 */
    @RequireOrgRole(value = "owner", pathVar = "id")
    @PostMapping({"/api/orgs/{id}/leave", "/api/groups/{id}/leave"})
    public Result<Void> leave(@PathVariable String id) {
        orgService.leave(id);
        return Result.ok("已退出组织", null);
    }

}

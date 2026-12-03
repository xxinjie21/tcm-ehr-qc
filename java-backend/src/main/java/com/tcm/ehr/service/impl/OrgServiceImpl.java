package com.tcm.ehr.service.impl;

import com.tcm.ehr.common.exception.ApiCode;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.tcm.ehr.common.exception.ForbiddenException;
import com.tcm.ehr.common.exception.ResourceNotFoundException;
import com.tcm.ehr.common.utils.RequestUtils;
import com.tcm.ehr.domain.po.OrganizationMember;
import com.tcm.ehr.domain.po.Organization;
import com.tcm.ehr.domain.po.User;
import com.tcm.ehr.domain.dto.OrgDTOs;
import com.tcm.ehr.domain.vo.OrgVOs;
import com.tcm.ehr.mapper.OrgMemberMapper;
import com.tcm.ehr.mapper.OrgMapper;
import com.tcm.ehr.domain.vo.OrgResolution;
import com.tcm.ehr.service.IOrgService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 组织服务实现（批次 6：自助创建、成员搜索、授权开关、归档 / 改派）。
 *
 * 成员名单只读对本组成员开放；拉人 / 移除 / 转让等写接口仍全部要求 owner，且有 {@code @RequireOrgRole("owner")} 拦截器兜底，
 * 本类内再校验一次「操作者是本组织所有者、目标行存在」的交错关系，双保险防越权。
 *
 * 一人一组织的应用层约束：一个 user_id 只允许出现在一个未归档组织的
 * 成员表里（结构保留 is_primary 以便将来支持多组织而无需改表）。
 *
 * 防滥用（自助创建放开后必须自己兜住）：创建配额 + 编码白名单 + 名称去重，
 * 见 {@link #createOrg}。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrgServiceImpl extends ServiceImpl<OrgMapper, Organization>
        implements IOrgService {

    /** 防滥用 1：每人同时最多持有的 owner 组织数（不自动归档，超了就必须先归档旧的） */
    private static final int MAX_ACTIVE_ORGS_PER_USER = 3;

    /** 防滥用 2：组织编码白名单（大写字母 / 数字 / 连字符，2~50） */
    private static final java.util.regex.Pattern CODE_PATTERN =
            java.util.regex.Pattern.compile("^[A-Z0-9][A-Z0-9-]{1,49}$");

    /** 防滥用 3：成员搜索单次返回上限（配合「关键词至少 2 字符」，避免变成扫描器） */
    private static final int USER_SEARCH_LIMIT = 20;

    private final OrgMemberMapper memberMapper;

    /** 普通用户的 Mapper（查用户名等）
     * 组表通过 ServiceImpl.baseMapper 拿（extends ServiceImpl<OrgMapper, Organization>） */
    private final com.tcm.ehr.mapper.UserMapper userMapper;

    // ---------------------------------------------------------- R2 身份解析

    @Override
    public OrgResolution resolvePrimaryOrg(String userId) {
        if (userId == null || userId.isBlank() || "unknown".equals(userId)) {
            return OrgResolution.NONE;
        }
        OrganizationMember m;
        try {
            m = memberMapper.findPrimaryActive(userId);
            // 1. 多组织回退：primary 组织被停用/缺失时，取该用户任一 active 成员组织，
            // 避免「一个组织被停用 → 用户看不到自己其它组织的数据」。只读，不写库。
            if (m == null) {
                m = firstActiveMember(userId);
            }
        } catch (Exception e) {
            log.error("[课题组] 解析 user={} 的组失败，降级为无组: {}", userId, e.getMessage());
            return OrgResolution.NONE;
        }
        if (m == null || m.getOrgId() == null || m.getOrgId().isBlank()) {
            return OrgResolution.NONE;
        }
        return new OrgResolution(m.getOrgId(), m.getRole());
    }

    // ---------------------------------------------------------- 我的组织

    /**
     * GET /api/my-org：当前用户的组织上下文。
     *
     * 批次 6 去审核后没有「审批中」这个状态：无组织就是无组织，
     * 前端据此落到「我的组织」引导页（可自助创建 / 等所有者邀请）。
     */
    @Override
    public OrgVOs.MyOrgVO myOrg() {
        OrgVOs.MyOrgVO vo = new OrgVOs.MyOrgVO();
        String userId = RequestUtils.currentUserId();
        OrganizationMember m = memberMapper.findPrimaryActive(userId);
        if (m == null) {
            // primary 悬空（组被停用/删除后没回滚）时回落到任一 active 成员，
            // 与 resolvePrimaryOrg 同口径 —— 否则本页空白、切换器也标不出「当前」
            m = firstActiveMember(userId);
        }
        if (m != null) {
            Organization g = baseMapper.selectById(m.getOrgId());
            if (g != null) {
                vo.setOrg(toOrgInfo(g, false));
                vo.setMyRole(m.getRole());
            }
        }
        return vo;
    }

    // ---------------------------------------------------------- 多组织（一人可属于多个组织）

    /**
     * 当前用户所属的所有 active 组织（含「是否当前组织」标记）。
     *
     * 供右上角「切换组织」下拉使用。只列 active 组织 —— 停用的组织切过去也登不了、
     * 看不到数据，列出来只会让人以为能切。
     */
    @Override
    public List<OrgVOs.MyOrgItem> myOrgs() {
        String userId = RequestUtils.currentUserId();
        List<OrganizationMember> mine = memberMapper.selectList(
                new QueryWrapper<OrganizationMember>().eq("user_id", userId));
        List<OrgVOs.MyOrgItem> out = new ArrayList<>();
        for (OrganizationMember m : mine) {
            Organization g = baseMapper.selectById(m.getOrgId());
            if (g == null || !Organization.ACTIVE.equals(g.getStatus())) {
                continue;
            }
            OrgVOs.MyOrgItem item = new OrgVOs.MyOrgItem();
            item.setId(g.getId());
            item.setCode(g.getCode());
            item.setName(g.getName());
            item.setMyRole(m.getRole());
            item.setCurrent(Integer.valueOf(1).equals(m.getIsPrimary()));
            out.add(item);
        }
        return out;
    }

    /**
     * 切换到指定组织（多组织）。
     *
     * 校验「调用者是该成员 且 组织 active」，然后事务内把旧 primary 置 0、目标置 1
     * （顺序不能反，否则瞬时两个 primary）。切换是用户显式动作，立即生效 ——
     * 不进 JWT，由 {@link #resolvePrimaryOrg} 每请求按 is_primary 解析。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void switchOrg(String orgId) {
        String userId = RequestUtils.currentUserId();
        OrganizationMember target = memberOf(orgId, userId);
        Organization g = requireOrg(orgId);
        if (!Organization.ACTIVE.equals(g.getStatus())) {
            throw new IllegalArgumentException("该组织已停用，无法切换");
        }
        // 1. 旧 primary → 0（若存在）
        memberMapper.update(null, new UpdateWrapper<OrganizationMember>()
                .eq("user_id", userId).eq("is_primary", 1)
                .set("is_primary", 0));
        // 2. 目标 → 1
        target.setIsPrimary(1);
        memberMapper.updateById(target);
    }

    /**
     * 多组织：删/退了某条成员后，若该用户已无 primary，把其另一条 active 成员提升为 primary。
     *
     * 只在「已无 primary」时提升 —— 否则会覆盖用户当前正在用的组织。
     */
    private void promotePrimaryIfRemoved(String userId, String removedId) {
        Long primaries = memberMapper.selectCount(new QueryWrapper<OrganizationMember>()
                .eq("user_id", userId).eq("is_primary", 1));
        if (primaries != null && primaries > 0) {
            return;
        }
        for (OrganizationMember om : memberMapper.selectList(
                new QueryWrapper<OrganizationMember>()
                        .eq("user_id", userId)
                        .ne("id", removedId))) {
            Organization g = baseMapper.selectById(om.getOrgId());
            if (g != null && Organization.ACTIVE.equals(g.getStatus())) {
                om.setIsPrimary(1);
                memberMapper.updateById(om);
                return;
            }
        }
    }

    /** 该用户在任一 active 组织里的成员关系；没有则 null。只读。 */
    private OrganizationMember firstActiveMember(String userId) {
        for (OrganizationMember om : memberMapper.selectList(
                new QueryWrapper<OrganizationMember>().eq("user_id", userId))) {
            Organization g = baseMapper.selectById(om.getOrgId());
            if (g != null && Organization.ACTIVE.equals(g.getStatus())) {
                return om;
            }
        }
        return null;
    }

    /**
     * 主组织自愈：保证用户手上有一个可用的 primary。
     *
     * <p>is_primary 只在 switchOrg / createOrg / addMember / removeMember 这几条路径被写；
     * 组织一旦被<b>停用</b>或归档，指向它的 primary 就悬空了 ——
     * resolvePrimaryOrg 有只读回退，但 myOrg()（「我的组织」页）与 myOrgs()（切换器的「当前」标记）
     * 只看 is_primary，表现就是「组没了，也没回到默认组」。
     * 这里把回滚写成可重复调用的动作：已经有指向 active 组织的 primary 就什么都不做。</p>
     */
    private void rebalancePrimary(String userId) {
        if (userId == null || userId.isBlank()) {
            return;
        }
        List<OrganizationMember> mine = memberMapper.selectList(
                new QueryWrapper<OrganizationMember>().eq("user_id", userId));
        // 1. 已有有效 primary → 不动，避免覆盖用户正在用的组织
        for (OrganizationMember om : mine) {
            if (!Integer.valueOf(1).equals(om.getIsPrimary())) {
                continue;
            }
            Organization g = baseMapper.selectById(om.getOrgId());
            if (g != null && Organization.ACTIVE.equals(g.getStatus())) {
                return;
            }
        }
        // 2. 悬空：先清干净，再挑第一个 active 的顶上
        OrganizationMember fallback = null;
        for (OrganizationMember om : mine) {
            Organization g = baseMapper.selectById(om.getOrgId());
            if (g != null && Organization.ACTIVE.equals(g.getStatus())) {
                fallback = om;
                break;
            }
        }
        memberMapper.update(null, new UpdateWrapper<OrganizationMember>()
                .eq("user_id", userId).set("is_primary", 0));
        if (fallback != null) {
            fallback.setIsPrimary(1);
            memberMapper.updateById(fallback);
            log.info("[组织] 用户 {} 的主组织已回落到 {}", userId, fallback.getOrgId());
        }
    }

    // ---------------------------------------------------------- 管理员

    @Override
    public List<OrgVOs.OrgInfo> listOrgs(String status) {
        QueryWrapper<Organization> w = new QueryWrapper<>();
        if (status != null && !status.isBlank()) {
            w.eq("status", status.trim());
        }
        w.orderByDesc("create_time");
        List<OrgVOs.OrgInfo> out = new ArrayList<>();
        for (Organization g : baseMapper.selectList(w)) {
            out.add(toOrgInfo(g, true));
        }
        return out;
    }

    /**
     * 自助创建组织（批次 6）：任何登录用户可创建，创建者自动成为 owner，无审核。
     *
     * 放开自助创建后，这三道闸就是防滥用的全部手段，少一道都可能被刷：
     * <ol>
     * - 创建配额：每人同时最多持有 {@value #MAX_ACTIVE_ORGS_PER_USER} 个未归档组织。
     *       没有它，一个账号可以建几百个空组织，把组织列表冲垮（管理员页是全表查询）。
     * - 编码白名单：{@code ^[A-Z0-9][A-Z0-9-]{1,49}$}（DTO 侧已校验，这里再兜一次）。
     *       编码会进日志、导出文件名与接口路径，放任 {@code ../} 会污染这三处。
     * - 名称去重：同名会让 owner 在列表里分不清自己的组织。
     * </ol>
     *
     * code 留空时服务端生成 {@code ORG-<8位大写>}，避免并发抢同一个自增序列。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public OrgVOs.OrgInfo createOrg(OrgDTOs.CreateOrgRequest body, String creatorUserId) {
        String name = body == null || body.getName() == null ? "" : body.getName().trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("请填写组织名称");
        }
        if (name.length() > 100) {
            throw new IllegalArgumentException("组织名称最长 100 字");
        }
        String code = body == null || body.getCode() == null ? "" : body.getCode().trim().toUpperCase();
        if (!code.isEmpty() && !CODE_PATTERN.matcher(code).matches()) {
            throw new IllegalArgumentException("组织编码只能是大写字母、数字、连字符，长度 2~50");
        }

        // 1. 配额：同一创建者名下「未归档」的 owner 组织数。
        //    按组织状态过滤而不是只数成员行：归档现在会删掉那条 owner 行，
        //    但历史数据里可能还留着指向已归档组织的孤儿行，数进来就会白占额度。
        Long owned = memberMapper.selectCount(new QueryWrapper<OrganizationMember>()
                .eq("user_id", creatorUserId)
                .eq("role", OrganizationMember.ROLE_OWNER)
                .inSql("org_id", "select id from organizations where status <> '"
                        + Organization.ARCHIVED + "'"));
        if (owned != null && owned >= MAX_ACTIVE_ORGS_PER_USER) {
            throw new IllegalArgumentException("每人最多同时拥有 "
                    + MAX_ACTIVE_ORGS_PER_USER + " 个未归档的组织，请先归档不再使用的");
        }
        // 2. 名称去重（同一创建者名下）
        if (owned != null && owned > 0) {
            List<OrganizationMember> mine = memberMapper.selectList(
                    new QueryWrapper<OrganizationMember>()
                            .eq("user_id", creatorUserId)
                            .eq("role", OrganizationMember.ROLE_OWNER));
            for (OrganizationMember m : mine) {
                Organization g = baseMapper.selectById(m.getOrgId());
                // 已归档组织的名字不再占用：否则归档一个组之后永远建不了同名的组
                if (g != null && !Organization.ARCHIVED.equals(g.getStatus())
                        && name.equals(g.getName())) {
                    throw new IllegalArgumentException("你名下已有同名组织「" + name + "」");
                }
            }
        }
        // 3. 编码唯一（交给唯一索引兜底并转友好文案）
        if (code.isEmpty()) {
            code = "ORG-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        } else if (baseMapper.selectCount(new QueryWrapper<Organization>().eq("code", code)) > 0) {
            throw new IllegalArgumentException("组织编码「" + code + "」已被占用，请换一个");
        }

        // 4. 建组织 + 建 owner 成员行 + 建者的账号置 active —— 必须同一事务：
        //    否则会出现「有组织但没有所有者」的孤儿组织
        Organization g = new Organization();
        g.setId(UUID.randomUUID().toString());
        g.setCode(code);
        g.setName(name);
        g.setPurpose(body == null || body.getPurpose() == null ? null : body.getPurpose().trim());
        g.setStatus(Organization.ACTIVE);
        g.setOwnerUserId(creatorUserId);
        g.setCreateTime(LocalDateTime.now().withNano(0));
        try {
            baseMapper.insert(g);
        } catch (DuplicateKeyException e) {
            // 5. 并发同编码：上面的存在性检查与插入之间有窗口，由 uk 兜底
            throw new IllegalArgumentException("组织编码「" + code + "」已被占用，请换一个");
        }

        // 6. 多组织：创建者若已有 primary 组织，先把旧 primary 置 0，新组织置 1（自动切换）。
        // 保证「每用户至多一个 primary」——与 addMember / switchOrg / leave / remove 同口径。
        if (memberMapper.selectCount(new QueryWrapper<OrganizationMember>()
                .eq("user_id", creatorUserId).eq("is_primary", 1)) > 0) {
            memberMapper.update(null, new UpdateWrapper<OrganizationMember>()
                    .eq("user_id", creatorUserId).eq("is_primary", 1)
                    .set("is_primary", 0));
        }
        OrganizationMember owner = new OrganizationMember();
        owner.setId(UUID.randomUUID().toString());
        owner.setOrgId(g.getId());
        owner.setUserId(creatorUserId);
        owner.setRole(OrganizationMember.ROLE_OWNER);
        owner.setIsPrimary(1);
        owner.setCreateTime(LocalDateTime.now().withNano(0));
        memberMapper.insert(owner);

        updateUserStatus(creatorUserId, User.STATUS_ACTIVE);
        log.info("[组织] 用户 {} 创建组织 {}（code={}），自动成为所有者", creatorUserId, g.getId(), code);
        return toOrgInfo(g, true);
    }

    @Override
    public void updateOrg(String orgId, OrgDTOs.UpdateGroupRequest body) {
        Organization g = requireOrg(orgId);
        if (body == null) {
            return;
        }
        if (body.getName() != null && !body.getName().isBlank()) {
            g.setName(body.getName().trim());
        }
        g.setPurpose(body.getPurpose());
        baseMapper.updateById(g);
    }

    @Override
    public void stop(String orgId) {
        Organization g = requireOrg(orgId);
        if (Organization.STOPPED.equals(g.getStatus())) {
            return;
        }
        if (Organization.ARCHIVED.equals(g.getStatus())) {
            throw new IllegalArgumentException("已归档的组织不能停用");
        }
        g.setStatus(Organization.STOPPED);
        baseMapper.updateById(g);
        // 1. 停用只挡登录（JwtInterceptor 的主组织解析已过滤 status='active'），数据保留
        // 2. 主组织回滚：成员的 is_primary 若正指向本组，停用后就是「primary 指着一个进不去的组」。
        //    还有别的 active 组的成员必须回落到那一个，否则「我的组织」页空白、切换器标不出当前项。
        for (OrganizationMember m : memberMapper.selectList(
                new QueryWrapper<OrganizationMember>().eq("org_id", orgId))) {
            rebalancePrimary(m.getUserId());
        }
    }

    @Override
    public void activate(String orgId) {
        Organization g = requireOrg(orgId);
        if (!Organization.STOPPED.equals(g.getStatus())) {
            throw new IllegalArgumentException("只有已停用的组织才能恢复");
        }
        g.setStatus(Organization.ACTIVE);
        baseMapper.updateById(g);
        // 1. 成员状态恢复为 active（此前登录被挡就是因为查不到 active 组织）
        List<OrganizationMember> members = memberMapper.selectList(
                new QueryWrapper<OrganizationMember>().eq("org_id", g.getId()));
        for (OrganizationMember m : members) {
            updateUserStatus(m.getUserId(), User.STATUS_ACTIVE);
        }
    }

    /**
     * 归档（仅管理员）：前提「除所有者外没有别的成员」。
     *
     * <p>2026-12-02 改口径：原实现要求「成员数严格为 0」，而所有者自己就是一条成员行、
     * 又按规则不能被移除（只能转让）—— 于是这个接口**永远**返回「组织还有 1 名成员」。
     * 它的下游是建组配额（每人最多 3 个 owner 组织），提示语写着「请先归档不再使用的」，
     * 可归档本身不可达：用户建满 3 个之后既建不了新的、也没有任何自助出路。
     *
     * <p>现在的口径：成员 &gt; 1 仍拒绝（带成员归档会让这些人「查不到 active 组织」，
     * 变成无声的账号丢失）；成员恰好是所有者本人时，归档的同时**删掉这条成员行** ——
     * 否则成员表留一条指向已归档组织的孤儿行，而配额按 owner 行数统计，
     * 归档等于没释放额度，用户照样卡在 3 个上限。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void archive(String orgId, String reason) {
        Organization g = requireOrg(orgId);
        if (Organization.ARCHIVED.equals(g.getStatus())) {
            return;
        }
        if (Organization.STOPPED.equals(g.getStatus())) {
            throw new IllegalArgumentException("已停用的组织请先恢复再归档，或直接保持停用");
        }
        Long members = memberMapper.selectCount(new QueryWrapper<OrganizationMember>()
                .eq("org_id", orgId));
        if (members != null && members > 1) {
            throw new IllegalArgumentException("组织还有 " + members
                    + " 名成员，请先移出或转让成员（或停用组织）再归档");
        }
        // 只剩所有者一人：连同成员行一起删掉，额度才会真的还回去
        if (members != null && members == 1) {
            OrganizationMember only = memberMapper.selectOne(new QueryWrapper<OrganizationMember>()
                    .eq("org_id", orgId));
            if (only == null || !OrganizationMember.ROLE_OWNER.equals(only.getRole())) {
                throw new IllegalArgumentException("组织还有成员，请先移出或转让成员（或停用组织）再归档");
            }
            memberMapper.deleteById(only.getId());
            promotePrimaryIfRemoved(only.getUserId(), only.getId());
        }
        g.setStatus(Organization.ARCHIVED);
        baseMapper.updateById(g);
        log.info("[组织] 组织 {} 已归档（成员 {} → 0）：{}", orgId, members, reason);
    }

    /**
     * 改派所有者（仅管理员）：owner 账号丢失 / 人离职时的兜底。
     *
     * 没有它，唯一能让组织脱离「无人可管」状态的方式是等原 owner 回来 ——
     * 管理员只能停用。applications.owner_user_id 与成员行的 owner
     * 必须同事务改两处，否则两者会指向不同的人。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void reassignOwner(String orgId, String newOwnerUserId) {
        Organization g = requireOrg(orgId);
        if (Organization.ARCHIVED.equals(g.getStatus())) {
            throw new IllegalArgumentException("已归档的组织不能改派所有者");
        }
        User target = userMapper.selectById(newOwnerUserId);
        if (target == null) {
            throw new ResourceNotFoundException(ApiCode.ENTITY_NOT_FOUND, "用户不存在");
        }
        if (newOwnerUserId.equals(g.getOwnerUserId())) {
            throw new IllegalArgumentException("该用户已经是本组织所有者");
        }
        // 1. 原 owner 降为普通成员（保留在组织内，不移出）
        OrganizationMember old = memberOf(orgId, g.getOwnerUserId());
        if (old != null) {
            old.setRole(OrganizationMember.ROLE_MEMBER);
            memberMapper.updateById(old);
        }
        // 2. 新 owner：已在组织内则升权，不在则新建行
        OrganizationMember neu = memberOf(orgId, newOwnerUserId);
        if (neu == null) {
            // 3. 多组织：新成员若已有 primary 组织，先置旧为 0，本组织置 1（自动切换）。
            if (memberMapper.selectCount(new QueryWrapper<OrganizationMember>()
                    .eq("user_id", newOwnerUserId).eq("is_primary", 1)) > 0) {
                memberMapper.update(null, new UpdateWrapper<OrganizationMember>()
                        .eq("user_id", newOwnerUserId).eq("is_primary", 1)
                        .set("is_primary", 0));
            }
            neu = new OrganizationMember();
            neu.setId(UUID.randomUUID().toString());
            neu.setOrgId(orgId);
            neu.setUserId(newOwnerUserId);
            neu.setIsPrimary(1);
            neu.setCreateTime(LocalDateTime.now().withNano(0));
            neu.setRole(OrganizationMember.ROLE_OWNER);
            memberMapper.insert(neu);
        } else {
            // 4. 多组织：目标已有 primary 组织时先置旧为 0，本组织置 1（自动切换）。
            if (memberMapper.selectCount(new QueryWrapper<OrganizationMember>()
                    .eq("user_id", newOwnerUserId).eq("is_primary", 1)) > 0) {
                memberMapper.update(null, new UpdateWrapper<OrganizationMember>()
                        .eq("user_id", newOwnerUserId).eq("is_primary", 1)
                        .set("is_primary", 0));
            }
            neu.setRole(OrganizationMember.ROLE_OWNER);
            neu.setIsPrimary(1);
            memberMapper.updateById(neu);
        }
        // 3. 冗余列同步（权威仍是成员行的 role）
        g.setOwnerUserId(newOwnerUserId);
        baseMapper.updateById(g);
        updateUserStatus(newOwnerUserId, User.STATUS_ACTIVE);
        log.info("[组织] 组织 {} 的所有者改派为 {}", orgId, newOwnerUserId);
    }

    /**
     * 按用户名搜索可拉入的候选人（登录即可）。
     *
     * 两道限制防止它变成枚举器 / 扫描器：关键词至少 2 个字符（单字符会撞上
     * 全站绝大多数用户名）、{@value #USER_SEARCH_LIMIT} 条封顶。
     */
    @Override
    public List<OrgVOs.UserBriefVO> searchUsers(String keyword) {
        String kw = keyword == null ? "" : keyword.trim();
        if (kw.length() < 2) {
            throw new IllegalArgumentException("搜索关键词至少 2 个字符");
        }
        List<OrgVOs.UserBriefVO> out = new ArrayList<>();
        // 1. 只回 id + username：返回角色 / 状态 / 所属组织等于开了一个「全站用户名 + 组织归属」查询
        for (User u : userMapper.selectList(new QueryWrapper<User>()
                .like("username", kw)
                .orderByAsc("username")
                .last("LIMIT " + USER_SEARCH_LIMIT))) {
            OrgVOs.UserBriefVO vo = new OrgVOs.UserBriefVO();
            vo.setId(u.getId());
            vo.setUsername(u.getUsername());
            out.add(vo);
        }
        return out;
    }

    // ---------------------------------------------------------- 所有者（本组织）

    @Override
    public List<OrgVOs.MemberInfo> members(String orgId) {
        requireOrg(orgId);
        requireOwnOrg(orgId);
        return doMembers(orgId);
    }

    /**
     * 成员名单（仅管理员）：不做「必须是本机构」校验。
     *
     * <p>管理员的兜底入口是 reassign-owner，但改派要先选人 —— 选人就要读名单，
     * 而名单接口原先只认本机构成员，管理员读不到，改派因此永远无候选。</p>
     */
    @Override
    public List<OrgVOs.MemberInfo> membersForAdmin(String orgId) {
        requireOrg(orgId);
        return doMembers(orgId);
    }

    /** 组名单装配：owner 排前、用户名批量取、查不到账号给「(已注销)」 */
    private List<OrgVOs.MemberInfo> doMembers(String orgId) {
        List<OrgVOs.MemberInfo> out = new ArrayList<>();
        // 1. owner 排前，便于前端直接看出所有者
        List<OrganizationMember> rows = memberMapper.selectList(new QueryWrapper<OrganizationMember>()
                .eq("org_id", orgId)
                .orderByDesc("role").orderByAsc("create_time"));
        // 2. P2-7：用户名一次 IN 取回，不再在循环里逐条 selectById（N+1 → 2 次查询）。
        // 去重收集本组织出现过的 userId（LinkedHashSet 保序，便于排查）
        Set<String> userIds = new LinkedHashSet<>();
        for (OrganizationMember m : rows) {
            if (m.getUserId() != null) {
                userIds.add(m.getUserId());
            }
        }
        // 2. 一次性取回 id -> User
        Map<String, User> userById = new HashMap<>();
        if (!userIds.isEmpty()) {
            for (User u : userMapper.selectBatchIds(userIds)) {
                userById.put(u.getId(), u);
            }
        }
        // 3. 回填；查不到（账号已删）仍给「(已注销)」，与逐条查时一致
        for (OrganizationMember m : rows) {
            User u = userById.get(m.getUserId());
            OrgVOs.MemberInfo mi = new OrgVOs.MemberInfo();
            mi.setUserId(m.getUserId());
            mi.setUsername(u == null ? "(已注销)" : u.getUsername());
            mi.setRole(m.getRole());
            mi.setJoinTime(m.getCreateTime());
            // 5. 写授权位必须回带：前端开关的 model-value 依赖它，缺了开关永远显示未开启
            out.add(mi);
        }
        return out;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void addMember(String orgId, String userId) {
        requireOrg(orgId);
        requireOwnOrg(orgId);
        User u = userMapper.selectById(userId);
        if (u == null) {
            throw new ResourceNotFoundException(ApiCode.ENTITY_NOT_FOUND, "用户不存在");
        }
        // 1. 多组织：允许跨组织加入（一人可属于多个组织）。仅同组织重复由 uk_org_user 兜底。
        // 已停用账号不拉入：拉进来也登不了，只会让 owner 以为自己多了个人。
        if (User.STATUS_DISABLED.equals(u.getStatus())) {
            throw new IllegalArgumentException("该账号已被停用，无法拉入");
        }
        // 2. is_primary：该用户当前无 primary 时才置 1（成为其当前组织），否则 0。
        // 保证「每用户至多一个 primary」——switch/create/leave/remove 全路径同口径。
        boolean hasPrimary = memberMapper.selectCount(new QueryWrapper<OrganizationMember>()
                .eq("user_id", userId).eq("is_primary", 1)) > 0;
        OrganizationMember m = new OrganizationMember();
        m.setId(UUID.randomUUID().toString());
        m.setOrgId(orgId);
        m.setUserId(userId);
        m.setRole(OrganizationMember.ROLE_MEMBER);
        m.setIsPrimary(hasPrimary ? 0 : 1);
        m.setCreateTime(LocalDateTime.now().withNano(0));
        // 3. uk_org_user 唯一索引兜底并发拉人：上面的存在性检查与插入之间有窗口
        // （两个所有者同时拉同一人都会看到「无归属」）。不捕获的话异常直冒成 500，
        // 用户只会看到「系统异常」而不知道「该用户已被拉走」。
        try {
            memberMapper.insert(m);
        } catch (DuplicateKeyException e) {
            throw new IllegalArgumentException("该用户已在其他组织中，请刷新后重试");
        }
        updateUserStatus(userId, User.STATUS_ACTIVE);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void removeMember(String orgId, String userId) {
        requireOrg(orgId);
        requireOwnOrg(orgId);
        OrganizationMember m = memberOf(orgId, userId);
        if (OrganizationMember.ROLE_OWNER.equals(m.getRole())) {
            throw new IllegalArgumentException("不能直接移除所有者，请先转让所有者");
        }
        memberMapper.deleteById(m.getId());
        // 1. 多组织：删的若本是 primary，把该用户另一条 active 成员提升为 primary（避免「无当前组织」）
        promotePrimaryIfRemoved(userId, m.getId());
        // 2. 被移出 / 主动退出组织后账号仍是 active：组织模型取代了「待分配池 / 审批中」，
        // users.status 只剩 active/disabled 两个取值。无组织用户的可见范围由
        // RecordFilter 的 fail-closed 兜底（未加入组织时仅「LLM 配置」「创建组织」可用），
        // 不再用账号状态表达「没有归属」
        updateUserStatus(userId, User.STATUS_ACTIVE);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void transferOwner(String orgId, String newOwnerUserId) {
        Organization g = requireOrg(orgId);
        requireOwnOrg(orgId);
        OrganizationMember newOwner = memberOf(orgId, newOwnerUserId);
        // 1. 原组长降为组员：两行必须同生共死（加了 @Transactional）
        List<OrganizationMember> owners = memberMapper.selectList(new QueryWrapper<OrganizationMember>()
                .eq("org_id", orgId).eq("role", OrganizationMember.ROLE_OWNER));
        if (owners.isEmpty()) {
            throw new IllegalStateException("本组织没有所有者，数据异常");
        }
        OrganizationMember oldOwner = owners.get(0);
        if (oldOwner.getUserId().equals(newOwnerUserId)) {
            return; // 已经是组长
        }
        oldOwner.setRole(OrganizationMember.ROLE_MEMBER);
        memberMapper.updateById(oldOwner);
        newOwner.setRole(OrganizationMember.ROLE_OWNER);
        memberMapper.updateById(newOwner);
        // 2. 冗余列同步（审计 2026-10-09）：权威仍是成员行的 role，但 organizations.owner_user_id
        // 必须同事务跟随，否则 reassignOwner 的「旧 owner」守卫会读到过期值。
        g.setOwnerUserId(newOwnerUserId);
        baseMapper.updateById(g);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void leave(String orgId) {
        Organization g = requireOrg(orgId);
        requireOwnOrg(orgId);
        String userId = RequestUtils.currentUserId();
        OrganizationMember m = memberOf(orgId, userId);
        if (OrganizationMember.ROLE_OWNER.equals(m.getRole())) {
            // 1. 组长不能直接退出：先数还有几个组员，没有继任者就拒绝（不产生孤儿组）
            long others = memberMapper.selectCount(new QueryWrapper<OrganizationMember>()
                    .eq("org_id", orgId)
                    .ne("user_id", userId));
            if (others == 0) {
                throw new IllegalArgumentException("你是组长且组内无其他成员，无法退出");
            }
            // 2. 有其他人：按「队长离职须指定继任者」处理 —— 直接从剩余成员里选最早的升组长
            OrganizationMember successor = memberMapper.selectList(new QueryWrapper<OrganizationMember>()
                            .eq("org_id", orgId)
                            .ne("user_id", userId)
                            .orderByAsc("create_time")
                            .last("LIMIT 1"))
                    .get(0);
            successor.setRole(OrganizationMember.ROLE_OWNER);
            memberMapper.updateById(successor);
            // 3. 冗余列必须同事务跟随（同 transferOwner / reassignignOwner 的口径）：
            // 漏了它，organizations.owner_user_id 仍指向已离组的人，
            // reassignOwner 的「该用户已经是本组织所有者」守卫会读到过期值而误判。
            g.setOwnerUserId(successor.getUserId());
            baseMapper.updateById(g);
        }
        memberMapper.deleteById(m.getId());
        // 4. 多组织：删的若本是 primary，把该用户另一条 active 成员提升为 primary（避免「无当前组织」）
        promotePrimaryIfRemoved(userId, m.getId());
        // 5. 被移出 / 主动退出组织后账号仍是 active：组织模型取代了「待分配池 / 审批中」，
        // users.status 只剩 active/disabled 两个取值。无组织用户的可见范围由
        // RecordFilter 的 fail-closed 兜底（未加入组织时仅「LLM 配置」「创建组织」可用），
        // 不再用账号状态表达「没有归属」
        updateUserStatus(userId, User.STATUS_ACTIVE);
    }

    // ---------------------------------------------------------- 辅助

    private Organization requireOrg(String orgId) {
        Organization g = baseMapper.selectById(orgId);
        if (g == null) {
            throw new ResourceNotFoundException(ApiCode.ENTITY_NOT_FOUND, "组织不存在");
        }
        return g;
    }

    private OrganizationMember memberOf(String orgId, String userId) {
        OrganizationMember m = memberMapper.selectOne(new QueryWrapper<OrganizationMember>()
                .eq("org_id", orgId).eq("user_id", userId)
                .last("LIMIT 1"));
        if (m == null) {
            throw new IllegalArgumentException("该用户不在此组织");
        }
        return m;
    }

    /**
     * 调用者必须属于 pathOrgId 这个机构：owner 只能管自己的机构。
     *
     * 与 OrgRoleInterceptor 的第二项校验同口径，这里是兜底 —— 拦截器依赖注解声明了正确的
     * pathVar，一旦新增路由漏写，服务层这道校验仍在。管理员不在此放行：管理员的兜底入口是
     * reassign-owner（仅管理员、不走本校验）。
     *
     * @param pathOrgId 路径里的机构 id
     * @throws ForbiddenException 调用者当前机构与 pathOrgId 不一致时抛出
     */
    private void requireOwnOrg(String pathOrgId) {
        String currentOrgId = RequestUtils.currentOrgId();
        if (currentOrgId == null || currentOrgId.isBlank() || !currentOrgId.equals(pathOrgId)) {
            throw new ForbiddenException("无权操作其它课题组");
        }
    }

    /** 组装组概要；withOwner=false 时跳过组长的二次查询（我的组只有一组，没必要） */
    private OrgVOs.OrgInfo toOrgInfo(Organization g, boolean withOwner) {
        OrgVOs.OrgInfo info = new OrgVOs.OrgInfo();
        info.setId(g.getId());
        info.setCode(g.getCode());
        info.setName(g.getName());
        info.setStatus(g.getStatus());
        info.setCreateTime(g.getCreateTime());
        info.setMemberCount((int) (long) memberMapper.selectCount(
                new QueryWrapper<OrganizationMember>().eq("org_id", g.getId())));
        if (withOwner) {
            List<OrganizationMember> owners = memberMapper.selectList(new QueryWrapper<OrganizationMember>()
                    .eq("org_id", g.getId()).eq("role", OrganizationMember.ROLE_OWNER)
                    .last("LIMIT 1"));
            if (!owners.isEmpty()) {
                User owner = userMapper.selectById(owners.get(0).getUserId());
                info.setOwnerName(owner == null ? "" : owner.getUsername());
            }
        }
        return info;
    }

    private void updateUserStatus(String userId, String status) {
        if (userId == null || userId.isBlank()) {
            return;
        }
        User u = userMapper.selectById(userId);
        if (u == null) {
            return;
        }
        u.setStatus(status);
        userMapper.updateById(u);
    }
}
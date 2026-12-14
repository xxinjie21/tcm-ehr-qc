package com.tcm.ehr.service.impl;

import com.tcm.ehr.common.auth.RequireOrgRole;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.tcm.ehr.common.api.BadCredentialsException;
import com.tcm.ehr.common.api.ForbiddenException;
import com.tcm.ehr.common.api.UnauthorizedException;
import com.tcm.ehr.common.auth.JwtUtil;
import com.tcm.ehr.common.infra.RedisKeys;
import com.tcm.ehr.common.infra.RedisLua;
import com.tcm.ehr.common.web.RequestUtils;
import com.tcm.ehr.domain.dto.OrgDTOs;
import com.tcm.ehr.domain.dto.RegisterDTO;
import com.tcm.ehr.domain.po.OrganizationMember;
import com.tcm.ehr.domain.po.Organization;
import com.tcm.ehr.domain.po.User;
import com.tcm.ehr.domain.vo.LoginVO;
import com.tcm.ehr.domain.vo.MenuNode;
import com.tcm.ehr.mapper.OrgMemberMapper;
import com.tcm.ehr.mapper.OrgMapper;
import com.tcm.ehr.mapper.UserMapper;
import com.tcm.ehr.domain.vo.OrgResolution;
import com.tcm.ehr.service.IAuthService;
        // 成员级授权位已移除
import com.tcm.ehr.service.IOrgService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.springframework.data.redis.core.StringRedisTemplate;

        /**
         * 登录 / 注册服务实现（阶段2：加入课题组维度）。
         *
         * 角色分两层，作用域不同，不塞进同一个枚举：
         * <pre>
         * users.role          {管理员, 用户}          ← 系统级
         * organization_members.role  {owner(组长), member(组员)} ← 组内级
         * </pre>
         * 混在一起就会出现「是某组组长」这种无法在 users 表上表达的状态。
         */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthServiceImpl extends ServiceImpl<UserMapper, User> implements IAuthService {

    private final JwtUtil jwtUtil;
    private final OrgMapper groupMapper;
    private final OrgMemberMapper groupMemberMapper;
    private final IOrgService orgService;
    // （权限判定直接走 RequestUtils.isAdmin/isOrgOwner）
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();
    private final StringRedisTemplate redis;

    /** 登录失败计数的 Redis key 前缀 */
    private static final String LOGIN_FAIL_KEY = RedisKeys.PREFIX + "auth:fail:";

    /** 锁定 TTL 的随机抖动幅度（分钟）：避免一批账号的计数在同一秒集中过期 */
    private static final int LOCK_TTL_JITTER_MINUTES = 3;

    /** 连续失败达到该次数即锁定 */
    @Value("${auth.login-max-fail:5}")
    private int loginMaxFail;

    /** 锁定时长（分钟） */
    @Value("${auth.login-lock-minutes:15}")
    private int loginLockMinutes;

    /** 菜单树。 */
    private static List<MenuNode> menus(boolean withDictImport, String... titles) {
        List<MenuNode> out = new ArrayList<>();
        for (String t : titles) {
            if (DICT_TITLE.equals(t) && withDictImport) {
                // 1. 「术语批量导入」所有身份可见：默认去向是个人本地词典（不写后端），
                // 管理员在同一页另有「直接生效」选项。故不是管理员专属入口。
                out.add(new MenuNode(DICT_TITLE, "/dictionary",
                        List.of(new MenuNode(DICT_IMPORT_TITLE, "/dictionary/import"))));
            } else {
                out.add(new MenuNode(t, pathOf(t)));
            }
        }
        return out;
    }

    private static final String DICT_TITLE = "术语词典";
    private static final String DICT_IMPORT_TITLE = "术语批量导入";

    /** 菜单标题 → 前端路由路径；与 router/index.js 的 meta.title 一一对应 */
    private static String pathOf(String title) {
        return switch (title) {
            case "首页看板" -> "/dashboard";
            case "病历数据" -> "/records";
            case "结构化解析" -> "/nlp-extract";
            case "质控校验" -> "/qc-check";
            case "人工复核" -> "/review";
            case "清洗与导出" -> "/governance";
            case "日志审计" -> "/audit-log";
            case "组织管理" -> "/orgs";
            case "我的组织" -> "/my-org";
            default -> "/dashboard";
        };
    }

    /** 管理员菜单（含「术语词典」及其子项「术语批量导入」）。 */
    private static final List<MenuNode> ADMIN_MENUS = menus(true,
            "首页看板", "病历数据", "结构化解析", "质控校验", "人工复核",
            "清洗与导出", DICT_TITLE, "日志审计", "组织管理");

    /**
     * 所有者菜单：本组数据 + 本组成员管理 + 共用只读（术语词典/日志审计）。
     *
     * 术语词典的读取与日志审计均为「登录即可」（后者按组织三档可见，见 §七 L7），
     * 故所有者/成员也能用；「术语批量导入」子项同样给到 —— 默认导入本机个人词典，
     * 不写小组基线，成员要推广再到「我的词典」提交提案，不绕过审核。
     */
    private static final List<MenuNode> OWNER_MENUS = menus(true,
            "首页看板", "病历数据", "结构化解析", "质控校验", "人工复核",
            "清洗与导出", DICT_TITLE, "日志审计", "我的组织");

    /**
     * 成员菜单：本组数据 + 共用只读（术语词典/日志审计）+ 「我的组织」。
     *
     * 「我的组织」对所有有组用户开放：该页对成员是只读的（看组织信息 / 成员名录，
     * 管理动作按 {@code myRole=owner} 才显示），后端的成员管理接口仍由
     * {@code @RequireOrgRole("owner")} 把关 —— 菜单入口不再等同写权限。
     */
    private static final List<MenuNode> MEMBER_MENUS = menus(true,
            "首页看板", "病历数据", "结构化解析", "质控校验", "人工复核",
            "清洗与导出", DICT_TITLE, "日志审计", "我的组织");

    /**
     * 待分配池 / 审批中的菜单：空列表。
     *
     * 空菜单不是「没做完」，是刻意的：让前端落到引导页，说明「在等组长接收」或
     * 「申请已提交」，而不是给一个点进去全是空态的侧栏。
     */
    private static final List<MenuNode> PENDING_MENUS = List.of();

    @Override
    // rollbackFor 必写：本方法连写 users + organizations + organization_members 三张表，
    // 默认只回滚 RuntimeException，任何受检异常都会留下「用户已建、组织没建」的半成品。
    // 约定与 RecordServiceImpl / ReviewServiceImpl / QcServiceImpl.processOne 一致。
    /** 注册：重名校验 → 建账号（BCrypt）→ 可选同时建组织。 */
    @Transactional(rollbackFor = Exception.class)
    public boolean register(String username, String password, RegisterDTO.CreateGroup createGroup) {
        // 1. 用户名重复直接拒绝
        if (baseMapper.findByUsername(username) != null) {
            throw new IllegalArgumentException("用户名已存在");
        }
        // 2. 组装用户：密码 BCrypt 加密后写入数据库，不存明文；角色固定「用户」，不开放管理员注册
        User user = new User();
        user.setUsername(username);
        user.setPassword(passwordEncoder.encode(password));
        user.setRole(RequestUtils.ROLE_USER);
        // 3. 状态：注册即生效，账号一律 active。
        // 「有组织才能登录」的旧约定依赖 pending 中间态，现在组织可自助创建、
        // 无组织用户登录后落到「我的组织」引导页，所以不需要中间态。
        user.setStatus(User.STATUS_ACTIVE);
        // 4. 写入数据库（唯一索引后备并发注册竞态）
        try {
            baseMapper.insert(user);
        } catch (DuplicateKeyException e) {
            // 5. 并发注册竞态：两个请求同时通过上面的存在性检查，由 users.username 唯一索引后备
            throw new IllegalArgumentException("用户名已存在");
        }

        // 6. 勾了「同时创建组织」→ 直接建生效组织，创建者即所有者。
        // ⚠️ 刻意复用 orgService.createOrg 而不是在这里再写一遍：配额、编码白名单、
        // 名称去重这三道防滥用闸只有一份实现，写两份必然漂移。
        if (createGroup == null) {
            return false;
        }
        OrgDTOs.CreateOrgRequest req = new OrgDTOs.CreateOrgRequest();
        req.setName(createGroup.getName());
        req.setCode(createGroup.getCode());
        req.setPurpose(createGroup.getPurpose());
        orgService.createOrg(req, user.getId());
        return true;
    }

    /** 登录：锁定判定 → 密码校验 → 状态校验 → 组织解析 → 签发令牌 → 下发菜单。 */
    @Override
    public LoginVO login(String username, String password) {
        // 1. 暴力破解锁定：达到阈值后直接拒，不去比对密码 —— 否则
        // 锁定只是「提示变了」，爆破请求照样打到 BCrypt 上（BCrypt 故意慢，
        // 这正是爆破的瓶颈，挡在这里才有意义）。
        int locked = lockRemainingSeconds(username);
        if (locked > 0) {
            throw new BadCredentialsException("登录失败次数过多，账号已锁定，请 " + (locked / 60) + " 分钟后重试");
        }
        // 2. 按用户名取用户
        User user = baseMapper.findByUsername(username);
        // 3. 不区分用户不存在与密码错误，避免泄露账号是否存在
        if (user == null || !passwordEncoder.matches(password, user.getPassword())) {
            recordLoginFailure(username);
            throw new BadCredentialsException("用户名或密码错误");
        }
        // 4. 登录成功：清零失败计数
        clearLoginFailure(username);
        // 5. 账号停用：直接拒登（401，与「密码错误」同类但语义不同：
        // 前端据此清登录态引导重新登录，而不是弹「权限不足」）。
        // 停用是管理动作，不该给出「密码错误」那种模糊提示。
        if (User.STATUS_DISABLED.equals(user.getStatus())) {
            throw new UnauthorizedException("账号已被停用，请联系管理员");
        }

        // 6. 解析当前组织（含 status='active' 过滤 —— 组织被停用则查不到）
        OrgResolution g = orgService.resolvePrimaryOrg(user.getId());
        if (!g.hasGroup() && isOrgStopped(user.getId())) {
            // 7. 查不到组织有三种可能：无组织（待加入用户，正常）/ 组织被停用（拒登）/
            // DB 故障（退回简单处理为无组织，不该在这里误判）。停用的组织能从
            // organization_members 查到行但 organizations.status != 'active'，
            // 故补一次不带 status 过滤的查询来区分。
            throw new ForbiddenException("所属组织已被停用，请联系管理员");
        }

        // 8. 签发 JWT（组织**不**进 token），并按身份下发菜单
        LoginVO vo = new LoginVO();
        vo.setToken(jwtUtil.generateToken(user.getId(), user.getUsername(), user.getRole()));
        // 9. 用户名随登录下发：页面右上角要显示「这是谁」。只给 role 的话，
        // 两个管理员在页面上长得一模一样，操作出问题分不清是谁做的。
        vo.setUsername(user.getUsername());
        vo.setRole(user.getRole());
        vo.setOrgId(g.hasGroup() ? g.getOrgId() : "");
        vo.setOrgRole(g.hasGroup() ? g.getGroupRole() : null);
        vo.setStatus(user.getStatus());
        // 10. 写权限不再随登录下发：两个成员级授权位已从表与接口中删除，
        // 前端由 role / orgRole 自行判断（stores/user.js 的 canWriteBaseDict / canWriteOrgDict）。
        // 少一份「权限快照」也少一处会过期的东西 —— 这类快照以前要靠 refreshOrg 补刷才准。
        vo.setMenus(menusOf(user, g));
        return vo;
    }

    /** 菜单四套：管理员 / 所有者 / 成员 / 待分配池（空）。 */
    private List<MenuNode> menusOf(User user, OrgResolution g) {
        if (RequestUtils.ROLE_ADMIN.equals(user.getRole())) {
            // 1. 管理员只要有生效组就给「我的组织」（与组员约定一致）：本组成员管理
            // （拉人 / 移除 / 授权 / 转让）后端本就放行（@RequireOrgRole 只认组内 owner，
            // 不看系统角色），只在菜单层被 role 短路的话，管理员拿不到入口、
            // 无法从 UI 看/管自己那一个组。无组的管理员维持 ADMIN_MENUS（无处可管）。
            if (g.hasGroup()) {
                List<MenuNode> menus = new ArrayList<>(ADMIN_MENUS);
                menus.add(new MenuNode("我的组织", pathOf("我的组织")));
                return menus;
            }
            return ADMIN_MENUS;
        }
        if (!g.hasGroup()) {
            return PENDING_MENUS;
        }
        return OrganizationMember.ROLE_OWNER.equals(g.getGroupRole()) ? OWNER_MENUS : MEMBER_MENUS;
    }

    /** 该用户是否属于一个已停用的组织（状态为 stopped）。 */
    private boolean isOrgStopped(String userId) {
        if (userId == null || userId.isBlank()) {
            return false;
        }
        List<OrganizationMember> members = groupMemberMapper.selectList(
                new QueryWrapper<OrganizationMember>().eq("user_id", userId));
        // 1. 一次批量取回全部组织（原为逐成员 selectById：1 + N 次查询 → 2 次）
        List<String> orgIds = members.stream()
                .map(OrganizationMember::getOrgId)
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList();
        if (orgIds.isEmpty()) {
            return false;
        }
        return groupMapper.selectBatchIds(orgIds).stream()
                .anyMatch(grp -> grp != null && Organization.STOPPED.equals(grp.getStatus()));
    }

    // ---------------------------------------------------------------- 登出

    /** 退出登录：令牌版本 +1，该用户已签发的所有令牌立即失效。 */
    @Override
    public void logout(String userId) {
        // 1. 令牌版本 +1：该用户已签发的所有令牌立即失效（含其它设备上的）
        jwtUtil.revokeAll(userId);
    }

    // ------------------------------------------------------- 登录失败锁定

    /** 记录一次登录失败；达到阈值即进入锁定。 */
    private void recordLoginFailure(String username) {
        if (username == null || username.isBlank()) {
            return;
        }
        try {
            // 1. 首次失败才设过期（脚本内判断 n == 1）：窗口从第一次失败开始滚，而不是每次失败都续命
            RedisLua.incrWithTtlOnFirst(redis, LOGIN_FAIL_KEY + username, lockTtl());
        } catch (Exception e) {
            // 2. Redis 不可用：不阻断登录。退回简单处理为「无锁定」，可用性优先。
            log.warn("[Auth] 记录登录失败计数失败 username={}: {}", username, e.getMessage());
        }
    }

    /** 锁定窗口的 TTL：{@code login-lock-minutes} ± 1–3 分钟。 */
    private Duration lockTtl() {
        int jitter = ThreadLocalRandom.current().nextInt(1, LOCK_TTL_JITTER_MINUTES + 1);
        if (ThreadLocalRandom.current().nextBoolean()) {
            jitter = -jitter;
        }
        return Duration.ofMinutes(Math.max(1, loginLockMinutes + jitter));
    }

    /** 登录成功：清零失败计数 */
    private void clearLoginFailure(String username) {
        if (username == null || username.isBlank()) {
            return;
        }
        try {
            redis.delete(LOGIN_FAIL_KEY + username);
        } catch (Exception e) {
            log.warn("[Auth] 清零登录失败计数失败 username={}: {}", username, e.getMessage());
        }
    }

    /** 剩余锁定秒数；未锁定返回 0。 */
    private int lockRemainingSeconds(String username) {
        if (username == null || username.isBlank()) {
            return 0;
        }
        try {
            String key = LOGIN_FAIL_KEY + username;
            String v = redis.opsForValue().get(key);
            if (v == null) {
                return 0;
            }
            if (Integer.parseInt(v) < loginMaxFail) {
                return 0;
            }
            Long ttl = redis.getExpire(key, TimeUnit.SECONDS);
            // 1. getExpire 返回 -1=无过期、-2=key 不在；两种都按「锁到窗口结束」处理，
            // 否则 Redis 里残留的计数会让账号被无限期锁死。
            if (ttl == null || ttl < 0) {
                return loginLockMinutes * 60;
            }
            return ttl.intValue();
        } catch (Exception e) {
            // 2. B1：Redis 故障时按「未锁定」放行 —— 宁可让用户继续试密码，也不因缓存抖动把账号锁死。
            // 但必须留痕：悄悄吞掉会让「锁为什么没生效」变成查不出的问题（与同文件其它 Redis 退回简单处理分支同约定）。
            log.warn("[Auth] 读取登录失败锁定剩余时间失败，按未锁定处理: {}", e.getMessage());
            return 0;
        }
    }
}

package com.tcm.ehr.controller;

import com.tcm.ehr.common.annotation.RequireRole;
import com.tcm.ehr.common.config.EntityTypes;
import com.tcm.ehr.common.domain.Result;
import com.tcm.ehr.common.exception.ForbiddenException;
import com.tcm.ehr.common.utils.OperationLogger;
import com.tcm.ehr.common.utils.PageSizeGuard;
import com.tcm.ehr.common.utils.RequestUtils;
import com.tcm.ehr.domain.po.DictArchiveVersion;
import com.tcm.ehr.domain.po.TermEntry;
import com.tcm.ehr.domain.vo.ImportResultVO;
import com.tcm.ehr.service.IDictArchiveService;
import com.tcm.ehr.service.IDictionaryService;
import com.tcm.ehr.service.IDictionaryTermStore;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 术语词典：查询、单条维护、批量导入、归档与回滚。
 *
 * <p>写词典只有两条路：① 组长/管理员在「词典维护」页单条增删改；② 批量导入同一门槛。
 * 提案/合并/审核那套已整体删除（2026-11-18 精简方案），组员只读。</p>
 *
 * <p>历史版本由归档体系提供：每次写入后留一份快照，正式快照 5 份、
 * 单条编辑与草稿迁移各 10 份（按来源分组限额，见 DictArchiveServiceImpl.pruneSnapshots）。</p>
 */
@RestController
@RequestMapping("/api/dictionary")
@RequiredArgsConstructor
public class DictionaryController {

    private final IDictionaryService dictionaryService;
    private final IDictArchiveService archiveService;
    private final com.tcm.ehr.service.IDictionaryLintService lintService;
    /** 词典 JSON 文件读取：只给「从文件重置系统词典」用（启动播种在 DataInitializationListener） */
    private final com.tcm.ehr.service.IDictionaryFileService fileService;
    private final OperationLogger operationLogger;

    /**
     * 校验术语类型，非法返回 null（调用方据此回 4001）。
     *
     * null 与空白视为「不按类型过滤」并放行 —— 这只对 type 声明为
     * {@code required = false} 的端点（/reindex）生效。
     * 其余端点的 type 是必填，缺失会先被 Spring 拦成 400「缺少必填参数：type」。
     */
    private static ResponseEntity<Result<String>> badType(String type) {
        if (type == null || type.isBlank()) {
            return null;
        }
        if (!EntityTypes.dictKeys().contains(type)) {
            return ResponseEntity.badRequest().body(Result.error(4001, "术语类型非法"));
        }
        return null;
    }

    /** scope 只认 effective / base / org 三个值；未知值按 4001 挡掉，别静默降级成别的口径 */
    private static boolean isKnownScope(String scope) {
        String s = scope == null ? "" : scope.trim();
        return IDictionaryTermStore.SCOPE_EFFECTIVE.equals(s)
                || IDictionaryTermStore.SCOPE_BASE.equals(s)
                || IDictionaryTermStore.SCOPE_ORG.equals(s);
    }

    /**
     * 词典写门槛 + 目标层解析：两层各归各的，中间不交叉。
     *
     * <ol>
     *   <li>基础层（{@code layer=base}）只允许系统管理员 —— 它影响全部组织；</li>
     *   <li>组织层只归「本组组长」，管理员在本组不是组长时同样不能写
     *       （2026-12-01 收紧：原实现管理员一进来就 return，等于可以写任意组织的组内词典，
     *        而组内词典是组长与组员共用的业务词表，管理员身份不构成对它的授权）；</li>
     *   <li>组长的范围永远只有本组织，传别人的 orgId 直接 403，不留越权面。</li>
     * </ol>
     *
     * @return 实际要写的组织号（{@code ""} = 基础层）
     */
    private String requireDictWrite(String layer, String orgIdParam) {
        boolean base = "base".equalsIgnoreCase(layer);
        String org = base ? "" : (orgIdParam == null || orgIdParam.isBlank()
                ? RequestUtils.currentOrgId() : orgIdParam.trim());
        // 1. 基础层：只认系统管理员，不看组内角色
        if (base) {
            if (!RequestUtils.isAdmin()) {
                throw new ForbiddenException("系统默认词典仅管理员可维护");
            }
            return org;
        }
        // 2. 组织层：先锁组织，再锁组内角色 —— 管理员身份在这里不生效
        if (!org.equals(RequestUtils.currentOrgId())) {
            throw new ForbiddenException("只能维护本组织的词典");
        }
        if (!RequestUtils.isOrgOwner()) {
            throw new ForbiddenException("组内词典仅本组组长可维护");
        }
        return org;
    }

    /**
     * 乐观锁校验。返回 null 表示通过，否则返回该直接回给前端的响应。
     *
     * 版本号是**整层**的（不是词条级）：两个组长同时改不同的词也会有一个被拒，
     * 这是刻意选择 —— 两层整快照替换交错会静默丢改动。文案必须是"刷新后重试"。
     */
    /**
     * 整层乐观锁对账。
     *
     * <p>2026-12-02：「该层还没有版本行」时直接放行。此前是先判 expected 为空就 4091，
     * 而读接口在无版本行时给的是 version=null（键被省略），前端只能发空串 ——
     * 于是每个组织、每个术语类型的**第一次**写入都必然失败。首写本来就没有可对账的版本。</p>
     */
    private String versionGuard(String type, String org, String expected) {
        String current = dictionaryService.currentVersion(org, type);
        if (current == null) {
            return null;
        }
        if (expected == null || expected.isBlank()) {
            return "缺少 expectedVersion（先取最新版本再提交）";
        }
        if (!expected.trim().equals(current)) {
            return "词典已被他人修改，请刷新后重试";
        }
        return null;
    }

    // ================================================================ 查询

    /**
     * 词典分页查询（供词典页浏览与维护页列表）。
     *
     * <p>【权限：登录即可】按标准词与别名模糊匹配。type 必填；不传 page 返回全部命中。</p>
     *
     * @param scope 作用域：effective（默认，基础层∪本组织）/ base（仅系统默认）/ org（仅本组）
     * @param orgId 仅管理员可指定别的组织；其余传了也按本组织处理（见 requireReadOrg）
     */
    @GetMapping("/terms")
    public ResponseEntity<Result<Map<String, Object>>> terms(
            @RequestParam("type") String type,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "page", defaultValue = "0") int page,
            @RequestParam(value = "size", defaultValue = "50") int size,
            @RequestParam(value = "scope", defaultValue = IDictionaryTermStore.SCOPE_EFFECTIVE)
            String scope,
            @RequestParam(value = "orgId", required = false) String orgId) throws IOException {
        ResponseEntity<Result<String>> bad = badType(type);
        if (bad != null) {
            return ResponseEntity.badRequest().body(Result.error(4001, "术语类型非法"));
        }
        if (!isKnownScope(scope)) {
            return ResponseEntity.badRequest().body(Result.error(4001, "词典作用域非法"));
        }
        String org = requireReadOrg(orgId);
        return ResponseEntity.ok(Result.ok(
                dictionaryService.searchTerms(type, keyword, page, PageSizeGuard.clamp(size), scope, org)));
    }

    /** 读不需要写权限；但"看别的组织"仍是特权，只有管理员可以，其余一律按本组织 */
    private static String requireReadOrg(String orgIdParam) {
        if (orgIdParam == null || orgIdParam.isBlank() || RequestUtils.isAdmin()) {
            return orgIdParam == null || orgIdParam.isBlank() ? RequestUtils.currentOrgId() : orgIdParam.trim();
        }
        return RequestUtils.currentOrgId();
    }

    /**
     * 导出某一层整份词表（备份 / 交接）。
     *
     * <p>⚠️ 权限从「登录即可」收紧为组长/管理员：它原来服务"存成本地个人词典"，
     * 那个用途已随草稿下线；现在它等于把整层词表带走，组员不该有这个口子。</p>
     */
    @GetMapping("/terms/export")
    public ResponseEntity<Result<List<Map<String, Object>>>> exportTerms(
            @RequestParam("type") String type,
            @RequestParam(value = "layer", defaultValue = "org") String layer,
            @RequestParam(value = "scope", required = false) String scope,
            @RequestParam(value = "orgId", required = false) String orgId) {
        ResponseEntity<Result<String>> bad = badType(type);
        if (bad != null) {
            return ResponseEntity.badRequest().body(Result.error(4001, "术语类型非法"));
        }
        String org = requireDictWrite(layer, orgId);
        // scope 缺省时按 layer 推导：base 导出基础层、org 导出本层（不含基础层）
        String s = (scope == null || scope.isBlank())
                ? ("base".equalsIgnoreCase(layer) ? IDictionaryTermStore.SCOPE_BASE : IDictionaryTermStore.SCOPE_ORG)
                : scope;
        if (!isKnownScope(s)) {
            return ResponseEntity.badRequest().body(Result.error(4001, "词典作用域非法"));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (TermEntry e : dictionaryService.exportTerms(type, org, s)) {
            out.add(Map.of(
                    "standardTerm", e.getStandardTerm() == null ? "" : e.getStandardTerm(),
                    "aliases", e.getAliases() == null ? List.of() : e.getAliases()));
        }
        return ResponseEntity.ok(Result.ok(out));
    }

    // ================================================================ 单条维护

    /**
     * 新增一条词条。
     *
     * <p>body: {type, layer(org|base), orgId?, standardTerm, aliases[], expectedVersion}</p>
     *
     * <p>写入后进行两件事：① ES 只写这一条（不重建整层）；② 落一份归档快照（来源 EDIT）。
     * 少了后者，改过 N 次的词表在归档里只剩上次导入的状态，回滚会把中间修改一起丢掉。</p>
     */
    @PostMapping("/terms")
    public ResponseEntity<Result<Map<String, Object>>> createTerm(
            @RequestBody Map<String, Object> body) throws IOException {
        String type = str(body, "type");
        ResponseEntity<Result<String>> bad = badType(type);
        if (bad != null) {
            return ResponseEntity.badRequest().body(Result.error(4001, "术语类型非法"));
        }
        String org = requireDictWrite(str(body, "layer"), str(body, "orgId"));
        TermEntry entry = toEntry(body);
        if (entry.getStandardTerm() == null || entry.getStandardTerm().isBlank()) {
            return ResponseEntity.badRequest().body(Result.error(4001, "标准词不能为空"));
        }
        String verMsg = versionGuard(type, org, str(body, "expectedVersion"));
        if (verMsg != null) {
            return ResponseEntity.status(409).body(Result.error(4091, verMsg));
        }
        ResponseEntity<Result<Map<String, Object>>> conflict =
                conflictResponse(dictionaryService.findConflict(type, org, entry, null));
        if (conflict != null) {
            return conflict;
        }
        String version = dictionaryService.createTerm(type, org, entry);
        return ResponseEntity.ok(Result.ok(afterWrite("新增词条", type, org, version,
                "新增 " + entry.getStandardTerm())));
    }

    /** 修改：改别名或改标准词名（path 是库中现有的旧名，body 里是新名） */
    @PutMapping("/terms/{standardTerm}")
    public ResponseEntity<Result<Map<String, Object>>> updateTerm(
            @PathVariable("standardTerm") String oldTerm,
            @RequestBody Map<String, Object> body) throws IOException {
        String type = str(body, "type");
        ResponseEntity<Result<String>> bad = badType(type);
        if (bad != null) {
            return ResponseEntity.badRequest().body(Result.error(4001, "术语类型非法"));
        }
        String org = requireDictWrite(str(body, "layer"), str(body, "orgId"));
        TermEntry entry = toEntry(body);
        if (entry.getStandardTerm() == null || entry.getStandardTerm().isBlank()) {
            entry.setStandardTerm(oldTerm);
        }
        String verMsg = versionGuard(type, org, str(body, "expectedVersion"));
        if (verMsg != null) {
            return ResponseEntity.status(409).body(Result.error(4091, verMsg));
        }
        ResponseEntity<Result<Map<String, Object>>> conflict =
                conflictResponse(dictionaryService.findConflict(type, org, entry, oldTerm));
        if (conflict != null) {
            return conflict;
        }
        String version = dictionaryService.updateTerm(type, org, oldTerm, entry);
        String detail = oldTerm.equals(entry.getStandardTerm())
                ? "改别名 " + oldTerm
                : "改名 " + oldTerm + " → " + entry.getStandardTerm();
        return ResponseEntity.ok(Result.ok(afterWrite("修改词条", type, org, version, detail)));
    }

    /** 删除整条（含全部别名）；只想删某个别名用 PUT 提交新的 aliases */
    @DeleteMapping("/terms/{standardTerm}")
    public ResponseEntity<Result<Map<String, Object>>> deleteTerm(
            @PathVariable("standardTerm") String standardTerm,
            @RequestParam("type") String type,
            @RequestParam(value = "layer", defaultValue = "org") String layer,
            @RequestParam(value = "orgId", required = false) String orgId,
            @RequestParam("expectedVersion") String expectedVersion) throws IOException {
        ResponseEntity<Result<String>> bad = badType(type);
        if (bad != null) {
            return ResponseEntity.badRequest().body(Result.error(4001, "术语类型非法"));
        }
        String org = requireDictWrite(layer, orgId);
        String verMsg = versionGuard(type, org, expectedVersion);
        if (verMsg != null) {
            return ResponseEntity.status(409).body(Result.error(4091, verMsg));
        }
        String version = dictionaryService.deleteTerm(type, org, standardTerm);
        return ResponseEntity.ok(Result.ok(afterWrite("删除词条", type, org, version,
                "删除 " + standardTerm)));
    }

    /**
     * 整层保存（批量写入）：把一份完整词表覆盖到目标层，一次归档、一次重建 ES。
     *
     * <p>供「词典维护」页的「本地编辑 → 保存」用：组长在表格里改几十条再一次性提交。
     * 若逐条走单条接口，会写几十份快照、发几十次 ES 请求 —— 没必要。</p>
     *
     * <p>body: {type, layer, orgId?, entries:[{standardTerm, aliases}], expectedVersion}</p>
     */
    @PostMapping("/terms/batch")
    public ResponseEntity<Result<Map<String, Object>>> batchTerms(
            @RequestBody Map<String, Object> body) throws IOException {
        String type = str(body, "type");
        ResponseEntity<Result<String>> bad = badType(type);
        if (bad != null) {
            return ResponseEntity.badRequest().body(Result.error(4001, "术语类型非法"));
        }
        String org = requireDictWrite(str(body, "layer"), str(body, "orgId"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = body.get("entries") instanceof List<?> l
                ? (List<Map<String, Object>>) l : List.of();
        List<TermEntry> entries = toTerms(rows);
        if (entries.isEmpty()) {
            return ResponseEntity.badRequest().body(Result.error(4001, "词表为空：至少保留 1 条"));
        }
        // 1. 批内自检：标准词重复、同一别名挂到两个标准词 —— 存进去才发现就得再改一遍
        String badRows = batchSelfCheck(entries);
        if (badRows != null) {
            return ResponseEntity.badRequest().body(Result.error(4001, badRows));
        }
        String verMsg = versionGuard(type, org, str(body, "expectedVersion"));
        if (verMsg != null) {
            return ResponseEntity.status(409).body(Result.error(4091, verMsg));
        }
        // 2. 整层覆盖 + 重建（来源记 null = 正式快照，限额 5 份）
        String version = dictionaryService.applyTerms(type, org, entries);
        return ResponseEntity.ok(Result.ok(afterWrite("批量保存词表", type, org, version,
                "整层保存 " + entries.size() + " 条", null)));
    }

    /** 整份词表的自检：重复标准词、别名双挂。返回 null 表示没问题 */
    private static String batchSelfCheck(List<TermEntry> entries) {
        Map<String, String> stdSeen = new LinkedHashMap<>();
        Map<String, String> aliasOwner = new LinkedHashMap<>();
        for (TermEntry e : entries) {
            String std = e.getStandardTerm();
            if (std == null || std.isBlank()) {
                return "存在标准词为空的词条";
            }
            if (stdSeen.putIfAbsent(std, std) != null) {
                return "标准词「" + std + "」在本份词表里重复";
            }
            if (e.getAliases() != null) {
                for (String a : e.getAliases()) {
                    if (a == null || a.isBlank() || a.equals(std)) {
                        continue;
                    }
                    String prev = aliasOwner.putIfAbsent(a, std);
                    if (prev != null && !prev.equals(std)) {
                        return "别名「" + a + "」同时挂在「" + prev + "」和「" + std + "」";
                    }
                }
            }
        }
        return null;
    }

    /** 写入成功后的统一收尾：归档（来源默认 EDIT）+ 审计日志 + 返回版本 */
    private Map<String, Object> afterWrite(String action, String type, String org,
                                           String version, String detail) {
        return afterWrite(action, type, org, version, detail, "EDIT");
    }

    /**
     * 同上，但归档来源可指定：单条编辑传 {@code EDIT}（限额 10 份），
     * 整层批量保存传 {@code null}（算正式快照，限额 5 份）。
     */
    private Map<String, Object> afterWrite(String action, String type, String org,
                                           String version, String detail, String source) {
        IDictArchiveService.ArchiveOutcome outcome = archiveService.archiveQuietly(org, type,
                dictionaryService.currentTerms(org, type), source,
                RequestUtils.currentUsername(), action);
        operationLogger.logOnObject(action, type, detail + "；归档 "
                        + (outcome.versionNo() == null ? "失败" : "v" + outcome.versionNo()),
                "dictionary", detail);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", version);
        out.put("indexedVersion", version);
        out.put("archiveVersion", outcome.versionNo());
        out.put("archiveWarning", outcome.warning());
        out.put("orgId", org);
        return out;
    }

    private ResponseEntity<Result<Map<String, Object>>> conflictResponse(String conflict) {
        if (conflict == null) {
            return null;
        }
        String[] parts = conflict.split("\\|", 2);
        int code = 4092;
        try {
            code = Integer.parseInt(parts[0]);
        } catch (NumberFormatException ignored) {
            // 格式异常按冲突处理，别把用户带进 500
        }
        String msg = parts.length > 1 ? parts[1] : "词条冲突";
        return ResponseEntity.status(code == 4093 ? 409 : 409).body(Result.error(code, msg));
    }

    // ================================================================ 批量导入

    /**
     * 上传词典文件 → 只解析返回词条，不落库。
     *
     * <p>【权限：登录即可】不碰基线：给维护页做"先看文件里有什么、体检有没有问题"的预检。
     * 真正写入必须走 /import（组长/管理员）。</p>
     *
     * @return { terms: [{standardTerm, aliases}], failures: [{row, reason}], lint: {...} }
     */
    @PostMapping("/parse")
    public ResponseEntity<Result<Map<String, Object>>> parse(
            @RequestParam("file") MultipartFile file,
            @RequestParam("type") String type) throws IOException {
        ResponseEntity<Result<String>> bad = badType(type);
        if (bad != null) {
            return ResponseEntity.badRequest().body(Result.error(4001, "术语类型非法"));
        }
        IDictionaryService.ParseResult parsed = dictionaryService.parseTerms(type, file);
        List<Map<String, Object>> terms = new ArrayList<>();
        for (TermEntry e : parsed.terms) {
            terms.add(Map.of(
                    "standardTerm", e.getStandardTerm() == null ? "" : e.getStandardTerm(),
                    "aliases", e.getAliases() == null ? List.of() : e.getAliases()));
        }
        return ResponseEntity.ok(Result.ok(Map.of(
                "terms", terms,
                "failures", parsed.failures,
                // 1. 体检是纯计算，失败不该拦住「看看文件里有什么」，故降级为空结果
                "lint", lintService.lintSafely(type, parsed.terms))));
    }

    /**
     * 批量导入（合并语义：现有词条打底，新条目并入，同标准词合并别名）。
     *
     * <p>【权限】组织层=组长/管理员；{@code target=base} 仅管理员。写入后自动归档。</p>
     *
     * <p>⚠️ 与单条编辑一样必须带 expectedVersion：只保护单条路径的话，
     * 并发导入照样能静默覆盖别人刚做的修改。</p>
     */
    @PostMapping("/import")
    public ResponseEntity<Result<ImportResultVO>> importDict(
            @RequestParam("file") MultipartFile file,
            @RequestParam("type") String type,
            @RequestParam(value = "target", required = false) String target,
            @RequestParam(value = "orgId", required = false) String orgId,
            @RequestParam(value = "expectedVersion", required = false) String expectedVersion)
            throws IOException {
        ResponseEntity<Result<String>> bad = badType(type);
        if (bad != null) {
            return ResponseEntity.badRequest().body(Result.error(4001, "术语类型非法"));
        }
        boolean base = "base".equalsIgnoreCase(target);
        if (target != null && !base && !"org".equalsIgnoreCase(target)) {
            return ResponseEntity.badRequest().body(Result.error(4001, "target 只能为 base 或 org"));
        }
        String org = requireDictWrite(base ? "base" : "org", orgId);
        String current = dictionaryService.currentVersion(org, type);
        if (expectedVersion != null && !expectedVersion.isBlank()
                && current != null && !expectedVersion.trim().equals(current)) {
            return ResponseEntity.status(409)
                    .body(Result.error(4091, "词典已被他人修改，请刷新后重试"));
        }
        ImportResultVO vo = dictionaryService.importDictionary(type, file, org);
        // 2. ⚠️ 到这里导入**已经提交**。归档与审计只是随后的记账动作，失败不能把整个请求变成 500
        //    —— 那会让用户以为导入没成，而实际已经生效（重试还会再合并一次）。
        IDictArchiveService.ArchiveOutcome outcome = archiveService.archiveQuietly(org, type,
                dictionaryService.currentTerms(org, type), null,
                RequestUtils.currentUsername(), "管理员直写导入");
        vo.setArchiveVersion(outcome.versionNo());
        vo.setArchiveWarning(outcome.warning());
        operationLogger.log("词典导入", type + (base ? "(基础层)" : ""),
                "成功" + vo.getImported() + "条，失败" + vo.getFailed() + "条，归档 "
                        + (outcome.versionNo() == null ? "失败" : "v" + outcome.versionNo()));
        return ResponseEntity.ok(Result.ok(vo));
    }

    // ================================================================ 归档版本

    /**
     * 归档版本列表（正式 5 份快照，元信息永久保留；来源见 proposal_id 列）。
     *
     * <p>【权限：登录即可】管理员可带 orgId 看别的组织。</p>
     *
     * <p>2026-12-02：新增 {@code layer}。此前不认层，永远只列当前组织的快照 ——
     * 而回滚是按「当前查看层」传 base/org 的，于是在「仅系统默认」视图下，
     * 列表给的是组织层版本号、回滚却去基础层找同一号，必然 4001。
     * 现在列表跟着层走，回滚照着 {@code DictArchiveVersion.layer} 走，两边同源。</p>
     */
    @GetMapping("/archives")
    public ResponseEntity<Result<List<DictArchiveVersion>>> archives(
            @RequestParam("type") String type,
            @RequestParam(value = "layer", defaultValue = "org") String layer,
            @RequestParam(value = "orgId", required = false) String orgId) {
        ResponseEntity<Result<String>> bad = badType(type);
        if (bad != null) {
            return ResponseEntity.badRequest().body(Result.error(4001, "术语类型非法"));
        }
        // 基础层是全局词典，菜单里人人可看（词典查询 scope=base 同样只读开放）；
        // 组织层仍走 requireReadOrg 的组织域校验
        String org = "base".equalsIgnoreCase(layer) ? "" : requireReadOrg(orgId);
        return ResponseEntity.ok(Result.ok(archiveService.list(org, type)));
    }

    /**
     * 回滚到某个归档版本：直接把该快照覆盖回可写层。
     *
     * <p>顺序必须是"先把当前内容归档、再覆盖"：`archiveQuietly` 打的是"改动之后"的快照，
     * 若回滚也照它那样写在覆盖之后，落进历史的就是回滚后的旧内容，"回滚前"的状态永久丢失。</p>
     */
    @PostMapping("/archives/{versionNo}/rollback")
    public ResponseEntity<Result<Map<String, Object>>> rollbackTo(
            @PathVariable("versionNo") int versionNo,
            @RequestParam("type") String type,
            @RequestParam(value = "layer", defaultValue = "org") String layer,
            @RequestParam(value = "orgId", required = false) String orgId) throws IOException {
        ResponseEntity<Result<String>> bad = badType(type);
        if (bad != null) {
            return ResponseEntity.badRequest().body(Result.error(4001, "术语类型非法"));
        }
        String org = requireDictWrite(layer, orgId);
        // 空列表 = 这个版本归档时词典就是空的（合法，回滚它等于清空本层）；
        // null = 版本不存在，或快照已被限额清理 —— 两者必须分开报
        List<TermEntry> snapshot = archiveService.readSnapshot(org, type, versionNo);
        if (snapshot == null) {
            return ResponseEntity.badRequest().body(
                    Result.error(4001, "该归档版本不存在，或其快照已被限额清理"));
        }
        // 1. 先归档"回滚前"的状态，回滚才不会让历史断档
        Integer preNo = archiveService.archive(org, type,
                dictionaryService.currentTerms(org, type), "PRE-ROLLBACK",
                RequestUtils.currentUsername(), "回滚前快照（目标 v" + versionNo + "）");
        // 2. 整层覆盖 + 重建 ES（回滚是整份快照，走重建而不是单条增量）
        String version = dictionaryService.applyTerms(type, org, snapshot);
        operationLogger.log("归档回滚", type + " v" + versionNo,
                "回滚前已归档为 v" + preNo + "，当前版本 " + version
                        + (snapshot.isEmpty() ? "（该版本是空词典，本层被清空）" : ""));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", version);
        out.put("preRollbackArchive", preNo);
        out.put("count", snapshot.size());
        out.put("emptySnapshot", snapshot.isEmpty());
        return ResponseEntity.ok(Result.ok(
                snapshot.isEmpty()
                        ? "已回滚到 v" + versionNo + "（该版本是空词典，本层已清空）"
                        : "已回滚到 v" + versionNo,
                out));
    }

    /**
     * 本地草稿迁移进归档：只写归档快照，不覆盖当前层、不动版本、不重建 ES。
     *
     * <p>body: {type, layer(org|base), orgId?, note?, entries:[{standardTerm, aliases}]}</p>
     *
     * <p>来源标记 DRAFT-MIGRATE，归档限额单独一档（10 份），不会挤掉正式快照。</p>
     */
    @PostMapping("/archives/from-draft")
    public ResponseEntity<Result<Map<String, Object>>> archiveDraft(
            @RequestBody Map<String, Object> body) {
        String type = str(body, "type");
        ResponseEntity<Result<String>> bad = badType(type);
        if (bad != null) {
            return ResponseEntity.badRequest().body(Result.error(4001, "术语类型非法"));
        }
        String org = requireDictWrite(str(body, "layer"), str(body, "orgId"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = body.get("entries") instanceof List<?> l
                ? (List<Map<String, Object>>) l : List.of();
        List<TermEntry> entries = toTerms(rows);
        if (entries.isEmpty()) {
            return ResponseEntity.badRequest().body(Result.error(4001, "草稿为空，无需迁移"));
        }
        String note = str(body, "note");
        IDictArchiveService.ArchiveOutcome outcome = archiveService.archiveQuietly(org, type,
                entries, "DRAFT-MIGRATE", RequestUtils.currentUsername(),
                note == null || note.isBlank() ? "本地草稿迁移" : note);
        operationLogger.log("词典草稿迁移", type,
                "迁移 " + entries.size() + " 条，归档 "
                        + (outcome.versionNo() == null ? "失败" : "v" + outcome.versionNo()));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("versionNo", outcome.versionNo());
        out.put("warning", outcome.warning());
        out.put("count", entries.size());
        return ResponseEntity.ok(Result.ok(out));
    }

    // ================================================================ 索引

    /**
     * 强制重建 ES 索引（不落库、不改词条）。
     *
     * <p>【权限：仅管理员】用于「库里词条正确、但索引落后」的自愈。
     * type 省略 = 全部类型；org 省略 = 当前组织，org=* = 词典里出现过的全部组织（灾难恢复）。</p>
     */
    @RequireRole(roles = {"管理员"})
    @PostMapping("/reindex")
    public ResponseEntity<Result<Map<String, Object>>> reindex(
            @RequestParam(value = "type", required = false) String type,
            @RequestParam(value = "org", required = false) String org) throws IOException {
        // 1. type 可空（= 全部类型），故不能用 badType 直接挡空；只校验「填了就必须合法」
        if (type != null && !type.isBlank() && !EntityTypes.dictKeys().contains(type)) {
            return ResponseEntity.badRequest().body(Result.error(4001, "术语类型非法"));
        }
        return ResponseEntity.ok(Result.ok(dictionaryService.reindex(type, org)));
    }

    /**
     * 从词典文件重置系统词典（恢复出厂）：先归档当前系统词典，再用 {@code classpath:dictionaries/*.json}
     * 整层覆盖，然后重建 ES。
     *
     * <p>【权限：仅管理员】这是「换整套词表 / 恢复出厂」的正规入口，替代原来启动时偷偷用文件覆盖库的做法。
     * 之所以必须走接口而不是直接改 JSON：覆盖前要先留一份 {@code FILE-RESET} 快照，
     * 否则管理员点完就没法回滚到重置前（归档体系的意义就在这）。</p>
     *
     * <p>type 省略 = 全部 8 类；某类文件缺失或为空时跳过该类并在结果里说明，不影响其它类型。</p>
     */
    @RequireRole(roles = {"管理员"})
    @PostMapping("/reset-from-file")
    public ResponseEntity<Result<Map<String, Object>>> resetBaseFromFile(
            @RequestParam(value = "type", required = false) String type) throws IOException {
        if (type != null && !type.isBlank() && !EntityTypes.dictKeys().contains(type)) {
            return ResponseEntity.badRequest().body(Result.error(4001, "术语类型非法"));
        }
        List<String> types = (type == null || type.isBlank())
                ? new ArrayList<>(EntityTypes.dictKeys()) : List.of(type);
        List<Map<String, Object>> done = new ArrayList<>();
        List<Map<String, Object>> skipped = new ArrayList<>();
        String operator = RequestUtils.currentUsername();
        for (String t : types) {
            List<TermEntry> fromFile;
            try {
                fromFile = fileService.read(t);
            } catch (Exception e) {
                skipped.add(Map.of("type", t, "reason", "读取词典文件失败：" + e.getMessage()));
                continue;
            }
            if (fromFile == null || fromFile.isEmpty()) {
                skipped.add(Map.of("type", t, "reason", "词典文件为空，已跳过（不会清空系统词典）"));
                continue;
            }
            // 1. 先把「重置前」的系统词典归档，重置才可回滚
            List<TermEntry> before = dictionaryService.currentTerms("", t);
            Integer preNo = archiveService.archive("", t, before, "FILE-RESET", operator,
                    "从词典文件重置前的快照（" + before.size() + " 条）");
            // 2. 整层覆盖 + 重建 ES
            String version = dictionaryService.applyTerms(t, "", fromFile);
            operationLogger.log("词典文件重置", t + "(基础层)",
                    "重置前已归档 v" + preNo + "，" + before.size() + " → " + fromFile.size() + " 条");
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("type", t);
            row.put("before", before.size());
            row.put("after", fromFile.size());
            row.put("archiveVersion", preNo);
            row.put("version", version);
            done.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reset", done);
        out.put("skipped", skipped);
        return ResponseEntity.ok(Result.ok(out));
    }

    // ================================================================ 内部

    /** body 里的字符串字段（去空白；缺省返回 null） */
    private static String str(Map<String, Object> body, String key) {
        Object v = body == null ? null : body.get(key);
        return v == null ? null : String.valueOf(v).trim();
    }

    /** body → 词条（标准词 + 别名数组，空别名丢弃） */
    private static TermEntry toEntry(Map<String, Object> body) {
        TermEntry e = new TermEntry();
        e.setStandardTerm(str(body, "standardTerm"));
        List<String> aliases = new ArrayList<>();
        if (body != null && body.get("aliases") instanceof List<?> list) {
            for (Object a : list) {
                if (a != null && !a.toString().isBlank()) {
                    aliases.add(a.toString().trim());
                }
            }
        }
        e.setAliases(aliases);
        return e;
    }

    /** 前端传来的词条 Map 列表 → TermEntry 列表（跳过标准词为空项） */
    private static List<TermEntry> toTerms(List<Map<String, Object>> rows) {
        List<TermEntry> out = new ArrayList<>();
        if (rows == null) {
            return out;
        }
        for (Map<String, Object> m : rows) {
            Object std = m == null ? null : m.get("standardTerm");
            if (std == null || std.toString().isBlank()) {
                continue;
            }
            TermEntry e = new TermEntry();
            e.setStandardTerm(std.toString().trim());
            Object al = m.get("aliases");
            List<String> aliases = new ArrayList<>();
            if (al instanceof List<?> list) {
                for (Object a : list) {
                    if (a != null && !a.toString().isBlank()) {
                        aliases.add(a.toString().trim());
                    }
                }
            }
            e.setAliases(aliases);
            out.add(e);
        }
        return out;
    }
}

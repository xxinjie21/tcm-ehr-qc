package com.tcm.ehr.controller;

import com.tcm.ehr.common.exception.ApiCode;
import com.tcm.ehr.common.annotation.RequireRole;
import com.tcm.ehr.common.entity.EntityTypes;
import com.tcm.ehr.common.domain.Result;
import com.tcm.ehr.common.exception.BusinessException;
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
import org.springframework.http.HttpStatus;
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
         * 提案/合并/审核那套已整体删除，组员只读。</p>
         *
         * <p>历史版本由归档体系提供：每次写入后留一份快照，正式快照 5 份、
         * 单条编辑与草稿迁移各 10 份（按来源分组限额，见 DictArchiveServiceImpl.pruneSnapshots）。</p>
         *
         * <pre>
         * 前端页面：术语词典 /dictionary、词典批量导入 /dictionary/import
         * 数据表：dictionary_terms、dictionary_versions、dict_archive_version、dict_archive_term
         * 接口一览（方法 / 请求 / 路径）：
         *   terms                         GET    /api/dictionary/terms
         *   exportTerms                   GET    /api/dictionary/terms/export
         *   createTerm                    POST   /api/dictionary/terms
         *   updateTerm                    PUT    /api/dictionary/terms/{standardTerm}
         *   deleteTerm                    DELETE /api/dictionary/terms/{standardTerm}
         *   batchTerms                    POST   /api/dictionary/terms/batch
         *   parse                         POST   /api/dictionary/parse
         *   importDict                    POST   /api/dictionary/import
         *   archives                      GET    /api/dictionary/archives
         *   rollbackTo                    POST   /api/dictionary/archives/{versionNo}/rollback
         *   archiveDraft                  POST   /api/dictionary/archives/from-draft
         *   reindex                       POST   /api/dictionary/reindex
         *   resetBaseFromFile             POST   /api/dictionary/reset-from-file
         * </pre>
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

    /** 检查类型是不是五类受管词典之一，不是就报错 */
    private static void requireKnownType(String type) {
        if (type == null || type.isBlank()) {
            return;
        }
        if (!EntityTypes.dictKeys().contains(type)) {
            throw new BusinessException(ApiCode.INVALID_ARGUMENT, "术语类型非法");
        }
    }

    /** 检查查的是「正在用的」还是「存过的备份」 */
    private static boolean isKnownScope(String scope) {
        String s = scope == null ? "" : scope.trim();
        return IDictionaryTermStore.SCOPE_EFFECTIVE.equals(s)
                || IDictionaryTermStore.SCOPE_BASE.equals(s)
                || IDictionaryTermStore.SCOPE_ORG.equals(s);
    }

    /** 检查有没有权限改这层词典：基础层只有管理员能动，组织层只有本组织负责人能动 */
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
     * 这是刻意选择 —— 两层整快照替换交错会悄悄丢改动。文案必须是"刷新后重试"。
     */
    /** 核对版本号：别人刚改过就报冲突，免得把别人的改动覆盖掉 */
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

    /** 列出某层某类词典的全部词条 */
    @GetMapping("/terms")
    public Result<Map<String, Object>> terms(
            @RequestParam("type") String type,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "page", defaultValue = "0") int page,
            @RequestParam(value = "size", defaultValue = "50") int size,
            @RequestParam(value = "scope", defaultValue = IDictionaryTermStore.SCOPE_EFFECTIVE)
            String scope,
            @RequestParam(value = "orgId", required = false) String orgId) throws IOException {
        requireKnownType(type);
        if (!isKnownScope(scope)) {
            throw new BusinessException(ApiCode.INVALID_ARGUMENT, "词典作用域非法");
        }
        String org = requireReadOrg(orgId);
        return Result.ok(
                dictionaryService.searchTerms(type, keyword, page, PageSizeGuard.clamp(size), scope, org));
    }

    /** 确定要查哪个组织的词典：管理员可以指定，其他人只能查自己组织 */
    private static String requireReadOrg(String orgIdParam) {
        if (orgIdParam == null || orgIdParam.isBlank() || RequestUtils.isAdmin()) {
            return orgIdParam == null || orgIdParam.isBlank() ? RequestUtils.currentOrgId() : orgIdParam.trim();
        }
        return RequestUtils.currentOrgId();
    }

    /** 把词条导出成 CSV 文件 */
    @GetMapping("/terms/export")
    public Result<List<Map<String, Object>>> exportTerms(
            @RequestParam("type") String type,
            @RequestParam(value = "layer", defaultValue = "org") String layer,
            @RequestParam(value = "scope", required = false) String scope,
            @RequestParam(value = "orgId", required = false) String orgId) {
        requireKnownType(type);
        String org = requireDictWrite(layer, orgId);
        // scope 缺省时按 layer 推导：base 导出基础层、org 导出本层（不含基础层）
        String s = (scope == null || scope.isBlank())
                ? ("base".equalsIgnoreCase(layer) ? IDictionaryTermStore.SCOPE_BASE : IDictionaryTermStore.SCOPE_ORG)
                : scope;
        if (!isKnownScope(s)) {
            throw new BusinessException(ApiCode.INVALID_ARGUMENT, "词典作用域非法");
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (TermEntry e : dictionaryService.exportTerms(type, org, s)) {
            out.add(Map.of(
                    "standardTerm", e.getStandardTerm() == null ? "" : e.getStandardTerm(),
                    "aliases", e.getAliases() == null ? List.of() : e.getAliases()));
        }
        return Result.ok(out);
    }

    // ================================================================ 单条维护

    /** 新增一个词条 */
    @PostMapping("/terms")
    public Result<Map<String, Object>> createTerm(
            @RequestBody Map<String, Object> body) throws IOException {
        String type = str(body, "type");
        requireKnownType(type);
        String org = requireDictWrite(str(body, "layer"), str(body, "orgId"));
        TermEntry entry = toEntry(body);
        if (entry.getStandardTerm() == null || entry.getStandardTerm().isBlank()) {
            throw new BusinessException(ApiCode.INVALID_ARGUMENT, "标准词不能为空");
        }
        String verMsg = versionGuard(type, org, str(body, "expectedVersion"));
        if (verMsg != null) {
            throw new BusinessException(ApiCode.OPTIMISTIC_LOCK_CONFLICT, verMsg, HttpStatus.CONFLICT);
        }
        requireNoConflict(dictionaryService.findConflict(type, org, entry, null));
        String version = dictionaryService.createTerm(type, org, entry);
        return Result.ok(afterWrite("新增词条", type, org, version,
                "新增 " + entry.getStandardTerm()));
    }

    /** 修改词条：标准词和别名都能改 */
    @PutMapping("/terms/{standardTerm}")
    public Result<Map<String, Object>> updateTerm(
            @PathVariable("standardTerm") String oldTerm,
            @RequestBody Map<String, Object> body) throws IOException {
        String type = str(body, "type");
        requireKnownType(type);
        String org = requireDictWrite(str(body, "layer"), str(body, "orgId"));
        TermEntry entry = toEntry(body);
        if (entry.getStandardTerm() == null || entry.getStandardTerm().isBlank()) {
            entry.setStandardTerm(oldTerm);
        }
        String verMsg = versionGuard(type, org, str(body, "expectedVersion"));
        if (verMsg != null) {
            throw new BusinessException(ApiCode.OPTIMISTIC_LOCK_CONFLICT, verMsg, HttpStatus.CONFLICT);
        }
        requireNoConflict(dictionaryService.findConflict(type, org, entry, oldTerm));
        String version = dictionaryService.updateTerm(type, org, oldTerm, entry);
        String detail = oldTerm.equals(entry.getStandardTerm())
                ? "改别名 " + oldTerm
                : "改名 " + oldTerm + " → " + entry.getStandardTerm();
        return Result.ok(afterWrite("修改词条", type, org, version, detail));
    }

    /** 删除一个词条。要带版本号，防止把别人刚改的内容删掉 */
    @DeleteMapping("/terms/{standardTerm}")
    public Result<Map<String, Object>> deleteTerm(
            @PathVariable("standardTerm") String standardTerm,
            @RequestParam("type") String type,
            @RequestParam(value = "layer", defaultValue = "org") String layer,
            @RequestParam(value = "orgId", required = false) String orgId,
            @RequestParam("expectedVersion") String expectedVersion) throws IOException {
        requireKnownType(type);
        String org = requireDictWrite(layer, orgId);
        String verMsg = versionGuard(type, org, expectedVersion);
        if (verMsg != null) {
            throw new BusinessException(ApiCode.OPTIMISTIC_LOCK_CONFLICT, verMsg, HttpStatus.CONFLICT);
        }
        String version = dictionaryService.deleteTerm(type, org, standardTerm);
        return Result.ok(afterWrite("删除词条", type, org, version,
                "删除 " + standardTerm));
    }

    /** 一次提交多条词条，新增和修改都走这里 */
    @PostMapping("/terms/batch")
    public Result<Map<String, Object>> batchTerms(
            @RequestBody Map<String, Object> body) throws IOException {
        String type = str(body, "type");
        requireKnownType(type);
        String org = requireDictWrite(str(body, "layer"), str(body, "orgId"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = body.get("entries") instanceof List<?> l
                ? (List<Map<String, Object>>) l : List.of();
        List<TermEntry> entries = toTerms(rows);
        if (entries.isEmpty()) {
            throw new BusinessException(ApiCode.INVALID_ARGUMENT, "词表为空：至少保留 1 条");
        }
        // 1. 批内自检：标准词重复、同一别名挂到两个标准词 —— 存进去才发现就得再改一遍
        String badRows = batchSelfCheck(entries);
        if (badRows != null) {
            throw new BusinessException(ApiCode.INVALID_ARGUMENT, badRows);
        }
        String verMsg = versionGuard(type, org, str(body, "expectedVersion"));
        if (verMsg != null) {
            throw new BusinessException(ApiCode.OPTIMISTIC_LOCK_CONFLICT, verMsg, HttpStatus.CONFLICT);
        }
        // 2. 整层覆盖 + 重建（来源记 null = 正式快照，限额 5 份）
        String version = dictionaryService.applyTerms(type, org, entries);
        return Result.ok(afterWrite("批量保存词表", type, org, version,
                "整层保存 " + entries.size() + " 条", null));
    }

    /** 批量提交前先自己查一遍：有没有两条用了同一个标准词，或同一个别名挂在了两个词条上 */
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

    /** 改完词典后存一份备份，并返回新的版本号 */
    private Map<String, Object> afterWrite(String action, String type, String org,
                                           String version, String detail) {
        return afterWrite(action, type, org, version, detail, "EDIT");
    }

    /** 按指定来源存一份备份，并返回新的版本号 */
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

    /** 有冲突就停下报错，不往下写 */
    private static void requireNoConflict(String conflict) {
        if (conflict == null) {
            return;
        }
        String[] parts = conflict.split("\\|", 2);
        int code = 4092;
        try {
            code = Integer.parseInt(parts[0]);
        } catch (NumberFormatException ignored) {
            // 格式异常按冲突处理，别把用户带进 500
        }
        String msg = parts.length > 1 ? parts[1] : "词条冲突";
        throw new BusinessException(code, msg, HttpStatus.CONFLICT);
    }

    // ================================================================ 批量导入

    /** 把上传的词典文件读成词条，只看不存 */
    @PostMapping("/parse")
    public Result<Map<String, Object>> parse(
            @RequestParam("file") MultipartFile file,
            @RequestParam("type") String type) throws IOException {
        requireKnownType(type);
        IDictionaryService.ParseResult parsed = dictionaryService.parseTerms(type, file);
        List<Map<String, Object>> terms = new ArrayList<>();
        for (TermEntry e : parsed.terms) {
            terms.add(Map.of(
                    "standardTerm", e.getStandardTerm() == null ? "" : e.getStandardTerm(),
                    "aliases", e.getAliases() == null ? List.of() : e.getAliases()));
        }
        return Result.ok(Map.of(
                "terms", terms,
                "failures", parsed.failures,
                // 1. 体检是纯计算，失败不该拦住「看看文件里有什么」，故退回简单处理为空结果
                "lint", lintService.lintSafely(type, parsed.terms)));
    }

    /** 导入词典文件，把这一层整个替换成文件里的内容 */
    @PostMapping("/import")
    public Result<ImportResultVO> importDict(
            @RequestParam("file") MultipartFile file,
            @RequestParam("type") String type,
            @RequestParam(value = "target", required = false) String target,
            @RequestParam(value = "orgId", required = false) String orgId,
            @RequestParam(value = "expectedVersion", required = false) String expectedVersion)
            throws IOException {
        requireKnownType(type);
        boolean base = "base".equalsIgnoreCase(target);
        if (target != null && !base && !"org".equalsIgnoreCase(target)) {
            throw new BusinessException(ApiCode.INVALID_ARGUMENT, "target 只能为 base 或 org");
        }
        String org = requireDictWrite(base ? "base" : "org", orgId);
        String current = dictionaryService.currentVersion(org, type);
        if (expectedVersion != null && !expectedVersion.isBlank()
                && current != null && !expectedVersion.trim().equals(current)) {
            throw new BusinessException(ApiCode.OPTIMISTIC_LOCK_CONFLICT, "词典已被他人修改，请刷新后重试", HttpStatus.CONFLICT);
        }
        ImportResultVO vo = dictionaryService.importDictionary(type, file, org);
        // 1. ⚠️ 到这里导入**已经提交**。归档与审计只是随后的记账动作，失败不能把整个请求变成 500
        // —— 那会让用户以为导入没成，而实际已经生效（重试还会再合并一次）。
        IDictArchiveService.ArchiveOutcome outcome = archiveService.archiveQuietly(org, type,
                dictionaryService.currentTerms(org, type), null,
                RequestUtils.currentUsername(), "管理员直写导入");
        vo.setArchiveVersion(outcome.versionNo());
        vo.setArchiveWarning(outcome.warning());
        operationLogger.log("词典导入", type + (base ? "(基础层)" : ""),
                "成功" + vo.getImported() + "条，失败" + vo.getFailed() + "条，归档 "
                        + (outcome.versionNo() == null ? "失败" : "v" + outcome.versionNo()));
        return Result.ok(vo);
    }

    // ================================================================ 归档版本

    /** 列出这层词典存过的所有备份版本 */
    @GetMapping("/archives")
    public Result<List<DictArchiveVersion>> archives(
            @RequestParam("type") String type,
            @RequestParam(value = "layer", defaultValue = "org") String layer,
            @RequestParam(value = "orgId", required = false) String orgId) {
        requireKnownType(type);
        // 基础层是全局词典，菜单里人人可看（词典查询 scope=base 同样只读开放）；
        // 组织层仍走 requireReadOrg 的组织域校验
        String org = "base".equalsIgnoreCase(layer) ? "" : requireReadOrg(orgId);
        return Result.ok(archiveService.list(org, type));
    }

    /** 把词典恢复到某个备份版本 */
    @PostMapping("/archives/{versionNo}/rollback")
    public Result<Map<String, Object>> rollbackTo(
            @PathVariable("versionNo") int versionNo,
            @RequestParam("type") String type,
            @RequestParam(value = "layer", defaultValue = "org") String layer,
            @RequestParam(value = "orgId", required = false) String orgId) throws IOException {
        requireKnownType(type);
        String org = requireDictWrite(layer, orgId);
        // 空列表 = 这个版本归档时词典就是空的（合法，回滚它等于清空本层）；
        // null = 版本不存在，或快照已被限额清理 —— 两者必须分开报
        List<TermEntry> snapshot = archiveService.readSnapshot(org, type, versionNo);
        if (snapshot == null) {
            throw new BusinessException(ApiCode.INVALID_ARGUMENT, "该归档版本不存在，或其快照已被限额清理");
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
        return Result.ok(
                snapshot.isEmpty()
                        ? "已回滚到 v" + versionNo + "（该版本是空词典，本层已清空）"
                        : "已回滚到 v" + versionNo,
                out);
    }

    /** 把现在这份草稿存成一个备份版本 */
    @PostMapping("/archives/from-draft")
    public Result<Map<String, Object>> archiveDraft(
            @RequestBody Map<String, Object> body) {
        String type = str(body, "type");
        requireKnownType(type);
        String org = requireDictWrite(str(body, "layer"), str(body, "orgId"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = body.get("entries") instanceof List<?> l
                ? (List<Map<String, Object>>) l : List.of();
        List<TermEntry> entries = toTerms(rows);
        if (entries.isEmpty()) {
            throw new BusinessException(ApiCode.INVALID_ARGUMENT, "草稿为空，无需迁移");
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
        return Result.ok(out);
    }

    // ================================================================ 索引

    /** 重建搜索用的索引 */
    @RequireRole(roles = {"管理员"})
    @PostMapping("/reindex")
    public Result<Map<String, Object>> reindex(
            @RequestParam(value = "type", required = false) String type,
            @RequestParam(value = "org", required = false) String org) throws IOException {
        // 1. type 可空（= 全部类型），故不能用 requireKnownType 直接挡空；只校验「填了就必须合法」
        if (type != null && !type.isBlank() && !EntityTypes.dictKeys().contains(type)) {
            throw new BusinessException(ApiCode.INVALID_ARGUMENT, "术语类型非法");
        }
        return Result.ok(dictionaryService.reindex(type, org));
    }

    /** 用项目自带的基础词典文件，把基础层恢复成最初的内容 */
    @RequireRole(roles = {"管理员"})
    @PostMapping("/reset-from-file")
    public Result<Map<String, Object>> resetBaseFromFile(
            @RequestParam(value = "type", required = false) String type) throws IOException {
        if (type != null && !type.isBlank() && !EntityTypes.dictKeys().contains(type)) {
            throw new BusinessException(ApiCode.INVALID_ARGUMENT, "术语类型非法");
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
        return Result.ok(out);
    }

    // ================================================================ 内部

    /** 从请求体里取一个字符串参数 */
    private static String str(Map<String, Object> body, String key) {
        Object v = body == null ? null : body.get(key);
        return v == null ? null : String.valueOf(v).trim();
    }

    /** 把请求体里的一条数据转成词条对象 */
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

    /** 把请求体里的一组数据转成一组词条 */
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
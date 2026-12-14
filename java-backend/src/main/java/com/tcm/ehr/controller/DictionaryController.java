package com.tcm.ehr.controller;

import com.tcm.ehr.common.api.ApiCode;
import com.tcm.ehr.common.auth.RequireRole;
import com.tcm.ehr.common.entity.EntityTypes;
import com.tcm.ehr.common.api.Result;
import com.tcm.ehr.common.api.BusinessException;
import com.tcm.ehr.common.api.ForbiddenException;
import com.tcm.ehr.common.infra.OperationLogger;
import com.tcm.ehr.common.infra.PageSizeGuard;
import com.tcm.ehr.common.web.RequestUtils;
import com.tcm.ehr.domain.po.DictArchiveVersion;
import com.tcm.ehr.domain.po.TermEntry;
import com.tcm.ehr.domain.vo.ImportResultVO;
import com.tcm.ehr.service.IDictArchiveService;
import com.tcm.ehr.service.IDictionaryService;
import com.tcm.ehr.service.IDictionaryTermStore;
import com.tcm.ehr.service.IDictionaryWriteService;
import lombok.RequiredArgsConstructor;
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
import com.tcm.ehr.service.IDictionaryLintService;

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
    private final IDictionaryLintService lintService;
    /** 写入编排：版本校验、冲突校验、批内自检、写后归档都在这一层 */
    private final IDictionaryWriteService writeService;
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
        return Result.ok(writeService.createTerm(type, org, toEntry(body), str(body, "expectedVersion")));
    }

    /** 修改词条：标准词和别名都能改 */
    @PutMapping("/terms/{standardTerm}")
    public Result<Map<String, Object>> updateTerm(
            @PathVariable("standardTerm") String oldTerm,
            @RequestBody Map<String, Object> body) throws IOException {
        String type = str(body, "type");
        requireKnownType(type);
        String org = requireDictWrite(str(body, "layer"), str(body, "orgId"));
        return Result.ok(writeService.updateTerm(type, org, oldTerm, toEntry(body),
                str(body, "expectedVersion")));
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
        return Result.ok(writeService.deleteTerm(type, org, standardTerm, expectedVersion));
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
        return Result.ok(writeService.batchTerms(type, org, toTerms(rows),
                str(body, "expectedVersion")));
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
        return Result.ok(writeService.importDict(type, base, org, file, expectedVersion));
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
        // 归档 + 覆盖 + 记账在后端服务里是一个事务（见 DictionaryWriteServiceImpl.rollbackTo）
        Map<String, Object> out = writeService.rollbackTo(type, org, versionNo);
        return Result.ok(
                Boolean.TRUE.equals(out.get("emptySnapshot"))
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
        // 逐类型的「归档 + 覆盖 + 记账」在后端服务里，每类一个独立事务
        return Result.ok(writeService.resetBaseFromFile(type));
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

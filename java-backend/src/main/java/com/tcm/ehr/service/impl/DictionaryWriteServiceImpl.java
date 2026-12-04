package com.tcm.ehr.service.impl;

import com.tcm.ehr.common.api.ApiCode;
import com.tcm.ehr.common.api.BusinessException;
import com.tcm.ehr.common.entity.EntityTypes;
import com.tcm.ehr.common.infra.OperationLogger;
import com.tcm.ehr.common.web.RequestUtils;
import com.tcm.ehr.domain.po.TermEntry;
import com.tcm.ehr.domain.vo.ImportResultVO;
import com.tcm.ehr.service.IDictArchiveService;
import com.tcm.ehr.service.IDictionaryFileService;
import com.tcm.ehr.service.IDictionaryService;
import com.tcm.ehr.service.IDictionaryWriteService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 词典写入编排的实现。词条怎么落库/落索引不在这里（在 {@link IDictionaryService}），
 * 这里只决定「一次写入按什么顺序做哪些事」。
 */
@Service
@RequiredArgsConstructor
public class DictionaryWriteServiceImpl implements IDictionaryWriteService {

    /** 归档来源：单条编辑与批量保存 */
    private static final String SOURCE_EDIT = "EDIT";
    /** 归档来源：回滚前先存一份，保证历史不断档 */
    private static final String SOURCE_PRE_ROLLBACK = "PRE-ROLLBACK";
    /** 归档来源：从内置文件重置基础层前先存一份 */
    private static final String SOURCE_FILE_RESET = "FILE-RESET";

    private final IDictionaryService dictionaryService;
    private final IDictArchiveService archiveService;
    private final IDictionaryFileService fileService;
    private final OperationLogger operationLogger;

    /**
     * 事务管理器（可选组装：单测直接 new 时为 null，退化成不开事务）。
     *
     * <p>为什么用注入而不是直接 {@code @Transactional} 包住逐类循环：
     * {@link #resetBaseFromFile} 的语义是「每类一个单元，失败的跳过继续」，
     * 整包一个事务会让某一类失败时把前面已完成的类型一起回滚掉。</p>
     */
    private PlatformTransactionManager txManager;

    @Autowired(required = false)
    public void setTxManager(PlatformTransactionManager txManager) {
        this.txManager = txManager;
    }

    // ================================================================ 单条维护

    @Override
    public Map<String, Object> createTerm(String type, String orgId, TermEntry entry,
                                          String expectedVersion) throws IOException {
        assertKnownType(type);
        if (entry.getStandardTerm() == null || entry.getStandardTerm().isBlank()) {
            throw new BusinessException(ApiCode.INVALID_ARGUMENT, "标准词不能为空");
        }
        guardVersion(type, orgId, expectedVersion);
        guardConflict(dictionaryService.findConflict(type, orgId, entry, null));
        String version = dictionaryService.createTerm(type, orgId, entry);
        return afterWrite("新增词条", type, orgId, version, "新增 " + entry.getStandardTerm());
    }

    @Override
    public Map<String, Object> updateTerm(String type, String orgId, String oldStandardTerm,
                                          TermEntry entry, String expectedVersion) throws IOException {
        assertKnownType(type);
        if (entry.getStandardTerm() == null || entry.getStandardTerm().isBlank()) {
            entry.setStandardTerm(oldStandardTerm);
        }
        guardVersion(type, orgId, expectedVersion);
        guardConflict(dictionaryService.findConflict(type, orgId, entry, oldStandardTerm));
        String version = dictionaryService.updateTerm(type, orgId, oldStandardTerm, entry);
        // 改名与改别名分开记，事后翻日志能一眼看出动的是哪个维度
        String detail = oldStandardTerm.equals(entry.getStandardTerm())
                ? "改别名 " + oldStandardTerm
                : "改名 " + oldStandardTerm + " → " + entry.getStandardTerm();
        return afterWrite("修改词条", type, orgId, version, detail);
    }

    @Override
    public Map<String, Object> deleteTerm(String type, String orgId, String standardTerm,
                                          String expectedVersion) throws IOException {
        assertKnownType(type);
        guardVersion(type, orgId, expectedVersion);
        String version = dictionaryService.deleteTerm(type, orgId, standardTerm);
        return afterWrite("删除词条", type, orgId, version, "删除 " + standardTerm);
    }

    @Override
    public Map<String, Object> batchTerms(String type, String orgId, List<TermEntry> entries,
                                          String expectedVersion) throws IOException {
        assertKnownType(type);
        if (entries == null || entries.isEmpty()) {
            throw new BusinessException(ApiCode.INVALID_ARGUMENT, "词表为空：至少保留 1 条");
        }
        // 1. 批内自检先跑：存进去才发现重复，用户还得再改一遍
        String badRows = selfCheck(entries);
        if (badRows != null) {
            throw new BusinessException(ApiCode.INVALID_ARGUMENT, badRows);
        }
        guardVersion(type, orgId, expectedVersion);
        // 2. 整层覆盖 + 重建索引（来源记 null = 正式快照）
        String version = dictionaryService.applyTerms(type, orgId, entries);
        return afterWrite("批量保存词表", type, orgId, version, "整层保存 " + entries.size() + " 条");
    }

    // ================================================================ 归档回滚

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> rollbackTo(String type, String orgId, int versionNo) throws IOException {
        assertKnownType(type);
        // 空列表 = 该版本归档时词典就是空的（合法，回滚它等于清空本层）；
        // null = 版本不存在，或快照已被限额清理 —— 两者必须分开报，别让用户以为回滚成功了
        List<TermEntry> snapshot = archiveService.readSnapshot(orgId, type, versionNo);
        if (snapshot == null) {
            throw new BusinessException(ApiCode.INVALID_ARGUMENT,
                    "该归档版本不存在，或其快照已被限额清理");
        }
        String operator = RequestUtils.currentUsername();
        // 1. 先归档「回滚前」的状态，回滚才不会让历史断档
        Integer preNo = archiveService.archive(orgId, type,
                dictionaryService.currentTerms(orgId, type), SOURCE_PRE_ROLLBACK, operator,
                "回滚前快照（目标 v" + versionNo + "）");
        // 2. 整层覆盖 + 重建索引（回滚是整份快照，走重建而不是单条增量）
        String version = dictionaryService.applyTerms(type, orgId, snapshot);

        boolean empty = snapshot.isEmpty();
        operationLogger.log("归档回滚", type + " v" + versionNo,
                "回滚前已归档为 v" + preNo + "，当前版本 " + version
                        + (empty ? "（该版本是空词典，本层被清空）" : ""));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", version);
        out.put("preRollbackArchive", preNo);
        out.put("count", snapshot.size());
        out.put("emptySnapshot", empty);
        return out;
    }

    // ================================================================ 从文件重置基础层

    @Override
    public Map<String, Object> resetBaseFromFile(String type) throws IOException {
        if (type != null && !type.isBlank()) {
            assertKnownType(type);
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
            // 3. 归档 + 覆盖 + 记账一个事务：写入失败时不留「已归档但没覆盖」的孤儿版本
            done.add(resetOneTypeInTx(t, fromFile, operator));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reset", done);
        out.put("skipped", skipped);
        return out;
    }

    /** 单个类型的重置，单独一个事务单元 */
    private Map<String, Object> resetOneTypeInTx(String type, List<TermEntry> fromFile,
                                                 String operator) throws IOException {
        if (txManager == null) {
            return resetOneType(type, fromFile, operator);
        }
        try {
            Map<String, Object> row = new TransactionTemplate(txManager).execute(status -> {
                try {
                    return resetOneType(type, fromFile, operator);
                } catch (IOException e) {
                    // TransactionTemplate 的回调不允许抛受检异常，包一层再在外层还原
                    throw new UncheckedIOException(e);
                }
            });
            return row == null ? Map.of() : row;
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    private Map<String, Object> resetOneType(String type, List<TermEntry> fromFile,
                                             String operator) throws IOException {
        // 1. 先把「重置前」的系统词典归档，重置才可回滚
        List<TermEntry> before = dictionaryService.currentTerms("", type);
        Integer preNo = archiveService.archive("", type, before, SOURCE_FILE_RESET, operator,
                "从词典文件重置前的快照（" + before.size() + " 条）");
        // 2. 整层覆盖 + 重建索引
        String version = dictionaryService.applyTerms(type, "", fromFile);
        operationLogger.log("词典文件重置", type + "(基础层)",
                "重置前已归档 v" + preNo + "，" + before.size() + " → " + fromFile.size() + " 条");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("type", type);
        row.put("before", before.size());
        row.put("after", fromFile.size());
        row.put("archiveVersion", preNo);
        row.put("version", version);
        return row;
    }

    // ================================================================ 文件导入

    @Override
    public ImportResultVO importDict(String type, boolean base, String orgId, MultipartFile file,
                                     String expectedVersion) throws IOException {
        assertKnownType(type);
        String org = base ? "" : orgId;
        // 1. 版本校验：导入允许不带版本号（老前端兼容），带了就必须是最新
        String current = dictionaryService.currentVersion(org, type);
        if (expectedVersion != null && !expectedVersion.isBlank()
                && current != null && !expectedVersion.trim().equals(current)) {
            throw new BusinessException(ApiCode.OPTIMISTIC_LOCK_CONFLICT,
                    "词典已被他人修改，请刷新后重试", HttpStatus.CONFLICT);
        }
        ImportResultVO vo = dictionaryService.importDictionary(type, file, org);
        // 2. ⚠️ 到这里导入已经提交。归档与审计只是随后的记账动作，失败不能把整个请求变成 500
        // —— 那会让用户以为导入没成，而实际已经生效（重试还会再合并一次）。
        IDictArchiveService.ArchiveOutcome outcome = archiveService.archiveQuietly(org, type,
                dictionaryService.currentTerms(org, type), null,
                RequestUtils.currentUsername(), "管理员直写导入");
        vo.setArchiveVersion(outcome.versionNo());
        vo.setArchiveWarning(outcome.warning());
        operationLogger.log("词典导入", type + (base ? "(基础层)" : ""),
                "成功" + vo.getImported() + "条，失败" + vo.getFailed() + "条，归档 "
                        + (outcome.versionNo() == null ? "失败" : "v" + outcome.versionNo()));
        return vo;
    }

    // ================================================================ 内部规则

    /** 类型校验：空表示不校验（部分入口允许空 = 全部类型） */
    private static void assertKnownType(String type) {
        if (type == null || type.isBlank()) {
            return;
        }
        if (!EntityTypes.dictKeys().contains(type)) {
            throw new BusinessException(ApiCode.INVALID_ARGUMENT, "术语类型非法");
        }
    }

    /**
     * 乐观锁校验，不通过直接抛 409。
     *
     * <p>版本号是整层的（不是词条级）：两个组长同时改不同的词也会有一个被拒，
     * 这是刻意选择 —— 两层整快照替换交错会悄悄丢改动。文案必须是「刷新后重试」。</p>
     */
    private void guardVersion(String type, String orgId, String expectedVersion) {
        String current = dictionaryService.currentVersion(orgId, type);
        if (current == null) {
            return;
        }
        if (expectedVersion == null || expectedVersion.isBlank()) {
            throw new BusinessException(ApiCode.OPTIMISTIC_LOCK_CONFLICT,
                    "缺少 expectedVersion（先取最新版本再提交）", HttpStatus.CONFLICT);
        }
        if (!expectedVersion.trim().equals(current)) {
            throw new BusinessException(ApiCode.OPTIMISTIC_LOCK_CONFLICT,
                    "词典已被他人修改，请刷新后重试", HttpStatus.CONFLICT);
        }
    }

    /** 把「错误码|提示文案」的冲突描述转成 409 异常；null 表示无冲突 */
    private static void guardConflict(String conflict) {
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

    @Override
    public String selfCheck(List<TermEntry> entries) {
        Set<String> stdSeen = new LinkedHashSet<>();
        Map<String, String> aliasOwner = new LinkedHashMap<>();
        for (TermEntry e : entries) {
            String std = e.getStandardTerm();
            if (std == null || std.isBlank()) {
                return "存在标准词为空的词条";
            }
            if (!stdSeen.add(std)) {
                return "标准词「" + std + "」在本份词表里重复";
            }
            if (e.getAliases() == null) {
                continue;
            }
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
        return null;
    }

    /**
     * 写入成功后统一收尾：存一份归档快照并记操作日志，合成给前端的版本视图。
     *
     * <p>归档用 quietly：写入已经提交，归档失败只回 warning，不把请求变成 500。</p>
     */
    private Map<String, Object> afterWrite(String action, String type, String orgId,
                                           String version, String detail) {
        IDictArchiveService.ArchiveOutcome outcome = archiveService.archiveQuietly(orgId, type,
                dictionaryService.currentTerms(orgId, type), SOURCE_EDIT,
                RequestUtils.currentUsername(), action);
        operationLogger.logOnObject(action, type, detail + "；归档 "
                + (outcome.versionNo() == null ? "失败" : "v" + outcome.versionNo()),
                "dictionary", detail);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", version);
        out.put("indexedVersion", version);
        out.put("archiveVersion", outcome.versionNo());
        out.put("archiveWarning", outcome.warning());
        out.put("orgId", orgId);
        return out;
    }
}

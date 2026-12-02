package com.tcm.ehr.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.tcm.ehr.common.utils.BatchInsert;
import com.tcm.ehr.service.IDictArchiveService;
import com.tcm.ehr.service.IDictionaryTermStore;
import com.tcm.ehr.domain.po.DictArchiveTerm;
import com.tcm.ehr.domain.po.DictArchiveVersion;
import com.tcm.ehr.domain.po.TermEntry;
import com.tcm.ehr.mapper.DictArchiveTermMapper;
import com.tcm.ehr.mapper.DictArchiveVersionMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.ibatis.session.SqlSessionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 基线归档（批次 17）。
 *
 * 每次「基线被改动」后（提案合并通过、或管理员直写导入）都存一份合并后的快照，
 * 供历史查看与回滚。
 *
 * 限额口径：每 {@code (org_id, type)} 最多保留最近 5 份快照；
 * 超限时只删最老的 dict_archive_term，dict_archive_version 元信息
 * 永久保留 —— 版本号连续性与「某次合并由谁做的」是审计链，删不得。
 * 被清理过快照的版本仍会出现在列表里（{@code snapshotPresent=false}），
 * 但不能再用于回滚。
 *
 * {@code org_id = ''} 是基础层，与各组织层独立计数：
 * 全局基础词库和各组织自有词库的归档历史互不干扰。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DictArchiveServiceImpl implements IDictArchiveService {

    /** 每组每 type 保留的归档快照份数 */
    public static final int MAX_SNAPSHOT_VERSIONS = 5;

    private final DictArchiveVersionMapper versionMapper;
    private final DictArchiveTermMapper termMapper;
    private final ObjectMapper objectMapper;

    /**
     * 当前层词条（用于判断「这一版就是现在用的」）。可选装配：单测直接 {@code new} 时为 null，
     * 列表退化为不带「当前」标记与差异列，其余行为不变。
     */
    private IDictionaryTermStore termStore;

    @Autowired(required = false)
    public void setTermStore(IDictionaryTermStore termStore) {
        this.termStore = termStore;
    }

    /**
     * 批写通道（P2-8）。可选装配：单测直接 {@code new} 时为 {@code null} → 退化为逐条写，
     * 语义与改造前一致，不改既有测试的构造调用。
     */
    private SqlSessionFactory sqlSessionFactory;

    @Autowired(required = false)
    public void setSqlSessionFactory(SqlSessionFactory sqlSessionFactory) {
        this.sqlSessionFactory = sqlSessionFactory;
    }

    /**
     * 事务管理器（可选装配：单测直接 new 时为 null，退化成无显式事务）。
     *
     * <p>为什么要显式事务：{@link #archive} 上的 {@code @Transactional} 在
     * {@link #archiveQuietly} 里是同一个 bean 的 {@code this} 调用，Spring 不代理，
     * 注解不生效 —— 中途失败会留下「元信息已插入、快照词条没插」的半截版本，
     * 版本号还照样递增。</p>
     */
    private PlatformTransactionManager txManager;

    @Autowired(required = false)
    public void setTxManager(PlatformTransactionManager txManager) {
        this.txManager = txManager;
    }

    /**
     * 生成一份归档版本：写入元信息 + 当前基线全量快照，并按 5 份限额清理最老的快照。
     *
     * 必须在基线写入完成之后调用：快照取的是「改动之后」的基线。
     *
     * @param orgId      组织；{@code ""} = 基础层
     * @param type       术语类型
     * @param entries    合并后的基线全量词条
     * @param proposalId 来源提案；管理员直写为 null
     * @param operator   合并人（审核通过的组长 / 直写的管理员）
     * @param comment    备注
     * @return 新建的归档版本号
     */
    @Transactional(rollbackFor = Exception.class)
    public Integer archive(String orgId, String type, List<TermEntry> entries,
                           String proposalId, String operator, String comment) {
        // 1. 空词典也要能归档：调用方可能拿到 null（该组织该类目一条词都没有的历史状态），
        // 若直接 entries.size()/for-each 就是空指针 —— 导入成功却报系统异常的另一种成因。
        if (entries == null) {
            entries = List.of();
        }
        String org = norm(orgId);
        int nextNo = nextVersionNo(org, type);

        DictArchiveVersion v = new DictArchiveVersion();
        v.setId(newId());
        v.setOrgId(org);
        v.setType(type);
        v.setVersionNo(nextNo);
        v.setProposalId(proposalId);
        v.setMergeTime(LocalDateTime.now().withNano(0));
        v.setMergeUserId(operator);
        v.setComment(comment);
        // 记下"归档那一刻有多少条"：0 条也是一份合法快照（新建组的常态），
        // 靠它把「空词典」与「快照被清理」区分开（见 DictArchiveVersion.archivedCount）
        v.setArchivedCount(entries.size());
        versionMapper.insert(v);

        List<DictArchiveTerm> batch = new ArrayList<>(entries.size());
        for (TermEntry e : entries) {
            DictArchiveTerm t = new DictArchiveTerm();
            t.setId(newId());
            t.setVersionId(v.getId());
            t.setStandardTerm(e.getStandardTerm());
            t.setAliases(writeJson(e.getAliases()));
            batch.add(t);
        }
        // 2. P2-8：整份快照攒批插入，不再逐条 insert（疾病类上千条 = 上千次往返）
        BatchInsert.insert(sqlSessionFactory, DictArchiveTermMapper.class, termMapper, batch);

        pruneSnapshots(org, type);
        log.info("[词典归档] org='{}' type={} 生成版本 v{}（{} 条），保留快照上限 {}",
                org, type, nextNo, entries.size(), MAX_SNAPSHOT_VERSIONS);
        return nextNo;
    }

    @Override
    public ArchiveOutcome archiveQuietly(String orgId, String type, List<TermEntry> entries,
                                         String proposalId, String operator, String comment) {
        try {
            Integer no;
            if (txManager == null) {
                no = archive(orgId, type, entries, proposalId, operator, comment);
            } else {
                // 显式事务包住「元信息 + 快照 + 裁剪」三件事，避免半截版本；
                // 不能用 this.archive() 上的 @Transactional —— 同类调用不走代理，注解不生效
                no = new TransactionTemplate(txManager)
                        .execute(status -> archive(orgId, type, entries, proposalId, operator, comment));
            }
            return ArchiveOutcome.ok(no);
        } catch (Exception e) {
            // 1. 完整栈入日志：这条路径此前只回一个追踪码，排障时拿不到栈
            log.error("[词典] {} (org={}) 导入已成功，但归档版本生成失败：{}",
                    type, orgId, e.getMessage(), e);
            return ArchiveOutcome.failed("导入已成功，但归档版本生成失败：" + e.getMessage());
        }
    }

    /**
     * 归档列表（版本倒序），含「快照是否还在」与词条数。
     *
     * @param orgId 组织；{@code ""} = 基础层
     * @param type  术语类型
     * @return 版本列表（不含已清理快照的内容，但元信息齐全）
     */
    public List<DictArchiveVersion> list(String orgId, String type) {
        String org = norm(orgId);
        List<DictArchiveVersion> rows = versionMapper.selectList(
                new QueryWrapper<DictArchiveVersion>()
                        .eq("org_id", org).eq("type", type)
                        .orderByDesc("version_no"));
        // 1. P2-7：快照条数一次 GROUP BY 取回，不再在循环里逐条 selectCount
        // （本方法对版本数没有上界，逐条查是「版本数」次往返）
        Map<String, Integer> countByVersion = snapshotCounts(
                rows.stream().map(DictArchiveVersion::getId).toList());
        // 2. 每版快照的词条键集合 + 该层当前内容，用于「当前」标记与「相对当前」差异
        Map<Integer, Set<String>> setsByNo = new HashMap<>(rows.size());
        for (DictArchiveVersion v : rows) {
            int n = countByVersion.getOrDefault(v.getId(), 0);
            v.setTermCount(n);
            // 0 行有两种含义：当时就是空词典（合法，可回滚成空），或快照被限额清理了（不可回滚）。
            // archivedCount 就是为此记的：0 行 + 归档时 0 条 = 空快照；0 行 + 归档时有 N 条 = 已清理。
            Integer archived = v.getArchivedCount();
            v.setSnapshotPresent(archived == null ? n > 0 : (n > 0 || archived == 0));
            // 层由 org_id 反推：空串＝基础层（见 DictArchiveVersion.orgId 的注释）
            v.setLayer(org.isEmpty() ? "base" : "org");
            if (Boolean.TRUE.equals(v.getSnapshotPresent())) {
                setsByNo.put(v.getVersionNo(), snapshotKeySet(v.getId()));
            }
        }
        // 3. 「当前」= 快照内容与该层此刻完全一致；差异 = 回滚到它会「新增 / 删除」多少条。
        //    内容比较按「标准词 + 排序后的别名」做集合比，与顺序无关；
        //    快照被清理的版本两者都算不出来，留 null 让前端显示「—」。
        Set<String> currentKeys = termStore == null ? null : termKeys(termStore.read(org, type));
        // 同一层里可能有多版内容完全相同（同一份词典连续存两次、或「回滚前快照」恰好等于当前）。
        // 2026-12-02：只在**最新**的那一版上标「当前」，否则演示时一屏出现两个「当前」，
        // 反而分不清哪个是此刻生效的那份；其余同内容的版本靠「相对当前 = 与当前一致」说明。
        boolean currentMarked = false;
        for (DictArchiveVersion v : rows) {
            Set<String> mine = setsByNo.get(v.getVersionNo());
            if (mine != null && currentKeys != null) {
                boolean same = currentKeys.equals(mine);
                v.setCurrent(same && !currentMarked);
                if (same) {
                    currentMarked = true;
                }
                // mine - current = 回滚会补回来的词；current - mine = 回滚会删掉的词
                v.setAddedCount(diffCount(mine, currentKeys));
                v.setRemovedCount(diffCount(currentKeys, mine));
            }
        }
        return rows;
    }

    /** 某版快照的词条键集合（按 version_id 直接查，避免逐版再查一次元信息） */
    private Set<String> snapshotKeySet(String versionId) {
        List<DictArchiveTerm> rows = termMapper.selectList(new QueryWrapper<DictArchiveTerm>()
                .eq("version_id", versionId));
        Set<String> out = new HashSet<>(rows.size() * 2);
        for (DictArchiveTerm t : rows) {
            out.add(termKey(t.getStandardTerm(), readJson(t.getAliases())));
        }
        return out;
    }

    /** 词条键：标准词 + 排序后的别名（别名顺序不同不算差异） */
    private static String termKey(String standardTerm, List<String> aliases) {
        List<String> sorted = aliases == null ? List.of() : new ArrayList<>(aliases);
        sorted.sort(String::compareTo);
        return (standardTerm == null ? "" : standardTerm) + "|" + String.join("\u0001", sorted);
    }

    private static Set<String> termKeys(List<TermEntry> entries) {
        Set<String> out = new HashSet<>(entries.size() * 2);
        for (TermEntry e : entries) {
            out.add(termKey(e.getStandardTerm(), e.getAliases()));
        }
        return out;
    }

    private static int diffCount(Set<String> a, Set<String> b) {
        int n = 0;
        for (String s : a) {
            if (!b.contains(s)) {
                n++;
            }
        }
        return n;
    }

    /**
     * 多个归档版本的快照行数（P2-7）：一次 {@code GROUP BY version_id} 取回，替代循环内
     * 逐条 selectCount。
     *
     * 结果里没有的版本 = 快照 0 行（已被 5 份限额清理），调用方按 0 处理，
     * 与逐条查时「{@code snapshotPresent=false}」一致。
     */
    private Map<String, Integer> snapshotCounts(List<String> versionIds) {
        if (versionIds.isEmpty()) {
            return Map.of();
        }
        List<Map<String, Object>> rows = termMapper.selectMaps(new QueryWrapper<DictArchiveTerm>()
                .select("version_id", "COUNT(*) AS cnt")
                .in("version_id", versionIds)
                .groupBy("version_id"));
        Map<String, Integer> out = new HashMap<>(rows.size());
        for (Map<String, Object> r : rows) {
            Object id = r.get("version_id");
            Object cnt = r.get("cnt");
            if (id != null) {
                out.put(id.toString(), cnt == null ? 0 : ((Number) cnt).intValue());
            }
        }
        return out;
    }

    /**
     * 读某归档版本的快照词条。
     *
     * <p>三种结果必须分开（2026-12-02）：
     * <ul>
     *   <li>版本不存在 → {@code null}</li>
     *   <li>版本存在、但快照已被限额清理（归档时有词、现在 0 行）→ {@code null}</li>
     *   <li>版本存在、归档时本来就是空词典（0 行且 archivedCount=0）→ <b>空列表</b>，
     *       调用方应照常回滚 —— 这正是「新建组第一次导入前」的常态，
     *       原来把它一并当 null，等于永远撤不回空词典。</li>
     * </ul>
     *
     * @param orgId     组织
     * @param type      术语类型
     * @param versionNo 版本号
     * @return 快照词条（可能为空列表）；不存在或已清理返回 null
     */
    public List<TermEntry> readSnapshot(String orgId, String type, int versionNo) {
        String org = norm(orgId);
        DictArchiveVersion v = findVersion(org, type, versionNo);
        if (v == null) {
            return null;
        }
        List<DictArchiveTerm> rows = termMapper.selectList(new QueryWrapper<DictArchiveTerm>()
                .eq("version_id", v.getId()));
        if (rows.isEmpty()) {
            Integer archived = v.getArchivedCount();
            // 归档时就是 0 条 → 空词典快照，返回空列表让调用方走"回滚成空"
            return archived != null && archived == 0 ? new ArrayList<>() : null;
        }
        List<TermEntry> out = new ArrayList<>(rows.size());
        for (DictArchiveTerm t : rows) {
            TermEntry e = new TermEntry();
            e.setStandardTerm(t.getStandardTerm());
            e.setAliases(readJson(t.getAliases()));
            out.add(e);
        }
        return out;
    }

    /** 取某版本元信息；不存在返回 null */
    public DictArchiveVersion findVersion(String orgId, String type, int versionNo) {
        return versionMapper.selectOne(new QueryWrapper<DictArchiveVersion>()
                .eq("org_id", norm(orgId)).eq("type", type).eq("version_no", versionNo)
                .last("LIMIT 1"));
    }

    /**
     * 最新一条归档版本（页头「版本 vN」用）：只取元信息，不读快照、不算差异，
     * 因此可以挂在每次词条查询上（比 {@link #list} 轻得多 —— 后者要顺带算
     * 快照是否还在、与当前内容差几条）。
     */
    @Override
    public DictArchiveVersion latest(String orgId, String type) {
        return versionMapper.selectOne(new QueryWrapper<DictArchiveVersion>()
                .eq("org_id", norm(orgId)).eq("type", type)
                .orderByDesc("version_no").last("LIMIT 1"));
    }

    /**
     * 下一个版本号 = MAX(version_no) + 1；该 {@code (org_id, type)} 还没有归档时为 1。
     *
     * 聚合列必须别名成 version_no：结果集列名要能与实体属性对上
     * （下划线转驼峰只认 version_no → versionNo）。换成对不上的别名，
     * 映射后 {@code getVersionNo()} 恒为 null，每次归档都算出 1 ——
     * 第二次同类型归档必然撞 {@code uk_org_type_no (org_id, type, version_no)}。
     *
     * 该组没有记录时 MySQL 仍返回一行 {@code MAX = NULL}，映射出来是 null 元素，
     * 所以「列表为空」与「元素为 null」都要判。
     */
    private int nextVersionNo(String org, String type) {
        List<DictArchiveVersion> rows = versionMapper.selectList(
                new QueryWrapper<DictArchiveVersion>()
                        .select("MAX(version_no) AS version_no")
                        .eq("org_id", org).eq("type", type));
        if (rows.isEmpty() || rows.get(0) == null || rows.get(0).getVersionNo() == null) {
            return 1;
        }
        return rows.get(0).getVersionNo() + 1;
    }

    /** 单条编辑 / 草稿迁移的快照限额（与正式快照分开计，见 pruneSnapshots） */
    private static final int MAX_EDIT_SNAPSHOT_VERSIONS = 10;

    /**
     * 按来源分组限额清理最老的快照；元信息一律保留。
     *
     * 为什么要分桶（2026-11-18 精简方案）：改造后组长可以单条改词，改一次就留一份快照。
     * 若仍按"总共 5 份"清，几个人改七八次就会把**最近一次正式导入前的快照**挤掉，
     * 而回滚真正需要回的是导入那一版。
     *
     * 桶口径：正式类（导入 / 旧提案合并 / 回滚前快照）5 份，单条编辑 10 份，草稿迁移 10 份。
     * 做法：把窗口外的版本 id 查出来，只删它们的 dict_archive_term。
     * 刻意不删 dict_archive_version —— 删了版本号就会断档，审计链失效。
     */
    private void pruneSnapshots(String org, String type) {
        List<DictArchiveVersion> all = versionMapper.selectList(
                new QueryWrapper<DictArchiveVersion>()
                        .select("id", "version_no", "proposal_id")
                        .eq("org_id", org).eq("type", type)
                        .orderByDesc("version_no"));
        if (all.isEmpty()) {
            return;
        }
        // 1. 按来源分桶（all 已按 version_no 倒序，桶内天然也是倒序）
        Map<String, List<DictArchiveVersion>> buckets = new LinkedHashMap<>();
        for (DictArchiveVersion v : all) {
            buckets.computeIfAbsent(sourceKey(v.getProposalId()), k -> new ArrayList<>()).add(v);
        }
        List<String> staleIds = new ArrayList<>();
        for (Map.Entry<String, List<DictArchiveVersion>> e : buckets.entrySet()) {
            int limit = limitOf(e.getKey());
            List<DictArchiveVersion> bucket = e.getValue();
            for (int i = limit; i < bucket.size(); i++) {
                staleIds.add(bucket.get(i).getId());
            }
        }
        if (staleIds.isEmpty()) {
            return;
        }
        int deleted = termMapper.delete(new QueryWrapper<DictArchiveTerm>()
                .in("version_id", staleIds));
        log.info("[词典归档] org='{}' type={} 超出分组限额（正式 {} / 编辑 {} / 草稿 {}），"
                        + "已清理 {} 条最老快照（元信息保留）",
                org, type, MAX_SNAPSHOT_VERSIONS, MAX_EDIT_SNAPSHOT_VERSIONS,
                MAX_EDIT_SNAPSHOT_VERSIONS, deleted);
    }

    /** 快照来源分桶键：EDIT / DRAFT-MIGRATE 各自成桶，其余（含旧提案 id、回滚前）都算正式 */
    private static String sourceKey(String proposalId) {
        if (proposalId == null) {
            return "FORMAL";
        }
        String p = proposalId.trim();
        if ("EDIT".equals(p) || "DRAFT-MIGRATE".equals(p)) {
            return p;
        }
        return "FORMAL";
    }

    private static int limitOf(String key) {
        return switch (key) {
            case "EDIT", "DRAFT-MIGRATE" -> MAX_EDIT_SNAPSHOT_VERSIONS;
            default -> MAX_SNAPSHOT_VERSIONS;
        };
    }

    private String norm(String orgId) {
        return orgId == null ? "" : orgId;
    }

    private String newId() {
        return java.util.UUID.randomUUID().toString();
    }

    private String writeJson(List<String> list) {
        try {
            return objectMapper.writeValueAsString(list == null ? List.of() : list);
        } catch (Exception e) {
            return "[]";
        }
    }

    private List<String> readJson(String json) {
        if (json == null || json.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return objectMapper.readValue(json,
                    objectMapper.getTypeFactory().constructCollectionType(List.class, String.class));
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }
}

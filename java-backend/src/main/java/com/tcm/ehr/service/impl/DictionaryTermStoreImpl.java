package com.tcm.ehr.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.tcm.ehr.service.IDictionaryTermStore;
import com.tcm.ehr.common.entity.EntityTypes;
import com.tcm.ehr.common.infra.BatchInsert;
import com.tcm.ehr.domain.po.DictionaryTerm;
import com.tcm.ehr.domain.po.DictionaryVersion;
import com.tcm.ehr.domain.po.TermEntry;
import com.tcm.ehr.mapper.DictionaryTermMapper;
import com.tcm.ehr.mapper.DictionaryVersionMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.ibatis.session.SqlSessionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.TreeSet;

        /**
         * 组织级词典存储：词条落 dictionary_terms，版本对账落 dictionary_versions，
         * 导入前存档落 dictionary_backups。
         *
         * 组织维度语义：orgId 为空串 {@code ""} = 基础层（全组织共享）。
         * 某组织没有自有词条时读到基础层，而不是读到空 —— 空会让归一把该组织的所有术语
         * 判成「词典里没有」，分数全塌。
         *
         * 为什么版本号入表：ES 的 _meta.version 是索引级的，分不清组织。
         * 灌完 ES 只更新 dictionary_versions.indexed_version，没灌成功就不动它 ——
         * 这样「DB 已改、ES 没跟上」在启动对账时能被真实地看见，而不是被一个索引级标记掩盖。
         */
@Slf4j
@Service
@RequiredArgsConstructor
public class DictionaryTermStoreImpl implements IDictionaryTermStore {

    private final DictionaryTermMapper termMapper;
    private final DictionaryVersionMapper versionMapper;
    /**
     * 词条读取缓存：键 {@code org|type@版本}，版本用 dictionary_versions.version（内容哈希）。
     *
     * 版本进键 ⇒ 内容一变就是另一把键，旧条目由 Caffeine 按容量淘汰；
     * 全仓本地缓存只剩 Caffeine 一个实现（原 VersionedCache 已删除）。
     */
    private final Cache<String, List<TermEntry>> termsCache = Caffeine.newBuilder()
            .maximumSize(64)
            .build();
    /**
     * 召回索引缓存（ / S1）：键 {@code org|type|scope@版本}，
     * 版本 = 「本组织内容哈希 + 基础层内容哈希」。
     *
     * 与 termsCache 同一套版本号，因此失效走的是同一条通道（写路径主动失效 +
     * 版本进键），没有新增任何失效机制。基础层变更会改变版本串的前半段，
     * 于是所有组织的索引一并自然失效。
     */
    private final Cache<String, RecallIndex> recallIndexCache = Caffeine.newBuilder()
            .maximumSize(64)
            .build();
    private final ObjectMapper objectMapper;

    /**
     * 批写通道。可选组装：单测直接 {@code new} 时为 {@code null} → 退化为逐条写，
     * 写入结果与逐条写一致，不改既有测试的构造调用。
     */
    private SqlSessionFactory sqlSessionFactory;

    /** 注入 SqlSessionFactory */
    @Autowired(required = false)
    public void setSqlSessionFactory(SqlSessionFactory sqlSessionFactory) {
        this.sqlSessionFactory = sqlSessionFactory;
    }

    /**
     * 版本号缓存：键 {@code org|type}，TTL 5 秒 + 写路径主动失效。
     *
     * 为什么值得缓存：read 每次都要查一次 dictionary_versions 才知道词条缓存是否
     * 失效，而 readEffective 要读两层 ⇒ 一次读就是 2 次版本查询；NLP 归一按记录反复
     * 调它，同一份版本号被查了成百上千次 —— 这正是 12a 说的「每条查 4 次词典元数据」。
     *
     * 不脏读的做法：① 写路径（{@link #replace} 与 saveVersion）主动失效 ⇒
     * 本实例内的改动立即生效；② 仍留 5 秒 TTL，覆盖「别的实例改了词表」的情况 ——
     * 跨实例最多迟 5 秒。词表改动不是高频操作，5 秒的可感延迟远小于「每条记录查一次库」的代价。
     */
    private static final long VERSION_CACHE_TTL_MS = 5_000L;

    /**
     * 版本号缓存：Caffeine 的 {@code expireAfterWrite(5s)}，不再手写「写入时刻 + 过期判断」。
     *
     * 值用 {@link Optional} 包一层：Caffeine 不接受 null，而「该层还没有版本行」是稳定事实、
     * 同样值得缓存（见 {@link #cachedVersion}）。
     */
    private final Cache<String, Optional<DictionaryVersion>> versionCache = Caffeine.newBuilder()
            .expireAfterWrite(VERSION_CACHE_TTL_MS, TimeUnit.MILLISECONDS)
            .build();

    /** 读某组织生效的词条：有自有词条读自己的，否则回退基础层。 */
    public List<TermEntry> readEffective(String orgId, String type) {
        List<TermEntry> base = isBase(orgId) ? List.of() : read(BASE_ORG, type);
        List<TermEntry> own = read(orgId, type);
        if (base.isEmpty()) {
            return own;
        }
        if (own.isEmpty()) {
            return base;
        }
        // 1. 基础层 + 本组织：同一标准词以本组织为准（组织层是叠加，不是替换）。
        // 必须与 ES 侧的 org_id IN ('', 本组织) 同一约定 —— 「有自有层就不回落」
        // 会让词典页、报告与归一实际用到的不是同一份数据
        Map<String, TermEntry> merged = new LinkedHashMap<>();
        for (TermEntry e : base) {
            merged.put(termKey(e), e);
        }
        for (TermEntry e : own) {
            merged.put(termKey(e), e);
        }
        return new ArrayList<>(merged.values());
    }

    /** 合并用的键：标准词（null / 空白归一为「无标准词」） */
    private static String termKey(TermEntry e) {
        return e.getStandardTerm() == null ? "" : e.getStandardTerm().trim();
    }

    /** 一次读回某组织「基础层 ∪ 本组织」生效的全部词条，按 type 分组（消除报告/看板的 N+1）。 */
    @Override
    public Map<String, List<TermEntry>> readEffectiveAll(String orgId) {
        String org = norm(orgId);
        Set<String> orgs = org.isEmpty()
                ? Set.of(BASE_ORG)
                : Set.of(BASE_ORG, org);
        Map<String, List<TermEntry>> base = new HashMap<>();
        Map<String, List<TermEntry>> own = new HashMap<>();
        for (DictionaryTerm r : termMapper.selectList(new QueryWrapper<DictionaryTerm>()
                .in("org_id", orgs))) {
            Map<String, List<TermEntry>> bucket = norm(r.getOrgId()).isEmpty() ? base : own;
            bucket.computeIfAbsent(r.getType(), k -> new ArrayList<>()).add(toEntry(r));
        }
        Map<String, List<TermEntry>> out = new HashMap<>();
        Set<String> types = new LinkedHashSet<>();
        types.addAll(base.keySet());
        types.addAll(own.keySet());
        for (String type : types) {
            List<TermEntry> b = base.getOrDefault(type, List.of());
            List<TermEntry> o = own.getOrDefault(type, List.of());
            if (b.isEmpty()) {
                out.put(type, new ArrayList<>(o));
            } else if (o.isEmpty()) {
                out.put(type, new ArrayList<>(b));
            } else {
                // 1. 与 readEffective 同一合并约定：基础层先入，本组织同标准词覆盖
                Map<String, TermEntry> merged = new LinkedHashMap<>();
                for (TermEntry e : b) {
                    merged.put(termKey(e), e);
                }
                for (TermEntry e : o) {
                    merged.put(termKey(e), e);
                }
                out.put(type, new ArrayList<>(merged.values()));
            }
        }
        return out;
    }

    /** 取召回索引（ / S1）：生效词条表 + 它的字符倒排表，一次装载、同源返回。 */
    @Override
    public RecallIndex recallIndex(String orgId, String type) {
        return recallIndex(orgId, type, SCOPE_EFFECTIVE);
    }

    /** 按作用域取召回索引（：词典页搜索复用同一份倒排表）。 */
    @Override
    public RecallIndex recallIndex(String orgId, String type, String scope) {
        String org = norm(orgId);
        String version = layerVersion(org, type) + "+" + layerVersion(BASE_ORG, type);
        return recallIndexCache.get(org + "|" + type + "|" + scopeKey(scope) + "@" + version,
                k -> buildRecallIndex(entriesOfScope(orgId, type, scope)));
    }

    /** 作用域归一：只认 base / org，其余（含 null、空白、写错的值）一律按生效约定 */
    private static String scopeKey(String scope) {
        String s = scope == null ? "" : scope.trim();
        if (SCOPE_BASE.equals(s) || SCOPE_ORG.equals(s)) {
            return s;
        }
        return SCOPE_EFFECTIVE;
    }

    /** 作用域 → 词条表；与 {@link #read} / {@link #readEffective} 同约定（两者都走缓存） */
    private List<TermEntry> entriesOfScope(String orgId, String type, String scope) {
        String key = scopeKey(scope);
        if (SCOPE_BASE.equals(key)) {
            return read(BASE_ORG, type);
        }
        if (SCOPE_ORG.equals(key)) {
            return read(orgId, type);
        }
        return readEffective(orgId, type);
    }

    /** 某一层某类型的内容版本；没有版本行时给空串（与 {@link #read} 的约定一致） */
    private String layerVersion(String org, String type) {
        DictionaryVersion v = cachedVersion(org, type);
        return v == null || v.getVersion() == null ? "" : v.getVersion();
    }

    /**
     * 由词条表建字符倒排索引。
     *
     * 登记范围是「标准词 + 各别名」—— 与 overlap 的比对范围一致（一个词条的多串取最大），
     * 少登记任何一串都会让本该入选的词条漏掉。空串 / null 不登记（它们与任何原文的交集都是 0）。
     *
     * 每个串的编号按「词条序 → 串序」递增分配，因此各字符的倒排表天然按下标升序，
     * 调用方可以直接顺序扫描。
     *
     * 包级可见是为了让「索引与全表扫描召回结果一致」这条性质能被同步测试直接钉住。
     */
    static RecallIndex buildRecallIndex(List<TermEntry> entries) {
        // 1. 逐词条登记它参与比对的串，并记下「串 → 词条」的归属
        List<Integer> stringOwner = new ArrayList<>();
        Map<Character, List<Integer>> postingLists = new HashMap<>();
        for (int e = 0; e < entries.size(); e++) {
            TermEntry entry = entries.get(e);
            List<String> texts = new ArrayList<>(1 + (entry.getAliases() == null ? 0 : entry.getAliases().size()));
            if (entry.getStandardTerm() != null) {
                texts.add(entry.getStandardTerm());
            }
            if (entry.getAliases() != null) {
                texts.addAll(entry.getAliases());
            }
            for (String s : texts) {
                if (s == null || s.isEmpty()) {
                    continue;
                }
                int sid = stringOwner.size();
                stringOwner.add(e);
                for (int i = 0; i < s.length(); i++) {
                    postingLists.computeIfAbsent(s.charAt(i), k -> new ArrayList<>()).add(sid);
                }
            }
        }
        // 2. 倒排表定长化：ArrayList 装箱的代价在「每次召回都要遍历」面前不值得留
        Map<Character, int[]> postings = new HashMap<>(postingLists.size() * 2);
        postingLists.forEach((c, ids) -> {
            int[] arr = new int[ids.size()];
            for (int i = 0; i < arr.length; i++) {
                arr[i] = ids.get(i);
            }
            postings.put(c, arr);
        });
        int[] owners = new int[stringOwner.size()];
        for (int i = 0; i < owners.length; i++) {
            owners[i] = stringOwner.get(i);
        }
        return new RecallIndex(List.copyOf(entries), owners, postings);
    }

    /** 读某一层（不回落）的原始词条。 */
    public List<TermEntry> read(String orgId, String type) {
        String org = norm(orgId);
        // 1. 版本取 dictionary_versions.version —— 它是「内容哈希」，内容一变版本必变，
        // 比时间戳可靠（不存在同秒撞版本的问题）；写入侧 replace 还会主动失效一次后备。
        DictionaryVersion v = cachedVersion(org, type);
        String version = v == null || v.getVersion() == null ? "" : v.getVersion();
        return termsCache.get(org + "|" + type + "@" + version, k -> loadTerms(org, type));
    }

    /** 取版本号，带 5 秒 TTL 的缓存。 */
    private DictionaryVersion cachedVersion(String org, String type) {
        String key = org + "|" + type;
        return versionCache.get(key, k -> Optional.ofNullable(findVersion(org, type))).orElse(null);
    }

    /** 提交后让两层缓存失效。 */
    private void invalidateCachesAfterCommit(String org, String type) {
        Runnable invalidate = () -> {
            // 1. 主动失效：内容哈希相同（同一份内容重灌）时版本不变，但库里的行 ID 已经换了一批，
            // 缓存里那份 list 仍是可用的等价内容 —— 这里失效是为了让「重灌后立刻读」拿到新行。
            // 键现在带 @版本 后缀，故按前缀清掉该层该类型的全部版本条目。
            termsCache.asMap().keySet().removeIf(k -> k.startsWith(org + "|" + type + "@"));
            // 2. 召回索引同源失效：它缓存的正是由 termsCache 那份词条建出来的倒排表，
            // 只失效词条不失效索引，会让「重灌后立刻召回」用着旧表去索引新词条。
            // 索引键还多一档作用域（org|type|scope@版本），前缀到 type 即可覆盖三个作用域。
            recallIndexCache.asMap().keySet().removeIf(k -> k.startsWith(org + "|" + type + "|"));
            // 3. 版本缓存同样要失效：否则重灌后紧接着的读会拿旧版本号
            invalidateVersionCache(org, type);
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    invalidate.run();
                }
            });
        } else {
            invalidate.run();
        }
    }

    /** 让版本缓存失效（写路径必须调用，否则会读到旧版本号） */
    private void invalidateVersionCache(String org, String type) {
        versionCache.invalidate(org + "|" + type);
    }

    /** 真正查库装载某层词条。 */
    private List<TermEntry> loadTerms(String org, String type) {
        List<DictionaryTerm> rows = termMapper.selectList(new QueryWrapper<DictionaryTerm>()
                .eq("org_id", org)
                .eq("type", type));
        List<TermEntry> list = new ArrayList<>(rows.size());
        for (DictionaryTerm r : rows) {
            list.add(toEntry(r));
        }
        return list;
    }

    /** 覆盖写入某组织的整类词条，并更新内容版本。 */
    @Transactional(rollbackFor = Exception.class)
    public String replace(String orgId, String type, List<TermEntry> entries) {
        String org = norm(orgId);
        // 1. 先删该层全部词条，再按新内容重灌（uk_org_type_term 兜并发重复）
        termMapper.delete(new QueryWrapper<DictionaryTerm>()
                .eq("org_id", org)
                .eq("type", type));
        List<DictionaryTerm> batch = new ArrayList<>(entries.size());
        for (TermEntry e : entries) {
            DictionaryTerm row = new DictionaryTerm();
            row.setId(UUID.randomUUID().toString());
            row.setOrgId(org);
            row.setType(type);
            row.setStandardTerm(e.getStandardTerm());
            row.setAliases(writeJson(e.getAliases()));
            batch.add(row);
        }
        // 2. 整层词条攒批插入，不再逐条 insert（疾病类上千条 = 上千次往返）。
        // 主键仍是上面显式生成的 UUID（IdType.INPUT），唯一键 uk_org_type_term 的冲突
        // 照常抛出、由本方法的 @Transactional 整体回滚 —— 与逐条写时同一原子性。
        BatchInsert.insert(sqlSessionFactory, DictionaryTermMapper.class, termMapper, batch);
        // 3. 内容版本：按标准词排序后取哈希 —— 与插入顺序无关，避免「同一份内容
        // 因导入顺序不同算出两个版本」而白白触发一次 ES 全量重建
        String version = contentVersion(entries);
        upsertVersion(org, type, version);
        // 4. 失效推迟到提交后：在事务里提前失效，别的线程可能在词条行尚未提交时
        // 就按旧版本回填缓存，随后一直读到旧内容；提交后再失效才能保证「提交即可见」。
        invalidateCachesAfterCommit(org, type);
        return version;
    }

    /** 记录「已灌入 ES」的版本。 */
    public void markIndexed(String orgId, String type, String indexedVersion) {
        String org = norm(orgId);
        DictionaryVersion v = findVersion(org, type);
        if (v == null) {
            v = new DictionaryVersion();
            v.setOrgId(org);
            v.setType(type);
            v.setVersion(indexedVersion);
        } else {
            // 1. 统一修正：老分支只在 v != null 时写 indexed_version、不写 version，
            // 一旦「哈希公式变更 + 强制重建」就会 version≠indexed 常驻、每次启动重建。
            // 这里让 version 一并追平 —— 重建内容就该是当前版本，写同值无副作用。
            v.setVersion(indexedVersion);
        }
        v.setIndexedVersion(indexedVersion);
        v.setIndexedAt(LocalDateTime.now());
        saveVersion(v);
    }

    /** 读版本行；不存在返回 null */
    public DictionaryVersion findVersion(String orgId, String type) {
        String org = norm(orgId);
        return versionMapper.selectOne(new QueryWrapper<DictionaryVersion>()
                .eq("org_id", org)
                .eq("type", type));
    }

    /** 词典里出现过的全部组织号（含基础层空串），按字典序稳定输出。 */
    public List<String> listOrgs() {
        TreeSet<String> set = new TreeSet<>();
        for (DictionaryTerm t : termMapper.selectList(
                new QueryWrapper<DictionaryTerm>().select("DISTINCT org_id"))) {
            set.add(t.getOrgId() == null ? BASE_ORG : t.getOrgId());
        }
        for (DictionaryVersion v : versionMapper.selectList(
                new QueryWrapper<DictionaryVersion>().select("DISTINCT org_id"))) {
            set.add(v.getOrgId() == null ? BASE_ORG : v.getOrgId());
        }
        return new ArrayList<>(set);
    }

    /** 该层是否「已同步到 ES」：有版本行且 indexedVersion 追上 version。 */
    public boolean isSynced(String orgId, String type) {
        DictionaryVersion v = findVersion(orgId, type);
        if (v == null || v.getVersion() == null || v.getIndexedVersion() == null) {
            return false;
        }
        if (!v.getVersion().equals(v.getIndexedVersion())) {
            return false;
        }
        if (isBase(orgId)) {
            return true;
        }
        // 1. 该组织有自定义词条时不必看基础层（没回落到它）
        if (!read(orgId, type).isEmpty()) {
            return true;
        }
        DictionaryVersion base = findVersion(BASE_ORG, type);
        return base != null && base.getVersion() != null
                && base.getVersion().equals(base.getIndexedVersion());
    }

    /** 内容版本：标准词排序后取 SHA-256 前 32 位。 */
    public String contentVersion(List<TermEntry> entries) {
        // 1. 哈希输入必须覆盖「归一判定真正用到的字段」：只哈希标准词的话，
        // 只改别名不会换版本 —— 启动对账判「已同步」，归一继续用旧别名
        List<String> keys = new ArrayList<>(entries.size());
        for (TermEntry e : entries) {
            String std = e.getStandardTerm() == null ? "" : e.getStandardTerm().trim();
            String aliases = e.getAliases() == null ? "" : String.join(",", e.getAliases());
            keys.add(std + "\u0002" + aliases);
        }
        keys.sort(String::compareTo);
        String joined = String.join("\u0001", keys);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(joined.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 16; i++) {
                sb.append(String.format("%02x", digest[i]));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            // 2. SHA-256 不可用不该发生；退化成内容长度+首词，至少不抛异常中断启动
            return "len" + keys.size() + "_" + (keys.isEmpty() ? "" : keys.get(0));
        }
    }

    /** 该组织归一实际用到的词典状态摘要：5 类词典各自「本组织 → 基础层」的有效版本。 */
    public String effectiveDictVersion(String orgId) {
        String org = norm(orgId);
        Map<String, String> base = versionsOf(BASE_ORG);
        Map<String, String> own = org.isEmpty() ? Map.of() : versionsOf(org);
        StringBuilder sb = new StringBuilder();
        for (String type : EntityTypes.dictKeys()) {
            // 1. 本组织没配这一类就回退基础层 —— 与 readEffective 的回落约定保持一致
            String v = own.getOrDefault(type, base.get(type));
            if (v != null && !v.isBlank()) {
                sb.append(type).append(':').append(v, 0, Math.min(8, v.length())).append(';');
            }
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    /** 某组织（或基础层）各类词典的内容版本 → 版本串 */
    private Map<String, String> versionsOf(String org) {
        Map<String, String> out = new HashMap<>();
        for (DictionaryVersion v : versionMapper.selectList(
                new QueryWrapper<DictionaryVersion>().eq("org_id", org))) {
            if (v.getType() != null && v.getVersion() != null && !v.getVersion().isBlank()) {
                out.put(v.getType(), v.getVersion());
            }
        }
        return out;
    }

    /** 该组织归一实际覆盖的词典词条总数（5 类求和，按「本组织 → 基础层」取其一）。 */
    public int effectiveTermCount(String orgId) {
        String org = norm(orgId);
        Map<String, Integer> base = countsOf(BASE_ORG);
        Map<String, Integer> own = org.isEmpty() ? Map.of() : countsOf(org);
        int sum = 0;
        for (String type : EntityTypes.dictKeys()) {
            Integer n = own.containsKey(type) ? own.get(type) : base.get(type);
            if (n != null) {
                sum += n;
            }
        }
        return sum;
    }

    /** 某组织（或基础层）各类词典的词条数 */
    private Map<String, Integer> countsOf(String org) {
        Map<String, Integer> out = new HashMap<>();
        for (Map<String, Object> row : termMapper.selectMaps(
                new QueryWrapper<DictionaryTerm>().eq("org_id", org).select("type", "COUNT(*) AS n")
                        .groupBy("type"))) {
            Object type = row.get("type");
            Object n = row.get("n");
            if (type != null && n instanceof Number num) {
                out.put(String.valueOf(type), num.intValue());
            }
        }
        return out;
    }

    // ---------------- 内部工具 ----------------

    private void upsertVersion(String org, String type, String version) {
        DictionaryVersion v = findVersion(org, type);
        if (v == null) {
            v = new DictionaryVersion();
            v.setOrgId(org);
            v.setType(type);
            v.setVersion(version);
            saveVersion(v);
        } else if (!version.equals(v.getVersion())) {
            v.setVersion(version);
            saveVersion(v);
        }
    }

    /** 保存或更新词典版本记录 */
    private void saveVersion(DictionaryVersion v) {
        if (findVersion(v.getOrgId(), v.getType()) == null) {
            versionMapper.insert(v);
        } else {
            // 1. ⚠️ 必须用显式条件更新，不能用 updateById：
            // dictionary_versions 是复合主键 (org_id, type)，实体上没有单一 @TableId，
            // updateById 在这种表上拼不出 WHERE，编译期不报错、运行即挂。
            versionMapper.update(null, new UpdateWrapper<DictionaryVersion>()
                    .eq("org_id", v.getOrgId())
                    .eq("type", v.getType())
                    .set("version", v.getVersion())
                    .set("indexed_version", v.getIndexedVersion())
                    .set("indexed_at", v.getIndexedAt()));
        }
        // 2. 版本行已变 ⇒ 版本缓存必须失效，否则写路径自己可能读到旧版本号
        invalidateVersionCache(v.getOrgId(), v.getType());
    }

    /** 数据库行转词条对象 */
    private TermEntry toEntry(DictionaryTerm r) {
        TermEntry e = new TermEntry();
        e.setStandardTerm(r.getStandardTerm());
        e.setAliases(readAliases(r.getAliases()));
        return e;
    }

    /** JSON 转别名列表 */
    private List<String> readAliases(String json) {
        if (json == null || json.isBlank()) {
            return new ArrayList<>();
        }
        try {
            List<String> list = objectMapper.readValue(json, List.class);
            return list == null ? new ArrayList<>() : new ArrayList<>(list);
        } catch (Exception e) {
            // 1. 别名坏掉不能拖垮整次读取：标准词还在，模糊召回退化为只匹标准词
            log.warn("[词典] 别名字段解析失败，退化为空别名: {}", e.getMessage());
            return new ArrayList<>();
        }
    }

    /** JSON 转快照词条列表 */
    private List<TermEntry> readSnapshot(String json) {
        try {
            List<TermEntry> list = objectMapper.readValue(json,
                    objectMapper.getTypeFactory().constructCollectionType(List.class, TermEntry.class));
            return list == null ? new ArrayList<>() : list;
        } catch (Exception e) {
            log.warn("[词典] 备份快照解析失败: {}", e.getMessage());
            return new ArrayList<>();
        }
    }

    /** 对象序列化为 JSON */
    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("词典内容序列化失败", e);
        }
    }

    /** null 一律归一成基础层空串 */
    private String norm(String orgId) {
        return orgId == null ? BASE_ORG : orgId;
    }

    /** 判断是否基础层，空 orgId 即基础层 */
    private boolean isBase(String orgId) {
        return norm(orgId).isEmpty();
    }
}

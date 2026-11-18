package com.tcm.ehr.service.impl;

import com.tcm.ehr.common.utils.RecordUtil;
import com.tcm.ehr.common.utils.VersionedCache;
import com.tcm.ehr.domain.po.TermEntry;
import com.tcm.ehr.service.IEsTermIndexService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.elasticsearch.action.bulk.BulkRequest;
import org.elasticsearch.action.index.IndexRequest;
import org.elasticsearch.action.search.SearchRequest;
import org.elasticsearch.action.search.SearchResponse;
import org.elasticsearch.client.RequestOptions;
import org.elasticsearch.client.RestHighLevelClient;
import org.elasticsearch.client.indices.CreateIndexRequest;
import org.elasticsearch.client.indices.GetIndexRequest;
import org.elasticsearch.client.indices.GetMappingsRequest;
import org.elasticsearch.client.indices.GetMappingsResponse;
import org.elasticsearch.cluster.metadata.MappingMetadata;
import org.elasticsearch.common.unit.Fuzziness;
import org.elasticsearch.index.query.QueryBuilder;
import org.elasticsearch.index.query.QueryBuilders;
import org.elasticsearch.search.SearchHit;
import org.elasticsearch.search.builder.SearchSourceBuilder;
import org.elasticsearch.xcontent.XContentType;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ES术语索引服务实现：term_{type} 索引的构建与检索（组织级）
 *
 *
 * 组织级隔离：同一 term_{type} 内全部组织的词条共存，用 org_id
 *
 * 字段区分（""=基础层）。检索时按 org_id IN ('', currentOrg) 过滤，
 * 保证 A 组织的词条不会命中到 B 组织的归一结果，同时保证基础层词典全组织可用。
 *
 *
 * 文档 _id 改为 MD5(orgId|standardTerm)：否则同名标准词（不同组织）
 *
 * 会互相覆盖。重建某组织时改用 delete_by_query 删除该组织的文档，而不是删整索引
 * —— 那样会把其它组织刚灌好的词条也一并删掉。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EsTermIndexServiceImpl implements IEsTermIndexService {

    public static final String INDEX_PREFIX = "term_";

    private final RestHighLevelClient client;
    private final ObjectMapper objectMapper;

    /**
     * 召回结果缓存（批次 12 · 12b 的「同批 LRU」）。
     *
     * 键 = {@code type|org|input}。同一次解析里同一个术语会被反复归一（一个症状会出现在很多份
     * 病历里），每次都发一次 ES 往返；缓存后重复术语只查一次。
     *
     * 失效必须做对：词表重建会改变召回结果，所以 {@link #rebuild} 一开始就清空整个缓存
     * —— 否则重建后仍命中旧结果，表现就是「改了词表却看不到变化」的脏读，正是 12g 要避免的那一类。
     * 上限固定（LRU 逐出），避免长跑进程里无界增长。
     *
     * 为什么改用 {@link VersionedCache} 而不是自己包一层 LinkedHashMap（批次14 审核）：
     * 「有界 + LRU 逐出」这件事全仓已有 owner，自己再写一份等于两套逐出口径。
     * 但**不能**直接换成 {@code VersionedCache.get(key, version, loader)} —— 那个方法把 loader
     * 放在锁里执行，而本类的装载是一次 ES 网络往返，放进锁里会把并发检索全部串行化（性能回退）。
     * 所以用它的两段式接口：getIfPresent（锁内，只读）→ 未命中则在**锁外**查 ES →
     * put（锁内，只写）。这与改造前 Collections.synchronizedMap 的行为一致：
     * 查 ES 始终在锁外。代价是并发同键可能各查一次（有意的取舍，见 getIfPresent 注释）。
     *
     * 这里不需要版本串：失效是全量显式清空（{@link #clearRecallCache}，rebuild 时调用），
     * 而不是靠版本比对。
     */
    private static final int RECALL_CACHE_MAX = 4096;

    private static final VersionedCache<List<TermEntry>> RECALL_CACHE = new VersionedCache<>(RECALL_CACHE_MAX);

    /** 清空召回缓存（词表重建后必须调用；包级可见以便测试直接清） */
    static void clearRecallCache() {
        RECALL_CACHE.clear();
    }

    @Override
    public String indexName(String type) {
        return INDEX_PREFIX + type;
    }

    @Override
    public boolean exists(String type) throws IOException {
        return client.indices().exists(new GetIndexRequest(indexName(type)), RequestOptions.DEFAULT);
    }

    @Override
    public String indexedVersion(String type, String orgId) throws IOException {
        String index = indexName(type);
        if (!exists(type)) {
            return null;
        }
        GetMappingsResponse response = client.indices()
                .getMapping(new GetMappingsRequest().indices(index), RequestOptions.DEFAULT);
        MappingMetadata meta = response.mappings().get(index);
        if (meta == null) {
            return null;
        }
        Object m = meta.getSourceAsMap().get("_meta");
        if (m instanceof Map<?, ?> map && map.get("version") != null) {
            return String.valueOf(map.get("version"));
        }
        return null;
    }

    @Override
    public void rebuild(String type, String orgId, List<TermEntry> entries, String version) throws IOException {
        String index = indexName(type);
        String org = normalizeOrg(orgId);
        // 1. 词表要变了 ⇒ 先清召回缓存：否则重建完仍命中旧结果（见 RECALL_CACHE 注释）。
        // 放在最前面而不是最后：重建期间本来就有检索空窗（接口 javadoc 已声明调用方需容忍
        // index_not_found），此时缓存为空与「空窗」是同一状态，不会更糟；
        // 若放在最后，并发读有可能在清空之后又把旧结果写回来。
        clearRecallCache();

        // 2. ⚠️ 不能只判「索引存在」就复用：从旧版本升级时，索引是旧代码建的 ——
        //    它的 mapping 里没有 org_id（或 org_id 被动态映射成了 text）。
        //    复用会导致两个后果，且都不报错：
        //      1) delete_by_query(org_id) 删不掉任何东西（旧文档没这个字段）；
        //      2) bulk 写入的 org_id 被 ES 动态映射成 text（分词），于是空串
        //         ——也就是基础层的 org_id=""—— 根本不在倒排索引里，
        //         termsQuery("org_id","") 永远查不到 → 全库归一「未收录」。
        //    所以这里必须校验 mapping；不兼容就整索引重建（顺带清掉旧文档）。
        boolean recreate = !exists(type) || !hasCompatibleMapping(type);
        if (!exists(type)) {
            log.info("[ES] 索引 {} 不存在，创建", index);
        } else if (recreate) {
            log.warn("[ES] 索引 {} 的 mapping 不兼容（org_id 不是 keyword），删除重建", index);
            client.indices().delete(new org.elasticsearch.action.admin.indices.delete.DeleteIndexRequest(index),
                    RequestOptions.DEFAULT);
        }

        if (recreate) {
            CreateIndexRequest create = new CreateIndexRequest(index);
            create.settings(Map.of("number_of_shards", 1, "number_of_replicas", 0));
            create.mapping(Map.of(
                    "_meta", Map.of("version", version == null ? "" : version),
                    "properties", mappingProperties()));
            client.indices().create(create, RequestOptions.DEFAULT);
        } else {
            // 3. 先把该组织的旧文档删掉：不删整索引，避免误伤其它组织
            try {
                org.elasticsearch.client.Request r = new org.elasticsearch.client.Request("POST", index + "/_delete_by_query");
                r.setJsonEntity("{\"query\":{\"term\":{\"org_id\":\"" + escapeJson(org) + "\"}}}");
                client.getLowLevelClient().performRequest(r);
            } catch (Exception e) {
                // 4. 失败必须让整个重建失败：吞掉的话该组织的旧文档会留在索引里继续参与归一，
                // 而 indexed_version 照样会被记为最新 —— 词典里已删掉的词还在命中，且无任何信号
                throw new IOException("清空该组织旧文档失败，已中止重建以免留下混合索引", e);
            }
        }

        BulkRequest bulk = new BulkRequest();
        for (TermEntry e : entries) {
            bulk.add(new IndexRequest(index)
                    .id(hashId(org, e.getStandardTerm()))
                    .source(objectMapper.writeValueAsString(toDoc(org, e)), XContentType.JSON));
        }
        if (bulk.numberOfActions() > 0) {
            client.bulk(bulk, RequestOptions.DEFAULT);
        }
        log.info("[ES] 索引 {} 重建完成，组织(org_id='{}')，术语数: {}", index, org, entries.size());
    }

    /**
     * 词条 → 文档源。重建与单条增量共用这一处，字段白名单只有一份。
     *
     * 2026-11-18 从 rebuild 里抽出来：单条写入若另写一份 doc，加字段时必然漏改一边，
     * 表现是「重建后能命中、单条改完命不中」这种只在特定路径复现的问题。
     */
    private Map<String, Object> toDoc(String org, TermEntry e) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("standard_term", e.getStandardTerm());
        doc.put("aliases", e.getAliases() == null ? List.of() : e.getAliases());
        doc.put("org_id", org);
        return doc;
    }

    @Override
    public void upsertTerm(String type, String orgId, TermEntry entry) throws IOException {
        String index = indexName(type);
        String org = normalizeOrg(orgId);
        // 1. 词表变了 ⇒ 召缓存必须立刻失效，否则联想/归一还返回旧别名
        clearRecallCache();
        // 2. 按确定性 id 覆盖写：同词改写天然是覆盖，不需要先 delete
        try {
            client.index(new IndexRequest(index)
                    .id(hashId(org, entry.getStandardTerm()))
                    .source(objectMapper.writeValueAsString(toDoc(org, entry)), XContentType.JSON),
                    RequestOptions.DEFAULT);
        } catch (Exception e) {
            throw new IOException("单条写入 ES 失败（" + index + " / " + entry.getStandardTerm() + "）", e);
        }
        log.info("[ES] {} 单条写入完成，org(org_id='{}')，词条: {}", index, org, entry.getStandardTerm());
    }

    @Override
    public void deleteTerm(String type, String orgId, String standardTerm) throws IOException {
        String index = indexName(type);
        String org = normalizeOrg(orgId);
        clearRecallCache();
        try {
            client.delete(new org.elasticsearch.action.delete.DeleteRequest(index,
                    hashId(org, standardTerm)), RequestOptions.DEFAULT);
        } catch (IOException e) {
            // 1. 文档本来就不在（库已删、索引落后）：404 按成功处理，别为了"删一个不存在的文档"
            //    触发上游的全量补偿重建；其余 IO 错误照旧抛出去让调用方回退
            String msg = String.valueOf(e.getMessage());
            if (msg.contains("404") || msg.contains("not_found")) {
                log.warn("[ES] {} 单条删除时文档不存在（视为已删），org(org_id='{}')，词条: {}",
                        index, org, standardTerm);
                return;
            }
            throw new IOException("单条删除 ES 失败（" + index + " / " + standardTerm + "）", e);
        }
        log.info("[ES] {} 单条删除完成，org(org_id='{}')，词条: {}", index, org, standardTerm);
    }

    @Override
    public List<TermEntry> search(String type, String orgId, String input, int maxCandidates,
                                  String scope) throws IOException {
        if (input == null || input.isBlank()) {
            return List.of();
        }
        String org = normalizeOrg(orgId);
        // 0. 取词层归一：只认 base / org，其余回 effective（与 QcRuleStore.dictScope 同口径）
        String layer = normalizeLayer(scope);
        // 1. 同批 LRU（批次 12 · 12b）：同术语重复归一不再打 ES。命中即返回，缓存里存的是
        // List.copyOf 的不可变副本 —— 否则调用方改了返回列表就把缓存内容也改了。
        // 缓存键必须带 layer：同一术语在不同取词层下候选集完全不同，混用会把别的层的结果返回。
        String cacheKey = type + "|" + org + "|" + layer + "|" + input;
        List<TermEntry> cached = RECALL_CACHE.getIfPresent(cacheKey);
        if (cached != null) {
            return cached;
        }
        // 2. _source 白名单必须与写入侧（bulk 的 doc.put）逐字段对齐
        SearchSourceBuilder source = new SearchSourceBuilder()
                .size(maxCandidates)
                .query(recallQuery(org, input, layer))
                .fetchSource(new String[]{"standard_term", "aliases", "org_id"}, null);

        SearchResponse response = client.search(new SearchRequest(indexName(type)).source(source), RequestOptions.DEFAULT);
        List<TermEntry> candidates = new ArrayList<>();
        for (SearchHit hit : response.getHits().getHits()) {
            candidates.add(toEntry(hit.getSourceAsMap()));
        }
        log.debug("[ES] {} 召回 {} 条候选（org_id='{}', layer={}, input={}）",
                indexName(type), candidates.size(), org, layer, input);
        List<TermEntry> immutable = List.copyOf(candidates);
        RECALL_CACHE.put(cacheKey, immutable);
        return immutable;
    }

    @Override
    public java.util.Map<String, List<TermEntry>> searchBatch(String type, String orgId, List<String> inputs,
                                                              int maxCandidates, String scope) throws IOException {
        java.util.Map<String, List<TermEntry>> out = new LinkedHashMap<>();
        if (inputs == null || inputs.isEmpty()) {
            return out;
        }
        String org = normalizeOrg(orgId);
        String layer = normalizeLayer(scope);
        // 1. 去重（同批 LRU 的第一层）：同一批里同术语只查一次；空白项直接给空结果
        List<String> asked = new ArrayList<>();
        for (String in : inputs) {
            if (in == null || in.isBlank()) {
                out.put(in == null ? "" : in, List.of());
                continue;
            }
            if (!out.containsKey(in) && !asked.contains(in)) {
                asked.add(in);
            }
        }
        if (asked.isEmpty()) {
            return out;
        }
        // 2. 一次 _msearch：子查询与单条 search 逐字相同 ⇒ 结果与逐个查一致（结构上成立，非对账）
        org.elasticsearch.action.search.MultiSearchRequest req =
                new org.elasticsearch.action.search.MultiSearchRequest();
        for (String in : asked) {
            SearchSourceBuilder source = new SearchSourceBuilder()
                    .size(maxCandidates)
                    .query(recallQuery(org, in, layer))
                    .fetchSource(new String[]{"standard_term", "aliases", "org_id"}, null);
            req.add(new SearchRequest(indexName(type)).source(source));
        }
        org.elasticsearch.action.search.MultiSearchResponse resp = client.msearch(req, RequestOptions.DEFAULT);
        org.elasticsearch.action.search.MultiSearchResponse.Item[] items = resp.getResponses();
        for (int i = 0; i < asked.size(); i++) {
            List<TermEntry> candidates = new ArrayList<>();
            if (i < items.length && !items[i].isFailure() && items[i].getResponse() != null) {
                for (SearchHit hit : items[i].getResponse().getHits().getHits()) {
                    candidates.add(toEntry(hit.getSourceAsMap()));
                }
            }
            out.put(asked.get(i), candidates);
            // 3. 顺手把结果写进同一份召回缓存（键与 search 完全一致，含取词层）：这样调用方只要在循环前
            // 用 searchBatch 预取一次，循环里的逐术语 normalize 就会全部命中缓存 ——
            // 既拿到了「批量」的收益，又不必改任何循环体的写法。
            RECALL_CACHE.put(type + "|" + org + "|" + layer + "|" + asked.get(i), List.copyOf(candidates));
        }
        log.debug("[ES] {} 批量召回 {} 个术语（1 次 msearch，org_id='{}'）", indexName(type), asked.size(), org);
        return out;
    }

    @Override
    public boolean schemaCompatible(String type) throws IOException {
        return exists(type) && hasCompatibleMapping(type);
    }

    /**
     * 索引的 mapping 是否与当前代码兼容。
     *
     *
     * 判据只有一条：org_id 必须是 keyword。基础层的 org_id 是空串，
     *
     * 而空串在 text（分词）字段里不进倒排索引，termsQuery 查不到
     * —— 表现就是全库归一「未收录」。从旧版本升级时，索引是旧代码建的（没有 org_id），
     * 写入时被 ES 动态映射成 text，正好踩中这一条。
     *
     *
     * 读不到 mapping 时按不兼容处理：宁可重建（幂等，只是多花一次灌数据），
     *
     * 也不要把一个查不出东西的索引留着继续用。
     */
    private boolean hasCompatibleMapping(String type) {
        try {
            GetMappingsResponse response = client.indices()
                    .getMapping(new GetMappingsRequest().indices(indexName(type)), RequestOptions.DEFAULT);
            MappingMetadata meta = response.mappings().get(indexName(type));
            if (meta == null) {
                return false;
            }
            return orgIdIsKeyword(meta.getSourceAsMap());
        } catch (Exception e) {
            log.warn("[ES] 读取 {} 的 mapping 失败，按不兼容处理（将重建）: {}",
                    indexName(type), e.getMessage());
            return false;
        }
    }

    /**
     * mapping 源里 org_id 是否为 keyword（基础层能否被查到）。
     *
     * 抽成纯函数是为了能脱离 ES 单测 —— 这条判据是「基础层能不能被查到」的开关，
     * 值得有一个不走集群的回归测试兜住。
     *
     * @param mappingSource mapping 的 source map（形如 {"_meta":…, "properties":…}）
     * @return 所需字段都存在且类型为 keyword 时返回 true
     */
    static boolean orgIdIsKeyword(Map<String, Object> mappingSource) {
        if (mappingSource == null) {
            return false;
        }
        Object properties = mappingSource.get("properties");
        if (!(properties instanceof Map<?, ?> props)) {
            return false;
        }
        return isKeyword(props.get("org_id"));
    }

    /**
     * mapping 源里某个字段是否为 keyword。
     */
    private static boolean isKeyword(Object field) {
        return field instanceof Map<?, ?> f && "keyword".equals(String.valueOf(f.get("type")));
    }

    private Map<String, Object> mappingProperties() {
        Map<String, Object> properties = new LinkedHashMap<>();
        Map<String, Object> standardTerm = new LinkedHashMap<>();
        standardTerm.put("type", "keyword");
        standardTerm.put("fields", Map.of("text", Map.of("type", "text", "analyzer", "ik_max_word")));
        properties.put("standard_term", standardTerm);

        Map<String, Object> aliases = new LinkedHashMap<>();
        aliases.put("type", "text");
        aliases.put("analyzer", "ik_max_word");
        aliases.put("fields", Map.of("keyword", Map.of("type", "keyword")));
        properties.put("aliases", aliases);

        properties.put("org_id", Map.of("type", "keyword"));
        return properties;
    }

    /**
     * 召回查询，按取词层过滤 {@code org_id}。
     *
     * <p>{@code effective} = 基础层 ∪ 本组（出厂口径，同标准词两处都在时由判定层按并集裁决）；
     * {@code base} 只查 {@code org_id=''}；{@code org} 只查本组那一份。
     * 后两档是「归一使用哪层词典」的收窄口径，由组织规则集 normalization.dictScopes 决定。</p>
     */
    private QueryBuilder recallQuery(String orgId, String input, String layer) {
        String org = normalizeOrg(orgId);
        // 1. base 只查基础层；org 只查本组；其余（effective）两层并查
        QueryBuilder orgFilter;
        if ("base".equals(layer)) {
            orgFilter = QueryBuilders.termQuery("org_id", "");
        } else if ("org".equals(layer)) {
            // 本组为空串时（无组织上下文）退化成基础层，避免查出一个空结果集
            orgFilter = org.isEmpty()
                    ? QueryBuilders.termQuery("org_id", "")
                    : QueryBuilders.termQuery("org_id", org);
        } else {
            orgFilter = QueryBuilders.termsQuery("org_id", "", org);
        }
        return QueryBuilders.boolQuery()
                .filter(orgFilter)
                .should(QueryBuilders.termQuery("standard_term", input))
                .should(QueryBuilders.termQuery("aliases.keyword", input))
                .should(QueryBuilders.matchQuery("standard_term.text", input).fuzziness(Fuzziness.AUTO))
                .should(QueryBuilders.matchQuery("aliases", input).fuzziness(Fuzziness.AUTO))
                .minimumShouldMatch(1);
    }

    /** 取词层归一：只认 base / org，其余（含 null、写错）一律 effective */
    private static String normalizeLayer(String layer) {
        String s = layer == null ? "" : layer.trim();
        return ("base".equals(s) || "org".equals(s)) ? s : "effective";
    }

private TermEntry toEntry(Map<String, Object> src) {
          TermEntry entry = new TermEntry();
          entry.setStandardTerm(nullToEmpty(src.get("standard_term")));
          entry.setAliases(toStringList(src.get("aliases")));
          return entry;
      }

    private List<String> toStringList(Object value) {
        if (value instanceof List<?> raw) {
            List<String> list = new ArrayList<>(raw.size());
            for (Object item : raw) {
                if (item != null) {
                    list.add(String.valueOf(item));
                }
            }
            return list;
        }
        if (value == null) {
            return new ArrayList<>();
        }
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? new ArrayList<>() : new ArrayList<>(List.of(s.split("\\s+")));
    }

    /**
     * null 变空串，其余原样转字符串（不 trim）。
     *
     *
     * ES 文档字段不接受 null：缺字段时给空串，而不是让 Jackson 写出 null。
     *
     * 与 AiServiceImpl.rawOrNull（保持 null）语义相反，与
     * GovernanceServiceImpl.toTrimmedOrNull（空串归 null）也不同。
     */
    private String nullToEmpty(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private String hashId(String orgId, String standardTerm) {
        String key = (orgId == null ? "" : orgId) + "|" + (standardTerm == null ? "" : standardTerm);
        try {
            // 1. 摘要口径收敛到 RecordUtil.md5Hex（《自研组件替换计划》#12）。
            // 外层 try 仍必须留且必须接 RuntimeException：md5Hex 取不到 MD5 时抛的是
            // IllegalStateException（不是原来手写版的 NoSuchAlgorithmException），
            // 这里要把它降级成 hashCode —— 与 StatsCache.keyOf 退空串是两套有意的取舍，不能统一。
            return RecordUtil.md5Hex(key);
        } catch (RuntimeException e) {
            return Integer.toHexString(key.hashCode());
        }
    }

    private String normalizeOrg(String orgId) {
        return orgId == null ? "" : orgId;
    }

    private String escapeJson(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}

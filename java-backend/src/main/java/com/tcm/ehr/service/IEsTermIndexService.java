package com.tcm.ehr.service;

import com.tcm.ehr.common.concurrency.DistLock;
import com.tcm.ehr.common.nlp.EsTermNormalizer;

import com.tcm.ehr.domain.po.TermEntry;

import java.io.IOException;
import java.util.List;

        /**
         * ES 术语索引服务：构建 term_{type} 索引并检索候选。
         *
         * 索引与检索放在同一处，字段名与映射只有一份权威。
         *
         * 组织级：文档带 org_id（空串 {@code ""} = 基础层）。同一个
         * {@code (type, org_id)} 的词条写到同一索引内，用 org_id 过滤来避免跨组织串词。
         * 这是「ES 是归一唯一权威」的组织隔离闭环。
         */
public interface IEsTermIndexService {

    /**
     * 取索引名。
     *
     * @param type 术语类型
     * @return term_{type}
     */
    String indexName(String type);

    /**
     * 索引是否存在。
     *
     * @param type 术语类型
     * @return 存在返回 true
     */
    boolean exists(String type) throws IOException;

    /**
     * 索引的映射是否与当前代码兼容。
     *
     * 判据：org_id 必须是 keyword。索引不存在、或 org_id 被动态映射成
     * text（旧版本升级会这样）都返回 {@code false}。
     *
     * 为什么启动对账要用它：dictionary_versions 只记「内容版本对不对得上」，
     * 记不了「索引结构对不对」。旧版本升级后内容版本可能已标为同步，但索引结构是坏的 ——
     * 只信版本号会跳过重建，坏索引就永远修不好。
     *
     * @param type 术语类型
     * @return 兼容返回 true；索引不存在或不兼容返回 false
     * @throws IOException ES 请求失败
     */
    boolean schemaCompatible(String type) throws IOException;

    /**
     * 全量重建某组织（或基础层）的词条索引。
     *
     * 重建期间有检索空窗，调用方需容忍 index_not_found；归一接口据此回 503。
     * 启动时先比对 {@link #indexedVersion(String, String)}，一致就不重建。
     *
     * @param type    术语类型
     * @param orgId   组织号；{@code ""} = 基础层
     * @param entries 词条列表
     * @param version 词典内容版本，写进索引 _meta 供下次启动比对
     */
    void rebuild(String type, String orgId, List<TermEntry> entries, String version) throws IOException;

    /** 向后兼容：默认重建基础层（仅用于尚未改完的调用点临时后备，逐步淘汰） */
    default void rebuild(String type, List<TermEntry> entries, String version) throws IOException {
        rebuild(type, "", entries, version);
    }

    /**
     * 单条写入（改一个词 / 新增一个词），不重建整层。
     *
     * 复用与 {@link #rebuild} 完全相同的文档 id（org + 标准词的哈希），
     * 所以"改同一个词"天然是覆盖，不需要先删。改标准词名要走两步：
     * 先 {@link #deleteTerm} 旧名，再本方法写新名 —— 否则旧 id 的文档会留着，
     * 归一仍然命中已经改掉的名字。
     *
     * 调用方（单条编辑）不再需要 DistLock：不同标准词 id 不同，互不干扰。
     *
     * @param type  术语类型
     * @param orgId 组织号；{@code ""} = 基础层
     * @param entry 词条（标准词 + 别名）
     */
    void upsertTerm(String type, String orgId, TermEntry entry) throws IOException;

    /**
     * 单条删除（按标准词定位文档 id），不重建整层。
     *
     * @param type         术语类型
     * @param orgId        组织号；{@code ""} = 基础层
     * @param standardTerm 标准词（库中现有的那个）
     */
    void deleteTerm(String type, String orgId, String standardTerm) throws IOException;

    /**
     * 读取索引里记录的词典版本。
     *
     * @param type  术语类型
     * @param orgId 组织号；{@code ""} = 基础层
     * @return 版本号；索引不存在或为旧索引（无该标记）返回 {@code null}
     */
    String indexedVersion(String type, String orgId) throws IOException;

    /** 向后兼容：默认读基础层 */
    default String indexedVersion(String type) throws IOException {
        return indexedVersion(type, "");
    }

    /**
     * 召回候选词条（宽松，宁多勿漏），按指定的<b>取词层</b>过滤 {@code org_id}。
     *
     * ES 是归一的唯一权威：未召回即视为未命中。索引不可用时抛 IOException，
     * 由上层包成 503 返回；不要在这里吞异常或返回空列表，那会把"索引挂了"
     * 伪装成"词典没这个词"。命中与否由 EsTermNormalizer 按三级规则与 Dice 阈值判定。
     *
     * @param type          术语类型
     * @param orgId         当前组织号
     * @param input         输入词
     * @param maxCandidates 召回上限
     * @param scope         取词层：{@code effective}（基础层 ∪ 本组，默认）/ {@code base}（仅系统默认）
     *                      / {@code org}（仅本组）
     * @return 候选词条（按 ES 相关度排序）；无命中返回空列表
     */
    List<TermEntry> search(String type, String orgId, String input, int maxCandidates,
                           String scope) throws IOException;

    /** 默认约定（effective：基础层 ∪ 本组）—— 输入联想、下拉候选等既有调用走这条 */
    default List<TermEntry> search(String type, String orgId, String input, int maxCandidates)
            throws IOException {
        return search(type, orgId, input, maxCandidates, "effective");
    }

    /**
     * 批量召回：一次 ES 往返查多个术语，取词层与 {@link #search} 同一约定。
     *
     * 用 ES 的 _msearch 而不是手写 bool.should：msearch 的每个子查询与
     * {@link #search} 逐字相同、响应按提交顺序返回，因此结果与逐个查逐条一致是结构上成立的，
     * 而不是靠对账；手写 should 则无法把命中归属回输入。
     *
     * 入参里的重复项与空白项由实现负责处理（重复只查一次、空白直接给空结果），
     * 返回的 Map 对每个去重后的输入都给一个键（无命中给空列表，不返回 null）。
     *
     * @param type          术语类型
     * @param orgId         当前组织
     * @param inputs        待查术语（可含重复与空白）
     * @param maxCandidates 每个术语的召回上限
     * @param scope         取词层，同 {@link #search}
     * @return 输入 → 候选词条（按 ES 相关度排序）；无命中为空列表
     */
    java.util.Map<String, List<TermEntry>> searchBatch(String type, String orgId, List<String> inputs,
                                                       int maxCandidates, String scope) throws IOException;

    /** 默认约定（effective） */
    default java.util.Map<String, List<TermEntry>> searchBatch(String type, String orgId,
                                                               List<String> inputs, int maxCandidates)
            throws IOException {
        return searchBatch(type, orgId, inputs, maxCandidates, "effective");
    }

    /** 向后兼容：默认只查基础层（逐步淘汰） */
    default List<TermEntry> search(String type, String input, int maxCandidates) throws IOException {
        return search(type, "", input, maxCandidates);
    }
}

package com.tcm.ehr.service;

import com.tcm.ehr.domain.vo.ImportResultVO;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Map;

        /**
         * 术语库业务：查询、导入、回滚、版本列表。
         *
         * 写入路径固定为 Excel/CSV/JSON → JSON → 内存 + ES 索引。
         */
public interface IDictionaryService {

    /**
     * 查询术语，供术语词典页分页浏览、输入联想、质控规则「期望值」下拉三处使用。
     *
     * 按标准词与别名做包含匹配；关键字为空表示不过滤。
     *
     * @param type    词典类型
     * @param keyword 搜索关键字，可为空
     * @param page    页码，从 1 开始；{@code <= 0} 表示不分页、返回全部命中
     * @param size    每页条数，仅 {@code page > 0} 时生效
     * @param scope   词典作用域，取值见 {@link IDictionaryTermStore}：
     *                effective（默认，基础层∪本组织）/ base（仅系统默认）
     *                / org（仅本组自有）。输入联想与下拉必须用 effective，
     *                否则会选到归一里不生效的词
     * @return 视图含 terms（词条列表）与 total（命中总数）
     * @throws IOException 词典读取失败
     */
    Map<String, Object> searchTerms(String type, String keyword, int page, int size, String scope)
            throws IOException;

    /**
     * 同 {@link #searchTerms(String, String, int, int, String)}，但目标组织显式给出。
     *
     * 供管理员查看/维护其它组织层；orgId 为 null 或空串时仍取当前组织。
     * 响应额外带 version / indexedVersion（前端做"切页回来看到的是不是最新"的轻量对账）。
     *
     * @param orgId 目标组织；{@code ""} = 基础层
     */
    Map<String, Object> searchTerms(String type, String keyword, int page, int size,
                                    String scope, String orgId) throws IOException;

    /** 导出某一层（或生效并集）的整份词条，供备份与交接 */
    List<com.tcm.ehr.domain.po.TermEntry> exportTerms(String type, String orgId, String scope);

    /** 某组织某类型当前的词条版本；无记录返回 null */
    String currentVersion(String orgId, String type);

    /**
     * 整层替换（回滚用）：把 entries 覆盖写入指定层并整层重建 ES。
     *
     * 与 {@link #importDictionary(String, MultipartFile, String)} 的差别是后者带"合并"语义，
     * 这里是无条件覆盖 —— 回滚要的正是"把当时那份快照原样放回去"。
     *
     * @return 写入后的新版本号
     */
    String applyTerms(String type, String orgId, List<com.tcm.ehr.domain.po.TermEntry> entries)
            throws IOException;

    /**
     * 单条新增。DB 整层替换 + ES 单文档写入，不做整层重建。
     *
     * @return 写入后的新版本号
     */
    String createTerm(String type, String orgId, com.tcm.ehr.domain.po.TermEntry entry)
            throws IOException;

    /**
     * 单条修改：改别名或改标准词名（oldStandardTerm 与 entry.standardTerm 不同即 rename）。
     *
     * @return 写入后的新版本号
     */
    String updateTerm(String type, String orgId, String oldStandardTerm,
                      com.tcm.ehr.domain.po.TermEntry entry) throws IOException;

    /** 单条删除（含它的全部别名） */
    String deleteTerm(String type, String orgId, String standardTerm) throws IOException;

    /**
     * 写入前的冲突校验，返回 null 表示没有冲突，否则返回 {@code "错误码|提示文案"}。
     *
     * 约定是**生效并集**（基础层 ∪ 目标组织）：归一按并集取数，只在单层内比对会漏掉
     * "组织层把别名挂到 A、基础层已把它挂在 B"这类跨层歧义。
     *
     * @param ignoreTerm 被改动的标准词本身（新增时传 null）
     */
    String findConflict(String type, String orgId, com.tcm.ehr.domain.po.TermEntry entry,
                        String ignoreTerm);

    /**
     * 导入词典文件，写入数据库到当前组织并重建该组织的 ES 索引。
     *
     * @param type 术语类型
     * @param file Excel/CSV/JSON 文件，整文件覆盖
     * @return total/imported/failed=行数统计与失败明细
     */
    ImportResultVO importDictionary(String type, MultipartFile file) throws IOException;

    /**
     * 导入到指定组织层。
     *
     * 与 {@link #importDictionary(String, MultipartFile)} 的差别只在写入数据库目标：
     * 那个固定写当前组织，这个允许管理员显式写基础层（{@code orgId = ""}）。
     * 刻意不开放任意 orgId 入参给普通用户 —— 提案流程才是成员改基线的唯一入口。
     *
     * @param type   术语类型
     * @param file   文件（.xlsx/.xls/.csv/.json）
     * @param orgId  目标组织层；{@code ""} = 基础层
     */
    ImportResultVO importDictionary(String type, MultipartFile file, String orgId) throws IOException;

    /**
     * 读某一层当前的完整词条（不带回落，供归档快照取「合并后」的基线）。
     *
     * @param orgId 组织；{@code ""} = 基础层
     * @param type  术语类型
     */
    java.util.List<com.tcm.ehr.domain.po.TermEntry> currentTerms(String orgId, String type);

    /**
     * 只解析文件、不写入数据库（供「成员上传词典文件 → 生成提案」用）。
     *
     * 为什么需要它：{@link #importDictionary} 会直接写基线，那是管理员特权通道；
     * 普通成员按设计不能直接改基线（必须走提案审核）。但成员同样需要
     * 「批量导入词典」的便利 —— 让他上传文件后生成提案，组长审核通过才合并，
     * 既给了便利，又不破坏审核约定。
     *
     * @param type 术语类型
     * @param file Excel/CSV/JSON
     * @return 解析结果：terms=词条、failures=失败明细
     */
    ParseResult parseTerms(String type, MultipartFile file) throws IOException;

    /** 只解析不写入数据库的结果（terms + 逐行失败明细） */
    class ParseResult {
        /** 成功解析并整理后的词条 */
        public final List<com.tcm.ehr.domain.po.TermEntry> terms;
        /** 失败明细（行号 + 原因），与导入接口同构 */
        public final List<Map<String, Object>> failures;

        public ParseResult(List<com.tcm.ehr.domain.po.TermEntry> terms,
                           List<Map<String, Object>> failures) {
            this.terms = terms;
            this.failures = failures;
        }
    }

    // 原 rollback / listBackups / backupExists 已随 dictionary_backups 表废弃：
    // 回滚改为「基于归档版本生成提案 → 组长审核合并」，历史版本改为 GET /api/dictionary/archives。

    /**
         * 强制重建当前组织某一类词典的 ES 索引（不写入数据库、不改词条）。
         *
         * 用于「库里词条是对的、但索引落后」的自动修复：ES 重建失败时 indexed_version
         * 不会被更新，启动对账下次会补；这个接口让它不必重启就能立刻补。
         *
         * 只重建当前组织这一层。基础层或别的组织若也落后，重建它们会让那一层
         * 同时进入空窗（归一 503），不该由一次手动操作顺带触发。
         *
         * @param type 术语类型
         * @return 视图含 type / orgId / entries / version
         * @throws IOException ES 重建失败
     */
    /**
     * 手动重建 ES 索引（仅管理员；ES 是可丢弃可重放的派生索引，本入口用于「库里对、索引落后」）。
     *
     * 默认只重建当前组织 + 指定类型：基础层或别的组织若也落后，重建它们会让那一层
     * 同时进入空窗（归一 503），不该由一次手动操作顺带触发。要全量重放必须显式传参 ——
     * 那是「索引大面积丢失」时的灾难恢复入口。
     *
     * @param type 术语类型；空 = 全部类型
     * @param org  组织号；空 = 当前组织；{@code *} = 词典里出现过的全部组织
     * @return 汇总：pairs / entries / results / failures；
     *         单个 (type, org) 的失败不中断整批，列进 failures
     * @throws IOException 仅当参数解析本身出错（单点失败已收进 failures）
     */
    Map<String, Object> reindex(String type, String org) throws IOException;
}

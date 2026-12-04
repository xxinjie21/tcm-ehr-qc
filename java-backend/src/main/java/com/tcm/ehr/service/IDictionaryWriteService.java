package com.tcm.ehr.service;

import com.tcm.ehr.domain.po.TermEntry;
import com.tcm.ehr.domain.vo.ImportResultVO;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * 词典写入口的业务编排：单条增删改、整层批量保存、归档回滚、从文件重置、文件导入。
 *
 * <p>为什么单独一个接口而不是塞进 {@link IDictionaryService}：
 * 后者是「词条怎么存取」（DB + ES 双写），这里是「一次写入要连带做哪几件事」
 * （乐观锁校验、冲突校验、批内自检、写后归档、操作日志）。两者变更原因不同，
 * 混在一起会让 900 行的 DictionaryServiceImpl 继续膨胀。</p>
 *
 * <p>Controller 因此只负责：参数取值、类型/作用域校验、权限判定、把结果包成 Result。
 * 任何「先做什么再做什么」的顺序都归本接口。</p>
 *
 * <p><b>事务边界</b>：只有 {@link #rollbackTo} 与 {@link #resetBaseFromFile} 显式开事务。
 * 单条写入与批量保存<b>不开</b> —— 它们的语义是「写入已提交，归档只记账」，
 * 归档失败只回 warning，不能把已经生效的写入回滚掉（否则用户重试会重复合并）。</p>
 */
public interface IDictionaryWriteService {

    /** 新增一个词条：版本校验 → 冲突校验 → 写入 → 归档 */
    Map<String, Object> createTerm(String type, String orgId, TermEntry entry, String expectedVersion)
            throws IOException;

    /** 修改一个词条（改标准词即改名）：版本校验 → 冲突校验 → 写入 → 归档 */
    Map<String, Object> updateTerm(String type, String orgId, String oldStandardTerm, TermEntry entry,
                                   String expectedVersion) throws IOException;

    /** 删除一个词条：版本校验 → 删除 → 归档 */
    Map<String, Object> deleteTerm(String type, String orgId, String standardTerm, String expectedVersion)
            throws IOException;

    /** 整层批量保存：批内自检 → 版本校验 → 整层覆盖 → 归档 */
    Map<String, Object> batchTerms(String type, String orgId, List<TermEntry> entries,
                                   String expectedVersion) throws IOException;

    /**
     * 回滚到某个归档版本：归档「回滚前」状态 → 整层覆盖 → 重建索引 → 记日志。
     *
     * <p>整个流程在一个事务里：归档与覆盖要么都成、要么都不成。
     * 否则覆盖失败时，「回滚前快照」已经提交，历史版本列表里会多出一个
     * 没有对应后续动作的孤儿版本。</p>
     *
     * @param versionNo 目标归档版本号
     * @return 视图含 version / preRollbackArchive / count / emptySnapshot
     */
    Map<String, Object> rollbackTo(String type, String orgId, int versionNo) throws IOException;

    /**
     * 用项目自带的基础词典文件，把基础层恢复成最初的内容。
     *
     * <p>逐类型独立事务：某类文件读不到或写失败只跳过该类并记进 skipped，
     * 不影响已完成的类型 —— 这是「能恢复几类算几类」的既有语义。</p>
     *
     * @param type 为 null 或空表示全部类型
     * @return 视图含 reset（每类结果）与 skipped（跳过原因）
     */
    Map<String, Object> resetBaseFromFile(String type) throws IOException;

    /**
     * 导入词典文件到指定层：版本校验 → 合并写入 → 归档 → 记日志。
     *
     * @param base      true = 写基础层（orgId 固定为空串）
     * @param orgId     组织层 id；base 时忽略
     * @param file      Excel / CSV / JSON
     * @param expectedVersion 期望版本号，可为空（空则不校验）
     */
    ImportResultVO importDict(String type, boolean base, String orgId, MultipartFile file,
                              String expectedVersion) throws IOException;

    /**
     * 批内自检：同一份词表里标准词重复、同一别名挂到两个标准词。
     *
     * <p>抽成公开方法是因为「只检不写」的入口（文件解析预览）也要用同一套口径。</p>
     *
     * @return null 表示通过，否则返回第一处问题的提示文案
     */
    String selfCheck(List<TermEntry> entries);
}

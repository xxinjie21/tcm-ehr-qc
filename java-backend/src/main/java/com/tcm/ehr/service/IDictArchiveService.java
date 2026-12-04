package com.tcm.ehr.service;

import com.tcm.ehr.domain.po.DictArchiveVersion;
import com.tcm.ehr.domain.po.TermEntry;

import java.util.List;

        /**
         * 基线归档的接口契约：每次基线被改动后存一份合并后的快照，供历史查看与回滚。
         *
         * 实现见 com.tcm.ehr.service.impl.DictArchiveServiceImpl。
         */
public interface IDictArchiveService {

    /** 归档一份基线快照并返回版本号 */
    Integer archive(String orgId, String type, List<TermEntry> entries, String proposalId,
                    String operator, String comment);

    /** 列出某组织某类型的归档版本（含快照已被清理的版本） */
    List<DictArchiveVersion> list(String orgId, String type);

    /**
     * 取某层最新一条归档版本元信息（页头「版本 vN」用）；该层从未归档时返回 null。
     *
     * <p> 页头原来显示内容指纹末 8 位（{@code 版本 079f8492}），
     * 对用户没有信息量、也没法和「归档版本」页签里的 vN 对应。版本号取自这里 ——
     * 与归档列表同源，所以页头写 v12，点进去看到的就是被标成「当前」的那一行。</p>
     */
    DictArchiveVersion latest(String orgId, String type);

    /** 读指定归档版本的词条快照 */
    List<TermEntry> readSnapshot(String orgId, String type, int versionNo);

    /** 查指定归档版本的元信息 */
    DictArchiveVersion findVersion(String orgId, String type, int versionNo);

    /**
     * 归档一份基线快照，失败不抛，把原因统一成警告返回。
     *
     * 调用方（如管理员直写导入）在调用本方法时基线已经写入并提交。
     * 归档只是随后的记账动作：失败若抛出去会把整个请求变成 500，让用户以为导入没成，
     * 实际已生效（重试还会再合并一次）。故由服务层兜住，原因写进响应体、栈入日志。
     *
     * @return 成功时 versionNo 非空、warning 为空；失败反之
     */
    ArchiveOutcome archiveQuietly(String orgId, String type, List<TermEntry> entries,
                                  String proposalId, String operator, String comment);

    /** {@link #archiveQuietly} 的结果：版本号与失败原因二者必有一个为空 */
    record ArchiveOutcome(Integer versionNo, String warning) {
        public static ArchiveOutcome ok(Integer versionNo) {
            return new ArchiveOutcome(versionNo, null);
        }

        public static ArchiveOutcome failed(String warning) {
            return new ArchiveOutcome(null, warning);
        }
    }
}

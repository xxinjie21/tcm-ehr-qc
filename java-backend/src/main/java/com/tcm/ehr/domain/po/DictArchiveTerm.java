package com.tcm.ehr.domain.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

        /**
         * 基线归档术语快照（dict_archive_term）。
         *
         * 每组每 type 只保留最近 5 份；更早的快照被删除，但对应的
         * {@link DictArchiveVersion} 元信息永久保留。回滚只能基于快照仍在的版本。
         *
         * 对应表：dict_archive_term（词典归档词条表（快照内的词条明细））
         * 对应页面：术语词典 /dictionary 的「历史版本」
         */
@Data
@TableName("dict_archive_term")
public class DictArchiveTerm {

    @TableId(type = IdType.INPUT)
    /** 归档词条主键 */
    private String id;

    /** 所属归档版本号，对应 dict_archive_version.version_no */
    private String versionId;

    /** 快照中的标准词原文（回滚时按它重建词条） */
    private String standardTerm;

    /** 别名数组（JSON 字符串） */
    private String aliases;
}

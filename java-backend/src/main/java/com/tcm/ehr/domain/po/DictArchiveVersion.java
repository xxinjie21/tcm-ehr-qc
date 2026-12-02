package com.tcm.ehr.domain.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 基线归档版本元信息（dict_archive_version）。
 *
 * 永久保留：即使 {@link DictArchiveTerm} 快照因 5 份限额被清理，
 * 这一行仍在 —— 版本号连续性与「某次合并由谁做的」是审计链的依据。
 */
@Data
@TableName("dict_archive_version")
public class DictArchiveVersion {

    @TableId(type = IdType.INPUT)
    private String id;

    /** {@code ""} = 基础层，与组织层独立计数 */
    private String orgId;

    private String type;

    /** 组内递增版本号；{@code (org_id,type,version_no)} 唯一 */
    private Integer versionNo;

    /** 来源提案；管理员直写导入时为 null */
    private String proposalId;

    private LocalDateTime mergeTime;

    private String mergeUserId;

    private String comment;

    /**
     * 归档那一刻这一层有多少条词（持久化）。
     *
     * <p>2026-12-02：快照行数为 0 时，「当时就是空词典」与「快照被限额清理了」
     * 长得一模一样，原实现一律当成已清理 → 新建组的第一次导入永远撤不回去。
     * 有了这个数就能分开：行数 0 而本字段 > 0 = 被清理；两者都 0 = 空词典快照。</p>
     */
    private Integer archivedCount;

    /** 该版本的快照是否还在（被 5 份限额清理后为 false）——非持久化，前端展示用 */
    @TableField(exist = false)
    private Boolean snapshotPresent;

    /** 该版本的词条数——非持久化 */
    @TableField(exist = false)
    private Integer termCount;

    /**
     * 该版本所属的层：{@code base}（系统默认，org_id 为空串）或 {@code org}（组内）——非持久化。
     *
     * <p>2026-12-02：前端原本拿「当前查看层」猜回滚写哪一层，而列表又只列当前组织，
     * 于是在「仅系统默认」视图下点回滚会拿基础层版本号去组织层快照里找，必然 400。
     * 每条自带所属层，回滚照着它走，不再靠猜。</p>
     */
    @TableField(exist = false)
    private String layer;

    /**
     * 这一版的快照内容是否与「该层此刻的内容」完全一致——非持久化。
     *
     * <p>2026-12-02：版本列表原先只有版本号与词条数，用户分不清哪一版是自己现在用的、
     * 哪一版是上一版，回滚全靠猜。内容一致意味着回滚到它等于空操作（常见于刚导入完
     * 而还没来得及改的那一版）。快照被清理时为 null（无从比较）。</p>
     */
    @TableField(exist = false)
    private Boolean current;

    /**
     * 「相对当前」：回滚到这一版会**新增** / **删除**多少条词——非持久化。
     *
     * <p>2026-12-02 定稿：原先是和上一版比（+N/−M），但演示时真正要判断的是
     * 「回滚这一版会动多少」，所以改成与「该层此刻内容」求差。
     * 快照被清理时为 null（无从比较）。</p>
     */
    @TableField(exist = false)
    private Integer addedCount;

    @TableField(exist = false)
    private Integer removedCount;
}

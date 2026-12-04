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
         *
         * 对应表：dict_archive_version（词典归档版本表（整层快照头，供回滚与历史查看））
         * 对应页面：术语词典 /dictionary 的「历史版本」
         */
@Data
@TableName("dict_archive_version")
public class DictArchiveVersion {

    @TableId(type = IdType.INPUT)
    /** 归档记录主键 */
    private String id;

    /** {@code ""} = 基础层，与组织层独立计数 */
    private String orgId;

    /** 术语类型（symptom / disease / prescription / pattern 等），与 version_no 共同定位一份快照 */
    private String type;

    /** 组内递增版本号；{@code (org_id,type,version_no)} 唯一 */
    private Integer versionNo;

    /** 来源提案；管理员直写导入时为 null */
    private String proposalId;

    /** 本次合并（导入或回滚）发生时间 */
    private LocalDateTime mergeTime;

    /** 操作人 userId */
    private String mergeUserId;

    /** 版本备注（导入来源、回滚说明），历史列表直接展示 */
    private String comment;

    /**
     * 归档那一刻这一层有多少条词（持久化）。
     *
     * <p>快照行数为 0 时，「当时就是空词典」与「快照被限额清理了」
     * 长得一模一样，原实现一律当成已清理 → 新建组的第一次导入永远撤不回去。
     * 有了这个数就能分开：行数 0 而本字段 > 0 = 被清理；两者都 0 = 空词典快照。</p>
     */
    private Integer archivedCount;

    /** 该版本的快照是否还在（被 5 份限额清理后为 false）——非持久化，前端展示用 */
    @TableField(exist = false)
    /** 快照是否仍保留；超出保留份数被清理后为 false，该版本不可回滚 */
    private Boolean snapshotPresent;

    /** 该版本的词条数——非持久化 */
    @TableField(exist = false)
    /** 快照内词条数 */
    private Integer termCount;

    /**
     * 该版本所属的层：{@code base}（系统默认，org_id 为空串）或 {@code org}（组内）——非持久化。
     *
     * <p>前端原本拿「当前查看层」猜回滚写哪一层，而列表又只列当前组织，
     * 于是在「仅系统默认」视图下点回滚会拿基础层版本号去组织层快照里找，必然 400。
     * 每条自带所属层，回滚照着它走，不再靠猜。</p>
     */
    @TableField(exist = false)
    /** 所属层：base（基础层）/ org（组织层） */
    private String layer;

    /**
     * 这一版的快照内容是否与「该层此刻的内容」完全一致——非持久化。
     *
     * <p>版本列表原先只有版本号与词条数，用户分不清哪一版是自己现在用的、
     * 哪一版是上一版，回滚全靠猜。内容一致意味着回滚到它等于空操作（常见于刚导入完
     * 而还没来得及改的那一版）。快照被清理时为 null（无从比较）。</p>
     */
    @TableField(exist = false)
    /** 是否为当前生效版本（历史列表据此标「当前」） */
    private Boolean current;

    /**
     * 「相对当前」：回滚到这一版会**新增** / **删除**多少条词——非持久化。
     *
     * <p>定稿：原先是和上一版比（+N/−M），但演示时真正要判断的是
     * 「回滚这一版会动多少」，所以改成与「该层此刻内容」求差。
     * 快照被清理时为 null（无从比较）。</p>
     */
    @TableField(exist = false)
    /** 相对上一版本新增的词条数 */
    private Integer addedCount;

    @TableField(exist = false)
    /** 相对上一版本删除的词条数 */
    private Integer removedCount;
}

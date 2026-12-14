package com.tcm.ehr.domain.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

        /**
         * 批量解析任务的一条待处理病历。
         *
         * 存在的理由：待处理 ID 集合必须落库 —— 只放内存（NlpBatchServiceImpl.idBatches）时
         * 进程重启即丢 —— 表现为「任务显示进行中，重启后再也不会推进」，取消与重试都拿不到那批 ID。
         * 落这张表让 ID 集合与进度一起存活。
         *
         * 唯一键 {@code (task_id, record_id)}：重复提交或重放同一任务不会产生重复行。
         *
         * 对应表：nlp_task_item（批量解析明细表（单条记录的处理状态与原因））
         * 对应页面：结构化解析 /nlp-extract 的失败明细
         */
@Data
@TableName("nlp_task_items")
public class NlpTaskItem {

    public static final String PENDING = "PENDING";
    public static final String DONE = "DONE";
    public static final String FAILED = "FAILED";

    /** 自增主键（表上是 AUTO_INCREMENT，故不手动赋值） */
    @TableId(type = IdType.AUTO)
    /** 明细主键（自增） */
    private Long id;

    /** 所属任务（nlp_task.id） */
    private String taskId;

    /** 待处理病历（records.id） */
    private String recordId;

    /** 提交顺序（0 起）：进度游标（翻页位置）按它推进，不按主键 —— 主键顺序在批量插入下不保证与提交一致 */
    private Integer seq;

    /** 该条处理状态：SUCCESS / FAILED / SKIPPED */
    private String status;

    /** 失败原因（仅 FAILED 时写） */
    private String reason;

    /** 入队时间 */
    private LocalDateTime createTime;

    /** 状态最后一次变更时间 */
    private LocalDateTime updateTime;
}

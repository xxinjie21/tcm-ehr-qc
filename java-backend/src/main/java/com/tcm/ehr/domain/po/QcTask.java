package com.tcm.ehr.domain.po;

import com.tcm.ehr.common.infra.RecordFilter;

import com.tcm.ehr.common.web.RequestUtils;


import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

        /**
         * 批量质控重算任务。对应 qc_task 表。
         *
         * §七 L5：批量重算由同步改异步 —— 原实现一个请求线程从头跑到尾，40000 条会把
         * 前端请求挂到超时。进度与失败清单写入数据库，故提交后可以关页面、靠轮询看进度；
         * 重启时把未完成任务标为 INTERRUPTED（不可续跑），与 nlp_task 同约定。
         * 公共字段见 {@link AbstractBatchTask}。
         *
         * ⚠️ {@link #role} 是提交时的角色快照，不是冗余：worker 跑在后台线程里，
         * {@code RequestUtils.currentRole} 读的是线程绑定的 RequestContextHolder，
         * 取到的是字符串 {@code "unknown"}（不是 null）。若拿它去 RecordFilter.build，
         * domainGrade 返回 null，数据域过滤会退化成「不过滤 = 全库」——
         * 表面看任务跑通了，实际把用户看不见的病历也重算了。
         * 正确做法：提交线程捕获角色写进本列，worker 用捕获值重建过滤器。
         *
         * 对应表：qc_task（质控重算任务表（进度、合格/待复核/无效计数））
         * 对应页面：质控校验 /qc-check
         */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("qc_task")
public class QcTask extends AbstractBatchTask {

    /** 合格数 */
    private Integer qualified;
    /** 待复核数 */
    private Integer pendingReview;
    /** 无效数 */
    private Integer invalid;
    /** 提交时的角色快照，仅用于审计日志回填（见类注释） */
    private String role;
}

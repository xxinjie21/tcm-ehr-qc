package com.tcm.ehr.domain.vo;

import lombok.Data;

        /**
         * 批量质控评分的进程内累加器：批任务与单条质控用它累计分级分布与失败数。
         *
         * ⚠️ 它不是接口出参 —— 对外的任务视图是 {@link QcTaskVO}。
         * 因此这里只放「算得出来、下游要汇总」的字段，不放任何面向页面的展示字段。
         *
         * 失败明细走 qc_task.failure_list 写入数据库、由任务详情接口读回，这里不放失败样本：
         * 放一份不会被填的示例列表，读代码的人会以为「批任务会把失败样本带回内存」。
         */
@Data
public class QcBatchResultVO {

    private int total;
    private int qualified;
    private int pendingReview;
    private int invalid;
    private int failed;
}

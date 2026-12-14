package com.tcm.ehr.common.api;

/**
 * 批量任务「一页处理完毕」的结果判定。
 *
 * 三个状态各自表达一种结论：继续翻页、已达 limit 上限、被中止。
 * 外层只认这三个值，不会把「已达上限」当成「继续翻页」接着翻完整套匹配集。
 *
 * 注意：ABORTED 与 CANCELED 必须分开 —— 停机不是用户的取消意图，不能落 CANCELLED。
 */
public enum PageOutcome {

    /** 本页处理完毕，未取消、未触顶 */
    CONTINUE,

    /** 检测到取消请求 */
    CANCELED,

    /** 已达 limit 硬上限，后续页一条都不该再处理 */
    LIMIT_REACHED,

    /**
     * 应用正在停机、任务内并行池已拒绝提交。
     *
     * 刻意与 CANCELED 分开：这不是用户的取消意图，不能落 CANCELLED。
     * 调用方按「未被取消」收尾，由 endStatus 依「已停机 + 未跑完」落 INTERRUPTED。
     */
    ABORTED
}

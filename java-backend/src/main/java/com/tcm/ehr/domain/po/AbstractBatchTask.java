package com.tcm.ehr.domain.po;

import com.tcm.ehr.common.infra.RecordFilter;

import lombok.Data;

import java.time.LocalDateTime;

        /**
         * 批量任务（NLP 批解析 / 质控批量重算）的公共状态常量与进度字段。
         *
         * 两张任务表结构同构（nlp_task / qc_task）：状态机与进度字段完全一致，
         * 只有质控多出的分级计数与角色快照留在各自子类。抽公共基类是为了让「状态约定」只有一处 ——
         * 否则给状态机加一档时，两个类很容易改漏一个。
         *
         * 对应表：clean_task / qc_task / nlp_task 的公共列（批任务抽象基类（状态、进度、成功/失败计数、时间戳））
         * 对应页面：结构化解析、质控校验、清洗与导出的批任务卡
         */
@Data
public abstract class AbstractBatchTask {

    public static final String QUEUED = "QUEUED";
    public static final String RUNNING = "RUNNING";
    public static final String COMPLETED = "COMPLETED";
    public static final String CANCELLED = "CANCELLED";
    public static final String INTERRUPTED = "INTERRUPTED";
    public static final String FAILED = "FAILED";

    /** 任务主键（UUID），前端凭它轮询进度 */
    private String id;
    /** 任务状态：QUEUED / RUNNING / DONE / FAILED / CANCELLED / INTERRUPTED，前端按终态停止轮询 */
    private String status;
    /** 本批计划处理的记录条数 */
    private Integer total;
    /** 已处理条数（成功 + 失败），用于计算进度百分比 */
    private Integer done;
    /** 成功条数 */
    private Integer success;
    /** 失败条数，失败明细超过上限时只保留前若干条 */
    private Integer failed;
    /** 当前处理的病历标识（登记号 / ID） */
    private String currentLabel;
    /** 筛选范围 JSON（FiltersDTO） */
    private String filtersJson;
    /** 提交人 userId，决定任务在历史列表中的可见范围 */
    private String createdBy;
    /**
     * 提交时所属组的快照，供后台 worker 重建 RecordFilter。
     *
     * 不是冗余：worker 跑在后台线程，读不到 RequestContextHolder，
     * 必须用快照值；否则数据域过滤会退化成「不过滤 = 全库」。
     */
    private String orgId;
    /**
     * 重复执行不会产生重复记录键：客户端在一次提交动作里生成，网络重试 / 重复点击沿用同一个值。
     *
     * 与 {@code (org_id, request_key)} 唯一索引配对使用：撞键时服务层查回既有任务原样返回，
     * 不新建也不重跑 —— 于是「手抖点了两下」与「请求被网关重放」都只会留下一条任务。
     */
    private String requestKey;
    /**
     * 是否已请求取消，1 为是。
     *
     * 取消位写入数据库而不是只放内存：多实例下「A 点取消、B 在跑」时，
     * 内存 Set B 看不见，必须以这一列为准。
     */
    private Integer cancelRequested;
    /** 失败清单 JSON 数组（仅存前 500 条） */
    private String failureList;
    /** 失败明细是否被截断（明细超限时置真，页面提示只展示部分） */
    private Boolean failureTruncated;
    /**
     * 完整失败记录 ID 集合（JSON 数组），任务收尾时写一次。
     *
     * 与 {@link #failureList} 的分工：后者只存前 500 条失败明细（供界面展示），
     * 本列存全部失败记录 ID —— 「仅重试失败」要按完整集合重跑，不能被 500 条截断漏掉。
     */
    private String failedIds;
    /** 任务创建时间 */
    private LocalDateTime createTime;
    /** 开始执行时间；未开始为 null */
    private LocalDateTime startedAt;
    /** 进入终态的时间；未结束为 null */
    private LocalDateTime finishedAt;
}

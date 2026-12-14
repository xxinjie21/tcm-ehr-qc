package com.tcm.ehr.domain.vo;

import lombok.Data;

import java.time.LocalDateTime;

        /**
 * 批量任务视图的公共字段（NLP / 质控）。
 *
 * 只统一两处约定完全一致的字段。计数字段（total/done/…）在 NLP 侧是原始
 * {@code int}（列表恒为 0）、质控侧是 {@code Integer}（可空），failureTruncated 同理
 * （{@code boolean} vs {@code Boolean}），失败清单内层字段也不同（label vs
 * recordId）。这些字段各自留在自己的 VO 里，前端看到的 JSON 形状保持一致。
 */
@Data
public class AbstractTaskVO {

    private String id;
    private String status;
    private String current;
    private String createdBy;
    private LocalDateTime createTime;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
}

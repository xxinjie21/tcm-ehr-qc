package com.tcm.ehr.domain.dto;

import lombok.Data;

import jakarta.validation.constraints.Size;
import java.util.Map;

        /**
         * 人工校正与复核请求。
         *
         * correctedData 允许为 null，代表仅裁定不修改数据。
         */
@Data
public class ReviewDTO {

    /** 修正后的 structuredData（缺省=不修改） */
    private Map<String, Object> correctedData;

    /**
     * 复核意见。
     *
     * review_tasks 表没有该列，故由 ReviewController 并入操作日志的
     * detail 写入数据库（operation_log.detail 是 TEXT，容量不限）；
     * 空串与空白视为未填。
     */
    @Size(max = 500, message = "复核意见最长 500 字")
    private String comment;

    /**
     * 读时指纹：读详情时从 RawRecordVO.fingerprint 拿到，提交时原样回传。
     *
     * 为空表示不校验（兼容旧客户端）；非空且与服务端当前指纹不一致时，复核提交以 409 拒绝，
     * 避免后提交者悄悄覆盖先提交者的修正（lost update）。
     */
    private String fingerprint;

    /**
     * 只保存修正、不裁定。
     *
     * <p>对应界面上的「保存修改」：把人工修正写回 structured_data、按新数据重算分数，
     * 但<b>不推进复核任务状态</b> —— 保存是草稿，裁定只能由显式的「复核通过」触发。</p>
     *
     * <p>此前没有这个开关，同一个接口两头都不对：不传 correctedData 时只重算不写入数据库
     * （人工修正白填），传了则顺带把任务结案（点保存等于点通过）。</p>
     *
     * <p>例外：重算判为「无效」时仍照常作废任务 —— 隔离是从数据得出的结论，不是草稿。</p>
     */
    private Boolean saveOnly;
}

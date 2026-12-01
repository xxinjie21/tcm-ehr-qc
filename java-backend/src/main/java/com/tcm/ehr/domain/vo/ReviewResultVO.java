package com.tcm.ehr.domain.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 复核结果。
 */
@Data
public class ReviewResultVO {

    /** 已完成 / 待复核 / 无效 / 已保存（saveOnly） */
    private String status;
    private int score;
    /**
     * 本次提交是否只保存、未裁定（2026-12-02）。
     *
     * <p>前端据此区分「保存草稿」与「结案」两种反馈：都返回 status 会撞车 ——
     * 草稿存完任务仍是待复核，status 只能是「待复核」，但界面不能弹「复核完成」。</p>
     */
    private boolean savedOnly;
    private List<ErrorItem> errors = new ArrayList<>();

    @Data
    public static class ErrorItem {
        private String type;
        private String msg;

        public ErrorItem() {
        }

        public ErrorItem(String type, String msg) {
            this.type = type;
            this.msg = msg;
        }
    }
}

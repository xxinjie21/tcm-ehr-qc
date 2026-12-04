package com.tcm.ehr.domain.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

        /**
         * 终末质控评分请求。
         *
         * recordId 必填：服务端按 recordId 载入病历（QcServiceImpl.score 走
         * {@code loadRaw(recordId)}），拿到病历的科室、就诊时间等上下文。
         *
         * structuredData 可选：一旦传了就用它替掉库里那份参与评分——
         * 复核页「复核后预估」把医生改完的字段这样送进来，与提交时同一套规则算分；
         * 不传则完全按库里数据评。空 recordId 由 Bean Validation 直接拦成 400，
         * 文案与服务端守卫一致。
         */
@Data
public class QcScoreDTO {

    @NotBlank(message = "请提供病历标识，或直接提交已抽取的结构化数据（两者至少给一项）")
    private String recordId;
    private Object structuredData;
    private Object qcResults;
}

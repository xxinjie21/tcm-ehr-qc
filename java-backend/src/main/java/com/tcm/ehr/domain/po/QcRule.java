package com.tcm.ehr.domain.po;

import com.tcm.ehr.common.qc.QcRuleSet;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

        /**
         * 组织级质控规则（对应 qc_rules 表，org_id 为主键）。
         *
         * 规则改成「每个组织一份」：该组织无记录时回退内置默认（{@code QcRuleSet.defaults}），
         * 不写入数据库 —— 避免给所有组织都写一份默认行。
         *
         * 对应表：qc_rule（质控规则表（按组织保存规则 JSON 与版本））
         * 对应页面：质控校验 /qc-check 的「质控规则」弹窗
         */
@Data
@TableName("qc_rules")
public class QcRule {

    /** 组织 ID；无记录表示用内置默认 */
    @TableId(type = IdType.INPUT)
    /** 规则归属组织；空串表示全局默认规则 */
    private String orgId;

    /** 规则 JSON（QcRuleSet 序列化结果） */
    private String rulesJson;

    /** 规则最后一次保存时间 */
    private LocalDateTime updateTime;
}

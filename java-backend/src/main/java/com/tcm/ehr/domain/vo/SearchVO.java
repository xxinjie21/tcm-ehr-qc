package com.tcm.ehr.domain.vo;

import com.tcm.ehr.common.infra.RecordFilter;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

        /** 多条件病历查询响应：总数 + 摘要列表。 */
@Data
public class SearchVO {

    private long total;
    private List<Item> records = new ArrayList<>();

    @Data
    public static class Item {
        private String id;
        /** 原始文本摘要（主诉/中医诊断截取） */
        private String summary;
        /**
         * 登记号 / 门诊号 / 开单科室。
         *
         * 列表里这三列一直在渲染，但早期为省列宽没有下发，页面表现为「表头有、内容全空」。
         * 三个都是短文本列，随查询一并返回的成本远低于再逐条取详情。
         */
        private String registrationNo;
        private String outpatientNo;
        private String department;
        /**
         * 分级：合格 / 待复核 / 无效。
         * 列表页需要直接展示分级，随查询一并返回可免去逐条二次请求。
         */
        private String grade;
        /**
         * 接诊时间。列表页展示到日、悬浮展示到秒，故此处下发完整精度（秒级），由前端按场景格式化。
         * 同时它是列表的排序键（见 RecordFilter），避免「排序键与所见图列不一致」。
         */
        private LocalDateTime visitTime;
        /** 性别，与 age 合成一列展示 */
        private String gender;
        /** 年龄，与 gender 合成一列展示 */
        private String age;
        /**
         * 质控评分（0~100，未评分时为 null）。
         *
         * 与 grade 成对下发：分级是结论、评分是量值，两者分开算、分开看。
         * 列表页要同时看到「多少分」与「算不算合格」—— 只给分级就看不出差几分。
         */
        private Integer score;
        /**
         * 该条结构化数据是否含人工修改。
         *
         * 来自 structured_data._meta.manuallyEdited，由后端在两个人工写入口
         * （复核提交修正、{@code PUT /api/records/{id}}）打上。清洗归一这类自动流程不打，
         * 且遇到人工修改过的病历会跳过归一，所以这个标记能稳定成立。
         *
         * 用途有二：列表上一眼看出「这条不是模型原样抽的」；以及评估模型准确率时
         * 排除人工补过的数据。
         */
        private Boolean manuallyEdited;

        /**
         * 是否经过人工复核（复核提交 / 复核不通过时置 1）。
         *
         * 与 {@link #manuallyEdited} 互补：复核通过但一个字没改，这里为 true、上面为 false；
         * 自动评分判合格两者都是 false。列表的「人工复核」标记读它。
         */
        private Boolean reviewed;

        public Item() {
        }

        public Item(String id, String summary, String grade,
                    LocalDateTime visitTime, String gender, String age, Integer score) {
            this(id, summary, grade, visitTime, gender, age, score, null);
        }

        public Item(String id, String summary, String grade,
                    LocalDateTime visitTime, String gender, String age, Integer score,
                    Boolean manuallyEdited) {
            this.id = id;
            this.summary = summary;
            this.grade = grade;
            this.visitTime = visitTime;
            this.gender = gender;
            this.age = age;
            this.score = score;
            this.manuallyEdited = manuallyEdited;
        }
    }
}

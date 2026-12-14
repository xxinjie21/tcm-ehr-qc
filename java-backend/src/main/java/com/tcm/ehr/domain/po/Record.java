package com.tcm.ehr.domain.po;

import com.tcm.ehr.common.infra.RecordUtil;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;
import com.tcm.ehr.common.infra.StructuredDataMeta;

        /**
         * 病历表：21个原始字段 + NLP/质控结果
         *
         * 对应表：records（病历主数据表（21 个原文要素 + 结构化数据 + 质控结果 + 归属组织））
         * 对应页面：病历数据 /records、病历详情弹窗、人工复核 /review
         */
@Data
@TableName("records")
public class Record {

    @TableId(value = "id", type = IdType.ASSIGN_UUID)
    /** 病历主键（UUID） */
    private String id;
    /** 登记号，组内业务唯一，导入去重与列表检索的主键之一 */
    private String registrationNo;
    /** 门诊号 */
    private String outpatientNo;
    /** 性别：男 / 女 / 未知的性别（保留原始枚举，不做映射） */
    private String gender;
    /** 年龄文本，保留「3 月」「70+」等原始写法，不转数字 */
    private String age;
    /** 就诊次数 */
    private Integer visitCount;
    /** 西医诊断 */
    private String westernDiagnosis;
    /** 中医诊断 */
    private String tcmDiagnosis;
    /** 现病史 */
    private String presentIllness;
    /** 主诉，质控完整性与 NLP 抽取的核心字段 */
    private String chiefComplaint;
    /** 患者自述内容 */
    private String selfReport;
    /** 望诊 */
    private String inspection;
    /** 脉象，质控按脉象要素校验 */
    private String pulse;
    /** 舌象，质控按舌象要素校验 */
    private String tongue;
    /** 体格检查 */
    private String physicalExam;
    /** 证型，与中医诊断配套 */
    private String pattern;
    /** 处方 */
    private String prescription;
    /** 随访记录 */
    private String followUp;
    /** 治疗效果 */
    private String treatmentEffect;
    /** 科室，看板按科室聚合合格率 */
    private String department;
    /** 接诊医生标识 */
    private String doctorId;
    /** 接诊时间，范围筛选的主维度 */
    private LocalDateTime visitTime;
    /** 结构化数据（NLP抽取结果，JSON） */
    private String structuredData;
    /** 质控检查结果（JSON） */
    private String qcResults;
    /** 质控评分（满分100） */
    private Integer score;
    /** 分级：合格/待复核/无效 */
    private String grade;
    /** 状态：pending/reviewing/completed/invalid */
    private String status;
    /** 归属课题组；空 = 无组，代码层退回简单处理为「无数据」（fail-closed） */
    private String orgId;

    /**
     * 是否人工修改过结构化数据（列表标记 / 清洗跳过判据）。
     *
     * 数据库 STORED 生成列：值由 structured_data._meta.manuallyEdited 派生
     * （见 {@code data/-add-records-manually-edited.sql}），应用侧只读不写 ——
     * insertStrategy/updateStrategy 都设为 NEVER，避免 MyBatis-Plus 把
     * 它写进 INSERT/UPDATE（MySQL 对生成列赋值会直接报 3105）。
     *
     * 为什么落列而不是继续解析 JSON：列表每行都要为读这一个布尔值解析一次 ~3.7KB JSON
     * 的成本，是列表最贵的开销。落成生成列后与 _meta.manuallyEdited
     * 严格同源，六条写入路径（导入 / 单条新增 / 写回结构化数据 / 清洗归一 / NLP 重解析 /
     * 复核）都无需各自维护。
     *
     * 语义参考实现仍是 {@link StructuredDataMeta#isManuallyEdited}，
     * 生成列表达式与它逐例等价（Boolean true / 非零数字 / 字符串 "true" 为真）。
     */
    /** 是否人工修改过结构化数据；数据库生成列，应用侧只读不写 */
    @TableField(value = "manually_edited", insertStrategy = FieldStrategy.NEVER,
            updateStrategy = FieldStrategy.NEVER)
    private Boolean manuallyEdited;

    /**
     * 是否经过人工复核（复核提交 / 复核不通过时置 1）。
     *
     * 与 {@link #manuallyEdited} 是两个约定：复核通过但没改一个字，reviewed=1、
     * manually_edited=0；自动评分判合格两者都是 0。
     * 只由复核写库段置位（见 ReviewWriteServiceImpl），列表据此显示「人工复核」标记。
     */
    private Boolean reviewed;

    /**
     * 21 字段文本哈希（见 RecordUtil.textHash），去重的 DB 层后备。
     *
     * 与 orgId 组成联合唯一键 uk_records_org_text_hash：
     * 同一份病历在同一组织内只能存一份，跨组织各存一份互不冲突。
     * 存量行为 NULL（不为老数据回填，见 migration-03 注）——
     * MySQL 唯一索引视多个 NULL 互不相等，故存量行不受此键约束。
     */
    private String textHash;
    /** 入库时间 */
    private LocalDateTime createTime;
    /** 最后修改时间 */
    private LocalDateTime updateTime;
}

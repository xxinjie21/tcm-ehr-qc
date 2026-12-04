package com.tcm.ehr.domain.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

        /**
         * 组织级词典词条（dictionary_terms）。
         *
         * 组织维度：orgId 为空串 {@code ""} 表示基础层词典（全组织共享）。
         * 空串而非 {@code null} —— {@code null} 在唯一索引里互不相等，会让
         * 「同组织同术语」重复插入拦不住。
         *
         * 对应表：dictionary_terms（术语词典表（标准词、别名、类型、所属层与组织））
         * 对应页面：术语词典 /dictionary、词典批量导入 /dictionary/import
         */
@Data
@TableName("dictionary_terms")
public class DictionaryTerm {

    @TableId(type = IdType.INPUT)
    /** 词条主键（UUID） */
    private String id;

    /** 所属组织；{@code ""} = 基础层（共享） */
    private String orgId;

    /** 术语类型：herb / disease / formula / symptom / material */
    private String type;

    /** 标准术语 */
    private String standardTerm;

    /**
     * 别名列表（JSON 数组文本，如 {@code ["国老","国老草"]}）。
     *
     * 列名是 aliases，不是 aliases_json
     * 用的就是 {@code aliases json}。写成 aliasesJson 会让 MyBatis-Plus
     * 映射到不存在的 aliases_json 列，报
     * {@code Unknown column 'aliases_json' in 'field list'}，
     * 而服务仍能启动（启动器按类型逐个 catch），只是词典加载不了、归一全落空。
     * 改列名前务必用脚本逐列比对实体与 {@code SHOW COLUMNS}，别照着印象写。
     */
    private String aliases;
}

package com.tcm.ehr.domain.po;

import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

        /**
         * 术语条目（词典文件与ES文档的统一模型）。
         *
         * 不再携带来源与其编码：出处由项目文档统一声明，不再逐条标注。
         *
         * 对应表：无独立表（词典词条的视图结构）（词典词条结构（标准词、别名、类型、层级），供查询与导入解析复用）
         * 对应页面：术语词典 /dictionary、词典批量导入
         */
@Data
@NoArgsConstructor
public class TermEntry {

    /** 标准术语 */
    private String standardTerm;

    /** 别名列表（全量入ES，用于模糊归一） */
    private List<String> aliases = new ArrayList<>();

    /** 常规构造（两参：标准词 + 别名） */
    public TermEntry(String standardTerm, List<String> aliases) {
        this.standardTerm = standardTerm;
        this.aliases = aliases == null ? new ArrayList<>() : aliases;
    }
}

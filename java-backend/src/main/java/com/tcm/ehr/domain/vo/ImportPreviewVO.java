package com.tcm.ehr.domain.vo;

import com.tcm.ehr.common.infra.RecordUtil;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;
import com.tcm.ehr.common.excel.ExcelSheetImporter;

        /**
         * 导入预演结果（只读，不写入数据库）。
         *
         * <p>解决的是「上传完只看到一个总数」：用户点「预览」时先把文件解析一遍，
         * 把每一行的状态（可直接导入 / 重复 / 解析失败）摆出来，确认无误再真正导入。
         * 解析与去重约定完全复用导入链路（{@link ExcelSheetImporter}
         * 与 {@code RecordUtil#textHash}），这里不另写一套判定。</p>
         */
@Data
public class ImportPreviewVO {

    /** 本次上传的文件数 */
    private int files;

    /** 解析出的数据行数（登记号非空的行，与导入约定一致） */
    private int total;

    /** 可直接入库的行数 */
    private int ok;

    /** 重复行数：库内已有（本组 21 字段一致）或本批内重复 */
    private int dup;

    /** 解析失败行数（含文件级失败，如空文件 / 缺必需列） */
    private int invalid;

    /** 是否因行数上限只返回了前若干行 */
    private boolean truncated;

    /** 预演明细：问题行优先，其后是正常行 */
    private List<Row> rows = new ArrayList<>();

    /** 预演明细的一行；只带预览表用得到的字段，21 个长文本字段不入列 */
    @Data
    public static class Row {
        private String filename;
        private String registrationNo;
        private String outpatientNo;
        private String gender;
        private String age;
        /** yyyy-MM-dd HH:mm，解析不出时为 null */
        private String visitTime;
        private String department;
        /** ok / dup / invalid */
        private String status;
        /** 状态说明：重复原因或失败原因 */
        private String reason;
    }
}

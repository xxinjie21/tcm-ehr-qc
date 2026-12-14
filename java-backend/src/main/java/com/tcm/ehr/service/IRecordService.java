package com.tcm.ehr.service;

import com.tcm.ehr.common.excel.ExcelSheetImporter;

import com.tcm.ehr.common.api.ForbiddenException;


import com.baomidou.mybatisplus.spring.service.IService;
import com.tcm.ehr.domain.dto.CreateRecordDTO;
import com.tcm.ehr.domain.dto.DeleteRecordsDTO;
import com.tcm.ehr.domain.dto.FiltersDTO;
import com.tcm.ehr.domain.dto.SearchDTO;
import com.tcm.ehr.domain.po.Record;
import com.tcm.ehr.domain.vo.CreateRecordVO;
import com.tcm.ehr.domain.vo.DeleteRecordsVO;
import com.tcm.ehr.domain.vo.ImportTaskVO;
import com.tcm.ehr.domain.vo.RawRecordVO;
import com.tcm.ehr.domain.vo.SearchVO;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;
import com.tcm.ehr.domain.vo.ImportPreviewVO;
import com.tcm.ehr.domain.vo.ImportSummaryVO;

        /**
         * 病历数据服务：导入、新增、查看、修改、删除、多条件查询。
         *
         * 修改接口可写 21 个原始字段与 structuredData；改动原文会留操作日志并重算去重哈希。
         */
public interface IRecordService extends IService<Record> {

    /**
     * Excel 批量导入病历（同步执行，返回即本轮完成）。
     *
     * @param files       .xlsx / .xls 文件，单次 ≤20 个、单文件 ≤50MB
     * @param autoExtract 导入后是否自动投递后台结构化解析任务
     * @return taskId=本次标识；summary=成功/失败条数与失败明细
     */
    ImportTaskVO importRecords(MultipartFile[] files, boolean autoExtract);

    /**
     * 导入预演：把文件解析、查重一遍但**不写入数据库**，让用户先看到每一行的状态。
     *
     * 解析与去重完全复用 {@link #importRecords} 的约定（同一个 ExcelSheetImporter、
     * 同一套 21 字段文本哈希），因此预演里显示「重复」的行，真导入时一定会被跳过。
     *
     * @param files .xlsx / .xls 文件，单次 ≤20 个、单文件 ≤50MB
     * @return 有效 / 重复 / 失败三项计数与前若干行明细（问题行优先）
     */
    ImportPreviewVO previewImport(MultipartFile[] files);

    /**
     * 仅重传失败行：把前端（可能已编辑）回传的字段键值表当作病历重新入库。
     *
     * 复用导入同一套映射 / 去重 / 批量插入约定，便于用户修正后重传失败的那几条，
     * 而不必重传整份文件。
     *
     * @param rows 每行的「字段名 → 文本」表（字段名与前端失败明细的 row 一致）
     * @return 成功/失败条数与失败明细
     */
    ImportSummaryVO importRows(List<Map<String, String>> rows);

    /**
     * 单条新增病历。
     *
     * @param dto 21 个原始字段，登记号必填
     * @return id=新病历ID
     */
    CreateRecordVO createRecord(CreateRecordDTO dto);

    /**
     * 只读查看病历原始数据。
     *
     * @param recordId 病历ID
     * @return 21 原始字段 + 结构化数据 + 评分；不存在返回 {@code null}，越权抛 ForbiddenException
     */
    RawRecordVO getRawRecord(String recordId);

    /**
     * 修改病历：结构化数据，或 21 个原始字段中的任意几项（部分更新）。
     *
     * 只认原始字段名与 {@code structuredData} 两类键；改原文会重算去重哈希并留操作日志。
     *
     * @param recordId 病历ID
     * @param body     structuredData 与（或）要改的原始字段
     * @return 真正落库的字段名（含 {@code structuredData}）；没变的字段不返回，供审计写「改了什么」
     */
    List<String> updateRecord(String recordId, Map<String, Object> body);

    /**
     * 按 ID 批量删除病历。
     *
     * @param dto ids=待删除的病历ID集合
     * @return deletedCount=实际删除条数
     */
    DeleteRecordsVO deleteRecords(DeleteRecordsDTO dto);

    /**
     * 按筛选范围批量删除病历。
     *
     * @param filters 范围条件，至少一项非空
     * @return deletedCount=实际删除条数
     */
    DeleteRecordsVO deleteByFilter(FiltersDTO filters);

    /**
     * 多条件分页查询。
     *
     * @param dto 查询条件与分页参数，先数据域再用户筛选
     * @return total=总条数；records=当前页摘要列表
     */
    SearchVO searchRecords(SearchDTO dto);

    /**
     * 只统计筛选范围内的病历总数（与 {@link #searchRecords} 同一 wrapper 数据域约定），
     * 供「只要 total」的调用替换 {@code pageSize=1} —— 后者同样会附带一次全表排序
     * （性能审查 ，4 万行下 filesort 是全列表查询的主要成本）。
     *
     * @param dto 检索请求（仅消费筛选条件，page / pageSize 忽略）
     * @return 命中总数
     */
    long countMatched(SearchDTO dto);
}

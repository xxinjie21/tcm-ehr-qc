package com.tcm.ehr.controller;

import com.tcm.ehr.common.exception.ApiCode;
import org.springframework.web.bind.annotation.RequestMapping;
import com.tcm.ehr.common.domain.Result;
import com.tcm.ehr.common.exception.ResourceNotFoundException;
import jakarta.validation.Valid;
import com.tcm.ehr.common.utils.OperationLogger;
import com.tcm.ehr.domain.dto.CreateRecordDTO;
import com.tcm.ehr.domain.dto.DeleteRecordsDTO;
import com.tcm.ehr.domain.dto.FiltersDTO;
import com.tcm.ehr.domain.dto.SearchDTO;
import com.tcm.ehr.domain.vo.CreateRecordVO;
import com.tcm.ehr.domain.vo.DeleteRecordsVO;
import com.tcm.ehr.domain.vo.ImportPreviewVO;
import com.tcm.ehr.domain.vo.ImportTaskVO;
import com.tcm.ehr.domain.vo.RawRecordVO;
import com.tcm.ehr.domain.vo.SearchVO;
import com.tcm.ehr.service.IRecordService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

/**
 * 病历数据：批量导入、单条新增、原始查看、修改、删除、多条件查询。
 *
 * 导入进度查询按 LogController 之外的审计链路处理；写操作统一记入操作日志。
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/records")
public class RecordController {

    private final IRecordService recordService;
    private final OperationLogger operationLogger;

    /**
     * 批量导入病历文件。
     *
     * 【权限：登录即可】单文件 ≤50MB、单次 ≤20 个；21 字段全一致的记录视为重复并跳过。
     *
     * @param files       病历文件（.xlsx/.xls）
     * @param autoExtract 是否在导入后自动投递结构化解析任务
     * @return taskId=导入任务ID；summary=本轮成功/失败条数与失败明细
     */
    @PostMapping("/import")
    public Result<ImportTaskVO> importRecords(@RequestParam("files") MultipartFile[] files,
                                              @RequestParam(value = "autoExtract", defaultValue = "false") boolean autoExtract) {
        // 1. 导入并逐行给失败原因 2. 留痕（含是否已提交后台解析）
        ImportTaskVO vo = recordService.importRecords(files, autoExtract);
        operationLogger.log("病历导入", "文件" + files.length + "个",
                "成功" + vo.getSummary().getSuccess() + "条，失败" + vo.getSummary().getFailed() + "条"
                        + (vo.getAutoExtractTaskId() == null ? "" : "，已提交后台解析"));
        return Result.ok(vo);
    }

    /**
     * 导入预演：解析 + 查重，**不写库**。
     *
     * 【权限：登录即可】与导入同一入参（files，单次 ≤20 个、单文件 ≤50MB），
     * 供前端在真正导入前把每行状态（可入库 / 重复 / 解析失败）摆给用户看。
     *
     * @return 有效 / 重复 / 失败计数与前若干行明细（问题行优先）
     */
    @PostMapping("/import/preview")
    public Result<ImportPreviewVO> previewImport(@RequestParam("files") MultipartFile[] files) {
        return Result.ok(recordService.previewImport(files));
    }

    /**
     * 仅重传失败行。
     *
     * 【权限：登录即可】把（可能已编辑的）失败行按导入同一套口径重新入库，
     * 免去重传整份文件。每行为「字段名 → 文本」，字段名与失败明细里的 row 一致。
     *
     * @param rows 失败行集合
     * @return summary=本轮成功/失败条数与失败明细
     */
    @PostMapping("/import-rows")
    public Result<com.tcm.ehr.domain.vo.ImportSummaryVO> importRows(
            @RequestBody java.util.List<Map<String, String>> rows) {
        com.tcm.ehr.domain.vo.ImportSummaryVO summary = recordService.importRows(rows);
        operationLogger.log("病历重传失败行", rows == null ? "0行" : rows.size() + "行",
                "成功" + summary.getSuccess() + "条，失败" + summary.getFailed() + "条");
        return Result.ok(summary);
    }

    /**
     * 单条新增病历。
     *
     * 【权限：登录即可】
     *
     * @param dto 21 字段原始记录，登记号必填；字段级校验由 @Valid 触发
     * @return id=新病历ID
     */
    @PostMapping("")
    public Result<CreateRecordVO> createRecord(@Valid @RequestBody CreateRecordDTO dto) {
        CreateRecordVO vo = recordService.createRecord(dto);
        // 留痕：导入 / 修改 / 删除都记了日志，唯独单条新增漏了 —— 实测新增一条病历后
        // operation_log 里查不到任何记录（审计页按「病历」追不到这条数据是怎么进来的）。
        // 日期 2026-12-03 全链路实操发现，补齐。
        operationLogger.logOnObject("新增病历", vo.getId(),
                "登记号：" + dto.getRegistrationNo(), "record", vo.getId());
        return Result.ok("新增成功", vo);
    }

    /**
     * 查看病历原始数据。
     *
     * 【权限：登录即可 + 数据域】21 个原始字段只读，附结构化数据与评分结果；不存在返回 404。
     *
     * @param recordId 病历ID
     * @return 21 原始字段 + structuredData + score/grade
     */
    @GetMapping("/raw/{recordId}")
    public Result<RawRecordVO> rawRecord(@PathVariable String recordId) {
        // 1. 取原始数据；不存在与无权限都归为 404：数据域过滤在 service 内完成，不泄露"存在但看不到"
        RawRecordVO vo = recordService.getRawRecord(recordId);
        if (vo == null) {
            throw new ResourceNotFoundException(ApiCode.NOT_FOUND, "病历不存在");
        }
        return Result.ok(vo);
    }

    /**
     * 修改病历：结构化数据，或 21 个原始字段中的任意几项。
     *
     * 【权限：登录即可 + 数据域】只认原始字段名与 structuredData 两类键，
     * orgId / score / grade 这类派生或权限字段提交即 400。原文按提交的列写库并重算去重哈希。
     *
     * 入参是「部分更新」语义的有序 Map，所以无法用 Bean Validation，校验在 service 内做。
     *
     * @param recordId 病历ID
     * @param body     structuredData 与（或）要改的原始字段
     * @return 无数据体，仅成功标记
     */
    @PutMapping("/{recordId}")
    public Result<Void> updateRecord(@PathVariable String recordId, @RequestBody Map<String, Object> body) {
        // 1. 入口守卫：空体直接拒，避免空更新被当成成功
        if (body == null || body.isEmpty()) {
            throw new IllegalArgumentException("请提交要修改的内容");
        }
        // 2. 结构校验（白名单 / 字段级）与落库都在 service
        recordService.updateRecord(recordId, body);
        // 3. 留痕：改了什么病历、动了哪些字段必须可查。
        //    对标 D3：带上对象标识，这样病历详情页才能查出「这条病历被谁改过」，
        //    而不是让人去审计页翻「病历修改」再肉眼比对 detail。
        operationLogger.logOnObject("病历修改", recordId,
                "修改字段：" + String.join("、", body.keySet()), "record", recordId);
        return Result.ok("修改成功", null);
    }

    /**
     * 按 ID 批量删除病历。
     *
     * 【权限：登录即可】先清复核任务再删，避免外键约束失败。
     * 数据域在 service 内先行过滤：请求体里不属于当前组的 id 会被剔除，不计入删除数。
     *
     * @param dto ids=待删除的病历ID集合
     * @return deletedCount=实际删除条数
     */
    @DeleteMapping("")
    public Result<DeleteRecordsVO> deleteRecords(@Valid @RequestBody DeleteRecordsDTO dto) {
        // 1. 删（service 内先按数据域过滤，再清复核任务、删病历）
        DeleteRecordsVO vo = recordService.deleteRecords(dto);
        // 2. 留痕：请求条数与实际删除条数分开记，跨组尝试才看得出来
        operationLogger.log("病历删除",
                "请求" + dto.ids().size() + "条 / 实际删除" + vo.getDeletedCount() + "条", null);
        return Result.ok("删除成功", vo);
    }

    /**
     * 按筛选范围批量删除病历。
     *
     * 【权限：登录即可】条件全空时拒绝，避免误删全库。
     *
     * @param filters department/dateRange/pattern/grade，至少一项非空
     * @return deletedCount=实际删除条数
     */
    @PostMapping("/delete-by-filter")
    public Result<DeleteRecordsVO> deleteByFilter(@Valid @RequestBody FiltersDTO filters) {
        // 1. 按范围删；条件全空会被 service 拒绝（防误删全库）2. 留痕
        DeleteRecordsVO vo = recordService.deleteByFilter(filters);
        // 2. 留痕要写明范围是否跨机构：管理员「看全部」时这条会把全部机构一起删掉，
        // 日志里只写「按范围」事后看不出影响面
        operationLogger.log("病历删除", "按范围", "共" + vo.getDeletedCount() + "条"
                + (com.tcm.ehr.common.utils.RequestUtils.viewAllOrgs() ? "（全部机构）" : ""));
        return Result.ok("删除成功", vo);
    }

    /**
     * 多条件分页查询病历。
     *
     * 【权限：登录即可 + 数据域】按当前组织过滤。
     *
     * @param dto 查询条件与分页参数
     * @return total=总条数；records=当前页摘要列表
     */
    @PostMapping("/search")
    public Result<SearchVO> search(@Valid @RequestBody SearchDTO dto) {
        return Result.ok(recordService.searchRecords(dto));
    }

    /**
     * 只返回筛选范围内的病历总数。
     *
     * 【权限：登录即可】与 {@link #search} 同一数据域 / 筛选口径，只 COUNT 不
     * SELECT —— 供「只要 total」的调用替换 {@code pageSize=1}（后者会附带一次
     * 全表排序，4 万行下是列表查询的主要成本，见性能审查 P1-5）。
     *
     * @param dto 查询条件（page / pageSize 忽略）
     * @return 命中总数
     */
    @PostMapping("/count")
    public Result<Long> count(@RequestBody(required = false) SearchDTO dto) {
        return Result.ok(recordService.countMatched(dto));
    }
}

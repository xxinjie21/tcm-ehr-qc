package com.tcm.ehr.controller;

import com.tcm.ehr.common.api.ApiCode;
import org.springframework.web.bind.annotation.RequestMapping;
import com.tcm.ehr.common.api.Result;
import com.tcm.ehr.common.api.ResourceNotFoundException;
import jakarta.validation.Valid;
import com.tcm.ehr.common.infra.OperationLogger;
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

import java.util.List;
import java.util.Map;
import com.tcm.ehr.common.web.RequestUtils;
import com.tcm.ehr.domain.vo.ImportSummaryVO;

        /**
         * 病历数据：批量导入、单条新增、原始查看、修改、删除、多条件查询。
         *
         * 导入进度查询按 LogController 之外的审计链路处理；写操作统一记入操作日志。
         *
         * <pre>
         * 前端页面：病历数据 /records、病历详情弹窗、复核提交
         * 数据表：records、review_task、operation_log
         * 接口一览（方法 / 请求 / 路径）：
         *   importRecords                 POST   /api/records/import
         *   previewImport                 POST   /api/records/import/preview
         *   importRows                    POST   /api/records/import-rows
         *   createRecord                  POST   /api/records
         *   rawRecord                     GET    /api/records/raw/{recordId}
         *   updateRecord                  PUT    /api/records/{recordId}
         *   deleteRecords                 DELETE /api/records
         *   deleteByFilter                POST   /api/records/delete-by-filter
         *   search                        POST   /api/records/search
         *   count                         POST   /api/records/count
         * </pre>
         */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/records")
public class RecordController {

    private final IRecordService recordService;
    private final OperationLogger operationLogger;

    /** 导入 Excel 病历，可以选择导入后立刻抽取 */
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

    /** 导入前先看看文件会被解析成什么样，不存库 */
    @PostMapping("/import/preview")
    public Result<ImportPreviewVO> previewImport(@RequestParam("files") MultipartFile[] files) {
        return Result.ok(recordService.previewImport(files));
    }

    /** 前端已经把 Excel 解析好了，直接把这些行存进来 */
    @PostMapping("/import-rows")
    public Result<ImportSummaryVO> importRows(
            @RequestBody List<Map<String, String>> rows) {
        ImportSummaryVO summary = recordService.importRows(rows);
        operationLogger.log("病历重传失败行", rows == null ? "0行" : rows.size() + "行",
                "成功" + summary.getSuccess() + "条，失败" + summary.getFailed() + "条");
        return Result.ok(summary);
    }

    /** 手工录入一条病历 */
    @PostMapping("")
    public Result<CreateRecordVO> createRecord(@Valid @RequestBody CreateRecordDTO dto) {
        CreateRecordVO vo = recordService.createRecord(dto);
        // 留痕：导入 / 修改 / 删除都有日志，单条新增同样要记 —— 否则审计页按「病历」
        // 追不到这条数据是怎么进来的。
        operationLogger.logOnObject("新增病历", vo.getId(),
                "登记号：" + dto.getRegistrationNo(), "record", vo.getId());
        return Result.ok("新增成功", vo);
    }

    /** 取病历的原文，给编辑框用 */
    @GetMapping("/raw/{recordId}")
    public Result<RawRecordVO> rawRecord(@PathVariable String recordId) {
        // 1. 取原始数据；不存在与无权限都归为 404：数据域过滤在 service 内完成，不泄露"存在但看不到"
        RawRecordVO vo = recordService.getRawRecord(recordId);
        if (vo == null) {
            throw new ResourceNotFoundException(ApiCode.NOT_FOUND, "病历不存在");
        }
        return Result.ok(vo);
    }

    /** 修改病历内容，同时留一份修改记录 */
    @PutMapping("/{recordId}")
    public Result<Void> updateRecord(@PathVariable String recordId, @RequestBody Map<String, Object> body) {
        // 1. 入口守卫：空体直接拒，避免空更新被当成成功
        if (body == null || body.isEmpty()) {
            throw new IllegalArgumentException("请提交要修改的内容");
        }
        // 2. 结构校验（白名单 / 字段级）与写入数据库都在 service；它回传真正落库的字段名
        List<String> touched = recordService.updateRecord(recordId, body);
        // 3. 留痕：改了什么病历、动了哪些字段必须可查。
        // 对标 D3：带上对象标识，这样病历详情页才能查出「这条病历被谁改过」，
        // 而不是让人去审计页翻「病历修改」再肉眼比对 detail。
        // 字段列表取 service 比对出的差异，不取请求体的 keySet ——
        // 编辑页提交的是 21 个字段整包，按 keySet 记就变成「21 个字段全列」，看不出改了什么。
        String detail = touched.isEmpty()
                ? "无字段变动"
                : "修改字段：" + String.join("、", touched)
                + (touched.size() > 1 ? "（共 " + touched.size() + " 项）" : "");
        operationLogger.logOnObject("病历修改", recordId, detail, "record", recordId);
        return Result.ok("修改成功", null);
    }

    /** 按 ID 删除病历 */
    @DeleteMapping("")
    public Result<DeleteRecordsVO> deleteRecords(@Valid @RequestBody DeleteRecordsDTO dto) {
        // 1. 删（service 内先按数据域过滤，再清复核任务、删病历）
        DeleteRecordsVO vo = recordService.deleteRecords(dto);
        // 2. 留痕：请求条数与实际删除条数分开记，跨组尝试才看得出来。
        // 单条删除带对象标识（审计页「关联对象」能点回病历），多条把 ID 写进明细、最多列 10 个 ——
        // 只记条数的话，事后不知道删了哪条。
        List<String> ids = dto.ids();
        String detail = "请求" + ids.size() + "条 / 实际删除" + vo.getDeletedCount() + "条"
                + (ids.size() == 1 ? "；ID：" + ids.get(0)
                : "；ID：" + String.join("、", ids.subList(0, Math.min(10, ids.size())))
                + (ids.size() > 10 ? " 等" + ids.size() + "条" : ""));
        if (ids.size() == 1) {
            operationLogger.logOnObject("病历删除", ids.get(0), detail, "record", ids.get(0));
        } else {
            operationLogger.log("病历删除", "按ID删除", detail);
        }
        return Result.ok("删除成功", vo);
    }

    /** 按筛选条件批量删除病历 */
    @PostMapping("/delete-by-filter")
    public Result<DeleteRecordsVO> deleteByFilter(@Valid @RequestBody FiltersDTO filters) {
        // 1. 按范围删；条件全空会被 service 拒绝（防误删全库）2. 留痕
        DeleteRecordsVO vo = recordService.deleteByFilter(filters);
        // 2. 留痕要写明范围是否跨机构：管理员「看全部」时这条会把全部机构一起删掉，
        // 日志里只写「按范围」事后看不出影响面
        operationLogger.log("病历删除", "按范围", "共" + vo.getDeletedCount() + "条"
                + (RequestUtils.viewAllOrgs() ? "（全部机构）" : ""));
        return Result.ok("删除成功", vo);
    }

    /** 分页查病历 */
    @PostMapping("/search")
    public Result<SearchVO> search(@Valid @RequestBody SearchDTO dto) {
        return Result.ok(recordService.searchRecords(dto));
    }

    /** 查按这个条件一共能查出多少条 */
    @PostMapping("/count")
    public Result<Long> count(@RequestBody(required = false) SearchDTO dto) {
        return Result.ok(recordService.countMatched(dto));
    }
}

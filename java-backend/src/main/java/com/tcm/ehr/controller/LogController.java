package com.tcm.ehr.controller;

import org.springframework.web.bind.annotation.RequestMapping;
import com.tcm.ehr.common.infra.PageSizeGuard;
import com.tcm.ehr.common.api.Result;
import com.tcm.ehr.service.ILogService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

        /**
         * 操作日志审计：分页查询、类型选项、CSV 导出。
         *
         * §七 L3：归档清理（{@code POST /api/logs/purge}）已删 —— 日志只增不删，
         * 无界增长为已知未闭环项，清理只能由运维人工归档。
         *
         * 数据源唯一：operation_log 表。§七 L2 起不再有文件副本，
         * 导出与查询都直接读库。
         *
         * <pre>
         * 前端页面：审计日志 /audit-log、病历详情「活动」页签
         * 数据表：operation_log
         * 接口一览（方法 / 请求 / 路径）：
         *   logs                          GET    /api/logs
         *   byObject                      GET    /api/logs/by-object
         *   actions                       GET    /api/logs/actions
         *   export                        GET    /api/logs/export
         * </pre>
         */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/logs")
public class LogController {

    private final ILogService logService;

    /** 分页查操作日志 */
    @GetMapping("")
    public Result<Map<String, Object>> logs(@RequestParam(required = false) String action,
                                            @RequestParam(required = false) String keyword,
                                            @RequestParam(required = false) String operator,
                                            @RequestParam(required = false) String startTime,
                                            @RequestParam(required = false) String endTime,
                                            @RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "10") int pageSize) {
        return Result.ok(logService.page(action, keyword, operator, startTime, endTime, page,
                PageSizeGuard.clamp(pageSize)));
    }

    /** 查某条病历或某个词典上发生过哪些操作 */
    @GetMapping("/by-object")
    public Result<Map<String, Object>> byObject(@RequestParam String objectType,
                                                @RequestParam String objectId,
                                                @RequestParam(defaultValue = "1") int page,
                                                @RequestParam(defaultValue = "20") int pageSize) {
        if (objectType.isBlank() || objectId.isBlank()) {
            throw new IllegalArgumentException("缺少对象标识");
        }
        return Result.ok(logService.pageByObject(objectType, objectId, page,
                PageSizeGuard.clamp(pageSize)));
    }

    /** 列出系统里有哪些操作类型，给筛选下拉框用 */
    @GetMapping("/actions")
    public Result<List<String>> actions() {
        return Result.ok(logService.actions());
    }

    /** 把操作日志导出成 CSV 文件 */
    @GetMapping("/export")
    public ResponseEntity<byte[]> export(@RequestParam(required = false) String action,
                                         @RequestParam(required = false) String keyword,
                                         @RequestParam(required = false) String operator,
                                         @RequestParam(required = false) String startTime,
                                         @RequestParam(required = false) String endTime) {
        byte[] content = logService.exportCsv(action, keyword, operator, startTime, endTime);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=audit-logs.csv")
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .body(content);
    }
}

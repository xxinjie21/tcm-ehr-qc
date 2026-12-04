package com.tcm.ehr.controller;

import com.tcm.ehr.common.web.GlobalExceptionHandler;


import com.tcm.ehr.common.infra.PageSizeGuard;
import com.tcm.ehr.common.api.Result;
import com.tcm.ehr.common.infra.OperationLogger;
import com.tcm.ehr.domain.dto.FiltersDTO;
import com.tcm.ehr.domain.dto.ReviewDTO;
import com.tcm.ehr.domain.vo.ReviewResultVO;
import com.tcm.ehr.domain.vo.ReviewStatsVO;
import com.tcm.ehr.domain.vo.ReviewTasksVO;
import com.tcm.ehr.service.IReviewService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;

        /**
         * 人工复核：待复核任务列表 + 人工校正提交。
         *
         * 超时只在前端高亮，没有定时任务、不会自动流转。
         *
         * <pre>
         * 前端页面：人工复核 /review
         * 数据表：review_task、records
         * 接口一览（方法 / 请求 / 路径）：
         *   tasks                         GET    /api/review/tasks
         *   countStats                    GET    /api/review/tasks/count
         *   review                        POST   /api/records/{recordId}/review
         *   reject                        POST   /api/records/{recordId}/reject
         * </pre>
         */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class ReviewController {

    private final IReviewService reviewService;
    private final OperationLogger operationLogger;

    /** 分页列出待复核的任务 */
    @GetMapping("/review/tasks")
    public Result<ReviewTasksVO> tasks(@RequestParam(defaultValue = "1") Integer page,
                                       @RequestParam(defaultValue = "20") Integer pageSize,
                                       @RequestParam(required = false) String status,
                                       @RequestParam(required = false) Boolean overdueOnly,
                                       @RequestParam(required = false) Boolean excludeOverdue,
                                       @RequestParam(required = false) String department,
                                       @RequestParam(required = false) String start,
                                       @RequestParam(required = false) String end,
                                       @RequestParam(required = false) String importStart,
                                       @RequestParam(required = false) String importEnd) {
        return Result.ok(reviewService.listTasks(page, PageSizeGuard.clamp(pageSize), status, overdueOnly,
                excludeOverdue, filters(department, start, end, importStart, importEnd)));
    }

    /** 统计各状态的复核任务有多少条 */
    @GetMapping("/review/tasks/count")
    public Result<ReviewStatsVO> countStats(@RequestParam(required = false) String department,
                                            @RequestParam(required = false) String start,
                                            @RequestParam(required = false) String end,
                                            @RequestParam(required = false) String importStart,
                                            @RequestParam(required = false) String importEnd) {
        return Result.ok(reviewService.countStats(
                filters(department, start, end, importStart, importEnd)));
    }

    /** 把页面上传的筛选条件拼成一个查询对象 */
    private FiltersDTO filters(String department, String start, String end,
                               String importStart, String importEnd) {
        // 1. 科室直接搬
        FiltersDTO f = new FiltersDTO();
        f.setDepartment(department);
        // 2. 时间要上下界同时存在才生效：只给一端会被当成"从某时到最新"，那不是用户的意思
        if (start != null && !start.isBlank() && end != null && !end.isBlank()) {
            List<String> range = new ArrayList<>(2);
            range.add(start);
            range.add(end);
            f.setDateRange(range);
        }
        // 3. 导入时间（records.create_time）同理：与接诊时间是两个独立维度，可同时生效
        if (importStart != null && !importStart.isBlank() && importEnd != null && !importEnd.isBlank()) {
            List<String> importRange = new ArrayList<>(2);
            importRange.add(importStart);
            importRange.add(importEnd);
            f.setImportRange(importRange);
        }
        return f;
    }

    /** 复核通过：这条病历算合格 */
    @PostMapping("/records/{recordId}/review")
    public Result<ReviewResultVO> review(@PathVariable String recordId,
                                         @Valid @RequestBody(required = false) ReviewDTO dto) {
        // 1. 复核（dto 可空 = 不做人工修正，只重算）
        // 病历不存在与"复核记录不存在/已完结"共用 1006，由 GlobalExceptionHandler 统一转 404
        ReviewResultVO vo = reviewService.review(recordId, dto);
        // 2. 留痕：复核结论与评分必须可追溯
        String detail = "结果：" + vo.getStatus() + "，评分：" + vo.getScore();
        // 3. 复核意见随操作日志写入数据库：review_tasks 没有该列，日志是它唯一的去处
        String comment = dto == null ? null : dto.getComment();
        if (comment != null && !comment.isBlank()) {
            detail = detail + "，意见：" + comment.trim();
        }
        operationLogger.log("人工复核", recordId, detail);
        return Result.ok(vo);
    }

    /** 复核不通过：这条病历按无效处理 */
    @PostMapping("/records/{recordId}/reject")
    public Result<ReviewResultVO> reject(@PathVariable String recordId,
                                         @Valid @RequestBody(required = false) ReviewDTO dto) {
        ReviewResultVO vo = reviewService.reject(recordId, dto);
        String detail = "人工复核不通过：按无效隔离，作废未办结复核任务，保留原始数据";
        String comment = dto == null ? null : dto.getComment();
        if (comment != null && !comment.isBlank()) {
            detail = detail + "，原因：" + comment.trim();
        }
        operationLogger.logOnObject("复核不通过", recordId, detail, "record", recordId);
        return Result.ok(vo);
    }
}

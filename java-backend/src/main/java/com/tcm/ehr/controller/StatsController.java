package com.tcm.ehr.controller;

import com.tcm.ehr.common.infra.RecordFilter;

import com.tcm.ehr.common.api.Result;
import com.tcm.ehr.domain.dto.FiltersDTO;
import com.tcm.ehr.domain.dto.StatsDTO;
import com.tcm.ehr.service.IStatsService;
import com.tcm.ehr.domain.vo.OverviewVO;
import com.tcm.ehr.domain.vo.StandardizationReportVO;
import com.tcm.ehr.domain.vo.StatsAllVO;
import com.tcm.ehr.domain.vo.StatsVO;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import jakarta.validation.Valid;
import java.util.List;
import com.tcm.ehr.service.IStandardizationReportService;

        /**
         * 统计接口：首页指标卡、科室选项、看板一次拉取与扩展统计、按类型统计。
         *
         * 【权限：登录即可】但受组织数据域约束：管理员看全部，其余身份只看本组织。所有聚合都必须带数据域，
         * 漏一处就能读到跨组织的分级分布与词频。
         *
         * <pre>
         * 前端页面：首页看板 /dashboard、范围筛选条科室下拉
         * 数据表：records、dictionary_terms、review_task（只读聚合）
         * 接口一览（方法 / 请求 / 路径）：
         *   standardizationReport         GET    /api/stats/standardization-report
         *   overview                      GET    /api/stats/overview
         *   departments                   GET    /api/stats/departments
         *   all                           GET    /api/stats/all
         *   extra                         GET    /api/stats/extra
         * </pre>
         */
@RestController
@RequestMapping("/api/stats")
@RequiredArgsConstructor
public class StatsController {

    private final IStatsService statsService;

    private final IStandardizationReportService reportService;

    /** 生成标准化质量报告 */
    @GetMapping("/standardization-report")
    public Result<StandardizationReportVO> standardizationReport(
            @RequestParam(required = false) String department,
            @RequestParam(required = false) String start,
            @RequestParam(required = false) String end,
            @RequestParam(required = false) String importStart,
            @RequestParam(required = false) String importEnd) {
        return Result.ok(reportService.report(
                filters(department, start, end, null, importStart, importEnd)));
    }


    /** 首页那几个大数字 */
    @GetMapping("/overview")
    public Result<OverviewVO> overview(@RequestParam(required = false) String department,
                                       @RequestParam(required = false) String start,
                                       @RequestParam(required = false) String end) {
        return Result.ok(statsService.overview(filters(department, start, end, null, null, null)));
    }

    /** 列出所有科室名，给筛选下拉框用 */
    @GetMapping("/departments")
    public Result<List<String>> departments() {
        return Result.ok(statsService.departments());
    }

    /** 一次取回全部统计指标 */
    @GetMapping("/all")
    public Result<StatsAllVO> all(@RequestParam(required = false) String department,
                                  @RequestParam(required = false) String start,
                                  @RequestParam(required = false) String end,
                                  @RequestParam(required = false) String grade) {
        return Result.ok(statsService.all(filters(department, start, end, grade, null, null)));
    }

    /** 额外的统计：趋势和分布 */
    @GetMapping("/extra")
    public Result<StatsVO> extra(@RequestParam(required = false) String department,
                                 @RequestParam(required = false) String start,
                                 @RequestParam(required = false) String end,
                                 @RequestParam(required = false) String grade) {
        return Result.ok(statsService.extra(filters(department, start, end, grade, null, null)));
    }

    /** 按自定义条件统计 */
    @PostMapping
    public Result<StatsVO> stats(@Valid @RequestBody StatsDTO dto) {
        return Result.ok(statsService.stats(dto));
    }

    /**
     * GET 查询参数 → 统一的范围过滤对象（两个时间维度都需上下界同时存在）。
     *
     * 与 QcController.filters 同构：接诊时间与导入时间是独立维度、可同时生效。
     * overview / all / extra 不暴露导入时间，传 null 即「不限」（现状不变）。
     *
     * <p>包内可见（而非 private）只为单测能钉住「空白参数与空 DTO 摘要相同」这条缓存 key 约定；
     * 无实例状态，纯函数。</p>
     */
    static FiltersDTO filters(String department, String start, String end, String grade,
                              String importStart, String importEnd) {
        // 1. 两个标量条件直接搬
        // 空白归一成 null：语义上「没填」和「填了空串」等价（RecordFilter 用 notBlank 判），
        // 但对缓存 key 不等价 —— key 是 FiltersDTO 的 JSON 摘要，`{"department":""}` 与 `{}`
        // 是两把 key。前端清空筛选后发的正是 `department=`，不归一就会让「默认范围」请求
        // 永远命不中预热写好的那把 key（预热用的是空 DTO），白算一次全表。
        FiltersDTO f = new FiltersDTO();
        f.setDepartment(blankToNull(department));
        f.setGrade(blankToNull(grade));
        // 2. 时间要上下界同时存在才生效：只给一端会被当成"从某时到最新"，那不是用户的意思
        if (start != null && !start.isBlank() && end != null && !end.isBlank()) {
            List<String> range = new ArrayList<>(2);
            range.add(start);
            range.add(end);
            f.setDateRange(range);
        }
        // 3. 导入时间（records.create_time）同理：与接诊时间是两个独立维度，可同时生效
        if (importStart != null && !importStart.isBlank()
                && importEnd != null && !importEnd.isBlank()) {
            List<String> importRange = new ArrayList<>(2);
            importRange.add(importStart);
            importRange.add(importEnd);
            f.setImportRange(importRange);
        }
        return f;
    }

    /** 空的字符串当成没填 */
    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v;
    }
}

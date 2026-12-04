package com.tcm.ehr.controller;

import com.tcm.ehr.common.web.GlobalExceptionHandler;


import com.tcm.ehr.common.api.ApiCode;
import org.springframework.web.bind.annotation.RequestMapping;
import com.tcm.ehr.common.annotation.RequireRole;
import com.tcm.ehr.common.config.QcRuleSet;
import com.tcm.ehr.common.api.ForbiddenException;
import com.tcm.ehr.common.web.RequestUtils;
        // 组织级授权位已移除
import com.tcm.ehr.common.api.Result;
import com.tcm.ehr.common.api.ResourceNotFoundException;
import com.tcm.ehr.domain.dto.FiltersDTO;
import com.tcm.ehr.domain.dto.QcBatchDTO;
import com.tcm.ehr.domain.dto.QcScoreDTO;
import com.tcm.ehr.domain.vo.DeductionStatsVO;
import com.tcm.ehr.domain.vo.QcRulesVO;
import com.tcm.ehr.domain.vo.QcTaskVO;
import com.tcm.ehr.domain.vo.QcTasksVO;
import com.tcm.ehr.domain.vo.ScoreResultVO;
import com.tcm.ehr.service.IQcBatchService;
import com.tcm.ehr.service.IQcService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import jakarta.validation.Valid;
import java.util.List;

        /**
         * 质控：单条评分、批量重算，以及评分规则的读/写/重置与扣分聚合。
         *
         * 评分约定由 {@link QcRuleSet} 决定，判定不经过 LLM。
         *
         * <pre>
         * 前端页面：质控校验 /qc-check、病历详情「质控明细」页签
         * 数据表：qc_task、qc_rule、records
         * 接口一览（方法 / 请求 / 路径）：
         *   score                         POST   /api/qc/score
         *   submitScoreBatch              POST   /api/qc/score/batch
         *   scoreBatchStatus              GET    /api/qc/score/batch/{id}
         *   listScoreBatch                GET    /api/qc/score/batch
         *   cancelScoreBatch              POST   /api/qc/score/batch/{id}/cancel
         *   retryFailedScoreBatch         POST   /api/qc/score/batch/{id}/retry-failed
         *   rules                         GET    /api/qc/rules
         *   updateRules                   PUT    /api/qc/rules
         *   resetRules                    POST   /api/qc/rules/reset
         *   deductionStats                GET    /api/qc/deduction-stats
         * </pre>
         */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/qc")
public class QcController {

    private final IQcService qcService;
    private final IQcBatchService qcBatchService;

    /** 给一条病历打分，返回分数和每一项扣了多少分 */
    @PostMapping("/score")
    public Result<ScoreResultVO> score(@Valid @RequestBody QcScoreDTO dto) {
        return Result.ok(qcService.score(dto));
    }

    /** 提交批量质控任务，后台跑 */
    @PostMapping("/score/batch")
    public Result<QcTaskVO> submitScoreBatch(@Valid @RequestBody(required = false) QcBatchDTO dto) {
        return Result.ok("已提交，后台运行中", qcBatchService.submit(dto));
    }

    /** 查批量质控任务跑到哪一步了 */
    @GetMapping("/score/batch/{id}")
    public Result<QcTaskVO> scoreBatchStatus(@PathVariable String id) {
        // 1. 进度在表里；任务不存在与「任务被清理」同一表现
        QcTaskVO vo = qcBatchService.get(id);
        if (vo == null) {
            throw new ResourceNotFoundException(ApiCode.NOT_FOUND, "任务不存在");
        }
        return Result.ok(vo);
    }

    /** 列出批量质控任务 */
    @GetMapping("/score/batch")
    public Result<QcTasksVO> listScoreBatch() {
        return Result.ok(qcBatchService.list());
    }

    /** 取消批量质控任务 */
    @PostMapping("/score/batch/{id}/cancel")
    public Result<QcTaskVO> cancelScoreBatch(@PathVariable String id) {
        // 1. 不在 Controller 内 catch 拼错误体：任务不存在由 service 抛 ResourceNotFoundException，
        // 统一交给 GlobalExceptionHandler 转 404（全仓唯一错误体出口）
        return Result.ok("已取消", qcBatchService.cancel(id));
    }

    /** 只重跑失败的病历 */
    @PostMapping("/score/batch/{id}/retry-failed")
    public Result<QcTaskVO> retryFailedScoreBatch(@PathVariable String id) {
        return Result.ok("已提交，后台重试失败记录", qcBatchService.retryFailed(id));
    }

    /** 读当前使用的质控规则 */
    @GetMapping("/rules")
    public Result<QcRulesVO> rules() {
        return Result.ok(qcService.rules());
    }

    /** 保存质控规则，保存完就按新规则算分 */
    @PutMapping("/rules")
    public Result<QcRulesVO> updateRules(@Valid @RequestBody QcRuleSet rules) {
        requireRuleWrite();
        return Result.ok("规则已保存并生效", qcService.updateRules(rules));
    }

    /** 规则改乱了，恢复成默认值 */
    @PostMapping("/rules/reset")
    public Result<QcRulesVO> resetRules() {
        requireRuleWrite();
        return Result.ok("已恢复默认规则", qcService.resetRules());
    }

    /** 统计每个扣分项分别出现了多少次 */
    @GetMapping("/deduction-stats")
    public Result<DeductionStatsVO> deductionStats(
            @RequestParam(required = false) String department,
            @RequestParam(required = false) String start,
            @RequestParam(required = false) String end,
            @RequestParam(required = false) String grade,
            @RequestParam(required = false) String importStart,
            @RequestParam(required = false) String importEnd) {
        return Result.ok(qcService.deductionStats(
                filters(department, start, end, grade, importStart, importEnd)));
    }

    /** 把页面上传的筛选条件拼成一个查询对象 */
    private FiltersDTO filters(String department, String start, String end, String grade,
                               String importStart, String importEnd) {
        // 1. 两个标量条件直接搬
        FiltersDTO f = new FiltersDTO();
        f.setDepartment(department);
        f.setGrade(grade);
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

    /** 质控规则写门槛：本组组长。 */
    /** 只有组织负责人能改规则 */
    private void requireRuleWrite() {
        if (RequestUtils.isOrgOwner()) {
            return;
        }
        throw new ForbiddenException("无权修改本组织的质控规则（需本组组长）");
    }
}

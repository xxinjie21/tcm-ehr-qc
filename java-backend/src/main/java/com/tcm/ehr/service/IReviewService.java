package com.tcm.ehr.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.tcm.ehr.domain.dto.FiltersDTO;
import com.tcm.ehr.domain.dto.ReviewDTO;
import com.tcm.ehr.domain.po.ReviewTask;
import com.tcm.ehr.domain.vo.ReviewResultVO;
import com.tcm.ehr.domain.vo.ReviewStatsVO;
import com.tcm.ehr.domain.vo.ReviewTasksVO;
import com.tcm.ehr.common.api.ConcurrentOperationException;
import com.tcm.ehr.common.api.ResourceNotFoundException;

        /** 人工复核：任务列表与复核提交。 */
public interface IReviewService extends IService<ReviewTask> {

    /**
         * 查询待复核任务。
         *
         * @param page     页码
         * @param pageSize 每页条数
         * @param status   状态，为空表示不限
         * @param overdueOnly ：true 时只返回「已超期且仍待复核」的任务（worklist「只需我处理」）
         * @param excludeOverdue true 时排掉已超期的（只留未到截止时间的待复核任务）；
         *                       与 overdueOnly 互斥，overdueOnly 优先。看板/复核页的「待复核任务」
         *                       卡点进去看到的就是这批「现在还能按流程处理」的任务
         * @param scope    范围过滤（科室 / 接诊时间 / 导入时间，按关联病历收窄）；
         *                 可空或全空表示不限。review_tasks 本身没有这些列，
         *                 约定落在关联病历上（见实现注释）
         * @return total=总条数；tasks=任务列表
     */
    ReviewTasksVO listTasks(Integer page, Integer pageSize, String status, Boolean overdueOnly,
                            Boolean excludeOverdue, FiltersDTO scope);

    /**
     * 一次返回复核概览的三个数：待复核 / 已完成 / 待复核超期。
     *
     * 统计约定与 {@link #listTasks} 同一 wrapper 组装（未失效任务 + 数据域 + 范围），
     * 只 COUNT 不 SELECT：三次 {@code pageSize=1} 列表查询每次都会附带一次全表排序。
     * 三个数随范围联动：
     * 卡片是「点进去看到的那个队列」的入口，数字必须与点击后的列表一致。
     *
     * @param scope 范围过滤，与 {@link #listTasks} 同约定；可空表示不限
     * @return pending=待复核总数；done=已完成；overdue=待复核中已超期
     */
    ReviewStatsVO countStats(FiltersDTO scope);

    /**
     * 提交人工复核并自动重算分级。
     *
     * @param recordId 病历ID
     * @param dto      correctedData=校正后的结构化数据；remark=意见
     * @return status=复核后状态；score=重算得分
     * @throws ResourceNotFoundException 病历或复核任务不存在
     * @throws ConcurrentOperationException 读时指纹与服务端当前不一致
     */
    ReviewResultVO review(String recordId, ReviewDTO dto);

    /**
     * 复核不通过（人工复核页快捷入口）。
     *
     * 不通过原因选填（dto.comment），填写时由 Controller 写入对象级审计日志。
     * 语义与清洗隔离一致：物理记录保留，只把该病历标为「无效」并作废其未办结复核任务，
     * 随后不再参与统计、导出与再次复核。操作可追溯、可回滚（重新导入）。
     *
     * @param recordId 病历ID
     * @param dto      comment=不通过原因（选填，留痕）；fingerprint=读时指纹，非空时严格校验
     * @return status=无效；score=不通过前的分数
     */
    ReviewResultVO reject(String recordId, ReviewDTO dto);
}

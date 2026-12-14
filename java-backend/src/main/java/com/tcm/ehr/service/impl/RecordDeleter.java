package com.tcm.ehr.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.tcm.ehr.common.web.RequestUtils;
import com.tcm.ehr.common.infra.RecordFilter;
import com.tcm.ehr.common.infra.RecordKeyset;
import com.tcm.ehr.common.infra.TextUtil;
import com.tcm.ehr.domain.dto.DeleteRecordsDTO;
import com.tcm.ehr.domain.dto.FiltersDTO;
import com.tcm.ehr.domain.po.Record;
import com.tcm.ehr.domain.vo.DeleteRecordsVO;
import com.tcm.ehr.mapper.RecordMapper;
import com.tcm.ehr.mapper.ReviewTaskMapper;
import lombok.RequiredArgsConstructor;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import com.tcm.ehr.domain.po.ReviewTask;

        /**
         * 病历删除。
         *
         * 为什么先抽它：它是 `RecordServiceImpl` 里最自洽的一块 —— 三个私有方法
         * （filterAccessibleIds / doDelete / hasAnyFilter）与一个常量
         * DELETE_CHUNK 只服务于删除两条入口（按 ID、按范围），对外零依赖，
         * 且已经有 6 个测试用例后备（守卫 4 例 + 执行 2 例）。抽它风险最小、也最能验证抽取流程本身。
         *
         * 为什么 mappers 由调用方传入而不是构造注入：RecordServiceImpl 继承
         * MyBatis-Plus 的 ServiceImpl，它的 baseMapper 是 protected 字段、由框架
         * **构造之后**注入。如果这里构造注入，构造时拿到的会是 null。因此由调用方在**每次调用时**
         * 用 {@code getBaseMapper} 取当前值传进来 —— 顺带也让现有测试里「反射注入 baseMapper」
         * 的做法继续有效，抽取不会把既有安全网打掉。
         *
         * 三条从原代码带过来的规则，务必保持：
         * <ol>
         * - 先删子表再删主表：review_tasks.record_id 有外键指向 records.id，顺序反了会撞约束；
         * - 按范围删必须有筛选条件：否则就是删全库，直接拒绝；
         * - 请求体里的 id 不可信：按 ID 删只删「按数据域查得到」的那些，查不到的悄悄剔除。
         * </ol>
         */
@RequiredArgsConstructor
public class RecordDeleter {

    /** 分块大小：一条 IN 塞几万个 id 会让 SQL 慢到超时 */
    static final int DELETE_CHUNK = 500;

    private final RecordMapper baseMapper;
    private final ReviewTaskMapper reviewTaskMapper;

    /** 按 ID 删除：先按数据域过滤请求体里的 id，再交给 {@link #doDelete}。 */
    public DeleteRecordsVO deleteByIds(DeleteRecordsDTO dto) {
        // 1. 没选 id 直接拒：空删会悄悄「成功」，用户以为删掉了
        if (dto == null || dto.ids() == null || dto.ids().isEmpty()) {
            throw new IllegalArgumentException("未选择要操作的病历");
        }
        // 2. 请求体里的 id 不可信：别组的必须剔除
        List<String> accessible = filterAccessibleIds(dto.ids());
        // 3. 同一段删除逻辑
        return doDelete(accessible);
    }

    /** 按筛选范围删除：keyset 游标（翻页位置）分批「边取边删」，内存恒定 {@link #DELETE_CHUNK} 条 id。 */
    public DeleteRecordsVO deleteByFilter(FiltersDTO filters) {
        // 1. 必须至少有一个筛选条件，否则就是「删全库」
        if (!hasAnyFilter(filters)) {
            throw new IllegalArgumentException("请至少设置一个筛选条件，避免误删全库");
        }
        int deleted = 0;
        // 2. keyset 锚点：上一页末条 (visit_time, id)；前提 visit_time 非空（与既有排序约定一致）
        LocalDateTime cursorVt = null;
        String cursorId = null;
        boolean firstPage = true;
        while (true) {
            // 3. 每页从 RecordFilter.build 重建 wrapper（QueryWrapper.and 原地追加，复用会累积条件），
            // 只取 id（+ anchor 需要的 visit_time），build 已自带 ORDER BY visit_time DESC, id ASC
            QueryWrapper<Record> wrapper = RecordFilter.build(RequestUtils.currentOrgId(), filters);
            if (!firstPage) {
                RecordKeyset.anchorAfter(wrapper, cursorVt, cursorId);
            }
            List<Record> rows = baseMapper.selectList(wrapper
                    .select("id", "visit_time")
                    .last("LIMIT " + DELETE_CHUNK));
            if (rows.isEmpty()) {
                break;
            }
            // 4. 本页取到即删：先子表后主表，顺序不能反（review_tasks.record_id 有外键）
            List<String> chunk = rows.stream().map(Record::getId).toList();
            reviewTaskMapper.delete(new QueryWrapper<ReviewTask>().in("record_id", chunk));
            deleted += baseMapper.deleteBatchIds(chunk);
            // 5. 不满一页即到末尾
            if (rows.size() < DELETE_CHUNK) {
                break;
            }
            Record last = rows.get(rows.size() - 1);
            cursorVt = last.getVisitTime();
            cursorId = last.getId();
            firstPage = false;
        }
        DeleteRecordsVO vo = new DeleteRecordsVO();
        vo.setDeletedCount(deleted);
        return vo;
    }

    /** 按当前数据域筛出可访问的病历 id，供按 ID 删除做前置过滤。 */
    private List<String> filterAccessibleIds(List<String> ids) {
        List<String> accessible = new ArrayList<>();
        for (int i = 0; i < ids.size(); i += DELETE_CHUNK) {
            List<String> chunk = ids.subList(i, Math.min(i + DELETE_CHUNK, ids.size()));
            List<Record> rows = baseMapper.selectList(RecordFilter
                    .build(RequestUtils.currentOrgId(), new FiltersDTO())
                    .select("id")
                    .in("id", chunk));
            for (Record row : rows) {
                accessible.add(row.getId());
            }
        }
        return accessible;
    }

    /** 实际删除：先清外键依赖（review_tasks.record_id → records.id），再分块删病历 */
    private DeleteRecordsVO doDelete(List<String> ids) {
        DeleteRecordsVO vo = new DeleteRecordsVO();
        // 1. 空集合按删 0 条返回
        if (ids == null || ids.isEmpty()) {
            vo.setDeletedCount(0);
            return vo;
        }
        // 2. 分块删：一条 IN 塞几万个 id 会让 SQL 慢到超时
        int deleted = 0;
        for (int i = 0; i < ids.size(); i += DELETE_CHUNK) {
            List<String> chunk = ids.subList(i, Math.min(i + DELETE_CHUNK, ids.size()));
            // 3. 顺序不能反：先删子表再删主表，反了会撞外键
            reviewTaskMapper.delete(new QueryWrapper<ReviewTask>().in("record_id", chunk));
            deleted += baseMapper.deleteBatchIds(chunk);
        }
        vo.setDeletedCount(deleted);
        return vo;
    }

    /** 范围条件是否至少有一个（部门/证候/分级任一非空，或时间区间两端齐全） */
    private boolean hasAnyFilter(FiltersDTO f) {
        // 1. 没有条件对象就没有任何筛选
        if (f == null) {
            return false;
        }
        // 2. 时间区间两端都要有才算一个条件，缺一端就成了「从某时到最新」的误删范围
        boolean range = f.getDateRange() != null && f.getDateRange().size() == 2
                && !TextUtil.isBlank(f.getDateRange().get(0)) && !TextUtil.isBlank(f.getDateRange().get(1));
        // 2.1 导入时间同上：前端把它当筛选条件（「只删今天导入的这批」），
        // 后端不认就会出现「筛选条说按范围删、接口回『请至少设置一个筛选条件』」
        boolean importRange = f.getImportRange() != null && f.getImportRange().size() == 2
                && !TextUtil.isBlank(f.getImportRange().get(0)) && !TextUtil.isBlank(f.getImportRange().get(1));
        // 3. 任一维度非空即算有筛选（编号关键字也是筛选条件，且已进 WHERE，见 RecordFilter#andNoKeyword）
        return !TextUtil.isBlank(f.getDepartment()) || !TextUtil.isBlank(f.getGrade())
                || !TextUtil.isBlank(f.getKeyword()) || range || importRange;
    }
}

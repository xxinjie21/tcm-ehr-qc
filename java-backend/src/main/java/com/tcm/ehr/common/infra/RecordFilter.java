package com.tcm.ehr.common.infra;

import com.tcm.ehr.common.web.RequestUtils;


import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.tcm.ehr.domain.dto.FiltersDTO;
import com.tcm.ehr.domain.dto.SearchDTO;
import com.tcm.ehr.domain.po.Record;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 病历公共过滤：**数据域（行级权限）→ 用户筛选** 顺序固定、取交集。
 *
 * 所有病历读取（查询 / 原始查看 / 后续图谱等）统一走本工具，禁止在业务方法中手写 where，
 * 避免约定漂移与"筛选条件绕过数据域"的越权。
 *
 * 数据域 = 课题组（阶段 2）：权限维度是
 * {@code org_id = 当前用户的主组}，不是 grade（质控结论）。grade 只做业务筛选（供应商可选），
 * 不再影响任何一个人能看到哪些数据。
 *
 * 原设计的两个后果正是本次改造的动机：复核通过一份病历后会
 * 立刻失去访问它的权限；一次批量重算会批量翻转可见性。
 *
 * ⚠️ fail-closed 是本类最关键的一行：orgId 为空时必须生成返回空集的查询，
 * 而不能不加条件 —— 不加条件 = 看到全库 = 最严重的越权。
 */
public final class RecordFilter {

    /**
     * fail-closed 用的不可能值、与 records.id 的 UUID 不可能相等。它不是"这个 id 不存在"的东西，
     * 而是一个不可能被任何导入数据命中的值。
     */
    private static final String NO_GROUP_SENTINEL = "\u0000__no_group__";

    private RecordFilter() {
    }

    /** 按主组取数据域上下文（就是 {@link #currentOrgId} 的别名）。 */
    public static String currentOrgId() {
        return RequestUtils.currentOrgId();
    }

    /** 构建查询条件：先数据域、后用户筛选。 */
    public static QueryWrapper<Record> build(String orgId, SearchDTO dto) {
        QueryWrapper<Record> wrapper = new QueryWrapper<>();
        // 1. 数据域（行级权限）——必须先于用户筛选
        operatorScope(wrapper, orgId, RequestUtils.viewAllOrgs());

        // 2. 用户筛选（与数据域取交集，各条件之间取并集）
        if (dto != null) {
            if (notBlank(dto.getRegistrationNo())) {
                wrapper.like("registration_no", dto.getRegistrationNo().trim());
            }
            if (notBlank(dto.getOutpatientNo())) {
                wrapper.like("outpatient_no", dto.getOutpatientNo().trim());
            }
            andNoKeyword(wrapper, dto.getKeyword());
            if (notBlank(dto.getGender())) {
                wrapper.eq("gender", dto.getGender().trim());
            }
            if (notBlank(dto.getDepartment())) {
                wrapper.eq("department", dto.getDepartment().trim());
            }
            if (notBlank(dto.getDoctorId())) {
                wrapper.eq("doctor_id", dto.getDoctorId().trim());
            }
            if (notBlank(dto.getGrade())) {
                wrapper.eq("grade", dto.getGrade().trim());
            }
            if (notBlank(dto.getStatus())) {
                wrapper.eq("status", dto.getStatus().trim());
            }
            applyRange(wrapper, "visit_time", dto.getDateRange());
            // 3. 导入时间区间（records.create_time）：与就诊时间是两个独立维度，可同时生效取交集。
            // 判据与上一条完全一致 —— 两端齐全才成立，含首尾两天（补 00:00:00 / 23:59:59）。
            applyRange(wrapper, "create_time", dto.getImportRange());
            // 4. 仅未解析：structured_data 为 SQL NULL（用 IS NULL —— 该列是 JSON 类型，不能与 '' 比较）
            andOnlyUnparsed(wrapper, dto.getOnlyUnparsed());
        }
        // 5. 排序键取列表实际展示的那一列（visit_time 接诊时间）：它分布真实（2019~2025），
        // 可走 idx_department_visit_time；create_time 在批量导入/灌库场景下大量同值
        // （500 条演示数据只有 1 个不同值），排出来是 UUID 序，对用户等于随机。
        // 次级键 id 不能省：visit_time 大量同值时，LIMIT/OFFSET 分页在页边界会重复取或漏取
        // （批任务据此累加分级计数，重复取到的还会被批内判重扣分）
        //                                      
        // 用户可排序：白名单三列，未命中/未传一律回落上面的默认序。
        // 注入串（sortBy=id); DROP...）会被白名单挡掉 → 走默认序，不拼接、不报错。
        String sortCol = sortColumn(dto == null ? null : dto.getSortBy());
        if (sortCol == null) {
            wrapper.orderByDesc("visit_time").orderByAsc("id");
        } else {
            String so = dto.getSortOrder() == null ? "" : dto.getSortOrder().trim();
            // 6. 方向：只认 asc / desc，其余（含空、含非法值）取该列默认方向
            boolean desc = "asc".equalsIgnoreCase(so) ? false
                    : ("desc".equalsIgnoreCase(so) ? true : !"registration_no".equals(sortCol));
            // 7. 次级键 id 与**索引扫描方向**一致，游标翻页只顺着索引走一遍：
            // score / visit_time 走 (org_id, <col> DESC, id ASC) 索引 →
            // 列 desc 正扫 = id ASC；列 asc 反扫 = id DESC。
            // registration_no 走 (org_id, registration_no, id) 升序索引 →
            // 列 asc 正扫 = id ASC；列 desc 反扫 = id DESC。
            // 无论哪条路径，(列, id) 都是严格全序 —— 分页页边界不重不漏。
            boolean idAsc = "registration_no".equals(sortCol) ? !desc : desc;
            // 8. ⚠️ 显式用 orderByDesc/orderByAsc 而非 orderBy(boolean, String)：
            // MP 里后者是 orderBy(boolean condition, R... columns) 的 varargs 重载，
            // boolean 会被当成 condition —— 传 false 时排序会整体不生效。
            if (desc) {
                wrapper.orderByDesc(sortCol);
            } else {
                wrapper.orderByAsc(sortCol);
            }
            if (idAsc) {
                wrapper.orderByAsc("id");
            } else {
                wrapper.orderByDesc("id");
            }
        }
        return wrapper;
    }

    /**
     * 排序列白名单：key=入参（含驼峰别名），value=真实列名。
     * 只认这三列 —— 其余一律返回 null（回落默认序）。新增可排序列时先补对应
     * {@code (org_id, <col> [方向], id)} 复合索引，再加这里。
     */
    private static final Map<String, String> SORT_WHITELIST = Map.of(
            "score", "score",
            "visit_time", "visit_time",
            "visitTime", "visit_time",
            "registration_no", "registration_no",
            "registrationNo", "registration_no");

    /** 排序键转数据库列名 */
    private static String sortColumn(String sortBy) {
        if (sortBy == null) {
            return null;
        }
        return SORT_WHITELIST.get(sortBy.trim());
    }

    /** 仅未解析过滤：{@code structured_data IS NULL}（缺省/为 false 不加条件）。 */
    private static void andOnlyUnparsed(QueryWrapper<Record> wrapper, Boolean onlyUnparsed) {
        if (Boolean.TRUE.equals(onlyUnparsed)) {
            wrapper.isNull("structured_data");
        }
    }

    /** 编号关键字：登记号 或 门诊号 命中即可（两列取或，不能各给一列变成「与」）。 */
    private static void andNoKeyword(QueryWrapper<Record> wrapper, String keyword) {
        if (notBlank(keyword)) {
            String kw = keyword.trim();
            wrapper.and(q -> q.like("registration_no", kw).or().like("outpatient_no", kw));
        }
    }

    /** 仅未清洗：{@code governed = 0}。 */
    private static void andOnlyUncleaned(QueryWrapper<Record> wrapper, Boolean onlyUncleaned) {
        if (Boolean.TRUE.equals(onlyUncleaned)) {
            wrapper.eq("governed", 0);
        }
    }

    /** 数据域（行级权限）：限当前主组；无组时返回空集。 */
    private static void operatorScope(QueryWrapper<Record> wrapper, String orgId, boolean viewAllOrgs) {
        // 1. 管理员看全部：明确「不加组织条件」。
        // ⚠️ 这里必须靠独立的 viewAllOrgs 标记判断，**不能**写成
        // 「orgId 为空就不加条件」——  之后 orgId 为空是 fail-closed
        // （查不到任何数据），那样会让「看全部」变成「什么都看不到」，
        // 是个方向相反、很难一眼看出的 bug。
        if (viewAllOrgs) {
            return;
        }
        if (orgId == null || orgId.isBlank()) {
            wrapper.eq("id", NO_GROUP_SENTINEL);
            return;
        }
        wrapper.eq("org_id", orgId.trim());
    }

    /** 查询前的越权自检：当前用户是否能看这条病历。 */
    public static boolean canAccess(Record record) {
        if (record == null) {
            return false;
        }
        // 1. 管理员「看全部」时不加组织条件，与 operatorScope 同一约定 ——
        // 少了这一条，管理员在列表里看得到他组病历、点开详情却是 404（三处约定互斥）
        if (RequestUtils.viewAllOrgs()) {
            return record.getOrgId() != null;
        }
        String orgId = currentOrgId();
        // 2. 无组 → 一条也看不到（与 operatorScope 同一约定）
        if (orgId == null || orgId.isBlank()) {
            return false;
        }
        // 3. 记录本身就无组（迁移未执行）→ 也看不到
        String recordOrgId = record.getOrgId();
        return recordOrgId != null && orgId.equals(recordOrgId.trim());
    }

    /** 把「无类型 Map」形态的 filters 翻译成 {@link FiltersDTO}。 */
    public static FiltersDTO fromMap(Map<String, Object> filters) {
        // 1. 无 filters 给空 DTO（= 不限范围）
        FiltersDTO filterDto = new FiltersDTO();
        if (filters == null) {
            return filterDto;
        }
        // 2. 三个标量条件逐个翻译
        filterDto.setDepartment(text(filters.get("department")));
        filterDto.setGrade(text(filters.get("grade")));
        // 2.1 编号关键字（登记号 / 门诊号 模糊）：导出与按范围删除都要跟着列表口径走
        filterDto.setKeyword(text(filters.get("keyword")));
        // 3. 时间区间要两端都有才成立，缺一端当没给
        if (filters.get("dateRange") instanceof List<?> dateRange && dateRange.size() == 2
                && text(dateRange.get(0)) != null && text(dateRange.get(1)) != null) {
            filterDto.setDateRange(List.of(text(dateRange.get(0)), text(dateRange.get(1))));
        }
        // 4. 导入时间区间同判据（与 dateRange 是两个独立维度，可同时生效）
        if (filters.get("importRange") instanceof List<?> importRange && importRange.size() == 2
                && text(importRange.get(0)) != null && text(importRange.get(1)) != null) {
            filterDto.setImportRange(List.of(text(importRange.get(0)), text(importRange.get(1))));
        }
        return filterDto;
    }

    /** 把范围条件拼成审计用的一行，给 OperationLog.target 用。 */
    public static String describe(Object filters) {
        String department = null;
        String grade = null;
        String keyword = null;
        String start = null;
        String end = null;
        String importStart = null;
        String importEnd = null;
        // 1. 两种契约形态都要支持：DTO（列表/批量）与 Map（导出）
        if (filters instanceof FiltersDTO filterDto) {
            department = filterDto.getDepartment();
            grade = filterDto.getGrade();
            keyword = filterDto.getKeyword();
            if (filterDto.getDateRange() != null && filterDto.getDateRange().size() == 2) {
                start = filterDto.getDateRange().get(0);
                end = filterDto.getDateRange().get(1);
            }
            if (filterDto.getImportRange() != null && filterDto.getImportRange().size() == 2) {
                importStart = filterDto.getImportRange().get(0);
                importEnd = filterDto.getImportRange().get(1);
            }
        } else if (filters instanceof Map<?, ?> rawFilters) {
            department = text(rawFilters.get("department"));
            grade = text(rawFilters.get("grade"));
            keyword = text(rawFilters.get("keyword"));
            if (rawFilters.get("dateRange") instanceof List<?> dateRange && dateRange.size() == 2) {
                start = text(dateRange.get(0));
                end = text(dateRange.get(1));
            }
            if (rawFilters.get("importRange") instanceof List<?> importRange && importRange.size() == 2) {
                importStart = text(importRange.get(0));
                importEnd = text(importRange.get(1));
            }
        }

        // 2. 逐个条件拼一段，顺序固定便于事后比对两笔操作的范围
        List<String> parts = new ArrayList<>();
        if (notBlank(department)) {
            parts.add("科室＝" + department.trim());
        }
        // 2.1 编号关键字（登记号 / 门诊号）：不写进审计的话，按编号筛完再删会看不出删的是哪一批
        if (notBlank(keyword)) {
            parts.add("编号含「" + keyword.trim() + "」");
        }
        if (notBlank(grade)) {
            parts.add("分级＝" + grade.trim());
        }
        // 3. 只给一端时写「不限」，别让审计看不出这是半区间
        if (notBlank(start) || notBlank(end)) {
            parts.add((notBlank(start) ? start.trim() : "不限") + " 至 " + (notBlank(end) ? end.trim() : "不限"));
        }
        // 4. 导入时间单独成段并带「导入」前缀 —— 与就诊时间区间同形，
        // 不加前缀的话日志里会出现两段日期，看不出哪段是哪个维度
        if (notBlank(importStart) || notBlank(importEnd)) {
            parts.add("导入 " + (notBlank(importStart) ? importStart.trim() : "不限")
                    + " 至 " + (notBlank(importEnd) ? importEnd.trim() : "不限"));
        }
        return parts.isEmpty() ? "全部病历" : String.join(" · ", parts);
    }

    /** 对象转文本，null 保持 null */
    private static String text(Object o) {
        // 1. 空值直接返回 2. 空白与字面 "null" 归成 null（前端会传字符串 "null"）
        if (o == null) {
            return null;
        }
        String trimmed = String.valueOf(o).trim();
        return trimmed.isEmpty() || "null".equals(trimmed) ? null : trimmed;
    }

    /** 数据域落在 org_id 列上的取值（即当前主组）。 */
    public static String domainOrgId() {
        return groupIdForSql(currentOrgId());
    }

    /** 把 orgId 转成可以直接交给聚合 SQL 的值：无组 → 不可能值。 */
    public static String groupIdForSql(String orgId) {
        return (orgId == null || orgId.isBlank()) ? NO_GROUP_SENTINEL : orgId.trim();
    }

    /** .1：按 filters{department,dateRange,pattern,grade} 构建（数据域→用户筛选） */
    public static QueryWrapper<Record> build(String orgId, FiltersDTO filterDto) {
        return build(orgId, filterDto, RequestUtils.viewAllOrgs(), true);
    }

    /** 聚合专用：只出 WHERE 约定，**不追加排序键**。 */
    public static QueryWrapper<Record> buildForAggregate(String orgId, FiltersDTO filterDto) {
        return buildForAggregate(orgId, filterDto, RequestUtils.viewAllOrgs());
    }

    /** 聚合专用（显式给定「是否看全部」）—— 供后台线程调用。 */
    public static QueryWrapper<Record> buildForAggregate(String orgId, FiltersDTO filterDto,
                                                         boolean viewAllOrgs) {
        return build(orgId, filterDto, viewAllOrgs, false);
    }

    /** 按「显式机构」构建，不做「管理员看全部」的旁路。 */
    public static QueryWrapper<Record> buildWithinOrg(String orgId, FiltersDTO filterDto) {
        return build(orgId, filterDto, false, true);
    }

    /** 数据域 → 用户筛选 的共用实现；viewAllOrgs 与是否追加排序键由调用方显式给定。 */
    private static QueryWrapper<Record> build(String orgId, FiltersDTO filterDto, boolean viewAllOrgs,
                                              boolean withOrder) {
        QueryWrapper<Record> wrapper = new QueryWrapper<>();
        // 1. 数据域先叠加（必须最先，用户筛选只能在其上收窄）
        operatorScope(wrapper, orgId, viewAllOrgs);
        // 2. 再拼用户筛选；filterDto 为 null 表示不限
        if (filterDto != null) {
            if (notBlank(filterDto.getDepartment())) {
                wrapper.eq("department", filterDto.getDepartment().trim());
            }
            if (notBlank(filterDto.getGrade())) {
                wrapper.eq("grade", filterDto.getGrade().trim());
            }
            andNoKeyword(wrapper, filterDto.getKeyword());
            // 3. 时间区间要两端齐全；补全时分秒，保证含首尾两天
            applyRange(wrapper, "visit_time", filterDto.getDateRange());
            // 4. 导入时间区间（records.create_time）：与就诊时间独立、可同时生效，判据同上
            applyRange(wrapper, "create_time", filterDto.getImportRange());
            // 5. 仅按指定病历 ID 收窄（用于「仅重试失败」）：在数据域之上再取交集，不越权
            if (filterDto.getIds() != null && !filterDto.getIds().isEmpty()) {
                wrapper.in("id", filterDto.getIds());
            }
            // 6. 仅未解析：structured_data 为 SQL NULL（该列是 JSON 类型，不能与 '' 比较）
            andOnlyUnparsed(wrapper, filterDto.getOnlyUnparsed());
            andOnlyUncleaned(wrapper, filterDto.getOnlyUncleaned());
        }
        // 7. 与 SearchDTO 重载同一个排序键：本工具的两种入参给出同一顺序。
        // 注意 FiltersDTO 重载的调用方多是聚合 / 批处理 / 按范围删除，排序对它们无意义，
        // 代价是这些查询多一次按 visit_time 的排序（3.5 万条量级需留意 deleteByFilter 与 clean）。
        // 次级键 id 与 SearchDTO 重载同一理由：分页要稳定
        // withOrder=false 只出现在 buildForAggregate（SQL 侧聚合，GROUP BY 与 ORDER BY 互斥）
        if (withOrder) {
            wrapper.orderByDesc("visit_time").orderByAsc("id");
        }
        return wrapper;
    }

    /** 时间区间条件：两端齐全才生效（缺一端当没给），补全时分秒保证含首尾两天。 */
    private static void applyRange(QueryWrapper<Record> wrapper, String column, List<String> range) {
        if (range != null && range.size() == 2 && notBlank(range.get(0)) && notBlank(range.get(1))) {
            wrapper.ge(column, range.get(0).trim() + " 00:00:00");
            wrapper.le(column, range.get(1).trim() + " 23:59:59");
        }
    }

    /** 判断文本非空 */
    private static boolean notBlank(String value) {
        // 1. 检查是否为空约定统一走 TextUtil.isBlank（原为逐字重写一份 value != null && !value.isBlank）
        return !TextUtil.isBlank(value);
    }
}

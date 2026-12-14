package com.tcm.ehr.service;

import com.tcm.ehr.common.web.RequestUtils;


import com.tcm.ehr.domain.dto.FiltersDTO;
import com.tcm.ehr.domain.vo.StandardizationReportVO;

        /**
         * 标准化质量报告服务。
         *
         * 只读：不改库、不重建索引、不触发重算。报告里的每个数字都来自现有数据，
         * 一次请求内算完即返回。
         */
public interface IStandardizationReportService {

    /**
     * 生成标准化质量报告（不限时间）。
     *
     * 【权限：登录即可】但受组织数据域约束：乙类（病历相关）只统计当前可见的病历；
     * 甲类（词典质量）看的是本组织 + 基础层的词表，与病历无关。
     *
     * @return 甲类标准符合度 + 乙类数据集覆盖度
     */
    StandardizationReportVO report();

    /**
     * 按接诊时间区间生成报告。
     *
     * 为什么要区间：病历接诊时间跨度大，
     * 混在一起看不出「换了词表之后有没有变好」—— 新词表只对重跑过解析的病历生效，
     * 而不同批次解析的病历接诊时间往往不同。
     *
     * @param start 起（yyyy-MM-dd），为空表示不限
     * @param end   止（yyyy-MM-dd），为空表示不限。只给一端按「未给」处理
     * @return 同上，并附带本次区间与按月分组
     */
    StandardizationReportVO report(String start, String end);

    /**
     * 按范围过滤生成报告（科室 / 就诊时间 / 证候）。
     *
     * 未知字段（分级等）不影响约定；时间仍要求 dateRange 两端齐全才生效，
     * 只给一端按「未给」处理，与 {@link #report(String, String)} 同一约定。甲类
     * （词典质量）字典全域、不随范围收窄，只有乙类（病历相关）按范围过滤。
     *
     * @param filters 范围过滤；为空表示不限
     * @return 同上
     */
    StandardizationReportVO report(FiltersDTO filters);

    /**
     * 预热：以「管理员看全部」视角现算一次默认范围报告并回填缓存。
     *
     * <p>报告冷算约 2.3s（全量取 122MB JSON + 解析），而它只在两种时刻发生：
     * 进程刚起、写入后第一次读。两者都能提前算掉，让用户不必站在那 2.3s 里。
     * 由 {@code ReportWarmup} 在启动完成后、以及任何写操作失效缓存后异步调用。</p>
     *
     * <p>⚠️ 约定：<b>看全部</b>（不是当前用户视角）—— 后台线程没有请求上下文，
     * 只能定死视角；也绝不能替组内成员预热，否则会把别组数据写进他们的 key。
     * 实现只依赖本方法自己的参数，不读 {@code RequestUtils}。</p>
     */
    void warmUpAllView();
}

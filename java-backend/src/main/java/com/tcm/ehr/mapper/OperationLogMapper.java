package com.tcm.ehr.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.tcm.ehr.domain.po.OperationLog;
import org.apache.ibatis.annotations.Mapper;

        /**
         * 操作日志的数据访问。
         *
         * 只用 BaseMapper 的通用 CRUD：列表、导出、类型下拉的可见范围都由
         * LogServiceImpl.applyVisibility 在 QueryWrapper 上拼，口径只有一处。
         *
         * 对应表：operation_log（操作日志表（操作人、动作、对象、结果摘要））
         * 对应页面：审计日志 /audit-log
         */
@Mapper
public interface OperationLogMapper extends BaseMapper<OperationLog> {
}

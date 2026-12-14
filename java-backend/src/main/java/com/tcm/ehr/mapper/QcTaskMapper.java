package com.tcm.ehr.mapper;

import com.tcm.ehr.common.concurrency.DistLock;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.tcm.ehr.domain.po.QcTask;
import org.apache.ibatis.annotations.Mapper;
import com.tcm.ehr.common.config.RedissonConfig;

        /**
         * 质控批量重算任务 Mapper。
         *
         * 提交互斥不在本类：交给 Redisson 分布式锁（{@link RedissonConfig}）。连接级命名锁
         * （GET_LOCK/RELEASE_LOCK）绑在一条物理连接上，取锁/放锁一跨连接就漏锁。
         * 本类只管 qc_task 的 CRUD。
         */
@Mapper
public interface QcTaskMapper extends BaseMapper<QcTask> {
}

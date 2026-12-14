package com.tcm.ehr.service;

import com.tcm.ehr.domain.dto.ReviewDTO;
import com.tcm.ehr.domain.vo.ReviewResultVO;
import com.tcm.ehr.service.impl.ReviewWriteServiceImpl;

        /**
         * 复核提交的写库段接口契约。
         *
         * 归一（ES 往返）在事务外，由调用方 {@code ReviewServiceImpl#review} 完成后进入本接口；
         * 本接口只承载事务内的读改写（权限、隔离、防丢更新指纹校验、三段写库）。
         *
         * 实现见 ReviewWriteServiceImpl。
         */
public interface IReviewWriteService {

    /** 事务内完成一次复核写库，返回复核结果 */
    ReviewResultVO review(String recordId, ReviewDTO dto);

    /** 事务内完成一次「复核不通过」：原因选填 + 无效隔离 + 作废复核任务，物理记录保留 */
    ReviewResultVO reject(String recordId, ReviewDTO dto);
}

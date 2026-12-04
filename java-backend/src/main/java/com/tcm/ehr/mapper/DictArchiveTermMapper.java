package com.tcm.ehr.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.tcm.ehr.domain.po.DictArchiveTerm;
import org.apache.ibatis.annotations.Mapper;

        /** 术语词典版本管理 Mapper：归档术语快照 */
@Mapper
public interface DictArchiveTermMapper extends BaseMapper<DictArchiveTerm> {
}

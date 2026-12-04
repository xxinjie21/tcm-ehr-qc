package com.tcm.ehr.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.tcm.ehr.domain.po.DictArchiveVersion;
import org.apache.ibatis.annotations.Mapper;

        /** 术语词典版本管理 Mapper：归档版本元信息 */
@Mapper
public interface DictArchiveVersionMapper extends BaseMapper<DictArchiveVersion> {
}

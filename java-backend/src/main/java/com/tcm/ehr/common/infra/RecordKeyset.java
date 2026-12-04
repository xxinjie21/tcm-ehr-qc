package com.tcm.ehr.common.infra;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.tcm.ehr.domain.po.Record;

import java.time.LocalDateTime;

/**
 * 病历批量扫描用的游标翻页条件，全项目只有这一份，两处服务共用。
 *
 * 为什么不用 offset：LIMIT 10000, 1000 这种写法每翻一页都要把前面所有行重排一次，
 * 扫 4 万条要翻 41 页、排 41 次；游标记住上一页最后一条的（就诊时间, id），
 * 下一页从它后面接着取，只扫一小段索引，同样 4 万多条从 4.9 秒降到 0.2 秒。
 *
 * 不漏不重的前提：id 是唯一主键，所以（就诊时间, id）组合起来不会撞。
 * 锚点必须取上一页最后一条，并且一定带上 id —— 同一时刻有多条时只比时间会漏行。
 *
 * 注意：就诊时间不能为空（和前面的排序、分页约定一致）。MySQL 里 null 参加比较
 * 结果是不确定，有空的要先补数据。
 */
public final class RecordKeyset {

    private RecordKeyset() {
    }

    /** 在分页 wrapper 上追加 keyset 条件：取严格全序 {@code (visit_time DESC, id ASC)}。 */
    public static void anchorAfter(QueryWrapper<Record> w, LocalDateTime lastVt, String lastId) {
        w.and(q -> q.lt("visit_time", lastVt)
                .or(p -> p.eq("visit_time", lastVt).gt("id", lastId)));
    }
}
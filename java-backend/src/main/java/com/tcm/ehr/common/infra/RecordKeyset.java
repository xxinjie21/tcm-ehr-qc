package com.tcm.ehr.common.infra;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.tcm.ehr.domain.po.Record;

import java.time.LocalDateTime;

/**
 * 病历批量扫描用的游标翻页条件，全项目只有这一份，两处服务共用。
 *
 * 为什么不用 offset：LIMIT 10000, 1000 每翻一页都要把前面所有行重排一次，
 * 扫 4 万条要排 41 次；游标记住上一页最后一条的（就诊时间, id），下一页从它后面接着取，
 * 只扫一小段索引。id 是唯一主键，（就诊时间, id）组合不会撞，锚点必须带 id ——
 * 同一时刻有多条时只比时间会漏行。
 *
 * 就诊时间为空的病历单独处理：{@code visit_time < NULL} 在 SQL 里恒不成立，
 * 而 {@code ORDER BY visit_time DESC} 把 NULL 排在最后。只写 {@code visit_time < ?} 时，
 * 库里 28 条 visit_time 为空的病历一次都扫不到（质控页「扫描 34154 份」与全站 34182 的差就是它们）。
 */
public final class RecordKeyset {

    private RecordKeyset() {
    }

    /**
     * 在分页 wrapper 上追加 keyset 条件：取严格全序 {@code (visit_time DESC, id ASC)} 中锚点之后的行。
     *
     * @param w      已带数据域与用户筛选（含排序）的查询条件
     * @param lastVt 上一页末条的就诊时间，可为 null（表示已进入「就诊时间为空」那一段）
     * @param lastId 上一页末条的主键
     */
    public static void anchorAfter(QueryWrapper<Record> w, LocalDateTime lastVt, String lastId) {
        // 1. 锚点为空时间：本页已走到 NULL 段，此后只在 NULL 段内按 id 往后取
        if (lastVt == null) {
            w.and(q -> q.isNull("visit_time").gt("id", lastId));
            return;
        }
        // 2. 锚点有时间：取「更早的时间」或「同刻且 id 更大」，并把 NULL 段一并纳入 ——
        //    NULL 排在最后，只有翻到尾部那几页才会落进 LIMIT，不会插进正常顺序里
        w.and(q -> q.lt("visit_time", lastVt)
                .or(p -> p.eq("visit_time", lastVt).gt("id", lastId))
                .or().isNull("visit_time"));
    }
}

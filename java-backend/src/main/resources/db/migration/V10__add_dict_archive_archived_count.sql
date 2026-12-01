-- 2026-12-02：归档版本记下「归档那一刻有多少条」。
--
-- 为什么需要：dict_archive_term 的行数同时代表两种完全不同的情况 ——
--   ① 归档时词典就是空的（合法快照，回滚它等于把本层清空）
--   ② 快照已被 5/10 份限额清理（不能回滚，点了会把词典清空）
-- 只看行数分不开，原来的实现把两者一律当成「已清理」，于是新建组的第一次
-- 导入永远撤不回去。有 archived_count 就能分开：行数 0 而 archived_count > 0
-- 才是被清理；两者都为 0 是空词典快照。
ALTER TABLE dict_archive_version
    ADD COLUMN archived_count INT NULL COMMENT '归档时的词条数；区分「空词典快照」与「快照已被清理」' AFTER comment;

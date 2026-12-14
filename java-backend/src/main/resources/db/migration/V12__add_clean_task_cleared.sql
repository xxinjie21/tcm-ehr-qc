-- 清洗任务的「空值规整」计数。
-- 语义：cleared = 只含空白、被统一置空的字段数；它与 deduped / repaired / isolated / normalized
-- 同属异步任务的统计格子，同步接口 CleanResultVO 里的每个计数都能在表上对应到列。
--
-- 写法与 V2~V11 一致：先查 information_schema，已存在则空操作。
-- database-init.sql 的 clean_task 建表语句已含该列，全新库在 baseline-version=1 后仍会执行本脚本，
-- 裸 ALTER 会报 1060 Duplicate column name 把启动打断；加守卫后新库空操作，旧库补列。
SET @c := (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'clean_task'
      AND COLUMN_NAME = 'cleared');
SET @s := IF(@c = 0,
    'ALTER TABLE clean_task ADD COLUMN cleared INT NOT NULL DEFAULT 0 COMMENT ''空值规整数'' AFTER repaired',
    'DO 0');
PREPARE stmt FROM @s; EXECUTE stmt; DEALLOCATE PREPARE stmt;

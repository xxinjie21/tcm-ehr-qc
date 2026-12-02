-- 2026-12-02：给病历加「是否经过人工复核」标量列。
--
-- 为什么单独立列、不从 review_tasks 现算：列表页每页 20 行，子查询/关联都会把
-- 高频查询多带一层；而复核只是一次性结论，落在病历上读起来最便宜。
-- 语义：复核提交（含「只保存」）与「复核不通过」时置 1；批量/自动评分不置位 ——
-- 自动判合格不等于有人看过。与 manually_edited（改过结构化数据）是两个口径：
-- 复核通过但一个字没改，reviewed=1、manually_edited=0。
SET @c := (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'records' AND COLUMN_NAME = 'reviewed');
SET @s := IF(@c = 0,
    'ALTER TABLE records ADD COLUMN reviewed TINYINT NOT NULL DEFAULT 0 COMMENT ''是否经过人工复核（复核提交/不通过置1）''',
    'DO 0');
PREPARE stmt FROM @s; EXECUTE stmt; DEALLOCATE PREPARE stmt;

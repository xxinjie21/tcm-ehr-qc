-- 2026-12-04：清洗任务的「空值规整」计数补落库。
-- 背景：同步接口 CleanResultVO 一直有 cleared（只含空白的字段统一记为空的次数），
--       但异步任务表只存了 deduped/repaired/isolated/normalized，
--       前端轮询拿到的结果里「空值规整」这一格永远是空 —— 用户看到后问「是错误吗」。
ALTER TABLE clean_task
    ADD COLUMN cleared INT NOT NULL DEFAULT 0 COMMENT '空值规整数' AFTER repaired;

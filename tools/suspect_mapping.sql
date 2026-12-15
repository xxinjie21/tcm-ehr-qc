-- 归一「可疑映射」候选清单：给人逐条看，不是可以当指标用的计数。
--
-- 口径：structured_data 里归一生效（normLevel 有值）的实体，比较 content（标准词）与
-- sourceText（原文）的长度，标准词不足原文一半的排在前面。
-- 注意：长度短不等于映射错 —— 「晨起口干口苦」→「口干」这类长句归一本身是合理的；
-- 反过来说，两个等长词之间的错配（如「脚气」→「血」）长度判据也照不出来。
-- 所以这张表只用来挑出需要人工扫一眼的样本，材料里「可疑映射 19 条」是护栏改造后
-- 人工逐条复核的残留，不能用本表的行数替代。
--
-- 用法：mysql -uroot -p123456 tcm_ehr < tools/suspect_mapping.sql

SELECT type, sourceText, content,
       ROUND(CHAR_LENGTH(content) / GREATEST(CHAR_LENGTH(sourceText), 1), 2) AS len_ratio
FROM (
    SELECT '症状' AS type, t.content, t.src AS sourceText
    FROM tcm_ehr.records r,
         JSON_TABLE(JSON_EXTRACT(r.structured_data, '$.symptoms'), '$[*]'
                    COLUMNS(content VARCHAR(200) PATH '$.content',
                            src VARCHAR(500) PATH '$.sourceText',
                            nl INT PATH '$.normLevel')) t
    WHERE t.nl > 0
    UNION ALL
    SELECT '疾病', t.content, t.src
    FROM tcm_ehr.records r,
         JSON_TABLE(JSON_EXTRACT(r.structured_data, '$.diseases'), '$[*]'
                    COLUMNS(content VARCHAR(200) PATH '$.content',
                            src VARCHAR(500) PATH '$.sourceText',
                            nl INT PATH '$.normLevel')) t
    WHERE t.nl > 0
    UNION ALL
    SELECT '证候', t.content, t.src
    FROM tcm_ehr.records r,
         JSON_TABLE(JSON_EXTRACT(r.structured_data, '$.patternList'), '$[*]'
                    COLUMNS(content VARCHAR(200) PATH '$.content',
                            src VARCHAR(500) PATH '$.sourceText',
                            nl INT PATH '$.normLevel')) t
    WHERE t.nl > 0
    UNION ALL
    SELECT '中药', t.content, t.src
    FROM tcm_ehr.records r,
         JSON_TABLE(JSON_EXTRACT(r.structured_data, '$.herbs'), '$[*]'
                    COLUMNS(content VARCHAR(200) PATH '$.content',
                            src VARCHAR(500) PATH '$.sourceText',
                            nl INT PATH '$.normLevel')) t
    WHERE t.nl > 0
    UNION ALL
    SELECT '方剂', t.content, t.src
    FROM tcm_ehr.records r,
         JSON_TABLE(JSON_EXTRACT(r.structured_data, '$.formulaList'), '$[*]'
                    COLUMNS(content VARCHAR(200) PATH '$.content',
                            src VARCHAR(500) PATH '$.sourceText',
                            nl INT PATH '$.normLevel')) t
    WHERE t.nl > 0
    UNION ALL
    SELECT '舌象', t.content, t.src
    FROM tcm_ehr.records r,
         JSON_TABLE(JSON_EXTRACT(r.structured_data, '$.tongueList'), '$[*]'
                    COLUMNS(content VARCHAR(200) PATH '$.content',
                            src VARCHAR(500) PATH '$.sourceText',
                            nl INT PATH '$.normLevel')) t
    WHERE t.nl > 0
    UNION ALL
    SELECT '脉象', t.content, t.src
    FROM tcm_ehr.records r,
         JSON_TABLE(JSON_EXTRACT(r.structured_data, '$.pulseList'), '$[*]'
                    COLUMNS(content VARCHAR(200) PATH '$.content',
                            src VARCHAR(500) PATH '$.sourceText',
                            nl INT PATH '$.normLevel')) t
    WHERE t.nl > 0
    UNION ALL
    SELECT '病因', t.content, t.src
    FROM tcm_ehr.records r,
         JSON_TABLE(JSON_EXTRACT(r.structured_data, '$.causeList'), '$[*]'
                    COLUMNS(content VARCHAR(200) PATH '$.content',
                            src VARCHAR(500) PATH '$.sourceText',
                            nl INT PATH '$.normLevel')) t
    WHERE t.nl > 0
) x
WHERE CHAR_LENGTH(content) * 2 < CHAR_LENGTH(sourceText)
  -- 长原文（整句被抽成一条实体）归到短标准词是正常现象，先排除，只留短词之间的错配
  AND CHAR_LENGTH(sourceText) <= 8
ORDER BY len_ratio ASC, CHAR_LENGTH(sourceText) ASC
LIMIT 20;
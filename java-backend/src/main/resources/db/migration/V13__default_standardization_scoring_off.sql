-- 质控口径：术语标准化不计入质量分。
--
-- 评分读 qc_rules 行内的规则快照，行内 standardization.enabled 决定该项是否计分，出厂默认 false：
-- 未命中词典反映的是词表覆盖与匹配参数的松紧，不是书写质量；归一情况由首页看板的术语归一率体现。
-- 需要计分的组织在「规则配置」里勾选类型。
--
-- 本脚本把存量行置 false；无行时评分回退 QcRuleSet.defaults()，脚本空操作。
UPDATE qc_rules
SET rules_json = JSON_SET(rules_json, '$.standardization.enabled', false)
WHERE JSON_VALID(rules_json)
  AND JSON_EXTRACT(rules_json, '$.standardization.enabled') = TRUE;
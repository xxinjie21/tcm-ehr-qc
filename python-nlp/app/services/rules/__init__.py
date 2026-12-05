"""规则兜底：常量表 → 匹配工具 → 取段 → 主流程 → 归位，五块分文件存放。

对外只暴露调用方真正用到的入口；内部函数不要从包外按名 import，
将来改内部结构才不会牵连调用方。
"""
from app.services.rules.extract import _rules
from app.services.rules.patterns import DOSAGE_RE
from app.services.rules.reroute import _reroute_inquiry, _reroute_pulse_tongue

__all__ = ["_rules", "_reroute_pulse_tongue", "_reroute_inquiry", "DOSAGE_RE"]

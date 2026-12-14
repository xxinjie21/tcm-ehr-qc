"""现状快照：8 条抽测的纯规则输出（不加载模型，秒级）。

用于对比不同规则快照下的抽取结果，口径见 docs/项目设计文档.md 9.1 的抽取效果基线。
运行：python-nlp/.venv/Scripts/python.exe python-nlp/tools/snapshot_rules.py
"""
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))

from app.services.rules import _rules  # noqa: E402

CASES = [
    "双脉沉细乏力滑", "脉偏涩略弦（左甚）",
    "双寸关略浮尺略沉，双脉细无力", "舌淡红苔白脉弦细",
    "脉搏80次/分", "脉弦劲有力，左关尤甚",
    "舌红少苔，或有裂纹", "边有齿痕，苔白腻",
]

for c in CASES:
    r = _rules(c)
    print(c, "| 脉:", [e.content for e in r["pulseList"]],
          "| 舌:", [e.content for e in r["tongueList"]])

"""批量闸门：词典写法覆盖率 + 同形词误抽（纯规则，不加载模型）。

数据来源与口径见 docs/实体抽取改进计划.md 的 0.4 / 4.3：
  正样本 = pulses.json / tongues.json 的全部 standardTerm + aliases（每个写法单独输入）
  负样本 = 检验同形词与症状，任何一条进 pulseList / tongueList 都算误抽
期望：脉象 ≥570/578，舌象 1284/1284，误抽 0/30。

运行：python-nlp/.venv/Scripts/python.exe python-nlp/tools/eval_dict_terms.py
"""
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, os.path.join(ROOT, "python-nlp"))

from app.services.rules import _rules  # noqa: E402

DICT = os.environ.get("TCM_DICT_DIR") or os.path.join(
    ROOT, "java-backend", "src", "main", "resources", "dictionaries")

NEG = ["脉搏80次/分", "脉率90次", "脉压差大", "血氧饱和度", "动脉硬化", "静脉曲张",
       "脉络清晰", "关节痛", "尺肤热", "苔藓样皮疹", "尖锐湿疣", "左脉下有一囊肿",
       "头痛", "乏力", "纳差", "失眠", "咳嗽", "发热", "腹胀", "口干", "腰酸",
       "胸闷", "心悸", "头晕", "恶心", "呕吐", "便秘", "腹泻", "视物模糊", "耳鸣"]


def terms(name):
    out = []
    for it in json.load(open(DICT + "\\" + name, encoding="utf-8")):
        if it.get("standardTerm"):
            out.append(it["standardTerm"])
        out.extend(it.get("aliases") or [])
    return list(dict.fromkeys(out))


def hit(text, field):
    got = [e.content for e in _rules(text)[field]]
    return any(g == text or text in g or g in text for g in got)


p, t = terms("pulses.json"), terms("tongues.json")
ph = sum(hit(x, "pulseList") for x in p)
th = sum(hit(x, "tongueList") for x in t)
fp = sum(1 for x in NEG if _rules(x)["pulseList"] or _rules(x)["tongueList"])

print(f"脉象 {ph}/{len(p)}  舌象 {th}/{len(t)}  误抽 {fp}/{len(NEG)}")

ok = ph >= 570 and th == len(t) and fp == 0
print("闸门通过" if ok else "闸门失败")
sys.exit(0 if ok else 1)

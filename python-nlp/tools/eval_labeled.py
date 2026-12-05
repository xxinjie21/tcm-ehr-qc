# -*- coding: utf-8 -*-
"""带标注的真实病历评估：除条次外，还算「脉诊 / 舌诊」列的子句召回。

数据要 jsonl，每行至少含：
    text    拼接后的病历原文
    pulse   「脉诊」列原文（可空）
    tongue  「舌诊」列原文（可空）

用法（新旧版本对照要分两个进程跑，用 git worktree 检出旧提交）：
    & $py python-nlp/tools/eval_labeled.py --root python-nlp --data tests/fixtures/eval_real500.jsonl
    git worktree add --detach %TEMP%\base 781d949
    & $py python-nlp/tools/eval_labeled.py --root %TEMP%\base\python-nlp --data 同一份数据
"""
import argparse
import importlib
import json
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)


def load_rules(root):
    """按拆包前 / 后两种结构找抽取入口，打印实际加载的文件便于确认版本。"""
    # 1. 把目标目录放到 sys.path 首位，避免串到当前仓库的实现
    sys.path.insert(0, root)
    # 2. 依次尝试新结构与两种旧结构
    for mod_name in ("app.services.rules", "nlp.rules", "nlp_rules"):
        try:
            m = importlib.import_module(mod_name)
            return m._rules, m.__file__
        except ImportError:
            continue
    raise SystemExit("没有找到 _rules")


def terms(dict_root, name):
    """读词典，返回标准词与别名的全集。"""
    out = set()
    with open(os.path.join(dict_root, name), encoding="utf-8") as f:
        for it in json.load(f):
            if it.get("standardTerm"):
                out.add(it["standardTerm"])
            out.update(it.get("aliases") or [])
    return out


SPLIT = re.compile(r"[，,、；;。\s]+")


def clauses(label):
    """标注列按标点切成子句。"""
    return [c for c in SPLIT.split(label or "") if c]


def covered(e, got):
    """标注子句是否被某个抽取结果覆盖（包含关系任一方向）。"""
    return any(e in c or c in e or c in e.replace(" ", "") for c in got)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--root", default=ROOT, help="python-nlp 目录，默认当前仓库")
    ap.add_argument("--data", required=True)
    ap.add_argument("--dict", help="dictionaries 目录，默认从仓库根推算")
    args = ap.parse_args()

    rule, where = load_rules(args.root)
    dict_root = args.dict or os.path.join(
        os.path.dirname(ROOT), "java-backend", "src", "main",
        "resources", "dictionaries")
    pulse_terms = terms(dict_root, "pulses.json")
    tongue_terms = terms(dict_root, "tongues.json")
    print("实现:", where)

    rows = [json.loads(l) for l in open(args.data, encoding="utf-8") if l.strip()]

    pulse_rows = tongue_rows = zero_pulse = zero_tongue = 0
    hit = total = 0
    p_exp = p_hit = t_exp = t_hit = 0
    full_p = full_t = 0
    # 1. 逐条跑规则并累计各口径
    for r in rows:
        t = r["text"]
        out = rule(t)
        p, g = out["pulseList"], out["tongueList"]
        pulse_rows += len(p)
        tongue_rows += len(g)
        if "脉" in t and not p:
            zero_pulse += 1
        if "舌" in t and not g:
            zero_tongue += 1
        for e in p:
            total += 1
            hit += e.content in pulse_terms
        for e in g:
            total += 1
            hit += e.content in tongue_terms

        # 2. 与标注列比对：子句级召回 + 整条是否全覆盖
        pe, te = clauses(r.get("pulse")), clauses(r.get("tongue"))
        pc = [e.content for e in p]
        tc = [e.content for e in g]
        p_exp += len(pe)
        t_exp += len(te)
        ph = sum(1 for e in pe if covered(e, pc))
        th = sum(1 for e in te if covered(e, tc))
        p_hit += ph
        t_hit += th
        if pe and ph == len(pe):
            full_p += 1
        if te and th == len(te):
            full_t += 1

    # 3. 汇总输出
    print(json.dumps({
        "病历数": len(rows), "脉象条次": pulse_rows, "舌象条次": tongue_rows,
        "含脉零抽取": zero_pulse, "含舌零抽取": zero_tongue,
        "精确命中": f"{hit}/{total}",
        "脉象标注召回": f"{p_hit}/{p_exp}",
        "舌象标注召回": f"{t_hit}/{t_exp}",
        "脉象整条全覆盖": f"{full_p}/{len(rows)}",
        "舌象整条全覆盖": f"{full_t}/{len(rows)}",
    }, ensure_ascii=False))


if __name__ == "__main__":
    main()

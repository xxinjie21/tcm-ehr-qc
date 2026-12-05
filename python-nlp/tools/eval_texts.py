"""真实文本回归（T8）：对一批病历原文跑抽取，报条次 / 零抽取 / 归一可行性（纯规则，不加载模型）。

数据格式：jsonl，每行一个对象，取 `text` 字段（也接受 `content` / `原文`）。
真实数据不在版本库内，需先从数据库导出为 tests/fixtures/eval_1000.jsonl（脱敏）。

用法：
    # 只报当前版本
    python-nlp/.venv/Scripts/python.exe python-nlp/tools/eval_texts.py --data tests/fixtures/eval_1000.jsonl
    # 与某个提交的旧版对照（同一份文本跑两遍）
    ... --data ... --base df8d0bb~1

口径与 docs/实体抽取改进计划.md 4.3 一致：
    pulse_rows / tongue_rows 是抽取层条次；exact_hit 是"能否被词典精确命中"的下限，
    不是 Java 归一率（后者还含包含/模糊两层）。
"""
import argparse
import importlib.util
import json
import os
import subprocess
import sys
import tempfile
import types

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, os.path.join(ROOT, "python-nlp"))

from app.services.rules import _rules  # noqa: E402

DICT = os.environ.get("TCM_DICT_DIR") or os.path.join(
    ROOT, "java-backend", "src", "main", "resources", "dictionaries")


def load_rules(path):
    """按文件路径加载一个规则模块（只支持拆包前的单文件实现）。"""
    spec = importlib.util.spec_from_file_location("nlp_rules_probe", path)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def base_file(rev):
    """取历史提交里的单文件规则实现。

    ⚠️ 只支持拆包之前的提交（`python-nlp/nlp_rules.py`）。拆包后规则分布在
    `app/services/rules/` 多个文件里，无法单文件加载做同进程对照 ——
    要对比拆包后的版本，用 git worktree 起一份旧代码单独跑。
    """
    try:
        code = subprocess.check_output(
            ["git", "-C", ROOT, "show", rev + ":python-nlp/nlp_rules.py"],
            stderr=subprocess.DEVNULL)
    except subprocess.CalledProcessError:
        raise SystemExit(f"{rev} 里没有单文件 nlp_rules.py（已拆包），请改用拆包前的提交")
    fd, path = tempfile.mkstemp(suffix=".py")
    with os.fdopen(fd, "wb") as f:
        f.write(code)
    return path


def terms(name):
    out = set()
    with open(os.path.join(DICT, name), encoding="utf-8") as f:
        for it in json.load(f):
            if it.get("standardTerm"):
                out.add(it["standardTerm"])
            out.update(it.get("aliases") or [])
    return out


def read_texts(path):
    texts = []
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            obj = json.loads(line)
            t = obj.get("text") or obj.get("content") or obj.get("原文") or ""
            if t:
                texts.append(t)
    return texts


def stats(rule, texts, pulse_terms, tongue_terms):
    pulse_rows = tongue_rows = zero_pulse = zero_tongue = 0
    hit = total = 0
    for t in texts:
        r = rule._rules(t)
        p, g = r["pulseList"], r["tongueList"]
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
    return {"病历数": len(texts), "脉象条次": pulse_rows, "舌象条次": tongue_rows,
            "含脉零抽取": zero_pulse, "含舌零抽取": zero_tongue,
            "精确命中": f"{hit}/{total}"}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", required=True, help="jsonl 评估集路径")
    ap.add_argument("--base", help="旧版 git rev（如 df8d0bb~1）；不给则只测当前")
    args = ap.parse_args()

    texts = read_texts(args.data)
    if not texts:
        print("评估集为空：", args.data)
        return 2
    pulse_terms, tongue_terms = terms("pulses.json"), terms("tongues.json")

    print(f"评估集：{args.data}（{len(texts)} 条）\n")
    print("当前版本：", stats(types.SimpleNamespace(_rules=_rules),
                             texts, pulse_terms, tongue_terms))
    if args.base:
        tmp = base_file(args.base)
        try:
            print(f"基线 {args.base}：", stats(load_rules(tmp), texts, pulse_terms, tongue_terms))
        finally:
            os.unlink(tmp)
    return 0


if __name__ == "__main__":
    sys.exit(main())

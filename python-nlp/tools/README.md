# tools —— 可复现的评测脚本

三个脚本都在 `python-nlp/` 下运行，都不加载模型（纯规则层），秒级出结果。
答辩时用它们证明「改动有量化收益」，而不是口头说变好了。

| 脚本 | 干什么 | 判成功 |
| --- | --- | --- |
| `snapshot_rules.py` | 8 条病历的抽取快照，人眼比对改前改后 | 8 条输出与预期一致 |
| `eval_dict_terms.py` | 词典覆盖率闸门：全部脉象 / 舌象写法 + 30 条负样本 | 脉象 575/578、舌象 1284/1284、误抽 0/30 |
| `eval_texts.py` | 同一批文本在「当前代码」与「指定 git rev」上前后对照 | 输出改前/改后条次对比 |
| `eval_labeled.py` | 带标注的真实病历：条次 + 「脉诊/舌诊」列的子句召回 | 召回与整条全覆盖同期对比 |

```bash
python tools/snapshot_rules.py
python tools/eval_dict_terms.py
python tools/eval_texts.py --data 样本.jsonl --base <git rev>
python tools/eval_labeled.py --data tests/fixtures/eval_real500.jsonl
```

`eval_dict_terms.py` 退出码非 0 即失败，可直接接 CI。
`eval_texts.py` 的 `--data` 要 JSONL，每行 `{"text": "..."}`；
`--base` 只支持拆包前的提交（`nlp_rules.py` 单文件），之后要对比请用 git worktree 起旧代码单独跑。

"""Python 侧 NLP 抽取实现，按依赖方向分四层，下层不 import 上层。

    schemas   数据结构与字段清单，无内部依赖
    filters   产物级过滤 F1–F7（不依赖词典、不依赖模型）
    rules     规则兜底与舌脉要素归位（依赖 filters / schemas 与 Java 侧词典 JSON）
    model     模型加载与 NER 管线（唯一 import torch 的模块）

入口在上一级 main.py（`uvicorn main:app`）。
⚠️ 取模型当前值要走 `nlp.model._model`：它在启动时被重新赋值，
`from nlp.model import _model` 只会拿到 import 期的 None 快照。
"""

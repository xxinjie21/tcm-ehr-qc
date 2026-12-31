# python-nlp —— 中医病历 NLP 结构化抽取服务（成员B）

FastAPI 服务，加载开源中医 NER 模型 `Monor/hwtcmner`（RoBERTa，13 标签 BIO）做实体识别，
叠加规则兜底（舌象 / 脉象 / 病因）与中药剂量正则，输出 8 类实体 + `inquiry` 问诊字段（共 9 个字段），
供 Java 后端 `PythonNlpClient` 经 `POST /api/nlp/extract` 转发调用（端口 **8001**）。

## 0. 代码结构

按 FastAPI 惯例分包，依赖只允许自上而下：

```
python-nlp/
├── main.py                  兼容入口（uvicorn main:app），实际装配在 app/main.py
├── app/
│   ├── main.py              创建 app、挂路由、启动时加载模型
│   ├── api/routes/
│   │   ├── health.py        GET  /health
│   │   └── extract.py       POST /api/nlp/extract（五步抽取流程）
│   ├── core/
│   │   ├── config.py        模型目录 / 窗口长度 / 推理并发（全部可用环境变量覆盖）
│   │   └── versions.py      模型 ID、钉定 revision、权重 sha256
│   ├── schemas/
│   │   └── extract.py       Pydantic 契约（ExtractRequest / Entity / Herb / ExtractResponse）
│   └── services/
│       ├── filters.py       产物级过滤 F1–F7（单字残词 / 假药名 / 否定 / 症状噪声）
│       ├── ner.py           模型加载 + NER 管线（唯一涉及 torch）
│       └── rules/           规则兜底（5 个模块，按执行顺序）
│           ├── patterns.py    正则、形态锚、黑名单、词典路径（只放常量）
│           ├── matching.py    截断、词典读取与最长匹配
│           ├── segment.py     从标点段里切脉象 / 舌象候选
│           ├── extract.py     规则主入口 _rules
│           └── reroute.py     舌脉 / 问诊归位
├── scripts/
│   ├── run_tests.py         回归闸门，等价于 Java 侧 mvn test
│   └── download_model.py    预下载模型权重到 ./model/
├── tests/                   测试脚本（test_extract.py 是手动调试脚本，不进闸门）
├── tools/                   可复现评测（见 tools/README.md）
└── model/                   权重目录（422MB，gitignore）
```

依赖方向单向：`schemas / core <- services <- api <- app.main`。

### 0.1 答辩查找索引

| 会问到的点 | 直接翻这里 |
| --- | --- |
| 一条病历从进来到出 9 个字段走了哪几步 | `app/api/routes/extract.py` → `extract()`，五步顺序写在函数体注释 |
| 文本超过 510 token 怎么办 | `app/services/ner.py` → `_ner_windows`（窗口 510 / 重叠 24 / 按标点切） |
| 脉象凭什么抽得出来 | `app/services/rules/segment.py` → `_pulse_candidate`（正则优先 → 词典兜底 → 黑名单前置） |
| 舌象 1284 条写法怎么落地 | `app/services/rules/segment.py` → `_tongue_split`，数据在 `java-backend/.../dictionaries/tongues.json` |
| 模型没有舌脉标签，舌脉哪来的 | `app/services/rules/reroute.py` → `_reroute_pulse_tongue`（从「症状」里归位） |
| 噪声 / 假药名 / 否定句怎么挡 | `app/services/filters.py` 的 F1–F7 + `drop_noise` |
| 和 Java 侧怎么分工 | §5；抽取在 Python，术语归一在 Java `EntityNormalizer` |
| 改完凭什么说变好了 | `scripts/run_tests.py`（3/3）+ `tools/eval_dict_terms.py`（575/578、1284/1284、误抽 0/30） |

⚠️ 不要写 `from app.services.ner import _model`：它由 `_load_model()` 在启动时**重新赋值**，
import 只会拿到 import 期的 None 快照；统一走 `app.services.ner._model` 取当前值。

## 1. 安装依赖

```bash
pip install -r requirements.txt
# 本机已装（实测）：fastapi 0.141.1 / uvicorn 0.53.0 / torch 2.14.0+cpu / transformers 5.17.0
```

## 2. 预下载模型（离线可用）

```bash
python scripts/download_model.py
python scripts/download_model.py --verify   # 只校验指纹
# 默认走 hf-mirror.com 镜像；产物在 ./model/（已被 .gitignore 排除，不入库）
```

产物文件：`config.json` / `tokenizer.json` / `tokenizer_config.json` / `special_tokens_map.json` / `vocab.txt` / `pytorch_model.bin`（约 422MB）。

## 3. 启动服务

```bash
uvicorn app.main:app --host 127.0.0.1 --port 8001
```

`main.py` 是兼容入口，`uvicorn main:app` 仍可用。

## 4. 接口

| 方法 | 路径 | 说明 |
|------|------|------|
| GET | `/health` | 健康检查：`{status, modelAvailable}` |
| POST | `/api/nlp/extract` | 入参 `{text}`；出参 9 个字段（8 类实体 + `inquiry` 兼容字段：`diseases/symptoms/tongueList/pulseList/patternList/causeList/formulaList/herbs/inquiry`）+ `modelAvailable` |

- NER 6 类标签：来源 / 方剂 / 证型 / 病名 / 症状 / 本草（**「来源」不映射到 8 类实体**）；
- 实体带 `confidence` 与 `source`（`model` / `rule`）；中药 `herbs` 含 `dosage`；
- **降级**：`model/` 缺失时服务仍启动，`modelAvailable=false`，仅返回规则兜底 4 类。

## 5. 与 Java 的约定

- Java `application.yml`：`nlp.enabled`（总开关）、`nlp.service-url: http://localhost:8001`；
- Java `nlp.enabled=false` 或本服务未启动 → Java 侧返回 9 个空字段 + `modelAvailable=false`（不做 Java 规则兜底）。

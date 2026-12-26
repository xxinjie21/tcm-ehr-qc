# tcm-ehr-qc 中医电子病历质控系统

[![License](https://img.shields.io/badge/License-MIT-blue.svg)](./LICENSE)

中医电子病历质控系统，面向医疗质控场景，支持 Excel 病历质控、NLP 实体抽取与术语标准化，Spring Boot 4.1.1 后端 + Vue 3 前端 + Python NLP 服务，MySQL / Redis / Elasticsearch。

## 一句话定位

中医电子病历质控 — Spring Boot 4.1.1 + Vue 3 + Python NLP；Excel 病历质控、NLP 实体抽取、术语标准化、ES 全文检索。

## 状态

- 后端：Spring Boot 4.1.1，端口 8080
- 前端：Vue 3 + Vite + Element Plus，端口 3000
- NLP：FastAPI，端口 8001（可选，`llm.enabled=false` 时降级为关键词匹配）

## 亮点/特性

- Excel 病历批量质控，按质量等级（≥80 / 60–79 / <60）自动分档
- NLP 实体抽取（基于 `python-nlp/hwtcmner` 模型）与术语标准化
- ES 全文检索 + Java 侧倒排索引
- Flyway 版本化数据库迁移（V2~V12）
- 前后端分离，API 契约见 `docs/...-openapi.yaml`

## 技术栈

| 层 | 技术 | 版本 | 用途 |
|---|---|---|---|
| 后端 | Spring Boot | 4.1.1 | 业务 API |
| 前端 | Vue 3 + Vite + Element Plus | Vite 6 | 质控页面 |
| NLP | FastAPI + Python | 3.11+ | 实体抽取/术语标准化 |
| 数据库 | MySQL | 8.x | 业务数据 |
| 缓存 | Redis | 5+ | db1 |
| 检索 | Elasticsearch | 7.17.x + IK 分词 | 全文检索 |
| 迁移 | Flyway | — | V2~V12 |

## 架构与目录结构

```
tcm-ehr-qc/
├── database-init.sql            # 初始化建表 DDL
├── docs/                        # 架构/质控标准/质检报告/质量门禁/运维/测试/术语
├── frontend/                    # Vue3 + Vite6 + Element Plus，:3000
├── java-backend/                # Spring Boot 4.1.1 + Spring AI 2.0.1，:8080
│   └── src/main/resources/
│       ├── db/migration/        # Flyway V2~V12
│       └── dictionaries/        # 8 份本地术语词典
├── python-nlp/                  # FastAPI NLP 服务，:8001
│   └── tools/                   # NLP 工具
└── tools/                       # 运维脚本（run-all.ps1 / 启动.bat）
```

## 快速开始

### 前置条件

| 组件 | 版本 | 说明 |
|---|---|---|
| JDK | 17+ | 建议 17 |
| Maven | 3.9+ | |
| Node.js | 18+ | 加入 PATH |
| Python | 3.11+ | `python-nlp/requirements.txt` |
| MySQL | 8.x | 数据库名 `tcm_ehr` |
| Redis | 5+ | db1 |
| Elasticsearch | 7.17.x + IK 分词 | 全文检索 |

### 1. 初始化数据库

```bash
mysql -u root -p --default-character-set=utf8mb4 < database-init.sql
```

> `database-init.sql` 中已包含 `SET NAMES utf8mb4`；Flyway baseline 为 v1，后续迁移在 `java-backend/src/main/resources/db/migration/V2~V12`。优先使用 `CREATE TABLE IF NOT EXISTS`；首次初始化时以 `database-init.sql` 为准，后续以 Flyway 版本文件为准。

### 2. 配置

编辑 `java-backend/src/main/resources/application.yml`：

- 数据库 / Redis 密码：`DB_USERNAME`、`DB_PASSWORD`、`REDIS_PASSWORD`
- `spring.ai.model.*`：API Key 为 `none` 时功能降级
- `llm.enabled`：默认 `false`；`nlp.enabled` 默认 `true`，指向 `:8001`
- 术语词典：`classpath:dictionaries/*.json`，优先本地，缺失时降级为 ES 关键词检索

### 3. 启动

```bash
# 后端 :8080
cd java-backend && mvn spring-boot:run

# 前端 :3000（Vite 代理 /api 到 8080）
cd frontend && npm install && npm run dev

# NLP :8001
cd python-nlp && .venv/Scripts/python.exe -m uvicorn app.main:app --host 127.0.0.1 --port 8001
```

> 若提示 `"node" 找不到`，请将 node.exe 加入 PATH，或使用 `frontend\start.cmd`。  
> `python-nlp/model/` 缺少 `hwtcmner` 模型时 `/health` 返回 `modelAvailable=false`，功能自动降级。  
> 可使用 `tools\启动.bat` 或 `pwsh -File tools\run-all.ps1 -Pick 1` 一键启动全部服务。

### 4. 默认账号

| 账号 | 密码 | 角色 |
|---|---|---|
| admin | 123456 | owner |
| zhangsan | 123456 | 普通用户 |
| lisi | 123456 | 普通用户 |
| auditor | 123456 | 审计员 |

> 默认账号仅用于首次演示，生产环境请立即修改。

## 使用/API 示例

- 接口契约：`docs/...-openapi.yaml`
- 质控流程：上传 Excel → 自动分档 → 人工复核 → 出质检报告
- 术语标准化：调用 NLP 服务，抽取中医实体并写回病历

## 测试与质量门禁

```bash
cd java-backend && mvn test
cd frontend && node node_modules/vite/bin/vite.js build
python-nlp/.venv/Scripts/python.exe python-nlp/scripts/run_tests.py
```

- 后端：Maven 单元测试
- 前端：Vite 生产构建
- NLP：`scripts/run_tests.py`

> 未公开具体覆盖率数字，CI 工作流暂未配置（该仓库无 GitHub Actions 工作流）。

## 设计取舍与已知限制

- **术语词典优先，ES 降级**：本地词典缺失时自动回退到 ES 关键词检索，不中断查询。
- **NLP 模型缺失降级**：`hwtcmner` 模型未就绪时 `/health` 返回 `modelAvailable=false`，实体抽取降级为规则匹配。
- **LLM 可选**：`llm.enabled=false` 时不调用大模型，避免 API Key 缺失导致启动失败。
- 端口占用：MySQL 3306、后端 8080、ES 9200、前端 3000、NLP 8001，启动前请确认未被占用。
- Windows 依赖：`python-nlp\.venv` 需提前 `pip install pymysql`；`pymysql` 缺失会影响部分 NLP 脚本。

## License

[MIT](./LICENSE) © 2026 xxinjie21

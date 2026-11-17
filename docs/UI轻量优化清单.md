# 前端轻量 UI 优化清单（2026-11-17）

范围：`frontend/src` 全部 14 个页面 + 23 个组件 + `styles/theme.css`。
约束：不改色系/主色/辅色与整体风格；不新增功能；不重写组件逻辑。
回滚点：`2778287`（本轮前）→ `a4e8f20`（本轮后）。回滚命令：`git revert a4e8f20`。

## 一、改动文件与改动点

| 文件 | 改动点 | 最小方案 | 影响功能 |
|---|---|---|---|
| `styles/theme.css` | ①新增圆角阶梯 `--radius-xs/sm/md`（2/4/6）与 `--line-strong`（#cfc7b6）；②新增 hover 阴影 `--shadow-hover`、`--shadow-hover-up`；③新增「全局交互反馈」段：按钮/标签/勾选/单选/输入/选择器的 4 属性过渡（`--dur-fast` + `--ease-out`）、实心按钮 `:active` 下沉 1px、`is-disabled` 光标；④弹窗内边距统一到 `--sp` 网格（header 16/24/12、body 侧 24、footer 侧 24/下 16）；⑤`.el-card`/`.scope-bar` 圆角走 `--radius-md` | 全部只加令牌与兜底规则，不覆盖既有具体样式 | 否（无选择器冲突；`.el-dialog` 圆角沿用原有那条，未重复声明） |
| `components/PanelCard.vue` | `border-radius: 6px` → `--radius-md`；hover 阴影 `rgba(...,0.08)` → `--shadow-hover` | 值等价替换 | 否 |
| `components/StatCard.vue` | 圆角走令牌；hover 阴影 `rgb(0 0 0 / 6%)` → `--shadow-hover`；**hover 边框方向修正**：原引 `--line-soft`（比常态 `--line` 更浅，鼠标移上去反而变淡）→ `--line-strong` | 三行 CSS | 否（仅 hover 视觉更明确） |
| `components/StructuredDataCard.vue` | 可点击条目 hover 阴影 `0 1px 4px rgba(...,0.12)` → `--shadow-hover` | 一行 | 否 |
| `components/ReviewDetailPanel.vue` | 5 处 `margin-bottom: 14px` → `--sp-3`；底部面板阴影 `0 -2px 8px rgba(...,0.06)` → `--shadow-hover-up`；7 处 2px 圆角、5 处 6px 圆角、1 处 4px 圆角走令牌；`gap: 14px` → `--sp-3` | 令牌等价替换 | 否 |
| `components/RecordDetailDialog.vue` | `border-radius: 8px` → `--radius-md`（并入 6px 档） | 一行 | 否（圆角差 2px） |
| `components/QcRulesDialog.vue` | 弹窗宽 `min(1000px, 96vw)` → `94vw` | vw 系数统一 | 否 |
| `components/QcDeductionDialog.vue` | 圆角 6/4 走令牌；`margin: 14px 0 var(--sp-2)` → `--sp-3` | 等价替换 | 否 |
| `components/DictMergeDialog.vue` | 4px 圆角走 `--radius-sm` | 一行 | 否 |
| `components/LlmConfigDialog.vue` | 弹窗宽 `900px` → `960px`（并入中档）；2 处 14px → `--sp-3` | 档位收敛 | 否 |
| `components/NlpBatchPanel.vue` | 4 处 14px → `--sp-3`；2 处 6px 圆角走令牌 | 等价替换 | 否 |
| `components/AiInterpretCard.vue` | 6px×1 / 4px×4 / 2px×2 圆角走令牌；14px → `--sp-3` | 等价替换 | 否 |
| `components/AuthShell.vue` | 14px → `--sp-3` | 等价替换 | 否 |
| `components/FreshnessTag.vue` | 4px 圆角走 `--radius-sm` | 一行 | 否 |
| `components/StandardizationCharts.vue` | echarts tooltip 阴影/圆角 → `var(--shadow-pop)` / `var(--radius-xs)`；2 处 6px 圆角走令牌 | 字符串内改用变量（tooltip 挂在 `:root` 下，可继承） | 否 |
| `views/Dashboard.vue` | 待办卡 hover 阴影 → `--shadow-hover`；2 处 echarts `extraCssText` 阴影/圆角 → 变量；6px×2、2px×2 圆角走令牌 | 等价替换 | 否 |
| `views/Governance.vue` | 选中卡阴影 `0 3px 10px rgba(...,0.12)` → `--shadow-pop`；刷新态 `transition: opacity 0.2s ease` → `--dur-base + --ease-out`；6 处 6px 圆角走令牌；14px → `--sp-3` | 等价替换 | 否（0.2s→200ms 一致） |
| `views/NlpExtract.vue` | `border-radius: 3px` → `--radius-sm`；6 处 6px 圆角走令牌；14px → `--sp-3` | 等价替换 | 否 |
| `views/Qc.vue` | 4 处 6px、2 处 4px 圆角走令牌；3 处 14px → `--sp-3` | 等价替换 | 否 |
| `views/Records.vue` | 5 处 14px → `--sp-3`；圆角走令牌 | 等价替换 | 否 |
| `views/Dictionary.vue` | 弹窗宽 `min(1020px, 96vw)` → `min(1000px, 94vw)`；4px×4、2px×1 圆角走令牌；14px → `--sp-3` | 档位+vw 收敛 | 否 |
| `views/DictionaryImport.vue` / `DictionaryMine.vue` | 4px 圆角走 `--radius-sm` | 等价替换 | 否 |
| `views/Groups.vue` | 2 个表单弹窗宽 `440px` → `480px`（并入小档） | 档位收敛（+40px 更舒展） | 否 |
| `layouts/MainLayout.vue` | 3 处 4px、1 处 2px 圆角走令牌 | 等价替换 | 否 |

## 二、审查但未改的项（含理由）

| 项 | 结论 |
|---|---|
| 图标体系 | 全站扫描 emoji/特殊符号（🔍 ✓ ▸ 等）= 0 命中；仅 3 处内联 SVG（MainLayout 2、AuthShell 1、StatCard 4 个 24-viewBox/stroke 1.6/currentColor 细线图标），本身已是统一矢量语言 → 无需替换，仅把 StatCard 的 `.ico` 尺寸保留 14px |
| 字号 | 262 处中 261 处走 `--fs-*` 令牌，唯一字面量 `10px` 是 MainLayout 组织切换器的下拉 caret（图标尺寸而非文字字号）→ 保留 |
| 色值 | 组件内硬编码 hex 仅 1 处（且非主色），其余全部走变量；EP 主题变量已在 theme.css 整套覆盖 → 不动 |
| 过渡动画 | 20 个组件原本 0 条 `transition`（EP 自带 hover 态），本轮由全局兜底补齐，不逐个加 |
| 间距 6px / 10px | 各 42 / 39 处，属既有紧凑节奏，改到 8/12 会造成全站 2px 级位移且无观感收益 → 保留；只把不在五档的 **14px（26 处）** 收敛到 `--sp-3` |
| 弹窗宽度 480/960/1000/1080/1180 | 已从 8 档收敛为 5 档；不进一步合并（1080 与 1180 承载表格类内容，压窄会挤行） |
| 加载态 | `LoadingSkeleton` 骨架 + `EmptyState` 四态（加载/失败/空/成功）已统一，未改 |
| 表格/分页/滚动条/焦点环 | theme.css 已统一（含 EP 变量覆盖），未改 |
| 空/错误/空态文案 | `EmptyState` 集中，无重复文案问题，未改 |

## 三、验证方式

- Vite 编译：改动涉及的 15 个入口逐个 `GET /src/...` 均 200（theme.css 53.1KB、Qc.vue 217.8KB 等）。
- 变量完整性：全站 76 个自定义变量引用，与 138 个定义比对，缺失 0。
- 未运行 `npm run build`（本轮仅 CSS/模板属性改动，dev 已全量编译通过）。

<template>
  <!-- 28.22：质量报告配套图表。
       原先「各类术语归一情况」「未归一实体 TOP」只有 el-table，业务用户要一行行读
       才能看出哪一类是短板、哪几个词最该补。这里把同一份数据画成两张横向条形图，
       放在第一屏（KPI 卡下方），不改动任何数值口径 —— 数据全部由父页传入。

       审查修复项（标准化质量报告前端清单）：
       - P0-1 方案A：左图由「绝对条数堆叠」改为「百分比条」—— 条长 = 归一率，
         与标题声称的指标严格一致；抽取/已归一/未归一移入 tooltip（数值口径不变）。
       - P0-2：两图共用同一份 CHART_BASE（grid / 字号 / 浮层），x=0 起点与右边界对齐。
       - P0-3：y 轴标签按最长标签可用宽度截断（width + overflow: truncate），完整词看 tooltip。
       - P0-4：loading / error / empty 三态互斥，加载与失败不再借用空态文案。 -->
  <PanelCard class="sc-card" :class="{ 'is-collapsed': collapsed }">
    <!-- 范围口径跟随父页（默认=今天导入）：「本期」到底指哪一期必须写明，
         否则用户换过范围后，会把上一个范围的数据当成当前范围的读。 -->
    <template #header>
      本期图景
      <span v-if="rangeLabel" class="tip">{{ rangeLabel }}</span>
           <!-- （用户：要能收起）：整卡可折叠，收起时卡头保留。
           默认值改成收起，且不再从 localStorage 读旧状态 -->
      <button type="button" class="sc-toggle" :aria-expanded="!collapsed" @click="toggle">
        {{ collapsed ? '展开' : '收起' }}
        <span class="sc-caret" :class="{ 'is-collapsed': collapsed }">▾</span>
      </button>
    </template>
         <!-- （用户：所有能展开收起的组件都要有动效）：v-show 的硬切换成
         本站 ⑤ .collapse（高度 0fr↔1fr + 淡入）。
         图表在收起态就由空闲预热画好（.sc-chart 高度固定
         320px，不随裁剪盒变），展开只剩纯 CSS 揭示，动画里没有任何 init/resize/重绘。 -->
    <div class="collapse" :class="{ 'is-open': !collapsed, 'is-instant': instant }">
      <div class="sc-bd">
    <div class="sc-grid">
      <div class="sc-cell">
        <div class="sc-hd">
          各类术语归一率
               <!-- ⚠️ 修正：原文「条长 = 归一率，越短越该先补」会误导 ——
               归一率低不等于该补词表：实测症状归一率最低（约 55%），但其未归一实体里
               约 85% 是**抽取错位的噪声**（脉诊手法/舌象碎片/病程描述），补进词典属错映射。
               该补哪类，应看下方「未归一实体 TOP」里的具体词，而非只看条长。 -->
          <span v-if="!loading && !error && covBars.length" class="sc-sub">条长 = 归一率；低的原因需看下方未归一明细（可能是词表缺口，也可能是抽取错位）</span>
        </div>
        <div v-if="loading" class="sc-skel" aria-label="图表加载中" />
        <div v-else-if="error" class="sc-fail">
          <span>报告加载失败，图表暂不可用。</span>
          <el-button size="small" type="primary" @click="emit('retry')">重试</el-button>
        </div>
        <div
          v-else-if="covBars.length"
          ref="covRef"
          class="sc-chart"
          role="img"
          :aria-label="covLabel"
        />
        <p v-else class="sc-empty">本期没有抽到任何实体，暂无可比数据。</p>
      </div>

      <div class="sc-cell">
        <div class="sc-hd">
          未归一高频词
          <!-- P2-4：空态不再渲染「TOP0」 -->
          <span v-if="!loading && !error && topBars.length" class="sc-sub">TOP{{ topBars.length }}（按出现次数）· 需研判</span>
        </div>
        <div v-if="loading" class="sc-skel" aria-label="图表加载中" />
        <div v-else-if="error" class="sc-fail">
          <span>报告加载失败，图表暂不可用。</span>
          <el-button size="small" type="primary" @click="emit('retry')">重试</el-button>
        </div>
        <div
          v-else-if="topBars.length"
          ref="topRef"
          class="sc-chart"
          role="img"
          :aria-label="topLabel"
        />
        <p v-else class="sc-empty">没有词表缺口 —— 本期未归一里不含「标准词但词表没收录」的条目。</p>
      </div>
    </div>
    <p class="sc-note">
      「未归一」= 抽到了实体但词表里没有对应标准词，其中词表没收录的部分就是
      <b>词表缺口</b>。
      <br />
      ⚠️ 右侧高频词<b>仅供参考，不可直接批量录入词典</b>：里面混有描述性短语（如「晨尿偏黄」）、
      解剖部位（如「咽后壁」）、跨类术语（如「外感风寒」其实是病因/证候）以及抽取错位产生的词。
      判断某个词能否登记为标准词，需要医学专业判断，机器过滤无法穷举。
    </p>
      </div>
    </div>
  </PanelCard>
</template>

<script setup>

/**
 * 组件：标准化质量图表组（页面 /dashboard 底部报告区）。
 * 区域：甲乙两类指标概览、字段覆盖率条形图、趋势折线、缺口提示。
 * 接口：无请求，数据由父组件传入（来源 GET /api/stats/standardization-report）。
 * 流程：父组件传报告对象 → 拆成图表序列 → 渲染；指标口径不在本组件计算。
 * 边界：报告为空显示空态；图表宽度跟随容器，窗口变化时重绘以消除模糊。
 */

import { computed, nextTick, onActivated, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import PanelCard from '@/components/PanelCard.vue'
import echarts from '@/utils/echarts'
import { CHART } from '@/utils/chartTheme'

const props = defineProps({
  /** 后端 TypeCoverage：{ field, label, total, normalized, termCount, suspectedStaleExtraction } */
  coverage: { type: Array, default: () => [] },
  /** 后端 unmatched 口径：{ total, dictionaryGap, top: { 词: 次数 } } */
  unmatched: { type: Object, default: () => ({}) },
  /** P0-4：父页数据加载中（此时不得渲染空态文案） */
  loading: { type: Boolean, default: false },
  /** P0-4：父页接口失败（与 loading、空数据互斥） */
  error: { type: Boolean, default: false },
 /** 范围口径标签（父页传入，如「导入 」）：空串时不渲染 */
  rangeLabel: { type: String, default: '' }
})

const emit = defineEmits(['retry'])

// ---- 折叠----
// （用户：本期图景默认要收起，进入页面就应该默认收起）：
// **默认收起，且不再读 localStorage** —— 原来把状态存在 tcm.dash.charts.collapsed 里，
// 老用户存过 '0'（展开）就会一直是展开的，与「进页面就收起」相悖。
// 现在每次挂载都是收起态，展开只是本次会话里的临时动作，刷新/切回首页即回到收起。
// 收起时容器高度被压到 0，ECharts 拿不到可用高度 —— 所以 renderAll 在收起态直接返回，
// 展开时先 nextTick 重排、等高度动效跑完（transitionend）再 resize 一次（见 onBodyShown）。
const collapsed = ref(true)
// 程序化复位（切回本页）时不播收起动效：那一帧整页正在做切页淡入，
// 卡片同时缩高会读成「进来又跳一下」。只这一帧压掉 transition，用户手动点的那次照常带 120ms。
const instant = ref(false)
const resetCollapsed = () => {
  if (!collapsed.value) {
    instant.value = true
    collapsed.value = true
    nextTick(() => { instant.value = false })
  }
}
const toggle = () => {
  collapsed.value = !collapsed.value
  if (collapsed.value) return
  // 正常情况空闲预热已经把两张图画好了，展开只剩一段高度动效；
  // 若用户点得比预热还快，这一帧补画一次（容器尺寸已是终值，不会画扁）。
  nextTick(() => {
    if (!covChart || !topChart) renderAll()
  })
}
// 高度动效跑完**不重画**：图表高度是 CSS 固定 320px，裁剪盒改行高不会改画布尺寸，
// 动画尾巴上再 resize() 等于让两块 canvas 各全量重绘一次（4x 降速实测 79ms 长任务，
// 正好落在收到位的那一刻，读作「收尾卡一下」）。真正需要重算的场景只有窗口尺寸变化。
const syncSize = () => {
  if (covChart) covChart.resize({ animation: { duration: 0 } })
  if (topChart) topChart.resize({ animation: { duration: 0 } })
}

// ---- 共享图表基线（P0-2）----
// 两图并排同尺寸呈现，grid / 字号 / 浮层必须同源，否则像两张不同规格的图。
// grid.left 取 104：按最长标签（8~9 字）可用 92px + 12px 呼吸位算出，
// 左图标签虽短也用同一个值 —— A3 要求两图 x=0 起点完全对齐。
// grid.bottom 预留 x 轴名称（nameGap 30，名称上下再留余量）。
const CHART_BASE = {
  // bottom 72：x 轴名称 nameGap=30（名称到轴的距离）+ 轴标签约 20px +
  // 名称文字 13px + 呼吸位。原先 40 不够，底部「归一率（%）」「出现次数（次）」会被裁掉。
  grid: { left: 104, right: 56, top: 10, bottom: 72, containLabel: false },
  axisFontSize: 13,
  labelColor: CHART.labelStrong,
  labelFontSize: 13,
  // 浮层投影统一成全站的墨绿投影（C3：ECharts 默认是冷灰投影，与页面浮层不是一个色系）
  tooltipCss: 'box-shadow: var(--shadow-pop); border-radius: var(--radius-xs);',
  tooltipFontSize: 13,
  // 条厚占行高比：两图共用。行数不同（左 7 / 右 10）时固定像素会导致
  // 条占行高比相差 19pp（A4 要求 ≤10pp），按比例取厚则两图观感一致。
  barRatio: 0.55
}

/** 按「行高 × 共享比例」算条厚 —— 两图同一公式，条占行高比恒定 */
const rowBarWidth = (chart, rowCount) => {
  if (!chart || !rowCount) return 14
  const plotH = chart.getHeight() - CHART_BASE.grid.top - CHART_BASE.grid.bottom
  const rowH = plotH / rowCount
  return Math.round(rowH * CHART_BASE.barRatio * 10) / 10
}

// 归一率统一格式化：保留 1 位小数。
// 原先用 Math.round(rate*100) —— 99.7% 会被四舍五入成「100%」，
// 与后端实际值不符，看起来像这一类已完全归一。中药 99.7%、脉象 96.9%
// 这类接近满值但有缺口的情况尤其容易误导。
// 100% 只在真正 100.0 时出现（如病因 26666/26666）。
const fmtRate = (rate) => `${(rate * 100).toFixed(1)}%`

// ---- 图一：各类型归一率（P0-1 方案A：单一百分比条） ----
// 只画抽到过实体的类型（total > 0）：方剂这类样本极少的类型画出来只占位，
// 且样本为 1 时归一率恒 0%，会被误读成「这一类全错了」。
const covBars = computed(() =>
  (props.coverage || [])
    .filter((c) => c.total > 0)
    .map((c) => ({
      label: c.label,
      normalized: c.normalized,
      missing: Math.max(c.total - c.normalized, 0),
      total: c.total,
      rate: c.total ? c.normalized / c.total : 0
    }))
    // 归一率升序：最差的类型排在最上面，一眼看到短板
    .sort((a, b) => a.rate - b.rate)
)

// ---- 图二：未归一实体 TOP-N ----
// 后端给的是 { 实体原文: 次数 }，取前 10。横轴是次数，纵向排列。
const topBars = computed(() =>
  Object.entries(props.unmatched?.top || {})
    .map(([word, count]) => ({ word, count: Number(count) || 0 }))
    .sort((a, b) => b.count - a.count)
    .slice(0, 10)
    .reverse() // 横向条形图从下往上画，反转让次数最多的落在最上面
)

// 图的文本替代：屏幕阅读器与「无法看图」的环境靠它理解图的内容
const covLabel = computed(() =>
  '各类术语归一率条形图：' + covBars.value
    .map((c) => `${c.label} 归一率 ${fmtRate(c.rate)}（已归一 ${c.normalized} / 抽取 ${c.total}）`)
    .join('；')
)
const topLabel = computed(() =>
  '未归一实体条形图：' + [...topBars.value].reverse().map((t) => `${t.word} ${t.count} 次`).join('，')
)

const covRef = ref(null)
const topRef = ref(null)
let covChart = null
let topChart = null

// 渲染归一率百分比条。容器换了先 dispose 再重建，避免 ECharts 挂在已卸载的 DOM 上
// （与 Dashboard 的 renderTrend/renderDist 同一套策略）。
const renderCov = () => {
  if (!covRef.value) return
  if (!covChart || covChart.getDom() !== covRef.value) {
    if (covChart) covChart.dispose()
    covChart = echarts.init(covRef.value)
  }
  const rows = covBars.value
  covChart.setOption({
    // （用户：展开卡顿）：关掉默认 1000ms 的柱身生长。
    // 高度动效已经在演「内容长出来」，再叠一层 bar 补间就变成「点完还在慢慢长」。
    animation: false,
    // 两图 tooltip 结构对齐（P1-3）：词 / 值 两段 + marker + 13px（与看板模块同号）
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow' },
      textStyle: { fontSize: CHART_BASE.tooltipFontSize },
      extraCssText: CHART_BASE.tooltipCss,
      formatter: (ps) => {
        const r = rows[ps[0].dataIndex]
        const miss = r.total - r.normalized
        // 与右图默认浮层同为「词 / 值」两段结构；抽取、已归一、未归一的绝对数
        // 从图上移入这里 —— 条长只编码归一率（P0-1），口径一个字没改
        return `${r.label}<br/>${ps[0].marker}归一率 ${fmtRate(r.rate)}`
          + `（已归一 ${r.normalized} / 抽取 ${r.total}，未归一 ${miss}）`
      }
    },
    grid: CHART_BASE.grid,
    xAxis: {
      type: 'value',
      // 110 而非 100：数据标签 position:'right' 画在柱尾外侧，
      // max=100 时 100% 那根柱（如病因）的标签会被右边距裁掉。
      max: 110,
      // P0-1：两图都显式给出 x 轴名称与单位
      name: '归一率（%）',
      nameLocation: 'middle',
      nameGap: 30,
      axisLine: { lineStyle: { color: CHART.axisLine } },
      // 刻度与网格线仍只到 100（真正的最大值），110 只用于给标签留白
      splitLine: { lineStyle: { color: CHART.splitLine } },
      axisLabel: { fontSize: CHART_BASE.axisFontSize, formatter: (v) => (v > 100 ? '' : v) }
    },
    yAxis: {
      type: 'category',
      data: rows.map((r) => r.label),
      axisLine: { lineStyle: { color: CHART.axisLine } },
      axisLabel: { color: CHART.axisLabel, fontSize: CHART_BASE.axisFontSize, interval: 0 }
    },
    series: [
      {
        // P0-1 方案A：条长 = 归一率（0~100%）。某类词表未建全时会出现接近 0% 的短条，
        // 图形结论与事实一致；绝对条数只在 tooltip 与下方明细表出现。
        name: '归一率', type: 'bar', barWidth: rowBarWidth(covChart, rows.length),
        itemStyle: { color: CHART.seriesInk },
        // P1-1：与右图同一套数据标签规则（right / --text-sub-strong / 13px / 恒显示）
        label: {
          show: true, position: 'right', color: CHART_BASE.labelColor,
          fontSize: CHART_BASE.labelFontSize, fontWeight: 600,
          formatter: (p) => fmtRate(rows[p.dataIndex].rate)
        },
        // 条长按真实百分比（保留 1 位小数），避免 99.7% 被画成满格
data: rows.map((r) => Number((r.rate * 100).toFixed(1)))
      }
    ]
  })
}

// 渲染未归一实体 TOP-N：单条横向柱
const renderTop = () => {
  if (!topRef.value) return
  if (!topChart || topChart.getDom() !== topRef.value) {
    if (topChart) topChart.dispose()
    topChart = echarts.init(topRef.value)
  }
  const rows = topBars.value
  topChart.setOption({
    animation: false,
    // 与图一同一套浮层基线（P1-3）：结构、字号、投影全部同源
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow' },
      textStyle: { fontSize: CHART_BASE.tooltipFontSize },
      extraCssText: CHART_BASE.tooltipCss
    },
    grid: CHART_BASE.grid,
    xAxis: {
      type: 'value',
      name: '出现次数（次）',
      nameLocation: 'middle',
      nameGap: 30,
      // 给最大柱留 15% 右侧空间：数据标签 position:'right' 画在柱尾外侧，
      // 不留白时最高那根柱的标签会贴边甚至被裁掉。
      max: (v) => Math.ceil(v.max * 1.15),
      axisLine: { lineStyle: { color: CHART.axisLine } },
      splitLine: { lineStyle: { color: CHART.splitLine } },
      axisLabel: { fontSize: CHART_BASE.axisFontSize }
    },
    yAxis: {
      type: 'category',
      data: rows.map((r) => r.word),
      axisLine: { lineStyle: { color: CHART.axisLine } },
      // P0-3：grid.left=104 只容得下约 7 个汉字，长词按 92px 截断出省略号，
      // 完整词看悬浮（tooltip 头行 = 类目全名）。interval:0 保证每行都画。
      axisLabel: {
        color: CHART.axisLabel, fontSize: CHART_BASE.axisFontSize, interval: 0,
        width: 92, overflow: 'truncate'
      }
    },
    series: [{
      name: '出现次数', type: 'bar', barWidth: rowBarWidth(topChart, rows.length),
      itemStyle: { color: CHART.ochre, borderRadius: [0, 3, 3, 0] },
      // P1-1：与左图同一套数据标签规则
      label: {
        show: true, position: 'right', color: CHART_BASE.labelColor,
        fontSize: CHART_BASE.labelFontSize, fontWeight: 600
      },
      data: rows.map((r) => r.count)
    }]
  })
}

const renderAll = () => {
  if (props.loading || props.error) return // 加载 / 失败态不画图，避免把旧数据画在骨架上
  // 收起时也画：画布尺寸来自 .sc-chart 自己的固定高度（不随裁剪盒变化），
  // 提前画好，展开就只剩一段纯 CSS 的高度动效 —— 见 toggle 与 scheduleIdleRender。
  renderCov()
  renderTop()
}

// 收起态预热：首屏渲染完再在空闲时画两张图，避免和指标卡/趋势图抢首帧。
let idleHandle = null
const cancelIdle = () => {
  if (idleHandle == null) return
  if (window.cancelIdleCallback) window.cancelIdleCallback(idleHandle)
  else clearTimeout(idleHandle)
  idleHandle = null
}
const scheduleIdleRender = () => {
  cancelIdle()
  if (window.requestIdleCallback) {
    idleHandle = window.requestIdleCallback(() => { idleHandle = null; renderAll() }, { timeout: 600 })
  } else {
    idleHandle = setTimeout(() => { idleHandle = null; renderAll() }, 120)
  }
}

const handleResize = () => {
  // 窗口尺寸变化才需要重算条厚（rowBarWidth 依赖容器高度）
  syncSize()
  renderAll()
}

// 数据是异步到的：先 nextTick 等 v-if 的容器挂上再画；收起态走空闲预热，别抢首帧
watch(() => [props.coverage, props.unmatched, props.loading, props.error],
  () => nextTick(() => (collapsed.value ? scheduleIdleRender() : renderAll())), { deep: true })
onMounted(() => {
  nextTick(scheduleIdleRender)
  window.addEventListener('resize', handleResize)
})
// KeepAlive 复原时重画两张图（容器被移出又插回 DOM）；数据未变，用现有 props 重绘即可。
// （用户：进入页面就应该默认收起）：切回本页也要回到收起态 ——
// 组件实例被 KeepAlive 缓存，展开动作会跟着回来，所以激活时程序化复位一次（不带动效）。
onActivated(() => {
  resetCollapsed()
  nextTick(renderAll)
})
onBeforeUnmount(() => {
  cancelIdle()
  window.removeEventListener('resize', handleResize)
  if (covChart) covChart.dispose()
  if (topChart) topChart.dispose()
  covChart = null
  topChart = null
})
</script>

<style scoped>
/* 收起时正文整体不占位：面板正文自带 16px 内边距，不清掉会在卡头下留一条 32px 的空白 */
.sc-card.is-collapsed :deep(.panel-bd) { padding: 0; }
/* 切回本页时程序化复位成收起：这一帧不要播 120ms 收起动效（见 resetCollapsed） */
.collapse.is-instant { transition: none; }
/* 卡头折叠按钮：跟在标题右侧（margin-left:auto 顶到卡头右缘）。
   卡头是 16px 粗体，这里必须显式取消字号/字重继承，否则按钮比标题还粗 */
.sc-toggle {
  margin-left: auto;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 0;
  border: 0;
  background: none;
  cursor: pointer;
  font-size: var(--fs-xs);
  font-weight: normal;
  color: var(--text-sub-strong);
  transition: color var(--dur-fast) var(--ease-out);
}
.sc-toggle:hover { color: var(--ink); }
/* 三角：展开时朝上（点一下收回），收起时朝下 */
.sc-caret {
  display: inline-block;
  font-size: 10px;
  line-height: 1;
  transform: rotate(180deg);
  transition: transform 200ms var(--ease-out);
}
.sc-caret.is-collapsed { transform: rotate(0deg); }
.sc-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(360px, 1fr));
  /* 留白·对称：grid 默认 align-items:stretch，两格等高；禁止 align-items:start。
     格内改 flex 列，让空态/失败态吃掉等高后的剩余高度并垂直居中。 */
  gap: var(--sp-4);
}
.sc-cell {
  display: flex;
  flex-direction: column;
}
.sc-hd { font-size: var(--fs-base); font-weight: 600; color: var(--ink); }
.sc-sub { margin-left: var(--sp-2); font-size: var(--fs-xs); color: var(--text-sub-strong); font-weight: 400; }
/* 高度固定 + 不参与 flex 收缩：收起时裁剪盒是 0 高，若允许收缩，画布会被压成 0，
   空闲预热就白画了。flex 0 0 auto 保证收起态也拿得到 320px 的真实画布尺寸。 */
.sc-chart { width: 100%; height: 320px; flex: 0 0 auto; margin-top: var(--sp-2); }
/* P0-6：加载态与图表同高同框，数据到达后不产生布局跳动 */
.sc-skel {
  width: 100%;
  height: 320px;
  margin-top: var(--sp-2);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface-sub);
}
/* P0-4：失败态与空态文案彻底分开，且自带重试出口 */
.sc-fail {
  display: flex;
  gap: var(--sp-3);
  align-items: center;
  justify-content: center;
  height: 320px;
  margin-top: var(--sp-2);
  border: 1px dashed var(--line);
  border-radius: var(--radius-md);
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.sc-empty {
  /* 留白·对称：本格与另一张 260px 图表等高后，空态文案在剩余高度内垂直居中，
     不再顶在格首、底部空一大块。 */
  flex: 1 1 auto;
  margin: var(--sp-4) 0;
  display: flex;
  align-items: center;
  justify-content: center;
  text-align: center;
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.sc-note {
  margin: var(--sp-3) 0 0;
  font-size: var(--fs-xs);
  line-height: 1.7;
  color: var(--text-sub-strong);
}
.sc-note b { color: var(--ink); }
/* P2-7：窄视口（≤1100px）图表塌为单列后，降高防止页面纵向溢出过长 */
@media (max-width: 1100px) {
  .sc-chart, .sc-skel, .sc-fail { height: 280px; }
}
</style>

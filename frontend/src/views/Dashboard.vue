<template>
  <!-- 首页看板：只留 4 块 —— 待办快捷条 + 3 张指标卡 + 质控趋势 + 评分分布/科室合格率 -->
  <div ref="pageRef">
    <!-- P0-1：范围查询全站统一 —— 原先本页独用 StatsFilter（开单科室 150px + 两个单日期
         150px、自带查询重置），与其余 7 页的 RangeFilter（科室/就诊时间/导入时间/分级）
         字段、外形、宽度都不一样。现改为同一个 RangeFilter + 同一条 ScopeBar，
         位置也从「页面第一条」保持不变（内容区最顶部、紧贴第一张卡）。
         本页只按「科室 + 就诊时间」收窄（导入时间/分级对看板无意义，故隐藏）。 -->
    <ScopeBar>
      <RangeFilter v-model="filter" :show-grade="false" :show-import="false" />
           <!-- （用户：所有「查询 / 重置」按钮大小与样式要一致）：
           本页原先是唯一一对手写「图标 + 查 询 / 重置」文字按钮，与其余页的圆形图标按钮不是一套。
           这里改成与 Records / Review / Qc / Dictionary / AuditLog 完全相同的写法：
           查询 = 主色圆形（带 loading），重置 = 白底圆形（loading 时禁用），尺寸走默认档。 -->
      <el-button type="primary" circle :loading="loading" title="查 询" aria-label="查 询" @click="loadAll">
        <AppIcon name="search" />
      </el-button>
      <el-button circle :disabled="loading" title="重置筛选条件" aria-label="重置筛选条件" @click="resetFilters">
        <AppIcon name="refresh" />
      </el-button>
      <span class="tip">范围对下方指标卡与图表同时生效；待办条的「待复核」为全量</span>
    </ScopeBar>

    <!-- 待办快捷条；无权限的卡片置灰并标注，避免点了才被 403 弹回
         用 button 而非 div：天然可聚焦、支持 Enter/Space
         V1：内部改横向 —— 数字+标签靠左、箭头贴右缘。
         原竖排在 ~770px 宽的栅格卡里只占 44px，右侧 ~90% 全空；
         只重排既有子元素（数字/标签/箭头），不新增业务文案。 -->
    <section class="todo-bar">
      <button
        type="button"
        class="todo"
        :class="{ warn: overview.pendingReviewCount > 0 }"
        @click="go('/review', '人工复核')"
      >
        <span class="todo-main">
          <span class="todo-num">{{ overview.pendingReviewCount }}</span>
          <span class="todo-lbl">待复核</span>
        </span>
        <AppIcon name="chevron-right" :size="18" class="todo-arrow" />
      </button>
      <button
        type="button"
        class="todo"
        :class="{ warn: govern.pendingGovern > 0, readonly: !canVisit('清洗与导出') }"
        @click="go('/governance', '清洗与导出')"
      >
        <span class="todo-main">
          <span class="todo-num">{{ govern.pendingGovern }}</span>
          <span class="todo-lbl">待清洗</span>
        </span>
        <!-- 无权限时不渲染箭头：置灰卡不该暗示「可点进去」 -->
        <AppIcon v-if="canVisit('清洗与导出')" name="chevron-right" :size="18" class="todo-arrow" />
      </button>
      <!-- 「病历总数」原来也在这里占一张可点卡片，但它没有动作语义（点进去只是跳质控页），
           而且与下方指标卡的同一个数字重复。待办条只留动作型入口，数字看指标卡。 -->
    </section>

    <!-- P0-3：这里原来是整块 v-loading 遮罩（筛选条虽保持可交互，但遮罩把三张指标卡
         与两张图的标题、上一批数字全盖住了）。现在按区域各自表达加载态：
         指标卡未返回时显示「—」（StatCard 自身处理 null），
         图/排名区由各自的 EmptyState 渲染骨架屏（见 components/LoadingSkeleton.vue），
         加载中的动效来自骨架呼吸 + 顶部「查 询」按钮的 loading 圈。 -->
    <div>
      <!-- 3 张指标卡；tone 决定数字配色（green 达标 / ochre 待办 / red 异常）。
           「待复核」不在这一排 —— 那个数字只出现在上方待办条（25.6：同一屏一次即可，
           两处都有会让看板与待办条各说一个数、对不上时无从判断谁对）。
           对标 E3「一个指标只出现一次且可下钻」：卡片即入口 —— 点了带上对应筛选去列表页，
           而筛选能落在 URL 上（对标 E5），所以下钻后的页面是可刷新、可分享的。 -->
           <!-- 不再挂 .stagger-in：.stats 是 grid 栅格条，reveal.js 的
           「栅格拆条」已经把这 5 张卡拆成 .rv-in 的独立块、按 24ms 步进编号。
           两条动画源同时命中同一批卡 = 切换页面时先浮起、.rv-in 摘除后 stagger 又从
           opacity 0 重播一遍（实测第 3/4 张 opacity 0.81 → 0.18 → 1），就是用户说的「闪一下」。
           入场只由 .rv-in 负责。 -->
      <div class="stats">
        <!-- note：口径说明，文案取自本页既有 .stats-note（不编造业务数字） -->
        <StatCard label="病历总数" :value="overview.totalRecords" icon="record"
          note="当前筛选范围" clickable @click="drill('')" />
        <StatCard label="质控合格率" :value="overview.qualifiedRate" tone="green" suffix="%" icon="rate"
          note="分级「合格」的病历占比" clickable @click="drill('合格')" />
        <StatCard label="无效数据" :value="overview.invalidCount" tone="red" icon="invalid"
          note="质控判定无有效内容" clickable @click="drill('无效')" />
        <!-- 术语标准化两张卡（批次 28 由独立报告页并入）：分母是实体数，与上方合格率不同。
             note 里点明口径，两串数字并排时不至于被读成同一个率。 -->
        <StatCard label="术语归一率" :value="symRate" :loading="reportLoading" tone="green" suffix="%" icon="rate"
          :note="reportLoading ? '术语报告加载中…'
            : symRate === null ? '当前范围无抽取实体' : '抽到的实体映射到标准术语的占比'" />
        <StatCard
          :label="worstField ? `覆盖最低：${worstField.label}` : '覆盖最低字段'"
          :value="worstField ? Math.round((worstField.normalized / worstField.total) * 1000) / 10 : null"
          :loading="reportLoading"
          :tone="worstField && worstField.normalized / worstField.total < 0.9 ? 'ochre' : 'green'"
          suffix="%"
          icon="rate"
          :note="reportLoading ? '术语报告加载中…'
            : worstField ? `已归一 ${worstField.normalized} / 共 ${worstField.total} 个实体` : '当前范围无数据'"
        />
      </div>

      <!-- 只有「待复核」与其余数字口径不同（卡片随筛选、它恒全量），不点明会让用户
           以为筛选没生效。合格率/无效的定义已由各卡自带的 note 说明，此处不再重复。 -->
      <p class="stats-note">
        指标卡和图表都随筛选变化；待复核看全量。
      </p>

      <!-- 质控趋势（跨整行） -->
      <PanelCard title="质控趋势（按月）" class="mb">
        <!-- 数据时间提到标题行末：图表前的正文从图开始 -->
        <template #header>
          <span>质控趋势（按月）</span>
          <FreshnessTag :time="loadedAt" reason="数据为本次页面读取时刻；解析/质控更新后请刷新" />
        </template>
        <div
          v-if="extra.trend.length"
          ref="trendRef"
          class="chart-tall"
          role="img"
          :aria-label="trendLabel"
        />
        <EmptyState v-else :failed="failed" :loading="loading" text="暂无趋势数据" @retry="loadAll" />
        <!-- P5.2：趋势被截到最近 12 个月时告知，避免误以为只有这些数据 -->
        <p v-if="extra.trendTruncated" class="trend-trunc">仅展示最近 12 个月（更早的月份已省略）</p>
        <!-- L1：两条线都完全无波动时给一行文字结论，替代「图是平的」这个纯视觉信息；
             月份数取实际展示条数，数据不足 12 个月时不谎称「近 12 个月」 -->
        <p v-if="trendFlat" class="trend-flat">近 {{ (extra.trend || []).length }} 个月无波动</p>
      </PanelCard>

           <!-- 术语标准化覆盖（批次 28 由独立报告页并入）。用户：「嵌套层数太多」——
           原来外面套一层「术语标准化覆盖」卡、里面再套「本期图景」卡，点开就是卡中卡。
           现在只留 StandardizationCharts 自带的那一张「本期图景」卡：少一层边框、少一行标题，
           范围口径仍由 chartRangeLabel 传进去显示在卡头。 -->
      <StandardizationCharts
        class="mb"
        :coverage="report?.coverage || []"
        :unmatched="report?.unmatched || {}"
        :loading="reportLoading"
        :error="false"
        :range-label="chartRangeLabel"
      />

      <div class="grid-2 mb">
        <PanelCard title="评分分布">
          <div
            v-if="hasScores"
            ref="distRef"
            class="chart"
            role="img"
            :aria-label="distLabel"
          />
          <EmptyState v-else :failed="failed" :loading="loading" text="暂无评分数据" @retry="loadAll" />
        </PanelCard>
        <PanelCard title="科室合格率">
          <!-- 纯 CSS 进度条列表：避免为一个小占比图再起一个 ECharts 实例 -->
          <div v-if="extra.departmentRates.length" class="rate-list">
            <div v-for="d in extra.departmentRates" :key="d.department" class="rate-item">
              <span class="rate-name" :title="d.department">{{ d.department }}</span>
              <div class="rate-track">
                <div class="rate-fill" :style="{ width: d.qualifiedRate + '%' }" />
              </div>
              <span class="rate-val">{{ d.qualifiedRate }}%</span>
              <span class="rate-sub">合格 {{ d.qualified }} / 共 {{ d.total }}</span>
            </div>
          </div>
          <EmptyState
            v-else
            :failed="failed"
            :loading="loading"
            text="暂无科室数据"
            @retry="loadAll"
          />
        </PanelCard>
      </div>
    </div>
  </div>
</template>

<script setup>

/**
 * 页面：首页看板（路由 /dashboard）
 * 区域：范围筛选条、三张指标卡（总数 / 合格率 / 无效）、待复核提醒、趋势图、
 *       科室合格率、评分分布、词典规模、标准化质量报告。
 * 接口：GET /api/stats/overview、/api/stats/extra、/api/stats/standardization-report、/api/stats/departments。
 * 流程：进页并行拉四个区块 → 改范围后重新拉取 → 图表按返回值重绘。
 * 边界：单个区块失败只在该区块降级为空态，不阻断整页；无数据显示空态而不是 0 值。
 */

// 首页看板：待办快捷条 + 指标卡 + 两张图（趋势折线、评分分布柱状）。
// 数据来自 /stats/overview（指标卡）与 /stats/extra（图表），筛选条件只影响后者。
import { reactive, ref, computed, onMounted, onBeforeUnmount, nextTick, onActivated } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import echarts from '@/utils/echarts'
import ScopeBar from '@/components/ScopeBar.vue'
import RangeFilter from '@/components/RangeFilter.vue'
import FreshnessTag from '@/components/FreshnessTag.vue'
import StatCard from '@/components/StatCard.vue'
import PanelCard from '@/components/PanelCard.vue'
import EmptyState from '@/components/EmptyState.vue'
import { CHART } from '@/utils/chartTheme'

import { getOverview, getExtraStats, getStandardizationReport } from '@/api/stats'
import StandardizationCharts from '@/components/StandardizationCharts.vue'
import { governanceStats } from '@/api/governance'
import { useUserStore } from '@/stores/user'
import { smoothHeight } from '@/utils/settle'

const router = useRouter()

/**
 * 指标下钻（对标 E3）：带上对应筛选跳到病历数据页。
 *
 * <p>筛选写进 URL 而不是页面内部状态 —— 病历数据页已接入 useUrlFilters（对标 E5），
 * 所以下钻后的视图可以刷新、可以发给同事，而不是只有当前这次点击有效。</p>
 *
 * <p>3 张卡已随上方筛选收窄，下钻必须带上同一组条件（科室 + 就诊区间），
 * 否则「卡上是这个数、点进去却是全量列表」，两边对不上。</p>
 *
 * @param {string} grade 空串=不限；否则为 '合格' / '无效'
 */
const drill = (grade) => {
  const q = {}
  if (grade) q.grade = grade
  if (filter.department) q.department = filter.department
  // 病历页的日期区间 URL 键是 dateRange（"起,止"），与 stats 接口的 start/end 不同名
  if (filter.dateRange?.length === 2) q.dateRange = `${filter.dateRange[0]},${filter.dateRange[1]}`
  router.push({ path: '/records', query: q })
}
const userStore = useUserStore()

// 待办卡片按登录返回的菜单判断可达性；无权限时置灰并说明原因
// menus 是树，必须摊平后再比标题（原写法对着一串对象比字符串，恒为 false，
// 于是「人工复核」这类明明有权限的待办也会弹「不在你的菜单里」）
const canVisit = (menuTitle) => userStore.menuTitles.has(menuTitle)
// 待办卡片跳转：先按菜单判断可达性，无权限时只提示不跳转（避免点了才被 403 弹回）
const go = (path, menuTitle) => {
  if (!canVisit(menuTitle)) {
    ElMessage.info(`「${menuTitle}」不在你的菜单里，不可访问`)
    return
  }
  router.push(path)
}

// 筛选条件：科室 + 就诊日期区间；只作用于图表接口
// P0-1：字段结构改为 RangeFilter 的统一口径（dateRange 是 [起, 止] 数组），
// 原先是 start/end 两个单日期字段（StatsFilter 的私有口径）。
const filter = reactive({ department: '', dateRange: null })
const loading = ref(false)
// 术语报告单独加载态：它是全站最重的读接口（冷算实测 ~6s），不能与指标卡/图表共用
// 主 loading —— 那会让 40ms 就返回的指标卡与两张图一直显示骨架屏，直到 6s 后才一起出现。
// 初值 true：页面挂载后由 loadAll 发起请求，首帧就应显示「加载中」而不是「无数据」。
const reportLoading = ref(true)
// P2-9 数据新鲜度：页面读取时刻（诚实、不依赖后端字段、不猜加载函数内部）
const loadedAt = ref(new Date().toLocaleString())
// 区分「加载失败」与「确实为空」
const failed = ref(false)

// 指标卡数据（无参接口，不受筛选影响）
const overview = ref({
  totalRecords: 0,
  qualifiedRate: 0,
  pendingReviewCount: 0,
  invalidCount: 0
})
// 待清洗数：仅管理员可读，非管理员恒为 0（卡片置灰）
const govern = reactive({ pendingGovern: 0 })
const extra = ref({ trend: [], departmentRates: [], scoreDistribution: [] })
// 术语标准化报告（原独立页，批次 28 并入首页）：coverage=各字段覆盖率，unmatched=未归一口径
const report = ref(null)

// ECharts 实例：惰性创建、按需重建（见 renderTrend / renderDist）
const trendRef = ref(null)
const distRef = ref(null)
let trendChart = null
let distChart = null
// 本页根节点与高度过渡的取消函数（批 3，见 onMounted）
const pageRef = ref(null)
let stopHeight = null

// 评分分布全为 0 时不画图（否则是一根空柱）
const hasScores = computed(() => (extra.value.scoreDistribution || []).some((b) => b.count > 0))

// ===== 术语标准化 KPI（批次 28 由独立报告页并入首页）=====
// 归一率 = 已归一实体数 / 抽到实体数，按字段汇总（分母是实体数，不是病历数）——
// 与上方「质控合格率」分母不同，故脚注必须点明，否则会被误读成同一个率。
const symRate = computed(() => {
  const cov = report.value?.coverage || []
  const t2 = cov.reduce((a, c) => a + (c.total || 0), 0)
  const n = cov.reduce((a, c) => a + (c.normalized || 0), 0)
  return t2 ? Math.round((n / t2) * 1000) / 10 : null
})

// 覆盖最低字段：只在实际抽到过实体的字段里找（total > 0），
// 没抽到实体的字段不参与排名 —— 它们不是「覆盖低」，是「没有数据」。
const worstField = computed(() => {
  const cov = (report.value?.coverage || []).filter((c) => (c.total || 0) > 0)
  if (!cov.length) return null
  return cov.reduce((w, c) => ((c.normalized / c.total) < (w.normalized / w.total) ? c : w))
})

// 图表区的范围口径标签：与页首筛选一致
const chartRangeLabel = computed(() => {
  const d = filter.dateRange
  if (d?.length === 2) return `${d[0]} ~ ${d[1]}`
  return filter.department || ''
})

// 图表的文本替代：给屏幕阅读器与无法看图的环境提供关键结论
const trendLabel = computed(() => {
  const t = extra.value.trend || []
  if (!t.length) return '质控趋势图，暂无数据'
  const last = t[t.length - 1]
  return `质控趋势折线图，共 ${t.length} 个月；最新 ${last.month} 合格率 ${last.qualifiedRate}%，待复核 ${last.pendingReview} 条`
})

// 评分分布图的文本替代：只列非空分档，供屏幕阅读器与无法看图的环境使用
const distLabel = computed(() => {
  const d = (extra.value.scoreDistribution || []).filter((b) => b.count > 0)
  if (!d.length) return '评分分布图，暂无数据'
  return `评分分布柱状图：${d.map((b) => `${b.bucket} 分 ${b.count} 条`).join('，')}`
})

// L1：趋势是否完全无波动 —— 合格率与待复核两条线**各自** max===min 才算「平」。
// 单条平、另一条有起伏仍是有效信息（如合格率恒 100 但待复核在变），不能一并抹掉。
const trendFlat = computed(() => {
  const t = extra.value.trend || []
  if (!t.length) return false
  const flat = (arr) => Math.max(...arr) === Math.min(...arr)
  return flat(t.map((p) => p.qualifiedRate)) && flat(t.map((p) => p.pendingReview))
})

// 渲染趋势图。容器变化时先 dispose 旧实例再重建，避免 ECharts 挂在已卸载的 DOM 上
const renderTrend = () => {
  // 1. 空态占位时容器不存在，直接返回（等有数据再画）
  if (!trendRef.value) return
  // 2. 实例复用：容器换了先销毁旧实例再重建，避免 ECharts 挂在已卸载的 DOM 上
  if (!trendChart || trendChart.getDom() !== trendRef.value) {
    if (trendChart) trendChart.dispose()
    trendChart = echarts.init(trendRef.value)
  }
  // 3. 取趋势数据（按月）
  const t = extra.value.trend
  // 4. 组装配置并渲染：双 Y 轴 —— 左轴合格率、右轴待复核条数
  trendChart.setOption({
    // I6/C3：全站浮层统一墨绿投影（--shadow-pop 同值 rgba(47,70,57,.12)）；
    // ECharts 默认是冷灰投影，落在宣纸底上发灰。formatter 把月份/指标名保持默认灰 13px，
    // 数值用 15px 墨绿加粗 —— 让「100」「0」成为 tooltip 的视觉主项。
    // 已确认 utils/echarts.js 只注册基础组件、未启用 rich/安全过滤，renderMode 默认 html，可直接返 HTML。
    tooltip: {
      trigger: 'axis',
      textStyle: { fontSize: 13 },
      extraCssText: 'box-shadow: var(--shadow-pop); border-radius: var(--radius-xs);',
      formatter: (params) => {
        const list = Array.isArray(params) ? params : [params]
        const rows = list.map((p) =>
          `${p.marker}${p.seriesName}：<b style="color:${CHART.ink};font-size:var(--fs-base)">${p.value}</b>`
        ).join('<br/>')
        return `${list[0]?.axisValue ?? ''}<br/>${rows}`
      }
    },
    // F6：图例字号 12→13，与全站字号令牌上移后的最低档对齐
    legend: { data: ['合格率', '待复核'], right: 10, top: 0, textStyle: { fontSize: 13 } },
    // L1：容器由 230px 压到 180px 后，grid 上边距同步从 34 压到 28，避免图例与绘区间留死白
    grid: { left: 44, right: 48, top: 28, bottom: 28 },
    xAxis: { type: 'category', data: t.map((p) => p.month), axisLine: { lineStyle: { color: CHART.axisLine } }, axisLabel: { fontSize: 13 } },
    yAxis: [
      // F6：两条 Y 轴补显式 axisLabel 字号 13（保持既有 color / splitLine 配置不变）
      { type: 'value', name: '合格率%', max: 100, axisLabel: { formatter: '{value}', fontSize: 13 }, splitLine: { lineStyle: { color: CHART.splitLine } } },
      { type: 'value', splitLine: { show: false }, axisLabel: { fontSize: 13 } }
    ],
    series: [
      {
        name: '合格率', type: 'line', smooth: true, yAxisIndex: 0,
        // L1：180px 高的图里折线几乎无起伏，加数据点标记让每个月的取值可指认
        showSymbol: true, symbolSize: 6,
        // ⚠️ 必须用字面色值，不能写 var(--…)：ECharts 走 canvas，zrender 解析不了 CSS 变量，
        //    之前 itemStyle.color:'var(--ink-mid)' 被判为非法色 → 折线描边失效，看着「很淡」，
        //    hover 触发重绘后直接消失；两条线的非法色还会一起回退成同一个颜色，区分度自然为零。
        data: t.map((p) => p.qualifiedRate),
        itemStyle: { color: CHART.inkMid, borderColor: CHART.surface, borderWidth: 1.5 },
        lineStyle: { color: CHART.inkMid, width: 3 },
        areaStyle: { color: 'rgba(61,90,76,0.12)' },
        // hover 只加粗、不做焦点模糊：避免非当前系列被压暗到看不见
        emphasis: { focus: 'none', lineStyle: { width: 3.5 } }
      },
      {
        name: '待复核', type: 'line', smooth: true, yAxisIndex: 1,
        showSymbol: true, symbolSize: 6,
        // 亮赭石（赭石族更亮一档）：与墨绿在色相 + 明度两个维度都拉开，
        // 比默认 --ochre 更容易和绿色线区分开
        data: t.map((p) => p.pendingReview),
        itemStyle: { color: CHART.seriesWarn, borderColor: CHART.surface, borderWidth: 1.5 },
        lineStyle: { color: CHART.seriesWarn, type: 'dashed', width: 3 },
        emphasis: { focus: 'none', lineStyle: { width: 3.5 } }
      }
    ]
  })
}

// 渲染评分分布柱状图；实例复用策略同 renderTrend
const renderDist = () => {
  // 1. 空态占位时容器不存在，直接返回
  if (!distRef.value) return
  // 2. 实例复用：容器换了先销毁旧实例再重建
  if (!distChart || distChart.getDom() !== distRef.value) {
    if (distChart) distChart.dispose()
    distChart = echarts.init(distRef.value)
  }
  // 3. 取评分分布数据（按分数档）
  const d = extra.value.scoreDistribution
  // 4. 组装配置并渲染：单轴柱状，x 为分数档、y 为条数
  distChart.setOption({
    // I6/C3：与趋势图同一套浮层口径 —— 墨绿投影 + 数值 15px 墨绿加粗。
    // 轴触发下 p.name 即分数档，数值用 <b> 突出。
    tooltip: {
      trigger: 'axis',
      textStyle: { fontSize: 13 },
      extraCssText: 'box-shadow: var(--shadow-pop); border-radius: var(--radius-xs);',
      formatter: (params) => {
        const list = Array.isArray(params) ? params : [params]
        return list.map((p) =>
          `${p.marker}${p.name}：<b style="color:${CHART.ink};font-size:var(--fs-base)">${p.value}</b>`
        ).join('<br/>')
      }
    },
    // left 40→56：全量口径下 Y 轴刻度会到「25,000」（五位 + 千分位），40px 装不下，刻度会被画布左边界裁成
    // 「5,000 / 3,000 …」这样的残字。
    grid: { left: 56, right: 16, top: 16, bottom: 28 },
    // F6：两条轴 axisLabel 补 13（原轴标签走 ECharts 默认字号，未随令牌上移）
    xAxis: { type: 'category', data: d.map((b) => b.bucket), axisLine: { lineStyle: { color: CHART.axisLine } }, axisLabel: { fontSize: 13 } },
    yAxis: { type: 'value', axisLabel: { fontSize: 13 }, splitLine: { lineStyle: { color: CHART.splitLine } } },
    series: [{
      type: 'bar', barWidth: '46%',
      // 28.21：0 值档位单独弱化，避免与「有数据」的档位在视觉上同一观感
      data: d.map((b) => b.count === 0
        ? { value: 0, itemStyle: { color: 'rgba(77,107,88,0.18)' } }
        : b.count),
      itemStyle: { color: CHART.seriesInk, borderRadius: [2, 2, 0, 0] }
    }]
  })
}

// 指标卡与图表接口的查询参数（两者都随上方筛选收窄；待复核数在卡片接口里另行保持全量）
const params = () => ({
  department: filter.department || '',
  // RangeFilter 交出的是 [起, 止] 两元素数组，stats 接口收的是两个独立参数
  start: filter.dateRange?.[0] || '',
  end: filter.dateRange?.[1] || '',
  pattern: ''
})

// 每次加载的序号：连点「查询」/重置时，旧请求晚到只丢结果，不回填、也不提前收尾
let loadSeq = 0

// 术语报告独立加载（不阻塞主内容）。
// 它是全站最重的读接口（冷算实测 ~6s），失败只让 2 张术语卡与折叠面板退化为「无数据」，
// 不影响主看板其余三块 —— 与并入首页时「报告单独失败不整页失败」的口径一致。
const loadReport = async (seq) => {
  reportLoading.value = true
  try {
    const rp = await getStandardizationReport(params())
    if (seq === loadSeq) report.value = rp?.data ?? null
  } catch {
    if (seq === loadSeq) report.value = null
  } finally {
    if (seq === loadSeq) reportLoading.value = false
  }
}

// 看板只拉主线口径：指标卡走 /stats/overview（轻量），趋势/分布走 /stats/extra
const loadAll = async () => {
  // 1. 置加载态并清掉上一次的失败标记
  const seq = ++loadSeq
  loading.value = true
  failed.value = false
  // 2. 术语报告先发起、不 await —— 主内容返回即可渲染
  //   （实测 extra 238ms 返回，但整页曾因等报告而 6.1s 才出图）
  loadReport(seq)
  try {
    // 3. 并行拉取指标卡 / 图表数据（带筛选）与清洗统计，三块互不依赖（P4.6）
    const govTask = userStore.role === '管理员'
      ? governanceStats().catch(() => ({ data: { pendingGovern: 0 } }))
      : Promise.resolve(null)
    const [ov, ex, gc] = await Promise.all([
      getOverview(params()),
      getExtraStats(params()),
      govTask
    ])
    // 4. 旧请求（用户已再次查询）晚到：丢弃，避免把上一组筛选的数字盖到新筛选上
    if (seq !== loadSeq) return
    // 5. 分别回填指标卡与图表数据；清洗统计失败/非管理员不影响其余看板
    overview.value = ov.data
    extra.value = ex.data
    if (gc) {
      govern.pendingGovern = gc.data?.pendingGovern ?? 0
    }
  } catch {
    // 拦截器已提示；标记失败态，空态区据此给出重试入口
    if (seq === loadSeq) failed.value = true
  } finally {
    // 6. 收尾：重画两张图并复位加载态
    // 等 DOM 更新（空态换成图表容器）后再初始化 ECharts，否则拿不到 ref
    if (seq !== loadSeq) return
    await nextTick()
    if (seq !== loadSeq) return
    renderTrend()
    renderDist()
    loading.value = false
  }
}

// 重置筛选条件并重新拉取
const resetFilters = () => {
  filter.department = ''
  filter.dateRange = null
  loadAll()
}

onMounted(() => {
  loadAll()
  window.addEventListener('resize', handleResize)
  // 批 3（工单 3.14 B1，按用户逐帧实测返工）：冷启动时数据落地会把页面
  // 一次性撑长（实测 164 / 445 两次硬跳）。挂在本页根节点上：挂载即钉住当前高度，
  // 数据到达后按距离 180/260/320ms 走**一次连续过渡**。
  // ⚠️ 容器里有 ECharts：钳位在 ResizeObserver 回调里同步做（本帧尚未绘制），
  //    不会出现「先画出去再拉回来」的硬跳；且不调 chart.resize()，那是图表自己的事。
  stopHeight = smoothHeight(pageRef.value)
})

// KeepAlive 复原（切走再切回）时重画两张图：图表容器被移出又插回 DOM，
// 复用同一份已加载数据重绘即可（renderTrend/renderDist 内部仅在容器变化时才 dispose 重建）。
onActivated(async () => {
  await nextTick()
  // （用户：切到别的页面再切回，图表莫名消失）：
  // KeepAlive 只是把 DOM 藏起来（display:none），期间 window resize / 布局变化仍可能
  // 触发 handleResize → ECharts 在 0×0 容器上 resize，canvas 被改成 0 宽。
  // 回来时容器已经是真实尺寸，但实例还停在 0×0 —— 视觉上就是整块空白（图也没了）。
  // 所以先按当前真实尺寸修正一次，再 setOption 重绘。
  const fixSize = (c) => {
    const dom = c && c.getDom()
    if (c && dom && dom.clientWidth > 0 && dom.clientHeight > 0) c.resize()
  }
  fixSize(trendChart)
  fixSize(distChart)
  renderTrend()
  renderDist()
})

// 窗口尺寸变化时让图表跟随容器重算（P4.7：rAF 合并，拖动不逐帧重排）
let rafId = null
const handleResize = () => {
  if (rafId) return
  rafId = requestAnimationFrame(() => {
    rafId = null
    // 只在本页可见时才 resize：页面被 KeepAlive 藏起来时容器是 0×0，
    // 这时 resize 会把 canvas 压成 0 宽，切回来就成了空白图（见 onActivated 注释）
    if (trendChart && trendRef.value && trendRef.value.clientWidth > 0) trendChart.resize()
    if (distChart && distRef.value && distRef.value.clientWidth > 0) distChart.resize()
  })
}

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize)
  if (rafId) cancelAnimationFrame(rafId)
  stopHeight?.()
  stopHeight = null
  // 卸载时销毁两个 ECharts 实例，避免残留监听与内存泄漏
  ;[trendChart, distChart].forEach((c) => c && c.dispose())
  trendChart = distChart = null
})
</script>

<style scoped>
/* 待办快捷条：两列等宽网格，放 2 张待办卡（病历总数卡已移除 —— 它没有动作语义、
   数字也与指标卡重复）。「待复核」只在这里给数字，指标卡不再重复。 */
.todo-bar {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: var(--sp-3);
  margin-bottom: 10px;
}
.todo {
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  padding: var(--sp-2) var(--sp-4);
  cursor: pointer;
  /* 微反馈只过渡阴影，不做位移 —— transform 会劫持 position:fixed 后代的包含块（红线），
     且 hover 上的 translateY 会让并排卡片整行抖一下 */
  transition: box-shadow var(--dur-fast) var(--ease-out);
  /* button 元素重置：保持原卡片观感*/
  width: 100%;
  text-align: left;
  font-family: inherit;
  font-size: inherit;
  color: inherit;
  /* V1：横向排布 —— 数字+标签靠左（竖排关系不变），箭头贴右缘收口，
     把原先右侧 ~90% 的空白变成两端锚定后的呼吸位 */
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-3);
}
.todo:hover {
  box-shadow: var(--shadow-hover);
}
/* 无权限卡片：置灰、取消悬浮反馈，并标注原因*/
.todo.readonly {
  cursor: default;
  opacity: 0.72;
}
.todo.readonly:hover {
  box-shadow: none;
}
/* 左侧信息块：数字在上、标签在下（沿用原竖排关系，只是整体挪到卡片左侧） */
.todo-main {
  display: flex;
  flex-direction: column;
  min-width: 0;
}
/* 右侧箭头：原文案里的 › 从标签中拆出右置，作为「可点击入口」的收口 */
.todo-arrow {
  font-size: var(--fs-base);
  color: var(--text-sub-strong);
  flex-shrink: 0;
}
/* 「仅管理员」小标记 */
.todo-lock {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  border: 1px solid var(--line);
  border-radius: var(--radius-xs);
  padding: 0 var(--sp-1);
  margin-left: var(--sp-1);
}
/* 待办数字：大号；有待办时（.warn）转 ochre */
.todo-num {
  font-size: var(--fs-xl);
  font-weight: bold;
  color: var(--ink);
  line-height: 1.2;
}
.todo.warn .todo-num { color: var(--ochre-text); }
.todo-lbl {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  margin-top: 2px;
}
/* 28.19-08：描述性指标统一等宽栅格。
   原先用 flex + flex:1，最后一张卡被剩余空间拉伸、与其余卡不等宽；
   改成 auto-fit 等分栅格，宽屏各占一份，窄屏自动收列。 */
/* 指标卡改成「3 + 2」两行满铺。
   auto-fit 在 1200 宽度只排 4 列，第 5 张掉到下一行左侧、右边三个空槽；
   硬写 5 列又太窄（实测每张 177px，卡内「34,182 病历总数」被截断成「病」）。
   做法：容器切 6 等分轨道，前三张各占 2 格（一行 3 张，每张 1/3），
   后两张各占 3 格（一行 2 张，每张 1/2）—— 两种宽度都够放数字与标签，且整块不留空槽。
   超宽屏（内容 >1500）恢复 5 张一行；窄屏退 2 列。 */
.stats {
  display: grid;
  grid-template-columns: repeat(6, minmax(0, 1fr));
  gap: var(--sp-3);
  margin-bottom: 10px;
}
.stats > * { grid-column: span 2; }
.stats > *:nth-child(n + 4) { grid-column: span 3; }
@media (min-width: 1521px) {
  .stats { grid-template-columns: repeat(5, minmax(0, 1fr)); }
  .stats > *,
  .stats > *:nth-child(n + 4) { grid-column: span 1; }
}
@media (max-width: 1100px) {
  .stats { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .stats > *,
  .stats > *:nth-child(n + 4) { grid-column: span 1; }
}
/* 下方两块面板并排（窄屏收单列） */
.grid-2 {
  display: grid;
  /* minmax(0,1fr)：与 Qc.vue 一致，允许列收缩不撑破网格 */
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: var(--sp-3);
}
/* 等高链（照 Qc.vue .grid-2，848-917 行范本）：
   grid 行默认 align-items:stretch 两卡等高（禁止 align-items:start 收缩矮栏）；
   面板改纵列弹性容器、正文 .panel-bd flex:1 吃满卡内剩余高度，
   矮卡不再底部空一块；内容超出时卡内 overflow:auto 滚动，等高保持。 */
.grid-2 :deep(.panel) {
  margin-bottom: 0;
  display: flex;
  flex-direction: column;
}
.grid-2 :deep(.panel-bd) {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: auto;
}
/* 空态/失败态在等高卡内填充并垂直居中（el-empty 自身是纵向 flex 居中） */
.grid-2 :deep(.el-empty) {
  flex: 1 1 auto;
  min-height: 0;
}
.mb {
  margin-bottom: 10px;
}
/* 图表容器固定高度：ECharts 需要确定的尺寸才能初始化 */
.chart {
  width: 100%;
  height: 210px;
}
.chart-tall {
  width: 100%;
  /* L1：230px 高几乎全空却独占整行；180px + 数据点标记后信息密度足够 */
  height: 180px;
}
/* 科室合格率列表：flex:1 吃满等高卡剩余高度 —— 科室数少时右卡被拉到与
   左「评分分布」图卡同高，不留底部空块；max-height 260 仍是上限，
   超出时列表内部滚动（与改造前一致）。 */
.rate-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  flex: 1 1 auto;
  min-height: 0;
  max-height: 260px;
  overflow-y: auto;
}
.rate-item {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  font-size: var(--fs-xs);
}
/* V5：科室名改 min-width + 允许收缩 —— 原固定 width:72px + flex-shrink:0 会把
   「合格 x / 共 y」挤成 3 行（sub 只有 40px 宽）；现在空间紧时科室名先收缩、
   过长省略（完整名放 title），右侧口径行保持一行 */
.rate-name {
  min-width: 72px;
  text-align: right;
  color: var(--text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
/* 进度条轨道与填充；宽度由行内 style 按百分比给出 */
.rate-track {
  flex: 1;
  height: 13px;
  background: var(--cmp-dash-tile-bg);
  border-radius: var(--radius-xs);
  overflow: hidden;
}
.rate-fill {
  height: 100%;
  background: var(--ink-mid);
}
.rate-val {
  /* V5：固定 width → min-width，右对齐保持；46px 足够放下「100%」 */
  min-width: 46px;
  text-align: right;
  color: var(--ink);
}
.rate-sub {
  /* V5：「合格 500 / 共 500」一行放下（原 40px 宽被折成 3 行、整行高 59px）；
     nowrap + min-width 保证单行，整行高回到 ~20px */
  min-width: 96px;
  white-space: nowrap;
  color: var(--text-sub-strong);
}
/* 窄屏（<1200px）：面板与待办条都收成单列 */
@media (max-width: 1200px) {
  .grid-2 {
    grid-template-columns: 1fr;
  }
  .todo-bar {
    grid-template-columns: 1fr;
  }
}
/* P5.2：趋势截断提示 */
.trend-trunc { margin: var(--sp-2) 0 0; font-size: var(--fs-xs); color: var(--text-sub-strong); }
/* L1：完全无波动时的文字结论；与 trend-trunc 同级同权重，不抢图表注意力 */
.trend-flat { margin: var(--sp-2) 0 0; font-size: var(--fs-xs); color: var(--text-sub-strong); }
/* 28.18：指标口径说明 —— 灰底浅字，与卡片区分开，不抢指标数字的注意力 */
.stats-note {
  margin: 0 0 10px;
  padding: var(--sp-2) var(--sp-3);
  background: var(--ink-light);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  font-size: var(--fs-xs);
  line-height: 1.6;
  color: var(--text-sub-strong);
}

.stats-note b { color: var(--ink); }
/* 对标 A5：指标卡下方的血缘行。刻意做得比正文轻 —— 它是下钻入口，不该和指标抢注意力 */
</style>

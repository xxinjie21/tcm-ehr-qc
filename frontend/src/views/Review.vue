<template>
  <div class="review-page flow-fill" :class="{ 'is-fill': !activeTaskId }">
    <!-- 范围查询：科室 / 就诊时间 / 导入时间，与病历数据、质控等页同一套 RangeFilter。
         默认「不限」：复核任务是跨导入日期的积压队列，预收窄会把历史积压藏起来。
         范围对统计卡与任务列表同时生效 —— 卡片是「点进去看到的队列」的入口，
         数字必须与点击后的列表一致（「指标即入口」口径）。 -->
    <ScopeBar>
      <RangeFilter v-model="urlFilters" :show-grade="false" />
      <!-- P0-1：状态与「只看超期」原在卡内 .rv-bar，与页首范围筛选分两处维护 ——
           一页两套筛选、动线割裂。现与范围同轴收进这一条：筛选只有一处，
           卡片里只留「刷新 / 提示 / 数据新鲜度」这类列表自身的动作与说明。 -->
      <div class="rv-item">
        <span class="rv-lbl">状态</span>
        <el-select v-model="status" aria-label="状态" class="rv-status" @change="loadTaskDebounced">
          <el-option label="待复核" value="待复核" />
          <el-option label="已完成" value="已完成" />
        </el-select>
      </div>      <!-- 批次9：worklist「只需我处理」—— 只看已超期且仍待复核的任务。过滤在服务端做
           （overdueOnly），不是在前端筛当前页：否则用户看到一片干净、其它页却还有超期任务，
           等于状态撒谎。上与范围同轴放在页首筛选条内。
           取消勾选 = 回到「不含超时」的默认口径（见 excludeOverdue）。 -->
      <el-checkbox v-model="overdueOnly" class="rv-check" @change="onOverdueToggle">只看超期未复核</el-checkbox>
      <el-button type="primary" circle size="default" :loading="loading || statsLoading"
        title="查 询（范围对统计卡与任务列表同时生效）" aria-label="查 询" @click="applyFilters">
        <AppIcon name="search" />
      </el-button>
      <el-button circle size="default" :disabled="loading || statsLoading"
        title="重置筛选条件" aria-label="重置筛选条件" @click="resetFilters">
        <AppIcon name="refresh" />
      </el-button>
    </ScopeBar>
    <!-- 28.18：复核页统计卡 —— 原来这一屏只有「状态下拉」，进来看不出待办总量与超期压力。
         卡片可点：点了直接切到对应筛选（沿用看板「指标即入口」的口径）。 -->
    <div class="rv-stats">
      <!-- note：口径说明，取自本页既有文案/查询语义（不编造业务数字） -->
           <!-- （用户：点「待复核任务」卡不要展示超时的）：这张卡的数改成
           pending − overdue（未到截止时间的待复核任务），点进去就是这一批；
           已超期的那部分只从「超时未复核」卡 / 勾选框进入。两张卡刚好把待复核队列分完。 -->
      <StatCard label="待复核任务" :value="reviewStats.pending - reviewStats.overdue" icon="pending" tone="ochre"
        note="未超期，由质控评分产生" clickable @click="filterBy('pending')" />
      <StatCard label="超时未复核" :value="reviewStats.overdue" icon="invalid" tone="red"
        note="待复核中已超期" clickable @click="filterBy('overdue')" />
      <StatCard label="已完成复核" :value="reviewStats.done" icon="rate" tone="green"
        note="状态「已完成」" clickable @click="filterBy('done')" />
    </div>
    <!-- ① 待复核任务列表 -->
    <!-- 原「全部病历」页签已删：复核页只留任务队列；要浏览全部病历请用「病历数据」页。
         范围查询在页首（RangeFilter），对统计卡与本列表同时生效。 -->
    <!-- 卡头并入工具行 —— 整页只有这一张列表卡，标题再占 49px 只是在吃表格高度 -->
    <PanelCard class="rv-list">
      <div class="rv-bar">
        <span class="rv-title">待复核任务列表</span>
        <FreshnessTag :time="loadedAt" reason="数据为本次页面读取时刻；解析/质控更新后请刷新" />
        <!-- P0-1：状态下拉与「只看超期」已上移到页首 ScopeBar（与范围同轴），
             卡片里只保留列表自身的动作与说明 -->
        <el-button size="small" @click="load()">刷新</el-button>
        <span class="tip">超时仅视觉提醒、不自动流转；点击「进入复核」在下方展开对照</span>
      </div>

           <!-- （用户：下面留空太多）：表格原先用 max-height: calc(100vh - 471px) 钉死，
           卡片被 flow-fill 拉到底后，卡内多出的 80 多 px 全落在分页下方，看着像「卡片没做完」。
           改成让表格吃满卡内剩余高度（.fill-table flex:1 + el-table height:100%），
           分页贴在卡底 —— 空白落进表格区，翻页条不再悬在半空。 -->
      <div class="fill-table">
      <el-table
        :data="rows"
        border
        size="small"
        :height="activeTaskId ? 'calc(100vh - 471px)' : '100%'"
        :row-class-name="rowClass"
        highlight-current-row
      >
             <!-- （用户：任务ID / 病历ID 不全显示，看看其他页面）：
             改成「病历数据」页（RecordTable.vue）同一套口径 —— 常态只给前 8 位
             （够口头报出、够在日志里对上），整串 36 位 UUID 悬停可见。
             整串要 318px（15px 字号实测），两列都要就吃掉 640px，表宽只有 1243，
             必然横向溢出；收敛到 110×2 后，腾出的 260px 全给「问题类型」。 -->
        <el-table-column label="任务ID" width="110">
          <template #default="{ row }">
            <el-tooltip :content="row.taskId || '—'" placement="top">
              <span class="id-nowrap">{{ (row.taskId || '—').slice(0, 8) }}</span>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column label="病历ID" width="110">
          <template #default="{ row }">
            <el-tooltip :content="row.recordId || '—'" placement="top">
              <span class="id-nowrap">{{ (row.recordId || '—').slice(0, 8) }}</span>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column prop="issueType" label="问题类型" min-width="150" show-overflow-tooltip />
        <el-table-column prop="score" label="当前评分" width="90" />
        <el-table-column label="创建时间" width="150">
          <template #default="{ row }">{{ fmt(row.createTime) }}</template>
        </el-table-column>
        <el-table-column label="截止时间" width="190">
          <template #default="{ row }">
            <span :class="{ overdue: row.overdue }">{{ fmt(row.deadlineTime) }}</span>
            <el-tag v-if="row.overdue" type="danger" size="small" effect="plain" class="od-tag">超时</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="status" label="状态" width="90" />
        <el-table-column label="操作" width="100" fixed="right">
          <template #default="{ row }">
            <el-button v-if="activeTaskId && activeTaskId === row.taskId" link type="warning" disabled>当前</el-button>
            <el-button v-else link type="primary" @click="openReview(row)">进入复核</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <!-- 28.13：空态补行动引导 —— 复核任务不是凭空出现的，说清它从哪来、下一步点哪 -->
          <EmptyState :loading="loading" text="暂无复核任务">
            <div class="empty-hint">
              复核任务由质控评分产生：先到「质控校验」页对范围内的病历执行重算，
              分级为「待复核」的任务会自动出现在这里。
            </div>
            <el-button size="small" type="primary" plain @click="$router.push('/qc-check')">去质控校验</el-button>
          </EmptyState>
        </template>
      </el-table>
      </div>

      <!-- P5.2：关联病历已删的任务会被跳过，条数与总数对不上时给出解释 -->
      <div v-if="skippedMissing > 0" class="skip-hint">
        另有 {{ skippedMissing }} 条任务因关联病历已删除而无法展示
      </div>

      <el-pagination
        v-model:current-page="page"
        v-model:page-size="pageSize"
        :page-sizes="PAGE_SIZES_STANDARD"
        :total="total"
        layout="total, sizes, prev, pager, next, jumper"
        :disabled="loading"
        style="margin-top: var(--sp-3); justify-content: flex-end"
        @current-change="load"
        @size-change="handleSizeChange"
      />
    </PanelCard>

    <!-- ②~⑥ 详情区：当前任务卡 / 原文对照 / 左右对比 / 提交反馈 / 底部操作，见 ReviewDetailPanel.vue -->
    <ReviewDetailPanel
      ref="detailRef"
      @opened="onDetailOpened"
      @closed="activeTaskId = null"
      @submitted="onSubmitted"
    />
  </div>
</template>

<script setup>

/**
 * 页面：人工复核（路由 /review）
 * 区域：统计卡（待复核 / 已完成 / 超期）、待复核列表、复核详情面板。
 * 接口：GET /api/review/tasks、GET /api/review/tasks/count、GET /api/records/raw/{id}、
 *       POST /api/qc/score、POST /api/records/{id}/review、POST /api/records/{id}/reject、
 *       POST /api/ai/async/review。
 * 流程：进列表 → 选一条 → 并行取原文 / 评分 / AI 建议 → 人工修正 → 通过或驳回 → 刷新列表与统计。
 * 边界：一个病历至多一条活跃任务；提交带 fingerprint 防并发覆盖；核心字段补齐才算结案。
 */

// 人工复核页：上方是待复核 / 已完成任务列表，点「进入复核」在下方展开该任务的病历原文对照、
// NLP 原始结构化数据（只读）与人工修正表单，左右并排比对。
// 关键取舍：修正提交前的「复核后预估」由服务端 /qc/score 只读接口按当前表单算，
// 前端不再自己加减扣分，保证预估分级与提交后的服务端结论同一个来源。
import { ref, reactive, onMounted } from 'vue'
import PanelCard from '@/components/PanelCard.vue'
import { listReviewTasks, getReviewStats } from '@/api/review'
import { usePagedList } from '@/composables/usePagedList'
import { useUrlFilters } from '@/composables/useUrlFilters'
import { fmtDateTime } from '@/utils/format'
import { debounce } from '@/utils/debounce'
import { PAGE_SIZES_STANDARD } from '@/utils/constants'
import EmptyState from '@/components/EmptyState.vue'
import FreshnessTag from '@/components/FreshnessTag.vue'
import ReviewDetailPanel from '@/components/ReviewDetailPanel.vue'
import RangeFilter from '@/components/RangeFilter.vue'
import ScopeBar from '@/components/ScopeBar.vue'
import StatCard from '@/components/StatCard.vue'

// 时间格式化：去掉 T、截到分钟；空值返回「—」，避免列表里出现 Invalid Date
const fmt = (t) => (t ? fmtDateTime(t,'minute') : '—')

// ===== ① 任务列表 =====
const status = ref('待复核')
// 批次9：worklist「只需我处理」—— 只看已超期且仍待复核的任务。过滤在服务端做（overdueOnly），
// 不是在前端筛当前页：否则用户看到一片干净、其它页却还有超期任务，等于状态撒谎。
const overdueOnly = ref(false)
// （用户：点「待复核任务」卡不要展示超时的）：与 overdueOnly 互为正反面的服务端过滤。
// 默认 true —— 本页是「现在还能按流程处理」的队列，超时的自成一批（红卡 / 勾选框）。
// 为什么必须在服务端：前端只筛当前页，翻页时总数与后续页仍会混进超时任务。
const excludeOverdue = ref(true)
// P5.2：因关联病历已删而跳过的任务数
const skippedMissing = ref(0)
const page = ref(1)
const pageSize = ref(20)
// ===== 筛选状态（URL 可分享）=====
// 对标 E5「可分享视图」：这一步必须放在筛选状态声明之后、onMounted 之前。
// 本页的筛选 = 两个独立 ref（status / overdueOnly）+ 范围三键（department / dateRange /
// importRange），用 reactive 包一层得到组合式期望的「状态对象」—— Vue 的 reactive 会
// 自动解包 ref 属性，写入会回到原 ref，因此这两个 ref 的既有用法一行都不用改。
// 范围三键由页首 RangeFilter 就地维护（组件 v-model 就地改本对象，与病历数据 / 质控页
// 同口径），随本对象一起入 URL：刷新 / 分享「某科室的待复核队列」，打开就是同一个视图。
const urlFilters = reactive({ status, overdueOnly, excludeOverdue, department: '', dateRange: null, importRange: null })

// 组装范围参数：dateRange / importRange 是 [起, 止] 两元素数组，缺任一端都视为未选 ——
// 与后端 filters()「两端齐全才生效」同一口径，半截区间不发出去
const rangeParams = () => {
  const d = urlFilters.dateRange
  const ir = urlFilters.importRange
  return {
    department: urlFilters.department || '',
    start: d && d.length === 2 ? d[0] : '',
    end: d && d.length === 2 ? d[1] : '',
    importStart: ir && ir.length === 2 ? ir[0] : '',
    importEnd: ir && ir.length === 2 ? ir[1] : ''
  }
}

// 默认值显式声明：本页开屏就是「待复核 + 不含超时」，这两项等于默认时不该写进链接
// （否则 /review 打开永远挂着一串 ?status=待复核&excludeOverdue=true）
useUrlFilters(urlFilters, page, pageSize, {
  defaults: { status: '待复核', overdueOnly: false, excludeOverdue: true }
})
// P2-9 data freshness: page read time (honest, no backend field, no guessing load internals)
const loadedAt = ref(new Date().toLocaleString())

// 列表骨架统一走 usePagedList：本页按原口径「失败只由拦截器提示 —— 不清空已有行、
// 也不置失败标记」，故 clearOnFailure / trackFailure 都关掉
const { list: rows, total, loading, load: loadTasks } = usePagedList({
  fetcher: (signal) => listReviewTasks({ page: page.value, pageSize: pageSize.value, status: status.value, overdueOnly: overdueOnly.value, excludeOverdue: excludeOverdue.value, ...rangeParams() }, { signal }),
  extract: (res) => ({ list: res.data?.tasks, total: res.data?.total }),
  onLoaded: (res) => { skippedMissing.value = res.data?.skippedMissing || 0 },
  clearOnFailure: false,
  trackFailure: false
})
// 查询复核任务列表：传数字即跳到该页（翻页与重试共用同一入口）
const load = async (p) => {
  if (typeof p === 'number') page.value = p
  await loadTasks()
}

// 状态/超期开关的连发防抖（性能审查 P1-5 收尾 / B5）：300ms 内连点只发最后一次查询。
// AbortController 兜底「已发出的旧请求」，这里负责「干脆别发出」；按钮语义不变。
const loadTaskDebounced = debounce(() => load(1), 300)
// 勾选「只看超期」与「排除超期」是同一枚硬币的两面：勾上 = 只要超期，取消 = 只看未超期。
// 两者同时为 true 会让服务端的 overdueOnly 分支优先，结果又变成「只有超期」，故在这里互斥。
const onOverdueToggle = () => {
  excludeOverdue.value = !overdueOnly.value
  loadTaskDebounced()
}

// 每页条数变化：回到第 1 页再查，防止页码越界后拿到空列表
const handleSizeChange = () => {
  page.value = 1
  load()
}

// 超时任务整行标红（样式见 .row-overdue），只做视觉提醒、不自动流转
const rowClass = ({ row }) => (row.overdue ? 'row-overdue' : '')

// ===== 28.18 复核概览统计 =====
// 三个数由专用 /count 端点一次返回（只 COUNT 不 SELECT）；原先三次 pageSize=1 的
// 列表查询每次都会附带一次全表排序（性能审查 P1-5）。
// 收与任务列表同一套范围参数 —— 卡片是「点进去看到的那个队列」的入口，数字与列表一致
const reviewStats = reactive({ pending: 0, done: 0, overdue: 0 })
// 统计加载态：查 询 按钮要同时等列表与计数两个请求回来，先到的那个解锁后还能再点
const statsLoading = ref(false)
const loadReviewStats = async () => {
  statsLoading.value = true
  try {
    const res = await getReviewStats(rangeParams())
    reviewStats.pending = res.data?.pending ?? 0
    reviewStats.done = res.data?.done ?? 0
    reviewStats.overdue = res.data?.overdue ?? 0
  } catch { /* 拦截器已提示；统计失败不影响任务列表本身 */ }
  finally { statsLoading.value = false }
}

// 范围查询：统计卡与任务列表一起刷新（整页口径，与质控页 applyFilters 同形状）
const applyFilters = () => {
  load(1)
  loadReviewStats()
}
// 重置范围并立即重查：本页默认口径就是「不限范围 + 待复核里不含超时的」（跨导入日期的积压队列），
// 重置 = 清空全部范围条件并回到这个默认状态
const resetFilters = () => {
  urlFilters.department = ''
  urlFilters.dateRange = null
  urlFilters.importRange = null
  status.value = '待复核'
  overdueOnly.value = false
  excludeOverdue.value = true
  applyFilters()
}

// 点统计卡 = 套用对应筛选（与下拉框同一套状态，URL 分享仍然有效）
// 「待复核任务」卡上的数是 pending − overdue，所以点进去必须是 excludeOverdue（否则数字对不上列表）；
// 「超时未复核」卡与「已完成」卡各自只需要一半条件，另一个开关显式关掉。
const filterBy = (kind) => {
  if (kind === 'done') { status.value = '已完成'; overdueOnly.value = false; excludeOverdue.value = false }
  else if (kind === 'overdue') { status.value = '待复核'; overdueOnly.value = true; excludeOverdue.value = false }
  else { status.value = '待复核'; overdueOnly.value = false; excludeOverdue.value = true }
  load(1)
}

// ===== 详情面板桥接（复核详情已抽为 ReviewDetailPanel）=====
const detailRef = ref(null)
const activeTaskId = ref(null)
const openReview = (row) => detailRef.value?.open(row)
const onDetailOpened = (row) => { activeTaskId.value = row?.taskId || null }

// 提交裁决后：任务列表与概览统计都要重取（状态可能由待复核变已完成）
const onSubmitted = () => {
  load()
  loadReviewStats()
}

onMounted(() => {
  load(1)
  loadReviewStats()
})
</script>

<style scoped>
/* P0-1：页首筛选条改用共享 ScopeBar（.scope-bar 基类在 theme.css），
   这里只补本页「状态」这项次级筛选的样式。
   标签从「压在控件上方」改成行内 ——
   与 RangeFilter 的 rf-item（本轮已改行内标签）同口径，整条高度从 86 落到 56：
   标签行 18px 去掉，条内上下内边距 16 → 12（见下方 :deep(.scope-bar)）。 */
.rv-item {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  min-width: 150px;
  max-width: 190px;
}
.rv-item .rv-lbl {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  white-space: nowrap;
}
/* 状态下拉：不写死宽度，随内容伸缩（窄屏时不挤占查询按钮） */
.rv-item .rv-status { flex: 1 1 auto; width: auto; min-width: 110px; }
/* 勾选框与 32px 控件同一个基线（标签行内后不再需要下压） */
.rv-check { margin-bottom: 0; }
/* 两列 ID 收敛成前 8 位 + 悬停全文（与 RecordTable 一致），单元格内不折行 */
.id-nowrap { display: inline-block; white-space: nowrap; }
/* 28.18：三张概览卡等宽排一行（窄屏换行） */
.rv-stats {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: var(--sp-3);
  margin-bottom: 10px;
}
@media (max-width: 900px) {
  .rv-stats { grid-template-columns: 1fr; }
}
.rv-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: var(--sp-3);
  flex-wrap: wrap;
}
.rv-bar > span:first-child {
  font-size: var(--fs-base);
  color: var(--text-sub-strong);
}
/* 列表标题：卡头去掉后并入工具行，与「刷新」同排 */
.rv-bar > .rv-title {
  font-size: var(--fs-base);
  font-weight: 600;
  color: var(--ink);
}
.overdue {
  color: var(--danger);
  font-weight: bold;
}
.od-tag {
  margin-left: 6px;
}
:deep(.row-overdue) {
  background: var(--danger-surface);
}

.review-page {
  display: flex;
  flex-direction: column;
  /* 与 theme.css 的 .page-fill/.flow-fill 同口径：页面根与 main 之间隔着 Transition 包裹的
     无类名 div（height:auto），100% 解析不到，改用视口推算。
     旧稿减 186 是过期常数，实测底部比内容区下沿少了 73px，统一改成 130
     （顶栏 52 + main 上下内边距 14/16 + 面包屑 21.44 + 间距 10 ≈ 113.44，再留 16 呼吸位）。 */
  min-height: calc(100vh - 130px);
}
/* （用户：下面留空太多）：列表卡撑到页底后，表格得跟着长——
   否则 12 行的表停在 calc(100vh−471px)，剩下的高度全堆在分页下方。
   链：.rv-list（flex 列）→ :deep(.panel-bd)（同列）→ .fill-table flex:1 → el-table height:100%。
   链上任一环高度不定，百分比就退化为 auto、表格缩回内容高，这里逐环补 min-height:0。 */
.rv-list {
  display: flex;
  flex-direction: column;
  min-height: 0;
}
/* 只有列表时把页根定成确定高度：el-table 的 height:100% 需要父级每层都是「确定高度」，
   min-height 撑出来的高度不算 —— 实测会让表格按内容长到 20 行、卡片被顶出视口 300 多 px。
   展开复核详情（activeTaskId 有值）时退回 min-height：详情区在列表下方，需要按内容往下长。 */
.review-page.is-fill {
  height: calc(100vh - 130px);
}
.rv-list :deep(.panel-bd) {
  display: flex;
  flex-direction: column;
  flex: 1 1 auto;
  min-height: 0;
}
.fill-table {
  flex: 1 1 auto;
  min-height: 0;
}
/* 用户：这条筛选必须一行。原来「重置 + 一句范围说明」被挤到第二行，
   说明文案移入「查询」按钮 title（信息不丢），日期区间与科室按本页收窄，条内禁换行 */
.review-page :deep(.scope-bar) {
  flex-wrap: nowrap;
  gap: var(--sp-2);
 /* 整条压到 56px（原 86）—— 标签行内化省 18，上下内边距 16 → 12 再省 8 */
  padding-top: var(--sp-3);
  padding-bottom: var(--sp-3);
}
/* （用户：文字被遮挡了）：科室项原先被钉成 140 宽，而内容是「科室」26 + 间距 8 +
   下拉 160 = 194 —— 少 54px，下拉在 theme.css 里是 width:160!important 压不下去，多出的
   54px 横向溢出，把后面「就诊时间」的标签盖掉一半。改成按内容定宽，别处不再给它让位。 */
.review-page :deep(.rf-item--dept) { width: auto; flex: 0 0 auto; }
/* 原先这里把日期区间按本页收窄（就诊 225 / 导入 210），
   和其余页面的 228 不是一副面孔，210 还会把日期截掉 7px。
   现在两个框都由 RangeFilter 的 --rf-range-w 统一给宽，本页不再各写一份。 */
/* P5.2：跳过已删病历的提示 */
.skip-hint { margin-top: var(--sp-2); font-size: var(--fs-xs); color: var(--text-sub-strong); }
/* 28.13：空态引导文案，居中并限制行宽 */
.empty-hint { max-width: 380px; margin: 0 auto var(--sp-2); font-size: var(--fs-xs); color: var(--text-sub-strong); line-height: 1.8; }
</style>

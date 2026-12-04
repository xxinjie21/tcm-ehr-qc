<template>
  <div class="gov-page">
    <!-- 顶部合并条（审查报告 V7）：原「清洗状态行」独占一行、右侧 60% 是空白，
         紧随其后的「当前范围」条又是整行。两块合成一条 —— 左边三个统计数字，
         右边范围选择 + 当前范围文案，右侧留白由控件吃掉，不再裸露。
         统计的加载 / 失败态（含重试按钮）原样保留，但只挂在数字组上：
         给整条加 loading 遮罩会让统计刷新期间范围筛选也点不了。 -->
    <section class="scope-bar" :title="`当前范围：${scopeText}`">
      <!-- 2026-12-03（用户：行数太多）：整条压成一整行 —— 左「全库」口径三项数字，右三个筛选控件。
           上一版是「数字 + 当前范围」一带、「筛选控件」一带，两行 99px。
           这次同时撤掉可见的「当前范围」文本：它本身就是这三个控件的取值（同一份 filters），
           条上的 title 仍给全称，不和控件抢宽度。
           数字 30px（--fs-xl）→ 22px（--fs-page）：仍是本页最大号文字，但不再把一条独占撑到 35px。 -->
      <div class="gs-group" :class="{ 'is-loading': statsLoading }">
        <!-- 2026-12-02：这三个数是全库口径，而下方筛选默认「今天导入」——
             同一屏两套范围，不标出来就会让人以为「显示 28804 就点了导出，结果导 0 条」。 -->
        <span class="gs-scope" title="下面三项是全库统计，不受右侧筛选影响；筛选只作用于清洗与导出">全库</span>
        <span class="gs" title="三张卡只统计「质控合格」的病历；清洗也默认在合格范围内进行（可在下方「分级」里改），因此「清洗总病历」不会超过合格数">
          <b>{{ stats.qualified ?? 0 }}</b> 质控合格</span>
        <span class="gs"><b>{{ stats.pendingGovern ?? 0 }}</b> 待清洗</span>
        <span class="gs"><b>{{ stats.governedCount ?? 0 }}</b> 已清洗</span>
        <!-- 加载态改行内小圈（原 v-loading 挂在这 30px 高的簇上，整块遮罩压住了数字）；
             数字同时置灰，表示「这是旧值、正在刷新」。
             出现/消失走全站共享的 panel-fade 纯淡入淡出，不在数字后面硬弹一个图标 -->
        <Transition name="panel-fade">
          <span v-if="statsLoading" class="gs-loading">
            <i class="spin-inline" aria-hidden="true"></i>统计中…
          </span>
        </Transition>
        <!-- 失败态与「确实为 0」区分开，避免用户把旧值当最新结果-->
        <span v-if="statsFailed" class="gs-fail">
          统计加载失败{{ statsLoadedAt ? `（上次成功 ${statsLoadedAt}）` : '' }}
          <el-button link type="primary" size="small" @click="loadStats">重试</el-button>
        </span>
      </div>

      <div class="scope-ctrls">
        <RangeFilter v-model="filters" :show-grade="false" />
      </div>
    </section>

    <!-- 数据清洗与术语归一（流程图）
         2026-12-02：原「总述」是一条浅底整宽说明条，独占一行。并入卡头同一行（弱化字号），
         卡头以下直接就是流程图，省一行高度 -->
    <PanelCard class="clean-card">
      <template #header>
        <span>数据清洗与术语自动归一</span>
        <span class="hd-tip">
          清洗<b>不会填充医生未书写的内容</b>，也<b>不会删除任何病历</b>；术语按最新词典统一为标准写法。
        </span>
      </template>

      <div class="flow-wrapper">
        <div v-for="(s, i) in STEPS" :key="s.title" class="flow-step">
          <!-- 28.18：步骤卡从 div 改 button —— 点开看「这步具体做什么、结果在哪看」，
               键盘可 Tab 聚焦、Enter/Space 触发（原生 button 行为） -->
          <button
            type="button"
            class="step-card"
            :class="{ active: activeStep === i }"
            :aria-expanded="activeStep === i"
            @click="activeStep = activeStep === i ? -1 : i"
          >
            <div class="step-num">{{ i + 1 }}</div>
            <div class="step-title">{{ s.title }}</div>
            <!-- 还原每步解释： 收敛过度，5 步说明全收进折叠区后
                 步骤卡只剩序号与标题，用户看不出每步到底做什么 -->
            <div class="step-desc">{{ s.desc }}</div>
          </button>
          <!-- 末步留占位箭头，保证 5 张卡片等宽。
               2026-11-17：字形「→」换成内联 SVG —— 字符箭头吃字体基线，
               在等高 flex 行里会贴在 div 顶部、不同字体下粗细与倾角还会漂；
               SVG 走 stroke 1.6 + currentColor，与站内其它图标同一套线条语言。 -->
          <div class="step-arrow" :class="{ ghost: i === STEPS.length - 1 }" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6"
                 stroke-linecap="round" stroke-linejoin="round">
              <path d="M4.5 12h13" />
              <path d="m12.8 7 5.2 5-5.2 5" />
            </svg>
          </div>
        </div>
      </div>

      <!-- 28.18：点开的步骤详述；再点同一张卡或「收起」关闭。
           2026-12-03：出现/收起不再只用 panel-fade 的纯淡入，改走 ⑤ collapse-slide ——
           高度 0fr↔1fr + 淡入，展开/收起时下面的按钮跟着走，而不是「啪」地跳上去。 -->
      <transition name="collapse-slide">
        <div v-if="activeStepInfo" class="step-detail">
          <div class="sd-inner">
            <div class="sd-hd">
              <span class="sd-num">{{ activeStep + 1 }}</span>
              <b>{{ activeStepInfo.title }}</b>
              <button type="button" class="sd-close" @click="activeStep = -1">收起</button>
            </div>
            <p class="sd-desc">{{ activeStepInfo.detail }}</p>
            <p class="sd-where">结果看这里：{{ activeStepInfo.where }}</p>
          </div>
        </div>
      </transition>

      <!-- 清洗操作区（2026-10-21 重排）：按钮与「归一开关」同属一个居中操作块，
           垂直紧凑排列。开关是次级选项，字号/颜色都弱于主按钮，不抢视觉。 -->
      <div class="clean-actions">
        <div class="ca-buttons">
          <el-button type="primary" size="large" :loading="clean.loading" @click="handleClean">
            <AppIcon v-if="!clean.loading" name="play" :size="16" />{{ clean.loading ? '清洗执行中…' : '执行数据清洗' }}
          </el-button>
          <el-button v-if="clean.loading" size="large" :loading="cancellingClean" @click="handleCancelClean">
            停止清洗
          </el-button>
        </div>
        <!-- 两个开关并成一行（2026-12-02）：原来各占一行、各自 420px 两列网格，
             整块多出 24px 高度，右侧还空着一大片 -->
        <div class="ca-opts">
          <!-- 归一开关：默认执行（保持原行为）。归一是五步里最耗时的一步，关掉可显著提速 -->
          <span class="ca-opt">
            <el-checkbox v-model="clean.doNormalize" :disabled="clean.loading" size="small">
              执行术语归一<span class="ca-opt-hint">{{ clean.doNormalize ? '将原文统一为标准词（较慢）' : '只做去重、清理、隔离（快）' }}</span>
            </el-checkbox>
          </span>
          <!-- 范围开关（2026-10-21）：清洗是数分钟级重活，通常只有新增/新解析的病历需要清洗；
               默认不勾（保持「全范围清洗」的原行为），勾上则只处理 governed=0 的病历。 -->
          <span class="ca-opt">
            <el-checkbox v-model="clean.onlyUncleaned" :disabled="clean.loading" size="small">
              仅清洗未清洗过的病历<span class="ca-opt-hint">{{ clean.onlyUncleaned ? '跳过已清洗的病历（快）' : '范围内全部重跑（慢）' }}</span>
            </el-checkbox>
          </span>
        </div>
        <!-- 执行期间说明「在做什么」；清洗已改异步，关页面不影响执行 -->
        <div v-if="clean.loading" class="ca-state">
          {{ clean.status === 'QUEUED' ? '排队中…' : '正在处理，可随时「停止清洗」；关页面不影响执行' }}
        </div>
      </div>

      <!-- 28.14：后端是同步接口、拿不到真实百分比，用不确定进度条只表达「在推进」；
           刻意不显示百分比数字，避免暗示一个并不存在的精确进度 -->
      <el-progress
        v-if="clean.loading"
        class="clean-progress"
        :percentage="clean.percent"
        :indeterminate="clean.percent === 0"
        :duration="2"
        :show-text="clean.percent > 0"
      />

      <!-- 28.14：清洗失败时给出可操作的失败报告（原因 + 发生时间 + 会不会留下半成品），
           而不是只留一个一闪而过的全局错误提示 -->
      <el-alert
        v-if="clean.error"
        class="clean-error"
        type="error"
        show-icon
        title="清洗未完成"
        @close="clean.error = null"
      >
        <div>{{ clean.error.message }}</div>
        <div class="clean-error-sub">
          发生时间：{{ clean.error.at }}。可点上方按钮重试；失败不会改动已清洗完成的数据。
        </div>
      </el-alert>

      <!-- 清洗结果统计（中部） -->
      <div v-if="clean.result" class="clean-result">
        <div class="result-hd">清洗结果</div>
        <div class="clean-stats">
          <div class="stat-item">
            <div class="num">{{ clean.result.total }}</div>
            <div class="lbl">清洗总病历</div>
          </div>
          <div class="stat-item green">
            <div class="num">{{ clean.result.deduped }}</div>
            <div class="lbl">去重</div>
          </div>
          <div class="stat-item green">
            <div class="num">{{ clean.result.repaired }}</div>
            <div class="lbl">字段清理</div>
          </div>
          <div class="stat-item ochre">
            <div class="num">{{ clean.result.cleared }}</div>
            <div class="lbl">空值规整</div>
          </div>
          <div class="stat-item red">
            <div class="num">{{ clean.result.isolated }}</div>
            <div class="lbl">隔离归档</div>
          </div>
          <div class="stat-item green">
            <div class="num">{{ clean.result.normalized }}</div>
            <div class="lbl">术语归一命中</div>
          </div>
          <!-- 人工修改过的病历被跳过归一（方案 A：人工成果优先）。单列出来，
               否则「归一命中数突然变少」看起来像清洗出错。 -->
          <el-tooltip
            v-if="clean.result.manualSkipped > 0"
            content="这些病历的结构化数据被人工修改过，按「人工成果优先」跳过了归一，避免把人工修正撤销"
            placement="top"
          >
            <div class="stat-item ochre">
              <div class="num">{{ clean.result.manualSkipped }}</div>
              <div class="lbl">含人工修改·已跳过</div>
            </div>
          </el-tooltip>
        </div>
        <div v-if="clean.result.normByLevel" class="level-dist">
          <span class="ld-lbl">三级命中分布</span>
          <span class="ld exact">{{ LEVEL_TINY[1] }} {{ clean.result.normByLevel.exact ?? 0 }}</span>
          <span class="ld contain">{{ LEVEL_TINY[2] }} {{ clean.result.normByLevel.contain ?? 0 }}</span>
          <span class="ld fuzzy">{{ LEVEL_TINY[3] }} {{ clean.result.normByLevel.fuzzy ?? 0 }}</span>
        </div>
      </div>
    </PanelCard>

    <!-- 标准数据集导出（中下部） -->
    <PanelCard title="标准数据集导出" class="export-card">
      <div class="export-row">
        <!-- 2026-12-03（用户：删除导出 json 格式的功能）：CSV / JSON 两档分段控件整组拿掉 ——
             只剩一档时不叫选择，格式恒为 CSV（脚本侧 EXPORT_FORMAT）。 -->
        <div>
          <!-- P0-1：这里原先是自己写的一套范围控件（ex-department 130px + 两个 daterange），
               绑的还是同一份 filters —— 同一功能一页两实现、两尺寸（130 vs 140/240）。
               现直接复用页首同一个 RangeFilter：同一组件、同一外形、同一份状态，
               两个入口改任意一个，另一边立刻同步。 -->
          <RangeFilter v-model="filters" :show-grade="false" />
        </div>
        <el-button @click="handlePreview" :loading="preview.loading">
          <AppIcon name="search" />{{ preview.result ? '收起预览' : '预览数据集' }}
        </el-button>
        <el-button type="primary" :loading="exporting" @click="handleExport">
          <AppIcon name="download" />导出下载
        </el-button>
      </div>
      <div class="tip" style="margin-top: var(--sp-2)">
        <!-- 2026-12-02 落盘核对后改写：原文案说「手机号、身份证号自动打码」，但导出的 23 列里
             根本没有这两类字段（records 表也不存），等于承诺了一个不存在的东西。
             实际只导「质控合格 且 已清洗」，末列是「原写法 → 标准词」的映射。 -->
        只导出「质控合格且已清洗」的病历。医生写法已统一成标准词，原写法与标准词的对照见末列。数据集不含手机号、身份证等身份字段。
      </div>

      <!-- 28.18：导出历史 —— 导出是一次性动作，之前导过什么、用的什么范围，
           页面一关就没了。这里只在本机 localStorage 记元数据 + 当时的筛选载荷
           （不存病历数据本身），方便按同一口径重导。 -->
      <div v-if="exportHistory.length" class="export-history" :class="{ 'is-open': ehOpen }">
        <!-- 2026-12-03（用户批注「默认收起」）：历史是本机留痕、不是每次导出都要看的，
             默认折叠成一行标题；标题上常驻条数，收起时也知道攒了几条。 -->
        <button type="button" class="eh-hd" :aria-expanded="ehOpen" @click="ehOpen = !ehOpen">
          <AppIcon class="eh-caret" name="chevron-right" :size="12" />
          <span>最近导出</span>
          <span class="eh-count">{{ exportHistory.length }} 条</span>
          <span class="eh-note">本机记录，最多 10 条</span>
        </button>
        <!-- 展开/收起走全站共享的 ⑤ 高度动效（theme.css：grid 0fr↔1fr），不做 v-show 硬切 -->
        <div class="collapse" :class="{ 'is-open': ehOpen }">
          <div class="eh-wrap">
            <ul class="eh-list">
              <li v-for="(h, i) in exportHistory" :key="h.at + '-' + i">
                <span class="eh-time">{{ h.at }}</span>
                <span class="eh-scope" :title="h.scope">{{ h.scope }}</span>
                <el-button link type="primary" size="small" :disabled="exporting" @click="reExport(h)">
                  重新导出
                </el-button>
              </li>
            </ul>
          </div>
        </div>
      </div>

      <!-- 2026-12-04（用户：不能收起、没有展开动效）：预览块改走全站 ⑤ collapse-slide ——
           外壳 grid 容器推 0fr↔1fr，内层裁剪；原来 v-if 直接出现，既不淡入也不推高度。 -->
      <transition name="collapse-slide">
        <div v-if="preview.result" class="preview-wrap">
          <div class="preview-box">
        <div class="preview-hd">
          <span>预览：共 {{ preview.result.total }} 条合格病历（样本前10条，点击行查看完整详情与标准化差异）</span>
          <!-- 21 列全出会横向滚很长，改为默认只显示关键列，其余按需勾选-->
          <el-popover placement="bottom-end" :width="260" trigger="click">
            <template #reference>
              <el-button size="small" plain>
                列显示（{{ visibleCols.length }}/{{ PREVIEW_COLS.length }}）
              </el-button>
            </template>
            <div class="col-picker">
              <el-checkbox-group v-model="visibleCols">
                <el-checkbox v-for="c in PREVIEW_COLS" :key="c.prop" :value="c.prop">{{ c.label }}</el-checkbox>
              </el-checkbox-group>
              <div class="col-picker-actions">
                <el-button size="small" @click="resetCols">恢复默认</el-button>
                <el-button size="small" @click="visibleCols = PREVIEW_COLS.map((c) => c.prop)">全选</el-button>
              </div>
            </div>
          </el-popover>
        </div>
        <el-table
          :data="preview.result.sample"
          border
          size="small"
          max-height="520"
          highlight-current-row
          @row-click="openDetail"
        >
          <el-table-column
            v-for="c in visibleColsList"
            :key="c.prop"
            :prop="c.prop"
            :label="c.label"
            :width="c.width"
            :min-width="c.minWidth"
            :formatter="c.formatter"
            show-overflow-tooltip
          />
          <!-- 行内「查看」入口：键盘用户也能打开详情，且给鼠标用户明确的「可点」提示-->
          <el-table-column label="操作" width="70" fixed="right">
            <template #default="{ row }">
              <el-button link type="primary" @click.stop="openDetail(row)">查看</el-button>
            </template>
          </el-table-column>
          <template #empty>
            <EmptyState text="筛选范围内没有质控合格的病历" />
          </template>
        </el-table>
          </div>
        </div>
      </transition>
    </PanelCard>

    <!-- 单条完整详情改弹窗：排版与病历数据页的「病历详情」共用同一组件 -->
    <RecordDetailDialog v-model="detailVisible" :record="detail" title="病历完整详情" />
  </div>
</template>

<script setup>
// 数据治理页：在「当前范围」内执行数据清洗与术语归一，并把质控合格病历导出为标准数据集。
// 设计取舍：清洗只做去重标记 / 字段清理 / 空值规整 / 脏数据隔离 / 术语归一，既不删除病历、
// 也不填充医生未书写的内容；导出恒只取质控合格病历，分级筛选只作用于清洗、不影响导出范围。
import { reactive, ref, computed, onMounted, onBeforeUnmount, h } from 'vue'
import { ElMessage } from 'element-plus'
import { confirmBox } from '@/utils/confirm'
import EmptyState from '@/components/EmptyState.vue'
import PanelCard from '@/components/PanelCard.vue'
import RangeFilter from '@/components/RangeFilter.vue'
import RecordDetailDialog from '@/components/RecordDetailDialog.vue'
import { submitCleanBatch, getCleanBatch, cancelCleanBatch, listCleanBatch, governanceStats } from '@/api/governance'
import { exportDataset, previewDataset } from '@/api/export'
import { countRecords } from '@/api/records'
import { saveBlob } from '@/utils/download'
import { LEVEL_TINY } from '@/utils/structured'

// 28.18：每步补 detail（点开看的详述）与 where（结果落在结果区哪一项），
// 步骤卡据此从「只能看」变成「可点开」。
const STEPS = [
  { title: '去重', desc: '重复病历只标记，不删除',
    detail: '按登记号等 21 个字段完全一致判定为重复；重复病历只打标记、不删除，后续统计仍以去重后的口径计算。',
    where: '清洗结果「去重」项' },
  { title: '字段清理', desc: '仅去除多余空格，不改动内容',
    detail: '只规整字段内多余空格与全半角差异，不填充医生未书写的内容，也不改写已有文字。',
    where: '清洗结果「字段清理」项' },
  { title: '空值规整', desc: '仅含空格的字段计一次规整',
    detail: '一个字段若只含空格、换行等空白字符，统一记为空并计数，避免「看起来有值、实际无内容」。',
    where: '清洗结果「空值规整」项' },
  { title: '脏数据隔离', desc: '无法修复的病历标记为无效',
    detail: '缺关键字段且无法修复的病历标记为无效并隔离归档，不参与合格率等统计；隔离不等于删除。',
    where: '清洗结果「隔离归档」项' },
  { title: '术语归一', desc: '将「咽喉痛」等写法统一为标准术语',
    detail: '按最新词典把主诉、诊断等术语统一为标准写法；被人工修改过的病历按「人工成果优先」跳过归一。',
    where: '清洗结果「术语归一命中」与三级命中分布' }
]

// 当前点开的步骤序号（-1 = 未展开）；一次只展开一个
const activeStep = ref(-1)
const activeStepInfo = computed(() => (activeStep.value >= 0 ? STEPS[activeStep.value] : null))

const stats = reactive({ qualified: 0, pendingGovern: 0, governedCount: 0 })
const statsLoading = ref(false)
// 写操作失败后数字会停在旧值，需显式失败态 + 上次成功时间，
// 否则用户会把这些数字当成最新结果
const statsFailed = ref(false)
const statsLoadedAt = ref('')

// 当前范围：清洗 / 导出 只作用于该范围（filters 见下方声明）
const scopeText = computed(() => {
  const parts = []
  if (filters.department) parts.push(filters.department)
  if (filters.dateRange && filters.dateRange.length === 2) parts.push(`${filters.dateRange[0]}~${filters.dateRange[1]}`)
  if (filters.importRange && filters.importRange.length === 2) parts.push(`导入 ${filters.importRange[0]}~${filters.importRange[1]}`)
  return parts.length ? parts.join(' · ') : '全部'
})

// 拉取治理统计（质控合格 / 待清洗 / 已清洗）；
// 失败时保留旧值但置失败态，状态行据此提示「数字可能不是最新」
const loadStats = async () => {
  // 1. 置加载态并清空上次失败态
  statsLoading.value = true
  statsFailed.value = false
  try {
    // 2. 拉取三项统计并覆盖本地状态
    const res = await governanceStats()
    Object.assign(stats, res.data)
    // 3. 记下本次成功时间，失败提示里可回显
    statsLoadedAt.value = new Date().toLocaleTimeString('zh-CN', { hour12: false })
  // 4. 保留旧值但置失败态，提示「数字可能不是最新」
  } catch {
    // 标记失败态，状态行据此提示「显示的可能不是最新值」
    statsFailed.value = true
  // 5. 无论成败都关掉 loading
  } finally {
    statsLoading.value = false
  }
}

// 28.14：clean.error 保存最近一次清洗失败的「原因 + 发生时间」，供失败报告展示
const clean = reactive({
  loading: false, result: null, error: null, doNormalize: true,
  taskId: null,       // 当前任务 ID（用于轮询 / 取消）
  // 默认「只清洗未清洗的」：范围一旦选大（例如忘了改导入时间、或范围条件失效），
  // 全库重跑就是 3.4 万条 × 术语归一的数分钟重活。要重跑必须用户自己显式打开开关。
  onlyUncleaned: true, // 只清洗未清洗过的（governed=0）
  percent: 0,         // 真实进度（后端 done/total）
  status: null        // QUEUED/RUNNING/COMPLETED/CANCELLED/FAILED
})
let cleanTimer = null   // 轮询定时器

// 停止轮询（任务结束或页面卸载时调用，避免定时器泄漏）
const stopCleanPoll = () => {
  if (cleanTimer) { clearInterval(cleanTimer); cleanTimer = null }
}

// 执行数据清洗：先二次确认（文案明确「只标记不删除、不补医生未写内容」），
// 再按当前 filters 提交；成功后写入分步结果与三级命中分布，并刷新顶部统计
const handleClean = async () => {
  // 1. 弹窗先行、条数后补（2026-10-20 修卡顿）：
  //    原实现先 await 预览接口拿条数、再弹窗，而那接口要数全库合格数并取样本脱敏，
  //    实测 6~7.7 秒 —— 用户点完按钮要等这么久才看到确认框。
  //    改为：用响应式 VNode 立即弹窗（先显示正在统计），预览请求并行发起，
  //    结果回来时弹窗内文字自动更新为真实条数。用户随时可确认，不必等统计。
  const affectedRef = ref(null)
  // 真正参与清洗的条数：清洗只吃 grade=合格，与范围总数不是一回事。
  // 2026-12-03 实操：范围内 2 条、确认框写 2 条，任务 total 却是 0 —— 用户以为没执行。
  const qualifiedRef = ref(null)
  // 2026-11-18 修「明明导入了却显示 0 条」：原来拿「导出预览」的条数当影响条数，
  // 而导出只统计「质控合格 且 已清洗」——刚导入、还没清洗的病历永远算 0，
  // 用户在清洗确认框里只看到 0，就以为范围内没数据。改用 /records/count 取范围总数。
  // 注意入参层级：导出接口吃 {filters:{...}}，而 /records/count 吃扁平的筛选字段，
  // 直接把整个 buildPayload() 传进去会让条件全部失效、退化成全库 3.4 万条（已踩过）。
  const scopeFilters = buildPayload().filters
  const previewDone = Promise.all([
    countRecords(scopeFilters),
    // 第二个数：同一范围内质控合格的条数（清洗的实际工作量）
    countRecords({ ...scopeFilters, grade: '合格' })
  ])
    .then(([all, qualified]) => {
      affectedRef.value = Number.isFinite(Number(all.data)) ? Number(all.data) : 0
      qualifiedRef.value = Number.isFinite(Number(qualified.data)) ? Number(qualified.data) : 0
    })
    .catch(() => {
      affectedRef.value = -1
      qualifiedRef.value = -1
    })
  // 给统计留一点时间：若很快回来就直接带上条数弹窗，避免闪一下统计中
  await Promise.race([previewDone, new Promise((r) => setTimeout(r, 300))])

  // 传「响应式组件」而不是静态 VNode：h() 在调用时就把内容定死，弹窗打开后
  // affectedRef 再变也不会重渲染。用 setup 返回渲染函数的组件，ref 变化才会自动更新。
  const MsgComp = {
    setup() {
      return () => h('div', [
        h('div', '将对「' + scopeText.value + '」范围内的 '
          + (affectedRef.value === null || affectedRef.value < 0 ? '若干' : String(affectedRef.value))
          + ' 条病历执行数据清洗：其中质控合格 '
          + (qualifiedRef.value === null || qualifiedRef.value < 0 ? '若干' : String(qualifiedRef.value))
          + ' 条参与清洗（不合格的不处理）'
          + (clean.onlyUncleaned ? '，且只处理未清洗的' : '，全部重跑') + '。'),
        h('div', { style: 'margin-top:6px;color:var(--text-sub-strong);font-size:var(--fs-xs)' },
          affectedRef.value === null
            ? '正在统计影响条数…'
            : '去重只标记、不删除，也不会填充医生未书写的内容。')
      ])
    }
  }

  // 2. 弹窗立即出现（内容为响应式节点，条数后台填充）
  if (!(await confirmBox(h(MsgComp), '数据清洗',
      { type: 'warning', confirmButtonText: '确认执行', cancelButtonText: '取消' }))) {
    return
  }
  // 3. 立即进入「执行中」视觉（2026-10-21 修）：
  //    ⚠️ 原来这里先 await previewDone 再置 loading —— 而预览接口实测要 6~7 秒，
  //    用户点完确认后这 6~7 秒按钮毫无反应，看起来像没点上。
  //    改为立即置位，预览的等待挪进提交前的并行等待（不影响提交结果）。
  clean.loading = true
  clean.error = null
  clean.percent = 0
  clean.status = 'QUEUED'
  try {
    // 若条数统计还没回来就等一下（此时按钮已显示「清洗执行中」，等待有反馈）；
    // 取不到（-1）也照常清洗，不阻断。
    try { await previewDone } catch { /* 已由 .catch 兜底 */ }
    // 4. 异步提交：立即返回任务 ID，不再等整批跑完（原来同步接口要挂 5 分钟超时）
    const res = await submitCleanBatch({
      filters: { ...filters, onlyUncleaned: clean.onlyUncleaned },
      skipNormalize: !clean.doNormalize
    })
    clean.taskId = res.data?.id || null
    clean.status = res.data?.status || 'QUEUED'
    if (!clean.taskId) throw new Error('提交后未拿到任务 ID')
    // 立刻进入「执行中」视觉，不等第一次轮询返回 —— 否则提交后这一两秒页面没反应，
    // 用户会以为没点上。percent 由轮询推进。
    clean.loading = true
    clean.percent = 0
    ElMessage.success('清洗任务已提交')
    // 5. 轮询进度（startCleanPoll 内部会先 stop 再起，避免重复）
    startCleanPoll()
  } catch (e) {
    clean.error = {
      message: e?.message || '清洗任务提交失败',
      at: new Date().toLocaleTimeString('zh-CN', { hour12: false })
    }
    clean.loading = false
  }
}

// 拉一次清洗任务状态（轮询体抽出来，供 setInterval 与「立即拉一次」共用）
const pollCleanOnce = async () => {
  if (!clean.taskId) { stopCleanPoll(); return }
    try {
      const r = await getCleanBatch(clean.taskId)
      const d = r.data || {}
      clean.status = d.status
      const total = d.total || 0
      const done = d.done || 0
      clean.percent = total > 0 ? Math.min(100, Math.round((done / total) * 100)) : 0
      if (['COMPLETED', 'CANCELLED', 'INTERRUPTED', 'FAILED'].includes(d.status)) {
        stopCleanPoll()
        clean.loading = false
        clean.percent = d.status === 'COMPLETED' ? 100 : clean.percent
        clean.result = {
          total: d.total, deduped: d.deduped, repaired: d.repaired,
          // 2026-12-04：补 cleared —— 任务表原先没这一列，导致「空值规整」一格永远空白
          cleared: d.cleared, isolated: d.isolated,
          normalized: d.normalized, manualSkipped: 0
        }
        if (d.status === 'COMPLETED') {
          ElMessage.success('清洗完成：归一命中 ' + (d.normalized || 0) + ' 处')
        } else if (d.status === 'CANCELLED') {
          ElMessage.warning('清洗已停止：已处理 ' + (d.done || 0) + ' 条，已处理的部分保留')
        } else if (d.status === 'INTERRUPTED') {
          ElMessage.error('任务被中断（服务重启），可重新提交')
        } else {
          ElMessage.error('清洗失败')
        }
        loadStats()
      }
  } catch (e) {
    // 轮询失败不立即停：可能只是瞬时抖动，下一次覆盖即可
  }
}

const startCleanPoll = () => {
  stopCleanPoll()
  // 先立即拉一次：提交后马上就有 total/percent，不用干等第一个 2s 周期
  pollCleanOnce()
  cleanTimer = setInterval(pollCleanOnce, 2000)
}

// 从任务列表恢复「运行中」的任务（2026-10-21）：
// 清洗已异步化，切换页面 / 刷新后前端丢了 taskId，用户就看不到运行情况 ——
// 明明任务在跑，界面却像什么都没发生，再点还被「已有任务在运行」挡住。
// 挂载时拉一次最近任务，若有 QUEUED/RUNNING 的就接着轮询。
const restoreRunningClean = async () => {
  try {
    const r = await listCleanBatch()
    const items = r.data || []
    const active = items.find((x) => x.status === 'QUEUED' || x.status === 'RUNNING')
    if (!active) return
    clean.taskId = active.id
    clean.status = active.status
    clean.loading = true
    clean.doNormalize = !active.skipNormalize
    // 任务列表不回传 onlyUncleaned（它是提交时的范围条件，已固化进 filtersJson），
    // 这里不还原开关值，避免给出与实际执行范围不符的暗示。
    const total = active.total || 0
    const done = active.done || 0
    clean.percent = total > 0 ? Math.min(100, Math.round((done / total) * 100)) : 0
    startCleanPoll()
  } catch (e) {
    // 拉不到就安静跳过（权限/网络），不影响页面其它功能
  }
}

// 停止清洗：只发取消信号，不自己改状态（终态由后端落）
const cancellingClean = ref(false)
const handleCancelClean = async () => {
  if (!clean.taskId || cancellingClean.value) return
  cancellingClean.value = true
  try {
    await cancelCleanBatch(clean.taskId)
    ElMessage.info('已请求停止，正在收尾…')
  } catch (e) {
    ElMessage.error(e?.message || '停止请求失败')
  } finally {
    cancellingClean.value = false
  }
}


// 清洗范围：只作用于「质控合格」病历（后端同样强制合格），故不带分级维度。
// 科室 / 就诊区间 / 导入区间 三个维度对清洗和导出都有效。
//
// 2026-12-02：默认口径由「今天导入」改成「全部」。
// 依据是库里的真实分布：records 全部来自 2026-10-14（33682 条）与 10-15（500 条），
// 之后再没有新导入 —— 默认「今天」等于默认一个空范围，页面顶部写着「11 待清洗」、
// 下面清洗/导出却一条都碰不到，看起来就像数据不是今天的。
// 现在默认与顶部统计同一口径（全部），要只看某天再自己选；
// 清洗那一侧仍默认勾着「只清洗未清洗的」，所以默认跑只处理真正待清洗的那 11 条，不是全库重跑。
const filters = reactive({ department: '', dateRange: null, importRange: null })
// 2026-12-03（用户：删除导出 json 格式的功能）：格式不再可选，恒 CSV。
// 后端接口仍接受 format 参数，这里只是不再提供第二档入口。
const EXPORT_FORMAT = 'csv'
const exporting = ref(false)
// 导出文件名去重序号：Date.now() 是毫秒级，同一毫秒内连点两次导出仍会同名
let exportSeq = 0

// 28.18：导出历史（本机 localStorage 元数据，最多 10 条）。存的是元数据 + 当时的筛选载荷，
// 不含导出内容本身；解析失败/被用户清掉都退回空列表，不阻塞导出主流程。
const EXPORT_HISTORY_KEY = 'tcm:exportHistory'
const exportHistory = ref([])
// 默认收起（用户批注）；不持久化 —— 每次进页面都从收起开始，不记「上次是展开的」
const ehOpen = ref(false)
const loadExportHistory = () => {
  try {
    const raw = JSON.parse(localStorage.getItem(EXPORT_HISTORY_KEY) || '[]')
    exportHistory.value = Array.isArray(raw) ? raw : []
  } catch { exportHistory.value = [] }
}
const pushExportHistory = (payload) => {
  exportHistory.value = [
    { at: new Date().toLocaleString(), scope: scopeText.value, payload },
    ...exportHistory.value
  ].slice(0, 10)
  try { localStorage.setItem(EXPORT_HISTORY_KEY, JSON.stringify(exportHistory.value)) }
  catch { /* 存不下（隐私模式/配额满）就只在本次会话内保留 */ }
}

// 组装预览 / 导出共用的请求体：只带后端约定的 department / dateRange / importRange
// 三个维度，刻意不含 grade —— 分级只作用于数据清洗，导出恒为质控合格病历
const buildPayload = () => ({
  format: EXPORT_FORMAT,
  filters: {
    department: filters.department || '',
    dateRange: filters.dateRange || [],
    importRange: filters.importRange || []
  }
})

/**
 * 预览表列定义。21 列全出横向滚动很长，默认只显示关键列，
 * 其余在「列显示」里按需勾选；formatter 处理接诊时间这类要截断展示的字段。
 *
 * 长文本列（≥180 的主诉 / 自诉 / 现病史 / 辨证结论 / 草药）用 min-width 而不是 width：
 * 它们的固定宽是「内容很长时的上限」，不是「必须占的位」。窄容器里先被压缩
 * （配合 show-overflow-tooltip 省略），而不是把整张表顶到溢出；宽容器里仍按原值展开。
 * 主键 / 编号这类定宽列保持 width，避免压缩后对不齐。
 */
const PREVIEW_COLS = [
  // 2026-12-04（用户：登记号字段要显示完整）：库里登记号是定长 16 位数字
  // （9384045810088744），13px 下要 178px 才装得下，原 150px 只差一两像素就被
  // show-overflow-tooltip 切成省略号。给到 200，留一点字号/字体回退的余量。
  { prop: 'registrationNo', label: '登记号', width: 200 },
  { prop: 'gender', label: '性别', width: 60 },
  { prop: 'age', label: '年龄', width: 60 },
  { prop: 'westernDiagnosis', label: '西医诊断', width: 150 },
  { prop: 'tcmDiagnosis', label: '中医诊断', width: 150 },
  { prop: 'chiefComplaint', label: '主诉', minWidth: 180 },
  { prop: 'selfReport', label: '自诉', minWidth: 180 },
  { prop: 'presentIllness', label: '现病史', minWidth: 200 },
  { prop: 'inspection', label: '望诊', width: 120 },
  { prop: 'pulse', label: '脉诊', width: 120 },
  { prop: 'tongue', label: '舌诊', width: 140 },
  { prop: 'physicalExam', label: '查体', width: 120 },
  { prop: 'pattern', label: '辨证结论', minWidth: 200 },
  { prop: 'prescription', label: '草药', minWidth: 260 },
  { prop: 'followUp', label: '随访', width: 120 },
  { prop: 'treatmentEffect', label: '治疗效果', width: 100 },
  { prop: 'department', label: '科室', width: 90 },
  { prop: 'doctorId', label: '医生工号', width: 90 },
  { prop: 'visitTime', label: '接诊时间', width: 110, formatter: (row) => (row.visitTime || '').substring(0, 10) },
  { prop: 'score', label: '评分', width: 60 },
  { prop: 'grade', label: '分级', width: 70 }
]

// 默认列收敛到 7 个核心字段（审查报告 L3）：原 10 列定宽合计 1340 + 操作列 70，
// 比 1350 的容器还宽，预览一打开就横向溢出。取「主键 / 诊断 / 来源 / 时间 / 结论」
// 这几类信息量最大的列（合计 780 + 70，留有余量）；长文本（主诉 / 现病史 / 草药…）
// 移出默认集，需要时仍在「列显示」popover 里勾选（选择器未改动）。
const DEFAULT_COLS = ['registrationNo', 'westernDiagnosis', 'tcmDiagnosis',
  'department', 'visitTime', 'score', 'grade']
const visibleCols = ref([...DEFAULT_COLS])
// 由勾选的列 prop 过滤出实际要渲染的列定义（顺序跟随 PREVIEW_COLS）；
// 用户把列全部取消时返回空数组，表格只剩固定的「操作」列，不额外兜底回默认列
const visibleColsList = computed(() => PREVIEW_COLS.filter((c) => visibleCols.value.includes(c.prop)))
// 恢复默认列：把勾选回退到 DEFAULT_COLS 的关键列组合，与「全选」共同构成列显示的快捷操作
const resetCols = () => {
  visibleCols.value = [...DEFAULT_COLS]
}

const preview = reactive({ loading: false, result: null })

// ===== 详情=====
const detail = ref(null)
const detailVisible = ref(false)

// 点详情：打开该行的病历详情弹窗
const openDetail = (row) => {
  // 1. 记下当前行作为弹窗数据
  detail.value = row
  // 2. 数据就绪后再打开弹窗
  detailVisible.value = true
}

// 预览数据集：按当前范围取质控合格病历（后端只回前 10 条样本）；
// 范围内无合格病历时 total 为 0，额外提示用户，而不是只丢一张空表出来。
// 2026-12-04（用户：预览数据集还是不能点击收起）：同一个按钮兼收起 ——
// 已有结果时点击只清空结果（走 ⑤ collapse-slide 收起），不再重复请求。
const handlePreview = async () => {
  if (preview.result) {
    preview.result = null
    return
  }
  // 1. 置加载态
  preview.loading = true
  try {
    // 2. 按当前范围取质控合格病历（后端只回前 10 条样本）
    const res = await previewDataset(buildPayload())
    // 3. 写入预览结果
    preview.result = res.data
    // 4. 范围内无合格病历要额外提示，而不是只丢一张空表
    if (!res.data.total) ElMessage.warning('筛选范围内无质控合格病历')
  // 5. 失败由响应拦截器统一提示
  } catch {
    // 拦截器已提示
  // 6. 无论成败都关掉 loading
  } finally {
    preview.loading = false
  }
}

// 导出并落盘：后端成功回文件流、失败回 JSON，故先判别 blob 类型 ——
// 是 JSON 就解析 msg 报错，否则才落盘保存，避免把一段错误 JSON 当数据集下载下来。
// 返回 true 表示确实下载成功（供历史记录与提示区分成败）。
const exportAndSave = async (payload, ext) => {
  const blob = await exportDataset(payload)
  // 失败回的是 JSON → 解析出 msg 报错，不落盘
  if (blob && blob.type && blob.type.includes('application/json')) {
    const text = await blob.text()
    let msg = '导出失败'
    try {
      msg = JSON.parse(text).msg || msg
    // 解析不出就沿用默认文案
    } catch { /* keep default */ }
    ElMessage.error(msg)
    return false
  }
  // 确认是文件流才落盘；文件名带毫秒 + 递增序号，避免同一毫秒内两次导出同名
  saveBlob(blob, `tcm_ehr_dataset_${Date.now()}_${exportSeq++}.${ext}`)
  return true
}

// 导出下载
const handleExport = async () => {
  // 1. 置导出中状态
  exporting.value = true
  try {
    // 2. 固定住本次载荷（成功后才入历史），避免后续筛选变化影响记录
    const payload = buildPayload()
    // 3. 导出成功后提示并记入历史
    if (await exportAndSave(payload, EXPORT_FORMAT)) {
      ElMessage.success('导出成功')
      pushExportHistory(payload)
    }
  // 4. 失败由响应拦截器统一提示
  } catch {
    // 拦截器已提示
  // 5. 无论成败都关掉导出中状态
  } finally {
    exporting.value = false
  }
}

// 按历史记录用同一范围重导（格式恒 CSV：老记录里的 json 也按 CSV 出）
const reExport = async (entry) => {
  exporting.value = true
  try {
    if (await exportAndSave(entry.payload, EXPORT_FORMAT)) {
      ElMessage.success('已按历史记录重新导出')
    }
  } catch {
    // 拦截器已提示
  } finally {
    exporting.value = false
  }
}

// 导出区科室选项由复用的 RangeFilter 自己加载（组件内 useDepartments 单例缓存），
// 本页不再单独拉一份 —— P0-1 把导出区的手写范围控件换成了同一个 RangeFilter。

onMounted(() => {
  loadStats()
  loadExportHistory()
  // 恢复刷新/切页前正在跑的清洗任务：清洗已异步化，前端丢了 taskId 就看不到进度，
  // 用户会以为任务没了（其实还在跑），再点还会被「已有任务在运行」挡住。
  restoreRunningClean()
})
</script>

<style scoped>
/* ===== 顶部合并条（统计数字 + 筛选控件） ===== */
.gs {
  font-size: var(--fs-base);
  color: var(--text-sub-strong);
}
/* 「全库」范围标：与后面的数字同一行、比重更轻，只负责把口径说清楚 */
.gs-scope {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  border: 1px solid var(--line);
  border-radius: 4px;
  padding: 1px 6px;
  cursor: help;
  /* 2026-12-03（用户：同一 y 轴上的组件、文字全部要对齐）：簇内是 baseline 对齐，
     12px 的小标签跟 26px 数字同基线会整体掉到线下 —— 实测中心 125.2，比右侧
     控件、筛选项标签（120.1）低 5px，像挂在行尾。这枚是围框徽标而不是文字，
     改成按簇的交叉轴居中（120.1），与整条同高。 */
  align-self: center;
}
.gs b {
  /* 2026-12-03 二次调整（用户：字调大一点）：22 → 26px，仍比原先独占一行的 30px 小，
     但要跟右侧三个控件挤在同一行，宽度只能从这里出：见下面 .rf-item--* 的收窄 */
  font-size: 26px;
  color: var(--ink);
  margin-right: 4px;
}
/* 统计失败提示：紧跟数字组尾部。原先靠 margin-left:auto 顶到独占一行的最右侧，
   合并后右侧已被范围控件占住，容器宽度由内容决定，那条 auto 外边距已无可分配空间 */
.gs-fail {
  font-size: var(--fs-xs);
  color: var(--danger);
}
/* 刷新中：数字置灰（提示是旧值）+ 尾部一个行内小圈。整簇高度只有 30px 左右，
   用不了整块 v-loading 遮罩，所以走 .spin-inline */
.gs-group.is-loading .gs b {
  opacity: 0.4;
  transition: opacity var(--dur-base) var(--ease-out);
}
.gs-loading {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}

/* 顶部范围条（2026-12-03 用户：行数太多 → 压成一整行）
   左「全库」口径三项统计，右三个筛选控件；flex-wrap 只作窄屏兜底。
   上一版是两带（统计 +「当前范围」/ 控件带），99px 两行；这次连可见的「当前范围」一起撤掉
   —— 它本来就是这三个控件的取值（同一份 filters），条上 title 仍给「当前范围：…」全称。
   数字 30px（--fs-xl）→ 22px（--fs-page）：仍是本页最大号文字，但不独自撑起一行。
   实测 1707 视口单行 49px（改前 99px）。 */
.scope-bar {
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  padding: var(--sp-2) var(--sp-4);
  margin-bottom: 20px;
  display: flex;
  flex-direction: row;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--sp-2) var(--sp-4);
}
/* 数字簇：22px 数字 + 15px 单位同一基线。行高压到 1.15 —— 继承 body 的 1.65 时，
   数字会把这一行撑高（字号不变，只是不吃多余行距） */
.gs-group {
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex: 0 0 auto;
  flex-wrap: nowrap;
  line-height: 1.15;
}
.gs-group .gs,
.gs-group .gs-scope { white-space: nowrap; }
.gs, .gs-scope { line-height: 1.15; }
/* 控件带：吃满剩余宽度（三个控件宽度固定，右端余量留在条里，不再折行）。
   左侧一条 hairline 竖线把「统计」与「筛选」分开 —— 单行时两簇只隔 14px，
   实测「28804 已清洗」和「科室」会读成一串 */
.scope-ctrls {
  display: flex;
  align-items: center;
  flex: 1 1 auto;
  min-width: 0;
  border-left: 1px solid var(--line);
  padding-left: var(--sp-3);
}
/* 一行放得下的宽度（≥1331）：三项固定宽度，合计 194 + 288 + 356 + 间距 28 = 866，
   加左侧统计簇 413（26px 数字、簇内间距 10）、条内间距 20、竖线 1 + 内边距 12 = 1312
   （1707 视口内容宽 1415，余量 ~100）。
   2026-12-03（用户：就诊时间与导入时间两个框大小要一致、刚好放得下日期、别太长）：
   两个区间编辑器统一 228（= RangeFilter 里的 --rf-range-w），项宽跟着变成
   标签 52 + 间距 8 + 228 = 288；导入时间再加「今天」按钮 → 356。
   实测 210 时两个日期格 72px、scrollWidth 77 会截掉末位；228 时 82/82 完整。 */
.scope-bar :deep(.range-filter) { flex: 1 1 auto; flex-wrap: nowrap; align-items: center; }
/* 2026-12-03（用户：优化排版，文字被遮挡了）：科室项原来被钉成 166 宽（flex 0 1 166px），
   而它的内容是「科室」26 + 间距 8 + 下拉 160 = 194 —— 少 28px，又因为下拉在 theme.css 里
   是 width:160!important 压不下去，多出来的 28 就横向溢出，压住了后面「就诊时间」的
   第一个字（实测下拉右沿 427.4、下一项左沿 415.5，重叠 12px，截图里「就」字被箭头盖掉）。
   改成按内容定宽、不参与伸缩：宽度由标签 + 160 下拉自己算，项与项再也不会互相压。 */
.scope-bar :deep(.rf-item--dept) { flex: 0 0 auto; width: auto; min-width: 0; }
.scope-bar :deep(.rf-item--date) { flex: 0 0 288px; width: 288px; min-width: 288px; }
.scope-bar :deep(.rf-item--import) { flex: 0 1 356px; width: 356px; min-width: 340px; }
.scope-bar :deep(.rf-item--date .el-date-editor),
.scope-bar :deep(.rf-import .el-date-editor) {
  flex: 0 0 var(--rf-range-w);
  width: var(--rf-range-w);
  min-width: 0;
}
/* 竖线只在真能单行时出现：单行需要条内 ≥ 413 + 20 + 1 + 12 + 838 = 1284（条宽 1312，
   视口约 1576 —— 左侧栏固定 220 + 页边距）。窄于此筛选会折到第二行，
   那时 border-left 会变成第二行行首一根孤零零的短线 */
@media (max-width: 1702px) {
  .scope-ctrls { border-left-color: transparent; padding-left: 0; }
}
/* 阶梯瘦身：不压字号，只按「先减信息、再收控件」的顺序退，每档都不折字、不横向滚动。
   ⚠️ 必须写在上面那组基础宽度规则之后 —— 同一元素、同特异度，靠源码顺序生效 */
@media (max-width: 1330px) {
  /* 2026-12-03（用户：优化排版，文字被遮挡了）：这一段整体重排。
     ① 控件带改成**独占一整行**（flex-basis 100%）：原先它是 1 1 auto，会和左侧统计挤在同一行，
        统计只剩 427 宽、控件带拿到 570 后被挤成「科室 + 就诊时间 / 导入时间」两行，
        第二行还从 677 起笔，整条像被切掉一角。
     ② 撤掉两列网格（原来是 140px + 288px 的死列宽，140 比「科室 + 下拉」内容还窄，
        下拉溢出 54px 压到右列标签上，遮挡就是这里来的）。
        改成按内容定宽的弹性换行：条够宽（实测 1278 视口内容 984）时三个控件并排一行，
        再窄就自然折行，任何宽度都不会互相压。 */
  .scope-ctrls { flex: 1 1 100%; }
  .scope-bar :deep(.range-filter) {
    display: flex;
    flex-wrap: wrap;
    gap: var(--sp-2) var(--sp-4);
    width: 100%;
  }
  .scope-bar :deep(.rf-item) { width: auto; min-width: 0; flex: none; }
  .scope-bar :deep(.rf-item--date) { width: 288px; min-width: 0; max-width: none; }
  .scope-bar :deep(.rf-item--import) { width: 356px; min-width: 340px; }
}

/* ===== 流程说明条 =====
   2026-12-02：说明已并入卡头（.hd-tip），这条浅底说明条不再渲染，样式一并撤掉 */

/* ===== 清洗流程图 ===== */
.flow-wrapper {
  display: flex;
  align-items: stretch;
  gap: 6px;
  margin-bottom: var(--sp-2);
  /* 2026-12-03：给 .step-desc 的分档查询提供容器（只查 inline-size，不改布局） */
  container-type: inline-size;
}
.flow-step {
  display: flex;
  /* 2026-10-18：align-items:center → stretch。原居中使各卡按自身内容高在行内垂直错落、说明一行/两行卡高不一；
     stretch 配合 .flow-wrapper 的 align-items:stretch，5 张卡全部拉到最高卡等高、底边对齐 */
  align-items: stretch;
  flex: 1 1 0;
  gap: 6px;
  min-width: 0;
}
.step-card {
  flex: 1;
  background: var(--paper);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  padding: var(--sp-3) var(--sp-3);
  text-align: center;
  transition: transform var(--dur-fast) var(--ease-out),
    box-shadow var(--dur-fast) var(--ease-out),
    border-color var(--dur-fast) var(--ease-out);
  /* 28.18：div → button 后的重置，保持原卡片观感 */
  cursor: pointer;
  font-family: inherit;
  color: inherit;
  width: 100%;
  /* 等高对称：.flow-wrapper/.flow-step 已 stretch 让五张卡等高；卡内（序号圆/名称/说明）
     纵列堆叠，三段的上下间距固定（序号圆 margin-bottom、说明 margin-top 各 --sp-2） */
  display: flex;
  flex-direction: column;
  align-items: center;
  /* 2026-11-17：内容整组垂直居中（原来数字圆贴顶、说明沉底，中段空一大块）。
     2026-12-03：说明不再预留固定两行，这里的中线才等于墨迹中线（见 .step-desc 注释） */
  justify-content: center;
}
.step-card:hover {
  transform: translateY(-2px);
  box-shadow: var(--shadow-pop);
}
.step-card.active {
  border-color: var(--ochre);
  box-shadow: 0 0 0 1px var(--ochre) inset;
}
/* 28.18：点开的步骤详述
   2026-12-03：外壳改成 grid 容器（grid-template-rows 由 ⑤ collapse-slide 驱动 0fr↔1fr），
   内边距挪到 .sd-inner —— 边框在外、裁剪在里，收起时高度才能收到 0 而不留 2px 边框厚的空条 */
.step-detail {
  /* 2026-11-17：补下间距。原来只写 margin-top，展开详述后「执行数据清洗」按钮直接咬在
     详述块底边上（用户截图反馈「没有上下间隔挨在一起」）。
     .panel-bd 是普通 block，与 .flow-wrapper 的 margin-bottom 会折叠，上下都落在 --sp-3。
     2026-12-03：这 10px 上下外边距交给 ⑤ 的 margin-block 一起过渡（--cs-mb 给
     .collapse-slide-enter-to / leave-from 用）—— 否则元素挂上/摘掉的那一帧，
     下面的按钮会瞬移 20px，与高度动画拼起来就是用户说的「卡顿」。 */
  --cs-mb: var(--sp-3);
  margin: var(--sp-3) 0;
  background: var(--surface);
  border: 1px solid var(--line);
  border-left: 3px solid var(--ochre);
  border-radius: var(--radius-md);
  display: grid;
  /* 2026-12-03：这里**不能**再写 grid-template-rows:
     scoped 选择器（.step-detail[data-v] 两个类）会盖过 theme.css 里
     .collapse-slide-enter-from 的 0fr（一个类），高度就只有瞬跳没有动画。
     单行单子元素时 auto 与 1fr 等高，交给 ⑤ 那套自己管。 */
}
.sd-inner {
  overflow: hidden;
  min-height: 0;
  padding: var(--sp-2) var(--sp-3);
}
/* 收起态的外边距必须让给进场类：上面 .step-detail 的 margin 是 (0,2,0)（scoped 带
   data-v），会压过 theme.css 里 .collapse-slide-enter-from 的 (0,1,0)，margins 就
   一直停在 10px —— 元素摘掉时下面按钮还会跳。这里用两个类把 0 抬回 (0,3,0)。
   实测：加了这条，展开时 margin 0→10px 与高度 2→94.9px 同步，按钮 y 单调下移。 */
.step-detail.collapse-slide-enter-from,
.step-detail.collapse-slide-leave-to { margin-block: 0; }
.sd-hd {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  font-size: var(--fs-base);
  color: var(--ink);
}
.sd-num {
  width: 20px;
  height: 20px;
  border-radius: 50%;
  background: var(--ink-mid);
  color: var(--surface);
  font-size: var(--fs-xs);
  line-height: 20px;
  text-align: center;
}
.sd-close {
  margin-left: auto;
  border: none;
  background: none;
  color: var(--text-sub-strong);
  font-size: var(--fs-xs);
  cursor: pointer;
  padding: 0;
}
.sd-close:hover { color: var(--ink); }
.sd-desc, .sd-where {
  margin: 6px 0 0;
  font-size: var(--fs-xs);
  line-height: 1.7;
  color: var(--text-sub-strong);
}
.sd-where { color: var(--ink-mid); }
/* 步骤详述的展开/收起：用全局共享的 panel-fade（纯淡入淡出，不做位移）。
   它嵌在卡片里，位移会让卡片边缘跳动；纯 opacity 也不创建包含块、不裁剪，
   是这类内嵌面板最稳的做法。此前是自写的 .step-fade（写死了时长与 ease 曲线），
   已并入 theme.css 的动效令牌与 ② 类。 */
.step-num {
  width: 30px;
  height: 30px;
  border-radius: 50%;
  background: var(--ink-mid);
  color: var(--surface);
  font-size: var(--fs-base);
  font-weight: bold;
  line-height: 30px;
  margin: 0 auto var(--sp-2);
}
.step-title {
  font-size: var(--fs-base);
  font-weight: bold;
  color: var(--ink);
}
/* 每步的一句话解释：卡内常显，不再收进折叠区 */
.step-desc {
  /* 2026-11-17：改固定上间距 + 两行最小高度。
     原来靠 margin-top:auto 沉底：五张卡虽然等高，但内容是「顶部对齐 + 说明贴底」，
     中段留白全挤在数字圆与说明之间，观感上上下都不居中。
     现在说明固定占两行高度，五张卡的内容块等高，配合 .step-card 的 justify-content:center
     把整组落在卡片中线。
     2026-12-03（用户：这里 y 轴没对齐）：宽屏下五条文案其实都只有一行，
     预留的第二行空着留在盒子底部 —— 内容块 107.6 里只有 86.8 是墨迹，
     整组被顶高 11.8px，卡片上轻下重；而卡间箭头压在卡片中线（29x.3），
     于是「箭头 vs 文字块」看着不在一条轴。改成按容器宽度分档：够宽就取消预留
     （见文末 @container），让内容块按真实高度居中 = 墨迹中心、卡片中心、箭头中心三者重合；
     窄到会折行时仍预留两行，保证五张卡的序号 / 标题 / 说明三行依旧横向对齐。 */
  margin-top: var(--sp-2);
  min-height: 0;
  font-size: var(--fs-xs);
  line-height: 1.6;
  color: var(--text-sub-strong);
}
/* 收窄到「最长的第 3 条会折行」以下就重新预留第二行：
   阈值 1360 按 5 卡 × 约 250 + 4 个 28 箭头算，约等于每卡说明可用 222px（17 字 × 13px 加余量）。
   这样两种宽度区间各自都对齐：宽档靠内容居中，窄档靠等高的两行盒子 */
@container (max-width: 1359px) {
  .step-desc { min-height: calc(1.6em * 2); }
}
/* 箭头定宽，末步用同宽占位，保证 5 张卡片等宽。
   2026-11-17：改 flex 居中 —— 此前只有 text-align:center（只管水平），
   .flow-step 是 align-items:stretch，箭头 div 被拉到与卡片等高，
   单行字符按 line-height 顶在上沿，看起来悬在卡片上方；
   现在两轴居中，箭头落在卡片的垂直中线上。 */
.step-arrow {
  width: 22px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--ochre-text);
  opacity: 0.85;
}
.step-arrow svg {
  width: 18px;
  height: 18px;
  display: block;
}
.step-arrow.ghost {
  visibility: hidden;
}

/* ===== 执行按钮区 ===== */
.clean-actions {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--sp-2);
  margin-bottom: var(--sp-3);
}

.clean-actions .ca-buttons {
  display: flex;
  align-items: center;
  gap: var(--sp-3);
}

/* 卡头里的口径说明：与标题同一行，弱化处理（原来独占一条浅底说明条） */
.hd-tip {
  font-weight: normal;
  font-size: var(--fs-xs);
  line-height: 1.6;
  color: var(--text-sub);
  min-width: 0;
}
.hd-tip b { color: var(--text-sub-strong); }

/* 归一开关行：次级视觉 —— 小字、次要色，与主按钮拉开层级，不抢注意力 */
.clean-actions .ca-opts {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: var(--sp-2) var(--sp-4);
  width: 100%;
}

.clean-actions .ca-opt {
  display: inline-flex;
  align-items: center;
  gap: var(--sp-2);
  min-height: 24px;
}

/* 说明文字放进勾选框标签里（同一行盒），与标签天然同基线 —— 之前作为兄弟节点靠
   align-items:center 对齐，13px 与 19.5px 两个行盒居中后基线差 3px，看起来就是没对齐 */
.clean-actions .ca-opt-hint {
  margin-left: var(--sp-2);
  font-size: var(--fs-xs);
  line-height: inherit;
  color: var(--text-sub);
}

/* 执行期状态文案：单独一行、居中、弱化 */
.clean-actions .ca-state {
  font-size: var(--fs-xs);
  color: var(--text-sub);
}

/* 28.14：不确定进度条与失败报告
   2026-12-04（用户：进度条不动态）：Element Plus 的 indeterminate 只把 inner 用
   keyframes 从 left:-100% 扫到 100%，宽度仍取 percentage —— percent=0 时宽度也是 0，
   扫了个空。这里给不确定态一条可见宽度（34%），扫动才看得见；
   有真实进度时不干预，宽度交回 percentage 的过渡。 */
.clean-progress {
  margin: var(--sp-3) auto 0;
  max-width: 420px;
}
.clean-progress :deep(.el-progress-bar__inner--indeterminate) {
  width: 34% !important;
}
.clean-error {
  margin-top: var(--sp-3);
}
.clean-error-sub {
  margin-top: 2px;
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}

/* ===== 清洗结果（中部） ===== */
.clean-result {
  margin-top: var(--sp-5);
  border-top: 1px dashed var(--line-soft);
  padding-top: var(--sp-4);
}
.result-hd {
  font-size: var(--fs-base);
  font-weight: bold;
  color: var(--ink);
  margin-bottom: var(--sp-3);
}
.clean-stats {
  display: grid;
  /* minmax(0,1fr) 允许列收缩，长 label（如「含人工修改·已跳过」）换行时不撑破网格；
     行内默认 align-items:stretch 把六张卡拉到同一高度 */
  grid-template-columns: repeat(6, minmax(0, 1fr));
  gap: var(--sp-3);
}
.stat-item {
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  padding: var(--sp-4) var(--sp-4);
  text-align: center;
  /* 等高对称：某张卡 label 换行变高时，其余卡被拉平，大数字+小字簇垂直居中，
     不再顶在卡头、卡底留白（不收缩矮栏） */
  display: flex;
  flex-direction: column;
  justify-content: center;
}
.stat-item .num {
  font-size: var(--fs-xl);
  font-weight: bold;
  color: var(--ink);
}
.stat-item .lbl {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  margin-top: var(--sp-1);
}
.stat-item.green .num { color: var(--ink-mid); }
.stat-item.ochre .num { color: var(--ochre-text); }
.stat-item.red .num { color: var(--danger); }

/* 三级命中分布；圆角与流程区统一为 6px*/
.level-dist {
  display: flex;
  align-items: center;
  gap: var(--sp-4);
  margin-top: var(--sp-3);
  font-size: var(--fs-base);
  color: var(--ink);
}
.level-dist .ld-lbl { color: var(--text-sub-strong); font-size: var(--fs-xs); }
.level-dist .ld { padding: var(--sp-1) var(--sp-3); border: 1px solid var(--line); border-radius: var(--radius-md); background: var(--surface); }
.level-dist .ld.exact { color: var(--ink-mid); }
.level-dist .ld.contain { color: var(--ochre-text); }
.level-dist .ld.fuzzy { color: var(--danger); }

/* ===== 导出区 ===== */
.export-row {
  display: flex;
  gap: var(--sp-3);
  /* 2026-12-03（用户：同一 y 轴上的组件、文字全部要对齐）：原先 flex-end ——
     32px 的控件贴底下沿，30px 的分段控件比它们高 2px、中心差 1px。
     改成整行按中心对齐。
     2026-12-03 二次（用户：删除导出 json 格式）：分段控件整组拿掉，
     这一行现在是「范围筛选 + 预览 + 导出下载」三件。 */
  align-items: center;
  flex-wrap: nowrap;
  padding-bottom: 2px;
}
/* 范围控件所在的那一格吃掉剩余宽度：日期框按需收缩，导出/预览按钮不再被挤到第二行 */
.export-row > div:first-child {
  flex: 1 1 auto;
  min-width: 0;
}
.export-row > .el-button {
  flex: none;
}
/* 表单字段标签（原 .field-lbl 随「导出格式」一起删除，这里只剩 label） */
label {
  display: block;
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  margin-bottom: 3px;
}
/* 28.18：导出历史列表 */
.export-history {
  margin-top: var(--sp-3);
  border-top: 1px dashed var(--line-soft);
  padding-top: var(--sp-2);
}
.eh-hd {
  /* 标题行 = 折叠开关：去掉按钮默认外观（灰底/边框/内边距），只留「三角 + 文字」 */
  appearance: none;
  -webkit-appearance: none;
  display: flex;
  align-items: center;
  gap: var(--sp-1);
  width: 100%;
  padding: 0;
  border: 0;
  background: none;
  font: inherit;
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  text-align: left;
  cursor: pointer;
}
.eh-hd:hover { color: var(--ink); }
.eh-hd:focus-visible {
  outline: 2px solid rgba(47, 70, 57, 0.45);
  outline-offset: 2px;
  border-radius: var(--radius-xs);
}
/* 收起 › ／ 展开 ⌄：三角形转 90°，只转图标不转文字 */
.eh-caret {
  transition: transform 160ms var(--ease-out);
}
.export-history.is-open .eh-caret { transform: rotate(90deg); }
/* 条数比说明重一档：收起时这行只剩它俩，靠字重区分「有几条」与「说明」 */
.eh-count { font-weight: 600; color: var(--ink-mid); }
/* 收起时标题紧贴卡底；展开才让出列表的 6px 间距 */
.export-history.is-open .eh-hd { margin-bottom: var(--sp-1); }
.eh-list {
  list-style: none;
  margin: 0;
  padding: 0;
}
.eh-list li {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  padding: 3px 0;
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.eh-time { min-width: 150px; }
.eh-scope {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.preview-box {
  margin-top: var(--sp-4);
  border-top: 1px dashed var(--line-soft);
  padding-top: var(--sp-3);
}
.preview-hd {
  font-size: var(--fs-base);
  font-weight: bold;
  color: var(--ink);
  margin-bottom: var(--sp-2);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-3);
}
/* 列显示选择器*/
.col-picker :deep(.el-checkbox-group) {
  display: flex;
  flex-direction: column;
  gap: 2px;
  max-height: 320px;
  overflow-y: auto;
}
.col-picker :deep(.el-checkbox) {
  margin-right: 0;
}
.col-picker-actions {
  margin-top: 10px;
  display: flex;
  gap: var(--sp-2);
  border-top: 1px solid var(--line);
  padding-top: var(--sp-2);
}
/* 预览行可点击下钻，给出指针提示*/
.preview-box :deep(.el-table__body tr) {
  cursor: pointer;
}

@media (max-width: 1200px) {
  /* 窄屏改 3 列网格并隐藏箭头，保证每行卡片等宽*/
  .flow-wrapper {
    display: grid;
    grid-template-columns: repeat(3, 1fr);
    gap: var(--sp-2);
  }
  .step-arrow {
    display: none;
  }
  .clean-stats { grid-template-columns: repeat(3, minmax(0, 1fr)); }
  /* 窄屏：数字簇允许折行。四种统计在 720px 下会超出条宽，右端「已清洗」被裁；
     .gs-group 原本 nowrap，父条 wrap 也救不了，这里放开即可（桌面端不受影响）。*/
  .gs-group {
    flex-wrap: wrap;
    row-gap: 2px;
  }
}

/* ===== 2026-12-04 视觉整理（ui-ux-pro-max · visual-system：数字卡 + 编号栏步骤 + 同排操作） =====
   只动观感与节奏，不动清洗/导出逻辑、按钮尺寸语义与折叠交互。 */

/* 1. 顶部四个数从「一行细字」变成 4 枚同规格 mini 卡：数字 20/600 等宽数字，
      标签 11px 字距拉开。一屏里最先被读到的是数字，先给它一个可比较的形状。 */
.gs {
  display: inline-flex;
  align-items: baseline;
  gap: 6px;
  padding: 5px 10px;
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
}
.gs b {
  font-size: 20px;
  font-weight: 600;
  letter-spacing: -.02em;
  font-variant-numeric: tabular-nums;
  line-height: 1.1;
}
.gs-scope {
  font-size: 11px;
  letter-spacing: .06em;
  color: var(--text-sub);
}
.gs-group { gap: 6px; }

/* 2. 五步：细边框圆角卡 + 等宽编号 01–05（2026-12-04 三次，用户：「不如我之前做的好看」——
      通高竖线 + 顶部刻度线把一条流程切成五片带横线的格子，比卡形更碎；回到卡形，
      内容在卡内居中，编号、标题、说明三行左边界对齐）。 */
.step-card {
  align-items: center;
  text-align: center;
  padding: 14px;
  position: relative;
  background: var(--surface);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
}
.step-card::before { content: none; }
.step-card.active { box-shadow: 0 0 0 1px var(--ochre) inset; }
.step-num {
  width: auto;
  height: auto;
  margin: 0 auto 8px;
  border-radius: 0;
  background: none;
  color: var(--text-sub);
  font-family: ui-monospace, SFMono-Regular, Consolas, monospace;
  font-size: 11px;
  font-weight: 600;
  line-height: 1;
  letter-spacing: .12em;
}
/* 1→01：两位编号占位一致，五栏的标题左边界不会随编号宽度错开 */
.step-num::before { content: "0"; }
.step-title {
  font-size: 16px;
  font-weight: 600;
  letter-spacing: -.01em;
  line-height: 1.35;
}
.step-desc {
  text-align: center;
  color: var(--text-sub-strong);
  line-height: 1.65;
}
/* 流程栏里不画箭头：栏与栏的竖线已经说明顺序（visual-system：竖线切栏比箭头稳，窄屏不错位） */
.step-arrow { display: none; }

/* 3. 清洗操作：主按钮与两个归一开关收进同一行，并做成卡底的浅底操作带
      （与导出区同一条「带状控件」语言）。原来竖排居中，按钮悬在步骤下方、与复选框错位。 */
.clean-actions {
  flex-direction: row;
  justify-content: flex-start;
  flex-wrap: wrap;
  gap: var(--sp-2) var(--sp-4);
  padding: var(--sp-3) var(--sp-3);
  background: var(--surface-sub);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-sm);
}
.clean-actions .ca-opts { width: auto; }
.clean-actions .ca-state { margin-left: auto; }

/* 4. 导出区：三件控件放进一条浅底带里，与上方「导出历史」的虚线上沿分开两层 */
.export-row {
  padding: var(--sp-2) var(--sp-3);
  background: var(--surface-sub);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-sm);
}

/* 5. 页面与「日志审计」同高（theme.css .page-fill 的 130px 推算）：min-height 一屏，
      等于所有页面的页面长度一致；内容按原样从顶部排、卡片按内容高，不拉伸、
      不居中、不留空态区、不开卡内滚动 —— 就是原版那个观感。
      2026-12-04 第五次试过「两卡 flex 撑满一屏」，卡内被拉出 211 / 285px 的缝，
      观感更差，已回滚（用户：改错了，算了不改了回滚）。 */
.gov-page {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-height: calc(100vh - 130px);
}
.gov-page > .scope-bar { margin-bottom: 0; }
.gov-page > .panel { margin-bottom: 0; }
.gov-page .flow-wrapper {
  gap: var(--sp-2);
  align-items: stretch;
}
.gov-page .flow-step { gap: 0; align-items: stretch; flex: 1 1 0; min-width: 0; }
.gov-page .step-card {
  justify-content: center;
  align-items: center;
  text-align: center;
  height: auto;
  padding: 14px;
  background: var(--surface);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
}
.gov-page .step-card::before { content: none; }
.gov-page .flow-step:first-child .step-card { border-left: 1px solid var(--line-soft); }
.gov-page .step-title { margin-top: var(--sp-2); }
.gov-page .clean-actions {
  margin-top: var(--sp-3);
  margin-bottom: 0;
}
/* 导出卡：最后一行「最近导出」收起时贴卡底（2026-12-04 用户：怎么留了一行空白）。
   卡内底部内边距从 16 收到 6，历史区的上内边距从 6 收到 4 —— 收起态不再多出一条空行；
   展开态那 0fr↔1fr 的高度仍从这条线往下长。 */
.gov-page > .panel.export-card :deep(.panel-bd) {
  padding-bottom: 4px;
}
.gov-page .export-history {
  margin-top: 6px;
  padding-top: 2px;
}
.gov-page .export-history {
  /* margin-top 交给上一条的 auto（贴卡底），这里只留虚线上方那 2px */
  padding-top: 2px;
}

/* 预览块外壳：grid 容器交给 ⑤ collapse-slide 推 0fr↔1fr，内层 .preview-box 裁剪。
   外边距落在外壳、并在起止帧清掉（与 .step-detail 同一套 --cs-mb 处理）。 */
.preview-wrap {
  --cs-mb: var(--sp-4);
  display: grid;
  margin-top: var(--sp-4);
}
.preview-wrap.collapse-slide-enter-from,
.preview-wrap.collapse-slide-leave-to { margin-top: 0; }
.preview-box { overflow: hidden; min-height: 0; }

/* 6. 动效：栏回到内容高后可以重新抬起（2px，220ms）；统计 mini 卡只换描边与底色，
      不动尺寸（尺寸一变旁边三个数字就抖）。 */
.step-card {
  transition: transform var(--t-move) var(--ease-out),
    background-color var(--t-tap) var(--ease-out),
    border-color var(--t-tap) var(--ease-out),
    box-shadow var(--t-move) var(--ease-out);
}
.step-card:hover {
  background: var(--surface-sub);
  transform: translateY(-2px);
  box-shadow: var(--shadow-pop);
}
.step-card:active { background: var(--line-soft); }

.step-card:focus-visible {
  outline: 2px solid rgba(47, 70, 57, 0.45);
  outline-offset: -2px;
}
.step-num { transition: color var(--t-tap) var(--ease-out); }
.step-card:hover .step-num { color: var(--ink-mid); }
/* 统计 mini 卡：hover 只加深描边，不改尺寸（不改尺寸就不会让旁边三个数字抖） */
.gs {
  transition: border-color var(--t-tap) var(--ease-out),
    background-color var(--t-tap) var(--ease-out);
}
.gs:hover {
  border-color: rgba(43, 61, 50, 0.34);
  background: var(--surface-sub);
}

@media (prefers-reduced-motion: reduce) {
  .step-card,
  .step-num,
  .gs { transition: none; }
  .step-card:hover,
  .step-card:active { transform: none; }
}

</style>


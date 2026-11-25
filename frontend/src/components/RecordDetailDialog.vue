<template>
  <!-- 宽度 min(1180px, 94vw) 保证窄屏不横向溢出；top 6vh 让弹窗偏上，
       避免长内容把底部页脚顶出视口 -->
  <el-dialog
    v-model="visible"
    :title="title"
    width="min(1180px, 94vw)"
    top="6vh"
    class="record-detail-dialog"
  >
    <!-- 两个页签（对标 D3）：详情是默认视图，「活动」里放这条病历的改动留痕。
         留痕放页签而不是塞进右栏：它按时间增长，混在结构化数据里会把详情挤走。 -->
    <el-tabs v-if="record" v-model="tab" class="detail-tabs">
      <el-tab-pane label="病历详情" name="detail">
        <!-- 标准化差异摘要：答辩现场一眼看清「原文用词 → 导出标准词」。
             数据与 CSV 末尾「标准化对照」列同源（structuredData 的 sourceText/content），
             只列真正发生替换的实体，未改写的不列，避免把「没变」当成果讲。 -->
        <div v-if="normDiffs.length" class="norm-diff">
          <div class="nd-hd">
            <b>标准化差异</b>
            <span>共 {{ normDiffs.length }} 处替换</span>
            <span class="nd-note">与导出 CSV「标准化对照」列同源，未改写项不列</span>
          </div>
          <div class="nd-list">
            <span v-for="(d, i) in normDiffs.slice(0, 12)" :key="i" class="nd-item">
              {{ d.section }}：<s>{{ d.from }}</s> → <b>{{ d.to }}</b>
            </span>
            <span v-if="normDiffs.length > 12" class="nd-more">等 {{ normDiffs.length }} 处</span>
          </div>
        </div>
        <div v-else-if="record && hasStructuredData" class="norm-diff nd-empty">
          <b>标准化差异</b><span>本次处理没有改写术语，原文用词已直接命中标准词。</span>
        </div>
        <div class="detail-2col">
          <div class="detail-col">
            <div class="col-hd">原始字段</div>
            <el-descriptions :column="2" border size="small">
              <el-descriptions-item v-for="f in FIELDS" :key="f.key" :label="f.label" :span="f.wide ? 2 : 1">
                {{ fieldOf(record, f.key) || '—' }}
              </el-descriptions-item>
              <el-descriptions-item label="评分">{{ record.score ?? '—' }}</el-descriptions-item>
              <el-descriptions-item label="分级">{{ record.grade || '—' }}</el-descriptions-item>
            </el-descriptions>
          </div>
          <div class="detail-col">
            <div class="col-hd">结构化数据（术语已归一，灰色小字为归一前原文）</div>
            <StructuredDataCard :data="record.structuredData" />
            <AiInterpretCard :record-id="record.id" />
          </div>
        </div>
      </el-tab-pane>
      <el-tab-pane name="activity">
        <template #label>
          <span>活动</span>
          <!-- 有留痕才显示条数：0 条时挂个"0"只会让人以为坏了 -->
          <span v-if="activityCount > 0" class="tab-count">{{ activityCount }}</span>
        </template>
        <RecordActivityTimeline :record-id="record.id" @count="activityCount = $event" />
      </el-tab-pane>
    </el-tabs>
    <template #footer>
      <el-button @click="visible = false">关闭</el-button>
    </template>
  </el-dialog>
</template>

<script setup>
// 病历详情弹窗（共用）：病历数据页与清洗页都用它，差别只在标题。
// 左栏为原始 21 字段只读，右栏为结构化数据 + AI 解读，左右同屏可比对。
import { computed, ref } from 'vue'
import StructuredDataCard from './StructuredDataCard.vue'
import AiInterpretCard from './AiInterpretCard.vue'
import RecordActivityTimeline from './RecordActivityTimeline.vue'
import { fieldOf } from '@/utils/format'
import { fieldsWithWide } from '@/utils/recordFields'
import { ENTITY_SECTIONS, entityName } from '@/utils/structured'

const props = defineProps({
  // 弹窗标题：病历数据页用「病历详情（原始字段只读）」，清洗页用「病历完整详情」
  title: { type: String, default: '病历详情（原始字段只读）' },
  // 病历行对象，需含 21 个原始字段 + structuredData + score/grade
  record: { type: Object, default: null }
})

// 显隐由父组件 v-model 控制（defineModel），本组件不持有开关状态
const visible = defineModel({ type: Boolean, default: false })

// 当前页签与活动条数（对标 D3）。条数由子组件回传，用于页签上的计数。
const tab = ref('detail')
const activityCount = ref(0)

// 左栏「原始字段」的展示清单，与 Excel 原始列一一对应（共 21 项）。
// wide = 该字段内容较长，在描述列表里占满两列（span 2）。
// 字段定义收敛到 @/utils/recordFields（P3.5）；详情弹窗的整行集合
const FIELDS = fieldsWithWide([
  'westernDiagnosis', 'tcmDiagnosis', 'chiefComplaint', 'selfReport', 'presentIllness',
  'inspection', 'tongue', 'physicalExam', 'pattern', 'prescription', 'followUp'
])

// 标准化差异摘要：从 structuredData 的 sourceText/content 直接算，零后端改动。
// 与 StructuredDataCard.vue:65 的展示判据、CSV「标准化对照」列同源；只列真正改写项。
const structured = computed(() => {
  const d = props.record?.structuredData
  if (!d) return null
  if (typeof d === 'object') return d
  try { return JSON.parse(d) } catch { return null }
})
const hasStructuredData = computed(() => !!structured.value)
const normDiffs = computed(() => {
  const out = []
  for (const sec of ENTITY_SECTIONS) {
    for (const it of structured.value?.[sec.key] || []) {
      if (!it || typeof it !== 'object') continue
      const from = String(it.sourceText || '').trim()
      const to = String(entityName(sec, it) || '').trim()
      if (from && to && from !== to) out.push({ section: sec.label, from, to })
    }
  }
  return out
})

// 取字段值：visitTime 后端下发的是 ISO 串（含 T），这里换成「日期 时间」可读形式；</script>

<style scoped>
/* 左右两栏：左＝原始 21 字段只读，右＝结构化数据 + AI 解读，同屏可比对；
   改为弹窗后不再占用页面纵向空间。
   内容超长时只让两栏内部滚动：页脚「关闭」始终留在视口内，
   不会出现「要看关闭按钮还得先滚到最底」 */
/* 页签容器：不加内边距，让两栏自己贴住内容区，避免多出一层"看不见的框" */
.detail-tabs :deep(.el-tabs__header) {
  margin-bottom: var(--sp-3);
}
/* 标准化差异摘要：答辩现场的一眼抓手，放在两栏之上。
   用浅底+细框与下方两栏区分，但不抢主内容；长清单不撑高弹窗，最多展示 12 条。 */
.norm-diff {
  padding: var(--sp-2) var(--sp-3);
  margin-bottom: var(--sp-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--el-color-primary-light-9);
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.nd-hd {
  display: flex;
  align-items: baseline;
  gap: var(--sp-2);
  flex-wrap: wrap;
  margin-bottom: var(--sp-1);
}
.nd-hd b {
  font-size: var(--fs-sm);
  color: var(--ink);
}
.nd-note {
  margin-left: auto;
  color: var(--text-muted);
}
.nd-list {
  display: flex;
  flex-wrap: wrap;
  gap: var(--sp-1) var(--sp-3);
}
.nd-item s {
  color: var(--text-muted);
}
.nd-item b {
  color: var(--el-color-primary);
}
.nd-more {
  color: var(--text-muted);
}
.norm-diff.nd-empty {
  display: flex;
  gap: var(--sp-2);
  align-items: baseline;
}
.norm-diff.nd-empty b {
  font-size: var(--fs-sm);
  color: var(--ink);
}
/* 页签上的条数：小圆点样式，只为提示"有留痕"，不抢标签本身的注意力 */
.tab-count {
  display: inline-block;
  margin-left: 4px;
  padding: 0 var(--sp-2);
  border-radius: var(--radius-md);
  font-size: var(--fs-xs);
  background: var(--line-soft);
  color: var(--text-sub-strong);
}
.detail-2col {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: var(--sp-4);
  /* 用户要求「固定一栏 + 滑动条」：两栏等高锚定、不再整体滚动，
     内容多时各自内部滚动（左原始字段固定、右结构化+AI 内容多走内滚） */
  max-height: calc(86vh - 190px);
  overflow: auto;
}
/* min-width:0 让 grid 子项可收缩：grid 子项默认 min-width:auto，
   长文本（如现病史）会撑破两栏宽度 */
.detail-col {
  min-width: 0;
  overflow: auto;
}
/* 左栏（原始 21 字段只读表）：flex 列容器，让 el-descriptions 吃满栏高。
   矮栏时留白落在表格下方（顶对齐，与右栏内容同一行起读）；
   右栏是 StructuredDataCard + AiInterpretCard 内容驱动卡堆，保持自然高度、不拉散成 space-between。 */
.detail-col:first-child {
  display: flex;
  flex-direction: column;
}
.detail-col:first-child :deep(.el-descriptions) {
  flex: 1 1 auto;
  min-height: 0;
}

/* 用户要求：左「原始字段」一栏撑满弹窗高度（调大长度），表格铺满 */
.detail-col:first-child :deep(.el-descriptions__body),
.detail-col:first-child :deep(.el-descriptions__table) {
  height: 100%;
}
/* 栏标题：小字次级色，只作分区提示 */
.col-hd {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  margin-bottom: var(--sp-2);
}
/* 窄屏（<900px）两栏塌成单列，避免每栏过窄导致长文本逐字换行 */
@media (max-width: 900px) {
  .detail-2col {
    grid-template-columns: 1fr;
  }
}
</style>

<template>
  <!-- 宽度 min(1180px, 94vw) 保证窄屏不横向溢出。
       2026-12-02（用户：弹窗位置有点偏下）：top 原来 6vh（997 高屏 ≈ 60px），加上正文
       86vh-190 的定高，整窗 965 高、下沿 1025 越过视口 28px，看着整块往下坠。
       改成贴顶 24px + 整窗高度不超过视口，差额由正文内滚承担（见样式段）。 -->
  <el-dialog
    v-model="visible"
    :title="title"
    width="min(1180px, 94vw)"
    top="24px"
    class="record-detail-dialog"
    :before-close="handleBeforeClose"
    @open="playFlyIn"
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
            <div class="col-hd">
              <span>原始字段</span>
              <el-button v-if="!editing" link type="primary" size="small" @click="startEdit">修改原文</el-button>
            </div>
            <!-- 编辑态：21 个原始字段全量可改。保存后结构化数据/质控结果不自动重算，
                 所以按钮旁明确写出「需要重新解析」—— 别让人以为改完原文分就跟着变了 -->
            <el-form v-if="editing" :model="draft" label-width="72px" size="small" class="orig-form">
              <el-form-item v-for="f in ALL_FIELDS" :key="f.key" :label="f.label">
                <el-select
                  v-if="f.key === 'gender'"
                  v-model="draft.gender"
                  clearable
                  placeholder="请选择"
                  style="width: 100%"
                >
                  <el-option label="男" value="男" />
                  <el-option label="女" value="女" />
                  <el-option label="未知的性别" value="未知的性别" />
                </el-select>
                <el-date-picker
                  v-else-if="f.key === 'visitTime'"
                  v-model="draft.visitTime"
                  type="datetime"
                  value-format="YYYY-MM-DDTHH:mm:ss"
                  placeholder="接诊时间"
                  style="width: 100%"
                />
                <el-input
                  v-else
                  v-model="draft[f.key]"
                  :type="f.multi ? 'textarea' : 'text'"
                  :rows="f.multi ? 2 : undefined"
                  :maxlength="f.max"
                  clearable
                />
              </el-form-item>
              <div class="orig-tip">保存只改原文：结构化数据与质控结论不会自动重算，需重新解析后再质控。</div>
              <div class="orig-actions">
                <!-- 成功后原地变对勾（停 900ms）再变回文字：宽度锁住，按钮不跟着跳 -->
                <el-button
                  type="primary"
                  size="small"
                  :loading="saving"
                  class="save-orig"
                  @click="saveOriginal"
                >
                  <span v-if="justSaved" class="mo-check" aria-label="已保存">
                    <svg viewBox="0 0 16 16" width="14" height="14" aria-hidden="true">
                      <path d="M2.6 8.4l3.2 3.2L13.4 4.4" fill="none" stroke="currentColor"
                        stroke-width="2" stroke-linecap="round" stroke-linejoin="round" />
                    </svg>
                  </span>
                  <template v-else>保存修改</template>
                </el-button>
                <el-button size="small" :disabled="saving" @click="editing = false">取消</el-button>
              </div>
            </el-form>
            <template v-else>
              <el-descriptions :column="2" border size="small">
                <el-descriptions-item v-for="f in FIELDS" :key="f.key" :label="f.label" :span="f.wide ? 2 : 1">
                  {{ fieldOf(record, f.key) || '—' }}
                </el-descriptions-item>
                <el-descriptions-item label="评分">{{ record.score ?? '—' }}</el-descriptions-item>
                <el-descriptions-item label="分级">{{ record.grade || '—' }}</el-descriptions-item>
              </el-descriptions>
            </template>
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
// 左栏原始 21 字段默认只读，可切到编辑态改原文（改动留痕）；右栏为结构化数据 + AI 解读。
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import StructuredDataCard from './StructuredDataCard.vue'
import AiInterpretCard from './AiInterpretCard.vue'
import RecordActivityTimeline from './RecordActivityTimeline.vue'
import { fieldOf } from '@/utils/format'
import { fieldsWithWide } from '@/utils/recordFields'
import { ENTITY_SECTIONS, entityName } from '@/utils/structured'
import { updateRecord } from '@/api/records'
import { isMotionReduced } from '@/utils/motion-pref'

const props = defineProps({
  // 弹窗标题：病历数据页用「病历详情」，清洗页用「病历完整详情」
  title: { type: String, default: '病历详情' },
  // 病历行对象，需含 21 个原始字段 + structuredData + score/grade
  record: { type: Object, default: null },
  // 共享元素转场起点：点击的那一行的屏幕矩形（left/top/width/height）。
  // 传了就「从行里飞出来」，关掉时按同一条路径飞回去；不传就是普通弹窗。
  origin: { type: Object, default: null }
})

// 显隐由父组件 v-model 控制（defineModel），本组件不持有开关状态
const visible = defineModel({ type: Boolean, default: false })
// 编辑态：父组件可用 v-model:editing 直接以「编辑」打开（列表行的「编辑」入口）
const editing = defineModel('editing', { type: Boolean, default: false })

// 保存成功：父组件据此重查这条病历并刷新列表（登记号/科室等摘要列可能变了）
const emit = defineEmits(['updated'])

/* ---------- 共享元素转场（2026-12-02）----------
   用户：点卡片，卡片里的图和名字一路飞到详情页再放大；关掉时原路飞回。
   本系统的「卡片」是表格行，所以起点取点击行的外框，终点是弹窗本体：
   打开时从行的位置放大展开，关闭时按同一条路径缩回那一行。
   用 WAAPI 而不是 CSS —— 起止位置每次都不同，只能运行时算。
   只动 transform / opacity，弹窗的挂载点、宽高、内部滚动都不参与。 */
const flyOrigin = ref(null)
// 保存成功后的对勾态（按钮原地变勾 + 停一下再变回文字）
const justSaved = ref(false)
const reducedMotion = () => isMotionReduced()
const dialogEl = () => document.querySelector('.record-detail-dialog')
// 由「行」到「窗」的位移与缩放：以两者中心对齐，缩放取宽度比（大屏最多放大到 1）
const flyGeom = (from, to) => ({
  dx: from.left + from.width / 2 - (to.left + to.width / 2),
  dy: from.top + from.height / 2 - (to.top + to.height / 2),
  s: Math.min(1, Math.max(0.18, from.width / to.width))
})

const playFlyIn = () => {
  flyOrigin.value = props.origin ? { ...props.origin } : null
  if (!flyOrigin.value || reducedMotion()) return
  // 等一帧：@open 时弹窗刚挂上，宽度还没落定
  requestAnimationFrame(() => {
    const el = dialogEl()
    if (!el || !flyOrigin.value) return
    // 压掉 CSS 里的 mo-dialog，否则两套 transform 会抢同一个属性
    el.classList.add('is-fly')
    const to = el.getBoundingClientRect()
    if (!to.width) return
    const { dx, dy, s } = flyGeom(flyOrigin.value, to)
    el.animate(
      [
        { transform: `translate(${dx}px, ${dy}px) scale(${s})`, opacity: 0.3 },
        { transform: 'none', opacity: 1 }
      ],
      { duration: 340, easing: 'cubic-bezier(.22,.85,.3,1)' }
    )
  })
}

// 关闭（点 X / Esc / 点遮罩）先飞回去，动画结束再真正关；
// 底部按钮直接改 v-model 的路径不走这里，退化成普通淡出，不影响功能。
const handleBeforeClose = (done) => {
  const el = dialogEl()
  const from = flyOrigin.value
  if (!el || !from || reducedMotion()) return done()
  const to = el.getBoundingClientRect()
  const { dx, dy, s } = flyGeom(from, to)
  let settled = false
  const finish = () => {
    if (settled) return
    settled = true
    done()
  }
  const an = el.animate(
    [
      { transform: 'none', opacity: 1 },
      { transform: `translate(${dx}px, ${dy}px) scale(${s})`, opacity: 0.25 }
    ],
    { duration: 240, easing: 'cubic-bezier(.4,0,.6,1)' }
  )
  an.onfinish = finish
  setTimeout(finish, 320)
}

watch(visible, (v) => {
  if (v) return
  dialogEl()?.classList.remove('is-fly')
  flyOrigin.value = null
})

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

// 编辑态用全量 21 项：展示态只挑 11 项长文本，编辑时不能只让人改一半
const ALL_FIELDS = fieldsWithWide([])
const draft = ref({})
const saving = ref(false)

// 进入编辑：把当前记录拷进草稿。visitTime 取原始 ISO 串 ——
// 展示用的 fieldOf 会格式化成「日期 时间」，日期控件按 value-format 解析不了
const startEdit = () => {
  draft.value = ALL_FIELDS.reduce((o, f) => {
    o[f.key] = f.key === 'visitTime'
      ? (props.record?.visitTime || '')
      : (fieldOf(props.record, f.key) || '')
    return o
  }, {})
  editing.value = true
}

// 保存：整表提交，后端只写真正变化的列（没变的列既不写库也不刷统计）
const saveOriginal = async () => {
  if (!String(draft.value.registrationNo || '').trim()) return ElMessage.warning('登记号不能为空')
  if (!String(draft.value.outpatientNo || '').trim()) return ElMessage.warning('门诊号不能为空')
  saving.value = true
  try {
    await updateRecord(props.record.id, { ...draft.value })
    editing.value = false
    // 成功对勾：按钮原地变勾停 900ms 再变回文字（2026-12-02 用户点名要的那一下）
    justSaved.value = true
    setTimeout(() => { justSaved.value = false }, 900)
    ElMessage.success('原文已保存；结构化数据与质控结论未更新，需重新解析后再质控')
    emit('updated')
  } catch {
    // 拦截器已提示
  } finally {
    saving.value = false
  }
}

// 关闭即退出编辑态，下次打开回到只读，避免半填状态被误保存
watch(visible, (v) => {
  if (!v) editing.value = false
})

// 编辑态也可能由父组件直接打开（列表行的「编辑」入口），这条路径不会走 startEdit ——
// 不在这里补初始化，进去看到的就是 21 个空框、原文像丢了一样
watch([editing, () => props.record], ([on, rec]) => {
  if (on && rec) startEdit()
})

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
/* 2026-12-02（用户：弹窗有点偏下）：整窗高度锁在视口内 —— 顶部 24px 起、上下各留 24px，
   内容超出由正文内滚，绝不再出现「弹窗下沿跑到屏幕外、整块看着往下坠」。
   ⚠️ 弹窗根节点（.record-detail-dialog）是 el-dialog 内部的 teleport 产物，拿不到本组件的
   scope 属性，scoped 选择器对它无效 —— 「整窗定高 + 正文 flex」两条写在 theme.css 里，
   此处只负责组件内部的高度链（tabs → pane → 两栏）。每一环都要 min-height:0，
   否则 flex 子项按内容高撑开、锁不住。 */
.detail-tabs {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.detail-tabs :deep(.el-tabs__content) {
  flex: 1 1 auto;
  min-height: 0;
  /* EP 默认 block：不改成 flex 的话内部高度链断在这里，pane 会按内容高 1250 撑开、
     被 overflow:hidden 直接裁掉下半截 */
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
.detail-tabs :deep(.el-tab-pane) {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.detail-2col {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: var(--sp-4);
  /* 用户要求「固定一栏 + 滑动条」：两栏等高锚定、不再整体滚动，
     内容多时各自内部滚动（左原始字段固定、右结构化+AI 内容多走内滚）
     2026-12-02：高度不再写死 86vh-190（那个数只为凑 6vh 的顶距），改成吃满弹窗剩余高度 */
  flex: 1 1 auto;
  min-height: 0;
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
/* 栏标题：小字次级色，只作分区提示；编辑入口靠右，别把标题挤成两行 */
.col-hd {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-2);
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  margin-bottom: var(--sp-2);
}
/* 原文编辑表单：左栏较窄，标签左置、控件吃满剩余宽度 */
.orig-form :deep(.el-form-item) {
  margin-bottom: 6px;
}
.orig-form :deep(.el-form-item__label) {
  font-size: var(--fs-xs);
  line-height: 1.5;
}
.orig-tip {
  margin: var(--sp-2) 0;
  font-size: var(--fs-xs);
  line-height: 1.6;
  color: var(--text-muted);
}
.orig-actions {
  position: sticky;
  bottom: 0;
  display: flex;
  gap: var(--sp-2);
  padding: var(--sp-2) 0;
  background: var(--surface);
  border-top: 1px solid var(--line);
}
/* 「保存修改」变对勾时宽度不变，旁边「取消」不跟着左右挪 */
.save-orig {
  min-width: 84px;
}
/* 窄屏（<900px）两栏塌成单列，避免每栏过窄导致长文本逐字换行 */
@media (max-width: 900px) {
  .detail-2col {
    grid-template-columns: 1fr;
  }
}
</style>

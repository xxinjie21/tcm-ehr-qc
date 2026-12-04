<template>
         <!-- （用户：组件切换也要有动效）：打开一条任务时详情区是「从无到有」，
         之前几段 section 一起瞬现、页面高度一跳。根节点常驻（父页用 ref 调 open），
         所以用 .is-in 在「首次拿到内容」时重播一次 ⑥ swap-in（200ms 纯淡入）；
         只淡入不位移 —— 面板在文档流里，位移会把下面整块带着抖。 -->
    <div class="rd-root" :class="{ 'is-in': !!current || !!record }">
      <!-- 加载态：骨架占位（P0-3），不挂 v-loading 遮罩；仅在尚无内容时出现，已有内容保持可见 -->
      <LoadingSkeleton v-if="detailLoading && !current && !record" variant="form" :rows="8" label="正在读取复核详情…" />
      <!-- ② 当前任务卡：详情区头部。
           用户指令「不需要这个按钮因为有重复功能了」—— 头部右上角的「关闭详情」
           与底部吸底条那颗完全同一功能（都调 closeReview），页面上出现两个同义出口反而要多判一次。
           现只保留底部那颗（读到最底也有出口）；本行上方历史注释记录的「视线落在头部、出口要在
           这里出现」的诉求，改由「详情弹窗右上角的 ×」承担，不再重复一颗。 -->
      <section v-if="current" class="task-card">
        <span class="task-id">{{ current.recordId }}</span>
        <span class="tag tag-score">当前评分：{{ current.score ?? '—' }} 分</span>
        <span v-for="t in issueTags" :key="t" class="tag tag-issue">{{ t }}</span>
        <!-- 截止时间与「还剩几天」只对**待复核任务**成立；从「全部病历」进入时没有任务，
             这两个字段是空的，显示「—」只会让人误以为任务已过期 -->
        <span v-if="current.taskId" class="deadline">
          复核截止：<b>{{ fmt(current.deadlineTime) }}</b>（{{ remainText }}）
        </span>
        <span v-else class="no-task-tip">
          该病历没有待复核任务 —— 可查看与修正，提交裁决需从「待复核任务」进入
        </span>
      </section>

      <!-- ③ 病历原文对照（可折叠）
           原生 <details> 开合是瞬跳，
           换成本站 ⑤ .collapse（高度 0fr↔1fr + 淡入），三角同一张图 rotate 90° -->
      <div v-if="record" class="raw-panel" :class="{ 'is-open': rawOpen }">
        <button
          type="button"
          class="raw-hd"
          :aria-expanded="rawOpen"
          @click="rawOpen = !rawOpen"
        >
          <span class="raw-title">病历原文对照 · {{ record.registrationNo || record.id }}（{{ patientSummary }}）</span>
          <span class="raw-hint">默认收起 —— 展开后原文会把下方「人工修正」推到屏外</span>
        </button>
        <div class="collapse" :class="{ 'is-open': rawOpen }">
          <div class="raw-wrap">
            <div class="raw-bd raw-grid">
              <div
                v-for="f in FIELDS"
                :key="f.key"
                class="raw-item"
                :class="{ full: f.wide }"
              >
                <span class="k">{{ f.label }}</span>
                <span class="v">{{ fieldOf(record, f.key) || '—' }}</span>
              </div>
            </div>
          </div>
        </div>
      </div>

      <!-- ④ 左右对比：左原始只读 / 右人工修正 -->
      <div v-if="record" class="compare">
        <section class="panel">
          <h2 class="panel-hd hd-left">
            原始结构化数据（NLP 抽取）<span class="mini-tag">只读锁定</span>
          </h2>
          <div class="panel-bd">
            <div v-for="f in visibleCompareFields" :key="f.key" class="field-row">
              <div class="flabel">{{ f.label }}</div>
              <div class="fvalue">
                <span v-if="originalText(f.key)">{{ originalText(f.key) }}</span>
                <span v-else class="miss">缺失（抽取为空）</span>
              </div>
            </div>

            <p class="ded-hd">质控扣分明细（合计 -{{ totalDeduct }} 分）</p>
            <div v-if="precheck && precheck.structuredMissing" class="ded-item structured-miss">
              <span>尚未结构化解析（或解析失败），本次按"原始列有记录"从轻计分；建议先执行结构化解析</span>
            </div>
            <div v-for="(d, i) in deductions" :key="i" class="ded-item">
              <span>{{ d.type }}：{{ d.reason }}</span>
              <span class="pts">-{{ d.points }}</span>
            </div>
            <div v-if="!deductions.length && precheck" class="ok">无扣分项</div>

                 <!-- AI 预检建议改为**按需生成**。
                 命中会话缓存时直接显示上次结论（零请求，并标注「本次会话已缓存」）；
                 没缓存时只给一颗入口按钮；有结论后可点「重新生成」主动重跑一次。 -->
            <p class="ded-hd">
              AI 预检建议
              <el-button
                v-if="aiLines.length && !aiLoading"
                class="ai-regen"
                link
                type="primary"
                size="small"
                @click="regenerateAi"
              >重新生成</el-button>
            </p>
            <div v-if="aiLoading" class="ai-box">
              <p class="ai-src">正在生成 AI 预检建议…</p>
            </div>
            <div v-else-if="aiLines.length" class="ai-box">
              <p v-for="(l, i) in aiLines" :key="i">{{ l }}</p>
              <span class="ai-src">
                {{ aiSource === 'rule' ? '规则预检（智能模型未启用）' : 'AI 建议' }}{{ aiFromCache ? ' · 本次会话已缓存，不再重复请求' : '' }}
              </span>
            </div>
            <div v-else class="ai-entry">
              <el-button size="small" plain :disabled="!current?.recordId" @click="requestAi">
                生成 AI 预检建议
              </el-button>
              <span class="ai-src">按需生成：会消耗一次模型调用；生成后在本标签页内不再重复请求</span>
            </div>
          </div>
        </section>

        <section class="panel">
          <h2 class="panel-hd hd-right">人工修正</h2>
          <div class="panel-bd">
            <div class="term-note">
              一个词一个节点：打字即查词典，回车或点候选落成节点，点「×」删除（不用顿号分隔）。
              词典未收录的词标黄保留，质控仍按未命中扣分。
            </div>
            <div
              v-for="f in visibleCompareFields"
              :key="f.key"
              class="field-row"
              :class="{ fixed: isFixed(f.key) }"
            >
              <div class="flabel">{{ f.label }}</div>
              <div class="fvalue term-wrap">
                <TermChips
                  v-if="f.termType"
                  v-model="editValues[f.key]"
                  :type="f.termType"
                  :herb="f.key === 'herbs'"
                  :placeholder="originalText(f.key) ? '继续输入，回车加入' : '原值为空，输入后回车'"
                />
                <el-input
                  v-else
                  v-model="editValues[f.key]"
                  size="small"
                  :placeholder="originalText(f.key) || '原值为空，请输入'"
                  clearable
                />
              </div>
            </div>

            <div class="field-row">
              <div class="flabel">复核备注</div>
              <div class="fvalue">
                <el-input v-model="remark" type="textarea" :rows="1" placeholder="留痕用，例如：已对照原文补充脉象" v-autoheight />
              </div>
            </div>

            <!-- 不通过原因：选填，填写则随审计日志落库；与「复核备注」分开 -->
            <div class="field-row">
              <div class="flabel">不通过原因 <span class="tip">选填</span></div>
              <div class="fvalue">
                <el-input v-model="rejectReason" type="textarea" :rows="2" placeholder="选填：写明为什么不通过，便于留痕" v-autoheight />
              </div>
            </div>

            <div class="preview">
              复核后预估评分：<b>{{ estLoading ? '…' : (estScore ?? '—') }}</b> 分　预计分级：<span v-if="estGrade" :class="['tag', gradeClass(estGrade)]">{{ estGrade }}</span><span v-else class="tag is-mid">—</span>
              <span class="est-note">（服务端按当前规则实时计算，与「复核通过」同一口径）</span>
            </div>
            <!-- 缺什么写在这里，别等点了「复核通过」才用一句「状态：待复核」打发。
                 现在这栏与上方预估同源：预估也是服务端算的，缺项时它给的就是「待复核」。 -->
            <div v-if="missingCore.length" class="preview preview--warn">
              仍缺核心字段：<b>{{ missingCore.join('、') }}</b>　服务端会判为「待复核」，任务不会结案
            </div>
          </div>
        </section>
      </div>

      <!-- ⑤ 提交反馈 -->
      <section v-if="result" class="result-bar">
        <span class="rk">提交反馈：</span>
        <span class="rv">
          状态：<b>{{ result.status }}</b><span v-if="result.savedOnly" class="tip">（仅保存，任务未结案）</span>　·　重新评分：<b>{{ result.score }} 分</b>　·　
          {{ result.errors && result.errors.length ? '剩余问题：' : '剩余问题：无' }}
          <template v-if="result.errors && result.errors.length">
            <span v-for="(e, i) in result.errors" :key="i">{{ i ? '；' : '' }}{{ e.type }}：{{ e.msg }}</span>
          </template>
        </span>
        <span class="deadline">{{ submittedAt }}</span>
      </section>

      <!-- ⑥ 底部操作 -->
      <section v-if="record" class="footer-bar">
        <span class="tip">
          <template v-if="recordIsolated">该病历已被隔离（无效），不能再复核 —— 隔离是终态，要改只能重新导入或清洗</template>
          <template v-else>复核通过＝按当前数据重算并结案；保存修改＝只写回修正、任务留在待复核；通过即重算分数，不通过可选填原因（记入审计日志）并按隔离归档处理。</template>
        </span>
        <div class="btns">
               <!-- 关闭入口：全页只此一处（顶部任务卡那颗按 用户指令删掉，
               与这里重复）；想只读退出就点它 -->
          <el-button :disabled="submitting || rejecting" @click="closeReview">关闭详情</el-button>
          <!-- 复核不通过：与清洗隔离同一口径（置无效 + 作废任务 + 留痕），原因选填、二次确认防误点；物理病历保留可追溯 -->
          <el-button
            type="danger"
            plain
            :loading="rejecting"
            :disabled="!current?.taskId || submitting || recordIsolated"
            @click="reject"
          >复核不通过</el-button>
          <el-tooltip
            :disabled="!!current?.taskId"
            content="该病历没有待复核任务；后端要求任务存在才能提交裁决，请从「待复核任务」页签进入"
            placement="top"
          >
            <span>
              <el-button :loading="submitting" :disabled="!current?.taskId || recordIsolated" @click="submit(false)">保存修改</el-button>
              <el-button type="primary" :loading="submitting" :disabled="!current?.taskId || recordIsolated" @click="submit(true)">
                <AppIcon v-if="!submitting" name="check" :size="15" />复核通过
              </el-button>
            </span>
          </el-tooltip>
        </div>
      </section>
    </div>
</template>

<script setup>

/**
 * 组件：复核详情面板（页面 /review 选中任务后展开）。
 * 区域：左原文、中结构化对照（核心字段高亮）、右评分与 AI 建议、底部备注与提交。
 * 接口：GET /api/records/raw/{id}、POST /api/qc/score、POST /api/records/{id}/review、
 *       POST /api/records/{id}/reject、POST /api/ai/async/review。
 * 流程：选中 → 并行取原文 / 评分 / AI 建议 → 人工修正核心字段 → 通过或驳回 → emit('submitted') 刷新列表。
 * 边界：核心字段补齐才算结案；提交带 fingerprint 防并发覆盖；AI 失败降级为空建议，不阻断复核。
 */

// 复核详情面板（②~⑥）：当前任务卡 / 病历原文对照 / 左右对比 / 提交反馈 / 底部操作。
// 由 Review.vue 页内抽出；「进入复核」所需的数据加载、修正表单与提交裁决逻辑都在此。
import { ref, reactive, computed, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import TermChips from '@/components/TermChips.vue'
import { getRawRecord, submitReview, rejectReview } from '@/api/records'
import { runAiCached } from '@/api/ai'
import { getAiCache } from '@/utils/aiCache'
import { qcScore } from '@/api/qc'
import { fmtDateTime, fieldOf } from '@/utils/format'
import { fieldsWithWide } from '@/utils/recordFields'
import { gradeClass } from '@/utils/grade'
import LoadingSkeleton from '@/components/LoadingSkeleton.vue'
import { vAutoheight } from '@/utils/autoheight'

const emit = defineEmits(['submitted', 'opened', 'closed'])

// 字段定义收敛到 @/utils/recordFields（P3.5）；复核列表的整行集合
const FIELDS = fieldsWithWide([
  'westernDiagnosis', 'tcmDiagnosis', 'chiefComplaint', 'selfReport', 'presentIllness',
  'inspection', 'pulse', 'tongue', 'physicalExam', 'pattern', 'prescription', 'followUp'
])

// 扣分明细里「核心字段缺失」的 item 名 → structuredData 键，用于预估评分回算（核心 6 要素，取自规则集目录）
const FIELD_BY_ITEM = {
  疾病: 'diseases',
  症状: 'symptoms',
  证候: 'patternList',
  舌象: 'tongueList',
  脉象: 'pulseList',
  中药: 'herbs'
}

/**
 * 核心要素的 structuredData 键集合。
 *
 * <p>对照区据此区分两类字段：<b>核心要素</b>（参与「核心字段缺失」扣分）无论空不空都要显示，
 * 因为「缺失（抽取为空）」正是提示复核员去补；<b>非核心</b>（方剂 / 病因）只做展示，
 * 空的时候渲染出来只会让人以为病历缺项，而那是补不了的假象 —— 例如本数据集里
 * {@code prescription} 列是纯中药清单、没有方剂名，方剂永远抽不出来。</p>
 */
const CORE_KEYS = new Set(Object.values(FIELD_BY_ITEM))

/**
 * 对照区的字段（功能设计附录A 的 9 类实体）。
 * termType 指向词典类型；9 类实体现均有独立词典（病因自本批次起有 causes.json），
 * 故病因此处也用词典候选输入框（termType 留给未建词典的类型用空串回退普通输入框）。
 */
const COMPARE_FIELDS = [
  { key: 'patternList', label: '证候', termType: 'pattern' },
  { key: 'formulaList', label: '方剂', termType: 'formula' },
  { key: 'tongueList', label: '舌象', termType: 'tongue' },
  { key: 'pulseList', label: '脉象', termType: 'pulse' },
  { key: 'herbs', label: '中药', termType: 'herb' },
  { key: 'diseases', label: '疾病', termType: 'disease' },
  { key: 'symptoms', label: '症状', termType: 'symptom' },
  { key: 'causeList', label: '病因', termType: 'cause' }
]

// 时间格式化：去掉 T、截到分钟；空值返回「—」，避免列表里出现 Invalid Date
const fmt = (t) => (t ? fmtDateTime(t,'minute') : '—')

// ===== ②~⑥ 同页复核 =====
const detailLoading = ref(false)
const current = ref(null)
const record = ref(null)
// ③ 原文对照的开合
const rawOpen = ref(false)
const precheck = ref(null)
const aiAnswer = ref('')
const aiSource = ref('')
// AI 预检建议独立加载态（AI-19）：原来它与「读取复核详情」共用 detailLoading，
// LLM 慢时复核员要等最长 150s 才能看到左侧扣分明细。现在详情先出、建议异步补入。
const aiLoading = ref(false)
// 这份建议是否来自会话缓存：界面上明确标注「本次会话已缓存」，
// 让人知道再进来不会重新计费，也免得以为系统没生成过
const aiFromCache = ref(false)
const remark = ref('')
// 复核不通过原因（选填）：与「复核备注」分开，仅在不通过时随请求提交
const rejectReason = ref('')
const submitting = ref(false)
const rejecting = ref(false)
const result = ref(null)
const submittedAt = ref('')

const editValues = reactive({})
const originalMap = ref({})

// AI 预检建议按行拆开渲染；空内容时得到空数组，模板据此整块隐藏
const aiLines = computed(() => (aiAnswer.value || '').split('\n').filter((l) => l.trim() !== ''))
// 质控扣分明细：precheck 未返回时兜底为空数组，模板用长度判断「无扣分项」
const deductions = computed(() => precheck.value?.deductions || [])
// 扣分合计（显示为负数），用于明细标题；明细缺失时累加为 0
const totalDeduct = computed(() => deductions.value.reduce((s, d) => s + (d.points || 0), 0))

// 把任务的问题类型字符串按中英文分号 / 逗号拆成标签数组，顺带去掉空白项
const issueTags = computed(() =>
  String(current.value?.issueType || '')
    .split(/[；;，,]/)
    .map((s) => s.trim())
    .filter(Boolean)
)

// 任务卡与原文区的一句话患者摘要（性别 · 年龄 · 科室 · 就诊日）；无病历时返回空串
const patientSummary = computed(() => {
  const r = record.value
  if (!r) return ''
  return [
    r.gender,
    // 源数据 age 有的本来就是「60岁」（33,649/34,182 条），再拼一个「岁」会变成「60岁 岁」
    r.age ? (/岁/.test(String(r.age)) ? String(r.age) : `${r.age} 岁`) : '',
    r.department,
    r.visitTime ? `${fmtDateTime(r.visitTime,'date','')} 就诊` : ''
  ]
    .filter(Boolean)
    .join('　')
})

// 距截止时间的自然语言剩余量：按天向上取整，已过期显示超时天数，无截止时间返回空串
const remainText = computed(() => {
  const t = current.value?.deadlineTime
  if (!t) return ''
  const days = Math.ceil((new Date(t).getTime() - Date.now()) / 86400000)
  if (days < 0) return `已超时 ${-days} 天`
  if (days === 0) return '今天截止'
  return `剩余 ${days} 天`
})

// 归一实体的展示词：优先 content（多数实体），草药等只有 name，两者都没有则返回空串
const textOf = (entry) => entry?.content || entry?.name || ''
// 把某字段的原始实体列表拼成顿号分隔的只读文本，空项过滤掉
// 原文按字段预先拼好：originalText 在模板里每行调 2 次，
// 原来每次都重新 map/filter/join 出一串，逐行重复做同一件事。
const originalTextMap = computed(() => {
  const out = new Map()
  for (const [key, values] of Object.entries(originalMap.value || {})) {
    out.set(key, (values || []).map(textOf).filter(Boolean).join('、'))
  }
  return out
})
const originalText = (key) => originalTextMap.value.get(key) || ''

/**
 * 对照区实际渲染的字段。
 *
 * <p>核心要素一律显示（空就是「缺失（抽取为空）」，供复核员去补）；
 * 非核心要素只在<b>原文有值或复核员改过</b>时显示 —— 否则会为每条病历都渲染一行
 * 「缺失（抽取为空）」，而那是补不了的假象（见 {@link CORE_KEYS} 的说明）。</p>
 */
const visibleCompareFields = computed(() =>
  COMPARE_FIELDS.filter(
    (f) =>
      CORE_KEYS.has(f.key) ||
      !!originalText(f.key) ||
      (Array.isArray(editValues[f.key]) && editValues[f.key].length > 0)
  )
)
// 判断人工修正框与原值不同，用于整行高亮「已改动」。
// 修正框现在是节点数组：按「词 + 剂量」逐个比对，顺序不同也算改动过（节点顺序即展示顺序）
const isFixed = (key) => {
  const now = (editValues[key] || []).map((n) => `${n.text}|${n.dosage || ''}`)
  const old = (originalMap.value[key] || []).map((e) => `${textOf(e)}|${e?.dosage || ''}`)
  return now.join('、') !== old.join('、')
}

// structuredData 可能是对象也可能是一段 JSON 字符串，统一解析成对象；空值或解析失败都退回空对象
const safeParse = (sd) => {
  // 1. 空值直接退回空对象
  if (!sd) return {}
  // 2. 已是对象则原样返回
  if (typeof sd === 'object') return sd
  try {
    // 3. 字符串按 JSON 解析
    return JSON.parse(sd)
  } catch {
    // 4. 解析失败也退回空对象，不让调用方拿到异常
    return {}
  }
}

/**
 * 用病历的结构化数据回填修正框与原值快照：两者必须同时刷新，否则「是否已改动」的判断会错位。
 *
 * <p>修正框是<b>节点数组</b>（一个词一个节点），不再是「、」拼成的字符串：
 * {@code text} 给节点显示，{@code dosage} 只对中药有意义，{@code hit} 三态表示词典收录情况
 * —— 原数据带 standardTerm 的算已命中，没带的一律置 {@code null}（灰底「未知」），
 * 免得从病历回填的旧词被误标成一大片「未收录」。</p>
 */
const fillEditors = (sd) => {
  // 1. 先把 structuredData 统一解析成对象
  const data = safeParse(sd)
  const map = {}
  // 2. 逐字段回填修正框，并同步记下原值快照（两者必须一起刷新）
  COMPARE_FIELDS.forEach((f) => {
    const list = Array.isArray(data[f.key]) ? data[f.key] : []
    map[f.key] = list
    editValues[f.key] = list
      .filter((e) => textOf(e))
      .map((e) => ({
        text: textOf(e),
        dosage: e?.dosage || '',
        hit: e?.standardTerm ? true : null,
        standardTerm: e?.standardTerm || ''
      }))
  })
  // 3. 快照整体落库，供「是否已改动」比对
  originalMap.value = map
}

/**
 * 字段级表单 → structuredData。
 *
 * <p>修正框里每个节点就是一个实体，不再按分隔符拆词。命中原文的词沿用其溯源
 * （sourceText / 标准词 / 归一等级），新词补一份最小结构；中药把节点上前端可编辑的
 * 剂量写回 dosage —— 旧实现从文本里按「黄芪 30g」硬拆，节点化后剂量与词分离，
 * 用户改了剂量也能落地。</p>
 */
const buildCorrected = () => {
  // 1. 结果对象从空开始，逐字段组装
  const out = {}
  // 2. 逐个对照字段：节点数组直接还原成实体数组
  COMPARE_FIELDS.forEach((f) => {
    const nodes = Array.isArray(editValues[f.key]) ? editValues[f.key] : []
    // 3. 命中原文的术语沿用其溯源信息，新词补一份最小结构
    out[f.key] = nodes
      .filter((n) => n && n.text)
      .map((n) => {
        const hit = (originalMap.value[f.key] || []).find((e) => textOf(e) === n.text)
        // 新词的归一等级按前端刚查到的词典结果给（1 = 命中，0 = 未收录）：
        // 「复核后预估」只做只读评分、不走 EntityNormalizer，缺了这个字段会被一律判成
        // 未命中，补进去的词看着像没补上。正式提交时服务端仍会重新归一，覆盖此值。
        const level = n.hit ? 1 : 0
        if (f.key === 'herbs') {
          const dose = String(n.dosage || '').trim()
          if (hit) return dose && dose !== hit.dosage ? { ...hit, dosage: dose } : hit
          // 剂量是选填：没填就不写这个键，免得给下游塞一个空串当「有剂量」
          const fresh = { name: n.text, sourceText: '', standardTerm: n.standardTerm || '', normLevel: level }
          if (dose) fresh.dosage = dose
          return fresh
        }
        if (hit) return hit
        return { content: n.text, sourceText: '', standardTerm: n.standardTerm || '', normLevel: level }
      })
  })
  // 4. 返回组装好的 structuredData
  return out
}

/**
 * 复核后预估：由服务端算，前端不再自己加减分。
 *
 * 原先是「用当前分 + 已补齐核心字段的扣分加回」，只覆盖「核心字段缺失」一类扣分，
 * 合格线又靠另一次请求取阈值 —— 两套口径各自演进后就会同屏打架：这栏写着「合格」，
 * 提交后服务端算出「待复核」。现在把「改完的字段」直接交给 `/qc/score`（只读、不落库），
 * 与「复核通过」用的是同一套规则、同一份数据，分数与分级天然一致。
 */
const estScore = ref(null)
const estGrade = ref('')
const estLoading = ref(false)
let estTimer = 0
let estSeq = 0

/** 立即按当前表单重算一次（进入复核、提交前校验都调它） */
const recalcEstimate = async () => {
  const rid = current.value?.recordId
  if (!rid) return
  const seq = ++estSeq
  estLoading.value = true
  try {
    const r = await qcScore({ recordId: rid, structuredData: buildCorrected() })
    // 请求期间可能已切走 / 又改了一轮：只认最后一次
    if (seq !== estSeq || rid !== current.value?.recordId) return
    estScore.value = typeof r.data?.score === 'number' ? r.data.score : null
    estGrade.value = r.data?.grade || ''
  } catch {
    if (seq === estSeq) {
      estScore.value = null
      estGrade.value = ''
    }
  } finally {
    if (seq === estSeq) estLoading.value = false
  }
}

/** 打字时别一发一请求，攒 350ms 再算 */
const scheduleRecalc = () => {
  clearTimeout(estTimer)
  estTimer = setTimeout(recalcEstimate, 350)
}
watch(editValues, scheduleRecalc, { deep: true })

// ---- 进入复核 / 退出 / 提交 ----
const openReview = async (row) => {
  // 1. 先切到该任务并进入加载态
  current.value = row
  emit('opened', row)
  detailLoading.value = true
  // 2. 清空上一次的详情与表单，避免残留上一条任务的数据
  record.value = null
  precheck.value = null
  aiAnswer.value = ''
  aiSource.value = ''
  aiLoading.value = false
  aiFromCache.value = false
  result.value = null
  remark.value = ''
  rejectReason.value = ''
  Object.keys(editValues).forEach((k) => delete editValues[k])
  originalMap.value = {}
  try {
    // 3. 并行拉病历原文与质控评分（互不依赖，串行会白等）
    const [raw, sr] = await Promise.all([getRawRecord(row.recordId), qcScore({ recordId: row.recordId })])
    // 4. 落原文与扣分明细，并回填修正框
    record.value = raw.data
    precheck.value = sr.data
    // 列表不再内联 structuredData（P5.3），一律以病历详情为准
    fillEditors(raw.data?.structuredData)
    // 预估分：进入即按当前数据算一次；之后改字段由 watch 防抖重算
    clearTimeout(estTimer)
    recalcEstimate()
    // 展开后滚动到任务卡，避免用户以为「点了没反应」
    // 5. 等渲染完成再滚动到任务卡
    await Promise.resolve()
    document.querySelector('.task-card')?.scrollIntoView({ behavior: 'smooth', block: 'start' })
  } catch {
    // 拦截器已提示
  } finally {
    // 6. 详情到手即收掉加载态（AI-19）：首屏耗时回到「一次查库」，
    //    不再被 LLM 生成时长拖住
    detailLoading.value = false
  }
  // 7. AI 预检建议**不再进页即生成**。
  //    这里只读会话缓存：命中就把上次结论直接补进面板（零请求），没命中就留给复核员点按钮。
  const cachedAi = getAiCache('review', row.recordId)
  if (cachedAi) {
    aiAnswer.value = cachedAi.answer || ''
    aiSource.value = cachedAi.source || ''
    aiFromCache.value = true
  }
}

/**
 * 取 AI 预检建议（AI-19 → 改为「按需触发 + 会话缓存」）。
 *
 * <p>不再由 {@link openReview} 自动触发：进入复核就自动跑一次模型，复核员只是翻一眼也要计费。
 * 现在只有两条入口 —— {@link requestAi}（首次，先读缓存、命中则零请求）与
 * {@link regenerateAi}（用户主动要新结论，force 跳过缓存）。</p>
 *
 * <p>写回前校验「当前任务仍是发起时那条」—— 用户可能在生成期间切走或关闭详情，
 * 否则会把上一条病历的建议写到当前面板上。</p>
 *
 * @param {string} recordId 发起时的病历 ID
 * @param {{force?: boolean}} [opts] force=true 时跳过缓存重新生成
 */
const loadAiSuggestion = async (recordId, { force = false } = {}) => {
  if (!recordId) return
  aiLoading.value = true
  aiFromCache.value = false
  try {
    const ai = await runAiCached('review', { recordId }, { force })
    if (current.value?.recordId !== recordId) return
    aiAnswer.value = ai?.answer || ''
    aiSource.value = ai?.source || ''
    aiFromCache.value = !force
  } catch {
    if (current.value?.recordId !== recordId) return
    aiAnswer.value = '（AI 预检不可用，请以左侧扣分明细为准）'
  } finally {
    if (current.value?.recordId === recordId) {
      aiLoading.value = false
    }
  }
}

/** 首次生成入口：先查会话缓存，命中即展示（不产生任何请求） */
const requestAi = () => {
  const id = current.value?.recordId
  if (!id) return
  const cached = getAiCache('review', id)
  if (cached) {
    aiAnswer.value = cached.answer || ''
    aiSource.value = cached.source || ''
    aiFromCache.value = true
    return
  }
  loadAiSuggestion(id)
}

/** 「重新生成」：用户明确要新结论时才跳过缓存重跑 —— 这次计费是主动选择 */
const regenerateAi = () => {
  const id = current.value?.recordId
  if (id) loadAiSuggestion(id, { force: true })
}

const exitDetail = () => {
  current.value = null
  record.value = null
  precheck.value = null
  aiAnswer.value = ''
  aiSource.value = ''
  aiLoading.value = false
  aiFromCache.value = false
  remark.value = ''
  rejectReason.value = ''
  Object.keys(editValues).forEach((k) => delete editValues[k])
  originalMap.value = {}
}

const closeReview = () => {
  exitDetail()
  result.value = null
  emit('closed')
}

/**
 * 已隔离（无效）的病历还能不能复核：不能。
 *
 * <p>后端 `ReviewWriteServiceImpl` 见到 grade=无效 直接抛 403 —— 隔离是终态，
 * 再复核会把结论翻回合格，等于旁路撤销隔离。原先前端照旧给按钮，用户点完
 * 只收到一条红色错误，不知道是自己操作错了还是系统坏了。入口这里就拦住。</p>
 */
const recordIsolated = computed(() => record.value?.grade === '无效')

/**
 * 仍未补齐的核心字段。
 *
 * <p>扣分明细里 type='核心字段缺失' 的项，如果对应输入框现在还是空的，就说明
 * 现在提交也过不了合格线。原先这个信息只在提交之后以「状态：待复核，65 分」回一行，
 * 用户不知道缺什么、也不知道点之前就该补。</p>
 */
const missingCore = computed(() => {
  const out = []
  deductions.value.forEach((d) => {
    if (d.type !== '核心字段缺失') return
    const key = FIELD_BY_ITEM[d.item]
    const nodes = key ? editValues[key] : null
    if (key && !(Array.isArray(nodes) && nodes.length)) out.push(d.item)
  })
  return out
})

const submit = async (withCorrection) => {
  // 1. 进入提交态并清掉上一次的提交反馈
  submitting.value = true
  result.value = null
  try {
    // 2. 「复核通过」但核心字段还缺：先让人确认，不假装能过
    if (withCorrection && missingCore.value.length) {
      submitting.value = false
      await ElMessageBox.confirm(
        `仍缺核心字段：${missingCore.value.join('、')}。现在提交预计仍是「待复核」，任务会留在队列里。要返回补录吗？`,
        '核心字段未补齐',
        { confirmButtonText: '仍然提交', cancelButtonText: '返回补录', type: 'warning' }
      )
      submitting.value = true
    }
    // 3. 组装请求体：两种提交是两件事 ——
    //    「保存修改」= 写回修正 + 重算分数，任务留在待复核（saveOnly）；
    //    「复核通过」= 写回修正 + 裁定，任务按重算结果流转。
    //    原先「保存修改」根本不带 correctedData，等于只重算不保存，人工修正白填。
    const body = { correctedData: buildCorrected() }
    if (!withCorrection) body.saveOnly = true
    if (remark.value.trim()) body.comment = remark.value.trim()
    // 3.1 携带读时指纹：服务端据此拒绝「有人在你读取后改过这条病历」的提交（批次 25.16）
    if (record.value?.fingerprint) body.fingerprint = record.value.fingerprint
    // 4. 提交并回填反馈（状态 / 重评分数 / 提交时间）
    const res = await submitReview(current.value.recordId, body)
    result.value = res.data
    submittedAt.value = new Date().toLocaleString('zh-CN', { hour12: false }).replace(/\//g, '-')
    if (!withCorrection) {
      // 保存草稿：任务留在队列，措辞不能是「复核完成」
      ElMessage.success(`已保存修正，评分 ${res.data.score} 分；任务仍在待复核`)
    } else if (res.data.status === '待复核') {
      // 没到合格线：说清为什么，并留在原地让用户接着补
      ElMessage.warning(`仍待复核（${res.data.score} 分），任务已留在队列`)
    } else {
      ElMessage.success(`复核完成：${res.data.status}`)
    }
    // 5. 仅「复核通过且真的结案」才退出详情，保存/待复核都留在原地继续改
    if (withCorrection && res.data.status !== '待复核') exitDetail()
    // 6. 刷新列表，把状态变化同步到任务列表
    emit('submitted')
  } catch (e) {
    // 用户在确认框里点了「返回补录」：不是错误，不提示
    if (e === 'cancel' || e === 'close') return
    // 其余错误拦截器已提示
  } finally {
    submitting.value = false
  }
}

/**
 * 复核不通过：二次确认后提交「无效隔离」裁决，原因选填。
 *
 * 与「复核通过」共用指纹防并发，但刻意不重算分数 —— 不通过是退出队列，不是打分。
 * 原因非空时随请求走 comment，由 Controller 写入对象级审计日志，可按病历 ID 查到「谁、为什么不通过」。
 */
const reject = async () => {
  const id = current.value?.recordId
  if (!id || rejecting.value) return
  const reason = rejectReason.value.trim()
  try {
    await ElMessageBox.confirm(
      '不通过后该病历标记为无效，退出复核队列，不再参与统计与导出；原始数据保留可追溯，原因记入审计日志。',
      '确认复核不通过？',
      { type: 'warning', confirmButtonText: '确认不通过', cancelButtonText: '再想想' }
    )
  } catch {
    return
  }
  rejecting.value = true
  result.value = null
  try {
    const body = {}
    if (reason) body.comment = reason
    if (record.value?.fingerprint) body.fingerprint = record.value.fingerprint
    const res = await rejectReview(id, body)
    ElMessage.success('已复核不通过：病历标记为无效并退出复核队列')
    exitDetail()
    emit('submitted')
  } catch {
    // 拦截器已提示
  } finally {
    rejecting.value = false
  }
}

defineExpose({ open: openReview, close: closeReview })
</script>

<style scoped>
/* 详情区首次拿到内容 → ⑥ swap-in 200ms 纯淡入（只此一处动画源）。
   比列表换记录的 140ms 慢一档：这里是「打开一条任务」，一次性、不是连点。 */
.rd-root.is-in {
  animation: swap-in 200ms var(--ease-out);
}
@media (prefers-reduced-motion: reduce) {
  .rd-root.is-in { animation: none; }
}

.no-task-tip {
  color: var(--text-sub-strong);
  font-size: var(--fs-xs);
}

/* ===== ② 当前任务卡 ===== */
.task-card {
  display: flex;
  align-items: center;
  gap: var(--sp-3);
  flex-wrap: wrap;
  background: var(--surface);
  border: 1px solid var(--line);
  border-left: 4px solid var(--ochre);
  border-radius: var(--radius-md);
  padding: var(--sp-3) var(--sp-4);
  margin-bottom: var(--sp-3);
}
.task-id {
  font-size: var(--fs-title);
  font-weight: bold;
  color: var(--ink);
}
.tag {
  display: inline-block;
  padding: var(--sp-1) var(--sp-2);
  font-size: var(--fs-xs);
  border-radius: var(--radius-xs);
  line-height: 20px;
}
.tag-score {
  color: var(--ochre-text);
  background: var(--ochre-light);
  border: 1px solid var(--cmp-review-warn-border);
}
.tag-issue {
  color: var(--danger);
  background: var(--danger-surface);
  border: 1px solid var(--danger-border-soft);
}
.deadline {
  margin-left: auto;
  font-size: var(--fs-base);
  color: var(--text-sub-strong);
}
.deadline b {
  color: var(--danger);
}
/* 顶部那颗「关闭详情」已按 用户指令移除（与底部吸底条那颗重复），
   原来的 .task-card .close-top 规则一并删掉；.deadline 的 margin-left:auto 仍在，
   截止时间照旧贴右收口，任务卡排版不变。 */

/* ===== ③ 原文折叠 ===== */
.raw-panel {
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  margin-bottom: var(--sp-3);
}
.raw-panel .raw-hd {
  appearance: none;
  -webkit-appearance: none;
  display: block;
  width: 100%;
  padding: var(--sp-3) var(--sp-4);
  border: 0;
  background: none;
  font: inherit;
  font-size: var(--fs-base);
  font-weight: bold;
  color: var(--ink);
  text-align: left;
  cursor: pointer;
  border-radius: var(--radius-md);
}
.raw-panel .raw-hd:focus-visible {
  outline: 2px solid rgba(47, 70, 57, 0.45);
  outline-offset: 2px;
}
/* 折叠三角改矢量：与词典/结构化解析同一套 10px 内联 SVG。
   展开不再换图，同一张图 rotate 90°（配合 ⑤ .collapse 的高度动效） */
.raw-panel .raw-hd::before {
  content: '';
  display: inline-block;
  width: 10px;
  height: 10px;
  margin-right: 5px;
  vertical-align: -1px;
  background-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='none' stroke='%233d5a4c' stroke-width='2' stroke-linecap='round' stroke-linejoin='round'%3E%3Cpath d='m9 5.5 6.5 6.5-6.5 6.5'/%3E%3C/svg%3E");
  background-repeat: no-repeat;
  background-size: 100% 100%;
  transition: transform var(--dur-fast) var(--ease-out);
}
.raw-panel.is-open .raw-hd::before { transform: rotate(90deg); }
.raw-panel .raw-hd:hover {
  background: var(--surface-sub);
}
/* M25：原文折叠默认收起后，把「为什么收起」写在标题行，避免被当成排版缺失 */
.raw-hint {
  margin-left: var(--sp-2);
  font-size: var(--fs-xs);
  font-weight: normal;
  color: var(--text-sub-strong);
}
.raw-bd {
  padding: var(--sp-1) 20px var(--sp-4);
  border-top: 1px solid var(--el-border-color-lighter);
}
.raw-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 0 28px;
}
.raw-item {
  display: flex;
  padding: var(--sp-2) 0;
  border-bottom: 1px dashed var(--line-soft);
  font-size: var(--fs-base);
}
.raw-item.full {
  grid-column: 1 / -1;
}
.raw-item .k {
  width: 76px;
  flex-shrink: 0;
  color: var(--text-sub-strong);
}
.raw-item .v {
  flex: 1;
  color: var(--text);
  word-break: break-all;
}

/* ===== ④ 左右对比 ===== */
.compare {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: var(--sp-3);
  margin-bottom: var(--sp-3);
}
.compare .panel {
  margin-bottom: 0;
  /* 补齐面板外框：本页自写 .panel / .panel-hd / .panel-bd，
     原先漏了 .panel 的外框，左右对比区看起来没有边界，与病历数据页不一致 */
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  overflow: hidden;
}

/* 右栏人工修正：等高卡内垂直分布，字段/备注/评分均匀展开、preview 沉底 */
.compare > .panel:last-child {
  display: flex;
  flex-direction: column;
}
.compare > .panel:last-child .panel-bd {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
}
.panel-hd {
  margin: 0;
  padding: var(--sp-3) var(--sp-4);
  border-bottom: 1px solid var(--el-border-color-lighter);
  font-size: var(--fs-title);
  font-weight: bold;
  display: flex;
  align-items: center;
  gap: 10px;
}
/* 标题左侧的竖条装饰：取值来自 theme.css 的 --hd-bar-*（与 PanelCard 同一套） */
.panel-hd::before {
  content: '';
  flex: none;
  width: var(--hd-bar-w);
  height: var(--hd-bar-h);
  border-radius: var(--hd-bar-r);
  background: var(--ink-mid);
  transform: translateY(var(--hd-bar-nudge));
}
.panel-hd.hd-left {
  border-bottom-color: var(--cmp-review-divider);
  background: var(--cmp-review-highlight);
  color: var(--ochre-text);
}
.panel-hd.hd-right {
  border-bottom-color: var(--el-color-primary-light-8);
  background: var(--el-color-primary-light-9);
  color: var(--ink-mid);
}
.mini-tag {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  border: 1px solid var(--line);
  border-radius: var(--radius-xs);
  padding: 0 var(--sp-2);
  line-height: 18px;
}
.panel-bd {
  padding: var(--sp-2) var(--sp-4) var(--sp-4);
}
.field-row {
  display: flex;
  align-items: flex-start;
  min-height: 40px;
  padding: var(--sp-2) 0;
  border-bottom: 1px dashed var(--line-soft);
}
.field-row:last-of-type {
  border-bottom: none;
}
/* 修正过的字段整行高亮，与原型一致 */
.field-row.fixed {
  background: var(--el-color-primary-light-9);
  border-radius: var(--radius-xs);
  padding-left: var(--sp-2);
  padding-right: var(--sp-2);
  margin: 0 -8px;
}
.flabel {
  width: 78px;
  flex-shrink: 0;
  font-size: var(--fs-base);
  color: var(--text-sub-strong);
  padding-top: 6px;
}
.fvalue {
  flex: 1;
  min-width: 0;
  font-size: var(--fs-base);
}
.miss {
  color: var(--danger);
  background: var(--danger-surface);
  padding: var(--sp-1) var(--sp-3);
  border-radius: var(--radius-xs);
  font-size: var(--fs-xs);
  display: inline-block;
}
.term-note {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  margin: 6px 0 var(--sp-2) 78px;
}
.ded-hd {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  margin: var(--sp-3) 0 var(--sp-2);
}
.ded-item {
  display: flex;
  justify-content: space-between;
  gap: 10px;
  background: var(--ochre-light);
  border-radius: var(--radius-xs);
  padding: var(--sp-2) var(--sp-3);
  margin-bottom: 6px;
  font-size: var(--fs-xs);
}
.ded-item .pts {
  color: var(--danger);
  font-weight: bold;
  flex-shrink: 0;
}
.structured-miss {
  background: var(--ink-light);
  color: var(--text-sub-strong);
}
.ok {
  padding: var(--sp-2) 0;
  color: var(--ink-mid);
  font-size: var(--fs-xs);
}
.ai-box {
  background: var(--paper);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  padding: var(--sp-3) var(--sp-3);
  font-size: var(--fs-xs);
  line-height: 1.8;
  color: var(--ink);
}
.ai-box p {
  margin: 0 0 var(--sp-1);
}
/* 「生成 AI 预检建议」入口：未生成时的占位块。
   与 .ai-box 同一左边距与字号，视觉上仍是「建议区」而不是多出来的一个按钮条；
   说明文字弱化成一行小字，让人一眼看见「这个动作会花钱」。 */
.ai-entry {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--sp-2);
  padding: var(--sp-2) 0 0;
}
.ai-entry .ai-src {
  margin-top: 0;
}
/* 「重新生成」贴着区块标题右侧：只有已出结论时出现，避免误点 */
.ai-regen {
  margin-left: var(--sp-2);
  vertical-align: baseline;
}
.ai-src {
  display: inline-block;
  margin-top: var(--sp-1);
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.preview {
  margin-top: var(--sp-3);
  background: var(--ink-light);
  border: 1px solid var(--cmp-review-ok-border);
  border-radius: var(--radius-xs);
  padding: var(--sp-2) var(--sp-4);
  font-size: var(--fs-base);
  color: var(--ink-mid);
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  flex-wrap: wrap;
}
.preview b {
  font-size: var(--fs-title);
}
/* 「仍缺核心字段」提示条：与上一条预估同一处，但要让人一眼看出是拦路信息 */
.preview--warn {
  margin-top: var(--sp-2);
  background: var(--ochre-light, #f6ecd8);
  border-color: var(--ochre, #b98b3f);
  color: var(--ink-mid);
  font-size: var(--fs-sm, 13px);
}
.tag-ok {
  color: var(--ink-mid);
  background: var(--surface);
  border: 1px solid var(--ink-mid);
  border-radius: var(--radius-xs);
  padding: var(--sp-1) var(--sp-2);
  font-size: var(--fs-xs);
}
.est-note {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}

/* ===== ⑤ 提交反馈条 ===== */
.result-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  background: var(--surface);
  border: 1px solid var(--line);
  border-left: 4px solid var(--ink-mid);
  border-radius: var(--radius-md);
  padding: var(--sp-3) var(--sp-4);
  margin-bottom: var(--sp-3);
  flex-wrap: wrap;
}
.result-bar .rk {
  font-weight: bold;
  color: var(--ink-mid);
}
.result-bar .rv {
  color: var(--text-sub-strong);
  font-size: var(--fs-base);
}
.result-bar b {
  color: var(--ink-mid);
}

/* ===== ⑥ 底部操作 ===== */
/* 页面根为 flex 列 + min-height：内容不足一屏时 margin-top: auto 把底栏顶到底部，
   不再浮在页面中部（data-v 作用域元素浮中部问题）；内容超长时 sticky 仍吸底可见。
   注意 min-height 必须减掉同层前面的面包屑与隐藏 h1（21 + 12 + 1 = 34px）——
   main 的 content box 高度里已经含了它们，不减就会恒多撑 34px，表现是
   「还没进入复核」就冒出一条页面滚动条，且底栏被推进 main 的 84px 底部留白里。
   实测 1440×900 与 1366×768 都是溢出 33px（未进入复核时） */

.footer-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-4);
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  padding: var(--sp-3) 20px;
  flex-wrap: wrap;
  /* 吸底：对照区很长，关闭 / 提交入口始终可见，不必滚到底 */
  position: sticky;
  bottom: 0;
  margin-top: auto;
  z-index: 3;
  box-shadow: var(--shadow-hover-up);
}
.footer-bar .tip {
  flex: 1;
  min-width: 240px;
}
.btns {
  display: flex;
  gap: 10px;
}

@media (max-width: 1200px) {
  .compare,
  .raw-grid {
    grid-template-columns: 1fr;
  }
}
</style>

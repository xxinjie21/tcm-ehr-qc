<template>
  <div class="mine-page">
    <!-- 词典维护页：沿用原「我的词典」页的整套版式与交互（页头类型行 + 卡内表格 + 行内新增 + AI 补词建议），
         只把数据源从"本地 localStorage 副本 + 提交提案"换成"直接读写组内词典、保存即生效"。
         2026-11-18 精简方案：提案审核下线，组员只读，组长/管理员在此维护。 -->
    <div class="dict-head">
      <span class="dh-label">术语类型</span>
      <el-radio-group v-model="typeKey" size="small" aria-label="术语类型">
        <el-radio-button v-for="t in TYPE_OPTIONS" :key="t.value" :value="t.value">
          {{ t.label }}
        </el-radio-button>
      </el-radio-group>
      <el-button size="small" plain @click="$router.push({ path: '/dictionary', query: { type: typeKey } })">
        返回术语词典
      </el-button>
      <span class="tip head-meta">
        {{ canWrite ? '组内词典（可编辑，保存即生效）' : '组内词典（只读）' }}
        <template v-if="version"> · 版本 {{ versionLabel }}</template>
      </span>
    </div>

    <PanelCard title="本组词典" class="mine-card">
      <div class="tip" style="margin-bottom: var(--sp-2)">
        这是本组自己的词典层（叠加在系统默认词典之上，同标准词以本组为准）。
        <template v-if="canWrite">
          改完点「保存改动」直接写入并立即生效，不再走提案审核。
        </template>
        <template v-else>
          你只能查看；需要补词请把词发给组长或管理员。
        </template>
      </div>
      <div class="rv-row">
        <el-button size="small" :loading="baselineLoading" @click="loadFromServer">
          重新加载
        </el-button>
        <el-button
          v-if="canWrite"
          size="small"
          @click="$router.push({ path: '/dictionary/import', query: { type: typeKey, from: 'manage' } })"
        >
          批量导入文件
        </el-button>
        <el-button v-if="canWrite" size="small" :loading="exporting" @click="doExport">
          导出本组
        </el-button>
        <el-button
          v-if="canWrite"
          size="small"
          type="primary"
          :loading="submittingProposal"
          :disabled="!dirty || !localTerms.length"
          @click="doSave"
        >保存改动</el-button>
        <el-button
          v-if="canWrite && draftCount"
          size="small"
          :loading="migrating"
          @click="migrateDrafts"
        >迁移本地草稿（{{ draftCount }}）</el-button>
      </div>
      <div class="rv-meta">
        共 {{ localTerms.length }} 条<template v-if="localLoadedAt"> · 读取于 {{ localLoadedAt }}</template>
        <span v-if="dirty" class="rv-dirty">有未保存的改动</span>
        <span v-else> · 与组内词典一致</span>
      </div>
      <!-- 等高链：词条表吃掉卡内剩余高度（height="100%"，行多时表体内滚） -->
      <div class="fill-table">
        <el-table :data="localPaged" border size="small" height="100%"
          :empty-text="localTerms.length ? '' : '本组还没有词条：用下方行内新增，或点「批量导入文件」'">
        <el-table-column prop="standardTerm" label="标准词" min-width="160" />
        <el-table-column label="别名" min-width="200">
          <template #default="{ row }">
            <el-tag v-for="a in row.aliases" :key="a" size="small" effect="plain"
              style="margin-right: 6px">{{ a }}</el-tag>
            <span v-if="!row.aliases?.length" class="tip">—</span>
          </template>
        </el-table-column>
        <el-table-column v-if="canWrite" label="操作" width="90">
          <template #default="{ row }">
            <el-button link type="danger" size="small" @click="removeLocalTerm(row.standardTerm)">
              删除
            </el-button>
          </template>
        </el-table-column>
      </el-table>
      </div>
      <div v-if="localTerms.length > LOCAL_PAGE_SIZE" class="rv-pager">
        <el-button size="small" :disabled="localPage <= 1" @click="localPage--">上一页</el-button>
        <span class="tip">{{ localPage }} / {{ localPageCount }}</span>
        <el-button size="small" :disabled="localPage >= localPageCount" @click="localPage++">
          下一页
        </el-button>
      </div>
      <div v-if="canWrite" class="rv-add">
        <el-input v-model="newTerm" placeholder="标准词" style="width: 150px" size="small" />
        <el-input v-model="newAliases" placeholder="别名，多个用「、」分隔（可选）" style="width: 230px" size="small" />
        <el-button size="small" :disabled="!newTerm.trim()" @click="addLocalTerm">加入词典</el-button>
        <!-- AI 补词建议：拿不准一个词该「新建标准词」还是「挂到某个已有标准词当别名」时，
             先让 AI 判一遍。采纳后只回填上面的输入框，不直接入库 —— 仍由人工核对。 -->
        <el-button
          size="small"
          type="primary"
          plain
          :loading="suggestLoading"
          :disabled="!addSuggestWords.length"
          @click="askAddSuggest"
        >AI 建议</el-button>
        <span class="tip">加入列表后点上方「保存改动」才写入组内词典</span>
      </div>

      <!-- AI 建议结果：只出候选、不落库。字段与批量导入页的建议面板一致
           （原文 / 建议动作 / 标准词 / 依据），采用后回填输入框，人工核对再入库。 -->
      <div v-if="suggestions.length" class="ai-suggest">
        <div class="as-head">
          <span class="as-title">AI 补词建议（{{ suggestions.length }} 条）</span>
          <span class="tip">{{ suggestNote }}</span>
        </div>
        <el-table :data="suggestions" border size="small" max-height="320">
          <el-table-column prop="original" label="原文" min-width="120" />
          <el-table-column label="建议动作" width="120">
            <template #default="{ row }">
              <el-select v-model="row.action" size="small">
                <el-option label="挂别名" value="alias" />
                <el-option label="新建标准词" value="new" />
                <el-option label="忽略" value="ignore" />
                <el-option label="待判断" value="unknown" />
              </el-select>
            </template>
          </el-table-column>
          <el-table-column label="标准词" min-width="150">
            <template #default="{ row }">
              <el-input
                v-model="row.standardTerm"
                size="small"
                :disabled="row.action === 'ignore' || row.action === 'unknown'"
                placeholder="填标准词"
              />
            </template>
          </el-table-column>
          <el-table-column label="依据" min-width="220">
            <template #default="{ row }">
              <span class="as-reason">{{ row.reason || '—' }}</span>
              <el-tag
                v-if="row.source === 'model'"
                size="small"
                type="warning"
                effect="plain"
                class="as-tag"
              >AI 生成</el-tag>
              <el-tag v-else-if="row.source === 'dict'" size="small" effect="plain" class="as-tag">
                词表命中
              </el-tag>
            </template>
          </el-table-column>
        </el-table>
        <div class="as-foot">
          <el-button size="small" type="primary" :disabled="!confirmable.length" @click="applyAddSuggest">
            采用结果（{{ confirmable.length }} 条）
          </el-button>
          <el-button size="small" @click="suggestions = []">关闭</el-button>
          <span class="tip">采用后会填回上方输入框，核对无误再点「加入词典」</span>
        </div>
      </div>
    </PanelCard>

    <!-- 归档版本：与算法一致的分档说明，回滚直接覆盖当前层（回滚前先自动归档） -->
    <PanelCard title="归档版本" class="mine-card archive-card">
      <div class="rv-row">
        <el-button size="small" :loading="archivesLoading" @click="loadArchives">刷新</el-button>
        <span class="tip">
          每次保存 / 导入都会留一份快照：正式 5 份，单条编辑与草稿迁移各 10 份（分开计）。
          回滚是直接覆盖当前层，回滚前的状态会先自动归档。
        </span>
      </div>
      <div style="margin-top: var(--sp-2)">
        <el-table :data="archives" border size="small" max-height="240"
          empty-text="暂无归档版本：第一次保存后自动生成">
          <el-table-column prop="versionNo" label="版本" width="80" />
          <el-table-column label="来源" width="110">
            <template #default="{ row }">{{ sourceLabel(row.proposalId) }}</template>
          </el-table-column>
          <el-table-column label="词条数" width="90">
            <template #default="{ row }">{{ row.termCount ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="时间" min-width="150">
            <template #default="{ row }">{{ fmtTime(row.mergeTime) }}</template>
          </el-table-column>
          <el-table-column prop="mergeUserId" label="操作人" width="120" />
          <el-table-column prop="comment" label="备注" min-width="140" show-overflow-tooltip />
          <el-table-column label="快照" width="90">
            <template #default="{ row }">
              <el-tag size="small" :type="row.snapshotPresent ? 'success' : 'info'" effect="plain">
                {{ row.snapshotPresent ? '可用' : '已清理' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column v-if="canWrite" label="操作" width="90" fixed="right">
            <template #default="{ row }">
              <el-button link type="warning" size="small" :disabled="!row.snapshotPresent"
                @click="doRollback(row)">回滚</el-button>
            </template>
          </el-table-column>
        </el-table>
      </div>
    </PanelCard>
  </div>
</template>

<script setup>
// 词典维护页：在「我的词典」页原有交互之上改数据源。
//
// 保留：页头类型行、卡内词条表格 + 分页、行内新增（含"归属冲突"确认）、删除、
//       AI 补词建议（runTermSuggest → 只出候选、人工确认后回填输入框）。
// 替换：localStorage 副本 → 直接读写组内词典（GET /dictionary/terms scope=org，
//       保存走 POST /dictionary/terms/batch 整层覆盖），提案提交下线。
import { ref, computed, watch, onMounted } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import PanelCard from '@/components/PanelCard.vue'
import {
  getTerms, saveTerms, exportTerms, listArchives, rollbackArchive, archiveDraft
} from '@/api/dictionary'
import { runTermSuggest } from '@/api/ai'
import { confirmBox } from '@/utils/confirm'
import { useUserStore } from '@/stores/user'
import { splitAliases } from '@/utils/terms'

const route = useRoute()
const userStore = useUserStore()

// 术语类型的中文标签（与后端 EntityTypes.dictKeys() 同源，键名须与后端 type 参数一致）
const TYPE_LABELS = {
  disease: '疾病',
  pattern: '证候',
  symptom: '症状',
  herb: '中药',
  formula: '方剂',
  tongue: '舌象',
  pulse: '脉象',
  cause: '病因'
}
const TYPE_OPTIONS = Object.keys(TYPE_LABELS).map((v) => ({ value: v, label: TYPE_LABELS[v] }))

// 类型默认跟随来源（query.type），缺失或非法回落首项；页内仍可自由改
const qType = String(route.query.type || '')
const typeKey = ref(TYPE_OPTIONS.some((t) => t.value === qType) ? qType : TYPE_OPTIONS[0].value)
const typeLabel = (v) => (TYPE_LABELS[v] || v)

/** 写权限：管理员 / 组织所有者（与后端 requireDictWrite 同口径） */
const canWrite = computed(() => userStore.canManageDictionary)

// ---- 组内词典（原「个人词典（本地）」，现在直接是后端组织层）----
const LOCAL_PAGE_SIZE = 20

const localTerms = ref([])
/** 读取时间，给 rv-meta 一个"这份数据是刚拿的"依据 */
const localLoadedAt = ref('')
/** 加载时的快照（JSON 串），用于判断有没有未保存的改动 */
const originJson = ref('[]')
/** 该层当前版本；保存时作为 expectedVersion，被别人改过会 4091 */
const version = ref('')
const baselineLoading = ref(false)
const submittingProposal = ref(false)
const exporting = ref(false)
const newTerm = ref('')
const newAliases = ref('')
const localPage = ref(1)

const versionLabel = computed(() => (version.value ? String(version.value).slice(-8) : ''))
const byTerm = (a, b) => String(a.standardTerm).localeCompare(String(b.standardTerm), 'zh')
const dirty = computed(() =>
  JSON.stringify(localTerms.value.slice().sort(byTerm)) !== originJson.value)

const localPageCount = computed(() =>
  Math.max(1, Math.ceil(localTerms.value.length / LOCAL_PAGE_SIZE)))
const localPaged = computed(() => {
  const from = (localPage.value - 1) * LOCAL_PAGE_SIZE
  return localTerms.value.slice(from, from + LOCAL_PAGE_SIZE)
})

/** 读组内词典整份（不传 page = 全部命中），同时拿到该层版本 */
const loadFromServer = async () => {
  baselineLoading.value = true
  try {
    const res = await getTerms({ type: typeKey.value, scope: 'org' })
    localTerms.value = (res.data?.terms || []).map((t) => ({
      standardTerm: t.standardTerm,
      aliases: [...(t.aliases || [])]
    }))
    version.value = res.data?.version || ''
    localLoadedAt.value = new Date().toLocaleString()
    originJson.value = JSON.stringify(localTerms.value.slice().sort(byTerm))
    localPage.value = 1
    suggestions.value = []
  } catch {
    // 拦截器已提示；列表保留上一次的内容，避免"读失败就把表清空"
  } finally {
    baselineLoading.value = false
  }
}

/** 纯前端改动（新增 / 删除）只标 dirty，落库统一走「保存改动」 */
const touch = () => {
  // dirty 是 computed，这里不需要额外状态；留空以保持调用点语义清晰
}

/**
 * 手动新增一条（原逻辑保留：两种重名都拦）。
 *
 * ① 同标准词已存在 → 直接拒绝；
 * ② 该词已是另一条的别名（归属冲突）→ 问一句，同意后把它从原别名里摘出来、提为独立标准词。
 */
const addLocalTerm = async () => {
  const t = newTerm.value.trim()
  if (!t) return
  if (localTerms.value.some((x) => x.standardTerm === t)) {
    ElMessage.warning('组内词典里已有该标准词')
    return
  }
  const owner = localTerms.value.find((x) => (x.aliases || []).includes(t))
  if (owner && !(await confirmBox(
    `「${t}」当前是「${owner.standardTerm}」的别名。提为独立标准词吗？`
    + '（会同时把它从原别名里移除，避免同一个词两边都要）',
    '归属冲突', { type: 'warning', confirmButtonText: '提为标准词', cancelButtonText: '取消' }
  ))) {
    return
  }
  if (owner) owner.aliases = owner.aliases.filter((a) => a !== t)
  localTerms.value.push({
    standardTerm: t,
    aliases: splitAliases(newAliases.value, t)
  })
  touch()
  newTerm.value = ''
  newAliases.value = ''
  // 跳到新条目所在页，否则"加了却看不到"会让人以为没加成功
  localPage.value = localPageCount.value
}

const removeLocalTerm = (std) => {
  localTerms.value = localTerms.value.filter((x) => x.standardTerm !== std)
  touch()
}

/** 保存：整层覆盖（一次归档 + 一次重建索引），删词也在这里生效 */
const doSave = async () => {
  if (!localTerms.value.length) {
    ElMessage.warning('词表为空：至少保留 1 条')
    return
  }
  // 1. 删词要能看见：整层覆盖会把"本地已删、词表里还有"的词一起删掉
  let serverTotal = null
  try {
    const r = await getTerms({ type: typeKey.value, page: 1, size: 1, scope: 'org' })
    serverTotal = r.data?.total ?? null
  } catch {
    // 取不到就不硬算：确认框退化成只报本次条数
  }
  const nextCount = localTerms.value.length
  const shrink = serverTotal == null ? 0 : serverTotal - nextCount
  const head = serverTotal == null
    ? `将把 ${nextCount} 条词条整份写入组内词典。`
    : `组内词典将由 ${serverTotal} 条变为 ${nextCount} 条`
      + (shrink > 0 ? `（净删除 ${shrink} 条）` : '') + '。'
  if (!(await confirmBox(head + '保存后立即生效并生成一份归档，确定保存？', '保存词典', {
    type: shrink > 0 ? 'warning' : 'info',
    confirmButtonText: '保存', cancelButtonText: '取消'
  }))) {
    return
  }
  submittingProposal.value = true
  try {
    const res = await saveTerms({
      type: typeKey.value,
      layer: 'org',
      entries: localTerms.value.map((t) => ({
        standardTerm: t.standardTerm,
        aliases: t.aliases || []
      })),
      expectedVersion: version.value
    })
    version.value = res.data?.version || version.value
    originJson.value = JSON.stringify(localTerms.value.slice().sort(byTerm))
    ElMessage.success(res.msg || `已保存 ${nextCount} 条并立即生效`)
    loadArchives()
  } catch {
    // 拦截器已提示（含 4091「词典已被他人修改，请刷新后重试」）
  } finally {
    submittingProposal.value = false
  }
}

/** 导出本组整份词表（JSON），用于备份 / 交接 */
const doExport = async () => {
  exporting.value = true
  try {
    const res = await exportTerms({ type: typeKey.value, layer: 'org' })
    const blob = new Blob([JSON.stringify(res.data || [], null, 2)], {
      type: 'application/json;charset=utf-8'
    })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `${typeLabel(typeKey.value)}词典-组内-${new Date().toISOString().slice(0, 10)}.json`
    a.click()
    URL.revokeObjectURL(url)
    ElMessage.success(`已导出 ${(res.data || []).length} 条`)
  } catch {
    // 拦截器已提示
  } finally {
    exporting.value = false
  }
}

// ---- 本地草稿（旧版 dict.local.{org}.{type}）：只能迁移进归档 ----
const DRAFT_PREFIX = 'dict.local.'
const drafts = ref([])
const draftCount = ref(0)
const migrating = ref(false)

const scanDrafts = () => {
  const out = []
  for (let i = 0; i < localStorage.length; i += 1) {
    const key = localStorage.key(i)
    if (!key || !key.startsWith(DRAFT_PREFIX)) continue
    const rest = key.slice(DRAFT_PREFIX.length)
    const dot = rest.lastIndexOf('.')
    if (dot < 0) continue
    try {
      const obj = JSON.parse(localStorage.getItem(key) || '{}')
      const terms = Array.isArray(obj.terms) ? obj.terms : []
      if (!terms.length) continue
      out.push({ key, org: rest.slice(0, dot) || 'base', type: rest.slice(dot + 1), terms })
    } catch {
      // 坏 JSON 跳过：迁不动，也不该因为它阻塞整页
    }
  }
  drafts.value = out
  draftCount.value = out.reduce((s, d) => s + d.terms.length, 0)
}

const migrateDrafts = async () => {
  if (!(await confirmBox(
    `把 ${drafts.value.length} 份本地草稿（共 ${draftCount.value} 条）迁移进归档？`
    + '只写归档快照留痕，不会覆盖当前词典。',
    '迁移本地草稿', { type: 'info' }))) {
    return
  }
  migrating.value = true
  try {
    let ok = 0
    for (const d of [...drafts.value]) {
      try {
        await archiveDraft({
          type: d.type,
          layer: d.org === 'base' ? 'base' : 'org',
          orgId: d.org === 'base' ? '' : d.org,
          note: '本地草稿迁移（词典维护页）',
          entries: d.terms.map((t) => ({
            standardTerm: t.standardTerm,
            aliases: t.aliases || []
          }))
        })
        localStorage.removeItem(d.key)
        ok += d.terms.length
      } catch {
        // 单份失败不影响其余
      }
    }
    ElMessage.success(`已迁移 ${ok} 条`)
    scanDrafts()
    loadArchives()
  } finally {
    migrating.value = false
  }
}

// ---- 归档版本 ----
const archives = ref([])
const archivesLoading = ref(false)

const loadArchives = async () => {
  archivesLoading.value = true
  try {
    const res = await listArchives({ type: typeKey.value })
    archives.value = res.data || []
  } catch {
    archives.value = []
  } finally {
    archivesLoading.value = false
  }
}

/** proposal_id 列在精简后承载来源标记（NULL = 正式写入） */
const sourceLabel = (pid) => {
  if (!pid) return '正式写入'
  if (pid === 'EDIT') return '单条编辑'
  if (pid === 'DRAFT-MIGRATE') return '草稿迁移'
  if (pid === 'PRE-ROLLBACK') return '回滚前'
  return '历史提案'
}
const fmtTime = (t) => (t ? String(t).replace('T', ' ').slice(0, 16) : '—')

const doRollback = async (row) => {
  if (!(await confirmBox(
    `把「${typeLabel(typeKey.value)}」组内词典回滚到归档 v${row.versionNo}？`
    + '当前内容会先自动归档一份，之后仍可回滚回来。',
    '版本回滚', { type: 'warning' }))) {
    return
  }
  try {
    const res = await rollbackArchive(row.versionNo, { type: typeKey.value, layer: 'org' })
    ElMessage.success(res.msg || `已回滚到 v${row.versionNo}`)
    loadFromServer()
    loadArchives()
  } catch {
    // 拦截器已提示（含「快照已被清理」）
  }
}

// ---- AI 补词建议（与批量导入页同一套：只出候选，人工确认后才录入）----
// 复用后端 termsuggest：按字面相似度从现有词表召回候选，再让 LLM 判断
// 「挂别名 / 新建标准词 / 忽略」。判定不进归一链路，只作人工录入前的参考。
const suggestions = ref([])
const suggestLoading = ref(false)
const suggestNote = ref('')

/** 送给 AI 的原文 = 标准词 + 别名，按输入顺序、去重去空 */
const addSuggestWords = computed(() => {
  const out = []
  const push = (s) => {
    const v = String(s || '').trim()
    if (v && !out.includes(v)) out.push(v)
  }
  push(newTerm.value)
  for (const a of splitAliases(newAliases.value, newTerm.value)) push(a)
  return out
})

/** 可采用的条目：动作是挂别名或新建，且标准词非空 */
const confirmable = computed(() =>
  suggestions.value.filter(
    (s) => (s.action === 'alias' || s.action === 'new') && String(s.standardTerm || '').trim()
  )
)

/** 向 AI 要建议；失败或不可用都不影响手动录入那条路 */
const askAddSuggest = async () => {
  const words = addSuggestWords.value
  if (!words.length) return
  suggestLoading.value = true
  suggestions.value = []
  try {
    const reply = await runTermSuggest({ terms: words, termType: typeKey.value })
    const list = reply?.termSuggestions || []
    if (!list.length) {
      ElMessage.warning('AI 没有返回建议，请稍后重试')
      return
    }
    suggestions.value = list.map((s) => ({ ...s, aliases: s.aliases || [] }))
    suggestNote.value = reply.llmAvailable
      ? 'AI 建议仅供参考，标「AI 生成」的条目未经权威词表校验。'
      : 'AI 不可用，以下是词表中字面相近的候选，需人工判断。'
  } catch (e) {
    ElMessage.warning(e?.message || 'AI 建议生成失败')
  } finally {
    suggestLoading.value = false
  }
}

/**
 * 采纳建议 → 回填「标准词 / 别名」输入框（**不直接入库**）。
 *
 * 主标准词优先取判为「新建」的那条；若全判成「挂别名」，则取第一条命中的标准词，
 * 它对应的原文本身就成了别名。其余各条的原文与其别名一并收作别名。
 */
const applyAddSuggest = () => {
  const rows = confirmable.value
  if (!rows.length) return
  const main = rows.find((r) => r.action === 'new') || rows[0]
  const std = String(main.standardTerm || '').trim()
  if (!std) return
  const aliasSet = []
  for (const r of rows) {
    if (r === main) {
      if (r.action === 'alias') aliasSet.push(r.original)
    } else {
      aliasSet.push(r.original)
    }
    for (const a of r.aliases || []) aliasSet.push(a)
  }
  const aliases = [...new Set(aliasSet.map((s) => String(s).trim()).filter((s) => s && s !== std))]
  newTerm.value = std
  newAliases.value = aliases.join('、')
  suggestions.value = []
  ElMessage.success('已把建议填回输入框，核对无误后点「加入词典」')
}

// 切术语类型：换一份组内词典重读，同时刷新归档与回填态
watch(typeKey, () => {
  localPage.value = 1
  loadFromServer()
  loadArchives()
})

onMounted(() => {
  scanDrafts()
  loadFromServer()
  loadArchives()
})
</script>

<style scoped>
/* 页面撑到主区底部（与 theme.css .page-fill 同口径：100vh−顶栏/面包屑/内边距）。
   根节点除卡片外还有页头行与弹窗，故不能直接套 .page-fill（它的 > :first-child
   会把页头拉满）——这里显式让卡片 flex:1、页头行固定。 */
.mine-page {
  display: flex;
  flex-direction: column;
  min-height: calc(100vh - 186px);
  gap: var(--sp-3);
}
.mine-card {
  flex: 1 1 auto;
  display: flex;
  flex-direction: column;
  min-height: 0;
}
/* 归档卡固定在下方，别和主表抢高度 */
.archive-card {
  flex: 0 0 auto;
}
.mine-card :deep(.panel-bd) {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: auto;
}
/* 词条表吃满卡内剩余高度 */
.fill-table {
  flex: 1 1 auto;
  min-height: 0;
  margin-top: var(--sp-3);
}

/* 术语类型行：与词典页页头同款（radio-group + 返回键） */
.dict-head {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
}
.dh-label {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.head-meta {
  margin-left: auto;
}

.rv-row {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  flex-wrap: wrap;
}
.rv-meta {
  margin-top: var(--sp-2);
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.rv-dirty {
  color: var(--ochre-text);
  margin-left: var(--sp-2);
}
.rv-pager {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  /* 2026-11-17：与 .el-pagination 同口径，表格到分页统一留 --sp-3 */
  margin-top: var(--sp-3);
}
.rv-add {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  margin-top: var(--sp-2);
  flex-wrap: wrap;
}

/* AI 补词建议：候选表 + 逐条确认。与批量导入页的建议面板同款（字段与配色一致），
   便于在「导入」与「手动录入」两个入口之间保持一致的操作预期。 */
.ai-suggest {
  margin-top: var(--sp-3);
  padding: var(--sp-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--ochre-surface);
}
.as-head {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: var(--sp-2);
  margin-bottom: var(--sp-2);
}
.as-title {
  font-size: var(--fs-base);
  color: var(--ink);
}
.as-reason {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.as-tag { margin-left: var(--sp-1); }
.as-foot {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--sp-2);
  margin-top: var(--sp-2);
}
</style>

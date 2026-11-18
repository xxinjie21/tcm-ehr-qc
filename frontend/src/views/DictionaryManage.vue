<template>
  <div class="mine-page">
    <!-- 词典维护页：沿用原「我的词典」页的版式（页头类型行 + 卡内表格 + 行内新增），
         只把语义改成"直接改组内词典并保存"。2026-11-18 精简方案：提案与本地个人词典下线。 -->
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
        {{ canWrite ? '本组词典（组长/管理员可改，保存即生效）' : '本组词典（只读）' }}
        <template v-if="version"> · 版本 {{ versionLabel }}</template>
      </span>
    </div>

    <PanelCard title="本组词典" class="mine-card">
      <div class="tip" style="margin-bottom: var(--sp-2)">
        改完点「保存改动」直接写入组内词典并立即生效（不再走提案，也不需要等审核）。
        单条增删改也可以直接在「术语词典」页的表格里做。
      </div>
      <div class="rv-row">
        <el-button size="small" :loading="loading" @click="load">刷新</el-button>
        <el-button v-if="canWrite" size="small"
          @click="$router.push({ path: '/dictionary/import', query: { type: typeKey, from: 'manage' } })">
          批量导入文件
        </el-button>
        <el-button v-if="canWrite" size="small" :loading="exporting" @click="doExport">
          导出本组
        </el-button>
        <el-button v-if="canWrite" size="small" type="primary" :loading="saving"
          :disabled="!dirty" @click="doSave">
          保存改动
        </el-button>
        <el-button v-if="canWrite && draftCount" size="small" :loading="migrating" @click="migrateDrafts">
          迁移本地草稿（{{ draftCount }}）
        </el-button>
      </div>
      <div class="rv-meta">
        共 {{ rows.length }} 条
        <template v-if="dirty"><span class="rv-dirty">有未保存的改动</span></template>
        <template v-else> · 与组内词典一致</template>
      </div>
      <div class="fill-table">
        <el-table :data="paged" border size="small" height="100%"
          :empty-text="loading ? '' : '本组还没有词条：用下方行内新增，或点「批量导入文件」'">
          <el-table-column prop="standardTerm" label="标准词" min-width="160" />
          <el-table-column label="别名" min-width="220">
            <template #default="{ row }">
              <el-tag v-for="a in row.aliases" :key="a" size="small" effect="plain"
                style="margin-right: 6px">{{ a }}</el-tag>
              <span v-if="!row.aliases?.length" class="tip">—</span>
            </template>
          </el-table-column>
          <el-table-column v-if="canWrite" label="操作" width="90">
            <template #default="{ row }">
              <el-button link type="danger" size="small" @click="removeRow(row.standardTerm)">
                删除
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </div>
      <div v-if="rows.length > PAGE_SIZE" class="rv-pager">
        <el-button size="small" :disabled="page <= 1" @click="page--">上一页</el-button>
        <span class="tip">{{ page }} / {{ pageCount }}</span>
        <el-button size="small" :disabled="page >= pageCount" @click="page++">下一页</el-button>
      </div>
      <div v-if="canWrite" class="rv-add">
        <el-input v-model="newTerm" placeholder="标准词" style="width: 150px" size="small" />
        <el-input v-model="newAliases" placeholder="别名，多个用「、」分隔（可选）"
          style="width: 230px" size="small" />
        <el-button size="small" :disabled="!newTerm.trim()" @click="addRow">加入列表</el-button>
        <span class="tip">加入后点上方「保存改动」才写入组内词典</span>
      </div>
    </PanelCard>

    <PanelCard title="归档版本" class="mine-card archive-card">
      <div class="rv-row">
        <el-button size="small" :loading="archivesLoading" @click="loadArchives">刷新</el-button>
        <span class="tip">
          每次保存 / 导入都会留一份快照：正式 5 份，单条编辑与草稿迁移各 10 份（分开计）。
          回滚是直接覆盖当前层，回滚前的状态会先自动归档。
        </span>
      </div>
      <div class="fill-table">
        <el-table :data="archives" border size="small" height="100%"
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
// 词典维护页：组内词典的整层编辑（加入 / 删除 / 保存）+ 批量导入入口 + 归档回滚 + 草稿迁移。
//
// 沿用原「我的词典」页的版式与组件（dict-head / PanelCard / fill-table / rv-add / 分页），
// 但逻辑重写：原来改的是 localStorage 副本、提交提案等审核；现在直接改组内词典并保存，
// 保存走 POST /dictionary/terms/batch（一次归档 + 一次重建索引）。
import { ref, computed, watch, onMounted } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import PanelCard from '@/components/PanelCard.vue'
import {
  getTerms, saveTerms, exportTerms, listArchives, rollbackArchive, archiveDraft
} from '@/api/dictionary'
import { confirmBox } from '@/utils/confirm'
import { useUserStore } from '@/stores/user'

const userStore = useUserStore()
const route = useRoute()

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
const typeLabel = (v) => TYPE_LABELS[v] || v

const typeKey = ref(TYPE_OPTIONS.some((t) => t.value === route.query.type)
  ? route.query.type
  : TYPE_OPTIONS[0].value)

/** 写权限：管理员 / 组织所有者（与后端 requireDictWrite 同口径） */
const canWrite = computed(() => userStore.canManageDictionary)

// ===== 组内词典（表格数据）=====
const PAGE_SIZE = 20
const page = ref(1)
const rows = ref([])
/** 加载时的快照（JSON 串），用来判断"有没有未保存的改动" */
const originJson = ref('[]')
const version = ref('')
const loading = ref(false)
const saving = ref(false)
const exporting = ref(false)

const versionLabel = computed(() => (version.value ? String(version.value).slice(-8) : ''))
const dirty = computed(() => JSON.stringify(rows.value.slice().sort(byTerm)) !== originJson.value)
const pageCount = computed(() => Math.max(1, Math.ceil(rows.value.length / PAGE_SIZE)))
const paged = computed(() => rows.value.slice((page.value - 1) * PAGE_SIZE, page.value * PAGE_SIZE))

const byTerm = (a, b) => String(a.standardTerm).localeCompare(String(b.standardTerm), 'zh')

/** 读组内词典整份（不传 page = 全部命中），同时拿到该层版本 */
const load = async () => {
  loading.value = true
  try {
    const res = await getTerms({ type: typeKey.value, scope: 'org' })
    rows.value = (res.data?.terms || []).map((t) => ({
      standardTerm: t.standardTerm,
      aliases: [...(t.aliases || [])]
    }))
    version.value = res.data?.version || ''
    originJson.value = JSON.stringify(rows.value.slice().sort(byTerm))
    page.value = 1
  } catch {
    rows.value = []
    version.value = ''
    // 拦截器已提示
  } finally {
    loading.value = false
  }
}

const splitAliases = (text) => String(text || '')
  .split(/[,，;；、\n\r\t]+/)
  .map((s) => s.trim())
  .filter(Boolean)

const newTerm = ref('')
const newAliases = ref('')

const addRow = () => {
  const std = newTerm.value.trim()
  if (!std) return
  if (rows.value.some((r) => r.standardTerm === std)) {
    ElMessage.warning(`「${std}」已在本组词典里，直接改它的别名即可`)
    return
  }
  rows.value.push({ standardTerm: std, aliases: splitAliases(newAliases.value) })
  newTerm.value = ''
  newAliases.value = ''
  // 跳到新条目所在页，否则"加了却看不到"会让人以为没加成功
  page.value = pageCount.value
}

const removeRow = (std) => {
  rows.value = rows.value.filter((r) => r.standardTerm !== std)
}

/** 保存：整层覆盖。冲突（4091）由后端拦，前端只负责提示刷新 */
const doSave = async () => {
  if (!rows.value.length) {
    ElMessage.warning('词表为空：至少保留 1 条')
    return
  }
  saving.value = true
  try {
    const res = await saveTerms({
      type: typeKey.value,
      layer: 'org',
      entries: rows.value.map((r) => ({ standardTerm: r.standardTerm, aliases: r.aliases })),
      expectedVersion: version.value
    })
    version.value = res.data?.version || version.value
    originJson.value = JSON.stringify(rows.value.slice().sort(byTerm))
    ElMessage.success(`已保存 ${rows.value.length} 条并立即生效`)
    loadArchives()
  } catch {
    // 拦截器已提示（含 4091「词典已被他人修改」）
  } finally {
    saving.value = false
  }
}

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

// ===== 本地草稿：旧版 dict.local.{org}.{type}，只能迁移进归档 =====
const DRAFT_PREFIX = 'dict.local.'
const draftCount = ref(0)
const drafts = ref([])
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

// ===== 归档 =====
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
    load()
    loadArchives()
  } catch {
    // 拦截器已提示（含「快照已被清理」）
  }
}

watch(typeKey, () => {
  load()
  loadArchives()
})

onMounted(() => {
  scanDrafts()
  load()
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
  max-height: 34vh;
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
  margin-top: var(--sp-3);
}
.rv-add {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  margin-top: var(--sp-2);
  flex-wrap: wrap;
}
</style>

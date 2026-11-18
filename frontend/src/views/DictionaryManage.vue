<template>
  <div class="dm-page">
    <!-- 页头：一句话交代这一页只做三件"批量"的事，单条增删改在术语词典页里。 -->
    <div class="dm-guide">
      <span class="dm-item"><b>批量导入</b>Excel / CSV / JSON 合并写入当前层</span>
      <span class="dm-item"><b>本地草稿</b>旧版个人词典，迁移进归档留痕</span>
      <span class="dm-item"><b>归档版本</b>每次写入留快照，可回滚</span>
      <div class="dm-types">
        <span class="dm-label">术语类型</span>
        <el-radio-group v-model="typeKey" size="small" aria-label="术语类型">
          <el-radio-button v-for="t in TYPE_OPTIONS" :key="t.value" :value="t.value">
            {{ t.label }}
          </el-radio-button>
        </el-radio-group>
      </div>
      <el-button class="dm-action" size="small" plain
        @click="$router.push({ path: '/dictionary', query: { type: typeKey } })">
        返回术语词典
      </el-button>
    </div>

    <el-alert v-if="!canWrite" type="info" :closable="false" show-icon
      title="组员只读：词典的增删改由组长或管理员操作，需要补词请提给组长" />

    <div class="dm-grid">
      <PanelCard title="批量导入 / 导出" class="dm-card">
        <div class="dm-body">
          <p class="tip">
            导入会<b>合并</b>写入当前层：同标准词的别名并入，不会覆盖整份词表。
            写入后自动留一份归档快照，失败会自动回退到导入前（库与索引都退回）。
          </p>
          <div class="dm-row">
            <span class="dm-label">写入层</span>
            <el-radio-group v-model="layer" size="small">
              <el-radio-button value="org">组内词典</el-radio-button>
              <el-radio-button value="base" :disabled="!isAdmin">系统默认词典</el-radio-button>
            </el-radio-group>
          </div>
          <div class="dm-row">
            <el-button type="primary" :disabled="!canWrite"
              @click="$router.push({ path: '/dictionary/import', query: { type: typeKey } })">
              去上传文件
            </el-button>
            <el-button :disabled="!canWrite" :loading="exporting" @click="doExport">
              导出当前层
            </el-button>
          </div>
          <p class="tip">
            当前层版本：<b>{{ version || '未初始化' }}</b>
            <template v-if="indexedVersion && version && indexedVersion !== version">
              · 索引落后（{{ indexedVersion.slice(-8) }}），下次写入会自动重建
            </template>
          </p>
        </div>
      </PanelCard>

      <PanelCard title="本地草稿迁移" class="dm-card">
        <div class="dm-body">
          <p class="tip">
            旧版本把个人词典存在这台电脑的浏览器里（<code>dict.local.*</code>），新版已下线该功能。
            草稿<b>只能迁移进归档</b>留痕，不会覆盖当前词典 —— 要正式生效请走批量导入。
          </p>
          <div v-if="!drafts.length" class="tip">
            没有发现本地草稿：这台电脑上没有旧版留下的个人词典。
          </div>
          <el-table v-else :data="drafts" size="small" border max-height="220">
            <el-table-column label="术语类型" width="110">
              <template #default="{ row }">{{ typeLabel(row.type) }}</template>
            </el-table-column>
            <el-table-column prop="count" label="条数" width="80" />
            <el-table-column prop="org" label="来源组织" min-width="120" />
            <el-table-column label="操作" width="110">
              <template #default="{ row }">
                <el-button link type="primary" size="small" :disabled="!canWrite"
                  @click="migrate(row)">迁移</el-button>
              </template>
            </el-table-column>
          </el-table>
          <div v-if="drafts.length" class="dm-row">
            <el-button :disabled="!canWrite" :loading="migrating" @click="migrateAll">
              全部迁移（{{ draftTotal }} 条）
            </el-button>
          </div>
        </div>
      </PanelCard>
    </div>

    <PanelCard title="归档版本" class="dm-card grow">
      <div class="dm-body">
        <div class="dm-row">
          <el-button size="small" :loading="archivesLoading" @click="loadArchives">刷新</el-button>
          <span class="tip">
            正式快照保留最近 5 份；单条编辑与草稿迁移各保留 10 份（分开计）。
            回滚是<b>直接覆盖</b>当前层，回滚前的状态会先自动归档。
          </span>
        </div>
        <div class="fill-table">
          <el-table :data="archives" border size="small" height="100%"
            empty-text="暂无归档版本：第一次写入后自动生成">
            <el-table-column prop="versionNo" label="版本" width="80" />
            <el-table-column label="来源" width="110">
              <template #default="{ row }">
                <el-tag size="small" effect="plain" :type="sourceTagType(row.proposalId)">
                  {{ sourceLabel(row.proposalId) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="词条数" width="90">
              <template #default="{ row }">{{ row.termCount ?? '—' }}</template>
            </el-table-column>
            <el-table-column label="时间" min-width="150">
              <template #default="{ row }">{{ fmtTime(row.mergeTime) }}</template>
            </el-table-column>
            <el-table-column prop="mergeUserId" label="操作人" width="120" />
            <el-table-column prop="comment" label="备注" min-width="160" show-overflow-tooltip />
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
      </div>
    </PanelCard>
  </div>
</template>

<script setup>
// 词典维护页（2026-11-18 精简方案）：批量导入入口 + 本地草稿迁移 + 归档回滚。
// 单条增删改留在「术语词典」页的表格里（改一个词不需要来这一页）。
import { ref, computed, onMounted, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import PanelCard from '@/components/PanelCard.vue'
import {
  getTerms, listArchives, rollbackArchive, exportTerms, archiveDraft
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
const layer = ref('org')

/** 字典写入口径：管理员任意层，组织所有者只能写本组（与后端 requireDictWrite 一致） */
const canWrite = computed(() => userStore.canManageDictionary)
const isAdmin = computed(() => userStore.isAdmin)

// ===== 版本对账 =====
const version = ref('')
const indexedVersion = ref('')
const exporting = ref(false)

const loadVersion = async () => {
  try {
    // 只取 1 条：要的是响应里的 version / indexedVersion，不是词条本身
    const res = await getTerms({ type: typeKey.value, page: 1, size: 1, scope: layer.value })
    version.value = res.data?.version || ''
    indexedVersion.value = res.data?.indexedVersion || ''
  } catch {
    version.value = ''
    indexedVersion.value = ''
  }
}

const doExport = async () => {
  exporting.value = true
  try {
    const res = await exportTerms({ type: typeKey.value, layer: layer.value })
    const blob = new Blob([JSON.stringify(res.data || [], null, 2)], {
      type: 'application/json;charset=utf-8'
    })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `${typeLabel(typeKey.value)}词典-${layer.value}-${new Date().toISOString().slice(0, 10)}.json`
    a.click()
    URL.revokeObjectURL(url)
    ElMessage.success(`已导出 ${(res.data || []).length} 条`)
  } catch {
    // 拦截器已提示
  } finally {
    exporting.value = false
  }
}

// ===== 本地草稿：旧版 dict.local.{org}.{type} =====
const DRAFT_PREFIX = 'dict.local.'
const drafts = ref([])
const migrating = ref(false)
const draftTotal = computed(() => drafts.value.reduce((s, d) => s + d.count, 0))

/** 扫一遍 localStorage，列出还有内容的草稿（空的不列，避免"迁移 0 条"这种无效操作） */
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
      out.push({
        key,
        org: rest.slice(0, dot) || 'base',
        type: rest.slice(dot + 1),
        count: terms.length,
        terms
      })
    } catch {
      // 坏 JSON 直接跳过：迁移不了，也不该因为一个坏键阻塞整页
    }
  }
  drafts.value = out
}

const migrateOne = async (row, note) => {
  await archiveDraft({
    type: row.type,
    layer: row.org === 'base' ? 'base' : 'org',
    orgId: row.org === 'base' ? '' : row.org,
    note,
    entries: row.terms.map((t) => ({
      standardTerm: t.standardTerm,
      aliases: t.aliases || []
    }))
  })
  // 迁移成功后清掉本地键：否则每次进页面都提示"还有草稿没迁移"
  localStorage.removeItem(row.key)
}

const migrate = async (row) => {
  if (!(await confirmBox(
    `把「${typeLabel(row.type)}」的 ${row.count} 条本地草稿迁移进归档？`
    + '只写归档快照留痕，不会覆盖当前词典。',
    '迁移草稿', { type: 'info' }))) {
    return
  }
  migrating.value = true
  try {
    await migrateOne(row, '本地草稿迁移（单项）')
    ElMessage.success(`已迁移 ${row.count} 条`)
    scanDrafts()
    loadArchives()
  } catch {
    // 拦截器已提示
  } finally {
    migrating.value = false
  }
}

const migrateAll = async () => {
  if (!(await confirmBox(
    `把 ${drafts.value.length} 份草稿（共 ${draftTotal.value} 条）全部迁移进归档？`
    + '只写归档快照，不会覆盖当前词典。',
    '迁移全部草稿', { type: 'info' }))) {
    return
  }
  migrating.value = true
  try {
    let ok = 0
    for (const row of [...drafts.value]) {
      try {
        await migrateOne(row, '本地草稿迁移（批量）')
        ok += row.count
      } catch {
        // 单份失败不影响其余：全部中止会让用户不知道迁了几份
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

/** 归档来源：proposal_id 列在精简后承载来源标记（NULL=正式写入） */
const sourceLabel = (pid) => {
  if (!pid) return '正式写入'
  if (pid === 'EDIT') return '单条编辑'
  if (pid === 'DRAFT-MIGRATE') return '草稿迁移'
  if (pid === 'PRE-ROLLBACK') return '回滚前'
  return '历史提案'
}
const sourceTagType = (pid) => {
  if (!pid) return 'success'
  if (pid === 'EDIT') return 'warning'
  if (pid === 'DRAFT-MIGRATE') return 'info'
  return 'primary'
}

const fmtTime = (t) => (t ? String(t).replace('T', ' ').slice(0, 16) : '—')

const doRollback = async (row) => {
  if (!(await confirmBox(
    `把「${typeLabel(typeKey.value)}」${layer.value === 'base' ? '系统默认' : '组内'}词典`
    + `回滚到归档 v${row.versionNo}？当前内容会先自动归档一份。`,
    '版本回滚', { type: 'warning' }))) {
    return
  }
  try {
    const res = await rollbackArchive(row.versionNo, { type: typeKey.value, layer: layer.value })
    ElMessage.success(res.msg || `已回滚到 v${row.versionNo}`)
    loadVersion()
    loadArchives()
  } catch {
    // 拦截器已提示（含"快照已被清理"）
  }
}

watch(typeKey, () => {
  loadVersion()
  loadArchives()
})
watch(layer, loadVersion)

onMounted(() => {
  scanDrafts()
  loadVersion()
  loadArchives()
})
</script>

<style scoped>
.dm-page {
  display: flex;
  flex-direction: column;
  gap: var(--sp-3);
  height: calc(100vh - 186px);
}
.dm-guide {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--sp-3);
  padding: 6px 0;
}
.dm-item {
  font-size: 13px;
  color: var(--text-2);
}
.dm-types {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
}
.dm-label {
  font-size: 13px;
  color: var(--text-2);
  white-space: nowrap;
}
.dm-action {
  flex: 0 0 auto;
}
.dm-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: var(--sp-3);
}
.dm-card {
  display: flex;
  flex-direction: column;
  min-height: 0;
}
.dm-card.grow {
  flex: 1 1 auto;
  min-height: 220px;
}
.dm-body {
  display: flex;
  flex-direction: column;
  gap: var(--sp-2);
  min-height: 0;
}
.fill-table {
  flex: 1 1 auto;
  min-height: 0;
}
.dm-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.tip {
  font-size: 12px;
  color: var(--text-2);
  line-height: 1.6;
  margin: 0;
}
</style>

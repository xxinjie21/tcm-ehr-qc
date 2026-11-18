<template>
  <div class="di-page">
    <div class="di-guide">
      <span class="di-item"><b>批量导入</b>上传 Excel / CSV / JSON，解析预检后再写入</span>
      <div class="di-types">
        <span class="di-label">术语类型</span>
        <el-radio-group v-model="typeKey" size="small" aria-label="术语类型" @change="resetAll">
          <el-radio-button v-for="t in TYPE_OPTIONS" :key="t.value" :value="t.value">
            {{ t.label }}
          </el-radio-button>
        </el-radio-group>
      </div>
      <el-button class="di-action" size="small" plain @click="back">
        {{ backLabel }}
      </el-button>
    </div>

    <el-alert v-if="!canWrite" type="info" :closable="false" show-icon
      title="组员只读：批量写入需要组长或管理员权限，可以先上传文件做解析预检" />

    <PanelCard title="① 选择文件" class="di-card">
      <div class="di-body">
        <p class="tip">
          支持 <b>Excel（.xlsx）</b>、<b>CSV</b>、<b>JSON</b>。表头需含「标准词」列（别名可选，同一格用逗号分隔）；
          JSON 为 <code>[{"standardTerm":"消渴","aliases":["消渴病"]}]</code> 数组。
          上传只做解析与体检，<b>不写库</b>；确认导入才真正落库。
        </p>
        <div class="di-row">
          <input ref="fileRef" type="file" class="di-file" accept=".xlsx,.xls,.csv,.json"
            @change="onFileChange" />
          <el-button size="small" :disabled="!file" :loading="parsing" @click="doParse">
            解析预检
          </el-button>
          <span v-if="file" class="tip">{{ file.name }}（{{ fileSizeLabel }}）</span>
        </div>
      </div>
    </PanelCard>

    <PanelCard title="② 解析结果与体检" class="di-card grow">
      <div class="di-body">
        <div v-if="!parsed" class="tip">
          还没有解析结果：选好文件后点「解析预检」，这里会列出识别到的词条与格式问题。
        </div>
        <template v-else>
          <div class="di-row">
            <el-tag type="success" effect="plain">可导入 {{ parsed.terms.length }} 条</el-tag>
            <el-tag v-if="parsed.failures?.length" type="warning" effect="plain">
              格式问题 {{ parsed.failures.length }} 行
            </el-tag>
            <el-tag v-if="lintIssueCount" type="info" effect="plain">
              体检提示 {{ lintIssueCount }} 条
            </el-tag>
          </div>
          <div class="fill-table">
            <el-table :data="parsed.terms.slice(0, 200)" border size="small" height="100%"
              empty-text="文件里没有识别到词条">
              <el-table-column prop="standardTerm" label="标准词" min-width="160" />
              <el-table-column label="别名" min-width="260">
                <template #default="{ row }">
                  <el-tag v-for="a in row.aliases" :key="a" size="small" effect="plain"
                    style="margin-right: 6px">{{ a }}</el-tag>
                  <span v-if="!row.aliases?.length" class="tip">—</span>
                </template>
              </el-table-column>
            </el-table>
          </div>
          <p v-if="parsed.terms.length > 200" class="tip">
            只预览前 200 条，导入仍会写入全部 {{ parsed.terms.length }} 条。
          </p>
          <p v-if="parsed.failures?.length" class="tip">
            前几处格式问题：
            <span v-for="(f, i) in parsed.failures.slice(0, 3)" :key="i">
              第 {{ f.row }} 行 {{ f.reason }}<template v-if="i < 2">；</template>
            </span>
          </p>
        </template>
      </div>
    </PanelCard>

    <PanelCard title="③ 写入" class="di-card">
      <div class="di-body">
        <div class="di-row">
          <span class="di-label">写入层</span>
          <el-radio-group v-model="target" size="small" @change="loadVersion">
            <el-radio-button value="org">组内词典</el-radio-button>
            <el-radio-button value="base" :disabled="!isAdmin">系统默认词典</el-radio-button>
          </el-radio-group>
          <span class="tip">当前版本：{{ version || '未初始化' }}</span>
        </div>
        <p class="tip">
          <b>合并语义</b>：同标准词的别名并入现有词条，不会覆盖整份词表。
          写入后自动留归档快照；ES 重建失败会自动回滚到导入前（库与索引一起退）。
        </p>
        <div class="di-row">
          <el-button type="primary" :disabled="!canWrite || !parsed || !parsed.terms.length"
            :loading="importing" @click="doImport">
            确认导入{{ parsed ? `（${parsed.terms.length} 条）` : '' }}
          </el-button>
          <span v-if="!canWrite" class="tip">当前账号没有写入权限</span>
        </div>
        <el-alert v-if="result" :type="result.failed ? 'warning' : 'success'" :closable="false" show-icon
          :title="resultTitle" />
        <p v-if="result" class="tip">
          成功 {{ result.imported }} 条，失败 {{ result.failed }} 条
          <template v-if="result.archiveVersion"> · 归档 v{{ result.archiveVersion }}</template>
          <template v-if="result.archiveWarning"> · 归档告警：{{ result.archiveWarning }}</template>
        </p>
        <!-- 导入只改词表，不改已解析好的病历：归一结果要重跑一次才会套到旧数据。
             旧版把这条提示做得很大，但说到底是一句话，这里留一段就够。 -->
        <p v-if="result" class="tip">
          <b>词表已生效</b>：已有病历里的实体要重跑一次归一才会映射到新标准词，
          不必重跑结构化解析（后者慢得多，且会重算抽取结果）。
        </p>
      </div>
    </PanelCard>
  </div>
</template>

<script setup>
// 术语批量导入页（2026-11-18 精简方案重写）。
//
// 旧版承担三件事：① 成员导入到本机个人词典（localStorage）② 提交提案等组长审核
// ③ 管理员直接写库。前两件随提案域与本地草稿一起下线，这一页只剩：
// 解析预检（/dictionary/parse，不落库）→ 确认写入（/dictionary/import，组长/管理员）。
import { ref, computed, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import PanelCard from '@/components/PanelCard.vue'
import { importDict, parseDictFile, getTerms } from '@/api/dictionary'
import { useUserStore } from '@/stores/user'

const userStore = useUserStore()
const route = useRoute()
const router = useRouter()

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

const typeKey = ref(TYPE_OPTIONS.some((t) => t.value === route.query.type)
  ? route.query.type
  : TYPE_OPTIONS[0].value)
const target = ref('org')
const canWrite = computed(() => userStore.canManageDictionary)
const isAdmin = computed(() => userStore.isAdmin)

/** 返回去向：从词典维护页进来就回维护页，否则回术语词典 */
const backLabel = computed(() => (route.query.from === 'manage' ? '返回词典维护' : '返回术语词典'))
const back = () => {
  router.push(route.query.from === 'manage'
    ? { path: '/dictionary/manage', query: { type: typeKey.value } }
    : { path: '/dictionary', query: { type: typeKey.value } })
}

const fileRef = ref(null)
const file = ref(null)
const parsing = ref(false)
const parsed = ref(null)
const importing = ref(false)
const result = ref(null)
const version = ref('')

const fileSizeLabel = computed(() => {
  const n = file.value?.size || 0
  if (n < 1024) return `${n} B`
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`
  return `${(n / 1024 / 1024).toFixed(2)} MB`
})

const lintIssueCount = computed(() => {
  const lint = parsed.value?.lint
  if (!lint) return 0
  // 体检结果结构是 {issues: [...]}；拿不到就当 0，不让它挡住导入
  return Array.isArray(lint.issues) ? lint.issues.length : 0
})

const resultTitle = computed(() => {
  if (!result.value) return ''
  if (result.value.failed) {
    return `导入完成：成功 ${result.value.imported} 条，失败 ${result.value.failed} 条（失败行未写入）`
  }
  return `导入完成：成功 ${result.value.imported} 条`
})

const resetAll = () => {
  file.value = null
  parsed.value = null
  result.value = null
  if (fileRef.value) fileRef.value.value = ''
  loadVersion()
}

const onFileChange = (e) => {
  const f = e.target.files?.[0] || null
  file.value = f
  parsed.value = null
  result.value = null
}

const loadVersion = async () => {
  try {
    const res = await getTerms({ type: typeKey.value, page: 1, size: 1, scope: target.value })
    version.value = res.data?.version || ''
  } catch {
    version.value = ''
  }
}

const doParse = async () => {
  if (!file.value) return
  parsing.value = true
  result.value = null
  try {
    const fd = new FormData()
    fd.append('file', file.value)
    const res = await parseDictFile(fd, typeKey.value)
    parsed.value = {
      terms: res.data?.terms || [],
      failures: res.data?.failures || [],
      lint: res.data?.lint || null
    }
    if (!parsed.value.terms.length) {
      ElMessage.warning('文件里没有识别到词条：确认表头含「标准词」列，或先看下方格式问题')
    }
  } catch {
    parsed.value = null
    // 拦截器已提示（格式不支持 / 表头缺失等）
  } finally {
    parsing.value = false
  }
}

const doImport = async () => {
  if (!file.value || !parsed.value?.terms.length) return
  importing.value = true
  try {
    const fd = new FormData()
    fd.append('file', file.value)
    const params = { type: typeKey.value, target: target.value, expectedVersion: version.value }
    if (target.value === 'base') params.orgId = ''
    const res = await importDict(fd, params)
    result.value = res.data || { imported: 0, failed: 0 }
    ElMessage.success(`已写入 ${result.value.imported} 条`)
    // 写入后版本已变，重新取一次；预览保留，方便对照失败行
    loadVersion()
  } catch {
    // 拦截器已提示（含 4091 版本冲突、权限不足）
  } finally {
    importing.value = false
  }
}

onMounted(loadVersion)
</script>

<style scoped>
.di-page {
  display: flex;
  flex-direction: column;
  gap: var(--sp-3);
  height: calc(100vh - 186px);
}
.di-guide {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--sp-3);
  padding: 6px 0;
}
.di-item {
  font-size: 13px;
  color: var(--text-2);
}
.di-types {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
}
.di-label {
  font-size: 13px;
  color: var(--text-2);
  white-space: nowrap;
}
.di-action {
  flex: 0 0 auto;
}
.di-card {
  display: flex;
  flex-direction: column;
  min-height: 0;
}
.di-card.grow {
  flex: 1 1 auto;
  min-height: 240px;
}
.di-body {
  display: flex;
  flex-direction: column;
  gap: var(--sp-2);
  min-height: 0;
}
.di-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.di-file {
  font-size: 13px;
}
.fill-table {
  flex: 1 1 auto;
  min-height: 0;
}
.tip {
  font-size: 12px;
  color: var(--text-2);
  line-height: 1.6;
  margin: 0;
}
</style>

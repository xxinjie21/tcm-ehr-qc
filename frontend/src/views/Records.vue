<template>
  <div class="records-page flow-fill-tabs">
    <!-- 三块能力改为标签页切换：原先「查表 / 批量导入 / 单条新增」纵向堆叠，
         用户到达表单本身就要滚动整屏；切换后每屏只面对一件事 -->
    <el-tabs v-model="activeTab" class="records-tabs">
      <!-- ============ 病历查询 ============ -->
      <el-tab-pane label="病历查询" name="query">
             <!-- 卡头去掉 —— 页签已经写着「病历查询」，卡里再写一遍是重复占 49px。
             数据时间并入下方工具行，表格因此多出一行高度。 -->
        <PanelCard class="records-list">
          <RangeFilter v-model="query" />
          <div class="actions">
            <!-- 查询/重置改纯图标（圆形按钮 + 悬停 title），一行里省出约 90px -->
            <el-button type="primary" circle :loading="searching" title="查 询" aria-label="查 询" @click="handleSearch">
              <AppIcon name="search" />
            </el-button>
            <el-button circle :disabled="searching" title="重置筛选条件" aria-label="重置筛选条件" @click="resetFilters">
              <AppIcon name="refresh" />
            </el-button>
            <!-- 28.19-06：危险操作与主操作分离。
                 查询/重置留在左侧主操作区；两个删除动作收进右侧独立的 danger 区
                 （分隔线隔开、纯色 --danger、不右侧对齐前不误点）。 -->
            <span class="tip-inline">共 {{ total }} 条</span>
            <FreshnessTag class="fresh-inline" :time="loadedAt" reason="数据为本次页面读取时刻；解析/质控更新后请刷新" />
            <span class="danger-zone">
              <span class="danger-note">
                {{ searching ? '正在查询…'
                  : filtersDirty ? '筛选已改，按「查询」后按新范围统计'
                  : hasFilter ? `删除范围内全部匹配病历（共 ${total} 条）`
                  : '需先设置筛选范围' }}
              </span>
              <el-button
                type="danger"
                title="勾选 = 仅当前页选中的这几条；要对全部筛选结果生效请用右边的「删除范围内病历」"
                :disabled="searching || !selectedIds.length"
                @click="handleBatchDelete"
              ><AppIcon name="trash" :size="14" />批量删除{{ selectedIds.length ? `（${selectedIds.length}）` : '' }}</el-button>
              <el-button
                type="danger"
                :disabled="searching || !hasFilter"
                @click="handleRangeDelete"
              ><AppIcon name="trash" :size="14" />删除范围内病历</el-button>
            </span>
          </div>

          <RecordTable
            ref="tableRef"
            :rows="rows"
            :loading="searching"
            loading-text="正在检索病历…"
            selectable
            :row-class-name="rowClass"
            height="100%"
            :action-width="190"
            @selection-change="onSelectionChange"
            @sort-change="onSortChange"
          >
            <template #action="{ row }">
                <el-button link type="primary" @click="openDetail(row.id, false, $event)">查看</el-button>
                <el-button link type="primary" @click="openDetail(row.id, true, $event)">编辑</el-button>
                <el-button link type="danger" @click="handleDelete(row.id)">删除</el-button>
            </template>
            <template #empty>
              <EmptyState :failed="listFailed" :loading="searching"
                text="无符合条件的病历" @retry="handleSearch" />
            </template>
          </RecordTable>

          <el-pagination
            v-model:current-page="page"
            v-model:page-size="pageSize"
            :page-sizes="PAGE_SIZES_STANDARD"
            :total="total"
            layout="total, sizes, prev, pager, next, jumper"
            :disabled="searching"
            style="margin-top: var(--sp-3); justify-content: flex-end"
            @current-change="handleSearch"
            @size-change="handleSizeChange"
          />
        </PanelCard>

        <!-- 详情改回弹窗：用户明确指定用弹窗，属  的例外。
             弹窗内仍是左右两栏对照，排版与「病历完整详情」共用同一组件 -->
        <RecordDetailDialog
          v-model="detailVisible"
          v-model:editing="detailEditing"
          :record="raw"
          :origin="detailOrigin"
          @updated="onDetailUpdated"
        />
      </el-tab-pane>

      <!-- ============ 病历批量导入 ============ -->
      <el-tab-pane label="病历批量导入" name="import" lazy>
        <!-- 卡头并入正文首行：页签已写着「病历批量导入」 -->
        <PanelCard class="import-card" :class="{ 'has-preview': !!preview }">
          <div class="tip"><b class="pane-title">病历批量导入</b>支持 .xlsx / .xls，单文件 ≤50MB、单次 ≤20 个文件；按「登记号」等 21 字段解析入库，
            与数据清洗同一去重口径（21 字段完全一致视为重复，跳过并记录）。
          </div>
          <div class="import-auto">
            <el-switch v-model="autoExtract" aria-label="导入后自动结构化解析" />
            <span>导入后自动结构化解析（后台任务，需抽取服务已开启）</span>
            <span class="tip">开启后导入秒回，解析交由后台队列，可在「结构化解析」页看进度</span>
          </div>

          <el-upload
            v-model:file-list="fileList"
            class="uploader"
            drag
            multiple
            :auto-upload="false"
            :limit="20"
            accept=".xlsx,.xls"
            :on-change="onFileChange"
            :on-exceed="onExceed"
          >
            <div class="up-inner">
              <div class="up-title">将 Excel 拖到此处，或<em>点击选择</em></div>
              <div class="up-sub">可多选，仅 .xlsx / .xls</div>
            </div>
          </el-upload>

          <div class="actions">
            <el-button :loading="previewing" :disabled="!fileList.length || importing" @click="handlePreview">
              {{ previewing ? '解析中…' : '预览' }}
            </el-button>
            <el-button type="primary" :loading="importing" :disabled="!fileList.length" @click="handleImport">
              {{ importing ? '导入中…' : '开始导入' }}
            </el-button>
            <el-button v-if="importing" :disabled="cancelled" @click="cancelImport">取消</el-button>
            <el-button v-else :disabled="!fileList.length" @click="clearFiles">清空</el-button>
          </div>

          <!-- 导入前预演：只解析 + 查重，不写库；重复与失败行会被真导入跳过，提前摆出来 -->
          <div v-if="preview" class="preview">
            <div class="preview-hd">
              <b>导入预览</b>
              <span class="tip">只解析、未写入；入库时重复与解析失败的行会被跳过</span>
            </div>
            <div class="stats four">
              <div class="stat-item"><div class="num">{{ preview.total }}</div><div class="lbl">有效数据行</div></div>
              <div class="stat-item green"><div class="num">{{ preview.ok }}</div><div class="lbl">可入库</div></div>
              <div class="stat-item"><div class="num">{{ preview.dup }}</div><div class="lbl">重复</div></div>
              <div class="stat-item red"><div class="num">{{ preview.invalid }}</div><div class="lbl">解析失败</div></div>
            </div>
            <el-table
              :data="preview.rows"
              border
              size="small"
              height="calc(100vh - 542px)"
              :row-class-name="previewRowClass"
              empty-text="没有可预演的数据行"
            >
              <el-table-column prop="filename" label="文件" width="180" show-overflow-tooltip />
              <el-table-column prop="registrationNo" label="登记号" width="130" show-overflow-tooltip />
              <el-table-column prop="outpatientNo" label="门诊号" width="130" show-overflow-tooltip />
              <el-table-column prop="gender" label="性别" width="72" />
              <el-table-column prop="age" label="年龄" width="80" />
              <el-table-column prop="visitTime" label="接诊时间" width="140" />
              <el-table-column prop="department" label="开单科室" width="120" show-overflow-tooltip />
              <el-table-column label="状态" width="96">
                <template #default="{ row }">
                  <span :class="['pv-status', row.status]">{{ PREVIEW_STATUS[row.status] || row.status }}</span>
                </template>
              </el-table-column>
              <el-table-column prop="reason" label="说明" min-width="220" show-overflow-tooltip />
            </el-table>
            <div class="pv-foot">
              <span v-if="preview.truncated" class="tip">仅展示前 200 行（问题行优先），导入仍按全部 {{ preview.total }} 行执行</span>
              <span v-if="preview.dup + preview.invalid > 0" class="tip">
                将跳过重复 {{ preview.dup }} 条、解析失败 {{ preview.invalid }} 条，实际预计入库 {{ preview.ok }} 条
              </span>
            </div>
          </div>

          <!-- 逐文件进度：给出「第 n/N 个」与已入库统计，并说明不可关页面 -->
          <div v-if="importing" class="import-progress">
            <div class="ip-hd">
              正在导入第 {{ Math.min(progress.done + 1, progress.total) }}/{{ progress.total }} 个文件：
              <b>{{ progress.current || '准备中…' }}</b>
            </div>
            <!-- 两态配置见 importBar：还无可信数字时用不确定流动条，有文件完成后再给真实百分比 -->
            <el-progress v-bind="importBar" :stroke-width="10" />
            <div class="ip-sub">
              已入库 {{ progress.success }} 条，失败/跳过 {{ progress.failed }} 条；导入期间请勿关闭或刷新页面
            </div>
          </div>

          <!-- 失败态独立于上一次结果，避免误读为「本次结果」-->
          <div v-if="importFailed" class="import-failed">
            本次导入失败，请根据上方提示排查后重试（上一次结果已清除）。
          </div>

          <div v-if="summary" ref="resultBlock" class="result">
            <div class="result-hd">导入结果</div>
            <div class="stats">
              <div class="stat-item"><div class="num">{{ summary.total }}</div><div class="lbl">有效数据行</div></div>
              <div class="stat-item green"><div class="num">{{ summary.success }}</div><div class="lbl">成功入库</div></div>
              <div class="stat-item red"><div class="num">{{ summary.failed }}</div><div class="lbl">失败 / 跳过</div></div>
            </div>
            <div v-if="summary.failures && summary.failures.length" class="fail-head">
              <span class="tip">失败行可「编辑并重传」修正后单独重传，不必重传整份文件（重复类失败无法重传）</span>
              <el-button
                v-if="retryableFailures.length"
                size="small"
                type="warning"
                @click="openRetry"
              >
                编辑并重传失败行（{{ retryableFailures.length }}）
              </el-button>
            </div>
            <el-table v-if="summary.failures && summary.failures.length" :data="summary.failures" border size="small" max-height="260">
              <el-table-column prop="filename" label="文件" width="240" show-overflow-tooltip />
              <el-table-column prop="reason" label="原因" show-overflow-tooltip />
            </el-table>
          </div>
        </PanelCard>
      </el-tab-pane>

      <!-- ============ 单条新增病历 ============ -->
      <el-tab-pane label="单条新增病历" name="create" lazy>
        <!-- 卡头去掉：页签「单条新增病历」已经说明这是哪张表 -->
        <PanelCard class="create-card">
          <!-- 控件尺寸由 el-form 的 size="large" 决定（40px / 14px）。
               多行字段高度由 v-autoheight 指令按内容自适应（不再用 Element autosize ——
               实测它在病历载入 / 手动输入时都不撑高，内容超出就出内部滚动条）。 -->
          <el-form
            ref="createFormRef"
            class="compact-form"
            :model="form"
            :rules="FORM_RULES"
            label-width="72px"
            size="large"
            scroll-to-error
          >
            <!-- 语义分区 + 多列栅格：原先 21 字段平铺是 1000px+ 长表单，
                 改成折叠分组后用户仍要逐组展开、整页依旧要滚动。
                 现改为分区常显 + 3 列栅格：21 字段压到约 11 行，常规屏幕一屏内可填完，
                 校验失败的红字也直接可见（不再藏在折叠区里） -->
            <div v-for="g in FIELD_GROUPS" :key="g.title" class="form-group">
              <div class="group-hd">{{ g.title }}</div>
              <div class="form-grid">
                <el-form-item v-for="f in groupFields(g)" :key="f.key" :label="f.label" :prop="f.key" :class="{ wide: f.wide }">
                  <!-- 性别改枚举下拉：自由文本会写进脏数据-->
                  <el-select
                    v-if="f.key === 'gender'"
                    v-model="form.gender"
                    placeholder="请选择"
                    clearable
                    style="width: 100%"
                  >
                    <el-option label="男" value="男" />
                    <el-option label="女" value="女" />
                    <el-option label="未知的性别" value="未知的性别" />
                  </el-select>
                  <el-date-picker
                    v-else-if="f.key === 'visitTime'"
                    v-model="form.visitTime"
                    type="datetime"
                    value-format="YYYY-MM-DDTHH:mm:ss"
                    placeholder="接诊时间"
                    style="width: 100%"
                  />
                  <el-input
                    v-else
                    v-model="form[f.key]"
                    v-autoheight
                    :type="f.multi ? 'textarea' : 'text'"
                    :rows="f.multi ? 1 : undefined"
                    :maxlength="f.max"
                    :show-word-limit="!!f.max"
                    clearable
                  />
                       <!-- （用户：不要显示到这种信息，改成 hover）：校验失败不再在字段
                       下方铺一行红字 —— 21 个字段的栅格里每出现一条就把那一行整体顶高，
                       表单一边填一边跳。改成输入框右上角一个红点「!」：悬停看原因，点击把光标送进该字段。
                       文案仍由 el-form-item 的 #error 插槽给出（就是原来那条），只是不再渲染文字。 -->
                  <template #error="{ error }">
                    <el-tooltip placement="top-end" effect="dark" popper-class="field-err-pop"
                      :show-after="60" transition="field-err-fade">
                      <template #content>{{ error }}</template>
                      <span class="field-err" role="img" tabindex="0" :aria-label="error" @click="focusField($event)">!</span>
                    </el-tooltip>
                  </template>
                </el-form-item>
              </div>
            </div>
            <div class="actions create-actions">
              <el-button type="primary" :loading="creating" @click="handleCreate">新增病历</el-button>
              <el-button :disabled="creating" @click="resetForm">重置</el-button>
            </div>
          </el-form>
        </PanelCard>
      </el-tab-pane>
    </el-tabs>
  </div>

  <!-- 失败行编辑并重传：字段名与导入列一致，可逐字段修正后单独重传 -->
  <el-dialog v-model="retryVisible" title="重传失败行" width="min(1000px, 94vw)" top="6vh">
    <!-- body 内部限高滚动：失败行很多时，超长内容在弹窗内滚动，footer（取消/重传）始终留在视口内。
         与 RecordDetailDialog 的 .detail-2col 同一套写法（内层容器 max-height+overflow，而非改 el-dialog 自身） -->
    <div class="retry-body">
      <div class="tip">下面是失败的行（可修改后重传）。空字段会被忽略，重复类失败无法重传。</div>
      <div v-for="(row, i) in retryRows" :key="i" class="retry-row">
        <div class="rr-hd">第 {{ i + 1 }} 行</div>
        <div class="rr-fields">
          <div v-for="f in failFields" :key="f.key" class="rr-field">
            <label>{{ f.label }}</label>
            <el-input v-model="row[f.key]" size="small" clearable />
          </div>
        </div>
      </div>
    </div>
    <template #footer>
      <el-button @click="retryVisible = false">取消</el-button>
      <el-button type="primary" :loading="retrying" @click="submitRetry">重传（{{ retryRows.length }} 行）</el-button>
    </template>
  </el-dialog>
</template>

<script setup>

/**
 * 页面：病历数据（路由 /records）
 * 区域：范围筛选条、操作按钮组（新增 / 导入 / 删除）、病历列表与分页、导入对话框、详情弹窗。
 * 接口：POST /api/records/search、/api/records/count、/api/records/import、/api/records/import/preview、
 *       POST /api/records、PUT /api/records/{id}、DELETE /api/records、GET /api/records/raw/{id}、
 *       GET /api/logs/by-object、POST /api/qc/score。
 * 流程：筛选变更 → 取消上一次请求并发起新查询 → 渲染列表 → 行点击开详情 → 写操作成功后刷新列表。
 * 边界：翻页与筛选带 signal 取消旧请求，防旧响应覆盖新结果；删除前二次确认；范围条件全空时前端先拦截。
 */

import { reactive, ref, computed, onMounted, onActivated, nextTick, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { confirmBox } from '@/utils/confirm'
import EmptyState from '@/components/EmptyState.vue'
import FreshnessTag from '@/components/FreshnessTag.vue'
import { usePagedList } from '@/composables/usePagedList'
import { useUrlFilters } from '@/composables/useUrlFilters'
import RecordTable from '@/components/RecordTable.vue'
import PanelCard from '@/components/PanelCard.vue'
import RangeFilter from '@/components/RangeFilter.vue'
import RecordDetailDialog from '@/components/RecordDetailDialog.vue'
import {
  importRecords, createRecord, searchRecords, countRecords, getRawRecord, deleteRecords, deleteRecordsByFilter, importRows,
  previewRecords
} from '@/api/records'
import { fmtDateTime, fieldOf } from '@/utils/format'
import { fieldsWithWide } from '@/utils/recordFields'
import { vAutoheight } from '@/utils/autoheight'
import VisitTimeCell from '@/components/cells/VisitTimeCell.vue'
import AgeGenderCell from '@/components/cells/AgeGenderCell.vue'
import { PAGE_SIZES_STANDARD } from '@/utils/constants'

// 当前标签页；导入与新增懒加载，首屏只渲染查询表
const activeTab = ref('query')

// P2-9 数据新鲜度：页面读取时刻（诚实、不依赖后端字段、不猜加载函数内部）
const loadedAt = ref(new Date().toLocaleString())
/**
 * 21 个原始字段。
 *
 * <p>`wide` 只留给真正需要整行宽度的长叙述（主诉 / 自诉 / 现病史 / 草药）；
 * `multi` 表示用文本域（单行起步、随输入自增），其余短字段走单行输入。
 * 之前 wide 有 11 个，span 2 在 3 列栅格里排不紧，纵向白白多出 4 行，
 * 这也是用户反复说「填写框还是太大」的直接原因。</p>
 */
// max = 该列在 database-init.sql 里的 VARCHAR 宽度（前端限长与 DB 列宽对齐，
// 免得超长内容在表单里输得下、落库时被截断或报错）。TEXT 列不设限。
// 字段定义收敛到 @/utils/recordFields（P3.5）；wide 仅表单布局属性
const FIELDS = fieldsWithWide(['chiefComplaint', 'selfReport', 'presentIllness', 'prescription'])

/**
 * 单条新增的分区：21 个字段平铺会产生 1000px+ 的长表单，
 * 按语义分 5 组，只有含必填项的第一组默认展开。
 */
const FIELD_MAP = FIELDS.reduce((m, f) => ({ ...m, [f.key]: f }), {})
const FIELD_GROUPS = [
  { title: '基本信息', keys: ['registrationNo', 'outpatientNo', 'gender', 'age', 'visitCount', 'department', 'doctorId', 'visitTime'] },
  { title: '主诉与病史', keys: ['chiefComplaint', 'selfReport', 'presentIllness'] },
  { title: '四诊', keys: ['inspection', 'tongue', 'pulse', 'physicalExam'] },
  { title: '诊断', keys: ['westernDiagnosis', 'tcmDiagnosis', 'pattern'] },
  { title: '处方与随访', keys: ['prescription', 'followUp', 'treatmentEffect'] }
]
// 取某分区下的字段定义：按分区声明的 keys 顺序映射回 FIELDS，并过滤掉 FIELD_MAP 里
// 不存在的 key —— 这样分组里写错 key 只会少渲染字段，不会冒出一个空表单项
// FIELD_GROUPS 与 FIELD_MAP 都是模块常量、不含响应式依赖，
// 所以预先建一次索引即可（不必用 computed —— 没有任何东西会变）。
const GROUP_FIELDS = new Map(
  FIELD_GROUPS.map((group) => [group, group.keys.map((k) => FIELD_MAP[k]).filter(Boolean)])
)
const groupFields = (group) => GROUP_FIELDS.get(group) || []

// ===== F·7.4 查询 =====
const query = reactive({ department: '', dateRange: null, grade: '', sortBy: '', sortOrder: '', importRange: null })
// 范围删除要求至少一个筛选条件（与后端一致，防误删全库）
const hasFilter = computed(() => {
  const r = query.dateRange
  const range = Array.isArray(r) && r.length === 2 && r[0] && r[1]
  const ir = query.importRange
  const importRange = Array.isArray(ir) && ir.length === 2 && ir[0] && ir[1]
  return !!(query.department || query.grade || range || importRange)
})
const page = ref(1)
const pageSize = ref(20)
// 筛选条的「今天」只填时间、不再自动查，于是「筛选值」与「列表当前口径」
// 会出现短暂不一致。这里记下最后一次真正发起查询时的筛选指纹，用于把两者区分开 ——
// 否则「删除范围内全部匹配病历（共 N 条）」会把上一次查询的 total 说成新范围的条数。
const appliedSig = ref('')
const filterSig = computed(() =>
  JSON.stringify([query.department, query.dateRange, query.grade, query.importRange])
)
const filtersDirty = computed(() => appliedSig.value !== filterSig.value)
// 列表骨架统一走 usePagedList：本页失败**保留已有行**、但仍要标记失败
// （空态据此区分「加载失败」与「确实无数据」），故 clearOnFailure: false
const {
  list: rows, total, loading: searching, failed: listFailed, load: loadList
} = usePagedList({
  fetcher: (signal) => {
    appliedSig.value = filterSig.value
    return searchRecords({ ...query, page: page.value, pageSize: pageSize.value }, { signal })
  },
  extract: (res) => ({ list: res.data?.records, total: res.data?.total }),
  clearOnFailure: false
})

const route = useRoute()
const router = useRouter()
const deepLinkRecordId = typeof route.query.recordId === 'string' ? route.query.recordId : ''

/**
 * 只有「现在真的在病历数据页」时才允许读写 URL 的 tab。
 *
 * <p>（用户：病历数据页点侧栏跳转坏掉）：本页常驻 KeepAlive，离开本页时
 * route.query.tab 照样会变（变成目标页的值，如 /nlp-extract 的 ?tab=batch）。此时若按
 * 本页口径（batch 不在 query/import/create 里 → 归一成 query）算完再写回 URL，就会把
 * 刚点开的目标页地址改成 ?tab=query —— 表现为「点侧栏以后跳转坏掉」。所以每个写 URL
 * 的地方都先确认路径仍是本页。</p>
 */
const isMyRoute = () => route.path === '/records'

// （用户：侧栏改文件树，页内三个页签标题收到树下面）：tab 以 URL 为唯一真源 ——
// 侧栏点「病历批量导入」就是 /records?tab=import，页内不再画一条页签栏。
// 反向也接上：导入完成后代码里会 activeTab='query'，此时把 URL 一起改掉，侧栏高亮才对。
const TAB_KEYS = ['query', 'import', 'create']
const tabOf = (v) => (TAB_KEYS.includes(v) ? v : 'query')

// 缺省 / 非法值一并补写成解析结果（与结构化解析同口径）。否则 URL 里留着
// ?tab=single 这种别页残留时，内容按 query 显示、侧栏却匹配不到子项，只能亮父项。
const syncTabFromUrl = () => {
  if (!isMyRoute()) return
  const raw = route.query.tab
  const t = tabOf(raw)
  if (activeTab.value !== t) activeTab.value = t
  if (raw !== t) router.replace({ query: { ...route.query, tab: t } }).catch(() => {})
}
syncTabFromUrl()
watch(() => route.query.tab, syncTabFromUrl)
onActivated(syncTabFromUrl)
watch(activeTab, (t) => {
  if (!isMyRoute()) return
  if (route.query.tab === t) return
  router.replace({ query: { ...route.query, tab: t } }).catch(() => {})
})

// 对标 E5「可分享视图」：筛选与分页同步到 URL（刷新 / 分享保留视图）。
// 放在这里而不是 onMounted 里：本函数在 setup 阶段**同步**还原 URL 里的条件，
// 所以第 696 行那句 onMounted(handleSearch) 会自动带上它们 —— 不需要额外再接一次加载
//（再接一次就是发两次请求）。
useUrlFilters(query, page, pageSize, { keep: ['tab'] })

// 查询列表：翻页 / 改筛选 / 重试共用同一入口
const handleSearch = () => loadList()

// （用户）：筛选条上的「今天」只填导入时间，不自动查 —— 查询统一走「查 询」按钮。

// B3 列头排序（评分 / 接诊时间）：更新查询并回第 1 页 —— 排序变了，旧页码没有意义。
// sortBy/sortOrder 随 useUrlFilters 入 URL，刷新/分享可还原；空串不落 URL（默认序）。
// 多余的两个键随范围删除/重算请求发出会被 FiltersDTO 忽略（Jackson 未知字段不报错）。
const onSortChange = ({ sortBy, sortOrder }) => {
  query.sortBy = sortBy
  query.sortOrder = sortOrder
  page.value = 1
  handleSearch()
}

// 每页条数变化回到第 1 页
const handleSizeChange = () => {
  page.value = 1
  handleSearch()
}

// 重置筛选：清空全部查询条件并回到第 1 页，随后再查一次让列表与筛选框同步回到初始态
const resetFilters = () => {
  // 1. 清空全部查询条件，各筛选字段一起归零
  query.department = ''
  query.dateRange = null
  query.importRange = null
  query.grade = ''
  // 2. 回到第 1 页，避免停在不存在的页码
  page.value = 1
  // 3. 重新查询，让列表与筛选框同步回初始态
  handleSearch()
}

// ===== 详情=====
const raw = ref(null)
const detailVisible = ref(false)
// 共享元素转场起点（点击行的屏幕矩形）；为空则弹窗按普通方式打开
const detailOrigin = ref(null)
// 详情弹窗是否以「编辑态」打开（列表行「编辑」入口）；「查看」入口为 false
const detailEditing = ref(false)
const activeId = ref('')

// 当前查看行高亮，便于在长表里对上号
const rowClass = ({ row }) => (row.id === activeId.value ? 'row-active' : '')

// 打开详情弹窗：按 id 回查原始病历（列表行只有摘要，完整字段不在列表数据里）；
// 失败不弹窗，由拦截器提示。edit = true 时直接进编辑态（列表行「编辑」入口）
// ev：点击事件，用来取「那一行」的屏幕位置 —— 弹窗从行里飞出来（共享元素转场）
const openDetail = async (id, edit = false, ev) => {
  const tr = ev?.currentTarget?.closest('tr')
  let origin = null
  if (tr) {
    const r = tr.getBoundingClientRect()
    origin = { left: r.left, top: r.top, width: r.width, height: r.height }
  }
  detailOrigin.value = origin
  try {
    // 1. 按 id 回查原始病历（列表行只有摘要，完整字段不在列表数据里）
    const res = await getRawRecord(id)
    raw.value = res.data
    // 2. 记下当前 id，供列表行高亮对上号
    activeId.value = id
    // 3. 数据就绪后才打开弹窗；失败不弹窗
    detailEditing.value = edit
    detailVisible.value = true
  } catch {
    // 拦截器已提示
  }
}

// 原文保存成功：重查这条病历（详情里的人参数字段已变）+ 刷新列表（登记号/科室等摘要列可能变）
const onDetailUpdated = async () => {
  try {
    const res = await getRawRecord(activeId.value)
    raw.value = res.data
  } catch {
    // 拦截器已提示；列表照常刷新
  }
  handleSearch()
}

// 只收起弹窗、保留 raw：否则关闭动画期间内容会闪空
const closeDetail = () => {
  detailVisible.value = false
}

// 删除单条病历：先二次确认（不可恢复、会留痕），确认后提交删除并刷新列表；
// 若删的正是当前详情记录，则一并收起弹窗、清空 raw，避免弹窗继续指向已删数据
const handleDelete = async (id) => {
  // 1. 先二次确认：删除不可恢复且会留痕
  if (!(await confirmBox('确认删除该病历？删除后不可恢复（会留痕）。', '删除病历', {
      type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消'
    }))) {
    return
  }
  // 3. 确认后提交删除
  try {
    await deleteRecords([id])
    ElMessage.success('删除成功')
    // 4. 若删的正是当前详情记录，收起弹窗并清空引用，避免弹窗指向已删数据
    if (activeId.value === id) {
      closeDetail()
      raw.value = null
      activeId.value = ''
    }
    // 5. 清空表格选中并刷新列表
    tableRef.value?.clearSelection()
    selectedIds.value = []
    handleSearch()
  } catch {
    // 拦截器已提示
  }
}

// 批量删除：表格多选 → 一次提交 ids
const tableRef = ref(null)
const selectedIds = ref([])
// 表格多选变化：只收敛成 id 数组供批量删除提交；表格自身的选中态由 clearSelection 复位
const onSelectionChange = (rows) => {
  selectedIds.value = rows.map((r) => r.id)
}
// 批量删除：对选中的 ids 二次确认（确认文案带上条数），通过后一次提交；
// 删除后清空选择并刷新列表，若当前详情记录在被删集合内则同步收起弹窗
const handleBatchDelete = async () => {
  // 1. 先取选中 id 快照，没有选中就直接返回
  const ids = selectedIds.value
  if (!ids.length) return
  // 2. 二次确认，确认文案带上将删条数
  if (!(await confirmBox(
      `确认删除选中的 ${ids.length} 份病历？删除后不可恢复（会留痕）。`,
      '批量删除病历',
      { type: 'warning', confirmButtonText: `删除 ${ids.length} 条`, cancelButtonText: '取消' }))) {
    return
  }
  // 4. 一次提交全部 id
  try {
    const res = await deleteRecords(ids)
    const n = res.data?.deletedCount ?? 0
    // 一条都没删掉时不能报成功：不属于当前组织或已被删除的 id 会被后端剔除
    if (n === 0) {
      ElMessage.warning('没有删除任何病历：选中的病历可能不属于当前组织，或已被删除')
    } else {
      ElMessage.success(`已删除 ${n} 份病历`)
    }
    // 5. 当前详情记录在被删集合内时，收起弹窗并清空引用
    if (ids.includes(activeId.value)) {
      closeDetail()
      raw.value = null
      activeId.value = ''
    }
    // 6. 清空选择并刷新列表
    tableRef.value?.clearSelection()
    selectedIds.value = []
    handleSearch()
  } catch {
    // 拦截器已提示
  }
}

// 按当前筛选范围删除全部匹配病历（前端先取条数确认，后端再按要求删）
const handleRangeDelete = async () => {
  // 1. 没有筛选条件不允许范围删除（防误删全库）
  if (!hasFilter.value) {
    ElMessage.warning('请先设置至少一个筛选条件')
    return
  }
  // 2. 先只取总数（专用 /count 接口只 COUNT 不 SELECT，替代 pageSize=1 的全表排序）
  let n = 0
  try {
    const res = await countRecords({ ...query })
    n = res.data || 0
  // 3. 取数失败就中止，不进入删除流程
  } catch {
    return
  }
  // 4. 范围内没有病历，提示后直接返回
  if (!n) {
    ElMessage.warning('当前筛选范围内没有病历')
    return
  }
  // 5. 二次确认，文案写明将删除多少条
  if (!(await confirmBox(
      `将删除当前筛选范围内全部 ${n} 份病历，删除后不可恢复（会留痕）。确认？`,
      '删除范围内病历',
      { type: 'warning', confirmButtonText: `删除 ${n} 条`, cancelButtonText: '取消' }))) {
    return
  }
  // 7. 提交范围删除
  try {
    const res = await deleteRecordsByFilter({ ...query })
    ElMessage.success(`已删除 ${res.data?.deletedCount ?? 0} 份病历`)
    // 详情可能指向已删病历，直接收起
    closeDetail()
    raw.value = null
    activeId.value = ''
    // 8. 清空选择并刷新列表
    tableRef.value?.clearSelection()
    selectedIds.value = []
    handleSearch()
  } catch {
    // 拦截器已提示
  }
}

// ===== F·7.1 导入 =====
const MAX_FILE_MB = 50
const fileList = ref([])
// 导入后自动结构化解析（默认关；需抽取服务已开启）
const autoExtract = ref(false)
const importing = ref(false)
const summary = ref(null)
const resultBlock = ref(null)  // M19：导入结果块，导入后滚入视野
const importFailed = ref(false)
/**
 * 导入预演（只读）：点「预览」时把文件解析 + 查重一遍，让用户先看到每行状态。
 *
 * 为什么不复用 summary：summary 是「已经导完」的回执（成功 / 失败两态），
 * 而预演要表达的是「还没导，这些行分别会怎样」—— 多出「重复」这个只有查重才知道的态。
 */
const previewing = ref(false)
const preview = ref(null)
const PREVIEW_STATUS = { ok: '可入库', dup: '重复', invalid: '解析失败' }
const previewRowClass = ({ row }) => `pv-row-${row.status}`

// 预览请求：与导入同一入参（files 多文件），超时放宽（大文件解析要时间）
const handlePreview = async () => {
  if (!fileList.value.length) return
  previewing.value = true
  try {
    const fd = new FormData()
    fileList.value.forEach((f) => { if (f.raw) fd.append('files', f.raw) })
    const res = await previewRecords(fd)
    preview.value = res.data || null
  } catch {
    // 拦截器已提示；预演失败不留半截结果
    preview.value = null
  } finally {
    previewing.value = false
  }
}

// 清空文件时一并清掉预演结果，避免表格还停在上一次的文件上
const clearFiles = () => {
  fileList.value = []
  preview.value = null
}
// 失败行编辑并重传：把带原始数据的失败行（可编辑）单独重传，免重传整份文件
const retryVisible = ref(false)
const retryRows = ref([])
const retrying = ref(false)
const failFields = fieldsWithWide([])
// 可重传的失败行：仅带 row 数据的（重复 / 并发类失败没有行数据，重传必然再失败，不列）
const retryableFailures = computed(() => (summary.value?.failures || []).filter((f) => f.row))
// 打开重传弹窗：拷贝行数据供编辑
const openRetry = () => {
  retryRows.value = retryableFailures.value.map((f) => ({ ...f.row }))
  retryVisible.value = true
}
// 提交重传：走导入同一套口径；仍有失败则把最新失败行填回弹窗继续修正
const submitRetry = async () => {
  retrying.value = true
  try {
    const res = await importRows(retryRows.value)
    const s = res.data || {}
    ElMessage.success(`重传完成：成功 ${s.success} 条，失败 ${s.failed} 条`)
    const stillFailed = (s.failures || []).filter((f) => f.row)
    if (s.failed > 0 && stillFailed.length) {
      retryRows.value = stillFailed.map((f) => ({ ...f.row }))
    } else {
      retryVisible.value = false
    }
  } catch {
    // 拦截器已提示
  } finally {
    retrying.value = false
  }
}
// 逐文件分批上传的进度：后端导入是同步接口，拿不到中间 taskId，
// 因此按「文件」粒度推进度 —— 既真实可取消，也避免单次超大请求
const progress = reactive({ done: 0, total: 0, current: '', success: 0, failed: 0 })

/**
 * 导入进度条的两态配置（统一口径见 Governance.vue 的清洗进度条）。
 *
 * 为什么不能一直用真实百分比：done 只在**整个文件的请求返回之后**才 +1
 * （见 uploadOneFile 末尾），所以「第一个文件还在传」的整段时间里 done 恒为 0
 * ⇒ percentage 为 0 ⇒ 填充宽度就是 0（el-progress 的填充宽度恒等于 percentage%，
 * 见 Element Plus progress.vue 的 barStyle），条子看起来完全是死的 —— 单文件
 * 导入（最常见的情况）全程如此。
 *
 * 因此：一个文件都还没完成时切不确定流动条，只表达「在推进」且不显示百分比数字，
 * 避免暗示一个并不存在的精确进度；已经有文件完成时才切回真实的文件级百分比，
 * 并让条纹继续流动，表示当前这个文件仍在处理中。
 */
const importBar = computed(() => {
  // 1. 没有任何一个文件完成 ⇒ 没有任何可信数字，走不确定态
  if (!progress.done) {
    // percentage 必须给 100：不确定动画是在「100% 宽」的填充上左右滑动，给 0 就看不见
    return { percentage: 100, indeterminate: true, striped: false, stripedFlow: false, showText: false }
  }
  // 2. 已有文件完成 ⇒ 文件级百分比是可信的，切回真实值 + 条纹流动
  return {
    percentage: progress.total ? Math.round((progress.done / progress.total) * 100) : 0,
    indeterminate: false,
    striped: true,
    stripedFlow: true,
    showText: true
  }
})

const cancelled = ref(false)

// 超过单次上传数量上限（20 个）时的兜底提示：limit 拦截不会走到 on-change，
// 不显式提示用户会以为文件没被选中是卡住了
const onExceed = () => ElMessage.warning('单次最多上传 20 个文件')

// 前端预校验：类型与大小不合法直接剔除，不用等服务端返回
const onFileChange = (file, list) => {
  // 1. 取原始 File 对象，没有就跳过（如已有文件的回显）
  const raw = file.raw
  if (!raw) return
  const name = (raw.name || '').toLowerCase()
  // 2. 定义剔除函数：提示原因并把该文件移出上传列表
  const reject = (reason) => {
    ElMessage.error(`「${raw.name}」${reason}`)
    const i = list.indexOf(file)
    if (i >= 0) list.splice(i, 1)
  }
  // 3. 类型校验：非 .xlsx / .xls 直接剔除
  if (!name.endsWith('.xlsx') && !name.endsWith('.xls')) {
    reject('格式不支持，仅支持 .xlsx / .xls')
    return
  }
  // 4. 大小校验：超过单文件上限也剔除
  if (raw.size > MAX_FILE_MB * 1024 * 1024) {
    reject(`超过 ${MAX_FILE_MB}MB 上限`)
    return
  }
  // 5. 新增文件后旧的预演结果已不代表当前文件集合，直接作废（强制用户重新点预览）
  preview.value = null
}

// 导入病历：逐文件串行上传 —— 后端导入是同步接口、拿不到中间 taskId，
// 因此进度按「文件」粒度推进，也让「取消」有真实落点（当前文件传完即停）；
// 发起即清空上次结果与失败态，完成后汇总本次统计、清空文件列表并刷新查询列表
const handleImport = async () => {
  // 1. 先取出待上传的原始文件，没有文件直接返回
  const files = fileList.value.map((f) => f.raw).filter(Boolean)
  if (!files.length) return
  // 2. 发起即复位上一次结果、失败态与逐文件进度
  // 发起即清空上一次结果并复位失败态，避免把旧结果误读成本次结果
  // 2. 发起即复位上一次结果、失败态与逐文件进度（P3.4 抽出）
  resetImportState(files.length)
  // 3. 标记本次是否提交了后台结构化解析，供完成文案区分
  let autoTaskSubmitted = false
  // 3.1 开关是否开着：开着却没拿到任务号要显式提示，不能只说「导入完成」
  let autoRequested = false
  // 4. 逐文件串行上传：后端是同步接口，进度只能按「文件」粒度推进
  try {
    const failures = []
    for (let i = 0; i < files.length; i++) {
      // 5. 取消后跳出，不再提交剩余文件
      if (cancelled.value) break
      progress.current = files[i].name
      // 6. 单文件打包：文件本体 + 是否自动结构化解析
      // 6. 单文件上传（P3.4 抽出 uploadOneFile）
      const one = await uploadOneFile(files[i], i)
      if (one.autoTaskId) autoTaskSubmitted = true
      if (one.autoRequested) autoRequested = true
      progress.success += one.success
      progress.failed += one.failed
      if (one.failures.length) failures.push(...one.failures)
    }
    // 8. 汇总本次统计，供结果区展示
    // M19：导入结果块在表单/表格下方，1366×768 下落在首屏外 —— 导入完成后把它滚入视野
    nextTick(() => resultBlock.value?.scrollIntoView({ block: 'nearest', behavior: 'smooth' }))
    summary.value = {
      total: progress.success + progress.failed,
      success: progress.success,
      failed: progress.failed,
      failures
    }
    // 9. 完成文案区分「已取消」与「已提交后台解析」两种情况
    const tail = cancelled.value ? '（已取消，未处理剩余文件）' : ''
    const autoTail = autoTaskSubmitted ? '；已提交后台结构化解析' : ''
    ElMessage.success(`导入完成：成功 ${progress.success} 条，失败 ${progress.failed} 条${autoTail}${tail}`)
    // 9.1 开关开着却没提交上：后端在「抽取服务未开启」或上游不可用时只写日志，
    //     接口照旧返回成功。不提示的话用户以为解析在跑，实际一条都不会解析
    if (autoRequested && !autoTaskSubmitted) {
      ElMessage.warning('导入完成，但自动结构化解析未提交（抽取服务未开启或上游不可用）；'
        + '可在「批量解析」页手动提交')
    }
    // 10. 清空文件列表（连带预演结果）并刷新查询列表
    clearFiles()
    handleSearch()
  // 11. 失败则置失败态，提示「本次失败」而非沿用旧结果
  } catch {
    importFailed.value = true
  // 12. 无论成败都要关掉 loading 并清掉当前文件名
  } finally {
    importing.value = false
    progress.current = ''
  }
}

// 取消：当前文件完成后不再提交后续文件，已入库的不回滚
/**
 * 复位导入态：清空上次结果与失败态、把逐文件进度归零（P3.4 从 handleImport 抽出）
 */
const resetImportState = (fileCount) => {
  summary.value = null
  importFailed.value = false
  cancelled.value = false
  progress.done = 0
  progress.total = fileCount
  progress.current = ''
  progress.success = 0
  progress.failed = 0
  importing.value = true
}

/**
 * 上传单个文件并返回本文件的统计（P3.4 从 handleImport 抽出）。
 * 请求时序不变：调用方仍是串行 await，取消仍以 cancelImport 位控制。
 *
 * @returns {{success:number, failed:number, failures:Array, autoTaskId:any}}
 */
const uploadOneFile = async (file, index) => {
  progress.current = file.name
  const fd = new FormData()
  fd.append('files', file)
  fd.append('autoExtract', autoExtract.value ? 'true' : 'false')
  const res = await importRecords(fd)
  const s = res.data.summary || {}
  progress.done = index + 1
  return {
    success: s.success || 0,
    failed: s.failed || 0,
    failures: s.failures || [],
    autoTaskId: res.data.autoExtractTaskId || null,
    // 本次是否请求了自动解析：开关开着却没拿到任务号 = 后端没能提交上，
    // 完成文案必须说出来，不能只显示「导入完成」替后端谎报成功
    autoRequested: autoExtract.value === true
  }
}

const cancelImport = () => {
  cancelled.value = true
  ElMessage.info('已取消，正在处理中的文件完成后停止')
}

// ===== F·7.1 单条新增 =====
const emptyForm = () => FIELDS.reduce((o, f) => ({ ...o, [f.key]: '' }), {})
const form = reactive(emptyForm())
const creating = ref(false)
const createFormRef = ref(null)

// 字段级校验：必填口径 + 数值范围 + 枚举 + 长度上限
const FORM_RULES = {
  registrationNo: [
    { required: true, message: '登记号不能为空', trigger: 'blur' },
    { max: 50, message: '登记号不超过 50 字', trigger: 'blur' }
  ],
  outpatientNo: [
    { required: true, message: '门诊号不能为空', trigger: 'blur' },
    { max: 50, message: '门诊号不超过 50 字', trigger: 'blur' }
  ],
  gender: [{ pattern: /^(男|女|未知的性别)$/, message: '性别只能选「男」「女」或「未知的性别」', trigger: 'change' }],
  age: [
    {
      validator: (rule, value, cb) => {
        if (value === '' || value == null) return cb()
        const n = Number(value)
        if (!Number.isFinite(n) || n < 0 || n > 150) return cb(new Error('年龄需为 0~150 的数值'))
        cb()
      },
      trigger: 'blur'
    }
  ],
  visitCount: [
    {
      validator: (rule, value, cb) => {
        if (value === '' || value == null) return cb()
        const n = Number(value)
        if (!Number.isInteger(n) || n < 1) return cb(new Error('就诊次数需为不小于 1 的整数'))
        cb()
      },
      trigger: 'blur'
    }
  ]
}

// 重置新增表单：清回空值并清除校验红字，供提交成功后与用户手动重置两条路径复用
const resetForm = () => {
  Object.assign(form, emptyForm())
  createFormRef.value?.clearValidate()
}

// 红点「!」点击：把光标送进同一个 el-form-item 的输入框，省掉用户拿鼠标找框
const focusField = (ev) => {
  const item = ev.target.closest('.el-form-item')
  item?.querySelector('input, textarea')?.focus()
}

// 新增单条病历：先整体校验，通过后提交；空字符串的可选字段（接诊时间 / 就诊次数 / 年龄）
// 不下发，避免后端把空串当成非法值；成功后重置表单、切回查询页并回到第 1 页刷新，
// 让用户立刻确认数据已入库
const handleCreate = async () => {
  // 1. 先整体校验，不通过则中止：红字已收进字段右上角的红点，要告诉用户去哪看
  const invalid = await createFormRef.value.validate().catch((err) => err)
  if (invalid !== true) {
    const n = invalid && typeof invalid === 'object' ? Object.keys(invalid).length : 0
    ElMessage.warning(n ? `有 ${n} 处需要补充或修正，鼠标移到红色「!」上看原因` : '请检查表单填写')
    return
  }
  // 2. 置提交中状态，防止重复提交
  creating.value = true
  try {
    // 3. 组装提交体：空的可选字段一律不下发。
    // 注意：踩到：只删了 visitTime/visitCount/age 三个，性别没选时仍下发 gender: ""，
    // 后端 @Pattern 不认空串 → 弹「性别只能填『男』『女』或『未知的性别』」，而页面上性别没有
    // 必填星号、字段角也没红点，用户看不出该改哪里。以后新增可选字段不必再单独加 if。
    const payload = Object.fromEntries(
      Object.entries(form).filter(([, v]) => v !== '' && v != null)
    )
    // 4. 提交新增
    await createRecord(payload)
    ElMessage.success(`新增成功：登记号 ${payload.registrationNo}`)
    // 5. 成功后清空表单并清除校验红字
    resetForm()
    // 切回查表页并回到第 1 页刷新，让用户立刻确认已入库
    page.value = 1
    await handleSearch()
    // 6. 最后切回查询页，让用户看到刚入库的数据
    activeTab.value = 'query'
  // 7. 失败由响应拦截器统一提示
  } catch {
    // 拦截器已提示
  // 8. 无论成败都复位提交中状态
  } finally {
    creating.value = false
  }
}

onMounted(async () => {
  await handleSearch()
  // 列表加载失败也照常打开详情：openDetail 走单条回查，不依赖列表
  if (deepLinkRecordId) openDetail(deepLinkRecordId)
})
</script>

<style scoped>
/* 标签页：去掉底部分隔线，避免与面板边框叠成双线 */
/* （用户：侧栏改文件树）：三个页签标题（病历查询 / 批量导入 / 单条新增）
   已收到左侧树下面，页内这条页签栏不再画 —— 省掉 39px，也让同一件事只有一个入口。
   页签仍在 DOM 里（只藏 header），状态与懒加载逻辑不受影响。 */
.records-tabs :deep(.el-tabs__header) {
  display: none;
}
.records-tabs :deep(.el-tabs__nav-wrap::after) {
  display: none;
}
/* （用户：下面留空太多）：查询卡的表格原用 max-height: calc(100vh − 353px) 封顶，
   卡片被 .flow-fill-tabs 拉到底后，卡内剩的 66px 全落在分页下方。改成表格吃满剩余高度、
   分页贴卡底：.records-list（纵列）→ :deep(.panel-bd)（同列）→ el-table flex:1。
   这条高度链之所以能成立，是因为 .flow-fill-tabs 给 .records-page 写死了
   height: calc(100vh − 130px)（见 theme.css），父高确定，100% 才解析得到。 */
.records-list {
  display: flex;
  flex-direction: column;
  min-height: 0;
}
.records-list :deep(.panel-bd) {
  display: flex;
  flex-direction: column;
  flex: 1 1 auto;
  min-height: 0;
}
.records-list :deep(.panel-bd > .el-table) {
  flex: 1 1 auto;
  min-height: 0;
}
/* （用户：单条新增病历也有这个问题）：表单只到 860，卡片被撑到 967，
   底部 100px 空白。表单列改成弹性列 + space-between：五个分区与按钮行把余量均分，
   按钮行贴到卡底，既不留大白，也不把某一块单独拉高。 */
.create-card {
  display: flex;
  flex-direction: column;
}
/* （用户：这个页面也有留空问题）：导入页只有「说明 + 拖拽区 + 按钮」三块，
   卡片撑到页底后下方空 630px。把拖拽区做成弹性块：它吃掉剩余高度，虚线框随卡片长高，
   导入中出现的进度条 / 结果表接在它下面（内容多了 panel-bd 自己滚，卡片不长高）。 */
.import-card {
  display: flex;
  flex-direction: column;
}
.import-card :deep(.panel-bd) {
  display: flex;
  flex-direction: column;
  flex: 1 1 auto;
  min-height: 0;
  overflow: auto;
}
.import-card :deep(.uploader) {
  flex: 1 1 auto;
  min-height: 220px;
  display: flex;
  flex-direction: column;
}
.import-card :deep(.uploader .el-upload) {
  flex: 1 1 auto;
  min-height: 0;
}
.import-card :deep(.uploader .el-upload-dragger) {
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
}
/* （预演）：有预演结果时拖拽已经完成，它不该继续吃掉半屏 ——
   压成一条提示条，把剩余高度全部让给明细表，否则表格被挤到卡外、只能卡内滚动看。 */
.import-card.has-preview :deep(.uploader) {
  flex: 0 0 auto;
  min-height: 0;
}
.import-card.has-preview :deep(.uploader .el-upload) {
  flex: 0 0 auto;
}
.import-card.has-preview :deep(.uploader .el-upload-dragger) {
  height: auto;
  padding: var(--sp-2) 0;
}
.import-card.has-preview :deep(.up-sub) {
  display: none;
}
/* 预演态下顶部的长说明已完成使命，让位给明细表（说明只讲格式与去重口径，看过一次就够） */
.import-card.has-preview :deep(.panel-bd > .tip:first-child) {
  display: none;
}
.create-card :deep(.panel-bd) {
  display: flex;
  flex-direction: column;
  flex: 1 1 auto;
  min-height: 0;
}
.create-card .compact-form {
  display: flex;
  flex-direction: column;
  flex: 1 1 auto;
  min-height: 0;
  justify-content: space-between;
}
.tip { line-height: 1.7; margin-bottom: var(--sp-3); }
/* 卡头去掉后，列表名并入正文首行（与页签同名，只作位置锚点） */
.pane-title { color: var(--ink); margin-right: var(--sp-2); }
.tip-inline {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.import-auto {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: var(--sp-3);
  font-size: var(--fs-xs);
  color: var(--ink);
}
.import-auto .tip {
  margin: 0;
}
.uploader :deep(.el-upload-dragger) {
  padding: var(--sp-5) var(--sp-3);
  border: 1px dashed var(--line);
  background: var(--paper);
}
.up-inner { text-align: center; }
.up-title { font-size: var(--fs-base); color: var(--ink); }
.up-title em { color: var(--ink-mid); font-style: normal; font-weight: bold; }
.up-sub { font-size: var(--fs-xs); color: var(--text-sub-strong); margin-top: var(--sp-1); }
.actions { margin-top: var(--sp-3); display: flex; gap: 10px; align-items: center; flex-wrap: wrap; }
/* 数据时间：原在卡头行末，卡头去掉后并入工具行，与「共 N 条」同排 */
.fresh-inline { margin-left: var(--sp-1); }
/* 28.19-06：右侧 danger 区 —— 与左侧主操作/统计信息用分隔线隔开，并推到行尾 */
.danger-zone {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 10px;
  padding-left: var(--sp-3);
  border-left: 1px solid var(--line);
}
.danger-note {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.result { margin-top: var(--sp-4); border-top: 1px dashed var(--line-soft); padding-top: var(--sp-3); }
/* 失败清单标题行：左侧说明、右侧「编辑并重传」入口 */
.fail-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-3);
  margin-bottom: var(--sp-2);
  flex-wrap: wrap;
}
/* 重传弹窗：每行一段可编辑字段 */
.retry-row { margin-bottom: var(--sp-3); }
/* body 内部滚动容器：失败行极多时在弹窗内滚，footer 不被顶出视口。
   top 6vh + 标题/footer 约占 190px，给 body 留约 70vh */
.retry-body { max-height: 70vh; overflow-y: auto; }
.retry-row .rr-hd { font-size: var(--fs-xs); color: var(--text-sub-strong); margin-bottom: var(--sp-2); }
.retry-row .rr-fields {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(220px, 1fr));
  gap: var(--sp-2) var(--sp-3);
}
.retry-row .rr-field { display: flex; flex-direction: column; gap: 2px; }
.retry-row .rr-field label { font-size: var(--fs-xs); color: var(--text-sub-strong); }
.import-failed {
  margin-top: var(--sp-3);
  padding: var(--sp-2) var(--sp-3);
  background: var(--danger-surface);
  border: 1px solid var(--danger-border-soft);
  border-radius: var(--radius-sm);
  font-size: var(--fs-xs);
  color: var(--danger);
}
/* 逐文件导入进度*/
.import-progress {
  margin-top: var(--sp-3);
  padding: var(--sp-3) var(--sp-4);
  background: var(--paper);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
}
.ip-hd {
  font-size: var(--fs-xs);
  color: var(--text);
  margin-bottom: var(--sp-2);
}
.ip-hd b {
  color: var(--ink);
}
.ip-sub {
  margin-top: var(--sp-2);
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
.result-hd { font-size: var(--fs-base); font-weight: bold; color: var(--ink); margin-bottom: var(--sp-3); }
.stats { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: var(--sp-3); margin-bottom: var(--sp-3); }
/* 等高：grid 默认 stretch 把三张卡拉到同一行高；卡内大数字+小字簇改为纵列弹性容器并垂直居中 ——
   当某张卡的 label 换行变高（其余两张被拉平）时，簇居中而非顶在卡头、卡底留一大块空白。
   不收缩矮栏：矮栏照样被拉到等高，只是把它内部的簇居中，不是把它压回去。 */
.stat-item { background: var(--surface); border: 1px solid var(--line); border-radius: var(--radius-md); padding: var(--sp-3) var(--sp-4); text-align: center; display: flex; flex-direction: column; justify-content: center; }
.stat-item .num { font-size: var(--fs-xl); font-weight: bold; color: var(--ink); }
.stat-item .lbl { font-size: var(--fs-xs); color: var(--text-sub-strong); margin-top: var(--sp-1); }
.stat-item.green .num { color: var(--ink-mid); }
.stat-item.red .num { color: var(--danger); }
/* 导入预览：四列统计（有效 / 可入库 / 重复 / 失败），与导入结果卡同一套卡面，不另造视觉 */
.stats.four { grid-template-columns: repeat(4, minmax(0, 1fr)); }
.preview {
  margin-top: var(--sp-3);
  padding: var(--sp-3) var(--sp-4);
  background: var(--paper);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
}
.preview-hd { display: flex; align-items: baseline; gap: var(--sp-2); margin-bottom: var(--sp-2); }
.preview-hd b { font-size: var(--fs-base); color: var(--ink); }
.preview-hd .tip { font-size: var(--fs-xs); color: var(--text-sub-strong); }
.pv-foot { display: flex; flex-wrap: wrap; gap: var(--sp-1) var(--sp-4); margin-top: var(--sp-2); }
.pv-foot .tip { font-size: var(--fs-xs); color: var(--text-sub-strong); }
.pv-status {
  display: inline-block;
  padding: 0 6px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--line);
  background: var(--surface);
  font-size: var(--fs-xs);
  line-height: 18px;
  color: var(--text-sub-strong);
}
.pv-status.ok { color: var(--ink-mid); }
.pv-status.invalid { color: var(--danger); border-color: rgba(160, 67, 53, 0.35); }
/* 重复行整行灰掉、失败行底色标红：表格一屏里先看见「哪些会被跳过」 */
.preview :deep(.pv-row-dup) td { color: var(--text-sub-strong); }
.preview :deep(.pv-row-invalid) td { background: rgba(160, 67, 53, 0.06); }
/* 多列栅格：3 列时 21 字段压到约 11 行，常规屏幕一屏可填完。
   wide（长文本）占 2 列而非整行 —— 否则每行拉满宽度、纵向白白多出数行；
   进一步只把主诉 / 自诉 / 现病史 / 草药 4 项定为 wide（原先 11 项），
   并把控件高度统一压到 small（24px，见 theme.css 的 .compact-form） */
.form-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 0 var(--sp-3);
}
.form-grid .wide {
  grid-column: span 2;
}
.form-grid :deep(.el-form-item) {
  margin-bottom: 6px;
}
.form-grid :deep(.el-form-item__label) {
  font-size: var(--fs-xs);
  line-height: 1.5;
  padding-bottom: 0;
}
/* 校验失败只留字段右上角一枚红点「!」，文案进 hover 气泡。
   #error 插槽会把 EP 默认的 .el-form-item__error（top:100% 的行下红字）整块替换掉，
   所以定位要落在红点自己身上：绝对定位到控件右上角外侧，不占流 → 表单高度恒定。 */
.field-err {
  position: absolute;
  top: -7px;
  right: -5px;
  z-index: 2;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 16px;
  height: 16px;
  border-radius: 50%;
  background: var(--danger);
  color: #fff;
  font-size: 11px;
  font-weight: bold;
  line-height: 1;
  cursor: help;
  outline: none;
  /* 悬停提亮 + 一圈红晕；不做放大：气泡以圆点为锚点，圆点尺寸一变气泡就会跟着漂 5px */
  transition: background-color var(--dur-fast) var(--ease-out), box-shadow var(--dur-fast) var(--ease-out);
}
.field-err:hover,
.field-err:focus-visible {
  background: #8b372c;
  box-shadow: 0 0 0 3px rgba(160, 67, 53, 0.16);
}
.field-err:active {
  box-shadow: 0 0 0 1px rgba(160, 67, 53, 0.1);
}
/* 分区常显：不再折叠，标题只作视觉分隔 */
.form-group {
  margin-bottom: var(--sp-1);
}
.group-hd {
  position: relative;
  padding: var(--sp-1) 0 var(--sp-1) var(--sp-2);
  margin-bottom: 6px;
  font-size: var(--fs-xs);
  font-weight: bold;
  color: var(--ink);
  border-bottom: 1px solid var(--line);
}
/* 竖条取值与面板标题同源（theme.css 的 --hd-bar-*）；垂直位置以行盒中线为准 ——
   原先写死 top:4px，而 13px 字身的行盒中线在 7px 上下，条子会浮在字的上半截外面 */
.group-hd::before {
  content: '';
  position: absolute;
  left: 0;
  top: 50%;
  transform: translateY(calc(-50% + var(--hd-bar-nudge)));
  width: var(--hd-bar-w);
  height: var(--hd-bar-h);
  border-radius: var(--hd-bar-r);
  background: var(--ink-mid);
}
/* 提交按钮吸底，长表单滚动时始终可见*/
.create-actions {
  position: sticky;
  bottom: 0;
  background: var(--surface);
  padding: var(--sp-2) 0;
  border-top: 1px solid var(--line);
  z-index: 1;
}

:deep(.row-active) td {
  background: var(--ink-light) !important;
}
/* 栅格降级：
   1500px 以下如果取消 span 2，21 字段从 11 行降到 8 行，比降到 2 列更省高度；
   1200px 以下 3 列每列已不足 320px，标签左置后控件过窄，才收 2 列 */
@media (max-width: 1560px) {
  .form-grid .wide { grid-column: span 1; }
}
@media (max-width: 1200px) {
  .form-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 900px) {
  .form-grid { grid-template-columns: 1fr; }
}
</style>

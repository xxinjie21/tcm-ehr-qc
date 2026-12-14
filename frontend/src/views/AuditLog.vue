<template>
  <!-- 操作日志页：筛选 + 分页表格 + 导出 CSV（无日志删除入口）
       根节点 .page-fill：短内容时卡片撑到主区底部（V6），不再裸露下半屏纸底 -->
  <div class="page-fill">
    <PanelCard title="操作日志" class="log-card">
      <div class="filter-row">
        <!-- 这两个控件只有 placeholder、没有视觉标签，补 aria-label
             （Chrome 的「No label associated with a form field」检查不认 placeholder） -->
        <el-select v-model="query.action" aria-label="操作类型" placeholder="操作类型" clearable class="fld fld--action">
          <el-option v-for="a in actionOptions" :key="a" :label="a" :value="a" />
        </el-select>
        <el-input
          v-model="query.keyword"
          aria-label="操作人 / 对象关键字"
          placeholder="操作人 / 对象关键字"
          clearable
          class="fld fld--kw"
          @keyup.enter="loadLogsDebounced"
        />
        <!-- 独立操作人筛选：可按角色变形 ——
             管理员能看全部组织，所以自由输入任意用户名；
             组长只能看本组成员与自己，改成下拉，选项就是本组名册，选不到组外的人；
             组员与无组织账号的可见范围本来就只有自己，这一格不出现（省一行无效控件）。 -->
        <el-input
          v-if="operatorMode === 'free'"
          v-model="query.operator"
          aria-label="操作人（精确）"
          placeholder="操作人（精确）"
          clearable
          class="fld fld--op"
          @keyup.enter="loadLogsDebounced"
        />
        <el-select
          v-else-if="operatorMode === 'select'"
          v-model="query.operator"
          aria-label="操作人（本组）"
          placeholder="操作人（本组）"
          clearable
          filterable
          class="fld fld--op"
          @change="loadLogsDebounced"
        >
          <el-option v-for="m in memberOptions" :key="m" :label="m" :value="m" />
        </el-select>
        <!-- 28.8：时间范围。审计最常见的诉求是「某某时间之后发生过什么」 -->
        <el-date-picker
          v-model="dateRange"
          type="datetimerange"
          value-format="YYYY-MM-DD HH:mm:ss"
          range-separator="至"
          start-placeholder="开始时间"
          end-placeholder="结束时间"
          class="fld fld--range"
        />
        <el-button type="primary" circle :loading="loading" title="查 询" aria-label="查 询" @click="loadLogs">
          <AppIcon name="search" />
        </el-button>
        <!-- 导出依赖「日志可用」：加载失败时禁用，避免对空列表做导出。
             与查询一致改纯图标，窄窗（1448）下这一行才放得下 -->
        <el-button circle :loading="exporting" :disabled="logFailed" title="导出 CSV" aria-label="导出 CSV" @click="handleExport">
          <AppIcon name="download" />
        </el-button>
        <span class="tip">共 {{ total }} 条</span>
      </div>

      <!-- 可见范围说明：三档口径不同，不写清楚用户会以为「日志少了」 -->
      <p class="scope-tip">{{ scopeTip }}</p>

      <!-- 28.7：整行可点，跳转到关联对象（objectType/objectId 早已入库，只是没渲染）
           去掉写死的 max-height="520"（V6）：520 在默认 10 条/页时根本触不到、
           形同虚设，调到 50 条/页时又变成「页内滚动 + 卡内滚动」两层嵌套。
           行数由分页控制（10/20/50），超长时统一交给 main 这一个滚动层。 -->
 <!-- 去掉 v-loading 遮罩（它把表头与上一批日志一起盖住了）。
           加载中由下方 #empty 的 EmptyState 渲染骨架屏，表头保持可见。 -->
      <!-- 等高链：.fill-table 吃掉卡内剩余高度，表格 height="100%" 撑满，
           短列表时空白落在表体内（不再堆在分页下面留一大块卡底） -->
      <div class="fill-table">
        <el-table :data="logs" border stripe height="100%" @row-click="onRowClick">
        <el-table-column label="操作时间" width="170" show-overflow-tooltip>
          <template #default="{ row }">{{ fmtDateTime(row.logTime) }}</template>
        </el-table-column>
        <el-table-column prop="operator" label="操作人" width="100" show-overflow-tooltip />
        <!-- 角色列只对「能看到别人日志」的身份有意义：
             组员只看自己，而自己恒为「用户」，这一列全是同一个值，占 90px 却没信息量。
             管理员与组长要分辨组内谁是管理员，保留。 -->
        <el-table-column v-if="showRoleColumn" prop="role" label="角色" width="90" show-overflow-tooltip />
        <!-- 所属组织：一眼看出这条日志产生在哪个组（组长只看本组，显示的是同一组名） -->
        <el-table-column label="所属组织" width="150" show-overflow-tooltip>
          <template #default="{ row }">{{ row.orgName || '—' }}</template>
        </el-table-column>
             <!-- 操作类型要能整词读完：最长的动作标签（「批量解析-重试失败」）含标签内边距需要 126px，
             132 列宽留 6px 余量；超出时 show-overflow-tooltip 悬停给全文
             （EP 用 cell 的 scrollWidth > clientWidth 判定，标签超宽同样命中）。
             其余会截断的列（所属组织 / 操作对象 / 关联对象 / 详情）也带这条。 -->
        <el-table-column label="操作类型" width="132" show-overflow-tooltip>
          <template #default="{ row }">
            <el-tag size="small" :type="tagType(row.action)" effect="plain">{{ row.action }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="target" label="操作对象" width="200" show-overflow-tooltip />
        <el-table-column label="关联对象" width="180" show-overflow-tooltip>
          <template #default="{ row }">
            <el-button
              v-if="row.objectType && row.objectId"
              link
              type="primary"
              size="small"
              @click.stop="openObject(row)"
            >
              {{ row.objectType }} · {{ row.objectId }}
            </el-button>
            <span v-else>—</span>
          </template>
        </el-table-column>
        <el-table-column prop="detail" label="详情" min-width="240" show-overflow-tooltip />
        <!-- 空态分两种：确实没日志 vs 加载失败（后者才给「重试」入口） -->
        <template #empty>
          <EmptyState
            :failed="logFailed"
            :loading="loading"
            loading-text="正在读取操作日志…"
            :text="logFailed ? '日志加载失败' : '暂无日志记录'"
            @retry="loadLogs"
          />
        </template>
      </el-table>
      </div>

      <el-pagination
        v-model:current-page="query.page"
        v-model:page-size="query.pageSize"
        :page-sizes="PAGE_SIZES_STANDARD"
        :total="total"
        layout="total, sizes, prev, pager, next, jumper"
        :disabled="loading"
        style="margin-top: var(--sp-3); justify-content: flex-end"
        @current-change="loadLogs"
        @size-change="handleSizeChange"
      />
    </PanelCard>
  </div>
</template>

<script setup>

/**
 * 页面：审计日志（路由 /audit-log）
 * 区域：筛选条（操作类型 / 操作人 / 时间区间）、日志表、分页、导出。
 * 接口：GET /api/logs、GET /api/logs/actions、GET /api/logs/export。
 * 流程：进页拉列表与类型选项 → 改筛选重查 → 按当前筛选导出 CSV。
 * 边界：翻页用 signal 取消旧请求；可见范围由后端按角色与组织收窄，页面只展示。
 */

// 操作日志页：管理员查看审计留痕。
// 对外只提供两个入口 —— 查询/分页（只读）与导出 CSV。
// 日志只增不删（§七 L3）：界面不提供删除入口，清理只能由运维人工归档。
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import PanelCard from '@/components/PanelCard.vue'
import EmptyState from '@/components/EmptyState.vue'
import { usePagedList } from '@/composables/usePagedList'
import { useUrlFilters } from '@/composables/useUrlFilters'
import { getLogs, getLogActions, exportLogs } from '@/api/log'
import { listMembers } from '@/api/org'
import { saveBlob } from '@/utils/download'
import { fmtDateTime } from '@/utils/format'
import { debounce } from '@/utils/debounce'
import { PAGE_SIZES_STANDARD } from '@/utils/constants'
import { useUserStore } from '@/stores/user'

// 图例配色；具体选项由后端返回，未匹配到的走默认色
const TAG_TYPES = {
  数据清洗: 'warning',
  数据集导出: 'primary',
  词典导入: 'success',
  词典回滚: 'info',
  词典转换: 'primary',
  病历导入: 'success',
  病历修改: 'primary',
  病历删除: 'danger'
}

// 操作类型下拉候选：由后端返回，不在前端硬编码枚举
const userStore = useUserStore()

/**
 * 可见范围说明：后端按身份过滤，前端把口径写出来，
 * 否则用户看到日志「少了」会以为系统丢数据。
 * 三档：管理员全部 / 组长本组成员与自己 / 其余人只看自己。
 */
const scopeTip = computed(() => {
  if (userStore.isAdmin) return '可见范围：全部组织的操作记录。'
  if (userStore.isOrgOwner) return '可见范围：本组成员的全部操作记录，以及你自己的操作记录。'
  if (userStore.hasOrg) return '可见范围：仅你本人的操作记录。'
  return '可见范围：仅你本人的操作记录（你还没有加入任何组织）。'
})

const actionOptions = ref([])

/**
 * 操作人筛选的形态，跟着可见范围走：
 * free = 自由输入（管理员）/ select = 本组名册下拉（组长）/ none = 不显示（组员与无组织）。
 */
const operatorMode = computed(() => {
  if (userStore.isAdmin) return 'free'
  if (userStore.isOrgOwner && userStore.hasOrg) return 'select'
  return 'none'
})

/** 组长下拉的本组名册：只列本组成员，选不到组外账号 */
const memberOptions = ref([])

/** 「角色」列：组员的列表里全是「用户」，只对他隐藏 */
const showRoleColumn = computed(() => operatorMode.value !== 'none')

// 拉取操作类型候选；失败退化为空列表，仍可用关键字搜索
const loadActions = async () => {
  try {
    const res = await getLogActions()
    actionOptions.value = res.data || []
  } catch {
    actionOptions.value = []
  }
}

/** 导出文件名的时间戳：与后端归档名（audit-archive-YYYYMMDD_HHmmss_SSS.csv）同一格式，
    毫秒时间戳既不可读、也与系统里另一个日志文件名风格不一致 */
const auditStamp = () => {
  const d = new Date()
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}_${p(d.getHours())}${p(d.getMinutes())}${p(d.getSeconds())}_${p(d.getMilliseconds())}`
}

// 查询条件；page / pageSize 直接双向绑定分页组件（与其余列表页与 /api/logs 契约一致）。
// 28.8：operator 精确匹配、startTime/endTime 闭区间时间范围，随 query 一起进 URL（可分享）。
const query = reactive({
  action: '', keyword: '', operator: '', startTime: '', endTime: '', page: 1, pageSize: 10
})
// 日期选择器要数组、query 要两个字符串字段；用 computed 双向桥接，避免在 query 里存数组导致 URL 序列化难看
const dateRange = computed({
  get: () => (query.startTime && query.endTime ? [query.startTime, query.endTime] : []),
  set: (v) => {
    query.startTime = v?.[0] || ''
    query.endTime = v?.[1] || ''
  }
})
const exporting = ref(false)
// 列表骨架统一走 usePagedList；本页失败要「清空 + 标记」（不退化成展示编造的日志，
// 空态据此给重试入口、导出按钮据此禁用），故三个开关都用默认
const { list: logs, total, loading, failed: logFailed, load: loadLogs } = usePagedList({
  fetcher: (signal) => getLogs(query, { signal }),
  extract: (res) => ({ list: res.data?.list, total: res.data?.total })
})
// 关键词/操作人回车连发防抖：300ms 内只发最后一次，
// AbortController 兜底已发出的旧请求
const loadLogsDebounced = debounce(loadLogs, 300)

// 操作类型 → el-tag 配色；未登记的走默认色
const tagType = (action) => TAG_TYPES[action] || 'primary'

// 关联对象跳转：目前唯一写入对象标识的是病历（RecordController.logOnObject），
// 其余类型先如实告知「暂不支持」，不做一个点了没反应的按钮。
const router = useRouter()
const openObject = (row) => {
  if (!row.objectType || !row.objectId) return
  if (row.objectType === 'record') {
    router.push({ path: '/records', query: { recordId: row.objectId } })
    return
  }
  ElMessage.info(`暂不支持跳转到 ${row.objectType} 对象`)
}
const onRowClick = (row) => openObject(row)

// 对标 E5「可分享视图」：本页把 page/pageSize 放在 query 里，所以组合式传 null、
// 由它认 state 上的这两个键；defaults 明确 1/10 是默认值，免得链接里出现 ?page=1。
// 审计页是最典型的分享场景：「按这个条件筛出来的日志」发给同事。
useUrlFilters(query, null, null, { defaults: { page: 1, pageSize: 10 } })

// 每页条数变化回到第 1 页
const handleSizeChange = () => {
  query.page = 1
  loadLogs()
}

// 导出当前筛选结果为 CSV：文件由后端生成，前端只负责触发浏览器下载
const handleExport = async () => {
  // 1. 置导出态：按钮 loading，避免重复导出
  exporting.value = true
  try {
    // 2. 让后端按当前筛选条件生成 CSV
    const blob = await exportLogs(query)
    // 3. 交给浏览器触发下载（文件名带可读时间戳）
    saveBlob(blob, `audit-logs-${auditStamp()}.csv`)
  } catch {
    // 拦截器已按实际状态（超时 / 无权限 / 服务异常）给出提示，这里不再叠加泛化文案
  } finally {
    // 无论成败都复位导出态
    exporting.value = false
  }
}

/** 拉取本组成员名册（组长筛选用）；失败退化为空列表，仍可用关键字搜索 */
const loadMembers = async () => {
  if (operatorMode.value !== 'select') return
  try {
    const res = await listMembers(userStore.orgId)
    memberOptions.value = (res.data || [])
      .map((m) => m.username)
      .filter((n) => n && n !== '(已注销)')
  } catch {
    memberOptions.value = []
  }
}

// 进页面并行拉取「操作类型候选」「本组名册」「首屏日志」
onMounted(() => {
  // 组员与无组织账号没有操作人筛选：地址栏里带来的 operator 直接清掉，
  // 否则会得到一个恒为空的列表，看起来像「日志丢了」
  if (operatorMode.value === 'none') {
    query.operator = ''
  }
  loadActions()
  loadMembers()
  loadLogs()
})
</script>

<style scoped>
.scope-tip {
  margin: var(--sp-2) 0 0;
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
/* 筛选行：单行排列，窄屏自动换行 */
.filter-row {
  display: flex;
  gap: var(--sp-3);
  align-items: center;
  flex-wrap: wrap;
}
/* 行尾「共 N 条」与同排控件同字号、同 32px 行高 —— 否则小一号的字在居中对齐下
   底边会比输入框文字高约 1px，看着就是「没对齐」 */
.filter-row .tip {
  font-size: var(--fs-base);
  line-height: 32px;
}
/* 控件宽度改弹性 —— 140/200/140/360 四个写死 px 撑不住不同屏宽，
   宽屏右侧留空、1366 屏时间区间挤成 200px 放不下完整日期时间。
   现在各字段给 min/max，时间区间吃剩余宽度。 */
.filter-row .fld--action { flex: 0 1 170px; min-width: 130px; max-width: 220px; }
.filter-row .fld--kw { flex: 1 1 220px; min-width: 170px; max-width: 320px; }
.filter-row .fld--op { flex: 0 1 170px; min-width: 130px; max-width: 220px; }
.filter-row .fld--range { flex: 2 1 380px; min-width: 300px; max-width: 560px; }
.filter-row .el-select,
.filter-row .el-input,
.filter-row .el-date-editor { width: 100%; min-width: 0; }
/* 等高链（照 Qc.vue .grid-2 写法）：page-fill 已把卡拉到主区底部，
   卡本身改纵列弹性容器，正文拿到确定高度后再把高度传给吃满的表格。
   环上任一断了都会让高度退化为 auto、表格缩回内容高、卡底又空一块。 */
/* 关键：全局 .page-fill 用的是 min-height，min-height 不是确定高度——内容一超过它，
   容器就按内容长高，flex:1 子项不再「填充剩余」，el-table height="100%" 解析到 auto
   父级退回内容高、整卡被撑出过视口。这里本页覆写为**确定 height**，让 flex:1 在
   固定高度内封顶：短列表表格吃满空白，行多时表体内滚、分页与卡底都留在视口内。 */
.page-fill {
  height: calc(100vh - 186px);
}
.log-card {
  display: flex;
  flex-direction: column;
  /* flex 子项默认 min-height:auto 禁止收缩：卡片 min-content 874 > 容器 802 会撑出容器断链。
     置 0 让卡片被 .page-fill 的确定高度压住，再逐层下传 */
  min-height: 0;
}
.log-card :deep(.panel-bd) {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: auto;
}
/* 表格吃掉卡内剩余高度；margin-top 承接筛选条/口径说明与表格的间距 */
.fill-table {
  flex: 1 1 auto;
  min-height: 0;
  margin-top: var(--sp-3);
}
</style>

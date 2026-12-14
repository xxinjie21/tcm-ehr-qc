<template>
  <!--
    病历列表（共享）。

    为什么抽出来：「病历数据」与「结构化解析」两页的病历列表列定义逐字相同
    （连注释都写着「列口径与病历数据一致」），各自维护一份时要改两处 ——
    将来加一列（如评分）漏一处就出现「同一字段两页显示不一致」。

    两页的差异全部走 props / slot，不在这里写死：
      · 选择列：Records 需要批量操作，NlpExtract 不需要
      · 操作列：各页按钮不同，用 action 插槽由页面自己填
      · slim：NlpExtract 左栏「选择病历」用 —— 该栏是窄分栏（约 460~600px），
        8 列全渲染会把摘要挤没并冒出不可发现的横向滚动条；slim 只留
        「病历ID / 摘要 / 操作」三列，其余信息在该页右侧详情区可见
        （载入后有完整原文与结构化结果），列表里不必重复摆一遍。
        默认不传 slim：列与未加 slim 时逐列一致，病历数据 / 复核等共用页不受影响。
  -->
  <el-table
    ref="tableRef"
    :data="rows"
    border
    size="small"
    :class="{ 'rt-mt': !flush }"
    :max-height="height ? undefined : maxHeight"
    :height="height || undefined"
    :row-class-name="rowClassName"
    :highlight-current-row="highlightCurrent"
    @selection-change="$emit('selection-change', $event)"
    @row-click="(row, col, e) => $emit('row-click', row, col, e)"
    @sort-change="onSortChange"
  >
    <el-table-column v-if="selectable" type="selection" width="46" />
    <!-- 病历 ID 是 36 字符的 UUID：常态下没人读它，却固定吃掉 320px，
         把「摘要」挤到只剩半行可见（结构化解析页实拍可见：ID 完整、摘要被截）。
         这里只做长度收敛 —— 常态显示前 8 位（支持场景足以口头报出），悬停给全文。
         数据侧另有更可读的 registrationNo / outpatientNo，但它们各有语义（挂号号 / 门诊号），
         不适合冒充「病历 ID」，故不在此处替换。
         8 位 UUID 加单元格内边距约 83px，96 列宽留 13px 余量；省下的宽度给「登记号」——
         登记号是定长 16 位数字（约 126px + 20px 内边距），150 以下必被硬切。
         span 强制 nowrap，避免行高被折成两行。 -->
    <el-table-column label="病历ID" :width="slim ? 110 : 96">
      <template #default="{ row }">
        <el-tooltip :content="row.id || '—'" placement="top">
          <span class="id-nowrap">{{ (row.id || '—').slice(0, 8) }}</span>
        </el-tooltip>
      </template>
    </el-table-column>
    <el-table-column v-if="showNo && !slim" label="登记号" width="176">
      <template #default="{ row }">
        <el-tooltip v-if="row.registrationNo" :content="row.registrationNo" placement="top">
          <span class="id-nowrap id-ellipsis">{{ row.registrationNo }}</span>
        </el-tooltip>
        <span v-else class="tip">—</span>
      </template>
    </el-table-column>
    <el-table-column prop="summary" label="摘要" min-width="200" show-overflow-tooltip />
    <!-- 以下 5 列在 slim 模式下不渲染（v-if）：窄栏只承担「挑一份」的职责，
         评分/分级/来源/接诊时间/年龄·性别在 NlpExtract 页载入病历后的右侧详情区可见；
         默认模式（不传 slim）这些列原样渲染，列序、宽度与配色均不变。 -->
    <!-- 评分与分级成对：分级是结论、评分是量值，只给分级看不出差多少分。
         B3：评分/接诊时间两列开放列头排序（sortable="custom" 只发事件、不做本地排序，
         由页面把 sortBy/sortOrder 放进查询，后端走 RecordFilter 白名单）。 -->
    <el-table-column v-if="!slim" prop="score" label="评分" width="80" align="center" sortable="custom">
      <template #default="{ row }">
        <!-- 低分判无效是常态（分数与分级自洽），不必解释；需要解释的是「无效却 60 分以上」——
             这类记录来自「判无效时保留原分数」的路径（复核不通过会保留判无效前的评分），
             不加标注会被当成「高分却判无效」的错数据。 -->
        <el-tooltip
          v-if="row.score != null && row.grade === '无效' && row.score >= 60"
          content="分级判为无效，但分数是判无效之前的评分（如复核不通过会保留原分），不代表现阶段的质控评价"
          placement="top"
        >
          <span :class="scoreClass(row.grade)">{{ row.score }}<i class="score-mark">*</i></span>
        </el-tooltip>
        <span v-else-if="row.score != null" :class="scoreClass(row.grade)">{{ row.score }}</span>
        <span v-else class="tip">—</span>
      </template>
    </el-table-column>
    <!-- 28.12：分级与「评分」列一起按档上色，两列口径一致；
         分级是结论、评分是量值，结论更该一眼可辨。配色口径沿用 utils/grade.js -->
    <el-table-column v-if="!slim" label="分级" width="90" align="center">
      <template #default="{ row }">
        <el-tag v-if="row.grade" size="small" effect="plain" :type="gradeTagType(row.grade)">{{ row.grade }}</el-tag>
        <span v-else class="tip">—</span>
      </template>
    </el-table-column>
    <!-- 人工修改标记：该条结构化数据被人工改过（复核修正 / 手工改结构化数据），
         不是模型原样抽的。标出来是为了评估模型准确率时能排除它。 -->
    <el-table-column v-if="!slim" label="来源" width="80">
      <template #default="{ row }">
        <el-tooltip
          v-if="row.manuallyEdited"
          content="本条结构化数据含人工修改，清洗归一会跳过；统计模型准确率时请排除"
          placement="top"
        >
          <el-tag size="small" type="warning" effect="plain">人工修改</el-tag>
        </el-tooltip>
        <!-- 复核通过但一个字没改：manuallyEdited=false，只有 reviewed 能说明「人看过」 -->
        <el-tooltip
          v-else-if="row.reviewed"
          content="该病历经过人工复核（结构化数据未被改动）；机器自动判定不算"
          placement="top"
        >
          <el-tag size="small" type="info" effect="plain">人工复核</el-tag>
        </el-tooltip>
        <span v-else class="tip">模型</span>
      </template>
    </el-table-column>
    <!-- 接诊时间：常态只到日，悬停给秒级原值。
         只到日是有意的 —— 演示数据的时间分量是脱敏噪声（57% 落在非门诊时段，
         会出现凌晨 2 点接诊），常态展示等于把噪声摆在列表上 -->
    <el-table-column v-if="!slim" prop="visit_time" label="接诊时间" width="120" sortable="custom">
      <template #default="{ row }">
        <VisitTimeCell :visit-time="row.visitTime" />
      </template>
    </el-table-column>
    <!-- 年龄/性别：单块自包含，两字段后端追加、向后兼容 -->
    <el-table-column v-if="!slim" label="年龄/性别" width="90">
      <template #default="{ row }">
        <AgeGenderCell :age="row.age" :gender="row.gender" />
      </template>
    </el-table-column>
    <!-- 操作列由页面自己填：Records 是编辑/删除，NlpExtract 是载入，Qc 是扣分明细 -->
    <el-table-column v-if="$slots.action" label="操作" :width="actionWidth" fixed="right">
      <template #default="scope">
        <slot name="action" v-bind="scope" />
      </template>
    </el-table-column>
    <!-- 空态：页面给了就用页面的（各页文案与失败态不同）。没给时：
         P0-3 起加载中渲染共享骨架屏 —— 表头照常可见、不挂遮罩（原 v-loading 会把
         表头与上一批行一起盖住）；加载完仍无数据才落回 Element 默认「暂无数据」 -->
    <template #empty>
      <slot name="empty">
        <LoadingSkeleton v-if="loading" variant="table" :rows="5" :label="loadingText" />
      </slot>
    </template>
  </el-table>
</template>

<script setup>

/**
 * 组件：病历表格（页面 /records 主列表）。
 * 区域：排序、行勾选、摘要列（登记号 / 主诉 / 科室 / 评分 / 分级 / 状态）、行操作、空态。
 * 接口：无请求，数据与事件由父组件传入和监听。
 * 流程：父组件传 rows 与 loading → 渲染表格 → 勾选 / 排序 / 行点击 emit 给父组件处理。
 * 边界：加载中显示骨架；空数据区分「没查到」与「筛选后为空」；列宽保证登记号不截断。
 */

/**
 * 病历列表（共享）：病历ID / 摘要 / 评分 / 分级 / 接诊时间 / 年龄·性别 + 操作插槽。
 *
 * <p>不接管请求与分页状态 —— 那些各页差异大（范围不同、有的要批量选择）。
 * 本组件只负责「列口径」，让同一份病历在所有列表里长得一样。</p>
 *
 * <p>slim 模式（结构化解析页左栏窄分栏专用）：只渲染「病历ID(90) / 摘要 / 操作」，
 * 其余 5 列不渲染；被省略的信息在该页右侧详情区可见，列表不重复展示。
 * 默认（不传 slim）的列集、列序、宽度与配色与未加 slim 时完全一致。</p>
 */
import { ref, watch } from 'vue'
import VisitTimeCell from '@/components/cells/VisitTimeCell.vue'
import AgeGenderCell from '@/components/cells/AgeGenderCell.vue'
import LoadingSkeleton from '@/components/LoadingSkeleton.vue'
import { gradeClass, gradeTagType } from '@/utils/grade'
import { swapFade } from '@/utils/settle'

const props = defineProps({
  /** 病历行数组（SearchVO.Item[]） */
  rows: { type: Array, default: () => [] },
  loading: { type: Boolean, default: false },
  /**
   * 加载中的说明文案。不再喂给 v-loading 遮罩（遮罩已移除），而是作为
   * 骨架屏上方那句说明渲染（没传 `empty` 插槽时）。
   */
  loadingText: { type: String, default: '正在读取病历…' },
  /** 是否显示多选列 */
  selectable: { type: Boolean, default: false },
  /**
   * 是否显示「登记号」列。
   *
   * 默认 false：临床侧靠登记号定位单条病历（病历数据页要用），
   * 而质控 / 复核 / 解析这些按范围工作的页面没有这一列也不会少信息 ——
   * 病历 ID 已经占了一列，两列并列会把摘要挤窄。
   */
  showNo: { type: Boolean, default: false },
  /** 点击行是否高亮（列表页通常要） */
  highlightCurrent: { type: Boolean, default: false },
  rowClassName: { type: [String, Function], default: '' },
  maxHeight: { type: [String, Number], default: 420 },
  /**
   * 定高：与 maxHeight **二选一**，传了它就用定高、忽略 maxHeight。
   * 用途：卡片与兄弟组件等高、需要表格**撑满**卡内剩余高度时（如质控页「AI 预检列表」
   * 与左侧「扣分构成」并排，结构化解析页左栏「选择病历」与右栏工作区等高）。
   * maxHeight 只封顶不撑高 —— 数据不满时表格会缩回内容高，其余高度就空在卡片底部；
   * 定高则表体始终占满，「空态」也在表体内居中。
   * 传 `"100%"` 即可：Element Plus 把字符串原样写进根元素 style，高度由 CSS 解析 ——
   * 前提是父容器高度确定（页面侧用 .fill-table 这类「flex 吃掉剩余空间」的容器保证）。
   */
  height: { type: [String, Number], default: '' },
  /** 操作列宽度：按钮多的一页给大一些 */
  actionWidth: { type: [String, Number], default: 90 },
  /**
   * 窄栏瘦身模式：只留「病历ID / 摘要 / 操作」三列，其余 5 列不渲染。
   * 使用场景：NlpExtract 左栏「选择病历」—— 该栏宽仅约 460~600px，
   * 8 列全渲染会把摘要挤没并冒出不可发现的横向滚动条。
   * 被省略的信息（评分/分级/来源/接诊时间/年龄·性别）在该页右侧详情区可见，
   * 列表只承担「挑一份」的职责。默认 false，共用本组件的其它页面不受影响。
   */
  slim: { type: Boolean, default: false },
  /**
   * 顶边距清零：表格是卡片正文的第一个内容时传 true。
   * <p>把这 12px 写在行内 style 上时，「卡内首行表格」的表头比同卡
   * 其它内容、以及并排卡片的首行低一格（质控页：右表表头 463、左卡首行 435）。
   * 行内样式外部 CSS 盖不动，只能靠 !important；用 class 后由本组件统一管，
   * 需要贴齐的页面传 flush 即可，不必再写 !important。
   */
  flush: { type: Boolean, default: false }
})

const emit = defineEmits(['selection-change', 'row-click', 'sort-change'])

// B3：列头排序（custom 模式，不做本地排序）→ 把 el-table 的 {prop, order} 映射成
// 后端白名单字段与方向（prop 已是 DB 列名：score / visit_time）；order=null 表示清序。
// 页面收到后把 sortBy/sortOrder 放进查询并回第 1 页重查；白名单外的值由后端回落默认序。
const onSortChange = ({ prop, order }) => {
  emit('sort-change', {
    sortBy: order ? prop || '' : '',
    sortOrder: order === 'ascending' ? 'asc' : order === 'descending' ? 'desc' : ''
  })
}

const tableRef = ref(null)

/* 数据换代时整块交叉淡化：
   筛选把 20 行换成 7 行，行数与高度都会变，逐行动画没意义 —— 让整块「暗一下再亮」，
   视觉上是「换了一批」，而不是「一堆数字突然变了」。
   实现要点：
     · watch 用 flush:'pre' —— 回调跑在 DOM 更新**之前**，此时屏幕还是旧数据；
     · 淡出那 90ms 里 Vue 完成 DOM 替换（透明时换，看不见跳变），再淡入 160ms，合计 250ms；
     · 只动 opacity，不碰高度与位置；结束时 cancel 掉自己那两段动画，不留 fill。
   ⚠️ 容器是 el-table 本体，里面有 el-tooltip（行内提示）。它们只在悬停时出现，
      而本动画 250ms 内不会有人去悬停，且动画结束即 cancel（opacity 回到 1，
      不再创建包含块）—— 按工单红线评估后判定可用。操作列里没有 el-select / el-dialog。 */
watch(
  () => props.rows,
  (next, prev) => {
    const a = prev || []
    const b = next || []
    // 首屏装载（0 → N）不做淡化：那时整页还在入场，再淡一次是双重表演
    if (!a.length || !tableRef.value?.$el) return
    // 同一个对象（页面原地改 row 字段，如评分回填）不淡化，只认「换了一批」
    if (a.length === b.length && a.every((r, i) => r === b[i])) return
    swapFade(tableRef.value.$el, null)
  },
  { flush: 'pre' }
)

// 代理 el-table 的方法：页面拿到的 ref 是本组件，直接 tableRef.value.clearSelection()
// 会是 undefined（?. 让它静默空操作 → 批量删除后选中态不复位）。
// 在这里代理掉，页面代码就不用知道中间隔了一层组件。
const clearSelection = () => tableRef.value?.clearSelection()
const toggleRowSelection = (row, selected) => tableRef.value?.toggleRowSelection(row, selected)

defineExpose({ clearSelection, toggleRowSelection })

// 评分配色：按后端返回的「分级」着色，不按分数重算阈值。
// 阈值由后端规则决定且管理员可改（utils/grade.js 明确「前端不写死数值」），
// 写死 `s >= 90 / s >= 60` 时，管理员改合格线后配色就会与服务端结论矛盾。
const SCORE_CLASS = { 'is-ok': 'score-ok', 'is-mid': 'score-mid', 'is-bad': 'score-low' }
const scoreClass = (grade) => SCORE_CLASS[gradeClass(grade)] || 'score-mid'
</script>

<style scoped>
/* 表格与上方内容（筛选行 / 操作行）的固定间距。放在 class 而不是行内 style 上：
   行内样式外部无法覆盖，卡内首行场景只能靠 !important 硬顶（见 flush prop 注释）。 */
.rt-mt { margin-top: var(--sp-3); }
.id-nowrap { display: inline-block; white-space: nowrap; }
/* 登记号这类定长数字：列宽够时整串显示，被压窄时以省略号收尾并保留悬停全文，
   而不是被单元格裁掉半截数字（半截数字会被读成另一个号）。 */
.id-ellipsis {
  display: block;
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
}
.score-ok { color: var(--ink-mid); font-weight: 600; }
.score-mid { color: var(--ochre-text); }
.score-low { color: var(--danger); }
/* 「无效」记录保留分数时的角标：与数字同色系、上标，不改变列宽与排序语义 */
.score-mark {
  font-style: normal;
  font-size: 0.75em;
  vertical-align: super;
  margin-left: 1px;
}
</style>

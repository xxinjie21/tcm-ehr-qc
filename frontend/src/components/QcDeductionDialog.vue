<template>
  <!-- 扣分明细弹窗：评分/分级 + 评分构成瀑布 + 扣分明细表。
       从 Qc.vue 抽出：纯展示，只依赖父页传入的 detail 快照与合格线。 -->
  <el-dialog
    :model-value="modelValue"
    title="规则预检单（扣分明细）"
    width="min(1080px, 94vw)"
    top="7vh"
    @update:model-value="(v) => emit('update:modelValue', v)"
  >
    <!-- 弹窗内容单栏：评分 / 分级 → 评分构成瀑布 → 扣分明细表 -->
    <div v-if="detail">
      <div class="ded-col">
        <!-- 未落库评分：列表里「评分 / 分级」是「—」，弹窗里却有分有级 ——
             同一份数据两种呈现，用户会以为列表坏了。这里说明本单是现算预检、按过不写库。 -->
        <div v-if="stored && stored.score == null" class="preview-note">
          该病历尚未落库评分（列表显示「—」）；本单为现算预检结果，未写入库内。
          需要写库请用页首「质控评分计算」或复核页提交。
        </div>
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="评分">{{ detail.score }}</el-descriptions-item>
          <el-descriptions-item label="分级">{{ detail.grade }}</el-descriptions-item>
        </el-descriptions>

        <!-- 评分构成瀑布：100 分起逐项扣到最终分，一眼看分扣在哪 -->
        <div class="sd-title">评分构成（100 分起，逐项扣）</div>
        <div class="wf">
          <div class="wf-item"><span class="wf-l">总分</span><b class="wf-num">100</b></div>
          <div v-for="(d, i) in detail.deductions" :key="i" class="wf-item">
            <span class="wf-l">{{ d.type }} · {{ d.item }}</span>
            <b class="wf-num neg">-{{ d.points }}</b>
          </div>
          <div class="wf-item end">
            <span class="wf-l">最终得分</span>
            <b class="wf-num">{{ detail.score }}</b>
            <span class="wf-grade" :class="gradeClass(detail.grade)">{{ detail.grade }}</span>
          </div>
        </div>
        <div class="wf-note">
          合格线 {{ qualifiedText }} 分
          <template v-if="distanceToQualified != null">，距合格线还差 {{ distanceToQualified }} 分</template>
        </div>

        <div class="sd-title">扣分明细（合计 -{{ detailTotal }} 分）</div>
        <el-table :data="detail.deductions" border size="small" max-height="340">
          <el-table-column prop="type" label="类型" width="110" />
          <el-table-column prop="item" label="项" width="90" />
          <el-table-column prop="points" label="扣分" width="70">
            <template #default="{ row }">-{{ row.points }}</template>
          </el-table-column>
          <el-table-column prop="reason" label="原因">
            <template #default="{ row }">
              <div class="ded-reason">{{ row.reason }}</div>
                   <!-- 术语未标准化这条要说明白「哪些词没收录」。后端 reason 已直接带词名
                   （如「症状 1：杂梦」），此时只显示原因行即可；老数据（reason 里没有词名）仍用
                   下面的标签补一份清单。missedNormTerms 与后端同一口径（normLevel 缺失即未命中）。 -->
              <div
                v-if="row.type === '术语未标准化' && missedTerms.length && !String(row.reason || '').includes('：')"
                class="missed"
              >
                <span class="missed-lbl">未命中词典的词（共 {{ missedCount }} 个）：</span>
                <span class="missed-list">
                  <el-tag
                    v-for="(m, i) in missedTerms"
                    :key="i"
                    size="small"
                    type="warning"
                    effect="plain"
                  >{{ m.term }}<template v-if="m.count > 1">×{{ m.count }}</template></el-tag>
                </span>
              </div>
            </template>
          </el-table-column>
          <template #empty><div class="ok">无扣分项</div></template>
        </el-table>
      </div>
    </div>
    <template #footer>
      <el-button @click="emit('update:modelValue', false)">关闭</el-button>
    </template>
  </el-dialog>
</template>

<script setup>

/**
 * 组件：扣分明细弹窗（页面 /qc-check 评分结果、/records 详情质控页签）。
 * 区域：总分与分级、按维度分组的扣分条目、逻辑冲突清单。
 * 接口：无直接请求，数据由父组件传入（父组件调 POST /api/qc/score）。
 * 流程：接收评分结果 → 按维度聚合 → 冲突项单独高亮。
 * 边界：无扣分显示「无扣分项」；未评分显示空态，不显示 0 分。
 */

// 扣分明细弹窗：detail 由父页在打开前取好；合格线随规则变化传入，
// 阈值未就绪时统一显示「—」，不再退回 90（那个 90 是后端出厂默认值的拷贝）。
import { computed } from 'vue'
import { gradeClass as gradeClassOf, THRESHOLD_PLACEHOLDER } from '@/utils/grade'
import { missedNormTerms } from '@/utils/structured'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  detail: { type: Object, default: null },
  /** 该病历的 structuredData：供「未命中标准词典」列出具体词；null 则只显示原因行 */
  structuredData: { type: Object, default: null },
  /** 库里已落库的评分 { score, grade }：score 为 null 表示未评分，用于说明本单是预检 */
  stored: { type: Object, default: null },
  qualified: { type: Number, default: null }
})
const emit = defineEmits(['update:modelValue'])

// 分级 → 样式类：读 utils/grade.js 的唯一副本
const gradeClass = gradeClassOf

const qualifiedText = computed(() =>
  props.qualified == null ? THRESHOLD_PLACEHOLDER : props.qualified
)
const distanceToQualified = computed(() =>
  props.qualified == null ? null : Math.max(0, props.qualified - (props.detail?.score ?? 0))
)
// 扣分合计：弹窗里直接给出，省得用户在长表里自己加
const detailTotal = computed(() =>
  (props.detail?.deductions || []).reduce((s, d) => s + (d.points || 0), 0)
)
// 未命中标准词典的具体词（structuredData 可能被存成 JSON 字符串，兼容一下）
const missedTerms = computed(() => {
  let vo = props.structuredData
  if (typeof vo === 'string') {
    try {
      vo = JSON.parse(vo)
    } catch {
      vo = null
    }
  }
  return missedNormTerms(vo)
})
// 实体口径合计（同一词 ×2 计 2 个），与后端「有 N 个实体未命中」的 N 对齐
const missedCount = computed(() =>
  missedTerms.value.reduce((s, m) => s + (m.count || 0), 0)
)
</script>

<style scoped>
/* 弹窗内的小节标题 */
.sd-title {
  font-size: var(--fs-base);
  font-weight: bold;
  color: var(--ink);
  margin: var(--sp-3) 0 var(--sp-2);
}
/* 扣分明细弹窗的内容列 */
.ded-col {
  min-width: 0;
  /* 瀑布逐项累加 + 明细表行多时整体超高：弹窗内部滚动，页脚「关闭」始终可见
     （与规则配置弹窗 .rc 同策略；明细表自身仍按 max-height=340 内滚） */
  max-height: 72vh;
  overflow-y: auto;
}
.ded-col .sd-title:first-child {
  margin-top: 0;
}
/* 「无扣分项」等正向文案 */
.ok {
  padding: var(--sp-2);
  color: var(--ink-mid);
  font-size: var(--fs-xs);
}
/* 未落库评分的说明条：淡底色、贴在评分表上方，不与扣分项抢视觉重量 */
.preview-note {
  margin-bottom: var(--sp-2);
  padding: var(--sp-2) var(--sp-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-sm);
  background: var(--paper);
  color: var(--text-sub-strong);
  font-size: var(--fs-xs);
  line-height: 1.6;
}
/* ===== 评分构成瀑布 ===== */
.wf {
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  padding: var(--sp-2) var(--sp-3);
  margin-bottom: var(--sp-2);
  background: var(--paper);
}
/* 瀑布单行：标签 + 数值（扣分用 danger） */
.wf-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: var(--sp-1) 0;
  font-size: var(--fs-xs);
}
.wf-item .wf-l {
  flex: 1 1 auto;
  color: var(--ink);
}
.wf-item .wf-num {
  flex: 0 0 auto;
  color: var(--ink);
}
.wf-item .wf-num.neg {
  color: var(--danger);
}
.wf-item.end {
  border-top: 1px solid var(--line);
  margin-top: var(--sp-1);
  padding-top: 6px;
}
/* P4.11：最终得分要突出扫读，字号比扣分项（默认）放大一档加粗 */
.wf-item.end .wf-num {
  font-size: var(--fs-title);
  font-weight: 700;
}
/* 最终得分旁的分级胶囊 */
.wf-grade {
  font-size: var(--fs-xs);
  padding: var(--sp-1) var(--sp-2);
  border-radius: var(--radius-md);
}
.wf-grade.is-ok {
  background: var(--ink-light);
  color: var(--ink);
}
.wf-grade.is-mid {
  background: var(--ochre-light);
  color: var(--ochre-strong);
}
.wf-grade.is-bad {
  background: var(--danger-surface);
  color: var(--el-color-danger-dark-2);
}
/* 合格线说明 */
.wf-note {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  margin-bottom: 10px;
}
/* 「原因」列：原因行与未命中清单分层，标签可换行、不压占整行 */
.ded-reason {
  line-height: 1.6;
}
.missed {
  margin-top: 4px;
  padding-top: var(--sp-1);
  border-top: 1px dashed var(--line-soft);
}
.missed-lbl {
  display: block;
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  margin-bottom: 4px;
}
.missed-list {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}
</style>

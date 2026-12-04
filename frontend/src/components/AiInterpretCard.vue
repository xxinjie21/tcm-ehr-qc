<template>
  <!-- AI 质控解读卡片：点「生成解读」后调后端，结果 = 规则预检结论 + LLM 叙述。
       未生成时只显示引导文案，不预先渲染空壳 -->
  <section class="ai-interpret">
    <div class="aii-hd">
      <span class="aii-title">AI 质控解读</span>
      <!-- 来源标签：明示这份解读是「规则 + AI」还是「仅规则」，
           不让用户把规则结论误当成模型产出 -->
      <span v-if="result" class="aii-src">{{ result.llmAvailable ? '规则＋智能润色' : '仅规则解读' }}</span>
      <el-button
        class="aii-btn"
        size="small"
        type="primary"
        :loading="loading"
        :disabled="!recordId"
        @click="run"
      >{{ result ? '重新生成' : '生成解读' }}</el-button>
    </div>

    <!-- 骨架屏（约1秒模拟分析） -->
    <div v-if="loading" class="aii-skeleton">
      <div v-for="i in 4" :key="i" class="sk-line" :style="{ width: 92 - i * 12 + '%' }" />
      <div class="sk-grid">
        <div v-for="i in 4" :key="'g' + i" class="sk-box" />
      </div>
    </div>

    <template v-else-if="result">
      <!-- 要点摘要（LLM 可用时） -->
      <div v-if="result.summary" class="aii-summary">
        <!-- 只读展示，不是表单标签：用 span 避免出现无关联控件的 <label>-->
        <div class="sum-item"><span class="sum-key">主诉</span><span>{{ result.summary.chiefComplaint || '—' }}</span></div>
        <div class="sum-item"><span class="sum-key">诊断</span><span>{{ result.summary.diagnosis || '—' }}</span></div>
        <div class="sum-item"><span class="sum-key">辨证</span><span>{{ result.summary.syndrome || '—' }}</span></div>
        <div class="sum-item"><span class="sum-key">方药</span><span>{{ result.summary.prescription || '—' }}</span></div>
      </div>

      <!-- 叙述 -->
      <p class="aii-narrative">{{ result.answer }}</p>

      <!-- 规则结论 -->
      <div class="aii-blocks">
        <!-- 完整性 = 全部结构化字段（21 项）的覆盖情况，分母是字段总数 -->
        <div class="aii-block">
          <div class="blk-title">完整性（{{ result.completeness.present }}/{{ result.completeness.total }}）</div>
          <div v-if="result.completeness.missing.length" class="chips">
            <span v-for="m in result.completeness.missing" :key="m" class="chip miss">{{ m }}</span>
          </div>
          <div v-else class="blk-ok">21 字段完整</div>
        </div>

        <!-- 核心字段 = 必填的少数几项（不含全部 21 项），只有两处都没有才算缺失；
             与上一块的「完整性」分母不同，两者数值不一致属正常 -->
        <div class="aii-block">
          <div class="blk-title">缺项重点（核心字段）</div>
          <div v-if="result.coreMissing.length" class="chips">
            <span v-for="m in result.coreMissing" :key="m" class="chip core">{{ m }}</span>
          </div>
          <div v-else class="blk-ok">核心字段齐全</div>
        </div>

        <!-- 归一命中按三级判定分档计数；标签文案取自 utils/structured.js（唯一副本） -->
        <div class="aii-block">
          <div class="blk-title">归一命中（共 {{ result.normHits.total }} 处）</div>
          <div class="chips">
            <span class="chip exact">{{ LEVEL_TINY[1] }} {{ result.normHits.exact }}</span>
            <span class="chip contain">{{ LEVEL_TINY[2] }} {{ result.normHits.contain }}</span>
            <span class="chip fuzzy">{{ LEVEL_TINY[3] }} {{ result.normHits.fuzzy }}</span>
          </div>
        </div>

        <div class="aii-block">
          <div class="blk-title">关键提示</div>
          <ul v-if="result.keyHints.length" class="hints">
            <li v-for="h in result.keyHints" :key="h">{{ h }}</li>
          </ul>
          <div v-else class="blk-ok">无</div>
        </div>
      </div>

      <div class="aii-disclaimer">{{ result.disclaimer }}</div>
    </template>

    <div v-else class="aii-tip">点击「生成解读」，由规则预检出结论、AI 辅助叙述。</div>
  </section>
</template>

<script setup>

/**
 * 组件：AI 解读卡（页面 /records 详情「AI 解读」区）。
 * 区域：生成 / 重新生成按钮、生成中骨架、结论正文、来源标签（规则 / 模型）、降级提示。
 * 接口：POST /api/ai/async/interpret + 轮询（api/ai.js）。
 * 流程：打开详情 → 命中会话缓存直接展示 → 未命中自动生成 → 轮询到终态渲染；「重新生成」传 force 绕过缓存。
 * 边界：LLM 关闭或超时由后端返回规则模板，卡片只标注来源不报错；同一病历一次会话只跑一次模型。
 */

// AI 质控解读卡片：点「生成解读」后调后端取结果。
// 结果 = 规则预检结论（完整性 / 缺项 / 归一命中 / 关键提示）+ LLM 叙述；
// LLM 未启用时仍出规则部分，由标题旁的来源标签标明。
import { ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { runAiCached } from '@/api/ai'
import { getAiCache } from '@/utils/aiCache'
import { LEVEL_TINY } from '@/utils/structured'

const props = defineProps({
  // 当前病历 ID；为空时「生成解读」按钮禁用
  recordId: { type: String, default: '' }
})

// loading 驱动骨架屏；result 为 null 表示「尚未生成」
const loading = ref(false)
const result = ref(null)

// 生成解读：请求规则预检 + LLM 叙述。无 recordId 时直接拦下；
// 接入会话缓存 —— 同一病历重复打开直接显示上次结果（零请求），
// 按钮变成「重新生成」时才跳过缓存重跑（这次是用户主动要新结论）。
const run = async () => {
  if (!props.recordId) {
    ElMessage.warning('缺少病历ID')
    return
  }
  // 已有结果 → 用户点的是「重新生成」，此时才允许重跑模型
  const force = !!result.value
  // 1. 进入加载态；重新生成时清空旧结果，避免新旧解读同屏
  loading.value = true
  if (force) result.value = null
  try {
    // 请求走异步路（15.1）：提交拿任务号再轮询，LLM 生成期间不占请求线程；
    // runAiCached 命中缓存时不会提交任何任务，返回的是 reply 本体（不是 axios 响应）。
    // ⚠️ 这里原先还有一个 new Promise(r => setTimeout(r, 1000))，注释写着「骨架屏至少展示 1 秒
    //    （模拟分析过程）」。那 1 秒是**凭空加的等待**：解读本来就要等模型，再叠一秒等于让用户
    //    白等；而且「模拟分析过程」这个说法本身就是在演 —— 骨架屏该跟真实请求走。
    const res = await runAiCached('interpret', { recordId: props.recordId }, { force })
    result.value = res
  } catch {
    // 拦截器已提示
  } finally {
    // 2. 无论成败都要收起骨架屏
    loading.value = false
  }
}

// 切换到另一条病历详情时，先看有没有会话缓存：
// 命中就直接展示（不再让用户重复点按钮、重复计费），未命中才回到「点击生成解读」的初始态。
// immediate 覆盖「卡片挂载时就带着 recordId」的情形，watch 覆盖「在详情弹窗里切换病历」。
watch(() => props.recordId, (id) => {
  result.value = id ? getAiCache('interpret', id) : null
}, { immediate: true })
</script>

<style scoped>
/* 卡片容器：浅纸色底 + 细边框，与详情弹窗内其他分区保持同一视觉层级 */
.ai-interpret {
  margin-top: var(--sp-3);
  background: var(--paper);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  padding: var(--sp-4) var(--sp-4);
}
/* 标题行：标题 + 来源标签 + 右侧按钮 */
.aii-hd {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}
.aii-title {
  position: relative;
  font-size: var(--fs-base);
  font-weight: bold;
  color: var(--ink);
  /* 竖条走伪元素、取值与面板标题同源（theme.css 的 --hd-bar-*）：
     原来用 border-left，高度跟着整行撑满，比 14px 的短条长一截 */
  padding-left: calc(var(--hd-bar-w) + var(--hd-bar-gap));
}
.aii-title::before {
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
.aii-src {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
/* margin-left: auto 把按钮推到标题行最右 */
.aii-btn {
  margin-left: auto;
}
/* 骨架屏：纯色 + opacity 呼吸（项目硬规则禁渐变）；行宽由模板按序号递减，模拟段落长短不一 */
.aii-skeleton .sk-line {
  height: 12px;
  border-radius: var(--radius-xs);
  margin-bottom: var(--sp-2);
  background: var(--cmp-aii-skeleton);
  animation: sk 1.2s ease-in-out infinite;
}
.aii-skeleton .sk-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: var(--sp-2);
  margin-top: var(--sp-3);
}
.aii-skeleton .sk-box {
  height: 40px;
  border-radius: var(--radius-sm);
  background: var(--cmp-aii-skeleton);
  animation: sk 1.2s ease-in-out infinite;
}
@keyframes sk {
  /* P1-3（第三轮）：原实现动的是 background-position，而骨架屏是**纯色**底
     （无渐变 / 背景图），background-position 是空操作 → 1.2s 无限循环跑了个寂寞，
     加载态完全静止。按紧邻注释的本意改回「纯色 + opacity 呼吸」
     （项目硬规则禁渐变；infinite 属规范 D.5 循环环境动画例外，不套令牌）。 */
  0%,
  100% {
    opacity: 1;
  }
  50% {
    opacity: 0.45;
  }
}
/* 要点摘要：两列网格 */
.aii-summary {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: var(--sp-2);
  margin-bottom: var(--sp-3);
}
.sum-item {
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  padding: var(--sp-2) var(--sp-3);
  display: flex;
  gap: var(--sp-2);
}
/* flex-shrink:0 保证标签不被长文本挤窄 */
.sum-item .sum-key {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  flex-shrink: 0;
}
.sum-item span {
  font-size: var(--fs-xs);
  color: var(--ink);
  word-break: break-all;
}
/* LLM 叙述正文：加宽行距便于长段阅读 */
.aii-narrative {
  font-size: var(--fs-base);
  line-height: 1.8;
  color: var(--ink);
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  padding: var(--sp-3) var(--sp-3);
  margin-bottom: var(--sp-3);
}
/* 四块规则结论：两列网格 */
.aii-blocks {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
}
.aii-block {
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  padding: var(--sp-3) var(--sp-3);
}
.blk-title {
  font-size: var(--fs-xs);
  font-weight: bold;
  color: var(--ink);
  margin-bottom: var(--sp-2);
}
/* 「无缺项 / 无提示」时的正向文案，用次级色与警示标签区分 */
.blk-ok {
  font-size: var(--fs-xs);
  color: var(--ink-mid);
}
.chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
/* 描边标签：用于归一命中分档；实心感留给「怎么来的」类标签 */
.chip {
  font-size: var(--fs-xs);
  padding: var(--sp-1) var(--sp-2);
  border-radius: var(--radius-xs);
  border: 1px solid var(--line);
  background: var(--paper);
  color: var(--ink);
}
.chip.miss { color: var(--danger); border-color: var(--cmp-aii-chip-miss-border); }
.chip.core { color: var(--ochre-text); border-color: var(--cmp-aii-chip-core-border); }
.chip.exact { color: var(--ink-mid); }
.chip.contain { color: var(--ochre-text); }
.chip.fuzzy { color: var(--danger); }
.hints {
  margin: 0;
  padding-left: var(--sp-4);
  font-size: var(--fs-xs);
  color: var(--ink);
  line-height: 1.8;
}
/* 免责声明：右上分隔线，与正文拉开距离 */
.aii-disclaimer {
  margin-top: var(--sp-3);
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
  text-align: right;
  border-top: 1px dashed var(--line-soft);
  padding-top: var(--sp-2);
}
.aii-tip {
  font-size: var(--fs-xs);
  color: var(--text-sub-strong);
}
/* 窄屏（<1200px）摘要与结论块由两列塌成一列 */
@media (max-width: 1200px) {
  .aii-summary,
  .aii-blocks {
    grid-template-columns: 1fr;
  }
}
</style>

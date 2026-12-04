<template>
  <!--
    术语节点输入框（人工复核用）。

    一个词 = 一个节点：输入框里打字时实时查词典，回车 / 点候选落成节点，
    节点右侧「×」删除；不再用「、」「，」分隔，也不用提交时再按分隔符拆。

    每个节点自带词典校验结果：
      命中   → 常规底色（点开 title 显示命中的标准词）
      未命中 → 黄底 + 「词典未收录」，允许保留（质控仍按未命中扣分）
      未知   → 灰底（从病历结构化数据回填、原先没带 standardTerm 的旧词）

    中药（herb）多一个剂量格：节点形如「黄芪 [30g] ×」，剂量跟着词走，
    不再像过去那样靠文本里带「30g」再解析。
  -->
  <div class="term-chips" :class="{ 'is-herb': herb }">
    <span
      v-for="(node, i) in list"
      :key="node.text + '#' + i"
      class="chip"
      :class="node.hit === true ? 'is-hit' : node.hit === false ? 'is-miss' : 'is-unknown'"
      :title="node.hit === false ? '词典未收录（可保留，质控会按未命中扣分）' : (node.standardTerm ? '词典标准词：' + node.standardTerm : '')"
    >
      <span class="chip-text">{{ node.text }}</span>
      <input
        v-if="herb"
        class="chip-dose"
        :style="{ width: doseWidth(node.dosage) }"
        :value="node.dosage || ''"
        placeholder="剂量(选填)"
        @input="setDose(i, $event.target.value)"
      />
      <button type="button" class="chip-x" :aria-label="'删除 ' + node.text" @click="removeAt(i)">×</button>
    </span>

    <span class="chip-input">
      <input
        ref="inputEl"
        v-model="keyword"
        class="ti"
        :placeholder="list.length ? '继续输入…' : placeholder"
        @input="onInput"
        @keydown.enter.prevent="commit()"
        @keydown.backspace="onBackspace"
        @keydown.esc="closeList"
        @focus="onInput"
        @blur="onBlur"
      />
      <!-- 实时候选：输入即查，不需要先点开下拉 -->
      <div v-if="listOpen && (searching || suggestions.length || hintText)" class="ti-pop">
        <div v-if="searching" class="ti-line ti-muted">查询中…</div>
        <template v-else>
          <div
            v-for="(s, idx) in suggestions"
            :key="s.standardTerm"
            class="ti-line"
            :class="{ 'is-active': idx === activeIdx }"
            @mousedown.prevent="pick(s)"
          >
            <span class="ti-term">{{ s.standardTerm }}</span>
            <span v-if="s.aliases && s.aliases.length" class="ti-alias">{{ s.aliases.slice(0, 3).join(' / ') }}</span>
            <span class="ti-tag">词典</span>
          </div>
          <div v-if="hintText" class="ti-line ti-muted">{{ hintText }}</div>
        </template>
      </div>
    </span>
  </div>
</template>

<script setup>

/**
 * 组件：术语标签组（页面 /records 详情、/review 对照、/nlp 结果的实体展示）。
 * 区域：一组可点击标签（标准词 + 别名提示 + 归一档位色），超长省略与悬浮展开。
 * 接口：无请求，词条由父组件传入。
 * 流程：父组件传实体数组 → 去重渲染 → 点击 emit('pick') 供父组件定位原文或填入表单。
 * 边界：空数组不渲染容器；未归一词用弱化样式区分，不隐藏。
 */

import { computed, nextTick, ref, watch } from 'vue'
import { getTerms } from '@/api/dictionary'
import { ElMessage } from 'element-plus'

const props = defineProps({
  modelValue: { type: Array, default: () => [] },
  type: { type: String, required: true },
  herb: { type: Boolean, default: false },
  placeholder: { type: String, default: '输入词语，回车加入' }
})
const emit = defineEmits(['update:modelValue'])

const list = computed(() => props.modelValue || [])
const keyword = ref('')
const suggestions = ref([])
const searching = ref(false)
const listOpen = ref(false)
const activeIdx = ref(-1)
const inputEl = ref(null)

const DEBOUNCE_MS = 160
// 词典查询结果的会话内缓存：同一个词反复查、多个字段共用，不必重复打接口
const lookupCache = new Map()

let timer = null
let seq = 0

const hintText = computed(() => {
  const kw = normalize(keyword.value)
  if (!kw) return ''
  if (searching.value) return ''
  if (exactHit.value) return '✓ 词典已收录'
  return '词典未收录，回车保留（会标黄）'
})

const exactHit = computed(() => {
  const kw = normalize(keyword.value)
  if (!kw) return false
  return suggestions.value.some(
    (s) => s.standardTerm === kw || (Array.isArray(s.aliases) && s.aliases.includes(kw))
  )
})

/** 去掉分隔符：节点式输入里「、」「，」不再是语法，直接当空白处理 */
function normalize(s) {
  return String(s || '').replace(/[、,，;；|]/g, ' ').trim()
}

function onInput() {
  listOpen.value = true
  activeIdx.value = -1
  const kw = normalize(keyword.value)
  if (timer) clearTimeout(timer)
  if (!kw) {
    suggestions.value = []
    searching.value = false
    return
  }
  searching.value = true
  timer = setTimeout(() => search(kw), DEBOUNCE_MS)
}

async function search(kw) {
  const key = `${props.type}|${kw}`
  if (lookupCache.has(key)) {
    suggestions.value = lookupCache.get(key)
    searching.value = false
    return
  }
  const mine = ++seq
  try {
    const res = await getTerms({ type: props.type, keyword: kw, page: 1, size: 8 })
    const terms = res?.data?.terms || []
    if (mine !== seq) return
    lookupCache.set(key, terms)
    suggestions.value = terms
  } catch {
    if (mine === seq) suggestions.value = []
  } finally {
    if (mine === seq) searching.value = false
  }
}

function closeList() {
  listOpen.value = false
}

function onBlur() {
  // 延迟收起：让 mousedown 的候选点击先落地
  setTimeout(() => {
    listOpen.value = false
  }, 120)
}

/** 中药节点：「黄芪30g」→ 名称 黄芪、剂量 30g；没写剂量就只算名称 */
function splitHerb(raw) {
  const m = raw.match(/^(.+?)\s*(\d+(?:\.\d+)?\s*(?:g|mg|克|毫升|ml|mL|片|枚|袋|支|丸|剂))$/i)
  if (m) return { text: m[1].trim(), dosage: m[2].replace(/\s+/g, '') }
  return { text: raw.trim(), dosage: '' }
}

function pushNode(node) {
  if (!node.text) return
  if (list.value.some((n) => n.text === node.text)) {
    ElMessage.info(`「${node.text}」已经在里面了`)
    keyword.value = ''
    suggestions.value = []
    return
  }
  emit('update:modelValue', [...list.value, node])
  keyword.value = ''
  suggestions.value = []
  activeIdx.value = -1
  // 刚加入的词再单独确认一次是否被词典收录（候选里恰好命中就不用再查）。
  // 必须等父组件把这批节点回传成新 modelValue 再回填，否则会拿着旧数组覆盖掉刚加的节点。
  if (node.hit === null) {
    const text = node.text
    nextTick(() => verify(text))
  }
}

/** 查一个词的词典收录情况，回填到对应节点 */
async function verify(text) {
  await nextTick()
  const node = list.value.find((n) => n.text === text)
  // 已被删掉 / 已经点候选命中过：不再回填
  if (!node || node.hit !== null) return
  const key = `${props.type}|${text}`
  let terms = lookupCache.get(key)
  if (!terms) {
    try {
      const res = await getTerms({ type: props.type, keyword: text, page: 1, size: 20 })
      terms = res?.data?.terms || []
      lookupCache.set(key, terms)
    } catch {
      return
    }
  }
  const hit = terms.find(
    (t) => t.standardTerm === text || (Array.isArray(t.aliases) && t.aliases.includes(text))
  )
  // 请求期间节点可能已被删掉：只有还在才回填，且内容没变就不重复 emit
  if (!list.value.some((n) => n.text === text && n.hit === null)) return
  const next = list.value.map((n) =>
    n.text === text ? { ...n, hit: !!hit, standardTerm: hit ? hit.standardTerm : '' } : n
  )
  emit('update:modelValue', next)
}

function commit() {
  const kw = normalize(keyword.value)
  if (!kw) return
  const node = props.herb
    ? { ...splitHerb(kw), hit: null, standardTerm: '' }
    : { text: kw, hit: null, standardTerm: '' }
  pushNode(node)
}

function pick(s) {
  const node = props.herb
    ? { text: s.standardTerm, dosage: '', hit: true, standardTerm: s.standardTerm }
    : { text: s.standardTerm, hit: true, standardTerm: s.standardTerm }
  pushNode(node)
  inputEl.value?.focus()
}

function removeAt(i) {
  const next = list.value.slice()
  next.splice(i, 1)
  emit('update:modelValue', next)
}

function setDose(i, val) {
  const next = list.value.map((n, idx) => (idx === i ? { ...n, dosage: val } : n))
  emit('update:modelValue', next)
}

/**
 * 剂量格宽度跟着内容走：空值时也要刚好放得下「剂量(选填)」，
 * 填了「10-15g」「三片」这类长剂量再自动加宽，避免占位文字被裁掉半截。
 */
function doseWidth(val) {
  let w = 0
  for (const ch of String(val || '')) w += /[\u0000-\u00ff]/.test(ch) ? 7 : 12
  return Math.min(140, Math.max(74, w + 14)) + 'px'
}

/** 输入框为空时退格，删掉最后一个节点（按节点管理时的常见手感） */
function onBackspace() {
  if (keyword.value) return
  if (!list.value.length) return
  removeAt(list.value.length - 1)
}

// 类型切换（例如切到另一条病历）时清掉候选与缓存键，避免拿旧类型的候选
watch(
  () => props.type,
  () => {
    suggestions.value = []
    keyword.value = ''
    listOpen.value = false
  }
)
</script>

<style scoped>
.term-chips {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  min-height: 32px;
  padding: 4px 6px;
  border: 1px solid var(--el-border-color);
  border-radius: 4px;
  background: var(--el-fill-color-blank);
}
.term-chips:focus-within {
  border-color: var(--el-color-primary);
}

.chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 24px;
  padding: 0 4px 0 8px;
  border-radius: 3px;
  font-size: 13px;
  line-height: 1;
  background: var(--el-color-primary-light-9);
  border: 1px solid var(--el-color-primary-light-7);
  color: var(--el-color-primary-dark-2);
  max-width: 100%;
}
.chip.is-miss {
  background: #fdf6ec;
  border-color: #f5dab1;
  color: #b88230;
}
.chip.is-unknown {
  background: var(--el-fill-color-light);
  border-color: var(--el-border-color-lighter);
  color: var(--el-text-color-regular);
}
.chip-text {
  max-width: 220px;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.chip-dose {
  width: 74px;
  min-width: 74px;
  height: 18px;
  padding: 0 4px;
  box-sizing: border-box;
  border: 1px dashed currentColor;
  border-radius: 2px;
  background: transparent;
  font-size: 12px;
  color: inherit;
  outline: none;
  text-align: center;
  transition: width 0.12s ease;
}
.chip-dose::placeholder {
  color: currentColor;
  opacity: 0.5;
}
.chip-x {
  width: 16px;
  height: 16px;
  padding: 0;
  border: none;
  border-radius: 2px;
  background: transparent;
  color: inherit;
  font-size: 14px;
  line-height: 14px;
  cursor: pointer;
  opacity: 0.6;
}
.chip-x:hover {
  opacity: 1;
  background: rgba(0, 0, 0, 0.06);
}

.chip-input {
  position: relative;
  flex: 1 1 120px;
  min-width: 100px;
}
.ti {
  width: 100%;
  height: 24px;
  border: none;
  outline: none;
  background: transparent;
  font-size: 13px;
  color: var(--el-text-color-primary);
}

.ti-pop {
  position: absolute;
  z-index: 30;
  top: 28px;
  left: 0;
  min-width: 240px;
  max-width: 420px;
  max-height: 240px;
  overflow-y: auto;
  padding: 4px;
  border: 1px solid var(--el-border-color-light);
  border-radius: 4px;
  background: #fff;
  box-shadow: var(--el-box-shadow-light);
}
.ti-line {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 6px;
  border-radius: 3px;
  font-size: 13px;
  cursor: pointer;
}
.ti-line:hover,
.ti-line.is-active {
  background: var(--el-fill-color-light);
}
.ti-term {
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.ti-alias {
  flex: 1;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.ti-muted {
  color: var(--el-text-color-secondary);
  cursor: default;
}
.ti-tag {
  flex: none;
  padding: 0 4px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 2px;
  background: var(--el-fill-color-light);
  color: var(--el-text-color-secondary);
  font-size: 11px;
  line-height: 16px;
}
</style>

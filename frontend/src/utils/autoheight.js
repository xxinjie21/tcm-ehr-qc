/**
 * v-autoheight —— 多行输入框高度随内容自适应（无内部滚动条）。
 *
 * 背景：Element Plus 的 el-input `:autosize` 在本项目实测失效——
 * 病历数据异步载入、以及后续手动输入时，textarea 都停在初始行高、
 * 内容超出后出现内部滚动条、文字被截断。它既不随 modelValue 批量更新
 * 撑高，也不随原生 input 事件撑高（已逐一实测确认）。
 *
 * 因此不再依赖 autosize，改用本指令：在组件每次更新（mounted/updated）
 * 时把 textarea 高度设为内容实际高度（scrollHeight），内容多高框就多高，
 * 永不出现内部滚动条。只对 textarea 生效，单行 input 自动跳过。
 *
 * 用法：
 *   <el-input v-autoheight :type="f.multi ? 'textarea' : 'text'" :rows="1" />
 *
 * 注意：需把原 `:autosize` 去掉（autosize 会写行内 style.height 覆盖本指令）。
 * 初始高度统一给 rows=1（2026-11-17 用户指令）：像对话式输入框那样一行起步，
 * 内容多了由本指令撑着长高 —— 不再一上来就占两三行空白。
 */
import { nextTick } from 'vue'

export const vAutoheight = {
  mounted(el) {
    fit(el)
  },
  updated(el) {
    // updated 在宿主（el-input 组件）更新时触发，但 el-input 内部 textarea
    // 用新值渲染发生在子组件更新之后 —— 直接测会读到旧值高度。nextTick 后
    // 整棵组件树（含子组件）已更新完，此时测量才是真实内容高度。
    nextTick(() => fit(el))
  },
}

/** 把容器内（或自身是）的 textarea 高度撑到内容高度 */
function fit(el) {
  const t = el && el.querySelector ? el.querySelector('textarea') : null
  if (!t) return
  t.style.height = 'auto'
  // 一行起步（2026-11-17）：内容为空时 scrollHeight 只有「行高 + 上下内边距」（实测 32px），
  // 比同一排的单行控件矮一截（large 40 / 默认 32），同行里一眼就看出来不齐。
  // 这里托到控件标准高；超出一行后 scrollHeight 更大，自然撑开。
  // 用行内 height 而不是交给 CSS min-height：EP 的 textarea 高度本来就由行内 height 决定，
  // 同一个函数里一次算清，不依赖两套规则谁压过谁。
  // 2026-12-02：最小高度跟随控件尺寸档（large 40 / default 32 / small 24），
  // 详情弹窗的编辑表单是 size="small"，按 32 托底会比同排单行控件高出一截。
  const minH = t.closest('.el-input--large') ? 40 : t.closest('.el-input--small') ? 24 : 32
  t.style.height = `${Math.max(t.scrollHeight, minH)}px`
}

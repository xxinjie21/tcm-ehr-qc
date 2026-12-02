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
  // 2026-12-03（用户：字体在输入框里偏高、框的大小要随文字走）：
  // 之前把空框托到控件标准高（large 40 / default 32 / small 24），一行的文本只占
  // 行高 22.4 + 上下内边距 10 = 32.4，剩下的 7.6px 全落在下方 —— 文字与光标看着贴顶，
  // 比框心高 3.8px（实测）。现在不再托底：框高＝内容高，一行就是 32px，
  // 五行就 122px，文字天然居中（padding 上下各 5），框也跟着字长高。
  t.style.height = `${t.scrollHeight}px`
}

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

/* 2026-12-03（用户：「怎么这么细啊输入框」）：整列输入框一度只剩一条 5px 的发丝。
   原因是本指令只在宿主组件 updated 时量高度，而 el-tabs 的未激活页签是 display:none ——
   隐藏时 textarea 的 scrollHeight 恒为 0，于是写进 style.height 就是 0px；
   切回该页签时若组件没有新的更新，这个 0 就一直留着，框被压成一条线。
   两道收口：
   ① fit 量之前先看可见性（clientWidth 为 0 即隐藏），隐藏时清掉行内高度，
      回落到 rows=1 的 32px，而不是写 0；
   ② 给每个 textarea 挂一个 ResizeObserver：从隐藏变可见（宽度 0 → 非 0）
      或随窗口改宽时补量一次 —— 不依赖「恰好还有一次 updated」。 */
const observers = new WeakMap()

export const vAutoheight = {
  mounted(el) {
    const t = el && el.querySelector ? el.querySelector('textarea') : null
    if (t) {
      fit(t)
      observe(el, t)
    }
  },
  updated(el) {
    // updated 在宿主（el-input 组件）更新时触发，但 el-input 内部 textarea
    // 用新值渲染发生在子组件更新之后 —— 直接测会读到旧值高度。nextTick 后
    // 整棵组件树（含子组件）已更新完，此时测量才是真实内容高度。
    nextTick(() => {
      const t = el && el.querySelector ? el.querySelector('textarea') : null
      if (t) fit(t)
    })
  },
  unmounted(el) {
    const ro = observers.get(el)
    if (ro) {
      ro.disconnect()
      observers.delete(el)
    }
  }
}

/** 把 textarea 撑到内容高度；不可见时不写 0，只把行内高度清掉 */
function fit(t) {
  if (!t.isConnected) return
  // clientWidth 为 0 = 页签隐藏 / 折叠面板收起：此时 scrollHeight 也是 0，
  // 写进去就是「一条线」。清掉行内高度，回到 rows=1 的默认 32px。
  if (!t.clientWidth) {
    t.style.height = ''
    return
  }
  t.style.height = 'auto'
  // 2026-12-03（用户：全局输入框高度统一到基本信息那一档 40）：EP 会给 textarea 写一条
  // **行内** min-height（按 rows=1 算出来 32）—— 行内样式盖过 stylesheet，theme.css 的
  // 40 地板因此失效。每次量之前清掉，地板交回 CSS（.el-textarea__inner 的 min-height）。
  if (t.style.minHeight) t.style.minHeight = ''
  // 2026-12-03（用户：字体在输入框里偏高、框的大小要随文字走）：
  // 之前把空框托到控件标准高（large 40 / default 32 / small 24），一行的文本只占
  // 行高 22.4 + 上下内边距 10 = 32.4，剩下的 7.6px 全落在下方 —— 文字与光标看着贴顶，
  // 比框心高 3.8px（实测）。现在不再托底：框高＝内容高，一行就是 32px，
  // 五行就 122px，文字天然居中（padding 上下各 5），框也跟着字长高。
  t.style.height = `${t.scrollHeight}px`
}

/** 宽度变化（隐藏 → 可见、窗口缩放）时补量一次；高度由本指令写，不会触发自己 */
function observe(el, t) {
  if (typeof ResizeObserver === 'undefined') return
  let lastWidth = -1
  const ro = new ResizeObserver(() => {
    const w = t.clientWidth
    if (!w || w === lastWidth) return
    lastWidth = w
    fit(t)
  })
  ro.observe(t)
  observers.set(el, ro)
}

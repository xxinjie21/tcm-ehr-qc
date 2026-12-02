/**
 * 动效偏好：全站唯一的「要不要播动效」判断入口。
 *
 * 系统级「减少动态效果」（Windows 设置 → 辅助功能 → 视觉效果 → 动画效果）会让浏览器报
 * prefers-reduced-motion: reduce，CSS 与 JS 两侧的动效全部按规范退化成瞬时。评审时若机器
 * 关着动画，看起来就是「什么效果都没有」——这不是效果没生效，是被系统口径压住了。
 *
 * 为了不改系统设置也能看效果，留一个开关（仅本地生效，不改变默认行为）：
 *   ?motion=1   强制播放（写进 localStorage，后续页面继续生效）
 *   ?motion=0   取消强制，回到跟随系统
 *
 * 强制播放时做两件事：JS 侧判断一律视为「未减弱」，并把样式表里
 * prefers-reduced-motion 的整块规则摘掉（CSS 无媒体查询就无法覆盖回来）。
 */
const MQ = '(prefers-reduced-motion: reduce)'
const KEY = 'tcm.motion.force'

function stored() {
  try {
    return localStorage.getItem(KEY) === '1'
  } catch {
    return false
  }
}

/** 是否处于「强制播放」（评审开关） */
export function motionForced() {
  if (typeof document !== 'undefined' && document.documentElement.dataset.motion === 'force') return true
  return typeof window !== 'undefined' && stored()
}

/** 是否该降级：只有系统要求减弱、且没开强制播放时才为 true */
export function isMotionReduced() {
  if (motionForced()) return false
  return !!(window.matchMedia && window.matchMedia(MQ).matches)
}

/** 摘掉样式表里的降级块（强制播放专用） */
function stripReduceRules() {
  for (const sheet of document.styleSheets) {
    let rules
    try {
      rules = sheet.cssRules
    } catch {
      continue // 跨源样式表读不到，跳过
    }
    for (let i = rules.length - 1; i >= 0; i--) {
      const r = rules[i]
      if (r.media && String(r.media.mediaText).includes('prefers-reduced-motion')) sheet.deleteRule(i)
    }
  }
}

/** 在 app 挂载前调用：解析 ?motion= 并把开关落到 <html data-motion> */
export function installMotionPreference() {
  try {
    const q = new URLSearchParams(location.search)
    const want = q.get('motion')
    if (want === '0') localStorage.removeItem(KEY)
    else if (want === '1' || want === 'force') localStorage.setItem(KEY, '1')
  } catch {
    /* 隐私模式下 localStorage 不可写：仍按 URL 判断 */
  }
  if (!motionForced()) return
  document.documentElement.dataset.motion = 'force'
  stripReduceRules()
  // Vite 在开发态是用 JS 注入样式的，首帧后再摘一次，避免样式比脚本晚到
  requestAnimationFrame(stripReduceRules)
  setTimeout(stripReduceRules, 400)
}

/**
 * 动效层（2026-12-02）
 * 样式在 styles/motion.css，这里只负责「需要知道指针位置」的那几样：
 *   1. 按钮涟漪：按下时在坐标处铺一个 span（手册 17）；
 *   2. 主按钮磁吸：指针在按钮内时把按钮朝指针方向拉最多 2px（手册 06）；
 *   3. 鼠标光斑：一个 200px 的淡墨圆缓动跟随（手册 11 的弱化版）；
 *   4. 顶栏滚动进度：把 main 的滚动比例写进 --scroll-p，CSS 画进度线（手册 28 的降级版）。
 *
 * 约定：
 *   - 只写 transform / CSS 变量 / 类名，不读也不改任何尺寸，不会触发重排；
 *   - 全部挂 Passive 监听，且用 rAF 合并同一帧内的指针事件；
 *   - 系统开了「减少动效」时**整个模块直接不装**，连光斑 DOM 都不创建。
 */
import { isMotionReduced } from './motion-pref'

export function installMotion() {
  if (typeof window === 'undefined') return () => {}
  if (isMotionReduced()) return () => {}

  const cleanups = []
  const on = (target, type, fn, opts) => {
    target.addEventListener(type, fn, opts)
    cleanups.push(() => target.removeEventListener(type, fn, opts))
  }

  /* 1~3 涟漪 / 磁吸 / 光斑：2026-12-02 动效规范明确不做，已整段移除。
     微反馈只留 CSS 的底色·投影·0.4% 收缩（见 styles/motion.css §1）。 */

  /* ---------- 3 开关：按压瞬态类（触屏上 :active 不稳，用 pointerdown 兜住） ----------
     全局委托一次，不在各页各挂一份；锚点跟着 checked 换边，CSS 只负责放大。 */
  on(
    document,
    'pointerdown',
    (e) => {
      const sw = e.target?.closest?.('.el-switch')
      if (!sw || sw.classList.contains('is-disabled')) return
      sw.classList.add('is-press')
      const action = sw.querySelector('.el-switch__action')
      if (action) {
        action.style.transformOrigin = sw.classList.contains('is-checked')
          ? 'right center'
          : 'left center'
      }
    },
    { capture: true, passive: true }
  )
  const releasePress = () => {
    document.querySelectorAll('.el-switch.is-press').forEach((sw) => {
      sw.classList.remove('is-press')
      const action = sw.querySelector('.el-switch__action')
      if (action) action.style.transformOrigin = ''
    })
  }
  on(document, 'pointerup', releasePress, { capture: true, passive: true })
  on(document, 'pointercancel', releasePress, { capture: true, passive: true })

  /* ---------- 5 分段控件：白色滑块跟着选中项走 ---------- */
  // 位置从真实 DOM 量（不同文案宽度不一样，靠 100%/n 算会错位）；
  // 用 --seg-x / --seg-w 写给 CSS，过渡在 CSS 里做，这里只负责「量」和「写」。
  const segCleanups = []
  const paintSeg = (seg) => {
    const on =
      seg.querySelector('.el-radio.is-checked') ||
      seg.querySelector('.el-radio-button.is-active') ||
      seg.querySelector('.el-radio__input.is-checked')?.closest('.el-radio') ||
      seg.querySelector('.el-radio-btn.is-active') ||
      seg.querySelector('.el-radio, .el-radio-button')
    if (!on) return
    const a = seg.getBoundingClientRect()
    const b = on.getBoundingClientRect()
    // ::before 的定位基准是 padding box 外沿（等同 border box，槽没有边框），
    // 所以位移直接取「选中项左边 − 槽左边」，不要再减内边距（实测实测差 3px 会露边）
    seg.style.setProperty('--seg-x', `${(b.left - a.left).toFixed(2)}px`)
    seg.style.setProperty('--seg-w', `${b.width.toFixed(2)}px`)
  }
  const initSeg = (seg) => {
    if (!seg || seg.dataset.segInit === '1') return
    seg.dataset.segInit = '1'
    const ask = () => requestAnimationFrame(() => paintSeg(seg))
    // 选中态是 class 变化，不在 DOM 结构上 —— 用属性观察盯 class
    const mo = new MutationObserver(ask)
    mo.observe(seg, { subtree: true, attributes: true, attributeFilter: ['class'] })
    const ro = new ResizeObserver(ask)
    ro.observe(seg)
    on(seg, 'click', ask, { passive: true })
    segCleanups.push(() => {
      mo.disconnect()
      ro.disconnect()
      seg.style.removeProperty('--seg-x')
      seg.style.removeProperty('--seg-w')
    })
    ask()
  }
  document.querySelectorAll('.mo-seg').forEach((seg) => initSeg(seg))
  // 页面是 KeepAlive 缓存的，很多分组在「路由切换后」才挂上，装的时候扫不到 ——
  // 用一个只盯新增节点的观察器补装（childList，不盯属性，避免表格重绘时狂回调）。
  const bodyMo = new MutationObserver((list) => {
    for (const m of list) {
      for (const n of m.addedNodes) {
        if (n.nodeType !== 1) continue
        if (n.matches?.('.mo-seg')) initSeg(n)
        if (n.querySelectorAll) n.querySelectorAll('.mo-seg').forEach(initSeg)
      }
    }
  })
  bodyMo.observe(document.body, { childList: true, subtree: true })
  segCleanups.push(() => bodyMo.disconnect())
  cleanups.push(() => segCleanups.forEach((fn) => fn()))

  /* ---------- 6 三点跳动：悬停与点击各补播一轮 ---------- */
  // 触屏没有 hover，所以 pointerdown 也触发；只重置 i 的 animation，不动布局。
  const replayDots = (dots) => {
    dots.querySelectorAll('i').forEach((dot) => {
      dot.style.animation = 'none'
      void dot.offsetWidth
      dot.style.animation = ''
    })
  }
  const onDots = (e) => {
    const dots = e.target.closest?.('.mo-dots')
    if (dots) replayDots(dots)
  }
  on(document, 'pointerover', onDots, { passive: true })
  on(document, 'pointerdown', onDots, { passive: true })

  /* ---------- 4 顶栏滚动进度 ---------- */
  const main = document.getElementById('main-content')
  const topbar = document.querySelector('.topbar')
  if (main && topbar) {
    let raf = 0
    const paint = () => {
      raf = 0
      const max = main.scrollHeight - main.clientHeight
      const p = max > 8 ? Math.min(1, Math.max(0, main.scrollTop / max)) : 0
      topbar.style.setProperty('--scroll-p', p.toFixed(4))
      topbar.classList.toggle('is-scrolled', main.scrollTop > 4)
    }
    const ask = () => {
      if (!raf) raf = requestAnimationFrame(paint)
    }
    on(main, 'scroll', ask, { passive: true })
    // 窗口尺寸变化 / 换页后内容高度会变，补算一次（滚动时本来也会重算，这里只是让静止态也对）
    on(window, 'resize', ask, { passive: true })
    cleanups.push(() => {
      if (raf) cancelAnimationFrame(raf)
      topbar.style.removeProperty('--scroll-p')
      topbar.classList.remove('is-scrolled')
    })
    paint()
  }

  return () => {
    cleanups.forEach((fn) => fn())
    cleanups.length = 0
  }
}

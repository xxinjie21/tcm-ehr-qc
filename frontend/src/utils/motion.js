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

const REDUCED = '(prefers-reduced-motion: reduce)'

export function installMotion() {
  if (typeof window === 'undefined') return () => {}
  if (window.matchMedia(REDUCED).matches) return () => {}

  const fine = window.matchMedia('(pointer: fine)').matches
  const cleanups = []
  const on = (target, type, fn, opts) => {
    target.addEventListener(type, fn, opts)
    cleanups.push(() => target.removeEventListener(type, fn, opts))
  }

  /* ---------- 1 涟漪 ---------- */
  // 用捕获阶段：按钮内部若有自己的 pointerdown 处理，涟漪也不会被 stopPropagation 拦掉
  on(
    document,
    'pointerdown',
    (e) => {
      const btn = e.target.closest?.('.el-button')
      if (!btn || btn.disabled || btn.classList.contains('is-disabled')) return
      if (btn.classList.contains('is-link') || btn.classList.contains('is-text')) return
      const box = btn.getBoundingClientRect()
      // 半径取到最远角，保证涟漪能铺满整个按钮；直径再乘 2 作为 span 的边长
      const r = Math.hypot(Math.max(e.clientX - box.left, box.right - e.clientX),
        Math.max(e.clientY - box.top, box.bottom - e.clientY))
      const wave = document.createElement('span')
      wave.className = 'mo-rip'
      wave.style.left = `${e.clientX - box.left}px`
      wave.style.top = `${e.clientY - box.top}px`
      wave.style.width = wave.style.height = `${r * 2}px`
      btn.appendChild(wave)
      wave.addEventListener('animationend', () => wave.remove(), { once: true })
      // 兜底：动画被中断（如立刻切路由）时也要摘掉，避免 span 越积越多
      setTimeout(() => wave.remove(), 700)
    },
    { capture: true, passive: true }
  )

  /* ---------- 2 磁吸（只有指针设备且能 hover 时才装） ---------- */
  if (fine) {
    let magnet = null
    let pending = null
    let raf = 0

    const apply = () => {
      raf = 0
      if (!magnet || !pending) return
      const box = magnet.getBoundingClientRect()
      const dx = pending.clientX - (box.left + box.width / 2)
      const dy = pending.clientY - (box.top + box.height / 2)
      // 最多 2px：再多会让按钮明显「跑」，一列并排按钮的间距看着就不齐了
      const clamp = (v) => Math.max(-2, Math.min(2, v))
      magnet.style.setProperty('--mg-x', `${clamp((dx / box.width) * 4).toFixed(2)}px`)
      magnet.style.setProperty('--mg-y', `${clamp((dy / box.height) * 4).toFixed(2)}px`)
    }

    const reset = () => {
      if (!magnet) return
      magnet.style.removeProperty('--mg-x')
      magnet.style.removeProperty('--mg-y')
      magnet = null
      pending = null
    }

    on(
      document,
      'pointermove',
      (e) => {
        const next = e.target.closest?.('.el-button--primary:not(.is-disabled):not(.is-link)')
        if (next !== magnet) {
          reset()
          magnet = next
        }
        if (!magnet) return
        pending = e
        if (!raf) raf = requestAnimationFrame(apply)
      },
      { passive: true }
    )
    // 指针离开文档 / 窗口失焦时归位，避免按钮停在被拉偏的位置
    on(document, 'pointerleave', reset, { passive: true })
    on(window, 'blur', reset)
    cleanups.push(() => {
      if (raf) cancelAnimationFrame(raf)
      reset()
    })
  }

  /* ---------- 3 鼠标光斑 ---------- */
  if (fine) {
    const bloom = document.createElement('div')
    bloom.id = 'mo-bloom'
    document.body.appendChild(bloom)
    cleanups.push(() => bloom.remove())

    let tx = window.innerWidth / 2
    let ty = window.innerHeight / 2
    let cx = tx
    let cy = ty
    let raf = 0

    const tick = () => {
      // 缓动跟随（每帧追 18%），指哪走哪但不黏手
      cx += (tx - cx) * 0.18
      cy += (ty - cy) * 0.18
      bloom.style.transform = `translate3d(${cx}px, ${cy}px, 0)`
      if (Math.abs(tx - cx) > 0.5 || Math.abs(ty - cy) > 0.5) {
        raf = requestAnimationFrame(tick)
      } else {
        raf = 0
      }
    }
    const kick = () => {
      if (!raf) raf = requestAnimationFrame(tick)
    }

    on(
      document,
      'pointermove',
      (e) => {
        // 触摸笔/手指不显示（只有真指针才追）
        if (e.pointerType && e.pointerType !== 'mouse') return
        tx = e.clientX
        ty = e.clientY
        bloom.style.opacity = '1'
        kick()
      },
      { passive: true }
    )
    on(document, 'pointerleave', () => { bloom.style.opacity = '0' }, { passive: true })
    on(window, 'blur', () => { bloom.style.opacity = '0' })
    cleanups.push(() => {
      if (raf) cancelAnimationFrame(raf)
    })
  }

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
    // ::before 的定位基准是 padding box，所以减掉 2px 内边距
    seg.style.setProperty('--seg-x', `${(b.left - a.left - 2).toFixed(2)}px`)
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

/**
 * 成功对勾（手册 18）：保存成功后调用，按钮原地变成对勾，停一下再换回原文案。
 * 只换 innerHTML + 记一个最小宽度（防止对勾比文字窄导致按钮缩一格），
 * 不碰按钮的 type / disabled / 事件绑定，所以点完再点也没问题。
 * @param {HTMLElement|null} btn 触发保存的按钮
 * @param {number} hold 对勾停留时长（ms），默认 900
 */
export function flashCheck(btn, hold = 900) {
  if (!btn || btn.dataset.checking === '1') return
  if (window.matchMedia(REDUCED).matches) return
  const w = btn.getBoundingClientRect().width
  const html = btn.innerHTML
  btn.dataset.checking = '1'
  if (w) btn.style.minWidth = `${w.toFixed(1)}px`
  btn.innerHTML =
    '<span class="mo-check" aria-hidden="true"><svg viewBox="0 0 16 16" width="14" height="14">' +
    '<path d="M2.6 8.4l3.2 3.2L13.4 4.4" fill="none" stroke="currentColor" stroke-width="2" ' +
    'stroke-linecap="round" stroke-linejoin="round"/></svg></span>'
  setTimeout(() => {
    btn.innerHTML = html
    btn.style.removeProperty('min-width')
    delete btn.dataset.checking
  }, hold)
}

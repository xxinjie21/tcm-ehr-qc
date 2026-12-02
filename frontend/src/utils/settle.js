/**
 * 内容层「镇定」工具（2026-12-02 批 3，工单 3.14 B）
 *
 * <p>判据只有一条：这个高度/位置变化是不是由「数据本身」决定的。
 * 是内容决定的（列表几条、表格几行、图表有没有数据），CSS 修不掉，只能演过去。</p>
 *
 * <p>三个工具都是原生 JS、零依赖，只动 transform / opacity / 容器 height：</p>
 * <ul>
 *   <li>{@link smoothHeight} 容器因数据长高时，用 220ms 过渡长过去；</li>
 *   <li>{@link flipList} 列表增删排序时，元素从旧位置滑到新位置；</li>
 *   <li>{@link swapFade} 同位置内容整块替换时，旧内容淡出 90ms → 换 → 新内容淡入 160ms。</li>
 * </ul>
 *
 * <p>三条红线（写在这里，改之前先读）：</p>
 * <ol>
 *   <li>smoothHeight 挂到含 ECharts 的容器上时，图表自身的 ResizeObserver 会被容器高度
 *       反复触发 —— 这里用「rAF 合并 + busy 互斥」把它压成每帧最多一次，
 *       并且**不调** chart.resize()（那是图表组件自己的事，本文件不碰 canvas）；</li>
 *   <li>6px 死区不许调小：布局的亚像素抖动（scrollbar、字体回落）就在 1~4px 之间，
 *       调小会把噪声也演成动画，反而一直在动；</li>
 *   <li>swapFade 不许套在含 el-dialog / el-select 的容器上 —— opacity &lt; 1 会创建包含块，
 *       把弹层裁在方框里（本仓 PanelCard.vue 注释记录的既有故障）。</li>
 * </ol>
 */
import { nextTick } from 'vue'
import { isMotionReduced } from './motion-pref'

const EASE = 'cubic-bezier(.22,.8,.2,1)'

/**
 * 容器高度变化时用过渡演过去，而不是瞬间长高。
 * 只在「一次跳变 6–600px」时接管：更小是噪声（6px 死区），更大是整页换内容（该走切页转场）。
 *
 * @param {HTMLElement} el 目标容器（必须是「因数据而长高」的那一层，不能是 el-table 本体）
 * @param {{dur?: number}} [opts]
 * @returns {() => void} 取消函数（组件卸载时调用）
 */
export function smoothHeight(el, { dur = 220, maxStep = 8 } = {}) {
  if (!el || typeof ResizeObserver === 'undefined' || isMotionReduced()) return () => {}
  let prev = el.getBoundingClientRect().height
  let busy = false
  let raf = 0
  let stop = false
  let token = 0 // 每次过渡一个号；过期的回调不许清掉正在跑的那一段

  // 缓动：与全站一致的三次曲线，但**每帧位移再夹 8px 上限**。
  // 只用 CSS transition 做不到这个：205px / 220ms 的峰值是 ~27px/帧（实测），
  // 要压到 8px/帧 就必须要么拉长到 430ms，要么逐帧限速 —— 这里选限速，
  // 时长自动变成「距离 / 8px」，短距离（<100px）仍然是 220ms，长距离才变长。
  const easeOut = (p) => 1 - Math.pow(1 - p, 2.2)

  const run = (from, to) => {
    const my = ++token
    busy = true
    el.style.overflow = 'hidden'
    let cur = from
    const dist = to - from
    const t0 = performance.now()
    el.style.height = `${cur}px`

    const tick = (now) => {
      if (stop || my !== token) return
      const p = Math.min(1, (now - t0) / dur)
      const want = from + dist * (p >= 1 ? 1 : easeOut(p))
      // 每帧最多走 8px：这一条就是「单帧最大变化 ≤ 8px」的保证
      cur += Math.max(-maxStep, Math.min(maxStep, want - cur))
      el.style.height = `${cur}px`
      if (p < 1 || Math.abs(to - cur) > 0.5) raf = requestAnimationFrame(tick)
      else finish()
    }

    const finish = () => {
      if (stop || my !== token) return
      // 收尾与量真实高度放在同一个任务里：先摘 height 量一下自然高度，
      // 若还差一截（内容在我们过渡期间又长了），立刻重新夹住接着演，
      // 中间不发生绘制 —— 否则那截差值会在收尾这一帧一次弹出来（实测 15px）。
      el.style.height = ''
      const now = el.getBoundingClientRect().height
      if (now - cur > 6 && now - cur <= 600) {
        el.style.height = `${cur}px`
        run(cur, now)
        return
      }
      el.style.overflow = ''
      busy = false
      prev = now
    }

    raf = requestAnimationFrame(tick)
  }

  const ro = new ResizeObserver(() => {
    if (busy || stop) return
    // rAF 合并：一次数据落地往往连着几个 ResizeObserver 回调，只处理最后一帧的那个值
    cancelAnimationFrame(raf)
    raf = requestAnimationFrame(() => {
      if (stop || busy) return
      const next = el.getBoundingClientRect().height
      const delta = next - prev
      // 6px 死区：亚像素抖动（scrollbar、字体回落）不演。
      // 只演「长高」：内容变少时（筛选、骨架→内容）瞬间收缩是符合预期的，
      // 去演收缩只会让页面「抽一下再缩」，反而更乱。
      if (delta < 6 || delta > 600) {
        prev = next
        return
      }
      run(prev, next)
    })
  })
  ro.observe(el)

  return () => {
    stop = true
    token++
    ro.disconnect()
    cancelAnimationFrame(raf)
    el.style.height = ''
    el.style.overflow = ''
  }
}

/**
 * First-Last-Invert-Play：记录旧位置 → 改 DOM → 反推位移 → 播回去。
 * 只动 transform，不碰 width/height/top，因此不触发重排。
 *
 * <p>与工单原稿的差别：原稿在 mutate() 之后立刻量「Last」，那是 DOM 版思路；
 * Vue 的 DOM 更新在微任务里，量到的是旧值 —— 这里补一个 nextTick。</p>
 *
 * @param {HTMLElement} container 列表容器（**直接子元素**参与 FLIP）
 * @param {() => any} mutate 触发数据变化（可以是 setter、也可以是 async 函数）
 * @param {{dur?: number, key?: string, keyOf?: (el: HTMLElement) => string}} [opts]
 *        key 为行上的 data-* 属性名；没有稳定 key 就传 keyOf 自己算 —— **不要用索引**
 * @returns {Promise<void>}
 */
export async function flipList(container, mutate, { dur = 200, key = 'data-flip-key', keyOf } = {}) {
  if (!container || isMotionReduced()) {
    await mutate?.()
    return
  }
  const keyOfNode = keyOf || ((n) => n.getAttribute(key))
  const before = new Map()
  for (const n of [...container.children]) before.set(keyOfNode(n) || n, n.getBoundingClientRect())

  await mutate?.()
  await nextTick() // 等 Vue 把 DOM 换完，再量 Last

  for (const n of [...container.children]) {
    const a = before.get(keyOfNode(n) || n)
    if (!a) {
      // 新增行：只淡入，不做位移（否则看起来像「从上面掉下来」）
      n.animate([{ opacity: 0 }, { opacity: 1 }], { duration: 160, easing: EASE })
      continue
    }
    const b = n.getBoundingClientRect()
    const dx = a.left - b.left
    const dy = a.top - b.top
    if (!dx && !dy) continue
    n.animate([{ transform: `translate(${dx}px, ${dy}px)` }, { transform: 'none' }], {
      duration: dur,
      easing: EASE
    })
  }
}

/**
 * 同位置内容整块替换：旧内容淡出 90ms → 换 → 新内容淡入 160ms（合计 250ms）。
 *
 * <p>⚠️ 只给**不含** el-dialog / el-select 的容器用。opacity &lt; 1 会创建包含块，
 * 弹层会被裁在方框里。</p>
 *
 * <p>结束时把本函数自己起的两段动画 cancel 掉，交还样式 —— 不留 fill 残留。</p>
 *
 * @param {HTMLElement} el
 * @param {() => any} [mutate] 换内容；不传则视为「DOM 由框架自己更新」（Vue watch 场景）
 * @param {{out?: number, inn?: number}} [opts]
 * @returns {Promise<void>}
 */
export async function swapFade(el, mutate, { out = 90, inn = 160 } = {}) {
  if (!el || isMotionReduced()) {
    await mutate?.()
    return
  }
  const outs = el.animate([{ opacity: 1 }, { opacity: 0 }], { duration: out, easing: 'ease-out', fill: 'forwards' })
  await outs.finished.catch(() => {})
  await mutate?.()
  await nextTick()
  const ins = el.animate([{ opacity: 0 }, { opacity: 1 }], { duration: inn, easing: EASE, fill: 'forwards' })
  await ins.finished.catch(() => {})
  // 只 cancel 自己起的这两段：容器上可能还有别人的动画（如 page-in）
  outs.cancel()
  ins.cancel()
}

/**
 * 内容层「镇定」工具（2026-12-02 批 3，工单 3.14 B）
 *
 * <p>判据只有一条：这个高度/位置变化是不是由「数据本身」决定的。
 * 是内容决定的（列表几条、表格几行、图表有没有数据），CSS 修不掉，只能演过去。</p>
 *
 * <p>三个工具都是原生 JS、零依赖，只动 transform / opacity / 容器 height：</p>
 * <ul>
 *   <li>{@link smoothHeight} 容器因数据长高时，用一次连续过渡长过去（按距离 180/260/320ms）；</li>
 *   <li>{@link flipList} 列表增删排序时，元素从旧位置滑到新位置；</li>
 *   <li>{@link swapFade} 同位置内容整块替换时，旧内容淡出 90ms → 换 → 新内容淡入 160ms。</li>
 * </ul>
 *
 * <p>三条红线（写在这里，改之前先读）：</p>
 * <ol>
 *   <li>smoothHeight 挂到含 ECharts 的容器上时，高度过渡会触发图表自身的 ResizeObserver ——
 *       这里用「同步钳位 + busy 互斥」把每帧最多一次压住，并且**不调** chart.resize()
 *       （那是图表组件自己的事，本文件不碰 canvas）；</li>
 *   <li>6px 死区不许调小：布局的亚像素抖动（scrollbar、字体回落）就在 1~4px 之间，
 *       调小会把噪声也演成动画，反而一直在动；</li>
 *   <li>swapFade 不许套在含 el-dialog / el-select 的容器上 —— opacity &lt; 1 会创建包含块，
 *       把弹层裁在方框里（本仓 PanelCard.vue 注释记录的既有故障）。</li>
 * </ol>
 */
import { nextTick } from 'vue'
import { isMotionReduced } from './motion-pref'

const EASE = 'cubic-bezier(.22,.8,.2,1)'

// 高度过渡单独用一条「起步缓」的曲线：全站令牌曲线的 y1=0.8 太冲，
// 455px / 320ms 时首帧就要走 ~140px（实测 1062→1205 一帧），超过「单帧 ≤120px」。
// 这条起步斜率为 0，峰值速度约为均速的 1.6 倍，最长 455px 也只有 ~40px/帧。
const EASE_H = 'cubic-bezier(.33,0,.2,1)'

/**
 * 容器高度变化时用**一次连续过渡**演过去，而不是瞬间长高、也不是一格格阶梯。
 * 只在「一次跳变 6–600px」时接管：更小是噪声（6px 死区），更大是整页换内容（该走切页转场）。
 *
 * <p>2026-12-02 批 3 返工（用户逐帧实测后定的三条）：</p>
 * <ol>
 *   <li>一次连续过渡，时长按距离分档：&lt;80px → 180ms、80–240px → 260ms、&gt;240px → 320ms。
 *       上一版逐帧夹 8px/帧，实测出来是一串 1px 台阶，比一次过渡更像抖 —— 该指标作废；</li>
 *   <li>挂载即钉住：先写 el.style.height = 当前高度 + overflow:hidden，
 *       目标一律取 el.scrollHeight —— scrollHeight 不受内联 height 影响，
 *       钉住不会让目标跟着变小；</li>
 *   <li>钳位必须在 **RO 回调里同步做**（ResizeObserver 在布局后、绘制前回调）。
 *       上一版延后到 requestAnimationFrame，那一帧新高度已经画出去，
 *       所以实测能看到 +164 / +445 的硬跳 —— 这才是「没接住」的真因。</li>
 * </ol>
 *
 * <p>收尾用 setTimeout(dur + 40)，不用 transitionend：过渡被打断时 transitionend 不会来，
 * busy 会永久卡死，之后的高度变化全被丢掉。</p>
 *
 * @param {HTMLElement} el 目标容器（必须是「因数据而长高」的那一层，不能是 el-table 本体）
 * @returns {() => void} 取消函数（组件卸载时调用）
 */
export function smoothHeight(el) {
  if (!el || typeof ResizeObserver === 'undefined' || isMotionReduced()) return () => {}

  // 位移越远给的时间越多，但封顶 320ms —— 再长就读作「卡」了
  const durOf = (d) => (d < 80 ? 180 : d <= 240 ? 260 : 320)

  let last = el.getBoundingClientRect().height // 当前**已绘制**高度
  let busy = false
  let timer = 0
  let raf = 0
  let stop = false
  let token = 0

  // 挂载即钉住：这次写入发生在首帧之前，页面第一帧就是「当前高度」。
  // 钉住只守第一帧 —— 首帧过后若没有变化就解开（否则内容永远被 overflow:hidden 裁着）
  el.style.overflow = 'hidden'
  el.style.height = `${last}px`

  // 探查：读 scrollHeight（不受内联 height 影响）拿到内容真实高度。
  // ⚠️ 必须**同步**调用 —— 钉住之后元素自身的 border-box 不再变化，
  //    ResizeObserver 不会回调；而 MutationObserver 的回调是微任务，
  //    跑在本次 DOM 变更之后、绘制之前，此时强制布局再钳住，画面看不到硬跳。
  //    上一版延到 requestAnimationFrame，那一帧新高度已经画出去 —— 这才是真凶。
  const check = () => {
    if (stop || busy) return
    const natural = el.scrollHeight
    const delta = natural - last
    if (delta > 6 && delta <= 600) {
      run(last, natural)
    } else if (delta < -6 || delta > 600) {
      // 收缩 / 一次变化过大（整页换内容）：不演，直接交还自然高度。
      // 必须解开钉子，否则 overflow:hidden 会把内容永久裁着。
      el.style.transition = ''
      el.style.height = ''
      el.style.overflow = ''
      last = el.getBoundingClientRect().height
    } else if (Math.abs(delta) >= 1) {
      // 1~6px 的抖动：不动样式，只对齐基准，别把噪声演成动画
      last = natural
    }
  }

  const run = (from, to) => {
    const my = ++token
    busy = true
    const dur = durOf(Math.abs(to - from))
    el.style.overflow = 'hidden'
    el.style.height = `${from}px`
    void el.offsetHeight // 提交起点；否则同帧里的两个 height 会被合并、直接跳过去
    el.style.transition = `height ${dur}ms ${EASE_H}`
    el.style.height = `${to}px`
    window.clearTimeout(timer)
    timer = window.setTimeout(() => finish(my), dur + 40)
  }

  const finish = (my) => {
    if (stop || my !== token) return
    el.style.transition = ''
    el.style.height = ''
    el.style.overflow = ''
    busy = false
    last = el.getBoundingClientRect().height
    // 过渡期间数据又长了一截：紧接着补一段（起点就是当前高度，不会有弹跳）
    const next = el.scrollHeight
    if (next - last > 6 && next - last <= 600) run(last, next)
  }

  // 两条触发：内容变了（DOM 变了）→ MO；外部直接改尺寸 → RO。
  const mo = new MutationObserver(check)
  mo.observe(el, { childList: true, subtree: true, characterData: true })
  const ro = new ResizeObserver(() => {
    if (stop || busy) return
    check()
  })
  ro.observe(el)

  return () => {
    stop = true
    token++
    mo.disconnect()
    ro.disconnect()
    cancelAnimationFrame(raf)
    window.clearTimeout(timer)
    el.style.transition = ''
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
  // 只 cancel 自己起的这两段：容器上可能还有别人的动画（如换页入场）
  outs.cancel()
  ins.cancel()
}

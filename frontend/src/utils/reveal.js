// 进场动效（2026-12-02，用户要求「页面内容从上到下依次显现」，参考其笔记站的做法）：
// 参考站是「块级元素逐个 6px 上浮 + 淡入，块与块步进 18ms、单块 380–400ms」，
// 观感是内容自页面向下一条一条长出来，而不是整页一起淡入。
//
// 收集方式：
//   ① 从主区开始，凡是「只有一个可见子元素」的壳层（页面根 div、el-tabs、tab-pane…）
//      一直往下钻，钻到出现平级内容为止 —— 页面组件的多层包裹不参与编号；
//   ② 从那里起按文档顺序取两层块：第一层（筛选条 / 卡片 / 分栏…）+ 它们的一级子块；
//   ③ 表格、分页、弹层内部一律不拆（行数太多会变成几百个动画，滚动发涩）。
// 编号即出场顺序，越靠下的块越晚出现。
//
// 为什么在 JS 里编号：① 子块数量受数据和 v-if 影响，nth-child 会错位；
// ② KeepAlive 切回缓存页时 DOM 不重建，需要「摘 class → 强制回流 → 加回」才能重播。

import { isMotionReduced } from './motion-pref'

const STEP_MS = 18 // 与参考站一致：每块比上一块晚 18ms
const MAX_DELAY_MS = 200 // 总延迟封顶（2026-12-02 批 2：300 → 200，整段 ≤ 420ms）
const DURATION_MS = 200 // 与 theme.css 的 .rv-in（200ms / 4px / cubic-bezier(.22,.8,.2,1)）一致
const MAX_BLOCKS = 10 // 「换层」后最多 10 块（延迟封顶 96ms，块数不影响总时长，只影响 DOM 数量）
const SKIP_INNER = '.el-table, .el-pagination, .el-dialog, .el-overlay, [data-no-reveal]'
// 主区里不属于「页面内容」的固定构件：面包屑自带淡入、h1 只是无障碍用、弹层是传送门宿主
const SKIP_PAGE = '.crumb, .visually-hidden, .el-overlay, .skip-link, .el-loading-mask, .el-tabs__header'

function visibleChildren(el) {
  return [...el.children].filter((c) => {
    if (c.matches(SKIP_PAGE)) return false
    if (c.matches(SKIP_INNER) || c.closest(SKIP_INNER)) return false
    const cs = getComputedStyle(c)
    if (cs.display === 'none' || cs.visibility === 'hidden') return false
    const r = c.getBoundingClientRect()
    return r.height >= 4 && r.width >= 4
  })
}

// 钻进「只有一个可见子元素」的壳，钻到出现平级内容为止（最多 6 层，防意外死循环）
function unwrap(el) {
  let cur = el
  for (let i = 0; i < 6; i += 1) {
    const kids = visibleChildren(cur)
    if (kids.length !== 1) break
    cur = kids[0]
  }
  return cur
}

// 「栅格条」：display:grid + 3–6 个可见子元素 + 每个都矮于 200px（看板的 5 张指标卡就是这种）。
// 判据全部走计算样式，不写死 .stats 之类的类名 —— 换主题/改结构也成立。
// 这是「换层」之外唯一允许再拆一层的例外（2026-12-02 用户拍板，别扩大）。
function isGridStrip(el) {
  const cs = getComputedStyle(el)
  if (!/grid/.test(cs.display)) return false
  const kids = visibleChildren(el)
  return kids.length >= 3 && kids.length <= 6 && kids.every((k) => k.getBoundingClientRect().height < 200)
}

export function staggerReveal(container, { step = STEP_MS, maxDelay = MAX_DELAY_MS } = {}) {
  if (!container) return
  // 系统开了「减少动态效果」就整体跳过（无障碍）；?motion=1 强制播放时照常
  if (isMotionReduced()) return

  const root = unwrap(container)

  // 只收一层（2026-12-02 批 2）：此前把 l1 和 l1 的子元素都收进来，父子各挂一次 .rv-in，
  // 子块实际爬了 12px（父 6 + 子 6）且两者延迟差 18ms —— 观感是「往上爬两步、中间顿一下」，
  // 这是切页抖的主因。工单原稿里那句 `blocks.some(b => b.contains(l1))` 是空操作
  // （l1 之间互不包含，永远命不中），照抄旧句等于没改；真正的改法就是不收第二层。
  const blocks = visibleChildren(root)

  // 「换层」（2026-12-02 用户拍板，替代整体拆粒度）—— 三条规则，缺一条就回到叠加抖动：
  //   ① 只换不叠：某块高度 > 320px 且内部没有 .el-table 时，用**它自己的**可见子块替换它，
  //      父块不参与动画 —— 任何时刻只有一层在位移；
  //   ② 替换后最多 4 个，总数不超过 6（MAX_BLOCKS），超出截断，其余共用最后一档延迟；
  //   ③ 只下钻一层、不递归；表格 / 分页 / 弹层永远不拆（visibleChildren 已用 SKIP_INNER 排除）。
  // 实测：页根顶层常只有 2–3 块（一块 815px 的容器里塞着 5 张卡），整块淡入既看不出「长出来」，
  // .rv-in 数量又低到 2。换层后看板 3 → 6；表格页主体是 el-table，不拆。
  const expanded = []
  for (const b of blocks) {
    const h = b.getBoundingClientRect().height
    const big = h > 320 && !b.querySelector('.el-table')
    if (big || isGridStrip(b)) {
      // 大块最多换 4 个；栅格条本身就是 3–6 条并列，按原样取
      const kids = big ? visibleChildren(b).slice(0, 4) : visibleChildren(b)
      if (kids.length >= 2) {
        expanded.push(...kids)
        continue
      }
    }
    expanded.push(b)
  }

  // 「栅格拆条」（唯一例外，只此一层）：换层后如果拿到的是栅格容器（看板 div.stats 装 5 张卡），
  // 再把它换成并列的小条 —— 否则 5 张卡还是一起蹦出来。不递归，条里的子块不再拆。
  const striped = []
  for (const b of expanded) {
    if (isGridStrip(b)) {
      const kids = visibleChildren(b)
      if (kids.length >= 2) {
        striped.push(...kids)
        continue
      }
    }
    striped.push(b)
  }
  const finalBlocks = striped.slice(0, MAX_BLOCKS)

  // 先复位，保证缓存页切回来也能重播
  window.clearTimeout(container.__rvTimer) // 上一次的收尾定时器不能打到新一轮上
  container.querySelectorAll('.rv-in').forEach((el) => {
    el.classList.remove('rv-in')
    el.style.removeProperty('--rv-d')
  })
  if (!finalBlocks.length) return
  // 读一次布局，把「摘 class」提交掉，下一帧加回去才会重新计时
  void container.offsetWidth

  finalBlocks.forEach((el, i) => {
    el.style.setProperty('--rv-d', Math.min(i * step, maxDelay) + 'ms')
    el.classList.add('rv-in')
  })

  // 播完摘掉：留着 animation 会常驻合成层，表格滚动会发涩。
  // 收尾 = 最后一个块的延时 + 单块时长 + 40ms 余量（原来留 120ms，实测切页 360ms 时类还挂着，
  // 与「360ms 后归 0」不符；40ms ≈ 2.5 帧，够覆盖样式应用的那一两帧抖动，又不会提前切断动画）。
  const total = Math.min((finalBlocks.length - 1) * step, maxDelay) + DURATION_MS + 40
  container.__rvTimer = window.setTimeout(() => {
    finalBlocks.forEach((el) => {
      el.classList.remove('rv-in')
      el.style.removeProperty('--rv-d')
    })
  }, total)
}

/**
 * 等页面「安静」了再演首屏分层（2026-12-02 批 2，工单 3.13 改法二）。
 *
 * <p>为什么要等：`nextTick` 只保证组件挂上了，接口还没回来。列表/图表一到位，
 * 正在位移的块基准位置全变（实测 main.scrollHeight 908 → 1107 → 1069），
 * 位移就变成「跳」。这里用 MutationObserver 盯连续 140ms 没有 DOM 变化 = 数据已落地，
 * 才开始编号播放。</p>
 *
 * <p>硬兜底 900ms：再慢的接口也不能让首屏一直空着（内容此时是 opacity:1 的静态状态，
 * 只是没有「长出来」的效果）。</p>
 *
 * <p>⚠️ 只给首屏用（首挂载 / 数据安静后一次）。路由切换与 KeepAlive 切回不再调用它，
 * 否则就是「整体转场 + 逐块 stagger」叠着跑 —— 那正是「抖」与「死板」的另一半来源。</p>
 *
 * @returns {() => void} 取消函数（切页/卸载前调用，避免上一页的定时器打到新页上）
 */
export function staggerRevealWhenSettled(container, { quiet = 140, timeout = 900 } = {}) {
  if (!container) return () => {}
  let timer = 0
  let mo = null
  let stopped = false
  const fire = () => {
    if (stopped) return
    stopped = true
    mo?.disconnect()
    window.clearTimeout(timer)
    staggerReveal(container)
  }
  const bump = () => {
    window.clearTimeout(timer)
    timer = window.setTimeout(fire, quiet) // 连续 quiet 毫秒没有 DOM 变化 = 数据已落地
  }
  mo = new MutationObserver(bump)
  // 只盯「元素增删」，不盯 characterData：进度文字每秒刷新会把静默期无限推后
  mo.observe(container, { childList: true, subtree: true })
  const hardStop = window.setTimeout(fire, timeout) // 接口极慢时也别让首屏一直空着
  bump()
  return () => {
    stopped = true
    mo?.disconnect()
    window.clearTimeout(timer)
    window.clearTimeout(hardStop)
  }
}

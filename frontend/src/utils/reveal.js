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
const MAX_DELAY_MS = 300 // 总延迟封顶，避免长页面等到一秒后才动
const DURATION_MS = 380 // 与 theme.css 的 .rv-in 一致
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

export function staggerReveal(container, { step = STEP_MS, maxDelay = MAX_DELAY_MS } = {}) {  if (!container) return
  // 系统开了「减少动态效果」就整体跳过（无障碍）；?motion=1 强制播放时照常
  if (isMotionReduced()) return

  const root = unwrap(container)

  // 文档顺序的两层块：先父块，再它的一级子块
  const blocks = []
  for (const l1 of visibleChildren(root)) {
    blocks.push(l1)
    for (const l2 of visibleChildren(l1)) blocks.push(l2)
  }

  // 先复位，保证缓存页切回来也能重播
  container.querySelectorAll('.rv-in').forEach((el) => {
    el.classList.remove('rv-in')
    el.style.removeProperty('--rv-d')
  })
  if (!blocks.length) return
  // 读一次布局，把「摘 class」提交掉，下一帧加回去才会重新计时
  void container.offsetWidth

  blocks.forEach((el, i) => {
    el.style.setProperty('--rv-d', Math.min(i * step, maxDelay) + 'ms')
    el.classList.add('rv-in')
  })

  // 播完摘掉：留着 animation 会常驻合成层，表格滚动会发涩
  const total = Math.min((blocks.length - 1) * step, maxDelay) + DURATION_MS + 120
  window.setTimeout(() => {
    blocks.forEach((el) => {
      el.classList.remove('rv-in')
      el.style.removeProperty('--rv-d')
    })
  }, total)
}

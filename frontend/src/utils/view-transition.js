/**
 * 页面切换转场（View Transitions API，2026-12-02 动效规范 §2）
 *
 * <p>为什么这么做：此前换页是「硬切」—— 旧页瞬间消失、新页瞬间铺满，
 * 眼睛会把两次重绘读成闪一下。这里把导航塞进 `document.startViewTransition` 的回调，
 * 浏览器先拍旧页快照、再拍新页快照，CSS 只需给这两张快照写 0.22s / 0.36s 的进出场
 * （见 styles/motion.css 的 ::view-transition-* 段）。</p>
 *
 * <p>几条边界，都是规范里点名的：</p>
 * <ul>
 *   <li>不支持 View Transitions 或系统开了「减少动态效果」→ 直接导航，<b>不做替代动画</b>
 *       （退回 out-in 那种中间空白比硬切更糟）；</li>
 *   <li>同路径的参数变化（筛选、页内 tab、详情切换）不转场，只换内容；</li>
 *   <li>`running` 防重入：上一次转场没结束就再点，走普通导航，不叠两套动画；</li>
 *   <li>前进/后退走 popstate，不经 push，这里单独补一次转场；</li>
 *   <li>转场结束后滚动复位由布局层的 route watch 负责（内容是 main 内部滚动，
 *       window.scrollTo 在这里无效）。</li>
 * </ul>
 */
const REDUCED = '(prefers-reduced-motion: reduce)'

/** 把目标解析成「路径」，用来判断是同路径换参数还是真换页 */
function targetPath(router, to) {
  if (typeof to === 'string') return to.split('?')[0].split('#')[0]
  if (to && typeof to === 'object') {
    if (to.path) return to.path
    try {
      return router.resolve(to).path
    } catch {
      return ''
    }
  }
  return ''
}

export function installViewTransition(router) {
  if (typeof document === 'undefined' || typeof document.startViewTransition !== 'function') return
  if (window.matchMedia(REDUCED).matches) return

  let running = false
  let active = null

  const run = (fn) => {
    // 转场未结束时的第二次跳转（用户连点两个菜单）：先把旧快照掐掉再普通导航，
    // 否则第一次的快照还挂在 ::view-transition 上，第二次的 DOM 变化会被它盖住。
    if (running) {
      active?.skipTransition?.()
      return fn()
    }
    running = true
    const vt = document.startViewTransition(() => fn())
    active = vt
    Promise.resolve(vt.finished)
      .catch(() => {})
      .finally(() => {
        running = false
        active = null
      })
    return vt.finished
  }

  for (const name of ['push', 'replace']) {
    const raw = router[name].bind(router)
    router[name] = (to, ...rest) => {
      const samePage = targetPath(router, to) === router.currentRoute.value.path
      return samePage ? raw(to, ...rest) : run(() => raw(to, ...rest))
    }
  }

  // 前进/后退：路由自己处理 popstate，这里只负责在它前后各拍一张快照。
  // 用 afterEach 的一次性订阅等导航落地，再放行新快照；600ms 兜底避免卡住。
  window.addEventListener('popstate', () => {
    if (running) return
    running = true
    const vt = document.startViewTransition(
      () =>
        new Promise((resolve) => {
          const off = router.afterEach(() => {
            off()
            resolve()
          })
          setTimeout(resolve, 600)
        })
    )
    Promise.resolve(vt.finished)
      .catch(() => {})
      .finally(() => {
        running = false
      })
  })
}

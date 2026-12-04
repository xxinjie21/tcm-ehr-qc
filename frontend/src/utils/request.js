import axios from 'axios'
import { ElMessage } from 'element-plus'
import router from '@/router'
import { useUserStore } from '@/stores/user'
import { describeBizError, describeHttpError } from '@/utils/errorMessage'

/**
 * 全局 axios 实例与两个拦截器。
 *
 * ⚠️ 本文件只管「怎么发请求、失败后做什么副作用」；**面向用户的文案在
 * `@/utils/errorMessage`**（`apiErrorMessage` / `describeHttpError` / `describeBizError`）。
 * 两者原先挤在一个文件里，改一句提示得先读懂拦截器。
 *
 * 文件流（responseType: 'blob'）不套 Result，拦截器直接透传 response.data。
 *
 * 静默开关：请求第二参可传 `{ silent: true }`（axios 会原样挂在 config 上），
 * 拦截器据此跳过 ElMessage —— 供健康探测 / 后台刷新这类「失败由页面自己降级」的请求使用；
 * 401 清登录态与跳登录不受它影响，任何请求都照旧执行。
 *
 * 取消信号：axios 原生支持 config.signal（AbortController），`usePagedList` 在换筛 /
 * 翻页前 abort 上一个请求时走的就是它。**被取消的请求不是错误** —— 拦截器要把它
 * 与「真的失败」区分开：不弹提示、不动登录态、原样 reject，由调用方捕获。
 */

const request = axios.create({
  baseURL: '/api',
  timeout: 30000
})

request.interceptors.request.use((config) => {
  // 1. token 统一从 user store 取，不直接读 localStorage ——
  //    stores/user.js 是 token 的唯一写入方，这里再读一次 localStorage 就是第二份读源：
  //    两者一旦不一致（store 已 logout、localStorage 还没清），请求会带着已注销的 token 发出，
  //    表现为「明明退出登录了还报 401」。
  //    依赖方向：request.js -> stores/user.js（user.js 不 import request.js，无环）。
  const token = useUserStore().token
  // 2. 有 token 则注入 Authorization 请求头
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

// 401：清登录态（token / role / menus）并回登录页；403：仅提示无权限，不跳转

// 一次 401 会连带多个并发请求一起失败，只处理第一次。
// 不加这个开关，退出登录的瞬间会连续 logout + 连续 replace，页面抖一下才停。
let redirecting = false

function redirectToLogin() {
  if (redirecting) return
  redirecting = true
  const current = router.currentRoute.value
  // 1. 已经在登录页就不跳（登录时密码错也是 401，此时只需要提示，不能把 redirect 再套一层）
  const onLogin = current.path === '/login'
  // 用 router.resolve 生成地址，不要手拼字符串：原地址里的 ? & = 必须整体编码，
  // 否则 /records?grade=A&dept=X 会变成 redirect=/records?grade=A + 一个多余的 dept 参数，
  // 登录后回跳就只剩第一个筛选条件。
  const loginHref = router.resolve({
    path: '/login',
    query: onLogin ? {} : { redirect: current.fullPath }
  }).href
  // 2. 清登录态
  useUserStore().logout()
  if (onLogin) {
    redirecting = false
    return
  }
  // 跳转前只提示这一次：同一次 401 会连带十几个接口同时失败，
  // 逐条弹后端文案会在屏幕上叠一摞「未登录或token失效」
  ElMessage.error('登录已过期，请重新登录')
  // 3. 先走路由跳转（不整页刷新，快）。路由被守卫挡住或失败时，1 秒后整页替换兜底，
  //    避免用户停在一个所有请求都 401 的页面上反复点。
  router.replace(loginHref).catch(() => {})
  setTimeout(() => {
    if (router.currentRoute.value.path !== '/login') {
      window.location.replace(loginHref)
    }
    redirecting = false
  }, 1000)
}

request.interceptors.response.use(
  (response) => {
    // 文件流（blob）不套 Result，直接返回
    if (response.config.responseType === 'blob') {
      return response.data
    }
    // 统一响应体 Result
    const res = response.data
    // 非 200 视为失败：提示后 reject，401 额外清登录态
    if (res.code !== 200) {
      const { message, logout } = describeBizError(res)
      // silent 用于健康探测等后台请求，失败只走页面内降级提示，不弹全局红条
      // （例：/api/nlp/health 在未部署 NLP 的后端上是 404，打开结构化解析页
      //   就弹一条「接口不存在」纯属噪音，页面自己会显示「不知道服务状态」）。
      // ⚠️ 只跳过提示：logout（401 清登录态 / 跳登录）与 silent 无关，必须照旧执行，
      //    否则一次后台探测撞上过期 token，登录态会被静默吞掉、用户毫无感知。
      // 要跳登录页时由 redirectToLogin 统一提示一次，这里不重复弹后端文案。
      if (logout && router.currentRoute.value.path !== '/login') {
        redirectToLogin()
      } else if (!response.config?.silent) {
        ElMessage.error(message)
      }
      return Promise.reject(new Error(res.msg))
    }
    return res
  },
  (error) => {
    // 请求被 AbortController 主动取消（usePagedList 换筛 / 翻页时 abort 上一个）：
    // 预期内行为，不是错误 —— 不提示、不动登录态，原样透传给调用方处理。
    if (axios.isCancel(error)) {
      return Promise.reject(error)
    }
    const { message, logout } = describeHttpError(error)
    // 同上：silent 只压提示不压副作用。error.config 在请求还没发出的错误里可能不存在
    // （如请求拦截器抛错），用可选链按「不静默」处理，宁可多提示也不吞掉真问题。
    if (logout && router.currentRoute.value.path !== '/login') {
      redirectToLogin()
    } else if (!error.config?.silent) {
      ElMessage.error(message)
    }
    return Promise.reject(error)
  }
)

export default request

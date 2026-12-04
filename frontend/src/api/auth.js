/**
 * api 层：AuthController 的前端调用封装。
 * 使用页面：登录页 /login、注册页 /register、顶栏退出。
 * 约定：统一走 request 实例（token 由拦截器注入、错误由拦截器统一提示）；
 *       需要取消的请求接收 signal，需要静默失败的请求传 silent。
 */

import request from '@/utils/request'

/** login：后端 POST /auth/login；入参 data */
export function login(data) {
  return request.post('/auth/login', data)
}

// 用户注册（角色固定为「用户」，后端不接收 role）
/** register：后端 POST /auth/register；入参 data */
export function register(data) {
  return request.post('/auth/register', data)
}

// 退出登录：让服务端作废该用户全部已签发的令牌
// 不调这个的话，那张 JWT 在有效期内仍可用 —— 复制到别的浏览器照样能调接口
/** logout：后端 POST /auth/logout；入参 无 */
export function logout() {
  return request.post('/auth/logout')
}

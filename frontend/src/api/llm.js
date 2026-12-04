/**
 * api 层：LlmController 的前端调用封装。
 * 使用页面：模型设置弹窗 LlmConfigDialog。
 * 约定：统一走 request 实例（token 由拦截器注入、错误由拦截器统一提示）；
 *       需要取消的请求接收 signal，需要静默失败的请求传 silent。
 */

import request from '@/utils/request'

// LLM 运行时配置。
// 常规读取只回掩码；真实密钥仅在点小眼睛时按需读取，关闭即丢弃，不写 localStorage。

/** getLlmConfig：后端 GET /llm/config；入参 无 */
export function getLlmConfig() {
  return request.get('/llm/config')
}

// 查看当前用户自己的真实密钥（眼睛显隐用）
/** getLlmApiKey：后端 GET /llm/config/api-key；入参 无 */
export function getLlmApiKey() {
  return request.get('/llm/config/api-key')
}

/** updateLlmConfig：后端 PUT /llm/config；入参 data */
export function updateLlmConfig(data) {
  return request.put('/llm/config', data)
}

// 连通性探测（先试后存）：后端探测超时上限 20 秒，此处给 25 秒余量，
// 避免 axios 默认 30 秒之前先被前端中断而只看到「网络异常」。
/** testLlmConfig：后端 POST /llm/test；入参 data */
export function testLlmConfig(data) {
  return request.post('/llm/test', data, { timeout: 25000 })
}

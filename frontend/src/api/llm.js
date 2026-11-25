import request from '@/utils/request'

// LLM 运行时配置。
// 常规读取只回掩码；真实密钥仅在点小眼睛时按需读取，关闭即丢弃，不写 localStorage。

export function getLlmConfig() {
  return request.get('/llm/config')
}

// 查看当前用户自己的真实密钥（眼睛显隐用）
export function getLlmApiKey() {
  return request.get('/llm/config/api-key')
}

export function updateLlmConfig(data) {
  return request.put('/llm/config', data)
}

// 连通性探测（先试后存）：后端探测超时上限 20 秒，此处给 25 秒余量，
// 避免 axios 默认 30 秒之前先被前端中断而只看到「网络异常」。
export function testLlmConfig(data) {
  return request.post('/llm/test', data, { timeout: 25000 })
}

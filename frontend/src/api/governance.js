/**
 * api 层：GovernanceController 的前端调用封装。
 * 使用页面：清洗与导出 /governance（清洗卡）。
 * 约定：统一走 request 实例（token 由拦截器注入、错误由拦截器统一提示）；
 *       需要取消的请求接收 signal，需要静默失败的请求传 silent。
 */

import request from '@/utils/request'

/** normalize：后端 POST /governance/normalize；入参 data */
export function normalize(data) {
  return request.post('/governance/normalize', data, { timeout: 60000 })
}

// 同步清洗（保留兼容）。新代码走下方异步接口：可看真实进度、可停止。
/** clean：后端 POST /governance/clean；入参 data */
export function clean(data) {
  return request.post('/governance/clean', data, { timeout: 300000 })
}

// 提交异步清洗任务：立即返回任务 ID，进度靠轮询
/** submitCleanBatch：后端 POST /governance/clean/batch；入参 data */
export function submitCleanBatch(data) {
  return request.post('/governance/clean/batch', data)
}

// 查清洗任务进度
/** getCleanBatch：后端 GET /governance/clean/batch/；入参 id */
export function getCleanBatch(id) {
  return request.get('/governance/clean/batch/' + id)
}

// 最近清洗任务列表（页面加载时据此恢复「运行中」任务，避免刷新后看不到进度）
/** listCleanBatch：后端 GET /governance/clean/batch；入参 无 */
export function listCleanBatch() {
  return request.get('/governance/clean/batch')
}

// 请求取消清洗任务
/** cancelCleanBatch：后端 POST /governance/clean/batch/；入参 id */
export function cancelCleanBatch(id) {
  return request.post('/governance/clean/batch/' + id + '/cancel')
}

// 导出与预览在 @/api/export（路径域是 /export/*，不属于本模块）

/** governanceStats：后端 GET /governance/stats；入参 无 */
export function governanceStats() {
  return request.get('/governance/stats')
}

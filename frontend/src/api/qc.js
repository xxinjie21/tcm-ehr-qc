/**
 * api 层：QcController 的前端调用封装。
 * 使用页面：质控校验 /qc-check、病历详情质控页签。
 * 约定：统一走 request 实例（token 由拦截器注入、错误由拦截器统一提示）；
 *       需要取消的请求接收 signal，需要静默失败的请求传 silent。
 */

import request from '@/utils/request'

// 单条预检评分（扣分明细）：POST /qc/score { recordId }
/** qcScore：后端 POST /qc/score；入参 data */
export function qcScore(data) {
  return request.post('/qc/score', data)
}

// 质控规则：读取 / 保存 / 恢复默认（{rules, warnings}）
/** getQcRules：后端 GET /qc/rules；入参 无 */
export function getQcRules() {
  return request.get('/qc/rules')
}
/** updateQcRules：后端 PUT /qc/rules；入参 rules */
export function updateQcRules(rules) {
  return request.put('/qc/rules', rules, { timeout: 60000 })
}
/** resetQcRules：后端 POST /qc/rules/reset；入参 无 */
export function resetQcRules() {
  return request.post('/qc/rules/reset')
}

// 范围扣分维度聚合：参数 department/start/end/grade
/** getDeductionStats：后端 GET /qc/deduction-stats；入参 params */
export function getDeductionStats(params) {
  return request.get('/qc/deduction-stats', { params })
}

// ===== 质控批量重算（§七 L5/L6：异步任务，4 个接口）=====
// 提交：返回 taskId，不等结果（原先是长耗时同步接口，前端要放宽到 200s 超时）
/** recomputeQc：后端 POST /qc/score/batch；入参 data */
export function recomputeQc(data) {
  return request.post('/qc/score/batch', data)
}

// 任务列表（最近 50 条，不含失败明细）
/** listQcBatch：后端 GET /qc/score/batch；入参 无 */
export function listQcBatch() {
  return request.get('/qc/score/batch')
}

// 任务进度 + 分级汇总（含失败明细）；前端 2s 轮询本接口
/** getQcBatch：后端 GET /qc/score/batch/${id}；入参 id */
export function getQcBatch(id) {
  return request.get(`/qc/score/batch/${id}`)
}

// 取消任务：排队中的直接落终态，运行中的置取消位由 worker 自行收尾
/** cancelQcBatch：后端 POST /qc/score/batch/${id}/cancel；入参 id */
export function cancelQcBatch(id) {
  return request.post(`/qc/score/batch/${id}/cancel`)
}

// 仅重试失败的记录：按原任务失败集合重新提交一个只跑这批病历的重算任务
/** retryQcBatchFailed：后端 POST /qc/score/batch/${id}/retry-failed；入参 id */
export function retryQcBatchFailed(id) {
  return request.post(`/qc/score/batch/${id}/retry-failed`)
}

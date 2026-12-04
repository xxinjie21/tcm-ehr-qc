/**
 * api 层：LogController 的前端调用封装。
 * 使用页面：审计日志 /audit-log、病历详情「活动」页签。
 * 约定：统一走 request 实例（token 由拦截器注入、错误由拦截器统一提示）；
 *       需要取消的请求接收 signal，需要静默失败的请求传 silent。
 */

import request from '@/utils/request'

/** getLogs：后端 GET /logs；入参 params, config = {} */
export function getLogs(params, config = {}) {
  return request.get('/logs', { params, ...config })
}

// 操作类型选项：取库中实际出现过的值，避免前端写死清单与后端漂移
/** getLogActions：后端 GET /logs/actions；入参 无 */
export function getLogActions() {
  return request.get('/logs/actions')
}

// 导出走文件流，数据量大时远超默认 30s，单独放宽超时
/** exportLogs：后端 GET /logs/export；入参 params */
export function exportLogs(params) {
  return request.get('/logs/export', { params, responseType: 'blob', timeout: 200000 })
}

// 按对象查活动流（对标 D3）：病历详情页的「活动」页签用它。
// 后端按 (org_id, object_type, object_id) 建索引，且复用审计页同一套可见范围。
/** getObjectLogs：后端 GET /logs/by-object；入参 { objectType, objectId, page = 1, pageSize = 20 } */
export function getObjectLogs({ objectType, objectId, page = 1, pageSize = 20 }) {
  return request.get('/logs/by-object', { params: { objectType, objectId, page, pageSize } })
}

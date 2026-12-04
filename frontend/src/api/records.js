/**
 * api 层：RecordController 的前端调用封装。
 * 使用页面：病历数据 /records、病历详情弹窗。
 * 约定：统一走 request 实例（token 由拦截器注入、错误由拦截器统一提示）；
 *       需要取消的请求接收 signal，需要静默失败的请求传 silent。
 */

import request from '@/utils/request'

// 病历批量导入（多文件，Excel 解析 + 去重入库可能较慢，超时放宽）
/** importRecords：后端 POST /records/import；入参 formData */
export function importRecords(formData) {
  return request.post('/records/import', formData, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 300000
  })
}

/** createRecord：后端 POST /records；入参 data */
export function createRecord(data) {
  return request.post('/records', data)
}

// 导入预演：只解析 + 查重、不写库。入参与超时口径同 importRecords（大文件解析要时间）
/** previewRecords：后端 POST /records/import/preview；入参 formData */
export function previewRecords(formData) {
  return request.post('/records/import/preview', formData, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 300000
  })
}

// 仅重传失败行：把（可能已编辑的）失败行按导入同一套口径重新入库
/** importRows：后端 POST /records/import-rows；入参 rows */
export function importRows(rows) {
  return request.post('/records/import-rows', rows, { timeout: 120000 })
}

// F·7.2 原始病历只读查看
/** getRawRecord：后端 GET /records/raw/${recordId}；入参 recordId */
export function getRawRecord(recordId) {
  return request.get(`/records/raw/${recordId}`)
}

// F·7.3 修改：结构化数据，或 21 个原始字段里的任意几项（只认这两类键）
/** updateRecord：后端 PUT /records/${recordId}；入参 recordId, data */
export function updateRecord(recordId, data) {
  return request.put(`/records/${recordId}`, data)
}

/** deleteRecords：后端 DELETE /records；入参 ids */
export function deleteRecords(ids) {
  return request.delete('/records', { data: { ids } })
}

// 按筛选范围批量删除（条件全空后端拒绝，防误删全库）
/** deleteRecordsByFilter：后端 POST /records/delete-by-filter；入参 filters */
export function deleteRecordsByFilter(filters) {
  return request.post('/records/delete-by-filter', filters, { timeout: 200000 })
}

// F·7.4 多条件分页查询；config 透传 axios 配置（如 { signal } 供请求取消，见 usePagedList）
/** searchRecords：后端 POST /records/search；入参 data, config = {} */
export function searchRecords(data, config = {}) {
  return request.post('/records/search', data, config)
}

// 只取筛选范围内的总数（后端只 COUNT 不 SELECT；替换 pageSize=1，性能审查 P1-5）
/** countRecords：后端 POST /records/count；入参 data */
export function countRecords(data) {
  return request.post('/records/count', data)
}

// 人工复核提交（POST /records/{id}/review）：路径域属 /records/*，故从 review.js 移来。
// correctedData 可空（仅裁定，不改结构化数据）
/** submitReview：后端 POST /records/${recordId}/review；入参 recordId, data */
export function submitReview(recordId, data) {
  return request.post(`/records/${recordId}/review`, data)
}

// 人工复核「不通过」：原因选填，只置无效隔离并作废任务，不物理删除；comment 记原因、fingerprint 防并发覆盖
/** rejectReview：后端 POST /records/${recordId}/reject；入参 recordId, data */
export function rejectReview(recordId, data) {
  return request.post(`/records/${recordId}/reject`, data)
}

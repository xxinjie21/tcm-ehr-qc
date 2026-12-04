/**
 * api 层：DictionaryController 的前端调用封装。
 * 使用页面：术语词典 /dictionary、词典批量导入 /dictionary/import。
 * 约定：统一走 request 实例（token 由拦截器注入、错误由拦截器统一提示）；
 *       需要取消的请求接收 signal，需要静默失败的请求传 silent。
 */

import request from '@/utils/request'

// 术语词典 API
//
// 写词典只剩两条路，都在组长/管理员手里：
//   ① 批量导入（importDict）
//   ② 单条增删改（createTerm / updateTerm / deleteTerm）
// 组员只读。提案 / 合并 / 审核那一整套接口已随提案域一起删除，
// 本地个人词典（localStorage）也随之下线，草稿只能"迁移进归档"。
//
// ⚠️ 所有写接口都必须带 expectedVersion（整层乐观锁）：不带或过期返回
//    4091「词典已被他人修改，请刷新后重试」。单条写成功后返回新版本，
//    调用方拿它覆盖本地版本，就不用为了一个版本号再查一次列表。

/**
 * 批量导入（合并语义）。params: { type, target: 'org'|'base', orgId?, expectedVersion? }
 *
 * ⚠️ `type` 必须随请求发出（后端 @RequestParam 必填），只放文件进 FormData 不够。
 *
 * 兼容两种调用方式：
 *   新：importDict(formData, { type, target, expectedVersion })
 *   旧：importDict(formData, type, target)   ← 批量导入页历史调用，保留以免改动过多
 */
/** importDict：后端 POST /dictionary/import；入参 formData, params, target */
export function importDict(formData, params, target) {
  const p = typeof params === 'string'
    ? { type: params, ...(target ? { target } : {}) }
    : (params || {})
  return request.post('/dictionary/import', formData, {
    headers: { 'Content-Type': 'multipart/form-data' },
    params: p,
    timeout: 120000
  })
}

/** 词典分页查询 / 输入联想（不传 page 返回全部命中）。params 支持 keyword/page/size/scope/orgId */
/** getTerms：后端 GET /dictionary/terms；入参 params */
export function getTerms(params) {
  return request.get('/dictionary/terms', { params })
}

/** 上传词典文件 → 只解析成词条返回，不写任何后端数据（体检 + 预检） */
/** parseDictFile：后端 POST /dictionary/parse；入参 formData, type */
export function parseDictFile(formData, type) {
  return request.post('/dictionary/parse', formData, {
    headers: { 'Content-Type': 'multipart/form-data' },
    params: { type },
    timeout: 120000
  })
}

/** 导出某一层整份词表（组长/管理员）。params: { type, layer: 'org'|'base', scope?, orgId? } */
/** exportTerms：后端 GET /dictionary/terms/export；入参 params */
export function exportTerms(params) {
  return request.get('/dictionary/terms/export', { params })
}

/** 新增一条词条。data: { type, layer, orgId?, standardTerm, aliases[], expectedVersion } */
/** createTerm：后端 POST /dictionary/terms；入参 data */
export function createTerm(data) {
  return request.post('/dictionary/terms', data)
}

/**
 * 整层保存：把一份完整词表覆盖到目标层（一次归档 + 一次重建索引）。
 * data: { type, layer, orgId?, entries: [{standardTerm, aliases}], expectedVersion }
 *
 * 维护页「改一堆再保存」走这里；只改一条用 createTerm / updateTerm / deleteTerm。
 */
/** saveTerms：后端 POST /dictionary/terms/batch；入参 data */
export function saveTerms(data) {
  return request.post('/dictionary/terms/batch', data)
}

/** 修改词条：oldTerm 是库中现有的标准词（改名时 data.standardTerm 传新名） */
/** updateTerm：后端 PUT /dictionary/terms/${encodeURIComponent(oldTerm)}；入参 oldTerm, data */
export function updateTerm(oldTerm, data) {
  return request.put(`/dictionary/terms/${encodeURIComponent(oldTerm)}`, data)
}

/**
 * 删除整条词条（含全部别名）。只想删某个别名用 updateTerm 提交新的 aliases。
 * params: { type, layer, orgId?, expectedVersion }
 */
/** deleteTerm：后端 DELETE /dictionary/terms/${encodeURIComponent(standardTerm)}；入参 standardTerm, params */
export function deleteTerm(standardTerm, params) {
  return request.delete(`/dictionary/terms/${encodeURIComponent(standardTerm)}`, { params })
}

/** 归档版本列表（元信息永久保留；快照按来源分档限额） */
/** listArchives：后端 GET /dictionary/archives；入参 params */
export function listArchives(params) {
  return request.get('/dictionary/archives', { params })
}

/** 回滚到某归档版本（直接覆盖当前层，回滚前的状态会先被归档）。params: { type, layer?, orgId? } */
/** rollbackArchive：后端 POST /dictionary/archives/${versionNo}/rollback；入参 versionNo, params */
export function rollbackArchive(versionNo, params) {
  return request.post(`/dictionary/archives/${versionNo}/rollback`, null, { params })
}

/**
 * 本地草稿迁移进归档：只留快照，不覆盖当前层、不动版本。
 * data: { type, layer, orgId?, note?, entries: [{ standardTerm, aliases }] }
 */
/** archiveDraft：后端 POST /dictionary/archives/from-draft；入参 data */
export function archiveDraft(data) {
  return request.post('/dictionary/archives/from-draft', data)
}

/**
 * 从词典文件重置系统词典（仅管理员）：先归档当前基础层，再用 classpath:dictionaries/*.json 覆盖。
 * params: { type? } —— type 省略 = 全部 8 类
 */
/** resetBaseFromFile：后端 POST /dictionary/reset-from-file；入参 params */
export function resetBaseFromFile(params) {
  return request.post('/dictionary/reset-from-file', null, { params })
}

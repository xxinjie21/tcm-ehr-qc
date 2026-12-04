/**
 * api 层：OrgController 的前端调用封装。
 * 使用页面：我的课题组 /my-org、组织管理 /orgs。
 * 约定：统一走 request 实例（token 由拦截器注入、错误由拦截器统一提示）；
 *       需要取消的请求接收 signal，需要静默失败的请求传 silent。
 */

import request from '@/utils/request'

// ===== 组织 =====

// 我的组织：所有者 / 成员 / 未加入组织，统一从这里拿自己的状态
// silent：主框架进页顺手刷新（stores/user.js refreshOrg 是 catch{}，MyGroup 有自己的
// 失败空态），失败由页面降级，不弹全局红条
/** getMyOrg：后端 GET /my-org；入参 无 */
export function getMyOrg() {
  return request.get('/my-org', { silent: true })
}

// ---- 多组织（登录即可）----

// 当前用户所属的所有 active 组织（含「是否当前组织」标记），供右上角切换下拉
/** listMyOrgs：后端 GET /orgs/mine；入参 无 */
export function listMyOrgs() {
  return request.get('/orgs/mine')
}

// 切换到指定组织（服务层校验成员身份 + 组织 active）
/** switchOrg：后端 POST /orgs/${id}/switch；入参 id */
export function switchOrg(id) {
  return request.post(`/orgs/${id}/switch`)
}

// ---- 管理员 ----
/** listOrgs：后端 GET /orgs；入参 status */
export function listOrgs(status) {
  return request.get('/orgs', { params: { status } })
}
/** stopGroup：后端 POST /orgs/${id}/stop；入参 id */
export function stopGroup(id) {
  return request.post(`/orgs/${id}/stop`)
}
/** activateGroup：后端 POST /orgs/${id}/activate；入参 id */
export function activateGroup(id) {
  return request.post(`/orgs/${id}/activate`)
}
// ---- 所有者（本组织）----
/** listMembers：后端 GET /orgs/${orgId}/members；入参 orgId */
export function listMembers(orgId) {
  return request.get(`/orgs/${orgId}/members`)
}
// 管理员改派所有者前的候选人：管理员通常不在被治理组织里，走 members 必然 403
/** listMemberCandidates：后端 GET /orgs/${orgId}/member-candidates；入参 orgId */
export function listMemberCandidates(orgId) {
  return request.get(`/orgs/${orgId}/member-candidates`)
}
/** addMember：后端 POST /orgs/${orgId}/members；入参 orgId, userId */
export function addMember(orgId, userId) {
  return request.post(`/orgs/${orgId}/members`, { userId })
}
/** removeMember：后端 DELETE /orgs/${orgId}/members/${userId}；入参 orgId, userId */
export function removeMember(orgId, userId) {
  return request.delete(`/orgs/${orgId}/members/${userId}`)
}
/** transferOwner：后端 PUT /orgs/${orgId}/members/${newOwnerUserId}/transfer-owner；入参 orgId, newOwnerUserId */
export function transferOwner(orgId, newOwnerUserId) {
  return request.put(`/orgs/${orgId}/members/${newOwnerUserId}/transfer-owner`, { newOwnerUserId })
}
/** leaveGroup：后端 POST /orgs/${orgId}/leave；入参 orgId */
export function leaveGroup(orgId) {
  return request.post(`/orgs/${orgId}/leave`)
}

// ---- 批次 6：自助创建 / 成员搜索 / 授权开关 / 归档 / 改派 ----

// 自助创建组织：创建者自动成为所有者，无审核
/** createOrg：后端 POST /orgs；入参 body */
export function createOrg(body) {
  return request.post('/orgs', body)
}

// 按用户名搜索可拉入的人（后端只回 id 与 username，关键词至少 2 字符）
/** searchUsers：后端 GET /orgs/users；入参 keyword */
export function searchUsers(keyword) {
  return request.get('/orgs/users', { params: { keyword } })
}

// 归档组织（仅管理员，前提成员数为 0）
/** archiveOrg：后端 POST /orgs/${id}/archive；入参 id, reason */
export function archiveOrg(id, reason) {
  return request.post(`/orgs/${id}/archive`, { reason })
}

// 改派所有者（仅管理员，owner 账号丢失时的兜底）
/** reassignOwner：后端 POST /orgs/${id}/reassign-owner；入参 id, newOwnerUserId */
export function reassignOwner(id, newOwnerUserId) {
  return request.post(`/orgs/${id}/reassign-owner`, { newOwnerUserId })
}

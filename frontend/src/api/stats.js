/**
 * api 层：StatsController 的前端调用封装。
 * 使用页面：首页看板 /dashboard、范围筛选条科室下拉。
 * 约定：统一走 request 实例（token 由拦截器注入、错误由拦截器统一提示）；
 *       需要取消的请求接收 signal，需要静默失败的请求传 silent。
 */

import request from '@/utils/request'

// 首页指标卡。params 可传 { department, start, end }：3 张卡（总数/合格率/无效）随筛选收窄，
// 不传即全量口径（顶栏铃铛等无参调用不受影响）。待复核数恒为全量。
/** getOverview：后端 GET /stats/overview；入参 params */
export function getOverview(params) {
  return request.get('/stats/overview', { params })
}

// 科室动态选项
// silent：useDepartments 失败后回退 []（下拉变空但不阻断手输），
// 属于后台取数，失败只在页面内降级，不弹全局红条
/** getDepartments：后端 GET /stats/departments；入参 无 */
export function getDepartments() {
  return request.get('/stats/departments', { silent: true })
}

// 看板扩展：趋势 / 科室合格率 / 评分分布 / 词典规模
/** getExtraStats：后端 GET /stats/extra；入参 params */
export function getExtraStats(params) {
  return request.get('/stats/extra', { params })
}

// 标准化质量报告（批次 24）：甲类=标准符合度（目标口径），乙类=数据集覆盖度（仅下限验证）
// params 可传 { department, start, end, importStart, importEnd }：
// 接诊时间（start/end）与导入时间（importStart/importEnd）是两个独立维度，
// 各自两端齐全才生效，可同时生效取交集；页面默认 importStart=importEnd=今天（不分科室）。
// 甲类（词典质量）字典全域、不随范围收窄；乙类随 department/时间收窄。
/** getStandardizationReport：后端 GET /stats/standardization-report；入参 params */
export function getStandardizationReport(params) {
  return request.get('/stats/standardization-report', { params })
}


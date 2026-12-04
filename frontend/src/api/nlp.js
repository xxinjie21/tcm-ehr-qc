/**
 * api 层：NlpController 的前端调用封装。
 * 使用页面：结构化解析 /nlp-extract。
 * 约定：统一走 request 实例（token 由拦截器注入、错误由拦截器统一提示）；
 *       需要取消的请求接收 signal，需要静默失败的请求传 silent。
 */

import request from '@/utils/request'
import { pollAsyncTask } from '@/utils/asyncPoll'

// 单条抽取（异步，AI-18）：提交拿任务号，再轮询结果。
// 同步接口会把请求线程占住最长 30 秒（Python 转发 + ES 归一），异步后请求线程只做提交与查询。
/** submitNlpExtractAsync：后端 POST /nlp/extract/async；入参 data */
export function submitNlpExtractAsync(data) {
  return request.post('/nlp/extract/async', data)
}

/** 查单条抽取结果：state = RUNNING | DONE | FAILED */
/** getNlpExtractResult：后端 GET /nlp/extract/async/${taskId}；入参 taskId */
export function getNlpExtractResult(taskId) {
  return request.get(`/nlp/extract/async/${taskId}`)
}

/**
 * 异步跑一次单条抽取并等结果。
 *
 * @param {{text: string}} data
 * @returns {Promise<object>} NlpExtractVO（结构与同步接口一致）
 */
/** runNlpExtractAsync：本地封装或文件流处理，入参 data */
export async function runNlpExtractAsync(data) {
  const submitted = await submitNlpExtractAsync(data)
  const taskId = submitted?.data?.taskId
  if (!taskId) {
    throw new Error('提交失败：未拿到任务号')
  }
  // 与后端 AsyncTaskRegistry 的 120s 超时对齐并留余量，保证能读到后端判定的失败原因
  return pollAsyncTask(() => getNlpExtractResult(taskId), {
    timeoutMs: 150000,
    timeoutMessage: '抽取超时，请重试',
    failureMessage: '抽取失败，请重试',
  })
}

// 批量解析：提交后台任务（仅管理员）
/** submitNlpBatch：后端 POST /nlp/extract/batch；入参 data */
export function submitNlpBatch(data) {
  return request.post('/nlp/extract/batch', data, { timeout: 60000 })
}

// 批量归一：不调 NLP，只对已有结构化数据重跑 ES 归一（补词典后让新词生效）
/** submitNlpNormalizeBatch：后端 POST /nlp/extract/batch/normalize-only；入参 data */
export function submitNlpNormalizeBatch(data) {
  return request.post('/nlp/extract/batch/normalize-only', data, { timeout: 60000 })
}

// 批量任务进度
/** getNlpBatchProgress：后端 GET /nlp/extract/batch/${id}；入参 id */
export function getNlpBatchProgress(id) {
  return request.get(`/nlp/extract/batch/${id}`)
}

// 仅重试失败的记录：按原任务模式重跑失败那批病历
/** retryNlpBatchFailed：后端 POST /nlp/extract/batch/${id}/retry-failed；入参 id */
export function retryNlpBatchFailed(id) {
  return request.post(`/nlp/extract/batch/${id}/retry-failed`)
}

// 取消批量任务
/** cancelNlpBatch：后端 POST /nlp/extract/batch/${id}/cancel；入参 id */
export function cancelNlpBatch(id) {
  return request.post(`/nlp/extract/batch/${id}/cancel`)
}

// 抽取服务健康探测：只问「开没开、在不在、模型有没有加载」，不发抽取请求。
// 探测在后端不会失败（最坏回一份「连不上」）；超时给短一点，别让首屏被它拖住。
//
// silent 判据（I3）：这是后台探测，失败只走页面内降级提示，不弹全局红条
// （后端未部署 NLP 时 /nlp/health 是 404，打开页面就弹「接口不存在」纯属噪音）；
// 但用户主动点「重新探测」必须保留提示。useNlpStatus.probeNlp 是同一入口、
// 调用方不带参数，两种路径的区分只能落在这里，依据两条既成事实：
//   ① NlpExtract 的「重新探测」按钮是 v-if="probeHint"（即成功载荷里的 unavailableReason）
//      渲染的 —— 没成功探到过就不渲染按钮，所以「还没成功过」= 此刻只可能是后台探测；
//   ② probeNlp()（force=false）命中 useNlpStatus 的缓存直接返回、不发请求 ——
//      成功过之后唯一还会发出的健康请求就是 force 手动重探。
// 故：silent = 还没成功探到过。失败不复位开关：status 仍是旧结论、后台不会再发，
// 手动重探下次依旧要有提示。
let healthOk = false

/** getNlpHealth：后端 GET /nlp/health；入参 无 */
export function getNlpHealth() {
  const p = request.get('/nlp/health', { timeout: 5000, silent: !healthOk })
  // 只认「探到有效载荷」（与 useNlpStatus 判空口径一致：data 非空才缓存结论）
  // 这里刻意吞掉异常：它只是「缓存探活结论」的旁路，调用方拿到的仍是同一个 p（可自行 catch 并提示）；
  // 若在此处再抛一次，同一个 promise 会变成 unhandled rejection。
  p.then((res) => { healthOk = !!(res && res.data) }).catch(() => {})
  return p
}

// 批量任务列表（最近 50 条）
/** listNlpBatch：后端 GET /nlp/extract/batch；入参 无 */
export function listNlpBatch() {
  return request.get('/nlp/extract/batch')
}

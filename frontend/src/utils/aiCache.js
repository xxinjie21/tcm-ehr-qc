/**
 * AI 结果的会话级缓存（2026-11-17）
 *
 * 解决的问题（用户反馈）：
 *   ① 人工复核页「进入复核就自动跑 AI 预检建议」—— 复核员只是翻一眼也要烧一次模型调用；
 *   ② 病历详情里「AI 质控解读 + 叙述」关掉再打开就得重新点、重新生成，同样的病历反复计费。
 *
 * 策略：
 *   - 以 kind + recordId 为键，存**回复本体**（与 runAiAsync 返回值同结构），命中即原样返回；
 *   - 用 sessionStorage 而不是 localStorage：AI 结论与病历正文强绑定，长期留在共享电脑上
 *     有泄露风险（api/ai.js 里「任务号不持久化」也是这个理由）。sessionStorage 刷新仍在、
 *     关闭标签页即清空 —— 正好覆盖「反复进出页面」这个真正浪费的场景；
 *   - TTL 6 小时：跨班次不再复用，避免拿上午的解读去解释下午已修正过的病历。
 *
 * 存储异常（隐私模式、配额满）一律静默降级为「不缓存」，不影响主流程。
 */
const PREFIX = 'tcm-ai:'
const TTL_MS = 6 * 60 * 60 * 1000

function keyOf(kind, id) {
  return `${PREFIX}${kind}:${id}`
}

function safeStorage() {
  try {
    return window.sessionStorage
  } catch {
    return null
  }
}

/**
 * 读缓存。
 * @param {string} kind interpret | review | termsuggest
 * @param {string} id 病历 ID
 * @returns {object|null} 命中返回回复本体，未命中 / 过期 / 存储不可用返回 null
 */
export function getAiCache(kind, id) {
  if (!kind || !id) return null
  const s = safeStorage()
  if (!s) return null
  try {
    const raw = s.getItem(keyOf(kind, id))
    if (!raw) return null
    const rec = JSON.parse(raw)
    if (!rec || !rec.data) return null
    if (Date.now() - Number(rec.at || 0) > TTL_MS) {
      s.removeItem(keyOf(kind, id))
      return null
    }
    return rec.data
  } catch {
    return null
  }
}

/**
 * 写缓存。写入的是完整回复，供下次直接展示；不做大小裁剪 —— 单条解读约几 KB，
 * sessionStorage 单域 5MB 量级，几百条内无压力。
 */
export function setAiCache(kind, id, data) {
  if (!kind || !id || !data) return
  const s = safeStorage()
  if (!s) return
  try {
    s.setItem(keyOf(kind, id), JSON.stringify({ at: Date.now(), data }))
  } catch {
    // 配额满：放弃缓存，不影响这次展示
  }
}

/** 丢弃某条缓存（病历被重新结构化后，旧解读已失效时用） */
export function dropAiCache(kind, id) {
  if (!kind || !id) return
  const s = safeStorage()
  if (!s) return
  try {
    s.removeItem(keyOf(kind, id))
  } catch {
    // 忽略
  }
}

/** 缓存时间戳（毫秒）；未命中返回 0，供界面标注「这份结论是什么时候生成的」 */
export function aiCachedAt(kind, id) {
  if (!kind || !id) return 0
  const s = safeStorage()
  if (!s) return 0
  try {
    const raw = s.getItem(keyOf(kind, id))
    if (!raw) return 0
    const rec = JSON.parse(raw)
    return Number(rec?.at || 0)
  } catch {
    return 0
  }
}

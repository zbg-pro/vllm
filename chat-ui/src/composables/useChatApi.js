/**
 * Chat API composable — 非流式请求 + 健康检查
 *
 * 职责：封装与后端的 HTTP 交互（不含 SSE）
 * - 健康检查
 * - 非流式降级请求
 * - SSE 参数构造
 */
import { ref } from 'vue'

const API_BASE = '/api/v1'
const API_DIRECT = 'http://localhost:8090/api/v1'

export function useChatApi() {
  const backendOnline = ref(false)

  /** 健康检查 */
  async function checkHealth() {
    try {
      const r = await fetch(`${API_BASE}/health`)
      backendOnline.value = r.ok
    } catch {
      backendOnline.value = false
    }
  }

  /** 删除会话 */
  async function deleteSession(sessionId) {
    try {
      await fetch(`${API_BASE}/session/${sessionId}`, { method: 'DELETE' })
    } catch { /* 忽略 */ }
  }

  /**
   * 构造 SSE 请求参数
   * @param {Object} options
   * @param {string} options.message - 用户消息内容
   * @param {string} options.sessionId - 会话ID
   * @param {string} options.provider - AI 提供商
   * @param {string} options.model - 模型名
   * @param {string} options.systemPrompt - 系统提示词
   * @returns {URLSearchParams}
   */
  function buildSSEParams({ message, sessionId, provider, model, systemPrompt, thinkingEnabled }) {
    const params = new URLSearchParams()
    if (message) params.set('message', message)
    if (provider) params.set('provider', provider)
    if (model) params.set('model', model)
    if (systemPrompt) params.set('systemPrompt', systemPrompt)
    // thinkingEnabled: true 时传给后端开启思考模式
    if (thinkingEnabled) params.set('thinkingEnabled', 'true')
    if (sessionId && sessionId !== 'default') params.set('sessionId', sessionId)
    return params
  }

  /**
   * 非流式降级请求
   * @param {Object} options
   * @param {Array} options.messages - 消息历史
   * @param {string} options.sessionId
   * @param {string} options.provider
   * @param {string} options.model
   * @param {string} options.systemPrompt
   * @returns {Promise<{content?: string, sessionId?: string, error?: Object}>}
   */
  async function requestNonStream({ messages, sessionId, provider, model, systemPrompt, thinkingEnabled }) {
    const body = {
      messages,
      sessionId,
      stream: false,
      temperature: 0.7,
    }
    if (provider) body.provider = provider
    if (model) body.model = model
    if (systemPrompt) body.systemPrompt = systemPrompt
    if (thinkingEnabled) body.thinkingEnabled = true

    const resp = await fetch(`${API_DIRECT}/chat`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    })

    if (!resp.ok) throw new Error(`HTTP ${resp.status}`)
    return await resp.json()
  }

  /**
   * 获取模板列表
   * @returns {Promise<Array>}
   */
  async function fetchTemplates() {
    const resp = await fetch(`${API_BASE}/templates`)
    if (!resp.ok) throw new Error(`HTTP ${resp.status}`)
    return await resp.json()
  }

  /**
   * 渲染模板（替换变量），返回完整 systemPrompt
   * @param {string} templateId - 模板 ID
   * @param {Object} variables - 变量值映射
   * @returns {Promise<{prompt: string}>}
   */
  async function renderTemplate(templateId, variables = {}) {
    const resp = await fetch(`${API_BASE}/templates/${templateId}/render`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(variables),
    })
    if (!resp.ok) throw new Error(`HTTP ${resp.status}`)
    return await resp.json()
  }

  return { backendOnline, checkHealth, deleteSession, buildSSEParams, requestNonStream, fetchTemplates, renderTemplate }
}
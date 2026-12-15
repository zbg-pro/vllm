import { defineStore } from 'pinia'
import { ref, computed, watch, toRaw } from 'vue'
import { useSSE } from '../composables/useSSE'
import { useChatApi } from '../composables/useChatApi'

const STORAGE_KEY = 'vllm-chat-state'

/** 从 localStorage 恢复状态 */
function loadState() {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    if (!raw) return null
    return JSON.parse(raw)
  } catch { return null }
}

function deepClone(obj) {
  return JSON.parse(JSON.stringify(obj))
}

/** 保存状态到 localStorage */
function saveState(state) {
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(state))
  } catch (e) {
    console.warn('[chat] localStorage save failed:', e)
  }
}

export const useChatStore = defineStore('chat', () => {
  // ===== Composable 委托 =====
  const sse = useSSE()
  const api = useChatApi()

  // ===== 从 localStorage 恢复 =====
  const saved = loadState()

  // ===== 会话状态 =====
  const sessions = ref(saved?.sessions || [{ id: 'default', title: '新对话', messages: [] }])
  const currentSessionId = ref(saved?.currentSessionId || 'default')
  const currentSession = computed(() =>
    sessions.value.find(s => s.id === currentSessionId.value)
  )
  const messages = computed(() => currentSession.value?.messages || [])

  // ===== 提供商状态 =====
  const provider = ref(saved?.provider || 'qwen')
  const model = ref(saved?.model || '')
  const systemPrompt = ref(saved?.systemPrompt || '')
  const thinkingEnabled = ref(saved?.thinkingEnabled || false)
  const templateId = ref(saved?.templateId || '')
  const templates = ref([])
  const templatesLoaded = ref(false)

  // ===== UI 状态（不持久化） =====
  const isStreaming = computed(() => sse.isConnected.value)
  const showSidebar = ref(true)
  const lastError = ref('')
  const backendOnline = computed(() => api.backendOnline.value)

  // ===== 持久化：每次状态变化自动保存 =====
  function persist() {
    saveState({
      sessions: deepClone(toRaw(sessions.value)),
      currentSessionId: currentSessionId.value,
      provider: provider.value,
      model: model.value,
      systemPrompt: systemPrompt.value,
      thinkingEnabled: thinkingEnabled.value,
      templateId: templateId.value,
    })
  }

  // watch 状态变化 → 自动持久化到 localStorage
  watch([sessions, currentSessionId, provider, model, systemPrompt, thinkingEnabled, templateId], persist, { deep: true })

  // ===== 健康检查 =====
  function checkBackend() {
    return api.checkHealth()
  }

  // ===== 会话操作 =====
  function newChat() {
    const id = 'sess_' + Date.now()
    sessions.value.unshift({ id, title: '新对话', messages: [] })
    currentSessionId.value = id
    showSidebar.value = false
  }

  function switchSession(id) {
    currentSessionId.value = id
    showSidebar.value = false
  }

  async function deleteSession(id) {
    if (sessions.value.length <= 1) return
    sessions.value = sessions.value.filter(s => s.id !== id)
    if (currentSessionId.value === id) currentSessionId.value = sessions.value[0].id
    await api.deleteSession(id)
  }

  // ===== 发送消息 =====
  async function send(text) {
    if (!text || isStreaming.value) return

    lastError.value = ''
    const session = currentSession.value
    session.messages.push({ role: 'user', content: text, time: nowTime() })
    if (session.title === '新对话') {
      session.title = text.slice(0, 20) + (text.length > 20 ? '...' : '')
    }

    const aiIdx = session.messages.length
    session.messages.push({ role: 'assistant', content: '', time: '' })

    const userMessage = session.messages
      .filter(m => m.role === 'user' && m.content)
      .map(m => m.content)
      .pop() || ''

    const params = api.buildSSEParams({
      message: userMessage,
      sessionId: currentSessionId.value,
      provider: provider.value,
      model: model.value,
      systemPrompt: systemPrompt.value,
      thinkingEnabled: thinkingEnabled.value,
    })

    try {
      await sse.connect({
        url: '/chat/sse',
        params,
        onContent: (content) => { session.messages[aiIdx].content += content },
        onSessionId: (newId) => updateSessionId(newId),
        onError: (error) => {
          session.messages[aiIdx].content += `\n\n❌ ${error.message || JSON.stringify(error)}`
          persist()
        },
        onFinish: () => {
          session.messages[aiIdx].time = nowTime()
          persist()
        },
        onFallback: () => fallbackNonStream(aiIdx),
      })
    } catch (err) {
      console.error('[chat] Error:', err)
      const aiMsg = session.messages[aiIdx]
      if (aiMsg && !aiMsg.content) aiMsg.content = `❌ 请求失败: ${err.message}`
      lastError.value = err.message
      persist()
    }
  }

  /** 主动停止流式 */
  function stopStream() {
    sse.disconnect()
  }

  /** 删除单条消息：本地删除后重置该会话的后端记忆，避免模型仍记得已删内容 */
  async function deleteMessage(idx) {
    if (isStreaming.value) return
    const session = currentSession.value
    if (!session || idx < 0 || idx >= session.messages.length) return
    session.messages.splice(idx, 1)
    persist()
    const sid = currentSessionId.value
    if (sid) {
      try {
        await api.deleteSession(sid)
      } catch (e) {
        console.warn('[chat] reset session memory failed:', e)
      }
    }
  }

  /** 消息时间：月-日 时:分 */
  function nowTime() {
    const d = new Date()
    const pad = (n) => String(n).padStart(2, '0')
    return `${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
  }

  // ===== 非流式降级 =====
  async function fallbackNonStream(aiIdx) {
    const session = currentSession.value
    const sessionMessages = session.messages
      .slice(0, -1)                    // 先去掉最后的空 AI 占位
      .filter(m => m.content)          // 再过滤无内容的消息
      .map(m => ({ role: m.role, content: m.content }))

    const data = await api.requestNonStream({
      messages: sessionMessages,
      sessionId: currentSessionId.value,
      provider: provider.value,
      model: model.value,
      systemPrompt: systemPrompt.value,
      thinkingEnabled: thinkingEnabled.value,
    })

    if (data.error) {
      session.messages[aiIdx].content = `❌ ${data.error.message || JSON.stringify(data.error)}`
    } else if (data.content) {
      session.messages[aiIdx].content = data.content
    }
    if (data.sessionId) updateSessionId(data.sessionId)
    persist()
  }

  // ===== 更新 sessionId =====
  function updateSessionId(newId) {
    if (currentSessionId.value === newId) return
    const oldId = currentSessionId.value
    currentSessionId.value = newId
    const s = sessions.value.find(s => s.id === oldId)
    if (s) s.id = newId
  }

  // ===== 模板操作 =====
  async function loadTemplates() {
    if (templatesLoaded.value) return
    try {
      templates.value = await api.fetchTemplates()
      templatesLoaded.value = true
    } catch (e) {
      console.warn('[chat] Failed to load templates:', e)
    }
  }

  /**
   * 选择模板：自动渲染并填入 systemPrompt
   * 如果模板有变量，先设置 systemPrompt 为模板原文（用户可手动改）
   * 无变量的模板直接渲染为完整 prompt
   */
  async function selectTemplate(id) {
    if (!id) {
      templateId.value = ''
      systemPrompt.value = ''
      return
    }
    const t = templates.value.find(t => t.id === id)
    if (!t) return

    templateId.value = id
    if (t.variables && t.variables.length > 0) {
      // 有变量：展示模板原文，让用户自行替换 ${var}
      systemPrompt.value = t.template
    } else {
      // 无变量：直接使用模板内容
      systemPrompt.value = t.template
    }
  }

  // ===== 清除错误 =====
  function clearError() {
    lastError.value = ''
  }

  return {
    // state
    sessions, currentSessionId, currentSession, messages,
    provider, model, systemPrompt, thinkingEnabled, templateId, templates, templatesLoaded,
    isStreaming, showSidebar, lastError, backendOnline,
    // actions
    checkBackend, newChat, switchSession, deleteSession, deleteMessage,
    send, stopStream, clearError,
    loadTemplates, selectTemplate,
  }
})
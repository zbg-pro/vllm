import { defineStore } from 'pinia'
import { ref, computed, watch, toRaw } from 'vue'
import { usePostSSE } from '../composables/usePostSSE'
import { useChatStore } from './chat'

const STORAGE_KEY = 'vllm-rag-chat-state'

const EMBEDDING_UNSUPPORTED_PROVIDERS = ['opencode']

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

function saveState(state) {
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(state))
  } catch (e) {
    console.warn('[ragChat] localStorage save failed:', e)
  }
}

/**
 * SSE 解析（Agent 流式模式复用）
 * Agent SSE 事件格式：event:thinking/tool_call/tool_result/content/done
 */
function parseAgentSSE(text) {
  const events = []
  const lines = text.split('\n')
  let currentEvent = null
  let dataLines = []
  for (const line of lines) {
    if (line.startsWith('event:')) {
      if (currentEvent && dataLines.length) {
        try { events.push({ event: currentEvent, data: JSON.parse(dataLines.join('\n')) }) } catch {}
      }
      currentEvent = line.substring(6).trim()
      dataLines = []
    } else if (line.startsWith('data:')) {
      dataLines.push(line.substring(5).trim())
    } else if (line.trim() === '' && currentEvent) {
      if (dataLines.length) {
        try { events.push({ event: currentEvent, data: JSON.parse(dataLines.join('\n')) }) } catch {}
      }
      currentEvent = null
      dataLines = []
    }
  }
  if (currentEvent && dataLines.length) {
    try { events.push({ event: currentEvent, data: JSON.parse(dataLines.join('\n')) }) } catch {}
  }
  return events
}

export const useRagChatStore = defineStore('ragChat', () => {
  const postSSE = usePostSSE()
  const chatStore = useChatStore()

  function now() {
    const d = new Date()
    const pad = (n) => String(n).padStart(2, '0')
    return `${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
  }

  /** 删除单条消息：RAG 每次全量传历史，删本地即真删 */
  function deleteMessage(idx) {
    if (isStreaming.value) return
    const s = currentSession.value
    if (!s || idx < 0 || idx >= s.messages.length) return
    s.messages.splice(idx, 1)
    persist()
  }

  const saved = loadState()

  const sessions = ref(saved?.sessions || [{ id: 'rag_default', title: 'RAG 新对话', messages: [] }])
  const currentSessionId = ref(saved?.currentSessionId || 'rag_default')
  const knowledgeBase = ref(saved?.knowledgeBase || '')
  const topK = ref(saved?.topK ?? 5)
  const embeddingProvider = ref(saved?.embeddingProvider || '')
  const embeddingModel = ref(saved?.embeddingModel || '')
  const retrievalStrategy = ref(saved?.retrievalStrategy || 'hybrid')
  const chatMode = ref(saved?.chatMode || 'basic')
  const graphRagEnabled = ref(saved?.graphRagEnabled ?? true)

  const currentSession = computed(() =>
    sessions.value.find(s => s.id === currentSessionId.value)
  )
  const currentMessages = computed(() => currentSession.value?.messages || [])

  const isStreaming = ref(false)

  function persist() {
    saveState({
      sessions: deepClone(toRaw(sessions.value)),
      currentSessionId: currentSessionId.value,
      knowledgeBase: knowledgeBase.value,
      topK: topK.value,
      embeddingProvider: embeddingProvider.value,
      embeddingModel: embeddingModel.value,
      retrievalStrategy: retrievalStrategy.value,
      chatMode: chatMode.value,
      graphRagEnabled: graphRagEnabled.value,
    })
  }

  watch([sessions, currentSessionId, knowledgeBase, topK, embeddingProvider, embeddingModel, retrievalStrategy, chatMode, graphRagEnabled], persist, { deep: true })

  function newSession() {
    const id = 'rag_' + Date.now()
    sessions.value.unshift({ id, title: 'RAG 新对话', messages: [] })
    currentSessionId.value = id
  }

  function deleteSession(id) {
    if (sessions.value.length <= 1) return
    sessions.value = sessions.value.filter(s => s.id !== id)
    if (currentSessionId.value === id) currentSessionId.value = sessions.value[0].id
  }

  function switchSession(id) {
    currentSessionId.value = id
  }

  async function sendMessage(text) {
    if (!text || isStreaming.value || !knowledgeBase.value) return

    const session = currentSession.value
    session.messages.push({ role: 'user', content: text, time: now() })
    if (session.title === 'RAG 新对话') {
      session.title = text.slice(0, 20) + (text.length > 20 ? '...' : '')
    }

    const aiIdx = session.messages.length
    session.messages.push({ role: 'assistant', content: '', reasoning: '', references: [], time: now() })

    isStreaming.value = true

    const body = {
      chatRequest: {
        provider: chatStore.provider || 'qwen',
        model: chatStore.model || undefined,
        // 保留完整对话历史（user/assistant 交替）。
        // 注意：第 89 行已 push 一个空的 assistant 占位（content=''），
        // 这里 filter m.content 会自动把它剔除，最后一条即为当前用户问题。
        // 这样 LLM 能看到此前问答已完成的上下文，仅针对最新一条 user 作答，
        // 避免把历史问题当作新问题重复回答。
        messages: session.messages
          .filter(m => m.content && (m.role === 'user' || m.role === 'assistant'))
          .map(m => ({ role: m.role, content: m.content })),
        systemPrompt: chatStore.systemPrompt || undefined,
        stream: true,
      },
      knowledgeBase: knowledgeBase.value,
      topK: topK.value,
      minSimilarity: 0.3,
      stream: true,
      embeddingProvider: embeddingProvider.value || undefined,
      embeddingModel: embeddingModel.value || undefined,
      retrievalStrategy: retrievalStrategy.value,
      graphRagEnabled: graphRagEnabled.value,
    }

    try {
      await postSSE.connect({
        url: '/chat/rag/stream',
        body,
        onMessage: (chunk) => {
          // 流式开始时后端先发一条来源清单：编号与回答里的 [参考资料 n] 对应
          if (chunk.references?.length) {
            session.messages[aiIdx].references = chunk.references
          }
          if (chunk.reasoning) {
            session.messages[aiIdx].reasoning += chunk.reasoning
          }
          if (chunk.content) {
            session.messages[aiIdx].content += chunk.content
          }
        },
        onFinish: () => {
          isStreaming.value = false
          persist()
        },
        onError: (error) => {
          session.messages[aiIdx].content += `\n\n❌ ${error.message || JSON.stringify(error)}`
          isStreaming.value = false
          persist()
        },
      })
    } catch (err) {
      console.error('[RAG] Error:', err)
      const aiMsg = session.messages[aiIdx]
      if (aiMsg && !aiMsg.content) aiMsg.content = `❌ 请求失败: ${err.message}`
      isStreaming.value = false
      persist()
    }
  }

  /**
   * Agentic RAG 模式：通过 /chat/rag/agent/stream 走固定编排路径
   * Java 代码编排：检索 → 改写 → 重检 → 降级，保证执行可靠性
   * SSE 事件：step（编排进度）、message（LLM 流式块）、done、error
   */
  async function sendAgentMessage(text) {
    if (!text || isStreaming.value || !knowledgeBase.value) return

    const session = currentSession.value
    session.messages.push({ role: 'user', content: text, time: now() })
    if (session.title === 'RAG 新对话') {
      session.title = text.slice(0, 20) + (text.length > 20 ? '...' : '')
    }

    const aiIdx = session.messages.length
    session.messages.push({ role: 'assistant', content: '', reasoning: '', toolSteps: [], time: now() })

    isStreaming.value = true

    const body = {
      chatRequest: {
        provider: chatStore.provider || 'ollama',
        model: chatStore.model || undefined,
        messages: session.messages
          .filter(m => m.content && (m.role === 'user' || m.role === 'assistant'))
          .map(m => ({ role: m.role, content: m.content })),
        systemPrompt: chatStore.systemPrompt || undefined,
        stream: true,
      },
      knowledgeBase: knowledgeBase.value,
      topK: topK.value,
      minSimilarity: 0.3,
      stream: true,
      embeddingProvider: embeddingProvider.value || undefined,
      embeddingModel: embeddingModel.value || undefined,
      retrievalStrategy: retrievalStrategy.value,
      graphRagEnabled: graphRagEnabled.value,
    }

    try {
      const resp = await fetch('/api/v1/chat/rag/agent/stream', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'Accept': 'text/event-stream' },
        body: JSON.stringify(body),
      })

      const reader = resp.body.getReader()
      const decoder = new TextDecoder()
      let buffer = ''
      const toolSteps = []

      while (true) {
        const { done, value } = await reader.read()
        if (done) break

        buffer += decoder.decode(value, { stream: true })
        const lines = buffer.split('\n')
        buffer = lines.pop()

        let currentEvent = 'message'
        for (const line of lines) {
          if (line.startsWith('event:')) {
            currentEvent = line.substring(6).trim()
          } else if (line.startsWith('data:')) {
            const dataStr = line.substring(5).trim()
            if (!dataStr) continue
            try {
              const data = JSON.parse(dataStr)

              if (currentEvent === 'step') {
                toolSteps.push({
                  phase: data.phase,
                  round: data.round,
                  query: data.query || '',
                  maxSimilarity: data.maxSimilarity,
                  resultCount: data.resultCount,
                })
                session.messages[aiIdx].toolSteps = [...toolSteps]
              } else if (currentEvent === 'message') {
                if (data.reasoning) {
                  session.messages[aiIdx].reasoning += data.reasoning
                }
                if (data.content) {
                  session.messages[aiIdx].content += data.content
                }
              } else if (currentEvent === 'error') {
                session.messages[aiIdx].content += `\n\n❌ ${data.error || '编排异常'}`
              }
            } catch {}
          }
        }
      }
    } catch (err) {
      console.error('[Agentic RAG] Error:', err)
      const aiMsg = session.messages[aiIdx]
      if (aiMsg && !aiMsg.content) aiMsg.content = `❌ 请求失败: ${err.message}`
    } finally {
      isStreaming.value = false
      persist()
    }
  }

  return {
    sessions, currentSessionId, currentSession, currentMessages,
    knowledgeBase, topK, embeddingProvider, embeddingModel, retrievalStrategy,
    chatMode, graphRagEnabled, isStreaming,
    newSession, deleteSession, switchSession, sendMessage, sendAgentMessage, deleteMessage,
  }
})

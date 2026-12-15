/**
 * POST SSE composable — 基于 fetch + ReadableStream 的流式连接
 *
 * 与 useSSE.js (EventSource GET) 的区别：
 * - EventSource 只支持 GET，无法发送 JSON body
 * - RAG 聊天端点 /chat/rag/stream 是 POST，需要传 body
 * - 用 fetch + ReadableStream 读取 SSE 流
 *
 * @example
 *   const sse = usePostSSE()
 *   await sse.connect({
 *     url: '/chat/rag/stream',
 *     body: { chatRequest: {...}, knowledgeBase: 'trading-rules' },
 *     onMessage: (chunk) => { ... },
 *     onFinish: () => { ... },
 *     onError: (err) => { ... },
 *   })
 */
import { ref } from 'vue'

const API_DIRECT = 'http://localhost:8090/api/v1'
const SSE_TIMEOUT = 120000 // RAG 比普通聊天慢（多一次 embedding 检索）

export function usePostSSE() {
  const isConnected = ref(false)
  let abortController = null
  let timeoutTimer = null

  /**
   * 建立 POST SSE 连接
   *
   * @param {Object} options
   * @param {string} options.url - 请求路径（如 '/chat/rag/stream'）
   * @param {Object} options.body - 请求体 JSON
   * @param {Function} options.onMessage - 收到消息回调 (chunk: ChatResponse)
   * @param {Function} options.onFinish - 流结束回调
   * @param {Function} options.onError - 错误回调 (error)
   */
  function connect({ url, body, onMessage, onFinish, onError }) {
    return new Promise((resolve, reject) => {
      abortController = new AbortController()
      isConnected.value = true

      const fullUrl = `${API_DIRECT}${url}`
      console.log('[PostSSE] connecting to:', fullUrl, body)

      // 超时保护
      timeoutTimer = setTimeout(() => {
        console.warn('[PostSSE] timeout, aborting')
        abortController.abort()
        cleanup()
        onError?.({ message: '请求超时' })
        resolve()
      }, SSE_TIMEOUT)

      fetch(fullUrl, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Accept': 'text/event-stream',
        },
        body: JSON.stringify(body),
        signal: abortController.signal,
      })
        .then(async (response) => {
          if (!response.ok) {
            const errText = await response.text().catch(() => '')
            let errMsg = `HTTP ${response.status}`
            try {
              const errJson = JSON.parse(errText)
              errMsg = errJson.message || errMsg
            } catch {}
            cleanup()
            onError?.({ message: errMsg })
            resolve()
            return
          }

          const reader = response.body.getReader()
          const decoder = new TextDecoder()
          let buffer = ''

          while (true) {
            const { done, value } = await reader.read()
            if (done) {
              cleanup()
              onFinish?.()
              resolve()
              return
            }

            buffer += decoder.decode(value, { stream: true })
            const lines = buffer.split('\n')
            // 保留最后一个不完整行
            buffer = lines.pop() || ''

            for (const line of lines) {
              const trimmed = line.trim()
              if (!trimmed.startsWith('data:')) continue
              const data = trimmed.substring(5).trim()
              if (!data || data === '[DONE]') continue

              try {
                const chunk = JSON.parse(data)

                if (chunk.error) {
                  cleanup()
                  onError?.(chunk.error)
                  resolve()
                  return
                }

                onMessage?.(chunk)

                // finishReason 可能在顶层，也可能在 chunks[0] 里
                const reason = chunk.finishReason
                    || chunk.chunks?.[0]?.finishReason
                if (reason) {
                  cleanup()
                  onFinish?.()
                  resolve()
                  return
                }
              } catch (err) {
                console.warn('[PostSSE] parse error:', err, data.substring(0, 100))
              }
            }
          }
        })
        .catch((err) => {
          if (err.name === 'AbortError') {
            console.log('[PostSSE] aborted')
          } else {
            console.error('[PostSSE] fetch error:', err)
            cleanup()
            onError?.({ message: err.message })
          }
          resolve()
        })
    })
  }

  /** 主动断开 */
  function disconnect() {
    abortController?.abort()
    cleanup()
  }

  function cleanup() {
    if (timeoutTimer) {
      clearTimeout(timeoutTimer)
      timeoutTimer = null
    }
    isConnected.value = false
  }

  return { isConnected, connect, disconnect }
}

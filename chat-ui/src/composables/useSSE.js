/**
 * SSE (Server-Sent Events) 流式连接 composable
 *
 * 职责：管理 EventSource 连接的生命周期
 * - 构造参数 → 建立连接 → 解析事件 → 超时保护 → 错误降级
 *
 * 设计原则：
 * - 不关心业务逻辑（谁发消息、谁更新 sessionId）
 * - 通过回调通知外部，外部决定如何处理数据
 * - 连接的创建/关闭/超时完全内部管理
 */
import { ref } from 'vue'

const API_DIRECT = 'http://localhost:8090/api/v1'
const SSE_TIMEOUT = 300000 // 5分钟超时（慢模型需要更长时间）

export function useSSE() {
  const isConnected = ref(false)
  let currentES = null
  let timeoutTimer = null

  /**
   * 建立 SSE 连接
   *
   * @param {Object} options
   * @param {string} options.url - 请求路径（如 '/chat/sse'）
   * @param {Object} options.params - URLSearchParams 或普通对象
   * @param {Function} options.onContent - 收到 content 片段回调
   * @param {Function} options.onSessionId - 收到 sessionId 回调
   * @param {Function} options.onError - 收到 error 回调
   * @param {Function} options.onFinish - 流结束回调 (finishReason)
   * @param {Function} options.onFallback - 连接失败需要降级回调，返回 Promise
   * @returns {Promise<void>} 流结束或降级完成后 resolve
   */
  function connect({ url, params, onContent, onSessionId, onError, onFinish, onFallback }) {
    return new Promise((resolve, reject) => {
      // 构造完整 URL
      const searchParams = params instanceof URLSearchParams
        ? params
        : new URLSearchParams(params)
      const fullUrl = `${API_DIRECT}${url}?${searchParams.toString()}`
      console.log('[SSE] connecting to:', fullUrl)

      const es = new EventSource(fullUrl)
      currentES = es
      isConnected.value = true

      // --- 消息处理 ---
      let firstChunkReceived = false
      es.onmessage = (event) => {
        try {
          const chunk = JSON.parse(event.data)

          // 收到首个内容后取消超时（慢模型只要开始输出就不超时）
          if (!firstChunkReceived && chunk.content) {
            firstChunkReceived = true
            if (timeoutTimer) {
              clearTimeout(timeoutTimer)
              timeoutTimer = null
            }
          }

          // 错误消息
          if (chunk.error) {
            onError?.(chunk.error)
            cleanup()
            resolve()
            return
          }

          // 内容片段
          if (chunk.content) {
            onContent?.(chunk.content)
          }

          // sessionId 更新
          if (chunk.sessionId) {
            onSessionId?.(chunk.sessionId)
          }

          // 流结束
          if (chunk.finishReason) {
            cleanup()
            resolve()
          }
        } catch (err) {
          console.warn('[SSE] parse error:', err, event.data)
        }
      }

      // --- 错误处理 ---
      es.onerror = () => {
        console.error('[SSE] connection error')
        cleanup()
        // 如果有内容已经收到，直接 resolve（部分成功）
        // 否则尝试降级
        onFallback?.().then(resolve).catch(reject)
      }

      // --- 超时保护 ---
      timeoutTimer = setTimeout(() => {
        if (currentES === es) {
          console.warn('[SSE] timeout, closing')
          cleanup()
          onFallback?.().then(resolve).catch(reject)
        }
      }, SSE_TIMEOUT)
    })
  }

  /** 主动断开连接 */
  function disconnect() {
    cleanup()
  }

  /** 清理内部状态 */
  function cleanup() {
    if (currentES) {
      currentES.close()
      currentES = null
    }
    if (timeoutTimer) {
      clearTimeout(timeoutTimer)
      timeoutTimer = null
    }
    isConnected.value = false
  }

  return { isConnected, connect, disconnect }
}
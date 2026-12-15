/**
 * RAG 评估 Pinia Store
 *
 * 管理测试集生成、评估执行、结果展示。
 * 后端 API: /api/v1/rag-eval
 */
import { defineStore } from 'pinia'
import { ref } from 'vue'

const API_BASE = '/api/v1/rag-eval'

export const useRagEvalStore = defineStore('ragEval', () => {
  const testSet = ref([])
  // 测试集元信息：属于哪个库、哪一代集合、什么时候生成
  const testSetMeta = ref({ knowledgeBase: '', collectionName: '', generatedAt: null })
  const evalResult = ref(null)
  const e2eResult = ref(null)
  const loading = ref(false)
  const generating = ref(false)
  /** 出题进度（轮询 /testset/progress 得到的快照） */
  const genProgress = ref(null)
  const evaluating = ref(false)
  const evaluatingE2E = ref(false)
  /** 基础评估进度（轮询 /run/progress） */
  const evalProgress = ref(null)
  /** 端到端评估进度（轮询 /run-e2e/progress） */
  const e2eProgress = ref(null)
  /** 各检索组合的最新评估摘要（/results） */
  const resultsList = ref([])
  const error = ref('')

  /** 获取测试集 */
  async function fetchTestSet(kb) {
    loading.value = true
    error.value = ''
    try {
      const resp = await fetch(`${API_BASE}/testset?kb=${encodeURIComponent(kb)}`)
      const data = await resp.json()
      if (data.error) {
        error.value = data.error
        return
      }
      testSet.value = data.questions || []
      testSetMeta.value = {
        knowledgeBase: data.knowledgeBase || kb,
        collectionName: data.collectionName || '',
        generatedAt: (data.questions && data.questions[0] && data.questions[0].generatedAt) || null,
      }
    } catch (e) {
      error.value = '获取测试集失败: ' + e.message
    } finally {
      loading.value = false
    }
  }

  /** 生成测试集 */
  async function generateTestSet(kb, questionsPerChunk = 3, provider = 'ollama', model = 'gemma3:4b') {
    generating.value = true
    error.value = ''
    genProgress.value = null
    try {
      // 提交任务：后端快速校验后立即返回，出题在后台跑
      const resp = await fetch(`${API_BASE}/testset/generate`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ knowledgeBase: kb, questionsPerChunk, provider, model }),
      })
      const data = await resp.json()
      if (data.error || data.success === false) {
        error.value = data.error || data.message || '提交失败'
        generating.value = false
        return false
      }

      // 每 2 秒轮询进度，终态时收尾
      const startedAt = Date.now()
      const timer = setInterval(async () => {
        try {
          const pr = await fetch(`${API_BASE}/testset/progress?kb=${encodeURIComponent(kb)}`)
          const pd = await pr.json()
          genProgress.value = pd
          if (pd.phase === 'DONE' || pd.phase === 'FAILED') {
            clearInterval(timer)
            generating.value = false
            if (pd.success) {
              // 出题完成：拉取最新测试集
              await fetchTestSet(kb)
            } else {
              error.value = pd.resultMessage || '出题失败'
            }
          }
        } catch (e) {
          if (Date.now() - startedAt > 30 * 60 * 1000) {
            clearInterval(timer)
            generating.value = false
            error.value = '进度查询超时，请查看后端日志'
          }
        }
      }, 2000)
      return true
    } catch (e) {
      generating.value = false
      error.value = '生成测试集提交失败: ' + e.message
      return false
    }
  }

  /** 清空测试集 */
  async function clearTestSet(kb) {
    loading.value = true
    error.value = ''
    try {
      await fetch(`${API_BASE}/testset?kb=${encodeURIComponent(kb)}`, { method: 'DELETE' })
      testSet.value = []
      evalResult.value = null
    } catch (e) {
      error.value = '清空失败: ' + e.message
    } finally {
      loading.value = false
    }
  }

  /** 删除单条问题 */
  async function deleteQuestion(kb, questionId) {
    try {
      const resp = await fetch(
        `${API_BASE}/testset/question/${questionId}?kb=${encodeURIComponent(kb)}`,
        { method: 'DELETE' },
      )
      const data = await resp.json()
      if (data.deleted) {
        testSet.value = testSet.value.filter((q) => q.id !== questionId)
      }
    } catch (e) {
      error.value = '删除失败: ' + e.message
    }
  }

  /** 跑评估（异步提交 + 轮询进度，长评估不会被浏览器连接中断） */
  async function runEvaluation(kb, topK = 5, minSim = 0.3, useBM25 = true, useRerank = false, useGraphRag = false) {
    evaluating.value = true
    error.value = ''
    evalProgress.value = null
    try {
      const resp = await fetch(`${API_BASE}/run`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ knowledgeBase: kb, topK, minSim, useBM25, useRerank, graphRagEnabled: useGraphRag }),
      })
      const data = await resp.json()
      if (data.error || data.success === false) {
        error.value = data.error || data.message || '提交失败'
        evaluating.value = false
        return false
      }

      // 每 2 秒轮询进度；开精排 166 题约 25 分钟
      const startedAt = Date.now()
      const timer = setInterval(async () => {
        try {
          const pr = await fetch(`${API_BASE}/run/progress?kb=${encodeURIComponent(kb)}`)
          const pd = await pr.json()
          evalProgress.value = pd
          if (pd.phase === 'DONE' || pd.phase === 'FAILED') {
            clearInterval(timer)
            evaluating.value = false
            if (pd.success) {
              await fetchLastResult(kb)
              await fetchResults(kb)
            } else {
              error.value = pd.resultMessage || '评估失败'
            }
          }
        } catch (e) {
          // 单次轮询失败忽略；2 小时强制收尾防死轮询
          if (Date.now() - startedAt > 2 * 60 * 60 * 1000) {
            clearInterval(timer)
            evaluating.value = false
            error.value = '进度查询超时，请查看后端日志'
          }
        }
      }, 2000)
      return true
    } catch (e) {
      evaluating.value = false
      error.value = '评估提交失败: ' + e.message
      return false
    }
  }

  /** 拉取各检索组合的最新评估摘要（历史结果表） */
  async function fetchResults(kb) {
    try {
      const resp = await fetch(`${API_BASE}/results?kb=${encodeURIComponent(kb)}`)
      const data = await resp.json()
      resultsList.value = data.results || []
    } catch (e) {
      console.warn('[ragEval] fetch results list failed:', e)
    }
  }

  /** 按组合查看详细结果（含未命中题明细） */
  async function fetchResultByCombo(kb, combo) {
    loading.value = true
    try {
      const resp = await fetch(`${API_BASE}/result?kb=${encodeURIComponent(kb)}&combo=${encodeURIComponent(combo)}`)
      const data = await resp.json()
      evalResult.value = data.hasResult ? data : null
    } catch (e) {
      console.warn('[ragEval] fetch combo result failed:', e)
    } finally {
      loading.value = false
    }
  }

  /** 获取上次评估结果 */
  async function fetchLastResult(kb) {
    loading.value = true
    try {
      const resp = await fetch(`${API_BASE}/result?kb=${encodeURIComponent(kb)}`)
      const data = await resp.json()
      if (data.hasResult) {
        evalResult.value = data
      } else {
        evalResult.value = null
      }
    } catch (e) {
      console.warn('[ragEval] fetch result failed:', e)
    } finally {
      loading.value = false
    }
  }

  /** 跑端到端评估 */
  async function runE2EEvaluation(kb, topK = 5, minSim = 0.3, useBM25 = true, useRerank = false,
                                   answerProvider = 'ollama', model = 'qwen3:8b',
                                   judgeProvider = '', judgeModel = '', useGraphRag = false) {
    evaluatingE2E.value = true
    error.value = ''
    e2eProgress.value = null
    try {
      const resp = await fetch(`${API_BASE}/run-e2e`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ knowledgeBase: kb, topK, minSim, useBM25, useRerank,
                              answerProvider, model, judgeProvider, judgeModel,
                              graphRagEnabled: useGraphRag }),
      })
      const data = await resp.json()
      if (data.error || data.success === false) {
        error.value = data.error || data.message || '提交失败'
        evaluatingE2E.value = false
        return false
      }

      // 端到端评估更慢（每题 2 次 LLM 调用），轮询进度
      const startedAt = Date.now()
      const timer = setInterval(async () => {
        try {
          const pr = await fetch(`${API_BASE}/run-e2e/progress?kb=${encodeURIComponent(kb)}`)
          const pd = await pr.json()
          e2eProgress.value = pd
          if (pd.phase === 'DONE' || pd.phase === 'FAILED') {
            clearInterval(timer)
            evaluatingE2E.value = false
            if (pd.success) {
              await fetchLastE2EResult(kb)
            } else {
              error.value = pd.resultMessage || '端到端评估失败'
            }
          }
        } catch (e) {
          if (Date.now() - startedAt > 3 * 60 * 60 * 1000) {
            clearInterval(timer)
            evaluatingE2E.value = false
            error.value = '进度查询超时，请查看后端日志'
          }
        }
      }, 3000)
      return true
    } catch (e) {
      evaluatingE2E.value = false
      error.value = '端到端评估提交失败: ' + e.message
      return false
    }
  }

  /** 获取上次端到端评估结果 */
  async function fetchLastE2EResult(kb) {
    try {
      const resp = await fetch(`${API_BASE}/result-e2e?kb=${encodeURIComponent(kb)}`)
      const data = await resp.json()
      if (data.hasResult) {
        e2eResult.value = data
      } else {
        e2eResult.value = null
      }
    } catch (e) {
      console.warn('[ragEval] fetch e2e result failed:', e)
    }
  }

  function clearError() {
    error.value = ''
  }

  return {
    testSet,
    testSetMeta,
    evalResult,
    e2eResult,
    loading,
    generating,
    genProgress,
    evaluating,
    evalProgress,
    e2eProgress,
    resultsList,
    evaluatingE2E,
    error,
    fetchTestSet,
    generateTestSet,
    clearTestSet,
    deleteQuestion,
    runEvaluation,
    fetchLastResult,
    fetchResults,
    fetchResultByCombo,
    runE2EEvaluation,
    fetchLastE2EResult,
    clearError,
  }
})

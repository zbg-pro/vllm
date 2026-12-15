/**
 * GraphRAG Pinia Store
 *
 * 管理知识图谱实体抽取、查询增强。
 * 后端 API: /api/v1/graph
 */
import { defineStore } from 'pinia'
import { ref, computed } from 'vue'

const API_BASE = '/api/v1/graph'

export const useGraphRagStore = defineStore('graphRag', () => {
  const entities = ref([])
  const stats = ref(null)
  const loading = ref(false)
  const extracting = ref(false)
  /** 抽取进度（轮询 /progress 得到的快照） */
  const progress = ref(null)
  const error = ref('')
  /** 最近一次抽取的结构化报告（success/message/统计） */
  const extractReport = ref(null)

  const enhanceResult = ref(null)

  const personCount = computed(() => entities.value.filter(e => e.type === 'PERSON').length)
  const eventCount = computed(() => entities.value.filter(e => e.type === 'EVENT').length)
  const placeCount = computed(() => entities.value.filter(e => e.type === 'PLACE').length)

  async function fetchEntities(kb, typeFilter) {
    loading.value = true
    error.value = ''
    try {
      let url = `${API_BASE}/entities?kb=${encodeURIComponent(kb)}`
      if (typeFilter) url += `&type=${typeFilter}`
      const resp = await fetch(url)
      const data = await resp.json()
      if (data.error) {
        error.value = data.error
        return
      }
      entities.value = data.entities || []
      stats.value = {
        total: data.totalEntities || 0,
        person: data.personCount || 0,
        organization: data.organizationCount || 0,
        event: data.eventCount || 0,
        time: data.timeCount || 0,
        place: data.placeCount || 0,
        concept: data.conceptCount || 0,
      }
    } catch (e) {
      error.value = '获取实体列表失败: ' + e.message
    } finally {
      loading.value = false
    }
  }

  async function extractEntities(kb, model = 'gemma3:4b') {
    extracting.value = true
    error.value = ''
    extractReport.value = null
    progress.value = null
    try {
      // 提交任务：后端快速校验后立即返回，抽取在后台跑
      const resp = await fetch(`${API_BASE}/extract`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ knowledgeBase: kb, model }),
      })
      const data = await resp.json()
      if (data.error || data.success === false) {
        error.value = data.error || data.message || '提交失败'
        extracting.value = false
        return false
      }

      // 每 2 秒轮询进度，终态时收尾
      const startedAt = Date.now()
      const timer = setInterval(async () => {
        try {
          const pr = await fetch(`${API_BASE}/progress?kb=${encodeURIComponent(kb)}`)
          const pd = await pr.json()
          progress.value = pd
          if (pd.phase === 'DONE' || pd.phase === 'FAILED') {
            clearInterval(timer)
            extracting.value = false
            extractReport.value = {
              success: !!pd.success,
              message: pd.resultMessage || pd.message,
            }
            if (pd.success) await fetchEntities(kb)
          }
        } catch (e) {
          // 单次轮询失败忽略，下一轮重试；超过 30 分钟强制收尾防死轮询
          if (Date.now() - startedAt > 30 * 60 * 1000) {
            clearInterval(timer)
            extracting.value = false
            error.value = '进度查询超时，请查看后端日志'
          }
        }
      }, 2000)
      return true
    } catch (e) {
      extracting.value = false
      error.value = '抽取提交失败: ' + e.message
      return false
    }
  }

  async function clearEntities(kb) {
    loading.value = true
    error.value = ''
    try {
      await fetch(`${API_BASE}/entities?kb=${encodeURIComponent(kb)}`, { method: 'DELETE' })
      entities.value = []
      stats.value = null
      enhanceResult.value = null
      extractReport.value = null
    } catch (e) {
      error.value = '清空失败: ' + e.message
    } finally {
      loading.value = false
    }
  }

  async function deleteEntity(kb, entityId) {
    try {
      const resp = await fetch(
        `${API_BASE}/entities/${entityId}?kb=${encodeURIComponent(kb)}`,
        { method: 'DELETE' },
      )
      const data = await resp.json()
      if (data.deleted) {
        entities.value = entities.value.filter(e => e.id !== entityId)
      }
    } catch (e) {
      error.value = '删除失败: ' + e.message
    }
  }

  async function enhanceQuery(kb, question) {
    loading.value = true
    error.value = ''
    try {
      const resp = await fetch(`${API_BASE}/enhance`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ knowledgeBase: kb, question }),
      })
      const data = await resp.json()
      if (data.error) {
        error.value = data.error
        return false
      }
      enhanceResult.value = data
      return true
    } catch (e) {
      error.value = '增强查询失败: ' + e.message
      return false
    } finally {
      loading.value = false
    }
  }

  function clearError() {
    error.value = ''
  }

  return {
    entities,
    stats,
    loading,
    extracting,
    error,
    extractReport,
    progress,
    enhanceResult,
    personCount,
    eventCount,
    placeCount,
    fetchEntities,
    extractEntities,
    clearEntities,
    deleteEntity,
    enhanceQuery,
    clearError,
  }
})

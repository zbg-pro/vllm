/**
 * 知识库 Pinia Store
 *
 * 管理知识库的增删改查，以及与后端 KnowledgeController 的交互。
 * 数据存储在后端 VectorStore（内存 HashMap 或 Qdrant 向量数据库，取决于后端配置）。
 */
import { defineStore } from 'pinia'
import { ref, computed } from 'vue'

const API_BASE = '/api/v1/knowledge'

export const useKnowledgeStore = defineStore('knowledge', () => {
  // ===== 状态 =====
  const knowledgeBases = ref([])        // 知识库列表
  const stats = ref(null)               // 统计信息
  const searchResults = ref([])         // 当前检索结果
  const lastSearchQuery = ref('')
  const loading = ref(false)
  const error = ref('')

  const kbCount = computed(() => knowledgeBases.value.length)

  // ===== API 方法 =====

  /** 列出所有知识库 */
  async function fetchList() {
    loading.value = true
    error.value = ''
    try {
      const resp = await fetch(`${API_BASE}/list`)
      const data = await resp.json()
      knowledgeBases.value = data.knowledgeBases || []
    } catch (e) {
      error.value = '获取知识库列表失败: ' + e.message
    } finally {
      loading.value = false
    }
  }

  /** 获取统计 */
  async function fetchStats() {
    try {
      const resp = await fetch(`${API_BASE}/stats`)
      stats.value = await resp.json()
    } catch (e) {
      console.warn('[knowledge] stats fetch failed:', e)
    }
  }

  /**
   * 上传文本文档到知识库
   * @param {string} knowledgeBase - 知识库名称
   * @param {string} title - 文档标题
   * @param {string} content - 文档内容（支持多段落，后端自动分块）
   * @param {string} [embeddingProvider] - embedding 提供商（可选）
   * @param {string} [embeddingModel] - embedding 模型（可选）
   */
  async function upload(knowledgeBase, title, content, embeddingProvider, embeddingModel) {
    loading.value = true
    error.value = ''
    try {
      const body = { knowledgeBase, title, content }
      if (embeddingProvider) body.embeddingProvider = embeddingProvider
      if (embeddingModel) body.embeddingModel = embeddingModel
      const resp = await fetch(`${API_BASE}/upload`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(body),
      })
      const data = await resp.json()
      if (!data.success) {
        error.value = data.error || '上传失败'
        return null
      }
      // 刷新列表和统计
      await Promise.all([fetchList(), fetchStats()])
      return data
    } catch (e) {
      error.value = '上传失败: ' + e.message
      return null
    } finally {
      loading.value = false
    }
  }

  /**
   * 上传文件到知识库（PDF/Word/HTML/TXT/MD）
   * @param {string} knowledgeBase - 知识库名称
   * @param {File} file - 文件对象
   * @param {string} [title] - 文档标题（可选，默认取文件名）
   * @param {string} [embeddingProvider] - embedding 提供商（可选）
   * @param {string} [embeddingModel] - embedding 模型（可选）
   */
  async function uploadFile(knowledgeBase, file, title, embeddingProvider, embeddingModel) {
    loading.value = true
    error.value = ''
    try {
      const formData = new FormData()
      formData.append('file', file)
      formData.append('knowledgeBase', knowledgeBase)
      if (title) formData.append('title', title)
      if (embeddingProvider) formData.append('embeddingProvider', embeddingProvider)
      if (embeddingModel) formData.append('embeddingModel', embeddingModel)

      const resp = await fetch(`${API_BASE}/upload-file`, {
        method: 'POST',
        body: formData,
      })
      const data = await resp.json()
      if (!data.success) {
        error.value = data.error || '文件上传失败'
        return null
      }
      await Promise.all([fetchList(), fetchStats()])
      return data
    } catch (e) {
      error.value = '文件上传失败: ' + e.message
      return null
    } finally {
      loading.value = false
    }
  }

  /**
   * 语义检索知识库
   * @param {string} kb - 知识库名称
   * @param {string} query - 查询文本
   * @param {number} topK - 返回数量
   * @param {number} minSim - 最低相似度
   * @param {string} [embeddingProvider] - embedding 提供商（可选）
   * @param {string} [embeddingModel] - embedding 模型（可选）
   */
  async function search(kb, query, topK = 5, minSim = 0.3, embeddingProvider, embeddingModel) {
    loading.value = true
    error.value = ''
    lastSearchQuery.value = query
    try {
      const params = new URLSearchParams({ kb, q: query, topK, minSim })
      if (embeddingProvider) params.set('embeddingProvider', embeddingProvider)
      if (embeddingModel) params.set('embeddingModel', embeddingModel)
      const resp = await fetch(`${API_BASE}/search?${params}`)
      const data = await resp.json()
      if (data.error) {
        error.value = data.error
        searchResults.value = []
        return []
      }
      searchResults.value = data.results || []
      return data.results
    } catch (e) {
      error.value = '检索失败: ' + e.message
      searchResults.value = []
      return []
    } finally {
      loading.value = false
    }
  }

  /** 删除知识库 */
  async function remove(name) {
    error.value = ''
    try {
      const resp = await fetch(`${API_BASE}/${encodeURIComponent(name)}`, {
        method: 'DELETE',
      })
      const data = await resp.json()
      if (data.success) {
        await Promise.all([fetchList(), fetchStats()])
        searchResults.value = []
      } else {
        error.value = data.message || '删除失败'
      }
      return data.success
    } catch (e) {
      error.value = '删除失败: ' + e.message
      return false
    }
  }

  /** 清除错误和检索结果 */
  function clearResults() {
    searchResults.value = []
    lastSearchQuery.value = ''
    error.value = ''
  }

  return {
    knowledgeBases, stats, searchResults, lastSearchQuery, loading, error, kbCount,
    fetchList, fetchStats, upload, uploadFile, search, remove, clearResults,
  }
})

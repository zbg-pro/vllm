/**
 * 模型列表动态拉取 composable
 *
 * 根据当前 provider 自动拉取可用模型列表，失败时 fallback 到内置默认列表。
 * 三个页面共用：普通聊天、Agent 聊天、RAG 聊天。
 */
import { ref, watch } from 'vue'

const API_DIRECT = 'http://localhost:8090/api/v1'

/** 各提供商 fallback 模型（动态拉取失败时用） */
export const FALLBACK_MODELS = {
  openai: ['gpt-4o', 'gpt-4o-mini', 'gpt-3.5-turbo'],
  deepseek: ['deepseek-chat', 'deepseek-coder'],
  qwen: ['qwen-plus', 'qwen-max', 'qwen-turbo', 'qwen-lite'],
  opencode: ['deepseek-v4-pro', 'deepseek-v4-flash'],
  ollama: [],
}

/** 统一模型条目结构：兼容字符串（内置 fallback）与后端对象 {id, name?, billing, freeUntil} */
function normalizeModel(m) {
  return typeof m === 'string' ? { id: m, billing: 'paid', freeUntil: null } : m
}

/**
 * 下拉显示标签：有对外名称（name，来自动态 API 或 yml）→ "名称 (id)"；否则仅 id。
 * 与 OpenChamber 客户端显示口径对齐（如 DeepSeek V4.1 Flash 1017）。
 */
export function modelLabel(m) {
  if (!m) return ''
  if (m.name && m.name !== m.id) return `${m.name} (${m.id})`
  return m.id
}

/**
 * 计费标注：免费 → [免费]；带截止 → [限免至 M-D]；收费/已过期 → 空
 */
export function billingTag(m) {
  if (!m || m.billing !== 'free') return ''
  if (!m.freeUntil) return ' [免费]'
  const until = new Date(m.freeUntil)
  if (Number.isNaN(until.getTime()) || until.getTime() < Date.now()) return ''
  return ` [限免至 ${until.getMonth() + 1}-${until.getDate()}]`
}

/**
 * @param {import('vue').Ref<string>} providerRef - 当前提供商的 ref
 */
export function useModels(providerRef) {
  const availableModels = ref([])
  const modelsLoading = ref(false)
  const modelsError = ref('')

  const defaultModelLabel = (() => {
    const fb = FALLBACK_MODELS[providerRef.value]
    return fb && fb.length ? fb[0] : '自动选择'
  })

  async function fetchModels(provider) {
    if (!provider) {
      availableModels.value = []
      return
    }
    modelsLoading.value = true
    modelsError.value = ''
    try {
      const resp = await fetch(`${API_DIRECT}/models?provider=${encodeURIComponent(provider)}`)
      if (!resp.ok) throw new Error(`HTTP ${resp.status}`)
      const data = await resp.json()
      availableModels.value = (data.models || []).map(normalizeModel)
    } catch (e) {
      modelsError.value = `动态拉取失败: ${e.message}`
      availableModels.value = (FALLBACK_MODELS[provider] || []).map(normalizeModel)
    } finally {
      modelsLoading.value = false
    }
  }

  // provider 变化时自动拉取
  watch(providerRef, (newProvider) => {
    fetchModels(newProvider)
  }, { immediate: true })

  return { availableModels, modelsLoading, modelsError, fetchModels }
}

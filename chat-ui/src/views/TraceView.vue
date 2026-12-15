<template>
  <div class="h-full overflow-y-auto bg-gray-950 text-gray-200">
    <!-- 顶部导航 -->
    <header class="sticky top-0 z-10 bg-gray-900 border-b border-gray-800 px-6 py-3 flex items-center justify-between">
      <div class="flex items-center gap-4">
        <h1 class="text-lg font-bold text-emerald-400">📊 RAG 追踪 Dashboard</h1>
      </div>
      <div class="flex items-center gap-3">
        <button @click="refresh" :disabled="loading"
          class="text-sm bg-gray-800 hover:bg-gray-700 disabled:opacity-50 text-gray-300 px-3 py-1.5 rounded-lg transition">
          🔄 刷新
        </button>
        <label class="text-xs text-gray-500 flex items-center gap-1">
          <input type="checkbox" v-model="autoRefresh" class="accent-emerald-500" /> 自动刷新(5s)
        </label>
        <button v-if="traces.length > 0" @click="clearAll"
          class="text-sm bg-red-900/50 hover:bg-red-800 text-red-400 px-3 py-1.5 rounded-lg transition">
          🗑️ 清空
        </button>
      </div>
    </header>

    <div class="max-w-7xl mx-auto p-6 space-y-5">
      <!-- 无数据提示 -->
      <div v-if="!loading && traces.length === 0" class="py-6">
        <EmptyState
          variant="trace"
          title="还没有追踪记录"
          desc="去 RAG 问答提几个问题，这里会自动记下每次请求的完整链路：检索了哪些片段、命中相似度、LLM 各阶段耗时和 Token 消耗。记录最多保留 200 条并落盘，重启服务不会丢。"
        >
          <template #actions>
            <router-link to="/rag" class="text-xs px-3 py-1.5 rounded-lg bg-emerald-600/20 border border-emerald-600/40 text-emerald-300 hover:bg-emerald-600/30 transition">去提一个问题 →</router-link>
          </template>
        </EmptyState>
      </div>

      <template v-if="traces.length > 0">
        <!-- 统计卡片 -->
        <div class="grid grid-cols-2 md:grid-cols-4 lg:grid-cols-7 gap-3">
          <div class="bg-gray-900 rounded-xl p-3 border border-gray-800 text-center">
            <div class="text-2xl font-bold text-emerald-400">{{ stats.total || 0 }}</div>
            <div class="text-xs text-gray-500 mt-1">总请求</div>
          </div>
          <div class="bg-gray-900 rounded-xl p-3 border border-gray-800 text-center">
            <div class="text-2xl font-bold text-blue-400">{{ stats.avgRetrievalMs || 0 }}<span class="text-sm text-gray-600">ms</span></div>
            <div class="text-xs text-gray-500 mt-1">检索延迟</div>
          </div>
          <div class="bg-gray-900 rounded-xl p-3 border border-gray-800 text-center">
            <div class="text-2xl font-bold text-purple-400">{{ stats.avgLlmMs || 0 }}<span class="text-sm text-gray-600">ms</span></div>
            <div class="text-xs text-gray-500 mt-1">LLM 延迟</div>
          </div>
          <div class="bg-gray-900 rounded-xl p-3 border border-gray-800 text-center">
            <div class="text-2xl font-bold text-amber-400">{{ stats.avgTotalMs || 0 }}<span class="text-sm text-gray-600">ms</span></div>
            <div class="text-xs text-gray-500 mt-1">端到端</div>
          </div>
          <div class="bg-gray-900 rounded-xl p-3 border border-gray-800 text-center">
            <div class="text-2xl font-bold text-cyan-400">{{ stats.avgTokens || 0 }}</div>
            <div class="text-xs text-gray-500 mt-1">平均 Token</div>
          </div>
          <div class="bg-gray-900 rounded-xl p-3 border border-gray-800 text-center">
            <div class="text-2xl font-bold text-pink-400">{{ stats.avgChunks || 0 }}</div>
            <div class="text-xs text-gray-500 mt-1">平均 Chunks</div>
          </div>
          <div class="bg-gray-900 rounded-xl p-3 border border-gray-800 text-center">
            <div class="text-2xl font-bold" :class="(stats.badCaseRate || 0) > 20 ? 'text-red-400' : 'text-gray-300'">
              {{ stats.badCaseRate || 0 }}%
            </div>
            <div class="text-xs text-gray-500 mt-1">Bad Case ({{ stats.badCases || 0 }})</div>
          </div>
        </div>

        <!-- 过滤栏 -->
        <div class="flex items-center gap-4 flex-wrap">
          <div class="flex items-center gap-2">
            <span class="text-xs text-gray-500">过滤：</span>
            <select v-model="filterMode" @change="refresh" class="bg-gray-800 text-gray-300 text-xs rounded-lg px-2 py-1.5 border border-gray-700 focus:outline-none">
              <option value="">全部模式</option>
              <option value="rag">基础 RAG</option>
              <option value="rag-stream">基础 RAG (流式)</option>
              <option value="agent-rag">智能 RAG</option>
            </select>
            <select v-model="filterBadCase" @change="refresh" class="bg-gray-800 text-gray-300 text-xs rounded-lg px-2 py-1.5 border border-gray-700 focus:outline-none">
              <option value="">全部</option>
              <option value="true">仅 Bad Case</option>
              <option value="false">仅正常</option>
            </select>
          </div>
        </div>

        <!-- Trace 列表 -->
        <div class="space-y-2">
          <div
            v-for="t in traces" :key="t.id"
            class="bg-gray-900 rounded-xl p-4 border transition cursor-pointer"
            :class="t.badCase ? 'border-red-800/60 hover:border-red-600' : 'border-gray-800 hover:border-gray-700'"
            @click="toggleDetail(t.id)"
          >
            <!-- 摘要行 -->
            <div class="flex items-center gap-3 flex-wrap">
              <span v-if="t.badCase" class="shrink-0 text-xs bg-red-900/60 text-red-400 px-2 py-0.5 rounded-full">BAD</span>
              <span class="shrink-0 text-xs bg-gray-800 text-gray-400 px-2 py-0.5 rounded">{{ t.mode }}</span>
              <span class="shrink-0 text-xs text-gray-600">{{ t.provider }}/{{ t.model }}</span>
              <span class="flex-1 min-w-0 text-sm text-gray-200 truncate">{{ t.query }}</span>
              <span class="shrink-0 text-xs text-gray-600">{{ formatTime(t.timestamp) }}</span>
            </div>

            <!-- 指标行 -->
            <div class="flex items-center gap-4 mt-2 flex-wrap text-xs">
              <span :class="latencyColor(t.retrievalMs)">检索 {{ t.retrievalMs }}ms</span>
              <span :class="latencyColor(t.llmMs)">LLM {{ t.llmMs }}ms</span>
              <span class="text-gray-500">总计 {{ t.totalMs }}ms</span>
              <span class="text-gray-500">{{ t.chunks?.length || 0 }} chunks</span>
              <span class="text-gray-500">{{ t.promptTokens }}+{{ t.completionTokens }} tok</span>
              <span class="text-gray-600">{{ t.retrievalStrategy }}</span>
            </div>

            <!-- 展开详情 -->
            <div v-if="expandedId === t.id" class="mt-3 pt-3 border-t border-gray-800 space-y-3" @click.stop>
              <!-- 检索到的 chunks -->
              <div v-if="t.chunks && t.chunks.length > 0">
                <p class="text-xs text-gray-500 mb-2">检索到的文档片段：</p>
                <div class="space-y-2">
                  <div v-for="(c, i) in t.chunks" :key="i" class="bg-gray-800/50 rounded-lg p-2">
                    <div class="flex items-center gap-2 mb-1">
                      <span class="text-xs text-gray-600">#{{ i + 1 }}</span>
                      <span class="text-xs text-gray-400">{{ c.title }}</span>
                      <span class="text-xs font-mono" :class="scoreColor(c.score)">{{ (c.score * 100).toFixed(1) }}%</span>
                    </div>
                    <p class="text-xs text-gray-600 line-clamp-2">{{ c.contentPreview }}</p>
                  </div>
                </div>
              </div>
              <div v-else class="text-xs text-gray-600">
                没有检索到任何文档
              </div>

              <!-- LLM 回答 -->
              <div v-if="t.answer">
                <p class="text-xs text-gray-500 mb-1">LLM 回答：</p>
                <div class="bg-gray-800/50 rounded-lg p-3 text-sm text-gray-300 max-h-40 overflow-y-auto whitespace-pre-wrap">{{ t.answer }}</div>
              </div>

              <!-- Bad case 操作区 -->
              <div class="flex items-center gap-3 flex-wrap">
                <button v-if="!t.badCase" @click.stop="markBad(t.id)"
                  class="text-xs bg-red-900/40 hover:bg-red-800 text-red-400 px-3 py-1 rounded-lg transition">
                  🚩 标记为 Bad Case
                </button>
                <button v-else @click.stop="unmarkBad(t.id)"
                  class="text-xs bg-gray-800 hover:bg-gray-700 text-gray-400 px-3 py-1 rounded-lg transition">
                  ✓ 取消标记
                </button>
                <select v-if="!t.badCase" v-model="badCaseCategory[t.id]" @click.stop
                  class="bg-gray-800 text-gray-400 text-xs rounded-lg px-2 py-1 border border-gray-700 focus:outline-none">
                  <option value="">选择原因...</option>
                  <option value="RECALL_MISS">召回缺失（没检索到相关文档）</option>
                  <option value="GENERATION_FAIL">生成失败（召回了但 LLM 回答错误）</option>
                  <option value="ANSWER_QUALITY">回答质量差（不完整/不相关）</option>
                </select>
                <input v-if="!t.badCase" v-model="badCaseNote[t.id]" @click.stop @keyup.enter="markBad(t.id)"
                  placeholder="备注（可选）..."
                  class="bg-gray-800 text-gray-300 text-xs rounded-lg px-2 py-1 border border-gray-700 focus:outline-none flex-1 min-w-[200px]" />
                <div v-if="t.badCase" class="text-xs text-red-400">
                  {{ t.badCaseCategory }} {{ t.badCaseNote ? '— ' + t.badCaseNote : '' }}
                </div>
              </div>
            </div>
          </div>
        </div>
      </template>
    </div>
  </div>
</template>

<script setup>
import { ref, onMounted, onUnmounted } from 'vue'
import EmptyState from '../components/EmptyState.vue'

const API_BASE = '/api/v1/trace'

const traces = ref([])
const stats = ref({})
const loading = ref(false)
const expandedId = ref(null)
const autoRefresh = ref(false)
const filterMode = ref('')
const filterBadCase = ref('')
const badCaseCategory = ref({})
const badCaseNote = ref({})
let timer = null

async function refresh() {
  loading.value = true
  try {
    const params = new URLSearchParams({ limit: '50' })
    if (filterMode.value) params.set('mode', filterMode.value)
    if (filterBadCase.value) params.set('badCase', filterBadCase.value)

    const resp = await fetch(`${API_BASE}/list?${params}`)
    const data = await resp.json()
    traces.value = data.traces || []
    stats.value = data.stats || {}
  } catch (e) {
    console.error('[Trace] fetch failed:', e)
  } finally {
    loading.value = false
  }
}

function toggleDetail(id) {
  expandedId.value = expandedId.value === id ? null : id
}

async function markBad(id) {
  const category = badCaseCategory.value[id] || 'ANSWER_QUALITY'
  const note = badCaseNote.value[id] || ''
  await fetch(`${API_BASE}/${id}/badcase`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ category, note }),
  })
  badCaseCategory.value[id] = ''
  badCaseNote.value[id] = ''
  await refresh()
}

async function unmarkBad(id) {
  await fetch(`${API_BASE}/${id}/badcase`, { method: 'DELETE' })
  await refresh()
}

async function clearAll() {
  if (!confirm('确定清空所有追踪记录？')) return
  await fetch(`${API_BASE}/clear`, { method: 'DELETE' })
  expandedId.value = null
  await refresh()
}

function formatTime(ts) {
  if (!ts) return ''
  const d = new Date(ts)
  const hh = String(d.getHours()).padStart(2, '0')
  const mm = String(d.getMinutes()).padStart(2, '0')
  const ss = String(d.getSeconds()).padStart(2, '0')
  return `${hh}:${mm}:${ss}`
}

function latencyColor(ms) {
  if (!ms || ms === 0) return 'text-gray-700'
  if (ms < 1000) return 'text-emerald-400'
  if (ms < 5000) return 'text-amber-400'
  return 'text-red-400'
}

function scoreColor(s) {
  if (s >= 0.7) return 'text-emerald-400'
  if (s >= 0.4) return 'text-amber-400'
  return 'text-red-400'
}

function startAutoRefresh() {
  stopAutoRefresh()
  if (autoRefresh.value) {
    timer = setInterval(refresh, 5000)
  }
}

function stopAutoRefresh() {
  if (timer) {
    clearInterval(timer)
    timer = null
  }
}

import { watch } from 'vue'
watch(autoRefresh, (v) => {
  if (v) startAutoRefresh()
  else stopAutoRefresh()
})

onMounted(() => {
  refresh()
})

onUnmounted(() => {
  stopAutoRefresh()
})
</script>

<style scoped>
.line-clamp-2 {
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
</style>

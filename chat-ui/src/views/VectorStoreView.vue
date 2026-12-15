<template>
  <div class="h-full overflow-y-auto">
    <div class="max-w-6xl mx-auto px-6 py-5 space-y-5">
      <!-- 标题 -->
      <div class="flex items-center gap-3">
        <h1 class="text-lg font-bold text-emerald-400 flex items-center gap-2">
          <span>🗄️</span> 向量库
        </h1>
        <span
          class="text-[11px] px-2 py-0.5 rounded-full border"
          :class="online
            ? 'text-emerald-400 border-emerald-700/60 bg-emerald-500/10'
            : 'text-red-400 border-red-800/60 bg-red-500/10'"
        >{{ online ? 'Qdrant 在线' : '连接失败' }}</span>
        <div class="ml-auto flex items-center gap-2">
          <button class="vs-btn" :disabled="loading" @click="load">
            {{ loading ? '刷新中…' : '刷新' }}
          </button>
          <a class="vs-btn" :href="dashboardUrl" target="_blank" rel="noopener">
            打开原生控制台 ↗
          </a>
        </div>
      </div>

      <!-- KPI -->
      <div class="grid grid-cols-2 lg:grid-cols-4 gap-3">
        <div v-for="k in kpis" :key="k.label" class="vs-card">
          <div class="text-[11px] text-gray-500">{{ k.label }}</div>
          <div class="mt-1 text-2xl font-bold" :class="k.color || 'text-gray-100'">{{ k.value }}</div>
          <div class="text-[11px] text-gray-600 mt-0.5">{{ k.hint }}</div>
        </div>
      </div>

      <!-- 集合表 -->
      <div class="vs-card p-0 overflow-hidden">
        <div class="px-4 py-2.5 border-b border-gray-800 flex items-center gap-2">
          <span class="text-sm text-gray-300 font-medium">集合（Collections）</span>
          <span class="text-xs text-gray-600">{{ collections.length }} 个</span>
        </div>
        <table class="w-full text-xs">
          <thead>
            <tr class="text-gray-500 bg-gray-900/60">
              <th class="text-left font-normal px-4 py-2">集合名</th>
              <th class="text-left font-normal px-4 py-2">类型</th>
              <th class="text-right font-normal px-4 py-2">向量点数</th>
              <th class="text-right font-normal px-4 py-2">维度</th>
              <th class="text-left font-normal px-4 py-2">状态</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="c in collections"
              :key="c.name"
              class="border-t border-gray-800/70 hover:bg-gray-800/40 transition"
            >
              <td class="px-4 py-2 text-gray-200 font-mono" :title="`集合：${c.collection}`">{{ c.name }}</td>
              <td class="px-4 py-2">
                <span
                  class="px-1.5 py-0.5 rounded text-[11px]"
                  :class="c.isEntity
                    ? 'text-purple-300 bg-purple-500/10 border border-purple-800/40'
                    : 'text-emerald-300 bg-emerald-500/10 border border-emerald-800/40'"
                >{{ c.isEntity ? '实体图谱' : '文档分块' }}</span>
              </td>
              <td class="px-4 py-2 text-right text-gray-300 tabular-nums">{{ fmt(c.points) }}</td>
              <td class="px-4 py-2 text-right text-gray-500 tabular-nums">{{ c.dim || '—' }}</td>
              <td class="px-4 py-2">
                <span :class="c.status === 'green' ? 'text-emerald-400' : 'text-yellow-400'">● {{ c.status }}</span>
              </td>
            </tr>
            <tr v-if="!collections.length">
              <td colspan="5">
                <EmptyState
                  variant="vector"
                  title="还没有向量集合"
                  desc="上传并切分文档后，这里会显示每个集合的向量条数、维度和索引状态。"
                />
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <!-- 说明 -->
      <div class="vs-card text-xs text-gray-500 leading-relaxed space-y-1.5">
        <p class="text-gray-400">为什么这里不是嵌进来的 Qdrant 原生页面？</p>
        <p>Qdrant 控制台响应的 HTTP 头里带 <code class="text-gray-300">x-frame-options: DENY</code>，浏览器禁止任何页面用 iframe 嵌入它；而且它是 Material UI 的浅色主题，强制塞进来会和本站的深色极光风格打架。</p>
        <p>所以这里用 Qdrant 的 REST 接口把关键数据（集合、点数、维度、状态）取出来，用本站风格重绘一份；需要完整操作（过滤查询、增删点、快照）时点右上角新窗口打开原生控制台，两边数据实时一致。</p>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import { useKnowledgeStore } from '../stores/knowledge'
import EmptyState from '../components/EmptyState.vue'

const QDRANT_URL = import.meta.env.VITE_QDRANT_URL || 'http://localhost:6333'
const dashboardUrl = `${QDRANT_URL}/dashboard`

const knowledge = useKnowledgeStore()
const loading = ref(false)
const online = ref(false)
const collections = ref([])
const dim = ref(null)
const storeType = ref('—')

const kpis = computed(() => [
  { label: '集合数', value: collections.value.length, hint: '含实体图谱集合', color: 'text-emerald-400' },
  { label: '向量点数', value: fmt(collections.value.reduce((s, c) => s + (c.points || 0), 0)), hint: '全部集合合计' },
  { label: '向量维度', value: dim.value || '—', hint: 'embedding 输出维度', color: 'text-cyan-400' },
  { label: '存储引擎', value: storeType.value, hint: storeType.value === 'qdrant' ? 'Docker · 6333' : '内存回退模式' },
])

function fmt(n) {
  if (n == null) return '—'
  return n >= 10000 ? `${(n / 10000).toFixed(1)} 万` : String(n)
}

async function load() {
  loading.value = true
  try {
    await knowledge.fetchStats()
    const stats = knowledge.stats
    storeType.value = stats?.type || '—'
    dim.value = stats?.vectorSize || null
    online.value = stats?.type === 'qdrant'

    const list = stats?.knowledgeBases || {}
    const collMap = stats?.collections || {}
    const names = Object.keys(list)
    // 逐个取 Qdrant 集合详情：点数、维度、状态
    const details = await Promise.all(
      names.map(async (name) => {
        const collection = collMap[name] || name
        const base = {
          name,
          collection,
          isEntity: name.endsWith('_entities'),
          points: list[name],
          dim: null,
          status: 'green',
        }
        try {
          const res = await fetch(`${QDRANT_URL}/collections/${encodeURIComponent(collection)}`)
          const json = await res.json()
          const r = json?.result
          if (r) {
            base.points = r.points_count ?? base.points
            const v = r.config?.params?.vectors
            const size = typeof v?.size === 'number' ? v.size : Object.values(v || {}).find(x => x && typeof x.size === 'number')?.size
            base.dim = size ?? base.dim
            base.status = r.status || 'green'
          }
        } catch { base.status = 'unknown' }
        return base
      })
    )
    collections.value = details.sort((a, b) => Number(a.isEntity) - Number(b.isEntity) || b.points - a.points)
  } catch (e) {
    online.value = false
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.vs-card {
  @apply rounded-xl border border-gray-800 bg-gray-900/60 p-4;
}
.vs-btn {
  @apply text-xs px-3 py-1.5 rounded-md border border-gray-700 text-gray-300 transition;
}
.vs-btn:hover {
  @apply text-emerald-300 border-emerald-700 bg-emerald-500/10;
}
:deep(button.vs-btn:disabled) {
  @apply opacity-50 cursor-not-allowed;
}
</style>
<template>
  <div class="h-full overflow-y-auto">
    <div class="max-w-7xl mx-auto px-6 py-5 space-y-4">
      <!-- 标题 -->
      <div class="flex flex-wrap items-center gap-3">
        <h1 class="text-lg font-bold text-emerald-400 flex items-center gap-2">
          <span>🔗</span> 实体关系图谱
        </h1>
        <span class="text-[11px] px-2 py-0.5 rounded-full border text-emerald-400 border-emerald-700/60 bg-emerald-500/10">
          力导向视图
        </span>
        <div class="ml-auto flex items-center gap-2">
          <select v-model="kb" class="eg-input" @change="reload">
            <option value="">-- 选择知识库 --</option>
            <option v-for="k in kbList" :key="k.name" :value="k.name">
            {{ k.name }}（{{ k.chunks }} 片段）
          </option>
          </select>
          <button class="eg-btn" :disabled="loading" @click="reload">
            {{ loading ? '加载中…' : '刷新' }}
          </button>
          <a class="eg-btn" href="/graph-old">旧版视图 →</a>
        </div>
      </div>

      <!-- 控制条 -->
      <div class="eg-card flex flex-wrap items-center gap-3 !py-2.5">
        <input
          v-model="keyword"
          class="eg-input w-56"
          placeholder="搜索实体名，如 张居正"
        />
        <label class="text-xs text-gray-500 flex items-center gap-1.5">
          节点上限
          <select v-model.number="limit" class="eg-input !py-1">
            <option :value="60">60</option>
            <option :value="120">120</option>
            <option :value="250">250</option>
            <option :value="0">全部</option>
          </select>
        </label>
        <label class="text-xs text-gray-500 flex items-center gap-1.5">
          提到次数
          <select v-model.number="minWeight" class="eg-input !py-1">
            <option :value="1">至少一起出现 1 次</option>
            <option :value="2">至少一起出现 2 次</option>
            <option :value="3">至少一起出现 3 次</option>
          </select>
        </label>
        <span class="text-[11px] text-gray-600 ml-auto">
          连线 = 两个名字在同一段资料里被一起提到，次数越多关系越紧
        </span>
      </div>

      <!-- 搜索提示 -->
      <div v-if="keyword.trim()" class="text-[11px] text-amber-300/90 -mt-1 flex flex-wrap items-center gap-2">
        <span>
          搜索「{{ keyword.trim() }}」命中 {{ matchInfo.hits }} 个实体，
          已自动带出它们的一跳邻居（每个最多 {{ NEIGHBOR_PER_HIT }} 个）
        </span>
        <span class="text-gray-500">
          当前视图 {{ graph.nodes.length }} 个节点 / {{ graph.links.length }} 条关系
        </span>
        <button class="eg-btn !py-0.5" @click="keyword = ''">清空搜索</button>
      </div>

      <!-- KPI -->
      <div class="grid grid-cols-2 lg:grid-cols-4 gap-3">
        <div v-for="k in kpis" :key="k.label" class="eg-card">
          <div class="text-[11px] text-gray-500">{{ k.label }}</div>
          <div class="mt-1 text-2xl font-bold" :class="k.color">{{ k.value }}</div>
          <div class="text-[11px] text-gray-600 mt-0.5">{{ k.hint }}</div>
        </div>
      </div>

      <!-- 画布 -->
      <div class="eg-card !p-0 overflow-hidden relative">
        <div ref="chartEl" class="w-full h-[58vh] min-h-[420px]"></div>
        <div
          v-if="!loading && !shownNodes.length"
          class="absolute inset-0 flex flex-col items-center justify-center gap-2 text-sm text-gray-600"
        >
          <template v-if="keyword.trim() && !matchInfo.hits">
            <EmptyState
              variant="search"
              :title="`没有实体名包含「${keyword.trim()}」`"
              desc="试试更短的关键词，比如只搜一个人名：张居正 / 袁崇焕"
            >
              <template #actions>
                <button class="eg-btn" @click="keyword = ''">清空搜索</button>
              </template>
            </EmptyState>
          </template>
          <template v-else-if="keyword.trim()">
            <EmptyState
              variant="graph"
              :title="`命中 ${matchInfo.hits} 个实体，但它们之间没有连线`"
              desc="这些实体在原文里从未出现在同一段话中，所以没有关系可画。把「提到次数」调回「至少 1 次」再看看。"
            />
          </template>
          <template v-else>
            <EmptyState
              variant="graph"
              title="这个知识库还没有可展示的实体关系"
              desc="先让系统把文档拆成片段并抽取实体，节点和连线就会长出来。"
            >
              <template #actions>
                <a class="eg-btn" href="/graph-old">去抽取实体 →</a>
              </template>
            </EmptyState>
          </template>
        </div>
        <div
          v-if="loading"
          class="absolute inset-0 flex items-center justify-center text-sm text-gray-500"
        >
          正在整理实体之间的关系…
        </div>
      </div>

      <!-- 选中实体 -->
      <div v-if="selected" class="eg-card space-y-2">
        <div class="flex items-center gap-2">
          <span class="text-sm font-medium text-gray-100">{{ selected.name }}</span>
          <span class="eg-tag" :style="tagStyle(selected.type)">{{ typeLabel(selected.type) }}</span>
          <span class="text-[11px] text-gray-500">
            出现在 {{ selected.mentions }} 段资料里 · 关联 {{ selected.degree }} 个实体（当前视图画出 {{ selected.visDegree }} 条连线）
          </span>
          <button class="ml-auto eg-btn !py-0.5" @click="keyword = selected.name">以它为中心</button>
          <button class="text-xs text-gray-500 hover:text-gray-300" @click="selected = null">关闭</button>
        </div>
        <p class="text-xs text-gray-400 leading-relaxed">{{ selected.description || '（无描述）' }}</p>
        <div v-if="!selected.neighbors.length" class="text-[11px] text-gray-500">
          这个实体在当前视图里没有连线：它可能只和别的实体出现在不同段落里，或被你设的「提到次数」过滤掉了。
        </div>
        <div v-if="selected.neighbors.length" class="space-y-1.5">
          <div class="text-[11px] text-gray-500">最常一起被提到的实体</div>
          <div class="flex flex-wrap gap-1.5">
            <button
              v-for="n in selected.neighbors"
              :key="n.name"
              class="eg-tag hover:brightness-125 transition"
              :style="tagStyle(n.type)"
              @click="focusNode(n.id)"
            >
              {{ n.name }} · {{ n.weight }}
            </button>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, onMounted, onBeforeUnmount, watch, nextTick } from 'vue'
import { useKnowledgeStore } from '../stores/knowledge'
import EmptyState from '../components/EmptyState.vue'

/** 单个 chunk 里最多连几个实体：防止一个大片段生成几百条边 */
const CHUNK_FANOUT = 10
/** 边数硬上限：超过就只留权重最高的，不然力导向会画成一团毛线 */
const MAX_EDGES = 1200
/** 搜索时每个命中实体最多带几个一跳邻居，保证搜出来的不是孤点 */
const NEIGHBOR_PER_HIT = 12

const TYPES = [
  { key: 'PERSON', label: '人物', color: '#60a5fa' },
  { key: 'ORGANIZATION', label: '组织', color: '#fbbf24' },
  { key: 'EVENT', label: '事件', color: '#f472b6' },
  { key: 'TIME', label: '时间', color: '#a78bfa' },
  { key: 'PLACE', label: '地点', color: '#34d399' },
  { key: 'CONCEPT', label: '概念', color: '#38bdf8' },
]
const TYPE_MAP = Object.fromEntries(TYPES.map((t, i) => [t.key, { ...t, index: i }]))

const knowledge = useKnowledgeStore()
// 知识库列表以 /knowledge/stats 为准（/knowledge 的列表接口目前是空的）
const kbList = computed(() => Object.entries(knowledge.stats?.knowledgeBases || {})
  .filter(([name]) => !name.endsWith('_entities'))
  .map(([name, chunks]) => ({ name, chunks }))
  .sort((a, b) => b.chunks - a.chunks))
const kb = ref('')

const keyword = ref('')
const limit = ref(120)
const minWeight = ref(1)

const loading = ref(false)
const error = ref('')
const raw = ref([])        // 接口原始实体
const graph = ref({ nodes: [], links: [], edgeTotal: 0 })
const selected = ref(null)
/** 搜索命中/展开统计，用于提示条 */
const matchInfo = ref({ hits: 0, expanded: 0 })

const chartEl = ref(null)
let chart = null
let echartsLib = null
let ro = null

const shownNodes = computed(() => graph.value.nodes)
const kpis = computed(() => {
  const nodes = graph.value.nodes
  const degreeSum = nodes.reduce((s, n) => s + n.degree, 0)
  const typeCount = new Set(nodes.map(n => n.type)).size
  return [
    { label: '实体总数', value: raw.value.length, hint: '接口返回的全部实体', color: 'text-gray-100' },
    { label: '显示节点', value: nodes.length, hint: `按关联度取前 ${limit.value || '全部'}` , color: 'text-emerald-400' },
    { label: '连线条数', value: graph.value.edgeTotal, hint: `画出的边 ${graph.value.links.length} 条`, color: 'text-sky-400' },
    {
      label: '平均关联度',
      value: nodes.length ? (degreeSum / nodes.length).toFixed(1) : '0',
      hint: `覆盖 ${typeCount} 类实体`,
      color: 'text-purple-300',
    },
  ]
})

function typeLabel(t) { return TYPE_MAP[t]?.label || t }
function tagStyle(t) {
  const c = TYPE_MAP[t]?.color || '#94a3b8'
  return { color: c, borderColor: c + '66', background: c + '1a' }
}

/** 第一次用时才加载 echarts，避免拖慢首屏 */
async function ensureEcharts() {
  if (echartsLib) return echartsLib
  const [{ init, use }, { GraphChart }, { TooltipComponent, LegendComponent }, { CanvasRenderer }] =
    await Promise.all([
      import('echarts/core'),
      import('echarts/charts'),
      import('echarts/components'),
      import('echarts/renderers'),
    ])
  use([GraphChart, TooltipComponent, LegendComponent, CanvasRenderer])
  echartsLib = { init }
  return echartsLib
}

/**
 * 从实体列表推导关系图。
 * 后端只给实体（含 sourceDocIds），没有显式边，所以用「同一片段共现」当关系。
 */
function buildGraph(list) {
  const docs = list.map(e => [...new Set(e.sourceDocIds || [])])
  const mentions = docs.map(d => d.length)

  // chunk -> 该片段里出现的实体下标
  const chunkMap = new Map()
  docs.forEach((ids, i) => {
    for (const id of ids) {
      if (!chunkMap.has(id)) chunkMap.set(id, [])
      chunkMap.get(id).push(i)
    }
  })

  // 共现计数：key 用 "小:大"，保证同一对只算一次
  const weights = new Map()
  for (const idxs of chunkMap.values()) {
    if (idxs.length < 2) continue
    const use = idxs.length > CHUNK_FANOUT
      ? [...idxs].sort((a, b) => mentions[b] - mentions[a]).slice(0, CHUNK_FANOUT).sort((a, b) => a - b)
      : [...idxs].sort((a, b) => a - b)
    for (let i = 0; i < use.length; i++) {
      for (let j = i + 1; j < use.length; j++) {
        const key = `${use[i]}:${use[j]}`
        weights.set(key, (weights.get(key) || 0) + 1)
      }
    }
  }

  const degree = new Array(list.length).fill(0)
  const edges = []
  for (const [key, w] of weights) {
    const [a, b] = key.split(':').map(Number)
    degree[a] += 1
    degree[b] += 1
    edges.push({ a, b, w })
  }

  const items = list.map((e, i) => ({
    id: String(i),
    index: i,
    name: e.name,
    type: e.type,
    description: e.description || '',
    mentions: mentions[i],
    degree: degree[i],
  }))
  return { items, edges }
}

function pickGraph() {
  const { items, edges } = buildGraph(raw.value)
  const kw = keyword.value.trim()
  const usable = edges.filter(e => e.w >= minWeight.value)

  // 邻接表用全量边，搜索时才能把命中实体的一跳邻居带出来
  const adj = new Map()
  for (const e of usable) {
    if (!adj.has(e.a)) adj.set(e.a, [])
    if (!adj.has(e.b)) adj.set(e.b, [])
    adj.get(e.a).push({ index: e.b, w: e.w })
    adj.get(e.b).push({ index: e.a, w: e.w })
  }

  let candidates = items
  if (kw) {
    const hits = items.filter(n => n.name.includes(kw))
    // 命中节点 + 每个命中的一跳邻居，否则搜出来全是孤点，也看不到关系
    const picked = new Map()
    for (const h of hits) picked.set(h.index, { ...h, isHit: true })
    for (const h of hits) {
      const nbs = [...(adj.get(h.index) || [])].sort((x, y) => y.w - x.w).slice(0, NEIGHBOR_PER_HIT)
      for (const nb of nbs) {
        if (!picked.has(nb.index)) picked.set(nb.index, { ...items[nb.index] })
      }
    }
    candidates = [...picked.values()]
    matchInfo.value = { hits: hits.length, expanded: candidates.length }
  } else {
    matchInfo.value = { hits: 0, expanded: 0 }
  }

  // 命中节点优先，其次按关联度；上限裁剪时不能把命中的裁掉
  if (limit.value > 0 && candidates.length > limit.value) {
    candidates = [...candidates]
      .sort((a, b) => (b.isHit ? 1 : 0) - (a.isHit ? 1 : 0) || b.degree - a.degree)
      .slice(0, limit.value)
  }
  const keep = new Set(candidates.map(n => n.index))

  let kept = usable.filter(e => keep.has(e.a) && keep.has(e.b))
  if (kept.length > MAX_EDGES) {
    kept = [...kept].sort((x, y) => y.w - x.w).slice(0, MAX_EDGES)
  }

  const neighborMap = new Map()
  for (const e of kept) {
    if (!neighborMap.has(e.a)) neighborMap.set(e.a, [])
    if (!neighborMap.has(e.b)) neighborMap.set(e.b, [])
    neighborMap.get(e.a).push({ id: String(e.b), weight: e.w })
    neighborMap.get(e.b).push({ id: String(e.a), weight: e.w })
  }
  // 视图内实际画出的连线数：和全局 degree 不一样，提示里区分开更清楚
  const visDegree = new Map()
  for (const e of kept) {
    visDegree.set(e.a, (visDegree.get(e.a) || 0) + 1)
    visDegree.set(e.b, (visDegree.get(e.b) || 0) + 1)
  }
  const byId = new Map(candidates.map(n => [String(n.index), n]))

  const nodes = candidates.map(n => ({
    ...n,
    visDegree: visDegree.get(n.index) || 0,
    neighbors: (neighborMap.get(String(n.index)) || [])
      .sort((x, y) => y.weight - x.weight)
      .slice(0, 8)
      .map(x => ({ ...byId.get(x.id), weight: x.weight })),
  }))

  graph.value = {
    nodes,
    links: kept.map(e => ({ source: String(e.a), target: String(e.b), value: e.w })),
    edgeTotal: usable.length,
  }
  selected.value = null
}

function render() {
  if (!chart || !graph.value.nodes.length) {
    chart?.clear()
    return
  }
  const maxDegree = Math.max(...graph.value.nodes.map(n => n.degree), 1)
  const maxWeight = Math.max(...graph.value.links.map(l => l.value), 1)
  const dense = graph.value.nodes.length > 150

  chart.setOption({
    backgroundColor: 'transparent',
    tooltip: {
      backgroundColor: 'rgba(17,24,39,0.95)',
      borderColor: '#334155',
      textStyle: { color: '#e5e7eb', fontSize: 12 },
      formatter: (p) => {
        if (p.dataType === 'edge') {
          const n = p.data.value
          return `<b>${nameOf(p.data.source)}</b> 与 <b>${nameOf(p.data.target)}</b><br/>
            <span style="color:#fbbf24">在 ${n} 段资料里被一起提到</span><br/>
            <span style="color:#94a3b8">越常出现在同一段内容中，说明两者关系越紧；<br/>
            这里只是「一起出现」的统计，具体是父子、同僚还是敌对，看原文片段</span>`
        }
        const d = p.data
        return `<b>${d.name}</b> <span style="color:${TYPE_MAP[d.type]?.color || '#94a3b8'}">${typeLabel(d.type)}</span><br/>
          关联 ${d.degree} 个实体 · 当前视图画出 ${d.visDegree} 条连线<br/>
          出现在 ${d.mentions} 段资料里<br/>
          <span style="color:#94a3b8">${(d.description || '').slice(0, 60)}</span>`
      },
    },
    legend: {
      data: TYPES.map(t => t.label),
      textStyle: { color: '#94a3b8', fontSize: 11 },
      top: 4,
      icon: 'circle',
    },
    series: [{
      type: 'graph',
      layout: 'force',
      roam: true,
      draggable: true,
      // 力导向布局靠逐帧迭代收敛，动画关掉节点会挤在原点
      animationDuration: 400,
      animationEasingUpdate: 'linear',
      categories: TYPES.map(t => ({ name: t.label, itemStyle: { color: t.color } })),
      data: graph.value.nodes.map(n => ({
        id: n.id,
        name: n.name,
        degree: n.degree,
        visDegree: n.visDegree,
        mentions: n.mentions,
        description: n.description,
        type: n.type,
        category: TYPE_MAP[n.type]?.index ?? 0,
        symbolSize: 8 + Math.sqrt(n.degree / maxDegree) * 26,
        // 搜索结果里命中的实体加金色描边，和邻居区分开
        itemStyle: n.isHit ? { borderColor: '#fbbf24', borderWidth: 2 } : undefined,
        label: { show: !dense || n.degree >= maxDegree * 0.5 },
      })),
      links: graph.value.links.map(l => ({
        source: l.source,
        target: l.target,
        value: l.value,
        lineStyle: { width: 0.6 + (l.value / maxWeight) * 1.8, opacity: 0.18 + (l.value / maxWeight) * 0.5 },
      })),
      force: {
        repulsion: dense ? 90 : 220,
        gravity: 0.06,
        edgeLength: dense ? [30, 70] : [50, 120],
      },
      label: { color: '#e5e7eb', fontSize: 11, position: 'right' },
      lineStyle: { color: 'source', curveness: 0.08 },
      emphasis: {
        focus: 'adjacency',
        label: { show: true, fontSize: 12 },
        lineStyle: { opacity: 0.9 },
      },
      blur: { itemStyle: { opacity: 0.2 }, lineStyle: { opacity: 0.05 } },
    }],
  }, true)
}

function nameOf(id) {
  return graph.value.nodes.find(n => n.id === id)?.name || id
}

function focusNode(id) {
  const node = graph.value.nodes.find(n => n.id === id)
  if (node) selected.value = node
}

async function reload() {
  if (!kb.value) {
    raw.value = []
    graph.value = { nodes: [], links: [], edgeTotal: 0 }
    chart?.clear()
    return
  }
  loading.value = true
  error.value = ''
  try {
    const resp = await fetch(`/api/v1/graph/entities?kb=${encodeURIComponent(kb.value)}`)
    const data = await resp.json()
    if (data.error) throw new Error(data.error)
    raw.value = data.entities || []
    pickGraph()
    await nextTick()
    if (!chart && chartEl.value) {
      const { init } = await ensureEcharts()
      chart = init(chartEl.value)
      chart.on('click', (p) => {
        if (p.dataType !== 'node') return
        focusNode(p.data.id)
        // 让关联的节点和边亮起来、其余变暗，孤立点也能看出"确实没连线"
        chart.dispatchAction({ type: 'downplay', seriesIndex: 0 })
        chart.dispatchAction({ type: 'highlight', seriesIndex: 0, dataIndex: p.dataIndex })
      })
      ro = new ResizeObserver(() => chart?.resize())
      ro.observe(chartEl.value)
    }
    render()
  } catch (e) {
    error.value = e.message
  } finally {
    loading.value = false
  }
}

watch([keyword, limit, minWeight], () => {
  pickGraph()
  // 力导向每次都重新布局，避免旧坐标残留
  render()
})

onMounted(async () => {
  if (!knowledge.stats) await knowledge.fetchStats()
  kb.value = kbList.value[0]?.name || ''
  await reload()
})

onBeforeUnmount(() => {
  ro?.disconnect()
  chart?.dispose()
})
</script>

<style scoped>
.eg-card {
  @apply rounded-xl border border-gray-800 bg-gray-900/60 p-4;
}
.eg-btn {
  @apply text-xs px-2.5 py-1 rounded-md border border-gray-700 text-gray-300 transition;
}
.eg-btn:hover {
  @apply text-emerald-300 border-emerald-700 bg-emerald-500/10;
}
.eg-btn:disabled {
  @apply opacity-50 cursor-not-allowed;
}
.eg-input {
  @apply text-xs bg-gray-900 border border-gray-700 rounded-md px-2 py-1.5 text-gray-200 outline-none;
}
.eg-input:focus {
  @apply border-emerald-600;
}
.eg-tag {
  @apply text-[11px] px-1.5 py-0.5 rounded border;
}
</style>
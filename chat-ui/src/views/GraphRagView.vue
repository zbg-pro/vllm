<template>
  <div class="flex h-full">
    <!-- 侧边栏 -->
    <aside class="w-64 bg-gray-900 flex flex-col border-r border-gray-800 shrink-0">
      <div class="p-4 border-b border-gray-800">
        <h1 class="text-lg font-bold text-emerald-400 flex items-center gap-2">
          <span>🔗</span> GraphRAG
        </h1>
      </div>

      <div class="p-3 border-b border-gray-800">
        <p class="text-xs text-gray-500 px-1 mb-2">选择知识库</p>
        <select
          v-model="selectedKb"
          @change="onKbChange"
          class="w-full bg-gray-800 text-gray-200 text-sm rounded-lg px-3 py-2 border border-gray-700 focus:border-emerald-500 focus:outline-none"
        >
          <option value="">— 请选择 —</option>
          <option v-for="kb in knowledgeStore.knowledgeBases" :key="kb" :value="kb">{{ kb }}</option>
        </select>
      </div>

      <div v-if="store.error" class="m-3 p-3 bg-red-900/30 border border-red-800 rounded-lg text-xs text-red-300">
        {{ store.error }}
        <button @click="store.clearError()" class="float-right text-red-400">✕</button>
      </div>

      <div class="flex-1 min-h-0 overflow-y-auto p-4">
        <div class="text-xs text-gray-600 space-y-3 leading-relaxed">
          <p class="text-gray-500 font-medium">GraphRAG 是什么</p>
          <p>先给知识库做一套「实体卡」：AI 把资料里的人物、组织、事件、时间、地点、术语概念各写一张带简介的卡片。</p>
          <p>提问时系统认出问题在问谁、问什么事，把卡片简介和关联词补进检索词，帮检索找得更全。</p>
          <p class="pt-2 text-gray-700 border-t border-gray-800">注意：抽取依赖本地 Ollama 运行；叙事类资料出人物/事件卡，技术文档出概念/组件卡。建卡并发默认 3，本地模型较慢属正常。</p>
        </div>
      </div>
    </aside>

    <!-- 主区域 -->
    <main class="flex-1 min-h-0 overflow-y-auto bg-gray-950">
      <div v-if="!selectedKb" class="h-full flex items-center justify-center text-gray-600 text-sm">
        ← 请在左侧选择一个知识库
      </div>

      <div v-else class="p-6 max-w-5xl mx-auto space-y-6">

        <!-- ===== Step 1: 抽取实体 ===== -->
        <section class="bg-gray-900 rounded-xl p-5 border border-gray-800">
          <h2 class="text-base font-semibold text-gray-200 mb-4 flex items-center gap-2">
            <span class="bg-emerald-600 text-white w-6 h-6 rounded-full flex items-center justify-center text-xs">1</span>
            抽取实体
          </h2>

          <div class="flex items-end gap-4 mb-2">
            <div>
              <label class="text-xs text-gray-500 block mb-1">LLM 模型</label>
              <input v-model="modelName" class="bg-gray-800 text-gray-200 text-sm rounded-lg px-3 py-2 border border-gray-700 focus:border-emerald-500 focus:outline-none w-40" />
            </div>
            <button
              @click="handleExtract"
              :disabled="store.extracting"
              class="bg-emerald-600 hover:bg-emerald-500 disabled:bg-gray-700 disabled:text-gray-500 text-white text-sm px-4 py-2 rounded-lg transition flex items-center gap-2"
            >
              <svg v-if="store.extracting" class="animate-spin w-4 h-4" fill="none" stroke="currentColor" viewBox="0 0 24 24">
                <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M4 4v5h.582m15.356 2A8.001 8.001 0 004.582 9m0 0H9m11 11v-5h-.581m0 0a8.003 8.003 0 01-15.357-2m15.357 2H15" />
              </svg>
              {{ store.extracting ? '抽取中...' : '🚀 开始抽取' }}
            </button>
            <button
              v-if="store.entities.length > 0"
              @click="handleClear"
              :disabled="store.loading"
              class="bg-gray-800 hover:bg-red-900/50 text-gray-400 hover:text-red-400 text-sm px-4 py-2 rounded-lg border border-gray-700 transition"
            >
              🗑️ 清空
            </button>
          </div>

          <p class="text-[11px] text-gray-500 leading-relaxed mb-3">
            💡 为什么默认 gemma3:4b：实测本机 Ollama 下 qwen3:4b 不守输出格式（会把任务复述进正文，抽 0 个实体），gemma3:4b 实测每块 15 秒、稳定出 JSON；
            本机是 16GB 内存，8B 以上的模型要占 7GB 以上内存，会把系统内存挤爆、速度暴跌，4B 只占约 3GB。
            模型必须已在本机安装（<code class="text-gray-400">ollama list</code> 可查看），也可手动填其他模型试试。
          </p>

          <div v-if="store.extracting && store.progress" class="mt-3 p-3 bg-gray-900/60 border border-gray-800 rounded-lg">
            <div class="flex items-center justify-between text-xs mb-2">
              <span class="text-emerald-400 font-medium">
                {{ phaseLabel(store.progress.phase) }}：第 {{ store.progress.completedChunks }}/{{ store.progress.totalChunks }} 块
              </span>
              <span class="text-gray-500">
                已抽 {{ store.progress.entityCount }} 个实体 · 失败 {{ store.progress.failedChunks }} 块
              </span>
            </div>
            <div class="h-2 bg-gray-800 rounded-full overflow-hidden mb-2">
              <div
                class="h-full bg-emerald-600 rounded-full transition-all duration-500"
                :style="{ width: progressPercent(store.progress) + '%' }"
              ></div>
            </div>
            <div class="flex items-center justify-between text-[11px] text-gray-500">
              <span>已用时 {{ formatMs(store.progress.elapsedMs) }}<template v-if="store.progress.avgMsPerChunk"> · 平均每块 {{ formatMs(store.progress.avgMsPerChunk) }}</template></span>
              <span v-if="etaText(store.progress)">预计剩余 {{ etaText(store.progress) }}</span>
            </div>
            <p class="text-[10px] text-gray-600 leading-relaxed mt-2">
              原理：AI 逐块阅读原文，从每块识别人物/组织/事件/时间/地点/概念并写简介与关联词；全部完成后合并同名实体、写入向量库，聊天页开启 GraphRAG 开关后检索增强才生效。
            </p>
          </div>
          <div v-else-if="store.extracting" class="text-xs text-emerald-400 animate-pulse">
            AI 正在从每个 chunk 抽取实体（人物/组织/事件/时间/地点/概念）...（并发 2 路进行中）
          </div>
          <!-- 抽取结果：成功/失败都给明确反馈，不再只有「共 0 个实体」 -->
          <div
            v-else-if="store.extractReport"
            class="mt-3 p-3 rounded-lg text-xs leading-relaxed"
            :class="store.extractReport.success
              ? 'bg-emerald-900/20 border border-emerald-800 text-emerald-300'
              : 'bg-red-900/30 border border-red-800 text-red-300'"
          >
            {{ store.extractReport.success ? '✅' : '⚠️' }} {{ store.extractReport.message }}
          </div>
          <div v-else-if="store.stats" class="flex flex-wrap gap-3 text-xs">
            <span class="text-gray-500">共 <span class="text-emerald-400 font-medium">{{ store.stats.total }}</span> 个实体</span>
            <span class="text-gray-500">👤 {{ store.stats.person }}</span>
            <span class="text-gray-500">🏛️ {{ store.stats.organization }}</span>
            <span class="text-gray-500">⚔️ {{ store.stats.event }}</span>
            <span class="text-gray-500">🕐 {{ store.stats.time }}</span>
            <span class="text-gray-500">📍 {{ store.stats.place }}</span>
            <span class="text-gray-500">💡 {{ store.stats.concept }}</span>
          </div>
        </section>

        <!-- ===== Step 2: 实体列表（或空状态引导） ===== -->
        <section
          v-if="store.entities.length === 0 && !store.loading"
          class="bg-gray-900 rounded-xl p-8 border border-gray-800 text-center"
        >
          <p class="text-2xl mb-2">🗃️</p>
          <p class="text-sm text-gray-400 mb-2">这个知识库还没有实体卡</p>
          <p class="text-xs text-gray-600 leading-relaxed">
            点上方「开始抽取」，AI 会逐块读资料并生成实体卡片（人物/组织/事件/时间/地点/概念六类）。<br />
            抽取前请确认本地 Ollama 正在运行；卡建好后，在聊天页开启 GraphRAG 开关即可生效。
          </p>
        </section>

        <section v-if="store.entities.length > 0" class="bg-gray-900 rounded-xl p-5 border border-gray-800">
          <h2 class="text-base font-semibold text-gray-200 mb-4 flex items-center gap-2">
            <span class="bg-emerald-600 text-white w-6 h-6 rounded-full flex items-center justify-center text-xs">2</span>
            实体列表
          </h2>

          <!-- 类型过滤 -->
          <div class="flex rounded-lg overflow-hidden border border-gray-700 mb-4 w-fit">
            <button
              v-for="t in typeTabs"
              :key="t.value"
              @click="typeFilter = t.value"
              :class="['px-4 py-2 text-xs transition', typeFilter === t.value ? 'bg-emerald-600 text-white' : 'bg-gray-800 text-gray-400 hover:text-gray-300']"
            >{{ t.label }}</button>
          </div>

          <div class="max-h-96 overflow-y-auto space-y-2">
            <div
              v-for="entity in filteredEntities"
              :key="entity.id"
              class="group flex items-start gap-3 p-3 bg-gray-800/50 rounded-lg hover:bg-gray-800 transition"
            >
              <span class="text-lg shrink-0">{{ typeIcon(entity.type) }}</span>
              <div class="flex-1 min-w-0">
                <div class="flex items-center gap-2">
                  <span class="text-sm text-gray-200 font-medium">{{ entity.name }}</span>
                  <span class="text-xs text-gray-600">{{ typeLabel(entity.type) }}</span>
                </div>
                <p class="text-xs text-gray-500 mt-1">{{ entity.description || '(无描述)' }}</p>
                <p v-if="entity.sourceDocIds && entity.sourceDocIds.length > 0" class="text-xs text-gray-700 mt-1">
                  出现在 {{ entity.sourceDocIds.length }} 个 chunk 中
                </p>
              </div>
              <button
                @click="handleDeleteEntity(entity.id)"
                class="opacity-0 group-hover:opacity-100 text-gray-500 hover:text-red-400 transition shrink-0"
              >
                <svg class="w-4 h-4" fill="none" stroke="currentColor" viewBox="0 0 24 24">
                  <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M19 7l-.867 12.142A2 2 0 0116.138 21H7.862a2 2 0 01-1.995-1.858L5 7m5 4v6m4-6v6m1-10V4a1 1 0 00-1-1h-4a1 1 0 00-1 1v3M4 7h16" />
                </svg>
              </button>
            </div>
          </div>
        </section>

        <!-- ===== Step 3: 查询增强测试 ===== -->
        <section v-if="store.entities.length > 0" class="bg-gray-900 rounded-xl p-5 border border-gray-800">
          <h2 class="text-base font-semibold text-gray-200 mb-4 flex items-center gap-2">
            <span class="bg-blue-600 text-white w-6 h-6 rounded-full flex items-center justify-center text-xs">3</span>
            查询增强测试
          </h2>

          <div class="flex gap-4 mb-4">
            <input
              v-model="enhanceQuestion"
              @keyup.enter="handleEnhance"
              placeholder="输入测试问题，如：朱棣打过哪些仗？"
              class="flex-1 bg-gray-800 text-gray-200 text-sm rounded-lg px-3 py-2 border border-gray-700 focus:border-emerald-500 focus:outline-none"
            />
            <button
              @click="handleEnhance"
              :disabled="store.loading"
              class="bg-blue-600 hover:bg-blue-500 disabled:bg-gray-700 text-white text-sm px-4 py-2 rounded-lg transition"
            >
              🔍 增强
            </button>
          </div>

          <div v-if="store.enhanceResult" class="space-y-3">
            <div>
              <p class="text-xs text-gray-500 mb-2">匹配到的实体：</p>
              <div class="flex flex-wrap gap-2">
                <span
                  v-for="e in store.enhanceResult.matchedEntities"
                  :key="e.name"
                  class="px-3 py-1 bg-emerald-900/40 text-emerald-300 rounded-full text-xs border border-emerald-800"
                >
                  {{ typeIcon(e.type) }} {{ e.name }}
                  <span class="text-gray-500 ml-1">— {{ e.description }}</span>
                </span>
              </div>
            </div>
            <div v-if="store.enhanceResult.enhancedKeywords && store.enhanceResult.enhancedKeywords.length > 0">
              <p class="text-xs text-gray-500 mb-2">增强关键词（可用于补充检索）：</p>
              <div class="flex flex-wrap gap-2">
                <span
                  v-for="kw in store.enhanceResult.enhancedKeywords"
                  :key="kw"
                  class="px-3 py-1 bg-blue-900/40 text-blue-300 rounded-full text-xs border border-blue-800"
                >{{ kw }}</span>
              </div>
            </div>
            <div v-if="store.enhanceResult.matchedEntities && store.enhanceResult.matchedEntities.length === 0"
                 class="text-xs text-gray-600">
              未匹配到任何实体，尝试修改问题或重新抽取。
            </div>
          </div>
        </section>

      </div>
    </main>

    <!-- 重新抽取确认弹层：已有实体卡时先说明「替换 + 备份」再开跑 -->
    <div
      v-if="pendingExtract"
      class="fixed inset-0 z-50 flex items-center justify-center bg-black/60"
      @click.self="pendingExtract = false"
    >
      <div class="bg-gray-900 border border-gray-700 rounded-xl p-5 w-80 shadow-xl">
        <p class="text-sm text-gray-200 mb-1">确认重新抽取实体？</p>
        <p class="text-xs text-gray-500 mb-1 break-all">{{ selectedKb }}</p>
        <p class="text-xs text-gray-600 mb-4 leading-relaxed">
          将替换现有 {{ store.entities.length }} 个实体卡（旧卡自动备份，保留最近 3 份）；
          向量库里的旧实体集合会先删后建，新旧两代不会混杂。预计 5-15 分钟，可在进度条查看。
        </p>
        <div class="flex gap-2 justify-end">
          <button
            @click="pendingExtract = false"
            class="px-3 py-1.5 rounded-lg text-xs bg-gray-800 text-gray-400 hover:bg-gray-700 transition"
          >取消</button>
          <button
            @click="confirmExtract"
            class="px-3 py-1.5 rounded-lg text-xs bg-emerald-600 text-white hover:bg-emerald-500 transition"
          >确认重抽</button>
        </div>
      </div>
    </div>

    <!-- 清空确认弹层 -->
    <div
      v-if="pendingClear"
      class="fixed inset-0 z-50 flex items-center justify-center bg-black/60"
      @click.self="pendingClear = false"
    >
      <div class="bg-gray-900 border border-gray-700 rounded-xl p-5 w-80 shadow-xl">
        <p class="text-sm text-gray-200 mb-1">确认清空实体卡？</p>
        <p class="text-xs text-gray-500 mb-1 break-all">{{ selectedKb }}</p>
        <p class="text-xs text-gray-600 mb-4">
          同时删除磁盘实体卡与向量库里的实体集合，检索增强立即失效。
        </p>
        <div class="flex gap-2 justify-end">
          <button
            @click="pendingClear = false"
            class="px-3 py-1.5 rounded-lg text-xs bg-gray-800 text-gray-400 hover:bg-gray-700 transition"
          >取消</button>
          <button
            @click="confirmClear"
            class="px-3 py-1.5 rounded-lg text-xs bg-red-600 text-white hover:bg-red-500 transition"
          >确认清空</button>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import { useGraphRagStore } from '../stores/graphRag'
import { useKnowledgeStore } from '../stores/knowledge'

const store = useGraphRagStore()
const knowledgeStore = useKnowledgeStore()

const selectedKb = ref('')
const modelName = ref('gemma3:4b')
const typeFilter = ref('')
const enhanceQuestion = ref('')
const pendingClear = ref(false)
/** 重抽确认：已有实体卡时先弹层说明「替换 + 备份」 */
const pendingExtract = ref(false)

// ===== 抽取进度辅助（与评估页同款）=====
function phaseLabel(phase) {
  switch (phase) {
    case 'RUNNING': return '正在逐块抽取'
    case 'MERGING': return '正在合并同名实体'
    case 'INDEXING': return '正在写入向量库'
    case 'DONE': return '已完成'
    case 'FAILED': return '已失败'
    default: return phase || '进行中'
  }
}

function progressPercent(p) {
  if (!p || !p.totalChunks) return 0
  return Math.min(100, Math.round((p.completedChunks / p.totalChunks) * 100))
}

function formatMs(ms) {
  if (ms == null) return ''
  if (ms < 1000) return ms + 'ms'
  const s = ms / 1000
  if (s < 60) return s.toFixed(1) + '秒'
  const m = Math.floor(s / 60)
  return m + '分' + Math.round(s % 60) + '秒'
}

function etaText(p) {
  if (!p || !p.completedChunks || !p.totalChunks || p.phase === 'DONE' || p.phase === 'FAILED') return ''
  const remain = p.totalChunks - p.completedChunks
  if (remain <= 0) return ''
  const etaMs = (p.elapsedMs / p.completedChunks) * remain
  return formatMs(etaMs)
}

const typeTabs = [
  { label: '全部', value: '' },
  { label: '👤 人物', value: 'PERSON' },
  { label: '🏛️ 组织', value: 'ORGANIZATION' },
  { label: '⚔️ 事件', value: 'EVENT' },
  { label: '🕐 时间', value: 'TIME' },
  { label: '📍 地点', value: 'PLACE' },
  { label: '💡 概念', value: 'CONCEPT' },
]

const filteredEntities = computed(() => {
  if (!typeFilter.value) return store.entities
  return store.entities.filter(e => e.type === typeFilter.value)
})

function typeIcon(type) {
  switch (type) {
    case 'PERSON': return '👤'
    case 'ORGANIZATION': return '🏛️'
    case 'EVENT': return '⚔️'
    case 'TIME': return '🕐'
    case 'PLACE': return '📍'
    case 'CONCEPT': return '💡'
    default: return '❓'
  }
}

function typeLabel(type) {
  switch (type) {
    case 'PERSON': return '人物'
    case 'ORGANIZATION': return '组织'
    case 'EVENT': return '事件'
    case 'TIME': return '时间'
    case 'PLACE': return '地点'
    case 'CONCEPT': return '概念'
    default: return type || '未知'
  }
}

async function onKbChange() {
  if (selectedKb.value) {
    await store.fetchEntities(selectedKb.value)
  }
}

async function handleExtract() {
  if (!selectedKb.value) return
  // 已有实体卡时先确认：重跑会替换现有卡，避免误点白跑十几分钟
  if (store.entities.length > 0) {
    pendingExtract.value = true
    return
  }
  await store.extractEntities(selectedKb.value, modelName.value)
}

async function confirmExtract() {
  pendingExtract.value = false
  if (!selectedKb.value) return
  await store.extractEntities(selectedKb.value, modelName.value)
}

async function handleClear() {
  // 清空确认改用页面内弹层：浏览器可能拦截原生 confirm，导致点了没反应
  pendingClear.value = true
}

async function confirmClear() {
  const kb = selectedKb.value
  pendingClear.value = false
  if (!kb) return
  await store.clearEntities(kb)
}

async function handleDeleteEntity(id) {
  await store.deleteEntity(selectedKb.value, id)
}

async function handleEnhance() {
  if (!enhanceQuestion.value.trim() || !selectedKb.value) return
  await store.enhanceQuery(selectedKb.value, enhanceQuestion.value)
}

onMounted(async () => {
  await knowledgeStore.fetchList()
  await knowledgeStore.fetchStats()
})
</script>

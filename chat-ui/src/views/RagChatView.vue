<template>
  <div class="flex h-full">
    <!-- 侧边栏 -->
    <aside class="w-72 bg-gray-900 flex flex-col border-r border-gray-800 shrink-0">
      <div class="p-4 border-b border-gray-800">
        <div class="flex items-center gap-2">
          <h1 class="text-lg font-bold text-emerald-400 flex items-center gap-2">
            <span>🧠</span> 知识库问答
          </h1>
          <button
            @click="onExportReport"
            :disabled="!store.currentMessages.length || exporting"
            class="ml-auto text-[11px] px-2 py-1 rounded border border-gray-700 text-gray-400 hover:text-emerald-300 hover:border-emerald-700 disabled:opacity-40 disabled:hover:text-gray-400 disabled:hover:border-gray-700 transition"
            title="把当前会话导出为 PDF 报告"
          >{{ exporting ? '导出中…' : '⤓ 导出报告' }}</button>
        </div>
      </div>

      <!-- 模式切换 Tab -->
      <div class="p-3 border-b border-gray-800">
        <div class="flex rounded-lg overflow-hidden border border-gray-700">
          <button
            @click="store.chatMode = 'basic'"
            :class="['flex-1 px-3 py-1.5 text-xs font-medium transition', store.chatMode === 'basic' ? 'bg-emerald-600 text-white' : 'bg-gray-800 text-gray-400 hover:text-gray-300']"
          >🧠 基础 RAG</button>
          <button
            @click="store.chatMode = 'agent'"
            :class="['flex-1 px-3 py-1.5 text-xs font-medium transition', store.chatMode === 'agent' ? 'bg-emerald-600 text-white' : 'bg-gray-800 text-gray-400 hover:text-gray-300']"
          >🤖 智能问答</button>
        </div>
      </div>

      <!-- 会话列表 -->
      <div class="flex-1 min-h-0 overflow-y-auto px-3 py-2">
        <div class="flex items-center justify-between px-3 py-1 sticky top-0 bg-gray-900/95 backdrop-blur z-10">
          <p class="text-xs text-gray-600">对话历史</p>
          <button @click="store.newSession()" class="text-xs text-emerald-500 hover:text-emerald-400">+ 新建</button>
        </div>
        <div
          v-for="s in store.sessions"
          :key="s.id"
          @click="store.switchSession(s.id)"
          class="group flex items-center gap-2 px-3 py-2 rounded-lg cursor-pointer text-sm transition"
          :class="s.id === store.currentSessionId ? 'bg-gray-800 text-white' : 'text-gray-400 hover:bg-gray-800/50 hover:text-gray-200'"
        >
          <span class="truncate flex-1">{{ s.title }}</span>
          <button
            @click.stop="store.deleteSession(s.id)"
            class="opacity-0 group-hover:opacity-100 text-gray-500 hover:text-red-400 transition"
          >
            <svg class="w-3.5 h-3.5" fill="none" stroke="currentColor" viewBox="0 0 24 24">
              <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M6 18L18 6M6 6l12 12" />
            </svg>
          </button>
        </div>
      </div>
      <!-- 设置：底部抽屉，默认收起（知识库 / 模型 / GraphRAG） -->
      <details class="sidebar-settings">
        <summary>⚙ 知识库与模型设置</summary>
        <div class="sidebar-settings-panel space-y-3">
      <!-- GraphRAG 增强开关 -->
      <div class="p-3 border-b border-gray-800">
        <div class="flex items-center justify-between">
          <div>
            <label class="block text-xs text-gray-400 font-medium">🔗 GraphRAG 增强</label>
            <p class="text-xs text-gray-600 mt-0.5">
              {{ store.graphRagEnabled ? '实体语义匹配 → 扩展检索关键词' : '已关闭，仅用原始问题检索' }}
            </p>
          </div>
          <button
            @click="store.graphRagEnabled = !store.graphRagEnabled"
            :class="['relative inline-flex h-6 w-11 items-center rounded-full transition shrink-0', store.graphRagEnabled ? 'bg-emerald-600' : 'bg-gray-700']"
          >
            <span :class="['inline-block h-4 w-4 transform rounded-full bg-white transition', store.graphRagEnabled ? 'translate-x-6' : 'translate-x-1']" />
          </button>
        </div>
      </div>

      <!-- 知识库选择 -->
      <div class="p-3 border-b border-gray-800 space-y-3">
        <div>
          <label class="block text-xs text-gray-500 mb-1">知识库</label>
          <select
            v-model="store.knowledgeBase"
            @change="onKbChange"
            class="w-full bg-gray-800 border border-gray-700 rounded-lg px-3 py-2 text-sm focus:outline-none focus:border-emerald-500"
          >
            <option value="">-- 选择知识库 --</option>
            <option v-for="kb in knowledgeStore.knowledgeBases" :key="kb" :value="kb">{{ kb }}</option>
          </select>
        </div>
        <div>
          <label class="block text-xs text-gray-500 mb-1">检索结果数 Top-K</label>
          <input
            v-model.number="store.topK"
            type="number"
            min="1"
            max="20"
            class="w-full bg-gray-800 border border-gray-700 rounded-lg px-3 py-2 text-sm focus:outline-none focus:border-emerald-500"
          />
        </div>
        <div v-if="store.chatMode === 'basic'">
          <label class="block text-xs text-gray-500 mb-1">检索策略</label>
          <select
            v-model="store.retrievalStrategy"
            class="w-full bg-gray-800 border border-gray-700 rounded-lg px-3 py-2 text-sm focus:outline-none focus:border-emerald-500"
          >
            <option value="hybrid">混合检索 (Hybrid - Dense+BM25+RRF)</option>
            <option value="dense">向量语义 (Dense)</option>
            <option value="sparse">关键词 BM25 (Sparse)</option>
          </select>
        </div>
        <div>
          <label class="block text-xs text-gray-500 mb-1">LLM 提供商（对话用）</label>
          <select
            v-model="chatStore.provider"
            class="w-full bg-gray-800 border border-gray-700 rounded-lg px-3 py-2 text-sm focus:outline-none focus:border-emerald-500"
          >
            <option value="qwen">通义千问</option>
            <option value="ollama">ollama-local</option>
            <option value="deepseek">DeepSeek</option>
            <option value="openai">OpenAI</option>
            <option value="opencode">OpenCode Go</option>
          </select>
        </div>
        <div>
          <label class="block text-xs text-gray-500 mb-1">LLM 模型</label>
          <select
            v-model="chatStore.model"
            class="w-full bg-gray-800 border border-gray-700 rounded-lg px-3 py-2 text-sm focus:outline-none focus:border-emerald-500"
          >
            <option value="">默认 ({{ ragDefaultModelLabel }})</option>
            <option v-if="ragModelsLoading" value="" disabled>加载中...</option>
            <option v-for="m in ragAvailableModels" :key="m.id" :value="m.id">{{ modelLabel(m) }}{{ billingTag(m) }}</option>
          </select>
          <p v-if="ragModelsError" class="text-xs text-amber-400 mt-1">
            {{ ragModelsError }}（使用默认列表）
          </p>
        </div>
        <div>
          <label class="block text-xs text-gray-500 mb-1">Embedding 提供商（语义检索用）</label>
          <select
            v-model="store.embeddingProvider"
            class="w-full bg-gray-800 border border-gray-700 rounded-lg px-3 py-2 text-sm focus:outline-none focus:border-emerald-500"
          >
            <option value="">默认</option>
            <option value="qwen">通义千问</option>
            <option value="ollama">ollama-local</option>
            <option value="openai">OpenAI</option>
            <option value="deepseek">DeepSeek</option>
          </select>
          <p v-if="store.embeddingProvider === 'opencode'" class="text-xs text-yellow-500 mt-1">
            ⚠️ OpenCode 不支持 Embedding API，请选择其他提供商
          </p>
        </div>
        <div>
          <label class="block text-xs text-gray-500 mb-1">Embedding 模型（留空=默认）</label>
          <input
            v-model="store.embeddingModel"
            type="text"
            placeholder="如: text-embedding-v3"
            class="w-full bg-gray-800 border border-gray-700 rounded-lg px-3 py-2 text-sm focus:outline-none focus:border-emerald-500 placeholder-gray-600"
          />
          <p class="text-xs text-gray-600 mt-1">
            本地默认 = ollama 的 bge-m3（1024 维），负责把文字算成向量。聊天模型不能替代它。
          </p>
        </div>
        <div v-if="selectedKbInfo" class="text-xs text-gray-600 space-y-1 p-2 bg-gray-800/50 rounded">
          <p>📊 知识库: <span class="text-gray-400">{{ store.knowledgeBase }}</span></p>
          <p v-if="selectedKbInfo.chunks">分块数: <span class="text-gray-400">{{ selectedKbInfo.chunks }}</span></p>
        </div>
        <div v-if="!store.knowledgeBase" class="text-xs text-gray-600 text-center py-4">
          请先选择知识库，或去<a href="/knowledge" class="text-emerald-500 hover:underline">知识库管理</a>上传文档
        </div>
      </div>
        </div>
      </details>

    </aside>

    <!-- 聊天主区域 -->
    <main class="flex-1 flex flex-col min-w-0">
      <!-- 消息列表 -->
      <div ref="messagesContainer" class="flex-1 min-h-0 overflow-y-auto p-4 space-y-4">
        <div v-if="store.currentMessages.length === 0 && !store.isStreaming" class="flex items-center justify-center h-full">
          <div class="text-center text-gray-600">
            <BrandEmblem slogan="识为谋之本，谋聚则善断，断积成战略" />
            <p class="text-sm mt-3 max-w-md mx-auto">
              {{ store.chatMode === 'agent'
                ? 'Agent 会自主改写查询、多次检索知识库，给出更精准的回答。'
                : '选择知识库后，你的问题会先检索相关知识，再将检索结果作为上下文交给 AI 生成回答。'
              }}
            </p>
            <div class="text-xs text-gray-600 mt-4 p-3 bg-gray-900/50 rounded-lg max-w-md mx-auto space-y-1">
              <p><strong>流程：</strong></p>
              <p>提问 → Embedding 向量化 → 知识库检索(余弦相似度)</p>
              <p>→ 拼接检索结果到 System Prompt → LLM 流式生成回答</p>
            </div>
          </div>
        </div>

        <template v-for="(msg, i) in store.currentMessages" :key="i">
          <!-- 用户消息 -->
          <div v-if="msg.role === 'user'" class="flex justify-end">
            <div class="max-w-[80%]">
              <div class="bg-emerald-600/20 border border-emerald-600/30 rounded-2xl rounded-br-md px-4 py-3">
                <p class="text-sm text-gray-200 whitespace-pre-wrap">{{ msg.content }}</p>
              </div>
              <div class="flex items-center justify-end gap-2 mt-0.5 mr-1">
                <span v-if="msg.time" class="text-xs text-gray-600">{{ msg.time }}</span>
                <button @click="removeMessage(i)" class="text-xs text-gray-600 hover:text-red-400 transition">删除</button>
              </div>
            </div>
          </div>
          <!-- AI 回复 -->
          <div v-else class="flex gap-3">
            <div class="w-8 h-8 bg-gray-800 rounded-lg flex items-center justify-center shrink-0 mt-1">
              <span class="text-sm">🧠</span>
            </div>
            <div class="max-w-[80%] min-w-0">
            <div class="bg-gray-800/80 rounded-2xl rounded-bl-md px-4 py-3">
              <!-- Agent 编排步骤 -->
              <div v-if="msg.toolSteps?.length" class="mb-2 space-y-1">
                <div v-for="(step, si) in msg.toolSteps" :key="si"
                  class="text-xs bg-gray-900/60 rounded-lg p-2 border border-gray-700/50">
                  <div class="flex items-center gap-1.5">
                    <span>{{
                      step.phase === 'search' ? '🔍' :
                      step.phase === 'rewrite' ? '✏️' :
                      step.phase === 'found' ? '✅' :
                      step.phase === 'fallback' ? '⚠️' : '⚙️'
                    }}</span>
                    <span v-if="step.phase === 'search'" class="text-cyan-400">
                      检索{{ step.round === 0 ? '' : ` (第${step.round}轮)` }}：{{ step.query }}
                    </span>
                    <span v-else-if="step.phase === 'rewrite'" class="text-amber-400">
                      改写查询 (第{{ step.round }}轮)
                    </span>
                    <span v-else-if="step.phase === 'found'" class="text-emerald-400">
                      命中{{ step.round === 0 ? '' : ` (第${step.round}轮)` }}：{{ step.resultCount }} 条结果，最高相似度 {{ step.maxSimilarity?.toFixed(3) }}
                    </span>
                    <span v-else-if="step.phase === 'fallback'" class="text-orange-400">
                      {{ step.query }}
                    </span>
                  </div>
                </div>
              </div>
              <!-- 可折叠思考过程 -->
              <details v-if="msg.reasoning" :open="store.isStreaming && i === store.currentMessages.length - 1 && !msg.content" class="mb-2">
                <summary class="text-xs text-purple-400 cursor-pointer hover:text-purple-300 select-none">
                  💭 Thinking...{{ store.isStreaming && i === store.currentMessages.length - 1 && !msg.content ? '' : ' (点击展开)' }}
                </summary>
                <div class="mt-2 p-2 bg-purple-900/10 border border-purple-800/30 rounded-lg text-xs text-gray-500 whitespace-pre-wrap max-h-60 overflow-y-auto">{{ msg.reasoning }}</div>
              </details>
              <!-- 参考来源：编号与回答里的 [参考资料 n] 一一对应 -->
              <details v-if="msg.references?.length" class="mb-2">
                <summary class="text-xs text-emerald-400 cursor-pointer hover:text-emerald-300 select-none">
                  📚 参考来源（{{ msg.references.length }} 条）— 对应回答里的 [参考资料 n]，点击展开
                </summary>
                <div class="mt-2 space-y-1.5">
                  <div v-for="ref in msg.references" :key="ref.index"
                       class="p-2 bg-emerald-900/20 border border-emerald-800/30 rounded-lg">
                    <p class="text-xs text-emerald-300 font-medium">
                      [参考资料 {{ ref.index }}] {{ ref.title || '未命名文档' }}
                      <span class="text-gray-500 font-normal">相关度 {{ (ref.similarity ?? 0).toFixed(2) }}</span>
                    </p>
                    <p class="text-xs text-gray-400 mt-1 leading-relaxed">{{ ref.snippet }}</p>
                  </div>
                </div>
              </details>
              <!-- AI 回答内容 -->
              <div class="markdown-body text-sm" v-html="renderMarkdown(msg.content)"></div>
              <!-- 流式闪烁光标 -->
              <span v-if="store.isStreaming && i === store.currentMessages.length - 1"
                    class="inline-block w-2 h-4 bg-emerald-400 animate-pulse align-middle ml-0.5"></span>
              </div>
              <div class="flex items-center gap-2 mt-1">
                <span v-if="msg.time && !(store.isStreaming && i === store.currentMessages.length - 1)" class="text-xs text-gray-600">{{ msg.time }}</span>
                <button
                  v-if="msg.content && !(store.isStreaming && i === store.currentMessages.length - 1)"
                  @click="openMindmap(msg)"
                  class="text-xs text-gray-600 hover:text-emerald-400 transition"
                  title="把这条回答转成脑图"
                >🧭 脑图</button>
                <button v-if="!(store.isStreaming && i === store.currentMessages.length - 1)" @click="removeMessage(i)" class="text-xs text-gray-600 hover:text-red-400 transition">删除</button>
              </div>
            </div>
          </div>
        </template>

        <!-- 加载指示器 -->
        <div v-if="store.isStreaming && store.currentMessages.length === 0" class="flex items-center gap-3">
          <div class="w-8 h-8 bg-gray-800 rounded-lg flex items-center justify-center shrink-0">
            <span class="text-sm">🧠</span>
          </div>
          <div class="text-sm text-gray-500">
            正在检索知识库... <span class="animate-pulse">▊</span>
          </div>
        </div>
      </div>

      <!-- 输入区域 -->
      <div class="border-t border-gray-800 bg-gray-900/80 backdrop-blur p-4">
        <div v-if="!store.knowledgeBase" class="text-xs text-yellow-500 text-center mb-2">
          ⚠️ 请先在左侧选择一个知识库
        </div>
        <div class="max-w-3xl mx-auto flex gap-3 items-end">
          <textarea
            ref="inputRef"
            v-model="input"
            @keydown.enter.exact="onSend"
            rows="1"
            :placeholder="store.knowledgeBase ? (store.chatMode === 'agent' ? '输入问题，Agent 会自主检索知识库...' : '输入问题，基于知识库生成回答...') : '请先选择知识库'"
            :disabled="store.isStreaming || !store.knowledgeBase"
            class="flex-1 bg-gray-800 border border-gray-700 rounded-xl px-4 py-3 text-sm resize-none focus:outline-none focus:border-emerald-500 placeholder-gray-600 max-h-60 overflow-y-auto leading-relaxed"
          ></textarea>
          <button
            @click="onStopOrSend"
            :disabled="store.isStreaming || !input.trim() || !store.knowledgeBase"
            class="p-3 rounded-xl transition shrink-0"
            :class="store.isStreaming
              ? 'bg-red-600 hover:bg-red-500'
              : 'bg-emerald-600 hover:bg-emerald-500 disabled:bg-gray-700 disabled:text-gray-500'"
          >
            <!-- 发送/停止 -->
            <svg v-if="!store.isStreaming" class="w-5 h-5" fill="none" stroke="currentColor" viewBox="0 0 24 24">
              <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M12 19l9 2-9-18-9 18 9-2zm0 0v-8" />
            </svg>
            <svg v-else class="w-5 h-5" fill="currentColor" viewBox="0 0 24 24">
              <rect x="6" y="6" width="12" height="12" rx="2" />
            </svg>
          </button>
        </div>
      </div>
    </main>
    <MindmapModal
      :open="mindmap.open"
      :markdown="mindmap.text"
      :title="mindmap.title"
      @close="mindmap.open = false"
    />
  </div>
</template>

<script setup>
import { ref, computed, onMounted, nextTick, watch } from 'vue'
import { useKnowledgeStore } from '../stores/knowledge'
import { useRagChatStore } from '../stores/ragChat'
import { useChatStore } from '../stores/chat'
import { useMarkdown } from '../composables/useMarkdown'
import BrandEmblem from '../components/BrandEmblem.vue'
import MindmapModal from '../components/MindmapModal.vue'
import { exportQaReport } from '../composables/usePdfReport'
import { useModels, FALLBACK_MODELS, billingTag, modelLabel } from '../composables/useModels'

const knowledgeStore = useKnowledgeStore()
const store = useRagChatStore()
const chatStore = useChatStore()
const { renderMarkdown } = useMarkdown()

// LLM 模型动态拉取
const { availableModels: ragAvailableModels, modelsLoading: ragModelsLoading, modelsError: ragModelsError } =
  useModels(computed(() => chatStore.provider))
const ragDefaultModelLabel = computed(() => {
  const fb = FALLBACK_MODELS[chatStore.provider]
  return fb && fb.length ? fb[0] : '自动选择'
})

const exporting = ref(false)
const mindmap = ref({ open: false, text: '', title: '' })

function openMindmap(msg) {
  const idx = store.currentMessages.indexOf(msg)
  const question = [...store.currentMessages.slice(0, idx)].reverse().find(m => m.role === 'user')
  mindmap.value = {
    open: true,
    text: msg.content || '',
    title: question?.content?.slice(0, 24) || '回答脑图',
  }
}

async function onExportReport() {
  if (exporting.value || !store.currentMessages.length) return
  exporting.value = true
  try {
    await exportQaReport({
      title: store.currentSession?.title || '知识库问答报告',
      messages: store.currentMessages,
      meta: {
        知识库: store.knowledgeBase,
        检索策略: store.retrievalStrategy,
        'Top-K': store.topK,
        模型: chatStore.model,
      },
    })
  } catch (e) {
    console.error('[export] failed:', e)
    alert('导出失败：' + (e?.message || e))
  } finally {
    exporting.value = false
  }
}

const input = ref('')
const inputRef = ref(null)
const messagesContainer = ref(null)

const selectedKbInfo = computed(() => {
  if (!store.knowledgeBase || !knowledgeStore.stats?.knowledgeBases) return null
  const chunks = knowledgeStore.stats.knowledgeBases[store.knowledgeBase]
  return { chunks }
})

// 输入框自适应高度：内容增多时自动增高，最高 240px，超出后内部滚动
function autoResize() {
  const el = inputRef.value
  if (!el) return
  el.style.height = 'auto'
  el.style.height = Math.min(el.scrollHeight, 240) + 'px'
}

// 监听输入内容变化，DOM 更新后再调整高度（兼容中文输入法等场景）
watch(input, () => nextTick(autoResize))

onMounted(() => {
  knowledgeStore.fetchList()
    .then(() => knowledgeStore.fetchStats())
  autoResize()
  inputRef.value?.focus()
  scrollToBottom()
})

function onKbChange() {
  knowledgeStore.fetchStats()
}

function onSend(e) {
  if (e?.isComposing) return
  const text = input.value.trim()
  if (!text || store.isStreaming || !store.knowledgeBase) return
  input.value = ''
  if (store.chatMode === 'agent') {
    store.sendAgentMessage(text)
  } else {
    store.sendMessage(text)
  }
  scrollToBottom()
}

function onStopOrSend() {
  if (store.isStreaming) return
  const text = input.value.trim()
  if (!text || !store.knowledgeBase) return
  input.value = ''
  if (store.chatMode === 'agent') {
    store.sendAgentMessage(text)
  } else {
    store.sendMessage(text)
  }
  scrollToBottom()
}

function removeMessage(idx) {
  if (!confirm('删除这条消息？')) return
  store.deleteMessage(idx)
}

watch(() => store.currentMessages.length, () => scrollToBottom())

function scrollToBottom() {
  nextTick(() => {
    const el = messagesContainer.value
    if (el) el.scrollTop = el.scrollHeight
  })
}
</script>

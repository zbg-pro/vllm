<template>
  <div class="flex h-full">
    <!-- 侧边栏 -->
    <aside class="w-64 bg-gray-900 flex flex-col border-r border-gray-800 shrink-0">
      <div class="p-4 border-b border-gray-800">
        <h1 class="text-lg font-bold text-emerald-400 flex items-center gap-2">
          <span>📚</span> 知识库
        </h1>
      </div>

      <!-- 刷新 + 统计 -->
      <div class="p-3 border-b border-gray-800">
        <button
          @click="refreshAll"
          :disabled="store.loading"
          class="w-full py-2 px-3 bg-gray-800 hover:bg-gray-700 rounded-lg text-xs text-gray-400 transition flex items-center justify-center gap-2"
        >
          <svg class="w-3.5 h-3.5" :class="{ 'animate-spin': store.loading }" fill="none" stroke="currentColor" viewBox="0 0 24 24">
            <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M4 4v5h.582m15.356 2A8.001 8.001 0 004.582 9m0 0H9m11 11v-5h-.581m0 0a8.003 8.003 0 01-15.357-2m15.357 2H15" />
          </svg>
          刷新知识库
        </button>
        <div v-if="store.stats" class="mt-2 text-xs text-gray-500 space-y-1">
          <div>存储类型: <span :class="store.stats.type === 'qdrant' ? 'text-emerald-400' : 'text-yellow-400'">{{ store.stats.type === 'qdrant' ? 'Qdrant 向量数据库' : '内存 HashMap' }}</span></div>
          <div>知识库: {{ store.stats.totalKbs }} 个</div>
          <div>总分块: {{ store.stats.totalChunks }} 条</div>
        </div>
      </div>

      <!-- 知识库列表 -->
      <div class="flex-1 min-h-0 overflow-y-auto px-3 py-2 space-y-1">
        <p class="text-xs text-gray-600 px-3 py-1">知识库列表</p>
        <EmptyState
          v-if="store.knowledgeBases.length === 0 && !store.loading"
          variant="knowledge"
          title="还没有知识库"
          desc="把 PDF、Word、Excel 或一段文字丢到右侧，几秒后就变成一个可以提问的知识库。"
        />
        <div
          v-for="kb in store.knowledgeBases"
          :key="kb"
          @click="selectedKb = kb"
          class="group flex items-center gap-2 px-3 py-2.5 rounded-lg cursor-pointer text-sm transition"
          :class="kb === selectedKb ? 'bg-gray-800 text-emerald-400' : 'text-gray-400 hover:bg-gray-800/50 hover:text-gray-200'"
        >
          <span class="text-base">📄</span>
          <div class="flex-1 min-w-0">
            <div class="truncate">{{ kb }}</div>
            <div
              v-if="store.stats?.collections?.[kb]"
              class="text-[11px] text-gray-600 truncate"
              :title="'Qdrant 集合名：' + store.stats.collections[kb]"
            >{{ store.stats.collections[kb] }}</div>
          </div>
          <button
            @click.stop="handleDelete(kb)"
            class="opacity-0 group-hover:opacity-100 text-gray-500 hover:text-red-400 transition"
            title="删除知识库"
          >
            <svg class="w-3.5 h-3.5" fill="none" stroke="currentColor" viewBox="0 0 24 24">
              <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M19 7l-.867 12.142A2 2 0 0116.138 21H7.862a2 2 0 01-1.995-1.858L5 7m5 4v6m4-6v6m1-10V4a1 1 0 00-1-1h-4a1 1 0 00-1 1v3M4 7h16" />
            </svg>
          </button>
        </div>
      </div>
    </aside>

    <!-- 主区域 -->
    <main class="flex-1 flex flex-col min-w-0 overflow-hidden">
      <div class="flex-1 min-h-0 overflow-y-auto p-6 space-y-6">

        <!-- 错误提示 -->
        <div v-if="store.error" class="p-3 bg-red-900/30 border border-red-800 rounded-lg text-sm text-red-300 flex items-center gap-2">
          <span>⚠️</span>
          <span class="flex-1">{{ store.error }}</span>
          <button @click="store.clearResults()" class="text-red-400 hover:text-red-300">✕</button>
        </div>

        <!-- 操作结果提示 -->
        <div
          v-if="notice"
          class="p-3 rounded-lg text-sm flex items-center gap-2"
          :class="noticeOk
            ? 'bg-emerald-900/20 border border-emerald-800 text-emerald-300'
            : 'bg-red-900/30 border border-red-800 text-red-300'"
        >
          <span>{{ noticeOk ? '✅' : '⚠️' }}</span>
          <span class="flex-1">{{ notice }}</span>
          <button @click="notice = ''" class="opacity-70 hover:opacity-100">✕</button>
        </div>

        <!-- ===== 上传文档 ===== -->
        <section class="bg-gray-900 rounded-xl p-5 border border-gray-800">
          <h2 class="text-base font-semibold text-gray-200 mb-4 flex items-center gap-2">
            <span>📤</span> 上传文档到知识库
          </h2>

          <!-- 上传方式切换 -->
          <div class="flex gap-2 mb-4">
            <button
              @click="uploadMode = 'text'"
              :class="uploadMode === 'text' ? 'bg-emerald-600 text-white' : 'bg-gray-800 text-gray-400'"
              class="px-3 py-1.5 rounded-lg text-xs font-medium transition"
            >📝 文本粘贴</button>
            <button
              @click="uploadMode = 'file'"
              :class="uploadMode === 'file' ? 'bg-emerald-600 text-white' : 'bg-gray-800 text-gray-400'"
              class="px-3 py-1.5 rounded-lg text-xs font-medium transition"
            >📎 文件上传</button>
          </div>

          <div class="space-y-3">
            <div class="grid grid-cols-2 gap-3">
              <div>
                <label class="block text-xs text-gray-500 mb-1">知识库名称 *</label>
                <input
                  v-model="uploadForm.kb"
                  placeholder="如: mingchao-v1"
                  class="w-full bg-gray-800 border border-gray-700 rounded-lg px-3 py-2 text-sm focus:outline-none focus:border-emerald-500 placeholder-gray-600"
                  list="kb-suggestions"
                />
                <p v-if="uploadForm.kb.trim()" class="text-[11px] mt-1 leading-relaxed" :class="kbNameValid ? 'text-gray-600' : 'text-amber-500'">
                  写入 Qdrant 集合：<span class="font-mono">{{ previewCollection }}</span>
                  <template v-if="!kbNameValid">。中文库名会被编码成不可读的名字，建议改用英文，如 mingchao-v1</template>
                </p>
                <datalist id="kb-suggestions">
                  <option v-for="kb in store.knowledgeBases" :key="kb" :value="kb" />
                </datalist>
              </div>
              <div>
                <label class="block text-xs text-gray-500 mb-1">文档标题</label>
                <input
                  v-model="uploadForm.title"
                  :placeholder="uploadMode === 'file' ? '留空则取文件名' : '如: 交易规则说明'"
                  class="w-full bg-gray-800 border border-gray-700 rounded-lg px-3 py-2 text-sm focus:outline-none focus:border-emerald-500 placeholder-gray-600"
                />
              </div>
            </div>

            <!-- 文本粘贴模式 -->
            <div v-if="uploadMode === 'text'">
              <label class="block text-xs text-gray-500 mb-1">文档内容 *（支持多段落，后端自动分块）</label>
              <textarea
                v-model="uploadForm.content"
                rows="8"
                placeholder="粘贴文档内容...&#10;&#10;支持多段落。后端会将文本按段落+句子拆分。"
                class="w-full bg-gray-800 border border-gray-700 rounded-lg px-3 py-2 text-sm resize-y focus:outline-none focus:border-emerald-500 placeholder-gray-600 min-h-[120px]"
              ></textarea>
            </div>

            <!-- 文件上传模式 -->
            <div v-if="uploadMode === 'file'">
              <label class="block text-xs text-gray-500 mb-1">选择文件 *</label>
              <div
                @click="triggerFileInput"
                @dragover.prevent="isDragging = true"
                @dragleave.prevent="isDragging = false"
                @drop.prevent="handleFileDrop"
                class="border-2 border-dashed rounded-lg p-6 text-center cursor-pointer transition"
                :class="isDragging ? 'border-emerald-500 bg-emerald-900/10' : 'border-gray-700 hover:border-gray-600'"
              >
                <input
                  ref="fileInputRef"
                  type="file"
                  accept=".pdf,.doc,.docx,.xlsx,.xls,.xlsm,.csv,.txt,.md,.markdown,.json,.html,.htm,.png,.jpg,.jpeg,.webp,.bmp,.gif"
                  class="hidden"
                  @change="handleFileSelect"
                />
                <div v-if="!selectedFile" class="text-gray-500">
                  <div class="text-3xl mb-2">📄</div>
                  <p class="text-sm">点击或拖拽文件到此处</p>
                  <p class="text-xs text-gray-600 mt-1">PDF / Word / Excel / CSV / 图片 / TXT / Markdown（最大 50MB）</p>
                  <p class="text-xs text-gray-600">Word、Excel、图片在浏览器本地解析，不上传原文件；PDF 走后端</p>
                </div>
                <div v-else class="text-emerald-400">
                  <div class="text-2xl mb-1">✅</div>
                  <p class="text-sm font-medium">{{ selectedFile.name }}</p>
                  <p class="text-xs text-gray-500 mt-1">{{ formatFileSize(selectedFile.size) }}</p>
                </div>
              </div>

              <!-- 本地解析结果：确认无误再上传 -->
              <div v-if="parsing || parsedText" class="mt-3">
                <div class="flex items-center justify-between mb-1">
                  <label class="text-xs text-gray-500">已解析为纯文本（可修改，改完再上传）</label>
                  <span class="text-[11px]" :class="parseMsg.startsWith('解析失败') ? 'text-red-400' : 'text-gray-600'">
                    {{ parseMsg }}<template v-if="parsedText"> · {{ parsedText.length }} 字</template>
                  </span>
                </div>
                <textarea
                  v-model="parsedText"
                  rows="8"
                  placeholder="解析结果会出现在这里"
                  class="w-full bg-gray-800 border border-gray-700 rounded-lg px-3 py-2 text-sm font-mono focus:outline-none focus:border-emerald-500 placeholder-gray-600"
                ></textarea>
              </div>
            </div>

            <!-- Embedding 模型选择 -->
            <div class="grid grid-cols-2 gap-3">
              <div>
                <label class="block text-xs text-gray-500 mb-1">Embedding 提供商（留空=默认）</label>
                <select
                  v-model="uploadForm.embeddingProvider"
                  class="w-full bg-gray-800 border border-gray-700 rounded-lg px-3 py-2 text-sm focus:outline-none focus:border-emerald-500"
                >
                  <option value="">默认</option>
                  <option value="qwen">通义千问</option>
                  <option value="ollama">ollama-local</option>
                  <option value="openai">OpenAI</option>
                  <option value="deepseek">DeepSeek</option>
                </select>
              </div>
              <div>
                <label class="block text-xs text-gray-500 mb-1">Embedding 模型（留空=默认）</label>
                <input
                  v-model="uploadForm.embeddingModel"
                  placeholder="如: text-embedding-v3"
                  class="w-full bg-gray-800 border border-gray-700 rounded-lg px-3 py-2 text-sm focus:outline-none focus:border-emerald-500 placeholder-gray-600"
                />
              </div>
            </div>
            <p class="text-xs text-gray-600">
              本地默认 = ollama 的 bge-m3（1024 维），负责把文字算成向量用于语义检索。切块由本地代码完成，和模型无关；算向量只有 embedding 模型能做，聊天模型不能替代。
            </p>

            <div class="flex items-center gap-3">
              <button
                v-if="uploadMode === 'text'"
                @click="handleUpload"
                :disabled="!uploadForm.kb.trim() || !uploadForm.content.trim() || store.loading"
                class="py-2 px-6 bg-emerald-600 hover:bg-emerald-500 disabled:bg-gray-700 disabled:text-gray-500 rounded-lg text-sm font-medium transition"
              >
                {{ store.loading ? '上传中...' : '上传到知识库' }}
              </button>
              <button
                v-if="uploadMode === 'file'"
                @click="handleFileUpload"
                :disabled="!uploadForm.kb.trim() || !selectedFile || parsing || (canParseLocally(selectedFile.name) && !parsedText.trim()) || store.loading"
                class="py-2 px-6 bg-emerald-600 hover:bg-emerald-500 disabled:bg-gray-700 disabled:text-gray-500 rounded-lg text-sm font-medium transition"
              >
                {{ store.loading ? '上传解析中...' : parsedText ? '上传解析结果到知识库' : '上传文件到知识库' }}
              </button>
              <div class="text-xs text-gray-600">
                {{ uploadMode === 'file'
                  ? (parsedText ? '本地解析结果先分块+向量化（原文件不上传）' : '文件先解析为纯文本，再分块+向量化')
                  : '支持多提供商 Embedding 模型切换' }}
              </div>
            </div>
          </div>
        </section>

        <!-- ===== 语义检索 ===== -->
        <section class="bg-gray-900 rounded-xl p-5 border border-gray-800">
          <h2 class="text-base font-semibold text-gray-200 mb-4 flex items-center gap-2">
            <span>🔍</span> 语义检索
          </h2>

          <div class="flex gap-3 mb-4 flex-wrap">
            <select
              v-model="searchForm.kb"
              class="bg-gray-800 border border-gray-700 rounded-lg px-3 py-2 text-sm focus:outline-none focus:border-emerald-500"
            >
              <option value="">-- 选择知识库 --</option>
              <option v-for="kb in store.knowledgeBases" :key="kb" :value="kb">{{ kb }}</option>
            </select>
            <input
              v-model="searchForm.query"
              @keydown.enter="handleSearch"
              placeholder="输入查询内容，如: 如何设置止损"
              class="flex-1 bg-gray-800 border border-gray-700 rounded-lg px-3 py-2 text-sm focus:outline-none focus:border-emerald-500 placeholder-gray-600"
            />
            <input
              v-model.number="searchForm.topK"
              type="number"
              min="1"
              max="20"
              title="返回结果数"
              class="w-16 bg-gray-800 border border-gray-700 rounded-lg px-2 py-2 text-sm text-center focus:outline-none focus:border-emerald-500"
            />
            <button
              @click="handleSearch"
              :disabled="!searchForm.kb || !searchForm.query.trim() || store.loading"
              class="py-2 px-4 bg-blue-600 hover:bg-blue-500 disabled:bg-gray-700 disabled:text-gray-500 rounded-lg text-sm font-medium transition"
            >
              检索
            </button>
          </div>
          <!-- Embedding 模型选择（检索时） -->
          <div class="flex gap-3 mb-4">
            <select
              v-model="searchForm.embeddingProvider"
              class="bg-gray-800 border border-gray-700 rounded-lg px-3 py-2 text-sm focus:outline-none focus:border-emerald-500"
            >
              <option value="">Embedding: 默认提供商</option>
              <option value="qwen">通义千问</option>
              <option value="ollama">ollama-local</option>
              <option value="openai">OpenAI</option>
              <option value="deepseek">DeepSeek</option>
            </select>
            <input
              v-model="searchForm.embeddingModel"
              placeholder="Embedding 模型（留空=默认）"
              class="w-48 bg-gray-800 border border-gray-700 rounded-lg px-3 py-2 text-sm focus:outline-none focus:border-emerald-500 placeholder-gray-600"
            />
          </div>

          <!-- 检索结果 -->
          <div v-if="store.searchResults.length > 0" class="space-y-3">
            <p class="text-xs text-gray-500">
              查询: "{{ store.lastSearchQuery }}" 匹配 {{ store.searchResults.length }} 条结果
              （余弦相似度，值越接近 1 越相关）
            </p>
            <div
              v-for="(r, i) in store.searchResults"
              :key="r.id"
              class="p-3 bg-gray-800/60 rounded-lg border border-gray-700/50"
            >
              <div class="flex items-center justify-between mb-2">
                <span class="text-xs text-emerald-400 font-medium">#{{ i + 1 }} {{ r.title }}</span>
                <span class="text-xs px-2 py-0.5 rounded-full"
                      :class="r.similarity >= 0.7 ? 'bg-green-900/50 text-green-300' : r.similarity >= 0.5 ? 'bg-yellow-900/50 text-yellow-300' : 'bg-gray-700 text-gray-400'">
                  相似度 {{ r.similarity }}
                </span>
              </div>
              <p class="text-sm text-gray-300 whitespace-pre-wrap leading-relaxed">{{ r.content }}</p>
              <div class="text-xs text-gray-600 mt-1">chunk #{{ r.chunkIndex }}</div>
            </div>
          </div>
          <div v-else-if="store.lastSearchQuery && !store.loading" class="text-sm text-gray-500 text-center py-4">
            未找到相关结果
          </div>
        </section>

        <!-- ===== 架构说明 ===== -->
        <section class="bg-gray-900 rounded-xl p-5 border border-gray-800">
          <h2 class="text-base font-semibold text-gray-200 mb-3 flex items-center gap-2">
            <span>💡</span> RAG 架构说明
          </h2>
          <div class="text-xs text-gray-500 space-y-2 leading-relaxed">
            <p><strong class="text-gray-400">数据流：</strong></p>
            <p>1️⃣ <strong>上传</strong>：文件(Tika解析)/文本 → 分块(段落+句子+overlap) → Embedding(向量化) → VectorStore</p>
            <p>2️⃣ <strong>检索</strong>：查询文本 → Embedding → 余弦相似度匹配 → 返回 TopK 相关分块</p>
            <p>3️⃣ <strong>RAG 聊天</strong>：检索结果作为上下文 → 拼接 System Prompt → LLM 生成回答</p>
              <div class="mt-2 p-2 bg-gray-800/50 rounded">
                <p><strong class="text-gray-400">文件解析：</strong> Apache Tika 支持 PDF / Word / HTML / TXT / Markdown</p>
                <p><strong class="text-gray-400">Embedding 提供商：</strong> 支持 OpenAI / 通义千问 / DeepSeek 切换</p>
                <p><strong class="text-gray-400">分块策略：</strong> 1200字符/块（~800 token），200字符重叠，参数可配置</p>
              </div>
          </div>
        </section>

      </div>
    </main>

    <!-- 删除确认弹层 -->
    <div
      v-if="pendingDelete"
      class="fixed inset-0 z-50 flex items-center justify-center bg-black/60"
      @click.self="pendingDelete = ''"
    >
      <div class="bg-gray-900 border border-gray-700 rounded-xl p-5 w-80 shadow-xl">
        <p class="text-sm text-gray-200 mb-1">确认删除知识库？</p>
        <p class="text-xs text-gray-500 mb-1 break-all">{{ pendingDelete }}</p>
        <p class="text-xs text-gray-600 mb-4">
          同时删除 Qdrant 集合与 BM25 索引，不可恢复。
        </p>
        <div class="flex gap-2 justify-end">
          <button
            @click="pendingDelete = ''"
            :disabled="deleting"
            class="px-3 py-1.5 rounded-lg text-xs bg-gray-800 text-gray-400 hover:bg-gray-700 transition"
          >取消</button>
          <button
            @click="confirmDelete"
            :disabled="deleting"
            class="px-3 py-1.5 rounded-lg text-xs bg-red-600 text-white hover:bg-red-500 disabled:opacity-50 transition"
          >{{ deleting ? '删除中...' : '确认删除' }}</button>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted } from 'vue'
import { useKnowledgeStore } from '../stores/knowledge'
import { canParseLocally, parseFileToText, localParseHint } from '../utils/parseFile'
import EmptyState from '../components/EmptyState.vue'

const store = useKnowledgeStore()

const selectedKb = ref('')
const uploadMode = ref('text')
const selectedFile = ref(null)
/** 浏览器本地解析出来的纯文本（docx/Excel/图片/KV 文本），非空时走文字上传接口 */
const parsedText = ref('')
const parsing = ref(false)
const parseMsg = ref('')
const isDragging = ref(false)
const fileInputRef = ref(null)
const uploadForm = reactive({ kb: '', title: '', content: '', embeddingProvider: '', embeddingModel: '' })
const searchForm = reactive({ kb: '', query: '', topK: 5, embeddingProvider: '', embeddingModel: '' })

// 与后端 QdrantVectorStore.toCollectionName 保持同一规则：ASCII 原名，其余 Base64URL
const kbNameValid = computed(() => /^[a-zA-Z0-9_-]+$/.test(uploadForm.kb.trim()))

const previewCollection = computed(() => {
  const kb = uploadForm.kb.trim()
  if (!kb) return ''
  if (/^[a-zA-Z0-9_-]+$/.test(kb)) return 'kb_' + kb
  const bytes = new TextEncoder().encode(kb)
  let bin = ''
  bytes.forEach((b) => { bin += String.fromCharCode(b) })
  const b64 = btoa(bin).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')
  return 'kb_b64_' + b64
})

onMounted(() => {
  refreshAll()
})

function refreshAll() {
  store.clearResults()
  Promise.all([store.fetchList(), store.fetchStats()])
}

async function handleUpload() {
  const result = await store.upload(
    uploadForm.kb.trim(),
    uploadForm.title.trim() || '未命名文档',
    uploadForm.content.trim(),
    uploadForm.embeddingProvider || undefined,
    uploadForm.embeddingModel || undefined
  )
  if (result) {
    uploadForm.content = ''
    selectedKb.value = uploadForm.kb
    uploadForm.title = ''
  }
}

// ===== 文件上传相关 =====

function triggerFileInput() {
  fileInputRef.value?.click()
}

function handleFileSelect(e) {
  const file = e.target.files[0]
  if (file) handleFile(file)
}

function handleFileDrop(e) {
  isDragging.value = false
  const file = e.dataTransfer.files[0]
  if (file) handleFile(file)
}

/** 选中文件后：能前端解析的立刻解析（后端零改动），其余保持走后端 */
async function handleFile(file) {
  selectedFile.value = file
  parsedText.value = ''
  parseMsg.value = ''
  if (!canParseLocally(file.name)) {
    parseMsg.value = 'PDF / 图片等格式由后端解析'
    return
  }
  parsing.value = true
  try {
    const { text, title } = await parseFileToText(file, (m) => { parseMsg.value = m })
    parsedText.value = (text || '').trim()
    if (!uploadForm.title.trim() && title) uploadForm.title = title
    parseMsg.value = parsedText.value
      ? localParseHint(file.name)
      : '解析结果为空：可能是图片没文字或空文档'
  } catch (err) {
    parsedText.value = ''
    parseMsg.value = '解析失败：' + err.message
  } finally {
    parsing.value = false
  }
}

function formatFileSize(bytes) {
  if (bytes < 1024) return bytes + ' B'
  if (bytes < 1024 * 1024) return (bytes / 1024).toFixed(1) + ' KB'
  return (bytes / 1024 / 1024).toFixed(1) + ' MB'
}

async function handleFileUpload() {
  if (!selectedFile.value) return
  // 本地已解析出文本：走原来的文字接口，原文件不离开浏览器
  if (parsedText.value.trim()) {
    const result = await store.upload(
      uploadForm.kb.trim(),
      uploadForm.title.trim() || selectedFile.value.name,
      parsedText.value.trim(),
      uploadForm.embeddingProvider || undefined,
      uploadForm.embeddingModel || undefined
    )
    if (result) {
      parsedText.value = ''
      parseMsg.value = ''
      selectedFile.value = null
      uploadForm.title = ''
      selectedKb.value = uploadForm.kb
      if (fileInputRef.value) fileInputRef.value.value = ''
    }
    return
  }
  const result = await store.uploadFile(
    uploadForm.kb.trim(),
    selectedFile.value,
    uploadForm.title.trim() || undefined,
    uploadForm.embeddingProvider || undefined,
    uploadForm.embeddingModel || undefined
  )
  if (result) {
    selectedFile.value = null
    parsedText.value = ''
    parseMsg.value = ''
    selectedKb.value = uploadForm.kb
    if (fileInputRef.value) fileInputRef.value.value = ''
  }
}

async function handleSearch() {
  if (!searchForm.kb || !searchForm.query.trim()) return
  await store.search(
    searchForm.kb,
    searchForm.query.trim(),
    searchForm.topK,
    0.3,
    searchForm.embeddingProvider || undefined,
    searchForm.embeddingModel || undefined
  )
}

// 删除确认改用页面内弹层：浏览器原生 confirm 可能被拦截或静默返回 false，
// 表现就是点垃圾桶图标毫无反应、也不会发请求。
const pendingDelete = ref('')
const deleting = ref(false)
const notice = ref('')
const noticeOk = computed(() => notice.value.startsWith('已删除'))

function handleDelete(kb) {
  notice.value = ''
  pendingDelete.value = kb
}

async function confirmDelete() {
  const kb = pendingDelete.value
  if (!kb) return
  deleting.value = true
  const ok = await store.remove(kb)
  deleting.value = false
  pendingDelete.value = ''
  notice.value = ok
    ? `已删除知识库「${kb}」`
    : `删除「${kb}」失败：${store.error || '后端未执行删除'}`
  if (ok && selectedKb.value === kb) selectedKb.value = ''
}
</script>

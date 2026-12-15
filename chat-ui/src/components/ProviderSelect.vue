<template>
  <div class="space-y-3">
    <!-- 模板选择 -->
    <div>
      <label class="text-xs text-gray-500 mb-1 block">Prompt 模板</label>
      <select
        v-model="selectedTemplateId"
        @change="onTemplateChange"
        @focus="store.loadTemplates()"
        class="w-full bg-gray-800 border border-gray-700 rounded-lg px-3 py-1.5 text-sm focus:outline-none focus:border-emerald-500"
      >
        <option value="">自定义</option>
        <optgroup v-for="group in templateGroups" :key="group.category" :label="group.category">
          <option v-for="t in group.templates" :key="t.id" :value="t.id">
            {{ t.name }}
          </option>
        </optgroup>
      </select>
    </div>

    <!-- 提供商 -->
    <div>
      <label class="text-xs text-gray-500 mb-1 block">AI 提供商</label>
      <select
        v-model="store.provider"
        class="w-full bg-gray-800 border border-gray-700 rounded-lg px-3 py-1.5 text-sm focus:outline-none focus:border-emerald-500"
      >
        <option value="">默认</option>
        <option value="openai">OpenAI</option>
        <option value="deepseek">DeepSeek</option>
        <option value="qwen">通义千问</option>
        <option value="opencode">opencode</option>
        <option value="ollama">ollama-local</option>
      </select>
    </div>

    <!-- 模型 -->
    <div>
      <label class="text-xs text-gray-500 mb-1 block">模型</label>
      <select
        v-model="store.model"
        class="w-full bg-gray-800 border border-gray-700 rounded-lg px-3 py-1.5 text-sm focus:outline-none focus:border-emerald-500"
      >
        <option value="">默认 ({{ defaultModelLabel }})</option>
        <option v-if="modelsLoading" value="" disabled>加载中...</option>
        <option v-for="m in availableModels" :key="m.id" :value="m.id">{{ modelLabel(m) }}{{ billingTag(m) }}</option>
      </select>
      <p v-if="modelsError" class="text-xs text-amber-400 mt-1">
        {{ modelsError }}（使用配置文件默认列表）
      </p>
    </div>

    <!-- System Prompt -->
    <div>
      <label class="text-xs text-gray-500 mb-1 block">
        System Prompt
        <span v-if="store.templateId" class="text-emerald-400 ml-1">
          (模板: {{ selectedTemplateName }})
        </span>
      </label>
      <textarea
        v-model="store.systemPrompt"
        rows="3"
        placeholder="系统提示词 (可选，选择模板后自动填充)"
        class="w-full bg-gray-800 border border-gray-700 rounded-lg px-3 py-1.5 text-sm focus:outline-none focus:border-emerald-500 placeholder-gray-600 resize-none"
      ></textarea>
      <p v-if="hasVariables" class="text-xs text-amber-400 mt-1">
        此模板含变量 ({{ variableNames }})，请将 <code class="text-amber-300">$&#123;变量名&#125;</code> 替换为实际值
      </p>
    </div>
  </div>
</template>

<script setup>
import { ref, computed } from 'vue'
import { useChatStore } from '../stores/chat'
import { useModels, FALLBACK_MODELS, billingTag, modelLabel } from '../composables/useModels'

const store = useChatStore()
const selectedTemplateId = ref(store.templateId || '')

// 模型动态拉取（provider 变化时自动刷新）
const { availableModels, modelsLoading, modelsError } = useModels(
  computed(() => store.provider)
)
const defaultModelLabel = computed(() => {
  const fb = FALLBACK_MODELS[store.provider]
  return fb && fb.length ? fb[0] : '自动选择'
})

/** 按分类分组的模板列表 */
const templateGroups = computed(() => {
  const groups = {}
  for (const t of store.templates) {
    const cat = t.category || '其他'
    if (!groups[cat]) groups[cat] = []
    groups[cat].push(t)
  }
  return Object.entries(groups).map(([category, templates]) => ({ category, templates }))
})

const selectedTemplateName = computed(() => {
  const t = store.templates.find(t => t.id === store.templateId)
  return t ? t.name : ''
})

const hasVariables = computed(() => {
  const t = store.templates.find(t => t.id === store.templateId)
  return t && t.variables && t.variables.length > 0
})

const variableNames = computed(() => {
  const t = store.templates.find(t => t.id === store.templateId)
  return t && t.variables ? t.variables.join(', ') : ''
})

function onTemplateChange() {
  store.selectTemplate(selectedTemplateId.value)
}
</script>

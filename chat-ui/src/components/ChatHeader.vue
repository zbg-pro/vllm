<template>
  <header class="h-12 bg-gray-900 border-b border-gray-800 flex items-center px-4 shrink-0">
    <button @click="store.showSidebar = !store.showSidebar" class="md:hidden mr-3 text-gray-400 hover:text-white">
      <svg class="w-5 h-5" fill="none" stroke="currentColor" viewBox="0 0 24 24">
        <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M4 6h16M4 12h16M4 18h16" />
      </svg>
    </button>
    <span class="text-sm text-gray-400 truncate">
      {{ store.currentSession?.title || '新对话' }}
      <span v-if="store.provider || store.model" class="text-gray-600 ml-2">
        {{ store.provider }}{{ store.model ? '/' + store.model : '' }}
      </span>
    </span>
    <div class="ml-auto flex items-center gap-2">
      <!-- 思考模式开关（仅 qwen3 系列显示） -->
      <button
        v-if="isThinkingModel"
        @click="store.thinkingEnabled = !store.thinkingEnabled"
        :class="['text-xs px-2 py-1 rounded border transition flex items-center gap-1',
                 store.thinkingEnabled
                   ? 'bg-purple-600/30 border-purple-500/50 text-purple-400'
                   : 'bg-gray-800 border-gray-700 text-gray-500']"
        :title="store.thinkingEnabled ? '思考模式已开启（模型会先思考再回答，更慢但可能更好）' : '思考模式已关闭（直接回答，更快）'"
      >
        {{ store.thinkingEnabled ? '🧠 思考中' : '⚡ 直答' }}
      </button>
      <router-link to="/agent" class="text-xs text-emerald-500 hover:text-emerald-400 px-2 py-1 rounded border border-emerald-700/50">🤖 Agent</router-link>
      <ConnectionStatus />
    </div>
  </header>
</template>

<script setup>
import { computed } from 'vue'
import { useChatStore } from '../stores/chat'
import ConnectionStatus from './ConnectionStatus.vue'
const store = useChatStore()

const isThinkingModel = computed(() => {
  const model = store.model || ''
  return model.includes('qwen3') || model.includes('qwen3.5')
})
</script>
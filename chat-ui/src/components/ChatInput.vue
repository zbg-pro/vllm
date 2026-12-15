<template>
  <div class="border-t border-gray-800 bg-gray-900 p-4 shrink-0">
    <div class="max-w-3xl mx-auto">
      <!-- 错误提示 -->
      <div v-if="store.lastError" class="mb-3 px-3 py-2 bg-red-900/50 border border-red-800 rounded-lg text-sm text-red-300 flex items-center gap-2">
        <span>⚠️</span>
        <span class="flex-1">{{ store.lastError }}</span>
        <button @click="store.clearError()" class="text-red-400 hover:text-red-300">✕</button>
      </div>

      <div class="flex gap-3 items-end">
        <textarea
          ref="inputRef"
          v-model="input"
          @keydown.enter.exact="onSend"
          rows="1"
          placeholder="输入消息，Enter 发送，Shift+Enter 换行..."
          class="flex-1 bg-gray-800 border border-gray-700 rounded-xl px-4 py-3 text-sm resize-none focus:outline-none focus:border-emerald-500 placeholder-gray-600 max-h-60 overflow-y-auto leading-relaxed"
          :disabled="store.isStreaming"
        ></textarea>
        <button
          @click="onStopOrSend"
          :disabled="!store.isStreaming && !input.trim()"
          class="p-3 rounded-xl transition shrink-0"
          :class="store.isStreaming
            ? 'bg-red-600 hover:bg-red-500'
            : 'bg-emerald-600 hover:bg-emerald-500 disabled:bg-gray-700 disabled:text-gray-500'"
        >
          <svg v-if="!store.isStreaming" class="w-5 h-5" fill="none" stroke="currentColor" viewBox="0 0 24 24">
            <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M12 19l9 2-9-18-9 18 9-2zm0 0v-8" />
          </svg>
          <svg v-else class="w-5 h-5" fill="currentColor" viewBox="0 0 24 24">
            <rect x="6" y="6" width="12" height="12" rx="2" />
          </svg>
        </button>
      </div>
      <p class="text-xs text-gray-600 mt-2 text-center">
        BitV AI · SSE 流式输出 · Vue 3 + Vite + Tailwind
      </p>
    </div>
  </div>
</template>

<script setup>
import { ref, watch, nextTick, onMounted } from 'vue'
import { useChatStore } from '../stores/chat'

const store = useChatStore()
const input = ref('')
const inputRef = ref(null)

// 输入框自适应高度：内容增多时自动增高，最高 240px，超出后内部滚动
function autoResize() {
  const el = inputRef.value
  if (!el) return
  el.style.height = 'auto'
  el.style.height = Math.min(el.scrollHeight, 240) + 'px'
}

// 监听输入内容变化，DOM 更新后再调整高度（兼容中文输入法等场景）
watch(input, () => nextTick(autoResize))

function onSend(e) {
  if (e?.shiftKey) return
  if (e?.isComposing) return
  const text = input.value.trim()
  if (!text) return
  input.value = ''
  store.send(text)
}

function onStopOrSend() {
  if (store.isStreaming) {
    store.stopStream()
  } else {
    const text = input.value.trim()
    if (!text) return
    input.value = ''
    store.send(text)
  }
}

onMounted(() => {
  autoResize()
  inputRef.value?.focus()
})
</script>
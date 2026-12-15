<template>
  <div
    class="chat-msg flex gap-3 group"
    :class="msg.role === 'user' ? 'justify-end' : 'justify-start'"
  >
    <div v-if="msg.role === 'assistant'" class="w-8 h-8 rounded-lg bg-emerald-600/20 flex items-center justify-center text-sm shrink-0">
      🤖
    </div>
    <div class="max-w-[80%] min-w-0">
      <div
        class="rounded-2xl px-4 py-3 break-words text-sm"
        :class="msg.role === 'user'
          ? 'bg-emerald-600 text-white rounded-br-md'
          : 'bg-gray-800 text-gray-200 rounded-bl-md'"
      >
        <div
          v-if="msg.role === 'assistant'"
          class="markdown-body"
          v-html="renderMarkdown(msg.content || '')"
        ></div>
        <div v-else class="whitespace-pre-wrap">{{ msg.content }}</div>
        <span
          v-if="msg.role === 'assistant' && isLast && isStreaming && msg.content"
          class="typing-cursor"
        ></span>
      </div>
      <div
        class="flex items-center gap-2 mt-1 px-1"
        :class="msg.role === 'user' ? 'justify-end' : 'justify-start'"
      >
        <span v-if="msg.time" class="text-[11px] text-gray-600">{{ msg.time }}</span>
        <button
          v-if="msg.role === 'assistant' && msg.content && !isStreaming"
          @click="mindmapOpen = true"
          title="把这条回答转成脑图"
          class="text-[11px] text-gray-600 hover:text-emerald-400 transition"
        >🧭 脑图</button>
        <button
          @click="$emit('delete')"
          title="删除这条消息"
          class="text-[11px] text-gray-600 hover:text-red-400 transition"
        >删除</button>
      </div>
    </div>
    <div v-if="msg.role === 'user'" class="w-8 h-8 rounded-lg bg-gray-700 flex items-center justify-center text-sm shrink-0">
      👤
    </div>

    <MindmapModal :open="mindmapOpen" :markdown="msg.content || ''" @close="mindmapOpen = false" />
  </div>
</template>

<script setup>
import { computed, ref } from 'vue'
import MindmapModal from './MindmapModal.vue'
import { useMarkdown } from '../composables/useMarkdown'
import { useChatStore } from '../stores/chat'

const { renderMarkdown } = useMarkdown()
const store = useChatStore()

defineProps({
  msg: { type: Object, required: true },
  isLast: { type: Boolean, default: false },
})

defineEmits(['delete'])

const isStreaming = computed(() => store.isStreaming)
const mindmapOpen = ref(false)
</script>

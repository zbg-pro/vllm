<template>
  <div ref="messagesContainer" class="flex-1 min-h-0 overflow-y-auto p-4 space-y-4" style="overflow-anchor: none;" @scroll.passive="onScroll">
    <!-- 空状态：欢迎页 -->
    <div v-if="store.messages.length === 0" class="flex flex-col items-center justify-center h-full text-gray-500">
      <BrandEmblem slogan="有什么想法呢？" />
      <p class="text-sm text-gray-600 mt-3 mb-5">在下方输入消息，侧边栏选择 AI 提供商</p>
      <div class="flex gap-2 flex-wrap justify-center max-w-md">
        <button @click="quickSend('帮我写一段查看Java服务线程使用情况的shell脚本')" class="px-3 py-1.5 bg-gray-800 hover:bg-gray-700 rounded-lg text-xs text-gray-300 transition">🧑‍💻 写Shell脚本</button>
        <button @click="quickSend('用通俗的语言解释什么是微服务架构')" class="px-3 py-1.5 bg-gray-800 hover:bg-gray-700 rounded-lg text-xs text-gray-300 transition">📖 解释微服务</button>
        <button @click="quickSend('帮我写一个Spring Boot的Hello World')" class="px-3 py-1.5 bg-gray-800 hover:bg-gray-700 rounded-lg text-xs text-gray-300 transition">☕ Spring Boot</button>
      </div>
    </div>

    <!-- 消息列表 -->
    <ChatMessage
      v-for="(msg, idx) in store.messages"
      :key="idx"
      :msg="msg"
      :isLast="idx === store.messages.length - 1"
      @delete="removeMessage(idx)"
    />
  </div>
</template>

<script setup>
import { ref, watch, nextTick } from 'vue'
import { useChatStore } from '../stores/chat'
import ChatMessage from './ChatMessage.vue'
import BrandEmblem from './BrandEmblem.vue'

const store = useChatStore()
const messagesContainer = ref(null)

// 是否贴底：用户上滑看历史后不强制拽回底部
const stick = ref(true)

function onScroll() {
  const el = messagesContainer.value
  if (!el) return
  stick.value = el.scrollHeight - el.scrollTop - el.clientHeight < 80
}

// 只在「消息条数」或「最后一条内容长度」变化时跟随滚动；
// 用 nextTick 而不是 rAF 节流，逻辑最简，避免滚动位置抖动
watch(
  () => {
    const last = store.messages[store.messages.length - 1]
    return store.messages.length + ':' + (last && last.content ? last.content.length : 0)
  },
  () => {
    if (!stick.value) return
    nextTick(() => {
      const el = messagesContainer.value
      if (el) el.scrollTop = el.scrollHeight
    })
  },
)

function quickSend(text) {
  store.send(text)
}

async function removeMessage(idx) {
  const ok = confirm('删除这条消息？删除后本会话的 AI 上下文会重置。')
  if (!ok) return
  await store.deleteMessage(idx)
}
</script>

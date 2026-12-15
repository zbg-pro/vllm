<template>
  <span class="flex items-center gap-1.5 text-xs" :class="store.backendOnline ? 'text-emerald-500' : 'text-red-500'">
    <span class="w-2 h-2 rounded-full" :class="store.backendOnline ? 'bg-emerald-500 status-dot-online' : 'bg-red-500'"></span>
    {{ store.backendOnline ? '已连接' : '未连接' }}
  </span>
</template>

<script setup>
import { onMounted, onUnmounted } from 'vue'
import { useChatStore } from '../stores/chat'

const store = useChatStore()

// 健康检查此前从未被调用，状态永远是初始的 false → 一直显示「未连接」。
// 这里在挂载时检测一次，并每 30 秒轮询；页面重新可见时立即复查（服务重启后能及时恢复）。
let timer = null

function check() {
  store.checkBackend()
}

function onVisible() {
  if (document.visibilityState === 'visible') check()
}

onMounted(() => {
  check()
  timer = setInterval(check, 30000)
  document.addEventListener('visibilitychange', onVisible)
})

onUnmounted(() => {
  if (timer) clearInterval(timer)
  document.removeEventListener('visibilitychange', onVisible)
})
</script>

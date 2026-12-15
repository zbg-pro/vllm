import { createApp } from 'vue'
import { createPinia } from 'pinia'
import router from './router'
import App from './App.vue'
import './style.css'
import 'katex/dist/katex.min.css'
import { startRichMedia } from './composables/useRichMedia'

// 主动注销历史 Service Worker 并清理缓存：
// 旧 SW 会一直返回预缓存的旧页面，导致代码更新后刷新无效（改了看不到效果）
if ('serviceWorker' in navigator) {
  navigator.serviceWorker.getRegistrations().then((regs) => {
    regs.forEach((r) => r.unregister())
  }).catch(() => {})
}
if (typeof caches !== 'undefined') {
  caches.keys().then((keys) => keys.forEach((k) => caches.delete(k))).catch(() => {})
}

const app = createApp(App)
app.use(createPinia())
app.use(router)
app.mount('#app')

// mermaid 图表 / highlight.js 代码配色：监听 DOM 新增，统一后处理
startRichMedia()
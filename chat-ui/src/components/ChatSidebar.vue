<template>
  <aside
    class="w-72 bg-gray-900 flex flex-col border-r border-gray-800 shrink-0"
    :class="{ 'sidebar-collapsed': !store.showSidebar }"
  >
    <!-- 标题 -->
    <div class="p-4 border-b border-gray-800">
      <h1 class="text-lg font-bold text-emerald-400 flex items-center gap-2">
        <span class="text-2xl">🤖</span> BitV AI
      </h1>
    </div>

    <!-- 新建对话 -->
    <div class="p-3">
      <button
        @click="store.newChat()"
        class="w-full py-2.5 px-4 bg-emerald-600 hover:bg-emerald-500 rounded-lg text-sm font-medium transition flex items-center justify-center gap-2"
      >
        <svg class="w-4 h-4" fill="none" stroke="currentColor" viewBox="0 0 24 24">
          <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M12 4v16m8-8H4" />
        </svg>
        新对话
      </button>
    </div>

    <!-- 会话列表 -->
    <div class="flex-1 min-h-0 overflow-y-auto px-3 space-y-1">
      <div
        v-for="s in store.sessions"
        :key="s.id"
        @click="store.switchSession(s.id)"
        class="group flex items-center gap-2 px-3 py-2.5 rounded-lg cursor-pointer text-sm transition"
        :class="s.id === store.currentSessionId ? 'bg-gray-800 text-white' : 'text-gray-400 hover:bg-gray-800/50 hover:text-gray-200'"
      >
        <svg class="w-4 h-4 shrink-0" fill="none" stroke="currentColor" viewBox="0 0 24 24">
          <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M8 10h.01M12 10h.01M16 10h.01M9 16H5a2 2 0 01-2-2V6a2 2 0 012-2h14a2 2 0 012 2v8a2 2 0 01-2 2h-5l-5 5v-5z" />
        </svg>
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

    <!-- 设置：底部抽屉，默认收起 -->
    <details class="sidebar-settings">
      <summary>⚙ 对话设置（提供商 / 模型 / Prompt）</summary>
      <div class="sidebar-settings-panel">
        <ProviderSelect />
      </div>
    </details>

    <!-- 品牌角标：与版本号并列，作为常驻彩蛋 -->
    <div class="px-3 py-2 border-t border-gray-800/70 flex items-center gap-2">
      <img src="/brand-logo.png" alt="品牌" class="w-7 h-7 object-contain opacity-90" />
      <span class="text-[10px] text-gray-600 tracking-wide">知识为谋 · 决策为断</span>
      <span class="ml-auto text-[10px] text-gray-700">v1.0</span>
    </div>
  </aside>
</template>

<script setup>
import { useChatStore } from '../stores/chat'
import ProviderSelect from './ProviderSelect.vue'
const store = useChatStore()
</script>
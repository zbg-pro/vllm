<template>
  <header class="h-14 topbar-glass border-b border-gray-800/60 flex items-center gap-4 px-4 shrink-0 z-30">
    <!-- 品牌区 -->
    <router-link to="/" class="flex items-center gap-2 shrink-0" title="返回聊天">
      <img src="/logo.png" alt="bitV" class="h-8 w-auto" />
      <span class="hidden xl:inline text-sm font-semibold whitespace-nowrap bg-gradient-to-r from-emerald-300 to-teal-200 bg-clip-text text-transparent">AI 平台</span>
    </router-link>

    <!-- 全局导航：主入口突出「知识问答」决策主线，专业维护项弱化 -->
    <nav class="flex items-center gap-1 min-w-0 overflow-x-auto py-1">
      <router-link
        v-for="item in primaryItems"
        :key="item.to"
        :to="item.to"
        class="px-3 py-1.5 rounded-md text-xs whitespace-nowrap shrink-0 border transition"
        :class="isActive(item.to)
          ? 'bg-emerald-500/15 text-emerald-400 border-emerald-600/50 shadow-[0_0_12px_rgba(16,185,129,0.25)]'
          : 'text-gray-300 border-transparent hover:text-gray-100 hover:bg-gray-800'"
      >{{ item.label }}</router-link>
      <span class="w-px h-4 bg-gray-700/70 mx-1 shrink-0"></span>
      <router-link
        v-for="item in toolItems"
        :key="item.to"
        :to="item.to"
        class="px-2.5 py-1.5 rounded-md text-[11px] whitespace-nowrap shrink-0 border transition"
        :class="isActive(item.to)
          ? 'bg-emerald-500/10 text-emerald-400/90 border-emerald-700/40'
          : 'text-gray-500 border-transparent hover:text-gray-300 hover:bg-gray-800/70'"
      >{{ item.label }}</router-link>
    </nav>

    <!-- AI 引擎状态徽标：芯片脉冲 + 数据流光点 -->
    <div class="ml-auto shrink-0 hidden sm:flex items-center">
      <AiChipBadge />
    </div>
  </header>
</template>

<script setup>
import { useRoute } from 'vue-router'
import AiChipBadge from './AiChipBadge.vue'

const route = useRoute()

// 主线：老板日常会用的三个入口（知识问答是决策主线，放第一位）
const primaryItems = [
  { to: '/rag', label: '知识库问答' },
  { to: '/', label: '聊天' },
  { to: '/agent', label: '代码助手' },
]

// 专业维护项：弱化但不丢失
const toolItems = [
  { to: '/knowledge', label: '知识库' },
  { to: '/rag-eval', label: '效果评估' },
  { to: '/graph', label: '实体图谱' },
  { to: '/trace', label: '质量追踪' },
  { to: '/vector', label: '向量库' },
]

function isActive(to) {
  return route.path === to
}
</script>

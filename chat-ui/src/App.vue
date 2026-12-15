<template>
  <div class="h-screen flex flex-col bg-transparent">
    <!-- 动态极光背景（纯装饰；评估页用专属太空背景，聊天页用静态渐变保证滚动稳定） -->
    <div v-if="!isEvalPage && !isChatPage" class="aurora-bg" aria-hidden="true">
      <div class="aurora-blob aurora-1"></div>
      <div class="aurora-blob aurora-2"></div>
      <div class="aurora-blob aurora-3"></div>
      <div class="aurora-blob aurora-4"></div>
      <div class="aurora-blob aurora-5"></div>
    </div>
    <!-- 芯片数据流叠加层：screen 混合，像极光上方流动的数据光幕（知识库问答等页面） -->
    <div v-if="!isEvalPage && !isChatPage" class="chip-wave-layer" aria-hidden="true">
      <div class="chip-wave-inner"></div>
    </div>
    <!-- 数据流光波层：纯 SVG 绘制，轻量、不依赖图片 -->
    <div v-if="!isEvalPage && !isChatPage" class="data-wave-layer" aria-hidden="true">
      <svg class="data-wave-lines" viewBox="0 0 1440 500" preserveAspectRatio="none">
        <defs>
          <linearGradient id="waveGrad" x1="0" y1="1" x2="1" y2="0">
            <stop offset="0" stop-color="#38bdf8" stop-opacity="0"/>
            <stop offset="0.35" stop-color="#38bdf8" stop-opacity="0.85"/>
            <stop offset="0.65" stop-color="#a855f7" stop-opacity="0.85"/>
            <stop offset="1" stop-color="#ec4899" stop-opacity="0"/>
          </linearGradient>
        </defs>
        <path class="wave-line w1" d="M-100,300 C160,190 380,400 640,290 S1080,150 1540,320" />
        <path class="wave-line w2" d="M-100,350 C200,250 420,430 700,330 S1100,210 1540,370" />
        <path class="wave-line w3" d="M-100,250 C180,150 400,340 660,250 S1100,130 1540,280" />
        <path class="wave-line w4" d="M-100,410 C220,320 460,470 720,380 S1120,280 1540,420" />
        <path class="wave-line w5" d="M-100,190 C200,110 420,260 680,180 S1120,80 1540,210" />
      </svg>
    </div>
    <AppTopBar />
    <div class="flex-1 min-h-0 relative z-10">
      <router-view />
    </div>
  </div>
</template>

<script setup>
import { computed, watch, onMounted } from 'vue'
import { useRoute } from 'vue-router'
import AppTopBar from './components/AppTopBar.vue'

const route = useRoute()
// 评估页有专属的 Halo 外太空背景，避免两套动态背景叠加
const isEvalPage = computed(() => route.path === '/rag-eval')
// 聊天页是滚动密集页面，用静态背景，避免动态层在滚动/悬停时造成合成闪烁
const isChatPage = computed(() => route.path === '/')

// 每个页面的主色相：翻页时背景光晕换色，页面之间就有辨识度（只动背景，不动组件配色）
const ACCENTS = {
  '/': '16, 185, 129',        // 对话 · 翡翠
  '/rag': '16, 185, 129',     // 知识库问答 · 翡翠
  '/knowledge': '45, 212, 191', // 知识库 · 青碧
  '/agent': '34, 211, 238',   // 代码助手 · 天青
  '/graph': '139, 92, 246',   // 实体图谱 · 紫
  '/graph-old': '139, 92, 246',
  '/vector': '59, 130, 246',  // 向量库 · 蓝
  '/trace': '245, 158, 11',   // 质量追踪 · 琥珀
  '/rag-eval': '6, 182, 212', // 效果评估 · 湖蓝
}
function applyAccent(path) {
  document.documentElement.style.setProperty('--accent', ACCENTS[path] || ACCENTS['/'])
}
onMounted(() => applyAccent(route.path))
watch(() => route.path, applyAccent)
</script>

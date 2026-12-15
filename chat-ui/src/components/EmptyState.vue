<template>
  <!-- 统一空状态：一幅暗色线描插画 + 标题 + 说明 + 可选操作按钮 -->
  <div class="flex flex-col items-center justify-center text-center px-6 py-12">
    <svg class="es-art" viewBox="0 0 120 120" fill="none" aria-hidden="true">
      <!-- 底部光晕 -->
      <ellipse cx="60" cy="103" rx="34" ry="6" fill="url(#es-halo)" />

      <!-- 知识库：三张叠放的文档 + 加号 -->
      <template v-if="variant === 'knowledge'">
        <rect x="30" y="30" width="44" height="54" rx="6" stroke="currentColor" stroke-opacity=".25" transform="rotate(-8 52 57)" />
        <rect x="40" y="28" width="44" height="54" rx="6" stroke="currentColor" stroke-opacity=".45" />
        <path d="M50 42h22M50 51h22M50 60h14" stroke="currentColor" stroke-opacity=".55" stroke-width="2" stroke-linecap="round" />
        <circle cx="86" cy="76" r="13" fill="#0d1614" stroke="url(#es-grad)" stroke-width="1.6" />
        <path d="M86 70v12M80 76h12" stroke="url(#es-grad)" stroke-width="2" stroke-linecap="round" />
      </template>

      <!-- 图谱：节点与虚线连接，中心节点发光 -->
      <template v-else-if="variant === 'graph'">
        <path d="M60 60 34 38M60 60l26-24M60 60 36 84M60 60l30 18M34 38 36 84"
          stroke="currentColor" stroke-opacity=".28" stroke-dasharray="3 4" />
        <circle cx="60" cy="60" r="10" fill="url(#es-grad)" fill-opacity=".22" stroke="url(#es-grad)" stroke-width="1.6" />
        <circle cx="34" cy="38" r="6.5" stroke="currentColor" stroke-opacity=".5" />
        <circle cx="86" cy="36" r="6.5" stroke="currentColor" stroke-opacity=".5" />
        <circle cx="36" cy="84" r="6.5" stroke="currentColor" stroke-opacity=".5" />
        <circle cx="90" cy="78" r="6.5" stroke="currentColor" stroke-opacity=".5" />
      </template>

      <!-- 搜索：放大镜 + 零星节点 -->
      <template v-else-if="variant === 'search'">
        <circle cx="52" cy="50" r="18" stroke="currentColor" stroke-opacity=".45" stroke-width="1.6" />
        <path d="M65 63l14 14" stroke="currentColor" stroke-opacity=".45" stroke-width="2.4" stroke-linecap="round" />
        <circle cx="46" cy="46" r="3" fill="currentColor" fill-opacity=".5" />
        <circle cx="58" cy="54" r="3" fill="currentColor" fill-opacity=".35" />
        <path d="M46 46 58 54" stroke="currentColor" stroke-opacity=".28" />
      </template>

      <!-- 追踪：脉冲折线 -->
      <template v-else-if="variant === 'trace'">
        <rect x="26" y="34" width="68" height="52" rx="8" stroke="currentColor" stroke-opacity=".28" stroke-width="1.4" />
        <path d="M34 62h10l6-14 8 26 6-12h22" stroke="url(#es-grad)" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" />
        <path d="M34 46h14M34 78h10" stroke="currentColor" stroke-opacity=".25" stroke-linecap="round" />
      </template>

      <!-- 向量库：点阵立方体 -->
      <template v-else-if="variant === 'vector'">
        <path d="M40 46l20-10 20 10-20 10-20-10z" stroke="currentColor" stroke-opacity=".35" />
        <path d="M40 46v24l20 10 20-10V46" stroke="currentColor" stroke-opacity=".28" />
        <path d="M60 56v24" stroke="currentColor" stroke-opacity=".2" />
        <circle cx="60" cy="46" r="3" fill="url(#es-grad)" />
        <circle cx="40" cy="70" r="2.5" fill="currentColor" fill-opacity=".4" />
        <circle cx="80" cy="70" r="2.5" fill="currentColor" fill-opacity=".4" />
        <circle cx="60" cy="80" r="2.5" fill="currentColor" fill-opacity=".4" />
      </template>

      <!-- 对话：气泡 -->
      <template v-else>
        <path d="M30 44a8 8 0 018-8h42a8 8 0 018 8v18a8 8 0 01-8 8H54l-14 12V70h-2a8 8 0 01-8-8V44z"
          stroke="currentColor" stroke-opacity=".4" stroke-width="1.6" />
        <path d="M44 50h28M44 58h18" stroke="currentColor" stroke-opacity=".4" stroke-width="2" stroke-linecap="round" />
      </template>

      <defs>
        <linearGradient id="es-grad" x1="0" y1="0" x2="1" y2="1">
          <stop stop-color="#34d399" />
          <stop offset="1" stop-color="#22d3ee" />
        </linearGradient>
        <radialGradient id="es-halo">
          <stop stop-color="#10b981" stop-opacity=".18" />
          <stop offset="1" stop-color="#10b981" stop-opacity="0" />
        </radialGradient>
      </defs>
    </svg>

    <p class="text-sm text-gray-400 mt-1">{{ title }}</p>
    <p v-if="desc" class="text-xs text-gray-600 mt-2 max-w-sm leading-relaxed">{{ desc }}</p>
    <div v-if="$slots.actions" class="mt-4 flex items-center gap-2">
      <slot name="actions" />
    </div>
  </div>
</template>

<script setup>
defineProps({
  /** knowledge | graph | search | trace | vector | chat */
  variant: { type: String, default: 'chat' },
  title: { type: String, default: '暂时没有内容' },
  desc: { type: String, default: '' },
})
</script>

<style scoped>
.es-art {
  width: 120px;
  height: 120px;
  color: #e5e7eb;
  filter: drop-shadow(0 0 24px rgba(16, 185, 129, 0.12));
}
</style>
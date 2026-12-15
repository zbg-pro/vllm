<template>
  <div class="ai-chip-badge" title="AI 引擎运行中">
    <svg class="ai-chip" viewBox="0 0 24 24" fill="none">
      <!-- 芯片外框 -->
      <rect x="6" y="6" width="12" height="12" rx="2" stroke="currentColor" stroke-width="1.3" />
      <!-- 内部核心 -->
      <rect x="9.5" y="9.5" width="5" height="5" rx="1" fill="currentColor" opacity="0.35" />
      <!-- 引脚 -->
      <path d="M9 3v3M15 3v3M9 18v3M15 18v3M3 9h3M3 15h3M18 9h3M18 15h3"
            stroke="currentColor" stroke-width="1.1" stroke-linecap="round" />
    </svg>
    <span class="ai-chip-lines">
      <i class="line l1"></i>
      <i class="line l2"></i>
      <i class="line l3"></i>
    </span>
    <span class="ai-chip-dot d1"></span>
    <span class="ai-chip-dot d2"></span>
    <span class="ai-chip-dot d3"></span>
  </div>
</template>

<script setup>
</script>

<style scoped>
.ai-chip-badge {
  position: relative;
  display: flex;
  align-items: center;
  gap: 7px;
  height: 26px;
  padding: 0 10px;
  border-radius: 999px;
  border: 1px solid rgba(52, 211, 153, 0.22);
  background: rgba(13, 22, 19, 0.55);
  backdrop-filter: blur(6px);
  -webkit-backdrop-filter: blur(6px);
  color: #34d399;
  overflow: hidden;
}

.ai-chip {
  width: 15px;
  height: 15px;
  flex-shrink: 0;
  animation: chip-pulse 1.6s ease-in-out infinite;
}

/* 三条数据总线：光点快速流动 */
.ai-chip-lines {
  display: flex;
  flex-direction: column;
  gap: 3px;
  width: 32px;
}

.line {
  position: relative;
  display: block;
  height: 1px;
  background: rgba(52, 211, 153, 0.16);
  overflow: hidden;
}

.line::after {
  content: '';
  position: absolute;
  top: 0;
  left: -45%;
  width: 45%;
  height: 100%;
  background: linear-gradient(90deg, transparent, #6ee7b7, transparent);
  animation: data-flow 1.2s linear infinite;
}

.l2::after {
  animation-duration: 1.6s;
  animation-delay: 0.3s;
}

.l3::after {
  animation-duration: 2.1s;
  animation-delay: 0.7s;
}

/* 随机闪烁的电路节点 */
.ai-chip-dot {
  position: absolute;
  width: 3px;
  height: 3px;
  border-radius: 50%;
  background: #6ee7b7;
  opacity: 0;
}

.d1 {
  left: 7px;
  top: 5px;
  animation: dot-blink 1.3s steps(2, end) infinite;
}

.d2 {
  right: 9px;
  bottom: 5px;
  animation: dot-blink 1.7s steps(2, end) 0.4s infinite;
}

.d3 {
  right: 5px;
  top: 7px;
  animation: dot-blink 2.2s steps(2, end) 0.9s infinite;
}

@keyframes data-flow {
  to { left: 100%; }
}

@keyframes chip-pulse {
  0%, 100% {
    opacity: 0.65;
    filter: drop-shadow(0 0 2px rgba(52, 211, 153, 0.3));
  }
  50% {
    opacity: 1;
    filter: drop-shadow(0 0 6px rgba(52, 211, 153, 0.85));
  }
}

@keyframes dot-blink {
  0%, 70% { opacity: 0; }
  75%, 95% { opacity: 0.9; }
  100% { opacity: 0; }
}

@media (prefers-reduced-motion: reduce) {
  .ai-chip,
  .line::after,
  .ai-chip-dot {
    animation-duration: 6s;
  }
}
</style>

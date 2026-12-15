<template>
  <div class="brand-emblem">
    <div class="brand-emblem-stage">
      <!-- 环形环绕文字（可选）：绕 logo 缓慢旋转 -->
      <template v-if="orbit">
        <svg class="brand-orbit-text" viewBox="0 0 300 300" aria-hidden="true">
          <defs>
            <path :id="circleId" d="M150,150 m-136,0 a136,136 0 1,1 272,0 a136,136 0 1,1 -272,0" />
          </defs>
          <text class="brand-orbit-label">
            <textPath :href="'#' + circleId" startOffset="0">{{ orbitText }}</textPath>
          </text>
        </svg>
      </template>
      <span class="brand-orbit brand-orbit-1"></span>
      <span class="brand-orbit brand-orbit-2"></span>
      <img src="/brand-logo.png" alt="品牌徽章" class="brand-emblem-img" />
    </div>
    <p v-if="!orbit" class="brand-slogan">{{ slogan }}</p>
  </div>
</template>

<script setup>
import { computed } from 'vue'

const props = defineProps({
  /** 品牌语；环形模式下会环绕 logo 重复出现 */
  slogan: { type: String, default: '知识为谋，决策为断' },
  /** 是否使用环形环绕文字（知识库问答页用） */
  orbit: { type: Boolean, default: false },
})

// 每个实例唯一 id，避免同页多个 SVG path 冲突
const circleId = 'brandCircle-' + Math.random().toString(36).slice(2, 8)

// 圆周长约 850px，短句重复 5 遍绕满一圈
const orbitText = computed(() => `${props.slogan}  ·  `.repeat(5))
</script>

<style scoped>
.brand-emblem {
  display: flex;
  flex-direction: column;
  align-items: center;
  user-select: none;
}

.brand-emblem-stage {
  position: relative;
  width: 300px;
  height: 300px;
  display: flex;
  align-items: center;
  justify-content: center;
  transition: transform 0.4s cubic-bezier(0.2, 0.7, 0.2, 1);
}

.brand-emblem:hover .brand-emblem-stage {
  transform: translateY(-6px);
}

.brand-emblem-img {
  position: relative;
  z-index: 2;
  width: 230px;
  height: 230px;
  object-fit: contain;
  filter: drop-shadow(0 0 26px rgba(16, 185, 129, 0.28));
  transition: filter 0.4s ease, transform 0.45s cubic-bezier(0.2, 0.7, 0.2, 1);
}

.brand-emblem:hover .brand-emblem-img {
  transform: scale(1.5);
  filter: drop-shadow(0 0 56px rgba(16, 185, 129, 0.55));
}

/* 环形文字：绕 logo 旋转 */
.brand-orbit-text {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  animation: brand-spin 30s linear infinite;
  pointer-events: none;
}

.brand-orbit-label {
  fill: rgba(167, 243, 208, 0.82);
  font-size: 13px;
  letter-spacing: 0.2em;
}

.brand-orbit {
  position: absolute;
  border-radius: 50%;
  pointer-events: none;
}

.brand-orbit-1 {
  inset: 10px;
  border: 1px solid rgba(52, 211, 153, 0.18);
  border-top-color: rgba(52, 211, 153, 0.7);
  animation: brand-spin 16s linear infinite;
}

.brand-orbit-2 {
  inset: 26px;
  border: 1px dashed rgba(45, 212, 191, 0.16);
  border-bottom-color: rgba(45, 212, 191, 0.55);
  animation: brand-spin-rev 26s linear infinite;
}

@keyframes brand-spin {
  to { transform: rotate(360deg); }
}

@keyframes brand-spin-rev {
  to { transform: rotate(-360deg); }
}

.brand-slogan {
  margin-top: -14px;
  max-width: 340px;
  text-align: center;
  font-size: 16px;
  font-weight: 600;
  letter-spacing: 0.1em;
  line-height: 1.75;
  background: linear-gradient(90deg, #6ee7b7, #a7f3d0, #5eead4);
  -webkit-background-clip: text;
  background-clip: text;
  color: transparent;
  text-shadow: 0 0 30px rgba(16, 185, 129, 0.2);
}
</style>

<template>
  <!-- 工具调用过程：每步一张可折叠卡片，一眼看清"调了什么、拿到什么、花了多久" -->
  <div v-if="steps.length" class="mb-3 space-y-1.5">
    <div v-for="(step, i) in steps" :key="i" class="ts-card" :class="{ 'ts-open': open.has(i) }">
      <button type="button" class="ts-head" @click="toggle(i)">
        <span class="ts-dot" :class="step.agent ? 'ts-dot-agent' : 'ts-dot-tool'"></span>
        <span class="ts-icon">{{ step.agent ? agentIcon(step.agent) : toolIcon(step.tool) }}</span>
        <span class="ts-name">{{ step.agent || step.tool }}</span>
        <span class="ts-args">{{ step.agent ? step.question : formatArgs(step.arguments) }}</span>
        <span v-if="step.ms >= 100" class="ts-ms">{{ (step.ms / 1000).toFixed(1) }}s</span>
        <svg class="ts-chev" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
          <path d="M9 6l6 6-6 6" stroke-linecap="round" stroke-linejoin="round" />
        </svg>
      </button>
      <pre v-if="open.has(i)" class="ts-body">{{ prettyResult(step.result) }}</pre>
    </div>
  </div>
</template>

<script setup>
import { ref } from 'vue'

const props = defineProps({
  steps: { type: Array, default: () => [] },
})

const open = ref(new Set())
function toggle(i) {
  const next = new Set(open.value)
  next.has(i) ? next.delete(i) : next.add(i)
  open.value = next
}

const TOOL_ICONS = {
  getMarketPrice: '💰',
  getMarketNews: '📰',
  searchKnowledge: '📚',
  executeShell: '⚙️',
  readFile: '📄',
  writeFile: '✏️',
  generatePdf: '📕',
  askHuman: '🙋',
}
const AGENT_ICONS = {
  marketAnalyst: '📈',
  riskAnalyst: '🛡️',
  strategyAdvisor: '🎯',
}
const toolIcon = (n) => TOOL_ICONS[n] || '🔧'
const agentIcon = (n) => AGENT_ICONS[n] || '🧑‍💼'

// 工具结果是 JSON 字符串时压成一坨很难读，能解析就缩进
function prettyResult(raw) {
  const text = typeof raw === 'string' ? raw : String(raw ?? '')
  const t = text.trim()
  const looksJson = (t.startsWith('{') && t.endsWith('}')) || (t.startsWith('[') && t.endsWith(']'))
  if (!looksJson) return text
  try {
    return JSON.stringify(JSON.parse(t), null, 2)
  } catch {
    return text
  }
}

function formatArgs(args) {
  if (!args || !Object.keys(args).length) return ''
  return Object.entries(args)
    .map(([k, v]) => `${k}: ${String(v).length > 60 ? String(v).slice(0, 60) + '…' : v}`)
    .join(', ')
}

defineExpose({ formatArgs })
</script>

<style scoped>
.ts-card {
  background: rgba(17, 24, 24, 0.55);
  border: 1px solid rgba(52, 211, 153, 0.14);
  border-radius: 10px;
  overflow: hidden;
  transition: border-color 0.18s, background 0.18s;
}
.ts-card:hover {
  border-color: rgba(52, 211, 153, 0.3);
}
.ts-open {
  background: rgba(13, 22, 19, 0.8);
}

.ts-head {
  display: flex;
  align-items: center;
  gap: 6px;
  width: 100%;
  padding: 6px 9px;
  text-align: left;
}

.ts-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  flex-shrink: 0;
}
.ts-dot-tool {
  background: #34d399;
  box-shadow: 0 0 7px rgba(52, 211, 153, 0.75);
}
.ts-dot-agent {
  background: #60a5fa;
  box-shadow: 0 0 7px rgba(96, 165, 250, 0.75);
}

.ts-icon {
  font-size: 11px;
  line-height: 1;
}
.ts-name {
  font-size: 11.5px;
  font-weight: 600;
  color: #6ee7b7;
  flex-shrink: 0;
}
.ts-args {
  font-size: 11px;
  color: #6b7280;
  font-family: ui-monospace, SFMono-Regular, "JetBrains Mono", Menlo, monospace;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  flex: 1;
  min-width: 0;
}
.ts-ms {
  font-size: 10.5px;
  color: #4b5563;
  font-variant-numeric: tabular-nums;
  flex-shrink: 0;
}
.ts-chev {
  width: 12px;
  height: 12px;
  color: #4b5563;
  flex-shrink: 0;
  transition: transform 0.18s;
}
.ts-open .ts-chev {
  transform: rotate(90deg);
}

.ts-body {
  margin: 0;
  padding: 8px 10px 9px;
  border-top: 1px solid rgba(52, 211, 153, 0.1);
  font-size: 11px;
  line-height: 1.55;
  color: #9ca3af;
  font-family: ui-monospace, SFMono-Regular, "JetBrains Mono", Menlo, monospace;
  white-space: pre-wrap;
  word-break: break-word;
  max-height: 260px;
  overflow: auto;
}
</style>
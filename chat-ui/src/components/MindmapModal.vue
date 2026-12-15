<template>
  <Teleport to="body">
    <div
      v-if="open"
      class="fixed inset-0 z-[60] flex items-center justify-center bg-black/70 backdrop-blur-sm p-3 sm:p-6"
      @click.self="close"
    >
      <div class="mm-panel w-full max-w-6xl h-[86vh] rounded-2xl border border-emerald-800/40 bg-gray-900/95 flex flex-col overflow-hidden">
        <!-- 头部 -->
        <div class="flex items-center gap-3 px-4 py-2.5 border-b border-gray-800 shrink-0">
          <span class="text-sm text-emerald-400 font-medium">🧭 回答脑图</span>
          <span class="text-xs text-gray-500 truncate max-w-[40%]">{{ title }}</span>
          <div class="ml-auto flex items-center gap-2">
            <button class="mm-btn" @click="fit">适应画布</button>
            <button class="mm-btn" @click="downloadSvg">下载 SVG</button>
            <button class="mm-btn" @click="copyMarkdown">复制 Markdown</button>
            <button class="mm-btn mm-btn-close" @click="close">关闭</button>
          </div>
        </div>

        <!-- 画布 -->
        <div class="flex-1 min-h-0 relative">
          <svg ref="svgEl" class="mm-svg w-full h-full block"></svg>
          <div v-if="error" class="absolute inset-0 flex items-center justify-center text-sm text-red-400">
            {{ error }}
          </div>
          <div v-if="loading" class="absolute inset-0 flex items-center justify-center text-sm text-gray-500">
            正在生成脑图…
          </div>
        </div>

        <div class="px-4 py-1.5 border-t border-gray-800 text-[11px] text-gray-600 shrink-0">
          滚轮缩放 · 拖拽平移 · 节点可点击折叠
        </div>
      </div>
    </div>
  </Teleport>
</template>

<script setup>
import { ref, watch, nextTick, onBeforeUnmount } from 'vue'

const props = defineProps({
  open: { type: Boolean, default: false },
  markdown: { type: String, default: '' },
  title: { type: String, default: '回答' },
})
const emit = defineEmits(['close'])

const SVG_NS = 'http://www.w3.org/2000/svg'
const svgEl = ref(null)
const loading = ref(false)
const error = ref('')
let mm = null
let markmapReady = null

/** 首次加载时才拉 markmap，避免拖慢首屏 */
async function loadMarkmap() {
  if (markmapReady) return markmapReady
  markmapReady = (async () => {
    const [{ Transformer }, view] = await Promise.all([
      import('markmap-lib'),
      import('markmap-view'),
    ])
    // markmap-view 不自带样式注入，需要手动挂一次基础 CSS（否则节点文字排版会散）
    let styled = false
    if (!styled) {
      await view.loadCSS([{ type: 'style', data: view.globalCSS }])
      styled = true
    }
    return { transformer: new Transformer(), Markmap: view.Markmap, deriveOptions: view.deriveOptions }
  })()
  return markmapReady
}

// 注意：Markmap.create 的 color 必须是函数，传数组要用 deriveOptions 转换，否则运行时报 "i is not a function"
const MM_OPTIONS = {
  autoFit: true,
  duration: 350,
  maxWidth: 280,
  spacingVertical: 8,
  spacingHorizontal: 64,
  paddingX: 12,
  colorFreezeLevel: 3,
  color: ['#8fb9d9', '#9fd7c4', '#c3b3e0', '#e3c39b', '#a9c9a4', '#e0aab4'],
}

// markmap 的 --markmap-font 定义在 .markmap 上，样式表加载顺序会把 scoped 覆盖掉，
// 所以用行内自定义属性设置，字号才真的生效（导出读计算样式，自动跟着变）
const MM_FONT = "400 13.5px/18px -apple-system, BlinkMacSystemFont, 'PingFang SC', 'Hiragino Sans GB', 'Microsoft YaHei', sans-serif"

// 表格在脑图里没法排版（会被塞成一整块 HTML 表格撑大节点），转成一行一条的要点
function flattenTables(md) {
  const split = (line) => line.trim().replace(/^\||\|$/g, '').split('|').map((c) => c.trim())
  const lines = md.split('\n')
  const out = []
  for (let i = 0; i < lines.length; i++) {
    const isRow = /^\s*\|/.test(lines[i])
    const isSep = i + 1 < lines.length && /^\s*\|[\s:|-]+\|\s*$/.test(lines[i + 1])
    if (!isRow || !isSep) {
      out.push(lines[i])
      continue
    }
    const header = split(lines[i])
    i += 2
    for (; i < lines.length && /^\s*\|/.test(lines[i]); i++) {
      const cells = split(lines[i])
      const parts = cells
        .map((c, idx) => (header[idx] && header[idx] !== c ? `${header[idx]}：${c}` : c))
        .filter(Boolean)
      if (parts.length) out.push(`- ${parts.join('，')}`)
    }
    i--
  }
  return out.join('\n')
}

function normalize(md) {
  let text = (md || '').trim()
  if (!text) return '# 空内容'
  text = flattenTables(text)
  // 只有一级标题才当根节点；以 ## 开头时也补一个根，否则脑图中心是个空白的圆
  return /^#\s/m.test(text) ? text : `# ${props.title}\n\n${text}`
}

async function render() {
  if (!props.open) return
  loading.value = true
  error.value = ''
  try {
    const { transformer, Markmap, deriveOptions } = await loadMarkmap()
    await nextTick()
    if (!svgEl.value) return
    svgEl.value.style.setProperty('--markmap-font', MM_FONT)
    const { root } = transformer.transform(normalize(props.markdown))
    if (mm) {
      await mm.setData(root)
      mm.fit()
    } else {
      mm = Markmap.create(svgEl.value, deriveOptions(MM_OPTIONS), root)
    }
  } catch (e) {
    console.error('[mindmap] render failed:', e)
    error.value = `脑图生成失败：${e?.message || e}`
  } finally {
    loading.value = false
  }
}

watch(() => props.open, (v) => {
  if (v) render()
  else destroy()
})
watch(() => props.markdown, () => { if (props.open) render() })

function destroy() {
  if (mm) { mm.destroy(); mm = null }
  if (svgEl.value) svgEl.value.innerHTML = ''
}

function fit() { mm?.fit() }

function close() { emit('close') }

async function copyMarkdown() {
  try {
    await navigator.clipboard.writeText(normalize(props.markdown))
  } catch {}
}

/**
 * 导出 SVG。
 *
 * 为什么不能直接把 <svg> 拷出来：markmap 的节点文字放在 <foreignObject> 里的 HTML 中，
 * 而 foreignObject 只在浏览器里渲染，用 Finder 预览、Keynote、AI、Figma 打开都是空白 ——
 * 这就是"下载的 SVG 没有文字"的原因。
 * 所以导出时把每个 foreignObject 换成真正的 <text>/<tspan>，纯矢量，任何工具都能看。
 */
/**
 * 导出 SVG。
 *
 * markmap 的节点文字放在 <foreignObject> 里的 HTML，而 foreignObject 只在浏览器里渲染，
 * 用 Finder 预览、Keynote、AI 打开就是空白 —— 这就是"下载的 SVG 没文字"的原因。
 * 这里把每个 foreignObject 换成真正的 <text>/<tspan>，并按浏览器已经排好的行来定位，
 * 导出后在任何矢量工具里都能看到完整文字。
 */
function downloadSvg() {
  const svg = svgEl.value
  if (!svg) return

  // markmap 不设 viewBox，全靠顶层 <g> 的 scale 来做缩放；直接拷出来会夹带用户当前视角。
  // 这里取内容组的 bbox 作为导出画布，并把缩放/平移去掉，文件打开就是完整一张图。
  const contentG = Array.from(svg.children).find((el) => el.tagName.toLowerCase() === 'g')
  let box = null
  try {
    box = contentG && contentG.getBBox()
  } catch {
    box = null
  }
  const pad = 24
  const hasBox = box && box.width > 1 && box.height > 1
  const vbX = hasBox ? box.x - pad : 0
  const vbY = hasBox ? box.y - pad : 0
  const width = hasBox ? box.width + pad * 2 : Math.ceil(svg.getBoundingClientRect().width)
  const height = hasBox ? box.height + pad * 2 : Math.ceil(svg.getBoundingClientRect().height)

  const clone = svg.cloneNode(true)
  clone.setAttribute('xmlns', SVG_NS)
  clone.setAttribute('width', String(Math.round(width)))
  clone.setAttribute('height', String(Math.round(height)))
  clone.setAttribute('viewBox', `${vbX} ${vbY} ${Math.round(width)} ${Math.round(height)}`)

  // 去掉顶层 g 的缩放/平移
  const topG = Array.from(clone.children).find((el) => el.tagName.toLowerCase() === 'g' && el.getAttribute('transform'))
  if (topG) topG.removeAttribute('transform')

  // 导出文件不带页面 CSS，先铺一层深色底，否则浅色字看不见
  const bg = document.createElementNS(SVG_NS, 'rect')
  bg.setAttribute('x', String(vbX))
  bg.setAttribute('y', String(vbY))
  bg.setAttribute('width', String(width))
  bg.setAttribute('height', String(height))
  bg.setAttribute('fill', '#0b1220')
  clone.insertBefore(bg, clone.firstChild)

  // 节点圆点用的是 CSS 变量（--markmap-circle-open-bg），导出后变量丢失会变黑，这里展开成真实颜色
  const srcCircles = svg.querySelectorAll('circle')
  clone.querySelectorAll('circle').forEach((c, i) => {
    const src = srcCircles[i]
    if (!src) return
    const st = getComputedStyle(src)
    if (st.fill && st.fill !== 'none') c.setAttribute('fill', st.fill)
    if (st.stroke && st.stroke !== 'none') c.setAttribute('stroke', st.stroke)
    if (c.hasAttribute('r')) c.setAttribute('r', '4')
    c.setAttribute('stroke-width', '1.2')
  })

  // markmap 每个节点都有一条 <line>（屏幕上是不可见的点击热区），导出后成了文字下划脏线，去掉
  clone.querySelectorAll('line').forEach((el) => el.remove())

  const srcNodes = svg.querySelectorAll('foreignObject')
  const dstNodes = clone.querySelectorAll('foreignObject')

  dstNodes.forEach((fo, i) => {
    const src = srcNodes[i]
    if (!src) return
    const content = src.querySelector('div') || src
    const cs = getComputedStyle(content)
    const lines = measureLines(src, content)

    const text = document.createElementNS(SVG_NS, 'text')
    text.setAttribute('xml:space', 'preserve')
    text.setAttribute('font-size', String(parseFloat(cs.fontSize) || 14))
    text.setAttribute('font-family', cs.fontFamily || 'sans-serif')
    text.setAttribute('fill', cs.color || '#dfe6f0')
    text.setAttribute('letter-spacing', '0.2')
    lines.forEach((ln) => {
      const span = document.createElementNS(SVG_NS, 'tspan')
      span.setAttribute('x', ln.x.toFixed(1))
      span.setAttribute('y', ln.y.toFixed(1))
      span.textContent = ln.text
      text.appendChild(span)
    })
    fo.parentNode.replaceChild(text, fo)
  })

  const blob = new Blob([`<?xml version="1.0" encoding="UTF-8"?>\n${clone.outerHTML}`], {
    type: 'image/svg+xml;charset=utf-8',
  })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `${(props.title || '脑图').replace(/[\\/:*?"<>|]/g, '_')}_脑图.svg`
  a.click()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

/**
 * 把节点文字拆成「每行一条」，坐标换算成 SVG 用户单位（相对 foreignObject 左上角）。
 *
 * 不用 canvas 猜宽度、也不按比例折行 —— 那样必然和浏览器排的行对不上。
 * 这里逐字测量：每个字的外接矩形 top 相同就算同一行，行的左右边界也一并拿到，
 * 于是换行位置、缩进、行高全都和屏幕上完全一致；再除以 getScreenCTM 的缩放系数
 * 把屏幕像素换成用户单位（否则缩小后每行只剩三五个字，还会互相重叠）。
 */
function measureLines(srcFo, content) {
  const foRect = srcFo.getBoundingClientRect()
  const ctm = srcFo.getScreenCTM && srcFo.getScreenCTM()
  const scale = ctm ? (Math.hypot(ctm.a, ctm.b) || 1) : 1
  const fontSize = parseFloat(getComputedStyle(content).fontSize) || 14

  const groups = []
  const walker = document.createTreeWalker(content, NodeFilter.SHOW_TEXT)
  const range = document.createRange()
  let node = walker.nextNode()
  while (node) {
    const str = node.textContent || ''
    for (let i = 0; i < str.length; i++) {
      const ch = str[i]
      if (!ch.trim()) continue
      range.setStart(node, i)
      range.setEnd(node, i + 1)
      const r = range.getBoundingClientRect()
      if (r.width < 0.1 || r.height < 0.1) continue
      const top = r.top
      let g = groups[groups.length - 1]
      if (!g || Math.abs(g.top - top) > 1) {
        g = { top, left: r.left, bottom: r.bottom, text: '' }
        groups.push(g)
      }
      g.left = Math.min(g.left, r.left)
      g.bottom = Math.max(g.bottom, r.bottom)
      g.text += ch
    }
    node = walker.nextNode()
  }

  const raw = (content.textContent || '').trim()
  if (!groups.length) {
    return raw ? [{ x: 0, y: fontSize, text: raw }] : []
  }
  return groups
    .map((g) => ({
      x: (g.left - foRect.left) / scale,
      y: (g.bottom - foRect.top) / scale,
      text: g.text.trim(),
    }))
    .filter((ln) => ln.text)
}

onBeforeUnmount(destroy)
</script>

<style scoped>
.mm-panel {
  box-shadow: 0 0 40px rgba(16, 185, 129, 0.16), 0 24px 60px rgba(0, 0, 0, 0.6);
}
.mm-btn {
  @apply text-xs px-2.5 py-1 rounded-md border border-gray-700 text-gray-300 transition;
}
.mm-btn:hover {
  @apply text-emerald-300 border-emerald-700 bg-emerald-500/10;
}
.mm-btn-close:hover {
  @apply text-red-300 border-red-800 bg-red-500/10;
}

/* 画布本身在模板里，直接写类名，不用 :deep */
.mm-svg {
  background: radial-gradient(120% 90% at 15% 0%, rgba(16, 185, 129, 0.10), transparent 60%), #0b1220;
  /* markmap 默认是给白底设计的深色字，这里统一换成深底浅字 */
  --markmap-text-color: #dfe6f0;
  --markmap-code-bg: #1e293b;
  --markmap-code-color: #cbd5e1;
  --markmap-a-color: #34d399;
  --markmap-a-hover-color: #6ee7b7;
  --markmap-highlight-bg: rgba(16, 185, 129, 0.25);
  --markmap-circle-open-bg: #0b1220;
}
.mm-svg :deep(.markmap-node > circle) {
  stroke: #10b981;
  fill: #0b1220;
}
.mm-svg :deep(.markmap-node > line) {
  /* markmap 的不可见点击热区，个别环境会画出横线，统一压掉 */
  stroke-width: 0;
}
.mm-svg :deep(.markmap-link) {
  stroke: rgba(16, 185, 129, 0.45);
}
.mm-svg :deep(.markmap-fold) {
  stroke: #34d399;
  stroke-width: 2;
}
/* 节点文字渲染在 foreignObject 里，再兜一层，避免个别环境仍吃默认深灰 */
/* 字号/行高一律交给 --markmap-font，这里不要写死 font-size：
   写死会让屏幕上按一个尺寸排版、导出却按另一个尺寸，行高对不上就会重叠 */
.mm-svg :deep(.markmap-foreign > div > div) {
  color: var(--markmap-text-color);
  font-size: inherit;
  line-height: inherit;
  letter-spacing: 0.2px;
}
</style>

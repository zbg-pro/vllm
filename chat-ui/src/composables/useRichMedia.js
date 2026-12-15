/**
 * 富媒体后处理：mermaid 画图 + highlight.js 给代码上色。
 *
 * 为什么用 MutationObserver 而不是在每个消息组件里调：
 * 消息是流式追加的，渲染点有三处（聊天/知识库问答/代码助手），
 * 统一在 body 上监听新增节点最省事，也不用改各个 v-html 调用点。
 */

let started = false
let timer = null
let mermaidReady = null

/** 代码高亮用 highlight.js（项目里本来就有，体积小、同步 API）；语言名 -> 语法模块 */
const HLJS_MODULES = {
  javascript: () => import('highlight.js/lib/languages/javascript'),
  typescript: () => import('highlight.js/lib/languages/typescript'),
  xml: () => import('highlight.js/lib/languages/xml'),
  css: () => import('highlight.js/lib/languages/css'),
  java: () => import('highlight.js/lib/languages/java'),
  python: () => import('highlight.js/lib/languages/python'),
  go: () => import('highlight.js/lib/languages/go'),
  rust: () => import('highlight.js/lib/languages/rust'),
  c: () => import('highlight.js/lib/languages/c'),
  cpp: () => import('highlight.js/lib/languages/cpp'),
  shell: () => import('highlight.js/lib/languages/shell'),
  json: () => import('highlight.js/lib/languages/json'),
  yaml: () => import('highlight.js/lib/languages/yaml'),
  sql: () => import('highlight.js/lib/languages/sql'),
  markdown: () => import('highlight.js/lib/languages/markdown'),
  diff: () => import('highlight.js/lib/languages/diff'),
}
const HLJS_LANGS = Object.keys(HLJS_MODULES)

/** 语言别名：markdown 里常见的写法 highlight.js 不认 */
const LANG_ALIAS = {
  js: 'javascript', ts: 'typescript', jsx: 'javascript', tsx: 'typescript',
  py: 'python', sh: 'shell', bash: 'shell', zsh: 'shell', console: 'shell',
  yml: 'yaml', md: 'markdown', html: 'xml', vue: 'xml', text: 'plaintext',
  txt: 'plaintext', kotlin: 'java', kt: 'java',
}

let hljsReady = null

async function getHighlighter() {
  if (!hljsReady) {
    hljsReady = (async () => {
      const { default: hljs } = await import('highlight.js/lib/core')
      const entries = await Promise.all(
        HLJS_LANGS.map(async (name) => [name, (await HLJS_MODULES[name]()).default]),
      )
      for (const [name, grammar] of entries) hljs.registerLanguage(name, grammar)
      return hljs
    })()
  }
  return hljsReady
}

/**
 * mermaid 用 public/vendor/mermaid.min.js（官方浏览器包，挂在 globalThis.mermaid）。
 * 不走 npm import：它的 ESM 入口还会引一堆分包，本地装残一个文件就整包构建失败。
 */
const MERMAID_SRC = '/vendor/mermaid.min.js'

function loadScript(src) {
  return new Promise((resolve, reject) => {
    const el = document.createElement('script')
    el.src = src
    el.async = true
    el.onload = resolve
    el.onerror = () => reject(new Error('无法加载 ' + src))
    document.head.appendChild(el)
  })
}

async function getMermaid() {
  if (!mermaidReady) {
    mermaidReady = (async () => {
      if (!globalThis.mermaid) await loadScript(MERMAID_SRC)
      const mermaid = globalThis.mermaid
      if (!mermaid) throw new Error('mermaid 未就绪')
      mermaid.initialize({
        startOnLoad: false,
        theme: 'dark',
        securityLevel: 'loose',
        themeVariables: {
          background: '#0b1220',
          primaryColor: '#065f46',
          primaryTextColor: '#e5e7eb',
          primaryBorderColor: '#10b981',
          lineColor: '#34d399',
          fontSize: '13px',
        },
      })
      return mermaid
    })()
  }
  return mermaidReady
}

/** 把占位的 mermaid 节点画成 SVG */
async function enhanceMermaid(root) {
  const blocks = root.querySelectorAll('.mermaid-block:not([data-done])')
  if (!blocks.length) return
  let mermaid
  try {
    mermaid = await getMermaid()
  } catch (e) {
    blocks.forEach((b) => { b.textContent = '图表库加载失败：' + e.message })
    return
  }
  let seq = 0
  for (const block of blocks) {
    block.dataset.done = '1'
    const code = decodeURIComponent(block.dataset.src || '')
    try {
      // 每个图一个独立 id，否则同页多图会互相覆盖
      const { svg } = await mermaid.render(`mmd-${Date.now()}-${seq++}`, code)
      block.innerHTML = svg
    } catch (e) {
      block.textContent = '图表语法错误：' + (e?.message || e)
      block.classList.add('mermaid-error')
    }
  }
}

/** 给代码块上色 */
async function enhanceCode(root) {
  const blocks = root.querySelectorAll('.code-block:not([data-done])')
  if (!blocks.length) return
  let hljs
  try {
    hljs = await getHighlighter()
  } catch {
    return // 上色失败就保留纯文本，不影响阅读
  }
  for (const block of blocks) {
    block.dataset.done = '1'
    const codeEl = block.querySelector('code')
    if (!codeEl) continue
    const declared = (block.dataset.lang || 'text').toLowerCase()
    const lang = LANG_ALIAS[declared] || declared
    const usable = HLJS_LANGS.includes(lang) ? lang : 'plaintext'
    try {
      const raw = codeEl.textContent
      const html = usable === 'plaintext'
        ? escapeHtml(raw)
        : hljs.highlight(raw, { language: usable, ignoreIllegals: true }).value
      codeEl.innerHTML = html
      block.classList.add('code-done')
    } catch {
      // 单个块失败忽略
    }
  }
}

function escapeHtml(str) {
  return str.replace(/[&<>]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;' }[c]))
}

function enhance(root) {
  if (!root) return
  enhanceCode(root).catch(() => {})
  enhanceMermaid(root).catch(() => {})
}

/** 应用启动时调一次 */
export function startRichMedia() {
  if (started) return
  started = true
  const run = () => {
    clearTimeout(timer)
    timer = setTimeout(() => enhance(document.body), 120)
  }
  new MutationObserver(run).observe(document.body, { childList: true, subtree: true })
}
import MarkdownIt from 'markdown-it'
import katexPlugin from 'markdown-it-katex'

/**
 * 统一 Markdown 渲染：
 * - 公式交给 KaTeX（$行内$ / $$块级$$）
 * - mermaid 代码块先占位，挂载后由 useRichMedia 异步画图
 * - 普通代码块只出结构，配色交给 highlight.js 异步上色（首屏不等它）
 */
const md = new MarkdownIt({
  html: false,
  linkify: true,
  typographer: true,
})

md.use(katexPlugin, { throwOnError: false, errorColor: '#f87171' })

md.renderer.rules.fence = (tokens, idx) => {
  const token = tokens[idx]
  const info = (token.info || '').trim()
  const lang = info.split(/\s+/)[0] || ''
  const raw = token.content

  if (lang === 'mermaid') {
    // data-src 用 encodeURIComponent 存原文，避免引号把属性打断
    return `<div class="mermaid-block" data-src="${encodeURIComponent(raw)}">图表绘制中…</div>`
  }

  const label = md.utils.escapeHtml((lang || 'code').toUpperCase())
  return (
    `<pre class="code-block" data-lang="${md.utils.escapeHtml(lang || 'text')}">` +
    `<div class="code-header"><span class="code-lang-label">${label}</span>` +
    `<button class="code-copy-btn" onclick="copyCode(this)" title="复制代码">📋</button></div>` +
    `<code>${md.utils.escapeHtml(raw)}</code></pre>`
  )
}

export function useMarkdown() {
  const renderMarkdown = (text) => (text ? md.render(text) : '')
  return { renderMarkdown }
}

// 全局代码复制函数
window.copyCode = function (btn) {
  const code = btn.closest('.code-block')?.querySelector('code')?.textContent || ''
  navigator.clipboard.writeText(code).then(() => {
    btn.textContent = '✅'
    setTimeout(() => { btn.textContent = '📋' }, 1500)
  })
}
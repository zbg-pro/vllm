/**
 * 把一次问答会话导出成白底 A4 PDF。
 * html2pdf（html2canvas + jsPDF）走 canvas 排版，中文字体不用额外嵌入。
 * 依赖按需动态加载，不进首屏包。
 */
import MarkdownIt from 'markdown-it'

const md = new MarkdownIt({ html: false, linkify: true, breaks: true })

const PAPER_CSS = `
  .rpt { font-family: -apple-system, "PingFang SC", "Microsoft YaHei", "Helvetica Neue", sans-serif; color: #1f2937; font-size: 13px; line-height: 1.75; }
  .rpt-head { border-bottom: 2px solid #10b981; padding-bottom: 10px; margin-bottom: 18px; }
  .rpt-title { font-size: 22px; font-weight: 700; color: #065f46; margin: 0 0 6px; }
  .rpt-meta { font-size: 11px; color: #6b7280; }
  .rpt-meta span { margin-right: 14px; }
  .qa { margin-bottom: 16px; }
  .qa-q { background: #ecfdf5; border-left: 3px solid #10b981; padding: 8px 10px; font-weight: 600; color: #065f46; border-radius: 0 6px 6px 0; margin-bottom: 8px; white-space: pre-wrap; }
  .qa-a { padding-left: 2px; }
  .qa-a h1, .qa-a h2, .qa-a h3 { font-size: 14px; color: #065f46; margin: 10px 0 6px; }
  .qa-a p { margin: 6px 0; }
  .qa-a ul, .qa-a ol { margin: 6px 0 6px 18px; padding: 0; }
  .qa-a li { margin: 2px 0; }
  .qa-a code { background: #f3f4f6; padding: 1px 4px; border-radius: 3px; font-size: 12px; color: #b91c1c; }
  .qa-a pre { background: #f8fafc; border: 1px solid #e5e7eb; border-radius: 6px; padding: 8px; font-size: 11px; white-space: pre-wrap; word-break: break-all; }
  .qa-a pre code { background: none; color: #334155; padding: 0; }
  .qa-a table { border-collapse: collapse; margin: 8px 0; width: 100%; font-size: 12px; }
  .qa-a th, .qa-a td { border: 1px solid #e5e7eb; padding: 4px 6px; text-align: left; }
  .qa-a th { background: #f0fdf4; }
  .qa-ref { margin-top: 8px; border-top: 1px dashed #d1d5db; padding-top: 6px; font-size: 11px; color: #4b5563; }
  .qa-ref-item { margin: 3px 0; }
  .qa-ref-item b { color: #047857; }
  .rpt-foot { margin-top: 24px; padding-top: 8px; border-top: 1px solid #e5e7eb; font-size: 10px; color: #9ca3af; text-align: center; }
`

function esc(s = '') {
  return String(s).replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]))
}

function stamp() {
  const d = new Date()
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}_${p(d.getHours())}${p(d.getMinutes())}`
}

function humanStamp() {
  const d = new Date()
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

function buildHtml({ title, messages, meta }) {
  const blocks = []
  messages.forEach((m, i) => {
    if (m.role === 'user') {
      blocks.push(`<div class="qa"><div class="qa-q">Q${i + 1}. ${esc(m.content)}</div></div>`)
      return
    }
    const refs = (m.references || [])
      .map((r) => `<div class="qa-ref-item"><b>[参考资料 ${r.index}]</b> ${esc(r.title || '未命名文档')} · 相关度 ${Number(r.similarity ?? 0).toFixed(2)}<br/>${esc(r.snippet || '')}</div>`)
      .join('')
    blocks.push(`
      <div class="qa">
        <div class="qa-a">${md.render(m.content || '')}</div>
        ${refs ? `<div class="qa-ref">参考来源<br/>${refs}</div>` : ''}
      </div>`)
  })

  const metaLine = Object.entries(meta)
    .filter(([, v]) => v)
    .map(([k, v]) => `<span>${esc(k)}：${esc(v)}</span>`)
    .join('')

  return `<div class="rpt"><style>${PAPER_CSS}</style>
    <div class="rpt-head">
      <div class="rpt-title">${esc(title)}</div>
      <div class="rpt-meta"><span>导出时间：${humanStamp()}</span>${metaLine}</div>
    </div>
    ${blocks.join('')}
    <div class="rpt-foot">本报告由 AI 知识库问答系统生成，答案基于所选知识库检索结果，请结合原文核对。</div>
  </div>`
}

export async function exportQaReport({ title = '问答报告', messages = [], meta = {} }) {
  const html2pdf = (await import('html2pdf.js')).default
  const holder = document.createElement('div')
  holder.style.cssText = 'position:fixed;left:-99999px;top:0;width:794px;background:#fff;'
  holder.innerHTML = buildHtml({ title, messages, meta: { ...meta, 问答轮次: Math.ceil(messages.length / 2) } })
  document.body.appendChild(holder)
  try {
    await html2pdf().set({
      margin: [12, 12, 14, 12],
      filename: `${title.replace(/[\\/:*?"<>|]/g, '_')}_${stamp()}.pdf`,
      image: { type: 'jpeg', quality: 0.96 },
      html2canvas: { scale: 2, useCORS: true, backgroundColor: '#ffffff', windowWidth: 794, scrollY: 0 },
      jsPDF: { unit: 'mm', format: 'a4', orientation: 'portrait' },
      pagebreak: { mode: ['css', 'legacy'], avoid: ['.qa-q', '.qa-ref-item', 'pre', 'tr'] },
    }).from(holder.firstElementChild).save()
  } finally {
    holder.remove()
  }
}
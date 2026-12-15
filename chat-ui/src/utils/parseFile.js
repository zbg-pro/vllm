/**
 * 前端文件解析：把 docx / Excel / CSV / 纯文本 直接在浏览器里转成纯文本，
 * 再走现有的「文本上传」接口，后端一行不用改。
 *
 * 不做的事：
 * - PDF：浏览器解析质量差，仍交给后端原文件接口。
 * - 图片 OCR：tesseract.js 首次要联网拉 15MB+ 中文语言包，本机离线场景常常直接失败，
 *   所以图片仍按原流程走后端，不在浏览器里假装能识别。
 */

const TEXT_EXT = ['txt', 'md', 'markdown', 'log', 'json', 'yml', 'yaml', 'html', 'htm', 'xml']
const SHEET_EXT = ['xlsx', 'xls', 'xlsm', 'ods', 'csv']

export function extOf(filename) {
  const m = /\.([^.]+)$/.exec(filename || '')
  return m ? m[1].toLowerCase() : ''
}

/** 这个文件能不能在前端解析（能就别麻烦后端） */
export function canParseLocally(filename) {
  const ext = extOf(filename)
  return ext === 'docx' || SHEET_EXT.includes(ext) || TEXT_EXT.includes(ext)
}

/** 给用户看的能力说明 */
export function localParseHint(filename) {
  const ext = extOf(filename)
  if (ext === 'docx') return '浏览器本地解析 Word'
  if (SHEET_EXT.includes(ext)) return '浏览器本地解析表格（按工作表导出为文本）'
  if (TEXT_EXT.includes(ext)) return '纯文本，直接读取'
  return '走后端解析'
}

async function parseDocx(file) {
  const mammoth = await import('mammoth')
  const { value } = await mammoth.extractRawText({ arrayBuffer: await file.arrayBuffer() })
  return value
}

async function parseSheet(file) {
  const XLSX = await import('xlsx')
  const wb = XLSX.read(await file.arrayBuffer(), { type: 'array' })
  const parts = []
  for (const name of wb.SheetNames) {
    const csv = XLSX.utils.sheet_to_csv(wb.Sheets[name], { blankrows: false })
    if (csv.trim()) parts.push(`## 工作表：${name}\n\n${csv.trim()}`)
  }
  return parts.join('\n\n')
}

/**
 * 解析文件为纯文本
 * @returns {Promise<{text: string, title: string}>}
 */
export async function parseFileToText(file, onProgress) {
  const ext = extOf(file.name)
  const say = (msg) => onProgress && onProgress(msg)

  if (TEXT_EXT.includes(ext)) {
    say('读取文本…')
    return { text: await file.text(), title: file.name }
  }
  if (ext === 'docx') {
    say('解析 Word 文档…')
    return { text: await parseDocx(file), title: file.name.replace(/\.docx$/i, '') }
  }
  if (SHEET_EXT.includes(ext)) {
    say('解析表格…')
    return { text: await parseSheet(file), title: file.name.replace(/\.[^.]+$/, '') }
  }
  throw new Error(`前端不支持解析 .${ext}，请用后端解析或手动粘贴文本`)
}
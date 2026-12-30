import type { CSSProperties } from 'vue'
import type { AppInfo } from '@/api/app'
import type { UserInfo } from '@/api/user'
import type { DocumentDetail } from '@/api/document'
import type { FileItem } from '@/api/file'

export function formatFileSize(bytes?: number | null): string {
  if (bytes === undefined || bytes === null || Number.isNaN(bytes)) return '-'
  if (bytes < 1024) return `${bytes} B`
  const units = ['KB', 'MB', 'GB', 'TB']
  let val = bytes / 1024
  let idx = 0
  while (val >= 1024 && idx < units.length - 1) {
    val /= 1024
    idx++
  }
  return `${val.toFixed(val >= 100 ? 0 : 1)} ${units[idx]}`
}

export function formatDateTime(ts?: number | null): string {
  if (!ts) return '-'
  const d = new Date(ts)
  if (Number.isNaN(d.getTime())) return '-'
  const pad = (n: number) => (n < 10 ? `0${n}` : String(n))
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

export function formatCompactDateTime(ts?: number | null): string {
  if (!ts) return '-'
  const d = new Date(ts)
  if (Number.isNaN(d.getTime())) return '-'
  const pad = (n: number) => (n < 10 ? `0${n}` : String(n))
  return `${d.getFullYear()}${pad(d.getMonth() + 1)}${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

export function formatDate(ts?: number | null): string {
  if (!ts) return '-'
  const d = new Date(ts)
  if (Number.isNaN(d.getTime())) return '-'
  const pad = (n: number) => (n < 10 ? `0${n}` : String(n))
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
}

export function isPdfMime(mime?: string | null): boolean {
  return (mime || '').toLowerCase() === 'application/pdf'
}

export function isPdfConvertible(
  mime?: string | null,
  name?: string | null,
  onlyOfficeEnabled = false,
): boolean {
  const m = (mime || '').toLowerCase()
  const n = (name || '').toLowerCase()
  if (
    m === 'application/pdf'
    || m === 'application/vnd.openxmlformats-officedocument.wordprocessingml.document'
    || m === 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
    || m === 'application/vnd.openxmlformats-officedocument.presentationml.presentation'
    || m === 'application/vnd.oasis.opendocument.text'
    || m === 'application/msword'
    || m === 'application/vnd.ms-excel'
    || m === 'application/vnd.ms-powerpoint'
    || n.endsWith('.pdf')
    || n.endsWith('.doc')
    || n.endsWith('.xls')
    || n.endsWith('.ppt')
  ) {
    return true
  }
  if (onlyOfficeEnabled) {
    return (
      m === 'application/vnd.oasis.opendocument.spreadsheet'
      || m === 'application/vnd.oasis.opendocument.presentation'
      || m === 'application/rtf'
      || m === 'text/rtf'
      || n.endsWith('.ods')
      || n.endsWith('.odp')
      || n.endsWith('.rtf')
    )
  }
  return false
}

export function isMarkdownFile(mime?: string | null, name?: string | null): boolean {
  const m = (mime || '').toLowerCase()
  const n = (name || '').toLowerCase()
  return m === 'text/markdown' || m === 'text/x-markdown' || n.endsWith('.md') || n.endsWith('.markdown')
}

export function isHtmlFile(mime?: string | null, name?: string | null): boolean {
  const m = (mime || '').toLowerCase()
  const n = (name || '').toLowerCase()
  return m === 'text/html' || n.endsWith('.html') || n.endsWith('.htm')
}

export function isImageMime(mime?: string | null): boolean {
  return (mime || '').toLowerCase().startsWith('image/')
}

export function isVideoMime(mime?: string | null): boolean {
  return (mime || '').toLowerCase().startsWith('video/')
}

export function isAudioMime(mime?: string | null): boolean {
  return (mime || '').toLowerCase().startsWith('audio/')
}

export function isTextMime(mime?: string | null): boolean {
  const m = (mime || '').toLowerCase()
  return (
    m.startsWith('text/')
    || m === 'application/json'
    || m === 'application/xml'
    || m === 'application/javascript'
  )
}

export function isTextReaderFile(mime?: string | null, name?: string | null): boolean {
  const n = (name || '').toLowerCase()
  return (
    isTextMime(mime)
    || isMarkdownFile(mime, name)
    || isHtmlFile(mime, name)
    || n.endsWith('.txt')
    || n.endsWith('.csv')
    || n.endsWith('.log')
    || n.endsWith('.json')
    || n.endsWith('.xml')
  )
}

export function hasNativeThumbnail(mime?: string | null): boolean {
  const m = (mime || '').toLowerCase()
  return (
    m === 'application/pdf'
    || m.startsWith('image/')
    || m.startsWith('video/')
    || m === 'application/vnd.openxmlformats-officedocument.wordprocessingml.document'
    || m === 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
    || m === 'application/vnd.openxmlformats-officedocument.presentationml.presentation'
    || m === 'application/msword'
    || m === 'application/vnd.ms-excel'
    || m === 'application/vnd.ms-powerpoint'
    || m === 'application/vnd.oasis.opendocument.text'
    || m === 'text/plain'
    || m === 'text/csv'
    || m === 'text/markdown'
    || m === 'text/x-markdown'
    || m === 'text/html'
  )
}

export function getFileIconClass(mime?: string | null, name?: string | null): string {
  const m = (mime || '').toLowerCase()
  const n = (name || '').toLowerCase()
  if (m === 'application/pdf' || n.endsWith('.pdf')) return 'pi pi-file-pdf'
  if (m.startsWith('image/')) return 'pi pi-image'
  if (m.startsWith('video/')) return 'pi pi-video'
  if (m.startsWith('audio/')) return 'pi pi-volume-up'
  if (m.includes('spreadsheet') || m.includes('excel') || n.endsWith('.xlsx') || n.endsWith('.xls') || n.endsWith('.csv')) return 'pi pi-file-excel'
  if (m.includes('word') || m.includes('opendocument.text') || n.endsWith('.docx') || n.endsWith('.doc') || n.endsWith('.odt')) return 'pi pi-file-word'
  if (m.includes('presentation') || m.includes('powerpoint') || n.endsWith('.pptx') || n.endsWith('.ppt')) return 'pi pi-desktop'
  if (m.includes('zip') || m.includes('archive') || m.includes('compressed') || n.endsWith('.zip') || n.endsWith('.7z') || n.endsWith('.rar')) return 'pi pi-box'
  if (isTextReaderFile(m, n)) return 'pi pi-file-edit'
  return 'pi pi-file'
}

export function getFileIconColor(mime?: string | null, name?: string | null): string {
  const m = (mime || '').toLowerCase()
  const n = (name || '').toLowerCase()
  if (m === 'application/pdf' || n.endsWith('.pdf')) return '#dc2626'
  if (m.startsWith('image/')) return '#9333ea'
  if (m.startsWith('video/')) return '#0891b2'
  if (m.startsWith('audio/')) return '#db2777'
  if (m.includes('spreadsheet') || m.includes('excel') || n.endsWith('.xlsx') || n.endsWith('.xls') || n.endsWith('.csv')) return '#16a34a'
  if (m.includes('word') || m.includes('opendocument.text') || n.endsWith('.docx') || n.endsWith('.doc') || n.endsWith('.odt')) return '#2563eb'
  if (m.includes('presentation') || m.includes('powerpoint') || n.endsWith('.pptx') || n.endsWith('.ppt')) return '#ea580c'
  if (m.includes('zip') || m.includes('archive') || m.includes('compressed') || n.endsWith('.zip') || n.endsWith('.7z') || n.endsWith('.rar')) return '#b45309'
  if (isTextReaderFile(m, n)) return '#475569'
  return '#64748b'
}

export function renderSafeMarkdown(md: string): string {
  if (!md) return ''
  const renderInline = (line: string) => {
    let s = escapeXml(line)
    s = s.replace(/`([^`]+)`/g, '<code>$1</code>')
    s = s.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
    s = s.replace(/__([^_]+)__/g, '<strong>$1</strong>')
    s = s.replace(/\*([^*]+)\*/g, '<em>$1</em>')
    s = s.replace(/_([^_]+)_/g, '<em>$1</em>')
    s = s.replace(/~~([^~]+)~~/g, '<del>$1</del>')
    s = s.replace(
      /\[([^\]]+)\]\((https?:\/\/[^\s)]+|mailto:[^\s)]+)\)/g,
      '<a href="$2" target="_blank" rel="noopener noreferrer">$1</a>',
    )
    return s
  }

  const lines = String(md).replace(/\r\n/g, '\n').split('\n')
  const html: string[] = []
  let inCode = false
  let codeBuf: string[] = []
  let inUl = false
  let inOl = false
  let inTable = false
  let tableRows: string[][] = []

  const closeBlocks = () => {
    if (inUl) { html.push('</ul>'); inUl = false }
    if (inOl) { html.push('</ol>'); inOl = false }
    if (inTable) {
      if (tableRows.length > 0) {
        html.push('<table class="md-table">')
        tableRows.forEach((cells, r) => {
          if (r === 1 && cells.every((c) => /^[:\-\s]+$/.test(c))) return
          const tag = r === 0 ? 'th' : 'td'
          html.push(r === 0 ? '<thead><tr>' : (r === 1 || r === 2 ? '<tbody><tr>' : '<tr>'))
          for (const c of cells) html.push(`<${tag}>${renderInline(c.trim())}</${tag}>`)
          html.push(r === 0 ? '</tr></thead>' : '</tr>')
        })
        if (tableRows.length > 1) html.push('</tbody>')
        html.push('</table>')
      }
      tableRows = []
      inTable = false
    }
  }

  for (const line of lines) {
    if (/^```/.test(line.trim())) {
      closeBlocks()
      if (!inCode) {
        inCode = true
        codeBuf = []
      } else {
        html.push(`<pre class="md-code"><code>${escapeXml(codeBuf.join('\n'))}</code></pre>`)
        inCode = false
      }
      continue
    }
    if (inCode) {
      codeBuf.push(line)
      continue
    }
    if (/^\|(.+)\|$/.test(line.trim())) {
      if (inUl) { html.push('</ul>'); inUl = false }
      if (inOl) { html.push('</ol>'); inOl = false }
      inTable = true
      tableRows.push(line.trim().slice(1, -1).split('|'))
      continue
    }
    if (inTable) closeBlocks()
    if (!line.trim()) {
      closeBlocks()
      continue
    }
    const hMatch = line.match(/^(#{1,6})\s+(.*)$/)
    if (hMatch) {
      closeBlocks()
      const lvl = hMatch[1].length
      html.push(`<h${lvl}>${renderInline(hMatch[2])}</h${lvl}>`)
      continue
    }
    if (/^(\*{3,}|-{3,}|_{3,})$/.test(line.trim())) {
      closeBlocks()
      html.push('<hr />')
      continue
    }
    const bq = line.match(/^>\s?(.*)$/)
    if (bq) {
      closeBlocks()
      html.push(`<blockquote>${renderInline(bq[1])}</blockquote>`)
      continue
    }
    const ul = line.match(/^\s*[-*+]\s+(.*)$/)
    if (ul) {
      if (inOl) { html.push('</ol>'); inOl = false }
      if (!inUl) { html.push('<ul>'); inUl = true }
      html.push(`<li>${renderInline(ul[1])}</li>`)
      continue
    }
    const ol = line.match(/^\s*\d+\.\s+(.*)$/)
    if (ol) {
      if (inUl) { html.push('</ul>'); inUl = false }
      if (!inOl) { html.push('<ol>'); inOl = true }
      html.push(`<li>${renderInline(ol[1])}</li>`)
      continue
    }
    closeBlocks()
    html.push(`<p>${renderInline(line)}</p>`)
  }
  if (inCode) {
    html.push(`<pre class="md-code"><code>${escapeXml(codeBuf.join('\n'))}</code></pre>`)
  }
  closeBlocks()
  return html.join('\n')
}

export function canDownloadFile(
  appInfo: AppInfo | null,
  userInfo: UserInfo | null,
  file?: Partial<FileItem> | null,
  doc?: Partial<DocumentDetail> | null,
  shareAllowExport?: boolean,
): boolean {
  if (shareAllowExport !== undefined) {
    if (!shareAllowExport) return false
    if (doc?.download_blocked_by_tag) return false
    if (doc?.can_download !== undefined) return doc.can_download
    return true
  }
  if (file?.creator && userInfo?.username && file.creator === userInfo.username) {
    return true
  }
  if (doc && doc.can_download !== undefined) {
    return doc.can_download
  }
  if (userInfo?.base_functions?.includes('ADMIN')) {
    return true
  }
  if (doc) {
    if (userInfo?.username && doc.creator && userInfo.username === doc.creator) return true
    if (doc.download_blocked_by_tag) return false
    if (!appInfo || appInfo.file_download !== false) return true
    if (doc.allow_download) return true
    return false
  }
  if (!appInfo || appInfo.file_download !== false) {
    return true
  }
  return false
}

const EN_MONTHS_SHORT = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec']
const EN_MONTHS_FULL = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December']

function formatWatermarkDate(date: Date, pattern?: string): string {
  const fmt = pattern && pattern.trim() ? pattern.trim() : 'dd MMM yyyy'
  const pad2 = (n: number) => (n < 10 ? `0${n}` : String(n))
  return fmt.replace(/yyyy|YYYY|yy|YY|MMMM|MMM|MM|M|dd|DD|d|D/g, (token) => {
    switch (token) {
      case 'yyyy':
      case 'YYYY':
        return String(date.getFullYear())
      case 'yy':
      case 'YY':
        return pad2(date.getFullYear() % 100)
      case 'MMMM':
        return EN_MONTHS_FULL[date.getMonth()]
      case 'MMM':
        return EN_MONTHS_SHORT[date.getMonth()]
      case 'MM':
        return pad2(date.getMonth() + 1)
      case 'M':
        return String(date.getMonth() + 1)
      case 'dd':
      case 'DD':
        return pad2(date.getDate())
      case 'd':
      case 'D':
        return String(date.getDate())
      default:
        return token
    }
  })
}

function escapeXml(str: string): string {
  return str
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&apos;')
}

export function buildWatermarkStyle(
  appInfo: AppInfo | null,
  userInfo: UserInfo | null,
): CSSProperties | null {
  if (!appInfo?.preview_watermark_enabled) return null
  const label = userInfo && !userInfo.anonymous && userInfo.username
    ? (userInfo.name?.trim() ? `${userInfo.name.trim()} (${userInfo.username})` : userInfo.username)
    : 'Guest'
  const dateStr = formatWatermarkDate(new Date(), appInfo.preview_watermark_date_format)
  const text = escapeXml(`${label} · ${dateStr}`)
  const svg =
    `<svg xmlns="http://www.w3.org/2000/svg" width="320" height="220">`
    + `<text x="160" y="115" text-anchor="middle" fill="rgba(128,128,128,0.22)" `
    + `font-family="sans-serif" font-size="14" font-weight="600" transform="rotate(-28 160 115)">${text}</text>`
    + `</svg>`
  return {
    backgroundImage: `url("data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}")`,
    backgroundRepeat: 'repeat',
  }
}

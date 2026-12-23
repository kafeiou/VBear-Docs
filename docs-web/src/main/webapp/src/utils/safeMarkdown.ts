import DOMPurify from 'dompurify'

const ALLOWED_TAGS = ['p', 'br', 'strong', 'em', 'code', 'ul', 'ol', 'li', 'a']
const ALLOWED_ATTR = ['href', 'target', 'rel']

function escapeHtml(raw: string): string {
  return raw
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

function isSafeLinkUrl(rawUrl: string): { safe: boolean; external: boolean; href: string } {
  // Unescape &amp; only for protocol check, strip whitespace/control chars
  const decoded = rawUrl.replace(/&amp;/g, '&').trim()
  if (!decoded || /[\u0000-\u001F\u007F]/.test(decoded)) {
    return { safe: false, external: false, href: '' }
  }
  const lower = decoded.toLowerCase()
  if (lower.startsWith('http://') || lower.startsWith('https://')) {
    return { safe: true, external: true, href: decoded }
  }
  if (lower.startsWith('mailto:') || lower.startsWith('#/')) {
    return { safe: true, external: false, href: decoded }
  }
  return { safe: false, external: false, href: '' }
}

function formatInline(escapedLine: string): string {
  // 1. Protect inline `code` spans first
  const codeSpans: string[] = []
  let text = escapedLine.replace(/`([^`\n]+)`/g, (_m, code: string) => {
    const idx = codeSpans.length
    codeSpans.push(`<code>${code}</code>`)
    return `\u0000CODE${idx}\u0000`
  })

  // 2. Safe whitelist links [label](url)
  text = text.replace(/\[([^\]]+)\]\(([^)\s]+)\)/g, (_m, label: string, url: string) => {
    const check = isSafeLinkUrl(url)
    if (!check.safe) {
      return `${label} (${url})`
    }
    const safeHref = escapeHtml(check.href)
    if (check.external) {
      return `<a href="${safeHref}" target="_blank" rel="noopener noreferrer">${label}</a>`
    }
    return `<a href="${safeHref}">${label}</a>`
  })

  // 3. Bold **text**
  text = text.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')

  // 4. Italic *text*
  text = text.replace(/(^|[^*])\*([^*\n]+)\*(?!\*)/g, '$1<em>$2</em>')

  // 5. Restore inline code spans
  text = text.replace(/\u0000CODE(\d+)\u0000/g, (_m, idxStr: string) => codeSpans[Number(idxStr)] || '')

  return text
}

/**
 * Renders a safe subset of Markdown (bold, italic, inline code, bullet/ordered lists,
 * whitelisted http/https/mailto/#/ links, paragraphs & line breaks) using defense-in-depth:
 * HTML-escapes all raw input first, converts only whitelisted syntax, and sanitizes with DOMPurify.
 */
export function renderSafeMarkdown(input?: string | null): string {
  if (!input) return ''
  const normalized = input.replace(/\r\n?/g, '\n').trim()
  if (!normalized) return ''

  const lines = normalized.split('\n')
  const blocks: string[] = []
  let paragraphLines: string[] = []
  let listType: 'ul' | 'ol' | null = null
  let listItems: string[] = []

  const flushParagraph = () => {
    if (paragraphLines.length > 0) {
      blocks.push(`<p>${paragraphLines.join('<br />')}</p>`)
      paragraphLines = []
    }
  }

  const flushList = () => {
    if (listType && listItems.length > 0) {
      blocks.push(`<${listType}>${listItems.map((i) => `<li>${i}</li>`).join('')}</${listType}>`)
      listType = null
      listItems = []
    }
  }

  for (const rawLine of lines) {
    const trimmed = rawLine.trim()
    if (!trimmed) {
      flushParagraph()
      flushList()
      continue
    }

    const ulMatch = rawLine.match(/^\s*[-*]\s+(.+)$/)
    if (ulMatch) {
      flushParagraph()
      if (listType && listType !== 'ul') flushList()
      listType = 'ul'
      listItems.push(formatInline(escapeHtml(ulMatch[1])))
      continue
    }

    const olMatch = rawLine.match(/^\s*\d+\.\s+(.+)$/)
    if (olMatch) {
      flushParagraph()
      if (listType && listType !== 'ol') flushList()
      listType = 'ol'
      listItems.push(formatInline(escapeHtml(olMatch[1])))
      continue
    }

    flushList()
    paragraphLines.push(formatInline(escapeHtml(rawLine)))
  }

  flushParagraph()
  flushList()

  return DOMPurify.sanitize(blocks.join(''), {
    ALLOWED_TAGS,
    ALLOWED_ATTR,
  })
}

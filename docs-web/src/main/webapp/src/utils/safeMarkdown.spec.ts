import { describe, expect, it } from 'vitest'
import { renderSafeMarkdown } from './safeMarkdown'

describe('renderSafeMarkdown', () => {
  it('renders bold, italic, inline code, paragraphs, and lists', () => {
    const md = [
      '系統將於 **22:00** 進行 *例行維護*，請參考 `BACKUP_GUIDE`。',
      '',
      '- 項目一',
      '- 項目二',
      '',
      '1. 第一步',
      '2. 第二步',
    ].join('\n')

    const html = renderSafeMarkdown(md)
    expect(html).toContain('<strong>22:00</strong>')
    expect(html).toContain('<em>例行維護</em>')
    expect(html).toContain('<code>BACKUP_GUIDE</code>')
    expect(html).toContain('<ul><li>項目一</li><li>項目二</li></ul>')
    expect(html).toContain('<ol><li>第一步</li><li>第二步</li></ol>')
  })

  it('allows whitelisted http/https/mailto/#/ links with safe attributes', () => {
    const html = renderSafeMarkdown(
      '[官網](https://example.com) 與 [內部頁](#/notifications) 與 [信箱](mailto:it@example.com)',
    )
    expect(html).toContain('href="https://example.com"')
    expect(html).toContain('target="_blank"')
    expect(html).toContain('rel="noopener noreferrer"')
    expect(html).toContain('href="#/notifications"')
    expect(html).toContain('href="mailto:it@example.com"')
  })

  it('neutralizes XSS script tags, event handlers, and javascript:/data: links', () => {
    const xss = [
      '<script>alert("xss")</script>',
      '<img src=x onerror=alert(1)>',
      '[惡意連結](javascript:alert(1))',
      '[混淆協議](JaVaScRiPt:alert(2))',
      '[資料協議](data:text/html,<script>alert(3)</script>)',
    ].join('\n')

    const html = renderSafeMarkdown(xss)
    const container = document.createElement('div')
    container.innerHTML = html
    expect(container.querySelectorAll('script')).toHaveLength(0)
    expect(container.querySelectorAll('img')).toHaveLength(0)
    expect(container.querySelectorAll('a')).toHaveLength(0)
    expect(html).not.toContain('<script')
    expect(html).not.toContain('<img')
    expect(html).not.toContain('href="javascript:')
    expect(html).not.toContain('href="data:')
    expect(html).toContain('&lt;script&gt;')
    expect(html).toContain('&lt;img')
  })
})

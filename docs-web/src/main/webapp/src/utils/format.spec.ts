import { describe, expect, it } from 'vitest'
import {
  buildWatermarkStyle,
  canDownloadFile,
  formatDate,
  formatFileSize,
  hasNativeThumbnail,
  isPdfConvertible,
  isTextReaderFile,
  renderSafeMarkdown,
} from './format'
import type { AppInfo } from '@/api/app'
import type { UserInfo } from '@/api/user'

describe('formatFileSize', () => {
  it('formats bytes, KB, and MB cleanly', () => {
    expect(formatFileSize(512)).toBe('512 B')
    expect(formatFileSize(2048)).toBe('2.0 KB')
    expect(formatFileSize(5 * 1024 * 1024)).toBe('5.0 MB')
    expect(formatFileSize(null)).toBe('-')
  })
})

describe('formatDate', () => {
  it('formats timestamps and handles empty input', () => {
    expect(formatDate(null)).toBe('-')
    expect(formatDate(Date.UTC(2026, 0, 15, 12, 0))).toMatch(/^2026-01-1[456]$/)
  })
})

describe('canDownloadFile', () => {
  const restrictedApp = { file_download: false } as AppInfo
  const openApp = { file_download: true } as AppInfo
  const normalUser = { username: 'alice', base_functions: [] } as unknown as UserInfo
  const adminUser = { username: 'admin', base_functions: ['ADMIN'] } as unknown as UserInfo

  it('respects explicit shareAllowExport override first', () => {
    expect(canDownloadFile(openApp, adminUser, null, null, false)).toBe(false)
    expect(canDownloadFile(restrictedApp, normalUser, null, null, true)).toBe(true)
  })

  it('allows download when global file_download is enabled', () => {
    expect(canDownloadFile(openApp, normalUser, null, { creator: 'bob', allow_download: false })).toBe(true)
  })

  it('allows admin even when file_download is disabled', () => {
    expect(canDownloadFile(restrictedApp, adminUser, null, { creator: 'bob', allow_download: false })).toBe(true)
  })

  it('allows creator or allow_download=true document, blocks other users', () => {
    expect(canDownloadFile(restrictedApp, normalUser, null, { creator: 'alice', allow_download: false })).toBe(true)
    expect(canDownloadFile(restrictedApp, normalUser, null, { creator: 'bob', allow_download: true })).toBe(true)
    expect(canDownloadFile(restrictedApp, normalUser, null, { creator: 'bob', allow_download: false })).toBe(false)
  })

  it('enforces tag block_download hard lock even when global file_download and allow_download are true', () => {
    expect(
      canDownloadFile(openApp, normalUser, { creator: 'bob' }, { creator: 'bob', allow_download: true, download_blocked_by_tag: true, can_download: false }),
    ).toBe(false)
    // File uploader remains exempt
    expect(
      canDownloadFile(openApp, normalUser, { creator: 'alice' }, { creator: 'bob', allow_download: false, download_blocked_by_tag: true, can_download: false }),
    ).toBe(true)
    // External share cannot bypass tag block_download even if shareAllowExport is true
    expect(
      canDownloadFile(openApp, normalUser, null, { creator: 'bob', allow_download: true, download_blocked_by_tag: true, can_download: false }, true),
    ).toBe(false)
  })
})

describe('buildWatermarkStyle', () => {
  it('returns null when watermark is disabled', () => {
    expect(buildWatermarkStyle({ preview_watermark_enabled: false } as AppInfo, null)).toBeNull()
  })

  it('returns repeating SVG data URI with user label when enabled', () => {
    const style = buildWatermarkStyle(
      { preview_watermark_enabled: true, preview_watermark_date_format: 'yyyy-MM-dd' } as AppInfo,
      { username: 'alice', name: 'Alice Lin', anonymous: false } as UserInfo,
    )
    expect(style).not.toBeNull()
    expect(String(style?.backgroundImage)).toContain('data:image/svg+xml')
    expect(decodeURIComponent(String(style?.backgroundImage))).toContain('Alice Lin (alice)')
  })
})

describe('file type helpers & renderSafeMarkdown', () => {
  it('detects PDF & Office convertible documents and text reader files', () => {
    expect(isPdfConvertible('application/pdf', 'a.pdf')).toBe(true)
    expect(isPdfConvertible('application/msword', 'a.doc')).toBe(true)
    expect(isPdfConvertible('application/vnd.ms-excel', 'a.xls')).toBe(true)
    expect(isPdfConvertible('application/vnd.ms-powerpoint', 'a.ppt')).toBe(true)
    expect(isPdfConvertible('application/vnd.oasis.opendocument.spreadsheet', 'a.ods', false)).toBe(false)
    expect(isPdfConvertible('application/vnd.oasis.opendocument.spreadsheet', 'a.ods', true)).toBe(true)
    expect(isPdfConvertible('application/rtf', 'a.rtf', false)).toBe(false)
    expect(isPdfConvertible('application/rtf', 'a.rtf', true)).toBe(true)
    expect(isPdfConvertible('application/vnd.openxmlformats-officedocument.wordprocessingml.document', 'a.docx')).toBe(true)
    expect(isTextReaderFile('text/plain', 'notes.txt')).toBe(true)
    expect(isTextReaderFile('application/octet-stream', 'readme.md')).toBe(true)
  })

  it('detects all backend FormatHandler thumbnail MIME types (including legacy Office)', () => {
    expect(hasNativeThumbnail('application/pdf')).toBe(true)
    expect(hasNativeThumbnail('application/vnd.openxmlformats-officedocument.spreadsheetml.sheet')).toBe(true)
    expect(hasNativeThumbnail('application/msword')).toBe(true)
    expect(hasNativeThumbnail('application/vnd.ms-excel')).toBe(true)
    expect(hasNativeThumbnail('application/vnd.ms-powerpoint')).toBe(true)
    expect(hasNativeThumbnail('image/png')).toBe(true)
    expect(hasNativeThumbnail('video/mp4')).toBe(true)
    expect(hasNativeThumbnail('text/plain')).toBe(true)
    expect(hasNativeThumbnail('text/markdown')).toBe(true)
    expect(hasNativeThumbnail('text/x-markdown')).toBe(true)
    expect(hasNativeThumbnail('text/csv')).toBe(true)
    expect(hasNativeThumbnail('text/html')).toBe(true)
    expect(hasNativeThumbnail('application/zip')).toBe(false)
  })

  it('escapes raw HTML while rendering markdown formatting safely', () => {
    const html = renderSafeMarkdown('# Hello\n**Bold** <script>alert(1)</script>')
    expect(html).toContain('<h1>Hello</h1>')
    expect(html).toContain('<strong>Bold</strong>')
    expect(html).not.toContain('<script>')
    expect(html).toContain('&lt;script&gt;')
  })
})

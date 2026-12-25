import { describe, expect, it } from 'vitest'
import {
  classifyDiffCategory,
  filterExcelRowsByContext,
  filterTextLinesByContext,
  getDiffExtension,
  parsePdfPageNumber,
  type ExcelDiffRow,
  type TextDiffLine,
} from './fileDiff'

describe('fileDiff helpers', () => {
  it('classifies extensions into word, excel, text, pdf, or null', () => {
    expect(classifyDiffCategory('contract.docx')).toBe('word')
    expect(classifyDiffCategory('proposal.ODT')).toBe('word')
    expect(classifyDiffCategory('budget.xlsx')).toBe('excel')
    expect(classifyDiffCategory('export.csv')).toBe('excel')
    expect(classifyDiffCategory('notes.txt')).toBe('text')
    expect(classifyDiffCategory('README.md')).toBe('text')
    expect(classifyDiffCategory('Dockerfile')).toBe('text')
    expect(classifyDiffCategory('manual.pdf')).toBe('pdf')
    expect(classifyDiffCategory('legacy.doc')).toBeNull()
    expect(classifyDiffCategory('legacy.xls')).toBeNull()
    expect(classifyDiffCategory('photo.png')).toBeNull()
    expect(getDiffExtension('folder/sub/file.JSON')).toBe('json')
  })

  it('parses PDF page divider markers accurately', () => {
    expect(parsePdfPageNumber('@@PAGE:1@@')).toBe(1)
    expect(parsePdfPageNumber('@@PAGE:42@@')).toBe(42)
    expect(parsePdfPageNumber('normal text @@PAGE:2@@')).toBeNull()
    expect(parsePdfPageNumber(null)).toBeNull()
  })

  it('filters text diff lines by context and inserts collapsed markers', () => {
    const lines: TextDiffLine[] = Array.from({ length: 15 }, (_, i) => ({
      op: i === 7 ? 'MODIFY' : 'EQUAL',
      base_line: i + 1,
      target_line: i + 1,
      base_text: `line ${i + 1}`,
      target_text: i === 7 ? 'line 8 changed' : `line ${i + 1}`,
    }))
    const filtered = filterTextLinesByContext(lines, 2)
    // Indices 0..4 collapsed (5), keep 5..9 (5 lines), indices 10..14 collapsed (5)
    expect(filtered[0]).toEqual({ op: 'COLLAPSED', skipped_count: 5 })
    expect(filtered[filtered.length - 1]).toEqual({ op: 'COLLAPSED', skipped_count: 5 })
    expect(filtered.filter((l) => l.op !== 'COLLAPSED')).toHaveLength(5)
  })

  it('filters excel diff rows by context and inserts collapsed markers', () => {
    const rows: ExcelDiffRow[] = Array.from({ length: 12 }, (_, i) => ({
      op: i === 6 ? 'INSERT' : 'EQUAL',
      base_row: i === 6 ? null : i + 1,
      target_row: i + 1,
      cells: [],
    }))
    const filtered = filterExcelRowsByContext(rows, 2)
    expect(filtered[0]).toEqual({ op: 'COLLAPSED', skipped_count: 4 })
    expect(filtered[filtered.length - 1]).toEqual({ op: 'COLLAPSED', skipped_count: 3 })
    expect(filtered.filter((r) => r.op !== 'COLLAPSED')).toHaveLength(5)
  })
})

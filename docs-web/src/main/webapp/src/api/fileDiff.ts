import api from './client'

export type DiffCategory = 'word' | 'excel' | 'text' | 'pdf'
export type DiffStatus =
  | 'OK'
  | 'IDENTICAL'
  | 'INCOMPATIBLE'
  | 'UNSUPPORTED'
  | 'SCANNED_PDF_NO_TEXT'
  | 'PASSWORD_PROTECTED'
  | 'PARSE_ERROR'

export type DiffOp = 'EQUAL' | 'DELETE' | 'INSERT' | 'MODIFY' | 'COLLAPSED'
export type SheetStatus = 'UNCHANGED' | 'MODIFIED' | 'ADDED' | 'REMOVED'
export type CellOp = 'EQUAL' | 'MODIFIED' | 'ADDED' | 'REMOVED'

export interface DiffVersionMeta {
  id: string
  name: string
  mimetype: string
  version: number
  version_label?: string | null
  size: number
  create_date: number
}

export interface InlineSpan {
  op: 'EQUAL' | 'DELETE' | 'INSERT'
  text: string
}

export interface TextDiffLine {
  op: DiffOp
  base_line?: number | null
  target_line?: number | null
  base_text?: string | null
  target_text?: string | null
  base_spans?: InlineSpan[]
  target_spans?: InlineSpan[]
  skipped_count?: number
}

export interface TextDiffResult {
  base_count: number
  target_count: number
  added_count: number
  removed_count: number
  modified_count: number
  unchanged_count: number
  change_ratio: number
  high_churn: boolean
  diff_truncated: boolean
  total_diff_items: number
  full_text_included: boolean
  fallback_algorithm_used: boolean
  lines: TextDiffLine[]
}

export interface SheetSummaryItem {
  name: string
  status: SheetStatus
  base_rows: number
  target_rows: number
  added_rows: number
  removed_rows: number
  modified_rows: number
  truncated_rows: boolean
  truncated_cols: boolean
}

export interface CellDiff {
  col: number
  op: CellOp
  base?: string | null
  target?: string | null
}

export interface ExcelDiffRow {
  op: DiffOp
  base_row?: number | null
  target_row?: number | null
  cells?: CellDiff[]
  skipped_count?: number
}

export interface SheetDiffDetail {
  sheet_name: string
  status: SheetStatus
  column_headers: string[]
  header_row_values: string[]
  base_row_count: number
  target_row_count: number
  added_rows: number
  removed_rows: number
  modified_rows: number
  unchanged_rows: number
  change_ratio: number
  high_churn: boolean
  truncated_rows: boolean
  truncated_cols: boolean
  diff_truncated: boolean
  total_diff_rows: number
  full_sheet_included: boolean
  total_base_rows_raw: number
  total_target_rows_raw: number
  rows: ExcelDiffRow[]
}

export interface FileDiffResponse {
  status: DiffStatus
  category?: DiffCategory | null
  message?: string | null
  can_download: boolean
  base_ext?: string | null
  target_ext?: string | null
  base_category?: DiffCategory | null
  target_category?: DiffCategory | null
  detected_encoding?: string | null
  input_truncated: boolean
  base_total_units: number
  target_total_units: number
  base: DiffVersionMeta
  target: DiffVersionMeta
  text_diff?: TextDiffResult
  excel_sheets?: SheetSummaryItem[]
  excel_total_sheets?: number
  excel_sheets_truncated?: boolean
  active_sheet_diff?: SheetDiffDetail
}

const WORD_EXTS = new Set(['docx', 'odt'])
const EXCEL_EXTS = new Set(['xlsx', 'csv'])
const PDF_EXTS = new Set(['pdf'])
const TEXT_EXTS = new Set([
  'txt', 'md', 'markdown', 'json', 'xml', 'yaml', 'yml', 'log',
  'html', 'htm', 'ini', 'conf', 'cfg', 'properties', 'sql',
  'sh', 'bash', 'zsh', 'bat', 'cmd', 'ps1',
  'js', 'mjs', 'cjs', 'ts', 'tsx', 'jsx', 'vue', 'css', 'scss', 'less',
  'java', 'kt', 'kts', 'groovy', 'gradle', 'py', 'go', 'rs',
  'c', 'cpp', 'cc', 'cxx', 'h', 'hpp', 'cs', 'php', 'rb', 'swift', 'dart',
  'toml', 'env', 'gitignore', 'dockerignore', 'dockerfile', 'tsv',
])

export function getDiffExtension(fileName?: string | null): string {
  if (!fileName) return ''
  const trimmed = fileName.trim()
  const base = trimmed.slice(Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\')) + 1)
  if (base.toLowerCase() === 'dockerfile') return 'dockerfile'
  const dot = base.lastIndexOf('.')
  if (dot < 0 || dot === base.length - 1) return ''
  return base.slice(dot + 1).toLowerCase()
}

export function classifyDiffCategory(fileName?: string | null): DiffCategory | null {
  const ext = getDiffExtension(fileName)
  if (WORD_EXTS.has(ext)) return 'word'
  if (EXCEL_EXTS.has(ext)) return 'excel'
  if (PDF_EXTS.has(ext)) return 'pdf'
  if (TEXT_EXTS.has(ext)) return 'text'
  return null
}

const PDF_PAGE_RE = /^@@PAGE:(\d+)@@$/

export function parsePdfPageNumber(text?: string | null): number | null {
  if (!text) return null
  const m = PDF_PAGE_RE.exec(text.trim())
  return m ? Number(m[1]) : null
}

/**
 * Filters a full TextDiffLine list down to only changed lines plus ±contextLines neighbors,
 * replacing long unchanged runs with COLLAPSED separators.
 */
export function filterTextLinesByContext(lines: TextDiffLine[], contextLines = 3): TextDiffLine[] {
  if (!lines.length) return []
  const keep = new Array<boolean>(lines.length).fill(false)
  for (let i = 0; i < lines.length; i++) {
    const op = lines[i].op
    if (op !== 'EQUAL') {
      const start = Math.max(0, i - contextLines)
      const end = Math.min(lines.length - 1, i + contextLines)
      for (let k = start; k <= end; k++) {
        keep[k] = true
      }
    }
  }
  const out: TextDiffLine[] = []
  let skipped = 0
  for (let i = 0; i < lines.length; i++) {
    if (keep[i]) {
      if (skipped > 0) {
        out.push({ op: 'COLLAPSED', skipped_count: skipped })
        skipped = 0
      }
      out.push(lines[i])
    } else if (lines[i].op === 'COLLAPSED') {
      skipped += lines[i].skipped_count || 0
    } else {
      skipped++
    }
  }
  if (skipped > 0) {
    out.push({ op: 'COLLAPSED', skipped_count: skipped })
  }
  return out
}

/**
 * Filters Excel diff rows down to changed rows plus ±contextRows neighbors,
 * replacing long unchanged runs with COLLAPSED separators.
 */
export function filterExcelRowsByContext(rows: ExcelDiffRow[], contextRows = 2): ExcelDiffRow[] {
  if (!rows.length) return []
  const keep = new Array<boolean>(rows.length).fill(false)
  for (let i = 0; i < rows.length; i++) {
    if (rows[i].op !== 'EQUAL') {
      const start = Math.max(0, i - contextRows)
      const end = Math.min(rows.length - 1, i + contextRows)
      for (let k = start; k <= end; k++) {
        keep[k] = true
      }
    }
  }
  const out: ExcelDiffRow[] = []
  let skipped = 0
  for (let i = 0; i < rows.length; i++) {
    if (keep[i]) {
      if (skipped > 0) {
        out.push({ op: 'COLLAPSED', skipped_count: skipped })
        skipped = 0
      }
      out.push(rows[i])
    } else if (rows[i].op === 'COLLAPSED') {
      skipped += rows[i].skipped_count || 0
    } else {
      skipped++
    }
  }
  if (skipped > 0) {
    out.push({ op: 'COLLAPSED', skipped_count: skipped })
  }
  return out
}

export async function fetchFileDiff(
  baseId: string,
  targetId: string,
  sheet?: string,
): Promise<FileDiffResponse> {
  const params: Record<string, string> = { base: baseId, target: targetId }
  if (sheet) {
    params.sheet = sheet
  }
  const { data } = await api.get<FileDiffResponse>('/file/diff', { params })
  return data
}

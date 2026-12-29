import { extractApiError } from '@/api/client'
import type {
  GridColumnDef,
  GridColumnType,
  WorkflowFieldType,
  WorkflowFormField,
} from '@/api/workflow'

export const WORKFLOW_FIELD_TYPES: WorkflowFieldType[] = [
  'TEXT',
  'TEXTAREA',
  'NUMBER',
  'DATE',
  'DATE_RANGE',
  'DATETIME_RANGE',
  'SELECT',
  'CHECKBOX_GROUP',
  'CHECKBOX',
  'USER_PICKER',
  'TARGET_PICKER',
  'GRID',
  'LABEL',
]

export type LabelSegment =
  | { type: 'text'; text: string }
  | { type: 'link'; text: string; href: string }

/**
 * Safely parses plain text mixed with Markdown links [text](url) and bare URLs
 * (http://, https://, mailto:) into typed render segments with zero raw HTML.
 */
export function parseLabelSegments(content?: string | null): LabelSegment[] {
  if (!content) return []
  const segments: LabelSegment[] = []
  const pushText = (text: string) => {
    if (!text) return
    const prev = segments[segments.length - 1]
    if (prev && prev.type === 'text') prev.text += text
    else segments.push({ type: 'text', text })
  }
  const pattern =
    /\[([^\]\r\n]+)\]\(((?:https?:\/\/|mailto:)[^\s)\r\n]+)\)|((?:https?:\/\/|mailto:)[^\s<>()\r\n]+)/gi
  let lastIndex = 0
  let match: RegExpExecArray | null
  while ((match = pattern.exec(content)) !== null) {
    if (match.index > lastIndex) {
      pushText(content.slice(lastIndex, match.index))
    }
    if (match[1] !== undefined && match[2] !== undefined) {
      segments.push({ type: 'link', text: match[1], href: match[2] })
    } else if (match[3] !== undefined) {
      let url = match[3]
      let trailing = ''
      const punctMatch = /[.,;:!?。，；：！？、]+$/.exec(url)
      if (punctMatch) {
        trailing = punctMatch[0]
        url = url.slice(0, url.length - trailing.length)
      }
      if (url) {
        segments.push({ type: 'link', text: url, href: url })
      }
      if (trailing) {
        pushText(trailing)
      }
    }
    lastIndex = pattern.lastIndex
  }
  if (lastIndex < content.length) {
    pushText(content.slice(lastIndex))
  }
  return segments
}

export const GRID_COLUMN_TYPES: GridColumnType[] = [
  'TEXT',
  'TEXTAREA',
  'NUMBER',
  'DATE',
  'SELECT',
  'CHECKBOX',
]

export const GRID_MAX_COLUMNS = 20
export const GRID_DEFAULT_MAX_ROWS = 200
export const TARGET_PICKER_MAX = 30

export const TIME_SLOTS_30M: string[] = (() => {
  const slots: string[] = []
  for (let h = 0; h < 24; h++) {
    const hh = h < 10 ? `0${h}` : String(h)
    slots.push(`${hh}:00`)
    slots.push(`${hh}:30`)
  }
  return slots
})()

export interface DateRangeValue {
  start: string
  end: string
}

export interface TargetPickerChip {
  type: 'USER' | 'GROUP'
  name: string
}

export type TranslateFn = (key: string, params?: Record<string, unknown>) => string

export function pad2(n: number): string {
  return n < 10 ? `0${n}` : String(n)
}

export function formatDateToIso(val: unknown): string {
  if (!val) return ''
  if (val instanceof Date && !Number.isNaN(val.getTime())) {
    return `${val.getFullYear()}-${pad2(val.getMonth() + 1)}-${pad2(val.getDate())}`
  }
  return String(val).trim()
}

export function formatDateTimeToIso(val: unknown): string {
  if (!val) return ''
  if (val instanceof Date && !Number.isNaN(val.getTime())) {
    return (
      `${val.getFullYear()}-${pad2(val.getMonth() + 1)}-${pad2(val.getDate())}`
      + `T${pad2(val.getHours())}:${pad2(val.getMinutes())}`
    )
  }
  return String(val).trim()
}

export function parseIsoDateToLocal(str: unknown): Date | null {
  if (!str) return null
  if (str instanceof Date) return Number.isNaN(str.getTime()) ? null : str
  if (typeof str === 'string') {
    const m = /^(\d{4})-(\d{2})-(\d{2})/.exec(str.trim())
    if (m) {
      return new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]))
    }
  }
  return null
}

/**
 * Splits "YYYY-MM-DDTHH:MM" or "YYYY-MM-DD HH:MM" into { date: 'YYYY-MM-DD', time: 'HH:MM' }.
 */
export function splitDateTimeValue(raw: unknown): { date: string; time: string } {
  if (!raw) return { date: '', time: '' }
  const s = formatDateTimeToIso(raw)
  const m = /^(\d{4}-\d{2}-\d{2})[T ](\d{2}:\d{2})/.exec(s)
  if (m) return { date: m[1], time: m[2] }
  const dOnly = /^(\d{4}-\d{2}-\d{2})$/.exec(s)
  if (dOnly) return { date: dOnly[1], time: '' }
  return { date: '', time: '' }
}

export function combineDateTimeValue(dateStr: string, timeStr: string): string {
  const d = (dateStr || '').trim()
  if (!d) return ''
  const t = (timeStr || '').trim() || '00:00'
  return `${d}T${t}`
}

/**
 * Checks whether a main-form field is editable by the workflow initiator.
 * Empty / missing `editable_by` defaults to initiator-only (backward compatible).
 */
export function isFieldEditableByInitiator(field: WorkflowFormField | null | undefined): boolean {
  if (!field || !Array.isArray(field.editable_by) || field.editable_by.length === 0) {
    return true
  }
  return field.editable_by.includes('ALL') || field.editable_by.includes('INITIATOR')
}

export function filterInitiatorFields(
  fields: WorkflowFormField[] | null | undefined,
): WorkflowFormField[] {
  if (!Array.isArray(fields)) return []
  return fields.filter((f) => {
    if (f.type === 'LABEL') {
      if (!Array.isArray(f.visible_to) || f.visible_to.length === 0) return true
      return f.visible_to.includes('ALL') || f.visible_to.includes('INITIATOR')
    }
    return isFieldEditableByInitiator(f)
  })
}

/**
 * Hydrates server JSON `form_data` into interactive model values for Vue 3 inputs:
 * - DATE: string 'YYYY-MM-DD'
 * - DATE_RANGE / DATETIME_RANGE: { start: string, end: string }
 * - CHECKBOX_GROUP: string[]
 * - CHECKBOX: boolean
 * - TARGET_PICKER: Array<{ type: 'USER' | 'GROUP', name: string }>
 * - GRID: Array<Record<string, unknown>>
 */
export function hydrateFormData(
  fields: WorkflowFormField[] | null | undefined,
  rawData: Record<string, unknown> | null | undefined,
): Record<string, unknown> {
  const out: Record<string, unknown> = {}
  const src = rawData && typeof rawData === 'object' ? rawData : {}
  for (const f of fields || []) {
    if (f.type === 'LABEL') continue
    const val = src[f.key]
    if (f.type === 'CHECKBOX') {
      out[f.key] = val === true || val === 'true'
    } else if (f.type === 'CHECKBOX_GROUP') {
      if (Array.isArray(val)) {
        out[f.key] = val.map((x) => String(x))
      } else if (val && typeof val === 'object') {
        out[f.key] = Object.entries(val as Record<string, unknown>)
          .filter(([, checked]) => Boolean(checked))
          .map(([k]) => k)
      } else {
        out[f.key] = []
      }
    } else if (f.type === 'DATE') {
      out[f.key] = formatDateToIso(val)
    } else if (f.type === 'DATE_RANGE') {
      const obj = (val && typeof val === 'object' ? val : {}) as Record<string, unknown>
      out[f.key] = {
        start: formatDateToIso(obj.start),
        end: formatDateToIso(obj.end),
      }
    } else if (f.type === 'DATETIME_RANGE') {
      const obj = (val && typeof val === 'object' ? val : {}) as Record<string, unknown>
      out[f.key] = {
        start: formatDateTimeToIso(obj.start),
        end: formatDateTimeToIso(obj.end),
      }
    } else if (f.type === 'NUMBER') {
      out[f.key] = val === undefined || val === null || val === '' ? null : Number(val)
    } else if (f.type === 'TARGET_PICKER') {
      if (Array.isArray(val)) {
        out[f.key] = val
          .filter(
            (item): item is TargetPickerChip =>
              Boolean(item && typeof item === 'object' && (item as TargetPickerChip).name),
          )
          .map((item) => ({
            type: item.type === 'GROUP' ? 'GROUP' : 'USER',
            name: String(item.name).trim(),
          }))
      } else {
        out[f.key] = []
      }
    } else if (f.type === 'GRID') {
      const rows = Array.isArray(val) ? val : []
      const cols = f.columns || []
      out[f.key] = rows.map((rawRow) => {
        const rowObj = (rawRow && typeof rawRow === 'object' ? rawRow : {}) as Record<string, unknown>
        const nextRow: Record<string, unknown> = {}
        for (const col of cols) {
          const cv = rowObj[col.key]
          if (col.type === 'CHECKBOX') {
            nextRow[col.key] = cv === true || cv === 'true'
          } else if (col.type === 'DATE') {
            nextRow[col.key] = formatDateToIso(cv)
          } else if (col.type === 'NUMBER') {
            nextRow[col.key] = cv === undefined || cv === null || cv === '' ? null : Number(cv)
          } else {
            nextRow[col.key] = cv === undefined || cv === null ? '' : String(cv)
          }
        }
        return nextRow
      })
    } else {
      out[f.key] = val === undefined || val === null ? '' : String(val)
    }
  }
  return out
}

function isGridRowEmpty(row: Record<string, unknown>, cols: GridColumnDef[]): boolean {
  for (const col of cols) {
    const v = row[col.key]
    if (col.type === 'CHECKBOX') {
      if (v === true) return false
    } else if (col.type === 'NUMBER') {
      if (v !== null && v !== undefined && v !== '' && !Number.isNaN(Number(v))) return false
    } else if (col.type === 'DATE') {
      if (formatDateToIso(v)) return false
    } else if (v !== null && v !== undefined && String(v).trim() !== '') {
      return false
    }
  }
  return true
}

/**
 * Serializes interactive form model data into JSON string expected by backend APIs.
 */
export function serializeFormData(
  fields: WorkflowFormField[] | null | undefined,
  formData: Record<string, unknown> | null | undefined,
): string {
  const out: Record<string, unknown> = {}
  const src = formData && typeof formData === 'object' ? formData : {}

  for (const f of fields || []) {
    if (f.type === 'LABEL') continue
    const val = src[f.key]
    if (f.type === 'CHECKBOX') {
      out[f.key] = Boolean(val)
    } else if (f.type === 'CHECKBOX_GROUP') {
      if (Array.isArray(val)) {
        out[f.key] = val.filter((v) => String(v).trim() !== '').map((v) => String(v))
      } else if (val && typeof val === 'object') {
        const selected: string[] = []
        for (const opt of f.options || []) {
          if ((val as Record<string, unknown>)[opt]) selected.push(opt)
        }
        out[f.key] = selected
      } else {
        out[f.key] = []
      }
    } else if (f.type === 'DATE') {
      const s = formatDateToIso(val)
      if (s) out[f.key] = s
    } else if (f.type === 'DATE_RANGE') {
      const obj = (val && typeof val === 'object' ? val : {}) as Record<string, unknown>
      const s = formatDateToIso(obj.start)
      const e = formatDateToIso(obj.end)
      if (s || e) out[f.key] = { start: s, end: e }
    } else if (f.type === 'DATETIME_RANGE') {
      const obj = (val && typeof val === 'object' ? val : {}) as Record<string, unknown>
      const s = formatDateTimeToIso(obj.start)
      const e = formatDateTimeToIso(obj.end)
      if (s || e) out[f.key] = { start: s, end: e }
    } else if (f.type === 'NUMBER') {
      if (val !== null && val !== undefined && val !== '' && !Number.isNaN(Number(val))) {
        out[f.key] = Number(val)
      }
    } else if (f.type === 'USER_PICKER') {
      const s = val ? String(val).trim() : ''
      if (s) out[f.key] = s
    } else if (f.type === 'TARGET_PICKER') {
      const items = Array.isArray(val) ? val : []
      const cleaned: TargetPickerChip[] = []
      const seen = new Set<string>()
      for (const item of items) {
        if (!item || typeof item !== 'object') continue
        const t = (item as TargetPickerChip).type === 'GROUP' ? 'GROUP' : 'USER'
        const n = String((item as TargetPickerChip).name || '').trim()
        if (!n) continue
        const dk = `${t}:${n}`
        if (seen.has(dk)) continue
        seen.add(dk)
        cleaned.push({ type: t, name: n })
      }
      if (cleaned.length > 0) out[f.key] = cleaned
    } else if (f.type === 'GRID') {
      const cols = f.columns || []
      const rows = Array.isArray(val) ? val : []
      const serializedRows: Record<string, unknown>[] = []
      for (const rawRow of rows) {
        if (!rawRow || typeof rawRow !== 'object') continue
        const rowObj = rawRow as Record<string, unknown>
        if (isGridRowEmpty(rowObj, cols)) continue
        const sr: Record<string, unknown> = {}
        for (const col of cols) {
          const cv = rowObj[col.key]
          if (col.type === 'CHECKBOX') {
            sr[col.key] = Boolean(cv)
          } else if (col.type === 'NUMBER') {
            if (cv !== null && cv !== undefined && cv !== '' && !Number.isNaN(Number(cv))) {
              sr[col.key] = Number(cv)
            }
          } else if (col.type === 'DATE') {
            const ds = formatDateToIso(cv)
            if (ds) sr[col.key] = ds
          } else {
            const str = cv !== null && cv !== undefined ? String(cv).trim() : ''
            if (str) sr[col.key] = str
          }
        }
        serializedRows.push(sr)
      }
      if (serializedRows.length > 0) {
        out[f.key] = serializedRows
      }
    } else {
      const s = val !== null && val !== undefined ? String(val).trim() : ''
      if (s) out[f.key] = s
    }
  }
  return JSON.stringify(out)
}

/**
 * Validates form data client-side against field definitions.
 * Returns localized error message string, or empty string if valid.
 */
export function validateWorkflowForm(
  fields: WorkflowFormField[] | null | undefined,
  formData: Record<string, unknown> | null | undefined,
  t: TranslateFn,
): string {
  const src = formData && typeof formData === 'object' ? formData : {}
  for (const f of fields || []) {
    if (f.type === 'LABEL') continue
    const val = src[f.key]
    if (f.type === 'DATE_RANGE' || f.type === 'DATETIME_RANGE') {
      const obj = (val && typeof val === 'object' ? val : {}) as Record<string, unknown>
      const s = f.type === 'DATE_RANGE' ? formatDateToIso(obj.start) : formatDateTimeToIso(obj.start)
      const e = f.type === 'DATE_RANGE' ? formatDateToIso(obj.end) : formatDateTimeToIso(obj.end)
      if (f.required && (!s || !e)) {
        return t('workflow_form.err_required', { label: f.label })
      }
      if ((s && !e) || (!s && e)) {
        return t('workflow_form.err_range_both', { label: f.label })
      }
      if (s && e && e < s) {
        return t('workflow_form.err_range_order', { label: f.label })
      }
    } else if (f.type === 'CHECKBOX') {
      if (f.required && !val) {
        return t('workflow_form.err_required', { label: f.label })
      }
    } else if (f.type === 'CHECKBOX_GROUP') {
      const selectedCount = Array.isArray(val)
        ? val.length
        : val && typeof val === 'object'
          ? Object.values(val as Record<string, unknown>).filter(Boolean).length
          : 0
      if (f.required && selectedCount === 0) {
        return t('workflow_form.err_required', { label: f.label })
      }
    } else if (f.type === 'NUMBER') {
      const hasVal = val !== null && val !== undefined && val !== '' && !Number.isNaN(Number(val))
      if (f.required && !hasVal) {
        return t('workflow_form.err_required', { label: f.label })
      }
      if (hasVal) {
        const num = Number(val)
        if (f.min !== undefined && f.min !== null && num < Number(f.min)) {
          return t('workflow_form.err_min', { label: f.label, min: f.min })
        }
        if (f.max !== undefined && f.max !== null && num > Number(f.max)) {
          return t('workflow_form.err_max', { label: f.label, max: f.max })
        }
      }
    } else if (f.type === 'USER_PICKER') {
      if (f.required && (!val || !String(val).trim())) {
        return t('workflow_form.err_required', { label: f.label })
      }
    } else if (f.type === 'TARGET_PICKER') {
      const items = Array.isArray(val) ? val : []
      if (f.required && items.length === 0) {
        return t('workflow_form.err_required', { label: f.label })
      }
      if (items.length > TARGET_PICKER_MAX) {
        return t('workflow_form.err_max', { label: f.label, max: TARGET_PICKER_MAX })
      }
    } else if (f.type === 'GRID') {
      const cols = f.columns || []
      const rows = Array.isArray(val) ? val : []
      const maxRows = f.max_rows || GRID_DEFAULT_MAX_ROWS
      const nonEmptyRows: Array<{ row: Record<string, unknown>; rowNum: number }> = []
      rows.forEach((r, idx) => {
        if (r && typeof r === 'object' && !isGridRowEmpty(r as Record<string, unknown>, cols)) {
          nonEmptyRows.push({ row: r as Record<string, unknown>, rowNum: idx + 1 })
        }
      })
      if (f.required && nonEmptyRows.length === 0) {
        return t('workflow_form.err_required', { label: f.label })
      }
      if (nonEmptyRows.length > maxRows) {
        return t('workflow_form.err_grid_max_rows', { label: f.label, max: maxRows })
      }
      for (const { row, rowNum } of nonEmptyRows) {
        for (const col of cols) {
          const cv = row[col.key]
          if (col.type === 'CHECKBOX') {
            if (col.required && !cv) {
              return t('workflow_form.err_grid_cell_required', {
                label: f.label,
                row: rowNum,
                col: col.label,
              })
            }
          } else if (col.type === 'NUMBER') {
            const hasNum = cv !== null && cv !== undefined && cv !== '' && !Number.isNaN(Number(cv))
            if (col.required && !hasNum) {
              return t('workflow_form.err_grid_cell_required', {
                label: f.label,
                row: rowNum,
                col: col.label,
              })
            }
            if (hasNum) {
              const num = Number(cv)
              if (col.min !== undefined && col.min !== null && num < Number(col.min)) {
                return t('workflow_form.err_min', {
                  label: `${f.label} #${rowNum} ${col.label}`,
                  min: col.min,
                })
              }
              if (col.max !== undefined && col.max !== null && num > Number(col.max)) {
                return t('workflow_form.err_max', {
                  label: `${f.label} #${rowNum} ${col.label}`,
                  max: col.max,
                })
              }
            }
          } else if (col.type === 'DATE') {
            if (col.required && !formatDateToIso(cv)) {
              return t('workflow_form.err_grid_cell_required', {
                label: f.label,
                row: rowNum,
                col: col.label,
              })
            }
          } else {
            if (col.required && (cv === null || cv === undefined || String(cv).trim() === '')) {
              return t('workflow_form.err_grid_cell_required', {
                label: f.label,
                row: rowNum,
                col: col.label,
              })
            }
          }
        }
      }
    } else if (f.type === 'DATE') {
      if (f.required && !formatDateToIso(val)) {
        return t('workflow_form.err_required', { label: f.label })
      }
    } else {
      if (f.required && (val === null || val === undefined || String(val).trim() === '')) {
        return t('workflow_form.err_required', { label: f.label })
      }
    }
  }
  return ''
}

/**
 * Escapes a single CSV cell and neutralizes spreadsheet formula injection (=, +, -, @, tab, CR).
 */
export function escapeCsvCell(raw: unknown): string {
  let s = raw === null || raw === undefined ? '' : String(raw)
  if (/^[=+\-@\t\r]/.test(s)) {
    s = `'${s}`
  }
  if (/[",\r\n]/.test(s)) {
    s = `"${s.replace(/"/g, '""')}"`
  }
  return s
}

export function buildGridCsv(
  field: WorkflowFormField,
  rows: Array<Record<string, unknown>>,
  t: TranslateFn,
): string {
  const cols = field.columns || []
  const lines: string[] = []
  const header = ['#', ...cols.map((c) => (c.unit ? `${c.label} (${c.unit})` : c.label))]
  lines.push(header.map(escapeCsvCell).join(','))
  rows.forEach((row, idx) => {
    const cells: string[] = [String(idx + 1)]
    for (const col of cols) {
      const v = row[col.key]
      if (col.type === 'CHECKBOX') {
        cells.push(v ? t('yes') : t('no'))
      } else if (col.type === 'DATE') {
        cells.push(formatDateToIso(v))
      } else {
        cells.push(v === null || v === undefined ? '' : String(v))
      }
    }
    lines.push(cells.map(escapeCsvCell).join(','))
  })
  return `\uFEFF${lines.join('\r\n')}`
}

export function downloadGridCsv(
  field: WorkflowFormField,
  rows: Array<Record<string, unknown>>,
  t: TranslateFn,
): void {
  const csv = buildGridCsv(field, rows, t)
  const blob = new Blob([csv], { type: 'text/csv;charset=utf-8;' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  const safeName = (field.label || field.key || 'grid').replace(/[\\/:*?"<>|]/g, '_')
  a.href = url
  a.download = `${safeName}.csv`
  document.body.appendChild(a)
  a.click()
  document.body.removeChild(a)
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

/**
 * Formats step comment including auto-skip sentinel codes and localized [Proxy: target] prefix.
 */
export function formatStepComment(
  comment: string | null | undefined,
  t: TranslateFn,
  formatUserDisplay?: (username: string) => string,
  formatGroupDisplay?: (groupName: string) => string,
): string {
  if (!comment) return ''
  if (comment === 'AUTO_SKIPPED_SAME_REVIEWER') {
    return t('workflow_center.auto_skipped_note')
  }
  if (comment === 'AUTO_SKIPPED_NO_TARGET') {
    return t('workflow_center.auto_skipped_no_target')
  }
  if (comment === 'AUTO_SKIPPED_CONDITION') {
    return t('workflow_center.auto_skipped_condition')
  }
  if (comment === 'AUTO_SKIPPED_PARALLEL_ANY') {
    return t('workflow_center.auto_skipped_parallel_any')
  }
  if (comment === 'AUTO_DELEGATION_SKIPPED_NO_DELEGATE') {
    return t('workflow_center.auto_del_skipped_no_delegate')
  }
  if (comment === 'AUTO_DELEGATION_SKIPPED_NO_DATE') {
    return t('workflow_center.auto_del_skipped_no_date')
  }
  if (comment === 'AUTO_DELEGATION_SKIPPED_ADMIN') {
    return t('workflow_center.auto_del_skipped_admin')
  }
  if (comment.startsWith('AUTO_DELEGATION_SKIPPED_NOT_LISTED|')) {
    const rawUser = comment.slice('AUTO_DELEGATION_SKIPPED_NOT_LISTED|'.length).trim()
    const user = formatUserDisplay ? formatUserDisplay(rawUser) : rawUser
    return t('workflow_center.auto_del_skipped_not_listed', { user })
  }
  if (comment.startsWith('AUTO_DELEGATION_ACTIVATED|')) {
    const rest = comment.slice('AUTO_DELEGATION_ACTIVATED|'.length)
    const sep = rest.indexOf('|')
    const csvUsers = sep >= 0 ? rest.slice(0, sep) : rest
    const period = sep >= 0 ? rest.slice(sep + 1) : ''
    const users = csvUsers
      .split(',')
      .map((u) => u.trim())
      .filter(Boolean)
      .map((u) => (formatUserDisplay ? formatUserDisplay(u) : u))
      .join(', ')
    return t('workflow_center.auto_del_activated', { users, period })
  }
  if (comment.startsWith('[Proxy: ')) {
    const closeIdx = comment.indexOf(']')
    if (closeIdx > 8) {
      const origTarget = comment.slice(8, closeIdx).trim()
      const rest = comment.slice(closeIdx + 1).trim()
      const proxyLabel = t('workflow_center.proxy_label')
      let prefix: string
      if (!origTarget || origTarget === 'UNASSIGNED' || origTarget === '-') {
        prefix = `[${proxyLabel}]`
      } else {
        const resolvedGroup = formatGroupDisplay ? formatGroupDisplay(origTarget) : origTarget
        const localizedTarget =
          resolvedGroup && resolvedGroup !== origTarget
            ? resolvedGroup
            : formatUserDisplay
              ? formatUserDisplay(origTarget)
              : origTarget
        prefix = `[${proxyLabel}: ${localizedTarget}]`
      }
      return rest ? `${prefix}\n\n${rest}` : prefix
    }
  }
  return comment
}

/**
 * Translates backend workflow error responses into localized user-facing messages.
 * Fixes legacy errType typo for ReturnToSelfNotAllowed, RouteFilesRequired, and RejectNotAllowed.
 */
export function translateWorkflowError(
  err: unknown,
  fallbackKey: string,
  t: TranslateFn,
  fields?: WorkflowFormField[],
): string {
  const info = extractApiError(err)
  const type = info.type || ''
  const msg = info.message || ''

  const resolveFieldLabel = (keyOrMsg: string): string => {
    if (!keyOrMsg) return ''
    const found = (fields || []).find((f) => f.key === keyOrMsg)
    return found?.label || keyOrMsg
  }

  switch (type) {
    case 'SelfAssignmentNotAllowed': {
      const mSelf = msg.match(/field\s+'([^']+)'/i)
      const fieldLabel = resolveFieldLabel(mSelf ? mSelf[1] : '')
      return t('workflow_error.self_assignment', { field: fieldLabel || '-' })
    }
    case 'ManagerNotConfigured':
      return t('workflow_error.manager_not_configured')
    case 'DepartmentRequired':
      return t('workflow_error.department_required')
    case 'StepUnassigned':
      return t('workflow_error.step_unassigned')
    case 'ProxyCommentRequired':
      return t('workflow_error.proxy_comment_required')
    case 'NoExecutableSteps':
      return t('workflow_error.no_executable_steps')
    case 'UploadRequired':
      return t('document.view.workflow_upload_required_error')
    case 'RunningRoute':
      return t('workflow_error.running_route')
    case 'StepAlreadyCompleted':
      return t('workflow_error.step_already_completed')
    case 'SameTargetNotAllowed':
      return t('workflow_error.same_target_not_allowed')
    case 'InvalidRouteModel':
      return t('workflow_error.invalid_route_model')
    case 'ReturnToSelfNotAllowed':
      return t('workflow_error.return_to_self_not_allowed')
    case 'RouteFilesRequired':
      return t('workflow_error.route_files_required')
    case 'RejectNotAllowed':
      return t('workflow_error.reject_not_allowed')
    default:
      break
  }

  if (msg) {
    const mReq = msg.match(/^Field\s+'([^']+)'\s+is required$/i)
    if (mReq) return t('workflow_form.err_required', { label: mReq[1] })
    const mFormUserReq = msg.match(/^Form user field\s+'([^']+)'\s+is required/i)
    if (mFormUserReq) {
      return t('workflow_form.err_required', { label: resolveFieldLabel(mFormUserReq[1]) })
    }
    const mEndBefore = msg.match(/^Field\s+'([^']+)'\s+end date(?:-time)? cannot be before start/i)
    if (mEndBefore) return t('workflow_form.err_range_order', { label: mEndBefore[1] })
    const mBoth = msg.match(/^Field\s+'([^']+)'\s+requires both start and end/i)
    if (mBoth) return t('workflow_form.err_range_both', { label: mBoth[1] })
    const mInactive = msg.match(/^Selected user\s+'([^']+)'\s+is not active$/i)
    if (mInactive) return t('workflow_error.selected_user_inactive', { user: mInactive[1] })
    if (/^description must not be empty$/i.test(msg)) return t('workflow_error.description_required')
    if (/^Reassignment reason is required$/i.test(msg)) {
      return t('workflow_error.reassign_reason_required')
    }
    if (/^Cancellation reason is required$/i.test(msg)) {
      return t('workflow_error.cancel_reason_required')
    }
    if (/^Rejection reason is required$/i.test(msg)) {
      return t('workflow_error.reject_reason_required')
    }
    return msg
  }
  return fallbackKey ? t(fallbackKey) : ''
}

export function generateFieldKey(existingKeys: string[], prefix = 'f'): string {
  const used = new Set(existingKeys)
  let n = existingKeys.length + 1
  while (used.has(`${prefix}_${n}`)) n++
  return `${prefix}_${n}`
}

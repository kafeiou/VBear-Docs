import api from './client'

export type OnlyOfficeEditableType = 'word' | 'cell' | 'slide' | 'pdf'

const WORD_EDIT_EXTS = new Set(['docx', 'odt'])
const CELL_EDIT_EXTS = new Set(['xlsx', 'ods', 'csv'])
const SLIDE_EDIT_EXTS = new Set(['pptx', 'odp'])
const PDF_EDIT_EXTS = new Set(['pdf'])

export const ONLYOFFICE_EDITABLE_EXTENSIONS = new Set([
  ...WORD_EDIT_EXTS,
  ...CELL_EDIT_EXTS,
  ...SLIDE_EDIT_EXTS,
  ...PDF_EDIT_EXTS,
])

// PDF intentionally uses the built-in PDF.js preview rather than OnlyOffice view-only mode.
export const ONLYOFFICE_VIEWABLE_EXTENSIONS = new Set([
  ...WORD_EDIT_EXTS,
  ...CELL_EDIT_EXTS,
  ...SLIDE_EDIT_EXTS,
  'doc',
  'xls',
  'ppt',
])

export function getFileExtension(fileName?: string | null): string {
  if (!fileName) return ''
  const dot = fileName.lastIndexOf('.')
  if (dot < 0 || dot === fileName.length - 1) return ''
  return fileName.substring(dot + 1).trim().toLowerCase()
}

export function getOnlyOfficeEditableType(fileName?: string | null): OnlyOfficeEditableType | null {
  const ext = getFileExtension(fileName)
  if (WORD_EDIT_EXTS.has(ext)) return 'word'
  if (CELL_EDIT_EXTS.has(ext)) return 'cell'
  if (SLIDE_EDIT_EXTS.has(ext)) return 'slide'
  if (PDF_EDIT_EXTS.has(ext)) return 'pdf'
  return null
}

export function isOnlyOfficeEditable(fileName?: string | null, allowedTypes?: string[]): boolean {
  const docType = getOnlyOfficeEditableType(fileName)
  if (!docType) return false
  if (Array.isArray(allowedTypes)) {
    return allowedTypes.includes(docType)
  }
  return true
}

export function isOnlyOfficeViewable(fileName?: string | null): boolean {
  return ONLYOFFICE_VIEWABLE_EXTENSIONS.has(getFileExtension(fileName))
}

export function buildOnlyOfficeEditorUrl(
  documentId: string,
  fileId: string,
  mode: 'edit' | 'view',
): string {
  const base = `${window.location.origin}${window.location.pathname}`
  return `${base}#/onlyoffice/${encodeURIComponent(documentId)}/${encodeURIComponent(fileId)}?mode=${mode}`
}

export interface OnlyOfficeEditorConfigResponse {
  public_url: string
  script_url: string
  mode: 'edit' | 'view'
  document_id: string
  document_title: string
  file_id: string
  file_name: string
  file_version: string
  can_download: boolean
  editing_users_count: number
  config: Record<string, unknown>
}

export async function fetchOnlyOfficeEditorConfig(
  fileId: string,
  params: { mode?: 'edit' | 'view'; lang?: string; theme?: 'dark' | 'light' },
): Promise<OnlyOfficeEditorConfigResponse> {
  const { data } = await api.get<OnlyOfficeEditorConfigResponse>(
    `/onlyoffice/config/${encodeURIComponent(fileId)}`,
    { params },
  )
  return data
}

import api from './client'

export const ONLYOFFICE_EDITABLE_EXTENSIONS = new Set([
  'docx',
  'xlsx',
  'pptx',
  'odt',
  'ods',
  'odp',
  'csv',
])

export const ONLYOFFICE_VIEWABLE_EXTENSIONS = new Set([
  ...ONLYOFFICE_EDITABLE_EXTENSIONS,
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

export function isOnlyOfficeEditable(fileName?: string | null): boolean {
  return ONLYOFFICE_EDITABLE_EXTENSIONS.has(getFileExtension(fileName))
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

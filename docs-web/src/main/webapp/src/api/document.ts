import api, { toFormBody } from './client'

export interface DocumentTagRef {
  id: string
  name: string
  color?: string
  parent?: string
  personal_root?: boolean
  block_download?: boolean
  effective_block_download?: boolean
}

export interface DocumentRelationRef {
  id: string
  title: string
  source?: boolean
}

export interface DocumentMetadataItem {
  id: string
  name: string
  type: 'STRING' | 'INTEGER' | 'FLOAT' | 'DATE' | 'BOOLEAN'
  value?: string | number | boolean | null
}

export interface DocumentAclItem {
  id: string
  type: 'USER' | 'GROUP' | 'SHARE'
  perm: 'READ' | 'WRITE'
  name: string
  allow_export?: boolean
  allow_upload?: boolean
  upload_only?: boolean
  require_uploader_name?: boolean
  expire_date?: number | null
  expired?: boolean
  max_upload_count?: number | null
  source_id?: string
  source_name?: string
  source_color?: string
}

export interface DocumentListItem {
  id: string
  title: string
  description?: string
  create_date: number
  update_date?: number
  language: string
  shared: boolean
  active_route: boolean
  current_step_name?: string
  file_id?: string
  file_count: number
  primary_file_name?: string
  primary_file_mimetype?: string
  tags: DocumentTagRef[]
  highlight?: string
}

export interface DocumentDetail {
  id: string
  title: string
  description?: string
  subject?: string
  identifier?: string
  publisher?: string
  format?: string
  source?: string
  type?: string
  coverage?: string
  rights?: string
  create_date: number
  update_date?: number
  language: string
  shared: boolean
  file_count: number
  creator: string
  creator_name?: string
  writable: boolean
  allow_download?: boolean
  can_download?: boolean
  can_change_allow_download?: boolean
  download_blocked_by_tag?: boolean
  download_exempt?: boolean
  download_blocking_tag_names?: string[]
  workflow_delegated_only?: boolean
  share_allow_export?: boolean
  share_allow_upload?: boolean
  share_upload_only?: boolean
  share_require_uploader_name?: boolean
  share_expire_date?: number | null
  share_current_file_count?: number
  share_max_upload_count?: number | null
  share_upload_limit_reached?: boolean
  contributors?: Array<{ username: string; name?: string; email?: string }>
  tags: DocumentTagRef[]
  relations: DocumentRelationRef[]
  acls: DocumentAclItem[]
  metadata: DocumentMetadataItem[]
  inherited_acls?: DocumentAclItem[]
  route_step?: Record<string, unknown>
  route_steps?: Record<string, unknown>[]
}

export interface DocumentListResponse {
  total: number
  documents: DocumentListItem[]
  suggestions?: string[]
}

export async function listDocuments(params: {
  limit?: number
  offset?: number
  sort_column?: number
  asc?: boolean
  search?: string
  tz_offset?: number
}): Promise<DocumentListResponse> {
  const { data } = await api.get<DocumentListResponse>('/document/list', { params })
  return {
    total: data?.total ?? 0,
    documents: data?.documents ?? [],
    suggestions: data?.suggestions ?? [],
  }
}

export async function getDocument(id: string, shareId?: string): Promise<DocumentDetail> {
  const params = shareId ? { share: shareId } : undefined
  const { data } = await api.get<DocumentDetail>(`/document/${encodeURIComponent(id)}`, { params })
  return data
}

export interface DocumentSavePayload {
  title: string
  description?: string
  subject?: string
  identifier?: string
  publisher?: string
  format?: string
  source?: string
  type?: string
  coverage?: string
  rights?: string
  create_date?: number
  language: string
  tags?: string[]
  relations?: string[]
  allow_download?: boolean
  metadata_id?: string[]
  metadata_value?: string[]
}

export async function createDocument(payload: DocumentSavePayload): Promise<{ id: string }> {
  const { data } = await api.put<{ id: string }>('/document', toFormBody(payload as unknown as Record<string, unknown>))
  return data
}

export async function updateDocument(id: string, payload: DocumentSavePayload): Promise<{ id: string }> {
  const { data } = await api.post<{ id: string }>(
    `/document/${encodeURIComponent(id)}`,
    toFormBody(payload as unknown as Record<string, unknown>),
  )
  return data
}

export async function deleteDocument(id: string): Promise<void> {
  await api.delete(`/document/${encodeURIComponent(id)}`)
}

export async function updateDocumentTags(
  id: string,
  tags: string[],
  preserveHidden = true,
): Promise<{ tags: DocumentTagRef[] }> {
  const { data } = await api.post<{ tags?: DocumentTagRef[] }>(
    `/document/${encodeURIComponent(id)}/tags`,
    toFormBody({ tags, preserve_hidden: preserveHidden }),
  )
  return { tags: data?.tags ?? [] }
}

export async function importEmlDocument(file: File): Promise<{ id: string }> {
  const formData = new FormData()
  formData.append('file', file, encodeURIComponent(file.name))
  const { data } = await api.put<{ id: string }>('/document/eml', formData, {
    headers: { 'Content-Type': 'multipart/form-data' },
  })
  return data
}

export function buildDocumentPdfUrl(
  id: string,
  options: { metadata?: boolean; comments?: boolean; fitimagetopage?: boolean; margin?: number; share?: string },
): string {
  const q = new URLSearchParams()
  if (options.metadata) q.set('metadata', 'true')
  if (options.comments) q.set('comments', 'true')
  if (options.fitimagetopage) q.set('fitimagetopage', 'true')
  if (options.margin !== undefined) q.set('margin', String(options.margin))
  if (options.share) q.set('share', options.share)
  return `api/document/${encodeURIComponent(id)}/pdf?${q.toString()}`
}

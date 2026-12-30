import api, { toFormBody } from './client'
import type { DocumentAclItem } from './document'

export interface TagItem {
  id: string
  name: string
  color?: string
  parent?: string
  description?: string
  order?: number
  create_date?: number
  creator?: string
  inherit_acl?: boolean
  hidden?: boolean
  effective_hidden?: boolean
  block_download?: boolean
  effective_block_download?: boolean
  block_download_inherited_from?: string
  can_manage_block_download?: boolean
  is_container?: boolean
  personal_root?: boolean
  is_personal?: boolean
  writable?: boolean
  direct_document_count?: number
  count?: number
  plugin_protected?: boolean
}

export interface TagInheritedAcl {
  perm: 'READ' | 'WRITE'
  id: string
  name?: string
  type: 'USER' | 'GROUP'
  source_tag_id?: string
  source_tag_name?: string
  source_name?: string
  source_color?: string
}

export interface TagDetail extends TagItem {
  acls: DocumentAclItem[]
  inherited_acls?: TagInheritedAcl[]
  plugin_protected?: boolean
  plugin_in_use?: boolean
  plugin_ref_reason?: string
}

export interface TreeDocumentItem {
  id: string
  title: string
  create_date?: number
  file_count: number
  writable: boolean
  creator?: string
  primary_file_name?: string
  primary_file_mimetype?: string
}

export interface TreeDocumentPage {
  total: number
  documents: TreeDocumentItem[]
}

export interface MetadataDef {
  id: string
  name: string
  type: 'STRING' | 'INTEGER' | 'FLOAT' | 'DATE' | 'BOOLEAN'
}

export interface TagSavePayload {
  name?: string
  color?: string
  description?: string
  parent?: string
  order?: number | null
  inherit_acl?: boolean
  hidden?: boolean
  block_download?: boolean
}

export interface TagExportOptions {
  tagIds: string[]
  format: 'pdf' | 'xlsx' | 'html' | 'json'
  includeChildren: boolean
  includeDate: boolean
  includeDescription: boolean
  includeSize: boolean
  linkMode: 'preview' | 'download'
  lang: string
  baseUrl: string
}

export async function listTags(includeHidden = false): Promise<TagItem[]> {
  const { data } = await api.get<{ tags?: TagItem[] }>('/tag/list', {
    params: includeHidden ? { include_hidden: true } : undefined,
  })
  return data?.tags ?? []
}

export async function ensurePersonalTagSpace(): Promise<{ enabled: boolean; tag_id?: string | null }> {
  const { data } = await api.post<{ enabled: boolean; tag_id?: string | null }>('/tag/personal/ensure')
  return data
}

export async function getTag(id: string): Promise<TagDetail> {
  const { data } = await api.get<TagDetail>(`/tag/${encodeURIComponent(id)}`)
  return data
}

export async function createTag(payload: TagSavePayload): Promise<{ id: string }> {
  const body: Record<string, unknown> = {
    name: payload.name,
    color: payload.color || '#3a87ad',
    hidden: Boolean(payload.hidden),
  }
  if (payload.parent) body.parent = payload.parent
  if (payload.description) body.description = payload.description
  if (payload.order !== undefined && payload.order !== null) body.order = payload.order
  if (payload.inherit_acl !== undefined) body.inherit_acl = payload.inherit_acl
  if (payload.block_download !== undefined) body.block_download = payload.block_download
  const { data } = await api.put<{ id: string }>('/tag', toFormBody(body))
  return data
}

export async function updateTag(id: string, payload: TagSavePayload): Promise<{ id: string }> {
  const body: Record<string, unknown> = {}
  if (payload.name !== undefined) body.name = payload.name
  if (payload.color !== undefined) body.color = payload.color
  if (payload.description !== undefined) body.description = payload.description
  if (payload.parent !== undefined) body.parent = payload.parent
  if (payload.order !== undefined && payload.order !== null) body.order = payload.order
  if (payload.inherit_acl !== undefined) body.inherit_acl = payload.inherit_acl
  if (payload.hidden !== undefined) body.hidden = payload.hidden
  if (payload.block_download !== undefined) body.block_download = payload.block_download
  const { data } = await api.post<{ id: string }>(
    `/tag/${encodeURIComponent(id)}`,
    toFormBody(body),
  )
  return data
}

export async function deleteTag(id: string): Promise<void> {
  await api.delete(`/tag/${encodeURIComponent(id)}`)
}

export async function reorderTags(tagIds: string[]): Promise<void> {
  await api.post('/tag/reorder', toFormBody({ tag_ids_csv: tagIds.join(',') }))
}

export async function reorderTagDocuments(
  tagId: string,
  documentIds: string[],
  offset = 0,
): Promise<void> {
  await api.post(
    `/tag/${encodeURIComponent(tagId)}/document/reorder`,
    toFormBody({ document_ids_csv: documentIds.join(','), offset }),
  )
}

export async function listTagDirectDocuments(
  tagId: string,
  offset = 0,
  limit = 20,
): Promise<TreeDocumentPage> {
  const { data } = await api.get<TreeDocumentPage>(
    `/tag/${encodeURIComponent(tagId)}/documents`,
    { params: { offset, limit } },
  )
  return {
    total: data?.total ?? 0,
    documents: data?.documents ?? [],
  }
}

export async function listUntaggedDocuments(
  offset = 0,
  limit = 20,
): Promise<TreeDocumentPage> {
  const { data } = await api.get<TreeDocumentPage>('/tag/untagged/documents', {
    params: { offset, limit },
  })
  return {
    total: data?.total ?? 0,
    documents: data?.documents ?? [],
  }
}

export function buildTagZipUrl(tagId: string, includeVersions = false): string {
  const qs = includeVersions ? '?include_versions=true' : ''
  return `api/tag/${encodeURIComponent(tagId)}/zip${qs}`
}

export function buildTagExportUrl(options: TagExportOptions): string {
  const params = new URLSearchParams()
  params.set('tag_id', options.tagIds.join(','))
  params.set('format', options.format)
  params.set('include_children', options.includeChildren ? 'true' : 'false')
  params.set('include_date', options.includeDate ? 'true' : 'false')
  params.set('include_description', options.includeDescription ? 'true' : 'false')
  params.set('include_size', options.includeSize ? 'true' : 'false')
  params.set('link_mode', options.linkMode)
  params.set('lang', options.lang || 'zh_TW')
  params.set('base_url', options.baseUrl)
  return `api/tag/export?${params.toString()}`
}

export async function listMetadataDefs(): Promise<MetadataDef[]> {
  const { data } = await api.get<{ metadata?: MetadataDef[] }>('/metadata', {
    params: { sort_column: 1, asc: true },
  })
  return data?.metadata ?? []
}

export async function listVocabulary(name: string): Promise<string[]> {
  const { data } = await api.get<{ entries?: Array<{ value: string }> }>(
    `/vocabulary/${encodeURIComponent(name)}`,
  )
  return (data?.entries ?? []).map((e) => e.value)
}

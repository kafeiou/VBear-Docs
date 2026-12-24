import api, { toFormBody } from './client'

export interface AclTargetUser {
  name: string
  display_name?: string
  email?: string
  job_title?: string
  job_rank?: number
  groups?: string[]
  type: 'USER'
}

export interface AclTargetGroup {
  name: string
  display_names?: Record<string, string>
  org_level?: number
  type: 'GROUP'
}

export type AclTarget = AclTargetUser | AclTargetGroup

export async function searchAclTargets(search = ''): Promise<{ users: AclTargetUser[]; groups: AclTargetGroup[] }> {
  const { data } = await api.get<{ users?: Omit<AclTargetUser, 'type'>[]; groups?: Omit<AclTargetGroup, 'type'>[] }>(
    '/acl/target/search',
    { params: { search } },
  )
  return {
    users: (data?.users ?? []).map((u) => ({ ...u, type: 'USER' as const })),
    groups: (data?.groups ?? []).map((g) => ({ ...g, type: 'GROUP' as const })),
  }
}

export interface AclAddResult {
  id?: string
  type?: 'USER' | 'GROUP' | 'SHARE'
  perm?: 'READ' | 'WRITE'
  name?: string
}

export async function addAcl(payload: {
  source: string
  perm: 'READ' | 'WRITE'
  target: string
  type: 'USER' | 'GROUP'
}): Promise<AclAddResult> {
  const { data } = await api.put<AclAddResult>('/acl', toFormBody(payload))
  return data || {}
}

export async function deleteAcl(sourceId: string, perm: string, targetId: string): Promise<void> {
  await api.delete(
    `/acl/${encodeURIComponent(sourceId)}/${encodeURIComponent(perm)}/${encodeURIComponent(targetId)}`,
  )
}

export interface ShareSettingsPayload {
  name?: string
  allow_export?: boolean
  allow_upload?: boolean
  upload_only?: boolean
  require_uploader_name?: boolean
  /** Epoch ms to set expiration; null clears expiration; undefined leaves unchanged. */
  expire_date?: number | null
  /** Positive integer cap; null clears cap; undefined leaves unchanged. */
  max_upload_count?: number | null
}

export interface ShareMutationResponse {
  id: string
  name: string
  type?: 'SHARE'
  perm?: 'READ'
  allow_export: boolean
  allow_upload: boolean
  upload_only: boolean
  require_uploader_name: boolean
  expire_date: number | null
  expired: boolean
  max_upload_count: number | null
}

export interface ShareUploadResult {
  status: string
  id: string
  name: string
  size: number
  upload_limit_reached: boolean
  current_file_count?: number
  max_upload_count?: number | null
}

function buildShareFormParams(payload: ShareSettingsPayload & { id?: string }): URLSearchParams {
  const body: Record<string, unknown> = {}
  if (payload.id !== undefined) body.id = payload.id
  if (payload.name !== undefined) body.name = payload.name
  if (payload.allow_export !== undefined) body.allow_export = payload.allow_export
  if (payload.allow_upload !== undefined) body.allow_upload = payload.allow_upload
  if (payload.upload_only !== undefined) body.upload_only = payload.upload_only
  if (payload.require_uploader_name !== undefined) {
    body.require_uploader_name = payload.require_uploader_name
  }
  if (payload.expire_date === null) {
    body.expire_date = ''
  } else if (payload.expire_date !== undefined) {
    body.expire_date = String(payload.expire_date)
  }
  if (payload.max_upload_count === null) {
    body.max_upload_count = ''
  } else if (payload.max_upload_count !== undefined) {
    body.max_upload_count = String(payload.max_upload_count)
  }
  return toFormBody(body)
}

export async function createShare(
  payload: ShareSettingsPayload & { id: string },
): Promise<ShareMutationResponse & { type: 'SHARE'; perm: 'READ' }> {
  const { data } = await api.put('/share', buildShareFormParams(payload))
  return data
}

export async function updateShare(
  shareId: string,
  payload: ShareSettingsPayload,
): Promise<ShareMutationResponse> {
  const { data } = await api.post(`/share/${encodeURIComponent(shareId)}`, buildShareFormParams(payload))
  return data
}

export async function uploadShareFile(
  shareId: string,
  documentId: string,
  file: File,
  options?: {
    uploaderName?: string
    uploaderNote?: string
    onProgress?: (percent: number) => void
  },
): Promise<ShareUploadResult> {
  const formData = new FormData()
  formData.append('document_id', documentId)
  if (options?.uploaderName?.trim()) {
    formData.append('uploader_name', options.uploaderName.trim())
  }
  if (options?.uploaderNote?.trim()) {
    formData.append('uploader_note', options.uploaderNote.trim())
  }
  formData.append('file', file, encodeURIComponent(file.name))
  const { data } = await api.put<ShareUploadResult>(
    `/share/${encodeURIComponent(shareId)}/file`,
    formData,
    {
      headers: { 'Content-Type': 'multipart/form-data' },
      onUploadProgress: (evt) => {
        if (evt.total && options?.onProgress) {
          options.onProgress(Math.min(99, Math.round((evt.loaded * 100) / evt.total)))
        }
      },
    },
  )
  options?.onProgress?.(100)
  return data
}

export async function deleteShare(shareId: string): Promise<void> {
  await api.delete(`/share/${encodeURIComponent(shareId)}`)
}

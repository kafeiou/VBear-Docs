import api, { toFormBody } from './client'

export interface FileItem {
  id: string
  name: string
  mimetype: string
  size: number
  version: number
  version_label?: string
  create_date?: number
  processing?: boolean
  creator?: string
  document_id?: string
  latest_version?: boolean
  storage_path?: string
  editing_users_count?: number
  thumbTimestamp?: number
}

export interface FileVersionsResponse {
  files: FileItem[]
  swap_enabled?: boolean
  file_delete?: boolean
}

export async function listFiles(documentId?: string, shareId?: string): Promise<FileItem[]> {
  const params: Record<string, string> = {}
  if (documentId) params.id = documentId
  if (shareId) params.share = shareId
  const { data } = await api.get<{ files?: FileItem[] }>('/file/list', { params })
  return data?.files ?? []
}

export async function uploadFile(
  file: File,
  options?: {
    documentId?: string
    previousFileId?: string
    onProgress?: (percent: number) => void
  },
): Promise<{ id: string; size?: number; status?: string }> {
  const formData = new FormData()
  if (options?.documentId) formData.append('id', options.documentId)
  if (options?.previousFileId) formData.append('previousFileId', options.previousFileId)
  formData.append('file', file, encodeURIComponent(file.name))

  const { data } = await api.put<{ id: string; size?: number; status?: string }>('/file', formData, {
    onUploadProgress: (evt) => {
      if (options?.onProgress && evt.total && evt.total > 0) {
        options.onProgress(Math.round((evt.loaded * 100) / evt.total))
      }
    },
  })
  return data
}

export async function attachFileToDocument(fileId: string, documentId: string): Promise<void> {
  await api.post(`/file/${encodeURIComponent(fileId)}/attach`, toFormBody({ id: documentId }))
}

export async function renameFile(
  fileId: string,
  payload: { name?: string; version_label?: string; from_versions?: boolean },
): Promise<{ name?: string; storage_path?: string }> {
  const { data } = await api.post<{ name?: string; storage_path?: string }>(
    `/file/${encodeURIComponent(fileId)}`,
    toFormBody(payload as Record<string, unknown>),
  )
  return data || {}
}

export async function deleteFile(fileId: string): Promise<void> {
  await api.delete(`/file/${encodeURIComponent(fileId)}`)
}

export async function reprocessFile(fileId: string): Promise<void> {
  await api.post(`/file/${encodeURIComponent(fileId)}/process`)
}

export async function reorderFiles(documentId: string, order: string[]): Promise<void> {
  await api.post('/file/reorder', toFormBody({ id: documentId, order }))
}

export async function listFileVersions(fileId: string): Promise<FileVersionsResponse> {
  const { data } = await api.get<FileVersionsResponse>(`/file/${encodeURIComponent(fileId)}/versions`)
  return {
    files: data?.files ?? [],
    swap_enabled: Boolean(data?.swap_enabled),
    file_delete: Boolean(data?.file_delete),
  }
}

export async function swapFileVersion(
  fileId: string,
  file: File,
  onProgress?: (percent: number) => void,
): Promise<{ name?: string; mimetype?: string; size?: number }> {
  const formData = new FormData()
  formData.append('file', file, encodeURIComponent(file.name))
  const { data } = await api.post<{ name?: string; mimetype?: string; size?: number }>(
    `/file/${encodeURIComponent(fileId)}/swap`,
    formData,
    {
      onUploadProgress: (evt) => {
        if (onProgress && evt.total && evt.total > 0) {
          onProgress(Math.round((evt.loaded * 100) / evt.total))
        }
      },
    },
  )
  return data || {}
}

export async function deleteFileVersion(fileId: string): Promise<void> {
  await api.delete(`/file/${encodeURIComponent(fileId)}/version`)
}

export function fileDataUrl(
  fileId: string,
  options?: { size?: 'thumb' | 'web'; share?: string; download?: boolean; silent?: boolean; ts?: number },
): string {
  const q = new URLSearchParams()
  if (options?.size) q.set('size', options.size)
  if (options?.share) q.set('share', options.share)
  if (options?.download) q.set('download', 'true')
  if (options?.silent) q.set('silent', 'true')
  if (options?.ts) q.set('_t', String(options.ts))
  const qs = q.toString()
  return `api/file/${encodeURIComponent(fileId)}/data${qs ? `?${qs}` : ''}`
}

export function fileZipUrl(documentId: string, shareId?: string): string {
  const q = new URLSearchParams({ id: documentId })
  if (shareId) q.set('share', shareId)
  return `api/file/zip?${q.toString()}`
}

export function filePdfPreviewUrl(fileId: string, shareId?: string): string {
  const q = new URLSearchParams()
  if (shareId) q.set('share', shareId)
  const qs = q.toString()
  return `api/file/${encodeURIComponent(fileId)}/pdf${qs ? `?${qs}` : ''}`
}

export interface FileTextPreviewResponse {
  content: string
  page: number
  total_pages: number
  total_size: number
  mimetype?: string
}

export async function fetchFileTextContent(
  fileId: string,
  shareId?: string,
  page = 1,
  mode: 'raw' | 'ocr' = 'raw',
): Promise<FileTextPreviewResponse> {
  const params: Record<string, string | number> = { page, mode }
  if (shareId) params.share = shareId
  const { data } = await api.get<FileTextPreviewResponse>(`/file/${encodeURIComponent(fileId)}/text`, {
    params,
  })
  return {
    content: data?.content ?? '',
    page: data?.page ?? 1,
    total_pages: data?.total_pages ?? 1,
    total_size: data?.total_size ?? 0,
    mimetype: data?.mimetype,
  }
}

import type { ShareSettingsPayload } from '@/api/acl'
import type { ShareSettingsFormModel } from '@/components/ShareSettingsFields.vue'

export function epochToDatetimeLocal(ms?: number | null): string {
  if (!ms) return ''
  const d = new Date(ms)
  if (Number.isNaN(d.getTime())) return ''
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`
}

export function datetimeLocalToEpoch(val: string): number | null {
  if (!val || !val.trim()) return null
  const ms = new Date(val).getTime()
  return Number.isNaN(ms) || ms <= 0 ? null : ms
}

export function createEmptyShareForm(): ShareSettingsFormModel {
  return {
    name: '',
    allow_export: false,
    allow_upload: false,
    upload_only: false,
    require_uploader_name: false,
    expire_date_local: '',
    max_upload_count: null,
  }
}

export function createShareFormFromItem(item: {
  name?: string
  allow_export?: boolean
  allow_upload?: boolean
  upload_only?: boolean
  require_uploader_name?: boolean
  expire_date?: number | null
  max_upload_count?: number | null
}): ShareSettingsFormModel {
  return {
    name: item.name || '',
    allow_export: Boolean(item.allow_export) && !item.upload_only,
    allow_upload: Boolean(item.allow_upload || item.upload_only),
    upload_only: Boolean(item.upload_only),
    require_uploader_name: Boolean(item.require_uploader_name),
    expire_date_local: epochToDatetimeLocal(item.expire_date),
    max_upload_count: item.max_upload_count ?? null,
  }
}

export function buildShareSettingsPayload(
  form: ShareSettingsFormModel,
  options?: { includeEmptyName?: boolean },
): ShareSettingsPayload {
  const trimmedName = form.name.trim()
  const allowUpload = Boolean(form.allow_upload || form.upload_only)
  const uploadOnly = allowUpload && Boolean(form.upload_only)
  const allowExport = uploadOnly ? false : Boolean(form.allow_export)
  const requireUploaderName = allowUpload && Boolean(form.require_uploader_name)
  const expireEpoch = datetimeLocalToEpoch(form.expire_date_local)
  const maxCount =
    allowUpload && form.max_upload_count != null && form.max_upload_count >= 1
      ? Math.floor(form.max_upload_count)
      : null

  const payload: ShareSettingsPayload = {
    allow_export: allowExport,
    allow_upload: allowUpload,
    upload_only: uploadOnly,
    require_uploader_name: requireUploaderName,
    expire_date: expireEpoch,
    max_upload_count: maxCount,
  }
  if (options?.includeEmptyName) {
    payload.name = trimmedName
  } else if (trimmedName) {
    payload.name = trimmedName
  }
  return payload
}

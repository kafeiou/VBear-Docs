import http, { toFormBody } from './client'

export type AnnouncementLevel = 'INFO' | 'WARN' | 'URGENT'
export type AnnouncementScope = 'ALL' | 'GROUPS'

export interface AnnouncementGroupSummary {
  id: string
  name: string
  org_level?: number
  parent_id?: string
  display_names?: Record<string, string>
}

export interface AnnouncementItem {
  id: string
  title: string
  content: string
  level: AnnouncementLevel
  scope: AnnouncementScope
  show_on_login?: boolean
  enabled?: boolean
  active_now?: boolean
  status?: 'ACTIVE' | 'EXPIRED' | 'SCHEDULED' | 'DISABLED' | string
  dismissed?: boolean
  creator_id?: string
  creator_display?: string
  target_group_ids?: string[]
  target_groups?: AnnouncementGroupSummary[]
  start_date?: number
  end_date?: number
  create_date: number
  update_date?: number
  editable?: boolean
}

export interface AnnouncementHistoryResponse {
  total: number
  announcements: AnnouncementItem[]
}

export interface ManageAnnouncementsResponse {
  can_publish_all: boolean
  is_impersonating: boolean
  manageable_groups: AnnouncementGroupSummary[]
  total: number
  announcements: AnnouncementItem[]
}

export function localizeAnnouncementGroupName(
  group: AnnouncementGroupSummary,
  locale: string,
): string {
  const dn = group.display_names
  if (dn && typeof dn === 'object') {
    if (dn[locale]?.trim()) return dn[locale].trim()
    const prefix = locale.split('_')[0]
    if (dn[prefix]?.trim()) return dn[prefix].trim()
    if (dn.en?.trim()) return dn.en.trim()
  }
  return group.name
}

export async function getPublicAnnouncements(): Promise<AnnouncementItem[]> {
  const { data } = await http.get<{ announcements?: AnnouncementItem[] }>('/announcement/public')
  return data?.announcements ?? []
}

export async function getActiveAnnouncements(): Promise<AnnouncementItem[]> {
  const { data } = await http.get<{ announcements?: AnnouncementItem[] }>('/announcement/active')
  return data?.announcements ?? []
}

export async function getAnnouncementHistory(
  limit = 20,
  offset = 0,
): Promise<AnnouncementHistoryResponse> {
  const { data } = await http.get<Partial<AnnouncementHistoryResponse>>('/announcement/history', {
    params: { limit, offset },
  })
  return {
    total: data?.total ?? 0,
    announcements: data?.announcements ?? [],
  }
}

export async function dismissAnnouncement(id: string): Promise<void> {
  await http.post(`/announcement/${encodeURIComponent(id)}/dismiss`)
}

export async function listManageableAnnouncements(
  limit = 20,
  offset = 0,
  includeDisabled = true,
): Promise<ManageAnnouncementsResponse> {
  const { data } = await http.get<Partial<ManageAnnouncementsResponse>>('/announcement/manage', {
    params: { limit, offset, include_disabled: includeDisabled },
  })
  return {
    can_publish_all: Boolean(data?.can_publish_all),
    is_impersonating: Boolean(data?.is_impersonating),
    manageable_groups: data?.manageable_groups ?? [],
    total: data?.total ?? 0,
    announcements: data?.announcements ?? [],
  }
}

export interface SaveAnnouncementPayload {
  title: string
  content: string
  level: AnnouncementLevel
  scope: AnnouncementScope
  group_ids?: string[]
  show_on_login?: boolean
  enabled?: boolean
  start_date?: number | null
  end_date?: number | null
}

function buildAnnouncementForm(payload: SaveAnnouncementPayload) {
  return toFormBody({
    title: payload.title,
    content: payload.content,
    level: payload.level,
    scope: payload.scope,
    group_ids: payload.group_ids && payload.group_ids.length > 0 ? payload.group_ids.join(',') : '',
    show_on_login: Boolean(payload.show_on_login),
    enabled: payload.enabled !== false,
    start_date: payload.start_date != null ? String(payload.start_date) : '',
    end_date: payload.end_date != null ? String(payload.end_date) : '',
  })
}

export async function createAnnouncement(payload: SaveAnnouncementPayload): Promise<{ id: string }> {
  const { data } = await http.post<{ id: string }>('/announcement', buildAnnouncementForm(payload))
  return data
}

export async function updateAnnouncement(id: string, payload: SaveAnnouncementPayload): Promise<void> {
  await http.put(`/announcement/${encodeURIComponent(id)}`, buildAnnouncementForm(payload))
}

export async function deleteAnnouncement(id: string): Promise<void> {
  await http.delete(`/announcement/${encodeURIComponent(id)}`)
}

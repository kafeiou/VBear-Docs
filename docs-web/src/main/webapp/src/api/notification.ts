import http from './client'

export interface NotificationSummary {
  unread_count: number
  active_announcement_count: number
  can_manage_announcements: boolean
}

export interface NotificationItem {
  id: string
  type: 'DOCUMENT_NOTIFY' | 'TAG_NOTIFY' | 'SHARE_UPLOAD' | string
  title: string
  message: string
  target_type: 'DOCUMENT' | 'TAG' | string
  target_id: string
  sender_id: string
  sender_username: string
  sender_display: string
  read: boolean
  read_date?: number
  create_date: number
}

export interface NotificationListResponse {
  total: number
  unread_count: number
  notifications: NotificationItem[]
}

export async function getNotificationSummary(): Promise<NotificationSummary> {
  const { data } = await http.get<Partial<NotificationSummary>>('/notification/summary')
  return {
    unread_count: data?.unread_count ?? 0,
    active_announcement_count: data?.active_announcement_count ?? 0,
    can_manage_announcements: Boolean(data?.can_manage_announcements),
  }
}

export async function listNotifications(params: {
  unreadOnly?: boolean
  limit?: number
  offset?: number
} = {}): Promise<NotificationListResponse> {
  const { data } = await http.get<Partial<NotificationListResponse>>('/notification/list', {
    params: {
      unread_only: Boolean(params.unreadOnly),
      limit: params.limit ?? 20,
      offset: params.offset ?? 0,
    },
  })
  return {
    total: data?.total ?? 0,
    unread_count: data?.unread_count ?? 0,
    notifications: data?.notifications ?? [],
  }
}

export async function markNotificationRead(id: string): Promise<{ unread_count: number }> {
  const { data } = await http.post<{ unread_count?: number }>(
    `/notification/${encodeURIComponent(id)}/read`,
  )
  return { unread_count: data?.unread_count ?? 0 }
}

export async function markAllNotificationsRead(): Promise<{ updated: number; unread_count: number }> {
  const { data } = await http.post<{ updated?: number; unread_count?: number }>('/notification/read_all')
  return {
    updated: data?.updated ?? 0,
    unread_count: data?.unread_count ?? 0,
  }
}

export async function deleteNotification(id: string): Promise<{ unread_count: number }> {
  const { data } = await http.delete<{ unread_count?: number }>(
    `/notification/${encodeURIComponent(id)}`,
  )
  return { unread_count: data?.unread_count ?? 0 }
}

export async function deleteAllReadNotifications(): Promise<{ deleted: number }> {
  const { data } = await http.delete<{ deleted?: number }>('/notification/read')
  return { deleted: data?.deleted ?? 0 }
}

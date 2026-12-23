import http, { toFormBody } from './client'

export type NotifyTargetType = 'DOCUMENT' | 'TAG'

export interface NotifyRecipientTarget {
  type: 'USER'
  name: string
  label?: string
  sublabel?: string
}

export interface AuthorizedRecipientsResponse {
  smtp_configured: boolean
  item_notify_email_enabled?: boolean
  users: NotifyRecipientTarget[]
}

export interface SendNotifyResponse {
  status: string
  notified_count?: number
  sent_count: number
  emailed_count?: number
  skipped_no_email: number
  skipped_disabled: number
}

export async function getAuthorizedRecipients(
  type: NotifyTargetType,
  id: string,
): Promise<AuthorizedRecipientsResponse> {
  const { data } = await http.get<AuthorizedRecipientsResponse>('/notify/authorized', {
    params: { type, id },
  })
  return data
}

export async function sendEmailNotification(payload: {
  type: NotifyTargetType
  id: string
  targets: { type: 'USER'; name: string }[]
  message?: string
  locale?: string
  also_send_email?: boolean
}): Promise<SendNotifyResponse> {
  const { data } = await http.post<SendNotifyResponse>(
    '/notify/send',
    toFormBody({
      type: payload.type,
      id: payload.id,
      targets: JSON.stringify(payload.targets),
      message: payload.message ?? '',
      locale: payload.locale ?? '',
      also_send_email: Boolean(payload.also_send_email),
    }),
  )
  return data
}

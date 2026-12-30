import api, { toFormBody } from './client'

export type DelegationStatus = 'ACTIVE' | 'SCHEDULED' | 'EXPIRED' | 'DISABLED'
export type DelegationScope = 'ALL' | 'WORKFLOW'

export interface DelegationRouteModelRef {
  id: string
  name: string
  category?: string
  deleted?: boolean
}

export interface UserDelegationItem {
  id: string
  principal_user_id: string
  principal_username: string
  principal_name: string
  delegate_user_id: string
  delegate_username: string
  delegate_name: string
  enabled: boolean
  scope?: DelegationScope
  route_model_ids?: string[]
  route_models?: DelegationRouteModelRef[]
  active_route_model_count?: number
  start_date: number | null
  end_date: number | null
  note: string | null
  create_date: number
  status: DelegationStatus
}

export interface DelegationListResponse {
  max_delegates: number
  is_admin: boolean
  is_delegating: boolean
  self_manage_enabled?: boolean
  outgoing: UserDelegationItem[]
  incoming: UserDelegationItem[]
}

export interface AdminUserDelegationResponse {
  principal_username: string
  max_delegates: number
  delegations: UserDelegationItem[]
}

export interface AdminAllDelegationsResponse {
  max_delegates: number
  expired_count: number
  self_manage_enabled?: boolean
  delegations: UserDelegationItem[]
}

export interface DelegationBatchCreatePayload {
  delegate_usernames: string[]
  principal_username?: string
  enabled?: boolean
  scope?: DelegationScope
  route_model_ids?: string[]
  start_date?: number | null
  end_date?: number | null
  note?: string | null
}

export interface DelegationBatchCreateResult {
  created_count: number
  skipped_count: number
  ids: string[]
}

export interface AdminBatchActionResult {
  status: string
  affected_count: number
}

export interface DelegationSavePayload {
  delegate_username: string
  principal_username?: string
  enabled?: boolean
  scope?: DelegationScope
  route_model_ids?: string[]
  start_date?: number | null
  end_date?: number | null
  note?: string | null
}

export interface DelegationUpdatePayload {
  enabled?: boolean
  scope?: DelegationScope
  route_model_ids?: string[]
  route_models_submitted?: boolean
  start_date?: number | null | ''
  end_date?: number | null | ''
  note?: string | null
}

export async function listMyDelegations(): Promise<DelegationListResponse> {
  const { data } = await api.get<DelegationListResponse>('/delegation')
  return data
}

export async function listAvailableDelegations(): Promise<UserDelegationItem[]> {
  const { data } = await api.get<{ delegations: UserDelegationItem[] }>('/delegation/available')
  return data.delegations ?? []
}

export async function listDelegationRouteModels(): Promise<DelegationRouteModelRef[]> {
  const { data } = await api.get<{ route_models: DelegationRouteModelRef[] }>('/delegation/route_models')
  return data.route_models ?? []
}

export async function listUserDelegationsForAdmin(username: string): Promise<AdminUserDelegationResponse> {
  const { data } = await api.get<AdminUserDelegationResponse>(`/delegation/user/${encodeURIComponent(username)}`)
  return data
}

export async function listAllDelegationsForAdmin(): Promise<AdminAllDelegationsResponse> {
  const { data } = await api.get<AdminAllDelegationsResponse>('/delegation/admin/all')
  return data
}

export async function adminBatchDelegations(
  action: 'DISABLE' | 'DELETE' | 'PURGE_EXPIRED',
  ids?: string[],
): Promise<AdminBatchActionResult> {
  const params: Record<string, unknown> = { action }
  if (ids && ids.length > 0) {
    params.id = ids
  }
  const { data } = await api.post<AdminBatchActionResult>('/delegation/admin/batch', toFormBody(params))
  return data
}

export async function batchCreateDelegations(
  payload: DelegationBatchCreatePayload,
): Promise<DelegationBatchCreateResult> {
  const params: Record<string, unknown> = {
    delegate_username: payload.delegate_usernames,
    enabled: payload.enabled !== false ? 'true' : 'false',
  }
  if (payload.principal_username) params.principal_username = payload.principal_username
  if (payload.scope) params.scope = payload.scope
  if (payload.route_model_ids && payload.route_model_ids.length > 0) {
    params.route_model_id = payload.route_model_ids
  }
  if (payload.start_date != null) params.start_date = String(payload.start_date)
  if (payload.end_date != null) params.end_date = String(payload.end_date)
  if (payload.note != null) params.note = payload.note
  const { data } = await api.post<DelegationBatchCreateResult>('/delegation/batch', toFormBody(params))
  return data
}

export async function createDelegation(payload: DelegationSavePayload): Promise<{ id: string; status: DelegationStatus }> {
  const params: Record<string, unknown> = {
    delegate_username: payload.delegate_username,
    enabled: payload.enabled !== false ? 'true' : 'false',
  }
  if (payload.principal_username) params.principal_username = payload.principal_username
  if (payload.scope) params.scope = payload.scope
  if (payload.route_model_ids && payload.route_model_ids.length > 0) {
    params.route_model_id = payload.route_model_ids
  }
  if (payload.start_date != null) params.start_date = String(payload.start_date)
  if (payload.end_date != null) params.end_date = String(payload.end_date)
  if (payload.note != null) params.note = payload.note
  const { data } = await api.post<{ id: string; status: DelegationStatus }>('/delegation', toFormBody(params))
  return data
}

export async function updateDelegation(id: string, payload: DelegationUpdatePayload): Promise<{ id: string; status: DelegationStatus }> {
  const params: Record<string, unknown> = {}
  if (payload.enabled !== undefined) params.enabled = payload.enabled ? 'true' : 'false'
  if (payload.scope !== undefined) params.scope = payload.scope
  if (payload.route_models_submitted) params.route_models_submitted = 'true'
  if (payload.route_model_ids !== undefined) {
    params.route_model_id = payload.route_model_ids
  }
  if (payload.start_date !== undefined) {
    params.start_date = payload.start_date === null || payload.start_date === '' ? '' : String(payload.start_date)
  }
  if (payload.end_date !== undefined) {
    params.end_date = payload.end_date === null || payload.end_date === '' ? '' : String(payload.end_date)
  }
  if (payload.note !== undefined) {
    params.note = payload.note ?? ''
  }
  const { data } = await api.post<{ id: string; status: DelegationStatus }>(
    `/delegation/${encodeURIComponent(id)}`,
    toFormBody(params),
  )
  return data
}

export async function deleteDelegation(id: string): Promise<void> {
  await api.delete(`/delegation/${encodeURIComponent(id)}`)
}

export async function switchDelegation(principalUsername: string): Promise<{
  status: string
  username: string
  name?: string | null
  delegation_end_date?: number | null
}> {
  const { data } = await api.post('/delegation/switch', toFormBody({ principal_username: principalUsername }))
  return data
}

export async function revertDelegation(): Promise<{ status: string; username: string; name?: string | null }> {
  const { data } = await api.post('/delegation/revert')
  return data
}

import api, { toFormBody } from './client'

export interface UserDepartment {
  id: string
  name: string
  org_level?: number
  display_names?: Record<string, string>
}

export interface UserInfo {
  anonymous: boolean
  username?: string
  name?: string
  email?: string
  storage_quota?: number
  storage_current?: number
  totp_enabled?: boolean
  first_connection?: boolean
  onboarding?: boolean
  base_functions?: string[]
  groups?: string[]
  departments?: UserDepartment[]
  can_manage_workflows?: boolean
  impersonating?: boolean
  impersonator?: string | { username: string; name?: string }
  is_delegating?: boolean
  delegate_actor?: { username?: string; name?: string }
  delegation_end_date?: number | null
  job_title?: string
  job_rank?: number
  [key: string]: unknown
}

export interface UserListItem {
  id?: string
  username: string
  name?: string
  email?: string
  storage_quota?: number
  storage_current?: number
  create_date?: number
  disabled?: boolean
  totp_enabled?: boolean
  auth_source?: 'INTERNAL' | 'LDAP' | string
  org_group_ids?: string[]
  group_ids?: string[]
  groups?: string[]
  job_title?: string
  job_rank?: number | null
  manager_username?: string
}

export interface UserDetail extends UserListItem {
  can_view_storage?: boolean
  is_admin?: boolean
  document_count?: number
  tag_count?: number
  file_count?: number
}

export interface UserSavePayload {
  username?: string
  name: string
  email: string
  password?: string
  storage_quota: number
  disabled?: boolean
  auth_source?: string
  manager_username?: string
  job_title?: string
  job_rank?: number | '' | null
}

export interface TransferAssetsResult {
  transferred_documents?: number
  transferred_tags?: number
  transferred_files?: number
  transferred_routes?: number
}

export interface UserApiKeyItem {
  id: string
  name: string
  key_prefix: string
  create_date?: number
  expires_date?: number | null
  last_used_date?: number | null
  expired?: boolean
}

export async function fetchCurrentUser(): Promise<UserInfo> {
  const { data } = await api.get<UserInfo>('/user')
  return data
}

export async function loginUser(payload: {
  username: string
  password: string
  code?: string
  remember?: boolean
}): Promise<void> {
  await api.post(
    '/user/login',
    toFormBody({
      username: payload.username,
      password: payload.password,
      code: payload.code || '',
      remember: payload.remember ? 'true' : 'false',
    }),
  )
}

export async function logoutUser(): Promise<void> {
  await api.post('/user/logout')
}

export async function requestPasswordLost(username: string): Promise<void> {
  await api.post('/user/password_lost', toFormBody({ username }))
}

export async function resetPassword(key: string, password: string): Promise<void> {
  await api.post('/user/password_reset', toFormBody({ key, password }))
}

export async function revertImpersonation(): Promise<void> {
  await api.post('/user/impersonate/revert')
}

export async function listUsers(sortColumn = 1, asc = true): Promise<UserListItem[]> {
  const { data } = await api.get<{ users?: UserListItem[] }>('/user/list', {
    params: { sort_column: sortColumn, asc },
  })
  return data?.users ?? []
}

export async function getUser(username: string): Promise<UserDetail> {
  const { data } = await api.get<UserDetail>(`/user/${encodeURIComponent(username)}`)
  return data
}

export async function createUser(payload: UserSavePayload): Promise<void> {
  const body: Record<string, unknown> = {
    username: payload.username,
    name: payload.name,
    email: payload.email,
    password: payload.password,
    storage_quota: payload.storage_quota,
    manager_username: payload.manager_username || '',
    job_title: payload.job_title || '',
    job_rank: payload.job_rank === null || payload.job_rank === undefined ? '' : payload.job_rank,
  }
  await api.put('/user', toFormBody(body))
}

export async function updateUser(username: string, payload: UserSavePayload): Promise<void> {
  const body: Record<string, unknown> = {
    name: payload.name,
    email: payload.email,
    storage_quota: payload.storage_quota,
    manager_username: payload.manager_username || '',
    job_title: payload.job_title || '',
    job_rank: payload.job_rank === null || payload.job_rank === undefined ? '' : payload.job_rank,
  }
  if (payload.password) body.password = payload.password
  if (payload.disabled !== undefined) body.disabled = payload.disabled
  if (payload.auth_source) body.auth_source = payload.auth_source
  await api.post(`/user/${encodeURIComponent(username)}`, toFormBody(body))
}

export async function deleteUser(username: string): Promise<void> {
  await api.delete(`/user/${encodeURIComponent(username)}`)
}

export async function disableUserTotp(username: string): Promise<void> {
  await api.post(`/user/${encodeURIComponent(username)}/disable_totp`)
}

export async function impersonateUser(username: string): Promise<void> {
  await api.post(`/user/${encodeURIComponent(username)}/impersonate`)
}

export async function transferUserAssets(
  username: string,
  targetUsername: string,
): Promise<TransferAssetsResult> {
  const { data } = await api.post<TransferAssetsResult>(
    `/user/${encodeURIComponent(username)}/transfer`,
    toFormBody({ target_username: targetUsername }),
  )
  return data ?? {}
}

export async function listUserApiKeys(username?: string): Promise<UserApiKeyItem[]> {
  const { data } = await api.get<{ keys?: UserApiKeyItem[] }>('/apikey', {
    params: username ? { username } : undefined,
  })
  return data?.keys ?? []
}

export async function revokeApiKey(id: string): Promise<void> {
  await api.delete(`/apikey/${encodeURIComponent(id)}`)
}

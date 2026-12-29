import api, { toFormBody } from './client'

export interface GroupItem {
  id: string
  name: string
  parent?: string
  description?: string
  org_level?: number
  is_department?: boolean
  display_names?: Record<string, string>
  manager_username?: string
  manager_name?: string
  members?: string[]
}

export interface GroupDetail extends GroupItem {
  members: string[]
}

export interface GroupSavePayload {
  name: string
  parent?: string
  description?: string
  org_level: number
  is_department: boolean
  manager_username?: string
  display_names?: Record<string, string>
}

export async function listGroups(sortColumn = 1, asc = true, orgOnly = false): Promise<GroupItem[]> {
  const params: Record<string, unknown> = { sort_column: sortColumn, asc }
  if (orgOnly) {
    params.org_only = true
  }
  const { data } = await api.get<{ groups?: GroupItem[] }>('/group', { params })
  return data?.groups ?? []
}

export async function getGroup(name: string): Promise<GroupDetail> {
  const { data } = await api.get<GroupDetail>(`/group/${encodeURIComponent(name)}`)
  return {
    ...data,
    members: data?.members ?? [],
  }
}

export async function createGroup(payload: GroupSavePayload): Promise<void> {
  const body: Record<string, unknown> = {
    name: payload.name,
    parent: payload.parent || '',
    description: payload.description || '',
    org_level: payload.org_level,
    is_department: payload.is_department,
    manager_username: payload.org_level > 0 ? (payload.manager_username || '') : '',
    display_names: JSON.stringify(payload.display_names || {}),
  }
  await api.put('/group', toFormBody(body))
}

export async function updateGroup(oldName: string, payload: GroupSavePayload): Promise<void> {
  const body: Record<string, unknown> = {
    name: payload.name,
    parent: payload.parent || '',
    description: payload.description || '',
    org_level: payload.org_level,
    is_department: payload.is_department,
    manager_username: payload.org_level > 0 ? (payload.manager_username || '') : '',
    display_names: JSON.stringify(payload.display_names || {}),
  }
  await api.post(`/group/${encodeURIComponent(oldName)}`, toFormBody(body))
}

export async function deleteGroup(name: string): Promise<void> {
  await api.delete(`/group/${encodeURIComponent(name)}`)
}

export async function addGroupMember(groupName: string, username: string): Promise<void> {
  await api.put(`/group/${encodeURIComponent(groupName)}`, toFormBody({ username }))
}

export async function removeGroupMember(groupName: string, username: string): Promise<void> {
  await api.delete(`/group/${encodeURIComponent(groupName)}/${encodeURIComponent(username)}`)
}

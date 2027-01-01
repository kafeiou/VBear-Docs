import api, { toFormBody } from './client'

export interface DbPoolStats {
  provider: string
  pool_name?: string
  active: number
  idle: number
  total: number
  waiting: number
  max: number
}

export interface ReindexingStatus {
  running: boolean
  startup_maintenance?: boolean
  processed?: number
  total?: number
}

export interface ResticMigrationSummary {
  restic_installed: boolean
  restic_version?: string
  restic_semver?: string
  restic_binary?: string
  restic_source?: string
  restic_binary_warning?: string
  default_repository: string
  repo_detected: boolean
}

export interface AppInfo {
  current_version: string
  min_version?: string
  total_memory?: number
  free_memory?: number
  global_storage_quota?: number
  global_storage_current?: number
  guest_login?: boolean
  default_language: string
  onlyoffice_enabled?: boolean
  onlyoffice_public_url?: string
  onlyoffice_editable_types?: string[]
  file_diff_enabled?: boolean
  file_diff_types?: string[]
  file_encrypt?: boolean
  file_encrypt_locked?: boolean
  file_delete?: boolean
  file_download?: boolean
  group_view_all?: boolean
  user_delegation_self_manage?: boolean
  personal_tag_space_enabled?: boolean
  preview_watermark_enabled?: boolean
  preview_watermark_date_format?: string
  initial_setup_required?: boolean
  smtp_hostname?: string
  workflow_email_enabled?: boolean
  webhook_allow_loopback?: boolean
  pending_count_intranet_enabled?: boolean
  restoring?: boolean
  backing_up?: boolean
  reindexing?: ReindexingStatus
  org_levels?: Record<string, Record<string, string>>
  job_ranks?: Record<string, Record<string, string>>
  job_rank_titles?: Record<string, Record<string, string>>
  file_swap?: boolean
  db_pool?: DbPoolStats
  restic_migration?: ResticMigrationSummary
  [key: string]: unknown
}

export interface ThemeInfo {
  name?: string
  color?: string
  css?: string
}

export interface InitialSetupResult {
  status: string
  file_encrypt: boolean
  file_encrypt_locked: boolean
  initial_setup_required: boolean
  locale: string
  default_language: string
  site_name?: string
  imported_workflows: number
}

export async function fetchAppInfo(): Promise<AppInfo> {
  const { data } = await api.get<AppInfo>('/app')
  return data
}

export async function submitInitialSetup(locale: string, fileEncrypt: boolean): Promise<InitialSetupResult> {
  const { data } = await api.post<InitialSetupResult>(
    '/app/initial_setup',
    toFormBody({ locale, file_encrypt: fileEncrypt }),
  )
  return data
}

export async function fetchThemeInfo(): Promise<ThemeInfo> {
  const { data } = await api.get<ThemeInfo>('/theme')
  return data
}

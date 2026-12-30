import api, { toFormBody } from './client'
import type { ResticMigrationSummary } from './app'
import type { UserApiKeyItem } from './user'
import { updateShare, type ShareMutationResponse, type ShareSettingsPayload } from './acl'

// --- Account & Security ---

export async function updateOwnAccount(payload: { name?: string; password?: string }): Promise<void> {
  const body: Record<string, unknown> = { name: payload.name ?? '' }
  if (payload.password) body.password = payload.password
  await api.post('/user', toFormBody(body))
}

export async function enableTotp(): Promise<{ secret: string }> {
  const { data } = await api.post<{ secret: string }>('/user/enable_totp')
  return data
}

export async function disableTotp(password: string): Promise<void> {
  await api.post('/user/disable_totp', toFormBody({ password }))
}

export async function testTotpCode(code: string): Promise<void> {
  await api.post('/user/test_totp', toFormBody({ code }))
}

export async function listOwnApiKeys(): Promise<{ keys: UserApiKeyItem[]; max_keys: number }> {
  const { data } = await api.get<{ keys?: UserApiKeyItem[]; max_keys?: number }>('/apikey')
  return {
    keys: data?.keys ?? [],
    max_keys: data?.max_keys ?? 20,
  }
}

export async function createOwnApiKey(payload: {
  name: string
  expires_in_days?: number | string
}): Promise<{ id: string; key: string; name: string; key_prefix: string }> {
  const body: Record<string, unknown> = { name: payload.name }
  if (payload.expires_in_days !== undefined && payload.expires_in_days !== '') {
    body.expires_in_days = payload.expires_in_days
  }
  const { data } = await api.post<{ id: string; key: string; name: string; key_prefix: string }>(
    '/apikey',
    toFormBody(body),
  )
  return data
}

// --- Sessions ---

export interface UserSessionItem {
  id?: string
  ip?: string
  user_agent?: string
  create_date: number
  last_connection_date?: number
  current?: boolean
}

export async function listSessions(): Promise<UserSessionItem[]> {
  const { data } = await api.get<{ sessions?: UserSessionItem[] }>('/user/session')
  return data?.sessions ?? []
}

export async function clearOtherSessions(): Promise<void> {
  await api.delete('/user/session')
}

// --- Shared Links ---

export interface DocumentShareItem {
  id: string
  document_id: string
  document_title?: string
  name?: string
  owner?: string
  create_date?: number
  allow_export?: boolean
  allow_upload?: boolean
  upload_only?: boolean
  require_uploader_name?: boolean
  expire_date?: number | null
  expired?: boolean
  max_upload_count?: number | null
  current_file_count?: number
}

export interface WorkflowShareItem {
  route_id: string
  route_name?: string
  route_version?: number
  document_id: string
  document_title?: string
  department_name?: string
  creator_username?: string
  creator_name?: string
  create_date?: number
  share_token?: string
}

export async function listDocumentShares(scope: 'mine' | 'all'): Promise<DocumentShareItem[]> {
  const { data } = await api.get<{ shares?: DocumentShareItem[] }>('/share/list', {
    params: { scope },
  })
  return data?.shares ?? []
}

export async function updateDocumentShareExport(shareId: string, allowExport: boolean): Promise<ShareMutationResponse> {
  return updateShare(shareId, { allow_export: allowExport })
}

export async function updateDocumentShare(
  shareId: string,
  payload: ShareSettingsPayload,
): Promise<ShareMutationResponse> {
  return updateShare(shareId, payload)
}

export async function deleteDocumentShare(shareId: string): Promise<void> {
  await api.delete(`/share/${encodeURIComponent(shareId)}`)
}

export async function listWorkflowShares(scope: 'mine' | 'all'): Promise<WorkflowShareItem[]> {
  const { data } = await api.get<{ shares?: WorkflowShareItem[] }>('/route/share/list', {
    params: { scope },
  })
  return data?.shares ?? []
}

export async function revokeWorkflowShareLink(routeId: string): Promise<void> {
  await api.post(`/route/${encodeURIComponent(routeId)}/share`, toFormBody({ enabled: false }))
}

// --- System Config, Theme, OCR, SMTP, Org Labels, Webhooks ---

export async function updateGeneralConfig(payload: {
  default_language?: string
  base_url?: string
}): Promise<void> {
  await api.post('/app/config', toFormBody(payload))
}

export async function setRobotsIndexing(enabled: boolean): Promise<void> {
  await api.post('/app/config_robots', toFormBody({ enabled }))
}

export async function setWebhookAllowLoopback(allowLoopback: boolean): Promise<{ webhook_allow_loopback: boolean }> {
  const { data } = await api.post<{ webhook_allow_loopback?: boolean }>(
    '/app/config_webhook',
    toFormBody({ allow_loopback: allowLoopback }),
  )
  return { webhook_allow_loopback: Boolean(data?.webhook_allow_loopback) }
}

export interface PendingCountIntranetConfigData {
  enabled: boolean
  cidrs: string
  suggested_cidrs: string
}

export async function getPendingCountIntranetConfig(): Promise<PendingCountIntranetConfigData> {
  const { data } = await api.get<Partial<PendingCountIntranetConfigData>>('/app/config_pending_count_intranet')
  return {
    enabled: Boolean(data?.enabled),
    cidrs: data?.cidrs || '',
    suggested_cidrs:
      data?.suggested_cidrs || '127.0.0.1/32, ::1/128, 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16',
  }
}

export async function savePendingCountIntranetConfig(payload: {
  enabled: boolean
  cidrs: string
}): Promise<PendingCountIntranetConfigData> {
  const { data } = await api.post<Partial<PendingCountIntranetConfigData>>(
    '/app/config_pending_count_intranet',
    toFormBody({ enabled: payload.enabled, cidrs: payload.cidrs }),
  )
  return {
    enabled: Boolean(data?.enabled),
    cidrs: data?.cidrs || '',
    suggested_cidrs:
      data?.suggested_cidrs || '127.0.0.1/32, ::1/128, 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16',
  }
}

export async function setOcrEnabled(enabled: boolean): Promise<void> {
  await api.post('/app/ocr', toFormBody({ enabled }))
}

export interface OcrConfigData {
  engine: 'tesseract' | 'ollama' | 'openai' | string
  fallback_tesseract: boolean
  ai_base_url: string
  ai_api_key?: string
  ai_api_key_set?: boolean
  clear_api_key?: boolean
  ai_model: string
  ai_timeout_seconds: number
  ai_prompt: string
  pdf_force_ai: boolean
  tesseract_path: string
}

export async function getOcrConfig(): Promise<OcrConfigData> {
  const { data } = await api.get<Partial<OcrConfigData>>('/app/ocr')
  return {
    engine: data?.engine || 'tesseract',
    fallback_tesseract: data?.fallback_tesseract !== false,
    ai_base_url: data?.ai_base_url || 'http://localhost:11434',
    ai_api_key: '',
    ai_api_key_set: Boolean(data?.ai_api_key_set),
    clear_api_key: false,
    ai_model: data?.ai_model || '',
    ai_timeout_seconds: data?.ai_timeout_seconds || 120,
    ai_prompt: data?.ai_prompt || '',
    pdf_force_ai: Boolean(data?.pdf_force_ai),
    tesseract_path: data?.tesseract_path || '',
  }
}

export async function saveOcrConfig(payload: OcrConfigData): Promise<void> {
  await api.post('/app/ocr/config', toFormBody(payload as unknown as Record<string, unknown>))
}

export interface TesseractTestResult {
  ok: boolean
  resolved_path?: string
  version?: string
  languages?: string[]
  error?: string
}

export async function testTesseract(tesseractPath: string): Promise<TesseractTestResult> {
  const { data } = await api.post<TesseractTestResult>(
    '/app/ocr/test-tesseract',
    toFormBody({ tesseract_path: tesseractPath }),
  )
  return data
}

export interface AiOcrTestResult {
  ok: boolean
  models?: string[]
  model_found?: boolean
  error?: string
}

export async function testAiOcrConnection(payload: {
  engine: string
  ai_base_url: string
  ai_api_key?: string
  clear_api_key?: boolean
  ai_model?: string
  ai_timeout_seconds?: number
}): Promise<AiOcrTestResult> {
  const { data } = await api.post<AiOcrTestResult>('/app/ocr/test', toFormBody(payload))
  return data
}

// --- OnlyOffice Document Server ---

export interface OnlyOfficeConfigData {
  enabled: boolean
  public_url: string
  internal_url: string
  callback_url: string
  jwt_secret?: string
  jwt_secret_set?: boolean
  clear_jwt_secret?: boolean
  trust_self_signed: boolean
  editable_types: string[]
}

export interface OnlyOfficeTestResult {
  ok: boolean
  version?: string
  error?: string
}

export interface OnlyOfficeSaveResult {
  status: string
  enabled: boolean
  version?: string
  editable_types?: string[]
}

export const DEFAULT_ONLYOFFICE_EDITABLE_TYPES = ['word', 'cell', 'slide', 'pdf']

export async function getOnlyOfficeConfig(): Promise<OnlyOfficeConfigData> {
  const { data } = await api.get<Partial<OnlyOfficeConfigData>>('/app/onlyoffice')
  return {
    enabled: Boolean(data?.enabled),
    public_url: data?.public_url || '',
    internal_url: data?.internal_url || '',
    callback_url: data?.callback_url || '',
    jwt_secret: '',
    jwt_secret_set: Boolean(data?.jwt_secret_set),
    clear_jwt_secret: false,
    trust_self_signed: data?.trust_self_signed !== false,
    editable_types: Array.isArray(data?.editable_types)
      ? data.editable_types
      : [...DEFAULT_ONLYOFFICE_EDITABLE_TYPES],
  }
}

export async function testOnlyOfficeConnection(payload: {
  public_url: string
  internal_url?: string
  jwt_secret?: string
  clear_jwt_secret?: boolean
  trust_self_signed: boolean
}): Promise<OnlyOfficeTestResult> {
  const { data } = await api.post<OnlyOfficeTestResult>(
    '/app/onlyoffice/test',
    toFormBody(payload as unknown as Record<string, unknown>),
  )
  return data
}

export async function saveOnlyOfficeConfig(payload: OnlyOfficeConfigData): Promise<OnlyOfficeSaveResult> {
  const body: Record<string, unknown> = {
    enabled: payload.enabled,
    public_url: payload.public_url,
    internal_url: payload.internal_url,
    callback_url: payload.callback_url,
    jwt_secret: payload.jwt_secret || '',
    clear_jwt_secret: Boolean(payload.clear_jwt_secret),
    trust_self_signed: payload.trust_self_signed,
    editable_types: (payload.editable_types || []).join(','),
  }
  const { data } = await api.post<OnlyOfficeSaveResult>('/app/onlyoffice', toFormBody(body))
  return data
}

export async function disableOnlyOffice(): Promise<OnlyOfficeSaveResult> {
  const { data } = await api.post<OnlyOfficeSaveResult>(
    '/app/onlyoffice',
    toFormBody({ enabled: false }),
  )
  return data
}

// --- File Version Diff ---

export interface FileDiffConfigData {
  enabled: boolean
  types: string[]
}

export const DEFAULT_FILE_DIFF_TYPES = ['word', 'excel', 'text', 'pdf']

export async function getFileDiffConfig(): Promise<FileDiffConfigData> {
  const { data } = await api.get<Partial<FileDiffConfigData>>('/app/file_diff')
  return {
    enabled: Boolean(data?.enabled),
    types: Array.isArray(data?.types) ? data.types : [...DEFAULT_FILE_DIFF_TYPES],
  }
}

export async function saveFileDiffConfig(payload: FileDiffConfigData): Promise<FileDiffConfigData> {
  const { data } = await api.post<FileDiffConfigData>(
    '/app/file_diff',
    toFormBody({
      enabled: payload.enabled,
      types: (payload.types || []).join(','),
    }),
  )
  return {
    enabled: Boolean(data?.enabled),
    types: Array.isArray(data?.types) ? data.types : [],
  }
}

export async function setFileDeleteMode(enabled: boolean): Promise<void> {
  await api.post('/app/file_delete', toFormBody({ enabled }))
}

export async function setFileDuplicateMode(enabled: boolean): Promise<void> {
  await api.post('/app/file_duplicate', toFormBody({ enabled }))
}

export async function setFileDownloadMode(enabled: boolean): Promise<void> {
  await api.post('/app/file_download', toFormBody({ enabled }))
}

export async function setGroupViewAllMode(enabled: boolean): Promise<void> {
  await api.post('/app/group_view_all', toFormBody({ enabled }))
}

export async function setUserDelegationSelfManageMode(enabled: boolean): Promise<void> {
  await api.post('/app/user_delegation_self_manage', toFormBody({ enabled }))
}

export async function setPersonalTagSpaceMode(enabled: boolean): Promise<void> {
  await api.post('/app/personal_tag_space', toFormBody({ enabled }))
}

export async function lockFileEncryptMode(enabled: boolean): Promise<void> {
  await api.post('/app/file_encrypt', toFormBody({ enabled }))
}

export async function saveWatermarkConfig(enabled: boolean, dateFormat: string): Promise<void> {
  await api.post('/app/config_watermark', toFormBody({ enabled, date_format: dateFormat }))
}

export async function getWorkflowManagerGroups(): Promise<string[]> {
  const { data } = await api.get<{ group_ids?: string[] }>('/app/config_workflow_managers')
  return data?.group_ids ?? []
}

export async function saveWorkflowManagerGroups(groupIds: string[]): Promise<string[]> {
  const { data } = await api.post<{ group_ids?: string[] }>(
    '/app/config_workflow_managers',
    toFormBody({ group_ids: groupIds.join(',') }),
  )
  return data?.group_ids ?? groupIds
}

export interface OrgLabelsConfig {
  org_levels: Record<string, Record<string, string>>
  job_ranks: Record<string, Record<string, string>>
  job_rank_titles: Record<string, Record<string, string>>
}

export async function getOrgLabelsConfig(): Promise<OrgLabelsConfig> {
  const { data } = await api.get<Partial<OrgLabelsConfig>>('/app/config_org_labels')
  return {
    org_levels: data?.org_levels ?? {},
    job_ranks: data?.job_ranks ?? {},
    job_rank_titles: data?.job_rank_titles ?? {},
  }
}

export async function saveOrgLabelsConfig(payload: OrgLabelsConfig): Promise<OrgLabelsConfig> {
  const { data } = await api.post<Partial<OrgLabelsConfig>>(
    '/app/config_org_labels',
    toFormBody({
      org_levels: JSON.stringify(payload.org_levels),
      job_ranks: JSON.stringify(payload.job_ranks),
      job_rank_titles: JSON.stringify(payload.job_rank_titles),
    }),
  )
  return {
    org_levels: data?.org_levels ?? {},
    job_ranks: data?.job_ranks ?? {},
    job_rank_titles: data?.job_rank_titles ?? {},
  }
}

export async function updateThemeConfig(payload: {
  name?: string
  color?: string
  css?: string
}): Promise<void> {
  await api.post('/theme', toFormBody(payload))
}

export async function uploadThemeImage(type: 'logo' | 'background', file: File): Promise<void> {
  const fd = new FormData()
  fd.append('image', file)
  await api.put(`/theme/image/${type}`, fd, {
    headers: { 'Content-Type': 'multipart/form-data' },
  })
}

export interface SmtpConfigData {
  hostname: string
  port?: number | string | null
  security: string
  username: string
  password: string
  from_name: string
  from: string
  workflow_email_enabled: boolean
  test_to?: string
}

export async function getSmtpConfig(): Promise<SmtpConfigData> {
  const { data } = await api.get<Partial<SmtpConfigData>>('/app/config_smtp')
  return {
    hostname: data?.hostname || '',
    port: data?.port ?? null,
    security: data?.security || 'AUTO',
    username: data?.username || '',
    password: data?.password || '',
    from_name: data?.from_name || 'VBear',
    from: data?.from || '',
    workflow_email_enabled: Boolean(data?.workflow_email_enabled),
    test_to: data?.test_to || '',
  }
}

export async function saveSmtpConfig(payload: SmtpConfigData): Promise<void> {
  await api.post('/app/config_smtp', toFormBody(payload as unknown as Record<string, unknown>))
}

export interface NotificationConfigData {
  workflow_email_enabled: boolean
  item_notify_email_enabled: boolean
  notification_retention_days: number
  smtp_configured?: boolean
}

export async function getNotificationConfig(): Promise<NotificationConfigData> {
  const { data } = await api.get<Partial<NotificationConfigData>>('/app/config_notification')
  return {
    workflow_email_enabled: Boolean(data?.workflow_email_enabled),
    item_notify_email_enabled: Boolean(data?.item_notify_email_enabled),
    notification_retention_days:
      typeof data?.notification_retention_days === 'number' ? data.notification_retention_days : 90,
    smtp_configured: Boolean(data?.smtp_configured),
  }
}

export async function saveNotificationConfig(payload: {
  workflow_email_enabled: boolean
  item_notify_email_enabled: boolean
  notification_retention_days: number
}): Promise<NotificationConfigData> {
  const { data } = await api.post<Partial<NotificationConfigData>>(
    '/app/config_notification',
    toFormBody(payload),
  )
  return {
    workflow_email_enabled: Boolean(data?.workflow_email_enabled),
    item_notify_email_enabled: Boolean(data?.item_notify_email_enabled),
    notification_retention_days:
      typeof data?.notification_retention_days === 'number'
        ? data.notification_retention_days
        : payload.notification_retention_days,
    smtp_configured: Boolean(data?.smtp_configured),
  }
}

export async function testSmtpConfig(payload: {
  to: string
  hostname: string
  port?: number | string | null
  security: string
  username: string
  password: string
  from: string
  from_name: string
}): Promise<void> {
  await api.post('/app/test_smtp', toFormBody(payload))
}

export interface SystemWebhookItem {
  id: string
  event: string
  url: string
  create_date?: number
}

export async function listSystemWebhooks(): Promise<SystemWebhookItem[]> {
  const { data } = await api.get<{ webhooks?: SystemWebhookItem[] }>('/webhook')
  return data?.webhooks ?? []
}

export async function createSystemWebhook(payload: { event: string; url: string }): Promise<void> {
  await api.put('/webhook', toFormBody(payload))
}

export async function deleteSystemWebhook(id: string): Promise<void> {
  await api.delete(`/webhook/${encodeURIComponent(id)}`)
}

// --- Vocabulary ---

export interface VocabularyEntry {
  id: string
  name?: string
  value: string
  order: number
}

export async function listVocabulary(name: string): Promise<VocabularyEntry[]> {
  const { data } = await api.get<{ entries?: VocabularyEntry[] }>(
    `/vocabulary/${encodeURIComponent(name)}`,
  )
  return data?.entries ?? []
}

export async function createVocabularyEntry(payload: {
  name: string
  value: string
  order?: number
}): Promise<VocabularyEntry> {
  const { data } = await api.put<VocabularyEntry>('/vocabulary', toFormBody(payload))
  return data
}

export async function updateVocabularyEntry(entry: VocabularyEntry): Promise<void> {
  await api.post(
    `/vocabulary/${encodeURIComponent(entry.id)}`,
    toFormBody({ value: entry.value, order: entry.order }),
  )
}

export async function deleteVocabularyEntry(id: string): Promise<void> {
  await api.delete(`/vocabulary/${encodeURIComponent(id)}`)
}

// --- Metadata ---

export interface MetadataFieldItem {
  id: string
  name: string
  type: 'STRING' | 'INTEGER' | 'FLOAT' | 'DATE' | 'BOOLEAN' | string
}

export async function listMetadataFields(): Promise<MetadataFieldItem[]> {
  const { data } = await api.get<{ metadata?: MetadataFieldItem[] }>('/metadata', {
    params: { sort_column: 1, asc: true },
  })
  return data?.metadata ?? []
}

export async function createMetadataField(payload: {
  name: string
  type: string
}): Promise<MetadataFieldItem> {
  const { data } = await api.put<MetadataFieldItem>('/metadata', toFormBody(payload))
  return data
}

export async function updateMetadataField(id: string, name: string): Promise<void> {
  await api.post(`/metadata/${encodeURIComponent(id)}`, toFormBody({ name }))
}

export async function deleteMetadataField(id: string): Promise<void> {
  await api.delete(`/metadata/${encodeURIComponent(id)}`)
}

// --- Inbox ---

export interface InboxConfigData {
  enabled: boolean
  autoTagsEnabled: boolean
  deleteImported: boolean
  hostname: string
  port?: number | null
  starttls: boolean
  username: string
  password: string
  folder: string
  tag: string
  last_sync?: {
    date?: number
    count?: number
    error?: string
  } | null
}

export async function getInboxConfig(): Promise<InboxConfigData> {
  const { data } = await api.get<Partial<InboxConfigData>>('/app/config_inbox')
  return {
    enabled: Boolean(data?.enabled),
    autoTagsEnabled: Boolean(data?.autoTagsEnabled),
    deleteImported: Boolean(data?.deleteImported),
    hostname: data?.hostname || '',
    port: data?.port ?? null,
    starttls: Boolean(data?.starttls),
    username: data?.username || '',
    password: data?.password || '',
    folder: data?.folder || '',
    tag: data?.tag || '',
    last_sync: data?.last_sync ?? null,
  }
}

export async function saveInboxConfig(payload: InboxConfigData): Promise<void> {
  await api.post('/app/config_inbox', toFormBody(payload as unknown as Record<string, unknown>))
}

export async function testInboxConfig(): Promise<{ count: number }> {
  const { data } = await api.post<{ count: number }>('/app/test_inbox')
  return data
}

// --- Multi-LDAP ---

export interface LdapServerConfig {
  name: string
  enabled: boolean
  host: string
  port: number
  usessl?: boolean
  usestarttls?: boolean
  security: 'NONE' | 'SSL' | 'STARTTLS'
  trust_self_signed: boolean
  admin_dn: string
  admin_password: string
  base_dn: string
  filter: string
  default_email: string
  default_storage: number
  default_group: string
  default_groupmembership: string
  group_sync_mode: 'FIRST_LOGIN' | 'ADD_ONLY' | 'FULL_SYNC'
  default_name_attribute: string
  order?: number
}

export async function getLdapConfig(): Promise<{
  servers?: Partial<LdapServerConfig>[]
  host?: string
  enabled?: boolean
  port?: number
  usessl?: boolean
  usestarttls?: boolean
  trust_self_signed?: boolean
  admin_dn?: string
  admin_password?: string
  base_dn?: string
  filter?: string
  default_email?: string
  default_storage?: number
  default_group?: string
  default_groupmembership?: string
  group_sync_mode?: string
  default_name_attribute?: string
}> {
  const { data } = await api.get('/app/config_ldap')
  return data ?? {}
}

export async function saveLdapConfig(servers: Record<string, unknown>[]): Promise<void> {
  await api.post('/app/config_ldap', toFormBody({ servers_json: JSON.stringify(servers) }))
}

export async function testLdapConnection(payload: {
  host: string
  port: number
  usessl: boolean
  usestarttls: boolean
  trust_self_signed: boolean
  admin_dn: string
  admin_password: string
  base_dn: string
}): Promise<void> {
  await api.post('/app/test_ldap', toFormBody(payload))
}

// --- Monitoring (Logs, Reindex, Storage Integrity) ---

export interface ServerLogItem {
  date: number
  level: string
  tag: string
  message: string
}

export async function listServerLogs(params: {
  limit: number
  offset: number
  level?: string
  message?: string
}): Promise<{ logs: ServerLogItem[]; total: number }> {
  const { data } = await api.get<{ logs?: ServerLogItem[]; total?: number }>('/app/log', { params })
  const logs = data?.logs ?? []
  return {
    logs,
    total: typeof data?.total === 'number' ? data.total : logs.length,
  }
}

export interface ReindexErrorItem {
  file_id?: string
  file_name?: string
  message?: string
}

export interface ReindexStatus {
  running: boolean
  phase?: string
  percent?: number
  ocr_mode?: string
  processed_documents?: number
  total_documents?: number
  processed_files?: number
  total_files?: number
  ocr_processed?: number
  ocr_total?: number
  ocr_succeeded?: number
  ocr_skipped?: number
  ocr_failed?: number
  current_item?: string
  started_at?: number
  finished_at?: number
  error_message?: string
  errors?: ReindexErrorItem[]
}

export async function getReindexStatus(): Promise<ReindexStatus> {
  const { data } = await api.get<ReindexStatus>('/app/batch/reindex/status')
  return data
}

export async function startReindex(ocrMode: string): Promise<{ progress?: ReindexStatus }> {
  const { data } = await api.post<{ progress?: ReindexStatus }>(
    '/app/batch/reindex',
    toFormBody({ ocr_mode: ocrMode }),
  )
  return data ?? {}
}

export interface PreviewRebuildStatus {
  running: boolean
  phase: 'IDLE' | 'RUNNING' | 'DONE' | 'ERROR' | string
  total: number
  processed: number
  succeeded: number
  failed: number
  percent: number
  types?: string[]
  error_message?: string
}

export async function getRebuildPreviewsStatus(): Promise<PreviewRebuildStatus> {
  const { data } = await api.get<PreviewRebuildStatus>('/app/batch/rebuild_previews/status')
  return data
}

export async function startRebuildPreviews(types: string[]): Promise<{ progress?: PreviewRebuildStatus }> {
  const { data } = await api.post<{ progress?: PreviewRebuildStatus }>(
    '/app/batch/rebuild_previews',
    toFormBody({ types: types.join(',') }),
  )
  return data ?? {}
}

export interface IntegrityOrphanedVersion {
  file_id: string
  file_name?: string
  document_id?: string
  document_title?: string
  version?: number
  version_label?: string
  disk_exists?: boolean
}

export interface IntegrityOrphanedDiskFile {
  relative_path: string
  size: number
}

export interface IntegrityMissingFile {
  file_id: string
  file_name?: string
  document_id?: string
  document_title?: string
  latest_version?: boolean
  expected_path?: string
}

export interface IntegrityScanResult {
  total_db_files: number
  orphaned_disk_bytes: number
  orphaned_versions: IntegrityOrphanedVersion[]
  orphaned_disk_files: IntegrityOrphanedDiskFile[]
  missing_files: IntegrityMissingFile[]
}

export async function scanStorageIntegrity(): Promise<IntegrityScanResult> {
  const { data } = await api.get<IntegrityScanResult>('/app/integrity/scan')
  return {
    total_db_files: data?.total_db_files ?? 0,
    orphaned_disk_bytes: data?.orphaned_disk_bytes ?? 0,
    orphaned_versions: data?.orphaned_versions ?? [],
    orphaned_disk_files: data?.orphaned_disk_files ?? [],
    missing_files: data?.missing_files ?? [],
  }
}

export async function cleanStorageIntegrity(
  fileIds: string[],
  diskPaths: string[],
): Promise<{ cleaned_db_files: number; cleaned_disk_files: number }> {
  const { data } = await api.post<{ cleaned_db_files?: number; cleaned_disk_files?: number }>(
    '/app/integrity/clean',
    toFormBody({ file_ids: fileIds, disk_paths: diskPaths }),
  )
  return {
    cleaned_db_files: data?.cleaned_db_files ?? 0,
    cleaned_disk_files: data?.cleaned_disk_files ?? 0,
  }
}

// --- Backup & Restore ---

export interface BackupInfoData {
  database_driver?: string
  file_encrypt?: boolean
  file_encrypt_locked?: boolean
  file_delete?: boolean
  file_duplicate?: boolean
  file_download?: boolean
  document_count?: number
  file_count?: number
  storage_size_bytes?: number
  storage_path?: string
  maintenance_mode?: boolean
}

export async function getBackupInfo(): Promise<BackupInfoData> {
  const { data } = await api.get<BackupInfoData>('/backup/info')
  return data ?? {}
}

export async function uploadRestoreBackup(
  file: File,
  onProgress?: (pct: number) => void,
): Promise<void> {
  const fd = new FormData()
  fd.append('file', file)
  await api.post('/backup/restore', fd, {
    headers: { 'Content-Type': 'multipart/form-data' },
    onUploadProgress: (evt) => {
      if (evt.total && onProgress) {
        onProgress(Math.min(99, Math.round((evt.loaded * 100) / evt.total)))
      }
    },
  })
}

export interface ResticSnapshotItem {
  id: string
  short_id: string
  time: string
  hostname?: string
  note?: string
  tags?: string[]
  paths?: string[]
  total_size_bytes?: number
}

export interface ResticStatusData {
  restic_installed?: boolean
  restic_version?: string
  restic_semver?: string
  restic_binary?: string
  restic_source?: string
  restic_binary_warning?: string
  overridden_by_env?: boolean
  upgrade_supported?: boolean
  data_bin_writable?: boolean
  data_bin_path?: string
  upgrading?: boolean
  repository?: string
  configured_repository?: string
  default_repository?: string
  password_configured?: boolean
  enabled?: boolean
  initialized?: boolean
  repo_exists_on_disk?: boolean
  running?: boolean
  restoring?: boolean
  maintenance_mode?: boolean
  last_operation?: 'NONE' | 'BACKUP' | 'RESTORE' | 'FORGET' | 'PRUNE' | string
  last_status?: 'IDLE' | 'RUNNING' | 'SUCCESS' | 'FAILED' | string
  last_phase?: string
  last_started_at?: number
  last_finished_at?: number
  last_message?: string
  last_error?: string
  last_snapshot_id?: string
  last_data_added_bytes?: number
  last_total_bytes?: number
  last_requested_by?: string
  last_note?: string
  last_pre_restore_storage_path?: string
  repo_size_bytes?: number
  prune_recommended?: boolean
  last_deleted_count?: number
  last_reclaimed_bytes?: number
  last_repo_size_before_bytes?: number
  last_repo_size_after_bytes?: number
  total_snapshots?: number
  total_snapshots_all?: number
  search_query?: string
  page?: number
  page_size?: number
  snapshots?: ResticSnapshotItem[]
}

export async function getResticStatus(
  page = 1,
  pageSize = 10,
  q = '',
  refreshSize = false,
): Promise<ResticStatusData> {
  const params: Record<string, string | number | boolean> = { page, page_size: pageSize }
  if (q.trim()) {
    params.q = q.trim()
  }
  if (refreshSize) {
    params.refresh_size = true
  }
  const { data } = await api.get<ResticStatusData>('/backup/restic/status', { params })
  return data ?? {}
}

export async function saveResticConfig(payload: {
  repository?: string
  password: string
  confirm_password?: string
}): Promise<void> {
  await api.post('/backup/restic/config', toFormBody(payload))
}

export async function changeResticPassword(payload: {
  old_password: string
  new_password: string
  confirm_new_password: string
}): Promise<void> {
  await api.post('/backup/restic/change_password', toFormBody(payload))
}

export async function runResticBackup(note = ''): Promise<void> {
  const trimmed = note.trim()
  await api.post('/backup/restic/run', toFormBody(trimmed ? { note: trimmed } : {}))
}

export async function restoreResticSnapshot(snapshotId: string): Promise<void> {
  await api.post('/backup/restic/restore', toFormBody({ snapshot_id: snapshotId }))
}

export async function deleteResticSnapshots(
  snapshotIds: string[],
): Promise<{ status: string; count: number; snapshot_ids: string[] }> {
  const { data } = await api.post<{ status: string; count: number; snapshot_ids: string[] }>(
    '/backup/restic/snapshots/delete',
    toFormBody({ snapshot_ids: snapshotIds }),
  )
  return data
}

export async function pruneResticRepository(): Promise<{ status: string }> {
  const { data } = await api.post<{ status: string }>('/backup/restic/prune', toFormBody({}))
  return data
}

export interface ResticMigrationInspectResult {
  repository: string
  default_repository: string
  total_snapshots: number
  total_snapshots_all: number
  search_query?: string
  page: number
  page_size: number
  snapshots: ResticSnapshotItem[]
}

export interface ResticUpgradeCheckResult {
  restic_installed: boolean
  current_version: string
  current_semver: string
  current_binary_path: string
  current_source: string
  overridden_by_env: boolean
  latest_version: string
  upgrade_available: boolean
  upgrade_supported: boolean
  platform_asset: string
  data_bin_path: string
  data_bin_writable: boolean
  online_check_ok: boolean
  maintenance_mode: boolean
  error?: string
  warning?: string
}

export interface ResticUpgradeResult {
  status: string
  previous_version: string
  new_version: string
  new_raw_version: string
  installed_path: string
  sha256: string
  sha256_verified: boolean
  active_binary_path: string
  active_source: string
  overridden_by_env: boolean
}

export async function detectMigrationRestic(): Promise<ResticMigrationSummary> {
  const { data } = await api.get<ResticMigrationSummary>('/backup/restic/migration/detect')
  return data
}

export async function inspectMigrationRestic(payload: {
  repository?: string
  password: string
  page?: number
  page_size?: number
  q?: string
}): Promise<ResticMigrationInspectResult> {
  const body: Record<string, unknown> = {
    repository: payload.repository ?? '',
    password: payload.password,
    page: payload.page ?? 1,
    page_size: payload.page_size ?? 10,
  }
  if (payload.q && payload.q.trim()) {
    body.q = payload.q.trim()
  }
  const { data } = await api.post<ResticMigrationInspectResult>(
    '/backup/restic/migration/inspect',
    toFormBody(body),
  )
  return data
}

export async function restoreMigrationRestic(payload: {
  repository?: string
  password: string
  snapshot_id: string
}): Promise<void> {
  await api.post('/backup/restic/migration/restore', toFormBody(payload))
}

export async function checkResticUpgrade(): Promise<ResticUpgradeCheckResult> {
  const { data } = await api.get<ResticUpgradeCheckResult>('/backup/restic/upgrade/check')
  return data
}

export async function upgradeResticBinary(): Promise<ResticUpgradeResult> {
  const { data } = await api.post<ResticUpgradeResult>('/backup/restic/upgrade')
  return data
}

// --- Plugins Management ---

export interface ManagedPluginItem {
  id: string
  name: string
  description?: string
  version: string
  bundled_version?: string
  upgrade_available?: boolean
  enabled: boolean
  purge_on_disable?: boolean
  protected_tags?: { name: string; color?: string }[]
}

export async function listManagedPlugins(): Promise<ManagedPluginItem[]> {
  const { data } = await api.get<{ plugins?: ManagedPluginItem[] }>('/plugin/list')
  return data?.plugins ?? []
}

export async function runPluginAction(
  id: string,
  action: 'enable' | 'disable' | 'upgrade',
): Promise<void> {
  await api.post(`/plugin/${encodeURIComponent(id)}/${action}`, toFormBody({}))
}

// --- SBOM ---

export interface SbomComponentItem {
  group?: string
  name: string
  version: string
  status?: string
}

export interface SbomEnvironmentInfo {
  app_version?: string
  server_info?: string
  java_version?: string
  java_vendor?: string
  os_name?: string
  os_version?: string
  os_arch?: string
  db_product?: string
  db_version?: string
  jdbc_driver?: string
  jdbc_driver_version?: string
  ocr_enabled?: boolean
  ocr_engine?: string
}

export interface SbomReportData {
  generated_at?: string | number
  environment?: SbomEnvironmentInfo
  plugins?: SbomComponentItem[]
  frontend_libraries?: SbomComponentItem[]
  backend_libraries?: SbomComponentItem[]
}

export async function getSbomReport(refresh = false): Promise<SbomReportData> {
  const { data } = await api.get<SbomReportData>('/app/sbom', {
    params: refresh ? { refresh: true } : undefined,
  })
  return data ?? {}
}

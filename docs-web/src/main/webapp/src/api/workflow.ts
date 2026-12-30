import api, { toFormBody } from './client'
import { getActiveLocale } from '@/i18n'
import type { DocumentAclItem } from './document'

export type WorkflowFieldType =
  | 'TEXT'
  | 'TEXTAREA'
  | 'NUMBER'
  | 'DATE'
  | 'DATE_RANGE'
  | 'DATETIME_RANGE'
  | 'SELECT'
  | 'CHECKBOX_GROUP'
  | 'CHECKBOX'
  | 'USER_PICKER'
  | 'TARGET_PICKER'
  | 'GRID'
  | 'LABEL'

export type GridColumnType = 'TEXT' | 'TEXTAREA' | 'NUMBER' | 'DATE' | 'SELECT' | 'CHECKBOX'

export interface GridColumnDef {
  key: string
  label: string
  type: GridColumnType
  required?: boolean
  options?: string[]
  unit?: string
  min?: number | null
  max?: number | null
  width?: number | null
  placeholder?: string
}

export interface WorkflowFormField {
  key: string
  label: string
  type: WorkflowFieldType
  required?: boolean
  placeholder?: string
  options?: string[]
  unit?: string
  min?: number | null
  max?: number | null
  columns?: GridColumnDef[]
  max_rows?: number | null
  show_in_summary?: boolean
  editable_by?: string[]
  visible_to?: string[]
  content?: string
  tone?: 'default' | 'info' | 'warn'
  show_in_pdf?: boolean
}

export interface StepConditionRule {
  field: string
  operator:
    | 'EQ'
    | 'NEQ'
    | 'GT'
    | 'GTE'
    | 'LT'
    | 'LTE'
    | 'CONTAINS'
    | 'NOT_CONTAINS'
    | 'IS_EMPTY'
    | 'IS_NOT_EMPTY'
  value?: string
}

export interface StepCondition {
  logic: 'AND' | 'OR'
  clauses: StepConditionRule[]
}

export interface StepTargetRule {
  condition: StepCondition
  target: StepTargetConfig
}

export type StepTargetMode =
  | 'STATIC'
  | 'DIRECT_MANAGER'
  | 'ORG_MANAGER'
  | 'DEPARTMENT_MANAGER'
  | 'RANK_MANAGER'
  | 'GROUP_MANAGER'
  | 'FORM_USER'
  | 'FORM_TARGETS'

export interface StepTargetConfig {
  mode?: StepTargetMode
  type?: 'USER' | 'GROUP' | 'UNASSIGNED' | string
  name?: string
  org_level?: number
  min_rank?: number
  group_name?: string
  field_key?: string
  multi_mode?: 'PARALLEL' | 'SEQUENTIAL'
  parallel_mode?: 'ALL' | 'ANY'
  group_expand_mode?: 'GROUP_MANAGER' | 'GROUP'
}

export interface StepTransitionAction {
  type: 'ADD_TAG' | 'REMOVE_TAG' | 'PROCESS_FILES'
  tag?: string
}

export interface StepTransition {
  name: 'VALIDATED' | 'APPROVED' | 'REJECTED' | 'NOTIFIED' | 'ACTIVATED' | string
  actions: StepTransitionAction[]
}

export interface StepDelegationConfig {
  date_range_field: string
  delegate_user_field?: string
}

export interface RouteModelStep {
  type: 'VALIDATE' | 'APPROVE' | 'NOTIFY' | 'ACTIVATE_DELEGATION'
  name: string
  target: StepTargetConfig
  multi_mode?: 'PARALLEL' | 'SEQUENTIAL'
  parallel_mode?: 'ALL' | 'ANY'
  group_expand_mode?: 'GROUP_MANAGER' | 'GROUP'
  allow_upload?: boolean
  require_upload?: boolean
  skip_if_same_as_previous?: boolean
  skip_if_unassigned?: boolean
  allow_reject?: boolean
  allow_reassign?: boolean
  step_condition?: StepCondition | null
  target_rules?: StepTargetRule[]
  form_fields?: WorkflowFormField[]
  delegation_config?: StepDelegationConfig
  transitions?: StepTransition[]
}

export interface RouteModelAclSummary {
  id: string
  name: string
  type: 'USER' | 'GROUP'
  perm?: string
}

export interface RouteModelItem {
  id: string
  name: string
  category?: string
  version?: number
  header?: string
  footer?: string
  steps?: string | RouteModelStep[]
  form_fields?: WorkflowFormField[]
  require_files?: boolean
  uses_department_manager?: boolean
  api_enabled?: boolean
  api_slug?: string
  webhook_url?: string
  webhook_secret?: string
  webhook_events?: string[] | string
  webhook_api_only?: boolean
  docx_template_id?: string
  docx_template_name?: string
  docx_append_history?: boolean
  acls?: DocumentAclItem[]
  read_acls?: RouteModelAclSummary[]
  writable?: boolean
  delegation_count?: number
}

export interface BuiltInTemplateItem {
  folder: string
  name: string
  category?: string
  step_count?: number
  field_count?: number
  description?: string
}

export interface ImportSchemaWarning {
  code: 'MISSING_SCHEMA_VERSION' | 'VERSION_MISMATCH' | 'MISSING_FIELD' | 'UNKNOWN_FIELD' | string
  field?: string
  value?: string
}

export interface ImportPreviewResult {
  workflow?: RouteModelItem & { steps?: RouteModelStep[] }
  current_schema_version?: string
  imported_schema_version?: string
  schema_version_mismatch?: boolean
  schema_warnings?: ImportSchemaWarning[]
  name_conflict?: boolean
  suggested_name?: string
  api_slug_conflict?: boolean
  original_api_slug?: string
  builtin_docx_folder?: string
  builtin_docx_locale?: string
  missing_targets?: Array<{
    step_index?: number
    step_name?: string
    location?: string
    type?: 'USER' | 'GROUP' | string
    name?: string
  }>
}

export interface RouteSummaryField {
  key?: string
  label: string
  value: string
}

export interface DelegatedPrincipalCandidate {
  user_id: string
  username: string
  name?: string
}

export interface RouteListItem {
  route_id: string
  document_id: string
  document_title: string
  route_name: string
  route_category?: string
  route_version?: number
  status: 'PENDING' | 'COMPLETED' | 'REJECTED' | 'CANCELLED' | string
  step_id?: string
  step_name?: string
  current_step_target?: string
  current_step_unassigned?: boolean
  has_unassigned_step?: boolean
  creator_username?: string
  creator_name?: string
  action_date?: number
  is_delegated?: boolean
  delegated_for_user_id?: string
  delegated_for_username?: string
  delegated_for_name?: string
  delegated_candidates?: DelegatedPrincipalCandidate[]
  summary_fields?: RouteSummaryField[]
}

export interface RouteStepReassignLog {
  from_type?: string
  from_name: string
  to_type?: string
  to_name: string
  by: string
  delegated_for?: string
  delegated_for_name?: string
  at: number
  reason?: string
}

export interface NotifyRecipientReceipt {
  user_id: string
  username: string
  name?: string
  read_date?: number | null
}

export interface NotifyReadStats {
  read_count: number
  total_count: number
  recipients: NotifyRecipientReceipt[]
}

export interface NotifiedRouteItem {
  route_id: string
  document_id: string
  document_title: string
  route_name: string
  creator_username: string
  creator_name?: string
  last_notified_at: number
  unread_count: number
  total_count: number
  is_unread: boolean
}

export interface RouteStepDetail {
  id: string
  name: string
  type: 'VALIDATE' | 'APPROVE' | 'NOTIFY' | 'ACTIVATE_DELEGATION' | string
  target: {
    type: 'USER' | 'GROUP' | 'UNASSIGNED' | 'INITIATOR' | string
    name: string
  }
  validator_username?: string
  delegated_for_username?: string
  delegated_for_name?: string
  transition?: 'APPROVED' | 'VALIDATED' | 'REJECTED' | 'CANCELLED' | 'SKIPPED' | 'NOTIFIED' | 'ACTIVATED' | string
  comment?: string
  end_date?: number
  can_reassign?: boolean
  parallel_group?: string
  parallel_mode?: 'ALL' | 'ANY' | string
  form_fields?: WorkflowFormField[]
  form_data?: Record<string, unknown>
  reassign_logs?: RouteStepReassignLog[]
  read_stats?: NotifyReadStats | null
}

export interface ActiveRouteStep {
  id: string
  name: string
  type: 'VALIDATE' | 'APPROVE' | string
  target: {
    type: 'USER' | 'GROUP' | 'UNASSIGNED' | string
    name: string
  }
  transitionable?: boolean
  is_proxy?: boolean
  is_delegated?: boolean
  delegated_for_user_id?: string
  delegated_for_username?: string
  delegated_for_name?: string
  delegated_candidates?: DelegatedPrincipalCandidate[]
  allow_upload?: boolean
  require_upload?: boolean
  allow_reject?: boolean
  allow_reassign?: boolean
  parallel_group?: string
  parallel_mode?: 'ALL' | 'ANY' | string
  form_fields?: WorkflowFormField[]
  editable_route_fields?: WorkflowFormField[]
  route_form_data?: Record<string, unknown>
}

export interface RouteDetail {
  route_id?: string
  id?: string
  document_id?: string
  document_title?: string
  document_readable?: boolean
  route_name?: string
  name?: string
  route_version?: number
  version?: number
  status: 'PENDING' | 'COMPLETED' | 'REJECTED' | 'CANCELLED' | string
  header?: string
  footer?: string
  description?: string
  creator_username?: string
  creator_name?: string
  department_name?: string
  create_date?: number
  share_token?: string
  share_pdf_mode?: 'STANDARD' | 'TEMPLATE' | string
  share_append_history?: boolean
  has_docx_template?: boolean
  docx_template_name?: string
  docx_append_history?: boolean
  can_export_docx?: boolean
  can_manage_share?: boolean
  can_cancel?: boolean
  form_fields?: WorkflowFormField[]
  form_data?: Record<string, unknown>
  summary_fields?: RouteSummaryField[]
  steps: RouteStepDetail[]
}

export interface WebhookDeliveryItem {
  id: string
  group_key?: string
  route_model_id?: string
  route_model_name?: string
  route_category?: string
  document_id?: string
  document_title?: string
  external_ref?: string
  creator_username?: string
  creator_name?: string
  event: string
  status: 'SUCCESS' | 'FAILED' | 'PENDING' | string
  http_status?: number
  attempt_count?: number
  target_url?: string
  last_error?: string
  last_attempt_date?: number
  create_date?: number
  payload?: string
  event_count?: number
  failed_count?: number
  retry_target_id?: string
  events?: WebhookDeliveryItem[]
  _expanded?: boolean
  _showPayload?: boolean
  _retrying?: boolean
}

export interface RouteModelApiSpec {
  id: string
  name: string
  api_slug?: string
  api_enabled?: boolean
  trigger_path?: string
  require_files?: boolean
  description_required?: boolean
  uses_department_manager?: boolean
  can_trigger_on_behalf?: boolean
  form_fields?: Array<{
    key: string
    label: string
    type: string
    required?: boolean
    options?: string[]
    unit?: string
    columns?: GridColumnDef[]
    description?: string
  }>
  sample_form_data?: Record<string, unknown>
  sample_payload?: Record<string, unknown>
  steps?: Array<Record<string, unknown>>
  [key: string]: unknown
}

export interface RouteMaintainSnapshot {
  route_id: string
  document_id: string
  title: string
  description: string
  cancel_reason: string
  create_date: number | null
  form_fields?: WorkflowFormField[]
  form_data?: Record<string, unknown>
  steps: Array<{
    id: string
    name: string
    transition: string
    validator_username?: string
  delegated_for_username?: string
  delegated_for_name?: string
    end_date: number | null
    comment?: string
    form_fields?: WorkflowFormField[]
    form_data?: Record<string, unknown>
    reassign_logs?: RouteStepReassignLog[]
  }>
  files: Array<{
    id: string
    name: string
    size: number
  }>
  audit_logs: Array<{
    id: string
    class_entity: string
    type: string
    create_date: number | null
    username: string
    message: string
    delete?: boolean
  }>
}

// ============================================================
// Route Models API (/api/routemodel)
// ============================================================

export async function listRouteModels(params?: {
  sort_column?: number
  asc?: boolean
  apiOnly?: boolean
}): Promise<RouteModelItem[]> {
  const { data } = await api.get<{ routemodels?: RouteModelItem[] }>('/routemodel', {
    params: { sort_column: 1, asc: true, ...params },
  })
  return data?.routemodels ?? []
}

export async function getRouteModel(id: string): Promise<RouteModelItem> {
  const { data } = await api.get<RouteModelItem>(`/routemodel/${encodeURIComponent(id)}`)
  return data
}

export interface SaveRouteModelPayload {
  name: string
  category?: string
  header?: string
  footer?: string
  steps: string
  form_fields?: string
  require_files?: boolean
  api_enabled?: boolean
  api_slug?: string
  webhook_url?: string
  webhook_secret?: string
  webhook_events?: string
  webhook_api_only?: boolean
  docx_append_history?: boolean
  builtin_docx_folder?: string
  builtin_docx_locale?: string
}

export interface DocxTemplateInspection {
  matched: string[]
  unknown: string[]
}

export async function uploadRouteModelDocxTemplate(
  id: string,
  file: File,
  appendHistory?: boolean,
): Promise<{
  status: string
  docx_template_id: string
  docx_template_name: string
  docx_append_history: boolean
  inspection: DocxTemplateInspection
}> {
  const fd = new FormData()
  fd.append('file', file, file.name)
  if (appendHistory !== undefined) {
    fd.append('append_history', String(appendHistory))
  }
  const { data } = await api.post(`/routemodel/${encodeURIComponent(id)}/template`, fd)
  return data
}

export async function deleteRouteModelDocxTemplate(id: string): Promise<void> {
  await api.delete(`/routemodel/${encodeURIComponent(id)}/template`)
}

export async function inspectRouteModelDocxTemplate(
  id: string,
): Promise<{ inspection: DocxTemplateInspection }> {
  const { data } = await api.get<{ inspection: DocxTemplateInspection }>(
    `/routemodel/${encodeURIComponent(id)}/template/inspect`,
  )
  return data
}

export function buildRouteModelTemplatePreviewUrl(
  id: string,
  format: 'pdf' | 'docx',
  appendHistory: boolean,
): string {
  const lang = getActiveLocale() || 'en'
  const tz = new Date().getTimezoneOffset()
  const q = new URLSearchParams({
    format,
    appendHistory: String(appendHistory),
    lang,
    tz_offset: String(tz),
  })
  return `api/routemodel/${encodeURIComponent(id)}/template/preview?${q.toString()}`
}

export function buildRouteModelTemplateStarterUrl(id: string): string {
  const lang = getActiveLocale() || 'en'
  const q = new URLSearchParams({ lang })
  return `api/routemodel/${encodeURIComponent(id)}/template/starter?${q.toString()}`
}

export interface WorkflowVersionSummary {
  id: string
  version: number
  schema_version?: string
  name: string
  category?: string
  step_count: number
  field_count: number
  saved_by?: string
  saved_at: number
}

export interface WorkflowVersionDetail {
  id: string
  version: number
  schema_version?: string
  name: string
  category?: string
  header?: string
  footer?: string
  require_files: boolean
  api_slug?: string
  form_fields: WorkflowFormField[]
  steps: RouteModelStep[]
  saved_by?: string
  saved_at: number
}

export async function listWorkflowVersions(
  id: string,
  offset = 0,
  limit = 10,
): Promise<{
  current_version: number
  total: number
  offset: number
  limit: number
  versions: WorkflowVersionSummary[]
}> {
  const { data } = await api.get(`/routemodel/${encodeURIComponent(id)}/versions`, {
    params: { offset, limit },
  })
  return data
}

export async function getWorkflowVersion(
  id: string,
  version: number,
): Promise<WorkflowVersionDetail> {
  const { data } = await api.get<WorkflowVersionDetail>(
    `/routemodel/${encodeURIComponent(id)}/versions/${version}`,
  )
  return data
}

export function exportWorkflowVersionJsonUrl(id: string, version: number): string {
  return `api/routemodel/${encodeURIComponent(id)}/versions/${version}/export`
}

export async function createRouteModel(payload: SaveRouteModelPayload): Promise<{ id: string }> {
  const { data } = await api.put<{ id: string }>(
    '/routemodel',
    toFormBody(payload as unknown as Record<string, unknown>),
  )
  return data
}

export async function updateRouteModel(
  id: string,
  payload: SaveRouteModelPayload,
): Promise<{ id: string; version?: number }> {
  const { data } = await api.post<{ id: string; version?: number }>(
    `/routemodel/${encodeURIComponent(id)}`,
    toFormBody(payload as unknown as Record<string, unknown>),
  )
  return data
}

export async function deleteRouteModel(id: string): Promise<void> {
  await api.delete(`/routemodel/${encodeURIComponent(id)}`)
}

export function exportRouteModelJsonUrl(id: string): string {
  return `api/routemodel/${encodeURIComponent(id)}/export`
}

export async function listBuiltInTemplates(locale: string): Promise<BuiltInTemplateItem[]> {
  const { data } = await api.get<{ templates?: BuiltInTemplateItem[] }>('/routemodel/builtin/templates', {
    params: { locale },
  })
  return data?.templates ?? []
}

export async function previewBuiltInTemplate(
  folder: string,
  locale: string,
): Promise<ImportPreviewResult> {
  const { data } = await api.post<ImportPreviewResult>(
    '/routemodel/builtin/preview',
    toFormBody({ folder, locale }),
  )
  return data
}

export async function previewImportRouteModel(jsonStr: string): Promise<ImportPreviewResult> {
  const { data } = await api.post<ImportPreviewResult>(
    '/routemodel/import/preview',
    toFormBody({ json: jsonStr }),
  )
  return data
}

export async function getRouteModelApiSpec(idOrSlug: string): Promise<RouteModelApiSpec> {
  const { data } = await api.get<RouteModelApiSpec>(
    `/routemodel/${encodeURIComponent(idOrSlug)}/api-spec`,
  )
  return data
}

export function getRouteModelOpenApiUrl(idOrSlug: string): string {
  return `api/routemodel/${encodeURIComponent(idOrSlug)}/api-spec?format=openapi`
}

export async function listNotifiedRoutes(
  readStatus: 'all' | 'unread' | 'read' = 'all',
  offset = 0,
  limit = 20,
): Promise<{
  total: number
  unread_total: number
  offset: number
  limit: number
  routes: NotifiedRouteItem[]
}> {
  const { data } = await api.get('/route/notified', {
    params: { read_status: readStatus, offset, limit },
  })
  return data
}

export async function getNotifiedUnreadCount(): Promise<number> {
  const { data } = await api.get<{ count: number }>('/route/notified/unread_count')
  return data?.count ?? 0
}

export async function markRouteNotifiedRead(
  routeId: string,
): Promise<{ updated: number; unread_total: number }> {
  const { data } = await api.post<{ updated: number; unread_total: number }>(
    `/route/${encodeURIComponent(routeId)}/mark_notified_read`,
  )
  return data
}

export async function markAllNotifiedRead(): Promise<{ updated: number; unread_total: number }> {
  const { data } = await api.post<{ updated: number; unread_total: number }>(
    '/route/notified/mark_all_read',
  )
  return data
}

export async function testRouteModelWebhook(
  id: string,
  overrideUrl?: string,
  overrideSecret?: string,
): Promise<{ status: string; http_status?: number; last_error?: string }> {
  const body: Record<string, unknown> = {}
  if (overrideUrl !== undefined) body.webhook_url = overrideUrl
  if (overrideSecret !== undefined) body.webhook_secret = overrideSecret
  const { data } = await api.post<{ status: string; http_status?: number; last_error?: string }>(
    `/routemodel/${encodeURIComponent(id)}/webhook/test`,
    toFormBody(body),
  )
  return data
}

// ============================================================
// Routes API (/api/route)
// ============================================================

export async function listRoutes(params: {
  scope: 'pending' | 'initiated' | 'reviewed' | 'all'
  delegationFilter?: 'all' | 'self' | 'delegated'
  offset?: number
  limit?: number
  dateFrom?: string
  dateTo?: string
  q?: string
  category?: string
  unassignedOnly?: boolean
}): Promise<{ items: RouteListItem[]; total: number; self_total?: number; delegated_total?: number }> {
  const query: Record<string, unknown> = {
    scope: params.scope,
    offset: params.offset ?? 0,
    limit: params.limit ?? 50,
    tz_offset: new Date().getTimezoneOffset(),
  }
  if (params.scope === 'pending' && params.delegationFilter) {
    query.delegationFilter = params.delegationFilter
  }
  if (params.dateFrom) query.dateFrom = params.dateFrom
  if (params.dateTo) query.dateTo = params.dateTo
  if (params.q && params.q.trim()) query.q = params.q.trim()
  if (params.category) query.category = params.category
  if (params.scope === 'all' && params.unassignedOnly) query.unassignedOnly = true

  const { data } = await api.get<{
    items?: RouteListItem[]
    total?: number
    self_total?: number
    delegated_total?: number
  }>('/route/list', {
    params: query,
  })
  return {
    items: data?.items ?? [],
    total: data?.total ?? 0,
    self_total: data?.self_total,
    delegated_total: data?.delegated_total,
  }
}

export async function getDocumentRoutes(documentId: string): Promise<RouteDetail[]> {
  const { data } = await api.get<{ routes?: RouteDetail[] }>('/route', {
    params: { documentId },
  })
  return data?.routes ?? []
}

export async function getRouteDetail(routeId: string): Promise<RouteDetail> {
  const { data } = await api.get<RouteDetail>(`/route/${encodeURIComponent(routeId)}/detail`)
  return data
}

export async function startRoute(payload: {
  routeModelId: string
  documentId: string
  description?: string
  formData?: string
  departmentGroupId?: string
}): Promise<{ route_step?: ActiveRouteStep; route_steps?: ActiveRouteStep[] }> {
  const { data } = await api.post<{ route_step?: ActiveRouteStep; route_steps?: ActiveRouteStep[] }>(
    '/route/start',
    toFormBody(payload as unknown as Record<string, unknown>),
  )
  return data
}

export async function quickStartRoute(payload: {
  routeModelId: string
  title: string
  description?: string
  formData?: string
  departmentGroupId?: string
  files?: string
  tags?: string
}): Promise<{ document_id?: string; route_id?: string }> {
  const { data } = await api.post<{ document_id?: string; route_id?: string }>(
    '/route/quick_start',
    toFormBody(payload as unknown as Record<string, unknown>),
  )
  return data
}

export async function validateRouteStep(payload: {
  documentId: string
  transition: 'VALIDATED' | 'APPROVED' | 'REJECTED'
  comment?: string
  stepId?: string
  returnToStepId?: string | null
  formData?: string
  routeFormData?: string
  delegatedForUserId?: string
}): Promise<{
  readable?: boolean
  route_step?: ActiveRouteStep
  route_steps?: ActiveRouteStep[]
}> {
  const body: Record<string, unknown> = {
    documentId: payload.documentId,
    transition: payload.transition,
  }
  if (payload.comment !== undefined) body.comment = payload.comment
  if (payload.stepId) body.stepId = payload.stepId
  if (payload.returnToStepId) body.returnToStepId = payload.returnToStepId
  if (payload.formData) body.formData = payload.formData
  if (payload.routeFormData) body.routeFormData = payload.routeFormData
  if (payload.delegatedForUserId) body.delegatedForUserId = payload.delegatedForUserId

  const { data } = await api.post<{
    readable?: boolean
    route_step?: ActiveRouteStep
    route_steps?: ActiveRouteStep[]
  }>('/route/validate', toFormBody(body))
  return data
}

export async function deleteRouteInstance(routeId: string): Promise<void> {
  await api.delete(`/route/${encodeURIComponent(routeId)}`)
}

export async function cancelRoute(documentId: string, comment?: string): Promise<void> {
  const params: Record<string, string> = { documentId }
  if (comment && comment.trim()) params.comment = comment.trim()
  await api.delete('/route', { params })
}

export async function reassignRouteStep(
  stepId: string,
  payload: { targetType: string; targetName: string; reason: string; delegatedForUserId?: string },
): Promise<{ step?: RouteStepDetail; is_current_step?: boolean }> {
  const { data } = await api.post<{ step?: RouteStepDetail; is_current_step?: boolean }>(
    `/route/step/${encodeURIComponent(stepId)}/reassign`,
    toFormBody(payload as unknown as Record<string, unknown>),
  )
  return data
}

export async function toggleRouteShare(
  routeId: string,
  enabled: boolean,
  options?: { pdfMode?: 'STANDARD' | 'TEMPLATE'; appendHistory?: boolean },
): Promise<{ share_token?: string; share_pdf_mode?: string; share_append_history?: boolean }> {
  const body: Record<string, unknown> = { enabled }
  if (options?.pdfMode) body.pdf_mode = options.pdfMode
  if (options?.appendHistory !== undefined) body.append_history = options.appendHistory
  const { data } = await api.post<{
    share_token?: string
    share_pdf_mode?: string
    share_append_history?: boolean
  }>(`/route/${encodeURIComponent(routeId)}/share`, toFormBody(body))
  return data ?? {}
}

export function buildRouteExportPdfUrl(
  documentId: string,
  routeId?: string | null,
  options?: { mode?: 'standard' | 'template'; format?: 'pdf' | 'docx'; appendHistory?: boolean },
): string {
  const lang = getActiveLocale() || 'en'
  const tz = new Date().getTimezoneOffset()
  const q = new URLSearchParams({
    documentId,
    lang,
    tz_offset: String(tz),
  })
  if (routeId) q.set('routeId', routeId)
  if (options?.mode) q.set('mode', options.mode)
  if (options?.format) q.set('format', options.format)
  if (options?.appendHistory !== undefined) q.set('appendHistory', String(options.appendHistory))
  return `api/route/export?${q.toString()}`
}

export function buildRouteSharePdfUrl(shareToken: string): string {
  if (!shareToken) return ''
  const lang = getActiveLocale() || 'en'
  const tz = new Date().getTimezoneOffset()
  const base = window.location.origin + window.location.pathname.replace(/\/[^/]*$/, '')
  return `${base}/api/route/export?shareToken=${encodeURIComponent(shareToken)}&lang=${encodeURIComponent(lang)}&tz_offset=${encodeURIComponent(tz)}`
}

export async function getRouteMaintainSnapshot(routeId: string): Promise<RouteMaintainSnapshot> {
  const { data } = await api.get<RouteMaintainSnapshot>(
    `/route/${encodeURIComponent(routeId)}/maintain`,
  )
  return data
}

export async function saveRouteMaintainSnapshot(
  routeId: string,
  body: Record<string, unknown>,
): Promise<void> {
  await api.post(`/route/${encodeURIComponent(routeId)}/maintain`, body, {
    headers: { 'Content-Type': 'application/json' },
  })
}

export async function uploadSilentDocumentFile(
  documentId: string,
  file: File,
): Promise<{ id: string; size?: number }> {
  const fd = new FormData()
  fd.append('id', documentId)
  fd.append('silent', 'true')
  fd.append('file', file, encodeURIComponent(file.name))
  const { data } = await api.put<{ id: string; size?: number }>('/file', fd)
  return data
}

export async function deleteSilentDocumentFile(fileId: string): Promise<void> {
  await api.delete(`/file/${encodeURIComponent(fileId)}`, { params: { silent: true } })
}

// ============================================================
// Webhook Deliveries API (/api/webhook/deliveries)
// ============================================================

export async function listWebhookDeliveries(params: {
  status?: string
  event?: string
  category?: string
  routeModelId?: string
  q?: string
  grouped?: boolean
  offset?: number
  limit?: number
}): Promise<{ deliveries: WebhookDeliveryItem[]; total: number }> {
  const query: Record<string, unknown> = {
    offset: params.offset ?? 0,
    limit: params.limit ?? 20,
    grouped: params.grouped !== false,
  }
  if (params.status) query.status = params.status
  if (params.event) query.event = params.event
  if (params.category) query.category = params.category
  if (params.routeModelId) query.routeModelId = params.routeModelId
  if (params.q && params.q.trim()) query.q = params.q.trim()

  const { data } = await api.get<{ deliveries?: WebhookDeliveryItem[]; total?: number }>(
    '/webhook/deliveries',
    { params: query },
  )
  return {
    deliveries: data?.deliveries ?? [],
    total: data?.total ?? 0,
  }
}

export async function retryWebhookDelivery(id: string): Promise<Partial<WebhookDeliveryItem>> {
  const { data } = await api.post<Partial<WebhookDeliveryItem>>(
    `/webhook/deliveries/${encodeURIComponent(id)}/retry`,
  )
  return data ?? {}
}

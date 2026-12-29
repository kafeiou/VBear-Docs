<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import DOMPurify from 'dompurify'
import { useToast } from 'primevue/usetoast'
import { useConfirm } from 'primevue/useconfirm'
import Button from 'primevue/button'
import InputText from 'primevue/inputtext'
import Textarea from 'primevue/textarea'
import Select from 'primevue/select'
import Checkbox from 'primevue/checkbox'
import Tag from 'primevue/tag'
import Message from 'primevue/message'
import {
  createRouteModel,
  deleteRouteModel,
  exportRouteModelJsonUrl,
  getRouteModel,
  listRouteModels,
  previewBuiltInTemplate,
  previewImportRouteModel,
  testRouteModelWebhook,
  updateRouteModel,
  type ImportPreviewResult,
  type RouteModelItem,
  type RouteModelStep,
  type StepCondition,
  type StepConditionRule,
  type StepTargetConfig,
  type StepTargetMode,
  type StepTargetRule,
  type StepTransition,
  type WorkflowFormField,
} from '@/api/workflow'
import { listGroups, type GroupItem } from '@/api/group'
import { listTags, type TagItem } from '@/api/tag'
import type { DocumentAclItem } from '@/api/document'
import { extractApiError } from '@/api/client'
import { useAppStore } from '@/stores/app'
import { useDirectoryStore } from '@/stores/directory'
import { useWorkflowDraftStore, type PendingWorkflowDraft } from '@/stores/workflowDraft'
import { getJobRankLabel, getOrgLevelLabel } from '@/utils/orgTree'
import AclEdit from '@/components/AclEdit.vue'
import UserTargetPicker, { type SelectedTarget } from '@/components/UserTargetPicker.vue'
import WorkflowFormBuilder from '@/components/workflow/WorkflowFormBuilder.vue'
import WorkflowDocxTemplatePanel from '@/components/workflow/WorkflowDocxTemplatePanel.vue'
import WorkflowApiGuideDialog from '@/components/workflow/WorkflowApiGuideDialog.vue'
import WorkflowVersionHistoryDialog from '@/components/workflow/WorkflowVersionHistoryDialog.vue'
import WorkflowFlowDiagram from '@/components/workflow/WorkflowFlowDiagram.vue'

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const toast = useToast()
const confirm = useConfirm()
const appStore = useAppStore()
const directory = useDirectoryStore()
const draftStore = useWorkflowDraftStore()

const modelId = computed(() => (typeof route.params.id === 'string' ? route.params.id : ''))
const isEdit = computed(() => Boolean(modelId.value))

const loading = ref(false)
const saving = ref(false)
const saveSuccess = ref(false)
const errorMsg = ref('')

const existingCategories = ref<string[]>([])
const groups = ref<GroupItem[]>([])
const tags = ref<TagItem[]>([])
const acls = ref<DocumentAclItem[]>([])

// Draft import state (Add mode only)
const draftSource = ref<PendingWorkflowDraft | null>(null)
const draftPreview = ref<ImportPreviewResult | null>(null)
const rechecking = ref(false)
const recheckOkMsg = ref(false)

// API Guide & Webhook Test UI
const apiGuideOpen = ref(false)
const versionHistoryOpen = ref(false)
const showWebhookSecret = ref(false)
const webhookTesting = ref(false)
const webhookTestResult = ref<{ status: string; http_status?: number; last_error?: string } | null>(null)

// Expanded conditional rules accordion per step index
const expandedCondSteps = reactive<Record<number, boolean>>({})

const form = reactive({
  name: '',
  category: '',
  header: '',
  footer: '',
  require_files: false,
  api_enabled: false,
  api_slug: '',
  webhook_url: '',
  webhook_secret: '',
  webhook_api_only: false,
  docx_template_id: '',
  docx_template_name: '',
  docx_append_history: true,
})

const webhookEvents = reactive({
  ROUTE_COMPLETED: true,
  ROUTE_REJECTED: true,
  ROUTE_CANCELLED: false,
  STEP_PROGRESS: false,
})

const mainFormFields = ref<WorkflowFormField[]>([])
const steps = ref<RouteModelStep[]>([])

const pageTitleHtml = computed(() =>
  DOMPurify.sanitize(
    isEdit.value
      ? t('settings.workflow.edit.edit_workflow_title', { name: form.name || '' })
      : t('settings.workflow.edit.add_workflow_title'),
  ),
)

const targetHelpHtml = computed(() => DOMPurify.sanitize(t('settings.workflow.edit.target_help')))

const stepTypeOptions = computed(() => [
  { value: 'VALIDATE' as const, label: t('settings.workflow.edit.type_validate') },
  { value: 'APPROVE' as const, label: t('settings.workflow.edit.type_approve') },
  { value: 'NOTIFY' as const, label: t('settings.workflow.edit.type_notify') },
  { value: 'ACTIVATE_DELEGATION' as const, label: t('settings.workflow.edit.type_activate_delegation') },
])

const targetModeOptions = computed(() => [
  { value: 'STATIC' as StepTargetMode, label: t('settings.workflow.edit.target_mode_static') },
  { value: 'DIRECT_MANAGER' as StepTargetMode, label: t('settings.workflow.edit.target_mode_direct_manager') },
  { value: 'ORG_MANAGER' as StepTargetMode, label: t('settings.workflow.edit.target_mode_org_manager') },
  { value: 'RANK_MANAGER' as StepTargetMode, label: t('settings.workflow.edit.target_mode_rank_manager') },
  { value: 'GROUP_MANAGER' as StepTargetMode, label: t('settings.workflow.edit.target_mode_group_manager') },
  { value: 'FORM_USER' as StepTargetMode, label: t('settings.workflow.edit.target_mode_form_user') },
  { value: 'FORM_TARGETS' as StepTargetMode, label: t('settings.workflow.edit.target_mode_form_targets') },
])

const ruleTargetModeOptions = computed(() =>
  targetModeOptions.value.filter((o) => o.value !== 'FORM_TARGETS'),
)

const orgLevelOptions = computed(() =>
  [1, 2, 3, 4].map((lvl) => ({
    value: lvl,
    label: `L${lvl} — ${getOrgLevelLabel(lvl, appStore.info, t)}`,
  })),
)

const rankOptions = computed(() =>
  [1, 2, 3, 4, 5, 6, 7, 8, 9, 10].map((r) => ({
    value: r,
    label: `${r} — ${getJobRankLabel(r, appStore.info, t)}`,
  })),
)

const groupOptions = computed(() =>
  groups.value
    .filter((g) => g.name !== 'common')
    .map((g) => {
      const disp = directory.formatGroupDisplay(g.name, g.display_names)
      return {
        value: g.name,
        label: disp !== g.name ? `${disp} (${g.name})` : g.name,
      }
    }),
)

const tagOptions = computed(() =>
  tags.value.map((tg) => ({
    value: tg.id,
    label: tg.name,
  })),
)

const conditionOperators = computed(() =>
  (
    [
      'EQ',
      'NEQ',
      'GT',
      'GTE',
      'LT',
      'LTE',
      'CONTAINS',
      'NOT_CONTAINS',
      'IS_EMPTY',
      'IS_NOT_EMPTY',
    ] as const
  ).map((op) => ({
    value: op,
    label: t(`settings.workflow.edit.cond_op_${op}`),
  })),
)

const multiModeOptions = computed(() => [
  { value: 'PARALLEL' as const, label: t('settings.workflow.edit.multi_mode_parallel') },
  { value: 'SEQUENTIAL' as const, label: t('settings.workflow.edit.multi_mode_sequential') },
])

const parallelModeOptions = computed(() => [
  { value: 'ALL' as const, label: t('settings.workflow.edit.parallel_mode_all') },
  { value: 'ANY' as const, label: t('settings.workflow.edit.parallel_mode_any') },
])

const groupExpandModeOptions = computed(() => [
  { value: 'GROUP_MANAGER' as const, label: t('settings.workflow.edit.group_expand_manager') },
  { value: 'GROUP' as const, label: t('settings.workflow.edit.group_expand_group') },
])

const actionTypeOptions = computed(() => [
  { value: 'ADD_TAG' as const, label: t('action_type.ADD_TAG') },
  { value: 'REMOVE_TAG' as const, label: t('action_type.REMOVE_TAG') },
])

function defaultTransitionsForType(
  type: 'VALIDATE' | 'APPROVE' | 'NOTIFY' | 'ACTIVATE_DELEGATION',
): StepTransition[] {
  if (type === 'APPROVE') {
    return [
      { name: 'APPROVED', actions: [] },
      { name: 'REJECTED', actions: [] },
    ]
  }
  if (type === 'NOTIFY') {
    return [{ name: 'NOTIFIED', actions: [] }]
  }
  if (type === 'ACTIVATE_DELEGATION') {
    return [{ name: 'ACTIVATED', actions: [] }]
  }
  return [{ name: 'VALIDATED', actions: [] }]
}

function hydrateTarget(
  raw?: StepTargetConfig | null,
  parentStep?: Partial<RouteModelStep>,
): StepTargetConfig {
  const t0 = raw && typeof raw === 'object' ? { ...raw } : {}
  const rawType = String(t0.type || 'USER')
  const rawName = String(t0.name || '')
  let mode: StepTargetMode = 'STATIC'
  let orgLevel = 2
  let minRank = 5
  let groupName = ''
  let fieldKey = ''

  if (rawType === 'DIRECT_MANAGER') {
    mode = 'DIRECT_MANAGER'
  } else if (rawType === 'DEPARTMENT_MANAGER') {
    mode = 'ORG_MANAGER'
    orgLevel = 2
  } else if (rawType === 'ORG_MANAGER') {
    mode = 'ORG_MANAGER'
    const n = Number.parseInt(rawName, 10)
    orgLevel = n >= 1 && n <= 4 ? n : 2
  } else if (rawType === 'RANK_MANAGER') {
    mode = 'RANK_MANAGER'
    const n = Number.parseInt(rawName, 10)
    minRank = n >= 1 && n <= 10 ? n : 5
  } else if (rawType === 'GROUP_MANAGER') {
    mode = 'GROUP_MANAGER'
    groupName = rawName
  } else if (rawType === 'FORM_USER') {
    mode = 'FORM_USER'
    fieldKey = rawName
  } else if (rawType === 'FORM_TARGETS') {
    mode = 'FORM_TARGETS'
    fieldKey = rawName
  } else {
    mode = 'STATIC'
  }

  return {
    mode,
    type: rawType === 'GROUP' ? 'GROUP' : 'USER',
    name: mode === 'STATIC' ? rawName : '',
    org_level: orgLevel,
    min_rank: minRank,
    group_name: groupName,
    field_key: fieldKey,
    multi_mode: parentStep?.multi_mode || t0.multi_mode || 'PARALLEL',
    parallel_mode: parentStep?.parallel_mode || t0.parallel_mode || 'ALL',
    group_expand_mode: parentStep?.group_expand_mode || t0.group_expand_mode || 'GROUP_MANAGER',
  }
}

function hydrateStep(raw: Partial<RouteModelStep>): RouteModelStep {
  const stepType: 'VALIDATE' | 'APPROVE' | 'NOTIFY' | 'ACTIVATE_DELEGATION' =
    raw.type === 'APPROVE'
      ? 'APPROVE'
      : raw.type === 'NOTIFY'
        ? 'NOTIFY'
        : raw.type === 'ACTIVATE_DELEGATION'
          ? 'ACTIVATE_DELEGATION'
          : 'VALIDATE'
  const transitions =
    Array.isArray(raw.transitions) && raw.transitions.length > 0
      ? raw.transitions.map((tr) => ({
          name: tr.name,
          actions: Array.isArray(tr.actions) ? tr.actions.map((a) => ({ ...a })) : [],
        }))
      : defaultTransitionsForType(stepType)
  const rawCond = raw.step_condition
  return {
    type: stepType,
    name: raw.name || '',
    target: hydrateTarget(raw.target, raw),
    allow_upload: stepType === 'ACTIVATE_DELEGATION' ? false : Boolean(raw.allow_upload || raw.require_upload),
    require_upload: stepType === 'ACTIVATE_DELEGATION' ? false : Boolean(raw.require_upload),
    skip_if_same_as_previous: stepType === 'ACTIVATE_DELEGATION' ? false : Boolean(raw.skip_if_same_as_previous),
    skip_if_unassigned: stepType === 'ACTIVATE_DELEGATION' ? false : Boolean(raw.skip_if_unassigned),
    allow_reject:
      stepType === 'ACTIVATE_DELEGATION'
        ? false
        : raw.allow_reject !== undefined
          ? Boolean(raw.allow_reject)
          : stepType === 'APPROVE',
    allow_reassign: stepType === 'ACTIVATE_DELEGATION' ? false : Boolean(raw.allow_reassign),
    step_condition: rawCond
      ? {
          logic: rawCond.logic === 'OR' ? 'OR' : 'AND',
          clauses: Array.isArray(rawCond.clauses)
            ? rawCond.clauses.map((r) => ({ ...r }))
            : [],
        }
      : null,
    target_rules:
      stepType === 'ACTIVATE_DELEGATION'
        ? []
        : Array.isArray(raw.target_rules)
          ? raw.target_rules.map((tr) => ({
              condition: {
                logic: tr.condition?.logic === 'OR' ? 'OR' : 'AND',
                clauses: Array.isArray(tr.condition?.clauses)
                  ? tr.condition.clauses.map((r) => ({ ...r }))
                  : [],
              },
              target: hydrateTarget(tr.target),
            }))
          : [],
    form_fields:
      stepType === 'ACTIVATE_DELEGATION'
        ? []
        : Array.isArray(raw.form_fields)
          ? JSON.parse(JSON.stringify(raw.form_fields))
          : [],
    delegation_config: {
      date_range_field: raw.delegation_config?.date_range_field || '',
      delegate_user_field: raw.delegation_config?.delegate_user_field || '',
    },
    transitions,
  }
}

function createEmptyStep(): RouteModelStep {
  return hydrateStep({
    type: 'VALIDATE',
    name: '',
    target: { mode: 'STATIC', type: 'USER', name: '' },
    allow_reject: false,
  })
}

function addStep() {
  steps.value.push(createEmptyStep())
}

function removeStep(idx: number) {
  steps.value.splice(idx, 1)
}

function moveStep(idx: number, delta: number) {
  const target = idx + delta
  if (target < 0 || target >= steps.value.length) return
  const [item] = steps.value.splice(idx, 1)
  steps.value.splice(target, 0, item)
}

function onStepTypeChange(
  step: RouteModelStep,
  newType: 'VALIDATE' | 'APPROVE' | 'NOTIFY' | 'ACTIVATE_DELEGATION',
  stepIdx: number,
) {
  step.type = newType
  step.transitions = defaultTransitionsForType(newType)
  if (newType === 'APPROVE') {
    step.allow_reject = true
  } else if (newType === 'NOTIFY') {
    step.allow_reject = false
    step.allow_upload = false
    step.require_upload = false
    step.form_fields = []
  } else if (newType === 'ACTIVATE_DELEGATION') {
    step.allow_reject = false
    step.allow_upload = false
    step.require_upload = false
    step.allow_reassign = false
    step.skip_if_same_as_previous = false
    step.skip_if_unassigned = false
    step.form_fields = []
    step.target_rules = []
    if (!step.delegation_config) {
      step.delegation_config = { date_range_field: '', delegate_user_field: '' }
    }
    if (!step.delegation_config.date_range_field) {
      const dateFields = getAvailableDateRangeFields(stepIdx)
      if (dateFields.length > 0) {
        step.delegation_config.date_range_field = dateFields[0].key
      }
    }
    if (!step.name.trim()) {
      step.name = t('settings.workflow.edit.type_activate_delegation')
    }
  } else {
    step.allow_reject = false
  }
}

function onAllowUploadChange(step: RouteModelStep, val: boolean) {
  step.allow_upload = val
  if (!val) step.require_upload = false
}

function onRequireUploadChange(step: RouteModelStep, val: boolean) {
  step.require_upload = val
  if (val) step.allow_upload = true
}

function getStaticTargetModel(target: StepTargetConfig): SelectedTarget | null {
  if (!target.name) return null
  const tType: 'USER' | 'GROUP' = target.type === 'GROUP' ? 'GROUP' : 'USER'
  const disp =
    tType === 'GROUP'
      ? directory.formatGroupDisplay(target.name)
      : directory.formatUserDisplay(target.name)
  return {
    type: tType,
    name: target.name,
    label: disp !== target.name ? `${disp} (${target.name})` : target.name,
  }
}

function setStaticTargetModel(target: StepTargetConfig, sel: SelectedTarget | null) {
  if (sel) {
    if (target.type === sel.type && target.name === sel.name) return
    target.type = sel.type
    target.name = sel.name
  } else if (target.name) {
    target.name = ''
  }
}

// Available dynamic fields for a given step index
function getAvailableFormUserFields(stepIdx: number): WorkflowFormField[] {
  const out: WorkflowFormField[] = []
  for (const f of mainFormFields.value) {
    if (f.type === 'USER_PICKER' && f.key) out.push(f)
  }
  for (let i = 0; i < stepIdx; i++) {
    for (const f of steps.value[i]?.form_fields || []) {
      if (f.type === 'USER_PICKER' && f.key) out.push(f)
    }
  }
  return out
}

function getAvailableDateRangeFields(stepIdx: number): WorkflowFormField[] {
  const out: WorkflowFormField[] = []
  const seen = new Set<string>()
  const pushIfRange = (f: WorkflowFormField) => {
    if ((f.type === 'DATE_RANGE' || f.type === 'DATETIME_RANGE') && f.key && !seen.has(f.key)) {
      seen.add(f.key)
      out.push(f)
    }
  }
  for (const f of mainFormFields.value) pushIfRange(f)
  for (let i = 0; i < stepIdx; i++) {
    for (const f of steps.value[i]?.form_fields || []) pushIfRange(f)
  }
  return out
}

function getDelegateUserFieldOptions(stepIdx: number): Array<{ key: string; label: string }> {
  const opts: Array<{ key: string; label: string }> = [
    { key: '', label: t('settings.workflow.edit.delegation_user_all') },
  ]
  const seen = new Set<string>()
  for (const f of getAvailableFormUserFields(stepIdx)) {
    if (!seen.has(f.key)) {
      seen.add(f.key)
      opts.push({ key: f.key, label: `${f.label || f.key} (${f.key})` })
    }
  }
  return opts
}

function hasPriorSigningStep(stepIdx: number): boolean {
  for (let i = 0; i < stepIdx; i++) {
    const st = steps.value[i]?.type
    if (st === 'APPROVE' || st === 'VALIDATE') return true
  }
  return false
}

function getAvailableFormTargetFields(stepIdx: number): WorkflowFormField[] {
  const out: WorkflowFormField[] = []
  for (const f of mainFormFields.value) {
    if (f.type === 'TARGET_PICKER' && f.key) out.push(f)
  }
  for (let i = 0; i < stepIdx; i++) {
    for (const f of steps.value[i]?.form_fields || []) {
      if (f.type === 'TARGET_PICKER' && f.key) out.push(f)
    }
  }
  return out
}

function getAvailableConditionFields(stepIdx: number): Array<{ value: string; label: string }> {
  const out: Array<{ value: string; label: string }> = []
  const seen = new Set<string>()
  const pushField = (f: WorkflowFormField, prefix = '') => {
    if (!f.key || f.type === 'GRID' || f.type === 'TARGET_PICKER' || seen.has(f.key)) return
    seen.add(f.key)
    out.push({ value: f.key, label: `${prefix}${f.label || f.key} (${f.key})` })
  }
  for (const f of mainFormFields.value) pushField(f)
  for (let i = 0; i < stepIdx; i++) {
    for (const f of steps.value[i]?.form_fields || []) {
      pushField(f, `#${i + 1} `)
    }
  }
  return out
}

// Step condition & target_rules mutations
function addStepConditionClause(step: RouteModelStep, stepIdx: number) {
  const avail = getAvailableConditionFields(stepIdx)
  if (!step.step_condition) {
    step.step_condition = { logic: 'AND', clauses: [] }
  }
  step.step_condition.clauses.push({
    field: avail[0]?.value || '',
    operator: 'EQ',
    value: '',
  })
}

function removeStepConditionClause(step: RouteModelStep, clauseIdx: number) {
  if (!step.step_condition) return
  step.step_condition.clauses.splice(clauseIdx, 1)
  if (step.step_condition.clauses.length === 0) {
    step.step_condition = null
  }
}

function addTargetRule(step: RouteModelStep, stepIdx: number) {
  const avail = getAvailableConditionFields(stepIdx)
  if (!Array.isArray(step.target_rules)) step.target_rules = []
  step.target_rules.push({
    condition: {
      logic: 'AND',
      clauses: [{ field: avail[0]?.value || '', operator: 'EQ', value: '' }],
    },
    target: hydrateTarget({ type: 'USER', name: '' }),
  })
}

function removeTargetRule(step: RouteModelStep, ruleIdx: number) {
  step.target_rules?.splice(ruleIdx, 1)
}

function addTargetRuleClause(rule: StepTargetRule, stepIdx: number) {
  const avail = getAvailableConditionFields(stepIdx)
  rule.condition.clauses.push({
    field: avail[0]?.value || '',
    operator: 'EQ',
    value: '',
  })
}

function removeTargetRuleClause(rule: StepTargetRule, clauseIdx: number) {
  if (rule.condition.clauses.length <= 1) return
  rule.condition.clauses.splice(clauseIdx, 1)
}

function needsConditionValue(op: StepConditionRule['operator']): boolean {
  return op !== 'IS_EMPTY' && op !== 'IS_NOT_EMPTY'
}

// Transition actions
function addTransitionAction(tr: StepTransition) {
  tr.actions.push({ type: 'ADD_TAG', tag: tags.value[0]?.id || '' })
}

function removeTransitionAction(tr: StepTransition, aIdx: number) {
  tr.actions.splice(aIdx, 1)
}

// Missing targets detection for draft banner
function isStepMissingTarget(stepIdx: number): boolean {
  const list = draftPreview.value?.missing_targets || []
  return list.some((m) => m.step_index === stepIdx)
}

function applyModelData(m: Partial<RouteModelItem>) {
  form.name = m.name || ''
  form.category = m.category || ''
  form.header = m.header || ''
  form.footer = m.footer || ''
  form.require_files = Boolean(m.require_files)
  form.api_enabled = Boolean(m.api_enabled)
  form.api_slug = m.api_slug || ''
  form.webhook_url = m.webhook_url || ''
  form.webhook_secret = m.webhook_secret || ''
  form.webhook_api_only = Boolean(m.webhook_api_only)
  form.docx_template_id = m.docx_template_id || ''
  form.docx_template_name = m.docx_template_name || ''
  form.docx_append_history = m.docx_append_history !== false

  const evList: string[] = Array.isArray(m.webhook_events)
    ? m.webhook_events
    : typeof m.webhook_events === 'string'
      ? m.webhook_events
          .split(',')
          .map((s) => s.trim())
          .filter(Boolean)
      : ['ROUTE_COMPLETED', 'ROUTE_REJECTED']

  webhookEvents.ROUTE_COMPLETED = evList.includes('ROUTE_COMPLETED')
  webhookEvents.ROUTE_REJECTED = evList.includes('ROUTE_REJECTED')
  webhookEvents.ROUTE_CANCELLED = evList.includes('ROUTE_CANCELLED')
  webhookEvents.STEP_PROGRESS = evList.includes('STEP_PROGRESS')

  mainFormFields.value = Array.isArray(m.form_fields)
    ? JSON.parse(JSON.stringify(m.form_fields))
    : []

  let rawSteps: RouteModelStep[] = []
  if (typeof m.steps === 'string') {
    try {
      const parsed = JSON.parse(m.steps)
      if (Array.isArray(parsed)) rawSteps = parsed
    } catch {
      rawSteps = []
    }
  } else if (Array.isArray(m.steps)) {
    rawSteps = m.steps
  }
  steps.value = rawSteps.length > 0 ? rawSteps.map(hydrateStep) : [createEmptyStep()]
  acls.value = Array.isArray(m.acls) ? m.acls : []
}

async function recheckImportDraft() {
  if (!draftSource.value || rechecking.value) return
  rechecking.value = true
  recheckOkMsg.value = false
  try {
    await directory.ensureLoaded(true)
    groups.value = await listGroups(1, true)
    let preview: ImportPreviewResult
    if (draftSource.value.source === 'builtin' && draftSource.value.builtinFolder) {
      preview = await previewBuiltInTemplate(
        draftSource.value.builtinFolder,
        draftSource.value.builtinLocale || 'zh_TW',
      )
    } else if (draftSource.value.rawJson) {
      preview = await previewImportRouteModel(draftSource.value.rawJson)
    } else {
      return
    }
    draftPreview.value = preview
    if (!preview.missing_targets || preview.missing_targets.length === 0) {
      recheckOkMsg.value = true
    }
  } catch (err) {
    errorMsg.value = extractApiError(err).message
  } finally {
    rechecking.value = false
  }
}

function generateWebhookSecret() {
  const bytes = new Uint8Array(16)
  crypto.getRandomValues(bytes)
  form.webhook_secret = Array.from(bytes)
    .map((b) => b.toString(16).padStart(2, '0'))
    .join('')
  showWebhookSecret.value = true
}

async function runTestWebhook() {
  if (!isEdit.value || !form.webhook_url.trim() || webhookTesting.value) return
  webhookTesting.value = true
  webhookTestResult.value = null
  try {
    webhookTestResult.value = await testRouteModelWebhook(
      modelId.value,
      form.webhook_url.trim(),
      form.webhook_secret.trim(),
    )
  } catch (err) {
    webhookTestResult.value = {
      status: 'FAILED',
      last_error: extractApiError(err).message,
    }
  } finally {
    webhookTesting.value = false
  }
}

function serializeTarget(target: StepTargetConfig): { type: string; name: string } {
  const mode = target.mode || 'STATIC'
  if (mode === 'STATIC') {
    return {
      type: target.type === 'GROUP' ? 'GROUP' : 'USER',
      name: (target.name || '').trim(),
    }
  }
  if (mode === 'DIRECT_MANAGER') {
    return { type: 'DIRECT_MANAGER', name: 'DIRECT_MANAGER' }
  }
  if (mode === 'ORG_MANAGER' || mode === 'DEPARTMENT_MANAGER') {
    return { type: 'ORG_MANAGER', name: String(target.org_level || 2) }
  }
  if (mode === 'RANK_MANAGER') {
    return { type: 'RANK_MANAGER', name: String(target.min_rank || 5) }
  }
  if (mode === 'GROUP_MANAGER') {
    return { type: 'GROUP_MANAGER', name: (target.group_name || '').trim() }
  }
  if (mode === 'FORM_USER') {
    return { type: 'FORM_USER', name: (target.field_key || '').trim() }
  }
  if (mode === 'FORM_TARGETS') {
    return { type: 'FORM_TARGETS', name: (target.field_key || '').trim() }
  }
  return { type: 'USER', name: '' }
}

function serializeCondition(cond: StepCondition | null | undefined): StepCondition | undefined {
  if (!cond || !Array.isArray(cond.clauses) || cond.clauses.length === 0) return undefined
  const clauses = cond.clauses
    .filter((r) => Boolean(r.field))
    .map((r) => ({
      field: r.field,
      operator: r.operator,
      ...(needsConditionValue(r.operator) ? { value: r.value ?? '' } : {}),
    }))
  if (clauses.length === 0) return undefined
  return { logic: cond.logic === 'OR' ? 'OR' : 'AND', clauses }
}

function cleanFormFields(fields: WorkflowFormField[]): WorkflowFormField[] {
  return (fields || [])
    .filter((f) => Boolean(f.label && f.label.trim()))
    .map((f) => {
      const out: WorkflowFormField = {
        key: (f.key || '').trim(),
        label: f.label.trim(),
        type: f.type,
        required: Boolean(f.required),
      }
      if (f.placeholder?.trim()) out.placeholder = f.placeholder.trim()
      if (f.type === 'NUMBER') {
        if (f.unit?.trim()) out.unit = f.unit.trim()
        if (f.min !== undefined && f.min !== null) out.min = Number(f.min)
        if (f.max !== undefined && f.max !== null) out.max = Number(f.max)
      }
      if (f.type === 'SELECT' || f.type === 'CHECKBOX_GROUP') {
        out.options = (f.options || []).map((s) => s.trim()).filter(Boolean)
      }
      if (f.type === 'GRID') {
        out.max_rows = f.max_rows || 200
        out.columns = (f.columns || [])
          .filter((c) => Boolean(c.label && c.label.trim()))
          .map((c) => ({
            key: (c.key || '').trim(),
            label: c.label.trim(),
            type: c.type,
            required: Boolean(c.required),
            ...(c.type === 'SELECT' ? { options: (c.options || []).filter(Boolean) } : {}),
            ...(c.type === 'NUMBER'
              ? {
                  ...(c.unit?.trim() ? { unit: c.unit.trim() } : {}),
                  ...(c.min !== undefined && c.min !== null ? { min: Number(c.min) } : {}),
                  ...(c.max !== undefined && c.max !== null ? { max: Number(c.max) } : {}),
                }
              : {}),
          }))
      }
      if (f.show_in_summary && f.type !== 'GRID') out.show_in_summary = true
      if (Array.isArray(f.editable_by) && f.editable_by.length > 0) out.editable_by = f.editable_by
      if (Array.isArray(f.visible_to) && f.visible_to.length > 0) out.visible_to = f.visible_to
      return out
    })
}

const canSave = computed(() => {
  if (!form.name.trim() || steps.value.length === 0) return false
  for (let idx = 0; idx < steps.value.length; idx++) {
    const s = steps.value[idx]
    if (!s.name.trim()) return false
    if (s.type === 'ACTIVATE_DELEGATION') {
      if (!hasPriorSigningStep(idx)) return false
      if (!s.delegation_config?.date_range_field?.trim()) return false
      continue
    }
    const mode = s.target.mode || 'STATIC'
    if (mode === 'STATIC' && !s.target.name) return false
    if (mode === 'GROUP_MANAGER' && !s.target.group_name) return false
    if ((mode === 'FORM_USER' || mode === 'FORM_TARGETS') && !s.target.field_key) return false
  }
  return true
})

async function handleSave() {
  if (!canSave.value || saving.value) return
  saving.value = true
  saveSuccess.value = false
  errorMsg.value = ''

  try {
    const serializedSteps = steps.value.map((s, idx) => {
      const cond = serializeCondition(s.step_condition)

      if (s.type === 'ACTIVATE_DELEGATION') {
        const delCfg: Record<string, string> = {
          date_range_field: (s.delegation_config?.date_range_field || '').trim(),
        }
        const optUserField = (s.delegation_config?.delegate_user_field || '').trim()
        if (optUserField) {
          delCfg.delegate_user_field = optUserField
        }
        const delStepObj: Record<string, unknown> = {
          type: 'ACTIVATE_DELEGATION',
          name: s.name.trim(),
          target: { type: 'INITIATOR', name: 'INITIATOR' },
          delegation_config: delCfg,
          allow_upload: false,
          require_upload: false,
          skip_if_same_as_previous: false,
          skip_if_unassigned: false,
          allow_reject: false,
          allow_reassign: false,
          transitions: (s.transitions || defaultTransitionsForType('ACTIVATE_DELEGATION')).map((tr) => ({
            name: tr.name,
            actions: (tr.actions || []).map((a) =>
              a.type === 'PROCESS_FILES' ? { type: a.type } : { type: a.type, tag: a.tag || '' },
            ),
          })),
        }
        if (cond) delStepObj.step_condition = cond
        return delStepObj
      }

      const targetRules = (s.target_rules || [])
        .map((tr) => {
          const c = serializeCondition(tr.condition)
          if (!c) return null
          return { condition: c, target: serializeTarget(tr.target) }
        })
        .filter(Boolean)

      const stepObj: Record<string, unknown> = {
        type: s.type,
        name: s.name.trim(),
        target: serializeTarget(s.target),
        allow_upload: Boolean(s.allow_upload),
        require_upload: Boolean(s.require_upload),
        skip_if_same_as_previous: idx > 0 ? Boolean(s.skip_if_same_as_previous) : false,
        skip_if_unassigned: (s.target.mode || 'STATIC') !== 'STATIC' ? Boolean(s.skip_if_unassigned) : false,
        allow_reject: s.type === 'APPROVE' ? Boolean(s.allow_reject) : false,
        allow_reassign: Boolean(s.allow_reassign),
        transitions: (s.transitions || defaultTransitionsForType(s.type)).map((tr) => ({
          name: tr.name,
          actions: (tr.actions || []).map((a) =>
            a.type === 'PROCESS_FILES' ? { type: a.type } : { type: a.type, tag: a.tag || '' },
          ),
        })),
      }
      if (s.target.mode === 'FORM_TARGETS') {
        stepObj.multi_mode = s.target.multi_mode || 'PARALLEL'
        stepObj.parallel_mode = s.target.parallel_mode || 'ALL'
        stepObj.group_expand_mode = s.target.group_expand_mode || 'GROUP_MANAGER'
      }
      if (cond) stepObj.step_condition = cond
      if (targetRules.length > 0) stepObj.target_rules = targetRules
      const sf = cleanFormFields(s.form_fields || [])
      if (sf.length > 0) stepObj.form_fields = sf
      return stepObj
    })

    const selectedEvents: string[] = []
    if (webhookEvents.ROUTE_COMPLETED) selectedEvents.push('ROUTE_COMPLETED')
    if (webhookEvents.ROUTE_REJECTED) selectedEvents.push('ROUTE_REJECTED')
    if (webhookEvents.ROUTE_CANCELLED) selectedEvents.push('ROUTE_CANCELLED')
    if (webhookEvents.STEP_PROGRESS) selectedEvents.push('STEP_PROGRESS')

    const payload = {
      name: form.name.trim(),
      category: form.category.trim(),
      header: form.header.trim(),
      footer: form.footer.trim(),
      steps: JSON.stringify(serializedSteps),
      form_fields: JSON.stringify(cleanFormFields(mainFormFields.value)),
      require_files: form.require_files,
      api_enabled: form.api_enabled,
      api_slug: form.api_slug.trim(),
      webhook_url: form.webhook_url.trim(),
      webhook_secret: form.webhook_secret.trim(),
      webhook_events: selectedEvents.join(','),
      webhook_api_only: form.webhook_api_only,
      docx_append_history: form.docx_append_history,
      builtin_docx_folder: !isEdit.value ? draftPreview.value?.builtin_docx_folder : undefined,
      builtin_docx_locale: !isEdit.value ? draftPreview.value?.builtin_docx_locale : undefined,
    }

    if (isEdit.value) {
      await updateRouteModel(modelId.value, payload)
      saveSuccess.value = true
      toast.add({
        severity: 'success',
        summary: t('save'),
        detail: t('settings.workflow.edit.saved'),
        life: 3000,
      })
    } else {
      const created = await createRouteModel(payload)
      toast.add({
        severity: 'success',
        summary: t('save'),
        detail: t('settings.workflow.edit.saved'),
        life: 3000,
      })
      if (created?.id) {
        await router.replace({ name: 'workflow-manage-edit', params: { id: created.id } })
      } else {
        await router.push({ name: 'workflow-manage' })
      }
    }
  } catch (err) {
    errorMsg.value = extractApiError(err).message
    toast.add({
      severity: 'error',
      summary: t('save'),
      detail: errorMsg.value,
      life: 5000,
    })
  } finally {
    saving.value = false
  }
}

function confirmDelete() {
  if (!isEdit.value) return
  confirm.require({
    header: t('settings.workflow.edit.delete_workflow_title'),
    message: t('settings.workflow.edit.delete_workflow_message'),
    icon: 'pi pi-exclamation-triangle',
    acceptLabel: t('delete'),
    rejectLabel: t('cancel'),
    acceptClass: 'p-button-danger',
    accept: async () => {
      try {
        await deleteRouteModel(modelId.value)
        await router.push({ name: 'workflow-manage' })
      } catch (err) {
        errorMsg.value = extractApiError(err).message
      }
    },
  })
}

async function initPage() {
  loading.value = true
  errorMsg.value = ''
  saveSuccess.value = false
  webhookTestResult.value = null
  draftSource.value = null
  draftPreview.value = null
  recheckOkMsg.value = false

  try {
    const [, allModels, allGroups, allTags] = await Promise.all([
      directory.ensureLoaded(),
      listRouteModels().catch(() => [] as RouteModelItem[]),
      listGroups(1, true).catch(() => [] as GroupItem[]),
      listTags().catch(() => [] as TagItem[]),
    ])
    groups.value = allGroups
    tags.value = allTags
    existingCategories.value = Array.from(
      new Set(allModels.map((m) => (m.category || '').trim()).filter(Boolean)),
    ).sort()

    if (isEdit.value) {
      const detail = await getRouteModel(modelId.value)
      applyModelData(detail)
    } else {
      const pending = draftStore.consumeDraft()
      if (pending?.preview?.workflow) {
        draftSource.value = pending
        draftPreview.value = pending.preview
        const wf = { ...pending.preview.workflow }
        if (pending.preview.name_conflict && pending.preview.suggested_name) {
          wf.name = pending.preview.suggested_name
        }
        applyModelData(wf)
      } else {
        applyModelData({ name: '', steps: [createEmptyStep()] })
      }
    }
  } catch (err) {
    errorMsg.value = extractApiError(err).message
  } finally {
    loading.value = false
  }
}

watch(modelId, () => {
  void initPage()
})

onMounted(() => {
  void initPage()
})
</script>

<template>
  <div class="wf-edit-page" data-testid="wf-manage-edit-view">
    <div class="wf-edit-head">
      <div class="wf-edit-head-left">
        <Button
          type="button"
          icon="pi pi-arrow-left"
          severity="secondary"
          outlined
          size="small"
          @click="router.push({ name: 'workflow-manage' })"
        />
        <h3 class="wf-edit-title" v-html="pageTitleHtml" />
      </div>
      <div class="wf-edit-head-right">
        <Button
          type="button"
          :label="isEdit ? t('save') : t('add')"
          :icon="isEdit ? 'pi pi-save' : 'pi pi-plus'"
          size="small"
          :loading="saving"
          :disabled="!canSave"
          @click="handleSave"
        />
        <Button
          v-if="isEdit"
          type="button"
          :label="t('settings.workflow.api_guide_btn')"
          icon="pi pi-code"
          severity="info"
          outlined
          size="small"
          @click="apiGuideOpen = true"
        />
        <Button
          v-if="isEdit"
          type="button"
          :label="t('workflow.version_history_btn')"
          icon="pi pi-history"
          severity="secondary"
          outlined
          size="small"
          data-testid="wf-version-history-btn"
          @click="versionHistoryOpen = true"
        />
        <a
          v-if="isEdit"
          :href="exportRouteModelJsonUrl(modelId)"
          target="_blank"
          rel="noopener"
          style="text-decoration: none;"
        >
          <Button
            type="button"
            :label="t('settings.workflow.export_json')"
            icon="pi pi-download"
            severity="secondary"
            outlined
            size="small"
          />
        </a>
        <Button
          v-if="isEdit"
          type="button"
          :label="t('delete')"
          icon="pi pi-trash"
          severity="danger"
          outlined
          size="small"
          @click="confirmDelete"
        />
      </div>
    </div>

    <div v-if="loading" class="wf-state-box">
      <i class="pi pi-spin pi-spinner" /> {{ t('loading') }}
    </div>

    <div v-else class="wf-edit-stack">
      <Message v-if="errorMsg" severity="error" closable @close="errorMsg = ''">
        {{ errorMsg }}
      </Message>

      <!-- Draft Import / Built-in Template Banner -->
      <div v-if="draftPreview" class="wf-draft-banner" data-testid="wf-draft-banner">
        <div class="wf-draft-head">
          <strong><i class="pi pi-file-import" /> {{ t('settings.workflow.import_draft_title') }}</strong>
          <Button
            type="button"
            :label="t('settings.workflow.import_recheck_btn')"
            icon="pi pi-refresh"
            severity="secondary"
            outlined
            size="small"
            :loading="rechecking"
            @click="recheckImportDraft"
          />
        </div>
        <p class="wf-muted-sm" style="margin: 4px 0;">{{ t('settings.workflow.import_draft_ready') }}</p>
        <Message v-if="recheckOkMsg" severity="success" :closable="false">
          {{ t('settings.workflow.import_recheck_ok') }}
        </Message>
        <div v-if="draftPreview.schema_version_mismatch || draftPreview.name_conflict || draftPreview.api_slug_conflict" class="wf-draft-warnings">
          <div v-if="draftPreview.schema_version_mismatch" class="wf-warn-line" data-testid="wf-schema-warning">
            <i class="pi pi-exclamation-triangle" />
            <span v-if="draftPreview.imported_schema_version">
              {{ t('settings.workflow.import_schema_mismatch', {
                imported: draftPreview.imported_schema_version,
                current: draftPreview.current_schema_version || '4.0',
              }) }}
            </span>
            <span v-else>
              {{ t('settings.workflow.import_schema_missing', {
                current: draftPreview.current_schema_version || '4.0',
              }) }}
            </span>
          </div>
          <ul
            v-if="draftPreview.schema_warnings && draftPreview.schema_warnings.some((w) => w.code === 'MISSING_FIELD' || w.code === 'UNKNOWN_FIELD')"
            style="margin: 4px 0 6px 1.5rem; padding: 0; font-size: 0.85rem;"
          >
            <li
              v-for="(w, wIdx) in draftPreview.schema_warnings.filter((x) => x.code === 'MISSING_FIELD' || x.code === 'UNKNOWN_FIELD')"
              :key="wIdx"
            >
              <span v-if="w.code === 'MISSING_FIELD'">
                {{ t('settings.workflow.import_schema_missing_field', { field: w.field || '' }) }}
              </span>
              <span v-else>
                {{ t('settings.workflow.import_schema_unknown_field', { field: w.field || '' }) }}
              </span>
            </li>
          </ul>
          <div v-if="draftPreview.name_conflict" class="wf-warn-line">
            <i class="pi pi-exclamation-triangle" /> {{ t('settings.workflow.import_name_conflict') }}
          </div>
          <div v-if="draftPreview.api_slug_conflict" class="wf-warn-line">
            <i class="pi pi-exclamation-triangle" />
            {{ t('settings.workflow.import_slug_conflict', { slug: draftPreview.original_api_slug || '' }) }}
          </div>
        </div>
        <div v-if="draftPreview.missing_targets && draftPreview.missing_targets.length > 0" class="wf-missing-box">
          <div class="wf-missing-title">
            <i class="pi pi-exclamation-circle" />
            {{ t('settings.workflow.import_missing_title', { count: draftPreview.missing_targets.length }) }}
          </div>
          <p class="wf-muted-sm" style="margin: 4px 0 8px;">{{ t('settings.workflow.import_missing_desc') }}</p>
          <ul class="wf-missing-list">
            <li v-for="(mt, mIdx) in draftPreview.missing_targets" :key="mIdx">
              <Tag
                :value="mt.type === 'GROUP' ? t('settings.workflow.import_type_group') : t('settings.workflow.import_type_user')"
                severity="danger"
              />
              <strong>{{ mt.name }}</strong>
              <span v-if="mt.step_name" class="wf-muted-sm"> ({{ mt.step_name }})</span>
            </li>
          </ul>
          <div class="wf-missing-links">
            <a href="#/settings/user/add" target="_blank" rel="noopener">
              <Button :label="t('settings.workflow.import_create_user_tab')" icon="pi pi-user-plus" size="small" severity="secondary" outlined />
            </a>
            <a href="#/settings/group/add" target="_blank" rel="noopener">
              <Button :label="t('settings.workflow.import_create_group_tab')" icon="pi pi-users" size="small" severity="secondary" outlined />
            </a>
          </div>
        </div>
      </div>

      <!-- 1. Basic Metadata Card -->
      <div class="wf-card">
        <div class="wf-form-grid">
          <div class="wf-field">
            <label>{{ t('settings.workflow.edit.name') }} <span class="wf-req">*</span></label>
            <InputText
              v-model="form.name"
              maxlength="50"
              :placeholder="t('settings.workflow.edit.name')"
              data-testid="wf-edit-name"
            />
          </div>
          <div class="wf-field">
            <label>{{ t('settings.workflow.edit.category') }}</label>
            <InputText
              v-model="form.category"
              maxlength="100"
              list="wf-cat-datalist"
              :placeholder="t('settings.workflow.edit.category_placeholder')"
              data-testid="wf-edit-category"
            />
            <datalist id="wf-cat-datalist">
              <option v-for="c in existingCategories" :key="c" :value="c" />
            </datalist>
          </div>
        </div>

        <div class="wf-form-grid" style="margin-top: 10px;">
          <div class="wf-field">
            <label>{{ t('settings.workflow.edit.header') }}</label>
            <Textarea
              v-model="form.header"
              rows="2"
              maxlength="500"
              :placeholder="t('settings.workflow.edit.header_placeholder')"
            />
          </div>
          <div class="wf-field">
            <label>{{ t('settings.workflow.edit.footer') }}</label>
            <Textarea
              v-model="form.footer"
              rows="2"
              maxlength="500"
              :placeholder="t('settings.workflow.edit.footer_placeholder')"
            />
          </div>
        </div>

        <div style="margin-top: 10px;">
          <label class="wf-inline-check">
            <Checkbox v-model="form.require_files" binary data-testid="wf-edit-require-files" />
            <span>{{ t('settings.workflow.edit.require_files') }}</span>
          </label>
        </div>
      </div>

      <!-- 2. Main Form Fields Builder -->
      <div class="wf-card">
        <div class="wf-card-subhead">
          <strong><i class="pi pi-list-check" /> {{ t('workflow_form.init_fields_title') }}</strong>
          <span class="wf-muted-sm">{{ t('workflow_form.init_fields_hint') }}</span>
        </div>
        <WorkflowFormBuilder
          v-model="mainFormFields"
          :allow-summary="true"
          :allow-stage-permissions="true"
          :steps="steps"
        />
      </div>

      <!-- 2b. Optional DOCX Blank Form Template -->
      <div class="wf-card">
        <WorkflowDocxTemplatePanel
          :model-id="isEdit ? modelId : null"
          v-model:template-id="form.docx_template_id"
          v-model:template-name="form.docx_template_name"
          v-model:append-history="form.docx_append_history"
          :form-fields="mainFormFields"
          :steps="steps"
        />
      </div>

      <!-- 3. Workflow Steps Designer -->
      <div class="wf-card">
        <div class="wf-card-subhead">
          <div>
            <strong><i class="pi pi-sitemap" /> {{ t('document.view.workflow.workflow') }} ({{ steps.length }})</strong>
            <div class="wf-muted-sm" v-html="targetHelpHtml" />
          </div>
          <Button
            type="button"
            :label="t('settings.workflow.edit.add_step')"
            icon="pi pi-plus"
            size="small"
            data-testid="wf-edit-add-step-btn"
            @click="addStep"
          />
        </div>

        <!-- Designer Live Flowchart Preview -->
        <WorkflowFlowDiagram
          v-if="steps.length > 0"
          mode="design"
          :steps="steps"
          style="margin-bottom: 10px;"
        />

        <div
          v-for="(step, sIdx) in steps"
          :key="sIdx"
          class="wf-section-panel"
          data-testid="wf-edit-step-card"
        >
          <div class="wf-step-head">
            <div class="wf-step-badge">
              <Tag :value="`#${sIdx + 1}`" severity="info" />
              <Tag
                v-if="isStepMissingTarget(sIdx)"
                :value="t('settings.workflow.import_step_missing_badge')"
                severity="danger"
              />
            </div>
            <Select
              :model-value="step.type"
              :options="stepTypeOptions"
              option-label="label"
              option-value="value"
              size="small"
              style="width: 195px;"
              data-testid="wf-step-type-select"
              @update:model-value="(v) => onStepTypeChange(step, v, sIdx)"
            />
            <InputText
              v-model="step.name"
              maxlength="100"
              :placeholder="t('settings.workflow.edit.name_placeholder')"
              size="small"
              style="flex: 1; min-width: 180px;"
              data-testid="wf-step-name-input"
            />
            <div class="wf-step-ops">
              <Button
                type="button"
                icon="pi pi-arrow-up"
                severity="secondary"
                text
                rounded
                size="small"
                :disabled="sIdx === 0"
                @click="moveStep(sIdx, -1)"
              />
              <Button
                type="button"
                icon="pi pi-arrow-down"
                severity="secondary"
                text
                rounded
                size="small"
                :disabled="sIdx === steps.length - 1"
                @click="moveStep(sIdx, 1)"
              />
              <Button
                type="button"
                icon="pi pi-trash"
                severity="danger"
                text
                rounded
                size="small"
                :disabled="steps.length <= 1"
                @click="removeStep(sIdx)"
              />
            </div>
          </div>

          <!-- ACTIVATE_DELEGATION System Step Configuration -->
          <div v-if="step.type === 'ACTIVATE_DELEGATION'" class="wf-delegation-panel" data-testid="wf-delegation-config-panel">
            <Message v-if="!hasPriorSigningStep(sIdx)" severity="error" :closable="false">
              {{ t('settings.workflow.edit.delegation_need_prior_approval') }}
            </Message>
            <div class="wf-delegation-hint">
              <i class="pi pi-bolt" />
              <span>{{ t('settings.workflow.edit.delegation_step_hint') }}</span>
            </div>
            <div v-if="step.delegation_config" class="wf-delegation-grid">
              <div class="wf-field">
                <label>{{ t('settings.workflow.edit.delegation_date_field_label') }} *</label>
                <Select
                  v-if="getAvailableDateRangeFields(sIdx).length > 0"
                  v-model="step.delegation_config.date_range_field"
                  :options="getAvailableDateRangeFields(sIdx)"
                  option-label="label"
                  option-value="key"
                  :placeholder="t('settings.workflow.edit.delegation_date_field_placeholder')"
                  size="small"
                  data-testid="wf-delegation-date-field"
                />
                <span v-else class="wf-warn-inline">
                  {{ t('settings.workflow.edit.delegation_date_field_empty') }}
                </span>
              </div>
              <div class="wf-field">
                <label>{{ t('settings.workflow.edit.delegation_user_field_label') }}</label>
                <Select
                  v-model="step.delegation_config.delegate_user_field"
                  :options="getDelegateUserFieldOptions(sIdx)"
                  option-label="label"
                  option-value="key"
                  size="small"
                  data-testid="wf-delegation-user-field"
                />
                <span class="wf-muted-sm">{{ t('settings.workflow.edit.delegation_user_field_hint') }}</span>
              </div>
            </div>
          </div>

          <!-- Target Configuration (7 Modes) -->
          <div v-else class="wf-step-target">
            <Select
              v-model="step.target.mode"
              :options="targetModeOptions"
              option-label="label"
              option-value="value"
              size="small"
              style="min-width: 210px;"
            />

            <div class="wf-target-detail">
              <UserTargetPicker
                v-if="(step.target.mode || 'STATIC') === 'STATIC'"
                mode="both"
                :model-value="getStaticTargetModel(step.target)"
                :placeholder="t('workflow_reassign.select_target')"
                @update:model-value="(sel) => setStaticTargetModel(step.target, sel)"
              />

              <span v-else-if="step.target.mode === 'DIRECT_MANAGER'" class="wf-muted-sm">
                {{ t('settings.workflow.edit.target_direct_manager_hint') }}
              </span>

              <div v-else-if="step.target.mode === 'ORG_MANAGER'" class="wf-inline-detail">
                <Select
                  v-model="step.target.org_level"
                  :options="orgLevelOptions"
                  option-label="label"
                  option-value="value"
                  size="small"
                  style="min-width: 200px;"
                />
                <span class="wf-muted-sm">{{ t('settings.workflow.edit.target_org_manager_hint') }}</span>
              </div>

              <div v-else-if="step.target.mode === 'RANK_MANAGER'" class="wf-inline-detail">
                <Select
                  v-model="step.target.min_rank"
                  :options="rankOptions"
                  option-label="label"
                  option-value="value"
                  size="small"
                  style="min-width: 200px;"
                />
                <span class="wf-muted-sm">{{ t('settings.workflow.edit.target_rank_manager_hint') }}</span>
              </div>

              <div v-else-if="step.target.mode === 'GROUP_MANAGER'" class="wf-inline-detail">
                <Select
                  v-model="step.target.group_name"
                  :options="groupOptions"
                  option-label="label"
                  option-value="value"
                  filter
                  :placeholder="t('settings.workflow.edit.target_group_manager_placeholder')"
                  size="small"
                  style="min-width: 220px;"
                />
                <span class="wf-muted-sm">{{ t('settings.workflow.edit.target_group_manager_hint') }}</span>
              </div>

              <div v-else-if="step.target.mode === 'FORM_USER'" class="wf-inline-detail">
                <Select
                  v-if="getAvailableFormUserFields(sIdx).length > 0"
                  v-model="step.target.field_key"
                  :options="getAvailableFormUserFields(sIdx)"
                  option-label="label"
                  option-value="key"
                  :placeholder="t('settings.workflow.edit.target_form_user_placeholder')"
                  size="small"
                  style="min-width: 220px;"
                />
                <span v-else class="wf-warn-inline">
                  {{ t('settings.workflow.edit.target_form_user_empty') }}
                </span>
              </div>

              <div v-else-if="step.target.mode === 'FORM_TARGETS'" class="wf-form-targets-opts">
                <Select
                  v-if="getAvailableFormTargetFields(sIdx).length > 0"
                  v-model="step.target.field_key"
                  :options="getAvailableFormTargetFields(sIdx)"
                  option-label="label"
                  option-value="key"
                  :placeholder="t('settings.workflow.edit.target_form_targets_placeholder')"
                  size="small"
                  style="min-width: 200px;"
                />
                <span v-else class="wf-warn-inline">
                  {{ t('settings.workflow.edit.target_form_targets_empty') }}
                </span>
                <Select
                  v-model="step.target.multi_mode"
                  :options="multiModeOptions"
                  option-label="label"
                  option-value="value"
                  size="small"
                />
                <Select
                  v-if="step.target.multi_mode === 'PARALLEL'"
                  v-model="step.target.parallel_mode"
                  :options="parallelModeOptions"
                  option-label="label"
                  option-value="value"
                  size="small"
                />
                <Select
                  v-model="step.target.group_expand_mode"
                  :options="groupExpandModeOptions"
                  option-label="label"
                  option-value="value"
                  size="small"
                />
              </div>
            </div>
          </div>

          <!-- Step Flags -->
          <div v-if="step.type !== 'ACTIVATE_DELEGATION'" class="wf-step-flags">
            <label class="wf-inline-check">
              <Checkbox
                :model-value="Boolean(step.allow_upload)"
                binary
                @update:model-value="(v) => onAllowUploadChange(step, Boolean(v))"
              />
              <span>{{ t('settings.workflow.edit.allow_upload') }}</span>
            </label>
            <label v-if="step.type !== 'NOTIFY'" class="wf-inline-check">
              <Checkbox
                :model-value="Boolean(step.require_upload)"
                binary
                @update:model-value="(v) => onRequireUploadChange(step, Boolean(v))"
              />
              <span>{{ t('settings.workflow.edit.require_upload') }}</span>
            </label>
            <label v-if="sIdx > 0" class="wf-inline-check">
              <Checkbox v-model="step.skip_if_same_as_previous" binary />
              <span>{{ t('settings.workflow.edit.skip_if_same_as_previous') }}</span>
            </label>
            <label v-if="(step.target.mode || 'STATIC') !== 'STATIC'" class="wf-inline-check">
              <Checkbox v-model="step.skip_if_unassigned" binary />
              <span>{{ t('settings.workflow.edit.skip_if_unassigned') }}</span>
            </label>
            <label v-if="step.type === 'APPROVE'" class="wf-inline-check">
              <Checkbox v-model="step.allow_reject" binary />
              <span>{{ t('settings.workflow.edit.allow_reject') }}</span>
            </label>
            <label class="wf-inline-check">
              <Checkbox v-model="step.allow_reassign" binary />
              <span>{{ t('settings.workflow.edit.allow_reassign') }}</span>
            </label>
          </div>

          <!-- Conditional Rules (Step Condition + Target Rules) -->
          <div class="wf-cond-section">
            <button
              type="button"
              class="wf-cond-toggle"
              @click="expandedCondSteps[sIdx] = !expandedCondSteps[sIdx]"
            >
              <i :class="expandedCondSteps[sIdx] ? 'pi pi-chevron-down' : 'pi pi-chevron-right'" />
              <span>{{ t('settings.workflow.edit.conditional_rules_title') }}</span>
              <Tag
                v-if="(step.step_condition?.clauses?.length || 0) + (step.target_rules?.length || 0) > 0"
                severity="info"
                :value="String((step.step_condition?.clauses?.length || 0) + (step.target_rules?.length || 0))"
              />
            </button>

            <div v-if="expandedCondSteps[sIdx]" class="wf-cond-body">
              <div v-if="getAvailableConditionFields(sIdx).length === 0" class="wf-muted-sm">
                {{ t('settings.workflow.edit.conditional_rules_no_fields') }}
              </div>
              <template v-else>
                <!-- Step Condition -->
                <div class="wf-cond-block">
                  <div class="wf-cond-head">
                    <strong>{{ t('settings.workflow.edit.step_condition_label') }}</strong>
                    <Select
                      v-if="step.step_condition && step.step_condition.clauses.length > 1"
                      v-model="step.step_condition.logic"
                      :options="['AND', 'OR']"
                      size="small"
                      style="width: 90px;"
                    />
                    <Button
                      type="button"
                      :label="t('settings.workflow.edit.add_condition_clause')"
                      icon="pi pi-plus"
                      severity="secondary"
                      outlined
                      size="small"
                      @click="addStepConditionClause(step, sIdx)"
                    />
                  </div>
                  <div
                    v-for="(clause, cIdx) in step.step_condition?.clauses || []"
                    :key="cIdx"
                    class="wf-clause-row"
                  >
                    <Select
                      v-model="clause.field"
                      :options="getAvailableConditionFields(sIdx)"
                      option-label="label"
                      option-value="value"
                      size="small"
                      style="flex: 1.5; min-width: 150px;"
                    />
                    <Select
                      v-model="clause.operator"
                      :options="conditionOperators"
                      option-label="label"
                      option-value="value"
                      size="small"
                      style="flex: 1; min-width: 130px;"
                    />
                    <InputText
                      v-if="needsConditionValue(clause.operator)"
                      v-model="clause.value"
                      :placeholder="t('settings.workflow.edit.cond_value_placeholder')"
                      size="small"
                      style="flex: 1; min-width: 120px;"
                    />
                    <Button
                      type="button"
                      icon="pi pi-times"
                      severity="danger"
                      text
                      rounded
                      size="small"
                      @click="removeStepConditionClause(step, cIdx)"
                    />
                  </div>
                </div>

                <!-- Target Override Rules -->
                <div v-if="step.type !== 'ACTIVATE_DELEGATION'" class="wf-cond-block">
                  <div class="wf-cond-head">
                    <strong>{{ t('settings.workflow.edit.target_rules_label') }}</strong>
                    <Button
                      type="button"
                      :label="t('settings.workflow.edit.add_target_rule')"
                      icon="pi pi-plus"
                      severity="secondary"
                      outlined
                      size="small"
                      @click="addTargetRule(step, sIdx)"
                    />
                  </div>
                  <div
                    v-for="(tr, rIdx) in step.target_rules || []"
                    :key="rIdx"
                    class="wf-trule-card"
                  >
                    <div class="wf-cond-head">
                      <Tag :value="`Rule #${rIdx + 1}`" severity="secondary" />
                      <Select
                        v-if="tr.condition.clauses.length > 1"
                        v-model="tr.condition.logic"
                        :options="['AND', 'OR']"
                        size="small"
                        style="width: 90px;"
                      />
                      <Button
                        type="button"
                        :label="t('settings.workflow.edit.add_condition_clause')"
                        icon="pi pi-plus"
                        severity="secondary"
                        text
                        size="small"
                        @click="addTargetRuleClause(tr, sIdx)"
                      />
                      <Button
                        type="button"
                        icon="pi pi-trash"
                        severity="danger"
                        text
                        rounded
                        size="small"
                        style="margin-left: auto;"
                        @click="removeTargetRule(step, rIdx)"
                      />
                    </div>
                    <div v-for="(cl, clIdx) in tr.condition.clauses" :key="clIdx" class="wf-clause-row">
                      <Select
                        v-model="cl.field"
                        :options="getAvailableConditionFields(sIdx)"
                        option-label="label"
                        option-value="value"
                        size="small"
                        style="flex: 1.5; min-width: 140px;"
                      />
                      <Select
                        v-model="cl.operator"
                        :options="conditionOperators"
                        option-label="label"
                        option-value="value"
                        size="small"
                        style="flex: 1; min-width: 120px;"
                      />
                      <InputText
                        v-if="needsConditionValue(cl.operator)"
                        v-model="cl.value"
                        :placeholder="t('settings.workflow.edit.cond_value_placeholder')"
                        size="small"
                        style="flex: 1; min-width: 110px;"
                      />
                      <Button
                        v-if="tr.condition.clauses.length > 1"
                        type="button"
                        icon="pi pi-times"
                        severity="danger"
                        text
                        rounded
                        size="small"
                        @click="removeTargetRuleClause(tr, clIdx)"
                      />
                    </div>
                    <div class="wf-trule-target">
                      <span class="wf-muted-sm">→</span>
                      <Select
                        v-model="tr.target.mode"
                        :options="ruleTargetModeOptions"
                        option-label="label"
                        option-value="value"
                        size="small"
                        style="min-width: 185px;"
                      />
                      <UserTargetPicker
                        v-if="(tr.target.mode || 'STATIC') === 'STATIC'"
                        mode="both"
                        :model-value="getStaticTargetModel(tr.target)"
                        :placeholder="t('workflow_reassign.select_target')"
                        style="flex: 1; min-width: 180px;"
                        @update:model-value="(sel) => setStaticTargetModel(tr.target, sel)"
                      />
                      <Select
                        v-else-if="tr.target.mode === 'ORG_MANAGER'"
                        v-model="tr.target.org_level"
                        :options="orgLevelOptions"
                        option-label="label"
                        option-value="value"
                        size="small"
                      />
                      <Select
                        v-else-if="tr.target.mode === 'RANK_MANAGER'"
                        v-model="tr.target.min_rank"
                        :options="rankOptions"
                        option-label="label"
                        option-value="value"
                        size="small"
                      />
                      <Select
                        v-else-if="tr.target.mode === 'GROUP_MANAGER'"
                        v-model="tr.target.group_name"
                        :options="groupOptions"
                        option-label="label"
                        option-value="value"
                        filter
                        size="small"
                      />
                      <Select
                        v-else-if="tr.target.mode === 'FORM_USER'"
                        v-model="tr.target.field_key"
                        :options="getAvailableFormUserFields(sIdx)"
                        option-label="label"
                        option-value="key"
                        size="small"
                      />
                    </div>
                  </div>
                </div>
              </template>
            </div>
          </div>

          <!-- Step-specific Form Fields -->
          <div v-if="step.type !== 'ACTIVATE_DELEGATION'" class="wf-step-sub">
            <WorkflowFormBuilder
              :model-value="step.form_fields || []"
              title-key="workflow_form.step_fields_title"
              @update:model-value="(val) => (step.form_fields = val)"
            />
          </div>

          <!-- Step Transitions & Actions -->
          <div class="wf-step-transitions">
            <div class="wf-muted-sm" style="font-weight: 600; margin-bottom: 4px;">
              {{ t('settings.workflow.edit.actions') }}
            </div>
            <div v-for="tr in step.transitions || []" :key="tr.name" class="wf-transition-row">
              <Tag
                :value="t(`workflow_transition.${tr.name}`)"
                :severity="tr.name === 'REJECTED' ? 'danger' : 'success'"
              />
              <div class="wf-transition-actions">
                <div v-for="(act, aIdx) in tr.actions" :key="aIdx" class="wf-action-item">
                  <Select
                    v-model="act.type"
                    :options="actionTypeOptions"
                    option-label="label"
                    option-value="value"
                    size="small"
                    style="width: 155px;"
                  />
                  <Select
                    v-if="act.type === 'ADD_TAG' || act.type === 'REMOVE_TAG'"
                    v-model="act.tag"
                    :options="tagOptions"
                    option-label="label"
                    option-value="value"
                    filter
                    size="small"
                    style="min-width: 170px;"
                  />
                  <Button
                    type="button"
                    icon="pi pi-times"
                    severity="danger"
                    text
                    rounded
                    size="small"
                    :title="t('settings.workflow.edit.remove_action')"
                    @click="removeTransitionAction(tr, aIdx)"
                  />
                </div>
                <Button
                  type="button"
                  icon="pi pi-plus"
                  :label="t('add')"
                  severity="secondary"
                  text
                  size="small"
                  @click="addTransitionAction(tr)"
                />
              </div>
            </div>
          </div>
        </div>
      </div>

      <!-- 4. ACL Permissions (Edit mode only, READ-only targets) -->
      <div v-if="isEdit" class="wf-card">
        <div class="wf-card-subhead">
          <strong><i class="pi pi-lock" /> {{ t('document.view.permissions.permissions') }}</strong>
          <span class="wf-muted-sm">{{ t('settings.workflow.edit.acl_info') }}</span>
        </div>
        <AclEdit
          :source-id="modelId"
          :acls="acls"
          :writable="true"
          :read-only-mode="true"
          @updated="(next) => (acls = next)"
        />
      </div>

      <!-- 5. API Trigger & Webhook Config -->
      <div class="wf-card">
        <div class="wf-card-subhead">
          <strong><i class="pi pi-bolt" /> {{ t('settings.workflow.edit.api_section_label') }}</strong>
        </div>

        <div class="wf-api-row">
          <label class="wf-inline-check">
            <Checkbox v-model="form.api_enabled" binary />
            <span>{{ t('settings.workflow.edit.api_enabled') }}</span>
          </label>
          <InputText
            v-model="form.api_slug"
            maxlength="64"
            :placeholder="t('settings.workflow.edit.api_slug_placeholder')"
            size="small"
            style="min-width: 240px;"
          />
          <Button
            v-if="isEdit"
            type="button"
            :label="t('settings.workflow.api_guide_btn')"
            icon="pi pi-code"
            severity="info"
            outlined
            size="small"
            @click="apiGuideOpen = true"
          />
        </div>
        <div class="wf-muted-sm" style="margin-top: 4px;">
          {{ t('settings.workflow.edit.api_slug_help') }}
        </div>

        <hr class="wf-divider" />

        <div class="wf-card-subhead">
          <strong><i class="pi pi-send" /> {{ t('settings.workflow.edit.webhook_section_label') }}</strong>
        </div>

        <div class="wf-webhook-grid">
          <div class="wf-webhook-url-row">
            <InputText
              v-model="form.webhook_url"
              maxlength="500"
              placeholder="https://erp.example.com/webhooks/vbear"
              size="small"
              style="flex: 1;"
            />
            <Button
              v-if="isEdit"
              type="button"
              :label="t('settings.workflow.edit.webhook_test_btn')"
              icon="pi pi-send"
              severity="info"
              outlined
              size="small"
              :loading="webhookTesting"
              :disabled="!form.webhook_url.trim()"
              @click="runTestWebhook"
            />
          </div>

          <div class="wf-webhook-secret-row">
            <InputText
              v-model="form.webhook_secret"
              :type="showWebhookSecret ? 'text' : 'password'"
              maxlength="200"
              autocomplete="new-password"
              :placeholder="t('settings.workflow.edit.webhook_secret_placeholder')"
              size="small"
              style="flex: 1; max-width: 420px;"
            />
            <Button
              type="button"
              :icon="showWebhookSecret ? 'pi pi-eye-slash' : 'pi pi-eye'"
              severity="secondary"
              outlined
              size="small"
              :title="t('settings.workflow.edit.webhook_toggle_secret')"
              @click="showWebhookSecret = !showWebhookSecret"
            />
            <Button
              type="button"
              icon="pi pi-refresh"
              severity="secondary"
              outlined
              size="small"
              :title="t('settings.workflow.edit.webhook_generate_secret')"
              @click="generateWebhookSecret"
            />
          </div>

          <div class="wf-webhook-events">
            <label class="wf-inline-check">
              <Checkbox v-model="webhookEvents.ROUTE_COMPLETED" binary />
              <span>{{ t('webhook.event.ROUTE_COMPLETED') }}</span>
            </label>
            <label class="wf-inline-check">
              <Checkbox v-model="webhookEvents.ROUTE_REJECTED" binary />
              <span>{{ t('webhook.event.ROUTE_REJECTED') }}</span>
            </label>
            <label class="wf-inline-check">
              <Checkbox v-model="webhookEvents.ROUTE_CANCELLED" binary />
              <span>{{ t('webhook.event.ROUTE_CANCELLED') }}</span>
            </label>
            <label class="wf-inline-check">
              <Checkbox v-model="webhookEvents.STEP_PROGRESS" binary />
              <span>{{ t('webhook.event.STEP_PROGRESS') }}</span>
            </label>
          </div>

          <label class="wf-inline-check">
            <Checkbox v-model="form.webhook_api_only" binary />
            <span>{{ t('settings.workflow.edit.webhook_api_only') }}</span>
          </label>

          <Message
            v-if="webhookTestResult"
            :severity="webhookTestResult.status === 'SUCCESS' ? 'success' : 'error'"
            :closable="false"
          >
            <strong>{{ webhookTestResult.status }}</strong>
            <span v-if="webhookTestResult.http_status"> (HTTP {{ webhookTestResult.http_status }})</span>
            <span v-if="webhookTestResult.last_error"> — {{ webhookTestResult.last_error }}</span>
          </Message>

          <div class="wf-muted-sm">{{ t('settings.workflow.edit.webhook_help') }}</div>
        </div>
      </div>

      <!-- Save Footer -->
      <div class="wf-save-bar">
        <Button
          type="button"
          :label="isEdit ? t('save') : t('add')"
          :icon="isEdit ? 'pi pi-save' : 'pi pi-plus'"
          :loading="saving"
          :disabled="!canSave"
          data-testid="wf-edit-save-btn"
          @click="handleSave"
        />
        <Tag
          v-if="saveSuccess"
          severity="success"
          icon="pi pi-check"
          :value="t('settings.workflow.edit.saved')"
        />
        <Tag
          v-if="errorMsg"
          severity="danger"
          icon="pi pi-exclamation-circle"
          :value="errorMsg"
          data-testid="wf-edit-save-error-tag"
        />
      </div>
    </div>

    <WorkflowApiGuideDialog
      v-model:visible="apiGuideOpen"
      :model-id="modelId"
      :model-name="form.name"
    />

    <WorkflowVersionHistoryDialog
      v-if="isEdit"
      v-model:visible="versionHistoryOpen"
      :model-id="modelId"
      :model-name="form.name"
    />
  </div>
</template>

<style scoped>
.wf-edit-page {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.wf-edit-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.wf-edit-head-left,
.wf-edit-head-right {
  display: flex;
  align-items: center;
  gap: 8px;
}

.wf-edit-title {
  margin: 0;
  font-size: 1.2rem;
}

.wf-edit-title :deep(small) {
  color: var(--fbv-text-muted);
  font-weight: 400;
  margin-right: 4px;
}

.wf-state-box {
  text-align: center;
  padding: 36px;
  color: var(--fbv-text-muted);
}

.wf-edit-stack {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.wf-card {
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border);
  border-radius: 10px;
  padding: 16px;
}

.wf-card-subhead {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}

.wf-form-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(260px, 1fr));
  gap: 12px;
}

.wf-field {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.wf-field label {
  font-size: 0.86rem;
  font-weight: 600;
}

.wf-req {
  color: #dc2626;
}

.wf-muted-sm {
  font-size: 0.82rem;
  color: var(--fbv-text-muted);
}

.wf-warn-inline {
  font-size: 0.82rem;
  color: #d97706;
}

.wf-inline-check {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 0.86rem;
  cursor: pointer;
}

.wf-step-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}

.wf-step-badge {
  display: inline-flex;
  gap: 4px;
  align-items: center;
}

.wf-step-ops {
  display: inline-flex;
  gap: 2px;
  margin-left: auto;
}

.wf-step-target {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}

.wf-target-detail {
  flex: 1;
  min-width: 240px;
}

.wf-inline-detail {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.wf-form-targets-opts {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.wf-step-flags {
  display: flex;
  flex-wrap: wrap;
  gap: 10px 16px;
  padding: 8px 0;
  border-top: 1px dashed var(--fbv-border);
  border-bottom: 1px dashed var(--fbv-border);
}

.wf-cond-section {
  margin-top: 8px;
}

.wf-cond-toggle {
  border: 0;
  background: transparent;
  color: var(--p-primary-color);
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 0.86rem;
  font-weight: 600;
  padding: 4px 0;
  font-family: inherit;
}

.wf-cond-body {
  margin-top: 8px;
  padding: 10px;
  border-radius: 6px;
  background: var(--fbv-surface);
  border: 1px solid var(--fbv-border);
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.wf-cond-block {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.wf-cond-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 0.86rem;
}

.wf-clause-row {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.wf-trule-card {
  padding: 8px 10px;
  border: 1px solid var(--fbv-border);
  border-radius: 6px;
  background: var(--fbv-surface-alt);
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.wf-trule-target {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.wf-step-sub {
  margin-top: 10px;
}

.wf-step-transitions {
  margin-top: 10px;
  padding-top: 8px;
  border-top: 1px dashed var(--fbv-border);
}

.wf-transition-row {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  margin-bottom: 6px;
  flex-wrap: wrap;
}

.wf-transition-actions {
  display: flex;
  flex-direction: column;
  gap: 6px;
  flex: 1;
}

.wf-action-item {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.wf-api-row,
.wf-webhook-url-row,
.wf-webhook-secret-row,
.wf-webhook-events {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.wf-webhook-grid {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.wf-divider {
  border: 0;
  border-top: 1px solid var(--fbv-border);
  margin: 14px 0;
}

.wf-save-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  padding-bottom: 12px;
}

.wf-draft-banner {
  border: 1.5px solid #f59e0b;
  border-radius: 8px;
  padding: 12px 14px;
  background: rgba(245, 158, 11, 0.08);
}

.wf-draft-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.wf-draft-warnings {
  margin-top: 6px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.wf-warn-line {
  font-size: 0.84rem;
  color: #b45309;
}

.wf-missing-box {
  margin-top: 8px;
  padding: 10px;
  border-radius: 6px;
  border: 1px solid rgba(220, 38, 38, 0.35);
  background: rgba(220, 38, 38, 0.06);
}

.wf-missing-title {
  font-weight: 600;
  color: #dc2626;
  font-size: 0.88rem;
}

.wf-missing-list {
  margin: 0 0 8px;
  padding-left: 18px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.wf-missing-links {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.wf-delegation-panel {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin-top: 8px;
  padding: 12px 14px;
  border-radius: 8px;
  border: 1.5px dashed #0d9488;
  background: rgba(13, 148, 136, 0.06);
}

.wf-delegation-hint {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  font-size: 0.84rem;
  color: #0f766e;
}

:global(html.dark-mode) .wf-delegation-panel {
  border-color: #2dd4bf;
  background: rgba(13, 148, 136, 0.14);
}

:global(html.dark-mode) .wf-delegation-hint {
  color: #5eead4;
}

.wf-delegation-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
  gap: 12px;
}
</style>

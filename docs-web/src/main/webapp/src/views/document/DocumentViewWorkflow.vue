<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import { useI18n } from 'vue-i18n'
import DOMPurify from 'dompurify'
import Button from 'primevue/button'
import InputText from 'primevue/inputtext'
import { useToast } from 'primevue/usetoast'
import Textarea from 'primevue/textarea'
import Select from 'primevue/select'
import Checkbox from 'primevue/checkbox'
import Tag from 'primevue/tag'
import Message from 'primevue/message'
import Dialog from 'primevue/dialog'
import type { DocumentDetail } from '@/api/document'
import {
  buildRouteExportPdfUrl,
  buildRouteSharePdfUrl,
  cancelRoute,
  getDocumentRoutes,
  listRouteModels,
  markRouteNotifiedRead,
  reassignRouteStep,
  startRoute,
  toggleRouteShare,
  type ActiveRouteStep,
  type RouteDetail,
  type RouteModelItem,
  type RouteStepDetail,
  type WorkflowFormField,
} from '@/api/workflow'
import { formatCompactDateTime, formatDateTime } from '@/utils/format'
import {
  filterInitiatorFields,
  formatStepComment,
  hydrateFormData,
  serializeFormData,
  translateWorkflowError,
  validateWorkflowForm,
} from '@/utils/workflowForm'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import { useDirectoryStore } from '@/stores/directory'
import { useWorkspaceStore } from '@/stores/workspace'
import UserTargetPicker, { type SelectedTarget } from '@/components/UserTargetPicker.vue'
import WorkflowPicker from '@/components/workflow/WorkflowPicker.vue'
import WorkflowFormRenderer from '@/components/workflow/WorkflowFormRenderer.vue'
import WorkflowExportMenu from '@/components/workflow/WorkflowExportMenu.vue'
import WorkflowMaintainDialog from '@/components/workflow/WorkflowMaintainDialog.vue'
import WorkflowFlowDiagram from '@/components/workflow/WorkflowFlowDiagram.vue'

const props = defineProps<{
  document: DocumentDetail
  fileCount: number
  refreshKey?: number
}>()

const emit = defineEmits<{
  (e: 'route-updated', payload?: { route_step?: ActiveRouteStep | null; title?: string }): void
}>()

const { t } = useI18n()
const toast = useToast()
const appStore = useAppStore()
const authStore = useAuthStore()
const directory = useDirectoryStore()
const workspaceStore = useWorkspaceStore()

const routes = ref<RouteDetail[]>([])
const routeModels = ref<RouteModelItem[]>([])
const loading = ref(false)
const expandedRoutes = reactive<Record<string, boolean>>({})

// Start workflow form
const selectedModelId = ref('')
const pickingModel = ref(true)
const selectedDeptGroupId = ref('')
const workflowDescription = ref('')
const initFormData = ref<Record<string, unknown>>({})
const startError = ref('')
const starting = ref(false)

// Reassign inline state
const editingStepId = ref<string | null>(null)
const reassignTarget = ref<SelectedTarget | null>(null)
const reassignReason = ref('')
const reassignError = ref('')
const reassignSubmitting = ref(false)

// Public PDF Share state
const shareTogglingMap = reactive<Record<string, boolean>>({})
const shareCopiedMap = reactive<Record<string, boolean>>({})

// Cancel dialog
const cancelDialogOpen = ref(false)
const cancelReason = ref('')
const cancelling = ref(false)

// Completed-route editor modal
const maintainOpen = ref(false)
const maintainRouteId = ref('')

const canManage = computed(() => authStore.canManageWorkflows)
const userDepartments = computed(() => authStore.user?.departments || [])
const deptOptions = computed(() =>
  userDepartments.value.map((d) => ({
    value: d.id,
    label: directory.formatGroupDisplay(d.name, d.display_names),
  })),
)

const selectedModel = computed(
  () => routeModels.value.find((m) => m.id === selectedModelId.value) || null,
)
const selectedModelFields = computed<WorkflowFormField[]>(() =>
  selectedModel.value?.form_fields
    ? filterInitiatorFields(JSON.parse(JSON.stringify(selectedModel.value.form_fields)))
    : [],
)
const selectedModelHeader = computed(() => selectedModel.value?.header || '')
const selectedModelFooter = computed(() => selectedModel.value?.footer || '')
const selectedModelRequireFiles = computed(() => Boolean(selectedModel.value?.require_files))
const selectedModelUsesDept = computed(() => Boolean(selectedModel.value?.uses_department_manager))

const isDescriptionEmpty = computed(() => {
  const plain = (workflowDescription.value || '').replace(/<[^>]+>/g, ' ').replace(/&nbsp;/gi, ' ').trim()
  return plain.length === 0
})

const canCancelActiveRoute = computed(() => {
  const active = routes.value.find((r) => r.status === 'PENDING')
  return Boolean(active?.can_cancel)
})

const canStart = computed(() => {
  if (!selectedModelId.value || pickingModel.value || starting.value) return false
  if (selectedModelUsesDept.value && userDepartments.value.length >= 2 && !selectedDeptGroupId.value) {
    return false
  }
  if (selectedModelRequireFiles.value && props.fileCount === 0) return false
  if (selectedModelFields.value.length === 0 && isDescriptionEmpty.value) return false
  return true
})

watch(selectedModelId, () => {
  selectedDeptGroupId.value = ''
  initFormData.value = hydrateFormData(selectedModelFields.value, {})
  startError.value = ''
})

function routeIdOf(r: RouteDetail): string {
  return r.id || r.route_id || ''
}

function canMaintainRoute(r: RouteDetail): boolean {
  return Boolean(
    appStore.info?.file_swap === true
      && authStore.isDirectAdmin
      && r.status
      && r.status !== 'PENDING',
  )
}

function statusSeverity(status?: string): 'success' | 'danger' | 'secondary' | 'info' | 'warn' {
  if (status === 'COMPLETED' || status === 'APPROVED' || status === 'VALIDATED' || status === 'ACTIVATED') return 'success'
  if (status === 'NOTIFIED') return 'info'
  if (status === 'REJECTED') return 'danger'
  if (status === 'CANCELLED' || status === 'SKIPPED') return 'secondary'
  return 'warn'
}

function getCurrentStep(route: RouteDetail): RouteStepDetail | null {
  if (route.status !== 'PENDING' || !route.steps) return null
  return route.steps.find((s) => !s.end_date) || null
}

function isCurrentStep(route: RouteDetail, step: RouteStepDetail): boolean {
  const cur = getCurrentStep(route)
  if (!cur || step.end_date) return false
  if (cur.id === step.id) return true
  return Boolean(cur.parallel_group && cur.parallel_group === step.parallel_group)
}

function renderFullNameHtml(route: RouteDetail): string {
  return DOMPurify.sanitize(
    t('document.view.workflow.full_name', {
      name: route.name || route.route_name || '',
      create_date: formatDateTime(route.create_date),
    }),
  )
}

function resolveReassignTargetName(type?: string, name?: string): string {
  if (!name || name === 'UNASSIGNED') return t('workflow_center.unassigned_badge')
  if (type === 'GROUP') return directory.formatGroupDisplay(name)
  return directory.formatUserDisplay(name)
}

function renderComment(comment?: string): string {
  return formatStepComment(
    comment,
    t,
    (u) => directory.formatUserDisplay(u),
    (g) => directory.formatGroupDisplay(g),
  )
}

function toggleRouteExpand(id: string) {
  expandedRoutes[id] = !expandedRoutes[id]
}

async function loadRoutes() {
  if (!props.document?.id) return
  loading.value = true
  try {
    routes.value = await getDocumentRoutes(props.document.id)
    // Auto-expand active PENDING route on initial load for immediate visibility
    for (const r of routes.value) {
      const id = routeIdOf(r)
      if (r.status === 'PENDING' && expandedRoutes[id] === undefined) {
        expandedRoutes[id] = true
      }
      if (r.steps?.some((s) => s.type === 'NOTIFY' && s.end_date) && id) {
        markRouteNotifiedRead(id).catch(() => {})
      }
    }
  } finally {
    loading.value = false
  }
}

async function handleStartWorkflow() {
  if (!canStart.value) return
  startError.value = ''
  const formErr = validateWorkflowForm(selectedModelFields.value, initFormData.value, t)
  if (formErr) {
    startError.value = formErr
    return
  }
  starting.value = true
  try {
    const payload: Parameters<typeof startRoute>[0] = {
      routeModelId: selectedModelId.value,
      documentId: props.document.id,
    }
    if (!isDescriptionEmpty.value) {
      payload.description = workflowDescription.value.trim()
    }
    if (selectedModelFields.value.length > 0) {
      payload.formData = serializeFormData(selectedModelFields.value, initFormData.value)
    }
    if (selectedModelUsesDept.value && userDepartments.value.length >= 2 && selectedDeptGroupId.value) {
      payload.departmentGroupId = selectedDeptGroupId.value
    }
    const resp = await startRoute(payload)
    workflowDescription.value = ''
    initFormData.value = {}
    selectedModelId.value = ''
    pickingModel.value = true
    await Promise.all([loadRoutes(), workspaceStore.refreshWorkflowBadge()])
    emit('route-updated', { route_step: resp?.route_step || null })
  } catch (err) {
    startError.value = translateWorkflowError(
      err,
      'workflow_center.quick_start_error',
      t,
      selectedModelFields.value,
    )
  } finally {
    starting.value = false
  }
}

function openCancelModal() {
  cancelReason.value = ''
  cancelDialogOpen.value = true
}

async function confirmCancel() {
  if (!cancelReason.value.trim() || cancelling.value) return
  cancelling.value = true
  try {
    await cancelRoute(props.document.id, cancelReason.value.trim())
    cancelDialogOpen.value = false
    await Promise.all([loadRoutes(), workspaceStore.refreshWorkflowBadge()])
    emit('route-updated', { route_step: null })
  } catch (err) {
    startError.value = translateWorkflowError(err, 'workflow_center.load_error', t)
  } finally {
    cancelling.value = false
  }
}

function exportPdf(routeId?: string, ev?: Event) {
  ev?.stopPropagation()
  window.open(buildRouteExportPdfUrl(props.document.id, routeId), '_blank', 'noopener')
}

function startReassign(step: RouteStepDetail) {
  editingStepId.value = step.id
  reassignReason.value = ''
  reassignError.value = ''
  if (step.target && step.target.type !== 'UNASSIGNED' && step.target.name) {
    const tType: 'USER' | 'GROUP' = step.target.type === 'GROUP' ? 'GROUP' : 'USER'
    const disp =
      tType === 'GROUP'
        ? directory.formatGroupDisplay(step.target.name)
        : directory.formatUserDisplay(step.target.name)
    reassignTarget.value = { type: tType, name: step.target.name, label: disp }
  } else {
    reassignTarget.value = null
  }
}

async function submitReassign(step: RouteStepDetail) {
  if (!reassignTarget.value || !reassignReason.value.trim() || reassignSubmitting.value) return
  reassignSubmitting.value = true
  reassignError.value = ''
  try {
    await reassignRouteStep(step.id, {
      targetType: reassignTarget.value.type,
      targetName: reassignTarget.value.name,
      reason: reassignReason.value.trim(),
    })
    editingStepId.value = null
    await Promise.all([loadRoutes(), workspaceStore.refreshWorkflowBadge()])
    emit('route-updated')
  } catch (err) {
    reassignError.value = translateWorkflowError(err, 'workflow_reassign.error', t)
  } finally {
    reassignSubmitting.value = false
  }
}

async function handleToggleShare(route: RouteDetail) {
  const id = routeIdOf(route)
  if (!id || shareTogglingMap[id]) return
  shareTogglingMap[id] = true
  shareCopiedMap[id] = false
  try {
    const resp = await toggleRouteShare(id, !route.share_token, {
      pdfMode: route.share_pdf_mode === 'TEMPLATE' ? 'TEMPLATE' : 'STANDARD',
      appendHistory: route.share_append_history ?? route.docx_append_history ?? true,
    })
    route.share_token = resp.share_token || ''
    if (resp.share_pdf_mode) route.share_pdf_mode = resp.share_pdf_mode
    if (resp.share_append_history !== undefined) route.share_append_history = resp.share_append_history
  } finally {
    shareTogglingMap[id] = false
  }
}

async function handleUpdateShareOptions(
  route: RouteDetail,
  pdfMode: 'STANDARD' | 'TEMPLATE',
  appendHistory: boolean,
) {
  const id = routeIdOf(route)
  if (!id || !route.share_token || shareTogglingMap[id]) return
  shareTogglingMap[id] = true
  try {
    const resp = await toggleRouteShare(id, true, { pdfMode, appendHistory })
    route.share_pdf_mode = resp.share_pdf_mode || pdfMode
    route.share_append_history = resp.share_append_history ?? appendHistory
    toast.add({ severity: 'success', summary: t('workflow.share_options_updated'), life: 3000 })
  } finally {
    shareTogglingMap[id] = false
  }
}

async function copyShare(route: RouteDetail) {
  const id = routeIdOf(route)
  const url = buildRouteSharePdfUrl(route.share_token || '')
  if (!url) return
  try {
    await navigator.clipboard.writeText(url)
    shareCopiedMap[id] = true
  } catch {
    // Ignore clipboard rejection
  }
}

function openMaintain(route: RouteDetail, ev: Event) {
  ev.stopPropagation()
  maintainRouteId.value = routeIdOf(route)
  maintainOpen.value = true
}

function onMaintainSaved(newTitle: string) {
  void loadRoutes()
  void workspaceStore.refreshWorkflowBadge()
  emit('route-updated', { title: newTitle })
}

watch(
  () => [props.document?.id, props.refreshKey],
  () => {
    void loadRoutes()
  },
)

onMounted(async () => {
  await Promise.all([
    appStore.refresh(),
    directory.ensureLoaded(),
    listRouteModels({ sort_column: 1, asc: true })
      .then((m) => {
        routeModels.value = m
      })
      .catch(() => {}),
    loadRoutes(),
  ])
})
</script>

<template>
  <div class="doc-wf-tab" data-testid="doc-workflow-tab">
    <div class="doc-wf-top">
      <p class="doc-wf-msg">{{ t('document.view.workflow.message') }}</p>
      <div class="doc-wf-top-btns">
        <Button
          v-if="routes.length > 0"
          type="button"
          :label="t('document.view.workflow.export_pdf')"
          icon="pi pi-file-pdf"
          severity="secondary"
          outlined
          size="small"
          @click="exportPdf()"
        />
        <Button
          v-if="document.route_step && canCancelActiveRoute"
          type="button"
          :label="t('document.view.workflow.cancel_workflow')"
          icon="pi pi-ban"
          severity="danger"
          size="small"
          data-testid="doc-wf-cancel-btn"
          @click="openCancelModal"
        />
      </div>
    </div>

    <Message
      v-if="document.writable && !document.route_step && routeModels.length === 0"
      severity="warn"
      :closable="false"
    >
      {{ t('document.view.workflow.no_workflow') }}
    </Message>

    <Message
      v-if="!document.writable && !document.route_step"
      severity="info"
      :closable="false"
    >
      <i class="pi pi-lock" /> {{ t('document.view.workflow.readonly_notice') }}
    </Message>

    <!-- Start Workflow Form -->
    <div
      v-if="document.writable && !document.route_step && routeModels.length > 0"
      class="doc-wf-start-card"
      data-testid="doc-wf-start-form"
    >
      <div class="doc-wf-start-head">
        <strong>{{ t('document.view.workflow.workflow_start_label') }}</strong>
        <RouterLink v-if="canManage" to="/workflow/manage" class="doc-wf-manage-link">
          {{ t('document.view.workflow.add_more_workflow') }}
        </RouterLink>
      </div>

      <WorkflowPicker
        v-model:selected-id="selectedModelId"
        v-model:picking="pickingModel"
        :models="routeModels"
      />

      <template v-if="!pickingModel && selectedModelId">
        <div v-if="selectedModelHeader" class="wf-header-banner" style="margin-top: 10px;">
          {{ selectedModelHeader }}
        </div>

        <Message
          v-if="selectedModelRequireFiles && fileCount === 0"
          severity="warn"
          :closable="false"
        >
          <i class="pi pi-paperclip" /> {{ t('workflow_error.route_files_required') }}
        </Message>

        <Message v-if="startError" severity="error" closable @close="startError = ''">
          {{ startError }}
        </Message>

        <div v-if="selectedModelUsesDept && userDepartments.length >= 2" class="doc-wf-field">
          <label>
            <i class="pi pi-building" /> {{ t('workflow_center.applicant_department') }}
            <span class="doc-wf-req">*</span>
          </label>
          <Select
            v-model="selectedDeptGroupId"
            :options="deptOptions"
            option-label="label"
            option-value="value"
            :placeholder="t('workflow_center.applicant_department_placeholder')"
            size="small"
          />
        </div>

        <WorkflowFormRenderer
          v-if="selectedModelFields.length > 0"
          v-model="initFormData"
          :fields="selectedModelFields"
          :readonly="false"
        />

        <div class="doc-wf-field">
          <label>
            {{ t('workflow_center.quick_start_description') }}
            <span v-if="selectedModelFields.length === 0" class="doc-wf-req">*</span>
          </label>
          <Textarea
            v-model="workflowDescription"
            rows="3"
            maxlength="4000"
            data-testid="doc-wf-start-desc"
          />
        </div>

        <div v-if="selectedModelFooter" class="wf-footer-banner">{{ selectedModelFooter }}</div>

        <div>
          <Button
            type="button"
            :label="t('document.view.workflow.start_workflow_submit')"
            icon="pi pi-play"
            :loading="starting"
            :disabled="!canStart"
            data-testid="doc-wf-start-submit"
            @click="handleStartWorkflow"
          />
        </div>
      </template>
    </div>

    <!-- Route History Cards -->
    <div v-if="loading && routes.length === 0" class="doc-wf-loading">
      <i class="pi pi-spin pi-spinner" /> {{ t('loading') }}
    </div>

    <div
      v-for="r in routes"
      :key="routeIdOf(r)"
      class="doc-wf-route-card"
      data-testid="doc-wf-route-card"
    >
      <div class="doc-wf-route-head" @click="toggleRouteExpand(routeIdOf(r))">
        <div class="doc-wf-route-title">
          <i :class="expandedRoutes[routeIdOf(r)] ? 'pi pi-chevron-down' : 'pi pi-chevron-right'" />
          <span v-html="renderFullNameHtml(r)" />
          <Tag :value="`v${r.version || r.route_version || 1}`" severity="info" />
          <Tag
            v-if="r.department_name"
            icon="pi pi-building"
            :value="directory.formatGroupDisplay(r.department_name)"
            severity="secondary"
          />
          <Tag
            v-if="r.status"
            :value="t(`workflow_center.status_${r.status.toLowerCase()}`)"
            :severity="statusSeverity(r.status)"
          />
          <span
            v-if="getCurrentStep(r) && getCurrentStep(r)?.target?.type === 'UNASSIGNED'"
            class="wf-unassigned-pill"
          >
            <i class="pi pi-exclamation-triangle" />
            <strong>{{ getCurrentStep(r)?.name }}</strong>
            <span>({{ t('workflow_center.unassigned_badge') }})</span>
          </span>
          <span v-else-if="getCurrentStep(r)" class="wf-current-step-pill">
            <i class="pi pi-play-circle" />
            <strong>{{ getCurrentStep(r)?.name }}</strong>
            <span v-if="getCurrentStep(r)?.target?.name">
              ({{
                getCurrentStep(r)?.target?.type === 'GROUP'
                  ? directory.formatGroupDisplay(getCurrentStep(r)?.target?.name)
                  : directory.formatUserDisplay(getCurrentStep(r)?.target?.name)
              }})
            </span>
          </span>
        </div>

        <div class="doc-wf-route-ops" @click.stop>
          <span v-if="r.creator_name || r.creator_username" class="doc-wf-muted">
            {{ r.creator_name || r.creator_username }}
          </span>
          <Button
            v-if="canMaintainRoute(r)"
            type="button"
            :label="t('edit')"
            icon="pi pi-pencil"
            severity="secondary"
            outlined
            size="small"
            @click="openMaintain(r, $event)"
          />
          <WorkflowExportMenu
            :document-id="document.id"
            :route-id="routeIdOf(r)"
            :has-docx-template="Boolean(r.has_docx_template)"
            :default-append-history="r.docx_append_history !== false"
            :can-export-docx="Boolean(r.can_export_docx)"
            :compact="true"
          />
        </div>

        <div v-if="r.summary_fields && r.summary_fields.length > 0" class="wf-summary-row" style="width: 100%; padding-left: 20px;">
          <span
            v-for="(sf, sIdx) in r.summary_fields"
            :key="sIdx"
            class="wf-summary-chip"
            :title="`${sf.label}: ${sf.value}`"
          >
            <span class="wf-summary-label">{{ sf.label }}:</span> {{ sf.value }}
          </span>
        </div>
      </div>

      <div v-if="expandedRoutes[routeIdOf(r)]" class="doc-wf-route-body">
        <div v-if="r.header" class="wf-header-banner">{{ r.header }}</div>

        <div v-if="r.description" class="doc-wf-desc">
          <div class="doc-wf-desc-lbl">{{ t('workflow_center.quick_start_description') }}</div>
          <div v-html="DOMPurify.sanitize(r.description)" />
        </div>

        <WorkflowFormRenderer
          v-if="r.form_fields && r.form_fields.length > 0"
          :fields="r.form_fields"
          :model-value="r.form_data || {}"
          :readonly="true"
        />

        <WorkflowFlowDiagram
          mode="runtime"
          :initiator="{
            username: r.creator_username,
            name: r.creator_name,
            created_at: r.create_date,
          }"
          :steps="r.steps || []"
          :route-status="r.status"
          style="margin-bottom: 10px;"
        />

        <div class="doc-wf-table-scroll">
          <table class="doc-wf-table">
            <thead>
              <tr>
                <th>{{ t('settings.workflow.edit.type') }}</th>
                <th>{{ t('workflow_center.col_step') }}</th>
                <th>{{ t('workflow_center.detail_target') }}</th>
                <th>{{ t('workflow_center.col_status') }} / {{ t('workflow_center.col_comment') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="step in r.steps"
                :key="step.id"
                :class="{
                  'wf-current-step-row': isCurrentStep(r, step),
                  'wf-skipped-row': step.transition === 'SKIPPED',
                }"
              >
                <td style="white-space: nowrap;">
                  <i :class="step.type === 'ACTIVATE_DELEGATION' ? 'pi pi-user-edit' : (step.type === 'NOTIFY' ? 'pi pi-bell' : (step.type === 'APPROVE' ? 'pi pi-verified' : 'pi pi-check-circle'))" />
                  {{ t(`workflow_type.${step.type}`) }}
                </td>
                <td>
                  <span v-if="isCurrentStep(r, step)" class="wf-current-step-pill" style="margin-right: 4px;">
                    <i class="pi pi-play-circle" /> {{ t('workflow_center.current_step_badge') }}
                  </span>
                  <strong>{{ step.name }}</strong>
                  <Tag
                    v-if="step.parallel_group"
                    severity="info"
                    :value="t(`settings.workflow.edit.parallel_mode_${(step.parallel_mode || 'ALL').toLowerCase()}`)"
                    style="margin-left: 4px;"
                  />
                </td>
                <td>
                  <template v-if="step.type === 'ACTIVATE_DELEGATION' || step.target?.type === 'INITIATOR'">
                    <span class="doc-wf-muted">
                      <i class="pi pi-bolt" /> {{ t('workflow_flow.system_auto_delegation') }}
                    </span>
                  </template>
                  <template v-else-if="step.target?.type === 'USER'">
                    <span v-tooltip.top="directory.getUserTooltip(step.target.name)">
                      <i class="pi pi-user" /> {{ directory.formatUserDisplay(step.target.name) }}
                    </span>
                  </template>
                  <template v-else-if="step.target?.type === 'GROUP'">
                    <span v-tooltip.top="directory.getGroupTooltip(step.target.name)">
                      <i class="pi pi-users" /> {{ directory.formatGroupDisplay(step.target.name) }}
                    </span>
                  </template>
                  <template v-else-if="step.target?.type === 'UNASSIGNED'">
                    <Tag
                      v-if="!step.end_date"
                      severity="danger"
                      icon="pi pi-exclamation-triangle"
                      :value="t('workflow_center.unassigned_badge')"
                    />
                    <span v-else>-</span>
                  </template>

                  <Button
                    v-if="r.status === 'PENDING' && step.can_reassign && editingStepId !== step.id"
                    type="button"
                    :label="t('workflow_reassign.btn_reassign')"
                    icon="pi pi-user-edit"
                    :severity="step.target?.type === 'UNASSIGNED' ? 'warn' : 'secondary'"
                    outlined
                    size="small"
                    style="margin-left: 6px;"
                    @click="startReassign(step)"
                  />

                  <div v-if="step.can_reassign && editingStepId === step.id" class="wf-reassign-box">
                    <Message v-if="reassignError" severity="error" :closable="false">
                      {{ reassignError }}
                    </Message>
                    <UserTargetPicker
                      v-model="reassignTarget"
                      mode="both"
                      :placeholder="t('workflow_reassign.select_target')"
                    />
                    <InputText
                      v-model="reassignReason"
                      maxlength="500"
                      size="small"
                      :placeholder="t('workflow_reassign.reason_placeholder')"
                      style="width: 100%; margin-top: 6px;"
                    />
                    <div style="display: flex; gap: 6px; margin-top: 6px;">
                      <Button
                        type="button"
                        :label="t('save')"
                        size="small"
                        :loading="reassignSubmitting"
                        :disabled="!reassignTarget || !reassignReason.trim()"
                        @click="submitReassign(step)"
                      />
                      <Button
                        type="button"
                        :label="t('cancel')"
                        severity="secondary"
                        outlined
                        size="small"
                        @click="editingStepId = null"
                      />
                    </div>
                  </div>
                </td>
                <td style="white-space: pre-wrap;">
                  <div v-if="step.end_date" class="doc-wf-val-line">
                    <Tag
                      :value="t(`workflow_transition.${step.transition}`)"
                      :severity="statusSeverity(step.transition)"
                    />
                    <span class="doc-wf-muted">{{ formatDateTime(step.end_date) }}</span>
                    <RouterLink
                      v-if="step.validator_username"
                      :to="`/user/${step.validator_username}`"
                      class="doc-wf-validator"
                    >
                      {{ directory.formatUserDisplay(step.validator_username) }}
                    </RouterLink>
                    <Tag
                      v-if="step.delegated_for_username"
                      :value="t('delegation.workflow_badge', { principal: step.delegated_for_name || directory.formatUserDisplay(step.delegated_for_username) })"
                      severity="info"
                      style="margin-left: 4px; font-size: 0.72rem;"
                    />
                  </div>
                  <div v-if="step.comment" class="doc-wf-comment wf-step-comment-text">{{ renderComment(step.comment) }}</div>
                  <WorkflowFormRenderer
                    v-if="step.end_date && step.form_fields && step.form_fields.length > 0"
                    :fields="step.form_fields"
                    :model-value="step.form_data || {}"
                    :readonly="true"
                    :compact="true"
                    style="margin-top: 6px;"
                  />
                  <template v-for="(rl, rIdx) in step.reassign_logs || []" :key="rIdx">
                    <div
                      v-if="rIdx > 0 || step.comment || (step.end_date && step.form_fields && step.form_fields.length > 0)"
                      class="wf-comment-divider"
                    >
                      --
                    </div>
                    <div class="wf-reassign-log" data-testid="wf-reassign-log-item">
                      <div class="wf-reassign-header">
                        [{{ t('workflow_reassign.log_badge') }}] {{ formatCompactDateTime(rl.at) }}
                        <Tag
                          v-if="rl.delegated_for"
                          :value="t('delegation.workflow_badge', { principal: rl.delegated_for_name || directory.formatUserDisplay(rl.delegated_for) })"
                          severity="info"
                          style="margin-left: 4px; font-size: 0.7rem;"
                        />
                      </div>
                      <div class="wf-reassign-route">
                        {{ resolveReassignTargetName(rl.from_type, rl.from_name) }} -> {{ resolveReassignTargetName(rl.to_type, rl.to_name) }}
                      </div>
                      <div v-if="rl.reason" class="wf-reassign-reason">{{ rl.reason }}</div>
                    </div>
                  </template>
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <div v-if="r.footer" class="wf-footer-banner">{{ r.footer }}</div>

        <div v-if="r.can_manage_share" class="wf-share-bar">
          <label class="doc-wf-share-check">
            <Checkbox
              :model-value="Boolean(r.share_token)"
              binary
              :disabled="Boolean(shareTogglingMap[routeIdOf(r)])"
              @update:model-value="handleToggleShare(r)"
            />
            <i class="pi pi-link" />
            <span>{{ t('workflow_share.toggle_label') }}</span>
          </label>
          <div v-if="r.share_token" class="doc-wf-share-row">
            <InputText :model-value="buildRouteSharePdfUrl(r.share_token)" readonly size="small" style="flex: 1;" />
            <Button
              type="button"
              :label="shareCopiedMap[routeIdOf(r)] ? t('workflow_share.copied') : t('workflow_share.copy')"
              :icon="shareCopiedMap[routeIdOf(r)] ? 'pi pi-check' : 'pi pi-copy'"
              severity="secondary"
              outlined
              size="small"
              @click="copyShare(r)"
            />
          </div>
          <div v-if="r.share_token && r.has_docx_template" class="doc-wf-share-mode-row">
            <span class="doc-wf-muted">{{ t('workflow.share_pdf_mode_label') }}:</span>
            <label class="doc-wf-share-radio">
              <input
                type="radio"
                :name="`doc-share-mode-${routeIdOf(r)}`"
                value="STANDARD"
                :checked="(r.share_pdf_mode || 'STANDARD') !== 'TEMPLATE'"
                :disabled="Boolean(shareTogglingMap[routeIdOf(r)])"
                @change="handleUpdateShareOptions(r, 'STANDARD', r.share_append_history ?? true)"
              />
              <span>{{ t('workflow.export_standard_pdf') }}</span>
            </label>
            <label class="doc-wf-share-radio">
              <input
                type="radio"
                :name="`doc-share-mode-${routeIdOf(r)}`"
                value="TEMPLATE"
                :checked="r.share_pdf_mode === 'TEMPLATE'"
                :disabled="Boolean(shareTogglingMap[routeIdOf(r)])"
                @change="handleUpdateShareOptions(r, 'TEMPLATE', r.share_append_history ?? r.docx_append_history ?? true)"
              />
              <span>{{ t('workflow.export_template_pdf') }}</span>
            </label>
            <label v-if="r.share_pdf_mode === 'TEMPLATE'" class="doc-wf-share-radio">
              <Checkbox
                :model-value="r.share_append_history !== false"
                binary
                :disabled="Boolean(shareTogglingMap[routeIdOf(r)])"
                @update:model-value="(v: boolean) => handleUpdateShareOptions(r, 'TEMPLATE', Boolean(v))"
              />
              <span>{{ t('workflow.export_append_history_opt') }}</span>
            </label>
          </div>
        </div>
      </div>
    </div>

    <!-- Cancel Active Workflow Dialog -->
    <Dialog
      v-model:visible="cancelDialogOpen"
      modal
      :header="t('document.view.workflow.cancel_workflow_title')"
      :style="{ width: '32rem', maxWidth: '94vw' }"
    >
      <div style="display: flex; flex-direction: column; gap: 8px;">
        <p style="margin: 0;">{{ t('document.view.workflow.cancel_workflow_message') }}</p>
        <label style="font-size: 0.86rem; font-weight: 600;">
          {{ t('document.view.workflow.cancel_reason_label') }} <span class="doc-wf-req">*</span>
        </label>
        <Textarea
          v-model="cancelReason"
          rows="3"
          maxlength="500"
          :placeholder="t('document.view.workflow.cancel_reason_placeholder')"
        />
      </div>
      <template #footer>
        <Button type="button" :label="t('cancel')" severity="secondary" outlined @click="cancelDialogOpen = false" />
        <Button
          type="button"
          :label="t('ok')"
          severity="danger"
          :loading="cancelling"
          :disabled="!cancelReason.trim()"
          @click="confirmCancel"
        />
      </template>
    </Dialog>

    <WorkflowMaintainDialog
      v-model:visible="maintainOpen"
      :route-id="maintainRouteId"
      @saved="onMaintainSaved"
    />
  </div>
</template>

<style scoped>
.doc-wf-tab {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.doc-wf-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.doc-wf-msg {
  margin: 0;
  font-size: 0.9rem;
  color: var(--fbv-text-muted);
}

.doc-wf-top-btns {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}

.doc-wf-start-card {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 14px;
  border-radius: 8px;
  border: 1px solid var(--fbv-border);
  background: var(--fbv-surface-alt);
}

.doc-wf-start-head {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.doc-wf-manage-link {
  font-size: 0.84rem;
  color: var(--p-primary-color);
  text-decoration: none;
}

.doc-wf-manage-link:hover {
  text-decoration: underline;
}

.doc-wf-field {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.doc-wf-field > label {
  font-size: 0.86rem;
  font-weight: 600;
}

.doc-wf-req {
  color: #dc2626;
}

.doc-wf-loading {
  text-align: center;
  padding: 20px;
  color: var(--fbv-text-muted);
}

.doc-wf-route-card {
  border: 1px solid var(--fbv-border);
  border-radius: 8px;
  overflow: hidden;
  background: var(--fbv-surface-card);
}

.doc-wf-route-head {
  padding: 10px 12px;
  background: var(--fbv-surface-alt);
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  user-select: none;
}

.doc-wf-route-title {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  font-size: 0.9rem;
}

.doc-wf-route-ops {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.doc-wf-route-body {
  padding: 12px;
  border-top: 1px solid var(--fbv-border);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.doc-wf-desc {
  padding: 8px 10px;
  border-radius: 6px;
  background: var(--fbv-surface-alt);
  border: 1px solid var(--fbv-border);
  font-size: 0.88rem;
}

.doc-wf-desc-lbl {
  font-size: 0.78rem;
  font-weight: 600;
  color: var(--fbv-text-muted);
  margin-bottom: 4px;
}

.doc-wf-table-scroll {
  overflow-x: auto;
}

.doc-wf-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.86rem;
}

.doc-wf-table th,
.doc-wf-table td {
  padding: 8px;
  border: 1px solid var(--fbv-border);
  text-align: left;
  vertical-align: top;
}

.doc-wf-table th {
  background: var(--fbv-surface-alt);
  font-weight: 600;
}

.doc-wf-val-line {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.doc-wf-validator {
  color: var(--p-primary-color);
  font-weight: 600;
  text-decoration: none;
}

.doc-wf-comment {
  margin-top: 4px;
  font-style: italic;
}

.doc-wf-muted {
  font-size: 0.82rem;
  color: var(--fbv-text-muted);
}

.doc-wf-share-check {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-weight: 600;
  font-size: 0.86rem;
  cursor: pointer;
}

.doc-wf-share-row {
  display: flex;
  gap: 6px;
  margin-top: 8px;
}

.doc-wf-share-mode-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
  margin-top: 8px;
  font-size: 0.84rem;
}

.doc-wf-share-radio {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  cursor: pointer;
}
</style>

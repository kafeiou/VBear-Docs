<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import DOMPurify from 'dompurify'
import Dialog from 'primevue/dialog'
import Button from 'primevue/button'
import InputText from 'primevue/inputtext'
import { useToast } from 'primevue/usetoast'
import { useConfirm } from 'primevue/useconfirm'
import Textarea from 'primevue/textarea'
import Checkbox from 'primevue/checkbox'
import Tag from 'primevue/tag'
import Message from 'primevue/message'
import {
  buildRouteSharePdfUrl,
  cancelRoute,
  deleteRouteInstance,
  getRouteDetail,
  markRouteNotifiedRead,
  reassignRouteStep,
  toggleRouteShare,
  type RouteDetail,
  type RouteStepDetail,
} from '@/api/workflow'
import { extractApiError } from '@/api/client'
import { formatCompactDateTime, formatDateTime } from '@/utils/format'
import { formatStepComment, translateWorkflowError } from '@/utils/workflowForm'
import { useAuthStore } from '@/stores/auth'
import { useDirectoryStore } from '@/stores/directory'
import { useWorkspaceStore } from '@/stores/workspace'
import UserTargetPicker, { type SelectedTarget } from '@/components/UserTargetPicker.vue'
import WorkflowFormRenderer from './WorkflowFormRenderer.vue'
import WorkflowExportMenu from './WorkflowExportMenu.vue'
import WorkflowFlowDiagram from './WorkflowFlowDiagram.vue'

const props = defineProps<{
  visible: boolean
  routeId: string
  fallbackTitle?: string
}>()

const emit = defineEmits<{
  (e: 'update:visible', value: boolean): void
  (e: 'updated'): void
}>()

const { t } = useI18n()
const toast = useToast()
const confirm = useConfirm()
const router = useRouter()
const authStore = useAuthStore()
const directory = useDirectoryStore()
const workspaceStore = useWorkspaceStore()

const dialogVisible = computed({
  get: () => props.visible,
  set: (v) => emit('update:visible', v),
})

const loading = ref(false)
const errorMsg = ref('')
const detail = ref<RouteDetail | null>(null)

// Inline step reassign
const editingStepId = ref<string | null>(null)
const reassignTarget = ref<SelectedTarget | null>(null)
const reassignReason = ref('')
const reassignError = ref('')
const reassignSubmitting = ref(false)

// Public PDF share
const shareToggling = ref(false)
const shareCopied = ref(false)

// Cancel confirmation dialog
const cancelDialogOpen = ref(false)
const cancelForm = reactive({ comment: '' })
const cancelling = ref(false)

const sanitizedDescription = computed(() =>
  detail.value?.description ? DOMPurify.sanitize(detail.value.description) : '',
)

const shareUrl = computed(() =>
  detail.value?.share_token ? buildRouteSharePdfUrl(detail.value.share_token) : '',
)

function statusSeverity(status?: string): 'success' | 'danger' | 'secondary' | 'info' | 'warn' {
  if (status === 'COMPLETED' || status === 'APPROVED' || status === 'VALIDATED' || status === 'ACTIVATED') return 'success'
  if (status === 'NOTIFIED') return 'info'
  if (status === 'REJECTED') return 'danger'
  if (status === 'CANCELLED' || status === 'SKIPPED') return 'secondary'
  return 'warn'
}

function isCurrentStep(step: RouteStepDetail): boolean {
  if (!detail.value || detail.value.status !== 'PENDING' || step.end_date) return false
  const firstOpen = detail.value.steps.find((s) => !s.end_date)
  if (!firstOpen) return false
  if (firstOpen.id === step.id) return true
  return Boolean(firstOpen.parallel_group && firstOpen.parallel_group === step.parallel_group)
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

async function loadDetail() {
  if (!props.routeId) return
  loading.value = true
  errorMsg.value = ''
  editingStepId.value = null
  shareCopied.value = false
  try {
    await directory.ensureLoaded()
    detail.value = await getRouteDetail(props.routeId)
    if (detail.value?.steps?.some((s) => s.type === 'NOTIFY' && s.end_date)) {
      markRouteNotifiedRead(props.routeId)
        .then(async (res) => {
          if (res.updated > 0) {
            detail.value = await getRouteDetail(props.routeId)
            emit('updated')
          }
        })
        .catch(() => {})
    }
  } catch (err) {
    errorMsg.value = extractApiError(err).message || t('workflow_center.load_error')
  } finally {
    loading.value = false
  }
}

function confirmDeleteRoute() {
  const id = detail.value?.route_id || detail.value?.id || props.routeId
  if (!id || !authStore.isDirectAdmin) return
  confirm.require({
    header: t('workflow_center.delete_route_confirm_title'),
    message: t('workflow_center.delete_route_confirm_message'),
    icon: 'pi pi-exclamation-triangle',
    acceptLabel: t('delete'),
    rejectLabel: t('cancel'),
    acceptClass: 'p-button-danger',
    accept: async () => {
      try {
        await deleteRouteInstance(id)
        toast.add({
          severity: 'success',
          summary: t('delete'),
          detail: t('workflow_center.delete_route_success'),
          life: 3000,
        })
        await workspaceStore.refreshWorkflowBadge()
        emit('updated')
        dialogVisible.value = false
      } catch (err) {
        toast.add({
          severity: 'error',
          summary: t('delete'),
          detail: extractApiError(err).message,
          life: 5000,
        })
      }
    },
  })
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
    await Promise.all([loadDetail(), workspaceStore.refreshWorkflowBadge()])
    emit('updated')
  } catch (err) {
    reassignError.value = translateWorkflowError(err, 'workflow_reassign.error', t)
  } finally {
    reassignSubmitting.value = false
  }
}

async function handleToggleShare() {
  if (!detail.value || shareToggling.value) return
  const rId = detail.value.route_id || detail.value.id || props.routeId
  const nextEnabled = !detail.value.share_token
  shareToggling.value = true
  shareCopied.value = false
  try {
    const resp = await toggleRouteShare(rId, nextEnabled, {
      pdfMode: (detail.value.share_pdf_mode === 'TEMPLATE' ? 'TEMPLATE' : 'STANDARD'),
      appendHistory: detail.value.share_append_history ?? detail.value.docx_append_history ?? true,
    })
    detail.value.share_token = resp.share_token || ''
    if (resp.share_pdf_mode) detail.value.share_pdf_mode = resp.share_pdf_mode
    if (resp.share_append_history !== undefined) detail.value.share_append_history = resp.share_append_history
  } catch (err) {
    errorMsg.value = extractApiError(err).message
  } finally {
    shareToggling.value = false
  }
}

async function handleUpdateShareOptions(pdfMode: 'STANDARD' | 'TEMPLATE', appendHistory: boolean) {
  if (!detail.value || !detail.value.share_token || shareToggling.value) return
  const rId = detail.value.route_id || detail.value.id || props.routeId
  shareToggling.value = true
  try {
    const resp = await toggleRouteShare(rId, true, { pdfMode, appendHistory })
    detail.value.share_pdf_mode = resp.share_pdf_mode || pdfMode
    detail.value.share_append_history = resp.share_append_history ?? appendHistory
    toast.add({ severity: 'success', summary: t('workflow.share_options_updated'), life: 3000 })
  } catch (err) {
    errorMsg.value = extractApiError(err).message
  } finally {
    shareToggling.value = false
  }
}

async function copyShareLink() {
  if (!shareUrl.value) return
  try {
    await navigator.clipboard.writeText(shareUrl.value)
    shareCopied.value = true
  } catch {
    // Ignore clipboard rejection
  }
}

function openCancelDialog() {
  cancelForm.comment = ''
  cancelDialogOpen.value = true
}

async function confirmCancel() {
  if (!detail.value?.document_id || !cancelForm.comment.trim() || cancelling.value) return
  cancelling.value = true
  try {
    await cancelRoute(detail.value.document_id, cancelForm.comment.trim())
    cancelDialogOpen.value = false
    await Promise.all([loadDetail(), workspaceStore.refreshWorkflowBadge()])
    emit('updated')
  } catch (err) {
    errorMsg.value = translateWorkflowError(err, 'workflow_center.load_error', t)
  } finally {
    cancelling.value = false
  }
}

function goToDocument() {
  if (!detail.value?.document_id) return
  dialogVisible.value = false
  void router.push({
    name: 'workflow-document-view-tab',
    params: { id: detail.value.document_id, tab: 'workflow' },
  })
}

watch(
  () => [props.visible, props.routeId],
  ([vis]) => {
    if (vis) void loadDetail()
  },
)
</script>

<template>
  <Dialog
    v-model:visible="dialogVisible"
    modal
    :style="{ width: '64rem', maxWidth: '96vw' }"
    data-testid="wf-detail-dialog"
  >
    <template #header>
      <div class="dt-head">
        <i class="pi pi-sitemap" style="color: var(--p-primary-color);" />
        <strong>{{ detail?.document_title || fallbackTitle || '' }}</strong>
        <template v-if="detail">
          <span class="dt-muted">{{ detail.route_name }}</span>
          <Tag :value="`v${detail.route_version || 1}`" severity="info" />
          <Tag
            :value="t(`workflow_center.status_${detail.status.toLowerCase()}`)"
            :severity="statusSeverity(detail.status)"
          />
        </template>
      </div>
    </template>

    <div v-if="loading" class="dt-loading">
      <i class="pi pi-spin pi-spinner" /> {{ t('loading') }}
    </div>

    <Message v-else-if="errorMsg" severity="error" :closable="false">
      {{ errorMsg }}
    </Message>

    <div v-else-if="detail" class="dt-body">
      <div v-if="detail.header" class="wf-header-banner">{{ detail.header }}</div>

      <div class="dt-meta">
        <span>
          <strong>{{ t('workflow_center.col_initiator') }}:</strong>
          {{ detail.creator_name || detail.creator_username || '-' }}
        </span>
        <span v-if="detail.department_name">
          <strong>{{ t('workflow_center.applicant_department') }}:</strong>
          <Tag :value="directory.formatGroupDisplay(detail.department_name)" severity="info" />
        </span>
        <span>
          <strong>{{ t('workflow_center.col_date') }}:</strong>
          {{ formatDateTime(detail.create_date) }}
        </span>
      </div>

      <div v-if="sanitizedDescription" class="dt-desc-box">
        <div class="dt-desc-label">{{ t('workflow_center.quick_start_description') }}</div>
        <div v-html="sanitizedDescription" />
      </div>

      <WorkflowFormRenderer
        v-if="detail.form_fields && detail.form_fields.length > 0"
        :fields="detail.form_fields"
        :model-value="detail.form_data || {}"
        :readonly="true"
      />

      <!-- Visual Flowchart Diagram -->
      <WorkflowFlowDiagram
        mode="runtime"
        :initiator="{
          username: detail.creator_username,
          name: detail.creator_name,
          created_at: detail.create_date,
        }"
        :steps="detail.steps"
        :route-status="detail.status"
      />

      <!-- Steps Timeline Table -->
      <div class="dt-table-scroll">
        <table class="dt-table">
          <thead>
            <tr>
              <th style="width: 36px;">#</th>
              <th>{{ t('workflow_center.col_step') }}</th>
              <th>{{ t('workflow_center.detail_target') }}</th>
              <th>{{ t('workflow_center.detail_reviewer') }}</th>
              <th>{{ t('workflow_center.col_status') }}</th>
              <th>{{ t('workflow_center.col_date') }}</th>
              <th>{{ t('workflow_center.col_comment') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="(s, idx) in detail.steps"
              :key="s.id"
              :class="{
                'wf-current-step-row': isCurrentStep(s),
                'wf-skipped-row': s.transition === 'SKIPPED',
              }"
            >
              <td>{{ idx + 1 }}</td>
              <td>
                <span v-if="isCurrentStep(s)" class="wf-current-step-pill" style="margin-right: 4px;">
                  <i class="pi pi-play-circle" /> {{ t('workflow_center.current_step_badge') }}
                </span>
                <strong>{{ s.name }}</strong>
                <span class="dt-muted"> ({{ t(`workflow_type.${s.type}`) }})</span>
              </td>
              <td>
                <template v-if="s.type === 'ACTIVATE_DELEGATION' || s.target?.type === 'INITIATOR'">
                  <span class="dt-muted">
                    <i class="pi pi-bolt dt-ico" /> {{ t('workflow_flow.system_auto_delegation') }}
                  </span>
                </template>
                <template v-else-if="s.target?.type === 'USER'">
                  <span v-tooltip.top="directory.getUserTooltip(s.target.name)">
                    <i class="pi pi-user dt-ico" /> {{ directory.formatUserDisplay(s.target.name) }}
                  </span>
                </template>
                <template v-else-if="s.target?.type === 'GROUP'">
                  <span v-tooltip.top="directory.getGroupTooltip(s.target.name)">
                    <i class="pi pi-users dt-ico" /> {{ directory.formatGroupDisplay(s.target.name) }}
                  </span>
                </template>
                <template v-else-if="s.target?.type === 'UNASSIGNED'">
                  <Tag
                    v-if="!s.end_date"
                    severity="danger"
                    icon="pi pi-exclamation-triangle"
                    :value="t('workflow_center.unassigned_badge')"
                  />
                  <span v-else>-</span>
                </template>
                <span v-else>{{ s.target?.name || '-' }}</span>

                <!-- Admin/Manager Reassign trigger -->
                <Button
                  v-if="detail.status === 'PENDING' && s.can_reassign && editingStepId !== s.id"
                  type="button"
                  :label="t('workflow_reassign.btn_reassign')"
                  icon="pi pi-user-edit"
                  :severity="s.target?.type === 'UNASSIGNED' ? 'warn' : 'secondary'"
                  outlined
                  size="small"
                  style="margin-left: 6px;"
                  data-testid="wf-detail-reassign-btn"
                  @click="startReassign(s)"
                />

                <div v-if="s.can_reassign && editingStepId === s.id" class="wf-reassign-box">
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
                  <div class="dt-reassign-ops">
                    <Button
                      type="button"
                      :label="t('save')"
                      size="small"
                      :loading="reassignSubmitting"
                      :disabled="!reassignTarget || !reassignReason.trim()"
                      @click="submitReassign(s)"
                    />
                    <Button
                      type="button"
                      :label="t('cancel')"
                      severity="secondary"
                      outlined
                      size="small"
                      :disabled="reassignSubmitting"
                      @click="editingStepId = null"
                    />
                  </div>
                </div>
              </td>
              <td>
                <span
                  v-if="s.validator_username"
                  v-tooltip.top="directory.getUserTooltip(s.validator_username)"
                >
                  {{ directory.formatUserDisplay(s.validator_username) }}
                  <Tag
                    v-if="s.delegated_for_username"
                    :value="t('delegation.workflow_badge', { principal: s.delegated_for_name || directory.formatUserDisplay(s.delegated_for_username) })"
                    severity="info"
                    style="margin-left: 4px; font-size: 0.72rem;"
                  />
                </span>
                <span v-else>-</span>
              </td>
              <td>
                <Tag
                  :value="t(`workflow_center.status_${(s.transition || 'PENDING').toLowerCase()}`)"
                  :severity="statusSeverity(s.transition || 'PENDING')"
                />
              </td>
              <td>{{ s.end_date ? formatDateTime(s.end_date) : '-' }}</td>
              <td class="dt-comment-cell">
                <div v-if="s.comment" class="wf-step-comment-text">{{ renderComment(s.comment) }}</div>
                <WorkflowFormRenderer
                  v-if="s.end_date && s.form_fields && s.form_fields.length > 0"
                  :fields="s.form_fields"
                  :model-value="s.form_data || {}"
                  :readonly="true"
                  :compact="true"
                  style="margin-top: 6px;"
                />
                <template v-for="(rl, rIdx) in s.reassign_logs || []" :key="rIdx">
                  <div
                    v-if="rIdx > 0 || s.comment || (s.end_date && s.form_fields && s.form_fields.length > 0)"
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
                <span
                  v-if="
                    !s.comment
                    && (!s.end_date || !s.form_fields || s.form_fields.length === 0)
                    && (!s.reassign_logs || s.reassign_logs.length === 0)
                  "
                >
                  -
                </span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <div v-if="detail.footer" class="wf-footer-banner">{{ detail.footer }}</div>

      <!-- Public PDF Share Toggle (Completed Routes) -->
      <div v-if="detail.can_manage_share" class="wf-share-bar" data-testid="wf-detail-share-bar">
        <label class="dt-share-check">
          <Checkbox
            :model-value="Boolean(detail.share_token)"
            binary
            :disabled="shareToggling"
            @update:model-value="handleToggleShare"
          />
          <i class="pi pi-link" />
          <span>{{ t('workflow_share.toggle_label') }}</span>
        </label>
        <div v-if="detail.share_token" class="dt-share-url-row">
          <InputText :model-value="shareUrl" readonly size="small" style="flex: 1;" />
          <Button
            type="button"
            :label="shareCopied ? t('workflow_share.copied') : t('workflow_share.copy')"
            :icon="shareCopied ? 'pi pi-check' : 'pi pi-copy'"
            severity="secondary"
            outlined
            size="small"
            @click="copyShareLink"
          />
        </div>
        <div
          v-if="detail.share_token && detail.has_docx_template"
          class="dt-share-mode-row"
        >
          <span class="dt-muted">{{ t('workflow.share_pdf_mode_label') }}:</span>
          <label class="dt-share-radio">
            <input
              type="radio"
              :name="`share-mode-${detail.route_id || detail.id}`"
              value="STANDARD"
              :checked="(detail.share_pdf_mode || 'STANDARD') !== 'TEMPLATE'"
              :disabled="shareToggling"
              @change="handleUpdateShareOptions('STANDARD', detail.share_append_history ?? true)"
            />
            <span>{{ t('workflow.export_standard_pdf') }}</span>
          </label>
          <label class="dt-share-radio">
            <input
              type="radio"
              :name="`share-mode-${detail.route_id || detail.id}`"
              value="TEMPLATE"
              :checked="detail.share_pdf_mode === 'TEMPLATE'"
              :disabled="shareToggling"
              @change="handleUpdateShareOptions('TEMPLATE', detail.share_append_history ?? detail.docx_append_history ?? true)"
            />
            <span>{{ t('workflow.export_template_pdf') }}</span>
          </label>
          <label v-if="detail.share_pdf_mode === 'TEMPLATE'" class="dt-share-radio">
            <Checkbox
              :model-value="detail.share_append_history !== false"
              binary
              :disabled="shareToggling"
              @update:model-value="(v: boolean) => handleUpdateShareOptions('TEMPLATE', Boolean(v))"
            />
            <span>{{ t('workflow.export_append_history_opt') }}</span>
          </label>
        </div>
      </div>
    </div>

    <template #footer>
      <div class="dt-footer">
        <div class="dt-footer-left">
          <WorkflowExportMenu
            v-if="detail && detail.document_id"
            :document-id="detail.document_id"
            :route-id="detail.route_id || detail.id || routeId"
            :has-docx-template="Boolean(detail.has_docx_template)"
            :default-append-history="detail.docx_append_history !== false"
            :can-export-docx="Boolean(detail.can_export_docx)"
          />
          <Button
            v-if="detail?.can_cancel"
            type="button"
            :label="t('document.view.workflow.cancel_workflow')"
            icon="pi pi-ban"
            severity="danger"
            outlined
            size="small"
            data-testid="wf-detail-cancel-btn"
            @click="openCancelDialog"
          />
          <Button
            v-if="detail && authStore.isDirectAdmin"
            type="button"
            :label="t('workflow_center.btn_delete_route')"
            icon="pi pi-trash"
            severity="danger"
            size="small"
            data-testid="wf-detail-delete-btn"
            @click="confirmDeleteRoute"
          />
        </div>
        <div class="dt-footer-right">
          <Button
            v-if="detail?.document_readable"
            type="button"
            :label="t('workflow_center.btn_open_doc')"
            icon="pi pi-external-link"
            size="small"
            @click="goToDocument"
          />
          <Button
            type="button"
            :label="t('close')"
            severity="secondary"
            outlined
            size="small"
            @click="dialogVisible = false"
          />
        </div>
      </div>
    </template>
  </Dialog>

  <!-- Cancel Confirmation Modal (Mandatory Reason) -->
  <Dialog
    v-model:visible="cancelDialogOpen"
    modal
    :header="t('document.view.workflow.cancel_workflow_title')"
    :style="{ width: '32rem', maxWidth: '94vw' }"
    data-testid="wf-cancel-dialog"
  >
    <div class="dt-cancel-stack">
      <p style="margin: 0;">{{ t('document.view.workflow.cancel_workflow_message') }}</p>
      <label class="dt-cancel-lbl">
        {{ t('document.view.workflow.cancel_reason_label') }} <span style="color: #dc2626;">*</span>
      </label>
      <Textarea
        v-model="cancelForm.comment"
        rows="3"
        maxlength="500"
        :placeholder="t('document.view.workflow.cancel_reason_placeholder')"
        data-testid="wf-cancel-reason-input"
      />
    </div>
    <template #footer>
      <Button type="button" :label="t('cancel')" severity="secondary" outlined @click="cancelDialogOpen = false" />
      <Button
        type="button"
        :label="t('ok')"
        severity="danger"
        :loading="cancelling"
        :disabled="!cancelForm.comment.trim()"
        data-testid="wf-cancel-confirm-btn"
        @click="confirmCancel"
      />
    </template>
  </Dialog>
</template>

<style scoped>
.dt-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.dt-muted {
  color: var(--fbv-text-muted);
  font-size: 0.84rem;
}

.dt-loading {
  text-align: center;
  padding: 28px;
  color: var(--fbv-text-muted);
}

.dt-body {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.dt-meta {
  display: flex;
  align-items: center;
  gap: 14px;
  flex-wrap: wrap;
  font-size: 0.85rem;
  color: var(--fbv-text-muted);
}

.dt-desc-box {
  padding: 10px 12px;
  border-radius: 6px;
  border: 1px solid var(--fbv-border);
  background: var(--fbv-surface-alt);
  font-size: 0.9rem;
}

.dt-desc-label {
  font-size: 0.78rem;
  font-weight: 600;
  color: var(--fbv-text-muted);
  margin-bottom: 4px;
}

.dt-table-scroll {
  overflow-x: auto;
}

.dt-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.86rem;
}

.dt-table th,
.dt-table td {
  padding: 8px;
  border: 1px solid var(--fbv-border);
  text-align: left;
  vertical-align: top;
}

.dt-table th {
  background: var(--fbv-surface-alt);
  font-weight: 600;
}

.dt-ico {
  font-size: 0.82rem;
  color: var(--p-primary-color);
  margin-right: 3px;
}

.dt-comment-cell {
  white-space: pre-wrap;
  word-break: break-word;
  min-width: 180px;
}

.dt-reassign-ops {
  display: flex;
  gap: 6px;
  margin-top: 6px;
}

.dt-share-check {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-weight: 600;
  font-size: 0.88rem;
  cursor: pointer;
}

.dt-share-url-row {
  display: flex;
  gap: 6px;
  margin-top: 8px;
}

.dt-footer {
  width: 100%;
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.dt-footer-left,
.dt-footer-right {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.dt-cancel-stack {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.dt-cancel-lbl {
  font-size: 0.86rem;
  font-weight: 600;
}

.dt-share-mode-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
  margin-top: 8px;
  font-size: 0.84rem;
}

.dt-share-radio {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  cursor: pointer;
}
</style>

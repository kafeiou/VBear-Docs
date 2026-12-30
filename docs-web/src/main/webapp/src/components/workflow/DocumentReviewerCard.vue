<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useToast } from 'primevue/usetoast'
import { useConfirm } from 'primevue/useconfirm'
import Button from 'primevue/button'
import Textarea from 'primevue/textarea'
import Tag from 'primevue/tag'
import Message from 'primevue/message'
import Dialog from 'primevue/dialog'
import RadioButton from 'primevue/radiobutton'
import Select from 'primevue/select'
import {
  getDocumentRoutes,
  validateRouteStep,
  type ActiveRouteStep,
} from '@/api/workflow'
import { uploadFile } from '@/api/file'
import { impersonateUser } from '@/api/user'
import { extractApiError } from '@/api/client'
import { useAuthStore } from '@/stores/auth'
import { useDirectoryStore } from '@/stores/directory'
import { useWorkspaceStore } from '@/stores/workspace'
import {
  hydrateFormData,
  serializeFormData,
  translateWorkflowError,
  validateWorkflowForm,
} from '@/utils/workflowForm'
import WorkflowFormRenderer from './WorkflowFormRenderer.vue'

interface ReturnCandidate {
  id: string
  stepNum: number
  name: string
  targetName: string
}

const props = defineProps<{
  documentId: string
  routeStep: ActiveRouteStep
  routeSteps?: ActiveRouteStep[]
}>()

const emit = defineEmits<{
  (e: 'select-step', step: ActiveRouteStep): void
  (
    e: 'validated',
    payload: {
      readable: boolean
      route_step?: ActiveRouteStep | null
      route_steps?: ActiveRouteStep[]
    },
  ): void
  (e: 'files-uploaded'): void
}>()

const { t } = useI18n()
const toast = useToast()
const confirm = useConfirm()
const authStore = useAuthStore()
const directory = useDirectoryStore()
const workspaceStore = useWorkspaceStore()

const workflowComment = ref('')
const stepFormData = ref<Record<string, unknown>>({})
const routeFormData = ref<Record<string, unknown>>({})
const stepUploading = ref(false)
const submitting = ref(false)
const errorMsg = ref('')
const fileInputRef = ref<HTMLInputElement | null>(null)
const selectedDelegatedForUserId = ref('')

// Reject modal state
const rejectDialogOpen = ref(false)
const returnCandidates = ref<ReturnCandidate[]>([])
const rejectModel = reactive({
  returnToStepId: '',
  comment: '',
})

const hasParallelSteps = computed(() => (props.routeSteps?.length || 0) > 1)

const hasMultipleDelegatedCandidates = computed(() =>
  Boolean(props.routeStep?.is_delegated && (props.routeStep.delegated_candidates?.length || 0) > 1),
)

const delegatedCandidateOptions = computed(() =>
  (props.routeStep?.delegated_candidates || []).map((c) => ({
    value: c.user_id,
    label: c.name ? `${c.name} (${c.username})` : directory.formatUserDisplay(c.username),
  })),
)

const activeDelegatedCandidate = computed(() => {
  const candidates = props.routeStep?.delegated_candidates || []
  if (candidates.length > 0) {
    return candidates.find((c) => c.user_id === selectedDelegatedForUserId.value) || candidates[0]
  }
  return null
})

const activeDelegatedPrincipalLabel = computed(() => {
  if (activeDelegatedCandidate.value) {
    const c = activeDelegatedCandidate.value
    return c.name ? `${c.name} (${c.username})` : directory.formatUserDisplay(c.username)
  }
  return props.routeStep?.delegated_for_name
    || directory.formatUserDisplay(props.routeStep?.delegated_for_username)
})

const canImpersonateStepTarget = computed(() =>
  Boolean(
    props.routeStep?.is_proxy
    && authStore.isDirectAdmin
    && props.routeStep.target?.type === 'USER'
    && props.routeStep.target?.name
    && props.routeStep.target.name !== 'UNASSIGNED',
  ),
)

function onImpersonateStepTarget() {
  const targetUsername = props.routeStep?.target?.name
  if (!canImpersonateStepTarget.value || !targetUsername) return
  const targetLabel = directory.getUserTooltip(targetUsername)
  confirm.require({
    header: t('settings.user.edit.impersonate_confirm_title'),
    message: t('settings.user.edit.impersonate_confirm_message', { target: targetLabel }),
    acceptLabel: t('settings.user.edit.impersonate_btn'),
    rejectLabel: t('cancel'),
    acceptClass: 'p-button-warn',
    accept: async () => {
      try {
        await impersonateUser(targetUsername)
        window.location.reload()
      } catch (err) {
        toast.add({
          severity: 'error',
          summary: t('settings.user.edit.impersonate_error_title'),
          detail: extractApiError(err).message,
          life: 5000,
        })
      }
    },
  })
}

function syncFromStep(step: ActiveRouteStep | undefined) {
  workflowComment.value = ''
  errorMsg.value = ''
  selectedDelegatedForUserId.value =
    step?.delegated_for_user_id || step?.delegated_candidates?.[0]?.user_id || ''
  if (step?.form_fields && step.form_fields.length > 0) {
    stepFormData.value = hydrateFormData(step.form_fields, {})
  } else {
    stepFormData.value = {}
  }
  if (step?.editable_route_fields && step.editable_route_fields.length > 0) {
    routeFormData.value = hydrateFormData(step.editable_route_fields, step.route_form_data || {})
  } else {
    routeFormData.value = {}
  }
}

watch(
  () => props.routeStep,
  (step) => {
    syncFromStep(step)
  },
  { immediate: true },
)

function targetLabel(target?: { type: string; name: string }): string {
  if (!target) return ''
  if (target.type === 'UNASSIGNED') return t('workflow_center.unassigned_badge')
  if (target.type === 'GROUP') return directory.formatGroupDisplay(target.name)
  return directory.formatUserDisplay(target.name)
}

function parallelStepButtonLabel(ps: ActiveRouteStep): string {
  const base = targetLabel(ps.target)
  if (!ps.is_delegated) return base
  const pLabel = ps.delegated_for_name || directory.formatUserDisplay(ps.delegated_for_username)
  return `${base} [${t('delegation.workflow_badge', { principal: pLabel })}]`
}

function triggerStepUpload() {
  fileInputRef.value?.click()
}

async function onStepFilesChosen(ev: Event) {
  const input = ev.target as HTMLInputElement
  const files = input.files ? Array.from(input.files) : []
  input.value = ''
  if (files.length === 0) return
  stepUploading.value = true
  errorMsg.value = ''
  try {
    for (const file of files) {
      await uploadFile(file, { documentId: props.documentId })
    }
    emit('files-uploaded')
    toast.add({
      severity: 'success',
      summary: t('document.view.workflow_upload_file'),
      detail: `${files.length}`,
      life: 2500,
    })
  } catch (err) {
    errorMsg.value = extractApiError(err).message || t('document.view.workflow_upload_error')
  } finally {
    stepUploading.value = false
  }
}

async function submitTransition(
  transition: 'VALIDATED' | 'APPROVED' | 'REJECTED',
  commentText: string,
  returnToStepId: string | null,
) {
  errorMsg.value = ''
  const step = props.routeStep
  if (step.is_proxy && !commentText.trim()) {
    errorMsg.value = t('workflow_error.proxy_comment_required')
    return
  }

  const stepFields = step.form_fields || []
  const routeEditFields = step.editable_route_fields || []
  if (transition !== 'REJECTED' && stepFields.length > 0) {
    const err = validateWorkflowForm(stepFields, stepFormData.value, t)
    if (err) {
      errorMsg.value = err
      return
    }
  }
  if (transition !== 'REJECTED' && routeEditFields.length > 0) {
    const err = validateWorkflowForm(routeEditFields, routeFormData.value, t)
    if (err) {
      errorMsg.value = err
      return
    }
  }

  submitting.value = true
  try {
    const payload: Parameters<typeof validateRouteStep>[0] = {
      documentId: props.documentId,
      transition,
      comment: commentText,
      stepId: step.id,
    }
    if (step.is_delegated && selectedDelegatedForUserId.value) {
      payload.delegatedForUserId = selectedDelegatedForUserId.value
    }
    if (returnToStepId) payload.returnToStepId = returnToStepId
    if (stepFields.length > 0) {
      payload.formData = serializeFormData(stepFields, stepFormData.value)
    }
    if (transition !== 'REJECTED' && routeEditFields.length > 0) {
      payload.routeFormData = serializeFormData(routeEditFields, routeFormData.value)
    }
    const data = await validateRouteStep(payload)
    await workspaceStore.refreshWorkflowBadge()
    toast.add({
      severity: 'success',
      summary: t('document.view.workflow_validated_title'),
      detail: t('document.view.workflow_validated_message'),
      life: 3500,
    })
    emit('validated', {
      readable: data.readable !== false,
      route_step: data.route_step || null,
      route_steps: data.route_steps || (data.route_step ? [data.route_step] : []),
    })
  } catch (err) {
    errorMsg.value = translateWorkflowError(err, 'workflow_center.quick_start_error', t, stepFields)
  } finally {
    submitting.value = false
  }
}

async function onActionClick(transition: 'VALIDATED' | 'APPROVED' | 'REJECTED') {
  if (transition !== 'REJECTED') {
    await submitTransition(transition, workflowComment.value, null)
    return
  }

  // Always open rejection confirmation modal & compute valid earlier steps (excluding USER steps targeting self / delegated principal)
  const currentUsername = authStore.user?.username || ''
  const delegatedPrincipalUsername = props.routeStep.is_delegated
    ? (activeDelegatedCandidate.value?.username || props.routeStep.delegated_for_username || '')
    : ''
  const excludedSelfUsernames = new Set<string>(
    [currentUsername, delegatedPrincipalUsername].filter(Boolean),
  )
  const candidates: ReturnCandidate[] = []
  try {
    const routes = await getDocumentRoutes(props.documentId)
    const active = routes.find((r) => r.status === 'PENDING')
    if (active?.steps) {
      let lastRejectIdx = -1
      let curIdx = -1
      for (let i = 0; i < active.steps.length; i++) {
        const s = active.steps[i]
        if (s.id === props.routeStep.id) {
          curIdx = i
          break
        }
        if (s.transition === 'REJECTED') {
          lastRejectIdx = i
        }
      }
      for (let j = lastRejectIdx + 1; j < curIdx; j++) {
        const cand = active.steps[j]
        if (!cand.end_date || cand.type === 'NOTIFY' || cand.type === 'ACTIVATE_DELEGATION') continue
        if (cand.target?.type === 'USER' && excludedSelfUsernames.has(cand.target.name)) {
          continue
        }
        candidates.push({
          id: cand.id,
          stepNum: j - lastRejectIdx,
          name: cand.name,
          targetName: cand.target?.name ? targetLabel(cand.target) : '',
        })
      }
    }
  } catch {
    // Fallback to terminate-only if route list fails
  }

  returnCandidates.value = candidates
  rejectModel.returnToStepId = ''
  rejectModel.comment = workflowComment.value
  rejectDialogOpen.value = true
}

async function confirmReject() {
  if (!rejectModel.comment.trim() || submitting.value) return
  rejectDialogOpen.value = false
  await submitTransition('REJECTED', rejectModel.comment.trim(), rejectModel.returnToStepId || null)
}
</script>

<template>
  <div class="rev-card" data-testid="doc-reviewer-card">
    <div class="rev-header">
      <i class="pi pi-sitemap" style="color: var(--p-primary-color);" />
      <span>{{ t('document.view.workflow_current') }}</span>
    </div>

    <!-- Parallel Batch Switcher -->
    <div v-if="hasParallelSteps" class="rev-parallel-box">
      <div class="rev-muted-sm">
        <i class="pi pi-share-alt" />
        {{
          t('document.view.workflow_parallel_batch', {
            count: routeSteps?.length || 0,
            mode: routeStep.parallel_mode || 'ALL',
          })
        }}
      </div>
      <div class="rev-parallel-btns">
        <Button
          v-for="ps in routeSteps"
          :key="ps.id"
          type="button"
          :label="parallelStepButtonLabel(ps)"
          size="small"
          :severity="ps.id === routeStep.id ? 'primary' : 'secondary'"
          :outlined="ps.id !== routeStep.id"
          @click="emit('select-step', ps)"
        />
      </div>
    </div>

    <div class="rev-step-info">
      <div class="rev-step-name">{{ routeStep.name }}</div>
      <div class="rev-step-meta">
        <span>
          <i :class="routeStep.type === 'APPROVE' ? 'pi pi-verified' : 'pi pi-check-circle'" />
          {{ t(`workflow_type.${routeStep.type}`) }}
        </span>
        <Tag
          v-if="routeStep.target?.type === 'UNASSIGNED'"
          severity="danger"
          icon="pi pi-exclamation-triangle"
          :value="t('workflow_center.unassigned_badge')"
        />
        <Tag
          v-else-if="routeStep.target"
          severity="secondary"
          :icon="routeStep.target.type === 'GROUP' ? 'pi pi-users' : 'pi pi-user'"
          :value="targetLabel(routeStep.target)"
        />
      </div>
    </div>

    <!-- Workflow-Scoped Delegated Signing Banner -->
    <Message
      v-if="routeStep.is_delegated"
      severity="info"
      :closable="false"
      data-testid="rev-delegated-banner"
    >
      <div class="rev-delegated-banner-body">
        <div>
          <strong>
            <i class="pi pi-user-edit" />
            {{ t('delegation.signing_as_delegate_banner', { principal: activeDelegatedPrincipalLabel }) }}
          </strong>
        </div>
        <div v-if="hasMultipleDelegatedCandidates" class="rev-delegated-picker">
          <label class="rev-delegated-picker-lbl">
            {{ t('delegation.select_delegated_principal_label') }}
          </label>
          <Select
            v-model="selectedDelegatedForUserId"
            :options="delegatedCandidateOptions"
            option-label="label"
            option-value="value"
            size="small"
            fluid
            data-testid="rev-delegated-principal-select"
          />
        </div>
      </div>
    </Message>

    <template v-if="routeStep.transitionable">
      <!-- Step-Scoped File Upload -->
      <div v-if="routeStep.allow_upload" class="rev-upload-box">
        <Button
          type="button"
          :label="t('document.view.workflow_upload_file')"
          icon="pi pi-upload"
          severity="info"
          outlined
          size="small"
          style="width: 100%;"
          :loading="stepUploading"
          data-testid="rev-step-upload-btn"
          @click="triggerStepUpload"
        />
        <input
          ref="fileInputRef"
          type="file"
          multiple
          style="display: none;"
          @change="onStepFilesChosen"
        />
        <div v-if="routeStep.require_upload" class="rev-warn-sm">
          <i class="pi pi-exclamation-circle" /> {{ t('document.view.workflow_upload_required_hint') }}
        </div>
      </div>

      <!-- Editable Main Route Fields for this Stage -->
      <WorkflowFormRenderer
        v-if="routeStep.editable_route_fields && routeStep.editable_route_fields.length > 0"
        v-model="routeFormData"
        :fields="routeStep.editable_route_fields"
        :readonly="false"
        :compact="true"
      />

      <!-- Step-Specific Form Fields -->
      <WorkflowFormRenderer
        v-if="routeStep.form_fields && routeStep.form_fields.length > 0"
        v-model="stepFormData"
        :fields="routeStep.form_fields"
        :readonly="false"
        :compact="true"
      />

      <!-- Admin Proxy Warning -->
      <Message v-if="routeStep.is_proxy" severity="warn" :closable="false" data-testid="rev-proxy-warning">
        <div><strong><i class="pi pi-shield" /> {{ t('document.view.workflow_proxy_mode') }}</strong></div>
        <div class="rev-proxy-hint">{{ t('document.view.workflow_proxy_hint') }}</div>
        <div v-if="canImpersonateStepTarget" style="margin-top: 8px;">
          <Button
            type="button"
            :label="t('settings.user.edit.impersonate_btn')"
            icon="pi pi-user-edit"
            severity="warn"
            outlined
            size="small"
            data-testid="rev-proxy-impersonate-btn"
            @click="onImpersonateStepTarget"
          />
        </div>
      </Message>

      <Message v-if="errorMsg" severity="error" closable @close="errorMsg = ''">
        {{ errorMsg }}
      </Message>

      <Textarea
        v-model="workflowComment"
        rows="3"
        maxlength="500"
        :placeholder="
          routeStep.is_proxy
            ? t('document.view.workflow_proxy_comment_placeholder')
            : t('document.view.workflow_comment')
        "
        style="width: 100%;"
        data-testid="rev-comment-input"
      />

      <div class="rev-action-btns">
        <Button
          v-if="routeStep.type === 'VALIDATE'"
          type="button"
          :label="t('workflow_transition.VALIDATED')"
          icon="pi pi-check"
          size="small"
          :loading="submitting"
          :disabled="Boolean(routeStep.is_proxy && !workflowComment.trim())"
          data-testid="rev-validate-btn"
          @click="onActionClick('VALIDATED')"
        />
        <Button
          v-if="routeStep.type === 'APPROVE'"
          type="button"
          :label="t('workflow_transition.APPROVED')"
          icon="pi pi-check"
          severity="success"
          size="small"
          :loading="submitting"
          :disabled="Boolean(routeStep.is_proxy && !workflowComment.trim())"
          data-testid="rev-approve-btn"
          @click="onActionClick('APPROVED')"
        />
        <Button
          v-if="routeStep.type === 'APPROVE' && routeStep.allow_reject"
          type="button"
          :label="t('workflow_transition.REJECTED')"
          icon="pi pi-times"
          severity="danger"
          size="small"
          :loading="submitting"
          data-testid="rev-reject-btn"
          @click="onActionClick('REJECTED')"
        />
      </div>
    </template>

    <!-- Reject / Return-to-Step Modal -->
    <Dialog
      v-model:visible="rejectDialogOpen"
      modal
      :header="t('workflow_reject.modal_title')"
      :style="{ width: '34rem', maxWidth: '94vw' }"
      data-testid="rev-reject-dialog"
    >
      <div class="rev-reject-body">
        <p v-if="returnCandidates.length > 0" class="rev-muted-sm" style="margin: 0;">
          {{ t('workflow_reject.modal_hint') }}
        </p>

        <div v-if="returnCandidates.length > 0" class="rev-radio-list">
          <label class="rev-radio-opt">
            <RadioButton v-model="rejectModel.returnToStepId" value="" input-id="rej-term" />
            <strong>{{ t('workflow_reject.terminate_option') }}</strong>
          </label>
          <label v-for="c in returnCandidates" :key="c.id" class="rev-radio-opt">
            <RadioButton v-model="rejectModel.returnToStepId" :value="c.id" :input-id="`rej-${c.id}`" />
            <span>
              {{ t('workflow_reject.return_to_step', { num: c.stepNum, name: c.name }) }}
              <span v-if="c.targetName" class="rev-muted-sm"> ({{ c.targetName }})</span>
            </span>
          </label>
        </div>
        <p v-else style="margin: 0;"><strong>{{ t('workflow_reject.terminate_option') }}</strong></p>

        <div class="rev-reject-comment">
          <label>
            {{ t('document.view.workflow_comment') }} <span style="color: #dc2626;">*</span>
          </label>
          <Textarea
            v-model="rejectModel.comment"
            rows="3"
            maxlength="500"
            :placeholder="t('document.view.workflow_comment')"
            data-testid="rev-reject-reason-input"
          />
        </div>
      </div>

      <template #footer>
        <Button type="button" :label="t('cancel')" severity="secondary" outlined @click="rejectDialogOpen = false" />
        <Button
          type="button"
          :label="t('workflow_transition.REJECTED')"
          icon="pi pi-times-circle"
          severity="danger"
          :disabled="!rejectModel.comment.trim() || submitting"
          data-testid="rev-reject-confirm-btn"
          @click="confirmReject"
        />
      </template>
    </Dialog>
  </div>
</template>

<style scoped>
.rev-card {
  background: var(--fbv-surface-card);
  border: 1.5px solid var(--p-primary-color);
  border-radius: 10px;
  padding: 14px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.rev-header {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 700;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--fbv-border);
}

.rev-parallel-box {
  padding-bottom: 8px;
  border-bottom: 1px dashed var(--fbv-border);
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.rev-parallel-btns {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.rev-step-info {
  text-align: center;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.rev-step-name {
  font-weight: 600;
  font-size: 0.96rem;
}

.rev-step-meta {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  flex-wrap: wrap;
  font-size: 0.84rem;
}

.rev-upload-box {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.rev-warn-sm {
  font-size: 0.78rem;
  color: #d97706;
  text-align: center;
}

.rev-proxy-hint {
  font-size: 0.8rem;
  margin-top: 2px;
}

.rev-delegated-banner-body {
  display: flex;
  flex-direction: column;
  gap: 8px;
  font-size: 0.82rem;
  line-height: 1.45;
}

.rev-delegated-picker {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.rev-delegated-picker-lbl {
  font-size: 0.78rem;
  font-weight: 600;
}

.rev-action-btns {
  display: flex;
  gap: 6px;
  justify-content: center;
  flex-wrap: wrap;
}

.rev-muted-sm {
  font-size: 0.82rem;
  color: var(--fbv-text-muted);
}

.rev-reject-body {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.rev-radio-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.rev-radio-opt {
  display: flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
  font-size: 0.9rem;
}

.rev-reject-comment {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.rev-reject-comment label {
  font-size: 0.86rem;
  font-weight: 600;
}
</style>

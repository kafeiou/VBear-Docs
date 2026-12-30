<script setup lang="ts">
import { computed, inject, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { useToast } from 'primevue/usetoast'
import { useConfirm } from 'primevue/useconfirm'
import Button from 'primevue/button'
import Dialog from 'primevue/dialog'
import InputText from 'primevue/inputtext'
import InputNumber from 'primevue/inputnumber'
import Checkbox from 'primevue/checkbox'
import Message from 'primevue/message'
import Tag from 'primevue/tag'
import DocumentViewContent from './DocumentViewContent.vue'
import DocumentViewWorkflow from './DocumentViewWorkflow.vue'
import DocumentViewPermissions from './DocumentViewPermissions.vue'
import DocumentViewActivity from './DocumentViewActivity.vue'
import DocumentReviewerCard from '@/components/workflow/DocumentReviewerCard.vue'
import EmailNotifyDialog from '@/components/EmailNotifyDialog.vue'
import ShareSettingsFields, { type ShareSettingsFormModel } from '@/components/ShareSettingsFields.vue'
import type { ActiveRouteStep } from '@/api/workflow'
import {
  buildDocumentPdfUrl,
  deleteDocument,
  getDocument,
  type DocumentAclItem,
  type DocumentDetail,
} from '@/api/document'
import { createShare } from '@/api/acl'
import { addComment, deleteComment, listComments, type CommentItem } from '@/api/comment'
import { fileZipUrl } from '@/api/file'
import { extractApiError } from '@/api/client'
import { canDownloadFile, formatDateTime } from '@/utils/format'
import { buildShareSettingsPayload, createEmptyShareForm } from '@/utils/shareForm'
import { getLanguageLabel } from '@/constants/locales'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import { useDirectoryStore } from '@/stores/directory'
import { TAG_ADMIN_CONTEXT_KEY } from '@/composables/useTagAdminContext'

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const toast = useToast()
const confirm = useConfirm()
const appStore = useAppStore()
const authStore = useAuthStore()
const directory = useDirectoryStore()
const notifyDialogOpen = ref(false)
const refreshList = inject<(() => void) | null>('documentListRefresh', null)
const tagCtx = inject(TAG_ADMIN_CONTEXT_KEY, null)
const isTagAdminContext = computed(() => String(route.name || '').startsWith('tagadmin-'))
const isWorkflowContext = computed(() => String(route.name || '').startsWith('workflow-document'))

const docId = computed(() => String(route.params.id || ''))
const doc = ref<DocumentDetail | null>(null)
const loading = ref(false)
const loadError = ref<'not_found' | 'forbidden' | 'error' | null>(null)
const activeTab = ref<'content' | 'workflow' | 'permissions' | 'activity'>('content')
const fileCount = ref(0)
const workflowRefreshKey = ref(0)
const contentRefreshKey = ref(0)

// Comments
const comments = ref<CommentItem[]>([])
const newCommentText = ref('')
const sendingComment = ref(false)

// Delete document dialog
const deleteDialogOpen = ref(false)
const deletingDoc = ref(false)
const visibleDocTags = computed(() => doc.value?.tags ?? [])
const isPermanentDeleteMode = computed(() => Boolean(appStore.info?.file_delete))
const isDocCreator = computed(() =>
  Boolean(
    doc.value?.creator
    && authStore.user?.username
    && doc.value.creator === authStore.user.username,
  ),
)
const docCreatorDisplay = computed(() =>
  doc.value ? directory.formatUserDisplay(doc.value.creator, doc.value.creator_name) : '',
)
const showTrashCreatorNotice = computed(() =>
  !isPermanentDeleteMode.value && Boolean(doc.value?.creator) && !isDocCreator.value,
)

// Share dialog
const shareDialogOpen = ref(false)
const shareForm = reactive<ShareSettingsFormModel>(createEmptyShareForm())
const shareSaving = ref(false)
const createdShareUrl = ref('')

// PDF Export dialog
const pdfDialogOpen = ref(false)
const pdfForm = reactive({
  metadata: false,
  comments: false,
  fitimagetopage: true,
  margin: 10,
})

const canDownload = computed(() =>
  doc.value ? canDownloadFile(appStore.info, authStore.user, null, doc.value) : false,
)

const isDelegatedOnly = computed(() => Boolean(doc.value?.workflow_delegated_only))

function applyStepFromQuery(data: DocumentDetail) {
  const wantedStepId = typeof route.query.stepId === 'string' ? route.query.stepId : ''
  if (!wantedStepId || !Array.isArray(data.route_steps)) return
  const matched = data.route_steps.find((s) => String((s as Record<string, unknown>).id || '') === wantedStepId)
  if (matched) {
    data.route_step = matched
  }
}

function syncTabFromRoute() {
  const tab = typeof route.params.tab === 'string' ? route.params.tab : ''
  if (isDelegatedOnly.value && (tab === 'permissions' || tab === 'activity')) {
    activeTab.value = 'workflow'
    return
  }
  if (tab === 'workflow' || tab === 'permissions' || tab === 'activity' || tab === 'content') {
    activeTab.value = tab
  } else {
    activeTab.value = isDelegatedOnly.value ? 'workflow' : 'content'
  }
}

async function loadDocument(silent = false) {
  if (!docId.value) return
  if (!silent) {
    loading.value = true
    loadError.value = null
  }
  try {
    const data = await getDocument(docId.value)
    applyStepFromQuery(data)
    doc.value = data
    fileCount.value = data.file_count ?? 0
    if (!silent) {
      const explicitTab = typeof route.params.tab === 'string' ? route.params.tab : ''
      if (data.workflow_delegated_only && (explicitTab === 'permissions' || explicitTab === 'activity' || !explicitTab)) {
        activeTab.value = 'workflow'
      } else if (data.route_step && !explicitTab) {
        activeTab.value = 'workflow'
      } else {
        syncTabFromRoute()
      }
      if (data.workflow_delegated_only) {
        comments.value = []
      } else {
        void loadComments()
      }
    }
  } catch (err) {
    if (!silent) {
      doc.value = null
      const status = (err as { response?: { status?: number } })?.response?.status
      if (status === 404) loadError.value = 'not_found'
      else if (status === 403) loadError.value = 'forbidden'
      else loadError.value = 'error'
    }
  } finally {
    if (!silent) loading.value = false
  }
}

async function loadComments() {
  if (!docId.value || doc.value?.workflow_delegated_only) return
  try {
    comments.value = await listComments(docId.value)
  } catch {
    comments.value = []
  }
}

watch(docId, () => {
  void loadDocument()
})

watch(
  () => route.query.stepId,
  () => {
    if (doc.value) {
      applyStepFromQuery(doc.value)
    }
  },
)

watch(
  () => route.params.tab,
  () => {
    syncTabFromRoute()
  },
)

onMounted(() => {
  directory.ensureLoaded()
  void loadDocument()
})

function switchTab(tab: 'content' | 'workflow' | 'permissions' | 'activity') {
  activeTab.value = tab
  if (isTagAdminContext.value) {
    router.replace({
      name: 'tagadmin-doc-view-tab',
      params: { id: docId.value, tab },
      query: route.query,
    })
  } else if (isWorkflowContext.value) {
    router.replace({
      name: 'workflow-document-view-tab',
      params: { id: docId.value, tab },
      query: route.query,
    })
  } else {
    router.replace({ name: 'document-view-tab', params: { id: docId.value, tab } })
  }
}

function goEdit() {
  if (isTagAdminContext.value) {
    router.push({
      name: 'tagadmin-doc-edit',
      params: { id: docId.value },
      query: route.query,
    })
  } else {
    router.push({ name: 'document-edit', params: { id: docId.value } })
  }
}

async function confirmDelete() {
  if (!doc.value) return
  try {
    await appStore.refresh()
  } catch {
    // Fall back to cached appStore.info
  }
  deleteDialogOpen.value = true
}

async function executeDelete() {
  if (!doc.value || deletingDoc.value) return
  deletingDoc.value = true
  try {
    await deleteDocument(doc.value.id)
    deleteDialogOpen.value = false
    refreshList?.()
    await tagCtx?.notifyDocumentDeleted()
    if (isTagAdminContext.value) {
      router.push({ name: 'tagadmin', query: route.query })
    } else if (isWorkflowContext.value) {
      router.push({ name: 'workflow' })
    } else {
      router.push({ name: 'document-default' })
    }
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('delete'),
      detail: extractApiError(err).message,
      life: 4000,
    })
  } finally {
    deletingDoc.value = false
  }
}

function openShareModal() {
  Object.assign(shareForm, createEmptyShareForm())
  createdShareUrl.value = ''
  shareDialogOpen.value = true
}

async function submitShare() {
  if (!doc.value) return
  shareSaving.value = true
  try {
    const acl = await createShare({
      id: doc.value.id,
      ...buildShareSettingsPayload(shareForm),
    })
    doc.value.acls = [...(doc.value.acls || []), acl]
    const base = `${window.location.origin}${window.location.pathname}`
    createdShareUrl.value = `${base}#/share/${doc.value.id}/${acl.id}`
    refreshList?.()
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('share'),
      detail: extractApiError(err).message,
      life: 4000,
    })
  } finally {
    shareSaving.value = false
  }
}

async function copyCreatedShare() {
  if (!createdShareUrl.value) return
  try {
    await navigator.clipboard.writeText(createdShareUrl.value)
    toast.add({
      severity: 'success',
      summary: t('document.view.shared_document_title'),
      detail: createdShareUrl.value,
      life: 3000,
    })
  } catch {
    // Ignore clipboard rejection
  }
}

function submitPdfExport() {
  if (!doc.value) return
  const url = buildDocumentPdfUrl(doc.value.id, {
    metadata: pdfForm.metadata,
    comments: pdfForm.comments,
    fitimagetopage: pdfForm.fitimagetopage,
    margin: pdfForm.margin,
  })
  window.open(url, '_blank', 'noopener')
  pdfDialogOpen.value = false
}

function onAclsUpdated(nextAcls: DocumentAclItem[]) {
  if (doc.value) {
    doc.value.acls = nextAcls
  }
}

function onFilesUpdated(cnt: number) {
  const changed = cnt !== fileCount.value
  fileCount.value = cnt
  if (changed && isTagAdminContext.value) {
    void tagCtx?.notifyDocumentFilesUpdated()
  }
}

function onSelectActiveStep(step: ActiveRouteStep) {
  if (doc.value) {
    doc.value.route_step = step as unknown as Record<string, unknown>
  }
}

async function onReviewerValidated(payload: {
  readable: boolean
  route_step?: ActiveRouteStep | null
  route_steps?: ActiveRouteStep[]
}) {
  if (!payload.readable) {
    refreshList?.()
    if (isTagAdminContext.value) {
      await router.push({ name: 'tagadmin', query: route.query })
    } else if (isWorkflowContext.value) {
      await router.push({ name: 'workflow' })
    } else {
      await router.push({ name: 'document-default' })
    }
    return
  }
  if (doc.value) {
    doc.value.route_step = payload.route_step
      ? (payload.route_step as unknown as Record<string, unknown>)
      : undefined
    doc.value.route_steps = (payload.route_steps || []) as unknown as Record<string, unknown>[]
  }
  workflowRefreshKey.value++
  await loadDocument(true)
}

function onWorkflowTabUpdated(payload?: { route_step?: ActiveRouteStep | null; title?: string }) {
  if (payload?.title && doc.value) {
    doc.value.title = payload.title
  }
  if (payload && 'route_step' in payload && doc.value) {
    doc.value.route_step = payload.route_step
      ? (payload.route_step as unknown as Record<string, unknown>)
      : undefined
  }
  void loadDocument(true)
}

function onStepFilesUploaded() {
  contentRefreshKey.value++
  void loadDocument(true)
}

function goTag(tagId: string) {
  router.push({ name: 'tagadmin-edit', params: { id: tagId } })
}

async function submitComment() {
  if (!doc.value || !newCommentText.value.trim()) return
  sendingComment.value = true
  try {
    const item = await addComment(doc.value.id, newCommentText.value.trim())
    comments.value.push(item)
    newCommentText.value = ''
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('document.view.comments'),
      detail: extractApiError(err).message,
      life: 4000,
    })
  } finally {
    sendingComment.value = false
  }
}

function confirmDeleteComment(c: CommentItem) {
  confirm.require({
    header: t('document.view.delete_comment_title'),
    message: t('document.view.delete_comment_message'),
    icon: 'pi pi-exclamation-triangle',
    acceptLabel: t('delete'),
    rejectLabel: t('cancel'),
    acceptClass: 'p-button-danger',
    accept: async () => {
      try {
        await deleteComment(c.id)
        comments.value = comments.value.filter((x) => x.id !== c.id)
      } catch (err) {
        toast.add({
          severity: 'error',
          summary: t('delete'),
          detail: extractApiError(err).message,
          life: 4000,
        })
      }
    },
  })
}
</script>

<template>
  <div class="view-wrapper" data-testid="document-view">
    <div v-if="loading" class="state-card">
      <i class="pi pi-spin pi-spinner" /> {{ t('loading') }}
    </div>

    <div v-else-if="loadError" class="state-card">
      <Message severity="error" :closable="false">
        {{
          loadError === 'not_found'
            ? t('document.view.not_found')
            : loadError === 'forbidden'
              ? t('document.view.forbidden')
              : t('document.view.not_found')
        }}
      </Message>
    </div>

    <div v-else-if="doc" class="view-grid" :class="{ 'has-reviewer': Boolean(doc.route_step) }">
      <!-- Center Document Area -->
      <div class="doc-card">
        <div class="doc-header">
          <div class="doc-title-block">
            <h2 class="doc-title" data-testid="doc-view-title">{{ doc.title }}</h2>
            <div class="doc-subtitle">
              <span>{{ formatDateTime(doc.create_date) }}</span>
              <span>·</span>
              <span>
                {{ t('document.view.by_creator') }} {{ directory.formatUserDisplay(doc.creator, doc.creator_name) }}
              </span>
              <span v-if="doc.language">· {{ getLanguageLabel(doc.language) }}</span>
            </div>
            <div v-if="doc.tags?.length" class="doc-tags">
              <span
                v-for="tg in doc.tags"
                :key="tg.id"
                class="tag-pill"
                style="cursor: pointer"
                :style="{ backgroundColor: tg.color || '#64748b' }"
                @click="goTag(tg.id)"
              >
                <i v-if="tg.personal_root" class="pi pi-home" style="margin-right: 4px" />{{ tg.personal_root ? t('tag.personal_space.name') : tg.name }}
              </span>
            </div>
          </div>

          <div class="doc-actions">
            <Button
              v-if="doc.writable"
              :label="t('edit')"
              icon="pi pi-pencil"
              severity="secondary"
              outlined
              size="small"
              data-testid="doc-edit-btn"
              @click="goEdit"
            />
            <a
              v-if="canDownload && fileCount > 0"
              :href="fileZipUrl(doc.id)"
              target="_blank"
              rel="noopener"
              class="btn-link"
            >
              <Button
                :label="t('document.view.download_files')"
                icon="pi pi-download"
                severity="secondary"
                outlined
                size="small"
              />
            </a>
            <Button
              v-if="canDownload && !isDelegatedOnly"
              :label="t('document.view.export_pdf')"
              icon="pi pi-file-pdf"
              severity="secondary"
              outlined
              size="small"
              @click="pdfDialogOpen = true"
            />
            <Button
              v-if="authStore.isAuthenticated && authStore.user?.username !== 'guest' && !isDelegatedOnly"
              :label="t('notify.button')"
              icon="pi pi-envelope"
              severity="secondary"
              outlined
              size="small"
              data-testid="doc-notify-btn"
              @click="notifyDialogOpen = true"
            />
            <Button
              v-if="doc.writable"
              :label="t('share')"
              icon="pi pi-share-alt"
              severity="secondary"
              outlined
              size="small"
              data-testid="doc-share-btn"
              @click="openShareModal"
            />
            <Button
              v-if="doc.writable"
              :label="t('delete')"
              icon="pi pi-trash"
              severity="danger"
              outlined
              size="small"
              data-testid="doc-delete-btn"
              @click="confirmDelete"
            />
          </div>
        </div>

        <!-- Tabs -->
        <div class="tab-bar">
          <button
            type="button"
            class="tab-btn"
            :class="{ active: activeTab === 'content' }"
            data-testid="doc-tab-content"
            @click="switchTab('content')"
          >
            <i class="pi pi-file" />
            {{ t('document.view.content.content') }}
            <Tag v-if="fileCount > 0" severity="secondary" :value="String(fileCount)" class="tab-badge" />
          </button>
          <button
            type="button"
            class="tab-btn"
            :class="{ active: activeTab === 'workflow' }"
            data-testid="doc-tab-workflow"
            @click="switchTab('workflow')"
          >
            <i class="pi pi-sitemap" />
            {{ t('document.view.workflow.workflow') }}
            <Tag v-if="doc.route_step" severity="warn" value="!" class="tab-badge" />
          </button>
          <button
            v-if="!isDelegatedOnly"
            type="button"
            class="tab-btn"
            :class="{ active: activeTab === 'permissions' }"
            data-testid="doc-tab-permissions"
            @click="switchTab('permissions')"
          >
            <i class="pi pi-lock" />
            {{ t('document.view.permissions.permissions') }}
          </button>
          <button
            v-if="!isDelegatedOnly"
            type="button"
            class="tab-btn"
            :class="{ active: activeTab === 'activity' }"
            data-testid="doc-tab-activity"
            @click="switchTab('activity')"
          >
            <i class="pi pi-history" />
            {{ t('document.view.activity.activity') }}
          </button>
        </div>

        <!-- Tab Panels -->
        <div class="tab-body">
          <DocumentViewContent
            v-if="activeTab === 'content'"
            :key="contentRefreshKey"
            :document="doc"
            @files-updated="onFilesUpdated"
          />
          <DocumentViewWorkflow
            v-else-if="activeTab === 'workflow'"
            :document="doc"
            :file-count="fileCount"
            :refresh-key="workflowRefreshKey"
            @route-updated="onWorkflowTabUpdated"
          />
          <DocumentViewPermissions
            v-else-if="activeTab === 'permissions'"
            :document="doc"
            @updated="onAclsUpdated"
          />
          <DocumentViewActivity
            v-else-if="activeTab === 'activity'"
            :document-id="doc.id"
          />
        </div>
      </div>

      <!-- Right Sidebar: Active Workflow Reviewer Card + Comments -->
      <aside v-if="doc.route_step || !isDelegatedOnly" class="right-sidebar">
        <DocumentReviewerCard
          v-if="doc.route_step"
          :document-id="doc.id"
          :route-step="(doc.route_step as unknown as ActiveRouteStep)"
          :route-steps="(doc.route_steps as unknown as ActiveRouteStep[] | undefined)"
          @select-step="onSelectActiveStep"
          @validated="onReviewerValidated"
          @files-uploaded="onStepFilesUploaded"
        />

        <div v-if="!isDelegatedOnly" class="comments-card">
        <div class="comments-header">
          <i class="pi pi-comments" />
          <span>{{ t('document.view.comments') }}</span>
          <Tag v-if="comments.length > 0" severity="secondary" :value="String(comments.length)" />
        </div>

        <div v-if="comments.length === 0" class="comments-empty">
          {{ t('document.view.no_comments') }}
        </div>

        <div v-else class="comments-list">
          <div v-for="c in comments" :key="c.id" class="comment-item" data-testid="doc-comment-item">
            <div class="comment-top">
              <strong>{{ directory.formatUserDisplay(c.creator, c.creator_name) }}</strong>
              <Button
                v-if="doc.writable || authStore.user?.username === c.creator"
                icon="pi pi-times"
                severity="secondary"
                text
                rounded
                size="small"
                @click="confirmDeleteComment(c)"
              />
            </div>
            <div class="comment-body">{{ c.content }}</div>
            <div class="comment-date">{{ formatDateTime(c.create_date) }}</div>
          </div>
        </div>

        <form class="comment-form" @submit.prevent="submitComment">
          <InputText
            v-model="newCommentText"
            :placeholder="t('document.view.add_comment')"
            :disabled="sendingComment"
            size="small"
            style="width: 100%;"
            data-testid="doc-comment-input"
          />
          <Button
            type="submit"
            icon="pi pi-send"
            size="small"
            :loading="sendingComment"
            :disabled="!newCommentText.trim()"
            data-testid="doc-comment-submit"
          />
        </form>
        </div>
      </aside>
    </div>

    <!-- Share Dialog -->
    <Dialog
      v-model:visible="shareDialogOpen"
      modal
      :header="t('document.share.title')"
      :style="{ width: '36rem', maxWidth: '95vw' }"
      data-testid="doc-share-dialog"
    >
      <div v-if="!createdShareUrl" class="dialog-stack">
        <p class="dialog-hint">{{ t('document.share.message') }}</p>
        <ShareSettingsFields
          :model-value="shareForm"
          :current-file-count="fileCount"
          :download-blocked-by-tag="Boolean(doc?.download_blocked_by_tag)"
        />
        <div class="dialog-footer">
          <Button :label="t('cancel')" severity="secondary" outlined @click="shareDialogOpen = false" />
          <Button
            :label="t('document.share.submit')"
            icon="pi pi-share-alt"
            :loading="shareSaving"
            data-testid="doc-share-create-btn"
            @click="submitShare"
          />
        </div>
      </div>

      <div v-else class="dialog-stack">
        <Message severity="success" :closable="false">
          {{ t('document.view.shared_document_title') }}
        </Message>
        <div class="share-result-row">
          <InputText :model-value="createdShareUrl" readonly style="flex: 1;" data-testid="doc-share-url-input" />
          <Button icon="pi pi-copy" severity="secondary" outlined @click="copyCreatedShare" />
          <a :href="createdShareUrl" target="_blank" rel="noopener">
            <Button icon="pi pi-external-link" severity="secondary" outlined />
          </a>
        </div>
        <div class="dialog-footer">
          <Button :label="t('close')" @click="shareDialogOpen = false" />
        </div>
      </div>
    </Dialog>

    <!-- PDF Export Dialog -->
    <Dialog
      v-model:visible="pdfDialogOpen"
      modal
      :header="t('document.pdf.export_title')"
      :style="{ width: '28rem', maxWidth: '95vw' }"
    >
      <div class="dialog-stack">
        <label class="check-row">
          <Checkbox v-model="pdfForm.metadata" binary />
          <span>{{ t('document.pdf.export_metadata') }}</span>
        </label>
        <label class="check-row">
          <Checkbox v-model="pdfForm.comments" binary />
          <span>{{ t('document.pdf.export_comments') }}</span>
        </label>
        <label class="check-row">
          <Checkbox v-model="pdfForm.fitimagetopage" binary />
          <span>{{ t('document.pdf.fit_to_page') }}</span>
        </label>
        <div class="margin-row">
          <label>{{ t('document.pdf.margin') }} ({{ t('document.pdf.millimeter') }})</label>
          <InputNumber v-model="pdfForm.margin" :min="0" :max="50" show-buttons />
        </div>
        <div class="dialog-footer">
          <Button :label="t('cancel')" severity="secondary" outlined @click="pdfDialogOpen = false" />
          <Button :label="t('document.view.export_pdf')" icon="pi pi-file-pdf" @click="submitPdfExport" />
        </div>
      </div>
    </Dialog>

    <!-- Delete Document Confirmation Dialog -->
    <Dialog
      v-model:visible="deleteDialogOpen"
      modal
      :header="t('document.view.delete_document_title')"
      :style="{ width: '32rem', maxWidth: '95vw' }"
      :closable="!deletingDoc"
      :dismissable-mask="!deletingDoc"
      data-testid="doc-delete-dialog"
    >
      <div class="dialog-stack">
        <div class="delete-confirm-lead">
          <i class="pi pi-exclamation-triangle delete-confirm-icon" />
          <div class="delete-confirm-copy">
            <p class="delete-confirm-msg">{{ t('document.view.delete_document_message') }}</p>
            <p v-if="doc?.title" class="delete-confirm-title">{{ doc.title }}</p>
          </div>
        </div>

        <div
          v-if="visibleDocTags.length > 0"
          class="delete-tags-warning"
          :class="{ 'is-multi': visibleDocTags.length >= 2 }"
          data-testid="doc-delete-tags-warning"
        >
          <p class="delete-tags-heading">
            <i :class="visibleDocTags.length >= 2 ? 'pi pi-exclamation-circle' : 'pi pi-tags'" />
            <span>
              {{
                visibleDocTags.length >= 2
                  ? t('document.view.delete_document_multi_tag_warning', { count: visibleDocTags.length })
                  : t('document.view.delete_document_single_tag_warning')
              }}
            </span>
          </p>
          <div class="delete-tags-pills" data-testid="doc-delete-tag-pills">
            <span
              v-for="tg in visibleDocTags"
              :key="tg.id"
              class="tag-pill"
              :style="{ backgroundColor: tg.color || '#64748b' }"
            >
              <i v-if="tg.personal_root" class="pi pi-home" style="margin-right: 4px" />{{ tg.personal_root ? t('tag.personal_space.name') : tg.name }}
            </span>
          </div>
          <p class="delete-tags-tip" data-testid="doc-delete-tag-tip">
            {{ t('document.view.delete_document_tag_detach_tip', { tab: t('tag.admin_doc.tab_tags') }) }}
          </p>
        </div>

        <div
          v-if="isPermanentDeleteMode"
          class="delete-trash-notice is-permanent"
          data-testid="doc-delete-trash-notice"
        >
          <i class="pi pi-exclamation-triangle" />
          <span>{{ t('document.view.delete_document_permanent_warning') }}</span>
        </div>
        <div
          v-else-if="showTrashCreatorNotice"
          class="delete-trash-notice is-other-creator"
          data-testid="doc-delete-trash-notice"
        >
          <i class="pi pi-trash" />
          <span>{{ t('document.view.delete_document_trash_creator_notice', { creator: docCreatorDisplay }) }}</span>
        </div>

        <div class="dialog-footer">
          <Button
            :label="t('cancel')"
            severity="secondary"
            outlined
            :disabled="deletingDoc"
            data-testid="doc-delete-cancel-btn"
            @click="deleteDialogOpen = false"
          />
          <Button
            :label="t('delete')"
            icon="pi pi-trash"
            severity="danger"
            :loading="deletingDoc"
            data-testid="doc-delete-confirm-btn"
            @click="executeDelete"
          />
        </div>
      </div>
    </Dialog>

    <EmailNotifyDialog
      v-if="doc"
      v-model:visible="notifyDialogOpen"
      target-type="DOCUMENT"
      :target-id="doc.id"
      :target-name="doc.title"
    />
  </div>
</template>

<style scoped>
.state-card {
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border-color);
  border-radius: 10px;
  padding: 28px;
  text-align: center;
  color: var(--fbv-text-muted);
}

.view-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 280px;
  gap: 16px;
  align-items: start;
}

.view-grid.has-reviewer {
  grid-template-columns: minmax(0, 1fr) 330px;
}

.right-sidebar {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
  max-width: 100%;
}

.doc-card,
.comments-card {
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border-color);
  border-radius: 10px;
  padding: 18px;
  min-width: 0;
  max-width: 100%;
}

.doc-header {
  display: flex;
  justify-content: flex-start;
  align-items: flex-start;
  gap: 16px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}

.doc-title {
  margin: 0;
  font-size: 1.35rem;
  overflow-wrap: anywhere;
  word-break: break-word;
}

.doc-subtitle {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
  font-size: 0.84rem;
  color: var(--fbv-text-muted);
  margin-top: 4px;
}

.doc-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 8px;
}

.tag-pill {
  color: #fff;
  font-size: 0.76rem;
  padding: 2px 9px;
  border-radius: 999px;
  font-weight: 500;
}

.doc-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.btn-link {
  text-decoration: none;
}

.tab-bar {
  display: flex;
  gap: 4px;
  flex-wrap: wrap;
  overflow-x: auto;
  max-width: 100%;
  border-bottom: 1px solid var(--fbv-border-color);
  margin-bottom: 14px;
  overflow-x: auto;
}

.tab-btn {
  border: none;
  background: transparent;
  color: var(--fbv-text-muted);
  padding: 8px 14px;
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-weight: 500;
  font-size: 0.9rem;
  border-bottom: 2px solid transparent;
  white-space: nowrap;
}

.tab-btn:hover {
  color: var(--fbv-text-color);
}

.tab-btn.active {
  color: var(--p-primary-color);
  border-bottom-color: var(--p-primary-color);
}

.tab-badge {
  font-size: 0.72rem;
  padding: 1px 6px;
}

.wf-placeholder {
  padding: 16px 0;
}

.comments-card {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.comments-header {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 600;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--fbv-border-color);
}

.comments-empty {
  font-size: 0.86rem;
  color: var(--fbv-text-muted);
  text-align: center;
  padding: 16px 0;
}

.comments-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  max-height: 420px;
  overflow-y: auto;
}

.comment-item {
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--fbv-surface-subtle);
}

.comment-top {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 0.85rem;
}

.comment-body {
  font-size: 0.88rem;
  margin: 4px 0;
  white-space: pre-wrap;
  word-break: break-word;
}

.comment-date {
  font-size: 0.74rem;
  color: var(--fbv-text-muted);
}

.comment-form {
  display: flex;
  gap: 6px;
}

.dialog-stack {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.dialog-hint {
  margin: 0;
  font-size: 0.9rem;
  color: var(--fbv-text-muted);
}

.dialog-sub {
  font-size: 0.78rem;
  color: var(--fbv-text-muted);
}

.check-row {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  cursor: pointer;
}

.share-result-row {
  display: flex;
  gap: 6px;
  align-items: center;
}

.margin-row {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.dialog-footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 4px;
}

.delete-confirm-lead {
  display: flex;
  align-items: flex-start;
  gap: 12px;
}

.delete-confirm-icon {
  font-size: 1.5rem;
  color: #dc2626;
  margin-top: 2px;
  flex-shrink: 0;
}

.delete-confirm-copy {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.delete-confirm-msg {
  margin: 0;
  font-size: 0.95rem;
}

.delete-confirm-title {
  margin: 0;
  font-size: 0.9rem;
  font-weight: 600;
  color: var(--fbv-text-muted);
  overflow-wrap: anywhere;
  word-break: break-word;
}

.delete-tags-warning {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px 14px;
  border-radius: 8px;
  border: 1px solid color-mix(in srgb, #3b82f6 32%, var(--fbv-border-color));
  background: color-mix(in srgb, #3b82f6 8%, var(--fbv-surface-subtle));
}

.delete-tags-warning.is-multi {
  border-color: color-mix(in srgb, #d97706 55%, var(--fbv-border-color));
  background: color-mix(in srgb, #f59e0b 12%, var(--fbv-surface-subtle));
}

.delete-tags-heading {
  margin: 0;
  display: flex;
  align-items: flex-start;
  gap: 7px;
  font-size: 0.88rem;
  font-weight: 600;
  line-height: 1.45;
}

.delete-tags-warning.is-multi .delete-tags-heading i {
  color: #d97706;
  margin-top: 2px;
}

.delete-tags-warning:not(.is-multi) .delete-tags-heading i {
  color: #2563eb;
  margin-top: 2px;
}

.delete-tags-pills {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.delete-tags-tip {
  margin: 0;
  font-size: 0.82rem;
  color: var(--fbv-text-muted);
  line-height: 1.45;
}

.delete-trash-notice {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 10px 12px;
  border-radius: 8px;
  font-size: 0.86rem;
  line-height: 1.45;
}

.delete-trash-notice i {
  margin-top: 2px;
  flex-shrink: 0;
}

.delete-trash-notice.is-other-creator {
  border: 1px solid color-mix(in srgb, #d97706 45%, var(--fbv-border-color));
  background: color-mix(in srgb, #f59e0b 10%, var(--fbv-surface-subtle));
}

.delete-trash-notice.is-other-creator i {
  color: #d97706;
}

.delete-trash-notice.is-permanent {
  border: 1px solid color-mix(in srgb, #dc2626 55%, var(--fbv-border-color));
  background: color-mix(in srgb, #ef4444 12%, var(--fbv-surface-subtle));
  font-weight: 500;
}

.delete-trash-notice.is-permanent i {
  color: #dc2626;
}

@media (max-width: 1120px) {
  .view-grid,
  .view-grid.has-reviewer {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>

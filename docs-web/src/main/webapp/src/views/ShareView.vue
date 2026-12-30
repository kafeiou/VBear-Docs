<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { useToast } from 'primevue/usetoast'
import DOMPurify from 'dompurify'
import Button from 'primevue/button'
import Dialog from 'primevue/dialog'
import Checkbox from 'primevue/checkbox'
import InputNumber from 'primevue/inputnumber'
import InputText from 'primevue/inputtext'
import Message from 'primevue/message'
import ProgressBar from 'primevue/progressbar'
import Tag from 'primevue/tag'
import FilePreviewModal from '@/components/FilePreviewModal.vue'
import { buildDocumentPdfUrl, getDocument, type DocumentDetail } from '@/api/document'
import { uploadShareFile } from '@/api/acl'
import { extractApiError } from '@/api/client'
import { fileDataUrl, fileZipUrl, listFiles, type FileItem } from '@/api/file'
import { listComments, type CommentItem } from '@/api/comment'
import {
  formatDate,
  formatDateTime,
  formatFileSize,
  getFileIconClass,
  getFileIconColor,
} from '@/utils/format'
import { useThemeStore } from '@/stores/theme'
import { useAppStore } from '@/stores/app'
import { getLanguageLabel } from '@/constants/locales'

interface QueuedUploadItem {
  key: string
  file: File
  status: 'pending' | 'uploading' | 'done' | 'error'
  progress: number
  savedName?: string
  error?: string
}

interface SessionUploadReceipt {
  id: string
  name: string
  size: number
  uploadedAt: number
}

const { t } = useI18n()
const route = useRoute()
const toast = useToast()
const themeStore = useThemeStore()
const appStore = useAppStore()

const documentId = computed(() => String(route.params.documentId || ''))
const shareId = computed(() => String(route.params.shareId || ''))

const loading = ref(true)
const errorState = ref<'none' | 'expired' | 'denied'>('none')
const doc = ref<DocumentDetail | null>(null)
const files = ref<FileItem[]>([])
const comments = ref<CommentItem[]>([])
const displayMode = ref<'grid' | 'list'>(
  localStorage.getItem('fileDisplayMode') === 'list' ? 'list' : 'grid',
)

const previewOpen = ref(false)
const previewFileId = ref('')
const thumbErrors = ref<Set<string>>(new Set())

// Upload panel state (session-local only; receipts are never persisted across reloads)
const uploaderName = ref('')
const uploaderNote = ref('')
const uploadQueue = ref<QueuedUploadItem[]>([])
const sessionReceipts = ref<SessionUploadReceipt[]>([])
const uploading = ref(false)
const dragging = ref(false)
const uploadFormError = ref('')
const fileInputRef = ref<HTMLInputElement | null>(null)

const currentFileCount = ref<number | null>(null)
const maxUploadCount = ref<number | null>(null)
const uploadLimitReached = ref(false)

let queueSeq = 0

function markThumbError(fileId: string) {
  const next = new Set(thumbErrors.value)
  next.add(fileId)
  thumbErrors.value = next
}

const pdfDialogOpen = ref(false)
const pdfForm = reactive({
  metadata: false,
  comments: false,
  fitimagetopage: true,
  margin: 10,
})

const uploadOnly = computed(() => Boolean(doc.value?.share_upload_only))
const allowUpload = computed(() => Boolean(doc.value?.share_allow_upload || doc.value?.share_upload_only))
const requireUploaderName = computed(() => Boolean(doc.value?.share_require_uploader_name))
const allowExport = computed(
  () => Boolean(doc.value?.share_allow_export) && !uploadOnly.value && !doc.value?.download_blocked_by_tag,
)
const shareExpireDate = computed(() => doc.value?.share_expire_date ?? null)
const sanitizedDescription = computed(() =>
  doc.value?.description ? DOMPurify.sanitize(doc.value.description) : '',
)
const pendingUploadCount = computed(
  () => uploadQueue.value.filter((item) => item.status === 'pending' || item.status === 'error').length,
)

watch(displayMode, (v) => {
  localStorage.setItem('fileDisplayMode', v)
})

function resetUploadState() {
  uploadQueue.value = []
  sessionReceipts.value = []
  uploadFormError.value = ''
  dragging.value = false
  uploading.value = false
  currentFileCount.value = null
  maxUploadCount.value = null
  uploadLimitReached.value = false
}

async function loadShared() {
  if (!documentId.value || !shareId.value) {
    errorState.value = 'denied'
    loading.value = false
    return
  }
  loading.value = true
  errorState.value = 'none'
  thumbErrors.value = new Set()
  resetUploadState()
  try {
    const d = await getDocument(documentId.value, shareId.value)
    doc.value = d
    uploadLimitReached.value = Boolean(d.share_upload_limit_reached)
    if (d.share_upload_only) {
      // Upload-only dropbox: strictly skip file & comment API calls
      files.value = []
      comments.value = []
      currentFileCount.value = null
      maxUploadCount.value = null
    } else {
      currentFileCount.value =
        typeof d.share_current_file_count === 'number' ? d.share_current_file_count : d.file_count
      maxUploadCount.value =
        typeof d.share_max_upload_count === 'number' ? d.share_max_upload_count : null
      const [fList, cList] = await Promise.all([
        listFiles(documentId.value, shareId.value).catch(() => [] as FileItem[]),
        listComments(documentId.value, shareId.value).catch(() => [] as CommentItem[]),
      ])
      files.value = fList
      comments.value = cList
    }
  } catch (err) {
    doc.value = null
    files.value = []
    comments.value = []
    const info = extractApiError(err)
    if (info.status === 403 && info.type === 'ShareExpired') {
      errorState.value = 'expired'
    } else {
      errorState.value = 'denied'
    }
  } finally {
    loading.value = false
  }
}

watch([documentId, shareId], () => {
  uploaderName.value = ''
  uploaderNote.value = ''
  void loadShared()
})

onMounted(() => {
  void appStore.refresh()
  void loadShared()
})

function openPreview(file: FileItem) {
  previewFileId.value = file.id
  previewOpen.value = true
}

function submitPdfExport() {
  if (!doc.value) return
  const url = buildDocumentPdfUrl(doc.value.id, {
    metadata: pdfForm.metadata,
    comments: pdfForm.comments,
    fitimagetopage: pdfForm.fitimagetopage,
    margin: pdfForm.margin,
    share: shareId.value,
  })
  window.open(url, '_blank', 'noopener')
  pdfDialogOpen.value = false
}

function addFilesToQueue(fileList: FileList | File[]) {
  if (uploadLimitReached.value || uploading.value) return
  uploadFormError.value = ''
  const arr = Array.from(fileList)
  for (const file of arr) {
    uploadQueue.value.push({
      key: `q-${++queueSeq}`,
      file,
      status: 'pending',
      progress: 0,
    })
  }
}

function onFileInputChange(ev: Event) {
  const input = ev.target as HTMLInputElement
  if (input.files && input.files.length > 0) {
    addFilesToQueue(input.files)
  }
  input.value = ''
}

function triggerFilePicker() {
  if (uploadLimitReached.value || uploading.value) return
  fileInputRef.value?.click()
}

function onDropFiles(ev: DragEvent) {
  dragging.value = false
  if (uploadLimitReached.value || uploading.value) return
  if (ev.dataTransfer?.files && ev.dataTransfer.files.length > 0) {
    addFilesToQueue(ev.dataTransfer.files)
  }
}

function removeQueueItem(key: string) {
  if (uploading.value) return
  uploadQueue.value = uploadQueue.value.filter((item) => item.key !== key)
}

function clearQueue() {
  if (uploading.value) return
  uploadQueue.value = []
  uploadFormError.value = ''
}

function mapUploadErrorMessage(type: string, fallback: string): string {
  if (type === 'ShareExpired') return t('document.share.error_share_expired')
  if (type === 'ShareUploadLimitReached') return t('document.share.error_limit_reached')
  if (type === 'QuotaReached') return t('document.share.error_quota_reached')
  if (type === 'ShareUploadNotAllowed') return t('document.share.error_upload_not_allowed')
  return fallback || t('document.share.upload_status_error')
}

async function startSequentialUpload() {
  if (!doc.value || uploading.value || uploadLimitReached.value) return
  const targetDocId = doc.value.id
  uploadFormError.value = ''

  if (requireUploaderName.value && !uploaderName.value.trim()) {
    uploadFormError.value = t('document.share.upload_name_required_error')
    return
  }

  const targets = uploadQueue.value.filter((item) => item.status === 'pending' || item.status === 'error')
  if (targets.length === 0) return

  uploading.value = true
  let succeededCount = 0
  let stopBatch = false

  try {
    for (const item of targets) {
      if (stopBatch) break
      item.status = 'uploading'
      item.progress = 0
      item.error = undefined
      try {
        const res = await uploadShareFile(shareId.value, targetDocId, item.file, {
          uploaderName: uploaderName.value.trim() || undefined,
          uploaderNote: uploaderNote.value.trim() || undefined,
          onProgress: (pct) => {
            item.progress = pct
          },
        })
        item.status = 'done'
        item.progress = 100
        item.savedName = res.name
        succeededCount++

        sessionReceipts.value.unshift({
          id: res.id,
          name: res.name,
          size: res.size,
          uploadedAt: Date.now(),
        })

        uploadLimitReached.value = Boolean(res.upload_limit_reached)
        if (!uploadOnly.value && typeof res.current_file_count === 'number') {
          currentFileCount.value = res.current_file_count
        }
        if (uploadLimitReached.value) {
          stopBatch = true
        }
      } catch (err) {
        const info = extractApiError(err)
        const friendly = mapUploadErrorMessage(info.type, info.message)
        item.status = 'error'
        item.error = friendly

        if (info.type === 'ShareExpired') {
          toast.add({
            severity: 'error',
            summary: t('document.share.expired_title'),
            detail: friendly,
            life: 5000,
          })
          errorState.value = 'expired'
          doc.value = null
          stopBatch = true
        } else if (info.type === 'ShareUploadLimitReached') {
          uploadLimitReached.value = true
          uploadFormError.value = friendly
          stopBatch = true
        } else if (info.type === 'QuotaReached' || info.type === 'ShareUploadNotAllowed') {
          uploadFormError.value = friendly
          stopBatch = true
        } else {
          uploadFormError.value = friendly
        }
      }
    }

    if (succeededCount > 0 && doc.value) {
      toast.add({
        severity: 'success',
        summary: t('document.share.upload_section_title'),
        detail: t('document.share.upload_success_toast', { count: succeededCount }),
        life: 3500,
      })
      // Keep only failed/remaining items in the queue; completed items appear in receipts / file list
      uploadQueue.value = uploadQueue.value.filter((item) => item.status !== 'done')
      if (!uploadOnly.value) {
        files.value = await listFiles(doc.value.id, shareId.value).catch(() => files.value)
      }
    }
  } finally {
    uploading.value = false
  }
}
</script>

<template>
  <div class="share-page" data-testid="share-view">
    <header class="share-header">
      <div class="share-brand">
        <img :src="'api/theme/image/logo?v=3.03'" alt="Logo" class="share-logo" />
        <span class="brand-wordmark">
          <span class="brand-formosa">Formosa</span><span class="brand-bear">Bear</span><span class="brand-v">V</span>
        </span>
      </div>
      <div class="share-header-actions">
        <template v-if="doc && allowExport && !uploadOnly">
          <a v-if="files.length > 0" :href="fileZipUrl(doc.id, shareId)" target="_blank" rel="noopener" class="btn-link">
            <Button :label="t('document.view.download_files')" icon="pi pi-download" severity="secondary" outlined size="small" />
          </a>
          <Button
            :label="t('document.view.export_pdf')"
            icon="pi pi-file-pdf"
            severity="secondary"
            outlined
            size="small"
            @click="pdfDialogOpen = true"
          />
        </template>
        <Button
          :icon="themeStore.isDark ? 'pi pi-sun' : 'pi pi-moon'"
          severity="secondary"
          text
          rounded
          @click="themeStore.toggleDarkMode()"
        />
      </div>
    </header>

    <main class="share-main">
      <div v-if="loading" class="state-card">
        <i class="pi pi-spin pi-spinner" /> {{ t('loading') }}
      </div>

      <!-- Dedicated Expired Share Card -->
      <div v-else-if="errorState === 'expired'" class="state-card expired-card" data-testid="share-expired">
        <div class="expired-icon-wrap">
          <i class="pi pi-clock" />
        </div>
        <h1 class="expired-title">{{ t('document.share.expired_title') }}</h1>
        <p class="expired-msg">{{ t('document.share.expired_message') }}</p>
      </div>

      <div v-else-if="errorState === 'denied' || !doc" class="state-card" data-testid="share-denied">
        <Message severity="error" :closable="false">
          {{ t('document.view.forbidden') }}
        </Message>
      </div>

      <!-- Upload-Only Dropbox Mode (Title + Instructions + Upload Panel + Session-Only Receipt) -->
      <div v-else-if="uploadOnly" class="dropbox-wrap" data-testid="share-dropbox-card">
        <div class="share-card">
          <h1 class="share-title" data-testid="share-doc-title">{{ doc.title }}</h1>
          <div class="share-meta">
            <Tag severity="warn" :value="t('document.share.mode_upload_only')" />
            <Tag
              v-if="shareExpireDate"
              severity="secondary"
              :value="t('document.share.expires_at', { date: formatDateTime(shareExpireDate) })"
            />
          </div>

          <div v-if="sanitizedDescription" class="share-desc" v-html="sanitizedDescription" />
          <p v-else class="dropbox-hint">{{ t('document.share.dropbox_instructions_hint') }}</p>

          <!-- Upload Panel -->
          <section class="upload-panel" data-testid="share-upload-panel">
            <div class="upload-panel-header">
              <h3>
                <i class="pi pi-cloud-upload" />
                {{ t('document.share.upload_section_title') }}
              </h3>
            </div>

            <Message
              v-if="uploadLimitReached"
              severity="warn"
              :closable="false"
              data-testid="share-limit-reached-banner"
            >
              {{ t('document.share.upload_limit_reached') }}
            </Message>

            <template v-else>
              <div class="uploader-meta-grid">
                <div class="field-col">
                  <label class="field-label">
                    {{
                      requireUploaderName
                        ? t('document.share.uploader_name_required')
                        : t('document.share.uploader_name_label')
                    }}
                  </label>
                  <InputText
                    v-model="uploaderName"
                    :maxlength="80"
                    :disabled="uploading"
                    :placeholder="t('document.share.uploader_name_placeholder')"
                    fluid
                    data-testid="share-uploader-name"
                  />
                </div>
                <div class="field-col">
                  <label class="field-label">{{ t('document.share.uploader_note_label') }}</label>
                  <InputText
                    v-model="uploaderNote"
                    :maxlength="300"
                    :disabled="uploading"
                    :placeholder="t('document.share.uploader_note_placeholder')"
                    fluid
                    data-testid="share-uploader-note"
                  />
                </div>
              </div>

              <div
                class="dropzone"
                :class="{ 'is-dragging': dragging, 'is-disabled': uploading }"
                data-testid="share-dropzone"
                @dragover.prevent="dragging = true"
                @dragleave.prevent="dragging = false"
                @drop.prevent="onDropFiles"
                @click="triggerFilePicker"
              >
                <input
                  ref="fileInputRef"
                  type="file"
                  multiple
                  class="hidden-file-input"
                  data-testid="share-file-input"
                  @change="onFileInputChange"
                />
                <i class="pi pi-cloud-upload dropzone-icon" />
                <div class="dropzone-title">{{ t('document.share.dropzone_prompt') }}</div>
                <div class="dropzone-sub">{{ t('document.share.dropzone_multi_hint') }}</div>
                <Button
                  type="button"
                  :label="t('document.share.select_files')"
                  icon="pi pi-folder-open"
                  size="small"
                  severity="secondary"
                  outlined
                  :disabled="uploading"
                  @click.stop="triggerFilePicker"
                />
              </div>

              <Message v-if="uploadFormError" severity="error" :closable="false" data-testid="share-upload-error">
                {{ uploadFormError }}
              </Message>

              <div v-if="uploadQueue.length > 0" class="queue-box" data-testid="share-upload-queue">
                <div v-for="item in uploadQueue" :key="item.key" class="queue-row">
                  <div class="queue-main">
                    <div class="queue-name-row">
                      <span class="queue-name">{{ item.file.name }}</span>
                      <span class="queue-size">{{ formatFileSize(item.file.size) }}</span>
                      <Tag
                        :severity="
                          item.status === 'done'
                            ? 'success'
                            : item.status === 'error'
                              ? 'danger'
                              : item.status === 'uploading'
                                ? 'info'
                                : 'secondary'
                        "
                        :value="
                          item.status === 'uploading'
                            ? t('document.share.upload_status_uploading', { percent: item.progress })
                            : item.status === 'done'
                              ? t('document.share.upload_status_done')
                              : item.status === 'error'
                                ? t('document.share.upload_status_error')
                                : t('document.share.upload_status_pending')
                        "
                      />
                    </div>
                    <ProgressBar v-if="item.status === 'uploading'" :value="item.progress" :show-value="false" class="queue-bar" />
                    <div v-if="item.error" class="queue-error">{{ item.error }}</div>
                  </div>
                  <Button
                    v-if="!uploading && item.status !== 'uploading'"
                    icon="pi pi-times"
                    severity="secondary"
                    text
                    rounded
                    size="small"
                    @click="removeQueueItem(item.key)"
                  />
                </div>

                <div class="queue-actions">
                  <Button
                    :label="t('document.share.clear_queue')"
                    severity="secondary"
                    outlined
                    size="small"
                    :disabled="uploading"
                    @click="clearQueue"
                  />
                  <Button
                    :label="t('document.share.start_upload', { count: pendingUploadCount })"
                    icon="pi pi-upload"
                    size="small"
                    :loading="uploading"
                    :disabled="pendingUploadCount === 0"
                    data-testid="share-upload-submit"
                    @click="startSequentialUpload"
                  />
                </div>
              </div>
            </template>
          </section>

          <!-- Session-Only Upload Receipt (No download or preview links; cleared on page refresh) -->
          <section v-if="sessionReceipts.length > 0" class="receipt-panel" data-testid="share-session-receipts">
            <div class="receipt-header">
              <h4>
                <i class="pi pi-check-circle" />
                {{ t('document.share.receipt_title') }} ({{ sessionReceipts.length }})
              </h4>
              <p class="receipt-note">{{ t('document.share.receipt_session_note') }}</p>
            </div>
            <div class="receipt-list">
              <div v-for="r in sessionReceipts" :key="r.id" class="receipt-row" data-testid="share-receipt-row">
                <i class="pi pi-file" />
                <span class="receipt-name">{{ r.name }}</span>
                <span class="receipt-meta">{{ formatFileSize(r.size) }}</span>
                <span class="receipt-meta">{{ formatDateTime(r.uploadedAt) }}</span>
              </div>
            </div>
          </section>
        </div>
      </div>

      <!-- Standard / Two-Way Share View -->
      <div v-else class="share-grid">
        <div class="share-card">
          <h1 class="share-title" data-testid="share-doc-title">{{ doc.title }}</h1>
          <div class="share-meta">
            <span>{{ formatDateTime(doc.create_date) }}</span>
            <span v-if="doc.language">· {{ getLanguageLabel(doc.language) }}</span>
            <Tag
              :severity="allowExport ? 'success' : 'secondary'"
              :value="allowExport ? t('document.share.mode_allow_export') : t('document.share.mode_preview_only')"
            />
            <Tag
              v-if="allowUpload"
              severity="info"
              :value="t('document.share.mode_allow_upload')"
            />
            <Tag
              v-if="shareExpireDate"
              severity="secondary"
              :value="t('document.share.expires_at', { date: formatDateTime(shareExpireDate) })"
            />
            <Tag
              v-if="allowUpload && maxUploadCount != null && currentFileCount != null"
              :severity="uploadLimitReached ? 'warn' : 'contrast'"
              :value="t('document.share.quota_badge', { current: currentFileCount, max: maxUploadCount })"
              data-testid="share-quota-badge"
            />
          </div>

          <div v-if="doc.tags?.length" class="tag-row">
            <span
              v-for="tg in doc.tags"
              :key="tg.id"
              class="tag-pill"
              :style="{ backgroundColor: tg.color || '#64748b' }"
            >
              {{ tg.name }}
            </span>
          </div>

          <div v-if="sanitizedDescription" class="share-desc" v-html="sanitizedDescription" />

          <!-- Two-Way Upload Panel -->
          <section v-if="allowUpload" class="upload-panel" data-testid="share-upload-panel">
            <div class="upload-panel-header">
              <h3>
                <i class="pi pi-cloud-upload" />
                {{ t('document.share.upload_section_title') }}
              </h3>
            </div>

            <Message
              v-if="uploadLimitReached"
              severity="warn"
              :closable="false"
              data-testid="share-limit-reached-banner"
            >
              {{ t('document.share.upload_limit_reached') }}
            </Message>

            <template v-else>
              <div class="uploader-meta-grid">
                <div class="field-col">
                  <label class="field-label">
                    {{
                      requireUploaderName
                        ? t('document.share.uploader_name_required')
                        : t('document.share.uploader_name_label')
                    }}
                  </label>
                  <InputText
                    v-model="uploaderName"
                    :maxlength="80"
                    :disabled="uploading"
                    :placeholder="t('document.share.uploader_name_placeholder')"
                    fluid
                    data-testid="share-uploader-name"
                  />
                </div>
                <div class="field-col">
                  <label class="field-label">{{ t('document.share.uploader_note_label') }}</label>
                  <InputText
                    v-model="uploaderNote"
                    :maxlength="300"
                    :disabled="uploading"
                    :placeholder="t('document.share.uploader_note_placeholder')"
                    fluid
                    data-testid="share-uploader-note"
                  />
                </div>
              </div>

              <div
                class="dropzone"
                :class="{ 'is-dragging': dragging, 'is-disabled': uploading }"
                data-testid="share-dropzone"
                @dragover.prevent="dragging = true"
                @dragleave.prevent="dragging = false"
                @drop.prevent="onDropFiles"
                @click="triggerFilePicker"
              >
                <input
                  ref="fileInputRef"
                  type="file"
                  multiple
                  class="hidden-file-input"
                  data-testid="share-file-input"
                  @change="onFileInputChange"
                />
                <i class="pi pi-cloud-upload dropzone-icon" />
                <div class="dropzone-title">{{ t('document.share.dropzone_prompt') }}</div>
                <div class="dropzone-sub">{{ t('document.share.dropzone_multi_hint') }}</div>
                <Button
                  type="button"
                  :label="t('document.share.select_files')"
                  icon="pi pi-folder-open"
                  size="small"
                  severity="secondary"
                  outlined
                  :disabled="uploading"
                  @click.stop="triggerFilePicker"
                />
              </div>

              <Message v-if="uploadFormError" severity="error" :closable="false" data-testid="share-upload-error">
                {{ uploadFormError }}
              </Message>

              <div v-if="uploadQueue.length > 0" class="queue-box" data-testid="share-upload-queue">
                <div v-for="item in uploadQueue" :key="item.key" class="queue-row">
                  <div class="queue-main">
                    <div class="queue-name-row">
                      <span class="queue-name">{{ item.file.name }}</span>
                      <span class="queue-size">{{ formatFileSize(item.file.size) }}</span>
                      <Tag
                        :severity="
                          item.status === 'done'
                            ? 'success'
                            : item.status === 'error'
                              ? 'danger'
                              : item.status === 'uploading'
                                ? 'info'
                                : 'secondary'
                        "
                        :value="
                          item.status === 'uploading'
                            ? t('document.share.upload_status_uploading', { percent: item.progress })
                            : item.status === 'done'
                              ? t('document.share.upload_status_done')
                              : item.status === 'error'
                                ? t('document.share.upload_status_error')
                                : t('document.share.upload_status_pending')
                        "
                      />
                    </div>
                    <ProgressBar v-if="item.status === 'uploading'" :value="item.progress" :show-value="false" class="queue-bar" />
                    <div v-if="item.error" class="queue-error">{{ item.error }}</div>
                  </div>
                  <Button
                    v-if="!uploading && item.status !== 'uploading'"
                    icon="pi pi-times"
                    severity="secondary"
                    text
                    rounded
                    size="small"
                    @click="removeQueueItem(item.key)"
                  />
                </div>

                <div class="queue-actions">
                  <Button
                    :label="t('document.share.clear_queue')"
                    severity="secondary"
                    outlined
                    size="small"
                    :disabled="uploading"
                    @click="clearQueue"
                  />
                  <Button
                    :label="t('document.share.start_upload', { count: pendingUploadCount })"
                    icon="pi pi-upload"
                    size="small"
                    :loading="uploading"
                    :disabled="pendingUploadCount === 0"
                    data-testid="share-upload-submit"
                    @click="startSequentialUpload"
                  />
                </div>
              </div>
            </template>
          </section>

          <div class="files-bar">
            <h3>
              <i class="pi pi-paperclip" />
              {{ t('document.view.content.content') }} ({{ files.length }})
            </h3>
            <div class="mode-btns">
              <Button
                icon="pi pi-list"
                :severity="displayMode === 'list' ? 'primary' : 'secondary'"
                :outlined="displayMode !== 'list'"
                size="small"
                @click="displayMode = 'list'"
              />
              <Button
                icon="pi pi-th-large"
                :severity="displayMode === 'grid' ? 'primary' : 'secondary'"
                :outlined="displayMode !== 'grid'"
                size="small"
                @click="displayMode = 'grid'"
              />
            </div>
          </div>

          <div v-if="files.length > 0 && displayMode === 'grid'" class="file-grid">
            <div v-for="file in files" :key="file.id" class="file-card" data-testid="share-file-card" @click="openPreview(file)">
              <div class="file-thumb">
                <img
                  v-if="!thumbErrors.has(file.id)"
                  :src="fileDataUrl(file.id, { size: 'thumb', share: shareId })"
                  :alt="file.name"
                  @error="markThumbError(file.id)"
                />
                <i
                  v-else
                  :class="getFileIconClass(file.mimetype, file.name)"
                  class="file-icon"
                  :style="{ color: getFileIconColor(file.mimetype, file.name) }"
                />
              </div>
              <div class="file-name" :title="file.name">{{ file.name }}</div>
              <div class="file-sub">
                <span>{{ formatFileSize(file.size) }}</span>
                <span>v{{ (file.version ?? 0) + 1 }}.0</span>
              </div>
            </div>
          </div>

          <div v-else-if="files.length > 0 && displayMode === 'list'" class="table-wrap">
            <table class="file-table">
              <thead>
                <tr>
                  <th>{{ t('document.view.content.col_filename') }}</th>
                  <th>{{ t('document.view.content.col_type') }}</th>
                  <th>{{ t('document.view.content.col_size') }}</th>
                  <th>{{ t('document.view.content.col_version') }}</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="file in files" :key="file.id" class="clickable-row" @click="openPreview(file)">
                  <td>{{ file.name }}</td>
                  <td>{{ file.mimetype }}</td>
                  <td>{{ formatFileSize(file.size) }}</td>
                  <td>v{{ (file.version ?? 0) + 1 }}.0</td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>

        <aside class="share-comments">
          <div class="comments-title">
            <i class="pi pi-comments" />
            <span>{{ t('document.view.comments') }}</span>
          </div>
          <div v-if="comments.length === 0" class="comments-empty">
            {{ t('document.view.no_comments') }}
          </div>
          <div v-else class="comments-list">
            <div v-for="c in comments" :key="c.id" class="comment-box">
              <strong>{{ c.creator_name || c.creator }}</strong>
              <p>{{ c.content }}</p>
              <span class="comment-date">{{ formatDate(c.create_date) }}</span>
            </div>
          </div>
        </aside>
      </div>
    </main>

    <FilePreviewModal
      v-if="!uploadOnly"
      v-model:visible="previewOpen"
      v-model:active-file-id="previewFileId"
      :files="files"
      :document="doc"
      :share-id="shareId"
      :share-allow-export="allowExport"
    />

    <Dialog
      v-if="!uploadOnly"
      v-model:visible="pdfDialogOpen"
      modal
      :header="t('document.pdf.export_title')"
      :style="{ width: '26rem', maxWidth: '95vw' }"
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
  </div>
</template>

<style scoped>
.share-page {
  min-height: 100vh;
  background: var(--fbv-bg-page);
  color: var(--fbv-text-color);
  display: flex;
  flex-direction: column;
}

.share-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 10px 20px;
  background: var(--fbv-surface-card);
  border-bottom: 1px solid var(--fbv-border-color);
}

.share-brand {
  display: flex;
  align-items: center;
  gap: 8px;
}

.share-logo {
  height: 28px;
  width: auto;
}

.brand-wordmark {
  font-weight: 800;
  font-size: 1.05rem;
}

.brand-formosa {
  color: #0284c7;
}

.brand-bear {
  color: var(--fbv-text-color);
}

.brand-v {
  display: inline-block;
  margin-left: 2px;
  padding: 0 5px;
  border-radius: 4px;
  background: #f59e0b;
  color: #111827;
  font-size: 0.85rem;
}

.share-header-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.btn-link {
  text-decoration: none;
}

.share-main {
  max-width: 1200px;
  width: 100%;
  margin: 20px auto;
  padding: 0 16px;
}

.state-card {
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border-color);
  border-radius: 10px;
  padding: 36px;
  text-align: center;
}

.expired-card {
  max-width: 540px;
  margin: 36px auto;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
}

.expired-icon-wrap {
  width: 56px;
  height: 56px;
  border-radius: 999px;
  background: color-mix(in srgb, #ef4444 15%, transparent);
  color: #ef4444;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 1.7rem;
}

.expired-title {
  margin: 4px 0 0;
  font-size: 1.3rem;
}

.expired-msg {
  margin: 0;
  color: var(--fbv-text-muted);
  font-size: 0.92rem;
  line-height: 1.5;
}

.dropbox-wrap {
  max-width: 760px;
  margin: 0 auto;
}

.dropbox-hint {
  margin: 12px 0 0;
  color: var(--fbv-text-muted);
  font-size: 0.9rem;
}

.share-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 280px;
  gap: 16px;
  align-items: start;
}

.share-card,
.share-comments {
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border-color);
  border-radius: 10px;
  padding: 20px;
}

.share-title {
  margin: 0;
  font-size: 1.4rem;
}

.share-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 6px;
  font-size: 0.86rem;
  color: var(--fbv-text-muted);
}

.tag-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 10px;
}

.tag-pill {
  color: #fff;
  font-size: 0.76rem;
  padding: 2px 9px;
  border-radius: 999px;
}

.share-desc {
  margin-top: 14px;
  padding: 12px 14px;
  border-radius: 8px;
  background: var(--fbv-surface-subtle);
  white-space: pre-wrap;
}

/* Upload Panel */
.upload-panel {
  margin-top: 18px;
  padding: 16px;
  border: 1px solid var(--fbv-border-color);
  border-radius: 8px;
  background: var(--fbv-surface-subtle);
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.upload-panel-header h3 {
  margin: 0;
  font-size: 1rem;
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.uploader-meta-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.field-col {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.field-label {
  font-size: 0.84rem;
  font-weight: 600;
}

.dropzone {
  position: relative;
  border: 2px dashed var(--fbv-border-color);
  border-radius: 8px;
  padding: 24px 16px;
  text-align: center;
  background: var(--fbv-surface-card);
  cursor: pointer;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  transition: border-color 0.15s ease, background-color 0.15s ease;
}

.dropzone:hover,
.dropzone.is-dragging {
  border-color: var(--p-primary-color);
  background: color-mix(in srgb, var(--p-primary-color) 6%, var(--fbv-surface-card));
}

.dropzone.is-disabled {
  opacity: 0.65;
  pointer-events: none;
}

.hidden-file-input {
  display: none;
}

.dropzone-icon {
  font-size: 2rem;
  color: var(--p-primary-color);
}

.dropzone-title {
  font-weight: 600;
  font-size: 0.94rem;
}

.dropzone-sub {
  font-size: 0.8rem;
  color: var(--fbv-text-muted);
}

.queue-box {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border-color);
}

.queue-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 0;
  border-bottom: 1px solid var(--fbv-border-color);
}

.queue-row:last-of-type {
  border-bottom: none;
}

.queue-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.queue-name-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.queue-name {
  font-weight: 600;
  font-size: 0.88rem;
  word-break: break-all;
}

.queue-size {
  font-size: 0.78rem;
  color: var(--fbv-text-muted);
}

.queue-bar {
  height: 6px;
}

.queue-error {
  font-size: 0.8rem;
  color: var(--p-red-500, #ef4444);
}

.queue-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  padding-top: 6px;
}

/* Session Receipt */
.receipt-panel {
  margin-top: 16px;
  padding: 14px 16px;
  border-radius: 8px;
  border: 1px solid color-mix(in srgb, #22c55e 40%, var(--fbv-border-color));
  background: color-mix(in srgb, #22c55e 7%, var(--fbv-surface-card));
}

.receipt-header h4 {
  margin: 0;
  font-size: 0.95rem;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: #16a34a;
}

.receipt-note {
  margin: 4px 0 10px;
  font-size: 0.78rem;
  color: var(--fbv-text-muted);
}

.receipt-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.receipt-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 0.86rem;
  padding: 6px 8px;
  border-radius: 6px;
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border-color);
}

.receipt-name {
  font-weight: 600;
  flex: 1;
  min-width: 140px;
  word-break: break-all;
}

.receipt-meta {
  font-size: 0.78rem;
  color: var(--fbv-text-muted);
}

.files-bar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-top: 18px;
  margin-bottom: 10px;
}

.files-bar h3 {
  margin: 0;
  font-size: 1rem;
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.mode-btns {
  display: flex;
  gap: 4px;
}

.file-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(170px, 1fr));
  gap: 12px;
}

.file-card {
  border: 1px solid var(--fbv-border-color);
  border-radius: 8px;
  padding: 10px;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.file-card:hover {
  border-color: var(--p-primary-color);
}

.file-thumb {
  height: 110px;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--fbv-surface-subtle);
  border-radius: 6px;
  overflow: hidden;
}

.file-thumb img {
  max-width: 100%;
  max-height: 100%;
  object-fit: contain;
}

.file-icon {
  font-size: 2rem;
  color: var(--p-primary-color);
}

.file-name {
  font-weight: 600;
  font-size: 0.85rem;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.file-sub {
  display: flex;
  justify-content: space-between;
  font-size: 0.75rem;
  color: var(--fbv-text-muted);
}

.table-wrap {
  overflow-x: auto;
}

.file-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.88rem;
}

.file-table th,
.file-table td {
  padding: 8px 10px;
  border-bottom: 1px solid var(--fbv-border-color);
  text-align: left;
}

.clickable-row {
  cursor: pointer;
}

.clickable-row:hover {
  background: var(--fbv-surface-subtle);
}

.comments-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 600;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--fbv-border-color);
  margin-bottom: 10px;
}

.comments-empty {
  text-align: center;
  color: var(--fbv-text-muted);
  font-size: 0.86rem;
  padding: 14px 0;
}

.comments-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.comment-box {
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--fbv-surface-subtle);
}

.comment-box p {
  margin: 4px 0;
  font-size: 0.88rem;
  white-space: pre-wrap;
}

.comment-date {
  font-size: 0.74rem;
  color: var(--fbv-text-muted);
}

.dialog-stack {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.check-row {
  display: flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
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
}

@media (max-width: 900px) {
  .share-grid {
    grid-template-columns: 1fr;
  }

  .uploader-meta-grid {
    grid-template-columns: 1fr;
  }
}
</style>

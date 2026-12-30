<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { useToast } from 'primevue/usetoast'
import { useConfirm } from 'primevue/useconfirm'
import DOMPurify from 'dompurify'
import Button from 'primevue/button'
import Dialog from 'primevue/dialog'
import InputText from 'primevue/inputtext'
import ProgressBar from 'primevue/progressbar'
import Tag from 'primevue/tag'
import FilePreviewModal from '@/components/FilePreviewModal.vue'
import FileVersionsDialog from '@/components/FileVersionsDialog.vue'
import type { DocumentDetail } from '@/api/document'
import {
  deleteFile,
  fileDataUrl,
  listFiles,
  renameFile,
  reorderFiles,
  reprocessFile,
  uploadFile,
  type FileItem,
} from '@/api/file'
import {
  buildOnlyOfficeEditorUrl,
  isOnlyOfficeEditable,
  isOnlyOfficeViewable,
} from '@/api/onlyoffice'
import { extractApiError } from '@/api/client'
import {
  canDownloadFile,
  formatDate,
  formatFileSize,
  getFileIconClass,
  getFileIconColor,
  hasNativeThumbnail,
} from '@/utils/format'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import { useDirectoryStore } from '@/stores/directory'

const props = defineProps<{
  document: DocumentDetail
}>()

const emit = defineEmits<{
  (e: 'files-updated', count: number): void
}>()

const { t } = useI18n()
const router = useRouter()
const toast = useToast()
const confirm = useConfirm()
const appStore = useAppStore()
const authStore = useAuthStore()
const directory = useDirectoryStore()

const files = ref<FileItem[]>([])
const loadingFiles = ref(false)
const displayMode = ref<'grid' | 'list'>(
  localStorage.getItem('fileDisplayMode') === 'list' ? 'list' : 'grid',
)
const dragging = ref(false)
const uploadInputRef = ref<HTMLInputElement | null>(null)
const newVersionInputRef = ref<HTMLInputElement | null>(null)
const newVersionTargetFile = ref<FileItem | null>(null)
const thumbErrors = ref<Set<string>>(new Set())
const uploadQueue = ref<Array<{ name: string; progress: number; error?: string }>>([])

const previewOpen = ref(false)
const previewFileId = ref('')

const versionsOpen = ref(false)
const versionsFile = ref<FileItem | null>(null)

const renameOpen = ref(false)
const renameTarget = ref<FileItem | null>(null)
const renameName = ref('')
const renameSaving = ref(false)

let pollTimer: ReturnType<typeof setInterval> | null = null
let pollMode: 'none' | 'processing' | 'editing' = 'none'
let ooRefreshTimers: Array<ReturnType<typeof setTimeout>> = []
const openedOnlyOfficeSession = ref(false)

const onlyOfficeAvailable = computed(
  () =>
    Boolean(appStore.info?.onlyoffice_enabled) &&
    !authStore.isAnonymous &&
    authStore.user?.username !== 'guest',
)

function canEditInOnlyOffice(file: FileItem): boolean {
  const isFileExempt =
    Boolean(props.document.download_exempt) ||
    Boolean(file.creator && authStore.user?.username && file.creator === authStore.user.username)
  if (props.document.download_blocked_by_tag && !isFileExempt) {
    return false
  }
  return (
    onlyOfficeAvailable.value &&
    Boolean(props.document.writable) &&
    !authStore.isImpersonating &&
    !appStore.isBackingUp &&
    !appStore.isRestoring &&
    file.latest_version !== false &&
    isOnlyOfficeEditable(file.name, appStore.info?.onlyoffice_editable_types)
  )
}

function canViewInOnlyOffice(file: FileItem): boolean {
  return !props.document.workflow_delegated_only && onlyOfficeAvailable.value && isOnlyOfficeViewable(file.name)
}

function openInOnlyOffice(file: FileItem, mode: 'edit' | 'view') {
  const url = buildOnlyOfficeEditorUrl(props.document.id, file.id, mode)
  openedOnlyOfficeSession.value = true
  window.open(url, '_blank', 'noopener')
}

function clearOoRefreshTimers() {
  for (const tmr of ooRefreshTimers) {
    clearTimeout(tmr)
  }
  ooRefreshTimers = []
}

function onVisibilityOrFocusRefresh() {
  if (typeof document !== 'undefined' && document.visibilityState === 'hidden') return
  const hasEditing = files.value.some((f) => (f.editing_users_count ?? 0) > 0)
  if (!openedOnlyOfficeSession.value && !hasEditing) return
  void loadFiles(true)
  if (openedOnlyOfficeSession.value) {
    clearOoRefreshTimers()
    ooRefreshTimers.push(
      setTimeout(() => {
        if (typeof document === 'undefined' || document.visibilityState !== 'hidden') {
          void loadFiles(true)
        }
      }, 12000),
      setTimeout(() => {
        openedOnlyOfficeSession.value = false
        if (typeof document === 'undefined' || document.visibilityState !== 'hidden') {
          void loadFiles(true)
        }
      }, 20000),
    )
  }
}

const sanitizedDescription = computed(() =>
  props.document.description ? DOMPurify.sanitize(props.document.description) : '',
)

const dcFields = computed(() => {
  const doc = props.document
  const rows: Array<{ label: string; value: string }> = []
  if (doc.subject) rows.push({ label: t('document.subject'), value: doc.subject })
  if (doc.identifier) rows.push({ label: t('document.identifier'), value: doc.identifier })
  if (doc.publisher) rows.push({ label: t('document.publisher'), value: doc.publisher })
  if (doc.format) rows.push({ label: t('document.format'), value: doc.format })
  if (doc.source) rows.push({ label: t('document.source'), value: doc.source })
  if (doc.type) rows.push({ label: t('document.type'), value: doc.type })
  if (doc.coverage) rows.push({ label: t('document.coverage'), value: doc.coverage })
  if (doc.rights) rows.push({ label: t('document.rights'), value: doc.rights })
  return rows
})

const populatedMetadata = computed(() =>
  (props.document.metadata || []).filter((m) => m.value !== null && m.value !== undefined && m.value !== ''),
)

watch(displayMode, (v) => {
  localStorage.setItem('fileDisplayMode', v)
})

function mergeFileList(list: FileItem[]): FileItem[] {
  const prevById = new Map(files.value.map((f) => [f.id, f]))
  const now = Date.now()
  return list.map((f) => {
    const prev = prevById.get(f.id)
    const unchanged = prev && prev.size === f.size && prev.processing === f.processing && prev.version === f.version
    return { ...f, thumbTimestamp: unchanged ? prev.thumbTimestamp : now }
  })
}

function syncPoll() {
  const hasProc = files.value.some((f) => f.processing)
  const hasEditing = files.value.some((f) => (f.editing_users_count ?? 0) > 0)
  const targetMode: 'none' | 'processing' | 'editing' = hasProc ? 'processing' : hasEditing ? 'editing' : 'none'

  if (targetMode === pollMode) return
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
  pollMode = targetMode

  if (targetMode === 'none') return
  const intervalMs = targetMode === 'processing' ? 3000 : 10000
  pollTimer = setInterval(async () => {
    if (typeof document !== 'undefined' && document.visibilityState === 'hidden') return
    try {
      const list = await listFiles(props.document.id)
      files.value = mergeFileList(list)
      syncPoll()
    } catch {
      // Ignore
    }
  }, intervalMs)
}

async function loadFiles(silent = false) {
  if (!silent) {
    loadingFiles.value = true
  }
  try {
    const list = await listFiles(props.document.id)
    files.value = silent ? mergeFileList(list) : list.map((f) => ({ ...f, thumbTimestamp: Date.now() }))
    if (!silent) {
      thumbErrors.value = new Set()
    }
    emit('files-updated', list.length)
    syncPoll()
  } catch {
    if (!silent) {
      files.value = []
    }
  } finally {
    if (!silent) {
      loadingFiles.value = false
    }
  }
}

function showThumbnail(file: FileItem): boolean {
  return hasNativeThumbnail(file.mimetype) && !thumbErrors.value.has(file.id)
}

function markThumbError(fileId: string) {
  const next = new Set(thumbErrors.value)
  next.add(fileId)
  thumbErrors.value = next
}

function triggerUploadNewVersion(file: FileItem) {
  newVersionTargetFile.value = file
  newVersionInputRef.value?.click()
}

async function onNewVersionFileChange(ev: Event) {
  const input = ev.target as HTMLInputElement
  const picked = input.files?.[0]
  input.value = ''
  if (!picked || !newVersionTargetFile.value) return
  const target = newVersionTargetFile.value
  const entry = { name: picked.name, progress: 0, error: '' }
  uploadQueue.value.push(entry)
  try {
    await uploadFile(picked, {
      documentId: props.document.id,
      previousFileId: target.id,
      onProgress: (pct) => {
        entry.progress = pct
      },
    })
    entry.progress = 100
    await authStore.refreshUser()
    toast.add({
      severity: 'success',
      summary: t('document.view.content.upload_new_version'),
      detail: picked.name,
      life: 3000,
    })
  } catch (err) {
    entry.error = extractApiError(err).message || t('document.view.content.upload_error')
    toast.add({
      severity: 'error',
      summary: t('document.view.content.upload_new_version'),
      detail: entry.error,
      life: 5000,
    })
  } finally {
    newVersionTargetFile.value = null
    uploadQueue.value = uploadQueue.value.filter((q) => q.error)
    await loadFiles()
  }
}

async function triggerReprocess(file: FileItem) {
  try {
    await reprocessFile(file.id)
    file.processing = true
    syncPoll()
    toast.add({
      severity: 'info',
      summary: t('document.view.content.reprocess_file'),
      detail: file.name,
      life: 3000,
    })
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('document.view.content.reprocess_file'),
      detail: extractApiError(err).message,
      life: 4000,
    })
  }
}

watch(
  () => props.document.id,
  () => {
    loadFiles()
  },
)

onMounted(() => {
  directory.ensureLoaded()
  loadFiles()
  if (typeof window !== 'undefined') {
    window.addEventListener('focus', onVisibilityOrFocusRefresh)
  }
  if (typeof document !== 'undefined') {
    document.addEventListener('visibilitychange', onVisibilityOrFocusRefresh)
  }
})

onBeforeUnmount(() => {
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
  pollMode = 'none'
  clearOoRefreshTimers()
  if (typeof window !== 'undefined') {
    window.removeEventListener('focus', onVisibilityOrFocusRefresh)
  }
  if (typeof document !== 'undefined') {
    document.removeEventListener('visibilitychange', onVisibilityOrFocusRefresh)
  }
})

function allowDownload(file: FileItem): boolean {
  return canDownloadFile(appStore.info, authStore.user, file, props.document)
}

function openPreview(file: FileItem) {
  previewFileId.value = file.id
  previewOpen.value = true
}

function openVersions(file: FileItem) {
  if (!props.document.writable) return
  versionsFile.value = file
  versionsOpen.value = true
}

function openRename(file: FileItem) {
  renameTarget.value = file
  renameName.value = file.name
  renameOpen.value = true
}

async function submitRename() {
  if (!renameTarget.value || !renameName.value.trim()) return
  renameSaving.value = true
  try {
    await renameFile(renameTarget.value.id, { name: renameName.value.trim() })
    renameOpen.value = false
    await loadFiles()
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('document.edit.rename_error'),
      detail: extractApiError(err).message,
      life: 4000,
    })
  } finally {
    renameSaving.value = false
  }
}

async function confirmDeleteFile(file: FileItem) {
  try {
    await appStore.refresh()
  } catch {
    // Fall back to cached appStore.info
  }
  const baseMsg = t('document.view.content.delete_file_message')
  let extraNotice = ''
  if (appStore.info?.file_delete) {
    extraNotice = t('document.view.content.delete_file_permanent_warning')
  } else {
    const currentUsername = authStore.user?.username || ''
    const fileCreator = file.creator || ''
    const docCreator = props.document.creator || ''
    const isFileCreator = Boolean(fileCreator && currentUsername && fileCreator === currentUsername)
    const isDocCreator = Boolean(docCreator && currentUsername && docCreator === currentUsername)
    if (!isFileCreator && !isDocCreator) {
      if (fileCreator && docCreator && fileCreator !== docCreator) {
        extraNotice = t('document.view.content.delete_file_trash_dual_owners_notice', {
          fileCreator: directory.formatUserDisplay(fileCreator),
          docCreator: directory.formatUserDisplay(docCreator, props.document.creator_name),
        })
      } else {
        const ownerUsername = fileCreator || docCreator
        if (ownerUsername) {
          const ownerDisplay = ownerUsername === docCreator
            ? directory.formatUserDisplay(docCreator, props.document.creator_name)
            : directory.formatUserDisplay(ownerUsername)
          extraNotice = t('document.view.content.delete_file_trash_creator_notice', {
            creator: ownerDisplay,
          })
        }
      }
    }
  }
  const fullMessage = extraNotice ? `${baseMsg} ${extraNotice}` : baseMsg
  confirm.require({
    header: t('document.view.content.delete_file_title'),
    message: fullMessage,
    icon: 'pi pi-exclamation-triangle',
    acceptLabel: t('delete'),
    rejectLabel: t('cancel'),
    acceptClass: 'p-button-danger',
    accept: async () => {
      try {
        await deleteFile(file.id)
        await authStore.refreshUser()
        await loadFiles()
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

async function moveFile(index: number, delta: number) {
  const target = index + delta
  if (target < 0 || target >= files.value.length) return
  const next = [...files.value]
  const [moved] = next.splice(index, 1)
  next.splice(target, 0, moved)
  files.value = next
  try {
    await reorderFiles(
      props.document.id,
      next.map((f) => f.id),
    )
  } catch (err) {
    toast.add({ severity: 'error', summary: 'Reorder', detail: extractApiError(err).message, life: 3000 })
    await loadFiles()
  }
}

async function handleUploadFiles(fileList: FileList | File[]) {
  const list = Array.from(fileList)
  if (!list.length) return
  for (const f of list) {
    const entry = { name: f.name, progress: 0, error: '' }
    uploadQueue.value.push(entry)
    try {
      await uploadFile(f, {
        documentId: props.document.id,
        onProgress: (pct) => {
          entry.progress = pct
        },
      })
      entry.progress = 100
      await authStore.refreshUser()
    } catch (err) {
      const apiErr = extractApiError(err)
      if (apiErr.type === 'QuotaReached') entry.error = t('document.view.content.upload_error_quota')
      else if (apiErr.type === 'FileNameDuplicate') entry.error = t('document.view.content.upload_error_duplicate')
      else entry.error = apiErr.message || t('document.view.content.upload_error')
      toast.add({
        severity: 'error',
        summary: t('document.view.content.upload_error'),
        detail: `${f.name}: ${entry.error}`,
        life: 5000,
      })
    }
  }
  uploadQueue.value = uploadQueue.value.filter((q) => q.error)
  await loadFiles()
}

function onFileInputChange(ev: Event) {
  const input = ev.target as HTMLInputElement
  if (input.files) {
    handleUploadFiles(input.files)
    input.value = ''
  }
}

function onDrop(ev: DragEvent) {
  dragging.value = false
  if (props.document.writable && ev.dataTransfer?.files?.length) {
    handleUploadFiles(ev.dataTransfer.files)
  }
}

function formatMetaValue(m: DocumentDetail['metadata'][number]): string {
  if (m.type === 'DATE') return formatDate(Number(m.value))
  if (m.type === 'BOOLEAN') return m.value ? t('yes') : t('no')
  return String(m.value ?? '')
}
</script>

<template>
  <div
    class="content-wrap"
    :class="{ dragging }"
    @dragover.prevent="document.writable && (dragging = true)"
    @dragleave.prevent="dragging = false"
    @drop.prevent="onDrop"
  >
    <!-- Description -->
    <div v-if="sanitizedDescription" class="doc-description" v-html="sanitizedDescription" />

    <!-- Metadata / Dublin Core / Contributors / Relations -->
    <dl
      v-if="dcFields.length || populatedMetadata.length || document.contributors?.length || document.relations?.length"
      class="meta-dl"
    >
      <template v-for="row in dcFields" :key="row.label">
        <dt>{{ row.label }}</dt>
        <dd>{{ row.value }}</dd>
      </template>

      <template v-if="document.contributors?.length">
        <dt>{{ t('document.contributors') }}</dt>
        <dd class="chip-dd">
          <Tag
            v-for="c in document.contributors"
            :key="c.username"
            severity="secondary"
            :value="directory.formatUserDisplay(c.username, c.name)"
          />
        </dd>
      </template>

      <template v-if="document.relations?.length">
        <dt>{{ t('document.relations') }}</dt>
        <dd class="chip-dd">
          <Button
            v-for="rel in document.relations"
            :key="rel.id"
            :label="rel.title"
            icon="pi pi-link"
            link
            size="small"
            @click="router.push({ name: 'document-view', params: { id: rel.id } })"
          />
        </dd>
      </template>

      <template v-for="m in populatedMetadata" :key="m.id">
        <dt>{{ m.name }}</dt>
        <dd>{{ formatMetaValue(m) }}</dd>
      </template>
    </dl>

    <!-- Files toolbar -->
    <div class="files-toolbar">
      <div class="files-left">
        <input
          ref="uploadInputRef"
          type="file"
          multiple
          style="display: none;"
          @change="onFileInputChange"
        />
        <input
          ref="newVersionInputRef"
          type="file"
          style="display: none;"
          @change="onNewVersionFileChange"
        />
        <Button
          v-if="document.writable"
          :label="t('document.view.content.add_files')"
          icon="pi pi-upload"
          size="small"
          data-testid="doc-upload-file-btn"
          @click="uploadInputRef?.click()"
        />
      </div>
      <div class="files-right">
        <Button
          icon="pi pi-list"
          :severity="displayMode === 'list' ? 'primary' : 'secondary'"
          :outlined="displayMode !== 'list'"
          size="small"
          :title="t('document.view.content.display_mode_list')"
          @click="displayMode = 'list'"
        />
        <Button
          icon="pi pi-th-large"
          :severity="displayMode === 'grid' ? 'primary' : 'secondary'"
          :outlined="displayMode !== 'grid'"
          size="small"
          :title="t('document.view.content.display_mode_grid')"
          @click="displayMode = 'grid'"
        />
      </div>
    </div>

    <!-- Active upload progress -->
    <div v-if="uploadQueue.length > 0" class="upload-queue">
      <div v-for="(u, idx) in uploadQueue" :key="idx" class="upload-row">
        <div class="upload-label">
          <span>{{ u.name }}</span>
          <span v-if="u.error" class="upload-err">{{ u.error }}</span>
          <span v-else>{{ u.progress }}%</span>
        </div>
        <ProgressBar v-if="!u.error" :value="u.progress" :show-value="false" style="height: 6px;" />
      </div>
    </div>

    <!-- Drop zone hint when empty -->
    <div
      v-if="!loadingFiles && files.length === 0 && document.writable"
      class="empty-drop"
      @click="uploadInputRef?.click()"
    >
      <i class="pi pi-cloud-upload" />
      <span>{{ t('document.view.content.drop_zone') }}</span>
    </div>

    <!-- Grid Mode -->
    <div v-if="files.length > 0 && displayMode === 'grid'" class="file-grid" data-testid="doc-files-grid">
      <div v-for="(file, idx) in files" :key="file.id" class="file-card" data-testid="doc-file-card">
        <div class="file-thumb" @click="openPreview(file)">
          <i v-if="file.processing" class="pi pi-spin pi-spinner proc-badge" :title="t('document.view.content.file_processing_indicator')" />
          <img
            v-if="showThumbnail(file)"
            :src="fileDataUrl(file.id, { size: 'thumb', ts: file.thumbTimestamp })"
            :alt="file.name"
            @error="markThumbError(file.id)"
          />
          <i
            v-else
            :class="getFileIconClass(file.mimetype, file.name)"
            class="file-thumb-icon"
            :style="{ color: getFileIconColor(file.mimetype, file.name) }"
          />
          <i
            v-if="showThumbnail(file)"
            :class="getFileIconClass(file.mimetype, file.name)"
            class="file-corner-badge"
            :style="{ color: getFileIconColor(file.mimetype, file.name) }"
          />
        </div>
        <div class="file-name" :title="file.name" @click="openPreview(file)">
          {{ file.name }}
        </div>
        <div class="file-sub">
          <span>{{ formatFileSize(file.size) }}</span>
          <span>{{ file.version_label || `v${(file.version ?? 0) + 1}.0` }}</span>
        </div>
        <div v-if="file.processing" class="file-editing-row">
          <Tag
            :value="t('file.view.ocr_processing_badge')"
            icon="pi pi-spin pi-spinner"
            severity="info"
            data-testid="doc-file-processing-badge"
          />
        </div>
        <div v-if="(file.editing_users_count ?? 0) > 0" class="file-editing-row">
          <Tag
            :value="t('onlyoffice.editing_users_badge', { count: file.editing_users_count })"
            icon="pi pi-users"
            severity="warn"
            data-testid="doc-file-editing-badge"
          />
        </div>
        <div class="file-actions">
          <Button
            icon="pi pi-eye"
            severity="secondary"
            text
            rounded
            size="small"
            :title="t('open')"
            data-testid="doc-file-preview-btn"
            @click="openPreview(file)"
          />
          <Button
            v-if="canEditInOnlyOffice(file)"
            icon="pi pi-file-edit"
            severity="success"
            text
            rounded
            size="small"
            :title="t('onlyoffice.edit_online')"
            data-testid="doc-file-onlyoffice-edit-btn"
            @click="openInOnlyOffice(file, 'edit')"
          />
          <Button
            v-if="canViewInOnlyOffice(file)"
            icon="pi pi-desktop"
            severity="info"
            text
            rounded
            size="small"
            :title="t('onlyoffice.view_in_onlyoffice')"
            data-testid="doc-file-onlyoffice-view-btn"
            @click="openInOnlyOffice(file, 'view')"
          />
          <a
            v-if="allowDownload(file)"
            :href="fileDataUrl(file.id, { download: true })"
            target="_blank"
            rel="noopener"
            class="icon-link"
            :title="t('download')"
          >
            <Button icon="pi pi-download" severity="secondary" text rounded size="small" />
          </a>
          <Button
            v-if="document.writable"
            icon="pi pi-history"
            severity="secondary"
            text
            rounded
            size="small"
            :title="t('document.view.content.open_versions')"
            data-testid="doc-file-versions-btn"
            @click="openVersions(file)"
          />
          <Button
            v-if="document.writable"
            icon="pi pi-cloud-upload"
            severity="secondary"
            text
            rounded
            size="small"
            :title="t('document.view.content.upload_new_version')"
            data-testid="doc-file-new-version-btn"
            @click="triggerUploadNewVersion(file)"
          />
          <Button
            v-if="document.writable"
            icon="pi pi-sync"
            severity="secondary"
            text
            rounded
            size="small"
            :title="t('document.view.content.reprocess_file')"
            data-testid="doc-file-reprocess-btn"
            @click="triggerReprocess(file)"
          />
          <Button
            v-if="document.writable"
            icon="pi pi-pencil"
            severity="secondary"
            text
            rounded
            size="small"
            :title="t('edit')"
            @click="openRename(file)"
          />
          <Button
            v-if="document.writable && files.length > 1"
            icon="pi pi-arrow-left"
            severity="secondary"
            text
            rounded
            size="small"
            :disabled="idx === 0"
            @click="moveFile(idx, -1)"
          />
          <Button
            v-if="document.writable && files.length > 1"
            icon="pi pi-arrow-right"
            severity="secondary"
            text
            rounded
            size="small"
            :disabled="idx === files.length - 1"
            @click="moveFile(idx, 1)"
          />
          <Button
            v-if="document.writable"
            icon="pi pi-trash"
            severity="danger"
            text
            rounded
            size="small"
            :title="t('delete')"
            @click="confirmDeleteFile(file)"
          />
        </div>
      </div>
    </div>

    <!-- List Mode -->
    <div v-else-if="files.length > 0 && displayMode === 'list'" class="file-table-wrap">
      <table class="file-table">
        <thead>
          <tr>
            <th>{{ t('document.view.content.col_filename') }}</th>
            <th>{{ t('document.view.content.col_type') }}</th>
            <th>{{ t('document.view.content.col_size') }}</th>
            <th>{{ t('document.view.content.col_version') }}</th>
            <th style="text-align: right;">{{ t('trash.col_actions') }}</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(file, idx) in files" :key="file.id">
            <td class="clickable-name" @click="openPreview(file)">
              <i
                :class="getFileIconClass(file.mimetype, file.name)"
                :style="{ color: getFileIconColor(file.mimetype, file.name), marginRight: '6px' }"
              />
              <span>{{ file.name }}</span>
              <Tag
                v-if="file.processing"
                :value="t('file.view.ocr_processing_badge')"
                icon="pi pi-spin pi-spinner"
                severity="info"
                style="margin-left: 6px;"
                data-testid="doc-file-processing-badge"
              />
              <Tag
                v-if="(file.editing_users_count ?? 0) > 0"
                :value="t('onlyoffice.editing_users_badge', { count: file.editing_users_count })"
                icon="pi pi-users"
                severity="warn"
                style="margin-left: 6px;"
                data-testid="doc-file-editing-badge"
              />
            </td>
            <td>{{ file.mimetype }}</td>
            <td>{{ formatFileSize(file.size) }}</td>
            <td>{{ file.version_label || `v${(file.version ?? 0) + 1}.0` }}</td>
            <td style="text-align: right; white-space: nowrap;">
              <Button icon="pi pi-eye" severity="secondary" text rounded size="small" @click="openPreview(file)" />
              <Button
                v-if="canEditInOnlyOffice(file)"
                icon="pi pi-file-edit"
                severity="success"
                text
                rounded
                size="small"
                :title="t('onlyoffice.edit_online')"
                data-testid="doc-file-onlyoffice-edit-btn"
                @click="openInOnlyOffice(file, 'edit')"
              />
              <Button
                v-if="canViewInOnlyOffice(file)"
                icon="pi pi-desktop"
                severity="info"
                text
                rounded
                size="small"
                :title="t('onlyoffice.view_in_onlyoffice')"
                data-testid="doc-file-onlyoffice-view-btn"
                @click="openInOnlyOffice(file, 'view')"
              />
              <a v-if="allowDownload(file)" :href="fileDataUrl(file.id, { download: true })" target="_blank" rel="noopener">
                <Button icon="pi pi-download" severity="secondary" text rounded size="small" />
              </a>
              <Button v-if="document.writable" icon="pi pi-history" severity="secondary" text rounded size="small" :title="t('document.view.content.open_versions')" @click="openVersions(file)" />
              <Button v-if="document.writable" icon="pi pi-cloud-upload" severity="secondary" text rounded size="small" :title="t('document.view.content.upload_new_version')" @click="triggerUploadNewVersion(file)" />
              <Button v-if="document.writable" icon="pi pi-sync" severity="secondary" text rounded size="small" :title="t('document.view.content.reprocess_file')" @click="triggerReprocess(file)" />
              <Button v-if="document.writable" icon="pi pi-pencil" severity="secondary" text rounded size="small" @click="openRename(file)" />
              <Button v-if="document.writable && files.length > 1" icon="pi pi-arrow-up" severity="secondary" text rounded size="small" :disabled="idx === 0" @click="moveFile(idx, -1)" />
              <Button v-if="document.writable && files.length > 1" icon="pi pi-arrow-down" severity="secondary" text rounded size="small" :disabled="idx === files.length - 1" @click="moveFile(idx, 1)" />
              <Button v-if="document.writable" icon="pi pi-trash" severity="danger" text rounded size="small" @click="confirmDeleteFile(file)" />
            </td>
          </tr>
        </tbody>
      </table>
    </div>

    <!-- Preview Modal -->
    <FilePreviewModal
      v-model:visible="previewOpen"
      v-model:active-file-id="previewFileId"
      :files="files"
      :document="document"
    />

    <!-- Versions Dialog -->
    <FileVersionsDialog
      v-if="document.writable"
      v-model:visible="versionsOpen"
      :file="versionsFile"
      :document="document"
      :document-id="document.id"
      :writable="document.writable"
      @changed="loadFiles"
      @open-file="openPreview"
    />

    <!-- Rename Dialog -->
    <Dialog v-model:visible="renameOpen" modal :header="t('edit')" :style="{ width: '28rem', maxWidth: '95vw' }">
      <form class="rename-form" @submit.prevent="submitRename">
        <InputText v-model="renameName" autofocus style="width: 100%;" />
        <div class="dialog-footer">
          <Button type="button" :label="t('cancel')" severity="secondary" outlined @click="renameOpen = false" />
          <Button type="submit" :label="t('save')" icon="pi pi-save" :loading="renameSaving" :disabled="!renameName.trim()" />
        </div>
      </form>
    </Dialog>
  </div>
</template>

<style scoped>
.content-wrap {
  display: flex;
  flex-direction: column;
  gap: 14px;
  border-radius: 8px;
}

.content-wrap.dragging {
  outline: 2px dashed var(--p-primary-color);
  outline-offset: 6px;
}

.doc-description {
  padding: 12px 14px;
  border-radius: 8px;
  background: var(--fbv-surface-subtle);
  white-space: pre-wrap;
  line-height: 1.6;
}

.meta-dl {
  display: grid;
  grid-template-columns: 150px minmax(0, 1fr);
  gap: 6px 14px;
  margin: 0;
  padding: 12px;
  border-radius: 8px;
  border: 1px solid var(--fbv-border-color);
  font-size: 0.9rem;
}

.meta-dl dt {
  font-weight: 600;
  color: var(--fbv-text-muted);
}

.meta-dl dd {
  margin: 0;
}

.chip-dd {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  align-items: center;
}

.files-toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
}

.files-right {
  display: flex;
  gap: 4px;
}

.upload-queue {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.upload-label {
  display: flex;
  justify-content: space-between;
  font-size: 0.85rem;
  margin-bottom: 3px;
}

.upload-err {
  color: var(--p-red-500, #ef4444);
}

.empty-drop {
  border: 2px dashed var(--fbv-border-color);
  border-radius: 10px;
  padding: 28px;
  text-align: center;
  color: var(--fbv-text-muted);
  cursor: pointer;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
}

.empty-drop i {
  font-size: 2rem;
  color: var(--p-primary-color);
}

.file-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(190px, 1fr));
  gap: 12px;
}

.file-card {
  border: 1px solid var(--fbv-border-color);
  border-radius: 8px;
  padding: 10px;
  display: flex;
  flex-direction: column;
  gap: 6px;
  background: var(--fbv-surface-card);
}

.file-thumb {
  position: relative;
  height: 118px;
  background: var(--fbv-surface-subtle);
  border-radius: 6px;
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
  cursor: pointer;
}

.file-thumb img {
  max-width: 100%;
  max-height: 100%;
  object-fit: contain;
}

.file-thumb-icon {
  font-size: 2.5rem;
}

.file-corner-badge {
  position: absolute;
  bottom: 6px;
  right: 6px;
  font-size: 0.95rem;
  background: rgba(255, 255, 255, 0.9);
  padding: 3px 4px;
  border-radius: 4px;
  box-shadow: 0 1px 4px rgba(0, 0, 0, 0.18);
}

.proc-badge {
  position: absolute;
  top: 6px;
  right: 6px;
  color: var(--p-primary-color);
}

.file-name {
  font-weight: 600;
  font-size: 0.86rem;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  cursor: pointer;
}

.file-sub {
  display: flex;
  justify-content: space-between;
  font-size: 0.76rem;
  color: var(--fbv-text-muted);
}

.file-editing-row {
  display: flex;
  justify-content: center;
}

.file-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 2px;
  border-top: 1px solid var(--fbv-border-color);
  padding-top: 4px;
}

.icon-link {
  text-decoration: none;
}

.file-table-wrap {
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

.clickable-name {
  cursor: pointer;
  font-weight: 500;
}

.clickable-name:hover {
  color: var(--p-primary-color);
}

.rename-form {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.dialog-footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
</style>

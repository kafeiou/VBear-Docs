<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useToast } from 'primevue/usetoast'
import Dialog from 'primevue/dialog'
import Button from 'primevue/button'
import InputText from 'primevue/inputtext'
import Tag from 'primevue/tag'
import Message from 'primevue/message'
import ProgressSpinner from 'primevue/progressspinner'
import {
  deleteFileVersion,
  fileDataUrl,
  listFileVersions,
  renameFile,
  swapFileVersion,
  uploadFile,
  type FileItem,
} from '@/api/file'
import type { DocumentDetail } from '@/api/document'
import { extractApiError } from '@/api/client'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import { canDownloadFile, formatDateTime, formatFileSize } from '@/utils/format'
import FileDiffModal from '@/components/FileDiffModal.vue'

const props = defineProps<{
  visible: boolean
  file: FileItem | null
  document?: DocumentDetail | null
  documentId?: string
  writable?: boolean
}>()

const emit = defineEmits<{
  (e: 'update:visible', val: boolean): void
  (e: 'changed'): void
  (e: 'open-file', file: FileItem): void
}>()

const { t } = useI18n()
const toast = useToast()
const appStore = useAppStore()
const authStore = useAuthStore()

const versions = ref<FileItem[]>([])
const activeFileId = ref('')
const loading = ref(false)
const swapEnabled = ref(false)
const fileDeleteMode = ref(false)
const uploadingNew = ref(false)
const errorMsg = ref('')
const diffOpen = ref(false)

const isPrivileged = computed(() => authStore.isAdmin || authStore.canManageTags)
const canCompareVersions = computed(() => {
  return Boolean(
    !loading.value &&
    props.writable &&
    appStore.info?.file_diff_enabled &&
    !authStore.isAnonymous &&
    versions.value.length >= 2,
  )
})

async function loadVersions(targetId?: string) {
  const queryId = targetId || activeFileId.value || props.file?.id
  if (!queryId) return
  loading.value = true
  errorMsg.value = ''
  try {
    const res = await listFileVersions(queryId)
    versions.value = res.files
    swapEnabled.value = Boolean(res.swap_enabled)
    fileDeleteMode.value = Boolean(res.file_delete)
    const latest = res.files.find((f) => f.latest_version) || res.files[0]
    if (latest?.id) {
      activeFileId.value = latest.id
    }
  } catch (err) {
    errorMsg.value = extractApiError(err).message
  } finally {
    loading.value = false
  }
}

watch(
  () => [props.visible, props.file?.id] as const,
  ([vis, fid]) => {
    if (vis && fid) {
      versions.value = []
      diffOpen.value = false
      activeFileId.value = fid
      void loadVersions(fid)
    }
  },
)

async function handleSaveVersionLabel(ver: FileItem) {
  try {
    const payload: { version_label: string; name?: string; from_versions?: boolean } = {
      version_label: ver.version_label || '',
    }
    if (isPrivileged.value && swapEnabled.value && ver.name?.trim()) {
      payload.name = ver.name.trim()
      payload.from_versions = true
    }
    await renameFile(ver.id, payload)
    toast.add({ severity: 'success', summary: t('ok'), detail: t('save'), life: 2500 })
    emit('changed')
    await loadVersions()
  } catch (err) {
    errorMsg.value = extractApiError(err).message
  }
}

async function handleUploadNewVersion(evt: Event) {
  const input = evt.target as HTMLInputElement
  const f = input.files?.[0]
  input.value = ''
  const prevId = activeFileId.value || props.file?.id
  if (!f || !prevId) return
  uploadingNew.value = true
  errorMsg.value = ''
  try {
    const uploaded = await uploadFile(f, {
      documentId: props.documentId,
      previousFileId: prevId,
    })
    if (uploaded?.id) {
      activeFileId.value = uploaded.id
    }
    emit('changed')
    await loadVersions(activeFileId.value)
  } catch (err) {
    errorMsg.value = extractApiError(err).message
  } finally {
    uploadingNew.value = false
  }
}

const swappingId = ref<string | null>(null)
const swappedId = ref<string | null>(null)
const deletingId = ref<string | null>(null)

async function copyStoragePath(ver: FileItem) {
  if (!ver.storage_path) return
  try {
    await navigator.clipboard.writeText(ver.storage_path)
    toast.add({ severity: 'success', summary: t('file.versions.path_copied'), detail: ver.storage_path, life: 2500 })
  } catch {
    toast.add({ severity: 'info', summary: t('file.versions.path_copied'), detail: ver.storage_path, life: 4000 })
  }
}

async function handleSwapVersion(evt: Event, ver: FileItem) {
  const input = evt.target as HTMLInputElement
  const f = input.files?.[0]
  input.value = ''
  if (!f || !isPrivileged.value || !swapEnabled.value) return
  const msg = t('file.versions.swap_confirm', {
    version: (ver.version ?? 0) + 1,
    oldName: ver.name,
    newName: f.name,
  })
  if (!window.confirm(msg)) return
  errorMsg.value = ''
  swappingId.value = ver.id
  try {
    await swapFileVersion(ver.id, f)
    swappedId.value = ver.id
    toast.add({ severity: 'success', summary: t('file.versions.swapped'), detail: f.name, life: 3000 })
    emit('changed')
    await loadVersions()
    setTimeout(() => {
      if (swappedId.value === ver.id) swappedId.value = null
    }, 3000)
  } catch (err) {
    errorMsg.value = extractApiError(err).message || t('file.versions.swap_error')
  } finally {
    swappingId.value = null
  }
}

async function handleDeleteVersion(ver: FileItem) {
  if (!isPrivileged.value || !swapEnabled.value || ver.latest_version) return
  const key = fileDeleteMode.value
    ? 'file.versions.delete_version_confirm_permanent'
    : 'file.versions.delete_version_confirm_recycle'
  const msg = t(key, { version: (ver.version ?? 0) + 1, name: ver.name })
  if (!window.confirm(msg)) return
  errorMsg.value = ''
  deletingId.value = ver.id
  try {
    await deleteFileVersion(ver.id)
    const fallbackId =
      versions.value.find((v) => v.latest_version && v.id !== ver.id)?.id
      || versions.value.find((v) => v.id !== ver.id)?.id
      || ''
    if (fallbackId) {
      activeFileId.value = fallbackId
    }
    emit('changed')
    if (activeFileId.value) {
      await loadVersions(activeFileId.value)
    }
  } catch (err) {
    errorMsg.value = extractApiError(err).message || t('file.versions.delete_version_error')
  } finally {
    deletingId.value = null
  }
}
</script>

<template>
  <Dialog
    :visible="visible"
    modal
    :header="t('file.versions.title')"
    :style="{ width: '72rem', maxWidth: '95vw' }"
    @update:visible="emit('update:visible', $event)"
  >
    <Message v-if="errorMsg" severity="error" :closable="false" style="margin-bottom: 12px;">{{ errorMsg }}</Message>

    <div
      v-if="canCompareVersions || (writable && file)"
      style="margin-bottom: 12px; display: flex; justify-content: flex-end; gap: 8px; flex-wrap: wrap;"
    >
      <Button
        v-if="canCompareVersions"
        :label="t('file.diff.compare_versions')"
        icon="pi pi-arrows-h"
        size="small"
        severity="secondary"
        outlined
        data-testid="version-compare-btn"
        @click="diffOpen = true"
      />
      <label v-if="writable && file" class="p-button p-component p-button-sm" style="cursor: pointer;">
        <i :class="uploadingNew ? 'pi pi-spin pi-spinner' : 'pi pi-upload'" style="margin-right: 6px;" />
        <span>{{ t('document.view.content.upload_new_version') }}</span>
        <input type="file" style="display: none;" :disabled="uploadingNew" @change="handleUploadNewVersion" />
      </label>
    </div>

    <div v-if="loading" style="display: flex; justify-content: center; padding: 32px;">
      <ProgressSpinner style="width: 36px; height: 36px;" />
    </div>

    <div v-else style="overflow-x: auto;">
      <table class="ver-table">
        <thead>
          <tr>
            <th>#</th>
            <th>{{ t('file.versions.filename') }}</th>
            <th>{{ t('file.versions.version') }}</th>
            <th>{{ t('document.view.content.col_size') }}</th>
            <th>{{ t('file.versions.create_date') }}</th>
            <th></th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="ver in versions" :key="ver.id">
            <td style="white-space: nowrap;">
              <Tag :value="`v${(ver.version ?? 0) + 1}`" :severity="ver.latest_version ? 'success' : 'secondary'" />
              <Tag v-if="ver.latest_version" :value="t('file.versions.latest')" severity="info" style="margin-left: 4px;" />
            </td>
            <td>
              <div v-if="isPrivileged && swapEnabled" style="display: flex; gap: 4px; align-items: center;">
                <Button
                  v-if="ver.storage_path"
                  icon="pi pi-server"
                  size="small"
                  severity="secondary"
                  outlined
                  :title="`${ver.storage_path} (${formatFileSize(ver.size)})`"
                  @click="copyStoragePath(ver)"
                />
                <InputText v-model="ver.name" size="small" style="min-width: 190px; flex: 1;" @keydown.enter="handleSaveVersionLabel(ver)" />
                <Button :label="t('save')" icon="pi pi-check" size="small" severity="secondary" outlined style="white-space: nowrap; flex-shrink: 0;" @click="handleSaveVersionLabel(ver)" />
              </div>
              <a v-else href="#" class="ver-link" @click.prevent="emit('open-file', ver)">
                {{ ver.name }}
              </a>
            </td>
            <td>
              <div style="display: flex; gap: 4px; align-items: center;">
                <InputText
                  v-model="ver.version_label"
                  size="small"
                  style="width: 120px;"
                  :disabled="!writable"
                />
                <Button
                  v-if="writable"
                  icon="pi pi-save"
                  size="small"
                  severity="secondary"
                  outlined
                  @click="handleSaveVersionLabel(ver)"
                />
              </div>
            </td>
            <td style="white-space: nowrap;">{{ formatFileSize(ver.size) }}</td>
            <td style="white-space: nowrap; font-size: 0.85rem; color: var(--fbv-text-muted);">{{ formatDateTime(ver.create_date) }}</td>
            <td style="white-space: nowrap;">
              <div style="display: inline-flex; gap: 6px; align-items: center;">
                <Button icon="pi pi-eye" size="small" severity="secondary" text :title="t('open')" @click="emit('open-file', ver)" />
                <a
                  v-if="canDownloadFile(appStore.info, authStore.user, ver, props.document)"
                  :href="fileDataUrl(ver.id, { download: true, silent: isPrivileged })"
                  target="_blank"
                  rel="noopener"
                  class="p-button p-component p-button-sm p-button-text p-button-secondary"
                  :title="t('download')"
                >
                  <i class="pi pi-download" />
                </a>
                <label
                  v-if="isPrivileged && swapEnabled"
                  class="p-button p-component p-button-sm"
                  :class="swappedId === ver.id ? 'p-button-success' : 'p-button-warn'"
                  style="cursor: pointer; gap: 5px;"
                  :title="t('file.versions.swap_tooltip')"
                  data-testid="version-swap-btn"
                >
                  <i :class="swappingId === ver.id ? 'pi pi-spin pi-spinner' : (swappedId === ver.id ? 'pi pi-check' : 'pi pi-arrow-right-arrow-left')" />
                  <span>{{ swappedId === ver.id ? t('file.versions.swapped') : t('file.versions.swap') }}</span>
                  <input type="file" style="display: none;" :disabled="swappingId === ver.id" @change="handleSwapVersion($event, ver)" />
                </label>
                <Button
                  v-if="isPrivileged && swapEnabled && !ver.latest_version"
                  :label="t('file.versions.delete_version')"
                  :icon="deletingId === ver.id ? 'pi pi-spin pi-spinner' : 'pi pi-trash'"
                  size="small"
                  severity="danger"
                  :disabled="deletingId === ver.id"
                  :title="fileDeleteMode ? t('file.versions.delete_version_tooltip_permanent') : t('file.versions.delete_version_tooltip_recycle')"
                  data-testid="version-delete-btn"
                  @click="handleDeleteVersion(ver)"
                />
              </div>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </Dialog>

  <FileDiffModal
    v-model:visible="diffOpen"
    :versions="versions"
  />
</template>

<style scoped>
.ver-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.9rem;
}

.ver-table th,
.ver-table td {
  padding: 8px 6px;
  border-bottom: 1px solid var(--fbv-border);
  text-align: left;
}

.ver-link {
  color: var(--p-primary-color);
  text-decoration: none;
  font-weight: 500;
}
</style>

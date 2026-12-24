<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { useConfirm } from 'primevue/useconfirm'
import { useToast } from 'primevue/usetoast'
import Button from 'primevue/button'
import Dialog from 'primevue/dialog'
import InputText from 'primevue/inputtext'
import Tag from 'primevue/tag'
import Message from 'primevue/message'
import ShareSettingsFields, { type ShareSettingsFormModel } from '@/components/ShareSettingsFields.vue'
import {
  deleteDocumentShare,
  listDocumentShares,
  listWorkflowShares,
  revokeWorkflowShareLink,
  updateDocumentShare,
  updateDocumentShareExport,
  type DocumentShareItem,
  type WorkflowShareItem,
} from '@/api/settings'
import { extractApiError } from '@/api/client'
import { getActiveLocale } from '@/i18n'
import { useAuthStore } from '@/stores/auth'
import { useDirectoryStore } from '@/stores/directory'
import { formatDateTime } from '@/utils/format'
import {
  buildShareSettingsPayload,
  createEmptyShareForm,
  createShareFormFromItem,
} from '@/utils/shareForm'

const PAGE_SIZE = 20

const { t } = useI18n()
const confirm = useConfirm()
const toast = useToast()
const authStore = useAuthStore()
const directory = useDirectoryStore()

const activeTab = ref<'document' | 'workflow'>('document')
const scopeMode = ref<'mine' | 'all'>('mine')
const searchQuery = ref('')

const loadingDocs = ref(false)
const loadingWf = ref(false)
const shares = ref<DocumentShareItem[]>([])
const workflowShares = ref<WorkflowShareItem[]>([])

const sharePage = ref(1)
const wfPage = ref(1)
const copiedShareId = ref('')
const copiedWfId = ref('')

// Edit Document Share dialog
const editDialogOpen = ref(false)
const editingShare = ref<DocumentShareItem | null>(null)
const editSaving = ref(false)
const editForm = reactive<ShareSettingsFormModel>(createEmptyShareForm())

const canSwitchAllScope = computed(() =>
  activeTab.value === 'workflow' ? authStore.canManageWorkflows : authStore.isAdmin,
)

const subtitleText = computed(() => {
  if (activeTab.value === 'document') {
    return scopeMode.value === 'all' ? t('settings.share.subtitle_all') : t('settings.share.subtitle_mine')
  }
  return scopeMode.value === 'all' ? t('settings.share.wf_subtitle_all') : t('settings.share.wf_subtitle_mine')
})

const filteredShares = computed(() => {
  const q = searchQuery.value.trim().toLowerCase()
  if (!q) return shares.value
  return shares.value.filter((s) => {
    const hay = [
      s.document_title || '',
      s.name || '',
      s.owner || '',
      directory.getUserTooltip(s.owner),
    ]
      .join(' ')
      .toLowerCase()
    return hay.includes(q)
  })
})

const shareTotalPages = computed(() => Math.max(1, Math.ceil(filteredShares.value.length / PAGE_SIZE)))
const pagedShares = computed(() => {
  const start = (sharePage.value - 1) * PAGE_SIZE
  return filteredShares.value.slice(start, start + PAGE_SIZE)
})
const sharePageRange = computed(() => {
  const total = filteredShares.value.length
  if (!total) return '0–0 / 0'
  const start = (sharePage.value - 1) * PAGE_SIZE + 1
  const end = Math.min(sharePage.value * PAGE_SIZE, total)
  return `${start}–${end} / ${total}`
})

const filteredWorkflowShares = computed(() => {
  const q = searchQuery.value.trim().toLowerCase()
  if (!q) return workflowShares.value
  return workflowShares.value.filter((ws) => {
    const hay = [
      ws.route_name || '',
      ws.document_title || '',
      ws.creator_username || '',
      ws.creator_name || '',
      ws.department_name || '',
      directory.formatGroupDisplay(ws.department_name),
    ]
      .join(' ')
      .toLowerCase()
    return hay.includes(q)
  })
})

const wfTotalPages = computed(() =>
  Math.max(1, Math.ceil(filteredWorkflowShares.value.length / PAGE_SIZE)),
)
const pagedWorkflowShares = computed(() => {
  const start = (wfPage.value - 1) * PAGE_SIZE
  return filteredWorkflowShares.value.slice(start, start + PAGE_SIZE)
})
const wfPageRange = computed(() => {
  const total = filteredWorkflowShares.value.length
  if (!total) return '0–0 / 0'
  const start = (wfPage.value - 1) * PAGE_SIZE + 1
  const end = Math.min(wfPage.value * PAGE_SIZE, total)
  return `${start}–${end} / ${total}`
})

watch(searchQuery, () => {
  sharePage.value = 1
  wfPage.value = 1
})

async function loadDocumentShares() {
  loadingDocs.value = true
  try {
    const docScope: 'mine' | 'all' = authStore.isAdmin ? scopeMode.value : 'mine'
    shares.value = await listDocumentShares(docScope)
    if (sharePage.value > shareTotalPages.value) sharePage.value = 1
  } catch {
    shares.value = []
  } finally {
    loadingDocs.value = false
  }
}

async function loadWorkflowShares() {
  loadingWf.value = true
  try {
    const wfScope: 'mine' | 'all' = authStore.canManageWorkflows ? scopeMode.value : 'mine'
    workflowShares.value = await listWorkflowShares(wfScope)
    if (wfPage.value > wfTotalPages.value) wfPage.value = 1
  } catch {
    workflowShares.value = []
  } finally {
    loadingWf.value = false
  }
}

function setTab(tab: 'document' | 'workflow') {
  activeTab.value = tab
  if (tab === 'document' && !authStore.isAdmin && scopeMode.value === 'all') {
    scopeMode.value = 'mine'
    void loadDocumentShares()
  }
}

function setScope(mode: 'mine' | 'all') {
  if (scopeMode.value === mode) return
  scopeMode.value = mode
  void loadDocumentShares()
  void loadWorkflowShares()
}

function refreshCurrent() {
  if (activeTab.value === 'workflow') {
    void loadWorkflowShares()
  } else {
    void loadDocumentShares()
  }
}

function getShareUrl(s: DocumentShareItem): string {
  const base = `${window.location.origin}${window.location.pathname}`
  return `${base}#/share/${encodeURIComponent(s.document_id)}/${encodeURIComponent(s.id)}`
}

function getWorkflowShareUrl(ws: WorkflowShareItem): string {
  if (!ws.share_token) return ''
  const lang = getActiveLocale() || 'en'
  const tz = new Date().getTimezoneOffset()
  const base = `${window.location.origin}${window.location.pathname.replace(/\/[^/]*$/, '')}`
  return `${base}/api/route/export?shareToken=${encodeURIComponent(ws.share_token)}&lang=${encodeURIComponent(lang)}&tz_offset=${encodeURIComponent(tz)}`
}

async function copyText(text: string): Promise<void> {
  try {
    await navigator.clipboard.writeText(text)
  } catch {
    const ta = document.createElement('textarea')
    ta.value = text
    ta.style.position = 'fixed'
    ta.style.opacity = '0'
    document.body.appendChild(ta)
    ta.select()
    document.execCommand('copy')
    document.body.removeChild(ta)
  }
}

async function copyShareUrl(s: DocumentShareItem) {
  await copyText(getShareUrl(s))
  copiedShareId.value = s.id
  setTimeout(() => {
    if (copiedShareId.value === s.id) copiedShareId.value = ''
  }, 2000)
}

async function copyWfShareUrl(ws: WorkflowShareItem) {
  const url = getWorkflowShareUrl(ws)
  if (!url) return
  await copyText(url)
  copiedWfId.value = ws.route_id
  setTimeout(() => {
    if (copiedWfId.value === ws.route_id) copiedWfId.value = ''
  }, 2000)
}

async function toggleAllowExport(s: DocumentShareItem) {
  if (s.upload_only) return
  const nextVal = !s.allow_export
  try {
    const updated = await updateDocumentShareExport(s.id, nextVal)
    s.allow_export = updated.allow_export
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('settings.monitoring.reindex_phase_ERROR'),
      detail: extractApiError(err).message,
      life: 3500,
    })
  }
}

function openEditDocShare(s: DocumentShareItem) {
  editingShare.value = s
  Object.assign(editForm, createShareFormFromItem(s))
  editDialogOpen.value = true
}

async function saveEditDocShare() {
  if (!editingShare.value || editSaving.value) return
  editSaving.value = true
  try {
    const target = editingShare.value
    const updated = await updateDocumentShare(
      target.id,
      buildShareSettingsPayload(editForm, { includeEmptyName: true }),
    )
    target.name = updated.name
    target.allow_export = updated.allow_export
    target.allow_upload = updated.allow_upload
    target.upload_only = updated.upload_only
    target.require_uploader_name = updated.require_uploader_name
    target.expire_date = updated.expire_date
    target.expired = updated.expired
    target.max_upload_count = updated.max_upload_count
    editDialogOpen.value = false
    toast.add({
      severity: 'success',
      summary: t('document.share.edit_title'),
      detail: t('document.share.edit_saved'),
      life: 3000,
    })
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('document.share.edit_title'),
      detail: extractApiError(err).message,
      life: 4000,
    })
  } finally {
    editSaving.value = false
  }
}

function revokeDocShare(s: DocumentShareItem) {
  confirm.require({
    header: t('settings.share.revoke_title'),
    message: t('settings.share.revoke_confirm', {
      title: s.document_title || s.document_id,
      name: s.name || t('settings.share.unnamed'),
    }),
    icon: 'pi pi-exclamation-triangle',
    acceptLabel: t('ok'),
    rejectLabel: t('cancel'),
    acceptClass: 'p-button-danger',
    accept: async () => {
      try {
        await deleteDocumentShare(s.id)
        shares.value = shares.value.filter((item) => item.id !== s.id)
      } catch (err) {
        toast.add({
          severity: 'error',
          summary: t('settings.monitoring.reindex_phase_ERROR'),
          detail: extractApiError(err).message,
          life: 3500,
        })
      }
    },
  })
}

function revokeWfShare(ws: WorkflowShareItem) {
  confirm.require({
    header: t('settings.share.revoke_title'),
    message: t('settings.share.wf_revoke_confirm', {
      workflow: ws.route_name || ws.route_id,
      title: ws.document_title || ws.document_id,
    }),
    icon: 'pi pi-exclamation-triangle',
    acceptLabel: t('ok'),
    rejectLabel: t('cancel'),
    acceptClass: 'p-button-danger',
    accept: async () => {
      try {
        await revokeWorkflowShareLink(ws.route_id)
        workflowShares.value = workflowShares.value.filter((item) => item.route_id !== ws.route_id)
      } catch (err) {
        toast.add({
          severity: 'error',
          summary: t('settings.monitoring.reindex_phase_ERROR'),
          detail: extractApiError(err).message,
          life: 3500,
        })
      }
    },
  })
}

onMounted(async () => {
  await Promise.all([directory.ensureLoaded(), loadDocumentShares(), loadWorkflowShares()])
})
</script>

<template>
  <div class="settings-share" data-testid="settings-share-view">
    <div class="header-row">
      <h1 class="page-title">{{ t('settings.share.title') }}</h1>
      <div class="header-tools">
        <div v-if="canSwitchAllScope" class="scope-btns">
          <Button
            :label="t('settings.share.scope_mine')"
            icon="pi pi-user"
            size="small"
            :severity="scopeMode === 'mine' ? undefined : 'secondary'"
            :outlined="scopeMode !== 'mine'"
            data-testid="share-scope-mine"
            @click="setScope('mine')"
          />
          <Button
            :label="t('settings.share.scope_all')"
            icon="pi pi-users"
            size="small"
            :severity="scopeMode === 'all' ? undefined : 'secondary'"
            :outlined="scopeMode !== 'all'"
            data-testid="share-scope-all"
            @click="setScope('all')"
          />
        </div>
        <Button
          :label="t('settings.share.refresh')"
          icon="pi pi-refresh"
          severity="secondary"
          outlined
          size="small"
          :loading="loadingDocs || loadingWf"
          @click="refreshCurrent"
        />
      </div>
    </div>

    <div class="share-card">
      <!-- Dual Tabs -->
      <div class="tab-bar">
        <button
          type="button"
          class="tab-btn"
          :class="{ active: activeTab === 'document' }"
          data-testid="share-tab-document"
          @click="setTab('document')"
        >
          <i class="pi pi-file" />
          <span>{{ t('settings.share.tab_documents') }}</span>
          <span v-if="shares.length > 0" class="tab-badge">{{ shares.length }}</span>
        </button>
        <button
          type="button"
          class="tab-btn"
          :class="{ active: activeTab === 'workflow' }"
          data-testid="share-tab-workflow"
          @click="setTab('workflow')"
        >
          <i class="pi pi-file-pdf" />
          <span>{{ t('settings.share.tab_workflows') }}</span>
          <span v-if="workflowShares.length > 0" class="tab-badge">{{ workflowShares.length }}</span>
        </button>
      </div>

      <p class="subtitle">{{ subtitleText }}</p>

      <!-- Search -->
      <div
        v-if="(activeTab === 'document' && shares.length > 0) || (activeTab === 'workflow' && workflowShares.length > 0)"
        class="search-row"
      >
        <div class="search-wrap">
          <i class="pi pi-search search-icon" />
          <InputText
            v-model="searchQuery"
            size="small"
            :placeholder="t('settings.share.search_placeholder')"
            class="search-input"
          />
          <button
            v-if="searchQuery"
            type="button"
            class="search-clear"
            :title="t('document.search_clear')"
            @click="searchQuery = ''"
          >
            <i class="pi pi-times" />
          </button>
        </div>
      </div>

      <!-- Document Shares Tab -->
      <template v-if="activeTab === 'document'">
        <div v-if="loadingDocs" class="loading-box">
          <i class="pi pi-spin pi-spinner" /> {{ t('loading') }}
        </div>
        <Message v-else-if="filteredShares.length === 0" severity="info" :closable="false">
          {{ t('settings.share.empty') }}
        </Message>
        <template v-else>
          <div class="table-wrap">
            <table class="fbv-table">
              <thead>
                <tr>
                  <th>{{ t('settings.share.col_document') }}</th>
                  <th>{{ t('settings.share.col_name') }}</th>
                  <th>{{ t('settings.share.col_owner') }}</th>
                  <th>{{ t('settings.share.col_created') }}</th>
                  <th>{{ t('settings.share.col_mode') }}</th>
                  <th class="text-right">{{ t('settings.share.col_actions') }}</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="s in pagedShares" :key="s.id" data-testid="settings-share-row">
                  <td>
                    <RouterLink :to="`/document/view/${s.document_id}`">
                      {{ s.document_title || s.document_id }}
                    </RouterLink>
                  </td>
                  <td>
                    <span v-if="s.name">{{ s.name }}</span>
                    <em v-else class="text-muted">{{ t('settings.share.unnamed') }}</em>
                  </td>
                  <td>
                    <span v-tooltip.top="directory.getUserTooltip(s.owner)">
                      {{ directory.formatUserDisplay(s.owner) }}
                    </span>
                  </td>
                  <td class="text-muted">{{ s.create_date ? formatDateTime(s.create_date) : '-' }}</td>
                  <td>
                    <div class="mode-cell">
                      <div class="mode-badges">
                        <Tag
                          v-if="s.expired"
                          severity="danger"
                          :value="t('document.share.badge_expired')"
                          data-testid="settings-share-expired-tag"
                        />
                        <Tag
                          v-if="s.upload_only"
                          severity="warn"
                          :value="t('document.share.mode_upload_only')"
                        />
                        <template v-else>
                          <Button
                            size="small"
                            :severity="s.allow_export ? 'success' : 'secondary'"
                            :outlined="!s.allow_export"
                            :icon="s.allow_export ? 'pi pi-download' : 'pi pi-eye'"
                            :label="s.allow_export ? t('settings.share.export_allowed') : t('settings.share.preview_only')"
                            v-tooltip.top="t('settings.share.toggle_export_tooltip')"
                            @click="toggleAllowExport(s)"
                          />
                          <Tag
                            v-if="s.allow_upload"
                            severity="info"
                            :value="t('document.share.mode_allow_upload')"
                          />
                        </template>
                        <Tag
                          v-if="s.require_uploader_name"
                          severity="secondary"
                          :value="t('document.share.badge_require_name')"
                        />
                      </div>
                      <div v-if="s.expire_date || s.max_upload_count" class="mode-meta">
                        <span v-if="s.expire_date" :class="{ 'text-expired': s.expired }">
                          <i class="pi pi-clock" />
                          {{ t('document.share.expires_at', { date: formatDateTime(s.expire_date) }) }}
                        </span>
                        <span v-if="s.max_upload_count">
                          <i class="pi pi-upload" />
                          {{ t('document.share.file_cap_summary', { current: s.current_file_count ?? 0, max: s.max_upload_count }) }}
                        </span>
                      </div>
                    </div>
                  </td>
                  <td class="text-right nowrap-actions">
                    <Button
                      size="small"
                      severity="secondary"
                      outlined
                      icon="pi pi-pencil"
                      v-tooltip.top="t('settings.share.edit')"
                      data-testid="settings-share-edit-btn"
                      @click="openEditDocShare(s)"
                    />
                    <Button
                      size="small"
                      severity="secondary"
                      outlined
                      :icon="copiedShareId === s.id ? 'pi pi-check' : 'pi pi-copy'"
                      :label="copiedShareId === s.id ? t('settings.share.copied') : t('settings.share.copy_link')"
                      @click="copyShareUrl(s)"
                    />
                    <a
                      :href="getShareUrl(s)"
                      target="_blank"
                      rel="noopener noreferrer"
                      class="icon-link-btn"
                      :title="t('settings.share.open_link')"
                    >
                      <i class="pi pi-external-link" />
                    </a>
                    <Button
                      size="small"
                      severity="danger"
                      outlined
                      icon="pi pi-trash"
                      v-tooltip.top="t('settings.share.revoke')"
                      @click="revokeDocShare(s)"
                    />
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <div class="pager-bar">
            <span>{{ sharePageRange }}</span>
            <div v-if="shareTotalPages > 1" class="pager-btns">
              <Button icon="pi pi-chevron-left" size="small" severity="secondary" outlined :disabled="sharePage <= 1" @click="sharePage--" />
              <span class="pager-num">{{ sharePage }} / {{ shareTotalPages }}</span>
              <Button icon="pi pi-chevron-right" size="small" severity="secondary" outlined :disabled="sharePage >= shareTotalPages" @click="sharePage++" />
            </div>
          </div>
        </template>
      </template>

      <!-- Workflow PDF Shares Tab -->
      <template v-else>
        <div v-if="loadingWf" class="loading-box">
          <i class="pi pi-spin pi-spinner" /> {{ t('loading') }}
        </div>
        <Message v-else-if="filteredWorkflowShares.length === 0" severity="info" :closable="false">
          {{ t('settings.share.wf_empty') }}
        </Message>
        <template v-else>
          <div class="table-wrap">
            <table class="fbv-table">
              <thead>
                <tr>
                  <th>{{ t('settings.share.col_workflow') }}</th>
                  <th>{{ t('settings.share.col_document') }}</th>
                  <th>{{ t('settings.share.col_initiator') }}</th>
                  <th>{{ t('settings.share.col_created') }}</th>
                  <th class="text-right">{{ t('settings.share.col_actions') }}</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="ws in pagedWorkflowShares" :key="ws.route_id">
                  <td>
                    <strong>{{ ws.route_name }}</strong>
                    <Tag :value="`v${ws.route_version || 1}`" severity="info" class="ml-xs" />
                    <Tag
                      v-if="ws.department_name"
                      :value="directory.formatGroupDisplay(ws.department_name)"
                      severity="secondary"
                      class="ml-xs"
                    />
                  </td>
                  <td>
                    <RouterLink :to="`/document/view/${ws.document_id}/workflow`">
                      {{ ws.document_title || ws.document_id }}
                    </RouterLink>
                  </td>
                  <td>
                    <span v-tooltip.top="directory.getUserTooltip(ws.creator_username)">
                      {{ ws.creator_name || directory.formatUserDisplay(ws.creator_username) || '-' }}
                    </span>
                  </td>
                  <td class="text-muted">{{ ws.create_date ? formatDateTime(ws.create_date) : '-' }}</td>
                  <td class="text-right nowrap-actions">
                    <Button
                      size="small"
                      severity="secondary"
                      outlined
                      :icon="copiedWfId === ws.route_id ? 'pi pi-check' : 'pi pi-copy'"
                      :label="copiedWfId === ws.route_id ? t('settings.share.copied') : t('settings.share.copy_link')"
                      @click="copyWfShareUrl(ws)"
                    />
                    <a
                      :href="getWorkflowShareUrl(ws)"
                      target="_blank"
                      rel="noopener noreferrer"
                      class="icon-link-btn"
                      :title="t('settings.share.open_link')"
                    >
                      <i class="pi pi-external-link" />
                    </a>
                    <Button
                      size="small"
                      severity="danger"
                      outlined
                      icon="pi pi-trash"
                      v-tooltip.top="t('settings.share.revoke')"
                      @click="revokeWfShare(ws)"
                    />
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <div class="pager-bar">
            <span>{{ wfPageRange }}</span>
            <div v-if="wfTotalPages > 1" class="pager-btns">
              <Button icon="pi pi-chevron-left" size="small" severity="secondary" outlined :disabled="wfPage <= 1" @click="wfPage--" />
              <span class="pager-num">{{ wfPage }} / {{ wfTotalPages }}</span>
              <Button icon="pi pi-chevron-right" size="small" severity="secondary" outlined :disabled="wfPage >= wfTotalPages" @click="wfPage++" />
            </div>
          </div>
        </template>
      </template>
    </div>

    <Dialog
      v-model:visible="editDialogOpen"
      modal
      :header="t('document.share.edit_title')"
      :style="{ width: '36rem', maxWidth: '95vw' }"
      data-testid="settings-share-edit-dialog"
    >
      <div class="dialog-stack">
        <ShareSettingsFields
          :model-value="editForm"
          :current-file-count="editingShare?.current_file_count"
        />
        <div class="dialog-footer">
          <Button :label="t('cancel')" severity="secondary" outlined @click="editDialogOpen = false" />
          <Button
            :label="t('save')"
            icon="pi pi-check"
            :loading="editSaving"
            data-testid="settings-share-save-btn"
            @click="saveEditDocShare"
          />
        </div>
      </div>
    </Dialog>
  </div>
</template>

<style scoped>
.settings-share {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.header-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.page-title {
  margin: 0;
  font-size: 1.45rem;
}

.header-tools,
.scope-btns {
  display: flex;
  align-items: center;
  gap: 6px;
}

.share-card {
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border-color);
  border-radius: 10px;
  padding: 16px 20px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.tab-bar {
  display: flex;
  gap: 6px;
  border-bottom: 1px solid var(--fbv-border-color);
  padding-bottom: 8px;
}

.tab-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 7px 14px;
  border-radius: 6px;
  border: 1px solid transparent;
  background: transparent;
  color: var(--fbv-text-muted);
  cursor: pointer;
  font-weight: 600;
  font-size: 0.9rem;
  font-family: inherit;
}

.tab-btn.active {
  background: color-mix(in srgb, var(--p-primary-color) 14%, transparent);
  color: var(--p-primary-color);
}

.tab-badge {
  font-size: 0.74rem;
  padding: 1px 7px;
  border-radius: 999px;
  background: var(--fbv-surface-subtle);
  color: var(--fbv-text);
}

.subtitle {
  margin: 0;
  font-size: 0.88rem;
  color: var(--fbv-text-muted);
}

.search-row {
  max-width: 420px;
}

.search-wrap {
  position: relative;
  display: flex;
  align-items: center;
}

.search-icon {
  position: absolute;
  left: 10px;
  color: var(--fbv-text-muted);
  font-size: 0.84rem;
}

.search-input {
  width: 100%;
  padding-left: 30px !important;
  padding-right: 26px !important;
}

.search-clear {
  position: absolute;
  right: 6px;
  background: transparent;
  border: none;
  color: var(--fbv-text-muted);
  cursor: pointer;
}

.loading-box {
  padding: 24px;
  text-align: center;
  color: var(--fbv-text-muted);
}

.table-wrap {
  overflow-x: auto;
}

.fbv-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.88rem;
}

.fbv-table th,
.fbv-table td {
  padding: 8px 10px;
  border-bottom: 1px solid var(--fbv-border-color);
  text-align: left;
}

.fbv-table th {
  font-weight: 600;
  color: var(--fbv-text-muted);
}

.text-right {
  text-align: right !important;
}

.nowrap-actions {
  white-space: nowrap;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  justify-content: flex-end;
  width: 100%;
}

.icon-link-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 30px;
  height: 30px;
  border-radius: 6px;
  border: 1px solid var(--fbv-border-color);
  color: var(--fbv-text);
  text-decoration: none;
}

.icon-link-btn:hover {
  background: var(--fbv-surface-subtle);
}

.pager-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 0.84rem;
  color: var(--fbv-text-muted);
}

.pager-btns {
  display: flex;
  align-items: center;
  gap: 6px;
}

.pager-num {
  padding: 0 6px;
}

.text-muted {
  color: var(--fbv-text-muted);
}

.ml-xs {
  margin-left: 5px;
}

.mode-cell {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.mode-badges {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.mode-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  font-size: 0.76rem;
  color: var(--fbv-text-muted);
}

.mode-meta i {
  margin-right: 3px;
}

.text-expired {
  color: var(--p-red-500, #ef4444);
  font-weight: 600;
}

.dialog-stack {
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

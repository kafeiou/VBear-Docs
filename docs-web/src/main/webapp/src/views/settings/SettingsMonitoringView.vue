<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { useConfirm } from 'primevue/useconfirm'
import Button from 'primevue/button'
import Select from 'primevue/select'
import InputText from 'primevue/inputtext'
import ProgressBar from 'primevue/progressbar'
import Tag from 'primevue/tag'
import Message from 'primevue/message'
import Checkbox from 'primevue/checkbox'
import {
  cleanStorageIntegrity,
  getRebuildPreviewsStatus,
  getReindexStatus,
  listServerLogs,
  scanStorageIntegrity,
  startRebuildPreviews,
  startReindex,
  type IntegrityScanResult,
  type PreviewRebuildStatus,
  type ReindexStatus,
  type ServerLogItem,
} from '@/api/settings'
import { extractApiError } from '@/api/client'
import { useAppStore } from '@/stores/app'
import { formatDateTime, formatFileSize } from '@/utils/format'

const { t } = useI18n()
const confirm = useConfirm()
const appStore = useAppStore()

const app = computed(() => appStore.info)
const dbPool = computed(() => app.value?.db_pool ?? null)
const dbPoolPercent = computed(() => {
  if (!dbPool.value || dbPool.value.max <= 0) return 0
  return Math.min(100, Math.round((dbPool.value.active / dbPool.value.max) * 100))
})
const dbPoolRefreshing = ref(false)

async function refreshDbPool() {
  dbPoolRefreshing.value = true
  try {
    await appStore.refresh()
  } finally {
    dbPoolRefreshing.value = false
  }
}

// Reindex state
const ocrMode = ref('NONE')
const reindexStatus = ref<ReindexStatus | null>(null)
let pollTimer: ReturnType<typeof setInterval> | null = null
let wasRunning = false

const ocrModeOptions = computed(() => [
  { label: t('settings.monitoring.ocr_mode_none'), value: 'NONE' },
  { label: t('settings.monitoring.ocr_mode_missing'), value: 'MISSING' },
  { label: t('settings.monitoring.ocr_mode_all'), value: 'ALL' },
])

// Preview rebuild state
const previewTypes = ref<string[]>(['pdf', 'docx', 'xlsx', 'pptx', 'text', 'image'])
const previewStatus = ref<PreviewRebuildStatus | null>(null)
let previewPollTimer: ReturnType<typeof setInterval> | null = null

const previewTypeOptions = computed(() => [
  { value: 'pdf', label: 'PDF' },
  { value: 'docx', label: 'Word (.doc / .docx / .odt)' },
  { value: 'xlsx', label: 'Excel (.xls / .xlsx / .ods)' },
  { value: 'pptx', label: 'PowerPoint (.ppt / .pptx / .odp)' },
  { value: 'text', label: t('settings.monitoring.preview_type_text') },
  { value: 'image', label: t('settings.monitoring.preview_type_image') },
])

function stopPreviewPolling() {
  if (previewPollTimer) {
    clearInterval(previewPollTimer)
    previewPollTimer = null
  }
}

function startPreviewPolling() {
  if (previewPollTimer) return
  previewPollTimer = setInterval(() => {
    void loadPreviewStatus()
  }, 1500)
}

async function loadPreviewStatus() {
  try {
    const data = await getRebuildPreviewsStatus()
    previewStatus.value = data
    if (data?.running) {
      startPreviewPolling()
    } else {
      stopPreviewPolling()
    }
  } catch {
    stopPreviewPolling()
  }
}

async function handleStartPreviewRebuild() {
  if (previewStatus.value?.running || previewTypes.value.length === 0) return
  try {
    const res = await startRebuildPreviews(previewTypes.value)
    if (res.progress) previewStatus.value = res.progress
    startPreviewPolling()
    await loadPreviewStatus()
  } catch {}
}

// Integrity state
const integrityScanning = ref(false)
const integrityCleaning = ref(false)
const integrityResult = ref<IntegrityScanResult | null>(null)
const selectedFiles = reactive<Record<string, boolean>>({})
const selectedDisk = reactive<Record<string, boolean>>({})
const integrityCleanMsg = ref('')
const integrityError = ref('')
const INTEGRITY_PAGE_SIZE = 20
const integrityPage = reactive({
  orphaned_versions: 1,
  orphaned_disk_files: 1,
  missing_files: 1,
})

// Server Logs state
const logs = ref<ServerLogItem[]>([])
const logsLoading = ref(false)
const logLevel = ref('ALL')
const logMessage = ref('')
const logPageSize = ref(20)
const logPage = ref(1)
const logTotal = ref(0)

const logLevelOptions = computed(() => [
  { label: t('settings.monitoring.log_level_all'), value: 'ALL' },
  { label: 'INFO+', value: 'INFO' },
  { label: 'WARN+', value: 'WARN' },
  { label: 'ERROR+', value: 'ERROR' },
])
const logPageSizeOptions = computed(() =>
  [20, 50, 100].map((s) => ({ label: `${s} / ${t('pagination.per_page')}`, value: s })),
)
const logTotalPages = computed(() => Math.max(1, Math.ceil(logTotal.value / logPageSize.value)))
const logRangeText = computed(() => {
  if (!logTotal.value || !logs.value.length) return '0–0 / 0'
  const start = (logPage.value - 1) * logPageSize.value + 1
  const end = Math.min(start + logs.value.length - 1, logTotal.value)
  return `${start}–${end} / ${logTotal.value}`
})

const totalIntegrityIssues = computed(() => {
  if (!integrityResult.value) return 0
  return (
    integrityResult.value.orphaned_versions.length
    + integrityResult.value.orphaned_disk_files.length
    + integrityResult.value.missing_files.length
  )
})

const selectedIntegrityCount = computed(() => {
  let c = 0
  for (const v of Object.values(selectedFiles)) if (v) c++
  for (const v of Object.values(selectedDisk)) if (v) c++
  return c
})

function pagedIntegrity<T>(list: T[], page: number): { items: T[]; totalPages: number; range: string } {
  const totalPages = Math.max(1, Math.ceil(list.length / INTEGRITY_PAGE_SIZE))
  const safePage = Math.min(Math.max(1, page), totalPages)
  const start = (safePage - 1) * INTEGRITY_PAGE_SIZE
  const items = list.slice(start, start + INTEGRITY_PAGE_SIZE)
  const range = list.length ? `${start + 1}–${Math.min(start + INTEGRITY_PAGE_SIZE, list.length)} / ${list.length}` : '0–0 / 0'
  return { items, totalPages, range }
}

const orphanedVersionsPage = computed(() =>
  pagedIntegrity(integrityResult.value?.orphaned_versions ?? [], integrityPage.orphaned_versions),
)
const orphanedDiskPage = computed(() =>
  pagedIntegrity(integrityResult.value?.orphaned_disk_files ?? [], integrityPage.orphaned_disk_files),
)
const missingFilesPage = computed(() =>
  pagedIntegrity(integrityResult.value?.missing_files ?? [], integrityPage.missing_files),
)

function stopPolling() {
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

function startPolling() {
  if (pollTimer) return
  pollTimer = setInterval(() => {
    void loadReindexStatus()
    void appStore.refresh()
  }, 1500)
}

async function loadReindexStatus() {
  try {
    const data = await getReindexStatus()
    reindexStatus.value = data
    if (data?.running) {
      wasRunning = true
      if (data.ocr_mode) ocrMode.value = data.ocr_mode
      startPolling()
    } else {
      stopPolling()
      if (wasRunning) {
        wasRunning = false
        void appStore.refresh()
        void loadLogs(false)
      }
    }
  } catch {
    stopPolling()
  }
}

async function handleStartReindex() {
  if (reindexStatus.value?.running) return
  try {
    const res = await startReindex(ocrMode.value)
    if (res.progress) reindexStatus.value = res.progress
    wasRunning = true
    startPolling()
    await loadReindexStatus()
  } catch {}
}

async function handleScanIntegrity() {
  if (integrityScanning.value) return
  integrityScanning.value = true
  integrityError.value = ''
  integrityCleanMsg.value = ''
  try {
    const data = await scanStorageIntegrity()
    integrityResult.value = data
    for (const k of Object.keys(selectedFiles)) delete selectedFiles[k]
    for (const k of Object.keys(selectedDisk)) delete selectedDisk[k]
    for (const item of data.orphaned_versions) selectedFiles[item.file_id] = true
    for (const item of data.orphaned_disk_files) selectedDisk[item.relative_path] = true
    for (const item of data.missing_files) selectedFiles[item.file_id] = !item.latest_version
    integrityPage.orphaned_versions = 1
    integrityPage.orphaned_disk_files = 1
    integrityPage.missing_files = 1
  } catch (err) {
    integrityError.value = extractApiError(err).message
  } finally {
    integrityScanning.value = false
  }
}

function toggleAllCategory(cat: 'orphaned_versions' | 'orphaned_disk_files' | 'missing_files', val: boolean) {
  if (!integrityResult.value) return
  if (cat === 'orphaned_disk_files') {
    for (const item of integrityResult.value.orphaned_disk_files) {
      selectedDisk[item.relative_path] = val
    }
  } else {
    for (const item of integrityResult.value[cat]) {
      selectedFiles[item.file_id] = val
    }
  }
}

function handleCleanIntegrity() {
  const fileIds = Object.entries(selectedFiles).filter(([, v]) => v).map(([k]) => k)
  const diskPaths = Object.entries(selectedDisk).filter(([, v]) => v).map(([k]) => k)
  if (fileIds.length + diskPaths.length === 0 || integrityCleaning.value) return

  confirm.require({
    header: t('settings.monitoring.integrity_confirm_title'),
    message: t('settings.monitoring.integrity_confirm_message', {
      dbCount: fileIds.length,
      diskCount: diskPaths.length,
    }),
    icon: 'pi pi-exclamation-triangle',
    acceptLabel: t('ok'),
    rejectLabel: t('cancel'),
    acceptClass: 'p-button-danger',
    accept: async () => {
      integrityCleaning.value = true
      integrityError.value = ''
      integrityCleanMsg.value = ''
      try {
        const res = await cleanStorageIntegrity(fileIds, diskPaths)
        integrityCleanMsg.value = t('settings.monitoring.integrity_clean_success', {
          dbCount: res.cleaned_db_files,
          diskCount: res.cleaned_disk_files,
        })
        await handleScanIntegrity()
        await appStore.refresh()
      } catch (err) {
        integrityError.value = extractApiError(err).message
      } finally {
        integrityCleaning.value = false
      }
    },
  })
}

async function loadLogs(resetPage = false) {
  if (resetPage) logPage.value = 1
  logsLoading.value = true
  try {
    const res = await listServerLogs({
      limit: logPageSize.value,
      offset: (logPage.value - 1) * logPageSize.value,
      level: logLevel.value && logLevel.value !== 'ALL' ? logLevel.value : undefined,
      message: logMessage.value.trim() || undefined,
    })
    logs.value = res.logs
    logTotal.value = res.total
  } catch {
    logs.value = []
    logTotal.value = 0
  } finally {
    logsLoading.value = false
  }
}

function logRowClass(level: string): string {
  if (level === 'ERROR' || level === 'FATAL') return 'log-err'
  if (level === 'WARN') return 'log-warn'
  return 'log-info'
}

onMounted(async () => {
  await Promise.all([appStore.refresh(), loadLogs(true), loadReindexStatus(), loadPreviewStatus()])
})

onUnmounted(() => {
  stopPolling()
  stopPreviewPolling()
})
</script>

<template>
  <div class="settings-monitoring" data-testid="settings-monitoring-view">
    <!-- 1. Background Tasks -->
    <section class="mon-card">
      <h2>{{ t('settings.monitoring.background_tasks') }}</h2>
      <p class="task-line">
        <strong>{{ t('settings.monitoring.queued_tasks', { count: app?.queued_tasks ?? 0 }) }}</strong>
        <i v-if="(app?.queued_tasks ?? 0) === 0" class="pi pi-check-circle text-ok" />
        <i v-else class="pi pi-spin pi-spinner text-warn" />
      </p>
      <p class="desc-text">{{ t('settings.monitoring.queued_tasks_explain') }}</p>
    </section>

    <!-- 1b. Database Connection Pool -->
    <section v-if="dbPool" class="mon-card" data-testid="monitoring-db-pool-card">
      <div class="pool-header">
        <div class="pool-title-wrap">
          <h2>{{ t('settings.monitoring.db_pool_title') }}</h2>
          <Tag :value="dbPool.provider" severity="info" />
        </div>
        <Button
          type="button"
          icon="pi pi-refresh"
          severity="secondary"
          outlined
          size="small"
          :loading="dbPoolRefreshing"
          data-testid="monitoring-db-pool-refresh-btn"
          @click="refreshDbPool"
        />
      </div>
      <ProgressBar :value="dbPoolPercent" />
      <div class="pool-metrics-grid">
        <div class="pool-metric">
          <span class="pool-metric-label">{{ t('settings.monitoring.db_pool_active') }}</span>
          <strong class="pool-metric-value" :class="{ 'text-warn': dbPoolPercent >= 80 }">{{ dbPool.active }}</strong>
        </div>
        <div class="pool-metric">
          <span class="pool-metric-label">{{ t('settings.monitoring.db_pool_idle') }}</span>
          <strong class="pool-metric-value">{{ dbPool.idle }}</strong>
        </div>
        <div class="pool-metric">
          <span class="pool-metric-label">{{ t('settings.monitoring.db_pool_total') }}</span>
          <strong class="pool-metric-value">{{ dbPool.total }}</strong>
        </div>
        <div class="pool-metric">
          <span class="pool-metric-label">{{ t('settings.monitoring.db_pool_waiting') }}</span>
          <strong class="pool-metric-value" :class="{ 'text-danger': dbPool.waiting > 0 }">{{ dbPool.waiting }}</strong>
        </div>
        <div class="pool-metric">
          <span class="pool-metric-label">{{ t('settings.monitoring.db_pool_max') }}</span>
          <strong class="pool-metric-value">{{ dbPool.max }}</strong>
        </div>
      </div>
      <p class="desc-text">{{ t('settings.monitoring.db_pool_explain') }}</p>
    </section>

    <!-- 2. Indexing / Reindex -->
    <section class="mon-card">
      <h2>{{ t('settings.monitoring.indexing') }}</h2>
      <p class="desc-text">{{ t('settings.monitoring.indexing_info') }}</p>
      <div class="toolbar-row">
        <label class="inline-label">{{ t('settings.monitoring.ocr_mode_label') }}</label>
        <Select
          v-model="ocrMode"
          :options="ocrModeOptions"
          option-label="label"
          option-value="value"
          size="small"
          :disabled="Boolean(reindexStatus?.running)"
        />
        <Button
          :label="t('settings.monitoring.start_reindexing')"
          icon="pi pi-refresh"
          severity="danger"
          size="small"
          :loading="Boolean(reindexStatus?.running)"
          @click="handleStartReindex"
        />
      </div>

      <div v-if="reindexStatus?.phase && reindexStatus.phase !== 'IDLE'" class="progress-panel">
        <div class="progress-head">
          <strong>{{ t('settings.monitoring.reindex_progress_title') }}</strong>
          <Tag
            :value="`${t(`settings.monitoring.reindex_phase_${reindexStatus.phase}`)} (${reindexStatus.percent ?? 0}%)`"
            :severity="reindexStatus.running ? 'info' : reindexStatus.phase === 'DONE' ? 'success' : 'danger'"
          />
        </div>
        <ProgressBar :value="reindexStatus.percent ?? 0" />
        <div class="stats-grid">
          <span>
            <strong>{{ t('settings.monitoring.reindex_docs_progress') }}:</strong>
            {{ reindexStatus.processed_documents ?? 0 }} / {{ reindexStatus.total_documents ?? 0 }}
          </span>
          <span>
            <strong>{{ t('settings.monitoring.reindex_files_progress') }}:</strong>
            {{ reindexStatus.processed_files ?? 0 }} / {{ reindexStatus.total_files ?? 0 }}
          </span>
          <span v-if="reindexStatus.ocr_mode && reindexStatus.ocr_mode !== 'NONE'">
            <strong>{{ t('settings.monitoring.reindex_ocr_progress') }}:</strong>
            {{ reindexStatus.ocr_processed ?? 0 }} / {{ reindexStatus.ocr_total ?? 0 }}
          </span>
        </div>
        <Message v-if="reindexStatus.error_message" severity="error" :closable="false">
          {{ reindexStatus.error_message }}
        </Message>
      </div>
    </section>

    <!-- 2b. Batch Preview / Thumbnail Rebuild -->
    <section class="mon-card" data-testid="monitoring-preview-rebuild-section">
      <h2>{{ t('settings.monitoring.preview_rebuild_title') }}</h2>
      <p class="desc-text">{{ t('settings.monitoring.preview_rebuild_desc') }}</p>
      <div class="toolbar-row" style="flex-wrap: wrap; gap: 14px;">
        <label
          v-for="opt in previewTypeOptions"
          :key="opt.value"
          style="display: inline-flex; align-items: center; gap: 6px; cursor: pointer;"
        >
          <Checkbox
            v-model="previewTypes"
            :input-id="`preview-type-${opt.value}`"
            :value="opt.value"
            :disabled="Boolean(previewStatus?.running)"
          />
          <span>{{ opt.label }}</span>
        </label>
        <Button
          :label="t('settings.monitoring.preview_rebuild_start')"
          icon="pi pi-images"
          severity="secondary"
          size="small"
          :disabled="Boolean(previewStatus?.running) || previewTypes.length === 0"
          :loading="Boolean(previewStatus?.running)"
          data-testid="preview-rebuild-start-btn"
          @click="handleStartPreviewRebuild"
        />
      </div>

      <div v-if="previewStatus?.phase && previewStatus.phase !== 'IDLE'" class="progress-panel">
        <div class="progress-head">
          <strong>{{ t('settings.monitoring.preview_rebuild_progress_title') }}</strong>
          <Tag
            :value="`${t(`settings.monitoring.reindex_phase_${previewStatus.phase === 'RUNNING' ? 'INDEXING_FILES' : previewStatus.phase}`)} (${previewStatus.percent ?? 0}%)`"
            :severity="previewStatus.running ? 'info' : previewStatus.phase === 'DONE' ? 'success' : 'danger'"
          />
        </div>
        <ProgressBar :value="previewStatus.percent ?? 0" />
        <div class="stats-grid">
          <span>
            <strong>{{ t('settings.monitoring.reindex_files_progress') }}:</strong>
            {{ previewStatus.processed ?? 0 }} / {{ previewStatus.total ?? 0 }}
          </span>
          <span>
            <strong>{{ t('settings.monitoring.preview_rebuild_succeeded') }}:</strong>
            {{ previewStatus.succeeded ?? 0 }}
          </span>
          <span>
            <strong>{{ t('settings.monitoring.preview_rebuild_failed') }}:</strong>
            {{ previewStatus.failed ?? 0 }}
          </span>
        </div>
        <Message v-if="previewStatus.error_message" severity="error" :closable="false">
          {{ previewStatus.error_message }}
        </Message>
      </div>
    </section>

    <!-- 3. Storage & DB Integrity Scan -->
    <section class="mon-card" data-testid="monitoring-integrity-section">
      <h2>{{ t('settings.monitoring.integrity_title') }}</h2>
      <p class="desc-text">{{ t('settings.monitoring.integrity_info') }}</p>
      <div class="toolbar-row">
        <Button
          :label="t('settings.monitoring.integrity_scan_btn')"
          icon="pi pi-search"
          size="small"
          :loading="integrityScanning"
          :disabled="integrityCleaning"
          data-testid="integrity-scan-btn"
          @click="handleScanIntegrity"
        />
        <Button
          v-if="integrityResult && totalIntegrityIssues > 0"
          :label="t('settings.monitoring.integrity_clean_btn', { count: selectedIntegrityCount })"
          icon="pi pi-trash"
          severity="danger"
          size="small"
          :loading="integrityCleaning"
          :disabled="selectedIntegrityCount === 0"
          @click="handleCleanIntegrity"
        />
      </div>

      <Message v-if="integrityCleanMsg" severity="success" :closable="false">{{ integrityCleanMsg }}</Message>
      <Message v-if="integrityError" severity="error" :closable="false">{{ integrityError }}</Message>
      <Message
        v-if="integrityResult && !integrityScanning && totalIntegrityIssues === 0"
        severity="success"
        :closable="false"
        data-testid="integrity-all-clean"
      >
        {{ t('settings.monitoring.integrity_all_clean', { total: integrityResult.total_db_files }) }}
      </Message>

      <!-- Category 1: Orphaned Historical Versions -->
      <div v-if="integrityResult && integrityResult.orphaned_versions.length > 0" class="integrity-box">
        <div class="box-head">
          <strong>{{ t('settings.monitoring.integrity_orphaned_versions', { count: integrityResult.orphaned_versions.length }) }}</strong>
          <div class="btn-row">
            <Button :label="t('settings.monitoring.integrity_select_all')" size="small" severity="secondary" text @click="toggleAllCategory('orphaned_versions', true)" />
            <Button :label="t('settings.monitoring.integrity_select_none')" size="small" severity="secondary" text @click="toggleAllCategory('orphaned_versions', false)" />
          </div>
        </div>
        <table class="fbv-table">
          <thead>
            <tr>
              <th style="width: 36px" />
              <th>{{ t('settings.monitoring.integrity_col_file') }}</th>
              <th>{{ t('settings.monitoring.integrity_col_document') }}</th>
              <th>{{ t('settings.monitoring.integrity_col_version') }}</th>
              <th>{{ t('settings.monitoring.integrity_col_disk') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in orphanedVersionsPage.items" :key="item.file_id">
              <td><Checkbox v-model="selectedFiles[item.file_id]" binary /></td>
              <td><code>{{ item.file_name || item.file_id }}</code></td>
              <td>
                <RouterLink v-if="item.document_id" :to="`/document/view/${item.document_id}`">
                  {{ item.document_title || item.document_id }}
                </RouterLink>
                <span v-else>-</span>
              </td>
              <td>v{{ (item.version || 0) + 1 }}</td>
              <td>
                <Tag
                  :value="item.disk_exists ? t('settings.monitoring.integrity_disk_present') : t('settings.monitoring.integrity_disk_missing')"
                  :severity="item.disk_exists ? 'secondary' : 'danger'"
                />
              </td>
            </tr>
          </tbody>
        </table>
        <div v-if="orphanedVersionsPage.totalPages > 1" class="pager-bar">
          <span>{{ orphanedVersionsPage.range }}</span>
          <div class="btn-row">
            <Button icon="pi pi-chevron-left" size="small" severity="secondary" outlined :disabled="integrityPage.orphaned_versions <= 1" @click="integrityPage.orphaned_versions--" />
            <span>{{ integrityPage.orphaned_versions }} / {{ orphanedVersionsPage.totalPages }}</span>
            <Button icon="pi pi-chevron-right" size="small" severity="secondary" outlined :disabled="integrityPage.orphaned_versions >= orphanedVersionsPage.totalPages" @click="integrityPage.orphaned_versions++" />
          </div>
        </div>
      </div>

      <!-- Category 2: Orphaned Disk Files -->
      <div v-if="integrityResult && integrityResult.orphaned_disk_files.length > 0" class="integrity-box">
        <div class="box-head">
          <strong>
            {{ t('settings.monitoring.integrity_orphaned_disk', { count: integrityResult.orphaned_disk_files.length }) }}
            ({{ formatFileSize(integrityResult.orphaned_disk_bytes) }})
          </strong>
          <div class="btn-row">
            <Button :label="t('settings.monitoring.integrity_select_all')" size="small" severity="secondary" text @click="toggleAllCategory('orphaned_disk_files', true)" />
            <Button :label="t('settings.monitoring.integrity_select_none')" size="small" severity="secondary" text @click="toggleAllCategory('orphaned_disk_files', false)" />
          </div>
        </div>
        <table class="fbv-table">
          <thead>
            <tr>
              <th style="width: 36px" />
              <th>{{ t('settings.monitoring.integrity_col_path') }}</th>
              <th>{{ t('settings.monitoring.integrity_col_size') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in orphanedDiskPage.items" :key="item.relative_path">
              <td><Checkbox v-model="selectedDisk[item.relative_path]" binary /></td>
              <td><code>storage/{{ item.relative_path }}</code></td>
              <td>{{ formatFileSize(item.size) }}</td>
            </tr>
          </tbody>
        </table>
        <div v-if="orphanedDiskPage.totalPages > 1" class="pager-bar">
          <span>{{ orphanedDiskPage.range }}</span>
          <div class="btn-row">
            <Button icon="pi pi-chevron-left" size="small" severity="secondary" outlined :disabled="integrityPage.orphaned_disk_files <= 1" @click="integrityPage.orphaned_disk_files--" />
            <span>{{ integrityPage.orphaned_disk_files }} / {{ orphanedDiskPage.totalPages }}</span>
            <Button icon="pi pi-chevron-right" size="small" severity="secondary" outlined :disabled="integrityPage.orphaned_disk_files >= orphanedDiskPage.totalPages" @click="integrityPage.orphaned_disk_files++" />
          </div>
        </div>
      </div>

      <!-- Category 3: Missing Physical Files -->
      <div v-if="integrityResult && integrityResult.missing_files.length > 0" class="integrity-box">
        <div class="box-head">
          <strong>{{ t('settings.monitoring.integrity_missing_files', { count: integrityResult.missing_files.length }) }}</strong>
          <div class="btn-row">
            <Button :label="t('settings.monitoring.integrity_select_all')" size="small" severity="secondary" text @click="toggleAllCategory('missing_files', true)" />
            <Button :label="t('settings.monitoring.integrity_select_none')" size="small" severity="secondary" text @click="toggleAllCategory('missing_files', false)" />
          </div>
        </div>
        <Message severity="warn" :closable="false">{{ t('settings.monitoring.integrity_missing_files_warning') }}</Message>
        <table class="fbv-table">
          <thead>
            <tr>
              <th style="width: 36px" />
              <th>{{ t('settings.monitoring.integrity_col_file') }}</th>
              <th>{{ t('settings.monitoring.integrity_col_document') }}</th>
              <th>{{ t('settings.monitoring.integrity_col_version') }}</th>
              <th>{{ t('settings.monitoring.integrity_col_path') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in missingFilesPage.items" :key="item.file_id">
              <td><Checkbox v-model="selectedFiles[item.file_id]" binary /></td>
              <td><code>{{ item.file_name || item.file_id }}</code></td>
              <td>
                <RouterLink v-if="item.document_id" :to="`/document/view/${item.document_id}`">
                  {{ item.document_title || item.document_id }}
                </RouterLink>
                <span v-else>-</span>
              </td>
              <td>
                <Tag
                  :value="item.latest_version ? t('settings.monitoring.integrity_latest_badge') : t('settings.monitoring.integrity_old_badge')"
                  :severity="item.latest_version ? 'danger' : 'secondary'"
                />
              </td>
              <td><code>{{ item.expected_path }}</code></td>
            </tr>
          </tbody>
        </table>
        <div v-if="missingFilesPage.totalPages > 1" class="pager-bar">
          <span>{{ missingFilesPage.range }}</span>
          <div class="btn-row">
            <Button icon="pi pi-chevron-left" size="small" severity="secondary" outlined :disabled="integrityPage.missing_files <= 1" @click="integrityPage.missing_files--" />
            <span>{{ integrityPage.missing_files }} / {{ missingFilesPage.totalPages }}</span>
            <Button icon="pi pi-chevron-right" size="small" severity="secondary" outlined :disabled="integrityPage.missing_files >= missingFilesPage.totalPages" @click="integrityPage.missing_files++" />
          </div>
        </div>
      </div>
    </section>

    <!-- 4. Server Logs (Backend Paginated) -->
    <section class="mon-card" data-testid="monitoring-logs-section">
      <h2>{{ t('settings.monitoring.server_logs') }}</h2>
      <form class="toolbar-row" @submit.prevent="loadLogs(true)">
        <Select
          v-model="logLevel"
          :options="logLevelOptions"
          option-label="label"
          option-value="value"
          size="small"
          @change="loadLogs(true)"
        />
        <InputText
          v-model="logMessage"
          size="small"
          :placeholder="t('settings.monitoring.log_search_placeholder')"
          class="log-search-input"
        />
        <Button type="submit" icon="pi pi-search" severity="secondary" outlined size="small" :loading="logsLoading" />
        <Button
          v-if="logMessage"
          type="button"
          icon="pi pi-times"
          severity="secondary"
          text
          size="small"
          @click="logMessage = ''; loadLogs(true)"
        />
        <Button
          type="button"
          icon="pi pi-refresh"
          severity="secondary"
          outlined
          size="small"
          :loading="logsLoading"
          @click="loadLogs(false)"
        />
      </form>

      <div class="table-wrap">
        <table class="fbv-table logs-table">
          <thead>
            <tr>
              <th style="width: 170px">{{ t('settings.monitoring.log_date') }}</th>
              <th style="width: 140px">{{ t('settings.monitoring.log_tag') }}</th>
              <th>{{ t('settings.monitoring.log_message') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(log, idx) in logs" :key="idx" :class="logRowClass(log.level)">
              <td class="nowrap">{{ formatDateTime(log.date) }}</td>
              <td><code>{{ log.tag }}</code></td>
              <td class="msg-cell">{{ log.message }}</td>
            </tr>
            <tr v-if="!logsLoading && logs.length === 0">
              <td colspan="3" class="empty-cell">{{ t('settings.monitoring.log_empty') }}</td>
            </tr>
          </tbody>
        </table>
      </div>

      <div v-if="logTotal > 0" class="pager-bar">
        <span>{{ logRangeText }}</span>
        <div class="btn-row">
          <Select
            v-model="logPageSize"
            :options="logPageSizeOptions"
            option-label="label"
            option-value="value"
            size="small"
            @change="loadLogs(true)"
          />
          <template v-if="logTotalPages > 1">
            <Button icon="pi pi-chevron-left" size="small" severity="secondary" outlined :disabled="logsLoading || logPage <= 1" @click="logPage--; loadLogs(false)" />
            <span>{{ logPage }} / {{ logTotalPages }}</span>
            <Button icon="pi pi-chevron-right" size="small" severity="secondary" outlined :disabled="logsLoading || logPage >= logTotalPages" @click="logPage++; loadLogs(false)" />
          </template>
        </div>
      </div>
    </section>
  </div>
</template>

<style scoped>
.settings-monitoring {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.mon-card {
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border-color);
  border-radius: 10px;
  padding: 18px 20px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.mon-card h2 {
  margin: 0;
  font-size: 1.2rem;
}

.task-line {
  margin: 0;
  display: flex;
  align-items: center;
  gap: 8px;
}

.desc-text {
  margin: 0;
  color: var(--fbv-text-muted);
  font-size: 0.9rem;
}

.pool-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.pool-title-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.pool-metrics-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(110px, 1fr));
  gap: 10px;
}

.pool-metric {
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid var(--fbv-border-color);
  background: var(--fbv-surface-subtle);
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.pool-metric-label {
  font-size: 0.78rem;
  color: var(--fbv-text-muted);
}

.pool-metric-value {
  font-size: 1.15rem;
  line-height: 1.2;
}

.text-danger {
  color: #dc2626;
}

.toolbar-row,
.btn-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.inline-label {
  font-weight: 600;
  font-size: 0.88rem;
}

.progress-panel,
.integrity-box {
  padding: 12px 14px;
  border-radius: 8px;
  border: 1px solid var(--fbv-border-color);
  background: var(--fbv-surface-subtle);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.progress-head,
.box-head,
.pager-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 0.86rem;
}

.stats-grid {
  display: flex;
  gap: 18px;
  flex-wrap: wrap;
  font-size: 0.86rem;
}

.log-search-input {
  min-width: 240px;
  flex: 1;
  max-width: 380px;
}

.table-wrap {
  overflow-x: auto;
}

.fbv-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.85rem;
}

.fbv-table th,
.fbv-table td {
  padding: 7px 9px;
  border-bottom: 1px solid var(--fbv-border-color);
  text-align: left;
  vertical-align: top;
}

.msg-cell {
  word-break: break-word;
  font-family: monospace;
  font-size: 0.8rem;
}

.nowrap {
  white-space: nowrap;
}

.log-warn {
  background: color-mix(in srgb, var(--p-yellow-500, #eab308) 10%, transparent);
}

.log-err {
  background: color-mix(in srgb, var(--p-red-500, #ef4444) 12%, transparent);
}

.empty-cell {
  text-align: center !important;
  color: var(--fbv-text-muted);
  padding: 18px !important;
}

.text-ok {
  color: var(--p-green-600, #16a34a);
}

.text-warn {
  color: var(--p-orange-500, #f97316);
}
</style>

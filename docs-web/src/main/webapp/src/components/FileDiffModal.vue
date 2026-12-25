<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import Dialog from 'primevue/dialog'
import Button from 'primevue/button'
import Select from 'primevue/select'
import InputText from 'primevue/inputtext'
import Checkbox from 'primevue/checkbox'
import Tag from 'primevue/tag'
import Message from 'primevue/message'
import ProgressSpinner from 'primevue/progressspinner'
import type { FileItem } from '@/api/file'
import {
  fetchFileDiff,
  filterExcelRowsByContext,
  filterTextLinesByContext,
  parsePdfPageNumber,
  type ExcelDiffRow,
  type FileDiffResponse,
  type SheetDiffDetail,
  type SheetSummaryItem,
  type TextDiffLine,
} from '@/api/fileDiff'
import { extractApiError } from '@/api/client'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import { buildWatermarkStyle, formatDateTime, formatFileSize } from '@/utils/format'

const props = defineProps<{
  visible: boolean
  versions: FileItem[]
  initialBaseId?: string
  initialTargetId?: string
}>()

const emit = defineEmits<{
  (e: 'update:visible', val: boolean): void
}>()

const { t } = useI18n()
const appStore = useAppStore()
const authStore = useAuthStore()

const baseId = ref('')
const targetId = ref('')
const loading = ref(false)
const sheetLoading = ref(false)
const errorMsg = ref('')
const errorType = ref('')
const diffResp = ref<FileDiffResponse | null>(null)

// View options
const preferredViewMode = ref<'split' | 'unified'>('split')
const isNarrow = ref(typeof window !== 'undefined' ? window.innerWidth < 900 : false)
const viewMode = computed<'split' | 'unified'>(() => (isNarrow.value ? 'unified' : preferredViewMode.value))
const showDiffOnlyText = ref(true)
const showDiffOnlyExcel = ref(true)
const forceExpandHighChurn = ref(false)

// Excel sheet sidebar state & client-side cache
const sheetSearch = ref('')
const showChangedSheetsOnly = ref(true)
const activeSheetName = ref('')
const activeSheetDetail = ref<SheetDiffDetail | null>(null)
const sheetCache = ref<Record<string, SheetDiffDetail>>({})

const watermarkStyle = computed(() => buildWatermarkStyle(appStore.info, authStore.user))
const blockCopy = computed(() => diffResp.value !== null && diffResp.value.can_download === false)

const sortedVersions = computed(() => {
  return [...props.versions].sort((a, b) => (b.version ?? 0) - (a.version ?? 0))
})

const versionOptions = computed(() => {
  return sortedVersions.value.map((v) => {
    const vNum = `v${(v.version ?? 0) + 1}`
    const lbl = v.version_label ? ` (${v.version_label})` : ''
    const latest = v.latest_version ? ` [${t('file.versions.latest')}]` : ''
    return {
      value: v.id,
      label: `${vNum}${lbl}${latest} — ${v.name}`,
    }
  })
})

function onWindowResize() {
  isNarrow.value = window.innerWidth < 900
}

onMounted(() => {
  window.addEventListener('resize', onWindowResize)
})

onUnmounted(() => {
  window.removeEventListener('resize', onWindowResize)
})

function initDefaultSelection() {
  const list = sortedVersions.value
  if (list.length < 2) {
    baseId.value = list[0]?.id || ''
    targetId.value = list[0]?.id || ''
    return
  }
  const initT = props.initialTargetId && list.some((v) => v.id === props.initialTargetId)
    ? props.initialTargetId
    : list[0].id
  const initB = props.initialBaseId && list.some((v) => v.id === props.initialBaseId) && props.initialBaseId !== initT
    ? props.initialBaseId
    : (list.find((v) => v.id !== initT)?.id || list[1].id)
  baseId.value = initB
  targetId.value = initT
}

async function runDiff() {
  if (!baseId.value || !targetId.value) return
  if (baseId.value === targetId.value) {
    errorMsg.value = t('file.diff.same_version_error')
    errorType.value = 'SameVersionSelected'
    diffResp.value = null
    return
  }
  loading.value = true
  errorMsg.value = ''
  errorType.value = ''
  diffResp.value = null
  forceExpandHighChurn.value = false
  sheetCache.value = {}
  activeSheetName.value = ''
  activeSheetDetail.value = null
  sheetSearch.value = ''

  try {
    const res = await fetchFileDiff(baseId.value, targetId.value)
    diffResp.value = res
    if (res.category === 'excel' && res.active_sheet_diff) {
      activeSheetName.value = res.active_sheet_diff.sheet_name
      activeSheetDetail.value = res.active_sheet_diff
      sheetCache.value[res.active_sheet_diff.sheet_name] = res.active_sheet_diff
    }
  } catch (err) {
    const apiErr = extractApiError(err)
    errorType.value = apiErr.type || ''
    if (apiErr.type === 'FileDiffDisabled') {
      errorMsg.value = t('file.diff.err_disabled')
    } else if (apiErr.type === 'FileDiffFormatDisabled') {
      errorMsg.value = t('file.diff.err_format_disabled')
    } else if (apiErr.type === 'FileTooLargeForDiff') {
      errorMsg.value = t('file.diff.err_too_large')
    } else if (apiErr.type === 'FileDiffBusy') {
      errorMsg.value = t('file.diff.err_busy')
    } else {
      errorMsg.value = apiErr.message || t('file.diff.err_generic')
    }
  } finally {
    loading.value = false
  }
}

watch(
  () => props.visible,
  (vis) => {
    if (vis) {
      initDefaultSelection()
      void runDiff()
    }
  },
)

function handleSwapVersions() {
  const prevBase = baseId.value
  baseId.value = targetId.value
  targetId.value = prevBase
  void runDiff()
}

function handleVersionChange() {
  void runDiff()
}

async function handleSelectSheet(sheet: SheetSummaryItem) {
  if (!baseId.value || !targetId.value) return
  activeSheetName.value = sheet.name
  forceExpandHighChurn.value = false
  const cached = sheetCache.value[sheet.name]
  if (cached) {
    activeSheetDetail.value = cached
    return
  }
  sheetLoading.value = true
  try {
    const res = await fetchFileDiff(baseId.value, targetId.value, sheet.name)
    if (res.active_sheet_diff) {
      sheetCache.value[sheet.name] = res.active_sheet_diff
      activeSheetDetail.value = res.active_sheet_diff
    }
  } catch (err) {
    errorMsg.value = extractApiError(err).message || t('file.diff.err_generic')
  } finally {
    sheetLoading.value = false
  }
}

// Text / Word / PDF computed display lines
const displayedTextLines = computed<TextDiffLine[]>(() => {
  const td = diffResp.value?.text_diff
  if (!td) return []
  if (showDiffOnlyText.value && td.full_text_included) {
    return filterTextLinesByContext(td.lines, 3)
  }
  return td.lines
})

const isTextHighChurnCollapsed = computed(() => {
  const td = diffResp.value?.text_diff
  return Boolean(td?.high_churn && !forceExpandHighChurn.value)
})

// Excel computed sheets & rows
const excelSheetCounts = computed(() => {
  const sheets = diffResp.value?.excel_sheets || []
  let modified = 0
  let added = 0
  let removed = 0
  let unchanged = 0
  for (const s of sheets) {
    if (s.status === 'MODIFIED') modified++
    else if (s.status === 'ADDED') added++
    else if (s.status === 'REMOVED') removed++
    else unchanged++
  }
  return { total: sheets.length, modified, added, removed, unchanged }
})

const filteredExcelSheets = computed<SheetSummaryItem[]>(() => {
  const sheets = diffResp.value?.excel_sheets || []
  const q = sheetSearch.value.trim().toLowerCase()
  return sheets.filter((s) => {
    if (showChangedSheetsOnly.value && s.status === 'UNCHANGED') return false
    if (q && !s.name.toLowerCase().includes(q)) return false
    return true
  })
})

const displayedExcelRows = computed<ExcelDiffRow[]>(() => {
  const d = activeSheetDetail.value
  if (!d) return []
  if (showDiffOnlyExcel.value && d.full_sheet_included) {
    return filterExcelRowsByContext(d.rows, 2)
  }
  return d.rows
})

const isExcelHighChurnCollapsed = computed(() => {
  return Boolean(activeSheetDetail.value?.high_churn && !forceExpandHighChurn.value)
})

const activeChangePercent = computed(() => {
  if (diffResp.value?.category === 'excel' && activeSheetDetail.value) {
    return Math.round(activeSheetDetail.value.change_ratio * 100)
  }
  if (diffResp.value?.text_diff) {
    return Math.round(diffResp.value.text_diff.change_ratio * 100)
  }
  return 0
})

function onBlockCopyEvent(ev: Event) {
  if (blockCopy.value) {
    ev.preventDefault()
  }
}

function sheetStatusSeverity(status: string): 'warn' | 'success' | 'danger' | 'secondary' {
  if (status === 'MODIFIED') return 'warn'
  if (status === 'ADDED') return 'success'
  if (status === 'REMOVED') return 'danger'
  return 'secondary'
}

function sheetStatusLabel(status: string): string {
  if (status === 'MODIFIED') return t('file.diff.sheet_modified')
  if (status === 'ADDED') return t('file.diff.sheet_added')
  if (status === 'REMOVED') return t('file.diff.sheet_removed')
  return t('file.diff.sheet_unchanged')
}
</script>

<template>
  <Dialog
    :visible="visible"
    modal
    :header="t('file.diff.modal_title')"
    :style="{ width: '95vw', maxWidth: '1600px', height: '90vh' }"
    :content-style="{ display: 'flex', flexDirection: 'column', overflow: 'hidden', padding: '12px 16px', flex: '1 1 auto' }"
    data-testid="file-diff-modal"
    @update:visible="emit('update:visible', $event)"
  >
    <!-- Top Version Selector & Controls Toolbar -->
    <div class="diff-toolbar">
      <div class="diff-selectors">
        <div class="selector-group">
          <span class="selector-label">{{ t('file.diff.base_version') }}</span>
          <Select
            v-model="baseId"
            :options="versionOptions"
            option-label="label"
            option-value="value"
            size="small"
            class="version-select"
            data-testid="diff-base-select"
            @change="handleVersionChange"
          />
        </div>
        <Button
          icon="pi pi-arrow-right-arrow-left"
          size="small"
          severity="secondary"
          outlined
          :title="t('file.diff.swap_sides')"
          data-testid="diff-swap-btn"
          @click="handleSwapVersions"
        />
        <div class="selector-group">
          <span class="selector-label">{{ t('file.diff.target_version') }}</span>
          <Select
            v-model="targetId"
            :options="versionOptions"
            option-label="label"
            option-value="value"
            size="small"
            class="version-select"
            data-testid="diff-target-select"
            @change="handleVersionChange"
          />
        </div>
      </div>

      <div class="diff-view-controls">
        <Tag
          v-if="blockCopy"
          :value="t('file.diff.copy_protected_badge')"
          icon="pi pi-shield"
          severity="warn"
          data-testid="diff-copy-protected-badge"
        />
        <Tag
          v-if="diffResp?.detected_encoding && diffResp.detected_encoding !== 'UTF-8'"
          :value="diffResp.detected_encoding"
          severity="info"
        />

        <!-- Word / Text / PDF mode toggles -->
        <template v-if="diffResp?.status === 'OK' && diffResp.text_diff">
          <div v-if="!isNarrow" class="mode-toggle-group">
            <Button
              :label="t('file.diff.view_split')"
              size="small"
              :severity="preferredViewMode === 'split' ? 'primary' : 'secondary'"
              :outlined="preferredViewMode !== 'split'"
              data-testid="diff-mode-split-btn"
              @click="preferredViewMode = 'split'"
            />
            <Button
              :label="t('file.diff.view_unified')"
              size="small"
              :severity="preferredViewMode === 'unified' ? 'primary' : 'secondary'"
              :outlined="preferredViewMode !== 'unified'"
              data-testid="diff-mode-unified-btn"
              @click="preferredViewMode = 'unified'"
            />
          </div>
          <label v-if="diffResp.text_diff.full_text_included" class="diff-check-inline">
            <Checkbox v-model="showDiffOnlyText" binary data-testid="diff-text-context-only" />
            <span>{{ t('file.diff.diff_only_text') }}</span>
          </label>
        </template>

        <!-- Excel mode toggle -->
        <template v-if="diffResp?.status === 'OK' && diffResp.category === 'excel' && activeSheetDetail">
          <label v-if="activeSheetDetail.full_sheet_included" class="diff-check-inline">
            <Checkbox v-model="showDiffOnlyExcel" binary data-testid="diff-excel-context-only" />
            <span>{{ t('file.diff.diff_only_excel') }}</span>
          </label>
        </template>
      </div>
    </div>

    <!-- Error banner -->
    <Message v-if="errorMsg" severity="error" :closable="false" style="margin-bottom: 10px;" data-testid="diff-error-banner">
      {{ errorMsg }}
    </Message>

    <!-- Loading spinner -->
    <div v-if="loading" class="diff-center-box">
      <ProgressSpinner style="width: 40px; height: 40px;" />
      <span class="diff-muted">{{ t('file.diff.loading') }}</span>
    </div>

    <!-- Main Diff Workspace (Watermark + Anti-Copy Protection Wrapper) -->
    <div
      v-else-if="diffResp"
      class="diff-stage"
      :class="{ 'diff-no-copy': blockCopy }"
      data-testid="diff-stage"
      @copy="onBlockCopyEvent"
      @cut="onBlockCopyEvent"
      @contextmenu="onBlockCopyEvent"
      @dragstart="onBlockCopyEvent"
    >
      <!-- Watermark Overlay when preview watermark is enabled -->
      <div
        v-if="watermarkStyle"
        class="diff-watermark-overlay"
        :style="watermarkStyle"
        data-testid="diff-watermark"
      />

      <!-- Status: IDENTICAL -->
      <div v-if="diffResp.status === 'IDENTICAL'" class="diff-status-panel" data-testid="diff-status-identical">
        <Message severity="success" :closable="false">
          <i class="pi pi-check-circle" style="margin-right: 6px;" />
          <strong>{{ t('file.diff.status_identical') }}</strong>
        </Message>
        <div class="meta-compare-grid">
          <div class="meta-card">
            <div class="meta-title">{{ t('file.diff.base_version') }} (v{{ diffResp.base.version }})</div>
            <div><strong>{{ diffResp.base.name }}</strong></div>
            <div class="diff-muted">{{ formatFileSize(diffResp.base.size) }} · {{ formatDateTime(diffResp.base.create_date) }}</div>
          </div>
          <div class="meta-card">
            <div class="meta-title">{{ t('file.diff.target_version') }} (v{{ diffResp.target.version }})</div>
            <div><strong>{{ diffResp.target.name }}</strong></div>
            <div class="diff-muted">{{ formatFileSize(diffResp.target.size) }} · {{ formatDateTime(diffResp.target.create_date) }}</div>
          </div>
        </div>
      </div>

      <!-- Status: INCOMPATIBLE / UNSUPPORTED / SCANNED_PDF_NO_TEXT / PASSWORD_PROTECTED / PARSE_ERROR -->
      <div v-else-if="diffResp.status !== 'OK'" class="diff-status-panel" :data-testid="`diff-status-${diffResp.status.toLowerCase()}`">
        <Message severity="warn" :closable="false">
          <strong v-if="diffResp.status === 'INCOMPATIBLE'">{{ t('file.diff.status_incompatible') }}</strong>
          <strong v-else-if="diffResp.status === 'UNSUPPORTED'">{{ t('file.diff.status_unsupported') }}</strong>
          <strong v-else-if="diffResp.status === 'SCANNED_PDF_NO_TEXT'">{{ t('file.diff.status_scanned_pdf') }}</strong>
          <strong v-else-if="diffResp.status === 'PASSWORD_PROTECTED'">{{ t('file.diff.status_password_protected') }}</strong>
          <strong v-else>{{ t('file.diff.status_parse_error') }}</strong>
        </Message>

        <table class="meta-table">
          <thead>
            <tr>
              <th>{{ t('file.diff.meta_field') }}</th>
              <th>{{ t('file.diff.base_version') }} (v{{ diffResp.base.version }})</th>
              <th>{{ t('file.diff.target_version') }} (v{{ diffResp.target.version }})</th>
            </tr>
          </thead>
          <tbody>
            <tr>
              <td>{{ t('file.versions.filename') }}</td>
              <td>{{ diffResp.base.name }}</td>
              <td>{{ diffResp.target.name }}</td>
            </tr>
            <tr>
              <td>{{ t('document.view.content.col_type') }}</td>
              <td><code>.{{ diffResp.base_ext || '?' }}</code> ({{ diffResp.base.mimetype }})</td>
              <td><code>.{{ diffResp.target_ext || '?' }}</code> ({{ diffResp.target.mimetype }})</td>
            </tr>
            <tr>
              <td>{{ t('document.view.content.col_size') }}</td>
              <td>{{ formatFileSize(diffResp.base.size) }}</td>
              <td>{{ formatFileSize(diffResp.target.size) }}</td>
            </tr>
            <tr>
              <td>{{ t('file.versions.create_date') }}</td>
              <td>{{ formatDateTime(diffResp.base.create_date) }}</td>
              <td>{{ formatDateTime(diffResp.target.create_date) }}</td>
            </tr>
          </tbody>
        </table>
      </div>

      <!-- Status: OK — Word / Plain Text / PDF Diff -->
      <div v-else-if="diffResp.text_diff" class="diff-text-workspace">
        <!-- Stats & Warnings Strip -->
        <div class="diff-stats-bar">
          <span class="stat-pill stat-add">+{{ diffResp.text_diff.added_count }}</span>
          <span class="stat-pill stat-mod">~{{ diffResp.text_diff.modified_count }}</span>
          <span class="stat-pill stat-del">-{{ diffResp.text_diff.removed_count }}</span>
          <span class="diff-muted">
            {{ t('file.diff.change_ratio_label', { percent: activeChangePercent }) }}
          </span>
          <Tag
            v-if="diffResp.text_diff.diff_truncated"
            :value="t('file.diff.truncated_items_notice', { total: diffResp.text_diff.total_diff_items })"
            severity="warn"
          />
          <Tag
            v-if="diffResp.input_truncated"
            :value="t('file.diff.input_truncated_notice')"
            severity="info"
          />
        </div>

        <!-- High-Churn (>70%) Collapsible Guardrail -->
        <div v-if="isTextHighChurnCollapsed" class="high-churn-box" data-testid="diff-high-churn-banner">
          <Message severity="warn" :closable="false">
            <div class="high-churn-content">
              <div>
                <strong>{{ t('file.diff.high_churn_title', { percent: activeChangePercent }) }}</strong>
                <div class="diff-muted" style="margin-top: 4px;">{{ t('file.diff.high_churn_desc') }}</div>
              </div>
              <Button
                :label="t('file.diff.expand_anyway')"
                icon="pi pi-chevron-down"
                size="small"
                severity="warn"
                outlined
                data-testid="diff-expand-high-churn-btn"
                @click="forceExpandHighChurn = true"
              />
            </div>
          </Message>
        </div>

        <!-- Split View -->
        <div v-else-if="viewMode === 'split'" class="diff-scroll-area" data-testid="diff-text-split">
          <table class="diff-code-table split-table">
            <thead>
              <tr>
                <th class="col-ln">#</th>
                <th class="col-code">{{ t('file.diff.base_version') }} (v{{ diffResp.base.version }} · {{ diffResp.base.name }})</th>
                <th class="col-ln">#</th>
                <th class="col-code">{{ t('file.diff.target_version') }} (v{{ diffResp.target.version }} · {{ diffResp.target.name }})</th>
              </tr>
            </thead>
            <tbody>
              <template v-for="(line, idx) in displayedTextLines" :key="idx">
                <tr v-if="line.op === 'COLLAPSED'" class="row-collapsed">
                  <td colspan="4">{{ t('file.diff.collapsed_lines', { count: line.skipped_count || 0 }) }}</td>
                </tr>
                <tr
                  v-else-if="line.op === 'EQUAL' && parsePdfPageNumber(line.base_text) !== null"
                  class="row-pdf-page"
                >
                  <td colspan="4">{{ t('file.diff.pdf_page_divider', { page: parsePdfPageNumber(line.base_text) }) }}</td>
                </tr>
                <tr v-else :class="`row-${line.op.toLowerCase()}`">
                  <td class="col-ln">{{ line.base_line ?? '' }}</td>
                  <td class="col-code" :class="{ 'cell-del': line.op === 'DELETE' || line.op === 'MODIFY', 'cell-empty': line.op === 'INSERT' }">
                    <template v-if="line.op === 'MODIFY' && line.base_spans?.length">
                      <span
                        v-for="(sp, si) in line.base_spans"
                        :key="si"
                        :class="sp.op === 'DELETE' ? 'inline-del' : ''"
                      >{{ sp.text }}</span>
                    </template>
                    <template v-else-if="parsePdfPageNumber(line.base_text) !== null">
                      <span class="pdf-page-inline">{{ t('file.diff.pdf_page_divider', { page: parsePdfPageNumber(line.base_text) }) }}</span>
                    </template>
                    <template v-else>{{ line.base_text ?? '' }}</template>
                  </td>
                  <td class="col-ln">{{ line.target_line ?? '' }}</td>
                  <td class="col-code" :class="{ 'cell-add': line.op === 'INSERT' || line.op === 'MODIFY', 'cell-empty': line.op === 'DELETE' }">
                    <template v-if="line.op === 'MODIFY' && line.target_spans?.length">
                      <span
                        v-for="(sp, si) in line.target_spans"
                        :key="si"
                        :class="sp.op === 'INSERT' ? 'inline-add' : ''"
                      >{{ sp.text }}</span>
                    </template>
                    <template v-else-if="parsePdfPageNumber(line.target_text) !== null">
                      <span class="pdf-page-inline">{{ t('file.diff.pdf_page_divider', { page: parsePdfPageNumber(line.target_text) }) }}</span>
                    </template>
                    <template v-else>{{ line.target_text ?? '' }}</template>
                  </td>
                </tr>
              </template>
            </tbody>
          </table>
        </div>

        <!-- Unified View -->
        <div v-else class="diff-scroll-area" data-testid="diff-text-unified">
          <table class="diff-code-table unified-table">
            <thead>
              <tr>
                <th class="col-ln">v{{ diffResp.base.version }}</th>
                <th class="col-ln">v{{ diffResp.target.version }}</th>
                <th class="col-sign"></th>
                <th class="col-code">{{ t('file.diff.unified_content_col') }}</th>
              </tr>
            </thead>
            <tbody>
              <template v-for="(line, idx) in displayedTextLines" :key="idx">
                <tr v-if="line.op === 'COLLAPSED'" class="row-collapsed">
                  <td colspan="4">{{ t('file.diff.collapsed_lines', { count: line.skipped_count || 0 }) }}</td>
                </tr>
                <tr
                  v-else-if="line.op === 'EQUAL' && parsePdfPageNumber(line.base_text) !== null"
                  class="row-pdf-page"
                >
                  <td colspan="4">{{ t('file.diff.pdf_page_divider', { page: parsePdfPageNumber(line.base_text) }) }}</td>
                </tr>
                <template v-else-if="line.op === 'MODIFY'">
                  <tr class="row-delete">
                    <td class="col-ln">{{ line.base_line ?? '' }}</td>
                    <td class="col-ln"></td>
                    <td class="col-sign">-</td>
                    <td class="col-code cell-del">
                      <template v-if="line.base_spans?.length">
                        <span
                          v-for="(sp, si) in line.base_spans"
                          :key="si"
                          :class="sp.op === 'DELETE' ? 'inline-del' : ''"
                        >{{ sp.text }}</span>
                      </template>
                      <template v-else>{{ line.base_text ?? '' }}</template>
                    </td>
                  </tr>
                  <tr class="row-insert">
                    <td class="col-ln"></td>
                    <td class="col-ln">{{ line.target_line ?? '' }}</td>
                    <td class="col-sign">+</td>
                    <td class="col-code cell-add">
                      <template v-if="line.target_spans?.length">
                        <span
                          v-for="(sp, si) in line.target_spans"
                          :key="si"
                          :class="sp.op === 'INSERT' ? 'inline-add' : ''"
                        >{{ sp.text }}</span>
                      </template>
                      <template v-else>{{ line.target_text ?? '' }}</template>
                    </td>
                  </tr>
                </template>
                <tr v-else :class="`row-${line.op.toLowerCase()}`">
                  <td class="col-ln">{{ line.base_line ?? '' }}</td>
                  <td class="col-ln">{{ line.target_line ?? '' }}</td>
                  <td class="col-sign">{{ line.op === 'INSERT' ? '+' : (line.op === 'DELETE' ? '-' : ' ') }}</td>
                  <td
                    class="col-code"
                    :class="{ 'cell-add': line.op === 'INSERT', 'cell-del': line.op === 'DELETE' }"
                  >
                    {{ line.op === 'DELETE' ? (line.base_text ?? '') : (line.target_text ?? '') }}
                  </td>
                </tr>
              </template>
            </tbody>
          </table>
        </div>
      </div>

      <!-- Status: OK — Excel Two-Phase Multi-Sheet Diff -->
      <div v-else-if="diffResp.category === 'excel'" class="diff-excel-workspace" data-testid="diff-excel-workspace">
        <!-- Left Sidebar: Searchable Sheet Summary List -->
        <aside class="excel-sidebar" data-testid="diff-excel-sidebar">
          <div class="sidebar-summary">
            <div class="sidebar-title">
              {{ t('file.diff.excel_sheets_summary', {
                total: excelSheetCounts.total,
                changed: excelSheetCounts.modified + excelSheetCounts.added + excelSheetCounts.removed,
              }) }}
            </div>
            <div class="sidebar-badges">
              <span v-if="excelSheetCounts.modified" class="stat-pill stat-mod">~{{ excelSheetCounts.modified }}</span>
              <span v-if="excelSheetCounts.added" class="stat-pill stat-add">+{{ excelSheetCounts.added }}</span>
              <span v-if="excelSheetCounts.removed" class="stat-pill stat-del">-{{ excelSheetCounts.removed }}</span>
              <span class="diff-muted">{{ t('file.diff.sheet_unchanged_count', { count: excelSheetCounts.unchanged }) }}</span>
            </div>
            <Tag
              v-if="diffResp.excel_sheets_truncated"
              :value="t('file.diff.excel_sheets_truncated_notice', { total: diffResp.excel_total_sheets })"
              severity="warn"
              style="margin-top: 4px;"
            />
          </div>

          <InputText
            v-model="sheetSearch"
            size="small"
            fluid
            :placeholder="t('file.diff.search_sheets_placeholder')"
            data-testid="diff-excel-sheet-search"
          />

          <label class="diff-check-inline" style="margin: 4px 0;">
            <Checkbox v-model="showChangedSheetsOnly" binary data-testid="diff-excel-changed-only" />
            <span>{{ t('file.diff.show_changed_sheets_only') }}</span>
          </label>

          <div class="sheet-list">
            <button
              v-for="s in filteredExcelSheets"
              :key="s.name"
              type="button"
              class="sheet-item"
              :class="{ active: s.name === activeSheetName }"
              :data-testid="`diff-sheet-item-${s.name}`"
              @click="handleSelectSheet(s)"
            >
              <div class="sheet-item-top">
                <span class="sheet-name" :title="s.name">{{ s.name }}</span>
                <Tag :value="sheetStatusLabel(s.status)" :severity="sheetStatusSeverity(s.status)" />
              </div>
              <div class="sheet-item-counts">
                <span v-if="s.modified_rows" class="cnt-mod">~{{ s.modified_rows }}</span>
                <span v-if="s.added_rows" class="cnt-add">+{{ s.added_rows }}</span>
                <span v-if="s.removed_rows" class="cnt-del">-{{ s.removed_rows }}</span>
                <span v-if="s.status === 'UNCHANGED'" class="diff-muted">{{ s.target_rows }} {{ t('file.diff.rows_unit') }}</span>
              </div>
            </button>
            <div v-if="filteredExcelSheets.length === 0" class="diff-muted" style="padding: 12px; text-align: center;">
              {{ t('file.diff.no_matching_sheets') }}
            </div>
          </div>
        </aside>

        <!-- Right Pane: Active Sheet Table Diff -->
        <section class="excel-detail-pane">
          <div v-if="sheetLoading" class="diff-center-box">
            <ProgressSpinner style="width: 32px; height: 32px;" />
          </div>

          <template v-else-if="activeSheetDetail">
            <div class="diff-stats-bar">
              <strong>{{ activeSheetDetail.sheet_name }}</strong>
              <Tag :value="sheetStatusLabel(activeSheetDetail.status)" :severity="sheetStatusSeverity(activeSheetDetail.status)" />
              <span class="stat-pill stat-add">+{{ activeSheetDetail.added_rows }}</span>
              <span class="stat-pill stat-mod">~{{ activeSheetDetail.modified_rows }}</span>
              <span class="stat-pill stat-del">-{{ activeSheetDetail.removed_rows }}</span>
              <span class="diff-muted">{{ t('file.diff.change_ratio_label', { percent: activeChangePercent }) }}</span>
              <Tag
                v-if="activeSheetDetail.diff_truncated"
                :value="t('file.diff.truncated_items_notice', { total: activeSheetDetail.total_diff_rows })"
                severity="warn"
              />
              <Tag
                v-if="activeSheetDetail.truncated_rows || activeSheetDetail.truncated_cols"
                :value="t('file.diff.excel_grid_truncated_notice', { rows: Math.max(activeSheetDetail.total_base_rows_raw, activeSheetDetail.total_target_rows_raw) })"
                severity="info"
              />
            </div>

            <div v-if="isExcelHighChurnCollapsed" class="high-churn-box" data-testid="diff-high-churn-banner">
              <Message severity="warn" :closable="false">
                <div class="high-churn-content">
                  <div>
                    <strong>{{ t('file.diff.high_churn_title', { percent: activeChangePercent }) }}</strong>
                    <div class="diff-muted" style="margin-top: 4px;">{{ t('file.diff.high_churn_desc') }}</div>
                  </div>
                  <Button
                    :label="t('file.diff.expand_anyway')"
                    icon="pi pi-chevron-down"
                    size="small"
                    severity="warn"
                    outlined
                    data-testid="diff-expand-high-churn-btn"
                    @click="forceExpandHighChurn = true"
                  />
                </div>
              </Message>
            </div>

            <div v-else-if="activeSheetDetail.status === 'UNCHANGED'" class="diff-center-box">
              <Message severity="success" :closable="false">{{ t('file.diff.sheet_no_changes') }}</Message>
            </div>

            <div v-else class="diff-scroll-area" data-testid="diff-excel-table-wrap">
              <table class="excel-diff-table">
                <thead>
                  <tr>
                    <th class="col-ln sticky-top">v{{ diffResp.base.version }}</th>
                    <th class="col-ln sticky-top">v{{ diffResp.target.version }}</th>
                    <th class="col-sign sticky-top"></th>
                    <th
                      v-for="(colLetter, ci) in activeSheetDetail.column_headers"
                      :key="colLetter"
                      class="sticky-top excel-col-th"
                    >
                      <div class="excel-col-letter">{{ colLetter }}</div>
                      <div v-if="activeSheetDetail.header_row_values[ci]" class="excel-col-sub" :title="activeSheetDetail.header_row_values[ci]">
                        {{ activeSheetDetail.header_row_values[ci] }}
                      </div>
                    </th>
                  </tr>
                </thead>
                <tbody>
                  <template v-for="(row, ri) in displayedExcelRows" :key="ri">
                    <tr v-if="row.op === 'COLLAPSED'" class="row-collapsed">
                      <td :colspan="3 + activeSheetDetail.column_headers.length">
                        {{ t('file.diff.collapsed_rows', { count: row.skipped_count || 0 }) }}
                      </td>
                    </tr>
                    <tr v-else :class="`row-${row.op.toLowerCase()}`">
                      <td class="col-ln">{{ row.base_row ?? '' }}</td>
                      <td class="col-ln">{{ row.target_row ?? '' }}</td>
                      <td class="col-sign">
                        {{ row.op === 'INSERT' ? '+' : (row.op === 'DELETE' ? '-' : (row.op === 'MODIFY' ? '~' : '')) }}
                      </td>
                      <td
                        v-for="cell in row.cells"
                        :key="cell.col"
                        class="excel-cell"
                        :class="`excel-cell-${cell.op.toLowerCase()}`"
                      >
                        <template v-if="cell.op === 'MODIFIED'">
                          <span class="excel-val-old">{{ cell.base }}</span>
                          <span class="excel-val-arrow">→</span>
                          <span class="excel-val-new">{{ cell.target }}</span>
                        </template>
                        <template v-else-if="cell.op === 'REMOVED'">
                          <span class="excel-val-old">{{ cell.base }}</span>
                        </template>
                        <template v-else-if="cell.op === 'ADDED'">
                          <span class="excel-val-new">{{ cell.target }}</span>
                        </template>
                        <template v-else>{{ cell.target || cell.base || '' }}</template>
                      </td>
                    </tr>
                  </template>
                </tbody>
              </table>
            </div>
          </template>
        </section>
      </div>
    </div>
  </Dialog>
</template>

<style scoped>
.diff-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding-bottom: 10px;
  margin-bottom: 10px;
  border-bottom: 1px solid var(--fbv-border-color, #e2e8f0);
  flex-shrink: 0;
}

.diff-selectors {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.selector-group {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.selector-label {
  font-size: 0.84rem;
  font-weight: 600;
  white-space: nowrap;
}

.version-select {
  min-width: 220px;
  max-width: 340px;
}

.diff-view-controls {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.mode-toggle-group {
  display: inline-flex;
  gap: 4px;
}

.diff-check-inline {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 0.85rem;
  cursor: pointer;
  white-space: nowrap;
}

.diff-stage {
  position: relative;
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.diff-no-copy {
  user-select: none;
  -webkit-user-select: none;
}

.diff-watermark-overlay {
  position: absolute;
  inset: 0;
  pointer-events: none;
  z-index: 20;
  background-repeat: repeat;
}

.diff-center-box {
  flex: 1 1 auto;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding: 24px;
}

.diff-status-panel {
  padding: 12px 4px;
  display: flex;
  flex-direction: column;
  gap: 14px;
  overflow-y: auto;
}

.meta-compare-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(260px, 1fr));
  gap: 12px;
}

.meta-card {
  padding: 12px 14px;
  border-radius: 8px;
  border: 1px solid var(--fbv-border-color, #e2e8f0);
  background: var(--fbv-surface-subtle, rgba(148, 163, 184, 0.08));
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.meta-title {
  font-size: 0.82rem;
  font-weight: 600;
  color: var(--fbv-text-muted, #64748b);
}

.meta-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.88rem;
}

.meta-table th,
.meta-table td {
  padding: 8px 10px;
  border: 1px solid var(--fbv-border-color, #e2e8f0);
  text-align: left;
}

.diff-text-workspace {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.diff-stats-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
  font-size: 0.85rem;
}

.stat-pill {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: 999px;
  font-weight: 700;
  font-size: 0.78rem;
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
}

.stat-add {
  background: rgba(34, 197, 94, 0.16);
  color: #16a34a;
}

.stat-del {
  background: rgba(239, 68, 68, 0.16);
  color: #dc2626;
}

.stat-mod {
  background: rgba(245, 158, 11, 0.18);
  color: #d97706;
}

.high-churn-box {
  padding: 8px 0;
}

.high-churn-content {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
}

.diff-scroll-area {
  flex: 1 1 auto;
  min-height: 0;
  overflow: auto;
  border: 1px solid var(--fbv-border-color, #e2e8f0);
  border-radius: 8px;
}

.diff-code-table {
  width: 100%;
  border-collapse: collapse;
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, "Noto Sans TC", sans-serif;
  font-size: 0.84rem;
  line-height: 1.5;
  table-layout: fixed;
}

.diff-code-table thead th {
  position: sticky;
  top: 0;
  z-index: 5;
  background: var(--fbv-surface-subtle, #f1f5f9);
  padding: 6px 8px;
  border-bottom: 1px solid var(--fbv-border-color, #cbd5e1);
  text-align: left;
  font-weight: 600;
}

.diff-code-table td {
  padding: 3px 8px;
  border-bottom: 1px solid color-mix(in srgb, var(--fbv-border-color, #cbd5e1) 45%, transparent);
  vertical-align: top;
  white-space: pre-wrap;
  word-break: break-word;
}

.col-ln {
  width: 52px;
  text-align: right !important;
  color: var(--fbv-text-muted, #64748b);
  background: color-mix(in srgb, var(--fbv-surface-subtle, #f8fafc) 60%, transparent);
  border-right: 1px solid var(--fbv-border-color, #e2e8f0);
  user-select: none;
}

.col-sign {
  width: 24px;
  text-align: center !important;
  font-weight: 700;
  user-select: none;
}

.split-table .col-code {
  width: calc(50% - 52px);
}

.cell-add {
  background: rgba(34, 197, 94, 0.12);
}

.cell-del {
  background: rgba(239, 68, 68, 0.12);
}

.cell-empty {
  background: color-mix(in srgb, var(--fbv-surface-subtle, #f1f5f9) 45%, transparent);
}

.inline-add {
  background: rgba(34, 197, 94, 0.34);
  border-radius: 3px;
  padding: 0 1px;
}

.inline-del {
  background: rgba(239, 68, 68, 0.34);
  border-radius: 3px;
  padding: 0 1px;
  text-decoration: line-through;
}

.row-collapsed td {
  text-align: center;
  color: var(--fbv-text-muted, #64748b);
  background: color-mix(in srgb, var(--fbv-surface-subtle, #f1f5f9) 85%, transparent);
  font-size: 0.78rem;
  font-style: italic;
  padding: 5px;
}

.row-pdf-page td {
  text-align: center;
  font-weight: 700;
  font-size: 0.8rem;
  color: var(--p-primary-color, #0f766e);
  background: color-mix(in srgb, var(--p-primary-color, #0f766e) 10%, transparent);
  padding: 5px 8px;
}

.pdf-page-inline {
  font-weight: 700;
  color: var(--p-primary-color, #0f766e);
}

/* Excel Two-Phase Layout */
.diff-excel-workspace {
  flex: 1 1 auto;
  min-height: 0;
  display: grid;
  grid-template-columns: 270px minmax(0, 1fr);
  gap: 12px;
}

.excel-sidebar {
  display: flex;
  flex-direction: column;
  gap: 8px;
  border: 1px solid var(--fbv-border-color, #e2e8f0);
  border-radius: 8px;
  padding: 10px;
  min-height: 0;
  overflow: hidden;
  background: var(--fbv-surface-subtle, rgba(148, 163, 184, 0.05));
}

.sidebar-summary {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.sidebar-title {
  font-weight: 700;
  font-size: 0.86rem;
}

.sidebar-badges {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 5px;
  font-size: 0.78rem;
}

.sheet-list {
  flex: 1 1 auto;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.sheet-item {
  width: 100%;
  text-align: left;
  padding: 7px 9px;
  border-radius: 6px;
  border: 1px solid transparent;
  background: transparent;
  color: inherit;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-family: inherit;
}

.sheet-item:hover {
  background: color-mix(in srgb, var(--p-primary-color, #0f766e) 10%, transparent);
}

.sheet-item.active {
  border-color: var(--p-primary-color, #0f766e);
  background: color-mix(in srgb, var(--p-primary-color, #0f766e) 16%, transparent);
}

.sheet-item-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.sheet-name {
  font-weight: 600;
  font-size: 0.84rem;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sheet-item-counts {
  display: flex;
  gap: 8px;
  font-size: 0.76rem;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
}

.cnt-add { color: #16a34a; font-weight: 700; }
.cnt-del { color: #dc2626; font-weight: 700; }
.cnt-mod { color: #d97706; font-weight: 700; }

.excel-detail-pane {
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.excel-diff-table {
  width: max-content;
  min-width: 100%;
  border-collapse: collapse;
  font-size: 0.83rem;
}

.excel-diff-table th.sticky-top {
  position: sticky;
  top: 0;
  z-index: 5;
  background: var(--fbv-surface-subtle, #f1f5f9);
  border-bottom: 1px solid var(--fbv-border-color, #cbd5e1);
  border-right: 1px solid var(--fbv-border-color, #e2e8f0);
  padding: 5px 8px;
  text-align: left;
}

.excel-col-th {
  min-width: 90px;
  max-width: 240px;
}

.excel-col-letter {
  font-weight: 700;
  font-size: 0.78rem;
  color: var(--fbv-text-muted, #64748b);
}

.excel-col-sub {
  font-weight: 600;
  font-size: 0.76rem;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 180px;
}

.excel-diff-table td {
  padding: 4px 8px;
  border-bottom: 1px solid color-mix(in srgb, var(--fbv-border-color, #cbd5e1) 50%, transparent);
  border-right: 1px solid color-mix(in srgb, var(--fbv-border-color, #cbd5e1) 40%, transparent);
  max-width: 280px;
  word-break: break-word;
}

.excel-cell-added {
  background: rgba(34, 197, 94, 0.14);
}

.excel-cell-removed {
  background: rgba(239, 68, 68, 0.14);
}

.excel-cell-modified {
  background: rgba(245, 158, 11, 0.16);
}

.excel-val-old {
  color: #dc2626;
  text-decoration: line-through;
}

.excel-val-arrow {
  margin: 0 5px;
  color: var(--fbv-text-muted, #64748b);
  font-weight: 700;
}

.excel-val-new {
  color: #16a34a;
  font-weight: 600;
}

.diff-muted {
  color: var(--fbv-text-muted, #64748b);
  font-size: 0.82rem;
}

@media (max-width: 900px) {
  .diff-excel-workspace {
    grid-template-columns: 1fr;
    grid-template-rows: 200px minmax(0, 1fr);
  }
}
</style>

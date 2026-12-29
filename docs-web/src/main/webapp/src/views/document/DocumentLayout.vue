<script setup lang="ts">
import { computed, onMounted, provide, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import DOMPurify from 'dompurify'
import InputText from 'primevue/inputtext'
import Button from 'primevue/button'
import Select from 'primevue/select'
import Checkbox from 'primevue/checkbox'
import DatePicker from 'primevue/datepicker'
import Paginator from 'primevue/paginator'
import { listDocuments, type DocumentListItem } from '@/api/document'
import { listTags, type TagItem } from '@/api/tag'
import { fileDataUrl } from '@/api/file'
import { ACCEPTED_LANGUAGES } from '@/constants/locales'
import { formatDate, getFileIconClass, hasNativeThumbnail } from '@/utils/format'

const { t } = useI18n()
const route = useRoute()
const router = useRouter()

const search = ref(typeof route.query.search === 'string' ? route.query.search : '')
const advOpen = ref(false)
const adv = reactive({
  simple: '',
  fulltext: '',
  creator: '',
  language: '',
  afterDate: null as Date | null,
  beforeDate: null as Date | null,
  tagName: '',
  shared: false,
})

const sortColumn = ref<number>(3)
const asc = ref<boolean>(false)
const limit = ref<number>(Number(localStorage.getItem('documentsPageSize')) || 20)
const offset = ref<number>(0)
const displayMode = ref<'list' | 'grid'>(
  localStorage.getItem('displayMode') === 'grid' ? 'grid' : 'list',
)

const loading = ref(false)
const documents = ref<DocumentListItem[]>([])
const totalDocuments = ref(0)
const allTags = ref<TagItem[]>([])
const tagFilterOptions = computed(() =>
  allTags.value.map((tg) => ({
    ...tg,
    displayName: tg.personal_root ? t('tag.personal_space.name') : tg.name,
  })),
)
const thumbErrors = ref<Set<string>>(new Set())

function markThumbError(fileId?: string) {
  if (!fileId) return
  const next = new Set(thumbErrors.value)
  next.add(fileId)
  thumbErrors.value = next
}

let debounceTimer: ReturnType<typeof setTimeout> | null = null

const activeDocId = computed(() =>
  typeof route.params.id === 'string' ? route.params.id : '',
)

const sanitizedSearchEmpty = computed(() => {
  const escaped = search.value
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
  return DOMPurify.sanitize(t('document.search_empty', { search: escaped }))
})

function sanitizeHighlight(html?: string): string {
  if (!html) return ''
  return DOMPurify.sanitize(html, {
    ALLOWED_TAGS: ['strong', 'em', 'b', 'mark'],
    ALLOWED_ATTR: [],
  })
}

const pageSizeOptions = [10, 20, 30, 50, 100].map((n) => ({
  label: String(n),
  value: n,
}))

const sortOptions = computed(() => [
  { label: t('document.title'), value: 1 },
  { label: t('document.creation_date'), value: 3 },
  { label: t('document.last_updated'), value: 6 },
])

function formatDateYmd(d: Date): string {
  const pad = (n: number) => (n < 10 ? `0${n}` : String(n))
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
}

async function fetchDocuments() {
  loading.value = true
  try {
    const res = await listDocuments({
      offset: offset.value,
      limit: limit.value,
      sort_column: sortColumn.value,
      asc: asc.value,
      search: search.value.trim(),
      tz_offset: new Date().getTimezoneOffset(),
    })
    documents.value = res.documents
    totalDocuments.value = res.total
  } catch {
    documents.value = []
    totalDocuments.value = 0
  } finally {
    loading.value = false
  }
}

function reloadFromStart() {
  offset.value = 0
  fetchDocuments()
}

provide('documentListRefresh', reloadFromStart)

watch(search, () => {
  if (debounceTimer) clearTimeout(debounceTimer)
  debounceTimer = setTimeout(() => {
    reloadFromStart()
  }, 250)
})

watch(limit, (val) => {
  localStorage.setItem('documentsPageSize', String(val))
  reloadFromStart()
})

watch(displayMode, (val) => {
  localStorage.setItem('displayMode', val)
})

watch([sortColumn, asc], () => {
  reloadFromStart()
})

watch(
  () => route.query.search,
  (val) => {
    if (typeof val === 'string' && val !== search.value) {
      search.value = val
    }
  },
)

function applyAdvancedSearch() {
  const parts: string[] = []
  if (adv.simple.trim()) parts.push(adv.simple.trim())
  if (adv.fulltext.trim()) parts.push(`full:${adv.fulltext.trim()}`)
  if (adv.creator.trim()) parts.push(`by:${adv.creator.trim()}`)
  if (adv.language) parts.push(`lang:${adv.language}`)
  if (adv.afterDate) parts.push(`after:${formatDateYmd(adv.afterDate)}`)
  if (adv.beforeDate) parts.push(`before:${formatDateYmd(adv.beforeDate)}`)
  if (adv.tagName) {
    const tName = adv.tagName.includes(' ') ? `"${adv.tagName}"` : adv.tagName
    parts.push(`tag:${tName}`)
  }
  if (adv.shared) parts.push('shared:yes')
  search.value = parts.join(' ')
  advOpen.value = false
}

function clearSearch() {
  adv.simple = ''
  adv.fulltext = ''
  adv.creator = ''
  adv.language = ''
  adv.afterDate = null
  adv.beforeDate = null
  adv.tagName = ''
  adv.shared = false
  search.value = ''
}

function onPageChange(event: { first: number; rows: number }) {
  offset.value = event.first
  limit.value = event.rows
  fetchDocuments()
}

function openDocument(doc: DocumentListItem) {
  router.push({ name: 'document-view', params: { id: doc.id } })
}

onMounted(async () => {
  fetchDocuments()
  try {
    allTags.value = await listTags()
  } catch {
    allTags.value = []
  }
})
</script>

<template>
  <div class="doc-shell" data-testid="document-layout">
    <!-- Left Sidebar -->
    <aside class="doc-sidebar">
      <div class="sidebar-card">
        <!-- Search bar -->
        <div class="search-row">
          <div class="search-input-wrap">
            <i class="pi pi-search search-icon" />
            <InputText
              v-model="search"
              :placeholder="t('document.search')"
              class="search-input"
              data-testid="document-search-input"
            />
            <button
              v-if="search"
              type="button"
              class="search-clear-btn"
              :title="t('document.search_clear')"
              @click="clearSearch"
            >
              <i class="pi pi-times" />
            </button>
          </div>
          <Button
            icon="pi pi-sliders-h"
            severity="secondary"
            outlined
            size="small"
            :title="t('document.search')"
            :class="{ 'adv-active': advOpen }"
            data-testid="document-adv-search-toggle"
            @click="advOpen = !advOpen"
          />
        </div>

        <!-- Collapsible Advanced Search -->
        <div v-if="advOpen" class="adv-panel" data-testid="document-adv-search-panel">
          <InputText v-model="adv.simple" :placeholder="t('document.search_simple')" size="small" />
          <InputText v-model="adv.fulltext" :placeholder="t('document.search_fulltext')" size="small" />
          <InputText v-model="adv.creator" :placeholder="t('document.search_creator')" size="small" />
          <Select
            v-model="adv.language"
            :options="ACCEPTED_LANGUAGES"
            option-label="label"
            option-value="key"
            show-clear
            :placeholder="t('document.any_language')"
            size="small"
          />
          <Select
            v-model="adv.tagName"
            :options="tagFilterOptions"
            option-label="displayName"
            option-value="name"
            filter
            show-clear
            :placeholder="t('document.search_tags')"
            size="small"
          />
          <div class="adv-dates">
            <DatePicker
              v-model="adv.afterDate"
              date-format="yy-mm-dd"
              show-button-bar
              :placeholder="t('document.search_after_date')"
              size="small"
            />
            <DatePicker
              v-model="adv.beforeDate"
              date-format="yy-mm-dd"
              show-button-bar
              :placeholder="t('document.search_before_date')"
              size="small"
            />
          </div>
          <div class="adv-checks">
            <label class="adv-check-label">
              <Checkbox v-model="adv.shared" binary />
              <span>{{ t('document.search_shared') }}</span>
            </label>
          </div>
          <div class="adv-actions">
            <Button :label="t('document.search_clear')" severity="secondary" text size="small" @click="clearSearch" />
            <Button :label="t('document.search')" icon="pi pi-search" size="small" @click="applyAdvancedSearch" />
          </div>
        </div>

        <!-- Sort + Total Count + View Toggle -->
        <div class="sort-bar">
          <span class="doc-count">{{ t('document.count', { count: totalDocuments }) }}</span>
          <div class="sort-controls">
            <Select
              v-model="sortColumn"
              :options="sortOptions"
              option-label="label"
              option-value="value"
              size="small"
              class="sort-select"
            />
            <Button
              :icon="asc ? 'pi pi-sort-amount-up-alt' : 'pi pi-sort-amount-down'"
              severity="secondary"
              text
              size="small"
              @click="asc = !asc"
            />
            <Button
              :icon="displayMode === 'list' ? 'pi pi-th-large' : 'pi pi-list'"
              severity="secondary"
              outlined
              size="small"
              :title="displayMode === 'list' ? t('document.display_mode_grid') : t('document.display_mode_list')"
              @click="displayMode = displayMode === 'list' ? 'grid' : 'list'"
            />
          </div>
        </div>

        <!-- Document List / Grid -->
        <div v-if="loading" class="list-loading">
          <i class="pi pi-spin pi-spinner" /> {{ t('loading') }}
        </div>

        <div v-else-if="documents.length === 0" class="list-empty">
          <i class="pi pi-folder-open" />
          <span v-if="search" v-html="sanitizedSearchEmpty" />
          <span v-else>{{ t('document.no_documents') }}</span>
        </div>

        <div v-else-if="displayMode === 'list'" class="doc-list" data-testid="document-list">
          <div
            v-for="doc in documents"
            :key="doc.id"
            class="doc-item"
            :class="{ active: doc.id === activeDocId }"
            data-testid="document-list-item"
            @click="openDocument(doc)"
          >
            <div class="doc-item-header">
              <span class="doc-item-title">
                {{ doc.title }}
                <span class="doc-item-count">({{ doc.file_count }})</span>
                <i
                  v-if="doc.shared"
                  class="pi pi-share-alt meta-shared"
                  :title="t('document.shared')"
                />
              </span>
              <span class="doc-item-date">{{ formatDate(doc.create_date) }}</span>
            </div>
            <div
              v-if="doc.highlight"
              class="doc-item-highlight"
              data-testid="document-list-highlight"
              v-html="sanitizeHighlight(doc.highlight)"
            />
          </div>
        </div>

        <div v-else class="doc-grid">
          <div
            v-for="doc in documents"
            :key="doc.id"
            class="doc-grid-card"
            :class="{ active: doc.id === activeDocId }"
            @click="openDocument(doc)"
          >
            <div class="doc-grid-thumb">
              <img
                v-if="doc.file_id && hasNativeThumbnail(doc.primary_file_mimetype) && !thumbErrors.has(doc.file_id)"
                :src="fileDataUrl(doc.file_id, { size: 'thumb' })"
                :alt="doc.title"
                @error="markThumbError(doc.file_id)"
              />
              <i
                v-else
                :class="getFileIconClass(doc.primary_file_mimetype, doc.primary_file_name)"
                class="doc-grid-icon"
              />
            </div>
            <div class="doc-grid-title" :title="doc.title">{{ doc.title }}</div>
            <div class="doc-grid-date">{{ formatDate(doc.create_date) }}</div>
          </div>
        </div>

        <!-- Pagination + Page Size -->
        <div v-if="totalDocuments > 0" class="sidebar-footer">
          <Paginator
            :first="offset"
            :rows="limit"
            :total-records="totalDocuments"
            template="PrevPageLink CurrentPageReport NextPageLink"
            current-page-report-template="{currentPage}/{totalPages}"
            @page="onPageChange"
          />
          <Select
            v-model="limit"
            :options="pageSizeOptions"
            option-label="label"
            option-value="value"
            size="small"
            class="pagesize-select"
          />
        </div>
      </div>
    </aside>

    <!-- Main Right Pane -->
    <section class="doc-main">
      <RouterView />
    </section>
  </div>
</template>

<style scoped>
.doc-shell {
  display: grid;
  grid-template-columns: clamp(340px, 24vw, 440px) minmax(0, 1fr);
  gap: 16px;
  align-items: start;
}

.sidebar-card {
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border-color);
  border-radius: 10px;
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.search-row {
  display: flex;
  gap: 6px;
  align-items: center;
}

.search-input-wrap {
  position: relative;
  flex: 1;
  display: flex;
  align-items: center;
}

.search-icon {
  position: absolute;
  left: 10px;
  color: var(--fbv-text-muted);
  font-size: 0.85rem;
  pointer-events: none;
}

.search-input {
  width: 100%;
  padding-left: 30px !important;
  padding-right: 28px !important;
}

.search-clear-btn {
  position: absolute;
  right: 6px;
  background: transparent;
  border: none;
  color: var(--fbv-text-muted);
  cursor: pointer;
  padding: 2px 4px;
}

.adv-panel {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px;
  border-radius: 8px;
  background: var(--fbv-surface-subtle);
  border: 1px solid var(--fbv-border-color);
}

.adv-dates {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 6px;
}

.adv-checks {
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
}

.adv-check-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 0.85rem;
  cursor: pointer;
}

.adv-actions {
  display: flex;
  justify-content: flex-end;
  gap: 6px;
}

.sidebar-actions {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
}

.sidebar-right-tools {
  display: flex;
  gap: 4px;
}

.sort-bar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  padding-top: 4px;
  border-top: 1px solid var(--fbv-border-color);
}

.doc-count {
  font-size: 0.8rem;
  color: var(--fbv-text-muted);
}

.sort-controls {
  display: flex;
  align-items: center;
  gap: 2px;
}

.sort-select {
  width: 130px;
}

.list-loading,
.list-empty {
  padding: 28px 12px;
  text-align: center;
  color: var(--fbv-text-muted);
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
  font-size: 0.9rem;
}

.doc-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-height: calc(100vh - 300px);
  overflow-y: auto;
}

.doc-item {
  padding: 9px 10px;
  border-radius: 8px;
  border: 1px solid transparent;
  cursor: pointer;
  transition: background-color 0.15s, border-color 0.15s;
}

.doc-item:hover {
  background: var(--fbv-surface-subtle);
}

.doc-item.active {
  background: color-mix(in srgb, var(--p-primary-color) 12%, transparent);
  border-color: var(--p-primary-color);
}

.doc-item-header {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  gap: 8px;
}

.doc-item-title {
  font-weight: 600;
  font-size: 0.92rem;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.doc-item-date {
  font-size: 0.76rem;
  color: var(--fbv-text-muted);
  flex-shrink: 0;
}

.doc-item-count {
  font-weight: 400;
  color: var(--fbv-text-muted);
  margin-left: 3px;
}

.meta-shared {
  color: var(--p-primary-color);
  font-size: 0.78rem;
  margin-left: 5px;
}

.doc-item-highlight {
  margin-top: 6px;
  padding: 6px 8px;
  border-radius: 6px;
  background: var(--fbv-surface-subtle);
  border: 1px solid color-mix(in srgb, var(--fbv-border-color) 70%, transparent);
  font-size: 0.8rem;
  line-height: 1.45;
  color: var(--fbv-text-muted);
  word-break: break-word;
  overflow-wrap: anywhere;
}

.doc-item-highlight :deep(strong),
.doc-item-highlight :deep(b),
.doc-item-highlight :deep(mark) {
  color: var(--fbv-text-color);
  font-weight: 700;
  background: color-mix(in srgb, var(--p-primary-color) 16%, transparent);
  padding: 0 2px;
  border-radius: 3px;
}

.doc-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
  max-height: calc(100vh - 300px);
  overflow-y: auto;
}

.doc-grid-card {
  border: 1px solid var(--fbv-border-color);
  border-radius: 8px;
  padding: 8px;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 4px;
  text-align: center;
}

.doc-grid-card.active {
  border-color: var(--p-primary-color);
  background: color-mix(in srgb, var(--p-primary-color) 10%, transparent);
}

.doc-grid-thumb {
  height: 82px;
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
  border-radius: 4px;
  background: var(--fbv-surface-subtle);
}

.doc-grid-thumb img {
  max-width: 100%;
  max-height: 100%;
  object-fit: contain;
}

.doc-grid-icon {
  font-size: 1.8rem;
  color: var(--fbv-text-muted);
}

.doc-grid-title {
  font-size: 0.82rem;
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.doc-grid-date {
  font-size: 0.72rem;
  color: var(--fbv-text-muted);
}

.sidebar-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  border-top: 1px solid var(--fbv-border-color);
  padding-top: 8px;
}

.sidebar-footer :deep(.p-paginator) {
  padding: 0;
  background: transparent;
}

.pagesize-select {
  width: 78px;
}

.doc-main {
  min-width: 0;
}

@media (max-width: 960px) {
  .doc-shell {
    grid-template-columns: 1fr;
  }

  .doc-list,
  .doc-grid {
    max-height: 360px;
  }
}
</style>

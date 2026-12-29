<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import Dialog from 'primevue/dialog'
import Button from 'primevue/button'
import InputText from 'primevue/inputtext'
import Checkbox from 'primevue/checkbox'
import RadioButton from 'primevue/radiobutton'
import { buildTagExportUrl, listTags } from '@/api/tag'
import { flattenTagsWithOutline, type FlattenedTagOutline } from '@/utils/tagTree'
import { getActiveLocale } from '@/i18n'

const props = defineProps<{
  visible: boolean
  initialTagId?: string | null
}>()

const emit = defineEmits<{
  'update:visible': [value: boolean]
}>()

const { t } = useI18n()

const loading = ref(false)
const tagFilter = ref('')
const selectableTags = ref<FlattenedTagOutline[]>([])
const selectedMap = reactive<Record<string, boolean>>({})

const options = reactive({
  includeChildren: true,
  format: 'pdf' as 'pdf' | 'xlsx' | 'html' | 'json',
  includeDate: true,
  includeDescription: true,
  includeSize: false,
  linkMode: 'preview' as 'preview' | 'download',
})

const filteredTags = computed(() => {
  const q = tagFilter.value.trim().toLowerCase()
  if (!q) return selectableTags.value
  return selectableTags.value.filter((item) => item.pathText.toLowerCase().includes(q))
})

const hasSelectedTags = computed(() =>
  selectableTags.value.some((item) => Boolean(selectedMap[item.id])),
)

async function loadExportTags() {
  loading.value = true
  tagFilter.value = ''
  for (const key of Object.keys(selectedMap)) {
    delete selectedMap[key]
  }
  try {
    const tags = await listTags(false)
    const list = flattenTagsWithOutline(tags, t('tag.personal_space.name'))
    selectableTags.value = list
    if (props.initialTagId && list.some((item) => item.id === props.initialTagId)) {
      selectedMap[props.initialTagId] = true
    } else {
      for (const item of list) {
        selectedMap[item.id] = true
      }
    }
  } finally {
    loading.value = false
  }
}

watch(
  () => props.visible,
  (val) => {
    if (val) {
      loadExportTags()
    }
  },
)

function selectAllTags() {
  for (const item of filteredTags.value) {
    selectedMap[item.id] = true
  }
}

function clearAllTags() {
  for (const item of filteredTags.value) {
    selectedMap[item.id] = false
  }
}

function exportReport() {
  const selectedIds = selectableTags.value
    .filter((item) => selectedMap[item.id])
    .map((item) => item.id)
  if (selectedIds.length === 0) return

  const baseUrl =
    window.location.origin
    + window.location.pathname.replace(/\/index\.html$/, '').replace(/\/$/, '')
  const url = buildTagExportUrl({
    tagIds: selectedIds,
    format: options.format,
    includeChildren: options.includeChildren,
    includeDate: options.includeDate,
    includeDescription: options.includeDescription,
    includeSize: options.includeSize,
    linkMode: options.linkMode,
    lang: getActiveLocale() || 'zh_TW',
    baseUrl,
  })
  window.open(url, '_blank', 'noopener')
  emit('update:visible', false)
}
</script>

<template>
  <Dialog
    :visible="visible"
    modal
    :style="{ width: '44rem', maxWidth: '95vw' }"
    @update:visible="(v) => emit('update:visible', v)"
  >
    <template #header>
      <div class="export-header">
        <i class="pi pi-file-export" />
        <span>{{ t('tag.export.title') }}</span>
      </div>
    </template>

    <div class="export-form">
      <!-- 1. Tag selection -->
      <div class="export-row">
        <label class="export-label">{{ t('tag.export.select_tags') }}</label>
        <div class="export-field">
          <div class="tag-filter-bar">
            <InputText
              v-model="tagFilter"
              size="small"
              class="filter-input"
              :placeholder="t('tag.tree_filter_placeholder')"
            />
            <Button
              type="button"
              size="small"
              severity="secondary"
              outlined
              :label="t('tag.export.select_all')"
              @click="selectAllTags"
            />
            <Button
              type="button"
              size="small"
              severity="secondary"
              outlined
              :label="t('tag.export.clear_all')"
              @click="clearAllTags"
            />
          </div>

          <div class="tag-checklist">
            <div v-if="loading" class="checklist-empty">
              <i class="pi pi-spin pi-spinner" />
            </div>
            <template v-else-if="filteredTags.length > 0">
              <label
                v-for="item in filteredTags"
                :key="item.id"
                class="checklist-item"
              >
                <Checkbox v-model="selectedMap[item.id]" binary />
                <i class="pi pi-tag" :style="{ color: item.color }" />
                <span v-if="item.code" class="outline-code">[{{ item.code }}]</span>
                <span class="outline-path">{{ item.pathText }}</span>
              </label>
            </template>
            <p v-else class="checklist-empty">{{ t('document.no_tags') }}</p>
          </div>

          <label class="check-line">
            <Checkbox v-model="options.includeChildren" binary />
            <span>{{ t('tag.export.include_children') }}</span>
          </label>
        </div>
      </div>

      <!-- 2. Format -->
      <div class="export-row">
        <label class="export-label">{{ t('tag.export.format') }}</label>
        <div class="export-field radio-stack">
          <label class="radio-line">
            <RadioButton v-model="options.format" input-id="fmt-pdf" value="pdf" />
            <i class="pi pi-file-pdf" style="color: #dc2626" />
            <span>{{ t('tag.export.format_pdf') }}</span>
          </label>
          <label class="radio-line">
            <RadioButton v-model="options.format" input-id="fmt-xlsx" value="xlsx" />
            <i class="pi pi-file-excel" style="color: #16a34a" />
            <span>{{ t('tag.export.format_xlsx') }}</span>
          </label>
          <label class="radio-line">
            <RadioButton v-model="options.format" input-id="fmt-html" value="html" />
            <i class="pi pi-code" style="color: #2563eb" />
            <span>{{ t('tag.export.format_html') }}</span>
          </label>
          <label class="radio-line">
            <RadioButton v-model="options.format" input-id="fmt-json" value="json" />
            <i class="pi pi-database" style="color: var(--fbv-text-muted)" />
            <span>{{ t('tag.export.format_json') }}</span>
          </label>
        </div>
      </div>

      <!-- 3. Display content options -->
      <div v-if="options.format !== 'json'" class="export-row">
        <label class="export-label">{{ t('tag.export.content_options') }}</label>
        <div class="export-field check-stack">
          <label class="check-line">
            <Checkbox v-model="options.includeDate" binary />
            <span>{{ t('tag.export.include_date') }}</span>
          </label>
          <label class="check-line">
            <Checkbox v-model="options.includeDescription" binary />
            <span>{{ t('tag.export.include_description') }}</span>
          </label>
          <label class="check-line">
            <Checkbox v-model="options.includeSize" binary />
            <span>{{ t('tag.export.include_size') }}</span>
          </label>
        </div>
      </div>
      <div v-else class="export-row">
        <span class="export-label" />
        <p class="json-hint">{{ t('tag.export.json_raw_hint') }}</p>
      </div>

      <!-- 4. File link mode -->
      <div class="export-row">
        <label class="export-label">{{ t('tag.export.link_mode') }}</label>
        <div class="export-field radio-stack">
          <label class="radio-line">
            <RadioButton v-model="options.linkMode" input-id="lm-preview" value="preview" />
            <i class="pi pi-eye" />
            <span>{{ t('tag.export.link_mode_preview') }}</span>
          </label>
          <label class="radio-line">
            <RadioButton v-model="options.linkMode" input-id="lm-download" value="download" />
            <i class="pi pi-download" />
            <span>{{ t('tag.export.link_mode_download') }}</span>
          </label>
        </div>
      </div>
    </div>

    <template #footer>
      <Button
        type="button"
        severity="secondary"
        outlined
        :label="t('cancel')"
        @click="emit('update:visible', false)"
      />
      <Button
        type="button"
        icon="pi pi-file-export"
        :label="t('tag.export.submit')"
        :disabled="!hasSelectedTags"
        @click="exportReport"
      />
    </template>
  </Dialog>
</template>

<style scoped>
.export-header {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 700;
  font-size: 1.05rem;
}

.export-form {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.export-row {
  display: grid;
  grid-template-columns: 140px minmax(0, 1fr);
  gap: 12px;
  align-items: start;
}

.export-label {
  font-weight: 600;
  font-size: 0.9rem;
  padding-top: 4px;
  text-align: right;
  color: var(--fbv-text);
}

.export-field {
  min-width: 0;
}

.tag-filter-bar {
  display: flex;
  gap: 6px;
  margin-bottom: 8px;
}

.filter-input {
  flex: 1;
}

.tag-checklist {
  max-height: 200px;
  overflow-y: auto;
  border: 1px solid var(--fbv-border);
  border-radius: 6px;
  background: var(--fbv-surface-alt);
  padding: 8px 10px;
  margin-bottom: 8px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.checklist-item {
  display: flex;
  align-items: center;
  gap: 6px;
  cursor: pointer;
  font-size: 0.88rem;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.outline-code {
  color: var(--fbv-text-muted);
  font-size: 0.8rem;
  flex-shrink: 0;
}

.outline-path {
  overflow: hidden;
  text-overflow: ellipsis;
}

.checklist-empty {
  text-align: center;
  color: var(--fbv-text-muted);
  font-size: 0.86rem;
  margin: 8px 0;
}

.radio-stack,
.check-stack {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.radio-line,
.check-line {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 0.88rem;
  cursor: pointer;
}

.json-hint {
  margin: 0;
  font-size: 0.85rem;
  color: var(--fbv-text-muted);
}

@media (max-width: 640px) {
  .export-row {
    grid-template-columns: 1fr;
    gap: 6px;
  }

  .export-label {
    text-align: left;
  }
}
</style>

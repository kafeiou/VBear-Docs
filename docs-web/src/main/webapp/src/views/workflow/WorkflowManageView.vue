<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import DOMPurify from 'dompurify'
import { useToast } from 'primevue/usetoast'
import { useConfirm } from 'primevue/useconfirm'
import Button from 'primevue/button'
import InputText from 'primevue/inputtext'
import Select from 'primevue/select'
import Tag from 'primevue/tag'
import Message from 'primevue/message'
import {
  deleteRouteModel,
  exportRouteModelJsonUrl,
  listRouteModels,
  previewImportRouteModel,
  type ImportPreviewResult,
  type RouteModelAclSummary,
  type RouteModelItem,
} from '@/api/workflow'
import { extractApiError } from '@/api/client'
import { useDirectoryStore } from '@/stores/directory'
import { useWorkflowDraftStore } from '@/stores/workflowDraft'
import BuiltInTemplatesDialog from '@/components/workflow/BuiltInTemplatesDialog.vue'
import WorkflowApiGuideDialog from '@/components/workflow/WorkflowApiGuideDialog.vue'

const PAGE_SIZE = 20
const MAX_IMPORT_BYTES = 2 * 1024 * 1024
const ALL_CAT = '__ALL__'
const UNCAT = '__UNCATEGORIZED__'

const { t } = useI18n()
const router = useRouter()
const toast = useToast()
const confirm = useConfirm()
const directory = useDirectoryStore()
const draftStore = useWorkflowDraftStore()

const models = ref<RouteModelItem[]>([])
const loading = ref(false)
const searchText = ref('')
const selectedCategory = ref(ALL_CAT)
const currentPage = ref(1)
const importInputRef = ref<HTMLInputElement | null>(null)
const importing = ref(false)
const importError = ref('')

const builtinDialogOpen = ref(false)
const apiGuideOpen = ref(false)
const apiGuideModel = ref<RouteModelItem | null>(null)

const titleHtml = computed(() => DOMPurify.sanitize(t('settings.workflow.title')))

const categoryOptions = computed(() => {
  const cats = new Set<string>()
  let hasUncat = false
  for (const m of models.value) {
    const c = (m.category || '').trim()
    if (c) cats.add(c)
    else hasUncat = true
  }
  const opts = [{ value: ALL_CAT, label: t('workflow_picker.all_categories') }]
  for (const c of Array.from(cats).sort((a, b) => a.localeCompare(b))) {
    opts.push({ value: c, label: c })
  }
  if (hasUncat) {
    opts.push({ value: UNCAT, label: t('workflow_picker.uncategorized') })
  }
  return opts
})

function formatAclLabel(a: RouteModelAclSummary): string {
  return a.type === 'GROUP'
    ? directory.formatGroupDisplay(a.name)
    : directory.formatUserDisplay(a.name)
}

function getAclOverflowTooltip(acls?: RouteModelAclSummary[]): string {
  if (!acls || acls.length <= 4) return ''
  return acls
    .slice(4)
    .map((a) => formatAclLabel(a))
    .join(', ')
}

const filteredModels = computed(() => {
  const q = searchText.value.trim().toLowerCase()
  return models.value.filter((m) => {
    const cat = (m.category || '').trim()
    if (selectedCategory.value === UNCAT && cat) return false
    if (selectedCategory.value !== ALL_CAT && selectedCategory.value !== UNCAT && cat !== selectedCategory.value) {
      return false
    }
    if (!q) return true
    if (m.name.toLowerCase().includes(q)) return true
    if (cat.toLowerCase().includes(q)) return true
    if (m.api_slug && m.api_slug.toLowerCase().includes(q)) return true
    const acls = m.read_acls || []
    return acls.some((a) => {
      const disp = formatAclLabel(a).toLowerCase()
      return a.name.toLowerCase().includes(q) || disp.includes(q)
    })
  })
})

const totalPages = computed(() => Math.max(1, Math.ceil(filteredModels.value.length / PAGE_SIZE)))

const pagedModels = computed(() => {
  const p = Math.min(currentPage.value, totalPages.value)
  const start = (p - 1) * PAGE_SIZE
  return filteredModels.value.slice(start, start + PAGE_SIZE)
})

async function loadModels() {
  loading.value = true
  try {
    models.value = await listRouteModels({ sort_column: 1, asc: true })
    if (currentPage.value > totalPages.value) currentPage.value = 1
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: DOMPurify.sanitize(t('settings.workflow.title'), { RETURN_DOM: true })?.textContent ?? '',
      detail: extractApiError(err).message,
      life: 4000,
    })
  } finally {
    loading.value = false
  }
}

function goAdd() {
  draftStore.clearDraft()
  void router.push({ name: 'workflow-manage-add' })
}

function goEdit(m: RouteModelItem) {
  void router.push({ name: 'workflow-manage-edit', params: { id: m.id } })
}

function openApiGuide(m: RouteModelItem) {
  apiGuideModel.value = m
  apiGuideOpen.value = true
}

function triggerJsonImport() {
  importError.value = ''
  importInputRef.value?.click()
}

async function onJsonFileSelected(ev: Event) {
  const input = ev.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  if (file.size > MAX_IMPORT_BYTES) {
    importError.value = t('settings.workflow.import_file_too_large')
    return
  }
  importing.value = true
  importError.value = ''
  try {
    const rawJson = await file.text()
    const preview = await previewImportRouteModel(rawJson)
    draftStore.setDraft({ source: 'json', preview, rawJson })
    await router.push({ name: 'workflow-manage-add' })
  } catch (err) {
    importError.value = extractApiError(err).message || t('settings.workflow.import_error_invalid')
  } finally {
    importing.value = false
  }
}

function onBuiltInLoaded(payload: {
  preview: ImportPreviewResult
  folder: string
  locale: string
}) {
  draftStore.setDraft({
    source: 'builtin',
    preview: payload.preview,
    builtinFolder: payload.folder,
    builtinLocale: payload.locale,
  })
  void router.push({ name: 'workflow-manage-add' })
}

function confirmDelete(m: RouteModelItem) {
  const delCount = m.delegation_count ?? 0
  const baseMsg = t('settings.workflow.edit.delete_workflow_message')
  const msg = delCount > 0
    ? `${baseMsg}\n\n${t('delegation.delete_model_warning', { count: delCount })}`
    : baseMsg
  confirm.require({
    header: t('settings.workflow.edit.delete_workflow_title'),
    message: msg,
    icon: 'pi pi-exclamation-triangle',
    acceptLabel: t('delete'),
    rejectLabel: t('cancel'),
    acceptClass: 'p-button-danger',
    accept: async () => {
      try {
        await deleteRouteModel(m.id)
        await loadModels()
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

onMounted(async () => {
  await directory.ensureLoaded()
  await loadModels()
})
</script>

<template>
  <div class="wf-manage-view" data-testid="wf-manage-view">
    <div class="wf-manage-head">
      <h3 class="wf-manage-title" v-html="titleHtml" />
      <div class="wf-manage-actions">
        <Button
          type="button"
          :label="t('settings.workflow.builtin_templates_btn')"
          icon="pi pi-book"
          severity="info"
          outlined
          size="small"
          data-testid="wf-manage-builtin-btn"
          @click="builtinDialogOpen = true"
        />
        <Button
          type="button"
          :label="t('settings.workflow.import_json')"
          icon="pi pi-upload"
          severity="secondary"
          outlined
          size="small"
          :loading="importing"
          data-testid="wf-manage-import-btn"
          @click="triggerJsonImport"
        />
        <input
          ref="importInputRef"
          type="file"
          accept=".json,application/json"
          style="display: none;"
          @change="onJsonFileSelected"
        />
        <Button
          type="button"
          :label="t('settings.workflow.add_workflow')"
          icon="pi pi-plus"
          size="small"
          data-testid="wf-manage-add-btn"
          @click="goAdd"
        />
      </div>
    </div>

    <Message v-if="importError" severity="error" closable @close="importError = ''">
      <strong>{{ t('settings.workflow.import_error_title') }}:</strong> {{ importError }}
    </Message>

    <!-- Search & Category Filter Bar -->
    <div class="wf-manage-filters">
      <Select
        v-model="selectedCategory"
        :options="categoryOptions"
        option-label="label"
        option-value="value"
        size="small"
        style="min-width: 190px;"
        @change="currentPage = 1"
      />
      <InputText
        v-model="searchText"
        :placeholder="t('settings.workflow.search_with_acl_placeholder')"
        size="small"
        style="flex: 1; min-width: 240px;"
        data-testid="wf-manage-search"
        @input="currentPage = 1"
      />
      <span class="wf-manage-count">
        {{ filteredModels.length }} / {{ models.length }}
      </span>
    </div>

    <div v-if="loading" class="wf-state-box">
      <i class="pi pi-spin pi-spinner" /> {{ t('loading') }}
    </div>

    <Message v-else-if="filteredModels.length === 0" severity="info" :closable="false">
      {{ t('settings.workflow.no_matching_workflows') }}
    </Message>

    <div v-else class="wf-manage-table-card">
      <div class="wf-table-scroll">
        <table class="wf-manage-table">
          <thead>
            <tr>
              <th>{{ t('settings.workflow.name') }}</th>
              <th>{{ t('settings.workflow.edit.category') }}</th>
              <th>{{ t('directive.acledit.acl_target') }}</th>
              <th style="width: 260px; text-align: right;">{{ t('workflow_center.col_actions') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="m in pagedModels" :key="m.id" data-testid="wf-manage-row">
              <td>
                <div class="wf-name-cell">
                  <strong class="wf-name-link" @click="goEdit(m)">{{ m.name }}</strong>
                  <Tag v-if="m.version" :value="`v${m.version}`" severity="info" />
                  <Tag v-if="m.api_enabled" value="API" severity="success" />
                  <Tag v-if="m.webhook_url" value="Webhook" severity="warn" />
                </div>
              </td>
              <td>
                <Tag v-if="m.category" :value="m.category" severity="secondary" />
                <span v-else class="wf-muted">-</span>
              </td>
              <td>
                <div v-if="m.read_acls && m.read_acls.length > 0" class="wf-acl-chips">
                  <Tag
                    v-for="a in m.read_acls.slice(0, 4)"
                    :key="`${a.type}:${a.id}`"
                    severity="secondary"
                    :icon="a.type === 'GROUP' ? 'pi pi-users' : 'pi pi-user'"
                    :value="formatAclLabel(a)"
                  />
                  <Tag
                    v-if="m.read_acls.length > 4"
                    v-tooltip.top="getAclOverflowTooltip(m.read_acls)"
                    severity="info"
                    :value="`+${m.read_acls.length - 4}`"
                  />
                </div>
                <span v-else class="wf-muted">{{ t('settings.workflow.acl_none') }}</span>
              </td>
              <td style="text-align: right; white-space: nowrap;">
                <Button
                  type="button"
                  icon="pi pi-pencil"
                  severity="secondary"
                  outlined
                  size="small"
                  :title="t('edit')"
                  data-testid="wf-manage-edit-btn"
                  @click="goEdit(m)"
                />
                <Button
                  type="button"
                  icon="pi pi-code"
                  severity="info"
                  outlined
                  size="small"
                  style="margin-left: 4px;"
                  :title="t('settings.workflow.api_guide_btn')"
                  data-testid="wf-manage-api-btn"
                  @click="openApiGuide(m)"
                />
                <a
                  :href="exportRouteModelJsonUrl(m.id)"
                  target="_blank"
                  rel="noopener"
                  style="margin-left: 4px; text-decoration: none;"
                >
                  <Button
                    type="button"
                    icon="pi pi-download"
                    severity="secondary"
                    outlined
                    size="small"
                    :title="t('settings.workflow.export_json')"
                  />
                </a>
                <Button
                  type="button"
                  icon="pi pi-trash"
                  severity="danger"
                  outlined
                  size="small"
                  style="margin-left: 4px;"
                  :title="t('delete')"
                  data-testid="wf-manage-delete-btn"
                  @click="confirmDelete(m)"
                />
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <!-- Pagination -->
      <div v-if="totalPages > 1" class="wf-pager">
        <span class="wf-muted">
          {{ (currentPage - 1) * PAGE_SIZE + 1 }} - {{ Math.min(currentPage * PAGE_SIZE, filteredModels.length) }} / {{ filteredModels.length }}
        </span>
        <div class="wf-pager-btns">
          <Button
            type="button"
            icon="pi pi-angle-left"
            severity="secondary"
            outlined
            size="small"
            :disabled="currentPage <= 1"
            @click="currentPage--"
          />
          <span class="wf-pager-num">{{ currentPage }} / {{ totalPages }}</span>
          <Button
            type="button"
            icon="pi pi-angle-right"
            severity="secondary"
            outlined
            size="small"
            :disabled="currentPage >= totalPages"
            @click="currentPage++"
          />
        </div>
      </div>
    </div>

    <BuiltInTemplatesDialog
      v-model:visible="builtinDialogOpen"
      @loaded="onBuiltInLoaded"
    />

    <WorkflowApiGuideDialog
      v-model:visible="apiGuideOpen"
      :model-id="apiGuideModel?.id || ''"
      :model-name="apiGuideModel?.name || ''"
    />
  </div>
</template>

<style scoped>
.wf-manage-view {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.wf-manage-head {
  display: flex;
  align-items: center;
  justify-content: flex-start;
  gap: 16px;
  flex-wrap: wrap;
}

.wf-manage-title {
  margin: 0;
  font-size: 1.2rem;
}

.wf-manage-title :deep(small) {
  color: var(--fbv-text-muted);
  font-weight: 400;
  margin-left: 6px;
}

.wf-manage-actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.wf-manage-filters {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border);
}

.wf-manage-count {
  font-size: 0.84rem;
  color: var(--fbv-text-muted);
  white-space: nowrap;
}

.wf-state-box {
  text-align: center;
  padding: 32px;
  color: var(--fbv-text-muted);
}

.wf-manage-table-card {
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border);
  border-radius: 10px;
  overflow: hidden;
}

.wf-table-scroll {
  overflow-x: auto;
}

.wf-manage-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.9rem;
}

.wf-manage-table th,
.wf-manage-table td {
  padding: 10px 12px;
  border-bottom: 1px solid var(--fbv-border);
  text-align: left;
  vertical-align: middle;
}

.wf-manage-table th {
  background: var(--fbv-surface-alt);
  font-weight: 600;
}

.wf-name-cell {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.wf-name-link {
  cursor: pointer;
  color: var(--p-primary-color);
}

.wf-name-link:hover {
  text-decoration: underline;
}

.wf-acl-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.wf-muted {
  color: var(--fbv-text-muted);
  font-size: 0.85rem;
}

.wf-pager {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 12px;
  background: var(--fbv-surface-alt);
}

.wf-pager-btns {
  display: flex;
  align-items: center;
  gap: 8px;
}

.wf-pager-num {
  font-size: 0.85rem;
  font-weight: 600;
}
</style>

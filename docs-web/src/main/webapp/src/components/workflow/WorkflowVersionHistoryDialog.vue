<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import Dialog from 'primevue/dialog'
import Button from 'primevue/button'
import Tag from 'primevue/tag'
import Paginator from 'primevue/paginator'
import ProgressSpinner from 'primevue/progressspinner'
import {
  exportWorkflowVersionJsonUrl,
  getWorkflowVersion,
  listWorkflowVersions,
  type WorkflowVersionDetail,
  type WorkflowVersionSummary,
} from '@/api/workflow'
import { formatDateTime } from '@/utils/format'

const props = defineProps<{
  visible: boolean
  modelId: string
  modelName?: string
}>()

const emit = defineEmits<{
  (e: 'update:visible', value: boolean): void
}>()

const { t } = useI18n()

const dialogVisible = computed({
  get: () => props.visible,
  set: (v: boolean) => emit('update:visible', v),
})

const pageSize = 10
const offset = ref(0)
const total = ref(0)
const currentVersion = ref(1)
const versions = ref<WorkflowVersionSummary[]>([])
const loadingList = ref(false)

const selectedVersionNum = ref<number | null>(null)
const detail = ref<WorkflowVersionDetail | null>(null)
const loadingDetail = ref(false)

watch(
  () => props.visible,
  async (open) => {
    if (!open || !props.modelId) return
    offset.value = 0
    selectedVersionNum.value = null
    detail.value = null
    await fetchPage(0)
  },
)

async function fetchPage(nextOffset: number) {
  loadingList.value = true
  try {
    const res = await listWorkflowVersions(props.modelId, nextOffset, pageSize)
    currentVersion.value = res.current_version
    total.value = res.total
    offset.value = res.offset
    versions.value = res.versions || []
    if (versions.value.length > 0 && selectedVersionNum.value === null) {
      await selectVersion(versions.value[0].version)
    }
  } finally {
    loadingList.value = false
  }
}

async function onPage(event: { first: number }) {
  await fetchPage(event.first)
}

async function selectVersion(versionNum: number) {
  selectedVersionNum.value = versionNum
  loadingDetail.value = true
  try {
    detail.value = await getWorkflowVersion(props.modelId, versionNum)
  } finally {
    loadingDetail.value = false
  }
}

function targetSummary(step: any): string {
  const tg = step?.target
  if (!tg) return '-'
  if (typeof tg === 'string') return tg
  return `${tg.type || ''}${tg.name ? `: ${tg.name}` : ''}`
}
</script>

<template>
  <Dialog
    v-model:visible="dialogVisible"
    modal
    :style="{ width: '920px', maxWidth: '96vw' }"
    :header="`${t('workflow.version_history_title')}${modelName ? ` — ${modelName}` : ''}`"
  >
    <div v-if="loadingList && versions.length === 0" class="vh-empty">
      <ProgressSpinner style="width: 34px; height: 34px;" />
    </div>

    <div v-else-if="versions.length === 0 && total === 0" class="vh-empty">
      <i class="pi pi-history" style="font-size: 2rem; opacity: 0.45;" />
      <p>{{ t('workflow.version_history_empty') }}</p>
      <small>{{ t('workflow.version_history_current_label', { version: currentVersion }) }}</small>
    </div>

    <div v-else class="vh-layout">
      <!-- Left: Paginated version list -->
      <div class="vh-list-pane">
        <div class="vh-current-hint">
          <Tag severity="success" :value="`v${currentVersion} (${t('workflow.version_history_current')})`" />
          <span class="vh-total">{{ total }}</span>
        </div>

        <div class="vh-list">
          <button
            v-for="v in versions"
            :key="v.id"
            type="button"
            class="vh-item"
            :class="{ active: selectedVersionNum === v.version }"
            @click="selectVersion(v.version)"
          >
            <div class="vh-item-head">
              <strong>v{{ v.version }}</strong>
            </div>
            <div class="vh-item-name">{{ v.name }}</div>
            <div class="vh-item-meta">
              <span v-if="v.saved_at">{{ formatDateTime(v.saved_at) }}</span>
              <span v-if="v.saved_by">{{ v.saved_by }}</span>
            </div>
          </button>
        </div>

        <Paginator
          v-if="total > pageSize"
          :first="offset"
          :rows="pageSize"
          :total-records="total"
          template="PrevPageLink PageLinks NextPageLink"
          @page="onPage"
        />
      </div>

      <!-- Right: Read-only snapshot detail -->
      <div class="vh-detail-pane">
        <div v-if="loadingDetail" class="vh-empty">
          <ProgressSpinner style="width: 30px; height: 30px;" />
        </div>

        <template v-else-if="detail">
          <div class="vh-detail-header">
            <div>
              <h3 class="vh-detail-title">
                v{{ detail.version }} — {{ detail.name }}
              </h3>
              <div class="vh-detail-sub">
                <Tag
                  v-if="detail.schema_version"
                  severity="info"
                  :value="`Schema ${detail.schema_version}`"
                />
                <Tag v-if="detail.category" severity="secondary" :value="detail.category" />
                <span v-if="detail.saved_at">{{ formatDateTime(detail.saved_at) }}</span>
                <span v-if="detail.saved_by">{{ detail.saved_by }}</span>
              </div>
            </div>
            <a
              :href="exportWorkflowVersionJsonUrl(modelId, detail.version)"
              target="_blank"
              rel="noopener"
              style="text-decoration: none;"
            >
              <Button
                type="button"
                size="small"
                icon="pi pi-download"
                :label="t('workflow.version_history_export')"
                outlined
              />
            </a>
          </div>

          <div v-if="detail.header || detail.footer" class="vh-section">
            <div v-if="detail.header">
              <strong>{{ t('workflow.docx_ph_header') }}:</strong>
              <span>{{ detail.header }}</span>
            </div>
            <div v-if="detail.footer">
              <strong>{{ t('workflow.docx_ph_footer') }}:</strong>
              <span>{{ detail.footer }}</span>
            </div>
          </div>

          <div class="vh-section">
            <h4>{{ t('workflow.version_history_fields') }} ({{ detail.form_fields.length }})</h4>
            <table v-if="detail.form_fields.length > 0" class="vh-table">
              <thead>
                <tr>
                  <th>Key</th>
                  <th>Label</th>
                  <th>Type</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="f in detail.form_fields" :key="f.key">
                  <td><code>{{ f.key }}</code></td>
                  <td>{{ f.label }}</td>
                  <td><Tag severity="info" :value="f.type" /></td>
                </tr>
              </tbody>
            </table>
            <small v-else class="vh-muted">-</small>
          </div>

          <div class="vh-section">
            <h4>{{ t('workflow.version_history_steps') }} ({{ detail.steps.length }})</h4>
            <table v-if="detail.steps.length > 0" class="vh-table">
              <thead>
                <tr>
                  <th>#</th>
                  <th>Name</th>
                  <th>Type</th>
                  <th>Target</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="(s, idx) in detail.steps" :key="idx">
                  <td>{{ idx + 1 }}</td>
                  <td>{{ s.name }}</td>
                  <td><Tag severity="secondary" :value="s.type" /></td>
                  <td>{{ targetSummary(s) }}</td>
                </tr>
              </tbody>
            </table>
            <small v-else class="vh-muted">-</small>
          </div>
        </template>
      </div>
    </div>

    <template #footer>
      <Button
        type="button"
        severity="secondary"
        outlined
        :label="t('close')"
        @click="dialogVisible = false"
      />
    </template>
  </Dialog>
</template>

<style scoped>
.vh-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 40px 16px;
  gap: 8px;
  color: var(--p-text-muted-color);
  text-align: center;
}

.vh-layout {
  display: grid;
  grid-template-columns: 280px minmax(0, 1fr);
  gap: 16px;
  min-height: 400px;
}

@media (max-width: 720px) {
  .vh-layout {
    grid-template-columns: 1fr;
  }
}

.vh-list-pane {
  display: flex;
  flex-direction: column;
  gap: 10px;
  border-right: 1px solid var(--fbv-border-color);
  padding-right: 14px;
}

.vh-current-hint {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.vh-total {
  font-size: 0.8rem;
  color: var(--p-text-muted-color);
}

.vh-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-height: 420px;
  overflow-y: auto;
}

.vh-item {
  text-align: left;
  border: 1px solid var(--fbv-border-color);
  border-radius: 8px;
  background: transparent;
  padding: 8px 10px;
  cursor: pointer;
  color: inherit;
  transition: background-color 0.15s, border-color 0.15s;
}

.vh-item:hover {
  background: var(--p-surface-100);
}

:global(html.dark-mode) .vh-item:hover {
  background: var(--p-surface-800);
}

.vh-item.active {
  border-color: #10b981;
  background: rgba(16, 185, 129, 0.08);
}

.vh-item-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.vh-item-name {
  font-size: 0.88rem;
  margin-top: 2px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.vh-item-meta {
  font-size: 0.75rem;
  color: var(--p-text-muted-color);
  margin-top: 3px;
  display: flex;
  flex-direction: column;
  gap: 1px;
}

.vh-detail-pane {
  min-width: 0;
  max-height: 520px;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.vh-detail-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 12px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--fbv-border-color);
}

.vh-detail-title {
  margin: 0;
  font-size: 1.05rem;
}

.vh-detail-sub {
  margin-top: 6px;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  font-size: 0.82rem;
  color: var(--p-text-muted-color);
}

.vh-section h4 {
  margin: 0 0 6px;
  font-size: 0.92rem;
}

.vh-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.84rem;
}

.vh-table th,
.vh-table td {
  border: 1px solid var(--fbv-border-color);
  padding: 6px 8px;
  text-align: left;
}

.vh-table th {
  background: var(--p-surface-100);
}

:global(html.dark-mode) .vh-table th {
  background: var(--p-surface-800);
}

.vh-muted {
  color: var(--p-text-muted-color);
}
</style>

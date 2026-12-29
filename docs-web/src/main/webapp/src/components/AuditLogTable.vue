<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import { useI18n } from 'vue-i18n'
import Select from 'primevue/select'
import Button from 'primevue/button'
import Tag from 'primevue/tag'
import ProgressSpinner from 'primevue/progressspinner'
import { listAuditLogs, type AuditLogItem } from '@/api/auditlog'
import { useDirectoryStore } from '@/stores/directory'
import { formatDateTime } from '@/utils/format'

const props = withDefaults(
  defineProps<{
    documentId?: string
    pageSize?: number
  }>(),
  {
    documentId: undefined,
    pageSize: 20,
  },
)

const { t, te } = useI18n()
const directoryStore = useDirectoryStore()

const logs = ref<AuditLogItem[]>([])
const total = ref(0)
const page = ref(1)
const loading = ref(false)
const entityClass = ref('ALL')
const actionType = ref('ALL')

const entityClassOptions = computed(() => [
  { value: 'ALL', label: t('directive.auditlog.filter_class_all') },
  { value: 'WORKFLOW', label: t('directive.auditlog.Route') },
  { value: 'Document', label: t('directive.auditlog.Document') },
  { value: 'File', label: t('directive.auditlog.File') },
  { value: 'Comment', label: t('directive.auditlog.Comment') },
  { value: 'Tag', label: t('directive.auditlog.Tag') },
  { value: 'User', label: t('directive.auditlog.User') },
  { value: 'Group', label: t('directive.auditlog.Group') },
  { value: 'SystemAnnouncement', label: t('directive.auditlog.SystemAnnouncement') },
])

const actionTypeOptions = computed(() => [
  { value: 'ALL', label: t('directive.auditlog.filter_all') },
  { value: 'CREATE', label: t('directive.auditlog.log_created') },
  { value: 'UPDATE', label: t('directive.auditlog.log_updated') },
  { value: 'DELETE', label: t('directive.auditlog.log_deleted') },
  { value: 'DOWNLOAD', label: t('directive.auditlog.log_download') },
  { value: 'RESTORE', label: t('directive.auditlog.log_restored') },
])

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / props.pageSize)))
const pageStart = computed(() => (logs.value.length === 0 ? 0 : (page.value - 1) * props.pageSize + 1))
const pageEnd = computed(() => Math.min((page.value - 1) * props.pageSize + logs.value.length, total.value))

async function load(targetPage = 1) {
  page.value = targetPage
  loading.value = true
  try {
    const res = await listAuditLogs({
      document: props.documentId,
      limit: props.pageSize,
      offset: (page.value - 1) * props.pageSize,
      type: actionType.value && actionType.value !== 'ALL' ? actionType.value : undefined,
      entity_class: entityClass.value && entityClass.value !== 'ALL' ? entityClass.value : undefined,
    })
    logs.value = res.logs
    total.value = res.total
  } finally {
    loading.value = false
  }
}

function onFilterChange() {
  void load(1)
}

function typeSeverity(type: string): 'success' | 'info' | 'danger' | 'secondary' {
  if (type === 'DELETE') return 'danger'
  if (type === 'CREATE' || type === 'RESTORE') return 'success'
  if (type === 'UPDATE' || type === 'DOWNLOAD') return 'info'
  return 'secondary'
}

function classLabel(cls: string): string {
  const k = `directive.auditlog.${cls}`
  return te(k) ? t(k) : cls
}

function actionLabel(type: string): string {
  const map: Record<string, string> = {
    CREATE: 'directive.auditlog.log_created',
    UPDATE: 'directive.auditlog.log_updated',
    DELETE: 'directive.auditlog.log_deleted',
    DOWNLOAD: 'directive.auditlog.log_download',
    RESTORE: 'directive.auditlog.log_restored',
  }
  const k = map[type]
  return k && te(k) ? t(k) : type
}

const UUID_PREFIX_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/i
const DELEGATE_PREFIX_RE = /^\[Delegate:\s*([^\]]+)\]\s*/

function extractDelegateTag(message?: string): string {
  if (!message) return ''
  const m = message.match(DELEGATE_PREFIX_RE)
  return m && m[1] ? m[1].trim() : ''
}

function stripDelegatePrefix(message?: string): string {
  if (!message) return ''
  return message.replace(DELEGATE_PREFIX_RE, '').trim()
}

function formatTagAuditMessage(message?: string): string {
  const clean = stripDelegatePrefix(message)
  if (clean === 'personal') return t('tag.personal_space.name')
  return clean
}

function parseFileDocId(message?: string): string {
  const clean = stripDelegatePrefix(message)
  if (!clean || clean.length < 36) return ''
  const head = clean.substring(0, 36)
  return UUID_PREFIX_RE.test(head) ? head : ''
}

function parseFileName(message?: string): string {
  const clean = stripDelegatePrefix(message)
  if (!clean) return t('open')
  if (clean.length >= 36 && UUID_PREFIX_RE.test(clean.substring(0, 36))) {
    return clean.substring(36).trim() || t('open')
  }
  return clean || t('open')
}

watch(() => props.documentId, () => {
  void load(1)
})

onMounted(() => {
  void directoryStore.ensureLoaded()
  void load(1)
})

defineExpose({ reload: () => load(1) })
</script>

<template>
  <div class="audit-log-wrap" data-testid="audit-log-table">
    <div class="audit-toolbar">
      <div class="audit-filters">
        <Select
          v-model="entityClass"
          :options="entityClassOptions"
          option-label="label"
          option-value="value"
          size="small"
          style="min-width: 155px;"
          data-testid="audit-filter-class"
          @change="onFilterChange"
        />
        <Select
          v-model="actionType"
          :options="actionTypeOptions"
          option-label="label"
          option-value="value"
          size="small"
          style="min-width: 155px;"
          data-testid="audit-filter-type"
          @change="onFilterChange"
        />
      </div>

      <div class="audit-pager">
        <ProgressSpinner v-if="loading" style="width: 18px; height: 18px;" stroke-width="6" />
        <span v-if="total > 0" class="audit-count">{{ pageStart }}–{{ pageEnd }} / {{ total }}</span>
        <div v-if="totalPages > 1" style="display: inline-flex; align-items: center; gap: 4px;">
          <Button
            icon="pi pi-chevron-left"
            size="small"
            severity="secondary"
            outlined
            :disabled="loading || page <= 1"
            @click="load(page - 1)"
          />
          <span class="audit-count">{{ page }} / {{ totalPages }}</span>
          <Button
            icon="pi pi-chevron-right"
            size="small"
            severity="secondary"
            outlined
            :disabled="loading || page >= totalPages"
            @click="load(page + 1)"
          />
        </div>
      </div>
    </div>

    <div class="audit-table-scroll">
      <table class="audit-table">
        <tbody>
          <tr v-for="log in logs" :key="log.id">
            <td class="col-date">{{ formatDateTime(log.create_date) }}</td>
            <td class="col-user">
              <span
                class="user-chip"
                v-tooltip.top="directoryStore.getUserTooltip(log.username)"
              >
                <i class="pi pi-user" />
                {{ directoryStore.formatUserDisplay(log.username) }}
              </span>
            </td>
            <td class="col-detail">
              <Tag :value="`${classLabel(log.class)} ${actionLabel(log.type)}`" :severity="typeSeverity(log.type)" style="margin-right: 6px;" />
              <Tag
                v-if="extractDelegateTag(log.message)"
                icon="pi pi-user-edit"
                :value="extractDelegateTag(log.message)"
                severity="secondary"
                style="margin-right: 8px; font-size: 0.74rem;"
                data-testid="audit-delegate-badge"
              />

              <RouterLink v-if="log.class === 'Document'" :to="`/document/view/${log.target}`" class="audit-link">
                {{ stripDelegatePrefix(log.message) || log.target }}
              </RouterLink>
              <RouterLink
                v-else-if="log.class === 'File' && parseFileDocId(log.message)"
                :to="`/document/view/${parseFileDocId(log.message)}`"
                class="audit-link"
              >
                {{ parseFileName(log.message) }}
              </RouterLink>
              <RouterLink v-else-if="log.class === 'Comment' && stripDelegatePrefix(log.message)" :to="`/document/view/${stripDelegatePrefix(log.message)}`" class="audit-link">
                {{ t('see') }}
              </RouterLink>
              <RouterLink v-else-if="log.class === 'Route' && stripDelegatePrefix(log.message)" :to="`/document/view/${stripDelegatePrefix(log.message)}/workflow`" class="audit-link">
                {{ t('open') }}
              </RouterLink>
              <RouterLink v-else-if="log.class === 'RouteModel'" :to="`/workflow/manage`" class="audit-link">
                {{ stripDelegatePrefix(log.message) || log.target }}
              </RouterLink>
              <RouterLink v-else-if="log.class === 'Tag'" to="/tagadmin" class="audit-link">
                {{ formatTagAuditMessage(log.message) || log.target }}
              </RouterLink>
              <span v-else>{{ stripDelegatePrefix(log.message) || log.target }}</span>
            </td>
          </tr>
          <tr v-if="!loading && logs.length === 0">
            <td colspan="3" style="text-align: center; padding: 18px; color: var(--fbv-text-muted);">
              {{ t('directive.auditlog.empty') }}
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </div>
</template>

<style scoped>
.audit-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 10px;
}

.audit-filters,
.audit-pager {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.audit-count {
  font-size: 0.85rem;
  color: var(--fbv-text-muted);
}

.audit-table-scroll {
  overflow-x: auto;
}

.audit-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.9rem;
}

.audit-table tr {
  border-bottom: 1px solid var(--fbv-border);
}

.audit-table td {
  padding: 8px 6px;
  vertical-align: middle;
}

.col-date {
  width: 165px;
  color: var(--fbv-text-muted);
  white-space: nowrap;
  font-size: 0.85rem;
}

.col-user {
  width: 170px;
  white-space: nowrap;
}

.user-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-weight: 500;
}

.audit-link {
  color: var(--p-primary-color);
  text-decoration: none;
  font-weight: 500;
  overflow-wrap: anywhere;
  word-break: break-word;
}

.audit-link:hover {
  text-decoration: underline;
}

@media (max-width: 640px) {
  .audit-filters {
    width: 100%;
  }

  .audit-filters :deep(.p-select) {
    min-width: 0 !important;
    flex: 1 1 130px;
  }

  .audit-table-scroll {
    overflow-x: visible;
  }

  .audit-table,
  .audit-table tbody {
    display: block;
    width: 100%;
  }

  .audit-table tr {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 4px 10px;
    padding: 9px 4px;
  }

  .audit-table td {
    padding: 0;
  }

  .col-date,
  .col-user {
    width: auto;
    font-size: 0.8rem;
  }

  .col-detail {
    flex: 1 1 100%;
    width: 100%;
    min-width: 0;
    line-height: 1.45;
    overflow-wrap: anywhere;
    word-break: break-word;
  }
}
</style>

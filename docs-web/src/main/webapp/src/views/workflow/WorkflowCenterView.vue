<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { RouterView, useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import Button from 'primevue/button'
import InputText from 'primevue/inputtext'
import Select from 'primevue/select'
import Checkbox from 'primevue/checkbox'
import Badge from 'primevue/badge'
import Tag from 'primevue/tag'
import Message from 'primevue/message'
import {
  buildRouteExportPdfUrl,
  getNotifiedUnreadCount,
  listNotifiedRoutes,
  listRouteModels,
  listRoutes,
  listWebhookDeliveries,
  markAllNotifiedRead,
  retryWebhookDelivery,
  type NotifiedRouteItem,
  type RouteListItem,
  type RouteModelItem,
  type WebhookDeliveryItem,
} from '@/api/workflow'
import { extractApiError } from '@/api/client'
import { formatDateTime } from '@/utils/format'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import { useDirectoryStore } from '@/stores/directory'
import { useWorkspaceStore } from '@/stores/workspace'
import WorkflowQuickStartDialog from '@/components/workflow/WorkflowQuickStartDialog.vue'
import WorkflowDetailDialog from '@/components/workflow/WorkflowDetailDialog.vue'
import WorkflowMaintainDialog from '@/components/workflow/WorkflowMaintainDialog.vue'

const ALL_SENTINEL = '__ALL__'
const UNCAT_SENTINEL = '__uncategorized__'

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const appStore = useAppStore()
const authStore = useAuthStore()
const directory = useDirectoryStore()
const workspaceStore = useWorkspaceStore()

type ScopeTab = 'pending' | 'notified' | 'initiated' | 'reviewed' | 'all' | 'webhooks'

const scope = ref<ScopeTab>('pending')

// Notified tab state
const notifiedItems = ref<NotifiedRouteItem[]>([])
const notifiedTotal = ref(0)
const notifiedUnreadTotal = ref(0)
const notifiedFilter = ref<'all' | 'unread' | 'read'>('all')
const notifiedLoading = ref(false)
const markingAllRead = ref(false)
const dateFrom = ref('')
const dateTo = ref('')
const keyword = ref('')
const selectedCategory = ref(ALL_SENTINEL)
const unassignedOnly = ref(false)
const delegationFilter = ref<'all' | 'self' | 'delegated'>('all')
const selfTotal = ref(0)
const delegatedTotal = ref(0)

const items = ref<RouteListItem[]>([])
const total = ref(0)
const offset = ref(0)
const limit = ref(50)
const jumpInput = ref('')
const loading = ref(false)
const errorMsg = ref('')

const allModels = ref<RouteModelItem[]>([])

// Dialogs
const quickStartOpen = ref(false)
const detailOpen = ref(false)
const detailRouteId = ref('')
const detailFallbackTitle = ref('')
const maintainOpen = ref(false)
const maintainRouteId = ref('')

// Webhook Deliveries Tab
const webhookFilters = reactive({
  status: ALL_SENTINEL,
  event: ALL_SENTINEL,
  category: ALL_SENTINEL,
  routeModelId: ALL_SENTINEL,
  q: '',
  grouped: true,
})
const webhookDeliveries = ref<WebhookDeliveryItem[]>([])
const webhookTotal = ref(0)
const webhookOffset = ref(0)
const webhookLimit = ref(20)
const webhookLoading = ref(false)

const isManageTab = computed(() => String(route.name || '').startsWith('workflow-manage'))
const canManage = computed(() => authStore.canManageWorkflows)

const categoryOptions = computed(() => {
  const cats = Array.from(
    new Set(allModels.value.map((m) => (m.category || '').trim()).filter(Boolean)),
  ).sort()
  return [
    { value: ALL_SENTINEL, label: t('workflow_picker.all_categories') },
    ...cats.map((c) => ({ value: c, label: c })),
    { value: UNCAT_SENTINEL, label: t('workflow_picker.uncategorized') },
  ]
})

const webhookCategoryOptions = computed(() => {
  const cats = Array.from(
    new Set(allModels.value.map((m) => (m.category || '').trim()).filter(Boolean)),
  ).sort()
  return [
    { value: ALL_SENTINEL, label: t('workflow_picker.all_categories') },
    ...cats.map((c) => ({ value: c, label: c })),
  ]
})

const webhookModelOptions = computed(() => [
  { value: ALL_SENTINEL, label: t('webhook.filter_all_workflows') },
  ...allModels.value.map((m) => ({ value: m.id, label: m.name })),
])

const webhookStatusOptions = computed(() => [
  { value: ALL_SENTINEL, label: t('webhook.filter_all_status') },
  { value: 'FAILED', label: t('webhook.status.FAILED') },
  { value: 'PENDING', label: t('webhook.status.PENDING') },
  { value: 'SUCCESS', label: t('webhook.status.SUCCESS') },
])

const webhookEventOptions = computed(() => [
  { value: ALL_SENTINEL, label: t('webhook.filter_all_events') },
  { value: 'ROUTE_COMPLETED', label: t('webhook.event.ROUTE_COMPLETED') },
  { value: 'ROUTE_REJECTED', label: t('webhook.event.ROUTE_REJECTED') },
  { value: 'ROUTE_CANCELLED', label: t('webhook.event.ROUTE_CANCELLED') },
  { value: 'STEP_PROGRESS', label: t('webhook.event.STEP_PROGRESS') },
  { value: 'WEBHOOK_TEST', label: t('webhook.event.WEBHOOK_TEST') },
])

const pageSizeOptions = computed(() =>
  [20, 50, 100, 200].map((sz) => ({
    value: sz,
    label: `${sz} / ${t('workflow_center.per_page')}`,
  })),
)

const webhookPageSizeOptions = computed(() =>
  [20, 50, 100].map((sz) => ({
    value: sz,
    label: `${sz} / ${t('workflow_center.per_page')}`,
  })),
)

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / limit.value)))
const currentPage = computed(() => Math.min(totalPages.value, Math.floor(offset.value / limit.value) + 1))

const pagerPages = computed<Array<number | '...'>>(() => {
  const tp = totalPages.value
  const cp = currentPage.value
  if (tp <= 7) return Array.from({ length: tp }, (_, i) => i + 1)
  const pages: Array<number | '...'> = [1]
  const start = Math.max(2, cp - 2)
  const end = Math.min(tp - 1, cp + 2)
  if (start > 2) pages.push('...')
  for (let i = start; i <= end; i++) pages.push(i)
  if (end < tp - 1) pages.push('...')
  pages.push(tp)
  return pages
})

const webhookCurrentPage = computed(() => Math.floor(webhookOffset.value / webhookLimit.value) + 1)
const webhookTotalPages = computed(() => Math.max(1, Math.ceil(webhookTotal.value / webhookLimit.value)))

function statusSeverity(status?: string): 'success' | 'danger' | 'secondary' | 'warn' {
  if (status === 'COMPLETED' || status === 'APPROVED' || status === 'VALIDATED') return 'success'
  if (status === 'REJECTED') return 'danger'
  if (status === 'CANCELLED' || status === 'SKIPPED') return 'secondary'
  return 'warn'
}

function canMaintainRoute(it: RouteListItem): boolean {
  return Boolean(
    appStore.info?.file_swap === true
      && authStore.isDirectAdmin
      && it.status
      && it.status !== 'PENDING',
  )
}

async function selectScope(nextScope: ScopeTab) {
  const wasManage = isManageTab.value
  scope.value = nextScope
  delegationFilter.value = 'all'
  offset.value = 0
  if (wasManage) {
    await router.push({ name: 'workflow' })
  }
  if (nextScope === 'webhooks') {
    webhookOffset.value = 0
    await loadWebhookDeliveries()
  } else if (nextScope === 'notified') {
    await loadNotified()
  } else {
    await loadList()
  }
}

async function refreshNotifiedUnread() {
  try {
    notifiedUnreadTotal.value = await getNotifiedUnreadCount()
  } catch {
    notifiedUnreadTotal.value = 0
  }
}

async function loadNotified() {
  notifiedLoading.value = true
  try {
    const res = await listNotifiedRoutes(notifiedFilter.value, 0, 50)
    notifiedItems.value = res.routes || []
    notifiedTotal.value = res.total || 0
    notifiedUnreadTotal.value = res.unread_total || 0
  } finally {
    notifiedLoading.value = false
  }
}

async function handleMarkAllRead() {
  if (markingAllRead.value) return
  markingAllRead.value = true
  try {
    await markAllNotifiedRead()
    await loadNotified()
  } finally {
    markingAllRead.value = false
  }
}

function openNotifiedDetail(it: NotifiedRouteItem) {
  detailRouteId.value = it.route_id
  detailFallbackTitle.value = it.document_title || it.route_name
  detailOpen.value = true
}

async function onDetailUpdated() {
  await refreshNotifiedUnread()
  if (scope.value === 'notified') {
    await loadNotified()
  } else {
    await loadList()
  }
}

function openManageTab() {
  void router.push({ name: 'workflow-manage' })
}

async function loadList() {
  if (scope.value === 'webhooks' || scope.value === 'notified') return
  errorMsg.value = ''
  if (dateFrom.value && dateTo.value && dateFrom.value > dateTo.value) {
    errorMsg.value = t('workflow_center.invalid_date_range')
    return
  }
  loading.value = true
  try {
    const resp = await listRoutes({
      scope: scope.value,
      offset: offset.value,
      limit: limit.value,
      dateFrom: dateFrom.value || undefined,
      dateTo: dateTo.value || undefined,
      q: keyword.value.trim() || undefined,
      category: selectedCategory.value === ALL_SENTINEL ? undefined : selectedCategory.value,
      unassignedOnly: scope.value === 'all' && unassignedOnly.value,
      delegationFilter: scope.value === 'pending' ? delegationFilter.value : undefined,
    })
    items.value = resp.items
    total.value = resp.total
    selfTotal.value = resp.self_total ?? 0
    delegatedTotal.value = resp.delegated_total ?? 0
    if (scope.value === 'pending') {
      void workspaceStore.refreshWorkflowBadge()
    }
  } catch (err) {
    errorMsg.value = extractApiError(err).message || t('workflow_center.load_error')
  } finally {
    loading.value = false
  }
}

function searchList() {
  offset.value = 0
  void loadList()
}

function setDelegationFilter(next: 'all' | 'self' | 'delegated') {
  if (delegationFilter.value === next) return
  delegationFilter.value = next
  offset.value = 0
  void loadList()
}

function clearFilters() {
  dateFrom.value = ''
  dateTo.value = ''
  keyword.value = ''
  selectedCategory.value = ALL_SENTINEL
  unassignedOnly.value = false
  delegationFilter.value = 'all'
  offset.value = 0
  void loadList()
}

function goToPage(p: number) {
  const clamped = Math.max(1, Math.min(totalPages.value, p))
  const nextOffset = (clamped - 1) * limit.value
  if (nextOffset === offset.value) return
  offset.value = nextOffset
  void loadList()
}

function jumpToPage() {
  const parsed = Number.parseInt(jumpInput.value, 10)
  if (Number.isNaN(parsed)) return
  goToPage(parsed)
  jumpInput.value = ''
}

function onPageSizeChange() {
  offset.value = 0
  void loadList()
}

function onRowClick(it: RouteListItem) {
  if (scope.value === 'pending') {
    openDocument(it)
  } else {
    openDetail(it)
  }
}

function openDocument(it: RouteListItem) {
  if (!it.document_id) return
  void router.push({
    name: 'workflow-document-view-tab',
    params: { id: it.document_id, tab: 'workflow' },
    query: it.step_id ? { stepId: it.step_id } : undefined,
  })
}

function openDetail(it: RouteListItem, ev?: Event) {
  ev?.stopPropagation()
  detailRouteId.value = it.route_id
  detailFallbackTitle.value = it.document_title
  detailOpen.value = true
}

function openMaintain(it: RouteListItem, ev?: Event) {
  ev?.stopPropagation()
  maintainRouteId.value = it.route_id
  maintainOpen.value = true
}

function exportPdf(it: RouteListItem, ev?: Event) {
  ev?.stopPropagation()
  if (!it.document_id) return
  window.open(buildRouteExportPdfUrl(it.document_id, it.route_id), '_blank', 'noopener')
}

// Webhooks tab
async function loadWebhookDeliveries() {
  webhookLoading.value = true
  try {
    const resp = await listWebhookDeliveries({
      status: webhookFilters.status === ALL_SENTINEL ? undefined : webhookFilters.status,
      event: webhookFilters.event === ALL_SENTINEL ? undefined : webhookFilters.event,
      category: webhookFilters.category === ALL_SENTINEL ? undefined : webhookFilters.category,
      routeModelId:
        webhookFilters.routeModelId === ALL_SENTINEL ? undefined : webhookFilters.routeModelId,
      q: webhookFilters.q.trim() || undefined,
      grouped: webhookFilters.grouped,
      offset: webhookOffset.value,
      limit: webhookLimit.value,
    })
    webhookDeliveries.value = resp.deliveries
    webhookTotal.value = resp.total
  } catch {
    webhookDeliveries.value = []
    webhookTotal.value = 0
  } finally {
    webhookLoading.value = false
  }
}

function searchWebhooks() {
  webhookOffset.value = 0
  void loadWebhookDeliveries()
}

function clearWebhookFilters() {
  const keepGrouped = webhookFilters.grouped
  webhookFilters.status = ALL_SENTINEL
  webhookFilters.event = ALL_SENTINEL
  webhookFilters.category = ALL_SENTINEL
  webhookFilters.routeModelId = ALL_SENTINEL
  webhookFilters.q = ''
  webhookFilters.grouped = keepGrouped
  webhookOffset.value = 0
  void loadWebhookDeliveries()
}

function setWebhookGrouped(grouped: boolean) {
  if (webhookFilters.grouped === grouped) return
  webhookFilters.grouped = grouped
  webhookOffset.value = 0
  void loadWebhookDeliveries()
}

async function handleRetryWebhook(row: WebhookDeliveryItem, parentGroup?: WebhookDeliveryItem) {
  if (row._retrying) return
  const targetId =
    !parentGroup && webhookFilters.grouped && row.retry_target_id ? row.retry_target_id : row.id
  row._retrying = true
  try {
    const resp = await retryWebhookDelivery(targetId)
    const syncRow = (r: WebhookDeliveryItem) => {
      if (resp.status) r.status = resp.status
      if (resp.http_status !== undefined) r.http_status = resp.http_status
      if (resp.attempt_count !== undefined) r.attempt_count = resp.attempt_count
      r.last_error = resp.last_error || ''
      if (resp.last_attempt_date !== undefined) r.last_attempt_date = resp.last_attempt_date
    }
    if (parentGroup?.events) {
      syncRow(row)
      parentGroup.failed_count = parentGroup.events.filter((e) => e.status === 'FAILED').length
      if (parentGroup.id === row.id) syncRow(parentGroup)
    } else if (webhookFilters.grouped && row.events) {
      for (const ev of row.events) {
        if (ev.id === targetId) syncRow(ev)
      }
      row.failed_count = row.events.filter((e) => e.status === 'FAILED').length
      if (row.id === targetId) syncRow(row)
    } else {
      syncRow(row)
    }
  } finally {
    row._retrying = false
  }
}

function formatPayload(raw?: string): string {
  if (!raw) return ''
  try {
    return JSON.stringify(JSON.parse(raw), null, 2)
  } catch {
    return raw
  }
}

watch(
  () => route.name,
  (name) => {
    if (name === 'workflow' && scope.value !== 'webhooks') {
      void loadList()
    }
  },
)

onMounted(async () => {
  await Promise.all([
    appStore.refresh(),
    directory.ensureLoaded(),
    workspaceStore.refreshWorkflowBadge(),
    refreshNotifiedUnread(),
    listRouteModels({ sort_column: 1, asc: true })
      .then((m) => {
        allModels.value = m
      })
      .catch(() => {}),
  ])

  if (
    canManage.value
    && workspaceStore.pendingWorkflowCount === 0
    && workspaceStore.unassignedWorkflowCount > 0
  ) {
    scope.value = 'all'
    unassignedOnly.value = true
  }

  if (!isManageTab.value) {
    await loadList()
  }
})
</script>

<template>
  <div class="wf-center" data-testid="workflow-center-view">
    <div class="wf-center-header">
      <h2 class="wf-center-title">
        <i class="pi pi-sitemap" style="color: var(--p-primary-color);" />
        {{ t('workflow_center.title') }}
      </h2>
      <Button
        type="button"
        :label="t('workflow_center.btn_quick_start')"
        icon="pi pi-plus"
        size="small"
        data-testid="wf-quick-start-btn"
        @click="quickStartOpen = true"
      />
    </div>

    <!-- 6-Tab Navigation -->
    <div class="wf-tabs" role="tablist">
      <button
        type="button"
        class="wf-tab"
        :class="{ active: !isManageTab && scope === 'pending' }"
        data-testid="wf-tab-pending"
        @click="selectScope('pending')"
      >
        <i class="pi pi-inbox" />
        <span>{{ t('workflow_center.tab_pending') }}</span>
        <Badge
          v-if="workspaceStore.pendingWorkflowCount > 0"
          :value="workspaceStore.pendingWorkflowCount"
          severity="danger"
        />
      </button>

      <button
        type="button"
        class="wf-tab"
        :class="{ active: !isManageTab && scope === 'notified' }"
        data-testid="wf-tab-notified"
        @click="selectScope('notified')"
      >
        <i class="pi pi-bell" />
        <span>{{ t('workflow_center.tab_notified') }}</span>
        <Badge
          v-if="notifiedUnreadTotal > 0"
          :value="notifiedUnreadTotal"
          severity="info"
          data-testid="wf-notified-badge"
        />
      </button>

      <button
        type="button"
        class="wf-tab"
        :class="{ active: !isManageTab && scope === 'initiated' }"
        data-testid="wf-tab-initiated"
        @click="selectScope('initiated')"
      >
        <i class="pi pi-send" />
        <span>{{ t('workflow_center.tab_initiated') }}</span>
      </button>

      <button
        type="button"
        class="wf-tab"
        :class="{ active: !isManageTab && scope === 'reviewed' }"
        data-testid="wf-tab-reviewed"
        @click="selectScope('reviewed')"
      >
        <i class="pi pi-check-circle" />
        <span>{{ t('workflow_center.tab_reviewed') }}</span>
      </button>

      <button
        v-if="canManage"
        type="button"
        class="wf-tab"
        :class="{ active: !isManageTab && scope === 'all' }"
        data-testid="wf-tab-all"
        @click="selectScope('all')"
      >
        <i class="pi pi-shield" />
        <span>{{ t('workflow_center.tab_all') }}</span>
        <Badge
          v-if="workspaceStore.unassignedWorkflowCount > 0"
          :value="workspaceStore.unassignedWorkflowCount"
          severity="warn"
        />
      </button>

      <button
        v-if="canManage"
        type="button"
        class="wf-tab"
        :class="{ active: isManageTab }"
        data-testid="wf-tab-manage"
        @click="openManageTab"
      >
        <i class="pi pi-cog" />
        <span>{{ t('workflow_center.tab_manage') }}</span>
      </button>

      <button
        v-if="canManage"
        type="button"
        class="wf-tab"
        :class="{ active: !isManageTab && scope === 'webhooks' }"
        data-testid="wf-tab-webhooks"
        @click="selectScope('webhooks')"
      >
        <i class="pi pi-wifi" />
        <span>{{ t('workflow_center.tab_webhooks') }}</span>
      </button>
    </div>

    <!-- Tab 5: Workflow Manage / Designer Child Routes -->
    <div v-if="isManageTab">
      <RouterView />
    </div>

    <!-- Tab: Notified (Informational NOTIFY steps) -->
    <div v-else-if="scope === 'notified'" class="wf-tab-panel" data-testid="wf-notified-panel">
      <div class="wf-filter-bar" style="justify-content: space-between;">
        <div style="display: flex; gap: 6px;">
          <Button
            type="button"
            size="small"
            :outlined="notifiedFilter !== 'all'"
            :label="t('workflow_center.notified_filter_all')"
            @click="notifiedFilter = 'all'; loadNotified()"
          />
          <Button
            type="button"
            size="small"
            :outlined="notifiedFilter !== 'unread'"
            :label="t('workflow_center.notified_filter_unread')"
            @click="notifiedFilter = 'unread'; loadNotified()"
          />
          <Button
            type="button"
            size="small"
            :outlined="notifiedFilter !== 'read'"
            :label="t('workflow_center.notified_filter_read')"
            @click="notifiedFilter = 'read'; loadNotified()"
          />
        </div>
        <Button
          v-if="notifiedUnreadTotal > 0"
          type="button"
          size="small"
          severity="secondary"
          outlined
          icon="pi pi-check-square"
          :loading="markingAllRead"
          :label="t('workflow_center.notified_mark_all_read')"
          data-testid="wf-notified-mark-all-btn"
          @click="handleMarkAllRead"
        />
      </div>

      <div v-if="notifiedLoading" class="wf-empty">{{ t('loading') }}</div>
      <div v-else-if="notifiedItems.length === 0" class="wf-empty">
        {{ t('workflow_center.notified_empty') }}
      </div>
      <div v-else class="wf-table-scroll">
        <table class="wf-table">
          <thead>
            <tr>
              <th>{{ t('workflow_center.col_status') }}</th>
              <th>{{ t('workflow_center.col_document') }}</th>
              <th>{{ t('workflow_center.col_workflow') }}</th>
              <th>{{ t('workflow_center.col_initiator') }}</th>
              <th>{{ t('workflow_center.col_date') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="it in notifiedItems"
              :key="it.route_id"
              :class="{ 'wf-notified-unread-row': it.is_unread }"
              style="cursor: pointer;"
              @click="openNotifiedDetail(it)"
            >
              <td>
                <Tag
                  :severity="it.is_unread ? 'info' : 'secondary'"
                  :value="it.is_unread ? t('workflow_flow.unread') : t('workflow_flow.read')"
                />
              </td>
              <td><strong>{{ it.document_title }}</strong></td>
              <td>{{ it.route_name }}</td>
              <td>{{ directory.formatUserDisplay(it.creator_username, it.creator_name) }}</td>
              <td>{{ it.last_notified_at ? formatDateTime(it.last_notified_at) : '-' }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <!-- Tab 6: Webhook Deliveries Monitor -->
    <div v-else-if="scope === 'webhooks'" class="wf-tab-panel" data-testid="wf-webhooks-panel">
      <form class="wf-filter-bar" @submit.prevent="searchWebhooks">
        <Select
          v-model="webhookFilters.status"
          :options="webhookStatusOptions"
          option-label="label"
          option-value="value"
          size="small"
          @change="searchWebhooks"
        />
        <Select
          v-model="webhookFilters.event"
          :options="webhookEventOptions"
          option-label="label"
          option-value="value"
          size="small"
          @change="searchWebhooks"
        />
        <Select
          v-if="webhookCategoryOptions.length > 1"
          v-model="webhookFilters.category"
          :options="webhookCategoryOptions"
          option-label="label"
          option-value="value"
          size="small"
          @change="searchWebhooks"
        />
        <Select
          v-if="allModels.length > 0"
          v-model="webhookFilters.routeModelId"
          :options="webhookModelOptions"
          option-label="label"
          option-value="value"
          filter
          size="small"
          style="min-width: 170px;"
          @change="searchWebhooks"
        />
        <InputText
          v-model="webhookFilters.q"
          :placeholder="t('webhook.filter_keyword_placeholder')"
          size="small"
          style="flex: 1; min-width: 260px;"
        />
        <Button type="submit" :label="t('workflow_center.search')" icon="pi pi-search" size="small" />
        <Button
          type="button"
          :label="t('workflow_center.clear')"
          severity="secondary"
          outlined
          size="small"
          @click="clearWebhookFilters"
        />
        <div class="wf-btn-pair">
          <Button
            type="button"
            :label="t('webhook.view_grouped')"
            icon="pi pi-clone"
            size="small"
            :severity="webhookFilters.grouped ? 'info' : 'secondary'"
            :outlined="!webhookFilters.grouped"
            @click="setWebhookGrouped(true)"
          />
          <Button
            type="button"
            :label="t('webhook.view_flat')"
            icon="pi pi-list"
            size="small"
            :severity="!webhookFilters.grouped ? 'info' : 'secondary'"
            :outlined="webhookFilters.grouped"
            @click="setWebhookGrouped(false)"
          />
        </div>
      </form>

      <div v-if="webhookLoading" class="wf-state-box">
        <i class="pi pi-spin pi-spinner" /> {{ t('loading') }}
      </div>

      <Message v-else-if="webhookDeliveries.length === 0" severity="info" :closable="false">
        {{ t('webhook.empty') }}
      </Message>

      <div v-else class="wf-table-card">
        <div class="wf-table-scroll">
          <table class="wf-table">
            <thead>
              <tr>
                <th style="width: 145px;">{{ t('webhook.col_time') }}</th>
                <th>{{ t('webhook.col_workflow') }}</th>
                <th>{{ t('webhook.col_document') }}</th>
                <th style="width: 120px;">{{ t('webhook.col_initiator') }}</th>
                <th style="width: 155px;">{{ t('webhook.col_event') }}</th>
                <th style="width: 140px;">{{ t('webhook.col_status') }}</th>
                <th style="width: 65px; text-align: center;">{{ t('webhook.col_attempts') }}</th>
                <th>{{ t('webhook.col_target') }}</th>
                <th style="width: 170px; text-align: right;">{{ t('webhook.col_actions') }}</th>
              </tr>
            </thead>
            <tbody>
              <template v-for="d in webhookDeliveries" :key="d.group_key || d.id">
                <tr>
                  <td class="wf-muted-sm">{{ formatDateTime(d.create_date) }}</td>
                  <td>
                    <strong>{{ d.route_model_name || d.route_model_id }}</strong>
                    <div v-if="d.route_category" class="wf-muted-sm">{{ d.route_category }}</div>
                  </td>
                  <td>
                    <a
                      v-if="d.document_id"
                      :href="`#/workflow/document/${d.document_id}/workflow`"
                      target="_blank"
                      rel="noopener"
                    >
                      {{ d.document_title || d.document_id }}
                    </a>
                    <span v-else class="wf-muted-sm">—</span>
                    <div v-if="d.external_ref" style="margin-top: 2px;">
                      <Tag :value="`Ref: ${d.external_ref}`" severity="secondary" />
                    </div>
                  </td>
                  <td class="wf-muted-sm">
                    <span v-if="d.creator_username">
                      {{ directory.formatUserDisplay(d.creator_username, d.creator_name) }}
                    </span>
                    <span v-else>—</span>
                  </td>
                  <td>
                    <Tag :value="t(`webhook.event.${d.event}`)" severity="info" />
                    <Badge
                      v-if="webhookFilters.grouped && (d.event_count || 0) > 1"
                      :value="d.event_count"
                      severity="secondary"
                      style="margin-left: 4px;"
                    />
                  </td>
                  <td>
                    <Tag
                      :value="t(`webhook.status.${d.status}`)"
                      :severity="d.status === 'SUCCESS' ? 'success' : d.status === 'FAILED' ? 'danger' : 'warn'"
                    />
                    <span v-if="d.http_status" class="wf-muted-sm"> ({{ d.http_status }})</span>
                    <div v-if="webhookFilters.grouped && (d.failed_count || 0) > 0" style="margin-top: 2px;">
                      <Tag :value="`${d.failed_count} ${t('webhook.status.FAILED')}`" severity="danger" />
                    </div>
                  </td>
                  <td style="text-align: center;">{{ d.attempt_count ?? 0 }}</td>
                  <td class="wf-target-url-cell">
                    <code>{{ d.target_url }}</code>
                    <div v-if="d.last_error" class="wf-err-sm">{{ d.last_error }}</div>
                  </td>
                  <td style="text-align: right; white-space: nowrap;">
                    <Button
                      type="button"
                      :label="
                        webhookFilters.grouped && d.events && d.events.length > 1
                          ? t('webhook.btn_history')
                          : t('webhook.btn_payload')
                      "
                      :icon="
                        webhookFilters.grouped && d.events && d.events.length > 1
                          ? d._expanded
                            ? 'pi pi-chevron-up'
                            : 'pi pi-chevron-down'
                          : 'pi pi-code'
                      "
                      severity="secondary"
                      outlined
                      size="small"
                      @click="d._expanded = !d._expanded"
                    />
                    <Button
                      type="button"
                      :label="t('webhook.btn_retry')"
                      icon="pi pi-refresh"
                      severity="warn"
                      outlined
                      size="small"
                      style="margin-left: 4px;"
                      :loading="Boolean(d._retrying)"
                      @click="handleRetryWebhook(d)"
                    />
                  </td>
                </tr>
                <tr v-if="d._expanded" class="wf-expand-row">
                  <td colspan="9">
                    <div v-if="webhookFilters.grouped && d.events && d.events.length > 1">
                      <table class="wf-sub-table">
                        <thead>
                          <tr>
                            <th>{{ t('webhook.col_time') }}</th>
                            <th>{{ t('webhook.col_event') }}</th>
                            <th>{{ t('webhook.col_status') }}</th>
                            <th>{{ t('webhook.col_attempts') }}</th>
                            <th>{{ t('webhook.col_target') }}</th>
                            <th style="text-align: right;">{{ t('webhook.col_actions') }}</th>
                          </tr>
                        </thead>
                        <tbody>
                          <template v-for="ev in d.events" :key="ev.id">
                            <tr>
                              <td class="wf-muted-sm">{{ formatDateTime(ev.create_date) }}</td>
                              <td><Tag :value="t(`webhook.event.${ev.event}`)" severity="info" /></td>
                              <td>
                                <Tag
                                  :value="t(`webhook.status.${ev.status}`)"
                                  :severity="ev.status === 'SUCCESS' ? 'success' : ev.status === 'FAILED' ? 'danger' : 'warn'"
                                />
                                <span v-if="ev.http_status" class="wf-muted-sm"> ({{ ev.http_status }})</span>
                              </td>
                              <td>{{ ev.attempt_count ?? 0 }}</td>
                              <td class="wf-target-url-cell">
                                <code>{{ ev.target_url }}</code>
                                <div v-if="ev.last_error" class="wf-err-sm">{{ ev.last_error }}</div>
                              </td>
                              <td style="text-align: right; white-space: nowrap;">
                                <Button
                                  type="button"
                                  :label="t('webhook.btn_payload')"
                                  icon="pi pi-code"
                                  severity="secondary"
                                  outlined
                                  size="small"
                                  @click="ev._showPayload = !ev._showPayload"
                                />
                                <Button
                                  type="button"
                                  :label="t('webhook.btn_retry')"
                                  icon="pi pi-refresh"
                                  severity="warn"
                                  outlined
                                  size="small"
                                  style="margin-left: 4px;"
                                  :loading="Boolean(ev._retrying)"
                                  @click="handleRetryWebhook(ev, d)"
                                />
                              </td>
                            </tr>
                            <tr v-if="ev._showPayload">
                              <td colspan="6">
                                <pre class="wf-payload-pre">{{ formatPayload(ev.payload) }}</pre>
                              </td>
                            </tr>
                          </template>
                        </tbody>
                      </table>
                    </div>
                    <pre v-else class="wf-payload-pre">{{ formatPayload(d.payload) }}</pre>
                  </td>
                </tr>
              </template>
            </tbody>
          </table>
        </div>

        <div class="wf-pager-bar">
          <div class="wf-pager-left">
            <span class="wf-muted-sm">
              {{ webhookOffset + 1 }} - {{ webhookOffset + webhookDeliveries.length }} / {{ webhookTotal }}
            </span>
            <Select
              v-model="webhookLimit"
              :options="webhookPageSizeOptions"
              option-label="label"
              option-value="value"
              size="small"
              @change="searchWebhooks"
            />
          </div>
          <div v-if="webhookTotal > webhookLimit" class="wf-pager-right">
            <Button
              type="button"
              icon="pi pi-angle-left"
              severity="secondary"
              outlined
              size="small"
              :disabled="webhookOffset <= 0"
              @click="
                webhookOffset = Math.max(0, webhookOffset - webhookLimit);
                loadWebhookDeliveries();
              "
            />
            <span class="wf-muted-sm">{{ webhookCurrentPage }} / {{ webhookTotalPages }}</span>
            <Button
              type="button"
              icon="pi pi-angle-right"
              severity="secondary"
              outlined
              size="small"
              :disabled="webhookOffset + webhookLimit >= webhookTotal"
              @click="
                webhookOffset += webhookLimit;
                loadWebhookDeliveries();
              "
            />
          </div>
        </div>
      </div>
    </div>

    <!-- Tabs 1-4: Pending / Initiated / Reviewed / All -->
    <div v-else class="wf-tab-panel" data-testid="wf-routes-panel">
      <form class="wf-filter-bar" @submit.prevent="searchList">
        <div class="wf-date-group">
          <label>{{ t('workflow_center.date_from') }}</label>
          <input v-model="dateFrom" type="date" class="wf-native-date" />
        </div>
        <div class="wf-date-group">
          <label>{{ t('workflow_center.date_to') }}</label>
          <input v-model="dateTo" type="date" class="wf-native-date" />
        </div>
        <Select
          v-if="allModels.length > 0"
          v-model="selectedCategory"
          :options="categoryOptions"
          option-label="label"
          option-value="value"
          size="small"
          style="min-width: 155px;"
          @change="searchList"
        />
        <InputText
          v-model="keyword"
          :placeholder="t('workflow_center.keyword_placeholder')"
          size="small"
          style="min-width: 210px;"
          data-testid="wf-keyword-input"
        />
        <label v-if="scope === 'all'" class="wf-unassigned-check">
          <Checkbox v-model="unassignedOnly" binary @change="searchList" />
          <i class="pi pi-exclamation-triangle" style="color: #dc2626;" />
          <span>{{ t('workflow_center.filter_unassigned_only') }}</span>
        </label>
        <Button type="submit" :label="t('workflow_center.search')" icon="pi pi-search" size="small" />
        <Button
          type="button"
          :label="t('workflow_center.clear')"
          severity="secondary"
          outlined
          size="small"
          @click="clearFilters"
        />
        <span class="wf-muted-sm">{{ t('workflow_center.date_hint') }}</span>
      </form>

      <div
        v-if="scope === 'pending' && (delegatedTotal > 0 || delegationFilter !== 'all')"
        class="wf-delegation-filter-bar"
        data-testid="wf-delegation-filter-bar"
      >
        <Button
          type="button"
          size="small"
          :outlined="delegationFilter !== 'all'"
          :label="`${t('workflow_center.filter_delegation_all')} (${selfTotal + delegatedTotal})`"
          data-testid="wf-del-filter-all"
          @click="setDelegationFilter('all')"
        />
        <Button
          type="button"
          size="small"
          :outlined="delegationFilter !== 'self'"
          :label="`${t('workflow_center.filter_delegation_self')} (${selfTotal})`"
          data-testid="wf-del-filter-self"
          @click="setDelegationFilter('self')"
        />
        <Button
          type="button"
          size="small"
          severity="info"
          :outlined="delegationFilter !== 'delegated'"
          icon="pi pi-user-edit"
          :label="`${t('workflow_center.filter_delegation_delegated')} (${delegatedTotal})`"
          data-testid="wf-del-filter-delegated"
          @click="setDelegationFilter('delegated')"
        />
      </div>

      <Message v-if="errorMsg" severity="error" :closable="false">
        {{ errorMsg }}
      </Message>

      <div v-if="loading" class="wf-state-box">
        <i class="pi pi-spin pi-spinner" /> {{ t('loading') }}
      </div>

      <Message v-else-if="items.length === 0" severity="info" :closable="false">
        {{ t('workflow_center.empty') }}
      </Message>

      <div v-else class="wf-table-card">
        <!-- Top Pagination -->
        <div class="wf-pager-bar">
          <div class="wf-pager-left">
            <span class="wf-muted-sm">{{ offset + 1 }} - {{ offset + items.length }} / {{ total }}</span>
            <Select
              v-model="limit"
              :options="pageSizeOptions"
              option-label="label"
              option-value="value"
              size="small"
              @change="onPageSizeChange"
            />
          </div>
          <div v-if="totalPages > 1" class="wf-pager-right">
            <Button type="button" label="«" severity="secondary" outlined size="small" :disabled="currentPage <= 1" @click="goToPage(1)" />
            <Button type="button" label="‹" severity="secondary" outlined size="small" :disabled="currentPage <= 1" @click="goToPage(currentPage - 1)" />
            <Button
              v-for="(p, idx) in pagerPages"
              :key="idx"
              type="button"
              :label="String(p)"
              size="small"
              :severity="p === currentPage ? 'primary' : 'secondary'"
              :outlined="p !== currentPage"
              :disabled="p === '...'"
              @click="typeof p === 'number' && goToPage(p)"
            />
            <Button type="button" label="›" severity="secondary" outlined size="small" :disabled="currentPage >= totalPages" @click="goToPage(currentPage + 1)" />
            <Button type="button" label="»" severity="secondary" outlined size="small" :disabled="currentPage >= totalPages" @click="goToPage(totalPages)" />
            <InputText
              v-model="jumpInput"
              type="number"
              :min="1"
              :max="totalPages"
              :placeholder="t('workflow_center.jump_page')"
              size="small"
              style="width: 82px;"
              @keydown.enter.prevent="jumpToPage"
            />
            <Button type="button" :label="t('workflow_center.go')" severity="secondary" outlined size="small" @click="jumpToPage" />
          </div>
        </div>

        <div class="wf-table-scroll">
          <table class="wf-table wf-table-hover">
            <thead>
              <tr>
                <th style="width: 145px;">{{ t('workflow_center.col_date') }}</th>
                <th>{{ t('workflow_center.col_workflow') }}</th>
                <th>{{ t('workflow_center.col_document') }}</th>
                <th>{{ t('workflow_center.col_step') }}</th>
                <th style="width: 120px;">{{ t('workflow_center.col_initiator') }}</th>
                <th style="width: 105px;">{{ t('workflow_center.col_status') }}</th>
                <th style="width: 220px;">{{ t('workflow_center.col_actions') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="it in items"
                :key="`${it.route_id}:${it.step_id || ''}`"
                style="cursor: pointer;"
                data-testid="wf-list-row"
                @click="onRowClick(it)"
              >
                <td class="wf-muted-sm">{{ formatDateTime(it.action_date) }}</td>
                <td>
                  <Tag v-if="it.route_category" :value="it.route_category" severity="secondary" style="margin-right: 4px;" />
                  <span>{{ it.route_name }}</span>
                  <Tag v-if="it.route_version" :value="`v${it.route_version}`" severity="info" style="margin-left: 4px;" />
                </td>
                <td>
                  <div style="display: flex; align-items: center; gap: 6px; flex-wrap: wrap;">
                    <strong>{{ it.document_title }}</strong>
                    <Tag
                      v-if="it.is_delegated"
                      severity="info"
                      icon="pi pi-user-edit"
                      :value="t('delegation.workflow_badge', { principal: it.delegated_for_name || directory.formatUserDisplay(it.delegated_for_username) })"
                      data-testid="wf-row-delegated-badge"
                    />
                  </div>
                  <div v-if="it.summary_fields && it.summary_fields.length > 0" class="wf-summary-row">
                    <span
                      v-for="(sf, sIdx) in it.summary_fields"
                      :key="sIdx"
                      class="wf-summary-chip"
                      :title="`${sf.label}: ${sf.value}`"
                    >
                      <span class="wf-summary-label">{{ sf.label }}:</span> {{ sf.value }}
                    </span>
                  </div>
                </td>
                <td>
                  <span v-if="it.status === 'PENDING' && it.step_name && it.current_step_unassigned" class="wf-unassigned-pill">
                    <i class="pi pi-exclamation-triangle" />
                    <strong>{{ it.step_name }}</strong>
                    <span>({{ t('workflow_center.unassigned_badge') }})</span>
                  </span>
                  <span v-else-if="it.status === 'PENDING' && it.step_name" class="wf-current-step-pill">
                    <i class="pi pi-play-circle" />
                    <strong>{{ it.step_name }}</strong>
                    <span v-if="it.current_step_target">({{ it.current_step_target }})</span>
                  </span>
                  <Tag
                    v-if="it.status === 'PENDING' && !it.current_step_unassigned && it.has_unassigned_step"
                    severity="danger"
                    icon="pi pi-exclamation-triangle"
                    :value="t('workflow_center.has_unassigned_badge')"
                    style="margin-left: 4px;"
                  />
                  <span v-if="it.status !== 'PENDING' || !it.step_name" class="wf-muted-sm">-</span>
                </td>
                <td>{{ it.creator_name || it.creator_username || '-' }}</td>
                <td>
                  <Tag
                    :value="t(`workflow_center.status_${it.status.toLowerCase()}`)"
                    :severity="statusSeverity(it.status)"
                  />
                </td>
                <td style="white-space: nowrap;" @click.stop>
                  <Button
                    v-if="scope === 'pending'"
                    type="button"
                    :label="t('workflow_center.btn_review')"
                    icon="pi pi-check-square"
                    size="small"
                    data-testid="wf-row-review-btn"
                    @click="openDocument(it)"
                  />
                  <Button
                    v-if="scope === 'all' && it.status === 'PENDING'"
                    type="button"
                    :label="t('workflow_center.btn_proxy_review')"
                    icon="pi pi-shield"
                    severity="warn"
                    size="small"
                    v-tooltip.top="t('workflow_center.btn_proxy_review_tooltip')"
                    @click="openDocument(it)"
                  />
                  <Button
                    v-if="scope !== 'pending'"
                    type="button"
                    :label="t('workflow_center.btn_details')"
                    icon="pi pi-list"
                    severity="info"
                    outlined
                    size="small"
                    style="margin-left: 4px;"
                    data-testid="wf-row-details-btn"
                    @click="openDetail(it, $event)"
                  />
                  <Button
                    v-if="canMaintainRoute(it)"
                    type="button"
                    :label="t('edit')"
                    icon="pi pi-pencil"
                    severity="secondary"
                    outlined
                    size="small"
                    style="margin-left: 4px;"
                    @click="openMaintain(it, $event)"
                  />
                  <Button
                    type="button"
                    label="PDF"
                    icon="pi pi-file-pdf"
                    severity="secondary"
                    outlined
                    size="small"
                    style="margin-left: 4px;"
                    :title="t('workflow_center.btn_export_pdf')"
                    @click="exportPdf(it, $event)"
                  />
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <!-- Bottom Pagination -->
        <div class="wf-pager-bar">
          <div class="wf-pager-left">
            <span class="wf-muted-sm">{{ offset + 1 }} - {{ offset + items.length }} / {{ total }}</span>
            <Select
              v-model="limit"
              :options="pageSizeOptions"
              option-label="label"
              option-value="value"
              size="small"
              @change="onPageSizeChange"
            />
          </div>
          <div v-if="totalPages > 1" class="wf-pager-right">
            <Button type="button" label="«" severity="secondary" outlined size="small" :disabled="currentPage <= 1" @click="goToPage(1)" />
            <Button type="button" label="‹" severity="secondary" outlined size="small" :disabled="currentPage <= 1" @click="goToPage(currentPage - 1)" />
            <Button
              v-for="(p, idx) in pagerPages"
              :key="`b-${idx}`"
              type="button"
              :label="String(p)"
              size="small"
              :severity="p === currentPage ? 'primary' : 'secondary'"
              :outlined="p !== currentPage"
              :disabled="p === '...'"
              @click="typeof p === 'number' && goToPage(p)"
            />
            <Button type="button" label="›" severity="secondary" outlined size="small" :disabled="currentPage >= totalPages" @click="goToPage(currentPage + 1)" />
            <Button type="button" label="»" severity="secondary" outlined size="small" :disabled="currentPage >= totalPages" @click="goToPage(totalPages)" />
          </div>
        </div>
      </div>
    </div>

    <WorkflowQuickStartDialog
      v-model:visible="quickStartOpen"
      @started="loadList"
    />

    <WorkflowDetailDialog
      v-model:visible="detailOpen"
      :route-id="detailRouteId"
      :fallback-title="detailFallbackTitle"
      @updated="onDetailUpdated"
    />

    <WorkflowMaintainDialog
      v-model:visible="maintainOpen"
      :route-id="maintainRouteId"
      @saved="loadList"
    />
  </div>
</template>

<style scoped>
.wf-center {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.wf-center-header {
  display: flex;
  align-items: center;
  justify-content: flex-start;
  gap: 16px;
  flex-wrap: wrap;
}

.wf-center-title {
  margin: 0;
  font-size: 1.4rem;
  display: flex;
  align-items: center;
  gap: 8px;
}

.wf-tabs {
  display: flex;
  gap: 4px;
  border-bottom: 1px solid var(--fbv-border);
  overflow-x: auto;
}

@media (max-width: 960px) {
  .wf-tabs {
    flex-wrap: wrap;
    overflow-x: visible;
    row-gap: 2px;
  }

  .wf-tab {
    padding: 7px 10px;
    font-size: 0.86rem;
  }
}

.wf-tab {
  border: 0;
  background: transparent;
  color: var(--fbv-text-muted);
  padding: 9px 14px;
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-weight: 500;
  font-size: 0.92rem;
  border-bottom: 2px solid transparent;
  white-space: nowrap;
  font-family: inherit;
}

.wf-tab:hover {
  color: var(--fbv-text);
}

.wf-tab.active {
  color: var(--p-primary-color);
  border-bottom-color: var(--p-primary-color);
  font-weight: 600;
}

.wf-tab-panel {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.wf-filter-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border);
}

.wf-date-group {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 0.84rem;
}

.wf-native-date {
  padding: 5px 8px;
  border-radius: 6px;
  border: 1px solid var(--fbv-border);
  background: var(--fbv-surface);
  color: var(--fbv-text);
  font-family: inherit;
  font-size: 0.84rem;
}

.wf-unassigned-check {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 0.86rem;
  cursor: pointer;
}

.wf-btn-pair {
  display: inline-flex;
  gap: 4px;
}

.wf-delegation-filter-bar {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.wf-state-box {
  text-align: center;
  padding: 36px;
  color: var(--fbv-text-muted);
}

.wf-table-card {
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border);
  border-radius: 10px;
  overflow: hidden;
}

.wf-table-scroll {
  overflow-x: auto;
}

.wf-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.88rem;
}

.wf-table th,
.wf-table td {
  padding: 10px;
  border-bottom: 1px solid var(--fbv-border);
  text-align: left;
  vertical-align: middle;
}

.wf-table th {
  background: var(--fbv-surface-alt);
  font-weight: 600;
  white-space: nowrap;
}

.wf-table-hover tbody tr:hover {
  background: var(--fbv-surface-alt);
}

.wf-pager-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  padding: 8px 12px;
  background: var(--fbv-surface-alt);
  border-bottom: 1px solid var(--fbv-border);
}

.wf-pager-bar:last-child {
  border-bottom: 0;
  border-top: 1px solid var(--fbv-border);
}

.wf-pager-left,
.wf-pager-right {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.wf-muted-sm {
  font-size: 0.82rem;
  color: var(--fbv-text-muted);
}

.wf-err-sm {
  font-size: 0.78rem;
  color: #dc2626;
  margin-top: 2px;
}

.wf-target-url-cell {
  max-width: 240px;
  word-break: break-all;
  font-size: 0.8rem;
}

.wf-expand-row {
  background: var(--fbv-surface-alt);
}

.wf-sub-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.82rem;
}

.wf-sub-table th,
.wf-sub-table td {
  padding: 6px 8px;
  border: 1px solid var(--fbv-border);
}

.wf-payload-pre {
  margin: 0;
  padding: 10px;
  border-radius: 6px;
  background: #0f172a;
  color: #e2e8f0;
  font-size: 0.76rem;
  max-height: 260px;
  overflow: auto;
}
</style>

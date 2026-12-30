<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { useToast } from 'primevue/usetoast'
import { useConfirm } from 'primevue/useconfirm'
import Button from 'primevue/button'
import Checkbox from 'primevue/checkbox'
import Chip from 'primevue/chip'
import Dialog from 'primevue/dialog'
import InputText from 'primevue/inputtext'
import Message from 'primevue/message'
import MultiSelect from 'primevue/multiselect'
import RadioButton from 'primevue/radiobutton'
import Select from 'primevue/select'
import Tag from 'primevue/tag'
import ToggleSwitch from 'primevue/toggleswitch'
import UserTargetPicker, { type SelectedTarget } from '@/components/UserTargetPicker.vue'
import {
  adminBatchDelegations,
  batchCreateDelegations,
  deleteDelegation,
  listAllDelegationsForAdmin,
  listDelegationRouteModels,
  listMyDelegations,
  updateDelegation,
  type DelegationRouteModelRef,
  type DelegationScope,
  type DelegationStatus,
  type UserDelegationItem,
} from '@/api/delegation'
import { listUsers, type UserListItem } from '@/api/user'
import { listGroups, type GroupItem } from '@/api/group'
import { setUserDelegationSelfManageMode } from '@/api/settings'
import { extractApiError } from '@/api/client'
import { formatDateTime } from '@/utils/format'
import {
  buildOrgHierarchyIndex,
  getUserOrgLabel,
  userMatchesOrgFilter,
} from '@/utils/orgTree'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import { useDirectoryStore } from '@/stores/directory'
import { useWorkspaceStore } from '@/stores/workspace'

const PAGE_SIZE = 20

const { t } = useI18n()
const router = useRouter()
const toast = useToast()
const confirm = useConfirm()
const appStore = useAppStore()
const authStore = useAuthStore()
const directory = useDirectoryStore()
const workspaceStore = useWorkspaceStore()

const loading = ref(false)
const saving = ref(false)
const switching = ref(false)
const batchBusy = ref(false)
const selfManageSaving = ref(false)
const selfManageEnabled = ref(false)
const maxDelegates = ref(10)

// Standard user / Impersonated user state
const outgoing = ref<UserDelegationItem[]>([])
const incoming = ref<UserDelegationItem[]>([])

// Admin global overview state
const adminAll = ref<UserDelegationItem[]>([])
const adminExpiredCount = ref(0)
const adminSearch = ref('')
const adminStatusFilter = ref<'ALL' | DelegationStatus>('ALL')
const adminOrgFilter = ref('ALL')
const adminPage = ref(1)
const selectedIds = ref<string[]>([])

// Shared org & user index for department filtering & display
const allUsers = ref<UserListItem[]>([])
const allGroups = ref<GroupItem[]>([])
const availableRouteModels = ref<DelegationRouteModelRef[]>([])

// Create / Edit Dialog state
const dialogVisible = ref(false)
const editingItem = ref<UserDelegationItem | null>(null)
const dialogPrincipal = ref<SelectedTarget | null>(null)
const dialogPrincipalOrgFilter = ref('ALL')
const dialogDelegateOrgFilter = ref('ALL')
const pickedDelegate = ref<SelectedTarget | null>(null)
const selectedDelegates = ref<SelectedTarget[]>([])
const form = reactive({
  enabled: true,
  scope: 'ALL' as DelegationScope,
  route_model_ids: [] as string[],
  start_local: '',
  end_local: '',
  note: '',
})

const groupedRouteModelOptions = computed(() => {
  const groups = new Map<string, DelegationRouteModelRef[]>()
  for (const m of availableRouteModels.value) {
    const cat = (m.category || '').trim() || t('workflow_picker.uncategorized')
    const arr = groups.get(cat) || []
    arr.push(m)
    groups.set(cat, arr)
  }
  return Array.from(groups.entries())
    .sort((a, b) => a[0].localeCompare(b[0]))
    .map(([label, items]) => ({ label, items }))
})

const editingHasDeletedModels = computed(() =>
  Boolean(
    editingItem.value?.scope === 'WORKFLOW'
    && (editingItem.value.route_models || []).some((rm) => rm.deleted),
  ),
)

const isAdminOverviewMode = computed(
  () => authStore.isAdmin && !authStore.isImpersonating && !authStore.isDelegating,
)

// Allow Admin Impersonating that user, or standard user when global self-manage toggle is enabled;
// strictly read-only while acting as a delegate (anti-chain).
const canEditOutgoing = computed(
  () => !authStore.isAdmin && !authStore.isDelegating && (authStore.isImpersonating || selfManageEnabled.value),
)

const userMapByUsername = computed(() => {
  const m = new Map<string, UserListItem>()
  for (const u of allUsers.value) {
    m.set(u.username, u)
  }
  return m
})

const orgIndex = computed(() =>
  buildOrgHierarchyIndex(allGroups.value, (name, map) =>
    directory.formatGroupDisplay(name, map),
  ),
)

const orgFilterOptions = computed(() => [
  { value: 'ALL', label: t('delegation.org_filter_all') },
  ...orgIndex.value.orgFilterOptions.map((o) => ({ value: o.id, label: o.label })),
])

const statusFilterOptions = computed(() => [
  { value: 'ALL', label: t('delegation.status_filter_all') },
  { value: 'ACTIVE', label: t('delegation.status_active') },
  { value: 'SCHEDULED', label: t('delegation.status_scheduled') },
  { value: 'DISABLED', label: t('delegation.status_disabled') },
  { value: 'EXPIRED', label: t('delegation.status_expired') },
])

function getOrgLabelForUsername(username: string): string {
  const u = userMapByUsername.value.get(username)
  if (!u) return ''
  return getUserOrgLabel(u, orgIndex.value)
}

// Effective principal username in Add Dialog
const activeDialogPrincipalUsername = computed(() => {
  if (isAdminOverviewMode.value) {
    return dialogPrincipal.value?.name || ''
  }
  return authStore.user.username || ''
})

// Existing delegate usernames for the currently targeted principal
const existingDelegatesForPrincipal = computed(() => {
  const pUser = activeDialogPrincipalUsername.value
  const list = isAdminOverviewMode.value
    ? adminAll.value.filter((d) => d.principal_username === pUser)
    : outgoing.value
  return list.map((d) => d.delegate_username)
})

const remainingSlotsForPrincipal = computed(() => {
  if (isAdminOverviewMode.value && !activeDialogPrincipalUsername.value) {
    return maxDelegates.value
  }
  const used = existingDelegatesForPrincipal.value.length + selectedDelegates.value.length
  return Math.max(0, maxDelegates.value - used)
})

const principalExcludeUsernames = computed(() => ['admin', 'guest'])

const delegateExcludeUsernames = computed(() => {
  const set = new Set<string>(['admin', 'guest'])
  if (activeDialogPrincipalUsername.value) {
    set.add(activeDialogPrincipalUsername.value)
  }
  for (const uname of existingDelegatesForPrincipal.value) {
    set.add(uname)
  }
  for (const picked of selectedDelegates.value) {
    set.add(picked.name)
  }
  return Array.from(set)
})

// Admin filtered + paginated list
const filteredAdminList = computed(() => {
  const q = adminSearch.value.trim().toLowerCase()
  const statusF = adminStatusFilter.value
  const orgF = adminOrgFilter.value
  return adminAll.value.filter((item) => {
    if (statusF !== 'ALL' && item.status !== statusF) return false
    if (orgF !== 'ALL') {
      const pu = userMapByUsername.value.get(item.principal_username)
      const du = userMapByUsername.value.get(item.delegate_username)
      const pMatch = pu ? userMatchesOrgFilter(pu, orgF, orgIndex.value) : false
      const dMatch = du ? userMatchesOrgFilter(du, orgF, orgIndex.value) : false
      if (!pMatch && !dMatch) return false
    }
    if (q) {
      const pOrg = getOrgLabelForUsername(item.principal_username)
      const dOrg = getOrgLabelForUsername(item.delegate_username)
      const hay = [
        item.principal_username,
        item.principal_name,
        pOrg,
        item.delegate_username,
        item.delegate_name,
        dOrg,
        item.scope || 'ALL',
        ...(item.route_models || []).map((rm) => rm.name),
        item.note || '',
      ]
        .join(' ')
        .toLowerCase()
      if (!hay.includes(q)) return false
    }
    return true
  })
})

const adminTotalPages = computed(() =>
  Math.max(1, Math.ceil(filteredAdminList.value.length / PAGE_SIZE)),
)

const pagedAdminList = computed(() => {
  const safePage = Math.min(Math.max(1, adminPage.value), adminTotalPages.value)
  const start = (safePage - 1) * PAGE_SIZE
  return filteredAdminList.value.slice(start, start + PAGE_SIZE)
})

const allPageSelected = computed(() => {
  if (pagedAdminList.value.length === 0) return false
  const set = new Set(selectedIds.value)
  return pagedAdminList.value.every((item) => set.has(item.id))
})

watch([adminSearch, adminStatusFilter, adminOrgFilter], () => {
  adminPage.value = 1
})

watch(dialogPrincipal, () => {
  // Clear already-picked delegates when principal changes to avoid self/duplicate confusion
  selectedDelegates.value = []
  pickedDelegate.value = null
})

function toggleSelectAllOnPage(checked: boolean) {
  const set = new Set(selectedIds.value)
  for (const item of pagedAdminList.value) {
    if (checked) set.add(item.id)
    else set.delete(item.id)
  }
  selectedIds.value = Array.from(set)
}

function toggleRowSelected(id: string, checked: boolean) {
  const set = new Set(selectedIds.value)
  if (checked) set.add(id)
  else set.delete(id)
  selectedIds.value = Array.from(set)
}

function toLocalDateTimeInput(ts: number | null | undefined): string {
  if (!ts) return ''
  const d = new Date(ts)
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`
}

function fromLocalDateTimeInput(val: string): number | null {
  if (!val || !val.trim()) return null
  const ms = new Date(val).getTime()
  return Number.isNaN(ms) ? null : ms
}

function statusSeverity(status: DelegationStatus): 'success' | 'info' | 'secondary' | 'warn' {
  if (status === 'ACTIVE') return 'success'
  if (status === 'SCHEDULED') return 'info'
  if (status === 'DISABLED') return 'warn'
  return 'secondary'
}

function statusLabel(status: DelegationStatus): string {
  return t(`delegation.status_${status.toLowerCase()}`)
}

function formatWindow(item: UserDelegationItem): string {
  if (!item.start_date && !item.end_date) {
    return t('delegation.window_always')
  }
  if (item.start_date && item.end_date) {
    return `${formatDateTime(item.start_date)} ~ ${formatDateTime(item.end_date)}`
  }
  if (item.start_date) {
    return t('delegation.window_from', { date: formatDateTime(item.start_date) })
  }
  return t('delegation.window_until', { date: formatDateTime(item.end_date!) })
}

async function loadDirectoryMetadata() {
  try {
    const [users, groups, routeModels] = await Promise.all([
      listUsers(1, true).catch(() => []),
      listGroups(1, true, true).catch(() => []),
      listDelegationRouteModels().catch(() => []),
    ])
    allUsers.value = users
    allGroups.value = groups
    availableRouteModels.value = routeModels
  } catch {
    // Non-fatal; department labels gracefully degrade to empty
  }
}

async function loadData() {
  loading.value = true
  try {
    if (isAdminOverviewMode.value) {
      const res = await listAllDelegationsForAdmin()
      maxDelegates.value = res.max_delegates || 10
      selfManageEnabled.value = Boolean(res.self_manage_enabled)
      adminAll.value = res.delegations ?? []
      adminExpiredCount.value = res.expired_count ?? 0
      const validIds = new Set(adminAll.value.map((d) => d.id))
      selectedIds.value = selectedIds.value.filter((id) => validIds.has(id))
    } else {
      const res = await listMyDelegations()
      maxDelegates.value = res.max_delegates || 10
      selfManageEnabled.value = Boolean(res.self_manage_enabled)
      outgoing.value = res.outgoing ?? []
      incoming.value = res.incoming ?? []
    }
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('delegation.title'),
      detail: extractApiError(err).message,
      life: 4000,
    })
  } finally {
    loading.value = false
  }
}

function openCreateDialog() {
  editingItem.value = null
  dialogPrincipal.value = null
  dialogPrincipalOrgFilter.value = 'ALL'
  dialogDelegateOrgFilter.value = 'ALL'
  pickedDelegate.value = null
  selectedDelegates.value = []
  if (availableRouteModels.value.length === 0) {
    void listDelegationRouteModels().then((m) => { availableRouteModels.value = m }).catch(() => {})
  }
  form.enabled = true
  form.scope = 'ALL'
  form.route_model_ids = []
  form.start_local = ''
  form.end_local = ''
  form.note = ''
  dialogVisible.value = true
}

function openEditDialog(item: UserDelegationItem) {
  editingItem.value = item
  if (availableRouteModels.value.length === 0) {
    void listDelegationRouteModels().then((m) => { availableRouteModels.value = m }).catch(() => {})
  }
  dialogPrincipal.value = {
    type: 'USER',
    name: item.principal_username,
    label: item.principal_name ? `${item.principal_name} (${item.principal_username})` : item.principal_username,
  }
  pickedDelegate.value = {
    type: 'USER',
    name: item.delegate_username,
    label: item.delegate_name ? `${item.delegate_name} (${item.delegate_username})` : item.delegate_username,
  }
  selectedDelegates.value = []
  form.enabled = item.enabled
  form.scope = item.scope === 'WORKFLOW' ? 'WORKFLOW' : 'ALL'
  form.route_model_ids = (item.route_models || []).filter((rm) => !rm.deleted).map((rm) => rm.id)
  form.start_local = toLocalDateTimeInput(item.start_date)
  form.end_local = toLocalDateTimeInput(item.end_date)
  form.note = item.note || ''
  dialogVisible.value = true
}

function onSelectMultiDelegate(target: SelectedTarget) {
  if (!target?.name) return
  if (selectedDelegates.value.some((d) => d.name === target.name)) return
  const existingCount = existingDelegatesForPrincipal.value.length
  if (existingCount + selectedDelegates.value.length >= maxDelegates.value) {
    const remaining = Math.max(0, maxDelegates.value - existingCount)
    toast.add({
      severity: 'warn',
      summary: t('delegation.title'),
      detail: t('delegation.limit_exceeded_hint', { max: maxDelegates.value, remaining }),
      life: 4000,
    })
    return
  }
  selectedDelegates.value.push(target)
}

function removeSelectedDelegate(username: string) {
  selectedDelegates.value = selectedDelegates.value.filter((d) => d.name !== username)
}

async function saveDialog() {
  if (saving.value) return
  const startMs = fromLocalDateTimeInput(form.start_local)
  const endMs = fromLocalDateTimeInput(form.end_local)
  if (startMs !== null && endMs !== null && startMs >= endMs) {
    toast.add({
      severity: 'warn',
      summary: t('delegation.title'),
      detail: t('delegation.invalid_date_range'),
      life: 4000,
    })
    return
  }
  if (form.scope === 'WORKFLOW' && form.route_model_ids.length === 0) {
    toast.add({
      severity: 'warn',
      summary: t('delegation.title'),
      detail: t('delegation.select_workflow_required'),
      life: 4000,
    })
    return
  }

  saving.value = true
  try {
    if (editingItem.value) {
      await updateDelegation(editingItem.value.id, {
        enabled: form.enabled,
        scope: form.scope,
        route_models_submitted: form.scope === 'WORKFLOW',
        route_model_ids: form.scope === 'WORKFLOW' ? form.route_model_ids : [],
        start_date: startMs,
        end_date: endMs,
        note: form.note.trim(),
      })
      dialogVisible.value = false
      toast.add({
        severity: 'success',
        summary: t('delegation.title'),
        detail: t('delegation.saved_success'),
        life: 3000,
      })
    } else {
      if (isAdminOverviewMode.value && !dialogPrincipal.value?.name) {
        toast.add({
          severity: 'warn',
          summary: t('delegation.title'),
          detail: t('delegation.select_principal_required'),
          life: 4000,
        })
        return
      }
      const names = selectedDelegates.value.map((d) => d.name)
      if (pickedDelegate.value?.name && !names.includes(pickedDelegate.value.name)) {
        names.push(pickedDelegate.value.name)
      }
      if (names.length === 0) {
        toast.add({
          severity: 'warn',
          summary: t('delegation.title'),
          detail: t('delegation.select_delegate_required'),
          life: 4000,
        })
        return
      }
      const res = await batchCreateDelegations({
        principal_username: isAdminOverviewMode.value ? dialogPrincipal.value?.name : undefined,
        delegate_usernames: names,
        enabled: form.enabled,
        scope: form.scope,
        route_model_ids: form.scope === 'WORKFLOW' ? form.route_model_ids : undefined,
        start_date: startMs,
        end_date: endMs,
        note: form.note.trim(),
      })
      dialogVisible.value = false
      toast.add({
        severity: 'success',
        summary: t('delegation.title'),
        detail: res.skipped_count > 0
          ? t('delegation.batch_created_with_skipped', { created: res.created_count, skipped: res.skipped_count })
          : t('delegation.batch_created_summary', { created: res.created_count }),
        life: 3500,
      })
    }
    await loadData()
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('delegation.title'),
      detail: extractApiError(err).message,
      life: 5000,
    })
  } finally {
    saving.value = false
  }
}

async function onToggleSelfManage(nextVal: boolean) {
  if (selfManageSaving.value) return
  const prev = selfManageEnabled.value
  selfManageEnabled.value = nextVal
  selfManageSaving.value = true
  try {
    await setUserDelegationSelfManageMode(nextVal)
    await appStore.refresh()
    toast.add({
      severity: 'success',
      summary: t('settings.config.title_delegation_self_manage'),
      detail: nextVal
        ? t('settings.config.status_allowed')
        : t('settings.config.status_not_allowed'),
      life: 3000,
    })
  } catch (err) {
    selfManageEnabled.value = prev
    toast.add({
      severity: 'error',
      summary: t('settings.config.title_delegation_self_manage'),
      detail: extractApiError(err).message,
      life: 4000,
    })
  } finally {
    selfManageSaving.value = false
  }
}

async function onToggleEnabled(item: UserDelegationItem, nextVal: boolean) {
  if (!isAdminOverviewMode.value && !canEditOutgoing.value) return
  const prev = item.enabled
  item.enabled = nextVal
  try {
    await updateDelegation(item.id, { enabled: nextVal })
    await loadData()
  } catch (err) {
    item.enabled = prev
    toast.add({
      severity: 'error',
      summary: t('delegation.title'),
      detail: extractApiError(err).message,
      life: 4000,
    })
  }
}

function onDelete(item: UserDelegationItem) {
  confirm.require({
    header: t('delegation.delete_confirm_title'),
    message: t('delegation.delete_confirm_message', {
      delegate: item.delegate_name || item.delegate_username,
    }),
    icon: 'pi pi-exclamation-triangle',
    acceptProps: { severity: 'danger', label: t('delete') },
    rejectProps: { severity: 'secondary', outlined: true, label: t('cancel') },
    accept: async () => {
      try {
        await deleteDelegation(item.id)
        toast.add({
          severity: 'success',
          summary: t('delegation.title'),
          detail: t('delegation.deleted_success'),
          life: 3000,
        })
        await loadData()
      } catch (err) {
        toast.add({
          severity: 'error',
          summary: t('delegation.title'),
          detail: extractApiError(err).message,
          life: 4000,
        })
      }
    },
  })
}

function onAdminBatch(action: 'DISABLE' | 'DELETE' | 'PURGE_EXPIRED') {
  if (batchBusy.value) return
  if (action === 'PURGE_EXPIRED' && adminExpiredCount.value === 0) return
  if ((action === 'DISABLE' || action === 'DELETE') && selectedIds.value.length === 0) return

  const count = action === 'PURGE_EXPIRED' ? adminExpiredCount.value : selectedIds.value.length
  const messageKey = action === 'PURGE_EXPIRED'
    ? 'delegation.purge_expired_confirm'
    : (action === 'DISABLE' ? 'delegation.batch_disable_confirm' : 'delegation.batch_delete_confirm')
  const severity = action === 'DISABLE' ? 'warn' : 'danger'

  confirm.require({
    header: t('delegation.admin_overview_title'),
    message: t(messageKey, { count }),
    icon: 'pi pi-exclamation-triangle',
    acceptProps: { severity, label: t('ok') },
    rejectProps: { severity: 'secondary', outlined: true, label: t('cancel') },
    accept: async () => {
      batchBusy.value = true
      try {
        const res = await adminBatchDelegations(
          action,
          action === 'PURGE_EXPIRED' ? undefined : selectedIds.value,
        )
        selectedIds.value = []
        toast.add({
          severity: 'success',
          summary: t('delegation.admin_overview_title'),
          detail: t('delegation.batch_action_success', { count: res.affected_count }),
          life: 3500,
        })
        await loadData()
      } catch (err) {
        toast.add({
          severity: 'error',
          summary: t('delegation.admin_overview_title'),
          detail: extractApiError(err).message,
          life: 5000,
        })
      } finally {
        batchBusy.value = false
      }
    },
  })
}

function goToWorkflowPending() {
  void router.push({ name: 'workflow' })
}

async function onSwitchIntoPrincipal(item: UserDelegationItem) {
  if (switching.value || item.status !== 'ACTIVE') return
  switching.value = true
  try {
    await authStore.switchDelegation(item.principal_username)
    await Promise.allSettled([
      workspaceStore.refreshWorkflowBadge(),
      workspaceStore.refreshNotificationsAndAnnouncements(),
      workspaceStore.refreshEnabledPlugins(),
    ])
    toast.add({
      severity: 'info',
      summary: t('delegation.switched_title'),
      detail: t('delegation.switched_detail', { principal: authStore.displayName }),
      life: 4000,
    })
    await router.replace({ name: 'tagadmin' })
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('delegation.switch_error_title'),
      detail: extractApiError(err).message,
      life: 5000,
    })
  } finally {
    switching.value = false
  }
}

onMounted(() => {
  void Promise.all([loadDirectoryMetadata(), loadData()])
})
</script>

<template>
  <div class="delegation-view" data-testid="settings-delegation-view">
    <!-- ADMIN Organization-Wide Overview Mode -->
    <template v-if="isAdminOverviewMode">
      <div class="view-header">
        <div>
          <h2>{{ t('delegation.admin_overview_title') }}</h2>
          <p class="subtitle">{{ t('delegation.admin_overview_subtitle') }}</p>
        </div>
        <div class="header-actions">
          <label class="self-manage-pill" data-testid="admin-self-manage-toggle-wrap">
            <span>{{ t('delegation.self_manage_switch_label') }}</span>
            <ToggleSwitch
              :model-value="selfManageEnabled"
              :disabled="selfManageSaving"
              data-testid="admin-self-manage-toggle"
              @update:model-value="(v) => onToggleSelfManage(Boolean(v))"
            />
          </label>
          <Button
            icon="pi pi-plus"
            size="small"
            :label="t('delegation.add_btn')"
            data-testid="admin-overview-add-btn"
            @click="openCreateDialog"
          />
        </div>
      </div>

      <section class="panel-card" data-testid="admin-delegation-overview-section">
        <div class="admin-toolbar">
          <div class="admin-filters">
            <InputText
              v-model="adminSearch"
              :placeholder="t('delegation.admin_search_placeholder')"
              class="admin-search-input"
              data-testid="admin-delegation-search"
            />
            <Select
              v-model="adminStatusFilter"
              :options="statusFilterOptions"
              option-label="label"
              option-value="value"
              class="admin-filter-select"
              data-testid="admin-delegation-status-filter"
            />
            <Select
              v-model="adminOrgFilter"
              :options="orgFilterOptions"
              option-label="label"
              option-value="value"
              filter
              class="admin-filter-select"
              data-testid="admin-delegation-org-filter"
            />
          </div>

          <div class="admin-batch-bar">
            <Button
              v-if="selectedIds.length > 0"
              icon="pi pi-ban"
              size="small"
              severity="warn"
              outlined
              :loading="batchBusy"
              :label="t('delegation.batch_disable_btn', { count: selectedIds.length })"
              data-testid="admin-batch-disable-btn"
              @click="onAdminBatch('DISABLE')"
            />
            <Button
              v-if="selectedIds.length > 0"
              icon="pi pi-trash"
              size="small"
              severity="danger"
              outlined
              :loading="batchBusy"
              :label="t('delegation.batch_delete_btn', { count: selectedIds.length })"
              data-testid="admin-batch-delete-btn"
              @click="onAdminBatch('DELETE')"
            />
            <Button
              icon="pi pi-eraser"
              size="small"
              severity="secondary"
              outlined
              :disabled="adminExpiredCount === 0 || batchBusy"
              :loading="batchBusy"
              :label="t('delegation.purge_expired_btn', { count: adminExpiredCount })"
              data-testid="admin-purge-expired-btn"
              @click="onAdminBatch('PURGE_EXPIRED')"
            />
          </div>
        </div>

        <div class="panel-body">
          <div v-if="loading" class="empty-state">{{ t('loading') }}</div>
          <div v-else-if="filteredAdminList.length === 0" class="empty-state" data-testid="admin-delegation-empty">
            {{ t('delegation.admin_empty') }}
          </div>
          <template v-else>
            <table class="del-table">
              <thead>
                <tr>
                  <th style="width: 36px;">
                    <Checkbox
                      :model-value="allPageSelected"
                      binary
                      data-testid="admin-delegation-select-all"
                      @update:model-value="(v) => toggleSelectAllOnPage(Boolean(v))"
                    />
                  </th>
                  <th>{{ t('delegation.col_principal') }}</th>
                  <th>{{ t('delegation.col_delegate') }}</th>
                  <th>{{ t('delegation.col_scope') }}</th>
                  <th>{{ t('delegation.col_status') }}</th>
                  <th>{{ t('delegation.col_window') }}</th>
                  <th>{{ t('delegation.col_note') }}</th>
                  <th>{{ t('delegation.col_enabled') }}</th>
                  <th class="col-right">{{ t('trash.col_actions') }}</th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="item in pagedAdminList"
                  :key="item.id"
                  :data-testid="`admin-delegation-row-${item.principal_username}-${item.delegate_username}`"
                >
                  <td>
                    <Checkbox
                      :model-value="selectedIds.includes(item.id)"
                      binary
                      :data-testid="`admin-delegation-check-${item.principal_username}-${item.delegate_username}`"
                      @update:model-value="(v) => toggleRowSelected(item.id, Boolean(v))"
                    />
                  </td>
                  <td>
                    <strong>{{ item.principal_name || item.principal_username }}</strong>
                    <div class="muted">
                      {{ item.principal_username }}
                      <span v-if="getOrgLabelForUsername(item.principal_username)">
                        · {{ getOrgLabelForUsername(item.principal_username) }}
                      </span>
                    </div>
                  </td>
                  <td>
                    <strong>{{ item.delegate_name || item.delegate_username }}</strong>
                    <div class="muted">
                      {{ item.delegate_username }}
                      <span v-if="getOrgLabelForUsername(item.delegate_username)">
                        · {{ getOrgLabelForUsername(item.delegate_username) }}
                      </span>
                    </div>
                  </td>
                  <td>
                    <div class="scope-cell">
                      <Tag
                        :value="item.scope === 'WORKFLOW' ? t('delegation.scope_workflow_short') : t('delegation.scope_all_short')"
                        :severity="item.scope === 'WORKFLOW' ? 'secondary' : 'info'"
                      />
                      <div v-if="item.scope === 'WORKFLOW'" class="scope-models">
                        <span
                          v-for="rm in (item.route_models || []).slice(0, 4)"
                          :key="rm.id"
                          class="scope-model-chip"
                          :class="{ 'is-deleted': rm.deleted }"
                        >
                          {{ rm.name }}<template v-if="rm.deleted"> ({{ t('delegation.model_deleted_tag') }})</template>
                        </span>
                        <span
                          v-if="(item.route_models?.length || 0) > 4"
                          class="scope-model-chip"
                          :title="(item.route_models || []).map((rm) => rm.deleted ? `${rm.name} (${t('delegation.model_deleted_tag')})` : rm.name).join(', ')"
                        >
                          +{{ (item.route_models?.length || 0) - 4 }}
                        </span>
                        <Tag
                          v-if="(item.active_route_model_count ?? 0) === 0"
                          severity="warn"
                          :value="t('delegation.no_active_models_warn')"
                        />
                      </div>
                    </div>
                  </td>
                  <td>
                    <Tag :value="statusLabel(item.status)" :severity="statusSeverity(item.status)" />
                  </td>
                  <td>{{ formatWindow(item) }}</td>
                  <td class="muted">{{ item.note || '-' }}</td>
                  <td>
                    <ToggleSwitch
                      :model-value="item.enabled"
                      @update:model-value="(v) => onToggleEnabled(item, Boolean(v))"
                    />
                  </td>
                  <td class="col-right">
                    <div class="actions-cell">
                      <Button
                        icon="pi pi-pencil"
                        size="small"
                        severity="secondary"
                        text
                        :title="t('edit')"
                        @click="openEditDialog(item)"
                      />
                      <Button
                        icon="pi pi-trash"
                        size="small"
                        severity="danger"
                        text
                        :title="t('delete')"
                        @click="onDelete(item)"
                      />
                    </div>
                  </td>
                </tr>
              </tbody>
            </table>

            <div v-if="adminTotalPages > 1" class="admin-pager">
              <Button
                icon="pi pi-chevron-left"
                size="small"
                severity="secondary"
                outlined
                :disabled="adminPage <= 1"
                @click="adminPage -= 1"
              />
              <span class="muted">{{ adminPage }} / {{ adminTotalPages }} ({{ filteredAdminList.length }})</span>
              <Button
                icon="pi pi-chevron-right"
                size="small"
                severity="secondary"
                outlined
                :disabled="adminPage >= adminTotalPages"
                @click="adminPage += 1"
              />
            </div>
          </template>
        </div>
      </section>
    </template>

    <!-- Standard User / Impersonated User / Delegating User Mode -->
    <template v-else>
      <div class="view-header">
        <div>
          <h2>{{ t('delegation.title') }}</h2>
          <p class="subtitle">{{ t('delegation.subtitle') }}</p>
        </div>
      </div>

      <Message v-if="authStore.isDelegating" severity="warn" :closable="false" class="mb-12">
        {{ t('delegation.delegating_readonly_notice') }}
      </Message>

      <Message v-else-if="authStore.isImpersonating" severity="info" :closable="false" class="mb-12" data-testid="delegation-impersonating-notice">
        {{ t('delegation.impersonating_edit_notice') }}
      </Message>

      <Message v-else-if="!selfManageEnabled" severity="info" :closable="false" class="mb-12" data-testid="delegation-self-manage-disabled-notice">
        {{ t('delegation.self_manage_disabled_notice') }}
      </Message>

      <!-- Outgoing Delegations (My Delegates) -->
      <section class="panel-card" data-testid="delegation-outgoing-section">
        <div class="panel-head">
          <div class="panel-title">
            <i class="pi pi-users" />
            <span>{{ t('delegation.outgoing_title') }}</span>
            <Tag :value="`${outgoing.length} / ${maxDelegates}`" severity="secondary" />
          </div>
          <Button
            v-if="canEditOutgoing"
            icon="pi pi-plus"
            size="small"
            :label="t('delegation.add_btn')"
            :disabled="outgoing.length >= maxDelegates"
            data-testid="delegation-add-btn"
            @click="openCreateDialog"
          />
        </div>

        <div class="panel-body">
          <div v-if="loading" class="empty-state">{{ t('loading') }}</div>
          <div v-else-if="outgoing.length === 0" class="empty-state" data-testid="delegation-outgoing-empty">
            {{ t('delegation.outgoing_empty') }}
          </div>
          <table v-else class="del-table">
            <thead>
              <tr>
                <th>{{ t('delegation.col_delegate') }}</th>
                <th>{{ t('delegation.col_scope') }}</th>
                <th>{{ t('delegation.col_status') }}</th>
                <th>{{ t('delegation.col_window') }}</th>
                <th>{{ t('delegation.col_note') }}</th>
                <th>{{ t('delegation.col_enabled') }}</th>
                <th class="col-right">{{ t('trash.col_actions') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="item in outgoing"
                :key="item.id"
                :data-testid="`delegation-outgoing-row-${item.delegate_username}`"
              >
                <td>
                  <strong>{{ item.delegate_name || item.delegate_username }}</strong>
                  <div class="muted">
                    {{ item.delegate_username }}
                    <span v-if="getOrgLabelForUsername(item.delegate_username)">
                      · {{ getOrgLabelForUsername(item.delegate_username) }}
                    </span>
                  </div>
                </td>
                <td>
                  <div class="scope-cell">
                    <Tag
                      :value="item.scope === 'WORKFLOW' ? t('delegation.scope_workflow_short') : t('delegation.scope_all_short')"
                      :severity="item.scope === 'WORKFLOW' ? 'secondary' : 'info'"
                    />
                    <div v-if="item.scope === 'WORKFLOW'" class="scope-models">
                      <span
                        v-for="rm in (item.route_models || []).slice(0, 4)"
                        :key="rm.id"
                        class="scope-model-chip"
                        :class="{ 'is-deleted': rm.deleted }"
                      >
                        {{ rm.name }}<template v-if="rm.deleted"> ({{ t('delegation.model_deleted_tag') }})</template>
                      </span>
                      <span
                        v-if="(item.route_models?.length || 0) > 4"
                        class="scope-model-chip"
                        :title="(item.route_models || []).map((rm) => rm.deleted ? `${rm.name} (${t('delegation.model_deleted_tag')})` : rm.name).join(', ')"
                      >
                        +{{ (item.route_models?.length || 0) - 4 }}
                      </span>
                      <Tag
                        v-if="(item.active_route_model_count ?? 0) === 0"
                        severity="warn"
                        :value="t('delegation.no_active_models_warn')"
                      />
                    </div>
                  </div>
                </td>
                <td>
                  <Tag :value="statusLabel(item.status)" :severity="statusSeverity(item.status)" />
                </td>
                <td>{{ formatWindow(item) }}</td>
                <td class="muted">{{ item.note || '-' }}</td>
                <td>
                  <ToggleSwitch
                    :model-value="item.enabled"
                    :disabled="!canEditOutgoing"
                    :data-testid="`delegation-toggle-${item.delegate_username}`"
                    @update:model-value="(v) => onToggleEnabled(item, Boolean(v))"
                  />
                </td>
                <td class="col-right">
                  <div class="actions-cell">
                    <Button
                      v-if="canEditOutgoing"
                      icon="pi pi-pencil"
                      size="small"
                      severity="secondary"
                      text
                      :title="t('edit')"
                      :data-testid="`delegation-edit-${item.delegate_username}`"
                      @click="openEditDialog(item)"
                    />
                    <Button
                      v-if="canEditOutgoing"
                      icon="pi pi-trash"
                      size="small"
                      severity="danger"
                      text
                      :title="t('delete')"
                      :data-testid="`delegation-delete-${item.delegate_username}`"
                      @click="onDelete(item)"
                    />
                    <span v-if="!canEditOutgoing" class="muted">-</span>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      <!-- Incoming Delegations (Who I Can Delegate For) -->
      <section class="panel-card" data-testid="delegation-incoming-section">
        <div class="panel-head">
          <div class="panel-title">
            <i class="pi pi-user-edit" />
            <span>{{ t('delegation.incoming_title') }}</span>
            <Tag :value="String(incoming.length)" severity="info" />
          </div>
        </div>

        <div class="panel-body">
          <div v-if="loading" class="empty-state">{{ t('loading') }}</div>
          <div v-else-if="incoming.length === 0" class="empty-state" data-testid="delegation-incoming-empty">
            {{ t('delegation.incoming_empty') }}
          </div>
          <table v-else class="del-table">
            <thead>
              <tr>
                <th>{{ t('delegation.col_principal') }}</th>
                <th>{{ t('delegation.col_scope') }}</th>
                <th>{{ t('delegation.col_status') }}</th>
                <th>{{ t('delegation.col_window') }}</th>
                <th>{{ t('delegation.col_note') }}</th>
                <th class="col-right">{{ t('trash.col_actions') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="item in incoming"
                :key="item.id"
                :data-testid="`delegation-incoming-row-${item.principal_username}`"
              >
                <td>
                  <strong>{{ item.principal_name || item.principal_username }}</strong>
                  <div class="muted">
                    {{ item.principal_username }}
                    <span v-if="getOrgLabelForUsername(item.principal_username)">
                      · {{ getOrgLabelForUsername(item.principal_username) }}
                    </span>
                  </div>
                </td>
                <td>
                  <div class="scope-cell">
                    <Tag
                      :value="item.scope === 'WORKFLOW' ? t('delegation.scope_workflow_short') : t('delegation.scope_all_short')"
                      :severity="item.scope === 'WORKFLOW' ? 'secondary' : 'info'"
                    />
                    <div v-if="item.scope === 'WORKFLOW'" class="scope-models">
                      <span
                        v-for="rm in (item.route_models || []).slice(0, 4)"
                        :key="rm.id"
                        class="scope-model-chip"
                        :class="{ 'is-deleted': rm.deleted }"
                      >
                        {{ rm.name }}<template v-if="rm.deleted"> ({{ t('delegation.model_deleted_tag') }})</template>
                      </span>
                      <span
                        v-if="(item.route_models?.length || 0) > 4"
                        class="scope-model-chip"
                        :title="(item.route_models || []).map((rm) => rm.deleted ? `${rm.name} (${t('delegation.model_deleted_tag')})` : rm.name).join(', ')"
                      >
                        +{{ (item.route_models?.length || 0) - 4 }}
                      </span>
                      <Tag
                        v-if="(item.active_route_model_count ?? 0) === 0"
                        severity="warn"
                        :value="t('delegation.no_active_models_warn')"
                      />
                    </div>
                  </div>
                </td>
                <td>
                  <Tag :value="statusLabel(item.status)" :severity="statusSeverity(item.status)" />
                </td>
                <td>{{ formatWindow(item) }}</td>
                <td class="muted">{{ item.note || '-' }}</td>
                <td class="col-right">
                  <Button
                    v-if="item.status === 'ACTIVE' && (item.scope || 'ALL') === 'ALL' && !authStore.isDelegating && !authStore.isImpersonating"
                    icon="pi pi-sign-in"
                    size="small"
                    :label="t('delegation.switch_btn')"
                    :loading="switching"
                    :data-testid="`delegation-incoming-switch-${item.principal_username}`"
                    @click="onSwitchIntoPrincipal(item)"
                  />
                  <Button
                    v-else-if="item.status === 'ACTIVE' && item.scope === 'WORKFLOW' && !authStore.isDelegating && !authStore.isImpersonating"
                    icon="pi pi-sitemap"
                    size="small"
                    severity="info"
                    outlined
                    :label="t('delegation.go_workflow_sign_btn')"
                    :data-testid="`delegation-incoming-go-workflow-${item.principal_username}`"
                    @click="goToWorkflowPending"
                  />
                  <span v-else class="muted">-</span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </template>

    <!-- Create (Single / Multi-Select) / Edit Delegation Dialog -->
    <Dialog
      v-model:visible="dialogVisible"
      modal
      :header="editingItem ? t('delegation.edit_dialog_title') : t('delegation.add_dialog_title')"
      :style="{ width: '520px', maxWidth: '94vw' }"
      data-testid="delegation-dialog"
    >
      <div class="dialog-form">
        <!-- Principal picker (Admin overview create mode only) -->
        <div v-if="isAdminOverviewMode && !editingItem" class="field-row">
          <label class="field-label">{{ t('delegation.col_principal') }}</label>
          <Select
            v-if="orgFilterOptions.length > 1"
            v-model="dialogPrincipalOrgFilter"
            :options="orgFilterOptions"
            option-label="label"
            option-value="value"
            filter
            :placeholder="t('delegation.org_filter_label')"
            data-testid="delegation-principal-org-filter"
          />
          <UserTargetPicker
            v-model="dialogPrincipal"
            mode="user"
            :org-filter="dialogPrincipalOrgFilter"
            :exclude-names="principalExcludeUsernames"
            :placeholder="t('delegation.principal_placeholder')"
            data-testid="delegation-principal-picker"
          />
        </div>

        <div v-else-if="isAdminOverviewMode && editingItem" class="field-row">
          <label class="field-label">{{ t('delegation.col_principal') }}</label>
          <div class="readonly-delegate">
            <strong>{{ editingItem.principal_name || editingItem.principal_username }}</strong>
            <span class="muted"> ({{ editingItem.principal_username }})</span>
          </div>
        </div>

        <!-- Delegate picker (multi-select chips when creating, readonly when editing) -->
        <div class="field-row">
          <label class="field-label">{{ t('delegation.col_delegate') }}</label>
          <template v-if="!editingItem">
            <Select
              v-if="orgFilterOptions.length > 1"
              v-model="dialogDelegateOrgFilter"
              :options="orgFilterOptions"
              option-label="label"
              option-value="value"
              filter
              :placeholder="t('delegation.org_filter_label')"
              data-testid="delegation-delegate-org-filter"
            />
            <UserTargetPicker
              v-model="pickedDelegate"
              mode="user"
              clear-on-select
              :org-filter="dialogDelegateOrgFilter"
              :exclude-names="delegateExcludeUsernames"
              :disabled="isAdminOverviewMode && !dialogPrincipal"
              :placeholder="t('delegation.delegate_placeholder')"
              data-testid="delegation-user-picker"
              @select="onSelectMultiDelegate"
            />
            <small class="help-text">
              {{ t('delegation.multi_select_hint', { remaining: remainingSlotsForPrincipal }) }}
            </small>
            <div v-if="selectedDelegates.length > 0" class="selected-chips" data-testid="delegation-selected-chips">
              <Chip
                v-for="d in selectedDelegates"
                :key="d.name"
                :label="d.label"
                removable
                @remove="removeSelectedDelegate(d.name)"
              />
            </div>
          </template>
          <div v-else class="readonly-delegate">
            <strong>{{ editingItem.delegate_name || editingItem.delegate_username }}</strong>
            <span class="muted"> ({{ editingItem.delegate_username }})</span>
          </div>
        </div>

        <div class="field-row inline-switch">
          <label class="field-label">{{ t('delegation.col_enabled') }}</label>
          <ToggleSwitch v-model="form.enabled" data-testid="delegation-dialog-enabled" />
        </div>

        <div class="field-row">
          <label class="field-label">{{ t('delegation.col_scope') }}</label>
          <div class="scope-radio-list">
            <label class="scope-radio-opt">
              <RadioButton
                v-model="form.scope"
                input-id="del-scope-all"
                value="ALL"
                data-testid="delegation-dialog-scope-all"
              />
              <div>
                <div class="scope-radio-title">{{ t('delegation.scope_all_option') }}</div>
                <div class="scope-radio-desc">{{ t('delegation.scope_all_hint') }}</div>
              </div>
            </label>
            <label class="scope-radio-opt">
              <RadioButton
                v-model="form.scope"
                input-id="del-scope-workflow"
                value="WORKFLOW"
                data-testid="delegation-dialog-scope-workflow"
              />
              <div>
                <div class="scope-radio-title">{{ t('delegation.scope_workflow_option') }}</div>
                <div class="scope-radio-desc">{{ t('delegation.scope_workflow_hint') }}</div>
              </div>
            </label>
          </div>
        </div>

        <div v-if="form.scope === 'WORKFLOW'" class="field-row" data-testid="delegation-dialog-models-wrap">
          <label class="field-label">{{ t('delegation.select_workflows_label') }}</label>
          <MultiSelect
            v-model="form.route_model_ids"
            :options="groupedRouteModelOptions"
            option-group-label="label"
            option-group-children="items"
            option-label="name"
            option-value="id"
            filter
            :filter-fields="['name', 'category']"
            display="chip"
            :max-selected-labels="3"
            :selected-items-label="t('delegation.selected_workflows_count', { count: form.route_model_ids.length })"
            scroll-height="260px"
            show-clear
            :virtual-scroller-options="availableRouteModels.length > 50 ? { itemSize: 38 } : undefined"
            fluid
            :placeholder="t('delegation.select_workflows_placeholder')"
            data-testid="delegation-dialog-models"
          />
          <small v-if="editingHasDeletedModels" class="help-text">
            {{ t('delegation.deleted_models_cleanup_hint') }}
          </small>
        </div>

        <div class="field-row">
          <label class="field-label">{{ t('delegation.start_date') }}</label>
          <div class="date-input-wrap">
            <input
              v-model="form.start_local"
              type="datetime-local"
              class="dt-input"
              data-testid="delegation-dialog-start"
            />
            <Button
              v-if="form.start_local"
              icon="pi pi-times"
              size="small"
              severity="secondary"
              text
              @click="form.start_local = ''"
            />
          </div>
          <small class="help-text">{{ t('delegation.date_optional_hint') }}</small>
        </div>

        <div class="field-row">
          <label class="field-label">{{ t('delegation.end_date') }}</label>
          <div class="date-input-wrap">
            <input
              v-model="form.end_local"
              type="datetime-local"
              class="dt-input"
              data-testid="delegation-dialog-end"
            />
            <Button
              v-if="form.end_local"
              icon="pi pi-times"
              size="small"
              severity="secondary"
              text
              @click="form.end_local = ''"
            />
          </div>
        </div>

        <div class="field-row">
          <label class="field-label">{{ t('delegation.col_note') }}</label>
          <InputText
            v-model="form.note"
            maxlength="200"
            fluid
            :placeholder="t('delegation.note_placeholder')"
            data-testid="delegation-dialog-note"
          />
        </div>
      </div>

      <template #footer>
        <Button
          :label="t('cancel')"
          severity="secondary"
          outlined
          @click="dialogVisible = false"
        />
        <Button
          :label="t('save')"
          icon="pi pi-check"
          :loading="saving"
          data-testid="delegation-dialog-save"
          @click="saveDialog"
        />
      </template>
    </Dialog>
  </div>
</template>

<style scoped>
.delegation-view {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.view-header {
  display: flex;
  align-items: flex-start;
  justify-content: flex-start;
  gap: 16px;
  flex-wrap: wrap;
}

.header-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.self-manage-pill {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 5px 12px;
  border-radius: 999px;
  border: 1px solid var(--fbv-border);
  background: var(--fbv-surface);
  font-size: 0.84rem;
  font-weight: 600;
  cursor: pointer;
}

.view-header h2 {
  margin: 0 0 4px;
  font-size: 1.25rem;
}

.subtitle {
  margin: 0;
  color: var(--fbv-text-muted);
  font-size: 0.9rem;
}

.mb-12 {
  margin-bottom: 4px;
}

.panel-card {
  background: var(--fbv-surface);
  border: 1px solid var(--fbv-border);
  border-radius: 10px;
  overflow: hidden;
}

.panel-head {
  display: flex;
  align-items: center;
  justify-content: flex-start;
  gap: 16px;
  flex-wrap: wrap;
  padding: 12px 16px;
  background: var(--fbv-surface-alt);
  border-bottom: 1px solid var(--fbv-border);
}

.panel-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 700;
  font-size: 0.95rem;
}

.admin-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: flex-start;
  gap: 16px;
  padding: 12px 16px;
  background: var(--fbv-surface-alt);
  border-bottom: 1px solid var(--fbv-border);
}

.admin-filters {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  flex: 1;
}

.admin-search-input {
  min-width: 240px;
  flex: 1;
}

.admin-filter-select {
  min-width: 155px;
}

.admin-batch-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.admin-pager {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 10px;
  margin-top: 12px;
}

.panel-body {
  padding: 14px 16px;
  overflow-x: auto;
}

.empty-state {
  color: var(--fbv-text-muted);
  font-size: 0.9rem;
  padding: 12px 0;
}

.del-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.88rem;
}

.del-table th,
.del-table td {
  padding: 10px 8px;
  border-bottom: 1px solid var(--fbv-border);
  text-align: left;
  vertical-align: middle;
}

.del-table th {
  font-weight: 600;
  color: var(--fbv-text-muted);
  font-size: 0.82rem;
}

.col-right {
  text-align: right;
  white-space: nowrap;
}

.actions-cell {
  display: flex;
  justify-content: flex-end;
  gap: 4px;
}

.muted {
  color: var(--fbv-text-muted);
  font-size: 0.82rem;
}

.dialog-form {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.field-row {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.field-row.inline-switch {
  flex-direction: row;
  align-items: center;
  justify-content: space-between;
}

.field-label {
  font-weight: 600;
  font-size: 0.88rem;
}

.selected-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 4px;
}

.date-input-wrap {
  display: flex;
  align-items: center;
  gap: 6px;
}

.dt-input {
  flex: 1;
  padding: 8px 10px;
  border: 1px solid var(--fbv-border);
  border-radius: 6px;
  background: var(--fbv-surface);
  color: var(--fbv-text);
  font-size: 0.9rem;
}

.help-text {
  color: var(--fbv-text-muted);
  font-size: 0.8rem;
}

.readonly-delegate {
  padding: 8px 10px;
  border: 1px solid var(--fbv-border);
  border-radius: 6px;
  background: var(--fbv-surface-alt);
}

.scope-cell {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
}

.scope-models {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.scope-model-chip {
  display: inline-block;
  font-size: 0.78rem;
  padding: 1px 6px;
  border-radius: 4px;
  background: rgba(148, 163, 184, 0.16);
}

.scope-model-chip.is-deleted {
  text-decoration: line-through;
  opacity: 0.65;
}

.scope-radio-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.scope-radio-opt {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 8px 10px;
  border: 1px solid var(--fbv-border);
  border-radius: 8px;
  cursor: pointer;
}

.scope-radio-title {
  font-weight: 600;
  font-size: 0.88rem;
}

.scope-radio-desc {
  color: var(--fbv-text-muted);
  font-size: 0.78rem;
  margin-top: 2px;
}
</style>

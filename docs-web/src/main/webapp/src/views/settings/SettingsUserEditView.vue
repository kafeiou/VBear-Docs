<script setup lang="ts">
import { computed, inject, onMounted, reactive, ref, watch, type Ref } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import DOMPurify from 'dompurify'
import { useToast } from 'primevue/usetoast'
import { useConfirm } from 'primevue/useconfirm'
import Button from 'primevue/button'
import InputText from 'primevue/inputtext'
import Password from 'primevue/password'
import Select from 'primevue/select'
import Checkbox from 'primevue/checkbox'
import Tag from 'primevue/tag'
import Message from 'primevue/message'
import Dialog from 'primevue/dialog'
import Chip from 'primevue/chip'
import ToggleSwitch from 'primevue/toggleswitch'
import MultiSelect from 'primevue/multiselect'
import RadioButton from 'primevue/radiobutton'
import {
  batchCreateDelegations,
  deleteDelegation,
  listDelegationRouteModels,
  listUserDelegationsForAdmin,
  updateDelegation,
  type DelegationRouteModelRef,
  type DelegationScope,
  type DelegationStatus,
  type UserDelegationItem,
} from '@/api/delegation'
import { listGroups, type GroupItem } from '@/api/group'
import { buildOrgHierarchyIndex } from '@/utils/orgTree'
import {
  createUser,
  deleteUser,
  disableUserTotp,
  getUser,
  impersonateUser,
  listUserApiKeys,
  requestPasswordLost,
  revokeApiKey,
  transferUserAssets,
  updateUser,
  type UserApiKeyItem,
  type UserDetail,
  type UserListItem,
} from '@/api/user'
import { extractApiError } from '@/api/client'
import { formatDate, formatDateTime } from '@/utils/format'
import { getJobRankDefaultTitle, getJobRankLabel } from '@/utils/orgTree'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import { useDirectoryStore } from '@/stores/directory'
import UserTargetPicker, { type SelectedTarget } from '@/components/UserTargetPicker.vue'

interface SettingsUsersContext {
  users: Ref<UserListItem[]>
  loadUsers: () => Promise<void>
}

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const toast = useToast()
const confirm = useConfirm()
const appStore = useAppStore()
const authStore = useAuthStore()
const directory = useDirectoryStore()
const usersCtx = inject<SettingsUsersContext | null>('settingsUsersContext', null)

const routeUsername = computed(() =>
  route.name === 'settings-user-edit' ? String(route.params.username || '') : '',
)
const isEdit = computed(() => Boolean(routeUsername.value))

const loading = ref(false)
const saving = ref(false)
const dirty = ref(false)
const detail = ref<UserDetail | null>(null)
const lastAutoFilledTitle = ref('')
const managerTarget = ref<SelectedTarget | null>(null)

// Asset transfer, API keys & Admin delegation management
const transferTargetUsername = ref('')
const transferring = ref(false)
const userApiKeys = ref<UserApiKeyItem[]>([])
const userDelegations = ref<UserDelegationItem[]>([])
const delegationMaxDelegates = ref(10)
const delDialogVisible = ref(false)
const delEditingItem = ref<UserDelegationItem | null>(null)
const delPickedUser = ref<SelectedTarget | null>(null)
const delSelectedUsers = ref<SelectedTarget[]>([])
const delOrgFilter = ref('ALL')
const delGroups = ref<GroupItem[]>([])
const delRouteModels = ref<DelegationRouteModelRef[]>([])
const delSaving = ref(false)
const delForm = reactive<{
  enabled: boolean
  scope: DelegationScope
  route_model_ids: string[]
  start_local: string
  end_local: string
  note: string
}>({
  enabled: true,
  scope: 'ALL',
  route_model_ids: [],
  start_local: '',
  end_local: '',
  note: '',
})

const delGroupedRouteModelOptions = computed(() => {
  const groups = new Map<string, DelegationRouteModelRef[]>()
  for (const rm of delRouteModels.value) {
    const cat = (rm.category || '').trim() || t('workflow_picker.uncategorized')
    const arr = groups.get(cat) || []
    arr.push(rm)
    groups.set(cat, arr)
  }
  return Array.from(groups.entries()).map(([label, items]) => ({ label, items }))
})

const canManageUserDelegations = computed(
  () => isEdit.value && Boolean(detail.value) && !detail.value?.is_admin && !isGuestTarget.value && authStore.isAdmin && !authStore.isImpersonating,
)

const delOrgFilterOptions = computed(() => {
  const idx = buildOrgHierarchyIndex(delGroups.value, (name, map) =>
    directory.formatGroupDisplay(name, map),
  )
  return [
    { value: 'ALL', label: t('delegation.org_filter_all') },
    ...idx.orgFilterOptions.map((o) => ({ value: o.id, label: o.label })),
  ]
})

const delRemainingSlots = computed(() =>
  Math.max(0, delegationMaxDelegates.value - userDelegations.value.length - delSelectedUsers.value.length),
)

const delExcludeUsernames = computed(() => {
  const set = new Set<string>(['admin', 'guest'])
  if (routeUsername.value) set.add(routeUsername.value)
  for (const item of userDelegations.value) {
    set.add(item.delegate_username)
  }
  for (const picked of delSelectedUsers.value) {
    set.add(picked.name)
  }
  return Array.from(set)
})

const form = reactive({
  username: '',
  name: '',
  email: '',
  job_title: '',
  job_rank: null as number | null,
  manager_username: '',
  storage_quota_mb: '0',
  password: '',
  password_confirm: '',
  disabled: false,
  auth_source: 'INTERNAL',
  totp_enabled: false,
  groups: [] as string[],
})

const isGuestTarget = computed(() => form.username === 'guest')
const isLdapTarget = computed(() => form.auth_source === 'LDAP')

const jobRankOptions = computed(() => [
  { value: 0, label: t('settings.user.edit.job_rank_none') },
  ...[1, 2, 3, 4, 5, 6, 7, 8, 9, 10].map((r) => ({
    value: r,
    label: getJobRankLabel(r, appStore.info, t),
  })),
])

const selectedJobRankModel = computed({
  get: () => form.job_rank ?? 0,
  set: (val: number) => {
    form.job_rank = val > 0 ? val : null
    onJobRankChange()
  },
})

const transferTargetOptions = computed(() => {
  const list = usersCtx?.users.value ?? []
  return list
    .filter((u) => !u.disabled && u.username !== 'guest' && u.username !== routeUsername.value)
    .map((u) => ({
      value: u.username,
      label: `${directory.getUserTooltip(u.username, u.name)}${u.email ? ` <${u.email}>` : ''}`,
    }))
})

const canImpersonate = computed(() => {
  if (!isEdit.value || !detail.value) return false
  if (authStore.isImpersonating || !authStore.isAdmin) return false
  if (detail.value.disabled || detail.value.is_admin) return false
  if (detail.value.username === 'guest' || detail.value.username === authStore.user?.username) {
    return false
  }
  return true
})

// Field validations
const usernameError = computed(() => {
  if (isEdit.value) return null
  const v = form.username
  if (!v) return 'required'
  if (v.length < 3) return 'too_short'
  if (v.length > 50) return 'too_long'
  if (!/^[a-zA-Z0-9_@.-]*$/.test(v)) return 'alphanumeric'
  return null
})

const nameError = computed(() => {
  const v = form.name.trim()
  if (!v) return 'required'
  if (v.length > 100) return 'too_long'
  return null
})

const emailError = computed(() => {
  const v = form.email.trim()
  if (!v) return 'required'
  if (v.length > 100) return 'too_long'
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(v)) return 'email'
  return null
})

const quotaError = computed(() => {
  if (!/^[0-9]+$/.test(String(form.storage_quota_mb).trim())) return 'number'
  return null
})

const passwordError = computed(() => {
  if (isGuestTarget.value || isLdapTarget.value) return null
  if (!isEdit.value && !form.password) return 'required'
  if (form.password && form.password.length < 8) return 'too_short'
  if (form.password && form.password.length > 50) return 'too_long'
  return null
})

const passwordConfirmError = computed(() => {
  if (isGuestTarget.value || isLdapTarget.value) return null
  if (!isEdit.value || form.password || form.password_confirm) {
    if (form.password !== form.password_confirm) return 'password_confirm'
  }
  return null
})

const formValid = computed(
  () =>
    !usernameError.value
    && !nameError.value
    && !emailError.value
    && !quotaError.value
    && !passwordError.value
    && !passwordConfirmError.value,
)

function onJobRankChange() {
  if (!form.job_rank) return
  const cur = (form.job_title || '').trim()
  const defTitle = getJobRankDefaultTitle(form.job_rank, appStore.info, t)
  if (!cur || cur === lastAutoFilledTitle.value) {
    form.job_title = defTitle
    lastAutoFilledTitle.value = defTitle
  }
}

function syncManagerTarget(username?: string) {
  if (!username) {
    managerTarget.value = null
    return
  }
  managerTarget.value = {
    type: 'USER',
    name: username,
    label: directory.getUserTooltip(username),
  }
}

function onManagerChange(val: SelectedTarget | null) {
  managerTarget.value = val
  form.manager_username = val?.name || ''
}

async function loadUserDelegations() {
  if (!canManageUserDelegations.value) {
    userDelegations.value = []
    return
  }
  try {
    const res = await listUserDelegationsForAdmin(routeUsername.value)
    delegationMaxDelegates.value = res.max_delegates || 10
    userDelegations.value = res.delegations ?? []
  } catch {
    userDelegations.value = []
  }
}

function toDelLocalInput(ts: number | null | undefined): string {
  if (!ts) return ''
  const d = new Date(ts)
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`
}

function fromDelLocalInput(val: string): number | null {
  if (!val || !val.trim()) return null
  const ms = new Date(val).getTime()
  return Number.isNaN(ms) ? null : ms
}

function delStatusSeverity(status: DelegationStatus): 'success' | 'info' | 'secondary' | 'warn' {
  if (status === 'ACTIVE') return 'success'
  if (status === 'SCHEDULED') return 'info'
  if (status === 'DISABLED') return 'warn'
  return 'secondary'
}

function formatDelWindow(item: UserDelegationItem): string {
  if (!item.start_date && !item.end_date) return t('delegation.window_always')
  if (item.start_date && item.end_date) return `${formatDateTime(item.start_date)} ~ ${formatDateTime(item.end_date)}`
  if (item.start_date) return t('delegation.window_from', { date: formatDateTime(item.start_date) })
  return t('delegation.window_until', { date: formatDateTime(item.end_date!) })
}

function openCreateUserDelegation() {
  delEditingItem.value = null
  delPickedUser.value = null
  delSelectedUsers.value = []
  delOrgFilter.value = 'ALL'
  if (delGroups.value.length === 0) {
    void listGroups(1, true, true).then((g) => { delGroups.value = g }).catch(() => {})
  }
  if (delRouteModels.value.length === 0) {
    void listDelegationRouteModels().then((m) => { delRouteModels.value = m }).catch(() => {})
  }
  delForm.enabled = true
  delForm.scope = 'ALL'
  delForm.route_model_ids = []
  delForm.start_local = ''
  delForm.end_local = ''
  delForm.note = ''
  delDialogVisible.value = true
}

function onSelectUserEditDelegate(target: SelectedTarget) {
  if (!target?.name) return
  if (delSelectedUsers.value.some((d) => d.name === target.name)) return
  if (userDelegations.value.length + delSelectedUsers.value.length >= delegationMaxDelegates.value) {
    const remaining = Math.max(0, delegationMaxDelegates.value - userDelegations.value.length)
    toast.add({
      severity: 'warn',
      summary: t('delegation.title'),
      detail: t('delegation.limit_exceeded_hint', { max: delegationMaxDelegates.value, remaining }),
      life: 4000,
    })
    return
  }
  delSelectedUsers.value.push(target)
}

function removeUserEditDelegate(username: string) {
  delSelectedUsers.value = delSelectedUsers.value.filter((d) => d.name !== username)
}

function openEditUserDelegation(item: UserDelegationItem) {
  delEditingItem.value = item
  if (delRouteModels.value.length === 0) {
    void listDelegationRouteModels().then((m) => { delRouteModels.value = m }).catch(() => {})
  }
  delPickedUser.value = {
    type: 'USER',
    name: item.delegate_username,
    label: item.delegate_name ? `${item.delegate_name} (${item.delegate_username})` : item.delegate_username,
  }
  delForm.enabled = item.enabled
  delForm.scope = item.scope === 'WORKFLOW' ? 'WORKFLOW' : 'ALL'
  delForm.route_model_ids = (item.route_models || []).filter((rm) => !rm.deleted).map((rm) => rm.id)
  delForm.start_local = toDelLocalInput(item.start_date)
  delForm.end_local = toDelLocalInput(item.end_date)
  delForm.note = item.note || ''
  delDialogVisible.value = true
}

async function saveUserDelegation() {
  if (delSaving.value) return
  const startMs = fromDelLocalInput(delForm.start_local)
  const endMs = fromDelLocalInput(delForm.end_local)
  if (startMs !== null && endMs !== null && startMs >= endMs) {
    toast.add({ severity: 'warn', summary: t('delegation.title'), detail: t('delegation.invalid_date_range'), life: 4000 })
    return
  }
  if (delForm.scope === 'WORKFLOW' && delForm.route_model_ids.length === 0) {
    toast.add({ severity: 'warn', summary: t('delegation.title'), detail: t('delegation.select_workflow_required'), life: 4000 })
    return
  }
  delSaving.value = true
  try {
    if (delEditingItem.value) {
      await updateDelegation(delEditingItem.value.id, {
        enabled: delForm.enabled,
        scope: delForm.scope,
        route_models_submitted: delForm.scope === 'WORKFLOW',
        route_model_ids: delForm.scope === 'WORKFLOW' ? delForm.route_model_ids : [],
        start_date: startMs,
        end_date: endMs,
        note: delForm.note.trim(),
      })
    } else {
      const names = delSelectedUsers.value.map((d) => d.name)
      if (delPickedUser.value?.name && !names.includes(delPickedUser.value.name)) {
        names.push(delPickedUser.value.name)
      }
      if (names.length === 0) {
        toast.add({ severity: 'warn', summary: t('delegation.title'), detail: t('delegation.select_delegate_required'), life: 4000 })
        return
      }
      const res = await batchCreateDelegations({
        principal_username: routeUsername.value,
        delegate_usernames: names,
        enabled: delForm.enabled,
        scope: delForm.scope,
        route_model_ids: delForm.scope === 'WORKFLOW' ? delForm.route_model_ids : undefined,
        start_date: startMs,
        end_date: endMs,
        note: delForm.note.trim(),
      })
      delDialogVisible.value = false
      toast.add({
        severity: 'success',
        summary: t('delegation.title'),
        detail: res.skipped_count > 0
          ? t('delegation.batch_created_with_skipped', { created: res.created_count, skipped: res.skipped_count })
          : t('delegation.batch_created_summary', { created: res.created_count }),
        life: 3500,
      })
      await loadUserDelegations()
      return
    }
    delDialogVisible.value = false
    toast.add({ severity: 'success', summary: t('delegation.title'), detail: t('delegation.saved_success'), life: 3000 })
    await loadUserDelegations()
  } catch (err) {
    toast.add({ severity: 'error', summary: t('delegation.title'), detail: extractApiError(err).message, life: 5000 })
  } finally {
    delSaving.value = false
  }
}

async function toggleUserDelegation(item: UserDelegationItem, nextVal: boolean) {
  const prev = item.enabled
  item.enabled = nextVal
  try {
    await updateDelegation(item.id, { enabled: nextVal })
    await loadUserDelegations()
  } catch (err) {
    item.enabled = prev
    toast.add({ severity: 'error', summary: t('delegation.title'), detail: extractApiError(err).message, life: 4000 })
  }
}

function removeUserDelegation(item: UserDelegationItem) {
  confirm.require({
    header: t('delegation.delete_confirm_title'),
    message: t('delegation.delete_confirm_message', { delegate: item.delegate_name || item.delegate_username }),
    icon: 'pi pi-exclamation-triangle',
    acceptProps: { severity: 'danger', label: t('delete') },
    rejectProps: { severity: 'secondary', outlined: true, label: t('cancel') },
    accept: async () => {
      try {
        await deleteDelegation(item.id)
        toast.add({ severity: 'success', summary: t('delegation.title'), detail: t('delegation.deleted_success'), life: 3000 })
        await loadUserDelegations()
      } catch (err) {
        toast.add({ severity: 'error', summary: t('delegation.title'), detail: extractApiError(err).message, life: 4000 })
      }
    },
  })
}

async function loadApiKeys() {
  if (!isEdit.value || !routeUsername.value || routeUsername.value === 'guest' || authStore.isImpersonating) {
    userApiKeys.value = []
    return
  }
  try {
    userApiKeys.value = await listUserApiKeys(routeUsername.value)
  } catch {
    userApiKeys.value = []
  }
}

async function loadUserDetail() {
  dirty.value = false
  form.password = ''
  form.password_confirm = ''
  transferTargetUsername.value = ''

  if (!isEdit.value) {
    detail.value = null
    form.username = ''
    form.name = ''
    form.email = ''
    form.job_title = ''
    form.job_rank = null
    form.manager_username = ''
    form.storage_quota_mb = '0'
    form.disabled = false
    form.auth_source = 'INTERNAL'
    form.totp_enabled = false
    form.groups = []
    lastAutoFilledTitle.value = ''
    syncManagerTarget('')
    userApiKeys.value = []
    userDelegations.value = []
    return
  }

  loading.value = true
  try {
    const data = await getUser(routeUsername.value)
    detail.value = data
    form.username = data.username
    form.name = data.name || ''
    form.email = data.email || ''
    form.job_title = data.job_title || ''
    form.job_rank = typeof data.job_rank === 'number' ? data.job_rank : null
    form.manager_username = data.manager_username || ''
    form.storage_quota_mb = String(Math.round((data.storage_quota || 0) / 1_000_000))
    form.disabled = Boolean(data.disabled)
    form.auth_source = data.auth_source || 'INTERNAL'
    form.totp_enabled = Boolean(data.totp_enabled)
    form.groups = data.groups || []
    lastAutoFilledTitle.value = form.job_rank
      ? getJobRankDefaultTitle(form.job_rank, appStore.info, t)
      : ''
    syncManagerTarget(form.manager_username)
    await Promise.all([loadApiKeys(), loadUserDelegations()])
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('settings.monitoring.reindex_phase_ERROR'),
      detail: extractApiError(err).message,
      life: 4000,
    })
  } finally {
    loading.value = false
  }
}

async function save() {
  dirty.value = true
  if (!formValid.value || saving.value) return
  saving.value = true
  try {
    const quotaBytes = Number(form.storage_quota_mb || '0') * 1_000_000
    if (isEdit.value) {
      await updateUser(routeUsername.value, {
        name: form.name.trim(),
        email: form.email.trim(),
        password: form.password || undefined,
        storage_quota: quotaBytes,
        disabled: form.disabled,
        auth_source: form.auth_source,
        manager_username: form.manager_username || '',
        job_title: form.job_title.trim(),
        job_rank: form.job_rank ?? '',
      })
    } else {
      await createUser({
        username: form.username.trim(),
        name: form.name.trim(),
        email: form.email.trim(),
        password: form.password,
        storage_quota: quotaBytes,
        manager_username: form.manager_username || '',
        job_title: form.job_title.trim(),
        job_rank: form.job_rank ?? '',
      })
    }

    directory.invalidate()
    await directory.ensureLoaded(true)
    await usersCtx?.loadUsers()
    if (authStore.user?.username === form.username) {
      await authStore.refreshUser(true)
    }

    toast.add({
      severity: 'success',
      summary: isEdit.value ? t('save') : t('add'),
      life: 2500,
    })

    if (isEdit.value) {
      await loadUserDetail()
    } else {
      router.push({ name: 'settings-user' })
    }
  } catch (err) {
    const apiErr = extractApiError(err)
    const msg =
      apiErr.type === 'AlreadyExistingUsername'
        ? t('settings.user.edit.edit_user_failed_message')
        : apiErr.message || t('settings.user.edit.edit_user_failed_message')
    toast.add({
      severity: 'error',
      summary: t('settings.user.edit.edit_user_failed_title'),
      detail: msg,
      life: 5000,
    })
  } finally {
    saving.value = false
  }
}

function onDeleteUser() {
  confirm.require({
    header: t('settings.user.edit.delete_user_title'),
    message: t('settings.user.edit.delete_user_message'),
    icon: 'pi pi-exclamation-triangle',
    acceptLabel: t('delete'),
    rejectLabel: t('cancel'),
    acceptClass: 'p-button-danger',
    accept: async () => {
      try {
        await deleteUser(routeUsername.value)
        directory.invalidate()
        await usersCtx?.loadUsers()
        router.push({ name: 'settings-user' })
      } catch (err) {
        const apiErr = extractApiError(err)
        if (apiErr.type === 'UserUsedInRouteModel') {
          toast.add({
            severity: 'warn',
            summary: t('settings.user.edit.user_used_title'),
            detail: t('settings.user.edit.user_used_message', { name: apiErr.message }),
            life: 6000,
          })
        } else if (apiErr.type === 'UserHasAssets') {
          const parts = (apiErr.message || '0,0,0').split(',')
          toast.add({
            severity: 'warn',
            summary: t('settings.user.edit.user_has_assets_title'),
            detail: t('settings.user.edit.user_has_assets_message', {
              documents: parts[0] || 0,
              tags: parts[1] || 0,
              files: parts[2] || 0,
            }),
            life: 6000,
          })
        } else {
          toast.add({
            severity: 'error',
            summary: t('settings.monitoring.reindex_phase_ERROR'),
            detail: apiErr.message,
            life: 5000,
          })
        }
      }
    },
  })
}

function onConvertToInternal() {
  confirm.require({
    header: t('settings.user.edit.convert_to_internal_title'),
    message: t('settings.user.edit.convert_to_internal_confirm'),
    acceptLabel: t('ok'),
    rejectLabel: t('cancel'),
    acceptClass: 'p-button-warn',
    accept: () => {
      form.auth_source = 'INTERNAL'
      dirty.value = true
    },
  })
}

function onImpersonate() {
  if (!canImpersonate.value || !detail.value) return
  const targetLabel = directory.getUserTooltip(detail.value.username, detail.value.name)
  confirm.require({
    header: t('settings.user.edit.impersonate_confirm_title'),
    message: t('settings.user.edit.impersonate_confirm_message', { target: targetLabel }),
    acceptLabel: t('settings.user.edit.impersonate_btn'),
    rejectLabel: t('cancel'),
    acceptClass: 'p-button-warn',
    accept: async () => {
      try {
        await impersonateUser(detail.value!.username)
        window.location.hash = '#/tagadmin'
        window.location.reload()
      } catch (err) {
        toast.add({
          severity: 'error',
          summary: t('settings.user.edit.impersonate_error_title'),
          detail: extractApiError(err).message,
          life: 5000,
        })
      }
    },
  })
}

async function onPasswordReset() {
  try {
    await requestPasswordLost(routeUsername.value)
    toast.add({
      severity: 'success',
      summary: t('settings.user.edit.password_lost_sent_title'),
      detail: t('settings.user.edit.password_lost_sent_message', { username: routeUsername.value }),
      life: 4500,
    })
  } catch (err) {
    const apiErr = extractApiError(err)
    toast.add({
      severity: 'error',
      summary: t('settings.user.edit.password_lost_sent_title'),
      detail:
        apiErr.type === 'LdapUserPasswordResetForbidden'
          ? t('login.password_lost_ldap_forbidden')
          : t('settings.user.edit.password_lost_error'),
      life: 4500,
    })
  }
}

function onDisableTotp() {
  confirm.require({
    header: t('settings.user.edit.disable_totp_title'),
    message: t('settings.user.edit.disable_totp_message'),
    acceptLabel: t('ok'),
    rejectLabel: t('cancel'),
    accept: async () => {
      try {
        await disableUserTotp(routeUsername.value)
        form.totp_enabled = false
        await usersCtx?.loadUsers()
      } catch (err) {
        toast.add({
          severity: 'error',
          summary: t('settings.monitoring.reindex_phase_ERROR'),
          detail: extractApiError(err).message,
          life: 4000,
        })
      }
    },
  })
}

function onTransferAssets() {
  if (!transferTargetUsername.value || transferring.value) return
  const target = transferTargetUsername.value
  confirm.require({
    header: t('settings.user.edit.transfer_confirm_title'),
    message: t('settings.user.edit.transfer_confirm_message', {
      source: routeUsername.value,
      target,
      documents: detail.value?.document_count || 0,
      tags: detail.value?.tag_count || 0,
      files: detail.value?.file_count || 0,
    }),
    acceptLabel: t('ok'),
    rejectLabel: t('cancel'),
    acceptClass: 'p-button-warn',
    accept: async () => {
      transferring.value = true
      try {
        const res = await transferUserAssets(routeUsername.value, target)
        transferTargetUsername.value = ''
        await usersCtx?.loadUsers()
        await loadUserDetail()
        toast.add({
          severity: 'success',
          summary: t('settings.user.edit.transfer_success_title'),
          detail: t('settings.user.edit.transfer_success_message', {
            source: routeUsername.value,
            target,
            documents: res.transferred_documents || 0,
            tags: res.transferred_tags || 0,
            files: res.transferred_files || 0,
            routes: res.transferred_routes || 0,
          }),
          life: 6000,
        })
      } catch (err) {
        toast.add({
          severity: 'error',
          summary: t('settings.user.edit.transfer_error_title'),
          detail: extractApiError(err).message || t('settings.user.edit.transfer_error_message'),
          life: 5000,
        })
      } finally {
        transferring.value = false
      }
    },
  })
}

function onRevokeApiKey(key: UserApiKeyItem) {
  confirm.require({
    header: t('settings.security.apikey_revoke_title'),
    message: t('settings.security.apikey_revoke_confirm', { name: key.name }),
    acceptLabel: t('settings.security.apikey_revoke_btn'),
    rejectLabel: t('cancel'),
    acceptClass: 'p-button-danger',
    accept: async () => {
      try {
        await revokeApiKey(key.id)
        await loadApiKeys()
      } catch (err) {
        toast.add({
          severity: 'error',
          summary: t('settings.monitoring.reindex_phase_ERROR'),
          detail: extractApiError(err).message,
          life: 4000,
        })
      }
    },
  })
}

watch(routeUsername, () => {
  void loadUserDetail()
})

onMounted(() => {
  void directory.ensureLoaded()
  void loadUserDetail()
})
</script>

<template>
  <div class="user-edit-card" data-testid="settings-user-edit">
    <div v-if="loading" class="loading-box">
      <i class="pi pi-spin pi-spinner" style="font-size: 1.6rem" />
    </div>

    <template v-else>
      <div class="edit-header">
        <h2>
          <template v-if="isEdit">
          <span
            v-html="DOMPurify.sanitize(t('settings.user.edit.edit_user_title', { username: form.username }))"
          />
            <Tag v-if="isLdapTarget" value="LDAP" severity="info" />
            <Tag v-else-if="!isGuestTarget" value="INTERNAL" severity="secondary" />
          </template>
          <template v-else>
          <span
            v-html="DOMPurify.sanitize(t('settings.user.edit.add_user_title'))"
          />
          </template>
        </h2>
      </div>

      <Message v-if="isEdit && isLdapTarget" severity="info" :closable="false">
        <div class="ldap-notice">
          <span>{{ t('settings.user.edit.ldap_user_notice') }}</span>
          <Button
            type="button"
            size="small"
            severity="warn"
            icon="pi pi-link"
            :label="t('settings.user.edit.convert_to_internal_btn')"
            @click="onConvertToInternal"
          />
        </div>
      </Message>

      <form class="edit-form" autocomplete="off" @submit.prevent="save">
        <div class="form-row">
          <label class="form-label" for="u-username">{{ t('settings.user.edit.username') }}</label>
          <div class="form-col">
            <InputText
              id="u-username"
              v-model="form.username"
              fluid
              maxlength="50"
              autocomplete="off"
              :disabled="isEdit"
              :placeholder="t('settings.user.edit.username')"
              :invalid="dirty && Boolean(usernameError)"
              data-testid="user-edit-username"
              @input="dirty = true"
            />
            <small v-if="dirty && usernameError" class="err-msg">
              {{ t(`validation.${usernameError}`) }}
            </small>
          </div>
        </div>

        <div class="form-row">
          <label class="form-label" for="u-name">{{ t('settings.user.edit.name') }}</label>
          <div class="form-col">
            <InputText
              id="u-name"
              v-model="form.name"
              fluid
              maxlength="100"
              :placeholder="t('settings.user.edit.name_placeholder')"
              :invalid="dirty && Boolean(nameError)"
              data-testid="user-edit-name"
              @input="dirty = true"
            />
            <small v-if="dirty && nameError" class="err-msg">
              {{ t(`validation.${nameError}`) }}
            </small>
          </div>
        </div>

        <div class="form-row">
          <label class="form-label" for="u-email">{{ t('settings.user.edit.email') }}</label>
          <div class="form-col">
            <InputText
              id="u-email"
              v-model="form.email"
              type="email"
              fluid
              maxlength="100"
              :placeholder="t('settings.user.edit.email')"
              :invalid="dirty && Boolean(emailError)"
              data-testid="user-edit-email"
              @input="dirty = true"
            />
            <small v-if="dirty && emailError" class="err-msg">
              {{ t(`validation.${emailError}`) }}
            </small>
          </div>
        </div>

        <div v-if="!isGuestTarget" class="form-row">
          <label class="form-label" for="u-job-title">{{ t('settings.user.edit.job_title_rank') }}</label>
          <div class="form-col job-grid">
            <InputText
              id="u-job-title"
              v-model="form.job_title"
              maxlength="100"
              :placeholder="t('settings.user.edit.job_title_placeholder')"
              data-testid="user-edit-job-title"
            />
            <Select
              v-model="selectedJobRankModel"
              :options="jobRankOptions"
              option-label="label"
              option-value="value"
              data-testid="user-edit-job-rank"
            />
          </div>
        </div>

        <div v-if="!isGuestTarget" class="form-row">
          <label class="form-label">{{ t('settings.user.edit.direct_manager') }}</label>
          <div class="form-col">
            <UserTargetPicker
              :model-value="managerTarget"
              mode="user"
              :exclude-names="form.username ? [form.username] : []"
              :placeholder="t('settings.user.edit.direct_manager_none')"
              @update:model-value="onManagerChange"
            />
          </div>
        </div>

        <div v-if="form.groups.length > 0" class="form-row">
          <label class="form-label">{{ t('settings.user.edit.groups') }}</label>
          <div class="form-col group-chips">
            <RouterLink
              v-for="g in form.groups"
              :key="g"
              :to="{ name: 'settings-group-edit', params: { name: g } }"
              class="group-chip-link"
            >
              {{ directory.formatGroupDisplay(g) }}
            </RouterLink>
          </div>
        </div>

        <div class="form-row">
          <label class="form-label" for="u-quota">{{ t('settings.user.edit.storage_quota') }}</label>
          <div class="form-col">
            <div class="quota-input-wrap">
              <InputText
                id="u-quota"
                v-model="form.storage_quota_mb"
                :placeholder="t('settings.user.edit.storage_quota_placeholder')"
                :invalid="dirty && Boolean(quotaError)"
                @input="dirty = true"
              />
              <span class="quota-unit">{{ t('filter.filesize.mb') }}</span>
            </div>
            <small class="help-text">{{ t('settings.user.edit.storage_quota_help') }}</small>
          </div>
        </div>

        <template v-if="!isGuestTarget && !isLdapTarget">
          <div class="form-row">
            <label class="form-label" for="u-pwd">{{ t('settings.user.edit.password') }}</label>
            <div class="form-col">
              <Password
                v-model="form.password"
                input-id="u-pwd"
                :input-props="{ autocomplete: 'new-password' }"
                :feedback="false"
                toggle-mask
                fluid
                :placeholder="t('settings.user.edit.password')"
                :invalid="dirty && Boolean(passwordError)"
                @input="dirty = true"
              />
              <small v-if="dirty && passwordError" class="err-msg">
                {{ t(`validation.${passwordError}`) }}
              </small>
            </div>
          </div>

          <div class="form-row">
            <label class="form-label" for="u-pwd2">{{ t('settings.user.edit.password_confirm') }}</label>
            <div class="form-col">
              <Password
                v-model="form.password_confirm"
                input-id="u-pwd2"
                :input-props="{ autocomplete: 'new-password' }"
                :feedback="false"
                toggle-mask
                fluid
                :placeholder="t('settings.user.edit.password_confirm')"
                :invalid="dirty && Boolean(passwordConfirmError)"
                @input="dirty = true"
              />
              <small v-if="dirty && passwordConfirmError" class="err-msg">
                {{ t('validation.password_confirm') }}
              </small>
            </div>
          </div>
        </template>

        <div
          v-if="isEdit && form.username !== 'admin' && !isGuestTarget"
          class="form-row"
        >
          <span class="form-label" />
          <div class="form-col">
            <label class="disabled-check">
              <Checkbox v-model="form.disabled" binary />
              <strong>{{ t('settings.user.edit.disabled') }}</strong>
            </label>
          </div>
        </div>

        <div class="form-row">
          <span class="form-label" />
          <div class="form-col action-bar">
            <Button
              type="submit"
              icon="pi pi-check"
              :label="isEdit ? t('save') : t('add')"
              :disabled="!formValid"
              :loading="saving"
              data-testid="user-edit-submit"
            />
            <Button
              v-if="canImpersonate"
              type="button"
              severity="warn"
              icon="pi pi-user"
              :label="t('settings.user.edit.impersonate_btn')"
              data-testid="user-impersonate-btn"
              @click="onImpersonate"
            />
            <Button
              v-if="isEdit && form.username !== 'admin' && !isGuestTarget"
              type="button"
              severity="danger"
              icon="pi pi-trash"
              :label="t('delete')"
              data-testid="user-delete-btn"
              @click="onDeleteUser"
            />
            <Button
              v-if="isEdit && !isGuestTarget && !isLdapTarget"
              type="button"
              severity="info"
              outlined
              icon="pi pi-refresh"
              :label="t('settings.user.edit.password_reset_btn')"
              @click="onPasswordReset"
            />
            <Button
              v-if="isEdit && form.totp_enabled"
              type="button"
              severity="warn"
              outlined
              icon="pi pi-lock-open"
              :label="t('settings.user.edit.disable_totp_btn')"
              @click="onDisableTotp"
            />
          </div>
        </div>
      </form>

      <!-- Asset Transfer Panel -->
      <div v-if="isEdit && !isGuestTarget && detail" class="sub-panel">
        <div class="sub-panel-header">
          <i class="pi pi-arrow-right-arrow-left" />
          <span>{{ t('settings.user.edit.transfer_panel_title') }}</span>
        </div>
        <div class="sub-panel-body">
          <p class="help-text">{{ t('settings.user.edit.transfer_panel_desc') }}</p>
          <div class="assets-summary">
            <strong>{{ t('settings.user.edit.owned_assets_label') }}：</strong>
            <Tag :value="t('settings.user.edit.owned_documents', { count: detail.document_count || 0 })" />
            <Tag :value="t('settings.user.edit.owned_tags', { count: detail.tag_count || 0 })" severity="info" />
            <Tag :value="t('settings.user.edit.owned_files', { count: detail.file_count || 0 })" severity="secondary" />
          </div>
          <div class="transfer-row">
            <Select
              v-model="transferTargetUsername"
              :options="transferTargetOptions"
              option-label="label"
              option-value="value"
              filter
              :placeholder="t('settings.user.edit.transfer_target_placeholder')"
              class="transfer-select"
            />
            <Button
              type="button"
              severity="warn"
              icon="pi pi-arrow-right-arrow-left"
              :label="t('settings.user.edit.transfer_btn')"
              :disabled="!transferTargetUsername"
              :loading="transferring"
              @click="onTransferAssets"
            />
          </div>
        </div>
      </div>

      <!-- User's Standalone API Keys -->
      <div v-if="isEdit && !isGuestTarget && userApiKeys.length > 0" class="sub-panel">
        <div class="sub-panel-header">
          <i class="pi pi-key" />
          <span>{{ t('settings.security.apikey_title') }} ({{ userApiKeys.length }})</span>
        </div>
        <div class="sub-panel-body">
          <table class="apikey-table">
            <thead>
              <tr>
                <th>{{ t('settings.security.apikey_col_name') }}</th>
                <th>{{ t('settings.security.apikey_col_prefix') }}</th>
                <th>{{ t('settings.security.apikey_col_expires') }}</th>
                <th>{{ t('settings.security.apikey_col_last_used') }}</th>
                <th class="col-right">{{ t('trash.col_actions') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="k in userApiKeys" :key="k.id">
                <td>
                  <strong>{{ k.name }}</strong>
                  <Tag
                    v-if="k.expired"
                    :value="t('settings.security.apikey_expired')"
                    severity="danger"
                    class="ml-4"
                  />
                </td>
                <td><code>{{ k.key_prefix }}...</code></td>
                <td class="muted">{{ k.expires_date ? formatDate(k.expires_date) : t('settings.security.apikey_expiry_never') }}</td>
                <td class="muted">{{ k.last_used_date ? formatDateTime(k.last_used_date) : '-' }}</td>
                <td class="col-right">
                  <Button
                    type="button"
                    size="small"
                    severity="danger"
                    icon="pi pi-trash"
                    :label="t('settings.security.apikey_revoke_btn')"
                    @click="onRevokeApiKey(k)"
                  />
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>

      <!-- Admin User Delegation Panel (Hidden for ADMIN and guest) -->
      <div v-if="canManageUserDelegations" class="sub-panel" data-testid="admin-user-delegation-panel">
        <div class="sub-panel-header" style="justify-content: space-between;">
          <div style="display: flex; align-items: center; gap: 8px;">
            <i class="pi pi-user-edit" />
            <span>{{ t('delegation.admin_panel_title') }}</span>
            <Tag :value="`${userDelegations.length} / ${delegationMaxDelegates}`" severity="secondary" />
          </div>
          <Button
            type="button"
            icon="pi pi-plus"
            size="small"
            :label="t('delegation.add_btn')"
            :disabled="userDelegations.length >= delegationMaxDelegates"
            data-testid="admin-delegation-add-btn"
            @click="openCreateUserDelegation"
          />
        </div>
        <div class="sub-panel-body">
          <div v-if="userDelegations.length === 0" class="help-text">
            {{ t('delegation.outgoing_empty') }}
          </div>
          <table v-else class="apikey-table">
            <thead>
              <tr>
                <th>{{ t('delegation.col_delegate') }}</th>
                <th>{{ t('delegation.col_scope') }}</th>
                <th>{{ t('delegation.col_status') }}</th>
                <th>{{ t('delegation.col_window') }}</th>
                <th>{{ t('delegation.col_enabled') }}</th>
                <th class="col-right">{{ t('trash.col_actions') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="d in userDelegations" :key="d.id">
                <td>
                  <strong>{{ d.delegate_name || d.delegate_username }}</strong>
                  <div class="muted">{{ d.delegate_username }}</div>
                </td>
                <td>
                  <div style="display: flex; flex-direction: column; gap: 4px; align-items: flex-start;">
                    <Tag
                      :value="d.scope === 'WORKFLOW' ? t('delegation.scope_workflow_short') : t('delegation.scope_all_short')"
                      :severity="d.scope === 'WORKFLOW' ? 'secondary' : 'info'"
                    />
                    <div v-if="d.scope === 'WORKFLOW'" style="display: flex; flex-wrap: wrap; gap: 4px;">
                      <span
                        v-for="rm in (d.route_models || []).slice(0, 4)"
                        :key="rm.id"
                        :style="{
                          fontSize: '0.78rem',
                          padding: '1px 6px',
                          borderRadius: '4px',
                          background: 'rgba(148,163,184,0.16)',
                          textDecoration: rm.deleted ? 'line-through' : 'none',
                          opacity: rm.deleted ? 0.65 : 1,
                        }"
                      >
                        {{ rm.name }}<template v-if="rm.deleted"> ({{ t('delegation.model_deleted_tag') }})</template>
                      </span>
                      <span
                        v-if="(d.route_models?.length || 0) > 4"
                        style="font-size: 0.78rem; padding: 1px 6px; border-radius: 4px; background: rgba(148,163,184,0.16);"
                        :title="(d.route_models || []).map((rm) => rm.deleted ? `${rm.name} (${t('delegation.model_deleted_tag')})` : rm.name).join(', ')"
                      >
                        +{{ (d.route_models?.length || 0) - 4 }}
                      </span>
                      <Tag
                        v-if="(d.active_route_model_count ?? 0) === 0"
                        severity="warn"
                        :value="t('delegation.no_active_models_warn')"
                      />
                    </div>
                  </div>
                </td>
                <td>
                  <Tag :value="t(`delegation.status_${d.status.toLowerCase()}`)" :severity="delStatusSeverity(d.status)" />
                </td>
                <td class="muted">{{ formatDelWindow(d) }}</td>
                <td>
                  <ToggleSwitch
                    :model-value="d.enabled"
                    @update:model-value="(v) => toggleUserDelegation(d, Boolean(v))"
                  />
                </td>
                <td class="col-right">
                  <Button
                    type="button"
                    icon="pi pi-pencil"
                    size="small"
                    severity="secondary"
                    text
                    @click="openEditUserDelegation(d)"
                  />
                  <Button
                    type="button"
                    icon="pi pi-trash"
                    size="small"
                    severity="danger"
                    text
                    @click="removeUserDelegation(d)"
                  />
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>

      <Dialog
        v-model:visible="delDialogVisible"
        modal
        :header="delEditingItem ? t('delegation.edit_dialog_title') : t('delegation.add_dialog_title')"
        :style="{ width: '460px', maxWidth: '94vw' }"
      >
        <div style="display: flex; flex-direction: column; gap: 12px;">
          <div style="display: flex; flex-direction: column; gap: 6px;">
            <label style="font-weight: 600; font-size: 0.88rem;">{{ t('delegation.col_delegate') }}</label>
            <template v-if="!delEditingItem">
              <Select
                v-if="delOrgFilterOptions.length > 1"
                v-model="delOrgFilter"
                :options="delOrgFilterOptions"
                option-label="label"
                option-value="value"
                filter
                :placeholder="t('delegation.org_filter_label')"
              />
              <UserTargetPicker
                v-model="delPickedUser"
                mode="user"
                clear-on-select
                :org-filter="delOrgFilter"
                :exclude-names="delExcludeUsernames"
                :placeholder="t('delegation.delegate_placeholder')"
                @select="onSelectUserEditDelegate"
              />
              <small class="help-text">{{ t('delegation.multi_select_hint', { remaining: delRemainingSlots }) }}</small>
              <div v-if="delSelectedUsers.length > 0" style="display: flex; flex-wrap: wrap; gap: 6px;">
                <Chip
                  v-for="u in delSelectedUsers"
                  :key="u.name"
                  :label="u.label"
                  removable
                  @remove="removeUserEditDelegate(u.name)"
                />
              </div>
            </template>
            <div v-else>
              <strong>{{ delEditingItem.delegate_name || delEditingItem.delegate_username }}</strong>
              <span class="muted"> ({{ delEditingItem.delegate_username }})</span>
            </div>
          </div>
          <div style="display: flex; align-items: center; justify-content: space-between;">
            <label style="font-weight: 600; font-size: 0.88rem;">{{ t('delegation.col_enabled') }}</label>
            <ToggleSwitch v-model="delForm.enabled" />
          </div>
          <div style="display: flex; flex-direction: column; gap: 6px;">
            <label style="font-weight: 600; font-size: 0.88rem;">{{ t('delegation.col_scope') }}</label>
            <label style="display: inline-flex; align-items: center; gap: 8px; cursor: pointer;">
              <RadioButton v-model="delForm.scope" input-id="ue-del-scope-all" value="ALL" />
              <span>{{ t('delegation.scope_all_option') }}</span>
            </label>
            <label style="display: inline-flex; align-items: center; gap: 8px; cursor: pointer;">
              <RadioButton v-model="delForm.scope" input-id="ue-del-scope-wf" value="WORKFLOW" />
              <span>{{ t('delegation.scope_workflow_option') }}</span>
            </label>
          </div>
          <div v-if="delForm.scope === 'WORKFLOW'" style="display: flex; flex-direction: column; gap: 6px;">
            <label style="font-weight: 600; font-size: 0.88rem;">{{ t('delegation.select_workflows_label') }}</label>
            <MultiSelect
              v-model="delForm.route_model_ids"
              :options="delGroupedRouteModelOptions"
              option-group-label="label"
              option-group-children="items"
              option-label="name"
              option-value="id"
              filter
              :filter-fields="['name', 'category']"
              display="chip"
              :max-selected-labels="3"
              :selected-items-label="t('delegation.selected_workflows_count', { count: delForm.route_model_ids.length })"
              scroll-height="260px"
              show-clear
              :virtual-scroller-options="delRouteModels.length > 50 ? { itemSize: 38 } : undefined"
              fluid
              :placeholder="t('delegation.select_workflows_placeholder')"
            />
          </div>
          <div style="display: flex; flex-direction: column; gap: 6px;">
            <label style="font-weight: 600; font-size: 0.88rem;">{{ t('delegation.start_date') }}</label>
            <input v-model="delForm.start_local" type="datetime-local" style="padding: 8px; border: 1px solid var(--fbv-border); border-radius: 6px; background: var(--fbv-surface); color: var(--fbv-text);" />
          </div>
          <div style="display: flex; flex-direction: column; gap: 6px;">
            <label style="font-weight: 600; font-size: 0.88rem;">{{ t('delegation.end_date') }}</label>
            <input v-model="delForm.end_local" type="datetime-local" style="padding: 8px; border: 1px solid var(--fbv-border); border-radius: 6px; background: var(--fbv-surface); color: var(--fbv-text);" />
          </div>
          <div style="display: flex; flex-direction: column; gap: 6px;">
            <label style="font-weight: 600; font-size: 0.88rem;">{{ t('delegation.col_note') }}</label>
            <InputText v-model="delForm.note" maxlength="200" fluid :placeholder="t('delegation.note_placeholder')" />
          </div>
        </div>
        <template #footer>
          <Button :label="t('cancel')" severity="secondary" outlined @click="delDialogVisible = false" />
          <Button :label="t('save')" icon="pi pi-check" :loading="delSaving" @click="saveUserDelegation" />
        </template>
      </Dialog>
    </template>
  </div>
</template>

<style scoped>
.user-edit-card {
  background: var(--fbv-surface);
  border: 1px solid var(--fbv-border);
  border-radius: 8px;
  padding: 20px 24px;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.loading-box {
  text-align: center;
  padding: 36px;
  color: var(--fbv-text-muted);
}

.edit-header h2 {
  margin: 0;
  font-size: 1.3rem;
  font-weight: 700;
  display: flex;
  align-items: center;
  gap: 8px;
}

.ldap-notice {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 8px;
}

.edit-form {
  display: flex;
  flex-direction: column;
  gap: 13px;
}

.form-row {
  display: grid;
  grid-template-columns: 140px minmax(0, 1fr);
  gap: 12px;
  align-items: start;
}

.form-label {
  text-align: right;
  font-weight: 600;
  font-size: 0.88rem;
  padding-top: 7px;
}

.form-col {
  min-width: 0;
  max-width: 520px;
}

.job-grid {
  display: grid;
  grid-template-columns: 1.2fr 1fr;
  gap: 8px;
}

.group-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  padding-top: 4px;
}

.group-chip-link {
  padding: 4px 10px;
  border-radius: 6px;
  border: 1px solid var(--fbv-border);
  background: var(--fbv-surface-alt);
  color: var(--fbv-text);
  text-decoration: none;
  font-size: 0.84rem;
}

.group-chip-link:hover {
  border-color: var(--p-primary-color, #2563eb);
  color: var(--p-primary-color, #2563eb);
}

.quota-input-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
  max-width: 240px;
}

.quota-unit {
  font-weight: 600;
  color: var(--fbv-text-muted);
}

.disabled-check {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  color: #dc2626;
  cursor: pointer;
}

.action-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  max-width: none;
}

.err-msg {
  color: #dc2626;
  font-size: 0.78rem;
  display: block;
  margin-top: 3px;
}

.help-text {
  display: block;
  font-size: 0.82rem;
  color: var(--fbv-text-muted);
  margin: 4px 0 0;
  line-height: 1.5;
}

.sub-panel {
  border: 1px solid var(--fbv-border);
  border-radius: 8px;
  overflow: hidden;
  margin-top: 6px;
}

.sub-panel-header {
  padding: 10px 14px;
  background: var(--fbv-surface-alt);
  border-bottom: 1px solid var(--fbv-border);
  font-weight: 700;
  font-size: 0.92rem;
  display: flex;
  align-items: center;
  gap: 8px;
}

.sub-panel-body {
  padding: 14px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.assets-summary {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.transfer-row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}

.transfer-select {
  flex: 1;
  min-width: 220px;
}

.apikey-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.85rem;
}

.apikey-table th,
.apikey-table td {
  padding: 7px 8px;
  border-bottom: 1px solid var(--fbv-border);
  text-align: left;
}

.col-right {
  text-align: right;
}

.muted {
  color: var(--fbv-text-muted);
}

.ml-4 {
  margin-left: 6px;
}

@media (max-width: 680px) {
  .form-row {
    grid-template-columns: 1fr;
    gap: 4px;
  }

  .form-label {
    text-align: left;
    padding-top: 0;
  }

  .job-grid {
    grid-template-columns: 1fr;
  }
}
</style>

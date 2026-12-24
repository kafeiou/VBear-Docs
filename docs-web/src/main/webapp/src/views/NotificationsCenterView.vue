<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { useToast } from 'primevue/usetoast'
import { useConfirm } from 'primevue/useconfirm'
import Tabs from 'primevue/tabs'
import TabList from 'primevue/tablist'
import Tab from 'primevue/tab'
import TabPanels from 'primevue/tabpanels'
import TabPanel from 'primevue/tabpanel'
import Button from 'primevue/button'
import Tag from 'primevue/tag'
import Message from 'primevue/message'
import Paginator, { type PageState } from 'primevue/paginator'
import Dialog from 'primevue/dialog'
import InputText from 'primevue/inputtext'
import Textarea from 'primevue/textarea'
import Select from 'primevue/select'
import MultiSelect from 'primevue/multiselect'
import Checkbox from 'primevue/checkbox'
import DataTable from 'primevue/datatable'
import Column from 'primevue/column'
import {
  deleteAllReadNotifications,
  deleteNotification,
  listNotifications,
  markAllNotificationsRead,
  markNotificationRead,
  type NotificationItem,
} from '@/api/notification'
import {
  createAnnouncement,
  deleteAnnouncement,
  dismissAnnouncement,
  getAnnouncementHistory,
  listManageableAnnouncements,
  localizeAnnouncementGroupName,
  updateAnnouncement,
  type AnnouncementGroupSummary,
  type AnnouncementItem,
  type AnnouncementLevel,
  type AnnouncementScope,
} from '@/api/announcement'
import { extractApiError } from '@/api/client'
import { getActiveLocale, onLocaleChange } from '@/i18n'
import { useAuthStore } from '@/stores/auth'
import { useWorkspaceStore } from '@/stores/workspace'
import { formatDateTime } from '@/utils/format'
import { renderSafeMarkdown } from '@/utils/safeMarkdown'

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const toast = useToast()
const confirm = useConfirm()
const authStore = useAuthStore()
const workspaceStore = useWorkspaceStore()

const activeLocale = ref(getActiveLocale())
let unbindLocale: (() => void) | null = null

const activeTab = ref<'personal' | 'announcements' | 'manage'>('personal')

// --- Tab 1: Personal Notifications ---
const ntfLoading = ref(false)
const ntfUnreadOnly = ref(false)
const ntfPage = ref(1)
const ntfPageSize = ref(20)
const ntfTotal = ref(0)
const ntfItems = ref<NotificationItem[]>([])

// --- Tab 2: Announcement History ---
const histLoading = ref(false)
const histPage = ref(1)
const histPageSize = ref(20)
const histTotal = ref(0)
const histItems = ref<AnnouncementItem[]>([])
const detailDialogVisible = ref(false)
const detailAnnouncement = ref<AnnouncementItem | null>(null)

// --- Tab 3: Announcement Management ---
const mgmtLoading = ref(false)
const mgmtIncludeDisabled = ref(true)
const mgmtPage = ref(1)
const mgmtPageSize = ref(20)
const mgmtTotal = ref(0)
const mgmtItems = ref<AnnouncementItem[]>([])
const canPublishAll = ref(false)
const manageableGroups = ref<AnnouncementGroupSummary[]>([])

// Create / Edit Dialog
const editorVisible = ref(false)
const editingId = ref<string | null>(null)
const formTitle = ref('')
const formContent = ref('')
const formLevel = ref<AnnouncementLevel>('INFO')
const formScope = ref<AnnouncementScope>('GROUPS')
const formGroupIds = ref<string[]>([])
const formShowOnLogin = ref(false)
const formEnabled = ref(true)
const formStartLocal = ref('')
const formEndLocal = ref('')
const formSaving = ref(false)
const formError = ref('')
const showMarkdownPreview = ref(false)

const levelOptions = computed(() => [
  { label: t('announcements.level_info'), value: 'INFO' as AnnouncementLevel },
  { label: t('announcements.level_warn'), value: 'WARN' as AnnouncementLevel },
  { label: t('announcements.level_urgent'), value: 'URGENT' as AnnouncementLevel },
])

const scopeOptions = computed(() => {
  const opts: { label: string; value: AnnouncementScope }[] = []
  if (canPublishAll.value) {
    opts.push({ label: t('announcements.scope_all'), value: 'ALL' })
  }
  opts.push({ label: t('announcements.scope_groups'), value: 'GROUPS' })
  return opts
})

const localizedManageableGroupOptions = computed(() =>
  manageableGroups.value.map((g) => ({
    id: g.id,
    label: localizeAnnouncementGroupName(g, activeLocale.value),
  })),
)

const renderedDetailHtml = computed(() =>
  detailAnnouncement.value ? renderSafeMarkdown(detailAnnouncement.value.content) : '',
)

const renderedPreviewHtml = computed(() => renderSafeMarkdown(formContent.value))

function levelSeverity(level?: string): 'danger' | 'warn' | 'info' {
  if (level === 'URGENT') return 'danger'
  if (level === 'WARN') return 'warn'
  return 'info'
}

function levelLabel(level?: string): string {
  if (level === 'URGENT') return t('announcements.level_urgent')
  if (level === 'WARN') return t('announcements.level_warn')
  return t('announcements.level_info')
}

function statusSeverity(status?: string): 'success' | 'warn' | 'secondary' | 'info' {
  if (status === 'ACTIVE') return 'success'
  if (status === 'SCHEDULED') return 'info'
  if (status === 'EXPIRED') return 'warn'
  return 'secondary'
}

function statusLabel(status?: string): string {
  if (status === 'ACTIVE') return t('announcements.status_active')
  if (status === 'SCHEDULED') return t('announcements.status_scheduled')
  if (status === 'EXPIRED') return t('announcements.status_expired')
  return t('announcements.status_disabled')
}

function groupNameForLocale(g: AnnouncementGroupSummary): string {
  return localizeAnnouncementGroupName(g, activeLocale.value)
}

function notificationTypeLabel(type: string): string {
  if (type === 'TAG_NOTIFY') return t('notifications.type_tag')
  if (type === 'SHARE_UPLOAD') return t('notifications.type_share_upload')
  return t('notifications.type_document')
}

function notificationTypeSeverity(type: string): 'warn' | 'success' | 'info' {
  if (type === 'TAG_NOTIFY') return 'warn'
  if (type === 'SHARE_UPLOAD') return 'success'
  return 'info'
}

function toDatetimeLocalValue(ms?: number): string {
  if (!ms) return ''
  const d = new Date(ms)
  if (Number.isNaN(d.getTime())) return ''
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`
}

function parseDatetimeLocalValue(val: string): number | null {
  if (!val || !val.trim()) return null
  const ms = new Date(val).getTime()
  return Number.isNaN(ms) ? null : ms
}

async function loadPersonalNotifications() {
  ntfLoading.value = true
  try {
    const res = await listNotifications({
      unreadOnly: ntfUnreadOnly.value,
      limit: ntfPageSize.value,
      offset: (ntfPage.value - 1) * ntfPageSize.value,
    })
    ntfItems.value = res.notifications
    ntfTotal.value = res.total
    workspaceStore.unreadNotificationCount = res.unread_count
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('notifications.title'),
      detail: extractApiError(err).message,
      life: 4000,
    })
  } finally {
    ntfLoading.value = false
  }
}

async function handleOpenNotificationTarget(item: NotificationItem) {
  if (!item.read && !authStore.isImpersonating) {
    try {
      const res = await markNotificationRead(item.id)
      item.read = true
      workspaceStore.unreadNotificationCount = res.unread_count
    } catch {
      // Navigate anyway
    }
  }
  if (item.target_type === 'DOCUMENT' && item.target_id) {
    await router.push(`/document/view/${encodeURIComponent(item.target_id)}/content`)
  } else if (item.target_type === 'TAG' && item.target_id) {
    await router.push(`/tagadmin/${encodeURIComponent(item.target_id)}`)
  }
}

async function handleMarkRead(item: NotificationItem) {
  if (authStore.isImpersonating || item.read) return
  try {
    const res = await markNotificationRead(item.id)
    item.read = true
    workspaceStore.unreadNotificationCount = res.unread_count
    if (ntfUnreadOnly.value) {
      await loadPersonalNotifications()
    }
  } catch (err) {
    toast.add({ severity: 'error', summary: t('notifications.title'), detail: extractApiError(err).message, life: 4000 })
  }
}

async function handleMarkAllRead() {
  if (authStore.isImpersonating) return
  try {
    await markAllNotificationsRead()
    workspaceStore.unreadNotificationCount = 0
    await loadPersonalNotifications()
    toast.add({
      severity: 'success',
      summary: t('notifications.title'),
      detail: t('notifications.all_marked_read'),
      life: 3000,
    })
  } catch (err) {
    toast.add({ severity: 'error', summary: t('notifications.title'), detail: extractApiError(err).message, life: 4000 })
  }
}

async function handleDeleteOne(item: NotificationItem) {
  if (authStore.isImpersonating) return
  try {
    const res = await deleteNotification(item.id)
    workspaceStore.unreadNotificationCount = res.unread_count
    await loadPersonalNotifications()
  } catch (err) {
    toast.add({ severity: 'error', summary: t('notifications.title'), detail: extractApiError(err).message, life: 4000 })
  }
}

function handleClearRead() {
  if (authStore.isImpersonating) return
  confirm.require({
    header: t('notifications.clear_read_btn'),
    message: t('notifications.clear_read_confirm'),
    icon: 'pi pi-trash',
    acceptLabel: t('ok'),
    rejectLabel: t('cancel'),
    acceptClass: 'p-button-danger',
    accept: async () => {
      try {
        await deleteAllReadNotifications()
        await loadPersonalNotifications()
        toast.add({
          severity: 'success',
          summary: t('notifications.title'),
          detail: t('notifications.read_cleared'),
          life: 3000,
        })
      } catch (err) {
        toast.add({ severity: 'error', summary: t('notifications.title'), detail: extractApiError(err).message, life: 4000 })
      }
    },
  })
}

function onNtfPage(ev: PageState) {
  ntfPage.value = ev.page + 1
  ntfPageSize.value = ev.rows
  void loadPersonalNotifications()
}

async function loadAnnouncementHistory() {
  histLoading.value = true
  try {
    const res = await getAnnouncementHistory(histPageSize.value, (histPage.value - 1) * histPageSize.value)
    histItems.value = res.announcements
    histTotal.value = res.total
  } catch (err) {
    toast.add({ severity: 'error', summary: t('announcements.tab_history'), detail: extractApiError(err).message, life: 4000 })
  } finally {
    histLoading.value = false
  }
}

function onHistPage(ev: PageState) {
  histPage.value = ev.page + 1
  histPageSize.value = ev.rows
  void loadAnnouncementHistory()
}

function openAnnouncementDetail(item: AnnouncementItem) {
  detailAnnouncement.value = item
  detailDialogVisible.value = true
}

async function handleDismissFromDetail() {
  if (!detailAnnouncement.value || authStore.isImpersonating) return
  try {
    await dismissAnnouncement(detailAnnouncement.value.id)
    detailAnnouncement.value.dismissed = true
    await workspaceStore.refreshNotificationsAndAnnouncements()
    await loadAnnouncementHistory()
  } catch (err) {
    toast.add({ severity: 'error', summary: t('announcements.tab_history'), detail: extractApiError(err).message, life: 4000 })
  }
}

async function loadManageableAnnouncements() {
  if (!workspaceStore.canManageAnnouncements) return
  mgmtLoading.value = true
  try {
    const res = await listManageableAnnouncements(
      mgmtPageSize.value,
      (mgmtPage.value - 1) * mgmtPageSize.value,
      mgmtIncludeDisabled.value,
    )
    canPublishAll.value = res.can_publish_all
    manageableGroups.value = res.manageable_groups
    mgmtItems.value = res.announcements
    mgmtTotal.value = res.total
  } catch (err) {
    toast.add({ severity: 'error', summary: t('announcements.tab_manage'), detail: extractApiError(err).message, life: 4000 })
  } finally {
    mgmtLoading.value = false
  }
}

function onMgmtPage(ev: PageState) {
  mgmtPage.value = ev.page + 1
  mgmtPageSize.value = ev.rows
  void loadManageableAnnouncements()
}

function openCreateDialog() {
  if (authStore.isImpersonating) return
  editingId.value = null
  formTitle.value = ''
  formContent.value = ''
  formLevel.value = 'INFO'
  formScope.value = canPublishAll.value ? 'ALL' : 'GROUPS'
  formGroupIds.value = !canPublishAll.value && manageableGroups.value.length === 1
    ? [manageableGroups.value[0].id]
    : []
  formShowOnLogin.value = false
  formEnabled.value = true
  formStartLocal.value = ''
  formEndLocal.value = ''
  formError.value = ''
  showMarkdownPreview.value = false
  editorVisible.value = true
}

function openEditDialog(item: AnnouncementItem) {
  if (authStore.isImpersonating || item.editable === false) return
  editingId.value = item.id
  formTitle.value = item.title
  formContent.value = item.content
  formLevel.value = item.level
  formScope.value = item.scope
  formGroupIds.value = [...(item.target_group_ids || [])]
  formShowOnLogin.value = Boolean(item.show_on_login)
  formEnabled.value = item.enabled !== false
  formStartLocal.value = toDatetimeLocalValue(item.start_date)
  formEndLocal.value = toDatetimeLocalValue(item.end_date)
  formError.value = ''
  showMarkdownPreview.value = false
  editorVisible.value = true
}

watch(formScope, (newScope) => {
  if (newScope !== 'ALL') {
    formShowOnLogin.value = false
  }
})

async function handleSaveAnnouncement() {
  if (formSaving.value || authStore.isImpersonating) return
  formError.value = ''
  const title = formTitle.value.trim()
  const content = formContent.value.trim()
  if (!title) {
    formError.value = t('announcements.error_title_required')
    return
  }
  if (!content) {
    formError.value = t('announcements.error_content_required')
    return
  }
  if (formScope.value === 'GROUPS' && formGroupIds.value.length === 0) {
    formError.value = t('announcements.error_groups_required')
    return
  }
  const startMs = parseDatetimeLocalValue(formStartLocal.value)
  const endMs = parseDatetimeLocalValue(formEndLocal.value)
  if (startMs != null && endMs != null && endMs < startMs) {
    formError.value = t('announcements.error_schedule_range')
    return
  }

  formSaving.value = true
  try {
    const payload = {
      title,
      content,
      level: formLevel.value,
      scope: formScope.value,
      group_ids: formScope.value === 'GROUPS' ? formGroupIds.value : [],
      show_on_login: formScope.value === 'ALL' && canPublishAll.value ? formShowOnLogin.value : false,
      enabled: formEnabled.value,
      start_date: startMs,
      end_date: endMs,
    }
    if (editingId.value) {
      await updateAnnouncement(editingId.value, payload)
    } else {
      await createAnnouncement(payload)
    }
    editorVisible.value = false
    toast.add({
      severity: 'success',
      summary: t('announcements.tab_manage'),
      detail: editingId.value ? t('announcements.updated_toast') : t('announcements.created_toast'),
      life: 3500,
    })
    await Promise.all([
      loadManageableAnnouncements(),
      loadAnnouncementHistory(),
      workspaceStore.refreshNotificationsAndAnnouncements(),
    ])
  } catch (err) {
    formError.value = extractApiError(err).message || t('announcements.save_failed')
  } finally {
    formSaving.value = false
  }
}

async function handleToggleEnabled(item: AnnouncementItem) {
  if (authStore.isImpersonating || item.editable === false) return
  try {
    await updateAnnouncement(item.id, {
      title: item.title,
      content: item.content,
      level: item.level,
      scope: item.scope,
      group_ids: item.target_group_ids || [],
      show_on_login: Boolean(item.show_on_login),
      enabled: !item.enabled,
      start_date: item.start_date ?? null,
      end_date: item.end_date ?? null,
    })
    await Promise.all([
      loadManageableAnnouncements(),
      loadAnnouncementHistory(),
      workspaceStore.refreshNotificationsAndAnnouncements(),
    ])
  } catch (err) {
    toast.add({ severity: 'error', summary: t('announcements.tab_manage'), detail: extractApiError(err).message, life: 4000 })
  }
}

function handleDeleteAnnouncement(item: AnnouncementItem) {
  if (authStore.isImpersonating || item.editable === false) return
  confirm.require({
    header: t('announcements.delete_confirm_title'),
    message: t('announcements.delete_confirm_msg', { title: item.title }),
    icon: 'pi pi-exclamation-triangle',
    acceptLabel: t('ok'),
    rejectLabel: t('cancel'),
    acceptClass: 'p-button-danger',
    accept: async () => {
      try {
        await deleteAnnouncement(item.id)
        toast.add({
          severity: 'success',
          summary: t('announcements.tab_manage'),
          detail: t('announcements.deleted_toast'),
          life: 3000,
        })
        await Promise.all([
          loadManageableAnnouncements(),
          loadAnnouncementHistory(),
          workspaceStore.refreshNotificationsAndAnnouncements(),
        ])
      } catch (err) {
        toast.add({ severity: 'error', summary: t('announcements.tab_manage'), detail: extractApiError(err).message, life: 4000 })
      }
    },
  })
}

function syncTabFromQuery() {
  const qTab = String(route.query.tab || '').toLowerCase()
  if (qTab === 'announcements') {
    activeTab.value = 'announcements'
  } else if (qTab === 'manage' && workspaceStore.canManageAnnouncements) {
    activeTab.value = 'manage'
  } else {
    activeTab.value = 'personal'
  }
}

watch(
  () => route.query.tab,
  () => {
    syncTabFromQuery()
  },
)

watch(
  () => route.fullPath,
  () => {
    detailDialogVisible.value = false
  },
)

watch(activeTab, (tab) => {
  if (tab === 'personal') void loadPersonalNotifications()
  if (tab === 'announcements') void loadAnnouncementHistory()
  if (tab === 'manage') void loadManageableAnnouncements()
})

watch(ntfUnreadOnly, () => {
  ntfPage.value = 1
  void loadPersonalNotifications()
})

watch(mgmtIncludeDisabled, () => {
  mgmtPage.value = 1
  void loadManageableAnnouncements()
})

onMounted(async () => {
  unbindLocale = onLocaleChange((loc) => {
    activeLocale.value = loc
  })
  await workspaceStore.refreshNotificationsAndAnnouncements()
  syncTabFromQuery()
  await loadPersonalNotifications()
  await loadAnnouncementHistory()
  if (workspaceStore.canManageAnnouncements) {
    await loadManageableAnnouncements()
  }
})

onUnmounted(() => {
  if (unbindLocale) unbindLocale()
})
</script>

<template>
  <div class="ntf-center" data-testid="notifications-center-view">
    <div class="center-header">
      <h1><i class="pi pi-bell" /> {{ t('notifications.center_title') }}</h1>
    </div>

    <Message v-if="authStore.isImpersonating" severity="warn" :closable="false" data-testid="impersonation-readonly-notice">
      {{ t('notifications.impersonation_readonly_hint') }}
    </Message>

    <Tabs v-model:value="activeTab">
      <TabList>
        <Tab value="personal" data-testid="tab-personal-notifications">
          <i class="pi pi-inbox" /> {{ t('notifications.tab_personal') }}
          <Tag v-if="workspaceStore.unreadNotificationCount > 0" :value="String(workspaceStore.unreadNotificationCount)" severity="danger" rounded />
        </Tab>
        <Tab value="announcements" data-testid="tab-announcement-history">
          <i class="pi pi-megaphone" /> {{ t('announcements.tab_history') }}
        </Tab>
        <Tab v-if="workspaceStore.canManageAnnouncements" value="manage" data-testid="tab-announcement-manage">
          <i class="pi pi-sliders-h" /> {{ t('announcements.tab_manage') }}
        </Tab>
      </TabList>

      <TabPanels>
        <!-- Tab 1: Personal In-App Notifications -->
        <TabPanel value="personal">
          <div class="tab-toolbar">
            <div class="toolbar-left">
              <Button
                :label="t('notifications.filter_all')"
                :severity="!ntfUnreadOnly ? 'primary' : 'secondary'"
                :outlined="ntfUnreadOnly"
                size="small"
                @click="ntfUnreadOnly = false"
              />
              <Button
                :label="t('notifications.filter_unread')"
                :severity="ntfUnreadOnly ? 'primary' : 'secondary'"
                :outlined="!ntfUnreadOnly"
                size="small"
                data-testid="filter-unread-btn"
                @click="ntfUnreadOnly = true"
              />
            </div>
            <div class="toolbar-right">
              <Button
                :label="t('notifications.mark_all_read')"
                icon="pi pi-check-circle"
                severity="secondary"
                outlined
                size="small"
                :disabled="authStore.isImpersonating || workspaceStore.unreadNotificationCount === 0"
                data-testid="mark-all-read-btn"
                @click="handleMarkAllRead"
              />
              <Button
                :label="t('notifications.clear_read_btn')"
                icon="pi pi-trash"
                severity="danger"
                outlined
                size="small"
                :disabled="authStore.isImpersonating"
                data-testid="clear-read-btn"
                @click="handleClearRead"
              />
            </div>
          </div>

          <div v-if="!ntfLoading && ntfItems.length === 0" class="empty-box" data-testid="notifications-empty">
            <i class="pi pi-bell-slash" />
            <span>{{ ntfUnreadOnly ? t('notifications.empty_unread') : t('notifications.empty_all') }}</span>
          </div>

          <div v-else class="ntf-list">
            <div
              v-for="item in ntfItems"
              :key="item.id"
              class="ntf-row"
              :class="{ unread: !item.read }"
              data-testid="notification-row"
            >
              <div class="ntf-row-main" @click="handleOpenNotificationTarget(item)">
                <div class="ntf-row-top">
                  <span v-if="!item.read" class="unread-dot" />
                  <Tag :value="notificationTypeLabel(item.type)" :severity="notificationTypeSeverity(item.type)" />
                  <strong class="ntf-title">{{ item.title }}</strong>
                  <small class="muted-text">{{ formatDateTime(item.create_date) }}</small>
                </div>
                <div v-if="item.sender_display" class="ntf-meta">
                  {{ t('notifications.from_sender', { sender: item.sender_display }) }}
                </div>
                <p v-if="item.message" class="ntf-message">{{ item.message }}</p>
              </div>
              <div class="ntf-row-actions">
                <Button
                  v-if="!item.read"
                  icon="pi pi-check"
                  severity="secondary"
                  text
                  rounded
                  size="small"
                  :title="t('notifications.mark_read')"
                  :disabled="authStore.isImpersonating"
                  @click.stop="handleMarkRead(item)"
                />
                <Button
                  icon="pi pi-trash"
                  severity="danger"
                  text
                  rounded
                  size="small"
                  :title="t('delete')"
                  :disabled="authStore.isImpersonating"
                  @click.stop="handleDeleteOne(item)"
                />
              </div>
            </div>
          </div>

          <Paginator
            v-if="ntfTotal > 0"
            :rows="ntfPageSize"
            :first="(ntfPage - 1) * ntfPageSize"
            :total-records="ntfTotal"
            :rows-per-page-options="[10, 20, 50]"
            @page="onNtfPage"
          />
        </TabPanel>

        <!-- Tab 2: System Announcements History -->
        <TabPanel value="announcements">
          <div v-if="!histLoading && histItems.length === 0" class="empty-box" data-testid="announcements-history-empty">
            <i class="pi pi-megaphone" />
            <span>{{ t('announcements.empty_history') }}</span>
          </div>

          <div v-else class="ann-history-list">
            <div v-for="ann in histItems" :key="ann.id" class="ann-card" data-testid="announcement-history-card">
              <div class="ann-card-header">
                <div class="ann-badges">
                  <Tag :value="levelLabel(ann.level)" :severity="levelSeverity(ann.level)" />
                  <Tag :value="statusLabel(ann.status)" :severity="statusSeverity(ann.status)" />
                  <Tag v-if="ann.dismissed" :value="t('announcements.dismissed_badge')" severity="secondary" />
                  <Tag
                    v-if="ann.scope === 'ALL'"
                    :value="t('announcements.scope_all')"
                    severity="contrast"
                  />
                  <Tag
                    v-for="g in (ann.target_groups || [])"
                    :key="g.id"
                    :value="groupNameForLocale(g)"
                    severity="secondary"
                  />
                </div>
                <small class="muted-text">{{ formatDateTime(ann.create_date) }}</small>
              </div>
              <h3 class="ann-card-title">{{ ann.title }}</h3>
              <div class="ann-markdown-body" v-html="renderSafeMarkdown(ann.content)" />
              <div class="ann-card-footer">
                <small class="muted-text">{{ t('announcements.published_by', { author: ann.creator_display || '-' }) }}</small>
                <Button
                  :label="t('announcements.view_detail')"
                  icon="pi pi-eye"
                  size="small"
                  severity="secondary"
                  outlined
                  @click="openAnnouncementDetail(ann)"
                />
              </div>
            </div>
          </div>

          <Paginator
            v-if="histTotal > 0"
            :rows="histPageSize"
            :first="(histPage - 1) * histPageSize"
            :total-records="histTotal"
            :rows-per-page-options="[10, 20, 50]"
            @page="onHistPage"
          />
        </TabPanel>

        <!-- Tab 3: Announcement Management (ADMIN & Department Managers) -->
        <TabPanel v-if="workspaceStore.canManageAnnouncements" value="manage">
          <div class="tab-toolbar">
            <div class="toolbar-left">
              <Button
                :label="t('announcements.new_btn')"
                icon="pi pi-plus"
                size="small"
                :disabled="authStore.isImpersonating"
                data-testid="announcement-create-btn"
                @click="openCreateDialog"
              />
              <label class="inline-check">
                <Checkbox v-model="mgmtIncludeDisabled" binary input-id="ann-include-disabled" />
                <span>{{ t('announcements.include_disabled') }}</span>
              </label>
            </div>
            <div class="toolbar-right">
              <Button
                icon="pi pi-refresh"
                severity="secondary"
                outlined
                size="small"
                :loading="mgmtLoading"
                @click="loadManageableAnnouncements"
              />
            </div>
          </div>

          <DataTable :value="mgmtItems" size="small" striped-rows data-testid="announcements-manage-table">
            <template #empty>{{ t('announcements.empty_manage') }}</template>
            <Column :header="t('announcements.col_level')" style="width: 95px">
              <template #body="{ data }">
                <Tag :value="levelLabel(data.level)" :severity="levelSeverity(data.level)" />
              </template>
            </Column>
            <Column field="title" :header="t('announcements.col_title')">
              <template #body="{ data }">
                <div class="mgmt-title-cell">
                  <strong>{{ data.title }}</strong>
                  <Tag v-if="data.show_on_login" :value="t('announcements.login_page_badge')" severity="info" />
                </div>
              </template>
            </Column>
            <Column :header="t('announcements.col_scope')" style="width: 210px">
              <template #body="{ data }">
                <div class="ann-badges">
                  <Tag v-if="data.scope === 'ALL'" :value="t('announcements.scope_all')" severity="contrast" />
                  <Tag
                    v-for="g in (data.target_groups || [])"
                    :key="g.id"
                    :value="groupNameForLocale(g)"
                    severity="secondary"
                  />
                </div>
              </template>
            </Column>
            <Column :header="t('announcements.col_status')" style="width: 105px">
              <template #body="{ data }">
                <Tag :value="statusLabel(data.status)" :severity="statusSeverity(data.status)" />
              </template>
            </Column>
            <Column :header="t('announcements.col_schedule')" style="width: 210px">
              <template #body="{ data }">
                <small class="muted-text">
                  {{ data.start_date ? formatDateTime(data.start_date) : t('announcements.immediate') }}
                  ~
                  {{ data.end_date ? formatDateTime(data.end_date) : t('announcements.no_expiry') }}
                </small>
              </template>
            </Column>
            <Column :header="t('announcements.col_actions')" style="width: 150px">
              <template #body="{ data }">
                <div class="action-btns">
                  <Button
                    icon="pi pi-pencil"
                    severity="secondary"
                    text
                    rounded
                    size="small"
                    :title="t('edit')"
                    :disabled="authStore.isImpersonating || data.editable === false"
                    @click="openEditDialog(data)"
                  />
                  <Button
                    :icon="data.enabled ? 'pi pi-pause' : 'pi pi-play'"
                    :severity="data.enabled ? 'warn' : 'success'"
                    text
                    rounded
                    size="small"
                    :title="data.enabled ? t('announcements.disable_btn') : t('announcements.enable_btn')"
                    :disabled="authStore.isImpersonating || data.editable === false"
                    @click="handleToggleEnabled(data)"
                  />
                  <Button
                    icon="pi pi-trash"
                    severity="danger"
                    text
                    rounded
                    size="small"
                    :title="t('delete')"
                    :disabled="authStore.isImpersonating || data.editable === false"
                    @click="handleDeleteAnnouncement(data)"
                  />
                </div>
              </template>
            </Column>
          </DataTable>

          <Paginator
            v-if="mgmtTotal > 0"
            :rows="mgmtPageSize"
            :first="(mgmtPage - 1) * mgmtPageSize"
            :total-records="mgmtTotal"
            :rows-per-page-options="[10, 20, 50]"
            @page="onMgmtPage"
          />
        </TabPanel>
      </TabPanels>
    </Tabs>

    <!-- Announcement Detail Modal -->
    <Dialog
      v-model:visible="detailDialogVisible"
      modal
      :header="detailAnnouncement?.title || ''"
      :style="{ width: '600px', maxWidth: '94vw' }"
    >
      <div v-if="detailAnnouncement" class="detail-body">
        <div class="ann-badges">
          <Tag :value="levelLabel(detailAnnouncement.level)" :severity="levelSeverity(detailAnnouncement.level)" />
          <Tag :value="statusLabel(detailAnnouncement.status)" :severity="statusSeverity(detailAnnouncement.status)" />
          <Tag v-if="detailAnnouncement.scope === 'ALL'" :value="t('announcements.scope_all')" severity="contrast" />
          <Tag
            v-for="g in (detailAnnouncement.target_groups || [])"
            :key="g.id"
            :value="groupNameForLocale(g)"
            severity="secondary"
          />
        </div>
        <div class="ann-markdown-body detail-markdown" v-html="renderedDetailHtml" />
        <small class="muted-text">
          {{ t('announcements.published_by', { author: detailAnnouncement.creator_display || '-' }) }}
          · {{ formatDateTime(detailAnnouncement.create_date) }}
        </small>
      </div>
      <template #footer>
        <Button
          v-if="detailAnnouncement && !detailAnnouncement.dismissed && detailAnnouncement.active_now"
          :label="t('announcements.dismiss_banner_btn')"
          icon="pi pi-check"
          severity="secondary"
          outlined
          :disabled="authStore.isImpersonating"
          @click="handleDismissFromDetail"
        />
        <Button :label="t('close')" @click="detailDialogVisible = false" />
      </template>
    </Dialog>

    <!-- Create / Edit Announcement Dialog -->
    <Dialog
      v-model:visible="editorVisible"
      modal
      :header="editingId ? t('announcements.edit_dialog_title') : t('announcements.create_dialog_title')"
      :style="{ width: '640px', maxWidth: '95vw' }"
    >
      <div class="dialog-form" data-testid="announcement-editor-dialog">
        <Message v-if="formError" severity="error" :closable="false">{{ formError }}</Message>

        <div class="field-group">
          <div class="label-row">
            <label for="ann-title-input">{{ t('announcements.field_title') }}</label>
            <small class="muted-text">{{ formTitle.length }} / 200</small>
          </div>
          <InputText
            id="ann-title-input"
            v-model="formTitle"
            maxlength="200"
            fluid
            data-testid="announcement-title-input"
          />
        </div>

        <div class="two-col">
          <div class="field-group">
            <label>{{ t('announcements.field_level') }}</label>
            <Select
              v-model="formLevel"
              :options="levelOptions"
              option-label="label"
              option-value="value"
              fluid
            />
          </div>

          <div class="field-group">
            <label>{{ t('announcements.field_scope') }}</label>
            <Select
              v-model="formScope"
              :options="scopeOptions"
              option-label="label"
              option-value="value"
              :disabled="!canPublishAll"
              fluid
            />
          </div>
        </div>

        <div v-if="formScope === 'GROUPS'" class="field-group">
          <label>{{ t('announcements.field_target_groups') }}</label>
          <MultiSelect
            v-model="formGroupIds"
            :options="localizedManageableGroupOptions"
            option-label="label"
            option-value="id"
            filter
            display="chip"
            fluid
            :placeholder="t('announcements.select_groups_placeholder')"
            data-testid="announcement-groups-select"
          />
        </div>

        <div class="check-row">
          <label v-if="canPublishAll && formScope === 'ALL'" class="inline-check">
            <Checkbox v-model="formShowOnLogin" binary input-id="ann-show-login" data-testid="announcement-show-login-cb" />
            <span>{{ t('announcements.field_show_on_login') }}</span>
          </label>
          <label class="inline-check">
            <Checkbox v-model="formEnabled" binary input-id="ann-enabled" />
            <span>{{ t('announcements.field_enabled') }}</span>
          </label>
        </div>

        <div class="two-col">
          <div class="field-group">
            <label for="ann-start-input">{{ t('announcements.field_start_date') }}</label>
            <input id="ann-start-input" v-model="formStartLocal" type="datetime-local" class="native-dt-input" />
          </div>
          <div class="field-group">
            <label for="ann-end-input">{{ t('announcements.field_end_date') }}</label>
            <input id="ann-end-input" v-model="formEndLocal" type="datetime-local" class="native-dt-input" />
          </div>
        </div>

        <div class="field-group">
          <div class="label-row">
            <label for="ann-content-input">{{ t('announcements.field_content') }}</label>
            <div class="content-tools">
              <small class="muted-text">{{ formContent.length }} / 4000</small>
              <Button
                type="button"
                size="small"
                severity="secondary"
                text
                :label="showMarkdownPreview ? t('announcements.hide_preview') : t('announcements.show_preview')"
                @click="showMarkdownPreview = !showMarkdownPreview"
              />
            </div>
          </div>
          <Textarea
            id="ann-content-input"
            v-model="formContent"
            rows="5"
            maxlength="4000"
            fluid
            :placeholder="t('announcements.content_markdown_hint')"
            data-testid="announcement-content-input"
          />
          <div v-if="showMarkdownPreview" class="md-preview-box ann-markdown-body" v-html="renderedPreviewHtml" />
        </div>
      </div>

      <template #footer>
        <Button :label="t('cancel')" severity="secondary" outlined :disabled="formSaving" @click="editorVisible = false" />
        <Button
          :label="t('save')"
          icon="pi pi-check"
          :loading="formSaving"
          data-testid="announcement-save-btn"
          @click="handleSaveAnnouncement"
        />
      </template>
    </Dialog>
  </div>
</template>

<style scoped>
.ntf-center {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.center-header h1 {
  margin: 0;
  font-size: 1.4rem;
  display: flex;
  align-items: center;
  gap: 8px;
}

.tab-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}

.toolbar-left,
.toolbar-right,
.action-btns,
.ann-badges,
.check-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.inline-check {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  cursor: pointer;
  font-size: 0.9rem;
}

.empty-box {
  padding: 40px 16px;
  text-align: center;
  color: var(--fbv-text-muted);
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
}

.empty-box i {
  font-size: 2rem;
}

.ntf-list,
.ann-history-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.ntf-row {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 14px;
  border: 1px solid var(--fbv-border);
  border-radius: 8px;
  background: var(--fbv-surface);
  transition: background-color 0.15s;
}

.ntf-row.unread {
  border-left: 4px solid var(--p-primary-color);
  background: color-mix(in srgb, var(--p-primary-color) 6%, var(--fbv-surface));
}

.ntf-row-main {
  flex: 1;
  min-width: 0;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.ntf-row-top {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.unread-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--p-red-500, #ef4444);
  flex-shrink: 0;
}

.ntf-title {
  font-size: 0.96rem;
}

.ntf-meta,
.muted-text {
  color: var(--fbv-text-muted);
  font-size: 0.84rem;
}

.ntf-message {
  margin: 4px 0 0;
  white-space: pre-wrap;
  word-break: break-word;
  font-size: 0.9rem;
}

.ntf-row-actions {
  display: flex;
  align-items: center;
  gap: 2px;
}

.ann-card {
  border: 1px solid var(--fbv-border);
  border-radius: 10px;
  padding: 14px 16px;
  background: var(--fbv-surface);
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.ann-card-header,
.ann-card-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.ann-card-title {
  margin: 0;
  font-size: 1.05rem;
}

.ann-markdown-body :deep(p) {
  margin: 0 0 6px;
  line-height: 1.5;
}

.ann-markdown-body :deep(p:last-child) {
  margin-bottom: 0;
}

.ann-markdown-body :deep(ul),
.ann-markdown-body :deep(ol) {
  margin: 4px 0 8px;
  padding-left: 20px;
}

.ann-markdown-body :deep(code) {
  background: var(--fbv-surface-alt);
  padding: 1px 5px;
  border-radius: 4px;
  font-size: 0.85em;
}

.ann-markdown-body :deep(a) {
  color: var(--p-primary-color);
  text-decoration: underline;
}

.mgmt-title-cell {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.detail-body,
.dialog-form {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.detail-markdown {
  padding: 12px;
  border-radius: 8px;
  background: var(--fbv-surface-alt);
}

.field-group {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.field-group label {
  font-weight: 600;
  font-size: 0.9rem;
}

.label-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.content-tools {
  display: flex;
  align-items: center;
  gap: 8px;
}

.two-col {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}

.native-dt-input {
  width: 100%;
  padding: 8px 10px;
  border: 1px solid var(--fbv-border);
  border-radius: 6px;
  background: var(--fbv-surface);
  color: var(--fbv-text);
  font-family: inherit;
  font-size: 0.9rem;
}

.md-preview-box {
  border: 1px dashed var(--fbv-border);
  border-radius: 8px;
  padding: 10px 12px;
  background: var(--fbv-surface-alt);
}

@media (max-width: 720px) {
  .two-col {
    grid-template-columns: 1fr;
  }
}
</style>

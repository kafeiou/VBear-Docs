<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { RouterLink, RouterView, useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { useToast } from 'primevue/usetoast'
import Button from 'primevue/button'
import Badge from 'primevue/badge'
import Popover from 'primevue/popover'
import Dialog from 'primevue/dialog'
import Tag from 'primevue/tag'
import InitialSetupDialog from '@/components/InitialSetupDialog.vue'
import AppFooter from '@/components/AppFooter.vue'
import { getActiveLocale, onLocaleChange } from '@/i18n'
import { useAuthStore } from '@/stores/auth'
import { useAppStore } from '@/stores/app'
import { useThemeStore } from '@/stores/theme'
import { useWorkspaceStore } from '@/stores/workspace'
import { extractApiError } from '@/api/client'
import type { EnabledPlugin } from '@/api/plugin'
import {
  listNotifications,
  markAllNotificationsRead,
  markNotificationRead,
  type NotificationItem,
} from '@/api/notification'
import {
  dismissAnnouncement,
  localizeAnnouncementGroupName,
  type AnnouncementItem,
} from '@/api/announcement'
import { formatDateTime } from '@/utils/format'
import { renderSafeMarkdown } from '@/utils/safeMarkdown'

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const toast = useToast()

const authStore = useAuthStore()
const appStore = useAppStore()
const themeStore = useThemeStore()
const workspaceStore = useWorkspaceStore()

const activeLocale = ref(getActiveLocale())
const mobileNavOpen = ref(false)
const revertingImpersonation = ref(false)

watch(
  () => route.fullPath,
  () => {
    mobileNavOpen.value = false
  },
)
const switchingDelegation = ref(false)
const revertingDelegation = ref(false)
const delegationPopover = ref<InstanceType<typeof Popover> | null>(null)
const setupCompletedThisSession = ref(false)
const setupReloadKey = ref(0)

// Bell Popover (latest 10 personal notifications)
const bellPopover = ref<InstanceType<typeof Popover> | null>(null)
const bellLoading = ref(false)
const bellItems = ref<NotificationItem[]>([])

// Single-bar System Announcement Banner
const bannerIndex = ref(0)
const bannerDetailVisible = ref(false)
const bannerDetailTarget = ref<AnnouncementItem | null>(null)
const dismissingBanner = ref(false)

let unbindLocale: (() => void) | null = null
let lastBackupReadOnlyToastAt = 0

function onBackupHeaderDetected() {
  if (!appStore.isBackingUp) {
    appStore.setBackingUp(true)
  }
}

function onBackupReadOnlyBlocked() {
  if (!appStore.isBackingUp) {
    appStore.setBackingUp(true)
  }
  const now = Date.now()
  if (now - lastBackupReadOnlyToastAt < 2500) return
  lastBackupReadOnlyToastAt = now
  toast.add({
    severity: 'warn',
    summary: t('maintenance.backup_readonly_toast_title'),
    detail: t('maintenance.backup_readonly_toast_detail'),
    life: 5000,
  })
}

const currentBannerAnnouncement = computed<AnnouncementItem | null>(() => {
  const list = workspaceStore.activeAnnouncements
  if (!list || list.length === 0) return null
  const idx = Math.min(Math.max(0, bannerIndex.value), list.length - 1)
  return list[idx] || null
})

watch(
  () => workspaceStore.activeAnnouncements.length,
  (len) => {
    if (len === 0) {
      bannerIndex.value = 0
    } else if (bannerIndex.value >= len) {
      bannerIndex.value = len - 1
    }
  },
)

watch(
  () => route.fullPath,
  () => {
    bannerDetailVisible.value = false
    bellPopover.value?.hide()
    delegationPopover.value?.hide()
  },
)

function prevBanner() {
  const len = workspaceStore.activeAnnouncements.length
  if (len <= 1) return
  bannerIndex.value = (bannerIndex.value - 1 + len) % len
}

function nextBanner() {
  const len = workspaceStore.activeAnnouncements.length
  if (len <= 1) return
  bannerIndex.value = (bannerIndex.value + 1) % len
}

function openBannerDetail(ann: AnnouncementItem) {
  bannerDetailTarget.value = ann
  bannerDetailVisible.value = true
}

function bannerLevelLabel(level?: string): string {
  if (level === 'URGENT') return t('announcements.level_urgent')
  if (level === 'WARN') return t('announcements.level_warn')
  return t('announcements.level_info')
}

function bannerLevelSeverity(level?: string): 'danger' | 'warn' | 'info' {
  if (level === 'URGENT') return 'danger'
  if (level === 'WARN') return 'warn'
  return 'info'
}

async function handleDismissBanner(ann: AnnouncementItem) {
  if (authStore.isImpersonating || dismissingBanner.value) return
  dismissingBanner.value = true
  try {
    await dismissAnnouncement(ann.id)
    workspaceStore.activeAnnouncements = workspaceStore.activeAnnouncements.filter((a) => a.id !== ann.id)
    if (bannerDetailTarget.value?.id === ann.id) {
      bannerDetailVisible.value = false
    }
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('announcements.tab_history'),
      detail: extractApiError(err).message,
      life: 4000,
    })
  } finally {
    dismissingBanner.value = false
  }
}

async function toggleBellPopover(event: Event) {
  bellPopover.value?.toggle(event)
  bellLoading.value = true
  try {
    const res = await listNotifications({ limit: 10, offset: 0 })
    bellItems.value = res.notifications
    workspaceStore.unreadNotificationCount = res.unread_count
  } catch {
    bellItems.value = []
  } finally {
    bellLoading.value = false
  }
}

async function handleBellItemClick(item: NotificationItem) {
  bellPopover.value?.hide()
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
  } else {
    await router.push('/notifications')
  }
}

async function handleBellMarkAllRead() {
  if (authStore.isImpersonating) return
  try {
    await markAllNotificationsRead()
    workspaceStore.unreadNotificationCount = 0
    bellItems.value = bellItems.value.map((n) => ({ ...n, read: true }))
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('notifications.title'),
      detail: extractApiError(err).message,
      life: 4000,
    })
  }
}

function goToNotificationsCenter() {
  bellPopover.value?.hide()
  void router.push('/notifications')
}

const brandBadgeDisplay = computed<{ suffix: string } | null>(() => {
  const name = (themeStore.appName || '').trim()
  if (name === 'VBear' || name === 'FormosaBearV' || name === 'FormosaBear') {
    return { suffix: 'Bear' }
  }
  if (/^V(?:Bear(?:\s|-|$)|熊)/.test(name)) {
    return { suffix: name.slice(1) }
  }
  return null
})

const impersonatorDisplay = computed(() => {
  const imp = authStore.user.impersonator
  if (!imp) return 'admin'
  if (typeof imp === 'string') return imp
  return imp.name && imp.name.trim() ? `${imp.name.trim()} (${imp.username})` : imp.username
})

const delegateActorDisplay = computed(() => {
  const actor = authStore.delegateActor
  if (!actor) return ''
  return actor.name && actor.name.trim()
    ? `${actor.name.trim()} (${actor.username || ''})`
    : (actor.username || '')
})

function onDelegationExpired() {
  toast.add({
    severity: 'warn',
    summary: t('delegation.expired_title'),
    detail: t('delegation.expired_notice'),
    life: 6000,
  })
}

function toggleDelegationPopover(event: Event) {
  delegationPopover.value?.toggle(event)
  void authStore.loadAvailableDelegations()
}

async function handleSwitchDelegation(principalUsername: string) {
  if (switchingDelegation.value) return
  switchingDelegation.value = true
  delegationPopover.value?.hide()
  try {
    if (route.name !== 'tagadmin') {
      await router.replace({ name: 'tagadmin' })
    }
    await authStore.switchDelegation(principalUsername)
    await Promise.allSettled([
      workspaceStore.refreshWorkflowBadge(),
      workspaceStore.refreshNotificationsAndAnnouncements(),
      workspaceStore.refreshEnabledPlugins(),
    ])
    setupReloadKey.value += 1
    toast.add({
      severity: 'info',
      summary: t('delegation.switched_title'),
      detail: t('delegation.switched_detail', { principal: authStore.displayName }),
      life: 4000,
    })
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('delegation.switch_error_title'),
      detail: extractApiError(err).message,
      life: 5000,
    })
  } finally {
    switchingDelegation.value = false
  }
}

async function handleRevertDelegation() {
  if (revertingDelegation.value) return
  revertingDelegation.value = true
  try {
    if (route.name !== 'tagadmin') {
      await router.replace({ name: 'tagadmin' })
    }
    await authStore.revertDelegation()
    await Promise.allSettled([
      workspaceStore.refreshWorkflowBadge(),
      workspaceStore.refreshNotificationsAndAnnouncements(),
      workspaceStore.refreshEnabledPlugins(),
    ])
    setupReloadKey.value += 1
    toast.add({
      severity: 'success',
      summary: t('delegation.reverted_title'),
      detail: t('delegation.reverted_detail', { user: authStore.displayName }),
      life: 4000,
    })
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('delegation.revert_error_title'),
      detail: extractApiError(err).message,
      life: 5000,
    })
  } finally {
    revertingDelegation.value = false
  }
}

const showInitialSetup = computed(
  () =>
    !setupCompletedThisSession.value
    && authStore.isAdmin
    && appStore.needsInitialSetup,
)

function pluginDisplayName(plugin: EnabledPlugin): string {
  const dn = plugin.nav_label_i18n || plugin.display_names
  if (dn && typeof dn === 'object') {
    const loc = activeLocale.value
    if (dn[loc]?.trim()) return dn[loc].trim()
    const prefix = loc.split('_')[0]
    if (dn[prefix]?.trim()) return dn[prefix].trim()
    if (dn.en?.trim()) return dn.en.trim()
  }
  return plugin.nav_label || plugin.name || plugin.id
}

function isNavActive(prefix: string): boolean {
  return route.path === prefix || route.path.startsWith(prefix + '/')
}

onMounted(async () => {
  unbindLocale = onLocaleChange((loc) => {
    activeLocale.value = loc
  })
  window.addEventListener('vbear:backing-up', onBackupHeaderDetected)
  window.addEventListener('vbear:backup-readonly', onBackupReadOnlyBlocked)
  window.addEventListener('vbear:delegation-expired', onDelegationExpired)
  await appStore.refresh()
  if (authStore.isAuthenticated) {
    await Promise.all([
      workspaceStore.refreshWorkflowBadge(),
      workspaceStore.refreshNotificationsAndAnnouncements(),
      workspaceStore.refreshEnabledPlugins(),
      authStore.loadAvailableDelegations(),
    ])
    workspaceStore.startPolling()
  }
})

onUnmounted(() => {
  if (unbindLocale) unbindLocale()
  window.removeEventListener('vbear:backing-up', onBackupHeaderDetected)
  window.removeEventListener('vbear:backup-readonly', onBackupReadOnlyBlocked)
  window.removeEventListener('vbear:delegation-expired', onDelegationExpired)
  workspaceStore.reset()
})

async function handleLogout() {
  workspaceStore.reset()
  await authStore.logout()
  await router.replace({ name: 'login' })
}

async function handleSetupCompleted() {
  setupCompletedThisSession.value = true
  activeLocale.value = getActiveLocale()
  await Promise.all([
    appStore.refresh(),
    workspaceStore.refreshWorkflowBadge(),
    workspaceStore.refreshNotificationsAndAnnouncements(),
    workspaceStore.refreshEnabledPlugins(),
  ])
  setupReloadKey.value += 1
  toast.add({
    severity: 'success',
    summary: t('ok'),
    detail: t('settings.config.initial_setup_title'),
    life: 4000,
  })
}

async function handleRevertImpersonation() {
  if (revertingImpersonation.value) return
  revertingImpersonation.value = true
  try {
    await authStore.revertImpersonation()
    await Promise.allSettled([
      workspaceStore.refreshWorkflowBadge(),
      workspaceStore.refreshNotificationsAndAnnouncements(),
      workspaceStore.refreshEnabledPlugins(),
    ])
    await router.replace({ name: 'settings-user' })
  } catch (err) {
    const info = extractApiError(err)
    toast.add({
      severity: 'error',
      summary: t('impersonation.revert_error_title'),
      detail: info.message || t('impersonation.revert_error_message'),
      life: 6000,
    })
  } finally {
    revertingImpersonation.value = false
  }
}
</script>

<template>
  <div class="app-shell">
    <!-- Top Navigation Bar (VBear Layout) -->
    <header class="app-navbar" :class="{ 'mobile-open': mobileNavOpen }">
      <div class="nav-left">
        <RouterLink to="/tagadmin" class="nav-brand" data-testid="nav-brand">
          <img :src="'api/theme/image/logo?v=4.0.0'" alt="Logo" class="nav-logo" />
          <span v-if="brandBadgeDisplay" class="nav-brand-wordmark">
            <span class="brand-v-badge">V</span><span class="brand-bear">{{ brandBadgeDisplay.suffix }}</span>
          </span>
          <span v-else class="nav-brand-custom">{{ themeStore.appName }}</span>
        </RouterLink>

        <button
          type="button"
          class="nav-item nav-btn mobile-nav-toggle"
          :aria-expanded="mobileNavOpen"
          aria-label="Toggle navigation"
          data-testid="mobile-nav-toggle"
          @click="mobileNavOpen = !mobileNavOpen"
        >
          <i :class="mobileNavOpen ? 'pi pi-times' : 'pi pi-bars'" />
        </button>

        <nav class="nav-links" aria-label="Main navigation">
          <RouterLink to="/tagadmin" class="nav-item" :class="{ active: isNavActive('/tagadmin') }">
            <i class="pi pi-tags" />
            <span>{{ t('index.nav_tag_management') }}</span>
          </RouterLink>

          <RouterLink to="/document" class="nav-item" :class="{ active: isNavActive('/document') }">
            <i class="pi pi-search" />
            <span>{{ t('index.nav_documents') }}</span>
          </RouterLink>

          <RouterLink to="/workflow" class="nav-item" :class="{ active: isNavActive('/workflow') }">
            <i class="pi pi-sitemap" />
            <span>{{ t('index.nav_workflow') }}</span>
            <Badge
              v-if="workspaceStore.totalWorkflowBadgeCount > 0"
              :value="workspaceStore.totalWorkflowBadgeCount"
              severity="danger"
              size="small"
            />
          </RouterLink>

          <RouterLink to="/user" class="nav-item" :class="{ active: isNavActive('/user') || isNavActive('/group') }">
            <i class="pi pi-users" />
            <span>{{ t('index.nav_users_groups') }}</span>
          </RouterLink>

          <RouterLink
            v-for="p in workspaceStore.enabledPlugins"
            :key="p.id"
            :to="`/plugin/${p.id}`"
            class="nav-item"
            :class="{ active: route.path === `/plugin/${p.id}` }"
          >
            <i class="pi pi-box" />
            <span>{{ pluginDisplayName(p) }}</span>
          </RouterLink>
        </nav>
      </div>

      <div class="nav-right">
        <!-- Font Size Controls (A- / 100% / A+) -->
        <div class="font-controls" data-testid="font-size-controls">
          <button
            type="button"
            class="font-btn"
            :disabled="themeStore.fontSize <= themeStore.MIN_FONT_SIZE"
            :title="t('index.font_decrease')"
            data-testid="font-decrease-btn"
            @click="themeStore.changeFontSize(-1)"
          >
            A-
          </button>
          <button
            type="button"
            class="font-btn font-btn-mid"
            :title="t('index.font_reset')"
            data-testid="font-reset-btn"
            @click="themeStore.resetFontSize()"
          >
            {{ themeStore.fontScalePercent }}%
          </button>
          <button
            type="button"
            class="font-btn"
            :disabled="themeStore.fontSize >= themeStore.MAX_FONT_SIZE"
            :title="t('index.font_increase')"
            data-testid="font-increase-btn"
            @click="themeStore.changeFontSize(1)"
          >
            A+
          </button>
        </div>

        <!-- Delegation Switcher (Visible only when user has active incoming delegations) -->
        <button
          v-if="!authStore.isDelegating && !authStore.isImpersonating && !authStore.isAdmin && authStore.availableDelegations.length > 0"
          type="button"
          class="nav-item nav-btn delegation-trigger"
          :title="t('delegation.nav_switch_tooltip')"
          data-testid="nav-delegation-switcher"
          @click="toggleDelegationPopover"
        >
          <i class="pi pi-user-edit" />
          <span class="nav-label-desktop">{{ t('delegation.nav_switch_label') }}</span>
          <Badge
            :value="authStore.availableDelegations.length"
            severity="info"
            size="small"
          />
        </button>

        <!-- Notification Bell (Personal In-App Notifications) -->
        <button
          type="button"
          class="nav-item nav-btn bell-trigger"
          :class="{ active: isNavActive('/notifications') }"
          :title="t('notifications.title')"
          data-testid="nav-notification-bell"
          @click="toggleBellPopover"
        >
          <i class="pi pi-bell" />
          <Badge
            v-if="workspaceStore.unreadNotificationCount > 0"
            :value="workspaceStore.unreadNotificationCount > 99 ? '99+' : workspaceStore.unreadNotificationCount"
            severity="danger"
            size="small"
            data-testid="nav-notification-badge"
          />
        </button>

        <button
          type="button"
          class="nav-item nav-btn"
          data-testid="theme-toggle-btn"
          @click="themeStore.toggleDarkMode()"
        >
          <i :class="themeStore.isDark ? 'pi pi-sun' : 'pi pi-moon'" />
          <span class="nav-label-desktop">{{ themeStore.isDark ? t('index.theme_light') : t('index.theme_dark') }}</span>
        </button>

        <RouterLink
          to="/settings"
          class="nav-item"
          v-tooltip.bottom="`${authStore.user.username || ''} (${authStore.displayName})`"
        >
          <i class="pi pi-user" />
          <span>{{ authStore.displayName }}</span>
        </RouterLink>

        <RouterLink to="/settings" class="nav-item" :class="{ active: isNavActive('/settings') }">
          <i class="pi pi-cog" />
          <span>{{ t('index.nav_settings') }}</span>
        </RouterLink>

        <button
          type="button"
          class="nav-item nav-btn"
          data-testid="logout-btn"
          @click="handleLogout"
        >
          <i class="pi pi-power-off" />
          <span class="nav-label-desktop">{{ t('index.logout') }}</span>
        </button>
      </div>
    </header>

    <!-- User Delegation Banner (Visually distinct from Admin Impersonation) -->
    <div v-if="authStore.isDelegating" class="fbv-delegation-banner" data-testid="delegation-banner">
      <div class="delegation-banner-left">
        <i class="pi pi-user-edit" />
        <span>
          {{ t('delegation.banner_text', {
            principal: authStore.displayName,
            actor: delegateActorDisplay,
          }) }}
        </span>
        <span v-if="authStore.delegationEndDate" class="delegation-banner-until">
          · {{ t('delegation.banner_until', { date: formatDateTime(authStore.delegationEndDate) }) }}
        </span>
      </div>
      <Button
        :label="t('delegation.revert_btn')"
        icon="pi pi-replay"
        size="small"
        severity="contrast"
        :loading="revertingDelegation"
        data-testid="delegation-revert-btn"
        @click="handleRevertDelegation"
      />
    </div>

    <!-- Admin Impersonation Banner -->
    <div v-if="authStore.isImpersonating" class="fbv-impersonation-banner" data-testid="impersonation-banner">
      <i class="pi pi-eye" />
      <span>
        {{ t('impersonation.banner_text', {
          target: authStore.displayName,
          admin: impersonatorDisplay,
        }) }}
      </span>
      <Button
        :label="t('impersonation.revert_btn')"
        icon="pi pi-replay"
        size="small"
        severity="contrast"
        :loading="revertingImpersonation"
        @click="handleRevertImpersonation"
      />
    </div>

    <!-- Full Backup Maintenance Read-Only Banner (Unclosable, Auto-clears on finish) -->
    <div
      v-if="appStore.isBackingUp"
      class="fbv-backup-readonly-banner"
      :class="{ 'is-dark': themeStore.isDark }"
      data-testid="backup-readonly-banner"
    >
      <div class="backup-banner-left">
        <i class="pi pi-spin pi-spinner" />
        <strong>{{ t('maintenance.backup_readonly_banner') }}</strong>
      </div>
      <div class="backup-banner-right">
        <Button
          v-if="route.path !== '/settings/backup'"
          :label="t('maintenance.backup_view_progress_btn')"
          icon="pi pi-database"
          size="small"
          severity="contrast"
          data-testid="backup-banner-progress-btn"
          @click="router.push('/settings/backup')"
        />
      </div>
    </div>

    <!-- Single-Bar System Announcement Banner (Urgent > Warn > Info) -->
    <div
      v-if="currentBannerAnnouncement"
      class="fbv-announcement-banner"
      :class="[`level-${currentBannerAnnouncement.level.toLowerCase()}`, { 'is-dark': themeStore.isDark }]"
      data-testid="system-announcement-banner"
    >
      <div class="ann-banner-left">
        <Tag
          :value="bannerLevelLabel(currentBannerAnnouncement.level)"
          :severity="bannerLevelSeverity(currentBannerAnnouncement.level)"
        />
        <strong class="ann-banner-title" @click="openBannerDetail(currentBannerAnnouncement)">
          {{ currentBannerAnnouncement.title }}
        </strong>
      </div>
      <div class="ann-banner-right">
        <Button
          :label="t('announcements.view_detail')"
          size="small"
          severity="secondary"
          text
          class="ann-banner-action"
          data-testid="announcement-banner-detail-btn"
          @click="openBannerDetail(currentBannerAnnouncement)"
        />
        <span v-if="workspaceStore.activeAnnouncements.length > 1" class="ann-banner-pager">
          <button type="button" class="ann-icon-btn" :title="t('announcements.prev_banner')" @click="prevBanner">
            <i class="pi pi-chevron-left" />
          </button>
          <span>{{ bannerIndex + 1 }} / {{ workspaceStore.activeAnnouncements.length }}</span>
          <button type="button" class="ann-icon-btn" :title="t('announcements.next_banner')" @click="nextBanner">
            <i class="pi pi-chevron-right" />
          </button>
        </span>
        <button
          type="button"
          class="ann-icon-btn"
          :disabled="authStore.isImpersonating || dismissingBanner"
          :title="authStore.isImpersonating ? t('notifications.impersonation_readonly_hint') : t('announcements.dismiss_banner_btn')"
          data-testid="announcement-banner-dismiss-btn"
          @click="handleDismissBanner(currentBannerAnnouncement)"
        >
          <i class="pi pi-times" />
        </button>
      </div>
    </div>

    <!-- Delegation Switcher Popover -->
    <Popover ref="delegationPopover">
      <div class="delegation-popover" data-testid="delegation-popover">
        <div class="delegation-popover-head">
          <strong>{{ t('delegation.nav_popover_title') }}</strong>
        </div>
        <div v-if="authStore.availableDelegations.length === 0" class="delegation-popover-empty">
          {{ t('delegation.no_available') }}
        </div>
        <div v-else class="delegation-popover-list">
          <div
            v-for="item in authStore.availableDelegations"
            :key="item.id"
            class="delegation-popover-item"
            :data-testid="`delegation-switch-item-${item.principal_username}`"
          >
            <div class="delegation-popover-info">
              <div class="delegation-popover-name">
                {{ item.principal_name || item.principal_username }}
                <small class="muted">({{ item.principal_username }})</small>
              </div>
              <div v-if="item.end_date" class="delegation-popover-meta">
                {{ t('delegation.banner_until', { date: formatDateTime(item.end_date) }) }}
              </div>
              <div v-if="item.note" class="delegation-popover-note">{{ item.note }}</div>
            </div>
            <Button
              size="small"
              icon="pi pi-sign-in"
              :label="t('delegation.switch_btn')"
              :loading="switchingDelegation"
              :data-testid="`delegation-switch-btn-${item.principal_username}`"
              @click="handleSwitchDelegation(item.principal_username)"
            />
          </div>
        </div>
      </div>
    </Popover>

    <!-- Notification Bell Popover (Latest 10 Personal Notifications) -->
    <Popover ref="bellPopover">
      <div class="bell-popover" data-testid="notification-bell-popover">
        <div class="bell-pop-header">
          <strong>{{ t('notifications.title') }} ({{ workspaceStore.unreadNotificationCount }})</strong>
          <Button
            :label="t('notifications.mark_all_read')"
            size="small"
            text
            :disabled="authStore.isImpersonating || workspaceStore.unreadNotificationCount === 0"
            @click="handleBellMarkAllRead"
          />
        </div>
        <div v-if="bellLoading" class="bell-pop-empty">{{ t('loading') }}</div>
        <div v-else-if="bellItems.length === 0" class="bell-pop-empty">{{ t('notifications.empty_all') }}</div>
        <div v-else class="bell-pop-list">
          <button
            v-for="n in bellItems"
            :key="n.id"
            type="button"
            class="bell-pop-item"
            :class="{ unread: !n.read }"
            data-testid="bell-notification-item"
            @click="handleBellItemClick(n)"
          >
            <div class="bell-item-top">
              <span v-if="!n.read" class="bell-unread-dot" />
              <Tag
                :value="
                  n.type === 'TAG_NOTIFY'
                    ? t('notifications.type_tag')
                    : n.type === 'SHARE_UPLOAD'
                      ? t('notifications.type_share_upload')
                      : t('notifications.type_document')
                "
                :severity="
                  n.type === 'TAG_NOTIFY'
                    ? 'warn'
                    : n.type === 'SHARE_UPLOAD'
                      ? 'success'
                      : 'info'
                "
              />
              <span class="bell-item-title">{{ n.title }}</span>
            </div>
            <div v-if="n.sender_display" class="bell-item-sub">
              {{ t('notifications.from_sender', { sender: n.sender_display }) }} · {{ formatDateTime(n.create_date) }}
            </div>
            <div v-if="n.message" class="bell-item-msg">{{ n.message }}</div>
          </button>
        </div>
        <div class="bell-pop-footer">
          <Button
            :label="t('notifications.view_all_link')"
            icon="pi pi-arrow-right"
            icon-pos="right"
            size="small"
            text
            fluid
            data-testid="bell-view-all-link"
            @click="goToNotificationsCenter"
          />
        </div>
      </div>
    </Popover>

    <!-- Announcement Detail Modal from Top Banner -->
    <Dialog
      v-model:visible="bannerDetailVisible"
      modal
      :header="bannerDetailTarget?.title || ''"
      :style="{ width: '580px', maxWidth: '94vw' }"
    >
      <div v-if="bannerDetailTarget" class="ann-modal-body">
        <div class="ann-modal-tags">
          <Tag
            :value="bannerLevelLabel(bannerDetailTarget.level)"
            :severity="bannerLevelSeverity(bannerDetailTarget.level)"
          />
          <Tag v-if="bannerDetailTarget.scope === 'ALL'" :value="t('announcements.scope_all')" severity="contrast" />
          <Tag
            v-for="g in (bannerDetailTarget.target_groups || [])"
            :key="g.id"
            :value="localizeAnnouncementGroupName(g, activeLocale)"
            severity="secondary"
          />
        </div>
        <div class="ann-modal-md" v-html="renderSafeMarkdown(bannerDetailTarget.content)" />
        <small class="ann-modal-meta">
          {{ t('announcements.published_by', { author: bannerDetailTarget.creator_display || '-' }) }}
          · {{ formatDateTime(bannerDetailTarget.create_date) }}
        </small>
      </div>
      <template #footer>
        <Button
          v-if="bannerDetailTarget"
          :label="t('announcements.dismiss_banner_btn')"
          icon="pi pi-check"
          severity="secondary"
          outlined
          :disabled="authStore.isImpersonating || dismissingBanner"
          @click="handleDismissBanner(bannerDetailTarget)"
        />
        <Button :label="t('close')" @click="bannerDetailVisible = false" />
      </template>
    </Dialog>

    <!-- Main View Content -->
    <main class="app-main">
      <RouterView :key="setupReloadKey" />
    </main>

    <!-- Footer (Quota Warning + 16-Language Switcher + Version) -->
    <AppFooter />

    <!-- Mandatory First-Time Setup Wizard -->
    <InitialSetupDialog
      :visible="showInitialSetup"
      @completed="handleSetupCompleted"
      @logout="handleLogout"
    />
  </div>
</template>

<style scoped>
.app-shell {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
}

.app-navbar {
  background: var(--fbv-navbar-bg);
  border-bottom: 1px solid var(--fbv-navbar-border);
  padding: 0 16px;
  min-height: 54px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  position: sticky;
  top: 0;
  z-index: 100;
}

.nav-left,
.nav-right,
.nav-links {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-wrap: wrap;
}

.nav-brand {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  text-decoration: none;
  margin-right: 12px;
  padding: 4px 2px;
}

.nav-logo {
  height: 2rem;
  width: auto;
  object-fit: contain;
}

.nav-brand-wordmark {
  display: inline-flex;
  align-items: center;
  font-size: 1.08rem;
  line-height: 1;
  white-space: nowrap;
}

.nav-brand-custom {
  font-size: 1.04rem;
  font-weight: 700;
  color: var(--fbv-text-muted);
  white-space: nowrap;
}

.nav-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 7px 10px;
  border-radius: 6px;
  text-decoration: none;
  color: var(--fbv-text-muted);
  font-size: 0.92rem;
  font-weight: 500;
  transition: background-color 0.15s, color 0.15s;
}

.nav-btn {
  background: transparent;
  border: 0;
  cursor: pointer;
  font-family: inherit;
}

.mobile-nav-toggle {
  display: none;
  margin-left: auto;
  padding: 7px 10px;
}

.nav-item:hover {
  background: var(--fbv-surface-alt);
  color: var(--fbv-text);
}

.nav-item.active {
  background: color-mix(in srgb, var(--p-primary-color) 14%, transparent);
  color: var(--p-primary-color);
  font-weight: 600;
}

.font-controls {
  display: inline-flex;
  align-items: center;
  border: 1px solid var(--fbv-border);
  border-radius: 6px;
  overflow: hidden;
  margin-right: 4px;
}

.font-btn {
  background: var(--fbv-surface);
  color: var(--fbv-text);
  border: 0;
  padding: 5px 9px;
  font-size: 0.85rem;
  font-weight: 600;
  cursor: pointer;
  font-family: inherit;
}

.font-btn:hover:not(:disabled) {
  background: var(--fbv-surface-alt);
}

.font-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.font-btn-mid {
  border-left: 1px solid var(--fbv-border);
  border-right: 1px solid var(--fbv-border);
  min-width: 44px;
}

.app-main {
  flex: 1;
  padding: 16px 20px;
  width: 100%;
  max-width: none;
  margin: 0 auto;
}

@media (max-width: 1420px) {
  .app-navbar {
    padding: 0 12px;
    gap: 6px;
  }

  .nav-brand {
    margin-right: 6px;
  }

  .nav-brand-wordmark,
  .nav-brand-custom {
    font-size: 0.98rem;
  }

  .nav-item {
    padding: 6px 8px;
    font-size: 0.87rem;
  }
}

@media (max-width: 1024px) {
  .nav-label-desktop {
    display: none;
  }
}

@media (max-width: 768px) {
  .app-navbar {
    padding: 6px 12px;
    gap: 6px;
    min-height: 50px;
  }

  .nav-left {
    width: 100%;
    justify-content: space-between;
  }

  .mobile-nav-toggle {
    display: inline-flex;
  }

  .app-navbar:not(.mobile-open) .nav-links,
  .app-navbar:not(.mobile-open) .nav-right {
    display: none;
  }

  .app-navbar.mobile-open .nav-links {
    width: 100%;
    flex-direction: column;
    align-items: stretch;
    padding-top: 6px;
    border-top: 1px solid var(--fbv-border);
  }

  .app-navbar.mobile-open .nav-right {
    width: 100%;
    padding: 6px 0 4px;
    border-top: 1px solid var(--fbv-border);
    justify-content: flex-start;
    gap: 6px;
  }

  .app-main {
    padding: 12px;
  }
}

.fbv-backup-readonly-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 9px 18px;
  background: #fef3c7;
  color: #78350f;
  border-bottom: 2px solid #d97706;
  font-size: 0.9rem;
}

.fbv-backup-readonly-banner.is-dark {
  background: #451a03;
  color: #fef3c7;
  border-bottom-color: #f59e0b;
}

.backup-banner-left {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  flex: 1;
}

.backup-banner-right {
  display: flex;
  align-items: center;
  flex-shrink: 0;
}

.fbv-announcement-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 8px 18px;
  border-bottom: 1px solid var(--fbv-border);
  font-size: 0.9rem;
}

.fbv-announcement-banner.level-info {
  background: #eff6ff;
  color: #1e3a8a;
  border-bottom-color: #bfdbfe;
}

.fbv-announcement-banner.level-warn {
  background: #fffbeb;
  color: #78350f;
  border-bottom-color: #fde68a;
}

.fbv-announcement-banner.level-urgent {
  background: #fef2f2;
  color: #991b1b;
  border-bottom-color: #fecaca;
}

.fbv-announcement-banner.is-dark.level-info {
  background: #172554;
  color: #dbeafe;
  border-bottom-color: #1d4ed8;
}

.fbv-announcement-banner.is-dark.level-warn {
  background: #451a03;
  color: #fef3c7;
  border-bottom-color: #b45309;
}

.fbv-announcement-banner.is-dark.level-urgent {
  background: #450a0a;
  color: #fee2e2;
  border-bottom-color: #b91c1c;
}

.fbv-announcement-banner.is-dark :deep(.ann-banner-action) {
  color: inherit;
}

.fbv-announcement-banner.is-dark :deep(.ann-banner-action:hover) {
  background: rgba(255, 255, 255, 0.14);
}

.ann-banner-left {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  flex: 1;
}

.ann-banner-title {
  cursor: pointer;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.ann-banner-title:hover {
  text-decoration: underline;
}

.ann-banner-right {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}

.ann-banner-pager {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 0.82rem;
  font-weight: 600;
}

.ann-icon-btn {
  background: transparent;
  border: 0;
  color: inherit;
  cursor: pointer;
  padding: 4px 6px;
  border-radius: 4px;
  display: inline-flex;
  align-items: center;
}

.ann-icon-btn:hover:not(:disabled) {
  background: rgba(128, 128, 128, 0.18);
}

.ann-icon-btn:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

.bell-popover {
  width: 360px;
  max-width: 90vw;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.fbv-delegation-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 8px 18px;
  background: linear-gradient(90deg, #1e40af 0%, #0f766e 100%);
  color: #ffffff;
  font-size: 0.9rem;
  font-weight: 500;
  border-bottom: 1px solid rgba(255, 255, 255, 0.18);
  flex-wrap: wrap;
}

.delegation-banner-left {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.delegation-banner-until {
  opacity: 0.9;
  font-size: 0.84rem;
}

.delegation-popover {
  width: 340px;
  max-width: 90vw;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.delegation-popover-head {
  padding-bottom: 6px;
  border-bottom: 1px solid var(--fbv-border);
  font-size: 0.92rem;
}

.delegation-popover-empty {
  font-size: 0.86rem;
  color: var(--fbv-text-muted);
  padding: 8px 0;
}

.delegation-popover-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  max-height: 300px;
  overflow-y: auto;
}

.delegation-popover-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px;
  border: 1px solid var(--fbv-border);
  border-radius: 8px;
  background: var(--fbv-surface-alt);
}

.delegation-popover-info {
  min-width: 0;
  flex: 1;
}

.delegation-popover-name {
  font-weight: 600;
  font-size: 0.88rem;
}

.delegation-popover-meta,
.delegation-popover-note {
  font-size: 0.78rem;
  color: var(--fbv-text-muted);
  margin-top: 2px;
}

.bell-pop-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-bottom: 6px;
  border-bottom: 1px solid var(--fbv-border);
}

.bell-pop-empty {
  padding: 20px 8px;
  text-align: center;
  color: var(--fbv-text-muted);
  font-size: 0.88rem;
}

.bell-pop-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
  max-height: 360px;
  overflow-y: auto;
}

.bell-pop-item {
  width: 100%;
  text-align: left;
  background: transparent;
  border: 1px solid transparent;
  border-radius: 6px;
  padding: 8px 10px;
  cursor: pointer;
  color: var(--fbv-text);
  font-family: inherit;
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.bell-pop-item:hover {
  background: var(--fbv-surface-alt);
}

.bell-pop-item.unread {
  background: color-mix(in srgb, var(--p-primary-color) 8%, transparent);
  border-color: color-mix(in srgb, var(--p-primary-color) 25%, transparent);
}

.bell-item-top {
  display: flex;
  align-items: center;
  gap: 6px;
}

.bell-unread-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--p-red-500, #ef4444);
  flex-shrink: 0;
}

.bell-item-title {
  font-weight: 600;
  font-size: 0.88rem;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.bell-item-sub {
  font-size: 0.78rem;
  color: var(--fbv-text-muted);
}

.bell-item-msg {
  font-size: 0.82rem;
  color: var(--fbv-text-muted);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.bell-pop-footer {
  border-top: 1px solid var(--fbv-border);
  padding-top: 6px;
}

.ann-modal-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.ann-modal-tags {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}

.ann-modal-md {
  padding: 12px;
  border-radius: 8px;
  background: var(--fbv-surface-alt);
}

.ann-modal-md :deep(p) {
  margin: 0 0 6px;
  line-height: 1.5;
}

.ann-modal-md :deep(p:last-child) {
  margin-bottom: 0;
}

.ann-modal-md :deep(ul),
.ann-modal-md :deep(ol) {
  margin: 4px 0 8px;
  padding-left: 20px;
}

.ann-modal-md :deep(code) {
  background: var(--fbv-surface);
  border: 1px solid var(--fbv-border);
  padding: 1px 5px;
  border-radius: 4px;
  font-size: 0.85em;
}

.ann-modal-md :deep(a) {
  color: var(--p-primary-color);
  text-decoration: underline;
}

.ann-modal-meta {
  color: var(--fbv-text-muted);
}
</style>

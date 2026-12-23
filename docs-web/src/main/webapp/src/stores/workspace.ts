import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { fetchEnabledPlugins, fetchWorkflowSummary, type EnabledPlugin } from '@/api/plugin'
import { getNotificationSummary } from '@/api/notification'
import { getActiveAnnouncements, type AnnouncementItem } from '@/api/announcement'

export const useWorkspaceStore = defineStore('workspace', () => {
  const pendingWorkflowCount = ref(0)
  const unassignedWorkflowCount = ref(0)
  const unreadNotificationCount = ref(0)
  const canManageAnnouncements = ref(false)
  const activeAnnouncements = ref<AnnouncementItem[]>([])
  const enabledPlugins = ref<EnabledPlugin[]>([])
  let pollTimer: ReturnType<typeof setInterval> | null = null

  const totalWorkflowBadgeCount = computed(
    () => pendingWorkflowCount.value + unassignedWorkflowCount.value,
  )

  async function refreshWorkflowBadge(): Promise<void> {
    try {
      const res = await fetchWorkflowSummary()
      pendingWorkflowCount.value = res.pending_count
      unassignedWorkflowCount.value = res.unassigned_count
    } catch {
      // Ignore transient polling errors
    }
  }

  async function refreshNotificationsAndAnnouncements(): Promise<void> {
    try {
      const [summary, announcements] = await Promise.all([
        getNotificationSummary(),
        getActiveAnnouncements(),
      ])
      unreadNotificationCount.value = summary.unread_count
      canManageAnnouncements.value = summary.can_manage_announcements
      activeAnnouncements.value = announcements
    } catch {
      // Ignore transient polling errors
    }
  }

  async function refreshEnabledPlugins(): Promise<void> {
    try {
      enabledPlugins.value = await fetchEnabledPlugins()
    } catch {
      enabledPlugins.value = []
    }
  }

  function startPolling() {
    if (pollTimer) return
    pollTimer = setInterval(() => {
      void refreshWorkflowBadge()
      void refreshNotificationsAndAnnouncements()
    }, 60_000)
  }

  function reset() {
    pendingWorkflowCount.value = 0
    unassignedWorkflowCount.value = 0
    unreadNotificationCount.value = 0
    canManageAnnouncements.value = false
    activeAnnouncements.value = []
    enabledPlugins.value = []
    if (pollTimer) {
      clearInterval(pollTimer)
      pollTimer = null
    }
  }

  return {
    pendingWorkflowCount,
    unassignedWorkflowCount,
    totalWorkflowBadgeCount,
    unreadNotificationCount,
    canManageAnnouncements,
    activeAnnouncements,
    enabledPlugins,
    refreshWorkflowBadge,
    refreshNotificationsAndAnnouncements,
    refreshEnabledPlugins,
    startPolling,
    reset,
  }
})

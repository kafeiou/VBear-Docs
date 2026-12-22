import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { fetchAppInfo, type AppInfo, type ReindexingStatus } from '@/api/app'

export const useAppStore = defineStore('app', () => {
  const info = ref<AppInfo | null>(null)
  const loaded = ref(false)
  const unavailable = ref(false)
  let reindexPollTimer: ReturnType<typeof setInterval> | null = null

  const isRestoring = computed(() => Boolean(info.value?.restoring))
  const isBackingUp = computed(() => Boolean(info.value?.backing_up))
  const isReindexing = computed(() => Boolean(info.value?.reindexing?.running))
  const isStartupMaintenance = computed(() => Boolean(info.value?.reindexing?.startup_maintenance))
  const needsInitialSetup = computed(
    () => Boolean(info.value && info.value.file_encrypt_locked === false),
  )

  async function refresh(): Promise<AppInfo | null> {
    try {
      const data = await fetchAppInfo()
      info.value = data
      loaded.value = true
      unavailable.value = false
      syncMaintenancePolling(data.reindexing, Boolean(data.restoring), Boolean(data.backing_up))
      return data
    } catch {
      unavailable.value = true
      return null
    }
  }

  function setRestoring(val: boolean) {
    if (!info.value) {
      info.value = {
        current_version: '',
        default_language: 'eng',
        restoring: val,
      }
    } else {
      info.value = { ...info.value, restoring: val }
    }
    syncMaintenancePolling(info.value?.reindexing, val, Boolean(info.value?.backing_up))
  }

  function setBackingUp(val: boolean) {
    if (!info.value) {
      info.value = {
        current_version: '',
        default_language: 'eng',
        backing_up: val,
      }
    } else {
      info.value = { ...info.value, backing_up: val }
    }
    syncMaintenancePolling(info.value?.reindexing, Boolean(info.value?.restoring), val)
  }

  function setReindexingStatus(status: ReindexingStatus | undefined) {
    if (!info.value) {
      info.value = {
        current_version: '',
        default_language: 'eng',
        reindexing: status,
      }
    } else {
      info.value = { ...info.value, reindexing: status }
    }
    syncMaintenancePolling(status, Boolean(info.value?.restoring), Boolean(info.value?.backing_up))
  }

  function syncMaintenancePolling(status?: ReindexingStatus, restoringFlag = false, backingUpFlag = false) {
    if (status?.running || restoringFlag || backingUpFlag) {
      if (!reindexPollTimer) {
        reindexPollTimer = setInterval(() => {
          void refresh()
        }, (restoringFlag || backingUpFlag) ? 4000 : 2500)
      }
    } else if (reindexPollTimer) {
      clearInterval(reindexPollTimer)
      reindexPollTimer = null
    }
  }

  function stopPolling() {
    if (reindexPollTimer) {
      clearInterval(reindexPollTimer)
      reindexPollTimer = null
    }
  }

  return {
    info,
    loaded,
    unavailable,
    isRestoring,
    isBackingUp,
    isReindexing,
    isStartupMaintenance,
    needsInitialSetup,
    refresh,
    setRestoring,
    setBackingUp,
    setReindexingStatus,
    stopPolling,
  }
})

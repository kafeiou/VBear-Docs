<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { useConfirm } from 'primevue/useconfirm'
import { useToast } from 'primevue/usetoast'
import Button from 'primevue/button'
import Tag from 'primevue/tag'
import ProgressBar from 'primevue/progressbar'
import Message from 'primevue/message'
import DataTable from 'primevue/datatable'
import Column from 'primevue/column'
import Paginator, { type PageState } from 'primevue/paginator'
import Dialog from 'primevue/dialog'
import InputText from 'primevue/inputtext'
import Password from 'primevue/password'
import {
  changeResticPassword,
  checkResticUpgrade,
  deleteResticSnapshots,
  getBackupInfo,
  getResticStatus,
  pruneResticRepository,
  restoreResticSnapshot,
  runResticBackup,
  saveResticConfig,
  upgradeResticBinary,
  uploadRestoreBackup,
  type BackupInfoData,
  type ResticSnapshotItem,
  type ResticStatusData,
  type ResticUpgradeCheckResult,
  type ResticUpgradeResult,
} from '@/api/settings'
import { extractApiError } from '@/api/client'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import { formatDateTime, formatFileSize } from '@/utils/format'

const { t } = useI18n()
const confirm = useConfirm()
const toast = useToast()
const appStore = useAppStore()
const authStore = useAuthStore()

const info = ref<BackupInfoData>({})
const zipBackupNote = ref('')
const backupFile = ref<File | null>(null)
const downloading = ref(false)
const restoring = ref(false)
const progress = ref(0)
const restoreSuccess = ref(false)
const restoreError = ref('')
const countdown = ref(5)
let countdownTimer: ReturnType<typeof setInterval> | null = null

// --- Restic Full Backup & Restore State ---
const restic = ref<ResticStatusData>({})
const resticLoading = ref(false)
const resticTriggering = ref(false)
const resticError = ref('')
const resticPage = ref(1)
const resticPageSize = ref(10)
const resticSearchInput = ref('')
const resticActiveQuery = ref('')
const resticRestoreCompleted = ref(false)
const resticPreRestorePath = ref('')
const resticCountdown = ref(8)
const observedRestoreInProgress = ref(false)
let resticPollTimer: ReturnType<typeof setInterval> | null = null
let resticCountdownTimer: ReturnType<typeof setInterval> | null = null

// Run full backup confirmation dialog (maintenance warning + optional note)
const runDialogVisible = ref(false)
const runBackupNote = ref('')
const runDialogError = ref('')

// Config dialog (repository path + password, never pre-inits)
const configDialogVisible = ref(false)
const cfgRepository = ref('')
const cfgPassword = ref('')
const cfgConfirmPassword = ref('')
const cfgSaving = ref(false)
const cfgError = ref('')

// Change password dialog (for already-initialized repo)
const changePwdDialogVisible = ref(false)
const chgOldPassword = ref('')
const chgNewPassword = ref('')
const chgConfirmPassword = ref('')
const chgSaving = ref(false)
const chgError = ref('')

// Snapshot restore confirmation dialog (requires typing short snapshot ID)
const restoreDialogVisible = ref(false)
const restoreTarget = ref<ResticSnapshotItem | null>(null)
const restoreConfirmInput = ref('')
const restoreStarting = ref(false)
const restoreDialogError = ref('')

// Snapshot delete (single / current-page batch) & independent Prune dialogs (maintenance.mode=true only)
const selectedSnapshots = ref<ResticSnapshotItem[]>([])
const deleteDialogVisible = ref(false)
const deleteTargets = ref<ResticSnapshotItem[]>([])
const deleteConfirmInput = ref('')
const deleteStarting = ref(false)
const deleteDialogError = ref('')

const pruneDialogVisible = ref(false)
const pruneStarting = ref(false)
const pruneDialogError = ref('')

// Restic binary version check & maintenance-mode upgrade dialog
const upgradeDialogVisible = ref(false)
const upgradeChecking = ref(false)
const upgradeRunning = ref(false)
const upgradeCheckData = ref<ResticUpgradeCheckResult | null>(null)
const upgradeResultData = ref<ResticUpgradeResult | null>(null)
const upgradeError = ref('')

const canRestore = computed(
  () => authStore.isDirectAdmin && Boolean(info.value.maintenance_mode || restic.value.maintenance_mode),
)

const isUnlockingExistingRepo = computed(() => {
  if (!restic.value.repo_exists_on_disk) return false
  const currentConfigured = (restic.value.configured_repository || '').trim()
  const entered = cfgRepository.value.trim()
  return entered === currentConfigured || (!entered && !currentConfigured)
})

const canExecuteResticUpgrade = computed(() => {
  const d = upgradeCheckData.value
  if (!d || upgradeChecking.value || upgradeRunning.value || restic.value.running) return false
  return Boolean(d.maintenance_mode && d.online_check_ok && d.upgrade_supported && d.data_bin_writable)
})

function resticSourceLabel(source?: string): string {
  if (source === 'env') return t('settings.backup.restic.source_env')
  if (source === 'data_bin') return t('settings.backup.restic.source_data_bin')
  if (source === 'portable_bin') return t('settings.backup.restic.source_portable_bin')
  if (source === 'path') return t('settings.backup.restic.source_path')
  if (source === 'system') return t('settings.backup.restic.source_system')
  return source || '-'
}

async function openUpgradeDialog() {
  upgradeDialogVisible.value = true
  upgradeResultData.value = null
  upgradeError.value = ''
  await handleCheckResticUpgrade()
}

async function handleCheckResticUpgrade() {
  upgradeChecking.value = true
  upgradeError.value = ''
  try {
    upgradeCheckData.value = await checkResticUpgrade()
  } catch (err) {
    upgradeError.value = extractApiError(err).message || t('settings.backup.restic.upgrade_offline_error')
  } finally {
    upgradeChecking.value = false
  }
}

async function handleExecuteResticUpgrade() {
  if (!canExecuteResticUpgrade.value) return
  upgradeRunning.value = true
  upgradeError.value = ''
  upgradeResultData.value = null
  try {
    const res = await upgradeResticBinary()
    upgradeResultData.value = res
    toast.add({
      severity: 'success',
      summary: t('settings.backup.restic.upgrade_success_title'),
      detail: t('settings.backup.restic.upgrade_success_detail', {
        version: res.new_version,
        path: res.installed_path,
      }),
      life: 6000,
    })
    await Promise.all([loadResticStatus(false), handleCheckResticUpgrade()])
  } catch (err) {
    upgradeError.value = extractApiError(err).message || t('settings.backup.restic.upgrade_offline_error')
  } finally {
    upgradeRunning.value = false
  }
}

const canSubmitResticRestore = computed(() => {
  if (!restoreTarget.value || restoreStarting.value) return false
  return restoreConfirmInput.value.trim().toLowerCase() === restoreTarget.value.short_id.trim().toLowerCase()
})

const isSingleDeleteMode = computed(() => deleteTargets.value.length === 1)

const isDeletingAllSnapshots = computed(() => {
  const totalAll = restic.value.total_snapshots_all ?? restic.value.total_snapshots ?? 0
  return deleteTargets.value.length > 0 && totalAll > 0 && deleteTargets.value.length >= totalAll
})

const canSubmitResticDelete = computed(() => {
  if (deleteTargets.value.length === 0 || deleteStarting.value) return false
  if (deleteTargets.value.length === 1) {
    const targetShortId = (deleteTargets.value[0]?.short_id || '').trim().toLowerCase()
    return targetShortId.length > 0 && deleteConfirmInput.value.trim().toLowerCase() === targetShortId
  }
  return deleteConfirmInput.value.trim() === 'DELETE'
})

async function loadInfo() {
  try {
    info.value = await getBackupInfo()
  } catch {
    info.value = {}
  }
}

function stopResticPolling() {
  if (resticPollTimer) {
    clearInterval(resticPollTimer)
    resticPollTimer = null
  }
}

function ensureResticPolling() {
  if (resticPollTimer) return
  resticPollTimer = setInterval(() => {
    void loadResticStatus(false)
  }, 2500)
}

function startResticRestoreRedirectCountdown() {
  if (resticCountdownTimer) return
  resticCountdown.value = 8
  resticCountdownTimer = setInterval(() => {
    resticCountdown.value--
    if (resticCountdown.value <= 0) {
      goToLoginAfterResticRestore()
    }
  }, 1000)
}

function goToLoginAfterResticRestore() {
  if (resticCountdownTimer) {
    clearInterval(resticCountdownTimer)
    resticCountdownTimer = null
  }
  void authStore.logout().finally(() => {
    window.location.hash = '#/login'
    window.location.reload()
  })
}

function formatSnapshotPaths(paths?: string[]): string {
  if (!paths || paths.length === 0) return '-'
  return paths
    .map((p) => {
      const norm = p.replace(/\\/g, '/')
      if (norm === 'storage' || norm.endsWith('/storage')) return 'storage/'
      if (norm.endsWith('/vbear-db-backup.zip') || norm === 'vbear-db-backup.zip') return 'vbear-db-backup.zip'
      return norm
    })
    .join(', ')
}

function extraSnapshotTags(tags?: string[]): string[] {
  if (!tags || tags.length === 0) return []
  return tags.filter((tag) => tag && tag !== 'vbear-full')
}

async function loadResticStatus(showSpinner = true, refreshSize = false) {
  if (!authStore.isDirectAdmin) return
  if (showSpinner) resticLoading.value = true
  try {
    const data = await getResticStatus(
      resticPage.value,
      resticPageSize.value,
      resticActiveQuery.value,
      refreshSize,
    )
    restic.value = data
    if (!data.running) {
      const visibleIds = new Set((data.snapshots || []).map((s) => s.id))
      if (selectedSnapshots.value.length > 0) {
        selectedSnapshots.value = selectedSnapshots.value.filter((s) => visibleIds.has(s.id))
      }
    }
    if (data.running || data.restoring) {
      if (data.restoring || data.last_operation === 'RESTORE') {
        observedRestoreInProgress.value = true
      } else if (data.running && data.last_operation === 'BACKUP') {
        appStore.setBackingUp(true)
      }
      ensureResticPolling()
    } else {
      stopResticPolling()
      if (appStore.isBackingUp) {
        void appStore.refresh()
      }
      if (observedRestoreInProgress.value && data.last_operation === 'RESTORE' && data.last_status === 'SUCCESS') {
        observedRestoreInProgress.value = false
        resticRestoreCompleted.value = true
        resticPreRestorePath.value = data.last_pre_restore_storage_path || ''
        startResticRestoreRedirectCountdown()
      }
    }
  } catch (err) {
    stopResticPolling()
    const apiErr = extractApiError(err)
    resticError.value = apiErr.message || t('settings.backup.restic.load_failed')
  } finally {
    if (showSpinner) resticLoading.value = false
  }
}

function handleResticSearch() {
  selectedSnapshots.value = []
  resticActiveQuery.value = resticSearchInput.value.trim()
  resticPage.value = 1
  void loadResticStatus(true)
}

function handleClearResticSearch() {
  selectedSnapshots.value = []
  resticSearchInput.value = ''
  if (resticActiveQuery.value) {
    resticActiveQuery.value = ''
    resticPage.value = 1
    void loadResticStatus(true)
  }
}

function onResticPageChange(ev: PageState) {
  selectedSnapshots.value = []
  resticPage.value = ev.page + 1
  resticPageSize.value = ev.rows
  void loadResticStatus(true)
}

function resticStatusSeverity(status?: string): 'success' | 'danger' | 'warn' | 'info' | 'secondary' {
  if (status === 'SUCCESS') return 'success'
  if (status === 'FAILED') return 'danger'
  if (status === 'RUNNING') return 'warn'
  return 'secondary'
}

function resticStatusLabel(status?: string): string {
  const s = status || 'IDLE'
  if (s === 'RUNNING') return t('settings.backup.restic.status_running')
  if (s === 'SUCCESS') return t('settings.backup.restic.status_success')
  if (s === 'FAILED') return t('settings.backup.restic.status_failed')
  return t('settings.backup.restic.status_idle')
}

function resticPhaseLabel(phase?: string, snapshotId?: string): string {
  if (phase === 'STARTING') return t('settings.backup.restic.phase_starting')
  if (phase === 'INIT') return t('settings.backup.restic.phase_init')
  if (phase === 'EXPORT_DB') return t('settings.backup.restic.phase_export_db')
  if (phase === 'BACKUP') return t('settings.backup.restic.phase_backup')
  if (phase === 'DONE') {
    return snapshotId
      ? t('settings.backup.restic.phase_done_snapshot', { id: snapshotId })
      : t('settings.backup.restic.phase_done')
  }
  if (phase === 'FAILED') return t('settings.backup.restic.phase_failed')
  if (phase === 'RESTORE_VERIFY') return t('settings.backup.restic.phase_restore_verify')
  if (phase === 'RESTORE_EXTRACT') return t('settings.backup.restic.phase_restore_extract')
  if (phase === 'RESTORE_STORAGE') return t('settings.backup.restic.phase_restore_storage')
  if (phase === 'RESTORE_DB') return t('settings.backup.restic.phase_restore_db')
  if (phase === 'RESTORE_DONE') {
    return snapshotId
      ? t('settings.backup.restic.phase_restore_done_snapshot', { id: snapshotId })
      : t('settings.backup.restic.phase_restore_done')
  }
  if (phase === 'RESTORE_FAILED') return t('settings.backup.restic.phase_restore_failed')
  if (phase === 'FORGET') {
    return t('settings.backup.restic.phase_forget', { count: restic.value.last_deleted_count ?? 1 })
  }
  if (phase === 'FORGET_DONE') {
    return t('settings.backup.restic.phase_forget_done', { count: restic.value.last_deleted_count ?? 1 })
  }
  if (phase === 'FORGET_FAILED') return t('settings.backup.restic.phase_forget_failed')
  if (phase === 'PRUNE') return t('settings.backup.restic.phase_prune')
  if (phase === 'PRUNE_DONE') {
    if (restic.value.last_reclaimed_bytes != null) {
      return t('settings.backup.restic.phase_prune_done_reclaimed', {
        reclaimed: formatFileSize(restic.value.last_reclaimed_bytes),
      })
    }
    return t('settings.backup.restic.phase_prune_done')
  }
  if (phase === 'PRUNE_FAILED') return t('settings.backup.restic.phase_prune_failed')
  return ''
}

function openConfigDialog() {
  cfgRepository.value = restic.value.configured_repository || ''
  cfgPassword.value = ''
  cfgConfirmPassword.value = ''
  cfgError.value = ''
  configDialogVisible.value = true
}

async function handleSaveConfig() {
  if (cfgSaving.value) return
  cfgError.value = ''
  if (isUnlockingExistingRepo.value) {
    if (!cfgPassword.value) {
      cfgError.value = t('settings.backup.restic.unlock_password_required')
      return
    }
  } else {
    if (cfgPassword.value.length < 8) {
      cfgError.value = t('settings.backup.restic.password_min_length')
      return
    }
    if (cfgPassword.value !== cfgConfirmPassword.value) {
      cfgError.value = t('settings.backup.restic.password_mismatch')
      return
    }
  }
  cfgSaving.value = true
  try {
    await saveResticConfig({
      repository: cfgRepository.value.trim(),
      password: cfgPassword.value,
      ...(isUnlockingExistingRepo.value ? {} : { confirm_password: cfgConfirmPassword.value }),
    })
    configDialogVisible.value = false
    cfgPassword.value = ''
    cfgConfirmPassword.value = ''
    toast.add({
      severity: 'success',
      summary: t('settings.backup.restic.config_saved_title'),
      detail: t('settings.backup.restic.config_saved_detail'),
      life: 4000,
    })
    resticPage.value = 1
    await loadResticStatus(true)
  } catch (err) {
    const apiErr = extractApiError(err)
    if (apiErr.type === 'InvalidResticPassword') {
      cfgError.value = t('settings.backup.restic.invalid_repo_password')
    } else {
      cfgError.value = apiErr.message || t('settings.backup.restic.config_save_failed')
    }
  } finally {
    cfgSaving.value = false
  }
}

function openChangePasswordDialog() {
  chgOldPassword.value = ''
  chgNewPassword.value = ''
  chgConfirmPassword.value = ''
  chgError.value = ''
  changePwdDialogVisible.value = true
}

async function handleChangePassword() {
  if (chgSaving.value) return
  chgError.value = ''
  if (!chgOldPassword.value) {
    chgError.value = t('settings.backup.restic.old_password_required')
    return
  }
  if (chgNewPassword.value.length < 8) {
    chgError.value = t('settings.backup.restic.password_min_length')
    return
  }
  if (chgNewPassword.value !== chgConfirmPassword.value) {
    chgError.value = t('settings.backup.restic.password_mismatch')
    return
  }
  chgSaving.value = true
  try {
    await changeResticPassword({
      old_password: chgOldPassword.value,
      new_password: chgNewPassword.value,
      confirm_new_password: chgConfirmPassword.value,
    })
    changePwdDialogVisible.value = false
    chgOldPassword.value = ''
    chgNewPassword.value = ''
    chgConfirmPassword.value = ''
    toast.add({
      severity: 'success',
      summary: t('settings.backup.restic.change_pwd_success_title'),
      detail: t('settings.backup.restic.change_pwd_success_detail'),
      life: 5000,
    })
    await loadResticStatus(true)
  } catch (err) {
    const apiErr = extractApiError(err)
    if (apiErr.type === 'InvalidResticPassword') {
      chgError.value = t('settings.backup.restic.invalid_repo_password')
    } else {
      chgError.value = apiErr.message || t('settings.backup.restic.change_pwd_failed')
    }
  } finally {
    chgSaving.value = false
  }
}

function openRunResticDialog() {
  if (!restic.value.enabled || restic.value.running || resticTriggering.value) return
  runBackupNote.value = ''
  runDialogError.value = ''
  runDialogVisible.value = true
}

async function handleConfirmRunRestic() {
  if (!restic.value.enabled || restic.value.running || resticTriggering.value) return
  const note = runBackupNote.value.trim()
  resticTriggering.value = true
  runDialogError.value = ''
  resticError.value = ''
  try {
    await runResticBackup(note)
    appStore.setBackingUp(true)
    runDialogVisible.value = false
    runBackupNote.value = ''
    restic.value = {
      ...restic.value,
      running: true,
      last_operation: 'BACKUP',
      last_status: 'RUNNING',
      last_phase: 'STARTING',
      last_note: note,
    }
    ensureResticPolling()
    void loadResticStatus(false)
  } catch (err) {
    const apiErr = extractApiError(err)
    if (apiErr.type === 'ResticPasswordRequired') {
      runDialogVisible.value = false
      openConfigDialog()
    } else {
      runDialogError.value = apiErr.message || t('settings.backup.restic.run_failed')
    }
  } finally {
    resticTriggering.value = false
  }
}

function openRestoreSnapshotDialog(snapshot: ResticSnapshotItem) {
  restoreTarget.value = snapshot
  restoreConfirmInput.value = ''
  restoreDialogError.value = ''
  restoreDialogVisible.value = true
}

async function handleConfirmResticRestore() {
  if (!restoreTarget.value || !canSubmitResticRestore.value) return
  if (resticCountdownTimer) {
    clearInterval(resticCountdownTimer)
    resticCountdownTimer = null
  }
  restoreStarting.value = true
  restoreDialogError.value = ''
  resticError.value = ''
  resticRestoreCompleted.value = false
  resticPreRestorePath.value = ''
  try {
    await restoreResticSnapshot(restoreTarget.value.short_id || restoreTarget.value.id)
    observedRestoreInProgress.value = true
    restoreDialogVisible.value = false
    restic.value = {
      ...restic.value,
      running: true,
      restoring: true,
      last_operation: 'RESTORE',
      last_status: 'RUNNING',
      last_phase: 'RESTORE_VERIFY',
      last_snapshot_id: restoreTarget.value.short_id,
    }
    ensureResticPolling()
    void loadResticStatus(false)
  } catch (err) {
    restoreDialogError.value = extractApiError(err).message || t('settings.backup.restic.restore_failed')
  } finally {
    restoreStarting.value = false
  }
}

function openDeleteSingleDialog(snapshot: ResticSnapshotItem) {
  if (!canRestore.value || restic.value.running) return
  deleteTargets.value = [snapshot]
  deleteConfirmInput.value = ''
  deleteDialogError.value = ''
  deleteDialogVisible.value = true
}

function openDeleteBatchDialog() {
  if (!canRestore.value || restic.value.running || selectedSnapshots.value.length === 0) return
  deleteTargets.value = [...selectedSnapshots.value]
  deleteConfirmInput.value = ''
  deleteDialogError.value = ''
  deleteDialogVisible.value = true
}

async function handleConfirmResticDelete() {
  if (!canSubmitResticDelete.value) return
  deleteStarting.value = true
  deleteDialogError.value = ''
  resticError.value = ''
  const ids = deleteTargets.value.map((s) => s.id || s.short_id)
  try {
    const res = await deleteResticSnapshots(ids)
    deleteDialogVisible.value = false
    selectedSnapshots.value = []
    restic.value = {
      ...restic.value,
      running: true,
      last_operation: 'FORGET',
      last_status: 'RUNNING',
      last_phase: 'FORGET',
      last_deleted_count: res.count ?? ids.length,
      last_snapshot_id: res.count === 1 ? (res.snapshot_ids?.[0] || '') : '',
    }
    ensureResticPolling()
    void loadResticStatus(false)
  } catch (err) {
    const apiErr = extractApiError(err)
    deleteDialogError.value = apiErr.message || t('settings.backup.restic.delete_failed')
  } finally {
    deleteStarting.value = false
  }
}

function openPruneDialog() {
  if (!canRestore.value || !restic.value.initialized || restic.value.running) return
  pruneDialogError.value = ''
  pruneDialogVisible.value = true
}

async function handleConfirmResticPrune() {
  if (pruneStarting.value || !canRestore.value || restic.value.running) return
  pruneStarting.value = true
  pruneDialogError.value = ''
  resticError.value = ''
  try {
    await pruneResticRepository()
    pruneDialogVisible.value = false
    selectedSnapshots.value = []
    restic.value = {
      ...restic.value,
      running: true,
      last_operation: 'PRUNE',
      last_status: 'RUNNING',
      last_phase: 'PRUNE',
      last_reclaimed_bytes: undefined,
      last_repo_size_before_bytes: undefined,
      last_repo_size_after_bytes: undefined,
    }
    ensureResticPolling()
    void loadResticStatus(false)
  } catch (err) {
    const apiErr = extractApiError(err)
    pruneDialogError.value = apiErr.message || t('settings.backup.restic.prune_failed')
  } finally {
    pruneStarting.value = false
  }
}

function downloadBackup() {
  downloading.value = true
  const note = zipBackupNote.value.trim()
  window.location.href = note
    ? `api/backup?note=${encodeURIComponent(note)}`
    : 'api/backup'
  setTimeout(() => {
    downloading.value = false
  }, 4000)
}

function onFileChange(ev: Event) {
  const input = ev.target as HTMLInputElement
  backupFile.value = input.files?.[0] || null
  restoreError.value = ''
  restoreSuccess.value = false
}

function onDrop(ev: DragEvent) {
  ev.preventDefault()
  const f = ev.dataTransfer?.files?.[0]
  if (f) {
    backupFile.value = f
    restoreError.value = ''
    restoreSuccess.value = false
  }
}

function clearFile() {
  backupFile.value = null
  restoreError.value = ''
  restoreSuccess.value = false
}

function goToLogin() {
  if (countdownTimer) {
    clearInterval(countdownTimer)
    countdownTimer = null
  }
  void authStore.logout().finally(() => {
    window.location.hash = '#/login'
    window.location.reload()
  })
}

function confirmAndRestore() {
  if (!backupFile.value || restoring.value) return
  confirm.require({
    header: t('settings.backup.restore_section_title'),
    message: t('settings.backup.confirm_restore_prompt'),
    icon: 'pi pi-exclamation-triangle',
    acceptLabel: t('ok'),
    rejectLabel: t('cancel'),
    acceptClass: 'p-button-danger',
    accept: async () => {
      if (!backupFile.value) return
      restoring.value = true
      restoreSuccess.value = false
      restoreError.value = ''
      progress.value = 0
      try {
        await uploadRestoreBackup(backupFile.value, (pct) => {
          progress.value = pct
        })
        progress.value = 100
        restoring.value = false
        restoreSuccess.value = true
        countdown.value = 5
        countdownTimer = setInterval(() => {
          countdown.value--
          if (countdown.value <= 0) {
            goToLogin()
          }
        }, 1000)
      } catch (err) {
        restoring.value = false
        restoreError.value =
          extractApiError(err).message || t('settings.backup.restore_failed_generic')
      }
    },
  })
}

onMounted(() => {
  void loadInfo()
  void loadResticStatus(true)
})

onUnmounted(() => {
  if (countdownTimer) clearInterval(countdownTimer)
  if (resticCountdownTimer) clearInterval(resticCountdownTimer)
  stopResticPolling()
})
</script>

<template>
  <div class="settings-backup" data-testid="settings-backup-view">
    <h1 class="page-title">{{ t('settings.backup.title') }}</h1>
    <p class="desc-text">{{ t('settings.backup.description') }}</p>

    <!-- 1. System Status -->
    <section class="bak-card">
      <h2><i class="pi pi-info-circle" /> {{ t('settings.backup.system_status') }}</h2>
      <div class="status-grid">
        <table class="info-table">
          <tbody>
            <tr>
              <th>{{ t('settings.backup.db_engine') }}</th>
              <td><Tag :value="info.database_driver || '...'" severity="info" /></td>
            </tr>
            <tr>
              <th>{{ t('settings.backup.storage_mode') }}</th>
              <td class="tag-pair">
                <Tag
                  :value="info.file_encrypt ? t('settings.backup.encrypted') : t('settings.backup.unencrypted')"
                  :severity="info.file_encrypt ? 'warn' : 'success'"
                />
                <Tag v-if="info.file_encrypt_locked" :value="t('settings.backup.locked')" severity="secondary" />
              </td>
            </tr>
            <tr>
              <th>{{ t('settings.backup.soft_delete') }}</th>
              <td><Tag :value="info.file_delete ? t('enabled') : t('disabled')" :severity="info.file_delete ? 'success' : 'secondary'" /></td>
            </tr>
            <tr>
              <th>{{ t('settings.backup.allow_duplicate') }}</th>
              <td><Tag :value="info.file_duplicate ? t('enabled') : t('disabled')" :severity="info.file_duplicate ? 'success' : 'secondary'" /></td>
            </tr>
            <tr>
              <th>{{ t('settings.backup.allow_download') }}</th>
              <td><Tag :value="info.file_download ? t('enabled') : t('disabled')" :severity="info.file_download ? 'success' : 'secondary'" /></td>
            </tr>
          </tbody>
        </table>

        <table class="info-table">
          <tbody>
            <tr>
              <th>{{ t('settings.backup.document_count') }}</th>
              <td><strong>{{ info.document_count ?? 0 }}</strong></td>
            </tr>
            <tr>
              <th>{{ t('settings.backup.file_count') }}</th>
              <td><strong>{{ info.file_count ?? 0 }}</strong></td>
            </tr>
            <tr>
              <th>{{ t('settings.backup.storage_size') }}</th>
              <td><strong>{{ formatFileSize(info.storage_size_bytes ?? 0) }}</strong></td>
            </tr>
            <tr>
              <th>{{ t('settings.backup.storage_path') }}</th>
              <td><code class="path-code">{{ info.storage_path || '...' }}</code></td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <!-- 2. Export Lightweight Backup -->
    <section class="bak-card">
      <h2><i class="pi pi-download" /> {{ t('settings.backup.export_section_title') }}</h2>
      <p class="desc-text">{{ t('settings.backup.export_explain') }}</p>
      <ul class="bullet-list">
        <li><strong>dump.sql</strong>：{{ t('settings.backup.explain_dump_sql') }}</li>
        <li><strong>config.json</strong>：{{ t('settings.backup.explain_config_json') }}</li>
        <li><strong>manifest.json</strong>：{{ t('settings.backup.explain_manifest_json') }}</li>
      </ul>
      <Message severity="info" :closable="false">
        <strong>{{ t('settings.backup.physical_storage_notice_title') }}</strong>
        <p class="msg-p">{{ t('settings.backup.physical_storage_notice_msg') }}</p>
        <ul class="bullet-list">
          <li><strong>Windows</strong>：<code>%APPDATA%\VBear\Docs\storage</code></li>
          <li><strong>Docker Compose</strong>：<code>./docs/data/storage</code> ({{ t('settings.backup.docker_compose_container_path') }}: <code>/data/storage</code>)</li>
        </ul>
      </Message>
      <div class="field-group zip-note-field">
        <div class="note-label-row">
          <label for="zip-backup-note">{{ t('settings.backup.note_label') }}</label>
          <small class="desc-text">{{ zipBackupNote.length }} / 200</small>
        </div>
        <InputText
          id="zip-backup-note"
          v-model="zipBackupNote"
          maxlength="200"
          fluid
          :placeholder="t('settings.backup.note_placeholder')"
          data-testid="zip-backup-note-input"
        />
      </div>
      <div>
        <Button
          :label="downloading ? t('settings.backup.downloading') : t('settings.backup.download_button')"
          icon="pi pi-download"
          :loading="downloading"
          data-testid="backup-download-btn"
          @click="downloadBackup"
        />
      </div>
    </section>

    <!-- 3. Restore Lightweight Backup ZIP (Direct ADMIN + server.properties maintenance.mode=true only) -->
    <section v-if="canRestore || restoring || restoreSuccess" class="bak-card restore-card" data-testid="zip-restore-section">
      <h2><i class="pi pi-history" /> {{ t('settings.backup.restore_section_title') }}</h2>
      <Message severity="warn" :closable="false">
        <strong>{{ t('settings.backup.warning_title') }}</strong>
        <p class="msg-p">{{ t('settings.backup.warning_message') }}</p>
      </Message>

      <label
        v-if="!restoring"
        class="dropzone"
        @dragover.prevent
        @drop="onDrop"
      >
        <input type="file" accept=".zip,application/zip" class="sr-input" @change="onFileChange" />
        <i class="pi pi-cloud-upload drop-icon" />
        <template v-if="!backupFile">
          <strong>{{ t('settings.backup.select_or_drag_file') }}</strong>
          <small class="desc-text">{{ t('settings.backup.zip_only') }}</small>
        </template>
        <template v-else>
          <Tag :value="`${backupFile.name} (${formatFileSize(backupFile.size)})`" severity="info" />
          <small class="desc-text">{{ t('settings.backup.click_to_change_file') }}</small>
        </template>
      </label>

      <div v-if="restoring" class="progress-wrap">
        <strong>{{ t('settings.backup.uploading_and_restoring') }} ({{ progress }}%)</strong>
        <ProgressBar :value="progress" />
      </div>

      <Message v-if="restoreSuccess" severity="success" :closable="false">
        <strong>{{ t('settings.backup.restore_success_title') }}</strong>
        <p class="msg-p">{{ t('settings.backup.restore_success_message') }}</p>
        <p class="msg-p">{{ t('settings.backup.maintenance_mode_reset_hint') }}</p>
        <Button
          :label="`${t('settings.backup.goto_login_button')} (${countdown}s)`"
          icon="pi pi-sign-in"
          severity="success"
          size="small"
          @click="goToLogin"
        />
      </Message>

      <Message v-if="restoreError" severity="error" :closable="false">
        <strong>{{ t('settings.backup.restore_error_title') }}</strong>
        <p class="msg-p">{{ restoreError }}</p>
      </Message>

      <div class="btn-row">
        <Button
          :label="t('settings.backup.start_restore_button')"
          icon="pi pi-undo"
          severity="danger"
          :disabled="!backupFile || restoring || restoreSuccess"
          @click="confirmAndRestore"
        />
        <Button
          v-if="backupFile && !restoreSuccess"
          :label="t('cancel')"
          severity="secondary"
          outlined
          :disabled="restoring"
          @click="clearFile"
        />
      </div>
    </section>

    <!-- 4. Restic Full Backup & Snapshot Restore (Direct ADMIN only, manual only) -->
    <section v-if="authStore.isDirectAdmin" class="bak-card" data-testid="restic-backup-section">
      <div class="restic-header">
        <h2><i class="pi pi-database" /> {{ t('settings.backup.restic.title') }}</h2>
        <div class="btn-row">
          <Button
            :label="restic.password_configured ? t('settings.backup.restic.edit_config_btn') : t('settings.backup.restic.setup_password_btn')"
            icon="pi pi-cog"
            :severity="restic.password_configured ? 'secondary' : 'warn'"
            :outlined="Boolean(restic.password_configured)"
            size="small"
            :disabled="!restic.restic_installed || restic.running"
            data-testid="restic-config-btn"
            @click="openConfigDialog"
          />
          <Button
            v-if="restic.initialized"
            :label="t('settings.backup.restic.change_pwd_btn')"
            icon="pi pi-key"
            severity="secondary"
            outlined
            size="small"
            :disabled="restic.running"
            data-testid="restic-change-pwd-btn"
            @click="openChangePasswordDialog"
          />
          <Button
            :label="t('settings.backup.restic.upgrade_btn')"
            icon="pi pi-cloud-download"
            severity="secondary"
            outlined
            size="small"
            :disabled="restic.running || restic.upgrading"
            data-testid="restic-upgrade-btn"
            @click="openUpgradeDialog"
          />
          <Button
            :label="t('settings.backup.restic.refresh')"
            icon="pi pi-refresh"
            severity="secondary"
            outlined
            size="small"
            :loading="resticLoading"
            :disabled="restic.running"
            @click="loadResticStatus(true, true)"
          />
        </div>
      </div>
      <p class="desc-text">{{ t('settings.backup.restic.description') }}</p>

      <div class="status-grid">
        <table class="info-table">
          <tbody>
            <tr>
              <th>{{ t('settings.backup.restic.cli_status') }}</th>
              <td class="tag-pair">
                <Tag
                  :value="restic.restic_installed ? (restic.restic_version || t('settings.backup.restic.installed')) : t('settings.backup.restic.not_installed')"
                  :severity="restic.restic_installed ? 'success' : 'secondary'"
                  :title="restic.restic_binary || ''"
                />
                <Tag
                  v-if="restic.restic_installed && restic.restic_source && restic.restic_source !== 'none'"
                  :value="resticSourceLabel(restic.restic_source)"
                  severity="info"
                  data-testid="restic-source-tag"
                />
                <code v-if="restic.restic_installed && restic.restic_binary" class="path-code">{{ restic.restic_binary }}</code>
              </td>
            </tr>
            <tr>
              <th>{{ t('settings.backup.restic.password_status') }}</th>
              <td>
                <Tag
                  :value="restic.password_configured ? t('settings.backup.restic.configured') : t('settings.backup.restic.not_configured')"
                  :severity="restic.password_configured ? 'success' : 'warn'"
                />
              </td>
            </tr>
            <tr>
              <th>{{ t('settings.backup.restic.repository') }}</th>
              <td><code class="path-code">{{ restic.repository || restic.default_repository || '/backup' }}</code></td>
            </tr>
          </tbody>
        </table>

        <table class="info-table">
          <tbody>
            <tr>
              <th>{{ t('settings.backup.restic.repo_initialized') }}</th>
              <td>
                <Tag
                  :value="restic.initialized ? t('settings.backup.restic.initialized') : t('settings.backup.restic.not_initialized')"
                  :severity="restic.initialized ? 'info' : 'secondary'"
                />
              </td>
            </tr>
            <tr>
              <th>{{ t('settings.backup.restic.last_status') }}</th>
              <td class="tag-pair">
                <Tag
                  :value="resticStatusLabel(restic.running ? 'RUNNING' : restic.last_status)"
                  :severity="resticStatusSeverity(restic.running ? 'RUNNING' : restic.last_status)"
                />
                <span v-if="restic.last_snapshot_id" class="path-code">{{ restic.last_snapshot_id }}</span>
              </td>
            </tr>
            <tr>
              <th>{{ t('settings.backup.restic.last_run') }}</th>
              <td>{{ restic.last_finished_at ? formatDateTime(restic.last_finished_at) : (restic.last_started_at ? formatDateTime(restic.last_started_at) : '-') }}</td>
            </tr>
            <tr v-if="restic.initialized && restic.repo_size_bytes != null">
              <th>{{ t('settings.backup.restic.repo_disk_usage') }}</th>
              <td class="tag-pair" data-testid="restic-repo-size">
                <span>{{ formatFileSize(restic.repo_size_bytes) }}</span>
                <Tag
                  v-if="restic.prune_recommended"
                  :value="t('settings.backup.restic.prune_recommended_tag')"
                  severity="warn"
                  data-testid="restic-prune-recommended-tag"
                />
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <!-- Binary permission / noexec diagnostic warning -->
      <Message v-if="restic.restic_binary_warning" severity="warn" :closable="false" data-testid="restic-binary-warning">
        {{ restic.restic_binary_warning }}
      </Message>

      <!-- Not installed notice -->
      <Message v-if="!restic.restic_installed && !resticLoading" severity="info" :closable="false" data-testid="restic-not-installed-notice">
        <strong>{{ t('settings.backup.restic.disabled_title') }}</strong>
        <p class="msg-p">{{ t('settings.backup.restic.not_installed_hint') }}</p>
      </Message>

      <!-- Forced password setup notice before first backup -->
      <Message
        v-else-if="!restic.password_configured && !resticLoading"
        severity="warn"
        :closable="false"
        data-testid="restic-password-required-notice"
      >
        <strong>{{ t('settings.backup.restic.password_required_title') }}</strong>
        <p class="msg-p">{{ t('settings.backup.restic.password_required_hint') }}</p>
      </Message>

      <!-- Active / completed job banner -->
      <Message
        v-if="resticRestoreCompleted"
        severity="success"
        :closable="false"
        data-testid="restic-restore-success-banner"
      >
        <strong>{{ t('settings.backup.restic.restore_success_title') }}</strong>
        <p class="msg-p">{{ t('settings.backup.restic.restore_success_detail') }}</p>
        <p v-if="resticPreRestorePath" class="msg-p">
          <strong>{{ t('settings.backup.restic.pre_restore_preserved_label') }}：</strong>
          <code class="path-code">{{ resticPreRestorePath }}</code>
        </p>
        <p class="msg-p">{{ t('settings.backup.maintenance_mode_reset_hint') }}</p>
        <Button
          :label="`${t('settings.backup.goto_login_button')} (${resticCountdown}s)`"
          icon="pi pi-sign-in"
          severity="success"
          size="small"
          @click="goToLoginAfterResticRestore"
        />
      </Message>

      <Message
        v-else-if="restic.last_status && restic.last_status !== 'IDLE'"
        :severity="restic.last_status === 'FAILED' ? 'error' : (restic.running ? 'info' : 'success')"
        :closable="false"
      >
        <div>{{ resticPhaseLabel(restic.last_phase, restic.last_snapshot_id) || restic.last_message }}</div>
        <div v-if="restic.last_note && restic.last_operation === 'BACKUP'" class="msg-p">
          <strong>{{ t('settings.backup.restic.col_note') }}：</strong>
          <span>{{ restic.last_note }}</span>
        </div>
        <div v-if="restic.last_pre_restore_storage_path && restic.last_operation === 'RESTORE' && restic.last_status === 'SUCCESS'" class="msg-p">
          <strong>{{ t('settings.backup.restic.pre_restore_preserved_label') }}：</strong>
          <code class="path-code">{{ restic.last_pre_restore_storage_path }}</code>
        </div>
        <div
          v-if="restic.last_operation === 'PRUNE' && restic.last_status === 'SUCCESS' && restic.last_repo_size_before_bytes != null && restic.last_repo_size_after_bytes != null"
          class="msg-p"
          data-testid="restic-prune-size-summary"
        >
          {{ t('settings.backup.restic.prune_size_change', {
            before: formatFileSize(restic.last_repo_size_before_bytes),
            after: formatFileSize(restic.last_repo_size_after_bytes),
          }) }}
        </div>
        <div v-if="restic.last_error" class="msg-p path-code">{{ restic.last_error }}</div>
      </Message>

      <Message
        v-if="canRestore && restic.initialized && restic.prune_recommended && !restic.running"
        severity="warn"
        :closable="false"
        data-testid="restic-prune-recommended-banner"
      >
        {{ t('settings.backup.restic.prune_recommended_banner') }}
      </Message>

      <Message v-if="resticError" severity="error" :closable="false">
        {{ resticError }}
      </Message>

      <div class="btn-row">
        <Button
          :label="restic.running ? t('settings.backup.restic.running_button') : t('settings.backup.restic.run_full_button')"
          icon="pi pi-save"
          :loading="restic.running || resticTriggering"
          :disabled="!restic.enabled || restic.running || resticTriggering"
          data-testid="restic-run-btn"
          @click="openRunResticDialog"
        />
        <Button
          v-if="canRestore && restic.enabled && restic.initialized"
          :label="t('settings.backup.restic.prune_btn')"
          icon="pi pi-database"
          :severity="restic.prune_recommended ? 'warn' : 'secondary'"
          :outlined="!restic.prune_recommended"
          :loading="(restic.running && restic.last_operation === 'PRUNE') || pruneStarting"
          :disabled="restic.running || pruneStarting"
          data-testid="restic-prune-btn"
          @click="openPruneDialog"
        />
      </div>

      <!-- Paginated Snapshots Table with Search & Restore action -->
      <div v-if="restic.enabled && restic.initialized && !resticRestoreCompleted" class="restic-snapshots">
        <div class="snapshots-toolbar">
          <h3>
            {{ t('settings.backup.restic.snapshots_title') }}
            <template v-if="resticActiveQuery">
              ({{ restic.total_snapshots ?? 0 }} / {{ restic.total_snapshots_all ?? restic.total_snapshots ?? 0 }})
            </template>
            <template v-else>
              ({{ restic.total_snapshots ?? 0 }})
            </template>
          </h3>
          <div class="snapshot-search-bar">
            <Button
              v-if="canRestore && selectedSnapshots.length > 0"
              :label="t('settings.backup.restic.batch_delete_btn', { count: selectedSnapshots.length })"
              icon="pi pi-trash"
              severity="danger"
              size="small"
              :disabled="restic.running || deleteStarting"
              data-testid="restic-batch-delete-btn"
              @click="openDeleteBatchDialog"
            />
            <InputText
              v-model="resticSearchInput"
              size="small"
              :placeholder="t('settings.backup.restic.search_placeholder')"
              :disabled="restic.running"
              class="snapshot-search-input"
              data-testid="restic-search-input"
              @keyup.enter="handleResticSearch"
            />
            <Button
              :label="t('settings.backup.restic.search_btn')"
              icon="pi pi-search"
              size="small"
              severity="secondary"
              outlined
              :loading="resticLoading"
              :disabled="restic.running"
              data-testid="restic-search-btn"
              @click="handleResticSearch"
            />
            <Button
              v-if="resticActiveQuery || resticSearchInput"
              :label="t('settings.backup.restic.clear_search')"
              icon="pi pi-times"
              size="small"
              severity="secondary"
              text
              :disabled="restic.running"
              data-testid="restic-search-clear-btn"
              @click="handleClearResticSearch"
            />
          </div>
        </div>
        <DataTable
          v-model:selection="selectedSnapshots"
          :value="restic.snapshots || []"
          data-key="id"
          size="small"
          striped-rows
          data-testid="restic-snapshots-table"
        >
          <template #empty>
            {{ resticActiveQuery ? t('settings.backup.restic.no_matching_snapshots') : t('settings.backup.restic.no_snapshots') }}
          </template>
          <Column v-if="canRestore" selection-mode="multiple" header-style="width: 3rem" />
          <Column field="short_id" :header="t('settings.backup.restic.col_snapshot_id')" style="width: 120px">
            <template #body="{ data }">
              <div class="snapshot-id-cell">
                <code class="path-code">{{ data.short_id }}</code>
                <div v-if="extraSnapshotTags(data.tags).length > 0" class="tag-pair">
                  <Tag v-for="tag in extraSnapshotTags(data.tags)" :key="tag" :value="tag" severity="info" />
                </div>
              </div>
            </template>
          </Column>
          <Column field="time" :header="t('settings.backup.restic.col_time')" style="width: 175px">
            <template #body="{ data }">
              {{ data.time ? formatDateTime(new Date(data.time).getTime()) : '-' }}
            </template>
          </Column>
          <Column field="note" :header="t('settings.backup.restic.col_note')">
            <template #body="{ data }">
              <span v-if="data.note" class="snapshot-note-text" :title="data.note">{{ data.note }}</span>
              <span v-else class="desc-text">-</span>
            </template>
          </Column>
          <Column :header="t('settings.backup.restic.col_size')" style="width: 100px">
            <template #body="{ data }">
              {{ data.total_size_bytes != null ? formatFileSize(data.total_size_bytes) : '-' }}
            </template>
          </Column>
          <Column :header="t('settings.backup.restic.col_paths')" style="width: 185px">
            <template #body="{ data }">
              <code class="path-code" :title="(data.paths || []).join(', ')">{{ formatSnapshotPaths(data.paths) }}</code>
            </template>
          </Column>
          <Column v-if="canRestore" :header="t('settings.backup.restic.col_actions')" style="width: 190px">
            <template #body="{ data }">
              <div class="snapshot-actions-cell">
                <Button
                  :label="t('settings.backup.restic.restore_btn')"
                  icon="pi pi-history"
                  severity="warn"
                  outlined
                  size="small"
                  :disabled="restic.running"
                  data-testid="restic-snapshot-restore-btn"
                  @click="openRestoreSnapshotDialog(data)"
                />
                <Button
                  :label="t('settings.backup.restic.delete_btn')"
                  icon="pi pi-trash"
                  severity="danger"
                  outlined
                  size="small"
                  :disabled="restic.running || deleteStarting"
                  data-testid="restic-snapshot-delete-btn"
                  @click="openDeleteSingleDialog(data)"
                />
              </div>
            </template>
          </Column>
        </DataTable>
        <Paginator
          v-if="(restic.total_snapshots ?? 0) > 0"
          :rows="resticPageSize"
          :first="(resticPage - 1) * resticPageSize"
          :total-records="restic.total_snapshots ?? 0"
          :rows-per-page-options="[10, 20, 50]"
          @page="onResticPageChange"
        />
      </div>
    </section>

    <!-- Dialog 1: Configure Restic Repository & Password -->
    <Dialog
      v-model:visible="configDialogVisible"
      modal
      :header="t('settings.backup.restic.config_dialog_title')"
      :style="{ width: '520px', maxWidth: '94vw' }"
    >
      <div class="dialog-form" data-testid="restic-config-dialog">
        <Message v-if="isUnlockingExistingRepo" severity="info" :closable="false">
          {{ t('settings.backup.restic.existing_repo_unlock_hint') }}
        </Message>
        <Message v-else severity="warn" :closable="false">
          {{ t('settings.backup.restic.config_password_warning') }}
        </Message>

        <div class="field-group">
          <label for="restic-repo-input">{{ t('settings.backup.restic.repository') }}</label>
          <InputText
            id="restic-repo-input"
            v-model="cfgRepository"
            fluid
            :placeholder="restic.default_repository || '/backup'"
            data-testid="restic-repo-input"
          />
          <small class="desc-text">{{ t('settings.backup.restic.repo_input_hint', { defaultPath: restic.default_repository || '/backup' }) }}</small>
        </div>

        <div class="field-group">
          <label for="restic-pwd-input">
            {{ isUnlockingExistingRepo ? t('settings.backup.restic.unlock_password_label') : t('settings.backup.restic.password_label') }}
          </label>
          <Password
            input-id="restic-pwd-input"
            v-model="cfgPassword"
            :feedback="false"
            toggle-mask
            fluid
            data-testid="restic-pwd-input"
            :input-props="{ autocomplete: isUnlockingExistingRepo ? 'current-password' : 'new-password' }"
          />
        </div>

        <div v-if="!isUnlockingExistingRepo" class="field-group">
          <label for="restic-pwd-confirm-input">{{ t('settings.backup.restic.confirm_password_label') }}</label>
          <Password
            input-id="restic-pwd-confirm-input"
            v-model="cfgConfirmPassword"
            :feedback="false"
            toggle-mask
            fluid
            data-testid="restic-pwd-confirm-input"
            :input-props="{ autocomplete: 'new-password' }"
          />
        </div>

        <Message v-if="cfgError" severity="error" :closable="false">{{ cfgError }}</Message>

        <div class="dialog-actions">
          <Button :label="t('cancel')" severity="secondary" outlined :disabled="cfgSaving" @click="configDialogVisible = false" />
          <Button
            :label="t('save')"
            icon="pi pi-check"
            :loading="cfgSaving"
            data-testid="restic-config-save-btn"
            @click="handleSaveConfig"
          />
        </div>
      </div>
    </Dialog>

    <!-- Dialog 2: Rotate Existing Repository Password -->
    <Dialog
      v-model:visible="changePwdDialogVisible"
      modal
      :header="t('settings.backup.restic.change_pwd_dialog_title')"
      :style="{ width: '480px', maxWidth: '94vw' }"
    >
      <div class="dialog-form" data-testid="restic-change-pwd-dialog">
        <Message severity="info" :closable="false">
          {{ t('settings.backup.restic.change_pwd_hint') }}
        </Message>

        <div class="field-group">
          <label for="restic-old-pwd">{{ t('settings.backup.restic.old_password_label') }}</label>
          <Password
            input-id="restic-old-pwd"
            v-model="chgOldPassword"
            :feedback="false"
            toggle-mask
            fluid
            data-testid="restic-old-pwd-input"
            :input-props="{ autocomplete: 'current-password' }"
          />
        </div>

        <div class="field-group">
          <label for="restic-new-pwd">{{ t('settings.backup.restic.new_password_label') }}</label>
          <Password
            input-id="restic-new-pwd"
            v-model="chgNewPassword"
            :feedback="false"
            toggle-mask
            fluid
            data-testid="restic-new-pwd-input"
            :input-props="{ autocomplete: 'new-password' }"
          />
        </div>

        <div class="field-group">
          <label for="restic-new-pwd-confirm">{{ t('settings.backup.restic.confirm_password_label') }}</label>
          <Password
            input-id="restic-new-pwd-confirm"
            v-model="chgConfirmPassword"
            :feedback="false"
            toggle-mask
            fluid
            data-testid="restic-new-pwd-confirm-input"
            :input-props="{ autocomplete: 'new-password' }"
          />
        </div>

        <Message v-if="chgError" severity="error" :closable="false">{{ chgError }}</Message>

        <div class="dialog-actions">
          <Button :label="t('cancel')" severity="secondary" outlined :disabled="chgSaving" @click="changePwdDialogVisible = false" />
          <Button
            :label="t('settings.backup.restic.change_pwd_submit')"
            icon="pi pi-key"
            :loading="chgSaving"
            data-testid="restic-change-pwd-submit-btn"
            @click="handleChangePassword"
          />
        </div>
      </div>
    </Dialog>

    <!-- Dialog 3: High-Risk Snapshot Restore Confirmation -->
    <Dialog
      v-model:visible="restoreDialogVisible"
      modal
      :header="t('settings.backup.restic.restore_dialog_title')"
      :style="{ width: '540px', maxWidth: '94vw' }"
    >
      <div v-if="restoreTarget" class="dialog-form" data-testid="restic-restore-dialog">
        <Message severity="error" :closable="false">
          <strong>{{ t('settings.backup.restic.restore_warning_title') }}</strong>
          <p class="msg-p">{{ t('settings.backup.restic.restore_warning_detail') }}</p>
        </Message>

        <table class="info-table">
          <tbody>
            <tr>
              <th>{{ t('settings.backup.restic.col_snapshot_id') }}</th>
              <td><code class="path-code">{{ restoreTarget.short_id }}</code></td>
            </tr>
            <tr>
              <th>{{ t('settings.backup.restic.col_time') }}</th>
              <td>{{ restoreTarget.time ? formatDateTime(new Date(restoreTarget.time).getTime()) : '-' }}</td>
            </tr>
            <tr>
              <th>{{ t('settings.backup.restic.col_note') }}</th>
              <td>{{ restoreTarget.note || '-' }}</td>
            </tr>
            <tr>
              <th>{{ t('settings.backup.restic.col_paths') }}</th>
              <td><code class="path-code" :title="(restoreTarget.paths || []).join(', ')">{{ formatSnapshotPaths(restoreTarget.paths) }}</code></td>
            </tr>
          </tbody>
        </table>

        <div class="field-group">
          <label for="restic-restore-confirm">
            {{ t('settings.backup.restic.restore_type_id_prompt', { id: restoreTarget.short_id }) }}
          </label>
          <InputText
            id="restic-restore-confirm"
            v-model="restoreConfirmInput"
            fluid
            :placeholder="restoreTarget.short_id"
            data-testid="restic-restore-confirm-input"
          />
        </div>

        <Message v-if="restoreDialogError" severity="error" :closable="false">{{ restoreDialogError }}</Message>

        <div class="dialog-actions">
          <Button :label="t('cancel')" severity="secondary" outlined :disabled="restoreStarting" @click="restoreDialogVisible = false" />
          <Button
            :label="t('settings.backup.restic.restore_confirm_btn')"
            icon="pi pi-exclamation-triangle"
            severity="danger"
            :loading="restoreStarting"
            :disabled="!canSubmitResticRestore"
            data-testid="restic-restore-confirm-btn"
            @click="handleConfirmResticRestore"
          />
        </div>
      </div>
    </Dialog>

    <!-- Dialog 4: Confirm Manual Restic Full Backup (with Optional Note) -->
    <Dialog
      v-model:visible="runDialogVisible"
      modal
      :header="t('settings.backup.restic.run_dialog_title')"
      :style="{ width: '520px', maxWidth: '94vw' }"
    >
      <div class="dialog-form" data-testid="restic-run-dialog">
        <Message severity="warn" :closable="false">
          {{ t('settings.backup.restic.confirm_run') }}
        </Message>

        <div class="field-group">
          <div class="note-label-row">
            <label for="restic-run-note-input">{{ t('settings.backup.note_label') }}</label>
            <small class="desc-text">{{ runBackupNote.length }} / 200</small>
          </div>
          <InputText
            id="restic-run-note-input"
            v-model="runBackupNote"
            maxlength="200"
            fluid
            :placeholder="t('settings.backup.note_placeholder')"
            data-testid="restic-run-note-input"
            @keyup.enter="handleConfirmRunRestic"
          />
        </div>

        <Message v-if="runDialogError" severity="error" :closable="false">{{ runDialogError }}</Message>

        <div class="dialog-actions">
          <Button :label="t('cancel')" severity="secondary" outlined :disabled="resticTriggering" @click="runDialogVisible = false" />
          <Button
            :label="t('settings.backup.restic.run_confirm_btn')"
            icon="pi pi-save"
            :loading="resticTriggering"
            data-testid="restic-run-confirm-btn"
            @click="handleConfirmRunRestic"
          />
        </div>
      </div>
    </Dialog>

    <!-- Dialog 5: Restic Binary Version Check & Maintenance-Mode Verified Upgrade -->
    <Dialog
      v-model:visible="upgradeDialogVisible"
      modal
      :header="t('settings.backup.restic.upgrade_dialog_title')"
      :style="{ width: '580px', maxWidth: '95vw' }"
    >
      <div class="dialog-form" data-testid="restic-upgrade-dialog">
        <div v-if="upgradeChecking" style="display: flex; align-items: center; gap: 8px; color: var(--fbv-text-muted);">
          <i class="pi pi-spin pi-spinner" />
          <span>{{ t('settings.backup.restic.upgrade_recheck_btn') }}...</span>
        </div>

        <table v-if="upgradeCheckData" class="info-table">
          <tbody>
            <tr>
              <th>{{ t('settings.backup.restic.upgrade_current_version') }}</th>
              <td>
                <Tag
                  :value="upgradeCheckData.restic_installed ? (upgradeCheckData.current_semver ? `v${upgradeCheckData.current_semver}` : upgradeCheckData.current_version) : t('settings.backup.restic.not_installed')"
                  :severity="upgradeCheckData.restic_installed ? 'info' : 'secondary'"
                />
              </td>
            </tr>
            <tr>
              <th>{{ t('settings.backup.restic.upgrade_current_source') }}</th>
              <td class="tag-pair">
                <Tag v-if="upgradeCheckData.restic_installed" :value="resticSourceLabel(upgradeCheckData.current_source)" severity="secondary" />
                <code v-if="upgradeCheckData.current_binary_path" class="path-code">{{ upgradeCheckData.current_binary_path }}</code>
                <span v-else>-</span>
              </td>
            </tr>
            <tr>
              <th>{{ t('settings.backup.restic.upgrade_latest_version') }}</th>
              <td>
                <Tag
                  v-if="upgradeCheckData.online_check_ok && upgradeCheckData.latest_version"
                  :value="`v${upgradeCheckData.latest_version}`"
                  :severity="upgradeCheckData.upgrade_available ? 'warn' : 'success'"
                />
                <span v-else class="desc-text">-</span>
              </td>
            </tr>
            <tr>
              <th>{{ t('settings.backup.restic.upgrade_target_path') }}</th>
              <td><code class="path-code">{{ upgradeCheckData.data_bin_path || '-' }}</code></td>
            </tr>
            <tr v-if="upgradeCheckData.platform_asset">
              <th>{{ t('settings.backup.restic.upgrade_platform_asset') }}</th>
              <td><code class="path-code">{{ upgradeCheckData.platform_asset }}</code></td>
            </tr>
          </tbody>
        </table>

        <Message v-if="upgradeCheckData?.warning" severity="warn" :closable="false">
          {{ upgradeCheckData.warning }}
        </Message>

        <Message v-if="upgradeCheckData?.overridden_by_env" severity="warn" :closable="false">
          {{ t('settings.backup.restic.upgrade_env_override_warning') }}
        </Message>

        <Message v-if="upgradeCheckData && !upgradeCheckData.online_check_ok" severity="warn" :closable="false">
          <div>{{ t('settings.backup.restic.upgrade_offline_error') }}</div>
          <div v-if="upgradeCheckData.error" class="msg-p path-code">{{ upgradeCheckData.error }}</div>
        </Message>

        <Message v-else-if="upgradeCheckData && !upgradeCheckData.upgrade_supported" severity="warn" :closable="false">
          {{ t('settings.backup.restic.upgrade_unsupported_platform') }}
        </Message>

        <Message v-else-if="upgradeCheckData && !upgradeCheckData.data_bin_writable" severity="warn" :closable="false">
          {{ t('settings.backup.restic.upgrade_not_writable', { path: upgradeCheckData.data_bin_path }) }}
        </Message>

        <Message v-else-if="upgradeCheckData && upgradeCheckData.upgrade_available" severity="info" :closable="false">
          {{ t('settings.backup.restic.upgrade_available_notice', { latest: upgradeCheckData.latest_version }) }}
        </Message>

        <Message v-else-if="upgradeCheckData && upgradeCheckData.online_check_ok && !upgradeCheckData.upgrade_available && !upgradeResultData" severity="success" :closable="false">
          {{ t('settings.backup.restic.upgrade_up_to_date', { version: upgradeCheckData.current_semver || upgradeCheckData.latest_version }) }}
        </Message>

        <Message v-if="upgradeCheckData && !upgradeCheckData.maintenance_mode" severity="info" :closable="false" data-testid="restic-upgrade-maintenance-notice">
          {{ t('settings.backup.restic.upgrade_maintenance_required') }}
        </Message>

        <div v-if="upgradeRunning" style="display: flex; flex-direction: column; gap: 8px;">
          <ProgressBar mode="indeterminate" style="height: 8px;" />
          <small class="desc-text">{{ t('settings.backup.restic.upgrade_running_hint') }}</small>
        </div>

        <Message v-if="upgradeResultData" severity="success" :closable="false" data-testid="restic-upgrade-success">
          <strong>{{ t('settings.backup.restic.upgrade_success_title') }}</strong>
          <p class="msg-p">
            {{ t('settings.backup.restic.upgrade_success_detail', {
              version: upgradeResultData.new_version,
              path: upgradeResultData.installed_path,
            }) }}
          </p>
          <p class="msg-p">
            <strong>{{ t('settings.backup.restic.upgrade_sha256_label') }}：</strong>
            <code class="path-code">{{ upgradeResultData.sha256 }}</code>
          </p>
        </Message>

        <Message v-if="upgradeError" severity="error" :closable="false" data-testid="restic-upgrade-error">
          {{ upgradeError }}
        </Message>

        <div class="dialog-actions">
          <Button
            :label="t('settings.backup.restic.upgrade_recheck_btn')"
            icon="pi pi-refresh"
            severity="secondary"
            outlined
            :loading="upgradeChecking"
            :disabled="upgradeRunning"
            @click="handleCheckResticUpgrade"
          />
          <Button
            :label="t('close')"
            severity="secondary"
            outlined
            :disabled="upgradeRunning"
            @click="upgradeDialogVisible = false"
          />
          <Button
            :label="t('settings.backup.restic.upgrade_execute_btn')"
            icon="pi pi-cloud-download"
            severity="warn"
            :loading="upgradeRunning"
            :disabled="!canExecuteResticUpgrade"
            data-testid="restic-upgrade-execute-btn"
            @click="handleExecuteResticUpgrade"
          />
        </div>
      </div>
    </Dialog>

    <!-- Dialog 6: Confirm Restic Snapshot Deletion (Single or Batch, Maintenance Mode Only) -->
    <Dialog
      v-model:visible="deleteDialogVisible"
      modal
      :header="isSingleDeleteMode ? t('settings.backup.restic.delete_single_dialog_title') : t('settings.backup.restic.delete_batch_dialog_title', { count: deleteTargets.length })"
      :style="{ width: '580px', maxWidth: '95vw' }"
    >
      <div v-if="deleteTargets.length > 0" class="dialog-form" data-testid="restic-delete-dialog">
        <Message
          v-if="isDeletingAllSnapshots"
          severity="error"
          :closable="false"
          data-testid="restic-delete-all-warning"
        >
          <strong>{{ t('settings.backup.restic.delete_all_warning_title') }}</strong>
          <p class="msg-p">{{ t('settings.backup.restic.delete_all_warning_detail') }}</p>
        </Message>

        <Message severity="warn" :closable="false">
          {{ t('settings.backup.restic.delete_forget_hint') }}
        </Message>

        <table v-if="isSingleDeleteMode" class="info-table">
          <tbody>
            <tr>
              <th>{{ t('settings.backup.restic.col_snapshot_id') }}</th>
              <td><code class="path-code">{{ deleteTargets[0].short_id }}</code></td>
            </tr>
            <tr>
              <th>{{ t('settings.backup.restic.col_time') }}</th>
              <td>{{ deleteTargets[0].time ? formatDateTime(new Date(deleteTargets[0].time).getTime()) : '-' }}</td>
            </tr>
            <tr>
              <th>{{ t('settings.backup.restic.col_note') }}</th>
              <td>{{ deleteTargets[0].note || '-' }}</td>
            </tr>
            <tr>
              <th>{{ t('settings.backup.restic.col_paths') }}</th>
              <td><code class="path-code">{{ formatSnapshotPaths(deleteTargets[0].paths) }}</code></td>
            </tr>
          </tbody>
        </table>

        <div v-else class="delete-batch-list" data-testid="restic-delete-batch-list">
          <table class="info-table">
            <tbody>
              <tr v-for="snap in deleteTargets" :key="snap.id">
                <td style="width: 110px;"><code class="path-code">{{ snap.short_id }}</code></td>
                <td style="width: 165px;">{{ snap.time ? formatDateTime(new Date(snap.time).getTime()) : '-' }}</td>
                <td>{{ snap.note || '-' }}</td>
              </tr>
            </tbody>
          </table>
        </div>

        <div class="field-group">
          <label for="restic-delete-confirm">
            {{
              isSingleDeleteMode
                ? t('settings.backup.restic.delete_type_id_prompt', { id: deleteTargets[0].short_id })
                : t('settings.backup.restic.delete_type_keyword_prompt', { count: deleteTargets.length })
            }}
          </label>
          <InputText
            id="restic-delete-confirm"
            v-model="deleteConfirmInput"
            fluid
            :placeholder="isSingleDeleteMode ? deleteTargets[0].short_id : 'DELETE'"
            data-testid="restic-delete-confirm-input"
            @keyup.enter="handleConfirmResticDelete"
          />
        </div>

        <Message v-if="deleteDialogError" severity="error" :closable="false">{{ deleteDialogError }}</Message>

        <div class="dialog-actions">
          <Button :label="t('cancel')" severity="secondary" outlined :disabled="deleteStarting" @click="deleteDialogVisible = false" />
          <Button
            :label="isSingleDeleteMode ? t('settings.backup.restic.delete_confirm_single_btn') : t('settings.backup.restic.delete_confirm_batch_btn', { count: deleteTargets.length })"
            icon="pi pi-trash"
            severity="danger"
            :loading="deleteStarting"
            :disabled="!canSubmitResticDelete"
            data-testid="restic-delete-confirm-btn"
            @click="handleConfirmResticDelete"
          />
        </div>
      </div>
    </Dialog>

    <!-- Dialog 7: Confirm Restic Repository Prune (Maintenance Mode Only) -->
    <Dialog
      v-model:visible="pruneDialogVisible"
      modal
      :header="t('settings.backup.restic.prune_dialog_title')"
      :style="{ width: '520px', maxWidth: '94vw' }"
    >
      <div class="dialog-form" data-testid="restic-prune-dialog">
        <Message severity="info" :closable="false">
          <strong>{{ t('settings.backup.restic.prune_info_title') }}</strong>
          <p class="msg-p">{{ t('settings.backup.restic.prune_info_detail') }}</p>
        </Message>

        <Message severity="warn" :closable="false">
          {{ t('settings.backup.restic.prune_performance_hint') }}
        </Message>

        <Message v-if="pruneDialogError" severity="error" :closable="false">{{ pruneDialogError }}</Message>

        <div class="dialog-actions">
          <Button :label="t('cancel')" severity="secondary" outlined :disabled="pruneStarting" @click="pruneDialogVisible = false" />
          <Button
            :label="t('settings.backup.restic.prune_confirm_btn')"
            icon="pi pi-database"
            severity="warn"
            :loading="pruneStarting"
            data-testid="restic-prune-confirm-btn"
            @click="handleConfirmResticPrune"
          />
        </div>
      </div>
    </Dialog>
  </div>
</template>

<style scoped>
.settings-backup {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.page-title {
  margin: 0;
  font-size: 1.45rem;
}

.desc-text {
  margin: 0;
  color: var(--fbv-text-muted);
  font-size: 0.9rem;
}

.bak-card {
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border-color);
  border-radius: 10px;
  padding: 18px 20px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.bak-card h2 {
  margin: 0;
  font-size: 1.15rem;
  display: flex;
  align-items: center;
  gap: 8px;
}

.status-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 14px;
}

.info-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.88rem;
}

.info-table th,
.info-table td {
  padding: 8px 10px;
  border: 1px solid var(--fbv-border-color);
  text-align: left;
}

.info-table th {
  width: 45%;
  background: var(--fbv-surface-subtle);
  font-weight: 600;
}

.tag-pair {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
  align-items: center;
}

.path-code {
  word-break: break-all;
  font-size: 0.8rem;
}

.bullet-list {
  margin: 4px 0;
  padding-left: 20px;
  font-size: 0.88rem;
}

.msg-p {
  margin: 6px 0;
}

.dropzone {
  border: 2px dashed var(--fbv-border-color);
  border-radius: 10px;
  padding: 28px 16px;
  background: var(--fbv-surface-subtle);
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  cursor: pointer;
  text-align: center;
}

.sr-input {
  display: none;
}

.drop-icon {
  font-size: 2rem;
  color: var(--fbv-text-muted);
}

.progress-wrap {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.btn-row {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.restic-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.restic-snapshots {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin-top: 4px;
}

.restic-snapshots h3 {
  margin: 0;
  font-size: 1rem;
}

.snapshots-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.snapshot-search-bar {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.snapshot-search-input {
  width: 240px;
  max-width: 100%;
}

.snapshot-id-cell {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.snapshot-actions-cell {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.delete-batch-list {
  max-height: 220px;
  overflow-y: auto;
  border: 1px solid var(--fbv-border-color);
  border-radius: 6px;
}

.snapshot-note-text {
  display: -webkit-box;
  -webkit-line-clamp: 3;
  -webkit-box-orient: vertical;
  overflow: hidden;
  word-break: break-word;
  line-height: 1.4;
}

.zip-note-field {
  max-width: 560px;
}

.note-label-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.dialog-form {
  display: flex;
  flex-direction: column;
  gap: 14px;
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

.dialog-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 4px;
}

@media (max-width: 900px) {
  .status-grid {
    grid-template-columns: 1fr;
  }
}
</style>

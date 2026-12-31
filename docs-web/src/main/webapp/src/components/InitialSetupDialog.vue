<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import DOMPurify from 'dompurify'
import Dialog from 'primevue/dialog'
import Select from 'primevue/select'
import RadioButton from 'primevue/radiobutton'
import Checkbox from 'primevue/checkbox'
import Button from 'primevue/button'
import Message from 'primevue/message'
import Tag from 'primevue/tag'
import InputText from 'primevue/inputtext'
import Password from 'primevue/password'
import DataTable from 'primevue/datatable'
import Column from 'primevue/column'
import Paginator, { type PageState } from 'primevue/paginator'
import ProgressBar from 'primevue/progressbar'
import { SUPPORTED_LOCALES } from '@/constants/locales'
import { getActiveLocale, setLocale } from '@/i18n'
import { submitInitialSetup, type ResticMigrationSummary } from '@/api/app'
import {
  detectMigrationRestic,
  getResticStatus,
  inspectMigrationRestic,
  restoreMigrationRestic,
  type ResticMigrationInspectResult,
  type ResticSnapshotItem,
} from '@/api/settings'
import { extractApiError } from '@/api/client'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import { useThemeStore } from '@/stores/theme'
import { formatDateTime, formatFileSize } from '@/utils/format'

const props = defineProps<{
  visible: boolean
}>()

const emit = defineEmits<{
  (e: 'completed'): void
  (e: 'logout'): void
}>()

const { t } = useI18n()
const appStore = useAppStore()
const authStore = useAuthStore()
const themeStore = useThemeStore()

// Mode: fresh install vs Restic migration restore
const setupMode = ref<'fresh' | 'migration'>('fresh')

// --- Fresh install state ---
const selectedLocale = ref<string>(getActiveLocale())
const fileEncrypt = ref<boolean | null>(null)
const submitting = ref(false)
const errorMsg = ref('')

// --- Restic migration state ---
const migDetecting = ref(false)
const migDetection = ref<ResticMigrationSummary | null>(null)
const migRepository = ref('')
const migPassword = ref('')
const migUnlocking = ref(false)
const migUnlocked = ref(false)
const migInspect = ref<ResticMigrationInspectResult | null>(null)
const migSearchInput = ref('')
const migActiveQuery = ref('')
const migPage = ref(1)
const migPageSize = ref(10)
const migError = ref('')

const migSelectedSnapshot = ref<ResticSnapshotItem | null>(null)
const migConfirmAck = ref(false)
const migStartingRestore = ref(false)
const migRestoring = ref(false)
const migRestoreCompleted = ref(false)
const migRestorePhase = ref('')
const migRestoreMessage = ref('')
const migRestoreError = ref('')
const migPreRestorePath = ref('')
const migCountdown = ref(8)
let migPollTimer: ReturnType<typeof setInterval> | null = null
let migCountdownTimer: ReturnType<typeof setInterval> | null = null

const effectiveVisible = computed(
  () => props.visible || migRestoring.value || migRestoreCompleted.value,
)

const sanitizedEncryptMessage = computed(() =>
  DOMPurify.sanitize(t('settings.config.first_time_encrypt_message')),
)

const canSubmitFresh = computed(
  () => !submitting.value && Boolean(selectedLocale.value) && fileEncrypt.value !== null,
)

const canUnlockMigration = computed(
  () =>
    !migUnlocking.value
    && !migRestoring.value
    && Boolean(migDetection.value?.restic_installed)
    && migPassword.value.length > 0,
)

const canStartMigrationRestore = computed(
  () =>
    !migStartingRestore.value
    && !migRestoring.value
    && Boolean(migSelectedSnapshot.value)
    && migConfirmAck.value,
)

function stopMigrationPolling() {
  if (migPollTimer) {
    clearInterval(migPollTimer)
    migPollTimer = null
  }
}

function stopMigrationCountdown() {
  if (migCountdownTimer) {
    clearInterval(migCountdownTimer)
    migCountdownTimer = null
  }
}

function sourceLabel(source?: string): string {
  if (source === 'env') return t('settings.backup.restic.source_env')
  if (source === 'data_bin') return t('settings.backup.restic.source_data_bin')
  if (source === 'portable_bin') return t('settings.backup.restic.source_portable_bin')
  if (source === 'path') return t('settings.backup.restic.source_path')
  if (source === 'system') return t('settings.backup.restic.source_system')
  return source || ''
}

function phaseLabel(phase?: string, snapshotId?: string): string {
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
  return ''
}

function applyDetectionSummary(summary: ResticMigrationSummary | null, autoSelectMode = false) {
  migDetection.value = summary
  if (summary && !migRepository.value) {
    migRepository.value = summary.default_repository || ''
  }
  if (autoSelectMode && summary?.repo_detected) {
    setupMode.value = 'migration'
  }
}

async function refreshMigrationDetection(autoSelectMode = false) {
  migDetecting.value = true
  try {
    const summary = await detectMigrationRestic()
    applyDetectionSummary(summary, autoSelectMode)
  } catch {
    if (appStore.info?.restic_migration) {
      applyDetectionSummary(appStore.info.restic_migration, autoSelectMode)
    }
  } finally {
    migDetecting.value = false
  }
}

watch(
  () => props.visible,
  (val) => {
    if (val && !migRestoring.value && !migRestoreCompleted.value) {
      selectedLocale.value = getActiveLocale()
      fileEncrypt.value = null
      errorMsg.value = ''
      migError.value = ''
      migRestoreError.value = ''
      migPassword.value = ''
      migUnlocked.value = false
      migInspect.value = null
      migSelectedSnapshot.value = null
      migConfirmAck.value = false
      migSearchInput.value = ''
      migActiveQuery.value = ''
      migPage.value = 1
      setupMode.value = 'fresh'

      if (appStore.info?.restic_migration) {
        migRepository.value = appStore.info.restic_migration.default_repository || ''
        applyDetectionSummary(appStore.info.restic_migration, true)
      } else {
        migRepository.value = ''
        void refreshMigrationDetection(true)
      }
    }
  },
  { immediate: true },
)

async function onLocalePreviewChange() {
  if (selectedLocale.value) {
    await setLocale(selectedLocale.value, true)
  }
}

async function onSubmitFresh() {
  if (!canSubmitFresh.value || fileEncrypt.value === null) return
  submitting.value = true
  errorMsg.value = ''
  try {
    await submitInitialSetup(selectedLocale.value, fileEncrypt.value)
    await setLocale(selectedLocale.value, true)
    await Promise.all([appStore.refresh(), themeStore.loadBranding()])
    emit('completed')
  } catch (err) {
    errorMsg.value = extractApiError(err).message
  } finally {
    submitting.value = false
  }
}

async function loadMigrationSnapshots(page = 1) {
  if (!migPassword.value) return
  migUnlocking.value = true
  migError.value = ''
  try {
    const res = await inspectMigrationRestic({
      repository: migRepository.value.trim(),
      password: migPassword.value,
      page,
      page_size: migPageSize.value,
      q: migActiveQuery.value,
    })
    migInspect.value = res
    migPage.value = res.page
    migUnlocked.value = true
    migSelectedSnapshot.value = null
    migConfirmAck.value = false
  } catch (err) {
    const apiErr = extractApiError(err)
    if (apiErr.type === 'InvalidResticPassword') {
      migError.value = t('settings.backup.restic.invalid_repo_password')
    } else if (apiErr.type === 'ResticRepoNotFound') {
      migError.value = t('settings.config.initial_setup_mig_repo_not_found')
    } else {
      migError.value = apiErr.message || t('settings.backup.restic.load_failed')
    }
  } finally {
    migUnlocking.value = false
  }
}

function handleMigSearch() {
  migActiveQuery.value = migSearchInput.value.trim()
  void loadMigrationSnapshots(1)
}

function handleClearMigSearch() {
  migSearchInput.value = ''
  if (migActiveQuery.value) {
    migActiveQuery.value = ''
    void loadMigrationSnapshots(1)
  }
}

function onMigPageChange(ev: PageState) {
  migPageSize.value = ev.rows
  void loadMigrationSnapshots(ev.page + 1)
}

function selectSnapshotForRestore(snapshot: ResticSnapshotItem) {
  migSelectedSnapshot.value = snapshot
  migConfirmAck.value = false
  migRestoreError.value = ''
}

function goToLoginAfterMigration() {
  stopMigrationPolling()
  stopMigrationCountdown()
  void authStore.logout().catch(() => {}).finally(() => {
    window.location.hash = '#/login'
    window.location.reload()
  })
}

function startMigrationCountdown() {
  stopMigrationCountdown()
  migCountdown.value = 8
  migCountdownTimer = setInterval(() => {
    migCountdown.value--
    if (migCountdown.value <= 0) {
      goToLoginAfterMigration()
    }
  }, 1000)
}

async function pollMigrationRestoreStatus() {
  try {
    const status = await getResticStatus(1, 1)
    migRestorePhase.value = status.last_phase || ''
    migRestoreMessage.value = status.last_message || ''
    if (!status.running && !status.restoring) {
      stopMigrationPolling()
      migRestoring.value = false
      if (status.last_operation === 'RESTORE' && status.last_status === 'SUCCESS') {
        migRestoreCompleted.value = true
        migPreRestorePath.value = status.last_pre_restore_storage_path || ''
        startMigrationCountdown()
      } else if (status.last_status === 'FAILED') {
        migRestoreError.value = status.last_error || t('settings.backup.restic.restore_failed')
      }
    }
  } catch (err) {
    // During/after session wipe, keep polling briefly or let user go to login
    const apiErr = extractApiError(err)
    if (apiErr.status === 403) {
      stopMigrationPolling()
      migRestoring.value = false
      migRestoreCompleted.value = true
      startMigrationCountdown()
    }
  }
}

async function handleStartMigrationRestore() {
  if (!canStartMigrationRestore.value || !migSelectedSnapshot.value) return
  migStartingRestore.value = true
  migRestoreError.value = ''
  migError.value = ''
  try {
    const targetId = migSelectedSnapshot.value.short_id || migSelectedSnapshot.value.id
    await restoreMigrationRestic({
      repository: migRepository.value.trim(),
      password: migPassword.value,
      snapshot_id: targetId,
    })
    migRestoring.value = true
    migRestorePhase.value = 'RESTORE_VERIFY'
    stopMigrationPolling()
    migPollTimer = setInterval(() => {
      void pollMigrationRestoreStatus()
    }, 2000)
    void pollMigrationRestoreStatus()
  } catch (err) {
    const apiErr = extractApiError(err)
    if (apiErr.type === 'InvalidResticPassword') {
      migRestoreError.value = t('settings.backup.restic.invalid_repo_password')
    } else if (apiErr.type === 'ResticRepoNotFound') {
      migRestoreError.value = t('settings.config.initial_setup_mig_repo_not_found')
    } else {
      migRestoreError.value = apiErr.message || t('settings.backup.restic.restore_failed')
    }
  } finally {
    migStartingRestore.value = false
  }
}

onUnmounted(() => {
  stopMigrationPolling()
  stopMigrationCountdown()
})
</script>

<template>
  <Dialog
    :visible="effectiveVisible"
    modal
    :closable="false"
    :close-on-escape="false"
    :dismissable-mask="false"
    :draggable="false"
    :style="{ width: setupMode === 'migration' ? '54rem' : '38rem', maxWidth: '96vw' }"
    data-testid="initial-setup-dialog"
  >
    <template #header>
      <div class="init-header-row">
        <div style="display: flex; align-items: center; gap: 8px; font-weight: 700; font-size: 1.1rem;">
          <i class="pi pi-cog" style="color: var(--p-primary-color);" />
          <span>{{ t('settings.config.initial_setup_title') }}</span>
        </div>
        <Select
          v-if="!migRestoring && !migRestoreCompleted"
          v-model="selectedLocale"
          :options="SUPPORTED_LOCALES"
          option-label="label"
          option-value="code"
          :disabled="submitting"
          size="small"
          style="width: 15.5rem; max-width: 50%;"
          data-testid="initial-setup-header-locale"
          @change="onLocalePreviewChange"
        />
      </div>
    </template>

    <div style="display: flex; flex-direction: column; gap: 14px;">
      <!-- Mode selector cards (hidden while actively restoring or done) -->
      <div v-if="!migRestoring && !migRestoreCompleted" class="mode-grid">
        <button
          type="button"
          class="mode-card"
          :class="{ active: setupMode === 'fresh' }"
          :disabled="submitting || migUnlocking"
          data-testid="initial-setup-mode-fresh"
          @click="setupMode = 'fresh'"
        >
          <div class="mode-card-title">
            <i class="pi pi-sparkles" />
            <span>{{ t('settings.config.initial_setup_mode_fresh_title') }}</span>
          </div>
          <p class="mode-card-desc">{{ t('settings.config.initial_setup_mode_fresh_desc') }}</p>
        </button>

        <button
          type="button"
          class="mode-card"
          :class="{ active: setupMode === 'migration' }"
          :disabled="submitting || migUnlocking"
          data-testid="initial-setup-mode-migration"
          @click="setupMode = 'migration'"
        >
          <div class="mode-card-title">
            <i class="pi pi-history" />
            <span>{{ t('settings.config.initial_setup_mode_migration_title') }}</span>
            <Tag
              v-if="migDetection?.repo_detected"
              :value="t('settings.config.initial_setup_repo_detected_badge')"
              severity="success"
              data-testid="initial-setup-repo-detected-badge"
            />
          </div>
          <p class="mode-card-desc">{{ t('settings.config.initial_setup_mode_migration_desc') }}</p>
        </button>
      </div>

      <!-- Highlight banner if existing Restic repository was automatically detected -->
      <Message
        v-if="migDetection?.repo_detected && !migRestoring && !migRestoreCompleted && setupMode === 'migration' && !migUnlocked"
        severity="success"
        :closable="false"
        data-testid="initial-setup-repo-detected-banner"
      >
        {{ t('settings.config.initial_setup_repo_detected_banner') }}
      </Message>

      <!-- ===================== MODE A: FRESH INSTALL ===================== -->
      <template v-if="setupMode === 'fresh' && !migRestoring && !migRestoreCompleted">
        <p style="margin: 0; color: var(--fbv-text-muted); font-size: 0.92rem;">
          {{ t('settings.config.initial_setup_desc') }}
        </p>

        <Message v-if="errorMsg" severity="error" :closable="false">{{ errorMsg }}</Message>

        <div class="fbv-form-frame">
          <div style="font-weight: 600; margin-bottom: 6px;">
            1. {{ t('settings.config.initial_setup_lang_title') }}
          </div>
          <p style="margin: 0 0 8px; font-size: 0.85rem; color: var(--fbv-text-muted);">
            {{ t('settings.config.initial_setup_lang_hint') }}
          </p>
          <Select
            v-model="selectedLocale"
            :options="SUPPORTED_LOCALES"
            option-label="label"
            option-value="code"
            :disabled="submitting"
            style="width: 100%;"
            data-testid="initial-setup-locale"
            @change="onLocalePreviewChange"
          />
        </div>

        <div class="fbv-form-frame">
          <div style="font-weight: 600; margin-bottom: 6px;">
            2. {{ t('settings.config.first_time_encrypt_title') }}
          </div>
          <div
            style="margin: 0 0 12px; font-size: 0.85rem; color: var(--fbv-text-muted); line-height: 1.5;"
            v-html="sanitizedEncryptMessage"
          />
          <div style="display: flex; flex-direction: column; gap: 10px;">
            <label style="display: flex; align-items: center; gap: 8px; cursor: pointer; font-weight: 600;">
              <RadioButton
                v-model="fileEncrypt"
                input-id="initEncryptFalse"
                name="initFileEncrypt"
                :value="false"
                :disabled="submitting"
              />
              <span>{{ t('settings.config.lock_unencrypted_btn') }}</span>
            </label>
            <label style="display: flex; align-items: center; gap: 8px; cursor: pointer; font-weight: 600;">
              <RadioButton
                v-model="fileEncrypt"
                input-id="initEncryptTrue"
                name="initFileEncrypt"
                :value="true"
                :disabled="submitting"
              />
              <span>{{ t('settings.config.lock_encrypted_btn') }}</span>
            </label>
          </div>
        </div>

        <div v-if="submitting" style="text-align: center; color: var(--p-primary-color); font-size: 0.9rem;">
          <i class="pi pi-spin pi-spinner" style="margin-right: 6px;" />
          {{ t('settings.config.file_encrypt_processing') }}
        </div>
      </template>

      <!-- ===================== MODE B: RESTIC MIGRATION RESTORE ===================== -->
      <template v-else-if="migRestoreCompleted">
        <Message severity="success" :closable="false" data-testid="initial-setup-mig-done-banner">
          <strong>{{ t('settings.config.initial_setup_mig_restore_done_title') }}</strong>
          <p class="mig-msg-p">{{ t('settings.config.initial_setup_mig_restore_done_desc') }}</p>
          <p v-if="migPreRestorePath" class="mig-msg-p">
            <strong>{{ t('settings.backup.restic.pre_restore_preserved_label') }}：</strong>
            <code class="mig-code">{{ migPreRestorePath }}</code>
          </p>
        </Message>
        <div style="display: flex; justify-content: flex-end;">
          <Button
            :label="`${t('settings.backup.goto_login_button')} (${migCountdown}s)`"
            icon="pi pi-sign-in"
            severity="success"
            data-testid="initial-setup-mig-goto-login-btn"
            @click="goToLoginAfterMigration"
          />
        </div>
      </template>

      <template v-else-if="migRestoring">
        <div class="fbv-form-frame" style="display: flex; flex-direction: column; gap: 12px;" data-testid="initial-setup-mig-progress">
          <div style="font-weight: 600; display: flex; align-items: center; gap: 8px;">
            <i class="pi pi-spin pi-spinner" style="color: var(--p-primary-color);" />
            <span>{{ t('settings.config.initial_setup_mig_restoring_title') }}</span>
          </div>
          <ProgressBar mode="indeterminate" style="height: 10px;" />
          <div style="font-size: 0.9rem; color: var(--fbv-text-muted);">
            {{ phaseLabel(migRestorePhase, migSelectedSnapshot?.short_id) || migRestoreMessage }}
          </div>
        </div>
      </template>

      <template v-else>
        <!-- Restic CLI Status -->
        <div class="fbv-form-frame mig-cli-bar">
          <div class="mig-cli-info">
            <strong>{{ t('settings.backup.restic.cli_status') }}：</strong>
            <Tag
              :value="migDetection?.restic_installed ? (migDetection.restic_version || t('settings.backup.restic.installed')) : t('settings.backup.restic.not_installed')"
              :severity="migDetection?.restic_installed ? 'success' : 'danger'"
            />
            <Tag
              v-if="migDetection?.restic_installed && migDetection.restic_source && migDetection.restic_source !== 'none'"
              :value="sourceLabel(migDetection.restic_source)"
              severity="secondary"
            />
          </div>
          <Button
            :label="t('settings.config.initial_setup_mig_redetect')"
            icon="pi pi-refresh"
            size="small"
            severity="secondary"
            outlined
            :loading="migDetecting"
            data-testid="initial-setup-mig-redetect-btn"
            @click="refreshMigrationDetection(false)"
          />
        </div>

        <Message v-if="migDetection?.restic_binary_warning" severity="warn" :closable="false">
          {{ migDetection.restic_binary_warning }}
        </Message>

        <Message v-if="migDetection && !migDetection.restic_installed" severity="error" :closable="false">
          <strong>{{ t('settings.backup.restic.disabled_title') }}</strong>
          <p class="mig-msg-p">{{ t('settings.backup.restic.not_installed_hint') }}</p>
        </Message>

        <!-- Repository & single password unlock -->
        <div class="fbv-form-frame" style="display: flex; flex-direction: column; gap: 10px;">
          <div class="mig-field">
            <label for="init-mig-repo">{{ t('settings.backup.restic.repository') }}</label>
            <InputText
              id="init-mig-repo"
              v-model="migRepository"
              fluid
              :placeholder="t('settings.config.initial_setup_mig_repo_placeholder')"
              :disabled="migUnlocking || !migDetection?.restic_installed"
              data-testid="initial-setup-mig-repo-input"
            />
            <small class="mig-hint">
              {{ t('settings.backup.restic.repo_input_hint', { defaultPath: migDetection?.default_repository || '/backup' }) }}
            </small>
          </div>

          <div class="mig-field">
            <label for="init-mig-pwd">{{ t('settings.config.initial_setup_mig_password_label') }}</label>
            <Password
              input-id="init-mig-pwd"
              v-model="migPassword"
              :feedback="false"
              toggle-mask
              fluid
              :placeholder="t('settings.config.initial_setup_mig_password_placeholder')"
              :disabled="migUnlocking || !migDetection?.restic_installed"
              data-testid="initial-setup-mig-pwd-input"
              :input-props="{ autocomplete: 'current-password' }"
              @keyup.enter="canUnlockMigration && loadMigrationSnapshots(1)"
            />
          </div>

          <div style="display: flex; justify-content: flex-end;">
            <Button
              :label="t('settings.config.initial_setup_mig_unlock_btn')"
              icon="pi pi-unlock"
              :loading="migUnlocking"
              :disabled="!canUnlockMigration"
              data-testid="initial-setup-mig-unlock-btn"
              @click="loadMigrationSnapshots(1)"
            />
          </div>
        </div>

        <Message v-if="migError" severity="error" :closable="false" data-testid="initial-setup-mig-error">
          {{ migError }}
        </Message>

        <!-- Inline Restore Confirmation (once snapshot selected) -->
        <div v-if="migUnlocked && migSelectedSnapshot" class="fbv-form-frame mig-confirm-box" data-testid="initial-setup-mig-confirm-box">
          <div style="font-weight: 700; display: flex; align-items: center; gap: 8px; color: var(--p-red-600, #dc2626);">
            <i class="pi pi-exclamation-triangle" />
            <span>{{ t('settings.config.initial_setup_mig_confirm_title') }}</span>
          </div>

          <Message severity="warn" :closable="false">
            {{ t('settings.config.initial_setup_mig_confirm_warning') }}
          </Message>

          <table class="mig-summary-table">
            <tbody>
              <tr>
                <th>{{ t('settings.backup.restic.col_snapshot_id') }}</th>
                <td><code class="mig-code">{{ migSelectedSnapshot.short_id }}</code></td>
              </tr>
              <tr>
                <th>{{ t('settings.backup.restic.col_time') }}</th>
                <td>{{ migSelectedSnapshot.time ? formatDateTime(new Date(migSelectedSnapshot.time).getTime()) : '-' }}</td>
              </tr>
              <tr>
                <th>{{ t('settings.backup.restic.col_note') }}</th>
                <td>{{ migSelectedSnapshot.note || '-' }}</td>
              </tr>
              <tr>
                <th>{{ t('settings.backup.restic.col_size') }}</th>
                <td>{{ migSelectedSnapshot.total_size_bytes != null ? formatFileSize(migSelectedSnapshot.total_size_bytes) : '-' }}</td>
              </tr>
            </tbody>
          </table>

          <label style="display: flex; align-items: center; gap: 8px; cursor: pointer; font-weight: 600;">
            <Checkbox
              v-model="migConfirmAck"
              binary
              input-id="initMigConfirmAck"
              data-testid="initial-setup-mig-confirm-ack"
            />
            <span>{{ t('settings.config.initial_setup_mig_confirm_ack') }}</span>
          </label>

          <Message v-if="migRestoreError" severity="error" :closable="false">
            {{ migRestoreError }}
          </Message>

          <div style="display: flex; justify-content: space-between; gap: 8px; flex-wrap: wrap;">
            <Button
              :label="t('settings.config.initial_setup_mig_back_to_list')"
              icon="pi pi-arrow-left"
              severity="secondary"
              outlined
              :disabled="migStartingRestore"
              @click="migSelectedSnapshot = null"
            />
            <Button
              :label="t('settings.config.initial_setup_mig_start_restore_btn')"
              icon="pi pi-history"
              severity="danger"
              :loading="migStartingRestore"
              :disabled="!canStartMigrationRestore"
              data-testid="initial-setup-mig-start-restore-btn"
              @click="handleStartMigrationRestore"
            />
          </div>
        </div>

        <!-- Unlocked Snapshots Table -->
        <div v-else-if="migUnlocked && migInspect" class="fbv-form-frame" style="display: flex; flex-direction: column; gap: 10px;" data-testid="initial-setup-mig-snapshots">
          <div class="mig-snap-toolbar">
            <span style="font-weight: 600; font-size: 0.92rem;">
              {{ t('settings.config.initial_setup_mig_unlocked_summary', { count: migInspect.total_snapshots_all }) }}
            </span>
            <div style="display: flex; gap: 6px; align-items: center;">
              <InputText
                v-model="migSearchInput"
                size="small"
                :placeholder="t('settings.backup.restic.search_placeholder')"
                style="width: 190px;"
                @keyup.enter="handleMigSearch"
              />
              <Button
                :label="t('settings.backup.restic.search_btn')"
                icon="pi pi-search"
                size="small"
                severity="secondary"
                outlined
                :loading="migUnlocking"
                @click="handleMigSearch"
              />
              <Button
                v-if="migActiveQuery || migSearchInput"
                icon="pi pi-times"
                size="small"
                severity="secondary"
                text
                @click="handleClearMigSearch"
              />
            </div>
          </div>

          <DataTable :value="migInspect.snapshots || []" size="small" striped-rows>
            <template #empty>
              {{ migActiveQuery ? t('settings.backup.restic.no_matching_snapshots') : t('settings.backup.restic.no_snapshots') }}
            </template>
            <Column field="short_id" :header="t('settings.backup.restic.col_snapshot_id')" style="width: 105px">
              <template #body="{ data }">
                <code class="mig-code">{{ data.short_id }}</code>
              </template>
            </Column>
            <Column field="time" :header="t('settings.backup.restic.col_time')" style="width: 160px">
              <template #body="{ data }">
                {{ data.time ? formatDateTime(new Date(data.time).getTime()) : '-' }}
              </template>
            </Column>
            <Column field="note" :header="t('settings.backup.restic.col_note')">
              <template #body="{ data }">
                <span v-if="data.note">{{ data.note }}</span>
                <span v-else class="mig-hint">-</span>
              </template>
            </Column>
            <Column :header="t('settings.backup.restic.col_size')" style="width: 95px">
              <template #body="{ data }">
                {{ data.total_size_bytes != null ? formatFileSize(data.total_size_bytes) : '-' }}
              </template>
            </Column>
            <Column :header="t('settings.backup.restic.col_actions')" style="width: 120px">
              <template #body="{ data }">
                <Button
                  :label="t('settings.config.initial_setup_mig_select_restore')"
                  icon="pi pi-history"
                  severity="danger"
                  outlined
                  size="small"
                  data-testid="initial-setup-mig-pick-btn"
                  @click="selectSnapshotForRestore(data)"
                />
              </template>
            </Column>
          </DataTable>

          <Paginator
            v-if="migInspect.total_snapshots > 0"
            :rows="migPageSize"
            :first="(migPage - 1) * migPageSize"
            :total-records="migInspect.total_snapshots"
            :rows-per-page-options="[10, 20, 50]"
            @page="onMigPageChange"
          />
        </div>
      </template>
    </div>

    <template #footer>
      <div style="width: 100%; display: flex; justify-content: space-between; align-items: center;">
        <Button
          v-if="!migRestoring && !migRestoreCompleted"
          :label="t('index.logout')"
          icon="pi pi-power-off"
          severity="secondary"
          text
          :disabled="submitting"
          @click="emit('logout')"
        />
        <span v-else />
        <Button
          v-if="setupMode === 'fresh' && !migRestoring && !migRestoreCompleted"
          :label="t('settings.config.initial_setup_submit')"
          icon="pi pi-check"
          :disabled="!canSubmitFresh"
          :loading="submitting"
          data-testid="initial-setup-submit"
          @click="onSubmitFresh"
        />
      </div>
    </template>
  </Dialog>
</template>

<style scoped>
.init-header-row {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.mode-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
}

.mode-card {
  text-align: left;
  padding: 12px 14px;
  border-radius: 8px;
  border: 2px solid var(--fbv-border-color);
  background: var(--fbv-surface-card);
  color: inherit;
  cursor: pointer;
  transition: border-color 0.15s, background-color 0.15s;
}

.mode-card:hover {
  border-color: var(--p-primary-color);
}

.mode-card.active {
  border-color: var(--p-primary-color);
  background: color-mix(in srgb, var(--p-primary-color) 8%, var(--fbv-surface-card));
}

.mode-card-title {
  display: flex;
  align-items: center;
  gap: 6px;
  font-weight: 700;
  font-size: 0.95rem;
  flex-wrap: wrap;
}

.mode-card-desc {
  margin: 6px 0 0;
  font-size: 0.82rem;
  color: var(--fbv-text-muted);
  line-height: 1.4;
}

.mig-cli-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.mig-cli-info {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.mig-field {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.mig-field label {
  font-weight: 600;
  font-size: 0.88rem;
}

.mig-hint {
  color: var(--fbv-text-muted);
  font-size: 0.82rem;
}

.mig-msg-p {
  margin: 6px 0 0;
}

.mig-code {
  font-size: 0.82rem;
  word-break: break-all;
}

.mig-snap-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.mig-confirm-box {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.mig-summary-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.86rem;
}

.mig-summary-table th,
.mig-summary-table td {
  padding: 6px 10px;
  border: 1px solid var(--fbv-border-color);
  text-align: left;
}

.mig-summary-table th {
  width: 32%;
  background: var(--fbv-surface-subtle);
  font-weight: 600;
}

@media (max-width: 720px) {
  .mode-grid {
    grid-template-columns: 1fr;
  }
}
</style>

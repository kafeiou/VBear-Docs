<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { useConfirm } from 'primevue/useconfirm'
import Button from 'primevue/button'
import Tag from 'primevue/tag'
import ProgressBar from 'primevue/progressbar'
import Message from 'primevue/message'
import { getBackupInfo, uploadRestoreBackup, type BackupInfoData } from '@/api/settings'
import { extractApiError } from '@/api/client'
import { useAuthStore } from '@/stores/auth'
import { formatFileSize } from '@/utils/format'

const { t } = useI18n()
const confirm = useConfirm()
const authStore = useAuthStore()

const info = ref<BackupInfoData>({})
const backupFile = ref<File | null>(null)
const downloading = ref(false)
const restoring = ref(false)
const progress = ref(0)
const restoreSuccess = ref(false)
const restoreError = ref('')
const countdown = ref(5)
let countdownTimer: ReturnType<typeof setInterval> | null = null

async function loadInfo() {
  try {
    info.value = await getBackupInfo()
  } catch {
    info.value = {}
  }
}

function downloadBackup() {
  downloading.value = true
  window.location.href = 'api/backup'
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
})

onUnmounted(() => {
  if (countdownTimer) clearInterval(countdownTimer)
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

    <!-- 2. Export Backup -->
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

    <!-- 3. Restore Backup -->
    <section class="bak-card restore-card">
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
}

@media (max-width: 900px) {
  .status-grid {
    grid-template-columns: 1fr;
  }
}
</style>

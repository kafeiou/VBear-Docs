<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import DOMPurify from 'dompurify'
import qrcode from 'qrcode-generator'
import { useConfirm } from 'primevue/useconfirm'
import { useToast } from 'primevue/usetoast'
import Button from 'primevue/button'
import Tag from 'primevue/tag'
import InputText from 'primevue/inputtext'
import Password from 'primevue/password'
import Select from 'primevue/select'
import Dialog from 'primevue/dialog'
import Message from 'primevue/message'
import Divider from 'primevue/divider'
import {
  createOwnApiKey,
  disableTotp,
  enableTotp,
  listOwnApiKeys,
  testTotpCode,
} from '@/api/settings'
import { revokeApiKey, type UserApiKeyItem } from '@/api/user'
import { extractApiError } from '@/api/client'
import { useAuthStore } from '@/stores/auth'
import { useThemeStore } from '@/stores/theme'
import { formatDate, formatDateTime } from '@/utils/format'

const { t } = useI18n()
const confirm = useConfirm()
const toast = useToast()
const authStore = useAuthStore()
const themeStore = useThemeStore()

const isImpersonating = computed(() => authStore.isImpersonating)
const totpEnabled = computed(() => Boolean(authStore.user.totp_enabled))
const appName = computed(() => themeStore.appName || 'VBear')

// 2FA TOTP state
const secret = ref('')
const testCode = ref('')
const testSuccess = ref<boolean | null>(null)
const testingTotp = ref(false)
const disableDialogVisible = ref(false)
const disablePassword = ref('')
const disablingTotp = ref(false)

const qrSvgHtml = computed(() => {
  if (!secret.value || !authStore.user.username) return ''
  const otpUri = `otpauth://totp/VBear:${encodeURIComponent(authStore.user.username)}?secret=${encodeURIComponent(secret.value)}&issuer=VBear`
  const qr = qrcode(0, 'M')
  qr.addData(otpUri)
  qr.make()
  return DOMPurify.sanitize(qr.createSvgTag({ cellSize: 4, margin: 2 }))
})

// API Keys state
const apiKeys = ref<UserApiKeyItem[]>([])
const apiKeysMax = ref(20)
const apiKeysLoading = ref(false)
const creatingKey = ref(false)
const newKey = reactive({
  name: '',
  expires_in_days: 'NEVER',
})
const createdPlaintext = ref('')
const createdCopied = ref(false)
const apiKeyError = ref('')

const expiryOptions = computed(() => [
  { label: t('settings.security.apikey_expiry_never'), value: 'NEVER' },
  { label: `30 ${t('settings.security.apikey_days')}`, value: '30' },
  { label: `90 ${t('settings.security.apikey_days')}`, value: '90' },
  { label: `180 ${t('settings.security.apikey_days')}`, value: '180' },
  { label: `365 ${t('settings.security.apikey_days')}`, value: '365' },
])

async function loadApiKeys() {
  if (isImpersonating.value) return
  apiKeysLoading.value = true
  try {
    const res = await listOwnApiKeys()
    apiKeys.value = res.keys
    apiKeysMax.value = res.max_keys
  } catch {
    apiKeys.value = []
  } finally {
    apiKeysLoading.value = false
  }
}

function handleEnableTotp() {
  if (isImpersonating.value) return
  confirm.require({
    header: t('settings.security.enable_totp'),
    message: t('settings.security.enable_totp_message'),
    icon: 'pi pi-shield',
    acceptLabel: t('ok'),
    rejectLabel: t('cancel'),
    accept: async () => {
      try {
        const res = await enableTotp()
        secret.value = res.secret
        testSuccess.value = null
        testCode.value = ''
        await authStore.refreshUser()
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

async function handleTestTotp() {
  if (!testCode.value.trim() || testingTotp.value) return
  testingTotp.value = true
  try {
    await testTotpCode(testCode.value.trim())
    testSuccess.value = true
  } catch {
    testSuccess.value = false
  } finally {
    testingTotp.value = false
  }
}

function openDisableTotp() {
  if (isImpersonating.value) return
  disablePassword.value = ''
  disableDialogVisible.value = true
}

async function submitDisableTotp() {
  if (disablingTotp.value) return
  disablingTotp.value = true
  try {
    await disableTotp(disablePassword.value)
    disableDialogVisible.value = false
    secret.value = ''
    testSuccess.value = null
    await authStore.refreshUser()
    toast.add({
      severity: 'success',
      summary: t('ok'),
      detail: t('settings.security.disable_totp.disable_totp'),
      life: 2500,
    })
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('settings.monitoring.reindex_phase_ERROR'),
      detail: extractApiError(err).message,
      life: 4000,
    })
  } finally {
    disablingTotp.value = false
  }
}

async function handleCreateApiKey() {
  if (!newKey.name.trim() || creatingKey.value || isImpersonating.value) return
  creatingKey.value = true
  apiKeyError.value = ''
  createdPlaintext.value = ''
  try {
    const res = await createOwnApiKey({
      name: newKey.name.trim(),
      expires_in_days: newKey.expires_in_days && newKey.expires_in_days !== 'NEVER' ? newKey.expires_in_days : undefined,
    })
    createdPlaintext.value = res.key
    createdCopied.value = false
    newKey.name = ''
    newKey.expires_in_days = 'NEVER'
    await loadApiKeys()
  } catch (err) {
    apiKeyError.value = extractApiError(err).message || t('settings.monitoring.reindex_phase_ERROR')
  } finally {
    creatingKey.value = false
  }
}

async function copyCreatedKey() {
  if (!createdPlaintext.value) return
  try {
    await navigator.clipboard.writeText(createdPlaintext.value)
  } catch {
    const ta = document.createElement('textarea')
    ta.value = createdPlaintext.value
    ta.style.position = 'fixed'
    ta.style.opacity = '0'
    document.body.appendChild(ta)
    ta.select()
    document.execCommand('copy')
    document.body.removeChild(ta)
  }
  createdCopied.value = true
  setTimeout(() => {
    createdCopied.value = false
  }, 2000)
}

function handleRevokeKey(k: UserApiKeyItem) {
  if (isImpersonating.value) return
  confirm.require({
    header: t('settings.security.apikey_revoke_title'),
    message: t('settings.security.apikey_revoke_confirm', { name: k.name }),
    icon: 'pi pi-exclamation-triangle',
    acceptLabel: t('settings.security.apikey_revoke_btn'),
    rejectLabel: t('cancel'),
    acceptClass: 'p-button-danger',
    accept: async () => {
      try {
        await revokeApiKey(k.id)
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

onMounted(async () => {
  await authStore.refreshUser()
  await loadApiKeys()
})
</script>

<template>
  <div class="settings-security" data-testid="settings-security-view">
    <div class="header-row">
      <h1 class="page-title" v-html="DOMPurify.sanitize(t('settings.security.title'))" />
      <Tag
        :value="totpEnabled ? t('enabled') : t('disabled')"
        :severity="totpEnabled ? 'success' : 'danger'"
        data-testid="totp-status-tag"
      />
    </div>

    <Message v-if="isImpersonating" severity="warn" :closable="false">
      {{ t('impersonation.sensitive_action_disabled') }}
    </Message>

    <!-- 2FA TOTP Card -->
    <div class="sec-card">
      <div v-if="!totpEnabled" class="totp-intro">
        <p v-html="DOMPurify.sanitize(t('settings.security.message_1', { appName }))" />
        <ul>
          <li v-html="DOMPurify.sanitize(t('settings.security.message_google_authenticator'))" />
          <li v-html="DOMPurify.sanitize(t('settings.security.message_duo_mobile'))" />
          <li v-html="DOMPurify.sanitize(t('settings.security.message_authenticator'))" />
        </ul>
        <p v-html="DOMPurify.sanitize(t('settings.security.message_2', { appName }))" />
        <Button
          :label="t('settings.security.enable_totp')"
          icon="pi pi-shield"
          :disabled="isImpersonating"
          data-testid="enable-totp-btn"
          @click="handleEnableTotp"
        />
      </div>

      <div v-else class="totp-enabled">
        <div v-if="secret" class="qr-setup-grid">
          <div class="qr-col">
            <p v-html="DOMPurify.sanitize(t('settings.security.secret_key', { secret }))" />
            <div class="qr-box" v-html="qrSvgHtml" />
            <p class="secret-warning">
              <strong>{{ t('settings.security.secret_key_warning') }}</strong>
            </p>
          </div>
          <div class="qr-test-col">
            <p><strong>{{ t('settings.security.test_totp') }}</strong></p>
            <form class="inline-form" @submit.prevent="handleTestTotp">
              <InputText v-model="testCode" size="small" placeholder="123456" />
              <Button
                type="submit"
                :label="t('ok')"
                size="small"
                :loading="testingTotp"
              />
            </form>
            <p v-if="testSuccess !== null" :class="testSuccess ? 'text-ok' : 'text-err'">
              <strong>
                {{ testSuccess ? t('settings.security.test_code_success') : t('settings.security.test_code_fail') }}
              </strong>
            </p>
          </div>
        </div>

        <p v-html="DOMPurify.sanitize(t('settings.security.totp_enabled_message', { appName }))" />
        <Button
          :label="t('settings.security.disable_totp.disable_totp')"
          icon="pi pi-ban"
          severity="warn"
          :disabled="isImpersonating"
          data-testid="disable-totp-btn"
          @click="openDisableTotp"
        />
      </div>
    </div>

    <Divider />

    <!-- Standalone API Keys Card -->
    <div class="sec-card" data-testid="apikey-section">
      <h2 class="section-title">
        <i class="pi pi-key" />
        {{ t('settings.security.apikey_title') }}
      </h2>
      <p class="text-muted">{{ t('settings.security.apikey_subtitle') }}</p>

      <Message v-if="createdPlaintext" severity="success" :closable="false">
        <div class="created-key-wrap" data-testid="apikey-created-banner">
          <strong>{{ t('settings.security.apikey_created_once_warning') }}</strong>
          <div class="created-key-row">
            <InputText
              :model-value="createdPlaintext"
              readonly
              class="mono-input"
              data-testid="apikey-plaintext-input"
            />
            <Button
              :label="createdCopied ? t('settings.share.copied') : t('settings.security.apikey_copy')"
              :icon="createdCopied ? 'pi pi-check' : 'pi pi-copy'"
              severity="secondary"
              outlined
              size="small"
              @click="copyCreatedKey"
            />
          </div>
        </div>
      </Message>

      <Message v-if="apiKeyError" severity="error" closable @close="apiKeyError = ''">
        {{ apiKeyError }}
      </Message>

      <form
        v-if="!isImpersonating"
        class="apikey-create-form"
        @submit.prevent="handleCreateApiKey"
      >
        <InputText
          v-model="newKey.name"
          maxlength="100"
          size="small"
          :placeholder="t('settings.security.apikey_name_placeholder')"
          class="key-name-input"
          data-testid="apikey-name-input"
        />
        <Select
          v-model="newKey.expires_in_days"
          :options="expiryOptions"
          option-label="label"
          option-value="value"
          size="small"
          class="key-expiry-select"
        />
        <Button
          type="submit"
          :label="t('settings.security.apikey_create_btn')"
          icon="pi pi-plus"
          size="small"
          :loading="creatingKey"
          :disabled="!newKey.name.trim() || apiKeys.length >= apiKeysMax"
          data-testid="apikey-create-btn"
        />
        <span class="key-counter">({{ apiKeys.length }} / {{ apiKeysMax }})</span>
      </form>

      <div v-if="apiKeysLoading" class="loading-row">
        <i class="pi pi-spin pi-spinner" /> {{ t('loading') }}
      </div>

      <div v-else-if="apiKeys.length > 0" class="table-wrap">
        <table class="fbv-table">
          <thead>
            <tr>
              <th>{{ t('settings.security.apikey_col_name') }}</th>
              <th>{{ t('settings.security.apikey_col_prefix') }}</th>
              <th>{{ t('settings.security.apikey_col_created') }}</th>
              <th>{{ t('settings.security.apikey_col_expires') }}</th>
              <th>{{ t('settings.security.apikey_col_last_used') }}</th>
              <th class="text-right">{{ t('trash.col_actions') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="k in apiKeys" :key="k.id">
              <td>
                <strong>{{ k.name }}</strong>
                <Tag
                  v-if="k.expired"
                  :value="t('settings.security.apikey_expired')"
                  severity="danger"
                  class="ml-xs"
                />
              </td>
              <td><code>{{ k.key_prefix }}...</code></td>
              <td class="text-muted">{{ k.create_date ? formatDateTime(k.create_date) : '-' }}</td>
              <td class="text-muted">
                {{ k.expires_date ? formatDate(k.expires_date) : t('settings.security.apikey_expiry_never') }}
              </td>
              <td class="text-muted">{{ k.last_used_date ? formatDateTime(k.last_used_date) : '-' }}</td>
              <td class="text-right">
                <Button
                  :label="t('settings.security.apikey_revoke_btn')"
                  icon="pi pi-trash"
                  severity="danger"
                  outlined
                  size="small"
                  :disabled="isImpersonating"
                  :data-testid="`apikey-revoke-${k.name}`"
                  @click="handleRevokeKey(k)"
                />
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <p v-else class="text-muted small-note">{{ t('settings.security.apikey_empty') }}</p>
    </div>

    <!-- Disable TOTP Confirmation Dialog -->
    <Dialog
      v-model:visible="disableDialogVisible"
      modal
      :header="t('settings.security.disable_totp.disable_totp')"
      :style="{ width: '420px' }"
    >
      <div class="disable-body">
        <p class="secret-warning">{{ t('settings.security.disable_totp.message') }}</p>
        <label for="disable-totp-pwd" class="pwd-label">
          {{ t('settings.security.disable_totp.confirm_password') }}
        </label>
        <Password
          v-model="disablePassword"
          input-id="disable-totp-pwd"
          :feedback="false"
          toggle-mask
          fluid
          @keydown.enter.prevent="submitDisableTotp"
        />
      </div>
      <template #footer>
        <Button :label="t('cancel')" severity="secondary" text @click="disableDialogVisible = false" />
        <Button
          :label="t('settings.security.disable_totp.submit')"
          severity="warn"
          :loading="disablingTotp"
          @click="submitDisableTotp"
        />
      </template>
    </Dialog>
  </div>
</template>

<style scoped>
.settings-security {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.header-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.page-title {
  margin: 0;
  font-size: 1.45rem;
}

.sec-card {
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border-color);
  border-radius: 10px;
  padding: 18px 20px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.section-title {
  margin: 0;
  font-size: 1.15rem;
  display: flex;
  align-items: center;
  gap: 8px;
}

.totp-intro ul {
  margin: 8px 0;
  padding-left: 22px;
}

.qr-setup-grid {
  display: flex;
  flex-wrap: wrap;
  gap: 24px;
  margin-bottom: 12px;
}

.qr-box {
  display: inline-block;
  padding: 10px;
  background: #fff;
  border-radius: 8px;
  border: 1px solid var(--fbv-border-color);
}

.secret-warning {
  color: var(--p-red-500, #ef4444);
  font-size: 0.88rem;
}

.inline-form {
  display: flex;
  gap: 8px;
  align-items: center;
}

.text-ok {
  color: var(--p-green-600, #16a34a);
}

.text-err {
  color: var(--p-red-500, #ef4444);
}

.created-key-wrap {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.created-key-row {
  display: flex;
  gap: 6px;
  align-items: center;
  flex-wrap: wrap;
}

.mono-input {
  font-family: monospace;
  min-width: 320px;
}

.apikey-create-form {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.key-name-input {
  min-width: 240px;
}

.key-expiry-select {
  min-width: 150px;
}

.key-counter {
  font-size: 0.84rem;
  color: var(--fbv-text-muted);
}

.loading-row {
  color: var(--fbv-text-muted);
  font-size: 0.9rem;
}

.table-wrap {
  overflow-x: auto;
}

.fbv-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.88rem;
}

.fbv-table th,
.fbv-table td {
  padding: 8px 10px;
  border-bottom: 1px solid var(--fbv-border-color);
  text-align: left;
}

.fbv-table th {
  font-weight: 600;
  color: var(--fbv-text-muted);
}

.text-right {
  text-align: right !important;
}

.text-muted {
  color: var(--fbv-text-muted);
}

.small-note {
  margin: 0;
  font-size: 0.86rem;
}

.ml-xs {
  margin-left: 6px;
}

.disable-body {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.pwd-label {
  font-weight: 600;
  font-size: 0.9rem;
}
</style>

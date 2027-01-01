<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { useToast } from 'primevue/usetoast'
import InputText from 'primevue/inputtext'
import Password from 'primevue/password'
import Checkbox from 'primevue/checkbox'
import Button from 'primevue/button'
import Message from 'primevue/message'
import Dialog from 'primevue/dialog'
import AppFooter from '@/components/AppFooter.vue'
import { useAuthStore } from '@/stores/auth'
import { useAppStore } from '@/stores/app'
import { useThemeStore } from '@/stores/theme'
import { requestPasswordLost } from '@/api/user'
import { extractApiError } from '@/api/client'
import type { ReindexingStatus } from '@/api/app'
import { getPublicAnnouncements, type AnnouncementItem } from '@/api/announcement'
import { renderSafeMarkdown } from '@/utils/safeMarkdown'

const { t } = useI18n()
const router = useRouter()
const toast = useToast()
const authStore = useAuthStore()
const appStore = useAppStore()
const themeStore = useThemeStore()

const username = ref('')
const password = ref('')
const code = ref('')
const remember = ref(false)
const codeRequired = ref(false)
const submitting = ref(false)
const errorMsg = ref('')

const lostDialogVisible = ref(false)
const lostUsername = ref('')
const lostSubmitting = ref(false)
const lostError = ref('')
const publicAnnouncements = ref<AnnouncementItem[]>([])

const showReindexBanner = computed(
  () => appStore.isReindexing && !appStore.isStartupMaintenance && !appStore.isRestoring && !appStore.isBackingUp,
)
const showRestoreBanner = computed(() => appStore.isRestoring)
const showBackupBanner = computed(() => appStore.isBackingUp && !appStore.isRestoring)
const showLoginSiteSubtitle = computed(() => {
  const name = (themeStore.appName || '').trim()
  return name.length > 0 && name !== 'VBear'
})

async function loadPublicAnnouncements() {
  if (appStore.isRestoring || appStore.isBackingUp) {
    publicAnnouncements.value = []
    return
  }
  try {
    publicAnnouncements.value = await getPublicAnnouncements()
  } catch {
    publicAnnouncements.value = []
  }
}

function publicAnnouncementSeverity(level?: string): 'error' | 'warn' | 'info' {
  if (level === 'URGENT') return 'error'
  if (level === 'WARN') return 'warn'
  return 'info'
}

watch(
  () => appStore.isRestoring || appStore.isBackingUp,
  (inMaint) => {
    if (inMaint) {
      publicAnnouncements.value = []
    } else {
      void loadPublicAnnouncements()
    }
  },
)

onMounted(async () => {
  try {
    if (sessionStorage.getItem('vbear_delegation_expired') === '1') {
      sessionStorage.removeItem('vbear_delegation_expired')
      errorMsg.value = t('delegation.expired_notice')
      toast.add({
        severity: 'warn',
        summary: t('delegation.expired_title'),
        detail: t('delegation.expired_notice'),
        life: 6000,
      })
    }
  } catch {
    // ignore storage errors
  }
  await appStore.refresh()
  await loadPublicAnnouncements()
})

async function handleLogin() {
  if (!username.value.trim() || submitting.value || appStore.isRestoring) return
  submitting.value = true
  errorMsg.value = ''
  try {
    const user = await authStore.login({
      username: username.value.trim(),
      password: password.value,
      code: code.value.trim(),
      remember: remember.value,
    })
    if (user.onboarding) {
      await router.replace({ name: 'document-default' })
    } else {
      await router.replace({ name: 'tagadmin' })
    }
  } catch (err) {
    const apiErr = extractApiError(err)
    if (apiErr.type === 'ValidationCodeRequired') {
      codeRequired.value = true
    } else if (apiErr.type === 'SystemRestoring') {
      appStore.setRestoring(true)
      errorMsg.value = t('maintenance.restore_login_blocked')
    } else if (apiErr.type === 'SystemBackingUp') {
      appStore.setBackingUp(true)
      errorMsg.value = t('maintenance.backup_login_blocked')
    } else if (apiErr.status === 503) {
      void appStore.refresh()
      errorMsg.value = t('maintenance.restore_login_blocked')
    } else if (apiErr.type === 'ReindexingInProgress') {
      if (apiErr.data?.reindexing) {
        appStore.setReindexingStatus(apiErr.data.reindexing as ReindexingStatus)
      }
      errorMsg.value = t('maintenance.reindex_login_blocked')
    } else {
      errorMsg.value = t('login.login_failed_message')
    }
  } finally {
    submitting.value = false
  }
}

function openLostDialog() {
  lostUsername.value = username.value.trim()
  lostError.value = ''
  lostDialogVisible.value = true
}

function escapeHtml(input: string): string {
  return input
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

async function handlePasswordLost() {
  if (!lostUsername.value.trim() || lostSubmitting.value) return
  lostSubmitting.value = true
  lostError.value = ''
  try {
    await requestPasswordLost(lostUsername.value.trim())
    lostDialogVisible.value = false
    toast.add({
      severity: 'success',
      summary: t('login.password_lost_sent_title'),
      detail: escapeHtml(t('login.password_lost_sent_message', { username: lostUsername.value.trim() })),
      life: 5000,
    })
  } catch (err) {
    const apiErr = extractApiError(err)
    if (apiErr.type === 'LdapUserPasswordResetForbidden') {
      lostError.value = t('login.password_lost_ldap_forbidden')
    } else {
      lostError.value = t('login.password_lost_error_message')
    }
  } finally {
    lostSubmitting.value = false
  }
}
</script>

<template>
  <div class="login-split-shell">
    <!-- Left Column: Login Form & Footer -->
    <div class="login-left-pane">
      <div class="login-left-body">
        <div class="login-box">
          <div style="display: flex; justify-content: flex-end; margin-bottom: 14px;">
            <Button
              :icon="themeStore.isDark ? 'pi pi-sun' : 'pi pi-moon'"
              :label="themeStore.isDark ? t('index.theme_light') : t('index.theme_dark')"
              severity="secondary"
              outlined
              size="small"
              data-testid="login-theme-toggle"
              @click="themeStore.toggleDarkMode()"
            />
          </div>

          <div class="login-brand-wrap">
            <img :src="'img/title.png'" :alt="themeStore.appName || 'VBear'" class="login-title-img" :class="{ 'is-dark': themeStore.isDark }" />
            <div v-if="showLoginSiteSubtitle" class="login-site-subtitle" data-testid="login-site-subtitle">
              {{ themeStore.appName }}
            </div>
          </div>

          <Message v-if="showRestoreBanner" severity="warn" :closable="false" style="margin-bottom: 14px;" data-testid="login-restore-maintenance-banner">
            <div><strong>{{ t('maintenance.restore_title') }}</strong></div>
            <div style="font-size: 0.85rem; margin-top: 4px;">{{ t('maintenance.restore_message') }}</div>
          </Message>

          <Message v-if="showBackupBanner" severity="warn" :closable="false" style="margin-bottom: 14px;" data-testid="login-backup-maintenance-banner">
            <div><strong>{{ t('maintenance.backup_title') }}</strong></div>
            <div style="font-size: 0.85rem; margin-top: 4px;">{{ t('maintenance.backup_admin_only') }}</div>
          </Message>

          <Message v-if="showReindexBanner" severity="warn" :closable="false" style="margin-bottom: 14px;">
            <div><strong>{{ t('maintenance.reindex_title') }}</strong></div>
            <div style="font-size: 0.85rem; margin-top: 4px;">{{ t('maintenance.reindex_admin_only') }}</div>
          </Message>

          <div v-if="publicAnnouncements.length > 0" class="login-ann-list">
            <Message
              v-for="ann in publicAnnouncements"
              :key="ann.id"
              :severity="publicAnnouncementSeverity(ann.level)"
              :closable="false"
              style="margin-bottom: 10px;"
              data-testid="login-public-announcement"
            >
              <div><strong>{{ ann.title }}</strong></div>
              <div class="login-ann-body" v-html="renderSafeMarkdown(ann.content)" />
            </Message>
          </div>

          <Message v-if="errorMsg" severity="error" :closable="false" style="margin-bottom: 14px;">
            {{ errorMsg }}
          </Message>

          <form class="login-form" @submit.prevent="handleLogin">
            <div class="field">
              <label for="login-username">{{ t('login.username') }}</label>
              <InputText
                id="login-username"
                v-model="username"
                name="username"
                autocomplete="username"
                autofocus
                fluid
                :placeholder="t('login.username')"
                :disabled="submitting || showRestoreBanner"
              />
            </div>

            <div class="field">
              <label for="login-password">{{ t('login.password') }}</label>
              <Password
                input-id="login-password"
                v-model="password"
                :feedback="false"
                toggle-mask
                fluid
                :placeholder="t('login.password')"
                :input-props="{ name: 'password', autocomplete: 'current-password' }"
                :disabled="submitting || showRestoreBanner"
              />
            </div>

            <div v-if="codeRequired" class="field">
              <label for="login-totp">{{ t('login.validation_code') }}</label>
              <InputText
                id="login-totp"
                v-model="code"
                name="code"
                autocomplete="one-time-code"
                fluid
                :disabled="submitting || showRestoreBanner"
              />
            </div>

            <div style="display: flex; align-items: center; justify-content: space-between; margin: 2px 0 6px;">
              <label style="display: flex; align-items: center; gap: 8px; cursor: pointer; font-size: 0.9rem; color: var(--fbv-text-muted);">
                <Checkbox v-model="remember" binary input-id="login-remember" :disabled="showRestoreBanner" />
                <span>{{ t('login.remember_me') }}</span>
              </label>
              <Button
                v-if="appStore.info?.smtp_hostname"
                type="button"
                :label="t('login.password_lost_btn')"
                link
                size="small"
                :disabled="showRestoreBanner"
                @click="openLostDialog"
              />
            </div>

            <Button
              type="submit"
              :label="t('login.submit')"
              icon="pi pi-check"
              fluid
              :loading="submitting"
              :disabled="!username.trim() || showRestoreBanner"
              data-testid="login-submit"
            />
          </form>
        </div>
      </div>

      <AppFooter />
    </div>

    <!-- Right Column: Iconic Yushan North Peak Background -->
    <div
      class="login-right-hero"
      style="background-image: url('api/theme/image/background');"
      aria-hidden="true"
      data-testid="login-hero-bg"
    />

    <Dialog
      v-model:visible="lostDialogVisible"
      modal
      :header="t('login.password_lost_btn')"
      :style="{ width: '26rem', maxWidth: '94vw' }"
    >
      <div style="display: flex; flex-direction: column; gap: 12px;">
        <Message v-if="lostError" severity="error" :closable="false">{{ lostError }}</Message>
        <div class="field">
          <label for="lost-username">{{ t('login.username') }}</label>
          <InputText id="lost-username" v-model="lostUsername" fluid @keyup.enter="handlePasswordLost" />
        </div>
      </div>
      <template #footer>
        <Button :label="t('cancel')" severity="secondary" text @click="lostDialogVisible = false" />
        <Button
          :label="t('ok')"
          :loading="lostSubmitting"
          :disabled="!lostUsername.trim()"
          @click="handlePasswordLost"
        />
      </template>
    </Dialog>
  </div>
</template>

<style scoped>
.login-split-shell {
  min-height: 100vh;
  display: grid;
  grid-template-columns: 1fr 1fr;
  background: var(--fbv-surface);
}

.login-left-pane {
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  min-height: 100vh;
  padding: 20px;
}

.login-left-body {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
}

.login-box {
  width: 100%;
  max-width: 360px;
}

.login-brand-wrap {
  margin-bottom: 20px;
  text-align: center;
}

.login-title-img {
  max-width: 100%;
  max-height: 108px;
  object-fit: contain;
  display: inline-block;
  border-radius: 8px;
}

.login-title-img.is-dark {
  background: rgba(255, 255, 255, 0.93);
  padding: 8px 14px;
}

.login-site-subtitle {
  margin-top: 8px;
  font-size: 0.95rem;
  font-weight: 600;
  letter-spacing: 0.04em;
  color: var(--fbv-text-muted);
  line-height: 1.35;
  word-break: break-word;
}

.login-right-hero {
  background-repeat: no-repeat;
  background-position: center;
  background-size: cover;
  min-height: 100vh;
  box-shadow: -4px 0 24px rgba(15, 23, 42, 0.14);
}

.login-form {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.field label {
  font-weight: 600;
  font-size: 0.9rem;
}

.login-ann-list {
  max-height: 290px;
  overflow-y: auto;
  margin-bottom: 6px;
}

.login-ann-body {
  font-size: 0.84rem;
  margin-top: 4px;
}

.login-ann-body :deep(p) {
  margin: 0 0 4px;
}

.login-ann-body :deep(p:last-child) {
  margin-bottom: 0;
}

.login-ann-body :deep(ul),
.login-ann-body :deep(ol) {
  margin: 4px 0;
  padding-left: 18px;
}

.login-ann-body :deep(code) {
  background: rgba(128, 128, 128, 0.16);
  padding: 1px 5px;
  border-radius: 4px;
  font-size: 0.85em;
}

.login-ann-body :deep(a) {
  color: inherit;
  font-weight: 600;
  text-decoration: underline;
}

@media (max-width: 767px) {
  .login-split-shell {
    grid-template-columns: 1fr;
  }

  .login-right-hero {
    display: none;
  }
}
</style>

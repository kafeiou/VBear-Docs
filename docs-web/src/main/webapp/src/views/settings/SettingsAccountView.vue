<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import DOMPurify from 'dompurify'
import Button from 'primevue/button'
import InputText from 'primevue/inputtext'
import Password from 'primevue/password'
import Message from 'primevue/message'
import { updateOwnAccount } from '@/api/settings'
import { extractApiError } from '@/api/client'
import { useAuthStore } from '@/stores/auth'
import { useThemeStore } from '@/stores/theme'
import { useDirectoryStore } from '@/stores/directory'

const { t } = useI18n()
const authStore = useAuthStore()
const themeStore = useThemeStore()
const directory = useDirectoryStore()

const form = reactive({
  name: authStore.user.name || '',
  password: '',
  passwordConfirm: '',
})

const dirty = ref(false)
const saving = ref(false)
const feedback = ref<{ severity: 'success' | 'error'; text: string } | null>(null)

const isGuest = computed(() => authStore.user.username === 'guest')
const isLdap = computed(() => authStore.user.auth_source === 'LDAP')
const isImpersonating = computed(() => authStore.isImpersonating)

const managerDisplay = computed(() => {
  const uname = authStore.user.manager_username as string | undefined
  if (!uname) return ''
  const mName = authStore.user.manager_name as string | undefined
  return mName && mName.trim() ? `${mName.trim()} (${uname})` : uname
})

const fontPresets = computed(() => [
  { size: 12, label: `${t('settings.config.font_small')} (12px)` },
  { size: 14, label: `${t('settings.config.font_normal')} (14px)` },
  { size: 16, label: `${t('settings.config.font_medium')} (16px)` },
  { size: 18, label: `${t('settings.config.font_large')} (18px)` },
  { size: 20, label: `${t('settings.config.font_xlarge')} (20px)` },
])

const nameError = computed(() => (form.name.length > 100 ? 'too_long' : ''))
const passwordError = computed(() => {
  if (!form.password) return ''
  if (form.password.length < 8) return 'too_short'
  if (form.password.length > 50) return 'too_long'
  return ''
})
const passwordConfirmError = computed(() => {
  if (!form.password && !form.passwordConfirm) return ''
  return form.passwordConfirm !== form.password ? 'password_confirm' : ''
})

const formValid = computed(
  () => !nameError.value && !passwordError.value && !passwordConfirmError.value,
)

watch(
  () => authStore.user.name,
  (val) => {
    if (!dirty.value && val !== undefined) {
      form.name = val || ''
    }
  },
)

function onLightColorInput(ev: Event) {
  const val = (ev.target as HTMLInputElement).value
  themeStore.applyTagTreeDocColors(val, themeStore.tagTreeDocColorDark)
}

function onDarkColorInput(ev: Event) {
  const val = (ev.target as HTMLInputElement).value
  themeStore.applyTagTreeDocColors(themeStore.tagTreeDocColorLight, val)
}

async function handleSave() {
  dirty.value = true
  if (!formValid.value || saving.value) return
  saving.value = true
  feedback.value = null
  try {
    await updateOwnAccount({
      name: form.name,
      password: !isLdap.value && !isImpersonating.value && form.password ? form.password : undefined,
    })
    form.password = ''
    form.passwordConfirm = ''
    dirty.value = false
    await authStore.refreshUser()
    directory.invalidate()
    feedback.value = { severity: 'success', text: t('settings.account.updated') }
  } catch (err) {
    const info = extractApiError(err)
    feedback.value = {
      severity: 'error',
      text: info.type === 'DelegationActionForbidden'
        ? t('delegation.action_forbidden')
        : (info.message || t('settings.monitoring.reindex_phase_ERROR')),
    }
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div class="settings-account" data-testid="settings-account-view">
    <h1 class="page-title" v-html="DOMPurify.sanitize(t('settings.account.title'))" />

    <!-- Personal Display Preferences Card -->
    <div class="pref-card">
      <div class="pref-row">
        <label class="pref-label">{{ t('settings.config.color_scheme') }}</label>
        <div class="pref-control btn-row">
          <Button
            :label="t('index.theme_light')"
            icon="pi pi-sun"
            size="small"
            :severity="!themeStore.isDark ? undefined : 'secondary'"
            :outlined="themeStore.isDark"
            data-testid="pref-theme-light"
            @click="themeStore.applyDarkClass(false)"
          />
          <Button
            :label="t('index.theme_dark')"
            icon="pi pi-moon"
            size="small"
            :severity="themeStore.isDark ? undefined : 'secondary'"
            :outlined="!themeStore.isDark"
            data-testid="pref-theme-dark"
            @click="themeStore.applyDarkClass(true)"
          />
        </div>
      </div>

      <div class="pref-row">
        <label class="pref-label">{{ t('settings.config.font_size') }}</label>
        <div class="pref-control btn-row">
          <Button
            v-for="p in fontPresets"
            :key="p.size"
            :label="p.label"
            size="small"
            :severity="themeStore.fontSize === p.size ? undefined : 'secondary'"
            :outlined="themeStore.fontSize !== p.size"
            @click="themeStore.applyFontSize(p.size)"
          />
          <div class="stepper-group">
            <Button
              label="A-"
              size="small"
              severity="secondary"
              outlined
              :disabled="themeStore.fontSize <= themeStore.MIN_FONT_SIZE"
              @click="themeStore.changeFontSize(-1)"
            />
            <span class="stepper-label">{{ themeStore.fontSize }}px ({{ themeStore.fontScalePercent }}%)</span>
            <Button
              label="A+"
              size="small"
              severity="secondary"
              outlined
              :disabled="themeStore.fontSize >= themeStore.MAX_FONT_SIZE"
              @click="themeStore.changeFontSize(1)"
            />
          </div>
        </div>
      </div>

      <div class="pref-row">
        <label class="pref-label">{{ t('settings.config.version_history_columns') }}</label>
        <div class="pref-control btn-row">
          <span class="sub-label">{{ t('file.versions.mimetype') }}：</span>
          <Button
            :label="t('settings.config.column_hide')"
            size="small"
            :severity="!themeStore.showVersionMimetype ? undefined : 'secondary'"
            :outlined="themeStore.showVersionMimetype"
            @click="themeStore.setShowVersionMimetype(false)"
          />
          <Button
            :label="t('settings.config.column_show')"
            size="small"
            :severity="themeStore.showVersionMimetype ? undefined : 'secondary'"
            :outlined="!themeStore.showVersionMimetype"
            @click="themeStore.setShowVersionMimetype(true)"
          />

          <span class="sub-label ml-gap">{{ t('file.versions.create_date') }}：</span>
          <Button
            :label="t('settings.config.column_hide')"
            size="small"
            :severity="!themeStore.showVersionCreateDate ? undefined : 'secondary'"
            :outlined="themeStore.showVersionCreateDate"
            @click="themeStore.setShowVersionCreateDate(false)"
          />
          <Button
            :label="t('settings.config.column_show')"
            size="small"
            :severity="themeStore.showVersionCreateDate ? undefined : 'secondary'"
            :outlined="!themeStore.showVersionCreateDate"
            @click="themeStore.setShowVersionCreateDate(true)"
          />
        </div>
      </div>

      <div class="pref-row">
        <label class="pref-label">{{ t('settings.config.doc_date_format') }}</label>
        <div class="pref-control btn-row">
          <Button
            :label="t('settings.config.doc_date_datetime')"
            size="small"
            :severity="themeStore.docDateDisplayMode === 'datetime' ? undefined : 'secondary'"
            :outlined="themeStore.docDateDisplayMode !== 'datetime'"
            @click="themeStore.setDocDateDisplayMode('datetime')"
          />
          <Button
            :label="t('settings.config.doc_date_date')"
            size="small"
            :severity="themeStore.docDateDisplayMode === 'date' ? undefined : 'secondary'"
            :outlined="themeStore.docDateDisplayMode !== 'date'"
            @click="themeStore.setDocDateDisplayMode('date')"
          />
          <Button
            :label="t('settings.config.doc_date_relative')"
            size="small"
            :severity="themeStore.docDateDisplayMode === 'relative' ? undefined : 'secondary'"
            :outlined="themeStore.docDateDisplayMode !== 'relative'"
            @click="themeStore.setDocDateDisplayMode('relative')"
          />
        </div>
      </div>

      <div class="pref-row">
        <label class="pref-label">{{ t('settings.config.tag_tree_doc_color') }}</label>
        <div class="pref-control color-row">
          <label class="color-item">
            <i class="pi pi-sun text-muted" />
            <span>{{ t('settings.config.tag_tree_doc_color_light') }}:</span>
            <input
              type="color"
              class="color-input"
              :value="themeStore.tagTreeDocColorLight"
              @input="onLightColorInput"
            />
            <code>{{ themeStore.tagTreeDocColorLight }}</code>
          </label>
          <label class="color-item">
            <i class="pi pi-moon text-muted" />
            <span>{{ t('settings.config.tag_tree_doc_color_dark') }}:</span>
            <input
              type="color"
              class="color-input"
              :value="themeStore.tagTreeDocColorDark"
              @input="onDarkColorInput"
            />
            <code>{{ themeStore.tagTreeDocColorDark }}</code>
          </label>
          <span class="color-preview">
            <i
              class="pi pi-book"
              :style="{ color: themeStore.isDark ? themeStore.tagTreeDocColorDark : themeStore.tagTreeDocColorLight }"
            />
            <span>{{ t('settings.config.tag_tree_doc_color_preview') }}</span>
          </span>
          <Button
            :label="t('settings.config.tag_tree_doc_color_reset')"
            icon="pi pi-undo"
            severity="secondary"
            outlined
            size="small"
            @click="themeStore.resetTagTreeDocColors()"
          />
        </div>
      </div>
    </div>

    <!-- LDAP Notice -->
    <Message v-if="isLdap" severity="info" :closable="false" class="mb-gap">
      <strong>{{ t('settings.account.ldap_title') }}</strong>
      <div class="msg-sub">{{ t('settings.account.ldap_desc') }}</div>
    </Message>

    <!-- Account Profile & Password Form -->
    <form v-if="!isGuest" class="account-form" autocomplete="off" @submit.prevent="handleSave">
      <div class="form-row">
        <label for="acc-name" class="form-label">{{ t('settings.user.edit.name') }}</label>
        <div class="form-col">
          <InputText
            id="acc-name"
            v-model="form.name"
            maxlength="100"
            fluid
            :placeholder="t('settings.user.edit.name_placeholder')"
            data-testid="account-name-input"
            @input="dirty = true"
          />
          <small v-if="dirty && nameError" class="err-msg">{{ t(`validation.${nameError}`) }}</small>
        </div>
      </div>

      <div class="form-row">
        <label class="form-label">{{ t('settings.user.edit.direct_manager') }}</label>
        <div class="form-col static-val">
          <span v-if="managerDisplay">
            <i class="pi pi-user text-muted" /> {{ managerDisplay }}
          </span>
          <span v-else class="text-muted">{{ t('settings.user.edit.direct_manager_none') }}</span>
        </div>
      </div>

      <Message v-if="isImpersonating && !isLdap" severity="warn" :closable="false">
        {{ t('impersonation.sensitive_action_disabled') }}
      </Message>

      <template v-if="!isLdap && !isImpersonating">
        <div class="form-row">
          <label for="acc-pwd" class="form-label">{{ t('settings.account.password') }}</label>
          <div class="form-col">
            <Password
              v-model="form.password"
              input-id="acc-pwd"
              :input-props="{ autocomplete: 'new-password' }"
              :feedback="false"
              toggle-mask
              fluid
              :placeholder="t('settings.account.password')"
              :invalid="dirty && Boolean(passwordError)"
              @input="dirty = true"
            />
            <small v-if="dirty && passwordError" class="err-msg">{{ t(`validation.${passwordError}`) }}</small>
          </div>
        </div>

        <div class="form-row">
          <label for="acc-pwd2" class="form-label">{{ t('settings.account.password_confirm') }}</label>
          <div class="form-col">
            <Password
              v-model="form.passwordConfirm"
              input-id="acc-pwd2"
              :input-props="{ autocomplete: 'new-password' }"
              :feedback="false"
              toggle-mask
              fluid
              :placeholder="t('settings.account.password_confirm')"
              :invalid="dirty && Boolean(passwordConfirmError)"
              @input="dirty = true"
            />
            <small v-if="dirty && passwordConfirmError" class="err-msg">
              {{ t('validation.password_confirm') }}
            </small>
          </div>
        </div>
      </template>

      <div class="form-actions">
        <Button
          type="submit"
          :label="t('save')"
          icon="pi pi-check"
          :loading="saving"
          :disabled="!formValid"
          data-testid="account-save-btn"
        />
      </div>
    </form>

    <Message
      v-if="feedback"
      :severity="feedback.severity"
      closable
      class="mt-gap"
      @close="feedback = null"
    >
      {{ feedback.text }}
    </Message>
  </div>
</template>

<style scoped>
.settings-account {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.page-title {
  margin: 0;
  font-size: 1.45rem;
}

.pref-card,
.account-form {
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border-color);
  border-radius: 10px;
  padding: 16px 20px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.pref-row,
.form-row {
  display: grid;
  grid-template-columns: 170px minmax(0, 1fr);
  gap: 12px;
  align-items: start;
}

.pref-label,
.form-label {
  font-weight: 600;
  font-size: 0.9rem;
  text-align: right;
  padding-top: 6px;
}

.btn-row,
.color-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.stepper-group {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-left: 6px;
}

.stepper-label {
  font-size: 0.84rem;
  color: var(--fbv-text-muted);
  padding: 0 4px;
}

.sub-label {
  font-size: 0.86rem;
  font-weight: 600;
}

.ml-gap {
  margin-left: 12px;
}

.color-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 0.86rem;
}

.color-input {
  width: 34px;
  height: 26px;
  padding: 1px;
  border: 1px solid var(--fbv-border-color);
  border-radius: 4px;
  cursor: pointer;
  background: transparent;
}

.color-preview {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 3px 10px;
  border: 1px dashed var(--fbv-border-color);
  border-radius: 6px;
  font-size: 0.84rem;
}

.form-col {
  display: flex;
  flex-direction: column;
  gap: 4px;
  max-width: 540px;
}

.static-val {
  padding-top: 6px;
  font-size: 0.92rem;
}

.form-actions {
  padding-left: 182px;
}

.err-msg {
  color: var(--p-red-500, #ef4444);
  font-size: 0.8rem;
}

.text-muted {
  color: var(--fbv-text-muted);
}

.msg-sub {
  margin-top: 4px;
  font-size: 0.88rem;
}

.mb-gap {
  margin-bottom: 4px;
}

.mt-gap {
  margin-top: 4px;
}

@media (max-width: 768px) {
  .pref-row,
  .form-row {
    grid-template-columns: 1fr;
    gap: 6px;
  }

  .pref-label,
  .form-label {
    text-align: left;
    padding-top: 0;
  }

  .form-actions {
    padding-left: 0;
  }
}
</style>

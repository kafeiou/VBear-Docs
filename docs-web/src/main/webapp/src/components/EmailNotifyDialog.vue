<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { getActiveLocale } from '@/i18n'
import Dialog from 'primevue/dialog'
import Button from 'primevue/button'
import Chip from 'primevue/chip'
import Checkbox from 'primevue/checkbox'
import Textarea from 'primevue/textarea'
import Message from 'primevue/message'
import { useToast } from 'primevue/usetoast'
import UserTargetPicker, { type SelectedTarget } from '@/components/UserTargetPicker.vue'
import { useAuthStore } from '@/stores/auth'
import {
  getAuthorizedRecipients,
  sendEmailNotification,
  type NotifyTargetType,
} from '@/api/notify'

const props = defineProps<{
  visible: boolean
  targetType: NotifyTargetType
  targetId: string
  targetName: string
}>()

const emit = defineEmits<{
  (e: 'update:visible', value: boolean): void
}>()

const { t } = useI18n()
const toast = useToast()
const authStore = useAuthStore()

const pickerValue = ref<SelectedTarget | null>(null)
const recipients = ref<SelectedTarget[]>([])
const customMessage = ref('')
const loadingAuthorized = ref(false)
const sending = ref(false)
const smtpConfigured = ref(false)
const itemNotifyEmailEnabled = ref(false)
const alsoSendEmail = ref(false)
const errorText = ref('')

const excludedNames = computed(() => recipients.value.map((r) => r.name))
const canOfferEmail = computed(() => itemNotifyEmailEnabled.value && smtpConfigured.value)

const dialogVisible = computed({
  get: () => props.visible,
  set: (v: boolean) => emit('update:visible', v),
})

watch(
  () => props.visible,
  async (open) => {
    if (!open) return
    errorText.value = ''
    pickerValue.value = null
    recipients.value = []
    customMessage.value = ''
    alsoSendEmail.value = false
    await checkAuthorized(false)
  },
)

function addRecipient(target: SelectedTarget) {
  if (target.type !== 'USER') return
  const exists = recipients.value.some((r) => r.name === target.name)
  if (!exists) {
    recipients.value.push({
      type: 'USER',
      name: target.name,
      label: target.label || target.name,
      sublabel: target.sublabel,
    })
  }
  pickerValue.value = null
  errorText.value = ''
}

function removeRecipient(idx: number) {
  recipients.value.splice(idx, 1)
  errorText.value = ''
}

async function checkAuthorized(fillList: boolean) {
  if (!props.targetId) return
  loadingAuthorized.value = true
  try {
    const res = await getAuthorizedRecipients(props.targetType, props.targetId)
    smtpConfigured.value = Boolean(res.smtp_configured)
    itemNotifyEmailEnabled.value = Boolean(res.item_notify_email_enabled)
    if (fillList) {
      let added = 0
      for (const u of res.users || []) {
        const exists = recipients.value.some((r) => r.type === 'USER' && r.name === u.name)
        if (!exists) {
          recipients.value.push({
            type: 'USER',
            name: u.name,
            label: u.label || u.name,
            sublabel: u.sublabel,
          })
          added++
        }
      }
      if (added === 0 && recipients.value.length === 0) {
        toast.add({
          severity: 'info',
          summary: t('notify.title'),
          detail: t('notify.no_authorized_found'),
          life: 3000,
        })
      }
    }
  } catch {
    // Keep dialog usable; send will enforce backend checks
  } finally {
    loadingAuthorized.value = false
  }
}

async function handleSend() {
  if (authStore.isImpersonating) return
  errorText.value = ''
  if (recipients.value.length === 0) {
    errorText.value = t('notify.recipients_required')
    return
  }
  sending.value = true
  try {
    const sendMail = canOfferEmail.value && alsoSendEmail.value
    const res = await sendEmailNotification({
      type: props.targetType,
      id: props.targetId,
      targets: recipients.value.map((r) => ({ type: 'USER' as const, name: r.name })),
      message: customMessage.value.trim(),
      locale: getActiveLocale(),
      also_send_email: sendMail,
    })
    const count = res.notified_count ?? res.sent_count
    const parts: string[] = [t('notify.sent_summary', { count })]
    if (sendMail && (res.emailed_count ?? 0) > 0) {
      parts.push(t('notify.emailed_summary', { count: res.emailed_count ?? 0 }))
    }
    if (sendMail && res.skipped_no_email > 0) {
      parts.push(t('notify.skipped_no_email', { count: res.skipped_no_email }))
    }
    if (res.skipped_disabled > 0) {
      parts.push(t('notify.skipped_disabled', { count: res.skipped_disabled }))
    }
    toast.add({
      severity: 'success',
      summary: t('notify.title'),
      detail: parts.join(' '),
      life: 4500,
    })
    dialogVisible.value = false
  } catch (err: any) {
    const data = err?.response?.data
    if (data?.type === 'RecipientsUnauthorized' && Array.isArray(data.unauthorized)) {
      errorText.value = t('notify.recipients_unauthorized', {
        users: data.unauthorized.join(', '),
      })
    } else if (data?.type === 'ItemNotifyEmailDisabled') {
      errorText.value = t('notify.email_disabled_by_config')
    } else if (data?.type === 'SmtpNotConfigured') {
      errorText.value = t('notify.smtp_not_configured')
    } else {
      errorText.value = data?.message || t('notify.send_failed')
    }
  } finally {
    sending.value = false
  }
}
</script>

<template>
  <Dialog
    v-model:visible="dialogVisible"
    modal
    :style="{ width: '540px', maxWidth: '95vw' }"
    :header="t('notify.title')"
  >
    <div class="notify-body">
      <div class="notify-target-box">
        <i :class="targetType === 'DOCUMENT' ? 'pi pi-file' : 'pi pi-tag'" />
        <strong>{{ targetName }}</strong>
      </div>

      <Message v-if="authStore.isImpersonating" severity="warn" :closable="false">
        {{ t('notifications.impersonation_readonly_hint') }}
      </Message>

      <Message v-if="errorText" severity="error" :closable="false">
        {{ errorText }}
      </Message>

      <div class="notify-field">
        <div class="notify-label-row">
          <label class="notify-label">{{ t('notify.recipients') }}</label>
          <Button
            type="button"
            size="small"
            severity="secondary"
            outlined
            icon="pi pi-users"
            :label="t('notify.fill_authorized')"
            :loading="loadingAuthorized"
            @click="checkAuthorized(true)"
          />
        </div>
        <UserTargetPicker
          v-model="pickerValue"
          mode="user"
          :exclude-common-group="true"
          :exclude-names="excludedNames"
          :placeholder="t('notify.search_placeholder')"
          @select="addRecipient"
        />
        <div v-if="recipients.length > 0" class="notify-chips">
          <Chip
            v-for="(r, idx) in recipients"
            :key="r.name"
            icon="pi pi-user"
            :label="r.label || r.name"
            removable
            @remove="removeRecipient(idx)"
          />
        </div>
      </div>

      <div class="notify-field">
        <label class="notify-label">{{ t('notify.message_label') }}</label>
        <Textarea
          v-model="customMessage"
          rows="4"
          auto-resize
          fluid
          :placeholder="t('notify.message_placeholder')"
        />
      </div>

      <div v-if="canOfferEmail" class="notify-email-opt">
        <label class="notify-check-label">
          <Checkbox v-model="alsoSendEmail" binary input-id="notify-also-email" data-testid="notify-also-email-cb" />
          <span>{{ t('notify.also_send_email') }}</span>
        </label>
      </div>

      <small class="notify-hint">
        <i class="pi pi-bell" /> {{ t('notify.in_app_delivery_hint') }}
      </small>
    </div>

    <template #footer>
      <Button
        type="button"
        severity="secondary"
        outlined
        :label="t('cancel')"
        @click="dialogVisible = false"
      />
      <Button
        type="button"
        icon="pi pi-send"
        :label="t('notify.send_btn')"
        :disabled="authStore.isImpersonating || sending"
        :loading="sending"
        data-testid="notify-send-btn"
        @click="handleSend"
      />
    </template>
  </Dialog>
</template>

<style scoped>
.notify-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.notify-target-box {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  border-radius: 6px;
  background: var(--fbv-surface-alt);
  color: var(--fbv-text);
}

.notify-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.notify-label-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.notify-label {
  font-weight: 600;
  font-size: 0.9rem;
}

.notify-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 4px;
}

.notify-hint {
  color: var(--p-text-muted-color);
  display: flex;
  align-items: center;
  gap: 6px;
}

.notify-email-opt {
  padding: 6px 10px;
  border-radius: 6px;
  background: var(--fbv-surface-alt);
}

.notify-check-label {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
  font-size: 0.9rem;
}
</style>

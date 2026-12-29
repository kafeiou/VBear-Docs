<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { useToast } from 'primevue/usetoast'
import { useConfirm } from 'primevue/useconfirm'
import Button from 'primevue/button'
import Dialog from 'primevue/dialog'
import InputText from 'primevue/inputtext'
import Message from 'primevue/message'
import Tag from 'primevue/tag'
import ToggleSwitch from 'primevue/toggleswitch'
import UserTargetPicker, { type SelectedTarget } from '@/components/UserTargetPicker.vue'
import {
  createDelegation,
  deleteDelegation,
  listMyDelegations,
  updateDelegation,
  type DelegationStatus,
  type UserDelegationItem,
} from '@/api/delegation'
import { extractApiError } from '@/api/client'
import { formatDateTime } from '@/utils/format'
import { useAuthStore } from '@/stores/auth'
import { useWorkspaceStore } from '@/stores/workspace'

const { t } = useI18n()
const router = useRouter()
const toast = useToast()
const confirm = useConfirm()
const authStore = useAuthStore()
const workspaceStore = useWorkspaceStore()

const loading = ref(false)
const saving = ref(false)
const switching = ref(false)
const maxDelegates = ref(10)
const outgoing = ref<UserDelegationItem[]>([])
const incoming = ref<UserDelegationItem[]>([])

const dialogVisible = ref(false)
const editingItem = ref<UserDelegationItem | null>(null)
const pickedDelegate = ref<SelectedTarget | null>(null)
const form = reactive({
  enabled: true,
  start_local: '',
  end_local: '',
  note: '',
})

const canEditOutgoing = computed(
  () => !authStore.isAdmin && !authStore.isDelegating && !authStore.isImpersonating,
)

const excludeUsernames = computed(() => {
  const set = new Set<string>(['admin', 'guest'])
  if (authStore.user.username) set.add(authStore.user.username)
  for (const item of outgoing.value) {
    set.add(item.delegate_username)
  }
  return Array.from(set)
})

function toLocalDateTimeInput(ts: number | null | undefined): string {
  if (!ts) return ''
  const d = new Date(ts)
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`
}

function fromLocalDateTimeInput(val: string): number | null {
  if (!val || !val.trim()) return null
  const ms = new Date(val).getTime()
  return Number.isNaN(ms) ? null : ms
}

function statusSeverity(status: DelegationStatus): 'success' | 'info' | 'secondary' | 'warn' {
  if (status === 'ACTIVE') return 'success'
  if (status === 'SCHEDULED') return 'info'
  if (status === 'DISABLED') return 'warn'
  return 'secondary'
}

function statusLabel(status: DelegationStatus): string {
  return t(`delegation.status_${status.toLowerCase()}`)
}

function formatWindow(item: UserDelegationItem): string {
  if (!item.start_date && !item.end_date) {
    return t('delegation.window_always')
  }
  if (item.start_date && item.end_date) {
    return `${formatDateTime(item.start_date)} ~ ${formatDateTime(item.end_date)}`
  }
  if (item.start_date) {
    return t('delegation.window_from', { date: formatDateTime(item.start_date) })
  }
  return t('delegation.window_until', { date: formatDateTime(item.end_date!) })
}

async function loadData() {
  loading.value = true
  try {
    const res = await listMyDelegations()
    maxDelegates.value = res.max_delegates || 10
    outgoing.value = res.outgoing ?? []
    incoming.value = res.incoming ?? []
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('delegation.title'),
      detail: extractApiError(err).message,
      life: 4000,
    })
  } finally {
    loading.value = false
  }
}

function openCreateDialog() {
  editingItem.value = null
  pickedDelegate.value = null
  form.enabled = true
  form.start_local = ''
  form.end_local = ''
  form.note = ''
  dialogVisible.value = true
}

function openEditDialog(item: UserDelegationItem) {
  editingItem.value = item
  pickedDelegate.value = {
    type: 'USER',
    name: item.delegate_username,
    label: item.delegate_name ? `${item.delegate_name} (${item.delegate_username})` : item.delegate_username,
  }
  form.enabled = item.enabled
  form.start_local = toLocalDateTimeInput(item.start_date)
  form.end_local = toLocalDateTimeInput(item.end_date)
  form.note = item.note || ''
  dialogVisible.value = true
}

async function saveDialog() {
  if (saving.value) return
  const startMs = fromLocalDateTimeInput(form.start_local)
  const endMs = fromLocalDateTimeInput(form.end_local)
  if (startMs !== null && endMs !== null && startMs >= endMs) {
    toast.add({
      severity: 'warn',
      summary: t('delegation.title'),
      detail: t('delegation.invalid_date_range'),
      life: 4000,
    })
    return
  }

  saving.value = true
  try {
    if (editingItem.value) {
      await updateDelegation(editingItem.value.id, {
        enabled: form.enabled,
        start_date: startMs,
        end_date: endMs,
        note: form.note.trim(),
      })
    } else {
      if (!pickedDelegate.value?.name) {
        toast.add({
          severity: 'warn',
          summary: t('delegation.title'),
          detail: t('delegation.select_delegate_required'),
          life: 4000,
        })
        return
      }
      await createDelegation({
        delegate_username: pickedDelegate.value.name,
        enabled: form.enabled,
        start_date: startMs,
        end_date: endMs,
        note: form.note.trim(),
      })
    }
    dialogVisible.value = false
    toast.add({
      severity: 'success',
      summary: t('delegation.title'),
      detail: t('delegation.saved_success'),
      life: 3000,
    })
    await loadData()
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('delegation.title'),
      detail: extractApiError(err).message,
      life: 5000,
    })
  } finally {
    saving.value = false
  }
}

async function onToggleEnabled(item: UserDelegationItem, nextVal: boolean) {
  if (!canEditOutgoing.value) return
  const prev = item.enabled
  item.enabled = nextVal
  try {
    await updateDelegation(item.id, { enabled: nextVal })
    await loadData()
  } catch (err) {
    item.enabled = prev
    toast.add({
      severity: 'error',
      summary: t('delegation.title'),
      detail: extractApiError(err).message,
      life: 4000,
    })
  }
}

function onDelete(item: UserDelegationItem) {
  confirm.require({
    header: t('delegation.delete_confirm_title'),
    message: t('delegation.delete_confirm_message', {
      delegate: item.delegate_name || item.delegate_username,
    }),
    icon: 'pi pi-exclamation-triangle',
    acceptProps: { severity: 'danger', label: t('delete') },
    rejectProps: { severity: 'secondary', outlined: true, label: t('cancel') },
    accept: async () => {
      try {
        await deleteDelegation(item.id)
        toast.add({
          severity: 'success',
          summary: t('delegation.title'),
          detail: t('delegation.deleted_success'),
          life: 3000,
        })
        await loadData()
      } catch (err) {
        toast.add({
          severity: 'error',
          summary: t('delegation.title'),
          detail: extractApiError(err).message,
          life: 4000,
        })
      }
    },
  })
}

async function onSwitchIntoPrincipal(item: UserDelegationItem) {
  if (switching.value || item.status !== 'ACTIVE') return
  switching.value = true
  try {
    await authStore.switchDelegation(item.principal_username)
    await Promise.allSettled([
      workspaceStore.refreshWorkflowBadge(),
      workspaceStore.refreshNotificationsAndAnnouncements(),
      workspaceStore.refreshEnabledPlugins(),
    ])
    toast.add({
      severity: 'info',
      summary: t('delegation.switched_title'),
      detail: t('delegation.switched_detail', { principal: authStore.displayName }),
      life: 4000,
    })
    await router.replace({ name: 'tagadmin' })
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('delegation.switch_error_title'),
      detail: extractApiError(err).message,
      life: 5000,
    })
  } finally {
    switching.value = false
  }
}

onMounted(() => {
  void loadData()
})
</script>

<template>
  <div class="delegation-view" data-testid="settings-delegation-view">
    <div class="view-header">
      <div>
        <h2>{{ t('delegation.title') }}</h2>
        <p class="subtitle">{{ t('delegation.subtitle') }}</p>
      </div>
    </div>

    <Message v-if="authStore.isAdmin" severity="info" :closable="false" class="mb-12">
      {{ t('delegation.admin_not_allowed_notice') }}
    </Message>

    <Message v-else-if="authStore.isDelegating" severity="warn" :closable="false" class="mb-12">
      {{ t('delegation.delegating_readonly_notice') }}
    </Message>

    <template v-if="!authStore.isAdmin">
      <!-- Outgoing Delegations (My Delegates) -->
      <section class="panel-card" data-testid="delegation-outgoing-section">
        <div class="panel-head">
          <div class="panel-title">
            <i class="pi pi-users" />
            <span>{{ t('delegation.outgoing_title') }}</span>
            <Tag :value="`${outgoing.length} / ${maxDelegates}`" severity="secondary" />
          </div>
          <Button
            v-if="canEditOutgoing"
            icon="pi pi-plus"
            size="small"
            :label="t('delegation.add_btn')"
            :disabled="outgoing.length >= maxDelegates"
            data-testid="delegation-add-btn"
            @click="openCreateDialog"
          />
        </div>

        <div class="panel-body">
          <div v-if="loading" class="empty-state">{{ t('loading') }}</div>
          <div v-else-if="outgoing.length === 0" class="empty-state" data-testid="delegation-outgoing-empty">
            {{ t('delegation.outgoing_empty') }}
          </div>
          <table v-else class="del-table">
            <thead>
              <tr>
                <th>{{ t('delegation.col_delegate') }}</th>
                <th>{{ t('delegation.col_status') }}</th>
                <th>{{ t('delegation.col_window') }}</th>
                <th>{{ t('delegation.col_note') }}</th>
                <th>{{ t('delegation.col_enabled') }}</th>
                <th class="col-right">{{ t('trash.col_actions') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="item in outgoing"
                :key="item.id"
                :data-testid="`delegation-outgoing-row-${item.delegate_username}`"
              >
                <td>
                  <strong>{{ item.delegate_name || item.delegate_username }}</strong>
                  <div class="muted">{{ item.delegate_username }}</div>
                </td>
                <td>
                  <Tag :value="statusLabel(item.status)" :severity="statusSeverity(item.status)" />
                </td>
                <td>{{ formatWindow(item) }}</td>
                <td class="muted">{{ item.note || '-' }}</td>
                <td>
                  <ToggleSwitch
                    :model-value="item.enabled"
                    :disabled="!canEditOutgoing"
                    :data-testid="`delegation-toggle-${item.delegate_username}`"
                    @update:model-value="(v) => onToggleEnabled(item, Boolean(v))"
                  />
                </td>
                <td class="col-right">
                  <div class="actions-cell">
                    <Button
                      v-if="canEditOutgoing"
                      icon="pi pi-pencil"
                      size="small"
                      severity="secondary"
                      text
                      :title="t('edit')"
                      :data-testid="`delegation-edit-${item.delegate_username}`"
                      @click="openEditDialog(item)"
                    />
                    <Button
                      v-if="canEditOutgoing"
                      icon="pi pi-trash"
                      size="small"
                      severity="danger"
                      text
                      :title="t('delete')"
                      :data-testid="`delegation-delete-${item.delegate_username}`"
                      @click="onDelete(item)"
                    />
                    <span v-if="!canEditOutgoing" class="muted">-</span>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      <!-- Incoming Delegations (Who I Can Delegate For) -->
      <section class="panel-card" data-testid="delegation-incoming-section">
        <div class="panel-head">
          <div class="panel-title">
            <i class="pi pi-user-edit" />
            <span>{{ t('delegation.incoming_title') }}</span>
            <Tag :value="String(incoming.length)" severity="info" />
          </div>
        </div>

        <div class="panel-body">
          <div v-if="loading" class="empty-state">{{ t('loading') }}</div>
          <div v-else-if="incoming.length === 0" class="empty-state" data-testid="delegation-incoming-empty">
            {{ t('delegation.incoming_empty') }}
          </div>
          <table v-else class="del-table">
            <thead>
              <tr>
                <th>{{ t('delegation.col_principal') }}</th>
                <th>{{ t('delegation.col_status') }}</th>
                <th>{{ t('delegation.col_window') }}</th>
                <th>{{ t('delegation.col_note') }}</th>
                <th class="col-right">{{ t('trash.col_actions') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="item in incoming"
                :key="item.id"
                :data-testid="`delegation-incoming-row-${item.principal_username}`"
              >
                <td>
                  <strong>{{ item.principal_name || item.principal_username }}</strong>
                  <div class="muted">{{ item.principal_username }}</div>
                </td>
                <td>
                  <Tag :value="statusLabel(item.status)" :severity="statusSeverity(item.status)" />
                </td>
                <td>{{ formatWindow(item) }}</td>
                <td class="muted">{{ item.note || '-' }}</td>
                <td class="col-right">
                  <Button
                    v-if="item.status === 'ACTIVE' && !authStore.isDelegating && !authStore.isImpersonating"
                    icon="pi pi-sign-in"
                    size="small"
                    :label="t('delegation.switch_btn')"
                    :loading="switching"
                    :data-testid="`delegation-incoming-switch-${item.principal_username}`"
                    @click="onSwitchIntoPrincipal(item)"
                  />
                  <span v-else class="muted">-</span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </template>

    <!-- Create / Edit Delegation Dialog -->
    <Dialog
      v-model:visible="dialogVisible"
      modal
      :header="editingItem ? t('delegation.edit_dialog_title') : t('delegation.add_dialog_title')"
      :style="{ width: '480px', maxWidth: '94vw' }"
      data-testid="delegation-dialog"
    >
      <div class="dialog-form">
        <div class="field-row">
          <label class="field-label">{{ t('delegation.col_delegate') }}</label>
          <UserTargetPicker
            v-if="!editingItem"
            v-model="pickedDelegate"
            mode="user"
            :exclude-names="excludeUsernames"
            :placeholder="t('delegation.delegate_placeholder')"
            data-testid="delegation-user-picker"
          />
          <div v-else class="readonly-delegate">
            <strong>{{ editingItem.delegate_name || editingItem.delegate_username }}</strong>
            <span class="muted"> ({{ editingItem.delegate_username }})</span>
          </div>
        </div>

        <div class="field-row inline-switch">
          <label class="field-label">{{ t('delegation.col_enabled') }}</label>
          <ToggleSwitch v-model="form.enabled" data-testid="delegation-dialog-enabled" />
        </div>

        <div class="field-row">
          <label class="field-label">{{ t('delegation.start_date') }}</label>
          <div class="date-input-wrap">
            <input
              v-model="form.start_local"
              type="datetime-local"
              class="dt-input"
              data-testid="delegation-dialog-start"
            />
            <Button
              v-if="form.start_local"
              icon="pi pi-times"
              size="small"
              severity="secondary"
              text
              @click="form.start_local = ''"
            />
          </div>
          <small class="help-text">{{ t('delegation.date_optional_hint') }}</small>
        </div>

        <div class="field-row">
          <label class="field-label">{{ t('delegation.end_date') }}</label>
          <div class="date-input-wrap">
            <input
              v-model="form.end_local"
              type="datetime-local"
              class="dt-input"
              data-testid="delegation-dialog-end"
            />
            <Button
              v-if="form.end_local"
              icon="pi pi-times"
              size="small"
              severity="secondary"
              text
              @click="form.end_local = ''"
            />
          </div>
        </div>

        <div class="field-row">
          <label class="field-label">{{ t('delegation.col_note') }}</label>
          <InputText
            v-model="form.note"
            maxlength="200"
            fluid
            :placeholder="t('delegation.note_placeholder')"
            data-testid="delegation-dialog-note"
          />
        </div>
      </div>

      <template #footer>
        <Button
          :label="t('cancel')"
          severity="secondary"
          outlined
          @click="dialogVisible = false"
        />
        <Button
          :label="t('save')"
          icon="pi pi-check"
          :loading="saving"
          data-testid="delegation-dialog-save"
          @click="saveDialog"
        />
      </template>
    </Dialog>
  </div>
</template>

<style scoped>
.delegation-view {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.view-header h2 {
  margin: 0 0 4px;
  font-size: 1.25rem;
}

.subtitle {
  margin: 0;
  color: var(--fbv-text-muted);
  font-size: 0.9rem;
}

.mb-12 {
  margin-bottom: 4px;
}

.panel-card {
  background: var(--fbv-surface);
  border: 1px solid var(--fbv-border);
  border-radius: 10px;
  overflow: hidden;
}

.panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 12px 16px;
  background: var(--fbv-surface-alt);
  border-bottom: 1px solid var(--fbv-border);
}

.panel-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 700;
  font-size: 0.95rem;
}

.panel-body {
  padding: 14px 16px;
  overflow-x: auto;
}

.empty-state {
  color: var(--fbv-text-muted);
  font-size: 0.9rem;
  padding: 12px 0;
}

.del-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.88rem;
}

.del-table th,
.del-table td {
  padding: 10px 8px;
  border-bottom: 1px solid var(--fbv-border);
  text-align: left;
  vertical-align: middle;
}

.del-table th {
  font-weight: 600;
  color: var(--fbv-text-muted);
  font-size: 0.82rem;
}

.col-right {
  text-align: right;
  white-space: nowrap;
}

.actions-cell {
  display: flex;
  justify-content: flex-end;
  gap: 4px;
}

.muted {
  color: var(--fbv-text-muted);
  font-size: 0.82rem;
}

.dialog-form {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.field-row {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.field-row.inline-switch {
  flex-direction: row;
  align-items: center;
  justify-content: space-between;
}

.field-label {
  font-weight: 600;
  font-size: 0.88rem;
}

.date-input-wrap {
  display: flex;
  align-items: center;
  gap: 6px;
}

.dt-input {
  flex: 1;
  padding: 8px 10px;
  border: 1px solid var(--fbv-border);
  border-radius: 6px;
  background: var(--fbv-surface);
  color: var(--fbv-text);
  font-size: 0.9rem;
}

.help-text {
  color: var(--fbv-text-muted);
  font-size: 0.8rem;
}

.readonly-delegate {
  padding: 8px 10px;
  border: 1px solid var(--fbv-border);
  border-radius: 6px;
  background: var(--fbv-surface-alt);
}
</style>

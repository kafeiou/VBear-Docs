<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import Button from 'primevue/button'
import InputText from 'primevue/inputtext'
import InputNumber from 'primevue/inputnumber'
import Password from 'primevue/password'
import Select from 'primevue/select'
import Checkbox from 'primevue/checkbox'
import Tag from 'primevue/tag'
import Message from 'primevue/message'
import { listGroups, type GroupItem } from '@/api/group'
import {
  getLdapConfig,
  saveLdapConfig,
  testLdapConnection,
  type LdapServerConfig,
} from '@/api/settings'
import { extractApiError } from '@/api/client'

interface LdapServerRow extends LdapServerConfig {
  testLoading?: boolean
  testStatus?: 'success' | 'error'
  testMessage?: string
}

const { t } = useI18n()

const servers = ref<LdapServerRow[]>([])
const groups = ref<GroupItem[]>([])
const saving = ref(false)
const saveResult = ref('')
const saveError = ref('')

const securityOptions = computed(() => [
  { label: t('settings.ldap.security_none'), value: 'NONE' },
  { label: t('settings.ldap.security_ssl'), value: 'SSL' },
  { label: t('settings.ldap.security_starttls'), value: 'STARTTLS' },
])

const groupSyncOptions = computed(() => [
  { label: t('settings.ldap.group_sync_first_login'), value: 'FIRST_LOGIN' },
  { label: t('settings.ldap.group_sync_add_only'), value: 'ADD_ONLY' },
  { label: t('settings.ldap.group_sync_full_sync'), value: 'FULL_SYNC' },
])

const groupOptions = computed(() => [
  { label: '—', value: '' },
  ...groups.value.map((g) => ({ label: g.name, value: g.id })),
])

function createDefaultServer(index: number): LdapServerRow {
  return {
    name: `LDAP #${index + 1}`,
    enabled: index !== 0,
    host: '',
    port: 389,
    usessl: false,
    usestarttls: false,
    security: 'NONE',
    trust_self_signed: true,
    admin_dn: '',
    admin_password: '',
    base_dn: '',
    filter: '(&(objectClass=person)(uid=USERNAME))',
    default_email: '',
    default_storage: 100,
    default_group: '',
    default_groupmembership: '',
    group_sync_mode: 'FIRST_LOGIN',
    default_name_attribute: 'cn',
  }
}

function normalizeServer(raw: Partial<LdapServerConfig>, idx: number): LdapServerRow {
  const usessl = Boolean(raw.usessl)
  const usestarttls = !usessl && Boolean(raw.usestarttls)
  const security: 'NONE' | 'SSL' | 'STARTTLS' = usessl ? 'SSL' : usestarttls ? 'STARTTLS' : 'NONE'
  return {
    name: raw.name || `LDAP #${idx + 1}`,
    enabled: Boolean(raw.enabled),
    host: raw.host || '',
    port: raw.port || 389,
    usessl,
    usestarttls,
    security,
    trust_self_signed: raw.trust_self_signed !== false,
    admin_dn: raw.admin_dn || '',
    admin_password: raw.admin_password || '',
    base_dn: raw.base_dn || '',
    filter: raw.filter || '(&(objectClass=person)(uid=USERNAME))',
    default_email: raw.default_email || '',
    default_storage: raw.default_storage ? Math.round(raw.default_storage / 1_000_000) : 100,
    default_group: raw.default_group || '',
    default_groupmembership: raw.default_groupmembership || '',
    group_sync_mode:
      raw.group_sync_mode === 'ADD_ONLY' || raw.group_sync_mode === 'FULL_SYNC'
        ? raw.group_sync_mode
        : 'FIRST_LOGIN',
    default_name_attribute: raw.default_name_attribute || 'cn',
  }
}

async function loadConfig() {
  try {
    const data = await getLdapConfig()
    if (Array.isArray(data.servers) && data.servers.length > 0) {
      servers.value = data.servers.map((s, idx) => normalizeServer(s, idx))
    } else if (data.host) {
      servers.value = [
        normalizeServer(
          {
            ...data,
            name: 'Primary LDAP',
            group_sync_mode: (data.group_sync_mode as 'FIRST_LOGIN' | 'ADD_ONLY' | 'FULL_SYNC') || 'FIRST_LOGIN',
          },
          0,
        ),
      ]
    } else {
      servers.value = [createDefaultServer(0)]
    }
  } catch {
    servers.value = [createDefaultServer(0)]
  }
}

function addServer() {
  servers.value.push(createDefaultServer(servers.value.length))
}

function removeServer(idx: number) {
  servers.value.splice(idx, 1)
}

function moveUp(idx: number) {
  if (idx <= 0) return
  const tmp = servers.value[idx - 1]
  servers.value[idx - 1] = servers.value[idx]
  servers.value[idx] = tmp
}

function moveDown(idx: number) {
  if (idx >= servers.value.length - 1) return
  const tmp = servers.value[idx + 1]
  servers.value[idx + 1] = servers.value[idx]
  servers.value[idx] = tmp
}

function onSecurityChange(srv: LdapServerRow) {
  if (srv.security === 'SSL') {
    srv.usessl = true
    srv.usestarttls = false
    if (srv.port === 389) srv.port = 636
  } else if (srv.security === 'STARTTLS') {
    srv.usessl = false
    srv.usestarttls = true
    if (srv.port === 636) srv.port = 389
  } else {
    srv.usessl = false
    srv.usestarttls = false
    if (srv.port === 636) srv.port = 389
  }
}

function applyPreset(srv: LdapServerRow, preset: 'lldap' | 'ad2025') {
  if (preset === 'lldap') {
    if (!srv.name || /^LDAP #\d+$/.test(srv.name)) srv.name = 'LLDAP (LDAPS)'
    if (!srv.host) srv.host = 'ldap.example.com'
    srv.port = 636
    srv.security = 'SSL'
    srv.usessl = true
    srv.usestarttls = false
    srv.trust_self_signed = true
    srv.admin_dn = 'uid=admin,ou=people,dc=example,dc=com'
    srv.base_dn = 'ou=people,dc=example,dc=com'
    srv.filter = '(&(objectClass=person)(uid=USERNAME))'
    srv.default_name_attribute = 'cn'
    srv.default_groupmembership = ''
  } else {
    if (!srv.name || /^LDAP #\d+$/.test(srv.name)) srv.name = 'Windows AD 2025 (LDAPS)'
    if (!srv.host) srv.host = 'ad2025.corp.example.com'
    srv.port = 636
    srv.security = 'SSL'
    srv.usessl = true
    srv.usestarttls = false
    srv.trust_self_signed = true
    srv.admin_dn = 'CN=ldap-bind,CN=Users,DC=corp,DC=example,DC=com'
    srv.base_dn = 'DC=corp,DC=example,DC=com'
    srv.filter = '(sAMAccountName=USERNAME)'
    srv.default_name_attribute = 'displayName'
    srv.default_groupmembership = 'memberOf'
  }
}

function isServerValid(srv: LdapServerRow): boolean {
  if (!srv.name.trim()) return false
  if (!srv.enabled) return true
  return Boolean(
    srv.host.trim()
      && srv.port > 0
      && srv.admin_dn.trim()
      && srv.admin_password.trim()
      && srv.base_dn.trim()
      && srv.filter.includes('USERNAME')
      && srv.default_name_attribute.trim(),
  )
}

const allValid = computed(() => servers.value.every(isServerValid))

async function handleTest(srv: LdapServerRow) {
  srv.testLoading = true
  srv.testStatus = undefined
  srv.testMessage = undefined
  try {
    await testLdapConnection({
      host: srv.host,
      port: srv.port,
      usessl: srv.security === 'SSL',
      usestarttls: srv.security === 'STARTTLS',
      trust_self_signed: srv.trust_self_signed !== false,
      admin_dn: srv.admin_dn,
      admin_password: srv.admin_password,
      base_dn: srv.base_dn,
    })
    srv.testStatus = 'success'
    srv.testMessage = t('settings.ldap.test_success')
  } catch (err) {
    srv.testStatus = 'error'
    const detail = extractApiError(err).message
    srv.testMessage = detail ? `${t('settings.ldap.test_error')}: ${detail}` : t('settings.ldap.test_error')
  } finally {
    srv.testLoading = false
  }
}

async function handleSave() {
  if (!allValid.value || saving.value) return
  saving.value = true
  saveResult.value = ''
  saveError.value = ''
  try {
    const payload = servers.value.map((srv, idx) => ({
      name: srv.name.trim(),
      enabled: srv.enabled,
      host: srv.host.trim(),
      port: srv.port,
      usessl: srv.security === 'SSL',
      usestarttls: srv.security === 'STARTTLS',
      trust_self_signed: srv.trust_self_signed !== false,
      admin_dn: srv.admin_dn.trim(),
      admin_password: srv.admin_password,
      base_dn: srv.base_dn.trim(),
      filter: srv.filter.trim(),
      default_email: srv.default_email.trim(),
      default_storage: (Number(srv.default_storage) || 100) * 1_000_000,
      default_group: srv.default_group || '',
      default_groupmembership: srv.default_groupmembership.trim(),
      group_sync_mode: srv.group_sync_mode || 'FIRST_LOGIN',
      default_name_attribute: srv.default_name_attribute.trim() || 'cn',
      order: idx,
    }))
    await saveLdapConfig(payload)
    await loadConfig()
    saveResult.value = t('settings.ldap.saved')
    setTimeout(() => {
      saveResult.value = ''
    }, 5000)
  } catch (err) {
    saveError.value = extractApiError(err).message
  } finally {
    saving.value = false
  }
}

onMounted(async () => {
  await Promise.all([
    loadConfig(),
    listGroups().then((list) => { groups.value = list }).catch(() => {}),
  ])
})
</script>

<template>
  <div class="settings-ldap" data-testid="settings-ldap-view">
    <div class="header-row">
      <h1 class="page-title">{{ t('settings.ldap.title') }}</h1>
      <Button
        :label="t('settings.ldap.add_server')"
        icon="pi pi-plus"
        severity="secondary"
        outlined
        size="small"
        data-testid="ldap-add-server-btn"
        @click="addServer"
      />
    </div>
    <p class="desc-text">{{ t('settings.ldap.multi_help') }}</p>

    <Message v-if="servers.length === 0" severity="info" :closable="false">
      {{ t('settings.ldap.no_servers') }}
    </Message>

    <div
      v-for="(ldap, idx) in servers"
      :key="idx"
      class="ldap-card"
      :data-testid="`ldap-server-card-${idx}`"
    >
      <div class="card-head">
        <div class="head-left">
          <span class="idx-badge">#{{ idx + 1 }}</span>
          <strong>{{ ldap.name || `LDAP #${idx + 1}` }}</strong>
          <Tag
            :value="ldap.enabled ? t('settings.ldap.status_enabled') : t('settings.ldap.status_disabled')"
            :severity="ldap.enabled ? 'success' : 'secondary'"
          />
        </div>
        <div class="head-right">
          <Button icon="pi pi-arrow-up" severity="secondary" outlined size="small" :disabled="idx === 0" @click="moveUp(idx)" />
          <Button icon="pi pi-arrow-down" severity="secondary" outlined size="small" :disabled="idx === servers.length - 1" @click="moveDown(idx)" />
          <Button
            :label="t('settings.ldap.remove_server')"
            icon="pi pi-trash"
            severity="danger"
            outlined
            size="small"
            @click="removeServer(idx)"
          />
        </div>
      </div>

      <div class="card-body">
        <div class="form-row">
          <label class="form-label">{{ t('settings.ldap.enabled') }}</label>
          <div class="form-col"><Checkbox v-model="ldap.enabled" binary :data-testid="`ldap-enabled-${idx}`" /></div>
        </div>
        <div class="form-row">
          <label class="form-label">{{ t('settings.ldap.server_name') }} *</label>
          <div class="form-col"><InputText v-model="ldap.name" maxlength="100" fluid /></div>
        </div>

        <template v-if="ldap.enabled">
          <div class="form-row">
            <label class="form-label">{{ t('settings.ldap.presets_label') }}</label>
            <div class="form-col">
              <div class="btn-row">
                <Button
                  type="button"
                  :label="t('settings.ldap.preset_lldap')"
                  icon="pi pi-sparkles"
                  severity="secondary"
                  outlined
                  size="small"
                  data-testid="ldap-preset-lldap"
                  @click="applyPreset(ldap, 'lldap')"
                />
                <Button
                  type="button"
                  :label="t('settings.ldap.preset_ad2025')"
                  icon="pi pi-microsoft"
                  severity="secondary"
                  outlined
                  size="small"
                  data-testid="ldap-preset-ad2025"
                  @click="applyPreset(ldap, 'ad2025')"
                />
              </div>
              <small class="help-text">{{ t('settings.ldap.presets_help') }}</small>
            </div>
          </div>

          <div class="form-row">
            <label class="form-label">{{ t('settings.ldap.host') }} *</label>
            <div class="form-col"><InputText v-model="ldap.host" maxlength="250" fluid /></div>
          </div>
          <div class="form-row">
            <label class="form-label">{{ t('settings.ldap.port') }} *</label>
            <div class="form-col short-col"><InputNumber v-model="ldap.port" :use-grouping="false" fluid /></div>
          </div>
          <div class="form-row">
            <label class="form-label">{{ t('settings.ldap.security') }}</label>
            <div class="form-col">
              <Select
                v-model="ldap.security"
                :options="securityOptions"
                option-label="label"
                option-value="value"
                fluid
                @change="onSecurityChange(ldap)"
              />
            </div>
          </div>
          <div v-if="ldap.security === 'SSL' || ldap.security === 'STARTTLS'" class="form-row">
            <span class="form-label" />
            <div class="form-col">
              <label class="check-label">
                <Checkbox v-model="ldap.trust_self_signed" binary />
                <span>{{ t('settings.ldap.trust_self_signed') }}</span>
              </label>
              <small class="help-text">{{ t('settings.ldap.trust_self_signed_help') }}</small>
            </div>
          </div>
          <div class="form-row">
            <label class="form-label">{{ t('settings.ldap.admin_dn') }} *</label>
            <div class="form-col"><InputText v-model="ldap.admin_dn" maxlength="250" fluid /></div>
          </div>
          <div class="form-row">
            <label class="form-label">{{ t('settings.ldap.admin_password') }} *</label>
            <div class="form-col">
              <Password v-model="ldap.admin_password" :feedback="false" toggle-mask fluid :input-props="{ autocomplete: 'new-password' }" />
            </div>
          </div>
          <div class="form-row">
            <label class="form-label">{{ t('settings.ldap.base_dn') }} *</label>
            <div class="form-col"><InputText v-model="ldap.base_dn" maxlength="250" fluid /></div>
          </div>
          <div class="form-row">
            <label class="form-label">{{ t('settings.ldap.filter') }} *</label>
            <div class="form-col">
              <InputText v-model="ldap.filter" maxlength="250" fluid placeholder="(&(objectClass=person)(uid=USERNAME))" />
            </div>
          </div>
          <div class="form-row">
            <label class="form-label">{{ t('settings.ldap.default_email') }}</label>
            <div class="form-col">
              <InputText v-model="ldap.default_email" maxlength="250" fluid placeholder="noreply@example.com" />
              <small class="help-text">{{ t('settings.ldap.default_email_help') }}</small>
            </div>
          </div>
          <div class="form-row">
            <label class="form-label">{{ t('settings.ldap.default_groupmembership') }}</label>
            <div class="form-col">
              <InputText v-model="ldap.default_groupmembership" maxlength="250" fluid placeholder="memberOf" />
              <small class="help-text">{{ t('settings.ldap.default_groupmembership_help') }}</small>
            </div>
          </div>
          <div v-if="ldap.default_groupmembership" class="form-row">
            <label class="form-label">{{ t('settings.ldap.group_sync_mode') }}</label>
            <div class="form-col">
              <Select v-model="ldap.group_sync_mode" :options="groupSyncOptions" option-label="label" option-value="value" fluid />
              <small class="help-text">{{ t('settings.ldap.group_sync_mode_help') }}</small>
            </div>
          </div>
          <div class="form-row">
            <label class="form-label">{{ t('settings.ldap.default_name_attribute') }} *</label>
            <div class="form-col">
              <InputText v-model="ldap.default_name_attribute" maxlength="250" fluid placeholder="cn" />
              <small class="help-text">{{ t('settings.ldap.default_name_attribute_help') }}</small>
            </div>
          </div>
          <div class="form-row">
            <label class="form-label">{{ t('settings.ldap.default_storage') }}</label>
            <div class="form-col inline-pair">
              <InputNumber v-model="ldap.default_storage" :min="0" :use-grouping="false" />
              <span>{{ t('filter.filesize.mb') }}</span>
            </div>
          </div>
          <div class="form-row">
            <label class="form-label">{{ t('settings.ldap.default_group') }}</label>
            <div class="form-col">
              <Select v-model="ldap.default_group" :options="groupOptions" option-label="label" option-value="value" filter fluid />
            </div>
          </div>
          <div class="form-row">
            <span class="form-label" />
            <div class="form-col">
              <Button
                type="button"
                :label="t('settings.ldap.test_connection')"
                icon="pi pi-bolt"
                severity="info"
                size="small"
                :loading="ldap.testLoading"
                :disabled="!ldap.host || !ldap.port || !ldap.admin_dn || !ldap.admin_password"
                @click="handleTest(ldap)"
              />
              <Message
                v-if="ldap.testMessage"
                :severity="ldap.testStatus === 'success' ? 'success' : 'error'"
                :closable="false"
              >
                {{ ldap.testMessage }}
              </Message>
            </div>
          </div>
        </template>
      </div>
    </div>

    <div class="save-bar">
      <Button
        :label="t('save')"
        icon="pi pi-check"
        :loading="saving"
        :disabled="!allValid"
        data-testid="ldap-save-btn"
        @click="handleSave"
      />
    </div>

    <Message v-if="saveResult" severity="success" :closable="false">{{ saveResult }}</Message>
    <Message v-if="saveError" severity="error" :closable="false">{{ saveError }}</Message>
  </div>
</template>

<style scoped>
.settings-ldap {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.header-row {
  display: flex;
  align-items: center;
  justify-content: flex-start;
  gap: 16px;
  flex-wrap: wrap;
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

.ldap-card {
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border-color);
  border-radius: 10px;
  overflow: hidden;
}

.card-head {
  display: flex;
  align-items: center;
  justify-content: flex-start;
  gap: 16px;
  padding: 10px 16px;
  background: var(--fbv-surface-subtle);
  border-bottom: 1px solid var(--fbv-border-color);
  flex-wrap: wrap;
}

.head-left,
.head-right {
  display: flex;
  align-items: center;
  gap: 8px;
}

.idx-badge {
  font-size: 0.78rem;
  font-weight: 700;
  padding: 2px 8px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--p-primary-color) 16%, transparent);
  color: var(--p-primary-color);
}

.card-body {
  padding: 16px 20px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.form-row {
  display: grid;
  grid-template-columns: 180px minmax(0, 1fr);
  gap: 12px;
  align-items: start;
}

.form-label {
  font-weight: 600;
  font-size: 0.88rem;
  text-align: right;
  padding-top: 6px;
}

.form-col {
  display: flex;
  flex-direction: column;
  gap: 4px;
  max-width: 560px;
}

.short-col {
  max-width: 180px;
}

.btn-row,
.inline-pair {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.check-label {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
}

.help-text {
  color: var(--fbv-text-muted);
  font-size: 0.8rem;
}

.save-bar {
  display: flex;
  justify-content: flex-start;
}
</style>

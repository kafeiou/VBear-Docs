<script setup lang="ts">
import { computed, onMounted, onUnmounted, provide, ref } from 'vue'
import { RouterView, useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import DOMPurify from 'dompurify'
import Button from 'primevue/button'
import InputText from 'primevue/inputtext'
import Select from 'primevue/select'
import Tag from 'primevue/tag'
import { listUsers, type UserListItem } from '@/api/user'
import { listGroups, type GroupItem } from '@/api/group'
import {
  buildOrgHierarchyIndex,
  getUserOrgLabel,
  userMatchesOrgFilter,
} from '@/utils/orgTree'
import { formatDate } from '@/utils/format'
import { useDirectoryStore } from '@/stores/directory'
import { onLocaleChange } from '@/i18n'

const PAGE_SIZE = 20

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const directory = useDirectoryStore()

const loading = ref(false)
const users = ref<UserListItem[]>([])
const allGroups = ref<GroupItem[]>([])
const searchQuery = ref('')
const orgFilter = ref('ALL')
const statusFilter = ref<'active' | 'disabled' | 'all'>('active')
const currentPage = ref(1)
const localeTick = ref(0)

let unbindLocale: (() => void) | null = null

const activeUsername = computed(() =>
  route.name === 'settings-user-edit' ? String(route.params.username || '') : '',
)

const orgIndex = computed(() => {
  void localeTick.value
  return buildOrgHierarchyIndex(allGroups.value, (name, map) =>
    directory.formatGroupDisplay(name, map),
  )
})

const orgFilterSelectOptions = computed(() => [
  { value: 'ALL', label: t('settings.user.filter_org_all') },
  ...orgIndex.value.orgFilterOptions.map((o) => ({ value: o.id, label: o.label })),
  { value: '__UNASSIGNED__', label: t('settings.user.filter_org_unassigned') },
])

const orgScopedUsers = computed(() =>
  users.value.filter((u) => userMatchesOrgFilter(u, orgFilter.value, orgIndex.value)),
)

const counts = computed(() => {
  let active = 0
  let disabled = 0
  for (const u of orgScopedUsers.value) {
    if (u.disabled) disabled++
    else active++
  }
  return { active, disabled, all: orgScopedUsers.value.length }
})

const filteredUsers = computed(() => {
  const q = searchQuery.value.trim().toLowerCase()
  const list = orgScopedUsers.value.filter((u) => {
    if (statusFilter.value === 'active' && u.disabled) return false
    if (statusFilter.value === 'disabled' && !u.disabled) return false
    if (q) {
      const hay = [
        u.username || '',
        u.name || '',
        u.email || '',
        getUserOrgLabel(u, orgIndex.value),
      ]
        .join(' ')
        .toLowerCase()
      if (!hay.includes(q)) return false
    }
    return true
  })
  return list.slice().sort((a, b) => {
    const da = a.disabled ? 1 : 0
    const db = b.disabled ? 1 : 0
    if (da !== db) return da - db
    return (a.username || '').toLowerCase().localeCompare((b.username || '').toLowerCase())
  })
})

const totalPages = computed(() => Math.max(1, Math.ceil(filteredUsers.value.length / PAGE_SIZE)))
const safePage = computed(() => Math.min(currentPage.value, totalPages.value))
const pagedUsers = computed(() => {
  const start = (safePage.value - 1) * PAGE_SIZE
  return filteredUsers.value.slice(start, start + PAGE_SIZE)
})
const pageStart = computed(() =>
  filteredUsers.value.length > 0 ? (safePage.value - 1) * PAGE_SIZE + 1 : 0,
)
const pageEnd = computed(() =>
  Math.min(safePage.value * PAGE_SIZE, filteredUsers.value.length),
)

async function loadUsers() {
  loading.value = true
  try {
    users.value = await listUsers(1, true)
  } finally {
    loading.value = false
  }
}

async function loadAll() {
  loading.value = true
  try {
    const [uList, gList] = await Promise.all([
      listUsers(1, true).catch(() => [] as UserListItem[]),
      listGroups(1, true).catch(() => [] as GroupItem[]),
    ])
    users.value = uList
    allGroups.value = gList
  } finally {
    loading.value = false
  }
}

function setStatusFilter(st: 'active' | 'disabled' | 'all') {
  statusFilter.value = st
  currentPage.value = 1
}

function editUser(u: UserListItem) {
  router.push({ name: 'settings-user-edit', params: { username: u.username } })
}

function goAddUser() {
  router.push({ name: 'settings-user-add' })
}

provide('settingsUsersContext', {
  users,
  loadUsers,
})

onMounted(async () => {
  unbindLocale = onLocaleChange(() => {
    localeTick.value++
  })
  await directory.ensureLoaded()
  await loadAll()
})

onUnmounted(() => {
  if (unbindLocale) unbindLocale()
})
</script>

<template>
  <div class="settings-users-page" data-testid="settings-users-view">
    <div class="page-header">
      <h1 v-html="DOMPurify.sanitize(t('settings.user.title'))" />
      <Button
        type="button"
        size="small"
        icon="pi pi-user-plus"
        :label="t('settings.user.add_user')"
        data-testid="settings-add-user-btn"
        @click="goAddUser"
      />
    </div>

    <div class="split-grid">
      <!-- Left 4-col user list -->
      <div class="list-panel">
        <div class="search-wrap">
          <InputText
            v-model="searchQuery"
            size="small"
            fluid
            :placeholder="t('settings.user.search_placeholder')"
            data-testid="settings-user-search"
            @update:model-value="currentPage = 1"
          />
          <Button
            v-if="searchQuery"
            type="button"
            icon="pi pi-times"
            size="small"
            text
            severity="secondary"
            class="clear-btn"
            :title="t('document.search_clear')"
            @click="searchQuery = ''; currentPage = 1"
          />
        </div>

        <Select
          v-if="orgIndex.hasCompanyGroups"
          v-model="orgFilter"
          :options="orgFilterSelectOptions"
          option-label="label"
          option-value="value"
          size="small"
          fluid
          @change="currentPage = 1"
        />

        <div class="status-tabs">
          <button
            type="button"
            class="status-tab"
            :class="{ 'is-active': statusFilter === 'active' }"
            @click="setStatusFilter('active')"
          >
            {{ t('settings.user.filter_active') }} ({{ counts.active }})
          </button>
          <button
            type="button"
            class="status-tab"
            :class="{ 'is-active is-danger': statusFilter === 'disabled' }"
            @click="setStatusFilter('disabled')"
          >
            {{ t('settings.user.filter_disabled') }} ({{ counts.disabled }})
          </button>
          <button
            type="button"
            class="status-tab"
            :class="{ 'is-active is-info': statusFilter === 'all' }"
            @click="setStatusFilter('all')"
          >
            {{ t('settings.user.filter_all') }} ({{ counts.all }})
          </button>
        </div>

        <div class="table-scroll">
          <table class="user-table">
            <thead>
              <tr>
                <th>{{ t('settings.user.username') }}</th>
                <th class="col-date">{{ t('settings.user.create_date') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="u in pagedUsers"
                :key="u.username"
                class="user-row"
                :class="{
                  'is-active': activeUsername === u.username,
                  'is-disabled': u.disabled,
                }"
                @click="editUser(u)"
              >
                <td>
                  <div class="user-name-line">
                    <template v-if="!u.disabled">
                      <strong>{{ u.name || u.username }}</strong>
                      <span v-if="u.name" class="muted">({{ u.username }})</span>
                    </template>
                    <s v-else>
                      {{ u.name ? `${u.name} (${u.username})` : u.username }}
                    </s>
                    <Tag
                      v-if="u.disabled"
                      :value="t('settings.user.disabled_badge')"
                      severity="danger"
                      class="mini-tag"
                    />
                    <Tag
                      v-if="u.auth_source === 'LDAP'"
                      value="LDAP"
                      severity="info"
                      class="mini-tag"
                    />
                    <i
                      v-if="u.totp_enabled"
                      class="pi pi-lock totp-icon"
                      :title="t('settings.user.totp_enabled')"
                    />
                  </div>
                  <div
                    v-if="orgIndex.hasCompanyGroups && getUserOrgLabel(u, orgIndex)"
                    class="user-org-sub"
                  >
                    <i class="pi pi-sitemap" /> {{ getUserOrgLabel(u, orgIndex) }}
                  </div>
                </td>
                <td class="col-date">{{ formatDate(u.create_date) }}</td>
              </tr>

              <tr v-if="!loading && pagedUsers.length === 0">
                <td colspan="2" class="empty-cell">
                  {{ t('settings.user.no_matching_users') }}
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <div v-if="filteredUsers.length > 0" class="pager-bar">
          <span>{{ pageStart }}–{{ pageEnd }} / {{ filteredUsers.length }}</span>
          <div v-if="totalPages > 1" class="pager-btns">
            <Button
              type="button"
              size="small"
              severity="secondary"
              outlined
              icon="pi pi-chevron-left"
              :disabled="safePage <= 1"
              @click="currentPage = Math.max(1, safePage - 1)"
            />
            <span>{{ safePage }} / {{ totalPages }}</span>
            <Button
              type="button"
              size="small"
              severity="secondary"
              outlined
              icon="pi pi-chevron-right"
              :disabled="safePage >= totalPages"
              @click="currentPage = Math.min(totalPages, safePage + 1)"
            />
          </div>
        </div>
      </div>

      <!-- Right 8-col add/edit area -->
      <div class="detail-panel">
        <RouterView />
      </div>
    </div>
  </div>
</template>

<style scoped>
.settings-users-page {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.page-header {
  display: flex;
  align-items: center;
  justify-content: flex-start;
  gap: 16px;
  flex-wrap: wrap;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--fbv-border);
}

.page-header h1 {
  margin: 0;
  font-size: 1.45rem;
  font-weight: 700;
}

.split-grid {
  display: grid;
  grid-template-columns: minmax(320px, 380px) minmax(0, 1fr);
  gap: 18px;
  align-items: start;
}

.list-panel {
  background: var(--fbv-surface);
  border: 1px solid var(--fbv-border);
  border-radius: 8px;
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.search-wrap {
  position: relative;
  display: flex;
  align-items: center;
}

.clear-btn {
  position: absolute;
  right: 2px;
  width: 26px;
  height: 26px;
  padding: 0;
}

.status-tabs {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 4px;
}

.status-tab {
  padding: 5px 4px;
  font-size: 0.78rem;
  font-weight: 600;
  border: 1px solid var(--fbv-border);
  border-radius: 6px;
  background: var(--fbv-surface-alt);
  color: var(--fbv-text-muted);
  cursor: pointer;
}

.status-tab.is-active {
  background: var(--p-primary-color, #2563eb);
  border-color: var(--p-primary-color, #2563eb);
  color: #ffffff;
}

.status-tab.is-active.is-danger {
  background: #dc2626;
  border-color: #dc2626;
}

.status-tab.is-active.is-info {
  background: #0284c7;
  border-color: #0284c7;
}

.table-scroll {
  max-height: 62vh;
  overflow-y: auto;
}

.user-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.86rem;
}

.user-table th,
.user-table td {
  padding: 7px 6px;
  border-bottom: 1px solid var(--fbv-border);
  text-align: left;
  vertical-align: top;
}

.user-table th {
  font-weight: 700;
  font-size: 0.8rem;
  color: var(--fbv-text-muted);
}

.user-row {
  cursor: pointer;
}

.user-row:hover {
  background: var(--fbv-surface-alt);
}

.user-row.is-active {
  background: rgba(14, 165, 233, 0.14);
}

.user-row.is-disabled {
  opacity: 0.76;
  color: var(--fbv-text-muted);
}

.user-name-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
}

.muted {
  color: var(--fbv-text-muted);
  font-size: 0.82rem;
}

.mini-tag {
  font-size: 0.68rem;
  padding: 1px 5px;
}

.totp-icon {
  font-size: 0.78rem;
  color: var(--fbv-text-muted);
}

.user-org-sub {
  font-size: 0.76rem;
  color: var(--fbv-text-muted);
  margin-top: 2px;
}

.col-date {
  white-space: nowrap;
  font-size: 0.78rem;
  color: var(--fbv-text-muted);
  text-align: right;
}

.empty-cell {
  text-align: center;
  padding: 18px 8px;
  color: var(--fbv-text-muted);
}

.pager-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 0.8rem;
  color: var(--fbv-text-muted);
  padding-top: 4px;
}

.pager-btns {
  display: flex;
  align-items: center;
  gap: 6px;
}

.detail-panel {
  min-width: 0;
}

@media (max-width: 1024px) {
  .split-grid {
    grid-template-columns: 1fr;
  }
}
</style>

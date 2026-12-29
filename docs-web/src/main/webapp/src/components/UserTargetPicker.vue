<script setup lang="ts">
import { nextTick, ref, watch } from 'vue'
import AutoComplete from 'primevue/autocomplete'
import { searchAclTargets, type AclTarget } from '@/api/acl'
import { listUsers, type UserListItem } from '@/api/user'
import { listGroups, type GroupItem } from '@/api/group'
import { useDirectoryStore } from '@/stores/directory'
import {
  buildOrgHierarchyIndex,
  getUserOrgLabel,
  userMatchesOrgFilter,
} from '@/utils/orgTree'

export interface SelectedTarget {
  type: 'USER' | 'GROUP'
  name: string
  label: string
  sublabel?: string
}

const USER_CACHE_TTL_MS = 60_000
let cachedUsers: UserListItem[] | null = null
let cachedGroups: GroupItem[] | null = null
let cachedAt = 0
let cacheInflight: Promise<{ users: UserListItem[]; groups: GroupItem[] }> | null = null

async function loadCachedUserDirectory(force = false): Promise<{ users: UserListItem[]; groups: GroupItem[] }> {
  const now = Date.now()
  if (!force && cachedUsers && cachedGroups && now - cachedAt < USER_CACHE_TTL_MS) {
    return { users: cachedUsers, groups: cachedGroups }
  }
  if (!force && cacheInflight) {
    return cacheInflight
  }
  cacheInflight = (async () => {
    const [users, groups] = await Promise.all([
      listUsers(1, true).catch(() => []),
      listGroups(1, true, true).catch(() => []),
    ])
    cachedUsers = users
    cachedGroups = groups
    cachedAt = Date.now()
    return { users, groups }
  })().finally(() => {
    cacheInflight = null
  })
  return cacheInflight
}

const props = withDefaults(
  defineProps<{
    modelValue?: SelectedTarget | null
    mode?: 'both' | 'user' | 'group'
    placeholder?: string
    disabled?: boolean
    excludeCommonGroup?: boolean
    excludeNames?: string[]
    orgFilter?: string
    clearOnSelect?: boolean
  }>(),
  {
    modelValue: null,
    mode: 'both',
    placeholder: '',
    disabled: false,
    excludeCommonGroup: true,
    excludeNames: () => [],
    orgFilter: 'ALL',
    clearOnSelect: false,
  },
)

const emit = defineEmits<{
  (e: 'update:modelValue', value: SelectedTarget | null): void
  (e: 'select', value: SelectedTarget): void
}>()

const directory = useDirectoryStore()
const suggestions = ref<SelectedTarget[]>([])
const innerValue = ref<SelectedTarget | string | null>(props.modelValue ?? null)

function isSameTarget(
  a: SelectedTarget | string | null | undefined,
  b: SelectedTarget | string | null | undefined,
): boolean {
  if (!a && !b) return true
  if (!a || !b) return false
  if (typeof a === 'object' && typeof b === 'object') {
    return a.type === b.type && a.name === b.name
  }
  return a === b
}

watch(
  () => props.modelValue,
  (val) => {
    const next = val ?? null
    if (!isSameTarget(innerValue.value, next)) {
      innerValue.value = next
    }
  },
)

watch(innerValue, (val) => {
  if (val && typeof val === 'object') {
    if (!props.clearOnSelect && !isSameTarget(props.modelValue, val)) {
      emit('update:modelValue', val)
    }
  } else if (!val) {
    if (props.modelValue !== null && props.modelValue !== undefined) {
      emit('update:modelValue', null)
    }
  }
})

// Keep cache aligned whenever global directory store is invalidated (e.g. after user/group edits)
watch(
  () => directory.loaded,
  (isLoaded) => {
    if (!isLoaded) {
      cachedAt = 0
    }
  },
)

function formatOption(item: AclTarget): SelectedTarget {
  if (item.type === 'USER') {
    const label = item.display_name?.trim()
      ? `${item.display_name.trim()} (${item.name})`
      : item.name
    const subParts: string[] = []
    if (item.job_title) subParts.push(item.job_title)
    if (item.email) subParts.push(item.email)
    return {
      type: 'USER',
      name: item.name,
      label,
      sublabel: subParts.join(' · '),
    }
  }
  const localized = directory.formatGroupDisplay(item.name)
  return {
    type: 'GROUP',
    name: item.name,
    label: localized !== item.name ? `${localized} (${item.name})` : item.name,
    sublabel: item.org_level !== undefined ? `L${item.org_level}` : undefined,
  }
}

function formatUserListOption(u: UserListItem, orgLabel: string): SelectedTarget {
  const label = u.name?.trim() ? `${u.name.trim()} (${u.username})` : u.username
  const subParts: string[] = []
  if (orgLabel) subParts.push(orgLabel)
  if (u.job_title) subParts.push(u.job_title)
  if (u.email) subParts.push(u.email)
  return {
    type: 'USER',
    name: u.username,
    label,
    sublabel: subParts.join(' · '),
  }
}

async function onComplete(event: { query: string }) {
  try {
    const excluded = new Set(props.excludeNames)
    const q = (event.query || '').trim().toLowerCase()

    if (props.mode === 'user') {
      const { users, groups } = await loadCachedUserDirectory()
      const orgIndex = buildOrgHierarchyIndex(groups, (name, map) =>
        directory.formatGroupDisplay(name, map),
      )
      const orgFilterVal = props.orgFilter || 'ALL'
      const matched: SelectedTarget[] = []
      for (const u of users) {
        if (u.disabled || excluded.has(u.username)) continue
        if (orgFilterVal !== 'ALL' && !userMatchesOrgFilter(u, orgFilterVal, orgIndex)) continue
        const orgLabel = getUserOrgLabel(u, orgIndex)
        if (q) {
          const hit =
            u.username.toLowerCase().includes(q)
            || (u.name && u.name.toLowerCase().includes(q))
            || (u.email && u.email.toLowerCase().includes(q))
            || (u.job_title && u.job_title.toLowerCase().includes(q))
            || (orgLabel && orgLabel.toLowerCase().includes(q))
          if (!hit) continue
        }
        matched.push(formatUserListOption(u, orgLabel))
        if (matched.length >= 50) break
      }
      suggestions.value = matched
      return
    }

    await directory.ensureLoaded()
    const res = await searchAclTargets(event.query || '')
    const out: SelectedTarget[] = []
    if (props.mode === 'both') {
      for (const u of res.users) {
        if (!excluded.has(u.name)) {
          out.push(formatOption(u))
        }
      }
    }
    if (props.mode === 'both' || props.mode === 'group') {
      for (const g of res.groups) {
        if (props.excludeCommonGroup && g.name === 'common') continue
        if (!excluded.has(g.name)) {
          out.push(formatOption(g))
        }
      }
    }
    suggestions.value = out
  } catch {
    suggestions.value = []
  }
}

function onItemSelect(event: { value: SelectedTarget }) {
  emit('select', event.value)
  if (props.clearOnSelect) {
    if (props.modelValue !== null && props.modelValue !== undefined) {
      emit('update:modelValue', null)
    }
    void nextTick(() => {
      innerValue.value = null
    })
  } else if (!isSameTarget(props.modelValue, event.value)) {
    emit('update:modelValue', event.value)
  }
}
</script>

<template>
  <AutoComplete
    v-model="innerValue"
    :suggestions="suggestions"
    option-label="label"
    :placeholder="placeholder"
    :disabled="disabled"
    dropdown
    force-selection
    class="fbv-target-picker"
    @complete="onComplete"
    @item-select="onItemSelect"
    @keydown.enter.prevent
  >
    <template #option="{ option }">
      <div class="fbv-picker-option">
        <i
          :class="option.type === 'USER' ? 'pi pi-user' : 'pi pi-users'"
          class="fbv-picker-icon"
        />
        <div class="fbv-picker-text">
          <div class="fbv-picker-label">{{ option.label }}</div>
          <div v-if="option.sublabel" class="fbv-picker-sub">{{ option.sublabel }}</div>
        </div>
      </div>
    </template>
  </AutoComplete>
</template>

<style scoped>
.fbv-target-picker {
  width: 100%;
}

.fbv-target-picker :deep(input) {
  width: 100%;
}

.fbv-picker-option {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 2px 0;
}

.fbv-picker-icon {
  color: var(--p-primary-color);
  font-size: 0.9rem;
}

.fbv-picker-label {
  font-weight: 500;
  font-size: 0.9rem;
}

.fbv-picker-sub {
  font-size: 0.78rem;
  color: var(--fbv-text-muted);
}
</style>

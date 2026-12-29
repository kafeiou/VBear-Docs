<script setup lang="ts">
import { computed, onMounted, provide, reactive, ref, watch } from 'vue'
import { RouterView, useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import DOMPurify from 'dompurify'
import Button from 'primevue/button'
import InputText from 'primevue/inputtext'
import Tag from 'primevue/tag'
import { listGroups, type GroupItem } from '@/api/group'
import { useAppStore } from '@/stores/app'
import { useDirectoryStore } from '@/stores/directory'
import {
  buildGroupSettingsTree,
  getGroupOrgLevel,
  getOrgLevelLabel,
  type GroupTreeNodeRow,
} from '@/utils/orgTree'

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const appStore = useAppStore()
const directory = useDirectoryStore()

const loading = ref(false)
const groups = ref<GroupItem[]>([])
const query = ref('')
const sections = reactive({
  orgOpen: true,
  roleOpen: true,
})
const expandedMap = reactive<Record<string, boolean>>({})
let initializedExpand = false

const selectedGroupName = computed(() =>
  typeof route.params.name === 'string' ? route.params.name : '',
)

function expandAncestorsOf(groupName: string) {
  if (!groupName) return
  const byName = new Map<string, GroupItem>()
  for (const g of groups.value) byName.set(g.name, g)
  let cur = byName.get(groupName)?.parent
  let guard = 0
  while (cur && byName.has(cur) && guard++ < 30) {
    expandedMap[cur] = true
    cur = byName.get(cur)?.parent
  }
}

async function loadGroups() {
  loading.value = true
  try {
    groups.value = await listGroups()
    if (!initializedExpand && groups.value.length > 0) {
      initializedExpand = true
      if (selectedGroupName.value) {
        expandAncestorsOf(selectedGroupName.value)
      }
    }
  } catch {
    groups.value = []
  } finally {
    loading.value = false
  }
}

provide('settingsGroupsRefresh', loadGroups)
provide('settingsGroupsList', groups)

const treeResult = computed(() =>
  buildGroupSettingsTree(
    groups.value,
    query.value,
    expandedMap,
    (name, map) => directory.formatGroupDisplay(name, map),
  ),
)

function toggleNode(groupName: string, ev: MouseEvent) {
  ev.stopPropagation()
  expandedMap[groupName] = !expandedMap[groupName]
}

function expandAll() {
  for (const g of groups.value) {
    expandedMap[g.name] = true
  }
  sections.orgOpen = true
  sections.roleOpen = true
}

function collapseAll() {
  for (const k of Object.keys(expandedMap)) {
    delete expandedMap[k]
  }
}

function editGroup(group: GroupItem) {
  router.push({ name: 'settings-group-edit', params: { name: group.name } })
}

function addGroup() {
  router.push({ name: 'settings-group-add' })
}

function addChildGroup(group: GroupItem, ev: MouseEvent) {
  ev.stopPropagation()
  const lvl = getGroupOrgLevel(group)
  const nextLevel = lvl > 1 ? lvl - 1 : 0
  expandedMap[group.name] = true
  router.push({
    name: 'settings-group-add',
    query: { parent: group.name, org_level: String(nextLevel) },
  })
}

function orgLevelSeverity(level: number): 'secondary' | 'info' | 'warn' | 'success' {
  if (level === 4) return 'warn'
  if (level === 3) return 'success'
  if (level === 2) return 'info'
  return 'secondary'
}

function displayLabel(row: GroupTreeNodeRow): string {
  return directory.formatGroupDisplay(row.group.name, row.group.display_names)
}

function levelLabel(level: number): string {
  return getOrgLevelLabel(level, appStore.info, t)
}

watch(selectedGroupName, (name) => {
  if (name) {
    expandAncestorsOf(name)
  }
})

onMounted(async () => {
  await Promise.all([directory.ensureLoaded(), loadGroups()])
})
</script>

<template>
  <div class="settings-groups-page" data-testid="settings-groups-page">
    <div class="page-header">
      <h1 v-html="DOMPurify.sanitize(t('settings.group.title'))" />
      <Button
        :label="t('settings.group.add_group')"
        icon="pi pi-plus"
        size="small"
        data-testid="add-group-btn"
        @click="addGroup"
      />
    </div>

    <div class="groups-split">
      <!-- Left Tree Panel -->
      <aside class="tree-panel">
        <div class="tree-toolbar">
          <div class="search-wrap">
            <i class="pi pi-search search-icon" />
            <InputText
              v-model="query"
              size="small"
              :placeholder="t('settings.group.search_placeholder')"
              class="search-input"
              data-testid="settings-group-search"
            />
            <button
              v-if="query"
              type="button"
              class="search-clear"
              :title="t('document.search_clear')"
              @click="query = ''"
            >
              <i class="pi pi-times" />
            </button>
          </div>
          <div class="tree-actions">
            <Button
              icon="pi pi-plus-circle"
              severity="secondary"
              outlined
              size="small"
              v-tooltip.top="t('settings.group.expand_all')"
              data-testid="groups-expand-all"
              @click="expandAll"
            />
            <Button
              icon="pi pi-minus-circle"
              severity="secondary"
              outlined
              size="small"
              v-tooltip.top="t('settings.group.collapse_all')"
              data-testid="groups-collapse-all"
              @click="collapseAll"
            />
          </div>
        </div>

        <div v-if="loading" class="tree-loading">
          <i class="pi pi-spin pi-spinner" /> {{ t('loading') }}
        </div>

        <template v-else>
          <!-- Section 1: Organization Hierarchy Tree -->
          <div v-if="treeResult.orgGroupCount > 0" class="tree-section" data-testid="org-group-section">
            <button
              type="button"
              class="section-header"
              @click="sections.orgOpen = !sections.orgOpen"
            >
              <i :class="sections.orgOpen ? 'pi pi-chevron-down' : 'pi pi-chevron-right'" />
              <i class="pi pi-sitemap text-primary" />
              <span class="section-title">{{ t('settings.group.section_org') }}</span>
              <span class="section-count">
                {{ query.trim() ? treeResult.visibleOrgNodes.length : treeResult.orgGroupCount }}
              </span>
            </button>

            <div v-show="sections.orgOpen" class="tree-list">
              <div v-if="treeResult.visibleOrgNodes.length === 0" class="tree-empty">
                {{ t('settings.group.no_match') }}
              </div>
              <div
                v-for="node in treeResult.visibleOrgNodes"
                :key="node.group.name"
                class="tree-row"
                :class="{
                  active: selectedGroupName === node.group.name,
                  matched: node.directMatch,
                }"
                :style="{ paddingLeft: `${node.depth * 18 + 8}px` }"
                :data-testid="`group-node-${node.group.name}`"
                @click="editGroup(node.group)"
              >
                <button
                  v-if="node.hasChildren"
                  type="button"
                  class="node-toggle"
                  @click="toggleNode(node.group.name, $event)"
                >
                  <i :class="node.expanded ? 'pi pi-caret-down' : 'pi pi-caret-right'" />
                </button>
                <span v-else class="node-toggle-leaf" />

                <div class="node-body">
                  <div class="node-title-row">
                    <i
                      class="node-icon"
                      :class="node.orgLevel > 0 ? 'pi pi-building text-primary' : 'pi pi-shield text-muted'"
                    />
                    <span class="node-name">{{ displayLabel(node) }}</span>
                    <span v-if="displayLabel(node) !== node.group.name" class="node-code">
                      [{{ node.group.name }}]
                    </span>
                    <Tag
                      v-if="node.orgLevel > 0"
                      :value="levelLabel(node.orgLevel)"
                      :severity="orgLevelSeverity(node.orgLevel)"
                      class="level-tag"
                    />
                    <Tag
                      v-else
                      :value="t('settings.group.role_badge')"
                      severity="secondary"
                      class="level-tag"
                    />
                  </div>
                  <div
                    v-if="node.orgLevel > 0 && (node.group.manager_name || node.group.manager_username)"
                    class="node-meta"
                  >
                    <i class="pi pi-user" />
                    {{ node.group.manager_name || node.group.manager_username }}
                  </div>
                  <div
                    v-else-if="node.orgLevel === 0 && node.group.description"
                    class="node-meta"
                  >
                    {{ node.group.description }}
                  </div>
                </div>

                <Button
                  v-if="node.orgLevel >= 2"
                  icon="pi pi-plus"
                  severity="secondary"
                  outlined
                  size="small"
                  class="add-child-btn"
                  v-tooltip.top="t('settings.group.add_child_unit')"
                  :data-testid="`add-child-${node.group.name}`"
                  @click="addChildGroup(node.group, $event)"
                />
              </div>
            </div>
          </div>

          <!-- Section 2: Functional / Role Groups (L0) -->
          <div v-if="treeResult.roleGroupCount > 0" class="tree-section" data-testid="role-group-section">
            <button
              type="button"
              class="section-header"
              @click="sections.roleOpen = !sections.roleOpen"
            >
              <i :class="sections.roleOpen ? 'pi pi-chevron-down' : 'pi pi-chevron-right'" />
              <i class="pi pi-shield text-muted" />
              <span class="section-title">{{ t('settings.group.section_roles') }}</span>
              <span class="section-count">
                {{ query.trim() ? treeResult.visibleRoleNodes.length : treeResult.roleGroupCount }}
              </span>
            </button>

            <div v-show="sections.roleOpen" class="tree-list">
              <div v-if="treeResult.visibleRoleNodes.length === 0" class="tree-empty">
                {{ t('settings.group.no_match') }}
              </div>
              <div
                v-for="node in treeResult.visibleRoleNodes"
                :key="node.group.name"
                class="tree-row"
                :class="{
                  active: selectedGroupName === node.group.name,
                  matched: node.directMatch,
                }"
                :style="{ paddingLeft: `${node.depth * 18 + 8}px` }"
                :data-testid="`group-node-${node.group.name}`"
                @click="editGroup(node.group)"
              >
                <button
                  v-if="node.hasChildren"
                  type="button"
                  class="node-toggle"
                  @click="toggleNode(node.group.name, $event)"
                >
                  <i :class="node.expanded ? 'pi pi-caret-down' : 'pi pi-caret-right'" />
                </button>
                <span v-else class="node-toggle-leaf" />

                <div class="node-body">
                  <div class="node-title-row">
                    <i class="pi pi-shield node-icon text-muted" />
                    <span class="node-name">{{ displayLabel(node) }}</span>
                    <span v-if="displayLabel(node) !== node.group.name" class="node-code">
                      [{{ node.group.name }}]
                    </span>
                  </div>
                  <div v-if="node.group.description" class="node-meta">
                    {{ node.group.description }}
                  </div>
                </div>
              </div>
            </div>
          </div>

          <div
            v-if="treeResult.orgGroupCount === 0 && treeResult.roleGroupCount === 0"
            class="tree-empty"
          >
            {{ t('settings.group.no_match') }}
          </div>
        </template>
      </aside>

      <!-- Right Detail / Edit Form -->
      <section class="group-detail-pane">
        <RouterView />
      </section>
    </div>
  </div>
</template>

<style scoped>
.settings-groups-page {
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
}

.page-header h1 {
  margin: 0;
  font-size: 1.45rem;
}

.groups-split {
  display: grid;
  grid-template-columns: minmax(320px, 5fr) minmax(0, 7fr);
  gap: 16px;
  align-items: start;
}

.tree-panel {
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border-color);
  border-radius: 10px;
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.tree-toolbar {
  display: flex;
  align-items: center;
  gap: 6px;
}

.search-wrap {
  position: relative;
  flex: 1;
  display: flex;
  align-items: center;
}

.search-icon {
  position: absolute;
  left: 10px;
  color: var(--fbv-text-muted);
  font-size: 0.82rem;
  pointer-events: none;
}

.search-input {
  width: 100%;
  padding-left: 30px !important;
  padding-right: 26px !important;
}

.search-clear {
  position: absolute;
  right: 6px;
  background: transparent;
  border: none;
  color: var(--fbv-text-muted);
  cursor: pointer;
  padding: 2px 4px;
}

.tree-actions {
  display: inline-flex;
  gap: 4px;
  flex-shrink: 0;
}

.tree-loading,
.tree-empty {
  text-align: center;
  color: var(--fbv-text-muted);
  padding: 16px 8px;
  font-size: 0.88rem;
}

.tree-section {
  border: 1px solid var(--fbv-border-color);
  border-radius: 8px;
  overflow: hidden;
}

.section-header {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  background: var(--fbv-surface-subtle);
  border: none;
  color: var(--fbv-text);
  font-weight: 600;
  font-size: 0.9rem;
  cursor: pointer;
  text-align: left;
  font-family: inherit;
}

.section-title {
  flex: 1;
}

.section-count {
  font-size: 0.76rem;
  font-weight: 700;
  padding: 1px 7px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--p-primary-color) 16%, transparent);
  color: var(--p-primary-color);
}

.tree-list {
  display: flex;
  flex-direction: column;
  max-height: 540px;
  overflow-y: auto;
}

.tree-row {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 7px 8px;
  border-top: 1px solid var(--fbv-border-color);
  cursor: pointer;
  transition: background-color 0.12s;
}

.tree-row:hover {
  background: var(--fbv-surface-subtle);
}

.tree-row.active {
  background: color-mix(in srgb, var(--p-primary-color) 14%, transparent);
}

.tree-row.matched:not(.active) {
  background: color-mix(in srgb, var(--p-yellow-500, #eab308) 10%, transparent);
}

.node-toggle {
  width: 20px;
  height: 20px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  background: transparent;
  border: none;
  color: var(--fbv-text-muted);
  cursor: pointer;
  padding: 0;
  flex-shrink: 0;
}

.node-toggle-leaf {
  width: 20px;
  flex-shrink: 0;
}

.node-body {
  flex: 1;
  min-width: 0;
}

.node-title-row {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.node-icon {
  font-size: 0.85rem;
}

.node-name {
  font-weight: 600;
  font-size: 0.9rem;
}

.node-code {
  font-size: 0.78rem;
  color: var(--fbv-text-muted);
}

.level-tag {
  font-size: 0.7rem;
  padding: 1px 6px;
}

.node-meta {
  font-size: 0.78rem;
  color: var(--fbv-text-muted);
  margin-top: 2px;
  display: flex;
  align-items: center;
  gap: 4px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.add-child-btn {
  flex-shrink: 0;
  width: 26px !important;
  height: 26px !important;
  padding: 0 !important;
}

.text-primary {
  color: var(--p-primary-color);
}

.text-muted {
  color: var(--fbv-text-muted);
}

.group-detail-pane {
  min-width: 0;
}

@media (max-width: 1024px) {
  .groups-split {
    grid-template-columns: 1fr;
  }
}
</style>

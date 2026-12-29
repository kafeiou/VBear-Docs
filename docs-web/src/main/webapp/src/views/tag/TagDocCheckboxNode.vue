<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import Checkbox from 'primevue/checkbox'
import type { TagItem } from '@/api/tag'
import { getTagDisplayName, tagComparator } from '@/utils/tagTree'

defineOptions({ name: 'TagDocCheckboxNode' })

const props = defineProps<{
  node: TagItem
  tags: TagItem[]
  docWritable: boolean
  selectedTagIds: Record<string, boolean>
  expandedMap: Record<string, boolean>
  searchQuery: string
}>()

const emit = defineEmits<{
  toggleExpand: [tagId: string]
  toggleSelect: [tagId: string, checked: boolean]
}>()

const { t } = useI18n()

const displayNodeName = computed(() =>
  getTagDisplayName(props.node, t('tag.personal_space.name')),
)

function getVisibleChildren(parentId: string): TagItem[] {
  return props.tags
    .filter((t) => !t.hidden && !t.effective_hidden && t.parent === parentId)
    .sort(tagComparator)
}

function nodeOrVisibleDescendantsMatch(tagId: string, q: string): boolean {
  const item = props.tags.find((t) => t.id === tagId)
  if (item && !item.hidden && !item.effective_hidden) {
    const label = getTagDisplayName(item, t('tag.personal_space.name'))
    const hay = `${label} ${item.name || ''} ${item.description || ''}`.toLowerCase()
    if (hay.includes(q)) return true
  }
  return getVisibleChildren(tagId).some((child) => nodeOrVisibleDescendantsMatch(child.id, q))
}

const children = computed(() => getVisibleChildren(props.node.id))

const visibleChildren = computed(() => {
  const q = props.searchQuery.trim().toLowerCase()
  if (!q) return children.value
  return children.value.filter((child) => nodeOrVisibleDescendantsMatch(child.id, q))
})

const isVisible = computed(() => {
  if (props.node.hidden || props.node.effective_hidden) return false
  const q = props.searchQuery.trim().toLowerCase()
  if (!q) return true
  return nodeOrVisibleDescendantsMatch(props.node.id, q)
})

const isExpanded = computed(() => {
  if (props.searchQuery.trim()) return true
  return Boolean(props.expandedMap[props.node.id])
})

const isDisabled = computed(
  () => Boolean(props.node.is_container || !props.docWritable || props.node.writable === false),
)
</script>

<template>
  <li v-if="isVisible" class="chk-li">
    <div class="chk-row">
      <span
        v-if="children.length > 0"
        class="chk-toggle"
        @click.stop="emit('toggleExpand', node.id)"
      >
        <i :class="isExpanded ? 'pi pi-chevron-down' : 'pi pi-chevron-right'" />
      </span>
      <span v-else class="chk-toggle-spacer" />

      <label class="chk-label" :class="{ 'is-disabled': isDisabled }">
        <Checkbox
          v-if="!node.is_container"
          :model-value="Boolean(selectedTagIds[node.id])"
          binary
          :disabled="isDisabled"
          @update:model-value="(val) => emit('toggleSelect', node.id, Boolean(val))"
        />
        <i :class="node.personal_root ? 'pi pi-home' : 'pi pi-tag'" :style="{ color: node.is_container ? '#999999' : (node.color || '#3a87ad') }" />
        <i v-if="!node.is_container && node.writable === false" class="pi pi-lock lock-icon" />
        <span class="chk-name">{{ displayNodeName }}</span>
        <span v-if="node.description" class="chk-desc">— {{ node.description }}</span>
      </label>
    </div>

    <ul v-if="visibleChildren.length > 0 && isExpanded" class="chk-children">
      <TagDocCheckboxNode
        v-for="child in visibleChildren"
        :key="child.id"
        :node="child"
        :tags="tags"
        :doc-writable="docWritable"
        :selected-tag-ids="selectedTagIds"
        :expanded-map="expandedMap"
        :search-query="searchQuery"
        @toggle-expand="(id) => emit('toggleExpand', id)"
        @toggle-select="(id, checked) => emit('toggleSelect', id, checked)"
      />
    </ul>
  </li>
</template>

<style scoped>
.chk-li {
  list-style: none;
}

.chk-row {
  display: flex;
  align-items: center;
  padding: 4px 6px;
  border-radius: 4px;
}

.chk-row:hover {
  background: var(--fbv-surface-alt);
}

.chk-toggle {
  width: 18px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  color: var(--fbv-text-muted);
  font-size: 0.72rem;
  flex-shrink: 0;
}

.chk-toggle-spacer {
  width: 18px;
  flex-shrink: 0;
}

.chk-label {
  display: flex;
  align-items: center;
  gap: 7px;
  flex: 1;
  min-width: 0;
  cursor: pointer;
  font-size: 0.9rem;
}

.chk-label.is-disabled {
  color: var(--fbv-text-muted);
  cursor: not-allowed;
}

.lock-icon {
  font-size: 0.75rem;
  color: var(--fbv-text-muted);
}

.chk-desc {
  font-size: 0.82rem;
  color: var(--fbv-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.chk-children {
  list-style: none;
  padding-left: 20px;
  margin: 0 0 0 8px;
  border-left: 1px dashed var(--fbv-border);
}
</style>

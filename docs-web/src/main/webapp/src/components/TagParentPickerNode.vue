<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { TagItem } from '@/api/tag'
import { getChildrenTags, getTagDisplayName, isDescendantOf, wouldExceedMaxDepth } from '@/utils/tagTree'

defineOptions({ name: 'TagParentPickerNode' })

const props = defineProps<{
  node: TagItem
  tags: TagItem[]
  selectedId: string
  excludeTagId?: string | null
  searchQuery: string
  expandedMap: Record<string, boolean>
}>()

const emit = defineEmits<{
  select: [node: TagItem]
  toggleExpand: [tagId: string]
}>()

const { t } = useI18n()
const personalSpaceLabel = computed(() => t('tag.personal_space.name'))
const displayName = computed(() => getTagDisplayName(props.node, personalSpaceLabel.value))

const children = computed(() => getChildrenTags(props.tags, props.node.id))

const isExcluded = computed(() =>
  Boolean(props.excludeTagId && isDescendantOf(props.tags, props.node.id, props.excludeTagId)),
)

const isDepthBlocked = computed(() =>
  wouldExceedMaxDepth(props.tags, props.node.id, props.excludeTagId || null),
)

function nodeOrDescendantsMatch(tagId: string, q: string): boolean {
  if (props.excludeTagId && isDescendantOf(props.tags, tagId, props.excludeTagId)) {
    return false
  }
  const item = props.tags.find((t) => t.id === tagId)
  if (item) {
    const label = getTagDisplayName(item, personalSpaceLabel.value).toLowerCase()
    if ((item.name || '').toLowerCase().includes(q) || label.includes(q)) {
      return true
    }
  }
  return getChildrenTags(props.tags, tagId).some((child) => nodeOrDescendantsMatch(child.id, q))
}

const isVisible = computed(() => {
  if (isExcluded.value) return false
  const q = props.searchQuery.trim().toLowerCase()
  if (!q) return true
  return nodeOrDescendantsMatch(props.node.id, q)
})

const visibleChildren = computed(() => {
  const q = props.searchQuery.trim().toLowerCase()
  return children.value.filter((child) => {
    if (props.excludeTagId && isDescendantOf(props.tags, child.id, props.excludeTagId)) {
      return false
    }
    if (!q) return true
    return nodeOrDescendantsMatch(child.id, q)
  })
})

const isExpanded = computed(() => {
  if (props.searchQuery.trim()) return true
  return Boolean(props.expandedMap[props.node.id])
})

function onSelect() {
  if (isDepthBlocked.value) return
  emit('select', props.node)
}
</script>

<template>
  <li v-if="isVisible" class="picker-li">
    <div
      class="picker-row"
      :class="{
        'is-active': selectedId === node.id,
        'is-disabled': isDepthBlocked,
      }"
      :title="isDepthBlocked ? t('tag.edit.max_depth_reached') : (node.description || node.name)"
    >
      <span
        v-if="visibleChildren.length > 0"
        class="picker-toggle"
        @click.stop="emit('toggleExpand', node.id)"
      >
        <i :class="isExpanded ? 'pi pi-chevron-down' : 'pi pi-chevron-right'" />
      </span>
      <span v-else class="picker-toggle-spacer" />

      <span class="picker-label" @click="onSelect">
        <i :class="node.personal_root ? 'pi pi-home' : 'pi pi-tag'" :style="{ color: node.is_container ? '#999999' : (node.color || '#3a87ad') }" />
        <span class="picker-name">{{ displayName }}</span>
        <span v-if="isDepthBlocked" class="depth-badge">L5</span>
        <span v-else-if="children.length > 0" class="count-badge">{{ children.length }}</span>
      </span>
    </div>

    <ul v-if="visibleChildren.length > 0 && isExpanded" class="picker-children">
      <TagParentPickerNode
        v-for="child in visibleChildren"
        :key="child.id"
        :node="child"
        :tags="tags"
        :selected-id="selectedId"
        :exclude-tag-id="excludeTagId"
        :search-query="searchQuery"
        :expanded-map="expandedMap"
        @select="(n) => emit('select', n)"
        @toggle-expand="(id) => emit('toggleExpand', id)"
      />
    </ul>
  </li>
</template>

<style scoped>
.picker-li {
  list-style: none;
}

.picker-row {
  display: flex;
  align-items: center;
  padding: 4px 6px;
  border-radius: 4px;
  transition: background-color 0.12s ease;
}

.picker-row:not(.is-disabled):hover {
  background: var(--fbv-surface-alt);
}

.picker-row.is-active {
  background: rgba(37, 99, 235, 0.14);
  font-weight: 600;
}

.picker-row.is-disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.picker-toggle {
  width: 18px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  color: var(--fbv-text-muted);
  font-size: 0.72rem;
  flex-shrink: 0;
}

.picker-toggle-spacer {
  width: 18px;
  flex-shrink: 0;
}

.picker-label {
  display: flex;
  align-items: center;
  gap: 6px;
  flex: 1;
  min-width: 0;
  cursor: pointer;
}

.picker-row.is-disabled .picker-label {
  cursor: not-allowed;
}

.picker-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 0.9rem;
}

.count-badge,
.depth-badge {
  font-size: 0.7rem;
  padding: 1px 6px;
  border-radius: 999px;
  background: var(--fbv-surface-alt);
  border: 1px solid var(--fbv-border);
  color: var(--fbv-text-muted);
  flex-shrink: 0;
}

.depth-badge {
  color: #dc2626;
  border-color: rgba(220, 38, 38, 0.35);
}

.picker-children {
  list-style: none;
  padding-left: 16px;
  margin: 0;
  border-left: 1px dashed var(--fbv-border);
  margin-left: 8px;
}
</style>

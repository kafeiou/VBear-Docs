<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import InputText from 'primevue/inputtext'
import type { TagItem } from '@/api/tag'
import { getChildrenTags, getTagBreadcrumb, getTagDisplayName } from '@/utils/tagTree'
import TagParentPickerNode from './TagParentPickerNode.vue'

const props = defineProps<{
  modelValue: string
  tags: TagItem[]
  excludeTagId?: string | null
  disabled?: boolean
  personalOnly?: boolean
  publicOnly?: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [value: string]
}>()

const { t } = useI18n()
const open = ref(false)
const search = ref('')
const rootRef = ref<HTMLElement | null>(null)
const expandedMap = reactive<Record<string, boolean>>({})

const rootTags = computed(() => {
  const allRoots = getChildrenTags(props.tags, null)
  if (props.personalOnly) {
    return allRoots.filter((tag) => Boolean(tag.personal_root))
  }
  if (props.publicOnly) {
    return allRoots.filter((tag) => !tag.personal_root)
  }
  return allRoots
})

const personalSpaceLabel = computed(() => t('tag.personal_space.name'))

const selectedTag = computed(() =>
  props.modelValue ? props.tags.find((tag) => tag.id === props.modelValue) || null : null,
)

const selectedBreadcrumb = computed(() =>
  props.modelValue ? getTagBreadcrumb(props.tags, props.modelValue, personalSpaceLabel.value) : '',
)

function toggleOpen() {
  if (props.disabled) return
  open.value = !open.value
}

function selectRoot() {
  emit('update:modelValue', '')
  open.value = false
}

function selectNode(node: TagItem) {
  emit('update:modelValue', node.id)
  open.value = false
}

function toggleExpand(tagId: string) {
  expandedMap[tagId] = !expandedMap[tagId]
}

function handleDocumentClick(ev: MouseEvent) {
  if (!open.value) return
  if (rootRef.value && !rootRef.value.contains(ev.target as Node)) {
    open.value = false
  }
}

onMounted(() => {
  document.addEventListener('click', handleDocumentClick)
})

onBeforeUnmount(() => {
  document.removeEventListener('click', handleDocumentClick)
})
</script>

<template>
  <div ref="rootRef" class="tag-parent-picker">
    <button
      type="button"
      class="picker-trigger"
      :disabled="disabled"
      @click="toggleOpen"
    >
      <span class="trigger-content">
        <i class="pi pi-sitemap trigger-icon" />
        <span v-if="!selectedTag" class="trigger-placeholder">
          {{ t('tag.root_tag_option') }}
        </span>
        <span v-else class="trigger-selected">
          <i :class="selectedTag.personal_root ? 'pi pi-home' : 'pi pi-tag'" :style="{ color: selectedTag.color || '#3a87ad' }" />
          <strong>{{ selectedBreadcrumb || getTagDisplayName(selectedTag, personalSpaceLabel) }}</strong>
        </span>
      </span>
      <i class="pi pi-chevron-down trigger-caret" />
    </button>

    <div v-if="open" class="picker-popover">
      <div class="picker-search-wrap">
        <InputText
          v-model="search"
          size="small"
          fluid
          :placeholder="t('tag.tree_filter_placeholder')"
          @click.stop
        />
      </div>

      <template v-if="!personalOnly">
        <div
          class="picker-root-option"
          :class="{ 'is-active': !modelValue }"
          @click="selectRoot"
        >
          <i class="pi pi-arrow-up-left" />
          <em>{{ t('tag.root_tag_option') }}</em>
        </div>

        <hr class="picker-divider" />
      </template>

      <ul class="picker-tree-list">
        <TagParentPickerNode
          v-for="node in rootTags"
          :key="node.id"
          :node="node"
          :tags="tags"
          :selected-id="modelValue"
          :exclude-tag-id="excludeTagId"
          :search-query="search"
          :expanded-map="expandedMap"
          @select="selectNode"
          @toggle-expand="toggleExpand"
        />
      </ul>
    </div>
  </div>
</template>

<style scoped>
.tag-parent-picker {
  position: relative;
  width: 100%;
}

.picker-trigger {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 7px 10px;
  border-radius: 6px;
  border: 1px solid var(--fbv-border);
  background: var(--fbv-surface);
  color: var(--fbv-text);
  font-size: 0.9rem;
  text-align: left;
  cursor: pointer;
}

.picker-trigger:hover:not(:disabled) {
  border-color: var(--p-primary-color, #2563eb);
}

.picker-trigger:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.trigger-content {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  flex: 1;
}

.trigger-icon,
.trigger-caret {
  color: var(--fbv-text-muted);
  font-size: 0.82rem;
  flex-shrink: 0;
}

.trigger-placeholder {
  color: var(--fbv-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.trigger-selected {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.picker-popover {
  position: absolute;
  top: calc(100% + 4px);
  left: 0;
  z-index: 60;
  width: 100%;
  min-width: 280px;
  max-height: 320px;
  overflow-y: auto;
  background: var(--fbv-surface);
  border: 1px solid var(--fbv-border);
  border-radius: 8px;
  padding: 8px;
  box-shadow: 0 10px 28px rgba(15, 23, 42, 0.18);
}

.picker-search-wrap {
  margin-bottom: 6px;
}

.picker-root-option {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 5px 8px;
  border-radius: 4px;
  cursor: pointer;
  font-size: 0.88rem;
  color: var(--fbv-text-muted);
}

.picker-root-option:hover {
  background: var(--fbv-surface-alt);
}

.picker-root-option.is-active {
  background: rgba(37, 99, 235, 0.14);
  color: var(--fbv-text);
  font-weight: 600;
}

.picker-divider {
  border: 0;
  border-top: 1px solid var(--fbv-border);
  margin: 6px 0;
}

.picker-tree-list {
  list-style: none;
  padding: 0;
  margin: 0;
}
</style>

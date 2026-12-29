<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { TagItem, TreeDocumentItem } from '@/api/tag'
import { getChildrenTags, getTagDisplayName } from '@/utils/tagTree'
import { getFileIconClass, getFileIconColor } from '@/utils/format'
import { useDirectoryStore } from '@/stores/directory'

defineOptions({ name: 'TagTreeNode' })

export interface TagDocBucket {
  loading: boolean
  loaded: boolean
  savingOrder?: boolean
  total: number
  documents: TreeDocumentItem[]
}

export interface TagDndState {
  draggingType: 'tag' | 'doc' | null
  draggedTag: TagItem | null
  draggedDoc: TreeDocumentItem | null
  draggedDocSourceTagId: string | null
  overType: 'root' | 'tag' | 'doc' | null
  overId: string | null
  overPosition: 'before' | 'inside' | 'after' | null
}

const props = defineProps<{
  tag: TagItem
  tags: TagItem[]
  canManageTags: boolean
  canDragDocs: boolean
  showTreeDocuments: boolean
  activeTagId: string | null
  activeDocId: string | null
  expandedMap: Record<string, boolean>
  searchVisibleIds: Set<string> | null
  searchExpandIds: Set<string>
  tagDocs: Record<string, TagDocBucket>
  dndState: TagDndState
  getTagHref: (tag: TagItem) => string
  getDocHref: (docId: string) => string
}>()

const emit = defineEmits<{
  toggleExpand: [tagId: string]
  tagClick: [tag: TagItem]
  docClick: [docId: string]
  loadMoreDocs: [tagId: string]
  tagDragStart: [tag: TagItem, ev: DragEvent]
  tagDragOver: [tag: TagItem, ratio: number, ev: DragEvent]
  tagDragLeave: [tag: TagItem, ev: DragEvent]
  tagDrop: [tag: TagItem, ev: DragEvent]
  docDragStart: [doc: TreeDocumentItem, sourceTagId: string, ev: DragEvent]
  docDragOver: [doc: TreeDocumentItem, targetTagId: string, ratio: number, ev: DragEvent]
  docDragLeave: [doc: TreeDocumentItem, targetTagId: string, ev: DragEvent]
  docDrop: [doc: TreeDocumentItem, targetTagId: string, ev: DragEvent]
  dragEnd: []
}>()

const { t } = useI18n()
const directory = useDirectoryStore()

const isVisible = computed(() => {
  if (!props.searchVisibleIds) return true
  return props.searchVisibleIds.has(props.tag.id)
})

const childrenTags = computed(() => getChildrenTags(props.tags, props.tag.id))
const visibleChildren = computed(() => {
  if (!props.searchVisibleIds) return childrenTags.value
  return childrenTags.value.filter((c) => props.searchVisibleIds!.has(c.id))
})

const hasExpandableContent = computed(
  () =>
    childrenTags.value.length > 0
    || (props.showTreeDocuments && (props.tag.direct_document_count ?? 0) > 0),
)

const isExpanded = computed(
  () => props.searchExpandIds.has(props.tag.id) || Boolean(props.expandedMap[props.tag.id]),
)

const displayTagName = computed(() =>
  getTagDisplayName(props.tag, t('tag.personal_space.name')),
)

const isTagDraggable = computed(
  () =>
    !props.tag.is_container
    && !props.tag.personal_root
    && props.tag.writable !== false
    && (props.canManageTags || Boolean(props.tag.is_personal)),
)

const canDragDocsHere = computed(
  () => props.canDragDocs,
)

const isTagActive = computed(
  () => !props.activeDocId && props.activeTagId === props.tag.id,
)

const docBucket = computed(() => props.tagDocs[props.tag.id])

const tagTooltip = computed(() => {
  if (props.tag.is_container) {
    return t('tag.container_tooltip')
  }
  const lines: string[] = []
  if (props.tag.creator) {
    lines.push(t('tag.created_by', { creator: directory.getUserTooltip(props.tag.creator) }))
  }
  if (props.tag.description && props.tag.description.trim()) {
    lines.push(t('tag.description_tooltip', { description: props.tag.description.trim() }))
  }
  return lines.join('\n')
})

function isSingleFileDoc(doc: TreeDocumentItem): boolean {
  return doc.file_count === 1 && Boolean(doc.primary_file_name || doc.primary_file_mimetype)
}

function getDocIconClass(doc: TreeDocumentItem): string {
  if (isSingleFileDoc(doc)) {
    return getFileIconClass(doc.primary_file_mimetype, doc.primary_file_name)
  }
  return 'pi pi-book tag-tree-doc-icon'
}

function getDocIconStyle(doc: TreeDocumentItem): Record<string, string> {
  if (isSingleFileDoc(doc)) {
    return { color: getFileIconColor(doc.primary_file_mimetype, doc.primary_file_name) }
  }
  return {}
}

function getDocTooltip(doc: TreeDocumentItem): string {
  if (!doc.creator) return doc.title
  return `${doc.title}\n${t('tag.created_by', { creator: directory.getUserTooltip(doc.creator) })}`
}

function computeRatio(ev: DragEvent): number {
  const el = ev.currentTarget as HTMLElement | null
  if (!el) return 0.5
  const rect = el.getBoundingClientRect()
  return rect.height > 0 ? (ev.clientY - rect.top) / rect.height : 0.5
}

function onTagRowDragStart(ev: DragEvent) {
  if (!isTagDraggable.value) {
    ev.preventDefault()
    return
  }
  emit('tagDragStart', props.tag, ev)
}

function onTagRowDragOver(ev: DragEvent) {
  emit('tagDragOver', props.tag, computeRatio(ev), ev)
}

function onTagRowDragLeave(ev: DragEvent) {
  const el = ev.currentTarget as HTMLElement | null
  if (el && ev.relatedTarget && el.contains(ev.relatedTarget as Node)) return
  emit('tagDragLeave', props.tag, ev)
}

function onTagRowDrop(ev: DragEvent) {
  emit('tagDrop', props.tag, ev)
}

function onDocRowDragStart(doc: TreeDocumentItem, ev: DragEvent) {
  if (!(canDragDocsHere.value && doc.writable)) {
    ev.preventDefault()
    return
  }
  emit('docDragStart', doc, props.tag.id, ev)
}

function onDocRowDragOver(doc: TreeDocumentItem, ev: DragEvent) {
  emit('docDragOver', doc, props.tag.id, computeRatio(ev), ev)
}

function onDocRowDragLeave(doc: TreeDocumentItem, ev: DragEvent) {
  const el = ev.currentTarget as HTMLElement | null
  if (el && ev.relatedTarget && el.contains(ev.relatedTarget as Node)) return
  emit('docDragLeave', doc, props.tag.id, ev)
}

function onDocRowDrop(doc: TreeDocumentItem, ev: DragEvent) {
  emit('docDrop', doc, props.tag.id, ev)
}
</script>

<template>
  <li v-if="isVisible" class="tag-tree-li" :class="{ 'personal-root-li': tag.personal_root }">
    <div
      class="tag-tree-row"
      :draggable="isTagDraggable"
      :class="{
        'tag-tree-active': isTagActive,
        'tag-personal-root-row': tag.personal_root,
        'tag-dnd-draggable': isTagDraggable,
        'tag-dnd-dragging': dndState.draggingType === 'tag' && dndState.draggedTag?.id === tag.id,
        'tag-dnd-over-before': dndState.overType === 'tag' && dndState.overId === tag.id && dndState.overPosition === 'before',
        'tag-dnd-over-inside': dndState.overType === 'tag' && dndState.overId === tag.id && dndState.overPosition === 'inside',
        'tag-dnd-over-after': dndState.overType === 'tag' && dndState.overId === tag.id && dndState.overPosition === 'after',
      }"
      :data-testid="tag.personal_root ? 'personal-space-root-row' : undefined"
      @dragstart.stop="onTagRowDragStart"
      @dragover="onTagRowDragOver"
      @dragleave="onTagRowDragLeave"
      @drop.prevent.stop="onTagRowDrop"
      @dragend="emit('dragEnd')"
    >
      <span
        v-if="hasExpandableContent"
        class="tag-tree-toggle"
        @click.stop.prevent="emit('toggleExpand', tag.id)"
      >
        <i :class="isExpanded ? 'pi pi-chevron-down' : 'pi pi-chevron-right'" />
      </span>
      <span v-else class="tag-tree-toggle-placeholder" />

      <i
        :class="tag.personal_root ? 'pi pi-home tag-icon personal-root-icon' : 'pi pi-tag tag-icon'"
        :style="{ color: tag.is_container ? '#999999' : (tag.color || '#3a87ad') }"
      />

      <i
        v-if="tag.personal_root"
        class="pi pi-lock meta-flag personal-lock-flag"
        :title="t('tag.personal_space.private_tooltip')"
      />
      <i
        v-if="tag.hidden"
        class="pi pi-eye-slash meta-flag"
        :title="t('tag.hidden_tooltip')"
      />
      <i
        v-else-if="tag.effective_hidden"
        class="pi pi-eye-slash meta-flag meta-flag-faded"
        :title="t('tag.effective_hidden_tooltip')"
      />
      <i
        v-if="tag.inherit_acl === false"
        class="pi pi-lock meta-flag meta-flag-warn"
        :title="t('tag.broken_inheritance')"
      />

      <span
        v-if="tag.is_container"
        class="tag-name-container"
        :title="tagTooltip"
      >
        {{ displayTagName }}
      </span>
      <a
        v-else
        :href="getTagHref(tag)"
        class="tag-name-link"
        :class="{ 'is-active': isTagActive, 'personal-root-name': tag.personal_root }"
        :title="tagTooltip"
        @click.prevent="emit('tagClick', tag)"
      >
        {{ displayTagName }}
      </a>

      <span
        v-if="childrenTags.length > 0"
        class="tag-count-chip"
        :title="t('tag.browse.subtag_count', { count: childrenTags.length })"
      >
        <i class="pi pi-folder" /> {{ childrenTags.length }}
      </span>
      <span
        v-if="showTreeDocuments && (tag.direct_document_count ?? 0) > 0"
        class="tag-count-chip"
        :title="t('tag.admin_doc.direct_doc_count', { count: tag.direct_document_count })"
      >
        <i class="pi pi-file" /> {{ tag.direct_document_count }}
      </span>
    </div>

    <ul v-if="hasExpandableContent && isExpanded" class="tag-tree-children">
      <TagTreeNode
        v-for="child in visibleChildren"
        :key="child.id"
        :tag="child"
        :tags="tags"
        :can-manage-tags="canManageTags"
        :can-drag-docs="canDragDocs"
        :show-tree-documents="showTreeDocuments"
        :active-tag-id="activeTagId"
        :active-doc-id="activeDocId"
        :expanded-map="expandedMap"
        :search-visible-ids="searchVisibleIds"
        :search-expand-ids="searchExpandIds"
        :tag-docs="tagDocs"
        :dnd-state="dndState"
        :get-tag-href="getTagHref"
        :get-doc-href="getDocHref"
        @toggle-expand="(id) => emit('toggleExpand', id)"
        @tag-click="(tg) => emit('tagClick', tg)"
        @doc-click="(id) => emit('docClick', id)"
        @load-more-docs="(id) => emit('loadMoreDocs', id)"
        @tag-drag-start="(tg, ev) => emit('tagDragStart', tg, ev)"
        @tag-drag-over="(tg, ratio, ev) => emit('tagDragOver', tg, ratio, ev)"
        @tag-drag-leave="(tg, ev) => emit('tagDragLeave', tg, ev)"
        @tag-drop="(tg, ev) => emit('tagDrop', tg, ev)"
        @doc-drag-start="(d, st, ev) => emit('docDragStart', d, st, ev)"
        @doc-drag-over="(d, tt, r, ev) => emit('docDragOver', d, tt, r, ev)"
        @doc-drag-leave="(d, tt, ev) => emit('docDragLeave', d, tt, ev)"
        @doc-drop="(d, tt, ev) => emit('docDrop', d, tt, ev)"
        @drag-end="emit('dragEnd')"
      />

      <li
        v-if="showTreeDocuments && docBucket?.loading && docBucket.documents.length === 0"
        class="tag-tree-loading"
      >
        <i class="pi pi-spin pi-spinner" />
      </li>

      <template v-if="showTreeDocuments && docBucket">
        <li
          v-for="doc in docBucket.documents"
          :key="doc.id"
          class="tag-tree-li"
        >
          <div
            class="tag-tree-row tag-doc-row"
            :draggable="canDragDocsHere && doc.writable"
            :class="{
              'tag-tree-active': activeDocId === doc.id,
              'tag-dnd-draggable': canDragDocsHere && doc.writable,
              'tag-dnd-dragging': dndState.draggingType === 'doc' && dndState.draggedDoc?.id === doc.id && dndState.draggedDocSourceTagId === tag.id,
              'tag-dnd-over-before': dndState.overType === 'doc' && dndState.overId === `${tag.id}:${doc.id}` && dndState.overPosition === 'before',
              'tag-dnd-over-after': dndState.overType === 'doc' && dndState.overId === `${tag.id}:${doc.id}` && dndState.overPosition === 'after',
            }"
            @dragstart.stop="onDocRowDragStart(doc, $event)"
            @dragover="onDocRowDragOver(doc, $event)"
            @dragleave="onDocRowDragLeave(doc, $event)"
            @drop.prevent.stop="onDocRowDrop(doc, $event)"
            @dragend="emit('dragEnd')"
          >
            <span class="tag-tree-toggle-placeholder" />
            <i
              class="doc-item-icon"
              :class="getDocIconClass(doc)"
              :style="getDocIconStyle(doc)"
            />
            <a
              :href="getDocHref(doc.id)"
              class="doc-item-link"
              :class="{ 'is-active': activeDocId === doc.id }"
              :title="getDocTooltip(doc)"
              @click.prevent="emit('docClick', doc.id)"
            >
              {{ doc.title }} ({{ doc.file_count || 0 }})
            </a>
          </div>
        </li>

        <li
          v-if="docBucket.documents.length < docBucket.total"
          class="tag-tree-load-more"
        >
          <span class="tag-tree-toggle-placeholder" />
          <button
            type="button"
            class="load-more-btn"
            :disabled="docBucket.loading"
            @click="emit('loadMoreDocs', tag.id)"
          >
            <i class="pi pi-ellipsis-h" />
            {{ t('tag.admin_doc.load_more') }} ({{ docBucket.documents.length }}/{{ docBucket.total }})
          </button>
        </li>
      </template>
    </ul>
  </li>
</template>

<style scoped>
.tag-tree-li {
  list-style: none;
  margin: 3px 0;
}

.personal-root-li {
  padding-bottom: 6px;
  margin-bottom: 8px;
  border-bottom: 1px solid var(--fbv-border);
}

.tag-personal-root-row {
  background: color-mix(in srgb, #0f766e 8%, transparent);
}

.personal-root-name {
  font-weight: 600;
}

.personal-lock-flag {
  color: #0f766e;
}

.tag-tree-row {
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 4px 6px;
  border-radius: 5px;
  font-size: 0.92rem;
  min-width: 0;
  transition: background-color 0.12s ease;
}

.tag-tree-row:hover {
  background: var(--fbv-surface-alt);
}

.tag-tree-row.tag-tree-active {
  background: rgba(14, 165, 233, 0.14);
}

.tag-tree-toggle {
  width: 18px;
  height: 18px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  color: var(--fbv-text-muted);
  font-size: 0.72rem;
  flex-shrink: 0;
  user-select: none;
}

.tag-tree-toggle:hover {
  color: var(--p-primary-color, #2563eb);
}

.tag-tree-toggle-placeholder {
  width: 18px;
  flex-shrink: 0;
}

.tag-icon {
  font-size: 0.88rem;
  flex-shrink: 0;
}

.meta-flag {
  font-size: 0.72rem;
  color: var(--fbv-text-muted);
  flex-shrink: 0;
}

.meta-flag-faded {
  opacity: 0.55;
}

.meta-flag-warn {
  color: #d97706;
}

.tag-name-container {
  color: var(--fbv-text-muted);
  cursor: not-allowed;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tag-name-link {
  color: var(--fbv-text);
  text-decoration: none;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tag-name-link:hover {
  color: var(--p-primary-color, #2563eb);
  text-decoration: underline;
}

.tag-name-link.is-active,
.doc-item-link.is-active {
  color: var(--p-primary-color, #0284c7);
  font-weight: 700;
}

.tag-count-chip {
  font-size: 0.76rem;
  color: var(--fbv-text-muted);
  display: inline-flex;
  align-items: center;
  gap: 2px;
  margin-left: 5px;
  flex-shrink: 0;
}

.tag-count-chip i {
  font-size: 0.72rem;
}

.tag-tree-children {
  list-style: none;
  margin: 2px 0 2px 9px;
  padding-left: 12px;
  border-left: 1px dashed var(--fbv-border);
}

.tag-tree-loading {
  list-style: none;
  padding: 4px 24px;
  color: var(--fbv-text-muted);
  font-size: 0.85rem;
}

.doc-item-icon {
  font-size: 0.88rem;
  flex-shrink: 0;
}

.doc-item-link {
  color: var(--fbv-text);
  text-decoration: none;
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 0.88rem;
}

.doc-item-link:hover {
  color: var(--p-primary-color, #2563eb);
  text-decoration: underline;
}

.tag-tree-load-more {
  list-style: none;
  display: flex;
  align-items: center;
  padding: 2px 6px;
}

.load-more-btn {
  background: none;
  border: 0;
  padding: 2px 4px;
  color: var(--p-primary-color, #2563eb);
  font-size: 0.8rem;
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.load-more-btn:hover:not(:disabled) {
  text-decoration: underline;
}

.load-more-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}
</style>

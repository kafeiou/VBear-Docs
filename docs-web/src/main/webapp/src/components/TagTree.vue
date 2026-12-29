<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import InputText from 'primevue/inputtext'
import Button from 'primevue/button'
import type { TagItem, TreeDocumentItem } from '@/api/tag'
import {
  computeTagSearchFilter,
  getChildrenTags,
  hasChildTags,
  isCrossPersonalBoundaryMove,
  isDescendantOf,
  wouldExceedMaxDepth,
} from '@/utils/tagTree'
import { getFileIconClass, getFileIconColor } from '@/utils/format'
import { useDirectoryStore } from '@/stores/directory'
import TagTreeNode, { type TagDndState, type TagDocBucket } from './TagTreeNode.vue'

const props = defineProps<{
  tags: TagItem[]
  canManageTags: boolean
  isGuest: boolean
  showTreeDocuments: boolean
  focusRootId: string | null
  activeTagId: string | null
  activeDocId: string | null
  expandedMap: Record<string, boolean>
  tagDocs: Record<string, TagDocBucket>
  untaggedExpanded: boolean
  untaggedDocs: {
    loading: boolean
    loaded: boolean
    total: number | null
    documents: TreeDocumentItem[]
  }
  getTagHref: (tag: TagItem) => string
  getDocHref: (docId: string) => string
}>()

const emit = defineEmits<{
  toggleExpand: [tagId: string]
  ensureTagExpanded: [tagId: string]
  tagClick: [tag: TagItem]
  docClick: [docId: string]
  loadMoreDocs: [tagId: string]
  toggleUntagged: []
  loadMoreUntagged: []
  dropTagOnRoot: [draggedTag: TagItem]
  dropTagOnTag: [draggedTag: TagItem, targetTag: TagItem, position: 'before' | 'inside' | 'after']
  dropDocOnTag: [draggedDoc: TreeDocumentItem, sourceTagId: string | null, targetTag: TagItem]
  dropDocOnDoc: [
    draggedDoc: TreeDocumentItem,
    targetDoc: TreeDocumentItem,
    targetTagId: string,
    position: 'before' | 'after',
  ]
  depthLimitBlocked: []
  boundaryBlocked: []
}>()

const { t } = useI18n()
const directory = useDirectoryStore()

const searchQuery = ref('')

const searchResult = computed(() =>
  computeTagSearchFilter(props.tags, searchQuery.value, t('tag.personal_space.name')),
)

const rootTags = computed(() => {
  if (props.focusRootId) {
    const focusTag = props.tags.find((item) => item.id === props.focusRootId)
    if (focusTag) return [focusTag]
  }
  return getChildrenTags(props.tags, null)
})

const visibleRootTags = computed(() => {
  if (!searchResult.value.visibleIds) return rootTags.value
  return rootTags.value.filter((item) => searchResult.value.visibleIds!.has(item.id))
})

const canDragAnyDoc = computed(
  () => !props.isGuest && props.tags.some((item) => !item.is_container && item.writable !== false),
)

const dndState = reactive<TagDndState>({
  draggingType: null,
  draggedTag: null,
  draggedDoc: null,
  draggedDocSourceTagId: null,
  overType: null,
  overId: null,
  overPosition: null,
})

let hoverExpandTimer: ReturnType<typeof setTimeout> | null = null
let hoverExpandTagId: string | null = null

function cancelHoverExpand() {
  if (hoverExpandTimer) {
    clearTimeout(hoverExpandTimer)
    hoverExpandTimer = null
  }
  hoverExpandTagId = null
}

function scheduleHoverExpand(tagId: string) {
  if (!tagId || props.expandedMap[tagId]) {
    cancelHoverExpand()
    return
  }
  if (hoverExpandTagId === tagId) return
  cancelHoverExpand()
  hoverExpandTagId = tagId
  hoverExpandTimer = setTimeout(() => {
    const target = props.tags.find((item) => item.id === tagId)
    if (
      target
      && (hasChildTags(props.tags, tagId)
        || (props.showTreeDocuments && (target.direct_document_count ?? 0) > 0))
    ) {
      emit('ensureTagExpanded', tagId)
    }
    hoverExpandTimer = null
    hoverExpandTagId = null
  }, 600)
}

function clearDndOver() {
  cancelHoverExpand()
  dndState.overType = null
  dndState.overId = null
  dndState.overPosition = null
}

function clearDndState() {
  cancelHoverExpand()
  dndState.draggingType = null
  dndState.draggedTag = null
  dndState.draggedDoc = null
  dndState.draggedDocSourceTagId = null
  dndState.overType = null
  dndState.overId = null
  dndState.overPosition = null
}

onBeforeUnmount(() => {
  cancelHoverExpand()
})

function onTagDragStart(tag: TagItem, ev: DragEvent) {
  const canDragThis = props.canManageTags || (Boolean(tag.is_personal) && !tag.personal_root)
  if (!canDragThis || tag.is_container || tag.personal_root || tag.writable === false) {
    ev.preventDefault()
    return
  }
  clearDndState()
  dndState.draggingType = 'tag'
  dndState.draggedTag = tag
  if (ev.dataTransfer) {
    ev.dataTransfer.effectAllowed = 'move'
    try {
      ev.dataTransfer.setData('text/plain', `tag:${tag.id}`)
    } catch {
      // ignore
    }
  }
}

function onDocDragStart(doc: TreeDocumentItem, sourceTagId: string, ev: DragEvent) {
  if (!canDragAnyDoc.value || !doc.writable) {
    ev.preventDefault()
    return
  }
  clearDndState()
  dndState.draggingType = 'doc'
  dndState.draggedDoc = doc
  dndState.draggedDocSourceTagId = sourceTagId || null
  if (ev.dataTransfer) {
    ev.dataTransfer.effectAllowed = 'move'
    try {
      ev.dataTransfer.setData('text/plain', `doc:${doc.id}`)
    } catch {
      // ignore
    }
  }
}

function canDropOnTag(targetTag: TagItem, position: 'before' | 'inside' | 'after'): boolean {
  if (!targetTag || targetTag.is_container) return false
  if (dndState.draggingType === 'tag') {
    const dragged = dndState.draggedTag
    if (!dragged || dragged.id === targetTag.id) return false
    if (dragged.personal_root) return false
    if (isDescendantOf(props.tags, targetTag.id, dragged.id)) return false
    if (targetTag.personal_root && position !== 'inside') return false
    const nextParentId = position === 'inside' ? targetTag.id : (targetTag.parent || null)
    if (isCrossPersonalBoundaryMove(props.tags, dragged.id, nextParentId)) return false
    if (wouldExceedMaxDepth(props.tags, nextParentId, dragged.id)) return false
    return true
  }
  if (dndState.draggingType === 'doc') {
    if (position !== 'inside') return false
    if (targetTag.writable === false) return false
    return targetTag.id !== dndState.draggedDocSourceTagId
  }
  return false
}

function onRootDragOver(ev: DragEvent) {
  if (dndState.draggingType !== 'tag') return
  cancelHoverExpand()
  dndState.overType = 'root'
  dndState.overId = '__ROOT__'
  dndState.overPosition = 'inside'
  ev.preventDefault()
  if (ev.dataTransfer) ev.dataTransfer.dropEffect = 'move'
}

function onRootDragLeave(ev: DragEvent) {
  const el = ev.currentTarget as HTMLElement | null
  if (el && ev.relatedTarget && el.contains(ev.relatedTarget as Node)) return
  if (dndState.overType === 'root') clearDndOver()
}

function onRootDrop() {
  const dragged = dndState.draggedTag
  clearDndState()
  if (dragged && dragged.parent) {
    emit('dropTagOnRoot', dragged)
  }
}

function onTagDragOver(targetTag: TagItem, ratio: number, ev: DragEvent) {
  if (!targetTag || targetTag.is_container) return
  if (dndState.draggingType === 'tag') {
    const pos: 'before' | 'inside' | 'after' = ratio < 0.25 ? 'before' : ratio > 0.75 ? 'after' : 'inside'
    if (!canDropOnTag(targetTag, pos)) return
    dndState.overType = 'tag'
    dndState.overId = targetTag.id
    dndState.overPosition = pos
    if (pos === 'inside') {
      scheduleHoverExpand(targetTag.id)
    } else {
      cancelHoverExpand()
    }
    ev.preventDefault()
    ev.stopPropagation()
    if (ev.dataTransfer) ev.dataTransfer.dropEffect = 'move'
    return
  }
  if (dndState.draggingType === 'doc') {
    scheduleHoverExpand(targetTag.id)
    if (!canDropOnTag(targetTag, 'inside')) return
    dndState.overType = 'tag'
    dndState.overId = targetTag.id
    dndState.overPosition = 'inside'
    ev.preventDefault()
    ev.stopPropagation()
    if (ev.dataTransfer) ev.dataTransfer.dropEffect = 'move'
  }
}

function onTagDragLeave(targetTag: TagItem) {
  if (dndState.overType === 'tag' && dndState.overId === targetTag.id) {
    clearDndOver()
  }
}

function onTagDrop(targetTag: TagItem) {
  const type = dndState.draggingType
  const draggedTag = dndState.draggedTag
  const draggedDoc = dndState.draggedDoc
  const sourceTagId = dndState.draggedDocSourceTagId
  const pos = dndState.overPosition || 'inside'
  clearDndState()

  if (!targetTag || targetTag.is_container) return
  if (type === 'tag' && draggedTag) {
    if (draggedTag.id === targetTag.id || isDescendantOf(props.tags, targetTag.id, draggedTag.id)) {
      return
    }
    const nextParentId = pos === 'inside' ? targetTag.id : (targetTag.parent || null)
    if (isCrossPersonalBoundaryMove(props.tags, draggedTag.id, nextParentId)) {
      emit('boundaryBlocked')
      return
    }
    if (wouldExceedMaxDepth(props.tags, nextParentId, draggedTag.id)) {
      emit('depthLimitBlocked')
      return
    }
    emit('dropTagOnTag', draggedTag, targetTag, pos)
  } else if (type === 'doc' && draggedDoc) {
    if (targetTag.id === sourceTagId) return
    if (targetTag.writable === false) return
    emit('dropDocOnTag', draggedDoc, sourceTagId, targetTag)
  }
}

function canDropOnDoc(targetDoc: TreeDocumentItem, targetTagId: string): boolean {
  if (dndState.draggingType !== 'doc' || !targetDoc || !targetTagId) return false
  const dragged = dndState.draggedDoc
  if (!dragged || dragged.id === targetDoc.id) return false
  const parentTag = props.tags.find((item) => item.id === targetTagId)
  if (parentTag && parentTag.writable === false) return false
  return dndState.draggedDocSourceTagId === targetTagId
}

function onDocDragOver(targetDoc: TreeDocumentItem, targetTagId: string, ratio: number, ev: DragEvent) {
  if (!canDropOnDoc(targetDoc, targetTagId)) return
  cancelHoverExpand()
  dndState.overType = 'doc'
  dndState.overId = `${targetTagId}:${targetDoc.id}`
  dndState.overPosition = ratio < 0.5 ? 'before' : 'after'
  ev.preventDefault()
  ev.stopPropagation()
  if (ev.dataTransfer) ev.dataTransfer.dropEffect = 'move'
}

function onDocDragLeave(targetDoc: TreeDocumentItem, targetTagId: string) {
  if (dndState.overType === 'doc' && dndState.overId === `${targetTagId}:${targetDoc.id}`) {
    clearDndOver()
  }
}

function onDocDrop(targetDoc: TreeDocumentItem, targetTagId: string) {
  const draggedDoc = dndState.draggedDoc
  const sourceTagId = dndState.draggedDocSourceTagId
  const pos = dndState.overPosition === 'before' ? 'before' : 'after'
  clearDndState()
  if (!draggedDoc || !targetDoc || !targetTagId || sourceTagId !== targetTagId || draggedDoc.id === targetDoc.id) {
    return
  }
  emit('dropDocOnDoc', draggedDoc, targetDoc, targetTagId, pos)
}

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
</script>

<template>
  <div class="tag-tree-wrapper">
    <!-- Root Dropzone shown only while dragging a shared/public tag -->
    <div
      v-if="canManageTags && dndState.draggingType === 'tag' && !dndState.draggedTag?.is_personal"
      class="tag-dnd-root-dropzone"
      :class="{ 'tag-dnd-root-over': dndState.overType === 'root' }"
      @dragover="onRootDragOver"
      @dragleave="onRootDragLeave"
      @drop.prevent.stop="onRootDrop"
    >
      <i class="pi pi-arrow-up-left" />
      <span>{{ t('tag.dnd.drop_to_root') }}</span>
    </div>

    <!-- Keyword search input -->
    <div v-if="tags.length > 0" class="tree-search-bar">
      <div class="tree-search-input-wrap">
        <i class="pi pi-search search-prefix" />
        <InputText
          v-model="searchQuery"
          size="small"
          fluid
          class="tree-search-input"
          :placeholder="t('tag.tree_filter_placeholder')"
        />
        <Button
          v-if="searchQuery"
          type="button"
          icon="pi pi-times"
          size="small"
          text
          severity="secondary"
          class="search-clear-btn"
          :title="t('document.search_clear')"
          @click="searchQuery = ''"
        />
      </div>
    </div>

    <p v-if="tags.length > 0 && !searchResult.hasResults" class="no-match-msg">
      {{ t('tag.no_matching_tags') }}
    </p>

    <!-- 68vh scrollable tag tree -->
    <div class="tag-tree-scroll">
      <ul class="tag-tree-list">
        <TagTreeNode
          v-for="tag in visibleRootTags"
          :key="tag.id"
          :tag="tag"
          :tags="tags"
          :can-manage-tags="canManageTags"
          :can-drag-docs="canDragAnyDoc"
          :show-tree-documents="showTreeDocuments"
          :active-tag-id="activeTagId"
          :active-doc-id="activeDocId"
          :expanded-map="expandedMap"
          :search-visible-ids="searchResult.visibleIds"
          :search-expand-ids="searchResult.expandIds"
          :tag-docs="tagDocs"
          :dnd-state="dndState"
          :get-tag-href="getTagHref"
          :get-doc-href="getDocHref"
          @toggle-expand="(id) => emit('toggleExpand', id)"
          @tag-click="(tg) => emit('tagClick', tg)"
          @doc-click="(id) => emit('docClick', id)"
          @load-more-docs="(id) => emit('loadMoreDocs', id)"
          @tag-drag-start="onTagDragStart"
          @tag-drag-over="onTagDragOver"
          @tag-drag-leave="onTagDragLeave"
          @tag-drop="onTagDrop"
          @doc-drag-start="onDocDragStart"
          @doc-drag-over="onDocDragOver"
          @doc-drag-leave="onDocDragLeave"
          @doc-drop="onDocDrop"
          @drag-end="clearDndState"
        />

        <!-- Virtual folder for untagged documents -->
        <li
          v-if="showTreeDocuments && !focusRootId && !isGuest"
          class="untagged-section"
        >
          <div class="untagged-row" @click="emit('toggleUntagged')">
            <span class="untagged-toggle">
              <i :class="untaggedExpanded ? 'pi pi-chevron-down' : 'pi pi-chevron-right'" />
            </span>
            <i class="pi pi-folder-open untagged-icon" />
            <span class="untagged-label">{{ t('tag.admin_doc.untagged_folder') }}</span>
            <span v-if="untaggedDocs.total !== null" class="untagged-count">
              ({{ untaggedDocs.total }})
            </span>
          </div>

          <ul v-if="untaggedExpanded" class="untagged-children">
            <li
              v-if="untaggedDocs.loading && untaggedDocs.documents.length === 0"
              class="untagged-empty"
            >
              <i class="pi pi-spin pi-spinner" />
            </li>
            <li
              v-else-if="!untaggedDocs.loading && untaggedDocs.loaded && untaggedDocs.documents.length === 0"
              class="untagged-empty"
            >
              <em>{{ t('tag.admin_doc.no_untagged') }}</em>
            </li>
            <li
              v-for="doc in untaggedDocs.documents"
              :key="doc.id"
              class="untagged-doc-li"
            >
              <div
                class="untagged-doc-row"
                :draggable="canDragAnyDoc && doc.writable"
                :class="{
                  'is-active': activeDocId === doc.id,
                  'tag-dnd-draggable': canDragAnyDoc && doc.writable,
                  'tag-dnd-dragging': dndState.draggingType === 'doc' && dndState.draggedDoc?.id === doc.id && !dndState.draggedDocSourceTagId,
                }"
                @dragstart.stop="onDocDragStart(doc, '', $event)"
                @dragend="clearDndState"
              >
                <span class="untagged-spacer" />
                <i
                  class="doc-icon"
                  :class="getDocIconClass(doc)"
                  :style="getDocIconStyle(doc)"
                />
                <a
                  :href="getDocHref(doc.id)"
                  class="doc-link"
                  :class="{ 'is-active': activeDocId === doc.id }"
                  :title="getDocTooltip(doc)"
                  @click.prevent="emit('docClick', doc.id)"
                >
                  {{ doc.title }} ({{ doc.file_count || 0 }})
                </a>
              </div>
            </li>
            <li
              v-if="untaggedDocs.total !== null && untaggedDocs.documents.length < untaggedDocs.total"
              class="untagged-load-more"
            >
              <button
                type="button"
                class="load-more-btn"
                :disabled="untaggedDocs.loading"
                @click="emit('loadMoreUntagged')"
              >
                <i class="pi pi-ellipsis-h" />
                {{ t('tag.admin_doc.load_more') }} ({{ untaggedDocs.documents.length }}/{{ untaggedDocs.total }})
              </button>
            </li>
          </ul>
        </li>
      </ul>
    </div>
  </div>
</template>

<style scoped>
.tag-tree-wrapper {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.tag-dnd-root-dropzone {
  padding: 7px 10px;
  border: 2px dashed var(--fbv-border);
  border-radius: 6px;
  text-align: center;
  font-size: 0.82rem;
  color: var(--fbv-text-muted);
  background: var(--fbv-surface-alt);
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  transition: all 0.15s ease;
}

.tag-dnd-root-dropzone.tag-dnd-root-over {
  border-color: #2563eb;
  color: #2563eb;
  background: rgba(37, 99, 235, 0.12);
}

.tree-search-input-wrap {
  position: relative;
  display: flex;
  align-items: center;
}

.search-prefix {
  position: absolute;
  left: 10px;
  color: var(--fbv-text-muted);
  font-size: 0.82rem;
  pointer-events: none;
  z-index: 1;
}

.tree-search-input :deep(.p-inputtext),
:deep(.tree-search-input) {
  padding-left: 30px;
  padding-right: 30px;
}

.search-clear-btn {
  position: absolute;
  right: 2px;
  width: 26px;
  height: 26px;
  padding: 0;
}

.no-match-msg {
  text-align: center;
  color: var(--fbv-text-muted);
  font-size: 0.86rem;
  background: var(--fbv-surface-alt);
  border-radius: 6px;
  padding: 10px;
  margin: 0;
}

.tag-tree-scroll {
  max-height: 68vh;
  overflow-y: auto;
  padding-right: 2px;
}

.tag-tree-list {
  list-style: none;
  margin: 0;
  padding: 0;
}

.untagged-section {
  list-style: none;
  margin-top: 10px;
  padding-top: 8px;
  border-top: 1px solid var(--fbv-border);
}

.untagged-row {
  display: flex;
  align-items: center;
  gap: 5px;
  padding: 4px 6px;
  border-radius: 5px;
  cursor: pointer;
  color: var(--fbv-text-muted);
  font-size: 0.9rem;
}

.untagged-row:hover {
  background: var(--fbv-surface-alt);
}

.untagged-toggle {
  width: 18px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 0.72rem;
}

.untagged-icon {
  font-size: 0.88rem;
}

.untagged-count {
  font-size: 0.8rem;
}

.untagged-children {
  list-style: none;
  margin: 2px 0 0 9px;
  padding-left: 12px;
  border-left: 1px dashed var(--fbv-border);
}

.untagged-empty {
  padding: 4px 8px;
  color: var(--fbv-text-muted);
  font-size: 0.84rem;
}

.untagged-doc-li {
  list-style: none;
  margin: 2px 0;
}

.untagged-doc-row {
  display: flex;
  align-items: center;
  gap: 5px;
  padding: 4px 6px;
  border-radius: 5px;
  font-size: 0.88rem;
}

.untagged-doc-row:hover {
  background: var(--fbv-surface-alt);
}

.untagged-doc-row.is-active {
  background: rgba(14, 165, 233, 0.14);
}

.untagged-spacer {
  width: 12px;
  flex-shrink: 0;
}

.doc-icon {
  font-size: 0.86rem;
  flex-shrink: 0;
}

.doc-link {
  color: var(--fbv-text);
  text-decoration: none;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  flex: 1;
  min-width: 0;
}

.doc-link:hover {
  color: var(--p-primary-color, #2563eb);
  text-decoration: underline;
}

.doc-link.is-active {
  color: var(--p-primary-color, #0284c7);
  font-weight: 700;
}

.untagged-load-more {
  list-style: none;
  padding: 3px 16px;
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
</style>

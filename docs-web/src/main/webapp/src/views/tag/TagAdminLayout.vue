<script setup lang="ts">
import { computed, onMounted, provide, reactive, ref, watch } from 'vue'
import { RouterView, useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { useToast } from 'primevue/usetoast'
import { useConfirm } from 'primevue/useconfirm'
import Button from 'primevue/button'
import InputText from 'primevue/inputtext'
import Checkbox from 'primevue/checkbox'
import Dialog from 'primevue/dialog'
import Menu from 'primevue/menu'
import {
  createTag,
  ensurePersonalTagSpace,
  listTagDirectDocuments,
  listTags,
  listUntaggedDocuments,
  reorderTagDocuments,
  reorderTags,
  updateTag,
  type TagItem,
  type TreeDocumentItem,
} from '@/api/tag'
import { getDocument, importEmlDocument, updateDocument } from '@/api/document'
import { extractApiError } from '@/api/client'
import {
  buildTagMap,
  findPersonalRoot,
  getAncestorIds,
  getChildrenTags,
  getSubtreeTagIds,
  getTagBreadcrumb,
  hasChildTags,
  isDescendantOf,
  isPersonalTagItem,
  validateTagName,
  wouldExceedMaxDepth,
} from '@/utils/tagTree'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import { useDirectoryStore } from '@/stores/directory'
import { TAG_ADMIN_CONTEXT_KEY } from '@/composables/useTagAdminContext'
import TagTree from '@/components/TagTree.vue'
import type { TagDocBucket } from '@/components/TagTreeNode.vue'
import TagParentPicker from '@/components/TagParentPicker.vue'
import TagExportDialog from '@/components/TagExportDialog.vue'
import TagColorPicker from '@/components/TagColorPicker.vue'

const TREE_DOCS_PAGE_SIZE = 20

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const toast = useToast()
const confirm = useConfirm()
const appStore = useAppStore()
const authStore = useAuthStore()
const directory = useDirectoryStore()

const tags = ref<TagItem[]>([])
const loadingTags = ref(false)
const showTreeDocuments = ref(true)
const expandedMap = reactive<Record<string, boolean>>({})
const tagDocs = reactive<Record<string, TagDocBucket>>({})
const untaggedExpanded = ref(false)
const untaggedDocs = reactive({
  loading: false,
  loaded: false,
  total: null as number | null,
  documents: [] as TreeDocumentItem[],
})

// Add Tag inline form
const addTagFormOpen = ref(false)
const creatingTag = ref(false)
const addTagDirty = ref(false)
const newTagForm = reactive({
  name: '',
  color: '#3a87ad',
  description: '',
  parent: '',
  hidden: false,
})

// EML import hidden file input + menu
const emlMenuRef = ref<InstanceType<typeof Menu> | null>(null)
const emlInputRef = ref<HTMLInputElement | null>(null)
const importingEml = ref(false)

// Export dialog
const exportDialogOpen = ref(false)

// Doc DnD 3-choice dialog
const docDropDialog = reactive({
  visible: false,
  draggedDoc: null as TreeDocumentItem | null,
  sourceTagId: null as string | null,
  targetTag: null as TagItem | null,
  copyOnly: false,
  message: '',
  saving: false,
})

const isGuest = computed(() => authStore.user?.username === 'guest')
const canManageTags = computed(() => authStore.canManageTags)
const personalTagSpaceEnabled = computed(() => appStore.info?.personal_tag_space_enabled !== false)
const personalRootTag = computed(() => findPersonalRoot(tags.value))
const canCreateAnyTag = computed(
  () => !isGuest.value && (canManageTags.value || (personalTagSpaceEnabled.value && Boolean(personalRootTag.value))),
)
const isAddingPersonalTag = computed(
  () => !canManageTags.value || isPersonalTagItem(tags.value, newTagForm.parent),
)

const activeTagId = computed(() => {
  if (route.name === 'tagadmin-edit' && typeof route.params.id === 'string') {
    const id = route.params.id
    if (id === '__proto__' || id === 'constructor' || id === 'prototype') return null
    return id
  }
  return null
})

const activeDocId = computed(() => {
  const name = String(route.name || '')
  if (name.startsWith('tagadmin-doc') && name !== 'tagadmin-doc-add' && typeof route.params.id === 'string') {
    return route.params.id
  }
  return null
})

const focusRootId = computed(() => {
  const raw = route.query.focus
  const val = Array.isArray(raw) ? raw[0] : raw
  if (!val) return null
  if (val === '1' || val === 'true') return activeTagId.value
  const id = String(val)
  if (id === '__proto__' || id === 'constructor' || id === 'prototype') return null
  return id
})

const isFocusMode = computed(() => Boolean(focusRootId.value))

const newTagNameError = computed(() => validateTagName(newTagForm.name))

const newTagValid = computed(
  () =>
    newTagNameError.value === null
    && (newTagForm.description || '').length <= 200
    && (canManageTags.value || Boolean(newTagForm.parent && isPersonalTagItem(tags.value, newTagForm.parent)))
    && !wouldExceedMaxDepth(tags.value, newTagForm.parent || null, null),
)

const emlMenuItems = computed(() => [
  {
    label: t('document.import_eml'),
    icon: 'pi pi-envelope',
    command: () => {
      emlInputRef.value?.click()
    },
  },
])

const expandTargetTagId = computed(() => activeTagId.value || focusRootId.value)

const expandTargetTag = computed(() =>
  expandTargetTagId.value
    ? tags.value.find((item) => item.id === expandTargetTagId.value) || null
    : null,
)

const expandableSubtreeIds = computed(() => {
  const rootId = expandTargetTagId.value
  if (!rootId) return []
  const byId = buildTagMap(tags.value)
  return getSubtreeTagIds(tags.value, rootId).filter((id) => {
    const item = byId.get(id)
    if (!item) return false
    return (
      hasChildTags(tags.value, id)
      || (showTreeDocuments.value && (item.direct_document_count ?? 0) > 0)
    )
  })
})

const canToggleSelectedTagBranch = computed(() => expandableSubtreeIds.value.length > 0)

const isSelectedTagBranchExpanded = computed(() => {
  const ids = expandableSubtreeIds.value
  if (ids.length === 0) return false
  return ids.every((id) => Boolean(expandedMap[id]))
})

function expandAncestors(tagId: string) {
  for (const ancId of getAncestorIds(tags.value, tagId)) {
    expandedMap[ancId] = true
  }
}

async function loadTags() {
  loadingTags.value = true
  try {
    let fetched = await listTags(canManageTags.value)
    if (!isGuest.value && personalTagSpaceEnabled.value && !findPersonalRoot(fetched)) {
      try {
        const ensured = await ensurePersonalTagSpace()
        if (ensured?.tag_id) {
          fetched = await listTags(canManageTags.value)
        }
      } catch {
        // Ignore gracefully if server is in read-only backup mode or feature disabled
      }
    }
    tags.value = fetched
    if (!canManageTags.value && !newTagForm.parent && personalRootTag.value) {
      newTagForm.parent = personalRootTag.value.id
    }
    if (activeTagId.value) {
      expandAncestors(activeTagId.value)
    }
    const focusId = focusRootId.value
    if (focusId && focusId !== '__proto__' && focusId !== 'constructor' && focusId !== 'prototype') {
      expandedMap[focusId] = true
      if (showTreeDocuments.value) {
        const bucket = Object.prototype.hasOwnProperty.call(tagDocs, focusId) ? tagDocs[focusId] : undefined
        if (!bucket || !bucket.loaded) {
          void loadTagDocuments(focusId, false)
        }
      }
    }
  } finally {
    loadingTags.value = false
  }
}

async function loadTagDocuments(tagId: string, append = false) {
  if (!tagId || tagId === '__proto__' || tagId === 'constructor' || tagId === 'prototype') return
  if (!Object.prototype.hasOwnProperty.call(tagDocs, tagId)) {
    tagDocs[tagId] = {
      loading: false,
      loaded: false,
      savingOrder: false,
      total: 0,
      documents: [],
    }
  }
  const bucket = tagDocs[tagId]
  if (bucket.loading) return
  const offset = append ? bucket.documents.length : 0
  bucket.loading = true
  try {
    const page = await listTagDirectDocuments(tagId, offset, TREE_DOCS_PAGE_SIZE)
    bucket.total = page.total
    bucket.documents = append ? [...bucket.documents, ...page.documents] : page.documents
    bucket.loaded = true
  } finally {
    bucket.loading = false
  }
}

async function loadUntaggedDocuments(append = false) {
  if (untaggedDocs.loading || isGuest.value) return
  const offset = append ? untaggedDocs.documents.length : 0
  untaggedDocs.loading = true
  try {
    const page = await listUntaggedDocuments(offset, TREE_DOCS_PAGE_SIZE)
    untaggedDocs.total = page.total
    untaggedDocs.documents = append ? [...untaggedDocs.documents, ...page.documents] : page.documents
    untaggedDocs.loaded = true
  } finally {
    untaggedDocs.loading = false
  }
}

async function refreshExpandedTagDocuments() {
  const tasks: Promise<void>[] = []
  for (const tg of tags.value) {
    if (expandedMap[tg.id]) {
      tasks.push(loadTagDocuments(tg.id, false))
    } else if (tagDocs[tg.id]) {
      tagDocs[tg.id].loaded = false
    }
  }
  if (!isGuest.value && (untaggedExpanded.value || showTreeDocuments.value)) {
    tasks.push(loadUntaggedDocuments(false))
  } else {
    untaggedDocs.loaded = false
  }
  await Promise.all(tasks)
}

function toggleShowTreeDocuments() {
  showTreeDocuments.value = !showTreeDocuments.value
  if (showTreeDocuments.value) {
    void refreshExpandedTagDocuments()
  }
}

function toggleTagExpand(tagId: string) {
  expandedMap[tagId] = !expandedMap[tagId]
  if (expandedMap[tagId] && showTreeDocuments.value) {
    const bucket = tagDocs[tagId]
    if (!bucket || !bucket.loaded) {
      void loadTagDocuments(tagId, false)
    }
  }
}

function ensureTagExpanded(tagId: string) {
  expandedMap[tagId] = true
  if (showTreeDocuments.value) {
    const bucket = tagDocs[tagId]
    if (!bucket || (!bucket.loaded && !bucket.loading)) {
      void loadTagDocuments(tagId, false)
    }
  }
}

function toggleUntaggedExpand() {
  untaggedExpanded.value = !untaggedExpanded.value
  if (untaggedExpanded.value && !untaggedDocs.loaded) {
    void loadUntaggedDocuments(false)
  }
}

function toggleExpandSelectedTagBranch() {
  const rootId = expandTargetTagId.value
  if (!rootId) return
  if (isSelectedTagBranchExpanded.value) {
    for (const id of getSubtreeTagIds(tags.value, rootId)) {
      delete expandedMap[id]
    }
  } else {
    expandAncestors(rootId)
    for (const id of expandableSubtreeIds.value) {
      expandedMap[id] = true
      if (showTreeDocuments.value) {
        const bucket = tagDocs[id]
        if (!bucket || (!bucket.loaded && !bucket.loading)) {
          void loadTagDocuments(id, false)
        }
      }
    }
  }
}

function toggleFocusMode() {
  const query = { ...route.query }
  if (isFocusMode.value) {
    delete query.focus
    router.replace({ query })
    return
  }
  const currentId = activeTagId.value
  if (!currentId) return
  ensureTagExpanded(currentId)
  query.focus = currentId
  router.replace({ query })
}

function getTagHref(tag: TagItem): string {
  const base = `#/tagadmin/${encodeURIComponent(tag.id)}`
  return focusRootId.value ? `${base}?focus=${encodeURIComponent(focusRootId.value)}` : base
}

function getDocHref(docId: string): string {
  const stayInQuickTag = !isGuest.value && route.name === 'tagadmin-doc'
  const base = stayInQuickTag
    ? `#/tagadmin/document/${encodeURIComponent(docId)}`
    : `#/tagadmin/document/${encodeURIComponent(docId)}/view/content`
  return focusRootId.value ? `${base}?focus=${encodeURIComponent(focusRootId.value)}` : base
}

function onTagClick(tag: TagItem) {
  if (hasChildTags(tags.value, tag.id) || (showTreeDocuments.value && (tag.direct_document_count ?? 0) > 0)) {
    ensureTagExpanded(tag.id)
  }
  const query: Record<string, string> = {}
  if (focusRootId.value) query.focus = focusRootId.value
  router.push({ name: 'tagadmin-edit', params: { id: tag.id }, query })
}

function onDocClick(docId: string) {
  const query: Record<string, string> = {}
  if (focusRootId.value) query.focus = focusRootId.value
  const stayInQuickTag = !isGuest.value && route.name === 'tagadmin-doc'
  if (stayInQuickTag) {
    router.push({ name: 'tagadmin-doc', params: { id: docId }, query })
  } else {
    router.push({
      name: 'tagadmin-doc-view-tab',
      params: { id: docId, tab: 'content' },
      query,
    })
  }
}

function goAddDocument() {
  const query: Record<string, string> = {}
  if (activeTagId.value) query.tagId = activeTagId.value
  if (focusRootId.value) query.focus = focusRootId.value
  router.push({ name: 'tagadmin-doc-add', query })
}

async function onEmlFileSelected(ev: Event) {
  const input = ev.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  importingEml.value = true
  try {
    const res = await importEmlDocument(file)
    await notifyDocumentTagsUpdated({ documentId: res.id, tagIds: [], isNew: true })
    const query: Record<string, string> = {}
    if (focusRootId.value) query.focus = focusRootId.value
    router.push({
      name: 'tagadmin-doc-view-tab',
      params: { id: res.id, tab: 'content' },
      query,
    })
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('document.import_eml'),
      detail: extractApiError(err).message,
      life: 4000,
    })
  } finally {
    importingEml.value = false
  }
}

function toggleAddTagForm() {
  addTagFormOpen.value = !addTagFormOpen.value
  if (addTagFormOpen.value && !canManageTags.value && !newTagForm.parent && personalRootTag.value) {
    newTagForm.parent = personalRootTag.value.id
  }
}

function onBoundaryBlocked() {
  toast.add({
    severity: 'warn',
    summary: t('tag.personal_space.name'),
    detail: t('tag.personal_space.boundary_blocked'),
    life: 4000,
  })
}

async function submitAddTag() {
  addTagDirty.value = true
  if (!newTagValid.value || creatingTag.value) return
  creatingTag.value = true
  try {
    await createTag({
      name: newTagForm.name.trim(),
      color: newTagForm.color || '#3a87ad',
      description: newTagForm.description.trim() || undefined,
      parent: newTagForm.parent || undefined,
      hidden: newTagForm.hidden,
    })
    const parentId = newTagForm.parent
    newTagForm.name = ''
    newTagForm.color = '#3a87ad'
    newTagForm.description = ''
    newTagForm.parent = canManageTags.value ? '' : (personalRootTag.value?.id || '')
    newTagForm.hidden = false
    addTagDirty.value = false
    await loadTags()
    if (parentId) {
      expandedMap[parentId] = true
    }
    toast.add({ severity: 'success', summary: t('tag.add_tag'), life: 2500 })
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('tag.add_tag'),
      detail: extractApiError(err).message,
      life: 4000,
    })
  } finally {
    creatingTag.value = false
  }
}

// =========================================================================
// Drag & Drop persistence handlers
// =========================================================================
async function persistTagMove(
  draggedTag: TagItem,
  newParentId: string | null,
  orderedSiblings: TagItem[],
) {
  try {
    await updateTag(draggedTag.id, {
      name: draggedTag.plugin_protected ? undefined : draggedTag.name,
      color: draggedTag.color || '#3a87ad',
      description: draggedTag.description || '',
      parent: newParentId || '',
      hidden: draggedTag.plugin_protected ? undefined : Boolean(draggedTag.hidden),
      inherit_acl: draggedTag.inherit_acl !== false,
    })
    if (newParentId) {
      expandedMap[newParentId] = true
    }
    if (orderedSiblings.length > 0) {
      await reorderTags(orderedSiblings.map((s) => s.id))
    }
    await loadTags()
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('settings.monitoring.reindex_phase_ERROR'),
      detail: extractApiError(err).message,
      life: 4500,
    })
    await loadTags()
  }
}

function handleDropTagOnRoot(draggedTag: TagItem) {
  if (!draggedTag.parent) return
  const fromLabel = getTagBreadcrumb(tags.value, draggedTag.parent, t('tag.personal_space.name')) || t('tag.root_tag_option')
  const toLabel = t('tag.root_tag_option')
  confirm.require({
    header: t('tag.dnd.confirm_move_tag_title'),
    message: t('tag.dnd.confirm_move_tag_message', {
      tag: draggedTag.name,
      from: fromLabel,
      to: toLabel,
    }),
    acceptLabel: t('ok'),
    rejectLabel: t('cancel'),
    accept: () => {
      const rootSiblings = [...getChildrenTags(tags.value, null), draggedTag]
      void persistTagMove(draggedTag, null, rootSiblings)
    },
  })
}

async function handleDropTagOnTag(
  draggedTag: TagItem,
  targetTag: TagItem,
  position: 'before' | 'inside' | 'after',
) {
  if (draggedTag.id === targetTag.id || isDescendantOf(tags.value, targetTag.id, draggedTag.id)) {
    return
  }
  const newParentId = position === 'inside' ? targetTag.id : (targetTag.parent || null)
  if (wouldExceedMaxDepth(tags.value, newParentId, draggedTag.id)) {
    onDepthLimitBlocked()
    return
  }
  const oldParentId = draggedTag.parent || null
  const siblings = getChildrenTags(tags.value, newParentId).filter((s) => s.id !== draggedTag.id)
  if (position === 'inside') {
    siblings.push(draggedTag)
  } else {
    const idx = siblings.findIndex((s) => s.id === targetTag.id)
    const insertIdx = idx < 0 ? siblings.length : (position === 'before' ? idx : idx + 1)
    siblings.splice(insertIdx, 0, draggedTag)
  }

  if (oldParentId === newParentId) {
    siblings.forEach((sib, idx) => {
      sib.order = idx
    })
    try {
      await reorderTags(siblings.map((s) => s.id))
    } catch (err) {
      toast.add({
        severity: 'error',
        summary: t('settings.monitoring.reindex_phase_ERROR'),
        detail: extractApiError(err).message,
        life: 4000,
      })
      await loadTags()
    }
    return
  }

  const fromLabel = oldParentId ? getTagBreadcrumb(tags.value, oldParentId, t('tag.personal_space.name')) : t('tag.root_tag_option')
  const toLabel = newParentId ? getTagBreadcrumb(tags.value, newParentId, t('tag.personal_space.name')) : t('tag.root_tag_option')
  confirm.require({
    header: t('tag.dnd.confirm_move_tag_title'),
    message: t('tag.dnd.confirm_move_tag_message', {
      tag: draggedTag.name,
      from: fromLabel,
      to: toLabel,
    }),
    acceptLabel: t('ok'),
    rejectLabel: t('cancel'),
    accept: () => {
      void persistTagMove(draggedTag, newParentId, siblings)
    },
  })
}

function handleDropDocOnTag(
  draggedDoc: TreeDocumentItem,
  sourceTagId: string | null,
  targetTag: TagItem,
) {
  if (targetTag.id === sourceTagId) return
  if (targetTag.writable === false) return
  const personalLabel = t('tag.personal_space.name')
  const targetName = targetTag.personal_root
    ? personalLabel
    : (getTagBreadcrumb(tags.value, targetTag.id, personalLabel) || targetTag.name)
  const docTitle = draggedDoc.title || draggedDoc.id
  const sourceTagObj = sourceTagId ? tags.value.find((tg) => tg.id === sourceTagId) : undefined
  const sourceIsPersonal = sourceTagId ? isPersonalTagItem(tags.value, sourceTagId) : false
  const targetIsPersonal = Boolean(targetTag.personal_root || targetTag.is_personal || isPersonalTagItem(tags.value, targetTag.id))
  const isPublicToPersonal = Boolean(sourceTagId && !sourceIsPersonal && targetIsPersonal)
  const sourceReadOnly = Boolean(sourceTagObj && sourceTagObj.writable === false)
  const sourceBlockDownloadLocked = Boolean(
    sourceTagObj?.effective_block_download
    && !canManageTags.value
    && !(authStore.user?.username && draggedDoc.creator === authStore.user.username),
  )

  docDropDialog.draggedDoc = draggedDoc
  docDropDialog.sourceTagId = sourceTagId
  docDropDialog.targetTag = targetTag
  docDropDialog.copyOnly = isPublicToPersonal || sourceReadOnly || sourceBlockDownloadLocked
  if (sourceTagId) {
    const sourceName = sourceTagObj?.personal_root
      ? personalLabel
      : (getTagBreadcrumb(tags.value, sourceTagId, personalLabel) || sourceTagId)
    if (isPublicToPersonal) {
      docDropDialog.message = t('tag.dnd.confirm_doc_public_to_personal', {
        doc: docTitle,
        from: sourceName,
        to: targetName,
      })
    } else if (sourceBlockDownloadLocked) {
      docDropDialog.message = t('tag.dnd.confirm_doc_add_only_block_download', {
        doc: docTitle,
        from: sourceName,
        to: targetName,
      })
    } else if (sourceReadOnly) {
      docDropDialog.message = t('tag.dnd.confirm_doc_add_only', {
        doc: docTitle,
        to: targetName,
      })
    } else {
      docDropDialog.message = t('tag.dnd.confirm_doc_move_or_add', {
        doc: docTitle,
        from: sourceName,
        to: targetName,
      })
    }
  } else {
    docDropDialog.message = t('tag.dnd.confirm_doc_add_only', {
      doc: docTitle,
      to: targetName,
    })
  }
  docDropDialog.visible = true
}

async function confirmDocDrop(action: 'move' | 'copy') {
  const draggedDoc = docDropDialog.draggedDoc
  const sourceTagId = docDropDialog.sourceTagId
  const targetTag = docDropDialog.targetTag
  if (!draggedDoc || !targetTag) {
    docDropDialog.visible = false
    return
  }
  const effectiveAction = docDropDialog.copyOnly ? 'copy' : action
  docDropDialog.saving = true
  try {
    const docData = await getDocument(draggedDoc.id)
    let tagIds = (docData.tags || []).map((tg) => tg.id)
    if (effectiveAction === 'move' && sourceTagId) {
      tagIds = tagIds.filter((id) => id !== sourceTagId)
    }
    if (!tagIds.includes(targetTag.id)) {
      tagIds.push(targetTag.id)
    }
    const metaIds: string[] = []
    const metaVals: string[] = []
    for (const m of docData.metadata || []) {
      if (m.id && m.value !== undefined && m.value !== null) {
        metaIds.push(m.id)
        metaVals.push(String(m.value))
      }
    }
    await updateDocument(draggedDoc.id, {
      title: docData.title,
      language: docData.language,
      tags: tagIds,
      relations: (docData.relations || []).map((r) => r.id),
      description: docData.description,
      subject: docData.subject,
      identifier: docData.identifier,
      publisher: docData.publisher,
      format: docData.format,
      source: docData.source,
      type: docData.type,
      coverage: docData.coverage,
      rights: docData.rights,
      create_date: docData.create_date,
      allow_download: docData.allow_download,
      metadata_id: metaIds.length ? metaIds : undefined,
      metadata_value: metaVals.length ? metaVals : undefined,
    })
    docDropDialog.visible = false
    expandedMap[targetTag.id] = true
    await loadTags()
    await loadTagDocuments(targetTag.id, false)
    if (sourceTagId) {
      await loadTagDocuments(sourceTagId, false)
    } else {
      await loadUntaggedDocuments(false)
    }
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('settings.monitoring.reindex_phase_ERROR'),
      detail: extractApiError(err).message,
      life: 4000,
    })
  } finally {
    docDropDialog.saving = false
  }
}

async function handleDropDocOnDoc(
  draggedDoc: TreeDocumentItem,
  targetDoc: TreeDocumentItem,
  targetTagId: string,
  position: 'before' | 'after',
) {
  const bucket = tagDocs[targetTagId]
  if (!bucket || bucket.savingOrder) return
  const fromIdx = bucket.documents.findIndex((d) => d.id === draggedDoc.id)
  if (fromIdx < 0) return
  const [moved] = bucket.documents.splice(fromIdx, 1)
  const targetIdx = bucket.documents.findIndex((d) => d.id === targetDoc.id)
  const insertIdx = targetIdx < 0 ? bucket.documents.length : (position === 'before' ? targetIdx : targetIdx + 1)
  bucket.documents.splice(insertIdx, 0, moved)

  bucket.savingOrder = true
  try {
    await reorderTagDocuments(
      targetTagId,
      bucket.documents.map((d) => d.id),
      0,
    )
  } catch (err) {
    toast.add({
      severity: 'error',
      summary: t('settings.monitoring.reindex_phase_ERROR'),
      detail: extractApiError(err).message,
      life: 4000,
    })
    await loadTagDocuments(targetTagId, false)
  } finally {
    bucket.savingOrder = false
  }
}

function onDepthLimitBlocked() {
  toast.add({
    severity: 'warn',
    summary: t('settings.monitoring.reindex_phase_ERROR'),
    detail: t('tag.edit.max_depth_limit'),
    life: 4000,
  })
}

// Context notification callbacks for child views
async function notifyDocumentTagsUpdated(payload?: {
  documentId?: string
  tagIds?: string[]
  isNew?: boolean
}) {
  await loadTags()
  if (payload?.isNew) {
    showTreeDocuments.value = true
    const tagIds = payload.tagIds || []
    if (tagIds.length === 0) {
      untaggedExpanded.value = true
      await loadUntaggedDocuments(false)
    } else {
      for (const tid of tagIds) {
        expandAncestors(tid)
        expandedMap[tid] = true
        await loadTagDocuments(tid, false)
      }
    }
  } else if (showTreeDocuments.value) {
    await refreshExpandedTagDocuments()
  }
}

async function notifyDocumentFilesUpdated() {
  if (showTreeDocuments.value) {
    await refreshExpandedTagDocuments()
  }
}

async function notifyDocumentDeleted() {
  await loadTags()
  if (showTreeDocuments.value) {
    await refreshExpandedTagDocuments()
  }
}

provide(TAG_ADMIN_CONTEXT_KEY, {
  tags,
  canManageTags,
  focusRootId,
  loadTags,
  notifyDocumentTagsUpdated,
  notifyDocumentFilesUpdated,
  notifyDocumentDeleted,
})

watch([activeTagId, focusRootId], ([curTag, curFocus]) => {
  if (curTag) {
    expandAncestors(curTag)
  }
  if (curFocus) {
    ensureTagExpanded(curFocus)
  }
})

onMounted(async () => {
  await directory.ensureLoaded()
  await loadTags()
  if (showTreeDocuments.value && !isGuest.value) {
    void loadUntaggedDocuments(false)
  }
})
</script>

<template>
  <div class="tag-admin-layout">
    <aside class="tag-admin-sidebar">
      <div class="sidebar-card">
        <!-- Primary action buttons: Add Tag + Add Document (+ EML import) -->
        <div v-if="!isGuest" class="primary-actions">
          <Button
            v-if="canCreateAnyTag"
            type="button"
            size="small"
            class="action-btn-flex"
            :icon="addTagFormOpen ? 'pi pi-times' : 'pi pi-plus'"
            :label="t('tag.add_tag')"
            :outlined="addTagFormOpen"
            data-testid="tag-add-toggle-btn"
            @click="toggleAddTagForm"
          />
          <div class="add-doc-split">
            <Button
              type="button"
              size="small"
              class="add-doc-main"
              icon="pi pi-plus"
              :label="t('document.add_document')"
              :loading="importingEml"
              @click="goAddDocument"
            />
            <Button
              type="button"
              size="small"
              class="add-doc-caret"
              icon="pi pi-chevron-down"
              :title="t('document.import_eml')"
              @click="(e) => emlMenuRef?.toggle(e)"
            />
            <Menu ref="emlMenuRef" :model="emlMenuItems" popup />
            <input
              ref="emlInputRef"
              type="file"
              accept=".eml,message/rfc822"
              style="display: none"
              @change="onEmlFileSelected"
            />
          </div>
        </div>

        <!-- Inline Add Tag Form -->
        <form
          v-if="canCreateAnyTag && addTagFormOpen"
          class="add-tag-form"
          @submit.prevent="submitAddTag"
        >
          <div class="add-tag-name-row">
            <TagColorPicker v-model="newTagForm.color" :title="t('tag.edit.color')" />
            <InputText
              v-model="newTagForm.name"
              size="small"
              class="flex-1"
              maxlength="36"
              :placeholder="t('tag.new_tag')"
              :invalid="addTagDirty && newTagNameError !== null"
              @input="addTagDirty = true"
            />
          </div>
          <small v-if="addTagDirty && newTagNameError === 'space'" class="field-error">
            {{ t('validation.no_space') }}
          </small>

          <InputText
            v-model="newTagForm.description"
            size="small"
            fluid
            maxlength="200"
            :placeholder="t('tag.description_placeholder')"
          />

          <TagParentPicker
            v-model="newTagForm.parent"
            :tags="tags"
            :personal-only="!canManageTags"
          />

          <label v-if="!isAddingPersonalTag" class="hidden-check">
            <Checkbox v-model="newTagForm.hidden" binary />
            <span>{{ t('tag.hidden_label') }}</span>
          </label>

          <Button
            type="submit"
            size="small"
            icon="pi pi-plus"
            :label="t('add')"
            :disabled="!newTagValid"
            :loading="creatingTag"
            fluid
          />
        </form>

        <!-- Tree toolbar -->
        <div v-if="tags.length > 0" class="tree-toolbar">
          <Button
            type="button"
            size="small"
            severity="secondary"
            outlined
            :icon="showTreeDocuments ? 'pi pi-eye-slash' : 'pi pi-eye'"
            :label="showTreeDocuments ? t('tag.admin_doc.hide_docs') : t('tag.admin_doc.show_docs')"
            @click="toggleShowTreeDocuments"
          />

          <div class="toolbar-right-group">
            <Button
              v-if="activeTagId || isFocusMode"
              type="button"
              size="small"
              :severity="isFocusMode ? 'warn' : 'info'"
              :icon="isFocusMode ? 'pi pi-undo' : 'pi pi-bullseye'"
              :label="isFocusMode ? t('tag.browse.show_all') : t('tag.browse.focus')"
              @click="toggleFocusMode"
            />
            <a
              v-if="activeTagId"
              :href="`#/tagadmin/${encodeURIComponent(activeTagId)}?focus=${encodeURIComponent(activeTagId)}`"
              target="_blank"
              rel="noopener noreferrer"
              class="focus-new-tab-link"
              :title="t('tag.browse.focus_new_tab')"
            >
              <i class="pi pi-external-link" />
            </a>
            <Button
              type="button"
              size="small"
              severity="secondary"
              outlined
              icon="pi pi-file-export"
              :label="t('tag.export.button')"
              @click="exportDialogOpen = true"
            />
            <Button
              v-if="canToggleSelectedTagBranch"
              type="button"
              size="small"
              severity="secondary"
              outlined
              :icon="isSelectedTagBranchExpanded ? 'pi pi-minus-circle' : 'pi pi-plus-circle'"
              :label="isSelectedTagBranchExpanded ? t('tag.collapse_branch') : t('tag.expand_branch')"
              :title="expandTargetTag ? `${isSelectedTagBranchExpanded ? t('tag.collapse_branch') : t('tag.expand_branch')}: ${expandTargetTag.personal_root ? t('tag.personal_space.name') : expandTargetTag.name}` : undefined"
              data-testid="tag-toggle-branch-expand-btn"
              @click="toggleExpandSelectedTagBranch"
            />
          </div>
        </div>

        <div v-if="loadingTags && tags.length === 0" class="sidebar-loading">
          <i class="pi pi-spin pi-spinner" />
        </div>

        <TagTree
          v-else
          :tags="tags"
          :can-manage-tags="canManageTags"
          :is-guest="isGuest"
          :show-tree-documents="showTreeDocuments"
          :focus-root-id="focusRootId"
          :active-tag-id="activeTagId"
          :active-doc-id="activeDocId"
          :expanded-map="expandedMap"
          :tag-docs="tagDocs"
          :untagged-expanded="untaggedExpanded"
          :untagged-docs="untaggedDocs"
          :get-tag-href="getTagHref"
          :get-doc-href="getDocHref"
          @toggle-expand="toggleTagExpand"
          @ensure-tag-expanded="ensureTagExpanded"
          @tag-click="onTagClick"
          @doc-click="onDocClick"
          @load-more-docs="(id) => loadTagDocuments(id, true)"
          @toggle-untagged="toggleUntaggedExpand"
          @load-more-untagged="loadUntaggedDocuments(true)"
          @drop-tag-on-root="handleDropTagOnRoot"
          @drop-tag-on-tag="handleDropTagOnTag"
          @drop-doc-on-tag="handleDropDocOnTag"
          @drop-doc-on-doc="handleDropDocOnDoc"
          @depth-limit-blocked="onDepthLimitBlocked"
          @boundary-blocked="onBoundaryBlocked"
        />
      </div>
    </aside>

    <section class="tag-admin-main">
      <RouterView />
    </section>

    <!-- Tag Report Export Dialog -->
    <TagExportDialog
      v-model:visible="exportDialogOpen"
      :initial-tag-id="activeTagId || focusRootId"
    />

    <!-- Document Drag-and-Drop Action Confirmation Dialog -->
    <Dialog
      v-model:visible="docDropDialog.visible"
      modal
      :header="t('tag.dnd.confirm_doc_title')"
      :style="{ width: '32rem', maxWidth: '94vw' }"
    >
      <p class="doc-drop-msg">{{ docDropDialog.message }}</p>
      <template #footer>
        <Button
          type="button"
          severity="secondary"
          outlined
          :label="t('cancel')"
          :disabled="docDropDialog.saving"
          @click="docDropDialog.visible = false"
        />
        <Button
          type="button"
          :severity="docDropDialog.sourceTagId && !docDropDialog.copyOnly ? 'info' : undefined"
          :label="t('tag.dnd.btn_add_tag')"
          :loading="docDropDialog.saving"
          data-testid="doc-drop-copy-btn"
          @click="confirmDocDrop('copy')"
        />
        <Button
          v-if="docDropDialog.sourceTagId && !docDropDialog.copyOnly"
          type="button"
          :label="t('tag.dnd.btn_move_tag')"
          :loading="docDropDialog.saving"
          data-testid="doc-drop-move-btn"
          @click="confirmDocDrop('move')"
        />
      </template>
    </Dialog>
  </div>
</template>

<style scoped>
.tag-admin-layout {
  display: grid;
  grid-template-columns: clamp(340px, 24vw, 440px) minmax(0, 1fr);
  gap: 20px;
  align-items: start;
}

.tag-admin-sidebar {
  min-width: 0;
}

.sidebar-card {
  background: var(--fbv-surface);
  border: 1px solid var(--fbv-border);
  border-radius: 8px;
  padding: 14px;
  box-shadow: 0 4px 12px rgba(15, 23, 42, 0.06);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.primary-actions {
  display: flex;
  gap: 8px;
}

.action-btn-flex {
  flex: 1;
  white-space: nowrap;
}

.add-doc-split {
  flex: 1;
  display: flex;
  min-width: 0;
}

.add-doc-main {
  flex: 1;
  white-space: nowrap;
  border-top-right-radius: 0;
  border-bottom-right-radius: 0;
}

.add-doc-caret {
  border-top-left-radius: 0;
  border-bottom-left-radius: 0;
  border-left: 1px solid rgba(255, 255, 255, 0.25);
  padding-left: 8px;
  padding-right: 8px;
}

.add-tag-form {
  background: var(--fbv-surface-alt);
  border: 1px solid var(--fbv-border);
  border-radius: 6px;
  padding: 10px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.add-tag-name-row {
  display: flex;
  align-items: stretch;
  gap: 6px;
}

.color-swatch-btn {
  width: 36px;
  border-radius: 6px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  color: #ffffff;
  text-shadow: 0 0 2px rgba(0, 0, 0, 0.7);
  cursor: pointer;
  position: relative;
  overflow: hidden;
  flex-shrink: 0;
  border: 1px solid var(--fbv-border);
}

.color-native-input {
  position: absolute;
  inset: 0;
  opacity: 0;
  cursor: pointer;
  width: 100%;
  height: 100%;
}

.flex-1 {
  flex: 1;
  min-width: 0;
}

.field-error {
  color: #dc2626;
  font-size: 0.78rem;
}

.hidden-check {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 0.84rem;
  cursor: pointer;
}

.tree-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.toolbar-right-group {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
}

.tree-toolbar :deep(.p-button) {
  padding: 4px 8px;
  font-size: 0.78rem;
}

.focus-new-tab-link {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border: 1px solid var(--fbv-border);
  border-radius: 6px;
  color: var(--fbv-text-muted);
  text-decoration: none;
  font-size: 0.8rem;
}

.focus-new-tab-link:hover {
  color: var(--p-primary-color, #2563eb);
  border-color: var(--p-primary-color, #2563eb);
}

.sidebar-loading {
  text-align: center;
  padding: 20px;
  color: var(--fbv-text-muted);
}

.tag-admin-main {
  min-width: 0;
}

.doc-drop-msg {
  margin: 0;
  line-height: 1.6;
}

@media (max-width: 960px) {
  .tag-admin-layout {
    grid-template-columns: 1fr;
  }
}
</style>

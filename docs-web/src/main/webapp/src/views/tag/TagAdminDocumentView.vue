<script setup lang="ts">
import { computed, inject, onMounted, reactive, ref, watch } from 'vue'
import { RouterView, useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import Button from 'primevue/button'
import InputText from 'primevue/inputtext'
import Message from 'primevue/message'
import { getDocument, updateDocumentTags, type DocumentDetail } from '@/api/document'
import { extractApiError } from '@/api/client'
import { tagComparator } from '@/utils/tagTree'
import { useAuthStore } from '@/stores/auth'
import { TAG_ADMIN_CONTEXT_KEY } from '@/composables/useTagAdminContext'
import TagDocCheckboxNode from './TagDocCheckboxNode.vue'

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()
const tagCtx = inject(TAG_ADMIN_CONTEXT_KEY, null)

const docId = computed(() => String(route.params.id || ''))
const isGuest = computed(() => authStore.user?.username === 'guest')
const isQuickTagRoute = computed(() => route.name === 'tagadmin-doc')
const isDocumentViewRoute = computed(
  () => route.name === 'tagadmin-doc-view-tab' || route.name === 'tagadmin-doc-edit',
)

const loadingDoc = ref(false)
const saving = ref(false)
const saveSuccess = ref(false)
const saveError = ref('')
const doc = ref<DocumentDetail | null>(null)
const tagFilter = ref('')
const selectedTagIds = reactive<Record<string, boolean>>({})
const initialTagIds = reactive<Record<string, boolean>>({})
const pickerExpanded = reactive<Record<string, boolean>>({})

const allTags = computed(() => tagCtx?.tags.value ?? [])

const selectableTags = computed(() =>
  allTags.value.filter((item) => !item.hidden && !item.effective_hidden && !item.is_container),
)

const visibleRootTags = computed(() => {
  const byId = new Set(allTags.value.map((item) => item.id))
  return allTags.value
    .filter((item) => !item.hidden && !item.effective_hidden && (!item.parent || !byId.has(item.parent)))
    .sort(tagComparator)
})

const selectedTagObjects = computed(() =>
  allTags.value.filter(
    (item) => !item.hidden && !item.effective_hidden && Boolean(selectedTagIds[item.id]),
  ),
)

const isDirty = computed(() => {
  for (const item of selectableTags.value) {
    if (item.writable === false) continue
    if (Boolean(selectedTagIds[item.id]) !== Boolean(initialTagIds[item.id])) {
      return true
    }
  }
  return false
})

function expandAllPickerTags() {
  for (const item of allTags.value) {
    if (!item.hidden && !item.effective_hidden) {
      pickerExpanded[item.id] = true
    }
  }
}

function collapseAllPickerTags() {
  for (const key of Object.keys(pickerExpanded)) {
    delete pickerExpanded[key]
  }
}

function togglePickerExpand(tagId: string) {
  pickerExpanded[tagId] = !pickerExpanded[tagId]
}

function toggleTagSelection(tagId: string, checked: boolean) {
  selectedTagIds[tagId] = checked
}

function removeSelectedTag(tagId: string) {
  if (!doc.value?.writable) return
  const found = allTags.value.find((item) => item.id === tagId)
  if (found && found.writable === false) return
  delete selectedTagIds[tagId]
}

async function loadDocument() {
  if (!docId.value || !isQuickTagRoute.value) return
  loadingDoc.value = true
  saveError.value = ''
  try {
    const data = await getDocument(docId.value)
    doc.value = data
    for (const key of Object.keys(selectedTagIds)) delete selectedTagIds[key]
    for (const key of Object.keys(initialTagIds)) delete initialTagIds[key]
    for (const tg of data.tags || []) {
      selectedTagIds[tg.id] = true
      initialTagIds[tg.id] = true
    }
    expandAllPickerTags()
  } catch (err) {
    saveError.value = extractApiError(err).message
  } finally {
    loadingDoc.value = false
  }
}

async function saveDocumentTags() {
  if (!doc.value?.writable || saving.value) return
  saving.value = true
  saveSuccess.value = false
  saveError.value = ''

  const tagsToSave: string[] = []
  for (const item of selectableTags.value) {
    if (item.writable === false) {
      if (initialTagIds[item.id]) tagsToSave.push(item.id)
    } else if (selectedTagIds[item.id]) {
      tagsToSave.push(item.id)
    }
  }

  try {
    const res = await updateDocumentTags(doc.value.id, tagsToSave, true)
    doc.value.tags = res.tags
    for (const key of Object.keys(selectedTagIds)) delete selectedTagIds[key]
    for (const key of Object.keys(initialTagIds)) delete initialTagIds[key]
    for (const tg of res.tags) {
      selectedTagIds[tg.id] = true
      initialTagIds[tg.id] = true
    }
    saveSuccess.value = true
    await tagCtx?.notifyDocumentTagsUpdated({ documentId: doc.value.id })
    setTimeout(() => {
      saveSuccess.value = false
    }, 2500)
  } catch (err) {
    saveError.value = extractApiError(err).message
  } finally {
    saving.value = false
  }
}

function goTab(toDocumentView: boolean) {
  const query: Record<string, string> = {}
  if (tagCtx?.focusRootId.value) query.focus = tagCtx.focusRootId.value
  if (toDocumentView) {
    router.push({
      name: 'tagadmin-doc-view-tab',
      params: { id: docId.value, tab: 'content' },
      query,
    })
  } else {
    router.push({
      name: 'tagadmin-doc',
      params: { id: docId.value },
      query,
    })
  }
}

watch(
  () => [docId.value, isQuickTagRoute.value],
  () => {
    if (isQuickTagRoute.value) {
      loadDocument()
    }
  },
)

watch(
  () => allTags.value.length,
  (len) => {
    if (len > 0 && Object.keys(pickerExpanded).length === 0) {
      expandAllPickerTags()
    }
  },
)

onMounted(() => {
  if (isQuickTagRoute.value) {
    loadDocument()
  }
})
</script>

<template>
  <div class="tag-admin-doc-wrap">
    <!-- Top 2-tab bar (hidden for guest) -->
    <div v-if="!isGuest" class="doc-mode-tabs">
      <button
        type="button"
        class="mode-tab"
        :class="{ 'is-active': isQuickTagRoute }"
        @click="goTab(false)"
      >
        <i class="pi pi-tags" />
        <span>{{ t('tag.admin_doc.tab_tags') }}</span>
      </button>
      <button
        type="button"
        class="mode-tab"
        :class="{ 'is-active': isDocumentViewRoute }"
        @click="goTab(true)"
      >
        <i class="pi pi-book tag-tree-doc-icon" />
        <span>{{ t('tag.admin_doc.tab_document') }}</span>
      </button>
    </div>

    <!-- Child route: DocumentView or DocumentEditView -->
    <RouterView v-if="!isQuickTagRoute" />

    <!-- Quick Tagging Tab -->
    <div v-else class="quick-tag-panel">
      <div v-if="loadingDoc" class="loading-box">
        <i class="pi pi-spin pi-spinner" style="font-size: 1.8rem" />
      </div>

      <template v-else-if="doc">
        <div class="doc-header">
          <h1 class="doc-title">
            <i class="pi pi-book tag-tree-doc-icon" />
            <span>{{ doc.title }}</span>
          </h1>
        </div>

        <Message v-if="!doc.writable" severity="warn" :closable="false">
          <i class="pi pi-lock" /> {{ t('tag.admin_doc.read_only_warning') }}
        </Message>

        <!-- Selected tags summary -->
        <div class="selected-tags-box">
          <div class="selected-header">
            <strong>{{ t('tag.admin_doc.selected_tags') }} ({{ selectedTagObjects.length }}):</strong>
          </div>
          <div v-if="selectedTagObjects.length === 0" class="empty-selected">
            {{ t('tag.admin_doc.no_tags_selected') }}
          </div>
          <div v-else class="selected-chips">
            <span
              v-for="tg in selectedTagObjects"
              :key="tg.id"
              class="tag-chip"
              :style="{ backgroundColor: tg.color || '#3a87ad' }"
            >
              <i v-if="tg.writable === false" class="pi pi-lock chip-lock" />
              <i :class="tg.personal_root ? 'pi pi-home' : 'pi pi-tag'" />
              <span>{{ tg.personal_root ? t('tag.personal_space.name') : tg.name }}</span>
              <button
                v-if="doc.writable && tg.writable !== false"
                type="button"
                class="chip-remove"
                :title="t('delete')"
                @click="removeSelectedTag(tg.id)"
              >
                &times;
              </button>
            </span>
          </div>
        </div>

        <!-- Hierarchical checkbox picker -->
        <div class="picker-card">
          <div class="picker-card-header">
            <strong>
              <i class="pi pi-tags" /> {{ t('tag.admin_doc.assign_tags_title') }}
            </strong>
            <div class="picker-header-btns">
              <Button
                type="button"
                size="small"
                severity="secondary"
                outlined
                :label="t('tag.expand_all')"
                @click="expandAllPickerTags"
              />
              <Button
                type="button"
                size="small"
                severity="secondary"
                outlined
                :label="t('tag.collapse_all')"
                @click="collapseAllPickerTags"
              />
            </div>
          </div>

          <div class="picker-card-body">
            <InputText
              v-model="tagFilter"
              size="small"
              fluid
              class="picker-filter"
              :placeholder="t('tag.tree_filter_placeholder')"
            />

            <ul class="picker-root-ul">
              <TagDocCheckboxNode
                v-for="node in visibleRootTags"
                :key="node.id"
                :node="node"
                :tags="allTags"
                :doc-writable="Boolean(doc.writable)"
                :selected-tag-ids="selectedTagIds"
                :expanded-map="pickerExpanded"
                :search-query="tagFilter"
                @toggle-expand="togglePickerExpand"
                @toggle-select="toggleTagSelection"
              />
            </ul>
          </div>

          <div v-if="doc.writable" class="picker-card-footer">
            <Button
              type="button"
              icon="pi pi-check"
              :label="t('save')"
              :disabled="!isDirty"
              :loading="saving"
              @click="saveDocumentTags"
            />
            <span v-if="saveSuccess" class="save-success-msg">
              <i class="pi pi-check-circle" /> {{ t('tag.admin_doc.saved') }}
            </span>
            <span v-if="saveError" class="save-error-msg">
              {{ saveError }}
            </span>
          </div>
        </div>
      </template>
    </div>
  </div>
</template>

<style scoped>
.tag-admin-doc-wrap {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.doc-mode-tabs {
  display: flex;
  gap: 4px;
  border-bottom: 1px solid var(--fbv-border);
}

.mode-tab {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 9px 16px;
  background: transparent;
  border: 1px solid transparent;
  border-bottom: 0;
  border-radius: 6px 6px 0 0;
  color: var(--fbv-text-muted);
  font-size: 0.92rem;
  font-weight: 500;
  cursor: pointer;
  margin-bottom: -1px;
}

.mode-tab:hover {
  color: var(--fbv-text);
  background: var(--fbv-surface-alt);
}

.mode-tab.is-active {
  background: var(--fbv-surface);
  border-color: var(--fbv-border);
  border-bottom: 1px solid var(--fbv-surface);
  color: var(--p-primary-color, #2563eb);
  font-weight: 700;
}

.loading-box {
  text-align: center;
  padding: 40px;
  color: var(--fbv-text-muted);
}

.quick-tag-panel {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.doc-header {
  padding-bottom: 10px;
  border-bottom: 1px solid var(--fbv-border);
}

.doc-title {
  margin: 0;
  font-size: 1.4rem;
  font-weight: 700;
  display: flex;
  align-items: center;
  gap: 8px;
}

.selected-tags-box {
  background: var(--fbv-surface-alt);
  border: 1px solid var(--fbv-border);
  border-radius: 8px;
  padding: 12px 14px;
}

.selected-header {
  margin-bottom: 8px;
  font-size: 0.9rem;
}

.empty-selected {
  color: var(--fbv-text-muted);
  font-size: 0.86rem;
}

.selected-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.tag-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 4px 9px;
  border-radius: 5px;
  color: #ffffff;
  font-size: 0.84rem;
  font-weight: 600;
}

.chip-lock {
  font-size: 0.72rem;
  opacity: 0.85;
}

.chip-remove {
  background: none;
  border: 0;
  color: inherit;
  font-size: 1rem;
  line-height: 1;
  cursor: pointer;
  padding: 0 2px;
  opacity: 0.85;
}

.chip-remove:hover {
  opacity: 1;
}

.picker-card {
  background: var(--fbv-surface);
  border: 1px solid var(--fbv-border);
  border-radius: 8px;
  overflow: hidden;
}

.picker-card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 10px 14px;
  background: var(--fbv-surface-alt);
  border-bottom: 1px solid var(--fbv-border);
}

.picker-header-btns {
  display: flex;
  gap: 6px;
}

.picker-card-body {
  padding: 12px 14px;
}

.picker-filter {
  margin-bottom: 10px;
}

.picker-root-ul {
  list-style: none;
  margin: 0;
  padding: 0;
  max-height: 46vh;
  overflow-y: auto;
}

.picker-card-footer {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 14px;
  background: var(--fbv-surface-alt);
  border-top: 1px solid var(--fbv-border);
}

.save-success-msg {
  color: #16a34a;
  font-size: 0.88rem;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.save-error-msg {
  color: #dc2626;
  font-size: 0.88rem;
}
</style>

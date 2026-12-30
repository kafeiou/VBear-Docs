<script setup lang="ts">
import { computed, inject, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { useToast } from 'primevue/usetoast'
import InputText from 'primevue/inputtext'
import Textarea from 'primevue/textarea'
import Select from 'primevue/select'
import MultiSelect from 'primevue/multiselect'
import DatePicker from 'primevue/datepicker'
import Checkbox from 'primevue/checkbox'
import AutoComplete from 'primevue/autocomplete'
import Button from 'primevue/button'
import Message from 'primevue/message'
import ProgressBar from 'primevue/progressbar'
import {
  createDocument,
  getDocument,
  listDocuments,
  updateDocument,
  type DocumentMetadataItem,
  type DocumentRelationRef,
} from '@/api/document'
import { attachFileToDocument, uploadFile } from '@/api/file'
import { listMetadataDefs, listTags, listVocabulary, type TagItem } from '@/api/tag'
import { extractApiError } from '@/api/client'
import { ACCEPTED_LANGUAGES } from '@/constants/locales'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import { TAG_ADMIN_CONTEXT_KEY } from '@/composables/useTagAdminContext'

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const toast = useToast()
const appStore = useAppStore()
const authStore = useAuthStore()
const refreshList = inject<(() => void) | null>('documentListRefresh', null)
const tagCtx = inject(TAG_ADMIN_CONTEXT_KEY, null)
const isTagAdminContext = computed(() => String(route.name || '').startsWith('tagadmin-'))

const docId = computed(() => (typeof route.params.id === 'string' ? route.params.id : ''))
const isEdit = computed(() => Boolean(docId.value))

const loading = ref(false)
const saving = ref(false)
const uploadProgress = ref(0)
const showAdditional = ref(false)
const errorMsg = ref('')

const availableTags = ref<TagItem[]>([])
const vocabType = ref<string[]>([])
const vocabCoverage = ref<string[]>([])
const vocabRights = ref<string[]>([])
const relationSuggestions = ref<DocumentRelationRef[]>([])
const relationSearchInput = ref<DocumentRelationRef | string | null>(null)
const canEditAllowDownload = ref(true)
const loadedDownloadBlockedByTag = ref(false)
const loadedBlockingTagNames = ref<string[]>([])
const loadedBlockedTagIds = ref<string[]>([])

const form = reactive({
  title: '',
  description: '',
  create_date: new Date() as Date | null,
  language: appStore.info?.default_language || 'eng',
  tagIds: [] as string[],
  allow_download: false,
  subject: '',
  identifier: '',
  publisher: '',
  format: '',
  source: '',
  type: '',
  coverage: '',
  rights: '',
  relations: [] as DocumentRelationRef[],
  metadata: [] as Array<DocumentMetadataItem & { dateValue?: Date | null; boolValue?: boolean; textValue?: string }>,
})

const newFiles = ref<File[]>([])
const orphanFileIds = ref<string[]>([])
const fileInputRef = ref<HTMLInputElement | null>(null)

const selectableTags = computed(() =>
  availableTags.value
    .filter((tag) => !tag.is_container && tag.writable !== false)
    .map((tag) => ({
      ...tag,
      displayName: tag.personal_root ? t('tag.personal_space.name') : tag.name,
    })),
)

const visibleBlockingTagNames = computed(() => {
  const names: string[] = []
  const seen = new Set<string>()
  for (const tid of form.tagIds) {
    const match = availableTags.value.find((tg) => tg.id === tid)
    if (match?.effective_block_download && !match.effective_hidden && match.name && !seen.has(match.name)) {
      seen.add(match.name)
      names.push(match.name)
    }
  }
  if (names.length === 0 && loadedDownloadBlockedByTag.value && loadedBlockingTagNames.value.length > 0) {
    const stillHasLoaded = loadedBlockedTagIds.value.some((id) => form.tagIds.includes(id))
    if (stillHasLoaded) {
      return loadedBlockingTagNames.value
    }
  }
  return names
})

const isDownloadBlockedByTag = computed(() => {
  if (visibleBlockingTagNames.value.length > 0) return true
  if (loadedDownloadBlockedByTag.value) {
    // Still blocked if an invisible/hidden blocking tag exists on the document
    if (loadedBlockedTagIds.value.length === 0) return true
    if (loadedBlockedTagIds.value.some((id) => form.tagIds.includes(id))) return true
  }
  return false
})

function mapMetadataRows(items: DocumentMetadataItem[]) {
  return items.map((m) => ({
    ...m,
    dateValue: m.type === 'DATE' && m.value ? new Date(Number(m.value)) : null,
    boolValue: m.type === 'BOOLEAN' ? Boolean(m.value) : false,
    textValue: m.type !== 'DATE' && m.type !== 'BOOLEAN' && m.value != null ? String(m.value) : '',
  }))
}

async function initForm() {
  loading.value = true
  errorMsg.value = ''
  newFiles.value = []

  const rawOrphans = typeof route.query.files === 'string' ? route.query.files : ''
  orphanFileIds.value = rawOrphans ? rawOrphans.split(',').filter(Boolean) : []

  try {
    const [tags, metaDefs, vType, vCoverage, vRights] = await Promise.all([
      listTags().catch(() => [] as TagItem[]),
      listMetadataDefs().catch(() => []),
      listVocabulary('type').catch(() => [] as string[]),
      listVocabulary('coverage').catch(() => [] as string[]),
      listVocabulary('rights').catch(() => [] as string[]),
    ])
    availableTags.value = tags
    vocabType.value = vType
    vocabCoverage.value = vCoverage
    vocabRights.value = vRights

    if (isEdit.value) {
      const doc = await getDocument(docId.value)
      form.title = doc.title || ''
      form.description = doc.description || ''
      form.create_date = doc.create_date ? new Date(doc.create_date) : new Date()
      form.language = doc.language || appStore.info?.default_language || 'eng'
      form.tagIds = (doc.tags || []).map((tg) => tg.id)
      form.allow_download = Boolean(doc.allow_download)
      form.subject = doc.subject || ''
      form.identifier = doc.identifier || ''
      form.publisher = doc.publisher || ''
      form.format = doc.format || ''
      form.source = doc.source || ''
      form.type = doc.type || ''
      form.coverage = doc.coverage || ''
      form.rights = doc.rights || ''
      form.relations = (doc.relations || []).filter((r) => r.source !== false)
      form.metadata = mapMetadataRows(doc.metadata || [])

      if (doc.can_change_allow_download !== undefined) {
        canEditAllowDownload.value = Boolean(doc.can_change_allow_download)
      } else {
        canEditAllowDownload.value =
          authStore.isAdmin || authStore.user?.username === doc.creator
      }
      loadedDownloadBlockedByTag.value = Boolean(doc.download_blocked_by_tag)
      loadedBlockingTagNames.value = Array.isArray(doc.download_blocking_tag_names)
        ? doc.download_blocking_tag_names
        : []
      loadedBlockedTagIds.value = (doc.tags || [])
        .filter((tg) => Boolean(tg.effective_block_download))
        .map((tg) => tg.id)
      showAdditional.value = Boolean(
        form.subject || form.identifier || form.publisher || form.format || form.source
        || form.type || form.coverage || form.rights || form.relations.length > 0,
      )
    } else {
      form.title = ''
      form.description = ''
      form.create_date = new Date()
      form.language = appStore.info?.default_language || 'eng'
      form.tagIds = []
      form.allow_download = false
      form.subject = ''
      form.identifier = ''
      form.publisher = ''
      form.format = ''
      form.source = ''
      form.type = ''
      form.coverage = ''
      form.rights = ''
      form.relations = []
      form.metadata = mapMetadataRows(metaDefs)
      canEditAllowDownload.value = true
      loadedDownloadBlockedByTag.value = false
      loadedBlockingTagNames.value = []
      loadedBlockedTagIds.value = []

      const presetTagId = typeof route.query.tagId === 'string' ? route.query.tagId : ''
      if (presetTagId) {
        const matched = selectableTags.value.find((tg) => tg.id === presetTagId)
        if (matched) form.tagIds = [matched.id]
      }
    }
  } catch (err) {
    errorMsg.value = extractApiError(err).message
  } finally {
    loading.value = false
  }
}

watch(docId, () => {
  initForm()
})

onMounted(() => {
  initForm()
})

function onPickFiles(ev: Event) {
  const input = ev.target as HTMLInputElement
  if (input.files?.length) {
    newFiles.value.push(...Array.from(input.files))
    input.value = ''
  }
}

function removeQueuedFile(index: number) {
  newFiles.value.splice(index, 1)
}

async function searchRelations(event: { query: string }) {
  try {
    const res = await listDocuments({
      limit: 10,
      sort_column: 1,
      asc: true,
      search: event.query || '',
    })
    const existingIds = new Set([docId.value, ...form.relations.map((r) => r.id)])
    relationSuggestions.value = res.documents
      .filter((d) => !existingIds.has(d.id))
      .map((d) => ({ id: d.id, title: d.title, source: true }))
  } catch {
    relationSuggestions.value = []
  }
}

function addRelation(event: { value: DocumentRelationRef }) {
  if (!form.relations.some((r) => r.id === event.value.id)) {
    form.relations.push({ ...event.value, source: true })
  }
  relationSearchInput.value = null
}

function removeRelation(id: string) {
  form.relations = form.relations.filter((r) => r.id !== id)
}

async function save() {
  if (!form.title.trim()) return
  saving.value = true
  errorMsg.value = ''
  uploadProgress.value = 0

  const metadataIds: string[] = []
  const metadataValues: string[] = []
  for (const m of form.metadata) {
    if (m.type === 'DATE') {
      if (m.dateValue) {
        metadataIds.push(m.id)
        metadataValues.push(String(m.dateValue.getTime()))
      }
    } else if (m.type === 'BOOLEAN') {
      metadataIds.push(m.id)
      metadataValues.push(String(Boolean(m.boolValue)))
    } else if (m.textValue !== undefined && m.textValue !== '') {
      metadataIds.push(m.id)
      metadataValues.push(m.textValue)
    }
  }

  const payload = {
    title: form.title.trim(),
    description: form.description || undefined,
    create_date: form.create_date ? form.create_date.getTime() : undefined,
    language: form.language,
    tags: form.tagIds,
    relations: form.relations.map((r) => r.id),
    allow_download: form.allow_download,
    subject: form.subject || undefined,
    identifier: form.identifier || undefined,
    publisher: form.publisher || undefined,
    format: form.format || undefined,
    source: form.source || undefined,
    type: form.type || undefined,
    coverage: form.coverage || undefined,
    rights: form.rights || undefined,
    metadata_id: metadataIds,
    metadata_value: metadataValues,
  }

  try {
    const res = isEdit.value
      ? await updateDocument(docId.value, payload)
      : await createDocument(payload)
    const targetId = res.id || docId.value

    // Upload newly queued files
    const fileErrors: string[] = []
    for (let i = 0; i < newFiles.value.length; i++) {
      const f = newFiles.value[i]
      try {
        await uploadFile(f, {
          documentId: targetId,
          onProgress: (pct) => {
            uploadProgress.value = Math.round(((i + pct / 100) / newFiles.value.length) * 100)
          },
        })
      } catch (err) {
        fileErrors.push(`${f.name}: ${extractApiError(err).message}`)
      }
    }

    // Attach orphan files
    for (const fileId of orphanFileIds.value) {
      try {
        await attachFileToDocument(fileId, targetId)
      } catch (err) {
        fileErrors.push(extractApiError(err).message)
      }
    }

    if (fileErrors.length > 0) {
      toast.add({
        severity: 'warn',
        summary: isEdit.value
          ? t('document.edit.document_edited_with_errors')
          : t('document.edit.document_added_with_errors'),
        detail: fileErrors.join('; '),
        life: 6000,
      })
    }

    await authStore.refreshUser()
    refreshList?.()
    if (isTagAdminContext.value) {
      await tagCtx?.notifyDocumentTagsUpdated({
        documentId: targetId,
        tagIds: [...form.tagIds],
        isNew: !isEdit.value,
      })
      const query: Record<string, string> = {}
      if (typeof route.query.focus === 'string' && route.query.focus) {
        query.focus = route.query.focus
      }
      router.push({
        name: 'tagadmin-doc-view-tab',
        params: { id: targetId, tab: 'content' },
        query,
      })
    } else {
      router.push({ name: 'document-view', params: { id: targetId } })
    }
  } catch (err) {
    errorMsg.value = extractApiError(err).message
  } finally {
    saving.value = false
  }
}

function cancel() {
  if (isTagAdminContext.value) {
    const query: Record<string, string> = {}
    if (typeof route.query.focus === 'string' && route.query.focus) {
      query.focus = route.query.focus
    }
    if (isEdit.value) {
      router.push({
        name: 'tagadmin-doc-view-tab',
        params: { id: docId.value, tab: 'content' },
        query,
      })
    } else {
      router.push({ name: 'tagadmin', query })
    }
    return
  }
  if (isEdit.value) {
    router.push({ name: 'document-view', params: { id: docId.value } })
  } else {
    router.push({ name: 'document-default' })
  }
}
</script>

<template>
  <div class="edit-card" data-testid="document-edit-view">
    <div class="edit-header">
      <h2>
        <i :class="isEdit ? 'pi pi-pencil' : 'pi pi-file-plus'" />
        {{ isEdit ? t('edit') : t('document.add_document') }}
      </h2>
    </div>

    <div v-if="loading" class="loading-box">
      <i class="pi pi-spin pi-spinner" /> {{ t('loading') }}
    </div>

    <form v-else class="edit-form" @submit.prevent="save">
      <Message v-if="errorMsg" severity="error" :closable="false">{{ errorMsg }}</Message>

      <div class="section-title">{{ t('document.edit.primary_metadata') }}</div>

      <div class="field-row">
        <label for="docTitle">{{ t('document.title') }} *</label>
        <InputText
          id="docTitle"
          v-model="form.title"
          maxlength="100"
          required
          :placeholder="t('document.edit.title_placeholder')"
          :disabled="saving"
          data-testid="doc-edit-title"
        />
      </div>

      <div class="field-row">
        <label for="docDesc">{{ t('document.description') }}</label>
        <Textarea
          id="docDesc"
          v-model="form.description"
          rows="4"
          auto-resize
          maxlength="4000"
          :placeholder="t('document.edit.description_placeholder')"
          :disabled="saving"
          data-testid="doc-edit-description"
        />
      </div>

      <div class="field-grid-2">
        <div class="field-row">
          <label for="docDate">{{ t('document.creation_date') }}</label>
          <DatePicker
            id="docDate"
            v-model="form.create_date"
            date-format="yy-mm-dd"
            show-icon
            :disabled="saving"
          />
        </div>

        <div class="field-row">
          <label for="docLang">{{ t('document.language') }}</label>
          <Select
            id="docLang"
            v-model="form.language"
            :options="ACCEPTED_LANGUAGES"
            option-label="label"
            option-value="key"
            filter
            :disabled="saving"
          />
        </div>
      </div>

      <div class="field-row">
        <label>{{ t('document.tags') }}</label>
        <MultiSelect
          v-model="form.tagIds"
          :options="selectableTags"
          option-label="displayName"
          option-value="id"
          filter
          display="chip"
          :placeholder="t('document.tags')"
          :disabled="saving"
          data-testid="doc-edit-tags"
        >
          <template #option="{ option }">
            <span class="doc-tag-option">
              <i
                v-if="option.personal_root"
                class="pi pi-home"
                :style="{ color: option.color || '#0f766e' }"
              />
              <i
                v-if="option.personal_root || option.is_personal"
                class="pi pi-lock"
                :style="{ color: option.color || '#0f766e', fontSize: '0.8em' }"
              />
              <span
                v-else
                class="doc-tag-dot"
                :style="{ backgroundColor: option.color || '#3a87ad' }"
              />
              <span>{{ option.displayName }}</span>
            </span>
          </template>
        </MultiSelect>
      </div>

      <!-- Download Permission Toggle -->
      <div class="field-row">
        <label>{{ t('document.edit.allow_download') }}</label>
        <div class="allow-dl-box">
          <Checkbox
            v-model="form.allow_download"
            input-id="docAllowDownload"
            binary
            :disabled="saving || !canEditAllowDownload || isDownloadBlockedByTag"
            data-testid="doc-edit-allow-download-checkbox"
          />
          <div>
            <label for="docAllowDownload" class="allow-dl-label">
              {{ t('document.edit.allow_download_desc') }}
            </label>
            <div class="allow-dl-help">{{ t('document.edit.allow_download_help') }}</div>
            <div
              v-if="isDownloadBlockedByTag"
              class="allow-dl-help"
              style="color: #d97706; font-weight: 500; margin-top: 4px;"
              data-testid="doc-edit-block-download-notice"
            >
              <i class="pi pi-lock" style="margin-right: 4px;" />
              {{
                visibleBlockingTagNames.length > 0
                  ? t('document.edit.allow_download_blocked_by_tags', { tags: visibleBlockingTagNames.join('、') })
                  : t('document.edit.allow_download_blocked_by_tag_generic')
              }}
            </div>
          </div>
        </div>
      </div>

      <!-- Custom Metadata -->
      <template v-if="form.metadata.length > 0">
        <div v-for="m in form.metadata" :key="m.id" class="field-row">
          <label>{{ m.name }}</label>
          <DatePicker v-if="m.type === 'DATE'" v-model="m.dateValue" date-format="yy-mm-dd" show-button-bar :disabled="saving" />
          <label v-else-if="m.type === 'BOOLEAN'" class="inline-check">
            <Checkbox v-model="m.boolValue" binary :disabled="saving" />
            <span>{{ m.boolValue ? t('yes') : t('no') }}</span>
          </label>
          <InputText
            v-else
            v-model="m.textValue"
            :type="m.type === 'INTEGER' || m.type === 'FLOAT' ? 'number' : 'text'"
            :step="m.type === 'FLOAT' ? 'any' : undefined"
            :disabled="saving"
          />
        </div>
      </template>

      <!-- New Files Upload -->
      <div class="field-row">
        <label>{{ t('document.edit.new_files') }}</label>
        <div class="file-picker-row">
          <input
            ref="fileInputRef"
            type="file"
            multiple
            style="display: none;"
            @change="onPickFiles"
          />
          <Button
            type="button"
            :label="t('document.default.add_files')"
            icon="pi pi-paperclip"
            severity="secondary"
            outlined
            size="small"
            :disabled="saving"
            @click="fileInputRef?.click()"
          />
          <span v-if="orphanFileIds.length > 0" class="orphan-hint">
            {{ t('document.edit.orphan_files', { count: orphanFileIds.length }) }}
          </span>
        </div>
        <div v-if="newFiles.length > 0" class="queued-files">
          <div v-for="(f, idx) in newFiles" :key="`${f.name}-${idx}`" class="queued-file-chip">
            <i class="pi pi-file" />
            <span>{{ f.name }}</span>
            <button type="button" class="remove-chip" @click="removeQueuedFile(idx)">
              <i class="pi pi-times" />
            </button>
          </div>
        </div>
      </div>

      <!-- Additional Metadata (Collapsible) -->
      <div class="additional-toggle">
        <Button
          type="button"
          :label="t('document.edit.additional_metadata')"
          :icon="showAdditional ? 'pi pi-chevron-down' : 'pi pi-chevron-right'"
          severity="secondary"
          text
          size="small"
          @click="showAdditional = !showAdditional"
        />
      </div>

      <div v-if="showAdditional" class="additional-box">
        <div class="field-grid-2">
          <div class="field-row">
            <label>{{ t('document.subject') }}</label>
            <InputText v-model="form.subject" maxlength="500" :placeholder="t('document.edit.subject_placeholder')" :disabled="saving" />
          </div>
          <div class="field-row">
            <label>{{ t('document.identifier') }}</label>
            <InputText v-model="form.identifier" maxlength="500" :placeholder="t('document.edit.identifier_placeholder')" :disabled="saving" />
          </div>
          <div class="field-row">
            <label>{{ t('document.publisher') }}</label>
            <InputText v-model="form.publisher" maxlength="500" :placeholder="t('document.edit.publisher_placeholder')" :disabled="saving" />
          </div>
          <div class="field-row">
            <label>{{ t('document.format') }}</label>
            <InputText v-model="form.format" maxlength="500" :placeholder="t('document.edit.format_placeholder')" :disabled="saving" />
          </div>
          <div class="field-row">
            <label>{{ t('document.source') }}</label>
            <InputText v-model="form.source" maxlength="500" :placeholder="t('document.edit.source_placeholder')" :disabled="saving" />
          </div>
          <div class="field-row">
            <label>{{ t('document.type') }}</label>
            <Select v-model="form.type" :options="vocabType" editable show-clear :disabled="saving" />
          </div>
          <div class="field-row">
            <label>{{ t('document.coverage') }}</label>
            <Select v-model="form.coverage" :options="vocabCoverage" editable show-clear :disabled="saving" />
          </div>
          <div class="field-row">
            <label>{{ t('document.rights') }}</label>
            <Select v-model="form.rights" :options="vocabRights" editable show-clear :disabled="saving" />
          </div>
        </div>

        <div class="field-row">
          <label>{{ t('document.relations') }}</label>
          <AutoComplete
            v-model="relationSearchInput"
            :suggestions="relationSuggestions"
            option-label="title"
            :placeholder="t('document.search')"
            :disabled="saving"
            @complete="searchRelations"
            @item-select="addRelation"
          />
          <div v-if="form.relations.length > 0" class="queued-files">
            <div v-for="rel in form.relations" :key="rel.id" class="queued-file-chip">
              <i class="pi pi-link" />
              <span>{{ rel.title }}</span>
              <button type="button" class="remove-chip" @click="removeRelation(rel.id)">
                <i class="pi pi-times" />
              </button>
            </div>
          </div>
        </div>
      </div>

      <ProgressBar v-if="saving && newFiles.length > 0" :value="uploadProgress" style="height: 8px;" />

      <div class="form-actions">
        <Button
          type="submit"
          :label="t('save')"
          icon="pi pi-save"
          :loading="saving"
          :disabled="!form.title.trim() || saving"
          data-testid="doc-edit-save"
        />
        <Button type="button" :label="t('cancel')" severity="secondary" outlined :disabled="saving" @click="cancel" />
      </div>
    </form>
  </div>
</template>

<style scoped>
.edit-card {
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border-color);
  border-radius: 10px;
  padding: 20px;
}

.edit-header h2 {
  margin: 0 0 16px;
  font-size: 1.2rem;
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.loading-box {
  padding: 32px;
  text-align: center;
  color: var(--fbv-text-muted);
}

.edit-form {
  display: flex;
  flex-direction: column;
  gap: 14px;
  max-width: 960px;
}

.section-title {
  font-weight: 600;
  font-size: 0.95rem;
  padding-bottom: 6px;
  border-bottom: 1px solid var(--fbv-border-color);
}

.field-row {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.field-row > label {
  font-size: 0.88rem;
  font-weight: 600;
}

.field-grid-2 {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.allow-dl-box {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--fbv-surface-subtle);
  border: 1px solid var(--fbv-border-color);
}

.allow-dl-label {
  font-weight: 500;
  cursor: pointer;
}

.allow-dl-help {
  font-size: 0.8rem;
  color: var(--fbv-text-muted);
  margin-top: 2px;
}

.inline-check {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
}

.file-picker-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.orphan-hint {
  font-size: 0.85rem;
  color: var(--p-primary-color);
}

.queued-files {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 4px;
}

.queued-file-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: 999px;
  background: var(--fbv-surface-subtle);
  border: 1px solid var(--fbv-border-color);
  font-size: 0.82rem;
}

.remove-chip {
  border: none;
  background: transparent;
  cursor: pointer;
  color: var(--fbv-text-muted);
  padding: 0;
}

.additional-box {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 14px;
  border-radius: 8px;
  background: var(--fbv-surface-subtle);
  border: 1px solid var(--fbv-border-color);
}

.form-actions {
  display: flex;
  justify-content: flex-start;
  gap: 8px;
  padding-top: 10px;
  border-top: 1px solid var(--fbv-border-color);
}

.doc-tag-option {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.doc-tag-dot {
  width: 9px;
  height: 9px;
  border-radius: 50%;
  flex-shrink: 0;
}

@media (max-width: 720px) {
  .field-grid-2 {
    grid-template-columns: 1fr;
  }
}
</style>

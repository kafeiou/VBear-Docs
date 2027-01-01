<script setup lang="ts">
import { computed, inject, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { useToast } from 'primevue/usetoast'
import { useConfirm } from 'primevue/useconfirm'
import DOMPurify from 'dompurify'
import Button from 'primevue/button'
import InputText from 'primevue/inputtext'
import InputNumber from 'primevue/inputnumber'
import Checkbox from 'primevue/checkbox'
import Message from 'primevue/message'
import Menu from 'primevue/menu'
import Tag from 'primevue/tag'
import {
  buildTagZipUrl,
  deleteTag,
  getTag,
  updateTag,
  type TagDetail,
} from '@/api/tag'
import type { DocumentAclItem } from '@/api/document'
import { extractApiError } from '@/api/client'
import {
  getTagBreadcrumb,
  getTagDisplayName,
  hasChildTags,
  validateTagName,
  wouldExceedMaxDepth,
} from '@/utils/tagTree'
import { useDirectoryStore } from '@/stores/directory'
import { TAG_ADMIN_CONTEXT_KEY } from '@/composables/useTagAdminContext'
import TagParentPicker from '@/components/TagParentPicker.vue'
import TagColorPicker from '@/components/TagColorPicker.vue'
import AclEdit from '@/components/AclEdit.vue'
import EmailNotifyDialog from '@/components/EmailNotifyDialog.vue'
import { useAuthStore } from '@/stores/auth'

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const toast = useToast()
const confirm = useConfirm()
const directory = useDirectoryStore()
const authStore = useAuthStore()
const notifyDialogOpen = ref(false)
const tagCtx = inject(TAG_ADMIN_CONTEXT_KEY, null)

const tagId = computed(() => String(route.params.id || ''))
const loading = ref(false)
const saving = ref(false)
const loadError = ref<string | null>(null)
const tag = ref<TagDetail | null>(null)
const originalInheritAcl = ref<boolean>(true)

const form = reactive({
  name: '',
  color: '#3a87ad',
  description: '',
  parent: '',
  order: null as number | null,
  inherit_acl: true,
  hidden: false,
  block_download: false,
})

const zipMenuRef = ref<InstanceType<typeof Menu> | null>(null)

const allTags = computed(() => tagCtx?.tags.value ?? [])

const personalSpaceLabel = computed(() => t('tag.personal_space.name'))

const displayTagName = computed(() =>
  getTagDisplayName(tag.value, personalSpaceLabel.value),
)

const isPersonalRoot = computed(() => Boolean(tag.value?.personal_root))
const isPersonalTag = computed(() => Boolean(tag.value?.personal_root || tag.value?.is_personal))
const canManageBlockDownload = computed(() => Boolean(tag.value?.can_manage_block_download))
const isStructureLockedByBlockDownload = computed(
  () => Boolean(tag.value?.effective_block_download) && !canManageBlockDownload.value,
)

const breadcrumb = computed(() =>
  tag.value ? getTagBreadcrumb(allTags.value, tag.value.id, personalSpaceLabel.value) : '',
)

const nameError = computed(() => {
  if (tag.value?.plugin_protected || isPersonalRoot.value) return null
  return validateTagName(form.name)
})

const isColorValid = computed(
  () => !form.color || /^#[0-9a-fA-F]{3,6}$/.test(form.color.trim()),
)

const isFormValid = computed(() => {
  if (!tag.value) return false
  if (nameError.value !== null) return false
  if (!isColorValid.value) return false
  if ((form.description || '').length > 200) return false
  if (!isPersonalRoot.value && isPersonalTag.value && !form.parent) return false
  if (!isPersonalRoot.value && wouldExceedMaxDepth(allTags.value, form.parent || null, tag.value.id)) return false
  return true
})

const zipMenuItems = computed(() => {
  const items = [
    {
      label: t('tag.browse.download_zip_latest'),
      icon: 'pi pi-file-export',
      command: () => {
        if (tag.value) window.open(buildTagZipUrl(tag.value.id, false), '_blank', 'noopener')
      },
    },
  ]
  if (tag.value?.writable) {
    items.push({
      label: t('tag.browse.download_zip_with_history'),
      icon: 'pi pi-history',
      command: () => {
        if (tag.value) window.open(buildTagZipUrl(tag.value.id, true), '_blank', 'noopener')
      },
    })
  }
  return items
})

const directAclInfoHtml = computed(() => {
  if (!tag.value) return ''
  const raw = t('tag.edit.info', { name: tag.value.name, color: tag.value.color || '#3a87ad' })
  const safeColor = /^#[0-9a-fA-F]{3,6}$/.test(tag.value.color || '')
    ? tag.value.color!
    : '#3a87ad'
  // Replace legacy AngularJS ng-style attribute with safe inline style
  const cleaned = raw.replace(
    /ng-style="[^"]*"/gi,
    `style="background-color: ${safeColor}; color: #fff;"`,
  )
  return DOMPurify.sanitize(cleaned)
})

function resolveSourceTagColor(sourceTagId?: string, fallback?: string): string {
  if (fallback) return fallback
  if (sourceTagId) {
    const found = allTags.value.find((item) => item.id === sourceTagId)
    if (found?.color) return found.color
  }
  return '#64748b'
}

async function loadTagDetails() {
  if (!tagId.value) return
  loading.value = true
  loadError.value = null
  try {
    const data = await getTag(tagId.value)
    tag.value = data
    form.name = data.name || ''
    form.color = data.color || '#3a87ad'
    form.description = data.description || ''
    form.parent = data.parent || ''
    form.order = data.order !== undefined && data.order !== null ? data.order : null
    form.inherit_acl = data.inherit_acl !== false
    form.hidden = Boolean(data.hidden)
    form.block_download = Boolean(data.block_download)
    originalInheritAcl.value = form.inherit_acl
  } catch (err) {
    tag.value = null
    loadError.value = extractApiError(err).message
  } finally {
    loading.value = false
  }
}

function onInheritAclToggle(checked: boolean) {
  if (checked && originalInheritAcl.value === false) {
    confirm.require({
      header: t('tag.edit.restore_inheritance_title'),
      message: t('tag.edit.restore_inheritance_confirm'),
      acceptLabel: t('ok'),
      rejectLabel: t('cancel'),
      accept: () => {
        form.inherit_acl = true
      },
      reject: () => {
        form.inherit_acl = false
      },
    })
  } else {
    form.inherit_acl = checked
  }
}

async function saveTag() {
  if (!tag.value || !isFormValid.value || saving.value) return
  saving.value = true
  try {
    if (isPersonalRoot.value) {
      await updateTag(tag.value.id, {
        color: form.color.trim() || '#0f766e',
        description: form.description || '',
      })
    } else if (isPersonalTag.value) {
      await updateTag(tag.value.id, {
        name: form.name.trim(),
        color: form.color.trim() || '#3a87ad',
        description: form.description || '',
        parent: form.parent || '',
        order: form.order,
        inherit_acl: true,
        hidden: false,
      })
    } else {
      await updateTag(tag.value.id, {
        name: tag.value.plugin_protected ? undefined : form.name.trim(),
        color: form.color.trim() || '#3a87ad',
        description: form.description || '',
        parent: form.parent || '',
        order: form.order,
        inherit_acl: form.inherit_acl,
        hidden: tag.value.plugin_protected ? undefined : form.hidden,
        block_download: canManageBlockDownload.value ? form.block_download : undefined,
      })
    }
    await tagCtx?.loadTags()
    await loadTagDetails()
    toast.add({ severity: 'success', summary: t('save'), life: 2500 })
  } catch (err) {
    const apiErr = extractApiError(err)
    if (apiErr.type === 'CircularReference') {
      toast.add({
        severity: 'error',
        summary: t('tag.edit.circular_reference_title'),
        detail: t('tag.edit.circular_reference_message'),
        life: 5000,
      })
    } else if (apiErr.type === 'ProtectedPluginTag') {
      toast.add({
        severity: 'error',
        summary: t('settings.monitoring.reindex_phase_ERROR'),
        detail: t('error.ProtectedPluginTag'),
        life: 5000,
      })
    } else {
      toast.add({
        severity: 'error',
        summary: t('settings.monitoring.reindex_phase_ERROR'),
        detail: apiErr.message || apiErr.type,
        life: 5000,
      })
    }
  } finally {
    saving.value = false
  }
}

function onDeleteTag() {
  if (!tag.value || tag.value.plugin_protected || tag.value.plugin_in_use || isPersonalRoot.value) return
  if (hasChildTags(allTags.value, tag.value.id)) {
    toast.add({
      severity: 'warn',
      summary: t('tag.edit.delete_has_children_title'),
      detail: t('tag.edit.delete_has_children_message'),
      life: 5000,
    })
    return
  }
  const target = tag.value
  confirm.require({
    header: t('tag.edit.delete_tag_title'),
    message: t('tag.edit.delete_tag_message'),
    icon: 'pi pi-exclamation-triangle',
    acceptLabel: t('delete'),
    rejectLabel: t('cancel'),
    acceptClass: 'p-button-danger',
    accept: async () => {
      try {
        await deleteTag(target.id)
        await tagCtx?.loadTags()
        const query: Record<string, string> = {}
        if (tagCtx?.focusRootId.value && tagCtx.focusRootId.value !== target.id) {
          query.focus = tagCtx.focusRootId.value
        }
        router.push({ name: 'tagadmin', query })
      } catch (err) {
        const apiErr = extractApiError(err)
        if (apiErr.type === 'TagHasChildren') {
          toast.add({
            severity: 'warn',
            summary: t('tag.edit.delete_has_children_title'),
            detail: t('tag.edit.delete_has_children_message'),
            life: 5000,
          })
        } else {
          toast.add({
            severity: 'error',
            summary: t('settings.monitoring.reindex_phase_ERROR'),
            detail: apiErr.message,
            life: 5000,
          })
        }
      }
    },
  })
}

function downloadLatestZip() {
  if (!tag.value) return
  window.open(buildTagZipUrl(tag.value.id, false), '_blank', 'noopener')
}

function onAclsUpdated(nextAcls: DocumentAclItem[]) {
  if (tag.value) {
    tag.value.acls = nextAcls
  }
}

watch(tagId, () => {
  loadTagDetails()
})

onMounted(() => {
  directory.ensureLoaded()
  loadTagDetails()
})
</script>

<template>
  <div class="tag-edit-view">
    <div v-if="loading" class="loading-box">
      <i class="pi pi-spin pi-spinner" style="font-size: 1.8rem" />
    </div>

    <Message v-else-if="loadError" severity="error" :closable="false">
      {{ loadError }}
    </Message>

    <template v-else-if="tag">
      <!-- Header bar with ZIP & Delete actions -->
      <div class="tag-edit-header">
        <div class="title-block">
          <h1 class="tag-title">
            <i :class="isPersonalRoot ? 'pi pi-home' : 'pi pi-tag'" :style="{ color: tag.color || '#3a87ad' }" />
            <span>{{ displayTagName }}</span>
          </h1>
          <div v-if="tag.parent" class="tag-breadcrumb">
            <i class="pi pi-sitemap" />
            <span>{{ breadcrumb }}</span>
          </div>
        </div>

        <div class="header-actions">
          <div class="zip-split">
            <Button
              type="button"
              size="small"
              severity="secondary"
              outlined
              class="zip-main"
              icon="pi pi-file-export"
              :label="t('tag.browse.download_zip')"
              :title="t('tag.browse.download_zip_tooltip')"
              @click="downloadLatestZip"
            />
            <Button
              v-if="tag.writable"
              type="button"
              size="small"
              severity="secondary"
              outlined
              class="zip-caret"
              icon="pi pi-chevron-down"
              @click="(e) => zipMenuRef?.toggle(e)"
            />
            <Menu v-if="tag.writable" ref="zipMenuRef" :model="zipMenuItems" popup />
          </div>

          <Button
            v-if="authStore.isAuthenticated && authStore.user?.username !== 'guest' && !isPersonalTag"
            type="button"
            size="small"
            severity="secondary"
            outlined
            icon="pi pi-envelope"
            :label="t('notify.button')"
            data-testid="tag-notify-btn"
            @click="notifyDialogOpen = true"
          />

          <Button
            v-if="tag.writable && !isPersonalRoot"
            type="button"
            size="small"
            severity="danger"
            icon="pi pi-trash"
            :label="t('delete')"
            :disabled="Boolean(tag.plugin_protected || tag.plugin_in_use || isStructureLockedByBlockDownload)"
            :title="
              tag.plugin_protected
                ? t('tag.edit.plugin_protected_delete_tooltip')
                : (tag.plugin_in_use
                    ? tag.plugin_ref_reason
                    : (isStructureLockedByBlockDownload ? t('tag.edit.block_download_admin_only') : ''))
            "
            @click="onDeleteTag"
          />
        </div>
      </div>

      <!-- Read-only summary card for non-writable users/guests -->
      <div v-if="!tag.writable" class="section-card">
        <p v-if="tag.description" class="readonly-desc">
          <i class="pi pi-info-circle" /> {{ tag.description }}
        </p>
        <p v-else class="readonly-desc muted">
          <i class="pi pi-tag" :style="{ color: tag.color || '#3a87ad' }" />
          {{ breadcrumb || tag.name }}
        </p>
      </div>

      <!-- Personal Space privacy notice banner -->
      <Message
        v-if="isPersonalTag"
        severity="info"
        :closable="false"
        data-testid="personal-tag-notice"
      >
        <i class="pi pi-lock" style="margin-right: 6px;" />
        <span>{{ isPersonalRoot ? t('tag.personal_space.root_banner') : t('tag.personal_space.private_banner') }}</span>
      </Message>

      <!-- Protected / Plugin-in-use banner -->
      <Message
        v-if="tag.plugin_protected || tag.plugin_in_use"
        severity="info"
        :closable="false"
      >
        <span v-if="tag.plugin_protected">
          {{ t('tag.edit.plugin_protected_banner') }}
        </span>
        <span v-else>
          {{ t('tag.edit.plugin_in_use_banner', { reason: tag.plugin_ref_reason }) }}
        </span>
      </Message>

      <!-- Edit Form -->
      <div v-if="tag.writable" class="section-card">
        <form class="edit-form" @submit.prevent="saveTag">
          <div class="form-row">
            <label class="form-label" for="tag-edit-name">{{ t('tag.edit.name') }}</label>
            <div class="form-control-col">
              <InputText
                v-if="isPersonalRoot"
                id="tag-edit-name"
                :model-value="displayTagName"
                fluid
                disabled
              />
              <InputText
                v-else
                id="tag-edit-name"
                v-model="form.name"
                maxlength="36"
                fluid
                :disabled="Boolean(tag.plugin_protected)"
                :invalid="nameError !== null"
              />
              <small v-if="nameError === 'space'" class="field-error">
                {{ t('validation.no_space') }}
              </small>
            </div>
          </div>

          <div class="form-row">
            <label class="form-label" for="tag-edit-color">{{ t('tag.edit.color') }}</label>
            <div class="form-control-col color-field">
              <TagColorPicker v-model="form.color" :title="t('tag.edit.color')" />
              <InputText
                id="tag-edit-color"
                v-model="form.color"
                maxlength="7"
                placeholder="#3a87ad"
                :invalid="!isColorValid"
              />
            </div>
          </div>

          <div class="form-row">
            <label class="form-label" for="tag-edit-desc">{{ t('tag.edit.description') }}</label>
            <div class="form-control-col">
              <InputText
                id="tag-edit-desc"
                v-model="form.description"
                maxlength="200"
                fluid
                :placeholder="t('tag.description_placeholder')"
              />
              <div class="char-counter">{{ (form.description || '').length }} / 200</div>
            </div>
          </div>

          <div v-if="!isPersonalRoot" class="form-row">
            <label class="form-label">{{ t('tag.edit.parent') }}</label>
            <div class="form-control-col">
              <TagParentPicker
                v-model="form.parent"
                :tags="allTags"
                :exclude-tag-id="tag.id"
                :personal-only="isPersonalTag"
                :public-only="!isPersonalTag"
                :disabled="isStructureLockedByBlockDownload"
              />
            </div>
          </div>

          <div v-if="!isPersonalRoot" class="form-row">
            <label class="form-label" for="tag-edit-order">{{ t('tag.edit.order') }}</label>
            <div class="form-control-col order-col">
              <InputNumber
                id="tag-edit-order"
                v-model="form.order"
                :min="0"
                :use-grouping="false"
                :placeholder="t('tag.edit.order_placeholder')"
                fluid
              />
              <small class="help-text">{{ t('tag.edit.order_help') }}</small>
            </div>
          </div>

          <div v-if="form.parent && !isPersonalTag" class="form-row">
            <span class="form-label" />
            <div class="form-control-col">
              <label class="check-label">
                <Checkbox
                  :model-value="form.inherit_acl"
                  binary
                  :disabled="isStructureLockedByBlockDownload && form.inherit_acl"
                  @update:model-value="(val) => onInheritAclToggle(Boolean(val))"
                />
                <strong>{{ t('tag.edit.inherit_acl') }}</strong>
              </label>
              <small class="help-text">{{ t('tag.edit.inherit_acl_help') }}</small>
            </div>
          </div>

          <div v-if="!isPersonalTag" class="form-row">
            <span class="form-label" />
            <div class="form-control-col">
              <label class="check-label">
                <Checkbox
                  v-model="form.hidden"
                  binary
                  :disabled="Boolean(tag.plugin_protected)"
                />
                <strong>{{ t('tag.hidden_label') }}</strong>
              </label>
            </div>
          </div>

          <div v-if="!isPersonalTag" class="form-row" data-testid="tag-edit-block-download-row">
            <span class="form-label" />
            <div class="form-control-col">
              <label class="check-label">
                <Checkbox
                  v-model="form.block_download"
                  binary
                  :disabled="!canManageBlockDownload"
                  data-testid="tag-edit-block-download-checkbox"
                />
                <strong>{{ t('tag.edit.block_download') }}</strong>
              </label>
              <small class="help-text">{{ t('tag.edit.block_download_help') }}</small>
              <small
                v-if="tag.effective_block_download && !form.block_download && form.inherit_acl"
                class="help-text"
                style="color: #d97706; font-weight: 500;"
                data-testid="tag-edit-block-download-inherited"
              >
                <i class="pi pi-lock" style="margin-right: 4px;" />
                {{
                  tag.block_download_inherited_from
                    ? t('tag.edit.block_download_inherited_from', { tag: tag.block_download_inherited_from })
                    : t('tag.edit.block_download_inherited_generic')
                }}
              </small>
              <small
                v-if="!canManageBlockDownload"
                class="help-text"
                style="opacity: 0.8;"
              >
                {{ t('tag.edit.block_download_admin_only') }}
              </small>
            </div>
          </div>

          <div class="form-row">
            <span class="form-label" />
            <div class="form-control-col">
              <Button
                type="submit"
                icon="pi pi-pencil"
                :label="t('save')"
                :disabled="!isFormValid"
                :loading="saving"
              />
            </div>
          </div>
        </form>
      </div>

      <!-- Permissions Card (hidden on private personal space tags) -->
      <div v-if="tag.writable && !isPersonalTag" class="section-card">
        <div v-if="tag.parent && tag.inherit_acl" class="inherited-block">
          <h3 class="section-subtitle">{{ t('tag.edit.inherited_acls_title') }}</h3>
          <p class="help-text">{{ t('tag.edit.inherited_acls_help') }}</p>

          <table
            v-if="tag.inherited_acls && tag.inherited_acls.length > 0"
            class="acl-table"
          >
            <thead>
              <tr>
                <th>{{ t('acl.target') }}</th>
                <th>{{ t('acl.perm') }}</th>
                <th>{{ t('acl.source') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="(acl, idx) in tag.inherited_acls"
                :key="`${acl.id}-${acl.perm}-${idx}`"
              >
                <td>
                  <span
                    class="acl-target"
                    :title="acl.type === 'USER' ? directory.getUserTooltip(acl.name || acl.id) : ''"
                  >
                    <i :class="acl.type === 'USER' ? 'pi pi-user' : 'pi pi-users'" />
                    {{ acl.type === 'USER' ? directory.formatUserDisplay(acl.name || acl.id) : (acl.name || acl.id) }}
                  </span>
                </td>
                <td>
                  <Tag
                    :value="t(`acl.${acl.perm}`)"
                    :severity="acl.perm === 'WRITE' ? 'success' : 'info'"
                  />
                </td>
                <td>
                  <span
                    class="source-tag-badge"
                    :style="{ backgroundColor: resolveSourceTagColor(acl.source_tag_id, acl.source_color) }"
                  >
                    <i class="pi pi-tag" />
                    {{ acl.source_tag_name || acl.source_name || acl.source_tag_id }}
                  </span>
                </td>
              </tr>
            </tbody>
          </table>
          <p v-else class="help-text">{{ t('tag.edit.no_inherited_acls') }}</p>

          <hr class="section-divider" />
        </div>

        <h3 class="section-subtitle">{{ t('tag.edit.direct_acls_title') }}</h3>
        <p class="fbv-i18n-html direct-acl-info" v-html="directAclInfoHtml" />

        <AclEdit
          :source-id="tag.id"
          :acls="tag.acls || []"
          :writable="Boolean(tag.writable)"
          :creator="tag.creator"
          @updated="onAclsUpdated"
        />
      </div>
    </template>

    <EmailNotifyDialog
      v-if="tag"
      v-model:visible="notifyDialogOpen"
      target-type="TAG"
      :target-id="tag.id"
      :target-name="tag.name"
    />
  </div>
</template>

<style scoped>
.tag-edit-view {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.loading-box {
  text-align: center;
  padding: 40px;
  color: var(--fbv-text-muted);
}

.tag-edit-header {
  display: flex;
  align-items: flex-start;
  justify-content: flex-start;
  gap: 16px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--fbv-border);
  flex-wrap: wrap;
}

.title-block {
  min-width: 0;
}

.tag-title {
  margin: 0;
  font-size: 1.5rem;
  font-weight: 700;
  display: flex;
  align-items: center;
  gap: 8px;
}

.tag-breadcrumb {
  margin-top: 4px;
  font-size: 0.84rem;
  color: var(--fbv-text-muted);
  display: flex;
  align-items: center;
  gap: 6px;
}

.header-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.zip-split {
  display: flex;
}

.zip-main {
  border-top-right-radius: 0;
  border-bottom-right-radius: 0;
}

.zip-caret {
  border-top-left-radius: 0;
  border-bottom-left-radius: 0;
  border-left: 0;
  padding-left: 8px;
  padding-right: 8px;
}

.section-card {
  background: var(--fbv-surface);
  border: 1px solid var(--fbv-border);
  border-radius: 8px;
  padding: 18px 20px;
}

.readonly-desc {
  margin: 0;
  display: flex;
  align-items: center;
  gap: 8px;
}

.readonly-desc.muted {
  color: var(--fbv-text-muted);
}

.edit-form {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.form-row {
  display: grid;
  grid-template-columns: 120px minmax(0, 1fr);
  gap: 12px;
  align-items: start;
}

.form-label {
  text-align: right;
  font-weight: 600;
  font-size: 0.9rem;
  padding-top: 7px;
  color: var(--fbv-text);
}

.form-control-col {
  min-width: 0;
  max-width: 640px;
}

.order-col {
  max-width: 240px;
}

.color-field {
  display: flex;
  align-items: stretch;
  gap: 8px;
  max-width: 260px;
}

.color-field :deep(.p-inputtext) {
  flex: 1;
  min-width: 0;
}

.color-swatch {
  width: 40px;
  border-radius: 6px;
  border: 1px solid var(--fbv-border);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  color: #ffffff;
  text-shadow: 0 0 2px rgba(0, 0, 0, 0.7);
  cursor: pointer;
  position: relative;
  overflow: hidden;
  flex-shrink: 0;
}

.color-native {
  position: absolute;
  inset: 0;
  opacity: 0;
  cursor: pointer;
  width: 100%;
  height: 100%;
}

.char-counter {
  text-align: right;
  font-size: 0.78rem;
  color: var(--fbv-text-muted);
  margin-top: 3px;
}

.field-error {
  color: #dc2626;
  font-size: 0.78rem;
  display: block;
  margin-top: 3px;
}

.check-label {
  display: flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
  font-size: 0.9rem;
}

.help-text {
  display: block;
  font-size: 0.82rem;
  color: var(--fbv-text-muted);
  margin: 4px 0 0;
  line-height: 1.5;
}

.section-subtitle {
  margin: 0 0 6px;
  font-size: 1.05rem;
  font-weight: 700;
}

.direct-acl-info {
  margin: 4px 0 12px;
  font-size: 0.9rem;
}

.acl-table {
  width: 100%;
  border-collapse: collapse;
  margin-top: 10px;
  font-size: 0.88rem;
}

.acl-table th,
.acl-table td {
  padding: 8px 10px;
  border-bottom: 1px solid var(--fbv-border);
  text-align: left;
}

.acl-table th {
  font-weight: 600;
  background: var(--fbv-surface-alt);
}

.acl-target {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.source-tag-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 8px;
  border-radius: 4px;
  color: #ffffff;
  font-size: 0.8rem;
  font-weight: 600;
}

.section-divider {
  border: 0;
  border-top: 1px solid var(--fbv-border);
  margin: 16px 0;
}

@media (max-width: 640px) {
  .form-row {
    grid-template-columns: 1fr;
    gap: 4px;
  }

  .form-label {
    text-align: left;
    padding-top: 0;
  }
}
</style>

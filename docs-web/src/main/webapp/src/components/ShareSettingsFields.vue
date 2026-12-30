<script setup lang="ts">
import { computed, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import Button from 'primevue/button'
import Checkbox from 'primevue/checkbox'
import InputNumber from 'primevue/inputnumber'
import InputText from 'primevue/inputtext'
import Message from 'primevue/message'

export interface ShareSettingsFormModel {
  name: string
  allow_export: boolean
  allow_upload: boolean
  upload_only: boolean
  require_uploader_name: boolean
  expire_date_local: string
  max_upload_count: number | null
}

const props = withDefaults(
  defineProps<{
    modelValue: ShareSettingsFormModel
    currentFileCount?: number
    downloadBlockedByTag?: boolean
  }>(),
  {
    currentFileCount: undefined,
    downloadBlockedByTag: false,
  },
)

const { t } = useI18n()

const form = computed(() => props.modelValue)

// Cross-flag invariants:
// 1. Turning on upload_only forces allow_upload=true and allow_export=false.
// 2. Turning off allow_upload forces upload_only=false and require_uploader_name=false.
watch(
  () => form.value.upload_only,
  (isUploadOnly) => {
    if (isUploadOnly) {
      form.value.allow_upload = true
      form.value.allow_export = false
    }
  },
)

watch(
  () => form.value.allow_upload,
  (canUpload) => {
    if (!canUpload) {
      form.value.upload_only = false
      form.value.require_uploader_name = false
    }
  },
)

watch(
  () => props.downloadBlockedByTag,
  (blocked) => {
    if (blocked) {
      form.value.allow_export = false
    }
  },
  { immediate: true },
)

const capAlreadyReached = computed(() => {
  if (!form.value.allow_upload) return false
  if (props.currentFileCount === undefined || form.value.max_upload_count == null) return false
  return form.value.max_upload_count <= props.currentFileCount
})

function formatLocalDatetime(d: Date): string {
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`
}

function applyExpirePreset(days: number) {
  const target = new Date(Date.now() + days * 24 * 60 * 60 * 1000)
  form.value.expire_date_local = formatLocalDatetime(target)
}

function clearExpireDate() {
  form.value.expire_date_local = ''
}
</script>

<template>
  <div class="share-fields" data-testid="share-settings-fields">
    <div class="field-group">
      <label class="field-label">{{ t('document.share.name_label') }}</label>
      <InputText
        v-model="form.name"
        :maxlength="36"
        :placeholder="t('document.share.name_placeholder')"
        fluid
        data-testid="share-field-name"
      />
    </div>

    <label class="check-row" :class="{ disabled: form.upload_only || props.downloadBlockedByTag }">
      <Checkbox
        v-model="form.allow_export"
        binary
        :disabled="form.upload_only || props.downloadBlockedByTag"
        input-id="share-allow-export"
        data-testid="share-field-allow-export"
      />
      <div class="check-text">
        <div class="check-title">{{ t('document.share.allow_export') }}</div>
        <div class="field-help">
          {{
            props.downloadBlockedByTag
              ? t('document.share.export_disabled_by_tag_block')
              : (form.upload_only
                  ? t('document.share.export_disabled_by_upload_only')
                  : t('document.share.allow_export_help'))
          }}
        </div>
      </div>
    </label>

    <label class="check-row">
      <Checkbox
        v-model="form.allow_upload"
        binary
        input-id="share-allow-upload"
        data-testid="share-field-allow-upload"
      />
      <div class="check-text">
        <div class="check-title">{{ t('document.share.allow_upload') }}</div>
        <div class="field-help">{{ t('document.share.allow_upload_help') }}</div>
      </div>
    </label>

    <div v-if="form.allow_upload" class="upload-sub-box" data-testid="share-upload-sub-options">
      <label class="check-row">
        <Checkbox
          v-model="form.upload_only"
          binary
          input-id="share-upload-only"
          data-testid="share-field-upload-only"
        />
        <div class="check-text">
          <div class="check-title">{{ t('document.share.upload_only') }}</div>
          <div class="field-help">{{ t('document.share.upload_only_help') }}</div>
        </div>
      </label>

      <label class="check-row">
        <Checkbox
          v-model="form.require_uploader_name"
          binary
          input-id="share-require-name"
          data-testid="share-field-require-name"
        />
        <div class="check-text">
          <div class="check-title">{{ t('document.share.require_uploader_name') }}</div>
          <div class="field-help">{{ t('document.share.require_uploader_name_help') }}</div>
        </div>
      </label>

      <div class="field-group">
        <label class="field-label">{{ t('document.share.max_upload_count') }}</label>
        <div class="cap-input-row">
          <InputNumber
            v-model="form.max_upload_count"
            :min="1"
            :max="10000"
            :use-grouping="false"
            show-buttons
            :placeholder="t('document.share.max_upload_count')"
            input-id="share-max-upload-count"
            data-testid="share-field-max-upload-count"
          />
          <Button
            v-if="form.max_upload_count != null"
            :label="t('document.share.clear')"
            size="small"
            severity="secondary"
            outlined
            @click="form.max_upload_count = null"
          />
        </div>
        <div class="field-help">
          {{ t('document.share.max_upload_count_help') }}
          <span v-if="currentFileCount !== undefined" class="current-count-pill">
            {{ t('document.share.current_file_count_hint', { count: currentFileCount }) }}
          </span>
        </div>
        <Message v-if="capAlreadyReached" severity="warn" :closable="false" class="cap-warn">
          {{
            t('document.share.max_upload_count_reached_warn', {
              count: currentFileCount,
              max: form.max_upload_count,
            })
          }}
        </Message>
      </div>
    </div>

    <div class="field-group">
      <label class="field-label">{{ t('document.share.expire_date') }}</label>
      <div class="expire-row">
        <input
          v-model="form.expire_date_local"
          type="datetime-local"
          class="p-inputtext p-component expire-input"
          data-testid="share-field-expire-date"
        />
        <Button
          v-if="form.expire_date_local"
          :label="t('document.share.clear')"
          size="small"
          severity="secondary"
          outlined
          data-testid="share-field-expire-clear"
          @click="clearExpireDate"
        />
      </div>
      <div class="preset-row">
        <Button
          :label="t('document.share.expire_preset_1d')"
          size="small"
          severity="secondary"
          outlined
          @click="applyExpirePreset(1)"
        />
        <Button
          :label="t('document.share.expire_preset_7d')"
          size="small"
          severity="secondary"
          outlined
          @click="applyExpirePreset(7)"
        />
        <Button
          :label="t('document.share.expire_preset_30d')"
          size="small"
          severity="secondary"
          outlined
          @click="applyExpirePreset(30)"
        />
      </div>
      <div class="field-help">{{ t('document.share.expire_date_help') }}</div>
    </div>
  </div>
</template>

<style scoped>
.share-fields {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.field-group {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.field-label {
  font-weight: 600;
  font-size: 0.88rem;
}

.check-row {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  cursor: pointer;
}

.check-row.disabled {
  opacity: 0.65;
  cursor: not-allowed;
}

.check-text {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.check-title {
  font-weight: 500;
  font-size: 0.9rem;
}

.field-help {
  font-size: 0.78rem;
  color: var(--fbv-text-muted);
  line-height: 1.4;
}

.upload-sub-box {
  margin-left: 10px;
  padding: 12px 14px;
  border-left: 3px solid var(--p-primary-color);
  border-radius: 6px;
  background: var(--fbv-surface-subtle);
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.cap-input-row,
.expire-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.expire-input {
  flex: 1;
  min-width: 210px;
}

.preset-row {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}

.current-count-pill {
  display: inline-block;
  margin-left: 6px;
  font-weight: 600;
  color: var(--fbv-text-color);
}

.cap-warn {
  margin-top: 4px;
}
</style>

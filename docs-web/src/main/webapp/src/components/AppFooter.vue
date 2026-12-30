<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import Message from 'primevue/message'
import Select from 'primevue/select'
import { SUPPORTED_LOCALES } from '@/constants/locales'
import { getActiveLocale, onLocaleChange, setLocale } from '@/i18n'
import { useAppStore } from '@/stores/app'

const { t } = useI18n()
const appStore = useAppStore()
const activeLocale = ref(getActiveLocale())
let unbindLocale: (() => void) | null = null

const showQuotaWarning = computed(() => {
  const quota = appStore.info?.global_storage_quota ?? 0
  const current = appStore.info?.global_storage_current ?? 0
  return quota > 0 && quota * 0.8 < current
})

const quotaParams = computed(() => {
  const quota = appStore.info?.global_storage_quota ?? 1
  const current = appStore.info?.global_storage_current ?? 0
  return {
    current: Math.round(current / 1_000_000),
    total: Math.round(quota / 1_000_000),
    percent: Math.round((current / quota) * 100),
  }
})

async function onLocaleChangeSelect() {
  await setLocale(activeLocale.value, true)
}

onMounted(() => {
  unbindLocale = onLocaleChange((loc) => {
    activeLocale.value = loc
  })
})

onUnmounted(() => {
  if (unbindLocale) unbindLocale()
})
</script>

<template>
  <footer class="fbv-footer">
    <Message v-if="showQuotaWarning" severity="error" :closable="false" style="margin-bottom: 10px; max-width: 720px; margin-inline: auto;">
      {{ t('index.global_quota_warning', quotaParams) }}
    </Message>

    <div class="fbv-footer-row">
      <Select
        v-model="activeLocale"
        :options="SUPPORTED_LOCALES"
        option-label="label"
        option-value="code"
        size="small"
        style="min-width: 235px; max-width: 100%;"
        aria-label="Language"
        data-testid="footer-locale-select"
        @change="onLocaleChangeSelect"
      />
      <a
        href="https://github.com/kafeiou/VBear-Docs"
        target="_blank"
        rel="noopener noreferrer"
        class="fbv-version-link"
      >
        {{ appStore.info?.current_version ? `v${appStore.info.current_version}` : 'VBear Docs' }}
      </a>
    </div>
  </footer>
</template>

<style scoped>
.fbv-footer {
  padding: 14px 16px;
  text-align: center;
  color: var(--fbv-text-muted);
  font-size: 0.85rem;
}

.fbv-footer-row {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 14px;
  flex-wrap: wrap;
}

.fbv-version-link {
  color: var(--fbv-text-muted);
  text-decoration: none;
  font-weight: 500;
}

.fbv-version-link:hover {
  color: var(--p-primary-color);
  text-decoration: underline;
}
</style>

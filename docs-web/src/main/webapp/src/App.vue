<script setup lang="ts">
import { computed, watch } from 'vue'
import { RouterView, useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import Toast from 'primevue/toast'
import ConfirmDialog from 'primevue/confirmdialog'
import ProgressBar from 'primevue/progressbar'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import { triggerSafeReload } from '@/utils/chunkRecovery'

const { t } = useI18n()
const appStore = useAppStore()
const authStore = useAuthStore()
const route = useRoute()
const router = useRouter()

const showGlobalOverlay = computed(
  () => appStore.isReindexing && !appStore.isStartupMaintenance,
)

// Safeguard: when the reindex overlay dismisses after a restart/upgrade, ensure the
// underlying view is never left blank (e.g. stale chunk or transient startup failure).
watch(showGlobalOverlay, async (visible, prevVisible) => {
  if (!prevVisible || visible) return
  if (route.matched.length === 0) {
    if (!triggerSafeReload()) {
      await router.replace({ name: 'tagadmin' }).catch(() => undefined)
    }
    return
  }
  if (authStore.serverUnavailable) {
    await authStore.refreshUser(true)
    if (authStore.isAuthenticated && route.name === 'login') {
      await router.replace({ name: 'tagadmin' }).catch(() => undefined)
    }
  }
})

const reindexPercent = computed(() => {
  const r = appStore.info?.reindexing
  if (!r || !r.total || r.total <= 0) return 0
  return Math.min(100, Math.round(((r.processed ?? 0) / r.total) * 100))
})
</script>

<template>
  <Toast position="top-right" />
  <ConfirmDialog
    :pt="{
      root: { style: 'max-width: 34rem; width: 92vw;' },
      message: { style: 'white-space: pre-line; line-height: 1.55;' },
    }"
  />
  <RouterView />

  <div v-if="showGlobalOverlay" class="fbv-maintenance-overlay" role="alertdialog" aria-modal="true">
    <div class="fbv-maintenance-card">
      <i class="pi pi-spin pi-cog" style="font-size: 2.5rem; color: var(--p-primary-color); margin-bottom: 12px;" />
      <h2 style="margin: 0 0 8px; font-size: 1.25rem;">{{ t('maintenance.reindex_title') }}</h2>
      <p style="margin: 0 0 16px; color: var(--fbv-text-muted); font-size: 0.92rem;">
        {{ t('maintenance.reindex_message') }}
      </p>
      <ProgressBar
        v-if="appStore.info?.reindexing?.total"
        :value="reindexPercent"
        style="height: 18px; margin-bottom: 8px;"
      />
      <div style="font-size: 0.85rem; color: var(--fbv-text-muted);">
        <template v-if="appStore.info?.reindexing?.total">
          {{ t('maintenance.reindex_progress_count', {
            processed: appStore.info.reindexing.processed ?? 0,
            total: appStore.info.reindexing.total,
          }) }}
        </template>
        <template v-else>
          {{ t('maintenance.reindex_preparing') }}
        </template>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import Button from 'primevue/button'
import Tag from 'primevue/tag'
import ProgressSpinner from 'primevue/progressspinner'
import Message from 'primevue/message'
import {
  fetchOnlyOfficeEditorConfig,
  type OnlyOfficeEditorConfigResponse,
} from '@/api/onlyoffice'
import { extractApiError } from '@/api/client'
import { useAuthStore } from '@/stores/auth'
import { useThemeStore } from '@/stores/theme'

interface DocsApiEditorInstance {
  destroyEditor?: () => void
}

interface DocsApiNamespace {
  DocEditor?: new (placeholderId: string, config: Record<string, unknown>) => DocsApiEditorInstance
}

declare global {
  interface Window {
    DocsAPI?: DocsApiNamespace
  }
}

const route = useRoute()
const router = useRouter()
const { t, locale } = useI18n()
const authStore = useAuthStore()
const themeStore = useThemeStore()

const documentId = computed(() => String(route.params.documentId || ''))
const fileId = computed(() => String(route.params.fileId || ''))
const requestedMode = computed<'edit' | 'view'>(() =>
  String(route.query.mode || 'view').toLowerCase() === 'edit' ? 'edit' : 'view',
)

const loading = ref(true)
const apiError = ref('')
const scriptLoadFailed = ref(false)
const editorMeta = ref<OnlyOfficeEditorConfigResponse | null>(null)
const editorReady = ref(false)

let editorInstance: DocsApiEditorInstance | null = null
let activeScriptEl: HTMLScriptElement | null = null

function destroyEditor() {
  if (editorInstance?.destroyEditor) {
    try {
      editorInstance.destroyEditor()
    } catch {
      // Ignore cleanup errors
    }
  }
  editorInstance = null
  editorReady.value = false
}

function loadOnlyOfficeScript(scriptUrl: string): Promise<void> {
  return new Promise((resolve, reject) => {
    if (window.DocsAPI?.DocEditor) {
      resolve()
      return
    }
    if (activeScriptEl && activeScriptEl.parentNode) {
      activeScriptEl.parentNode.removeChild(activeScriptEl)
      activeScriptEl = null
    }

    const script = document.createElement('script')
    script.src = scriptUrl
    script.async = true

    let settled = false
    const timer = window.setTimeout(() => {
      if (settled) return
      settled = true
      reject(new Error('Timed out loading OnlyOffice api.js'))
    }, 15000)

    script.onload = () => {
      if (settled) return
      settled = true
      window.clearTimeout(timer)
      if (window.DocsAPI?.DocEditor) {
        resolve()
      } else {
        reject(new Error('DocsAPI.DocEditor was not exposed by OnlyOffice api.js'))
      }
    }

    script.onerror = () => {
      if (settled) return
      settled = true
      window.clearTimeout(timer)
      reject(new Error('Failed to load OnlyOffice api.js'))
    }

    activeScriptEl = script
    document.head.appendChild(script)
  })
}

async function initEditor() {
  destroyEditor()
  loading.value = true
  apiError.value = ''
  scriptLoadFailed.value = false

  if (authStore.isAnonymous || authStore.user?.username === 'guest') {
    apiError.value = t('onlyoffice.error_guest_forbidden')
    loading.value = false
    return
  }

  try {
    const res = await fetchOnlyOfficeEditorConfig(fileId.value, {
      mode: requestedMode.value,
      lang: locale.value,
      theme: themeStore.isDark ? 'dark' : 'light',
    })
    editorMeta.value = res
    if (typeof document !== 'undefined') {
      document.title = `${res.file_name} - ${themeStore.appName || 'VBear'}`
    }

    try {
      await loadOnlyOfficeScript(res.script_url)
    } catch {
      scriptLoadFailed.value = true
      loading.value = false
      return
    }

    loading.value = false
    await nextTick()

    if (!window.DocsAPI?.DocEditor) {
      scriptLoadFailed.value = true
      return
    }

    const configWithEvents: Record<string, unknown> = {
      ...res.config,
      width: '100%',
      height: '100%',
      events: {
        onAppReady: () => {
          editorReady.value = true
        },
        onError: (ev: { data?: { errorDescription?: string } }) => {
          if (ev?.data?.errorDescription) {
            apiError.value = ev.data.errorDescription
          }
        },
      },
    }

    editorInstance = new window.DocsAPI.DocEditor('onlyoffice-editor-mount', configWithEvents)
    editorReady.value = true
  } catch (err) {
    apiError.value = extractApiError(err).message || t('onlyoffice.error_load_failed')
    loading.value = false
  }
}

function goBackToDocument() {
  if (documentId.value) {
    void router.push({
      name: 'tagadmin-doc-view-tab',
      params: { id: documentId.value, tab: 'content' },
    })
  } else {
    void router.push({ name: 'tagadmin' })
  }
}

function closeOrBack() {
  if (window.opener) {
    window.close()
    // Fallback if browser blocked window.close()
    setTimeout(() => goBackToDocument(), 150)
  } else {
    goBackToDocument()
  }
}

onMounted(() => {
  void initEditor()
})

watch(
  () => [fileId.value, requestedMode.value] as const,
  ([newId, newMode], [oldId, oldMode]) => {
    if (newId !== oldId || newMode !== oldMode) {
      void initEditor()
    }
  },
)

onBeforeUnmount(() => {
  destroyEditor()
})
</script>

<template>
  <div class="oo-shell" :class="{ 'oo-dark': themeStore.isDark }" data-testid="onlyoffice-editor-view">
    <header class="oo-topbar">
      <div class="oo-topbar-left">
        <Button
          icon="pi pi-arrow-left"
          severity="secondary"
          text
          size="small"
          :title="t('onlyoffice.back_to_document')"
          data-testid="onlyoffice-back-btn"
          @click="goBackToDocument"
        />
        <span class="oo-brand">
          <i class="pi pi-file-edit" />
          <strong>{{ editorMeta?.file_name || t('onlyoffice.editor_title') }}</strong>
        </span>
        <Tag
          v-if="editorMeta?.file_version"
          :value="editorMeta.file_version"
          severity="secondary"
          data-testid="onlyoffice-version-tag"
        />
        <Tag
          v-if="editorMeta"
          :value="editorMeta.mode === 'edit' ? t('onlyoffice.mode_edit') : t('onlyoffice.mode_view')"
          :severity="editorMeta.mode === 'edit' ? 'success' : 'info'"
          data-testid="onlyoffice-mode-tag"
        />
        <Tag
          v-if="editorMeta && !editorMeta.can_download"
          :value="t('onlyoffice.download_restricted_badge')"
          icon="pi pi-lock"
          severity="warn"
          data-testid="onlyoffice-no-download-tag"
        />
        <span v-if="editorMeta?.document_title" class="oo-doc-title" :title="editorMeta.document_title">
          {{ editorMeta.document_title }}
        </span>
      </div>

      <div class="oo-topbar-right">
        <span v-if="editorMeta?.mode === 'edit'" class="oo-save-hint">
          <i class="pi pi-info-circle" />
          {{ t('onlyoffice.save_on_close_hint') }}
        </span>
        <Button
          :label="t('close')"
          icon="pi pi-times"
          severity="secondary"
          outlined
          size="small"
          data-testid="onlyoffice-close-btn"
          @click="closeOrBack"
        />
      </div>
    </header>

    <main class="oo-stage">
      <div v-if="loading" class="oo-center-card" data-testid="onlyoffice-loading">
        <ProgressSpinner style="width: 44px; height: 44px;" />
        <p>{{ t('onlyoffice.loading_editor') }}</p>
      </div>

      <div v-else-if="apiError" class="oo-center-card" data-testid="onlyoffice-api-error">
        <Message severity="error" :closable="false">{{ apiError }}</Message>
        <p class="oo-cert-desc">{{ t('onlyoffice.error_troubleshooting_hint') }}</p>
        <div class="oo-card-actions">
          <Button
            :label="t('onlyoffice.retry')"
            icon="pi pi-refresh"
            size="small"
            @click="initEditor"
          />
          <Button
            :label="t('onlyoffice.back_to_document')"
            icon="pi pi-arrow-left"
            severity="secondary"
            outlined
            size="small"
            @click="goBackToDocument"
          />
        </div>
      </div>

      <div v-else-if="scriptLoadFailed" class="oo-center-card oo-cert-card" data-testid="onlyoffice-script-error">
        <i class="pi pi-shield oo-cert-icon" />
        <h3>{{ t('onlyoffice.script_load_failed_title') }}</h3>
        <p class="oo-cert-desc">{{ t('onlyoffice.script_load_failed_desc') }}</p>
        <code v-if="editorMeta?.script_url" class="oo-cert-url">{{ editorMeta.script_url }}</code>
        <div class="oo-card-actions">
          <a
            v-if="editorMeta?.public_url"
            :href="editorMeta.public_url"
            target="_blank"
            rel="noopener noreferrer"
            class="p-button p-component p-button-sm"
            style="text-decoration: none;"
            data-testid="onlyoffice-trust-cert-link"
          >
            <i class="pi pi-external-link" style="margin-right: 6px;" />
            {{ t('onlyoffice.open_server_to_trust_cert') }}
          </a>
          <Button
            :label="t('onlyoffice.retry')"
            icon="pi pi-refresh"
            severity="secondary"
            outlined
            size="small"
            data-testid="onlyoffice-retry-btn"
            @click="initEditor"
          />
          <Button
            :label="t('onlyoffice.back_to_document')"
            icon="pi pi-arrow-left"
            severity="secondary"
            text
            size="small"
            @click="goBackToDocument"
          />
        </div>
      </div>

      <div v-show="!loading && !apiError && !scriptLoadFailed" id="onlyoffice-editor-mount" class="oo-mount" />
    </main>
  </div>
</template>

<style scoped>
.oo-shell {
  position: fixed;
  inset: 0;
  display: flex;
  flex-direction: column;
  background: var(--fbv-surface-ground, #f8fafc);
  color: var(--fbv-text, #1e293b);
}

.oo-topbar {
  height: 46px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 0 12px;
  background: var(--fbv-surface-card, #ffffff);
  border-bottom: 1px solid var(--fbv-border-color, #e2e8f0);
}

.oo-topbar-left,
.oo-topbar-right {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.oo-brand {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 0.92rem;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  max-width: 340px;
}

.oo-doc-title {
  font-size: 0.82rem;
  color: var(--fbv-text-muted, #64748b);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  max-width: 240px;
}

.oo-save-hint {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 0.8rem;
  color: var(--fbv-text-muted, #64748b);
  white-space: nowrap;
}

.oo-stage {
  flex: 1;
  position: relative;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.oo-mount {
  flex: 1;
  width: 100%;
  height: 100%;
  min-height: 0;
}

.oo-center-card {
  margin: auto;
  max-width: 560px;
  width: calc(100% - 32px);
  padding: 28px 24px;
  border-radius: 12px;
  background: var(--fbv-surface-card, #ffffff);
  border: 1px solid var(--fbv-border-color, #e2e8f0);
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  gap: 14px;
  box-shadow: 0 8px 28px rgba(0, 0, 0, 0.08);
}

.oo-cert-icon {
  font-size: 2.5rem;
  color: var(--p-amber-500, #f59e0b);
}

.oo-cert-card h3 {
  margin: 0;
  font-size: 1.08rem;
}

.oo-cert-desc {
  margin: 0;
  font-size: 0.9rem;
  color: var(--fbv-text-muted, #64748b);
  line-height: 1.55;
}

.oo-cert-url {
  font-size: 0.78rem;
  padding: 6px 10px;
  border-radius: 6px;
  background: var(--fbv-surface-subtle, #f1f5f9);
  word-break: break-all;
}

.oo-card-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 8px;
}

@media (max-width: 900px) {
  .oo-doc-title,
  .oo-save-hint {
    display: none;
  }
}
</style>

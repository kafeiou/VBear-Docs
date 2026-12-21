<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import Button from 'primevue/button'
import InputText from 'primevue/inputtext'
import Tag from 'primevue/tag'
import { getSbomReport, type SbomComponentItem, type SbomReportData } from '@/api/settings'
import { formatDateTime } from '@/utils/format'

const { t } = useI18n()

const loading = ref(false)
const sbom = ref<SbomReportData | null>(null)
const searchQuery = ref('')
const sections = reactive({
  plugins: true,
  frontend: false,
  backend: false,
})

function filterItems(list?: SbomComponentItem[]): SbomComponentItem[] {
  const arr = list ?? []
  const q = searchQuery.value.trim().toLowerCase()
  if (!q) return arr
  return arr.filter((item) =>
    `${item.group || ''} ${item.name || ''} ${item.version || ''} ${item.status || ''}`
      .toLowerCase()
      .includes(q),
  )
}

const filteredPlugins = computed(() => filterItems(sbom.value?.plugins))
const filteredFrontend = computed(() => filterItems(sbom.value?.frontend_libraries))
const filteredBackend = computed(() => filterItems(sbom.value?.backend_libraries))

function isSectionOpen(key: 'plugins' | 'frontend' | 'backend', count: number): boolean {
  if (searchQuery.value.trim()) return count > 0
  return sections[key]
}

async function loadSbom(refresh = false) {
  loading.value = true
  try {
    sbom.value = await getSbomReport(refresh)
  } catch {
    sbom.value = null
  } finally {
    loading.value = false
  }
}

function exportSbom(format: 'cyclonedx' | 'csv') {
  window.location.href = `api/app/sbom/export?format=${encodeURIComponent(format)}`
}

onMounted(() => {
  void loadSbom(false)
})
</script>

<template>
  <div class="settings-sbom" data-testid="settings-sbom-view">
    <div class="header-row">
      <h1 class="page-title">{{ t('settings.sbom.title') }}</h1>
      <div class="header-tools">
        <Button
          :label="t('settings.sbom.refresh')"
          icon="pi pi-refresh"
          severity="secondary"
          outlined
          size="small"
          :loading="loading"
          @click="loadSbom(true)"
        />
        <Button
          :label="t('settings.sbom.export_cyclonedx')"
          icon="pi pi-download"
          size="small"
          :disabled="!sbom"
          @click="exportSbom('cyclonedx')"
        />
        <Button
          :label="t('settings.sbom.export_csv')"
          icon="pi pi-file-excel"
          severity="secondary"
          outlined
          size="small"
          :disabled="!sbom"
          @click="exportSbom('csv')"
        />
      </div>
    </div>
    <p class="desc-text">{{ t('settings.sbom.subtitle') }}</p>

    <div v-if="loading && !sbom" class="loading-box">
      <i class="pi pi-spin pi-spinner" /> {{ t('loading') }}
    </div>

    <template v-else-if="sbom">
      <!-- Runtime Environment Summary -->
      <section v-if="sbom.environment" class="sbom-section env-card" data-testid="sbom-env-card">
        <div class="env-head">
          <strong><i class="pi pi-server" /> {{ t('settings.sbom.environment_title') }}</strong>
          <span v-if="sbom.generated_at" class="env-gen">
            <i class="pi pi-clock" />
            {{ t('settings.sbom.generated_at_label') }}: {{ formatDateTime(typeof sbom.generated_at === 'number' ? sbom.generated_at : Date.parse(sbom.generated_at)) }}
          </span>
        </div>
        <div class="env-grid">
          <div class="env-item">
            <strong>{{ t('settings.sbom.env_app') }}:</strong>
            <code>VBear-Docs {{ sbom.environment.app_version }}</code>
          </div>
          <div class="env-item">
            <strong>{{ t('settings.sbom.env_server') }}:</strong>
            <code>{{ sbom.environment.server_info }}</code>
          </div>
          <div class="env-item">
            <strong>{{ t('settings.sbom.env_java') }}:</strong>
            <code>{{ sbom.environment.java_version }}</code>
            <span class="env-sub">({{ sbom.environment.java_vendor }})</span>
          </div>
          <div class="env-item">
            <strong>{{ t('settings.sbom.env_os') }}:</strong>
            <code>{{ sbom.environment.os_name }} {{ sbom.environment.os_version }} ({{ sbom.environment.os_arch }})</code>
          </div>
          <div class="env-item">
            <strong>{{ t('settings.sbom.env_db') }}:</strong>
            <code>{{ sbom.environment.db_product }} {{ sbom.environment.db_version }}</code>
            <span class="env-sub">{{ sbom.environment.jdbc_driver }} {{ sbom.environment.jdbc_driver_version }}</span>
          </div>
          <div class="env-item">
            <strong>{{ t('settings.sbom.env_ocr') }}:</strong>
            <Tag
              :value="sbom.environment.ocr_enabled ? t('settings.sbom.status_enabled') : t('settings.sbom.status_disabled')"
              :severity="sbom.environment.ocr_enabled ? 'success' : 'secondary'"
            />
            <code>{{ sbom.environment.ocr_engine || 'tesseract' }}</code>
          </div>
        </div>
      </section>

      <div class="search-row">
        <InputText
          v-model="searchQuery"
          size="small"
          fluid
          :placeholder="t('settings.sbom.search_placeholder')"
          data-testid="sbom-search-input"
        />
      </div>

      <!-- 1. Installed Plugins -->
      <section class="sbom-section">
        <button type="button" class="section-head" @click="sections.plugins = !sections.plugins">
          <i :class="isSectionOpen('plugins', filteredPlugins.length) ? 'pi pi-chevron-down' : 'pi pi-chevron-right'" />
          <strong>{{ t('settings.sbom.section_plugins') }}</strong>
          <span class="count-badge">{{ filteredPlugins.length }}</span>
        </button>
        <div v-if="isSectionOpen('plugins', filteredPlugins.length)" class="table-wrap">
          <table class="fbv-table">
            <thead>
              <tr>
                <th>{{ t('settings.sbom.col_group') }}</th>
                <th>{{ t('settings.sbom.col_name') }}</th>
                <th>{{ t('settings.sbom.col_version') }}</th>
                <th>{{ t('settings.sbom.col_status') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="item in filteredPlugins" :key="`${item.group}:${item.name}`">
                <td><code>{{ item.group || '-' }}</code></td>
                <td>{{ item.name }}</td>
                <td><code>{{ item.version }}</code></td>
                <td>
                  <Tag
                    :value="item.status === 'ENABLED' ? t('settings.sbom.status_enabled') : t('settings.sbom.status_disabled')"
                    :severity="item.status === 'ENABLED' ? 'success' : 'secondary'"
                  />
                </td>
              </tr>
              <tr v-if="filteredPlugins.length === 0">
                <td colspan="4" class="empty-cell">{{ t('settings.sbom.empty') }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      <!-- 2. Frontend Libraries -->
      <section class="sbom-section">
        <button type="button" class="section-head" @click="sections.frontend = !sections.frontend">
          <i :class="isSectionOpen('frontend', filteredFrontend.length) ? 'pi pi-chevron-down' : 'pi pi-chevron-right'" />
          <strong>{{ t('settings.sbom.section_frontend') }}</strong>
          <span class="count-badge">{{ filteredFrontend.length }}</span>
        </button>
        <div v-if="isSectionOpen('frontend', filteredFrontend.length)" class="table-wrap">
          <table class="fbv-table">
            <thead>
              <tr>
                <th>{{ t('settings.sbom.col_group') }}</th>
                <th>{{ t('settings.sbom.col_name') }}</th>
                <th>{{ t('settings.sbom.col_version') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="item in filteredFrontend" :key="`${item.group}:${item.name}:${item.version}`">
                <td><code>{{ item.group || '-' }}</code></td>
                <td>{{ item.name }}</td>
                <td><code>{{ item.version }}</code></td>
              </tr>
              <tr v-if="filteredFrontend.length === 0">
                <td colspan="3" class="empty-cell">{{ t('settings.sbom.empty') }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      <!-- 3. Backend Java Libraries -->
      <section class="sbom-section">
        <button type="button" class="section-head" @click="sections.backend = !sections.backend">
          <i :class="isSectionOpen('backend', filteredBackend.length) ? 'pi pi-chevron-down' : 'pi pi-chevron-right'" />
          <strong>{{ t('settings.sbom.section_backend') }}</strong>
          <span class="count-badge">{{ filteredBackend.length }}</span>
        </button>
        <div v-if="isSectionOpen('backend', filteredBackend.length)" class="table-wrap">
          <table class="fbv-table">
            <thead>
              <tr>
                <th>{{ t('settings.sbom.col_group') }}</th>
                <th>{{ t('settings.sbom.col_name') }}</th>
                <th>{{ t('settings.sbom.col_version') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="item in filteredBackend" :key="`${item.group}:${item.name}:${item.version}`">
                <td><code>{{ item.group || '-' }}</code></td>
                <td>{{ item.name }}</td>
                <td><code>{{ item.version }}</code></td>
              </tr>
              <tr v-if="filteredBackend.length === 0">
                <td colspan="3" class="empty-cell">{{ t('settings.sbom.empty') }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </template>
  </div>
</template>

<style scoped>
.settings-sbom {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.header-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.page-title {
  margin: 0;
  font-size: 1.45rem;
}

.header-tools {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}

.desc-text {
  margin: 0;
  color: var(--fbv-text-muted);
  font-size: 0.9rem;
}

.loading-box {
  padding: 28px;
  text-align: center;
  color: var(--fbv-text-muted);
}

.search-row {
  max-width: 420px;
}

.sbom-section {
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border-color);
  border-radius: 10px;
  overflow: hidden;
}

.section-head {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 11px 16px;
  background: var(--fbv-surface-subtle);
  border: none;
  color: var(--fbv-text);
  cursor: pointer;
  text-align: left;
  font-family: inherit;
}

.count-badge {
  margin-left: auto;
  font-size: 0.78rem;
  font-weight: 700;
  padding: 2px 8px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--p-primary-color) 16%, transparent);
  color: var(--p-primary-color);
}

.table-wrap {
  overflow-x: auto;
  max-height: 460px;
  overflow-y: auto;
}

.fbv-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.86rem;
}

.fbv-table th,
.fbv-table td {
  padding: 8px 12px;
  border-top: 1px solid var(--fbv-border-color);
  text-align: left;
}

.empty-cell {
  text-align: center !important;
  color: var(--fbv-text-muted);
  padding: 16px !important;
}

.env-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 11px 16px;
  background: var(--fbv-surface-subtle);
  border-bottom: 1px solid var(--fbv-border-color);
  flex-wrap: wrap;
}

.env-gen {
  font-size: 0.8rem;
  color: var(--fbv-text-muted);
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.env-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px 16px;
  padding: 14px 16px;
  font-size: 0.86rem;
}

.env-item {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.env-sub {
  font-size: 0.78rem;
  color: var(--fbv-text-muted);
}

@media (max-width: 800px) {
  .env-grid {
    grid-template-columns: 1fr;
  }
}
</style>

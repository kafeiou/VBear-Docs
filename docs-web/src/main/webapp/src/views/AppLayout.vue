<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { RouterLink, RouterView, useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { useToast } from 'primevue/usetoast'
import Button from 'primevue/button'
import Badge from 'primevue/badge'
import InitialSetupDialog from '@/components/InitialSetupDialog.vue'
import AppFooter from '@/components/AppFooter.vue'
import { getActiveLocale, onLocaleChange } from '@/i18n'
import { useAuthStore } from '@/stores/auth'
import { useAppStore } from '@/stores/app'
import { useThemeStore } from '@/stores/theme'
import { useWorkspaceStore } from '@/stores/workspace'
import { extractApiError } from '@/api/client'
import type { EnabledPlugin } from '@/api/plugin'

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const toast = useToast()

const authStore = useAuthStore()
const appStore = useAppStore()
const themeStore = useThemeStore()
const workspaceStore = useWorkspaceStore()

const activeLocale = ref(getActiveLocale())
const revertingImpersonation = ref(false)
const setupCompletedThisSession = ref(false)
const setupReloadKey = ref(0)

let unbindLocale: (() => void) | null = null

const isDefaultBrand = computed(
  () =>
    themeStore.appName === 'VBear'
    || themeStore.appName === 'VBear-Docs'
    || themeStore.appName === 'FormosaBearV'
    || themeStore.appName === 'FormosaBear',
)

const impersonatorDisplay = computed(() => {
  const imp = authStore.user.impersonator
  if (!imp) return 'admin'
  if (typeof imp === 'string') return imp
  return imp.name && imp.name.trim() ? `${imp.name.trim()} (${imp.username})` : imp.username
})

const showInitialSetup = computed(
  () =>
    !setupCompletedThisSession.value
    && authStore.isAdmin
    && appStore.needsInitialSetup,
)

function pluginDisplayName(plugin: EnabledPlugin): string {
  const dn = plugin.nav_label_i18n || plugin.display_names
  if (dn && typeof dn === 'object') {
    const loc = activeLocale.value
    if (dn[loc]?.trim()) return dn[loc].trim()
    const prefix = loc.split('_')[0]
    if (dn[prefix]?.trim()) return dn[prefix].trim()
    if (dn.en?.trim()) return dn.en.trim()
  }
  return plugin.nav_label || plugin.name || plugin.id
}

function isNavActive(prefix: string): boolean {
  return route.path === prefix || route.path.startsWith(prefix + '/')
}

onMounted(async () => {
  unbindLocale = onLocaleChange((loc) => {
    activeLocale.value = loc
  })
  await appStore.refresh()
  if (authStore.isAuthenticated) {
    await Promise.all([
      workspaceStore.refreshWorkflowBadge(),
      workspaceStore.refreshEnabledPlugins(),
    ])
    workspaceStore.startPolling()
  }
})

onUnmounted(() => {
  if (unbindLocale) unbindLocale()
  workspaceStore.reset()
})

async function handleLogout() {
  workspaceStore.reset()
  await authStore.logout()
  await router.replace({ name: 'login' })
}

async function handleSetupCompleted() {
  setupCompletedThisSession.value = true
  activeLocale.value = getActiveLocale()
  await Promise.all([
    appStore.refresh(),
    workspaceStore.refreshWorkflowBadge(),
    workspaceStore.refreshEnabledPlugins(),
  ])
  setupReloadKey.value += 1
  toast.add({
    severity: 'success',
    summary: t('ok'),
    detail: t('settings.config.initial_setup_title'),
    life: 4000,
  })
}

async function handleRevertImpersonation() {
  if (revertingImpersonation.value) return
  revertingImpersonation.value = true
  try {
    await authStore.revertImpersonation()
    await Promise.allSettled([
      workspaceStore.refreshWorkflowBadge(),
      workspaceStore.refreshEnabledPlugins(),
    ])
    await router.replace({ name: 'settings-user' })
  } catch (err) {
    const info = extractApiError(err)
    toast.add({
      severity: 'error',
      summary: t('impersonation.revert_error_title'),
      detail: info.message || t('impersonation.revert_error_message'),
      life: 6000,
    })
  } finally {
    revertingImpersonation.value = false
  }
}
</script>

<template>
  <div class="app-shell">
    <!-- Top Navigation Bar (Aligned 1:1 with FormosaBearV Layout) -->
    <header class="app-navbar">
      <div class="nav-left">
        <RouterLink to="/tagadmin" class="nav-brand" data-testid="nav-brand">
          <img :src="'api/theme/image/logo?v=3.03'" alt="Logo" class="nav-logo" />
          <span v-if="isDefaultBrand" class="nav-brand-wordmark">
            <span class="brand-v-badge">V</span><span class="brand-bear">Bear</span>
          </span>
          <span v-else class="nav-brand-custom">{{ themeStore.appName }}</span>
        </RouterLink>

        <nav class="nav-links" aria-label="Main navigation">
          <RouterLink to="/tagadmin" class="nav-item" :class="{ active: isNavActive('/tagadmin') }">
            <i class="pi pi-tags" />
            <span>{{ t('index.nav_tag_management') }}</span>
          </RouterLink>

          <RouterLink to="/document" class="nav-item" :class="{ active: isNavActive('/document') }">
            <i class="pi pi-search" />
            <span>{{ t('index.nav_documents') }}</span>
          </RouterLink>

          <RouterLink to="/workflow" class="nav-item" :class="{ active: isNavActive('/workflow') }">
            <i class="pi pi-sitemap" />
            <span>{{ t('index.nav_workflow') }}</span>
            <Badge
              v-if="workspaceStore.totalWorkflowBadgeCount > 0"
              :value="workspaceStore.totalWorkflowBadgeCount"
              severity="danger"
              size="small"
            />
          </RouterLink>

          <RouterLink to="/user" class="nav-item" :class="{ active: isNavActive('/user') || isNavActive('/group') }">
            <i class="pi pi-users" />
            <span>{{ t('index.nav_users_groups') }}</span>
          </RouterLink>

          <RouterLink
            v-for="p in workspaceStore.enabledPlugins"
            :key="p.id"
            :to="`/plugin/${p.id}`"
            class="nav-item"
            :class="{ active: route.path === `/plugin/${p.id}` }"
          >
            <i class="pi pi-box" />
            <span>{{ pluginDisplayName(p) }}</span>
          </RouterLink>
        </nav>
      </div>

      <div class="nav-right">
        <!-- Font Size Controls (A- / 100% / A+) -->
        <div class="font-controls" data-testid="font-size-controls">
          <button
            type="button"
            class="font-btn"
            :disabled="themeStore.fontSize <= themeStore.MIN_FONT_SIZE"
            :title="t('index.font_decrease')"
            data-testid="font-decrease-btn"
            @click="themeStore.changeFontSize(-1)"
          >
            A-
          </button>
          <button
            type="button"
            class="font-btn font-btn-mid"
            :title="t('index.font_reset')"
            data-testid="font-reset-btn"
            @click="themeStore.resetFontSize()"
          >
            {{ themeStore.fontScalePercent }}%
          </button>
          <button
            type="button"
            class="font-btn"
            :disabled="themeStore.fontSize >= themeStore.MAX_FONT_SIZE"
            :title="t('index.font_increase')"
            data-testid="font-increase-btn"
            @click="themeStore.changeFontSize(1)"
          >
            A+
          </button>
        </div>

        <button
          type="button"
          class="nav-item nav-btn"
          data-testid="theme-toggle-btn"
          @click="themeStore.toggleDarkMode()"
        >
          <i :class="themeStore.isDark ? 'pi pi-sun' : 'pi pi-moon'" />
          <span class="nav-label-desktop">{{ themeStore.isDark ? t('index.theme_light') : t('index.theme_dark') }}</span>
        </button>

        <RouterLink
          to="/settings"
          class="nav-item"
          v-tooltip.bottom="`${authStore.user.username || ''} (${authStore.displayName})`"
        >
          <i class="pi pi-user" />
          <span>{{ authStore.displayName }}</span>
        </RouterLink>

        <RouterLink to="/settings" class="nav-item" :class="{ active: isNavActive('/settings') }">
          <i class="pi pi-cog" />
          <span>{{ t('index.nav_settings') }}</span>
        </RouterLink>

        <button
          type="button"
          class="nav-item nav-btn"
          data-testid="logout-btn"
          @click="handleLogout"
        >
          <i class="pi pi-power-off" />
          <span class="nav-label-desktop">{{ t('index.logout') }}</span>
        </button>
      </div>
    </header>

    <!-- Admin Impersonation Banner -->
    <div v-if="authStore.isImpersonating" class="fbv-impersonation-banner" data-testid="impersonation-banner">
      <i class="pi pi-eye" />
      <span>
        {{ t('impersonation.banner_text', {
          target: authStore.displayName,
          admin: impersonatorDisplay,
        }) }}
      </span>
      <Button
        :label="t('impersonation.revert_btn')"
        icon="pi pi-replay"
        size="small"
        severity="contrast"
        :loading="revertingImpersonation"
        @click="handleRevertImpersonation"
      />
    </div>

    <!-- Main View Content -->
    <main class="app-main">
      <RouterView :key="setupReloadKey" />
    </main>

    <!-- Footer (Quota Warning + 16-Language Switcher + Version) -->
    <AppFooter />

    <!-- Mandatory First-Time Setup Wizard -->
    <InitialSetupDialog
      :visible="showInitialSetup"
      @completed="handleSetupCompleted"
      @logout="handleLogout"
    />
  </div>
</template>

<style scoped>
.app-shell {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
}

.app-navbar {
  background: var(--fbv-navbar-bg);
  border-bottom: 1px solid var(--fbv-navbar-border);
  padding: 0 16px;
  min-height: 54px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  position: sticky;
  top: 0;
  z-index: 100;
}

.nav-left,
.nav-right,
.nav-links {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-wrap: wrap;
}

.nav-brand {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  text-decoration: none;
  margin-right: 12px;
  padding: 4px 2px;
}

.nav-logo {
  height: 32px;
  width: auto;
  object-fit: contain;
}

.nav-brand-wordmark {
  font-size: 1.1rem;
  line-height: 1;
}

.nav-brand-custom {
  font-size: 1.05rem;
  font-weight: 700;
  color: var(--fbv-text-muted);
}

.nav-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 7px 10px;
  border-radius: 6px;
  text-decoration: none;
  color: var(--fbv-text-muted);
  font-size: 0.92rem;
  font-weight: 500;
  transition: background-color 0.15s, color 0.15s;
}

.nav-btn {
  background: transparent;
  border: 0;
  cursor: pointer;
  font-family: inherit;
}

.nav-item:hover {
  background: var(--fbv-surface-alt);
  color: var(--fbv-text);
}

.nav-item.active {
  background: color-mix(in srgb, var(--p-primary-color) 14%, transparent);
  color: var(--p-primary-color);
  font-weight: 600;
}

.font-controls {
  display: inline-flex;
  align-items: center;
  border: 1px solid var(--fbv-border);
  border-radius: 6px;
  overflow: hidden;
  margin-right: 4px;
}

.font-btn {
  background: var(--fbv-surface);
  color: var(--fbv-text);
  border: 0;
  padding: 4px 8px;
  font-size: 0.78rem;
  font-weight: 600;
  cursor: pointer;
  font-family: inherit;
}

.font-btn:hover:not(:disabled) {
  background: var(--fbv-surface-alt);
}

.font-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.font-btn-mid {
  border-left: 1px solid var(--fbv-border);
  border-right: 1px solid var(--fbv-border);
  min-width: 44px;
}

.app-main {
  flex: 1;
  padding: 16px 20px;
  width: 100%;
  max-width: 1600px;
  margin: 0 auto;
}

@media (max-width: 1024px) {
  .nav-label-desktop {
    display: none;
  }
}
</style>

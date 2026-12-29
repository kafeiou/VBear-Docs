<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute } from 'vue-router'
import { useAuthStore } from '@/stores/auth'

const { t } = useI18n()
const route = useRoute()
const authStore = useAuthStore()
const mobileMenuOpen = ref(false)

watch(
  () => route.fullPath,
  () => {
    mobileMenuOpen.value = false
  },
)

const personalLinks = [
  { to: '/settings/account', labelKey: 'settings.menu_user_account', icon: 'pi pi-user' },
  { to: '/settings/delegation', labelKey: 'settings.menu_delegation', icon: 'pi pi-user-edit' },
  { to: '/settings/security', labelKey: 'settings.menu_two_factor_auth', icon: 'pi pi-shield' },
  { to: '/settings/session', labelKey: 'settings.menu_opened_sessions', icon: 'pi pi-desktop' },
  { to: '/settings/share', labelKey: 'settings.menu_shares', icon: 'pi pi-share-alt' },
  { to: '/settings/trash', labelKey: 'index.nav_trash', icon: 'pi pi-trash' },
]

const generalLinks = [
  { to: '/settings/user', labelKey: 'settings.menu_users', icon: 'pi pi-users' },
  { to: '/settings/group', labelKey: 'settings.menu_groups', icon: 'pi pi-sitemap' },
  { to: '/settings/vocabulary', labelKey: 'settings.menu_vocabularies', icon: 'pi pi-book' },
  { to: '/settings/config', labelKey: 'settings.menu_configuration', icon: 'pi pi-sliders-h' },
  { to: '/notifications?tab=manage', labelKey: 'settings.menu_announcements', icon: 'pi pi-megaphone' },
  { to: '/settings/metadata', labelKey: 'settings.menu_metadata', icon: 'pi pi-list' },
  { to: '/settings/inbox', labelKey: 'settings.menu_inbox', icon: 'pi pi-inbox' },
  { to: '/settings/ldap', labelKey: 'settings.menu_ldap', icon: 'pi pi-server' },
  { to: '/settings/monitoring', labelKey: 'settings.menu_monitoring', icon: 'pi pi-chart-line' },
  { to: '/settings/backup', labelKey: 'settings.menu_backup', icon: 'pi pi-database' },
  { to: '/settings/plugins', labelKey: 'settings.menu_plugins', icon: 'pi pi-box' },
  { to: '/settings/sbom', labelKey: 'settings.menu_sbom', icon: 'pi pi-info-circle' },
]

function isActive(to: string): boolean {
  return route.path === to || route.path.startsWith(`${to}/`)
}

const activeMenuItem = computed(() => {
  const all = authStore.isAdmin ? [...personalLinks, ...generalLinks] : personalLinks
  return all.find((item) => isActive(item.to)) || personalLinks[0]
})
</script>

<template>
  <div class="settings-shell" data-testid="settings-layout">
    <aside class="settings-sidebar" :class="{ 'is-open': mobileMenuOpen }">
      <button
        type="button"
        class="settings-mobile-toggle"
        :aria-expanded="mobileMenuOpen"
        data-testid="settings-mobile-menu-toggle"
        @click="mobileMenuOpen = !mobileMenuOpen"
      >
        <span class="settings-mobile-toggle-left">
          <i class="pi pi-bars" />
          <i :class="activeMenuItem.icon" />
          <span>{{ t(activeMenuItem.labelKey) }}</span>
        </span>
        <i :class="mobileMenuOpen ? 'pi pi-chevron-up' : 'pi pi-chevron-down'" />
      </button>

      <div class="settings-panels">
      <div class="menu-panel">
        <div class="menu-heading">{{ t('settings.menu_personal_settings') }}</div>
        <nav class="menu-list">
          <RouterLink
            v-for="item in personalLinks"
            :key="item.to"
            :to="item.to"
            class="menu-item"
            :class="{ active: isActive(item.to) }"
            :data-testid="`settings-nav-${item.to.split('/').pop()}`"
          >
            <i :class="item.icon" />
            <span>{{ t(item.labelKey) }}</span>
          </RouterLink>
        </nav>
      </div>

      <div v-if="authStore.isAdmin" class="menu-panel">
        <div class="menu-heading">{{ t('settings.menu_general_settings') }}</div>
        <nav class="menu-list">
          <RouterLink
            v-for="item in generalLinks"
            :key="item.to"
            :to="item.to"
            class="menu-item"
            :class="{ active: isActive(item.to) }"
            :data-testid="`settings-nav-${item.to.split('/').pop()}`"
          >
            <i :class="item.icon" />
            <span>{{ t(item.labelKey) }}</span>
          </RouterLink>
        </nav>
      </div>
      </div>
    </aside>

    <section class="settings-main">
      <RouterView />
    </section>
  </div>
</template>

<style scoped>
.settings-shell {
  display: grid;
  grid-template-columns: 240px minmax(0, 1fr);
  gap: 18px;
  align-items: start;
}

.settings-sidebar {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.settings-panels {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.settings-mobile-toggle {
  display: none;
  width: 100%;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 10px 14px;
  background: var(--fbv-surface);
  border: 1px solid var(--fbv-border);
  border-radius: 10px;
  color: var(--fbv-text);
  font-weight: 600;
  font-size: 0.92rem;
  font-family: inherit;
  cursor: pointer;
}

.settings-mobile-toggle-left {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.menu-panel {
  background: var(--fbv-surface);
  border: 1px solid var(--fbv-border);
  border-radius: 10px;
  overflow: hidden;
}

.menu-heading {
  padding: 10px 14px;
  font-weight: 700;
  font-size: 0.9rem;
  background: var(--fbv-surface-alt);
  border-bottom: 1px solid var(--fbv-border);
}

.menu-list {
  display: flex;
  flex-direction: column;
}

.menu-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 9px 14px;
  color: var(--fbv-text);
  text-decoration: none;
  font-size: 0.9rem;
  border-bottom: 1px solid var(--fbv-border);
  transition: background-color 0.15s, color 0.15s;
}

.menu-item:last-child {
  border-bottom: none;
}

.menu-item:hover {
  background: var(--fbv-surface-alt);
}

.menu-item.active {
  background: color-mix(in srgb, var(--p-primary-color) 14%, transparent);
  color: var(--p-primary-color);
  font-weight: 600;
}

.settings-main {
  min-width: 0;
}

@media (max-width: 860px) {
  .settings-shell {
    grid-template-columns: minmax(0, 1fr);
    gap: 12px;
  }

  .settings-mobile-toggle {
    display: flex;
  }

  .settings-sidebar:not(.is-open) .settings-panels {
    display: none;
  }
}
</style>

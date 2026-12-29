import { createApp } from 'vue'
import { createPinia } from 'pinia'
import PrimeVue from 'primevue/config'
import Aura from '@primeuix/themes/aura'
import ToastService from 'primevue/toastservice'
import ConfirmationService from 'primevue/confirmationservice'
import Tooltip from 'primevue/tooltip'
import 'primeicons/primeicons.css'
import './assets/formosabearv.css'

import App from './App.vue'
import router from './router'
import { i18n, setLocale } from './i18n'
import { detectInitialLocale } from './constants/locales'
import { useThemeStore } from './stores/theme'
import { useAppStore } from './stores/app'
import { triggerSafeReload, triggerSafeReloadOnChunkError } from './utils/chunkRecovery'

// Recover cleanly when a browser/tab holds stale hashed JS/CSS chunks right after a Docker/Portable upgrade
if (typeof window !== 'undefined') {
  window.addEventListener('vite:preloadError', (event) => {
    event.preventDefault()
    triggerSafeReload()
  })
}

const app = createApp(App)
const pinia = createPinia()

app.use(pinia)
app.use(router)
app.use(i18n)
app.use(PrimeVue, {
  theme: {
    preset: Aura,
    options: {
      darkModeSelector: '.dark-mode',
      cssLayer: {
        name: 'primevue',
        order: 'primevue',
      },
    },
  },
})
app.use(ToastService)
app.use(ConfirmationService)
app.directive('tooltip', Tooltip)

const themeStore = useThemeStore(pinia)
themeStore.initTheme()

const appStore = useAppStore(pinia)

void (async () => {
  const initialLocale = detectInitialLocale()
  await setLocale(initialLocale, false)
  void themeStore.loadBranding()
  void appStore.refresh()
  try {
    await router.isReady()
  } catch (err) {
    // If initial route chunk 404'd due to stale cached index.html after an upgrade, reload once cleanly
    if (triggerSafeReloadOnChunkError(err)) {
      return
    }
    // Otherwise mount even if initial guard encountered a transient issue
  }
  app.mount('#app')
})()

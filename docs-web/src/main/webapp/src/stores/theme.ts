import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { fetchThemeInfo, type ThemeInfo } from '@/api/app'

const DARK_MODE_KEY = 'fbv-dark-mode'
const LEGACY_FONT_SIZE_KEY = 'formosaFontSize'
const FONT_SIZE_KEY = 'formosaFontSizeV2'
const TAG_TREE_DOC_COLOR_LIGHT_KEY = 'formosaTagTreeDocColorLight'
const TAG_TREE_DOC_COLOR_DARK_KEY = 'formosaTagTreeDocColorDark'
const SHOW_VERSION_MIMETYPE_KEY = 'showVersionMimetype'
const SHOW_VERSION_CREATE_DATE_KEY = 'showVersionCreateDate'
const DOC_DATE_DISPLAY_MODE_KEY = 'docDateDisplayMode'
const DEFAULT_TAG_TREE_DOC_COLOR_LIGHT = '#8b5a2b'
const DEFAULT_TAG_TREE_DOC_COLOR_DARK = '#d4a373'
const MIN_FONT_SIZE = 12
const MAX_FONT_SIZE = 24
const DEFAULT_FONT_SIZE = 16

function isValidHexColor(val: string | null | undefined): val is string {
  return typeof val === 'string' && /^#[0-9a-fA-F]{6}$/.test(val.trim())
}

export const useThemeStore = defineStore('theme', () => {
  const isDark = ref(false)
  const appName = ref('VBear')
  const brandColor = ref('')
  const fontSize = ref(DEFAULT_FONT_SIZE)
  const tagTreeDocColorLight = ref(DEFAULT_TAG_TREE_DOC_COLOR_LIGHT)
  const tagTreeDocColorDark = ref(DEFAULT_TAG_TREE_DOC_COLOR_DARK)
  const showVersionMimetype = ref(false)
  const showVersionCreateDate = ref(false)
  const docDateDisplayMode = ref<'datetime' | 'date' | 'relative'>('datetime')

  const fontScalePercent = computed(() => Math.round((fontSize.value / DEFAULT_FONT_SIZE) * 100))

  function applyDarkClass(dark: boolean) {
    isDark.value = dark
    if (typeof document !== 'undefined') {
      document.documentElement.classList.toggle('dark-mode', dark)
      document.documentElement.style.colorScheme = dark ? 'dark' : 'light'
    }
    try {
      localStorage.setItem(DARK_MODE_KEY, dark ? 'true' : 'false')
    } catch {
      // Ignore storage errors
    }
  }

  function applyFontSize(sizePx: number) {
    let parsed = Number.isFinite(sizePx) ? Math.round(sizePx) : DEFAULT_FONT_SIZE
    if (parsed < MIN_FONT_SIZE) parsed = MIN_FONT_SIZE
    if (parsed > MAX_FONT_SIZE) parsed = MAX_FONT_SIZE
    fontSize.value = parsed
    if (typeof document !== 'undefined') {
      document.documentElement.style.setProperty('--app-font-size', `${parsed}px`)
      document.documentElement.style.fontSize = `${parsed}px`
      document.body.style.fontSize = `${parsed}px`
    }
    try {
      localStorage.setItem(FONT_SIZE_KEY, String(parsed))
    } catch {
      // Ignore storage errors
    }
  }

  function changeFontSize(delta: number) {
    applyFontSize(fontSize.value + delta)
  }

  function resetFontSize() {
    applyFontSize(DEFAULT_FONT_SIZE)
  }

  function applyTagTreeDocColors(lightColor?: string | null, darkColor?: string | null) {
    const safeLight = isValidHexColor(lightColor) ? lightColor.trim() : DEFAULT_TAG_TREE_DOC_COLOR_LIGHT
    const safeDark = isValidHexColor(darkColor) ? darkColor.trim() : DEFAULT_TAG_TREE_DOC_COLOR_DARK
    tagTreeDocColorLight.value = safeLight
    tagTreeDocColorDark.value = safeDark
    if (typeof document !== 'undefined') {
      document.documentElement.style.setProperty('--tag-tree-doc-color-light', safeLight)
      document.documentElement.style.setProperty('--tag-tree-doc-color-dark', safeDark)
    }
    try {
      localStorage.setItem(TAG_TREE_DOC_COLOR_LIGHT_KEY, safeLight)
      localStorage.setItem(TAG_TREE_DOC_COLOR_DARK_KEY, safeDark)
    } catch {
      // Ignore storage errors
    }
  }

  function resetTagTreeDocColors() {
    applyTagTreeDocColors(DEFAULT_TAG_TREE_DOC_COLOR_LIGHT, DEFAULT_TAG_TREE_DOC_COLOR_DARK)
  }

  function setShowVersionMimetype(val: boolean) {
    showVersionMimetype.value = val
    try {
      localStorage.setItem(SHOW_VERSION_MIMETYPE_KEY, val ? 'true' : 'false')
    } catch {}
  }

  function setShowVersionCreateDate(val: boolean) {
    showVersionCreateDate.value = val
    try {
      localStorage.setItem(SHOW_VERSION_CREATE_DATE_KEY, val ? 'true' : 'false')
    } catch {}
  }

  function setDocDateDisplayMode(mode: 'datetime' | 'date' | 'relative') {
    docDateDisplayMode.value = mode
    try {
      localStorage.setItem(DOC_DATE_DISPLAY_MODE_KEY, mode)
    } catch {}
  }

  function initTheme() {
    let savedDark = false
    let savedFont = DEFAULT_FONT_SIZE
    let savedLightColor = DEFAULT_TAG_TREE_DOC_COLOR_LIGHT
    let savedDarkColor = DEFAULT_TAG_TREE_DOC_COLOR_DARK
    try {
      savedDark = localStorage.getItem(DARK_MODE_KEY) === 'true'
      const rawFont = localStorage.getItem(FONT_SIZE_KEY)
      if (rawFont) {
        const parsed = parseInt(rawFont, 10)
        if (!Number.isNaN(parsed)) savedFont = parsed
      } else {
        // One-time migration from legacy 14px baseline:
        // upgrade unmodified 14px users smoothly to the standard 16px (100%) baseline,
        // while preserving any explicit user preference (< 14 or > 14).
        const legacyRaw = localStorage.getItem(LEGACY_FONT_SIZE_KEY)
        if (legacyRaw) {
          const legacyParsed = parseInt(legacyRaw, 10)
          if (!Number.isNaN(legacyParsed) && legacyParsed !== 14) {
            savedFont = legacyParsed
          }
        }
      }
      savedLightColor = localStorage.getItem(TAG_TREE_DOC_COLOR_LIGHT_KEY) || DEFAULT_TAG_TREE_DOC_COLOR_LIGHT
      savedDarkColor = localStorage.getItem(TAG_TREE_DOC_COLOR_DARK_KEY) || DEFAULT_TAG_TREE_DOC_COLOR_DARK
      showVersionMimetype.value = localStorage.getItem(SHOW_VERSION_MIMETYPE_KEY) === 'true'
      showVersionCreateDate.value = localStorage.getItem(SHOW_VERSION_CREATE_DATE_KEY) === 'true'
      const savedMode = localStorage.getItem(DOC_DATE_DISPLAY_MODE_KEY)
      if (savedMode === 'date' || savedMode === 'relative' || savedMode === 'datetime') {
        docDateDisplayMode.value = savedMode
      }
    } catch {
      // Ignore storage errors
    }
    applyDarkClass(savedDark)
    applyFontSize(savedFont)
    applyTagTreeDocColors(savedLightColor, savedDarkColor)
  }

  function toggleDarkMode() {
    applyDarkClass(!isDark.value)
  }

  async function loadBranding() {
    try {
      const theme: ThemeInfo = await fetchThemeInfo()
      if (theme?.name && theme.name.trim()) {
        appName.value = theme.name.trim()
        if (typeof document !== 'undefined') {
          document.title = appName.value
        }
      }
      if (theme?.color) {
        brandColor.value = theme.color
      }
    } catch {
      // Fallback to default FormosaBearV branding
    }
  }

  return {
    isDark,
    appName,
    brandColor,
    fontSize,
    fontScalePercent,
    tagTreeDocColorLight,
    tagTreeDocColorDark,
    showVersionMimetype,
    showVersionCreateDate,
    docDateDisplayMode,
    MIN_FONT_SIZE,
    MAX_FONT_SIZE,
    initTheme,
    applyDarkClass,
    applyFontSize,
    applyTagTreeDocColors,
    resetTagTreeDocColors,
    setShowVersionMimetype,
    setShowVersionCreateDate,
    setDocDateDisplayMode,
    changeFontSize,
    resetFontSize,
    toggleDarkMode,
    loadBranding,
  }
})

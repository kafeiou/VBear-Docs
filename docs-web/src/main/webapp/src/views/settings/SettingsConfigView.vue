<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import DOMPurify from 'dompurify'
import { useConfirm } from 'primevue/useconfirm'
import { useToast } from 'primevue/usetoast'
import Button from 'primevue/button'
import InputText from 'primevue/inputtext'
import InputNumber from 'primevue/inputnumber'
import Password from 'primevue/password'
import Textarea from 'primevue/textarea'
import Select from 'primevue/select'
import Checkbox from 'primevue/checkbox'
import Tag from 'primevue/tag'
import Message from 'primevue/message'
import Divider from 'primevue/divider'
import { fetchThemeInfo } from '@/api/app'
import { listGroups, type GroupItem } from '@/api/group'
import {
  createSystemWebhook,
  deleteSystemWebhook,
  disableOnlyOffice,
  getNotificationConfig,
  getOcrConfig,
  getOnlyOfficeConfig,
  getPendingCountIntranetConfig,
  getFileDiffConfig,
  getSmtpConfig,
  getWorkflowManagerGroups,
  listSystemWebhooks,
  lockFileEncryptMode,
  saveFileDiffConfig,
  saveNotificationConfig,
  saveOcrConfig,
  saveOnlyOfficeConfig,
  savePendingCountIntranetConfig,
  saveSmtpConfig,
  saveWatermarkConfig,
  saveWorkflowManagerGroups,
  setFileDeleteMode,
  setFileDownloadMode,
  setFileDuplicateMode,
  setGroupViewAllMode,
  setPersonalTagSpaceMode,
  setUserDelegationSelfManageMode,
  setOcrEnabled,
  setRobotsIndexing,
  setWebhookAllowLoopback,
  testAiOcrConnection,
  testOnlyOfficeConnection,
  testSmtpConfig,
  testTesseract,
  updateGeneralConfig,
  updateThemeConfig,
  uploadThemeImage,
  type AiOcrTestResult,
  type NotificationConfigData,
  type OcrConfigData,
  type OnlyOfficeConfigData,
  type OnlyOfficeTestResult,
  type PendingCountIntranetConfigData,
  type FileDiffConfigData,
  type SmtpConfigData,
  type SystemWebhookItem,
  type TesseractTestResult,
} from '@/api/settings'
import { extractApiError } from '@/api/client'
import { ACCEPTED_LANGUAGES } from '@/constants/locales'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import { useThemeStore } from '@/stores/theme'
import { useDirectoryStore } from '@/stores/directory'
import { formatDate } from '@/utils/format'
import OrgLabelsDialog from './OrgLabelsDialog.vue'

const { t } = useI18n()
const confirm = useConfirm()
const toast = useToast()
const appStore = useAppStore()
const authStore = useAuthStore()
const themeStore = useThemeStore()
const directory = useDirectoryStore()

const app = computed(() => appStore.info)
const appName = computed(() => themeStore.appName || 'VBear')

// General
const general = reactive({
  default_language: 'chi_tra',
  base_url: 'http://localhost:8080',
})
const savingGeneral = ref(false)

// Workflow Manager Groups
const allGroups = ref<GroupItem[]>([])
const wfManagerGroupIds = ref<string[]>([])
const wfManagerQuery = ref('')
const wfManagerDropdownOpen = ref(false)
const wfPickerRef = ref<HTMLElement | null>(null)
const wfManagerSaving = ref(false)
const wfManagerSaved = ref(false)

function onDocumentClick(ev: MouseEvent) {
  if (!wfManagerDropdownOpen.value) return
  const target = ev.target as Node | null
  if (wfPickerRef.value && target && wfPickerRef.value.contains(target)) return
  wfManagerDropdownOpen.value = false
}

const wfManagerSelectedGroups = computed(() => {
  const byId = new Map(allGroups.value.map((g) => [g.id, g]))
  return wfManagerGroupIds.value.map((id) => byId.get(id)).filter((g): g is GroupItem => Boolean(g))
})

const wfManagerCandidates = computed(() => {
  const selected = new Set(wfManagerGroupIds.value)
  const q = wfManagerQuery.value.trim().toLowerCase()
  return allGroups.value
    .filter((g) => {
      if (g.name === 'administrators' || selected.has(g.id)) return false
      if (!q) return true
      const disp = directory.formatGroupDisplay(g.name, g.display_names).toLowerCase()
      return disp.includes(q) || g.name.toLowerCase().includes(q) || (g.parent || '').toLowerCase().includes(q)
    })
    .slice(0, 25)
})

// Org Labels Modal
const orgLabelsOpen = ref(false)

// OCR
const ocrConfig = ref<OcrConfigData | null>(null)
const ocrEngineOptions = computed(() => [
  { label: t('settings.config.ocr_engine_tesseract'), value: 'tesseract' },
  { label: t('settings.config.ocr_engine_ollama'), value: 'ollama' },
  { label: t('settings.config.ocr_engine_openai'), value: 'openai' },
])
const ocrAvailableModels = ref<string[]>([])
const ocrTesting = ref(false)
const ocrTestResult = ref<AiOcrTestResult | null>(null)
const tesseractTesting = ref(false)
const tesseractTestResult = ref<TesseractTestResult | null>(null)
const ocrSaving = ref(false)

// OnlyOffice Document Server
const ooConfig = ref<OnlyOfficeConfigData | null>(null)
const ooTesting = ref(false)
const ooSaving = ref(false)
const ooTestResult = ref<OnlyOfficeTestResult | null>(null)
const ooMixedContentWarning = computed(() => {
  if (typeof window === 'undefined' || !ooConfig.value) return false
  const pub = (ooConfig.value.public_url || '').trim().toLowerCase()
  return window.location.protocol === 'https:' && pub.startsWith('http://')
})
function isLoopbackUrl(raw: string): boolean {
  const trimmed = (raw || '').trim()
  if (!trimmed) return false
  try {
    const h = new URL(trimmed).hostname.toLowerCase()
    return h === 'localhost' || h === '127.0.0.1' || h === '::1' || h === '[::1]'
  } catch {
    return false
  }
}
const ooLocalhostCallbackWarning = computed(() => {
  if (!ooConfig.value) return false
  const pub = (ooConfig.value.public_url || '').trim()
  if (!pub || isLoopbackUrl(pub)) return false
  const effCb = (ooConfig.value.callback_url || '').trim() || (general.base_url || '').trim()
  return isLoopbackUrl(effCb)
})

// File Version Diff
const fileDiffConfig = ref<FileDiffConfigData | null>(null)
const fileDiffSaving = ref(false)

// Watermark
const watermark = reactive({
  enabled: false,
  date_format: 'dd MMM yyyy',
})
const watermarkSaved = ref(false)

const EN_MONTHS_SHORT = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec']
const EN_MONTHS_FULL = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December']
const EN_DAYS_SHORT = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat']
const EN_DAYS_FULL = ['Sunday', 'Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday']

function formatEnglishDate(date: Date, pattern: string): string {
  const fmt = pattern.trim() || 'dd MMM yyyy'
  const pad2 = (n: number) => (n < 10 ? `0${n}` : String(n))
  return fmt.replace(/yyyy|YYYY|yy|YY|MMMM|MMM|MM|M|dddd|ddd|EEEE|EEE|dd|DD|d|D/g, (tok) => {
    switch (tok) {
      case 'yyyy':
      case 'YYYY':
        return String(date.getFullYear())
      case 'yy':
      case 'YY':
        return pad2(date.getFullYear() % 100)
      case 'MMMM':
        return EN_MONTHS_FULL[date.getMonth()]
      case 'MMM':
        return EN_MONTHS_SHORT[date.getMonth()]
      case 'MM':
        return pad2(date.getMonth() + 1)
      case 'M':
        return String(date.getMonth() + 1)
      case 'dddd':
      case 'EEEE':
        return EN_DAYS_FULL[date.getDay()]
      case 'ddd':
      case 'EEE':
        return EN_DAYS_SHORT[date.getDay()]
      case 'dd':
      case 'DD':
        return pad2(date.getDate())
      case 'd':
      case 'D':
        return String(date.getDate())
      default:
        return tok
    }
  })
}

const watermarkPreview = computed(() => {
  const u = authStore.user
  const label = u.username && !authStore.isAnonymous
    ? (u.name?.trim() ? `${u.name.trim()} (${u.username})` : u.username)
    : 'admin'
  return `${label} · ${formatEnglishDate(new Date(), watermark.date_format)}`
})

// Theme
const themeForm = reactive({
  name: '',
  color: '#0f766e',
  css: '',
})
const logoFile = ref<File | null>(null)
const bgFile = ref<File | null>(null)
const sendingImage = ref(false)

// SMTP
const smtp = reactive<SmtpConfigData>({
  hostname: '',
  port: null,
  security: 'AUTO',
  username: '',
  password: '',
  from_name: 'VBear',
  from: '',
  workflow_email_enabled: false,
  test_to: '',
})
const smtpSecurityOptions = computed(() => [
  { label: t('settings.config.smtp_security_auto'), value: 'AUTO' },
  { label: 'STARTTLS (Port 587 / 25)', value: 'STARTTLS' },
  { label: 'SSL / TLS (Port 465)', value: 'SSL' },
  { label: t('settings.config.smtp_security_none'), value: 'NONE' },
])
const testingSmtp = ref(false)
const smtpTestError = ref('')

// Centralized Notification & Email Policy
const notifConfig = reactive<NotificationConfigData>({
  workflow_email_enabled: false,
  item_notify_email_enabled: false,
  notification_retention_days: 90,
  smtp_configured: false,
})
const savingNotifConfig = ref(false)

// Webhooks
const webhooks = ref<SystemWebhookItem[]>([])
const newWebhook = reactive({
  event: 'DOCUMENT_CREATED',
  url: '',
})

// Desktop Tray Client (Intranet CIDR Allowlist for Pending Count)
const pendingIntranetConfig = reactive<PendingCountIntranetConfigData>({
  enabled: false,
  cidrs: '',
  suggested_cidrs: '127.0.0.1/32, ::1/128, 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16',
})
const savingPendingIntranet = ref(false)
const webhookEvents = [
  'DOCUMENT_CREATED',
  'DOCUMENT_UPDATED',
  'DOCUMENT_DELETED',
  'FILE_CREATED',
  'FILE_UPDATED',
  'FILE_DELETED',
]

function showSavedToast(detail?: string) {
  toast.add({
    severity: 'success',
    summary: t('ok'),
    detail: detail || t('save'),
    life: 2500,
  })
}

function showErrorToast(err: unknown) {
  toast.add({
    severity: 'error',
    summary: t('settings.monitoring.reindex_phase_ERROR'),
    detail: extractApiError(err).message,
    life: 4500,
  })
}

async function toggleRobots(enabled: boolean) {
  try {
    await setRobotsIndexing(enabled)
    await appStore.refresh()
    showSavedToast()
  } catch (err) {
    showErrorToast(err)
  }
}

async function handleSaveGeneral() {
  savingGeneral.value = true
  try {
    await updateGeneralConfig({
      default_language: general.default_language,
      base_url: general.base_url,
    })
    await appStore.refresh()
    showSavedToast()
  } catch (err) {
    showErrorToast(err)
  } finally {
    savingGeneral.value = false
  }
}

function addWfManagerGroup(g: GroupItem) {
  if (!wfManagerGroupIds.value.includes(g.id)) {
    wfManagerGroupIds.value.push(g.id)
    wfManagerSaved.value = false
  }
  wfManagerQuery.value = ''
  wfManagerDropdownOpen.value = false
}

function removeWfManagerGroup(gid: string) {
  wfManagerGroupIds.value = wfManagerGroupIds.value.filter((id) => id !== gid)
  wfManagerSaved.value = false
}

async function handleSaveWfManagers() {
  wfManagerSaving.value = true
  wfManagerSaved.value = false
  try {
    wfManagerGroupIds.value = await saveWorkflowManagerGroups(wfManagerGroupIds.value)
    wfManagerSaved.value = true
    wfManagerDropdownOpen.value = false
    setTimeout(() => {
      wfManagerSaved.value = false
    }, 3000)
  } catch (err) {
    showErrorToast(err)
  } finally {
    wfManagerSaving.value = false
  }
}

async function verifyOcrEngine(): Promise<{ ok: boolean; error?: string }> {
  if (!ocrConfig.value) return { ok: false, error: 'OCR config not loaded' }
  if (ocrConfig.value.engine === 'tesseract') {
    tesseractTesting.value = true
    tesseractTestResult.value = null
    try {
      const res = await testTesseract(ocrConfig.value.tesseract_path || '')
      tesseractTestResult.value = res
      return { ok: Boolean(res.ok), error: res.error }
    } catch (err) {
      const msg = extractApiError(err).message
      tesseractTestResult.value = { ok: false, error: msg }
      return { ok: false, error: msg }
    } finally {
      tesseractTesting.value = false
    }
  }

  ocrTesting.value = true
  ocrTestResult.value = null
  try {
    const res = await testAiOcrConnection({
      engine: ocrConfig.value.engine,
      ai_base_url: ocrConfig.value.ai_base_url,
      ai_api_key: ocrConfig.value.ai_api_key,
      clear_api_key: ocrConfig.value.clear_api_key,
      ai_model: ocrConfig.value.ai_model,
      ai_timeout_seconds: ocrConfig.value.ai_timeout_seconds,
    })
    ocrTestResult.value = res
    ocrAvailableModels.value = res.models || []
    if (!res.ok) {
      return { ok: false, error: res.error }
    }
    if (ocrConfig.value.ai_model && res.model_found === false) {
      return {
        ok: false,
        error: t('settings.config.ocr_test_model_missing', { model: ocrConfig.value.ai_model }),
      }
    }
    return { ok: true }
  } catch (err) {
    const msg = extractApiError(err).message
    ocrTestResult.value = { ok: false, models: [], error: msg }
    return { ok: false, error: msg }
  } finally {
    ocrTesting.value = false
  }
}

async function toggleOcr(enabled: boolean) {
  try {
    if (enabled && ocrConfig.value) {
      const check = await verifyOcrEngine()
      if (!check.ok) {
        toast.add({
          severity: 'error',
          summary: t('settings.config.ocr_test_failed'),
          detail: check.error || t('settings.config.ocr_tesseract_test_failed'),
          life: 5000,
        })
        return
      }
    }
    await setOcrEnabled(enabled)
    await appStore.refresh()
    showSavedToast()
  } catch (err) {
    showErrorToast(err)
  }
}

function onOcrEngineChange() {
  ocrTestResult.value = null
  tesseractTestResult.value = null
  ocrAvailableModels.value = []
  if (ocrConfig.value && ocrConfig.value.engine === 'ollama' && !ocrConfig.value.ai_base_url) {
    ocrConfig.value.ai_base_url = 'http://localhost:11434'
  }
}

async function handleTestTesseract() {
  if (!ocrConfig.value || tesseractTesting.value) return
  tesseractTesting.value = true
  tesseractTestResult.value = null
  try {
    tesseractTestResult.value = await testTesseract(ocrConfig.value.tesseract_path || '')
  } catch (err) {
    tesseractTestResult.value = { ok: false, error: extractApiError(err).message }
  } finally {
    tesseractTesting.value = false
  }
}

async function handleTestAiOcr() {
  if (!ocrConfig.value || ocrTesting.value) return
  ocrTesting.value = true
  ocrTestResult.value = null
  try {
    const res = await testAiOcrConnection({
      engine: ocrConfig.value.engine,
      ai_base_url: ocrConfig.value.ai_base_url,
      ai_api_key: ocrConfig.value.ai_api_key,
      clear_api_key: ocrConfig.value.clear_api_key,
      ai_model: ocrConfig.value.ai_model,
      ai_timeout_seconds: ocrConfig.value.ai_timeout_seconds,
    })
    ocrTestResult.value = res
    ocrAvailableModels.value = res.models || []
  } catch (err) {
    ocrTestResult.value = { ok: false, models: [], error: extractApiError(err).message }
  } finally {
    ocrTesting.value = false
  }
}

async function handleSaveOcr() {
  if (!ocrConfig.value || ocrSaving.value) return
  ocrSaving.value = true
  try {
    // Always verify selected OCR engine before saving; auto-disable OCR if check fails
    const check = await verifyOcrEngine()
    if (!check.ok) {
      if (app.value?.ocr_enabled) {
        try {
          await setOcrEnabled(false)
          await appStore.refresh()
        } catch {
          // Best-effort disable
        }
      }
      toast.add({
        severity: 'error',
        summary: t('settings.config.ocr_test_failed'),
        detail: `${check.error || t('settings.config.ocr_tesseract_test_failed')} (${t('disabled')})`,
        life: 6000,
      })
      return
    }

    await saveOcrConfig(ocrConfig.value)
    if (ocrConfig.value.clear_api_key) {
      ocrConfig.value.ai_api_key_set = false
      ocrConfig.value.clear_api_key = false
    } else if (ocrConfig.value.ai_api_key) {
      ocrConfig.value.ai_api_key_set = true
      ocrConfig.value.ai_api_key = ''
    }
    await appStore.refresh()
    showSavedToast(t('settings.config.ocr_saved'))
  } catch (err) {
    showErrorToast(err)
  } finally {
    ocrSaving.value = false
  }
}

async function autoDisableOnlyOfficeOnFailure() {
  if (!app.value?.onlyoffice_enabled) return
  try {
    await disableOnlyOffice()
    if (ooConfig.value) {
      ooConfig.value.enabled = false
    }
    await appStore.refresh()
  } catch {
    // Best-effort disable
  }
}

async function handleTestOnlyOffice(autoDisableOnFail = true): Promise<OnlyOfficeTestResult> {
  if (!ooConfig.value) return { ok: false, error: 'OnlyOffice config not loaded' }
  ooTesting.value = true
  ooTestResult.value = null
  try {
    const res = await testOnlyOfficeConnection({
      public_url: ooConfig.value.public_url.trim(),
      internal_url: ooConfig.value.internal_url.trim(),
      jwt_secret: ooConfig.value.jwt_secret || '',
      clear_jwt_secret: Boolean(ooConfig.value.clear_jwt_secret),
      trust_self_signed: ooConfig.value.trust_self_signed,
    })
    ooTestResult.value = res
    if (!res.ok && autoDisableOnFail && app.value?.onlyoffice_enabled) {
      await autoDisableOnlyOfficeOnFailure()
      toast.add({
        severity: 'error',
        summary: t('settings.config.onlyoffice_test_failed'),
        detail: `${res.error || t('settings.config.onlyoffice_enable_blocked')} (${t('disabled')})`,
        life: 6000,
      })
    }
    return res
  } catch (err) {
    const msg = extractApiError(err).message
    const res: OnlyOfficeTestResult = { ok: false, error: msg }
    ooTestResult.value = res
    if (autoDisableOnFail && app.value?.onlyoffice_enabled) {
      await autoDisableOnlyOfficeOnFailure()
      toast.add({
        severity: 'error',
        summary: t('settings.config.onlyoffice_test_failed'),
        detail: `${msg} (${t('disabled')})`,
        life: 6000,
      })
    }
    return res
  } finally {
    ooTesting.value = false
  }
}

async function persistOnlyOffice(targetEnabled: boolean) {
  if (!ooConfig.value || ooSaving.value) return
  ooSaving.value = true
  try {
    if (targetEnabled) {
      const check = await handleTestOnlyOffice(false)
      if (!check.ok) {
        const wasEnabled = Boolean(app.value?.onlyoffice_enabled)
        if (wasEnabled) {
          await autoDisableOnlyOfficeOnFailure()
        }
        toast.add({
          severity: 'error',
          summary: t('settings.config.onlyoffice_test_failed'),
          detail: wasEnabled
            ? `${check.error || t('settings.config.onlyoffice_enable_blocked')} (${t('disabled')})`
            : (check.error || t('settings.config.onlyoffice_enable_blocked')),
          life: 6000,
        })
        return
      }
    }

    const res = await saveOnlyOfficeConfig({
      enabled: targetEnabled,
      public_url: ooConfig.value.public_url.trim(),
      internal_url: ooConfig.value.internal_url.trim(),
      callback_url: ooConfig.value.callback_url.trim(),
      jwt_secret: ooConfig.value.jwt_secret || '',
      clear_jwt_secret: Boolean(ooConfig.value.clear_jwt_secret),
      trust_self_signed: ooConfig.value.trust_self_signed,
      editable_types: ooConfig.value.editable_types || [],
    })
    ooConfig.value.enabled = res.enabled
    if (Array.isArray(res.editable_types)) {
      ooConfig.value.editable_types = res.editable_types
    }
    if (ooConfig.value.clear_jwt_secret) {
      ooConfig.value.jwt_secret_set = false
      ooConfig.value.clear_jwt_secret = false
    } else if (ooConfig.value.jwt_secret) {
      ooConfig.value.jwt_secret_set = true
      ooConfig.value.jwt_secret = ''
    }
    if (res.version) {
      ooTestResult.value = { ok: true, version: res.version }
    }
    await appStore.refresh()
    showSavedToast(t('settings.config.onlyoffice_saved'))
  } catch (err) {
    if (targetEnabled && app.value?.onlyoffice_enabled) {
      await autoDisableOnlyOfficeOnFailure()
    }
    showErrorToast(err)
  } finally {
    ooSaving.value = false
  }
}

async function toggleOnlyOffice(enabled: boolean) {
  await persistOnlyOffice(enabled)
}

async function handleSaveOnlyOffice() {
  if (!ooConfig.value) return
  await persistOnlyOffice(true)
}

async function persistFileDiff(targetEnabled: boolean) {
  if (!fileDiffConfig.value || fileDiffSaving.value) return
  fileDiffSaving.value = true
  try {
    const saved = await saveFileDiffConfig({
      enabled: targetEnabled,
      types: [...(fileDiffConfig.value.types || [])],
    })
    fileDiffConfig.value = saved
    await appStore.refresh()
    showSavedToast(t('settings.config.file_diff_saved'))
  } catch (err) {
    showErrorToast(err)
  } finally {
    fileDiffSaving.value = false
  }
}

async function toggleFileDiff(enabled: boolean) {
  await persistFileDiff(enabled)
}

async function handleSaveFileDiff() {
  await persistFileDiff(true)
}

async function handleSaveFileDiffDisabled() {
  await persistFileDiff(false)
}

async function handleSaveOnlyOfficeDisabled() {
  if (!ooConfig.value) return
  await persistOnlyOffice(false)
}

function handleLockFileEncrypt(enabled: boolean) {
  const modeText = enabled
    ? t('settings.config.file_encrypt_mode_encrypted')
    : t('settings.config.file_encrypt_mode_unencrypted')
  confirm.require({
    header: t('settings.config.file_encrypt_confirm_title'),
    message: t('settings.config.file_encrypt_confirm_message', { mode: modeText }),
    icon: 'pi pi-lock',
    acceptLabel: t('ok'),
    rejectLabel: t('cancel'),
    accept: async () => {
      try {
        await lockFileEncryptMode(enabled)
        await appStore.refresh()
        showSavedToast()
      } catch (err) {
        showErrorToast(err)
      }
    },
  })
}

async function toggleStorageSetting(
  fn: (enabled: boolean) => Promise<void>,
  enabled: boolean,
) {
  try {
    await fn(enabled)
    await appStore.refresh()
    showSavedToast()
  } catch (err) {
    showErrorToast(err)
  }
}

async function toggleWatermark(enabled: boolean) {
  watermark.enabled = enabled
  const fmt = watermark.date_format.trim() || 'dd MMM yyyy'
  try {
    await saveWatermarkConfig(enabled, fmt)
    watermark.date_format = fmt
    await appStore.refresh()
    showSavedToast(t('settings.config.watermark_saved'))
  } catch (err) {
    showErrorToast(err)
  }
}

async function handleSaveWatermark() {
  const fmt = watermark.date_format.trim() || 'dd MMM yyyy'
  try {
    await saveWatermarkConfig(watermark.enabled, fmt)
    watermark.date_format = fmt
    await appStore.refresh()
    watermarkSaved.value = true
    setTimeout(() => {
      watermarkSaved.value = false
    }, 3000)
  } catch (err) {
    showErrorToast(err)
  }
}

async function handleSaveTheme() {
  try {
    if (!themeForm.name.trim()) themeForm.name = 'VBear'
    await updateThemeConfig({
      name: themeForm.name,
      color: themeForm.color,
      css: themeForm.css,
    })
    await themeStore.loadBranding()
    showSavedToast()
  } catch (err) {
    showErrorToast(err)
  }
}

function onFilePick(type: 'logo' | 'background', ev: Event) {
  const input = ev.target as HTMLInputElement
  const f = input.files?.[0] || null
  if (type === 'logo') logoFile.value = f
  else bgFile.value = f
}

async function handleUploadImage(type: 'logo' | 'background') {
  const f = type === 'logo' ? logoFile.value : bgFile.value
  if (!f || sendingImage.value) return
  sendingImage.value = true
  try {
    await uploadThemeImage(type, f)
    if (type === 'logo') logoFile.value = null
    else bgFile.value = null
    showSavedToast()
  } catch (err) {
    showErrorToast(err)
  } finally {
    sendingImage.value = false
  }
}

async function handleSaveSmtp() {
  try {
    await saveSmtpConfig({
      ...smtp,
      workflow_email_enabled: notifConfig.workflow_email_enabled,
    })
    showSavedToast(t('settings.config.smtp_updated'))
    const refreshed = await getNotificationConfig().catch(() => null)
    if (refreshed) Object.assign(notifConfig, refreshed)
  } catch (err) {
    showErrorToast(err)
  }
}

async function handleSaveNotificationConfig() {
  if (savingNotifConfig.value) return
  savingNotifConfig.value = true
  try {
    const saved = await saveNotificationConfig({
      workflow_email_enabled: notifConfig.workflow_email_enabled,
      item_notify_email_enabled: notifConfig.item_notify_email_enabled,
      notification_retention_days: Math.max(0, Math.min(3650, Number(notifConfig.notification_retention_days ?? 90))),
    })
    Object.assign(notifConfig, saved)
    smtp.workflow_email_enabled = saved.workflow_email_enabled
    showSavedToast(t('settings.config.notification_settings_saved'))
  } catch (err) {
    showErrorToast(err)
  } finally {
    savingNotifConfig.value = false
  }
}

async function handleTestSmtp() {
  if (!smtp.test_to?.trim()) {
    toast.add({
      severity: 'warn',
      summary: t('settings.config.smtp_test_failed_title'),
      detail: t('validation.email'),
      life: 3500,
    })
    return
  }
  testingSmtp.value = true
  smtpTestError.value = ''
  try {
    await testSmtpConfig({
      to: smtp.test_to.trim(),
      hostname: smtp.hostname,
      port: smtp.port,
      security: smtp.security,
      username: smtp.username,
      password: smtp.password,
      from: smtp.from,
      from_name: smtp.from_name,
    })
    toast.add({
      severity: 'success',
      summary: t('settings.config.smtp_test_success_title'),
      detail: t('settings.config.smtp_test_success_msg', { to: smtp.test_to }),
      life: 4000,
    })
  } catch (err) {
    smtpTestError.value = extractApiError(err).message
    toast.add({
      severity: 'error',
      summary: t('settings.config.smtp_test_failed_title'),
      detail: smtpTestError.value,
      life: 5000,
    })
  } finally {
    testingSmtp.value = false
  }
}

async function handleToggleLoopback(val: boolean) {
  try {
    await setWebhookAllowLoopback(val)
    await appStore.refresh()
    showSavedToast()
  } catch (err) {
    showErrorToast(err)
  }
}

async function handleAddWebhook() {
  if (!newWebhook.url.trim()) return
  try {
    await createSystemWebhook({ event: newWebhook.event, url: newWebhook.url.trim() })
    newWebhook.url = ''
    webhooks.value = await listSystemWebhooks()
    showSavedToast()
  } catch (err) {
    showErrorToast(err)
  }
}

async function handleDeleteWebhook(w: SystemWebhookItem) {
  try {
    await deleteSystemWebhook(w.id)
    webhooks.value = await listSystemWebhooks()
  } catch (err) {
    showErrorToast(err)
  }
}

async function handleSavePendingIntranetConfig() {
  savingPendingIntranet.value = true
  try {
    const saved = await savePendingCountIntranetConfig({
      enabled: pendingIntranetConfig.enabled,
      cidrs: pendingIntranetConfig.cidrs,
    })
    Object.assign(pendingIntranetConfig, saved)
    await appStore.refresh()
    showSavedToast()
  } catch (err) {
    showErrorToast(err)
  } finally {
    savingPendingIntranet.value = false
  }
}

function applySuggestedIntranetCidrs() {
  pendingIntranetConfig.cidrs = pendingIntranetConfig.suggested_cidrs
}

onMounted(async () => {
  document.addEventListener('click', onDocumentClick)
  await Promise.all([
    appStore.refresh(),
    directory.ensureLoaded(),
    listGroups().then((res) => { allGroups.value = res }).catch(() => {}),
    getWorkflowManagerGroups().then((ids) => { wfManagerGroupIds.value = ids }).catch(() => {}),
    getOcrConfig().then((cfg) => { ocrConfig.value = cfg }).catch(() => {}),
    getOnlyOfficeConfig().then((cfg) => { ooConfig.value = cfg }).catch(() => {}),
    getFileDiffConfig().then((cfg) => { fileDiffConfig.value = cfg }).catch(() => {}),
    fetchThemeInfo().then((th) => {
      themeForm.name = th.name || 'VBear'
      themeForm.color = th.color || '#0f766e'
      themeForm.css = th.css || ''
    }).catch(() => {}),
    getSmtpConfig().then((s) => {
      Object.assign(smtp, s)
      if (!smtp.test_to && authStore.user.email) {
        smtp.test_to = authStore.user.email
      }
    }).catch(() => {}),
    getNotificationConfig().then((nc) => {
      Object.assign(notifConfig, nc)
      smtp.workflow_email_enabled = nc.workflow_email_enabled
    }).catch(() => {}),
    getPendingCountIntranetConfig().then((cfg) => {
      Object.assign(pendingIntranetConfig, cfg)
    }).catch(() => {}),
    listSystemWebhooks().then((list) => { webhooks.value = list }).catch(() => {}),
  ])
  if (appStore.info) {
    general.default_language = appStore.info.default_language || 'chi_tra'
    general.base_url = (appStore.info.base_url as string) || 'http://localhost:8080'
    watermark.enabled = Boolean(appStore.info.preview_watermark_enabled)
    watermark.date_format = (appStore.info.preview_watermark_date_format as string) || 'dd MMM yyyy'
  }
})

onUnmounted(() => {
  document.removeEventListener('click', onDocumentClick)
})
</script>

<template>
  <div class="settings-config" data-testid="settings-config-view">
    <!-- 1. Search Engine Indexing (robots.txt) -->
    <section class="cfg-card">
      <div class="section-head">
        <h2 v-html="DOMPurify.sanitize(t('settings.config.title_robots'))" />
        <Tag
          v-if="app"
          :value="app.robots_indexing_enabled ? t('settings.config.robots_public') : t('settings.config.robots_private')"
          :severity="app.robots_indexing_enabled ? 'success' : 'secondary'"
        />
      </div>
      <p class="desc-text">{{ t('settings.config.message_robots') }}</p>
      <div v-if="app" class="btn-row">
        <Button
          v-if="!app.robots_indexing_enabled"
          :label="t('settings.config.enable_robots')"
          icon="pi pi-globe"
          size="small"
          @click="toggleRobots(true)"
        />
        <Button
          v-else
          :label="t('settings.config.disable_robots')"
          icon="pi pi-eye-slash"
          severity="danger"
          size="small"
          @click="toggleRobots(false)"
        />
        <a href="robots.txt" target="_blank" rel="noopener noreferrer" class="ext-link-btn">
          <i class="pi pi-external-link" /> {{ t('settings.config.view_robots_txt') }}
        </a>
      </div>
    </section>

    <!-- 2. General Configuration -->
    <section class="cfg-card">
      <h2 v-html="DOMPurify.sanitize(t('settings.config.title_general'))" />
      <form class="cfg-form" @submit.prevent="handleSaveGeneral">
        <div class="form-row">
          <label for="cfg-default-lang" class="form-label">{{ t('settings.config.default_language') }}</label>
          <div class="form-col">
            <Select
              input-id="cfg-default-lang"
              v-model="general.default_language"
              :options="ACCEPTED_LANGUAGES"
              option-label="label"
              option-value="key"
              filter
              fluid
            />
          </div>
        </div>
        <div class="form-row">
          <label for="cfg-base-url" class="form-label">{{ t('settings.config.base_url') }}</label>
          <div class="form-col">
            <InputText id="cfg-base-url" v-model="general.base_url" fluid placeholder="http://localhost:8080" />
            <small class="help-text">{{ t('settings.config.base_url_help') }}</small>
          </div>
        </div>
        <div class="form-actions">
          <Button type="submit" :label="t('save')" icon="pi pi-check" size="small" :loading="savingGeneral" />
        </div>
      </form>
    </section>

    <!-- 3. Delegated Workflow Manager Groups -->
    <section class="cfg-card" data-testid="config-workflow-managers">
      <h2 v-html="DOMPurify.sanitize(t('settings.config.title_workflow_managers'))" />
      <p class="desc-text">{{ t('settings.config.message_workflow_managers') }}</p>
      <div class="wf-mgr-box">
        <small class="help-text">
          {{ t('settings.config.workflow_managers_selected_count', { count: wfManagerGroupIds.length }) }}
        </small>
        <div class="chip-list">
          <span v-if="wfManagerSelectedGroups.length === 0" class="help-text">
            {{ t('settings.config.workflow_managers_none_selected') }}
          </span>
          <span v-for="g in wfManagerSelectedGroups" :key="g.id" class="mgr-chip">
            <i :class="g.org_level ? 'pi pi-building' : 'pi pi-users'" />
            <span>{{ directory.formatGroupDisplay(g.name, g.display_names) }}</span>
            <button type="button" class="chip-x" @click="removeWfManagerGroup(g.id)">
              <i class="pi pi-times" />
            </button>
          </span>
        </div>

        <div ref="wfPickerRef" class="picker-wrap" @click.stop>
          <InputText
            v-model="wfManagerQuery"
            size="small"
            fluid
            :placeholder="t('settings.config.workflow_managers_search_placeholder')"
            @focus="wfManagerDropdownOpen = true"
            @keydown.escape="wfManagerDropdownOpen = false"
          />
          <div v-if="wfManagerDropdownOpen" class="picker-dropdown">
            <div v-if="wfManagerCandidates.length === 0" class="picker-empty">
              {{ t('user_picker.no_match') }}
            </div>
            <button
              v-for="g in wfManagerCandidates"
              :key="g.id"
              type="button"
              class="picker-item"
              @click="addWfManagerGroup(g)"
            >
              <i :class="g.org_level ? 'pi pi-building' : 'pi pi-users'" />
              <strong>{{ directory.formatGroupDisplay(g.name, g.display_names) }}</strong>
              <span v-if="directory.formatGroupDisplay(g.name, g.display_names) !== g.name" class="help-text">
                [{{ g.name }}]
              </span>
            </button>
          </div>
        </div>

        <div class="btn-row">
          <Button
            :label="t('save')"
            icon="pi pi-save"
            size="small"
            :loading="wfManagerSaving"
            @click="handleSaveWfManagers"
          />
          <span v-if="wfManagerSaved" class="saved-ok">
            <i class="pi pi-check" /> {{ t('settings.config.workflow_managers_saved') }}
          </span>
        </div>
      </div>
    </section>

    <!-- 4. Custom Org Level & Job Rank Labels -->
    <section class="cfg-card" data-testid="config-org-labels">
      <h2 v-html="DOMPurify.sanitize(t('settings.config.title_org_labels'))" />
      <p class="desc-text">{{ t('settings.config.message_org_labels') }}</p>
      <div>
        <Button
          :label="t('settings.config.org_labels_open_btn')"
          icon="pi pi-sitemap"
          severity="secondary"
          outlined
          size="small"
          data-testid="open-org-labels-btn"
          @click="orgLabelsOpen = true"
        />
      </div>
    </section>

    <!-- 5. OCR Engine & Provider Config -->
    <section class="cfg-card">
      <div class="section-head">
        <h2 v-html="DOMPurify.sanitize(t('settings.config.title_ocr'))" />
        <Tag
          v-if="app"
          :value="app.ocr_enabled ? t('enabled') : t('disabled')"
          :severity="app.ocr_enabled ? 'success' : 'danger'"
        />
      </div>
      <p class="desc-text" v-html="DOMPurify.sanitize(t('settings.config.message_ocr', { appName }))" />
      <div v-if="app" class="btn-row">
        <Button v-if="!app.ocr_enabled" :label="t('settings.config.enable_ocr')" size="small" @click="toggleOcr(true)" />
        <Button v-else :label="t('settings.config.disable_ocr')" severity="danger" size="small" @click="toggleOcr(false)" />
      </div>

      <form v-if="ocrConfig" class="cfg-form sub-panel" @submit.prevent="handleSaveOcr">
        <div class="form-row">
          <label class="form-label">{{ t('settings.config.ocr_engine') }}</label>
          <div class="form-col">
            <Select
              v-model="ocrConfig.engine"
              :options="ocrEngineOptions"
              option-label="label"
              option-value="value"
              fluid
              @change="onOcrEngineChange"
            />
          </div>
        </div>

        <template v-if="ocrConfig.engine !== 'tesseract'">
          <div class="form-row">
            <label class="form-label">{{ t('settings.config.ocr_ai_base_url') }}</label>
            <div class="form-col">
              <div class="inline-pair">
                <InputText v-model="ocrConfig.ai_base_url" fluid placeholder="http://localhost:11434" />
                <Button
                  type="button"
                  :label="t('settings.config.ocr_test_connection')"
                  icon="pi pi-bolt"
                  severity="secondary"
                  outlined
                  size="small"
                  :loading="ocrTesting"
                  @click="handleTestAiOcr"
                />
              </div>
              <small class="help-text">{{ t('settings.config.ocr_ai_base_url_help') }}</small>
            </div>
          </div>

          <div class="form-row">
            <label class="form-label">{{ t('settings.config.ocr_ai_model') }}</label>
            <div class="form-col">
              <InputText v-model="ocrConfig.ai_model" fluid placeholder="qwen2.5vl:7b / gpt-4o-mini" />
              <Select
                v-if="ocrAvailableModels.length > 0"
                v-model="ocrConfig.ai_model"
                :options="ocrAvailableModels"
                size="small"
                :placeholder="t('settings.config.ocr_select_detected_model')"
              />
            </div>
          </div>

          <div class="form-row">
            <label class="form-label">{{ t('settings.config.ocr_ai_api_key') }}</label>
            <div class="form-col">
              <div class="inline-pair">
                <Password
                  v-model="ocrConfig.ai_api_key"
                  :feedback="false"
                  toggle-mask
                  fluid
                  :input-props="{ autocomplete: 'new-password' }"
                  :placeholder="ocrConfig.ai_api_key_set && !ocrConfig.clear_api_key ? t('settings.config.ocr_ai_api_key_saved') : t('settings.config.ocr_ai_api_key_placeholder')"
                />
                <Button
                  v-if="ocrConfig.ai_api_key_set"
                  type="button"
                  :label="t('settings.config.ocr_clear_api_key')"
                  severity="secondary"
                  outlined
                  size="small"
                  @click="ocrConfig.clear_api_key = true; ocrConfig.ai_api_key = ''"
                />
              </div>
            </div>
          </div>

          <div class="form-row">
            <label class="form-label">{{ t('settings.config.ocr_ai_timeout') }}</label>
            <div class="form-col short-col">
              <InputNumber v-model="ocrConfig.ai_timeout_seconds" :min="10" :max="600" fluid />
            </div>
          </div>

          <div class="form-row">
            <label class="form-label">{{ t('settings.config.ocr_ai_prompt') }}</label>
            <div class="form-col">
              <Textarea v-model="ocrConfig.ai_prompt" rows="3" fluid />
            </div>
          </div>

          <div class="form-row">
            <span class="form-label" />
            <div class="form-col">
              <label class="check-label">
                <Checkbox v-model="ocrConfig.fallback_tesseract" binary />
                <span>{{ t('settings.config.ocr_fallback_tesseract') }}</span>
              </label>
              <label class="check-label">
                <Checkbox v-model="ocrConfig.pdf_force_ai" binary />
                <span>{{ t('settings.config.ocr_pdf_force_ai') }}</span>
              </label>
            </div>
          </div>
        </template>

        <div v-if="ocrConfig.engine === 'tesseract' || ocrConfig.fallback_tesseract" class="form-row">
          <label class="form-label">{{ t('settings.config.ocr_tesseract_path') }}</label>
          <div class="form-col">
            <div class="inline-pair">
              <InputText
                v-model="ocrConfig.tesseract_path"
                fluid
                :placeholder="t('settings.config.ocr_tesseract_path_placeholder')"
              />
              <Button
                type="button"
                :label="t('settings.config.ocr_tesseract_test')"
                icon="pi pi-check-circle"
                severity="secondary"
                outlined
                size="small"
                :loading="tesseractTesting"
                @click="handleTestTesseract"
              />
            </div>
            <small class="help-text">{{ t('settings.config.ocr_tesseract_path_help') }}</small>
            <Message
              v-if="tesseractTestResult"
              :severity="tesseractTestResult.ok ? 'success' : 'error'"
              :closable="false"
            >
              <div v-if="tesseractTestResult.ok">
                <strong>{{ t('settings.config.ocr_tesseract_test_success') }}</strong>
                <div class="help-text">{{ t('settings.config.ocr_tesseract_version') }}: <code>{{ tesseractTestResult.version }}</code></div>
                <div class="help-text">{{ t('settings.config.ocr_tesseract_resolved_path') }}: <code>{{ tesseractTestResult.resolved_path }}</code></div>
                <div v-if="tesseractTestResult.languages?.length" class="help-text">
                  {{ t('settings.config.ocr_tesseract_languages') }} ({{ tesseractTestResult.languages.length }}): {{ tesseractTestResult.languages.join(', ') }}
                </div>
              </div>
              <div v-else>
                <strong>{{ t('settings.config.ocr_tesseract_test_failed') }}:</strong> {{ tesseractTestResult.error }}
              </div>
            </Message>
          </div>
        </div>

        <Message
          v-if="ocrTestResult"
          :severity="ocrTestResult.ok ? 'success' : 'error'"
          :closable="false"
        >
          <span v-if="ocrTestResult.ok">
            {{ t('settings.config.ocr_test_success', { count: ocrTestResult.models?.length || 0 }) }}
          </span>
          <span v-else>{{ t('settings.config.ocr_test_failed') }}: {{ ocrTestResult.error }}</span>
        </Message>

        <div class="form-actions">
          <Button type="submit" :label="t('save')" icon="pi pi-save" size="small" :loading="ocrSaving" />
        </div>
      </form>
    </section>

    <!-- 5b. OnlyOffice Online Document Editing -->
    <section class="cfg-card" data-testid="config-onlyoffice">
      <div class="section-head">
        <h2 v-html="DOMPurify.sanitize(t('settings.config.title_onlyoffice'))" />
        <Tag
          v-if="app"
          :value="app.onlyoffice_enabled ? t('enabled') : t('disabled')"
          :severity="app.onlyoffice_enabled ? 'success' : 'secondary'"
          data-testid="onlyoffice-status-tag"
        />
      </div>
      <p class="desc-text">{{ t('settings.config.message_onlyoffice') }}</p>
      <div v-if="app" class="btn-row">
        <Button
          v-if="!app.onlyoffice_enabled"
          :label="t('settings.config.enable_onlyoffice')"
          icon="pi pi-file-edit"
          size="small"
          :loading="ooSaving || ooTesting"
          data-testid="onlyoffice-enable-btn"
          @click="toggleOnlyOffice(true)"
        />
        <Button
          v-else
          :label="t('settings.config.disable_onlyoffice')"
          icon="pi pi-power-off"
          severity="danger"
          size="small"
          :loading="ooSaving"
          data-testid="onlyoffice-disable-btn"
          @click="toggleOnlyOffice(false)"
        />
      </div>

      <form v-if="ooConfig" class="cfg-form sub-panel" @submit.prevent="handleSaveOnlyOffice">
        <div class="form-row">
          <label for="oo-public-url" class="form-label">{{ t('settings.config.onlyoffice_public_url') }}</label>
          <div class="form-col">
            <div class="inline-pair">
              <InputText
                id="oo-public-url"
                v-model="ooConfig.public_url"
                fluid
                placeholder="https://office.example.com"
                data-testid="onlyoffice-public-url-input"
              />
              <Button
                type="button"
                :label="t('settings.config.onlyoffice_test_connection')"
                icon="pi pi-bolt"
                severity="secondary"
                outlined
                size="small"
                :loading="ooTesting"
                data-testid="onlyoffice-test-btn"
                @click="handleTestOnlyOffice(true)"
              />
            </div>
            <small class="help-text">{{ t('settings.config.onlyoffice_public_url_help') }}</small>
          </div>
        </div>

        <Message
          v-if="ooMixedContentWarning"
          severity="warn"
          :closable="false"
          data-testid="onlyoffice-mixed-content-warn"
        >
          <div>
            <strong>{{ t('settings.config.onlyoffice_mixed_content_title') }}</strong>
            <div>{{ t('settings.config.onlyoffice_mixed_content_warning') }}</div>
            <small class="help-text">{{ t('settings.config.onlyoffice_mixed_content_proxy_hint') }}</small>
          </div>
        </Message>

        <div class="form-row">
          <label for="oo-internal-url" class="form-label">{{ t('settings.config.onlyoffice_internal_url') }}</label>
          <div class="form-col">
            <InputText
              id="oo-internal-url"
              v-model="ooConfig.internal_url"
              fluid
              placeholder="http://onlyoffice"
              data-testid="onlyoffice-internal-url-input"
            />
            <small class="help-text">{{ t('settings.config.onlyoffice_internal_url_help') }}</small>
          </div>
        </div>

        <div class="form-row">
          <label for="oo-callback-url" class="form-label">{{ t('settings.config.onlyoffice_callback_url') }}</label>
          <div class="form-col">
            <InputText
              id="oo-callback-url"
              v-model="ooConfig.callback_url"
              fluid
              placeholder="http://vbear-docs:8080"
              data-testid="onlyoffice-callback-url-input"
            />
            <small class="help-text">{{ t('settings.config.onlyoffice_callback_url_help') }}</small>
          </div>
        </div>

        <Message
          v-if="ooLocalhostCallbackWarning"
          severity="warn"
          :closable="false"
          data-testid="onlyoffice-localhost-callback-warn"
        >
          <div>
            <strong>{{ t('settings.config.onlyoffice_localhost_callback_title') }}</strong>
            <div>{{ t('settings.config.onlyoffice_localhost_callback_warning') }}</div>
          </div>
        </Message>

        <div class="form-row">
          <label for="oo-jwt-secret" class="form-label">{{ t('settings.config.onlyoffice_jwt_secret') }}</label>
          <div class="form-col">
            <div class="inline-pair">
              <Password
                input-id="oo-jwt-secret"
                v-model="ooConfig.jwt_secret"
                :feedback="false"
                toggle-mask
                fluid
                data-testid="onlyoffice-jwt-secret-input"
                :input-props="{ autocomplete: 'new-password' }"
                :placeholder="ooConfig.jwt_secret_set && !ooConfig.clear_jwt_secret ? t('settings.config.onlyoffice_jwt_secret_saved') : t('settings.config.onlyoffice_jwt_secret_placeholder')"
              />
              <Button
                v-if="ooConfig.jwt_secret_set && !ooConfig.clear_jwt_secret"
                type="button"
                :label="t('settings.config.onlyoffice_clear_jwt_secret')"
                severity="secondary"
                outlined
                size="small"
                @click="ooConfig.clear_jwt_secret = true; ooConfig.jwt_secret = ''"
              />
            </div>
            <small class="help-text">{{ t('settings.config.onlyoffice_jwt_secret_help') }}</small>
          </div>
        </div>

        <div class="form-row">
          <span class="form-label" />
          <div class="form-col">
            <label class="check-label">
              <Checkbox v-model="ooConfig.trust_self_signed" binary data-testid="onlyoffice-trust-ssl-checkbox" />
              <span>{{ t('settings.config.onlyoffice_trust_self_signed') }}</span>
            </label>
            <small class="help-text">{{ t('settings.config.onlyoffice_trust_self_signed_help') }}</small>
          </div>
        </div>

        <div class="form-row">
          <span class="form-label">{{ t('settings.config.onlyoffice_editable_types') }}</span>
          <div class="form-col">
            <div class="oo-type-checks" data-testid="onlyoffice-editable-types">
              <label class="check-label">
                <Checkbox v-model="ooConfig.editable_types" value="word" data-testid="onlyoffice-type-word" />
                <span>Word (.docx, .odt)</span>
              </label>
              <label class="check-label">
                <Checkbox v-model="ooConfig.editable_types" value="cell" data-testid="onlyoffice-type-cell" />
                <span>Excel (.xlsx, .ods, .csv)</span>
              </label>
              <label class="check-label">
                <Checkbox v-model="ooConfig.editable_types" value="slide" data-testid="onlyoffice-type-slide" />
                <span>PowerPoint (.pptx, .odp)</span>
              </label>
              <label class="check-label">
                <Checkbox v-model="ooConfig.editable_types" value="pdf" data-testid="onlyoffice-type-pdf" />
                <span>PDF (.pdf, OnlyOffice 8.1+)</span>
              </label>
            </div>
            <small class="help-text">{{ t('settings.config.onlyoffice_editable_types_help') }}</small>
          </div>
        </div>

        <Message
          v-if="ooTestResult"
          :severity="ooTestResult.ok ? 'success' : 'error'"
          :closable="false"
          data-testid="onlyoffice-test-result"
        >
          <span v-if="ooTestResult.ok">
            <strong>{{ t('settings.config.onlyoffice_test_success') }}</strong>
            <span v-if="ooTestResult.version"> — OnlyOffice v{{ ooTestResult.version }}</span>
          </span>
          <span v-else>
            <strong>{{ t('settings.config.onlyoffice_test_failed') }}:</strong> {{ ooTestResult.error }}
          </span>
        </Message>

        <div class="form-actions btn-row">
          <Button
            type="submit"
            :label="app?.onlyoffice_enabled ? t('save') : t('settings.config.save_and_enable_onlyoffice')"
            icon="pi pi-save"
            size="small"
            :loading="ooSaving || ooTesting"
            data-testid="onlyoffice-save-btn"
          />
          <Button
            v-if="!app?.onlyoffice_enabled"
            type="button"
            :label="t('settings.config.save_disabled_onlyoffice')"
            severity="secondary"
            outlined
            size="small"
            :loading="ooSaving"
            data-testid="onlyoffice-save-draft-btn"
            @click="handleSaveOnlyOfficeDisabled"
          />
        </div>
      </form>
    </section>

    <!-- 5c. File Version Diff -->
    <section class="cfg-card" data-testid="config-file-diff">
      <div class="section-head">
        <h2 v-html="DOMPurify.sanitize(t('settings.config.title_file_diff'))" />
        <Tag
          v-if="app"
          :value="app.file_diff_enabled ? t('enabled') : t('disabled')"
          :severity="app.file_diff_enabled ? 'success' : 'secondary'"
          data-testid="file-diff-status-tag"
        />
      </div>
      <p class="desc-text">{{ t('settings.config.message_file_diff') }}</p>
      <div v-if="app" class="btn-row">
        <Button
          v-if="!app.file_diff_enabled"
          :label="t('settings.config.enable_file_diff')"
          icon="pi pi-arrows-h"
          size="small"
          :loading="fileDiffSaving"
          data-testid="file-diff-enable-btn"
          @click="toggleFileDiff(true)"
        />
        <Button
          v-else
          :label="t('settings.config.disable_file_diff')"
          icon="pi pi-power-off"
          severity="danger"
          size="small"
          :loading="fileDiffSaving"
          data-testid="file-diff-disable-btn"
          @click="toggleFileDiff(false)"
        />
      </div>

      <form v-if="fileDiffConfig" class="cfg-form sub-panel" @submit.prevent="handleSaveFileDiff">
        <div class="form-row">
          <span class="form-label">{{ t('settings.config.file_diff_types') }}</span>
          <div class="form-col">
            <div class="oo-type-checks" data-testid="file-diff-types">
              <label class="check-label">
                <Checkbox v-model="fileDiffConfig.types" value="word" data-testid="file-diff-type-word" />
                <span>Word (.docx, .odt)</span>
              </label>
              <label class="check-label">
                <Checkbox v-model="fileDiffConfig.types" value="excel" data-testid="file-diff-type-excel" />
                <span>Excel (.xlsx, .csv)</span>
              </label>
              <label class="check-label">
                <Checkbox v-model="fileDiffConfig.types" value="text" data-testid="file-diff-type-text" />
                <span>{{ t('settings.config.file_diff_type_text_label') }}</span>
              </label>
              <label class="check-label">
                <Checkbox v-model="fileDiffConfig.types" value="pdf" data-testid="file-diff-type-pdf" />
                <span>PDF (.pdf)</span>
              </label>
            </div>
            <small class="help-text">{{ t('settings.config.file_diff_types_help') }}</small>
          </div>
        </div>

        <div class="form-actions btn-row">
          <Button
            type="submit"
            :label="app?.file_diff_enabled ? t('save') : t('settings.config.save_and_enable_file_diff')"
            icon="pi pi-save"
            size="small"
            :loading="fileDiffSaving"
            data-testid="file-diff-save-btn"
          />
          <Button
            v-if="!app?.file_diff_enabled"
            type="button"
            :label="t('settings.config.save_disabled_file_diff')"
            severity="secondary"
            outlined
            size="small"
            :loading="fileDiffSaving"
            data-testid="file-diff-save-draft-btn"
            @click="handleSaveFileDiffDisabled"
          />
        </div>
      </form>
    </section>

    <!-- 6. Storage, Security & Watermark Toggles -->
    <section class="cfg-card">
      <h2 v-html="DOMPurify.sanitize(t('settings.config.title_storage'))" />
      <div v-if="app?.storage_path" class="path-banner">
        <i class="pi pi-server" />
        <strong>{{ t('settings.config.storage_path_label') }}:</strong>
        <code>{{ app.storage_path }}</code>
      </div>

      <!-- File Encryption -->
      <div class="toggle-block">
        <div class="section-head">
          <h3>{{ t('settings.config.title_file_encrypt') }}</h3>
          <Tag
            v-if="app"
            :value="app.file_encrypt ? t('settings.config.file_encrypt_mode_encrypted') : t('settings.config.file_encrypt_mode_unencrypted')"
            :severity="app.file_encrypt ? 'warn' : 'info'"
          />
          <Tag
            v-if="app?.file_encrypt_locked"
            :value="t('settings.config.file_encrypt_locked_badge')"
            icon="pi pi-lock"
            severity="secondary"
          />
        </div>
        <p class="desc-text">{{ t('settings.config.message_file_encrypt') }}</p>
        <div v-if="app && !app.file_encrypt_locked" class="btn-row">
          <Button :label="t('settings.config.lock_unencrypted_btn')" icon="pi pi-lock" size="small" @click="handleLockFileEncrypt(false)" />
          <Button :label="t('settings.config.lock_encrypted_btn')" icon="pi pi-lock" severity="warn" size="small" @click="handleLockFileEncrypt(true)" />
        </div>
      </div>

      <Divider />

      <!-- Permanent Delete -->
      <div class="toggle-block">
        <div class="section-head">
          <h3>{{ t('settings.config.title_file_delete') }}</h3>
          <Tag
            v-if="app"
            :value="app.file_delete ? t('settings.config.file_delete_permanent') : t('settings.config.file_delete_recycle')"
            :severity="app.file_delete ? 'danger' : 'success'"
          />
        </div>
        <p class="desc-text">{{ t('settings.config.message_file_delete') }}</p>
        <div v-if="app">
          <Button
            v-if="!app.file_delete"
            :label="t('settings.config.enable_file_delete')"
            severity="danger"
            size="small"
            @click="toggleStorageSetting(setFileDeleteMode, true)"
          />
          <Button
            v-else
            :label="t('settings.config.disable_file_delete')"
            size="small"
            @click="toggleStorageSetting(setFileDeleteMode, false)"
          />
        </div>
      </div>

      <Divider />

      <!-- Duplicate Filenames -->
      <div class="toggle-block">
        <div class="section-head">
          <h3>{{ t('settings.config.title_file_duplicate') }}</h3>
          <Tag
            v-if="app"
            :value="app.file_duplicate ? t('settings.config.status_allowed') : t('settings.config.status_not_allowed')"
            :severity="app.file_duplicate ? 'success' : 'danger'"
          />
        </div>
        <p class="desc-text">{{ t('settings.config.message_file_duplicate') }}</p>
        <div v-if="app">
          <Button
            v-if="!app.file_duplicate"
            :label="t('settings.config.enable_file_duplicate')"
            size="small"
            @click="toggleStorageSetting(setFileDuplicateMode, true)"
          />
          <Button
            v-else
            :label="t('settings.config.disable_file_duplicate')"
            severity="danger"
            size="small"
            @click="toggleStorageSetting(setFileDuplicateMode, false)"
          />
        </div>
      </div>

      <Divider />

      <!-- File Download -->
      <div class="toggle-block">
        <div class="section-head">
          <h3>{{ t('settings.config.title_file_download') }}</h3>
          <Tag
            v-if="app"
            :value="app.file_download ? t('settings.config.file_download_enabled') : t('settings.config.file_download_disabled')"
            :severity="app.file_download ? 'success' : 'danger'"
          />
        </div>
        <p class="desc-text">{{ t('settings.config.message_file_download') }}</p>
        <div v-if="app">
          <Button
            v-if="!app.file_download"
            :label="t('settings.config.enable_file_download')"
            size="small"
            @click="toggleStorageSetting(setFileDownloadMode, true)"
          />
          <Button
            v-else
            :label="t('settings.config.disable_file_download')"
            severity="danger"
            size="small"
            @click="toggleStorageSetting(setFileDownloadMode, false)"
          />
        </div>
      </div>

      <Divider />

      <!-- Group View All -->
      <div class="toggle-block">
        <div class="section-head">
          <h3>{{ t('settings.config.title_group_view_all') }}</h3>
          <Tag
            v-if="app"
            :value="app.group_view_all ? t('settings.config.status_allowed') : t('settings.config.status_not_allowed')"
            :severity="app.group_view_all ? 'success' : 'danger'"
          />
        </div>
        <p class="desc-text">{{ t('settings.config.message_group_view_all') }}</p>
        <div v-if="app">
          <Button
            v-if="!app.group_view_all"
            :label="t('settings.config.enable_group_view_all')"
            size="small"
            @click="toggleStorageSetting(setGroupViewAllMode, true)"
          />
          <Button
            v-else
            :label="t('settings.config.disable_group_view_all')"
            severity="danger"
            size="small"
            @click="toggleStorageSetting(setGroupViewAllMode, false)"
          />
        </div>
      </div>

      <!-- User Delegation Self-Management Toggle -->
      <div class="toggle-block" data-testid="config-delegation-self-manage">
        <div class="section-head">
          <h3>{{ t('settings.config.title_delegation_self_manage') }}</h3>
          <Tag
            v-if="app"
            :value="app.user_delegation_self_manage ? t('settings.config.status_allowed') : t('settings.config.status_not_allowed')"
            :severity="app.user_delegation_self_manage ? 'success' : 'secondary'"
            data-testid="delegation-self-manage-status-tag"
          />
        </div>
        <p class="desc-text">{{ t('settings.config.message_delegation_self_manage') }}</p>
        <div v-if="app">
          <Button
            v-if="!app.user_delegation_self_manage"
            :label="t('settings.config.enable_delegation_self_manage')"
            size="small"
            data-testid="delegation-self-manage-enable-btn"
            @click="toggleStorageSetting(setUserDelegationSelfManageMode, true)"
          />
          <Button
            v-else
            :label="t('settings.config.disable_delegation_self_manage')"
            severity="danger"
            size="small"
            data-testid="delegation-self-manage-disable-btn"
            @click="toggleStorageSetting(setUserDelegationSelfManageMode, false)"
          />
        </div>
      </div>

      <!-- Personal Tag Space Global Toggle -->
      <div class="toggle-block" data-testid="config-personal-tag-space">
        <div class="section-head">
          <h3>{{ t('settings.config.title_personal_tag_space') }}</h3>
          <Tag
            v-if="app"
            :value="app.personal_tag_space_enabled !== false ? t('enabled') : t('disabled')"
            :severity="app.personal_tag_space_enabled !== false ? 'success' : 'secondary'"
            data-testid="personal-tag-space-status-tag"
          />
        </div>
        <p class="desc-text">{{ t('settings.config.message_personal_tag_space') }}</p>
        <div v-if="app">
          <Button
            v-if="app.personal_tag_space_enabled === false"
            :label="t('settings.config.enable_personal_tag_space')"
            size="small"
            data-testid="personal-tag-space-enable-btn"
            @click="toggleStorageSetting(setPersonalTagSpaceMode, true)"
          />
          <Button
            v-else
            :label="t('settings.config.disable_personal_tag_space')"
            severity="danger"
            size="small"
            data-testid="personal-tag-space-disable-btn"
            @click="toggleStorageSetting(setPersonalTagSpaceMode, false)"
          />
        </div>
      </div>

      <Divider />

      <!-- Preview Watermark -->
      <div class="toggle-block">
        <div class="section-head">
          <h3>{{ t('settings.config.title_preview_watermark') }}</h3>
          <Tag
            v-if="app"
            :value="app.preview_watermark_enabled ? t('enabled') : t('disabled')"
            :severity="app.preview_watermark_enabled ? 'success' : 'danger'"
          />
        </div>
        <p class="desc-text">{{ t('settings.config.message_preview_watermark') }}</p>
        <div v-if="app" class="btn-row">
          <Button
            v-if="!app.preview_watermark_enabled"
            :label="t('settings.config.enable_preview_watermark')"
            size="small"
            @click="toggleWatermark(true)"
          />
          <Button
            v-else
            :label="t('settings.config.disable_preview_watermark')"
            severity="danger"
            size="small"
            @click="toggleWatermark(false)"
          />
        </div>
        <form v-if="app?.preview_watermark_enabled" class="cfg-form sub-panel" @submit.prevent="handleSaveWatermark">
          <div class="form-row">
            <label class="form-label">{{ t('settings.config.watermark_date_format') }}</label>
            <div class="form-col">
              <InputText v-model="watermark.date_format" maxlength="100" fluid placeholder="dd MMM yyyy" />
              <div class="btn-row">
                <Button
                  v-for="preset in ['dd MMM yyyy', 'MMM dd, yyyy', 'dd-MMM-yyyy', 'yyyy-MM-dd']"
                  :key="preset"
                  type="button"
                  :label="preset"
                  severity="secondary"
                  outlined
                  size="small"
                  @click="watermark.date_format = preset"
                />
              </div>
              <small class="help-text">
                {{ t('settings.config.watermark_preview_label') }}: <code>{{ watermarkPreview }}</code>
              </small>
            </div>
          </div>
          <div class="form-actions">
            <Button type="submit" :label="t('save')" icon="pi pi-check" size="small" />
            <span v-if="watermarkSaved" class="saved-ok">
              <i class="pi pi-check" /> {{ t('settings.config.watermark_saved') }}
            </span>
          </div>
        </form>
      </div>
    </section>

    <!-- 7. Branding & Theme -->
    <section class="cfg-card">
      <h2 v-html="DOMPurify.sanitize(t('settings.config.title_theme'))" />
      <form class="cfg-form" @submit.prevent="handleSaveTheme">
        <div class="form-row">
          <label class="form-label">{{ t('settings.config.application_name') }}</label>
          <div class="form-col">
            <InputText v-model="themeForm.name" fluid />
          </div>
        </div>
        <div class="form-row">
          <label class="form-label">{{ t('settings.config.main_color') }}</label>
          <div class="form-col inline-pair">
            <input v-model="themeForm.color" type="color" class="color-swatch" />
            <code>{{ themeForm.color }}</code>
          </div>
        </div>
        <div class="form-row">
          <label class="form-label">{{ t('settings.config.custom_css') }}</label>
          <div class="form-col">
            <Textarea
              v-model="themeForm.css"
              rows="4"
              fluid
              :placeholder="t('settings.config.custom_css_placeholder')"
            />
          </div>
        </div>
        <div class="form-actions">
          <Button type="submit" :label="t('save')" icon="pi pi-check" size="small" />
        </div>
      </form>

      <Divider />

      <div class="cfg-form">
        <div class="form-row">
          <label class="form-label">{{ t('settings.config.logo') }}</label>
          <div class="form-col inline-pair">
            <input type="file" accept="image/gif,image/png,image/jpeg" @change="onFilePick('logo', $event)" />
            <Button
              :label="t('send')"
              icon="pi pi-upload"
              severity="secondary"
              outlined
              size="small"
              :disabled="!logoFile || sendingImage"
              @click="handleUploadImage('logo')"
            />
          </div>
        </div>
        <div class="form-row">
          <label class="form-label">{{ t('settings.config.background_image') }}</label>
          <div class="form-col inline-pair">
            <input type="file" accept="image/gif,image/png,image/jpeg" @change="onFilePick('background', $event)" />
            <Button
              :label="t('send')"
              icon="pi pi-upload"
              severity="secondary"
              outlined
              size="small"
              :disabled="!bgFile || sendingImage"
              @click="handleUploadImage('background')"
            />
          </div>
        </div>
      </div>
    </section>

    <!-- 8. SMTP & Email -->
    <section class="cfg-card">
      <h2 v-html="DOMPurify.sanitize(t('settings.config.title_smtp'))" />
      <form class="cfg-form" @submit.prevent="handleSaveSmtp">
        <div class="form-row">
          <label class="form-label">{{ t('settings.config.smtp_hostname') }}</label>
          <div class="form-col"><InputText v-model="smtp.hostname" fluid placeholder="localhost" /></div>
        </div>
        <div class="form-row">
          <label class="form-label">{{ t('settings.config.smtp_port') }}</label>
          <div class="form-col short-col"><InputNumber v-model="smtp.port as number | null" :use-grouping="false" fluid placeholder="587" /></div>
        </div>
        <div class="form-row">
          <label class="form-label">{{ t('settings.config.smtp_security') }}</label>
          <div class="form-col">
            <Select v-model="smtp.security" :options="smtpSecurityOptions" option-label="label" option-value="value" fluid />
            <small class="help-text">{{ t('settings.config.smtp_security_help') }}</small>
          </div>
        </div>
        <div class="form-row">
          <label class="form-label">{{ t('settings.config.smtp_username') }}</label>
          <div class="form-col">
            <InputText v-model="smtp.username" autocomplete="off" fluid />
            <small class="help-text">{{ t('settings.config.smtp_username_help') }}</small>
          </div>
        </div>
        <div class="form-row">
          <label class="form-label">{{ t('settings.config.smtp_password') }}</label>
          <div class="form-col">
            <Password v-model="smtp.password" :feedback="false" toggle-mask fluid :input-props="{ autocomplete: 'new-password' }" />
            <small class="help-text">{{ t('settings.config.smtp_password_help') }}</small>
          </div>
        </div>
        <div class="form-row">
          <label class="form-label">{{ t('settings.config.smtp_from_name') }}</label>
          <div class="form-col">
            <InputText v-model="smtp.from_name" fluid placeholder="VBear" />
            <small class="help-text">{{ t('settings.config.smtp_from_name_help') }}</small>
          </div>
        </div>
        <div class="form-row">
          <label class="form-label">{{ t('settings.config.smtp_from') }}</label>
          <div class="form-col"><InputText v-model="smtp.from" type="email" fluid /></div>
        </div>
        <div class="form-actions">
          <Button type="submit" :label="t('save')" icon="pi pi-check" size="small" />
        </div>
      </form>

      <Divider />

      <div class="cfg-form">
        <div class="form-row">
          <label class="form-label">{{ t('settings.config.smtp_test_to') }}</label>
          <div class="form-col">
            <div class="inline-pair">
              <InputText v-model="smtp.test_to" type="email" placeholder="admin@example.com" fluid />
              <Button
                type="button"
                :label="t('settings.config.smtp_test_btn')"
                icon="pi pi-send"
                size="small"
                :loading="testingSmtp"
                @click="handleTestSmtp"
              />
            </div>
            <small class="help-text">{{ t('settings.config.smtp_test_help') }}</small>
          </div>
        </div>
      </div>
    </section>

    <!-- 8b. Centralized Notification & Email Policy Settings -->
    <section class="cfg-card" data-testid="config-notifications">
      <h2><i class="pi pi-bell" /> {{ t('settings.config.notification_settings_title') }}</h2>
      <p class="desc-text">{{ t('settings.config.notification_settings_desc') }}</p>

      <form class="cfg-form" @submit.prevent="handleSaveNotificationConfig">
        <div class="form-row">
          <span class="form-label">{{ t('settings.config.notification_email_switches') }}</span>
          <div class="form-col" style="display: flex; flex-direction: column; gap: 12px;">
            <div class="check-field">
              <label class="check-label">
                <Checkbox v-model="notifConfig.workflow_email_enabled" binary data-testid="cfg-workflow-email-cb" />
                <span>{{ t('settings.config.workflow_email_enabled') }}</span>
              </label>
              <small class="help-text">{{ t('settings.config.workflow_email_enabled_help') }}</small>
            </div>
            <div class="check-field">
              <label class="check-label">
                <Checkbox v-model="notifConfig.item_notify_email_enabled" binary data-testid="cfg-item-notify-email-cb" />
                <span>{{ t('settings.config.item_notify_email_enabled') }}</span>
              </label>
              <small class="help-text">{{ t('settings.config.item_notify_email_enabled_help') }}</small>
            </div>
          </div>
        </div>

        <div class="form-row">
          <label class="form-label">{{ t('settings.config.notification_retention_days') }}</label>
          <div class="form-col">
            <div class="short-col">
              <InputNumber
                v-model="notifConfig.notification_retention_days"
                :min="0"
                :max="3650"
                :use-grouping="false"
                fluid
                data-testid="cfg-notification-retention-input"
              />
            </div>
            <small class="help-text">{{ t('settings.config.notification_retention_days_help') }}</small>
          </div>
        </div>

        <div class="form-actions">
          <Button
            type="submit"
            :label="t('save')"
            icon="pi pi-check"
            size="small"
            :loading="savingNotifConfig"
            data-testid="cfg-notification-save-btn"
          />
        </div>
      </form>
    </section>

    <!-- 9. System Webhooks & Loopback Toggle -->
    <section class="cfg-card" data-testid="config-webhooks">
      <h2 v-html="DOMPurify.sanitize(t('settings.config.webhooks'))" />
      <p class="desc-text">{{ t('settings.config.webhooks_explain') }}</p>

      <div v-if="app" class="loopback-box">
        <label class="check-label">
          <Checkbox
            :model-value="Boolean(app.webhook_allow_loopback)"
            binary
            @update:model-value="handleToggleLoopback(Boolean($event))"
          />
          <strong>{{ t('settings.config.webhook_allow_loopback') }}</strong>
        </label>
        <small class="help-text">{{ t('settings.config.webhook_allow_loopback_help') }}</small>
      </div>

      <form class="cfg-form" @submit.prevent="handleAddWebhook">
        <div class="form-row">
          <label class="form-label">{{ t('settings.config.webhook_event') }}</label>
          <div class="form-col">
            <Select v-model="newWebhook.event" :options="webhookEvents" fluid />
          </div>
        </div>
        <div class="form-row">
          <label class="form-label">{{ t('settings.config.webhook_url') }}</label>
          <div class="form-col">
            <InputText v-model="newWebhook.url" fluid placeholder="https://example.com/webhook" />
          </div>
        </div>
        <div class="form-actions">
          <Button
            type="submit"
            :label="t('settings.config.webhook_add')"
            icon="pi pi-plus"
            size="small"
            :disabled="!newWebhook.url.trim()"
          />
        </div>
      </form>

      <div v-if="webhooks.length > 0" class="table-wrap">
        <table class="fbv-table">
          <thead>
            <tr>
              <th>{{ t('settings.config.webhook_event') }}</th>
              <th>{{ t('settings.config.webhook_url') }}</th>
              <th>{{ t('settings.config.webhook_create_date') }}</th>
              <th />
            </tr>
          </thead>
          <tbody>
            <tr v-for="w in webhooks" :key="w.id">
              <td><code>{{ w.event }}</code></td>
              <td>{{ w.url }}</td>
              <td class="help-text">{{ w.create_date ? formatDate(w.create_date) : '-' }}</td>
              <td class="text-right">
                <Button icon="pi pi-trash" severity="danger" text size="small" @click="handleDeleteWebhook(w)" />
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <!-- 10. Desktop Tray Client (Intranet CIDR Allowlist for Pending Count) -->
    <section class="cfg-card" data-testid="config-pending-count-intranet">
      <div class="section-head">
        <h2><i class="pi pi-desktop" /> {{ t('settings.config.pending_intranet_title') }}</h2>
        <Tag
          v-if="app"
          :value="app.pending_count_intranet_enabled ? t('settings.config.status_allowed') : t('settings.config.status_not_allowed')"
          :severity="app.pending_count_intranet_enabled ? 'success' : 'secondary'"
          data-testid="pending-intranet-status-tag"
        />
      </div>
      <p class="desc-text">{{ t('settings.config.pending_intranet_desc') }}</p>

      <form class="cfg-form" @submit.prevent="handleSavePendingIntranetConfig">
        <div class="form-row">
          <span class="form-label">{{ t('settings.config.pending_intranet_enable_label') }}</span>
          <div class="form-col">
            <label class="check-label">
              <Checkbox
                v-model="pendingIntranetConfig.enabled"
                binary
                data-testid="cfg-pending-intranet-enabled-cb"
              />
              <span>{{ t('settings.config.pending_intranet_enable_cb') }}</span>
            </label>
            <small class="help-text">{{ t('settings.config.pending_intranet_security_note') }}</small>
          </div>
        </div>

        <div class="form-row">
          <label class="form-label">{{ t('settings.config.pending_intranet_cidrs_label') }}</label>
          <div class="form-col">
            <Textarea
              v-model="pendingIntranetConfig.cidrs"
              rows="3"
              fluid
              :placeholder="pendingIntranetConfig.suggested_cidrs"
              data-testid="cfg-pending-intranet-cidrs-input"
            />
            <div style="display: flex; align-items: center; gap: 10px; flex-wrap: wrap; margin-top: 6px;">
              <Button
                type="button"
                :label="t('settings.config.pending_intranet_fill_suggested')"
                severity="secondary"
                outlined
                size="small"
                @click="applySuggestedIntranetCidrs"
              />
              <small class="help-text">{{ t('settings.config.pending_intranet_cidrs_help') }}</small>
            </div>
          </div>
        </div>

        <div class="form-actions">
          <Button
            type="submit"
            :label="t('save')"
            icon="pi pi-check"
            size="small"
            :loading="savingPendingIntranet"
            data-testid="cfg-pending-intranet-save-btn"
          />
        </div>
      </form>
    </section>

    <OrgLabelsDialog v-model:visible="orgLabelsOpen" @saved="showSavedToast()" />
  </div>
</template>

<style scoped>
.settings-config {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.cfg-card {
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border-color);
  border-radius: 10px;
  padding: 18px 20px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.cfg-card h2 {
  margin: 0;
  font-size: 1.2rem;
}

.cfg-card h3 {
  margin: 0;
  font-size: 1.02rem;
}

.section-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.desc-text {
  margin: 0;
  font-size: 0.9rem;
  color: var(--fbv-text-muted);
}

.cfg-form {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.sub-panel {
  padding: 12px 14px;
  border-radius: 8px;
  background: var(--fbv-surface-subtle);
  border: 1px solid var(--fbv-border-color);
}

.form-row {
  display: grid;
  grid-template-columns: 180px minmax(0, 1fr);
  gap: 12px;
  align-items: start;
}

.form-label {
  font-weight: 600;
  font-size: 0.88rem;
  text-align: right;
  padding-top: 6px;
}

.form-col {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
  width: 100%;
  max-width: 580px;
}

.form-col :deep(.p-select),
.form-col :deep(.p-multiselect) {
  max-width: 100%;
  min-width: 0;
}

.form-col :deep(.p-select-label) {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  min-width: 0;
}

.short-col {
  max-width: 180px;
}

.form-actions {
  padding-left: 192px;
  display: flex;
  align-items: center;
  gap: 10px;
}

.btn-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.inline-pair {
  display: flex;
  align-items: center;
  gap: 8px;
}

.inline-pair > :deep(.p-inputtext),
.inline-pair > :deep(.p-password) {
  flex: 1 1 0%;
  min-width: 0;
}

.inline-pair :deep(.p-password-input) {
  width: 100%;
  padding-right: 2.5rem;
}

.inline-pair > :deep(.p-button) {
  flex-shrink: 0;
  white-space: nowrap;
}

.help-text {
  display: block;
  color: var(--fbv-text-muted);
  font-size: 0.8rem;
  line-height: 1.45;
}

.check-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.check-label {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
  font-size: 0.9rem;
}

.ext-link-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 12px;
  border-radius: 6px;
  border: 1px solid var(--fbv-border-color);
  color: var(--fbv-text);
  text-decoration: none;
  font-size: 0.86rem;
}

.wf-mgr-box,
.loopback-box {
  padding: 12px 14px;
  border-radius: 8px;
  background: var(--fbv-surface-subtle);
  border: 1px solid var(--fbv-border-color);
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.chip-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.mgr-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--p-primary-color) 14%, transparent);
  color: var(--p-primary-color);
  font-size: 0.84rem;
  font-weight: 600;
}

.chip-x {
  background: transparent;
  border: none;
  color: inherit;
  cursor: pointer;
  padding: 0;
}

.picker-wrap {
  position: relative;
  max-width: 420px;
}

.picker-dropdown {
  position: absolute;
  top: calc(100% + 4px);
  left: 0;
  right: 0;
  max-height: 220px;
  overflow-y: auto;
  background: var(--fbv-surface-card);
  border: 1px solid var(--fbv-border-color);
  border-radius: 8px;
  box-shadow: 0 8px 20px rgba(0, 0, 0, 0.16);
  z-index: 30;
}

.picker-empty {
  padding: 10px;
  text-align: center;
  font-size: 0.84rem;
  color: var(--fbv-text-muted);
}

.picker-item {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  background: transparent;
  border: none;
  border-bottom: 1px solid var(--fbv-border-color);
  color: var(--fbv-text);
  cursor: pointer;
  text-align: left;
  font-family: inherit;
}

.picker-item:hover {
  background: var(--fbv-surface-subtle);
}

.saved-ok {
  color: var(--p-green-600, #16a34a);
  font-size: 0.85rem;
  font-weight: 600;
}

.path-banner {
  padding: 10px 12px;
  border-radius: 6px;
  background: var(--fbv-surface-subtle);
  border: 1px solid var(--fbv-border-color);
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 0.88rem;
}

.toggle-block {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.oo-type-checks {
  display: flex;
  flex-wrap: wrap;
  gap: 10px 18px;
}

.color-swatch {
  width: 44px;
  height: 34px;
  border: 1px solid var(--fbv-border-color);
  border-radius: 6px;
  padding: 2px;
  cursor: pointer;
  background: transparent;
}

.table-wrap {
  overflow-x: auto;
}

.fbv-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.88rem;
}

.fbv-table th,
.fbv-table td {
  padding: 8px 10px;
  border-bottom: 1px solid var(--fbv-border-color);
  text-align: left;
}

.text-right {
  text-align: right !important;
}

@media (max-width: 768px) {
  .form-row {
    grid-template-columns: minmax(0, 1fr);
    gap: 4px;
  }

  .form-col {
    max-width: 100%;
  }

  .form-label {
    text-align: left;
    padding-top: 0;
  }

  .form-actions {
    padding-left: 0;
  }
}
</style>

<script setup lang="ts">
import { computed, nextTick, onUnmounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import DOMPurify from 'dompurify'
import Dialog from 'primevue/dialog'
import Button from 'primevue/button'
import ProgressSpinner from 'primevue/progressspinner'
import Message from 'primevue/message'
import { fetchFileTextContent, fileDataUrl, filePdfPreviewUrl, type FileItem } from '@/api/file'
import {
  buildOnlyOfficeEditorUrl,
  isOnlyOfficeEditable,
  isOnlyOfficeViewable,
} from '@/api/onlyoffice'
import type { DocumentDetail } from '@/api/document'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import {
  buildWatermarkStyle,
  canDownloadFile,
  formatFileSize,
  isAudioMime,
  isHtmlFile,
  isMarkdownFile,
  isPdfConvertible,
  isTextReaderFile,
  isVideoMime,
  renderSafeMarkdown,
} from '@/utils/format'

const props = withDefaults(
  defineProps<{
    visible: boolean
    files: FileItem[]
    activeFileId?: string
    document?: Partial<DocumentDetail> | null
    shareId?: string
    shareAllowExport?: boolean
  }>(),
  {
    activeFileId: '',
    document: null,
    shareId: undefined,
    shareAllowExport: undefined,
  },
)

const emit = defineEmits<{
  (e: 'update:visible', val: boolean): void
  (e: 'update:activeFileId', val: string): void
}>()

const { t } = useI18n()
const appStore = useAppStore()
const authStore = useAuthStore()

const currentIndex = ref(0)
const loading = ref(false)
const loadError = ref('')
const pdfUnavailable = ref(false)
const webImgError = ref(false)
const imageScale = ref(1.0)

// Text / Markdown / HTML / OCR state
const textContent = ref('')
const textPageNum = ref(1)
const textTotalPages = ref(1)
const textFontSize = ref(15)
const showRawSource = ref(false)
const showOcrText = ref(false)

// PDF.js state
const pdfStageRef = ref<HTMLElement | null>(null)
const pdfCanvas = ref<HTMLCanvasElement | null>(null)
const pdfPageNum = ref(1)
const pdfTotalPages = ref(0)
const pdfScale = ref(1.2)
const pdfRotation = ref(0)
let pdfDocInstance: { numPages: number; getPage: (n: number) => Promise<unknown>; destroy?: () => Promise<void> } | null = null
let currentRenderTask: { cancel: () => void; promise: Promise<void> } | null = null
let pdfLoadSeq = 0
let pdfRenderSeq = 0

const currentFile = computed<FileItem | null>(() => props.files[currentIndex.value] ?? null)

const downloadable = computed(() =>
  canDownloadFile(appStore.info, authStore.user, currentFile.value, props.document, props.shareAllowExport),
)

const onlyOfficeAllowed = computed(
  () =>
    !props.shareId &&
    Boolean(appStore.info?.onlyoffice_enabled) &&
    !authStore.isAnonymous &&
    authStore.user?.username !== 'guest' &&
    Boolean(props.document?.id),
)

const canOnlyOfficeEdit = computed(() => {
  const f = currentFile.value
  return (
    Boolean(f) &&
    onlyOfficeAllowed.value &&
    Boolean(props.document?.writable) &&
    !authStore.isImpersonating &&
    !appStore.isBackingUp &&
    !appStore.isRestoring &&
    f?.latest_version !== false &&
    isOnlyOfficeEditable(f?.name, appStore.info?.onlyoffice_editable_types)
  )
})

const canOnlyOfficeView = computed(() => {
  const f = currentFile.value
  return Boolean(f) && onlyOfficeAllowed.value && isOnlyOfficeViewable(f?.name)
})

function openCurrentInOnlyOffice(mode: 'edit' | 'view') {
  const f = currentFile.value
  const docId = props.document?.id
  if (!f || !docId) return
  window.open(buildOnlyOfficeEditorUrl(docId, f.id, mode), '_blank', 'noopener')
}

const watermarkStyle = computed(() => buildWatermarkStyle(appStore.info, authStore.user))

const isMd = computed(() => isMarkdownFile(currentFile.value?.mimetype, currentFile.value?.name))
const isHtml = computed(() => isHtmlFile(currentFile.value?.mimetype, currentFile.value?.name))
const isTextReader = computed(() => isTextReaderFile(currentFile.value?.mimetype, currentFile.value?.name))
const isPdfDoc = computed(
  () =>
    !showOcrText.value
    && !isTextReader.value
    && isPdfConvertible(
      currentFile.value?.mimetype,
      currentFile.value?.name,
      Boolean(appStore.info?.onlyoffice_enabled),
    ),
)
const isVideo = computed(() => !showOcrText.value && isVideoMime(currentFile.value?.mimetype))
const isAudio = computed(() => !showOcrText.value && isAudioMime(currentFile.value?.mimetype))
const isWebPreview = computed(() => !showOcrText.value && !isTextReader.value && !isPdfDoc.value && !isVideo.value && !isAudio.value)
const showTextPanel = computed(() => isTextReader.value || showOcrText.value)

const renderedMarkdownHtml = computed(() =>
  DOMPurify.sanitize(renderSafeMarkdown(textContent.value)),
)

const sandboxedHtmlSrcdoc = computed(() => {
  const selectCss = downloadable.value
    ? 'user-select: text; -webkit-user-select: text;'
    : 'user-select: none !important; -webkit-user-select: none !important;'
  const guardStyle = `<style>html, body { font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "Noto Sans TC", sans-serif; font-size: ${textFontSize.value}px; margin: 16px; color: #222; background: #fff; ${selectCss} }</style>`
  return guardStyle + (textContent.value || '')
})

const rawUrl = computed(() =>
  currentFile.value ? fileDataUrl(currentFile.value.id, { share: props.shareId, ts: currentFile.value.thumbTimestamp }) : '',
)

const webUrl = computed(() =>
  currentFile.value
    ? fileDataUrl(currentFile.value.id, { size: 'web', share: props.shareId, ts: currentFile.value.thumbTimestamp })
    : '',
)

const pdfPreviewUrl = computed(() =>
  currentFile.value ? filePdfPreviewUrl(currentFile.value.id, props.shareId) : '',
)

const downloadUrl = computed(() =>
  currentFile.value ? fileDataUrl(currentFile.value.id, { share: props.shareId, download: true }) : '',
)

function onKeyDown(e: KeyboardEvent) {
  if (!props.visible) return
  if (e.key === 'ArrowLeft' && currentIndex.value > 0) {
    goToIndex(currentIndex.value - 1)
    return
  }
  if (e.key === 'ArrowRight' && currentIndex.value < props.files.length - 1) {
    goToIndex(currentIndex.value + 1)
    return
  }
  if (e.ctrlKey || e.metaKey) {
    const k = (e.key || '').toLowerCase()
    if (k === 's' || k === 'p') {
      e.preventDefault()
      e.stopPropagation()
    } else if (!downloadable.value && (k === 'c' || k === 'a')) {
      e.preventDefault()
      e.stopPropagation()
    }
  }
}

function attachGuards(active: boolean) {
  if (typeof window === 'undefined') return
  if (active) {
    window.addEventListener('keydown', onKeyDown, true)
  } else {
    window.removeEventListener('keydown', onKeyDown, true)
  }
}

async function cancelRenderTask() {
  if (currentRenderTask) {
    const prev = currentRenderTask
    currentRenderTask = null
    try {
      prev.cancel()
      await prev.promise
    } catch {
      // Expected RenderingCancelledException
    }
  }
}

async function cleanupPdf() {
  pdfLoadSeq++
  pdfRenderSeq++
  await cancelRenderTask()
  if (pdfDocInstance?.destroy) {
    try {
      await pdfDocInstance.destroy()
    } catch {
      // Ignore cleanup errors
    }
  }
  pdfDocInstance = null
  pdfTotalPages.value = 0
  pdfPageNum.value = 1
}

async function renderPdfPage(num: number) {
  const mySeq = ++pdfRenderSeq
  await cancelRenderTask()
  if (mySeq !== pdfRenderSeq || !pdfDocInstance || !pdfCanvas.value) return

  const page = (await pdfDocInstance.getPage(num)) as {
    rotate?: number
    getViewport: (o: { scale: number; rotation?: number }) => { width: number; height: number }
    render: (o: { canvasContext: CanvasRenderingContext2D; viewport: { width: number; height: number } }) => {
      cancel: () => void
      promise: Promise<void>
    }
  }
  if (mySeq !== pdfRenderSeq || !pdfCanvas.value) return

  const effectiveRotation = ((page.rotate || 0) + pdfRotation.value) % 360
  const viewport = page.getViewport({ scale: pdfScale.value, rotation: effectiveRotation })
  const canvas = pdfCanvas.value
  const ctx = canvas.getContext('2d')
  if (!ctx) return
  canvas.width = viewport.width
  canvas.height = viewport.height

  const task = page.render({ canvasContext: ctx, viewport })
  currentRenderTask = task
  try {
    await task.promise
  } catch (err) {
    const name = (err as { name?: string })?.name
    if (name !== 'RenderingCancelledException') {
      throw err
    }
  } finally {
    if (currentRenderTask === task) {
      currentRenderTask = null
    }
  }
}

async function loadPdfDocument() {
  await cleanupPdf()
  const myLoadSeq = ++pdfLoadSeq
  loading.value = true
  loadError.value = ''
  pdfUnavailable.value = false
  try {
    const pdfjs = await import('pdfjs-dist')
    const workerUrl = new URL('pdfjs-dist/build/pdf.worker.min.mjs', import.meta.url).toString()
    pdfjs.GlobalWorkerOptions.workerSrc = workerUrl
    const loadingTask = pdfjs.getDocument({ url: pdfPreviewUrl.value, withCredentials: true })
    const doc = (await loadingTask.promise) as unknown as typeof pdfDocInstance
    if (myLoadSeq !== pdfLoadSeq) {
      try { await doc?.destroy?.() } catch {}
      return
    }
    pdfDocInstance = doc
    pdfTotalPages.value = pdfDocInstance?.numPages ?? 0
    pdfPageNum.value = 1
    pdfRotation.value = 0
    loading.value = false
    await nextTick()
    if (myLoadSeq !== pdfLoadSeq) return
    await fitPdfWidth()
  } catch (err) {
    if (myLoadSeq !== pdfLoadSeq) return
    const status = (err as { status?: number })?.status
    const errName = (err as { name?: string })?.name || ''
    const errMsg = err instanceof Error ? err.message : ''
    if (status === 404 || errName === 'MissingPDFException' || errMsg.includes('(404)')) {
      pdfUnavailable.value = true
      loadError.value = ''
    } else {
      loadError.value = errMsg || 'PDF preview failed'
    }
    loading.value = false
  }
}

async function loadTextPage(page: number) {
  const f = currentFile.value
  if (!f) return
  loading.value = true
  loadError.value = ''
  try {
    const mode = showOcrText.value ? 'ocr' : 'raw'
    const res = await fetchFileTextContent(f.id, props.shareId, page, mode)
    textContent.value = res.content
    textPageNum.value = res.page
    textTotalPages.value = res.total_pages
  } catch (err) {
    loadError.value = err instanceof Error ? err.message : 'Preview failed'
  } finally {
    loading.value = false
  }
}

async function loadActiveFile() {
  await cleanupPdf()
  loadError.value = ''
  pdfUnavailable.value = false
  webImgError.value = false
  imageScale.value = 1.0
  textContent.value = ''
  showRawSource.value = false
  showOcrText.value = false
  const f = currentFile.value
  if (!f || !props.visible) return

  if (isTextReader.value) {
    await loadTextPage(1)
  } else if (isPdfConvertible(f.mimetype, f.name, Boolean(appStore.info?.onlyoffice_enabled))) {
    await loadPdfDocument()
  }
}

function goToIndex(idx: number) {
  if (idx < 0 || idx >= props.files.length) return
  currentIndex.value = idx
  const f = props.files[idx]
  if (f) emit('update:activeFileId', f.id)
  void loadActiveFile()
}

function changePdfPage(delta: number) {
  const next = pdfPageNum.value + delta
  if (next >= 1 && next <= pdfTotalPages.value) {
    pdfPageNum.value = next
    void renderPdfPage(next)
  }
}

function changeImageZoom(delta: number) {
  imageScale.value = Math.min(3.0, Math.max(0.5, Number((imageScale.value + delta).toFixed(2))))
}

function resetImageZoom() {
  imageScale.value = 1.0
}

function changePdfZoom(delta: number) {
  const next = Math.min(3.0, Math.max(0.6, Number((pdfScale.value + delta).toFixed(2))))
  pdfScale.value = next
  void renderPdfPage(pdfPageNum.value)
}

async function fitPdfWidth() {
  if (!pdfDocInstance) return
  try {
    const page = (await pdfDocInstance.getPage(pdfPageNum.value)) as {
      rotate?: number
      getViewport: (o: { scale: number; rotation?: number }) => { width: number; height: number }
    }
    const effectiveRotation = ((page.rotate || 0) + pdfRotation.value) % 360
    const baseVp = page.getViewport({ scale: 1.0, rotation: effectiveRotation })
    const containerWidth = (pdfStageRef.value?.clientWidth || 840) - 36
    const ratio = containerWidth / Math.max(1, baseVp.width)
    pdfScale.value = Math.min(2.0, Math.max(0.6, Number(ratio.toFixed(2))))
  } catch {
    pdfScale.value = 1.2
  }
  await renderPdfPage(pdfPageNum.value)
}

function rotatePdf() {
  pdfRotation.value = (pdfRotation.value + 90) % 360
  void renderPdfPage(pdfPageNum.value)
}

function changeTextFontSize(delta: number) {
  const next = textFontSize.value + delta
  if (next >= 12 && next <= 24) {
    textFontSize.value = next
  }
}

async function toggleContentMode() {
  if (isTextReader.value) {
    showRawSource.value = !showRawSource.value
  } else {
    showOcrText.value = !showOcrText.value
    if (showOcrText.value) {
      await cleanupPdf()
      await loadTextPage(1)
    } else if (
      currentFile.value
      && isPdfConvertible(currentFile.value.mimetype, currentFile.value.name, Boolean(appStore.info?.onlyoffice_enabled))
    ) {
      await loadPdfDocument()
    }
  }
}

function blockContextMenu(e: MouseEvent) {
  if (!downloadable.value || isPdfDoc.value || isWebPreview.value) {
    e.preventDefault()
  }
}

function blockCopy(e: ClipboardEvent) {
  if (!downloadable.value) {
    e.preventDefault()
    e.stopPropagation()
  }
}

watch(
  () => [props.visible, props.activeFileId] as const,
  ([vis, fid]) => {
    attachGuards(vis)
    if (vis) {
      const idx = props.files.findIndex((f) => f.id === fid)
      currentIndex.value = idx >= 0 ? idx : 0
      void loadActiveFile()
    } else {
      void cleanupPdf()
    }
  },
)

onUnmounted(() => {
  attachGuards(false)
  void cleanupPdf()
})
</script>

<template>
  <Dialog
    :visible="visible"
    modal
    :style="{ width: '84vw', maxWidth: '1180px' }"
    data-testid="file-preview-modal"
    @update:visible="emit('update:visible', $event)"
  >
    <template #header>
      <div class="preview-header-bar">
        <strong class="preview-filename">{{ currentFile?.name || '' }}</strong>
        <span v-if="currentFile" class="preview-filesize">
          ({{ formatFileSize(currentFile.size) }})
        </span>

        <div class="preview-header-actions">
          <template v-if="files.length > 1">
            <Button
              icon="pi pi-chevron-left"
              size="small"
              severity="secondary"
              outlined
              :disabled="currentIndex <= 0"
              :title="t('file.view.previous')"
              @click="goToIndex(currentIndex - 1)"
            />
            <span class="file-counter">{{ currentIndex + 1 }} / {{ files.length }}</span>
            <Button
              icon="pi pi-chevron-right"
              size="small"
              severity="secondary"
              outlined
              :disabled="currentIndex >= files.length - 1"
              :title="t('file.view.next')"
              @click="goToIndex(currentIndex + 1)"
            />
          </template>

          <a
            v-if="downloadable && downloadUrl"
            :href="downloadUrl"
            target="_blank"
            rel="noopener"
            class="p-button p-component p-button-sm"
            style="text-decoration: none;"
            data-testid="preview-download-btn"
          >
            <i class="pi pi-download" style="margin-right: 6px;" />
            {{ t('download') }}
          </a>

          <Button
            v-if="canOnlyOfficeEdit"
            :label="t('onlyoffice.edit_online')"
            icon="pi pi-file-edit"
            size="small"
            severity="success"
            data-testid="preview-onlyoffice-edit-btn"
            @click="openCurrentInOnlyOffice('edit')"
          />
          <Button
            v-else-if="canOnlyOfficeView"
            :label="t('onlyoffice.view_in_onlyoffice')"
            icon="pi pi-desktop"
            size="small"
            severity="secondary"
            outlined
            data-testid="preview-onlyoffice-view-btn"
            @click="openCurrentInOnlyOffice('view')"
          />

          <!-- Toggle raw source (Markdown/HTML) or OCR extracted text (PDF/Images/Office) -->
          <Button
            v-if="isMd || isHtml || !isTextReader"
            :icon="(isMd || isHtml) ? (showRawSource ? 'pi pi-eye' : 'pi pi-code') : 'pi pi-eye'"
            size="small"
            :severity="(showRawSource || showOcrText) ? 'info' : 'secondary'"
            :outlined="!(showRawSource || showOcrText)"
            v-tooltip.bottom="(isMd || isHtml) ? (showRawSource ? t('file.view.switch_to_rendered') : t('file.view.switch_to_source')) : (showOcrText ? t('file.view.back_to_preview') : t('file.view.switch_to_extracted_text'))"
            data-testid="preview-toggle-mode-btn"
            @click="toggleContentMode"
          />
        </div>
      </div>
    </template>

    <div
      ref="pdfStageRef"
      class="preview-stage"
      :class="{ 'no-select': !downloadable }"
      @contextmenu="blockContextMenu"
      @copy="blockCopy"
    >
      <!-- PDF Toolbar -->
      <div v-if="isPdfDoc && pdfTotalPages > 0" class="preview-toolbar" data-testid="pdf-toolbar">
        <Button icon="pi pi-chevron-left" size="small" severity="secondary" outlined :disabled="pdfPageNum <= 1" :title="t('file.view.prev_page')" @click="changePdfPage(-1)" />
        <span class="toolbar-label">{{ pdfPageNum }} / {{ pdfTotalPages }}</span>
        <Button icon="pi pi-chevron-right" size="small" severity="secondary" outlined :disabled="pdfPageNum >= pdfTotalPages" :title="t('file.view.next_page')" @click="changePdfPage(1)" />
        <span class="toolbar-sep" />
        <Button icon="pi pi-search-minus" size="small" severity="secondary" outlined :disabled="pdfScale <= 0.6" :title="t('file.view.zoom_out')" @click="changePdfZoom(-0.2)" />
        <Button :label="`${Math.round(pdfScale * 100)}%`" size="small" severity="secondary" outlined :title="t('file.view.fit_width')" @click="fitPdfWidth" />
        <Button icon="pi pi-search-plus" size="small" severity="secondary" outlined :disabled="pdfScale >= 3.0" :title="t('file.view.zoom_in')" @click="changePdfZoom(0.2)" />
        <span class="toolbar-sep" />
        <Button icon="pi pi-refresh" size="small" severity="secondary" outlined :title="t('file.view.rotate')" @click="rotatePdf" />
      </div>

      <!-- Web Preview Image / Office Toolbar -->
      <div v-if="isWebPreview && !webImgError && !isPdfDoc && !showTextPanel && !isVideo && !isAudio" class="preview-toolbar" data-testid="image-toolbar">
        <Button icon="pi pi-search-minus" size="small" severity="secondary" outlined :disabled="imageScale <= 0.5" :title="t('file.view.zoom_out')" @click="changeImageZoom(-0.25)" />
        <Button :label="`${Math.round(imageScale * 100)}%`" size="small" severity="secondary" outlined :title="t('file.view.fit_width')" @click="resetImageZoom" />
        <Button icon="pi pi-search-plus" size="small" severity="secondary" outlined :disabled="imageScale >= 3.0" :title="t('file.view.zoom_in')" @click="changeImageZoom(0.25)" />
      </div>

      <!-- Text / Markdown / HTML / OCR Toolbar -->
      <div v-if="showTextPanel" class="preview-toolbar" data-testid="text-toolbar">
        <template v-if="textTotalPages > 1">
          <Button icon="pi pi-chevron-left" size="small" severity="secondary" outlined :disabled="textPageNum <= 1" @click="loadTextPage(textPageNum - 1)" />
          <span class="toolbar-label">{{ textPageNum }} / {{ textTotalPages }}</span>
          <Button icon="pi pi-chevron-right" size="small" severity="secondary" outlined :disabled="textPageNum >= textTotalPages" @click="loadTextPage(textPageNum + 1)" />
          <span class="toolbar-sep" />
        </template>
        <Button label="A-" size="small" severity="secondary" outlined :disabled="textFontSize <= 12" @click="changeTextFontSize(-1)" />
        <span class="toolbar-label">{{ textFontSize }}px</span>
        <Button label="A+" size="small" severity="secondary" outlined :disabled="textFontSize >= 24" @click="changeTextFontSize(1)" />
        <template v-if="showOcrText">
          <span class="toolbar-sep" />
          <Button
            icon="pi pi-refresh"
            size="small"
            severity="secondary"
            outlined
            :label="t('file.view.refresh_ocr')"
            :loading="loading"
            data-testid="preview-refresh-ocr-btn"
            @click="loadTextPage(textPageNum)"
          />
        </template>
      </div>

      <div v-if="loading" class="preview-loading">
        <ProgressSpinner style="width: 42px; height: 42px;" />
      </div>

      <Message v-else-if="loadError" severity="error" :closable="false">{{ loadError }}</Message>

      <div v-else class="preview-body">
        <!-- PDF / Office Canvas -->
        <div v-if="isPdfDoc && !pdfUnavailable" class="pdf-canvas-wrap">
          <canvas ref="pdfCanvas" draggable="false" data-testid="pdf-preview-canvas" />
          <div v-if="watermarkStyle" class="preview-watermark-overlay" :style="watermarkStyle" data-testid="preview-watermark" />
        </div>

        <!-- Friendly fallback when PDF conversion is unavailable (HTTP 404) -->
        <div v-else-if="isPdfDoc && pdfUnavailable" class="unsupported-box" data-testid="pdf-unavailable-box">
          <i class="pi pi-file" style="font-size: 3rem; margin-bottom: 12px;" />
          <p>{{ t('file.view.not_found') }}</p>
        </div>

        <!-- Text / Markdown / HTML / OCR Reader -->
        <div v-else-if="showTextPanel" class="text-reader-frame">
          <div class="text-reader-scroll" :style="{ fontSize: `${textFontSize}px` }" data-testid="text-preview-box">
            <div v-if="isMd && !showRawSource && !showOcrText" class="md-rendered" v-html="renderedMarkdownHtml" />
            <iframe
              v-else-if="isHtml && !showRawSource && !showOcrText"
              sandbox=""
              :srcdoc="sandboxedHtmlSrcdoc"
              class="html-sandbox-frame"
            />
            <div v-else-if="showOcrText && !textContent.trim()" class="ocr-empty-hint">
              <template v-if="currentFile?.processing">
                <i class="pi pi-spin pi-spinner" style="font-size: 1.6rem;" />
                <div>{{ t('file.view.ocr_processing_hint') }}</div>
                <Button
                  type="button"
                  size="small"
                  severity="secondary"
                  outlined
                  icon="pi pi-refresh"
                  :label="t('file.view.refresh_ocr')"
                  style="margin-top: 8px;"
                  @click="loadTextPage(1)"
                />
              </template>
              <template v-else>
                <i class="pi pi-info-circle" style="font-size: 1.5rem;" />
                <div>{{ t('file.view.not_found') }}</div>
              </template>
            </div>
            <template v-else>
              <Message
                v-if="showOcrText && currentFile?.processing"
                severity="info"
                :closable="false"
                style="margin-bottom: 10px;"
              >
                <i class="pi pi-spin pi-spinner" style="margin-right: 6px;" />
                {{ t('file.view.ocr_processing_hint') }}
              </Message>
              <pre class="text-preview-pre">{{ textContent }}</pre>
            </template>
          </div>
          <div v-if="watermarkStyle" class="preview-watermark-overlay" :style="watermarkStyle" data-testid="preview-watermark" />
        </div>

        <!-- Video Player -->
        <video
          v-else-if="isVideo"
          :src="rawUrl"
          controls
          :controlsList="downloadable ? undefined : 'nodownload'"
          style="max-width: 100%; max-height: 70vh;"
        />

        <!-- Audio Player -->
        <audio
          v-else-if="isAudio"
          :src="rawUrl"
          controls
          :controlsList="downloadable ? undefined : 'nodownload'"
          style="width: 100%; max-width: 520px;"
        />

        <!-- Default 1280px Web Preview Image (Images + Office/Excel/Other with server preview) -->
        <div v-else-if="isWebPreview && !webImgError" class="web-img-wrap" :style="imageScale !== 1 ? { width: `${Math.round(imageScale * 100)}%` } : undefined">
          <img
            :src="webUrl"
            :alt="currentFile?.name"
            class="preview-img"
            :class="{ 'preview-img-zoomed': imageScale !== 1 }"
            draggable="false"
            data-testid="web-preview-img"
            @error="webImgError = true"
          />
          <div v-if="watermarkStyle" class="preview-watermark-overlay" :style="watermarkStyle" data-testid="preview-watermark" />
        </div>

        <!-- Fallback when server has no web preview -->
        <div v-else class="unsupported-box">
          <i class="pi pi-file" style="font-size: 3rem; margin-bottom: 12px;" />
          <p>{{ t('file.view.not_found') }}</p>
        </div>
      </div>
    </div>
  </Dialog>
</template>

<style scoped>
.preview-header-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  width: 100%;
  padding-right: 12px;
}

.preview-filename {
  word-break: break-all;
}

.preview-filesize,
.file-counter {
  font-size: 0.85rem;
  color: var(--fbv-text-muted);
}

.preview-header-actions {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 6px;
}

.preview-stage {
  position: relative;
  min-height: 360px;
}

.preview-stage.no-select {
  user-select: none;
  -webkit-user-select: none;
}

.preview-toolbar {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: 6px;
  padding: 6px 0 12px;
  border-bottom: 1px solid var(--fbv-border-color);
  margin-bottom: 12px;
}

.toolbar-label {
  font-size: 0.85rem;
  font-weight: 600;
  min-width: 56px;
  text-align: center;
}

.toolbar-sep {
  width: 1px;
  height: 20px;
  background: var(--fbv-border-color);
  margin: 0 4px;
}

.preview-loading {
  display: flex;
  justify-content: center;
  padding: 48px;
}

.preview-body {
  position: relative;
  display: flex;
  justify-content: flex-start;
  overflow: auto;
  max-height: 74vh;
}

.pdf-canvas-wrap,
.web-img-wrap {
  position: relative;
  display: inline-block;
  margin: 0 auto;
  flex-shrink: 0;
  box-shadow: 0 4px 16px rgba(0, 0, 0, 0.16);
  background: #fff;
}

.pdf-canvas-wrap canvas {
  display: block;
}

.preview-img {
  max-width: 100%;
  max-height: 72vh;
  object-fit: contain;
  display: block;
}

.preview-img-zoomed {
  width: 100%;
  max-width: none;
  max-height: none;
  height: auto;
}

.text-reader-frame {
  position: relative;
  width: 100%;
  border: 1px solid var(--fbv-border-color);
  border-radius: 6px;
  background: #fff;
  color: #1f2937;
  overflow: hidden;
}

.text-reader-scroll {
  max-height: 70vh;
  min-height: 380px;
  overflow: auto;
  padding: 20px 24px;
}

.text-preview-pre {
  margin: 0;
  white-space: pre-wrap;
  word-break: break-word;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, 'Noto Sans Mono CJK TC', monospace;
  line-height: 1.6;
}

.ocr-empty-hint {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-height: 240px;
  color: var(--fbv-text-muted);
  text-align: center;
}

.md-rendered {
  line-height: 1.65;
  word-break: break-word;
}

.md-rendered :deep(pre.md-code) {
  background: #f1f5f9;
  padding: 12px;
  border-radius: 6px;
  overflow-x: auto;
}

.md-rendered :deep(table.md-table) {
  width: 100%;
  border-collapse: collapse;
  margin: 12px 0;
}

.md-rendered :deep(table.md-table th),
.md-rendered :deep(table.md-table td) {
  border: 1px solid #cbd5e1;
  padding: 6px 10px;
  text-align: left;
}

.md-rendered :deep(blockquote) {
  margin: 8px 0;
  padding: 6px 12px;
  border-left: 4px solid #0284c7;
  background: #f8fafc;
}

.html-sandbox-frame {
  width: 100%;
  min-height: 62vh;
  border: none;
  display: block;
  background: #fff;
}

.unsupported-box {
  text-align: center;
  padding: 40px;
  color: var(--fbv-text-muted);
}

.preview-watermark-overlay {
  position: absolute;
  inset: 0;
  pointer-events: none;
  z-index: 10;
}
</style>

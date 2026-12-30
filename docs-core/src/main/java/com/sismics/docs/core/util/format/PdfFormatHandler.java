package com.sismics.docs.core.util.format;

import com.google.common.io.Closer;
import com.sismics.docs.core.util.FileUtil;
import com.sismics.docs.core.util.ConfigUtil;
import com.sismics.docs.core.constant.ConfigType;
import com.sismics.util.mime.MimeType;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.multipdf.PDFMergerUtility;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * PDF format handler.
 *
 * @author bgamard
 */
public class PdfFormatHandler implements FormatHandler {
    /**
     * Logger.
     */
    private static final Logger log = LoggerFactory.getLogger(PdfFormatHandler.class);

    /**
     * Max memory in bytes (16 MB) before PDFBox spills to temporary disk files.
     */
    static final long MAX_MAIN_MEMORY_BYTES = 16L * 1024L * 1024L;

    /**
     * Render DPI for local Tesseract OCR.
     */
    static final float TESSERACT_OCR_DPI = 300f;

    /**
     * Render DPI for AI Vision OCR providers (Ollama / OpenAI-compatible), which downscale to 1536px max edge.
     */
    static final float AI_VISION_OCR_DPI = 200f;

    /**
     * Max pages to extract text from for search indexing.
     */
    private static final int MAX_TEXT_EXTRACT_PAGES = 500;

    /**
     * Max pages to OCR on image-only PDFs to prevent CPU/memory exhaustion.
     */
    private static final int MAX_OCR_PAGES = 50;

    /**
     * Progressive flush cadence for multi-page Tesseract OCR / slow extraction.
     */
    static final int PROGRESSIVE_FLUSH_PAGE_INTERVAL = 5;

    /**
     * Maximum wall-clock interval between progressive OCR index flushes.
     */
    static final long PROGRESSIVE_FLUSH_INTERVAL_MS = 10_000L;

    @Override
    public boolean accept(String mimeType) {
        return mimeType.equals(MimeType.APPLICATION_PDF);
    }

    @Override
    public BufferedImage generateThumbnail(Path file) throws Exception {
        try (PDDocument pdfDocument = PDDocument.load(file.toFile(), MemoryUsageSetting.setupMixed(MAX_MAIN_MEMORY_BYTES))) {
            PDFRenderer renderer = new PDFRenderer(pdfDocument);
            return renderer.renderImage(0);
        }
    }

    @Override
    public String extractContent(String language, Path file) {
        return extractContent(language, file, null);
    }

    @Override
    public String extractContent(String language, Path file, Consumer<String> partialContentCallback) {
        ConfigUtil.OcrConfig ocrConfig = ConfigUtil.getOcrConfig();
        boolean ocrEnabled = ocrConfig.isEnabled();
        boolean isAiEngine = ocrEnabled && ocrConfig.getEngine() != null
                && !"tesseract".equalsIgnoreCase(ocrConfig.getEngine().trim());
        boolean forceAiOcr = ocrEnabled && ocrConfig.isPdfForceAi() && isAiEngine;

        StringBuilder sb = new StringBuilder();
        int lastFlushedLen = 0;
        int ocrPagesSinceFlush = 0;
        long lastFlushAtMs = System.currentTimeMillis();

        try (PDDocument pdfDocument = PDDocument.load(file.toFile(), MemoryUsageSetting.setupMixed(MAX_MAIN_MEMORY_BYTES))) {
            int totalPages = Math.min(pdfDocument.getNumberOfPages(), MAX_TEXT_EXTRACT_PAGES);
            PDFTextStripper stripper = new PDFTextStripper();
            PDFRenderer renderer = null;
            int ocrPagesUsed = 0;

            for (int pageNum = 1; pageNum <= totalPages; pageNum++) {
                String pageText = "";
                if (!forceAiOcr) {
                    stripper.setStartPage(pageNum);
                    stripper.setEndPage(pageNum);
                    pageText = stripper.getText(pdfDocument);
                }

                boolean pageOcred = false;
                boolean appendedOcrText = false;
                boolean needsOcr = ocrEnabled && (forceAiOcr || !isPageTextUsable(pageText));
                if (needsOcr && ocrPagesUsed < MAX_OCR_PAGES) {
                    if (renderer == null) {
                        renderer = new PDFRenderer(pdfDocument);
                    }
                    ocrPagesUsed++;
                    pageOcred = true;
                    float ocrDpi = resolveOcrRenderDpi(ocrConfig);
                    log.info("OCR page {}/{} (pdf page {}/{}) using engine '{}' at {} DPI",
                            ocrPagesUsed, Math.min(totalPages, MAX_OCR_PAGES), pageNum, totalPages, ocrConfig.getEngine(), (int) ocrDpi);
                    BufferedImage pageImage = renderer.renderImageWithDPI(pageNum - 1, ocrDpi, ImageType.RGB);
                    try {
                        String ocrText = FileUtil.ocrFile(language, pageImage);
                        if (ocrText != null && !ocrText.trim().isEmpty()) {
                            sb.append(' ').append(ocrText.trim());
                            appendedOcrText = true;
                        }
                    } catch (Exception e) {
                        log.error("Error while OCR-izing PDF page " + pageNum, e);
                    } finally {
                        pageImage.flush();
                    }
                    // Last-resort fallback: if forced AI OCR failed/returned empty, try embedded PDF text
                    if (!appendedOcrText && forceAiOcr && (pageText == null || pageText.isEmpty())) {
                        stripper.setStartPage(pageNum);
                        stripper.setEndPage(pageNum);
                        pageText = stripper.getText(pdfDocument);
                        if (pageText != null && !pageText.trim().isEmpty()) {
                            log.info("Recovered embedded text for PDF page {} after OCR fallback", pageNum);
                        }
                    }
                }

                if (!appendedOcrText && pageText != null && !pageText.trim().isEmpty()) {
                    sb.append(' ').append(pageText.trim());
                }

                if (partialContentCallback != null && pageNum < totalPages && sb.length() > lastFlushedLen) {
                    if (pageOcred) {
                        ocrPagesSinceFlush++;
                    }
                    long now = System.currentTimeMillis();
                    boolean shouldFlush = (pageOcred && isAiEngine)
                            || (pageOcred && ocrPagesSinceFlush >= PROGRESSIVE_FLUSH_PAGE_INTERVAL)
                            || (now - lastFlushAtMs) >= PROGRESSIVE_FLUSH_INTERVAL_MS;
                    if (shouldFlush) {
                        String snapshot = sb.toString().trim();
                        if (!snapshot.isEmpty()) {
                            try {
                                partialContentCallback.accept(snapshot);
                                lastFlushedLen = sb.length();
                                ocrPagesSinceFlush = 0;
                                lastFlushAtMs = now;
                            } catch (Exception cbEx) {
                                log.warn("Progressive OCR content callback failed at PDF page {}", pageNum, cbEx);
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            log.error("Error while extracting text from the PDF", e);
        }

        return sb.toString().trim();
    }

    /**
     * Resolves the PDF page rasterization DPI for OCR based on the active engine.
     * Local Tesseract uses 300 DPI; AI vision engines (downscaled to 1536px before upload) use 200 DPI
     * to cut per-page BufferedImage heap usage by >55% without losing vision quality.
     */
    static float resolveOcrRenderDpi(ConfigUtil.OcrConfig ocrConfig) {
        if (ocrConfig == null || ocrConfig.getEngine() == null || "tesseract".equalsIgnoreCase(ocrConfig.getEngine().trim())) {
            return TESSERACT_OCR_DPI;
        }
        return AI_VISION_OCR_DPI;
    }

    /**
     * Determines whether extracted embedded PDF page text is usable without OCR.
     * Rejects empty/whitespace-only text, minimal noise (like lone page numbers),
     * and garbled CMap replacement characters (\uFFFD).
     */
    static boolean isPageTextUsable(String pageText) {
        if (pageText == null) {
            return false;
        }
        String trimmed = pageText.trim();
        if (trimmed.isEmpty()) {
            return false;
        }

        int meaningfulChars = 0;
        int replacementChars = 0;
        int nonWhitespaceChars = 0;
        for (int i = 0; i < trimmed.length(); ) {
            int cp = trimmed.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isWhitespace(cp)) {
                continue;
            }
            nonWhitespaceChars++;
            if (cp == '\uFFFD') {
                replacementChars++;
            } else if (Character.isLetterOrDigit(cp)) {
                meaningfulChars++;
            }
        }

        if (replacementChars >= 3 || (nonWhitespaceChars > 0 && (replacementChars * 100.0 / nonWhitespaceChars) > 5.0)) {
            return false;
        }
        return meaningfulChars >= 10;
    }

    @Override
    public void appendToPdf(Path file, PDDocument doc, boolean fitImageToPage, int margin, MemoryUsageSetting memUsageSettings, Closer closer) throws Exception {
        PDDocument mergeDoc = PDDocument.load(file.toFile(), memUsageSettings);
        closer.register(mergeDoc);
        PDFMergerUtility pdfMergerUtility = new PDFMergerUtility();
        pdfMergerUtility.appendDocument(doc, mergeDoc);
    }
}

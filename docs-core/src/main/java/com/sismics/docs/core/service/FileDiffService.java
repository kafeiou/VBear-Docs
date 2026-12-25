package com.sismics.docs.core.service;

import com.sismics.docs.core.util.ConfigUtil;
import com.sismics.docs.core.util.EncryptionUtil;
import com.sismics.docs.core.util.diff.FileDiffExtractors;
import com.sismics.docs.core.util.diff.MyersDiffUtil;
import com.sismics.docs.core.util.diff.XlsxStreamingDiffExtractor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Coordinates zero-dependency File Version Diff across Word, Excel, Plain Text, and PDF formats,
 * enforcing size ceilings, SHA-256 identical fast path, cross-category metadata fallback,
 * transparent encryption decryption with guaranteed temp cleanup, and concurrency limiting (-Xmx1g protection).
 */
public class FileDiffService {

    private static final Logger log = LoggerFactory.getLogger(FileDiffService.class);

    public static final int MAX_CONCURRENT_DIFFS = 2;
    public static final long SEMAPHORE_TIMEOUT_SECONDS = 10L;

    private static final Semaphore DEFAULT_SEMAPHORE = new Semaphore(MAX_CONCURRENT_DIFFS, true);

    private final Semaphore semaphore;
    private final long acquireTimeoutMs;
    private final long maxFileBytes;
    private final long maxTextFileBytes;

    public FileDiffService() {
        this(DEFAULT_SEMAPHORE, SEMAPHORE_TIMEOUT_SECONDS * 1000L,
                FileDiffExtractors.MAX_FILE_BYTES, FileDiffExtractors.MAX_TEXT_FILE_BYTES);
    }

    public FileDiffService(Semaphore semaphore, long acquireTimeoutMs, long maxFileBytes, long maxTextFileBytes) {
        this.semaphore = semaphore;
        this.acquireTimeoutMs = acquireTimeoutMs;
        this.maxFileBytes = maxFileBytes;
        this.maxTextFileBytes = maxTextFileBytes;
    }

    public enum DiffStatus {
        OK,
        IDENTICAL,
        INCOMPATIBLE,
        UNSUPPORTED,
        SCANNED_PDF_NO_TEXT,
        PASSWORD_PROTECTED,
        PARSE_ERROR
    }

    public static final class FileTooLargeException extends Exception {
        public final long actualBytes;
        public final long maxBytes;

        public FileTooLargeException(String message, long actualBytes, long maxBytes) {
            super(message);
            this.actualBytes = actualBytes;
            this.maxBytes = maxBytes;
        }
    }

    public static final class DiffBusyException extends Exception {
        public DiffBusyException(String message) {
            super(message);
        }
    }

    public static final class DiffFormatDisabledException extends Exception {
        public final String category;

        public DiffFormatDisabledException(String category) {
            super("File diff is disabled for category: " + category);
            this.category = category;
        }
    }

    public static final class FileVersionInput {
        public final String id;
        public final String name;
        public final String mimeType;
        public final int versionNumber; // 1-based display version
        public final String versionLabel;
        public final long size;
        public final long createTimestamp;
        public final Path storedPath;
        public final String ownerPrivateKey; // non-null if encrypted storage may apply

        public FileVersionInput(String id, String name, String mimeType, int versionNumber,
                                String versionLabel, long size, long createTimestamp,
                                Path storedPath, String ownerPrivateKey) {
            this.id = id;
            this.name = name;
            this.mimeType = mimeType;
            this.versionNumber = versionNumber;
            this.versionLabel = versionLabel;
            this.size = size;
            this.createTimestamp = createTimestamp;
            this.storedPath = storedPath;
            this.ownerPrivateKey = ownerPrivateKey;
        }
    }

    public static final class DiffResponse {
        public final DiffStatus status;
        public final String category; // word, excel, text, pdf, or null
        public final String message;
        public final FileVersionInput baseMeta;
        public final FileVersionInput targetMeta;
        public final String baseExt;
        public final String targetExt;
        public final String baseCategory;
        public final String targetCategory;
        public final String detectedEncoding;
        public final boolean inputTruncated;
        public final int baseTotalUnits;
        public final int targetTotalUnits;
        public final MyersDiffUtil.TextDiffResult textDiff;
        public final List<XlsxStreamingDiffExtractor.SheetSummaryItem> excelSheets;
        public final int excelTotalSheets;
        public final boolean excelSheetsTruncated;
        public final XlsxStreamingDiffExtractor.SheetDiffDetail activeSheetDiff;

        public DiffResponse(DiffStatus status, String category, String message,
                            FileVersionInput baseMeta, FileVersionInput targetMeta,
                            String baseExt, String targetExt, String baseCategory, String targetCategory,
                            String detectedEncoding, boolean inputTruncated, int baseTotalUnits, int targetTotalUnits,
                            MyersDiffUtil.TextDiffResult textDiff,
                            List<XlsxStreamingDiffExtractor.SheetSummaryItem> excelSheets,
                            int excelTotalSheets, boolean excelSheetsTruncated,
                            XlsxStreamingDiffExtractor.SheetDiffDetail activeSheetDiff) {
            this.status = status;
            this.category = category;
            this.message = message;
            this.baseMeta = baseMeta;
            this.targetMeta = targetMeta;
            this.baseExt = baseExt;
            this.targetExt = targetExt;
            this.baseCategory = baseCategory;
            this.targetCategory = targetCategory;
            this.detectedEncoding = detectedEncoding;
            this.inputTruncated = inputTruncated;
            this.baseTotalUnits = baseTotalUnits;
            this.targetTotalUnits = targetTotalUnits;
            this.textDiff = textDiff;
            this.excelSheets = excelSheets;
            this.excelTotalSheets = excelTotalSheets;
            this.excelSheetsTruncated = excelSheetsTruncated;
            this.activeSheetDiff = activeSheetDiff;
        }
    }

    /**
     * Executes file diff between {@code base} and {@code target}.
     *
     * @param base           Base (older) version input
     * @param target         Target (newer) version input
     * @param requestedSheet Optional sheet display name for Excel Phase 2 on-demand loading
     * @param cfg            Active FileDiffConfig (enforces enabled categories)
     * @return Structured diff response
     */
    public DiffResponse diff(FileVersionInput base, FileVersionInput target,
                             String requestedSheet, ConfigUtil.FileDiffConfig cfg) throws Exception {
        String baseExt = FileDiffExtractors.getExtension(base.name);
        String targetExt = FileDiffExtractors.getExtension(target.name);
        String baseCategory = FileDiffExtractors.classifyCategory(base.name);
        String targetCategory = FileDiffExtractors.classifyCategory(target.name);

        // Unsupported format (e.g. legacy .doc/.xls, images, zip)
        if (baseCategory == null || targetCategory == null) {
            return metadataOnly(DiffStatus.UNSUPPORTED, null,
                    "Unsupported format for content diff",
                    base, target, baseExt, targetExt, baseCategory, targetCategory);
        }

        // Cross-category mismatch (e.g. .docx vs .pdf)
        if (!baseCategory.equals(targetCategory)) {
            return metadataOnly(DiffStatus.INCOMPATIBLE, null,
                    "Cannot compare files of different format categories",
                    base, target, baseExt, targetExt, baseCategory, targetCategory);
        }

        // Check category toggle in System Configuration
        if (cfg != null && !cfg.isTypeAllowed(baseCategory)) {
            throw new DiffFormatDisabledException(baseCategory);
        }

        // Concurrency guard to protect -Xmx1g heap
        boolean acquired = semaphore.tryAcquire(acquireTimeoutMs, TimeUnit.MILLISECONDS);
        if (!acquired) {
            throw new DiffBusyException("File diff service is currently busy; please retry shortly");
        }

        Path baseTemp = null;
        Path targetTemp = null;
        try {
            Path basePlain = base.storedPath;
            Path targetPlain = target.storedPath;
            if (shouldDecrypt(base)) {
                baseTemp = decryptToTempFile(base.storedPath, base.ownerPrivateKey, baseExt);
                basePlain = baseTemp;
            }
            if (shouldDecrypt(target)) {
                targetTemp = decryptToTempFile(target.storedPath, target.ownerPrivateKey, targetExt);
                targetPlain = targetTemp;
            }

            // Enforce size ceilings on actual plaintext file sizes
            long limit = "text".equals(baseCategory) ? maxTextFileBytes : maxFileBytes;
            long baseSize = Files.size(basePlain);
            if (baseSize > limit) {
                throw new FileTooLargeException("Base file exceeds maximum diff size limit", baseSize, limit);
            }
            long targetSize = Files.size(targetPlain);
            if (targetSize > limit) {
                throw new FileTooLargeException("Target file exceeds maximum diff size limit", targetSize, limit);
            }

            // SHA-256 identical fast path (only when extensions match, or even if renamed with identical bytes)
            if (baseSize == targetSize && Objects.equals(sha256Hex(basePlain), sha256Hex(targetPlain))) {
                return metadataOnly(DiffStatus.IDENTICAL, baseCategory,
                        "Files are byte-for-byte identical",
                        base, target, baseExt, targetExt, baseCategory, targetCategory);
            }

            if ("excel".equals(baseCategory)) {
                return diffExcel(base, target, basePlain, baseExt, targetPlain, targetExt, requestedSheet);
            }
            return diffLineOriented(baseCategory, base, target, basePlain, baseExt, targetPlain, targetExt);
        } catch (FileDiffExtractors.PasswordProtectedException e) {
            return metadataOnly(DiffStatus.PASSWORD_PROTECTED, baseCategory,
                    e.getMessage(), base, target, baseExt, targetExt, baseCategory, targetCategory);
        } finally {
            deleteQuietly(baseTemp);
            deleteQuietly(targetTemp);
            semaphore.release();
        }
    }

    private DiffResponse diffLineOriented(String category, FileVersionInput base, FileVersionInput target,
                                          Path basePlain, String baseExt, Path targetPlain, String targetExt) throws Exception {
        FileDiffExtractors.ExtractedLines baseEx;
        FileDiffExtractors.ExtractedLines targetEx;
        try {
            if ("word".equals(category)) {
                baseEx = FileDiffExtractors.extractWord(basePlain, baseExt);
                targetEx = FileDiffExtractors.extractWord(targetPlain, targetExt);
            } else if ("pdf".equals(category)) {
                baseEx = FileDiffExtractors.extractPdf(basePlain);
                targetEx = FileDiffExtractors.extractPdf(targetPlain);
            } else {
                baseEx = FileDiffExtractors.extractPlainText(basePlain);
                targetEx = FileDiffExtractors.extractPlainText(targetPlain);
            }
        } catch (FileDiffExtractors.PasswordProtectedException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Failed to extract {} content for diff (base={}, target={}): {}", category, base.id, target.id, e.getMessage());
            return metadataOnly(DiffStatus.PARSE_ERROR, category,
                    "Unable to parse document content for diff",
                    base, target, baseExt, targetExt, category, category);
        }

        if ("pdf".equals(category) && (baseEx.scannedPdfNoText || targetEx.scannedPdfNoText)) {
            return new DiffResponse(
                    DiffStatus.SCANNED_PDF_NO_TEXT, category,
                    "Scanned image-only PDF has no embedded text layer for diff",
                    base, target, baseExt, targetExt, category, category,
                    "UTF-8", baseEx.truncated || targetEx.truncated,
                    baseEx.totalPdfPages, targetEx.totalPdfPages,
                    null, null, 0, false, null);
        }

        MyersDiffUtil.TextDiffResult textDiff = MyersDiffUtil.computeTextDiff(
                baseEx.lines, targetEx.lines, MyersDiffUtil.MAX_DIFF_ITEMS);

        if (textDiff.addedCount == 0 && textDiff.removedCount == 0 && textDiff.modifiedCount == 0
                && !baseEx.truncated && !targetEx.truncated) {
            return new DiffResponse(
                    DiffStatus.IDENTICAL, category,
                    "Extracted text content is identical",
                    base, target, baseExt, targetExt, category, category,
                    targetEx.detectedEncoding, false,
                    baseEx.totalUnits, targetEx.totalUnits,
                    textDiff, null, 0, false, null);
        }

        return new DiffResponse(
                DiffStatus.OK, category, null,
                base, target, baseExt, targetExt, category, category,
                targetEx.detectedEncoding,
                baseEx.truncated || targetEx.truncated,
                baseEx.totalUnits, targetEx.totalUnits,
                textDiff, null, 0, false, null);
    }

    private DiffResponse diffExcel(FileVersionInput base, FileVersionInput target,
                                   Path basePlain, String baseExt, Path targetPlain, String targetExt,
                                   String requestedSheet) throws Exception {
        XlsxStreamingDiffExtractor.WorkbookSummary baseSummary;
        XlsxStreamingDiffExtractor.WorkbookSummary targetSummary;
        try {
            baseSummary = XlsxStreamingDiffExtractor.summarizeWorkbook(basePlain, baseExt);
            targetSummary = XlsxStreamingDiffExtractor.summarizeWorkbook(targetPlain, targetExt);
        } catch (FileDiffExtractors.PasswordProtectedException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Failed to parse Excel workbook for diff (base={}, target={}): {}", base.id, target.id, e.getMessage());
            return metadataOnly(DiffStatus.PARSE_ERROR, "excel",
                    "Unable to parse spreadsheet content for diff",
                    base, target, baseExt, targetExt, "excel", "excel");
        }

        List<XlsxStreamingDiffExtractor.SheetSummaryItem> sheets =
                XlsxStreamingDiffExtractor.compareWorkbookSummaries(baseSummary, baseExt, targetSummary, targetExt);

        boolean anyChanged = false;
        XlsxStreamingDiffExtractor.SheetSummaryItem selected = null;
        for (XlsxStreamingDiffExtractor.SheetSummaryItem s : sheets) {
            if (s.status != XlsxStreamingDiffExtractor.SheetStatus.UNCHANGED) {
                anyChanged = true;
            }
            if (requestedSheet != null && !requestedSheet.isEmpty() && requestedSheet.equals(s.name)) {
                selected = s;
            }
        }

        int totalSheets = Math.max(baseSummary.totalSheets, targetSummary.totalSheets);
        boolean sheetsTruncated = baseSummary.sheetsTruncated || targetSummary.sheetsTruncated;

        if (!anyChanged && !sheetsTruncated && (requestedSheet == null || requestedSheet.isEmpty())) {
            return new DiffResponse(
                    DiffStatus.IDENTICAL, "excel",
                    "All spreadsheet values are identical",
                    base, target, baseExt, targetExt, "excel", "excel",
                    targetSummary.detectedEncoding, false,
                    baseSummary.totalSheets, targetSummary.totalSheets,
                    null, sheets, totalSheets, false, null);
        }

        if (selected == null) {
            // Default to first modified/added/removed sheet; fall back to first sheet if all unchanged
            for (XlsxStreamingDiffExtractor.SheetSummaryItem s : sheets) {
                if (s.status != XlsxStreamingDiffExtractor.SheetStatus.UNCHANGED) {
                    selected = s;
                    break;
                }
            }
            if (selected == null && !sheets.isEmpty()) {
                selected = sheets.get(0);
            }
        }

        XlsxStreamingDiffExtractor.SheetDiffDetail activeDetail = null;
        if (selected != null) {
            activeDetail = XlsxStreamingDiffExtractor.diffSingleSheet(
                    basePlain, baseExt, selected.baseSheetName,
                    targetPlain, targetExt, selected.targetSheetName,
                    selected.name);
        }

        return new DiffResponse(
                DiffStatus.OK, "excel", null,
                base, target, baseExt, targetExt, "excel", "excel",
                targetSummary.detectedEncoding,
                sheetsTruncated || (activeDetail != null && (activeDetail.truncatedRows || activeDetail.truncatedCols)),
                baseSummary.totalSheets, targetSummary.totalSheets,
                null, sheets, totalSheets, sheetsTruncated, activeDetail);
    }

    private static DiffResponse metadataOnly(DiffStatus status, String category, String message,
                                             FileVersionInput base, FileVersionInput target,
                                             String baseExt, String targetExt,
                                             String baseCategory, String targetCategory) {
        return new DiffResponse(
                status, category, message,
                base, target, baseExt, targetExt, baseCategory, targetCategory,
                null, false, 0, 0,
                null, Collections.emptyList(), 0, false, null);
    }

    private static boolean shouldDecrypt(FileVersionInput input) {
        return input.ownerPrivateKey != null && !input.ownerPrivateKey.isEmpty() && ConfigUtil.isFileEncrypt();
    }

    private static Path decryptToTempFile(Path encryptedFile, String privateKey, String ext) throws Exception {
        String suffix = (ext != null && !ext.isEmpty()) ? ("." + ext) : ".tmp";
        Path tmp = Files.createTempFile("vbear-diff-", suffix);
        try (InputStream raw = Files.newInputStream(encryptedFile);
             InputStream dec = EncryptionUtil.decryptInputStream(raw, privateKey)) {
            Files.copy(dec, tmp, StandardCopyOption.REPLACE_EXISTING);
            return tmp;
        } catch (Exception e) {
            deleteQuietly(tmp);
            throw e;
        }
    }

    private static String sha256Hex(Path file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[64 * 1024];
        try (InputStream is = Files.newInputStream(file)) {
            int r;
            while ((r = is.read(buf)) >= 0) {
                md.update(buf, 0, r);
            }
        }
        return HexFormat.of().formatHex(md.digest());
    }

    private static void deleteQuietly(Path p) {
        if (p != null) {
            try {
                Files.deleteIfExists(p);
            } catch (IOException ignored) {
            }
        }
    }
}

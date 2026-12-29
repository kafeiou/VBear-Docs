package com.sismics.docs.core.util;

import com.google.common.base.Strings;
import com.google.common.io.ByteStreams;
import com.google.common.io.Closer;
import com.google.common.io.Resources;
import com.lowagie.text.FontFactory;
import com.lowagie.text.pdf.BaseFont;
import com.sismics.docs.core.constant.Constants;
import com.sismics.docs.core.dao.dto.DocumentDto;
import com.sismics.docs.core.model.jpa.File;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.service.OnlyOfficeService;
import com.sismics.util.mime.MimeType;
import com.sismics.docs.core.util.format.FormatHandler;
import com.sismics.docs.core.util.format.FormatHandlerUtil;
import com.sismics.docs.core.util.format.PdfFormatHandler;
import com.sismics.docs.core.util.pdf.PdfPage;
import fr.opensagres.xdocreport.itext.extension.font.IFontProvider;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.DocsPDType1Font;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.Color;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * PDF utilities.
 * 
 * @author bgamard
 */
public class PdfUtil {
    /**
     * Logger.
     */
    private static final Logger log = LoggerFactory.getLogger(PdfUtil.class);

    /**
     * Bundled Pan-CJK + Vietnamese + Latin font family name.
     */
    public static final String BUNDLED_CJK_FONT_FAMILY = "Noto Sans CJK TC";

    /**
     * Classpath resource of the bundled TrueType-outline Pan-CJK font.
     * TrueType (glyf) outlines are required so that iText 2.1.7 subsets the font as
     * CIDFontType2/FontFile2 (fully compatible with Adobe Acrobat) and PDFBox can embed it.
     */
    public static final String BUNDLED_CJK_FONT_RESOURCE = "fonts/NotoSansCJKtc-Regular.ttf";

    /**
     * Extracted on-disk path of the bundled Pan-CJK font (for PDFBox embedding).
     */
    private static volatile Path bundledCjkFontFile = null;

    /**
     * Flag to ensure fonts are registered only once.
     */
    private static volatile boolean fontsRegistered = false;

    /**
     * Fixed stripe locks for per-file PDF conversion deduplication without unbounded map growth.
     */
    private static final Object[] PDF_LOCK_STRIPES = new Object[256];

    static {
        for (int i = 0; i < PDF_LOCK_STRIPES.length; i++) {
            PDF_LOCK_STRIPES[i] = new Object();
        }
    }

    private static Object lockForFile(String fileId) {
        int idx = fileId == null ? 0 : Math.floorMod(fileId.hashCode(), PDF_LOCK_STRIPES.length);
        return PDF_LOCK_STRIPES[idx];
    }

    /**
     * Convert a document and its files to a merged PDF file.
     * 
     * @param documentDto Document DTO
     * @param fileList List of files
     * @param fitImageToPage Fit images to the page
     * @param metadata Add a page with metadata
     * @param margin Margins in millimeters
     * @param outputStream Output stream to write to, will be closed
     */
    public static void convertToPdf(DocumentDto documentDto, List<File> fileList,
            boolean fitImageToPage, boolean metadata, int margin, OutputStream outputStream) throws Exception {
        convertToPdf(documentDto, fileList, fitImageToPage, metadata, margin, outputStream,
                null, null, null, false);
    }

    /**
     * Convert a document and its files to a merged PDF file, reusing cached {@code _pdf} conversions
     * and optionally using OnlyOffice high-fidelity conversion / fallback for Office documents.
     */
    public static void convertToPdf(DocumentDto documentDto, List<File> fileList,
            boolean fitImageToPage, boolean metadata, int margin, OutputStream outputStream,
            Map<String, User> fileOwners,
            ConfigUtil.OnlyOfficeConfig onlyOfficeCfg,
            String onlyOfficeCallbackBaseUrl,
            boolean allowOnlyOfficeConvert) throws Exception {
        // Setup PDFBox
        Closer closer = Closer.create();
        MemoryUsageSetting memUsageSettings = MemoryUsageSetting.setupMixed(1000000); // 1MB max memory usage
        memUsageSettings.setTempDir(new java.io.File(System.getProperty("java.io.tmpdir"))); // To OS temp

        // Create a blank PDF
        try (PDDocument doc = new PDDocument(memUsageSettings)) {
            // Add metadata
            if (metadata) {
                PDPage page = new PDPage();
                doc.addPage(page);
                PDFont cjkFont = loadBundledCjkFont(doc);
                PDFont regularFont = cjkFont != null ? cjkFont : DocsPDType1Font.HELVETICA;
                PDFont boldFont = cjkFont != null ? cjkFont : DocsPDType1Font.HELVETICA_BOLD;
                try (PdfPage pdfPage = new PdfPage(doc, page, margin * Constants.MM_PER_INCH, regularFont, 12)) {
                    SimpleDateFormat dateFormat = new SimpleDateFormat("yyyy-MM-dd");
                    pdfPage.addText(documentDto.getTitle(), true, boldFont, 16)
                        .newLine()
                        .addText("Created by " + documentDto.getCreator()
                            + " on " + dateFormat.format(new Date(documentDto.getCreateTimestamp())), true)
                        .newLine()
                        .addText(documentDto.getDescription())
                        .newLine();
                    if (!Strings.isNullOrEmpty(documentDto.getSubject())) {
                        pdfPage.addText("Subject: " + documentDto.getSubject());
                    }
                    if (!Strings.isNullOrEmpty(documentDto.getIdentifier())) {
                        pdfPage.addText("Identifier: " + documentDto.getIdentifier());
                    }
                    if (!Strings.isNullOrEmpty(documentDto.getPublisher())) {
                        pdfPage.addText("Publisher: " + documentDto.getPublisher());
                    }
                    if (!Strings.isNullOrEmpty(documentDto.getFormat())) {
                        pdfPage.addText("Format: " + documentDto.getFormat());
                    }
                    if (!Strings.isNullOrEmpty(documentDto.getSource())) {
                        pdfPage.addText("Source: " + documentDto.getSource());
                    }
                    if (!Strings.isNullOrEmpty(documentDto.getType())) {
                        pdfPage.addText("Type: " + documentDto.getType());
                    }
                    if (!Strings.isNullOrEmpty(documentDto.getCoverage())) {
                        pdfPage.addText("Coverage: " + documentDto.getCoverage());
                    }
                    if (!Strings.isNullOrEmpty(documentDto.getRights())) {
                        pdfPage.addText("Rights: " + documentDto.getRights());
                    }
                    pdfPage.addText("Language: " + documentDto.getLanguage())
                        .newLine()
                        .addText("Files in this document : " + fileList.size(), false, boldFont, 12);
                }
            }
            
            // Add files
            for (File file : fileList) {
                try {
                    Path storedFile = DirectoryUtil.getStorageDirectory(file).resolve(file.getName());
                    if (!Files.exists(storedFile)) {
                        continue;
                    }

                    // For Office files where OnlyOffice conversion or _pdf cache applies, reuse getOrCreatePdfFile
                    if (OnlyOfficeService.supportsOnlyOfficePdf(file.getName())) {
                        User owner = fileOwners != null ? fileOwners.get(file.getUserId()) : null;
                        if (owner == null && file.getPrivateKey() != null) {
                            owner = new User();
                            owner.setId(file.getUserId());
                            owner.setPrivateKey(file.getPrivateKey());
                        }
                        Path cachedPdf = getOrCreatePdfFile(file, owner, onlyOfficeCfg, onlyOfficeCallbackBaseUrl, allowOnlyOfficeConvert);
                        if (cachedPdf != null && Files.exists(cachedPdf)) {
                            Path unencryptedPdf = ConfigUtil.isFileEncrypt() && owner != null
                                    ? EncryptionUtil.decryptFile(cachedPdf, owner.getPrivateKey())
                                    : cachedPdf;
                            if (unencryptedPdf != null && !unencryptedPdf.equals(cachedPdf)) {
                                final Path toDelete = unencryptedPdf;
                                // Register deletion BEFORE appendToPdf so Closer (LIFO) closes PDDocument before deleting
                                closer.register(() -> Files.deleteIfExists(toDelete));
                            }
                            new PdfFormatHandler().appendToPdf(unencryptedPdf, doc, fitImageToPage, margin, memUsageSettings, closer);
                        }
                        continue;
                    }

                    // Decrypt the file to a temporary file
                    Path unencryptedFile = EncryptionUtil.decryptFile(storedFile, file.getPrivateKey());
                    FormatHandler formatHandler = FormatHandlerUtil.find(file.getMimeType());
                    if (formatHandler != null) {
                        formatHandler.appendToPdf(unencryptedFile, doc, fitImageToPage, margin, memUsageSettings, closer);
                    }
                } catch (Exception e) {
                    log.warn("Skipping unconvertible file {} ({}) during document PDF export: {}",
                            file.getId(), file.getName(), e.getMessage());
                }
            }
            
            doc.save(outputStream); // Write to the output stream
            closer.close(); // Close all remaining opened PDF
        }
    }

    /**
     * Register bundled and system fonts for Java 2D (AWT) and iText PDF generation.
     */
    public static synchronized void registerFonts() {
        if (fontsRegistered) {
            return;
        }
        try {
            registerBundledFont("fonts/LiberationMono-Regular.ttf", "sismics_docs_font_mono", ".ttf", "LiberationMono-Regular");
            bundledCjkFontFile = registerBundledFont(BUNDLED_CJK_FONT_RESOURCE, "teedy_ng_font_cjk", ".ttf", BUNDLED_CJK_FONT_FAMILY);
            FontFactory.registerDirectories();
            fontsRegistered = true;
        } catch (Exception e) {
            log.error("Error loading bundled fonts", e);
        }
    }

    /**
     * Loads the bundled Pan-CJK TrueType font as an embedded (subsetted) PDFBox Type0 font.
     *
     * @param doc Target PDF document
     * @return Embedded font, or null if unavailable
     */
    public static PDFont loadBundledCjkFont(PDDocument doc) {
        registerFonts();
        Path fontFile = bundledCjkFontFile;
        if (fontFile == null || !Files.exists(fontFile)) {
            return null;
        }
        try {
            return PDType0Font.load(doc, fontFile.toFile());
        } catch (Exception e) {
            log.warn("Unable to embed bundled CJK font in PDF", e);
            return null;
        }
    }

    private static Path registerBundledFont(String resourcePath, String tempPrefix, String tempSuffix, String alias) throws Exception {
        URL url = Resources.getResource(resourcePath);
        try (InputStream is = url.openStream()) {
            Path file = Files.createTempFile(tempPrefix, tempSuffix);
            file.toFile().deleteOnExit();
            try (OutputStream os = Files.newOutputStream(file)) {
                ByteStreams.copy(is, os);
            }
            try {
                Font awtFont = Font.createFont(Font.TRUETYPE_FONT, file.toFile());
                GraphicsEnvironment.getLocalGraphicsEnvironment().registerFont(awtFont);
            } catch (Throwable t) {
                // AWT may be unavailable on minimal headless Linux/Docker images (e.g. missing fontconfig);
                // PDF generation through iText/PDFBox must keep working regardless.
                log.warn("Unable to register font " + alias + " with Java 2D: " + t.getMessage());
            }
            FontFactory.register(file.toAbsolutePath().toString(), alias);
            return file;
        }
    }

    /**
     * Returns an iText font provider that falls back to the bundled Pan-CJK font
     * whenever the requested font is unavailable or lacks CJK glyphs.
     *
     * @return IFontProvider
     */
    public static IFontProvider getFontProvider() {
        return getFontProvider(true);
    }

    /**
     * Returns an iText font provider aware of whether the document requires CJK glyphs.
     *
     * @param requireCjk true if the document contains CJK characters (zh/ja/ko)
     * @return IFontProvider
     */
    public static IFontProvider getFontProvider(boolean requireCjk) {
        registerFonts();
        final String[] nonCjkFallbacks = {"DejaVu Sans", "Liberation Sans", "Arial", BUNDLED_CJK_FONT_FAMILY};
        return (String familyName, String encoding, float size, int style, Color color) -> {
            float effectiveSize = size > 0 ? size : 11f;
            if (familyName != null && !familyName.isBlank()) {
                try {
                    com.lowagie.text.Font font = FontFactory.getFont(familyName, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, effectiveSize, style, color);
                    if (font != null && font.getBaseFont() != null
                            && (!requireCjk || supportsCjk(font.getBaseFont()))) {
                        return font;
                    }
                } catch (Exception e) {
                    // Ignore and fall back below
                }
            }
            if (!requireCjk) {
                for (String fallback : nonCjkFallbacks) {
                    try {
                        com.lowagie.text.Font font = FontFactory.getFont(fallback, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, effectiveSize, style, color);
                        if (font != null && font.getBaseFont() != null) {
                            return font;
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
            return FontFactory.getFont(BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, effectiveSize, style, color);
        };
    }

    private static boolean supportsCjk(BaseFont baseFont) {
        return baseFont.charExists('\u4e2d') && baseFont.charExists('\u6587');
    }

    /**
     * Converts a single file to a PDF file if needed and caches it (local FormatHandlers only).
     */
    public static Path getOrCreatePdfFile(File file, User user) throws Exception {
        return getOrCreatePdfFile(file, user, null, null, false);
    }

    /**
     * Dual-track single-file PDF conversion with disk caching ({@code <name>_pdf}) and per-file concurrency lock:
     * - Legacy / OpenDocument formats without high-fidelity local layout (.doc/.xls/.ppt/.ods/.odp/.rtf):
     *   prefers OnlyOffice ConvertService when operational & allowed, falling back cleanly to local FormatHandler.
     * - Modern formats (.docx/.xlsx/.pptx/.odt):
     *   uses local FormatHandler first and falls back to OnlyOffice ConvertService if local conversion throws.
     *
     * @return Path to the stored or cached PDF file, or {@code null} if not convertible
     */
    public static Path getOrCreatePdfFile(
            File file,
            User user,
            ConfigUtil.OnlyOfficeConfig onlyOfficeCfg,
            String onlyOfficeCallbackBaseUrl,
            boolean allowOnlyOfficeConvert) throws Exception {
        Path storageDir = DirectoryUtil.getStorageDirectory(file);

        // If it's already a native PDF, return the original stored file
        if (MimeType.APPLICATION_PDF.equals(file.getMimeType())) {
            return storageDir.resolve(file.getName());
        }

        // Fast-path check if converted PDF cache already exists
        Path cachedPdfFile = storageDir.resolve(file.getName() + "_pdf");
        if (Files.exists(cachedPdfFile)) {
            return cachedPdfFile;
        }

        Path storedFile = storageDir.resolve(file.getName());
        if (!Files.exists(storedFile)) {
            return null;
        }

        synchronized (lockForFile(file.getId())) {
            // Double-check after acquiring lock so concurrent requests convert only once
            if (Files.exists(cachedPdfFile)) {
                return cachedPdfFile;
            }

            boolean canUseOnlyOffice = allowOnlyOfficeConvert
                    && onlyOfficeCfg != null
                    && onlyOfficeCfg.isOperational()
                    && !Strings.isNullOrEmpty(onlyOfficeCallbackBaseUrl)
                    && !Strings.isNullOrEmpty(file.getDocumentId())
                    && OnlyOfficeService.supportsOnlyOfficePdf(file.getName());
            boolean preferOnlyOffice = OnlyOfficeService.prefersOnlyOfficePdf(file.getName());
            FormatHandler formatHandler = FormatHandlerUtil.find(file.getMimeType());

            if (!canUseOnlyOffice && formatHandler == null) {
                return null;
            }

            Path tempPdf = Files.createTempFile("converted_", ".pdf");
            boolean converted = false;
            try {
                if (preferOnlyOffice) {
                    // Track 1: Try OnlyOffice high-fidelity PDF first (for .doc/.xls/.ppt/.ods/.odp/.rtf)
                    if (canUseOnlyOffice) {
                        converted = OnlyOfficeService.convertFileToPdf(file, onlyOfficeCfg, onlyOfficeCallbackBaseUrl, tempPdf);
                    }
                    // Track 2: Seamless local Java FormatHandler fallback when OnlyOffice is disabled/unreachable/failed
                    if (!converted && formatHandler != null) {
                        converted = convertLocallyToPdf(formatHandler, storedFile, user, tempPdf);
                    }
                } else {
                    // Modern formats (.docx/.xlsx/.pptx/.odt) & other local formats: local first
                    if (formatHandler != null) {
                        converted = convertLocallyToPdf(formatHandler, storedFile, user, tempPdf);
                    }
                    // Auto-rescue via OnlyOffice if local converter failed
                    if (!converted && canUseOnlyOffice) {
                        log.info("Local PDF conversion failed for {}; falling back to OnlyOffice ConvertService", file.getName());
                        converted = OnlyOfficeService.convertFileToPdf(file, onlyOfficeCfg, onlyOfficeCallbackBaseUrl, tempPdf);
                    }
                }

                if (!converted || !Files.exists(tempPdf) || Files.size(tempPdf) == 0L) {
                    return null;
                }

                persistPdfCache(tempPdf, cachedPdfFile, user);
                return cachedPdfFile;
            } finally {
                Files.deleteIfExists(tempPdf);
            }
        }
    }

    /**
     * Atomically writes {@code plainPdf} into {@code cachedPdfFile}, encrypting when file encryption is active.
     */
    public static void persistPdfCache(Path plainPdf, Path cachedPdfFile, User user) throws Exception {
        Path stagedCache = Files.createTempFile(cachedPdfFile.getParent(), ".pdfcache_", ".tmp");
        try {
            try (InputStream pdfIn = Files.newInputStream(plainPdf);
                 OutputStream cachedOut = ConfigUtil.isFileEncrypt() && user != null
                         ? EncryptionUtil.encryptOutputStream(Files.newOutputStream(stagedCache), user.getPrivateKey())
                         : Files.newOutputStream(stagedCache)) {
                ByteStreams.copy(pdfIn, cachedOut);
            }
            Files.move(stagedCache, cachedPdfFile, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(stagedCache);
        }
    }

    private static boolean convertLocallyToPdf(FormatHandler formatHandler, Path storedFile, User user, Path tempPdf) {
        Path unencryptedFile = null;
        try {
            unencryptedFile = ConfigUtil.isFileEncrypt() && user != null
                    ? EncryptionUtil.decryptFile(storedFile, user.getPrivateKey())
                    : storedFile;
            MemoryUsageSetting memSetting = MemoryUsageSetting.setupMixed(50L * 1024L * 1024L);
            try (PDDocument doc = new PDDocument(memSetting);
                 Closer closer = Closer.create()) {
                formatHandler.appendToPdf(unencryptedFile, doc, false, 0, memSetting, closer);
                if (doc.getNumberOfPages() == 0) {
                    return false;
                }
                try (OutputStream pdfOut = Files.newOutputStream(tempPdf)) {
                    doc.save(pdfOut);
                }
            }
            return Files.exists(tempPdf) && Files.size(tempPdf) > 0L;
        } catch (Exception e) {
            log.warn("Local FormatHandler PDF conversion failed for {}: {}", storedFile.getFileName(), e.getMessage());
            try {
                Files.deleteIfExists(tempPdf);
            } catch (IOException ignored) {
            }
            return false;
        } finally {
            if (ConfigUtil.isFileEncrypt() && unencryptedFile != null && !unencryptedFile.equals(storedFile)) {
                try {
                    Files.deleteIfExists(unencryptedFile);
                } catch (Exception ignored) {
                }
            }
        }
    }
}

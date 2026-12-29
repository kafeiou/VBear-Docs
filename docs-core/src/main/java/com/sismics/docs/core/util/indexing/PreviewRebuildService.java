package com.sismics.docs.core.util.indexing;

import com.google.common.base.Strings;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.model.jpa.File;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.service.OnlyOfficeService;
import com.sismics.docs.core.util.ConfigUtil;
import com.sismics.docs.core.util.DirectoryUtil;
import com.sismics.docs.core.util.EncryptionUtil;
import com.sismics.docs.core.util.PdfUtil;
import com.sismics.docs.core.util.TransactionUtil;
import com.sismics.docs.core.util.format.FormatHandler;
import com.sismics.docs.core.util.format.FormatHandlerUtil;
import com.sismics.docs.core.util.format.PdfFormatHandler;
import com.sismics.util.ImageUtil;
import com.sismics.util.Scalr;
import com.sismics.util.context.ThreadLocalContext;
import com.sismics.util.mime.MimeType;
import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Background batch service to regenerate _web (1280px) and _thumb (256px) preview images
 * for existing uploaded files filtered by category (pdf, docx, xlsx, pptx, text, image).
 */
public class PreviewRebuildService {
    private static final Logger log = LoggerFactory.getLogger(PreviewRebuildService.class);

    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static volatile String phase = "IDLE";
    private static final AtomicInteger total = new AtomicInteger(0);
    private static final AtomicInteger processed = new AtomicInteger(0);
    private static final AtomicInteger succeeded = new AtomicInteger(0);
    private static final AtomicInteger failed = new AtomicInteger(0);
    private static volatile String errorMessage = "";
    private static volatile Set<String> selectedTypes = Set.of();

    private PreviewRebuildService() {}

    public static Set<String> normalizeTypes(String csv) {
        Set<String> result = new LinkedHashSet<>();
        if (csv == null || csv.trim().isEmpty()) {
            return Set.of("pdf", "docx", "xlsx", "pptx", "text", "image");
        }
        for (String raw : csv.split(",")) {
            String t = raw.trim().toLowerCase();
            if ("all".equals(t)) {
                return Set.of("pdf", "docx", "xlsx", "pptx", "text", "image");
            }
            switch (t) {
                case "pdf", "docx", "xlsx", "pptx", "text", "image" -> result.add(t);
                default -> { /* ignore unknown */ }
            }
        }
        return result.isEmpty() ? Set.of("pdf", "docx", "xlsx", "pptx", "text", "image") : result;
    }

    public static boolean matchesMimeType(String mimeType, Set<String> types) {
        if (mimeType == null) {
            return false;
        }
        if (types.contains("pdf") && MimeType.APPLICATION_PDF.equals(mimeType)) {
            return true;
        }
        if (types.contains("docx") && (MimeType.OFFICE_DOCUMENT.equals(mimeType)
                || MimeType.OPEN_DOCUMENT_TEXT.equals(mimeType)
                || MimeType.OFFICE_DOCUMENT_LEGACY.equals(mimeType)
                || "application/rtf".equals(mimeType)
                || "text/rtf".equals(mimeType))) {
            return true;
        }
        if (types.contains("xlsx") && (MimeType.OFFICE_SHEET.equals(mimeType)
                || MimeType.OFFICE_SHEET_LEGACY.equals(mimeType)
                || "application/vnd.oasis.opendocument.spreadsheet".equals(mimeType))) {
            return true;
        }
        if (types.contains("pptx") && (MimeType.OFFICE_PRESENTATION.equals(mimeType)
                || MimeType.OFFICE_PRESENTATION_LEGACY.equals(mimeType)
                || "application/vnd.oasis.opendocument.presentation".equals(mimeType))) {
            return true;
        }
        if (types.contains("text") && (
                MimeType.TEXT_PLAIN.equals(mimeType)
                || MimeType.TEXT_CSV.equals(mimeType)
                || MimeType.TEXT_MARKDOWN.equals(mimeType)
                || MimeType.TEXT_HTML.equals(mimeType)
                || "text/x-markdown".equals(mimeType))) {
            return true;
        }
        if (types.contains("image") && mimeType.startsWith("image/")) {
            return true;
        }
        return false;
    }

    public static boolean tryStart(Set<String> types) {
        return tryStart(types, null);
    }

    public static boolean tryStart(Set<String> types, String onlyOfficeCallbackBaseUrl) {
        if (!RUNNING.compareAndSet(false, true)) {
            return false;
        }
        selectedTypes = Set.copyOf(types);
        phase = "RUNNING";
        total.set(0);
        processed.set(0);
        succeeded.set(0);
        failed.set(0);
        errorMessage = "";

        Thread t = new Thread(() -> {
            try {
                List<String> fileIds = new ArrayList<>();
                TransactionUtil.handle(() -> {
                    EntityManager em = ThreadLocalContext.get().getEntityManager();
                    List<Object[]> rows = em.createQuery(
                            "select f.id, f.mimeType from File f where f.deleteDate is null order by f.createDate asc",
                            Object[].class)
                            .getResultList();
                    for (Object[] row : rows) {
                        String fid = (String) row[0];
                        String mime = (String) row[1];
                        if (matchesMimeType(mime, selectedTypes)) {
                            fileIds.add(fid);
                        }
                    }
                });

                total.set(fileIds.size());
                for (String fid : fileIds) {
                    try {
                        boolean ok = rebuildSingleFile(fid, onlyOfficeCallbackBaseUrl);
                        if (ok) {
                            succeeded.incrementAndGet();
                        } else {
                            failed.incrementAndGet();
                        }
                    } catch (Throwable e) {
                        log.warn("Preview rebuild failed for fileId={}: {}", fid, e.getMessage());
                        failed.incrementAndGet();
                    } finally {
                        processed.incrementAndGet();
                    }
                }
                phase = "DONE";
            } catch (Throwable e) {
                log.error("Batch preview rebuild failed", e);
                errorMessage = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                phase = "ERROR";
            } finally {
                RUNNING.set(false);
            }
        }, "vbear-preview-rebuild");
        t.setDaemon(true);
        t.start();
        return true;
    }

    private static boolean rebuildSingleFile(String fileId, String onlyOfficeCallbackBaseUrl) throws Exception {
        final boolean[] ok = { false };
        TransactionUtil.handle(() -> {
            EntityManager em = ThreadLocalContext.get().getEntityManager();
            File file = em.find(File.class, fileId);
            if (file == null || file.getDeleteDate() != null) {
                return;
            }
            User user = new UserDao().getById(file.getUserId());
            if (user == null) {
                return;
            }
            try {
                Path storageDir = DirectoryUtil.getStorageDirectory(file);
                Path storedFile = storageDir.resolve(file.getName());
                if (!Files.exists(storedFile)) {
                    return;
                }

                // Clear stale cached _pdf so rebuild produces fresh output
                Path cachedPdfPath = storageDir.resolve(file.getName() + "_pdf");
                Files.deleteIfExists(cachedPdfPath);

                BufferedImage image = null;

                // When OnlyOffice is operational, prefer OnlyOffice high-fidelity PDF conversion for Office files
                // (both legacy .doc/.xls/.ppt/.ods/.odp/.rtf and modern .docx/.xlsx/.pptx/.odt) so _pdf, _web,
                // and _thumb all match native Office layout cleanly.
                ConfigUtil.OnlyOfficeConfig ooCfg = ConfigUtil.getOnlyOfficeConfig();
                String effectiveCallbackBase = !Strings.isNullOrEmpty(onlyOfficeCallbackBaseUrl)
                        ? onlyOfficeCallbackBaseUrl
                        : OnlyOfficeService.resolveCallbackBaseUrl(ooCfg);
                if (ooCfg.isOperational()
                        && !Strings.isNullOrEmpty(effectiveCallbackBase)
                        && !Strings.isNullOrEmpty(file.getDocumentId())
                        && OnlyOfficeService.supportsOnlyOfficePdf(file.getName())) {
                    Path tempPdf = Files.createTempFile("rebuild_oo_", ".pdf");
                    try {
                        if (OnlyOfficeService.convertFileToPdf(file, ooCfg, effectiveCallbackBase, tempPdf)) {
                            PdfUtil.persistPdfCache(tempPdf, cachedPdfPath, user);
                            image = new PdfFormatHandler().generateThumbnail(tempPdf);
                        }
                    } catch (Throwable ooErr) {
                        log.warn("OnlyOffice preview rebuild fallback to local handler for {} ({}): {}",
                                file.getId(), file.getName(), ooErr.getMessage());
                    } finally {
                        Files.deleteIfExists(tempPdf);
                    }
                }

                // Fallback (or non-Office files): pure-Java local FormatHandler
                if (image == null) {
                    FormatHandler handler = FormatHandlerUtil.find(file.getMimeType());
                    if (handler == null) {
                        return;
                    }
                    Path unencrypted = ConfigUtil.isFileEncrypt()
                            ? EncryptionUtil.decryptFile(storedFile, user.getPrivateKey())
                            : storedFile;
                    try {
                        image = handler.generateThumbnail(unencrypted);
                    } finally {
                        if (ConfigUtil.isFileEncrypt() && unencrypted != null && !unencrypted.equals(storedFile)) {
                            Files.deleteIfExists(unencrypted);
                        }
                    }
                }

                if (image == null) {
                    return;
                }
                BufferedImage web = Scalr.resize(image, Scalr.Method.ULTRA_QUALITY, Scalr.Mode.AUTOMATIC, 1280);
                BufferedImage thumb = Scalr.resize(image, Scalr.Method.ULTRA_QUALITY, Scalr.Mode.AUTOMATIC, 256);
                image.flush();

                Path webPath = storageDir.resolve(file.getName() + "_web");
                try (OutputStream os = ConfigUtil.isFileEncrypt()
                        ? EncryptionUtil.encryptOutputStream(Files.newOutputStream(webPath), user.getPrivateKey())
                        : Files.newOutputStream(webPath)) {
                    ImageUtil.writeJpeg(web, os);
                }
                Path thumbPath = storageDir.resolve(file.getName() + "_thumb");
                try (OutputStream os = ConfigUtil.isFileEncrypt()
                        ? EncryptionUtil.encryptOutputStream(Files.newOutputStream(thumbPath), user.getPrivateKey())
                        : Files.newOutputStream(thumbPath)) {
                    ImageUtil.writeJpeg(thumb, os);
                }
                ok[0] = true;
            } catch (Throwable e) {
                log.warn("Unable to rebuild preview for file {} ({}): {}", file.getId(), file.getName(), e.getMessage());
            }
        });
        return ok[0];
    }

    public static JsonObject toJson() {
        int tot = total.get();
        int proc = processed.get();
        int pct = tot == 0 ? ("DONE".equals(phase) ? 100 : 0) : Math.min(100, (int) Math.round(proc * 100.0 / tot));
        JsonArrayBuilder typesArr = Json.createArrayBuilder();
        for (String t : selectedTypes) {
            typesArr.add(t);
        }
        return Json.createObjectBuilder()
                .add("running", RUNNING.get())
                .add("phase", phase)
                .add("total", tot)
                .add("processed", proc)
                .add("succeeded", succeeded.get())
                .add("failed", failed.get())
                .add("percent", pct)
                .add("types", typesArr)
                .add("error_message", errorMessage != null ? errorMessage : "")
                .build();
    }
}

package com.sismics.docs.core.listener.async;

import com.google.common.eventbus.AllowConcurrentEvents;
import com.google.common.eventbus.Subscribe;
import com.sismics.docs.core.dao.FileDao;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.event.FileCreatedAsyncEvent;
import com.sismics.docs.core.event.FileEvent;
import com.sismics.docs.core.event.FileUpdatedAsyncEvent;
import com.sismics.docs.core.model.context.AppContext;
import com.sismics.docs.core.model.jpa.File;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.util.DirectoryUtil;
import com.sismics.docs.core.util.EncryptionUtil;
import com.sismics.docs.core.util.FileUtil;
import com.sismics.docs.core.util.TransactionUtil;
import com.sismics.docs.core.util.format.FormatHandler;
import com.sismics.docs.core.util.format.FormatHandlerUtil;
import com.sismics.util.ImageUtil;
import com.sismics.util.Scalr;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Cipher;
import javax.crypto.CipherOutputStream;
import java.awt.image.BufferedImage;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Listener on file processing.
 * 
 * @author bgamard
 */
public class FileProcessingAsyncListener {
    /**
     * Logger.
     */
    private static final Logger log = LoggerFactory.getLogger(FileProcessingAsyncListener.class);

    /**
     * Striped per-file locks to prevent two async events for the same fileId from concurrently
     * generating thumbnails or running OCR / text extraction.
     */
    private static final Object[] FILE_LOCKS = new Object[128];

    static {
        for (int i = 0; i < FILE_LOCKS.length; i++) {
            FILE_LOCKS[i] = new Object();
        }
    }

    private static Object lockForFile(String fileId) {
        if (fileId == null) {
            return FILE_LOCKS[0];
        }
        return FILE_LOCKS[Math.floorMod(fileId.hashCode(), FILE_LOCKS.length)];
    }

    /**
     * File created.
     *
     * @param event File created event
     */
    @Subscribe
    @AllowConcurrentEvents
    public void on(final FileCreatedAsyncEvent event) {
        if (log.isInfoEnabled()) {
            log.info("File created event: " + event.toString());
        }

        processFile(event, true);
    }

    /**
     * File updated.
     *
     * @param event File updated event
     */
    @Subscribe
    @AllowConcurrentEvents
    public void on(final FileUpdatedAsyncEvent event) {
        log.info("File updated event: " + event.toString());

        processFile(event, false);
    }

    /**
     * Process a file :
     * Generate thumbnails
     * Extract and save text content (when {@code event.isExtractContent()} is true)
     *
     * @param event File event
     * @param isFileCreated True if the file was just created
     */
    private void processFile(FileEvent event, boolean isFileCreated) {
        try {
            synchronized (lockForFile(event.getFileId())) {
                processFileLocked(event, isFileCreated);
            }
        } finally {
            FileUtil.endProcessingFile(event.getFileId());
        }
    }

    private void processFileLocked(FileEvent event, boolean isFileCreated) {
        AtomicReference<File> file = new AtomicReference<>();
        AtomicReference<User> user = new AtomicReference<>();

        // Open a first transaction to get what we need to start the processing
        TransactionUtil.handle(() -> {
            // Generate thumbnail, extract content
            file.set(new FileDao().getActiveById(event.getFileId()));
            if (file.get() == null) {
                // The file has been deleted since
                return;
            }

            // Get the creating user from the database for its private key
            UserDao userDao = new UserDao();
            user.set(userDao.getById(file.get().getUserId()));
            // Refresh OCR config cache while EntityManager is active
            com.sismics.docs.core.util.ConfigUtil.getOcrConfig();
        });

        // Process the file outside of a transaction
        if (user.get() == null || file.get() == null) {
            // The user or file has been deleted
            return;
        }

        // Find a format handler
        FormatHandler formatHandler = FormatHandlerUtil.find(file.get().getMimeType());
        if (formatHandler == null) {
            log.info("Format unhandled: " + file.get().getMimeType());
            return;
        }

        // Generate thumbnails unless already present and reuse is requested (e.g. attach after orphan upload)
        generateThumbnails(formatHandler, event, user.get(), file.get());

        // Orphan upload events skip heavy text extraction / OCR and search indexing until attached to a document
        if (!event.isExtractContent()) {
            log.info("Skipping content extraction for thumbnail-only event: " + file.get().getId());
            return;
        }

        String content = extractContent(formatHandler, event, file.get());

        // Open a new transaction to save the file content
        TransactionUtil.handle(() -> {
            // Save the file to database
            FileDao fileDao = new FileDao();
            File freshFile = fileDao.getActiveById(event.getFileId());
            if (freshFile == null) {
                // The file has been deleted since the text extraction started, ignore the result
                return;
            }

            freshFile.setContent(content);
            fileDao.update(freshFile);

            // Update index with the updated file
            if (isFileCreated) {
                AppContext.getInstance().getIndexingHandler().createFile(freshFile);
            } else {
                AppContext.getInstance().getIndexingHandler().updateFile(freshFile);
            }
        });
    }

    /**
     * Generate web and thumbnail variations for a file outside of a database transaction.
     */
    private void generateThumbnails(FormatHandler formatHandler, FileEvent event, User user, File file) {
        if (event.isSkipExistingThumbnails() && hasExistingThumbnails(file)) {
            log.debug("Reusing existing thumbnails for file: " + file.getId());
            return;
        }

        BufferedImage image = null;
        BufferedImage web = null;
        BufferedImage thumbnail = null;
        try {
            image = formatHandler.generateThumbnail(event.getUnencryptedFile());
            if (image != null) {
                // Generate thumbnails from image
                web = Scalr.resize(image, Scalr.Method.ULTRA_QUALITY, Scalr.Mode.AUTOMATIC, 1280);
                thumbnail = Scalr.resize(image, Scalr.Method.ULTRA_QUALITY, Scalr.Mode.AUTOMATIC, 256);
                image.flush();
                image = null;

                // Re-resolve the current file location in case an unencrypted orphan file was attached/moved concurrently
                File currentFile = resolveFreshActiveFile(event.getFileId());
                if (currentFile == null) {
                    return;
                }
                Path storageDir = DirectoryUtil.getStorageDirectory(currentFile);

                // Write "web" encrypted image
                Path outputFile = storageDir.resolve(currentFile.getName() + "_web");
                try (OutputStream outputStream = EncryptionUtil.encryptOutputStream(Files.newOutputStream(outputFile), user.getPrivateKey())) {
                    ImageUtil.writeJpeg(web, outputStream);
                }

                // Write "thumb" encrypted image
                outputFile = storageDir.resolve(currentFile.getName() + "_thumb");
                try (OutputStream outputStream = EncryptionUtil.encryptOutputStream(Files.newOutputStream(outputFile), user.getPrivateKey())) {
                    ImageUtil.writeJpeg(thumbnail, outputStream);
                }
            }
        } catch (Throwable e) {
            log.error("Unable to generate thumbnails for: " + file, e);
        } finally {
            if (image != null) {
                image.flush();
            }
            if (web != null) {
                web.flush();
            }
            if (thumbnail != null) {
                thumbnail.flush();
            }
        }
    }

    private boolean hasExistingThumbnails(File file) {
        if (file == null || file.getName() == null) {
            return false;
        }
        try {
            Path storageDir = DirectoryUtil.getStorageDirectory(file);
            return Files.exists(storageDir.resolve(file.getName() + "_web"))
                    && Files.exists(storageDir.resolve(file.getName() + "_thumb"));
        } catch (Exception e) {
            return false;
        }
    }

    private File resolveFreshActiveFile(String fileId) {
        AtomicReference<File> freshRef = new AtomicReference<>();
        TransactionUtil.handle(() -> freshRef.set(new FileDao().getActiveById(fileId)));
        return freshRef.get();
    }

    /**
     * Extract text content from a file.
     * This is executed outside of a transaction.
     *
     * @param formatHandler Format handler
     * @param event File event
     * @param file Fresh file
     * @return Text content
     */
    private String extractContent(FormatHandler formatHandler, FileEvent event, File file) {
        // Extract text content from the file
        long startTime = System.currentTimeMillis();
        String content = null;
        log.info("Start extracting content from: " + file);
        try {
            content = formatHandler.extractContent(event.getLanguage(), event.getUnencryptedFile());
        } catch (Throwable e) {
            log.error("Error extracting content from: " + file, e);
        }
        log.info(MessageFormat.format("File content extracted in {0}ms: " + file.getId(), System.currentTimeMillis() - startTime));

        return content;
    }
}

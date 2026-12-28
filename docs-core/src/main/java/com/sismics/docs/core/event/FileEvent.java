package com.sismics.docs.core.event;

import com.google.common.base.MoreObjects;

import java.nio.file.Path;

/**
 * New file event.
 *
 * @author bgamard
 */
public abstract class FileEvent extends UserEvent {
    /**
     * File ID.
     */
    private String fileId;
    
    /**
     * Language of the file.
     */
    private String language;
    
    /**
     * Unencrypted original file.
     */
    private Path unencryptedFile;

    /**
     * Whether to perform full text extraction / OCR and search indexing.
     * Orphan (unattached) file uploads default to thumbnail-only until attached to a document.
     */
    private boolean extractContent = true;

    /**
     * Whether to reuse existing thumbnail / web preview files on disk instead of regenerating them.
     */
    private boolean skipExistingThumbnails = false;

    public String getFileId() {
        return fileId;
    }

    public void setFileId(String fileId) {
        this.fileId = fileId;
    }

    public String getLanguage() {
        return language;
    }

    public void setLanguage(String language) {
        this.language = language;
    }

    public Path getUnencryptedFile() {
        return unencryptedFile;
    }

    public FileEvent setUnencryptedFile(Path unencryptedFile) {
        this.unencryptedFile = unencryptedFile;
        return this;
    }

    public boolean isExtractContent() {
        return extractContent;
    }

    public FileEvent setExtractContent(boolean extractContent) {
        this.extractContent = extractContent;
        return this;
    }

    public boolean isSkipExistingThumbnails() {
        return skipExistingThumbnails;
    }

    public FileEvent setSkipExistingThumbnails(boolean skipExistingThumbnails) {
        this.skipExistingThumbnails = skipExistingThumbnails;
        return this;
    }

    @Override
    public String toString() {
        return MoreObjects.toStringHelper(this)
            .add("fileId", fileId)
            .add("language", language)
            .add("extractContent", extractContent)
            .add("skipExistingThumbnails", skipExistingThumbnails)
            .toString();
    }
}
package com.sismics.util.mime;

import java.io.IOException;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Utility to check MIME types.
 *
 * @author bgamard
 */
public class MimeTypeUtil {
    /**
     * Try to guess the MIME type of a file.
     * 
     * @param file File to inspect
     * @param name File name
     * @return MIME type
     * @throws IOException e
     */
    public static String guessMimeType(Path file, String name) throws IOException {
        if (name != null) {
            String lower = name.trim().toLowerCase();
            if (lower.endsWith(".md") || lower.endsWith(".markdown")) {
                return MimeType.TEXT_MARKDOWN;
            }
            if (lower.endsWith(".html") || lower.endsWith(".htm")) {
                return MimeType.TEXT_HTML;
            }
            if (lower.endsWith(".txt") || lower.endsWith(".log")) {
                return MimeType.TEXT_PLAIN;
            }
            if (lower.endsWith(".csv")) {
                return MimeType.TEXT_CSV;
            }
            if (lower.endsWith(".doc")) {
                return MimeType.OFFICE_DOCUMENT_LEGACY;
            }
            if (lower.endsWith(".xls")) {
                return MimeType.OFFICE_SHEET_LEGACY;
            }
            if (lower.endsWith(".ppt")) {
                return MimeType.OFFICE_PRESENTATION_LEGACY;
            }
        }

        String mimeType = Files.probeContentType(file);

        if (mimeType == null && name != null) {
            mimeType = URLConnection.getFileNameMap().getContentTypeFor(name);
        }

        if (mimeType == null) {
            return MimeType.DEFAULT;
        }

        return mimeType;
    }
    
    /**
     * Get a file extension linked to a MIME type.
     * 
     * @param mimeType MIME type
     * @return File extension
     */
    public static String getFileExtension(String mimeType) {
        switch (mimeType) {
            case MimeType.APPLICATION_ZIP:
                return "zip";
            case MimeType.IMAGE_GIF:
                return "gif";
            case MimeType.IMAGE_JPEG:
                return "jpg";
            case MimeType.IMAGE_PNG:
                return "png";
            case MimeType.APPLICATION_PDF:
                return "pdf";
            case MimeType.OPEN_DOCUMENT_TEXT:
                return "odt";
            case MimeType.OFFICE_DOCUMENT:
                return "docx";
            case MimeType.OFFICE_PRESENTATION:
                return "pptx";
            case MimeType.OFFICE_SHEET:
                return "xlsx";
            case MimeType.OFFICE_DOCUMENT_LEGACY:
                return "doc";
            case MimeType.OFFICE_PRESENTATION_LEGACY:
                return "ppt";
            case MimeType.OFFICE_SHEET_LEGACY:
                return "xls";
            case MimeType.TEXT_PLAIN:
                return "txt";
            case MimeType.TEXT_CSV:
                return "csv";
            case MimeType.TEXT_MARKDOWN:
                return "md";
            case MimeType.TEXT_HTML:
                return "html";
            case MimeType.VIDEO_MP4:
                return "mp4";
            case MimeType.VIDEO_WEBM:
                return "webm";
            default:
                return "bin";
        }
    }
}

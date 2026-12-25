package com.sismics.docs.core.util;

import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Filename sanitization, uploader-name prefixing, and collision-free numbering utilities
 * for document share uploads.
 */
public final class ShareFilenameUtil {
    public static final int MAX_FILENAME_LENGTH = 200;
    private static final int MAX_UPLOADER_PREFIX_LENGTH = 48;

    private ShareFilenameUtil() {
    }

    /**
     * Strips path traversal segments, filesystem-illegal characters, and control characters
     * from an untrusted text fragment (filename or uploader name).
     *
     * @param raw Untrusted input
     * @return Sanitized string (never null; may be empty)
     */
    public static String sanitizeComponent(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        // Remove ASCII control chars
        s = s.replaceAll("[\\p{Cntrl}]+", " ");
        // Replace forbidden filesystem characters and path separators
        s = s.replaceAll("[\\\\/:*?\"<>|]+", "_");
        // Neutralize parent-directory traversal patterns
        while (s.contains("..")) {
            s = s.replace("..", "_");
        }
        // Collapse repeated spaces and underscores cleanly
        s = s.replaceAll("\\s+", " ").trim();
        // Strip leading dots/spaces/underscores and trailing dots/spaces in O(n) without regex backtracking
        int start = 0;
        int end = s.length();
        while (start < end) {
            char c = s.charAt(start);
            if (c == '.' || c == '_' || Character.isWhitespace(c)) {
                start++;
            } else {
                break;
            }
        }
        while (end > start) {
            char c = s.charAt(end - 1);
            if (c == '.' || Character.isWhitespace(c)) {
                end--;
            } else {
                break;
            }
        }
        return s.substring(start, end);
    }

    /**
     * Resolves a safe, unique filename for a share upload:
     * <ol>
     *   <li>Strips directory paths and sanitizes illegal characters.</li>
     *   <li>Optionally prefixes {@code <uploaderName>_} when {@code uploaderName} is provided.</li>
     *   <li>Truncates cleanly within {@value #MAX_FILENAME_LENGTH} characters while preserving extension.</li>
     *   <li>Appends {@code " (2)"}, {@code " (3)"}, ... on case-insensitive collision with {@code existingNames}.</li>
     * </ol>
     *
     * @param originalFileName Original uploaded filename
     * @param uploaderName Optional uploader display name
     * @param existingNames Existing filenames to avoid colliding with (may be null)
     * @return Safe, collision-free filename
     */
    public static String resolveUniqueFileName(String originalFileName, String uploaderName, Collection<String> existingNames) {
        String leaf = extractLeafName(originalFileName);
        String ext = "";
        String base = leaf;
        int dotIdx = leaf.lastIndexOf('.');
        if (dotIdx > 0 && dotIdx < leaf.length() - 1) {
            String rawExt = sanitizeComponent(leaf.substring(dotIdx + 1)).replace(" ", "");
            if (!rawExt.isEmpty() && rawExt.length() <= 20) {
                ext = "." + rawExt;
                base = leaf.substring(0, dotIdx);
            }
        }

        base = sanitizeComponent(base);
        if (base.isEmpty()) {
            base = "file";
        }

        String prefix = sanitizeComponent(uploaderName);
        if (prefix.length() > MAX_UPLOADER_PREFIX_LENGTH) {
            prefix = prefix.substring(0, MAX_UPLOADER_PREFIX_LENGTH).trim();
        }
        if (!prefix.isEmpty()) {
            base = prefix + "_" + base;
        }

        Set<String> lowerExisting = new HashSet<>();
        if (existingNames != null) {
            for (String n : existingNames) {
                if (n != null) {
                    lowerExisting.add(n.toLowerCase(Locale.ROOT));
                }
            }
        }

        String candidate = buildCandidate(base, "", ext);
        if (!lowerExisting.contains(candidate.toLowerCase(Locale.ROOT))) {
            return candidate;
        }

        int seq = 2;
        while (seq < 100_000) {
            String suffix = " (" + seq + ")";
            candidate = buildCandidate(base, suffix, ext);
            if (!lowerExisting.contains(candidate.toLowerCase(Locale.ROOT))) {
                return candidate;
            }
            seq++;
        }
        return buildCandidate(base, "_" + System.currentTimeMillis(), ext);
    }

    private static String extractLeafName(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.replace('\\', '/');
        int lastSlash = s.lastIndexOf('/');
        return lastSlash >= 0 ? s.substring(lastSlash + 1) : s;
    }

    private static String buildCandidate(String base, String suffix, String ext) {
        int maxBaseLen = Math.max(1, MAX_FILENAME_LENGTH - suffix.length() - ext.length());
        String trimmedBase = base.length() > maxBaseLen ? base.substring(0, maxBaseLen).trim() : base;
        if (trimmedBase.isEmpty()) {
            trimmedBase = "file";
        }
        return trimmedBase + suffix + ext;
    }
}

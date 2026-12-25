package com.sismics.docs.core.util;

import jakarta.json.Json;
import jakarta.json.JsonNumber;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonReader;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Date;
import java.util.Locale;
import java.util.Set;

/**
 * Zero-dependency HS256 JWT signing/verification and format helpers for OnlyOffice Document Server.
 */
public final class OnlyOfficeJwtUtil {
    private static final String HEADER_JSON = "{\"alg\":\"HS256\",\"typ\":\"JWT\"}";
    private static final String HEADER_B64 = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(HEADER_JSON.getBytes(StandardCharsets.UTF_8));
    private static final String FILE_TOKEN_PURPOSE = "onlyoffice_file";

    private static final Set<String> WORD_EDIT_EXTS = Set.of("docx", "odt");
    private static final Set<String> CELL_EDIT_EXTS = Set.of("xlsx", "ods", "csv");
    private static final Set<String> SLIDE_EDIT_EXTS = Set.of("pptx", "odp");
    private static final Set<String> PDF_EDIT_EXTS = Set.of("pdf");

    private static final Set<String> WORD_VIEW_ONLY_EXTS = Set.of("doc");
    private static final Set<String> CELL_VIEW_ONLY_EXTS = Set.of("xls");
    private static final Set<String> SLIDE_VIEW_ONLY_EXTS = Set.of("ppt");

    private OnlyOfficeJwtUtil() {
    }

    /**
     * Signs a JSON object payload as an HS256 JWT string.
     */
    public static String signJwt(JsonObject payload, String secret) {
        if (payload == null) {
            throw new IllegalArgumentException("JWT payload is required");
        }
        if (secret == null || secret.isEmpty()) {
            throw new IllegalArgumentException("JWT secret is required");
        }
        String payloadB64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.toString().getBytes(StandardCharsets.UTF_8));
        String signingInput = HEADER_B64 + "." + payloadB64;
        byte[] sig = hmacSha256(signingInput, secret);
        String sigB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(sig);
        return signingInput + "." + sigB64;
    }

    /**
     * Verifies an HS256 JWT token using constant-time signature comparison and enforces numeric {@code exp} if present.
     *
     * @throws SecurityException if the token is malformed, has invalid algorithm/signature, or is expired
     */
    public static JsonObject verifyJwt(String token, String secret) {
        if (token == null || token.trim().isEmpty() || secret == null || secret.isEmpty()) {
            throw new SecurityException("Missing JWT token or secret");
        }
        String trimmed = token.trim();
        String[] parts = trimmed.split("\\.");
        if (parts.length != 3) {
            throw new SecurityException("Malformed JWT token");
        }

        // Verify header alg == HS256
        JsonObject header;
        try {
            String headerStr = new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8);
            try (JsonReader reader = Json.createReader(new StringReader(headerStr))) {
                header = reader.readObject();
            }
        } catch (Exception e) {
            throw new SecurityException("Invalid JWT header", e);
        }
        String alg = header.getString("alg", "");
        if (!"HS256".equals(alg)) {
            throw new SecurityException("Unsupported JWT algorithm: " + alg);
        }

        // Verify HMAC-SHA256 signature in constant time
        byte[] providedSig;
        try {
            providedSig = Base64.getUrlDecoder().decode(parts[2]);
        } catch (IllegalArgumentException e) {
            throw new SecurityException("Invalid JWT signature encoding", e);
        }
        byte[] expectedSig = hmacSha256(parts[0] + "." + parts[1], secret);
        if (!MessageDigest.isEqual(expectedSig, providedSig)) {
            throw new SecurityException("Invalid JWT signature");
        }

        // Decode payload JSON
        JsonObject payload;
        try {
            String payloadStr = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            try (JsonReader reader = Json.createReader(new StringReader(payloadStr))) {
                payload = reader.readObject();
            }
        } catch (Exception e) {
            throw new SecurityException("Invalid JWT payload", e);
        }

        // Enforce expiration if exp claim is present
        if (payload.containsKey("exp") && payload.get("exp") instanceof JsonNumber) {
            long expEpochSec = payload.getJsonNumber("exp").longValue();
            long nowSec = System.currentTimeMillis() / 1000L;
            if (nowSec > expEpochSec) {
                throw new SecurityException("JWT token has expired");
            }
        }

        return payload;
    }

    /**
     * Signs a short-lived single-file access/callback token bound to a specific file, document, user, and mode.
     */
    public static String signFileAccessToken(
            String fileId,
            String documentId,
            String userId,
            String mode,
            long ttlSeconds,
            String secret) {
        long nowSec = System.currentTimeMillis() / 1000L;
        JsonObjectBuilder b = Json.createObjectBuilder()
                .add("purpose", FILE_TOKEN_PURPOSE)
                .add("fid", fileId)
                .add("did", documentId)
                .add("uid", userId)
                .add("mode", mode)
                .add("iat", nowSec)
                .add("exp", nowSec + Math.max(60L, ttlSeconds));
        return signJwt(b.build(), secret);
    }

    /**
     * Verifies a single-file access/callback token and returns its validated claims.
     */
    public static FileAccessClaims verifyFileAccessToken(String token, String secret) {
        JsonObject payload = verifyJwt(token, secret);
        if (!FILE_TOKEN_PURPOSE.equals(payload.getString("purpose", ""))) {
            throw new SecurityException("Invalid file access token purpose");
        }
        String fileId = payload.getString("fid", "");
        String docId = payload.getString("did", "");
        String userId = payload.getString("uid", "");
        String mode = payload.getString("mode", "");
        if (fileId.isEmpty() || docId.isEmpty() || userId.isEmpty() || mode.isEmpty()) {
            throw new SecurityException("Incomplete file access token claims");
        }
        return new FileAccessClaims(fileId, docId, userId, mode);
    }

    /**
     * Builds a deterministic OnlyOffice {@code document.key} (<= 128 chars, [0-9a-zA-Z._-])
     * shared by all co-editors opening the same latest file version.
     */
    public static String buildDocumentKey(String fileId, Date createDate) {
        long ts = createDate != null ? createDate.getTime() : 0L;
        String raw = "vbear-" + (fileId == null ? "unknown" : fileId) + "-" + ts;
        String sanitized = raw.replaceAll("[^0-9a-zA-Z._-]", "_");
        return sanitized.length() > 128 ? sanitized.substring(0, 128) : sanitized;
    }

    public static String getExtension(String fileName) {
        if (fileName == null) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dot + 1).trim().toLowerCase(Locale.ROOT);
    }

    public static boolean isEditableExtension(String ext) {
        if (ext == null) {
            return false;
        }
        String lower = ext.trim().toLowerCase(Locale.ROOT);
        return WORD_EDIT_EXTS.contains(lower)
                || CELL_EDIT_EXTS.contains(lower)
                || SLIDE_EDIT_EXTS.contains(lower)
                || PDF_EDIT_EXTS.contains(lower);
    }

    /**
     * Returns true if the extension supports OnlyOffice "View in OnlyOffice" mode.
     * PDF intentionally uses the built-in PDF.js viewer rather than OnlyOffice view-only mode.
     */
    public static boolean isViewableExtension(String ext) {
        if (ext == null) {
            return false;
        }
        String lower = ext.trim().toLowerCase(Locale.ROOT);
        return WORD_EDIT_EXTS.contains(lower)
                || CELL_EDIT_EXTS.contains(lower)
                || SLIDE_EDIT_EXTS.contains(lower)
                || WORD_VIEW_ONLY_EXTS.contains(lower)
                || CELL_VIEW_ONLY_EXTS.contains(lower)
                || SLIDE_VIEW_ONLY_EXTS.contains(lower);
    }

    public static String getDocumentType(String ext) {
        if (ext == null) {
            return null;
        }
        String lower = ext.trim().toLowerCase(Locale.ROOT);
        if (WORD_EDIT_EXTS.contains(lower) || WORD_VIEW_ONLY_EXTS.contains(lower)) {
            return "word";
        }
        if (CELL_EDIT_EXTS.contains(lower) || CELL_VIEW_ONLY_EXTS.contains(lower)) {
            return "cell";
        }
        if (SLIDE_EDIT_EXTS.contains(lower) || SLIDE_VIEW_ONLY_EXTS.contains(lower)) {
            return "slide";
        }
        if (PDF_EDIT_EXTS.contains(lower)) {
            return "pdf";
        }
        return null;
    }

    private static byte[] hmacSha256(String data, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    }

    public static final class FileAccessClaims {
        private final String fileId;
        private final String documentId;
        private final String userId;
        private final String mode;

        public FileAccessClaims(String fileId, String documentId, String userId, String mode) {
            this.fileId = fileId;
            this.documentId = documentId;
            this.userId = userId;
            this.mode = mode;
        }

        public String getFileId() { return fileId; }
        public String getDocumentId() { return documentId; }
        public String getUserId() { return userId; }
        public String getMode() { return mode; }
    }
}

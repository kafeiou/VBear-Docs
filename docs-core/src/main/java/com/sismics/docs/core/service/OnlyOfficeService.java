package com.sismics.docs.core.service;

import com.google.common.base.Strings;
import com.sismics.docs.core.model.jpa.File;
import com.sismics.docs.core.util.ConfigUtil;
import com.sismics.docs.core.util.OnlyOfficeJwtUtil;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Date;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * HTTP/HTTPS client service for OnlyOffice Document Server connectivity verification,
 * SSRF-safe edited file retrieval, and on-demand Office-to-PDF conversion,
 * with opt-in self-signed SSL/TLS support.
 */
public final class OnlyOfficeService {
    private static final Logger log = LoggerFactory.getLogger(OnlyOfficeService.class);
    private static final MediaType JSON_MEDIA_TYPE = MediaType.get("application/json; charset=utf-8");
    private static final int MAX_URL_LENGTH = 250;
    private static final int MAX_SECRET_LENGTH = 128;

    public static final long MAX_PDF_CONVERSION_BYTES = 100L * 1024L * 1024L; // 100 MB
    public static final long PDF_CONVERSION_TIMEOUT_MS = 120_000L; // 120 seconds
    public static final long PDF_CONVERSION_POLL_INTERVAL_MS = 1_500L;
    private static final long CONVERSION_TOKEN_TTL_SECONDS = 300L; // 5 minutes
    private static final Semaphore CONVERSION_SEMAPHORE = new Semaphore(4);

    /**
     * Extensions that prefer OnlyOffice high-fidelity PDF conversion when OnlyOffice is operational
     * (legacy binary Office formats & OpenDocument spreadsheets/presentations/RTF).
     */
    private static final Set<String> PREFER_ONLYOFFICE_PDF_EXTS = Set.of("doc", "xls", "ppt", "ods", "odp", "rtf");

    /**
     * Modern formats that use local Java FormatHandlers first and fall back to OnlyOffice on local error.
     */
    private static final Set<String> FALLBACK_ONLYOFFICE_PDF_EXTS = Set.of("docx", "xlsx", "pptx", "odt");

    private OnlyOfficeService() {
    }

    public static final class TestResult {
        private final boolean ok;
        private final String version;
        private final String error;

        public TestResult(boolean ok, String version, String error) {
            this.ok = ok;
            this.version = version != null ? version : "";
            this.error = error != null ? error : "";
        }

        public boolean isOk() { return ok; }
        public String getVersion() { return version; }
        public String getError() { return error; }
    }

    /**
     * Validates an OnlyOffice or callback URL (http/https only, valid host, no embedded credentials).
     *
     * @return Normalized URL without trailing slashes
     */
    public static String validateAndNormalizeUrl(String rawUrl, String fieldName, boolean required) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            if (required) {
                throw new IllegalArgumentException(fieldName + " is required");
            }
            return "";
        }
        String trimmed = rawUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.length() > MAX_URL_LENGTH) {
            throw new IllegalArgumentException(fieldName + " must be at most " + MAX_URL_LENGTH + " characters");
        }
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid " + fieldName + " format");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalArgumentException(fieldName + " must use http:// or https://");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException(fieldName + " must include a valid host");
        }
        if (uri.getUserInfo() != null && !uri.getUserInfo().isEmpty()) {
            throw new IllegalArgumentException(fieldName + " must not contain embedded credentials");
        }
        return trimmed;
    }

    /**
     * Validates an OnlyOffice JWT secret (mandatory when enabling or testing).
     */
    public static String validateJwtSecret(String secret) {
        if (secret == null || secret.trim().isEmpty()) {
            throw new IllegalArgumentException("JWT secret is required");
        }
        String trimmed = secret.trim();
        if (trimmed.length() > MAX_SECRET_LENGTH) {
            throw new IllegalArgumentException("JWT secret must be at most " + MAX_SECRET_LENGTH + " characters");
        }
        return trimmed;
    }

    /**
     * Builds an OkHttpClient configured with strict or trust-all SSL verification and redirects disabled.
     */
    public static OkHttpClient buildHttpClient(boolean trustSelfSigned, int timeoutSeconds) {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .connectTimeout(Math.min(15, timeoutSeconds), TimeUnit.SECONDS)
                .readTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .writeTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false);

        if (trustSelfSigned) {
            try {
                X509ExtendedTrustManager trustAll = new X509ExtendedTrustManager() {
                    @Override public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) {}
                    @Override public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) {}
                    @Override public void checkClientTrusted(X509Certificate[] chain, String authType, javax.net.ssl.SSLEngine engine) {}
                    @Override public void checkServerTrusted(X509Certificate[] chain, String authType, javax.net.ssl.SSLEngine engine) {}
                    @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {}
                    @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {}
                    @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                };
                SSLContext sslContext = SSLContext.getInstance("TLS");
                sslContext.init(null, new TrustManager[] { trustAll }, new SecureRandom());
                SSLSocketFactory socketFactory = sslContext.getSocketFactory();
                builder.sslSocketFactory(socketFactory, trustAll);
                builder.hostnameVerifier((hostname, session) -> true);
            } catch (Exception e) {
                throw new IllegalStateException("Failed to initialize trust-all SSL context for OnlyOffice", e);
            }
        }
        return builder.build();
    }

    /**
     * Runs a live two-step verification against OnlyOffice Document Server:
     * 1. GET /healthcheck returns HTTP 200 with body "true" (tests network & TLS / trust_self_signed).
     * 2. POST /coauthoring/CommandService.ashx with HS256-signed {"c":"version"} confirms JWT secret match and fetches version.
     */
    public static TestResult testConnection(
            String publicUrlRaw,
            String internalUrlRaw,
            String jwtSecretRaw,
            boolean trustSelfSigned) {
        String publicUrl;
        String internalUrl;
        String jwtSecret;
        try {
            publicUrl = validateAndNormalizeUrl(publicUrlRaw, "public_url", true);
            internalUrl = validateAndNormalizeUrl(internalUrlRaw, "internal_url", false);
            jwtSecret = validateJwtSecret(jwtSecretRaw);
        } catch (IllegalArgumentException e) {
            return new TestResult(false, "", e.getMessage());
        }

        String targetBase = !internalUrl.isEmpty() ? internalUrl : publicUrl;
        OkHttpClient client = buildHttpClient(trustSelfSigned, 20);

        // Step 1: /healthcheck
        Request healthReq = new Request.Builder()
                .url(targetBase + "/healthcheck")
                .get()
                .build();
        try (Response resp = client.newCall(healthReq).execute()) {
            ResponseBody body = resp.body();
            String bodyText = body != null ? body.string().trim() : "";
            if (!resp.isSuccessful()) {
                return new TestResult(false, "", "Healthcheck failed (HTTP " + resp.code() + ")");
            }
            if (!"true".equalsIgnoreCase(bodyText)) {
                return new TestResult(false, "", "Unexpected /healthcheck response: " + truncate(bodyText, 120));
            }
        } catch (SSLException e) {
            String hint = trustSelfSigned
                    ? "TLS handshake failed: " + e.getMessage()
                    : "SSL certificate verification failed (" + e.getMessage() + "). Enable 'Trust self-signed SSL/TLS certificates' if using a self-signed certificate.";
            return new TestResult(false, "", hint);
        } catch (IOException e) {
            return new TestResult(false, "", "Cannot reach OnlyOffice server (" + targetBase + "): " + e.getMessage());
        }

        // Step 2: HS256 JWT verification via CommandService.ashx {"c": "version"}
        JsonObject cmdPayload = Json.createObjectBuilder().add("c", "version").build();
        String jwtToken = OnlyOfficeJwtUtil.signJwt(cmdPayload, jwtSecret);
        JsonObject cmdBody = Json.createObjectBuilder()
                .add("c", "version")
                .add("token", jwtToken)
                .build();
        Request cmdReq = new Request.Builder()
                .url(targetBase + "/coauthoring/CommandService.ashx")
                .header("Authorization", "Bearer " + jwtToken)
                .post(RequestBody.create(cmdBody.toString(), JSON_MEDIA_TYPE))
                .build();
        try (Response resp = client.newCall(cmdReq).execute()) {
            ResponseBody body = resp.body();
            String bodyText = body != null ? body.string().trim() : "";
            if (!resp.isSuccessful()) {
                return new TestResult(false, "", "CommandService JWT check failed (HTTP " + resp.code() + ")");
            }
            JsonObject json;
            try (JsonReader reader = Json.createReader(new StringReader(bodyText))) {
                json = reader.readObject();
            } catch (Exception e) {
                return new TestResult(false, "", "Invalid JSON from OnlyOffice CommandService: " + truncate(bodyText, 120));
            }
            int errCode = json.getInt("error", -1);
            if (errCode == 6) {
                return new TestResult(false, "", "JWT secret mismatch (OnlyOffice returned error 6: invalid token)");
            }
            if (errCode != 0) {
                return new TestResult(false, "", "OnlyOffice CommandService error code: " + errCode);
            }
            String version = json.getString("version", "");
            return new TestResult(true, version, "");
        } catch (SSLException e) {
            return new TestResult(false, "", "TLS handshake failed during JWT check: " + e.getMessage());
        } catch (IOException e) {
            return new TestResult(false, "", "CommandService request failed: " + e.getMessage());
        }
    }

    /**
     * Rewrites a callback download URL from configured publicUrl prefix to internalUrl prefix when set,
     * and strictly enforces that the final download host/port matches configured OnlyOffice server (anti-SSRF).
     */
    public static String resolveAndValidateDownloadUrl(String rawDownloadUrl, ConfigUtil.OnlyOfficeConfig cfg) {
        if (Strings.isNullOrEmpty(rawDownloadUrl) || cfg == null) {
            throw new SecurityException("Missing callback download URL or OnlyOffice configuration");
        }
        String candidate = rawDownloadUrl.trim();
        String publicUrl = cfg.getPublicUrl();
        String internalUrl = cfg.getInternalUrl();

        // Rewrite public prefix -> internal prefix to avoid Docker hairpin NAT failures
        if (!internalUrl.isEmpty() && !publicUrl.isEmpty()
                && candidate.regionMatches(true, 0, publicUrl, 0, publicUrl.length())) {
            String suffix = candidate.substring(publicUrl.length());
            if (suffix.isEmpty() || suffix.startsWith("/") || suffix.startsWith("?")) {
                candidate = internalUrl + suffix;
            }
        }

        URI downloadUri;
        try {
            downloadUri = URI.create(candidate);
        } catch (Exception e) {
            throw new SecurityException("Invalid callback download URL");
        }
        String scheme = downloadUri.getScheme() == null ? "" : downloadUri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new SecurityException("Unsupported callback download scheme: " + scheme);
        }
        if (downloadUri.getUserInfo() != null && !downloadUri.getUserInfo().isEmpty()) {
            throw new SecurityException("Callback download URL must not include credentials");
        }

        boolean matchesInternal = !internalUrl.isEmpty() && matchesOrigin(downloadUri, URI.create(internalUrl));
        boolean matchesPublic = !publicUrl.isEmpty() && matchesOrigin(downloadUri, URI.create(publicUrl));
        if (!matchesInternal && !matchesPublic) {
            throw new SecurityException("Callback download URL host/port does not match configured OnlyOffice server");
        }
        return candidate;
    }

    /**
     * Streams the edited document from OnlyOffice into {@code targetFile} using SSRF validation and configured TLS policy.
     *
     * @return Exact downloaded byte size
     */
    public static long downloadEditedFile(String rawDownloadUrl, ConfigUtil.OnlyOfficeConfig cfg, Path targetFile) throws IOException {
        String safeUrl = resolveAndValidateDownloadUrl(rawDownloadUrl, cfg);
        OkHttpClient client = buildHttpClient(cfg.isTrustSelfSigned(), 120);
        Request req = new Request.Builder()
                .url(safeUrl)
                .get()
                .build();
        try (Response resp = client.newCall(req).execute()) {
            if (!resp.isSuccessful() || resp.body() == null) {
                throw new IOException("Failed to download edited file from OnlyOffice (HTTP " + resp.code() + ")");
            }
            Files.copy(resp.body().byteStream(), targetFile, StandardCopyOption.REPLACE_EXISTING);
            return Files.size(targetFile);
        }
    }

    /**
     * Returns true if this filename's extension should prefer OnlyOffice high-fidelity PDF conversion
     * when OnlyOffice is operational (falling back to local FormatHandler if unavailable).
     */
    public static boolean prefersOnlyOfficePdf(String fileName) {
        String ext = OnlyOfficeJwtUtil.getExtension(fileName);
        return PREFER_ONLYOFFICE_PDF_EXTS.contains(ext);
    }

    /**
     * Returns true if this filename's extension can be converted to PDF via OnlyOffice ConvertService.
     */
    public static boolean supportsOnlyOfficePdf(String fileName) {
        String ext = OnlyOfficeJwtUtil.getExtension(fileName);
        return PREFER_ONLYOFFICE_PDF_EXTS.contains(ext) || FALLBACK_ONLYOFFICE_PDF_EXTS.contains(ext);
    }

    /**
     * Resolves the callback base URL that OnlyOffice Document Server uses to fetch files from FormosaBearV
     * without an active HTTP servlet request (e.g. background rebuild tasks).
     */
    public static String resolveCallbackBaseUrl(ConfigUtil.OnlyOfficeConfig cfg) {
        return resolveCallbackBaseUrl(cfg, null, null, 0, null);
    }

    /**
     * Resolves the callback base URL that OnlyOffice Document Server uses to fetch files from FormosaBearV.
     */
    public static String resolveCallbackBaseUrl(
            ConfigUtil.OnlyOfficeConfig cfg,
            String scheme,
            String serverName,
            int serverPort,
            String contextPath) {
        if (cfg != null && !Strings.isNullOrEmpty(cfg.getCallbackUrl())) {
            return cfg.getCallbackUrl();
        }
        String baseUrl = ConfigUtil.getBaseUrl();
        if (!Strings.isNullOrEmpty(baseUrl)) {
            return baseUrl;
        }
        if (!Strings.isNullOrEmpty(scheme) && !Strings.isNullOrEmpty(serverName)) {
            String ctx = Strings.nullToEmpty(contextPath);
            boolean defaultPort = serverPort <= 0
                    || ("http".equalsIgnoreCase(scheme) && serverPort == 80)
                    || ("https".equalsIgnoreCase(scheme) && serverPort == 443);
            return scheme + "://" + serverName + (defaultPort ? "" : ":" + serverPort) + ctx;
        }
        return "http://localhost:8080";
    }

    /**
     * Converts a stored document file to PDF using OnlyOffice Document Server's {@code /ConvertService.ashx}.
     * Never throws on conversion/network failure; logs a warning and returns {@code false} for graceful fallback.
     */
    public static boolean convertFileToPdf(
            File file,
            ConfigUtil.OnlyOfficeConfig cfg,
            String callbackBaseUrl,
            Path targetPdf) {
        if (file == null || cfg == null || !cfg.isOperational()
                || Strings.isNullOrEmpty(callbackBaseUrl)
                || Strings.isNullOrEmpty(file.getDocumentId())
                || targetPdf == null) {
            return false;
        }
        String ext = OnlyOfficeJwtUtil.getExtension(file.getName());
        if (!supportsOnlyOfficePdf(file.getName())) {
            return false;
        }
        Long fileSize = file.getSize();
        if (fileSize != null && fileSize > MAX_PDF_CONVERSION_BYTES) {
            log.warn("Skipping OnlyOffice PDF conversion for {} ({} bytes exceeds 100 MB limit)",
                    file.getName(), fileSize);
            return false;
        }

        boolean acquired = false;
        try {
            acquired = CONVERSION_SEMAPHORE.tryAcquire(15, TimeUnit.SECONDS);
            if (!acquired) {
                log.warn("OnlyOffice PDF conversion concurrency limit reached; skipping for file {}", file.getId());
                return false;
            }
            String token = OnlyOfficeJwtUtil.signFileAccessToken(
                    file.getId(),
                    file.getDocumentId(),
                    file.getUserId(),
                    "view",
                    CONVERSION_TOKEN_TTL_SECONDS,
                    cfg.getJwtSecret());
            String encodedToken = URLEncoder.encode(token, StandardCharsets.UTF_8);
            String base = callbackBaseUrl.endsWith("/")
                    ? callbackBaseUrl.substring(0, callbackBaseUrl.length() - 1)
                    : callbackBaseUrl;
            String downloadUrl = base + "/api/onlyoffice/download/" + file.getId() + "?token=" + encodedToken;
            String key = buildConversionKey(file.getId(), file.getCreateDate());
            String targetBase = !Strings.isNullOrEmpty(cfg.getInternalUrl())
                    ? cfg.getInternalUrl()
                    : cfg.getPublicUrl();

            return convertViaEndpoint(
                    targetBase,
                    downloadUrl,
                    ext,
                    file.getName() != null ? file.getName() : ("file." + ext),
                    key,
                    cfg,
                    targetPdf,
                    PDF_CONVERSION_TIMEOUT_MS,
                    PDF_CONVERSION_POLL_INTERVAL_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            log.warn("OnlyOffice PDF conversion failed for file {} ({}): {}", file.getId(), file.getName(), e.getMessage());
            deleteQuietly(targetPdf);
            return false;
        } finally {
            if (acquired) {
                CONVERSION_SEMAPHORE.release();
            }
        }
    }

    /**
     * Executes the OnlyOffice {@code /ConvertService.ashx} request (with polling until {@code endConvert=true}
     * or timeout) and downloads the verified PDF into {@code targetPdf}.
     */
    public static boolean convertViaEndpoint(
            String targetBase,
            String downloadUrl,
            String fileExt,
            String title,
            String key,
            ConfigUtil.OnlyOfficeConfig cfg,
            Path targetPdf,
            long timeoutMs,
            long pollIntervalMs) {
        if (Strings.isNullOrEmpty(targetBase) || Strings.isNullOrEmpty(downloadUrl)
                || Strings.isNullOrEmpty(fileExt) || cfg == null || targetPdf == null) {
            return false;
        }
        String normalizedBase = targetBase.endsWith("/") ? targetBase.substring(0, targetBase.length() - 1) : targetBase;
        long deadline = System.currentTimeMillis() + Math.max(1000L, timeoutMs);

        JsonObject unsignedPayload = Json.createObjectBuilder()
                .add("async", false)
                .add("filetype", fileExt)
                .add("key", key)
                .add("outputtype", "pdf")
                .add("title", title != null ? title : ("file." + fileExt))
                .add("url", downloadUrl)
                .build();
        String jwt = OnlyOfficeJwtUtil.signJwt(unsignedPayload, cfg.getJwtSecret());
        JsonObject requestPayload = Json.createObjectBuilder()
                .add("async", false)
                .add("filetype", fileExt)
                .add("key", key)
                .add("outputtype", "pdf")
                .add("title", title != null ? title : ("file." + fileExt))
                .add("url", downloadUrl)
                .add("token", jwt)
                .build();
        String bodyStr = requestPayload.toString();

        while (System.currentTimeMillis() < deadline) {
            long remainingSec = Math.max(5L, (deadline - System.currentTimeMillis()) / 1000L);
            OkHttpClient client = buildHttpClient(cfg.isTrustSelfSigned(), (int) Math.min(60L, remainingSec));
            Request req = new Request.Builder()
                    .url(normalizedBase + "/ConvertService.ashx")
                    .header("Accept", "application/json")
                    .header("Authorization", "Bearer " + jwt)
                    .post(RequestBody.create(bodyStr, JSON_MEDIA_TYPE))
                    .build();
            try (Response resp = client.newCall(req).execute()) {
                ResponseBody body = resp.body();
                String respText = body != null ? body.string().trim() : "";
                if (!resp.isSuccessful()) {
                    log.warn("OnlyOffice ConvertService HTTP {} for {}: {}", resp.code(), title, truncate(respText, 200));
                    return false;
                }
                JsonObject json;
                try (JsonReader reader = Json.createReader(new StringReader(respText))) {
                    json = reader.readObject();
                } catch (Exception e) {
                    log.warn("OnlyOffice ConvertService returned non-JSON for {}: {}", title, truncate(respText, 200));
                    return false;
                }
                if (json.containsKey("error") && !json.isNull("error")) {
                    int errCode = json.getInt("error", 0);
                    if (errCode != 0) {
                        log.warn("OnlyOffice ConvertService error code {} for {}", errCode, title);
                        return false;
                    }
                }
                boolean endConvert = json.getBoolean("endConvert", false);
                if (endConvert) {
                    String fileUrl = json.containsKey("fileUrl") && !json.isNull("fileUrl")
                            ? json.getString("fileUrl", "").trim() : "";
                    if (fileUrl.isEmpty()) {
                        log.warn("OnlyOffice ConvertService completed without fileUrl for {}", title);
                        return false;
                    }
                    downloadEditedFile(fileUrl, cfg, targetPdf);
                    if (!hasPdfMagicHeader(targetPdf)) {
                        log.warn("OnlyOffice ConvertService output is not a valid PDF for {}", title);
                        deleteQuietly(targetPdf);
                        return false;
                    }
                    return true;
                }
            } catch (Exception e) {
                log.warn("OnlyOffice ConvertService call failed for {}: {}", title, e.getMessage());
                deleteQuietly(targetPdf);
                return false;
            }

            long sleepMs = Math.min(Math.max(100L, pollIntervalMs), Math.max(0L, deadline - System.currentTimeMillis()));
            if (sleepMs <= 0) {
                break;
            }
            try {
                Thread.sleep(sleepMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        log.warn("OnlyOffice ConvertService timed out after {}ms for {}", timeoutMs, title);
        deleteQuietly(targetPdf);
        return false;
    }

    static boolean hasPdfMagicHeader(Path path) {
        if (path == null || !Files.exists(path)) {
            return false;
        }
        try (InputStream is = Files.newInputStream(path)) {
            byte[] header = new byte[5];
            int n = is.read(header);
            return n == 5
                    && header[0] == '%'
                    && header[1] == 'P'
                    && header[2] == 'D'
                    && header[3] == 'F'
                    && header[4] == '-';
        } catch (IOException e) {
            return false;
        }
    }

    private static String buildConversionKey(String fileId, Date createDate) {
        long ts = createDate != null ? createDate.getTime() : 0L;
        String raw = "conv-" + (fileId == null ? "unknown" : fileId) + "-" + ts;
        String sanitized = raw.replaceAll("[^0-9a-zA-Z._-]", "_");
        return sanitized.length() > 128 ? sanitized.substring(0, 128) : sanitized;
    }

    private static void deleteQuietly(Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
            }
        }
    }

    private static boolean matchesOrigin(URI candidate, URI allowed) {
        if (candidate == null || allowed == null) {
            return false;
        }
        String cHost = candidate.getHost();
        String aHost = allowed.getHost();
        if (cHost == null || aHost == null || !cHost.equalsIgnoreCase(aHost)) {
            return false;
        }
        return effectivePort(candidate) == effectivePort(allowed);
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() > 0) {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}

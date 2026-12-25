package com.sismics.docs.core.service;

import com.google.common.base.Strings;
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

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;
import java.io.IOException;
import java.io.StringReader;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * HTTP/HTTPS client service for OnlyOffice Document Server connectivity verification
 * and SSRF-safe edited file retrieval, with opt-in self-signed SSL/TLS support.
 */
public final class OnlyOfficeService {
    private static final MediaType JSON_MEDIA_TYPE = MediaType.get("application/json; charset=utf-8");
    private static final int MAX_URL_LENGTH = 250;
    private static final int MAX_SECRET_LENGTH = 128;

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
        if (isIpLiteralHost(uri.getHost())) {
            throw new IllegalArgumentException(fieldName + " host must be a DNS hostname");
        }

        // SSRF hardening: reject local/private/special-use network destinations.
        try {
            InetAddress[] addresses = InetAddress.getAllByName(uri.getHost());
            for (InetAddress address : addresses) {
                if (address.isAnyLocalAddress()
                        || address.isLoopbackAddress()
                        || address.isLinkLocalAddress()
                        || address.isSiteLocalAddress()
                        || address.isMulticastAddress()) {
                    throw new IllegalArgumentException(fieldName + " host points to a disallowed network address");
                }
            }
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException(fieldName + " host cannot be resolved");
        }

        return trimmed;
    }

    private static boolean isIpLiteralHost(String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        return host.matches("^\\d{1,3}(\\.\\d{1,3}){3}$") || host.contains(":");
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

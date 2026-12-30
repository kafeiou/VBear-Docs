package com.sismics.docs.core.util;

import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.ResourceBundle;

import com.google.common.base.Strings;
import com.sismics.docs.core.constant.Constants;
import com.sismics.docs.core.constant.ConfigType;
import com.sismics.docs.core.dao.ConfigDao;
import com.sismics.docs.core.model.jpa.Config;
import com.sismics.util.context.ThreadLocalContext;

import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;

/**
 * Configuration parameter utilities.
 *
 */
public class ConfigUtil {

    private static Boolean cachedFileEncrypt = null;
    private static volatile OcrConfig cachedOcrConfig = null;
    private static volatile OnlyOfficeConfig cachedOnlyOfficeConfig = null;
    private static volatile FileDiffConfig cachedFileDiffConfig = null;

    public static void resetCache() {
        cachedFileEncrypt = null;
        cachedOcrConfig = null;
        cachedOnlyOfficeConfig = null;
        cachedFileDiffConfig = null;
        cachedServerPropsMtime = -1L;
        cachedMaintenanceMode = false;
    }

    private static boolean hasActiveEntityManager() {
        return ThreadLocalContext.get() != null && ThreadLocalContext.get().getEntityManager() != null;
    }

    private static boolean getBundleBoolean(String key, boolean defaultVal) {
        try {
            return "1".equals(getConfigBundle().getString(key).trim())
                    || "true".equalsIgnoreCase(getConfigBundle().getString(key).trim());
        } catch (Exception e) {
            return defaultVal;
        }
    }

    /**
     * Returns true if uploaded files should be encrypted on disk.
     * Once locked in the database, this value can never be changed.
     */
    public static boolean isFileEncrypt() {
        if (hasActiveEntityManager()) {
            try {
                ConfigDao configDao = new ConfigDao();
                Config config = configDao.getById(ConfigType.FILE_ENCRYPT);
                if (config != null && config.getValue() != null) {
                    boolean val = "1".equals(config.getValue().trim()) || Boolean.parseBoolean(config.getValue().trim());
                    cachedFileEncrypt = val;
                    return val;
                }
            } catch (Exception ignored) {
            }
        }
        if (cachedFileEncrypt == null) {
            cachedFileEncrypt = getBundleBoolean("file.encrypt", false);
        }
        return cachedFileEncrypt;
    }

    /**
     * Returns true if the file encryption mode has been permanently locked.
     * Also automatically locks if any file already exists in T_FILE.
     */
    public static boolean isFileEncryptLocked() {
        if (!hasActiveEntityManager()) {
            return true;
        }
        try {
            ConfigDao configDao = new ConfigDao();
            Config lockedConfig = configDao.getById(ConfigType.FILE_ENCRYPT_LOCKED);
            if (lockedConfig != null && ("1".equals(lockedConfig.getValue()) || Boolean.parseBoolean(lockedConfig.getValue()))) {
                return true;
            }
            EntityManager em = ThreadLocalContext.get().getEntityManager();
            Query q = em.createNativeQuery("select count(f.FIL_ID_C) from T_FILE f");
            long fileCount = ((Number) q.getSingleResult()).longValue();
            if (fileCount > 0) {
                boolean currentEncrypt = isFileEncrypt();
                configDao.update(ConfigType.FILE_ENCRYPT, Boolean.toString(currentEncrypt));
                configDao.update(ConfigType.FILE_ENCRYPT_LOCKED, "true");
                cachedFileEncrypt = currentEncrypt;
                return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    /**
     * Permanently lock the file encryption mode.
     */
    public static void lockFileEncrypt(boolean encrypt) {
        cachedFileEncrypt = encrypt;
        if (hasActiveEntityManager()) {
            ConfigDao configDao = new ConfigDao();
            configDao.update(ConfigType.FILE_ENCRYPT, Boolean.toString(encrypt));
            configDao.update(ConfigType.FILE_ENCRYPT_LOCKED, "true");
        }
    }

    /**
     * Ensure file encryption mode is locked (called when the first file is created).
     */
    public static void ensureFileEncryptLocked() {
        if (hasActiveEntityManager() && !isFileEncryptLocked()) {
            lockFileEncrypt(isFileEncrypt());
        }
    }

    /**
     * Returns true if deleting a file should permanently delete it from disk (instead of moving to delete/storage).
     */
    public static boolean isFileDelete() {
        if (hasActiveEntityManager()) {
            try {
                ConfigDao configDao = new ConfigDao();
                Config config = configDao.getById(ConfigType.FILE_DELETE);
                if (config != null && config.getValue() != null) {
                    return "1".equals(config.getValue().trim()) || Boolean.parseBoolean(config.getValue().trim());
                }
            } catch (Exception ignored) {
            }
        }
        return getBundleBoolean("file.delete", false);
    }

    /**
     * Returns true if duplicate filenames are allowed for the same user.
     */
    public static boolean canFileDuplicate() {
        if (hasActiveEntityManager()) {
            try {
                ConfigDao configDao = new ConfigDao();
                Config config = configDao.getById(ConfigType.FILE_DUPLICATE);
                if (config != null && config.getValue() != null) {
                    return "1".equals(config.getValue().trim()) || Boolean.parseBoolean(config.getValue().trim());
                }
            } catch (Exception ignored) {
            }
        }
        return getBundleBoolean("file.duplicate", false);
    }

    /**
     * Returns true if file download is enabled. Default is true.
     */
    public static boolean canFileDownload() {
        if (hasActiveEntityManager()) {
            try {
                ConfigDao configDao = new ConfigDao();
                Config config = configDao.getById(ConfigType.FILE_DOWNLOAD);
                if (config != null && config.getValue() != null) {
                    return "1".equals(config.getValue().trim()) || Boolean.parseBoolean(config.getValue().trim());
                }
            } catch (Exception ignored) {
            }
        }
        return getBundleBoolean("file.download", true);
    }

    private static final String SERVER_PROPERTIES_FILE = "server.properties";
    private static final String MAINTENANCE_MODE_KEY = "maintenance.mode";

    private static volatile long cachedServerPropsMtime = -1L;
    private static volatile boolean cachedMaintenanceMode = false;

    /**
     * Ensures {@code <docs.home>/server.properties} exists with default {@code maintenance.mode=false}.
     */
    public static void ensureServerPropertiesFile() {
        try {
            Path propsFile = getServerPropertiesPath();
            if (!Files.exists(propsFile)) {
                Path parent = propsFile.getParent();
                if (parent != null && !Files.exists(parent)) {
                    Files.createDirectories(parent);
                }
                String defaultContent = "# Server configuration\nmaintenance.mode=false\n";
                Files.writeString(propsFile, defaultContent, StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) {
        }
    }

    public static Path getServerPropertiesPath() {
        return DirectoryUtil.getBaseDataDirectory().resolve(SERVER_PROPERTIES_FILE);
    }

    /**
     * Reads {@code maintenance.mode} from {@code <docs.home>/server.properties}.
     * Reloads automatically when the file modification timestamp changes. Default is false.
     */
    public static boolean isMaintenanceModeEnabled() {
        try {
            Path propsFile = getServerPropertiesPath();
            if (!Files.exists(propsFile)) {
                cachedServerPropsMtime = -1L;
                cachedMaintenanceMode = false;
                return false;
            }
            long mtime = Files.getLastModifiedTime(propsFile).toMillis();
            if (mtime != cachedServerPropsMtime) {
                Properties props = new Properties();
                try (InputStream is = Files.newInputStream(propsFile)) {
                    props.load(is);
                }
                String val = props.getProperty(MAINTENANCE_MODE_KEY, "false").trim();
                cachedMaintenanceMode = "true".equalsIgnoreCase(val) || "1".equals(val);
                cachedServerPropsMtime = mtime;
            }
            return cachedMaintenanceMode;
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * Returns true if server maintenance mode is enabled in {@code <docs.home>/server.properties}.
     */
    public static boolean isFileSwapEnabled() {
        return isMaintenanceModeEnabled();
    }

    /**
     * Returns true if non-admin users are allowed to view groups they do not belong to. Default is false.
     */
    public static boolean canGroupViewAll() {
        if (hasActiveEntityManager()) {
            try {
                ConfigDao configDao = new ConfigDao();
                Config config = configDao.getById(ConfigType.GROUP_VIEW_ALL);
                if (config != null && config.getValue() != null) {
                    return "1".equals(config.getValue().trim()) || Boolean.parseBoolean(config.getValue().trim());
                }
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    /**
     * Returns true if non-admin users are allowed to self-manage their own delegates. Default is false.
     */
    public static boolean canUserSelfManageDelegation() {
        if (hasActiveEntityManager()) {
            try {
                ConfigDao configDao = new ConfigDao();
                Config config = configDao.getById(ConfigType.USER_DELEGATION_SELF_MANAGE);
                if (config != null && config.getValue() != null) {
                    return "1".equals(config.getValue().trim()) || Boolean.parseBoolean(config.getValue().trim());
                }
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    /**
     * Returns true if personal private tag spaces are enabled globally. Default is true.
     */
    public static boolean isPersonalTagSpaceEnabled() {
        if (hasActiveEntityManager()) {
            try {
                ConfigDao configDao = new ConfigDao();
                Config config = configDao.getById(ConfigType.PERSONAL_TAG_SPACE_ENABLED);
                if (config != null && config.getValue() != null) {
                    String v = config.getValue().trim();
                    return "1".equals(v) || Boolean.parseBoolean(v);
                }
            } catch (Exception ignored) {
            }
        }
        return true;
    }

    public static final String DEFAULT_PREVIEW_WATERMARK_DATE_FORMAT = "dd MMM yyyy";

    /**
     * Returns true if document preview watermark is enabled. Default is false.
     */
    public static boolean isPreviewWatermarkEnabled() {
        if (hasActiveEntityManager()) {
            try {
                ConfigDao configDao = new ConfigDao();
                Config config = configDao.getById(ConfigType.PREVIEW_WATERMARK_ENABLED);
                if (config != null && config.getValue() != null) {
                    return "1".equals(config.getValue().trim()) || Boolean.parseBoolean(config.getValue().trim());
                }
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    /**
     * Returns the date format pattern for document preview watermark. Default is "dd MMM yyyy".
     */
    public static String getPreviewWatermarkDateFormat() {
        if (hasActiveEntityManager()) {
            try {
                ConfigDao configDao = new ConfigDao();
                Config config = configDao.getById(ConfigType.PREVIEW_WATERMARK_DATE_FORMAT);
                if (config != null && !Strings.isNullOrEmpty(config.getValue()) && !config.getValue().trim().isEmpty()) {
                    return config.getValue().trim();
                }
            } catch (Exception ignored) {
            }
        }
        return DEFAULT_PREVIEW_WATERMARK_DATE_FORMAT;
    }

    /**
     * Returns the textual value of a configuration parameter.
     *
     * @param configType Type of the configuration parameter
     * @return Textual value of the configuration parameter
     * @throws IllegalStateException Configuration parameter undefined
     */
    public static String getConfigStringValue(ConfigType configType) {
        ConfigDao configDao = new ConfigDao();
        Config config = configDao.getById(configType);
        if (config == null) {
            throw new IllegalStateException("Config parameter not found: " + configType);
        }
        return config.getValue();
    }

    /**
     * Returns the configuration resource bundle.
     *
     * @return Resource bundle
     */
    public static ResourceBundle getConfigBundle() {
        return ResourceBundle.getBundle("config");
    }

    /**
     * Returns the integer value of a configuration parameter.
     *
     * @param configType Type of the configuration parameter
     * @return Integer value of the configuration parameter
     * @throws IllegalStateException Configuration parameter undefined
     */
    public static int getConfigIntegerValue(ConfigType configType) {
        String value = getConfigStringValue(configType);

        return Integer.parseInt(value);
    }

    /**
     * Returns the long value of a configuration parameter.
     *
     * @param configType Type of the configuration parameter
     * @return Long value of the configuration parameter
     * @throws IllegalStateException Configuration parameter undefined
     */
    public static long getConfigLongValue(ConfigType configType) {
        String value = getConfigStringValue(configType);

        return Long.parseLong(value);
    }

    /**
     * Returns the boolean value of a configuration parameter.
     *
     * @param configType Type of the configuration parameter
     * @return Boolean value of the configuration parameter
     * @throws IllegalStateException Configuration parameter undefined
     */
    public static boolean getConfigBooleanValue(ConfigType configType) {
        String value = getConfigStringValue(configType);
        return Boolean.parseBoolean(value);
    }

    /**
     * Returns the boolean value of a configuration parameter with a default value.
     *
     * @param configType Type of the configuration parameter
     * @param defaultValue Default value to return if the configuration parameter is undefined
     * @return Boolean value of the configuration parameter
     */
    public static boolean getConfigBooleanValue(ConfigType configType, boolean defaultValue) {
        try {
            return getConfigBooleanValue(configType);
        } catch (IllegalStateException e) {
            return defaultValue;
        }
    }

    /**
     * Normalizes a Base URL by trimming, ensuring protocol prefix, and removing trailing slashes.
     *
     * @param url Input URL
     * @return Normalized Base URL
     */
    public static String normalizeBaseUrl(String url) {
        if (Strings.isNullOrEmpty(url)) {
            return "http://localhost:8080";
        }
        url = url.trim();
        // If protocol is missing, prepend http://
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "http://" + url;
        }
        // Strip trailing slashes in linear time
        int end = url.length();
        while (end > 0 && url.charAt(end - 1) == '/') {
            end--;
        }
        url = url.substring(0, end);
        return url;
    }

    /**
     * Returns the application base URL used for email links and external share links.
     * Priority:
     * 1. Database configuration (T_CONFIG: BASE_URL)
     * 2. Environment variable (DOCS_BASE_URL)
     * 3. System property (docs.base_url)
     * 4. Default to http://localhost:8080 (or detected port)
     *
     * @return Base URL
     */
    public static String getBaseUrl() {
        if (hasActiveEntityManager()) {
            try {
                ConfigDao configDao = new ConfigDao();
                Config config = configDao.getById(ConfigType.BASE_URL);
                if (config != null && !Strings.isNullOrEmpty(config.getValue())) {
                    return normalizeBaseUrl(config.getValue());
                }
            } catch (Exception ignored) {
            }
        }
        String envBaseUrl = System.getenv(Constants.BASE_URL_ENV);
        if (!Strings.isNullOrEmpty(envBaseUrl)) {
            return normalizeBaseUrl(envBaseUrl);
        }
        String propBaseUrl = System.getProperty("docs.base_url", System.getProperty("base_url"));
        if (!Strings.isNullOrEmpty(propBaseUrl)) {
            return normalizeBaseUrl(propBaseUrl);
        }
        String port = System.getProperty("jetty.http.port", "8080");
        return "http://localhost:" + port;
    }

    /**
     * Returns the application/sender name used in emails and notifications.
     * Priority:
     * 1. Database configuration (T_CONFIG: SMTP_FROM_NAME)
     * 2. Database configuration (T_CONFIG: THEME name, if not empty and not 'Teedy')
     * 3. Default to FormosaBearV
     *
     * @return Mail application name
     */
    public static String getMailAppName() {
        if (hasActiveEntityManager()) {
            try {
                ConfigDao configDao = new ConfigDao();
                Config fromNameConfig = configDao.getById(ConfigType.SMTP_FROM_NAME);
                if (fromNameConfig != null && !Strings.isNullOrEmpty(fromNameConfig.getValue())) {
                    return fromNameConfig.getValue().trim();
                }
                Config themeConfig = configDao.getById(ConfigType.THEME);
                if (themeConfig != null && !Strings.isNullOrEmpty(themeConfig.getValue())) {
                    try (JsonReader reader = Json.createReader(new StringReader(themeConfig.getValue()))) {
                        JsonObject themeJson = reader.readObject();
                        String themeName = themeJson.getString("name", null);
                        if (!Strings.isNullOrEmpty(themeName) && !"Teedy".equalsIgnoreCase(themeName.trim())) {
                            return themeName.trim();
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return "VBear";
    }

    public static final String DEFAULT_OCR_ENGINE = "tesseract";
    public static final String DEFAULT_OCR_AI_BASE_URL = "http://localhost:11434";
    public static final int DEFAULT_OCR_AI_TIMEOUT_SECONDS = 120;
    public static final String DEFAULT_OCR_AI_PROMPT =
            "Transcribe all visible text, numbers, and tables from this image verbatim in plain text. " +
            "Preserve original language and line breaks. Do not translate, summarize, or add commentary.";

    /**
     * Snapshot of OCR configuration safe to read outside JPA transactions.
     */
    public static class OcrConfig {
        private final boolean enabled;
        private final String engine;
        private final boolean fallbackTesseract;
        private final String aiBaseUrl;
        private final String aiApiKey;
        private final String aiModel;
        private final int aiTimeoutSeconds;
        private final String aiPrompt;
        private final boolean pdfForceAi;
        private final String tesseractPath;

        public OcrConfig(boolean enabled, String engine, boolean fallbackTesseract, String aiBaseUrl,
                         String aiApiKey, String aiModel, int aiTimeoutSeconds, String aiPrompt,
                         boolean pdfForceAi, String tesseractPath) {
            this.enabled = enabled;
            this.engine = engine;
            this.fallbackTesseract = fallbackTesseract;
            this.aiBaseUrl = aiBaseUrl;
            this.aiApiKey = aiApiKey;
            this.aiModel = aiModel;
            this.aiTimeoutSeconds = aiTimeoutSeconds;
            this.aiPrompt = aiPrompt;
            this.pdfForceAi = pdfForceAi;
            this.tesseractPath = tesseractPath;
        }

        public boolean isEnabled() { return enabled; }
        public String getEngine() { return engine; }
        public boolean isFallbackTesseract() { return fallbackTesseract; }
        public String getAiBaseUrl() { return aiBaseUrl; }
        public String getAiApiKey() { return aiApiKey; }
        public String getAiModel() { return aiModel; }
        public int getAiTimeoutSeconds() { return aiTimeoutSeconds; }
        public String getAiPrompt() { return aiPrompt; }
        public boolean isPdfForceAi() { return pdfForceAi; }
        public String getTesseractPath() { return tesseractPath; }
    }

    private static String readOptionalConfig(ConfigDao dao, ConfigType type, String defaultValue) {
        Config cfg = dao.getById(type);
        if (cfg == null || Strings.isNullOrEmpty(cfg.getValue())) {
            return defaultValue;
        }
        return cfg.getValue().trim();
    }

    private static boolean readOptionalBoolConfig(ConfigDao dao, ConfigType type, boolean defaultValue) {
        Config cfg = dao.getById(type);
        if (cfg == null || Strings.isNullOrEmpty(cfg.getValue())) {
            return defaultValue;
        }
        return Boolean.parseBoolean(cfg.getValue().trim());
    }

    private static int readOptionalIntConfig(ConfigDao dao, ConfigType type, int defaultValue, int min, int max) {
        Config cfg = dao.getById(type);
        if (cfg == null || Strings.isNullOrEmpty(cfg.getValue())) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(cfg.getValue().trim());
            return Math.max(min, Math.min(max, parsed));
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /**
     * Returns OCR configuration, caching it for background processing threads.
     */
    public static OcrConfig getOcrConfig() {
        if (hasActiveEntityManager()) {
            try {
                ConfigDao dao = new ConfigDao();
                OcrConfig loaded = new OcrConfig(
                        readOptionalBoolConfig(dao, ConfigType.OCR_ENABLED, true),
                        readOptionalConfig(dao, ConfigType.OCR_ENGINE, DEFAULT_OCR_ENGINE).toLowerCase(),
                        readOptionalBoolConfig(dao, ConfigType.OCR_FALLBACK_TESSERACT, true),
                        readOptionalConfig(dao, ConfigType.OCR_AI_BASE_URL, DEFAULT_OCR_AI_BASE_URL),
                        readOptionalConfig(dao, ConfigType.OCR_AI_API_KEY, ""),
                        readOptionalConfig(dao, ConfigType.OCR_AI_MODEL, ""),
                        readOptionalIntConfig(dao, ConfigType.OCR_AI_TIMEOUT_SECONDS, DEFAULT_OCR_AI_TIMEOUT_SECONDS, 10, 600),
                        readOptionalConfig(dao, ConfigType.OCR_AI_PROMPT, DEFAULT_OCR_AI_PROMPT),
                        readOptionalBoolConfig(dao, ConfigType.OCR_PDF_FORCE_AI, false),
                        readOptionalConfig(dao, ConfigType.OCR_TESSERACT_PATH, "")
                );
                cachedOcrConfig = loaded;
                return loaded;
            } catch (Exception ignored) {
            }
        }
        OcrConfig cached = cachedOcrConfig;
        if (cached != null) {
            return cached;
        }
        return new OcrConfig(
                true,
                DEFAULT_OCR_ENGINE,
                true,
                DEFAULT_OCR_AI_BASE_URL,
                "",
                "",
                DEFAULT_OCR_AI_TIMEOUT_SECONDS,
                DEFAULT_OCR_AI_PROMPT,
                false,
                ""
        );
    }

    private static volatile Boolean cachedRobotsIndexingEnabled;

    /**
     * Returns whether search engine indexing (public visibility for crawlers) is enabled.
     * Defaults to false (private / disallow search engines).
     */
    public static boolean isRobotsIndexingEnabled() {
        if (hasActiveEntityManager()) {
            try {
                boolean enabled = readOptionalBoolConfig(new ConfigDao(), ConfigType.ROBOTS_INDEXING_ENABLED, false);
                cachedRobotsIndexingEnabled = enabled;
                return enabled;
            } catch (Exception ignored) {
            }
        }
        Boolean cached = cachedRobotsIndexingEnabled;
        if (cached != null) {
            return cached;
        }
        try {
            final boolean[] holder = new boolean[]{ false };
            com.sismics.docs.core.util.TransactionUtil.handle(() ->
                    holder[0] = readOptionalBoolConfig(new ConfigDao(), ConfigType.ROBOTS_INDEXING_ENABLED, false));
            cachedRobotsIndexingEnabled = holder[0];
            return holder[0];
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * Updates the in-memory cache for search engine indexing visibility immediately after a config change.
     */
    public static void setCachedRobotsIndexingEnabled(boolean enabled) {
        cachedRobotsIndexingEnabled = enabled;
    }

    private static final String ONLYOFFICE_ENC_PREFIX = "enc:v1:";
    private static final int ONLYOFFICE_GCM_IV_BYTES = 12;
    private static final int ONLYOFFICE_GCM_TAG_BITS = 128;
    private static final java.security.SecureRandom ONLYOFFICE_RANDOM = new java.security.SecureRandom();
    public static final java.util.List<String> ALL_ONLYOFFICE_EDITABLE_TYPES =
            java.util.List.of("word", "cell", "slide", "pdf");
    private static final String ONLYOFFICE_EDITABLE_NONE = "NONE";

    /**
     * Parses a comma-separated editable types string into a canonical ordered unmodifiable set
     * containing only known OnlyOffice document types ({@code word}, {@code cell}, {@code slide}, {@code pdf}).
     */
    public static java.util.Set<String> parseOnlyOfficeEditableTypes(String raw) {
        if (raw == null) {
            return java.util.Collections.unmodifiableSet(new java.util.LinkedHashSet<>(ALL_ONLYOFFICE_EDITABLE_TYPES));
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || ONLYOFFICE_EDITABLE_NONE.equalsIgnoreCase(trimmed)) {
            return java.util.Collections.emptySet();
        }
        java.util.Set<String> parsed = new java.util.LinkedHashSet<>();
        for (String part : trimmed.split(",")) {
            String token = part.trim().toLowerCase(java.util.Locale.ROOT);
            if (ALL_ONLYOFFICE_EDITABLE_TYPES.contains(token)) {
                parsed.add(token);
            }
        }
        // Preserve canonical ordering
        java.util.Set<String> ordered = new java.util.LinkedHashSet<>();
        for (String canonical : ALL_ONLYOFFICE_EDITABLE_TYPES) {
            if (parsed.contains(canonical)) {
                ordered.add(canonical);
            }
        }
        return java.util.Collections.unmodifiableSet(ordered);
    }

    /**
     * Formats editable types into a canonical storage value ({@code NONE} when empty).
     */
    public static String formatOnlyOfficeEditableTypesForStorage(java.util.Collection<String> types) {
        if (types == null || types.isEmpty()) {
            return ONLYOFFICE_EDITABLE_NONE;
        }
        java.util.List<String> ordered = new java.util.ArrayList<>();
        for (String canonical : ALL_ONLYOFFICE_EDITABLE_TYPES) {
            for (String t : types) {
                if (t != null && canonical.equalsIgnoreCase(t.trim())) {
                    ordered.add(canonical);
                    break;
                }
            }
        }
        return ordered.isEmpty() ? ONLYOFFICE_EDITABLE_NONE : String.join(",", ordered);
    }

    /**
     * Immutable snapshot of OnlyOffice Document Server configuration.
     */
    public static class OnlyOfficeConfig {
        private final boolean enabled;
        private final String publicUrl;
        private final String internalUrl;
        private final String callbackUrl;
        private final String jwtSecret;
        private final boolean trustSelfSigned;
        private final java.util.Set<String> editableTypes;

        public OnlyOfficeConfig(boolean enabled, String publicUrl, String internalUrl,
                                String callbackUrl, String jwtSecret, boolean trustSelfSigned) {
            this(enabled, publicUrl, internalUrl, callbackUrl, jwtSecret, trustSelfSigned,
                    new java.util.LinkedHashSet<>(ALL_ONLYOFFICE_EDITABLE_TYPES));
        }

        public OnlyOfficeConfig(boolean enabled, String publicUrl, String internalUrl,
                                String callbackUrl, String jwtSecret, boolean trustSelfSigned,
                                java.util.Set<String> editableTypes) {
            this.enabled = enabled;
            this.publicUrl = publicUrl != null ? publicUrl : "";
            this.internalUrl = internalUrl != null ? internalUrl : "";
            this.callbackUrl = callbackUrl != null ? callbackUrl : "";
            this.jwtSecret = jwtSecret != null ? jwtSecret : "";
            this.trustSelfSigned = trustSelfSigned;
            this.editableTypes = editableTypes != null
                    ? java.util.Collections.unmodifiableSet(new java.util.LinkedHashSet<>(editableTypes))
                    : java.util.Collections.unmodifiableSet(new java.util.LinkedHashSet<>(ALL_ONLYOFFICE_EDITABLE_TYPES));
        }

        public boolean isEnabled() { return enabled; }
        public String getPublicUrl() { return publicUrl; }
        public String getInternalUrl() { return internalUrl; }
        public String getCallbackUrl() { return callbackUrl; }
        public String getJwtSecret() { return jwtSecret; }
        public boolean isJwtSecretSet() { return !jwtSecret.isEmpty(); }
        public boolean isTrustSelfSigned() { return trustSelfSigned; }
        public java.util.Set<String> getEditableTypes() { return editableTypes; }

        public boolean isEditableTypeAllowed(String documentType) {
            if (documentType == null || documentType.isEmpty()) {
                return false;
            }
            return editableTypes.contains(documentType.trim().toLowerCase(java.util.Locale.ROOT));
        }

        /**
         * Returns the effective server-to-server base URL (internal URL if configured, otherwise public URL).
         */
        public String getEffectiveInternalUrl() {
            return !internalUrl.isEmpty() ? internalUrl : publicUrl;
        }

        /**
         * Returns true when OnlyOffice is enabled and has both public URL and JWT secret configured.
         */
        public boolean isOperational() {
            return enabled && !publicUrl.isEmpty() && !jwtSecret.isEmpty();
        }
    }

    private static byte[] deriveOnlyOfficeKeyBytes() throws Exception {
        String seed = "VBear-OnlyOffice-Secret-Fallback-Seed";
        if (hasActiveEntityManager()) {
            try {
                com.sismics.docs.core.dao.UserDao userDao = new com.sismics.docs.core.dao.UserDao();
                com.sismics.docs.core.model.jpa.User admin = userDao.getById("admin");
                if (admin != null && !Strings.isNullOrEmpty(admin.getPrivateKey())) {
                    seed = "VBear-OnlyOffice:" + admin.getPrivateKey();
                }
            } catch (Exception ignored) {
            }
        }
        java.security.MessageDigest sha = java.security.MessageDigest.getInstance("SHA-256");
        return sha.digest(seed.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Encrypts an OnlyOffice JWT secret using AES-256-GCM before storing in T_CONFIG.
     */
    public static String encryptOnlyOfficeSecret(String plaintext) {
        if (plaintext == null || plaintext.isEmpty()) {
            return "";
        }
        try {
            byte[] keyBytes = deriveOnlyOfficeKeyBytes();
            byte[] iv = new byte[ONLYOFFICE_GCM_IV_BYTES];
            ONLYOFFICE_RANDOM.nextBytes(iv);
            javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE,
                    new javax.crypto.spec.SecretKeySpec(keyBytes, "AES"),
                    new javax.crypto.spec.GCMParameterSpec(ONLYOFFICE_GCM_TAG_BITS, iv));
            byte[] ct = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(ct, 0, combined, iv.length, ct.length);
            return ONLYOFFICE_ENC_PREFIX + java.util.Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to encrypt OnlyOffice JWT secret", e);
        }
    }

    /**
     * Decrypts a stored OnlyOffice JWT secret from T_CONFIG.
     */
    public static String decryptOnlyOfficeSecret(String stored) {
        if (stored == null || stored.isEmpty()) {
            return "";
        }
        if (!stored.startsWith(ONLYOFFICE_ENC_PREFIX)) {
            return stored;
        }
        try {
            byte[] combined = java.util.Base64.getDecoder().decode(stored.substring(ONLYOFFICE_ENC_PREFIX.length()));
            if (combined.length <= ONLYOFFICE_GCM_IV_BYTES) {
                return "";
            }
            byte[] iv = java.util.Arrays.copyOfRange(combined, 0, ONLYOFFICE_GCM_IV_BYTES);
            byte[] ct = java.util.Arrays.copyOfRange(combined, ONLYOFFICE_GCM_IV_BYTES, combined.length);
            byte[] keyBytes = deriveOnlyOfficeKeyBytes();
            javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE,
                    new javax.crypto.spec.SecretKeySpec(keyBytes, "AES"),
                    new javax.crypto.spec.GCMParameterSpec(ONLYOFFICE_GCM_TAG_BITS, iv));
            return new String(cipher.doFinal(ct), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * Normalizes an optional URL by trimming and removing trailing slashes, preserving empty string.
     */
    private static String normalizeOptionalUrl(String url) {
        if (Strings.isNullOrEmpty(url)) {
            return "";
        }
        String trimmed = url.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        int end = trimmed.length();
        while (end > 0 && trimmed.charAt(end - 1) == '/') {
            end--;
        }
        return trimmed.substring(0, end);
    }

    /**
     * Returns OnlyOffice configuration from T_CONFIG (cached for fast reads).
     */
    public static OnlyOfficeConfig getOnlyOfficeConfig() {
        if (hasActiveEntityManager()) {
            try {
                ConfigDao dao = new ConfigDao();
                String storedSecret = readOptionalConfig(dao, ConfigType.ONLYOFFICE_JWT_SECRET, "");
                Config editableCfg = dao.getById(ConfigType.ONLYOFFICE_EDITABLE_TYPES);
                java.util.Set<String> editableTypes = parseOnlyOfficeEditableTypes(
                        editableCfg != null ? editableCfg.getValue() : null);
                OnlyOfficeConfig loaded = new OnlyOfficeConfig(
                        readOptionalBoolConfig(dao, ConfigType.ONLYOFFICE_ENABLED, false),
                        normalizeOptionalUrl(readOptionalConfig(dao, ConfigType.ONLYOFFICE_PUBLIC_URL, "")),
                        normalizeOptionalUrl(readOptionalConfig(dao, ConfigType.ONLYOFFICE_INTERNAL_URL, "")),
                        normalizeOptionalUrl(readOptionalConfig(dao, ConfigType.ONLYOFFICE_CALLBACK_URL, "")),
                        decryptOnlyOfficeSecret(storedSecret),
                        readOptionalBoolConfig(dao, ConfigType.ONLYOFFICE_TRUST_SELF_SIGNED, true),
                        editableTypes
                );
                cachedOnlyOfficeConfig = loaded;
                return loaded;
            } catch (Exception ignored) {
            }
        }
        OnlyOfficeConfig cached = cachedOnlyOfficeConfig;
        if (cached != null) {
            return cached;
        }
        return new OnlyOfficeConfig(false, "", "", "", "", true);
    }

    public static final java.util.List<String> ALL_FILE_DIFF_TYPES =
            java.util.List.of("word", "excel", "text", "pdf");
    private static final String FILE_DIFF_TYPES_NONE = "NONE";

    /**
     * Parses a comma-separated file diff category string into a canonical ordered unmodifiable set
     * containing only known diff categories ({@code word}, {@code excel}, {@code text}, {@code pdf}).
     * {@code null} means unconfigured and defaults to all four categories; empty or {@code NONE} means empty set.
     */
    public static java.util.Set<String> parseFileDiffTypes(String raw) {
        if (raw == null) {
            return java.util.Collections.unmodifiableSet(new java.util.LinkedHashSet<>(ALL_FILE_DIFF_TYPES));
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || FILE_DIFF_TYPES_NONE.equalsIgnoreCase(trimmed)) {
            return java.util.Collections.emptySet();
        }
        java.util.Set<String> parsed = new java.util.LinkedHashSet<>();
        for (String part : trimmed.split(",")) {
            String token = part.trim().toLowerCase(java.util.Locale.ROOT);
            if (ALL_FILE_DIFF_TYPES.contains(token)) {
                parsed.add(token);
            }
        }
        java.util.Set<String> ordered = new java.util.LinkedHashSet<>();
        for (String canonical : ALL_FILE_DIFF_TYPES) {
            if (parsed.contains(canonical)) {
                ordered.add(canonical);
            }
        }
        return java.util.Collections.unmodifiableSet(ordered);
    }

    /**
     * Formats file diff categories into a canonical storage value ({@code NONE} when empty).
     */
    public static String formatFileDiffTypesForStorage(java.util.Collection<String> types) {
        if (types == null || types.isEmpty()) {
            return FILE_DIFF_TYPES_NONE;
        }
        java.util.List<String> ordered = new java.util.ArrayList<>();
        for (String canonical : ALL_FILE_DIFF_TYPES) {
            for (String t : types) {
                if (t != null && canonical.equalsIgnoreCase(t.trim())) {
                    ordered.add(canonical);
                    break;
                }
            }
        }
        return ordered.isEmpty() ? FILE_DIFF_TYPES_NONE : String.join(",", ordered);
    }

    /**
     * Immutable snapshot of File Version Diff configuration.
     */
    public static class FileDiffConfig {
        private final boolean enabled;
        private final java.util.Set<String> types;

        public FileDiffConfig(boolean enabled, java.util.Set<String> types) {
            this.enabled = enabled;
            this.types = types != null
                    ? java.util.Collections.unmodifiableSet(new java.util.LinkedHashSet<>(types))
                    : java.util.Collections.unmodifiableSet(new java.util.LinkedHashSet<>(ALL_FILE_DIFF_TYPES));
        }

        public boolean isEnabled() {
            return enabled;
        }

        public java.util.Set<String> getTypes() {
            return types;
        }

        public boolean isTypeAllowed(String category) {
            if (!enabled || category == null || category.isEmpty()) {
                return false;
            }
            return types.contains(category.trim().toLowerCase(java.util.Locale.ROOT));
        }
    }

    /**
     * Returns File Version Diff configuration from T_CONFIG (default disabled, all 4 categories enabled when turned on).
     */
    public static FileDiffConfig getFileDiffConfig() {
        if (hasActiveEntityManager()) {
            try {
                ConfigDao dao = new ConfigDao();
                boolean enabled = readOptionalBoolConfig(dao, ConfigType.FILE_DIFF_ENABLED, false);
                Config typesCfg = dao.getById(ConfigType.FILE_DIFF_TYPES);
                java.util.Set<String> types = parseFileDiffTypes(typesCfg != null ? typesCfg.getValue() : null);
                FileDiffConfig loaded = new FileDiffConfig(enabled, types);
                cachedFileDiffConfig = loaded;
                return loaded;
            } catch (Exception ignored) {
            }
        }
        FileDiffConfig cached = cachedFileDiffConfig;
        if (cached != null) {
            return cached;
        }
        return new FileDiffConfig(false, new java.util.LinkedHashSet<>(ALL_FILE_DIFF_TYPES));
    }

    /**
     * Returns true if unauthenticated intranet queries to GET /api/route/pending_count are enabled (default false).
     */
    public static boolean isPendingCountIntranetEnabled() {
        if (hasActiveEntityManager()) {
            try {
                ConfigDao dao = new ConfigDao();
                return readOptionalBoolConfig(dao, ConfigType.PENDING_COUNT_INTRANET_ENABLED, false);
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    /**
     * Returns the configured CIDR allowlist for unauthenticated intranet pending_count queries (default empty).
     */
    public static String getPendingCountIntranetCidrs() {
        if (hasActiveEntityManager()) {
            try {
                ConfigDao dao = new ConfigDao();
                Config cfg = dao.getById(ConfigType.PENDING_COUNT_INTRANET_CIDRS);
                if (cfg != null && cfg.getValue() != null) {
                    return cfg.getValue().trim();
                }
            } catch (Exception ignored) {
            }
        }
        return "";
    }

    /**
     * Returns true if intranet pending_count access is enabled and the given TCP remote address matches the CIDR allowlist.
     * Callers MUST pass {@code HttpServletRequest#getRemoteAddr()} and NEVER trust {@code X-Forwarded-For}.
     */
    public static boolean isPendingCountIntranetAllowed(String remoteAddr) {
        if (!isPendingCountIntranetEnabled()) {
            return false;
        }
        String cidrs = getPendingCountIntranetCidrs();
        return !cidrs.isEmpty() && IntranetCidrUtil.matches(remoteAddr, cidrs);
    }
}

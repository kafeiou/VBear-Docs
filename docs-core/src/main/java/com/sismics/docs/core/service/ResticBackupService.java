package com.sismics.docs.core.service;

import com.sismics.docs.core.constant.AuditLogType;
import com.sismics.docs.core.constant.ConfigType;
import com.sismics.docs.core.model.jpa.AuditLog;
import com.sismics.docs.core.util.ConfigUtil;
import com.sismics.docs.core.util.DirectoryUtil;
import com.sismics.util.jpa.EMF;
import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonReader;
import jakarta.json.JsonValue;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityTransaction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileStore;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.Comparator;
import java.util.Date;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Manual full backup & snapshot restore service powered by Restic (DB backup ZIP + storage directory).
 * Configuration (repository path & AES-256-GCM encrypted password) is managed via the admin UI
 * in {@code T_CONFIG}. The repository is NEVER pre-initialized automatically until the admin
 * explicitly sets a password and triggers the first manual backup.
 */
public class ResticBackupService {
    private static final Logger log = LoggerFactory.getLogger(ResticBackupService.class);

    public static final String ENV_REPOSITORY = "RESTIC_REPOSITORY";
    public static final String ENV_PASSWORD = "RESTIC_PASSWORD";
    public static final String ENV_RESTIC_BIN = "RESTIC_BIN";
    public static final String ENV_CACHE_DIR = "RESTIC_CACHE_DIR";
    public static final String DEFAULT_DOCKER_REPOSITORY = "/backup";
    public static final String BACKUP_TAG = "vbear-full";
    public static final String NOTE_B64_TAG_PREFIX = "note-b64:";
    public static final String NOTE_PLAIN_TAG_PREFIX = "note:";
    public static final int MAX_NOTE_LENGTH = BackupService.MAX_BACKUP_NOTE_LENGTH;
    public static final String DB_ARCHIVE_NAME = "vbear-db-backup.zip";
    public static final int MIN_PASSWORD_LENGTH = 8;

    private static final String ENC_PREFIX = "enc:v1:";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final long MIN_EXTRA_DISK_MARGIN_BYTES = 100L * 1024L * 1024L; // 100 MB safety buffer
    public static final int MAX_DELETE_SNAPSHOT_BATCH = 100;
    private static final Pattern SNAPSHOT_ID_PATTERN = Pattern.compile("^[0-9a-fA-F]{6,64}$");
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final int MAX_OUTPUT_CHARS = 2000;
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "vbear-restic-backup");
        t.setDaemon(true);
        return t;
    });

    private static volatile String lastOperation = "NONE"; // NONE | BACKUP | RESTORE | FORGET | PRUNE
    private static volatile String lastStatus = "IDLE";    // IDLE | RUNNING | SUCCESS | FAILED
    private static volatile String lastPhase = "IDLE";
    private static volatile Long lastStartedAt = null;
    private static volatile Long lastFinishedAt = null;
    private static volatile String lastMessage = "";
    private static volatile String lastError = "";
    private static volatile String lastSnapshotId = "";
    private static volatile Long lastDataAddedBytes = null;
    private static volatile Long lastTotalBytes = null;
    private static volatile String lastRequestedBy = "";
    private static volatile String lastNote = "";
    private static volatile String lastPreRestoreStoragePath = "";
    private static volatile Integer lastDeletedCount = null;
    private static volatile Long lastReclaimedBytes = null;
    private static volatile Long lastRepoSizeBeforeBytes = null;
    private static volatile Long lastRepoSizeAfterBytes = null;
    private static volatile boolean pruneRecommended = false;
    private static volatile String cachedRepoSizePath = null;
    private static volatile Long cachedRepoSizeBytes = null;

    /**
     * Encodes an optional user backup note into a pure-ASCII Restic tag ({@code note-b64:<Base64URL-UTF8>})
     * so it is immune to non-UTF-8 OS locales (e.g. {@code LANG=C}), Restic comma splitting,
     * and Windows ProcessBuilder argument quoting.
     */
    public static String encodeNoteTag(String rawNote) {
        String normalized = BackupService.normalizeAndValidateNote(rawNote);
        if (normalized.isEmpty()) {
            return "";
        }
        String encoded = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(normalized.getBytes(StandardCharsets.UTF_8));
        return NOTE_B64_TAG_PREFIX + encoded;
    }

    /**
     * Decodes a Restic snapshot note tag. Supports both {@code note-b64:<Base64URL-UTF8>}
     * (written by VBear) and plain {@code note:<text>} (for manual CLI compatibility).
     * Returns {@code null} if {@code tag} is not a note tag.
     */
    public static String decodeNoteTag(String tag) {
        if (tag == null) {
            return null;
        }
        if (tag.startsWith(NOTE_B64_TAG_PREFIX)) {
            String payload = tag.substring(NOTE_B64_TAG_PREFIX.length());
            if (payload.isEmpty()) {
                return "";
            }
            try {
                byte[] bytes = Base64.getUrlDecoder().decode(payload);
                return new String(bytes, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                log.warn("Could not decode note-b64 tag: {}", e.getMessage());
                return "";
            }
        }
        if (tag.startsWith(NOTE_PLAIN_TAG_PREFIX)) {
            return tag.substring(NOTE_PLAIN_TAG_PREFIX.length()).trim();
        }
        return null;
    }

    public static class InvalidPasswordException extends IllegalArgumentException {
        public InvalidPasswordException(String message) {
            super(message);
        }
    }

    public static class PasswordRequiredException extends IllegalStateException {
        public PasswordRequiredException(String message) {
            super(message);
        }
    }

    public static class RepoNotFoundException extends IllegalStateException {
        public RepoNotFoundException(String message) {
            super(message);
        }
    }

    public static class SnapshotNotFoundException extends IllegalArgumentException {
        public SnapshotNotFoundException(String message) {
            super(message);
        }
    }

    /**
     * Parses, deduplicates, and strictly validates a collection of Restic snapshot IDs (hex 6..64 chars).
     * Supports comma/whitespace-separated tokens within entries as well as multiple distinct entries.
     */
    public static List<String> parseAndValidateSnapshotIds(Collection<String> rawInputs) {
        Set<String> unique = new LinkedHashSet<>();
        if (rawInputs != null) {
            for (String entry : rawInputs) {
                if (entry == null) {
                    continue;
                }
                for (String token : entry.split("[,\\s]+")) {
                    String trimmed = token.trim();
                    if (!trimmed.isEmpty()) {
                        unique.add(trimmed);
                    }
                }
            }
        }
        if (unique.isEmpty()) {
            throw new IllegalArgumentException("At least one snapshot ID is required");
        }
        if (unique.size() > MAX_DELETE_SNAPSHOT_BATCH) {
            throw new IllegalArgumentException(
                    "At most " + MAX_DELETE_SNAPSHOT_BATCH + " snapshots can be deleted in a single batch");
        }
        for (String id : unique) {
            if (!SNAPSHOT_ID_PATTERN.matcher(id).matches()) {
                throw new IllegalArgumentException("Invalid snapshot ID format: " + id);
            }
        }
        return new ArrayList<>(unique);
    }

    public static void invalidateRepoSizeCache() {
        cachedRepoSizePath = null;
        cachedRepoSizeBytes = null;
    }

    private static Long refreshLocalRepoSizeCache(String repo) {
        if (!isLocalFilesystemRepository(repo)) {
            return null;
        }
        Path path = Path.of(repo);
        if (!Files.exists(path)) {
            return null;
        }
        long size = calculateDirectorySize(path);
        cachedRepoSizePath = repo;
        cachedRepoSizeBytes = size;
        return size;
    }

    private static Long getCachedOrComputeLocalRepoSize(String repo, boolean forceRefresh) {
        if (!isLocalFilesystemRepository(repo)) {
            return null;
        }
        if (!forceRefresh && repo.equals(cachedRepoSizePath) && cachedRepoSizeBytes != null) {
            return cachedRepoSizeBytes;
        }
        return refreshLocalRepoSizeCache(repo);
    }

    public static boolean isBusy() {
        return RUNNING.get() || SystemRestoreState.isRestoring() || SystemRestoreState.isBackingUp();
    }

    public static class MigrationDetectionSummary {
        public boolean resticInstalled;
        public String resticVersion = "";
        public String resticSemver = "";
        public String resticBinary = "";
        public String resticSource = "none";
        public String resticBinaryWarning = "";
        public String defaultRepository = "";
        public boolean repoDetected;
    }

    public static class MigrationInspectResult {
        public String repository = "";
        public String defaultRepository = "";
        public int totalSnapshots;
        public int totalSnapshotsAll;
        public String searchQuery = "";
        public int page;
        public int pageSize;
        public List<SnapshotItem> snapshots = new ArrayList<>();
    }

    public static class SnapshotItem {
        public String id;
        public String shortId;
        public String time;
        public String hostname;
        public String note = "";
        public List<String> tags = new ArrayList<>();
        public List<String> paths = new ArrayList<>();
        public Long totalSizeBytes;
    }

    public static class ResticStatus {
        public boolean resticInstalled;
        public String resticVersion = "";
        public String resticSemver = "";
        public String resticBinary = "";
        public String resticSource = "none";
        public String resticBinaryWarning = "";
        public boolean overriddenByEnv;
        public boolean upgradeSupported;
        public boolean dataBinWritable;
        public String dataBinPath = "";
        public boolean upgrading;
        public String repository = "";
        public String configuredRepository = "";
        public String defaultRepository = "";
        public boolean passwordConfigured;
        public boolean enabled;
        public boolean initialized;
        public boolean repoExistsOnDisk;
        public boolean running;
        public boolean restoring;
        public String lastOperation = "NONE";
        public String lastStatus = "IDLE";
        public String lastPhase = "IDLE";
        public Long lastStartedAt;
        public Long lastFinishedAt;
        public String lastMessage = "";
        public String lastError = "";
        public String lastSnapshotId = "";
        public Long lastDataAddedBytes;
        public Long lastTotalBytes;
        public String lastRequestedBy = "";
        public String lastNote = "";
        public String lastPreRestoreStoragePath = "";
        public Long repoSizeBytes;
        public boolean pruneRecommended;
        public Integer lastDeletedCount;
        public Long lastReclaimedBytes;
        public Long lastRepoSizeBeforeBytes;
        public Long lastRepoSizeAfterBytes;
        public int totalSnapshots;
        public int totalSnapshotsAll;
        public String searchQuery = "";
        public int page;
        public int pageSize;
        public List<SnapshotItem> snapshots = new ArrayList<>();
    }

    private static class CmdResult {
        final int exitCode;
        final String output;

        CmdResult(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output;
        }
    }

    private static boolean isWindows() {
        String os = System.getProperty("os.name", "");
        return os.toLowerCase(Locale.ROOT).contains("win");
    }

    public static String getDefaultRepository() {
        if (!isWindows()) {
            if (Files.exists(Path.of("/.dockerenv")) || Files.exists(Path.of(DEFAULT_DOCKER_REPOSITORY))) {
                return DEFAULT_DOCKER_REPOSITORY;
            }
        }
        return DirectoryUtil.getBaseDataDirectory().resolve("backup").toAbsolutePath().toString();
    }

    private static String getConfiguredRepositoryRaw() {
        String val = readConfigViaJdbc(ConfigType.RESTIC_REPOSITORY);
        return val != null ? val.trim() : "";
    }

    private static String getEffectiveRepository() {
        String configured = getConfiguredRepositoryRaw();
        if (!configured.isEmpty()) {
            return configured;
        }
        return getDefaultRepository();
    }

    private static String getConfiguredPasswordPlaintext() {
        String stored = readConfigViaJdbc(ConfigType.RESTIC_PASSWORD);
        if (stored == null || stored.isEmpty()) {
            return "";
        }
        try {
            return decryptSecret(stored);
        } catch (Exception e) {
            log.warn("Could not decrypt stored RESTIC_PASSWORD: {}", e.getMessage());
            return "";
        }
    }

    private static boolean isPasswordConfigured() {
        return !getConfiguredPasswordPlaintext().isEmpty();
    }

    private static String readConfigViaJdbc(ConfigType key) {
        Connection conn = null;
        try {
            conn = EMF.obtainConnection();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT CFG_VALUE_C FROM T_CONFIG WHERE CFG_ID_C = ?")) {
                ps.setString(1, key.name());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return rs.getString(1);
                    }
                }
            }
        } catch (Exception e) {
            log.debug("Failed to read config {} via JDBC: {}", key, e.getMessage());
        } finally {
            if (conn != null) {
                try {
                    EMF.releaseConnection(conn);
                } catch (Exception ignored) {
                }
            }
        }
        return null;
    }

    private static void upsertConfigViaJdbc(ConfigType key, String value) throws IOException {
        Connection conn = null;
        try {
            conn = EMF.obtainConnection();
            conn.setAutoCommit(true);
            if (value == null || value.isEmpty()) {
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM T_CONFIG WHERE CFG_ID_C = ?")) {
                    ps.setString(1, key.name());
                    ps.executeUpdate();
                }
            } else {
                try (PreparedStatement updatePs = conn.prepareStatement(
                        "UPDATE T_CONFIG SET CFG_VALUE_C = ? WHERE CFG_ID_C = ?");
                     PreparedStatement insertPs = conn.prepareStatement(
                             "INSERT INTO T_CONFIG (CFG_ID_C, CFG_VALUE_C) VALUES (?, ?)")) {
                    updatePs.setString(1, value);
                    updatePs.setString(2, key.name());
                    int updated = updatePs.executeUpdate();
                    if (updated == 0) {
                        insertPs.setString(1, key.name());
                        insertPs.setString(2, value);
                        insertPs.executeUpdate();
                    }
                }
            }
            ConfigUtil.resetCache();
        } catch (Exception e) {
            throw new IOException("Failed to persist config " + key + ": " + e.getMessage(), e);
        } finally {
            if (conn != null) {
                try {
                    EMF.releaseConnection(conn);
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static byte[] deriveKeyBytes() throws Exception {
        String seed = "VBear-Restic-Secret-Fallback-Seed";
        Connection conn = null;
        try {
            conn = EMF.obtainConnection();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT USE_PRIVATEKEY_C FROM T_USER WHERE USE_ID_C = 'admin' OR USE_USERNAME_C = 'admin'")) {
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        String pk = rs.getString(1);
                        if (pk != null && !pk.isEmpty()) {
                            seed = "VBear-Restic:" + pk;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) {
                try {
                    EMF.releaseConnection(conn);
                } catch (Exception ignored) {
                }
            }
        }
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        return sha.digest(seed.getBytes(StandardCharsets.UTF_8));
    }

    private static String encryptSecret(String plaintext) {
        if (plaintext == null || plaintext.isEmpty()) {
            return "";
        }
        try {
            byte[] keyBytes = deriveKeyBytes();
            byte[] iv = new byte[IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(keyBytes, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            byte[] ct = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(ct, 0, combined, iv.length, ct.length);
            return ENC_PREFIX + Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to encrypt Restic password", e);
        }
    }

    private static String decryptSecret(String ciphertext) {
        if (ciphertext == null || ciphertext.isEmpty()) {
            return "";
        }
        if (!ciphertext.startsWith(ENC_PREFIX)) {
            return ciphertext;
        }
        try {
            byte[] combined = Base64.getDecoder().decode(ciphertext.substring(ENC_PREFIX.length()));
            if (combined.length <= IV_BYTES) {
                return "";
            }
            byte[] iv = Arrays.copyOfRange(combined, 0, IV_BYTES);
            byte[] ct = Arrays.copyOfRange(combined, IV_BYTES, combined.length);
            byte[] keyBytes = deriveKeyBytes();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keyBytes, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            byte[] pt = cipher.doFinal(ct);
            return new String(pt, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to decrypt Restic password", e);
        }
    }

    private static boolean isLocalFilesystemRepository(String repo) {
        if (repo == null || repo.isEmpty()) {
            return false;
        }
        if (repo.startsWith("\\\\") || repo.startsWith("/") || repo.startsWith("./") || repo.startsWith("../")) {
            return true;
        }
        if (repo.length() >= 2 && Character.isLetter(repo.charAt(0)) && repo.charAt(1) == ':') {
            return true;
        }
        return repo.indexOf(':') < 0;
    }

    private static boolean localRepoConfigExists(String repo) {
        if (!isLocalFilesystemRepository(repo)) {
            return false;
        }
        try {
            return Files.isRegularFile(Path.of(repo).resolve("config"));
        } catch (Exception e) {
            return false;
        }
    }

    private static String resolveResticBinary() {
        ResticBinaryManager.ResolvedBinary resolved = ResticBinaryManager.resolveBestBinary();
        return resolved.installed ? resolved.binaryPath : null;
    }

    private static String redact(String text, String... secrets) {
        if (text == null) {
            return "";
        }
        String result = text;
        if (secrets != null) {
            for (String s : secrets) {
                if (s != null && !s.isEmpty()) {
                    result = result.replace(s, "***");
                }
            }
        }
        if (result.length() > MAX_OUTPUT_CHARS) {
            result = result.substring(0, MAX_OUTPUT_CHARS) + "...";
        }
        return result;
    }

    private static CmdResult runCommand(List<String> command, int timeoutSeconds, String repo, String password) {
        return runCommand(command, timeoutSeconds, repo, password, null);
    }

    private static CmdResult runCommand(List<String> command, int timeoutSeconds, String repo, String password, Path workingDir) {
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectErrorStream(true);
        if (workingDir != null) {
            pb.directory(workingDir.toFile());
        }
        if (repo != null) {
            pb.environment().put(ENV_REPOSITORY, repo);
        }
        if (password != null) {
            pb.environment().put(ENV_PASSWORD, password);
        }
        if (repo != null || password != null) {
            String existingCacheDir = System.getenv(ENV_CACHE_DIR);
            if (existingCacheDir == null || existingCacheDir.trim().isEmpty()) {
                try {
                    Path cacheDir = DirectoryUtil.getBaseDataDirectory().resolve("restic-cache");
                    Files.createDirectories(cacheDir);
                    pb.environment().put(ENV_CACHE_DIR, cacheDir.toAbsolutePath().toString());
                } catch (Exception ignored) {
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        try {
            Process proc = pb.start();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (sb.length() < 65536) {
                        if (sb.length() > 0) {
                            sb.append('\n');
                        }
                        sb.append(line);
                    }
                }
            }
            boolean finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                proc.destroyForcibly();
                return new CmdResult(-1, "Command timed out after " + timeoutSeconds + "s");
            }
            return new CmdResult(proc.exitValue(), sb.toString());
        } catch (IOException e) {
            return new CmdResult(-2, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new CmdResult(-3, "Command interrupted");
        }
    }

    private static boolean isRepoInitialized(String binary, String repo, String password) {
        if (binary == null || repo == null || repo.isEmpty() || password == null || password.isEmpty()) {
            return false;
        }
        CmdResult res = runCommand(List.of(binary, "cat", "config"), 10, repo, password);
        return res.exitCode == 0;
    }

    /**
     * Lock-free in-memory status JSON returned directly by {@code RequestContextFilter}
     * while a restore is executing (and briefly after completion) without touching DB.
     */
    public static String getInMemoryStatusJson() {
        JsonObjectBuilder obj = Json.createObjectBuilder()
                .add("restic_installed", true)
                .add("restic_version", "")
                .add("restic_binary", "")
                .add("repository", "")
                .add("configured_repository", "")
                .add("default_repository", "")
                .add("password_configured", true)
                .add("enabled", true)
                .add("initialized", true)
                .add("repo_exists_on_disk", true)
                .add("running", RUNNING.get())
                .add("restoring", SystemRestoreState.isRestoring())
                .add("last_operation", lastOperation != null ? lastOperation : "NONE")
                .add("last_status", lastStatus != null ? lastStatus : "IDLE")
                .add("last_phase", lastPhase != null ? lastPhase : "IDLE")
                .add("last_message", lastMessage != null ? lastMessage : "")
                .add("last_error", lastError != null ? lastError : "")
                .add("last_snapshot_id", lastSnapshotId != null ? lastSnapshotId : "")
                .add("last_requested_by", lastRequestedBy != null ? lastRequestedBy : "")
                .add("last_note", lastNote != null ? lastNote : "")
                .add("last_pre_restore_storage_path", lastPreRestoreStoragePath != null ? lastPreRestoreStoragePath : "")
                .add("total_snapshots", 0)
                .add("total_snapshots_all", 0)
                .add("search_query", "")
                .add("page", 1)
                .add("page_size", 10)
                .add("snapshots", Json.createArrayBuilder());
        if (lastStartedAt != null) {
            obj.add("last_started_at", lastStartedAt);
        }
        if (lastFinishedAt != null) {
            obj.add("last_finished_at", lastFinishedAt);
        }
        if (lastDataAddedBytes != null) {
            obj.add("last_data_added_bytes", lastDataAddedBytes);
        }
        if (lastTotalBytes != null) {
            obj.add("last_total_bytes", lastTotalBytes);
        }
        return obj.build().toString();
    }

    /**
     * Saves repository path and encrypted password in {@code T_CONFIG}.
     * NEVER calls {@code restic init}. If a repository already exists on disk (or remotely),
     * verifies that the provided password unlocks it before saving.
     */
    public void saveConfig(String repositoryInput, String password, String confirmPassword) throws IOException {
        if (RUNNING.get() || SystemRestoreState.isRestoring() || ResticBinaryManager.isUpgrading()) {
            throw new IllegalStateException("A Restic backup, restore, or upgrade job is currently running");
        }
        String binary = resolveResticBinary();
        if (binary == null) {
            throw new IllegalStateException("Restic executable is not installed or not in PATH");
        }

        String trimmedRepo = repositoryInput != null ? repositoryInput.trim() : "";
        String effectiveRepo = trimmedRepo.isEmpty() ? getDefaultRepository() : trimmedRepo;
        boolean existingLocalRepo = localRepoConfigExists(effectiveRepo);

        if (existingLocalRepo) {
            // Unlocking an existing repository only requires the repository password once
            if (password == null || password.isEmpty()) {
                throw new IllegalArgumentException("Password is required to unlock the existing Restic repository");
            }
            if (confirmPassword != null && !confirmPassword.isEmpty() && !password.equals(confirmPassword)) {
                throw new IllegalArgumentException("Passwords do not match");
            }
        } else {
            if (password == null || password.length() < MIN_PASSWORD_LENGTH) {
                throw new IllegalArgumentException("Password must be at least " + MIN_PASSWORD_LENGTH + " characters");
            }
            if (!password.equals(confirmPassword)) {
                throw new IllegalArgumentException("Passwords do not match");
            }
        }

        // If a repository already exists at the target path, verify password unlocks it (never pre-init!)
        if (existingLocalRepo) {
            CmdResult check = runCommand(List.of(binary, "cat", "config"), 15, effectiveRepo, password);
            if (check.exitCode != 0) {
                throw new InvalidPasswordException("Password does not match the existing Restic repository");
            }
        } else if (!isLocalFilesystemRepository(effectiveRepo)) {
            // Remote repo: probe without initializing; reject only if wrong password
            CmdResult check = runCommand(List.of(binary, "cat", "config"), 15, effectiveRepo, password);
            String lower = check.output != null ? check.output.toLowerCase(Locale.ROOT) : "";
            if (check.exitCode != 0 && (lower.contains("wrong password") || lower.contains("no key found"))) {
                throw new InvalidPasswordException("Password does not match the existing Restic repository");
            }
        }

        String previousRepo = getEffectiveRepository();
        upsertConfigViaJdbc(ConfigType.RESTIC_REPOSITORY, trimmedRepo);
        upsertConfigViaJdbc(ConfigType.RESTIC_PASSWORD, encryptSecret(password));
        if (!effectiveRepo.equals(previousRepo)) {
            invalidateRepoSizeCache();
            pruneRecommended = false;
        }
    }

    /**
     * Rotates the password of an already-initialized Restic repository safely:
     * 1. Verify oldPassword opens the repository.
     * 2. Resolve current key ID via {@code restic key list --json}.
     * 3. Add new key via {@code restic key add --new-password-file <tmp>}.
     * 4. Verify newPassword opens the repository.
     * 5. Persist newly encrypted password in {@code T_CONFIG}.
     * 6. Remove old key via {@code restic key remove <oldKeyId>}.
     */
    public void changeRepositoryPassword(String oldPassword, String newPassword, String confirmNewPassword) throws IOException {
        if (RUNNING.get() || SystemRestoreState.isRestoring() || ResticBinaryManager.isUpgrading()) {
            throw new IllegalStateException("A Restic backup, restore, or upgrade job is currently running");
        }
        String binary = resolveResticBinary();
        if (binary == null) {
            throw new IllegalStateException("Restic executable is not installed or not in PATH");
        }
        if (oldPassword == null || oldPassword.isEmpty()) {
            throw new InvalidPasswordException("Current password is required");
        }
        if (newPassword == null || newPassword.length() < MIN_PASSWORD_LENGTH) {
            throw new IllegalArgumentException("New password must be at least " + MIN_PASSWORD_LENGTH + " characters");
        }
        if (!newPassword.equals(confirmNewPassword)) {
            throw new IllegalArgumentException("New passwords do not match");
        }
        if (oldPassword.equals(newPassword)) {
            throw new IllegalArgumentException("New password must differ from current password");
        }

        String repo = getEffectiveRepository();
        CmdResult verifyOld = runCommand(List.of(binary, "cat", "config"), 15, repo, oldPassword);
        if (verifyOld.exitCode != 0) {
            throw new InvalidPasswordException("Current password does not match the Restic repository");
        }

        // Find current key ID
        String oldKeyId = null;
        CmdResult keyListRes = runCommand(List.of(binary, "key", "list", "--json"), 15, repo, oldPassword);
        if (keyListRes.exitCode == 0 && keyListRes.output != null) {
            try (JsonReader reader = Json.createReader(new StringReader(keyListRes.output.trim()))) {
                JsonValue root = reader.read();
                if (root.getValueType() == JsonValue.ValueType.ARRAY) {
                    for (JsonValue val : root.asJsonArray()) {
                        if (val.getValueType() == JsonValue.ValueType.OBJECT) {
                            JsonObject obj = val.asJsonObject();
                            if (obj.getBoolean("current", false)) {
                                oldKeyId = obj.getString("id", null);
                                break;
                            }
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("Could not parse restic key list JSON: {}", e.getMessage());
            }
        }

        Path newPwdFile = null;
        try {
            newPwdFile = Files.createTempFile("vbear-restic-newkey-", ".tmp");
            if (!isWindows()) {
                try {
                    Files.setPosixFilePermissions(newPwdFile,
                            EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
                } catch (Exception ignored) {
                }
            }
            Files.writeString(newPwdFile, newPassword, StandardCharsets.UTF_8);

            // Step 3: Add new key
            CmdResult addRes = runCommand(
                    List.of(binary, "key", "add", "--new-password-file", newPwdFile.toAbsolutePath().toString()),
                    30, repo, oldPassword);
            if (addRes.exitCode != 0) {
                throw new IOException("Failed to add new Restic key: " + redact(addRes.output, oldPassword, newPassword));
            }

            // Step 4: Verify new password works
            CmdResult verifyNew = runCommand(List.of(binary, "cat", "config"), 15, repo, newPassword);
            if (verifyNew.exitCode != 0) {
                throw new IOException("Newly added Restic password could not unlock repository");
            }

            // Step 5: Persist new encrypted password in T_CONFIG
            upsertConfigViaJdbc(ConfigType.RESTIC_PASSWORD, encryptSecret(newPassword));

            // Step 6: Remove old key using new password
            if (oldKeyId != null && !oldKeyId.isEmpty()) {
                CmdResult rmRes = runCommand(List.of(binary, "key", "remove", oldKeyId), 20, repo, newPassword);
                if (rmRes.exitCode != 0) {
                    log.warn("New password saved, but failed to remove old key {}: {}",
                            oldKeyId, redact(rmRes.output, oldPassword, newPassword));
                }
            }
        } finally {
            if (newPwdFile != null) {
                try {
                    Files.writeString(newPwdFile, "", StandardCharsets.UTF_8);
                    Files.deleteIfExists(newPwdFile);
                } catch (IOException ignored) {
                }
            }
        }
    }

    /**
     * Returns Restic configuration status, last manual run state, and paginated snapshots.
     * Never pre-initializes the repository.
     */
    public ResticStatus getStatus(int page, int pageSize) {
        return getStatus(page, pageSize, null);
    }

    /**
     * Returns Restic configuration status, last manual run state, and optionally searched + paginated snapshots.
     * Never pre-initializes the repository.
     */
    public ResticStatus getStatus(int page, int pageSize, String query) {
        return getStatus(page, pageSize, query, false);
    }

    /**
     * Returns Restic configuration status, last manual run state, cached local repository disk size,
     * and optionally searched + paginated snapshots. Never pre-initializes the repository.
     */
    public ResticStatus getStatus(int page, int pageSize, String query, boolean refreshSize) {
        int safePage = Math.max(1, page);
        int safePageSize = Math.max(1, Math.min(100, pageSize));
        String safeQuery = query != null ? query.trim() : "";

        String configuredRepo = getConfiguredRepositoryRaw();
        String defaultRepo = getDefaultRepository();
        String effectiveRepo = configuredRepo.isEmpty() ? defaultRepo : configuredRepo;
        String password = getConfiguredPasswordPlaintext();

        ResticStatus status = new ResticStatus();
        status.configuredRepository = configuredRepo;
        status.defaultRepository = defaultRepo;
        status.repository = effectiveRepo;
        status.passwordConfigured = !password.isEmpty();
        status.repoExistsOnDisk = localRepoConfigExists(effectiveRepo);
        status.running = RUNNING.get();
        status.restoring = SystemRestoreState.isRestoring();
        status.lastOperation = lastOperation;
        status.lastStatus = lastStatus;
        status.lastPhase = lastPhase;
        status.lastStartedAt = lastStartedAt;
        status.lastFinishedAt = lastFinishedAt;
        status.lastMessage = redact(lastMessage, password);
        status.lastError = redact(lastError, password);
        status.lastSnapshotId = lastSnapshotId;
        status.lastDataAddedBytes = lastDataAddedBytes;
        status.lastTotalBytes = lastTotalBytes;
        status.lastRequestedBy = lastRequestedBy;
        status.lastNote = redact(lastNote, password);
        status.lastPreRestoreStoragePath = lastPreRestoreStoragePath;
        status.pruneRecommended = pruneRecommended;
        status.lastDeletedCount = lastDeletedCount;
        status.lastReclaimedBytes = lastReclaimedBytes;
        status.lastRepoSizeBeforeBytes = lastRepoSizeBeforeBytes;
        status.lastRepoSizeAfterBytes = lastRepoSizeAfterBytes;
        status.searchQuery = safeQuery;
        status.page = safePage;
        status.pageSize = safePageSize;

        ResticBinaryManager.ResolvedBinary resolved = ResticBinaryManager.resolveBestBinary();
        String binary = resolved.installed ? resolved.binaryPath : null;
        status.resticInstalled = resolved.installed;
        status.resticVersion = resolved.rawVersion != null ? resolved.rawVersion : "";
        status.resticSemver = resolved.semver != null ? resolved.semver : "";
        status.resticBinary = binary != null ? binary : "";
        status.resticSource = resolved.source != null ? resolved.source : "none";
        status.resticBinaryWarning = resolved.warning != null ? resolved.warning : "";
        status.overriddenByEnv = resolved.overriddenByEnv;
        status.upgradeSupported = ResticBinaryManager.isUpgradeSupportedOnCurrentPlatform();
        status.dataBinWritable = ResticBinaryManager.isDataBinWritable();
        try {
            status.dataBinPath = ResticBinaryManager.getDataBinExecutablePath().toAbsolutePath().toString();
        } catch (Exception ignored) {
            status.dataBinPath = "";
        }
        status.upgrading = ResticBinaryManager.isUpgrading();
        status.enabled = status.resticInstalled && status.passwordConfigured;

        if (status.running) {
            // Avoid disk walk during active background polling; return cached local size if aligned
            if (isLocalFilesystemRepository(effectiveRepo) && effectiveRepo.equals(cachedRepoSizePath)) {
                status.repoSizeBytes = cachedRepoSizeBytes;
            }
        } else if (status.enabled) {
            status.initialized = isRepoInitialized(binary, effectiveRepo, password);
            if (status.initialized) {
                status.repoSizeBytes = getCachedOrComputeLocalRepoSize(effectiveRepo, refreshSize);
                List<SnapshotItem> allSnapshots = listSnapshots(binary, effectiveRepo, password);
                status.totalSnapshotsAll = allSnapshots.size();
                List<SnapshotItem> filtered;
                if (safeQuery.isEmpty()) {
                    filtered = allSnapshots;
                } else {
                    String needle = safeQuery.toLowerCase(Locale.ROOT);
                    filtered = new ArrayList<>();
                    for (SnapshotItem item : allSnapshots) {
                        if (matchesSnapshotQuery(item, needle)) {
                            filtered.add(item);
                        }
                    }
                }
                status.totalSnapshots = filtered.size();
                int from = (safePage - 1) * safePageSize;
                if (from < filtered.size()) {
                    int to = Math.min(filtered.size(), from + safePageSize);
                    status.snapshots = filtered.subList(from, to);
                }
            }
        }
        return status;
    }

    private static boolean matchesSnapshotQuery(SnapshotItem item, String lowerNeedle) {
        if (item == null || lowerNeedle == null || lowerNeedle.isEmpty()) {
            return true;
        }
        if (item.shortId != null && item.shortId.toLowerCase(Locale.ROOT).contains(lowerNeedle)) {
            return true;
        }
        if (item.id != null && item.id.toLowerCase(Locale.ROOT).contains(lowerNeedle)) {
            return true;
        }
        if (item.note != null && item.note.toLowerCase(Locale.ROOT).contains(lowerNeedle)) {
            return true;
        }
        if (item.time != null && item.time.toLowerCase(Locale.ROOT).contains(lowerNeedle)) {
            return true;
        }
        if (item.hostname != null && item.hostname.toLowerCase(Locale.ROOT).contains(lowerNeedle)) {
            return true;
        }
        if (item.tags != null) {
            for (String tag : item.tags) {
                if (tag != null && tag.toLowerCase(Locale.ROOT).contains(lowerNeedle)) {
                    return true;
                }
            }
        }
        return false;
    }

    private List<SnapshotItem> listSnapshots(String binary, String repo, String password) {
        List<SnapshotItem> items = new ArrayList<>();
        CmdResult res = runCommand(List.of(binary, "snapshots", "--json"), 30, repo, password);
        if (res.exitCode != 0 || res.output == null || res.output.trim().isEmpty()) {
            if (res.exitCode != 0) {
                log.warn("Failed to list restic snapshots (exit={}): {}", res.exitCode, redact(res.output, password));
            }
            return items;
        }
        try (JsonReader reader = Json.createReader(new StringReader(res.output.trim()))) {
            JsonValue root = reader.read();
            if (root.getValueType() != JsonValue.ValueType.ARRAY) {
                return items;
            }
            JsonArray arr = root.asJsonArray();
            for (JsonValue val : arr) {
                if (val.getValueType() != JsonValue.ValueType.OBJECT) {
                    continue;
                }
                JsonObject obj = val.asJsonObject();
                SnapshotItem item = new SnapshotItem();
                item.id = obj.getString("id", "");
                item.shortId = obj.getString("short_id", item.id.length() > 8 ? item.id.substring(0, 8) : item.id);
                item.time = obj.getString("time", "");
                item.hostname = obj.getString("hostname", "");
                if (obj.containsKey("tags") && obj.get("tags").getValueType() == JsonValue.ValueType.ARRAY) {
                    JsonArray tagsArr = obj.getJsonArray("tags");
                    for (int i = 0; i < tagsArr.size(); i++) {
                        String tag = tagsArr.getString(i, "");
                        String decodedNote = decodeNoteTag(tag);
                        if (decodedNote != null) {
                            if (item.note.isEmpty() && !decodedNote.isEmpty()) {
                                item.note = decodedNote;
                            }
                        } else if (!tag.isEmpty()) {
                            item.tags.add(tag);
                        }
                    }
                }
                if (obj.containsKey("paths") && obj.get("paths").getValueType() == JsonValue.ValueType.ARRAY) {
                    JsonArray pathsArr = obj.getJsonArray("paths");
                    for (int i = 0; i < pathsArr.size(); i++) {
                        item.paths.add(pathsArr.getString(i, ""));
                    }
                }
                if (obj.containsKey("summary") && obj.get("summary").getValueType() == JsonValue.ValueType.OBJECT) {
                    JsonObject summary = obj.getJsonObject("summary");
                    if (summary.containsKey("total_bytes_processed")) {
                        item.totalSizeBytes = summary.getJsonNumber("total_bytes_processed").longValue();
                    }
                }
                items.add(item);
            }
        } catch (Exception e) {
            log.warn("Could not parse restic snapshots JSON: {}", e.getMessage());
        }
        items.sort(Comparator.comparing((SnapshotItem s) -> s.time != null ? s.time : "").reversed());
        return items;
    }

    /**
     * Triggers an asynchronous manual full backup (DB ZIP + storage directory).
     * Requires a UI-configured password; initializes the repository only on first actual backup.
     */
    public boolean startFullBackup(String requestedBy) {
        return startFullBackup(requestedBy, null);
    }

    /**
     * Triggers an asynchronous manual full backup (DB ZIP + storage directory) with an optional note.
     * Validates note length before acquiring the lock or entering maintenance mode.
     */
    public boolean startFullBackup(String requestedBy, String note) {
        return startFullBackup(requestedBy, note, null);
    }

    /**
     * Triggers an asynchronous manual full backup (DB ZIP + storage directory) with an optional note,
     * preserving the initiating operator's session token during backup maintenance mode.
     */
    public boolean startFullBackup(String requestedBy, String note, String initiatorAuthToken) {
        String safeNote = BackupService.normalizeAndValidateNote(note);
        if (ResticBinaryManager.isUpgrading()) {
            throw new IllegalStateException("A Restic binary upgrade is currently in progress");
        }
        String binary = resolveResticBinary();
        if (binary == null) {
            throw new IllegalStateException("Restic executable is not installed or not in PATH");
        }
        String password = getConfiguredPasswordPlaintext();
        if (password.isEmpty()) {
            throw new PasswordRequiredException("Please configure the Restic repository password before your first backup");
        }
        if (!RUNNING.compareAndSet(false, true)) {
            return false;
        }
        if (!SystemRestoreState.beginBackup(initiatorAuthToken)) {
            RUNNING.set(false);
            return false;
        }

        String repo = getEffectiveRepository();
        lastOperation = "BACKUP";
        lastStatus = "RUNNING";
        lastPhase = "STARTING";
        lastStartedAt = System.currentTimeMillis();
        lastFinishedAt = null;
        lastMessage = "Starting full Restic backup...";
        lastError = "";
        lastSnapshotId = "";
        lastDataAddedBytes = null;
        lastTotalBytes = null;
        lastPreRestoreStoragePath = "";
        lastDeletedCount = null;
        lastReclaimedBytes = null;
        lastRepoSizeBeforeBytes = null;
        lastRepoSizeAfterBytes = null;
        lastRequestedBy = requestedBy != null ? requestedBy : "";
        lastNote = safeNote;

        EXECUTOR.submit(() -> executeFullBackupJob(binary, repo, password, safeNote));
        return true;
    }

    private void executeFullBackupJob(String binary, String repo, String password, String safeNote) {
        Path stagingDir = null;
        try {
            // Immediately sign out all online non-admin users before taking the snapshot
            SystemRestoreState.clearNonAdminAuthenticationTokens();

            if (isLocalFilesystemRepository(repo)) {
                Files.createDirectories(Path.of(repo));
            }

            // 1. Initialize repository ONLY when first manual backup runs
            if (!isRepoInitialized(binary, repo, password)) {
                lastPhase = "INIT";
                lastMessage = "Initializing Restic repository...";
                CmdResult initRes = runCommand(List.of(binary, "init"), 60, repo, password);
                if (initRes.exitCode != 0) {
                    throw new IOException("restic init failed: " + redact(initRes.output, password));
                }
            }

            // 2. Export dump.sql + config.json + manifest.json into staging ZIP under baseDir
            //    Using relative paths from baseDir keeps snapshots clean, cross-OS portable,
            //    and avoids Windows read-only parent directory metadata (e.g. C:\Users) during restore.
            lastPhase = "EXPORT_DB";
            lastMessage = "Exporting database & configuration archive...";
            Path baseDir = DirectoryUtil.getBaseDataDirectory();
            Files.createDirectories(baseDir);
            stagingDir = baseDir.resolve("restic-staging");
            deleteDirQuietly(stagingDir);
            Files.createDirectories(stagingDir);
            Path dbZip = stagingDir.resolve(DB_ARCHIVE_NAME);
            try (OutputStream fos = Files.newOutputStream(dbZip)) {
                new BackupService().exportBackup(fos, safeNote);
            }

            // 3. Run restic backup using relative paths from baseDir
            //    Explicitly set --group-by host,paths so varying note tags never defeat parent deduplication.
            lastPhase = "BACKUP";
            lastMessage = "Running Restic backup (DB + storage)...";
            Path storageDir = baseDir.resolve("storage");
            List<String> cmd = new ArrayList<>();
            cmd.add(binary);
            cmd.add("backup");
            cmd.add("--group-by");
            cmd.add("host,paths");
            cmd.add("--tag");
            cmd.add(BACKUP_TAG);
            if (safeNote != null && !safeNote.isEmpty()) {
                cmd.add("--tag");
                cmd.add(encodeNoteTag(safeNote));
            }
            cmd.add("--json");
            if (Files.exists(storageDir)) {
                cmd.add("storage");
            }
            cmd.add("restic-staging/" + DB_ARCHIVE_NAME);

            CmdResult backupRes = runCommand(cmd, 3600, repo, password, baseDir);
            if (backupRes.exitCode != 0) {
                throw new IOException("restic backup failed (exit " + backupRes.exitCode + "): " + redact(backupRes.output, password));
            }

            parseBackupSummary(backupRes.output);
            refreshLocalRepoSizeCache(repo);
            lastStatus = "SUCCESS";
            lastPhase = "DONE";
            lastFinishedAt = System.currentTimeMillis();
            lastMessage = (lastSnapshotId != null && !lastSnapshotId.isEmpty())
                    ? "Backup completed. Snapshot: " + lastSnapshotId
                    : "Backup completed.";
            log.info("Restic full backup completed (snapshot={})", lastSnapshotId);
        } catch (Exception e) {
            lastStatus = "FAILED";
            lastPhase = "FAILED";
            lastFinishedAt = System.currentTimeMillis();
            lastError = redact(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName(), password);
            lastMessage = "Backup failed.";
            log.error("Restic full backup failed", e);
        } finally {
            deleteDirQuietly(stagingDir);
            RUNNING.set(false);
            SystemRestoreState.endBackup();
        }
    }

    /**
     * Triggers an asynchronous full system restore from a specific Restic snapshot.
     * Immediately enters {@link SystemRestoreState} maintenance mode, blocking all other
     * users with HTTP 503 and wiping all sessions upon completion.
     * Preserves {@code storage_pre_restore_<timestamp>} on disk after successful restore.
     */
    public boolean startRestore(String snapshotId, String requestedBy, String initiatorAuthToken) {
        if (snapshotId == null || !SNAPSHOT_ID_PATTERN.matcher(snapshotId.trim()).matches()) {
            throw new IllegalArgumentException("Invalid snapshot ID format");
        }
        if (ResticBinaryManager.isUpgrading()) {
            throw new IllegalStateException("A Restic binary upgrade is currently in progress");
        }
        String safeSnapshotId = snapshotId.trim();
        String binary = resolveResticBinary();
        if (binary == null) {
            throw new IllegalStateException("Restic executable is not installed or not in PATH");
        }
        String password = getConfiguredPasswordPlaintext();
        if (password.isEmpty()) {
            throw new PasswordRequiredException("Restic repository password is not configured");
        }
        String configuredRepoRaw = getConfiguredRepositoryRaw();
        String effectiveRepo = configuredRepoRaw.isEmpty() ? getDefaultRepository() : configuredRepoRaw;
        if (!isRepoInitialized(binary, effectiveRepo, password)) {
            throw new IllegalStateException("Restic repository is not initialized or cannot be unlocked");
        }

        if (!RUNNING.compareAndSet(false, true)) {
            return false;
        }
        if (!SystemRestoreState.beginRestore(initiatorAuthToken)) {
            RUNNING.set(false);
            return false;
        }

        lastOperation = "RESTORE";
        lastStatus = "RUNNING";
        lastPhase = "RESTORE_VERIFY";
        lastStartedAt = System.currentTimeMillis();
        lastFinishedAt = null;
        lastMessage = "Verifying snapshot and checking disk space...";
        lastError = "";
        lastSnapshotId = safeSnapshotId.length() > 8 ? safeSnapshotId.substring(0, 8) : safeSnapshotId;
        lastDataAddedBytes = null;
        lastTotalBytes = null;
        lastPreRestoreStoragePath = "";
        lastDeletedCount = null;
        lastReclaimedBytes = null;
        lastRepoSizeBeforeBytes = null;
        lastRepoSizeAfterBytes = null;
        lastRequestedBy = requestedBy != null ? requestedBy : "";
        lastNote = "";

        EXECUTOR.submit(() -> executeRestoreJob(binary, effectiveRepo, configuredRepoRaw, password, safeSnapshotId));
        return true;
    }

    /**
     * Triggers an asynchronous {@code restic forget} job to delete one or more snapshots (without {@code --prune}).
     * Synchronously validates all requested IDs and verifies every ID exists in the repository before scheduling.
     * Does NOT kick online users or enter global DB/storage maintenance mode; holds only the Restic {@code RUNNING} mutex.
     *
     * @return Resolved short snapshot IDs scheduled for deletion, or {@code null} if another Restic job is running.
     */
    public List<String> startDeleteSnapshots(Collection<String> rawSnapshotIds, String requestedBy) {
        List<String> requestedIds = parseAndValidateSnapshotIds(rawSnapshotIds);
        if (ResticBinaryManager.isUpgrading()) {
            throw new IllegalStateException("A Restic binary upgrade is currently in progress");
        }
        String binary = resolveResticBinary();
        if (binary == null) {
            throw new IllegalStateException("Restic executable is not installed or not in PATH");
        }
        String password = getConfiguredPasswordPlaintext();
        if (password.isEmpty()) {
            throw new PasswordRequiredException("Restic repository password is not configured");
        }
        String effectiveRepo = getEffectiveRepository();
        if (!isRepoInitialized(binary, effectiveRepo, password)) {
            throw new IllegalStateException("Restic repository is not initialized or cannot be unlocked");
        }
        if (SystemRestoreState.isRestoring() || SystemRestoreState.isBackingUp()) {
            return null;
        }
        if (!RUNNING.compareAndSet(false, true)) {
            return null;
        }

        Map<String, String> resolvedCanonicalToShort = new LinkedHashMap<>();
        try {
            List<SnapshotItem> existing = listSnapshots(binary, effectiveRepo, password);
            for (String req : requestedIds) {
                String lowerReq = req.toLowerCase(Locale.ROOT);
                List<SnapshotItem> matches = new ArrayList<>();
                for (SnapshotItem item : existing) {
                    String fullId = item.id != null ? item.id.toLowerCase(Locale.ROOT) : "";
                    String shortId = item.shortId != null ? item.shortId.toLowerCase(Locale.ROOT) : "";
                    if (fullId.equals(lowerReq) || shortId.equals(lowerReq)) {
                        matches.clear();
                        matches.add(item);
                        break;
                    }
                    if (!fullId.isEmpty() && fullId.startsWith(lowerReq)) {
                        matches.add(item);
                    }
                }
                if (matches.isEmpty()) {
                    throw new SnapshotNotFoundException("Snapshot not found in repository: " + req);
                }
                if (matches.size() > 1) {
                    throw new IllegalArgumentException("Ambiguous snapshot ID prefix: " + req);
                }
                SnapshotItem matched = matches.get(0);
                String canonical = (matched.id != null && !matched.id.isEmpty()) ? matched.id : req;
                String shortId = (matched.shortId != null && !matched.shortId.isEmpty())
                        ? matched.shortId
                        : (canonical.length() > 8 ? canonical.substring(0, 8) : canonical);
                resolvedCanonicalToShort.put(canonical, shortId);
            }
        } catch (RuntimeException e) {
            RUNNING.set(false);
            throw e;
        }

        List<String> canonicalIds = new ArrayList<>(resolvedCanonicalToShort.keySet());
        List<String> shortIds = new ArrayList<>(resolvedCanonicalToShort.values());

        lastOperation = "FORGET";
        lastStatus = "RUNNING";
        lastPhase = "FORGET";
        lastStartedAt = System.currentTimeMillis();
        lastFinishedAt = null;
        lastMessage = "Deleting " + canonicalIds.size() + " snapshot(s)...";
        lastError = "";
        lastSnapshotId = shortIds.size() == 1 ? shortIds.get(0) : "";
        lastDataAddedBytes = null;
        lastTotalBytes = null;
        lastPreRestoreStoragePath = "";
        lastDeletedCount = canonicalIds.size();
        lastReclaimedBytes = null;
        lastRepoSizeBeforeBytes = null;
        lastRepoSizeAfterBytes = null;
        lastRequestedBy = requestedBy != null ? requestedBy : "";
        lastNote = "";

        EXECUTOR.submit(() -> executeForgetJob(binary, effectiveRepo, password, canonicalIds, shortIds));
        return shortIds;
    }

    private void executeForgetJob(String binary, String repo, String password,
                                  List<String> canonicalIds, List<String> shortIds) {
        try {
            List<String> cmd = new ArrayList<>(2 + canonicalIds.size());
            cmd.add(binary);
            cmd.add("forget");
            cmd.addAll(canonicalIds);
            CmdResult res = runCommand(cmd, 600, repo, password);
            if (res.exitCode != 0) {
                throw new IOException("restic forget failed (exit " + res.exitCode + "): " + redact(res.output, password));
            }
            refreshLocalRepoSizeCache(repo);
            pruneRecommended = true;
            lastStatus = "SUCCESS";
            lastPhase = "FORGET_DONE";
            lastFinishedAt = System.currentTimeMillis();
            lastMessage = "Deleted " + canonicalIds.size() + " snapshot(s). Run Prune to reclaim disk space.";
            log.info("Restic forget completed (count={}, snapshots={})", canonicalIds.size(), shortIds);
        } catch (Exception e) {
            lastStatus = "FAILED";
            lastPhase = "FORGET_FAILED";
            lastFinishedAt = System.currentTimeMillis();
            lastError = redact(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName(), password);
            lastMessage = "Snapshot deletion failed.";
            log.error("Restic forget failed (snapshots={})", shortIds, e);
        } finally {
            RUNNING.set(false);
        }
    }

    /**
     * Triggers an asynchronous {@code restic prune} job to reclaim disk space from forgotten snapshots.
     * Does NOT kick online users or enter global DB/storage maintenance mode; holds only the Restic {@code RUNNING} mutex.
     * Never invokes {@code restic unlock} automatically to protect shared repositories.
     */
    public boolean startPrune(String requestedBy, String actorUserId) {
        if (ResticBinaryManager.isUpgrading()) {
            throw new IllegalStateException("A Restic binary upgrade is currently in progress");
        }
        String binary = resolveResticBinary();
        if (binary == null) {
            throw new IllegalStateException("Restic executable is not installed or not in PATH");
        }
        String password = getConfiguredPasswordPlaintext();
        if (password.isEmpty()) {
            throw new PasswordRequiredException("Restic repository password is not configured");
        }
        String effectiveRepo = getEffectiveRepository();
        if (!isRepoInitialized(binary, effectiveRepo, password)) {
            throw new IllegalStateException("Restic repository is not initialized or cannot be unlocked");
        }
        if (SystemRestoreState.isRestoring() || SystemRestoreState.isBackingUp()) {
            return false;
        }
        if (!RUNNING.compareAndSet(false, true)) {
            return false;
        }

        lastOperation = "PRUNE";
        lastStatus = "RUNNING";
        lastPhase = "PRUNE";
        lastStartedAt = System.currentTimeMillis();
        lastFinishedAt = null;
        lastMessage = "Pruning unused repository data to reclaim disk space...";
        lastError = "";
        lastSnapshotId = "";
        lastDataAddedBytes = null;
        lastTotalBytes = null;
        lastPreRestoreStoragePath = "";
        lastDeletedCount = null;
        lastReclaimedBytes = null;
        lastRepoSizeBeforeBytes = null;
        lastRepoSizeAfterBytes = null;
        lastRequestedBy = requestedBy != null ? requestedBy : "";
        lastNote = "";

        EXECUTOR.submit(() -> executePruneJob(binary, effectiveRepo, password, actorUserId));
        return true;
    }

    private void executePruneJob(String binary, String repo, String password, String actorUserId) {
        try {
            Long beforeBytes = isLocalFilesystemRepository(repo) && Files.exists(Path.of(repo))
                    ? calculateDirectorySize(Path.of(repo))
                    : null;
            lastRepoSizeBeforeBytes = beforeBytes;

            CmdResult res = runCommand(List.of(binary, "prune"), 3600, repo, password);
            if (res.exitCode != 0) {
                throw new IOException("restic prune failed (exit " + res.exitCode + "): " + redact(res.output, password));
            }

            Long afterBytes = refreshLocalRepoSizeCache(repo);
            lastRepoSizeAfterBytes = afterBytes;
            Long reclaimed = (beforeBytes != null && afterBytes != null)
                    ? Math.max(0L, beforeBytes - afterBytes)
                    : null;
            lastReclaimedBytes = reclaimed;
            pruneRecommended = false;
            lastStatus = "SUCCESS";
            lastPhase = "PRUNE_DONE";
            lastFinishedAt = System.currentTimeMillis();
            if (reclaimed != null) {
                lastMessage = "Prune completed. Reclaimed " + reclaimed + " bytes.";
            } else {
                lastMessage = "Prune completed.";
            }
            log.info("Restic prune completed (beforeBytes={}, afterBytes={}, reclaimedBytes={})",
                    beforeBytes, afterBytes, reclaimed);

            if (actorUserId != null && !actorUserId.isEmpty()) {
                String auditMsg = reclaimed != null
                        ? "Restic repository prune completed (reclaimed " + reclaimed + " bytes, "
                                + beforeBytes + " -> " + afterBytes + " bytes)"
                        : "Restic repository prune completed";
                recordBackgroundAuditLog(actorUserId, AuditLogType.UPDATE, auditMsg);
            }
        } catch (Exception e) {
            lastStatus = "FAILED";
            lastPhase = "PRUNE_FAILED";
            lastFinishedAt = System.currentTimeMillis();
            lastError = redact(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName(), password);
            lastMessage = "Repository prune failed.";
            log.error("Restic prune failed", e);
        } finally {
            RUNNING.set(false);
        }
    }

    private static void recordBackgroundAuditLog(String actorUserId, AuditLogType type, String message) {
        if (actorUserId == null || actorUserId.isEmpty() || EMF.get() == null) {
            return;
        }
        EntityManager em = null;
        try {
            em = EMF.get().createEntityManager();
            EntityTransaction tx = em.getTransaction();
            tx.begin();
            AuditLog auditLog = new AuditLog();
            auditLog.setId(UUID.randomUUID().toString());
            auditLog.setUserId(actorUserId);
            auditLog.setEntityId("SYSTEM");
            auditLog.setEntityClass("System");
            auditLog.setType(type);
            auditLog.setMessage(message != null && message.length() > 950 ? message.substring(0, 950) : message);
            auditLog.setCreateDate(new Date());
            em.persist(auditLog);
            tx.commit();
        } catch (Exception e) {
            log.warn("Could not write background audit log: {}", e.getMessage());
            if (em != null && em.getTransaction().isActive()) {
                try {
                    em.getTransaction().rollback();
                } catch (Exception ignored) {
                }
            }
        } finally {
            if (em != null && em.isOpen()) {
                em.close();
            }
        }
    }

    /**
     * Lightweight migration detection summary for uninitialized servers ({@code file_encrypt_locked == false}).
     * Checks whether the default backup directory already contains a Restic repository ({@code config})
     * and whether a usable {@code restic} binary is available.
     */
    public MigrationDetectionSummary getMigrationDetectionSummary() {
        MigrationDetectionSummary summary = new MigrationDetectionSummary();
        ResticBinaryManager.ResolvedBinary resolved = ResticBinaryManager.resolveBestBinary();
        String defaultRepo = getDefaultRepository();
        summary.resticInstalled = resolved.installed;
        summary.resticVersion = resolved.rawVersion != null ? resolved.rawVersion : "";
        summary.resticSemver = resolved.semver != null ? resolved.semver : "";
        summary.resticBinary = resolved.binaryPath != null ? resolved.binaryPath : "";
        summary.resticSource = resolved.source != null ? resolved.source : "none";
        summary.resticBinaryWarning = resolved.warning != null ? resolved.warning : "";
        summary.defaultRepository = defaultRepo;
        summary.repoDetected = localRepoConfigExists(defaultRepo);
        return summary;
    }

    /**
     * Unlocks an existing Restic repository on an uninitialized server without writing to {@code T_CONFIG}
     * and without ever calling {@code restic init}, returning paginated/searchable snapshots.
     */
    public MigrationInspectResult inspectMigrationRepository(
            String repositoryInput, String password, int page, int pageSize, String query) {
        if (RUNNING.get() || SystemRestoreState.isRestoring() || ResticBinaryManager.isUpgrading()) {
            throw new IllegalStateException("A Restic backup, restore, or upgrade job is currently running");
        }
        String binary = resolveResticBinary();
        if (binary == null) {
            throw new IllegalStateException("Restic executable is not installed or not in PATH");
        }
        if (password == null || password.isEmpty()) {
            throw new IllegalArgumentException("Password is required to unlock the Restic repository");
        }

        String defaultRepo = getDefaultRepository();
        String trimmedRepo = repositoryInput != null ? repositoryInput.trim() : "";
        String effectiveRepo = trimmedRepo.isEmpty() ? defaultRepo : trimmedRepo;

        verifyExistingRepositoryUnlockable(binary, effectiveRepo, password);

        int safePage = Math.max(1, page);
        int safePageSize = Math.max(1, Math.min(100, pageSize));
        String safeQuery = query != null ? query.trim() : "";

        List<SnapshotItem> allSnapshots = listSnapshots(binary, effectiveRepo, password);
        List<SnapshotItem> filtered;
        if (safeQuery.isEmpty()) {
            filtered = allSnapshots;
        } else {
            String needle = safeQuery.toLowerCase(Locale.ROOT);
            filtered = new ArrayList<>();
            for (SnapshotItem item : allSnapshots) {
                if (matchesSnapshotQuery(item, needle)) {
                    filtered.add(item);
                }
            }
        }

        MigrationInspectResult result = new MigrationInspectResult();
        result.repository = effectiveRepo;
        result.defaultRepository = defaultRepo;
        result.totalSnapshotsAll = allSnapshots.size();
        result.totalSnapshots = filtered.size();
        result.searchQuery = safeQuery;
        result.page = safePage;
        result.pageSize = safePageSize;
        int from = (safePage - 1) * safePageSize;
        if (from < filtered.size()) {
            int to = Math.min(filtered.size(), from + safePageSize);
            result.snapshots = new ArrayList<>(filtered.subList(from, to));
        }
        return result;
    }

    /**
     * Triggers an asynchronous full system migration restore from an existing Restic repository
     * on an uninitialized server. Callers MUST verify {@code !ConfigUtil.isFileEncryptLocked()} first.
     */
    public boolean startMigrationRestore(
            String repositoryInput, String password, String snapshotId,
            String requestedBy, String initiatorAuthToken) {
        if (snapshotId == null || !SNAPSHOT_ID_PATTERN.matcher(snapshotId.trim()).matches()) {
            throw new IllegalArgumentException("Invalid snapshot ID format");
        }
        if (password == null || password.isEmpty()) {
            throw new IllegalArgumentException("Password is required to unlock the Restic repository");
        }
        if (ResticBinaryManager.isUpgrading()) {
            throw new IllegalStateException("A Restic binary upgrade is currently in progress");
        }
        String binary = resolveResticBinary();
        if (binary == null) {
            throw new IllegalStateException("Restic executable is not installed or not in PATH");
        }

        String safeSnapshotId = snapshotId.trim();
        String configuredRepoRaw = repositoryInput != null ? repositoryInput.trim() : "";
        String effectiveRepo = configuredRepoRaw.isEmpty() ? getDefaultRepository() : configuredRepoRaw;

        verifyExistingRepositoryUnlockable(binary, effectiveRepo, password);

        if (!RUNNING.compareAndSet(false, true)) {
            return false;
        }
        if (!SystemRestoreState.beginRestore(initiatorAuthToken)) {
            RUNNING.set(false);
            return false;
        }

        lastOperation = "RESTORE";
        lastStatus = "RUNNING";
        lastPhase = "RESTORE_VERIFY";
        lastStartedAt = System.currentTimeMillis();
        lastFinishedAt = null;
        lastMessage = "Verifying snapshot and checking disk space...";
        lastError = "";
        lastSnapshotId = safeSnapshotId.length() > 8 ? safeSnapshotId.substring(0, 8) : safeSnapshotId;
        lastDataAddedBytes = null;
        lastTotalBytes = null;
        lastPreRestoreStoragePath = "";
        lastDeletedCount = null;
        lastReclaimedBytes = null;
        lastRepoSizeBeforeBytes = null;
        lastRepoSizeAfterBytes = null;
        lastRequestedBy = requestedBy != null ? requestedBy : "";
        lastNote = "";

        EXECUTOR.submit(() -> executeRestoreJob(binary, effectiveRepo, configuredRepoRaw, password, safeSnapshotId));
        return true;
    }

    private static void verifyExistingRepositoryUnlockable(String binary, String effectiveRepo, String password) {
        if (isLocalFilesystemRepository(effectiveRepo) && !localRepoConfigExists(effectiveRepo)) {
            throw new RepoNotFoundException("No Restic repository (config) found at: " + effectiveRepo);
        }
        CmdResult check = runCommand(List.of(binary, "cat", "config"), 15, effectiveRepo, password);
        if (check.exitCode != 0) {
            String lower = check.output != null ? check.output.toLowerCase(Locale.ROOT) : "";
            if (!isLocalFilesystemRepository(effectiveRepo)
                    && (lower.contains("does not exist") || lower.contains("unable to open config") || lower.contains("no such file"))) {
                throw new RepoNotFoundException("Restic repository not found at: " + effectiveRepo);
            }
            throw new InvalidPasswordException("Password does not match the Restic repository");
        }
    }

    private void executeRestoreJob(String binary, String effectiveRepo, String configuredRepoRaw,
                                   String password, String snapshotId) {
        Path verifyDir = null;
        Path extractDir = null;
        Path preRestoreStorage = null;
        boolean storageSwapped = false;
        boolean succeeded = false;
        try {
            Path baseDir = DirectoryUtil.getBaseDataDirectory();
            Path liveStorage = baseDir.resolve("storage");

            // 1. Verify snapshot contains a valid vbear-db-backup.zip BEFORE touching live data
            lastPhase = "RESTORE_VERIFY";
            lastMessage = "Verifying snapshot archive and disk space...";
            verifyDir = Files.createTempDirectory(baseDir, "vbear-restic-verify-");
            CmdResult verifyRes = runCommand(
                    List.of(binary, "restore", snapshotId, "--target", verifyDir.toAbsolutePath().toString(),
                            "--include", "*" + DB_ARCHIVE_NAME),
                    120, effectiveRepo, password);
            if (verifyRes.exitCode != 0) {
                throw new IOException("Snapshot verification failed: " + redact(verifyRes.output, password));
            }
            Path verifiedDbZip = findFileByName(verifyDir, DB_ARCHIVE_NAME);
            if (verifiedDbZip == null || !zipContainsDumpSql(verifiedDbZip)) {
                throw new IOException("Selected snapshot does not contain a valid " + DB_ARCHIVE_NAME + " (dump.sql)");
            }
            deleteDirQuietly(verifyDir);
            verifyDir = null;

            // Check usable disk space (need room for extracted storage + safety margin)
            long requiredBytes = estimateRequiredRestoreBytes(binary, effectiveRepo, password, snapshotId, liveStorage);
            FileStore store = Files.getFileStore(baseDir);
            long usableBytes = store.getUsableSpace();
            if (usableBytes < requiredBytes) {
                throw new IOException(String.format(
                        "Insufficient free disk space for safe restore (available: %d MB, required: %d MB)",
                        usableBytes / (1024 * 1024), requiredBytes / (1024 * 1024)));
            }

            // 2. Extract full snapshot (storage/ + vbear-db-backup.zip) into temp directory under baseDir
            lastPhase = "RESTORE_EXTRACT";
            lastMessage = "Extracting files and database archive from Restic snapshot...";
            extractDir = Files.createTempDirectory(baseDir, "vbear-restic-restore-");
            CmdResult restoreRes = runCommand(
                    List.of(binary, "restore", snapshotId, "--target", extractDir.toAbsolutePath().toString()),
                    3600, effectiveRepo, password);
            if (restoreRes.exitCode != 0) {
                throw new IOException("restic restore failed (exit " + restoreRes.exitCode + "): " + redact(restoreRes.output, password));
            }

            Path restoredDbZip = findFileByName(extractDir, DB_ARCHIVE_NAME);
            if (restoredDbZip == null) {
                throw new IOException("Restored snapshot is missing " + DB_ARCHIVE_NAME);
            }
            Path restoredStorageDir = findDirectoryByName(extractDir, "storage");

            // 3. Preserve existing storage/ as storage_pre_restore_<timestamp> and swap in restored storage/
            lastPhase = "RESTORE_STORAGE";
            lastMessage = "Swapping physical storage directory (preserving pre-restore copy)...";
            String ts = new SimpleDateFormat("yyyyMMdd_HHmmss").format(new Date());
            preRestoreStorage = baseDir.resolve("storage_pre_restore_" + ts);

            if (Files.exists(liveStorage)) {
                moveDirectoryWithRetry(liveStorage, preRestoreStorage);
                lastPreRestoreStoragePath = preRestoreStorage.toAbsolutePath().toString();
            }
            storageSwapped = true;

            if (restoredStorageDir != null && Files.exists(restoredStorageDir)) {
                try {
                    Files.move(restoredStorageDir, liveStorage);
                } catch (IOException moveEx) {
                    copyDirRecursively(restoredStorageDir, liveStorage);
                }
            } else {
                Files.createDirectories(liveStorage);
            }

            // 4. Restore database & configuration from vbear-db-backup.zip
            lastPhase = "RESTORE_DB";
            lastMessage = "Restoring database and system configuration...";
            try (InputStream fis = Files.newInputStream(restoredDbZip)) {
                new BackupService().restoreBackup(fis);
            }

            // 5. Re-encrypt & preserve current Restic repository + password using the RESTORED admin key
            upsertConfigViaJdbc(ConfigType.RESTIC_REPOSITORY, configuredRepoRaw);
            upsertConfigViaJdbc(ConfigType.RESTIC_PASSWORD, encryptSecret(password));
            SystemRestoreState.clearAllAuthenticationTokens();

            succeeded = true;
            invalidateRepoSizeCache();
            pruneRecommended = false;
            lastStatus = "SUCCESS";
            lastPhase = "RESTORE_DONE";
            lastFinishedAt = System.currentTimeMillis();
            lastMessage = "Snapshot restored successfully.";
            log.info("Restic restore completed (snapshot={}, preRestoreStorage={})",
                    lastSnapshotId, lastPreRestoreStoragePath);
        } catch (Exception e) {
            log.error("Restic restore failed (snapshot={})", snapshotId, e);
            // Rollback storage/ if DB restore failed after storage swap
            if (storageSwapped && preRestoreStorage != null && Files.exists(preRestoreStorage)) {
                try {
                    Path liveStorage = DirectoryUtil.getBaseDataDirectory().resolve("storage");
                    deleteDirQuietly(liveStorage);
                    moveDirectoryWithRetry(preRestoreStorage, liveStorage);
                    lastPreRestoreStoragePath = "";
                    log.info("Rolled back storage directory from {}", preRestoreStorage);
                } catch (Exception rbEx) {
                    log.error("Failed to rollback storage directory from {}", preRestoreStorage, rbEx);
                }
            }
            lastStatus = "FAILED";
            lastPhase = "RESTORE_FAILED";
            lastFinishedAt = System.currentTimeMillis();
            lastError = redact(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName(), password);
            lastMessage = "Snapshot restore failed.";
        } finally {
            deleteDirQuietly(verifyDir);
            deleteDirQuietly(extractDir);
            RUNNING.set(false);
            SystemRestoreState.endRestore(succeeded);
        }
    }

    private static long estimateRequiredRestoreBytes(String binary, String repo, String password,
                                                     String snapshotId, Path liveStorage) {
        long snapshotBytes = 0L;
        CmdResult res = runCommand(List.of(binary, "snapshots", snapshotId, "--json"), 20, repo, password);
        if (res.exitCode == 0 && res.output != null && !res.output.trim().isEmpty()) {
            try (JsonReader reader = Json.createReader(new StringReader(res.output.trim()))) {
                JsonValue root = reader.read();
                if (root.getValueType() == JsonValue.ValueType.ARRAY && !root.asJsonArray().isEmpty()) {
                    JsonObject obj = root.asJsonArray().getJsonObject(0);
                    if (obj.containsKey("summary") && obj.get("summary").getValueType() == JsonValue.ValueType.OBJECT) {
                        JsonObject summary = obj.getJsonObject("summary");
                        if (summary.containsKey("total_bytes_processed")) {
                            snapshotBytes = summary.getJsonNumber("total_bytes_processed").longValue();
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        long currentStorageBytes = calculateDirectorySize(liveStorage);
        long baseEstimate = Math.max(snapshotBytes, currentStorageBytes);
        return baseEstimate + MIN_EXTRA_DISK_MARGIN_BYTES;
    }

    private static long calculateDirectorySize(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return 0L;
        }
        final long[] total = {0L};
        try {
            Files.walkFileTree(dir, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    total[0] += attrs.size();
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (Exception ignored) {
        }
        return total[0];
    }

    private static boolean zipContainsDumpSql(Path zipFile) {
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(zipFile))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if ("dump.sql".equals(entry.getName())) {
                    return true;
                }
                zis.closeEntry();
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private static Path findFileByName(Path root, String fileName) throws IOException {
        final Path[] found = {null};
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (fileName.equals(file.getFileName().toString())) {
                    found[0] = file;
                    return FileVisitResult.TERMINATE;
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return found[0];
    }

    private static Path findDirectoryByName(Path root, String dirName) throws IOException {
        final Path[] found = {null};
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (!dir.equals(root) && dirName.equals(dir.getFileName().toString())) {
                    found[0] = dir;
                    return FileVisitResult.TERMINATE;
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return found[0];
    }

    private static void moveDirectoryWithRetry(Path src, Path dst) throws IOException {
        IOException lastEx = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                Files.move(src, dst);
                return;
            } catch (IOException e) {
                lastEx = e;
                try {
                    Thread.sleep(500L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
        throw lastEx != null ? lastEx : new IOException("Failed to move directory " + src + " -> " + dst);
    }

    private static void copyDirRecursively(Path source, Path target) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(target.resolve(source.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.copy(file, target.resolve(source.relativize(file)), StandardCopyOption.REPLACE_EXISTING);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void deleteDirQuietly(Path path) {
        if (path == null || !Files.exists(path)) {
            return;
        }
        try {
            Files.walkFileTree(path, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                    Files.deleteIfExists(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (Exception ignored) {
        }
    }

    private void parseBackupSummary(String output) {
        if (output == null || output.isEmpty()) {
            return;
        }
        String[] lines = output.split("\\R");
        for (int i = lines.length - 1; i >= 0; i--) {
            String line = lines[i].trim();
            if (!line.startsWith("{")) {
                continue;
            }
            try (JsonReader reader = Json.createReader(new StringReader(line))) {
                JsonObject obj = reader.readObject();
                if ("summary".equals(obj.getString("message_type", ""))) {
                    String sid = obj.getString("snapshot_id", "");
                    lastSnapshotId = sid.length() > 8 ? sid.substring(0, 8) : sid;
                    if (obj.containsKey("data_added")) {
                        lastDataAddedBytes = obj.getJsonNumber("data_added").longValue();
                    }
                    if (obj.containsKey("total_bytes_processed")) {
                        lastTotalBytes = obj.getJsonNumber("total_bytes_processed").longValue();
                    }
                    return;
                }
            } catch (Exception ignored) {
            }
        }
    }
}

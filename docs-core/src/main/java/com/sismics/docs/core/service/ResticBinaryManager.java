package com.sismics.docs.core.service;

import com.sismics.docs.core.util.DirectoryUtil;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Manages Restic binary discovery (preferring explicit {@code RESTIC_BIN}, otherwise automatically
 * selecting the newest executable version across {@code <data>/bin}, Portable {@code bin/},
 * {@code PATH}, and standard OS locations), Linux executable permission / {@code noexec} safeguards,
 * and maintenance-mode verified self-upgrade from official GitHub Releases.
 */
public final class ResticBinaryManager {
    private static final Logger log = LoggerFactory.getLogger(ResticBinaryManager.class);

    public static final String ENV_RESTIC_BIN = "RESTIC_BIN";
    public static final String GITHUB_LATEST_RELEASE_PAGE = "https://github.com/restic/restic/releases/latest";
    public static final String GITHUB_LATEST_API_URL = "https://api.github.com/repos/restic/restic/releases/latest";
    public static final String GITHUB_DOWNLOAD_BASE = "https://github.com/restic/restic/releases/download/";

    private static final String USER_AGENT = "VBear-Docs-ResticManager";
    private static final long MAX_SHA256SUMS_BYTES = 1024L * 1024L;          // 1 MB
    private static final long MAX_ARCHIVE_BYTES = 100L * 1024L * 1024L;      // 100 MB
    private static final long MAX_EXTRACTED_BINARY_BYTES = 150L * 1024L * 1024L; // 150 MB

    private static final Pattern SEMVER_FROM_OUTPUT = Pattern.compile("(?i)\\brestic\\s+v?(\\d+)\\.(\\d+)\\.(\\d+)");
    private static final Pattern TAG_VERSION_PATTERN = Pattern.compile("v?(\\d+\\.\\d+\\.\\d+)$");
    private static final Pattern STRICT_SEMVER = Pattern.compile("^(\\d+)\\.(\\d+)\\.(\\d+)$");
    private static final Pattern SHA256_LINE = Pattern.compile("^([0-9a-fA-F]{64})\\s+\\*?(.+)$");

    private static final Set<PosixFilePermission> POSIX_0755 = EnumSet.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE,
            PosixFilePermission.GROUP_READ,
            PosixFilePermission.GROUP_EXECUTE,
            PosixFilePermission.OTHERS_READ,
            PosixFilePermission.OTHERS_EXECUTE
    );

    private static final AtomicBoolean UPGRADING = new AtomicBoolean(false);

    private ResticBinaryManager() {
    }

    public static boolean isUpgrading() {
        return UPGRADING.get();
    }

    public static boolean isWindows() {
        return isWindowsOs(System.getProperty("os.name", ""));
    }

    static boolean isWindowsOs(String osName) {
        return osName != null && osName.toLowerCase(Locale.ROOT).contains("win");
    }

    public static String defaultBinaryFileName() {
        return isWindows() ? "restic.exe" : "restic";
    }

    public static Path getDataBinDirectory() {
        return DirectoryUtil.getBaseDataDirectory().resolve("bin");
    }

    public static Path getDataBinExecutablePath() {
        return getDataBinDirectory().resolve(defaultBinaryFileName());
    }

    public static class ResolvedBinary {
        public boolean installed;
        public String binaryPath = "";
        public String rawVersion = "";
        public String semver = "";
        public String source = "none"; // env | data_bin | portable_bin | path | system | none
        public String warning = "";
        public boolean overriddenByEnv;
    }

    public static class PlatformAsset {
        public final String assetName;
        public final boolean zipArchive;
        public final String binaryFileName;

        public PlatformAsset(String assetName, boolean zipArchive, String binaryFileName) {
            this.assetName = assetName;
            this.zipArchive = zipArchive;
            this.binaryFileName = binaryFileName;
        }
    }

    public static class UpgradeCheckResult {
        public boolean resticInstalled;
        public String currentVersion = "";
        public String currentSemver = "";
        public String currentBinaryPath = "";
        public String currentSource = "none";
        public boolean overriddenByEnv;
        public String latestVersion = "";
        public boolean upgradeAvailable;
        public boolean upgradeSupported;
        public String platformAsset = "";
        public String dataBinPath = "";
        public boolean dataBinWritable;
        public boolean onlineCheckOk;
        public String error = "";
        public String warning = "";
    }

    public static class UpgradeResult {
        public String previousVersion = "";
        public String newVersion = "";
        public String newRawVersion = "";
        public String installedPath = "";
        public String sha256 = "";
        public boolean sha256Verified;
        public String activeBinaryPath = "";
        public String activeSource = "none";
        public boolean overriddenByEnv;
    }

    private static class CandidateSpec {
        final Path path;
        final String source;
        final int priorityRank;

        CandidateSpec(Path path, String source, int priorityRank) {
            this.path = path;
            this.source = source;
            this.priorityRank = priorityRank;
        }
    }

    private static class ProbeHit {
        final String binaryPath;
        final String rawVersion;
        final String semver;
        final String source;
        final int priorityRank;

        ProbeHit(String binaryPath, String rawVersion, String semver, String source, int priorityRank) {
            this.binaryPath = binaryPath;
            this.rawVersion = rawVersion;
            this.semver = semver;
            this.source = source;
            this.priorityRank = priorityRank;
        }
    }

    private static class ProbeOutcome {
        final int exitCode;
        final String output;

        ProbeOutcome(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output;
        }
    }

    /**
     * Resolves the active Restic executable:
     * 1) If {@code RESTIC_BIN} is configured and executable, always use it.
     * 2) Otherwise probe {@code <data>/bin}, Portable {@code bin/}, {@code PATH}, and OS standard paths,
     *    automatically repairing Linux {@code 0755} permissions when possible, and select the highest
     *    semantic version (breaking ties by {@code data_bin > portable_bin > path > system}).
     */
    public static ResolvedBinary resolveBestBinary() {
        List<Path> portableDirs = new ArrayList<>();
        String jettyBase = System.getProperty("jetty.base");
        if (jettyBase != null && !jettyBase.trim().isEmpty()) {
            portableDirs.add(Path.of(jettyBase.trim()).resolve("bin"));
        }
        portableDirs.add(Path.of("bin"));
        portableDirs.add(Path.of("."));

        Path dataBinDir = null;
        try {
            dataBinDir = getDataBinDirectory();
        } catch (Exception ignored) {
        }
        return resolveBestBinary(System.getenv(ENV_RESTIC_BIN), dataBinDir, portableDirs, true);
    }

    static ResolvedBinary resolveBestBinary(String envBinOverride, Path dataBinDir,
                                            List<Path> portableBinDirs, boolean probeSystemLocations) {
        ResolvedBinary result = new ResolvedBinary();
        List<String> warnings = new ArrayList<>();
        String defaultCmd = defaultBinaryFileName();

        // 1. Explicit RESTIC_BIN environment override always wins when valid
        if (envBinOverride != null && !envBinOverride.trim().isEmpty()) {
            Path envPath = Path.of(envBinOverride.trim());
            if (Files.isRegularFile(envPath)) {
                String permWarn = tryRepairPosixExecutable(envPath);
                ProbeOutcome probe = probeVersion(envPath.toAbsolutePath().toString());
                if (probe.exitCode == 0) {
                    result.installed = true;
                    result.binaryPath = envPath.toAbsolutePath().toString();
                    result.rawVersion = extractFirstLine(probe.output);
                    result.semver = extractSemver(result.rawVersion);
                    result.source = "env";
                    result.overriddenByEnv = true;
                    if (permWarn != null && !permWarn.isEmpty()) {
                        result.warning = permWarn;
                    }
                    return result;
                }
                warnings.add(buildExecutionWarning("RESTIC_BIN (" + envPath.toAbsolutePath() + ")", probe.output, permWarn));
            } else {
                warnings.add("RESTIC_BIN points to a missing file: " + envPath.toAbsolutePath());
            }
        }

        // 2. Collect deduplicated file candidates with tie-break priority ranks
        Map<Path, CandidateSpec> uniqueFiles = new LinkedHashMap<>();
        if (dataBinDir != null) {
            addCandidate(uniqueFiles, dataBinDir.resolve(defaultCmd), "data_bin", 4);
        }
        if (portableBinDirs != null) {
            for (Path dir : portableBinDirs) {
                if (dir != null) {
                    addCandidate(uniqueFiles, dir.resolve(defaultCmd), "portable_bin", 3);
                }
            }
        }
        if (probeSystemLocations) {
            if (isWindows()) {
                addCandidate(uniqueFiles, Path.of("C:\\Program Files\\restic\\restic.exe"), "system", 1);
                String localAppData = System.getenv("LOCALAPPDATA");
                if (localAppData != null && !localAppData.isEmpty()) {
                    addCandidate(uniqueFiles, Path.of(localAppData, "Programs", "restic", "restic.exe"), "system", 1);
                }
            } else {
                addCandidate(uniqueFiles, Path.of("/usr/bin/restic"), "system", 1);
                addCandidate(uniqueFiles, Path.of("/usr/local/bin/restic"), "system", 1);
                addCandidate(uniqueFiles, Path.of("/opt/homebrew/bin/restic"), "system", 1);
            }
        }

        List<ProbeHit> validHits = new ArrayList<>();
        for (CandidateSpec spec : uniqueFiles.values()) {
            if (!Files.isRegularFile(spec.path)) {
                continue;
            }
            String permWarn = tryRepairPosixExecutable(spec.path);
            String absPath = spec.path.toAbsolutePath().normalize().toString();
            ProbeOutcome probe = probeVersion(absPath);
            if (probe.exitCode == 0) {
                String raw = extractFirstLine(probe.output);
                validHits.add(new ProbeHit(absPath, raw, extractSemver(raw), spec.source, spec.priorityRank));
            } else if ("data_bin".equals(spec.source) || "portable_bin".equals(spec.source)) {
                warnings.add(buildExecutionWarning(absPath, probe.output, permWarn));
            }
        }

        // 3. Probe system PATH
        if (probeSystemLocations) {
            ProbeOutcome pathProbe = probeVersion(defaultCmd);
            if (pathProbe.exitCode == 0) {
                String raw = extractFirstLine(pathProbe.output);
                validHits.add(new ProbeHit(defaultCmd, raw, extractSemver(raw), "path", 2));
            }
        }

        // 4. Select highest semantic version; tie-break by source priority rank
        if (!validHits.isEmpty()) {
            validHits.sort(Comparator
                    .comparing((ProbeHit h) -> h.semver, ResticBinaryManager::compareSemver)
                    .thenComparingInt(h -> h.priorityRank)
                    .reversed());
            ProbeHit best = validHits.get(0);
            result.installed = true;
            result.binaryPath = best.binaryPath;
            result.rawVersion = best.rawVersion;
            result.semver = best.semver;
            result.source = best.source;
            result.overriddenByEnv = false;
        }

        if (!warnings.isEmpty()) {
            result.warning = String.join("; ", warnings);
        }
        return result;
    }

    private static void addCandidate(Map<Path, CandidateSpec> map, Path candidate, String source, int rank) {
        if (candidate == null) {
            return;
        }
        try {
            Path norm = candidate.toAbsolutePath().normalize();
            CandidateSpec existing = map.get(norm);
            if (existing == null || rank > existing.priorityRank) {
                map.put(norm, new CandidateSpec(norm, source, rank));
            }
        } catch (Exception ignored) {
        }
    }

    static String tryRepairPosixExecutable(Path path) {
        if (isWindows() || path == null || !Files.isRegularFile(path)) {
            return null;
        }
        if (Files.isExecutable(path)) {
            return null;
        }
        try {
            Files.setPosixFilePermissions(path, POSIX_0755);
            if (Files.isExecutable(path)) {
                log.info("Repaired POSIX executable permission (0755) on {}", path.toAbsolutePath());
                return null;
            }
            return "File is not executable even after chmod 0755: " + path.toAbsolutePath();
        } catch (UnsupportedOperationException e) {
            return null;
        } catch (Exception e) {
            log.warn("Could not set POSIX 0755 permission on {}: {}", path.toAbsolutePath(), e.getMessage());
            return "Unable to set executable permission on " + path.toAbsolutePath() + " (" + e.getMessage() + ")";
        }
    }

    static boolean isPermissionOrNoExecError(String errorOutput) {
        if (errorOutput == null || errorOutput.isEmpty()) {
            return false;
        }
        String lower = errorOutput.toLowerCase(Locale.ROOT);
        return lower.contains("permission denied")
                || lower.contains("error=13")
                || lower.contains("noexec")
                || lower.contains("cannot execute")
                || lower.contains("operation not permitted")
                || lower.contains("access is denied");
    }

    private static String buildExecutionWarning(String label, String output, String permWarn) {
        StringBuilder sb = new StringBuilder();
        sb.append(label).append(" failed to execute");
        if (!isWindows() && isPermissionOrNoExecError(output)) {
            sb.append(" (Linux permission denied or filesystem mounted with noexec)");
        } else if (output != null && !output.trim().isEmpty()) {
            sb.append(" (").append(extractFirstLine(output)).append(")");
        }
        if (permWarn != null && !permWarn.isEmpty()) {
            sb.append(" [").append(permWarn).append("]");
        }
        return sb.toString();
    }

    /**
     * Checks whether the current OS & architecture have an official Restic release asset.
     */
    public static PlatformAsset resolvePlatformAsset(String version) {
        return resolvePlatformAsset(
                System.getProperty("os.name", ""),
                System.getProperty("os.arch", ""),
                version);
    }

    public static PlatformAsset resolvePlatformAsset(String osName, String osArch, String version) {
        if (osName == null || osArch == null || version == null || !STRICT_SEMVER.matcher(version.trim()).matches()) {
            return null;
        }
        String os = osName.toLowerCase(Locale.ROOT);
        String arch = osArch.toLowerCase(Locale.ROOT);
        String ver = version.trim();

        String normalizedArch;
        if ("amd64".equals(arch) || "x86_64".equals(arch) || "x64".equals(arch)) {
            normalizedArch = "amd64";
        } else if ("aarch64".equals(arch) || "arm64".equals(arch)) {
            normalizedArch = "arm64";
        } else if ("x86".equals(arch) || "i386".equals(arch) || "i686".equals(arch)) {
            normalizedArch = "386";
        } else {
            return null;
        }

        if (os.contains("win")) {
            if ("amd64".equals(normalizedArch) || "386".equals(normalizedArch)) {
                return new PlatformAsset("restic_" + ver + "_windows_" + normalizedArch + ".zip", true, "restic.exe");
            }
            return null;
        }
        if (os.contains("linux")) {
            if ("amd64".equals(normalizedArch) || "arm64".equals(normalizedArch) || "386".equals(normalizedArch)) {
                return new PlatformAsset("restic_" + ver + "_linux_" + normalizedArch + ".bz2", false, "restic");
            }
            return null;
        }
        if (os.contains("mac") || os.contains("darwin")) {
            if ("amd64".equals(normalizedArch) || "arm64".equals(normalizedArch)) {
                return new PlatformAsset("restic_" + ver + "_darwin_" + normalizedArch + ".bz2", false, "restic");
            }
            return null;
        }
        return null;
    }

    public static boolean isUpgradeSupportedOnCurrentPlatform() {
        return resolvePlatformAsset("0.18.0") != null;
    }

    public static boolean isDataBinWritable() {
        return isDirectoryWritable(getDataBinDirectory());
    }

    static boolean isDirectoryWritable(Path dir) {
        if (dir == null) {
            return false;
        }
        try {
            if (Files.exists(dir)) {
                return Files.isDirectory(dir) && Files.isWritable(dir);
            }
            Path parent = dir.getParent();
            return parent != null && Files.exists(parent) && Files.isWritable(parent);
        } catch (Exception e) {
            return false;
        }
    }

    public static String extractSemver(String versionOutput) {
        if (versionOutput == null || versionOutput.isEmpty()) {
            return "";
        }
        Matcher m = SEMVER_FROM_OUTPUT.matcher(versionOutput);
        if (m.find()) {
            return m.group(1) + "." + m.group(2) + "." + m.group(3);
        }
        Matcher strict = STRICT_SEMVER.matcher(versionOutput.trim());
        if (strict.matches()) {
            return strict.group(1) + "." + strict.group(2) + "." + strict.group(3);
        }
        return "";
    }

    public static int compareSemver(String a, String b) {
        int[] pa = parseSemverParts(a);
        int[] pb = parseSemverParts(b);
        if (pa == null && pb == null) {
            return 0;
        }
        if (pa == null) {
            return -1;
        }
        if (pb == null) {
            return 1;
        }
        for (int i = 0; i < 3; i++) {
            int cmp = Integer.compare(pa[i], pb[i]);
            if (cmp != 0) {
                return cmp;
            }
        }
        return 0;
    }

    private static int[] parseSemverParts(String v) {
        if (v == null || v.isEmpty()) {
            return null;
        }
        Matcher m = STRICT_SEMVER.matcher(v.trim());
        if (!m.matches()) {
            return null;
        }
        return new int[]{
                Integer.parseInt(m.group(1)),
                Integer.parseInt(m.group(2)),
                Integer.parseInt(m.group(3))
        };
    }

    /**
     * Checks GitHub Releases ({@code restic/restic}) for the latest stable Restic release
     * and compares it against the currently active binary.
     */
    public static UpgradeCheckResult checkLatestRelease() {
        return checkLatestRelease(
                GITHUB_LATEST_RELEASE_PAGE,
                GITHUB_LATEST_API_URL,
                getDataBinDirectory(),
                System.getProperty("os.name", ""),
                System.getProperty("os.arch", ""));
    }

    static UpgradeCheckResult checkLatestRelease(String latestPageUrl, String latestApiUrl,
                                                 Path dataBinDir, String osName, String osArch) {
        ResolvedBinary current = resolveBestBinary();
        UpgradeCheckResult res = new UpgradeCheckResult();
        res.resticInstalled = current.installed;
        res.currentVersion = current.rawVersion;
        res.currentSemver = current.semver;
        res.currentBinaryPath = current.binaryPath;
        res.currentSource = current.source;
        res.overriddenByEnv = current.overriddenByEnv;
        res.warning = current.warning;
        res.dataBinPath = dataBinDir != null ? dataBinDir.resolve(isWindowsOs(osName) ? "restic.exe" : "restic").toAbsolutePath().toString() : "";
        res.dataBinWritable = isDirectoryWritable(dataBinDir);

        PlatformAsset probeAsset = resolvePlatformAsset(osName, osArch, "0.18.0");
        res.upgradeSupported = probeAsset != null;

        try {
            String latest = fetchLatestReleaseVersion(latestPageUrl, latestApiUrl);
            res.latestVersion = latest;
            res.onlineCheckOk = true;
            PlatformAsset exactAsset = resolvePlatformAsset(osName, osArch, latest);
            if (exactAsset != null) {
                res.platformAsset = exactAsset.assetName;
            }
            res.upgradeAvailable = res.upgradeSupported
                    && (!current.installed || compareSemver(latest, current.semver) > 0);
        } catch (Exception e) {
            res.onlineCheckOk = false;
            res.error = "Unable to query latest Restic release online: " + e.getMessage();
            log.warn("Restic online version check failed: {}", e.getMessage());
        }
        return res;
    }

    /**
     * Downloads the latest official Restic release from GitHub Releases, verifies its SHA-256
     * against official {@code SHA256SUMS}, extracts to {@code <data>/bin/} staging file,
     * applies POSIX {@code 0755} and executes {@code version} in-place (verifying against
     * Linux {@code noexec} / architecture mismatch), and atomically installs {@code <data>/bin/restic(.exe)}.
     */
    public static UpgradeResult upgradeToLatest() throws IOException {
        return upgradeToLatest(
                GITHUB_LATEST_RELEASE_PAGE,
                GITHUB_LATEST_API_URL,
                GITHUB_DOWNLOAD_BASE,
                getDataBinDirectory(),
                System.getProperty("os.name", ""),
                System.getProperty("os.arch", ""),
                false);
    }

    static UpgradeResult upgradeToLatest(String latestPageUrl, String latestApiUrl,
                                         String downloadBaseUrl, Path dataBinDir,
                                         String osName, String osArch, boolean skipBusyCheck) throws IOException {
        if (!skipBusyCheck && ResticBackupService.isBusy()) {
            throw new IllegalStateException("A Restic backup or restore job is currently running");
        }
        if (!UPGRADING.compareAndSet(false, true)) {
            throw new IllegalStateException("A Restic binary upgrade is already in progress");
        }

        Path downloadedArchive = null;
        Path stagedBinary = null;
        try {
            ResolvedBinary before = resolveBestBinary();
            String latestVersion = fetchLatestReleaseVersion(latestPageUrl, latestApiUrl);
            if (!STRICT_SEMVER.matcher(latestVersion).matches()) {
                throw new IOException("Invalid Restic release version string: " + latestVersion);
            }

            PlatformAsset asset = resolvePlatformAsset(osName, osArch, latestVersion);
            if (asset == null) {
                throw new IllegalStateException("Automatic Restic upgrade is not supported on platform: " + osName + "/" + osArch);
            }

            if (dataBinDir == null) {
                throw new IOException("Unable to determine <data>/bin directory");
            }
            Files.createDirectories(dataBinDir);
            if (!Files.isWritable(dataBinDir)) {
                throw new IOException("Target directory is not writable: " + dataBinDir.toAbsolutePath());
            }

            String base = downloadBaseUrl.endsWith("/") ? downloadBaseUrl : (downloadBaseUrl + "/");
            String tagPrefix = base + "v" + latestVersion + "/";
            URI shaSumsUri = URI.create(tagPrefix + "SHA256SUMS");
            URI assetUri = URI.create(tagPrefix + asset.assetName);

            // 1. Download and parse official SHA256SUMS
            String shaSumsBody = downloadText(shaSumsUri, MAX_SHA256SUMS_BYTES);
            String expectedSha256 = parseExpectedSha256(shaSumsBody, asset.assetName);
            if (expectedSha256 == null) {
                throw new SecurityException("SHA256SUMS did not contain a valid checksum entry for " + asset.assetName);
            }

            // 2. Download archive and verify SHA-256 digest
            downloadedArchive = Files.createTempFile("vbear-restic-dl-", asset.zipArchive ? ".zip" : ".bz2");
            String actualSha256 = downloadFileAndComputeSha256(assetUri, downloadedArchive, MAX_ARCHIVE_BYTES);
            if (!MessageDigest.isEqual(
                    expectedSha256.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII),
                    actualSha256.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII))) {
                throw new SecurityException(
                        "SHA-256 checksum verification failed for " + asset.assetName
                                + " (expected " + expectedSha256 + ", got " + actualSha256 + ")");
            }

            // 3. Extract binary into staging file INSIDE <data>/bin so we test exact mount/permissions
            boolean win = isWindowsOs(osName);
            String stageSuffix = win ? ".exe" : ".tmp";
            stagedBinary = dataBinDir.resolve(".restic-upgrade-" + UUID.randomUUID() + stageSuffix);
            extractArchiveBinary(downloadedArchive, asset.zipArchive, stagedBinary);

            // 4. On Linux/macOS: enforce POSIX 0755 executable permissions BEFORE probing
            if (!win) {
                try {
                    Files.setPosixFilePermissions(stagedBinary, POSIX_0755);
                } catch (UnsupportedOperationException ignored) {
                } catch (IOException permEx) {
                    throw new IOException("Failed to set executable permission (0755) on "
                            + stagedBinary.toAbsolutePath() + ": " + permEx.getMessage(), permEx);
                }
                if (!Files.isExecutable(stagedBinary)) {
                    throw new IOException("Staged Restic binary is not executable after chmod 0755 ("
                            + stagedBinary.toAbsolutePath()
                            + "). Check filesystem permissions or mount options (noexec).");
                }
            }

            // 5. Preflight execute `<stagedBinary> version` IN PLACE inside <data>/bin
            ProbeOutcome preflight = probeVersion(stagedBinary.toAbsolutePath().toString());
            if (preflight.exitCode != 0) {
                if (!win && isPermissionOrNoExecError(preflight.output)) {
                    throw new IOException("Downloaded Restic binary cannot be executed in "
                            + dataBinDir.toAbsolutePath()
                            + " (Linux permission denied or directory is mounted with noexec). "
                            + "Please remount the data directory without noexec, or install Restic on the host and set RESTIC_BIN. Detail: "
                            + extractFirstLine(preflight.output));
                }
                throw new IOException("Downloaded Restic binary failed version self-check (exit "
                        + preflight.exitCode + "): " + extractFirstLine(preflight.output));
            }
            String stagedRawVersion = extractFirstLine(preflight.output);
            String stagedSemver = extractSemver(stagedRawVersion);
            if (stagedSemver.isEmpty()) {
                throw new IOException("Downloaded file does not appear to be a valid Restic executable: " + stagedRawVersion);
            }

            // 6. Atomically replace <data>/bin/restic(.exe)
            Path targetPath = dataBinDir.resolve(asset.binaryFileName);
            try {
                Files.move(stagedBinary, targetPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(stagedBinary, targetPath, StandardCopyOption.REPLACE_EXISTING);
            }
            stagedBinary = null; // moved successfully

            if (!win) {
                try {
                    Files.setPosixFilePermissions(targetPath, POSIX_0755);
                } catch (Exception ignored) {
                }
            }

            // 7. Final verification after move
            ProbeOutcome finalProbe = probeVersion(targetPath.toAbsolutePath().toString());
            if (finalProbe.exitCode != 0) {
                throw new IOException("Installed Restic binary failed post-move verification: " + extractFirstLine(finalProbe.output));
            }

            ResolvedBinary after = resolveBestBinary();
            UpgradeResult res = new UpgradeResult();
            res.previousVersion = before.semver != null ? before.semver : "";
            res.newVersion = stagedSemver;
            res.newRawVersion = extractFirstLine(finalProbe.output);
            res.installedPath = targetPath.toAbsolutePath().toString();
            res.sha256 = actualSha256;
            res.sha256Verified = true;
            res.activeBinaryPath = after.binaryPath;
            res.activeSource = after.source;
            res.overriddenByEnv = after.overriddenByEnv;

            log.info("Successfully upgraded Restic binary to {} at {} (SHA-256 verified: {})",
                    res.newVersion, res.installedPath, res.sha256);
            return res;
        } finally {
            UPGRADING.set(false);
            if (downloadedArchive != null) {
                try {
                    Files.deleteIfExists(downloadedArchive);
                } catch (IOException ignored) {
                }
            }
            if (stagedBinary != null) {
                try {
                    Files.deleteIfExists(stagedBinary);
                } catch (IOException ignored) {
                }
            }
        }
    }

    static String fetchLatestReleaseVersion(String latestPageUrl, String latestApiUrl) throws IOException {
        // Primary: follow-disabled GET on /releases/latest to read Location header (avoids GitHub REST API rate limit)
        if (latestPageUrl != null && !latestPageUrl.isEmpty()) {
            try {
                HttpClient noRedirectClient = HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(15))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build();
                HttpRequest req = HttpRequest.newBuilder(URI.create(latestPageUrl))
                        .timeout(Duration.ofSeconds(20))
                        .header("User-Agent", USER_AGENT)
                        .GET()
                        .build();
                HttpResponse<Void> resp = noRedirectClient.send(req, HttpResponse.BodyHandlers.discarding());
                int code = resp.statusCode();
                if (code >= 300 && code < 400) {
                    Optional<String> location = resp.headers().firstValue("Location");
                    if (location.isPresent()) {
                        String loc = location.get().trim();
                        int slash = loc.lastIndexOf('/');
                        String tail = slash >= 0 ? loc.substring(slash + 1) : loc;
                        Matcher m = TAG_VERSION_PATTERN.matcher(tail);
                        if (m.find()) {
                            return m.group(1);
                        }
                    }
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while checking latest Restic release", ie);
            } catch (Exception e) {
                log.debug("Redirect-based Restic release check failed ({}), falling back to GitHub API", e.getMessage());
            }
        }

        // Fallback: GitHub REST API JSON
        if (latestApiUrl == null || latestApiUrl.isEmpty()) {
            throw new IOException("Unable to determine latest Restic release version");
        }
        String jsonBody = downloadText(URI.create(latestApiUrl), MAX_SHA256SUMS_BYTES);
        try (JsonReader reader = Json.createReader(new StringReader(jsonBody))) {
            JsonObject obj = reader.readObject();
            String tagName = obj.getString("tag_name", "").trim();
            Matcher m = TAG_VERSION_PATTERN.matcher(tagName);
            if (m.find()) {
                return m.group(1);
            }
            throw new IOException("Unexpected tag_name from GitHub API: " + tagName);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Failed to parse GitHub Releases response: " + e.getMessage(), e);
        }
    }

    static String parseExpectedSha256(String sha256SumsContent, String assetFilename) {
        if (sha256SumsContent == null || assetFilename == null || assetFilename.isEmpty()) {
            return null;
        }
        for (String line : sha256SumsContent.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            Matcher m = SHA256_LINE.matcher(trimmed);
            if (m.matches()) {
                String hash = m.group(1).toLowerCase(Locale.ROOT);
                String name = m.group(2).trim();
                if (name.startsWith("./")) {
                    name = name.substring(2);
                }
                if (assetFilename.equals(name)) {
                    return hash;
                }
            }
        }
        return null;
    }

    static void extractArchiveBinary(Path archivePath, boolean zipArchive, Path targetFile) throws IOException {
        if (zipArchive) {
            boolean extracted = false;
            try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(Files.newInputStream(archivePath)))) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    if (entry.isDirectory()) {
                        zis.closeEntry();
                        continue;
                    }
                    String name = entry.getName().replace('\\', '/');
                    int slash = name.lastIndexOf('/');
                    String baseName = slash >= 0 ? name.substring(slash + 1) : name;
                    if (baseName.toLowerCase(Locale.ROOT).startsWith("restic")
                            && (baseName.toLowerCase(Locale.ROOT).endsWith(".exe") || !baseName.contains("."))) {
                        copyBounded(zis, targetFile, MAX_EXTRACTED_BINARY_BYTES);
                        extracted = true;
                        zis.closeEntry();
                        break;
                    }
                    zis.closeEntry();
                }
            }
            if (!extracted) {
                throw new IOException("ZIP archive did not contain a restic executable");
            }
        } else {
            try (InputStream raw = new BufferedInputStream(Files.newInputStream(archivePath));
                 BZip2CompressorInputStream bz2 = new BZip2CompressorInputStream(raw)) {
                copyBounded(bz2, targetFile, MAX_EXTRACTED_BINARY_BYTES);
            }
        }
        if (!Files.isRegularFile(targetFile) || Files.size(targetFile) == 0L) {
            throw new IOException("Extracted Restic executable is empty");
        }
    }

    private static void copyBounded(InputStream in, Path targetFile, long maxBytes) throws IOException {
        long total = 0L;
        byte[] buf = new byte[65536];
        try (OutputStream out = Files.newOutputStream(targetFile)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                total += n;
                if (total > maxBytes) {
                    throw new IOException("Extracted binary exceeds maximum allowed size (" + maxBytes + " bytes)");
                }
                out.write(buf, 0, n);
            }
        }
    }

    private static String downloadText(URI uri, long maxBytes) throws IOException {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        HttpRequest req = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(30))
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/vnd.github+json, text/plain, */*")
                .GET()
                .build();
        try {
            HttpResponse<InputStream> resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new IOException("HTTP " + resp.statusCode() + " from " + uri);
            }
            try (InputStream in = resp.body()) {
                byte[] buf = new byte[8192];
                java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
                long total = 0L;
                int n;
                while ((n = in.read(buf)) >= 0) {
                    total += n;
                    if (total > maxBytes) {
                        throw new IOException("Response from " + uri + " exceeds limit (" + maxBytes + " bytes)");
                    }
                    baos.write(buf, 0, n);
                }
                return baos.toString(StandardCharsets.UTF_8);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while downloading " + uri, e);
        }
    }

    private static String downloadFileAndComputeSha256(URI uri, Path target, long maxBytes) throws IOException {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(20))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        HttpRequest req = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(180))
                .header("User-Agent", USER_AGENT)
                .GET()
                .build();
        try {
            HttpResponse<InputStream> resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new IOException("HTTP " + resp.statusCode() + " downloading " + uri);
            }
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            try (InputStream body = resp.body();
                 DigestInputStream dis = new DigestInputStream(body, sha256);
                 OutputStream out = Files.newOutputStream(target)) {
                byte[] buf = new byte[65536];
                long total = 0L;
                int n;
                while ((n = dis.read(buf)) >= 0) {
                    total += n;
                    if (total > maxBytes) {
                        throw new IOException("Downloaded archive exceeds limit (" + maxBytes + " bytes)");
                    }
                    out.write(buf, 0, n);
                }
            }
            return HexFormat.of().formatHex(sha256.digest());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while downloading " + uri, e);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Failed to download and hash " + uri + ": " + e.getMessage(), e);
        }
    }

    private static ProbeOutcome probeVersion(String binary) {
        ProcessBuilder pb = new ProcessBuilder(List.of(binary, "version"));
        pb.redirectErrorStream(true);
        StringBuilder sb = new StringBuilder();
        try {
            Process proc = pb.start();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (sb.length() < 4096) {
                        if (sb.length() > 0) {
                            sb.append('\n');
                        }
                        sb.append(line);
                    }
                }
            }
            boolean finished = proc.waitFor(10, TimeUnit.SECONDS);
            if (!finished) {
                proc.destroyForcibly();
                return new ProbeOutcome(-1, "Command timed out");
            }
            return new ProbeOutcome(proc.exitValue(), sb.toString());
        } catch (IOException e) {
            return new ProbeOutcome(-2, e.getMessage() != null ? e.getMessage() : "IOException");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new ProbeOutcome(-3, "Interrupted");
        }
    }

    private static String extractFirstLine(String text) {
        if (text == null) {
            return "";
        }
        String[] parts = text.split("\\R", 2);
        return parts[0].trim();
    }
}

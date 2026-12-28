import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.Console;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.CodeSource;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * VBear-Docs Folder Importer CLI (zero external dependencies, JDK 21+).
 *
 * <p>Imports a local directory tree into VBear-Docs via its existing REST API:
 * <ul>
 *   <li>Auto-detects OS/JVM locale across 16 languages (via {@code i18n/messages_<locale>.properties}),
 *       falling back to built-in English ({@code en}) when unsupported or run standalone.</li>
 *   <li>Requires the logged-in user to belong to {@code tag_editor}, {@code administrators}, or hold {@code ADMIN}.</li>
 *   <li>Maps the target directory and its subdirectories to a hierarchical Tag tree (reusing existing same-parent tags).</li>
 *   <li>Filters files by a default allowlist of extensions (archive/office/PDF/image), configurable via {@code --ext}.</li>
 *   <li>Supports {@code --sanitize-tags} to convert spaces, colons, and special characters in folder names to {@code _}.</li>
 *   <li>Creates a Document (title = filename without extension) + attached File for each allowed file.</li>
 *   <li>Deduplicates filenames: attaches the current directory's tag to the earliest existing document.</li>
 *   <li>Writes a complete UTF-8 import log file and automatically rolls back all changes made in the current run on error.</li>
 * </ul>
 *
 * <p>Run directly without compilation (JDK 11+):
 * <pre>
 * java tools/file-importer/FileImporter.java --url http://localhost:8080 --user editor --dir D:\Import\IT
 * </pre>
 */
public class FileImporter implements AutoCloseable {
    private static final int MAX_TAG_NAME_LENGTH = 36;
    private static final int MAX_DOC_TITLE_LENGTH = 100;
    private static final String DEFAULT_TAG_COLOR = "#3a87ad";
    private static final long[] RETRY_BACKOFF_MS = {2000L, 5000L, 10000L};

    private static final DateTimeFormatter LOG_TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter LOG_FILE_TS_FMT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private static final Set<String> DEFAULT_ALLOWED_EXTENSIONS = Set.of(
            "zip", "rar", "7z",
            "pdf", "doc", "docx", "xls", "xlsx",
            "png", "jpg", "jpeg", "gif", "webp", "heic", "svg", "bmp", "tif", "tiff"
    );

    private static final Set<String> IGNORED_FILE_NAMES = Set.of(
            "thumbs.db", "desktop.ini", ".ds_store"
    );

    public static void main(String[] args) {
        String preUiLang = peekUiLang(args);
        I18n i18n = I18n.load(preUiLang);
        try {
            Config cfg = parseArgs(args, i18n);
            if (cfg.showHelp) {
                printUsage(i18n);
                return;
            }
            try (FileImporter importer = new FileImporter(cfg, i18n)) {
                importer.run();
            }
        } catch (UsageException e) {
            System.err.println(i18n.tr("err.arg_prefix", e.getMessage()));
            System.err.println();
            printUsage(i18n);
            System.exit(2);
        } catch (PreflightAbortException e) {
            System.exit(1);
        } catch (Exception e) {
            System.err.println(i18n.tr("err.exec_prefix", e.getMessage()));
            System.exit(1);
        }
    }

    private static String peekUiLang(String[] args) {
        for (int i = 0; i < args.length - 1; i++) {
            if ("--ui-lang".equals(args[i])) {
                return args[i + 1];
            }
        }
        return null;
    }

    private final Config cfg;
    private final I18n i18n;
    private final HttpClient http;
    private final String apiBase;
    private final Path logFilePath;
    private final BufferedWriter logWriter;

    // Runtime state
    private final Map<String, TagInfo> tagById = new LinkedHashMap<>();
    private final Map<String, String> firstDocByFileName = new LinkedHashMap<>();
    private final Set<String> preExistingOrphanFileIds = new LinkedHashSet<>();
    private final RollbackJournal journal = new RollbackJournal();

    // Stats
    private int tagsCreated = 0;
    private int tagsReused = 0;
    private int tagsSanitized = 0;
    private int docsCreated = 0;
    private int dupTagsAdded = 0;
    private int dupSkippedReadOnly = 0;
    private int dupAlreadyTagged = 0;
    private int filesSkippedExt = 0;
    private int filesSkippedEmpty = 0;
    private int itemsSkippedHidden = 0;
    private int itemsSkippedSymlink = 0;

    private FileImporter(Config cfg, I18n i18n) throws IOException {
        this.cfg = cfg;
        this.i18n = i18n;
        CookieManager cookieManager = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        this.http = HttpClient.newBuilder()
                .cookieHandler(cookieManager)
                .connectTimeout(Duration.ofSeconds(30))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        if (cfg.url != null && !cfg.url.isBlank()) {
            String base = cfg.url.endsWith("/") ? cfg.url.substring(0, cfg.url.length() - 1) : cfg.url;
            this.apiBase = base.endsWith("/api") ? base : base + "/api";
        } else {
            this.apiBase = "";
        }

        this.logFilePath = (cfg.logPath != null)
                ? cfg.logPath.toAbsolutePath().normalize()
                : Paths.get("import-" + LocalDateTime.now().format(LOG_FILE_TS_FMT) + ".log").toAbsolutePath().normalize();
        if (this.logFilePath.getParent() != null) {
            Files.createDirectories(this.logFilePath.getParent());
        }
        this.logWriter = Files.newBufferedWriter(this.logFilePath, StandardCharsets.UTF_8);
    }

    @Override
    public void close() throws IOException {
        if (logWriter != null) {
            logWriter.flush();
            logWriter.close();
        }
    }

    private void logInfo(String message) {
        System.out.println(message);
        writeLogLine("INFO", message);
    }

    private void logWarn(String message) {
        System.out.println(message);
        writeLogLine("WARN", message);
    }

    private void logError(String message) {
        System.err.println(message);
        writeLogLine("ERROR", message);
    }

    private void writeLogLine(String level, String message) {
        try {
            String ts = LocalDateTime.now().format(LOG_TS_FMT);
            for (String line : message.split("\r?\n", -1)) {
                logWriter.write("[" + ts + "] [" + level + "] " + line);
                logWriter.newLine();
            }
            logWriter.flush();
        } catch (IOException ignored) {
            // Avoid masking primary import errors
        }
    }

    private void run() throws Exception {
        Path rootDir = cfg.dir.toAbsolutePath().normalize();
        logInfo("=================================================================");
        logInfo(i18n.tr("banner.title"));
        logInfo(i18n.tr("banner.ui_lang", i18n.localeCode));
        logInfo(i18n.tr("banner.log_file", logFilePath));
        logInfo(i18n.tr("banner.source_dir", rootDir));
        logInfo(i18n.tr("banner.mode", i18n.tr(cfg.dryRun ? "banner.mode.dry_run" : "banner.mode.import")));
        logInfo(i18n.tr("banner.sanitize", i18n.tr(cfg.sanitizeTags ? "banner.sanitize.on" : "banner.sanitize.off")));
        logInfo(i18n.tr("banner.extensions", cfg.allowAllExtensions
                ? i18n.tr("banner.extensions.all")
                : String.join(", ", cfg.allowedExtensions)));
        if (cfg.delayMs > 0) {
            logInfo(i18n.tr("banner.delay_ms", cfg.delayMs));
        }
        logInfo("=================================================================");

        if (!Files.exists(rootDir) || !Files.isDirectory(rootDir)) {
            String msg = i18n.tr("err.dir_not_found", rootDir);
            logError(msg);
            throw new IllegalArgumentException(msg);
        }

        // 1. Pre-flight scan & validation (zero server mutations)
        logInfo("");
        logInfo(i18n.tr("step.1"));
        List<String> validationErrors = new ArrayList<>();
        DirNode rootNode = scanAndValidateTree(rootDir, validationErrors);
        if (!validationErrors.isEmpty()) {
            logError(i18n.tr("preflight.failed", validationErrors.size()));
            for (String err : validationErrors) {
                logError("  - " + err);
            }
            logError("-----------------------------------------------------------------");
            logError(i18n.tr("summary.conclusion_not_importable", validationErrors.size()));
            logInfo(i18n.tr("preflight.log_saved", logFilePath));
            throw new PreflightAbortException();
        }
        int totalDirs = countDirs(rootNode);
        int totalFiles = countFiles(rootNode);
        logInfo(i18n.tr("preflight.passed", totalDirs, totalFiles, filesSkippedExt, itemsSkippedHidden, itemsSkippedSymlink));

        if (cfg.dryRun && (cfg.url == null || cfg.url.isBlank() || cfg.username == null || cfg.username.isBlank())) {
            logInfo("");
            logInfo(i18n.tr("dryrun.header_offline"));
            printDryRunTree(rootNode, 0, "");
            printSummary(true, totalDirs, totalFiles);
            return;
        }

        // 2. Login & check tag_editor / admin permission
        logInfo("");
        logInfo(i18n.tr("step.2"));
        String password = resolvePassword();
        login(cfg.username, password, cfg.totp);
        verifyPermission();
        resolveDocumentLanguage();
        if (!cfg.dryRun) {
            snapshotExistingOrphanFiles();
        }

        // 3. Load existing tags & resolve optional --parent-tag
        logInfo("");
        logInfo(i18n.tr("step.3"));
        loadExistingTags();
        String baseParentTagId = null;
        if (cfg.parentTag != null && !cfg.parentTag.isBlank()) {
            baseParentTagId = resolveParentTagId(cfg.parentTag);
            TagInfo parentInfo = tagById.get(baseParentTagId);
            logInfo(i18n.tr("tag.parent_selected", parentInfo.name, parentInfo.id));
        }

        if (cfg.dryRun) {
            logInfo("");
            logInfo(i18n.tr("dryrun.header_online"));
            printDryRunWithServerState(rootNode, baseParentTagId, 0, "");
            printSummary(true, totalDirs, totalFiles);
            return;
        }

        // 4. Execute import with full rollback on error
        logInfo("");
        logInfo(i18n.tr("step.4"));
        try {
            importDirNode(rootNode, baseParentTagId, "");
        } catch (Exception e) {
            logError("");
            logError(i18n.tr("import.aborted", e.getMessage()));
            logError(i18n.tr("import.rolling_back"));
            performRollback();
            logError("-----------------------------------------------------------------");
            logError(i18n.tr("summary.conclusion_failed"));
            logInfo(i18n.tr("preflight.log_saved", logFilePath));
            throw e;
        }

        printSummary(false, totalDirs, totalFiles);
    }

    private void printSummary(boolean dryRun, int totalDirs, int totalFiles) {
        logInfo("");
        logInfo(i18n.tr(dryRun ? "summary.title_dryrun" : "summary.title_import"));
        if (!dryRun) {
            logInfo(i18n.tr("summary.tags_created", tagsCreated));
            logInfo(i18n.tr("summary.tags_reused", tagsReused));
            logInfo(i18n.tr("summary.docs_created", docsCreated));
            logInfo(i18n.tr("summary.dup_tags_added", dupTagsAdded));
            logInfo(i18n.tr("summary.dup_already_tagged", dupAlreadyTagged));
            if (dupSkippedReadOnly > 0) {
                logInfo(i18n.tr("summary.dup_skipped_ro", dupSkippedReadOnly));
            }
        }
        logInfo(i18n.tr("summary.tags_sanitized", tagsSanitized));
        logInfo(i18n.tr("summary.files_skipped_ext", filesSkippedExt));
        if (filesSkippedEmpty > 0) {
            logInfo(i18n.tr("summary.files_skipped_empty", filesSkippedEmpty));
        }
        logInfo(i18n.tr("summary.items_skipped_hid", itemsSkippedHidden));
        if (itemsSkippedSymlink > 0) {
            logInfo(i18n.tr("summary.items_skipped_sym", itemsSkippedSymlink));
        }
        logInfo(i18n.tr("summary.log_path", logFilePath));
        logInfo("-----------------------------------------------------------------");
        int totalSkipped = filesSkippedExt + filesSkippedEmpty + itemsSkippedHidden + itemsSkippedSymlink;
        if (dryRun) {
            if (totalFiles > 0) {
                logInfo(i18n.tr("summary.conclusion_importable", totalDirs, totalFiles, totalSkipped));
            } else {
                logInfo(i18n.tr("summary.conclusion_importable_tags_only", totalDirs, totalSkipped));
            }
        } else {
            logInfo(i18n.tr("summary.conclusion_success", tagsCreated, docsCreated, dupTagsAdded));
        }
    }

    // -------------------------------------------------------------------------
    // Pre-flight Directory Scan & Validation
    // -------------------------------------------------------------------------

    private DirNode scanAndValidateTree(Path dir, List<String> errors) throws IOException {
        Path fileNamePath = dir.getFileName();
        String rawFolderName = fileNamePath != null ? fileNamePath.toString() : "";
        String tagName = resolveAndValidateTagName(dir, rawFolderName, errors);

        DirNode node = new DirNode(dir, rawFolderName, tagName);
        if (!rawFolderName.equals(tagName)) {
            tagsSanitized++;
            logInfo(i18n.tr("scan.tag_renamed", rawFolderName, tagName, dir));
        }

        List<Path> children;
        try (Stream<Path> s = Files.list(dir)) {
            children = s.sorted(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)))
                    .toList();
        }

        for (Path child : children) {
            String name = child.getFileName().toString();
            if (!cfg.includeHidden && shouldIgnore(child, name)) {
                itemsSkippedHidden++;
                logInfo(i18n.tr("scan.skip_hidden", child));
                continue;
            }
            if (Files.isSymbolicLink(child)) {
                itemsSkippedSymlink++;
                logInfo(i18n.tr("scan.skip_symlink", child));
                continue;
            }
            if (Files.isDirectory(child)) {
                node.subDirs.add(scanAndValidateTree(child, errors));
            } else if (Files.isRegularFile(child)) {
                if (!isAllowedExtension(name)) {
                    filesSkippedExt++;
                    String ext = extractExtension(name);
                    logInfo(i18n.tr("scan.skip_ext", ext.isEmpty() ? i18n.tr("scan.no_ext") : ext, child));
                    continue;
                }
                if (!Files.isReadable(child)) {
                    errors.add(i18n.tr("preflight.err_unreadable", child));
                    continue;
                }
                if (Files.size(child) == 0L) {
                    filesSkippedEmpty++;
                    logInfo(i18n.tr("scan.skip_empty", child));
                    continue;
                }
                String docTitle = stripExtension(name);
                if (docTitle.isBlank()) {
                    errors.add(i18n.tr("preflight.err_empty_title", child));
                } else if (docTitle.length() > MAX_DOC_TITLE_LENGTH) {
                    errors.add(i18n.tr("preflight.err_title_too_long", MAX_DOC_TITLE_LENGTH, docTitle.length(), child));
                }
                node.files.add(child);
            }
        }
        return node;
    }

    private String resolveAndValidateTagName(Path dir, String rawName, List<String> errors) {
        if (rawName == null || rawName.isBlank()) {
            errors.add(i18n.tr("preflight.err_empty_dir_name", dir));
            return "";
        }
        String candidate = rawName;
        if (cfg.sanitizeTags) {
            candidate = sanitizeTagName(rawName);
            if (candidate.isBlank()) {
                errors.add(i18n.tr("preflight.err_sanitized_empty", dir));
                return "";
            }
            return candidate;
        }

        List<String> reasons = new ArrayList<>();
        if (rawName.contains(" ")) {
            reasons.add(i18n.tr("preflight.reason_space"));
        }
        if (rawName.contains(":")) {
            reasons.add(i18n.tr("preflight.reason_colon"));
        }
        if (rawName.length() > MAX_TAG_NAME_LENGTH) {
            reasons.add(i18n.tr("preflight.reason_too_long", MAX_TAG_NAME_LENGTH, rawName.length()));
        }
        if (!reasons.isEmpty()) {
            errors.add(i18n.tr("preflight.err_tag_invalid", String.join(", ", reasons), dir));
        }
        return candidate;
    }

    private static String sanitizeTagName(String raw) {
        String s = raw.replaceAll("[\\s\\u3000:：/\\\\*?\"<>|,;@#%^&+=~`!]+", "_");
        s = s.replaceAll("_+", "_");
        s = s.replaceAll("^_+|_+$", "");
        if (s.length() > MAX_TAG_NAME_LENGTH) {
            s = s.substring(0, MAX_TAG_NAME_LENGTH).replaceAll("_+$", "");
        }
        return s;
    }

    private boolean isAllowedExtension(String fileName) {
        if (cfg.allowAllExtensions) {
            return true;
        }
        String ext = extractExtension(fileName);
        return !ext.isEmpty() && cfg.allowedExtensions.contains(ext);
    }

    private static String extractExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot <= 0 || dot == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private boolean shouldIgnore(Path path, String name) {
        if (name.startsWith(".") || name.startsWith("~$")) {
            return true;
        }
        if (IGNORED_FILE_NAMES.contains(name.toLowerCase(Locale.ROOT))) {
            return true;
        }
        try {
            return Files.isHidden(path);
        } catch (IOException ignored) {
            return false;
        }
    }

    private static String stripExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot > 0) {
            return fileName.substring(0, dot).trim();
        }
        return fileName.trim();
    }

    private static int countDirs(DirNode node) {
        int count = 1;
        for (DirNode sub : node.subDirs) {
            count += countDirs(sub);
        }
        return count;
    }

    private static int countFiles(DirNode node) {
        int count = node.files.size();
        for (DirNode sub : node.subDirs) {
            count += countFiles(sub);
        }
        return count;
    }

    private void printDryRunTree(DirNode node, int depth, String parentPath) {
        String indent = "  ".repeat(depth);
        String tagPath = parentPath.isEmpty() ? node.tagName : parentPath + "->" + node.tagName;
        String renameHint = node.rawName.equals(node.tagName) ? "" : " (" + i18n.tr("dryrun.orig_dir", node.rawName) + ")";
        logInfo(indent + i18n.tr("dryrun.tag_line_offline", tagPath, renameHint, node.files.size()));
        for (Path f : node.files) {
            String fn = f.getFileName().toString();
            logInfo(indent + i18n.tr("dryrun.doc_line", stripExtension(fn), fn));
        }
        for (DirNode sub : node.subDirs) {
            printDryRunTree(sub, depth + 1, tagPath);
        }
    }

    private void printDryRunWithServerState(DirNode node, String parentTagId, int depth, String parentPath) {
        String indent = "  ".repeat(depth);
        String tagPath = parentPath.isEmpty() ? node.tagName : parentPath + "->" + node.tagName;
        TagInfo existing = findExistingTag(parentTagId, node.tagName);
        String tagStatus = existing != null ? i18n.tr("dryrun.tag_reuse", existing.id) : i18n.tr("dryrun.tag_new");
        String renameHint = node.rawName.equals(node.tagName) ? "" : ", " + i18n.tr("dryrun.orig_dir", node.rawName);
        logInfo(indent + i18n.tr("dryrun.tag_line_online", tagPath, tagStatus, renameHint, node.files.size()));
        for (Path f : node.files) {
            String fn = f.getFileName().toString();
            logInfo(indent + i18n.tr("dryrun.doc_line", stripExtension(fn), fn));
        }
        for (DirNode sub : node.subDirs) {
            printDryRunWithServerState(sub, existing != null ? existing.id : "__NEW__", depth + 1, tagPath);
        }
    }

    // -------------------------------------------------------------------------
    // Authentication & Permission Check
    // -------------------------------------------------------------------------

    private String resolvePassword() {
        if (cfg.password != null) {
            return cfg.password;
        }
        Console console = System.console();
        if (console == null) {
            throw new IllegalStateException(i18n.tr("err.no_console"));
        }
        char[] pw = console.readPassword("%s", i18n.tr("auth.password_prompt", cfg.username));
        if (pw == null || pw.length == 0) {
            throw new IllegalArgumentException(i18n.tr("err.empty_password"));
        }
        return new String(pw);
    }

    private void login(String username, String password, String totp) throws Exception {
        List<String[]> form = new ArrayList<>();
        form.add(new String[]{"username", username});
        form.add(new String[]{"password", password});
        if (totp != null && !totp.isBlank()) {
            form.add(new String[]{"code", totp});
        }
        HttpResponse<String> resp = sendForm("POST", "/user/login", form);
        if (resp.statusCode() != 200) {
            throw new IllegalStateException(i18n.tr("auth.login_failed", resp.statusCode(), resp.body()));
        }
        logInfo(i18n.tr("auth.login_ok", username));
    }

    private void verifyPermission() throws Exception {
        HttpResponse<String> resp = sendGet("/user");
        if (resp.statusCode() != 200) {
            throw new IllegalStateException(i18n.tr("auth.user_fetch_failed", resp.statusCode(), resp.body()));
        }
        Map<String, Object> userObj = asMap(SimpleJson.parse(resp.body()));
        boolean hasPermission = false;

        List<Object> baseFunctions = asList(userObj.get("base_functions"));
        for (Object fn : baseFunctions) {
            if ("ADMIN".equalsIgnoreCase(String.valueOf(fn))) {
                hasPermission = true;
                break;
            }
        }
        List<Object> groups = asList(userObj.get("groups"));
        for (Object g : groups) {
            String gName = String.valueOf(g);
            if ("tag_editor".equalsIgnoreCase(gName) || "administrators".equalsIgnoreCase(gName)) {
                hasPermission = true;
                break;
            }
        }

        if (!hasPermission) {
            throw new SecurityException(i18n.tr("auth.permission_denied", cfg.username));
        }
        logInfo(i18n.tr("auth.permission_ok", groups));
    }

    // -------------------------------------------------------------------------
    // Tag Management
    // -------------------------------------------------------------------------

    private void loadExistingTags() throws Exception {
        HttpResponse<String> resp = sendGet("/tag/list");
        if (resp.statusCode() != 200) {
            throw new IllegalStateException(i18n.tr("tag.load_failed", resp.statusCode(), resp.body()));
        }
        Map<String, Object> root = asMap(SimpleJson.parse(resp.body()));
        List<Object> tags = asList(root.get("tags"));
        tagById.clear();
        for (Object item : tags) {
            Map<String, Object> m = asMap(item);
            String id = asString(m.get("id"));
            String name = asString(m.get("name"));
            String parent = asString(m.get("parent"));
            if (id != null && name != null) {
                tagById.put(id, new TagInfo(id, name, parent));
            }
        }
        logInfo(i18n.tr("tag.loaded", tagById.size()));
    }

    private String resolveParentTagId(String parentArg) {
        if (tagById.containsKey(parentArg)) {
            return parentArg;
        }
        List<TagInfo> matches = new ArrayList<>();
        for (TagInfo t : tagById.values()) {
            if (parentArg.equals(t.name)) {
                matches.add(t);
            }
        }
        if (matches.isEmpty()) {
            throw new IllegalArgumentException(i18n.tr("tag.parent_not_found", parentArg));
        }
        if (matches.size() > 1) {
            StringBuilder sb = new StringBuilder(i18n.tr("tag.parent_ambiguous", parentArg));
            for (TagInfo t : matches) {
                sb.append("\n  - ").append(t.name).append(" (ID: ").append(t.id).append(")");
            }
            throw new IllegalArgumentException(sb.toString());
        }
        return matches.get(0).id;
    }

    private TagInfo findExistingTag(String parentTagId, String name) {
        for (TagInfo t : tagById.values()) {
            if (name.equals(t.name) && Objects.equals(parentTagId, t.parentId)) {
                return t;
            }
        }
        return null;
    }

    private String ensureTag(String parentTagId, DirNode node, String displayPath) throws Exception {
        String renameHint = node.rawName.equals(node.tagName) ? "" : " (" + i18n.tr("dryrun.orig_dir", node.rawName) + ")";
        TagInfo existing = findExistingTag(parentTagId, node.tagName);
        if (existing != null) {
            tagsReused++;
            logInfo(i18n.tr("tag.reused", displayPath, renameHint, existing.id));
            return existing.id;
        }

        List<String[]> form = new ArrayList<>();
        form.add(new String[]{"name", node.tagName});
        form.add(new String[]{"color", DEFAULT_TAG_COLOR});
        if (parentTagId != null) {
            form.add(new String[]{"parent", parentTagId});
        }
        HttpResponse<String> resp = sendForm("PUT", "/tag", form);
        if (resp.statusCode() != 200) {
            throw new IllegalStateException(i18n.tr("tag.create_failed", displayPath, resp.statusCode(), resp.body()));
        }
        Map<String, Object> body = asMap(SimpleJson.parse(resp.body()));
        String newTagId = asString(body.get("id"));
        if (newTagId == null) {
            throw new IllegalStateException(i18n.tr("tag.create_no_id", displayPath, resp.body()));
        }
        tagById.put(newTagId, new TagInfo(newTagId, node.tagName, parentTagId));
        journal.createdTagIds.add(newTagId);
        tagsCreated++;
        logInfo(i18n.tr("tag.created", displayPath, renameHint, newTagId));
        return newTagId;
    }

    // -------------------------------------------------------------------------
    // Recursive Import & Duplicate Handling
    // -------------------------------------------------------------------------

    private void importDirNode(DirNode node, String parentTagId, String parentDisplayPath) throws Exception {
        String displayPath = parentDisplayPath.isEmpty() ? node.tagName : parentDisplayPath + "->" + node.tagName;
        String tagId = ensureTag(parentTagId, node, displayPath);

        for (Path file : node.files) {
            importSingleFile(file, tagId, displayPath);
        }
        for (DirNode sub : node.subDirs) {
            importDirNode(sub, tagId, displayPath);
        }
    }

    private void importSingleFile(Path file, String tagId, String tagDisplayPath) throws Exception {
        String fileName = file.getFileName().toString();
        String docTitle = stripExtension(fileName);

        String knownDocId = firstDocByFileName.get(fileName);
        if (knownDocId != null) {
            attachTagToExistingDocument(knownDocId, tagId, fileName, tagDisplayPath);
            applyInterFileDelay();
            return;
        }

        String fileId = uploadFileOrHandleDuplicate(file, fileName, tagId, tagDisplayPath);
        if (fileId == null) {
            applyInterFileDelay();
            return;
        }
        journal.orphanFileIds.add(fileId);

        List<String[]> docForm = new ArrayList<>();
        docForm.add(new String[]{"title", docTitle});
        docForm.add(new String[]{"language", cfg.lang});
        docForm.add(new String[]{"tags", tagId});
        HttpResponse<String> docResp = sendForm("PUT", "/document", docForm);
        if (docResp.statusCode() != 200) {
            throw new IllegalStateException(i18n.tr("import.doc_create_failed", docTitle, docResp.statusCode(), docResp.body()));
        }
        Map<String, Object> docBody = asMap(SimpleJson.parse(docResp.body()));
        String docId = asString(docBody.get("id"));
        if (docId == null) {
            throw new IllegalStateException(i18n.tr("import.doc_no_id", docTitle, docResp.body()));
        }
        journal.createdDocumentIds.add(docId);

        List<String[]> attachForm = new ArrayList<>();
        attachForm.add(new String[]{"id", docId});
        HttpResponse<String> attachResp = sendForm("POST", "/file/" + fileId + "/attach", attachForm);
        if (attachResp.statusCode() != 200) {
            throw new IllegalStateException(i18n.tr("import.attach_failed", fileName, docId, attachResp.statusCode(), attachResp.body()));
        }
        journal.orphanFileIds.remove(fileId);
        firstDocByFileName.put(fileName, docId);
        docsCreated++;
        logInfo(i18n.tr("import.doc_created", docTitle, docId, fileName, tagDisplayPath));
        applyInterFileDelay();
    }

    private String uploadFileOrHandleDuplicate(Path file, String fileName, String tagId, String tagDisplayPath) throws Exception {
        long expectedSize = Files.size(file);
        HttpResponse<String> uploadResp = null;
        IOException lastIo = null;

        for (int attempt = 0; attempt <= RETRY_BACKOFF_MS.length; attempt++) {
            if (attempt > 0) {
                long waitMs = RETRY_BACKOFF_MS[attempt - 1];
                String reason = lastIo != null
                        ? lastIo.getClass().getSimpleName() + ": " + lastIo.getMessage()
                        : "HTTP " + uploadResp.statusCode();
                logWarn(i18n.tr("import.retry", "PUT /file [" + fileName + "]", reason, attempt, RETRY_BACKOFF_MS.length, waitMs / 1000L));
                sleepQuietly(waitMs);

                // For ambiguous proxy/network failures (502/503/504 or IOException), check if the upload
                // already landed as an orphan file on the server so retrying remains idempotent
                if (lastIo != null || (uploadResp != null && uploadResp.statusCode() != 500)) {
                    String recoveredId = findRecentlyUploadedOrphanFileId(fileName, expectedSize);
                    if (recoveredId != null) {
                        logWarn(i18n.tr("import.retry_orphan_recovered", fileName, recoveredId));
                        preExistingOrphanFileIds.add(recoveredId);
                        return recoveredId;
                    }
                }
            }

            lastIo = null;
            try {
                uploadResp = uploadFileMultipart(file, fileName);
                if (!isRetryableStatus(uploadResp.statusCode())) {
                    break;
                }
            } catch (IOException ex) {
                lastIo = ex;
                uploadResp = null;
            }
        }

        if (lastIo != null) {
            throw lastIo;
        }
        if (uploadResp.statusCode() == 403) {
            Map<String, Object> errBody = asMap(SimpleJson.parse(uploadResp.body()));
            if ("FileNameDuplicate".equals(asString(errBody.get("type")))) {
                String earliestDocId = findEarliestDuplicateDocId(errBody);
                if (earliestDocId != null) {
                    firstDocByFileName.put(fileName, earliestDocId);
                    attachTagToExistingDocument(earliestDocId, tagId, fileName, tagDisplayPath);
                    return null;
                }
                logWarn(i18n.tr("import.dup_no_doc", fileName));
                dupSkippedReadOnly++;
                return null;
            }
            throw new IllegalStateException(i18n.tr("import.upload_forbidden", file, uploadResp.body()));
        }
        if (uploadResp.statusCode() != 200) {
            throw new IllegalStateException(i18n.tr("import.upload_failed", file, uploadResp.statusCode(), uploadResp.body()));
        }

        Map<String, Object> uploadBody = asMap(SimpleJson.parse(uploadResp.body()));
        String fileId = asString(uploadBody.get("id"));
        if (fileId == null) {
            throw new IllegalStateException(i18n.tr("import.upload_no_id", file, uploadResp.body()));
        }
        preExistingOrphanFileIds.add(fileId);
        return fileId;
    }

    private void resolveDocumentLanguage() {
        if (cfg.lang != null && !cfg.lang.isBlank()) {
            logInfo(i18n.tr("auth.doc_lang_cli", cfg.lang));
            return;
        }
        try {
            HttpResponse<String> appResp = sendGet("/app");
            if (appResp.statusCode() == 200) {
                Map<String, Object> appBody = asMap(SimpleJson.parse(appResp.body()));
                String serverLang = asString(appBody.get("default_language"));
                if (serverLang != null && !serverLang.isBlank()) {
                    cfg.lang = serverLang.trim();
                    logInfo(i18n.tr("auth.doc_lang_server", cfg.lang));
                    return;
                }
            }
        } catch (Exception ignored) {
            // Fall back to eng below
        }
        cfg.lang = "eng";
        logInfo(i18n.tr("auth.doc_lang_fallback", cfg.lang));
    }

    private void snapshotExistingOrphanFiles() {
        try {
            HttpResponse<String> resp = sendGet("/file/list");
            if (resp.statusCode() != 200) {
                return;
            }
            Map<String, Object> body = asMap(SimpleJson.parse(resp.body()));
            for (Object item : asList(body.get("files"))) {
                String id = asString(asMap(item).get("id"));
                if (id != null && !id.isBlank()) {
                    preExistingOrphanFileIds.add(id);
                }
            }
        } catch (Exception ignored) {
            // Best-effort snapshot for idempotent upload recovery
        }
    }

    private String findRecentlyUploadedOrphanFileId(String fileName, long expectedSize) {
        try {
            HttpResponse<String> resp = sendGet("/file/list");
            if (resp.statusCode() != 200) {
                return null;
            }
            Map<String, Object> body = asMap(SimpleJson.parse(resp.body()));
            for (Object item : asList(body.get("files"))) {
                Map<String, Object> f = asMap(item);
                String id = asString(f.get("id"));
                String name = asString(f.get("name"));
                long size = asLong(f.get("size"), -1L);
                if (id != null && !id.isBlank()
                        && !preExistingOrphanFileIds.contains(id)
                        && fileName.equals(name)
                        && (size < 0L || size == expectedSize)) {
                    return id;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private void applyInterFileDelay() {
        if (cfg.delayMs > 0L) {
            sleepQuietly(cfg.delayMs);
        }
    }

    private static boolean isRetryableStatus(int statusCode) {
        return statusCode == 500 || statusCode == 502 || statusCode == 503 || statusCode == 504;
    }

    private static void sleepQuietly(long millis) {
        if (millis <= 0L) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private String findEarliestDuplicateDocId(Map<String, Object> errBody) {
        List<Object> duplicates = asList(errBody.get("duplicates"));
        String earliestDocId = null;
        long earliestDate = Long.MAX_VALUE;
        for (Object item : duplicates) {
            Map<String, Object> d = asMap(item);
            String docId = asString(d.get("document_id"));
            if (docId == null || docId.isBlank()) {
                continue;
            }
            long createDate = asLong(d.get("create_date"), Long.MAX_VALUE);
            if (earliestDocId == null || createDate < earliestDate) {
                earliestDate = createDate;
                earliestDocId = docId;
            }
        }
        return earliestDocId;
    }

    private void attachTagToExistingDocument(String docId, String tagId, String fileName, String tagDisplayPath) throws Exception {
        HttpResponse<String> getResp = sendGet("/document/" + docId);
        if (getResp.statusCode() == 403 || getResp.statusCode() == 404) {
            logWarn(i18n.tr("import.dup_no_read", fileName, docId, tagDisplayPath));
            dupSkippedReadOnly++;
            return;
        }
        if (getResp.statusCode() != 200) {
            throw new IllegalStateException(i18n.tr("import.doc_read_failed", docId, getResp.statusCode(), getResp.body()));
        }

        Map<String, Object> doc = asMap(SimpleJson.parse(getResp.body()));
        if (Boolean.FALSE.equals(doc.get("writable"))) {
            logWarn(i18n.tr("import.dup_no_write", fileName, docId, tagDisplayPath));
            dupSkippedReadOnly++;
            return;
        }

        Set<String> tagIds = extractTagIds(doc);
        if (tagIds.contains(tagId)) {
            dupAlreadyTagged++;
            logInfo(i18n.tr("import.dup_same_tag", fileName, docId, tagDisplayPath));
            return;
        }

        if (!journal.createdDocumentIds.contains(docId) && !journal.originalDocSnapshots.containsKey(docId)) {
            journal.originalDocSnapshots.put(docId, doc);
        }

        tagIds.add(tagId);
        List<String[]> updateForm = buildDocumentUpdateForm(doc, tagIds);
        HttpResponse<String> postResp = sendForm("POST", "/document/" + docId, updateForm);
        if (postResp.statusCode() == 403 || postResp.statusCode() == 404) {
            journal.originalDocSnapshots.remove(docId);
            logWarn(i18n.tr("import.dup_no_write", fileName, docId, tagDisplayPath));
            dupSkippedReadOnly++;
            return;
        }
        if (postResp.statusCode() != 200) {
            throw new IllegalStateException(i18n.tr("import.doc_update_failed", docId, postResp.statusCode(), postResp.body()));
        }
        dupTagsAdded++;
        logInfo(i18n.tr("import.dup_tag_added", fileName, docId, tagDisplayPath));
    }

    private Set<String> extractTagIds(Map<String, Object> doc) {
        Set<String> ids = new LinkedHashSet<>();
        for (Object t : asList(doc.get("tags"))) {
            String tid = asString(asMap(t).get("id"));
            if (tid != null) {
                ids.add(tid);
            }
        }
        return ids;
    }

    private List<String[]> buildDocumentUpdateForm(Map<String, Object> doc, Set<String> tagIds) {
        List<String[]> form = new ArrayList<>();
        String title = asString(doc.get("title"));
        String language = asString(doc.get("language"));
        form.add(new String[]{"title", title != null ? title : "Untitled"});
        form.add(new String[]{"language", language != null ? language : cfg.lang});

        String[] optionalFields = {
                "description", "subject", "identifier", "publisher",
                "format", "source", "type", "coverage", "rights"
        };
        for (String field : optionalFields) {
            String val = asString(doc.get(field));
            if (val != null) {
                form.add(new String[]{field, val});
            }
        }
        if (doc.get("create_date") != null) {
            long ts = asLong(doc.get("create_date"), -1L);
            if (ts > 0) {
                form.add(new String[]{"create_date", String.valueOf(ts)});
            }
        }
        if (doc.get("allow_download") instanceof Boolean b) {
            form.add(new String[]{"allow_download", String.valueOf(b)});
        }
        for (String tid : tagIds) {
            form.add(new String[]{"tags", tid});
        }
        for (Object r : asList(doc.get("relations"))) {
            Map<String, Object> rm = asMap(r);
            String rid = asString(rm.get("id"));
            if (rid != null) {
                form.add(new String[]{"relations", rid});
            }
        }
        for (Object md : asList(doc.get("metadata"))) {
            Map<String, Object> mdm = asMap(md);
            String mid = asString(mdm.get("id"));
            Object mval = mdm.get("value");
            if (mid != null && mval != null) {
                form.add(new String[]{"metadata_id", mid});
                form.add(new String[]{"metadata_value", String.valueOf(mval)});
            }
        }
        return form;
    }

    // -------------------------------------------------------------------------
    // Rollback
    // -------------------------------------------------------------------------

    private void performRollback() {
        for (int i = journal.orphanFileIds.size() - 1; i >= 0; i--) {
            String fileId = journal.orphanFileIds.get(i);
            try {
                sendDelete("/file/" + fileId);
                logError(i18n.tr("rollback.del_orphan", fileId));
            } catch (Exception ex) {
                logError(i18n.tr("rollback.del_orphan_warn", fileId, ex.getMessage()));
            }
        }

        for (int i = journal.createdDocumentIds.size() - 1; i >= 0; i--) {
            String docId = journal.createdDocumentIds.get(i);
            try {
                sendDelete("/document/" + docId);
                logError(i18n.tr("rollback.del_doc", docId));
            } catch (Exception ex) {
                logError(i18n.tr("rollback.del_doc_warn", docId, ex.getMessage()));
            }
        }

        for (Map.Entry<String, Map<String, Object>> entry : journal.originalDocSnapshots.entrySet()) {
            String docId = entry.getKey();
            Map<String, Object> originalDoc = entry.getValue();
            try {
                Set<String> originalTags = extractTagIds(originalDoc);
                List<String[]> restoreForm = buildDocumentUpdateForm(originalDoc, originalTags);
                sendForm("POST", "/document/" + docId, restoreForm);
                logError(i18n.tr("rollback.restore_doc", docId));
            } catch (Exception ex) {
                logError(i18n.tr("rollback.restore_doc_warn", docId, ex.getMessage()));
            }
        }

        for (int i = journal.createdTagIds.size() - 1; i >= 0; i--) {
            String tagId = journal.createdTagIds.get(i);
            try {
                sendDelete("/tag/" + tagId);
                logError(i18n.tr("rollback.del_tag", tagId));
            } catch (Exception ex) {
                logError(i18n.tr("rollback.del_tag_warn", tagId, ex.getMessage()));
            }
        }
    }

    // -------------------------------------------------------------------------
    // HTTP Helpers
    // -------------------------------------------------------------------------

    @FunctionalInterface
    private interface HttpCall {
        HttpResponse<String> execute() throws Exception;
    }

    private HttpResponse<String> executeWithRetry(String opLabel, HttpCall call) throws Exception {
        HttpResponse<String> resp = null;
        IOException lastIo = null;
        for (int attempt = 0; attempt <= RETRY_BACKOFF_MS.length; attempt++) {
            if (attempt > 0) {
                long waitMs = RETRY_BACKOFF_MS[attempt - 1];
                String reason = lastIo != null
                        ? lastIo.getClass().getSimpleName() + ": " + lastIo.getMessage()
                        : "HTTP " + resp.statusCode();
                logWarn(i18n.tr("import.retry", opLabel, reason, attempt, RETRY_BACKOFF_MS.length, waitMs / 1000L));
                sleepQuietly(waitMs);
            }
            lastIo = null;
            try {
                resp = call.execute();
                if (!isRetryableStatus(resp.statusCode())) {
                    return resp;
                }
            } catch (IOException ex) {
                lastIo = ex;
                resp = null;
            }
        }
        if (lastIo != null) {
            throw lastIo;
        }
        return resp;
    }

    private HttpResponse<String> sendGet(String path) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(apiBase + path))
                .timeout(Duration.ofSeconds(60))
                .GET()
                .build();
        return executeWithRetry("GET " + path, () -> http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)));
    }

    private HttpResponse<String> sendDelete(String path) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(apiBase + path))
                .timeout(Duration.ofSeconds(60))
                .DELETE()
                .build();
        return executeWithRetry("DELETE " + path, () -> http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)));
    }

    private HttpResponse<String> sendForm(String method, String path, List<String[]> params) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < params.size(); i++) {
            if (i > 0) sb.append('&');
            sb.append(URLEncoder.encode(params.get(i)[0], StandardCharsets.UTF_8));
            sb.append('=');
            sb.append(URLEncoder.encode(params.get(i)[1] != null ? params.get(i)[1] : "", StandardCharsets.UTF_8));
        }
        String encodedBody = sb.toString();
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(apiBase + path))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                .method(method, HttpRequest.BodyPublishers.ofString(encodedBody, StandardCharsets.UTF_8))
                .build();
        return executeWithRetry(method + " " + path, () -> http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)));
    }

    private HttpResponse<String> uploadFileMultipart(Path file, String fileName) throws Exception {
        String boundary = "----FormosaBearVImporter" + UUID.randomUUID().toString().replace("-", "");
        String encodedFileName = URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20");
        String contentType = Files.probeContentType(file);
        if (contentType == null || contentType.isBlank()) {
            contentType = "application/octet-stream";
        }

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        String partHeader = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"" + encodedFileName + "\"\r\n"
                + "Content-Type: " + contentType + "\r\n\r\n";
        baos.write(partHeader.getBytes(StandardCharsets.UTF_8));
        baos.write(Files.readAllBytes(file));
        baos.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(apiBase + "/file"))
                .timeout(Duration.ofMinutes(5))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(baos.toByteArray()))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    // -------------------------------------------------------------------------
    // CLI Argument Parsing
    // -------------------------------------------------------------------------

    private static Config parseArgs(String[] args, I18n i18n) {
        Config cfg = new Config();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "-h", "--help" -> cfg.showHelp = true;
                case "--url" -> cfg.url = requireValue(args, ++i, "--url", i18n);
                case "--user", "-u" -> cfg.username = requireValue(args, ++i, "--user", i18n);
                case "--password", "-p" -> cfg.password = requireValue(args, ++i, "--password", i18n);
                case "--totp" -> cfg.totp = requireValue(args, ++i, "--totp", i18n);
                case "--dir", "-d" -> cfg.dir = Paths.get(requireValue(args, ++i, "--dir", i18n));
                case "--parent-tag" -> cfg.parentTag = requireValue(args, ++i, "--parent-tag", i18n);
                case "--lang" -> cfg.lang = requireValue(args, ++i, "--lang", i18n);
                case "--ui-lang" -> cfg.uiLang = requireValue(args, ++i, "--ui-lang", i18n);
                case "--ext" -> parseExtOption(cfg, requireValue(args, ++i, "--ext", i18n), i18n);
                case "--sanitize-tags" -> cfg.sanitizeTags = true;
                case "--log" -> cfg.logPath = Paths.get(requireValue(args, ++i, "--log", i18n));
                case "--delay-ms" -> parseDelayMsOption(cfg, requireValue(args, ++i, "--delay-ms", i18n), i18n);
                case "--dry-run" -> cfg.dryRun = true;
                case "--include-hidden" -> cfg.includeHidden = true;
                default -> throw new UsageException(i18n.tr("err.unknown_arg", arg));
            }
        }
        if (!cfg.showHelp) {
            if (cfg.dir == null) {
                throw new UsageException(i18n.tr("err.missing_dir"));
            }
            if (!cfg.dryRun) {
                if (cfg.url == null || cfg.url.isBlank()) {
                    throw new UsageException(i18n.tr("err.missing_url"));
                }
                if (cfg.username == null || cfg.username.isBlank()) {
                    throw new UsageException(i18n.tr("err.missing_user"));
                }
            }
        }
        return cfg;
    }

    private static void parseExtOption(Config cfg, String raw, I18n i18n) {
        String trimmed = raw.trim();
        if (trimmed.equalsIgnoreCase("all") || trimmed.equals("*")) {
            cfg.allowAllExtensions = true;
            return;
        }
        Set<String> custom = new LinkedHashSet<>();
        for (String token : trimmed.split("[,;\\s]+")) {
            String clean = token.trim().toLowerCase(Locale.ROOT);
            while (clean.startsWith(".")) {
                clean = clean.substring(1);
            }
            if (!clean.isEmpty()) {
                custom.add(clean);
            }
        }
        if (custom.isEmpty()) {
            throw new UsageException(i18n.tr("err.empty_ext"));
        }
        cfg.allowAllExtensions = false;
        cfg.allowedExtensions = custom;
    }

    private static void parseDelayMsOption(Config cfg, String raw, I18n i18n) {
        try {
            long val = Long.parseLong(raw.trim());
            if (val < 0L) {
                throw new UsageException(i18n.tr("err.invalid_delay", raw));
            }
            cfg.delayMs = val;
        } catch (NumberFormatException e) {
            throw new UsageException(i18n.tr("err.invalid_delay", raw));
        }
    }

    private static String requireValue(String[] args, int idx, String flag, I18n i18n) {
        if (idx >= args.length) {
            throw new UsageException(i18n.tr("err.missing_val", flag));
        }
        return args[idx];
    }

    private static void printUsage(I18n i18n) {
        System.out.println(i18n.tr("usage.header"));
        System.out.println();
        System.out.println(i18n.tr("usage.synopsis_title"));
        System.out.println(i18n.tr("usage.synopsis"));
        System.out.println();
        System.out.println(i18n.tr("usage.required_title"));
        System.out.println(i18n.tr("usage.opt_url"));
        System.out.println(i18n.tr("usage.opt_user"));
        System.out.println(i18n.tr("usage.opt_dir"));
        System.out.println();
        System.out.println(i18n.tr("usage.optional_title"));
        System.out.println(i18n.tr("usage.opt_password"));
        System.out.println(i18n.tr("usage.opt_totp"));
        System.out.println(i18n.tr("usage.opt_parent_tag"));
        System.out.println(i18n.tr("usage.opt_lang"));
        System.out.println(i18n.tr("usage.opt_ui_lang"));
        System.out.println(i18n.tr("usage.opt_ext"));
        System.out.println(i18n.tr("usage.opt_ext_default"));
        System.out.println(i18n.tr("usage.opt_sanitize"));
        System.out.println(i18n.tr("usage.opt_log"));
        System.out.println(i18n.tr("usage.opt_delay_ms"));
        System.out.println(i18n.tr("usage.opt_dry_run"));
        System.out.println(i18n.tr("usage.opt_hidden"));
        System.out.println(i18n.tr("usage.opt_help"));
    }

    private static String mapLocaleToDocLang(String localeCode) {
        return switch (localeCode) {
            case "zh_TW" -> "chi_tra";
            case "zh_CN" -> "chi_sim";
            case "ja" -> "jpn";
            case "vi" -> "vie";
            case "de" -> "deu";
            case "fr" -> "fra";
            case "es" -> "spa";
            case "pt", "pt_BR" -> "por";
            case "it" -> "ita";
            case "pl" -> "pol";
            case "ru" -> "rus";
            case "el" -> "ell";
            case "sq_AL" -> "sqi";
            case "sr" -> "srp";
            default -> "eng";
        };
    }

    // -------------------------------------------------------------------------
    // 16-Language I18n Loader with Built-In English Fallback
    // -------------------------------------------------------------------------

    private static final class I18n {
        private static final Set<String> SUPPORTED_LOCALES = Set.of(
                "en", "zh_TW", "zh_CN", "ja", "vi", "de", "fr", "es",
                "pt", "pt_BR", "it", "pl", "ru", "el", "sq_AL", "sr"
        );

        final String localeCode;
        private final Map<String, String> messages;

        private I18n(String localeCode, Map<String, String> messages) {
            this.localeCode = localeCode;
            this.messages = messages;
        }

        static I18n load(String overrideLocale) {
            // Always use English CLI & log output for consistent cross-platform terminal display
            return new I18n("en", builtInEnglish());
        }

        String tr(String key, Object... args) {
            String tpl = messages.getOrDefault(key, key);
            if (args == null || args.length == 0) {
                return tpl;
            }
            String out = tpl;
            for (int i = 0; i < args.length; i++) {
                out = out.replace("{" + i + "}", args[i] != null ? String.valueOf(args[i]) : "");
            }
            return out;
        }

        private static String resolveSupportedLocale(String override) {
            String raw = (override != null && !override.isBlank())
                    ? override.trim()
                    : Locale.getDefault().toString();
            String norm = raw.replace('-', '_');
            String lower = norm.toLowerCase(Locale.ROOT);

            // Exact match (case-insensitive)
            for (String sup : SUPPORTED_LOCALES) {
                if (sup.equalsIgnoreCase(norm)) {
                    return sup;
                }
            }
            // Chinese variants
            if (lower.startsWith("zh")) {
                if (lower.contains("tw") || lower.contains("hk") || lower.contains("mo") || lower.contains("hant")) {
                    return "zh_TW";
                }
                return "zh_CN";
            }
            // Portuguese variants
            if (lower.startsWith("pt")) {
                return lower.contains("br") ? "pt_BR" : "pt";
            }
            // Albanian
            if (lower.startsWith("sq")) {
                return "sq_AL";
            }
            // Base language prefix match (ja, vi, de, fr, es, it, pl, ru, el, sr, en)
            int sep = lower.indexOf('_');
            String base = sep > 0 ? lower.substring(0, sep) : lower;
            if (SUPPORTED_LOCALES.contains(base)) {
                return base;
            }
            return "en";
        }

        private static Path locatePropertiesFile(String localeCode) {
            String fileName = "messages_" + localeCode + ".properties";
            List<Path> candidates = new ArrayList<>();
            try {
                CodeSource cs = FileImporter.class.getProtectionDomain().getCodeSource();
                if (cs != null && cs.getLocation() != null) {
                    URL loc = cs.getLocation();
                    Path p = Paths.get(loc.toURI());
                    Path baseDir = Files.isDirectory(p) ? p : p.getParent();
                    if (baseDir != null) {
                        candidates.add(baseDir.resolve("i18n").resolve(fileName));
                    }
                }
            } catch (Exception ignored) {
            }
            candidates.add(Paths.get("tools", "importer", "i18n", fileName));
            candidates.add(Paths.get("i18n", fileName));
            for (Path c : candidates) {
                if (Files.isRegularFile(c)) {
                    return c;
                }
            }
            return null;
        }

        private static Map<String, String> readSimpleProperties(InputStream is) throws IOException {
            Map<String, String> map = new LinkedHashMap<>();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) {
                        continue;
                    }
                    int eq = line.indexOf('=');
                    if (eq > 0) {
                        map.put(line.substring(0, eq).trim(), line.substring(eq + 1));
                    }
                }
            }
            return map;
        }

        private static Map<String, String> readSimpleProperties(Path file) {
            try (InputStream is = Files.newInputStream(file)) {
                return readSimpleProperties(is);
            } catch (IOException ignored) {
                return Collections.emptyMap();
            }
        }

        private static Map<String, String> builtInEnglish() {
            Map<String, String> m = new LinkedHashMap<>();
            m.put("banner.title", "VBear-Docs Folder Batch Importer (FileImporter)");
            m.put("banner.log_file", "Log File       : {0}");
            m.put("banner.source_dir", "Source Dir     : {0}");
            m.put("banner.mode", "Mode           : {0}");
            m.put("banner.mode.dry_run", "Dry-Run (pre-flight & preview only, no server writes)");
            m.put("banner.mode.import", "Live Import");
            m.put("banner.sanitize", "Tag Sanitize   : {0}");
            m.put("banner.sanitize.on", "Enabled (--sanitize-tags: convert special chars to _)");
            m.put("banner.sanitize.off", "Disabled (strict pre-flight check)");
            m.put("banner.extensions", "Allowed Exts   : {0}");
            m.put("banner.extensions.all", "All (*)");
            m.put("banner.delay_ms", "Import Delay   : {0} ms between files");
            m.put("banner.ui_lang", "UI/Log Locale  : {0}");
            m.put("step.1", "=== Step 1/4: Pre-flight Directory Validation ===");
            m.put("step.2", "=== Step 2/4: Login & Permission Verification ===");
            m.put("step.3", "=== Step 3/4: Loading Existing Tag Hierarchy ===");
            m.put("step.4", "=== Step 4/4: Starting Import ===");
            m.put("err.arg_prefix", "[Argument Error] {0}");
            m.put("err.exec_prefix", "[Execution Failed] {0}");
            m.put("err.dir_not_found", "Target path does not exist or is not a directory: {0}");
            m.put("err.unknown_arg", "Unknown argument: {0}");
            m.put("err.missing_dir", "Required argument --dir <directory> is missing");
            m.put("err.missing_url", "Required argument --url <server URL> is missing");
            m.put("err.missing_user", "Required argument --user <username> is missing");
            m.put("err.missing_val", "Argument {0} is missing a value");
            m.put("err.empty_ext", "Argument --ext cannot be empty");
            m.put("err.invalid_delay", "Argument --delay-ms must be a non-negative integer: {0}");
            m.put("err.no_console", "Cannot open interactive password prompt; please pass --password or run in a terminal.");
            m.put("err.empty_password", "No password entered; aborted.");
            m.put("preflight.failed", "[Pre-flight Failed] Found {0} issue(s); import aborted (zero changes made to server):");
            m.put("preflight.log_saved", "Full log written to: {0}");
            m.put("preflight.passed", "Pre-flight passed: {0} directories, {1} importable files (skipped: {2} unsupported ext, {3} hidden/temp, {4} symlinks).");
            m.put("preflight.err_empty_dir_name", "Directory name is empty: {0}");
            m.put("preflight.err_sanitized_empty", "Folder name became empty after sanitizing special characters: {0}");
            m.put("preflight.err_unreadable", "File is not readable: {0}");
            m.put("preflight.err_empty_title", "Document title is empty after stripping extension: {0}");
            m.put("preflight.err_title_too_long", "Document title exceeds {0}-character limit ({1} chars): {2}");
            m.put("preflight.err_tag_invalid", "Folder name violates tag rules [{0}] (use --sanitize-tags to replace with _): {1}");
            m.put("preflight.reason_space", "contains space");
            m.put("preflight.reason_colon", "contains colon (:)");
            m.put("preflight.reason_too_long", "exceeds {0}-char limit (currently {1} chars)");
            m.put("scan.tag_renamed", "  [TAG_RENAME] Folder \"{0}\" -> Tag \"{1}\" ({2})");
            m.put("scan.skip_hidden", "  [SKIP_HIDDEN] Skipped hidden/temp item: {0}");
            m.put("scan.skip_symlink", "  [SKIP_SYMLINK] Skipped symbolic link: {0}");
            m.put("scan.skip_ext", "  [SKIP_EXT] Skipped unsupported extension (.{0}): {1}");
            m.put("scan.skip_empty", "  [SKIP_EMPTY] Skipped empty 0 KB file: {0}");
            m.put("scan.no_ext", "none");
            m.put("dryrun.header_offline", "=== Dry-Run Preview (Offline) ===");
            m.put("dryrun.header_online", "=== Dry-Run Preview (Matched Against Server Tags, No Writes) ===");
            m.put("dryrun.tag_reuse", "reuse existing tag {0}");
            m.put("dryrun.tag_new", "will create tag");
            m.put("dryrun.orig_dir", "orig folder: {0}");
            m.put("dryrun.tag_line_offline", "[TAG] {0}{1} ({2} importable file(s))");
            m.put("dryrun.tag_line_online", "[TAG] {0} ({1}{2}, {3} importable file(s))");
            m.put("dryrun.doc_line", "  [IMPORT] Doc \"{0}\" <- File \"{1}\"");
            m.put("auth.password_prompt", "Enter password for account {0}: ");
            m.put("auth.login_failed", "Login failed (HTTP {0}): {1}");
            m.put("auth.login_ok", "Logged in as: {0}");
            m.put("auth.user_fetch_failed", "Failed to fetch user info (HTTP {0}): {1}");
            m.put("auth.permission_denied", "Permission denied: account \"{0}\" does not belong to tag_editor or administrators group.");
            m.put("auth.permission_ok", "Permission verified (groups: {0})");
            m.put("auth.doc_lang_cli", "Document language: {0} (specified via --lang)");
            m.put("auth.doc_lang_server", "Document language: {0} (auto-detected from server default_language)");
            m.put("auth.doc_lang_fallback", "Document language: {0} (fallback default)");
            m.put("tag.load_failed", "Failed to load tag list (HTTP {0}): {1}");
            m.put("tag.loaded", "Loaded existing tags: {0}");
            m.put("tag.parent_selected", "Selected parent tag: {0} ({1})");
            m.put("tag.parent_not_found", "Specified parent tag not found: {0}");
            m.put("tag.parent_ambiguous", "Multiple parent tags named \"{0}\" found; please specify the tag ID instead:");
            m.put("tag.reused", "[TAG_REUSE] {0}{1} ({2})");
            m.put("tag.created", "[TAG_CREATE] {0}{1} ({2})");
            m.put("tag.create_failed", "Failed to create tag [{0}] (HTTP {1}): {2}");
            m.put("tag.create_no_id", "Tag creation returned no ID [{0}]: {1}");
            m.put("import.aborted", "[Import Aborted] Error: {0}");
            m.put("import.retry", "  [RETRY] {0} failed ({1}); retrying {2}/{3} in {4}s...");
            m.put("import.retry_orphan_recovered", "  [RETRY_RECOVER] Found already-uploaded temp file \"{0}\" ({1}); skipping duplicate upload.");
            m.put("import.rolling_back", "[Rollback] Reverting all items created or modified in this run...");
            m.put("import.dup_no_doc", "  [WARN_READONLY] Duplicate file \"{0}\" has no accessible document (orphan or no read permission); skipped.");
            m.put("import.upload_forbidden", "File upload rejected [{0}] (HTTP 403): {1}");
            m.put("import.upload_failed", "File upload failed [{0}] (HTTP {1}): {2}");
            m.put("import.upload_no_id", "File upload returned no ID [{0}]: {1}");
            m.put("import.doc_create_failed", "Failed to create document [{0}] (HTTP {1}): {2}");
            m.put("import.doc_no_id", "Document creation returned no ID [{0}]: {1}");
            m.put("import.attach_failed", "Failed to attach file [{0} -> {1}] (HTTP {2}): {3}");
            m.put("import.doc_created", "  [IMPORT] Doc \"{0}\" ({1}) <- File \"{2}\" [{3}]");
            m.put("import.dup_no_read", "  [WARN_READONLY] Duplicate file \"{0}\" matches existing doc ({1}) without read access; skipped tagging [{2}].");
            m.put("import.dup_no_write", "  [WARN_READONLY] Duplicate file \"{0}\" matches existing doc ({1}) without write access; skipped tagging [{2}].");
            m.put("import.doc_read_failed", "Failed to read existing document [{0}] (HTTP {1}): {2}");
            m.put("import.dup_same_tag", "  [DUP_SAME] {0} -> Doc {1} already has tag [{2}]");
            m.put("import.doc_update_failed", "Failed to add tag to existing document [{0}] (HTTP {1}): {2}");
            m.put("import.dup_tag_added", "  [DUP_TAG] {0} -> Reused earliest doc {1}, added tag [{2}]");
            m.put("rollback.del_orphan", "  [ROLLBACK] Deleted unattached temp file: {0}");
            m.put("rollback.del_orphan_warn", "  [ROLLBACK_WARN] Failed to delete file {0}: {1}");
            m.put("rollback.del_doc", "  [ROLLBACK] Deleted created document: {0}");
            m.put("rollback.del_doc_warn", "  [ROLLBACK_WARN] Failed to delete document {0}: {1}");
            m.put("rollback.restore_doc", "  [ROLLBACK] Restored tags on existing document: {0}");
            m.put("rollback.restore_doc_warn", "  [ROLLBACK_WARN] Failed to restore document {0}: {1}");
            m.put("rollback.del_tag", "  [ROLLBACK] Deleted created tag: {0}");
            m.put("rollback.del_tag_warn", "  [ROLLBACK_WARN] Failed to delete tag {0}: {1}");
            m.put("summary.title_dryrun", "=== Dry-Run Summary ===");
            m.put("summary.title_import", "=== Import Summary ===");
            m.put("summary.tags_created", "  Tags Created              : {0}");
            m.put("summary.tags_reused", "  Existing Tags Reused      : {0}");
            m.put("summary.docs_created", "  Documents & Files Created : {0}");
            m.put("summary.dup_tags_added", "  Duplicates Tagged         : {0}");
            m.put("summary.dup_already_tagged", "  Duplicates Already Tagged : {0}");
            m.put("summary.dup_skipped_ro", "  Duplicates Skipped (RO)   : {0}");
            m.put("summary.tags_sanitized", "  Folder Names Sanitized    : {0}");
            m.put("summary.files_skipped_ext", "  Skipped (Unsupported Ext) : {0}");
            m.put("summary.files_skipped_empty", "  Skipped (Empty 0 KB File) : {0}");
            m.put("summary.items_skipped_hid", "  Skipped (Hidden/Temp)     : {0}");
            m.put("summary.items_skipped_sym", "  Skipped (Symlinks)        : {0}");
            m.put("summary.log_path", "  Full Log Path             : {0}");
            m.put("summary.conclusion_importable", "Conclusion: IMPORTABLE ({0} tag directories, {1} files ready to import; {2} items will be skipped)");
            m.put("summary.conclusion_importable_tags_only", "Conclusion: IMPORTABLE - TAGS ONLY ({0} tag directories, 0 importable files; {1} items will be skipped)");
            m.put("summary.conclusion_not_importable", "Conclusion: NOT IMPORTABLE (found {0} violation(s); fix the listed paths or add --sanitize-tags)");
            m.put("summary.conclusion_success", "Conclusion: IMPORT SUCCEEDED ({0} tags created, {1} documents & files created, {2} duplicate tags added)");
            m.put("summary.conclusion_failed", "Conclusion: IMPORT FAILED (automatic rollback completed; see error details above)");
            m.put("usage.header", "VBear-Docs Folder Batch Importer (FileImporter)");
            m.put("usage.synopsis_title", "Usage:");
            m.put("usage.synopsis", "  java FileImporter.java --url <URL> --user <username> --dir <local-dir> [options]");
            m.put("usage.required_title", "Required arguments:");
            m.put("usage.opt_url", "  --url <URL>             VBear-Docs server URL (e.g. http://localhost:8080)");
            m.put("usage.opt_user", "  --user, -u <username>   Account with tag_editor or administrators permission");
            m.put("usage.opt_dir", "  --dir, -d <path>        Local directory to import (directory & subdirs become tag hierarchy)");
            m.put("usage.optional_title", "Optional arguments:");
            m.put("usage.opt_password", "  --password, -p <pass>   Login password (prompts securely in terminal if omitted)");
            m.put("usage.opt_totp", "  --totp <code>           2FA one-time code (if TOTP is enabled)");
            m.put("usage.opt_parent_tag", "  --parent-tag <name/ID>  Attach imported root tag under an existing parent tag");
            m.put("usage.opt_lang", "  --lang <code>           Document language code (default: auto-detected from server default_language, fallback eng)");
            m.put("usage.opt_ui_lang", "  --ui-lang <locale>      (Deprecated; CLI & Log output is always English)");
            m.put("usage.opt_ext", "  --ext <list|all>        Override allowed extensions (comma-separated, or \"all\" for no limit)");
            m.put("usage.opt_ext_default", "                          Default: zip,rar,7z,pdf,doc,docx,xls,xlsx,png,jpg,jpeg,gif,webp,heic,svg,bmp,tif,tiff");
            m.put("usage.opt_sanitize", "  --sanitize-tags         Replace spaces, colons, and special chars in folder names with _ (max 36 chars)");
            m.put("usage.opt_log", "  --log <path>            Custom UTF-8 log file path (default: import-yyyyMMdd-HHmmss.log)");
            m.put("usage.opt_delay_ms", "  --delay-ms <ms>         Optional pause in milliseconds between imported files (default: 0)");
            m.put("usage.opt_dry_run", "  --dry-run               Run pre-flight validation & preview only without writing to server");
            m.put("usage.opt_hidden", "  --include-hidden        Include hidden/system temp files (ignored by default)");
            m.put("usage.opt_help", "  -h, --help              Show this help message");
            return m;
        }
    }

    // -------------------------------------------------------------------------
    // Data Structures
    // -------------------------------------------------------------------------

    private static final class Config {
        boolean showHelp;
        String url;
        String username;
        String password;
        String totp;
        Path dir;
        String parentTag;
        String lang;
        String uiLang;
        boolean allowAllExtensions = false;
        Set<String> allowedExtensions = new LinkedHashSet<>(DEFAULT_ALLOWED_EXTENSIONS);
        boolean sanitizeTags;
        Path logPath;
        long delayMs = 0L;
        boolean dryRun;
        boolean includeHidden;
    }

    private static final class DirNode {
        final Path path;
        final String rawName;
        final String tagName;
        final List<Path> files = new ArrayList<>();
        final List<DirNode> subDirs = new ArrayList<>();

        DirNode(Path path, String rawName, String tagName) {
            this.path = path;
            this.rawName = rawName;
            this.tagName = tagName;
        }
    }

    private static final class TagInfo {
        final String id;
        final String name;
        final String parentId;

        TagInfo(String id, String name, String parentId) {
            this.id = id;
            this.name = name;
            this.parentId = parentId;
        }
    }

    private static final class RollbackJournal {
        final List<String> orphanFileIds = new ArrayList<>();
        final List<String> createdDocumentIds = new ArrayList<>();
        final Map<String, Map<String, Object>> originalDocSnapshots = new LinkedHashMap<>();
        final List<String> createdTagIds = new ArrayList<>();
    }

    private static final class UsageException extends RuntimeException {
        UsageException(String message) {
            super(message);
        }
    }

    private static final class PreflightAbortException extends RuntimeException {
    }

    // -------------------------------------------------------------------------
    // Minimal Zero-Dependency JSON Parser & Helpers
    // -------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : Collections.emptyMap();
    }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object o) {
        return o instanceof List ? (List<Object>) o : Collections.emptyList();
    }

    private static String asString(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static long asLong(Object o, long fallback) {
        if (o instanceof Number n) {
            return n.longValue();
        }
        if (o != null) {
            try {
                return Long.parseLong(String.valueOf(o));
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    private static final class SimpleJson {
        private final String src;
        private int pos;

        private SimpleJson(String src) {
            this.src = src;
        }

        static Object parse(String text) {
            if (text == null || text.isBlank()) {
                return Collections.emptyMap();
            }
            SimpleJson p = new SimpleJson(text);
            Object val = p.parseValue();
            p.skipWs();
            return val;
        }

        private Object parseValue() {
            skipWs();
            if (pos >= src.length()) return null;
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't' -> { pos += 4; yield Boolean.TRUE; }
                case 'f' -> { pos += 5; yield Boolean.FALSE; }
                case 'n' -> { pos += 4; yield null; }
                default -> parseNumber();
            };
        }

        private Map<String, Object> parseObject() {
            Map<String, Object> map = new LinkedHashMap<>();
            pos++;
            skipWs();
            if (pos < src.length() && src.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (pos < src.length()) {
                skipWs();
                String key = parseString();
                skipWs();
                if (pos < src.length() && src.charAt(pos) == ':') pos++;
                Object val = parseValue();
                map.put(key, val);
                skipWs();
                if (pos < src.length() && src.charAt(pos) == ',') {
                    pos++;
                } else {
                    if (pos < src.length() && src.charAt(pos) == '}') pos++;
                    break;
                }
            }
            return map;
        }

        private List<Object> parseArray() {
            List<Object> list = new ArrayList<>();
            pos++;
            skipWs();
            if (pos < src.length() && src.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (pos < src.length()) {
                list.add(parseValue());
                skipWs();
                if (pos < src.length() && src.charAt(pos) == ',') {
                    pos++;
                } else {
                    if (pos < src.length() && src.charAt(pos) == ']') pos++;
                    break;
                }
            }
            return list;
        }

        private String parseString() {
            StringBuilder sb = new StringBuilder();
            pos++;
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') break;
                if (c == '\\' && pos < src.length()) {
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> sb.append(esc);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            String hex = src.substring(pos, Math.min(pos + 4, src.length()));
                            sb.append((char) Integer.parseInt(hex, 16));
                            pos += 4;
                        }
                        default -> sb.append(esc);
                    }
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }

        private Number parseNumber() {
            int start = pos;
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if ((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
                    pos++;
                } else {
                    break;
                }
            }
            String num = src.substring(start, pos);
            if (num.contains(".") || num.contains("e") || num.contains("E")) {
                return Double.parseDouble(num);
            }
            return Long.parseLong(num);
        }

        private void skipWs() {
            while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) {
                pos++;
            }
        }
    }
}

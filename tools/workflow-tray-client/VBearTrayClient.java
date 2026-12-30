import javax.swing.JCheckBoxMenuItem;
import javax.swing.JDialog;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BaseMultiResolutionImage;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.Reader;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * VBear-Docs Desktop System-Tray Pending Workflow Client (Pure JDK 21+, zero external dependencies).
 * <p>
 * Polls {@code GET /api/route/pending_count?username=<employeeId>} on trusted intranet networks,
 * switches between a calm idle VBear tray icon (0 pending) and a front-facing waving animated
 * VBear tray icon (&gt; 0 pending, borderless light rounded backing, no red dot), shows own &amp; delegated
 * counts on hover (127-char Windows tooltip safe), pops anti-spam balloon alerts only on count
 * increases, and provides a UTF-8 Swing right-click menu with hot-reloaded {@code menu.txt} links
 * and admin-free Windows auto-start support.
 */
public class VBearTrayClient {

    public static final int DEFAULT_INTERVAL_SECONDS = 60;
    public static final int MIN_INTERVAL_SECONDS = 15;
    public static final int MAX_INTERVAL_SECONDS = 3600;
    public static final int MAX_WINDOWS_TOOLTIP_CHARS = 127;
    public static final int ANIMATION_FRAME_INTERVAL_MS = 500;
    public static final int CLIMBING_FRAME_COUNT = 4;
    private static final String DEFAULT_SERVER_URL = "http://localhost:8080";
    private static final String REG_RUN_KEY = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run";

    // --- Configuration ---

    public static final class ClientConfig {
        public final String serverUrl;
        public final String username;
        public final int intervalSeconds;
        public final boolean animateClimbing;
        public final Path configPath;
        public final Path menuPath;
        public final String language;

        public ClientConfig(String serverUrl, String username, int intervalSeconds,
                            boolean animateClimbing, Path configPath, Path menuPath, String language) {
            this.serverUrl = serverUrl;
            this.username = username;
            this.intervalSeconds = intervalSeconds;
            this.animateClimbing = animateClimbing;
            this.configPath = configPath;
            this.menuPath = menuPath;
            this.language = language;
        }

        public URI workflowCenterUri() {
            return URI.create(serverUrl + "/#/workflow");
        }
    }

    public static final class MenuEntry {
        public final String label;
        public final URI uri;

        public MenuEntry(String label, URI uri) {
            this.label = label;
            this.uri = uri;
        }
    }

    public static final class DelegationCount {
        public final String username;
        public final String name;
        public final long pendingCount;

        public DelegationCount(String username, String name, long pendingCount) {
            this.username = username;
            this.name = name;
            this.pendingCount = pendingCount;
        }

        public String displayLabel() {
            return (name != null && !name.isBlank()) ? name.trim() : username;
        }
    }

    public enum PollStatus {
        OK,
        NOT_FOUND,
        FORBIDDEN,
        OFFLINE
    }

    public static final class PendingSnapshot {
        public final PollStatus status;
        public final String username;
        public final String name;
        public final long selfPendingCount;
        public final long delegatedPendingCount;
        public final long totalPendingCount;
        public final List<DelegationCount> delegations;
        public final String errorDetail;

        public PendingSnapshot(PollStatus status, String username, String name,
                               long selfPendingCount, long delegatedPendingCount, long totalPendingCount,
                               List<DelegationCount> delegations, String errorDetail) {
            this.status = status;
            this.username = username;
            this.name = name;
            this.selfPendingCount = Math.max(0L, selfPendingCount);
            this.delegatedPendingCount = Math.max(0L, delegatedPendingCount);
            this.totalPendingCount = Math.max(0L, totalPendingCount);
            this.delegations = delegations != null
                    ? Collections.unmodifiableList(new ArrayList<>(delegations))
                    : Collections.emptyList();
            this.errorDetail = errorDetail;
        }

        public static PendingSnapshot failure(PollStatus status, String username, String detail) {
            return new PendingSnapshot(status, username, "", 0L, 0L, 0L, Collections.emptyList(), detail);
        }

        public List<DelegationCount> activeNonZeroDelegations() {
            List<DelegationCount> out = new ArrayList<>();
            for (DelegationCount d : delegations) {
                if (d.pendingCount > 0) {
                    out.add(d);
                }
            }
            return out;
        }
    }

    // --- Localized UI Labels ---

    public static final class Labels {
        public final String appName = "VBear";
        public final String noPending;
        public final String selfLabel;
        public final String delegatePrefix;
        public final String offlineTooltip;
        public final String notFoundTooltip;
        public final String forbiddenTooltip;
        public final String menuSelfFmt;
        public final String menuDelegateFmt;
        public final String menuRefresh;
        public final String menuAutoStart;
        public final String menuExit;
        public final String balloonTitle;
        public final String moreSummaryFmt;
        public final String countUnit;

        private Labels(String noPending, String selfLabel, String delegatePrefix,
                       String offlineTooltip, String notFoundTooltip, String forbiddenTooltip,
                       String menuSelfFmt, String menuDelegateFmt, String menuRefresh,
                       String menuAutoStart, String menuExit, String balloonTitle,
                       String moreSummaryFmt, String countUnit) {
            this.noPending = noPending;
            this.selfLabel = selfLabel;
            this.delegatePrefix = delegatePrefix;
            this.offlineTooltip = offlineTooltip;
            this.notFoundTooltip = notFoundTooltip;
            this.forbiddenTooltip = forbiddenTooltip;
            this.menuSelfFmt = menuSelfFmt;
            this.menuDelegateFmt = menuDelegateFmt;
            this.menuRefresh = menuRefresh;
            this.menuAutoStart = menuAutoStart;
            this.menuExit = menuExit;
            this.balloonTitle = balloonTitle;
            this.moreSummaryFmt = moreSummaryFmt;
            this.countUnit = countUnit;
        }

        public static Labels forLanguage(String lang) {
            String l = lang == null ? "" : lang.trim().toLowerCase(Locale.ROOT).replace('-', '_');
            if (l.isEmpty() || "auto".equals(l)) {
                Locale def = Locale.getDefault();
                String tag = def.toLanguageTag().toLowerCase(Locale.ROOT);
                if (tag.startsWith("zh-hant") || tag.contains("-tw") || tag.contains("-hk") || tag.contains("-mo")) {
                    l = "zh_tw";
                } else if (tag.startsWith("zh")) {
                    l = "zh_cn";
                } else if (tag.startsWith("ja")) {
                    l = "ja";
                } else if (tag.startsWith("vi")) {
                    l = "vi";
                } else {
                    l = "en";
                }
            }
            return switch (l) {
                case "zh_tw", "zh_hant", "chi_tra" -> new Labels(
                        "目前無待簽核案件",
                        "自己",
                        "代理 ",
                        "無法連線至伺服器（自動重試中）",
                        "找不到工號或帳號已停用",
                        "此電腦 IP 未獲內網查詢授權",
                        "VBear 待簽核（自己：%d）",
                        "代理 %s（%d 件）",
                        "立即重新整理",
                        "開機自動啟動",
                        "結束",
                        "VBear 待簽核提醒",
                        "...等共 %d 人（%d 件）",
                        "件"
                );
                case "zh_cn", "zh_hans", "chi_sim" -> new Labels(
                        "当前无待签核案件",
                        "自己",
                        "代理 ",
                        "无法连接至服务器（自动重试中）",
                        "找不到工号或账号已停用",
                        "此电脑 IP 未获内网查询授权",
                        "VBear 待签核（自己：%d）",
                        "代理 %s（%d 件）",
                        "立即刷新",
                        "开机自动启动",
                        "退出",
                        "VBear 待签核提醒",
                        "...等共 %d 人（%d 件）",
                        "件"
                );
                case "ja", "jpn" -> new Labels(
                        "承認待ち案件はありません",
                        "自分",
                        "代理 ",
                        "サーバーに接続できません（自動再試行中）",
                        "社員番号が見つからないか無効です",
                        "このIPは社内照会が許可されていません",
                        "VBear 承認待ち（自分：%d）",
                        "代理 %s（%d 件）",
                        "今すぐ更新",
                        "サインイン時に自動起動",
                        "終了",
                        "VBear 承認待ち通知",
                        "...他 %d 名（計 %d 件）",
                        "件"
                );
                case "vi", "vie" -> new Labels(
                        "Không có quy trình chờ duyệt",
                        "Cá nhân",
                        "Ủy quyền ",
                        "Không thể kết nối máy chủ (đang thử lại)",
                        "Không tìm thấy mã nhân viên hoặc đã khóa",
                        "IP này chưa được cấp quyền tra cứu nội bộ",
                        "VBear Chờ duyệt (Cá nhân: %d)",
                        "Ủy quyền %s (%d)",
                        "Làm mới ngay",
                        "Tự khởi động cùng Windows",
                        "Thoát",
                        "Thông báo chờ duyệt VBear",
                        "...còn %d người (%d)",
                        ""
                );
                default -> new Labels(
                        "No pending workflows",
                        "Self",
                        "Delegated ",
                        "Server unreachable (retrying...)",
                        "Employee ID not found or disabled",
                        "IP not allowlisted for intranet query",
                        "VBear Pending (Self: %d)",
                        "Delegated %s (%d)",
                        "Refresh Now",
                        "Start on Windows Login",
                        "Exit",
                        "VBear Pending Workflows",
                        "...+%d more (%d)",
                        ""
                );
            };
        }
    }

    // --- Anti-Spam Notification State Tracker ---

    public static final class NotificationTracker {
        private boolean hasSucceededOnce = false;
        private long lastSelfCount = 0L;
        private Map<String, Long> lastDelegationCounts = Collections.emptyMap();

        public synchronized boolean shouldNotifyAndRecord(PendingSnapshot snapshot) {
            if (snapshot == null || snapshot.status != PollStatus.OK) {
                return false;
            }
            boolean notify;
            if (!hasSucceededOnce) {
                notify = snapshot.totalPendingCount > 0;
            } else {
                notify = snapshot.selfPendingCount > lastSelfCount;
                if (!notify) {
                    for (DelegationCount d : snapshot.delegations) {
                        long prev = lastDelegationCounts.getOrDefault(d.username, 0L);
                        if (d.pendingCount > prev) {
                            notify = true;
                            break;
                        }
                    }
                }
            }
            hasSucceededOnce = true;
            lastSelfCount = snapshot.selfPendingCount;
            Map<String, Long> nextMap = new LinkedHashMap<>();
            for (DelegationCount d : snapshot.delegations) {
                nextMap.put(d.username, d.pendingCount);
            }
            lastDelegationCounts = nextMap;
            return notify;
        }
    }

    // --- Hot-Reloading menu.txt Loader ---

    public static final class MenuFileLoader {
        private final Path menuPath;
        private final String username;
        private boolean loadedOnce = false;
        private boolean lastExisted = false;
        private long lastMtime = -1L;
        private long lastSize = -1L;
        private List<MenuEntry> cached = Collections.emptyList();

        public MenuFileLoader(Path menuPath, String username) {
            this.menuPath = menuPath;
            this.username = username;
        }

        public synchronized List<MenuEntry> getEntriesHotReload() {
            boolean exists = Files.exists(menuPath) && Files.isRegularFile(menuPath);
            if (!exists) {
                if (!loadedOnce || lastExisted) {
                    cached = Collections.emptyList();
                    lastExisted = false;
                    lastMtime = -1L;
                    lastSize = -1L;
                    loadedOnce = true;
                }
                return cached;
            }
            try {
                long mtime = Files.getLastModifiedTime(menuPath).toMillis();
                long size = Files.size(menuPath);
                if (!loadedOnce || !lastExisted || mtime != lastMtime || size != lastSize) {
                    String content = Files.readString(menuPath, StandardCharsets.UTF_8);
                    cached = Collections.unmodifiableList(parseMenuContent(content, username));
                    lastExisted = true;
                    lastMtime = mtime;
                    lastSize = size;
                    loadedOnce = true;
                }
            } catch (IOException e) {
                System.err.println("[VBearTray] Failed to read menu file: " + e.getMessage());
            }
            return cached;
        }
    }

    // --- Single-Instance Per-User Lock ---

    public static final class SingleInstanceLock implements AutoCloseable {
        private final FileChannel channel;
        private final FileLock lock;

        private SingleInstanceLock(FileChannel channel, FileLock lock) {
            this.channel = channel;
            this.lock = lock;
        }

        public static SingleInstanceLock tryAcquire(Path lockDir, String username) {
            try {
                Path normalizedDir = lockDir.toAbsolutePath().normalize();
                Files.createDirectories(normalizedDir);
                Path lockFile = normalizedDir.resolve("vbear-tray-" + sanitizeIdentifier(username) + ".lock").normalize();
                if (!lockFile.startsWith(normalizedDir)) {
                    return null;
                }
                FileChannel ch = FileChannel.open(lockFile,
                        StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                try {
                    FileLock fl = ch.tryLock();
                    if (fl == null) {
                        ch.close();
                        return null;
                    }
                    return new SingleInstanceLock(ch, fl);
                } catch (OverlappingFileLockException e) {
                    ch.close();
                    return null;
                }
            } catch (IOException e) {
                System.err.println("[VBearTray] Lock acquisition warning: " + e.getMessage());
                return null;
            }
        }

        @Override
        public void close() {
            try {
                if (lock != null && lock.isValid()) {
                    lock.release();
                }
            } catch (IOException ignored) {
            }
            try {
                if (channel != null && channel.isOpen()) {
                    channel.close();
                }
            } catch (IOException ignored) {
            }
        }
    }

    // --- Pure JDK 21 Static Helpers (Testable in Headless Mode) ---

    public static ClientConfig resolveConfig(String[] args, Path baseDir, String fallbackOsUser) {
        String cliUser = null;
        String cliUrl = null;
        Integer cliInterval = null;
        Boolean cliAnimate = null;
        Path cliConfigPath = null;
        Path cliMenuPath = null;
        String cliLang = null;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg == null) {
                continue;
            }
            switch (arg) {
                case "--user", "-u" -> {
                    if (i + 1 < args.length) {
                        cliUser = args[++i];
                    }
                }
                case "--url" -> {
                    if (i + 1 < args.length) {
                        cliUrl = args[++i];
                    }
                }
                case "--interval", "-i" -> {
                    if (i + 1 < args.length) {
                        cliInterval = parseIntOrNull(args[++i]);
                    }
                }
                case "--config", "-c" -> {
                    if (i + 1 < args.length) {
                        cliConfigPath = Paths.get(args[++i]).toAbsolutePath().normalize();
                    }
                }
                case "--menu", "-m" -> {
                    if (i + 1 < args.length) {
                        cliMenuPath = Paths.get(args[++i]).toAbsolutePath().normalize();
                    }
                }
                case "--lang" -> {
                    if (i + 1 < args.length) {
                        cliLang = args[++i];
                    }
                }
                case "--no-animate" -> cliAnimate = Boolean.FALSE;
                default -> {
                    if (!arg.startsWith("-") && cliUser == null) {
                        cliUser = arg;
                    }
                }
            }
        }

        Path resolvedConfigPath = cliConfigPath != null
                ? cliConfigPath
                : baseDir.resolve("config.properties").toAbsolutePath().normalize();
        Path configDir = resolvedConfigPath.getParent() != null ? resolvedConfigPath.getParent() : baseDir;
        Path resolvedMenuPath = cliMenuPath != null
                ? cliMenuPath
                : configDir.resolve("menu.txt").toAbsolutePath().normalize();

        Properties props = new Properties();
        if (Files.exists(resolvedConfigPath) && Files.isRegularFile(resolvedConfigPath)) {
            try (Reader reader = Files.newBufferedReader(resolvedConfigPath, StandardCharsets.UTF_8)) {
                props.load(reader);
            } catch (IOException e) {
                System.err.println("[VBearTray] Warning reading config.properties: " + e.getMessage());
            }
        }

        String rawUrl = firstNonBlank(cliUrl, props.getProperty("server.url"), DEFAULT_SERVER_URL);
        String serverUrl = normalizeHttpBaseUrl(rawUrl);

        String rawUser = firstNonBlank(cliUser, props.getProperty("username"), fallbackOsUser);
        String username = sanitizeUsername(rawUser);
        if (username.isEmpty()) {
            throw new IllegalArgumentException("Employee ID (--user / username / %USERNAME%) could not be resolved");
        }

        int interval = cliInterval != null
                ? cliInterval
                : Objects.requireNonNullElse(parseIntOrNull(props.getProperty("poll.interval.seconds")), DEFAULT_INTERVAL_SECONDS);
        interval = Math.max(MIN_INTERVAL_SECONDS, Math.min(MAX_INTERVAL_SECONDS, interval));

        String animateProp = firstNonBlank(
                props.getProperty("animate.waving"),
                props.getProperty("animate.climbing"),
                "true");
        boolean animate = cliAnimate != null
                ? cliAnimate
                : !"false".equalsIgnoreCase(animateProp);

        String lang = firstNonBlank(cliLang, props.getProperty("language"), "auto");

        return new ClientConfig(serverUrl, username, interval, animate, resolvedConfigPath, resolvedMenuPath, lang);
    }

    public static List<MenuEntry> parseMenuContent(String content, String username) {
        if (content == null || content.isEmpty()) {
            return Collections.emptyList();
        }
        String normalized = content.startsWith("\uFEFF") ? content.substring(1) : content;
        String encodedUser = URLEncoder.encode(username == null ? "" : username, StandardCharsets.UTF_8)
                .replace("+", "%20");
        List<MenuEntry> entries = new ArrayList<>();
        String[] lines = normalized.split("\\r?\\n");
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int eqIdx = line.indexOf('=');
            if (eqIdx <= 0 || eqIdx >= line.length() - 1) {
                continue;
            }
            String label = line.substring(0, eqIdx).trim();
            String rawUrl = line.substring(eqIdx + 1).trim();
            if (label.isEmpty() || rawUrl.isEmpty()) {
                continue;
            }
            String expanded = rawUrl.replace("{username}", encodedUser);
            URI safeUri = parseSafeHttpUri(expanded);
            if (safeUri != null) {
                entries.add(new MenuEntry(label, safeUri));
            }
        }
        return entries;
    }

    public static URI parseSafeHttpUri(String rawUrl) {
        if (rawUrl == null) {
            return null;
        }
        String s = rawUrl.trim();
        if (s.isEmpty() || containsControlChars(s)) {
            return null;
        }
        try {
            URI uri = new URI(s);
            String scheme = uri.getScheme();
            if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
                return null;
            }
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                return null;
            }
            return uri;
        } catch (URISyntaxException e) {
            return null;
        }
    }

    public static String normalizeHttpBaseUrl(String rawUrl) {
        URI uri = parseSafeHttpUri(rawUrl);
        if (uri == null) {
            throw new IllegalArgumentException("server.url must be a valid http:// or https:// URL: " + rawUrl);
        }
        String s = uri.toString();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    public static String formatTooltip(PendingSnapshot snapshot, String username, Labels labels) {
        String header = labels.appName + " (" + username + ")";
        if (snapshot == null || snapshot.status == PollStatus.OFFLINE) {
            return truncateTooltip(header + "\n" + labels.offlineTooltip);
        }
        if (snapshot.status == PollStatus.NOT_FOUND) {
            return truncateTooltip(header + "\n" + labels.notFoundTooltip);
        }
        if (snapshot.status == PollStatus.FORBIDDEN) {
            return truncateTooltip(header + "\n" + labels.forbiddenTooltip);
        }
        if (snapshot.totalPendingCount <= 0) {
            return truncateTooltip(header + "\n" + labels.noPending);
        }

        StringBuilder sb = new StringBuilder();
        sb.append(header).append('\n').append(labels.selfLabel).append("：").append(snapshot.selfPendingCount);

        List<DelegationCount> active = snapshot.activeNonZeroDelegations();
        for (int i = 0; i < active.size(); i++) {
            DelegationCount d = active.get(i);
            String line = "\n" + labels.delegatePrefix + d.displayLabel() + "：" + d.pendingCount;
            int remainingAfterThis = active.size() - (i + 1);
            if (remainingAfterThis == 0) {
                if (sb.length() + line.length() <= MAX_WINDOWS_TOOLTIP_CHARS) {
                    sb.append(line);
                    break;
                }
            } else {
                long remSum = sumPending(active, i + 1);
                String futureSummary = "\n" + String.format(labels.moreSummaryFmt, remainingAfterThis, remSum);
                if (sb.length() + line.length() + futureSummary.length() <= MAX_WINDOWS_TOOLTIP_CHARS) {
                    sb.append(line);
                    continue;
                }
            }
            // Summarize remaining delegators from index i onwards within 127-char limit
            int remPeople = active.size() - i;
            long remSum = sumPending(active, i);
            String summary = "\n" + String.format(labels.moreSummaryFmt, remPeople, remSum);
            if (sb.length() + summary.length() <= MAX_WINDOWS_TOOLTIP_CHARS) {
                sb.append(summary);
            }
            break;
        }
        return truncateTooltip(sb.toString());
    }

    public static String formatBalloonBody(PendingSnapshot snapshot, Labels labels) {
        StringBuilder sb = new StringBuilder();
        sb.append(labels.selfLabel).append("：").append(snapshot.selfPendingCount);
        if (!labels.countUnit.isEmpty()) {
            sb.append(' ').append(labels.countUnit);
        }
        List<DelegationCount> active = snapshot.activeNonZeroDelegations();
        int limit = Math.min(active.size(), 4);
        for (int i = 0; i < limit; i++) {
            DelegationCount d = active.get(i);
            sb.append('\n').append(labels.delegatePrefix).append(d.displayLabel())
                    .append("：").append(d.pendingCount);
            if (!labels.countUnit.isEmpty()) {
                sb.append(' ').append(labels.countUnit);
            }
        }
        if (active.size() > limit) {
            int rem = active.size() - limit;
            long remSum = sumPending(active, limit);
            sb.append('\n').append(String.format(labels.moreSummaryFmt, rem, remSum));
        }
        return sb.toString();
    }

    private static long sumPending(List<DelegationCount> list, int fromIndex) {
        long sum = 0L;
        for (int i = fromIndex; i < list.size(); i++) {
            sum += list.get(i).pendingCount;
        }
        return sum;
    }

    private static String truncateTooltip(String text) {
        if (text == null) {
            return "";
        }
        if (text.length() <= MAX_WINDOWS_TOOLTIP_CHARS) {
            return text;
        }
        return text.substring(0, MAX_WINDOWS_TOOLTIP_CHARS - 3) + "...";
    }

    // --- HTTP Polling & Minimal JSON Parser ---

    public static PendingSnapshot fetchPendingCount(HttpClient httpClient, ClientConfig config) {
        String encodedUser = URLEncoder.encode(config.username, StandardCharsets.UTF_8);
        URI endpoint = URI.create(config.serverUrl + "/api/route/pending_count?username=" + encodedUser);
        HttpRequest req = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(10))
                .header("Accept", "application/json")
                .GET()
                .build();
        try {
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int code = resp.statusCode();
            if (code == 200) {
                return parsePendingSnapshotJson(resp.body(), config.username);
            }
            if (code == 404) {
                return PendingSnapshot.failure(PollStatus.NOT_FOUND, config.username, "HTTP 404");
            }
            if (code == 403 || code == 401) {
                return PendingSnapshot.failure(PollStatus.FORBIDDEN, config.username, "HTTP " + code);
            }
            return PendingSnapshot.failure(PollStatus.OFFLINE, config.username, "HTTP " + code);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return PendingSnapshot.failure(PollStatus.OFFLINE, config.username, "Interrupted");
        } catch (Exception e) {
            return PendingSnapshot.failure(PollStatus.OFFLINE, config.username, e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    public static PendingSnapshot parsePendingSnapshotJson(String json, String fallbackUsername) {
        try {
            Object parsed = new SimpleJsonParser(json).parseValue();
            if (!(parsed instanceof Map<?, ?> map)) {
                return PendingSnapshot.failure(PollStatus.OFFLINE, fallbackUsername, "Invalid JSON root");
            }
            String user = asString(map.get("username"), fallbackUsername);
            String name = asString(map.get("name"), "");
            long selfCount = asLong(map.get("pending_count"), 0L);
            long delCount = asLong(map.get("delegated_pending_count"), 0L);
            long totalCount = map.containsKey("total_pending_count")
                    ? asLong(map.get("total_pending_count"), selfCount + delCount)
                    : (selfCount + delCount);
            List<DelegationCount> delegations = new ArrayList<>();
            Object rawDels = map.get("delegations");
            if (rawDels instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof Map<?, ?> dm) {
                        String du = asString(dm.get("username"), "");
                        String dn = asString(dm.get("name"), "");
                        long dc = asLong(dm.get("pending_count"), 0L);
                        if (!du.isEmpty()) {
                            delegations.add(new DelegationCount(du, dn, dc));
                        }
                    }
                }
            }
            return new PendingSnapshot(PollStatus.OK, user, name, selfCount, delCount, totalCount, delegations, null);
        } catch (Exception e) {
            return PendingSnapshot.failure(PollStatus.OFFLINE, fallbackUsername, "JSON parse error: " + e.getMessage());
        }
    }

    // --- High-DPI VBear Icon Renderer (Idle Calm VBear, 4-Frame Waving VBear, Offline VBear) ---

    public static Image createIdleIcon() {
        return buildMultiRes(VBearTrayClient::renderIdleBear);
    }

    public static Image[] createClimbingIconFrames() {
        Image[] frames = new Image[CLIMBING_FRAME_COUNT];
        for (int f = 0; f < CLIMBING_FRAME_COUNT; f++) {
            final int frameIndex = f;
            frames[f] = buildMultiRes(size -> renderClimbingBear(size, frameIndex));
        }
        return frames;
    }

    public static Image createOfflineIcon() {
        return buildMultiRes(VBearTrayClient::renderOfflineBear);
    }

    private interface SizeRenderer {
        BufferedImage render(int size);
    }

    private static Image buildMultiRes(SizeRenderer renderer) {
        int[] sizes = { 16, 20, 24, 32, 48, 64 };
        Image[] variants = new Image[sizes.length];
        for (int i = 0; i < sizes.length; i++) {
            variants[i] = renderer.render(sizes[i]);
        }
        return new BaseMultiResolutionImage(variants);
    }

    private static BufferedImage renderAtHiResAndScale(int targetSize, java.util.function.Consumer<Graphics2D> painter) {
        int canvas = 64;
        BufferedImage hi = new BufferedImage(canvas, canvas, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = hi.createGraphics();
        configureQuality(g);
        painter.accept(g);
        g.dispose();

        if (targetSize == canvas) {
            return hi;
        }
        BufferedImage scaled = new BufferedImage(targetSize, targetSize, BufferedImage.TYPE_INT_ARGB);
        Graphics2D gs = scaled.createGraphics();
        configureQuality(gs);
        gs.drawImage(hi, 0, 0, targetSize, targetSize, null);
        gs.dispose();
        return scaled;
    }

    private static void configureQuality(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
    }

    /**
     * Idle VBear (0 pending): maximum edge-to-edge front-facing Formosa black bear with bold gold glasses
     * and white V chest mark on a borderless light backing.
     */
    public static BufferedImage renderIdleBear(int size) {
        return renderAtHiResAndScale(size, g -> {
            // Maximum-area borderless rounded light backing (8px radius = crisp 2px at 16x16)
            RoundRectangle2D.Double bgShape = new RoundRectangle2D.Double(0, 0, 64, 64, 8, 8);
            g.setColor(new Color(0xF1, 0xF5, 0xF9));
            g.fill(bgShape);
            java.awt.Shape prevClip = g.getClip();
            g.setClip(bgShape);

            Color fur = new Color(0x14, 0x1A, 0x20);

            // Edge-to-edge shoulders / torso
            g.setColor(fur);
            g.fill(new Ellipse2D.Double(-4, 36, 72, 42));

            // Giant white V chest mark
            g.setColor(Color.WHITE);
            g.setStroke(new BasicStroke(6.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            Path2D.Double vMark = new Path2D.Double();
            vMark.moveTo(16, 47);
            vMark.lineTo(32, 60);
            vMark.lineTo(48, 47);
            g.draw(vMark);

            // Giant ears touching top edge
            g.setColor(fur);
            g.fill(new Ellipse2D.Double(1, 0, 21, 21));
            g.fill(new Ellipse2D.Double(42, 0, 21, 21));

            // Giant head filling almost entire width
            g.fill(new Ellipse2D.Double(4, 5, 56, 46));

            // Bright white muzzle + dark nose
            g.setColor(Color.WHITE);
            g.fill(new Ellipse2D.Double(18, 27, 28, 20));
            g.setColor(fur);
            g.fill(new Ellipse2D.Double(26.5, 29.5, 11, 7));

            // Clean cute eyes (no glasses, super readable at 16x16)
            g.setColor(Color.WHITE);
            g.fill(new Ellipse2D.Double(17.5, 16.5, 8.5, 8.5));
            g.fill(new Ellipse2D.Double(38.0, 16.5, 8.5, 8.5));
            g.setColor(fur);
            g.fill(new Ellipse2D.Double(20.0, 18.8, 4.5, 4.5));
            g.fill(new Ellipse2D.Double(40.5, 18.8, 4.5, 4.5));

            g.setClip(prevClip);
        });
    }

    /**
     * Active VBear (> 0 pending): borderless front-facing 4-frame animated Formosa black bear
     * waving its entire right arm & paw clearly against open light space (no ladder, no border, no glasses).
     */
    public static BufferedImage renderClimbingBear(int size, int frame) {
        final int f = Math.floorMod(frame, CLIMBING_FRAME_COUNT);
        return renderAtHiResAndScale(size, g -> {
            // Maximum-area borderless soft warm-white rounded backing
            RoundRectangle2D.Double bgShape = new RoundRectangle2D.Double(0, 0, 64, 64, 8, 8);
            g.setColor(new Color(0xFF, 0xFB, 0xEB));
            g.fill(bgShape);
            java.awt.Shape prevClip = g.getClip();
            g.setClip(bgShape);

            Color fur = new Color(0x14, 0x1A, 0x20);
            Color pawPad = new Color(0xFB, 0xBF, 0x24);
            Color waveAccent = new Color(0xEA, 0x58, 0x0C);

            // Place the bear firmly on the left (x = 0..42) so the entire right zone (x = 42..64)
            // is wide-open light background where the full waving arm & paw stay 100% separated from the head!
            double bobY = (f == 2) ? -1.5 : (f == 0 ? 1.0 : 0.0);

            // Full arm big waving swing (clearly visible whole arm + paw at 16x16!)
            // Shoulder anchor at (32, 46):
            //   F0: arm angled out-down (55, 42)
            //   F1: arm extended horizontally right (57, 29)
            //   F2: arm raised high-right waving! (54, 14)
            //   F3: arm mid-swing back (57, 29)
            double shoulderX = 33.0;
            double shoulderY = 46.0 + bobY;
            double pawX = switch (f) {
                case 0 -> 54.0;
                case 1 -> 56.0;
                case 2 -> 53.5;
                default -> 56.0;
            };
            double pawY = switch (f) {
                case 0 -> 40.0;
                case 1 -> 26.5;
                case 2 -> 13.5;
                default -> 26.5;
            };

            // Draw the WHOLE waving arm first with a crisp white separation halo so it never merges with the head
            g.setColor(new Color(0xFF, 0xFB, 0xEB));
            g.setStroke(new BasicStroke(14.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(new java.awt.geom.Line2D.Double(shoulderX, shoulderY, pawX, pawY));

            // Full dark bear arm (clear, chunky, unmistakable silhouette!)
            g.setColor(fur);
            g.setStroke(new BasicStroke(9.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(new java.awt.geom.Line2D.Double(shoulderX, shoulderY, pawX, pawY));

            // Bear body / torso (left-anchored, full height)
            g.setColor(fur);
            g.fill(new Ellipse2D.Double(-4, 38 + bobY, 48, 36));

            // Signature white V chest mark
            g.setColor(Color.WHITE);
            g.setStroke(new BasicStroke(4.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            Path2D.Double vMark = new Path2D.Double();
            vMark.moveTo(9, 48 + bobY);
            vMark.lineTo(20, 59 + bobY);
            vMark.lineTo(31, 48 + bobY);
            g.draw(vMark);

            // Round ears (left-aligned, leaving wide open space on right for the waving arm!)
            g.setColor(fur);
            g.fill(new Ellipse2D.Double(1, 4 + bobY, 15, 15));
            g.fill(new Ellipse2D.Double(25, 4 + bobY, 15, 15));

            // Front-facing bear head
            g.fill(new Ellipse2D.Double(3, 9 + bobY, 36, 34));

            // Bright white muzzle + dark nose
            g.setColor(Color.WHITE);
            g.fill(new Ellipse2D.Double(11, 26 + bobY, 20, 15));
            g.setColor(fur);
            g.fill(new Ellipse2D.Double(16.8, 28.5 + bobY, 8.4, 5.5));

            // Clean bright eyes (no glasses)
            g.setColor(Color.WHITE);
            g.fill(new Ellipse2D.Double(10.5, 17.5 + bobY, 7.2, 7.2));
            g.fill(new Ellipse2D.Double(24.5, 17.5 + bobY, 7.2, 7.2));
            g.setColor(fur);
            g.fill(new Ellipse2D.Double(12.5, 19.3 + bobY, 3.6, 3.6));
            g.fill(new Ellipse2D.Double(26.5, 19.3 + bobY, 3.6, 3.6));

            // Big distinct open paw at the end of the arm + warm golden paw pad
            g.setColor(fur);
            g.fill(new Ellipse2D.Double(pawX - 7.8, pawY - 7.8, 15.6, 15.6));
            g.setColor(pawPad);
            g.fill(new Ellipse2D.Double(pawX - 4.0, pawY - 3.6, 8.0, 7.4));

            // Motion arc above paw when waving high
            if (f == 2) {
                g.setColor(waveAccent);
                g.setStroke(new BasicStroke(3.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Arc2D.Double(43.0, 2.0, 18.0, 16.0, 20, 95, Arc2D.OPEN));
            } else if (f == 1 || f == 3) {
                g.setColor(waveAccent);
                g.setStroke(new BasicStroke(2.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Arc2D.Double(48.0, 12.0, 14.0, 14.0, 10, 75, Arc2D.OPEN));
            }

            g.setClip(prevClip);
        });
    }

    /**
     * Offline / unreachable state: maximum edge-to-edge dimmed grayscale VBear with crisp "?" badge.
     */
    public static BufferedImage renderOfflineBear(int size) {
        return renderAtHiResAndScale(size, g -> {
            RoundRectangle2D.Double bgShape = new RoundRectangle2D.Double(0, 0, 64, 64, 8, 8);
            g.setColor(new Color(0xE2, 0xE8, 0xF0));
            g.fill(bgShape);
            java.awt.Shape prevClip = g.getClip();
            g.setClip(bgShape);

            Color gray = new Color(0x64, 0x74, 0x8B);
            g.setColor(gray);
            g.fill(new Ellipse2D.Double(-4, 36, 72, 42));
            g.fill(new Ellipse2D.Double(1, 0, 21, 21));
            g.fill(new Ellipse2D.Double(42, 0, 21, 21));
            g.fill(new Ellipse2D.Double(4, 5, 56, 46));

            g.setColor(Color.WHITE);
            g.fill(new Ellipse2D.Double(18, 27, 28, 20));
            g.fill(new Ellipse2D.Double(17.5, 16.5, 8.0, 8.0));
            g.fill(new Ellipse2D.Double(38.0, 16.5, 8.0, 8.0));
            g.setColor(gray);
            g.fill(new Ellipse2D.Double(20.0, 18.8, 4.0, 4.0));
            g.fill(new Ellipse2D.Double(40.5, 18.8, 4.0, 4.0));

            // Crisp "?" badge bottom-right
            g.setColor(new Color(0x47, 0x55, 0x69));
            g.fill(new Ellipse2D.Double(35, 34, 28, 28));
            g.setColor(Color.WHITE);
            g.setStroke(new BasicStroke(3.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(new Arc2D.Double(44.0, 40.0, 10, 8.5, 160, -230, Arc2D.OPEN));
            g.draw(new java.awt.geom.Line2D.Double(49.0, 48.5, 49.0, 52.5));
            g.fill(new Ellipse2D.Double(47.3, 55.5, 3.4, 3.4));

            g.setClip(prevClip);
        });
    }

    // --- Windows Admin-Free Auto-Start (HKCU\...\Run via reg.exe) ---

    public static final class WindowsAutoStart {
        public static boolean isWindows() {
            String os = System.getProperty("os.name", "");
            return os.toLowerCase(Locale.ROOT).contains("win");
        }

        public static String registryValueName(String username) {
            return "VBearTray_" + sanitizeIdentifier(username);
        }

        public static String buildLaunchCommand(ClientConfig config) {
            Path javaHome = Paths.get(System.getProperty("java.home", ""));
            Path javaw = javaHome.resolve("bin").resolve("javaw.exe");
            String javaExe = Files.exists(javaw) ? javaw.toAbsolutePath().toString() : "javaw";

            Path codePath = resolveSelfCodePath();
            StringBuilder cmd = new StringBuilder();
            cmd.append('"').append(stripQuotes(javaExe)).append('"');
            if (codePath != null && codePath.toString().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                cmd.append(" -jar \"").append(stripQuotes(codePath.toAbsolutePath().toString())).append('"');
            } else if (codePath != null) {
                cmd.append(" -cp \"").append(stripQuotes(codePath.toAbsolutePath().toString())).append("\" VBearTrayClient");
            } else {
                cmd.append(" -jar \"vbear-tray.jar\"");
            }
            cmd.append(" --user ").append(stripUnsafeCommandChars(config.username));
            cmd.append(" --interval ").append(config.intervalSeconds);
            cmd.append(" --url ").append(stripUnsafeCommandChars(config.serverUrl));
            cmd.append(" --config \"").append(stripQuotes(config.configPath.toAbsolutePath().toString())).append('"');
            cmd.append(" --menu \"").append(stripQuotes(config.menuPath.toAbsolutePath().toString())).append('"');
            if (!config.animateClimbing) {
                cmd.append(" --no-animate");
            }
            return cmd.toString();
        }

        private static String resolveRegExePath() {
            String sysRoot = System.getenv("SystemRoot");
            if (sysRoot != null && !sysRoot.isBlank()) {
                Path p = Paths.get(sysRoot, "System32", "reg.exe").normalize();
                if (Files.isRegularFile(p)) {
                    return p.toString();
                }
            }
            return "reg.exe";
        }

        public static boolean isEnabled(String username) {
            if (!isWindows()) {
                return false;
            }
            try {
                Process p = new ProcessBuilder(
                        resolveRegExePath(), "query", REG_RUN_KEY, "/v", registryValueName(username))
                        .redirectErrorStream(true)
                        .start();
                boolean finished = p.waitFor(5, TimeUnit.SECONDS);
                if (!finished) {
                    p.destroyForcibly();
                    return false;
                }
                return p.exitValue() == 0;
            } catch (Exception e) {
                return false;
            }
        }

        public static boolean setEnabled(ClientConfig config, boolean enable) {
            if (!isWindows()) {
                return false;
            }
            String valueName = registryValueName(config.username);
            String regExe = resolveRegExePath();
            try {
                ProcessBuilder pb = enable
                        ? new ProcessBuilder(regExe, "add", REG_RUN_KEY, "/v", valueName,
                                "/t", "REG_SZ", "/d", buildLaunchCommand(config), "/f")
                        : new ProcessBuilder(regExe, "delete", REG_RUN_KEY, "/v", valueName, "/f");
                Process p = pb.redirectErrorStream(true).start();
                boolean finished = p.waitFor(5, TimeUnit.SECONDS);
                if (!finished) {
                    p.destroyForcibly();
                    return false;
                }
                return p.exitValue() == 0 || !enable;
            } catch (Exception e) {
                System.err.println("[VBearTray] Auto-start update failed: " + e.getMessage());
                return false;
            }
        }

        private static String stripQuotes(String s) {
            return s == null ? "" : s.replace("\"", "").replace("\r", "").replace("\n", "");
        }

        private static String stripUnsafeCommandChars(String s) {
            return s == null ? "" : s.replaceAll("[\\r\\n\\t\"'`|&;<>^$]", "");
        }
    }

    // --- Runtime Tray Controller ---

    private final ClientConfig config;
    private final Labels labels;
    private final HttpClient httpClient;
    private final MenuFileLoader menuLoader;
    private final NotificationTracker notificationTracker = new NotificationTracker();
    private final ScheduledExecutorService poller = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "vbear-tray-poller");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean pollInFlight = new AtomicBoolean(false);

    private final Image idleIcon;
    private final Image[] climbingIcons;
    private final Image offlineIcon;

    private TrayIcon trayIcon;
    private javax.swing.Timer animationTimer;
    private int animationFrame = 0;
    private volatile PendingSnapshot latestSnapshot = null;
    private JDialog popupInvoker;
    private JPopupMenu activePopup;

    private VBearTrayClient(ClientConfig config) {
        this.config = config;
        this.labels = Labels.forLanguage(config.language);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(8))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        this.menuLoader = new MenuFileLoader(config.menuPath, config.username);
        this.idleIcon = createIdleIcon();
        this.climbingIcons = createClimbingIconFrames();
        this.offlineIcon = createOfflineIcon();
    }

    private void start(SingleInstanceLock instanceLock) throws Exception {
        if (GraphicsEnvironment.isHeadless() || !SystemTray.isSupported()) {
            throw new IllegalStateException("SystemTray is not supported in this desktop environment.");
        }
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
        }

        // Pre-load menu.txt at startup
        menuLoader.getEntriesHotReload();

        SwingUtilities.invokeAndWait(() -> {
            popupInvoker = new JDialog();
            popupInvoker.setUndecorated(true);
            popupInvoker.setType(java.awt.Window.Type.UTILITY);
            popupInvoker.setSize(0, 0);
            popupInvoker.setAlwaysOnTop(true);
            popupInvoker.addWindowFocusListener(new WindowAdapter() {
                @Override
                public void windowLostFocus(WindowEvent e) {
                    if (activePopup != null && activePopup.isVisible()) {
                        activePopup.setVisible(false);
                    }
                    popupInvoker.setVisible(false);
                }
            });

            trayIcon = new TrayIcon(idleIcon, labels.appName + " (" + config.username + ")");
            trayIcon.setImageAutoSize(true);

            // Clicking balloon notification opens Workflow Center
            trayIcon.addActionListener(e -> openUriInBrowser(config.workflowCenterUri()));

            // Left double-click opens Workflow Center; right-click opens Swing UTF-8 JPopupMenu
            trayIcon.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    if (SwingUtilities.isLeftMouseButton(e) && e.getClickCount() >= 2) {
                        openUriInBrowser(config.workflowCenterUri());
                    }
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    if (e.isPopupTrigger() || SwingUtilities.isRightMouseButton(e)) {
                        showContextMenu(e.getXOnScreen(), e.getYOnScreen(), instanceLock);
                    }
                }

                @Override
                public void mousePressed(MouseEvent e) {
                    if (e.isPopupTrigger()) {
                        showContextMenu(e.getXOnScreen(), e.getYOnScreen(), instanceLock);
                    }
                }
            });

            animationTimer = new javax.swing.Timer(ANIMATION_FRAME_INTERVAL_MS, e -> {
                animationFrame = (animationFrame + 1) % climbingIcons.length;
                trayIcon.setImage(climbingIcons[animationFrame]);
            });
            animationTimer.setRepeats(true);

            try {
                SystemTray.getSystemTray().add(trayIcon);
            } catch (Exception ex) {
                throw new RuntimeException("Failed to register system tray icon", ex);
            }
        });

        // Schedule immediate first poll + periodic polling
        poller.scheduleWithFixedDelay(this::pollOnce, 0, config.intervalSeconds, TimeUnit.SECONDS);
    }

    private void pollOnce() {
        if (!pollInFlight.compareAndSet(false, true)) {
            return;
        }
        try {
            PendingSnapshot snap = fetchPendingCount(httpClient, config);
            latestSnapshot = snap;
            boolean shouldBalloon = notificationTracker.shouldNotifyAndRecord(snap);
            SwingUtilities.invokeLater(() -> applySnapshotToTray(snap, shouldBalloon));
        } finally {
            pollInFlight.set(false);
        }
    }

    private void applySnapshotToTray(PendingSnapshot snap, boolean shouldBalloon) {
        if (trayIcon == null) {
            return;
        }
        trayIcon.setToolTip(formatTooltip(snap, config.username, labels));
        if (snap.status != PollStatus.OK) {
            stopClimbingAnimation();
            trayIcon.setImage(offlineIcon);
            return;
        }
        if (snap.totalPendingCount > 0) {
            if (config.animateClimbing) {
                if (!animationTimer.isRunning()) {
                    animationFrame = 0;
                    trayIcon.setImage(climbingIcons[0]);
                    animationTimer.start();
                }
            } else {
                stopClimbingAnimation();
                trayIcon.setImage(climbingIcons[0]);
            }
            if (shouldBalloon) {
                trayIcon.displayMessage(
                        labels.balloonTitle,
                        formatBalloonBody(snap, labels),
                        TrayIcon.MessageType.INFO);
            }
        } else {
            stopClimbingAnimation();
            trayIcon.setImage(idleIcon);
        }
    }

    private void stopClimbingAnimation() {
        if (animationTimer != null && animationTimer.isRunning()) {
            animationTimer.stop();
        }
    }

    /**
     * Builds and shows a flat UTF-8 Swing JPopupMenu (no separators, no submenus).
     * Automatically hot-reloads menu.txt if modified on disk.
     */
    private void showContextMenu(int screenX, int screenY, SingleInstanceLock instanceLock) {
        if (activePopup != null && activePopup.isVisible()) {
            activePopup.setVisible(false);
        }

        JPopupMenu menu = new JPopupMenu();
        Font menuFont = resolveUiFont();

        PendingSnapshot snap = latestSnapshot;
        long selfCount = (snap != null && snap.status == PollStatus.OK) ? snap.selfPendingCount : 0L;

        // 1. Self pending workflow shortcut
        JMenuItem selfItem = new JMenuItem(String.format(labels.menuSelfFmt, selfCount));
        selfItem.setFont(menuFont.deriveFont(Font.BOLD));
        selfItem.addActionListener(e -> openUriInBrowser(config.workflowCenterUri()));
        menu.add(selfItem);

        // 2. Active non-zero delegated workflow shortcuts
        if (snap != null && snap.status == PollStatus.OK) {
            for (DelegationCount d : snap.activeNonZeroDelegations()) {
                JMenuItem delItem = new JMenuItem(
                        String.format(labels.menuDelegateFmt, d.displayLabel(), d.pendingCount));
                delItem.setFont(menuFont);
                delItem.addActionListener(e -> openUriInBrowser(config.workflowCenterUri()));
                menu.add(delItem);
            }
        }

        // 3. Hot-reloaded custom links from menu.txt (flat, no separators, no submenus)
        List<MenuEntry> customEntries = menuLoader.getEntriesHotReload();
        for (MenuEntry entry : customEntries) {
            JMenuItem item = new JMenuItem(entry.label);
            item.setFont(menuFont);
            item.addActionListener(e -> openUriInBrowser(entry.uri));
            menu.add(item);
        }

        // 4. Immediate refresh
        JMenuItem refreshItem = new JMenuItem(labels.menuRefresh);
        refreshItem.setFont(menuFont);
        refreshItem.addActionListener(e -> poller.execute(this::pollOnce));
        menu.add(refreshItem);

        // 5. Windows admin-free auto-start toggle
        if (WindowsAutoStart.isWindows()) {
            boolean currentAutoStart = WindowsAutoStart.isEnabled(config.username);
            JCheckBoxMenuItem autoStartItem = new JCheckBoxMenuItem(labels.menuAutoStart, currentAutoStart);
            autoStartItem.setFont(menuFont);
            autoStartItem.addActionListener(e -> {
                boolean want = autoStartItem.isSelected();
                poller.execute(() -> WindowsAutoStart.setEnabled(config, want));
            });
            menu.add(autoStartItem);
        }

        // 6. Exit
        JMenuItem exitItem = new JMenuItem(labels.menuExit);
        exitItem.setFont(menuFont);
        exitItem.addActionListener(e -> shutdown(instanceLock));
        menu.add(exitItem);

        menu.addPopupMenuListener(new PopupMenuListener() {
            @Override
            public void popupMenuWillBecomeVisible(PopupMenuEvent e) {
            }

            @Override
            public void popupMenuWillBecomeInvisible(PopupMenuEvent e) {
                popupInvoker.setVisible(false);
            }

            @Override
            public void popupMenuCanceled(PopupMenuEvent e) {
                popupInvoker.setVisible(false);
            }
        });

        activePopup = menu;
        popupInvoker.setLocation(screenX, screenY);
        popupInvoker.setVisible(true);
        popupInvoker.toFront();
        popupInvoker.requestFocus();

        // Position menu above taskbar cleanly
        int menuHeight = menu.getPreferredSize().height;
        int menuWidth = menu.getPreferredSize().width;
        java.awt.Dimension screen = java.awt.Toolkit.getDefaultToolkit().getScreenSize();
        int x = Math.min(screenX, Math.max(0, screen.width - menuWidth - 8));
        int y = (screenY - menuHeight >= 0) ? (screenY - menuHeight) : Math.max(0, screen.height - menuHeight - 40);
        menu.show(popupInvoker, x - screenX, y - screenY);
    }

    private Font resolveUiFont() {
        Font base = UIManager.getFont("MenuItem.font");
        if (base != null) {
            return base.deriveFont(Math.max(13f, base.getSize2D()));
        }
        return new Font(Font.SANS_SERIF, Font.PLAIN, 13);
    }

    private void openUriInBrowser(URI uri) {
        if (uri == null) {
            return;
        }
        URI safe = parseSafeHttpUri(uri.toString());
        if (safe == null) {
            return;
        }
        poller.execute(() -> {
            try {
                if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                    Desktop.getDesktop().browse(safe);
                }
            } catch (Exception e) {
                System.err.println("[VBearTray] Failed to open browser: " + e.getMessage());
            }
        });
    }

    private void shutdown(SingleInstanceLock instanceLock) {
        stopClimbingAnimation();
        poller.shutdownNow();
        if (trayIcon != null && SystemTray.isSupported()) {
            SystemTray.getSystemTray().remove(trayIcon);
        }
        if (popupInvoker != null) {
            popupInvoker.dispose();
        }
        if (instanceLock != null) {
            instanceLock.close();
        }
        System.exit(0);
    }

    // --- Main Entry Point ---

    public static void main(String[] args) {
        for (String arg : args) {
            if ("--help".equals(arg) || "-h".equals(arg)) {
                printUsage();
                return;
            }
        }

        Path baseDir = resolveBaseDirectory();
        String osUser = firstNonBlank(System.getProperty("user.name"), System.getenv("USERNAME"), "");
        ClientConfig cfg;
        try {
            cfg = resolveConfig(args, baseDir, osUser);
        } catch (IllegalArgumentException e) {
            System.err.println("[VBearTray] Configuration error: " + e.getMessage());
            printUsage();
            System.exit(1);
            return;
        }

        Path lockDir = Paths.get(System.getProperty("java.io.tmpdir", "."));
        SingleInstanceLock lock = SingleInstanceLock.tryAcquire(lockDir, cfg.username);
        if (lock == null) {
            // Already running for this employee ID; exit silently
            return;
        }
        Runtime.getRuntime().addShutdownHook(new Thread(lock::close, "vbear-tray-lock-cleanup"));

        try {
            VBearTrayClient client = new VBearTrayClient(cfg);
            client.start(lock);
        } catch (Exception e) {
            lock.close();
            System.err.println("[VBearTray] Startup failed: " + e.getMessage());
            System.exit(1);
        }
    }

    private static void printUsage() {
        System.out.println("VBear-Docs Desktop System-Tray Client (JDK 21+)");
        System.out.println("Usage:");
        System.out.println("  javaw -jar vbear-tray.jar [--user <employeeId>] [--interval <seconds>] [--url <serverUrl>] [--config <path>] [--menu <path>] [--no-animate]");
        System.out.println("Notes:");
        System.out.println("  * If --user is omitted, reads 'username' from config.properties, then falls back to OS %USERNAME%.");
        System.out.println("  * Minimum poll interval is 15 seconds (default: 60).");
        System.out.println("  * Edit menu.txt (format: Label=https://...) for custom right-click links; auto hot-reloaded.");
    }

    private static Path resolveSelfCodePath() {
        try {
            URI loc = VBearTrayClient.class.getProtectionDomain().getCodeSource().getLocation().toURI();
            return Paths.get(loc).toAbsolutePath().normalize();
        } catch (Exception e) {
            return null;
        }
    }

    private static Path resolveBaseDirectory() {
        Path self = resolveSelfCodePath();
        if (self != null) {
            return Files.isRegularFile(self) && self.getParent() != null ? self.getParent() : self;
        }
        return Paths.get(".").toAbsolutePath().normalize();
    }

    // --- Small String & JSON Utilities ---

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return "";
    }

    private static Integer parseIntOrNull(String s) {
        if (s == null || s.trim().isEmpty()) {
            return null;
        }
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String sanitizeUsername(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > 128 || containsControlChars(trimmed)) {
            return "";
        }
        return trimmed;
    }

    public static String sanitizeIdentifier(String raw) {
        if (raw == null || raw.isBlank()) {
            return "default";
        }
        return raw.replaceAll("[^A-Za-z0-9_-]", "_");
    }

    private static boolean containsControlChars(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return true;
            }
        }
        return false;
    }

    private static String asString(Object o, String def) {
        return o == null ? def : o.toString();
    }

    private static long asLong(Object o, long def) {
        if (o instanceof Number n) {
            return n.longValue();
        }
        if (o != null) {
            try {
                return Long.parseLong(o.toString().trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return def;
    }

    /**
     * Minimal RFC 8259 recursive-descent JSON parser (zero external dependencies).
     */
    static final class SimpleJsonParser {
        private final String src;
        private int pos = 0;

        SimpleJsonParser(String src) {
            this.src = src == null ? "" : src;
        }

        Object parseValue() {
            skipWs();
            if (pos >= src.length()) {
                throw new IllegalArgumentException("Unexpected end of JSON");
            }
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't' -> parseLiteral("true", Boolean.TRUE);
                case 'f' -> parseLiteral("false", Boolean.FALSE);
                case 'n' -> parseLiteral("null", null);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        yield parseNumber();
                    }
                    throw new IllegalArgumentException("Unexpected char at " + pos + ": " + c);
                }
            };
        }

        private Map<String, Object> parseObject() {
            expect('{');
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWs();
                String key = parseString();
                skipWs();
                expect(':');
                Object val = parseValue();
                map.put(key, val);
                skipWs();
                if (peek(',')) {
                    pos++;
                } else if (peek('}')) {
                    pos++;
                    return map;
                } else {
                    throw new IllegalArgumentException("Expected ',' or '}' at " + pos);
                }
            }
        }

        private List<Object> parseArray() {
            expect('[');
            List<Object> list = new ArrayList<>();
            skipWs();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue());
                skipWs();
                if (peek(',')) {
                    pos++;
                } else if (peek(']')) {
                    pos++;
                    return list;
                } else {
                    throw new IllegalArgumentException("Expected ',' or ']' at " + pos);
                }
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= src.length()) {
                        throw new IllegalArgumentException("Unterminated escape");
                    }
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> sb.append(esc);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 > src.length()) {
                                throw new IllegalArgumentException("Invalid \\u escape");
                            }
                            int cp = Integer.parseInt(src.substring(pos, pos + 4), 16);
                            sb.append((char) cp);
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("Invalid escape: \\" + esc);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated JSON string");
        }

        private Number parseNumber() {
            int start = pos;
            if (peek('-')) {
                pos++;
            }
            while (pos < src.length() && Character.isDigit(src.charAt(pos))) {
                pos++;
            }
            boolean isFloat = false;
            if (peek('.')) {
                isFloat = true;
                pos++;
                while (pos < src.length() && Character.isDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            if (peek('e') || peek('E')) {
                isFloat = true;
                pos++;
                if (peek('+') || peek('-')) {
                    pos++;
                }
                while (pos < src.length() && Character.isDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            String numStr = src.substring(start, pos);
            return isFloat ? Double.parseDouble(numStr) : Long.parseLong(numStr);
        }

        private Object parseLiteral(String lit, Object val) {
            if (src.startsWith(lit, pos)) {
                pos += lit.length();
                return val;
            }
            throw new IllegalArgumentException("Expected " + lit + " at " + pos);
        }

        private void skipWs() {
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private boolean peek(char ch) {
            return pos < src.length() && src.charAt(pos) == ch;
        }

        private void expect(char ch) {
            if (!peek(ch)) {
                throw new IllegalArgumentException("Expected '" + ch + "' at " + pos);
            }
            pos++;
        }
    }
}

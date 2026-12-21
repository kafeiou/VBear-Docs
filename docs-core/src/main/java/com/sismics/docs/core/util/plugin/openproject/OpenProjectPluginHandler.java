package com.sismics.docs.core.util.plugin.openproject;

import com.google.common.base.Strings;
import com.sismics.docs.core.dao.GroupDao;
import com.sismics.docs.core.dao.PluginDataDao;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.dao.criteria.GroupCriteria;
import com.sismics.docs.core.dao.criteria.UserCriteria;
import com.sismics.docs.core.dao.dto.GroupDto;
import com.sismics.docs.core.dao.dto.UserDto;
import com.sismics.docs.core.model.jpa.Group;
import com.sismics.docs.core.model.jpa.PluginData;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.model.jpa.UserGroup;
import com.sismics.docs.core.util.plugin.PluginContext;
import com.sismics.docs.core.util.plugin.PluginHandler;
import com.sismics.docs.core.util.plugin.PluginResult;
import com.sismics.util.context.ThreadLocalContext;
import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonReader;
import jakarta.json.JsonValue;
import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.StringReader;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Official built-in plugin handler for OpenProject Routine Task Scheduler &amp; Native Board provisioning.
 */
public class OpenProjectPluginHandler implements PluginHandler {
    private static final Logger log = LoggerFactory.getLogger(OpenProjectPluginHandler.class);

    public static final String PLUGIN_ID = "openproject-scheduler";
    public static final String DEFAULT_GROUP_NAME = "OpenProjectUsers";
    public static final String DEFAULT_GROUP_DESC = "Authorized users for OpenProject Routine Task Scheduler";
    public static final String DEFAULT_BOARD_NAME = "年度例行清單看板";

    private static final String COLLECTION_CONFIG = "config";
    private static final String KEY_GLOBAL = "global";
    private static final String COLLECTION_TEMPLATES = "templates";
    private static final String COLLECTION_USER_CONFIG = "user_config";
    private static final String COLLECTION_LOGS = "logs";
    private static final int MAX_LOG_ENTRIES = 100;

    private static final long OAUTH_STATE_TTL_MS = 10L * 60L * 1000L;
    private static final long EPHEMERAL_TOKEN_TTL_MS = 30L * 60L * 1000L;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private static final Map<String, OAuthPendingState> OAUTH_STATES = new ConcurrentHashMap<>();
    private static final Map<String, EphemeralOAuthToken> USER_OAUTH_TOKENS = new ConcurrentHashMap<>();

    private final OpenProjectClient client = new OpenProjectClient();

    private static final class OAuthPendingState {
        final String userId;
        final String codeVerifier;
        final String redirectUri;
        final long createdAt;

        OAuthPendingState(String userId, String codeVerifier, String redirectUri) {
            this.userId = userId;
            this.codeVerifier = codeVerifier;
            this.redirectUri = redirectUri;
            this.createdAt = System.currentTimeMillis();
        }
    }

    private static final class EphemeralOAuthToken {
        final String accessToken;
        final String opUserId;
        final String opLogin;
        final String opName;
        final long expiresAt;

        EphemeralOAuthToken(String accessToken, String opUserId, String opLogin, String opName) {
            this.accessToken = accessToken;
            this.opUserId = opUserId;
            this.opLogin = opLogin;
            this.opName = opName;
            this.expiresAt = System.currentTimeMillis() + EPHEMERAL_TOKEN_TTL_MS;
        }

        boolean isExpired() {
            return System.currentTimeMillis() > expiresAt;
        }
    }

    @Override
    public String getId() {
        return PLUGIN_ID;
    }

    @Override
    public boolean isVisibleTo(PluginContext ctx) {
        if (ctx == null) {
            return false;
        }
        if (ctx.isAdmin()) {
            return true;
        }
        Group pluginGroup = new GroupDao().getActiveByName(DEFAULT_GROUP_NAME);
        if (pluginGroup == null || ctx.getTargetIdList() == null) {
            return false;
        }
        return ctx.getTargetIdList().contains(pluginGroup.getId());
    }

    @Override
    public void onEnabled(String installerUserId) throws Exception {
        String actor = Strings.isNullOrEmpty(installerUserId) ? "admin" : installerUserId;
        String groupId = ensurePluginGroup(actor);
        JsonObject existing = loadGlobalConfig();
        Set<String> authGroups = jsonStringSet(existing, "authorized_groups");
        if (!Strings.isNullOrEmpty(groupId)) {
            authGroups.add(groupId);
        }

        JsonObjectBuilder b = copyWithout(existing, "authorized_groups", "board_name", "schedule_hour");
        b.add("authorized_groups", toJsonArray(authGroups));
        b.add("board_name", existing.getString("board_name", DEFAULT_BOARD_NAME));
        b.add("schedule_hour", existing.getInt("schedule_hour", 1));
        saveGlobalConfig(b.build(), actor);

        // Seed 4 starter group shared templates (W, M, Q, Y) if none exist
        PluginDataDao dataDao = new PluginDataDao();
        if (dataDao.findByCollection(PLUGIN_ID, COLLECTION_TEMPLATES).isEmpty()) {
            String[] periods = new String[]{
                    PerennialCalendarGenerator.PERIOD_WEEKLY,
                    PerennialCalendarGenerator.PERIOD_MONTHLY,
                    PerennialCalendarGenerator.PERIOD_QUARTERLY,
                    PerennialCalendarGenerator.PERIOD_YEARLY
            };
            long now = System.currentTimeMillis();
            for (String p : periods) {
                String tid = UUID.randomUUID().toString();
                JsonObject tpl = Json.createObjectBuilder()
                        .add("id", tid)
                        .add("scope", "group")
                        .add("owner_user_id", actor)
                        .add("period_type", p)
                        .add("custom_name", "")
                        .add("description", "")
                        .add("enabled", true)
                        .add("updated_at", now)
                        .build();
                dataDao.upsert(PLUGIN_ID, COLLECTION_TEMPLATES, "group:" + tid, actor, tpl.toString());
            }
        }
    }

    @Override
    public void onDisabled(String actorUserId) throws Exception {
        String actor = Strings.isNullOrEmpty(actorUserId) ? "admin" : actorUserId;
        // 1. Purge ALL plugin data in T_PLUGIN_DATA (clean slate)
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        em.createQuery("delete from PluginData pd where pd.pluginId = :pluginId")
                .setParameter("pluginId", PLUGIN_ID)
                .executeUpdate();

        // 2. Soft-delete plugin-owned OpenProjectUsers group (never touches other system/company groups)
        GroupDao groupDao = new GroupDao();
        Group pluginGroup = groupDao.getActiveByName(DEFAULT_GROUP_NAME);
        if (pluginGroup != null) {
            groupDao.delete(pluginGroup.getId(), actor);
        }

        // 3. Clear ephemeral in-memory OAuth states & tokens
        OAUTH_STATES.clear();
        USER_OAUTH_TOKENS.clear();
        log.info("Purged all data and plugin-owned group for disabled plugin '{}'", PLUGIN_ID);
    }

    @Override
    public PluginResult handleAction(String method, String action, PluginContext ctx) throws Exception {
        boolean isPost = "POST".equalsIgnoreCase(method);
        boolean isDelete = "DELETE".equalsIgnoreCase(method);

        if ("oauth_callback".equals(action)) {
            if (!isVisibleTo(ctx)) {
                return PluginResult.html(oauthCallbackHtml(false, "Permission denied"));
            }
            return handleOAuthCallback(ctx);
        }

        if (!isVisibleTo(ctx)) {
            return error(403, "ForbiddenError", "You are not authorized to access OpenProject Scheduler");
        }

        if (action.startsWith("admin_") && !ctx.isAdmin()) {
            return error(403, "ForbiddenError", "Administrator permission required");
        }

        switch (action) {
            case "me":
                return handleMe(ctx);
            case "oauth_start":
                return isPost ? handleOAuthStart(ctx) : error(405, "MethodNotAllowed", "POST required");
            case "oauth_disconnect":
                return isPost ? handleOAuthDisconnect(ctx) : error(405, "MethodNotAllowed", "POST required");
            case "projects":
                return handleListUserProjects(ctx);
            case "save_user_config":
                return isPost ? handleSaveUserConfig(ctx) : error(405, "MethodNotAllowed", "POST required");
            case "templates":
                if (isPost) return handleSaveTemplate(ctx, false);
                if (isDelete) return handleDeleteTemplate(ctx, false);
                return handleListTemplates(ctx);
            case "preview_current":
                return isPost ? handlePreviewCurrent(ctx) : error(405, "MethodNotAllowed", "POST required");
            case "run_current":
                return isPost ? handleRunCurrent(ctx) : error(405, "MethodNotAllowed", "POST required");
            case "archive_project":
                return isPost ? handleArchiveProject(ctx, false) : error(405, "MethodNotAllowed", "POST required");
            case "logs":
                return handleListLogs(ctx, false);

            // Admin Only actions
            case "admin_config":
                return isPost ? handleSaveAdminConfig(ctx) : handleGetAdminConfig(ctx);
            case "admin_test_token":
                return isPost ? handleAdminTestToken(ctx) : error(405, "MethodNotAllowed", "POST required");
            case "admin_auth_targets":
                return isPost ? handleAdminSaveAuthTargets(ctx) : handleAdminGetAuthTargets(ctx);
            case "admin_op_users":
                return handleAdminListOpenProjectUsers(ctx);
            case "admin_user_projects":
                return handleAdminListUserProjects(ctx);
            case "admin_archive_project":
                return isPost ? handleArchiveProject(ctx, true) : error(405, "MethodNotAllowed", "POST required");
            case "admin_templates":
                if (isPost) return handleSaveTemplate(ctx, true);
                if (isDelete) return handleDeleteTemplate(ctx, true);
                return handleListTemplates(ctx);
            case "admin_run_all":
                return isPost ? handleAdminRunAll(ctx) : error(405, "MethodNotAllowed", "POST required");
            case "admin_logs":
                return handleListLogs(ctx, true);
            default:
                return error(404, "ActionNotFound", "Unknown action: " + action);
        }
    }

    /**
     * Invoked by {@link OpenProjectSchedulerService} on its periodic timer.
     * Executes once per calendar day once {@code LocalTime.now().getHour() >= schedule_hour}
     * (automatically catches up if the server was offline at the scheduled hour).
     */
    public void runDailyScheduledSyncIfDue() {
        JsonObject cfg = loadGlobalConfig();
        String baseUrl = cfg.getString("base_url", "").trim();
        String adminToken = PluginSecretCipher.decrypt(cfg.getString("admin_api_token_enc", ""));
        if (baseUrl.isEmpty() || adminToken.isEmpty()) {
            return;
        }
        int scheduleHour = Math.max(0, Math.min(23, cfg.getInt("schedule_hour", 1)));
        LocalDate today = LocalDate.now();
        String todayStr = today.toString();
        String lastRun = cfg.getString("last_auto_run_date", "");
        if (todayStr.equals(lastRun)) {
            return;
        }
        if (LocalTime.now().getHour() < scheduleHour) {
            return;
        }

        // Mark date before running to prevent re-entrancy
        JsonObjectBuilder updatedCfg = copyWithout(cfg, "last_auto_run_date");
        updatedCfg.add("last_auto_run_date", todayStr);
        saveGlobalConfig(updatedCfg.build(), "admin");

        try {
            JsonObject summary = executeBatchForAllAuthorizedUsers(cfg, today, "scheduled", "admin");
            log.info("OpenProject daily auto-sync ({}) completed: created={}, skipped={}, failed={}",
                    todayStr, summary.getInt("created", 0), summary.getInt("skipped", 0), summary.getInt("failed", 0));
        } catch (Exception e) {
            log.error("OpenProject daily auto-sync ({}) failed", todayStr, e);
        }
    }

    // -------------------------------------------------------------------------
    // User actions
    // -------------------------------------------------------------------------

    private PluginResult handleMe(PluginContext ctx) {
        JsonObject cfg = loadGlobalConfig();
        String baseUrl = cfg.getString("base_url", "").trim();
        boolean hasAdminToken = !Strings.isNullOrEmpty(cfg.getString("admin_api_token_enc", ""));
        boolean hasOAuth = !Strings.isNullOrEmpty(cfg.getString("oauth_client_id", ""));
        boolean configured = !baseUrl.isEmpty() && hasAdminToken && hasOAuth;

        EphemeralOAuthToken tok = getValidUserOAuthToken(ctx.getUserId());
        JsonObject userCfg = loadUserConfig(ctx.getUserId());
        JsonObject binding = getUserBinding(cfg, ctx.getUserId());

        JsonObjectBuilder out = Json.createObjectBuilder()
                .add("user_id", ctx.getUserId())
                .add("username", ctx.getUsername())
                .add("display_name", ctx.getUserDisplayName())
                .add("is_admin", ctx.isAdmin())
                .add("configured", configured)
                .add("base_url", baseUrl)
                .add("board_name", cfg.getString("board_name", DEFAULT_BOARD_NAME))
                .add("schedule_hour", cfg.getInt("schedule_hour", 1))
                .add("last_auto_run_date", cfg.getString("last_auto_run_date", ""))
                .add("oauth_connected", tok != null)
                .add("oauth_ever_logged_in", userCfg.getBoolean("oauth_ever_logged_in", false))
                .add("oauth_user_login", tok != null ? Strings.nullToEmpty(tok.opLogin) : "")
                .add("oauth_user_name", tok != null ? Strings.nullToEmpty(tok.opName) : "")
                .add("bound_op_user_id", binding != null ? binding.getString("op_user_id", "") : "")
                .add("bound_op_login", binding != null ? binding.getString("op_login", "") : "")
                .add("user_config", userCfg)
                .add("today", LocalDate.now().toString());
        return PluginResult.ok(out.build());
    }

    private PluginResult handleOAuthStart(PluginContext ctx) throws Exception {
        JsonObject cfg = loadGlobalConfig();
        String baseUrl = cfg.getString("base_url", "").trim();
        String clientId = cfg.getString("oauth_client_id", "").trim();
        if (baseUrl.isEmpty() || clientId.isEmpty()) {
            return error(400, "NotConfigured", "OpenProject URL and OAuth2 Client ID must be configured by an administrator first");
        }
        JsonObject body = parseJson(ctx.getRequestBody());
        String redirectUri = body.getString("redirect_uri", "").trim();
        if (redirectUri.isEmpty()) {
            return error(400, "ValidationError", "redirect_uri is required");
        }

        cleanupExpiredOAuthStates();
        String state = randomUrlSafe(24);
        String codeVerifier = randomUrlSafe(48);
        String codeChallenge = s256Challenge(codeVerifier);
        OAUTH_STATES.put(state, new OAuthPendingState(ctx.getUserId(), codeVerifier, redirectUri));

        String authorizeUrl = OpenProjectClient.normalizeBaseUrl(baseUrl)
                + "/oauth/authorize?response_type=code"
                + "&client_id=" + enc(clientId)
                + "&redirect_uri=" + enc(redirectUri)
                + "&scope=" + enc("api_v3")
                + "&state=" + enc(state)
                + "&code_challenge=" + enc(codeChallenge)
                + "&code_challenge_method=S256";

        return PluginResult.ok(Json.createObjectBuilder()
                .add("authorize_url", authorizeUrl)
                .add("state", state)
                .build());
    }

    private PluginResult handleOAuthCallback(PluginContext ctx) {
        String err = ctx.getQueryParams().getOrDefault("error", "").trim();
        if (!err.isEmpty()) {
            String desc = ctx.getQueryParams().getOrDefault("error_description", err);
            return PluginResult.html(oauthCallbackHtml(false, desc));
        }
        String code = ctx.getQueryParams().getOrDefault("code", "").trim();
        String state = ctx.getQueryParams().getOrDefault("state", "").trim();
        OAuthPendingState pending = OAUTH_STATES.remove(state);
        if (pending == null || !pending.userId.equals(ctx.getUserId())
                || (System.currentTimeMillis() - pending.createdAt) > OAUTH_STATE_TTL_MS) {
            return PluginResult.html(oauthCallbackHtml(false, "Invalid or expired OAuth2 state"));
        }

        try {
            JsonObject cfg = loadGlobalConfig();
            String baseUrl = cfg.getString("base_url", "").trim();
            String clientId = cfg.getString("oauth_client_id", "").trim();
            String clientSecret = PluginSecretCipher.decrypt(cfg.getString("oauth_client_secret_enc", ""));
            JsonObject tokenResp = client.exchangeOAuthCode(baseUrl, clientId, clientSecret,
                    pending.redirectUri, code, pending.codeVerifier);
            String accessToken = tokenResp.getString("access_token", "");
            if (accessToken.isEmpty()) {
                return PluginResult.html(oauthCallbackHtml(false, "OpenProject did not return an access_token"));
            }
            JsonObject me = client.getCurrentUser(baseUrl, OpenProjectClient.bearerHeader(accessToken));
            String opUid = String.valueOf(me.getInt("id", 0));
            String opLogin = me.getString("login", "");
            String opName = me.getString("name", opLogin);

            USER_OAUTH_TOKENS.put(ctx.getUserId(), new EphemeralOAuthToken(accessToken, opUid, opLogin, opName));

            // Record that this user has completed OAuth2 login at least once
            markUserOAuthLoggedIn(ctx.getUserId());

            // Also ensure binding is recorded if missing
            if (!"0".equals(opUid) && !opUid.isEmpty()) {
                upsertUserBinding(ctx.getUserId(), opUid, opLogin, opName, ctx.getUserId());
            }
            return PluginResult.html(oauthCallbackHtml(true, opName));
        } catch (Exception e) {
            log.warn("OpenProject OAuth callback failed for user {}", ctx.getUsername(), e);
            return PluginResult.html(oauthCallbackHtml(false, e.getMessage()));
        }
    }

    private PluginResult handleOAuthDisconnect(PluginContext ctx) {
        USER_OAUTH_TOKENS.remove(ctx.getUserId());
        return PluginResult.ok(Json.createObjectBuilder().add("status", "ok").build());
    }

    private PluginResult handleListUserProjects(PluginContext ctx) throws Exception {
        JsonObject cfg = loadGlobalConfig();
        String baseUrl = cfg.getString("base_url", "").trim();
        EphemeralOAuthToken tok = getValidUserOAuthToken(ctx.getUserId());
        if (tok == null) {
            return error(401, "OAuthRequired", "Please log in to OpenProject via OAuth2 first");
        }
        boolean privateOnly = !"false".equalsIgnoreCase(ctx.getQueryParams().getOrDefault("privateOnly", "true"));
        List<JsonObject> projects = client.listUserProjects(baseUrl, OpenProjectClient.bearerHeader(tok.accessToken), privateOnly);
        JsonArrayBuilder arr = Json.createArrayBuilder();
        for (JsonObject p : projects) {
            arr.add(Json.createObjectBuilder()
                    .add("id", String.valueOf(p.getInt("id", 0)))
                    .add("identifier", p.getString("identifier", ""))
                    .add("name", p.getString("name", ""))
                    .add("public", p.getBoolean("public", false))
                    .add("created_at", p.getString("createdAt", "")));
        }
        return PluginResult.ok(Json.createObjectBuilder()
                .add("projects", arr)
                .add("default_latest_id", projects.isEmpty() ? "" : String.valueOf(projects.get(0).getInt("id", 0)))
                .build());
    }

    private PluginResult handleSaveUserConfig(PluginContext ctx) throws Exception {
        JsonObject cfg = loadGlobalConfig();
        String baseUrl = cfg.getString("base_url", "").trim();
        String adminToken = PluginSecretCipher.decrypt(cfg.getString("admin_api_token_enc", ""));
        String boardName = cfg.getString("board_name", DEFAULT_BOARD_NAME);

        JsonObject body = parseJson(ctx.getRequestBody());
        List<JsonObject> selectedProjects = new ArrayList<>();
        if (body.containsKey("projects") && body.get("projects").getValueType() == JsonValue.ValueType.ARRAY) {
            JsonArray arr = body.getJsonArray("projects");
            for (int i = 0; i < arr.size(); i++) {
                JsonObject p = arr.getJsonObject(i);
                if (!p.getString("id", "").trim().isEmpty()) {
                    selectedProjects.add(p);
                }
            }
        }

        boolean explicitClear = body.getBoolean("explicit_clear", false);
        boolean autoPickedLatest = false;
        // Auto-select most recently created private project if user did not pick any (unless explicitly clearing)
        if (selectedProjects.isEmpty() && !explicitClear) {
            EphemeralOAuthToken tok = getValidUserOAuthToken(ctx.getUserId());
            if (tok != null && !baseUrl.isEmpty()) {
                List<JsonObject> privProjects = client.listUserProjects(baseUrl, OpenProjectClient.bearerHeader(tok.accessToken), true);
                if (!privProjects.isEmpty()) {
                    JsonObject latest = privProjects.get(0);
                    selectedProjects.add(Json.createObjectBuilder()
                            .add("id", String.valueOf(latest.getInt("id", 0)))
                            .add("identifier", latest.getString("identifier", ""))
                            .add("name", latest.getString("name", ""))
                            .build());
                    autoPickedLatest = true;
                }
            }
        }

        // Provision/reuse year-scoped native OpenProject 4-column open-only board for each chosen project
        // (and proactively pre-create next year's board during December before 12/31)
        LocalDate today = LocalDate.now();
        int currentYear = today.getYear();
        boolean inDecember = today.getMonthValue() == 12;
        JsonArrayBuilder projectsOut = Json.createArrayBuilder();
        JsonArrayBuilder boardWarnings = Json.createArrayBuilder();
        String adminAuth = !adminToken.isEmpty() ? OpenProjectClient.basicApiKeyHeader(adminToken) : "";

        for (JsonObject p : selectedProjects) {
            String pid = p.getString("id", "").trim();
            String ident = p.getString("identifier", "").trim();
            String pname = p.getString("name", pid).trim();
            String boardId = p.getString("board_id", "");
            String boardUrl = p.getString("board_url", "");
            int boardYear = p.getInt("board_year", 0);
            String nextBoardId = p.getString("next_board_id", "");
            String nextBoardUrl = p.getString("next_board_url", "");
            int nextBoardYear = p.getInt("next_board_year", 0);
            String boardWarn = "";

            if (!baseUrl.isEmpty() && !adminAuth.isEmpty()) {
                try {
                    Map<String, Object> bRes = client.ensureNativeRoutineBoard(baseUrl, adminAuth, pid, ident, boardName, currentYear);
                    boardId = String.valueOf(bRes.getOrDefault("board_id", ""));
                    boardUrl = String.valueOf(bRes.getOrDefault("board_url", ""));
                    boardYear = currentYear;
                } catch (Exception e) {
                    boardWarn = e.getMessage();
                    boardWarnings.add(pname + ": " + boardWarn);
                    log.warn("Could not auto-create native board ({}) for project {} ({}): {}", currentYear, pid, pname, e.getMessage());
                }
                if (inDecember) {
                    try {
                        Map<String, Object> nbRes = client.ensureNativeRoutineBoard(baseUrl, adminAuth, pid, ident, boardName, currentYear + 1);
                        nextBoardId = String.valueOf(nbRes.getOrDefault("board_id", ""));
                        nextBoardUrl = String.valueOf(nbRes.getOrDefault("board_url", ""));
                        nextBoardYear = currentYear + 1;
                    } catch (Exception e) {
                        log.warn("Could not pre-create next-year native board ({}) for project {} ({}): {}", currentYear + 1, pid, pname, e.getMessage());
                    }
                }
            }

            projectsOut.add(Json.createObjectBuilder()
                    .add("id", pid)
                    .add("identifier", ident)
                    .add("name", pname)
                    .add("board_id", boardId)
                    .add("board_url", boardUrl)
                    .add("board_year", boardYear)
                    .add("next_board_id", nextBoardId)
                    .add("next_board_url", nextBoardUrl)
                    .add("next_board_year", nextBoardYear)
                    .add("board_warning", boardWarn));
        }

        Set<String> optedOut = jsonStringSet(body, "opted_out_templates");

        JsonObject prevUserCfg = loadUserConfig(ctx.getUserId());
        boolean oauthEver = prevUserCfg.getBoolean("oauth_ever_logged_in", false)
                || getValidUserOAuthToken(ctx.getUserId()) != null;
        Set<String> prevDispatched = jsonStringSet(prevUserCfg, "dispatched_keys");

        JsonObject saved = Json.createObjectBuilder()
                .add("projects", projectsOut)
                .add("opted_out_templates", toJsonArray(optedOut))
                .add("oauth_ever_logged_in", oauthEver)
                .add("dispatched_keys", toJsonArray(prevDispatched))
                .add("updated_at", System.currentTimeMillis())
                .build();

        new PluginDataDao().upsert(PLUGIN_ID, COLLECTION_USER_CONFIG, ctx.getUserId(), ctx.getUserId(), saved.toString());

        return PluginResult.ok(Json.createObjectBuilder()
                .add("user_config", saved)
                .add("auto_picked_latest", autoPickedLatest)
                .add("board_warnings", boardWarnings)
                .build());
    }

    private PluginResult handleListTemplates(PluginContext ctx) {
        JsonObject userCfg = loadUserConfig(ctx.getUserId());
        Set<String> optedOut = jsonStringSet(userCfg, "opted_out_templates");

        JsonArrayBuilder groupArr = Json.createArrayBuilder();
        JsonArrayBuilder personalArr = Json.createArrayBuilder();
        for (PluginData row : new PluginDataDao().findByCollection(PLUGIN_ID, COLLECTION_TEMPLATES)) {
            JsonObject tpl = parseJson(row.getValue());
            String scope = tpl.getString("scope", "personal");
            if ("group".equals(scope)) {
                String tid = tpl.getString("id", "");
                JsonObjectBuilder b = copyWithout(tpl, "opted_out");
                b.add("opted_out", optedOut.contains(tid));
                groupArr.add(b);
            } else if (ctx.getUserId().equals(tpl.getString("owner_user_id", ""))) {
                personalArr.add(tpl);
            }
        }
        return PluginResult.ok(Json.createObjectBuilder()
                .add("group_templates", groupArr)
                .add("personal_templates", personalArr)
                .build());
    }

    private PluginResult handleSaveTemplate(PluginContext ctx, boolean isGroupScope) {
        if (isGroupScope && !ctx.isAdmin()) {
            return error(403, "ForbiddenError", "Only administrators can manage group shared templates");
        }
        JsonObject body = parseJson(ctx.getRequestBody());
        String id = body.getString("id", "").trim();
        if (id.isEmpty()) {
            id = UUID.randomUUID().toString();
        }
        String periodType = PerennialCalendarGenerator.normalizePeriodType(body.getString("period_type", "WEEKLY"));
        String customName = body.getString("custom_name", "").trim();
        String description = body.getString("description", "").trim();
        boolean enabled = body.getBoolean("enabled", true);

        String scope = isGroupScope ? "group" : "personal";
        String key = isGroupScope ? ("group:" + id) : ("user:" + ctx.getUserId() + ":" + id);

        JsonObject tpl = Json.createObjectBuilder()
                .add("id", id)
                .add("scope", scope)
                .add("owner_user_id", ctx.getUserId())
                .add("period_type", periodType)
                .add("custom_name", customName)
                .add("description", description)
                .add("enabled", enabled)
                .add("updated_at", System.currentTimeMillis())
                .build();

        new PluginDataDao().upsert(PLUGIN_ID, COLLECTION_TEMPLATES, key, ctx.getUserId(), tpl.toString());
        return PluginResult.ok(Json.createObjectBuilder().add("template", tpl).build());
    }

    private PluginResult handleDeleteTemplate(PluginContext ctx, boolean isGroupScope) {
        if (isGroupScope && !ctx.isAdmin()) {
            return error(403, "ForbiddenError", "Only administrators can delete group shared templates");
        }
        String id = ctx.getQueryParams().getOrDefault("id", "").trim();
        if (id.isEmpty()) {
            return error(400, "ValidationError", "Template id is required");
        }
        String key = isGroupScope ? ("group:" + id) : ("user:" + ctx.getUserId() + ":" + id);
        new PluginDataDao().deleteByKey(PLUGIN_ID, COLLECTION_TEMPLATES, key);
        return PluginResult.ok(Json.createObjectBuilder().add("status", "ok").build());
    }

    private PluginResult handlePreviewCurrent(PluginContext ctx) throws Exception {
        JsonObject cfg = loadGlobalConfig();
        JsonObject body = parseJson(ctx.getRequestBody());
        LocalDate targetDate = parseDateOrToday(body.getString("date", ""));
        JsonObject preview = evaluateCurrentForUser(cfg, ctx.getUserId(), ctx.getUsername(), targetDate, true);
        return PluginResult.ok(preview);
    }

    private PluginResult handleRunCurrent(PluginContext ctx) throws Exception {
        JsonObject cfg = loadGlobalConfig();
        JsonObject body = parseJson(ctx.getRequestBody());
        LocalDate targetDate = parseDateOrToday(body.getString("date", ""));
        JsonObject result = evaluateCurrentForUser(cfg, ctx.getUserId(), ctx.getUsername(), targetDate, false);
        appendLogEntry(ctx.getUserId(), ctx.getUsername(), "manual", targetDate.toString(), result);
        return PluginResult.ok(result);
    }

    private PluginResult handleListLogs(PluginContext ctx, boolean allUsers) {
        List<JsonObject> logs = new ArrayList<>();
        for (PluginData row : new PluginDataDao().findByCollection(PLUGIN_ID, COLLECTION_LOGS)) {
            JsonObject entry = parseJson(row.getValue());
            if (allUsers || ctx.getUserId().equals(entry.getString("user_id", ""))) {
                logs.add(entry);
            }
        }
        logs.sort(Comparator.comparingLong((JsonObject o) -> o.containsKey("timestamp") ? o.getJsonNumber("timestamp").longValue() : 0L).reversed());
        JsonArrayBuilder arr = Json.createArrayBuilder();
        for (int i = 0; i < logs.size() && i < MAX_LOG_ENTRIES; i++) {
            arr.add(logs.get(i));
        }
        return PluginResult.ok(Json.createObjectBuilder().add("logs", arr).build());
    }

    // -------------------------------------------------------------------------
    // Admin actions
    // -------------------------------------------------------------------------

    private PluginResult handleGetAdminConfig(PluginContext ctx) {
        JsonObject cfg = loadGlobalConfig();
        JsonObject out = Json.createObjectBuilder()
                .add("base_url", cfg.getString("base_url", ""))
                .add("oauth_client_id", cfg.getString("oauth_client_id", ""))
                .add("oauth_client_secret_configured", !Strings.isNullOrEmpty(cfg.getString("oauth_client_secret_enc", "")))
                .add("admin_api_token_configured", !Strings.isNullOrEmpty(cfg.getString("admin_api_token_enc", "")))
                .add("board_name", cfg.getString("board_name", DEFAULT_BOARD_NAME))
                .add("schedule_hour", cfg.getInt("schedule_hour", 1))
                .add("last_auto_run_date", cfg.getString("last_auto_run_date", ""))
                .build();
        return PluginResult.ok(out);
    }

    private PluginResult handleSaveAdminConfig(PluginContext ctx) {
        JsonObject existing = loadGlobalConfig();
        JsonObject body = parseJson(ctx.getRequestBody());

        String baseUrl = body.getString("base_url", existing.getString("base_url", "")).trim();
        if (!baseUrl.isEmpty()) {
            baseUrl = OpenProjectClient.normalizeBaseUrl(baseUrl);
        }
        String clientId = body.getString("oauth_client_id", existing.getString("oauth_client_id", "")).trim();
        String newSecret = body.getString("oauth_client_secret", "").trim();
        String secretEnc = !newSecret.isEmpty() ? PluginSecretCipher.encrypt(newSecret) : existing.getString("oauth_client_secret_enc", "");

        String newToken = body.getString("admin_api_token", "").trim();
        String tokenEnc = !newToken.isEmpty() ? PluginSecretCipher.encrypt(newToken) : existing.getString("admin_api_token_enc", "");

        String boardName = body.getString("board_name", existing.getString("board_name", DEFAULT_BOARD_NAME)).trim();
        if (boardName.isEmpty()) {
            boardName = DEFAULT_BOARD_NAME;
        }
        int scheduleHour = Math.max(0, Math.min(23, body.getInt("schedule_hour", existing.getInt("schedule_hour", 1))));

        JsonObjectBuilder updated = copyWithout(existing,
                "base_url", "oauth_client_id", "oauth_client_secret_enc", "admin_api_token_enc", "board_name", "schedule_hour");
        updated.add("base_url", baseUrl)
                .add("oauth_client_id", clientId)
                .add("oauth_client_secret_enc", secretEnc)
                .add("admin_api_token_enc", tokenEnc)
                .add("board_name", boardName)
                .add("schedule_hour", scheduleHour);
        saveGlobalConfig(updated.build(), ctx.getUserId());

        return handleGetAdminConfig(ctx);
    }

    private PluginResult handleAdminTestToken(PluginContext ctx) {
        JsonObject existing = loadGlobalConfig();
        JsonObject body = parseJson(ctx.getRequestBody());
        String configuredBaseUrl = existing.getString("base_url", "").trim();
        String token = body.getString("admin_api_token", "").trim();
        if (token.isEmpty()) {
            token = PluginSecretCipher.decrypt(existing.getString("admin_api_token_enc", ""));
        }
        if (configuredBaseUrl.isEmpty() || token.isEmpty()) {
            return error(400, "ValidationError", "OpenProject URL and Admin API Token are required");
        }
        try {
            String normalizedBaseUrl = OpenProjectClient.normalizeBaseUrl(configuredBaseUrl);
            JsonObject me = client.getCurrentUser(normalizedBaseUrl, OpenProjectClient.basicApiKeyHeader(token));
            return PluginResult.ok(Json.createObjectBuilder()
                    .add("ok", true)
                    .add("op_user_id", String.valueOf(me.getInt("id", 0)))
                    .add("op_login", me.getString("login", ""))
                    .add("op_name", me.getString("name", ""))
                    .add("op_admin", me.getBoolean("admin", false))
                    .build());
        } catch (Exception e) {
            return error(502, "OpenProjectConnectionError", e.getMessage());
        }
    }

    private PluginResult handleAdminGetAuthTargets(PluginContext ctx) {
        JsonObject cfg = loadGlobalConfig();
        Group pluginGroup = new GroupDao().getActiveByName(DEFAULT_GROUP_NAME);
        String pluginGroupId = pluginGroup != null ? pluginGroup.getId() : "";
        Set<String> memberIds = new HashSet<>();
        UserDao userDao = new UserDao();
        if (!pluginGroupId.isEmpty()) {
            for (UserDto m : userDao.findByCriteria(new UserCriteria().setGroupId(pluginGroupId), null)) {
                memberIds.add(m.getId());
            }
        }
        JsonObject bindings = cfg.containsKey("user_bindings") && cfg.get("user_bindings").getValueType() == JsonValue.ValueType.OBJECT
                ? cfg.getJsonObject("user_bindings")
                : Json.createObjectBuilder().build();

        JsonArrayBuilder usersArr = Json.createArrayBuilder();
        for (UserDto u : userDao.findByCriteria(new UserCriteria(), null)) {
            if (u.getDisableTimestamp() != null || "guest".equalsIgnoreCase(u.getUsername())) {
                continue;
            }
            JsonObject b = bindings.containsKey(u.getId()) ? bindings.getJsonObject(u.getId()) : null;
            usersArr.add(Json.createObjectBuilder()
                    .add("id", u.getId())
                    .add("username", u.getUsername())
                    .add("name", Strings.nullToEmpty(u.getName()))
                    .add("email", Strings.nullToEmpty(u.getEmail()))
                    .add("authorized", memberIds.contains(u.getId()))
                    .add("op_user_id", b != null ? b.getString("op_user_id", "") : "")
                    .add("op_login", b != null ? b.getString("op_login", "") : ""));
        }

        JsonArrayBuilder groupsArr = Json.createArrayBuilder();
        for (GroupDto g : new GroupDao().findByCriteria(new GroupCriteria(), null)) {
            if (pluginGroupId.equals(g.getId())) {
                continue;
            }
            groupsArr.add(Json.createObjectBuilder()
                    .add("id", g.getId())
                    .add("name", g.getName())
                    .add("description", Strings.nullToEmpty(g.getDescription()))
                    .add("authorized", false));
        }

        return PluginResult.ok(Json.createObjectBuilder()
                .add("plugin_group_id", pluginGroupId)
                .add("plugin_group_name", DEFAULT_GROUP_NAME)
                .add("users", usersArr)
                .add("groups", groupsArr)
                .build());
    }

    /**
     * Synchronizes membership of the single plugin authorization group ({@code OpenProjectUsers})
     * and pre-binds every member's FormosaBearV username to their matching OpenProject {@code user.id}.
     */
    private PluginResult handleAdminSaveAuthTargets(PluginContext ctx) throws Exception {
        JsonObject cfg = loadGlobalConfig();
        JsonObject body = parseJson(ctx.getRequestBody());
        Set<String> selectedUsers = jsonStringSet(body, "authorized_users");
        Set<String> importGroups = jsonStringSet(body, "authorized_groups");

        String pluginGroupId = ensurePluginGroup(ctx.getUserId());
        GroupDao groupDao = new GroupDao();
        UserDao userDao = new UserDao();

        // Desired OpenProjectUsers members = selected individual users + all active members of any checked source groups
        Set<String> desiredMemberIds = new LinkedHashSet<>(selectedUsers);
        for (String gid : importGroups) {
            for (UserDto u : userDao.findByCriteria(new UserCriteria().setGroupId(gid), null)) {
                if (u.getDisableTimestamp() == null && !"guest".equalsIgnoreCase(u.getUsername())) {
                    desiredMemberIds.add(u.getId());
                }
            }
        }

        // Sync T_USER_GROUP membership of OpenProjectUsers
        Set<String> currentMemberIds = new HashSet<>();
        for (UserDto u : userDao.findByCriteria(new UserCriteria().setGroupId(pluginGroupId), null)) {
            currentMemberIds.add(u.getId());
        }
        for (String uid : desiredMemberIds) {
            if (!currentMemberIds.contains(uid)) {
                UserGroup ug = new UserGroup();
                ug.setGroupId(pluginGroupId);
                ug.setUserId(uid);
                groupDao.addMember(ug);
            }
        }
        for (String uid : currentMemberIds) {
            if (!desiredMemberIds.contains(uid)) {
                groupDao.removeMember(pluginGroupId, uid);
            }
        }

        // Pre-bind OpenProjectUsers members with OpenProject users via Admin API Token (if configured)
        String baseUrl = cfg.getString("base_url", "").trim();
        String adminToken = PluginSecretCipher.decrypt(cfg.getString("admin_api_token_enc", ""));
        JsonObject existingBindings = cfg.containsKey("user_bindings") && cfg.get("user_bindings").getValueType() == JsonValue.ValueType.OBJECT
                ? cfg.getJsonObject("user_bindings")
                : Json.createObjectBuilder().build();
        Map<String, JsonObject> bindingMap = new LinkedHashMap<>();
        for (String k : existingBindings.keySet()) {
            bindingMap.put(k, existingBindings.getJsonObject(k));
        }

        int matchedCount = 0;
        JsonArrayBuilder unmatchedUsers = Json.createArrayBuilder();
        if (!baseUrl.isEmpty() && !adminToken.isEmpty() && !desiredMemberIds.isEmpty()) {
            List<JsonObject> opUsers = client.listAllUsers(baseUrl, OpenProjectClient.basicApiKeyHeader(adminToken));
            Map<String, JsonObject> opByLogin = new HashMap<>();
            for (JsonObject opu : opUsers) {
                String login = opu.getString("login", "").trim().toLowerCase(Locale.ROOT);
                if (!login.isEmpty()) {
                    opByLogin.put(login, opu);
                }
            }
            for (String uid : desiredMemberIds) {
                User u = userDao.getById(uid);
                if (u == null || u.getDeleteDate() != null) continue;
                String unameLower = u.getUsername().trim().toLowerCase(Locale.ROOT);
                JsonObject match = opByLogin.get(unameLower);
                if (match != null) {
                    bindingMap.put(uid, Json.createObjectBuilder()
                            .add("op_user_id", String.valueOf(match.getInt("id", 0)))
                            .add("op_login", match.getString("login", ""))
                            .add("op_name", match.getString("name", ""))
                            .build());
                    matchedCount++;
                } else {
                    unmatchedUsers.add(u.getUsername());
                }
            }
        }

        JsonObjectBuilder bindingsBuilder = Json.createObjectBuilder();
        for (Map.Entry<String, JsonObject> e : bindingMap.entrySet()) {
            bindingsBuilder.add(e.getKey(), e.getValue());
        }

        JsonObjectBuilder updated = copyWithout(cfg, "user_bindings");
        updated.add("user_bindings", bindingsBuilder);
        saveGlobalConfig(updated.build(), ctx.getUserId());

        return PluginResult.ok(Json.createObjectBuilder()
                .add("status", "ok")
                .add("total_members", desiredMemberIds.size())
                .add("matched_count", matchedCount)
                .add("unmatched_users", unmatchedUsers)
                .build());
    }

    private PluginResult handleAdminRunAll(PluginContext ctx) throws Exception {
        JsonObject cfg = loadGlobalConfig();
        JsonObject body = parseJson(ctx.getRequestBody());
        LocalDate targetDate = parseDateOrToday(body.getString("date", ""));
        JsonObject summary = executeBatchForAllAuthorizedUsers(cfg, targetDate, "admin_manual", ctx.getUsername());
        return PluginResult.ok(summary);
    }

    private PluginResult handleAdminListOpenProjectUsers(PluginContext ctx) throws Exception {
        JsonObject cfg = loadGlobalConfig();
        String baseUrl = cfg.getString("base_url", "").trim();
        String adminToken = PluginSecretCipher.decrypt(cfg.getString("admin_api_token_enc", ""));
        if (baseUrl.isEmpty() || adminToken.isEmpty()) {
            return error(400, "NotConfigured", "OpenProject URL and Admin API Token must be configured first");
        }
        Map<String, String> opToDocsUserId = new HashMap<>();
        if (cfg.containsKey("user_bindings") && cfg.get("user_bindings").getValueType() == JsonValue.ValueType.OBJECT) {
            JsonObject bindings = cfg.getJsonObject("user_bindings");
            for (String docsUid : bindings.keySet()) {
                if (bindings.get(docsUid).getValueType() == JsonValue.ValueType.OBJECT) {
                    String boundOpId = bindings.getJsonObject(docsUid).getString("op_user_id", "").trim();
                    if (!boundOpId.isEmpty()) {
                        opToDocsUserId.put(boundOpId, docsUid);
                    }
                }
            }
        }
        List<JsonObject> rawUsers = client.listAllUsers(baseUrl, OpenProjectClient.basicApiKeyHeader(adminToken));
        List<JsonObject> activeUsers = new ArrayList<>();
        for (JsonObject u : rawUsers) {
            int id = u.getInt("id", 0);
            String login = u.getString("login", "").trim();
            String status = u.getString("status", "active").trim();
            if (id <= 0 || login.isEmpty() || "locked".equalsIgnoreCase(status)) {
                continue;
            }
            activeUsers.add(u);
        }
        activeUsers.sort(Comparator.comparing((JsonObject u) -> {
            String n = u.getString("name", "").trim();
            return (n.isEmpty() ? u.getString("login", "") : n).toLowerCase(Locale.ROOT);
        }));

        UserDao userDao = new UserDao();
        JsonArrayBuilder arr = Json.createArrayBuilder();
        for (JsonObject u : activeUsers) {
            String opUid = String.valueOf(u.getInt("id", 0));
            String login = u.getString("login", "").trim();
            String name = u.getString("name", login).trim();
            String status = u.getString("status", "active").trim();
            String docsUid = opToDocsUserId.getOrDefault(opUid, "");
            String docsUsername = "";
            if (!docsUid.isEmpty()) {
                User du = userDao.getById(docsUid);
                if (du != null && du.getDeleteDate() == null) {
                    docsUsername = du.getUsername();
                } else {
                    docsUid = "";
                }
            }
            arr.add(Json.createObjectBuilder()
                    .add("op_user_id", opUid)
                    .add("login", login)
                    .add("name", name)
                    .add("status", status)
                    .add("docs_user_id", docsUid)
                    .add("docs_username", docsUsername));
        }
        return PluginResult.ok(Json.createObjectBuilder().add("users", arr).build());
    }

    private PluginResult handleAdminListUserProjects(PluginContext ctx) throws Exception {
        JsonObject cfg = loadGlobalConfig();
        String baseUrl = cfg.getString("base_url", "").trim();
        String adminToken = PluginSecretCipher.decrypt(cfg.getString("admin_api_token_enc", ""));
        if (baseUrl.isEmpty() || adminToken.isEmpty()) {
            return error(400, "NotConfigured", "OpenProject URL and Admin API Token must be configured first");
        }
        String opUserId = ctx.getQueryParams().getOrDefault("opUserId", "").trim();
        if (opUserId.isEmpty()) {
            String targetUserId = ctx.getQueryParams().getOrDefault("userId", "").trim();
            if (targetUserId.isEmpty()) {
                return error(400, "ValidationError", "opUserId or userId is required");
            }
            JsonObject binding = getUserBinding(cfg, targetUserId);
            opUserId = binding != null ? binding.getString("op_user_id", "").trim() : "";
            if (opUserId.isEmpty()) {
                return error(400, "UnboundUser", "Selected user is not bound to an OpenProject account");
            }
        }
        List<JsonObject> projects = client.listUserPrivateProjectsByAdmin(
                baseUrl, OpenProjectClient.basicApiKeyHeader(adminToken), opUserId);
        JsonArrayBuilder arr = Json.createArrayBuilder();
        for (JsonObject p : projects) {
            arr.add(Json.createObjectBuilder()
                    .add("id", String.valueOf(p.getInt("id", 0)))
                    .add("identifier", p.getString("identifier", ""))
                    .add("name", p.getString("name", ""))
                    .add("created_at", p.getString("createdAt", "")));
        }
        return PluginResult.ok(Json.createObjectBuilder().add("projects", arr).build());
    }

    private PluginResult handleArchiveProject(PluginContext ctx, boolean asAdmin) throws Exception {
        JsonObject cfg = loadGlobalConfig();
        String baseUrl = cfg.getString("base_url", "").trim();
        String adminToken = PluginSecretCipher.decrypt(cfg.getString("admin_api_token_enc", ""));
        if (baseUrl.isEmpty() || adminToken.isEmpty()) {
            return error(400, "NotConfigured", "OpenProject URL and Admin API Token must be configured first");
        }
        String adminAuth = OpenProjectClient.basicApiKeyHeader(adminToken);

        JsonObject body = parseJson(ctx.getRequestBody());
        String projectId = body.getString("project_id", "").trim();
        if (projectId.isEmpty()) {
            return error(400, "ValidationError", "project_id is required");
        }
        String customArchiveName = body.getString("archive_name", "").trim();
        boolean keepContinuing = body.getBoolean("keep_continuing", true);
        boolean keepWorkPackages = body.getBoolean("keep_work_packages", false);

        String targetUserId = asAdmin ? body.getString("target_user_id", "").trim() : ctx.getUserId();
        String opUserIdParam = asAdmin ? body.getString("op_user_id", "").trim() : "";
        String opUserNameParam = asAdmin ? body.getString("op_user_name", "").trim() : "";
        if (asAdmin && targetUserId.isEmpty() && !opUserIdParam.isEmpty()
                && cfg.containsKey("user_bindings") && cfg.get("user_bindings").getValueType() == JsonValue.ValueType.OBJECT) {
            JsonObject bindings = cfg.getJsonObject("user_bindings");
            for (String docsUid : bindings.keySet()) {
                if (bindings.get(docsUid).getValueType() == JsonValue.ValueType.OBJECT
                        && opUserIdParam.equals(bindings.getJsonObject(docsUid).getString("op_user_id", "").trim())) {
                    targetUserId = docsUid;
                    break;
                }
            }
        }
        if (targetUserId.isEmpty() && (!asAdmin || opUserIdParam.isEmpty())) {
            return error(400, "ValidationError", asAdmin ? "op_user_id or target_user_id is required" : "target_user_id is required");
        }
        String targetUsername = "";
        if (!targetUserId.isEmpty()) {
            User targetUser = new UserDao().getById(targetUserId);
            if (targetUser == null || targetUser.getDeleteDate() != null) {
                if (!asAdmin) {
                    return error(404, "UserNotFound", "Target user not found");
                }
                targetUserId = "";
            } else {
                targetUsername = targetUser.getUsername();
            }
        }
        if (targetUsername.isEmpty()) {
            targetUsername = !opUserNameParam.isEmpty() ? ("OP:" + opUserNameParam) : ("OP #" + opUserIdParam);
        }

        // 1. Inspect target project state first so error messages are exact and actionable
        JsonObject origProj;
        try {
            origProj = client.getProject(baseUrl, adminAuth, projectId);
        } catch (Exception e) {
            return error(404, "ProjectNotFound", "Target project not found in OpenProject");
        }
        if (!origProj.getBoolean("active", true)) {
            return error(400, "ProjectInactive", "Project is already inactive/archived in OpenProject");
        }
        if (origProj.getBoolean("public", false)) {
            return error(403, "ForbiddenError", "Only private projects can be archived by this plugin");
        }

        // 2. For non-admin user tab ("4. Project Archive & Clean Renewal"), strictly require OAuth2 login
        if (!asAdmin) {
            EphemeralOAuthToken tok = getValidUserOAuthToken(ctx.getUserId());
            if (tok == null) {
                return error(401, "OAuthRequired", "Please log in to OpenProject via OAuth2 first");
            }
            boolean isMember = false;
            for (JsonObject p : client.listUserProjects(baseUrl, OpenProjectClient.bearerHeader(tok.accessToken), true)) {
                if (projectId.equals(String.valueOf(p.getInt("id", 0)))) {
                    isMember = true;
                    break;
                }
            }
            if (!isMember) {
                return error(403, "ForbiddenError", "Project is not an active private project of the selected user");
            }
        }
        String origName = origProj.getString("name", "").trim();
        String origIdent = origProj.getString("identifier", "").trim();
        LocalDate today = LocalDate.now();
        int currentYear = today.getYear();
        boolean inDecember = today.getMonthValue() == 12;

        String archiveName = customArchiveName.isEmpty()
                ? ("archive_" + currentYear + "_" + origName)
                : customArchiveName;

        String newProjectId = "";
        String newProjectIdent = "";
        String newBoardId = "";
        String newBoardUrl = "";
        String nextBoardId = "";
        String nextBoardUrl = "";
        int recreatedWorkPackages = 0;
        int failedWorkPackages = 0;
        String recreateWarning = "";
        String boardName = cfg.getString("board_name", DEFAULT_BOARD_NAME);

        if (keepContinuing) {
            String archiveIdent = buildArchiveIdentifier(origIdent, currentYear, false);
            try {
                client.updateProject(baseUrl, adminAuth, projectId, archiveName, archiveIdent, null);
            } catch (Exception firstErr) {
                // Retry once with unique timestamp suffix if identifier collided
                archiveIdent = buildArchiveIdentifier(origIdent, currentYear, true);
                client.updateProject(baseUrl, adminAuth, projectId, archiveName, archiveIdent, null);
            }

            JsonObject copied;
            try {
                // Always copy with copyWorkPackages=false so no old dropdown custom fields, dates, or statuses leak
                copied = client.copyProjectClean(baseUrl, adminAuth, projectId, origName, origIdent, false);
            } catch (Exception copyErr) {
                // Roll back rename on copy failure so original project stays intact
                try {
                    client.updateProject(baseUrl, adminAuth, projectId, origName, origIdent, null);
                } catch (Exception ignored) {
                }
                throw copyErr;
            }

            newProjectId = String.valueOf(copied.getInt("id", 0));
            newProjectIdent = copied.getString("identifier", origIdent);

            // If user opted to keep work package titles, recreate non-routine items with ONLY subject + type + parent (+ required defaults)
            if (keepWorkPackages && !newProjectId.isEmpty()) {
                try {
                    Map<String, Object> wpStats = client.recreateWorkPackagesTitleOnly(baseUrl, adminAuth, projectId, newProjectId);
                    recreatedWorkPackages = ((Number) wpStats.getOrDefault("created", 0)).intValue();
                    failedWorkPackages = ((Number) wpStats.getOrDefault("failed", 0)).intValue();
                    recreateWarning = String.valueOf(wpStats.getOrDefault("last_error", ""));
                    log.info("Recreated clean work packages for renewed project {} ({}): source={}, skipped_routine={}, created={}, failed={}, last_error={}",
                            newProjectId, origName, wpStats.get("source_total"), wpStats.get("skipped_routine"),
                            recreatedWorkPackages, failedWorkPackages, recreateWarning);
                } catch (Exception e) {
                    recreateWarning = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                    log.warn("Could not recreate clean work package titles on renewed project {} ({}): {}", newProjectId, origName, recreateWarning);
                }
            }

            // Provision fresh yearly board & opened/closed views on the new clean project
            try {
                Map<String, Object> bRes = client.ensureNativeRoutineBoard(baseUrl, adminAuth, newProjectId, newProjectIdent, boardName, currentYear);
                newBoardId = String.valueOf(bRes.getOrDefault("board_id", ""));
                newBoardUrl = String.valueOf(bRes.getOrDefault("board_url", ""));
            } catch (Exception e) {
                log.warn("Could not provision board on renewed project {} ({}): {}", newProjectId, origName, e.getMessage());
            }
            if (inDecember) {
                try {
                    Map<String, Object> nbRes = client.ensureNativeRoutineBoard(baseUrl, adminAuth, newProjectId, newProjectIdent, boardName, currentYear + 1);
                    nextBoardId = String.valueOf(nbRes.getOrDefault("board_id", ""));
                    nextBoardUrl = String.valueOf(nbRes.getOrDefault("board_url", ""));
                } catch (Exception e) {
                    log.warn("Could not pre-create next-year board on renewed project {}: {}", newProjectId, e.getMessage());
                }
            }
        } else {
            // Rename-only archive (keep active=true so employees & managers can still browse history)
            client.updateProject(baseUrl, adminAuth, projectId, archiveName, null, null);
        }

        // Update target user's user_config.projects if bound to a VBear-Docs user
        if (!targetUserId.isEmpty()) {
            JsonObject userCfg = loadUserConfig(targetUserId);
            JsonArrayBuilder updatedProjs = Json.createArrayBuilder();
            boolean replaced = false;
            if (userCfg.containsKey("projects") && userCfg.get("projects").getValueType() == JsonValue.ValueType.ARRAY) {
                JsonArray existingProjs = userCfg.getJsonArray("projects");
                for (int i = 0; i < existingProjs.size(); i++) {
                    JsonObject p = existingProjs.getJsonObject(i);
                    if (projectId.equals(p.getString("id", "").trim())) {
                        if (keepContinuing && !newProjectId.isEmpty()) {
                            updatedProjs.add(Json.createObjectBuilder()
                                    .add("id", newProjectId)
                                    .add("identifier", newProjectIdent)
                                    .add("name", origName)
                                    .add("board_id", newBoardId)
                                    .add("board_url", newBoardUrl)
                                    .add("board_year", newBoardId.isEmpty() ? 0 : currentYear)
                                    .add("next_board_id", nextBoardId)
                                    .add("next_board_url", nextBoardUrl)
                                    .add("next_board_year", nextBoardId.isEmpty() ? 0 : currentYear + 1)
                                    .add("board_warning", ""));
                            replaced = true;
                        }
                        // else: omit old archived project from scheduler targets
                    } else {
                        updatedProjs.add(p);
                    }
                }
            }
            if (keepContinuing && !replaced && !newProjectId.isEmpty()) {
                updatedProjs.add(Json.createObjectBuilder()
                        .add("id", newProjectId)
                        .add("identifier", newProjectIdent)
                        .add("name", origName)
                        .add("board_id", newBoardId)
                        .add("board_url", newBoardUrl)
                        .add("board_year", newBoardId.isEmpty() ? 0 : currentYear)
                        .add("next_board_id", nextBoardId)
                        .add("next_board_url", nextBoardUrl)
                        .add("next_board_year", nextBoardId.isEmpty() ? 0 : currentYear + 1)
                        .add("board_warning", ""));
            }
            JsonObjectBuilder newUcfg = copyWithout(userCfg, "projects", "updated_at");
            newUcfg.add("projects", updatedProjs).add("updated_at", System.currentTimeMillis());
            new PluginDataDao().upsert(PLUGIN_ID, COLLECTION_USER_CONFIG, targetUserId, ctx.getUserId(), newUcfg.build().toString());
        }

        JsonObject logSummary = Json.createObjectBuilder()
                .add("created", keepContinuing ? 1 : 0)
                .add("skipped", 0)
                .add("failed", 0)
                .build();
        String logUserId = !targetUserId.isEmpty() ? targetUserId : ctx.getUserId();
        appendLogEntry(logUserId, targetUsername, asAdmin ? "admin_archive" : "archive", today.toString(), logSummary);

        return PluginResult.ok(Json.createObjectBuilder()
                .add("status", "ok")
                .add("archived_project_id", projectId)
                .add("archived_project_name", archiveName)
                .add("keep_continuing", keepContinuing)
                .add("keep_work_packages", keepWorkPackages)
                .add("recreated_work_packages", recreatedWorkPackages)
                .add("failed_work_packages", failedWorkPackages)
                .add("recreate_warning", recreateWarning)
                .add("new_project_id", newProjectId)
                .add("new_project_name", keepContinuing ? origName : "")
                .add("new_board_url", newBoardUrl)
                .build());
    }

    private static String buildArchiveIdentifier(String origIdent, int year, boolean withSuffix) {
        String clean = Strings.nullToEmpty(origIdent).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "-");
        if (clean.isEmpty()) {
            clean = "project";
        }
        String suffix = withSuffix ? ("-" + (System.currentTimeMillis() % 100000L)) : "";
        String candidate = "archive-" + year + "-" + clean + suffix;
        if (candidate.length() > 95) {
            candidate = candidate.substring(0, 95 - suffix.length()) + suffix;
        }
        return candidate;
    }

    // -------------------------------------------------------------------------
    // Core Current-Period Evaluation & Execution Engine
    // -------------------------------------------------------------------------

    private JsonObject executeBatchForAllAuthorizedUsers(JsonObject cfg, LocalDate targetDate,
                                                         String trigger, String actorName) throws Exception {
        UserDao userDao = new UserDao();
        Group pluginGroup = new GroupDao().getActiveByName(DEFAULT_GROUP_NAME);

        // Only process active members of OpenProjectUsers who have logged in via OAuth2 at least once
        Set<String> targetUserIds = new LinkedHashSet<>();
        if (pluginGroup != null) {
            for (UserDto u : userDao.findByCriteria(new UserCriteria().setGroupId(pluginGroup.getId()), null)) {
                if (u.getDisableTimestamp() == null && !"guest".equalsIgnoreCase(u.getUsername())) {
                    JsonObject ucfg = loadUserConfig(u.getId());
                    if (ucfg.getBoolean("oauth_ever_logged_in", false)) {
                        targetUserIds.add(u.getId());
                    }
                }
            }
        }

        int totalCreated = 0;
        int totalSkipped = 0;
        int totalFailed = 0;
        JsonArrayBuilder userResults = Json.createArrayBuilder();

        for (String uid : targetUserIds) {
            User u = userDao.getById(uid);
            if (u == null || u.getDeleteDate() != null || u.getDisableDate() != null
                    || "guest".equalsIgnoreCase(u.getUsername())) {
                continue;
            }
            boolean respectDispatched = "scheduled".equals(trigger);
            JsonObject res = evaluateCurrentForUser(cfg, uid, u.getUsername(), targetDate, false, respectDispatched);
            totalCreated += res.getInt("created", 0);
            totalSkipped += res.getInt("skipped", 0);
            totalFailed += res.getInt("failed", 0);
            appendLogEntry(uid, u.getUsername(), trigger, targetDate.toString(), res);
            userResults.add(Json.createObjectBuilder()
                    .add("user_id", uid)
                    .add("username", u.getUsername())
                    .add("created", res.getInt("created", 0))
                    .add("skipped", res.getInt("skipped", 0))
                    .add("failed", res.getInt("failed", 0)));
        }

        return Json.createObjectBuilder()
                .add("date", targetDate.toString())
                .add("trigger", trigger)
                .add("actor", actorName)
                .add("created", totalCreated)
                .add("skipped", totalSkipped)
                .add("failed", totalFailed)
                .add("users", userResults)
                .build();
    }

    private JsonObject evaluateCurrentForUser(JsonObject cfg, String userId, String username,
                                              LocalDate targetDate, boolean dryRun) throws Exception {
        return evaluateCurrentForUser(cfg, userId, username, targetDate, dryRun, false);
    }

    private JsonObject evaluateCurrentForUser(JsonObject cfg, String userId, String username,
                                              LocalDate targetDate, boolean dryRun,
                                              boolean respectDispatchedHistory) throws Exception {
        String baseUrl = cfg.getString("base_url", "").trim();
        String adminToken = PluginSecretCipher.decrypt(cfg.getString("admin_api_token_enc", ""));
        if (baseUrl.isEmpty() || adminToken.isEmpty()) {
            throw new IllegalStateException("OpenProject URL and Admin API Token must be configured");
        }
        String adminAuth = OpenProjectClient.basicApiKeyHeader(adminToken);

        JsonObject userCfg = loadUserConfig(userId);
        List<JsonObject> projectList = new ArrayList<>();
        if (userCfg.containsKey("projects") && userCfg.get("projects").getValueType() == JsonValue.ValueType.ARRAY) {
            JsonArray rawProjs = userCfg.getJsonArray("projects");
            for (int i = 0; i < rawProjs.size(); i++) {
                projectList.add(rawProjs.getJsonObject(i));
            }
        }
        Set<String> optedOut = jsonStringSet(userCfg, "opted_out_templates");
        JsonObject binding = getUserBinding(cfg, userId);
        String opUserId = binding != null ? binding.getString("op_user_id", "") : "";
        String boardName = cfg.getString("board_name", DEFAULT_BOARD_NAME);

        // Zero-touch auto-selection: if user has no saved projects yet, automatically pick their newest private project
        boolean userCfgDirty = false;
        if (projectList.isEmpty() && !opUserId.isEmpty()) {
            try {
                List<JsonObject> memberPrivate = client.listUserPrivateProjectsByAdmin(baseUrl, adminAuth, opUserId);
                if (!memberPrivate.isEmpty()) {
                    JsonObject latest = memberPrivate.get(0);
                    projectList.add(Json.createObjectBuilder()
                            .add("id", String.valueOf(latest.getInt("id", 0)))
                            .add("identifier", latest.getString("identifier", ""))
                            .add("name", latest.getString("name", ""))
                            .add("board_id", "")
                            .add("board_url", "")
                            .build());
                    userCfgDirty = true;
                }
            } catch (Exception e) {
                log.warn("Auto-lookup of private projects failed for user {} (opUserId={}): {}", username, opUserId, e.getMessage());
            }
        }

        // Auto-provision year-scoped native 4-column open-only OpenProject Board BEFORE creating any tasks:
        // 1. Ensure current targetYear board exists (on-demand whenever missing or year changed)
        // 2. During December (12/01~12/31), proactively pre-create (targetYear + 1) board before 12/31
        int targetYear = targetDate.getYear();
        boolean inDecember = targetDate.getMonthValue() == 12;
        if (!dryRun && !projectList.isEmpty()) {
            List<JsonObject> updatedProjects = new ArrayList<>();
            for (JsonObject p : projectList) {
                String pid = p.getString("id", "").trim();
                String ident = p.getString("identifier", "").trim();
                String pname = p.getString("name", pid);
                String boardId = p.getString("board_id", "").trim();
                String boardUrl = p.getString("board_url", "").trim();
                int boardYear = p.getInt("board_year", 0);
                String nextBoardId = p.getString("next_board_id", "").trim();
                String nextBoardUrl = p.getString("next_board_url", "").trim();
                int nextBoardYear = p.getInt("next_board_year", 0);

                if (!pid.isEmpty()) {
                    try {
                        Map<String, Object> bRes = client.ensureNativeRoutineBoard(baseUrl, adminAuth, pid, ident, boardName, targetYear);
                        String newBoardId = String.valueOf(bRes.getOrDefault("board_id", ""));
                        String newBoardUrl = String.valueOf(bRes.getOrDefault("board_url", ""));
                        if (!newBoardId.equals(boardId) || !newBoardUrl.equals(boardUrl) || boardYear != targetYear) {
                            boardId = newBoardId;
                            boardUrl = newBoardUrl;
                            boardYear = targetYear;
                            userCfgDirty = true;
                        }
                    } catch (Exception e) {
                        log.warn("Auto-create native board ({}) failed during schedule for project {} ({}): {}", targetYear, pid, pname, e.getMessage());
                    }
                }
                if (!pid.isEmpty() && inDecember) {
                    try {
                        Map<String, Object> nbRes = client.ensureNativeRoutineBoard(baseUrl, adminAuth, pid, ident, boardName, targetYear + 1);
                        String newNextId = String.valueOf(nbRes.getOrDefault("board_id", ""));
                        String newNextUrl = String.valueOf(nbRes.getOrDefault("board_url", ""));
                        if (!newNextId.equals(nextBoardId) || !newNextUrl.equals(nextBoardUrl) || nextBoardYear != targetYear + 1) {
                            nextBoardId = newNextId;
                            nextBoardUrl = newNextUrl;
                            nextBoardYear = targetYear + 1;
                            userCfgDirty = true;
                        }
                    } catch (Exception e) {
                        log.warn("Pre-create next-year native board ({}) failed during schedule for project {} ({}): {}", targetYear + 1, pid, pname, e.getMessage());
                    }
                }
                updatedProjects.add(Json.createObjectBuilder()
                        .add("id", pid)
                        .add("identifier", ident)
                        .add("name", pname)
                        .add("board_id", boardId)
                        .add("board_url", boardUrl)
                        .add("board_year", boardYear)
                        .add("next_board_id", nextBoardId)
                        .add("next_board_url", nextBoardUrl)
                        .add("next_board_year", nextBoardYear)
                        .build());
            }
            projectList = updatedProjects;
            if (userCfgDirty) {
                JsonArrayBuilder pArr = Json.createArrayBuilder();
                for (JsonObject p : projectList) pArr.add(p);
                JsonObjectBuilder newUcfg = copyWithout(userCfg, "projects", "updated_at");
                newUcfg.add("projects", pArr).add("updated_at", System.currentTimeMillis());
                new PluginDataDao().upsert(PLUGIN_ID, COLLECTION_USER_CONFIG, userId, userId, newUcfg.build().toString());
            }
        }

        JsonArrayBuilder projectsArrB = Json.createArrayBuilder();
        for (JsonObject p : projectList) projectsArrB.add(p);
        JsonArray projects = projectsArrB.build();

        // Collect all current-period tasks for this user
        List<PerennialCalendarGenerator.GeneratedTask> tasks = new ArrayList<>();
        for (PluginData row : new PluginDataDao().findByCollection(PLUGIN_ID, COLLECTION_TEMPLATES)) {
            JsonObject tpl = parseJson(row.getValue());
            if (!tpl.getBoolean("enabled", true)) continue;
            String scope = tpl.getString("scope", "personal");
            String tid = tpl.getString("id", "");
            if ("group".equals(scope)) {
                if (optedOut.contains(tid)) continue;
            } else if (!userId.equals(tpl.getString("owner_user_id", ""))) {
                continue;
            }
            tasks.add(PerennialCalendarGenerator.generateCurrentPeriod(
                    tpl.getString("period_type", "WEEKLY"),
                    tpl.getString("custom_name", ""),
                    tpl.getString("description", ""),
                    targetDate));
        }

        int created = 0;
        int skipped = 0;
        int failed = 0;
        JsonArrayBuilder itemsArr = Json.createArrayBuilder();
        Set<String> dispatchedKeys = new LinkedHashSet<>(jsonStringSet(userCfg, "dispatched_keys"));
        boolean dispatchedDirty = false;

        for (int pIdx = 0; pIdx < projects.size(); pIdx++) {
            JsonObject proj = projects.getJsonObject(pIdx);
            String pid = proj.getString("id", "").trim();
            String pname = proj.getString("name", pid);
            if (pid.isEmpty()) continue;

            JsonObject taskType = client.resolveDefaultTaskType(baseUrl, adminAuth, pid);
            String typeName = taskType.getString("name", "Task");
            String typeHref = "/api/v3/types/" + taskType.getInt("id", 1);
            Set<String> existingKeys = client.fetchExistingWorkPackageDedupKeys(baseUrl, adminAuth, pid);

            for (PerennialCalendarGenerator.GeneratedTask gt : tasks) {
                String dedupKey = OpenProjectClient.buildDedupKey(gt.getSubject(), gt.getStartDate().getYear());
                String dispatchedKey = pid + "|" + dedupKey;
                String status;
                String errMsg = "";
                if (existingKeys.contains(dedupKey)) {
                    status = "SKIP_EXISTS";
                    skipped++;
                } else if (respectDispatchedHistory && dispatchedKeys.contains(dispatchedKey)) {
                    status = "SKIP_DISPATCHED";
                    skipped++;
                } else if (dryRun) {
                    status = "WILL_CREATE";
                    created++;
                } else {
                    try {
                        client.createWorkPackage(baseUrl, adminAuth, pid, typeHref,
                                gt.getSubject(), gt.getDescription(), gt.getStartDate(), gt.getDueDate(), opUserId);
                        existingKeys.add(dedupKey);
                        if (dispatchedKeys.add(dispatchedKey)) {
                            dispatchedDirty = true;
                        }
                        status = "CREATED";
                        created++;
                    } catch (Exception e) {
                        status = "FAILED";
                        errMsg = e.getMessage();
                        failed++;
                    }
                }

                itemsArr.add(Json.createObjectBuilder()
                        .add("project_id", pid)
                        .add("project_name", pname)
                        .add("period_type", gt.getPeriodType())
                        .add("period_code", gt.getPeriodCode())
                        .add("subject", gt.getSubject())
                        .add("start_date", gt.getStartDate().toString())
                        .add("due_date", gt.getDueDate().toString())
                        .add("type_name", typeName)
                        .add("assignee_op_user_id", opUserId)
                        .add("status", status)
                        .add("error", errMsg));
            }
        }

        if (!dryRun && dispatchedDirty) {
            int minKeepYear = targetYear - 1;
            Set<String> pruned = new LinkedHashSet<>();
            for (String k : dispatchedKeys) {
                int lastBar = k.lastIndexOf('|');
                int yr = 0;
                if (lastBar >= 0 && lastBar + 1 < k.length()) {
                    try {
                        yr = Integer.parseInt(k.substring(lastBar + 1));
                    } catch (NumberFormatException ignored) {
                    }
                }
                if (yr == 0 || yr >= minKeepYear) {
                    pruned.add(k);
                }
            }
            JsonObject latestUcfg = loadUserConfig(userId);
            JsonObjectBuilder upd = copyWithout(latestUcfg, "dispatched_keys", "updated_at");
            upd.add("dispatched_keys", toJsonArray(pruned)).add("updated_at", System.currentTimeMillis());
            new PluginDataDao().upsert(PLUGIN_ID, COLLECTION_USER_CONFIG, userId, userId, upd.build().toString());
        }

        return Json.createObjectBuilder()
                .add("dry_run", dryRun)
                .add("date", targetDate.toString())
                .add("username", username)
                .add("created", created)
                .add("skipped", skipped)
                .add("failed", failed)
                .add("items", itemsArr)
                .build();
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private String ensurePluginGroup(String actorUserId) {
        GroupDao groupDao = new GroupDao();
        Group existing = groupDao.getActiveByName(DEFAULT_GROUP_NAME);
        if (existing != null) {
            return existing.getId();
        }
        Group g = new Group();
        g.setName(DEFAULT_GROUP_NAME);
        g.setDescription(DEFAULT_GROUP_DESC);
        return groupDao.create(g, actorUserId);
    }

    private JsonObject loadGlobalConfig() {
        PluginData row = new PluginDataDao().getByKey(PLUGIN_ID, COLLECTION_CONFIG, KEY_GLOBAL);
        return row != null ? parseJson(row.getValue()) : Json.createObjectBuilder().build();
    }

    private void saveGlobalConfig(JsonObject obj, String actorUserId) {
        new PluginDataDao().upsert(PLUGIN_ID, COLLECTION_CONFIG, KEY_GLOBAL, actorUserId, obj.toString());
    }

    private JsonObject loadUserConfig(String userId) {
        PluginData row = new PluginDataDao().getByKey(PLUGIN_ID, COLLECTION_USER_CONFIG, userId);
        if (row != null) {
            return parseJson(row.getValue());
        }
        return Json.createObjectBuilder()
                .add("projects", Json.createArrayBuilder())
                .add("opted_out_templates", Json.createArrayBuilder())
                .add("custom_csv_items", Json.createArrayBuilder())
                .build();
    }

    private JsonObject getUserBinding(JsonObject cfg, String userId) {
        if (cfg.containsKey("user_bindings") && cfg.get("user_bindings").getValueType() == JsonValue.ValueType.OBJECT) {
            JsonObject bindings = cfg.getJsonObject("user_bindings");
            if (bindings.containsKey(userId) && bindings.get(userId).getValueType() == JsonValue.ValueType.OBJECT) {
                return bindings.getJsonObject(userId);
            }
        }
        return null;
    }

    private void markUserOAuthLoggedIn(String userId) {
        JsonObject cur = loadUserConfig(userId);
        if (cur.getBoolean("oauth_ever_logged_in", false)) {
            return;
        }
        JsonObjectBuilder b = copyWithout(cur, "oauth_ever_logged_in", "updated_at");
        b.add("oauth_ever_logged_in", true).add("updated_at", System.currentTimeMillis());
        new PluginDataDao().upsert(PLUGIN_ID, COLLECTION_USER_CONFIG, userId, userId, b.build().toString());
    }

    private void upsertUserBinding(String userId, String opUid, String opLogin, String opName, String actor) {
        JsonObject cfg = loadGlobalConfig();
        JsonObject existingBindings = cfg.containsKey("user_bindings") && cfg.get("user_bindings").getValueType() == JsonValue.ValueType.OBJECT
                ? cfg.getJsonObject("user_bindings")
                : Json.createObjectBuilder().build();
        JsonObjectBuilder b = copyWithout(existingBindings, userId);
        b.add(userId, Json.createObjectBuilder()
                .add("op_user_id", opUid)
                .add("op_login", Strings.nullToEmpty(opLogin))
                .add("op_name", Strings.nullToEmpty(opName)));
        JsonObjectBuilder updated = copyWithout(cfg, "user_bindings");
        updated.add("user_bindings", b);
        saveGlobalConfig(updated.build(), actor);
    }

    private void appendLogEntry(String userId, String username, String trigger, String dateStr, JsonObject result) {
        long now = System.currentTimeMillis();
        String key = now + "-" + UUID.randomUUID().toString().substring(0, 8);
        JsonObject entry = Json.createObjectBuilder()
                .add("id", key)
                .add("timestamp", now)
                .add("user_id", userId)
                .add("username", username)
                .add("trigger", trigger)
                .add("date", dateStr)
                .add("created", result.getInt("created", 0))
                .add("skipped", result.getInt("skipped", 0))
                .add("failed", result.getInt("failed", 0))
                .build();
        new PluginDataDao().upsert(PLUGIN_ID, COLLECTION_LOGS, key, userId, entry.toString());
    }

    private static EphemeralOAuthToken getValidUserOAuthToken(String userId) {
        EphemeralOAuthToken tok = USER_OAUTH_TOKENS.get(userId);
        if (tok != null && tok.isExpired()) {
            USER_OAUTH_TOKENS.remove(userId);
            return null;
        }
        return tok;
    }

    private static void cleanupExpiredOAuthStates() {
        long now = System.currentTimeMillis();
        OAUTH_STATES.entrySet().removeIf(e -> (now - e.getValue().createdAt) > OAUTH_STATE_TTL_MS);
    }

    private static String randomUrlSafe(int bytes) {
        byte[] buf = new byte[bytes];
        SECURE_RANDOM.nextBytes(buf);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
    }

    private static String s256Challenge(String verifier) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        byte[] digest = sha.digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    }

    private static String oauthCallbackHtml(boolean ok, String detail) {
        String safeDetail = Strings.nullToEmpty(detail)
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
        return "<!DOCTYPE html><html><head><meta charset=\"UTF-8\"><title>OpenProject OAuth2</title></head>"
                + "<body style=\"font-family:sans-serif;padding:24px;text-align:center;\">"
                + "<p>" + (ok ? "OpenProject login succeeded. Closing window..." : ("OpenProject login failed: " + safeDetail)) + "</p>"
                + "<script>"
                + "if (window.opener) { window.opener.postMessage({ type: 'openproject-oauth-done', ok: " + ok + ", detail: \"" + safeDetail + "\" }, window.location.origin); }"
                + (ok ? "window.close();" : "")
                + "</script></body></html>";
    }

    private static LocalDate parseDateOrToday(String raw) {
        if (!Strings.isNullOrEmpty(raw)) {
            try {
                return LocalDate.parse(raw.trim());
            } catch (Exception ignored) {
            }
        }
        return LocalDate.now();
    }

    private static JsonObject parseJson(String raw) {
        if (Strings.isNullOrEmpty(raw)) {
            return Json.createObjectBuilder().build();
        }
        try (JsonReader r = Json.createReader(new StringReader(raw))) {
            return r.readObject();
        } catch (Exception e) {
            return Json.createObjectBuilder().build();
        }
    }

    private static Set<String> jsonStringSet(JsonObject obj, String key) {
        Set<String> set = new LinkedHashSet<>();
        if (obj != null && obj.containsKey(key) && obj.get(key).getValueType() == JsonValue.ValueType.ARRAY) {
            JsonArray arr = obj.getJsonArray(key);
            for (int i = 0; i < arr.size(); i++) {
                if (arr.get(i).getValueType() == JsonValue.ValueType.STRING) {
                    String s = arr.getString(i).trim();
                    if (!s.isEmpty()) set.add(s);
                }
            }
        }
        return set;
    }

    private static JsonArrayBuilder toJsonArray(Set<String> items) {
        JsonArrayBuilder arr = Json.createArrayBuilder();
        for (String s : items) {
            arr.add(s);
        }
        return arr;
    }

    private static JsonObjectBuilder copyWithout(JsonObject src, String... excludedKeys) {
        Set<String> excl = new HashSet<>();
        for (String k : excludedKeys) excl.add(k);
        JsonObjectBuilder b = Json.createObjectBuilder();
        if (src != null) {
            for (String k : src.keySet()) {
                if (!excl.contains(k)) {
                    b.add(k, src.get(k));
                }
            }
        }
        return b;
    }

    private static String enc(String s) {
        return URLEncoder.encode(Strings.nullToEmpty(s), StandardCharsets.UTF_8);
    }

    private static PluginResult error(int status, String type, String message) {
        return PluginResult.error(status, Json.createObjectBuilder()
                .add("type", type)
                .add("message", Strings.nullToEmpty(message))
                .build());
    }
}

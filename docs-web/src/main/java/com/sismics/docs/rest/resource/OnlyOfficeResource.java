package com.sismics.docs.rest.resource;

import com.google.common.base.Strings;
import com.sismics.docs.core.constant.AuditLogType;
import com.sismics.docs.core.constant.PermType;
import com.sismics.docs.core.dao.AclDao;
import com.sismics.docs.core.dao.DocumentDao;
import com.sismics.docs.core.dao.FileDao;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.dao.dto.DocumentDto;
import com.sismics.docs.core.model.context.AppContext;
import com.sismics.docs.core.model.jpa.Document;
import com.sismics.docs.core.model.jpa.File;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.service.OnlyOfficeService;
import com.sismics.docs.core.service.SystemRestoreState;
import com.sismics.docs.core.util.AuditLogUtil;
import com.sismics.docs.core.util.ConfigUtil;
import com.sismics.docs.core.util.DirectoryUtil;
import com.sismics.docs.core.util.EncryptionUtil;
import com.sismics.docs.core.util.FileUtil;
import com.sismics.docs.core.util.OnlyOfficeJwtUtil;
import com.sismics.docs.core.util.OnlyOfficeSessionTracker;
import com.sismics.docs.rest.constant.BaseFunction;
import com.sismics.rest.exception.ClientException;
import com.sismics.rest.exception.ForbiddenClientException;
import com.sismics.rest.exception.ServerException;
import com.sismics.util.context.ThreadLocalContext;

import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonReader;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * OnlyOffice Document Server integration REST endpoints:
 * - GET /api/onlyoffice/config/{id}: issues signed editor config (authenticated non-guest users only)
 * - GET /api/onlyoffice/download/{id}?token=...: serves decrypted file stream to OnlyOffice
 * - POST /api/onlyoffice/callback?token=...: verifies HS256 JWT + file token, tracks active co-editors,
 *   and creates a new file version attributed to original owner on status=2 final save.
 */
@Path("/onlyoffice")
public class OnlyOfficeResource extends BaseResource {
    private static final Logger log = LoggerFactory.getLogger(OnlyOfficeResource.class);
    private static final long FILE_TOKEN_TTL_SECONDS = 24L * 60L * 60L; // 24h for long editing sessions
    private static final ConcurrentHashMap<String, Object> DOCUMENT_SAVE_LOCKS = new ConcurrentHashMap<>();

    private static final Map<String, String> LOCALE_MAP = Map.ofEntries(
            Map.entry("zh_tw", "zh-TW"),
            Map.entry("zh-tw", "zh-TW"),
            Map.entry("zh_cn", "zh-CN"),
            Map.entry("zh-cn", "zh-CN"),
            Map.entry("pt_br", "pt-BR"),
            Map.entry("pt-br", "pt-BR"),
            Map.entry("sq_al", "sq"),
            Map.entry("ja", "ja"),
            Map.entry("vi", "vi"),
            Map.entry("de", "de"),
            Map.entry("fr", "fr"),
            Map.entry("es", "es"),
            Map.entry("it", "it"),
            Map.entry("pt", "pt"),
            Map.entry("pl", "pl"),
            Map.entry("ru", "ru"),
            Map.entry("el", "el"),
            Map.entry("sr", "sr-Latn-RS"),
            Map.entry("en", "en")
    );

    /**
     * Issues a signed OnlyOffice editor configuration for an authenticated non-guest user.
     */
    @GET
    @Path("config/{id: [a-z0-9\\-]+}")
    public Response getEditorConfig(
            @PathParam("id") String fileId,
            @QueryParam("mode") String requestedMode,
            @QueryParam("lang") String lang,
            @QueryParam("theme") String theme) {
        if (!authenticate() || principal.isGuest() || "guest".equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }

        ConfigUtil.OnlyOfficeConfig cfg = ConfigUtil.getOnlyOfficeConfig();
        if (!cfg.isOperational()) {
            throw new ClientException("OnlyOfficeDisabled", "OnlyOffice online editing is not enabled");
        }

        FileDao fileDao = new FileDao();
        File file = fileDao.getActiveById(fileId);
        if (file == null || Strings.isNullOrEmpty(file.getDocumentId())) {
            throw new NotFoundException();
        }

        List<String> targetIdList = getTargetIdList(null);
        DocumentDao documentDao = new DocumentDao();
        DocumentDto documentDto = documentDao.getDocument(file.getDocumentId(), PermType.READ, targetIdList);
        if (documentDto == null) {
            throw new NotFoundException();
        }

        String ext = OnlyOfficeJwtUtil.getExtension(file.getName());
        String documentType = OnlyOfficeJwtUtil.getDocumentType(ext);
        boolean isPdf = "pdf".equals(documentType);
        if (documentType == null || (!isPdf && !OnlyOfficeJwtUtil.isViewableExtension(ext))) {
            throw new ClientException("UnsupportedFileType", "This file format is not supported by OnlyOffice");
        }

        boolean writable = new AclDao().checkPermission(file.getDocumentId(), PermType.WRITE, targetIdList);
        boolean editableExt = OnlyOfficeJwtUtil.isEditableExtension(ext);
        boolean editTypeAllowed = cfg.isEditableTypeAllowed(documentType);
        boolean impersonating = isCurrentRequestImpersonating();
        boolean readOnlyMaintenance = SystemRestoreState.isBackingUp() || SystemRestoreState.isRestoring();

        com.sismics.docs.core.util.DownloadPolicyService.Decision downloadDecision =
                com.sismics.docs.core.util.DownloadPolicyService.evaluate(
                        file.getDocumentId(),
                        documentDto.getUserId(),
                        documentDto.isAllowDownload(),
                        file.getUserId(),
                        principal != null ? principal.getId() : null,
                        canManageTags(),
                        false,
                        true);
        boolean lockedReadOnlyByTag = downloadDecision.isBlockedByTag() && !downloadDecision.isExempt();

        String effectiveMode;
        if (lockedReadOnlyByTag) {
            if (isPdf) {
                throw new ForbiddenClientException("BlockDownloadEditForbidden",
                        "Online editing is disabled for documents under a download-restricted tag");
            }
            effectiveMode = "view";
        } else if (isPdf) {
            if (!editTypeAllowed) {
                throw new ClientException("OnlyOfficeFormatEditDisabled", "PDF editing is disabled in OnlyOffice configuration");
            }
            if ("view".equalsIgnoreCase(requestedMode)) {
                throw new ClientException("UnsupportedFileType", "PDF view-only mode uses the built-in PDF viewer");
            }
            if (!file.isLatestVersion()) {
                throw new ClientException("OnlyLatestVersionEditable", "Only the latest version of a file can be edited");
            }
            if (impersonating) {
                throw new ForbiddenClientException("ImpersonationActionForbidden", "Online editing is disabled while impersonating");
            }
            if (readOnlyMaintenance) {
                return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                        .entity(Json.createObjectBuilder()
                                .add("type", "SystemBackupReadOnly")
                                .add("message", "System is currently in backup or restore mode")
                                .build())
                        .build();
            }
            if (!writable) {
                throw new ForbiddenClientException("ForbiddenError", "Write permission is required to edit this document");
            }
            effectiveMode = "edit";
        } else if ("edit".equalsIgnoreCase(requestedMode)) {
            if (!file.isLatestVersion()) {
                throw new ClientException("OnlyLatestVersionEditable", "Only the latest version of a file can be edited");
            }
            if (!editableExt) {
                throw new ClientException("UnsupportedEditFormat", "This file format is view-only in OnlyOffice");
            }
            if (!editTypeAllowed) {
                throw new ClientException("OnlyOfficeFormatEditDisabled",
                        "Online editing for this file type is disabled in OnlyOffice configuration");
            }
            if (impersonating) {
                throw new ForbiddenClientException("ImpersonationActionForbidden", "Online editing is disabled while impersonating");
            }
            if (readOnlyMaintenance) {
                return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                        .entity(Json.createObjectBuilder()
                                .add("type", "SystemBackupReadOnly")
                                .add("message", "System is currently in backup or restore mode")
                                .build())
                        .build();
            }
            if (!writable) {
                throw new ForbiddenClientException("ForbiddenError", "Write permission is required to edit this document");
            }
            effectiveMode = "edit";
        } else if ("view".equalsIgnoreCase(requestedMode)) {
            effectiveMode = "view";
        } else {
            effectiveMode = (writable && editableExt && editTypeAllowed && file.isLatestVersion() && !impersonating && !readOnlyMaintenance)
                    ? "edit"
                    : "view";
        }

        boolean isEditMode = "edit".equals(effectiveMode);
        boolean canDownload = downloadDecision.isAllowed();

        // Determine callback base URL reachable by OnlyOffice Document Server
        String callbackBase = resolveCallbackBaseUrl(cfg);
        String fileToken = OnlyOfficeJwtUtil.signFileAccessToken(
                file.getId(), file.getDocumentId(), principal.getId(), effectiveMode,
                FILE_TOKEN_TTL_SECONDS, cfg.getJwtSecret());
        String encodedToken = URLEncoder.encode(fileToken, StandardCharsets.UTF_8);

        String downloadUrl = callbackBase + "/api/onlyoffice/download/" + file.getId() + "?token=" + encodedToken;
        String callbackUrl = callbackBase + "/api/onlyoffice/callback?token=" + encodedToken;

        User currentUser = new UserDao().getById(principal.getId());
        String displayName = (currentUser != null && !Strings.isNullOrEmpty(currentUser.getName()))
                ? currentUser.getName().trim()
                : principal.getName();

        String docKey = OnlyOfficeJwtUtil.buildDocumentKey(file.getId(), file.getCreateDate());
        String mappedLang = mapOnlyOfficeLang(lang);
        String uiTheme = "dark".equalsIgnoreCase(theme) ? "theme-dark" : "theme-classic-light";

        JsonObjectBuilder permissionsBuilder = Json.createObjectBuilder()
                .add("edit", isEditMode)
                .add("download", canDownload)
                .add("print", canDownload)
                .add("copy", canDownload)
                .add("comment", isEditMode)
                .add("review", isEditMode);
        if (isPdf) {
            permissionsBuilder.add("fillForms", isEditMode);
        }

        JsonObject documentObj = Json.createObjectBuilder()
                .add("fileType", ext)
                .add("key", docKey)
                .add("title", file.getName() != null ? file.getName() : ("file." + ext))
                .add("url", downloadUrl)
                .add("permissions", permissionsBuilder)
                .build();

        JsonObject customizationObj = Json.createObjectBuilder()
                .add("autosave", false)
                .add("forcesave", true)
                .add("compactHeader", false)
                .add("uiTheme", uiTheme)
                .build();

        JsonObjectBuilder editorConfigBuilder = Json.createObjectBuilder()
                .add("mode", effectiveMode)
                .add("lang", mappedLang)
                .add("user", Json.createObjectBuilder()
                        .add("id", principal.getId())
                        .add("name", displayName))
                .add("customization", customizationObj);
        if (isEditMode) {
            editorConfigBuilder.add("coEditing", Json.createObjectBuilder()
                    .add("mode", "strict")
                    .add("change", false));
            editorConfigBuilder.add("callbackUrl", callbackUrl);
        }
        JsonObject editorConfigObj = editorConfigBuilder.build();

        JsonObject unsignedConfig = Json.createObjectBuilder()
                .add("documentType", documentType)
                .add("type", "desktop")
                .add("document", documentObj)
                .add("editorConfig", editorConfigObj)
                .build();

        String configJwt = OnlyOfficeJwtUtil.signJwt(unsignedConfig, cfg.getJwtSecret());

        JsonObject signedConfig = Json.createObjectBuilder()
                .add("documentType", documentType)
                .add("type", "desktop")
                .add("document", documentObj)
                .add("editorConfig", editorConfigObj)
                .add("token", configJwt)
                .build();

        String versionLabel = !Strings.isNullOrEmpty(file.getVersionLabel())
                ? file.getVersionLabel()
                : ("v" + ((file.getVersion() != null ? file.getVersion() : 0) + 1) + ".0");

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("public_url", cfg.getPublicUrl())
                .add("script_url", cfg.getPublicUrl() + "/web-apps/apps/api/documents/api.js")
                .add("mode", effectiveMode)
                .add("document_id", documentDto.getId())
                .add("document_title", documentDto.getTitle())
                .add("file_id", file.getId())
                .add("file_name", file.getName() != null ? file.getName() : "")
                .add("file_version", versionLabel)
                .add("can_download", canDownload)
                .add("editing_users_count", OnlyOfficeSessionTracker.getEditingUserCount(file.getId()))
                .add("config", signedConfig);

        return Response.ok().entity(response.build()).build();
    }

    /**
     * Streams a file (transparently decrypted if encrypted storage is active) to OnlyOffice Document Server,
     * authenticated strictly via short-lived single-file signed token (no browser cookie required).
     */
    @GET
    @Path("download/{id: [a-z0-9\\-]+}")
    @Produces(MediaType.WILDCARD)
    public Response downloadForOnlyOffice(
            @PathParam("id") String fileId,
            @QueryParam("token") String token) {
        ConfigUtil.OnlyOfficeConfig cfg = ConfigUtil.getOnlyOfficeConfig();
        if (!cfg.isOperational()) {
            throw new ForbiddenClientException("OnlyOfficeDisabled", "OnlyOffice is not enabled");
        }

        OnlyOfficeJwtUtil.FileAccessClaims claims;
        try {
            claims = OnlyOfficeJwtUtil.verifyFileAccessToken(token, cfg.getJwtSecret());
        } catch (SecurityException e) {
            throw new ForbiddenClientException("InvalidOnlyOfficeToken", e.getMessage());
        }
        if (!fileId.equals(claims.getFileId())) {
            throw new ForbiddenClientException("InvalidOnlyOfficeToken", "Token file ID mismatch");
        }

        File file = new FileDao().getActiveById(fileId);
        if (file == null || !claims.getDocumentId().equals(file.getDocumentId())) {
            throw new NotFoundException();
        }

        User owner = new UserDao().getById(file.getUserId());
        if (owner == null) {
            throw new NotFoundException();
        }

        java.nio.file.Path storedFile = DirectoryUtil.getStorageDirectory(file).resolve(file.getName());
        if (!Files.exists(storedFile)) {
            throw new NotFoundException();
        }

        StreamingOutput stream = output -> {
            try (InputStream is = EncryptionUtil.decryptInputStream(Files.newInputStream(storedFile), owner.getPrivateKey())) {
                is.transferTo(output);
            } catch (Exception e) {
                throw new IOException("Error streaming file for OnlyOffice", e);
            }
        };

        String encodedName = URLEncoder.encode(file.getName(), StandardCharsets.UTF_8).replace("+", "%20");
        return Response.ok(stream, file.getMimeType() != null ? file.getMimeType() : MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encodedName)
                .build();
    }

    /**
     * Receives OnlyOffice Document Server save/status callbacks.
     * Enforces BOTH our single-file callback token AND OnlyOffice's HS256 JWT signature.
     */
    @POST
    @Path("callback")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response handleCallback(
            @QueryParam("token") String fileToken,
            String rawBody) {
        ConfigUtil.OnlyOfficeConfig cfg = ConfigUtil.getOnlyOfficeConfig();
        if (!cfg.isOperational()) {
            return Response.status(Response.Status.FORBIDDEN)
                    .entity(Json.createObjectBuilder().add("error", 1).build()).build();
        }

        OnlyOfficeJwtUtil.FileAccessClaims claims;
        try {
            claims = OnlyOfficeJwtUtil.verifyFileAccessToken(fileToken, cfg.getJwtSecret());
        } catch (SecurityException e) {
            throw new ForbiddenClientException("InvalidOnlyOfficeToken", e.getMessage());
        }

        JsonObject bodyJson;
        try (JsonReader reader = Json.createReader(new StringReader(Strings.nullToEmpty(rawBody)))) {
            bodyJson = reader.readObject();
        } catch (Exception e) {
            throw new ClientException("ValidationError", "Invalid JSON callback body");
        }

        // Mandatory HS256 JWT verification from Authorization header or body.token
        String ooJwt = extractBearerToken();
        if (Strings.isNullOrEmpty(ooJwt) && bodyJson.containsKey("token")
                && bodyJson.get("token").getValueType() == JsonValue.ValueType.STRING) {
            ooJwt = bodyJson.getString("token");
        }
        if (Strings.isNullOrEmpty(ooJwt)) {
            throw new ForbiddenClientException("InvalidOnlyOfficeJwt", "Missing OnlyOffice HS256 JWT");
        }

        JsonObject verifiedPayload;
        try {
            JsonObject jwtClaims = OnlyOfficeJwtUtil.verifyJwt(ooJwt, cfg.getJwtSecret());
            // OnlyOffice Authorization header JWT wraps callback fields inside "payload"
            if (jwtClaims.containsKey("payload") && jwtClaims.get("payload").getValueType() == JsonValue.ValueType.OBJECT) {
                verifiedPayload = jwtClaims.getJsonObject("payload");
            } else {
                verifiedPayload = jwtClaims;
            }
        } catch (SecurityException e) {
            throw new ForbiddenClientException("InvalidOnlyOfficeJwt", e.getMessage());
        }

        int status = verifiedPayload.getInt("status", -1);
        List<String> callbackUsers = extractStringList(verifiedPayload, "users");

        // status 1: document is currently being edited
        if (status == 1) {
            OnlyOfficeSessionTracker.recordEditingUsers(claims.getFileId(), callbackUsers);
            return Response.ok().entity(Json.createObjectBuilder().add("error", 0).build()).build();
        }

        // status 2 or 4: all editors closed the session (explicit-save mode: never create a version on close;
        // changes are persisted ONLY when the user explicitly clicks Save / Ctrl+S via status=6 forcesavetype=1)
        if (status == 2 || status == 4) {
            OnlyOfficeSessionTracker.clearSession(claims.getFileId());
            return Response.ok().entity(Json.createObjectBuilder().add("error", 0).build()).build();
        }

        // status 3 or 7: OnlyOffice reported a saving error
        if (status == 3 || status == 7) {
            log.warn("OnlyOffice reported error status {} for file {}", status, claims.getFileId());
            OnlyOfficeSessionTracker.clearSession(claims.getFileId());
            return Response.ok().entity(Json.createObjectBuilder().add("error", 0).build()).build();
        }

        // status 6: ForceSave — ONLY persist when explicitly triggered by user clicking Save / Ctrl+S (forcesavetype == 1).
        // Server background auto-assembly timers (forcesavetype == 2) are acknowledged without creating a version.
        if (status == 6) {
            int forceSaveType = verifiedPayload.getInt("forcesavetype", -1);
            if (forceSaveType != 1) {
                return Response.ok().entity(Json.createObjectBuilder().add("error", 0).build()).build();
            }
            if (SystemRestoreState.isBackingUp() || SystemRestoreState.isRestoring()) {
                log.warn("Rejecting OnlyOffice save callback for file {} during backup/restore", claims.getFileId());
                return Response.ok().entity(Json.createObjectBuilder().add("error", 1).build()).build();
            }
            if (!"edit".equals(claims.getMode())) {
                log.warn("Rejecting OnlyOffice save callback for view-only token on file {}", claims.getFileId());
                return Response.ok().entity(Json.createObjectBuilder().add("error", 1).build()).build();
            }

            String downloadUrl = verifiedPayload.getString("url", "");
            if (Strings.isNullOrEmpty(downloadUrl)) {
                return Response.ok().entity(Json.createObjectBuilder().add("error", 1).build()).build();
            }

            Object lock = DOCUMENT_SAVE_LOCKS.computeIfAbsent(claims.getDocumentId(), k -> new Object());
            synchronized (lock) {
                java.nio.file.Path tempFile = null;
                try {
                    FileDao fileDao = new FileDao();
                    File originalFile = fileDao.getActiveById(claims.getFileId());
                    Document doc = new DocumentDao().getById(claims.getDocumentId());
                    if (originalFile == null || doc == null || !claims.getDocumentId().equals(originalFile.getDocumentId())) {
                        OnlyOfficeSessionTracker.clearSession(claims.getFileId());
                        return Response.ok().entity(Json.createObjectBuilder().add("error", 1).build()).build();
                    }

                    // Download edited binary via SSRF-whitelisted OnlyOfficeService (supports self-signed HTTPS & internal rewrite)
                    tempFile = AppContext.getInstance().getFileService().createTemporaryFile(originalFile.getName());
                    long fileSize = OnlyOfficeService.downloadEditedFile(downloadUrl, cfg, tempFile);

                    // Find the current latest version in this version chain
                    File currentLatest = originalFile;
                    if (!Strings.isNullOrEmpty(originalFile.getVersionId())) {
                        List<File> versions = fileDao.getByVersionId(originalFile.getVersionId());
                        currentLatest = versions.stream()
                                .filter(f -> f.getDeleteDate() == null && f.isLatestVersion())
                                .findFirst()
                                .orElseGet(() -> versions.stream()
                                        .filter(f -> f.getDeleteDate() == null)
                                        .max(Comparator.comparingInt(f -> f.getVersion() != null ? f.getVersion() : 0))
                                        .orElse(originalFile));
                    }

                    // Resolve actual co-editors for Audit Log while preserving original file owner for storage/quota consistency
                    UserDao userDao = new UserDao();
                    Set<String> editorLabels = new LinkedHashSet<>();
                    String actorUserId = null;
                    for (String uid : callbackUsers) {
                        User u = userDao.getById(uid);
                        if (u != null) {
                            if (actorUserId == null) {
                                actorUserId = u.getId();
                            }
                            editorLabels.add(formatEditorLabel(u));
                        }
                    }
                    if (actorUserId == null) {
                        User initiator = userDao.getById(claims.getUserId());
                        if (initiator != null) {
                            actorUserId = initiator.getId();
                            editorLabels.add(formatEditorLabel(initiator));
                        } else {
                            actorUserId = originalFile.getUserId();
                        }
                    }

                    // Repeated Ctrl+S clicks within the same open session merge in-place into the session's newly created version
                    // (never mutating the pre-session version, and never overwriting a concurrent manual web upload).
                    String sessionSavedFileId = OnlyOfficeSessionTracker.getSessionSavedFileId(originalFile.getId());
                    if (sessionSavedFileId != null && sessionSavedFileId.equals(currentLatest.getId())) {
                        String auditMessage = buildOnlyOfficeAuditMessage(
                                doc.getId(), originalFile.getName(), editorLabels, false);
                        FileUtil.swapFile(
                                currentLatest,
                                originalFile.getName(),
                                tempFile,
                                fileSize,
                                doc.getLanguage());
                        tempFile = null; // Owned & cleaned up by FileUpdatedAsyncEvent
                        AuditLogUtil.create(currentLatest, AuditLogType.UPDATE, actorUserId, auditMessage);
                    } else {
                        boolean concurrentSave = !currentLatest.getId().equals(originalFile.getId());
                        String auditMessage = buildOnlyOfficeAuditMessage(
                                doc.getId(), originalFile.getName(), editorLabels, concurrentSave);
                        String newFileId = FileUtil.createFile(
                                originalFile.getName(),
                                currentLatest.getId(),
                                tempFile,
                                fileSize,
                                doc.getLanguage(),
                                originalFile.getUserId(),
                                doc.getId(),
                                actorUserId,
                                auditMessage,
                                true);
                        tempFile = null; // Owned & cleaned up by FileCreatedAsyncEvent
                        OnlyOfficeSessionTracker.setSessionSavedFileId(originalFile.getId(), newFileId);
                    }

                    ThreadLocalContext.get().getEntityManager().flush();
                    return Response.ok().entity(Json.createObjectBuilder().add("error", 0).build()).build();
                } catch (SecurityException e) {
                    cleanupTemp(tempFile);
                    log.warn("Blocked unsafe OnlyOffice callback download for file {}: {}", claims.getFileId(), e.getMessage());
                    return Response.ok().entity(Json.createObjectBuilder().add("error", 1).build()).build();
                } catch (Exception e) {
                    cleanupTemp(tempFile);
                    log.error("Failed to save OnlyOffice edited version for file " + claims.getFileId(), e);
                    return Response.ok().entity(Json.createObjectBuilder().add("error", 1).build()).build();
                }
            }
        }

        // Other informational statuses acknowledged cleanly
        return Response.ok().entity(Json.createObjectBuilder().add("error", 0).build()).build();
    }

    private String resolveCallbackBaseUrl(ConfigUtil.OnlyOfficeConfig cfg) {
        return resolveOnlyOfficeCallbackBaseUrl(cfg);
    }

    private String extractBearerToken() {
        if (request == null) {
            return null;
        }
        String auth = request.getHeader("Authorization");
        if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return auth.substring(7).trim();
        }
        return null;
    }

    private static List<String> extractStringList(JsonObject obj, String key) {
        List<String> out = new ArrayList<>();
        if (obj == null || !obj.containsKey(key) || obj.get(key).getValueType() != JsonValue.ValueType.ARRAY) {
            return out;
        }
        JsonArray arr = obj.getJsonArray(key);
        for (JsonValue v : arr) {
            if (v.getValueType() == JsonValue.ValueType.STRING) {
                String s = ((JsonString) v).getString().trim();
                if (!s.isEmpty()) {
                    out.add(s);
                }
            }
        }
        return out;
    }

    private static String mapOnlyOfficeLang(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "en";
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (LOCALE_MAP.containsKey(lower)) {
            return LOCALE_MAP.get(lower);
        }
        int sep = lower.indexOf('_');
        if (sep < 0) {
            sep = lower.indexOf('-');
        }
        if (sep > 0) {
            String prefix = lower.substring(0, sep);
            if (LOCALE_MAP.containsKey(prefix)) {
                return LOCALE_MAP.get(prefix);
            }
        }
        return "en";
    }

    private static String formatEditorLabel(User u) {
        if (!Strings.isNullOrEmpty(u.getName())) {
            return u.getName().trim() + " (" + u.getUsername() + ")";
        }
        return u.getUsername();
    }

    private static String buildOnlyOfficeAuditMessage(
            String documentId, String fileName, Set<String> editorLabels, boolean concurrentSave) {
        StringBuilder sb = new StringBuilder();
        if (!Strings.isNullOrEmpty(documentId)) {
            sb.append(documentId);
        }
        sb.append("[OnlyOffice");
        if (concurrentSave) {
            sb.append(" Concurrent");
        }
        sb.append("] ").append(fileName != null ? fileName : "");
        if (!editorLabels.isEmpty()) {
            sb.append(" (Editors: ").append(String.join(", ", editorLabels)).append(')');
        }
        if (sb.length() > 980) {
            return sb.substring(0, 977) + "...";
        }
        return sb.toString();
    }

    private static void cleanupTemp(java.nio.file.Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
            }
        }
    }
}

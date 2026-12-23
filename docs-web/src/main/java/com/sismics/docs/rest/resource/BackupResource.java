package com.sismics.docs.rest.resource;

import com.google.common.base.Strings;
import com.sismics.docs.core.constant.AuditLogType;
import com.sismics.docs.core.dao.AuditLogDao;
import com.sismics.docs.core.dao.AuthenticationTokenDao;
import com.sismics.docs.core.model.jpa.AuditLog;
import com.sismics.docs.core.model.jpa.AuthenticationToken;
import com.sismics.docs.core.service.BackupService;
import com.sismics.docs.core.service.BackupService.BackupInfo;
import com.sismics.docs.core.service.ResticBackupService;
import com.sismics.docs.core.service.ResticBackupService.InvalidPasswordException;
import com.sismics.docs.core.service.ResticBackupService.PasswordRequiredException;
import com.sismics.docs.core.service.ResticBackupService.ResticStatus;
import com.sismics.docs.core.service.ResticBackupService.SnapshotItem;
import com.sismics.docs.core.service.SystemRestoreState;
import com.sismics.docs.core.util.ConfigUtil;
import com.sismics.docs.rest.constant.BaseFunction;
import com.sismics.rest.exception.ForbiddenClientException;
import com.sismics.rest.exception.ServerException;
import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import org.glassfish.jersey.media.multipart.FormDataBodyPart;
import org.glassfish.jersey.media.multipart.FormDataParam;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * Backup and restore REST resource (lightweight ZIP + Restic full backup/restore).
 */
@Path("/backup")
public class BackupResource extends BaseResource {
    private static final Logger log = LoggerFactory.getLogger(BackupResource.class);

    /**
     * Returns system backup statistics and current configuration status.
     */
    @GET
    @Path("/info")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getInfo() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        BackupService backupService = new BackupService();
        BackupInfo info = backupService.getBackupInfo();

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("database_driver", info.databaseDriver)
                .add("file_encrypt", info.fileEncrypt)
                .add("file_encrypt_locked", info.fileEncryptLocked)
                .add("file_delete", info.fileDelete)
                .add("file_duplicate", info.fileDuplicate)
                .add("file_download", info.fileDownload)
                .add("document_count", info.documentCount)
                .add("file_count", info.fileCount)
                .add("storage_size_bytes", info.storageSizeBytes)
                .add("storage_path", info.storagePath != null ? info.storagePath : "")
                .add("maintenance_mode", isDirectAdminMaintenanceEnabled());

        return Response.ok(response.build()).build();
    }

    /**
     * Exports lightweight database & configuration backup archive as a streaming ZIP download.
     * Supports an optional single-line {@code note} (max 200 chars) stored in {@code manifest.json}.
     */
    @GET
    @Produces("application/zip")
    public Response exportBackup(@QueryParam("note") String note) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        final String safeNote;
        try {
            safeNote = BackupService.normalizeAndValidateNote(note);
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .type(MediaType.APPLICATION_JSON)
                    .entity(Json.createObjectBuilder()
                            .add("type", "ValidationError")
                            .add("message", e.getMessage())
                            .build())
                    .build();
        }

        String filename = "VBear-Docs_backup_" + new SimpleDateFormat("yyyyMMdd_HHmmss").format(new Date()) + ".zip";

        StreamingOutput streamingOutput = output -> {
            try {
                BackupService backupService = new BackupService();
                backupService.exportBackup(output, safeNote);
            } catch (Exception e) {
                log.error("Error streaming backup ZIP archive", e);
                throw new WebApplicationException(e);
            }
        };

        try {
            AuditLogDao auditLogDao = new AuditLogDao();
            AuditLog auditLog = new AuditLog();
            auditLog.setUserId(principal.getId());
            auditLog.setEntityId("SYSTEM");
            auditLog.setEntityClass("System");
            auditLog.setType(AuditLogType.DOWNLOAD);
            String msg = "System database and configuration backup downloaded: " + filename;
            if (!safeNote.isEmpty()) {
                msg += " (note: " + safeNote + ")";
            }
            auditLog.setMessage(msg);
            auditLogDao.create(auditLog);
        } catch (Exception e) {
            log.warn("Could not write audit log for backup download", e);
        }

        return Response.ok(streamingOutput)
                .header("Content-Disposition", "attachment; filename=\"" + filename + "\"")
                .build();
    }

    /**
     * Restores database & configuration backup from uploaded ZIP file.
     * Enters global restore maintenance mode (kicking out all other users with 503)
     * and invalidates all active sessions upon completion.
     */
    @POST
    @Path("/restore")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces(MediaType.APPLICATION_JSON)
    public Response restoreBackup(@FormDataParam("file") FormDataBodyPart fileBodyPart) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkMaintenanceModeForRestore();

        if (fileBodyPart == null) {
            throw new ServerException("MissingParameter", "No backup archive file was provided");
        }

        String authToken = getAuthTokenValue();
        if (!SystemRestoreState.beginRestore(authToken)) {
            return Response.status(Response.Status.CONFLICT)
                    .entity(Json.createObjectBuilder()
                            .add("type", "RestoreAlreadyRunning")
                            .add("message", "A system restore is already in progress")
                            .build())
                    .build();
        }

        try (InputStream inputStream = fileBodyPart.getValueAs(InputStream.class)) {
            BackupService backupService = new BackupService();
            backupService.restoreBackup(inputStream);

            try {
                AuditLogDao auditLogDao = new AuditLogDao();
                AuditLog auditLog = new AuditLog();
                auditLog.setUserId(principal.getId());
                auditLog.setEntityId("SYSTEM");
                auditLog.setEntityClass("System");
                auditLog.setType(AuditLogType.UPDATE);
                auditLog.setMessage("Full system restored from uploaded backup ZIP archive");
                auditLogDao.create(auditLog);
            } catch (Exception e) {
                log.warn("Could not write audit log for backup restore", e);
            }

            return Response.ok(Json.createObjectBuilder()
                    .add("status", "ok")
                    .build()).build();
        } catch (Exception e) {
            log.error("Error restoring system backup", e);
            throw new ServerException("RestoreError", e.getMessage());
        } finally {
            SystemRestoreState.endRestore(false);
        }
    }

    /**
     * Enforce direct ADMIN session AND server.properties maintenance.mode=true for destructive restore endpoints.
     */
    private void checkMaintenanceModeForRestore() {
        checkDirectAdmin();
        if (!ConfigUtil.isMaintenanceModeEnabled()) {
            throw new WebApplicationException(
                    Response.status(Response.Status.FORBIDDEN)
                            .entity(Json.createObjectBuilder()
                                    .add("type", "MaintenanceModeRequired")
                                    .add("message", "System restore is only available when maintenance.mode=true in server.properties")
                                    .build())
                            .build());
        }
    }

    /**
     * Enforce direct ADMIN session only (blocks API keys and impersonated sessions).
     */
    private void checkDirectAdmin() {
        checkBaseFunction(BaseFunction.ADMIN);
        checkNotApiKeyForSensitiveAction();
        AuthenticationTokenDao tokenDao = new AuthenticationTokenDao();
        String authToken = getAuthTokenValue();
        if (authToken != null) {
            AuthenticationToken token = tokenDao.get(authToken);
            if (token != null && !Strings.isNullOrEmpty(token.getImpersonatorUserId())) {
                throw new WebApplicationException(
                        Response.status(Response.Status.FORBIDDEN)
                                .entity(Json.createObjectBuilder()
                                        .add("type", "ImpersonationActionForbidden")
                                        .add("message", "This action is not allowed while impersonating another user")
                                        .build())
                                .build());
            }
        }
    }

    private String getAuthTokenValue() {
        if (request == null || request.getCookies() == null) {
            return null;
        }
        for (jakarta.servlet.http.Cookie cookie : request.getCookies()) {
            if ("auth_token".equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private static String extractFormParam(String body, String paramName) {
        if (body == null || body.isEmpty() || paramName == null) {
            return null;
        }
        for (String pair : body.split("&")) {
            int eq = pair.indexOf('=');
            String rawKey = eq >= 0 ? pair.substring(0, eq) : pair;
            try {
                String key = URLDecoder.decode(rawKey, StandardCharsets.UTF_8);
                if (paramName.equals(key)) {
                    String rawVal = eq >= 0 ? pair.substring(eq + 1) : "";
                    return URLDecoder.decode(rawVal, StandardCharsets.UTF_8);
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
        return null;
    }

    /**
     * Returns Restic configuration status, last manual run result, and paginated snapshots (direct ADMIN only).
     */
    @GET
    @Path("/restic/status")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getResticStatus(
            @QueryParam("page") @DefaultValue("1") int page,
            @QueryParam("page_size") @DefaultValue("10") int pageSize,
            @QueryParam("q") String query) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkDirectAdmin();

        ResticBackupService resticService = new ResticBackupService();
        ResticStatus st = resticService.getStatus(page, pageSize, query);

        JsonArrayBuilder snapshotsArr = Json.createArrayBuilder();
        for (SnapshotItem item : st.snapshots) {
            JsonArrayBuilder tagsArr = Json.createArrayBuilder();
            for (String tag : item.tags) {
                tagsArr.add(tag);
            }
            JsonArrayBuilder pathsArr = Json.createArrayBuilder();
            for (String p : item.paths) {
                pathsArr.add(p);
            }
            JsonObjectBuilder sObj = Json.createObjectBuilder()
                    .add("id", item.id != null ? item.id : "")
                    .add("short_id", item.shortId != null ? item.shortId : "")
                    .add("time", item.time != null ? item.time : "")
                    .add("hostname", item.hostname != null ? item.hostname : "")
                    .add("note", item.note != null ? item.note : "")
                    .add("tags", tagsArr)
                    .add("paths", pathsArr);
            if (item.totalSizeBytes != null) {
                sObj.add("total_size_bytes", item.totalSizeBytes);
            }
            snapshotsArr.add(sObj);
        }

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("restic_installed", st.resticInstalled)
                .add("restic_version", st.resticVersion != null ? st.resticVersion : "")
                .add("restic_binary", st.resticBinary != null ? st.resticBinary : "")
                .add("repository", st.repository != null ? st.repository : "")
                .add("configured_repository", st.configuredRepository != null ? st.configuredRepository : "")
                .add("default_repository", st.defaultRepository != null ? st.defaultRepository : "")
                .add("password_configured", st.passwordConfigured)
                .add("enabled", st.enabled)
                .add("initialized", st.initialized)
                .add("repo_exists_on_disk", st.repoExistsOnDisk)
                .add("running", st.running)
                .add("restoring", st.restoring)
                .add("maintenance_mode", isDirectAdminMaintenanceEnabled())
                .add("last_operation", st.lastOperation != null ? st.lastOperation : "NONE")
                .add("last_status", st.lastStatus != null ? st.lastStatus : "IDLE")
                .add("last_phase", st.lastPhase != null ? st.lastPhase : "IDLE")
                .add("last_message", st.lastMessage != null ? st.lastMessage : "")
                .add("last_error", st.lastError != null ? st.lastError : "")
                .add("last_snapshot_id", st.lastSnapshotId != null ? st.lastSnapshotId : "")
                .add("last_requested_by", st.lastRequestedBy != null ? st.lastRequestedBy : "")
                .add("last_note", st.lastNote != null ? st.lastNote : "")
                .add("last_pre_restore_storage_path", st.lastPreRestoreStoragePath != null ? st.lastPreRestoreStoragePath : "")
                .add("total_snapshots", st.totalSnapshots)
                .add("total_snapshots_all", st.totalSnapshotsAll)
                .add("search_query", st.searchQuery != null ? st.searchQuery : "")
                .add("page", st.page)
                .add("page_size", st.pageSize)
                .add("snapshots", snapshotsArr);
        if (st.lastStartedAt != null) {
            response.add("last_started_at", st.lastStartedAt);
        }
        if (st.lastFinishedAt != null) {
            response.add("last_finished_at", st.lastFinishedAt);
        }
        if (st.lastDataAddedBytes != null) {
            response.add("last_data_added_bytes", st.lastDataAddedBytes);
        }
        if (st.lastTotalBytes != null) {
            response.add("last_total_bytes", st.lastTotalBytes);
        }

        return Response.ok(response.build()).build();
    }

    /**
     * Configures Restic repository path and encrypted password via UI (direct ADMIN only).
     * Never pre-initializes the repository; validates password if a repository already exists on disk.
     */
    @POST
    @Path("/restic/config")
    @Produces(MediaType.APPLICATION_JSON)
    public Response saveResticConfig(
            @FormParam("repository") String repository,
            @FormParam("password") String password,
            @FormParam("confirm_password") String confirmPassword) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkDirectAdmin();

        ResticBackupService resticService = new ResticBackupService();
        try {
            resticService.saveConfig(repository, password, confirmPassword);
        } catch (InvalidPasswordException e) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Json.createObjectBuilder()
                            .add("type", "InvalidResticPassword")
                            .add("message", e.getMessage())
                            .build())
                    .build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Json.createObjectBuilder()
                            .add("type", "ValidationError")
                            .add("message", e.getMessage())
                            .build())
                    .build();
        } catch (IllegalStateException e) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Json.createObjectBuilder()
                            .add("type", "ResticNotReady")
                            .add("message", e.getMessage())
                            .build())
                    .build();
        } catch (Exception e) {
            log.error("Failed to save Restic configuration", e);
            throw new ServerException("ResticConfigError", e.getMessage());
        }

        try {
            AuditLogDao auditLogDao = new AuditLogDao();
            AuditLog auditLog = new AuditLog();
            auditLog.setUserId(principal.getId());
            auditLog.setEntityId("SYSTEM");
            auditLog.setEntityClass("System");
            auditLog.setType(AuditLogType.UPDATE);
            auditLog.setMessage("Restic backup repository configuration updated");
            auditLogDao.create(auditLog);
        } catch (Exception e) {
            log.warn("Could not write audit log for Restic config update", e);
        }

        return Response.ok(Json.createObjectBuilder().add("status", "ok").build()).build();
    }

    /**
     * Rotates the encryption password of an already-initialized Restic repository (direct ADMIN only).
     */
    @POST
    @Path("/restic/change_password")
    @Produces(MediaType.APPLICATION_JSON)
    public Response changeResticPassword(
            @FormParam("old_password") String oldPassword,
            @FormParam("new_password") String newPassword,
            @FormParam("confirm_new_password") String confirmNewPassword) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkDirectAdmin();

        ResticBackupService resticService = new ResticBackupService();
        try {
            resticService.changeRepositoryPassword(oldPassword, newPassword, confirmNewPassword);
        } catch (InvalidPasswordException e) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Json.createObjectBuilder()
                            .add("type", "InvalidResticPassword")
                            .add("message", e.getMessage())
                            .build())
                    .build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Json.createObjectBuilder()
                            .add("type", "ValidationError")
                            .add("message", e.getMessage())
                            .build())
                    .build();
        } catch (IllegalStateException e) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Json.createObjectBuilder()
                            .add("type", "ResticNotReady")
                            .add("message", e.getMessage())
                            .build())
                    .build();
        } catch (Exception e) {
            log.error("Failed to rotate Restic repository password", e);
            throw new ServerException("ResticPasswordChangeError", e.getMessage());
        }

        try {
            AuditLogDao auditLogDao = new AuditLogDao();
            AuditLog auditLog = new AuditLog();
            auditLog.setUserId(principal.getId());
            auditLog.setEntityId("SYSTEM");
            auditLog.setEntityClass("System");
            auditLog.setType(AuditLogType.UPDATE);
            auditLog.setMessage("Restic repository encryption password changed");
            auditLogDao.create(auditLog);
        } catch (Exception e) {
            log.warn("Could not write audit log for Restic password change", e);
        }

        return Response.ok(Json.createObjectBuilder().add("status", "ok").build()).build();
    }

    /**
     * Triggers a manual full Restic backup (DB ZIP + storage directory) asynchronously (direct ADMIN only).
     * Supports an optional single-line {@code note} (max 200 chars) persisted on the snapshot and manifest.
     * Accepts empty POST bodies as well as {@code application/x-www-form-urlencoded} or query parameter {@code note}.
     */
    @POST
    @Path("/restic/run")
    @Produces(MediaType.APPLICATION_JSON)
    public Response runResticBackup(@QueryParam("note") String queryNote, String requestBody) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkDirectAdmin();

        String note = queryNote;
        if (Strings.isNullOrEmpty(note) && requestBody != null && !requestBody.isEmpty()) {
            note = extractFormParam(requestBody, "note");
        }
        if (Strings.isNullOrEmpty(note) && request != null) {
            note = request.getParameter("note");
        }

        final String safeNote;
        try {
            safeNote = BackupService.normalizeAndValidateNote(note);
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Json.createObjectBuilder()
                            .add("type", "ValidationError")
                            .add("message", e.getMessage())
                            .build())
                    .build();
        }

        ResticBackupService resticService = new ResticBackupService();
        try {
            boolean started = resticService.startFullBackup(principal.getName(), safeNote, getAuthTokenValue());
            if (!started) {
                return Response.status(Response.Status.CONFLICT)
                        .entity(Json.createObjectBuilder()
                                .add("type", "BackupAlreadyRunning")
                                .add("message", "A Restic backup or restore job is already running")
                                .build())
                        .build();
            }
        } catch (PasswordRequiredException e) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Json.createObjectBuilder()
                            .add("type", "ResticPasswordRequired")
                            .add("message", e.getMessage())
                            .build())
                    .build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Json.createObjectBuilder()
                            .add("type", "ValidationError")
                            .add("message", e.getMessage())
                            .build())
                    .build();
        } catch (IllegalStateException e) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Json.createObjectBuilder()
                            .add("type", "ResticNotReady")
                            .add("message", e.getMessage())
                            .build())
                    .build();
        }

        try {
            AuditLogDao auditLogDao = new AuditLogDao();
            AuditLog auditLog = new AuditLog();
            auditLog.setUserId(principal.getId());
            auditLog.setEntityId("SYSTEM");
            auditLog.setEntityClass("System");
            auditLog.setType(AuditLogType.CREATE);
            String msg = "Manual full Restic backup triggered";
            if (!safeNote.isEmpty()) {
                msg += " (note: " + safeNote + ")";
            }
            auditLog.setMessage(msg);
            auditLogDao.create(auditLog);
        } catch (Exception e) {
            log.warn("Could not write audit log for Restic backup", e);
        }

        return Response.accepted(Json.createObjectBuilder()
                .add("status", "started")
                .build()).build();
    }

    /**
     * Triggers an asynchronous full system restore from a specific Restic snapshot (direct ADMIN only).
     * Immediately enters global restore maintenance mode (kicking out all other users with 503).
     */
    @POST
    @Path("/restic/restore")
    @Produces(MediaType.APPLICATION_JSON)
    public Response restoreResticSnapshot(@FormParam("snapshot_id") String snapshotId) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkMaintenanceModeForRestore();

        ResticBackupService resticService = new ResticBackupService();
        try {
            boolean started = resticService.startRestore(snapshotId, principal.getName(), getAuthTokenValue());
            if (!started) {
                return Response.status(Response.Status.CONFLICT)
                        .entity(Json.createObjectBuilder()
                                .add("type", "RestoreAlreadyRunning")
                                .add("message", "A Restic backup or restore job is already running")
                                .build())
                        .build();
            }
        } catch (PasswordRequiredException e) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Json.createObjectBuilder()
                            .add("type", "ResticPasswordRequired")
                            .add("message", e.getMessage())
                            .build())
                    .build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Json.createObjectBuilder()
                            .add("type", "ValidationError")
                            .add("message", e.getMessage())
                            .build())
                    .build();
        } catch (IllegalStateException e) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Json.createObjectBuilder()
                            .add("type", "ResticNotReady")
                            .add("message", e.getMessage())
                            .build())
                    .build();
        }

        try {
            AuditLogDao auditLogDao = new AuditLogDao();
            AuditLog auditLog = new AuditLog();
            auditLog.setUserId(principal.getId());
            auditLog.setEntityId("SYSTEM");
            auditLog.setEntityClass("System");
            auditLog.setType(AuditLogType.UPDATE);
            auditLog.setMessage("Full system restore triggered from Restic snapshot: " + snapshotId);
            auditLogDao.create(auditLog);
        } catch (Exception e) {
            log.warn("Could not write audit log for Restic restore", e);
        }

        return Response.accepted(Json.createObjectBuilder()
                .add("status", "started")
                .build()).build();
    }
}

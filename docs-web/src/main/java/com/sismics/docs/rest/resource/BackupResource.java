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
import com.sismics.docs.core.service.ResticBackupService.MigrationDetectionSummary;
import com.sismics.docs.core.service.ResticBackupService.MigrationInspectResult;
import com.sismics.docs.core.service.ResticBackupService.PasswordRequiredException;
import com.sismics.docs.core.service.ResticBackupService.RepoNotFoundException;
import com.sismics.docs.core.service.ResticBackupService.ResticStatus;
import com.sismics.docs.core.service.ResticBackupService.SnapshotItem;
import com.sismics.docs.core.service.ResticBackupService.SnapshotNotFoundException;
import com.sismics.docs.core.service.ResticBinaryManager;
import com.sismics.docs.core.service.ResticBinaryManager.UpgradeCheckResult;
import com.sismics.docs.core.service.ResticBinaryManager.UpgradeResult;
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
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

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
     * Enforce direct ADMIN session AND uninitialized state ({@code !file_encrypt_locked})
     * for initial-setup Restic migration restore endpoints.
     */
    private void checkUninitializedForMigration() {
        checkDirectAdmin();
        if (ConfigUtil.isFileEncryptLocked()) {
            throw new WebApplicationException(
                    Response.status(Response.Status.FORBIDDEN)
                            .entity(Json.createObjectBuilder()
                                    .add("type", "InitialSetupAlreadyCompleted")
                                    .add("message", "Migration restore without maintenance mode is only available before initial setup is completed")
                                    .build())
                            .build());
        }
    }

    private static JsonArrayBuilder buildSnapshotsJsonArray(java.util.List<SnapshotItem> snapshots) {
        JsonArrayBuilder snapshotsArr = Json.createArrayBuilder();
        if (snapshots == null) {
            return snapshotsArr;
        }
        for (SnapshotItem item : snapshots) {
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
        return snapshotsArr;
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
            @QueryParam("q") String query,
            @QueryParam("refresh_size") @DefaultValue("false") boolean refreshSize) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkDirectAdmin();

        ResticBackupService resticService = new ResticBackupService();
        ResticStatus st = resticService.getStatus(page, pageSize, query, refreshSize);

        JsonArrayBuilder snapshotsArr = buildSnapshotsJsonArray(st.snapshots);

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("restic_installed", st.resticInstalled)
                .add("restic_version", st.resticVersion != null ? st.resticVersion : "")
                .add("restic_semver", st.resticSemver != null ? st.resticSemver : "")
                .add("restic_binary", st.resticBinary != null ? st.resticBinary : "")
                .add("restic_source", st.resticSource != null ? st.resticSource : "none")
                .add("restic_binary_warning", st.resticBinaryWarning != null ? st.resticBinaryWarning : "")
                .add("overridden_by_env", st.overriddenByEnv)
                .add("upgrade_supported", st.upgradeSupported)
                .add("data_bin_writable", st.dataBinWritable)
                .add("data_bin_path", st.dataBinPath != null ? st.dataBinPath : "")
                .add("upgrading", st.upgrading)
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
                .add("prune_recommended", st.pruneRecommended)
                .add("total_snapshots", st.totalSnapshots)
                .add("total_snapshots_all", st.totalSnapshotsAll)
                .add("search_query", st.searchQuery != null ? st.searchQuery : "")
                .add("page", st.page)
                .add("page_size", st.pageSize)
                .add("snapshots", snapshotsArr);
        if (st.repoSizeBytes != null) {
            response.add("repo_size_bytes", st.repoSizeBytes);
        }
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
        if (st.lastDeletedCount != null) {
            response.add("last_deleted_count", st.lastDeletedCount);
        }
        if (st.lastReclaimedBytes != null) {
            response.add("last_reclaimed_bytes", st.lastReclaimedBytes);
        }
        if (st.lastRepoSizeBeforeBytes != null) {
            response.add("last_repo_size_before_bytes", st.lastRepoSizeBeforeBytes);
        }
        if (st.lastRepoSizeAfterBytes != null) {
            response.add("last_repo_size_after_bytes", st.lastRepoSizeAfterBytes);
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

    /**
     * Triggers an asynchronous {@code restic forget} job to delete one or more snapshots (direct ADMIN + maintenance.mode=true).
     * Does not run {@code --prune}; use {@code POST /backup/restic/prune} separately to reclaim disk space.
     */
    @POST
    @Path("/restic/snapshots/delete")
    @Produces(MediaType.APPLICATION_JSON)
    public Response deleteResticSnapshots(
            @FormParam("snapshot_ids") List<String> snapshotIds,
            @FormParam("snapshot_id") String singleSnapshotId) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkMaintenanceModeForRestore();

        List<String> combined = new ArrayList<>();
        if (snapshotIds != null) {
            combined.addAll(snapshotIds);
        }
        if (!Strings.isNullOrEmpty(singleSnapshotId)) {
            combined.add(singleSnapshotId);
        }

        ResticBackupService resticService = new ResticBackupService();
        List<String> scheduledShortIds;
        try {
            scheduledShortIds = resticService.startDeleteSnapshots(combined, principal.getName());
            if (scheduledShortIds == null) {
                return Response.status(Response.Status.CONFLICT)
                        .entity(Json.createObjectBuilder()
                                .add("type", "ResticJobAlreadyRunning")
                                .add("message", "A Restic backup, restore, delete, or prune job is already running")
                                .build())
                        .build();
            }
        } catch (SnapshotNotFoundException e) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Json.createObjectBuilder()
                            .add("type", "SnapshotNotFound")
                            .add("message", e.getMessage())
                            .build())
                    .build();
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
            auditLog.setType(AuditLogType.DELETE);
            StringBuilder msg = new StringBuilder("Restic snapshots deletion triggered (")
                    .append(scheduledShortIds.size())
                    .append("): ");
            int limit = Math.min(20, scheduledShortIds.size());
            for (int i = 0; i < limit; i++) {
                if (i > 0) {
                    msg.append(", ");
                }
                msg.append(scheduledShortIds.get(i));
            }
            if (scheduledShortIds.size() > limit) {
                msg.append(" (+").append(scheduledShortIds.size() - limit).append(" more)");
            }
            auditLog.setMessage(msg.toString());
            auditLogDao.create(auditLog);
        } catch (Exception e) {
            log.warn("Could not write audit log for Restic snapshot deletion", e);
        }

        JsonArrayBuilder idsArr = Json.createArrayBuilder();
        for (String sid : scheduledShortIds) {
            idsArr.add(sid);
        }
        return Response.accepted(Json.createObjectBuilder()
                .add("status", "started")
                .add("count", scheduledShortIds.size())
                .add("snapshot_ids", idsArr)
                .build()).build();
    }

    /**
     * Triggers an asynchronous {@code restic prune} job to reclaim disk space (direct ADMIN + maintenance.mode=true).
     */
    @POST
    @Path("/restic/prune")
    @Produces(MediaType.APPLICATION_JSON)
    public Response pruneResticRepository() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkMaintenanceModeForRestore();

        ResticBackupService resticService = new ResticBackupService();
        try {
            boolean started = resticService.startPrune(principal.getName(), principal.getId());
            if (!started) {
                return Response.status(Response.Status.CONFLICT)
                        .entity(Json.createObjectBuilder()
                                .add("type", "ResticJobAlreadyRunning")
                                .add("message", "A Restic backup, restore, delete, or prune job is already running")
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
            auditLog.setMessage("Restic repository prune triggered");
            auditLogDao.create(auditLog);
        } catch (Exception e) {
            log.warn("Could not write audit log for Restic prune", e);
        }

        return Response.accepted(Json.createObjectBuilder()
                .add("status", "started")
                .build()).build();
    }

    /**
     * Re-detects default Restic repository and binary availability during initial setup (uninitialized direct ADMIN only).
     */
    @GET
    @Path("/restic/migration/detect")
    @Produces(MediaType.APPLICATION_JSON)
    public Response detectMigrationRestic() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkUninitializedForMigration();

        MigrationDetectionSummary mig = new ResticBackupService().getMigrationDetectionSummary();
        return Response.ok(Json.createObjectBuilder()
                .add("restic_installed", mig.resticInstalled)
                .add("restic_version", mig.resticVersion != null ? mig.resticVersion : "")
                .add("restic_semver", mig.resticSemver != null ? mig.resticSemver : "")
                .add("restic_binary", mig.resticBinary != null ? mig.resticBinary : "")
                .add("restic_source", mig.resticSource != null ? mig.resticSource : "none")
                .add("restic_binary_warning", mig.resticBinaryWarning != null ? mig.resticBinaryWarning : "")
                .add("default_repository", mig.defaultRepository != null ? mig.defaultRepository : "")
                .add("repo_detected", mig.repoDetected)
                .build()).build();
    }

    /**
     * Unlocks and lists snapshots from an existing Restic repository during initial setup without modifying DB
     * (uninitialized direct ADMIN only; blocked with 403 once initial setup is completed).
     */
    @POST
    @Path("/restic/migration/inspect")
    @Produces(MediaType.APPLICATION_JSON)
    public Response inspectMigrationRestic(
            @FormParam("repository") String repository,
            @FormParam("password") String password,
            @FormParam("page") @DefaultValue("1") int page,
            @FormParam("page_size") @DefaultValue("10") int pageSize,
            @FormParam("q") String query) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkUninitializedForMigration();

        ResticBackupService resticService = new ResticBackupService();
        try {
            MigrationInspectResult res = resticService.inspectMigrationRepository(repository, password, page, pageSize, query);
            return Response.ok(Json.createObjectBuilder()
                    .add("repository", res.repository != null ? res.repository : "")
                    .add("default_repository", res.defaultRepository != null ? res.defaultRepository : "")
                    .add("total_snapshots", res.totalSnapshots)
                    .add("total_snapshots_all", res.totalSnapshotsAll)
                    .add("search_query", res.searchQuery != null ? res.searchQuery : "")
                    .add("page", res.page)
                    .add("page_size", res.pageSize)
                    .add("snapshots", buildSnapshotsJsonArray(res.snapshots))
                    .build()).build();
        } catch (RepoNotFoundException e) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Json.createObjectBuilder()
                            .add("type", "ResticRepoNotFound")
                            .add("message", e.getMessage())
                            .build())
                    .build();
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
        }
    }

    /**
     * Triggers an asynchronous full system migration restore from an existing Restic snapshot on a brand-new
     * uninitialized server without requiring server.properties maintenance.mode=true.
     * Immediately locked with HTTP 403 once initial setup (or restore) is completed.
     */
    @POST
    @Path("/restic/migration/restore")
    @Produces(MediaType.APPLICATION_JSON)
    public Response restoreMigrationRestic(
            @FormParam("repository") String repository,
            @FormParam("password") String password,
            @FormParam("snapshot_id") String snapshotId) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkUninitializedForMigration();

        ResticBackupService resticService = new ResticBackupService();
        try {
            boolean started = resticService.startMigrationRestore(
                    repository, password, snapshotId, principal.getName(), getAuthTokenValue());
            if (!started) {
                return Response.status(Response.Status.CONFLICT)
                        .entity(Json.createObjectBuilder()
                                .add("type", "RestoreAlreadyRunning")
                                .add("message", "A Restic backup or restore job is already running")
                                .build())
                        .build();
            }
        } catch (RepoNotFoundException e) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Json.createObjectBuilder()
                            .add("type", "ResticRepoNotFound")
                            .add("message", e.getMessage())
                            .build())
                    .build();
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
        }

        return Response.accepted(Json.createObjectBuilder()
                .add("status", "started")
                .build()).build();
    }

    /**
     * Checks GitHub Releases ({@code restic/restic}) for the latest stable Restic binary version (direct ADMIN only).
     */
    @GET
    @Path("/restic/upgrade/check")
    @Produces(MediaType.APPLICATION_JSON)
    public Response checkResticUpgrade() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkDirectAdmin();

        UpgradeCheckResult res = ResticBinaryManager.checkLatestRelease();
        return Response.ok(Json.createObjectBuilder()
                .add("restic_installed", res.resticInstalled)
                .add("current_version", res.currentVersion != null ? res.currentVersion : "")
                .add("current_semver", res.currentSemver != null ? res.currentSemver : "")
                .add("current_binary_path", res.currentBinaryPath != null ? res.currentBinaryPath : "")
                .add("current_source", res.currentSource != null ? res.currentSource : "none")
                .add("overridden_by_env", res.overriddenByEnv)
                .add("latest_version", res.latestVersion != null ? res.latestVersion : "")
                .add("upgrade_available", res.upgradeAvailable)
                .add("upgrade_supported", res.upgradeSupported)
                .add("platform_asset", res.platformAsset != null ? res.platformAsset : "")
                .add("data_bin_path", res.dataBinPath != null ? res.dataBinPath : "")
                .add("data_bin_writable", res.dataBinWritable)
                .add("online_check_ok", res.onlineCheckOk)
                .add("maintenance_mode", isDirectAdminMaintenanceEnabled())
                .add("error", res.error != null ? res.error : "")
                .add("warning", res.warning != null ? res.warning : "")
                .build()).build();
    }

    /**
     * Downloads, verifies (SHA-256 against official {@code SHA256SUMS}), preflight-executes (Linux {@code 0755} / {@code noexec} check),
     * and atomically installs the latest official Restic binary into {@code <data>/bin/restic(.exe)}.
     * Strictly requires direct ADMIN AND {@code maintenance.mode=true} in {@code server.properties}.
     */
    @POST
    @Path("/restic/upgrade")
    @Produces(MediaType.APPLICATION_JSON)
    public Response upgradeResticBinary() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkMaintenanceModeForRestore();

        try {
            UpgradeResult res = ResticBinaryManager.upgradeToLatest();
            try {
                AuditLogDao auditLogDao = new AuditLogDao();
                AuditLog auditLog = new AuditLog();
                auditLog.setUserId(principal.getId());
                auditLog.setEntityId("SYSTEM");
                auditLog.setEntityClass("System");
                auditLog.setType(AuditLogType.UPDATE);
                auditLog.setMessage("Restic binary upgraded to v" + res.newVersion
                        + " at " + res.installedPath + " (SHA-256 verified)");
                auditLogDao.create(auditLog);
            } catch (Exception e) {
                log.warn("Could not write audit log for Restic binary upgrade", e);
            }

            return Response.ok(Json.createObjectBuilder()
                    .add("status", "ok")
                    .add("previous_version", res.previousVersion != null ? res.previousVersion : "")
                    .add("new_version", res.newVersion != null ? res.newVersion : "")
                    .add("new_raw_version", res.newRawVersion != null ? res.newRawVersion : "")
                    .add("installed_path", res.installedPath != null ? res.installedPath : "")
                    .add("sha256", res.sha256 != null ? res.sha256 : "")
                    .add("sha256_verified", res.sha256Verified)
                    .add("active_binary_path", res.activeBinaryPath != null ? res.activeBinaryPath : "")
                    .add("active_source", res.activeSource != null ? res.activeSource : "none")
                    .add("overridden_by_env", res.overriddenByEnv)
                    .build()).build();
        } catch (SecurityException e) {
            log.error("Restic binary SHA-256 verification failed: {}", e.getMessage());
            return Response.status(Response.Status.BAD_GATEWAY)
                    .entity(Json.createObjectBuilder()
                            .add("type", "ResticChecksumMismatch")
                            .add("message", e.getMessage())
                            .build())
                    .build();
        } catch (IllegalStateException e) {
            return Response.status(Response.Status.CONFLICT)
                    .entity(Json.createObjectBuilder()
                            .add("type", "ResticUpgradeUnavailable")
                            .add("message", e.getMessage())
                            .build())
                    .build();
        } catch (Exception e) {
            log.error("Failed to upgrade Restic binary", e);
            return Response.status(Response.Status.INTERNAL_SERVER_ERROR)
                    .entity(Json.createObjectBuilder()
                            .add("type", "ResticUpgradeError")
                            .add("message", e.getMessage() != null ? e.getMessage() : "Restic binary upgrade failed")
                            .build())
                    .build();
        }
    }
}

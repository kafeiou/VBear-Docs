package com.sismics.docs.rest.resource;

import com.google.common.base.Strings;
import com.sismics.docs.core.constant.AclTargetType;
import com.sismics.docs.core.constant.AclType;
import com.sismics.docs.core.constant.Constants;
import com.sismics.docs.core.constant.PermType;
import com.sismics.docs.core.dao.AclDao;
import com.sismics.docs.core.dao.DocumentDao;
import com.sismics.docs.core.dao.FileDao;
import com.sismics.docs.core.dao.NotificationDao;
import com.sismics.docs.core.dao.ShareDao;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.event.DocumentUpdatedAsyncEvent;
import com.sismics.docs.core.model.context.AppContext;
import com.sismics.docs.core.model.jpa.Acl;
import com.sismics.docs.core.model.jpa.Document;
import com.sismics.docs.core.model.jpa.Share;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.util.ConfigUtil;
import com.sismics.docs.core.util.FileUtil;
import com.sismics.docs.core.util.ShareFilenameUtil;
import com.sismics.docs.rest.constant.BaseFunction;
import com.sismics.docs.rest.util.ShareAccessUtil;
import com.sismics.rest.exception.ClientException;
import com.sismics.rest.exception.ForbiddenClientException;
import com.sismics.rest.exception.ServerException;
import com.sismics.rest.util.ValidationUtil;
import com.sismics.util.JsonUtil;
import com.sismics.util.context.ThreadLocalContext;
import org.glassfish.jersey.media.multipart.FormDataBodyPart;
import org.glassfish.jersey.media.multipart.FormDataParam;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.MessageFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Share REST resources.
 *
 * @author bgamard
 */
@Path("/share")
public class ShareResource extends BaseResource {
    private static final long SHARE_UPLOAD_NOTIFY_MERGE_WINDOW_MS = 60_000L;
    private static final ConcurrentHashMap<String, Object> DOCUMENT_UPLOAD_LOCKS = new ConcurrentHashMap<>();

    /**
     * Lists active shared links (including expired links marked with {@code expired: true}).
     * Regular users see shares on all documents they have WRITE permission on (including transferred documents).
     * Administrators may pass {@code scope=all} to view all active shares across all users.
     *
     * @param scope "mine" (default) or "all" (admin-only)
     * @return Response
     */
    @GET
    @Path("list")
    public Response list(@QueryParam("scope") String scope) {
        if (!authenticate() || principal.isGuest()) {
            throw new ForbiddenClientException();
        }

        boolean allScope = "all".equalsIgnoreCase(scope);
        if (allScope) {
            checkBaseFunction(BaseFunction.ADMIN);
        }

        ShareDao shareDao = new ShareDao();
        AclDao aclDao = new AclDao();
        List<String> targetIdList = allScope ? null : getTargetIdList(null);
        List<ShareDao.ShareItem> items = shareDao.findAllActive();

        JsonArrayBuilder sharesArray = Json.createArrayBuilder();
        for (ShareDao.ShareItem item : items) {
            if (!allScope && !aclDao.checkPermission(item.getDocumentId(), PermType.WRITE, targetIdList)) {
                continue;
            }
            JsonObjectBuilder obj = Json.createObjectBuilder()
                    .add("id", item.getId())
                    .add("name", JsonUtil.nullable(item.getName()))
                    .add("create_date", item.getCreateDate() != null ? item.getCreateDate().getTime() : 0L)
                    .add("allow_export", item.isAllowExport())
                    .add("allow_upload", item.isAllowUpload())
                    .add("upload_only", item.isUploadOnly())
                    .add("require_uploader_name", item.isRequireUploaderName())
                    .add("expired", item.isExpired())
                    .add("current_file_count", item.getCurrentFileCount())
                    .add("document_id", item.getDocumentId())
                    .add("document_title", JsonUtil.nullable(item.getDocumentTitle()))
                    .add("owner", JsonUtil.nullable(item.getOwnerUsername()));
            if (item.getExpireDate() != null) {
                obj.add("expire_date", item.getExpireDate().getTime());
            } else {
                obj.addNull("expire_date");
            }
            if (item.getMaxUploadCount() != null) {
                obj.add("max_upload_count", item.getMaxUploadCount());
            } else {
                obj.addNull("max_upload_count");
            }
            sharesArray.add(obj);
        }

        return Response.ok().entity(Json.createObjectBuilder()
                .add("shares", sharesArray)
                .build()).build();
    }

    /**
     * Add a share to a document.
     *
     * @param documentId Document ID
     * @param name Share name
     * @param allowExport Whether export/download is allowed (default false)
     * @param allowUpload Whether unauthenticated upload is allowed (default false)
     * @param uploadOnly Whether upload-only dropbox mode is enabled (default false; forces allowUpload=true & allowExport=false)
     * @param requireUploaderName Whether uploader name is required when uploading (default false)
     * @param expireDateStr Optional expiration timestamp in epoch milliseconds
     * @param maxUploadCountStr Optional maximum active latest-version file count on the document
     * @return Response
     */
    @PUT
    public Response add(
            @FormParam("id") String documentId,
            @FormParam("name") String name,
            @FormParam("allow_export") Boolean allowExport,
            @FormParam("allow_upload") Boolean allowUpload,
            @FormParam("upload_only") Boolean uploadOnly,
            @FormParam("require_uploader_name") Boolean requireUploaderName,
            @FormParam("expire_date") String expireDateStr,
            @FormParam("max_upload_count") String maxUploadCountStr) {
        if (!authenticate() || principal.isGuest()) {
            throw new ForbiddenClientException();
        }

        // Validate input data
        ValidationUtil.validateRequired(documentId, "id");
        name = ValidationUtil.validateLength(name, "name", 1, 36, true);

        // Check write permission on the document
        AclDao aclDao = new AclDao();
        if (!aclDao.checkPermission(documentId, PermType.WRITE, getTargetIdList(null))) {
            throw new NotFoundException();
        }

        // Block enabling share export/download when document is under a download-restricted tag
        if (Boolean.TRUE.equals(allowExport) && !Boolean.TRUE.equals(uploadOnly)
                && com.sismics.docs.core.util.DownloadPolicyService.isDocumentBlockedByTag(documentId)) {
            throw new ForbiddenClientException("BlockDownloadShareExportForbidden",
                    "Share link export/download cannot be enabled for documents under a download-restricted tag");
        }

        // Create the share with normalized flags
        ShareDao shareDao = new ShareDao();
        Share share = new Share();
        share.setName(name);
        share.setUserId(principal.getId());
        applyShareSettings(share, allowExport, allowUpload, uploadOnly, requireUploaderName, expireDateStr, maxUploadCountStr, true);
        shareDao.create(share);

        // Create the ACL
        Acl acl = new Acl();
        acl.setSourceId(documentId);
        acl.setPerm(PermType.READ);
        acl.setType(AclType.USER);
        acl.setTargetId(share.getId());
        aclDao.create(acl, principal.getId());

        // Raise a document updated event
        DocumentUpdatedAsyncEvent event = new DocumentUpdatedAsyncEvent();
        event.setUserId(principal.getId());
        event.setDocumentId(documentId);
        ThreadLocalContext.get().addAsyncEvent(event);

        // Returns the created ACL + share settings
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("perm", acl.getPerm().name())
                .add("id", acl.getTargetId())
                .add("name", JsonUtil.nullable(name))
                .add("type", AclTargetType.SHARE.toString());
        appendShareFields(response, share);
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Updates a share (name, permissions, upload mode, expiration date, and max file count).
     *
     * @param id Share ID
     * @param name Optional updated share name
     * @param allowExport Whether export and file download are allowed
     * @param allowUpload Whether unauthenticated uploads are allowed
     * @param uploadOnly Whether upload-only dropbox mode is enabled
     * @param requireUploaderName Whether uploader name is required
     * @param expireDateStr Optional epoch ms string (empty string clears expiration)
     * @param maxUploadCountStr Optional positive integer string (empty string clears limit)
     * @return Response
     */
    @POST
    @Path("{id: [a-z0-9\\-]+}")
    public Response update(
            @PathParam("id") String id,
            @FormParam("name") String name,
            @FormParam("allow_export") Boolean allowExport,
            @FormParam("allow_upload") Boolean allowUpload,
            @FormParam("upload_only") Boolean uploadOnly,
            @FormParam("require_uploader_name") Boolean requireUploaderName,
            @FormParam("expire_date") String expireDateStr,
            @FormParam("max_upload_count") String maxUploadCountStr) {
        if (!authenticate() || principal.isGuest()) {
            throw new ForbiddenClientException();
        }

        AclDao aclDao = new AclDao();
        List<Acl> aclList = aclDao.getByTargetId(id);
        if (aclList.isEmpty()) {
            throw new ClientException("ShareNotFound", MessageFormat.format("Share not found: {0}", id));
        }

        Acl acl = aclList.get(0);
        if (!hasBaseFunction(BaseFunction.ADMIN)
                && !aclDao.checkPermission(acl.getSourceId(), PermType.WRITE, getTargetIdList(null))) {
            throw new ClientException("DocumentNotFound", MessageFormat.format("Document not found: {0}", acl.getSourceId()));
        }

        ShareDao shareDao = new ShareDao();
        Share share = shareDao.getActiveById(id);
        if (share == null) {
            throw new ClientException("ShareNotFound", MessageFormat.format("Share not found: {0}", id));
        }

        boolean effectiveUploadOnly = uploadOnly != null ? uploadOnly : share.isUploadOnly();
        if (Boolean.TRUE.equals(allowExport) && !effectiveUploadOnly
                && com.sismics.docs.core.util.DownloadPolicyService.isDocumentBlockedByTag(acl.getSourceId())) {
            throw new ForbiddenClientException("BlockDownloadShareExportForbidden",
                    "Share link export/download cannot be enabled for documents under a download-restricted tag");
        }

        if (name != null) {
            share.setName(ValidationUtil.validateLength(name, "name", 1, 36, true));
        }
        applyShareSettings(share, allowExport, allowUpload, uploadOnly, requireUploaderName, expireDateStr, maxUploadCountStr, false);
        shareDao.update(share);

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok")
                .add("id", share.getId())
                .add("name", JsonUtil.nullable(share.getName()));
        appendShareFields(response, share);
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Uploads a new file to a shared document via an upload-enabled share link.
     * Supports both unauthenticated visitors and logged-in users; never overwrites or versions existing files.
     *
     * @param shareId Share ID
     * @param documentId Target document ID
     * @param uploaderName Optional (or required per share config) uploader name
     * @param uploaderNote Optional short note recorded in the audit log
     * @param fileBodyPart Uploaded file payload
     * @return Response
     */
    @PUT
    @Path("{id: [a-z0-9\\-]+}/file")
    @Consumes("multipart/form-data")
    public Response uploadFile(
            @PathParam("id") String shareId,
            @FormDataParam("document_id") String documentId,
            @FormDataParam("uploader_name") String uploaderName,
            @FormDataParam("uploader_note") String uploaderNote,
            @FormDataParam("file") FormDataBodyPart fileBodyPart) {
        authenticate();

        ValidationUtil.validateRequired(documentId, "document_id");
        ValidationUtil.validateRequired(fileBodyPart, "file");

        // Validate share existence, document binding, expiration (403 ShareExpired), and allow_upload (403 ShareUploadNotAllowed)
        Share share = ShareAccessUtil.requireUploadAllowed(shareId, documentId);

        String trimmedUploaderName = sanitizeTextLine(uploaderName, 80);
        String trimmedUploaderNote = sanitizeTextLine(uploaderNote, 300);
        if (share.isRequireUploaderName() && trimmedUploaderName.isEmpty()) {
            throw new ClientException("ValidationError", "uploader_name must be set");
        }

        // Extract raw uploaded filename safely
        String rawName = null;
        if (fileBodyPart.getContentDisposition() != null && fileBodyPart.getContentDisposition().getFileName() != null) {
            try {
                rawName = URLDecoder.decode(fileBodyPart.getContentDisposition().getFileName(), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                rawName = fileBodyPart.getContentDisposition().getFileName();
            }
        }

        // Persist unencrypted stream to a temporary file before acquiring per-document upload lock
        java.nio.file.Path unencryptedFile;
        long fileSize;
        try {
            unencryptedFile = AppContext.getInstance().getFileService().createTemporaryFile(rawName);
            Files.copy(fileBodyPart.getValueAs(InputStream.class), unencryptedFile, StandardCopyOption.REPLACE_EXISTING);
            fileSize = Files.size(unencryptedFile);
        } catch (IOException e) {
            throw new ServerException("StreamError", "Error reading the input file", e);
        }

        String clientIp = extractSanitizedClientIp();
        Object docLock = DOCUMENT_UPLOAD_LOCKS.computeIfAbsent(documentId, k -> new Object());
        synchronized (docLock) {
            try {
                // Re-check document & share limits inside the lock to eliminate race conditions
                Document doc = new DocumentDao().getById(documentId);
                if (doc == null) {
                    Files.deleteIfExists(unencryptedFile);
                    throw new NotFoundException();
                }

                FileDao fileDao = new FileDao();
                int activeFileCount = fileDao.countActiveLatestByDocumentId(documentId);
                Integer maxUploadCount = share.getMaxUploadCount();
                if (maxUploadCount != null && activeFileCount >= maxUploadCount) {
                    Files.deleteIfExists(unencryptedFile);
                    throw new ClientException("ShareUploadLimitReached", "Maximum number of files reached for this share link");
                }

                // Collect existing names to guarantee collision-free auto-renaming without ever returning FileNameDuplicate
                Set<String> existingNames = new HashSet<>(fileDao.findActiveLatestNamesByDocumentId(documentId));
                if (!ConfigUtil.canFileDuplicate()) {
                    existingNames.addAll(fileDao.findActiveLatestNamesByUserId(doc.getUserId()));
                }
                String finalFileName = ShareFilenameUtil.resolveUniqueFileName(rawName, trimmedUploaderName, existingNames);

                // Audit log actor: 'guest' for anonymous visitors, or authenticated user ID when logged in
                String auditUserId = (principal != null && !principal.isAnonymous() && !Strings.isNullOrEmpty(principal.getId()))
                        ? principal.getId()
                        : Constants.GUEST_USER_ID;
                String shareLabel = !Strings.isNullOrEmpty(share.getName()) ? share.getName() : share.getId();
                String auditMessage = buildShareUploadAuditMessage(shareLabel, finalFileName, trimmedUploaderName, trimmedUploaderNote, clientIp);

                String fileId = FileUtil.createFile(
                        finalFileName,
                        null,
                        unencryptedFile,
                        fileSize,
                        doc.getLanguage(),
                        doc.getUserId(),
                        documentId,
                        auditUserId,
                        auditMessage,
                        true);

                // Flush so subsequent serialized uploads see the newly persisted file count & filename immediately
                ThreadLocalContext.get().getEntityManager().flush();

                // Dispatch deduplicated in-app notifications (merged within 60s window) to owner + share creator
                notifyShareUploadRecipients(doc, share, shareLabel, finalFileName, trimmedUploaderName, clientIp, auditUserId);

                int nextFileCount = activeFileCount + 1;
                boolean limitReached = maxUploadCount != null && nextFileCount >= maxUploadCount;

                JsonObjectBuilder response = Json.createObjectBuilder()
                        .add("status", "ok")
                        .add("id", fileId)
                        .add("name", finalFileName)
                        .add("size", fileSize)
                        .add("upload_limit_reached", limitReached);
                if (!share.isUploadOnly()) {
                    response.add("current_file_count", nextFileCount);
                    if (maxUploadCount != null) {
                        response.add("max_upload_count", maxUploadCount);
                    } else {
                        response.addNull("max_upload_count");
                    }
                }
                return Response.ok().entity(response.build()).build();
            } catch (WebApplicationException e) {
                throw e;
            } catch (IOException e) {
                try {
                    Files.deleteIfExists(unencryptedFile);
                } catch (IOException ignored) {
                }
                if ("QuotaReached".equals(e.getMessage())) {
                    throw new ForbiddenClientException("QuotaReached", "Storage quota reached");
                }
                throw new ServerException("FileError", "Error adding a file", e);
            } catch (Exception e) {
                try {
                    Files.deleteIfExists(unencryptedFile);
                } catch (IOException ignored) {
                }
                throw new ServerException("FileError", "Error adding a file", e);
            }
        }
    }

    /**
     * Deletes a share.
     *
     * @param id Share ID
     * @return Response
     */
    @DELETE
    @Path("{id: [a-z0-9\\-]+}")
    public Response delete(@PathParam("id") String id) {
        if (!authenticate() || principal.isGuest()) {
            throw new ForbiddenClientException();
        }

        // Check that the user can share the linked document
        AclDao aclDao = new AclDao();
        List<Acl> aclList = aclDao.getByTargetId(id);
        if (aclList.isEmpty()) {
            throw new ClientException("ShareNotFound", MessageFormat.format("Share not found: {0}", id));
        }

        Acl acl = aclList.get(0);
        if (!hasBaseFunction(BaseFunction.ADMIN)
                && !aclDao.checkPermission(acl.getSourceId(), PermType.WRITE, getTargetIdList(null))) {
            throw new ClientException("DocumentNotFound", MessageFormat.format("Document not found: {0}", acl.getSourceId()));
        }

        // Delete the share
        ShareDao shareDao = new ShareDao();
        shareDao.delete(id);

        // Raise a document updated event
        DocumentUpdatedAsyncEvent event = new DocumentUpdatedAsyncEvent();
        event.setUserId(principal.getId());
        event.setDocumentId(acl.getSourceId());
        ThreadLocalContext.get().addAsyncEvent(event);

        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }

    private static void applyShareSettings(
            Share share,
            Boolean allowExport,
            Boolean allowUpload,
            Boolean uploadOnly,
            Boolean requireUploaderName,
            String expireDateStr,
            String maxUploadCountStr,
            boolean isCreate) {
        if (isCreate) {
            share.setAllowExport(Boolean.TRUE.equals(allowExport));
            share.setAllowUpload(Boolean.TRUE.equals(allowUpload));
            share.setUploadOnly(Boolean.TRUE.equals(uploadOnly));
            share.setRequireUploaderName(Boolean.TRUE.equals(requireUploaderName));
        } else {
            if (allowExport != null) {
                share.setAllowExport(allowExport);
            }
            if (allowUpload != null) {
                share.setAllowUpload(allowUpload);
            }
            if (uploadOnly != null) {
                share.setUploadOnly(uploadOnly);
            }
            if (requireUploaderName != null) {
                share.setRequireUploaderName(requireUploaderName);
            }
        }

        // Parse optional expire_date (epoch ms; blank string clears)
        if (expireDateStr != null) {
            String trimmed = expireDateStr.trim();
            if (trimmed.isEmpty()) {
                share.setExpireDate(null);
            } else {
                try {
                    long epochMs = Long.parseLong(trimmed);
                    if (epochMs <= 0) {
                        throw new ClientException("ValidationError", "expire_date must be a positive timestamp");
                    }
                    share.setExpireDate(new Date(epochMs));
                } catch (NumberFormatException e) {
                    throw new ClientException("ValidationError", "expire_date must be a valid timestamp");
                }
            }
        }

        // Parse optional max_upload_count (positive integer; blank string clears)
        if (maxUploadCountStr != null) {
            String trimmed = maxUploadCountStr.trim();
            if (trimmed.isEmpty()) {
                share.setMaxUploadCount(null);
            } else {
                try {
                    int maxCnt = Integer.parseInt(trimmed);
                    if (maxCnt < 1) {
                        throw new ClientException("ValidationError", "max_upload_count must be at least 1");
                    }
                    share.setMaxUploadCount(maxCnt);
                } catch (NumberFormatException e) {
                    throw new ClientException("ValidationError", "max_upload_count must be a positive integer");
                }
            }
        }

        // Enforce cross-flag invariants:
        // 1. upload_only requires allow_upload=true and forces allow_export=false.
        // 2. If caller explicitly turned off allow_upload without simultaneously setting upload_only=true,
        //    disable upload_only and require_uploader_name.
        if (Boolean.FALSE.equals(allowUpload) && !Boolean.TRUE.equals(uploadOnly)) {
            share.setAllowUpload(false);
            share.setUploadOnly(false);
            share.setRequireUploaderName(false);
        } else if (share.isUploadOnly()) {
            share.setAllowUpload(true);
            share.setAllowExport(false);
        } else if (!share.isAllowUpload()) {
            share.setUploadOnly(false);
            share.setRequireUploaderName(false);
        }
    }

    private static void appendShareFields(JsonObjectBuilder builder, Share share) {
        builder.add("allow_export", share.isAllowExport())
                .add("allow_upload", share.isAllowUpload())
                .add("upload_only", share.isUploadOnly())
                .add("require_uploader_name", share.isRequireUploaderName())
                .add("expired", share.isExpired());
        if (share.getExpireDate() != null) {
            builder.add("expire_date", share.getExpireDate().getTime());
        } else {
            builder.addNull("expire_date");
        }
        if (share.getMaxUploadCount() != null) {
            builder.add("max_upload_count", share.getMaxUploadCount());
        } else {
            builder.addNull("max_upload_count");
        }
    }

    private String extractSanitizedClientIp() {
        String ip = null;
        if (request != null) {
            String xff = request.getHeader("x-forwarded-for");
            if (!Strings.isNullOrEmpty(xff)) {
                int comma = xff.indexOf(',');
                ip = comma >= 0 ? xff.substring(0, comma) : xff;
            }
            if (Strings.isNullOrEmpty(ip)) {
                ip = request.getRemoteAddr();
            }
        }
        String sanitized = sanitizeTextLine(ip, 64);
        return sanitized.isEmpty() ? "unknown" : sanitized;
    }

    private static String sanitizeTextLine(String raw, int maxLen) {
        if (raw == null) {
            return "";
        }
        String s = raw.replaceAll("[\\p{Cntrl}]+", " ").replaceAll("\\s+", " ").trim();
        if (s.length() > maxLen) {
            s = s.substring(0, maxLen).trim();
        }
        return s;
    }

    private static String buildShareUploadAuditMessage(
            String shareLabel,
            String finalFileName,
            String uploaderName,
            String uploaderNote,
            String clientIp) {
        StringBuilder sb = new StringBuilder();
        sb.append("[Share: ").append(sanitizeTextLine(shareLabel, 60)).append("] ").append(finalFileName);
        sb.append(" (");
        boolean hasDetail = false;
        if (!uploaderName.isEmpty()) {
            sb.append("Uploader: ").append(uploaderName);
            hasDetail = true;
        }
        if (!uploaderNote.isEmpty()) {
            if (hasDetail) {
                sb.append(", ");
            }
            sb.append("Note: ").append(uploaderNote);
            hasDetail = true;
        }
        if (hasDetail) {
            sb.append(", ");
        }
        sb.append("IP: ").append(clientIp).append(')');
        if (sb.length() > 980) {
            return sb.substring(0, 977) + "...";
        }
        return sb.toString();
    }

    private static void notifyShareUploadRecipients(
            Document doc,
            Share share,
            String shareLabel,
            String finalFileName,
            String uploaderName,
            String clientIp,
            String senderId) {
        Set<String> recipientIds = new LinkedHashSet<>();
        if (!Strings.isNullOrEmpty(doc.getUserId())) {
            recipientIds.add(doc.getUserId());
        }
        if (!Strings.isNullOrEmpty(share.getUserId())) {
            recipientIds.add(share.getUserId());
        }
        if (recipientIds.isEmpty()) {
            return;
        }

        UserDao userDao = new UserDao();
        NotificationDao notificationDao = new NotificationDao();
        Date now = new Date();
        String title = !Strings.isNullOrEmpty(doc.getTitle()) ? doc.getTitle() : "Shared Document";
        StringBuilder line = new StringBuilder(finalFileName);
        line.append(" (");
        if (!uploaderName.isEmpty()) {
            line.append(uploaderName).append(", ");
        }
        line.append("IP: ").append(clientIp).append(')');

        for (String recipientId : recipientIds) {
            if (Constants.GUEST_USER_ID.equals(recipientId)) {
                continue;
            }
            User recipient = userDao.getById(recipientId);
            if (recipient == null || recipient.getDisableDate() != null) {
                continue;
            }
            notificationDao.createOrMergeShareUploadNotification(
                    recipientId,
                    senderId,
                    doc.getId(),
                    title,
                    shareLabel,
                    line.toString(),
                    now,
                    SHARE_UPLOAD_NOTIFY_MERGE_WINDOW_MS);
        }
    }
}

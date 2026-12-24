package com.sismics.docs.rest.util;

import com.google.common.base.Strings;
import com.sismics.docs.core.dao.AclDao;
import com.sismics.docs.core.dao.ShareDao;
import com.sismics.docs.core.model.jpa.Acl;
import com.sismics.docs.core.model.jpa.Share;
import com.sismics.rest.exception.ForbiddenClientException;
import jakarta.ws.rs.NotFoundException;

import java.util.List;

/**
 * Centralized document share link validation helper.
 * Ensures expiration ({@code 403 ShareExpired}), upload-only dropbox restrictions
 * ({@code 403 ShareUploadOnly}), export/download guards, and upload eligibility are
 * enforced consistently across all share-aware REST endpoints.
 */
public final class ShareAccessUtil {
    private ShareAccessUtil() {
    }

    /**
     * Resolves an active, non-expired {@link Share} linked to {@code documentId}.
     * <ul>
     *   <li>Returns {@code null} when {@code shareId} is empty, does not exist, or is not bound to {@code documentId}.</li>
     *   <li>Throws {@link ForbiddenClientException} with type {@code "ShareExpired"} when the share exists,
     *       is bound to {@code documentId}, and has passed its {@code expireDate}.</li>
     * </ul>
     *
     * @param shareId Share ID (may be null)
     * @param documentId Target document ID
     * @return Valid non-expired {@link Share}, or {@code null}
     */
    public static Share resolveActiveShareForDocument(String shareId, String documentId) {
        if (Strings.isNullOrEmpty(shareId) || Strings.isNullOrEmpty(documentId)) {
            return null;
        }
        Share share = new ShareDao().getActiveById(shareId);
        if (share == null) {
            return null;
        }
        List<Acl> aclList = new AclDao().getByTargetId(shareId);
        boolean boundToDocument = false;
        for (Acl acl : aclList) {
            if (documentId.equals(acl.getSourceId())) {
                boundToDocument = true;
                break;
            }
        }
        if (!boundToDocument) {
            return null;
        }
        if (share.isExpired()) {
            throw new ForbiddenClientException("ShareExpired", "This share link has expired");
        }
        return share;
    }

    /**
     * Blocks reading existing document files, previews, or comments when the share is in upload-only mode.
     *
     * @param share Resolved active share (may be null)
     */
    public static void assertReadableContent(Share share) {
        if (share != null && share.isUploadOnly()) {
            throw new ForbiddenClientException("ShareUploadOnly", "Existing files and comments are hidden for this upload-only share link");
        }
    }

    /**
     * Blocks exporting (PDF/ZIP) or raw file download unless the share allows export and is not upload-only.
     *
     * @param share Resolved active share (may be null)
     */
    public static void assertExportAllowed(Share share) {
        if (share != null && (share.isUploadOnly() || !share.isAllowExport())) {
            throw new ForbiddenClientException();
        }
    }

    /**
     * Validates that a share link exists, is bound to {@code documentId}, is not expired,
     * and explicitly permits file uploads ({@code allow_upload = true}).
     *
     * @param shareId Share ID
     * @param documentId Target document ID
     * @return Validated {@link Share}
     */
    public static Share requireUploadAllowed(String shareId, String documentId) {
        Share share = resolveActiveShareForDocument(shareId, documentId);
        if (share == null) {
            throw new NotFoundException();
        }
        if (!share.isAllowUpload()) {
            throw new ForbiddenClientException("ShareUploadNotAllowed", "Uploads are not allowed for this share link");
        }
        return share;
    }
}

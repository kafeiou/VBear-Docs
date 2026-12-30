package com.sismics.docs.core.util;

import com.sismics.docs.core.dao.TagDao;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Centralized download authorization policy combining exempt roles (ADMIN, tag_editor,
 * document creator, file uploader), tag-level hard-lock download blocking (Deny-Wins,
 * respecting {@code inherit_acl = false} boundaries), global {@code FILE_DOWNLOAD},
 * and document-level {@code allow_download}.
 */
public final class DownloadPolicyService {

    /**
     * Immutable evaluation outcome for a document/file download or OnlyOffice access check.
     */
    public static final class Decision {
        private final boolean allowed;
        private final boolean exempt;
        private final boolean blockedByTag;
        private final Set<String> blockingTagIds;

        public Decision(boolean allowed, boolean exempt, boolean blockedByTag, Set<String> blockingTagIds) {
            this.allowed = allowed;
            this.exempt = exempt;
            this.blockedByTag = blockedByTag;
            this.blockingTagIds = blockingTagIds == null
                    ? Collections.emptySet()
                    : Collections.unmodifiableSet(blockingTagIds);
        }

        public boolean isAllowed() {
            return allowed;
        }

        public boolean isExempt() {
            return exempt;
        }

        public boolean isBlockedByTag() {
            return blockedByTag;
        }

        public Set<String> getBlockingTagIds() {
            return blockingTagIds;
        }
    }

    private DownloadPolicyService() {
    }

    /**
     * Evaluates whether a document (or specific file within it) is blocked by any attached
     * public tag whose {@code effective_block_download} is true.
     */
    public static Set<String> findBlockingTagIds(
            String documentId,
            Map<String, TagDao.BlockDownloadSource> preloadedBlockMap,
            Collection<String> preloadedDocTagIds) {
        if (documentId == null || documentId.isEmpty()) {
            return Collections.emptySet();
        }
        TagDao tagDao = new TagDao();
        Map<String, TagDao.BlockDownloadSource> blockMap = preloadedBlockMap != null
                ? preloadedBlockMap
                : tagDao.getEffectiveBlockDownloadMap();
        if (blockMap.isEmpty()) {
            return Collections.emptySet();
        }
        Collection<String> docTagIds;
        if (preloadedDocTagIds != null) {
            docTagIds = preloadedDocTagIds;
        } else {
            Map<String, Set<String>> byDoc = tagDao.getActiveTagIdsByDocumentIds(Collections.singletonList(documentId));
            docTagIds = byDoc.getOrDefault(documentId, Collections.emptySet());
        }
        if (docTagIds.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> blocking = new LinkedHashSet<>();
        for (String tagId : docTagIds) {
            if (blockMap.containsKey(tagId)) {
                blocking.add(tagId);
            }
        }
        return blocking;
    }

    /**
     * Returns true if any active public tag on {@code documentId} is effectively download-blocked.
     */
    public static boolean isDocumentBlockedByTag(String documentId) {
        return !findBlockingTagIds(documentId, null, null).isEmpty();
    }

    /**
     * Evaluates download permission for an authenticated internal user or an external share request.
     *
     * @param documentId          Document ID (nullable for orphan files)
     * @param docOwnerId          Document creator user ID (nullable)
     * @param docAllowDownload    Document-level {@code allow_download} flag
     * @param fileOwnerId         File uploader user ID (nullable)
     * @param callerUserId        Authenticated user ID (null if anonymous)
     * @param callerPrivileged    True if caller is ADMIN or member of {@code administrators} / {@code tag_editor}
     * @param isShareRequest      True if accessed via an external share link (never exempt!)
     * @param shareAllowExport    For share requests, whether the share permits export/download
     * @param preloadedBlockMap   Optional preloaded effective block map (to avoid repeated queries)
     * @param preloadedDocTagIds  Optional preloaded active tag IDs of {@code documentId}
     * @return Decision describing effective download allowance and tag-block status
     */
    public static Decision evaluate(
            String documentId,
            String docOwnerId,
            boolean docAllowDownload,
            String fileOwnerId,
            String callerUserId,
            boolean callerPrivileged,
            boolean isShareRequest,
            boolean shareAllowExport,
            Map<String, TagDao.BlockDownloadSource> preloadedBlockMap,
            Collection<String> preloadedDocTagIds) {
        Set<String> blockingTagIds = findBlockingTagIds(documentId, preloadedBlockMap, preloadedDocTagIds);
        boolean blockedByTag = !blockingTagIds.isEmpty();

        if (isShareRequest) {
            if (!shareAllowExport || blockedByTag) {
                return new Decision(false, false, blockedByTag, blockingTagIds);
            }
            boolean allowed = ConfigUtil.canFileDownload() || docAllowDownload;
            return new Decision(allowed, false, false, blockingTagIds);
        }

        boolean isCreatorOrUploader = callerUserId != null && !callerUserId.isEmpty()
                && (callerUserId.equals(docOwnerId) || callerUserId.equals(fileOwnerId));
        boolean exempt = callerPrivileged || isCreatorOrUploader;
        if (exempt) {
            return new Decision(true, true, blockedByTag, blockingTagIds);
        }

        if (blockedByTag) {
            return new Decision(false, false, true, blockingTagIds);
        }

        boolean allowed = ConfigUtil.canFileDownload() || docAllowDownload;
        return new Decision(allowed, false, false, blockingTagIds);
    }

    /**
     * Convenience overload without preloaded caches.
     */
    public static Decision evaluate(
            String documentId,
            String docOwnerId,
            boolean docAllowDownload,
            String fileOwnerId,
            String callerUserId,
            boolean callerPrivileged,
            boolean isShareRequest,
            boolean shareAllowExport) {
        return evaluate(documentId, docOwnerId, docAllowDownload, fileOwnerId,
                callerUserId, callerPrivileged, isShareRequest, shareAllowExport, null, null);
    }
}

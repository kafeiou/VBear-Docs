package com.sismics.docs.core.dao;

import com.sismics.docs.core.model.jpa.Notification;
import com.sismics.util.context.ThreadLocalContext;
import jakarta.persistence.EntityManager;
import jakarta.persistence.NoResultException;
import jakarta.persistence.Query;

import java.util.Date;
import java.util.List;
import java.util.UUID;

/**
 * DAO for personal in-app notifications.
 */
public class NotificationDao {

    public String create(Notification notification) {
        notification.setId(UUID.randomUUID().toString());
        if (notification.getCreateDate() == null) {
            notification.setCreateDate(new Date());
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        em.persist(notification);
        return notification.getId();
    }

    public Notification getActiveByIdAndUser(String id, String userId) {
        if (id == null || userId == null) {
            return null;
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        try {
            return em.createQuery(
                    "select n from Notification n where n.id = :id and n.userId = :userId and n.deleteDate is null",
                    Notification.class)
                    .setParameter("id", id)
                    .setParameter("userId", userId)
                    .getSingleResult();
        } catch (NoResultException e) {
            return null;
        }
    }

    public long countUnread(String userId) {
        if (userId == null || userId.isEmpty()) {
            return 0L;
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Long cnt = em.createQuery(
                "select count(n.id) from Notification n where n.userId = :userId and n.deleteDate is null and n.readDate is null",
                Long.class)
                .setParameter("userId", userId)
                .getSingleResult();
        return cnt != null ? cnt : 0L;
    }

    public long countByUser(String userId, boolean unreadOnly) {
        if (userId == null || userId.isEmpty()) {
            return 0L;
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        String jpql = unreadOnly
                ? "select count(n.id) from Notification n where n.userId = :userId and n.deleteDate is null and n.readDate is null"
                : "select count(n.id) from Notification n where n.userId = :userId and n.deleteDate is null";
        Long cnt = em.createQuery(jpql, Long.class)
                .setParameter("userId", userId)
                .getSingleResult();
        return cnt != null ? cnt : 0L;
    }

    @SuppressWarnings("unchecked")
    public List<Notification> findByUser(String userId, boolean unreadOnly, int limit, int offset) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        String jpql = unreadOnly
                ? "select n from Notification n where n.userId = :userId and n.deleteDate is null and n.readDate is null order by n.createDate desc"
                : "select n from Notification n where n.userId = :userId and n.deleteDate is null order by n.createDate desc";
        Query q = em.createQuery(jpql, Notification.class)
                .setParameter("userId", userId)
                .setFirstResult(Math.max(0, offset))
                .setMaxResults(Math.max(1, Math.min(100, limit)));
        return q.getResultList();
    }

    public boolean markRead(String id, String userId) {
        Notification n = getActiveByIdAndUser(id, userId);
        if (n == null) {
            return false;
        }
        if (n.getReadDate() == null) {
            n.setReadDate(new Date());
        }
        return true;
    }

    public int markAllRead(String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        return em.createNativeQuery(
                "update T_NOTIFICATION set NTF_READDATE_D = :now "
                        + "where NTF_IDUSER_C = :userId and NTF_DELETEDATE_D is null and NTF_READDATE_D is null")
                .setParameter("now", new Date())
                .setParameter("userId", userId)
                .executeUpdate();
    }

    public boolean softDelete(String id, String userId) {
        Notification n = getActiveByIdAndUser(id, userId);
        if (n == null) {
            return false;
        }
        n.setDeleteDate(new Date());
        return true;
    }

    public int softDeleteAllRead(String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        return em.createNativeQuery(
                "update T_NOTIFICATION set NTF_DELETEDATE_D = :now "
                        + "where NTF_IDUSER_C = :userId and NTF_DELETEDATE_D is null and NTF_READDATE_D is not null")
                .setParameter("now", new Date())
                .setParameter("userId", userId)
                .executeUpdate();
    }

    /**
     * Creates or merges an unread {@link Notification#TYPE_SHARE_UPLOAD} notification for the same
     * recipient and document within the given deduplication window (e.g., 60 seconds) to avoid
     * notification flooding during multi-file share uploads.
     *
     * @param userId Recipient user ID
     * @param senderId Sender user ID (may be {@code "guest"} or authenticated user ID)
     * @param documentId Target document ID
     * @param title Notification title
     * @param shareLabel Share display label
     * @param fileLine Single-line item describing the newly uploaded file (filename, uploader, IP)
     * @param now Current timestamp
     * @param mergeWindowMs Deduplication window in milliseconds (e.g. 60_000L)
     * @return Created or updated notification ID
     */
    public String createOrMergeShareUploadNotification(
            String userId,
            String senderId,
            String documentId,
            String title,
            String shareLabel,
            String fileLine,
            Date now,
            long mergeWindowMs) {
        Date effectiveNow = now != null ? now : new Date();
        Date windowStart = new Date(effectiveNow.getTime() - Math.max(0L, mergeWindowMs));
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        List<Notification> recent = em.createQuery(
                "select n from Notification n where n.userId = :userId "
                        + "and n.type = :type and n.targetType = :targetType and n.targetId = :targetId "
                        + "and n.readDate is null and n.deleteDate is null "
                        + "and n.createDate >= :windowStart order by n.createDate desc",
                Notification.class)
                .setParameter("userId", userId)
                .setParameter("type", Notification.TYPE_SHARE_UPLOAD)
                .setParameter("targetType", Notification.TARGET_DOCUMENT)
                .setParameter("targetId", documentId)
                .setParameter("windowStart", windowStart)
                .setMaxResults(1)
                .getResultList();

        String safeShareLabel = (shareLabel == null || shareLabel.trim().isEmpty()) ? "Share" : shareLabel.trim();
        String safeFileLine = (fileLine == null ? "" : fileLine.trim());
        String bulletLine = "• " + safeFileLine;

        if (!recent.isEmpty()) {
            Notification existing = recent.get(0);
            String prevMsg = existing.getMessage() != null ? existing.getMessage() : "";
            String[] lines = prevMsg.split("\\r?\\n");
            int prevCount = 0;
            StringBuilder body = new StringBuilder();
            for (String line : lines) {
                if (line.startsWith("• ")) {
                    prevCount++;
                    body.append(line).append('\n');
                }
            }
            if (prevCount == 0 && !prevMsg.isEmpty()) {
                prevCount = 1;
                body.append("• ").append(prevMsg).append('\n');
            }
            int nextCount = prevCount + 1;
            body.append(bulletLine);
            String merged = "[" + safeShareLabel + "] (" + nextCount + ")\n" + body;
            if (merged.length() > 1950) {
                merged = merged.substring(0, 1947) + "...";
            }
            existing.setTitle(title);
            existing.setMessage(merged);
            existing.setCreateDate(effectiveNow);
            if (senderId != null) {
                existing.setSenderId(senderId);
            }
            return existing.getId();
        }

        String initialMessage = "[" + safeShareLabel + "]\n" + bulletLine;
        if (initialMessage.length() > 1950) {
            initialMessage = initialMessage.substring(0, 1947) + "...";
        }
        Notification n = new Notification()
                .setUserId(userId)
                .setSenderId(senderId)
                .setType(Notification.TYPE_SHARE_UPLOAD)
                .setTitle(title)
                .setMessage(initialMessage)
                .setTargetType(Notification.TARGET_DOCUMENT)
                .setTargetId(documentId)
                .setCreateDate(effectiveNow);
        return create(n);
    }

    /**
     * Permanently deletes ONLY read notifications whose readDate is older than {@code cutoffDate}
     * (and previously soft-deleted notifications older than {@code cutoffDate}).
     * Unread notifications are NEVER deleted.
     */
    public int purgeOldReadNotifications(Date cutoffDate) {
        if (cutoffDate == null) {
            return 0;
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        return em.createNativeQuery(
                "delete from T_NOTIFICATION "
                        + "where (NTF_READDATE_D is not null and NTF_READDATE_D < :cutoff) "
                        + "or (NTF_DELETEDATE_D is not null and NTF_DELETEDATE_D < :cutoff)")
                .setParameter("cutoff", cutoffDate)
                .executeUpdate();
    }
}

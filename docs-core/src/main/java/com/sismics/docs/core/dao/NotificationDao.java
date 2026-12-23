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

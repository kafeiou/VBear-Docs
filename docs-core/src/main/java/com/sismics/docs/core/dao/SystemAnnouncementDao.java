package com.sismics.docs.core.dao;

import com.sismics.docs.core.constant.AuditLogType;
import com.sismics.docs.core.model.jpa.AnnouncementDismiss;
import com.sismics.docs.core.model.jpa.AnnouncementGroup;
import com.sismics.docs.core.model.jpa.SystemAnnouncement;
import com.sismics.docs.core.util.AuditLogUtil;
import com.sismics.util.context.ThreadLocalContext;
import jakarta.persistence.EntityManager;
import jakarta.persistence.NoResultException;
import jakarta.persistence.Query;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * DAO for system & department announcements, group targets, and per-user dismissals.
 */
public class SystemAnnouncementDao {

    public String create(SystemAnnouncement announcement, List<String> groupIds, String actorUserId) {
        Date now = new Date();
        announcement.setId(UUID.randomUUID().toString());
        announcement.setCreateDate(now);
        announcement.setUpdateDate(now);

        EntityManager em = ThreadLocalContext.get().getEntityManager();
        em.persist(announcement);

        replaceTargetGroups(em, announcement.getId(), groupIds);
        AuditLogUtil.create(announcement, AuditLogType.CREATE, actorUserId);
        return announcement.getId();
    }

    public SystemAnnouncement update(SystemAnnouncement announcement, List<String> groupIds, String actorUserId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        SystemAnnouncement db = getActiveById(announcement.getId());
        if (db == null) {
            return null;
        }
        db.setTitle(announcement.getTitle());
        db.setContent(announcement.getContent());
        db.setLevel(announcement.getLevel());
        db.setScope(announcement.getScope());
        db.setShowOnLogin(announcement.isShowOnLogin());
        db.setEnabled(announcement.isEnabled());
        db.setStartDate(announcement.getStartDate());
        db.setEndDate(announcement.getEndDate());
        db.setUpdateDate(new Date());

        replaceTargetGroups(em, db.getId(), groupIds);
        AuditLogUtil.create(db, AuditLogType.UPDATE, actorUserId);
        return db;
    }

    public boolean softDelete(String id, String actorUserId) {
        SystemAnnouncement db = getActiveById(id);
        if (db == null) {
            return false;
        }
        Date now = new Date();
        db.setDeleteDate(now);
        db.setUpdateDate(now);
        AuditLogUtil.create(db, AuditLogType.DELETE, actorUserId);
        return true;
    }

    public SystemAnnouncement getActiveById(String id) {
        if (id == null || id.isEmpty()) {
            return null;
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        try {
            return em.createQuery(
                    "select a from SystemAnnouncement a where a.id = :id and a.deleteDate is null",
                    SystemAnnouncement.class)
                    .setParameter("id", id)
                    .getSingleResult();
        } catch (NoResultException e) {
            return null;
        }
    }

    private void replaceTargetGroups(EntityManager em, String announcementId, List<String> groupIds) {
        em.createQuery("delete from AnnouncementGroup ag where ag.announcementId = :aid")
                .setParameter("aid", announcementId)
                .executeUpdate();
        if (groupIds == null || groupIds.isEmpty()) {
            return;
        }
        Set<String> unique = new LinkedHashSet<>(groupIds);
        for (String gid : unique) {
            if (gid == null || gid.trim().isEmpty()) {
                continue;
            }
            AnnouncementGroup ag = new AnnouncementGroup()
                    .setId(UUID.randomUUID().toString())
                    .setAnnouncementId(announcementId)
                    .setGroupId(gid.trim());
            em.persist(ag);
        }
    }

    public List<String> findGroupIdsByAnnouncementId(String announcementId) {
        if (announcementId == null || announcementId.isEmpty()) {
            return Collections.emptyList();
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        return em.createQuery(
                "select ag.groupId from AnnouncementGroup ag where ag.announcementId = :aid",
                String.class)
                .setParameter("aid", announcementId)
                .getResultList();
    }

    public Map<String, List<String>> findGroupIdsByAnnouncementIds(Collection<String> announcementIds) {
        Map<String, List<String>> map = new HashMap<>();
        if (announcementIds == null || announcementIds.isEmpty()) {
            return map;
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        List<Object[]> rows = em.createQuery(
                "select ag.announcementId, ag.groupId from AnnouncementGroup ag where ag.announcementId in (:ids)",
                Object[].class)
                .setParameter("ids", announcementIds)
                .getResultList();
        for (Object[] row : rows) {
            String aid = (String) row[0];
            String gid = (String) row[1];
            map.computeIfAbsent(aid, k -> new ArrayList<>()).add(gid);
        }
        return map;
    }

    /**
     * Records a user's dismissal of an announcement banner (idempotent).
     */
    public void dismiss(String announcementId, String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Long existing = em.createQuery(
                "select count(d.id) from AnnouncementDismiss d where d.announcementId = :aid and d.userId = :uid",
                Long.class)
                .setParameter("aid", announcementId)
                .setParameter("uid", userId)
                .getSingleResult();
        if (existing != null && existing > 0) {
            return;
        }
        AnnouncementDismiss d = new AnnouncementDismiss()
                .setId(UUID.randomUUID().toString())
                .setAnnouncementId(announcementId)
                .setUserId(userId)
                .setDismissDate(new Date());
        em.persist(d);
    }

    public Set<String> findDismissedAnnouncementIds(String userId, Collection<String> announcementIds) {
        if (userId == null || userId.isEmpty() || announcementIds == null || announcementIds.isEmpty()) {
            return Collections.emptySet();
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        List<String> ids = em.createQuery(
                "select d.announcementId from AnnouncementDismiss d where d.userId = :uid and d.announcementId in (:ids)",
                String.class)
                .setParameter("uid", userId)
                .setParameter("ids", announcementIds)
                .getResultList();
        return new HashSet<>(ids);
    }

    /**
     * Returns active public login-page announcements (strictly ALL scope + showOnLogin=true + enabled + in schedule).
     */
    public List<SystemAnnouncement> findPublicLoginAnnouncements(Date now) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        List<SystemAnnouncement> list = em.createQuery(
                "select a from SystemAnnouncement a "
                        + "where a.deleteDate is null and a.enabled = true "
                        + "and a.scope = :allScope and a.showOnLogin = true "
                        + "and (a.startDate is null or a.startDate <= :now) "
                        + "and (a.endDate is null or a.endDate >= :now)",
                SystemAnnouncement.class)
                .setParameter("allScope", SystemAnnouncement.SCOPE_ALL)
                .setParameter("now", now)
                .getResultList();
        sortBySeverityAndRecency(list);
        return list;
    }

    /**
     * Returns active, undismissed announcements visible to the user (sorted URGENT > WARN > INFO, then newest).
     */
    public List<SystemAnnouncement> findActiveForUser(String userId, Set<String> visibleGroupIds, Date now) {
        List<SystemAnnouncement> candidates = findPublishedVisibleCandidates(visibleGroupIds, now, true);
        if (candidates.isEmpty()) {
            return candidates;
        }
        List<String> ids = new ArrayList<>(candidates.size());
        for (SystemAnnouncement a : candidates) {
            ids.add(a.getId());
        }
        Set<String> dismissed = findDismissedAnnouncementIds(userId, ids);
        List<SystemAnnouncement> active = new ArrayList<>();
        for (SystemAnnouncement a : candidates) {
            if (!dismissed.contains(a.getId())) {
                active.add(a);
            }
        }
        sortBySeverityAndRecency(active);
        return active;
    }

    /**
     * Returns paginated published announcements visible to the user (including dismissed and expired ones).
     */
    public List<SystemAnnouncement> findHistoryForUser(Set<String> visibleGroupIds, Date now, int limit, int offset) {
        List<SystemAnnouncement> all = findPublishedVisibleCandidates(visibleGroupIds, now, false);
        all.sort((a, b) -> Long.compare(
                b.getCreateDate() != null ? b.getCreateDate().getTime() : 0L,
                a.getCreateDate() != null ? a.getCreateDate().getTime() : 0L));
        int from = Math.max(0, offset);
        if (from >= all.size()) {
            return Collections.emptyList();
        }
        int to = Math.min(all.size(), from + Math.max(1, limit));
        return new ArrayList<>(all.subList(from, to));
    }

    public int countHistoryForUser(Set<String> visibleGroupIds, Date now) {
        return findPublishedVisibleCandidates(visibleGroupIds, now, false).size();
    }

    private List<SystemAnnouncement> findPublishedVisibleCandidates(Set<String> visibleGroupIds, Date now, boolean activeOnly) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        StringBuilder jpql = new StringBuilder(
                "select a from SystemAnnouncement a "
                        + "where a.deleteDate is null and a.enabled = true "
                        + "and (a.startDate is null or a.startDate <= :now) ");
        if (activeOnly) {
            jpql.append("and (a.endDate is null or a.endDate >= :now) ");
        }
        List<SystemAnnouncement> published = em.createQuery(jpql.toString(), SystemAnnouncement.class)
                .setParameter("now", now)
                .getResultList();
        if (published.isEmpty()) {
            return published;
        }

        List<String> groupScopedIds = new ArrayList<>();
        for (SystemAnnouncement a : published) {
            if (SystemAnnouncement.SCOPE_GROUPS.equals(a.getScope())) {
                groupScopedIds.add(a.getId());
            }
        }
        Map<String, List<String>> targetMap = findGroupIdsByAnnouncementIds(groupScopedIds);
        Set<String> safeVisible = visibleGroupIds != null ? visibleGroupIds : Collections.emptySet();

        List<SystemAnnouncement> result = new ArrayList<>();
        for (SystemAnnouncement a : published) {
            if (SystemAnnouncement.SCOPE_ALL.equals(a.getScope())) {
                result.add(a);
            } else if (SystemAnnouncement.SCOPE_GROUPS.equals(a.getScope())) {
                List<String> targets = targetMap.getOrDefault(a.getId(), Collections.emptyList());
                for (String gid : targets) {
                    if (safeVisible.contains(gid)) {
                        result.add(a);
                        break;
                    }
                }
            }
        }
        return result;
    }

    /**
     * Returns paginated announcements for management tab:
     * ADMIN sees all non-deleted announcements; non-admin department manager sees only announcements they created.
     */
    public List<SystemAnnouncement> findForManagement(boolean isAdmin, String creatorUserId,
                                                      boolean includeDisabled, int limit, int offset) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        StringBuilder jpql = new StringBuilder("select a from SystemAnnouncement a where a.deleteDate is null ");
        if (!isAdmin) {
            jpql.append("and a.userId = :creatorId ");
        }
        if (!includeDisabled) {
            jpql.append("and a.enabled = true ");
        }
        jpql.append("order by a.createDate desc");

        Query q = em.createQuery(jpql.toString(), SystemAnnouncement.class);
        if (!isAdmin) {
            q.setParameter("creatorId", creatorUserId);
        }
        q.setFirstResult(Math.max(0, offset));
        q.setMaxResults(Math.max(1, Math.min(100, limit)));
        @SuppressWarnings("unchecked")
        List<SystemAnnouncement> list = q.getResultList();
        return list;
    }

    public long countForManagement(boolean isAdmin, String creatorUserId, boolean includeDisabled) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        StringBuilder jpql = new StringBuilder("select count(a.id) from SystemAnnouncement a where a.deleteDate is null ");
        if (!isAdmin) {
            jpql.append("and a.userId = :creatorId ");
        }
        if (!includeDisabled) {
            jpql.append("and a.enabled = true ");
        }
        Query q = em.createQuery(jpql.toString(), Long.class);
        if (!isAdmin) {
            q.setParameter("creatorId", creatorUserId);
        }
        Long cnt = (Long) q.getSingleResult();
        return cnt != null ? cnt : 0L;
    }

    public static int severityRank(String level) {
        if (SystemAnnouncement.LEVEL_URGENT.equalsIgnoreCase(level)) {
            return 0;
        }
        if (SystemAnnouncement.LEVEL_WARN.equalsIgnoreCase(level)) {
            return 1;
        }
        return 2;
    }

    public static void sortBySeverityAndRecency(List<SystemAnnouncement> list) {
        list.sort((a, b) -> {
            int cmp = Integer.compare(severityRank(a.getLevel()), severityRank(b.getLevel()));
            if (cmp != 0) {
                return cmp;
            }
            long ta = a.getCreateDate() != null ? a.getCreateDate().getTime() : 0L;
            long tb = b.getCreateDate() != null ? b.getCreateDate().getTime() : 0L;
            return Long.compare(tb, ta);
        });
    }
}

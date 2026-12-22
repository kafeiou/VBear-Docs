package com.sismics.docs.core.dao;

import com.sismics.docs.core.model.jpa.RouteStepRead;
import com.sismics.util.context.ThreadLocalContext;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;

import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.UUID;

/**
 * DAO for per-user NOTIFY route step read receipts.
 */
public class RouteStepReadDao {
    /**
     * Persists a single unread receipt record for (routeStepId, userId).
     */
    public String create(String routeStepId, String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        RouteStepRead r = new RouteStepRead()
                .setId(UUID.randomUUID().toString())
                .setRouteStepId(routeStepId)
                .setUserId(userId)
                .setReadDate(null);
        em.persist(r);
        return r.getId();
    }

    /**
     * Lists all recipient receipt rows for a route step joined with user display info.
     * Each row: [userId, username, name, readDate].
     */
    @SuppressWarnings("unchecked")
    public List<Object[]> findRecipientsByStepId(String routeStepId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createNativeQuery(
                "select u.USE_ID_C, u.USE_USERNAME_C, u.USE_NAME_C, r.RSR_READDATE_D "
                        + "from T_ROUTE_STEP_READ r "
                        + "join T_USER u on u.USE_ID_C = r.RSR_IDUSER_C "
                        + "where r.RSR_IDROUTESTEP_C = :stepId "
                        + "order by (case when r.RSR_READDATE_D is null then 1 else 0 end) asc, r.RSR_READDATE_D desc, u.USE_USERNAME_C asc");
        q.setParameter("stepId", routeStepId);
        return q.getResultList();
    }

    /**
     * Counts unread notification receipts for a user across all workflows.
     */
    public long countUnreadByUserId(String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Object result = em.createNativeQuery(
                "select count(distinct rs.RTP_IDROUTE_C) "
                        + "from T_ROUTE_STEP_READ r "
                        + "join T_ROUTE_STEP rs on rs.RTP_ID_C = r.RSR_IDROUTESTEP_C "
                        + "join T_ROUTE rt on rt.RTE_ID_C = rs.RTP_IDROUTE_C "
                        + "join T_DOCUMENT d on d.DOC_ID_C = rt.RTE_IDDOCUMENT_C "
                        + "where r.RSR_IDUSER_C = :userId "
                        + "and r.RSR_READDATE_D is null "
                        + "and rs.RTP_DELETEDATE_D is null "
                        + "and rt.RTE_DELETEDATE_D is null "
                        + "and d.DOC_DELETEDATE_D is null")
                .setParameter("userId", userId)
                .getSingleResult();
        return result instanceof Number ? ((Number) result).longValue() : 0L;
    }

    /**
     * Marks all unread notification receipts for a user on a given route as read.
     *
     * @return number of rows updated
     */
    public int markRouteReadByUser(String routeId, String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createNativeQuery(
                "update T_ROUTE_STEP_READ set RSR_READDATE_D = :now "
                        + "where RSR_IDUSER_C = :userId "
                        + "and RSR_READDATE_D is null "
                        + "and RSR_IDROUTESTEP_C in ("
                        + "  select rs.RTP_ID_C from T_ROUTE_STEP rs where rs.RTP_IDROUTE_C = :routeId and rs.RTP_DELETEDATE_D is null"
                        + ")");
        q.setParameter("now", new Date());
        q.setParameter("userId", userId);
        q.setParameter("routeId", routeId);
        return q.executeUpdate();
    }

    /**
     * Marks all unread notification receipts for a user across all routes as read.
     *
     * @return number of rows updated
     */
    public int markAllReadByUser(String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createNativeQuery(
                "update T_ROUTE_STEP_READ set RSR_READDATE_D = :now "
                        + "where RSR_IDUSER_C = :userId and RSR_READDATE_D is null");
        q.setParameter("now", new Date());
        q.setParameter("userId", userId);
        return q.executeUpdate();
    }

    /**
     * Removes all read receipts associated with a route (used when an ADMIN deletes a route).
     */
    public int deleteByRouteId(String routeId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createNativeQuery(
                "delete from T_ROUTE_STEP_READ "
                        + "where RSR_IDROUTESTEP_C in ("
                        + "  select rs.RTP_ID_C from T_ROUTE_STEP rs where rs.RTP_IDROUTE_C = :routeId"
                        + ")");
        q.setParameter("routeId", routeId);
        return q.executeUpdate();
    }

    /**
     * Lists routes where the user has at least one executed NOTIFY receipt.
     * Returns rows: [routeId, documentId, documentTitle, modelName, initiatorUsername, initiatorName,
     *                lastNotifiedAt, unreadStepCount, totalStepCount, routeCreatedAt, stepNamesCsv].
     */
    @SuppressWarnings("unchecked")
    public List<Object[]> findNotifiedRoutesByUser(String userId, String readStatus, int offset, int limit) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        StringBuilder having = new StringBuilder();
        if ("unread".equalsIgnoreCase(readStatus)) {
            having.append(" having sum(case when r.RSR_READDATE_D is null then 1 else 0 end) > 0 ");
        } else if ("read".equalsIgnoreCase(readStatus)) {
            having.append(" having sum(case when r.RSR_READDATE_D is null then 1 else 0 end) = 0 ");
        }
        String sql = "select rt.RTE_ID_C, d.DOC_ID_C, d.DOC_TITLE_C, rt.RTE_NAME_C, "
                + "u.USE_USERNAME_C, u.USE_NAME_C, "
                + "max(rs.RTP_ENDDATE_D) as last_notified, "
                + "sum(case when r.RSR_READDATE_D is null then 1 else 0 end) as unread_cnt, "
                + "count(r.RSR_ID_C) as total_cnt, "
                + "min(rs.RTP_ID_C) as first_step_id "
                + "from T_ROUTE_STEP_READ r "
                + "join T_ROUTE_STEP rs on rs.RTP_ID_C = r.RSR_IDROUTESTEP_C "
                + "join T_ROUTE rt on rt.RTE_ID_C = rs.RTP_IDROUTE_C "
                + "join T_DOCUMENT d on d.DOC_ID_C = rt.RTE_IDDOCUMENT_C "
                + "left join T_USER u on u.USE_ID_C = d.DOC_IDUSER_C "
                + "where r.RSR_IDUSER_C = :userId "
                + "and rs.RTP_DELETEDATE_D is null "
                + "and rt.RTE_DELETEDATE_D is null "
                + "and d.DOC_DELETEDATE_D is null "
                + "group by rt.RTE_ID_C, d.DOC_ID_C, d.DOC_TITLE_C, rt.RTE_NAME_C, u.USE_USERNAME_C, u.USE_NAME_C "
                + having
                + "order by last_notified desc";
        Query q = em.createNativeQuery(sql);
        q.setParameter("userId", userId);
        q.setFirstResult(Math.max(0, offset));
        q.setMaxResults(Math.min(Math.max(1, limit), 100));
        return q.getResultList();
    }

    /**
     * Counts total notified routes matching the given readStatus filter.
     */
    public long countNotifiedRoutesByUser(String userId, String readStatus) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        StringBuilder having = new StringBuilder();
        if ("unread".equalsIgnoreCase(readStatus)) {
            having.append(" having sum(case when r.RSR_READDATE_D is null then 1 else 0 end) > 0 ");
        } else if ("read".equalsIgnoreCase(readStatus)) {
            having.append(" having sum(case when r.RSR_READDATE_D is null then 1 else 0 end) = 0 ");
        }
        String sql = "select count(*) from ("
                + "select rt.RTE_ID_C "
                + "from T_ROUTE_STEP_READ r "
                + "join T_ROUTE_STEP rs on rs.RTP_ID_C = r.RSR_IDROUTESTEP_C "
                + "join T_ROUTE rt on rt.RTE_ID_C = rs.RTP_IDROUTE_C "
                + "join T_DOCUMENT d on d.DOC_ID_C = rt.RTE_IDDOCUMENT_C "
                + "where r.RSR_IDUSER_C = :userId "
                + "and rs.RTP_DELETEDATE_D is null "
                + "and rt.RTE_DELETEDATE_D is null "
                + "and d.DOC_DELETEDATE_D is null "
                + "group by rt.RTE_ID_C "
                + having
                + ") t";
        Object res = em.createNativeQuery(sql).setParameter("userId", userId).getSingleResult();
        return res instanceof Number ? ((Number) res).longValue() : 0L;
    }

    /**
     * Returns routeStepIds for which the user has unread receipts inside the given route.
     */
    @SuppressWarnings("unchecked")
    public List<String> findStepIdsForUserInRoutes(String userId, Collection<String> routeIds) {
        if (routeIds == null || routeIds.isEmpty()) {
            return Collections.emptyList();
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createNativeQuery(
                "select rs.RTP_IDROUTE_C, rs.RTP_NAME_C, r.RSR_READDATE_D "
                        + "from T_ROUTE_STEP_READ r "
                        + "join T_ROUTE_STEP rs on rs.RTP_ID_C = r.RSR_IDROUTESTEP_C "
                        + "where r.RSR_IDUSER_C = :userId and rs.RTP_IDROUTE_C in :routeIds "
                        + "and rs.RTP_DELETEDATE_D is null");
        q.setParameter("userId", userId);
        q.setParameter("routeIds", routeIds);
        return q.getResultList();
    }
}

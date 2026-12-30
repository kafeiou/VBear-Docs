package com.sismics.docs.core.dao;

import com.sismics.docs.core.dao.dto.UserDelegationDto;
import com.sismics.docs.core.model.jpa.UserDelegation;
import com.sismics.docs.core.model.jpa.UserDelegationRouteModel;
import com.sismics.docs.core.util.jpa.QueryUtil;
import com.sismics.util.context.ThreadLocalContext;

import jakarta.persistence.EntityManager;
import jakarta.persistence.NoResultException;
import jakarta.persistence.Query;
import jakarta.persistence.TypedQuery;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * User delegation DAO.
 */
public class UserDelegationDao {
    public static final int MAX_DELEGATES_PER_PRINCIPAL = 10;

    public String create(UserDelegation delegation) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Date now = new Date();
        delegation.setId(UUID.randomUUID().toString());
        delegation.setScope(UserDelegation.normalizeScope(delegation.getScope()));
        delegation.setCreateDate(now);
        delegation.setUpdateDate(now);
        em.persist(delegation);
        return delegation.getId();
    }

    public UserDelegation getById(String id) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        return em.find(UserDelegation.class, id);
    }

    public UserDelegation findByPair(String principalUserId, String delegateUserId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        TypedQuery<UserDelegation> q = em.createQuery(
                "select d from UserDelegation d where d.principalUserId = :principalUserId and d.delegateUserId = :delegateUserId",
                UserDelegation.class);
        q.setParameter("principalUserId", principalUserId);
        q.setParameter("delegateUserId", delegateUserId);
        try {
            return q.getSingleResult();
        } catch (NoResultException e) {
            return null;
        }
    }

    public long countByPrincipalId(String principalUserId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        TypedQuery<Long> q = em.createQuery(
                "select count(d.id) from UserDelegation d where d.principalUserId = :principalUserId",
                Long.class);
        q.setParameter("principalUserId", principalUserId);
        Long cnt = q.getSingleResult();
        return cnt != null ? cnt : 0L;
    }

    public UserDelegation update(UserDelegation delegation) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        UserDelegation db = em.find(UserDelegation.class, delegation.getId());
        if (db == null) {
            return null;
        }
        db.setEnabled(delegation.isEnabled());
        db.setScope(UserDelegation.normalizeScope(delegation.getScope()));
        db.setStartDate(delegation.getStartDate());
        db.setEndDate(delegation.getEndDate());
        db.setNote(delegation.getNote());
        db.setUpdateDate(new Date());
        return db;
    }

    public void delete(String id) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        deleteRouteModels(id);
        UserDelegation db = em.find(UserDelegation.class, id);
        if (db != null) {
            em.remove(db);
        }
    }

    /**
     * Replaces all workflow route model bindings for the given delegation in a single transaction.
     */
    public void replaceRouteModels(String delegationId, Collection<String> routeModelIds) {
        deleteRouteModels(delegationId);
        if (delegationId == null || delegationId.isEmpty() || routeModelIds == null || routeModelIds.isEmpty()) {
            return;
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Set<String> uniqueIds = new LinkedHashSet<>();
        for (String raw : routeModelIds) {
            if (raw != null && !raw.trim().isEmpty()) {
                uniqueIds.add(raw.trim());
            }
        }
        for (String modelId : uniqueIds) {
            UserDelegationRouteModel link = new UserDelegationRouteModel()
                    .setId(UUID.randomUUID().toString())
                    .setDelegationId(delegationId)
                    .setRouteModelId(modelId);
            em.persist(link);
        }
    }

    /**
     * Deletes all workflow route model bindings for the given delegation.
     */
    public void deleteRouteModels(String delegationId) {
        if (delegationId == null || delegationId.isEmpty()) {
            return;
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        em.createQuery("delete from UserDelegationRouteModel m where m.delegationId = :delegationId")
                .setParameter("delegationId", delegationId)
                .executeUpdate();
    }

    /**
     * Returns bound route model IDs for a single delegation.
     */
    public Set<String> findRouteModelIdsByDelegationId(String delegationId) {
        if (delegationId == null || delegationId.isEmpty()) {
            return Collections.emptySet();
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        TypedQuery<String> q = em.createQuery(
                "select m.routeModelId from UserDelegationRouteModel m where m.delegationId = :delegationId",
                String.class);
        q.setParameter("delegationId", delegationId);
        return new LinkedHashSet<>(q.getResultList());
    }

    /**
     * Counts distinct workflow-scoped delegations referencing a specific route model.
     */
    public long countDelegationsByRouteModelId(String routeModelId) {
        if (routeModelId == null || routeModelId.isEmpty()) {
            return 0L;
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Number cnt = (Number) em.createNativeQuery(
                "select count(distinct m.UDR_IDDELEGATION_C) "
                        + "from T_USER_DELEGATION_ROUTE_MODEL m "
                        + "join T_USER_DELEGATION d on d.UDL_ID_C = m.UDR_IDDELEGATION_C "
                        + "where m.UDR_IDROUTEMODEL_C = :routeModelId and d.UDL_SCOPE_C = 'WORKFLOW'")
                .setParameter("routeModelId", routeModelId)
                .getSingleResult();
        return cnt == null ? 0L : cnt.longValue();
    }

    /**
     * Batch-counts distinct workflow-scoped delegations per route model ID (PostgreSQL-safe, skips empty IN).
     */
    @SuppressWarnings("unchecked")
    public Map<String, Long> countDelegationsByRouteModelIds(Collection<String> routeModelIds) {
        if (routeModelIds == null || routeModelIds.isEmpty()) {
            return Collections.emptyMap();
        }
        List<String> ids = new ArrayList<>();
        for (String id : routeModelIds) {
            if (id != null && !id.isEmpty()) {
                ids.add(id);
            }
        }
        if (ids.isEmpty()) {
            return Collections.emptyMap();
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        List<Object[]> rows = em.createNativeQuery(
                "select m.UDR_IDROUTEMODEL_C, count(distinct m.UDR_IDDELEGATION_C) "
                        + "from T_USER_DELEGATION_ROUTE_MODEL m "
                        + "join T_USER_DELEGATION d on d.UDL_ID_C = m.UDR_IDDELEGATION_C "
                        + "where m.UDR_IDROUTEMODEL_C in (:ids) and d.UDL_SCOPE_C = 'WORKFLOW' "
                        + "group by m.UDR_IDROUTEMODEL_C")
                .setParameter("ids", ids)
                .getResultList();
        Map<String, Long> result = new LinkedHashMap<>();
        for (Object[] row : rows) {
            String rmId = (String) row[0];
            Number cnt = (Number) row[1];
            result.put(rmId, cnt == null ? 0L : cnt.longValue());
        }
        return result;
    }

    /**
     * Lists all delegations configured BY the given principal user (outgoing).
     */
    public List<UserDelegationDto> findOutgoingByPrincipalId(String principalUserId) {
        return findDtoList("d.UDL_IDPRINCIPAL_C = :userId", principalUserId);
    }

    /**
     * Lists all delegations granted TO the given delegate user (incoming).
     */
    public List<UserDelegationDto> findIncomingByDelegateId(String delegateUserId) {
        return findDtoList("d.UDL_IDDELEGATE_C = :userId", delegateUserId);
    }

    /**
     * Lists all delegations across the entire system (for ADMIN global overview).
     */
    public List<UserDelegationDto> findAll() {
        return findDtoList(null, null);
    }

    /**
     * Finds all currently enabled delegations whose end_date has passed (matching status == EXPIRED).
     */
    public List<UserDelegation> findExpiredEnabled(Date now) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Date ref = now != null ? now : new Date();
        TypedQuery<UserDelegation> q = em.createQuery(
                "select d from UserDelegation d where d.enabled = true and d.endDate is not null and d.endDate < :now",
                UserDelegation.class);
        q.setParameter("now", ref);
        return q.getResultList();
    }

    @SuppressWarnings("unchecked")
    private List<UserDelegationDto> findDtoList(String whereClause, String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        String sql = "select d.UDL_ID_C, d.UDL_IDPRINCIPAL_C, up.USE_USERNAME_C, up.USE_NAME_C, "
                + " up.USE_DELETEDATE_D, up.USE_DISABLEDATE_D, "
                + " d.UDL_IDDELEGATE_C, ud.USE_USERNAME_C, ud.USE_NAME_C, "
                + " ud.USE_DELETEDATE_D, ud.USE_DISABLEDATE_D, "
                + " d.UDL_ENABLED_B, d.UDL_SCOPE_C, d.UDL_STARTDATE_D, d.UDL_ENDDATE_D, d.UDL_NOTE_C, "
                + " d.UDL_CREATEDBY_C, d.UDL_CREATEDATE_D, d.UDL_UPDATEDATE_D "
                + " from T_USER_DELEGATION d "
                + " join T_USER up on up.USE_ID_C = d.UDL_IDPRINCIPAL_C "
                + " join T_USER ud on ud.USE_ID_C = d.UDL_IDDELEGATE_C "
                + (whereClause != null ? (" where " + whereClause) : "")
                + " order by d.UDL_CREATEDATE_D desc";
        Query q = em.createNativeQuery(sql);
        if (whereClause != null) {
            q.setParameter("userId", userId);
        }
        List<Object[]> rows = q.getResultList();
        List<UserDelegationDto> result = new ArrayList<>(rows.size());
        Map<String, UserDelegationDto> byId = new LinkedHashMap<>();
        List<String> workflowDelegationIds = new ArrayList<>();
        for (Object[] o : rows) {
            int i = 0;
            UserDelegationDto dto = new UserDelegationDto();
            dto.setId((String) o[i++]);
            dto.setPrincipalUserId((String) o[i++]);
            dto.setPrincipalUsername((String) o[i++]);
            dto.setPrincipalName((String) o[i++]);
            Object pDel = o[i++];
            Object pDis = o[i++];
            dto.setPrincipalActive(pDel == null && pDis == null);
            dto.setDelegateUserId((String) o[i++]);
            dto.setDelegateUsername((String) o[i++]);
            dto.setDelegateName((String) o[i++]);
            Object dDel = o[i++];
            Object dDis = o[i++];
            dto.setDelegateActive(dDel == null && dDis == null);
            Object enabledObj = o[i++];
            boolean enabled = enabledObj instanceof Boolean
                    ? (Boolean) enabledObj
                    : (enabledObj instanceof Number && ((Number) enabledObj).intValue() != 0);
            dto.setEnabled(enabled);
            dto.setScope((String) o[i++]);
            dto.setStartTimestamp(QueryUtil.toEpochMillis(o[i++]));
            dto.setEndTimestamp(QueryUtil.toEpochMillis(o[i++]));
            dto.setNote((String) o[i++]);
            dto.setCreatedBy((String) o[i++]);
            dto.setCreateTimestamp(QueryUtil.toEpochMillis(o[i++]));
            dto.setUpdateTimestamp(QueryUtil.toEpochMillis(o[i]));
            result.add(dto);
            byId.put(dto.getId(), dto);
            if (dto.isWorkflowScope()) {
                workflowDelegationIds.add(dto.getId());
            }
        }

        if (!workflowDelegationIds.isEmpty()) {
            List<Object[]> linkRows = em.createNativeQuery(
                    "select m.UDR_IDDELEGATION_C, m.UDR_IDROUTEMODEL_C, rm.RTM_NAME_C, rm.RTM_CATEGORY_C, rm.RTM_DELETEDATE_D "
                            + "from T_USER_DELEGATION_ROUTE_MODEL m "
                            + "left join T_ROUTE_MODEL rm on rm.RTM_ID_C = m.UDR_IDROUTEMODEL_C "
                            + "where m.UDR_IDDELEGATION_C in (:delegationIds) "
                            + "order by coalesce(rm.RTM_CATEGORY_C, ''), coalesce(rm.RTM_NAME_C, m.UDR_IDROUTEMODEL_C)")
                    .setParameter("delegationIds", workflowDelegationIds)
                    .getResultList();
            for (Object[] lr : linkRows) {
                String delId = (String) lr[0];
                String modelId = (String) lr[1];
                String modelName = lr[2] != null ? (String) lr[2] : modelId;
                String modelCat = lr[3] != null ? (String) lr[3] : "";
                boolean deleted = lr[2] == null || lr[4] != null;
                UserDelegationDto parent = byId.get(delId);
                if (parent != null) {
                    parent.getRouteModels().add(new UserDelegationDto.RouteModelRef(modelId, modelName, modelCat, deleted));
                }
            }
        }
        return result;
    }
}

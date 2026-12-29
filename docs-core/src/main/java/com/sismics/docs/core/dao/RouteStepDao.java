package com.sismics.docs.core.dao;

import com.google.common.base.Joiner;
import com.sismics.docs.core.constant.AclTargetType;
import com.sismics.docs.core.constant.RouteStepTransition;
import com.sismics.docs.core.constant.RouteStepType;
import com.sismics.docs.core.dao.criteria.RouteStepCriteria;
import com.sismics.docs.core.dao.dto.RouteStepDto;
import com.sismics.docs.core.model.jpa.RouteStep;
import com.sismics.docs.core.util.jpa.QueryParam;
import com.sismics.docs.core.util.jpa.QueryUtil;
import com.sismics.docs.core.util.jpa.SortCriteria;
import com.sismics.util.context.ThreadLocalContext;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.sql.Timestamp;
import java.util.*;

/**
 * Route step DAO.
 * 
 * @author bgamard
 */
public class RouteStepDao {
    /**
     * Creates a new route step.
     *
     * @param routeStep Route step
     * @return New ID
     */
    public String create(RouteStep routeStep) {
        // Create the UUID
        routeStep.setId(UUID.randomUUID().toString());

        // Create the route step
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        routeStep.setCreateDate(new Date());
        em.persist(routeStep);

        return routeStep.getId();
    }

    /**
     * Get the current route step from a document.
     *
     * @param documentId Document ID
     * @return Current route step
     */
    public RouteStepDto getCurrentStep(String documentId) {
        List<RouteStepDto> currentSteps = getCurrentSteps(documentId);
        return currentSteps.isEmpty() ? null : currentSteps.get(0);
    }

    /**
     * Get all currently active (concurrent) route steps from a document.
     * For normal sequential steps, returns a 1-element list.
     * For parallel countersign batches, returns all unended steps sharing the leading step's parallelGroup.
     *
     * @param documentId Document ID
     * @return List of active route steps (empty if none)
     */
    public List<RouteStepDto> getCurrentSteps(String documentId) {
        List<RouteStepDto> pending = findByCriteria(new RouteStepCriteria()
                .setDocumentId(documentId)
                .setEndDateIsNull(true), new SortCriteria(6, true));
        if (pending.isEmpty()) {
            return Collections.emptyList();
        }
        RouteStepDto first = pending.get(0);
        String pg = first.getParallelGroup();
        if (pg == null || pg.isEmpty()) {
            return Collections.singletonList(first);
        }
        List<RouteStepDto> batch = new ArrayList<>();
        for (RouteStepDto s : pending) {
            if (pg.equals(s.getParallelGroup())) {
                batch.add(s);
            }
        }
        return batch;
    }

    /**
     * Returns the list of all route steps.
     *
     * @param criteria Search criteria
     * @param sortCriteria Sort criteria
     * @return List of route steps
     */
    public List<RouteStepDto> findByCriteria(RouteStepCriteria criteria, SortCriteria sortCriteria) {
        Map<String, Object> parameterMap = new HashMap<>();
        List<String> criteriaList = new ArrayList<>();

        StringBuilder sb = new StringBuilder("select rs.RTP_ID_C, rs.RTP_NAME_C c0, rs.RTP_TYPE_C c1, rs.RTP_TRANSITION_C c2, rs.RTP_COMMENT_C c3, rs.RTP_IDTARGET_C c4, u.USE_USERNAME_C as targetUsername, g.GRP_NAME_C, rs.RTP_ENDDATE_D c5, uv.USE_USERNAME_C as validatorUsername, rs.RTP_IDROUTE_C, rs.RTP_TRANSITIONS_C, rs.RTP_ORDER_N c6, rs.RTP_ALLOWUPLOAD_B, rs.RTP_REQUIREUPLOAD_B, rs.RTP_FORMFIELDS_C, rs.RTP_FORMDATA_C, rs.RTP_REASSIGNLOG_C, rs.RTP_SKIPIFSAME_B, rs.RTP_ALLOWREJECT_B, rs.RTP_ALLOWREASSIGN_B, rs.RTP_PARALLELGROUP_C, rs.RTP_PARALLELMODE_C, rs.RTP_ROUTINGRULES_C, udf.USE_USERNAME_C as delegatedForUsername, udf.USE_NAME_C as delegatedForName")
            .append(" from T_ROUTE_STEP rs ")
            .append(" join T_ROUTE r on r.RTE_ID_C = rs.RTP_IDROUTE_C ")
            .append(" left join T_USER uv on uv.USE_ID_C = rs.RTP_IDVALIDATORUSER_C ")
            .append(" left join T_USER udf on udf.USE_ID_C = rs.RTP_IDDELEGATEDFOR_C ")
            .append(" left join T_USER u on u.USE_ID_C = rs.RTP_IDTARGET_C ")
            .append(" left join T_SHARE s on s.SHA_ID_C = rs.RTP_IDTARGET_C ")
            .append(" left join T_GROUP g on g.GRP_ID_C = rs.RTP_IDTARGET_C ");

        // Add search criterias
        if (criteria.getDocumentId() != null) {
            criteriaList.add("r.RTE_IDDOCUMENT_C = :documentId");
            parameterMap.put("documentId", criteria.getDocumentId());
        }
        if (criteria.getRouteId() != null) {
            criteriaList.add("rs.RTP_IDROUTE_C = :routeId");
            parameterMap.put("routeId", criteria.getRouteId());
        }
        if (criteria.getEndDateIsNull() != null) {
            criteriaList.add("RTP_ENDDATE_D is " + (criteria.getEndDateIsNull() ? "" : "not") + " null");
        }
        criteriaList.add("rs.RTP_DELETEDATE_D is null");

        sb.append(" where ");
        sb.append(Joiner.on(" and ").join(criteriaList));

        // Perform the search
        QueryParam queryParam = QueryUtil.getSortedQueryParam(new QueryParam(sb.toString(), parameterMap), sortCriteria);
        @SuppressWarnings("unchecked")
        List<Object[]> l = QueryUtil.getNativeQuery(queryParam).getResultList();

        // Assemble results
        List<RouteStepDto> dtoList = new ArrayList<>();
        for (Object[] o : l) {
            int i = 0;
            RouteStepDto dto = new RouteStepDto();
            dto.setId((String) o[i++]);
            dto.setName((String) o[i++]);
            dto.setType(RouteStepType.valueOf((String) o[i++]));
            dto.setTransition((String) o[i++]);
            dto.setComment((String) o[i++]);
            dto.setTargetId((String) o[i++]);
            String userName = (String) o[i++];
            String groupName = (String) o[i++];
            if (userName != null) {
                dto.setTargetName(userName);
                dto.setTargetType(AclTargetType.USER.name());
            }
            if (groupName != null) {
                dto.setTargetName(groupName);
                dto.setTargetType(AclTargetType.GROUP.name());
            }
            if (com.sismics.docs.core.util.RoutingUtil.UNASSIGNED_TARGET_ID.equals(dto.getTargetId())) {
                dto.setTargetName("");
                dto.setTargetType(com.sismics.docs.core.util.RoutingUtil.UNASSIGNED_TARGET_ID);
            }
            dto.setEndDateTimestamp(QueryUtil.toEpochMillis(o[i++]));
            dto.setValidatorUserName((String) o[i++]);
            dto.setRouteId((String) o[i++]);
            dto.setTransitions((String) o[i++]);
            Number orderNum = (Number) o[i++];
            dto.setOrder(orderNum == null ? 0 : orderNum.intValue());
            dto.setAllowUpload(Boolean.TRUE.equals(o[i++]));
            dto.setRequireUpload(Boolean.TRUE.equals(o[i++]));
            dto.setFormFields(com.sismics.docs.core.util.WorkflowFormUtil.clobToString(o[i++]));
            dto.setFormData(com.sismics.docs.core.util.WorkflowFormUtil.clobToString(o[i++]));
            dto.setReassignLog((String) o[i++]);
            dto.setSkipIfSameAsPrevious(Boolean.TRUE.equals(o[i++]));
            dto.setAllowReject(Boolean.TRUE.equals(o[i++]));
            dto.setAllowReassign(Boolean.TRUE.equals(o[i++]));
            dto.setParallelGroup((String) o[i++]);
            dto.setParallelMode((String) o[i++]);
            dto.setRoutingRules((String) o[i++]);
            dto.setDelegatedForUserName((String) o[i++]);
            dto.setDelegatedForName((String) o[i]);
            dtoList.add(dto);
        }
        return dtoList;
    }

    /**
     * End a route step.
     *
     * @param id Route step ID
     * @param transition Transition
     * @param comment Comment
     * @param validatorUserId Validator user ID
     */
    public void endRouteStep(String id, RouteStepTransition transition, String comment, String validatorUserId) {
        endRouteStep(id, transition, comment, validatorUserId, null, null);
    }

    /**
     * End a route step with optional submitted step form data JSON.
     */
    public void endRouteStep(String id, RouteStepTransition transition, String comment, String validatorUserId, String formData) {
        endRouteStep(id, transition, comment, validatorUserId, formData, null);
    }

    /**
     * End a route step with optional submitted step form data JSON and optional delegated principal user ID.
     */
    public void endRouteStep(String id, RouteStepTransition transition, String comment, String validatorUserId,
                             String formData, String delegatedForUserId) {
        StringBuilder sb = new StringBuilder("update T_ROUTE_STEP r ");
        sb.append(" set RTP_ENDDATE_D = :endDate, RTP_TRANSITION_C = :transition, RTP_COMMENT_C = :comment, ");
        sb.append(" RTP_IDVALIDATORUSER_C = :validatorUserId, RTP_FORMDATA_C = :formData, RTP_IDDELEGATEDFOR_C = :delegatedForUserId ");
        sb.append(" where r.RTP_ID_C = :id");

        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createNativeQuery(sb.toString());
        q.setParameter("endDate", new Date());
        q.setParameter("transition", transition.name());
        q.setParameter("comment", comment);
        q.setParameter("validatorUserId", validatorUserId);
        q.setParameter("formData", formData);
        q.setParameter("delegatedForUserId", delegatedForUserId);
        q.setParameter("id", id);
        q.executeUpdate();
    }

    /**
     * Gets an active (non-deleted) route step entity by ID.
     */
    public RouteStep getActiveById(String id) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        RouteStep step = em.find(RouteStep.class, id);
        if (step == null || step.getDeleteDate() != null) {
            return null;
        }
        return step;
    }

    /**
     * Reassigns a pending route step's target and persists the updated reassignment log JSON.
     */
    public void reassignTarget(String id, String newTargetId, String reassignLogJson) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        em.createNativeQuery(
                "update T_ROUTE_STEP set RTP_IDTARGET_C = :targetId, RTP_REASSIGNLOG_C = :reassignLog "
                        + "where RTP_ID_C = :id and RTP_ENDDATE_D is null and RTP_DELETEDATE_D is null")
                .setParameter("targetId", newTargetId)
                .setParameter("reassignLog", reassignLogJson)
                .setParameter("id", id)
                .executeUpdate();
    }

    /**
     * Soft-deletes all remaining unended placeholder steps of a route (used when returning a rejected step to an earlier step
     * before appending fresh cloned steps so historical completed/rejected rows remain immutable).
     */
    public void deletePendingSteps(String routeId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        em.createNativeQuery(
                "update T_ROUTE_STEP set RTP_DELETEDATE_D = :now "
                        + "where RTP_IDROUTE_C = :routeId and RTP_ENDDATE_D is null and RTP_DELETEDATE_D is null")
                .setParameter("now", new Date())
                .setParameter("routeId", routeId)
                .executeUpdate();
    }

    /**
     * Marks all remaining unended steps of a route as CANCELLED (used when a step is rejected or route is cancelled).
     *
     * @param routeId Route ID
     */
    public void cancelRemainingSteps(String routeId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        em.createNativeQuery(
                "update T_ROUTE_STEP set RTP_ENDDATE_D = :endDate, RTP_TRANSITION_C = :transition "
                        + "where RTP_IDROUTE_C = :routeId and RTP_ENDDATE_D is null and RTP_DELETEDATE_D is null")
                .setParameter("endDate", new Date())
                .setParameter("transition", RouteStepTransition.CANCELLED.name())
                .setParameter("routeId", routeId)
                .executeUpdate();
    }

    /**
     * Ends all other pending sibling steps in the same parallel countersign group
     * (used when ANY-mode completes or when a sibling rejects/returns).
     */
    public void endParallelSiblings(String routeId, String parallelGroup, String excludeStepId,
                                    RouteStepTransition transition, String comment, String validatorUserId) {
        if (parallelGroup == null || parallelGroup.isEmpty()) {
            return;
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        em.createNativeQuery(
                "update T_ROUTE_STEP set RTP_ENDDATE_D = :endDate, RTP_TRANSITION_C = :transition, "
                        + "RTP_COMMENT_C = :comment, RTP_IDVALIDATORUSER_C = :validatorUserId "
                        + "where RTP_IDROUTE_C = :routeId and RTP_PARALLELGROUP_C = :pg "
                        + "and RTP_ID_C <> :excludeId and RTP_ENDDATE_D is null and RTP_DELETEDATE_D is null")
                .setParameter("endDate", new Date())
                .setParameter("transition", transition.name())
                .setParameter("comment", comment)
                .setParameter("validatorUserId", validatorUserId)
                .setParameter("routeId", routeId)
                .setParameter("pg", parallelGroup)
                .setParameter("excludeId", excludeStepId)
                .executeUpdate();
    }

    /**
     * Updates a pending step's target ID and optional routing rules JSON during dynamic advancement.
     */
    public void updateTargetAndRules(String id, String newTargetId, String routingRules) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        em.createNativeQuery(
                "update T_ROUTE_STEP set RTP_IDTARGET_C = :targetId, RTP_ROUTINGRULES_C = :rules "
                        + "where RTP_ID_C = :id and RTP_ENDDATE_D is null and RTP_DELETEDATE_D is null")
                .setParameter("targetId", newTargetId)
                .setParameter("rules", routingRules)
                .setParameter("id", id)
                .executeUpdate();
    }

    /**
     * Soft-deletes a single pending placeholder step (used when expanding a dynamic FORM_TARGETS step mid-flight).
     */
    public void softDeleteStep(String id) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        em.createNativeQuery("update T_ROUTE_STEP set RTP_DELETEDATE_D = :now where RTP_ID_C = :id and RTP_DELETEDATE_D is null")
                .setParameter("now", new Date())
                .setParameter("id", id)
                .executeUpdate();
    }

    /**
     * Shifts order values of pending steps with order > afterOrder by delta to make room for mid-flight expanded steps.
     */
    public void shiftPendingOrdersAfter(String routeId, int afterOrder, int delta) {
        if (delta == 0) {
            return;
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        em.createNativeQuery(
                "update T_ROUTE_STEP set RTP_ORDER_N = RTP_ORDER_N + :delta "
                        + "where RTP_IDROUTE_C = :routeId and RTP_ORDER_N > :afterOrder and RTP_ENDDATE_D is null and RTP_DELETEDATE_D is null")
                .setParameter("delta", delta)
                .setParameter("routeId", routeId)
                .setParameter("afterOrder", afterOrder)
                .executeUpdate();
    }
}

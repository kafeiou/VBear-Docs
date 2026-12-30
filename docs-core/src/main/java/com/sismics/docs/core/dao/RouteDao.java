package com.sismics.docs.core.dao;

import com.google.common.base.Joiner;
import com.google.common.base.Strings;
import com.sismics.docs.core.constant.AuditLogType;
import com.sismics.docs.core.constant.RouteStepTransition;
import com.sismics.docs.core.dao.criteria.RouteCriteria;
import com.sismics.docs.core.dao.dto.RouteDto;
import com.sismics.docs.core.model.jpa.Route;
import com.sismics.docs.core.util.AuditLogUtil;
import com.sismics.docs.core.util.jpa.QueryParam;
import com.sismics.docs.core.util.jpa.QueryUtil;
import com.sismics.docs.core.util.jpa.SortCriteria;
import com.sismics.util.context.ThreadLocalContext;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.sql.Timestamp;
import java.util.*;

/**
 * Route DAO.
 * 
 * @author bgamard
 */
public class RouteDao {
    /**
     * Creates a new route.
     *
     * @param route Route
     * @param userId User ID
     * @return New ID
     */
    public String create(Route route, String userId) {
        // Create the UUID
        route.setId(UUID.randomUUID().toString());

        // Create the route
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        route.setCreateDate(new Date());
        if (Strings.isNullOrEmpty(route.getCreatorUserId())) {
            route.setCreatorUserId(userId);
        }
        if (route.getVersion() == null || route.getVersion() < 1) {
            route.setVersion(1);
        }
        em.persist(route);

        // Create audit log
        AuditLogUtil.create(route, AuditLogType.CREATE, userId);

        return route.getId();
    }

    /**
     * Returns the list of all routes.
     *
     * @param criteria Search criteria
     * @param sortCriteria Sort criteria
     * @return List of routes
     */
    public List<RouteDto> findByCriteria(RouteCriteria criteria, SortCriteria sortCriteria) {
        Map<String, Object> parameterMap = new HashMap<String, Object>();
        List<String> criteriaList = new ArrayList<>();

        StringBuilder sb = new StringBuilder(
                "select r.RTE_ID_C c0, r.RTE_NAME_C c1, r.RTE_CREATEDATE_D c2, r.RTE_VERSION_N c3, "
                        + "uc.USE_USERNAME_C, uc.USE_NAME_C, r.RTE_DESCRIPTION_C, r.RTE_IDROUTEMODEL_C, r.RTE_FORMFIELDS_C, r.RTE_FORMDATA_C, "
                        + "coalesce(r.RTE_IDCREATOR_C, al.LOG_IDUSER_C), r.RTE_HEADER_C, r.RTE_FOOTER_C, r.RTE_SHARETOKEN_C, r.RTE_DEPTNAME_C, "
                        + "r.RTE_CANCELREASON_C, r.RTE_CANCELUSER_C, ucan.USE_USERNAME_C, r.RTE_IDDEPTGROUP_C, "
                        + "r.RTE_DOCXTEMPLATEID_C, r.RTE_DOCXTEMPLATENAME_C, r.RTE_DOCXAPPENDHISTORY_B, "
                        + "r.RTE_SHAREPDFMODE_C, r.RTE_SHAREAPPENDHISTORY_B");
        sb.append(" from T_ROUTE r ");
        sb.append(" left join T_AUDIT_LOG al on al.LOG_IDENTITY_C = r.RTE_ID_C and al.LOG_CLASSENTITY_C = 'Route' and al.LOG_TYPE_C = 'CREATE' ");
        sb.append(" left join T_USER uc on uc.USE_ID_C = coalesce(r.RTE_IDCREATOR_C, al.LOG_IDUSER_C) ");
        sb.append(" left join T_USER ucan on ucan.USE_ID_C = r.RTE_CANCELUSER_C ");

        // Add search criterias
        if (criteria.getDocumentId() != null) {
            criteriaList.add("r.RTE_IDDOCUMENT_C = :documentId");
            parameterMap.put("documentId", criteria.getDocumentId());
        }
        criteriaList.add("r.RTE_DELETEDATE_D is null");

        sb.append(" where ");
        sb.append(Joiner.on(" and ").join(criteriaList));

        // Perform the search
        QueryParam queryParam = QueryUtil.getSortedQueryParam(new QueryParam(sb.toString(), parameterMap), sortCriteria);
        @SuppressWarnings("unchecked")
        List<Object[]> l = QueryUtil.getNativeQuery(queryParam).getResultList();

        // Assemble results (deduplicate by routeId in case multiple audit logs exist)
        Map<String, RouteDto> seen = new LinkedHashMap<>();
        for (Object[] o : l) {
            int i = 0;
            String id = (String) o[i++];
            if (seen.containsKey(id)) {
                continue;
            }
            RouteDto dto = new RouteDto();
            dto.setId(id);
            dto.setName((String) o[i++]);
            dto.setCreateTimestamp(QueryUtil.toEpochMillis(o[i++]));
            Number ver = (Number) o[i++];
            dto.setVersion(ver == null ? 1 : ver.intValue());
            dto.setCreatorUsername((String) o[i++]);
            dto.setCreatorName((String) o[i++]);
            dto.setDescription((String) o[i++]);
            dto.setRouteModelId((String) o[i++]);
            dto.setFormFields(com.sismics.docs.core.util.WorkflowFormUtil.clobToString(o[i++]));
            dto.setFormData(com.sismics.docs.core.util.WorkflowFormUtil.clobToString(o[i++]));
            dto.setCreatorUserId((String) o[i++]);
            dto.setHeader((String) o[i++]);
            dto.setFooter((String) o[i++]);
            dto.setShareToken((String) o[i++]);
            dto.setDepartmentName((String) o[i++]);
            dto.setCancelReason((String) o[i++]);
            dto.setCancelUserId((String) o[i++]);
            dto.setCancelUsername((String) o[i++]);
            dto.setDepartmentGroupId((String) o[i++]);
            dto.setDocxTemplateId((String) o[i++]);
            dto.setDocxTemplateName((String) o[i++]);
            Object ah = o[i++];
            dto.setDocxAppendHistory(ah == null || Boolean.TRUE.equals(ah));
            String spm = (String) o[i++];
            dto.setSharePdfMode(Strings.isNullOrEmpty(spm) ? "STANDARD" : spm);
            Object sah = o[i];
            dto.setShareAppendHistory(sah == null || Boolean.TRUE.equals(sah));
            seen.put(id, dto);
        }
        return new ArrayList<>(seen.values());
    }

    /**
     * Cancels an active route without deleting it, freezing the current and all remaining steps as CANCELLED
     * so the route remains permanently in the immutable workflow history.
     *
     * @param routeId Route ID
     * @param currentStepId Current active route step ID
     * @param comment Optional cancellation reason
     * @param userId Actor user ID
     */
    public void cancelRoute(String routeId, String currentStepId, String comment, String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Date now = new Date();

        if (!Strings.isNullOrEmpty(currentStepId)) {
            em.createNativeQuery(
                    "update T_ROUTE_STEP set RTP_ENDDATE_D = :endDate, RTP_TRANSITION_C = :transition, "
                            + "RTP_COMMENT_C = :comment, RTP_IDVALIDATORUSER_C = :userId "
                            + "where RTP_ID_C = :stepId and RTP_ENDDATE_D is null and RTP_DELETEDATE_D is null")
                    .setParameter("endDate", now)
                    .setParameter("transition", RouteStepTransition.CANCELLED.name())
                    .setParameter("comment", Strings.emptyToNull(comment))
                    .setParameter("userId", userId)
                    .setParameter("stepId", currentStepId)
                    .executeUpdate();
        }

        em.createNativeQuery(
                "update T_ROUTE_STEP set RTP_ENDDATE_D = :endDate, RTP_TRANSITION_C = :transition "
                        + "where RTP_IDROUTE_C = :routeId and RTP_ENDDATE_D is null and RTP_DELETEDATE_D is null")
                .setParameter("endDate", now)
                .setParameter("transition", RouteStepTransition.CANCELLED.name())
                .setParameter("routeId", routeId)
                .executeUpdate();

        em.createNativeQuery(
                "update T_ROUTE set RTE_CANCELREASON_C = :comment, RTE_CANCELUSER_C = :userId "
                        + "where RTE_ID_C = :routeId and RTE_DELETEDATE_D is null")
                .setParameter("comment", Strings.emptyToNull(comment))
                .setParameter("userId", userId)
                .setParameter("routeId", routeId)
                .executeUpdate();

        Route route = em.find(Route.class, routeId);
        if (route != null) {
            AuditLogUtil.create(route, AuditLogType.UPDATE, userId);
        }
    }

    private static final String ACTIVE_STEP_BATCH_PREDICATE =
            "(rs.RTP_ORDER_N = (select min(rs2.RTP_ORDER_N) from T_ROUTE_STEP rs2 "
                    + "where rs2.RTP_IDROUTE_C = r.RTE_ID_C and rs2.RTP_ENDDATE_D is null and rs2.RTP_DELETEDATE_D is null) "
                    + "or (rs.RTP_PARALLELGROUP_C is not null and rs.RTP_PARALLELGROUP_C = ("
                    + "select rs3.RTP_PARALLELGROUP_C from T_ROUTE_STEP rs3 "
                    + "where rs3.RTP_IDROUTE_C = r.RTE_ID_C and rs3.RTP_ENDDATE_D is null and rs3.RTP_DELETEDATE_D is null "
                    + "and rs3.RTP_ORDER_N = (select min(rs2.RTP_ORDER_N) from T_ROUTE_STEP rs2 "
                    + "where rs2.RTP_IDROUTE_C = r.RTE_ID_C and rs2.RTP_ENDDATE_D is null and rs2.RTP_DELETEDATE_D is null))))";

    /**
     * Counts the number of active routes whose current step (or parallel batch) targets any ID in {@code targetIdList}.
     *
     * @param targetIdList User and group target IDs
     * @return Pending review count
     */
    public long countPendingRoutes(List<String> targetIdList) {
        if (targetIdList == null || targetIdList.isEmpty()) {
            return 0L;
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createNativeQuery(
                "select count(distinct r.RTE_ID_C) "
                        + "from T_ROUTE r "
                        + "join T_DOCUMENT d on d.DOC_ID_C = r.RTE_IDDOCUMENT_C and d.DOC_DELETEDATE_D is null "
                        + "join T_ROUTE_STEP rs on rs.RTP_IDROUTE_C = r.RTE_ID_C and rs.RTP_ENDDATE_D is null and rs.RTP_DELETEDATE_D is null "
                        + "where r.RTE_DELETEDATE_D is null "
                        + "and " + ACTIVE_STEP_BATCH_PREDICATE + " "
                        + "and rs.RTP_IDTARGET_C in (:targetIdList)");
        q.setParameter("targetIdList", targetIdList);
        Number count = (Number) q.getSingleResult();
        return count == null ? 0L : count.longValue();
    }

    /**
     * Returns the distinct active route IDs whose current step (or parallel batch) targets any ID in {@code targetIdList}.
     *
     * @param targetIdList User and group target IDs
     * @return Distinct pending route IDs
     */
    @SuppressWarnings("unchecked")
    public Set<String> findPendingRouteIds(List<String> targetIdList) {
        if (targetIdList == null || targetIdList.isEmpty()) {
            return Collections.emptySet();
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createNativeQuery(
                "select distinct r.RTE_ID_C "
                        + "from T_ROUTE r "
                        + "join T_DOCUMENT d on d.DOC_ID_C = r.RTE_IDDOCUMENT_C and d.DOC_DELETEDATE_D is null "
                        + "join T_ROUTE_STEP rs on rs.RTP_IDROUTE_C = r.RTE_ID_C and rs.RTP_ENDDATE_D is null and rs.RTP_DELETEDATE_D is null "
                        + "where r.RTE_DELETEDATE_D is null "
                        + "and " + ACTIVE_STEP_BATCH_PREDICATE + " "
                        + "and rs.RTP_IDTARGET_C in (:targetIdList)");
        q.setParameter("targetIdList", targetIdList);
        List<Object> rows = q.getResultList();
        Set<String> ids = new LinkedHashSet<>(rows.size());
        for (Object row : rows) {
            if (row != null) {
                ids.add(row.toString());
            }
        }
        return ids;
    }

    /**
     * Returns distinct active pending route IDs targeting any ID in {@code targetIdList}
     * whose source {@code RTE_IDROUTEMODEL_C} is in {@code routeModelIds} (PostgreSQL-safe, skips empty IN).
     */
    @SuppressWarnings("unchecked")
    public Set<String> findPendingRouteIdsByModels(Collection<String> targetIdList, Collection<String> routeModelIds) {
        if (targetIdList == null || targetIdList.isEmpty() || routeModelIds == null || routeModelIds.isEmpty()) {
            return Collections.emptySet();
        }
        List<String> targets = new ArrayList<>(targetIdList);
        List<String> models = new ArrayList<>(routeModelIds);
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createNativeQuery(
                "select distinct r.RTE_ID_C "
                        + "from T_ROUTE r "
                        + "join T_DOCUMENT d on d.DOC_ID_C = r.RTE_IDDOCUMENT_C and d.DOC_DELETEDATE_D is null "
                        + "join T_ROUTE_STEP rs on rs.RTP_IDROUTE_C = r.RTE_ID_C and rs.RTP_ENDDATE_D is null and rs.RTP_DELETEDATE_D is null "
                        + "where r.RTE_DELETEDATE_D is null "
                        + "and r.RTE_IDROUTEMODEL_C in (:routeModelIds) "
                        + "and " + ACTIVE_STEP_BATCH_PREDICATE + " "
                        + "and rs.RTP_IDTARGET_C in (:targetIdList)");
        q.setParameter("routeModelIds", models);
        q.setParameter("targetIdList", targets);
        List<Object> rows = q.getResultList();
        Set<String> ids = new LinkedHashSet<>(rows.size());
        for (Object row : rows) {
            if (row != null) {
                ids.add(row.toString());
            }
        }
        return ids;
    }

    /**
     * Returns step-level pending workflow rows (preserving parallel batch {@code step_id} and {@code step_target_id})
     * matching {@code targetIdList} and optional {@code routeModelIds} filter (PostgreSQL-safe ANSI SQL).
     */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> findPendingStepRows(Collection<String> targetIdList,
                                                         Collection<String> routeModelIds,
                                                         Date dateFrom, Date dateTo,
                                                         String keyword, String category) {
        if (targetIdList == null || targetIdList.isEmpty()) {
            return Collections.emptyList();
        }
        if (routeModelIds != null && routeModelIds.isEmpty()) {
            return Collections.emptyList();
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Map<String, Object> params = new HashMap<>();
        List<String> where = new ArrayList<>();

        String sql = "select r.RTE_ID_C, d.DOC_ID_C, d.DOC_TITLE_C, r.RTE_NAME_C, r.RTE_VERSION_N, "
                + "rs.RTP_ID_C, rs.RTP_IDTARGET_C, rs.RTP_NAME_C, rs.RTP_TYPE_C, r.RTE_IDROUTEMODEL_C, "
                + "r.RTE_CREATEDATE_D, uc.USE_USERNAME_C, uc.USE_NAME_C, rm.RTM_CATEGORY_C, "
                + "r.RTE_FORMFIELDS_C, r.RTE_FORMDATA_C, "
                + "coalesce(nullif(ut.USE_NAME_C, ''), ut.USE_USERNAME_C, gt.GRP_NAME_C, ''), "
                + "case when exists (select 1 from T_ROUTE_STEP rsu2 where rsu2.RTP_IDROUTE_C = r.RTE_ID_C "
                + "and rsu2.RTP_ENDDATE_D is null and rsu2.RTP_DELETEDATE_D is null and rsu2.RTP_IDTARGET_C = 'UNASSIGNED') then 1 else 0 end "
                + "from T_ROUTE r "
                + "join T_DOCUMENT d on d.DOC_ID_C = r.RTE_IDDOCUMENT_C and d.DOC_DELETEDATE_D is null "
                + "left join T_ROUTE_MODEL rm on rm.RTM_ID_C = r.RTE_IDROUTEMODEL_C "
                + "join T_ROUTE_STEP rs on rs.RTP_IDROUTE_C = r.RTE_ID_C and rs.RTP_ENDDATE_D is null and rs.RTP_DELETEDATE_D is null "
                + "left join T_USER ut on ut.USE_ID_C = rs.RTP_IDTARGET_C "
                + "left join T_GROUP gt on gt.GRP_ID_C = rs.RTP_IDTARGET_C "
                + "left join T_AUDIT_LOG al on al.LOG_IDENTITY_C = r.RTE_ID_C and al.LOG_CLASSENTITY_C = 'Route' and al.LOG_TYPE_C = 'CREATE' "
                + "left join T_USER uc on uc.USE_ID_C = coalesce(r.RTE_IDCREATOR_C, al.LOG_IDUSER_C) ";

        where.add("r.RTE_DELETEDATE_D is null");
        where.add(ACTIVE_STEP_BATCH_PREDICATE);
        where.add("rs.RTP_IDTARGET_C in (:targetIdList)");
        params.put("targetIdList", new ArrayList<>(targetIdList));

        if (routeModelIds != null) {
            where.add("r.RTE_IDROUTEMODEL_C in (:routeModelIds)");
            params.put("routeModelIds", new ArrayList<>(routeModelIds));
        }
        if (dateFrom != null) {
            where.add("r.RTE_CREATEDATE_D >= :dateFrom");
            params.put("dateFrom", dateFrom);
        }
        if (dateTo != null) {
            where.add("r.RTE_CREATEDATE_D <= :dateTo");
            params.put("dateTo", dateTo);
        }
        if (!Strings.isNullOrEmpty(keyword)) {
            where.add("(lower(d.DOC_TITLE_C) like :kw or lower(r.RTE_NAME_C) like :kw or lower(coalesce(rm.RTM_CATEGORY_C, '')) like :kw)");
            params.put("kw", "%" + keyword.trim().toLowerCase(Locale.ROOT) + "%");
        }
        String catTrimmed = category == null ? "" : category.trim();
        if (!catTrimmed.isEmpty()) {
            if ("__uncategorized__".equals(catTrimmed)) {
                where.add("(rm.RTM_CATEGORY_C is null or rm.RTM_CATEGORY_C = '')");
            } else {
                where.add("rm.RTM_CATEGORY_C = :category");
                params.put("category", catTrimmed);
            }
        }

        sql += " where " + Joiner.on(" and ").join(where) + " order by r.RTE_CREATEDATE_D desc, rs.RTP_ORDER_N asc";
        Query q = em.createNativeQuery(sql);
        for (Map.Entry<String, Object> e : params.entrySet()) {
            q.setParameter(e.getKey(), e.getValue());
        }
        List<Object[]> rows = q.getResultList();
        List<Map<String, Object>> items = new ArrayList<>(rows.size());
        Set<String> seenStepKeys = new HashSet<>();
        for (Object[] o : rows) {
            int i = 0;
            String routeId = (String) o[i++];
            String docId = (String) o[i++];
            String docTitle = (String) o[i++];
            String routeName = (String) o[i++];
            Number ver = (Number) o[i++];
            String stepId = (String) o[i++];
            String stepTargetId = (String) o[i++];
            String stepName = (String) o[i++];
            String stepType = (String) o[i++];
            String routeModelId = (String) o[i++];
            long createTs = QueryUtil.toEpochMillisOrZero(o[i++]);
            String creatorUsername = (String) o[i++];
            String creatorName = (String) o[i++];
            String routeCategory = (String) o[i++];
            String formFields = com.sismics.docs.core.util.WorkflowFormUtil.clobToString(o[i++]);
            String formData = com.sismics.docs.core.util.WorkflowFormUtil.clobToString(o[i++]);
            String currentStepTarget = (String) o[i++];
            Number hasUnassignedNum = (Number) o[i];

            if (!seenStepKeys.add(routeId + ":" + stepId)) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("route_id", routeId);
            item.put("document_id", docId);
            item.put("document_title", Strings.nullToEmpty(docTitle));
            item.put("route_name", Strings.nullToEmpty(routeName));
            item.put("route_category", Strings.nullToEmpty(routeCategory));
            item.put("route_model_id", Strings.nullToEmpty(routeModelId));
            item.put("route_version", ver == null ? 1 : ver.intValue());
            item.put("step_id", Strings.nullToEmpty(stepId));
            item.put("step_target_id", Strings.nullToEmpty(stepTargetId));
            item.put("step_name", Strings.nullToEmpty(stepName));
            item.put("step_type", Strings.nullToEmpty(stepType));
            item.put("status", "PENDING");
            item.put("comment", "");
            item.put("action_date", createTs);
            item.put("create_date", createTs);
            item.put("creator_username", Strings.nullToEmpty(creatorUsername));
            item.put("creator_name", Strings.nullToEmpty(creatorName));
            item.put("form_fields", formFields);
            item.put("form_data", formData);
            item.put("current_step_target", Strings.nullToEmpty(currentStepTarget));
            item.put("current_step_unassigned", false);
            item.put("has_unassigned_step", hasUnassignedNum != null && hasUnassignedNum.intValue() == 1);
            items.add(item);
        }
        return items;
    }

    /**
     * Counts distinct active routes that have at least one unfinished UNASSIGNED step.
     */
    public long countUnassignedRoutes() {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createNativeQuery(
                "select count(distinct r.RTE_ID_C) "
                        + "from T_ROUTE r "
                        + "join T_DOCUMENT d on d.DOC_ID_C = r.RTE_IDDOCUMENT_C and d.DOC_DELETEDATE_D is null "
                        + "join T_ROUTE_STEP rs on rs.RTP_IDROUTE_C = r.RTE_ID_C and rs.RTP_ENDDATE_D is null and rs.RTP_DELETEDATE_D is null "
                        + "where r.RTE_DELETEDATE_D is null and rs.RTP_IDTARGET_C = 'UNASSIGNED'");
        Number count = (Number) q.getSingleResult();
        return count == null ? 0L : count.longValue();
    }

    /**
     * Queries workflow center items for the given scope ({@code pending}, {@code initiated}, {@code reviewed}, {@code all}).
     *
     * @return Map containing {@code total} (int) and {@code items} (List of Map)
     */
    public Map<String, Object> findWorkflowItems(String scope, String userId, List<String> targetIdList,
                                                 Date dateFrom, Date dateTo, String keyword, String category,
                                                 int offset, int limit) {
        return findWorkflowItems(scope, userId, targetIdList, dateFrom, dateTo, keyword, category, false, offset, limit);
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> findWorkflowItems(String scope, String userId, List<String> targetIdList,
                                                 Date dateFrom, Date dateTo, String keyword, String category,
                                                 boolean unassignedOnly, int offset, int limit) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Map<String, Object> params = new HashMap<>();
        List<String> where = new ArrayList<>();
        String sql;

        boolean hasKeyword = !Strings.isNullOrEmpty(keyword);
        String kwLower = hasKeyword ? ("%" + keyword.trim().toLowerCase(Locale.ROOT) + "%") : null;
        String catTrimmed = category == null ? "" : category.trim();
        boolean hasCategory = !catTrimmed.isEmpty();

        if ("reviewed".equals(scope)) {
            sql = "select r.RTE_ID_C, d.DOC_ID_C, d.DOC_TITLE_C, r.RTE_NAME_C, r.RTE_VERSION_N, "
                    + "coalesce("
                    + "  (select rs1.RTP_NAME_C from T_ROUTE_STEP rs1 where rs1.RTP_IDROUTE_C = r.RTE_ID_C and rs1.RTP_ENDDATE_D is null and rs1.RTP_DELETEDATE_D is null "
                    + "   and rs1.RTP_ORDER_N = (select min(rs2.RTP_ORDER_N) from T_ROUTE_STEP rs2 where rs2.RTP_IDROUTE_C = r.RTE_ID_C and rs2.RTP_ENDDATE_D is null and rs2.RTP_DELETEDATE_D is null)), "
                    + "  ''"
                    + "), '', "
                    + "case "
                    + "  when exists (select 1 from T_ROUTE_STEP rs5 where rs5.RTP_IDROUTE_C = r.RTE_ID_C and rs5.RTP_ENDDATE_D is null and rs5.RTP_DELETEDATE_D is null) then 'PENDING' "
                    + "  when exists (select 1 from T_ROUTE_STEP rs6 where rs6.RTP_IDROUTE_C = r.RTE_ID_C and rs6.RTP_DELETEDATE_D is null and rs6.RTP_TRANSITION_C = 'REJECTED' and rs6.RTP_ORDER_N = (select max(rs6b.RTP_ORDER_N) from T_ROUTE_STEP rs6b where rs6b.RTP_IDROUTE_C = r.RTE_ID_C and rs6b.RTP_DELETEDATE_D is null and rs6b.RTP_TRANSITION_C <> 'CANCELLED')) then 'REJECTED' "
                    + "  when exists (select 1 from T_ROUTE_STEP rs7 where rs7.RTP_IDROUTE_C = r.RTE_ID_C and rs7.RTP_TRANSITION_C = 'CANCELLED' and rs7.RTP_DELETEDATE_D is null) then 'CANCELLED' "
                    + "  else 'COMPLETED' end, "
                    + "'', "
                    + "(select max(rsm.RTP_ENDDATE_D) from T_ROUTE_STEP rsm where rsm.RTP_IDROUTE_C = r.RTE_ID_C and rsm.RTP_IDVALIDATORUSER_C = :userId and rsm.RTP_ENDDATE_D is not null and rsm.RTP_DELETEDATE_D is null), "
                    + "r.RTE_CREATEDATE_D, uc.USE_USERNAME_C, uc.USE_NAME_C, rm.RTM_CATEGORY_C, r.RTE_FORMFIELDS_C, r.RTE_FORMDATA_C, "
                    + "coalesce("
                    + "  (select coalesce(nullif(ut.USE_NAME_C, ''), ut.USE_USERNAME_C, gt.GRP_NAME_C) from T_ROUTE_STEP rst "
                    + "   left join T_USER ut on ut.USE_ID_C = rst.RTP_IDTARGET_C "
                    + "   left join T_GROUP gt on gt.GRP_ID_C = rst.RTP_IDTARGET_C "
                    + "   where rst.RTP_IDROUTE_C = r.RTE_ID_C and rst.RTP_ENDDATE_D is null and rst.RTP_DELETEDATE_D is null "
                    + "   and rst.RTP_ORDER_N = (select min(rs2.RTP_ORDER_N) from T_ROUTE_STEP rs2 where rs2.RTP_IDROUTE_C = r.RTE_ID_C and rs2.RTP_ENDDATE_D is null and rs2.RTP_DELETEDATE_D is null)), "
                    + "  ''"
                    + "), "
                    + "case when exists (select 1 from T_ROUTE_STEP rsu where rsu.RTP_IDROUTE_C = r.RTE_ID_C and rsu.RTP_ENDDATE_D is null and rsu.RTP_DELETEDATE_D is null and rsu.RTP_IDTARGET_C = 'UNASSIGNED' "
                    + "  and rsu.RTP_ORDER_N = (select min(rs2.RTP_ORDER_N) from T_ROUTE_STEP rs2 where rs2.RTP_IDROUTE_C = r.RTE_ID_C and rs2.RTP_ENDDATE_D is null and rs2.RTP_DELETEDATE_D is null)) then 1 else 0 end, "
                    + "case when exists (select 1 from T_ROUTE_STEP rsu2 where rsu2.RTP_IDROUTE_C = r.RTE_ID_C and rsu2.RTP_ENDDATE_D is null and rsu2.RTP_DELETEDATE_D is null and rsu2.RTP_IDTARGET_C = 'UNASSIGNED') then 1 else 0 end "
                    + "from T_ROUTE r "
                    + "join T_DOCUMENT d on d.DOC_ID_C = r.RTE_IDDOCUMENT_C and d.DOC_DELETEDATE_D is null "
                    + "left join T_ROUTE_MODEL rm on rm.RTM_ID_C = r.RTE_IDROUTEMODEL_C "
                    + "left join T_AUDIT_LOG al on al.LOG_IDENTITY_C = r.RTE_ID_C and al.LOG_CLASSENTITY_C = 'Route' and al.LOG_TYPE_C = 'CREATE' "
                    + "left join T_USER uc on uc.USE_ID_C = al.LOG_IDUSER_C ";
            where.add("r.RTE_DELETEDATE_D is null");
            StringBuilder existsCond = new StringBuilder(
                    "exists (select 1 from T_ROUTE_STEP rsv where rsv.RTP_IDROUTE_C = r.RTE_ID_C "
                            + "and rsv.RTP_DELETEDATE_D is null and rsv.RTP_ENDDATE_D is not null "
                            + "and rsv.RTP_IDVALIDATORUSER_C = :userId");
            params.put("userId", userId);
            if (dateFrom != null) {
                existsCond.append(" and rsv.RTP_ENDDATE_D >= :dateFrom");
                params.put("dateFrom", dateFrom);
            }
            if (dateTo != null) {
                existsCond.append(" and rsv.RTP_ENDDATE_D <= :dateTo");
                params.put("dateTo", dateTo);
            }
            existsCond.append(")");
            where.add(existsCond.toString());
            if (hasKeyword) {
                where.add("(lower(d.DOC_TITLE_C) like :kw or lower(r.RTE_NAME_C) like :kw or lower(coalesce(rm.RTM_CATEGORY_C, '')) like :kw)");
                params.put("kw", kwLower);
            }
            if (hasCategory) {
                if ("__uncategorized__".equals(catTrimmed)) {
                    where.add("(rm.RTM_CATEGORY_C is null or rm.RTM_CATEGORY_C = '')");
                } else {
                    where.add("rm.RTM_CATEGORY_C = :category");
                    params.put("category", catTrimmed);
                }
            }
            sql += " where " + Joiner.on(" and ").join(where) + " order by 10 desc";
        } else if ("pending".equals(scope)) {
            if (targetIdList == null || targetIdList.isEmpty()) {
                Map<String, Object> empty = new HashMap<>();
                empty.put("total", 0);
                empty.put("items", Collections.emptyList());
                return empty;
            }
            sql = "select r.RTE_ID_C, d.DOC_ID_C, d.DOC_TITLE_C, r.RTE_NAME_C, r.RTE_VERSION_N, "
                    + "rs.RTP_NAME_C, rs.RTP_TYPE_C, 'PENDING', '', "
                    + "r.RTE_CREATEDATE_D, r.RTE_CREATEDATE_D, uc.USE_USERNAME_C, uc.USE_NAME_C, rm.RTM_CATEGORY_C, r.RTE_FORMFIELDS_C, r.RTE_FORMDATA_C, "
                    + "coalesce(nullif(ut.USE_NAME_C, ''), ut.USE_USERNAME_C, gt.GRP_NAME_C, ''), "
                    + "0, "
                    + "case when exists (select 1 from T_ROUTE_STEP rsu2 where rsu2.RTP_IDROUTE_C = r.RTE_ID_C and rsu2.RTP_ENDDATE_D is null and rsu2.RTP_DELETEDATE_D is null and rsu2.RTP_IDTARGET_C = 'UNASSIGNED') then 1 else 0 end "
                    + "from T_ROUTE r "
                    + "join T_DOCUMENT d on d.DOC_ID_C = r.RTE_IDDOCUMENT_C and d.DOC_DELETEDATE_D is null "
                    + "left join T_ROUTE_MODEL rm on rm.RTM_ID_C = r.RTE_IDROUTEMODEL_C "
                    + "join T_ROUTE_STEP rs on rs.RTP_IDROUTE_C = r.RTE_ID_C and rs.RTP_ENDDATE_D is null and rs.RTP_DELETEDATE_D is null "
                    + "left join T_USER ut on ut.USE_ID_C = rs.RTP_IDTARGET_C "
                    + "left join T_GROUP gt on gt.GRP_ID_C = rs.RTP_IDTARGET_C "
                    + "left join T_AUDIT_LOG al on al.LOG_IDENTITY_C = r.RTE_ID_C and al.LOG_CLASSENTITY_C = 'Route' and al.LOG_TYPE_C = 'CREATE' "
                    + "left join T_USER uc on uc.USE_ID_C = al.LOG_IDUSER_C ";
            where.add("r.RTE_DELETEDATE_D is null");
            where.add(ACTIVE_STEP_BATCH_PREDICATE);
            where.add("rs.RTP_IDTARGET_C in (:targetIdList)");
            params.put("targetIdList", targetIdList);
            if (dateFrom != null) {
                where.add("r.RTE_CREATEDATE_D >= :dateFrom");
                params.put("dateFrom", dateFrom);
            }
            if (dateTo != null) {
                where.add("r.RTE_CREATEDATE_D <= :dateTo");
                params.put("dateTo", dateTo);
            }
            if (hasKeyword) {
                where.add("(lower(d.DOC_TITLE_C) like :kw or lower(r.RTE_NAME_C) like :kw or lower(coalesce(rm.RTM_CATEGORY_C, '')) like :kw)");
                params.put("kw", kwLower);
            }
            if (hasCategory) {
                if ("__uncategorized__".equals(catTrimmed)) {
                    where.add("(rm.RTM_CATEGORY_C is null or rm.RTM_CATEGORY_C = '')");
                } else {
                    where.add("rm.RTM_CATEGORY_C = :category");
                    params.put("category", catTrimmed);
                }
            }
            sql += " where " + Joiner.on(" and ").join(where) + " order by r.RTE_CREATEDATE_D desc";
        } else {
            // "initiated" or "all" (admin)
            sql = "select r.RTE_ID_C, d.DOC_ID_C, d.DOC_TITLE_C, r.RTE_NAME_C, r.RTE_VERSION_N, "
                    + "coalesce("
                    + "  (select rs1.RTP_NAME_C from T_ROUTE_STEP rs1 where rs1.RTP_IDROUTE_C = r.RTE_ID_C and rs1.RTP_ENDDATE_D is null and rs1.RTP_DELETEDATE_D is null "
                    + "   and rs1.RTP_ORDER_N = (select min(rs2.RTP_ORDER_N) from T_ROUTE_STEP rs2 where rs2.RTP_IDROUTE_C = r.RTE_ID_C and rs2.RTP_ENDDATE_D is null and rs2.RTP_DELETEDATE_D is null)), "
                    + "  (select rs3.RTP_NAME_C from T_ROUTE_STEP rs3 where rs3.RTP_IDROUTE_C = r.RTE_ID_C and rs3.RTP_DELETEDATE_D is null "
                    + "   and rs3.RTP_ORDER_N = (select max(rs4.RTP_ORDER_N) from T_ROUTE_STEP rs4 where rs4.RTP_IDROUTE_C = r.RTE_ID_C and rs4.RTP_DELETEDATE_D is null))"
                    + "), "
                    + "'', "
                    + "case "
                    + "  when exists (select 1 from T_ROUTE_STEP rs5 where rs5.RTP_IDROUTE_C = r.RTE_ID_C and rs5.RTP_ENDDATE_D is null and rs5.RTP_DELETEDATE_D is null) then 'PENDING' "
                    + "  when exists (select 1 from T_ROUTE_STEP rs6 where rs6.RTP_IDROUTE_C = r.RTE_ID_C and rs6.RTP_DELETEDATE_D is null and rs6.RTP_TRANSITION_C = 'REJECTED' and rs6.RTP_ORDER_N = (select max(rs6b.RTP_ORDER_N) from T_ROUTE_STEP rs6b where rs6b.RTP_IDROUTE_C = r.RTE_ID_C and rs6b.RTP_DELETEDATE_D is null and rs6b.RTP_TRANSITION_C <> 'CANCELLED')) then 'REJECTED' "
                    + "  when exists (select 1 from T_ROUTE_STEP rs7 where rs7.RTP_IDROUTE_C = r.RTE_ID_C and rs7.RTP_TRANSITION_C = 'CANCELLED' and rs7.RTP_DELETEDATE_D is null) then 'CANCELLED' "
                    + "  else 'COMPLETED' end, "
                    + "'', "
                    + "r.RTE_CREATEDATE_D, r.RTE_CREATEDATE_D, uc.USE_USERNAME_C, uc.USE_NAME_C, rm.RTM_CATEGORY_C, r.RTE_FORMFIELDS_C, r.RTE_FORMDATA_C, "
                    + "coalesce("
                    + "  (select coalesce(nullif(ut.USE_NAME_C, ''), ut.USE_USERNAME_C, gt.GRP_NAME_C) from T_ROUTE_STEP rst "
                    + "   left join T_USER ut on ut.USE_ID_C = rst.RTP_IDTARGET_C "
                    + "   left join T_GROUP gt on gt.GRP_ID_C = rst.RTP_IDTARGET_C "
                    + "   where rst.RTP_IDROUTE_C = r.RTE_ID_C and rst.RTP_ENDDATE_D is null and rst.RTP_DELETEDATE_D is null "
                    + "   and rst.RTP_ORDER_N = (select min(rs2.RTP_ORDER_N) from T_ROUTE_STEP rs2 where rs2.RTP_IDROUTE_C = r.RTE_ID_C and rs2.RTP_ENDDATE_D is null and rs2.RTP_DELETEDATE_D is null)), "
                    + "  ''"
                    + "), "
                    + "case when exists (select 1 from T_ROUTE_STEP rsu where rsu.RTP_IDROUTE_C = r.RTE_ID_C and rsu.RTP_ENDDATE_D is null and rsu.RTP_DELETEDATE_D is null and rsu.RTP_IDTARGET_C = 'UNASSIGNED' "
                    + "  and rsu.RTP_ORDER_N = (select min(rs2.RTP_ORDER_N) from T_ROUTE_STEP rs2 where rs2.RTP_IDROUTE_C = r.RTE_ID_C and rs2.RTP_ENDDATE_D is null and rs2.RTP_DELETEDATE_D is null)) then 1 else 0 end, "
                    + "case when exists (select 1 from T_ROUTE_STEP rsu2 where rsu2.RTP_IDROUTE_C = r.RTE_ID_C and rsu2.RTP_ENDDATE_D is null and rsu2.RTP_DELETEDATE_D is null and rsu2.RTP_IDTARGET_C = 'UNASSIGNED') then 1 else 0 end "
                    + "from T_ROUTE r "
                    + "join T_DOCUMENT d on d.DOC_ID_C = r.RTE_IDDOCUMENT_C and d.DOC_DELETEDATE_D is null "
                    + "left join T_ROUTE_MODEL rm on rm.RTM_ID_C = r.RTE_IDROUTEMODEL_C "
                    + "left join T_AUDIT_LOG al on al.LOG_IDENTITY_C = r.RTE_ID_C and al.LOG_CLASSENTITY_C = 'Route' and al.LOG_TYPE_C = 'CREATE' "
                    + "left join T_USER uc on uc.USE_ID_C = al.LOG_IDUSER_C ";
            where.add("r.RTE_DELETEDATE_D is null");
            if ("initiated".equals(scope)) {
                where.add("(al.LOG_IDUSER_C = :userId or d.DOC_IDUSER_C = :userId)");
                params.put("userId", userId);
            }
            if (unassignedOnly) {
                where.add("exists (select 1 from T_ROUTE_STEP rsu where rsu.RTP_IDROUTE_C = r.RTE_ID_C and rsu.RTP_ENDDATE_D is null and rsu.RTP_DELETEDATE_D is null and rsu.RTP_IDTARGET_C = 'UNASSIGNED')");
            }
            if (dateFrom != null) {
                where.add("r.RTE_CREATEDATE_D >= :dateFrom");
                params.put("dateFrom", dateFrom);
            }
            if (dateTo != null) {
                where.add("r.RTE_CREATEDATE_D <= :dateTo");
                params.put("dateTo", dateTo);
            }
            if (hasKeyword) {
                where.add("(lower(d.DOC_TITLE_C) like :kw or lower(r.RTE_NAME_C) like :kw or lower(coalesce(rm.RTM_CATEGORY_C, '')) like :kw)");
                params.put("kw", kwLower);
            }
            if (hasCategory) {
                if ("__uncategorized__".equals(catTrimmed)) {
                    where.add("(rm.RTM_CATEGORY_C is null or rm.RTM_CATEGORY_C = '')");
                } else {
                    where.add("rm.RTM_CATEGORY_C = :category");
                    params.put("category", catTrimmed);
                }
            }
            sql += " where " + Joiner.on(" and ").join(where) + " order by r.RTE_CREATEDATE_D desc";
        }

        Query q = em.createNativeQuery(sql);
        for (Map.Entry<String, Object> e : params.entrySet()) {
            q.setParameter(e.getKey(), e.getValue());
        }
        List<Object[]> rows = q.getResultList();

        // Deduplicate by (routeId + stepName + actionDate) in case of duplicate audit rows
        List<Map<String, Object>> allItems = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        for (Object[] o : rows) {
            int i = 0;
            String routeId = (String) o[i++];
            String docId = (String) o[i++];
            String docTitle = (String) o[i++];
            String routeName = (String) o[i++];
            Number ver = (Number) o[i++];
            String stepName = (String) o[i++];
            String stepType = (String) o[i++];
            String status = (String) o[i++];
            String comment = (String) o[i++];
            long actionTs = QueryUtil.toEpochMillisOrZero(o[i++]);
            long createTs = QueryUtil.toEpochMillisOrZero(o[i++]);
            String creatorUsername = (String) o[i++];
            String creatorName = (String) o[i++];
            String routeCategory = (String) o[i++];
            String formFields = com.sismics.docs.core.util.WorkflowFormUtil.clobToString(o[i++]);
            String formData = com.sismics.docs.core.util.WorkflowFormUtil.clobToString(o[i++]);
            String currentStepTarget = (String) o[i++];
            Number curUnassignedNum = (Number) o[i++];
            Number hasUnassignedNum = (Number) o[i];

            String dedupKey = routeId;
            if (!seenKeys.add(dedupKey)) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("route_id", routeId);
            item.put("document_id", docId);
            item.put("document_title", Strings.nullToEmpty(docTitle));
            item.put("route_name", Strings.nullToEmpty(routeName));
            item.put("route_category", Strings.nullToEmpty(routeCategory));
            item.put("route_version", ver == null ? 1 : ver.intValue());
            item.put("step_name", Strings.nullToEmpty(stepName));
            item.put("step_type", Strings.nullToEmpty(stepType));
            item.put("status", Strings.nullToEmpty(status));
            item.put("comment", Strings.nullToEmpty(comment));
            item.put("action_date", actionTs);
            item.put("create_date", createTs);
            item.put("creator_username", Strings.nullToEmpty(creatorUsername));
            item.put("creator_name", Strings.nullToEmpty(creatorName));
            item.put("form_fields", formFields);
            item.put("form_data", formData);
            item.put("current_step_target", Strings.nullToEmpty(currentStepTarget));
            item.put("current_step_unassigned", curUnassignedNum != null && curUnassignedNum.intValue() == 1);
            item.put("has_unassigned_step", hasUnassignedNum != null && hasUnassignedNum.intValue() == 1);
            allItems.add(item);
        }

        int total = allItems.size();
        int fromIdx = Math.max(0, Math.min(offset, total));
        int toIdx = Math.max(fromIdx, Math.min(fromIdx + Math.max(1, limit), total));

        Map<String, Object> result = new HashMap<>();
        result.put("total", total);
        result.put("items", allItems.subList(fromIdx, toIdx));
        return result;
    }

    /**
     * Fetches route header metadata + document title + creator info by route ID (excluding soft-deleted routes/docs).
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> findRouteHeaderById(String routeId) {
        return findRouteHeaderByColumn("r.RTE_ID_C = :val", routeId);
    }

    /**
     * Fetches route header metadata by its active public PDF share token.
     */
    public Map<String, Object> findRouteHeaderByShareToken(String shareToken) {
        if (Strings.isNullOrEmpty(shareToken)) {
            return null;
        }
        return findRouteHeaderByColumn("r.RTE_SHARETOKEN_C = :val", shareToken);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> findRouteHeaderByColumn(String whereClause, String value) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        List<Object[]> rows = em.createNativeQuery(
                "select r.RTE_ID_C, r.RTE_IDDOCUMENT_C, d.DOC_TITLE_C, r.RTE_NAME_C, r.RTE_VERSION_N, r.RTE_CREATEDATE_D, "
                        + "coalesce(r.RTE_IDCREATOR_C, al.LOG_IDUSER_C), uc.USE_USERNAME_C, uc.USE_NAME_C, r.RTE_DESCRIPTION_C, "
                        + "r.RTE_IDROUTEMODEL_C, r.RTE_FORMFIELDS_C, r.RTE_FORMDATA_C, "
                        + "r.RTE_HEADER_C, r.RTE_FOOTER_C, r.RTE_SHARETOKEN_C, r.RTE_DEPTNAME_C, "
                        + "r.RTE_CANCELREASON_C, r.RTE_CANCELUSER_C, ucan.USE_USERNAME_C, r.RTE_IDDEPTGROUP_C, "
                        + "r.RTE_EXTERNALREF_C, r.RTE_TRIGGERSOURCE_C, "
                        + "r.RTE_DOCXTEMPLATEID_C, r.RTE_DOCXTEMPLATENAME_C, r.RTE_DOCXAPPENDHISTORY_B, "
                        + "r.RTE_SHAREPDFMODE_C, r.RTE_SHAREAPPENDHISTORY_B "
                        + "from T_ROUTE r "
                        + "join T_DOCUMENT d on d.DOC_ID_C = r.RTE_IDDOCUMENT_C and d.DOC_DELETEDATE_D is null "
                        + "left join T_AUDIT_LOG al on al.LOG_IDENTITY_C = r.RTE_ID_C and al.LOG_CLASSENTITY_C = 'Route' and al.LOG_TYPE_C = 'CREATE' "
                        + "left join T_USER uc on uc.USE_ID_C = coalesce(r.RTE_IDCREATOR_C, al.LOG_IDUSER_C) "
                        + "left join T_USER ucan on ucan.USE_ID_C = r.RTE_CANCELUSER_C "
                        + "where " + whereClause + " and r.RTE_DELETEDATE_D is null")
                .setParameter("val", value)
                .getResultList();
        if (rows.isEmpty()) {
            return null;
        }
        Object[] o = rows.get(0);
        int i = 0;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("route_id", (String) o[i++]);
        m.put("document_id", (String) o[i++]);
        m.put("document_title", Strings.nullToEmpty((String) o[i++]));
        m.put("route_name", Strings.nullToEmpty((String) o[i++]));
        Number ver = (Number) o[i++];
        m.put("route_version", ver == null ? 1 : ver.intValue());
        m.put("create_date", QueryUtil.toEpochMillisOrZero(o[i++]));
        m.put("creator_user_id", Strings.nullToEmpty((String) o[i++]));
        m.put("creator_username", Strings.nullToEmpty((String) o[i++]));
        m.put("creator_name", Strings.nullToEmpty((String) o[i++]));
        m.put("description", Strings.nullToEmpty((String) o[i++]));
        m.put("route_model_id", Strings.nullToEmpty((String) o[i++]));
        m.put("form_fields", com.sismics.docs.core.util.WorkflowFormUtil.clobToString(o[i++]));
        m.put("form_data", com.sismics.docs.core.util.WorkflowFormUtil.clobToString(o[i++]));
        m.put("header", Strings.nullToEmpty((String) o[i++]));
        m.put("footer", Strings.nullToEmpty((String) o[i++]));
        m.put("share_token", Strings.nullToEmpty((String) o[i++]));
        m.put("department_name", Strings.nullToEmpty((String) o[i++]));
        m.put("cancel_reason", Strings.nullToEmpty((String) o[i++]));
        m.put("cancel_user_id", Strings.nullToEmpty((String) o[i++]));
        m.put("cancel_username", Strings.nullToEmpty((String) o[i++]));
        m.put("department_group_id", Strings.nullToEmpty((String) o[i++]));
        m.put("external_ref", Strings.nullToEmpty((String) o[i++]));
        String triggerSource = (String) o[i++];
        m.put("trigger_source", Strings.isNullOrEmpty(triggerSource) ? "WEB" : triggerSource);
        m.put("docx_template_id", Strings.nullToEmpty((String) o[i++]));
        m.put("docx_template_name", Strings.nullToEmpty((String) o[i++]));
        Object ah = o[i++];
        m.put("docx_append_history", ah == null || Boolean.TRUE.equals(ah));
        String spm = (String) o[i++];
        m.put("share_pdf_mode", Strings.isNullOrEmpty(spm) ? "STANDARD" : spm);
        Object sah = o[i];
        m.put("share_append_history", sah == null || Boolean.TRUE.equals(sah));
        return m;
    }

    /**
     * Updates or clears the public PDF share token and share PDF mode for a workflow round.
     */
    public void updateShareToken(String routeId, String shareToken, String sharePdfMode, Boolean shareAppendHistory) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        String mode = "TEMPLATE".equalsIgnoreCase(sharePdfMode) ? "TEMPLATE" : "STANDARD";
        boolean appendHist = shareAppendHistory == null || shareAppendHistory;
        em.createNativeQuery(
                "update T_ROUTE set RTE_SHARETOKEN_C = :token, RTE_SHAREPDFMODE_C = :mode, RTE_SHAREAPPENDHISTORY_B = :appendHist "
                        + "where RTE_ID_C = :id and RTE_DELETEDATE_D is null")
                .setParameter("token", Strings.emptyToNull(shareToken))
                .setParameter("mode", mode)
                .setParameter("appendHist", appendHist)
                .setParameter("id", routeId)
                .executeUpdate();
    }

    /**
     * Updates or clears the public PDF share token for a workflow round.
     */
    public void updateShareToken(String routeId, String shareToken) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        em.createNativeQuery("update T_ROUTE set RTE_SHARETOKEN_C = :token where RTE_ID_C = :id and RTE_DELETEDATE_D is null")
                .setParameter("token", Strings.emptyToNull(shareToken))
                .setParameter("id", routeId)
                .executeUpdate();
    }

    /**
     * Lists workflow rounds that currently have an active public PDF share token.
     *
     * @param allScope True to return all shared workflows system-wide (admin / workflow manager); false for caller's own / writable documents
     * @param userId Current user ID
     * @param targetIdList Current user's ACL target IDs (user ID + group IDs)
     * @return List of shared workflow metadata maps ordered by create_date descending
     */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> findSharedRoutes(boolean allScope, String userId, List<String> targetIdList) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        StringBuilder sb = new StringBuilder(
                "select distinct r.RTE_ID_C, r.RTE_IDDOCUMENT_C, d.DOC_TITLE_C, r.RTE_NAME_C, r.RTE_VERSION_N, r.RTE_CREATEDATE_D, "
                        + "uc.USE_USERNAME_C, uc.USE_NAME_C, r.RTE_SHARETOKEN_C, r.RTE_DEPTNAME_C "
                        + "from T_ROUTE r "
                        + "join T_DOCUMENT d on d.DOC_ID_C = r.RTE_IDDOCUMENT_C and d.DOC_DELETEDATE_D is null "
                        + "left join T_AUDIT_LOG al on al.LOG_IDENTITY_C = r.RTE_ID_C and al.LOG_CLASSENTITY_C = 'Route' and al.LOG_TYPE_C = 'CREATE' "
                        + "left join T_USER uc on uc.USE_ID_C = coalesce(r.RTE_IDCREATOR_C, al.LOG_IDUSER_C) "
                        + "where r.RTE_DELETEDATE_D is null and r.RTE_SHARETOKEN_C is not null and r.RTE_SHARETOKEN_C <> '' ");
        boolean hasTargets = targetIdList != null && !targetIdList.isEmpty();
        if (!allScope) {
            if (hasTargets) {
                sb.append("and (coalesce(r.RTE_IDCREATOR_C, al.LOG_IDUSER_C) = :userId "
                        + "or exists (select 1 from T_ACL ac where ac.ACL_SOURCEID_C = d.DOC_ID_C "
                        + "and ac.ACL_PERM_C = 'WRITE' and ac.ACL_DELETEDATE_D is null and ac.ACL_TARGETID_C in (:targetIdList))) ");
            } else {
                sb.append("and coalesce(r.RTE_IDCREATOR_C, al.LOG_IDUSER_C) = :userId ");
            }
        }
        sb.append("order by r.RTE_CREATEDATE_D desc");

        Query q = em.createNativeQuery(sb.toString());
        if (!allScope) {
            q.setParameter("userId", userId);
            if (hasTargets) {
                q.setParameter("targetIdList", targetIdList);
            }
        }
        List<Object[]> rows = q.getResultList();
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object[] o : rows) {
            int i = 0;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("route_id", (String) o[i++]);
            m.put("document_id", (String) o[i++]);
            m.put("document_title", Strings.nullToEmpty((String) o[i++]));
            m.put("route_name", Strings.nullToEmpty((String) o[i++]));
            Number ver = (Number) o[i++];
            m.put("route_version", ver == null ? 1 : ver.intValue());
            m.put("create_date", QueryUtil.toEpochMillisOrZero(o[i++]));
            m.put("creator_username", Strings.nullToEmpty((String) o[i++]));
            m.put("creator_name", Strings.nullToEmpty((String) o[i++]));
            m.put("share_token", Strings.nullToEmpty((String) o[i++]));
            m.put("department_name", Strings.nullToEmpty((String) o[i]));
            result.add(m);
        }
        return result;
    }

    /**
     * Checks whether the given user participated in this route (as initiator, past validator, or target of any step).
     */
    public boolean isRouteParticipant(String routeId, String userId, List<String> targetIdList) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        // 1. Check initiator via audit log
        Number initCnt = (Number) em.createNativeQuery(
                "select count(1) from T_AUDIT_LOG where LOG_IDENTITY_C = :routeId "
                        + "and LOG_CLASSENTITY_C = 'Route' and LOG_TYPE_C = 'CREATE' and LOG_IDUSER_C = :userId")
                .setParameter("routeId", routeId)
                .setParameter("userId", userId)
                .getSingleResult();
        if (initCnt != null && initCnt.longValue() > 0) {
            return true;
        }
        // 2. Check past validator on any step of this route
        Number valCnt = (Number) em.createNativeQuery(
                "select count(1) from T_ROUTE_STEP where RTP_IDROUTE_C = :routeId "
                        + "and RTP_DELETEDATE_D is null and RTP_IDVALIDATORUSER_C = :userId")
                .setParameter("routeId", routeId)
                .setParameter("userId", userId)
                .getSingleResult();
        if (valCnt != null && valCnt.longValue() > 0) {
            return true;
        }
        // 3. Check current active step target (user or group)
        if (targetIdList != null && !targetIdList.isEmpty()) {
            Number curCnt = (Number) em.createNativeQuery(
                    "select count(1) from T_ROUTE_STEP rs where rs.RTP_IDROUTE_C = :routeId "
                            + "and rs.RTP_DELETEDATE_D is null and rs.RTP_ENDDATE_D is null "
                            + "and rs.RTP_ORDER_N = (select min(rs2.RTP_ORDER_N) from T_ROUTE_STEP rs2 "
                            + "    where rs2.RTP_IDROUTE_C = :routeId and rs2.RTP_DELETEDATE_D is null and rs2.RTP_ENDDATE_D is null) "
                            + "and rs.RTP_IDTARGET_C in (:targetIdList)")
                    .setParameter("routeId", routeId)
                    .setParameter("targetIdList", targetIdList)
                    .getSingleResult();
            if (curCnt != null && curCnt.longValue() > 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Queries structured workflow records (initiation metadata + form_fields + form_data)
     * with optional filtering by routeModelId, date range, and permission scope.
     */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> findRouteRecords(String routeModelId, String category, Date fromDate, Date toDate,
                                                      String userId, List<String> targetIdList, boolean isAdmin) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        StringBuilder sb = new StringBuilder(
                "select r.RTE_ID_C, r.RTE_IDROUTEMODEL_C, r.RTE_IDDOCUMENT_C, d.DOC_TITLE_C, "
                        + "r.RTE_NAME_C, r.RTE_VERSION_N, r.RTE_CREATEDATE_D, r.RTE_DESCRIPTION_C, "
                        + "r.RTE_FORMFIELDS_C, r.RTE_FORMDATA_C, uc.USE_USERNAME_C, uc.USE_NAME_C, rm.RTM_CATEGORY_C "
                        + "from T_ROUTE r "
                        + "join T_DOCUMENT d on d.DOC_ID_C = r.RTE_IDDOCUMENT_C and d.DOC_DELETEDATE_D is null "
                        + "left join T_ROUTE_MODEL rm on rm.RTM_ID_C = r.RTE_IDROUTEMODEL_C "
                        + "left join T_AUDIT_LOG al on al.LOG_IDENTITY_C = r.RTE_ID_C and al.LOG_CLASSENTITY_C = 'Route' and al.LOG_TYPE_C = 'CREATE' "
                        + "left join T_USER uc on uc.USE_ID_C = al.LOG_IDUSER_C "
                        + "where r.RTE_DELETEDATE_D is null ");
        Map<String, Object> params = new HashMap<>();
        if (!Strings.isNullOrEmpty(routeModelId)) {
            sb.append(" and r.RTE_IDROUTEMODEL_C = :routeModelId ");
            params.put("routeModelId", routeModelId);
        }
        String catTrimmed = category == null ? "" : category.trim();
        if (!catTrimmed.isEmpty()) {
            if ("__uncategorized__".equals(catTrimmed)) {
                sb.append(" and (rm.RTM_CATEGORY_C is null or rm.RTM_CATEGORY_C = '') ");
            } else {
                sb.append(" and rm.RTM_CATEGORY_C = :category ");
                params.put("category", catTrimmed);
            }
        }
        if (fromDate != null) {
            sb.append(" and r.RTE_CREATEDATE_D >= :fromDate ");
            params.put("fromDate", fromDate);
        }
        if (toDate != null) {
            sb.append(" and r.RTE_CREATEDATE_D < :toDate ");
            params.put("toDate", toDate);
        }
        sb.append(" order by r.RTE_CREATEDATE_D desc");

        Query q = em.createNativeQuery(sb.toString());
        for (Map.Entry<String, Object> e : params.entrySet()) {
            q.setParameter(e.getKey(), e.getValue());
        }
        List<Object[]> rows = q.getResultList();
        AclDao aclDao = new AclDao();
        Map<String, Map<String, Object>> dedup = new LinkedHashMap<>();
        for (Object[] o : rows) {
            String rid = (String) o[0];
            if (dedup.containsKey(rid)) {
                continue;
            }
            String docId = (String) o[2];
            if (!isAdmin) {
                boolean readable = aclDao.checkPermission(docId, com.sismics.docs.core.constant.PermType.READ, targetIdList);
                if (!readable && !isRouteParticipant(rid, userId, targetIdList)) {
                    continue;
                }
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("route_id", rid);
            m.put("route_model_id", Strings.nullToEmpty((String) o[1]));
            m.put("document_id", docId);
            m.put("subject", Strings.nullToEmpty((String) o[3]));
            m.put("route_name", Strings.nullToEmpty((String) o[4]));
            Number ver = (Number) o[5];
            m.put("route_version", ver == null ? 1 : ver.intValue());
            m.put("create_date", QueryUtil.toEpochMillisOrZero(o[6]));
            m.put("description", Strings.nullToEmpty((String) o[7]));
            m.put("form_fields", com.sismics.docs.core.util.WorkflowFormUtil.clobToString(o[8]));
            m.put("form_data", com.sismics.docs.core.util.WorkflowFormUtil.clobToString(o[9]));
            m.put("creator_username", Strings.nullToEmpty((String) o[10]));
            m.put("creator_name", Strings.nullToEmpty((String) o[11]));
            m.put("route_category", Strings.nullToEmpty((String) o[12]));
            dedup.put(rid, m);
        }
        return new ArrayList<>(dedup.values());
    }

    /**
     * Deletes a route and the associated steps.
     *
     * @param routeId Route ID
     * @param userId User ID
     */
    public void deleteRoute(String routeId, String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();

        // Create audit log
        Route route = em.find(Route.class, routeId);
        AuditLogUtil.create(route, AuditLogType.DELETE, userId);

        em.createNativeQuery("update T_ROUTE_STEP rs set RTP_DELETEDATE_D = :dateNow where rs.RTP_IDROUTE_C = :routeId and rs.RTP_DELETEDATE_D is null")
                .setParameter("routeId", routeId)
                .setParameter("dateNow", new Date())
                .executeUpdate();

        em.createNativeQuery("update T_ROUTE r set RTE_DELETEDATE_D = :dateNow where r.RTE_ID_C = :routeId and r.RTE_DELETEDATE_D is null")
                .setParameter("routeId", routeId)
                .setParameter("dateNow", new Date())
                .executeUpdate();
    }
}

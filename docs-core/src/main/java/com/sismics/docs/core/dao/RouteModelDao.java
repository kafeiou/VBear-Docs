package com.sismics.docs.core.dao;

import com.google.common.base.Joiner;
import com.sismics.docs.core.constant.AuditLogType;
import com.sismics.docs.core.dao.criteria.RouteModelCriteria;
import com.sismics.docs.core.dao.dto.RouteModelDto;
import com.sismics.docs.core.model.jpa.RouteModel;
import com.sismics.docs.core.model.jpa.RouteModelVersion;
import com.sismics.docs.core.util.AuditLogUtil;
import com.sismics.docs.core.util.SecurityUtil;
import com.sismics.docs.core.util.jpa.QueryParam;
import com.sismics.docs.core.util.jpa.QueryUtil;
import com.sismics.docs.core.util.jpa.SortCriteria;
import com.sismics.util.context.ThreadLocalContext;

import jakarta.persistence.EntityManager;
import jakarta.persistence.NoResultException;
import jakarta.persistence.Query;
import java.sql.Timestamp;
import java.util.*;

/**
 * Route model DAO.
 * 
 * @author bgamard
 */
public class RouteModelDao {
    /**
     * Creates a new route model.
     *
     * @param routeModel Route model
     * @param userId User ID
     * @return New ID
     */
    public String create(RouteModel routeModel, String userId) {
        // Create the UUID
        routeModel.setId(UUID.randomUUID().toString());

        // Create the route model
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        routeModel.setCreateDate(new Date());
        if (routeModel.getVersion() == null || routeModel.getVersion() < 1) {
            routeModel.setVersion(1);
        }
        em.persist(routeModel);

        // Create audit log
        AuditLogUtil.create(routeModel, AuditLogType.CREATE, userId);

        return routeModel.getId();
    }

    /**
     * Update a route model.
     *
     * @param routeModel Route model to update
     * @param userId User ID
     * @return Updated route model
     */
    public RouteModel update(RouteModel routeModel, String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();

        // Get the route model
        Query q = em.createQuery("select r from RouteModel r where r.id = :id and r.deleteDate is null");
        q.setParameter("id", routeModel.getId());
        RouteModel routeModelDb = (RouteModel) q.getSingleResult();

        // Snapshot the previous version before overwriting
        snapshotVersion(em, routeModelDb, userId);

        // Update the route model and increment version number
        routeModelDb.setName(routeModel.getName());
        routeModelDb.setCategory(routeModel.getCategory());
        routeModelDb.setHeader(routeModel.getHeader());
        routeModelDb.setFooter(routeModel.getFooter());
        routeModelDb.setSteps(routeModel.getSteps());
        routeModelDb.setFormFields(routeModel.getFormFields());
        routeModelDb.setRequireFiles(routeModel.isRequireFiles());
        routeModelDb.setApiEnabled(routeModel.isApiEnabled());
        routeModelDb.setApiSlug(routeModel.getApiSlug());
        routeModelDb.setWebhookUrl(routeModel.getWebhookUrl());
        routeModelDb.setWebhookSecret(routeModel.getWebhookSecret());
        routeModelDb.setWebhookEvents(routeModel.getWebhookEvents());
        routeModelDb.setWebhookApiOnly(routeModel.isWebhookApiOnly());
        routeModelDb.setDocxAppendHistory(routeModel.isDocxAppendHistory());
        routeModelDb.setVersion(routeModelDb.getVersion() + 1);

        // Create audit log
        AuditLogUtil.create(routeModelDb, AuditLogType.UPDATE, userId);

        return routeModelDb;
    }

    /**
     * Persists an immutable snapshot of the current route model before it is overwritten.
     */
    private void snapshotVersion(EntityManager em, RouteModel prev, String actorUserId) {
        RouteModelVersion snap = new RouteModelVersion()
                .setId(UUID.randomUUID().toString())
                .setRouteModelId(prev.getId())
                .setVersion(prev.getVersion())
                .setSchemaVersion(RouteModelVersion.CURRENT_SCHEMA_VERSION)
                .setName(prev.getName())
                .setCategory(prev.getCategory())
                .setHeader(prev.getHeader())
                .setFooter(prev.getFooter())
                .setSteps(prev.getSteps())
                .setFormFields(prev.getFormFields())
                .setRequireFiles(prev.isRequireFiles())
                .setApiSlug(prev.getApiSlug())
                .setUserId(actorUserId)
                .setCreateDate(new Date());
        em.persist(snap);
    }

    /**
     * Counts all archived historical versions for a route model.
     */
    public long countVersions(String routeModelId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Long cnt = em.createQuery(
                "select count(v) from RouteModelVersion v where v.routeModelId = :id",
                Long.class)
                .setParameter("id", routeModelId)
                .getSingleResult();
        return cnt == null ? 0L : cnt;
    }

    /**
     * Lists archived historical versions for a route model with pagination (newest first).
     */
    public List<RouteModelVersion> listVersions(String routeModelId, int offset, int limit) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        return em.createQuery(
                "select v from RouteModelVersion v where v.routeModelId = :id order by v.version desc, v.createDate desc",
                RouteModelVersion.class)
                .setParameter("id", routeModelId)
                .setFirstResult(Math.max(0, offset))
                .setMaxResults(Math.min(Math.max(1, limit), 100))
                .getResultList();
    }

    /**
     * Finds a specific archived historical version for a route model.
     */
    public RouteModelVersion findVersion(String routeModelId, int version) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        List<RouteModelVersion> list = em.createQuery(
                "select v from RouteModelVersion v where v.routeModelId = :id and v.version = :ver order by v.createDate desc",
                RouteModelVersion.class)
                .setParameter("id", routeModelId)
                .setParameter("ver", version)
                .setMaxResults(1)
                .getResultList();
        return list.isEmpty() ? null : list.get(0);
    }

    /**
     * Updates the DOCX template metadata for a route model without changing other fields.
     */
    public RouteModel updateDocxTemplate(String id, String templateId, String templateName, Boolean appendHistory, String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        RouteModel routeModelDb = getActiveById(id);
        if (routeModelDb == null) {
            return null;
        }
        routeModelDb.setDocxTemplateId(templateId);
        routeModelDb.setDocxTemplateName(templateName);
        if (appendHistory != null) {
            routeModelDb.setDocxAppendHistory(appendHistory);
        }
        AuditLogUtil.create(routeModelDb, AuditLogType.UPDATE, userId);
        return routeModelDb;
    }

    /**
     * Gets an active route model by its ID.
     *
     * @param id Route model ID
     * @return Route model
     */
    public RouteModel getActiveById(String id) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        try {
            Query q = em.createQuery("select r from RouteModel r where r.id = :id and r.deleteDate is null");
            q.setParameter("id", id);
            return (RouteModel) q.getSingleResult();
        } catch (NoResultException e) {
            return null;
        }
    }

    /**
     * Gets an active route model by its ID or case-insensitive API slug.
     *
     * @param idOrSlug Route model ID or API slug
     * @return Route model or null
     */
    public RouteModel getActiveByIdOrSlug(String idOrSlug) {
        if (idOrSlug == null || idOrSlug.trim().isEmpty()) {
            return null;
        }
        String key = idOrSlug.trim();
        RouteModel byId = getActiveById(key);
        if (byId != null) {
            return byId;
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        try {
            Query q = em.createQuery("select r from RouteModel r where lower(r.apiSlug) = :slug and r.deleteDate is null");
            q.setParameter("slug", key.toLowerCase());
            return (RouteModel) q.getSingleResult();
        } catch (NoResultException e) {
            return null;
        }
    }

    /**
     * Checks whether an API slug is already in use by another active route model.
     *
     * @param apiSlug API slug (case-insensitive)
     * @param excludeId Optional route model ID to exclude (for updates)
     * @return true if already in use
     */
    public boolean isApiSlugInUse(String apiSlug, String excludeId) {
        if (apiSlug == null || apiSlug.trim().isEmpty()) {
            return false;
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        String hql = "select count(r) from RouteModel r where lower(r.apiSlug) = :slug and r.deleteDate is null";
        if (excludeId != null && !excludeId.isEmpty()) {
            hql += " and r.id != :excludeId";
        }
        Query q = em.createQuery(hql);
        q.setParameter("slug", apiSlug.trim().toLowerCase());
        if (excludeId != null && !excludeId.isEmpty()) {
            q.setParameter("excludeId", excludeId);
        }
        return ((Number) q.getSingleResult()).longValue() > 0;
    }

    /**
     * Returns the list of all route models.
     *
     * @return List of route models
     */
    @SuppressWarnings("unchecked")
    public List<RouteModel> findAll() {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createQuery("select r from RouteModel r where r.deleteDate is null");
        return q.getResultList();
    }

    /**
     * Deletes a route model.
     *
     * @param id Route model ID
     * @param userId User ID
     */
    public void delete(String id, String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();

        // Get the route model
        Query q = em.createQuery("select r from RouteModel r where r.id = :id and r.deleteDate is null");
        q.setParameter("id", id);
        RouteModel routeModelDb = (RouteModel) q.getSingleResult();

        // Delete the route model
        Date dateNow = new Date();
        routeModelDb.setDeleteDate(dateNow);

        // Create audit log
        AuditLogUtil.create(routeModelDb, AuditLogType.DELETE, userId);
    }

    /**
     * Returns the list of all route models.
     *
     * @param criteria Search criteria
     * @param sortCriteria Sort criteria
     * @return List of route models
     */
    public List<RouteModelDto> findByCriteria(RouteModelCriteria criteria, SortCriteria sortCriteria) {
        Map<String, Object> parameterMap = new HashMap<String, Object>();
        List<String> criteriaList = new ArrayList<>();

        StringBuilder sb = new StringBuilder("select rm.RTM_ID_C c0, rm.RTM_NAME_C c1, rm.RTM_CREATEDATE_D c2, rm.RTM_VERSION_N c3, rm.RTM_FORMFIELDS_C, rm.RTM_CATEGORY_C, rm.RTM_HEADER_C, rm.RTM_FOOTER_C, rm.RTM_STEPS_C, rm.RTM_REQUIREFILES_B, rm.RTM_APIENABLED_B, rm.RTM_APISLUG_C, rm.RTM_WEBHOOKURL_C, rm.RTM_WEBHOOKAPIONLY_B, rm.RTM_DOCXTEMPLATEID_C, rm.RTM_DOCXTEMPLATENAME_C, rm.RTM_DOCXAPPENDHISTORY_B");
        sb.append(" from T_ROUTE_MODEL rm ");

        // Add search criterias
        if (criteria.getTargetIdList() != null && !SecurityUtil.skipAclCheck(criteria.getTargetIdList())) {
            sb.append(" left join T_ACL a on a.ACL_TARGETID_C in (:targetIdList) and a.ACL_SOURCEID_C = rm.RTM_ID_C and a.ACL_PERM_C = 'READ' and a.ACL_DELETEDATE_D is null ");
            criteriaList.add("a.ACL_ID_C is not null");
            parameterMap.put("targetIdList", criteria.getTargetIdList());
        }

        if (criteria.isApiOnly()) {
            criteriaList.add("rm.RTM_APIENABLED_B = true");
        }

        criteriaList.add("rm.RTM_DELETEDATE_D is null");

        sb.append(" where ");
        sb.append(Joiner.on(" and ").join(criteriaList));

        // Perform the search
        QueryParam queryParam = QueryUtil.getSortedQueryParam(new QueryParam(sb.toString(), parameterMap), sortCriteria);
        @SuppressWarnings("unchecked")
        List<Object[]> l = QueryUtil.getNativeQuery(queryParam).getResultList();

        // Assemble results
        List<RouteModelDto> dtoList = new ArrayList<>();
        for (Object[] o : l) {
            int i = 0;
            RouteModelDto dto = new RouteModelDto();
            dto.setId((String) o[i++]);
            dto.setName((String) o[i++]);
            dto.setCreateTimestamp(QueryUtil.toEpochMillis(o[i++]));
            Number ver = (Number) o[i++];
            dto.setVersion(ver == null ? 1 : ver.intValue());
            dto.setFormFields(com.sismics.docs.core.util.WorkflowFormUtil.clobToString(o[i++]));
            dto.setCategory((String) o[i++]);
            dto.setHeader((String) o[i++]);
            dto.setFooter((String) o[i++]);
            String stepsJson = (String) o[i++];
            dto.setUsesDepartmentManager(stepsJson != null && (
                    stepsJson.contains("\"DEPARTMENT_MANAGER\"")
                    || stepsJson.contains("\"ORG_MANAGER\"")
                    || stepsJson.contains("\"RANK_MANAGER\"")));
            dto.setRequireFiles(Boolean.TRUE.equals(o[i++]));
            dto.setApiEnabled(Boolean.TRUE.equals(o[i++]));
            dto.setApiSlug((String) o[i++]);
            dto.setWebhookUrl((String) o[i++]);
            dto.setWebhookApiOnly(Boolean.TRUE.equals(o[i++]));
            dto.setDocxTemplateId((String) o[i++]);
            dto.setDocxTemplateName((String) o[i++]);
            Object ah = o[i];
            dto.setDocxAppendHistory(ah == null || Boolean.TRUE.equals(ah));
            dtoList.add(dto);
        }
        return dtoList;
    }
}

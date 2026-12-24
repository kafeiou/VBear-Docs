package com.sismics.docs.core.dao;

import com.google.common.base.Strings;
import com.sismics.docs.core.model.jpa.WebhookDelivery;
import com.sismics.docs.core.util.jpa.QueryUtil;
import com.sismics.util.context.ThreadLocalContext;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;

import java.sql.Timestamp;
import java.util.*;

/**
 * DAO for workflow webhook delivery records and retry queue.
 */
public class WebhookDeliveryDao {
    public String create(WebhookDelivery delivery) {
        if (delivery.getId() == null) {
            delivery.setId(UUID.randomUUID().toString());
        }
        if (delivery.getCreateDate() == null) {
            delivery.setCreateDate(new Date());
        }
        if (delivery.getStatus() == null) {
            delivery.setStatus(WebhookDelivery.STATUS_PENDING);
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        em.persist(delivery);
        return delivery.getId();
    }

    public WebhookDelivery getById(String id) {
        if (Strings.isNullOrEmpty(id)) {
            return null;
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        return em.find(WebhookDelivery.class, id);
    }

    public WebhookDelivery update(WebhookDelivery delivery) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        return em.merge(delivery);
    }

    /**
     * Finds pending deliveries whose retry time has elapsed.
     */
    @SuppressWarnings("unchecked")
    public List<String> findDuePendingIds(Date now, int maxRows) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createQuery(
                "select w.id from WebhookDelivery w "
                        + "where w.status = :status and (w.nextRetryDate is null or w.nextRetryDate <= :now) "
                        + "order by w.createDate asc");
        q.setParameter("status", WebhookDelivery.STATUS_PENDING);
        q.setParameter("now", now);
        q.setMaxResults(Math.max(1, maxRows));
        return q.getResultList();
    }

    /**
     * Server-side paginated search across webhook deliveries with joined workflow model, route, and initiator metadata.
     * When grouped=true, groups by route_id (or per-model WEBHOOK_TEST bucket) at the SQL level so a workflow's
     * events are never split across pages.
     */
    public Map<String, Object> search(String status, String event, String category, String routeModelId,
                                      String keyword, int offset, int limit) {
        return search(status, event, category, routeModelId, keyword, offset, limit, false);
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> search(String status, String event, String category, String routeModelId,
                                      String keyword, int offset, int limit, boolean grouped) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        StringBuilder from = new StringBuilder(
                " from T_WEBHOOK_DELIVERY w "
                        + "left join T_ROUTE_MODEL rm on rm.RTM_ID_C = w.WHD_IDROUTEMODEL_C "
                        + "left join T_ROUTE r on r.RTE_ID_C = w.WHD_IDROUTE_C "
                        + "left join T_DOCUMENT d on d.DOC_ID_C = r.RTE_IDDOCUMENT_C "
                        + "left join T_USER uc on uc.USE_ID_C = r.RTE_IDCREATOR_C "
                        + "where 1=1 ");
        Map<String, Object> params = new HashMap<>();

        if (!Strings.isNullOrEmpty(status)) {
            from.append(" and w.WHD_STATUS_C = :status ");
            params.put("status", status.trim().toUpperCase(Locale.ROOT));
        }
        if (!Strings.isNullOrEmpty(event)) {
            from.append(" and w.WHD_EVENT_C = :event ");
            params.put("event", event.trim().toUpperCase(Locale.ROOT));
        }
        if (!Strings.isNullOrEmpty(category)) {
            from.append(" and rm.RTM_CATEGORY_C = :category ");
            params.put("category", category.trim());
        }
        if (!Strings.isNullOrEmpty(routeModelId)) {
            from.append(" and w.WHD_IDROUTEMODEL_C = :routeModelId ");
            params.put("routeModelId", routeModelId.trim());
        }
        if (!Strings.isNullOrEmpty(keyword)) {
            from.append(" and (lower(w.WHD_TARGETURL_C) like :kw "
                    + "or lower(coalesce(w.WHD_LASTERROR_C, '')) like :kw "
                    + "or lower(coalesce(rm.RTM_NAME_C, '')) like :kw "
                    + "or lower(coalesce(r.RTE_EXTERNALREF_C, '')) like :kw "
                    + "or lower(coalesce(d.DOC_TITLE_C, '')) like :kw "
                    + "or lower(coalesce(uc.USE_USERNAME_C, '')) like :kw "
                    + "or lower(coalesce(uc.USE_NAME_C, '')) like :kw "
                    + "or lower(coalesce(w.WHD_IDROUTE_C, '')) like :kw) ");
            params.put("kw", "%" + keyword.trim().toLowerCase(Locale.ROOT) + "%");
        }

        String selectCols = "select w.WHD_ID_C, w.WHD_IDROUTEMODEL_C, rm.RTM_NAME_C, rm.RTM_CATEGORY_C, "
                + "w.WHD_IDROUTE_C, r.RTE_IDDOCUMENT_C, d.DOC_TITLE_C, r.RTE_EXTERNALREF_C, r.RTE_TRIGGERSOURCE_C, "
                + "uc.USE_USERNAME_C, uc.USE_NAME_C, "
                + "w.WHD_EVENT_C, w.WHD_TARGETURL_C, w.WHD_PAYLOAD_C, w.WHD_STATUS_C, w.WHD_HTTPSTATUS_N, "
                + "w.WHD_ATTEMPTCOUNT_N, w.WHD_LASTERROR_C, w.WHD_CREATEDATE_D, w.WHD_LASTATTEMPTDATE_D, w.WHD_NEXTRETRYDATE_D ";

        if (!grouped) {
            Query countQ = em.createNativeQuery("select count(*) " + from);
            for (Map.Entry<String, Object> e : params.entrySet()) {
                countQ.setParameter(e.getKey(), e.getValue());
            }
            int total = ((Number) countQ.getSingleResult()).intValue();

            Query dataQ = em.createNativeQuery(selectCols + from + " order by w.WHD_CREATEDATE_D desc");
            for (Map.Entry<String, Object> e : params.entrySet()) {
                dataQ.setParameter(e.getKey(), e.getValue());
            }
            dataQ.setFirstResult(Math.max(0, offset));
            dataQ.setMaxResults(Math.min(100, Math.max(1, limit)));

            List<Object[]> rows = dataQ.getResultList();
            List<Map<String, Object>> items = new ArrayList<>(rows.size());
            for (Object[] o : rows) {
                items.add(mapRow(o));
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("total", total);
            result.put("deliveries", items);
            return result;
        }

        // Grouped mode: true SQL-level grouping by route_id (or per-model TEST bucket)
        String grpExpr = "coalesce(w.WHD_IDROUTE_C, 'TEST:' || w.WHD_IDROUTEMODEL_C)";
        Query grpCountQ = em.createNativeQuery("select count(distinct " + grpExpr + ") " + from);
        for (Map.Entry<String, Object> e : params.entrySet()) {
            grpCountQ.setParameter(e.getKey(), e.getValue());
        }
        int totalGroups = ((Number) grpCountQ.getSingleResult()).intValue();
        if (totalGroups == 0) {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("total", 0);
            empty.put("deliveries", Collections.emptyList());
            return empty;
        }

        Query grpPageQ = em.createNativeQuery(
                "select " + grpExpr + " as grp_key, max(w.WHD_CREATEDATE_D) as latest_dt "
                        + from + " group by " + grpExpr + " order by latest_dt desc");
        for (Map.Entry<String, Object> e : params.entrySet()) {
            grpPageQ.setParameter(e.getKey(), e.getValue());
        }
        grpPageQ.setFirstResult(Math.max(0, offset));
        grpPageQ.setMaxResults(Math.min(100, Math.max(1, limit)));
        List<Object[]> grpPageRows = grpPageQ.getResultList();
        if (grpPageRows.isEmpty()) {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("total", totalGroups);
            empty.put("deliveries", Collections.emptyList());
            return empty;
        }

        List<String> orderedKeys = new ArrayList<>(grpPageRows.size());
        for (Object[] r : grpPageRows) {
            orderedKeys.add(String.valueOf(r[0]));
        }

        // Fetch full event timelines for all groups on this page
        String baseFromAll = " from T_WEBHOOK_DELIVERY w "
                + "left join T_ROUTE_MODEL rm on rm.RTM_ID_C = w.WHD_IDROUTEMODEL_C "
                + "left join T_ROUTE r on r.RTE_ID_C = w.WHD_IDROUTE_C "
                + "left join T_DOCUMENT d on d.DOC_ID_C = r.RTE_IDDOCUMENT_C "
                + "left join T_USER uc on uc.USE_ID_C = r.RTE_IDCREATOR_C "
                + "where " + grpExpr + " in (:grpKeys) order by w.WHD_CREATEDATE_D desc";
        Query allEventsQ = em.createNativeQuery(selectCols + baseFromAll);
        allEventsQ.setParameter("grpKeys", orderedKeys);
        List<Object[]> eventRows = allEventsQ.getResultList();

        Map<String, List<Map<String, Object>>> groupedMap = new LinkedHashMap<>();
        for (String k : orderedKeys) {
            groupedMap.put(k, new ArrayList<>());
        }
        for (Object[] o : eventRows) {
            Map<String, Object> item = mapRow(o);
            String rid = String.valueOf(item.get("route_id"));
            String rmid = String.valueOf(item.get("route_model_id"));
            String key = !Strings.isNullOrEmpty(rid) ? rid : ("TEST:" + rmid);
            List<Map<String, Object>> bucket = groupedMap.get(key);
            if (bucket != null) {
                bucket.add(item);
            }
        }

        List<Map<String, Object>> groupedDeliveries = new ArrayList<>(orderedKeys.size());
        for (String k : orderedKeys) {
            List<Map<String, Object>> events = groupedMap.get(k);
            if (events == null || events.isEmpty()) {
                continue;
            }
            Map<String, Object> latest = new LinkedHashMap<>(events.get(0));
            int failedCount = 0;
            String retryTargetId = String.valueOf(events.get(0).get("id"));
            boolean foundFailed = false;
            for (Map<String, Object> ev : events) {
                if ("FAILED".equals(ev.get("status"))) {
                    failedCount++;
                    if (!foundFailed) {
                        retryTargetId = String.valueOf(ev.get("id"));
                        foundFailed = true;
                    }
                }
            }
            latest.put("group_key", k);
            latest.put("event_count", events.size());
            latest.put("failed_count", failedCount);
            latest.put("retry_target_id", retryTargetId);
            latest.put("events", events);
            groupedDeliveries.add(latest);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", totalGroups);
        result.put("deliveries", groupedDeliveries);
        return result;
    }

    private static Map<String, Object> mapRow(Object[] o) {
        int i = 0;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", (String) o[i++]);
        m.put("route_model_id", Strings.nullToEmpty((String) o[i++]));
        m.put("route_model_name", Strings.nullToEmpty((String) o[i++]));
        m.put("route_category", Strings.nullToEmpty((String) o[i++]));
        m.put("route_id", Strings.nullToEmpty((String) o[i++]));
        m.put("document_id", Strings.nullToEmpty((String) o[i++]));
        m.put("document_title", Strings.nullToEmpty((String) o[i++]));
        m.put("external_ref", Strings.nullToEmpty((String) o[i++]));
        m.put("trigger_source", Strings.nullToEmpty((String) o[i++]));
        m.put("creator_username", Strings.nullToEmpty((String) o[i++]));
        m.put("creator_name", Strings.nullToEmpty((String) o[i++]));
        m.put("event", Strings.nullToEmpty((String) o[i++]));
        m.put("target_url", Strings.nullToEmpty((String) o[i++]));
        m.put("payload", asString(o[i++]));
        m.put("status", Strings.nullToEmpty((String) o[i++]));
        Number httpStatus = (Number) o[i++];
        m.put("http_status", httpStatus == null ? null : httpStatus.intValue());
        Number attempts = (Number) o[i++];
        m.put("attempt_count", attempts == null ? 0 : attempts.intValue());
        m.put("last_error", Strings.nullToEmpty((String) o[i++]));
        m.put("create_date", QueryUtil.toEpochMillisOrZero(o[i++]));
        m.put("last_attempt_date", QueryUtil.toEpochMillis(o[i++]));
        m.put("next_retry_date", QueryUtil.toEpochMillis(o[i]));
        return m;
    }

    private static String asString(Object val) {
        if (val == null) {
            return "";
        }
        if (val instanceof String) {
            return (String) val;
        }
        if (val instanceof java.sql.Clob) {
            try {
                java.sql.Clob clob = (java.sql.Clob) val;
                long len = clob.length();
                return len <= 0 ? "" : clob.getSubString(1, (int) Math.min(len, Integer.MAX_VALUE));
            } catch (Exception e) {
                return "";
            }
        }
        return String.valueOf(val);
    }
}

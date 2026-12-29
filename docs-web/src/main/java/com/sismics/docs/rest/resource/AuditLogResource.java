package com.sismics.docs.rest.resource;

import com.google.common.base.Strings;
import com.sismics.docs.core.constant.AuditLogType;
import com.sismics.docs.core.constant.PermType;
import com.sismics.docs.core.dao.AclDao;
import com.sismics.docs.core.dao.AuditLogDao;
import com.sismics.docs.core.dao.criteria.AuditLogCriteria;
import com.sismics.docs.core.dao.dto.AuditLogDto;
import com.sismics.docs.core.util.SecurityUtil;
import com.sismics.docs.core.util.jpa.PaginatedList;
import com.sismics.docs.core.util.jpa.PaginatedLists;
import com.sismics.docs.core.util.jpa.SortCriteria;
import com.sismics.rest.exception.ClientException;
import com.sismics.rest.exception.ForbiddenClientException;
import com.sismics.util.JsonUtil;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Response;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Audit log REST resources.
 * 
 * @author bgamard
 */
@Path("/auditlog")
public class AuditLogResource extends BaseResource {
    private static final Map<String, List<String>> ALLOWED_ENTITY_CLASSES;
    static {
        Map<String, List<String>> m = new LinkedHashMap<>();
        m.put("workflow", Arrays.asList("Route", "RouteModel"));
        m.put("route", Collections.singletonList("Route"));
        m.put("routemodel", Collections.singletonList("RouteModel"));
        m.put("document", Collections.singletonList("Document"));
        m.put("file", Collections.singletonList("File"));
        m.put("comment", Collections.singletonList("Comment"));
        m.put("tag", Collections.singletonList("Tag"));
        m.put("user", Collections.singletonList("User"));
        m.put("group", Collections.singletonList("Group"));
        m.put("acl", Collections.singletonList("Acl"));
        m.put("webhook", Collections.singletonList("Webhook"));
        m.put("apikey", Collections.singletonList("ApiKey"));
        m.put("metadata", Collections.singletonList("Metadata"));
        m.put("systemannouncement", Collections.singletonList("SystemAnnouncement"));
        ALLOWED_ENTITY_CLASSES = Collections.unmodifiableMap(m);
    }
    /**
     * Returns the list of all logs for a document or user.
     *
     * @api {get} /auditlog Get audit logs
     * @apiDescription If no document ID is provided, logs for the current user will be returned.
     * @apiName GetAuditlog
     * @apiGroup Auditlog
     * @apiParam {String} [document] Document ID
     * @apiSuccess {String} total Total number of logs
     * @apiSuccess {Object[]} logs List of logs
     * @apiSuccess {String} logs.id ID
     * @apiSuccess {String} logs.username Username
     * @apiSuccess {String} logs.target Entity ID
     * @apiSuccess {String="Acl","Comment","Document","File","Group","Tag","User","RouteModel","Route"} logs.class Entity type
     * @apiSuccess {String="CREATE","UPDATE","DELETE","DOWNLOAD"} logs.type Type
     * @apiSuccess {String} logs.message Message
     * @apiSuccess {Number} logs.create_date Create date (timestamp)
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) NotFound Document not found
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @GET
    public Response list(
            @QueryParam("document") String documentId,
            @QueryParam("limit") Integer limit,
            @QueryParam("offset") Integer offset,
            @QueryParam("type") String type,
            @QueryParam("entity_class") String entityClass) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        int effectiveLimit = (limit != null && limit > 0) ? Math.min(limit, 100) : 20;
        int effectiveOffset = (offset != null && offset >= 0) ? offset : 0;

        // On a document or a user?
        PaginatedList<AuditLogDto> paginatedList = PaginatedLists.create(effectiveLimit, effectiveOffset);
        SortCriteria sortCriteria = new SortCriteria(1, false);
        AuditLogCriteria criteria = new AuditLogCriteria();
        if (!Strings.isNullOrEmpty(type)) {
            try {
                criteria.setType(AuditLogType.valueOf(type.trim().toUpperCase()));
            } catch (IllegalArgumentException e) {
                throw new ClientException("ValidationError", "Invalid audit log type: " + type);
            }
        }
        if (!Strings.isNullOrEmpty(entityClass)) {
            List<String> resolved = ALLOWED_ENTITY_CLASSES.get(entityClass.trim().toLowerCase(Locale.ROOT));
            if (resolved == null) {
                throw new ClientException("ValidationError", "Invalid entity_class: " + entityClass);
            }
            criteria.setEntityClasses(resolved);
        }
        if (Strings.isNullOrEmpty(documentId)) {
            // Search logs for a user
            List<String> targetIdList = getTargetIdList(null);
            criteria.setUserId(principal.getId());
            criteria.setTargetIdList(targetIdList);
            criteria.setAdmin(SecurityUtil.skipAclCheck(targetIdList));
        } else {
            // Check ACL on the document
            AclDao aclDao = new AclDao();
            if (!aclDao.checkPermission(documentId, PermType.READ, getTargetIdList(null))) {
                throw new NotFoundException();
            }
            criteria.setDocumentId(documentId);
        }
        
        // Search the logs
        AuditLogDao auditLogDao = new AuditLogDao();
        auditLogDao.findByCriteria(paginatedList, criteria, sortCriteria);
        
        // Assemble the results
        JsonArrayBuilder logs = Json.createArrayBuilder();
        for (AuditLogDto auditLogDto : paginatedList.getResultList()) {
            logs.add(Json.createObjectBuilder()
                    .add("id", auditLogDto.getId())
                    .add("username", auditLogDto.getUsername())
                    .add("target", auditLogDto.getEntityId())
                    .add("class", auditLogDto.getEntityClass())
                    .add("type", auditLogDto.getType().name())
                    .add("message", JsonUtil.nullable(auditLogDto.getMessage()))
                    .add("create_date", auditLogDto.getCreateTimestamp()));
        }

        // Send the response
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("logs", logs)
                .add("total", paginatedList.getResultCount());
        return Response.ok().entity(response.build()).build();
    }
}

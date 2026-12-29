package com.sismics.docs.core.dao;

import com.google.common.base.Joiner;
import com.google.common.collect.Lists;
import com.sismics.docs.core.constant.AuditLogType;
import com.sismics.docs.core.dao.criteria.AuditLogCriteria;
import com.sismics.docs.core.dao.dto.AuditLogDto;
import com.sismics.docs.core.model.jpa.AuditLog;
import com.sismics.docs.core.util.jpa.PaginatedList;
import com.sismics.docs.core.util.jpa.PaginatedLists;
import com.sismics.docs.core.util.jpa.QueryParam;
import com.sismics.docs.core.util.jpa.QueryUtil;
import com.sismics.docs.core.util.jpa.SortCriteria;
import com.sismics.util.context.ThreadLocalContext;

import jakarta.persistence.EntityManager;
import java.sql.Timestamp;
import java.util.*;

/**
 * Audit log DAO.
 * 
 * @author bgamard
 */
public class AuditLogDao {
    /**
     * Creates a new audit log.
     * 
     * @param auditLog Audit log
     * @return New ID
     */
    public String create(AuditLog auditLog) {
        // Create the UUID
        auditLog.setId(UUID.randomUUID().toString());
        
        // Create the audit log
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        auditLog.setCreateDate(new Date());
        em.persist(auditLog);
        
        return auditLog.getId();
    }
    
    /**
     * Searches audit logs by criteria.
     * 
     * @param paginatedList List of audit logs (updated by side effects)
     * @param criteria Search criteria
     * @param sortCriteria Sort criteria
     */
    public void findByCriteria(PaginatedList<AuditLogDto> paginatedList, AuditLogCriteria criteria, SortCriteria sortCriteria) {
        Map<String, Object> parameterMap = new HashMap<>();
        
        StringBuilder baseQuery = new StringBuilder("select l.LOG_ID_C c0, l.LOG_CREATEDATE_D c1, u.USE_USERNAME_C c2, l.LOG_IDENTITY_C c3, l.LOG_CLASSENTITY_C c4, l.LOG_TYPE_C c5, l.LOG_MESSAGE_C c6 from T_AUDIT_LOG l ");
        baseQuery.append(" join T_USER u on l.LOG_IDUSER_C = u.USE_ID_C ");
        List<String> queries = Lists.newArrayList();
        
        StringBuilder filterClause = new StringBuilder();
        if (criteria.getType() != null) {
            filterClause.append(" and l.LOG_TYPE_C = :logType ");
            parameterMap.put("logType", criteria.getType().name());
        }
        if (criteria.getEntityClasses() != null && !criteria.getEntityClasses().isEmpty()) {
            filterClause.append(" and l.LOG_CLASSENTITY_C in (:entityClasses) ");
            parameterMap.put("entityClasses", criteria.getEntityClasses());
        }
        String extraClause = filterClause.toString();

        // Adds search criteria
        if (criteria.getDocumentId() != null) {
            // ACL on document is not checked here, rights have been checked before
            queries.add(baseQuery + " where l.LOG_IDENTITY_C = :documentId " + extraClause);
            queries.add(baseQuery + " where l.LOG_IDENTITY_C in (select f.FIL_ID_C from T_FILE f where f.FIL_IDDOC_C = :documentId) " + extraClause);
            queries.add(baseQuery + " where l.LOG_IDENTITY_C in (select c.COM_ID_C from T_COMMENT c where c.COM_IDDOC_C = :documentId) " + extraClause);
            queries.add(baseQuery + " where l.LOG_IDENTITY_C in (select a.ACL_ID_C from T_ACL a where a.ACL_SOURCEID_C = :documentId) " + extraClause);
            queries.add(baseQuery + " where l.LOG_IDENTITY_C in (select r.RTE_ID_C from T_ROUTE r where r.RTE_IDDOCUMENT_C = :documentId) " + extraClause);
            parameterMap.put("documentId", criteria.getDocumentId());
        }
        
        if (criteria.getUserId() != null) {
            if (criteria.isAdmin()) {
                // For admin users, display all logs except ACL logs and other users' personal-space resources
                StringBuilder adminPrivacyClause = new StringBuilder();
                List<String> targetIds = criteria.getTargetIdList();
                if (targetIds == null || targetIds.isEmpty()) {
                    targetIds = Collections.singletonList(criteria.getUserId());
                }
                Set<String> otherPersonalTagIds = new TagDao().getOtherUsersPersonalTagIds(targetIds, true);
                if (!otherPersonalTagIds.isEmpty()) {
                    parameterMap.put("otherPersonalTagIds", otherPersonalTagIds);
                    parameterMap.put("auditTargetIdList", targetIds);
                    // Exclude other users' personal tags (including deleted ones)
                    adminPrivacyClause.append(" and not (l.LOG_CLASSENTITY_C = 'Tag' and l.LOG_IDENTITY_C in (:otherPersonalTagIds)) ");
                    // Exclude purely-personal documents of other users (no non-other-personal tag and no direct ACL to caller)
                    String personalDocPredicate = "(" +
                            "exists (select 1 from T_DOCUMENT_TAG dtp where dtp.DOT_IDDOCUMENT_C = %s and dtp.DOT_IDTAG_C in (:otherPersonalTagIds)) " +
                            "and not exists (select 1 from T_DOCUMENT_TAG dtn where dtn.DOT_IDDOCUMENT_C = %s and dtn.DOT_DELETEDATE_D is null and dtn.DOT_IDTAG_C not in (:otherPersonalTagIds)) " +
                            "and not exists (select 1 from T_ACL ap where ap.ACL_SOURCEID_C = %s and ap.ACL_DELETEDATE_D is null and ap.ACL_PERM_C in ('READ','WRITE') and ap.ACL_TARGETID_C in (:auditTargetIdList))" +
                            ")";
                    adminPrivacyClause.append(" and not (l.LOG_CLASSENTITY_C = 'Document' and ")
                            .append(String.format(personalDocPredicate, "l.LOG_IDENTITY_C", "l.LOG_IDENTITY_C", "l.LOG_IDENTITY_C"))
                            .append(") ");
                    adminPrivacyClause.append(" and not (l.LOG_CLASSENTITY_C = 'File' and exists (select 1 from T_FILE pf where pf.FIL_ID_C = l.LOG_IDENTITY_C and pf.FIL_IDDOC_C is not null and ")
                            .append(String.format(personalDocPredicate, "pf.FIL_IDDOC_C", "pf.FIL_IDDOC_C", "pf.FIL_IDDOC_C"))
                            .append(")) ");
                    adminPrivacyClause.append(" and not (l.LOG_CLASSENTITY_C = 'Comment' and exists (select 1 from T_COMMENT pc where pc.COM_ID_C = l.LOG_IDENTITY_C and ")
                            .append(String.format(personalDocPredicate, "pc.COM_IDDOC_C", "pc.COM_IDDOC_C", "pc.COM_IDDOC_C"))
                            .append(")) ");
                }
                queries.add(baseQuery + " where l.LOG_CLASSENTITY_C != 'Acl' " + adminPrivacyClause + extraClause);
            } else {
                // Get all logs originating from the user, not necessarly on owned items
                // Filter out ACL logs
                queries.add(baseQuery + " where l.LOG_IDUSER_C = :userId and l.LOG_CLASSENTITY_C != 'Acl' " + extraClause);
                parameterMap.put("userId", criteria.getUserId());
            }
        }
        
        // Perform the search
        QueryParam queryParam = new QueryParam(Joiner.on(" union ").join(queries), parameterMap);
        List<Object[]> l = PaginatedLists.executePaginatedQuery(paginatedList, queryParam, sortCriteria);
        
        // Assemble results
        List<AuditLogDto> auditLogDtoList = new ArrayList<>();
        for (Object[] o : l) {
            int i = 0;
            AuditLogDto auditLogDto = new AuditLogDto();
            auditLogDto.setId((String) o[i++]);
            auditLogDto.setCreateTimestamp(QueryUtil.toEpochMillis(o[i++]));
            auditLogDto.setUsername((String) o[i++]);
            auditLogDto.setEntityId((String) o[i++]);
            auditLogDto.setEntityClass((String) o[i++]);
            auditLogDto.setType(AuditLogType.valueOf((String) o[i++]));
            auditLogDto.setMessage((String) o[i++]);
            auditLogDtoList.add(auditLogDto);
        }

        paginatedList.setResultList(auditLogDtoList);
    }
}

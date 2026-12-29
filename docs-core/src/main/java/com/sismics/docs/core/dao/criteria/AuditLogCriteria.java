package com.sismics.docs.core.dao.criteria;

import com.sismics.docs.core.constant.AuditLogType;

import java.util.List;

/**
 * Audit log criteria.
 *
 * @author bgamard 
 */
public class AuditLogCriteria {
    /**
     * Document ID.
     */
    private String documentId;

    /**
     * User ID.
     */
    private String userId;

    /**
     * The search is done for an admin user.
     */
    private boolean isAdmin = false;

    /**
     * Optional audit log type filter.
     */
    private AuditLogType type;

    /**
     * Optional audit log entity class filter (e.g. Document, Route, RouteModel).
     */
    private List<String> entityClasses;

    /**
     * Caller ACL target IDs (used to filter out other users' personal-space audit logs even for admins).
     */
    private List<String> targetIdList;
    
    public String getDocumentId() {
        return documentId;
    }

    public void setDocumentId(String documentId) {
        this.documentId = documentId;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public boolean isAdmin() {
        return isAdmin;
    }

    public AuditLogCriteria setAdmin(boolean admin) {
        isAdmin = admin;
        return this;
    }

    public AuditLogType getType() {
        return type;
    }

    public AuditLogCriteria setType(AuditLogType type) {
        this.type = type;
        return this;
    }

    public List<String> getEntityClasses() {
        return entityClasses;
    }

    public AuditLogCriteria setEntityClasses(List<String> entityClasses) {
        this.entityClasses = entityClasses;
        return this;
    }

    public List<String> getTargetIdList() {
        return targetIdList;
    }

    public AuditLogCriteria setTargetIdList(List<String> targetIdList) {
        this.targetIdList = targetIdList;
        return this;
    }
}

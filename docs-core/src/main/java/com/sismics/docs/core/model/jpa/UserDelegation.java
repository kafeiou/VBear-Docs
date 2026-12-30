package com.sismics.docs.core.model.jpa;

import com.google.common.base.MoreObjects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.Date;

/**
 * User delegation entity mapping a principal user to an authorized delegate user
 * with an enable toggle and optional start/end validity window.
 */
@Entity
@Table(name = "T_USER_DELEGATION")
public class UserDelegation {
    public static final String SCOPE_ALL = "ALL";
    public static final String SCOPE_WORKFLOW = "WORKFLOW";

    @Id
    @Column(name = "UDL_ID_C", length = 36)
    private String id;

    @Column(name = "UDL_IDPRINCIPAL_C", nullable = false, length = 36)
    private String principalUserId;

    @Column(name = "UDL_IDDELEGATE_C", nullable = false, length = 36)
    private String delegateUserId;

    @Column(name = "UDL_ENABLED_B", nullable = false)
    private boolean enabled = true;

    @Column(name = "UDL_SCOPE_C", nullable = false, length = 20)
    private String scope = SCOPE_ALL;

    @Column(name = "UDL_STARTDATE_D")
    private Date startDate;

    @Column(name = "UDL_ENDDATE_D")
    private Date endDate;

    @Column(name = "UDL_NOTE_C", length = 200)
    private String note;

    @Column(name = "UDL_CREATEDBY_C", nullable = false, length = 36)
    private String createdBy;

    @Column(name = "UDL_CREATEDATE_D", nullable = false)
    private Date createDate;

    @Column(name = "UDL_UPDATEDATE_D", nullable = false)
    private Date updateDate;

    public String getId() {
        return id;
    }

    public UserDelegation setId(String id) {
        this.id = id;
        return this;
    }

    public String getPrincipalUserId() {
        return principalUserId;
    }

    public UserDelegation setPrincipalUserId(String principalUserId) {
        this.principalUserId = principalUserId;
        return this;
    }

    public String getDelegateUserId() {
        return delegateUserId;
    }

    public UserDelegation setDelegateUserId(String delegateUserId) {
        this.delegateUserId = delegateUserId;
        return this;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public UserDelegation setEnabled(boolean enabled) {
        this.enabled = enabled;
        return this;
    }

    public String getScope() {
        return normalizeScope(scope);
    }

    public UserDelegation setScope(String scope) {
        this.scope = normalizeScope(scope);
        return this;
    }

    public boolean isWorkflowScope() {
        return SCOPE_WORKFLOW.equals(getScope());
    }

    public boolean isFullScope() {
        return SCOPE_ALL.equals(getScope());
    }

    public static String normalizeScope(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return SCOPE_ALL;
        }
        String upper = raw.trim().toUpperCase(java.util.Locale.ROOT);
        if (SCOPE_WORKFLOW.equals(upper)) {
            return SCOPE_WORKFLOW;
        }
        return SCOPE_ALL;
    }

    public Date getStartDate() {
        return startDate;
    }

    public UserDelegation setStartDate(Date startDate) {
        this.startDate = startDate;
        return this;
    }

    public Date getEndDate() {
        return endDate;
    }

    public UserDelegation setEndDate(Date endDate) {
        this.endDate = endDate;
        return this;
    }

    public String getNote() {
        return note;
    }

    public UserDelegation setNote(String note) {
        this.note = note;
        return this;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public UserDelegation setCreatedBy(String createdBy) {
        this.createdBy = createdBy;
        return this;
    }

    public Date getCreateDate() {
        return createDate;
    }

    public UserDelegation setCreateDate(Date createDate) {
        this.createDate = createDate;
        return this;
    }

    public Date getUpdateDate() {
        return updateDate;
    }

    public UserDelegation setUpdateDate(Date updateDate) {
        this.updateDate = updateDate;
        return this;
    }

    /**
     * Evaluates whether this delegation record is active at the given timestamp,
     * assuming both principal and delegate users are active non-admin accounts.
     */
    public boolean isEffectiveAt(Date now) {
        if (!enabled) {
            return false;
        }
        Date ref = now != null ? now : new Date();
        if (startDate != null && ref.before(startDate)) {
            return false;
        }
        if (endDate != null && ref.after(endDate)) {
            return false;
        }
        return true;
    }

    /**
     * Computes human-readable status: ACTIVE, SCHEDULED, EXPIRED, or DISABLED.
     */
    public String computeStatus(Date now) {
        if (!enabled) {
            return "DISABLED";
        }
        Date ref = now != null ? now : new Date();
        if (startDate != null && ref.before(startDate)) {
            return "SCHEDULED";
        }
        if (endDate != null && ref.after(endDate)) {
            return "EXPIRED";
        }
        return "ACTIVE";
    }

    @Override
    public String toString() {
        return MoreObjects.toStringHelper(this)
                .add("id", id)
                .add("principalUserId", principalUserId)
                .add("delegateUserId", delegateUserId)
                .add("enabled", enabled)
                .add("scope", scope)
                .add("startDate", startDate)
                .add("endDate", endDate)
                .toString();
    }
}

package com.sismics.docs.core.dao.dto;

import com.sismics.docs.core.model.jpa.UserDelegation;

import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * User delegation DTO combining delegation record fields with principal, delegate user details,
 * scope, and bound workflow route model references.
 */
public class UserDelegationDto {
    public static final class RouteModelRef {
        private final String id;
        private final String name;
        private final String category;
        private final boolean deleted;

        public RouteModelRef(String id, String name, String category, boolean deleted) {
            this.id = id;
            this.name = name;
            this.category = category;
            this.deleted = deleted;
        }

        public String getId() {
            return id;
        }

        public String getName() {
            return name;
        }

        public String getCategory() {
            return category;
        }

        public boolean isDeleted() {
            return deleted;
        }
    }

    private String id;
    private String principalUserId;
    private String principalUsername;
    private String principalName;
    private boolean principalActive;
    private String delegateUserId;
    private String delegateUsername;
    private String delegateName;
    private boolean delegateActive;
    private boolean enabled;
    private String scope = UserDelegation.SCOPE_ALL;
    private List<RouteModelRef> routeModels = new ArrayList<>();
    private Long startTimestamp;
    private Long endTimestamp;
    private String note;
    private String createdBy;
    private Long createTimestamp;
    private Long updateTimestamp;

    public String getId() {
        return id;
    }

    public UserDelegationDto setId(String id) {
        this.id = id;
        return this;
    }

    public String getPrincipalUserId() {
        return principalUserId;
    }

    public UserDelegationDto setPrincipalUserId(String principalUserId) {
        this.principalUserId = principalUserId;
        return this;
    }

    public String getPrincipalUsername() {
        return principalUsername;
    }

    public UserDelegationDto setPrincipalUsername(String principalUsername) {
        this.principalUsername = principalUsername;
        return this;
    }

    public String getPrincipalName() {
        return principalName;
    }

    public UserDelegationDto setPrincipalName(String principalName) {
        this.principalName = principalName;
        return this;
    }

    public boolean isPrincipalActive() {
        return principalActive;
    }

    public UserDelegationDto setPrincipalActive(boolean principalActive) {
        this.principalActive = principalActive;
        return this;
    }

    public String getDelegateUserId() {
        return delegateUserId;
    }

    public UserDelegationDto setDelegateUserId(String delegateUserId) {
        this.delegateUserId = delegateUserId;
        return this;
    }

    public String getDelegateUsername() {
        return delegateUsername;
    }

    public UserDelegationDto setDelegateUsername(String delegateUsername) {
        this.delegateUsername = delegateUsername;
        return this;
    }

    public String getDelegateName() {
        return delegateName;
    }

    public UserDelegationDto setDelegateName(String delegateName) {
        this.delegateName = delegateName;
        return this;
    }

    public boolean isDelegateActive() {
        return delegateActive;
    }

    public UserDelegationDto setDelegateActive(boolean delegateActive) {
        this.delegateActive = delegateActive;
        return this;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public UserDelegationDto setEnabled(boolean enabled) {
        this.enabled = enabled;
        return this;
    }

    public String getScope() {
        return UserDelegation.normalizeScope(scope);
    }

    public UserDelegationDto setScope(String scope) {
        this.scope = UserDelegation.normalizeScope(scope);
        return this;
    }

    public boolean isWorkflowScope() {
        return UserDelegation.SCOPE_WORKFLOW.equals(getScope());
    }

    public boolean isFullScope() {
        return UserDelegation.SCOPE_ALL.equals(getScope());
    }

    public List<RouteModelRef> getRouteModels() {
        return routeModels;
    }

    public UserDelegationDto setRouteModels(List<RouteModelRef> routeModels) {
        this.routeModels = routeModels != null ? routeModels : new ArrayList<>();
        return this;
    }

    public Set<String> getRouteModelIds() {
        Set<String> ids = new LinkedHashSet<>();
        for (RouteModelRef ref : routeModels) {
            if (ref != null && ref.getId() != null && !ref.getId().isEmpty()) {
                ids.add(ref.getId());
            }
        }
        return ids;
    }

    public int getActiveRouteModelCount() {
        int count = 0;
        for (RouteModelRef ref : routeModels) {
            if (ref != null && !ref.isDeleted()) {
                count++;
            }
        }
        return count;
    }

    public Long getStartTimestamp() {
        return startTimestamp;
    }

    public UserDelegationDto setStartTimestamp(Long startTimestamp) {
        this.startTimestamp = startTimestamp;
        return this;
    }

    public Long getEndTimestamp() {
        return endTimestamp;
    }

    public UserDelegationDto setEndTimestamp(Long endTimestamp) {
        this.endTimestamp = endTimestamp;
        return this;
    }

    public String getNote() {
        return note;
    }

    public UserDelegationDto setNote(String note) {
        this.note = note;
        return this;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public UserDelegationDto setCreatedBy(String createdBy) {
        this.createdBy = createdBy;
        return this;
    }

    public Long getCreateTimestamp() {
        return createTimestamp;
    }

    public UserDelegationDto setCreateTimestamp(Long createTimestamp) {
        this.createTimestamp = createTimestamp;
        return this;
    }

    public Long getUpdateTimestamp() {
        return updateTimestamp;
    }

    public UserDelegationDto setUpdateTimestamp(Long updateTimestamp) {
        this.updateTimestamp = updateTimestamp;
        return this;
    }

    /**
     * Computes effective status at the given reference time.
     * Returns DISABLED if toggle is off or either user is inactive, SCHEDULED if before start,
     * EXPIRED if after end, or ACTIVE otherwise.
     */
    public String computeStatus(Date now) {
        if (!enabled || !principalActive || !delegateActive) {
            return "DISABLED";
        }
        long nowMs = (now != null ? now : new Date()).getTime();
        if (startTimestamp != null && nowMs < startTimestamp) {
            return "SCHEDULED";
        }
        if (endTimestamp != null && nowMs > endTimestamp) {
            return "EXPIRED";
        }
        return "ACTIVE";
    }

    public boolean isActiveNow(Date now) {
        return "ACTIVE".equals(computeStatus(now));
    }
}

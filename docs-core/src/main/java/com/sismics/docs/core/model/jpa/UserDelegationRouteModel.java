package com.sismics.docs.core.model.jpa;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Join entity associating a workflow-scoped {@link UserDelegation} with an allowed {@link RouteModel}.
 */
@Entity
@Table(name = "T_USER_DELEGATION_ROUTE_MODEL")
public class UserDelegationRouteModel {
    @Id
    @Column(name = "UDR_ID_C", length = 36)
    private String id;

    @Column(name = "UDR_IDDELEGATION_C", nullable = false, length = 36)
    private String delegationId;

    @Column(name = "UDR_IDROUTEMODEL_C", nullable = false, length = 36)
    private String routeModelId;

    public String getId() {
        return id;
    }

    public UserDelegationRouteModel setId(String id) {
        this.id = id;
        return this;
    }

    public String getDelegationId() {
        return delegationId;
    }

    public UserDelegationRouteModel setDelegationId(String delegationId) {
        this.delegationId = delegationId;
        return this;
    }

    public String getRouteModelId() {
        return routeModelId;
    }

    public UserDelegationRouteModel setRouteModelId(String routeModelId) {
        this.routeModelId = routeModelId;
        return this;
    }
}

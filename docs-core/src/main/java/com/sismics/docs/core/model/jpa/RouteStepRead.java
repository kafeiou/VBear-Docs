package com.sismics.docs.core.model.jpa;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.Date;

/**
 * Per-user read receipt for an executed NOTIFY route step.
 * Created at trigger time to freeze the recipient denominator even if group membership changes later.
 */
@Entity
@Table(name = "T_ROUTE_STEP_READ")
public class RouteStepRead {
    @Id
    @Column(name = "RSR_ID_C", length = 36)
    private String id;

    @Column(name = "RSR_IDROUTESTEP_C", nullable = false, length = 36)
    private String routeStepId;

    @Column(name = "RSR_IDUSER_C", nullable = false, length = 36)
    private String userId;

    @Column(name = "RSR_READDATE_D")
    private Date readDate;

    public String getId() {
        return id;
    }

    public RouteStepRead setId(String id) {
        this.id = id;
        return this;
    }

    public String getRouteStepId() {
        return routeStepId;
    }

    public RouteStepRead setRouteStepId(String routeStepId) {
        this.routeStepId = routeStepId;
        return this;
    }

    public String getUserId() {
        return userId;
    }

    public RouteStepRead setUserId(String userId) {
        this.userId = userId;
        return this;
    }

    public Date getReadDate() {
        return readDate;
    }

    public RouteStepRead setReadDate(Date readDate) {
        this.readDate = readDate;
        return this;
    }
}

package com.sismics.docs.core.model.jpa;

import com.google.common.base.MoreObjects;
import com.sismics.docs.core.constant.RouteStepTransition;
import com.sismics.docs.core.constant.RouteStepType;

import jakarta.persistence.*;
import java.util.Date;

/**
 * Route step.
 * 
 * @author bgamard
 */
@Entity
@Table(name = "T_ROUTE_STEP")
public class RouteStep {
    /**
     * Route step ID.
     */
    @Id
    @Column(name = "RTP_ID_C", length = 36)
    private String id;

    /**
     * Route ID.
     */
    @Column(name = "RTP_IDROUTE_C", nullable = false, length = 36)
    private String routeId;

    /**
     * Name.
     */
    @Column(name = "RTP_NAME_C", nullable = false, length = 200)
    private String name;

    /**
     * Type.
     */
    @Column(name = "RTP_TYPE_C", nullable = false, length = 50)
    @Enumerated(EnumType.STRING)
    private RouteStepType type;

    /**
     * Transition.
     */
    @Column(name = "RTP_TRANSITION_C", length = 50)
    @Enumerated(EnumType.STRING)
    private RouteStepTransition transition;

    /**
     * Comment.
     */
    @Column(name = "RTP_COMMENT_C", length = 500)
    private String comment;

    /**
     * Transitions JSON data.
     */
    @Column(name = "RTP_TRANSITIONS_C", length = 2000)
    private String transitions;

    /**
     * Target ID (user or group).
     */
    @Column(name = "RTP_IDTARGET_C", nullable = false, length = 36)
    private String targetId;

    /**
     * Validator user ID.
     */
    @Column(name = "RTP_IDVALIDATORUSER_C", length = 36)
    private String validatorUserId;

    /**
     * Principal user ID on whose behalf the validator signed via user delegation (nullable).
     */
    @Column(name = "RTP_IDDELEGATEDFOR_C", length = 36)
    private String delegatedForUserId;

    /**
     * Order.
     */
    @Column(name = "RTP_ORDER_N", nullable = false)
    private Integer order;

    /**
     * Whether the step target is allowed to upload files during this step.
     */
    @Column(name = "RTP_ALLOWUPLOAD_B", nullable = false)
    private boolean allowUpload;

    /**
     * Whether at least one file is required before completing this step (except rejection).
     */
    @Column(name = "RTP_REQUIREUPLOAD_B", nullable = false)
    private boolean requireUpload;

    /**
     * Whether this step should automatically be skipped if its target user equals the previous step's actual validator.
     */
    @Column(name = "RTP_SKIPIFSAME_B", nullable = false)
    private boolean skipIfSameAsPrevious;

    /**
     * Whether this APPROVE step allows rejection (and returning to an earlier step or terminating).
     */
    @Column(name = "RTP_ALLOWREJECT_B", nullable = false)
    private boolean allowReject;

    /**
     * Whether the current pending assignee (user or group member) may transfer this step to another user or group.
     */
    @Column(name = "RTP_ALLOWREASSIGN_B", nullable = false)
    private boolean allowReassign;

    /**
     * Snapshotted step form fields JSON definition.
     */
    @Column(name = "RTP_FORMFIELDS_C", length = 1000000)
    private String formFields;

    /**
     * Submitted step form data JSON.
     */
    @Column(name = "RTP_FORMDATA_C", length = 1000000)
    private String formData;

    /**
     * JSON array of admin reassignment audit entries for this step.
     */
    @Column(name = "RTP_REASSIGNLOG_C", length = 4000)
    private String reassignLog;

    /**
     * Shared UUID for steps executing concurrently in a parallel countersign batch.
     */
    @Column(name = "RTP_PARALLELGROUP_C", length = 36)
    private String parallelGroup;

    /**
     * Parallel completion mode (ALL or ANY); null for sequential steps.
     */
    @Column(name = "RTP_PARALLELMODE_C", length = 16)
    private String parallelMode;

    /**
     * Snapshotted conditional routing rules and dynamic expansion config JSON.
     */
    @Column(name = "RTP_ROUTINGRULES_C", length = 8000)
    private String routingRules;

    /**
     * Creation date.
     */
    @Column(name = "RTP_CREATEDATE_D", nullable = false)
    private Date createDate;

    /**
     * End date.
     */
    @Column(name = "RTP_ENDDATE_D")
    private Date endDate;

    /**
     * Deletion date.
     */
    @Column(name = "RTP_DELETEDATE_D")
    private Date deleteDate;

    public String getId() {
        return id;
    }

    public RouteStep setId(String id) {
        this.id = id;
        return this;
    }

    public String getRouteId() {
        return routeId;
    }

    public RouteStep setRouteId(String routeId) {
        this.routeId = routeId;
        return this;
    }

    public String getName() {
        return name;
    }

    public RouteStep setName(String name) {
        this.name = name;
        return this;
    }

    public RouteStepType getType() {
        return type;
    }

    public RouteStep setType(RouteStepType type) {
        this.type = type;
        return this;
    }

    public RouteStepTransition getTransition() {
        return transition;
    }

    public RouteStep setTransition(RouteStepTransition transition) {
        this.transition = transition;
        return this;
    }

    public String getComment() {
        return comment;
    }

    public RouteStep setComment(String comment) {
        this.comment = comment;
        return this;
    }

    public String getTargetId() {
        return targetId;
    }

    public RouteStep setTargetId(String targetId) {
        this.targetId = targetId;
        return this;
    }

    public Integer getOrder() {
        return order;
    }

    public RouteStep setOrder(Integer order) {
        this.order = order;
        return this;
    }

    public String getValidatorUserId() {
        return validatorUserId;
    }

    public RouteStep setValidatorUserId(String validatorUserId) {
        this.validatorUserId = validatorUserId;
        return this;
    }

    public String getDelegatedForUserId() {
        return delegatedForUserId;
    }

    public RouteStep setDelegatedForUserId(String delegatedForUserId) {
        this.delegatedForUserId = delegatedForUserId;
        return this;
    }

    public Date getCreateDate() {
        return createDate;
    }

    public RouteStep setCreateDate(Date createDate) {
        this.createDate = createDate;
        return this;
    }

    public Date getEndDate() {
        return endDate;
    }

    public RouteStep setEndDate(Date endDate) {
        this.endDate = endDate;
        return this;
    }

    public Date getDeleteDate() {
        return deleteDate;
    }

    public RouteStep setDeleteDate(Date deleteDate) {
        this.deleteDate = deleteDate;
        return this;
    }

    public String getTransitions() {
        return transitions;
    }

    public RouteStep setTransitions(String transitions) {
        this.transitions = transitions;
        return this;
    }

    public boolean isAllowUpload() {
        return allowUpload;
    }

    public RouteStep setAllowUpload(boolean allowUpload) {
        this.allowUpload = allowUpload;
        return this;
    }

    public boolean isRequireUpload() {
        return requireUpload;
    }

    public RouteStep setRequireUpload(boolean requireUpload) {
        this.requireUpload = requireUpload;
        return this;
    }

    public boolean isSkipIfSameAsPrevious() {
        return skipIfSameAsPrevious;
    }

    public RouteStep setSkipIfSameAsPrevious(boolean skipIfSameAsPrevious) {
        this.skipIfSameAsPrevious = skipIfSameAsPrevious;
        return this;
    }

    public boolean isAllowReject() {
        return allowReject;
    }

    public RouteStep setAllowReject(boolean allowReject) {
        this.allowReject = allowReject;
        return this;
    }

    public boolean isAllowReassign() {
        return allowReassign;
    }

    public RouteStep setAllowReassign(boolean allowReassign) {
        this.allowReassign = allowReassign;
        return this;
    }

    public String getFormFields() {
        return formFields;
    }

    public RouteStep setFormFields(String formFields) {
        this.formFields = formFields;
        return this;
    }

    public String getFormData() {
        return formData;
    }

    public RouteStep setFormData(String formData) {
        this.formData = formData;
        return this;
    }

    public String getReassignLog() {
        return reassignLog;
    }

    public RouteStep setReassignLog(String reassignLog) {
        this.reassignLog = reassignLog;
        return this;
    }

    public String getParallelGroup() {
        return parallelGroup;
    }

    public RouteStep setParallelGroup(String parallelGroup) {
        this.parallelGroup = parallelGroup;
        return this;
    }

    public String getParallelMode() {
        return parallelMode;
    }

    public RouteStep setParallelMode(String parallelMode) {
        this.parallelMode = parallelMode;
        return this;
    }

    public String getRoutingRules() {
        return routingRules;
    }

    public RouteStep setRoutingRules(String routingRules) {
        this.routingRules = routingRules;
        return this;
    }

    @Override
    public String toString() {
        return MoreObjects.toStringHelper(this)
                .add("id", id)
                .add("routeId", routeId)
                .add("name", name)
                .add("type", type)
                .add("transition", transition)
                .add("comment", comment)
                .add("targetId", targetId)
                .add("order", order)
                .add("createDate", createDate)
                .add("endDate", endDate)
                .toString();
    }
}

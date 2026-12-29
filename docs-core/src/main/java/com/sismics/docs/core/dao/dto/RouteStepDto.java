package com.sismics.docs.core.dao.dto;

import com.sismics.docs.core.constant.RouteStepType;
import com.sismics.util.JsonUtil;

import jakarta.json.Json;
import jakarta.json.JsonObjectBuilder;

/**
 * Route step DTO.
 *
 * @author bgamard 
 */
public class RouteStepDto {
    /**
     * Route step ID.
     */
    private String id;

    /**
     * Name.
     */
    private String name;

    /**
     * Type.
     */
    private RouteStepType type;

    /**
     * Transition.
     */
    private String transition;

    /**
     * Comment.
     */
    private String comment;

    /**
     * Target ID (user or group).
     */
    private String targetId;

    /**
     * Target name.
     */
    private String targetName;

    /**
     * Target type.
     */
    private String targetType;

    /**
     * End date.
     */
    private Long endDateTimestamp;

    /**
     * Validator's username.
     */
    private String validatorUserName;

    /**
     * Principal username on whose behalf this step was signed via user delegation (nullable).
     */
    private String delegatedForUserName;

    /**
     * Principal display name on whose behalf this step was signed via user delegation (nullable).
     */
    private String delegatedForName;

    /**
     * Transitions data.
     */
    private String transitions;

    /**
     * Route ID.
     */
    private String routeId;

    /**
     * Whether the step target is allowed to upload files during this step.
     */
    private boolean allowUpload;

    /**
     * Whether at least one file is required before completing this step.
     */
    private boolean requireUpload;

    private boolean skipIfSameAsPrevious;

    private boolean allowReject;

    private boolean allowReassign;

    private int order;

    /**
     * Snapshotted step form fields JSON definition.
     */
    private String formFields;

    /**
     * Submitted step form data JSON.
     */
    private String formData;

    /**
     * Reassignment audit log JSON array.
     */
    private String reassignLog;

    /**
     * Shared UUID for steps executing concurrently in a parallel countersign batch.
     */
    private String parallelGroup;

    /**
     * Parallel completion mode (ALL or ANY); null for sequential steps.
     */
    private String parallelMode;

    /**
     * Snapshotted conditional routing rules and dynamic expansion config JSON.
     */
    private String routingRules;

    public String getId() {
        return id;
    }

    public RouteStepDto setId(String id) {
        this.id = id;
        return this;
    }

    public String getName() {
        return name;
    }

    public RouteStepDto setName(String name) {
        this.name = name;
        return this;
    }

    public RouteStepType getType() {
        return type;
    }

    public RouteStepDto setType(RouteStepType type) {
        this.type = type;
        return this;
    }

    public String getTransition() {
        return transition;
    }

    public RouteStepDto setTransition(String transition) {
        this.transition = transition;
        return this;
    }

    public String getComment() {
        return comment;
    }

    public RouteStepDto setComment(String comment) {
        this.comment = comment;
        return this;
    }

    public String getTargetId() {
        return targetId;
    }

    public RouteStepDto setTargetId(String targetId) {
        this.targetId = targetId;
        return this;
    }

    public String getTargetName() {
        return targetName;
    }

    public RouteStepDto setTargetName(String targetName) {
        this.targetName = targetName;
        return this;
    }

    public String getTargetType() {
        return targetType;
    }

    public RouteStepDto setTargetType(String targetType) {
        this.targetType = targetType;
        return this;
    }

    public Long getEndDateTimestamp() {
        return endDateTimestamp;
    }

    public RouteStepDto setEndDateTimestamp(Long endDateTimestamp) {
        this.endDateTimestamp = endDateTimestamp;
        return this;
    }

    public String getValidatorUserName() {
        return validatorUserName;
    }

    public RouteStepDto setValidatorUserName(String validatorUserName) {
        this.validatorUserName = validatorUserName;
        return this;
    }

    public String getDelegatedForUserName() {
        return delegatedForUserName;
    }

    public RouteStepDto setDelegatedForUserName(String delegatedForUserName) {
        this.delegatedForUserName = delegatedForUserName;
        return this;
    }

    public String getDelegatedForName() {
        return delegatedForName;
    }

    public RouteStepDto setDelegatedForName(String delegatedForName) {
        this.delegatedForName = delegatedForName;
        return this;
    }

    public String getRouteId() {
        return routeId;
    }

    public RouteStepDto setRouteId(String routeId) {
        this.routeId = routeId;
        return this;
    }

    public String getTransitions() {
        return transitions;
    }

    public RouteStepDto setTransitions(String transitions) {
        this.transitions = transitions;
        return this;
    }

    public boolean isAllowUpload() {
        return allowUpload;
    }

    public RouteStepDto setAllowUpload(boolean allowUpload) {
        this.allowUpload = allowUpload;
        return this;
    }

    public boolean isRequireUpload() {
        return requireUpload;
    }

    public RouteStepDto setRequireUpload(boolean requireUpload) {
        this.requireUpload = requireUpload;
        return this;
    }

    public boolean isSkipIfSameAsPrevious() {
        return skipIfSameAsPrevious;
    }

    public RouteStepDto setSkipIfSameAsPrevious(boolean skipIfSameAsPrevious) {
        this.skipIfSameAsPrevious = skipIfSameAsPrevious;
        return this;
    }

    public boolean isAllowReject() {
        return allowReject;
    }

    public RouteStepDto setAllowReject(boolean allowReject) {
        this.allowReject = allowReject;
        return this;
    }

    public boolean isAllowReassign() {
        return allowReassign;
    }

    public RouteStepDto setAllowReassign(boolean allowReassign) {
        this.allowReassign = allowReassign;
        return this;
    }

    public int getOrder() {
        return order;
    }

    public RouteStepDto setOrder(int order) {
        this.order = order;
        return this;
    }

    public String getFormFields() {
        return formFields;
    }

    public RouteStepDto setFormFields(String formFields) {
        this.formFields = formFields;
        return this;
    }

    public String getFormData() {
        return formData;
    }

    public RouteStepDto setFormData(String formData) {
        this.formData = formData;
        return this;
    }

    public String getReassignLog() {
        return reassignLog;
    }

    public RouteStepDto setReassignLog(String reassignLog) {
        this.reassignLog = reassignLog;
        return this;
    }

    public String getParallelGroup() {
        return parallelGroup;
    }

    public RouteStepDto setParallelGroup(String parallelGroup) {
        this.parallelGroup = parallelGroup;
        return this;
    }

    public String getParallelMode() {
        return parallelMode;
    }

    public RouteStepDto setParallelMode(String parallelMode) {
        this.parallelMode = parallelMode;
        return this;
    }

    public String getRoutingRules() {
        return routingRules;
    }

    public RouteStepDto setRoutingRules(String routingRules) {
        this.routingRules = routingRules;
        return this;
    }

    /**
     * Transform in JSON.
     *
     * @return JSON object builder
     */
    public JsonObjectBuilder toJson() {
        JsonObjectBuilder b = Json.createObjectBuilder()
                .add("id", JsonUtil.nullable(getId()))
                .add("name", getName())
                .add("type", getType().name())
                .add("comment", JsonUtil.nullable(getComment()))
                .add("end_date", JsonUtil.nullable(getEndDateTimestamp()))
                .add("validator_username", JsonUtil.nullable(getValidatorUserName()))
                .add("delegated_for_username", JsonUtil.nullable(getDelegatedForUserName()))
                .add("delegated_for_name", JsonUtil.nullable(getDelegatedForName()))
                .add("target", Json.createObjectBuilder()
                        .add("id", JsonUtil.nullable(getTargetId()))
                        .add("name", JsonUtil.nullable(getTargetName()))
                        .add("type", JsonUtil.nullable(getTargetType())))
                .add("transition", JsonUtil.nullable(getTransition()))
                .add("allow_upload", isAllowUpload())
                .add("require_upload", isRequireUpload())
                .add("skip_if_same_as_previous", isSkipIfSameAsPrevious())
                .add("allow_reject", isAllowReject())
                .add("allow_reassign", isAllowReassign())
                .add("order", getOrder())
                .add("parallel_group", JsonUtil.nullable(getParallelGroup()))
                .add("parallel_mode", JsonUtil.nullable(getParallelMode()))
                .add("has_dynamic_rules", getRoutingRules() != null && !getRoutingRules().trim().isEmpty());
        if (getFormFields() != null && !getFormFields().trim().isEmpty()) {
            try (jakarta.json.JsonReader r = Json.createReader(new java.io.StringReader(getFormFields()))) {
                b.add("form_fields", r.readArray());
            } catch (Exception ignored) {
                b.add("form_fields", Json.createArrayBuilder());
            }
        } else {
            b.add("form_fields", Json.createArrayBuilder());
        }
        if (getFormData() != null && !getFormData().trim().isEmpty()) {
            try (jakarta.json.JsonReader r = Json.createReader(new java.io.StringReader(getFormData()))) {
                b.add("form_data", r.readObject());
            } catch (Exception ignored) {
                b.add("form_data", Json.createObjectBuilder());
            }
        } else {
            b.add("form_data", Json.createObjectBuilder());
        }
        if (getReassignLog() != null && !getReassignLog().trim().isEmpty()) {
            try (jakarta.json.JsonReader r = Json.createReader(new java.io.StringReader(getReassignLog()))) {
                b.add("reassign_logs", r.readArray());
            } catch (Exception ignored) {
                b.add("reassign_logs", Json.createArrayBuilder());
            }
        } else {
            b.add("reassign_logs", Json.createArrayBuilder());
        }
        return b;
    }
}

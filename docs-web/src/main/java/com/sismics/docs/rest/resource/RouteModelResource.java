package com.sismics.docs.rest.resource;

import com.google.common.base.Strings;
import com.google.common.collect.Lists;
import com.sismics.docs.core.constant.*;
import com.sismics.docs.core.dao.AclDao;
import com.sismics.docs.core.dao.GroupDao;
import com.sismics.docs.core.dao.RouteModelDao;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.dao.criteria.RouteModelCriteria;
import com.sismics.docs.core.dao.dto.RouteModelDto;
import com.sismics.docs.core.model.jpa.Acl;
import com.sismics.docs.core.model.jpa.Group;
import com.sismics.docs.core.model.jpa.RouteModel;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.util.ActionUtil;
import com.sismics.docs.core.util.WorkflowFormUtil;
import com.sismics.docs.core.service.WorkflowDocxTemplateService;
import com.sismics.docs.core.util.jpa.SortCriteria;
import com.sismics.docs.rest.constant.BaseFunction;
import com.sismics.rest.exception.ClientException;
import com.sismics.rest.exception.ForbiddenClientException;
import com.sismics.rest.util.AclUtil;
import com.sismics.rest.util.ValidationUtil;
import org.glassfish.jersey.media.multipart.FormDataBodyPart;
import org.glassfish.jersey.media.multipart.FormDataParam;

import jakarta.json.*;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.StringReader;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Route model REST resources.
 * 
 * @author bgamard
 */
@Path("/routemodel")
public class RouteModelResource extends BaseResource {
    private static final java.util.regex.Pattern API_SLUG_PATTERN =
            java.util.regex.Pattern.compile("^[a-z0-9][a-z0-9\\-_]{1,63}$");

    @GET
    public Response list(
            @QueryParam("sort_column") Integer sortColumn,
            @QueryParam("asc") Boolean asc,
            @QueryParam("apiOnly") Boolean apiOnly,
            @QueryParam("initiator") String initiatorUsername) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        JsonArrayBuilder routeModels = Json.createArrayBuilder();
        SortCriteria sortCriteria = new SortCriteria(sortColumn, asc);

        RouteModelDao routeModelDao = new RouteModelDao();
        boolean isManager = canManageWorkflows();
        List<String> targetList = isManager ? null : getTargetIdList(null);
        if (isManager && !Strings.isNullOrEmpty(initiatorUsername)) {
            User targetUser = new UserDao().getActiveByUsername(initiatorUsername.trim());
            if (targetUser == null || targetUser.getDisableDate() != null || "guest".equalsIgnoreCase(targetUser.getUsername())) {
                throw new ClientException("UserNotFound", "Initiator user not found or disabled: " + initiatorUsername);
            }
            java.util.List<String> initiatorTargets = new java.util.ArrayList<>();
            initiatorTargets.add(targetUser.getId());
            List<com.sismics.docs.core.dao.dto.GroupDto> groups = new GroupDao().findByCriteria(
                    new com.sismics.docs.core.dao.criteria.GroupCriteria().setUserId(targetUser.getId()).setRecursive(true), null);
            for (com.sismics.docs.core.dao.dto.GroupDto g : groups) {
                initiatorTargets.add(g.getId());
            }
            targetList = initiatorTargets;
        }
        RouteModelCriteria criteria = new RouteModelCriteria()
                .setTargetIdList(targetList)
                .setApiOnly(Boolean.TRUE.equals(apiOnly));
        List<RouteModelDto> routeModelDtoList = routeModelDao.findByCriteria(criteria, sortCriteria);

        // Batch load READ ACLs (launch permissions) for workflow managers in a single query
        java.util.Map<String, java.util.List<JsonObject>> aclMap = new java.util.HashMap<>();
        if (isManager && !routeModelDtoList.isEmpty()) {
            @SuppressWarnings("unchecked")
            List<Object[]> aclRows = com.sismics.util.context.ThreadLocalContext.get().getEntityManager()
                    .createNativeQuery(
                            "select a.ACL_SOURCEID_C, 'GROUP', g.GRP_NAME_C, g.GRP_DISPLAYNAMES_C "
                            + "from T_ACL a join T_GROUP g on g.GRP_ID_C = a.ACL_TARGETID_C "
                            + "where a.ACL_DELETEDATE_D is null and a.ACL_TYPE_C = 'USER' and a.ACL_PERM_C = 'READ' "
                            + "and g.GRP_DELETEDATE_D is null "
                            + "union all "
                            + "select a.ACL_SOURCEID_C, 'USER', u.USE_USERNAME_C, u.USE_NAME_C "
                            + "from T_ACL a join T_USER u on u.USE_ID_C = a.ACL_TARGETID_C "
                            + "where a.ACL_DELETEDATE_D is null and a.ACL_TYPE_C = 'USER' and a.ACL_PERM_C = 'READ' "
                            + "and u.USE_DELETEDATE_D is null and u.USE_DISABLEDATE_D is null and u.USE_USERNAME_C <> 'guest'")
                    .getResultList();
            java.util.Map<String, java.util.Set<String>> seenKeys = new java.util.HashMap<>();
            for (Object[] row : aclRows) {
                String srcId = (String) row[0];
                String tType = (String) row[1];
                String tName = (String) row[2];
                String extra = (String) row[3];
                String dedupKey = tType + ":" + tName;
                if (!seenKeys.computeIfAbsent(srcId, k -> new java.util.HashSet<>()).add(dedupKey)) {
                    continue;
                }
                JsonObjectBuilder ab = Json.createObjectBuilder()
                        .add("type", tType)
                        .add("name", tName);
                if ("GROUP".equals(tType)) {
                    ab.add("display_names", parseJsonObjectOrEmpty(extra));
                } else {
                    ab.add("display_name", Strings.nullToEmpty(extra));
                }
                aclMap.computeIfAbsent(srcId, k -> new java.util.ArrayList<>()).add(ab.build());
            }
        }

        java.util.Map<String, Long> delegationCountMap = java.util.Collections.emptyMap();
        if (isManager && !routeModelDtoList.isEmpty()) {
            java.util.List<String> modelIds = new java.util.ArrayList<>(routeModelDtoList.size());
            for (RouteModelDto rm : routeModelDtoList) {
                modelIds.add(rm.getId());
            }
            delegationCountMap = new com.sismics.docs.core.dao.UserDelegationDao().countDelegationsByRouteModelIds(modelIds);
        }

        for (RouteModelDto routeModelDto : routeModelDtoList) {
            JsonObjectBuilder mb = Json.createObjectBuilder()
                    .add("id", routeModelDto.getId())
                    .add("name", routeModelDto.getName())
                    .add("category", Strings.nullToEmpty(routeModelDto.getCategory()))
                    .add("header", Strings.nullToEmpty(routeModelDto.getHeader()))
                    .add("footer", Strings.nullToEmpty(routeModelDto.getFooter()))
                    .add("version", routeModelDto.getVersion())
                    .add("create_date", routeModelDto.getCreateTimestamp())
                    .add("uses_department_manager", routeModelDto.isUsesDepartmentManager())
                    .add("require_files", routeModelDto.isRequireFiles())
                    .add("api_enabled", routeModelDto.isApiEnabled())
                    .add("api_slug", Strings.nullToEmpty(routeModelDto.getApiSlug()))
                    .add("webhook_configured", !Strings.isNullOrEmpty(routeModelDto.getWebhookUrl()))
                    .add("webhook_api_only", routeModelDto.isWebhookApiOnly())
                    .add("docx_template_id", Strings.nullToEmpty(routeModelDto.getDocxTemplateId()))
                    .add("docx_template_name", Strings.nullToEmpty(routeModelDto.getDocxTemplateName()))
                    .add("docx_append_history", routeModelDto.isDocxAppendHistory())
                    .add("form_fields", WorkflowFormUtil.parseArrayOrEmpty(routeModelDto.getFormFields()));
            if (isManager) {
                JsonArrayBuilder aclsArr = Json.createArrayBuilder();
                for (JsonObject ao : aclMap.getOrDefault(routeModelDto.getId(), java.util.Collections.emptyList())) {
                    aclsArr.add(ao);
                }
                mb.add("acls", aclsArr);
                mb.add("delegation_count", delegationCountMap.getOrDefault(routeModelDto.getId(), 0L));
            }
            routeModels.add(mb);
        }

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("routemodels", routeModels);
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Add a route model.
     *
     * @api {put} /routemodel Add a route model
     * @apiName PutRouteModel
     * @apiGroup RouteModel
     * @apiParam {String} name Route model name
     * @apiParam {String} steps Steps data in JSON
     * @apiSuccess {String} id Route model ID
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @PUT
    public Response add(@FormParam("name") String name,
                        @FormParam("category") String category,
                        @FormParam("header") String header,
                        @FormParam("footer") String footer,
                        @FormParam("steps") String steps,
                        @FormParam("form_fields") String formFields,
                        @FormParam("require_files") Boolean requireFiles,
                        @FormParam("api_enabled") Boolean apiEnabled,
                        @FormParam("api_slug") String apiSlug,
                        @FormParam("webhook_url") String webhookUrl,
                        @FormParam("webhook_secret") String webhookSecret,
                        @FormParam("webhook_events") String webhookEvents,
                        @FormParam("webhook_api_only") Boolean webhookApiOnly,
                        @FormParam("docx_append_history") Boolean docxAppendHistory,
                        @FormParam("builtin_docx_folder") String builtinDocxFolder,
                        @FormParam("builtin_docx_locale") String builtinDocxLocale) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkWorkflowManager();

        // Validate input
        name = ValidationUtil.validateLength(name, "name", 1, 50, false);
        category = normalizeCategory(category);
        header = normalizeHeaderFooter(header, "header");
        footer = normalizeHeaderFooter(footer, "footer");
        steps = ValidationUtil.validateLength(steps, "steps", 1, 5000, false);
        String normalizedFormFields;
        try {
            normalizedFormFields = WorkflowFormUtil.validateAndNormalizeFieldsJson(formFields);
        } catch (IllegalArgumentException e) {
            throw new ClientException("ValidationError", e.getMessage());
        }
        validateRouteModelSteps(steps, normalizedFormFields);

        // Create the route model
        RouteModelDao routeModelDao = new RouteModelDao();
        String normalizedSlug = normalizeAndValidateApiSlug(apiSlug, null, routeModelDao);
        String normalizedWebhookUrl = normalizeAndValidateWebhookUrl(webhookUrl);
        String normalizedWebhookSecret = normalizeWebhookSecret(webhookSecret);
        String normalizedWebhookEvents = com.sismics.docs.core.service.WebhookDeliveryService.normalizeEvents(webhookEvents);
        String attachedTemplateId = null;
        String attachedTemplateName = null;
        if (!Strings.isNullOrEmpty(builtinDocxFolder)
                && com.sismics.docs.core.util.BuiltInWorkflowTemplateLoader.TEMPLATE_FOLDERS.contains(builtinDocxFolder.trim())) {
            try {
                String normLoc = com.sismics.docs.core.util.BuiltInWorkflowTemplateLoader.normalizeLocale(builtinDocxLocale);
                JsonObject tpl = com.sismics.docs.core.util.BuiltInWorkflowTemplateLoader.loadTemplate(builtinDocxFolder.trim(), normLoc);
                String[] docxInfo = com.sismics.docs.core.util.BuiltInWorkflowTemplateLoader.saveBuiltInDocxTemplate(
                        builtinDocxFolder.trim(), normLoc, tpl);
                attachedTemplateId = docxInfo[0];
                attachedTemplateName = docxInfo[1];
            } catch (Exception ignored) {
            }
        }
        String id = routeModelDao.create(new RouteModel()
                .setName(name)
                .setCategory(category)
                .setHeader(header)
                .setFooter(footer)
                .setSteps(steps)
                .setFormFields(normalizedFormFields)
                .setRequireFiles(Boolean.TRUE.equals(requireFiles))
                .setApiEnabled(Boolean.TRUE.equals(apiEnabled))
                .setApiSlug(normalizedSlug)
                .setWebhookUrl(normalizedWebhookUrl)
                .setWebhookSecret(normalizedWebhookSecret)
                .setWebhookEvents(normalizedWebhookEvents)
                .setWebhookApiOnly(Boolean.TRUE.equals(webhookApiOnly))
                .setDocxTemplateId(attachedTemplateId)
                .setDocxTemplateName(attachedTemplateName)
                .setDocxAppendHistory(docxAppendHistory == null || docxAppendHistory), principal.getId());

        // Create read ACL
        AclDao aclDao = new AclDao();
        Acl acl = new Acl();
        acl.setPerm(PermType.READ);
        acl.setType(AclType.USER);
        acl.setSourceId(id);
        acl.setTargetId(principal.getId());
        aclDao.create(acl, principal.getId());

        // Create write ACL
        acl = new Acl();
        acl.setPerm(PermType.WRITE);
        acl.setType(AclType.USER);
        acl.setSourceId(id);
        acl.setTargetId(principal.getId());
        aclDao.create(acl, principal.getId());

        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("id", id);
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Validate route model steps.
     *
     * @param steps Route model steps data
     */
    private void validateRouteModelSteps(String steps, String normalizedFormFields) {
        UserDao userDao = new UserDao();
        GroupDao groupDao = new GroupDao();
        java.util.Set<String> userPickerFieldKeys = new java.util.HashSet<>();
        java.util.Set<String> targetPickerFieldKeys = new java.util.HashSet<>();
        java.util.Set<String> dateRangeFieldKeys = new java.util.HashSet<>();
        JsonArray initFieldsArr = WorkflowFormUtil.parseArrayOrEmpty(normalizedFormFields);
        for (int fi = 0; fi < initFieldsArr.size(); fi++) {
            JsonObject f = initFieldsArr.getJsonObject(fi);
            String fType = f.getString("type", "");
            if ("USER_PICKER".equals(fType)) {
                userPickerFieldKeys.add(f.getString("key", ""));
            } else if ("TARGET_PICKER".equals(fType)) {
                targetPickerFieldKeys.add(f.getString("key", ""));
            } else if ("DATE_RANGE".equals(fType) || "DATETIME_RANGE".equals(fType)) {
                dateRangeFieldKeys.add(f.getString("key", ""));
            }
        }

        try (JsonReader reader = Json.createReader(new StringReader(steps))) {
            JsonArray stepsJson = reader.readArray();
            if (stepsJson.isEmpty()) {
                throw new ClientException("ValidationError", "At least one step is required");
            }
            int signingStepCount = 0;
            for (int i = 0; i < stepsJson.size(); i++) {
                JsonObject step = stepsJson.getJsonObject(i);
                for (String key : step.keySet()) {
                    if (!"name".equals(key) && !"type".equals(key) && !"target".equals(key)
                            && !"transitions".equals(key) && !"allow_upload".equals(key)
                            && !"require_upload".equals(key) && !"skip_if_same_as_previous".equals(key)
                            && !"allow_reject".equals(key) && !"allow_reassign".equals(key)
                            && !"skip_if_unassigned".equals(key)
                            && !"form_fields".equals(key)
                            && !"step_condition".equals(key)
                            && !"target_rules".equals(key)
                            && !"multi_mode".equals(key)
                            && !"parallel_mode".equals(key)
                            && !"group_expand_mode".equals(key)
                            && !"delegation_config".equals(key)) {
                        throw new ClientException("ValidationError", "Steps data not valid");
                    }
                }
                if (!step.containsKey("name") || !step.containsKey("type")
                        || !step.containsKey("target") || !step.containsKey("transitions")) {
                    throw new ClientException("ValidationError", "Steps data not valid");
                }
                if (step.containsKey("form_fields") && !step.isNull("form_fields")) {
                    if (step.get("form_fields").getValueType() != JsonValue.ValueType.ARRAY) {
                        throw new ClientException("ValidationError", "step.form_fields must be a JSON array");
                    }
                    try {
                        WorkflowFormUtil.validateAndNormalizeFieldsArray(step.getJsonArray("form_fields"));
                    } catch (IllegalArgumentException e) {
                        throw new ClientException("ValidationError", e.getMessage());
                    }
                }
                boolean allowUpload = false;
                boolean requireUpload = false;
                if (step.containsKey("allow_upload")) {
                    JsonValue val = step.get("allow_upload");
                    if (val.getValueType() != JsonValue.ValueType.TRUE && val.getValueType() != JsonValue.ValueType.FALSE) {
                        throw new ClientException("ValidationError", "step.allow_upload must be a boolean");
                    }
                    allowUpload = step.getBoolean("allow_upload");
                }
                if (step.containsKey("require_upload")) {
                    JsonValue val = step.get("require_upload");
                    if (val.getValueType() != JsonValue.ValueType.TRUE && val.getValueType() != JsonValue.ValueType.FALSE) {
                        throw new ClientException("ValidationError", "step.require_upload must be a boolean");
                    }
                    requireUpload = step.getBoolean("require_upload");
                }
                if (requireUpload && !allowUpload) {
                    throw new ClientException("ValidationError", "require_upload requires allow_upload to be enabled");
                }
                if (step.containsKey("skip_if_same_as_previous")) {
                    JsonValue val = step.get("skip_if_same_as_previous");
                    if (val.getValueType() != JsonValue.ValueType.TRUE && val.getValueType() != JsonValue.ValueType.FALSE) {
                        throw new ClientException("ValidationError", "step.skip_if_same_as_previous must be a boolean");
                    }
                }
                if (step.containsKey("skip_if_unassigned")) {
                    JsonValue val = step.get("skip_if_unassigned");
                    if (val.getValueType() != JsonValue.ValueType.TRUE && val.getValueType() != JsonValue.ValueType.FALSE) {
                        throw new ClientException("ValidationError", "step.skip_if_unassigned must be a boolean");
                    }
                }
                Boolean allowRejectVal = null;
                if (step.containsKey("allow_reject")) {
                    JsonValue val = step.get("allow_reject");
                    if (val.getValueType() != JsonValue.ValueType.TRUE && val.getValueType() != JsonValue.ValueType.FALSE) {
                        throw new ClientException("ValidationError", "step.allow_reject must be a boolean");
                    }
                    allowRejectVal = step.getBoolean("allow_reject");
                }
                if (step.containsKey("allow_reassign")) {
                    JsonValue val = step.get("allow_reassign");
                    if (val.getValueType() != JsonValue.ValueType.TRUE && val.getValueType() != JsonValue.ValueType.FALSE) {
                        throw new ClientException("ValidationError", "step.allow_reassign must be a boolean");
                    }
                }

                // Name
                ValidationUtil.validateLength(step.getString("name"), "step.name", 1, 200, false);

                // Type
                String typeStr = step.getString("type");
                RouteStepType type;
                try {
                    type = RouteStepType.valueOf(typeStr);
                } catch (IllegalArgumentException e) {
                    throw new ClientException("ValidationError", typeStr + "is not a valid route step type");
                }

                // Target
                JsonObject target = step.getJsonObject("target");
                if (type != RouteStepType.ACTIVATE_DELEGATION) {
                    validateStepTargetObject(target, userPickerFieldKeys, targetPickerFieldKeys, userDao, groupDao);
                    validateMultiTargetOptions(step);
                }

                // Conditional step_condition & target_rules
                if (step.containsKey("step_condition") && !step.isNull("step_condition")) {
                    if (step.get("step_condition").getValueType() != JsonValue.ValueType.OBJECT) {
                        throw new ClientException("ValidationError", "step.step_condition must be a JSON object");
                    }
                    try {
                        com.sismics.docs.core.util.WorkflowRoutingRuleEvaluator.validateAndNormalizeConditionGroup(step.getJsonObject("step_condition"));
                    } catch (IllegalArgumentException e) {
                        throw new ClientException("ValidationError", e.getMessage());
                    }
                }
                if (step.containsKey("target_rules") && !step.isNull("target_rules")) {
                    if (step.get("target_rules").getValueType() != JsonValue.ValueType.ARRAY) {
                        throw new ClientException("ValidationError", "step.target_rules must be a JSON array");
                    }
                    JsonArray rulesArr = step.getJsonArray("target_rules");
                    if (rulesArr.size() > 20) {
                        throw new ClientException("ValidationError", "step.target_rules cannot exceed 20 rules");
                    }
                    for (int ri = 0; ri < rulesArr.size(); ri++) {
                        if (rulesArr.get(ri).getValueType() != JsonValue.ValueType.OBJECT) {
                            throw new ClientException("ValidationError", "Each target rule must be a JSON object");
                        }
                        JsonObject rule = rulesArr.getJsonObject(ri);
                        if (!rule.containsKey("condition") || rule.isNull("condition")
                                || rule.get("condition").getValueType() != JsonValue.ValueType.OBJECT) {
                            throw new ClientException("ValidationError", "Each target rule must define a condition");
                        }
                        try {
                            JsonObject normCond = com.sismics.docs.core.util.WorkflowRoutingRuleEvaluator.validateAndNormalizeConditionGroup(rule.getJsonObject("condition"));
                            if (normCond == null) {
                                throw new ClientException("ValidationError", "Each target rule condition must have at least one clause");
                            }
                        } catch (IllegalArgumentException e) {
                            throw new ClientException("ValidationError", e.getMessage());
                        }
                        if (!rule.containsKey("target") || rule.isNull("target")
                                || rule.get("target").getValueType() != JsonValue.ValueType.OBJECT) {
                            throw new ClientException("ValidationError", "Each target rule must define a target");
                        }
                        validateStepTargetObject(rule.getJsonObject("target"), userPickerFieldKeys, targetPickerFieldKeys, userDao, groupDao);
                        validateMultiTargetOptions(rule);
                    }
                }

                // Register this step's own USER_PICKER / TARGET_PICKER / DATE_RANGE / DATETIME_RANGE keys so subsequent steps may reference them
                if (step.containsKey("form_fields") && !step.isNull("form_fields") && step.get("form_fields").getValueType() == JsonValue.ValueType.ARRAY) {
                    JsonArray stepFf = step.getJsonArray("form_fields");
                    for (int sfi = 0; sfi < stepFf.size(); sfi++) {
                        JsonObject sf = stepFf.getJsonObject(sfi);
                        String sfType = sf.getString("type", "");
                        if ("USER_PICKER".equals(sfType)) {
                            userPickerFieldKeys.add(sf.getString("key", ""));
                        } else if ("TARGET_PICKER".equals(sfType)) {
                            targetPickerFieldKeys.add(sf.getString("key", ""));
                        } else if ("DATE_RANGE".equals(sfType) || "DATETIME_RANGE".equals(sfType)) {
                            dateRangeFieldKeys.add(sf.getString("key", ""));
                        }
                    }
                }

                // Transitions
                List<RouteStepTransition> transitionsNames = Lists.newArrayList();
                JsonArray transitions = step.getJsonArray("transitions");
                if (type == RouteStepType.ACTIVATE_DELEGATION) {
                    if (signingStepCount == 0) {
                        throw new ClientException("ValidationError", "ACTIVATE_DELEGATION steps must be placed after at least one APPROVE or VALIDATE step");
                    }
                    if (Boolean.TRUE.equals(allowRejectVal)) {
                        throw new ClientException("ValidationError", "ACTIVATE_DELEGATION steps cannot enable allow_reject");
                    }
                    if (requireUpload || allowUpload) {
                        throw new ClientException("ValidationError", "ACTIVATE_DELEGATION steps cannot enable file upload");
                    }
                    if (step.containsKey("form_fields") && !step.isNull("form_fields")
                            && step.get("form_fields").getValueType() == JsonValue.ValueType.ARRAY
                            && !step.getJsonArray("form_fields").isEmpty()) {
                        throw new ClientException("ValidationError", "ACTIVATE_DELEGATION steps cannot define form_fields");
                    }
                    if (step.containsKey("target_rules") && !step.isNull("target_rules")
                            && step.get("target_rules").getValueType() == JsonValue.ValueType.ARRAY
                            && !step.getJsonArray("target_rules").isEmpty()) {
                        throw new ClientException("ValidationError", "ACTIVATE_DELEGATION steps cannot define target_rules");
                    }
                    if ("FORM_TARGETS".equals(target.getString("type", ""))) {
                        throw new ClientException("ValidationError", "ACTIVATE_DELEGATION steps cannot be placed in a parallel countersign group");
                    }
                    if (!step.containsKey("delegation_config") || step.isNull("delegation_config")
                            || step.get("delegation_config").getValueType() != JsonValue.ValueType.OBJECT) {
                        throw new ClientException("ValidationError", "ACTIVATE_DELEGATION step requires delegation_config");
                    }
                    JsonObject delCfg = step.getJsonObject("delegation_config");
                    String dateRangeField = delCfg.containsKey("date_range_field") && !delCfg.isNull("date_range_field")
                            ? delCfg.getString("date_range_field", "").trim() : "";
                    if (dateRangeField.isEmpty() || !dateRangeFieldKeys.contains(dateRangeField)) {
                        throw new ClientException("ValidationError", "ACTIVATE_DELEGATION step must bind a valid DATE_RANGE or DATETIME_RANGE field from initiation or prior steps");
                    }
                    String delegateUserField = delCfg.containsKey("delegate_user_field") && !delCfg.isNull("delegate_user_field")
                            ? delCfg.getString("delegate_user_field", "").trim() : "";
                    if (!delegateUserField.isEmpty() && !userPickerFieldKeys.contains(delegateUserField)) {
                        throw new ClientException("ValidationError", "ACTIVATE_DELEGATION delegate_user_field must reference a valid USER_PICKER field from initiation or prior steps");
                    }
                    if (transitions.size() > 1) {
                        throw new ClientException("ValidationError", "ACTIVATE_DELEGATION steps may have at most one transition");
                    }
                    transitionsNames.add(RouteStepTransition.ACTIVATED);
                } else if (type == RouteStepType.NOTIFY) {
                    if (Boolean.TRUE.equals(allowRejectVal)) {
                        throw new ClientException("ValidationError", "NOTIFY steps cannot enable allow_reject");
                    }
                    if (requireUpload) {
                        throw new ClientException("ValidationError", "NOTIFY steps cannot enable require_upload");
                    }
                    if (step.containsKey("form_fields") && !step.isNull("form_fields")
                            && step.get("form_fields").getValueType() == JsonValue.ValueType.ARRAY
                            && !step.getJsonArray("form_fields").isEmpty()) {
                        throw new ClientException("ValidationError", "NOTIFY steps cannot define form_fields");
                    }
                    if (transitions.size() > 1) {
                        throw new ClientException("ValidationError", "NOTIFY steps may have at most one transition");
                    }
                    transitionsNames.add(RouteStepTransition.NOTIFIED);
                } else if (type == RouteStepType.VALIDATE) {
                    signingStepCount++;
                    if (Boolean.TRUE.equals(allowRejectVal)) {
                        throw new ClientException("ValidationError", "Only APPROVE steps may enable allow_reject");
                    }
                    if (transitions.size() != 1) {
                        throw new ClientException("ValidationError", "VALIDATE steps should have one transition");
                    }
                    transitionsNames.add(RouteStepTransition.VALIDATED);
                } else if (type == RouteStepType.APPROVE) {
                    signingStepCount++;
                    boolean effectiveAllowReject = allowRejectVal == null || allowRejectVal;
                    if (effectiveAllowReject) {
                        if (transitions.size() != 2) {
                            throw new ClientException("ValidationError", "APPROVE steps should have two transition");
                        }
                        transitionsNames.add(RouteStepTransition.APPROVED);
                        transitionsNames.add(RouteStepTransition.REJECTED);
                    } else {
                        if (transitions.size() != 1 && transitions.size() != 2) {
                            throw new ClientException("ValidationError", "APPROVE steps should have one or two transitions");
                        }
                        transitionsNames.add(RouteStepTransition.APPROVED);
                        transitionsNames.add(RouteStepTransition.REJECTED);
                    }
                }

                for (int j = 0; j < transitions.size(); j++) {
                    // Transition
                    JsonObject transition = transitions.getJsonObject(j);
                    if (transition.size() != 2) {
                        throw new ClientException("ValidationError", "Transition data is not valid");
                    }

                    // Transition name
                    String routeStepTransitionStr = transition.getString("name");
                    ValidationUtil.validateRequired(routeStepTransitionStr, "step.transitions.name");
                    RouteStepTransition routeStepTransition;
                    try {
                        routeStepTransition = RouteStepTransition.valueOf(routeStepTransitionStr);
                    } catch (IllegalArgumentException e) {
                        throw new ClientException("ValidationError", routeStepTransitionStr + " is not a valid route step transition type");
                    }
                    if (!transitionsNames.contains(routeStepTransition)) {
                        throw new ClientException("ValidationError", routeStepTransitionStr + " is not allowed for this step type");
                    }

                    // Actions
                    JsonArray actions = transition.getJsonArray("actions");
                    for (int k = 0; k < actions.size(); k++) {
                        JsonObject action = actions.getJsonObject(k);

                        // Action type
                        String actionTypeStr = action.getString("type");
                        ActionType actionType;
                        ValidationUtil.validateRequired(routeStepTransitionStr, "step.transitions.actions.type");
                        try {
                            actionType = ActionType.valueOf(actionTypeStr);
                        } catch (IllegalArgumentException e) {
                            throw new ClientException("ValidationError", actionTypeStr + " is not a valid action type");
                        }

                        // Validate action
                        try {
                            ActionUtil.validateAction(actionType, action);
                        } catch (Exception e) {
                            throw new ClientException("ValidationError", e.getMessage());
                        }
                    }
                }
            }
            if (signingStepCount == 0) {
                throw new ClientException("ValidationError", "Workflow must contain at least one APPROVE or VALIDATE step");
            }
        } catch (JsonException e) {
            throw new ClientException("ValidationError", "Steps data not valid");
        }
    }

    private String normalizeCategory(String category) {
        if (category == null) {
            return null;
        }
        String trimmed = category.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return ValidationUtil.validateLength(trimmed, "category", 1, 100, false);
    }

    private String normalizeHeaderFooter(String text, String fieldName) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return ValidationUtil.validateLength(trimmed, fieldName, 1, 500, false);
    }

    /**
     * Update a route model.
     *
     * @api {post} /routemodel/:id Update a route model
     * @apiName PostRouteModel
     * @apiGroup RouteModel
     * @apiParam {String} name Route model name
     * @apiParam {String} steps Steps data in JSON
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiError (client) NotFound Route model not found
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    private String normalizeAndValidateApiSlug(String rawSlug, String excludeId, RouteModelDao routeModelDao) {
        if (rawSlug == null) {
            return null;
        }
        String trimmed = rawSlug.trim().toLowerCase(java.util.Locale.ROOT);
        if (trimmed.isEmpty()) {
            return null;
        }
        if (!API_SLUG_PATTERN.matcher(trimmed).matches()) {
            throw new ClientException("ValidationError", "API slug must be 2-64 lowercase letters, digits, '-' or '_' starting with a letter/digit");
        }
        if (routeModelDao.isApiSlugInUse(trimmed, excludeId)) {
            throw new ClientException("ValidationError", "API slug is already in use: " + trimmed);
        }
        return trimmed;
    }

    @POST
    @Path("{id: [a-z0-9\\-]+}")
    public Response update(@PathParam("id") String id,
                           @FormParam("name") String name,
                           @FormParam("category") String category,
                           @FormParam("header") String header,
                           @FormParam("footer") String footer,
                           @FormParam("steps") String steps,
                           @FormParam("form_fields") String formFields,
                           @FormParam("require_files") Boolean requireFiles,
                           @FormParam("api_enabled") Boolean apiEnabled,
                           @FormParam("api_slug") String apiSlug,
                           @FormParam("webhook_url") String webhookUrl,
                           @FormParam("webhook_secret") String webhookSecret,
                           @FormParam("webhook_events") String webhookEvents,
                           @FormParam("webhook_api_only") Boolean webhookApiOnly,
                           @FormParam("docx_append_history") Boolean docxAppendHistory) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkWorkflowManager();

        // Validate input
        name = ValidationUtil.validateLength(name, "name", 1, 50, false);
        category = normalizeCategory(category);
        header = normalizeHeaderFooter(header, "header");
        footer = normalizeHeaderFooter(footer, "footer");
        steps = ValidationUtil.validateLength(steps, "steps", 1, 5000, false);
        String normalizedFormFields;
        try {
            normalizedFormFields = WorkflowFormUtil.validateAndNormalizeFieldsJson(formFields);
        } catch (IllegalArgumentException e) {
            throw new ClientException("ValidationError", e.getMessage());
        }
        validateRouteModelSteps(steps, normalizedFormFields);

        // Get the route model
        RouteModelDao routeModelDao = new RouteModelDao();
        RouteModel routeModel = routeModelDao.getActiveById(id);
        if (routeModel == null) {
            throw new NotFoundException();
        }

        String normalizedSlug = apiSlug != null
                ? normalizeAndValidateApiSlug(apiSlug, id, routeModelDao)
                : routeModel.getApiSlug();
        boolean effectiveApiEnabled = apiEnabled != null ? apiEnabled : routeModel.isApiEnabled();
        String effectiveWebhookUrl = webhookUrl != null
                ? normalizeAndValidateWebhookUrl(webhookUrl)
                : routeModel.getWebhookUrl();
        String effectiveWebhookSecret = webhookSecret != null
                ? normalizeWebhookSecret(webhookSecret)
                : routeModel.getWebhookSecret();
        String effectiveWebhookEvents = webhookEvents != null
                ? com.sismics.docs.core.service.WebhookDeliveryService.normalizeEvents(webhookEvents)
                : routeModel.getWebhookEvents();
        boolean effectiveWebhookApiOnly = webhookApiOnly != null ? webhookApiOnly : routeModel.isWebhookApiOnly();
        boolean effectiveDocxAppendHistory = docxAppendHistory != null ? docxAppendHistory : routeModel.isDocxAppendHistory();

        // Update the route model
        RouteModel updated = routeModelDao.update(routeModel.setName(name)
                .setCategory(category)
                .setHeader(header)
                .setFooter(footer)
                .setSteps(steps)
                .setFormFields(normalizedFormFields)
                .setRequireFiles(Boolean.TRUE.equals(requireFiles))
                .setApiEnabled(effectiveApiEnabled)
                .setApiSlug(normalizedSlug)
                .setWebhookUrl(effectiveWebhookUrl)
                .setWebhookSecret(effectiveWebhookSecret)
                .setWebhookEvents(effectiveWebhookEvents)
                .setWebhookApiOnly(effectiveWebhookApiOnly)
                .setDocxAppendHistory(effectiveDocxAppendHistory), principal.getId());

        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok")
                .add("version", updated.getVersion());
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Delete a route model.
     *
     * @api {delete} /routemodel/:id Delete a route model
     * @apiName DeleteRouteModel
     * @apiGroup RouteModel
     * @apiParam {String} id Route model ID
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) NotFound Route model not found
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @DELETE
    @Path("{id: [a-z0-9\\-]+}")
    public Response delete(@PathParam("id") String id) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkWorkflowManager();

        // Get the route model
        RouteModelDao routeModelDao = new RouteModelDao();
        RouteModel routeModel = routeModelDao.getActiveById(id);
        if (routeModel == null) {
            throw new NotFoundException();
        }

        // Delete the route model
        routeModelDao.delete(routeModel.getId(), principal.getId());

        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Returns the number of workflow-scoped delegations referencing this route model (for pre-delete warnings).
     */
    @GET
    @Path("{id: [a-z0-9\\-]+}/delegation_count")
    public Response getDelegationCount(@PathParam("id") String id) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkWorkflowManager();

        RouteModel routeModel = new RouteModelDao().getActiveById(id);
        if (routeModel == null) {
            throw new NotFoundException();
        }
        long count = new com.sismics.docs.core.dao.UserDelegationDao().countDelegationsByRouteModelId(routeModel.getId());
        return Response.ok().entity(Json.createObjectBuilder()
                .add("id", routeModel.getId())
                .add("delegation_count", count)
                .build()).build();
    }

    /**
     * Get a route model.
     *
     * @api {get} /routemodel/:id Get a route model
     * @apiName GetRouteModel
     * @apiGroup RouteModel
     * @apiParam {String} id Route model ID
     * @apiSuccess {String} id Route model ID
     * @apiSuccess {String} name Route model name
     * @apiSuccess {String} create_date Create date (timestamp)
     * @apiSuccess {String} steps Steps data in JSON
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) NotFound Route model not found
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @param id RouteModel name
     * @return Response
     */
    @GET
    @Path("{id: [a-z0-9\\-]+}")
    public Response get(@PathParam("id") String id) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkWorkflowManager();

        // Get the route model
        RouteModelDao routeModelDao = new RouteModelDao();
        RouteModel routeModel = routeModelDao.getActiveById(id);
        if (routeModel == null) {
            throw new NotFoundException();
        }

        // Build the response
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("id", routeModel.getId())
                .add("name", routeModel.getName())
                .add("category", Strings.nullToEmpty(routeModel.getCategory()))
                .add("header", Strings.nullToEmpty(routeModel.getHeader()))
                .add("footer", Strings.nullToEmpty(routeModel.getFooter()))
                .add("version", routeModel.getVersion())
                .add("create_date", routeModel.getCreateDate().getTime())
                .add("steps", routeModel.getSteps())
                .add("require_files", routeModel.isRequireFiles())
                .add("api_enabled", routeModel.isApiEnabled())
                .add("api_slug", Strings.nullToEmpty(routeModel.getApiSlug()))
                .add("webhook_url", Strings.nullToEmpty(routeModel.getWebhookUrl()))
                .add("webhook_secret", Strings.nullToEmpty(routeModel.getWebhookSecret()))
                .add("webhook_events", Strings.isNullOrEmpty(routeModel.getWebhookEvents())
                        ? com.sismics.docs.core.service.WebhookDeliveryService.DEFAULT_EVENTS
                        : routeModel.getWebhookEvents())
                .add("webhook_api_only", routeModel.isWebhookApiOnly())
                .add("docx_template_id", Strings.nullToEmpty(routeModel.getDocxTemplateId()))
                .add("docx_template_name", Strings.nullToEmpty(routeModel.getDocxTemplateName()))
                .add("docx_append_history", routeModel.isDocxAppendHistory())
                .add("form_fields", WorkflowFormUtil.parseArrayOrEmpty(routeModel.getFormFields()));

        // Add ACL
        AclUtil.addAcls(response, id, getTargetIdList(null));

        return Response.ok().entity(response.build()).build();
    }

    /**
     * Uploads or replaces a DOCX blank form template for a route model (max 100 MB).
     */
    @POST
    @Path("{id: [a-z0-9\\-]+}/template")
    @Consumes("multipart/form-data")
    public Response uploadDocxTemplate(@PathParam("id") String id,
                                       @FormDataParam("file") FormDataBodyPart fileBodyPart,
                                       @FormDataParam("append_history") Boolean appendHistory) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkWorkflowManager();

        RouteModelDao routeModelDao = new RouteModelDao();
        RouteModel routeModel = routeModelDao.getActiveById(id);
        if (routeModel == null) {
            throw new NotFoundException();
        }
        if (fileBodyPart == null) {
            throw new ClientException("ValidationError", "file is required");
        }
        String rawName = fileBodyPart.getContentDisposition() != null
                ? fileBodyPart.getContentDisposition().getFileName() : "template.docx";
        String fileName = Strings.isNullOrEmpty(rawName) ? "template.docx" : rawName.trim();
        if (fileName.length() > 255) {
            fileName = fileName.substring(fileName.length() - 255);
        }

        WorkflowDocxTemplateService svc = new WorkflowDocxTemplateService();
        String templateId;
        try (InputStream in = fileBodyPart.getValueAs(InputStream.class)) {
            templateId = svc.saveTemplate(in, fileName);
        } catch (IllegalArgumentException e) {
            throw new ClientException("ValidationError", e.getMessage());
        } catch (Exception e) {
            throw new com.sismics.rest.exception.ServerException("TemplateUploadError", "Error saving DOCX template", e);
        }

        RouteModel updated = routeModelDao.updateDocxTemplate(id, templateId, fileName, appendHistory, principal.getId());
        JsonObject inspectionJson = buildInspectionJson(svc, svc.resolveTemplatePath(templateId),
                updated.getFormFields(), updated.getSteps());

        return Response.ok().entity(Json.createObjectBuilder()
                .add("status", "ok")
                .add("docx_template_id", templateId)
                .add("docx_template_name", fileName)
                .add("docx_append_history", updated.isDocxAppendHistory())
                .add("inspection", inspectionJson)
                .build()).build();
    }

    /**
     * Removes the DOCX template association from a route model (preserves historical snapshots on disk).
     */
    @DELETE
    @Path("{id: [a-z0-9\\-]+}/template")
    public Response deleteDocxTemplate(@PathParam("id") String id) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkWorkflowManager();

        RouteModelDao routeModelDao = new RouteModelDao();
        RouteModel routeModel = routeModelDao.getActiveById(id);
        if (routeModel == null) {
            throw new NotFoundException();
        }
        routeModelDao.updateDocxTemplate(id, null, null, null, principal.getId());
        return Response.ok().entity(Json.createObjectBuilder().add("status", "ok").build()).build();
    }

    /**
     * Inspects the currently uploaded DOCX template placeholders against the model's form fields and steps.
     */
    @GET
    @Path("{id: [a-z0-9\\-]+}/template/inspect")
    public Response inspectDocxTemplate(@PathParam("id") String id) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkWorkflowManager();

        RouteModel routeModel = new RouteModelDao().getActiveById(id);
        if (routeModel == null) {
            throw new NotFoundException();
        }
        WorkflowDocxTemplateService svc = new WorkflowDocxTemplateService();
        java.nio.file.Path tplPath = svc.resolveTemplatePath(routeModel.getDocxTemplateId());
        if (tplPath == null) {
            throw new NotFoundException();
        }
        JsonObject inspectionJson = buildInspectionJson(svc, tplPath, routeModel.getFormFields(), routeModel.getSteps());
        return Response.ok().entity(Json.createObjectBuilder()
                .add("status", "ok")
                .add("inspection", inspectionJson)
                .build()).build();
    }

    /**
     * Downloads a sample preview (PDF or DOCX) rendered with realistic dummy data for designer verification.
     */
    @GET
    @Path("{id: [a-z0-9\\-]+}/template/preview")
    public Response previewDocxTemplate(@PathParam("id") String id,
                                        @QueryParam("format") String format,
                                        @QueryParam("appendHistory") Boolean appendHistory,
                                        @QueryParam("lang") String lang,
                                        @QueryParam("tz_offset") Integer tzOffset) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkWorkflowManager();

        RouteModel routeModel = new RouteModelDao().getActiveById(id);
        if (routeModel == null) {
            throw new NotFoundException();
        }
        WorkflowDocxTemplateService svc = new WorkflowDocxTemplateService();
        java.nio.file.Path tplPath = svc.resolveTemplatePath(routeModel.getDocxTemplateId());
        if (tplPath == null) {
            throw new NotFoundException();
        }

        WorkflowDocxTemplateService.SamplePreviewBundle sample = svc.buildSamplePreview(
                routeModel.getName(), routeModel.getFormFields(), routeModel.getSteps(),
                routeModel.getHeader(), routeModel.getFooter(), lang);
        boolean asDocx = "docx".equalsIgnoreCase(format);
        boolean effectiveAppend = appendHistory != null ? appendHistory : routeModel.isDocxAppendHistory();

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try {
            if (asDocx) {
                svc.renderDocx(tplPath, sample.context, baos);
            } else {
                svc.renderPdf(tplPath, sample.context, sample.roundRecord, sample.document,
                        principal.getName(), effectiveAppend, lang, tzOffset, baos);
            }
        } catch (Exception e) {
            throw new com.sismics.rest.exception.ServerException("TemplatePreviewError", "Error generating template preview", e);
        }

        byte[] bytes = baos.toByteArray();
        String safeName = Strings.nullToEmpty(routeModel.getName()).replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (safeName.isEmpty()) safeName = "template";
        String ext = asDocx ? ".docx" : ".pdf";
        String outName = "preview-" + safeName + ext;
        String encodedName = URLEncoder.encode(outName, StandardCharsets.UTF_8).replace("+", "%20");
        String mediaType = asDocx
                ? "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                : "application/pdf";
        StreamingOutput stream = os -> {
            os.write(bytes);
            os.flush();
        };
        return Response.ok(stream, mediaType)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"preview" + ext + "\"; filename*=UTF-8''" + encodedName)
                .header(HttpHeaders.CONTENT_LENGTH, bytes.length)
                .build();
    }

    /**
     * Generates and downloads a starter A4 .docx blank form template for this workflow model
     * containing all its current form field placeholders (no signature boxes).
     */
    @GET
    @Path("{id: [a-z0-9\\-]+}/template/starter")
    public Response downloadStarterDocxTemplate(@PathParam("id") String id,
                                                @QueryParam("lang") String lang) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkWorkflowManager();

        RouteModel routeModel = new RouteModelDao().getActiveById(id);
        if (routeModel == null) {
            throw new NotFoundException();
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try {
            new WorkflowDocxTemplateService().generateStarterDocx(
                    routeModel.getName(), routeModel.getFormFields(), lang, baos);
        } catch (Exception e) {
            throw new com.sismics.rest.exception.ServerException("TemplateStarterError", "Error generating starter DOCX template", e);
        }
        byte[] bytes = baos.toByteArray();
        String safeName = Strings.nullToEmpty(routeModel.getName()).replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (safeName.isEmpty()) safeName = "template";
        String outName = safeName + "-template.docx";
        String encodedName = URLEncoder.encode(outName, StandardCharsets.UTF_8).replace("+", "%20");
        StreamingOutput stream = os -> {
            os.write(bytes);
            os.flush();
        };
        return Response.ok(stream, "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"template.docx\"; filename*=UTF-8''" + encodedName)
                .header(HttpHeaders.CONTENT_LENGTH, bytes.length)
                .build();
    }

    private static JsonObject buildInspectionJson(WorkflowDocxTemplateService svc, java.nio.file.Path tplPath,
                                                  String formFieldsJson, String stepsJson) {
        JsonArrayBuilder matchedArr = Json.createArrayBuilder();
        JsonArrayBuilder unknownArr = Json.createArrayBuilder();
        if (tplPath != null) {
            try {
                WorkflowDocxTemplateService.InspectionResult res = svc.inspectTemplate(tplPath, formFieldsJson, stepsJson);
                for (String m : res.matched) matchedArr.add(m);
                for (String u : res.unknown) unknownArr.add(u);
            } catch (Exception ignored) {
            }
        }
        return Json.createObjectBuilder()
                .add("matched", matchedArr)
                .add("unknown", unknownArr)
                .build();
    }

    /**
     * Exports a single workflow model as a portable JSON file (without ACLs).
     */
    @GET
    @Path("{id: [a-z0-9\\-]+}/export")
    @Produces("application/json; charset=UTF-8")
    public Response exportJson(@PathParam("id") String id) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkWorkflowManager();

        RouteModelDao routeModelDao = new RouteModelDao();
        RouteModel routeModel = routeModelDao.getActiveById(id);
        if (routeModel == null) {
            throw new NotFoundException();
        }

        JsonArray stepsArray;
        try (JsonReader sr = Json.createReader(new StringReader(routeModel.getSteps()))) {
            stepsArray = sr.readArray();
        } catch (Exception e) {
            stepsArray = Json.createArrayBuilder().build();
        }

        JsonObject workflowObj = Json.createObjectBuilder()
                .add("name", routeModel.getName())
                .add("category", Strings.nullToEmpty(routeModel.getCategory()))
                .add("header", Strings.nullToEmpty(routeModel.getHeader()))
                .add("footer", Strings.nullToEmpty(routeModel.getFooter()))
                .add("require_files", routeModel.isRequireFiles())
                .add("api_slug", Strings.nullToEmpty(routeModel.getApiSlug()))
                .add("form_fields", WorkflowFormUtil.parseArrayOrEmpty(routeModel.getFormFields()))
                .add("steps", stepsArray)
                .build();

        JsonObject exportObj = Json.createObjectBuilder()
                .add("schema_version", com.sismics.docs.core.model.jpa.RouteModelVersion.CURRENT_SCHEMA_VERSION)
                .add("exported_at", java.time.Instant.now().toString())
                .add("workflow", workflowObj)
                .build();

        java.io.StringWriter sw = new java.io.StringWriter();
        java.util.Map<String, Object> writerConfig = java.util.Collections.singletonMap(
                jakarta.json.stream.JsonGenerator.PRETTY_PRINTING, Boolean.TRUE);
        try (JsonWriter jw = Json.createWriterFactory(writerConfig).createWriter(sw)) {
            jw.writeObject(exportObj);
        }

        String safeName = routeModel.getName().replaceAll("[\\\\/:*?\"<>|\\r\\n]+", "_").trim();
        if (safeName.isEmpty()) {
            safeName = "workflow";
        }
        String encodedFilename;
        try {
            encodedFilename = java.net.URLEncoder.encode(safeName + ".json", "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            encodedFilename = "workflow.json";
        }
        String asciiFallback = safeName.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (asciiFallback.replace("_", "").isEmpty()) {
            asciiFallback = "workflow";
        }

        return Response.ok(sw.toString())
                .header("Content-Disposition", "attachment; filename=\"" + asciiFallback + ".json\"; filename*=UTF-8''" + encodedFilename)
                .build();
    }

    /**
     * Lists archived historical versions for a workflow model with pagination.
     */
    @GET
    @Path("{id: [a-z0-9\\-]+}/versions")
    public Response listVersions(
            @PathParam("id") String id,
            @QueryParam("offset") Integer offsetParam,
            @QueryParam("limit") Integer limitParam) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkWorkflowManager();
        RouteModelDao dao = new RouteModelDao();
        RouteModel current = dao.getActiveById(id);
        if (current == null) {
            throw new NotFoundException();
        }
        int offset = offsetParam != null ? Math.max(0, offsetParam) : 0;
        int limit = limitParam != null ? Math.min(Math.max(1, limitParam), 100) : 10;
        long total = dao.countVersions(id);
        UserDao userDao = new UserDao();
        JsonArrayBuilder arr = Json.createArrayBuilder();
        for (com.sismics.docs.core.model.jpa.RouteModelVersion v : dao.listVersions(id, offset, limit)) {
            String savedBy = "";
            if (!Strings.isNullOrEmpty(v.getUserId())) {
                User u = userDao.getById(v.getUserId());
                if (u != null) {
                    savedBy = !Strings.isNullOrEmpty(u.getName())
                            ? u.getName().trim() + " (" + u.getUsername() + ")"
                            : u.getUsername();
                }
            }
            int stepCount = WorkflowFormUtil.parseArrayOrEmpty(v.getSteps()).size();
            int fieldCount = WorkflowFormUtil.parseArrayOrEmpty(v.getFormFields()).size();
            arr.add(Json.createObjectBuilder()
                    .add("id", v.getId())
                    .add("version", v.getVersion())
                    .add("schema_version", Strings.isNullOrEmpty(v.getSchemaVersion())
                            ? com.sismics.docs.core.model.jpa.RouteModelVersion.CURRENT_SCHEMA_VERSION
                            : v.getSchemaVersion())
                    .add("name", Strings.nullToEmpty(v.getName()))
                    .add("category", Strings.nullToEmpty(v.getCategory()))
                    .add("step_count", stepCount)
                    .add("field_count", fieldCount)
                    .add("saved_by", savedBy)
                    .add("saved_at", v.getCreateDate() != null ? v.getCreateDate().getTime() : 0L));
        }
        return Response.ok().entity(Json.createObjectBuilder()
                .add("current_version", current.getVersion())
                .add("total", total)
                .add("offset", offset)
                .add("limit", limit)
                .add("versions", arr)
                .build()).build();
    }

    /**
     * Returns full read-only snapshot details of an archived workflow version.
     */
    @GET
    @Path("{id: [a-z0-9\\-]+}/versions/{version: [0-9]+}")
    public Response getVersion(@PathParam("id") String id, @PathParam("version") int version) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkWorkflowManager();
        RouteModelDao dao = new RouteModelDao();
        com.sismics.docs.core.model.jpa.RouteModelVersion v = dao.findVersion(id, version);
        if (v == null) {
            throw new NotFoundException();
        }
        String savedBy = "";
        if (!Strings.isNullOrEmpty(v.getUserId())) {
            User u = new UserDao().getById(v.getUserId());
            if (u != null) {
                savedBy = !Strings.isNullOrEmpty(u.getName())
                        ? u.getName().trim() + " (" + u.getUsername() + ")"
                        : u.getUsername();
            }
        }
        return Response.ok().entity(Json.createObjectBuilder()
                .add("id", v.getId())
                .add("version", v.getVersion())
                .add("schema_version", Strings.isNullOrEmpty(v.getSchemaVersion())
                        ? com.sismics.docs.core.model.jpa.RouteModelVersion.CURRENT_SCHEMA_VERSION
                        : v.getSchemaVersion())
                .add("name", Strings.nullToEmpty(v.getName()))
                .add("category", Strings.nullToEmpty(v.getCategory()))
                .add("header", Strings.nullToEmpty(v.getHeader()))
                .add("footer", Strings.nullToEmpty(v.getFooter()))
                .add("require_files", v.isRequireFiles())
                .add("api_slug", Strings.nullToEmpty(v.getApiSlug()))
                .add("form_fields", WorkflowFormUtil.parseArrayOrEmpty(v.getFormFields()))
                .add("steps", WorkflowFormUtil.parseArrayOrEmpty(v.getSteps()))
                .add("saved_by", savedBy)
                .add("saved_at", v.getCreateDate() != null ? v.getCreateDate().getTime() : 0L)
                .build()).build();
    }

    /**
     * Exports an archived workflow version as a downloadable JSON file.
     */
    @GET
    @Path("{id: [a-z0-9\\-]+}/versions/{version: [0-9]+}/export")
    @Produces(jakarta.ws.rs.core.MediaType.APPLICATION_JSON)
    public Response exportVersion(@PathParam("id") String id, @PathParam("version") int version) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkWorkflowManager();
        com.sismics.docs.core.model.jpa.RouteModelVersion v = new RouteModelDao().findVersion(id, version);
        if (v == null) {
            throw new NotFoundException();
        }
        JsonObject workflowObj = Json.createObjectBuilder()
                .add("name", Strings.nullToEmpty(v.getName()))
                .add("category", Strings.nullToEmpty(v.getCategory()))
                .add("header", Strings.nullToEmpty(v.getHeader()))
                .add("footer", Strings.nullToEmpty(v.getFooter()))
                .add("require_files", v.isRequireFiles())
                .add("api_slug", Strings.nullToEmpty(v.getApiSlug()))
                .add("form_fields", WorkflowFormUtil.parseArrayOrEmpty(v.getFormFields()))
                .add("steps", WorkflowFormUtil.parseArrayOrEmpty(v.getSteps()))
                .build();
        JsonObject exportObj = Json.createObjectBuilder()
                .add("schema_version", Strings.isNullOrEmpty(v.getSchemaVersion())
                        ? com.sismics.docs.core.model.jpa.RouteModelVersion.CURRENT_SCHEMA_VERSION
                        : v.getSchemaVersion())
                .add("version", v.getVersion())
                .add("exported_at", java.time.Instant.now().toString())
                .add("workflow", workflowObj)
                .build();

        java.io.StringWriter sw = new java.io.StringWriter();
        java.util.Map<String, Object> writerConfig = java.util.Collections.singletonMap(
                jakarta.json.stream.JsonGenerator.PRETTY_PRINTING, Boolean.TRUE);
        try (JsonWriter jw = Json.createWriterFactory(writerConfig).createWriter(sw)) {
            jw.writeObject(exportObj);
        }

        String safeName = Strings.nullToEmpty(v.getName()).replaceAll("[\\\\/:*?\"<>|\\r\\n]+", "_").trim();
        if (safeName.isEmpty()) {
            safeName = "workflow";
        }
        String fileBase = safeName + "-v" + v.getVersion();
        String encodedFilename;
        try {
            encodedFilename = java.net.URLEncoder.encode(fileBase + ".json", "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            encodedFilename = "workflow-v" + v.getVersion() + ".json";
        }
        String asciiFallback = fileBase.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (asciiFallback.replace("_", "").isEmpty()) {
            asciiFallback = "workflow-v" + v.getVersion();
        }
        return Response.ok(sw.toString())
                .header("Content-Disposition", "attachment; filename=\"" + asciiFallback + ".json\"; filename*=UTF-8''" + encodedFilename)
                .build();
    }

    /**
     * Lists built-in localized workflow templates for the requested locale.
     */
    @GET
    @Path("builtin/templates")
    public Response listBuiltInTemplates(@QueryParam("locale") String locale) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkWorkflowManager();

        String normalizedLocale = com.sismics.docs.core.util.BuiltInWorkflowTemplateLoader.normalizeLocale(locale);
        JsonArrayBuilder templates = Json.createArrayBuilder();
        for (String folder : com.sismics.docs.core.util.BuiltInWorkflowTemplateLoader.TEMPLATE_FOLDERS) {
            JsonObject tpl = com.sismics.docs.core.util.BuiltInWorkflowTemplateLoader.loadTemplate(folder, normalizedLocale);
            int fieldCount = (tpl.containsKey("form_fields") && !tpl.isNull("form_fields"))
                    ? tpl.getJsonArray("form_fields").size() : 0;
            int stepCount = (tpl.containsKey("steps") && !tpl.isNull("steps"))
                    ? tpl.getJsonArray("steps").size() : 0;
            templates.add(Json.createObjectBuilder()
                    .add("folder", folder)
                    .add("name", tpl.getString("name", folder))
                    .add("category", tpl.getString("category", ""))
                    .add("field_count", fieldCount)
                    .add("step_count", stepCount));
        }

        JsonArrayBuilder locales = Json.createArrayBuilder();
        for (String loc : com.sismics.docs.core.util.BuiltInWorkflowTemplateLoader.LOCALE_TO_DOC_LANG.keySet()) {
            locales.add(loc);
        }

        return Response.ok().entity(Json.createObjectBuilder()
                .add("locale", normalizedLocale)
                .add("locales", locales)
                .add("templates", templates)
                .build()).build();
    }

    /**
     * Loads a built-in localized workflow template and returns the standard import preview payload.
     */
    @POST
    @Path("builtin/preview")
    public Response previewBuiltInTemplate(
            @FormParam("folder") String folder,
            @FormParam("locale") String locale) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkWorkflowManager();

        if (Strings.isNullOrEmpty(folder)
                || !com.sismics.docs.core.util.BuiltInWorkflowTemplateLoader.TEMPLATE_FOLDERS.contains(folder.trim())) {
            throw new ClientException("ValidationError", "Invalid built-in template folder: " + folder);
        }
        String normalizedLocale = com.sismics.docs.core.util.BuiltInWorkflowTemplateLoader.normalizeLocale(locale);
        JsonObject tpl = com.sismics.docs.core.util.BuiltInWorkflowTemplateLoader.loadTemplate(folder.trim(), normalizedLocale);
        Response previewResp = previewImport(tpl.toString());
        if (previewResp.getEntity() instanceof JsonObject) {
            JsonObject base = (JsonObject) previewResp.getEntity();
            JsonObjectBuilder enriched = Json.createObjectBuilder();
            for (java.util.Map.Entry<String, JsonValue> entry : base.entrySet()) {
                enriched.add(entry.getKey(), entry.getValue());
            }
            enriched.add("builtin_docx_folder", folder.trim());
            enriched.add("builtin_docx_locale", normalizedLocale);
            return Response.ok().entity(enriched.build()).build();
        }
        return previewResp;
    }

    /**
     * Parses and validates an imported workflow JSON without saving it to the database.
     * Reports any missing static users/groups and name conflicts so the Workflow Designer
     * can highlight them and allow creating missing targets in a new tab before re-checking.
     */
    @POST
    @Path("import/preview")
    public Response previewImport(@FormParam("json") String jsonStr) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkWorkflowManager();

        if (Strings.isNullOrEmpty(jsonStr) || jsonStr.trim().isEmpty()) {
            throw new ClientException("ValidationError", "JSON content is required");
        }
        if (jsonStr.length() > 1024 * 1024) {
            throw new ClientException("ValidationError", "JSON file exceeds the 1 MB size limit");
        }

        JsonObject root;
        try (JsonReader reader = Json.createReader(new StringReader(jsonStr))) {
            root = reader.readObject();
        } catch (Exception e) {
            throw new ClientException("ValidationError", "Invalid JSON format");
        }

        final String currentSchemaVersion = com.sismics.docs.core.model.jpa.RouteModelVersion.CURRENT_SCHEMA_VERSION;
        String importedSchemaVersion = "";
        if (root.containsKey("schema_version") && !root.isNull("schema_version")) {
            JsonValue sv = root.get("schema_version");
            if (sv.getValueType() == JsonValue.ValueType.STRING) {
                importedSchemaVersion = ((JsonString) sv).getString().trim();
            } else if (sv.getValueType() == JsonValue.ValueType.NUMBER) {
                importedSchemaVersion = sv.toString().trim();
            } else {
                importedSchemaVersion = sv.toString().trim();
            }
        }
        boolean schemaVersionMismatch = !currentSchemaVersion.equals(importedSchemaVersion);
        JsonArrayBuilder schemaWarnings = Json.createArrayBuilder();
        if (importedSchemaVersion.isEmpty()) {
            schemaWarnings.add(Json.createObjectBuilder()
                    .add("code", "MISSING_SCHEMA_VERSION"));
        } else if (schemaVersionMismatch) {
            schemaWarnings.add(Json.createObjectBuilder()
                    .add("code", "VERSION_MISMATCH")
                    .add("value", importedSchemaVersion));
        }

        JsonObject wfObj = (root.containsKey("workflow") && !root.isNull("workflow")
                && root.get("workflow").getValueType() == JsonValue.ValueType.OBJECT)
                ? root.getJsonObject("workflow")
                : root;

        String rawName = wfObj.containsKey("name") && !wfObj.isNull("name") ? wfObj.getString("name", "").trim() : "";
        if (rawName.isEmpty()) {
            throw new ClientException("ValidationError", "Workflow name is required in JSON");
        }
        if (rawName.length() > 50) {
            rawName = rawName.substring(0, 50);
        }

        if (!wfObj.containsKey("steps") || wfObj.isNull("steps")
                || wfObj.get("steps").getValueType() != JsonValue.ValueType.ARRAY) {
            throw new ClientException("ValidationError", "Workflow steps array is required in JSON");
        }
        JsonArray stepsArray = wfObj.getJsonArray("steps");
        if (stepsArray.isEmpty()) {
            throw new ClientException("ValidationError", "Workflow must contain at least one step");
        }

        String category = wfObj.containsKey("category") && !wfObj.isNull("category") ? wfObj.getString("category", "").trim() : "";
        if (category.length() > 100) category = category.substring(0, 100);
        String header = wfObj.containsKey("header") && !wfObj.isNull("header") ? wfObj.getString("header", "") : "";
        if (header.length() > 500) header = header.substring(0, 500);
        String footer = wfObj.containsKey("footer") && !wfObj.isNull("footer") ? wfObj.getString("footer", "") : "";
        if (footer.length() > 500) footer = footer.substring(0, 500);
        boolean requireFiles = wfObj.containsKey("require_files") && !wfObj.isNull("require_files") && wfObj.getBoolean("require_files");
        JsonArray formFields = (wfObj.containsKey("form_fields") && !wfObj.isNull("form_fields")
                && wfObj.get("form_fields").getValueType() == JsonValue.ValueType.ARRAY)
                ? wfObj.getJsonArray("form_fields")
                : Json.createArrayBuilder().build();

        // Check name conflict against existing route models
        RouteModelDao routeModelDao = new RouteModelDao();
        List<RouteModelDto> existingModels = routeModelDao.findByCriteria(new RouteModelCriteria(), null);
        java.util.Set<String> existingNames = new java.util.HashSet<>();
        for (RouteModelDto m : existingModels) {
            if (m.getName() != null) {
                existingNames.add(m.getName().trim().toLowerCase(java.util.Locale.ROOT));
            }
        }
        boolean nameConflict = existingNames.contains(rawName.toLowerCase(java.util.Locale.ROOT));
        String suggestedName = rawName;
        if (nameConflict) {
            String suffix = " (Imported)";
            String base = rawName.length() + suffix.length() > 50 ? rawName.substring(0, 50 - suffix.length()) : rawName;
            suggestedName = base + suffix;
        }

        // Check all static targets (USER / GROUP / GROUP_MANAGER) across steps, fallback_target, and target_rules
        UserDao userDao = new UserDao();
        GroupDao groupDao = new GroupDao();
        JsonArrayBuilder missingTargets = Json.createArrayBuilder();
        java.util.Set<String> seenMissing = new java.util.HashSet<>();

        for (int i = 0; i < stepsArray.size(); i++) {
            JsonValue sv = stepsArray.get(i);
            if (sv.getValueType() != JsonValue.ValueType.OBJECT) {
                continue;
            }
            JsonObject stepObj = sv.asJsonObject();
            String stepName = stepObj.containsKey("name") && !stepObj.isNull("name") ? stepObj.getString("name", "") : ("#" + (i + 1));

            if (stepObj.containsKey("target") && !stepObj.isNull("target")
                    && stepObj.get("target").getValueType() == JsonValue.ValueType.OBJECT) {
                checkImportTargetObject(stepObj.getJsonObject("target"), i, stepName, "target",
                        userDao, groupDao, missingTargets, seenMissing);
            }
            if (stepObj.containsKey("fallback_target") && !stepObj.isNull("fallback_target")
                    && stepObj.get("fallback_target").getValueType() == JsonValue.ValueType.OBJECT) {
                checkImportTargetObject(stepObj.getJsonObject("fallback_target"), i, stepName, "fallback_target",
                        userDao, groupDao, missingTargets, seenMissing);
            }
            if (stepObj.containsKey("target_rules") && !stepObj.isNull("target_rules")
                    && stepObj.get("target_rules").getValueType() == JsonValue.ValueType.ARRAY) {
                JsonArray rules = stepObj.getJsonArray("target_rules");
                for (int r = 0; r < rules.size(); r++) {
                    JsonValue rv = rules.get(r);
                    if (rv.getValueType() == JsonValue.ValueType.OBJECT) {
                        JsonObject ruleObj = rv.asJsonObject();
                        if (ruleObj.containsKey("target") && !ruleObj.isNull("target")
                                && ruleObj.get("target").getValueType() == JsonValue.ValueType.OBJECT) {
                            checkImportTargetObject(ruleObj.getJsonObject("target"), i, stepName, "target_rule_" + (r + 1),
                                    userDao, groupDao, missingTargets, seenMissing);
                        }
                    }
                }
            }
        }

        String rawApiSlug = wfObj.containsKey("api_slug") && !wfObj.isNull("api_slug")
                ? wfObj.getString("api_slug", "").trim().toLowerCase(java.util.Locale.ROOT)
                : "";
        if (!rawApiSlug.isEmpty() && !API_SLUG_PATTERN.matcher(rawApiSlug).matches()) {
            rawApiSlug = "";
        }
        boolean apiSlugConflict = !rawApiSlug.isEmpty() && routeModelDao.isApiSlugInUse(rawApiSlug, null);
        String resolvedImportSlug = apiSlugConflict ? "" : rawApiSlug;

        JsonObject normalizedWorkflow = Json.createObjectBuilder()
                .add("name", rawName)
                .add("category", category)
                .add("header", header)
                .add("footer", footer)
                .add("require_files", requireFiles)
                .add("api_enabled", false)
                .add("api_slug", resolvedImportSlug)
                .add("webhook_url", "")
                .add("webhook_secret", "")
                .add("webhook_events", com.sismics.docs.core.service.WebhookDeliveryService.DEFAULT_EVENTS)
                .add("webhook_api_only", false)
                .add("form_fields", formFields)
                .add("steps", stepsArray)
                .build();

        // Check top-level workflow fields when schema version differs or is missing
        if (schemaVersionMismatch) {
            java.util.Set<String> expectedFields = new java.util.LinkedHashSet<>(java.util.Arrays.asList(
                    "category", "header", "footer", "require_files", "form_fields"));
            for (String f : expectedFields) {
                if (!wfObj.containsKey(f)) {
                    schemaWarnings.add(Json.createObjectBuilder()
                            .add("code", "MISSING_FIELD")
                            .add("field", f));
                }
            }
            java.util.Set<String> knownFields = new java.util.HashSet<>(java.util.Arrays.asList(
                    "name", "category", "header", "footer", "require_files", "api_slug",
                    "form_fields", "steps", "api_enabled", "webhook_url", "webhook_secret",
                    "webhook_events", "webhook_api_only", "docx_append_history"));
            for (String key : wfObj.keySet()) {
                if (!knownFields.contains(key)) {
                    schemaWarnings.add(Json.createObjectBuilder()
                            .add("code", "UNKNOWN_FIELD")
                            .add("field", key));
                }
            }
        }

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("workflow", normalizedWorkflow)
                .add("current_schema_version", currentSchemaVersion)
                .add("imported_schema_version", importedSchemaVersion)
                .add("schema_version_mismatch", schemaVersionMismatch)
                .add("schema_warnings", schemaWarnings)
                .add("name_conflict", nameConflict)
                .add("suggested_name", suggestedName)
                .add("api_slug_conflict", apiSlugConflict)
                .add("original_api_slug", rawApiSlug)
                .add("missing_targets", missingTargets);
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Dynamically returns the live external trigger API specification (or OpenAPI 3.0.3 JSON when format=openapi)
     * generated directly from the latest saved RouteModel.
     */
    @GET
    @Path("{idOrSlug: [a-zA-Z0-9\\-_]+}/api-spec")
    @Produces("application/json; charset=UTF-8")
    public Response getApiSpec(
            @PathParam("idOrSlug") String idOrSlug,
            @QueryParam("format") String format) {
        if (!authenticate() || principal.isGuest() || "guest".equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }

        RouteModelDao routeModelDao = new RouteModelDao();
        RouteModel routeModel = routeModelDao.getActiveByIdOrSlug(idOrSlug);
        if (routeModel == null) {
            throw new NotFoundException();
        }

        boolean isManager = canManageWorkflows();
        if (!isManager) {
            if (!routeModel.isApiEnabled()) {
                throw new ClientException("RouteApiDisabled", "External API trigger is not enabled for this workflow");
            }
            if (!new AclDao().checkPermission(routeModel.getId(), PermType.READ, getTargetIdList(null))) {
                throw new ForbiddenClientException();
            }
        }

        String pathKey = !Strings.isNullOrEmpty(routeModel.getApiSlug()) ? routeModel.getApiSlug() : routeModel.getId();
        String triggerPath = "/api/route/trigger/" + pathKey;
        JsonArray fieldsArr = WorkflowFormUtil.parseArrayOrEmpty(routeModel.getFormFields());
        boolean hasInitFields = !fieldsArr.isEmpty();
        String stepsJson = Strings.nullToEmpty(routeModel.getSteps());
        boolean usesDeptMgr = stepsJson.contains("\"DEPARTMENT_MANAGER\"")
                || stepsJson.contains("\"ORG_MANAGER\"")
                || stepsJson.contains("\"RANK_MANAGER\"");

        // Build dynamic sample form_data & OpenAPI properties
        JsonObjectBuilder sampleFormData = Json.createObjectBuilder();
        JsonObjectBuilder openApiFormProps = Json.createObjectBuilder();
        JsonArrayBuilder openApiFormRequired = Json.createArrayBuilder();

        for (int i = 0; i < fieldsArr.size(); i++) {
            JsonObject f = fieldsArr.getJsonObject(i);
            if ("LABEL".equals(f.getString("type", ""))) {
                continue;
            }
            if (!com.sismics.docs.core.util.WorkflowFormUtil.isFieldEditableByStage(f, "INITIATOR")) {
                continue;
            }
            String key = f.getString("key", "");
            String type = f.getString("type", "TEXT");
            String label = f.getString("label", key);
            boolean required = f.getBoolean("required", false);
            if (required) {
                openApiFormRequired.add(key);
            }
            JsonObjectBuilder prop = Json.createObjectBuilder().add("description", label + " (" + type + ")");
            switch (type) {
                case "NUMBER":
                    sampleFormData.add(key, f.containsKey("min") && !f.isNull("min") ? f.getJsonNumber("min").doubleValue() : 100);
                    prop.add("type", "number");
                    break;
                case "CHECKBOX":
                    sampleFormData.add(key, true);
                    prop.add("type", "boolean");
                    break;
                case "DATE":
                    sampleFormData.add(key, "2026-12-20");
                    prop.add("type", "string").add("format", "date").add("example", "2026-12-20");
                    break;
                case "DATE_RANGE":
                    sampleFormData.add(key, Json.createObjectBuilder().add("start", "2026-12-20").add("end", "2026-12-22"));
                    prop.add("type", "object").add("properties", Json.createObjectBuilder()
                            .add("start", Json.createObjectBuilder().add("type", "string").add("example", "2026-12-20"))
                            .add("end", Json.createObjectBuilder().add("type", "string").add("example", "2026-12-22")));
                    break;
                case "DATETIME_RANGE":
                    sampleFormData.add(key, Json.createObjectBuilder().add("start", "2026-12-20T09:00").add("end", "2026-12-22T18:00"));
                    prop.add("type", "object").add("properties", Json.createObjectBuilder()
                            .add("start", Json.createObjectBuilder().add("type", "string").add("example", "2026-12-20T09:00"))
                            .add("end", Json.createObjectBuilder().add("type", "string").add("example", "2026-12-22T18:00")));
                    break;
                case "SELECT":
                    JsonArray opts = f.containsKey("options") && !f.isNull("options") ? f.getJsonArray("options") : Json.createArrayBuilder().build();
                    String firstOpt = !opts.isEmpty() ? opts.getString(0) : "Option1";
                    sampleFormData.add(key, firstOpt);
                    prop.add("type", "string").add("enum", opts).add("example", firstOpt);
                    break;
                case "CHECKBOX_GROUP":
                    JsonArray cbOpts = f.containsKey("options") && !f.isNull("options") ? f.getJsonArray("options") : Json.createArrayBuilder().build();
                    JsonArrayBuilder sampleArr = Json.createArrayBuilder();
                    if (!cbOpts.isEmpty()) sampleArr.add(cbOpts.getString(0));
                    sampleFormData.add(key, sampleArr);
                    prop.add("type", "array").add("items", Json.createObjectBuilder().add("type", "string").add("enum", cbOpts));
                    break;
                case "USER_PICKER":
                    sampleFormData.add(key, "bob_tsai");
                    prop.add("type", "string").add("example", "bob_tsai");
                    break;
                case "TARGET_PICKER":
                    sampleFormData.add(key, Json.createArrayBuilder()
                            .add(Json.createObjectBuilder().add("type", "USER").add("name", "alice_chang")));
                    prop.add("type", "array").add("items", Json.createObjectBuilder()
                            .add("type", "object")
                            .add("properties", Json.createObjectBuilder()
                                    .add("type", Json.createObjectBuilder().add("type", "string").add("enum", Json.createArrayBuilder().add("USER").add("GROUP")))
                                    .add("name", Json.createObjectBuilder().add("type", "string"))));
                    break;
                case "GRID": {
                    JsonArray cols = f.containsKey("columns") && f.get("columns").getValueType() == JsonValue.ValueType.ARRAY
                            ? f.getJsonArray("columns")
                            : Json.createArrayBuilder().build();
                    JsonObjectBuilder sampleRow = Json.createObjectBuilder();
                    JsonObjectBuilder colProps = Json.createObjectBuilder();
                    JsonArrayBuilder colReq = Json.createArrayBuilder();
                    for (int ci = 0; ci < cols.size(); ci++) {
                        JsonObject c = cols.getJsonObject(ci);
                        String ck = c.getString("key", "col_" + (ci + 1));
                        String ct = c.getString("type", "TEXT");
                        String cl = c.getString("label", ck);
                        if (c.getBoolean("required", false)) {
                            colReq.add(ck);
                        }
                        switch (ct) {
                            case "NUMBER":
                                sampleRow.add(ck, 10);
                                colProps.add(ck, Json.createObjectBuilder().add("type", "number").add("example", 10));
                                break;
                            case "DATE":
                                sampleRow.add(ck, "2026-12-30");
                                colProps.add(ck, Json.createObjectBuilder().add("type", "string").add("format", "date").add("example", "2026-12-30"));
                                break;
                            case "CHECKBOX":
                                sampleRow.add(ck, true);
                                colProps.add(ck, Json.createObjectBuilder().add("type", "boolean").add("example", true));
                                break;
                            case "SELECT": {
                                JsonArray cOpts = c.containsKey("options") && c.get("options").getValueType() == JsonValue.ValueType.ARRAY
                                        ? c.getJsonArray("options")
                                        : Json.createArrayBuilder().build();
                                String firstGridOpt = !cOpts.isEmpty() ? cOpts.getString(0) : "Option 1";
                                sampleRow.add(ck, firstGridOpt);
                                colProps.add(ck, Json.createObjectBuilder().add("type", "string").add("enum", cOpts).add("example", firstGridOpt));
                                break;
                            }
                            default:
                                sampleRow.add(ck, "Sample " + cl);
                                colProps.add(ck, Json.createObjectBuilder().add("type", "string").add("example", "Sample " + cl));
                                break;
                        }
                    }
                    sampleFormData.add(key, Json.createArrayBuilder().add(sampleRow));
                    prop.add("type", "array")
                            .add("maxItems", f.getInt("max_rows", com.sismics.docs.core.util.WorkflowFormUtil.DEFAULT_GRID_MAX_ROWS))
                            .add("items", Json.createObjectBuilder()
                                    .add("type", "object")
                                    .add("required", colReq)
                                    .add("properties", colProps));
                    break;
                }
                default:
                    sampleFormData.add(key, "Sample " + label);
                    prop.add("type", "string").add("example", "Sample " + label);
                    break;
            }
            openApiFormProps.add(key, prop);
        }

        JsonObject sampleFormDataObj = sampleFormData.build();
        JsonObjectBuilder samplePayload = Json.createObjectBuilder()
                .add("title", routeModel.getName() + " - API Request")
                .add("description", hasInitFields ? "" : "Submitted via external API")
                .add("external_ref", "EXT-2026-0001")
                .add("form_data", sampleFormDataObj);
        if (usesDeptMgr) {
            samplePayload.add("department", "");
        }
        if (routeModel.isRequireFiles()) {
            samplePayload.add("file_ids", Json.createArrayBuilder());
        }

        if ("openapi".equalsIgnoreCase(format)) {
            JsonObjectBuilder triggerReqProps = Json.createObjectBuilder()
                    .add("title", Json.createObjectBuilder().add("type", "string").add("maxLength", 100).add("example", routeModel.getName() + " - API Request"))
                    .add("description", Json.createObjectBuilder().add("type", "string").add("maxLength", 4000))
                    .add("initiator_username", Json.createObjectBuilder().add("type", "string").add("description", "Optional. ADMIN / Workflow Manager only: initiate workflow on behalf of this active username."))
                    .add("external_ref", Json.createObjectBuilder().add("type", "string").add("maxLength", 120).add("description", "Optional external system reference ID (e.g. ERP order number), echoed back in detail and webhook callbacks."))
                    .add("department", Json.createObjectBuilder().add("type", "string").add("description", "Optional department group ID or code name when initiator belongs to multiple departments."))
                    .add("file_ids", Json.createObjectBuilder().add("type", "array").add("items", Json.createObjectBuilder().add("type", "string")).add("description", "Optional pre-uploaded file IDs from PUT /api/file."))
                    .add("tags", Json.createObjectBuilder().add("type", "array").add("items", Json.createObjectBuilder().add("type", "string")))
                    .add("form_data", Json.createObjectBuilder()
                            .add("type", "object")
                            .add("required", openApiFormRequired)
                            .add("properties", openApiFormProps));
            JsonArrayBuilder topRequired = Json.createArrayBuilder().add("title");
            if (!hasInitFields) {
                topRequired.add("description");
            }
            JsonObject jsonSchema = Json.createObjectBuilder()
                    .add("type", "object")
                    .add("required", topRequired)
                    .add("properties", triggerReqProps)
                    .build();

            JsonObject multipartSchema = Json.createObjectBuilder()
                    .add("type", "object")
                    .add("required", Json.createArrayBuilder().add("payload"))
                    .add("properties", Json.createObjectBuilder()
                            .add("payload", Json.createObjectBuilder().add("type", "string").add("description", "JSON string matching TriggerRequest schema"))
                            .add("files", Json.createObjectBuilder().add("type", "array").add("items", Json.createObjectBuilder().add("type", "string").add("format", "binary"))))
                    .build();

            JsonObject openApiDoc = Json.createObjectBuilder()
                    .add("openapi", "3.0.3")
                    .add("info", Json.createObjectBuilder()
                            .add("title", "VBear Workflow Trigger API - " + routeModel.getName())
                            .add("version", "v" + routeModel.getVersion()))
                    .add("components", Json.createObjectBuilder()
                            .add("securitySchemes", Json.createObjectBuilder()
                                    .add("BearerAuth", Json.createObjectBuilder()
                                            .add("type", "http")
                                            .add("scheme", "bearer")
                                            .add("bearerFormat", "API Key (fbv_...) or Auth Token"))))
                    .add("paths", Json.createObjectBuilder()
                            .add(triggerPath, Json.createObjectBuilder()
                                    .add("post", Json.createObjectBuilder()
                                            .add("summary", "Trigger workflow: " + routeModel.getName())
                                            .add("security", Json.createArrayBuilder().add(Json.createObjectBuilder().add("BearerAuth", Json.createArrayBuilder())))
                                            .add("requestBody", Json.createObjectBuilder()
                                                    .add("required", true)
                                                    .add("content", Json.createObjectBuilder()
                                                            .add("application/json", Json.createObjectBuilder().add("schema", jsonSchema))
                                                            .add("multipart/form-data", Json.createObjectBuilder().add("schema", multipartSchema))))
                                            .add("responses", Json.createObjectBuilder()
                                                    .add("200", Json.createObjectBuilder().add("description", "Workflow triggered successfully"))
                                                    .add("400", Json.createObjectBuilder().add("description", "Validation error or missing required fields/files"))
                                                    .add("403", Json.createObjectBuilder().add("description", "Forbidden or external API disabled"))))))
                    .build();

            java.io.StringWriter sw = new java.io.StringWriter();
            java.util.Map<String, Object> writerConfig = java.util.Collections.singletonMap(
                    jakarta.json.stream.JsonGenerator.PRETTY_PRINTING, Boolean.TRUE);
            try (JsonWriter jw = Json.createWriterFactory(writerConfig).createWriter(sw)) {
                jw.writeObject(openApiDoc);
            }
            return Response.ok(sw.toString()).build();
        }

        // Default structured spec JSON for UI & CLI clients
        JsonArrayBuilder stepsSummary = Json.createArrayBuilder();
        try (JsonReader sr = Json.createReader(new StringReader(stepsJson))) {
            JsonArray arr = sr.readArray();
            for (int i = 0; i < arr.size(); i++) {
                JsonObject s = arr.getJsonObject(i);
                JsonObject tgt = s.containsKey("target") && !s.isNull("target") ? s.getJsonObject("target") : null;
                stepsSummary.add(Json.createObjectBuilder()
                        .add("index", i + 1)
                        .add("name", s.getString("name", ""))
                        .add("type", s.getString("type", ""))
                        .add("target_type", tgt != null ? tgt.getString("type", "") : "")
                        .add("target_name", tgt != null ? tgt.getString("name", "") : ""));
            }
        } catch (Exception ignored) {
        }

        JsonObject specResp = Json.createObjectBuilder()
                .add("id", routeModel.getId())
                .add("name", routeModel.getName())
                .add("category", Strings.nullToEmpty(routeModel.getCategory()))
                .add("version", routeModel.getVersion())
                .add("api_enabled", routeModel.isApiEnabled())
                .add("api_slug", Strings.nullToEmpty(routeModel.getApiSlug()))
                .add("trigger_path", triggerPath)
                .add("require_files", routeModel.isRequireFiles())
                .add("description_required", !hasInitFields)
                .add("uses_department_manager", usesDeptMgr)
                .add("can_trigger_on_behalf", isManager)
                .add("form_fields", fieldsArr)
                .add("sample_form_data", sampleFormDataObj)
                .add("sample_payload", samplePayload.build())
                .add("steps", stepsSummary)
                .build();
        return Response.ok().entity(specResp).build();
    }

    private void checkImportTargetObject(JsonObject target, int stepIndex, String stepName, String location,
                                         UserDao userDao, GroupDao groupDao,
                                         JsonArrayBuilder missingTargets, java.util.Set<String> seenMissing) {
        if (target == null) return;
        String targetType = target.containsKey("type") && !target.isNull("type") ? target.getString("type", "").trim() : "";
        String targetName = target.containsKey("name") && !target.isNull("name") ? target.getString("name", "").trim() : "";
        if (targetType.isEmpty() || targetName.isEmpty()) {
            return;
        }
        String missingEntityType = null;
        if ("USER".equals(targetType)) {
            User u = userDao.getActiveByUsername(targetName);
            if (u == null || u.getDisableDate() != null) {
                missingEntityType = "USER";
            }
        } else if ("GROUP".equals(targetType) || "GROUP_MANAGER".equals(targetType)) {
            Group g = groupDao.getActiveByName(targetName);
            if (g == null) {
                missingEntityType = "GROUP";
            }
        }
        if (missingEntityType != null) {
            String key = stepIndex + "|" + location + "|" + missingEntityType + "|" + targetName;
            if (seenMissing.add(key)) {
                missingTargets.add(Json.createObjectBuilder()
                        .add("step_index", stepIndex)
                        .add("step_name", stepName)
                        .add("location", location)
                        .add("type", missingEntityType)
                        .add("name", targetName));
            }
        }
    }

    private JsonObject parseJsonObjectOrEmpty(String raw) {
        if (Strings.isNullOrEmpty(raw)) {
            return Json.createObjectBuilder().build();
        }
        try (JsonReader reader = Json.createReader(new StringReader(raw))) {
            return reader.readObject();
        } catch (Exception e) {
            return Json.createObjectBuilder().build();
        }
    }

    private void validateStepTargetObject(JsonObject target, java.util.Set<String> userPickerFieldKeys,
                                          java.util.Set<String> targetPickerFieldKeys, UserDao userDao, GroupDao groupDao) {
        if (target == null || target.size() != 2) {
            throw new ClientException("ValidationError", "Step target is not valid");
        }
        String targetTypeStr = target.getString("type");
        String targetName = target.getString("name");
        ValidationUtil.validateRequired(targetName, "step.target.name");
        ValidationUtil.validateRequired(targetTypeStr, "step.target.type");
        if ("DIRECT_MANAGER".equals(targetTypeStr) || "DEPARTMENT_MANAGER".equals(targetTypeStr)) {
            return;
        }
        if ("ORG_MANAGER".equals(targetTypeStr)) {
            try {
                int lvl = Integer.parseInt(targetName);
                if (lvl < 1 || lvl > 4) {
                    throw new ClientException("ValidationError", "ORG_MANAGER target level must be between 1 and 4");
                }
            } catch (NumberFormatException e) {
                throw new ClientException("ValidationError", "ORG_MANAGER target level must be an integer between 1 and 4");
            }
            return;
        }
        if ("RANK_MANAGER".equals(targetTypeStr)) {
            try {
                int rank = Integer.parseInt(targetName);
                if (rank < 1 || rank > 10) {
                    throw new ClientException("ValidationError", "RANK_MANAGER target rank must be between 1 and 10");
                }
            } catch (NumberFormatException e) {
                throw new ClientException("ValidationError", "RANK_MANAGER target rank must be an integer between 1 and 10");
            }
            return;
        }
        if ("GROUP_MANAGER".equals(targetTypeStr)) {
            Group grp = groupDao.getActiveByName(targetName);
            if (grp == null) {
                throw new ClientException("ValidationError", targetName + " is not a valid group");
            }
            return;
        }
        if ("FORM_USER".equals(targetTypeStr)) {
            if (!userPickerFieldKeys.contains(targetName)) {
                throw new ClientException("ValidationError", "FORM_USER target '" + targetName + "' must reference a USER_PICKER form field");
            }
            return;
        }
        if ("FORM_TARGETS".equals(targetTypeStr)) {
            if (!targetPickerFieldKeys.contains(targetName)) {
                throw new ClientException("ValidationError", "FORM_TARGETS target '" + targetName + "' must reference a TARGET_PICKER form field");
            }
            return;
        }
        AclTargetType targetType;
        try {
            targetType = AclTargetType.valueOf(targetTypeStr);
        } catch (IllegalArgumentException e) {
            throw new ClientException("ValidationError", targetTypeStr + " is not a valid ACL target type");
        }
        switch (targetType) {
            case USER:
                User user = userDao.getActiveByUsername(targetName);
                if (user == null) {
                    throw new ClientException("ValidationError", targetName + " is not a valid user");
                }
                break;
            case GROUP:
                Group group = groupDao.getActiveByName(targetName);
                if (group == null) {
                    throw new ClientException("ValidationError", targetName + " is not a valid group");
                }
                break;
        }
    }

    private void validateMultiTargetOptions(JsonObject obj) {
        if (obj.containsKey("multi_mode") && !obj.isNull("multi_mode")) {
            String mm = obj.getString("multi_mode", "").trim().toUpperCase(java.util.Locale.ROOT);
            if (!"PARALLEL".equals(mm) && !"SEQUENTIAL".equals(mm)) {
                throw new ClientException("ValidationError", "multi_mode must be PARALLEL or SEQUENTIAL");
            }
        }
        if (obj.containsKey("parallel_mode") && !obj.isNull("parallel_mode")) {
            String pm = obj.getString("parallel_mode", "").trim().toUpperCase(java.util.Locale.ROOT);
            if (!"ALL".equals(pm) && !"ANY".equals(pm)) {
                throw new ClientException("ValidationError", "parallel_mode must be ALL or ANY");
            }
        }
        if (obj.containsKey("group_expand_mode") && !obj.isNull("group_expand_mode")) {
            String gm = obj.getString("group_expand_mode", "").trim().toUpperCase(java.util.Locale.ROOT);
            if (!"GROUP_MANAGER".equals(gm) && !"GROUP".equals(gm)) {
                throw new ClientException("ValidationError", "group_expand_mode must be GROUP_MANAGER or GROUP");
            }
        }
    }

    /**
     * Immediately sends a WEBHOOK_TEST callback for this workflow model and records it in T_WEBHOOK_DELIVERY.
     */
    @POST
    @Path("{id: [a-z0-9\\-]+}/webhook/test")
    public Response testWebhook(@PathParam("id") String id,
                                @FormParam("webhook_url") String overrideUrl,
                                @FormParam("webhook_secret") String overrideSecret) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkWorkflowManager();

        RouteModel routeModel = new RouteModelDao().getActiveById(id);
        if (routeModel == null) {
            throw new NotFoundException();
        }

        com.sismics.docs.core.model.jpa.WebhookDelivery delivery;
        try {
            delivery = com.sismics.docs.core.model.context.AppContext.getInstance()
                    .getWebhookDeliveryService()
                    .sendTestNow(routeModel, overrideUrl, overrideSecret);
        } catch (IllegalArgumentException e) {
            throw new ClientException("ValidationError", e.getMessage());
        }

        JsonObjectBuilder resp = Json.createObjectBuilder()
                .add("id", delivery.getId())
                .add("status", delivery.getStatus())
                .add("attempt_count", delivery.getAttemptCount())
                .add("last_error", Strings.nullToEmpty(delivery.getLastError()));
        if (delivery.getHttpStatus() != null) {
            resp.add("http_status", delivery.getHttpStatus());
        } else {
            resp.addNull("http_status");
        }
        return Response.ok().entity(resp.build()).build();
    }

    private String normalizeAndValidateWebhookUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            return null;
        }
        String trimmed = rawUrl.trim();
        boolean allowLoopback = com.sismics.docs.core.util.ConfigUtil.getConfigBooleanValue(
                com.sismics.docs.core.constant.ConfigType.WEBHOOK_ALLOW_LOOPBACK, false);
        try {
            com.sismics.docs.core.util.WebhookUrlValidator.validate(trimmed, allowLoopback);
        } catch (IllegalArgumentException e) {
            throw new ClientException("ValidationError", e.getMessage());
        }
        return trimmed;
    }

    private String normalizeWebhookSecret(String rawSecret) {
        if (rawSecret == null || rawSecret.trim().isEmpty()) {
            return null;
        }
        String trimmed = rawSecret.trim();
        if (trimmed.length() > 200) {
            throw new ClientException("ValidationError", "Webhook secret must be at most 200 characters");
        }
        return trimmed;
    }
}

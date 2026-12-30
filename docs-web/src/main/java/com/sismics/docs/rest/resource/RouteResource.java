package com.sismics.docs.rest.resource;

import com.google.common.base.Strings;
import com.sismics.docs.core.constant.*;
import com.sismics.docs.core.dao.*;
import com.sismics.docs.core.dao.criteria.GroupCriteria;
import com.sismics.docs.core.dao.criteria.RouteCriteria;
import com.sismics.docs.core.dao.criteria.RouteStepCriteria;
import com.sismics.docs.core.dao.dto.DocumentDto;
import com.sismics.docs.core.dao.dto.GroupDto;
import com.sismics.docs.core.dao.dto.RouteDto;
import com.sismics.docs.core.dao.dto.RouteStepDto;
import com.sismics.docs.core.event.DocumentCreatedAsyncEvent;
import com.sismics.docs.core.event.DocumentUpdatedAsyncEvent;
import com.sismics.docs.core.event.FileUpdatedAsyncEvent;
import com.sismics.docs.core.model.jpa.Document;
import com.sismics.docs.core.model.jpa.File;
import com.sismics.docs.core.model.jpa.Route;
import com.sismics.docs.core.model.jpa.RouteModel;
import com.sismics.docs.core.model.jpa.RouteStep;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.service.WorkflowPdfExportService;
import com.sismics.docs.core.util.ActionUtil;
import com.sismics.docs.core.util.ConfigUtil;
import com.sismics.docs.core.util.DirectoryUtil;
import com.sismics.docs.core.util.DocumentUtil;
import com.sismics.docs.core.util.EncryptionUtil;
import com.sismics.docs.core.util.FileUtil;
import com.sismics.docs.core.util.RoutingUtil;
import com.sismics.docs.core.util.SecurityUtil;
import com.sismics.docs.core.util.WorkflowFormUtil;
import com.sismics.docs.core.util.jpa.QueryUtil;
import com.sismics.docs.core.util.jpa.SortCriteria;
import com.sismics.docs.rest.constant.BaseFunction;
import com.sismics.rest.exception.ClientException;
import com.sismics.rest.exception.ForbiddenClientException;
import com.sismics.rest.exception.ServerException;
import com.sismics.rest.util.ValidationUtil;
import com.sismics.util.context.ThreadLocalContext;

import org.glassfish.jersey.media.multipart.FormDataBodyPart;
import org.glassfish.jersey.media.multipart.FormDataParam;

import jakarta.json.*;
import jakarta.persistence.EntityManager;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.StringReader;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Route REST resources.
 * 
 * @author bgamard
 */
@Path("/route")
public class RouteResource extends BaseResource {
    /**
     * Start a route on a document.
     *
     * @api {post} /route/start Start a route on a document
     * @apiName PostRouteStart
     * @apiGroup Route
     * @apiParam {String} routeModelId Route model ID
     * @apiParam {String} documentId Document ID
     * @apiSuccess {String} status Status OK
     * @apiError (client) InvalidRouteModel Invalid route model
     * @apiError (client) RunningRoute A running route already exists on this document
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) NotFound Route model or document not found
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @POST
    @Path("start")
    public Response start(@FormParam("routeModelId") String routeModelId,
                          @FormParam("documentId") String documentId,
                          @FormParam("description") String description,
                          @FormParam("formData") String formData,
                          @FormParam("departmentGroupId") String departmentGroupId) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        // Get the document (document WRITE holders, ADMIN, or Workflow Manager group members may cancel)
        AclDao aclDao = new AclDao();
        if (!canManageWorkflows() && !aclDao.checkPermission(documentId, PermType.WRITE, getTargetIdList(null))) {
            throw new NotFoundException();
        }

        // Get the route model
        RouteModelDao routeModelDao = new RouteModelDao();
        RouteModel routeModel = routeModelDao.getActiveById(routeModelId);
        if (routeModel == null) {
            throw new NotFoundException();
        }

        // Check permission on this route model
        if (!canManageWorkflows() && !aclDao.checkPermission(routeModelId, PermType.READ, getTargetIdList(null))) {
            throw new ForbiddenClientException();
        }

        // Enforce require_files if configured on this workflow model
        if (routeModel.isRequireFiles()) {
            List<File> docFiles = new FileDao().getByDocumentId(null, documentId);
            if (docFiles == null || docFiles.isEmpty()) {
                throw new ClientException("RouteFilesRequired", "At least one file is required to start this workflow");
            }
        }

        // Conditional description required: optional when the workflow model defines custom initiation form fields
        boolean hasInitFields = WorkflowFormUtil.hasFormFields(routeModel.getFormFields());
        if (hasInitFields) {
            description = ValidationUtil.validateLength(description, "description", 0, 4000, true);
        } else {
            description = validateRequiredDescription(description);
        }
        String normalizedFormData;
        try {
            normalizedFormData = WorkflowFormUtil.validateAndNormalizeForInitiation(routeModel.getFormFields(), formData, true);
        } catch (IllegalArgumentException e) {
            throw new ClientException("ValidationError", e.getMessage());
        }

        // Avoid creating 2 running routes on the same document
        RouteStepDao routeStepDao = new RouteStepDao();
        if (routeStepDao.getCurrentStep(documentId) != null) {
            throw new ClientException("RunningRoute", "A running route already exists on this document");
        }

        RouteStepDto routeStepDto = startRouteOnDocument(routeModel, documentId, description, normalizedFormData, departmentGroupId);

        JsonObjectBuilder step = routeStepDto.toJson();
        addTransitionFlags(step, routeStepDto, getTargetIdList(null));
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("route_step", step);
        return Response.ok().entity(response.build()).build();
    }

    private void addTransitionFlags(JsonObjectBuilder step, RouteStepDto routeStepDto, List<String> targetIdList) {
        addTransitionFlagsWithDelegation(step, routeStepDto, targetIdList, null);
    }

    private void addTransitionFlagsWithDelegation(JsonObjectBuilder step, RouteStepDto routeStepDto,
                                                  List<String> targetIdList,
                                                  com.sismics.docs.core.service.WorkflowDelegationService.DelegatedStepMatch delMatch) {
        boolean isDirectTarget = !RoutingUtil.UNASSIGNED_TARGET_ID.equals(routeStepDto.getTargetId())
                && targetIdList.contains(routeStepDto.getTargetId());
        boolean isDelegated = !isDirectTarget && delMatch != null;
        boolean isProxy = !isDirectTarget && !isDelegated && canManageWorkflows();
        step.add("transitionable", isDirectTarget || isDelegated || isProxy);
        step.add("is_proxy", isProxy);
        step.add("is_delegated", isDelegated);
        if (isDelegated) {
            appendDelegationMatchMetadata(step, delMatch);
        }
    }

    private static void appendDelegationMatchMetadata(JsonObjectBuilder stepObj,
                                                      com.sismics.docs.core.service.WorkflowDelegationService.DelegatedStepMatch delMatch) {
        if (delMatch == null) {
            return;
        }
        com.sismics.docs.core.service.WorkflowDelegationService.DelegatedPrincipalCandidate primary = delMatch.getPrimaryPrincipal();
        stepObj.add("is_delegated", true)
                .add("delegated_for_user_id", Strings.nullToEmpty(primary.getUserId()))
                .add("delegated_for_username", Strings.nullToEmpty(primary.getUsername()))
                .add("delegated_for_name", Strings.nullToEmpty(primary.getName()));
        JsonArrayBuilder candsArr = Json.createArrayBuilder();
        for (com.sismics.docs.core.service.WorkflowDelegationService.DelegatedPrincipalCandidate c : delMatch.getCandidates()) {
            candsArr.add(Json.createObjectBuilder()
                    .add("user_id", Strings.nullToEmpty(c.getUserId()))
                    .add("username", Strings.nullToEmpty(c.getUsername()))
                    .add("name", Strings.nullToEmpty(c.getName())));
        }
        stepObj.add("delegated_candidates", candsArr);
    }

    private static void addDelegatedStepStageTokens(Set<String> viewerStages,
                                                    List<RouteStepDto> routeSteps,
                                                    Map<String, com.sismics.docs.core.service.WorkflowDelegationService.DelegatedStepMatch> delegatedStepsMap) {
        if (delegatedStepsMap == null || delegatedStepsMap.isEmpty() || routeSteps == null || routeSteps.isEmpty()) {
            return;
        }
        Map<String, String> tokenMap = WorkflowFormUtil.buildLogicalStepTokenMap(routeSteps);
        for (RouteStepDto s : routeSteps) {
            if (delegatedStepsMap.containsKey(s.getId())) {
                String tok = tokenMap.get(s.getId());
                if (tok != null) {
                    viewerStages.add(tok);
                }
            }
        }
    }

    /**
     * Quick-start a workflow directly without pre-creating a document.
     * Creates a Document container (0 files allowed), optionally binds tags and orphan files,
     * and immediately starts the selected workflow model.
     */
    @POST
    @Path("quick_start")
    public Response quickStart(
            @FormParam("routeModelId") String routeModelId,
            @FormParam("title") String title,
            @FormParam("description") String description,
            @FormParam("tags") List<String> tagList,
            @FormParam("files") List<String> fileIdList,
            @FormParam("formData") String formData,
            @FormParam("departmentGroupId") String departmentGroupId) {
        if (!authenticate() || principal.isGuest() || "guest".equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }

        // Validate input
        ValidationUtil.validateRequired(routeModelId, "routeModelId");
        title = ValidationUtil.validateLength(title, "title", 1, 100, false);

        // Verify route model exists and caller has READ permission
        AclDao aclDao = new AclDao();
        RouteModelDao routeModelDao = new RouteModelDao();
        RouteModel routeModel = routeModelDao.getActiveById(routeModelId);
        if (routeModel == null) {
            throw new NotFoundException();
        }
        List<String> targetIdList = getTargetIdList(null);
        if (!canManageWorkflows() && !aclDao.checkPermission(routeModelId, PermType.READ, targetIdList)) {
            throw new ForbiddenClientException();
        }

        // Conditional description required: optional when the workflow model defines custom initiation form fields
        boolean hasInitFields = WorkflowFormUtil.hasFormFields(routeModel.getFormFields());
        if (hasInitFields) {
            description = ValidationUtil.validateLength(description, "description", 0, 4000, true);
        } else {
            description = validateRequiredDescription(description);
        }
        String normalizedFormData;
        try {
            normalizedFormData = WorkflowFormUtil.validateAndNormalizeForInitiation(routeModel.getFormFields(), formData, true);
        } catch (IllegalArgumentException e) {
            throw new ClientException("ValidationError", e.getMessage());
        }

        // Validate optional tags (require WRITE permission on each specified tag)
        Set<String> validTagIds = new HashSet<>();
        if (tagList != null) {
            TagDao tagDao = new TagDao();
            for (String rawTagId : tagList) {
                if (Strings.isNullOrEmpty(rawTagId)) {
                    continue;
                }
                for (String part : rawTagId.split(",")) {
                    String tid = part.trim();
                    if (tid.isEmpty()) {
                        continue;
                    }
                    if (tagDao.getById(tid) == null || !aclDao.checkPermission(tid, PermType.WRITE, targetIdList)) {
                        throw new ForbiddenClientException();
                    }
                    validTagIds.add(tid);
                }
            }
        }

        // Resolve default language
        String language = "eng";
        try {
            String cfgLang = ConfigUtil.getConfigStringValue(ConfigType.DEFAULT_LANGUAGE);
            if (!Strings.isNullOrEmpty(cfgLang) && Constants.SUPPORTED_LANGUAGES.contains(cfgLang)) {
                language = cfgLang;
            }
        } catch (IllegalStateException ignored) {
        }

        // Determine whether any initial files are provided
        boolean hasInitialFiles = false;
        if (fileIdList != null) {
            for (String rawFileId : fileIdList) {
                if (!Strings.isNullOrEmpty(rawFileId) && !rawFileId.replace(",", "").trim().isEmpty()) {
                    hasInitialFiles = true;
                    break;
                }
            }
        }
        if (routeModel.isRequireFiles() && !hasInitialFiles) {
            throw new ClientException("RouteFilesRequired", "At least one file is required to start this workflow");
        }

        // Create the Document container (workflow-only until a file is uploaded)
        Document document = new Document();
        document.setUserId(principal.getId());
        document.setTitle(title);
        document.setDescription(description);
        document.setLanguage(language);
        document.setWorkflowOnly(!hasInitialFiles);
        document.setCreateDate(new Date());
        document = DocumentUtil.createDocument(document, principal.getId());

        // Bind optional tags ONLY when initial files are attached (0-file workflow containers cannot be tagged yet)
        if (hasInitialFiles && !validTagIds.isEmpty()) {
            new TagDao().updateTagList(document.getId(), validTagIds);
        }

        // Attach optional pre-uploaded orphan files
        if (fileIdList != null && !fileIdList.isEmpty()) {
            FileDao fileDao = new FileDao();
            User user = new UserDao().getById(principal.getId());
            int order = 0;
            for (String rawFileId : fileIdList) {
                if (Strings.isNullOrEmpty(rawFileId)) {
                    continue;
                }
                for (String part : rawFileId.split(",")) {
                    String fid = part.trim();
                    if (fid.isEmpty()) {
                        continue;
                    }
                    File file = fileDao.getFile(fid, principal.getId());
                    if (file == null) {
                        throw new NotFoundException();
                    }
                    if (file.getDocumentId() != null) {
                        throw new ClientException("IllegalFile", "File not orphan: " + fid);
                    }
                    if (!ConfigUtil.isFileEncrypt()) {
                        try {
                            java.nio.file.Path oldDir = DirectoryUtil.getStorageDirectory(file);
                            java.nio.file.Path filePath = oldDir.resolve(file.getName());
                            java.nio.file.Path thumbPath = oldDir.resolve(file.getName() + "_thumb");
                            java.nio.file.Path webPath = oldDir.resolve(file.getName() + "_web");
                            file.setDocumentId(document.getId());
                            java.nio.file.Path newDir = DirectoryUtil.getDocumentStorageDirectory(file);
                            if (Files.exists(filePath)) filePath.toFile().renameTo(newDir.resolve(file.getName()).toFile());
                            if (Files.exists(thumbPath)) thumbPath.toFile().renameTo(newDir.resolve(file.getName() + "_thumb").toFile());
                            if (Files.exists(webPath)) webPath.toFile().renameTo(newDir.resolve(file.getName() + "_web").toFile());
                            if (!oldDir.equals(newDir)) {
                                Files.deleteIfExists(oldDir);
                            }
                        } catch (Exception e) {
                            throw new ServerException("AttachError", "Error attaching file to document", e);
                        }
                    } else {
                        file.setDocumentId(document.getId());
                    }
                    file.setOrder(order++);
                    fileDao.update(file);

                    try {
                        java.nio.file.Path storedFile = DirectoryUtil.getStorageDirectory(file).resolve(file.getName());
                        java.nio.file.Path unencryptedFile = EncryptionUtil.decryptFile(storedFile, user.getPrivateKey());
                        FileUtil.startProcessingFile(fid);
                        FileUpdatedAsyncEvent fileUpdatedAsyncEvent = new FileUpdatedAsyncEvent();
                        fileUpdatedAsyncEvent.setUserId(principal.getId());
                        fileUpdatedAsyncEvent.setLanguage(document.getLanguage());
                        fileUpdatedAsyncEvent.setFileId(file.getId());
                        fileUpdatedAsyncEvent.setUnencryptedFile(unencryptedFile);
                        ThreadLocalContext.get().addAsyncEvent(fileUpdatedAsyncEvent);
                    } catch (Exception e) {
                        throw new ServerException("AttachError", "Error attaching file to document", e);
                    }
                }
            }
        }

        // Raise document created event
        DocumentCreatedAsyncEvent documentCreatedAsyncEvent = new DocumentCreatedAsyncEvent();
        documentCreatedAsyncEvent.setUserId(principal.getId());
        documentCreatedAsyncEvent.setDocumentId(document.getId());
        ThreadLocalContext.get().addAsyncEvent(documentCreatedAsyncEvent);

        // Start the route on this document
        RouteStepDto routeStepDto = startRouteOnDocument(routeModel, document.getId(), description, normalizedFormData, departmentGroupId);

        JsonObjectBuilder step = routeStepDto.toJson();
        addTransitionFlags(step, routeStepDto, targetIdList);
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("document_id", document.getId())
                .add("route_step", step);
        return Response.ok().entity(response.build()).build();
    }

    /**
     * External workflow trigger endpoint (application/json).
     * Supports self initiation or ADMIN/Workflow Manager on-behalf-of initiation via initiator_username,
     * and optional pre-uploaded file_ids.
     */
    @POST
    @Path("trigger/{idOrSlug: [a-zA-Z0-9\\-_]+}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces("application/json; charset=UTF-8")
    public Response triggerJson(@PathParam("idOrSlug") String idOrSlug, String payloadJson) {
        return executeExternalTrigger(idOrSlug, payloadJson, java.util.Collections.emptyList());
    }

    /**
     * External workflow trigger endpoint (multipart/form-data).
     * Accepts a "payload" JSON part and 0..N binary "files" parts in a single atomic request
     * (all validation & quota checks run before creating the document or persisting files).
     */
    @POST
    @Path("trigger/{idOrSlug: [a-zA-Z0-9\\-_]+}")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces("application/json; charset=UTF-8")
    public Response triggerMultipart(
            @PathParam("idOrSlug") String idOrSlug,
            @FormDataParam("payload") String payloadJson,
            @FormDataParam("files") List<FormDataBodyPart> fileParts) {
        return executeExternalTrigger(idOrSlug, payloadJson, fileParts != null ? fileParts : java.util.Collections.emptyList());
    }

    private static class StagedUpload {
        final String fileName;
        final java.nio.file.Path tempPath;
        final long size;

        StagedUpload(String fileName, java.nio.file.Path tempPath, long size) {
            this.fileName = fileName;
            this.tempPath = tempPath;
            this.size = size;
        }
    }

    private Response executeExternalTrigger(String idOrSlug, String payloadJson, List<FormDataBodyPart> fileParts) {
        if (!authenticate() || principal.isGuest() || "guest".equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }

        if (Strings.isNullOrEmpty(payloadJson)) {
            throw new ClientException("ValidationError", "JSON payload is required");
        }

        JsonObject payload;
        try (JsonReader reader = Json.createReader(new StringReader(payloadJson))) {
            payload = reader.readObject();
        } catch (Exception e) {
            throw new ClientException("ValidationError", "Invalid JSON payload: " + e.getMessage());
        }

        // 1. Resolve RouteModel by ID or api_slug and enforce api_enabled=true
        RouteModelDao routeModelDao = new RouteModelDao();
        RouteModel routeModel = routeModelDao.getActiveByIdOrSlug(idOrSlug);
        if (routeModel == null) {
            throw new NotFoundException();
        }
        if (!routeModel.isApiEnabled()) {
            throw new WebApplicationException(
                    Response.status(Response.Status.FORBIDDEN)
                            .entity(Json.createObjectBuilder()
                                    .add("type", "RouteApiDisabled")
                                    .add("message", "External API trigger is not enabled for this workflow")
                                    .build())
                            .build());
        }

        // 2. Resolve caller vs on-behalf-of initiator
        UserDao userDao = new UserDao();
        AclDao aclDao = new AclDao();
        boolean isManager = canManageWorkflows();
        String requestedInitiator = payload.containsKey("initiator_username") && !payload.isNull("initiator_username")
                ? payload.getString("initiator_username", "").trim()
                : "";
        boolean onBehalf = !requestedInitiator.isEmpty() && !requestedInitiator.equalsIgnoreCase(principal.getName());

        User initiatorUser;
        if (onBehalf) {
            if (!isManager) {
                throw new ForbiddenClientException();
            }
            initiatorUser = userDao.getActiveByUsername(requestedInitiator);
            if (initiatorUser == null || initiatorUser.getDisableDate() != null
                    || "guest".equalsIgnoreCase(initiatorUser.getUsername())) {
                throw new ClientException("UserNotFound", "Initiator user not found or disabled: " + requestedInitiator);
            }
        } else {
            List<String> callerTargets = getTargetIdList(null);
            if (!isManager && !aclDao.checkPermission(routeModel.getId(), PermType.READ, callerTargets)) {
                throw new ForbiddenClientException();
            }
            initiatorUser = userDao.getById(principal.getId());
            if (initiatorUser == null || initiatorUser.getDisableDate() != null) {
                throw new ForbiddenClientException();
            }
        }

        // 3. Validate title, description, form_data, department, tags, and pre-uploaded file_ids
        String title = payload.containsKey("title") && !payload.isNull("title") ? payload.getString("title", "") : null;
        title = ValidationUtil.validateLength(title, "title", 1, 100, false);

        String externalRef = payload.containsKey("external_ref") && !payload.isNull("external_ref")
                ? payload.getString("external_ref", "").trim()
                : null;
        externalRef = ValidationUtil.validateLength(externalRef, "external_ref", 0, 120, true);

        String description = payload.containsKey("description") && !payload.isNull("description")
                ? payload.getString("description", "")
                : null;
        boolean hasInitFields = WorkflowFormUtil.hasFormFields(routeModel.getFormFields());
        if (hasInitFields) {
            description = ValidationUtil.validateLength(description, "description", 0, 4000, true);
        } else {
            description = validateRequiredDescription(description);
        }

        String rawFormData = null;
        if (payload.containsKey("form_data") && !payload.isNull("form_data")) {
            JsonValue fv = payload.get("form_data");
            if (fv.getValueType() == JsonValue.ValueType.OBJECT) {
                rawFormData = fv.toString();
            } else if (fv.getValueType() == JsonValue.ValueType.STRING) {
                rawFormData = ((JsonString) fv).getString();
            } else {
                throw new ClientException("ValidationError", "form_data must be a JSON object");
            }
        }
        String normalizedFormData;
        try {
            normalizedFormData = WorkflowFormUtil.validateAndNormalizeForInitiation(routeModel.getFormFields(), rawFormData, true);
        } catch (IllegalArgumentException e) {
            throw new ClientException("ValidationError", e.getMessage());
        }

        String department = payload.containsKey("department") && !payload.isNull("department")
                ? payload.getString("department", "").trim()
                : (payload.containsKey("department_group_id") && !payload.isNull("department_group_id")
                ? payload.getString("department_group_id", "").trim() : null);

        // Pre-validate optional tags
        Set<String> validTagIds = new HashSet<>();
        if (payload.containsKey("tags") && !payload.isNull("tags")
                && payload.get("tags").getValueType() == JsonValue.ValueType.ARRAY) {
            List<String> callerTargets = getTargetIdList(null);
            TagDao tagDao = new TagDao();
            JsonArray tagArr = payload.getJsonArray("tags");
            for (int i = 0; i < tagArr.size(); i++) {
                if (tagArr.get(i).getValueType() != JsonValue.ValueType.STRING) continue;
                String tid = tagArr.getString(i).trim();
                if (tid.isEmpty()) continue;
                if (tagDao.getById(tid) == null || (!isManager && !aclDao.checkPermission(tid, PermType.WRITE, callerTargets))) {
                    throw new ForbiddenClientException();
                }
                validTagIds.add(tid);
            }
        }

        // Pre-validate optional pre-uploaded file_ids
        List<String> preUploadedFileIds = new ArrayList<>();
        if (payload.containsKey("file_ids") && !payload.isNull("file_ids")
                && payload.get("file_ids").getValueType() == JsonValue.ValueType.ARRAY) {
            FileDao fileDao = new FileDao();
            JsonArray fidArr = payload.getJsonArray("file_ids");
            for (int i = 0; i < fidArr.size(); i++) {
                if (fidArr.get(i).getValueType() != JsonValue.ValueType.STRING) continue;
                String fid = fidArr.getString(i).trim();
                if (fid.isEmpty()) continue;
                File f = fileDao.getFile(fid, principal.getId());
                if (f == null && onBehalf) {
                    f = fileDao.getFile(fid, initiatorUser.getId());
                }
                if (f == null) {
                    throw new NotFoundException();
                }
                if (f.getDocumentId() != null) {
                    throw new ClientException("IllegalFile", "File not orphan: " + fid);
                }
                preUploadedFileIds.add(fid);
            }
        }

        // Stage multipart files to temporary storage BEFORE creating any DB records
        List<StagedUpload> stagedUploads = new ArrayList<>();
        long totalStagedBytes = 0L;
        boolean persisted = false;
        try {
            for (FormDataBodyPart part : fileParts) {
                if (part == null) continue;
                String rawName = (part.getContentDisposition() != null && part.getContentDisposition().getFileName() != null)
                        ? URLDecoder.decode(part.getContentDisposition().getFileName(), StandardCharsets.UTF_8)
                        : "attachment";
                if (Strings.isNullOrEmpty(rawName)) {
                    rawName = "attachment";
                }
                java.nio.file.Path tmp = com.sismics.docs.core.model.context.AppContext.getInstance()
                        .getFileService().createTemporaryFile(rawName);
                try (InputStream is = part.getValueAs(InputStream.class)) {
                    Files.copy(is, tmp, StandardCopyOption.REPLACE_EXISTING);
                }
                long sz = Files.size(tmp);
                totalStagedBytes += sz;
                stagedUploads.add(new StagedUpload(rawName, tmp, sz));
            }

            boolean hasInitialFiles = !preUploadedFileIds.isEmpty() || !stagedUploads.isEmpty();
            if (routeModel.isRequireFiles() && !hasInitialFiles) {
                throw new ClientException("RouteFilesRequired", "At least one file is required to start this workflow");
            }

            // Pre-check target user's storage quota before creating document or files
            if (totalStagedBytes > 0 && initiatorUser.getStorageQuota() != null && initiatorUser.getStorageQuota() > 0) {
                long currentStorage = initiatorUser.getStorageCurrent() != null ? initiatorUser.getStorageCurrent() : 0L;
                if (currentStorage + totalStagedBytes > initiatorUser.getStorageQuota()) {
                    throw new ClientException("QuotaReached", "Storage quota exceeded for initiator: " + initiatorUser.getUsername());
                }
            }

            // Resolve default language
            String language = "eng";
            try {
                String cfgLang = ConfigUtil.getConfigStringValue(ConfigType.DEFAULT_LANGUAGE);
                if (!Strings.isNullOrEmpty(cfgLang) && Constants.SUPPORTED_LANGUAGES.contains(cfgLang)) {
                    language = cfgLang;
                }
            } catch (IllegalStateException ignored) {
            }

            // 4. Create document owned by initiatorUser
            Document document = new Document();
            document.setUserId(initiatorUser.getId());
            document.setTitle(title);
            document.setDescription(description);
            document.setLanguage(language);
            document.setWorkflowOnly(!hasInitialFiles);
            document.setCreateDate(new Date());
            document = DocumentUtil.createDocument(document, initiatorUser.getId());

            if (hasInitialFiles && !validTagIds.isEmpty()) {
                new TagDao().updateTagList(document.getId(), validTagIds);
            }

            // Attach pre-uploaded orphan files
            int attachedCount = 0;
            if (!preUploadedFileIds.isEmpty()) {
                FileDao fileDao = new FileDao();
                User callerUser = userDao.getById(principal.getId());
                int order = 0;
                for (String fid : preUploadedFileIds) {
                    File file = fileDao.getFile(fid, principal.getId());
                    User fileOwner = callerUser;
                    if (file == null && onBehalf) {
                        file = fileDao.getFile(fid, initiatorUser.getId());
                        fileOwner = initiatorUser;
                    }
                    if (!ConfigUtil.isFileEncrypt()) {
                        java.nio.file.Path oldDir = DirectoryUtil.getStorageDirectory(file);
                        java.nio.file.Path filePath = oldDir.resolve(file.getName());
                        java.nio.file.Path thumbPath = oldDir.resolve(file.getName() + "_thumb");
                        java.nio.file.Path webPath = oldDir.resolve(file.getName() + "_web");
                        file.setDocumentId(document.getId());
                        java.nio.file.Path newDir = DirectoryUtil.getDocumentStorageDirectory(file);
                        if (Files.exists(filePath)) filePath.toFile().renameTo(newDir.resolve(file.getName()).toFile());
                        if (Files.exists(thumbPath)) thumbPath.toFile().renameTo(newDir.resolve(file.getName() + "_thumb").toFile());
                        if (Files.exists(webPath)) webPath.toFile().renameTo(newDir.resolve(file.getName() + "_web").toFile());
                        if (!oldDir.equals(newDir)) {
                            Files.deleteIfExists(oldDir);
                        }
                    } else {
                        file.setDocumentId(document.getId());
                    }
                    file.setOrder(order++);
                    fileDao.update(file);

                    java.nio.file.Path storedFile = DirectoryUtil.getStorageDirectory(file).resolve(file.getName());
                    java.nio.file.Path unencryptedFile = EncryptionUtil.decryptFile(storedFile, fileOwner.getPrivateKey());
                    FileUtil.startProcessingFile(fid);
                    FileUpdatedAsyncEvent fileUpdatedAsyncEvent = new FileUpdatedAsyncEvent();
                    fileUpdatedAsyncEvent.setUserId(initiatorUser.getId());
                    fileUpdatedAsyncEvent.setLanguage(document.getLanguage());
                    fileUpdatedAsyncEvent.setFileId(file.getId());
                    fileUpdatedAsyncEvent.setUnencryptedFile(unencryptedFile);
                    ThreadLocalContext.get().addAsyncEvent(fileUpdatedAsyncEvent);
                    attachedCount++;
                }
            }

            // Persist multipart files under initiatorUser
            for (StagedUpload su : stagedUploads) {
                FileUtil.createFile(su.fileName, null, su.tempPath, su.size, document.getLanguage(),
                        initiatorUser.getId(), document.getId());
                attachedCount++;
            }

            DocumentCreatedAsyncEvent documentCreatedAsyncEvent = new DocumentCreatedAsyncEvent();
            documentCreatedAsyncEvent.setUserId(initiatorUser.getId());
            documentCreatedAsyncEvent.setDocumentId(document.getId());
            ThreadLocalContext.get().addAsyncEvent(documentCreatedAsyncEvent);

            // 5. Start route resolving dynamic managers/departments from initiatorUser
            RouteStepDto routeStepDto = startRouteOnDocument(routeModel, document.getId(), description,
                    normalizedFormData, department, initiatorUser.getId(), externalRef, "API");
            persisted = true;

            if (onBehalf) {
                com.sismics.docs.core.util.AuditLogUtil.create(document, AuditLogType.UPDATE,
                        principal.getId(),
                        "Triggered via API by " + principal.getName() + " on behalf of " + initiatorUser.getUsername());
            }

            JsonObjectBuilder step = routeStepDto.toJson();
            addTransitionFlags(step, routeStepDto, getTargetIdList(null));
            JsonObjectBuilder resp = Json.createObjectBuilder()
                    .add("status", "ok")
                    .add("route_id", routeStepDto.getRouteId())
                    .add("document_id", document.getId())
                    .add("route_model_id", routeModel.getId())
                    .add("api_slug", Strings.nullToEmpty(routeModel.getApiSlug()))
                    .add("external_ref", Strings.nullToEmpty(externalRef))
                    .add("initiator_username", initiatorUser.getUsername())
                    .add("triggered_by", principal.getName())
                    .add("file_count", attachedCount)
                    .add("route_step", step);
            return Response.ok().entity(resp.build()).build();
        } catch (WebApplicationException e) {
            throw e;
        } catch (Exception e) {
            throw new ServerException("TriggerError", "Error triggering workflow via API: " + e.getMessage(), e);
        } finally {
            if (!persisted) {
                for (StagedUpload su : stagedUploads) {
                    try {
                        Files.deleteIfExists(su.tempPath);
                    } catch (Exception ignored) {
                    }
                }
            }
        }
    }

    /**
     * Validates that a workflow initiation description (plain text or HTML from rich editor) is non-empty and within 4000 chars.
     */
    private static String validateRequiredDescription(String description) {
        description = ValidationUtil.validateLength(description, "description", 1, 4000, false);
        String plain = stripHtmlTags(description)
                .replace("&nbsp;", " ")
                .trim();
        if (plain.isEmpty()) {
            throw new ClientException("ValidationError", "description must not be empty");
        }
        return description;
    }

    /**
     * Strips simple {@code <...>} HTML tag sequences in linear O(n) time without polynomial regex backtracking.
     */
    private static String stripHtmlTags(String input) {
        int len = input.length();
        StringBuilder out = new StringBuilder(len);
        int i = 0;
        while (i < len) {
            char c = input.charAt(i);
            if (c == '<') {
                int close = input.indexOf('>', i + 1);
                if (close == -1) {
                    out.append(input, i, len);
                    break;
                }
                if (close > i + 1) {
                    out.append(' ');
                    i = close + 1;
                    continue;
                }
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    /**
     * Snapshots a RouteModel onto a Document, initializes the first step's ACL, and optionally sends email.
     */
    private RouteStepDto startRouteOnDocument(RouteModel routeModel, String documentId, String description, String formData, String departmentGroupId) {
        return startRouteOnDocument(routeModel, documentId, description, formData, departmentGroupId, principal.getId(), null, "WEB");
    }

    private RouteStepDto startRouteOnDocument(RouteModel routeModel, String documentId, String description, String formData, String departmentGroupId, String initiatorUserId, String externalRef, String triggerSource) {
        RouteStepDao routeStepDao = new RouteStepDao();
        JsonObject formDataObj = WorkflowFormUtil.parseObjectOrEmpty(formData);
        UserDao userDao = new UserDao();
        GroupDao groupDao = new GroupDao();

        JsonArray stepsJson;
        try (JsonReader reader = Json.createReader(new StringReader(routeModel.getSteps()))) {
            stepsJson = reader.readArray();
        }

        // Check if any step (default target or conditional target_rules) uses an applicant-org-unit dynamic target
        boolean usesApplicantOrgUnit = false;
        for (int i = 0; i < stepsJson.size(); i++) {
            JsonObject step = stepsJson.getJsonObject(i);
            JsonObject target = step.getJsonObject("target");
            String tType = target != null ? target.getString("type", "") : "";
            if ("DEPARTMENT_MANAGER".equals(tType) || "ORG_MANAGER".equals(tType) || "RANK_MANAGER".equals(tType)) {
                usesApplicantOrgUnit = true;
                break;
            }
            if (step.containsKey("target_rules") && !step.isNull("target_rules")
                    && step.get("target_rules").getValueType() == JsonValue.ValueType.ARRAY) {
                JsonArray rules = step.getJsonArray("target_rules");
                for (int ri = 0; ri < rules.size(); ri++) {
                    JsonObject rTarget = rules.getJsonObject(ri).getJsonObject("target");
                    String rtType = rTarget != null ? rTarget.getString("type", "") : "";
                    if ("DEPARTMENT_MANAGER".equals(rtType) || "ORG_MANAGER".equals(rtType) || "RANK_MANAGER".equals(rtType)) {
                        usesApplicantOrgUnit = true;
                        break;
                    }
                }
                if (usesApplicantOrgUnit) {
                    break;
                }
            }
        }
        String selectedDeptId = null;
        String selectedDeptName = null;
        if (usesApplicantOrgUnit) {
            List<com.sismics.docs.core.dao.dto.GroupDto> leafOrgUnits = groupDao.findEffectiveLeafOrgUnitsByUserId(initiatorUserId);
            if (leafOrgUnits.size() == 1) {
                selectedDeptId = leafOrgUnits.get(0).getId();
                selectedDeptName = leafOrgUnits.get(0).getName();
            } else if (leafOrgUnits.size() >= 2) {
                String trimmedDeptId = Strings.nullToEmpty(departmentGroupId).trim();
                for (com.sismics.docs.core.dao.dto.GroupDto d : leafOrgUnits) {
                    if (d.getId().equals(trimmedDeptId) || (d.getName() != null && d.getName().equalsIgnoreCase(trimmedDeptId))) {
                        selectedDeptId = d.getId();
                        selectedDeptName = d.getName();
                        break;
                    }
                }
                if (selectedDeptId == null) {
                    throw new ClientException("DepartmentRequired", "Please select the department you are submitting this workflow on behalf of");
                }
            }
            // If leafOrgUnits.isEmpty() (N == 0): proceed without blocking; dynamic org steps become UNASSIGNED
        }

        Route route = new Route()
                .setDocumentId(documentId)
                .setRouteModelId(routeModel.getId())
                .setName(routeModel.getName())
                .setVersion(routeModel.getVersion())
                .setDescription(description)
                .setFormFields(routeModel.getFormFields())
                .setFormData(formData)
                .setHeader(routeModel.getHeader())
                .setFooter(routeModel.getFooter())
                .setDepartmentGroupId(selectedDeptId)
                .setDepartmentName(selectedDeptName)
                .setExternalRef(Strings.emptyToNull(externalRef))
                .setTriggerSource(Strings.isNullOrEmpty(triggerSource) ? "WEB" : triggerSource)
                .setDocxTemplateId(routeModel.getDocxTemplateId())
                .setDocxTemplateName(routeModel.getDocxTemplateName())
                .setDocxAppendHistory(routeModel.isDocxAppendHistory())
                .setSharePdfMode("STANDARD")
                .setShareAppendHistory(routeModel.isDocxAppendHistory());
        RouteDao routeDao = new RouteDao();
        routeDao.create(route, initiatorUserId);

        // Create the steps (evaluating initiation-time conditions, snapshotting deferred rules, and expanding FORM_TARGETS)
        Set<String> priorStepFieldKeys = new HashSet<>();
        List<RouteStep> preparedSteps = new ArrayList<>();
        List<String> autoSkipReasons = new ArrayList<>(); // null, "AUTO_SKIPPED_CONDITION", or "AUTO_SKIPPED_NO_TARGET"
        int nonSkippedCount = 0;
        int conditionEligibleCount = 0;
        int nextOrder = 0;

        for (int idx = 0; idx < stepsJson.size(); idx++) {
            JsonObject step = stepsJson.getJsonObject(idx);
            JsonObject defaultTarget = step.getJsonObject("target");
            JsonObject stepCondition = (step.containsKey("step_condition") && !step.isNull("step_condition")
                    && step.get("step_condition").getValueType() == JsonValue.ValueType.OBJECT)
                    ? com.sismics.docs.core.util.WorkflowRoutingRuleEvaluator.validateAndNormalizeConditionGroup(step.getJsonObject("step_condition"))
                    : null;
            JsonArray targetRules = (step.containsKey("target_rules") && !step.isNull("target_rules")
                    && step.get("target_rules").getValueType() == JsonValue.ValueType.ARRAY)
                    ? step.getJsonArray("target_rules")
                    : null;

            String transitions = step.containsKey("transitions") ? step.getJsonArray("transitions").toString() : null;
            boolean allowUpload = step.getBoolean("allow_upload", false);
            boolean requireUpload = step.getBoolean("require_upload", false);
            boolean skipIfSame = idx > 0 && step.getBoolean("skip_if_same_as_previous", false);
            boolean skipIfUnassigned = step.getBoolean("skip_if_unassigned", false);
            RouteStepType stepType = RouteStepType.valueOf(step.getString("type"));
            boolean allowReject = stepType == RouteStepType.APPROVE && step.getBoolean("allow_reject", true);
            boolean allowReassign = step.getBoolean("allow_reassign", false);
            String stepFormFields = null;
            if (step.containsKey("form_fields") && !step.isNull("form_fields") && step.get("form_fields").getValueType() == JsonValue.ValueType.ARRAY) {
                JsonArray ffArr = step.getJsonArray("form_fields");
                if (!ffArr.isEmpty()) {
                    stepFormFields = WorkflowFormUtil.validateAndNormalizeFieldsArray(ffArr).toString();
                }
            }

            // Determine whether any rule or dynamic target references a field filled in an earlier step
            Set<String> referencedFields = com.sismics.docs.core.util.WorkflowRoutingRuleEvaluator.extractReferencedFields(stepCondition, targetRules);
            if ("FORM_USER".equals(defaultTarget.getString("type", "")) || "FORM_TARGETS".equals(defaultTarget.getString("type", ""))) {
                referencedFields.add(defaultTarget.getString("name", ""));
            }
            if (targetRules != null) {
                for (int ri = 0; ri < targetRules.size(); ri++) {
                    JsonObject rt = targetRules.getJsonObject(ri).getJsonObject("target");
                    if (rt != null && ("FORM_USER".equals(rt.getString("type", "")) || "FORM_TARGETS".equals(rt.getString("type", "")))) {
                        referencedFields.add(rt.getString("name", ""));
                    }
                }
            }
            boolean dependsOnPriorStep = false;
            for (String rf : referencedFields) {
                if (priorStepFieldKeys.contains(rf)) {
                    dependsOnPriorStep = true;
                    break;
                }
            }

            if (stepType == RouteStepType.ACTIVATE_DELEGATION) {
                JsonObjectBuilder delSnap = Json.createObjectBuilder()
                        .add("initiator_user_id", Strings.nullToEmpty(initiatorUserId));
                if (step.containsKey("delegation_config") && !step.isNull("delegation_config")
                        && step.get("delegation_config").getValueType() == JsonValue.ValueType.OBJECT) {
                    delSnap.add("delegation_config", step.getJsonObject("delegation_config"));
                }
                if (stepCondition != null) {
                    delSnap.add("step_condition", stepCondition);
                }
                RouteStep delStep = new RouteStep()
                        .setRouteId(route.getId())
                        .setName(step.getString("name"))
                        .setOrder(nextOrder++)
                        .setType(stepType)
                        .setTransitions(transitions)
                        .setAllowUpload(false)
                        .setRequireUpload(false)
                        .setSkipIfSameAsPrevious(false)
                        .setAllowReject(false)
                        .setAllowReassign(false)
                        .setFormFields(null)
                        .setRoutingRules(delSnap.build().toString())
                        .setTargetId(initiatorUserId);
                preparedSteps.add(delStep);
                autoSkipReasons.add(null);
                conditionEligibleCount++;
                nonSkippedCount++;
                continue;
            }

            if (dependsOnPriorStep) {
                // Defer rule evaluation & FORM_TARGETS expansion until advancement when prior steps have completed
                String placeholderTargetId = resolveSingleOrFallbackTargetId(
                        defaultTarget, formDataObj, initiatorUserId, selectedDeptId, groupDao, userDao, true);
                String snapshotJson = buildRoutingRulesSnapshot(
                        stepCondition, targetRules, defaultTarget,
                        step.getString("multi_mode", "PARALLEL"),
                        step.getString("parallel_mode", "ALL"),
                        step.getString("group_expand_mode", "GROUP_MANAGER"),
                        skipIfUnassigned, initiatorUserId, selectedDeptId);
                RouteStep deferred = new RouteStep()
                        .setRouteId(route.getId())
                        .setName(step.getString("name"))
                        .setOrder(nextOrder++)
                        .setType(stepType)
                        .setTransitions(transitions)
                        .setAllowUpload(allowUpload)
                        .setRequireUpload(requireUpload)
                        .setSkipIfSameAsPrevious(skipIfSame)
                        .setAllowReject(allowReject)
                        .setAllowReassign(allowReassign)
                        .setFormFields(stepFormFields)
                        .setRoutingRules(snapshotJson)
                        .setTargetId(placeholderTargetId);
                preparedSteps.add(deferred);
                autoSkipReasons.add(null);
                conditionEligibleCount++;
                nonSkippedCount++;
            } else {
                // Evaluate step_condition immediately against initiation form data
                boolean conditionMatched = com.sismics.docs.core.util.WorkflowRoutingRuleEvaluator.evaluateConditionGroup(stepCondition, formDataObj);
                if (!conditionMatched) {
                    String fallbackId = resolveSingleOrFallbackTargetId(
                            defaultTarget, formDataObj, initiatorUserId, selectedDeptId, groupDao, userDao, true);
                    RouteStep skippedStep = new RouteStep()
                            .setRouteId(route.getId())
                            .setName(step.getString("name"))
                            .setOrder(nextOrder++)
                            .setType(stepType)
                            .setTransitions(transitions)
                            .setAllowUpload(allowUpload)
                            .setRequireUpload(requireUpload)
                            .setSkipIfSameAsPrevious(skipIfSame)
                            .setAllowReject(allowReject)
                            .setAllowReassign(allowReassign)
                            .setFormFields(stepFormFields)
                            .setTargetId(fallbackId);
                    preparedSteps.add(skippedStep);
                    autoSkipReasons.add("AUTO_SKIPPED_CONDITION");
                } else {
                    conditionEligibleCount++;
                    JsonObject matchedRule = com.sismics.docs.core.util.WorkflowRoutingRuleEvaluator.findFirstMatchingTargetRule(targetRules, formDataObj);
                    JsonObject effectiveSpec = matchedRule != null ? matchedRule : step;
                    JsonObject effectiveTarget = effectiveSpec.getJsonObject("target");
                    String multiMode = effectiveSpec.getString("multi_mode", step.getString("multi_mode", "PARALLEL")).toUpperCase(java.util.Locale.ROOT);
                    String parallelMode = effectiveSpec.getString("parallel_mode", step.getString("parallel_mode", "ALL")).toUpperCase(java.util.Locale.ROOT);
                    String groupExpandMode = effectiveSpec.getString("group_expand_mode", step.getString("group_expand_mode", "GROUP_MANAGER")).toUpperCase(java.util.Locale.ROOT);

                    List<String> resolvedIds = resolveTargetIdsForSpec(
                            effectiveTarget, groupExpandMode, formDataObj, initiatorUserId, selectedDeptId, groupDao, userDao, false);
                    boolean isParallel = "FORM_TARGETS".equals(effectiveTarget.getString("type", ""))
                            && "PARALLEL".equals(multiMode) && resolvedIds.size() > 1;
                    String pgUuid = isParallel ? java.util.UUID.randomUUID().toString() : null;

                    for (int ti = 0; ti < resolvedIds.size(); ti++) {
                        String tid = resolvedIds.get(ti);
                        if (tid == null) {
                            throw new ClientException("InvalidRouteModel", "A step has an invalid target");
                        }
                        RouteStep rs = new RouteStep()
                                .setRouteId(route.getId())
                                .setName(step.getString("name"))
                                .setOrder(nextOrder++)
                                .setType(stepType)
                                .setTransitions(transitions)
                                .setAllowUpload(allowUpload)
                                .setRequireUpload(requireUpload)
                                .setSkipIfSameAsPrevious(isParallel ? false : skipIfSame)
                                .setAllowReject(allowReject)
                                .setAllowReassign(allowReassign)
                                .setFormFields(stepFormFields)
                                .setParallelGroup(pgUuid)
                                .setParallelMode(isParallel ? parallelMode : null)
                                .setTargetId(tid);
                        boolean willSkipUnassigned = skipIfUnassigned && RoutingUtil.UNASSIGNED_TARGET_ID.equals(tid);
                        if (!willSkipUnassigned) {
                            nonSkippedCount++;
                        }
                        preparedSteps.add(rs);
                        autoSkipReasons.add(willSkipUnassigned ? "AUTO_SKIPPED_NO_TARGET" : null);
                    }
                }
            }

            // Record this step's form field keys so later steps can detect prior-step dependencies
            if (stepFormFields != null) {
                JsonArray sff = WorkflowFormUtil.parseArrayOrEmpty(stepFormFields);
                for (int sfi = 0; sfi < sff.size(); sfi++) {
                    String sk = sff.getJsonObject(sfi).getString("key", "").trim();
                    if (!sk.isEmpty()) {
                        priorStepFieldKeys.add(sk);
                    }
                }
            }
        }

        // Guardrail: if ALL steps were skipped by step_condition at initiation, block initiation
        if (conditionEligibleCount == 0) {
            throw new ClientException("NoExecutableSteps", "No workflow steps match the submitted form conditions");
        }

        // Guardrail: if ALL condition-eligible steps would be auto-skipped as UNASSIGNED, keep the last eligible step UNASSIGNED
        int lastEligibleIdx = -1;
        for (int i = preparedSteps.size() - 1; i >= 0; i--) {
            if (!"AUTO_SKIPPED_CONDITION".equals(autoSkipReasons.get(i))) {
                lastEligibleIdx = i;
                break;
            }
        }

        Date skipNow = new Date();
        for (int i = 0; i < preparedSteps.size(); i++) {
            RouteStep routeStep = preparedSteps.get(i);
            String skipReason = autoSkipReasons.get(i);
            if ("AUTO_SKIPPED_CONDITION".equals(skipReason)) {
                routeStep.setEndDate(skipNow);
                routeStep.setTransition(RouteStepTransition.SKIPPED);
                routeStep.setComment("AUTO_SKIPPED_CONDITION");
            } else if ("AUTO_SKIPPED_NO_TARGET".equals(skipReason) && (nonSkippedCount > 0 || i != lastEligibleIdx)) {
                routeStep.setEndDate(skipNow);
                routeStep.setTransition(RouteStepTransition.SKIPPED);
                routeStep.setComment("AUTO_SKIPPED_NO_TARGET");
            }
            routeStepDao.create(routeStep);
        }

        // Auto-process any leading NOTIFY / conditional / same-reviewer steps before returning active steps
        advanceAndEvaluateNextSteps(documentId, route.getId(), routeStepDao, initiatorUserId, false, false);

        // Initialize ACLs & notifications on all leading active steps (single or parallel batch)
        List<RouteStepDto> leadingSteps = routeStepDao.getCurrentSteps(documentId);
        RoutingUtil.updateAclBatch(documentId, leadingSteps, java.util.Collections.emptyList(), initiatorUserId);
        RoutingUtil.sendRouteStepsEmail(documentId, leadingSteps);
        return leadingSteps.isEmpty() ? null : leadingSteps.get(0);
    }

    private static String buildRoutingRulesSnapshot(JsonObject stepCondition, JsonArray targetRules,
                                                    JsonObject defaultTarget, String multiMode,
                                                    String parallelMode, String groupExpandMode,
                                                    boolean skipIfUnassigned, String initiatorUserId,
                                                    String selectedDeptId) {
        JsonObjectBuilder b = Json.createObjectBuilder()
                .add("default_target", defaultTarget)
                .add("multi_mode", Strings.nullToEmpty(multiMode).isEmpty() ? "PARALLEL" : multiMode)
                .add("parallel_mode", Strings.nullToEmpty(parallelMode).isEmpty() ? "ALL" : parallelMode)
                .add("group_expand_mode", Strings.nullToEmpty(groupExpandMode).isEmpty() ? "GROUP_MANAGER" : groupExpandMode)
                .add("skip_if_unassigned", skipIfUnassigned)
                .add("initiator_user_id", Strings.nullToEmpty(initiatorUserId))
                .add("department_group_id", Strings.nullToEmpty(selectedDeptId));
        if (stepCondition != null) {
            b.add("step_condition", stepCondition);
        }
        if (targetRules != null && !targetRules.isEmpty()) {
            b.add("target_rules", targetRules);
        }
        return b.build().toString();
    }

    private static String resolveSingleOrFallbackTargetId(JsonObject target, JsonObject formDataObj,
                                                          String initiatorUserId, String selectedDeptId,
                                                          GroupDao groupDao, UserDao userDao, boolean allowUnassignedFallback) {
        List<String> ids = resolveTargetIdsForSpec(target, "GROUP_MANAGER", formDataObj, initiatorUserId, selectedDeptId, groupDao, userDao, allowUnassignedFallback);
        return ids.isEmpty() ? RoutingUtil.UNASSIGNED_TARGET_ID : ids.get(0);
    }

    /**
     * Resolves a target spec (static USER/GROUP, dynamic manager, FORM_USER, or FORM_TARGETS) into a deduplicated list of target IDs.
     */
    private static List<String> resolveTargetIdsForSpec(JsonObject target, String groupExpandMode, JsonObject formDataObj,
                                                        String initiatorUserId, String selectedDeptId,
                                                        GroupDao groupDao, UserDao userDao, boolean allowUnassignedFallback) {
        String targetTypeStr = target.getString("type");
        String targetName = target.getString("name");
        if ("FORM_TARGETS".equals(targetTypeStr)) {
            Set<String> resolved = new java.util.LinkedHashSet<>();
            if (formDataObj != null && formDataObj.containsKey(targetName) && !formDataObj.isNull(targetName)
                    && formDataObj.get(targetName).getValueType() == JsonValue.ValueType.ARRAY) {
                JsonArray picked = formDataObj.getJsonArray(targetName);
                boolean expandToGroup = "GROUP".equalsIgnoreCase(groupExpandMode);
                for (int i = 0; i < picked.size(); i++) {
                    if (picked.get(i).getValueType() != JsonValue.ValueType.OBJECT) {
                        continue;
                    }
                    JsonObject item = picked.getJsonObject(i);
                    String tType = item.getString("type", "").trim().toUpperCase(java.util.Locale.ROOT);
                    String tName = item.getString("name", "").trim();
                    if ("USER".equals(tType)) {
                        User u = userDao.getActiveByUsername(tName);
                        if (u != null && u.getDisableDate() == null) {
                            resolved.add(u.getId());
                        }
                    } else if ("GROUP".equals(tType)) {
                        com.sismics.docs.core.model.jpa.Group grp = groupDao.getActiveByName(tName);
                        if (grp != null) {
                            if (expandToGroup) {
                                resolved.add(grp.getId());
                            } else {
                                String mgrId = resolveGroupManagerTargetId(grp.getId(), initiatorUserId, groupDao, userDao);
                                resolved.add(mgrId);
                            }
                        }
                    }
                }
            }
            if (resolved.isEmpty()) {
                return java.util.Collections.singletonList(RoutingUtil.UNASSIGNED_TARGET_ID);
            }
            return new ArrayList<>(resolved);
        }

        String singleId;
        if ("DIRECT_MANAGER".equals(targetTypeStr)) {
            User initiator = userDao.getById(initiatorUserId);
            User manager = (initiator != null && !Strings.isNullOrEmpty(initiator.getManagerId()))
                    ? userDao.getById(initiator.getManagerId()) : null;
            if (manager == null || manager.getDeleteDate() != null || manager.getDisableDate() != null
                    || manager.getId().equals(initiatorUserId)) {
                singleId = RoutingUtil.UNASSIGNED_TARGET_ID;
            } else {
                singleId = manager.getId();
            }
        } else if ("DEPARTMENT_MANAGER".equals(targetTypeStr)) {
            singleId = resolveOrgLevelManagerTargetId(selectedDeptId, 2, initiatorUserId, groupDao, userDao);
        } else if ("ORG_MANAGER".equals(targetTypeStr)) {
            int targetLevel = Integer.parseInt(targetName);
            singleId = resolveOrgLevelManagerTargetId(selectedDeptId, targetLevel, initiatorUserId, groupDao, userDao);
        } else if ("RANK_MANAGER".equals(targetTypeStr)) {
            int targetRank = Integer.parseInt(targetName);
            singleId = resolveRankManagerTargetId(selectedDeptId, targetRank, initiatorUserId, groupDao, userDao);
        } else if ("GROUP_MANAGER".equals(targetTypeStr)) {
            com.sismics.docs.core.model.jpa.Group targetGrp = groupDao.getActiveByName(targetName);
            singleId = targetGrp != null
                    ? resolveGroupManagerTargetId(targetGrp.getId(), initiatorUserId, groupDao, userDao)
                    : RoutingUtil.UNASSIGNED_TARGET_ID;
        } else if ("FORM_USER".equals(targetTypeStr)) {
            String pickedUsername = formDataObj != null ? formDataObj.getString(targetName, "").trim() : "";
            if (pickedUsername.isEmpty()) {
                if (allowUnassignedFallback) {
                    singleId = RoutingUtil.UNASSIGNED_TARGET_ID;
                } else {
                    throw new ClientException("ValidationError", "Form user field '" + targetName + "' is required for workflow routing");
                }
            } else {
                User pickedUser = userDao.getActiveByUsername(pickedUsername);
                if (pickedUser == null || pickedUser.getDisableDate() != null) {
                    if (allowUnassignedFallback) {
                        singleId = RoutingUtil.UNASSIGNED_TARGET_ID;
                    } else {
                        throw new ClientException("ValidationError", "Selected user '" + pickedUsername + "' is not active");
                    }
                } else if (!allowUnassignedFallback && pickedUser.getId().equals(initiatorUserId)) {
                    throw new ClientException("SelfAssignmentNotAllowed", "You cannot assign yourself in field '" + targetName + "'");
                } else {
                    singleId = pickedUser.getId();
                }
            }
        } else {
            AclTargetType targetType = AclTargetType.valueOf(targetTypeStr);
            singleId = SecurityUtil.getTargetIdFromName(targetName, targetType);
            if (singleId == null && allowUnassignedFallback) {
                singleId = RoutingUtil.UNASSIGNED_TARGET_ID;
            }
        }
        return java.util.Collections.singletonList(singleId);
    }

    /**
     * Walks up the organizational unit parent hierarchy (max 20 hops, cycle-safe) from the starting unit
     * to find the nearest unit with orgLevel >= minOrgLevel that has an active, enabled, non-self manager.
     * Returns UNASSIGNED if none found.
     */
    private static String resolveOrgLevelManagerTargetId(String startGroupId, int minOrgLevel, String initiatorUserId,
                                                         GroupDao groupDao, UserDao userDao) {
        if (Strings.isNullOrEmpty(startGroupId)) {
            return RoutingUtil.UNASSIGNED_TARGET_ID;
        }
        Set<String> visited = new HashSet<>();
        String cursorId = startGroupId;
        int depth = 0;
        while (cursorId != null && depth++ < 20 && visited.add(cursorId)) {
            com.sismics.docs.core.model.jpa.Group grp = groupDao.getActiveById(cursorId);
            if (grp == null) {
                break;
            }
            if (grp.getOrgLevel() >= minOrgLevel && !Strings.isNullOrEmpty(grp.getManagerId())) {
                User mgr = userDao.getById(grp.getManagerId());
                if (mgr != null && mgr.getDeleteDate() == null && mgr.getDisableDate() == null
                        && !mgr.getId().equals(initiatorUserId)) {
                    return mgr.getId();
                }
            }
            cursorId = grp.getParentId();
        }
        return RoutingUtil.UNASSIGNED_TARGET_ID;
    }

    /**
     * Walks up the organizational unit parent hierarchy (max 20 hops, cycle-safe) from the starting unit
     * to find the nearest unit whose active, enabled, non-self manager has jobRank >= minJobRank.
     * Returns UNASSIGNED if none found.
     */
    private static String resolveRankManagerTargetId(String startGroupId, int minJobRank, String initiatorUserId,
                                                     GroupDao groupDao, UserDao userDao) {
        if (Strings.isNullOrEmpty(startGroupId)) {
            return RoutingUtil.UNASSIGNED_TARGET_ID;
        }
        Set<String> visited = new HashSet<>();
        String cursorId = startGroupId;
        int depth = 0;
        while (cursorId != null && depth++ < 20 && visited.add(cursorId)) {
            com.sismics.docs.core.model.jpa.Group grp = groupDao.getActiveById(cursorId);
            if (grp == null) {
                break;
            }
            if (grp.getOrgLevel() > 0 && !Strings.isNullOrEmpty(grp.getManagerId())) {
                User mgr = userDao.getById(grp.getManagerId());
                if (mgr != null && mgr.getDeleteDate() == null && mgr.getDisableDate() == null
                        && !mgr.getId().equals(initiatorUserId)
                        && mgr.getJobRank() != null && mgr.getJobRank() >= minJobRank) {
                    return mgr.getId();
                }
            }
            cursorId = grp.getParentId();
        }
        return RoutingUtil.UNASSIGNED_TARGET_ID;
    }

    /**
     * Resolves the manager of a specific target group; if unset, disabled, or the initiator themselves,
     * walks up that group's parent hierarchy (max 20 hops, cycle-safe) until a valid active non-self manager is found.
     */
    private static String resolveGroupManagerTargetId(String targetGroupId, String initiatorUserId,
                                                      GroupDao groupDao, UserDao userDao) {
        if (Strings.isNullOrEmpty(targetGroupId)) {
            return RoutingUtil.UNASSIGNED_TARGET_ID;
        }
        Set<String> visited = new HashSet<>();
        String cursorId = targetGroupId;
        int depth = 0;
        while (cursorId != null && depth++ < 20 && visited.add(cursorId)) {
            com.sismics.docs.core.model.jpa.Group grp = groupDao.getActiveById(cursorId);
            if (grp == null) {
                break;
            }
            if (!Strings.isNullOrEmpty(grp.getManagerId())) {
                User mgr = userDao.getById(grp.getManagerId());
                if (mgr != null && mgr.getDeleteDate() == null && mgr.getDisableDate() == null
                        && !mgr.getId().equals(initiatorUserId)) {
                    return mgr.getId();
                }
            }
            cursorId = grp.getParentId();
        }
        return RoutingUtil.UNASSIGNED_TARGET_ID;
    }

    /**
     * Validate the current step of a route.
     *
     * @api {post} /route/validate Validate the current step of a route
     * @apiName PostRouteValidate
     * @apiGroup Route
     * @apiParam {String} documentId Document ID
     * @apiParam {String} transition Route step transition
     * @apiParam {String} comment Route step comment
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) NotFound Document or route not found
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @POST
    @Path("validate")
    public Response validate(@FormParam("documentId") String documentId,
                             @FormParam("transition") String transitionStr,
                             @FormParam("comment") String comment,
                             @FormParam("formData") String formData,
                             @FormParam("routeFormData") String routeFormData,
                             @FormParam("returnToStepId") String returnToStepId,
                             @FormParam("stepId") String stepId,
                             @FormParam("delegatedForUserId") String delegatedForUserIdParam) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        // Get the document
        AclDao aclDao = new AclDao();
        DocumentDao documentDao = new DocumentDao();
        List<String> targetIdList = getTargetIdList(null);
        com.sismics.docs.core.service.WorkflowDelegationService wfDelSvc =
                new com.sismics.docs.core.service.WorkflowDelegationService();
        Date now = new Date();
        Map<String, com.sismics.docs.core.service.WorkflowDelegationService.DelegatedStepMatch> delegatedStepsMap =
                wfDelSvc.resolveDelegatedStepsForDocument(
                        principal.getId(), targetIdList, isCurrentRequestDelegating(), documentId, now);

        DocumentDto documentDto = documentDao.getDocument(documentId, PermType.READ, targetIdList);
        if (documentDto == null && (canManageWorkflows() || !delegatedStepsMap.isEmpty())) {
            documentDto = documentDao.getDocumentByIdWithoutAcl(documentId);
        }
        if (documentDto == null) {
            throw new NotFoundException();
        }

        // Get currently active step(s) (single step or parallel batch)
        RouteStepDao routeStepDao = new RouteStepDao();
        List<RouteStepDto> currentBatch = routeStepDao.getCurrentSteps(documentId);
        if (currentBatch.isEmpty()) {
            throw new NotFoundException();
        }
        RouteStepDto routeStepDto = null;
        if (!Strings.isNullOrEmpty(stepId)) {
            for (RouteStepDto s : currentBatch) {
                if (stepId.equals(s.getId())) {
                    routeStepDto = s;
                    break;
                }
            }
            if (routeStepDto == null) {
                throw new NotFoundException();
            }
        } else {
            for (RouteStepDto s : currentBatch) {
                if (!RoutingUtil.UNASSIGNED_TARGET_ID.equals(s.getTargetId())
                        && targetIdList.contains(s.getTargetId())) {
                    routeStepDto = s;
                    break;
                }
            }
            if (routeStepDto == null) {
                for (RouteStepDto s : currentBatch) {
                    if (delegatedStepsMap.containsKey(s.getId())) {
                        routeStepDto = s;
                        break;
                    }
                }
            }
            if (routeStepDto == null) {
                routeStepDto = currentBatch.get(0);
            }
        }

        // Check permission to validate this step (direct target, workflow-scoped delegate, or admin/workflow-manager proxy)
        boolean isDirectTarget = !RoutingUtil.UNASSIGNED_TARGET_ID.equals(routeStepDto.getTargetId())
                && targetIdList.contains(routeStepDto.getTargetId());
        com.sismics.docs.core.service.WorkflowDelegationService.DelegatedStepMatch wfDelegatedMatch = null;
        if (!isDirectTarget) {
            try {
                wfDelegatedMatch = wfDelSvc.resolveDelegatedStep(
                        principal.getId(), targetIdList, isCurrentRequestDelegating(),
                        documentId, routeStepDto.getId(), delegatedForUserIdParam, now).orElse(null);
            } catch (SecurityException se) {
                throw new ForbiddenClientException();
            }
        }
        boolean isWorkflowDelegated = !isDirectTarget && wfDelegatedMatch != null;
        boolean isProxy = !isDirectTarget && !isWorkflowDelegated && canManageWorkflows();
        if (!isDirectTarget && !isWorkflowDelegated && !isProxy) {
            if (RoutingUtil.UNASSIGNED_TARGET_ID.equals(routeStepDto.getTargetId())) {
                throw new ClientException("StepUnassigned", "This step has no assigned reviewer yet and must be assigned by an administrator");
            }
            throw new ForbiddenClientException();
        }

        // Validate data
        ValidationUtil.validateRequired(transitionStr, "transition");
        comment = ValidationUtil.validateLength(comment, "comment", 1, 500, true);
        RouteStepTransition routeStepTransition = RouteStepTransition.valueOf(transitionStr);
        if (routeStepDto.getType() == RouteStepType.NOTIFY
                || routeStepDto.getType() == RouteStepType.ACTIVATE_DELEGATION) {
            throw new ClientException("ValidationError", "Automatic system steps cannot be manually signed");
        }
        if (routeStepDto.getType() == RouteStepType.VALIDATE && routeStepTransition != RouteStepTransition.VALIDATED
                || routeStepDto.getType() == RouteStepType.APPROVE
                && routeStepTransition != RouteStepTransition.APPROVED && routeStepTransition != RouteStepTransition.REJECTED) {
            throw new ClientException("ValidationError", "Invalid transition for this route step type");
        }
        if (routeStepTransition == RouteStepTransition.REJECTED) {
            if (!routeStepDto.isAllowReject()) {
                throw new ClientException("RejectNotAllowed", "This step does not allow rejection");
            }
            if (comment == null || comment.trim().isEmpty()) {
                throw new ClientException("ValidationError", "Rejection reason is required");
            }
            comment = comment.trim();
        }
        if (isProxy) {
            if (comment == null || comment.trim().isEmpty()) {
                throw new ClientException("ProxyCommentRequired", "A reason is required when proxy-signing a workflow step");
            }
            String origTarget = RoutingUtil.UNASSIGNED_TARGET_ID.equals(routeStepDto.getTargetId())
                    ? "UNASSIGNED"
                    : Strings.nullToEmpty(routeStepDto.getTargetName());
            String proxyPrefix = "[Proxy: " + (origTarget.isEmpty() ? "-" : origTarget) + "] ";
            String trimmed = comment.trim();
            if (!trimmed.startsWith("[Proxy:")) {
                comment = proxyPrefix + trimmed;
            } else {
                comment = trimmed;
            }
            if (comment.length() > 500) {
                comment = comment.substring(0, 500);
            }
        }

        // Enforce mandatory file upload on non-rejection transitions when require_upload is enabled
        if (routeStepDto.isRequireUpload() && routeStepTransition != RouteStepTransition.REJECTED) {
            List<File> docFiles = new FileDao().getByDocumentId(null, documentId);
            if (docFiles == null || docFiles.isEmpty()) {
                throw new ClientException("UploadRequired", "At least one file must be uploaded before completing this step");
            }
        }

        // Validate step-scoped form data (REJECTED never blocks required fields)
        String normalizedStepFormData;
        try {
            normalizedStepFormData = WorkflowFormUtil.validateAndNormalizeFormData(
                    routeStepDto.getFormFields(), formData, routeStepTransition != RouteStepTransition.REJECTED);
        } catch (IllegalArgumentException e) {
            throw new ClientException("ValidationError", e.getMessage());
        }

        // Validate & whitelist-merge stage-editable main route form fields (non-REJECTED only)
        if (routeStepTransition != RouteStepTransition.REJECTED) {
            EntityManager em = ThreadLocalContext.get().getEntityManager();
            Route routeEntity = em.find(Route.class, routeStepDto.getRouteId());
            if (routeEntity != null && WorkflowFormUtil.hasFormFields(routeEntity.getFormFields())) {
                List<RouteStepDto> allRouteSteps = routeStepDao.findByCriteria(
                        new RouteStepCriteria().setRouteId(routeStepDto.getRouteId()), new SortCriteria(6, true));
                String stepToken = WorkflowFormUtil.buildLogicalStepTokenMap(allRouteSteps).get(routeStepDto.getId());
                if (stepToken != null) {
                    try {
                        String mergedRouteFormData = WorkflowFormUtil.mergeStageFormData(
                                routeEntity.getFormFields(), routeEntity.getFormData(), routeFormData, stepToken, true);
                        if (mergedRouteFormData != null && !mergedRouteFormData.equals(routeEntity.getFormData())) {
                            routeEntity.setFormData(mergedRouteFormData);
                            em.merge(routeEntity);
                            em.flush();
                        }
                    } catch (IllegalArgumentException e) {
                        throw new ClientException("ValidationError", e.getMessage());
                    }
                }
            }
        }

        // Execute actions
        if (routeStepDto.getTransitions() != null) {
            try (JsonReader reader = Json.createReader(new StringReader(routeStepDto.getTransitions()))) {
                JsonArray transitions = reader.readArray();
                // Filter out our transition
                for (int i = 0; i < transitions.size(); i++) {
                    JsonObject transition = transitions.getJsonObject(i);
                    if (transition.getString("name").equals(routeStepTransition.name())) {
                        // Transition found, execute those actions
                        JsonArray actions = transition.getJsonArray("actions");
                        for (int j = 0; j < actions.size(); j++) {
                            JsonObject action = actions.getJsonObject(j);
                            ActionType actionType = ActionType.valueOf(action.getString("type"));
                            ActionUtil.executeAction(actionType, action, documentDto);
                        }
                    }
                }
            }
        }

        boolean isDelegating = isCurrentRequestDelegating();
        String effectiveValidatorId = isDelegating ? getDelegateActorId() : principal.getId();
        String delegatedForUserId = isDelegating
                ? principal.getId()
                : (isWorkflowDelegated ? wfDelegatedMatch.getPrimaryPrincipal().getUserId() : null);
        String selfCheckUserId = isWorkflowDelegated ? delegatedForUserId : principal.getId();

        // Validate the step; if REJECTED, either return to an earlier step (preserving history) or terminate the route
        String completedParallelGroup = routeStepDto.getParallelGroup();
        boolean batchFinished = true;
        if (routeStepTransition == RouteStepTransition.REJECTED && !Strings.isNullOrEmpty(returnToStepId)) {
            List<RouteStepDto> allSteps = routeStepDao.findByCriteria(
                    new RouteStepCriteria().setRouteId(routeStepDto.getRouteId()), new SortCriteria(6, true));
            int lastRejectIdx = -1;
            int currentIdx = -1;
            int maxOrder = 0;
            for (int idx = 0; idx < allSteps.size(); idx++) {
                RouteStepDto s = allSteps.get(idx);
                if (s.getOrder() > maxOrder) {
                    maxOrder = s.getOrder();
                }
                if (routeStepDto.getId().equals(s.getId())) {
                    currentIdx = idx;
                } else if (currentIdx == -1 && "REJECTED".equalsIgnoreCase(s.getTransition())) {
                    lastRejectIdx = idx;
                }
            }
            int targetIdx = -1;
            for (int idx = lastRejectIdx + 1; idx < currentIdx; idx++) {
                RouteStepDto candidate = allSteps.get(idx);
                if (candidate.getType() == RouteStepType.NOTIFY
                        || candidate.getType() == RouteStepType.ACTIVATE_DELEGATION) {
                    continue;
                }
                boolean sameParallelBatch = completedParallelGroup != null
                        && completedParallelGroup.equals(candidate.getParallelGroup());
                if (!sameParallelBatch && returnToStepId.equals(candidate.getId()) && candidate.getEndDateTimestamp() != null) {
                    targetIdx = idx;
                    break;
                }
            }
            if (targetIdx == -1) {
                throw new ClientException("ValidationError", "Invalid returnToStepId: must reference an earlier step in the current cycle");
            }
            RouteStepDto returnTarget = allSteps.get(targetIdx);
            if (AclTargetType.USER.name().equals(returnTarget.getTargetType())
                    && selfCheckUserId.equals(returnTarget.getTargetId())) {
                throw new ClientException("ReturnToSelfNotAllowed", "Cannot return a step to yourself");
            }
            String suffix = "[→ " + returnTarget.getName() + "]";
            String finalComment = Strings.isNullOrEmpty(comment) ? suffix : (comment + " " + suffix);
            if (finalComment.length() > 500) {
                finalComment = finalComment.substring(0, 500);
            }
            routeStepDao.endRouteStep(routeStepDto.getId(), routeStepTransition, finalComment, effectiveValidatorId, normalizedStepFormData, delegatedForUserId);
            if (completedParallelGroup != null) {
                routeStepDao.endParallelSiblings(routeStepDto.getRouteId(), completedParallelGroup, routeStepDto.getId(),
                        RouteStepTransition.CANCELLED, null, effectiveValidatorId);
            }

            // Soft-delete unexecuted future placeholders, then clone [targetIdx .. end] as fresh pending steps
            routeStepDao.deletePendingSteps(routeStepDto.getRouteId());
            int nextOrder = maxOrder + 1;
            Map<String, String> clonedPgMap = new java.util.HashMap<>();
            for (int idx = targetIdx; idx < allSteps.size(); idx++) {
                RouteStepDto src = allSteps.get(idx);
                String clonedPg = null;
                if (src.getParallelGroup() != null && !src.getParallelGroup().isEmpty()) {
                    clonedPg = clonedPgMap.computeIfAbsent(src.getParallelGroup(), k -> java.util.UUID.randomUUID().toString());
                }
                RouteStep cloned = new RouteStep()
                        .setRouteId(routeStepDto.getRouteId())
                        .setName(src.getName())
                        .setOrder(nextOrder++)
                        .setType(src.getType())
                        .setTransitions(src.getTransitions())
                        .setAllowUpload(src.isAllowUpload())
                        .setRequireUpload(src.isRequireUpload())
                        .setSkipIfSameAsPrevious(src.isSkipIfSameAsPrevious())
                        .setAllowReject(src.isAllowReject())
                        .setAllowReassign(src.isAllowReassign())
                        .setFormFields(src.getFormFields())
                        .setParallelGroup(clonedPg)
                        .setParallelMode(src.getParallelMode())
                        .setRoutingRules(src.getRoutingRules())
                        .setTargetId(src.getTargetId());
                routeStepDao.create(cloned);
            }
        } else {
            routeStepDao.endRouteStep(routeStepDto.getId(), routeStepTransition, comment, effectiveValidatorId, normalizedStepFormData, delegatedForUserId);
            if (routeStepTransition == RouteStepTransition.REJECTED) {
                if (completedParallelGroup != null) {
                    routeStepDao.endParallelSiblings(routeStepDto.getRouteId(), completedParallelGroup, routeStepDto.getId(),
                            RouteStepTransition.CANCELLED, null, effectiveValidatorId);
                }
                routeStepDao.cancelRemainingSteps(routeStepDto.getRouteId());
            } else if (completedParallelGroup != null) {
                if ("ANY".equalsIgnoreCase(routeStepDto.getParallelMode())) {
                    routeStepDao.endParallelSiblings(routeStepDto.getRouteId(), completedParallelGroup, routeStepDto.getId(),
                            RouteStepTransition.SKIPPED, "AUTO_SKIPPED_PARALLEL_ANY", effectiveValidatorId);
                } else {
                    // ALL mode: check whether siblings in the same parallel group are still pending
                    List<RouteStepDto> remainingSameBatch = routeStepDao.getCurrentSteps(documentId);
                    if (!remainingSameBatch.isEmpty() && completedParallelGroup.equals(remainingSameBatch.get(0).getParallelGroup())) {
                        batchFinished = false;
                    }
                }
            }
        }

        if (isWorkflowDelegated) {
            Route auditedRoute = ThreadLocalContext.get().getEntityManager().find(Route.class, routeStepDto.getRouteId());
            if (auditedRoute != null) {
                com.sismics.docs.core.util.AuditLogUtil.create(auditedRoute, AuditLogType.UPDATE, principal.getId(),
                        "[Delegate: " + principal.getName() + " -> " + wfDelegatedMatch.getPrimaryPrincipal().getUsername()
                                + "] " + routeStepTransition.name() + " step: " + routeStepDto.getName());
            }
        }

        // Advance and dynamically evaluate subsequent steps once the current step/batch finishes
        if (routeStepTransition != RouteStepTransition.REJECTED && batchFinished) {
            advanceAndEvaluateNextSteps(documentId, routeStepDto.getRouteId(), routeStepDao,
                    principal.getId(), isProxy || isDelegating || isWorkflowDelegated, completedParallelGroup != null);
        }

        List<RouteStepDto> nextBatch = routeStepDao.getCurrentSteps(documentId);
        RoutingUtil.updateAclBatch(documentId, nextBatch, currentBatch, principal.getId());
        if (batchFinished && !nextBatch.isEmpty()) {
            RoutingUtil.sendRouteStepsEmail(documentId, nextBatch);
        }

        Map<String, com.sismics.docs.core.service.WorkflowDelegationService.DelegatedStepMatch> nextDelegatedMap =
                wfDelSvc.resolveDelegatedStepsForDocument(
                        principal.getId(), targetIdList, isCurrentRequestDelegating(), documentId, new Date());
        boolean stillReadable = aclDao.checkPermission(documentId, PermType.READ, targetIdList)
                || (canManageWorkflows() && !nextBatch.isEmpty())
                || !nextDelegatedMap.isEmpty();
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("readable", stillReadable);
        if (!nextBatch.isEmpty()) {
            RouteStepDto primaryNext = nextBatch.get(0);
            JsonArrayBuilder stepsArr = Json.createArrayBuilder();
            for (RouteStepDto s : nextBatch) {
                if (!RoutingUtil.UNASSIGNED_TARGET_ID.equals(s.getTargetId()) && targetIdList.contains(s.getTargetId())) {
                    primaryNext = s;
                } else if (nextDelegatedMap.containsKey(s.getId())
                        && !(!RoutingUtil.UNASSIGNED_TARGET_ID.equals(primaryNext.getTargetId())
                                && targetIdList.contains(primaryNext.getTargetId()))) {
                    primaryNext = s;
                }
                JsonObjectBuilder sb = s.toJson();
                addTransitionFlagsWithDelegation(sb, s, targetIdList, nextDelegatedMap.get(s.getId()));
                stepsArr.add(sb);
            }
            JsonObjectBuilder step = primaryNext.toJson();
            addTransitionFlagsWithDelegation(step, primaryNext, targetIdList, nextDelegatedMap.get(primaryNext.getId()));
            response.add("route_step", step);
            response.add("route_steps", stepsArr);
        }

        // Dispatch asynchronous webhook callback (non-blocking)
        String webhookEvent;
        if (!nextBatch.isEmpty()) {
            webhookEvent = com.sismics.docs.core.service.WebhookDeliveryService.EVENT_STEP_PROGRESS;
        } else if (routeStepTransition == RouteStepTransition.REJECTED && Strings.isNullOrEmpty(returnToStepId)) {
            webhookEvent = com.sismics.docs.core.service.WebhookDeliveryService.EVENT_ROUTE_REJECTED;
        } else {
            webhookEvent = com.sismics.docs.core.service.WebhookDeliveryService.EVENT_ROUTE_COMPLETED;
        }
        com.sismics.docs.core.model.context.AppContext.getInstance()
                .getWebhookDeliveryService()
                .dispatchRouteEventAsync(routeStepDto.getRouteId(), webhookEvent);

        return Response.ok().entity(response.build()).build();
    }

    /**
     * Dynamically evaluates deferred routing_rules (using merged initiation + completed step form data),
     * expands FORM_TARGETS mid-flight if needed, and applies skip_if_unassigned / skip_if_same_as_previous.
     */
    private void advanceAndEvaluateNextSteps(String documentId, String routeId, RouteStepDao routeStepDao,
                                             String actorUserId, boolean isProxy, boolean fromParallelBatch) {
        GroupDao groupDao = new GroupDao();
        UserDao userDao = new UserDao();
        RouteDao routeDao = new RouteDao();
        int guard = 0;
        while (guard++ < 30) {
            List<RouteStepDto> nextBatch = routeStepDao.getCurrentSteps(documentId);
            if (nextBatch.isEmpty()) {
                return;
            }
            RouteStepDto lead = nextBatch.get(0);
            // Auto-trigger ACTIVATE_DELEGATION step: evaluate date range + initiator's pre-configured delegates and advance immediately
            if (lead.getType() == RouteStepType.ACTIVATE_DELEGATION) {
                executeActivateDelegationStep(routeId, lead, routeDao, routeStepDao, userDao, actorUserId);
                continue;
            }

            if (!Strings.isNullOrEmpty(lead.getRoutingRules())) {
                JsonObject mergedData = buildMergedCycleFormData(routeId, routeDao, routeStepDao);
                JsonObject rulesObj;
                try (JsonReader rr = Json.createReader(new StringReader(lead.getRoutingRules()))) {
                    rulesObj = rr.readObject();
                } catch (Exception e) {
                    routeStepDao.updateTargetAndRules(lead.getId(), lead.getTargetId(), null);
                    return;
                }
                JsonObject stepCondition = rulesObj.containsKey("step_condition") && !rulesObj.isNull("step_condition")
                        ? rulesObj.getJsonObject("step_condition") : null;
                if (!com.sismics.docs.core.util.WorkflowRoutingRuleEvaluator.evaluateConditionGroup(stepCondition, mergedData)) {
                    routeStepDao.endRouteStep(lead.getId(), RouteStepTransition.SKIPPED, "AUTO_SKIPPED_CONDITION", actorUserId, null);
                    continue;
                }
                JsonArray targetRules = rulesObj.containsKey("target_rules") && !rulesObj.isNull("target_rules")
                        ? rulesObj.getJsonArray("target_rules") : null;
                JsonObject defaultTarget = rulesObj.getJsonObject("default_target");
                JsonObject matchedRule = com.sismics.docs.core.util.WorkflowRoutingRuleEvaluator.findFirstMatchingTargetRule(targetRules, mergedData);
                JsonObject effectiveSpec = matchedRule != null ? matchedRule : rulesObj;
                JsonObject effectiveTarget = effectiveSpec.containsKey("target") && !effectiveSpec.isNull("target")
                        ? effectiveSpec.getJsonObject("target") : defaultTarget;
                String multiMode = effectiveSpec.getString("multi_mode", rulesObj.getString("multi_mode", "PARALLEL")).toUpperCase(java.util.Locale.ROOT);
                String parallelMode = effectiveSpec.getString("parallel_mode", rulesObj.getString("parallel_mode", "ALL")).toUpperCase(java.util.Locale.ROOT);
                String groupExpandMode = effectiveSpec.getString("group_expand_mode", rulesObj.getString("group_expand_mode", "GROUP_MANAGER")).toUpperCase(java.util.Locale.ROOT);
                boolean skipIfUnassigned = rulesObj.getBoolean("skip_if_unassigned", false);
                String initUserId = rulesObj.getString("initiator_user_id", "");
                String deptGroupId = rulesObj.getString("department_group_id", "");

                List<String> resolvedIds = resolveTargetIdsForSpec(
                        effectiveTarget, groupExpandMode, mergedData, initUserId, deptGroupId, groupDao, userDao, true);
                if ("FORM_TARGETS".equals(effectiveTarget.getString("type", "")) && resolvedIds.size() > 1) {
                    // Expand placeholder step into parallel or sequential steps in-place
                    boolean isParallel = "PARALLEL".equals(multiMode);
                    String pgUuid = isParallel ? java.util.UUID.randomUUID().toString() : null;
                    routeStepDao.shiftPendingOrdersAfter(routeId, lead.getOrder(), resolvedIds.size() - 1);
                    routeStepDao.softDeleteStep(lead.getId());
                    int ord = lead.getOrder();
                    for (String tid : resolvedIds) {
                        RouteStep expanded = new RouteStep()
                                .setRouteId(routeId)
                                .setName(lead.getName())
                                .setOrder(ord++)
                                .setType(lead.getType())
                                .setTransitions(lead.getTransitions())
                                .setAllowUpload(lead.isAllowUpload())
                                .setRequireUpload(lead.isRequireUpload())
                                .setSkipIfSameAsPrevious(isParallel ? false : lead.isSkipIfSameAsPrevious())
                                .setAllowReject(lead.isAllowReject())
                                .setAllowReassign(lead.isAllowReassign())
                                .setFormFields(lead.getFormFields())
                                .setParallelGroup(pgUuid)
                                .setParallelMode(isParallel ? parallelMode : null)
                                .setTargetId(tid);
                        routeStepDao.create(expanded);
                    }
                    return;
                }
                String resolvedId = resolvedIds.isEmpty() ? RoutingUtil.UNASSIGNED_TARGET_ID : resolvedIds.get(0);
                routeStepDao.updateTargetAndRules(lead.getId(), resolvedId, null);
                if (skipIfUnassigned && RoutingUtil.UNASSIGNED_TARGET_ID.equals(resolvedId)) {
                    List<RouteStepDto> remainingPending = routeStepDao.findByCriteria(
                            new RouteStepCriteria().setRouteId(routeId).setEndDateIsNull(true), new SortCriteria(6, true));
                    if (remainingPending.size() > 1) {
                        routeStepDao.endRouteStep(lead.getId(), RouteStepTransition.SKIPPED, "AUTO_SKIPPED_NO_TARGET", actorUserId, null);
                        continue;
                    }
                }
                // Refresh lead target and fall through to check skip_if_same_as_previous
                lead.setTargetId(resolvedId);
            }

            // Auto-trigger NOTIFY step(s): freeze recipients into T_ROUTE_STEP_READ, grant READ ACL, send email, and advance immediately
            if (lead.getType() == RouteStepType.NOTIFY) {
                com.sismics.docs.core.dao.RouteStepReadDao readDao = new com.sismics.docs.core.dao.RouteStepReadDao();
                AclDao notifyAclDao = new AclDao();
                for (RouteStepDto ns : nextBatch) {
                    if (ns.getType() != RouteStepType.NOTIFY) {
                        continue;
                    }
                    java.util.Set<String> recipientUserIds = resolveNotifyRecipientUserIds(ns, userDao);
                    for (String rid : recipientUserIds) {
                        readDao.create(ns.getId(), rid);
                        if (!notifyAclDao.checkPermission(documentId, PermType.READ, java.util.Collections.singletonList(rid))) {
                            com.sismics.docs.core.model.jpa.Acl acl = new com.sismics.docs.core.model.jpa.Acl();
                            acl.setPerm(PermType.READ);
                            acl.setType(com.sismics.docs.core.constant.AclType.USER);
                            acl.setSourceId(documentId);
                            acl.setTargetId(rid);
                            notifyAclDao.create(acl, actorUserId);
                        }
                    }
                    if (!recipientUserIds.isEmpty()) {
                        RoutingUtil.sendRouteStepsEmail(documentId, java.util.Collections.singletonList(ns));
                    }
                    routeStepDao.endRouteStep(ns.getId(), RouteStepTransition.NOTIFIED, null, actorUserId, null);
                }
                continue;
            }

            if (!isProxy && !fromParallelBatch && lead.getParallelGroup() == null
                    && lead.isSkipIfSameAsPrevious()
                    && !RoutingUtil.UNASSIGNED_TARGET_ID.equals(lead.getTargetId())
                    && actorUserId.equals(lead.getTargetId())) {
                routeStepDao.endRouteStep(lead.getId(), RouteStepTransition.SKIPPED,
                        "AUTO_SKIPPED_SAME_REVIEWER", actorUserId, null);
                continue;
            }
            return;
        }
    }

    /**
     * Executes an automatic ACTIVATE_DELEGATION workflow step:
     * resolves the bound date/datetime range and optional USER_PICKER field from merged cycle form data,
     * enables & overwrites start/end timestamps on the initiator's pre-configured active delegate(s),
     * or auto-skips with a structured i18n marker if ineligible or unconfigured.
     */
    private void executeActivateDelegationStep(String routeId, RouteStepDto step,
                                               RouteDao routeDao, RouteStepDao routeStepDao,
                                               UserDao userDao, String actorUserId) {
        JsonObject mergedData = buildMergedCycleFormData(routeId, routeDao, routeStepDao);
        JsonObject rulesObj = null;
        if (!Strings.isNullOrEmpty(step.getRoutingRules())) {
            try (JsonReader rr = Json.createReader(new StringReader(step.getRoutingRules()))) {
                rulesObj = rr.readObject();
            } catch (Exception ignored) {
                rulesObj = null;
            }
        }
        if (rulesObj == null) {
            routeStepDao.endRouteStep(step.getId(), RouteStepTransition.SKIPPED,
                    "AUTO_DELEGATION_SKIPPED_NO_DATE", actorUserId, null);
            return;
        }

        // Optional step_condition evaluation
        JsonObject stepCondition = rulesObj.containsKey("step_condition") && !rulesObj.isNull("step_condition")
                ? rulesObj.getJsonObject("step_condition") : null;
        if (!com.sismics.docs.core.util.WorkflowRoutingRuleEvaluator.evaluateConditionGroup(stepCondition, mergedData)) {
            routeStepDao.endRouteStep(step.getId(), RouteStepTransition.SKIPPED,
                    "AUTO_SKIPPED_CONDITION", actorUserId, null);
            return;
        }

        String initiatorUserId = rulesObj.getString("initiator_user_id", "");
        if (initiatorUserId.isEmpty()) {
            initiatorUserId = Strings.nullToEmpty(step.getTargetId());
        }
        User initiator = !initiatorUserId.isEmpty() ? userDao.getById(initiatorUserId) : null;
        if (initiator == null || initiator.getDeleteDate() != null || initiator.getDisableDate() != null
                || Constants.GUEST_USER_ID.equals(initiator.getId()) || isUserAdminAccount(initiator)) {
            routeStepDao.endRouteStep(step.getId(), RouteStepTransition.SKIPPED,
                    "AUTO_DELEGATION_SKIPPED_ADMIN", actorUserId, null);
            return;
        }

        JsonObject delCfg = rulesObj.containsKey("delegation_config") && !rulesObj.isNull("delegation_config")
                && rulesObj.get("delegation_config").getValueType() == JsonValue.ValueType.OBJECT
                ? rulesObj.getJsonObject("delegation_config") : null;
        String dateRangeField = delCfg != null && delCfg.containsKey("date_range_field") && !delCfg.isNull("date_range_field")
                ? delCfg.getString("date_range_field", "").trim() : "";
        String delegateUserField = delCfg != null && delCfg.containsKey("delegate_user_field") && !delCfg.isNull("delegate_user_field")
                ? delCfg.getString("delegate_user_field", "").trim() : "";

        ParsedDateRange range = parseDelegationDateRange(mergedData, dateRangeField);
        if (range == null) {
            routeStepDao.endRouteStep(step.getId(), RouteStepTransition.SKIPPED,
                    "AUTO_DELEGATION_SKIPPED_NO_DATE", actorUserId, null);
            return;
        }

        com.sismics.docs.core.dao.UserDelegationDao delegationDao = new com.sismics.docs.core.dao.UserDelegationDao();
        List<com.sismics.docs.core.dao.dto.UserDelegationDto> outgoing =
                delegationDao.findOutgoingByPrincipalId(initiator.getId());
        List<com.sismics.docs.core.dao.dto.UserDelegationDto> eligible = new ArrayList<>();
        for (com.sismics.docs.core.dao.dto.UserDelegationDto dto : outgoing) {
            if (!dto.isDelegateActive() || Constants.GUEST_USER_ID.equals(dto.getDelegateUserId())) {
                continue;
            }
            User delUser = userDao.getById(dto.getDelegateUserId());
            if (delUser == null || delUser.getDeleteDate() != null || delUser.getDisableDate() != null
                    || isUserAdminAccount(delUser)) {
                continue;
            }
            eligible.add(dto);
        }

        if (eligible.isEmpty()) {
            routeStepDao.endRouteStep(step.getId(), RouteStepTransition.SKIPPED,
                    "AUTO_DELEGATION_SKIPPED_NO_DELEGATE", actorUserId, null);
            return;
        }

        // Optional USER_PICKER scoping: if filled, only activate that specific pre-configured delegate (never auto-create)
        List<com.sismics.docs.core.dao.dto.UserDelegationDto> toActivate = eligible;
        if (!delegateUserField.isEmpty() && mergedData.containsKey(delegateUserField) && !mergedData.isNull(delegateUserField)) {
            JsonValue uv = mergedData.get(delegateUserField);
            String pickedUsername = uv.getValueType() == JsonValue.ValueType.STRING
                    ? ((jakarta.json.JsonString) uv).getString().trim() : "";
            if (!pickedUsername.isEmpty()) {
                List<com.sismics.docs.core.dao.dto.UserDelegationDto> matched = new ArrayList<>();
                for (com.sismics.docs.core.dao.dto.UserDelegationDto dto : eligible) {
                    if (pickedUsername.equalsIgnoreCase(dto.getDelegateUsername())) {
                        matched.add(dto);
                    }
                }
                if (matched.isEmpty()) {
                    String comment = "AUTO_DELEGATION_SKIPPED_NOT_LISTED|" + pickedUsername;
                    if (comment.length() > 500) {
                        comment = comment.substring(0, 500);
                    }
                    routeStepDao.endRouteStep(step.getId(), RouteStepTransition.SKIPPED, comment, actorUserId, null);
                    return;
                }
                toActivate = matched;
            }
        }

        List<String> activatedUsernames = new ArrayList<>();
        for (com.sismics.docs.core.dao.dto.UserDelegationDto dto : toActivate) {
            com.sismics.docs.core.model.jpa.UserDelegation entity = delegationDao.getById(dto.getId());
            if (entity == null) {
                continue;
            }
            entity.setEnabled(true);
            entity.setStartDate(range.startDate);
            entity.setEndDate(range.endDate);
            delegationDao.update(entity);
            activatedUsernames.add(dto.getDelegateUsername());
            com.sismics.docs.core.util.AuditLogUtil.create(initiator,
                    com.sismics.docs.core.constant.AuditLogType.UPDATE,
                    actorUserId,
                    "Delegation auto-activated by workflow: " + initiator.getUsername()
                            + " -> " + dto.getDelegateUsername()
                            + " (" + range.displayText + ")");
        }

        if (activatedUsernames.isEmpty()) {
            routeStepDao.endRouteStep(step.getId(), RouteStepTransition.SKIPPED,
                    "AUTO_DELEGATION_SKIPPED_NO_DELEGATE", actorUserId, null);
            return;
        }

        String comment = "AUTO_DELEGATION_ACTIVATED|" + String.join(",", activatedUsernames) + "|" + range.displayText;
        if (comment.length() > 500) {
            comment = comment.substring(0, 500);
        }
        routeStepDao.endRouteStep(step.getId(), RouteStepTransition.ACTIVATED, comment, actorUserId, null);
    }

    private static final class ParsedDateRange {
        final Date startDate;
        final Date endDate;
        final String displayText;

        ParsedDateRange(Date startDate, Date endDate, String displayText) {
            this.startDate = startDate;
            this.endDate = endDate;
            this.displayText = displayText;
        }
    }

    private static ParsedDateRange parseDelegationDateRange(JsonObject mergedData, String fieldKey) {
        if (mergedData == null || Strings.isNullOrEmpty(fieldKey)
                || !mergedData.containsKey(fieldKey) || mergedData.isNull(fieldKey)) {
            return null;
        }
        JsonValue val = mergedData.get(fieldKey);
        if (val.getValueType() != JsonValue.ValueType.OBJECT) {
            return null;
        }
        JsonObject obj = val.asJsonObject();
        String startStr = obj.containsKey("start") && !obj.isNull("start") ? obj.getString("start", "").trim() : "";
        String endStr = obj.containsKey("end") && !obj.isNull("end") ? obj.getString("end", "").trim() : "";
        if (startStr.isEmpty() || endStr.isEmpty()) {
            return null;
        }
        try {
            java.time.ZoneId zone = java.time.ZoneId.systemDefault();
            java.time.LocalDateTime startLdt;
            java.time.LocalDateTime endLdt;
            String displayStart;
            String displayEnd;
            if (startStr.length() == 10 && endStr.length() == 10) {
                java.time.LocalDate sd = java.time.LocalDate.parse(startStr);
                java.time.LocalDate ed = java.time.LocalDate.parse(endStr);
                startLdt = sd.atStartOfDay();
                endLdt = ed.atTime(23, 59, 59);
                displayStart = startStr + " 00:00";
                displayEnd = endStr + " 23:59";
            } else {
                startLdt = java.time.LocalDateTime.parse(startStr.length() == 10 ? (startStr + "T00:00") : startStr);
                endLdt = java.time.LocalDateTime.parse(endStr.length() == 10 ? (endStr + "T23:59:59") : endStr);
                displayStart = startStr.replace('T', ' ');
                displayEnd = endStr.replace('T', ' ');
            }
            if (!startLdt.isBefore(endLdt)) {
                return null;
            }
            Date startDate = Date.from(startLdt.atZone(zone).toInstant());
            Date endDate = Date.from(endLdt.atZone(zone).toInstant());
            return new ParsedDateRange(startDate, endDate, displayStart + " ~ " + displayEnd);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isUserAdminAccount(User user) {
        if (user == null || Strings.isNullOrEmpty(user.getRoleId())) {
            return false;
        }
        Set<String> funcs = new RoleBaseFunctionDao().findByRoleId(
                java.util.Collections.singleton(user.getRoleId()));
        return funcs != null && funcs.contains(BaseFunction.ADMIN.name());
    }

    private java.util.Set<String> resolveNotifyRecipientUserIds(RouteStepDto step, UserDao userDao) {
        java.util.Set<String> ids = new java.util.LinkedHashSet<>();
        if (step == null || Strings.isNullOrEmpty(step.getTargetId())
                || RoutingUtil.UNASSIGNED_TARGET_ID.equals(step.getTargetId())) {
            return ids;
        }
        String tType = step.getTargetType();
        if (AclTargetType.GROUP.name().equalsIgnoreCase(tType)) {
            List<com.sismics.docs.core.dao.dto.UserDto> members = userDao.findByCriteria(
                    new com.sismics.docs.core.dao.criteria.UserCriteria().setGroupId(step.getTargetId()).setExcludeDisabled(true), null);
            for (com.sismics.docs.core.dao.dto.UserDto m : members) {
                if (m.getId() != null) {
                    ids.add(m.getId());
                }
            }
        } else {
            User u = userDao.getById(step.getTargetId());
            if (u != null && u.getDeleteDate() == null && u.getDisableDate() == null) {
                ids.add(u.getId());
            }
        }
        return ids;
    }

    private static JsonObject buildMergedCycleFormData(String routeId, RouteDao routeDao, RouteStepDao routeStepDao) {
        Map<String, Object> header = routeDao.findRouteHeaderById(routeId);
        String initFormData = header != null ? (String) header.get("form_data") : null;
        List<RouteStepDto> allSteps = routeStepDao.findByCriteria(
                new RouteStepCriteria().setRouteId(routeId), new SortCriteria(6, true));
        int lastRejectIdx = -1;
        for (int i = 0; i < allSteps.size(); i++) {
            if ("REJECTED".equalsIgnoreCase(allSteps.get(i).getTransition())) {
                lastRejectIdx = i;
            }
        }
        List<String> stepFormJsons = new ArrayList<>();
        for (int i = lastRejectIdx + 1; i < allSteps.size(); i++) {
            RouteStepDto s = allSteps.get(i);
            if (s.getEndDateTimestamp() != null && !Strings.isNullOrEmpty(s.getFormData())) {
                stepFormJsons.add(s.getFormData());
            }
        }
        return com.sismics.docs.core.util.WorkflowRoutingRuleEvaluator.mergeFormData(initFormData, stepFormJsons);
    }

    /**
     * Returns the routes on a document.
     *
     * @api {get} /route Get the routes on a document
     * @apiName GetRoutes
     * @apiGroup Route
     * @apiParam {String} documentId Document ID
     * @apiSuccess {Object[]} routes List of routes
     * @apiSuccess {String} routes.name Name
     * @apiSuccess {Number} routes.create_date Create date (timestamp)
     * @apiSuccess {Object[]} routes.steps Route steps
     * @apiSuccess {String} routes.steps.name Route step name
     * @apiSuccess {String="APPROVE", "VALIDATE"} routes.steps.type Route step type
     * @apiSuccess {String} routes.steps.comment Route step comment
     * @apiSuccess {Number} routes.steps.end_date Route step end date (timestamp)
     * @apiSuccess {String="APPROVED","REJECTED","VALIDATED"} routes.steps.transition Route step transition
     * @apiSuccess {Object} routes.steps.validator_username Validator username
     * @apiSuccess {Object} routes.steps.target Route step target
     * @apiSuccess {String} routes.steps.target.id Route step target ID
     * @apiSuccess {String} routes.steps.target.name Route step target name
     * @apiSuccess {String="USER","GROUP"} routes.steps.target.type Route step target type
     * @apiError (client) NotFound Document not found
     * @apiPermission none
     * @apiVersion 1.5.0
     *
     * @param documentId Document ID
     * @return Response
     */
    @GET
    public Response get(@QueryParam("documentId") String documentId) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        List<String> targetIdList = getTargetIdList(null);
        boolean isWfMgr = canManageWorkflows();
        com.sismics.docs.core.service.WorkflowDelegationService wfDelSvc =
                new com.sismics.docs.core.service.WorkflowDelegationService();
        Map<String, com.sismics.docs.core.service.WorkflowDelegationService.DelegatedStepMatch> delegatedStepsMap =
                wfDelSvc.resolveDelegatedStepsForDocument(
                        principal.getId(), targetIdList, isCurrentRequestDelegating(), documentId, new Date());
        Set<String> delegatedRouteIds = new java.util.LinkedHashSet<>();
        for (com.sismics.docs.core.service.WorkflowDelegationService.DelegatedStepMatch m : delegatedStepsMap.values()) {
            delegatedRouteIds.add(m.getRouteId());
        }

        DocumentDao documentDao = new DocumentDao();
        DocumentDto documentDto = documentDao.getDocument(documentId, PermType.READ, targetIdList);
        boolean hasOwnReadAcl = documentDto != null;
        if (documentDto == null && (isWfMgr || !delegatedRouteIds.isEmpty())) {
            documentDto = documentDao.getDocumentByIdWithoutAcl(documentId);
        }
        if (documentDto == null) {
            throw new NotFoundException();
        }

        JsonArrayBuilder routes = Json.createArrayBuilder();

        RouteDao routeDao = new RouteDao();
        RouteStepDao routeStepDao = new RouteStepDao();
        List<RouteDto> routeDtoList = routeDao.findByCriteria(new RouteCriteria()
                .setDocumentId(documentId), new SortCriteria(2, false));
        for (RouteDto routeDto : routeDtoList) {
            // Security Layer #1: when accessing solely via workflow-scoped delegation,
            // never expose unrelated historical routes on the same document
            if (!hasOwnReadAcl && !isWfMgr
                    && !delegatedRouteIds.contains(routeDto.getId())
                    && !routeDao.isRouteParticipant(routeDto.getId(), principal.getId(), targetIdList)) {
                continue;
            }
            List<RouteStepDto> routeStepDtoList = routeStepDao.findByCriteria(new RouteStepCriteria()
                    .setRouteId(routeDto.getId()), new SortCriteria(6, true));
            JsonArrayBuilder steps = Json.createArrayBuilder();

            String activeStepId = null;
            for (RouteStepDto s : routeStepDtoList) {
                if (s.getEndDateTimestamp() == null) {
                    activeStepId = s.getId();
                    break;
                }
            }
            for (RouteStepDto routeStepDto : routeStepDtoList) {
                boolean isCurrentPending = routeStepDto.getId().equals(activeStepId) || delegatedStepsMap.containsKey(routeStepDto.getId());
                boolean isDelegatedStep = delegatedStepsMap.containsKey(routeStepDto.getId());
                boolean canReassignStep = routeStepDto.getEndDateTimestamp() == null
                        && routeStepDto.getType() != RouteStepType.NOTIFY
                        && routeStepDto.getType() != RouteStepType.ACTIVATE_DELEGATION
                        && (isWfMgr || (routeStepDto.isAllowReassign() && isCurrentPending
                                && ((!RoutingUtil.UNASSIGNED_TARGET_ID.equals(routeStepDto.getTargetId())
                                        && targetIdList.contains(routeStepDto.getTargetId()))
                                    || isDelegatedStep)));
                JsonObjectBuilder stepObj = routeStepDto.toJson().add("can_reassign", canReassignStep);
                if (isDelegatedStep) {
                    appendDelegationMatchMetadata(stepObj, delegatedStepsMap.get(routeStepDto.getId()));
                }
                steps.add(stepObj);
            }

            String routeStatus = computeRouteStatus(routeStepDtoList);
            boolean docWritable = hasOwnReadAcl && new AclDao().checkPermission(documentId, PermType.WRITE, targetIdList);
            boolean isCreator = principal.getId() != null && principal.getId().equals(routeDto.getCreatorUserId());
            boolean canManageShare = !"PENDING".equals(routeStatus)
                    && (isWfMgr || docWritable || isCreator);
            boolean canCancel = "PENDING".equals(routeStatus) && (isWfMgr || isCreator);
            Set<String> viewerStages = new java.util.LinkedHashSet<>(WorkflowFormUtil.resolveViewerStageTokens(
                    principal.getId(), principal.getName(), principal.getGroupIdSet(), routeDto.getCreatorUserId(), routeStepDtoList));
            // Security Layer #3: grant ONLY the single active delegated step token(s), never initiator/other steps
            addDelegatedStepStageTokens(viewerStages, routeStepDtoList, delegatedStepsMap);
            JsonArray rawFields = WorkflowFormUtil.parseArrayOrEmpty(routeDto.getFormFields());
            JsonObject rawData = WorkflowFormUtil.parseObjectOrEmpty(routeDto.getFormData());
            JsonArray visFields = WorkflowFormUtil.filterVisibleFields(rawFields, viewerStages, isWfMgr);
            JsonObject visData = WorkflowFormUtil.filterVisibleData(rawFields, rawData, viewerStages, isWfMgr);
            boolean hasDocxTemplate = !Strings.isNullOrEmpty(routeDto.getDocxTemplateId());
            routes.add(Json.createObjectBuilder()
                    .add("id", routeDto.getId())
                    .add("route_model_id", Strings.nullToEmpty(routeDto.getRouteModelId()))
                    .add("name", routeDto.getName())
                    .add("version", routeDto.getVersion())
                    .add("description", Strings.nullToEmpty(routeDto.getDescription()))
                    .add("header", Strings.nullToEmpty(routeDto.getHeader()))
                    .add("footer", Strings.nullToEmpty(routeDto.getFooter()))
                    .add("department_name", Strings.nullToEmpty(routeDto.getDepartmentName()))
                    .add("share_token", canManageShare ? Strings.nullToEmpty(routeDto.getShareToken()) : "")
                    .add("share_pdf_mode", Strings.nullToEmpty(routeDto.getSharePdfMode()))
                    .add("share_append_history", routeDto.isShareAppendHistory())
                    .add("has_docx_template", hasDocxTemplate)
                    .add("docx_template_name", Strings.nullToEmpty(routeDto.getDocxTemplateName()))
                    .add("docx_append_history", routeDto.isDocxAppendHistory())
                    .add("can_export_docx", isWfMgr && hasDocxTemplate)
                    .add("can_manage_share", canManageShare)
                    .add("can_cancel", canCancel)
                    .add("cancel_reason", Strings.nullToEmpty(routeDto.getCancelReason()))
                    .add("cancel_username", Strings.nullToEmpty(routeDto.getCancelUsername()))
                    .add("form_fields", visFields)
                    .add("form_data", visData)
                    .add("summary_fields", WorkflowFormUtil.buildSummaryFields(visFields.toString(), visData.toString(), null, 4))
                    .add("status", routeStatus)
                    .add("creator_username", Strings.nullToEmpty(routeDto.getCreatorUsername()))
                    .add("creator_name", Strings.nullToEmpty(routeDto.getCreatorName()))
                    .add("create_date", routeDto.getCreateTimestamp())
                    .add("steps", steps));
        }

        JsonObjectBuilder json = Json.createObjectBuilder()
                .add("routes", routes);
        return Response.ok().entity(json.build()).build();
    }

    /**
     * Returns the current user's pending workflow count for navbar badge display.
     */
    @GET
    @Path("summary")
    public Response summary() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        if ("guest".equalsIgnoreCase(principal.getName())) {
            return Response.ok().entity(Json.createObjectBuilder()
                    .add("pending_count", 0)
                    .add("self_pending_count", 0)
                    .add("delegated_pending_count", 0)
                    .add("unassigned_count", 0)
                    .build()).build();
        }
        RouteDao routeDao = new RouteDao();
        List<String> targetIdList = getTargetIdList(null);
        Set<String> selfPendingIds = routeDao.findPendingRouteIds(targetIdList);
        Set<String> delegatedPendingIds = new com.sismics.docs.core.service.WorkflowDelegationService()
                .findAllDirectDelegatedPendingRouteIds(
                        principal.getId(), targetIdList, isCurrentRequestDelegating(), new Date());
        Set<String> totalPendingIds = new java.util.LinkedHashSet<>(selfPendingIds);
        totalPendingIds.addAll(delegatedPendingIds);
        long unassignedCount = canManageWorkflows() ? routeDao.countUnassignedRoutes() : 0L;
        return Response.ok().entity(Json.createObjectBuilder()
                .add("pending_count", totalPendingIds.size())
                .add("self_pending_count", selfPendingIds.size())
                .add("delegated_pending_count", delegatedPendingIds.size())
                .add("unassigned_count", unassignedCount)
                .build()).build();
    }

    /**
     * Returns the number of pending workflows assigned to a user (directly or via groups),
     * plus deduplicated pending workflows from currently active incoming delegations,
     * looked up by {@code username} or {@code email} (or the current authenticated user if omitted).
     * Querying another user requires {@code ADMIN} base function, unless unauthenticated intranet CIDR
     * allowlist access is explicitly enabled and the real TCP {@code request.getRemoteAddr()} matches
     * the allowlist (headers like {@code X-Forwarded-For} are never trusted).
     */
    @GET
    @Path("pending_count")
    public Response pendingCount(@QueryParam("username") String username,
                                 @QueryParam("email") String email) {
        boolean authenticated = authenticate()
                && !principal.isGuest()
                && !"guest".equalsIgnoreCase(principal.getName());
        String remoteAddr = request != null ? request.getRemoteAddr() : null;
        boolean intranetAllowed = !authenticated && ConfigUtil.isPendingCountIntranetAllowed(remoteAddr);
        if (!authenticated && !intranetAllowed) {
            throw new ForbiddenClientException();
        }

        String trimmedUsername = Strings.nullToEmpty(username).trim();
        String trimmedEmail = Strings.nullToEmpty(email).trim();
        if (!authenticated && trimmedUsername.isEmpty() && trimmedEmail.isEmpty()) {
            throw new ClientException("ValidationError", "username or email is required");
        }

        UserDao userDao = new UserDao();
        User targetUser;
        if (!trimmedUsername.isEmpty()) {
            targetUser = userDao.getActiveByUsername(trimmedUsername);
        } else if (!trimmedEmail.isEmpty()) {
            targetUser = userDao.getActiveByEmail(trimmedEmail);
        } else {
            targetUser = userDao.getById(principal.getId());
        }

        if (targetUser == null || targetUser.getDeleteDate() != null || targetUser.getDisableDate() != null) {
            throw new NotFoundException();
        }
        if (authenticated && !targetUser.getId().equals(principal.getId())) {
            checkBaseFunction(BaseFunction.ADMIN);
        }

        RouteDao routeDao = new RouteDao();
        GroupDao groupDao = new GroupDao();
        List<String> targetIdList = buildUserTargetIds(targetUser.getId(), groupDao);
        Set<String> selfRouteIds = routeDao.findPendingRouteIds(targetIdList);
        long pendingCount = selfRouteIds.size();

        Set<String> allDelegatedRouteIds = new java.util.LinkedHashSet<>();
        JsonArrayBuilder delegationsArr = Json.createArrayBuilder();
        if (!Constants.GUEST_USER_ID.equals(targetUser.getId()) && !isUserAdminWithGroups(targetUser, groupDao)) {
            Date now = new Date();
            com.sismics.docs.core.service.WorkflowDelegationService wfDelSvc =
                    new com.sismics.docs.core.service.WorkflowDelegationService();
            List<com.sismics.docs.core.dao.dto.UserDelegationDto> incoming =
                    new com.sismics.docs.core.dao.UserDelegationDao().findIncomingByDelegateId(targetUser.getId());
            for (com.sismics.docs.core.dao.dto.UserDelegationDto dto : incoming) {
                if (!dto.isActiveNow(now)) {
                    continue;
                }
                User principalUser = userDao.getById(dto.getPrincipalUserId());
                if (principalUser == null
                        || principalUser.getDeleteDate() != null
                        || principalUser.getDisableDate() != null
                        || Constants.GUEST_USER_ID.equals(principalUser.getId())
                        || isUserAdminWithGroups(principalUser, groupDao)) {
                    continue;
                }
                List<String> principalTargetIds = buildUserTargetIds(principalUser.getId(), groupDao);
                Set<String> principalRouteIds = wfDelSvc.findPendingRouteIdsForDelegation(
                        dto, principalTargetIds, selfRouteIds, routeDao);
                allDelegatedRouteIds.addAll(principalRouteIds);
                delegationsArr.add(Json.createObjectBuilder()
                        .add("username", Strings.nullToEmpty(principalUser.getUsername()))
                        .add("name", Strings.nullToEmpty(principalUser.getName()))
                        .add("scope", dto.getScope())
                        .add("pending_count", principalRouteIds.size()));
            }
        }

        long delegatedPendingCount = allDelegatedRouteIds.size();
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("username", Strings.nullToEmpty(targetUser.getUsername()))
                .add("name", Strings.nullToEmpty(targetUser.getName()));
        if (authenticated) {
            response.add("email", Strings.nullToEmpty(targetUser.getEmail()));
        }
        response.add("pending_count", pendingCount)
                .add("delegated_pending_count", delegatedPendingCount)
                .add("total_pending_count", pendingCount + delegatedPendingCount)
                .add("delegations", delegationsArr);
        return Response.ok().entity(response.build()).build();
    }

    private static List<String> buildUserTargetIds(String userId, GroupDao groupDao) {
        List<String> targetIdList = new ArrayList<>();
        targetIdList.add(userId);
        List<GroupDto> groups = groupDao.findByCriteria(
                new GroupCriteria().setUserId(userId).setRecursive(true), null);
        for (GroupDto g : groups) {
            targetIdList.add(g.getId());
        }
        return targetIdList;
    }

    private static boolean isUserAdminWithGroups(User user, GroupDao groupDao) {
        if (user == null) {
            return false;
        }
        Set<String> roleIds = new HashSet<>();
        if (!Strings.isNullOrEmpty(user.getRoleId())) {
            roleIds.add(user.getRoleId());
        }
        List<GroupDto> groups = groupDao.findByCriteria(
                new GroupCriteria().setUserId(user.getId()).setRecursive(true), null);
        for (GroupDto g : groups) {
            if (!Strings.isNullOrEmpty(g.getRoleId())) {
                roleIds.add(g.getRoleId());
            }
        }
        if (roleIds.isEmpty()) {
            return false;
        }
        Set<String> funcs = new RoleBaseFunctionDao().findByRoleId(roleIds);
        return funcs != null && funcs.contains(BaseFunction.ADMIN.name());
    }

    /**
     * Lists workflow items for the Workflow Center (pending / initiated / reviewed / all [admin only]),
     * supporting single-day or date-range filtering (dateFrom / dateTo) and keyword search.
     */
    @GET
    @Path("list")
    public Response list(@QueryParam("scope") String scope,
                         @QueryParam("delegationFilter") String delegationFilterParam,
                         @QueryParam("dateFrom") String dateFromStr,
                         @QueryParam("dateTo") String dateToStr,
                         @QueryParam("tz_offset") Integer tzOffset,
                         @QueryParam("q") String keyword,
                         @QueryParam("category") String category,
                         @QueryParam("unassignedOnly") Boolean unassignedOnly,
                         @QueryParam("offset") Integer offset,
                         @QueryParam("limit") Integer limit) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        if ("guest".equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }

        String resolvedScope = Strings.isNullOrEmpty(scope) ? "pending" : scope.trim().toLowerCase();
        if (!"pending".equals(resolvedScope) && !"initiated".equals(resolvedScope)
                && !"reviewed".equals(resolvedScope) && !"all".equals(resolvedScope)) {
            throw new ClientException("ValidationError", "Invalid scope: " + resolvedScope);
        }
        if ("all".equals(resolvedScope)) {
            checkWorkflowManager();
        }

        Date dateFrom = null;
        Date dateTo = null;
        int offsetMinutes = tzOffset == null ? 0 : tzOffset;
        LocalDate parsedFrom = parseIsoDate(dateFromStr, "dateFrom");
        LocalDate parsedTo = parseIsoDate(dateToStr, "dateTo");
        if (parsedFrom != null && parsedTo == null) {
            parsedTo = parsedFrom; // Single-day query when only dateFrom is specified
        } else if (parsedFrom == null && parsedTo != null) {
            parsedFrom = parsedTo;
        }
        if (parsedFrom != null && parsedTo != null && parsedFrom.isAfter(parsedTo)) {
            throw new ClientException("ValidationError", "dateFrom must be before or equal to dateTo");
        }
        if (parsedFrom != null) {
            LocalDateTime startLdt = parsedFrom.atStartOfDay().plusMinutes(offsetMinutes);
            dateFrom = Date.from(startLdt.toInstant(ZoneOffset.UTC));
        }
        if (parsedTo != null) {
            LocalDateTime endLdt = parsedTo.plusDays(1).atStartOfDay().plusMinutes(offsetMinutes).minusNanos(1_000_000L);
            dateTo = Date.from(endLdt.toInstant(ZoneOffset.UTC));
        }

        int resolvedOffset = offset == null || offset < 0 ? 0 : offset;
        int resolvedLimit = limit == null || limit <= 0 ? 50 : Math.min(limit, 200);

        RouteDao routeDao = new RouteDao();
        List<String> targetIdList = getTargetIdList(null);
        List<Map<String, Object>> items;
        int totalCount;
        int selfTotal = 0;
        int delegatedTotal = 0;

        if ("pending".equals(resolvedScope)) {
            String delFilter = Strings.isNullOrEmpty(delegationFilterParam)
                    ? "all" : delegationFilterParam.trim().toLowerCase(java.util.Locale.ROOT);
            if (!"all".equals(delFilter) && !"self".equals(delFilter) && !"delegated".equals(delFilter)) {
                delFilter = "all";
            }

            List<Map<String, Object>> selfRows = routeDao.findPendingStepRows(
                    targetIdList, null, dateFrom, dateTo, keyword, category);
            Set<String> selfTargetSet = new HashSet<>(targetIdList);
            for (Map<String, Object> sr : selfRows) {
                sr.put("is_delegated", Boolean.FALSE);
            }
            selfTotal = selfRows.size();

            // Merge active WORKFLOW-scoped delegated pending steps (with self-wins priority & group candidate aggregation)
            com.sismics.docs.core.service.WorkflowDelegationService wfDelSvc =
                    new com.sismics.docs.core.service.WorkflowDelegationService();
            List<com.sismics.docs.core.service.WorkflowDelegationService.ActiveWorkflowDelegation> activeDels =
                    wfDelSvc.findActiveIncomingWorkflowDelegations(principal.getId(), isCurrentRequestDelegating(), new Date());
            Map<String, Map<String, Object>> delegatedByStepKey = new java.util.LinkedHashMap<>();
            for (com.sismics.docs.core.service.WorkflowDelegationService.ActiveWorkflowDelegation del : activeDels) {
                List<Map<String, Object>> dRows = routeDao.findPendingStepRows(
                        del.getPrincipalTargetIds(), del.getAllowedRouteModelIds(), dateFrom, dateTo, keyword, category);
                for (Map<String, Object> dr : dRows) {
                    String stepTargetId = (String) dr.get("step_target_id");
                    if (stepTargetId != null && selfTargetSet.contains(stepTargetId)) {
                        continue; // Self-wins priority
                    }
                    String key = dr.get("route_id") + ":" + dr.get("step_id");
                    Map<String, Object> existing = delegatedByStepKey.get(key);
                    Map<String, String> cand = new java.util.LinkedHashMap<>();
                    cand.put("user_id", del.getPrincipalUserId());
                    cand.put("username", del.getPrincipalUsername());
                    cand.put("name", del.getPrincipalName());
                    if (existing == null) {
                        dr.put("is_delegated", Boolean.TRUE);
                        dr.put("delegated_for_user_id", del.getPrincipalUserId());
                        dr.put("delegated_for_username", del.getPrincipalUsername());
                        dr.put("delegated_for_name", del.getPrincipalName());
                        List<Map<String, String>> cands = new ArrayList<>();
                        cands.add(cand);
                        dr.put("delegated_candidates", cands);
                        delegatedByStepKey.put(key, dr);
                    } else {
                        @SuppressWarnings("unchecked")
                        List<Map<String, String>> cands = (List<Map<String, String>>) existing.get("delegated_candidates");
                        boolean dup = false;
                        for (Map<String, String> c : cands) {
                            if (del.getPrincipalUserId().equals(c.get("user_id"))) {
                                dup = true;
                                break;
                            }
                        }
                        if (!dup) {
                            cands.add(cand);
                        }
                    }
                }
            }
            List<Map<String, Object>> delegatedRows = new ArrayList<>(delegatedByStepKey.values());
            delegatedTotal = delegatedRows.size();

            List<Map<String, Object>> merged = new ArrayList<>();
            if (!"delegated".equals(delFilter)) {
                merged.addAll(selfRows);
            }
            if (!"self".equals(delFilter)) {
                merged.addAll(delegatedRows);
            }
            merged.sort((a, b) -> {
                long ta = ((Number) a.get("create_date")).longValue();
                long tb = ((Number) b.get("create_date")).longValue();
                int cmp = Long.compare(tb, ta);
                if (cmp != 0) {
                    return cmp;
                }
                boolean da = Boolean.TRUE.equals(a.get("is_delegated"));
                boolean db = Boolean.TRUE.equals(b.get("is_delegated"));
                return Boolean.compare(da, db);
            });
            totalCount = merged.size();
            int fromIdx = Math.max(0, Math.min(resolvedOffset, totalCount));
            int toIdx = Math.max(fromIdx, Math.min(fromIdx + resolvedLimit, totalCount));
            items = merged.subList(fromIdx, toIdx);
        } else {
            boolean filterUnassigned = "all".equals(resolvedScope) && Boolean.TRUE.equals(unassignedOnly);
            Map<String, Object> result = routeDao.findWorkflowItems(
                    resolvedScope, principal.getId(), targetIdList,
                    dateFrom, dateTo, keyword, category, filterUnassigned, resolvedOffset, resolvedLimit);
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> foundItems = (List<Map<String, Object>>) result.get("items");
            items = foundItems;
            totalCount = ((Number) result.get("total")).intValue();
        }

        JsonArrayBuilder arr = Json.createArrayBuilder();
        for (Map<String, Object> it : items) {
            String itFieldsStr = (String) it.get("form_fields");
            String itDataStr = (String) it.get("form_data");
            boolean isDelegatedItem = Boolean.TRUE.equals(it.get("is_delegated"));
            String itemStepId = it.get("step_id") != null ? String.valueOf(it.get("step_id")) : "";
            JsonArray itSummary;
            if (!canManageWorkflows() && itFieldsStr != null && itFieldsStr.contains("\"visible_to\"")) {
                List<RouteStepDto> itSteps = new RouteStepDao().findByCriteria(
                        new RouteStepCriteria().setRouteId(String.valueOf(it.get("route_id"))), new SortCriteria(6, true));
                String itCreatorId = it.get("creator_user_id") != null ? String.valueOf(it.get("creator_user_id")) : null;
                Set<String> itStages = new java.util.LinkedHashSet<>(WorkflowFormUtil.resolveViewerStageTokens(
                        principal.getId(), principal.getName(), principal.getGroupIdSet(), itCreatorId, itSteps));
                if (isDelegatedItem && !itemStepId.isEmpty()) {
                    String singleToken = WorkflowFormUtil.buildLogicalStepTokenMap(itSteps).get(itemStepId);
                    if (singleToken != null) {
                        itStages.add(singleToken);
                    }
                }
                JsonArray rawItF = WorkflowFormUtil.parseArrayOrEmpty(itFieldsStr);
                JsonObject rawItD = WorkflowFormUtil.parseObjectOrEmpty(itDataStr);
                JsonArray visItF = WorkflowFormUtil.filterVisibleFields(rawItF, itStages, false);
                JsonObject visItD = WorkflowFormUtil.filterVisibleData(rawItF, rawItD, itStages, false);
                itSummary = WorkflowFormUtil.buildSummaryFields(visItF.toString(), visItD.toString(), null, 4);
            } else {
                itSummary = WorkflowFormUtil.buildSummaryFields(itFieldsStr, itDataStr, null, 4);
            }
            JsonObjectBuilder itemObj = Json.createObjectBuilder()
                    .add("route_id", String.valueOf(it.get("route_id")))
                    .add("document_id", String.valueOf(it.get("document_id")))
                    .add("document_title", String.valueOf(it.get("document_title")))
                    .add("route_name", String.valueOf(it.get("route_name")))
                    .add("route_category", String.valueOf(it.get("route_category")))
                    .add("route_version", ((Number) it.get("route_version")).intValue())
                    .add("step_id", itemStepId)
                    .add("step_name", String.valueOf(it.get("step_name")))
                    .add("step_type", String.valueOf(it.get("step_type")))
                    .add("current_step_target", String.valueOf(it.get("current_step_target")))
                    .add("current_step_unassigned", Boolean.TRUE.equals(it.get("current_step_unassigned")))
                    .add("has_unassigned_step", Boolean.TRUE.equals(it.get("has_unassigned_step")))
                    .add("status", String.valueOf(it.get("status")))
                    .add("comment", String.valueOf(it.get("comment")))
                    .add("action_date", ((Number) it.get("action_date")).longValue())
                    .add("create_date", ((Number) it.get("create_date")).longValue())
                    .add("creator_username", String.valueOf(it.get("creator_username")))
                    .add("creator_name", String.valueOf(it.get("creator_name")))
                    .add("is_delegated", isDelegatedItem)
                    .add("summary_fields", itSummary);
            if (isDelegatedItem) {
                itemObj.add("delegated_for_user_id", Strings.nullToEmpty((String) it.get("delegated_for_user_id")))
                        .add("delegated_for_username", Strings.nullToEmpty((String) it.get("delegated_for_username")))
                        .add("delegated_for_name", Strings.nullToEmpty((String) it.get("delegated_for_name")));
                JsonArrayBuilder candsArr = Json.createArrayBuilder();
                @SuppressWarnings("unchecked")
                List<Map<String, String>> cands = (List<Map<String, String>>) it.get("delegated_candidates");
                if (cands != null) {
                    for (Map<String, String> c : cands) {
                        candsArr.add(Json.createObjectBuilder()
                                .add("user_id", Strings.nullToEmpty(c.get("user_id")))
                                .add("username", Strings.nullToEmpty(c.get("username")))
                                .add("name", Strings.nullToEmpty(c.get("name"))));
                    }
                }
                itemObj.add("delegated_candidates", candsArr);
            }
            arr.add(itemObj);
        }

        JsonObjectBuilder respBuilder = Json.createObjectBuilder()
                .add("total", totalCount)
                .add("items", arr);
        if ("pending".equals(resolvedScope)) {
            respBuilder.add("self_total", selfTotal)
                    .add("delegated_total", delegatedTotal);
        }
        return Response.ok().entity(respBuilder.build()).build();
    }

    /**
     * Returns full step-by-step approval details for a single workflow round,
     * restricted strictly to admins, document READ holders, or participants of that specific round.
     */
    @GET
    @Path("{routeId: [a-z0-9\\-]+}/detail")
    public Response detail(@PathParam("routeId") String routeId) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        if ("guest".equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }

        RouteDao routeDao = new RouteDao();
        Map<String, Object> header = routeDao.findRouteHeaderById(routeId);
        if (header == null) {
            throw new NotFoundException();
        }

        String documentId = String.valueOf(header.get("document_id"));
        List<String> targetIdList = getTargetIdList(null);
        boolean isWfMgr = canManageWorkflows();
        boolean docReadable = new AclDao().checkPermission(documentId, PermType.READ, targetIdList);
        Map<String, com.sismics.docs.core.service.WorkflowDelegationService.DelegatedStepMatch> allDocDelSteps =
                new com.sismics.docs.core.service.WorkflowDelegationService().resolveDelegatedStepsForDocument(
                        principal.getId(), targetIdList, isCurrentRequestDelegating(), documentId, new Date());
        Map<String, com.sismics.docs.core.service.WorkflowDelegationService.DelegatedStepMatch> routeDelSteps =
                new java.util.LinkedHashMap<>();
        for (Map.Entry<String, com.sismics.docs.core.service.WorkflowDelegationService.DelegatedStepMatch> entry : allDocDelSteps.entrySet()) {
            if (routeId.equals(entry.getValue().getRouteId())) {
                routeDelSteps.put(entry.getKey(), entry.getValue());
            }
        }
        boolean hasDelegatedStepOnRoute = !routeDelSteps.isEmpty();
        boolean isParticipant = isWfMgr || docReadable || hasDelegatedStepOnRoute
                || routeDao.isRouteParticipant(routeId, principal.getId(), targetIdList);
        if (!isParticipant) {
            throw new ForbiddenClientException();
        }

        List<RouteStepDto> stepList = new RouteStepDao().findByCriteria(
                new RouteStepCriteria().setRouteId(routeId), new SortCriteria(6, true));
        String activeStepId = null;
        for (RouteStepDto s : stepList) {
            if (s.getEndDateTimestamp() == null) {
                activeStepId = s.getId();
                break;
            }
        }
        com.sismics.docs.core.dao.RouteStepReadDao routeStepReadDao = new com.sismics.docs.core.dao.RouteStepReadDao();
        JsonArrayBuilder stepsArr = Json.createArrayBuilder();
        for (RouteStepDto stepDto : stepList) {
            boolean isDelegatedStep = routeDelSteps.containsKey(stepDto.getId());
            boolean isCurrentPending = stepDto.getId().equals(activeStepId) || isDelegatedStep;
            boolean canReassignStep = stepDto.getEndDateTimestamp() == null
                    && stepDto.getType() != RouteStepType.NOTIFY
                    && stepDto.getType() != RouteStepType.ACTIVATE_DELEGATION
                    && (isWfMgr || (stepDto.isAllowReassign() && isCurrentPending
                            && ((!RoutingUtil.UNASSIGNED_TARGET_ID.equals(stepDto.getTargetId())
                                    && targetIdList.contains(stepDto.getTargetId()))
                                || isDelegatedStep)));
            JsonObjectBuilder stepJson = stepDto.toJson().add("can_reassign", canReassignStep);
            if (isDelegatedStep) {
                appendDelegationMatchMetadata(stepJson, routeDelSteps.get(stepDto.getId()));
            }
            if (stepDto.getType() == RouteStepType.NOTIFY && stepDto.getEndDateTimestamp() != null) {
                List<Object[]> recRows = routeStepReadDao.findRecipientsByStepId(stepDto.getId());
                int readCnt = 0;
                JsonArrayBuilder recArr = Json.createArrayBuilder();
                for (Object[] r : recRows) {
                    Date readDt = QueryUtil.toDate(r[3]);
                    if (readDt != null) {
                        readCnt++;
                    }
                    JsonObjectBuilder rObj = Json.createObjectBuilder()
                            .add("user_id", r[0] == null ? "" : String.valueOf(r[0]))
                            .add("username", r[1] == null ? "" : String.valueOf(r[1]))
                            .add("name", r[2] == null ? "" : String.valueOf(r[2]));
                    if (readDt != null) {
                        rObj.add("read_date", readDt.getTime());
                    } else {
                        rObj.addNull("read_date");
                    }
                    recArr.add(rObj);
                }
                stepJson.add("read_stats", Json.createObjectBuilder()
                        .add("read_count", readCnt)
                        .add("total_count", recRows.size())
                        .add("recipients", recArr));
            }
            stepsArr.add(stepJson);
        }
        String status = computeRouteStatus(stepList);
        String creatorUserId = String.valueOf(header.get("creator_user_id"));
        boolean docWritable = new AclDao().checkPermission(documentId, PermType.WRITE, targetIdList);
        boolean isCreator = principal.getId() != null && principal.getId().equals(creatorUserId);
        boolean canManageShare = !"PENDING".equals(status)
                && (isWfMgr || docWritable || isCreator);
        boolean canCancel = "PENDING".equals(status) && (isWfMgr || isCreator);

        Set<String> detailViewerStages = new java.util.LinkedHashSet<>(WorkflowFormUtil.resolveViewerStageTokens(
                principal.getId(), principal.getName(), principal.getGroupIdSet(), creatorUserId, stepList));
        addDelegatedStepStageTokens(detailViewerStages, stepList, routeDelSteps);
        JsonArray detailRawFields = WorkflowFormUtil.parseArrayOrEmpty((String) header.get("form_fields"));
        JsonObject detailRawData = WorkflowFormUtil.parseObjectOrEmpty((String) header.get("form_data"));
        JsonArray detailVisFields = WorkflowFormUtil.filterVisibleFields(detailRawFields, detailViewerStages, isWfMgr);
        JsonObject detailVisData = WorkflowFormUtil.filterVisibleData(detailRawFields, detailRawData, detailViewerStages, isWfMgr);

        boolean hasDocxTemplate = !Strings.isNullOrEmpty(String.valueOf(header.getOrDefault("docx_template_id", "")));
        return Response.ok().entity(Json.createObjectBuilder()
                .add("route_id", String.valueOf(header.get("route_id")))
                .add("route_model_id", String.valueOf(header.get("route_model_id")))
                .add("document_id", documentId)
                .add("document_title", String.valueOf(header.get("document_title")))
                .add("document_readable", docReadable || hasDelegatedStepOnRoute)
                .add("route_name", String.valueOf(header.get("route_name")))
                .add("route_version", ((Number) header.get("route_version")).intValue())
                .add("description", String.valueOf(header.get("description")))
                .add("header", String.valueOf(header.get("header")))
                .add("footer", String.valueOf(header.get("footer")))
                .add("department_name", String.valueOf(header.get("department_name")))
                .add("external_ref", String.valueOf(header.get("external_ref")))
                .add("trigger_source", String.valueOf(header.get("trigger_source")))
                .add("share_token", canManageShare ? String.valueOf(header.get("share_token")) : "")
                .add("share_pdf_mode", String.valueOf(header.getOrDefault("share_pdf_mode", "STANDARD")))
                .add("share_append_history", Boolean.TRUE.equals(header.get("share_append_history")))
                .add("has_docx_template", hasDocxTemplate)
                .add("docx_template_name", String.valueOf(header.getOrDefault("docx_template_name", "")))
                .add("docx_append_history", Boolean.TRUE.equals(header.get("docx_append_history")))
                .add("can_export_docx", isWfMgr && hasDocxTemplate)
                .add("can_manage_share", canManageShare)
                .add("can_cancel", canCancel)
                .add("cancel_reason", String.valueOf(header.get("cancel_reason")))
                .add("cancel_username", String.valueOf(header.get("cancel_username")))
                .add("form_fields", detailVisFields)
                .add("form_data", detailVisData)
                .add("status", status)
                .add("create_date", ((Number) header.get("create_date")).longValue())
                .add("creator_username", String.valueOf(header.get("creator_username")))
                .add("creator_name", String.valueOf(header.get("creator_name")))
                .add("steps", stepsArr)
                .build()).build();
    }

    /**
     * Structured JSON query API listing workflow submissions, initiation form data, and step form data.
     * Supports filtering by routeModelId, status, dateFrom/dateTo, keyword (q), and fieldKey + fieldValue.
     */
    @GET
    @Path("records")
    public Response records(@QueryParam("routeModelId") String routeModelId,
                            @QueryParam("category") String category,
                            @QueryParam("status") String statusFilter,
                            @QueryParam("dateFrom") String dateFromStr,
                            @QueryParam("dateTo") String dateToStr,
                            @QueryParam("tz_offset") Integer tzOffset,
                            @QueryParam("q") String keyword,
                            @QueryParam("fieldKey") String fieldKey,
                            @QueryParam("fieldValue") String fieldValue,
                            @QueryParam("offset") Integer offset,
                            @QueryParam("limit") Integer limit) {
        if (!authenticate() || principal.isGuest() || "guest".equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }

        LocalDate dateFrom = parseIsoDate(dateFromStr, "dateFrom");
        LocalDate dateTo = parseIsoDate(dateToStr, "dateTo");
        if (dateFrom != null && dateTo != null && dateFrom.isAfter(dateTo)) {
            throw new ClientException("ValidationError", "dateFrom cannot be after dateTo");
        }
        int tzMin = (tzOffset != null && Math.abs(tzOffset) <= 1440) ? tzOffset : 0;
        ZoneOffset zoneOffset = ZoneOffset.ofTotalSeconds(-tzMin * 60);
        Date fromUtc = null;
        Date toUtc = null;
        if (dateFrom != null && dateTo == null) {
            fromUtc = Date.from(dateFrom.atStartOfDay().toInstant(zoneOffset));
            toUtc = Date.from(dateFrom.plusDays(1).atStartOfDay().toInstant(zoneOffset));
        } else if (dateFrom == null && dateTo != null) {
            fromUtc = Date.from(dateTo.atStartOfDay().toInstant(zoneOffset));
            toUtc = Date.from(dateTo.plusDays(1).atStartOfDay().toInstant(zoneOffset));
        } else if (dateFrom != null) {
            fromUtc = Date.from(dateFrom.atStartOfDay().toInstant(zoneOffset));
            toUtc = Date.from(dateTo.plusDays(1).atStartOfDay().toInstant(zoneOffset));
        }

        int safeOffset = (offset == null || offset < 0) ? 0 : offset;
        int safeLimit = (limit == null || limit <= 0) ? 50 : Math.min(limit, 200);
        String kwLower = Strings.nullToEmpty(keyword).trim().toLowerCase(java.util.Locale.ROOT);
        String fk = Strings.nullToEmpty(fieldKey).trim();
        String fvLower = Strings.nullToEmpty(fieldValue).trim().toLowerCase(java.util.Locale.ROOT);
        String statusUpper = Strings.nullToEmpty(statusFilter).trim().toUpperCase(java.util.Locale.ROOT);

        RouteDao routeDao = new RouteDao();
        RouteStepDao routeStepDao = new RouteStepDao();
        List<Map<String, Object>> candidates = routeDao.findRouteRecords(
                routeModelId, category, fromUtc, toUtc, principal.getId(), getTargetIdList(null), canManageWorkflows());

        List<JsonObject> matched = new ArrayList<>();
        for (Map<String, Object> rec : candidates) {
            String rid = String.valueOf(rec.get("route_id"));
            List<RouteStepDto> stepList = routeStepDao.findByCriteria(
                    new RouteStepCriteria().setRouteId(rid), new SortCriteria(6, true));
            String status = computeRouteStatus(stepList);
            if (!statusUpper.isEmpty() && !statusUpper.equals(status)) {
                continue;
            }

            JsonArray rawFormFields = WorkflowFormUtil.parseArrayOrEmpty((String) rec.get("form_fields"));
            JsonObject rawFormData = WorkflowFormUtil.parseObjectOrEmpty((String) rec.get("form_data"));
            boolean recIsWfMgr = canManageWorkflows();
            Set<String> recViewerStages = WorkflowFormUtil.resolveViewerStageTokens(
                    principal.getId(), principal.getName(), principal.getGroupIdSet(),
                    rec.get("creator_user_id") != null ? String.valueOf(rec.get("creator_user_id")) : null,
                    stepList);
            JsonArray formFields = WorkflowFormUtil.filterVisibleFields(rawFormFields, recViewerStages, recIsWfMgr);
            JsonObject formData = WorkflowFormUtil.filterVisibleData(rawFormFields, rawFormData, recViewerStages, recIsWfMgr);

            // Filter by fieldKey + fieldValue across initiation form_data and step form_data
            if (!fk.isEmpty()) {
                boolean fieldMatched = matchesFieldFilter(formData, fk, fvLower);
                if (!fieldMatched) {
                    for (RouteStepDto st : stepList) {
                        if (matchesFieldFilter(WorkflowFormUtil.parseObjectOrEmpty(st.getFormData()), fk, fvLower)) {
                            fieldMatched = true;
                            break;
                        }
                    }
                }
                if (!fieldMatched) {
                    continue;
                }
            }

            // Keyword filter across subject, route_name, description, creator, and form_data JSON
            if (!kwLower.isEmpty()) {
                StringBuilder hay = new StringBuilder();
                hay.append(rec.get("subject")).append(' ')
                   .append(rec.get("route_name")).append(' ')
                   .append(rec.get("route_category")).append(' ')
                   .append(rec.get("description")).append(' ')
                   .append(rec.get("creator_username")).append(' ')
                   .append(rec.get("creator_name")).append(' ')
                   .append(formData.toString());
                for (RouteStepDto st : stepList) {
                    if (st.getFormData() != null) hay.append(' ').append(st.getFormData());
                    if (st.getComment() != null) hay.append(' ').append(st.getComment());
                }
                if (!hay.toString().toLowerCase(java.util.Locale.ROOT).contains(kwLower)) {
                    continue;
                }
            }

            JsonArrayBuilder stepsArr = Json.createArrayBuilder();
            for (RouteStepDto st : stepList) {
                stepsArr.add(st.toJson());
            }
            matched.add(Json.createObjectBuilder()
                    .add("route_id", rid)
                    .add("route_model_id", String.valueOf(rec.get("route_model_id")))
                    .add("route_name", String.valueOf(rec.get("route_name")))
                    .add("route_category", String.valueOf(rec.get("route_category")))
                    .add("route_version", ((Number) rec.get("route_version")).intValue())
                    .add("status", status)
                    .add("document_id", String.valueOf(rec.get("document_id")))
                    .add("subject", String.valueOf(rec.get("subject")))
                    .add("description", String.valueOf(rec.get("description")))
                    .add("creator_username", String.valueOf(rec.get("creator_username")))
                    .add("creator_name", String.valueOf(rec.get("creator_name")))
                    .add("create_date", ((Number) rec.get("create_date")).longValue())
                    .add("form_fields", formFields)
                    .add("form_data", formData)
                    .add("steps", stepsArr)
                    .build());
        }

        int total = matched.size();
        int fromIdx = Math.min(safeOffset, total);
        int toIdx = Math.min(fromIdx + safeLimit, total);
        JsonArrayBuilder recordsArr = Json.createArrayBuilder();
        for (int i = fromIdx; i < toIdx; i++) {
            recordsArr.add(matched.get(i));
        }

        return Response.ok().entity(Json.createObjectBuilder()
                .add("total", total)
                .add("records", recordsArr)
                .build()).build();
    }

    /**
     * Reassigns a pending (unended) route step to another active user or group.
     * Allowed for Admins / Workflow Manager groups on any pending step, OR for the current step's
     * active assignee (user or group member) when the step has {@code allow_reassign} enabled.
     */
    @POST
    @Path("step/{stepId: [a-z0-9\\-]+}/reassign")
    public Response reassignStep(@PathParam("stepId") String stepId,
                                 @FormParam("targetType") String targetTypeStr,
                                 @FormParam("targetName") String targetName,
                                 @FormParam("reason") String reason,
                                 @FormParam("delegatedForUserId") String delegatedForUserIdParam) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        RouteStepDao routeStepDao = new RouteStepDao();
        RouteStep step = routeStepDao.getActiveById(stepId);
        if (step == null) {
            throw new NotFoundException();
        }
        if (step.getEndDate() != null) {
            throw new ClientException("StepAlreadyCompleted", "Completed or cancelled steps cannot be reassigned");
        }

        // Resolve route & document
        RouteDao routeDao = new RouteDao();
        Map<String, Object> header = routeDao.findRouteHeaderById(step.getRouteId());
        if (header == null) {
            throw new NotFoundException();
        }
        String documentId = String.valueOf(header.get("document_id"));
        List<RouteStepDto> currentSteps = routeStepDao.getCurrentSteps(documentId);
        boolean isCurrentStep = false;
        for (RouteStepDto cs : currentSteps) {
            if (stepId.equals(cs.getId())) {
                isCurrentStep = true;
                break;
            }
        }

        List<String> targetIdList = getTargetIdList(null);
        boolean isWfMgr = canManageWorkflows();
        boolean isAllowedAssignee = step.isAllowReassign() && isCurrentStep
                && !RoutingUtil.UNASSIGNED_TARGET_ID.equals(step.getTargetId())
                && targetIdList.contains(step.getTargetId());
        com.sismics.docs.core.service.WorkflowDelegationService.DelegatedStepMatch delMatch = null;
        if (!isWfMgr && !isAllowedAssignee && step.isAllowReassign() && isCurrentStep) {
            try {
                delMatch = new com.sismics.docs.core.service.WorkflowDelegationService()
                        .resolveDelegatedStep(principal.getId(), targetIdList, isCurrentRequestDelegating(),
                                documentId, stepId, delegatedForUserIdParam, new Date())
                        .orElse(null);
            } catch (SecurityException se) {
                throw new ForbiddenClientException();
            }
        }
        if (!isWfMgr && !isAllowedAssignee && delMatch == null) {
            throw new ForbiddenClientException();
        }

        targetTypeStr = ValidationUtil.validateLength(targetTypeStr, "targetType", 1, 20, false).trim().toUpperCase(java.util.Locale.ROOT);
        targetName = ValidationUtil.validateLength(targetName, "targetName", 1, 100, false).trim();
        reason = reason == null ? "" : reason.trim();
        if (reason.isEmpty()) {
            throw new ClientException("ValidationError", "Reassignment reason is required");
        }
        reason = ValidationUtil.validateLength(reason, "reason", 1, 500, false);

        AclTargetType targetType;
        try {
            targetType = AclTargetType.valueOf(targetTypeStr);
        } catch (IllegalArgumentException e) {
            throw new ClientException("ValidationError", "Invalid targetType: " + targetTypeStr);
        }

        String newTargetId;
        String resolvedTargetName;
        if (targetType == AclTargetType.USER) {
            User u = new UserDao().getActiveByUsername(targetName);
            if (u == null) {
                throw new ClientException("ValidationError", "Target user not found or disabled: " + targetName);
            }
            newTargetId = u.getId();
            resolvedTargetName = u.getUsername();
        } else if (targetType == AclTargetType.GROUP) {
            com.sismics.docs.core.model.jpa.Group g = new GroupDao().getActiveByName(targetName);
            if (g == null) {
                throw new ClientException("ValidationError", "Target group not found: " + targetName);
            }
            newTargetId = g.getId();
            resolvedTargetName = g.getName();
        } else {
            throw new ClientException("ValidationError", "Unsupported targetType: " + targetTypeStr);
        }

        if (newTargetId.equals(step.getTargetId())) {
            throw new ClientException("SameTargetNotAllowed", "New target must be different from the current target");
        }

        String prevTargetType = "USER";
        String prevTargetName = step.getTargetId();
        if (RoutingUtil.UNASSIGNED_TARGET_ID.equals(step.getTargetId())) {
            prevTargetType = RoutingUtil.UNASSIGNED_TARGET_ID;
            prevTargetName = RoutingUtil.UNASSIGNED_TARGET_ID;
        } else {
            User prevUser = new UserDao().getById(step.getTargetId());
            if (prevUser != null) {
                prevTargetType = "USER";
                prevTargetName = prevUser.getUsername();
            } else {
                com.sismics.docs.core.model.jpa.Group prevGroup = new GroupDao().getActiveById(step.getTargetId());
                if (prevGroup != null) {
                    prevTargetType = "GROUP";
                    prevTargetName = prevGroup.getName();
                }
            }
        }

        // Append reassignment entry to JSON array (with 4000-char safe cap keeping newest entries)
        List<JsonObject> logEntries = new ArrayList<>();
        JsonArray existingLogs = WorkflowFormUtil.parseArrayOrEmpty(step.getReassignLog());
        for (int i = 0; i < existingLogs.size(); i++) {
            logEntries.add(existingLogs.getJsonObject(i));
        }
        JsonObjectBuilder newEntryBuilder = Json.createObjectBuilder()
                .add("at", System.currentTimeMillis())
                .add("by", principal.getName())
                .add("from_type", prevTargetType)
                .add("from_name", prevTargetName)
                .add("to_type", targetType.name())
                .add("to_name", resolvedTargetName)
                .add("reason", reason);
        if (delMatch != null) {
            newEntryBuilder.add("delegated_for", delMatch.getPrimaryPrincipal().getUsername())
                    .add("delegated_for_name", delMatch.getPrimaryPrincipal().getName());
        }
        JsonObject newEntry = newEntryBuilder.build();
        logEntries.add(newEntry);

        String serializedLogs = buildCappedJsonArray(logEntries, 3950);
        routeStepDao.reassignTarget(stepId, newTargetId, serializedLogs);

        // Audit log on parent Route
        Route routeEntity = ThreadLocalContext.get().getEntityManager().find(Route.class, step.getRouteId());
        if (routeEntity != null) {
            if (delMatch != null) {
                com.sismics.docs.core.util.AuditLogUtil.create(routeEntity, AuditLogType.UPDATE, principal.getId(),
                        "[Delegate: " + principal.getName() + " -> " + delMatch.getPrimaryPrincipal().getUsername()
                                + "] Reassigned step " + step.getName() + " to " + resolvedTargetName);
            } else {
                com.sismics.docs.core.util.AuditLogUtil.create(routeEntity, AuditLogType.UPDATE, principal.getId());
            }
        }

        com.sismics.docs.core.model.context.AppContext.getInstance()
                .getWebhookDeliveryService()
                .dispatchRouteEventAsync(step.getRouteId(), com.sismics.docs.core.service.WebhookDeliveryService.EVENT_STEP_PROGRESS);

        // Reload updated step DTO
        List<RouteStepDto> stepList = routeStepDao.findByCriteria(
                new RouteStepCriteria().setRouteId(step.getRouteId()), new SortCriteria(6, true));
        RouteStepDto updatedDto = null;
        for (RouteStepDto dto : stepList) {
            if (stepId.equals(dto.getId())) {
                updatedDto = dto;
                break;
            }
        }
        if (updatedDto != null) {
            // Ensure new target has READ ACL on the document (without revoking old target's existing ACLs)
            RoutingUtil.updateAcl(documentId, updatedDto, null, principal.getId());
            if (isCurrentStep) {
                RoutingUtil.sendRouteStepEmail(documentId, updatedDto);
            }
        }

        JsonObjectBuilder resp = Json.createObjectBuilder()
                .add("status", "ok")
                .add("is_current_step", isCurrentStep);
        if (updatedDto != null) {
            resp.add("step", updatedDto.toJson());
        }
        return Response.ok().entity(resp.build()).build();
    }

    private static String buildCappedJsonArray(List<JsonObject> entries, int maxLen) {
        List<JsonObject> copy = new ArrayList<>(entries);
        while (copy.size() > 1) {
            JsonArrayBuilder b = Json.createArrayBuilder();
            for (JsonObject o : copy) b.add(o);
            String s = b.build().toString();
            if (s.length() <= maxLen) return s;
            copy.remove(0);
        }
        JsonArrayBuilder b = Json.createArrayBuilder();
        for (JsonObject o : copy) b.add(o);
        return b.build().toString();
    }

    private static boolean matchesFieldFilter(JsonObject data, String fieldKey, String fieldValueLower) {
        if (data == null || !data.containsKey(fieldKey) || data.isNull(fieldKey)) {
            return false;
        }
        if (fieldValueLower.isEmpty()) {
            return true;
        }
        JsonValue v = data.get(fieldKey);
        String text = v.getValueType() == JsonValue.ValueType.STRING
                ? ((JsonString) v).getString()
                : v.toString();
        return text.toLowerCase(java.util.Locale.ROOT).contains(fieldValueLower);
    }

    /**
     * Lists workflow rounds with active public PDF share links.
     * Supports scope=mine (initiator or document WRITE) and scope=all (ADMIN / Workflow Manager).
     */
    @GET
    @Path("share/list")
    public Response listShares(@QueryParam("scope") String scope) {
        if (!authenticate() || principal.isGuest() || "guest".equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }
        boolean allScope = "all".equalsIgnoreCase(scope) && canManageWorkflows();
        List<Map<String, Object>> rows = new RouteDao().findSharedRoutes(allScope, principal.getId(), getTargetIdList(null));
        JsonArrayBuilder arr = Json.createArrayBuilder();
        for (Map<String, Object> m : rows) {
            arr.add(Json.createObjectBuilder()
                    .add("route_id", String.valueOf(m.get("route_id")))
                    .add("document_id", String.valueOf(m.get("document_id")))
                    .add("document_title", String.valueOf(m.get("document_title")))
                    .add("route_name", String.valueOf(m.get("route_name")))
                    .add("route_version", ((Number) m.get("route_version")).intValue())
                    .add("create_date", ((Number) m.get("create_date")).longValue())
                    .add("creator_username", String.valueOf(m.get("creator_username")))
                    .add("creator_name", String.valueOf(m.get("creator_name")))
                    .add("share_token", String.valueOf(m.get("share_token")))
                    .add("department_name", String.valueOf(m.get("department_name"))));
        }
        return Response.ok().entity(Json.createObjectBuilder()
                .add("shares", arr)
                .build()).build();
    }

    /**
     * Enables or disables a public unauthenticated PDF share link for a finished workflow round.
     * Restricted to the route's initiator, ADMIN, or Workflow Manager group members.
     */
    @POST
    @Path("{routeId: [a-z0-9\\-]+}/share")
    public Response toggleShare(@PathParam("routeId") String routeId,
                                @FormParam("enabled") Boolean enabled,
                                @FormParam("pdf_mode") String pdfMode,
                                @FormParam("append_history") Boolean appendHistory) {
        if (!authenticate() || principal.isGuest() || "guest".equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }
        boolean enable = Boolean.TRUE.equals(enabled);

        RouteDao routeDao = new RouteDao();
        Map<String, Object> header = routeDao.findRouteHeaderById(routeId);
        if (header == null) {
            throw new NotFoundException();
        }
        String creatorUserId = String.valueOf(header.get("creator_user_id"));
        String docId = String.valueOf(header.get("document_id"));
        boolean docWritable = new AclDao().checkPermission(docId, PermType.WRITE, getTargetIdList(null));
        boolean allowed = canManageWorkflows()
                || docWritable
                || (principal.getId() != null && principal.getId().equals(creatorUserId));
        if (!allowed) {
            throw new ForbiddenClientException();
        }

        List<RouteStepDto> stepList = new RouteStepDao().findByCriteria(
                new RouteStepCriteria().setRouteId(routeId), new SortCriteria(6, true));
        String status = computeRouteStatus(stepList);
        if (enable && "PENDING".equals(status)) {
            throw new ClientException("RouteNotFinished", "Public PDF sharing can only be enabled after the workflow has finished");
        }

        boolean hasTemplate = !Strings.isNullOrEmpty(String.valueOf(header.getOrDefault("docx_template_id", "")));
        String effectiveMode = ("TEMPLATE".equalsIgnoreCase(pdfMode) && hasTemplate) ? "TEMPLATE" : "STANDARD";
        boolean defaultAppend = Boolean.TRUE.equals(header.get("docx_append_history"));
        boolean effectiveAppend = appendHistory != null ? appendHistory : defaultAppend;

        String token;
        if (enable) {
            String existing = String.valueOf(header.get("share_token"));
            token = !Strings.isNullOrEmpty(existing) ? existing : generateShareToken();
        } else {
            token = null;
        }
        routeDao.updateShareToken(routeId, token, effectiveMode, effectiveAppend);

        return Response.ok().entity(Json.createObjectBuilder()
                .add("status", "ok")
                .add("enabled", enable)
                .add("share_token", Strings.nullToEmpty(token))
                .add("share_pdf_mode", effectiveMode)
                .add("share_append_history", effectiveAppend)
                .build()).build();
    }

    private static String generateShareToken() {
        byte[] bytes = new byte[16];
        new java.security.SecureRandom().nextBytes(bytes);
        StringBuilder sb = new StringBuilder(32);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    /**
     * Exports a document's complete workflow approval history (all rounds, versions, files, and comments) as a PDF.
     * Supports unauthenticated inline preview via {@code shareToken}.
     */
    @GET
    @Path("export")
    public Response exportPdf(@QueryParam("documentId") String documentId,
                              @QueryParam("routeId") String routeId,
                              @QueryParam("shareToken") String shareToken,
                              @QueryParam("mode") String mode,
                              @QueryParam("format") String format,
                              @QueryParam("appendHistory") Boolean appendHistory,
                              @QueryParam("lang") String lang,
                              @QueryParam("tz_offset") Integer tzOffset) {
        RouteDao routeDao = new RouteDao();
        RouteStepDao routeStepDao = new RouteStepDao();
        DocumentDto documentDto;
        List<RouteDto> routeDtoList;
        String exportedBy;
        boolean inlineDisposition = false;
        String effectiveMode = Strings.nullToEmpty(mode).trim().toLowerCase(java.util.Locale.ROOT);
        String effectiveFormat = Strings.nullToEmpty(format).trim().toLowerCase(java.util.Locale.ROOT);
        Boolean effectiveAppendHistory = appendHistory;

        if (!Strings.isNullOrEmpty(shareToken)) {
            Map<String, Object> header = routeDao.findRouteHeaderByShareToken(shareToken.trim());
            if (header == null) {
                throw new NotFoundException();
            }
            String resolvedRouteId = String.valueOf(header.get("route_id"));
            String resolvedDocId = String.valueOf(header.get("document_id"));
            documentDto = new DocumentDto();
            documentDto.setId(resolvedDocId);
            documentDto.setTitle(String.valueOf(header.get("document_title")));
            documentId = resolvedDocId;

            RouteDto single = new RouteDto()
                    .setId(resolvedRouteId)
                    .setRouteModelId(String.valueOf(header.get("route_model_id")))
                    .setName(String.valueOf(header.get("route_name")))
                    .setVersion(((Number) header.get("route_version")).intValue())
                    .setDescription(String.valueOf(header.get("description")))
                    .setHeader(String.valueOf(header.get("header")))
                    .setFooter(String.valueOf(header.get("footer")))
                    .setDepartmentName(String.valueOf(header.get("department_name")))
                    .setFormFields((String) header.get("form_fields"))
                    .setFormData((String) header.get("form_data"))
                    .setCreateTimestamp(((Number) header.get("create_date")).longValue())
                    .setCreatorUsername(String.valueOf(header.get("creator_username")))
                    .setCreatorName(String.valueOf(header.get("creator_name")))
                    .setDocxTemplateId(String.valueOf(header.getOrDefault("docx_template_id", "")))
                    .setDocxTemplateName(String.valueOf(header.getOrDefault("docx_template_name", "")))
                    .setDocxAppendHistory(Boolean.TRUE.equals(header.get("docx_append_history")))
                    .setSharePdfMode(String.valueOf(header.getOrDefault("share_pdf_mode", "STANDARD")))
                    .setShareAppendHistory(Boolean.TRUE.equals(header.get("share_append_history")));
            routeDtoList = java.util.Collections.singletonList(single);
            exportedBy = "Public Share Link";
            inlineDisposition = true;
            // Public share always outputs PDF and obeys the route's configured share_pdf_mode
            effectiveFormat = "pdf";
            if ("TEMPLATE".equalsIgnoreCase(single.getSharePdfMode()) && !Strings.isNullOrEmpty(single.getDocxTemplateId())) {
                effectiveMode = "template";
                effectiveAppendHistory = single.isShareAppendHistory();
            } else {
                effectiveMode = "standard";
            }
        } else {
            if (!authenticate()) {
                throw new ForbiddenClientException();
            }
            if ("guest".equalsIgnoreCase(principal.getName())) {
                throw new ForbiddenClientException();
            }

            List<String> targetIdList = getTargetIdList(null);
            boolean isWfMgr = canManageWorkflows();
            if ("docx".equals(effectiveFormat) && !isWfMgr) {
                throw new ForbiddenClientException();
            }
            exportedBy = principal.getName();

            if (!Strings.isNullOrEmpty(routeId)) {
                Map<String, Object> header = routeDao.findRouteHeaderById(routeId.trim());
                if (header == null) {
                    throw new NotFoundException();
                }
                String resolvedDocId = String.valueOf(header.get("document_id"));
                boolean docReadable = new AclDao().checkPermission(resolvedDocId, PermType.READ, targetIdList);
                Set<String> delegatedRouteIds = new com.sismics.docs.core.service.WorkflowDelegationService()
                        .findDelegatedRouteIdsForDocument(
                                principal.getId(), targetIdList, isCurrentRequestDelegating(), resolvedDocId, new Date());
                if (!isWfMgr && !docReadable
                        && !delegatedRouteIds.contains(routeId.trim())
                        && !routeDao.isRouteParticipant(routeId.trim(), principal.getId(), targetIdList)) {
                    throw new ForbiddenClientException();
                }
                documentDto = new DocumentDto();
                documentDto.setId(resolvedDocId);
                documentDto.setTitle(String.valueOf(header.get("document_title")));
                documentId = resolvedDocId;

                RouteDto single = new RouteDto()
                        .setId(routeId.trim())
                        .setRouteModelId(String.valueOf(header.get("route_model_id")))
                        .setName(String.valueOf(header.get("route_name")))
                        .setVersion(((Number) header.get("route_version")).intValue())
                        .setDescription(String.valueOf(header.get("description")))
                        .setHeader(String.valueOf(header.get("header")))
                        .setFooter(String.valueOf(header.get("footer")))
                        .setDepartmentName(String.valueOf(header.get("department_name")))
                        .setFormFields((String) header.get("form_fields"))
                        .setFormData((String) header.get("form_data"))
                        .setCreateTimestamp(((Number) header.get("create_date")).longValue())
                        .setCreatorUsername(String.valueOf(header.get("creator_username")))
                        .setCreatorName(String.valueOf(header.get("creator_name")))
                        .setDocxTemplateId(String.valueOf(header.getOrDefault("docx_template_id", "")))
                        .setDocxTemplateName(String.valueOf(header.getOrDefault("docx_template_name", "")))
                        .setDocxAppendHistory(Boolean.TRUE.equals(header.get("docx_append_history")));
                routeDtoList = java.util.Collections.singletonList(single);
            } else {
                ValidationUtil.validateRequired(documentId, "documentId");
                DocumentDao documentDao = new DocumentDao();
                documentDto = documentDao.getDocument(documentId, PermType.READ, targetIdList);
                boolean hasOwnReadAcl = documentDto != null;
                Set<String> delegatedRouteIds = !hasOwnReadAcl
                        ? new com.sismics.docs.core.service.WorkflowDelegationService().findDelegatedRouteIdsForDocument(
                                principal.getId(), targetIdList, isCurrentRequestDelegating(), documentId, new Date())
                        : java.util.Collections.emptySet();
                if (documentDto == null && !delegatedRouteIds.isEmpty()) {
                    documentDto = documentDao.getDocumentByIdWithoutAcl(documentId);
                }
                if (documentDto == null) {
                    throw new NotFoundException();
                }
                List<RouteDto> allDocRoutes = routeDao.findByCriteria(new RouteCriteria()
                        .setDocumentId(documentId), new SortCriteria(2, true));
                if (!hasOwnReadAcl && !isWfMgr) {
                    routeDtoList = new ArrayList<>();
                    for (RouteDto r : allDocRoutes) {
                        if (delegatedRouteIds.contains(r.getId())) {
                            routeDtoList.add(r);
                        }
                    }
                } else {
                    routeDtoList = allDocRoutes;
                }
                if (routeDtoList.isEmpty()) {
                    throw new NotFoundException();
                }
            }
        }

        List<WorkflowPdfExportService.RoundRecord> rounds = new ArrayList<>();
        int roundNum = 1;
        boolean pdfIsPublicShare = !Strings.isNullOrEmpty(shareToken);
        boolean pdfIsWfMgr = !pdfIsPublicShare && canManageWorkflows();
        Map<String, com.sismics.docs.core.service.WorkflowDelegationService.DelegatedStepMatch> pdfDelegatedMap =
                !pdfIsPublicShare
                        ? new com.sismics.docs.core.service.WorkflowDelegationService().resolveDelegatedStepsForDocument(
                                principal.getId(), getTargetIdList(null), isCurrentRequestDelegating(), documentId, new Date())
                        : java.util.Collections.emptyMap();
        for (RouteDto routeDto : routeDtoList) {
            List<RouteStepDto> steps = routeStepDao.findByCriteria(new RouteStepCriteria()
                    .setRouteId(routeDto.getId()), new SortCriteria(6, true));
            Set<String> pdfViewerStages;
            if (pdfIsPublicShare) {
                pdfViewerStages = java.util.Collections.emptySet();
            } else {
                pdfViewerStages = new java.util.LinkedHashSet<>(WorkflowFormUtil.resolveViewerStageTokens(
                        principal.getId(), principal.getName(), principal.getGroupIdSet(), routeDto.getCreatorUserId(), steps));
                addDelegatedStepStageTokens(pdfViewerStages, steps, pdfDelegatedMap);
            }
            JsonArray rawPdfFields = WorkflowFormUtil.parseArrayOrEmpty(routeDto.getFormFields());
            JsonObject rawPdfData = WorkflowFormUtil.parseObjectOrEmpty(routeDto.getFormData());
            JsonArray visPdfFields = WorkflowFormUtil.filterVisibleFields(rawPdfFields, pdfViewerStages, pdfIsWfMgr);
            JsonObject visPdfData = WorkflowFormUtil.filterVisibleData(rawPdfFields, rawPdfData, pdfViewerStages, pdfIsWfMgr);
            routeDto.setFormFields(visPdfFields.toString());
            routeDto.setFormData(visPdfData.toString());
            rounds.add(new WorkflowPdfExportService.RoundRecord(
                    roundNum++, routeDto, computeRouteStatus(steps), steps));
        }

        boolean useTemplateMode = "template".equals(effectiveMode) || "docx".equals(effectiveFormat);
        String safeTitle = Strings.nullToEmpty(documentDto.getTitle()).replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (safeTitle.isEmpty()) {
            safeTitle = documentId;
        }

        if (useTemplateMode) {
            // Find the target round with a DOCX template (latest round if document-level)
            WorkflowPdfExportService.RoundRecord targetRound = null;
            for (int ri = rounds.size() - 1; ri >= 0; ri--) {
                if (!Strings.isNullOrEmpty(rounds.get(ri).route.getDocxTemplateId())) {
                    targetRound = rounds.get(ri);
                    break;
                }
            }
            if (targetRound == null) {
                throw new NotFoundException();
            }
            com.sismics.docs.core.service.WorkflowDocxTemplateService tplSvc =
                    new com.sismics.docs.core.service.WorkflowDocxTemplateService();
            java.nio.file.Path tplPath = tplSvc.resolveTemplatePath(targetRound.route.getDocxTemplateId());
            if (tplPath == null) {
                throw new NotFoundException();
            }
            com.sismics.docs.core.service.WorkflowDocxTemplateService.TemplateContext tplCtx =
                    tplSvc.buildContext(documentDto, targetRound.route, targetRound.steps, targetRound.status, lang, tzOffset);

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            boolean asDocx = "docx".equals(effectiveFormat);
            boolean doAppendHistory = effectiveAppendHistory != null
                    ? effectiveAppendHistory
                    : targetRound.route.isDocxAppendHistory();
            try {
                if (asDocx) {
                    tplSvc.renderDocx(tplPath, tplCtx, baos);
                } else {
                    tplSvc.renderPdf(tplPath, tplCtx, targetRound, documentDto, exportedBy, doAppendHistory, lang, tzOffset, baos);
                }
            } catch (Exception e) {
                throw new com.sismics.rest.exception.ServerException("TemplateExportError", "Error exporting workflow template", e);
            }
            byte[] outBytes = baos.toByteArray();
            String ext = asDocx ? ".docx" : ".pdf";
            String fileName = "workflow-" + safeTitle + ext;
            String encodedFileName = URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20");
            String mediaType = asDocx
                    ? "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                    : "application/pdf";
            StreamingOutput stream = os -> {
                os.write(outBytes);
                os.flush();
            };
            String dispType = (inlineDisposition && !asDocx) ? "inline" : "attachment";
            return Response.ok(stream, mediaType)
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            dispType + "; filename=\"workflow" + ext + "\"; filename*=UTF-8''" + encodedFileName)
                    .header(HttpHeaders.CONTENT_LENGTH, outBytes.length)
                    .build();
        }

        List<File> files = new FileDao().getByDocumentId(null, documentId);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try {
            new WorkflowPdfExportService().exportPdf(
                    documentDto, files, rounds, exportedBy, lang, tzOffset, baos);
        } catch (Exception e) {
            throw new com.sismics.rest.exception.ServerException("PdfExportError", "Error exporting workflow PDF", e);
        }

        byte[] pdfBytes = baos.toByteArray();
        String fileName = "workflow-" + safeTitle + ".pdf";
        String encodedFileName = URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20");
        StreamingOutput stream = os -> {
            os.write(pdfBytes);
            os.flush();
        };
        String dispType = inlineDisposition ? "inline" : "attachment";
        return Response.ok(stream, "application/pdf")
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        dispType + "; filename=\"workflow.pdf\"; filename*=UTF-8''" + encodedFileName)
                .header(HttpHeaders.CONTENT_LENGTH, pdfBytes.length)
                .build();
    }

    private static final java.util.Set<String> ALLOWED_FINISHED_TRANSITIONS = java.util.Set.of(
            "APPROVED", "VALIDATED", "REJECTED", "CANCELLED", "SKIPPED", "NOTIFIED", "ACTIVATED"
    );

    /**
     * Lists workflows containing executed NOTIFY steps addressed to the current user.
     */
    @GET
    @Path("notified")
    @Produces(MediaType.APPLICATION_JSON)
    public Response listNotified(
            @QueryParam("read_status") String readStatus,
            @QueryParam("offset") Integer offsetParam,
            @QueryParam("limit") Integer limitParam) {
        if (!authenticate() || principal.isGuest() || "guest".equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }
        String statusFilter = Strings.nullToEmpty(readStatus).trim().toLowerCase(java.util.Locale.ROOT);
        if (!"unread".equals(statusFilter) && !"read".equals(statusFilter)) {
            statusFilter = "all";
        }
        int offset = offsetParam != null ? Math.max(0, offsetParam) : 0;
        int limit = limitParam != null ? Math.min(Math.max(1, limitParam), 100) : 20;

        com.sismics.docs.core.dao.RouteStepReadDao readDao = new com.sismics.docs.core.dao.RouteStepReadDao();
        long total = readDao.countNotifiedRoutesByUser(principal.getId(), statusFilter);
        long unreadTotal = readDao.countUnreadByUserId(principal.getId());
        List<Object[]> rows = readDao.findNotifiedRoutesByUser(principal.getId(), statusFilter, offset, limit);
        JsonArrayBuilder arr = Json.createArrayBuilder();
        for (Object[] r : rows) {
            long lastNotified = QueryUtil.toEpochMillisOrZero(r[6]);
            long unreadCnt = r[7] instanceof Number ? ((Number) r[7]).longValue() : 0L;
            long totalCnt = r[8] instanceof Number ? ((Number) r[8]).longValue() : 0L;
            arr.add(Json.createObjectBuilder()
                    .add("route_id", String.valueOf(r[0]))
                    .add("document_id", String.valueOf(r[1]))
                    .add("document_title", r[2] == null ? "" : String.valueOf(r[2]))
                    .add("route_name", r[3] == null ? "" : String.valueOf(r[3]))
                    .add("creator_username", r[4] == null ? "" : String.valueOf(r[4]))
                    .add("creator_name", r[5] == null ? "" : String.valueOf(r[5]))
                    .add("last_notified_at", lastNotified)
                    .add("unread_count", unreadCnt)
                    .add("total_count", totalCnt)
                    .add("is_unread", unreadCnt > 0));
        }
        return Response.ok(Json.createObjectBuilder()
                .add("total", total)
                .add("unread_total", unreadTotal)
                .add("offset", offset)
                .add("limit", limit)
                .add("routes", arr)
                .build()).build();
    }

    /**
     * Returns unread NOTIFY workflow count for the current user.
     */
    @GET
    @Path("notified/unread_count")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getNotifiedUnreadCount() {
        if (!authenticate() || principal.isGuest() || "guest".equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }
        long count = new com.sismics.docs.core.dao.RouteStepReadDao().countUnreadByUserId(principal.getId());
        return Response.ok(Json.createObjectBuilder().add("count", count).build()).build();
    }

    /**
     * Marks all unread NOTIFY steps for the current user on a specific route as read.
     */
    @POST
    @Path("{routeId: [a-z0-9\\-]+}/mark_notified_read")
    @Produces(MediaType.APPLICATION_JSON)
    public Response markNotifiedRead(@PathParam("routeId") String routeId) {
        if (!authenticate() || principal.isGuest() || "guest".equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }
        com.sismics.docs.core.dao.RouteStepReadDao readDao = new com.sismics.docs.core.dao.RouteStepReadDao();
        int updated = readDao.markRouteReadByUser(routeId, principal.getId());
        long remaining = readDao.countUnreadByUserId(principal.getId());
        return Response.ok(Json.createObjectBuilder()
                .add("status", "ok")
                .add("updated", updated)
                .add("unread_total", remaining)
                .build()).build();
    }

    /**
     * Marks all unread NOTIFY steps for the current user across all routes as read.
     */
    @POST
    @Path("notified/mark_all_read")
    @Produces(MediaType.APPLICATION_JSON)
    public Response markAllNotifiedRead() {
        if (!authenticate() || principal.isGuest() || "guest".equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }
        com.sismics.docs.core.dao.RouteStepReadDao readDao = new com.sismics.docs.core.dao.RouteStepReadDao();
        int updated = readDao.markAllReadByUser(principal.getId());
        return Response.ok(Json.createObjectBuilder()
                .add("status", "ok")
                .add("updated", updated)
                .add("unread_total", 0)
                .build()).build();
    }

    @GET
    @Path("{routeId: [a-z0-9\\-]+}/maintain")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getMaintainSnapshot(@PathParam("routeId") String routeId) {
        if (!authenticate() || !isDirectAdminMaintenanceEnabled()) {
            throw new ForbiddenClientException();
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Route route = em.find(Route.class, routeId);
        if (route == null || route.getDeleteDate() != null) {
            throw new NotFoundException();
        }
        Document doc = em.find(Document.class, route.getDocumentId());
        if (doc == null || doc.getDeleteDate() != null) {
            throw new NotFoundException();
        }

        RouteStepDao routeStepDao = new RouteStepDao();
        List<RouteStepDto> steps = routeStepDao.findByCriteria(new RouteStepCriteria().setRouteId(routeId), new SortCriteria(1, true));
        if ("PENDING".equals(computeRouteStatus(steps))) {
            throw new ClientException("ValidationError", "Only finished workflows can be maintained");
        }

        JsonArrayBuilder stepsArr = Json.createArrayBuilder();
        for (RouteStepDto s : steps) {
            JsonObjectBuilder sb = Json.createObjectBuilder()
                    .add("id", s.getId())
                    .add("name", Strings.nullToEmpty(s.getName()))
                    .add("type", s.getType() != null ? s.getType().name() : "VALIDATE")
                    .add("transition", Strings.nullToEmpty(s.getTransition()))
                    .add("comment", Strings.nullToEmpty(s.getComment()))
                    .add("validator_username", Strings.nullToEmpty(s.getValidatorUserName()))
                    .add("delegated_for_username", Strings.nullToEmpty(s.getDelegatedForUserName()))
                    .add("delegated_for_name", Strings.nullToEmpty(s.getDelegatedForName()))
                    .add("form_fields", WorkflowFormUtil.parseArrayOrEmpty(s.getFormFields()))
                    .add("form_data", WorkflowFormUtil.parseObjectOrEmpty(s.getFormData()))
                    .add("reassign_logs", WorkflowFormUtil.parseArrayOrEmpty(s.getReassignLog()));
            if (s.getEndDateTimestamp() != null) {
                sb.add("end_date", s.getEndDateTimestamp());
            }
            stepsArr.add(sb);
        }

        JsonArrayBuilder filesArr = Json.createArrayBuilder();
        List<File> docFiles = new FileDao().getByDocumentId(null, doc.getId());
        for (File f : docFiles) {
            filesArr.add(Json.createObjectBuilder()
                    .add("id", f.getId())
                    .add("name", Strings.nullToEmpty(f.getName()))
                    .add("mimetype", Strings.nullToEmpty(f.getMimeType()))
                    .add("size", f.getSize() != null ? f.getSize() : 0L));
        }

        @SuppressWarnings("unchecked")
        List<Object[]> logRows = em.createNativeQuery(
                "select l.LOG_ID_C, l.LOG_CLASSENTITY_C, l.LOG_TYPE_C, l.LOG_CREATEDATE_D, u.USE_USERNAME_C, l.LOG_MESSAGE_C "
                        + "from T_AUDIT_LOG l left join T_USER u on u.USE_ID_C = l.LOG_IDUSER_C "
                        + "where (l.LOG_IDENTITY_C = :docId and l.LOG_CLASSENTITY_C = 'Document') "
                        + "   or (l.LOG_IDENTITY_C = :routeId and l.LOG_CLASSENTITY_C = 'Route') "
                        + "order by l.LOG_CREATEDATE_D desc")
                .setParameter("docId", doc.getId())
                .setParameter("routeId", route.getId())
                .getResultList();
        JsonArrayBuilder logsArr = Json.createArrayBuilder();
        for (Object[] r : logRows) {
            JsonObjectBuilder lb = Json.createObjectBuilder()
                    .add("id", String.valueOf(r[0]))
                    .add("class_entity", r[1] != null ? String.valueOf(r[1]) : "")
                    .add("type", r[2] != null ? String.valueOf(r[2]) : "")
                    .add("username", r[4] != null ? String.valueOf(r[4]) : "")
                    .add("message", r[5] != null ? String.valueOf(r[5]) : "");
            Long logCreateDate = QueryUtil.toEpochMillis(r[3]);
            if (logCreateDate != null) {
                lb.add("create_date", logCreateDate);
            }
            logsArr.add(lb);
        }

        JsonObjectBuilder resp = Json.createObjectBuilder()
                .add("route_id", route.getId())
                .add("document_id", doc.getId())
                .add("title", Strings.nullToEmpty(doc.getTitle()))
                .add("description", Strings.nullToEmpty(route.getDescription()))
                .add("create_date", route.getCreateDate() != null ? route.getCreateDate().getTime() : 0L)
                .add("cancel_reason", Strings.nullToEmpty(route.getCancelReason()))
                .add("form_fields", WorkflowFormUtil.parseArrayOrEmpty(route.getFormFields()))
                .add("form_data", WorkflowFormUtil.parseObjectOrEmpty(route.getFormData()))
                .add("steps", stepsArr)
                .add("files", filesArr)
                .add("audit_logs", logsArr);
        return Response.ok().entity(resp.build()).build();
    }

    @POST
    @Path("{routeId: [a-z0-9\\-]+}/maintain")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response applyMaintain(
            @PathParam("routeId") String routeId,
            String rawBody) {
        if (!authenticate() || !isDirectAdminMaintenanceEnabled()) {
            throw new ForbiddenClientException();
        }
        if (Strings.isNullOrEmpty(rawBody)) {
            throw new ClientException("ValidationError", "Payload is required");
        }
        JsonObject payload;
        try (JsonReader jr = Json.createReader(new StringReader(rawBody))) {
            payload = jr.readObject();
        } catch (Exception e) {
            throw new ClientException("ValidationError", "Invalid JSON payload");
        }

        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Route route = em.find(Route.class, routeId);
        if (route == null || route.getDeleteDate() != null) {
            throw new NotFoundException();
        }
        Document doc = em.find(Document.class, route.getDocumentId());
        if (doc == null || doc.getDeleteDate() != null) {
            throw new NotFoundException();
        }

        RouteStepDao routeStepDao = new RouteStepDao();
        List<RouteStepDto> existingStepDtos = routeStepDao.findByCriteria(new RouteStepCriteria().setRouteId(routeId), new SortCriteria(1, true));
        if ("PENDING".equals(computeRouteStatus(existingStepDtos))) {
            throw new ClientException("ValidationError", "Only finished workflows can be maintained");
        }

        boolean titleChanged = false;
        if (payload.containsKey("title") && !payload.isNull("title")) {
            String newTitle = ValidationUtil.validateLength(payload.getString("title").trim(), "title", 1, 100, false);
            if (!newTitle.equals(doc.getTitle())) {
                doc.setTitle(newTitle);
                titleChanged = true;
            }
        }
        if (payload.containsKey("description")) {
            String desc = payload.isNull("description") ? null : payload.getString("description");
            if (desc != null && desc.length() > 4000) {
                throw new ClientException("ValidationError", "Description exceeds 4000 characters");
            }
            route.setDescription(Strings.isNullOrEmpty(desc) ? null : desc);
        }
        if (payload.containsKey("create_date") && !payload.isNull("create_date")) {
            long ts = payload.getJsonNumber("create_date").longValue();
            if (ts > 0) {
                route.setCreateDate(new Date(ts));
            }
        }
        if (payload.containsKey("form_data")) {
            if (payload.isNull("form_data")) {
                route.setFormData(null);
            } else {
                String fdStr = payload.get("form_data").getValueType() == JsonValue.ValueType.STRING
                        ? payload.getString("form_data")
                        : payload.getJsonObject("form_data").toString();
                String normalized = WorkflowFormUtil.validateAndNormalizeFormData(route.getFormFields(), fdStr, false);
                route.setFormData(normalized);
            }
        }

        // Update steps (comment, validator, end_date, transition, step form_data)
        if (payload.containsKey("steps") && !payload.isNull("steps")
                && payload.get("steps").getValueType() == JsonValue.ValueType.ARRAY) {
            JsonArray stepsPayload = payload.getJsonArray("steps");
            for (int i = 0; i < stepsPayload.size(); i++) {
                JsonObject sp = stepsPayload.getJsonObject(i);
                String stepId = sp.getString("id", "").trim();
                if (stepId.isEmpty()) {
                    continue;
                }
                RouteStep step = em.find(RouteStep.class, stepId);
                if (step == null || !routeId.equals(step.getRouteId()) || step.getDeleteDate() != null) {
                    continue;
                }
                if (sp.containsKey("transition") && !sp.isNull("transition")) {
                    String tr = sp.getString("transition").trim().toUpperCase(java.util.Locale.ROOT);
                    if (!ALLOWED_FINISHED_TRANSITIONS.contains(tr)) {
                        throw new ClientException("ValidationError", "Unsupported step transition: " + tr);
                    }
                    step.setTransition(RouteStepTransition.valueOf(tr));
                }
                if (sp.containsKey("comment")) {
                    String cmt = sp.isNull("comment") ? null : sp.getString("comment");
                    if (cmt != null && cmt.length() > 500) {
                        throw new ClientException("ValidationError", "Step comment exceeds 500 characters");
                    }
                    step.setComment(Strings.isNullOrEmpty(cmt) ? null : cmt);
                }
                if (sp.containsKey("validator_username")) {
                    String vu = sp.isNull("validator_username") ? "" : sp.getString("validator_username").trim();
                    if (vu.isEmpty()) {
                        step.setValidatorUserId(null);
                    } else {
                        List<String> uids = em.createQuery("select u.id from User u where lower(u.username) = :u", String.class)
                                .setParameter("u", vu.toLowerCase(java.util.Locale.ROOT))
                                .setMaxResults(1)
                                .getResultList();
                        if (uids.isEmpty()) {
                            throw new ClientException("ValidationError", "Unknown validator username: " + vu);
                        }
                        String newValidatorId = uids.get(0);
                        step.setValidatorUserId(newValidatorId);
                        // Keep step target in sync when step target is not an active group
                        if (step.getTargetId() == null
                                || RoutingUtil.UNASSIGNED_TARGET_ID.equals(step.getTargetId())
                                || new GroupDao().getActiveById(step.getTargetId()) == null) {
                            step.setTargetId(newValidatorId);
                        }
                    }
                }
                if (sp.containsKey("reassign_logs")) {
                    if (sp.isNull("reassign_logs")
                            || sp.get("reassign_logs").getValueType() != JsonValue.ValueType.ARRAY) {
                        step.setReassignLog(null);
                    } else {
                        JsonArray rlArr = sp.getJsonArray("reassign_logs");
                        List<JsonObject> normalizedLogs = new ArrayList<>();
                        for (int ri = 0; ri < rlArr.size(); ri++) {
                            if (rlArr.get(ri).getValueType() != JsonValue.ValueType.OBJECT) {
                                continue;
                            }
                            JsonObject rl = rlArr.getJsonObject(ri);
                            long atTs = rl.containsKey("at") && !rl.isNull("at")
                                    ? rl.getJsonNumber("at").longValue()
                                    : System.currentTimeMillis();
                            String by = rl.getString("by", principal.getName()).trim();
                            String fromType = rl.getString("from_type", "USER").trim();
                            String fromName = rl.getString("from_name", "").trim();
                            String toType = rl.getString("to_type", "USER").trim();
                            String toName = rl.getString("to_name", "").trim();
                            String rReason = rl.getString("reason", "").trim();
                            if (fromName.isEmpty() && toName.isEmpty()) {
                                continue;
                            }
                            if (rReason.length() > 500) {
                                rReason = rReason.substring(0, 500);
                            }
                            normalizedLogs.add(Json.createObjectBuilder()
                                    .add("at", atTs)
                                    .add("by", by.isEmpty() ? principal.getName() : by)
                                    .add("from_type", fromType.isEmpty() ? "USER" : fromType)
                                    .add("from_name", fromName)
                                    .add("to_type", toType.isEmpty() ? "USER" : toType)
                                    .add("to_name", toName)
                                    .add("reason", rReason)
                                    .build());
                        }
                        step.setReassignLog(normalizedLogs.isEmpty() ? null : buildCappedJsonArray(normalizedLogs, 3950));
                    }
                }
                if (sp.containsKey("end_date") && !sp.isNull("end_date")) {
                    long endTs = sp.getJsonNumber("end_date").longValue();
                    if (endTs > 0) {
                        step.setEndDate(new Date(endTs));
                    }
                }
                if (sp.containsKey("form_data")) {
                    if (sp.isNull("form_data")) {
                        step.setFormData(null);
                    } else {
                        String sfd = sp.get("form_data").getValueType() == JsonValue.ValueType.STRING
                                ? sp.getString("form_data")
                                : sp.getJsonObject("form_data").toString();
                        String normalized = WorkflowFormUtil.validateAndNormalizeFormData(step.getFormFields(), sfd, false);
                        step.setFormData(normalized);
                    }
                }
                em.merge(step);
            }
        }

        // Auto-clear cancel_reason & cancel_user_id when no step is CANCELLED
        em.flush();
        List<RouteStepDto> updatedSteps = routeStepDao.findByCriteria(new RouteStepCriteria().setRouteId(routeId), new SortCriteria(1, true));
        boolean anyCancelled = false;
        for (RouteStepDto s : updatedSteps) {
            if ("CANCELLED".equalsIgnoreCase(s.getTransition())) {
                anyCancelled = true;
                break;
            }
        }
        if (!anyCancelled) {
            route.setCancelReason(null);
            route.setCancelUserId(null);
        } else if (payload.containsKey("cancel_reason")) {
            String cr = payload.isNull("cancel_reason") ? null : payload.getString("cancel_reason");
            route.setCancelReason(Strings.isNullOrEmpty(cr) ? null : ValidationUtil.validateLength(cr, "cancel_reason", 0, 500, true));
        }

        em.merge(doc);
        em.merge(route);

        // Sync or delete related T_AUDIT_LOG rows if provided
        boolean docCreateLogTouched = false;
        if (payload.containsKey("audit_logs") && !payload.isNull("audit_logs")
                && payload.get("audit_logs").getValueType() == JsonValue.ValueType.ARRAY) {
            JsonArray logsPayload = payload.getJsonArray("audit_logs");
            for (int i = 0; i < logsPayload.size(); i++) {
                JsonObject lp = logsPayload.getJsonObject(i);
                String logId = lp.getString("id", "").trim();
                if (logId.isEmpty()) {
                    continue;
                }
                @SuppressWarnings("unchecked")
                List<Object[]> check = em.createNativeQuery(
                        "select LOG_CLASSENTITY_C, LOG_TYPE_C from T_AUDIT_LOG where LOG_ID_C = :lid and (LOG_IDENTITY_C = :docId or LOG_IDENTITY_C = :routeId)")
                        .setParameter("lid", logId)
                        .setParameter("docId", doc.getId())
                        .setParameter("routeId", route.getId())
                        .getResultList();
                if (check.isEmpty()) {
                    continue;
                }
                String cls = String.valueOf(check.get(0)[0]);
                String tp = String.valueOf(check.get(0)[1]);
                if ("Document".equals(cls) && "CREATE".equals(tp)) {
                    docCreateLogTouched = true;
                }
                if (lp.getBoolean("delete", false)) {
                    em.createNativeQuery("delete from T_AUDIT_LOG where LOG_ID_C = :lid")
                            .setParameter("lid", logId)
                            .executeUpdate();
                    continue;
                }
                if (lp.containsKey("create_date") && !lp.isNull("create_date")) {
                    long lts = lp.getJsonNumber("create_date").longValue();
                    if (lts > 0) {
                        em.createNativeQuery("update T_AUDIT_LOG set LOG_CREATEDATE_D = :dt where LOG_ID_C = :lid")
                                .setParameter("dt", new Date(lts))
                                .setParameter("lid", logId)
                                .executeUpdate();
                    }
                }
                if (lp.containsKey("message")) {
                    String lm = lp.isNull("message") ? null : lp.getString("message");
                    if (lm != null && lm.length() > 500) {
                        lm = lm.substring(0, 500);
                    }
                    em.createNativeQuery("update T_AUDIT_LOG set LOG_MESSAGE_C = :msg where LOG_ID_C = :lid")
                            .setParameter("msg", lm)
                            .setParameter("lid", logId)
                            .executeUpdate();
                }
                if (lp.containsKey("username") && !lp.isNull("username")) {
                    String lu = lp.getString("username").trim();
                    if (!lu.isEmpty()) {
                        List<String> uids = em.createQuery("select u.id from User u where lower(u.username) = :u", String.class)
                                .setParameter("u", lu.toLowerCase(java.util.Locale.ROOT))
                                .setMaxResults(1)
                                .getResultList();
                        if (!uids.isEmpty()) {
                            em.createNativeQuery("update T_AUDIT_LOG set LOG_IDUSER_C = :uid where LOG_ID_C = :lid")
                                    .setParameter("uid", uids.get(0))
                                    .setParameter("lid", logId)
                                    .executeUpdate();
                        }
                    }
                }
            }
        }
        if (titleChanged && !docCreateLogTouched) {
            em.createNativeQuery(
                    "update T_AUDIT_LOG set LOG_MESSAGE_C = :msg where LOG_IDENTITY_C = :docId and LOG_CLASSENTITY_C = 'Document' and LOG_TYPE_C = 'CREATE'")
                    .setParameter("msg", doc.getTitle())
                    .setParameter("docId", doc.getId())
                    .executeUpdate();
        }
        if (titleChanged) {
            DocumentUpdatedAsyncEvent evt = new DocumentUpdatedAsyncEvent();
            evt.setUserId(principal.getId());
            evt.setDocumentId(doc.getId());
            ThreadLocalContext.get().addAsyncEvent(evt);
        }

        return Response.ok().entity(Json.createObjectBuilder().add("status", "ok").build()).build();
    }

    private static LocalDate parseIsoDate(String raw, String fieldName) {
        if (Strings.isNullOrEmpty(raw)) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (Exception e) {
            throw new ClientException("ValidationError", "Invalid date format for " + fieldName + " (expected yyyy-MM-dd)");
        }
    }

    private static String computeRouteStatus(List<RouteStepDto> steps) {
        if (steps == null || steps.isEmpty()) {
            return "COMPLETED";
        }
        for (RouteStepDto s : steps) {
            if (s.getEndDateTimestamp() == null) {
                return "PENDING";
            }
        }
        // Determine terminal state from the last non-CANCELLED step (preserves COMPLETED when an earlier step was returned & re-approved)
        String lastNonCancelled = null;
        boolean hasCancelled = false;
        for (RouteStepDto s : steps) {
            if ("CANCELLED".equalsIgnoreCase(s.getTransition())) {
                hasCancelled = true;
            } else {
                lastNonCancelled = s.getTransition();
            }
        }
        if ("REJECTED".equalsIgnoreCase(lastNonCancelled)) {
            return "REJECTED";
        }
        if (hasCancelled) {
            return "CANCELLED";
        }
        return "COMPLETED";
    }

    /**
     * Soft-delete an initiated workflow route instance (direct ADMIN only).
     * Preserves the underlying document and writes an AuditLogType.DELETE record.
     */
    @DELETE
    @Path("{routeId: [a-z0-9\\-]+}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response deleteById(@PathParam("routeId") String routeId) {
        if (!authenticate() || !hasBaseFunction(BaseFunction.ADMIN) || isApiKeyAuth()) {
            throw new ForbiddenClientException();
        }
        // Block deletion while impersonating another user
        String authTokenVal = null;
        if (request.getCookies() != null) {
            for (jakarta.servlet.http.Cookie c : request.getCookies()) {
                if (com.sismics.util.filter.TokenBasedSecurityFilter.COOKIE_NAME.equals(c.getName())
                        && !Strings.isNullOrEmpty(c.getValue())) {
                    authTokenVal = c.getValue();
                    break;
                }
            }
        }
        if (authTokenVal != null) {
            com.sismics.docs.core.model.jpa.AuthenticationToken tok =
                    new com.sismics.docs.core.dao.AuthenticationTokenDao().get(authTokenVal);
            if (tok != null && !Strings.isNullOrEmpty(tok.getImpersonatorUserId())) {
                throw new ForbiddenClientException();
            }
        }

        RouteDao routeDao = new RouteDao();
        Map<String, Object> header = routeDao.findRouteHeaderById(routeId);
        if (header == null) {
            throw new NotFoundException();
        }
        String documentId = String.valueOf(header.get("document_id"));

        // Clear any temporary routing ACLs held by currently active steps
        RouteStepDao routeStepDao = new RouteStepDao();
        List<RouteStepDto> currentSteps = routeStepDao.getCurrentSteps(documentId);
        if (!currentSteps.isEmpty()) {
            List<RouteStepDto> toClear = new ArrayList<>();
            for (RouteStepDto s : currentSteps) {
                if (routeId.equals(s.getRouteId())) {
                    toClear.add(s);
                }
            }
            if (!toClear.isEmpty()) {
                RoutingUtil.updateAclBatch(documentId, java.util.Collections.emptyList(), toClear, principal.getId());
            }
        }

        // Remove NOTIFY read receipts so no ghost unread counts remain
        new com.sismics.docs.core.dao.RouteStepReadDao().deleteByRouteId(routeId);

        // Soft-delete T_ROUTE and T_ROUTE_STEP and record DELETE audit log
        routeDao.deleteRoute(routeId, principal.getId());

        return Response.ok(Json.createObjectBuilder().add("status", "ok").build()).build();
    }

    /**
     * Cancel a route.
     *
     * @api {delete} /route Cancel a route
     * @apiName DeleteRoute
     * @apiGroup Route
     * @apiParam {String} documentId Document ID
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) NotFound Document or route not found
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @DELETE
    public Response delete(@QueryParam("documentId") String documentId,
                           @QueryParam("comment") String comment) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        // Get the current step
        RouteStepDao routeStepDao = new RouteStepDao();
        RouteStepDto routeStepDto = routeStepDao.getCurrentStep(documentId);
        if (routeStepDto == null) {
            throw new NotFoundException();
        }

        // Only the route initiator, ADMIN, or Workflow Manager group members may cancel
        RouteDao routeDao = new RouteDao();
        Map<String, Object> header = routeDao.findRouteHeaderById(routeStepDto.getRouteId());
        if (header == null) {
            throw new NotFoundException();
        }
        String creatorUserId = String.valueOf(header.get("creator_user_id"));
        boolean isCreator = principal.getId() != null && principal.getId().equals(creatorUserId);
        if (!canManageWorkflows() && !isCreator) {
            throw new ForbiddenClientException();
        }

        comment = comment == null ? "" : comment.trim();
        if (comment.isEmpty()) {
            throw new ClientException("ValidationError", "Cancellation reason is required");
        }
        comment = ValidationUtil.validateLength(comment, "comment", 1, 500, false);

        // Remove the temporary ACLs
        RoutingUtil.updateAcl(documentId, null, routeStepDto, principal.getId());

        // Freeze the active route as CANCELLED in immutable history (never soft-delete)
        routeDao.cancelRoute(routeStepDto.getRouteId(), routeStepDto.getId(), comment, principal.getId());

        com.sismics.docs.core.model.context.AppContext.getInstance()
                .getWebhookDeliveryService()
                .dispatchRouteEventAsync(routeStepDto.getRouteId(), com.sismics.docs.core.service.WebhookDeliveryService.EVENT_ROUTE_CANCELLED);

        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }
}

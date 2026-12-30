package com.sismics.docs.rest.resource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.MessageFormat;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import javax.mail.Message;
import javax.mail.MessagingException;
import javax.mail.Session;
import javax.mail.internet.MimeMessage;

import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.glassfish.jersey.media.multipart.FormDataBodyPart;
import org.glassfish.jersey.media.multipart.FormDataParam;

import com.google.common.collect.Lists;
import com.sismics.docs.core.constant.AclType;
import com.sismics.docs.core.constant.AuditLogType;
import com.sismics.docs.rest.constant.BaseFunction;
import com.sismics.docs.core.constant.ConfigType;
import com.sismics.docs.core.constant.Constants;
import com.sismics.docs.core.constant.PermType;
import com.sismics.docs.core.dao.AclDao;
import com.sismics.docs.core.dao.ContributorDao;
import com.sismics.docs.core.dao.DocumentDao;
import com.sismics.docs.core.dao.FileDao;
import com.sismics.docs.core.dao.RelationDao;
import com.sismics.docs.core.dao.RouteStepDao;
import com.sismics.docs.core.dao.ShareDao;
import com.sismics.docs.core.dao.TagDao;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.dao.criteria.DocumentCriteria;
import com.sismics.docs.core.dao.criteria.TagCriteria;
import com.sismics.docs.core.dao.dto.AclDto;
import com.sismics.docs.core.dao.dto.ContributorDto;
import com.sismics.docs.core.dao.dto.DocumentDto;
import com.sismics.docs.core.dao.dto.RelationDto;
import com.sismics.docs.core.dao.dto.RouteStepDto;
import com.sismics.docs.core.dao.dto.TagDto;
import com.sismics.docs.core.event.DocumentCreatedAsyncEvent;
import com.sismics.docs.core.event.DocumentDeletedAsyncEvent;
import com.sismics.docs.core.event.DocumentUpdatedAsyncEvent;
import com.sismics.docs.core.event.FileDeletedAsyncEvent;
import com.sismics.docs.core.model.context.AppContext;
import com.sismics.docs.core.model.jpa.Document;
import com.sismics.docs.core.model.jpa.File;
import com.sismics.docs.core.model.jpa.Share;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.util.AuditLogUtil;
import com.sismics.docs.core.util.ConfigUtil;
import com.sismics.docs.core.util.DocumentUtil;
import com.sismics.docs.core.util.FileUtil;
import com.sismics.docs.core.util.MetadataUtil;
import com.sismics.docs.core.util.PdfUtil;
import com.sismics.docs.core.util.jpa.PaginatedList;
import com.sismics.docs.core.util.jpa.PaginatedLists;
import com.sismics.docs.core.util.jpa.SortCriteria;
import com.sismics.docs.rest.util.DocumentSearchCriteriaUtil;
import com.sismics.rest.exception.ClientException;
import com.sismics.rest.exception.ForbiddenClientException;
import com.sismics.rest.exception.ServerException;
import com.sismics.rest.util.AclUtil;
import com.sismics.rest.util.RestUtil;
import com.sismics.rest.util.ValidationUtil;
import com.sismics.util.EmailUtil;
import com.sismics.util.JsonUtil;
import com.sismics.util.context.ThreadLocalContext;
import com.sismics.util.mime.MimeType;

import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;

/**
 * Document REST resources.
 *
 * @author bgamard
 */
@Path("/document")
public class DocumentResource extends BaseResource {

    /**
     * Returns a document.
     *
     * @api {get} /document/:id Get a document
     * @apiName GetDocument
     * @apiGroup Document
     * @apiParam {String} id Document ID
     * @apiParam {String} [share] Share ID
     * @apiParam {Boolean} [files] If true includes files information
     * @apiSuccess {String} id ID
     * @apiSuccess {String} title Title
     * @apiSuccess {String} description Description
     * @apiSuccess {Number} create_date Create date (timestamp)
     * @apiSuccess {Number} update_date Update date (timestamp)
     * @apiSuccess {String} language Language
     * @apiSuccess {Boolean} shared True if the document is shared
     * @apiSuccess {Number} file_count Number of files in this document
     * @apiSuccess {Object[]} tags List of tags
     * @apiSuccess {String} tags.id ID
     * @apiSuccess {String} tags.name Name
     * @apiSuccess {String} tags.color Color
     * @apiSuccess {String} subject Subject
     * @apiSuccess {String} identifier Identifier
     * @apiSuccess {String} publisher Publisher
     * @apiSuccess {String} format Format
     * @apiSuccess {String} source Source
     * @apiSuccess {String} type Type
     * @apiSuccess {String} coverage Coverage
     * @apiSuccess {String} rights Rights
     * @apiSuccess {String} creator Username of the creator
     * @apiSuccess {String} file_id Main file ID
     * @apiSuccess {Boolean} writable True if the document is writable by the current user
     * @apiSuccess {Object[]} acls List of ACL
     * @apiSuccess {String} acls.id ID
     * @apiSuccess {String="READ","WRITE"} acls.perm Permission
     * @apiSuccess {String} acls.name Target name
     * @apiSuccess {String="USER","GROUP","SHARE"} acls.type Target type
     * @apiSuccess {Object[]} inherited_acls List of ACL not directly applied to this document
     * @apiSuccess {String="READ","WRITE"} inherited_acls.perm Permission
     * @apiSuccess {String} inherited_acls.source_id Source ID
     * @apiSuccess {String} inherited_acls.source_name Source name
     * @apiSuccess {String} inherited_acls.source_color The color of the Source
     * @apiSuccess {String} inherited_acls.id ID
     * @apiSuccess {String} inherited_acls.name Target name
     * @apiSuccess {String="USER","GROUP","SHARE"} inherited_acls.type Target type
     * @apiSuccess {Object[]} contributors List of users having contributed to this document
     * @apiSuccess {String} contributors.username Username
     * @apiSuccess {String} contributors.email E-mail
     * @apiSuccess {Object[]} relations List of document related to this one
     * @apiSuccess {String} relations.id ID
     * @apiSuccess {String} relations.title Title
     * @apiSuccess {String} relations.source True if this document is the source of the relation
     * @apiSuccess {Object} route_step The current active route step
     * @apiSuccess {String} route_step.name Route step name
     * @apiSuccess {String="APPROVE", "VALIDATE"} route_step.type Route step type
     * @apiSuccess {Boolean} route_step.transitionable True if the route step is actionable by the current user
     * @apiSuccess {Object[]} files List of files
     * @apiSuccess {String} files.id ID
     * @apiSuccess {String} files.name File name
     * @apiSuccess {String} files.version Zero-based version number
     * @apiSuccess {String} files.mimetype MIME type
     * @apiSuccess {String} files.create_date Create date (timestamp)
     * @apiSuccess {Object[]} metadata List of metadata
     * @apiSuccess {String} metadata.id ID
     * @apiSuccess {String} metadata.name Name
     * @apiSuccess {String="STRING","INTEGER","FLOAT","DATE","BOOLEAN"} metadata.type Type
     * @apiSuccess {Object} metadata.value Value
     * @apiError (client) NotFound Document not found
     * @apiPermission none
     * @apiVersion 1.5.0
     *
     * @param documentId Document ID
     * @param shareId Share ID
     * @return Response
     */
    @GET
    @Path("{id: [a-z0-9\\-]+}")
    public Response get(
            @PathParam("id") String documentId,
            @QueryParam("share") String shareId,
            @QueryParam("files") Boolean files) {
        authenticate();

        // Validate share link expiration & mode when accessed via share link
        Share activeShare = com.sismics.docs.rest.util.ShareAccessUtil.resolveActiveShareForDocument(shareId, documentId);

        DocumentDao documentDao = new DocumentDao();
        List<String> viewerTargetIds = getTargetIdList(shareId);
        DocumentDto documentDto = documentDao.getDocument(documentId, PermType.READ, viewerTargetIds);
        boolean hasOwnReadAcl = documentDto != null;
        Map<String, com.sismics.docs.core.service.WorkflowDelegationService.DelegatedStepMatch> delegatedStepsMap =
                (shareId == null && !principal.isAnonymous())
                        ? new com.sismics.docs.core.service.WorkflowDelegationService().resolveDelegatedStepsForDocument(
                                principal.getId(), getTargetIdList(null), isCurrentRequestDelegating(), documentId, new Date())
                        : Collections.emptyMap();
        if (documentDto == null && shareId == null) {
            if (canManageWorkflows() && new RouteStepDao().getCurrentStep(documentId) != null) {
                documentDto = documentDao.getDocumentByIdWithoutAcl(documentId);
            } else if (!delegatedStepsMap.isEmpty()) {
                documentDto = documentDao.getDocumentByIdWithoutAcl(documentId);
            }
        }
        if (documentDto == null) {
            throw new NotFoundException();
        }
        boolean delegatedAccessOnly = !hasOwnReadAcl && shareId == null && !canManageWorkflows() && !delegatedStepsMap.isEmpty();

        boolean shareUploadOnly = activeShare != null && activeShare.isUploadOnly();
        boolean shareAllowUpload = activeShare != null && activeShare.isAllowUpload();
        boolean shareRequireUploaderName = activeShare != null && activeShare.isRequireUploaderName();
        boolean shareAllowExport = activeShare == null
                ? (shareId == null)
                : (!shareUploadOnly && activeShare.isAllowExport());
        int currentFileCount = (activeShare != null && shareAllowUpload)
                ? new FileDao().countActiveLatestByDocumentId(documentId)
                : documentDto.getFileCount();
        Integer shareMaxUploadCount = activeShare != null ? activeShare.getMaxUploadCount() : null;
        boolean shareUploadLimitReached = shareAllowUpload && shareMaxUploadCount != null && currentFileCount >= shareMaxUploadCount;

        // Upload-only dropbox mode: return ONLY title, description (instructions), and upload settings;
        // strictly omit tags, ACLs, existing file counts, contributors, relations, workflow, and metadata.
        if (shareUploadOnly) {
            JsonObjectBuilder dropboxDoc = Json.createObjectBuilder()
                    .add("id", documentDto.getId())
                    .add("title", documentDto.getTitle())
                    .add("description", JsonUtil.nullable(documentDto.getDescription()))
                    .add("create_date", documentDto.getCreateTimestamp())
                    .add("update_date", documentDto.getUpdateTimestamp())
                    .add("language", documentDto.getLanguage())
                    .add("shared", true)
                    .add("file_count", 0)
                    .add("allow_download", false)
                    .add("can_download", false)
                    .add("share_allow_export", false)
                    .add("share_allow_upload", true)
                    .add("share_upload_only", true)
                    .add("share_require_uploader_name", shareRequireUploaderName)
                    .add("share_upload_limit_reached", shareUploadLimitReached)
                    .add("writable", false)
                    .add("tags", Json.createArrayBuilder())
                    .add("acls", Json.createArrayBuilder())
                    .add("contributors", Json.createArrayBuilder())
                    .add("relations", Json.createArrayBuilder())
                    .add("metadata", Json.createArrayBuilder());
            if (activeShare.getExpireDate() != null) {
                dropboxDoc.add("share_expire_date", activeShare.getExpireDate().getTime());
            } else {
                dropboxDoc.addNull("share_expire_date");
            }
            return Response.ok().entity(dropboxDoc.build()).build();
        }

        boolean isShareRequest = activeShare != null;
        com.sismics.docs.core.util.DownloadPolicyService.Decision downloadDecision =
                com.sismics.docs.core.util.DownloadPolicyService.evaluate(
                        documentId,
                        documentDto.getUserId(),
                        documentDto.isAllowDownload(),
                        null,
                        principal != null ? principal.getId() : null,
                        !isShareRequest && canManageTags(),
                        isShareRequest,
                        shareAllowExport);
        boolean canDownload = downloadDecision.isAllowed();

        JsonObjectBuilder document = createDocumentObjectBuilder(documentDto)
                .add("creator_id", JsonUtil.nullable(documentDto.getUserId()))
                .add("coverage", JsonUtil.nullable(documentDto.getCoverage()))
                .add("file_count", documentDto.getFileCount())
                .add("format", JsonUtil.nullable(documentDto.getFormat()))
                .add("identifier", JsonUtil.nullable(documentDto.getIdentifier()))
                .add("publisher", JsonUtil.nullable(documentDto.getPublisher()))
                .add("rights", JsonUtil.nullable(documentDto.getRights()))
                .add("source", JsonUtil.nullable(documentDto.getSource()))
                .add("subject", JsonUtil.nullable(documentDto.getSubject()))
                .add("type", JsonUtil.nullable(documentDto.getType()))
                .add("allow_download", documentDto.isAllowDownload())
                .add("share_allow_export", shareAllowExport)
                .add("share_allow_upload", shareAllowUpload)
                .add("share_upload_only", false)
                .add("share_require_uploader_name", shareRequireUploaderName)
                .add("share_upload_limit_reached", shareUploadLimitReached)
                .add("can_download", canDownload)
                .add("download_blocked_by_tag", downloadDecision.isBlockedByTag())
                .add("download_exempt", downloadDecision.isExempt())
                .add("workflow_delegated_only", delegatedAccessOnly);
        if (activeShare != null) {
            if (activeShare.getExpireDate() != null) {
                document.add("share_expire_date", activeShare.getExpireDate().getTime());
            } else {
                document.addNull("share_expire_date");
            }
            if (shareAllowUpload) {
                document.add("share_current_file_count", currentFileCount);
                if (shareMaxUploadCount != null) {
                    document.add("share_max_upload_count", shareMaxUploadCount);
                } else {
                    document.addNull("share_max_upload_count");
                }
            }
        }

        List<TagDto> tagDtoList = null;
        if (principal.isAnonymous() || delegatedAccessOnly) {
            // No tags in anonymous mode (sharing) or minimal workflow-delegated review mode
            document.add("tags", Json.createArrayBuilder());
        } else {
            // Add tags visible by the current user on this document
            TagDao tagDao = new TagDao();
            tagDtoList = tagDao.findByCriteria(
                    new TagCriteria()
                            .setTargetIdList(getTargetIdList(null)) // No tags for shares
                            .setDocumentId(documentId),
                    new SortCriteria(1, true));
            document.add("tags", createTagsArrayBuilder(tagDtoList));
        }

        // Security Layer #2: minimal review projection strips ACLs, inherited ACLs, contributors & relations
        if (delegatedAccessOnly) {
            document.add("writable", false);
            document.add("acls", Json.createArrayBuilder());
            document.add("inherited_acls", Json.createArrayBuilder());
            document.add("contributors", Json.createArrayBuilder());
            document.add("relations", Json.createArrayBuilder());
        } else {
            // Add ACL
            AclUtil.addAcls(document, documentId, getTargetIdList(shareId));

            // Add computed ACL
            if (tagDtoList != null) {
                JsonArrayBuilder aclList = Json.createArrayBuilder();
                for (TagDto tagDto : tagDtoList) {
                    AclDao aclDao = new AclDao();
                    List<AclDto> aclDtoList = aclDao.getBySourceId(tagDto.getId(), AclType.USER);
                    for (AclDto aclDto : aclDtoList) {
                        aclList.add(Json.createObjectBuilder()
                                .add("perm", aclDto.getPerm().name())
                                .add("source_id", tagDto.getId())
                                .add("source_name", tagDto.getName())
                                .add("source_color", tagDto.getColor())
                                .add("id", aclDto.getTargetId())
                                .add("name", JsonUtil.nullable(aclDto.getTargetName()))
                                .add("type", aclDto.getTargetType()));
                    }
                }
                document.add("inherited_acls", aclList);
            }

            // Add contributors
            ContributorDao contributorDao = new ContributorDao();
            List<ContributorDto> contributorDtoList = contributorDao.getByDocumentId(documentId);
            JsonArrayBuilder contributorList = Json.createArrayBuilder();
            for (ContributorDto contributorDto : contributorDtoList) {
                contributorList.add(Json.createObjectBuilder()
                        .add("username", contributorDto.getUsername())
                        .add("name", JsonUtil.nullable(contributorDto.getName()))
                        .add("email", contributorDto.getEmail()));
            }
            document.add("contributors", contributorList);

            // Add relations
            RelationDao relationDao = new RelationDao();
            List<RelationDto> relationDtoList = relationDao.getByDocumentId(documentId);
            JsonArrayBuilder relationList = Json.createArrayBuilder();
            for (RelationDto relationDto : relationDtoList) {
                relationList.add(Json.createObjectBuilder()
                        .add("id", relationDto.getId())
                        .add("title", relationDto.getTitle())
                        .add("source", relationDto.isSource()));
            }
            document.add("relations", relationList);
        }

        // Add current route step(s) (supports both single and parallel active batches)
        List<RouteStepDto> activeSteps = new RouteStepDao().getCurrentSteps(documentId);
        if (!activeSteps.isEmpty() && !principal.isAnonymous()) {
            List<String> targetIdList = getTargetIdList(null);
            boolean isWfMgr = canManageWorkflows();
            RouteStepDto primaryStep = activeSteps.get(0);
            String activeRouteId = primaryStep.getRouteId();
            com.sismics.docs.core.model.jpa.Route activeRouteEntity = activeRouteId != null
                    ? com.sismics.util.context.ThreadLocalContext.get().getEntityManager()
                            .find(com.sismics.docs.core.model.jpa.Route.class, activeRouteId)
                    : null;
            List<RouteStepDto> allActiveRouteSteps = activeRouteId != null
                    ? new RouteStepDao().findByCriteria(
                            new com.sismics.docs.core.dao.criteria.RouteStepCriteria().setRouteId(activeRouteId),
                            new SortCriteria(6, true))
                    : Collections.emptyList();
            Map<String, String> stepTokenMap = com.sismics.docs.core.util.WorkflowFormUtil.buildLogicalStepTokenMap(allActiveRouteSteps);
            JsonArray routeAllFields = activeRouteEntity != null
                    ? com.sismics.docs.core.util.WorkflowFormUtil.parseArrayOrEmpty(activeRouteEntity.getFormFields())
                    : Json.createArrayBuilder().build();
            JsonObject routeAllData = activeRouteEntity != null
                    ? com.sismics.docs.core.util.WorkflowFormUtil.parseObjectOrEmpty(activeRouteEntity.getFormData())
                    : Json.createObjectBuilder().build();

            JsonArrayBuilder activeStepsArr = Json.createArrayBuilder();
            for (RouteStepDto s : activeSteps) {
                boolean isDirect = !com.sismics.docs.core.util.RoutingUtil.UNASSIGNED_TARGET_ID.equals(s.getTargetId())
                        && targetIdList.contains(s.getTargetId());
                com.sismics.docs.core.service.WorkflowDelegationService.DelegatedStepMatch delMatch =
                        !isDirect ? delegatedStepsMap.get(s.getId()) : null;
                boolean isDelegated = delMatch != null;
                boolean isProxy = !isDirect && !isDelegated && isWfMgr;
                boolean primaryIsDirect = !com.sismics.docs.core.util.RoutingUtil.UNASSIGNED_TARGET_ID.equals(primaryStep.getTargetId())
                        && targetIdList.contains(primaryStep.getTargetId());
                boolean primaryIsDelegated = !primaryIsDirect && delegatedStepsMap.containsKey(primaryStep.getId());
                if (isDirect && !primaryIsDirect) {
                    primaryStep = s;
                } else if (isDelegated && !primaryIsDirect && !primaryIsDelegated) {
                    primaryStep = s;
                }
                String sToken = stepTokenMap.get(s.getId());
                JsonArray sEditableRouteFields = sToken != null
                        ? com.sismics.docs.core.util.WorkflowFormUtil.filterEditableFields(routeAllFields, sToken)
                        : Json.createArrayBuilder().build();
                JsonObjectBuilder sb = s.toJson();
                sb.add("transitionable", isDirect || isDelegated || isProxy);
                sb.add("is_proxy", isProxy);
                sb.add("is_delegated", isDelegated);
                if (isDelegated) {
                    appendDelegationMatchJson(sb, delMatch);
                }
                sb.add("editable_route_fields", sEditableRouteFields);
                if (!sEditableRouteFields.isEmpty()) {
                    sb.add("route_form_data", com.sismics.docs.core.util.WorkflowFormUtil.filterVisibleData(
                            sEditableRouteFields, routeAllData, Collections.singleton(sToken), false));
                }
                activeStepsArr.add(sb);
            }
            boolean primaryDirect = !com.sismics.docs.core.util.RoutingUtil.UNASSIGNED_TARGET_ID.equals(primaryStep.getTargetId())
                    && targetIdList.contains(primaryStep.getTargetId());
            com.sismics.docs.core.service.WorkflowDelegationService.DelegatedStepMatch primaryDelMatch =
                    !primaryDirect ? delegatedStepsMap.get(primaryStep.getId()) : null;
            boolean primaryDelegated = primaryDelMatch != null;
            boolean primaryProxy = !primaryDirect && !primaryDelegated && isWfMgr;
            String pToken = stepTokenMap.get(primaryStep.getId());
            JsonArray pEditableRouteFields = pToken != null
                    ? com.sismics.docs.core.util.WorkflowFormUtil.filterEditableFields(routeAllFields, pToken)
                    : Json.createArrayBuilder().build();
            JsonObjectBuilder step = primaryStep.toJson();
            step.add("transitionable", primaryDirect || primaryDelegated || primaryProxy);
            step.add("is_proxy", primaryProxy);
            step.add("is_delegated", primaryDelegated);
            if (primaryDelegated) {
                appendDelegationMatchJson(step, primaryDelMatch);
            }
            step.add("editable_route_fields", pEditableRouteFields);
            if (!pEditableRouteFields.isEmpty()) {
                step.add("route_form_data", com.sismics.docs.core.util.WorkflowFormUtil.filterVisibleData(
                        pEditableRouteFields, routeAllData, Collections.singleton(pToken), false));
            }
            document.add("route_step", step);
            document.add("route_steps", activeStepsArr);
        }

        // Add custom metadata
        MetadataUtil.addMetadata(document, documentId);

        // Add files
        if (Boolean.TRUE == files) {
            FileDao fileDao = new FileDao();
            List<File> fileList = fileDao.getByDocumentsIds(Collections.singleton(documentId));

            JsonArrayBuilder filesArrayBuilder = Json.createArrayBuilder();
            for (File fileDb : fileList) {
                filesArrayBuilder.add(RestUtil.fileToJsonObjectBuilder(fileDb));
            }

            document.add("files", filesArrayBuilder);
        }

        // Add can_change_allow_download permission flag
        // Personal space tags and workflow-delegated-only access must NOT escalate download-control privileges
        boolean canChangeAllowDownload = !delegatedAccessOnly && (hasBaseFunction(BaseFunction.ADMIN) ||
                (principal.getId() != null && principal.getId().equals(documentDto.getUserId())));
        if (!delegatedAccessOnly && !canChangeAllowDownload && tagDtoList != null && !principal.isAnonymous()) {
            AclDao aclDao = new AclDao();
            TagDao personalCheckTagDao = new TagDao();
            List<String> targetIdList = getTargetIdList(null);
            for (TagDto tagDto : tagDtoList) {
                if (tagDto.isPersonalRoot() || personalCheckTagDao.isPersonalTag(tagDto.getId())) {
                    continue;
                }
                if (aclDao.checkPermission(tagDto.getId(), PermType.WRITE, targetIdList)) {
                    canChangeAllowDownload = true;
                    break;
                }
            }
        }
        document.add("can_change_allow_download", canChangeAllowDownload);
        // Expose only viewer-visible blocking tag names to prevent CWE-200 disclosure of inaccessible/hidden ancestor names
        JsonArrayBuilder blockingTagNames = Json.createArrayBuilder();
        if (downloadDecision.isBlockedByTag() && tagDtoList != null) {
            Set<String> seenNames = new java.util.LinkedHashSet<>();
            for (TagDto visibleTag : tagDtoList) {
                if (visibleTag.isEffectiveBlockDownload()
                        && !visibleTag.isEffectiveHidden()
                        && visibleTag.getName() != null
                        && seenNames.add(visibleTag.getName())) {
                    blockingTagNames.add(visibleTag.getName());
                }
            }
        }
        document.add("download_blocking_tag_names", blockingTagNames);

        return Response.ok().entity(document.build()).build();
    }

    /**
     * Export a document to PDF.
     *
     * @api {get} /document/:id/pdf Export a document to PDF
     * @apiName GetDocumentPdf
     * @apiGroup Document
     * @apiParam {String} id Document ID
     * @apiParam {String} share Share ID
     * @apiParam {Boolean} metadata If true, export metadata
     * @apiParam {Boolean} fitimagetopage If true, fit the images to pages
     * @apiParam {Number} margin Margin around the pages, in millimeter
     * @apiSuccess {String} pdf The whole response is the PDF file
     * @apiError (client) NotFound Document not found
     * @apiError (client) ValidationError Validation error
     * @apiPermission none
     * @apiVersion 1.5.0
     *
     * @param documentId Document ID
     * @param shareId Share ID
     * @param metadata Export metadata
     * @param fitImageToPage Fit images to page
     * @param marginStr Margins
     * @return Response
     */
    @GET
    @Path("{id: [a-z0-9\\-]+}/pdf")
    public Response getPdf(
            @PathParam("id") String documentId,
            @QueryParam("share") String shareId,
            final @QueryParam("metadata") Boolean metadata,
            final @QueryParam("fitimagetopage") Boolean fitImageToPage,
            @QueryParam("margin") String marginStr) {
        authenticate();

        // Validate share expiration and export permission BEFORE query validation if accessed via share link
        Share activeShare = com.sismics.docs.rest.util.ShareAccessUtil.resolveActiveShareForDocument(shareId, documentId);
        if (shareId != null && !shareId.isEmpty()) {
            if (activeShare == null) {
                throw new ForbiddenClientException();
            }
            com.sismics.docs.rest.util.ShareAccessUtil.assertExportAllowed(activeShare);
        }

        // Validate input
        final int margin = ValidationUtil.validateInteger(marginStr, "margin");

        // Get document and check read permission
        DocumentDao documentDao = new DocumentDao();
        final DocumentDto documentDto = documentDao.getDocument(documentId, PermType.READ, getTargetIdList(shareId));
        if (documentDto == null) {
            throw new NotFoundException();
        }

        // Check download permission (unified DownloadPolicyService + share export check)
        boolean isShareExport = activeShare != null;
        boolean shareAllowsExport = !isShareExport || (activeShare.isAllowExport() && !activeShare.isUploadOnly());
        com.sismics.docs.core.util.DownloadPolicyService.Decision exportDecision =
                com.sismics.docs.core.util.DownloadPolicyService.evaluate(
                        documentId,
                        documentDto.getUserId(),
                        documentDto.isAllowDownload(),
                        null,
                        principal != null ? principal.getId() : null,
                        !isShareExport && canManageTags(),
                        isShareExport,
                        shareAllowsExport);
        if (!exportDecision.isAllowed()) {
            throw new ForbiddenClientException();
        }

        // Get files
        FileDao fileDao = new FileDao();
        UserDao userDao = new UserDao();
        final List<File> fileList = fileDao.getByDocumentId(null, documentId);
        final java.util.Map<String, User> fileOwners = new java.util.HashMap<>();
        for (File file : fileList) {
            // A file is always encrypted by the creator of it
            // Store its private key to decrypt it
            User user = fileOwners.computeIfAbsent(file.getUserId(), userDao::getById);
            if (user != null) {
                file.setPrivateKey(user.getPrivateKey());
                AuditLogUtil.create(file, AuditLogType.DOWNLOAD, user.getId());
            }
        }

        // Capture OnlyOffice config & caller auth BEFORE StreamingOutput executes outside Hibernate session
        final ConfigUtil.OnlyOfficeConfig ooCfg = ConfigUtil.getOnlyOfficeConfig();
        final String ooCallbackBase = resolveOnlyOfficeCallbackBaseUrl(ooCfg);
        final boolean allowOnlyOfficeConvert = principal != null
                && !principal.isAnonymous()
                && !principal.isGuest()
                && !"guest".equalsIgnoreCase(principal.getName())
                && StringUtils.isEmpty(shareId);

        // Convert to PDF
        StreamingOutput stream = outputStream -> {
            try {
                PdfUtil.convertToPdf(documentDto, fileList, fitImageToPage, metadata, margin, outputStream,
                        fileOwners, ooCfg, ooCallbackBase, allowOnlyOfficeConvert);
            } catch (Exception e) {
                throw new IOException(e);
            }
        };


        return Response.ok(stream)
                .header("Content-Type", MimeType.APPLICATION_PDF)
                .header(HttpHeaders.CACHE_CONTROL, "no-store, no-cache")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename*=utf-8''" + filenameEncode( documentDto.getTitle() + ".pdf" ))
                .header(HttpHeaders.EXPIRES, "0")
                .build();
    }

    private String filenameEncode(String name) {
        try {
            return java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException e) {
            e.printStackTrace();
            return name;
        }
    }

    /**
     * Returns all documents, if a parameter is considered invalid, the search result will be empty.
     *
     * @api {get} /document/list Get documents
     * @apiName GetDocumentList
     * @apiGroup Document
     *
     * @apiParam {String} [limit] Total number of documents to return (default is <code>10</code>)
     * @apiParam {String} [offset] Start at this index (default is <code>0</code>)
     * @apiParam {Number} [sort_column] Column index to sort on
     * @apiParam {Boolean} [asc] If <code>true</code> sorts in ascending order
     * @apiParam {String} [search] Search query (see "Document search syntax" on the top of the page for explanations) when the input is entered by a human.
     * @apiParam {Boolean} [files] If <code>true</code> includes files information
     *
     * @apiParam {String} [search[after]] The document must have been created after or at the value moment, accepted format is <code>yyyy-MM-dd</code>
     * @apiParam {String} [search[before]] The document must have been created before or at the value moment, accepted format is <code>yyyy-MM-dd</code>
     * @apiParam {String} [search[by]] The document must have been created by the specified creator's username with an exact match, the user must not be deleted
     * @apiParam {String} [search[full]] Used as a search criteria for all fields including the document's files content, several comma-separated values can be specified and the document must match any of them
     * @apiParam {String} [search[lang]] The document must be of the specified language (example: <code>en</code>)
     * @apiParam {String} [search[mime]] The document must be of the specified mime type (example: <code>image/png</code>)
     * @apiParam {String} [search[simple]] Used as a search criteria for all fields except the document's files content, several comma-separated values can be specified and the document must match any of them
     * @apiParam {Boolean} [search[shared]] If <code>true</code> the document must be shared, else it is ignored
     * @apiParam {String} [search[tag]] The document must contain a tag or a child of a tag that starts with the value, case is ignored, several comma-separated values can be specified and the document must match all tag filters
     * @apiParam {String} [search[nottag]] The document must not contain a tag or a child of a tag that starts with the value, case is ignored, several comma-separated values can be specified and the document must match all tag filters
     * @apiParam {String} [search[title]] The document's title must be the value, several comma-separated values can be specified and the document must match any of the titles
     * @apiParam {String} [search[uafter]] The document must have been updated after or at the value moment, accepted format is <code>yyyy-MM-dd</code>
     * @apiParam {String} [search[ubefore]] The document must have been updated before or at the value moment, accepted format is <code>yyyy-MM-dd</code>
     * @apiParam {String} [search[workflow]] If the value is <code>me</code> the document must have an active route, for other values the criteria is ignored
     *
     * @apiSuccess {Number} total Total number of documents
     * @apiSuccess {Object[]} documents List of documents
     * @apiSuccess {String} documents.id ID
     * @apiSuccess {String} documents.highlight Search highlight (for fulltext search)
     * @apiSuccess {String} documents.file_id Main file ID
     * @apiSuccess {String} documents.title Title
     * @apiSuccess {String} documents.description Description
     * @apiSuccess {Number} documents.create_date Create date (timestamp)
     * @apiSuccess {Number} documents.update_date Update date (timestamp)
     * @apiSuccess {String} documents.language Language
     * @apiSuccess {Boolean} documents.shared True if the document is shared
     * @apiSuccess {Boolean} documents.active_route True if a route is active on this document
     * @apiSuccess {Boolean} documents.current_step_name Name of the current route step
     * @apiSuccess {Number} documents.file_count Number of files in this document
     * @apiSuccess {Object[]} documents.tags List of tags
     * @apiSuccess {String} documents.tags.id ID
     * @apiSuccess {String} documents.tags.name Name
     * @apiSuccess {String} documents.tags.color Color
     * @apiSuccess {Object[]} documents.files List of files
     * @apiSuccess {String} documents.files.id ID
     * @apiSuccess {String} documents.files.name File name
     * @apiSuccess {String} documents.files.version Zero-based version number
     * @apiSuccess {String} documents.files.mimetype MIME type
     * @apiSuccess {String} documents.files.create_date Create date (timestamp)
     * @apiSuccess {String[]} suggestions List of search suggestions
     *
     * @apiError (client) ForbiddenError Access denied
     * @apiError (server) SearchError Error searching in documents
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @param limit Page limit
     * @param offset Page offset
     * @param sortColumn Sort column
     * @param asc Sorting
     * @param search Search query
     * @param files Files list
     * @return Response
     */
    @GET
    @Path("list")
    public Response list(
            @QueryParam("limit") Integer limit,
            @QueryParam("offset") Integer offset,
            @QueryParam("sort_column") Integer sortColumn,
            @QueryParam("asc") Boolean asc,
            @QueryParam("search") String search,
            @QueryParam("files") Boolean files,

            @QueryParam("search[after]") String searchCreatedAfter,
            @QueryParam("search[before]") String searchCreatedBefore,
            @QueryParam("search[by]") String searchBy,
            @QueryParam("search[full]") String searchFull,
            @QueryParam("search[lang]") String searchLang,
            @QueryParam("search[mime]") String searchMime,
            @QueryParam("search[shared]") Boolean searchShared,
            @QueryParam("search[simple]") String searchSimple,
            @QueryParam("search[tag]") String searchTag,
            @QueryParam("search[nottag]") String searchTagNot,
            @QueryParam("search[title]") String searchTitle,
            @QueryParam("search[uafter]") String searchUpdatedAfter,
            @QueryParam("search[ubefore]") String searchUpdatedBefore,
            @QueryParam("search[searchworkflow]") String searchWorkflow,
            @QueryParam("tag_id") String tagId,
            @QueryParam("tz_offset") Integer tzOffset
    ) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        JsonObjectBuilder response = Json.createObjectBuilder();
        JsonArrayBuilder documents = Json.createArrayBuilder();

        TagDao tagDao = new TagDao();
        PaginatedList<DocumentDto> paginatedList = PaginatedLists.create(limit, offset);
        List<String> suggestionList = Lists.newArrayList();
        SortCriteria sortCriteria = new SortCriteria(sortColumn, asc);

        List<TagDto> allTagDtoList = tagDao.findByCriteria(new TagCriteria().setTargetIdList(getTargetIdList(null)), null);

        org.joda.time.DateTimeZone searchTimeZone = org.joda.time.DateTimeZone.getDefault();
        if (tzOffset != null && Math.abs(tzOffset) <= 1440) {
            searchTimeZone = org.joda.time.DateTimeZone.forOffsetMillis(-tzOffset * 60_000);
        }

        DocumentCriteria documentCriteria = DocumentSearchCriteriaUtil.parseSearchQuery(search, allTagDtoList, searchTimeZone);
        DocumentSearchCriteriaUtil.addHttpSearchParams(
                documentCriteria,
                searchBy,
                searchCreatedAfter,
                searchCreatedBefore,
                searchFull,
                searchLang,
                searchMime,
                searchShared,
                searchSimple,
                searchTag,
                searchTagNot,
                searchTitle,
                searchUpdatedAfter,
                searchUpdatedBefore,
                searchWorkflow,
                allTagDtoList,
                searchTimeZone);

        if (!com.google.common.base.Strings.isNullOrEmpty(tagId)) {
            documentCriteria.setTagId(tagId);
            if (sortColumn == null) {
                sortCriteria = new SortCriteria(9, true);
            }
        }
        documentCriteria.setTargetIdList(getTargetIdList(null));
        try {
            AppContext.getInstance().getIndexingHandler().findByCriteria(paginatedList, suggestionList, documentCriteria, sortCriteria);
        } catch (Exception e) {
            throw new ServerException("SearchError", "Error searching in documents", e);
        }

        // Find the files of the documents
        Iterable<String> documentsIds = CollectionUtils.collect(paginatedList.getResultList(), DocumentDto::getId);
        FileDao fileDao = new FileDao();
        List<File> filesList = null;
        Map<String, Long> filesCountByDocument = null;
        if (Boolean.TRUE == files) {
            filesList = fileDao.getByDocumentsIds(documentsIds);
        } else {
            filesCountByDocument = fileDao.countByDocumentsIds(documentsIds);
        }

        for (DocumentDto documentDto : paginatedList.getResultList()) {
            // Get tags accessible by the current user on this document
            List<TagDto> tagDtoList = tagDao.findByCriteria(new TagCriteria()
                    .setTargetIdList(getTargetIdList(null))
                    .setDocumentId(documentDto.getId()), new SortCriteria(1, true));

            Long filesCount;
            Collection<File> filesOfDocument = null;
            if (Boolean.TRUE == files) {
                // Find files matching the document
                filesOfDocument = CollectionUtils.select(filesList, file -> file.getDocumentId().equals(documentDto.getId()));
                filesCount = (long) filesOfDocument.size();
            } else {
                filesCount = filesCountByDocument.getOrDefault(documentDto.getId(), 0L);
            }

            JsonObjectBuilder documentObjectBuilder = createDocumentObjectBuilder(documentDto)
                    .add("active_route", documentDto.isActiveRoute())
                    .add("current_step_name", JsonUtil.nullable(documentDto.getCurrentStepName()))
                    .add("highlight", JsonUtil.nullable(documentDto.getHighlight()))
                    .add("file_count", filesCount)
                    .add("tags", createTagsArrayBuilder(tagDtoList));

            if (Boolean.TRUE == files) {
                JsonArrayBuilder filesArrayBuilder = Json.createArrayBuilder();
                for (File fileDb : filesOfDocument) {
                    filesArrayBuilder.add(RestUtil.fileToJsonObjectBuilder(fileDb));
                }
                documentObjectBuilder.add("files", filesArrayBuilder);
            }
            documents.add(documentObjectBuilder);
        }

        JsonArrayBuilder suggestions = Json.createArrayBuilder();
        for (String suggestion : suggestionList) {
            suggestions.add(suggestion);
        }

        response.add("total", paginatedList.getResultCount())
                .add("documents", documents)
                .add("suggestions", suggestions);

        return Response.ok().entity(response.build()).build();
    }

    /**
     * Returns all documents.
     *
     * @api {post} /document/list Get documents
     * @apiDescription Get documents exposed as a POST endpoint to allow longer search parameters, see the GET endpoint for the API info
     * @apiName PostDocumentList
     * @apiGroup Document
     * @apiVersion 1.12.0
     *
     * @param limit      Page limit
     * @param offset     Page offset
     * @param sortColumn Sort column
     * @param asc        Sorting
     * @param search     Search query
     * @param files      Files list
     * @return Response
     */
    @POST
    @Path("list")
    public Response listPost(
            @FormParam("limit") Integer limit,
            @FormParam("offset") Integer offset,
            @FormParam("sort_column") Integer sortColumn,
            @FormParam("asc") Boolean asc,
            @FormParam("search") String search,
            @FormParam("files") Boolean files,
            @FormParam("search[after]") String searchCreatedAfter,
            @FormParam("search[before]") String searchCreatedBefore,
            @FormParam("search[by]") String searchBy,
            @FormParam("search[full]") String searchFull,
            @FormParam("search[lang]") String searchLang,
            @FormParam("search[mime]") String searchMime,
            @FormParam("search[shared]") Boolean searchShared,
            @FormParam("search[simple]") String searchSimple,
            @FormParam("search[tag]") String searchTag,
            @FormParam("search[nottag]") String searchTagNot,
            @FormParam("search[title]") String searchTitle,
            @FormParam("search[uafter]") String searchUpdatedAfter,
            @FormParam("search[ubefore]") String searchUpdatedBefore,
            @FormParam("search[searchworkflow]") String searchWorkflow,
            @FormParam("tag_id") String tagId,
            @FormParam("tz_offset") Integer tzOffset
    ) {
        return list(
                limit,
                offset,
                sortColumn,
                asc,
                search,
                files,
                searchCreatedAfter,
                searchCreatedBefore,
                searchBy,
                searchFull,
                searchLang,
                searchMime,
                searchShared,
                searchSimple,
                searchTag,
                searchTagNot,
                searchTitle,
                searchUpdatedAfter,
                searchUpdatedBefore,
                searchWorkflow,
                tagId,
                tzOffset
        );
    }

    /**
     * Creates a new document.
     *
     * @api {put} /document Add a document
     * @apiName PutDocument
     * @apiGroup Document
     * @apiParam {String} title Title
     * @apiParam {String} [description] Description
     * @apiParam {String} [subject] Subject
     * @apiParam {String} [identifier] Identifier
     * @apiParam {String} [publisher] Publisher
     * @apiParam {String} [format] Format
     * @apiParam {String} [source] Source
     * @apiParam {String} [type] Type
     * @apiParam {String} [coverage] Coverage
     * @apiParam {String} [rights] Rights
     * @apiParam {String[]} [tags] List of tags ID
     * @apiParam {String[]} [relations] List of related documents ID
     * @apiParam {String[]} [metadata_id] List of metadata ID
     * @apiParam {String[]} [metadata_value] List of metadata values
     * @apiParam {String} language Language
     * @apiParam {Number} [create_date] Create date (timestamp)
     * @apiSuccess {String} id Document ID
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @param title Title
     * @param description Description
     * @param subject Subject
     * @param identifier Identifier
     * @param publisher Publisher
     * @param format Format
     * @param source Source
     * @param type Type
     * @param coverage Coverage
     * @param rights Rights
     * @param tagList Tags
     * @param relationList Relations
     * @param metadataIdList Metadata ID list
     * @param metadataValueList Metadata value list
     * @param language Language
     * @param createDateStr Creation date
     * @return Response
     */
    @PUT
    public Response add(
            @FormParam("title") String title,
            @FormParam("description") String description,
            @FormParam("subject") String subject,
            @FormParam("identifier") String identifier,
            @FormParam("publisher") String publisher,
            @FormParam("format") String format,
            @FormParam("source") String source,
            @FormParam("type") String type,
            @FormParam("coverage") String coverage,
            @FormParam("rights") String rights,
            @FormParam("tags") List<String> tagList,
            @FormParam("relations") List<String> relationList,
            @FormParam("metadata_id") List<String> metadataIdList,
            @FormParam("metadata_value") List<String> metadataValueList,
            @FormParam("language") String language,
            @FormParam("create_date") String createDateStr,
            @FormParam("allow_download") Boolean allowDownload) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        // Validate input data
        title = ValidationUtil.validateLength(title, "title", 1, 100, false);
        language = ValidationUtil.validateLength(language, "language", 3, 7, false);
        description = ValidationUtil.validateLength(description, "description", 0, 4000, true);
        subject = ValidationUtil.validateLength(subject, "subject", 0, 500, true);
        identifier = ValidationUtil.validateLength(identifier, "identifier", 0, 500, true);
        publisher = ValidationUtil.validateLength(publisher, "publisher", 0, 500, true);
        format = ValidationUtil.validateLength(format, "format", 0, 500, true);
        source = ValidationUtil.validateLength(source, "source", 0, 500, true);
        type = ValidationUtil.validateLength(type, "type", 0, 100, true);
        coverage = ValidationUtil.validateLength(coverage, "coverage", 0, 100, true);
        rights = ValidationUtil.validateLength(rights, "rights", 0, 100, true);
        Date createDate = ValidationUtil.validateDate(createDateStr, "create_date", true);
        if (!Constants.SUPPORTED_LANGUAGES.contains(language)) {
            throw new ClientException("ValidationError", MessageFormat.format("{0} is not a supported language", language));
        }

        // Create the document
        Document document = new Document();
        document.setUserId(principal.getId());
        document.setTitle(title);
        document.setDescription(description);
        document.setSubject(subject);
        document.setIdentifier(identifier);
        document.setPublisher(publisher);
        document.setFormat(format);
        document.setSource(source);
        document.setType(type);
        document.setCoverage(coverage);
        document.setRights(rights);
        document.setLanguage(language);
        if (allowDownload != null) {
            document.setAllowDownload(allowDownload);
        }
        if (createDate == null) {
            document.setCreateDate(new Date());
        } else {
            document.setCreateDate(createDate);
        }

        // Save the document, create the base ACLs
        document = DocumentUtil.createDocument(document, principal.getId());

        // Update tags
        updateTagList(document.getId(), tagList);

        // Update relations
        updateRelationList(document.getId(), relationList);

        // Update custom metadata
        try {
            MetadataUtil.updateMetadata(document.getId(), metadataIdList, metadataValueList);
        } catch (Exception e) {
            throw new ClientException("ValidationError", e.getMessage());
        }

        // Raise a document created event
        DocumentCreatedAsyncEvent documentCreatedAsyncEvent = new DocumentCreatedAsyncEvent();
        documentCreatedAsyncEvent.setUserId(principal.getId());
        documentCreatedAsyncEvent.setDocumentId(document.getId());
        ThreadLocalContext.get().addAsyncEvent(documentCreatedAsyncEvent);

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("id", document.getId());
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Updates the document.
     *
     * @api {post} /document/:id Update a document
     * @apiName PostDocument
     * @apiGroup Document
     * @apiParam {String} id ID
     * @apiParam {String} title Title
     * @apiParam {String} [description] Description
     * @apiParam {String} [subject] Subject
     * @apiParam {String} [identifier] Identifier
     * @apiParam {String} [publisher] Publisher
     * @apiParam {String} [format] Format
     * @apiParam {String} [source] Source
     * @apiParam {String} [type] Type
     * @apiParam {String} [coverage] Coverage
     * @apiParam {String} [rights] Rights
     * @apiParam {String[]} [tags] List of tags ID
     * @apiParam {String[]} [relations] List of related documents ID
     * @apiParam {String[]} [metadata_id] List of metadata ID
     * @apiParam {String[]} [metadata_value] List of metadata values
     * @apiParam {String} [language] Language
     * @apiParam {Number} [create_date] Create date (timestamp)
     * @apiSuccess {String} id Document ID
     * @apiError (client) ForbiddenError Access denied or document not writable
     * @apiError (client) ValidationError Validation error
     * @apiError (client) NotFound Document not found
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @param title Title
     * @param description Description
     * @return Response
     */
    @POST
    @Path("{id: [a-z0-9\\-]+}")
    public Response update(
            @PathParam("id") String id,
            @FormParam("title") String title,
            @FormParam("description") String description,
            @FormParam("subject") String subject,
            @FormParam("identifier") String identifier,
            @FormParam("publisher") String publisher,
            @FormParam("format") String format,
            @FormParam("source") String source,
            @FormParam("type") String type,
            @FormParam("coverage") String coverage,
            @FormParam("rights") String rights,
            @FormParam("tags") List<String> tagList,
            @FormParam("relations") List<String> relationList,
            @FormParam("metadata_id") List<String> metadataIdList,
            @FormParam("metadata_value") List<String> metadataValueList,
            @FormParam("language") String language,
            @FormParam("create_date") String createDateStr,
            @FormParam("allow_download") Boolean allowDownload) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        // Validate input data
        title = ValidationUtil.validateLength(title, "title", 1, 100, false);
        language = ValidationUtil.validateLength(language, "language", 3, 7, false);
        description = ValidationUtil.validateLength(description, "description", 0, 4000, true);
        subject = ValidationUtil.validateLength(subject, "subject", 0, 500, true);
        identifier = ValidationUtil.validateLength(identifier, "identifier", 0, 500, true);
        publisher = ValidationUtil.validateLength(publisher, "publisher", 0, 500, true);
        format = ValidationUtil.validateLength(format, "format", 0, 500, true);
        source = ValidationUtil.validateLength(source, "source", 0, 500, true);
        type = ValidationUtil.validateLength(type, "type", 0, 100, true);
        coverage = ValidationUtil.validateLength(coverage, "coverage", 0, 100, true);
        rights = ValidationUtil.validateLength(rights, "rights", 0, 100, true);
        Date createDate = ValidationUtil.validateDate(createDateStr, "create_date", true);
        if (language != null && !Constants.SUPPORTED_LANGUAGES.contains(language)) {
            throw new ClientException("ValidationError", MessageFormat.format("{0} is not a supported language", language));
        }

        // Check write permission
        AclDao aclDao = new AclDao();
        if (!aclDao.checkPermission(id, PermType.WRITE, getTargetIdList(null))) {
            throw new ForbiddenClientException();
        }

        // Get the document
        DocumentDao documentDao = new DocumentDao();
        Document document = documentDao.getById(id);
        if (document == null) {
            throw new NotFoundException();
        }

        // Update the document
        document.setTitle(title);
        document.setDescription(description);
        document.setSubject(subject);
        document.setIdentifier(identifier);
        document.setPublisher(publisher);
        document.setFormat(format);
        document.setSource(source);
        document.setType(type);
        document.setCoverage(coverage);
        document.setRights(rights);
        document.setLanguage(language);
        // Only document creator, ADMIN, or users with WRITE permission on any bound shared (non-personal) tag can update allow_download
        if (allowDownload != null) {
            boolean canChangeAllowDownload = document.getUserId().equals(principal.getId()) || hasBaseFunction(BaseFunction.ADMIN);
            if (!canChangeAllowDownload) {
                TagDao tagDao = new TagDao();
                List<TagDto> boundTags = tagDao.findByCriteria(new TagCriteria().setDocumentId(document.getId()), null);
                List<String> targetIdList = getTargetIdList(null);
                for (TagDto t : boundTags) {
                    if (t.isPersonalRoot() || tagDao.isPersonalTag(t.getId())) {
                        continue;
                    }
                    if (aclDao.checkPermission(t.getId(), PermType.WRITE, targetIdList)) {
                        canChangeAllowDownload = true;
                        break;
                    }
                }
                if (!canChangeAllowDownload && tagList != null) {
                    for (String tagId : tagList) {
                        if (StringUtils.isEmpty(tagId) || tagDao.isPersonalTag(tagId)) {
                            continue;
                        }
                        if (aclDao.checkPermission(tagId, PermType.WRITE, targetIdList)) {
                            canChangeAllowDownload = true;
                            break;
                        }
                    }
                }
            }
            if (canChangeAllowDownload) {
                document.setAllowDownload(allowDownload);
            }
        }
        if (createDate == null) {
            document.setCreateDate(new Date());
        } else {
            document.setCreateDate(createDate);
        }

        documentDao.update(document, principal.getId());

        // Update tags
        updateTagList(id, tagList);

        // Update relations
        updateRelationList(id, relationList);

        // Update custom metadata
        try {
            MetadataUtil.updateMetadata(document.getId(), metadataIdList, metadataValueList);
        } catch (Exception e) {
            throw new ClientException("ValidationError", e.getMessage());
        }

        // Raise a document updated event
        DocumentUpdatedAsyncEvent documentUpdatedAsyncEvent = new DocumentUpdatedAsyncEvent();
        documentUpdatedAsyncEvent.setUserId(principal.getId());
        documentUpdatedAsyncEvent.setDocumentId(id);
        ThreadLocalContext.get().addAsyncEvent(documentUpdatedAsyncEvent);

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("id", id);
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Import a new document from an EML file.
     *
     * @api {put} /document/eml Import a new document from an EML file
     * @apiName PutDocumentEml
     * @apiGroup Document
     * @apiParam {String} file File data
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiError (server) StreamError Error reading the input file
     * @apiError (server) ErrorGuessMime Error guessing mime type
     * @apiError (client) QuotaReached Quota limit reached
     * @apiError (server) FileError Error adding a file
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @param fileBodyPart File to import
     * @return Response
     */
    @PUT
    @Path("eml")
    @Consumes("multipart/form-data")
    public Response importEml(@FormDataParam("file") FormDataBodyPart fileBodyPart) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        // Validate input data
        ValidationUtil.validateRequired(fileBodyPart, "file");

        // Save the file to a temporary file
        java.nio.file.Path unencryptedFile;
        try {
            unencryptedFile = AppContext.getInstance().getFileService().createTemporaryFile();
            Files.copy(fileBodyPart.getValueAs(InputStream.class), unencryptedFile, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new ServerException("StreamError", "Error reading the input file", e);
        }

        // Read the EML file
        Properties props = new Properties();
        Session mailSession = Session.getDefaultInstance(props, null);
        EmailUtil.MailContent mailContent = new EmailUtil.MailContent();
        try (InputStream inputStream = Files.newInputStream(unencryptedFile)) {
            Message message = new MimeMessage(mailSession, inputStream);
            mailContent.setSubject(message.getSubject());
            mailContent.setDate(message.getSentDate());
            EmailUtil.parseMailContent(message, mailContent);
        } catch (IOException | MessagingException e) {
            throw new ServerException("StreamError", "Error reading the temporary file", e);
        }

        // Create the document
        Document document = new Document();
        document.setUserId(principal.getId());
        if (mailContent.getSubject() == null) {
            document.setTitle("Imported email from EML file");
        } else {
            document.setTitle(StringUtils.abbreviate(mailContent.getSubject(), 100));
        }
        document.setDescription(StringUtils.abbreviate(mailContent.getMessage(), 4000));
        document.setSubject(StringUtils.abbreviate(mailContent.getSubject(), 500));
        document.setFormat("EML");
        document.setSource("Email");
        document.setLanguage(ConfigUtil.getConfigStringValue(ConfigType.DEFAULT_LANGUAGE));
        if (mailContent.getDate() == null) {
            document.setCreateDate(new Date());
        } else {
            document.setCreateDate(mailContent.getDate());
        }

        // Save the document, create the base ACLs
        DocumentUtil.createDocument(document, principal.getId());

        // Raise a document created event
        DocumentCreatedAsyncEvent documentCreatedAsyncEvent = new DocumentCreatedAsyncEvent();
        documentCreatedAsyncEvent.setUserId(principal.getId());
        documentCreatedAsyncEvent.setDocumentId(document.getId());
        ThreadLocalContext.get().addAsyncEvent(documentCreatedAsyncEvent);

        // Add files to the document
        try {
            for (EmailUtil.FileContent fileContent : mailContent.getFileContentList()) {
                FileUtil.createFile(fileContent.getName(), null, fileContent.getFile(), fileContent.getSize(),
                        document.getLanguage(), principal.getId(), document.getId());
            }
        } catch (IOException e) {
            throw new ClientException(e.getMessage(), e.getMessage(), e);
        } catch (Exception e) {
            throw new ServerException("FileError", "Error adding a file", e);
        }

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("id", document.getId());
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Deletes a document.
     *
     * @api {delete} /document/:id Delete a document
     * @apiName DeleteDocument
     * @apiGroup Document
     * @apiParam {String} id ID
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) NotFound Document not found
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @param id Document ID
     * @return Response
     */
    @DELETE
    @Path("{id: [a-z0-9\\-]+}")
    public Response delete(
            @PathParam("id") String id) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        // Get the document
        DocumentDao documentDao = new DocumentDao();
        FileDao fileDao = new FileDao();
        AclDao aclDao = new AclDao();
        if (!aclDao.checkPermission(id, PermType.WRITE, getTargetIdList(null))) {
            throw new NotFoundException();
        }
        List<File> fileList = fileDao.getActiveByDocumentId(id);

        // Delete the document
        documentDao.delete(id, principal.getId());

        for (File file : fileList) {
            // Raise file deleted event
            FileDeletedAsyncEvent fileDeletedAsyncEvent = new FileDeletedAsyncEvent();
            fileDeletedAsyncEvent.setUserId(file.getUserId());
            fileDeletedAsyncEvent.setFileId(file.getId());
            fileDeletedAsyncEvent.setFileSize(file.getSize());
            fileDeletedAsyncEvent.setFileName(file.getName());
            fileDeletedAsyncEvent.setDucumentId(file.getDocumentId());
            ThreadLocalContext.get().addAsyncEvent(fileDeletedAsyncEvent);
        }

        // Raise a document deleted event
        DocumentDeletedAsyncEvent documentDeletedAsyncEvent = new DocumentDeletedAsyncEvent();
        documentDeletedAsyncEvent.setUserId(principal.getId());
        documentDeletedAsyncEvent.setDocumentId(id);
        ThreadLocalContext.get().addAsyncEvent(documentDeletedAsyncEvent);

        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Update tags list on a document.
     *
     * @param documentId Document ID
     * @param tagList Tag ID list
     */
    private void updateTagList(String documentId, List<String> tagList) {
        if (tagList != null) {
            applyTagListWithWriteCheck(documentId, tagList, true);
        }
    }

    /**
     * Updates tags on a document while enforcing PermType.WRITE for any newly attached or removed
     * visible tag. Existing hidden or non-readable tags are preserved automatically.
     */
    private void applyTagListWithWriteCheck(String documentId, List<String> tagList, boolean preserveHidden) {
        TagDao tagDao = new TagDao();
        AclDao aclDao = new AclDao();
        List<String> targetIdList = getTargetIdList(null);

        List<TagDto> existingTags = tagDao.findByCriteria(new TagCriteria().setDocumentId(documentId), null);
        Set<String> existingTagIds = new HashSet<>();
        for (TagDto existing : existingTags) {
            existingTagIds.add(existing.getId());
        }

        Set<String> finalTagIds = new HashSet<>();
        if (tagList != null) {
            for (String tagId : tagList) {
                if (StringUtils.isEmpty(tagId)) {
                    continue;
                }
                if (!aclDao.checkPermission(tagId, PermType.READ, targetIdList)) {
                    throw new ClientException("TagNotFound", MessageFormat.format("Tag not found: {0}", tagId));
                }
                if (!existingTagIds.contains(tagId) && !aclDao.checkPermission(tagId, PermType.WRITE, targetIdList)) {
                    throw new ForbiddenClientException();
                }
                finalTagIds.add(tagId);
            }
        }

        Set<String> effectiveHiddenIds = preserveHidden ? tagDao.getEffectiveHiddenTagIds() : Collections.emptySet();
        Map<String, TagDao.BlockDownloadSource> effectiveBlockMap = tagDao.getEffectiveBlockDownloadMap();
        Document docForDetachCheck = new DocumentDao().getById(documentId);
        boolean canDetachBlockedTag = canManageTags()
                || (docForDetachCheck != null && principal.getId() != null && principal.getId().equals(docForDetachCheck.getUserId()));
        for (String existingId : existingTagIds) {
            if (!finalTagIds.contains(existingId)) {
                if (preserveHidden && effectiveHiddenIds.contains(existingId)) {
                    finalTagIds.add(existingId);
                } else if (!aclDao.checkPermission(existingId, PermType.READ, targetIdList)) {
                    // User cannot see this tag; preserve it rather than silently removing it
                    finalTagIds.add(existingId);
                } else if (!aclDao.checkPermission(existingId, PermType.WRITE, targetIdList)) {
                    // User has READ-only access to this tag and attempted to remove it
                    throw new ForbiddenClientException();
                } else if (effectiveBlockMap.containsKey(existingId) && !canDetachBlockedTag) {
                    throw new ForbiddenClientException("BlockDownloadTagDetachForbidden",
                            "Only administrators, tag_editor members, or the document creator can detach a download-restricted tag");
                }
            }
        }

        tagDao.updateTagList(documentId, finalTagIds);
    }

    /**
     * Update relations list on a document.
     *
     * @param documentId Document ID
     * @param relationList Relation ID list
     */
    private void updateRelationList(String documentId, List<String> relationList) {
        if (relationList != null) {
            DocumentDao documentDao = new DocumentDao();
            RelationDao relationDao = new RelationDao();
            Set<String> documentIdSet = new HashSet<>();
            for (String targetDocId : relationList) {
                // ACL are not checked, because the editing user is not forced to view the target document
                Document document = documentDao.getById(targetDocId);
                if (document != null && !documentId.equals(targetDocId)) {
                    documentIdSet.add(targetDocId);
                }
            }
            relationDao.updateRelationList(documentId, documentIdSet);
        }
    }

    private static void appendDelegationMatchJson(JsonObjectBuilder stepObj,
                                                  com.sismics.docs.core.service.WorkflowDelegationService.DelegatedStepMatch delMatch) {
        if (delMatch == null) {
            return;
        }
        com.sismics.docs.core.service.WorkflowDelegationService.DelegatedPrincipalCandidate primary = delMatch.getPrimaryPrincipal();
        stepObj.add("delegated_for_user_id", com.google.common.base.Strings.nullToEmpty(primary.getUserId()))
                .add("delegated_for_username", com.google.common.base.Strings.nullToEmpty(primary.getUsername()))
                .add("delegated_for_name", com.google.common.base.Strings.nullToEmpty(primary.getName()));
        JsonArrayBuilder candsArr = Json.createArrayBuilder();
        for (com.sismics.docs.core.service.WorkflowDelegationService.DelegatedPrincipalCandidate c : delMatch.getCandidates()) {
            candsArr.add(Json.createObjectBuilder()
                    .add("user_id", com.google.common.base.Strings.nullToEmpty(c.getUserId()))
                    .add("username", com.google.common.base.Strings.nullToEmpty(c.getUsername()))
                    .add("name", com.google.common.base.Strings.nullToEmpty(c.getName())));
        }
        stepObj.add("delegated_candidates", candsArr);
    }

    private JsonObjectBuilder createDocumentObjectBuilder(DocumentDto documentDto) {
        return Json.createObjectBuilder()
                .add("create_date", documentDto.getCreateTimestamp())
                .add("creator", JsonUtil.nullable(documentDto.getCreator()))
                .add("description", JsonUtil.nullable(documentDto.getDescription()))
                .add("file_id", JsonUtil.nullable(documentDto.getFileId()))
                .add("id", documentDto.getId())
                .add("language", documentDto.getLanguage())
                .add("shared", documentDto.getShared())
                .add("title", documentDto.getTitle())
                .add("update_date", documentDto.getUpdateTimestamp());
    }

    private static JsonArrayBuilder createTagsArrayBuilder(List<TagDto> tagDtoList) {
        JsonArrayBuilder tags = Json.createArrayBuilder();
        for (TagDto tagDto : tagDtoList) {
            JsonObjectBuilder b = Json.createObjectBuilder()
                    .add("id", tagDto.getId())
                    .add("name", tagDto.getName())
                    .add("color", tagDto.getColor())
                    .add("personal_root", tagDto.isPersonalRoot())
                    .add("block_download", tagDto.isBlockDownload())
                    .add("effective_block_download", tagDto.isEffectiveBlockDownload());
            if (tagDto.getCreator() != null) {
                b.add("creator", tagDto.getCreator());
            }
            if (tagDto.getDescription() != null) {
                b.add("description", tagDto.getDescription());
            }
            if (tagDto.getParentId() != null) {
                b.add("parent", tagDto.getParentId());
            }
            tags.add(b);
        }
        return tags;
    }

    /**
     * Updates only the tag list of a document without modifying any other document fields.
     * By default preserves any existing system hidden tags on the document.
     */
    @POST
    @Path("{id: [a-z0-9\\-]+}/tags")
    public Response updateTags(
            @PathParam("id") String id,
            @FormParam("tags") List<String> tagList,
            @FormParam("preserve_hidden") @jakarta.ws.rs.DefaultValue("true") boolean preserveHidden) {
        if (!authenticate() || principal.isGuest()) {
            throw new ForbiddenClientException();
        }

        List<String> targetIdList = getTargetIdList(null);
        AclDao aclDao = new AclDao();
        if (!aclDao.checkPermission(id, PermType.WRITE, targetIdList)) {
            throw new NotFoundException();
        }

        TagDao tagDao = new TagDao();
        applyTagListWithWriteCheck(id, tagList, preserveHidden);

        DocumentUpdatedAsyncEvent event = new DocumentUpdatedAsyncEvent();
        event.setUserId(principal.getId());
        event.setDocumentId(id);
        ThreadLocalContext.get().addAsyncEvent(event);

        List<TagDto> updatedTags = tagDao.findByCriteria(new TagCriteria()
                .setTargetIdList(targetIdList)
                .setDocumentId(id), null);
        return Response.ok().entity(Json.createObjectBuilder()
                .add("status", "ok")
                .add("id", id)
                .add("tags", createTagsArrayBuilder(updatedTags))
                .build()).build();
    }
}

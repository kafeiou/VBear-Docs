package com.sismics.docs.rest.resource;

import com.google.common.collect.Sets;
import com.sismics.docs.core.constant.AclType;
import com.sismics.docs.core.constant.PermType;
import com.sismics.docs.core.dao.AclDao;
import com.sismics.docs.core.dao.TagDao;
import com.sismics.docs.core.dao.criteria.TagCriteria;
import com.sismics.docs.core.dao.dto.AclDto;
import com.sismics.docs.core.dao.dto.TagDto;
import com.sismics.docs.core.model.jpa.Acl;
import com.sismics.docs.core.model.jpa.Tag;
import com.sismics.docs.core.service.TagReportService;
import com.sismics.docs.core.util.jpa.SortCriteria;
import com.sismics.docs.rest.constant.BaseFunction;
import com.sismics.rest.exception.ClientException;
import com.sismics.rest.exception.ForbiddenClientException;
import com.sismics.rest.util.AclUtil;
import com.sismics.rest.util.ValidationUtil;
import com.sismics.util.JsonUtil;
import org.apache.commons.lang3.StringUtils;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.Response;
import java.text.MessageFormat;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tag REST resources.
 * 
 * @author bgamard
 */
@Path("/tag")
public class TagResource extends BaseResource {
    /**
     * Returns the list of all visible tags.
     *
     * @api {get} /tag/list Get tags
     * @apiName GetTagList
     * @apiGroup Tag
     * @apiSuccess {Object[]} tags List of tags
     * @apiSuccess {String} tags.id ID
     * @apiSuccess {String} tags.name Name
     * @apiSuccess {String} tags.color Color
     * @apiSuccess {String} tags.parent Parent
     * @apiError (client) ForbiddenError Access denied
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @GET
    @Path("/list")
    public Response list(@QueryParam("include_hidden") @DefaultValue("false") boolean includeHidden) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        
        TagDao tagDao = new TagDao();
        List<String> targetIdList = getTargetIdList(null);
        TagCriteria criteria = new TagCriteria().setTargetIdList(targetIdList);
        if (!includeHidden) {
            criteria.setHidden(false);
        }
        List<TagDto> tagDtoList = tagDao.findByCriteria(criteria, null);
        Map<String, Set<String>> directDocsByTag = tagDao.getReadableDocumentIdsByTag(targetIdList);

        // Extract tag IDs and build parent lookup for personal-space ancestry calculation
        Set<String> tagIdSet = Sets.newHashSet();
        Set<String> readableTagIdSet = Sets.newHashSet();
        java.util.Map<String, TagDto> tagById = new java.util.HashMap<>();
        for (TagDto tagDto : tagDtoList) {
            tagIdSet.add(tagDto.getId());
            if (!tagDto.isContainer()) {
                readableTagIdSet.add(tagDto.getId());
            }
            tagById.put(tagDto.getId(), tagDto);
        }

        // Build the response
        AclDao aclDao = new AclDao();
        JsonArrayBuilder items = Json.createArrayBuilder();
        for (TagDto tagDto : tagDtoList) {
            Set<String> totalDocs = Sets.newHashSet();
            Set<String> visitedTags = Sets.newHashSet();
            Deque<String> stack = new ArrayDeque<>();
            stack.push(tagDto.getId());
            while (!stack.isEmpty()) {
                String currentTagId = stack.pop();
                if (!visitedTags.add(currentTagId)) {
                    continue;
                }
                Set<String> directDocs = directDocsByTag.get(currentTagId);
                if (directDocs != null) {
                    totalDocs.addAll(directDocs);
                }
                for (TagDto childCandidate : tagDtoList) {
                    if (currentTagId.equals(childCandidate.getParentId())) {
                        stack.push(childCandidate.getId());
                    }
                }
            }

            boolean isPersonal = tagDto.isPersonalRoot();
            if (!isPersonal) {
                Set<String> ancVisited = new HashSet<>();
                String currPid = tagDto.getParentId();
                while (currPid != null && ancVisited.add(currPid)) {
                    TagDto anc = tagById.get(currPid);
                    if (anc == null) {
                        break;
                    }
                    if (anc.isPersonalRoot()) {
                        isPersonal = true;
                        break;
                    }
                    currPid = anc.getParentId();
                }
            }

            Set<String> ownDirectDocs = directDocsByTag.get(tagDto.getId());
            boolean writable = !tagDto.isContainer() && !principal.isGuest()
                    && aclDao.checkPermission(tagDto.getId(), PermType.WRITE, targetIdList);
            JsonObjectBuilder item = Json.createObjectBuilder()
                    .add("id", tagDto.getId())
                    .add("name", tagDto.getName())
                    .add("color", tagDto.getColor())
                    .add("document_count", tagDto.isContainer() ? 0 : totalDocs.size())
                    .add("direct_document_count", tagDto.isContainer() ? 0 : (ownDirectDocs == null ? 0 : ownDirectDocs.size()))
                    .add("inherit_acl", tagDto.isInheritAcl())
                    .add("hidden", tagDto.isHidden())
                    .add("effective_hidden", tagDto.isEffectiveHidden())
                    .add("block_download", !tagDto.isContainer() && tagDto.isBlockDownload())
                    .add("effective_block_download", !tagDto.isContainer() && tagDto.isEffectiveBlockDownload())
                    .add("is_container", tagDto.isContainer())
                    .add("personal_root", tagDto.isPersonalRoot())
                    .add("is_personal", isPersonal)
                    .add("writable", writable);
            if (!tagDto.isContainer()
                    && tagDto.isEffectiveBlockDownload()
                    && tagDto.getBlockDownloadSourceTagId() != null
                    && !tagDto.getId().equals(tagDto.getBlockDownloadSourceTagId())
                    && readableTagIdSet.contains(tagDto.getBlockDownloadSourceTagId())
                    && tagDto.getBlockDownloadSourceTagName() != null) {
                item.add("block_download_inherited_from", tagDto.getBlockDownloadSourceTagName());
            }
            if (tagDto.getOrder() != null) {
                item.add("order", tagDto.getOrder());
            }
            if (tagDto.getCreateDate() != null) {
                item.add("create_date", tagDto.getCreateDate().getTime());
            }
            if (tagIdSet.contains(tagDto.getParentId())) {
                item.add("parent", tagDto.getParentId());
            }
            if (tagDto.getCreator() != null) {
                item.add("creator", tagDto.getCreator());
            }
            if (tagDto.getDescription() != null) {
                item.add("description", tagDto.getDescription());
            }
            items.add(item);
        }
        
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("tags", items);
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Lazily and idempotently ensures the authenticated non-guest user has a personal space root tag
     * when the global personal_tag_space_enabled toggle is active.
     */
    @POST
    @Path("/personal/ensure")
    public Response ensurePersonalRoot() {
        if (!authenticate() || principal.isGuest() || "guest".equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }
        TagDao tagDao = new TagDao();
        boolean enabled = com.sismics.docs.core.util.ConfigUtil.isPersonalTagSpaceEnabled();
        Tag root = enabled
                ? tagDao.ensurePersonalRoot(principal.getId(), principal.getId())
                : tagDao.findPersonalRootByUserId(principal.getId());
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("enabled", enabled)
                .add("tag_id", JsonUtil.nullable(root != null ? root.getId() : null));
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Returns a tag.
     *
     * @api {get} /tag/:id Get a tag
     * @apiName GetTag
     * @apiGroup Tag
     * @apiSuccess {String} id ID
     * @apiSuccess {String} name Name
     * @apiSuccess {String} creator Username of the creator
     * @apiSuccess {String} color Color
     * @apiSuccess {String} parent Parent
     * @apiSuccess {Boolean} writable True if the tag is writable by the current user
     * @apiSuccess {Object[]} acls List of ACL
     * @apiSuccess {String} acls.id ID
     * @apiSuccess {String="READ","WRITE"} acls.perm Permission
     * @apiSuccess {String} acls.name Target name
     * @apiSuccess {String="USER","GROUP","SHARE"} acls.type Target type
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) NotFound Tag not found
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @param id Tag ID
     * @return Response
     */
    @GET
    @Path("{id: [a-z0-9\\-]+}")
    public Response get(@PathParam("id") String id) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        TagDao tagDao = new TagDao();
        List<TagDto> tagDtoList = tagDao.findByCriteria(new TagCriteria().setTargetIdList(getTargetIdList(null)).setId(id), null);
        if (tagDtoList.isEmpty()) {
            throw new NotFoundException();
        }

        // Add tag informatiosn
        TagDto tagDto = tagDtoList.get(0);
        boolean pluginProtected = new com.sismics.docs.core.dao.PluginTagDao().isTagProtected(id);
        java.util.Optional<String> pluginRef = com.sismics.docs.core.util.plugin.PluginService.findTagReferenceReason(id);
        JsonObjectBuilder tag = Json.createObjectBuilder()
                .add("id", tagDto.getId())
                .add("creator", tagDto.getCreator())
                .add("name", tagDto.getName())
                .add("color", tagDto.getColor())
                .add("inherit_acl", tagDto.isInheritAcl())
                .add("hidden", tagDto.isHidden())
                .add("effective_hidden", tagDto.isEffectiveHidden())
                .add("block_download", tagDto.isBlockDownload())
                .add("effective_block_download", tagDto.isEffectiveBlockDownload())
                .add("can_manage_block_download", canManageTags())
                .add("plugin_protected", pluginProtected)
                .add("plugin_in_use", pluginRef.isPresent())
                .add("is_container", tagDto.isContainer())
                .add("personal_root", tagDto.isPersonalRoot())
                .add("is_personal", tagDto.isPersonalRoot() || tagDao.isPersonalTag(id));
        if (tagDto.isEffectiveBlockDownload()
                && tagDto.getBlockDownloadSourceTagId() != null
                && !tagDto.getId().equals(tagDto.getBlockDownloadSourceTagId())
                && tagDto.getBlockDownloadSourceTagName() != null
                && new AclDao().checkPermission(tagDto.getBlockDownloadSourceTagId(), PermType.READ, getTargetIdList(null))) {
            tag.add("block_download_inherited_from", tagDto.getBlockDownloadSourceTagName());
        }
        if (pluginRef.isPresent()) {
            tag.add("plugin_ref_reason", pluginRef.get());
        }
        if (tagDto.getOrder() != null) {
            tag.add("order", tagDto.getOrder());
        }
        if (tagDto.getCreateDate() != null) {
            tag.add("create_date", tagDto.getCreateDate().getTime());
        }
        if (tagDto.getDescription() != null) {
            tag.add("description", tagDto.getDescription());
        }

        // Add the parent if its visible
        AclDao aclDao = new AclDao();
        if (tagDto.getParentId() != null) {
            if (aclDao.checkPermission(tagDto.getParentId(), PermType.READ, getTargetIdList(null))) {
                tag.add("parent", tagDto.getParentId());
            }
        }

        // Add ACL
        if (tagDto.isContainer()) {
            tag.add("acls", Json.createArrayBuilder())
                    .add("writable", false);
            tag.add("inherited_acls", Json.createArrayBuilder());
        } else {
            AclUtil.addAcls(tag, id, getTargetIdList(null));

            // Add inherited ACLs from effective ancestor tags
            JsonArrayBuilder inheritedAclArray = Json.createArrayBuilder();
            if (tagDto.isInheritAcl()) {
                List<String> effectiveTagIds = tagDao.getEffectiveAclTagIds(id);
                for (int i = 1; i < effectiveTagIds.size(); i++) {
                    String ancestorId = effectiveTagIds.get(i);
                    Tag ancestorTag = tagDao.getById(ancestorId);
                    String ancestorName = ancestorTag != null ? ancestorTag.getName() : ancestorId;
                    List<AclDto> ancestorAcls = aclDao.getBySourceId(ancestorId, AclType.USER);
                    for (AclDto aclDto : ancestorAcls) {
                        inheritedAclArray.add(Json.createObjectBuilder()
                                .add("perm", aclDto.getPerm().name())
                                .add("id", aclDto.getTargetId())
                                .add("name", JsonUtil.nullable(aclDto.getTargetName()))
                                .add("type", aclDto.getTargetType())
                                .add("source_tag_id", ancestorId)
                                .add("source_tag_name", ancestorName));
                    }
                }
            }
            tag.add("inherited_acls", inheritedAclArray);
        }

        return Response.ok().entity(tag.build()).build();
    }

    /**
     * Creates a new tag.
     *
     * @api {put} /tag Create a tag
     * @apiName PutTag
     * @apiGroup Tag
     * @apiParam {String} name Name
     * @apiParam {String} color Color
     * @apiParam {String} parent Parent ID
     * @apiSuccess {String} id Tag ID
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiError (client) IllegalTagName Spaces and colons are not allowed in tag name
     * @apiError (client) ParentNotFound Parent not found
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @param name Name
     * @param color Color
     * @param parentId Parent ID
     * @return Response
     */
    @PUT
    public Response add(
            @FormParam("name") String name,
            @FormParam("color") String color,
            @FormParam("description") String description,
            @FormParam("parent") String parentId,
            @FormParam("order") Integer order,
            @FormParam("inherit_acl") Boolean inheritAcl,
            @FormParam("hidden") Boolean hidden,
            @FormParam("block_download") Boolean blockDownload) {
        if (!authenticate() || principal.isGuest() || "guest".equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }
        
        // Validate input data
        name = ValidationUtil.validateLength(name, "name", 1, 36, false);
        ValidationUtil.validateHexColor(color, "color", true);
        ValidationUtil.validateTagName(name);
        description = normalizeTagDescription(description);

        TagDao tagDao = new TagDao();
        AclDao aclDao = new AclDao();

        // Check the parent and enforce shared vs. personal tag space authorization
        Tag personalRootOfParent = null;
        if (StringUtils.isEmpty(parentId)) {
            parentId = null;
        } else {
            if (!aclDao.checkPermission(parentId, PermType.READ, getTargetIdList(null))) {
                throw new ClientException("ParentNotFound", MessageFormat.format("Parent not found: {0}", parentId));
            }
            personalRootOfParent = tagDao.getPersonalRootOf(parentId);
        }

        boolean effectiveInheritAcl;
        boolean effectiveHidden;
        boolean effectiveBlockDownload;
        if (personalRootOfParent != null) {
            if (!com.sismics.docs.core.util.ConfigUtil.isPersonalTagSpaceEnabled()) {
                throw new WebApplicationException(Response.status(Response.Status.FORBIDDEN)
                        .entity(Json.createObjectBuilder()
                                .add("type", "PersonalTagSpaceDisabled")
                                .add("message", "Personal tag space is currently disabled by administrator")
                                .build())
                        .build());
            }
            if (!principal.getId().equals(personalRootOfParent.getUserId())) {
                throw new WebApplicationException(Response.status(Response.Status.FORBIDDEN)
                        .entity(Json.createObjectBuilder()
                                .add("type", "TagManageForbidden")
                                .add("message", "You can only create subtags inside your own personal space")
                                .build())
                        .build());
            }
            if (Boolean.TRUE.equals(blockDownload)) {
                throw new ClientException("PersonalTagPrivacyLocked", "Personal subtags cannot enable download blocking");
            }
            if (tagDao.getDepth(parentId) + 1 > TagDao.MAX_TAG_DEPTH) {
                throw new ClientException("TagDepthLimitExceeded", "Maximum tag nesting depth (5) exceeded");
            }
            // Personal subtags are always private & inherit owner-only ACL
            effectiveInheritAcl = true;
            effectiveHidden = false;
            effectiveBlockDownload = false;
        } else {
            if (!canManageTags()) {
                throw new WebApplicationException(Response.status(Response.Status.FORBIDDEN)
                        .entity(Json.createObjectBuilder()
                                .add("type", "TagManageForbidden")
                                .add("message", "Only tag managers or administrators can create shared tags")
                                .build())
                        .build());
            }
            if (parentId != null && tagDao.getDepth(parentId) + 1 > TagDao.MAX_TAG_DEPTH) {
                throw new ClientException("TagDepthLimitExceeded", "Maximum tag nesting depth (5) exceeded");
            }
            effectiveInheritAcl = inheritAcl != null ? inheritAcl : true;
            effectiveHidden = hidden != null && hidden;
            effectiveBlockDownload = Boolean.TRUE.equals(blockDownload);
        }

        // Create the tag
        Tag tag = new Tag();
        tag.setName(name);
        tag.setColor(color);
        tag.setDescription(description);
        tag.setUserId(principal.getId());
        tag.setParentId(parentId);
        tag.setInheritAcl(effectiveInheritAcl);
        tag.setHidden(effectiveHidden);
        tag.setBlockDownload(effectiveBlockDownload);
        tag.setPersonalRoot(false);
        if (order != null) {
            tag.setOrder(order);
        }
        String id = tagDao.create(tag, principal.getId());

        // Create read ACL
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
        
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("id", id);
        return Response.ok().entity(response.build()).build();
    }
    
    /**
     * Update a tag.
     *
     * @api {post} /tag/:id Update a tag
     * @apiName PostTag
     * @apiGroup Tag
     * @apiParam {String} id Tag ID
     * @apiParam {String} name Name
     * @apiParam {String} color Color
     * @apiParam {String} parent Parent ID
     * @apiSuccess {String} id Tag ID
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiError (client) IllegalTagName Spaces and colons are not allowed in tag name
     * @apiError (client) ParentNotFound Parent not found
     * @apiError (client) CircularReference Circular reference in parent tag
     * @apiError (client) NotFound Tag not found
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @param name Name
     * @param color Color
     * @param parentId Parent ID
     * @return Response
     */
    @POST
    @Path("{id: [a-z0-9\\-]+}")
    public Response update(
            @PathParam("id") String id,
            @FormParam("name") String name,
            @FormParam("color") String color,
            @FormParam("description") String description,
            @FormParam("parent") String parentId,
            @FormParam("order") Integer order,
            @FormParam("inherit_acl") Boolean inheritAcl,
            @FormParam("hidden") Boolean hidden,
            @FormParam("block_download") Boolean blockDownload) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        
        // Validate input data
        name = ValidationUtil.validateLength(name, "name", 1, 36, true);
        ValidationUtil.validateHexColor(color, "color", true);
        boolean hasDescriptionParam = description != null;
        if (hasDescriptionParam) {
            description = normalizeTagDescription(description);
        }

        // Check permission
        AclDao aclDao = new AclDao();
        if (!aclDao.checkPermission(id, PermType.WRITE, getTargetIdList(null))) {
            throw new NotFoundException();
        }
        
        // Load the tag first
        TagDao tagDao = new TagDao();
        Tag tag = tagDao.getById(id);
        if (tag == null || tag.getDeleteDate() != null) {
            throw new NotFoundException();
        }

        // Check the parent (only require READ on parent when changing to a new parent)
        if (StringUtils.isEmpty(parentId)) {
            parentId = null;
        } else if (!parentId.equals(tag.getParentId())) {
            if (!aclDao.checkPermission(parentId, PermType.READ, getTargetIdList(null))) {
                throw new ClientException("ParentNotFound", MessageFormat.format("Parent not found: {0}", parentId));
            }

            String parentTagId = parentId;
            Set<String> visited = new HashSet<>();
            while (parentTagId != null && visited.add(parentTagId)) {
                Tag parentTag = tagDao.getById(parentTagId);
                if (parentTag == null) {
                    break;
                }
                if (parentTag.getId().equals(id)) {
                    throw new ClientException("CircularReference", "Circular reference in parent tag");
                }
                parentTagId = parentTag.getParentId();
            }
        }

        Tag existingPersonalRoot = tagDao.getPersonalRootOf(id);
        boolean isPersonalTag = existingPersonalRoot != null;

        if (tag.isPersonalRoot()) {
            if (!StringUtils.isEmpty(name) && !name.equals(tag.getName())) {
                throw new ClientException("PersonalRootTagProtected", "Cannot rename personal space root tag");
            }
            if (parentId != null) {
                throw new ClientException("PersonalRootTagProtected", "Cannot move personal space root tag");
            }
            if (Boolean.TRUE.equals(hidden) || Boolean.FALSE.equals(inheritAcl) || Boolean.TRUE.equals(blockDownload)) {
                throw new ClientException("PersonalRootTagProtected", "Cannot change visibility, download restriction, or ACL inheritance of personal space root tag");
            }
        } else if (isPersonalTag) {
            if (parentId == null) {
                throw new ClientException("PersonalTagBoundaryViolation", "Personal subtags cannot be moved outside their personal space");
            }
            Tag targetPersonalRoot = tagDao.getPersonalRootOf(parentId);
            if (targetPersonalRoot == null || !targetPersonalRoot.getId().equals(existingPersonalRoot.getId())) {
                throw new ClientException("PersonalTagBoundaryViolation", "Personal subtags cannot be moved outside their personal space");
            }
            if (Boolean.TRUE.equals(hidden) || Boolean.FALSE.equals(inheritAcl) || Boolean.TRUE.equals(blockDownload)) {
                throw new ClientException("PersonalTagPrivacyLocked", "Personal subtags cannot be hidden, block downloads, or break privacy inheritance");
            }
            if (tagDao.getDepth(parentId) + tagDao.getMaxSubtreeDepth(id) > TagDao.MAX_TAG_DEPTH) {
                throw new ClientException("TagDepthLimitExceeded", "Maximum tag nesting depth (5) exceeded");
            }
        } else {
            boolean currentlyEffectivelyBlocked = tagDao.isTagEffectivelyDownloadBlocked(id);
            boolean parentWillChange = (parentId == null && tag.getParentId() != null)
                    || (parentId != null && !parentId.equals(tag.getParentId()));
            boolean blockDownloadChanged = blockDownload != null && blockDownload != tag.isBlockDownload();
            boolean breakingInheritance = Boolean.FALSE.equals(inheritAcl) && tag.isInheritAcl();
            if ((blockDownloadChanged || (currentlyEffectivelyBlocked && (breakingInheritance || parentWillChange)))
                    && !canManageTags()) {
                throw new ForbiddenClientException("BlockDownloadTagManageForbidden",
                        "Only administrators or tag_editor members can modify download restrictions or relocate/break inheritance on a download-restricted tag");
            }
            if (parentId != null && tagDao.isPersonalTag(parentId)) {
                throw new ClientException("PersonalTagBoundaryViolation", "Public tags cannot be moved into a personal space");
            }
            if (parentWillChange && parentId != null
                    && tagDao.getDepth(parentId) + tagDao.getMaxSubtreeDepth(id) > TagDao.MAX_TAG_DEPTH) {
                throw new ClientException("TagDepthLimitExceeded", "Maximum tag nesting depth (5) exceeded");
            }
        }

        boolean pluginProtected = new com.sismics.docs.core.dao.PluginTagDao().isTagProtected(id);
        if (pluginProtected && !StringUtils.isEmpty(name) && !name.equals(tag.getName())) {
            throw new ClientException("ProtectedPluginTag", "Cannot rename a tag protected by an installed plugin");
        }
        if (pluginProtected && hidden != null && hidden != tag.isHidden()) {
            throw new ClientException("ProtectedPluginTag", "Cannot change visibility of a tag protected by an installed plugin");
        }
        if (!StringUtils.isEmpty(name) && !name.equals(tag.getName())) {
            ValidationUtil.validateTagName(name);
            tag.setName(name);
        }
        if (!StringUtils.isEmpty(color)) {
            tag.setColor(color);
        }
        if (hasDescriptionParam) {
            tag.setDescription(description);
        }
        if (hidden != null) {
            tag.setHidden(hidden);
        }
        if (blockDownload != null && !tag.isPersonalRoot() && !isPersonalTag) {
            tag.setBlockDownload(blockDownload);
        }
        // Handle parent change and order
        boolean parentChanged = (parentId == null && tag.getParentId() != null)
                || (parentId != null && !parentId.equals(tag.getParentId()));
        if (parentChanged) {
            Integer maxOrder = tagDao.getMaxOrderByParent(parentId);
            tag.setOrder(maxOrder == null ? 0 : maxOrder + 1);
        } else if (order != null) {
            tag.setOrder(order);
        }
        // Parent tag is always updated to have the possibility to delete it
        tag.setParentId(parentId);

        // Handle inherit_acl transition
        if (inheritAcl != null && inheritAcl != tag.isInheritAcl()) {
            if (!inheritAcl) {
                // Breaking inheritance: copy effective ACLs from parent to this tag as direct ACLs
                String effParentId = parentChanged ? parentId : tag.getParentId();
                if (effParentId != null) {
                    List<String> effectiveAncestorIds = tagDao.getEffectiveAclTagIds(effParentId);
                    List<AclDto> existingAcls = aclDao.getBySourceId(id, AclType.USER);
                    Set<String> existingKeys = new HashSet<>();
                    for (AclDto a : existingAcls) {
                        existingKeys.add(a.getTargetId() + ":" + a.getPerm().name());
                    }
                    for (String ancestorId : effectiveAncestorIds) {
                        List<AclDto> ancestorAcls = aclDao.getBySourceId(ancestorId, AclType.USER);
                        for (AclDto parentAcl : ancestorAcls) {
                            String key = parentAcl.getTargetId() + ":" + parentAcl.getPerm().name();
                            if (!existingKeys.contains(key)) {
                                Acl newAcl = new Acl();
                                newAcl.setSourceId(id);
                                newAcl.setTargetId(parentAcl.getTargetId());
                                newAcl.setPerm(parentAcl.getPerm());
                                newAcl.setType(AclType.USER);
                                aclDao.create(newAcl, principal.getId());
                                existingKeys.add(key);
                            }
                        }
                    }
                }
            } else {
                // Restoring inheritance: clear local custom ACLs on this tag
                List<AclDto> existingAcls = aclDao.getBySourceId(id, AclType.USER);
                for (AclDto a : existingAcls) {
                    aclDao.delete(id, a.getPerm(), a.getTargetId(), principal.getId(), AclType.USER);
                }
            }
            tag.setInheritAcl(inheritAcl);
        }
        
        tagDao.update(tag, principal.getId());
        
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("id", id);
        return Response.ok().entity(response.build()).build();
    }
    
    /**
     * Delete a tag.
     *
     * @api {delete} /tag/:id Delete a tag
     * @apiName DeleteTag
     * @apiGroup Tag
     * @apiParam {String} id Tag ID
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) NotFound Tag not found
     * @apiPermission user
     * @apiVersion 1.5.0
     * 
     * @param id Tag ID
     * @return Response
     */
    @DELETE
    @Path("{id: [a-z0-9\\-]+}")
    public Response delete(
            @PathParam("id") String id) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        
        // Get the tag
        AclDao aclDao = new AclDao();
        if (!aclDao.checkPermission(id, PermType.WRITE, getTargetIdList(null))) {
            throw new NotFoundException();
        }

        if (new TagDao().isTagEffectivelyDownloadBlocked(id) && !canManageTags()) {
            throw new ForbiddenClientException("BlockDownloadTagManageForbidden",
                    "Only administrators or tag_editor members can delete a download-restricted tag");
        }

        // Delete the tag
        if (new com.sismics.docs.core.dao.PluginTagDao().isTagProtected(id)) {
            throw new ClientException("ProtectedPluginTag", "Cannot delete a tag protected by an installed plugin");
        }
        java.util.Optional<String> pluginRef = com.sismics.docs.core.util.plugin.PluginService.findTagReferenceReason(id);
        if (pluginRef.isPresent()) {
            throw new ClientException("TagInUseByPlugin", pluginRef.get());
        }
        TagDao tagDao = new TagDao();
        Tag tag = tagDao.getById(id);
        if (tag != null && tag.isPersonalRoot()) {
            throw new ClientException("PersonalRootTagProtected", "Cannot delete personal space root tag");
        }
        if (tagDao.hasChildren(id)) {
            throw new ClientException("TagHasChildren", "Cannot delete a tag that has child tags");
        }
        tagDao.delete(id, principal.getId());
        
        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Reorder tags in a hierarchy level.
     *
     * @api {post} /tag/reorder Reorder tags
     * @apiName ReorderTags
     * @apiGroup Tag
     * @apiParam {String[]} tag_ids Ordered list of tag IDs
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiPermission user
     * @apiVersion 2.0.2
     *
     * @param tagIdList Ordered list of tag IDs
     * @param tagIdsCsv Optional comma-separated list of tag IDs
     * @return Response
     */
    @POST
    @Path("/reorder")
    public Response reorder(
            @FormParam("tag_ids") java.util.List<String> tagIdList,
            @FormParam("tag_ids_csv") String tagIdsCsv) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        java.util.List<String> idList = new java.util.ArrayList<>();
        if (tagIdList != null) {
            for (String item : tagIdList) {
                if (item != null) {
                    if (item.contains(",")) {
                        for (String part : item.split(",")) {
                            if (!part.trim().isEmpty()) {
                                idList.add(part.trim());
                            }
                        }
                    } else if (!item.trim().isEmpty()) {
                        idList.add(item.trim());
                    }
                }
            }
        }
        if (idList.isEmpty() && !StringUtils.isEmpty(tagIdsCsv)) {
            for (String part : tagIdsCsv.split(",")) {
                if (!part.trim().isEmpty()) {
                    idList.add(part.trim());
                }
            }
        }

        if (idList.isEmpty()) {
            JsonObjectBuilder response = Json.createObjectBuilder().add("status", "ok");
            return Response.ok().entity(response.build()).build();
        }

        AclDao aclDao = new AclDao();
        TagDao tagDao = new TagDao();
        java.util.List<String> targetIdList = getTargetIdList(null);

        // Validate all tags exist and user has WRITE permission
        String expectedParentId = null;
        boolean first = true;
        for (String tagId : idList) {
            if (!aclDao.checkPermission(tagId, PermType.WRITE, targetIdList)) {
                throw new ForbiddenClientException();
            }
            Tag tag = tagDao.getById(tagId);
            if (tag == null || tag.getDeleteDate() != null) {
                throw new ClientException("TagNotFound", "Tag not found: " + tagId);
            }
            if (tag.isPersonalRoot()) {
                throw new ClientException("PersonalRootTagProtected", "Cannot reorder personal space root tag");
            }
            if (first) {
                expectedParentId = tag.getParentId();
                first = false;
            } else {
                String p = tag.getParentId();
                if ((expectedParentId == null && p != null) || (expectedParentId != null && !expectedParentId.equals(p))) {
                    throw new ClientException("InvalidHierarchy", "All reordered tags must share the same parent");
                }
            }
        }

        // Apply new order
        for (int i = 0; i < idList.size(); i++) {
            tagDao.updateOrder(idList.get(i), i);
        }

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Reorder documents within a tag.
     *
     * @api {post} /tag/:id/document/reorder Reorder documents in tag
     * @apiName ReorderDocumentsInTag
     * @apiGroup Tag
     * @apiParam {String} id Tag ID
     * @apiParam {String[]} document_ids Ordered list of document IDs
     * @apiParam {String} document_ids_csv Optional comma-separated list of document IDs
     * @apiParam {Number} offset Optional pagination offset
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) NotFound Tag not found
     * @apiPermission user
     * @apiVersion 2.0.2
     *
     * @param id Tag ID
     * @param documentIdList Ordered list of document IDs
     * @param documentIdsCsv Optional comma-separated list of document IDs
     * @param offset Optional page offset
     * @return Response
     */
    @POST
    @Path("/{id: [a-z0-9\\-]+}/document/reorder")
    public Response reorderDocuments(
            @PathParam("id") String id,
            @FormParam("document_ids") java.util.List<String> documentIdList,
            @FormParam("document_ids_csv") String documentIdsCsv,
            @FormParam("offset") Integer offset) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        // Validate tag exists and caller has WRITE permission
        TagDao tagDao = new TagDao();
        Tag tag = tagDao.getById(id);
        if (tag == null || tag.getDeleteDate() != null) {
            throw new NotFoundException();
        }

        AclDao aclDao = new AclDao();
        if (!aclDao.checkPermission(id, PermType.WRITE, getTargetIdList(null))) {
            throw new ForbiddenClientException();
        }

        java.util.List<String> idList = new java.util.ArrayList<>();
        if (documentIdList != null) {
            for (String item : documentIdList) {
                if (item != null) {
                    if (item.contains(",")) {
                        for (String part : item.split(",")) {
                            if (!part.trim().isEmpty()) {
                                idList.add(part.trim());
                            }
                        }
                    } else if (!item.trim().isEmpty()) {
                        idList.add(item.trim());
                    }
                }
            }
        }
        if (idList.isEmpty() && !StringUtils.isEmpty(documentIdsCsv)) {
            for (String part : documentIdsCsv.split(",")) {
                if (!part.trim().isEmpty()) {
                    idList.add(part.trim());
                }
            }
        }

        if (!idList.isEmpty()) {
            tagDao.reorderDocumentsInTag(id, idList, offset);
        }

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Exports a hierarchical tag report in JSON, Excel (.xlsx), HTML, or PDF format.
     *
     * @api {get} /tag/export Export tag report
     * @apiName GetTagExport
     * @apiGroup Tag
     * @apiParam {String[]} tag_id List of tag IDs to export
     * @apiParam {String="json","xlsx","html","pdf"} [format="pdf"] Export format
     * @apiParam {Boolean} [include_children=true] Include child tags
     * @apiParam {Boolean} [include_date=true] Include document/file dates in visual reports
     * @apiParam {Boolean} [include_description=true] Include document descriptions in visual reports
     * @apiParam {String="preview","download"} [link_mode="preview"] File hyperlink mode
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @GET
    @Path("/export")
    public Response export(
            @QueryParam("tag_id") List<String> tagIdList,
            @QueryParam("format") @DefaultValue("pdf") String format,
            @QueryParam("include_children") @DefaultValue("true") boolean includeChildren,
            @QueryParam("include_date") @DefaultValue("true") boolean includeDate,
            @QueryParam("include_description") @DefaultValue("true") boolean includeDescription,
            @QueryParam("include_size") @DefaultValue("false") boolean includeSize,
            @QueryParam("link_mode") @DefaultValue("preview") String linkMode,
            @QueryParam("lang") @DefaultValue("zh_TW") String lang,
            @QueryParam("base_url") String baseUrlParam) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        List<String> selectedIds = new java.util.ArrayList<>();
        if (tagIdList != null) {
            for (String item : tagIdList) {
                if (item != null) {
                    for (String part : item.split(",")) {
                        if (!part.trim().isEmpty()) {
                            selectedIds.add(part.trim());
                        }
                    }
                }
            }
        }
        if (selectedIds.isEmpty()) {
            throw new ClientException("ValidationError", "tag_id is required");
        }

        String normalizedFormat = format != null ? format.trim().toLowerCase(java.util.Locale.ROOT) : "pdf";
        if (!"json".equals(normalizedFormat) && !"xlsx".equals(normalizedFormat)
                && !"html".equals(normalizedFormat) && !"pdf".equals(normalizedFormat)) {
            throw new ClientException("ValidationError", "Unsupported format: " + format);
        }

        String resolvedBaseUrl = baseUrlParam;
        if (StringUtils.isBlank(resolvedBaseUrl) && request != null) {
            String scheme = request.getScheme();
            String serverName = request.getServerName();
            int port = request.getServerPort();
            String contextPath = request.getContextPath() != null ? request.getContextPath() : "";
            boolean defaultPort = ("http".equalsIgnoreCase(scheme) && port == 80)
                    || ("https".equalsIgnoreCase(scheme) && port == 443)
                    || port <= 0;
            resolvedBaseUrl = scheme + "://" + serverName + (defaultPort ? "" : ":" + port) + contextPath;
        }

        TagReportService service = new TagReportService();
        TagReportService.ExportOptions options = new TagReportService.ExportOptions()
                .setSelectedTagIds(selectedIds)
                .setIncludeChildren(includeChildren)
                .setIncludeDate(includeDate)
                .setIncludeDescription(includeDescription)
                .setIncludeSize(includeSize)
                .setLinkMode(linkMode)
                .setLang(lang)
                .setBaseUrl(resolvedBaseUrl)
                .setUserId(principal.getId())
                .setExportedBy(principal.getName())
                .setTargetIdList(getTargetIdList(null))
                .setAdminOrPrivileged(canManageTags());

        TagReportService.ReportData reportData = service.buildReportData(options);
        if (reportData.getFlatTags().isEmpty()) {
            throw new ForbiddenClientException();
        }

        String dateStamp = new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.ROOT).format(new java.util.Date());
        String contentType;
        String fileName;
        switch (normalizedFormat) {
            case "json":
                contentType = "application/zip";
                fileName = "tag-report-" + dateStamp + ".zip";
                break;
            case "xlsx":
                contentType = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
                fileName = "tag-report-" + dateStamp + ".xlsx";
                break;
            case "html":
                contentType = "text/html; charset=UTF-8";
                fileName = "tag-report-" + dateStamp + ".html";
                break;
            case "pdf":
            default:
                contentType = "application/pdf";
                fileName = "tag-report-" + dateStamp + ".pdf";
                break;
        }

        jakarta.ws.rs.core.StreamingOutput stream = output -> {
            try {
                switch (normalizedFormat) {
                    case "json":
                        service.exportJsonZip(reportData, output, "tag-report-" + dateStamp + ".json");
                        break;
                    case "xlsx":
                        service.exportExcel(reportData, output);
                        break;
                    case "html":
                        service.exportHtml(reportData, output);
                        break;
                    case "pdf":
                    default:
                        service.exportPdf(reportData, output);
                        break;
                }
            } catch (Exception e) {
                throw new WebApplicationException(e);
            }
        };

        return Response.ok(stream)
                .header("Content-Type", contentType)
                .header("Content-Disposition", "attachment; filename=\"" + fileName + "\"")
                .build();
    }

    /**
     * Streams a hierarchical ZIP archive of all downloadable files under this tag and its readable
     * descendant subtags, plus a UTF-8 BOM _manifest.txt listing all readable documents and files.
     */
    @GET
    @Path("{id: [a-z0-9\\-]+}/zip")
    @Produces("application/zip")
    public Response downloadTagZip(
            @PathParam("id") String id,
            @QueryParam("include_versions") @DefaultValue("false") boolean includeVersions) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        List<String> targetIdList = getTargetIdList(null);
        AclDao aclDao = new AclDao();
        if (!aclDao.checkPermission(id, PermType.READ, targetIdList)) {
            throw new NotFoundException();
        }

        com.sismics.docs.core.service.TagZipExportService service = new com.sismics.docs.core.service.TagZipExportService();
        com.sismics.docs.core.service.TagZipExportService.ExportPlan plan = service.preparePlan(
                id,
                targetIdList,
                principal.getId(),
                principal.getName(),
                canManageTags(),
                includeVersions
        );
        if (plan == null) {
            throw new NotFoundException();
        }

        String dateStamp = new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.ROOT).format(new java.util.Date());
        String rawZipName = com.sismics.docs.core.service.TagZipExportService.sanitizePathSegment(plan.rootTagName, "tag")
                + "-" + dateStamp + ".zip";
        String asciiZipName = rawZipName.replaceAll("[^a-zA-Z0-9._-]", "_");
        String encodedZipName;
        try {
            encodedZipName = java.net.URLEncoder.encode(rawZipName, java.nio.charset.StandardCharsets.UTF_8.name()).replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException e) {
            encodedZipName = asciiZipName;
        }

        jakarta.ws.rs.core.StreamingOutput stream = output -> {
            try {
                service.writeZip(plan, output);
            } catch (Exception e) {
                throw new WebApplicationException(e);
            }
        };

        return Response.ok(stream, "application/zip")
                .header("Content-Disposition", "attachment; filename=\"" + asciiZipName + "\"; filename*=UTF-8''" + encodedZipName)
                .header("Cache-Control", "no-store, no-cache")
                .build();
    }

    /**
     * Lists readable documents directly attached to a specific tag (for tag-tree lazy expansion).
     */
    @GET
    @Path("{id: [a-z0-9\\-]+}/documents")
    public Response listDirectDocuments(
            @PathParam("id") String id,
            @QueryParam("offset") @DefaultValue("0") int offset,
            @QueryParam("limit") @DefaultValue("20") int limit) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        List<String> targetIdList = getTargetIdList(null);
        AclDao aclDao = new AclDao();
        if (!aclDao.checkPermission(id, PermType.READ, targetIdList)) {
            throw new NotFoundException();
        }

        TagDao tagDao = new TagDao();
        TagDao.TreeDocumentPage page = tagDao.findDirectDocumentsByTag(id, targetIdList, offset, limit);
        return buildTreeDocumentPageResponse(page, aclDao, targetIdList);
    }

    /**
     * Lists readable documents that have no active tags attached.
     */
    @GET
    @Path("untagged/documents")
    public Response listUntaggedDocuments(
            @QueryParam("offset") @DefaultValue("0") int offset,
            @QueryParam("limit") @DefaultValue("20") int limit) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        List<String> targetIdList = getTargetIdList(null);
        AclDao aclDao = new AclDao();
        TagDao tagDao = new TagDao();
        TagDao.TreeDocumentPage page = tagDao.findUntaggedDocuments(targetIdList, offset, limit);
        return buildTreeDocumentPageResponse(page, aclDao, targetIdList);
    }

    private Response buildTreeDocumentPageResponse(TagDao.TreeDocumentPage page, AclDao aclDao, List<String> targetIdList) {
        Map<String, com.sismics.docs.core.model.jpa.File> primaryFileByDocId = new java.util.HashMap<>();
        if (!page.getDocuments().isEmpty()) {
            List<String> docIds = new java.util.ArrayList<>();
            for (TagDao.TreeDocumentItem doc : page.getDocuments()) {
                if (doc.getFileCount() > 0) {
                    docIds.add(doc.getId());
                }
            }
            if (!docIds.isEmpty()) {
                for (com.sismics.docs.core.model.jpa.File f : new com.sismics.docs.core.dao.FileDao().getByDocumentsIds(docIds)) {
                    primaryFileByDocId.putIfAbsent(f.getDocumentId(), f);
                }
            }
        }

        JsonArrayBuilder docsArray = Json.createArrayBuilder();
        for (TagDao.TreeDocumentItem doc : page.getDocuments()) {
            boolean writable = !principal.isGuest() && aclDao.checkPermission(doc.getId(), PermType.WRITE, targetIdList);
            JsonObjectBuilder docObj = Json.createObjectBuilder()
                    .add("id", doc.getId())
                    .add("title", JsonUtil.nullable(doc.getTitle()))
                    .add("create_date", doc.getCreateDate() != null ? doc.getCreateDate().getTime() : 0L)
                    .add("file_count", doc.getFileCount())
                    .add("writable", writable);
            if (doc.getCreator() != null) {
                docObj.add("creator", doc.getCreator());
            }
            com.sismics.docs.core.model.jpa.File primaryFile = primaryFileByDocId.get(doc.getId());
            if (primaryFile != null) {
                if (primaryFile.getName() != null) {
                    docObj.add("primary_file_name", primaryFile.getName());
                }
                if (primaryFile.getMimeType() != null) {
                    docObj.add("primary_file_mimetype", primaryFile.getMimeType());
                }
            }
            docsArray.add(docObj);
        }
        return Response.ok().entity(Json.createObjectBuilder()
                .add("total", page.getTotal())
                .add("documents", docsArray)
                .build()).build();
    }

    /**
     * Normalizes a single-line tag description: replaces line breaks with spaces,
     * trims surrounding whitespace, converts blank values to null, and enforces
     * the 200-character limit.
     *
     * @param description Raw description input
     * @return Normalized description or null
     */
    private static String normalizeTagDescription(String description) {
        if (description == null) {
            return null;
        }
        String normalized = description.replaceAll("[\\r\\n]+", " ").trim();
        if (normalized.isEmpty()) {
            return null;
        }
        return ValidationUtil.validateLength(normalized, "description", 1, 200, true);
    }
}

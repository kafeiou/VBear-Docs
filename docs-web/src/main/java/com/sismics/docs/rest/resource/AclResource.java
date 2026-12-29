package com.sismics.docs.rest.resource;

import com.google.common.collect.Lists;
import com.sismics.docs.core.constant.AclTargetType;
import com.sismics.docs.core.constant.AclType;
import com.sismics.docs.core.constant.Constants;
import com.sismics.docs.core.constant.PermType;
import com.sismics.docs.core.dao.*;
import com.sismics.docs.core.dao.criteria.GroupCriteria;
import com.sismics.docs.core.dao.criteria.UserCriteria;
import com.sismics.docs.core.dao.dto.GroupDto;
import com.sismics.docs.core.dao.dto.UserDto;
import com.sismics.docs.core.event.AclCreatedAsyncEvent;
import com.sismics.docs.core.event.AclDeletedAsyncEvent;
import com.sismics.docs.core.model.jpa.Acl;
import com.sismics.docs.core.model.jpa.Document;
import com.sismics.docs.core.model.jpa.Tag;
import com.sismics.docs.core.util.SecurityUtil;
import com.sismics.docs.core.util.jpa.SortCriteria;
import com.sismics.docs.rest.constant.BaseFunction;
import com.sismics.rest.exception.ClientException;
import com.sismics.rest.exception.ForbiddenClientException;
import com.sismics.rest.util.ValidationUtil;
import com.sismics.util.context.ThreadLocalContext;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.Response;
import java.text.MessageFormat;
import java.util.List;

/**
 * ACL REST resources.
 * 
 * @author bgamard
 */
@Path("/acl")
public class AclResource extends BaseResource {
    /**
     * Add an ACL.
     *
     * @api {put} /acl Add an ACL
     * @apiName PutAcl
     * @apiGroup Acl
     * @apiParam {String} source Source ID
     * @apiParam {String="READ","WRITE"} perm Permission
     * @apiParam {String} target Target ID
     * @apiParam {String="USER","GROUP","SHARE"} type Target type
     * @apiSuccess {String} id Acl ID
     * @apiSuccess {String} perm Permission
     * @apiSuccess {String} name Target name
     * @apiSuccess {String="USER","GROUP","SHARE"} type Target type
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiError (client) InvalidTarget This target does not exist
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @param sourceId Source ID
     * @param permStr Permission
     * @param targetName Target name
     * @param typeStr ACL type
     * @return Response
     */
    @PUT
    public Response add(@FormParam("source") String sourceId,
            @FormParam("perm") String permStr,
            @FormParam("target") String targetName,
            @FormParam("type") String typeStr) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        
        // Validate input
        ValidationUtil.validateRequired(sourceId, "source");
        PermType perm = PermType.valueOf(ValidationUtil.validateLength(permStr, "perm", 1, 30, false));
        AclTargetType type = AclTargetType.valueOf(ValidationUtil.validateLength(typeStr, "type", 1, 10, false));
        targetName = ValidationUtil.validateLength(targetName, "target", 1, 50, false);
        
        // Does a target has been found? (guest account is permanently disabled)
        if (type == AclTargetType.USER && "guest".equalsIgnoreCase(targetName)) {
            throw new ClientException("InvalidTarget", "Guest target is disabled");
        }
        String targetId = SecurityUtil.getTargetIdFromName(targetName, type);
        if (targetId == null || Constants.GUEST_USER_ID.equals(targetId)) {
            throw new ClientException("InvalidTarget", MessageFormat.format("This target does not exist: {0}", targetName));
        }
        
        // Check permission on the source by the principal
        AclDao aclDao = new AclDao();
        boolean isWfModelManager = canManageWorkflows() && new RouteModelDao().getActiveById(sourceId) != null;
        if (!isWfModelManager && !aclDao.checkPermission(sourceId, PermType.WRITE, getTargetIdList(null))) {
            throw new ForbiddenClientException();
        }

        // Personal tag spaces (root & all descendants) are strictly owner-only and cannot be shared via tag ACL
        if (new TagDao().isPersonalTag(sourceId)) {
            throw new WebApplicationException(Response.status(Response.Status.FORBIDDEN)
                    .entity(Json.createObjectBuilder()
                            .add("type", "PersonalTagAclForbidden")
                            .add("message", "Permissions cannot be modified on personal space tags")
                            .build())
                    .build());
        }
        
        // Create the ACL
        Acl acl = new Acl();
        acl.setSourceId(sourceId);
        acl.setPerm(perm);
        acl.setTargetId(targetId);
        acl.setType(AclType.USER);
        
        // Avoid duplicates
        if (!aclDao.hasDirectAcl(acl.getSourceId(), acl.getPerm(), acl.getTargetId(), AclType.USER)) {
            aclDao.create(acl, principal.getId());

            // Raise an ACL created event
            AclCreatedAsyncEvent event = new AclCreatedAsyncEvent();
            event.setUserId(principal.getId());
            event.setSourceId(sourceId);
            event.setPerm(perm);
            event.setTargetId(targetId);
            ThreadLocalContext.get().addAsyncEvent(event);

            // Returns the ACL
            JsonObjectBuilder response = Json.createObjectBuilder()
                    .add("perm", acl.getPerm().name())
                    .add("id", acl.getTargetId())
                    .add("name", targetName)
                    .add("type", type.name());
            return Response.ok().entity(response.build()).build();
        }
        
        return Response.ok().entity(Json.createObjectBuilder().build()).build();
    }
    
    /**
     * Deletes an ACL.
     *
     * @api {delete} /acl/:source/:perm/:target Delete an ACL
     * @apiName DeleteAcl
     * @apiGroup Acl
     * @apiParam {String} source Source ID
     * @apiParam {String="READ","WRITE"} perm Permission
     * @apiParam {String} target Target ID
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiError (client) AclError Cannot delete base ACL on a document or a tag
     * @apiPermission user
     * @apiVersion 1.5.0
     * 
     * @param sourceId Source ID
     * @param permStr Permission
     * @param targetId Target ID
     * @return Response
     */
    @DELETE
    @Path("{sourceId: [a-z0-9\\-]+}/{perm: [A-Z]+}/{targetId: [a-z0-9\\-]+}")
    public Response delete(
            @PathParam("sourceId") String sourceId,
            @PathParam("perm") String permStr,
            @PathParam("targetId") String targetId) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        
        // Validate input
        ValidationUtil.validateRequired(sourceId, "source");
        PermType perm = PermType.valueOf(ValidationUtil.validateLength(permStr, "perm", 1, 30, false));
        ValidationUtil.validateRequired(targetId, "target");

        // Check permission on the source by the principal
        AclDao aclDao = new AclDao();
        boolean isWfModelManager = canManageWorkflows() && new RouteModelDao().getActiveById(sourceId) != null;
        if (!isWfModelManager && !aclDao.checkPermission(sourceId, PermType.WRITE, getTargetIdList(null))) {
            throw new ForbiddenClientException();
        }

        // Personal tag spaces (root & all descendants) are strictly owner-only and cannot be shared via tag ACL
        if (new TagDao().isPersonalTag(sourceId)) {
            throw new WebApplicationException(Response.status(Response.Status.FORBIDDEN)
                    .entity(Json.createObjectBuilder()
                            .add("type", "PersonalTagAclForbidden")
                            .add("message", "Permissions cannot be modified on personal space tags")
                            .build())
                    .build());
        }
        
        // Cannot delete R/W on a source document if the target is the creator
        DocumentDao documentDao = new DocumentDao();
        Document document = documentDao.getById(sourceId);
        if (document != null && document.getUserId().equals(targetId)) {
            throw new ClientException("AclError", "Cannot delete base ACL on a document");
        }

        // Cannot delete R/W on a source tag if the target is the creator
        TagDao tagDao = new TagDao();
        Tag tag = tagDao.getById(sourceId);
        if (tag != null && tag.getUserId().equals(targetId)) {
            throw new ClientException("AclError", "Cannot delete base ACL on a tag");
        }

        // Prevent non-admin users from removing their own user ACL or a group ACL they belong to
        if (!hasBaseFunction(BaseFunction.ADMIN) && getTargetIdList(null).contains(targetId)) {
            throw new ClientException("CannotRemoveOwnAcl", "You cannot remove your own or your group's permission");
        }

        // Delete the ACL
        aclDao.delete(sourceId, perm, targetId, principal.getId(), AclType.USER);

        // Raise an ACL deleted event
        AclDeletedAsyncEvent event = new AclDeletedAsyncEvent();
        event.setUserId(principal.getId());
        event.setSourceId(sourceId);
        event.setPerm(perm);
        event.setTargetId(targetId);
        ThreadLocalContext.get().addAsyncEvent(event);
        
        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }
    
    /**
     * Search possible ACL target.
     *
     * @api {get} /acl/target/search Search in ACL targets
     * @apiName GetAclTargetSearch
     * @apiGroup Acl
     * @apiParam {String} search Search query
     * @apiSuccess {Object[]} users List of users
     * @apiSuccess {String} users.name Username
     * @apiSuccess {Object[]} groups List of groups
     * @apiSuccess {String} groups.name Group name
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiPermission user
     * @apiVersion 1.5.0
     * 
     * @param search Search query
     * @return Response
     */
    @GET
    @Path("target/search")
    public Response targetList(@QueryParam("search") String search) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        
        // Validate input
        search = ValidationUtil.validateLength(search, "search", 0, 50, true);
        
        // Search users
        UserDao userDao = new UserDao();
        boolean isAdmin = hasBaseFunction(BaseFunction.ADMIN);
        JsonArrayBuilder users = Json.createArrayBuilder();
        SortCriteria sortCriteria = new SortCriteria(1, true);
        List<UserDto> userDtoList = userDao.findByCriteria(
                new UserCriteria().setSearch(search).setExcludeDisabled(!isAdmin),
                sortCriteria);
        List<UserDto> eligibleUsers = new java.util.ArrayList<>();
        List<String> eligibleUserIds = new java.util.ArrayList<>();
        for (UserDto userDto : userDtoList) {
            // Skip guest user, users who will skip ACL check anyways (and disabled users for non-admins)
            if (Constants.GUEST_USER_ID.equals(userDto.getId()) || "guest".equalsIgnoreCase(userDto.getUsername())) {
                continue;
            }
            if ((isAdmin || userDto.getDisableTimestamp() == null) && !SecurityUtil.skipAclCheck(Lists.newArrayList(userDto.getId()))) {
                eligibleUsers.add(userDto);
                eligibleUserIds.add(userDto.getId());
            }
        }
        java.util.Map<String, List<String>> userGroupMap = userDao.findGroupNamesByUserIds(eligibleUserIds);
        for (UserDto userDto : eligibleUsers) {
            JsonObjectBuilder userJson = Json.createObjectBuilder()
                    .add("name", userDto.getUsername())
                    .add("disabled", userDto.getDisableTimestamp() != null);
            if (userDto.getName() != null && !userDto.getName().isEmpty()) {
                userJson.add("display_name", userDto.getName());
            }
            if (userDto.getJobTitle() != null && !userDto.getJobTitle().isEmpty()) {
                userJson.add("job_title", userDto.getJobTitle());
            }
            if (userDto.getJobRank() != null) {
                userJson.add("job_rank", userDto.getJobRank());
            }
            if (userDto.getEmail() != null && !userDto.getEmail().isEmpty()) {
                userJson.add("email", userDto.getEmail());
            }
            JsonArrayBuilder grpArr = Json.createArrayBuilder();
            List<String> grpNames = userGroupMap.get(userDto.getId());
            if (grpNames != null) {
                for (String gn : grpNames) {
                    grpArr.add(gn);
                }
            }
            userJson.add("groups", grpArr);
            users.add(userJson);
        }
        
        // Search groups
        GroupDao groupDao = new GroupDao();
        JsonArrayBuilder groups = Json.createArrayBuilder();
        List<GroupDto> groupDtoList = groupDao.findByCriteria(new GroupCriteria().setSearch(search), sortCriteria);
        for (GroupDto groupDto : groupDtoList) {
            // No need to add users who will skip ACL check anyways
            if (!SecurityUtil.skipAclCheck(Lists.newArrayList(groupDto.getId()))) {
                JsonObjectBuilder groupJson = Json.createObjectBuilder()
                        .add("name", groupDto.getName())
                        .add("org_level", groupDto.getOrgLevel());
                if (groupDto.getDescription() != null && !groupDto.getDescription().isEmpty()) {
                    groupJson.add("description", groupDto.getDescription());
                }
                if (groupDto.getDisplayNames() != null && !groupDto.getDisplayNames().isEmpty()) {
                    try (jakarta.json.JsonReader reader = Json.createReader(new java.io.StringReader(groupDto.getDisplayNames()))) {
                        groupJson.add("display_names", reader.readObject());
                    } catch (Exception ignored) {
                        groupJson.add("display_names", Json.createObjectBuilder());
                    }
                } else {
                    groupJson.add("display_names", Json.createObjectBuilder());
                }
                groups.add(groupJson);
            }
        }
        
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("users", users)
                .add("groups", groups);
        return Response.ok().entity(response.build()).build();
    }
}

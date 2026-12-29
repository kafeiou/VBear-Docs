package com.sismics.docs.rest.resource;

import java.text.MessageFormat;
import java.util.List;
import java.util.Set;

import com.google.common.base.Strings;
import com.google.common.collect.Sets;
import com.sismics.docs.core.constant.AclTargetType;
import com.sismics.docs.core.constant.Constants;
import com.sismics.docs.core.dao.GroupDao;
import com.sismics.docs.core.dao.RoleBaseFunctionDao;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.dao.criteria.GroupCriteria;
import com.sismics.docs.core.dao.criteria.UserCriteria;
import com.sismics.docs.core.dao.dto.GroupDto;
import com.sismics.docs.core.dao.dto.UserDto;
import com.sismics.docs.core.model.jpa.Group;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.model.jpa.UserGroup;
import com.sismics.docs.core.util.ConfigUtil;
import com.sismics.docs.core.util.RoutingUtil;
import com.sismics.docs.core.util.jpa.SortCriteria;
import com.sismics.docs.rest.constant.BaseFunction;
import com.sismics.rest.exception.ClientException;
import com.sismics.rest.exception.ForbiddenClientException;
import com.sismics.rest.util.ValidationUtil;
import com.sismics.util.JsonUtil;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Response;

/**
 * Group REST resources.
 * 
 * @author bgamard
 */
@Path("/group")
public class GroupResource extends BaseResource {
    /**
     * Add a group.
     *
     * @api {put} /group Add a group
     * @apiName PutGroup
     * @apiGroup Group
     * @apiParam {String} name Group name
     * @apiParam {String} [parent] Parent group name
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiError (client) GroupAlreadyExists This group already exists
     * @apiError (client) ParentGroupNotFound Parent group not found
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @PUT
    public Response add(@FormParam("parent") String parentName,
            @FormParam("name") String name,
            @FormParam("description") String description,
            @FormParam("is_department") Boolean isDepartment,
            @FormParam("org_level") Integer orgLevelParam,
            @FormParam("display_names") String displayNamesJson,
            @FormParam("manager_username") String managerUsername) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        
        // Validate input
        name = ValidationUtil.validateLength(name, "name", 1, 50, false);
        ValidationUtil.validateAlphanumeric(name, "name");
        description = ValidationUtil.validateLength(description, "description", 0, 200, true);
        int orgLevel = resolveOrgLevel(orgLevelParam, isDepartment, 0);
        String normalizedDisplayNames = validateAndNormalizeDisplayNames(displayNamesJson);
        
        // Avoid duplicates
        GroupDao groupDao = new GroupDao();
        Group existingGroup = groupDao.getActiveByName(name);
        if (existingGroup != null) {
            throw new ClientException("GroupAlreadyExists", MessageFormat.format("This group already exists: {0}", name));
        }
        
        // Validate parent & strict org hierarchy
        String parentId = null;
        Group parentGroup = null;
        if (!Strings.isNullOrEmpty(parentName)) {
            parentGroup = groupDao.getActiveByName(parentName);
            if (parentGroup == null) {
                throw new ClientException("ParentGroupNotFound", MessageFormat.format("This group does not exists: {0}", parentName));
            }
            parentId = parentGroup.getId();
        }
        validateOrgHierarchy(orgLevel, parentGroup, null, groupDao);

        // Validate optional org manager
        boolean dept = orgLevel > 0;
        String managerId = resolveManagerId(dept, managerUsername);
        
        // Create the group
        groupDao.create(new Group()
                .setName(name)
                .setDescription(description)
                .setParentId(parentId)
                .setOrgLevel(orgLevel)
                .setDisplayNames(normalizedDisplayNames)
                .setManagerId(managerId), principal.getId());
        
        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }
    
    /**
     * Update a group.
     *
     * @api {post} /group/:name Update a group
     * @apiName PostGroup
     * @apiGroup Group
     * @apiParam {String} name Group name
     * @apiParam {String} [parent] Parent group name
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiError (client) GroupAlreadyExists This group already exists
     * @apiError (client) ParentGroupNotFound Parent group not found
     * @apiError (client) NotFound Group not found
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @POST
    @Path("{groupName: [a-zA-Z0-9_]+}")
    public Response update(@PathParam("groupName") String groupName,
            @FormParam("parent") String parentName,
            @FormParam("name") String name,
            @FormParam("description") String description,
            @FormParam("is_department") Boolean isDepartment,
            @FormParam("org_level") Integer orgLevelParam,
            @FormParam("display_names") String displayNamesJson,
            @FormParam("manager_username") String managerUsername) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        
        // Validate input
        name = ValidationUtil.validateLength(name, "name", 1, 50, false);
        ValidationUtil.validateAlphanumeric(name, "name");
        description = ValidationUtil.validateLength(description, "description", 0, 200, true);
        
        // Get the group (by its old name)
        GroupDao groupDao = new GroupDao();
        Group group = groupDao.getActiveByName(groupName);
        if (group == null) {
            throw new NotFoundException();
        }
        int orgLevel = resolveOrgLevel(orgLevelParam, isDepartment, group.getOrgLevel());
        String normalizedDisplayNames = displayNamesJson != null
                ? validateAndNormalizeDisplayNames(displayNamesJson)
                : group.getDisplayNames();
        
        // Avoid duplicates
        Group existingGroup = groupDao.getActiveByName(name);
        if (existingGroup != null && !existingGroup.getId().equals(group.getId())) {
            throw new ClientException("GroupAlreadyExists", MessageFormat.format("This group already exists: {0}", name));
        }
        
        // Validate parent (including self & cycle detection + strict org hierarchy)
        String parentId = null;
        Group parentGroup = null;
        if (!Strings.isNullOrEmpty(parentName)) {
            parentGroup = groupDao.getActiveByName(parentName);
            if (parentGroup == null) {
                throw new ClientException("ParentGroupNotFound", MessageFormat.format("This group does not exists: {0}", parentName));
            }
            if (parentGroup.getId().equals(group.getId())) {
                throw new ClientException("GroupCycleNotAllowed", "A group cannot be its own parent");
            }
            java.util.Set<String> visited = new java.util.HashSet<>();
            visited.add(group.getId());
            String cursorId = parentGroup.getId();
            int depth = 0;
            while (cursorId != null && depth++ < 25) {
                if (!visited.add(cursorId)) {
                    throw new ClientException("GroupCycleNotAllowed", "Circular group hierarchy is not allowed");
                }
                Group cursor = groupDao.getActiveById(cursorId);
                cursorId = cursor != null ? cursor.getParentId() : null;
            }
            parentId = parentGroup.getId();
        }
        validateOrgHierarchy(orgLevel, parentGroup, group, groupDao);

        // Protect built-in system groups from being renamed
        if (("administrators".equalsIgnoreCase(group.getName())
                || "tag_editor".equalsIgnoreCase(group.getName())
                || "common".equalsIgnoreCase(group.getName()))
                && !group.getName().equals(name)) {
            throw new ClientException("ProtectedGroupName", "Built-in system groups cannot be renamed");
        }

        // Check that this group is not used in any workflow in case of renaming
        if (!name.equals(groupName)) {
            String routeModelName = RoutingUtil.findRouteModelNameByTargetName(AclTargetType.GROUP, groupName);
            if (routeModelName != null) {
                throw new ClientException("GroupUsedInRouteModel", routeModelName);
            }
        }

        boolean dept = orgLevel > 0;
        String managerId = orgLevelParam != null || isDepartment != null || managerUsername != null
                ? resolveManagerId(dept, managerUsername)
                : (dept ? group.getManagerId() : null);
        
        // Update the group
        groupDao.update(group.setName(name)
                .setDescription(description != null ? description : group.getDescription())
                .setParentId(parentId)
                .setOrgLevel(orgLevel)
                .setDisplayNames(normalizedDisplayNames)
                .setManagerId(managerId), principal.getId());
        
        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }
    
    /**
     * Delete a group.
     *
     * @api {delete} /group/:name Delete a group
     * @apiName DeleteGroup
     * @apiGroup Group
     * @apiParam {String} name Group name
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) NotFound Group not found
     * @apiError (client) GroupUsedInRouteModel The group is used in a route model
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @DELETE
    @Path("{groupName: [a-zA-Z0-9_]+}")
    public Response delete(@PathParam("groupName") String groupName) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        
        // Get the group
        GroupDao groupDao = new GroupDao();
        Group group = groupDao.getActiveByName(groupName);
        if (group == null) {
            throw new NotFoundException();
        }

        // Ensure that built-in system groups (administrators, tag_editor, common) are not deleted
        if ("administrators".equalsIgnoreCase(group.getName())
                || "tag_editor".equalsIgnoreCase(group.getName())
                || "common".equalsIgnoreCase(group.getName())) {
            throw new ClientException("ForbiddenError", "The " + group.getName() + " group cannot be deleted");
        }
        if (group.getRoleId() != null) {
            RoleBaseFunctionDao roleBaseFunctionDao = new RoleBaseFunctionDao();
            Set<String> baseFunctionSet = roleBaseFunctionDao.findByRoleId(Sets.newHashSet(group.getRoleId()));
            if (baseFunctionSet.contains(BaseFunction.ADMIN.name())) {
                throw new ClientException("ForbiddenError", "The administrators group cannot be deleted");
            }
        }

        // Check that this group is not used in any workflow
        String routeModelName = RoutingUtil.findRouteModelNameByTargetName(AclTargetType.GROUP, groupName);
        if (routeModelName != null) {
            throw new ClientException("GroupUsedInRouteModel", routeModelName);
        }

        // Delete the group
        groupDao.delete(group.getId(), principal.getId());
        
        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }
    
    /**
     * Add a user to a group.
     *
     * @api {put} /group/:name Add a user to a group
     * @apiName PutGroupMember
     * @apiGroup Group
     * @apiParam {String} name Group name
     * @apiParam {String} username Username
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiError (client) NotFound Group or user not found
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @param groupName Group name
     * @param username Username
     * @return Response
     */
    @PUT
    @Path("{groupName: [a-zA-Z0-9_]+}")
    public Response addMember(@PathParam("groupName") String groupName,
            @FormParam("username") String username) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        
        // Validate input
        groupName = ValidationUtil.validateLength(groupName, "name", 1, 50, false);
        username = ValidationUtil.validateLength(username, "username", 1, 50, false);
        
        // Get the group
        GroupDao groupDao = new GroupDao();
        Group group = groupDao.getActiveByName(groupName);
        if (group == null) {
            throw new NotFoundException();
        }
        
        // Get the user
        UserDao userDao = new UserDao();
        User user = userDao.getActiveByUsername(username);
        if (user == null) {
            throw new NotFoundException();
        }
        
        // Avoid duplicates
        List<GroupDto> groupDtoList = groupDao.findByCriteria(new GroupCriteria().setUserId(user.getId()), null);
        boolean found = false;
        for (GroupDto groupDto : groupDtoList) {
            if (groupDto.getId().equals(group.getId())) {
                found = true;
            }
        }
        
        if (!found) {
            // Add the membership
            UserGroup userGroup = new UserGroup();
            userGroup.setGroupId(group.getId());
            userGroup.setUserId(user.getId());
            groupDao.addMember(userGroup);
        }
        
        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }
    
    /**
     * Remove an user from a group.
     *
     * @api {delete} /group/:name/:username Remove a user from a group
     * @apiName DeleteGroupMember
     * @apiGroup Group
     * @apiParam {String} name Group name
     * @apiParam {String} username Username
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiError (client) NotFound Group or user not found
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @param groupName Group name
     * @param username Username
     * @return Response
     */
    @DELETE
    @Path("{groupName: [a-zA-Z0-9_]+}/{username: [a-zA-Z0-9_@.-]+}")
    public Response removeMember(@PathParam("groupName") String groupName,
            @PathParam("username") String username) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        
        // Validate input
        groupName = ValidationUtil.validateLength(groupName, "name", 1, 50, false);
        username = ValidationUtil.validateLength(username, "username", 1, 50, false);
        
        // Get the group
        GroupDao groupDao = new GroupDao();
        Group group = groupDao.getActiveByName(groupName);
        if (group == null) {
            throw new NotFoundException();
        }
        
        // Get the user
        UserDao userDao = new UserDao();
        User user = userDao.getActiveByUsername(username);
        if (user == null) {
            throw new NotFoundException();
        }
        
        // Prevent removing oneself from a group
        if (principal.getId().equals(user.getId())) {
            throw new ClientException("CannotRemoveSelfFromGroup", "You cannot remove yourself from a group");
        }

        // Remove the membership
        groupDao.removeMember(group.getId(), user.getId());
        
        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }
    
    /**
     * Returns all active groups.
     *
     * @api {get} /group Get groups
     * @apiName GetGroupList
     * @apiGroup Group
     * @apiParam {Number} sort_column Column index to sort on
     * @apiParam {Boolean} asc If true, sort in ascending order
     * @apiSuccess {Object[]} groups List of groups
     * @apiSuccess {String} groups.name Name
     * @apiSuccess {String} groups.parent Parent name
     * @apiError (client) ForbiddenError Access denied
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @param sortColumn Sort index
     * @param asc If true, ascending sorting, else descending
     * @return Response
     */
    @GET
    public Response list(
            @QueryParam("sort_column") Integer sortColumn,
            @QueryParam("asc") Boolean asc,
            @QueryParam("org_only") Boolean orgOnly) {
        if (!authenticate() || Constants.GUEST_USER_ID.equals(principal.getName())) {
            throw new ForbiddenClientException();
        }
        
        JsonArrayBuilder groups = Json.createArrayBuilder();
        SortCriteria sortCriteria = new SortCriteria(sortColumn, asc);

        GroupDao groupDao = new GroupDao();
        GroupCriteria criteria = new GroupCriteria();
        boolean isOrgOnly = Boolean.TRUE.equals(orgOnly);
        boolean isAdmin = hasBaseFunction(BaseFunction.ADMIN) || (isOrgOnly && isCurrentRequestImpersonating());
        com.sismics.docs.core.util.OrgScopeUtil.OrgScope orgScope = isAdmin
                ? com.sismics.docs.core.util.OrgScopeUtil.OrgScope.UNRESTRICTED
                : com.sismics.docs.core.util.OrgScopeUtil.computeForNonAdmin(principal.getId());
        if (!isAdmin && !isOrgOnly && !orgScope.isRestricted() && !ConfigUtil.canGroupViewAll()) {
            criteria.setUserId(principal.getId()).setRecursive(true);
        }
        List<GroupDto> groupDtoList = groupDao.findByCriteria(criteria, sortCriteria);
        for (GroupDto groupDto : groupDtoList) {
            if (isOrgOnly && groupDto.getOrgLevel() <= 0) {
                continue;
            }
            if (!isAdmin && orgScope.isRestricted() && !orgScope.isGroupVisible(groupDto.getId(), groupDto.getOrgLevel())) {
                continue;
            }
            groups.add(Json.createObjectBuilder()
            .add("name", groupDto.getName())
            .add("id", groupDto.getId())
            .add("description", JsonUtil.nullable(groupDto.getDescription()))
            .add("parent", JsonUtil.nullable(groupDto.getParentName()))
            .add("is_department", groupDto.isDepartment())
            .add("org_level", groupDto.getOrgLevel())
            .add("display_names", parseJsonObjectOrEmpty(groupDto.getDisplayNames()))
            .add("manager_username", JsonUtil.nullable(groupDto.getManagerUsername()))
            .add("manager_name", JsonUtil.nullable(groupDto.getManagerName())));
        }
        
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("groups", groups);
        return Response.ok().entity(response.build()).build();
    }
    
    /**
     * Get a group.
     *
     * @api {get} /group/:name Get a group
     * @apiName GetGroup
     * @apiGroup Group
     * @apiParam {String} name Group name
     * @apiSuccess {String} name Group name
     * @apiSuccess {String} parent Parent name
     * @apiSuccess {String[]} members List of members
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) NotFound Group not found
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @param groupName Group name
     * @return Response
     */
    @GET
    @Path("{groupName: [a-zA-Z0-9_]+}")
    public Response get(@PathParam("groupName") String groupName) {
        if (!authenticate() || Constants.GUEST_USER_ID.equals(principal.getName())) {
            throw new ForbiddenClientException();
        }
        
        // Get the group
        GroupDao groupDao = new GroupDao();
        Group group = groupDao.getActiveByName(groupName);
        if (group == null) {
            throw new NotFoundException();
        }

        // Non-admin users: enforce company scope when companies exist, else membership/GROUP_VIEW_ALL
        if (!hasBaseFunction(BaseFunction.ADMIN)) {
            com.sismics.docs.core.util.OrgScopeUtil.OrgScope orgScope =
                    com.sismics.docs.core.util.OrgScopeUtil.computeForNonAdmin(principal.getId());
            if (orgScope.isRestricted()) {
                if (!orgScope.isGroupVisible(group.getId(), group.getOrgLevel())) {
                    throw new ForbiddenClientException();
                }
            } else if (!ConfigUtil.canGroupViewAll()) {
                List<GroupDto> myGroups = groupDao.findByCriteria(
                        new GroupCriteria().setUserId(principal.getId()).setRecursive(true), null);
                boolean isMember = false;
                for (GroupDto g : myGroups) {
                    if (g.getId().equals(group.getId())) {
                        isMember = true;
                        break;
                    }
                }
                if (!isMember) {
                    throw new ForbiddenClientException();
                }
            }
        }
        
        // Build the response
        UserDao userDao = new UserDao();
        User manager = (group.isDepartment() && group.getManagerId() != null) ? userDao.getById(group.getManagerId()) : null;
        if (manager != null && (manager.getDeleteDate() != null || manager.getDisableDate() != null)) {
            manager = null;
        }
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("name", group.getName())
                .add("description", JsonUtil.nullable(group.getDescription()))
                .add("is_department", group.isDepartment())
                .add("org_level", group.getOrgLevel())
                .add("display_names", parseJsonObjectOrEmpty(group.getDisplayNames()))
                .add("manager_username", JsonUtil.nullable(manager != null ? manager.getUsername() : null))
                .add("manager_name", JsonUtil.nullable(manager != null ? manager.getName() : null));
        
        // Get the parent
        if (group.getParentId() != null) {
            Group parentGroup = groupDao.getActiveById(group.getParentId());
            response.add("parent", parentGroup.getName());
        }
        
        // Members
        JsonArrayBuilder members = Json.createArrayBuilder();
        List<UserDto> userDtoList = userDao.findByCriteria(new UserCriteria().setGroupId(group.getId()), new SortCriteria(1, true));
        for (UserDto userDto : userDtoList) {
            members.add(userDto.getUsername());
        }
        response.add("members", members);
        
        return Response.ok().entity(response.build()).build();
    }

    private String resolveManagerId(boolean isDepartment, String managerUsername) {
        if (!isDepartment || Strings.isNullOrEmpty(managerUsername)) {
            return null;
        }
        User manager = new UserDao().getActiveByUsername(managerUsername.trim());
        if (manager == null || manager.getDisableDate() != null) {
            throw new ClientException("ManagerNotFound", MessageFormat.format("Department manager user not found or disabled: {0}", managerUsername));
        }
        return manager.getId();
    }

    private int resolveOrgLevel(Integer orgLevelParam, Boolean isDepartmentParam, int fallback) {
        if (orgLevelParam != null) {
            if (orgLevelParam < 0 || orgLevelParam > 4) {
                throw new ClientException("ValidationError", "org_level must be between 0 and 4");
            }
            return orgLevelParam;
        }
        if (isDepartmentParam != null) {
            return isDepartmentParam ? 2 : 0;
        }
        return fallback;
    }

    private void validateOrgHierarchy(int orgLevel, Group parentGroup, Group selfGroup, GroupDao groupDao) {
        if (orgLevel > 0) {
            if (orgLevel == 4 && parentGroup != null) {
                throw new ClientException("InvalidOrgHierarchy", "Top-level company group (L4) cannot have a parent group");
            }
            if (parentGroup != null && parentGroup.getOrgLevel() <= orgLevel) {
                throw new ClientException("InvalidOrgHierarchy", "Parent group must have a strictly higher organization level");
            }
        }
        if (selfGroup != null) {
            List<Group> children = groupDao.findActiveChildrenByParentId(selfGroup.getId());
            for (Group child : children) {
                if (child.getOrgLevel() > 0 && (orgLevel == 0 || orgLevel <= child.getOrgLevel())) {
                    throw new ClientException("InvalidOrgHierarchy", "Cannot set org_level <= child org group level: " + child.getName());
                }
            }
        }
    }

    private String validateAndNormalizeDisplayNames(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        try (jakarta.json.JsonReader reader = Json.createReader(new java.io.StringReader(raw.trim()))) {
            jakarta.json.JsonObject obj = reader.readObject();
            JsonObjectBuilder clean = Json.createObjectBuilder();
            int count = 0;
            for (String k : obj.keySet()) {
                String lang = k == null ? "" : k.trim();
                if (lang.isEmpty() || lang.length() > 16) {
                    throw new ClientException("ValidationError", "Invalid language key in display_names: " + k);
                }
                if (obj.isNull(k)) {
                    continue;
                }
                if (obj.get(k).getValueType() != jakarta.json.JsonValue.ValueType.STRING) {
                    throw new ClientException("ValidationError", "display_names values must be strings");
                }
                String val = obj.getString(k).trim();
                if (val.isEmpty()) {
                    continue;
                }
                if (val.length() > 100) {
                    throw new ClientException("ValidationError", "display_names value too long for " + lang);
                }
                clean.add(lang, val);
                count++;
            }
            if (count == 0) {
                return null;
            }
            String serialized = clean.build().toString();
            if (serialized.length() > 4000) {
                throw new ClientException("ValidationError", "display_names JSON exceeds 4000 characters");
            }
            return serialized;
        } catch (ClientException e) {
            throw e;
        } catch (Exception e) {
            throw new ClientException("ValidationError", "Invalid display_names JSON");
        }
    }

    private jakarta.json.JsonObject parseJsonObjectOrEmpty(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return Json.createObjectBuilder().build();
        }
        try (jakarta.json.JsonReader reader = Json.createReader(new java.io.StringReader(raw))) {
            return reader.readObject();
        } catch (Exception ignored) {
            return Json.createObjectBuilder().build();
        }
    }
}

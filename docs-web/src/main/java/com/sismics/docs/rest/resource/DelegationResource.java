package com.sismics.docs.rest.resource;

import com.google.common.base.Strings;
import com.sismics.docs.core.constant.AuditLogType;
import com.sismics.docs.core.constant.Constants;
import com.sismics.docs.core.dao.AuthenticationTokenDao;
import com.sismics.docs.core.dao.GroupDao;
import com.sismics.docs.core.dao.RoleBaseFunctionDao;
import com.sismics.docs.core.dao.RouteModelDao;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.dao.UserDelegationDao;
import com.sismics.docs.core.dao.criteria.GroupCriteria;
import com.sismics.docs.core.dao.dto.GroupDto;
import com.sismics.docs.core.dao.dto.UserDelegationDto;
import com.sismics.docs.core.model.jpa.AuthenticationToken;
import com.sismics.docs.core.model.jpa.RouteModel;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.model.jpa.UserDelegation;
import com.sismics.docs.core.util.AuditLogUtil;
import com.sismics.docs.core.util.ConfigUtil;
import com.sismics.docs.rest.constant.BaseFunction;
import com.sismics.rest.exception.ClientException;
import com.sismics.rest.exception.ForbiddenClientException;
import com.sismics.rest.util.ValidationUtil;
import com.sismics.util.JsonUtil;
import com.sismics.util.filter.TokenBasedSecurityFilter;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;
import jakarta.servlet.http.Cookie;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.NewCookie;
import jakarta.ws.rs.core.Response;
import org.apache.commons.lang3.StringUtils;

import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * User delegation management and explicit Act-As session switching REST resource.
 */
@Path("/delegation")
public class DelegationResource extends BaseResource {

    /**
     * Lists outgoing delegations (configured by current user) and incoming delegations (granted to current user).
     */
    @GET
    public Response list() {
        if (!authenticate() || principal.isGuest() || Constants.GUEST_USER_ID.equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }

        UserDelegationDao dao = new UserDelegationDao();
        Date now = new Date();
        List<UserDelegationDto> outgoing = dao.findOutgoingByPrincipalId(principal.getId());
        List<UserDelegationDto> incoming = dao.findIncomingByDelegateId(principal.getId());

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("max_delegates", UserDelegationDao.MAX_DELEGATES_PER_PRINCIPAL)
                .add("is_admin", hasBaseFunction(BaseFunction.ADMIN))
                .add("is_delegating", isCurrentRequestDelegating())
                .add("self_manage_enabled", ConfigUtil.canUserSelfManageDelegation())
                .add("outgoing", buildDelegationArray(outgoing, now))
                .add("incoming", buildDelegationArray(incoming, now));
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Returns only currently active incoming delegations that the authenticated user can switch into right now.
     */
    @GET
    @Path("available")
    public Response available() {
        if (!authenticate() || principal.isGuest() || Constants.GUEST_USER_ID.equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }

        JsonArrayBuilder arr = Json.createArrayBuilder();
        if (!isCurrentRequestDelegating()
                && !isCurrentRequestImpersonating()
                && !isApiKeyAuth()
                && !hasBaseFunction(BaseFunction.ADMIN)) {
            UserDelegationDao dao = new UserDelegationDao();
            UserDao userDao = new UserDao();
            Date now = new Date();
            for (UserDelegationDto dto : dao.findIncomingByDelegateId(principal.getId())) {
                if (!dto.isFullScope() || !dto.isActiveNow(now)) {
                    continue;
                }
                User principalUser = userDao.getById(dto.getPrincipalUserId());
                if (principalUser == null || principalUser.getDeleteDate() != null || principalUser.getDisableDate() != null
                        || Constants.GUEST_USER_ID.equals(principalUser.getId()) || isUserAdmin(principalUser)) {
                    continue;
                }
                arr.add(toJson(dto, now));
            }
        }

        return Response.ok().entity(Json.createObjectBuilder()
                .add("delegations", arr)
                .build()).build();
    }

    /**
     * Lists minimal metadata (id, name, category) of all active workflow route models
     * so principals and admins can configure workflow-scoped delegations regardless of launch ACLs.
     */
    @GET
    @Path("route_models")
    public Response listSelectableRouteModels() {
        if (!authenticate() || principal.isGuest() || Constants.GUEST_USER_ID.equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }
        List<RouteModel> activeModels = new RouteModelDao().findAll();
        activeModels.sort(java.util.Comparator
                .comparing((RouteModel m) -> Strings.nullToEmpty(m.getCategory()), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(m -> Strings.nullToEmpty(m.getName()), String.CASE_INSENSITIVE_ORDER));
        JsonArrayBuilder arr = Json.createArrayBuilder();
        for (RouteModel rm : activeModels) {
            arr.add(Json.createObjectBuilder()
                    .add("id", rm.getId())
                    .add("name", Strings.nullToEmpty(rm.getName()))
                    .add("category", Strings.nullToEmpty(rm.getCategory())));
        }
        return Response.ok().entity(Json.createObjectBuilder()
                .add("route_models", arr)
                .build()).build();
    }

    /**
     * ADMIN-only: lists outgoing delegations configured for a specific non-admin user.
     */
    @GET
    @Path("user/{username: [a-zA-Z0-9_@.-]+}")
    public Response listForUser(@PathParam("username") String username) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        checkNotDelegating();

        User target = new UserDao().getActiveByUsername(username);
        if (target == null) {
            throw new NotFoundException();
        }
        if (Constants.GUEST_USER_ID.equals(target.getId()) || isUserAdmin(target)) {
            throw new ClientException("DelegationNotAllowed", "Administrators and guest accounts cannot have delegates");
        }

        Date now = new Date();
        List<UserDelegationDto> outgoing = new UserDelegationDao().findOutgoingByPrincipalId(target.getId());
        return Response.ok().entity(Json.createObjectBuilder()
                .add("max_delegates", UserDelegationDao.MAX_DELEGATES_PER_PRINCIPAL)
                .add("principal_username", target.getUsername())
                .add("delegations", buildDelegationArray(outgoing, now))
                .build()).build();
    }

    /**
     * ADMIN-only: lists all delegations across the entire system for global overview and management.
     */
    @GET
    @Path("admin/all")
    public Response listAllForAdmin() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        checkNotDelegating();
        checkNotImpersonating();

        Date now = new Date();
        List<UserDelegationDto> all = new UserDelegationDao().findAll();
        int expiredCount = 0;
        for (UserDelegationDto dto : all) {
            if ("EXPIRED".equals(dto.computeStatus(now))) {
                expiredCount++;
            }
        }
        return Response.ok().entity(Json.createObjectBuilder()
                .add("max_delegates", UserDelegationDao.MAX_DELEGATES_PER_PRINCIPAL)
                .add("expired_count", expiredCount)
                .add("self_manage_enabled", ConfigUtil.canUserSelfManageDelegation())
                .add("delegations", buildDelegationArray(all, now))
                .build()).build();
    }

    /**
     * ADMIN-only: batch disable, batch delete, or purge all EXPIRED delegations across the system.
     */
    @POST
    @Path("admin/batch")
    public Response adminBatchAction(
            @FormParam("action") String action,
            @FormParam("id") List<String> ids) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        checkNotDelegating();
        checkNotImpersonating();
        checkNotApiKeyForSensitiveAction();

        ValidationUtil.validateRequired(action, "action");
        String normalizedAction = action.trim().toUpperCase(java.util.Locale.ROOT);
        UserDelegationDao dao = new UserDelegationDao();
        AuthenticationTokenDao tokenDao = new AuthenticationTokenDao();
        UserDao userDao = new UserDao();
        String actorId = resolveAuditActorId();
        int affected = 0;

        if ("PURGE_EXPIRED".equals(normalizedAction)) {
            Date now = new Date();
            List<UserDelegation> expiredList = dao.findExpiredEnabled(now);
            for (UserDelegation item : expiredList) {
                tokenDao.deleteDelegationTokensForPair(item.getPrincipalUserId(), item.getDelegateUserId());
                dao.delete(item.getId());
                User principalUser = userDao.getById(item.getPrincipalUserId());
                User delegateUser = userDao.getById(item.getDelegateUserId());
                if (principalUser != null) {
                    AuditLogUtil.create(principalUser, AuditLogType.UPDATE, actorId,
                            "Delegation deleted (expired purge): " + principalUser.getUsername() + " -> "
                                    + (delegateUser != null ? delegateUser.getUsername() : item.getDelegateUserId()));
                }
                affected++;
            }
        } else if ("DISABLE".equals(normalizedAction) || "DELETE".equals(normalizedAction)) {
            if (ids == null || ids.isEmpty()) {
                throw new ClientException("ValidationError", "At least one delegation id is required");
            }
            java.util.Set<String> uniqueIds = new java.util.LinkedHashSet<>();
            for (String rawId : ids) {
                if (rawId != null && !rawId.trim().isEmpty()) {
                    uniqueIds.add(rawId.trim());
                }
            }
            for (String id : uniqueIds) {
                UserDelegation existing = dao.getById(id);
                if (existing == null) {
                    continue;
                }
                User principalUser = userDao.getById(existing.getPrincipalUserId());
                User delegateUser = userDao.getById(existing.getDelegateUserId());
                String delegateName = delegateUser != null ? delegateUser.getUsername() : existing.getDelegateUserId();
                if ("DISABLE".equals(normalizedAction)) {
                    if (existing.isEnabled()) {
                        existing.setEnabled(false);
                        dao.update(existing);
                        tokenDao.deleteDelegationTokensForPair(existing.getPrincipalUserId(), existing.getDelegateUserId());
                        if (principalUser != null) {
                            AuditLogUtil.create(principalUser, AuditLogType.UPDATE, actorId,
                                    "Delegation updated: " + principalUser.getUsername() + " -> " + delegateName
                                            + " (enabled=false)");
                        }
                        affected++;
                    }
                } else {
                    tokenDao.deleteDelegationTokensForPair(existing.getPrincipalUserId(), existing.getDelegateUserId());
                    dao.delete(existing.getId());
                    if (principalUser != null) {
                        AuditLogUtil.create(principalUser, AuditLogType.UPDATE, actorId,
                                "Delegation deleted: " + principalUser.getUsername() + " -> " + delegateName);
                    }
                    affected++;
                }
            }
        } else {
            throw new ClientException("ValidationError", "Unsupported batch action: " + action);
        }

        return Response.ok().entity(Json.createObjectBuilder()
                .add("status", "ok")
                .add("affected_count", affected)
                .build()).build();
    }

    /**
     * Batch creates delegations for one principal and multiple delegate usernames (all-or-nothing cap check).
     */
    @POST
    @Path("batch")
    public Response batchCreate(
            @FormParam("principal_username") String principalUsername,
            @FormParam("delegate_username") List<String> delegateUsernames,
            @FormParam("enabled") Boolean enabledParam,
            @FormParam("scope") String scopeParam,
            @FormParam("route_model_id") List<String> routeModelIds,
            @FormParam("start_date") String startDateStr,
            @FormParam("end_date") String endDateStr,
            @FormParam("note") String note) {
        if (!authenticate() || principal.isGuest() || Constants.GUEST_USER_ID.equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }
        checkNotDelegating();
        checkNotApiKeyForSensitiveAction();
        checkCanManageDelegation();

        if (delegateUsernames == null || delegateUsernames.isEmpty()) {
            throw new ClientException("ValidationError", "At least one delegate_username is required");
        }
        String scope = parseAndValidateScope(scopeParam);
        List<String> validatedModelIds = validateScopeRouteModels(scope, routeModelIds);
        note = ValidationUtil.validateLength(note, "note", 0, 200, true);
        Date startDate = ValidationUtil.validateDate(startDateStr, "start_date", true);
        Date endDate = ValidationUtil.validateDate(endDateStr, "end_date", true);
        if (startDate != null && endDate != null && !startDate.before(endDate)) {
            throw new ClientException("ValidationError", "start_date must be before end_date");
        }

        UserDao userDao = new UserDao();
        User principalUser;
        if (!Strings.isNullOrEmpty(principalUsername) && !principalUsername.trim().equalsIgnoreCase(principal.getName())) {
            checkBaseFunction(BaseFunction.ADMIN);
            principalUser = userDao.getActiveByUsername(principalUsername.trim());
            if (principalUser == null || principalUser.getDisableDate() != null) {
                throw new ClientException("UserNotFound", "Principal user not found or disabled");
            }
        } else {
            principalUser = userDao.getById(principal.getId());
            if (principalUser == null || principalUser.getDeleteDate() != null || principalUser.getDisableDate() != null) {
                throw new ForbiddenClientException();
            }
        }
        if (Constants.GUEST_USER_ID.equals(principalUser.getId()) || isUserAdmin(principalUser)) {
            throw new ClientException("DelegationNotAllowed", "Administrators and guest accounts cannot participate in delegation");
        }

        java.util.Set<String> uniqueNames = new java.util.LinkedHashSet<>();
        for (String raw : delegateUsernames) {
            if (raw != null && !raw.trim().isEmpty()) {
                uniqueNames.add(raw.trim());
            }
        }
        if (uniqueNames.isEmpty()) {
            throw new ClientException("ValidationError", "At least one delegate_username is required");
        }

        UserDelegationDao dao = new UserDelegationDao();
        java.util.List<User> toCreate = new java.util.ArrayList<>();
        int skippedCount = 0;
        for (String dUsername : uniqueNames) {
            User delegateUser = userDao.getActiveByUsername(dUsername);
            if (delegateUser == null || delegateUser.getDisableDate() != null) {
                throw new ClientException("UserNotFound", "Delegate user not found or disabled: " + dUsername);
            }
            if (Constants.GUEST_USER_ID.equals(delegateUser.getId()) || isUserAdmin(delegateUser)) {
                throw new ClientException("DelegationNotAllowed", "Administrators and guest accounts cannot be assigned as delegates");
            }
            if (principalUser.getId().equals(delegateUser.getId())) {
                throw new ClientException("DelegationNotAllowed", "Cannot assign yourself as your own delegate");
            }
            if (dao.findByPair(principalUser.getId(), delegateUser.getId()) != null) {
                skippedCount++;
                continue;
            }
            toCreate.add(delegateUser);
        }

        // All-or-nothing 10-delegate cap validation before writing any row
        long existingCount = dao.countByPrincipalId(principalUser.getId());
        if (existingCount + toCreate.size() > UserDelegationDao.MAX_DELEGATES_PER_PRINCIPAL) {
            long remaining = Math.max(0L, UserDelegationDao.MAX_DELEGATES_PER_PRINCIPAL - existingCount);
            throw new ClientException("DelegationLimitReached",
                    "Maximum number of delegates reached (" + UserDelegationDao.MAX_DELEGATES_PER_PRINCIPAL
                            + ", remaining slots: " + remaining + ")");
        }

        boolean enabled = enabledParam == null || enabledParam;
        String actorId = resolveAuditActorId();
        JsonArrayBuilder idsArr = Json.createArrayBuilder();
        for (User delegateUser : toCreate) {
            UserDelegation entity = new UserDelegation()
                    .setPrincipalUserId(principalUser.getId())
                    .setDelegateUserId(delegateUser.getId())
                    .setEnabled(enabled)
                    .setScope(scope)
                    .setStartDate(startDate)
                    .setEndDate(endDate)
                    .setNote(StringUtils.stripToNull(note))
                    .setCreatedBy(actorId);
            String id = dao.create(entity);
            if (UserDelegation.SCOPE_WORKFLOW.equals(scope)) {
                dao.replaceRouteModels(id, validatedModelIds);
            }
            idsArr.add(id);
            AuditLogUtil.create(principalUser, AuditLogType.UPDATE, actorId,
                    "Delegation created: " + principalUser.getUsername() + " -> " + delegateUser.getUsername()
                            + " (enabled=" + enabled + ", scope=" + scope
                            + (UserDelegation.SCOPE_WORKFLOW.equals(scope) ? ", models=" + validatedModelIds.size() : "") + ")");
        }

        return Response.ok().entity(Json.createObjectBuilder()
                .add("created_count", toCreate.size())
                .add("skipped_count", skippedCount)
                .add("ids", idsArr)
                .build()).build();
    }

    /**
     * Creates a new user delegation (self or ADMIN on behalf of a non-admin user).
     */
    @POST
    public Response create(
            @FormParam("principal_username") String principalUsername,
            @FormParam("delegate_username") String delegateUsername,
            @FormParam("enabled") Boolean enabledParam,
            @FormParam("scope") String scopeParam,
            @FormParam("route_model_id") List<String> routeModelIds,
            @FormParam("start_date") String startDateStr,
            @FormParam("end_date") String endDateStr,
            @FormParam("note") String note) {
        if (!authenticate() || principal.isGuest() || Constants.GUEST_USER_ID.equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }
        checkNotDelegating();
        checkNotApiKeyForSensitiveAction();
        checkCanManageDelegation();

        ValidationUtil.validateRequired(delegateUsername, "delegate_username");
        String scope = parseAndValidateScope(scopeParam);
        List<String> validatedModelIds = validateScopeRouteModels(scope, routeModelIds);
        note = ValidationUtil.validateLength(note, "note", 0, 200, true);
        Date startDate = ValidationUtil.validateDate(startDateStr, "start_date", true);
        Date endDate = ValidationUtil.validateDate(endDateStr, "end_date", true);
        if (startDate != null && endDate != null && !startDate.before(endDate)) {
            throw new ClientException("ValidationError", "start_date must be before end_date");
        }

        UserDao userDao = new UserDao();
        User principalUser;
        if (!Strings.isNullOrEmpty(principalUsername) && !principalUsername.trim().equalsIgnoreCase(principal.getName())) {
            checkBaseFunction(BaseFunction.ADMIN);
            principalUser = userDao.getActiveByUsername(principalUsername.trim());
            if (principalUser == null || principalUser.getDisableDate() != null) {
                throw new ClientException("UserNotFound", "Principal user not found or disabled");
            }
        } else {
            principalUser = userDao.getById(principal.getId());
            if (principalUser == null || principalUser.getDeleteDate() != null || principalUser.getDisableDate() != null) {
                throw new ForbiddenClientException();
            }
        }

        // Strict role isolation: ADMIN and guest cannot be principal
        if (Constants.GUEST_USER_ID.equals(principalUser.getId()) || isUserAdmin(principalUser)) {
            throw new ClientException("DelegationNotAllowed", "Administrators and guest accounts cannot participate in delegation");
        }

        User delegateUser = userDao.getActiveByUsername(delegateUsername.trim());
        if (delegateUser == null || delegateUser.getDisableDate() != null) {
            throw new ClientException("UserNotFound", "Delegate user not found or disabled");
        }
        if (Constants.GUEST_USER_ID.equals(delegateUser.getId()) || isUserAdmin(delegateUser)) {
            throw new ClientException("DelegationNotAllowed", "Administrators and guest accounts cannot be assigned as delegates");
        }
        if (principalUser.getId().equals(delegateUser.getId())) {
            throw new ClientException("DelegationNotAllowed", "Cannot assign yourself as your own delegate");
        }

        UserDelegationDao dao = new UserDelegationDao();
        if (dao.findByPair(principalUser.getId(), delegateUser.getId()) != null) {
            throw new ClientException("DelegationAlreadyExists", "A delegation for this delegate already exists");
        }
        if (dao.countByPrincipalId(principalUser.getId()) >= UserDelegationDao.MAX_DELEGATES_PER_PRINCIPAL) {
            throw new ClientException("DelegationLimitReached",
                    "Maximum number of delegates reached (" + UserDelegationDao.MAX_DELEGATES_PER_PRINCIPAL + ")");
        }

        boolean enabled = enabledParam == null || enabledParam;
        String actorId = resolveAuditActorId();
        UserDelegation entity = new UserDelegation()
                .setPrincipalUserId(principalUser.getId())
                .setDelegateUserId(delegateUser.getId())
                .setEnabled(enabled)
                .setScope(scope)
                .setStartDate(startDate)
                .setEndDate(endDate)
                .setNote(StringUtils.stripToNull(note))
                .setCreatedBy(actorId);
        String id = dao.create(entity);
        if (UserDelegation.SCOPE_WORKFLOW.equals(scope)) {
            dao.replaceRouteModels(id, validatedModelIds);
        }

        AuditLogUtil.create(principalUser, AuditLogType.UPDATE, actorId,
                "Delegation created: " + principalUser.getUsername() + " -> " + delegateUser.getUsername()
                        + " (enabled=" + enabled + ", scope=" + scope
                        + (UserDelegation.SCOPE_WORKFLOW.equals(scope) ? ", models=" + validatedModelIds.size() : "") + ")");

        return Response.ok().entity(Json.createObjectBuilder()
                .add("id", id)
                .add("scope", scope)
                .add("status", entity.computeStatus(new Date()))
                .build()).build();
    }

    /**
     * Updates an existing delegation's enabled toggle, scope, workflow route models, validity window, and note.
     */
    @POST
    @Path("{id: [a-z0-9\\-]+}")
    public Response update(
            @PathParam("id") String id,
            @FormParam("enabled") Boolean enabledParam,
            @FormParam("scope") String scopeParam,
            @FormParam("route_model_id") List<String> routeModelIds,
            @FormParam("route_models_submitted") Boolean routeModelsSubmitted,
            @FormParam("start_date") String startDateStr,
            @FormParam("end_date") String endDateStr,
            @FormParam("note") String note) {
        if (!authenticate() || principal.isGuest()) {
            throw new ForbiddenClientException();
        }
        checkNotDelegating();
        checkNotApiKeyForSensitiveAction();
        checkCanManageDelegation();

        UserDelegationDao dao = new UserDelegationDao();
        UserDelegation existing = dao.getById(id);
        if (existing == null) {
            throw new NotFoundException();
        }
        boolean isOwner = existing.getPrincipalUserId().equals(principal.getId());
        if (!isOwner && !hasBaseFunction(BaseFunction.ADMIN)) {
            throw new ForbiddenClientException();
        }

        String previousScope = existing.getScope();
        String targetScope = !Strings.isNullOrEmpty(scopeParam) ? parseAndValidateScope(scopeParam) : previousScope;
        boolean hasModelsInput = Boolean.TRUE.equals(routeModelsSubmitted)
                || (routeModelIds != null && !routeModelIds.isEmpty())
                || !targetScope.equals(previousScope);

        List<String> validatedModelIds = null;
        if (UserDelegation.SCOPE_WORKFLOW.equals(targetScope)) {
            if (hasModelsInput) {
                // On edit, automatically discard any soft-deleted route model IDs and require >= 1 active model
                validatedModelIds = validateScopeRouteModelsOnUpdate(routeModelIds);
            }
        }

        if (enabledParam != null) {
            existing.setEnabled(enabledParam);
        }
        existing.setScope(targetScope);
        if (startDateStr != null) {
            existing.setStartDate(startDateStr.trim().isEmpty()
                    ? null : ValidationUtil.validateDate(startDateStr, "start_date", true));
        }
        if (endDateStr != null) {
            existing.setEndDate(endDateStr.trim().isEmpty()
                    ? null : ValidationUtil.validateDate(endDateStr, "end_date", true));
        }
        if (existing.getStartDate() != null && existing.getEndDate() != null
                && !existing.getStartDate().before(existing.getEndDate())) {
            throw new ClientException("ValidationError", "start_date must be before end_date");
        }
        if (note != null) {
            note = ValidationUtil.validateLength(note, "note", 0, 200, true);
            existing.setNote(StringUtils.stripToNull(note));
        }

        dao.update(existing);
        if (UserDelegation.SCOPE_ALL.equals(targetScope)) {
            dao.deleteRouteModels(existing.getId());
        } else if (validatedModelIds != null) {
            dao.replaceRouteModels(existing.getId(), validatedModelIds);
        }

        Date now = new Date();
        if (!existing.isEffectiveAt(now) || !existing.isFullScope()) {
            new AuthenticationTokenDao().deleteDelegationTokensForPair(
                    existing.getPrincipalUserId(), existing.getDelegateUserId());
        }

        UserDao userDao = new UserDao();
        User principalUser = userDao.getById(existing.getPrincipalUserId());
        User delegateUser = userDao.getById(existing.getDelegateUserId());
        if (principalUser != null) {
            AuditLogUtil.create(principalUser, AuditLogType.UPDATE, resolveAuditActorId(),
                    "Delegation updated: " + principalUser.getUsername() + " -> "
                            + (delegateUser != null ? delegateUser.getUsername() : existing.getDelegateUserId())
                            + " (enabled=" + existing.isEnabled() + ", scope=" + existing.getScope() + ")");
        }

        return Response.ok().entity(Json.createObjectBuilder()
                .add("id", existing.getId())
                .add("scope", existing.getScope())
                .add("status", existing.computeStatus(now))
                .build()).build();
    }

    /**
     * Deletes a delegation record and immediately revokes any active delegation tokens for that pair.
     */
    @DELETE
    @Path("{id: [a-z0-9\\-]+}")
    public Response delete(@PathParam("id") String id) {
        if (!authenticate() || principal.isGuest()) {
            throw new ForbiddenClientException();
        }
        checkNotDelegating();
        checkNotApiKeyForSensitiveAction();
        checkCanManageDelegation();

        UserDelegationDao dao = new UserDelegationDao();
        UserDelegation existing = dao.getById(id);
        if (existing == null) {
            throw new NotFoundException();
        }
        boolean isOwner = existing.getPrincipalUserId().equals(principal.getId());
        if (!isOwner && !hasBaseFunction(BaseFunction.ADMIN)) {
            throw new ForbiddenClientException();
        }

        new AuthenticationTokenDao().deleteDelegationTokensForPair(
                existing.getPrincipalUserId(), existing.getDelegateUserId());
        dao.delete(id);

        UserDao userDao = new UserDao();
        User principalUser = userDao.getById(existing.getPrincipalUserId());
        User delegateUser = userDao.getById(existing.getDelegateUserId());
        if (principalUser != null) {
            AuditLogUtil.create(principalUser, AuditLogType.UPDATE, resolveAuditActorId(),
                    "Delegation deleted: " + principalUser.getUsername() + " -> "
                            + (delegateUser != null ? delegateUser.getUsername() : existing.getDelegateUserId()));
        }

        return Response.ok().entity(Json.createObjectBuilder().add("status", "ok").build()).build();
    }

    /**
     * Switches the authenticated delegate into an explicit Act-As delegation session for an active principal.
     */
    @POST
    @Path("switch")
    public Response switchToPrincipal(@FormParam("principal_username") String principalUsername) {
        if (!authenticate() || principal.isGuest() || Constants.GUEST_USER_ID.equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }
        checkNotApiKeyForSensitiveAction();

        if (isCurrentRequestDelegating()) {
            throw new ClientException("AlreadyDelegating", "Cannot switch to another principal while already acting as a delegate");
        }
        if (isCurrentRequestImpersonating()) {
            throw new ClientException("AlreadyImpersonating", "Cannot switch delegation while impersonating another user");
        }
        if (hasBaseFunction(BaseFunction.ADMIN)) {
            throw new ClientException("DelegationNotAllowed", "Administrators cannot participate in user delegation");
        }

        ValidationUtil.validateRequired(principalUsername, "principal_username");

        UserDao userDao = new UserDao();
        User delegateActor = userDao.getById(principal.getId());
        User principalUser = userDao.getActiveByUsername(principalUsername.trim());
        if (delegateActor == null || delegateActor.getDeleteDate() != null || delegateActor.getDisableDate() != null) {
            throw new ForbiddenClientException();
        }
        if (principalUser == null || principalUser.getDisableDate() != null) {
            throw new ClientException("UserNotFound", "Principal user not found or disabled");
        }
        if (Constants.GUEST_USER_ID.equals(principalUser.getId()) || isUserAdmin(principalUser)) {
            throw new ClientException("DelegationNotAllowed", "Administrators and guest accounts cannot be delegated");
        }

        UserDelegation delegation = new UserDelegationDao().findByPair(principalUser.getId(), delegateActor.getId());
        Date now = new Date();
        if (delegation == null || !delegation.isEffectiveAt(now)) {
            throw new ForbiddenClientException();
        }
        if (!delegation.isFullScope()) {
            throw new WebApplicationException(
                    Response.status(Response.Status.FORBIDDEN)
                            .entity(Json.createObjectBuilder()
                                    .add("type", "DelegationScopeNotSwitchable")
                                    .add("message", "Workflow-scoped delegations cannot switch accounts; approve directly in Workflow Center")
                                    .build())
                            .build());
        }

        String ip = request.getHeader("x-forwarded-for");
        if (Strings.isNullOrEmpty(ip)) {
            ip = request.getRemoteAddr();
        }

        AuthenticationTokenDao tokenDao = new AuthenticationTokenDao();
        AuthenticationToken delegationToken = new AuthenticationToken()
                .setUserId(principalUser.getId())
                .setDelegateUserId(delegateActor.getId())
                .setLongLasted(false)
                .setIp(StringUtils.abbreviate(ip, 45))
                .setUserAgent(StringUtils.abbreviate(request.getHeader("user-agent"), 1000));
        String token = tokenDao.create(delegationToken);

        AuditLogUtil.create(principalUser, AuditLogType.UPDATE, delegateActor.getId(),
                "Delegation start: " + delegateActor.getUsername() + " -> " + principalUser.getUsername());

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok")
                .add("username", principalUser.getUsername())
                .add("name", JsonUtil.nullable(principalUser.getName()));
        if (delegation.getEndDate() != null) {
            response.add("delegation_end_date", delegation.getEndDate().getTime());
        } else {
            response.addNull("delegation_end_date");
        }
        NewCookie cookie = new NewCookie(TokenBasedSecurityFilter.COOKIE_NAME, token, "/", null, null, -1, false);
        return Response.ok().entity(response.build()).cookie(cookie).build();
    }

    /**
     * Reverts an active delegation session back to the real delegate actor's own session.
     */
    @POST
    @Path("revert")
    public Response revertDelegation() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        String currentTokenId = extractCookieToken();
        AuthenticationTokenDao tokenDao = new AuthenticationTokenDao();
        AuthenticationToken currentToken = !Strings.isNullOrEmpty(currentTokenId) ? tokenDao.get(currentTokenId) : null;
        if (currentToken == null || Strings.isNullOrEmpty(currentToken.getDelegateUserId())) {
            throw new ClientException("NotDelegating", "Current session is not a delegation session");
        }

        UserDao userDao = new UserDao();
        User delegateActor = userDao.getById(currentToken.getDelegateUserId());
        User principalUser = userDao.getById(principal.getId());

        try {
            tokenDao.delete(currentToken.getId());
        } catch (Exception ignored) {
        }

        if (delegateActor == null || delegateActor.getDeleteDate() != null || delegateActor.getDisableDate() != null) {
            throw new ForbiddenClientException();
        }

        String ip = request.getHeader("x-forwarded-for");
        if (Strings.isNullOrEmpty(ip)) {
            ip = request.getRemoteAddr();
        }
        AuthenticationToken restoredToken = new AuthenticationToken()
                .setUserId(delegateActor.getId())
                .setLongLasted(false)
                .setIp(StringUtils.abbreviate(ip, 45))
                .setUserAgent(StringUtils.abbreviate(request.getHeader("user-agent"), 1000));
        String newToken = tokenDao.create(restoredToken);

        if (principalUser != null) {
            AuditLogUtil.create(principalUser, AuditLogType.UPDATE, delegateActor.getId(),
                    "Delegation end: " + delegateActor.getUsername() + " <- " + principalUser.getUsername());
        }

        NewCookie cookie = new NewCookie(TokenBasedSecurityFilter.COOKIE_NAME, newToken, "/", null, null, -1, false);
        return Response.ok().entity(Json.createObjectBuilder()
                .add("status", "ok")
                .add("username", delegateActor.getUsername())
                .add("name", JsonUtil.nullable(delegateActor.getName()))
                .build()).cookie(cookie).build();
    }

    private String extractCookieToken() {
        if (request == null || request.getCookies() == null) {
            return null;
        }
        for (Cookie c : request.getCookies()) {
            if (TokenBasedSecurityFilter.COOKIE_NAME.equals(c.getName()) && !Strings.isNullOrEmpty(c.getValue())) {
                return c.getValue();
            }
        }
        return null;
    }

    private boolean isUserAdmin(User user) {
        if (user == null) {
            return false;
        }
        Set<String> roleIds = new HashSet<>();
        if (user.getRoleId() != null) {
            roleIds.add(user.getRoleId());
        }
        List<GroupDto> groups = new GroupDao().findByCriteria(
                new GroupCriteria().setUserId(user.getId()).setRecursive(true), null);
        for (GroupDto g : groups) {
            if (g.getRoleId() != null) {
                roleIds.add(g.getRoleId());
            }
        }
        Set<String> baseFunctions = new RoleBaseFunctionDao().findByRoleId(roleIds);
        return baseFunctions != null && baseFunctions.contains(BaseFunction.ADMIN.name());
    }

    private JsonArrayBuilder buildDelegationArray(List<UserDelegationDto> list, Date now) {
        JsonArrayBuilder arr = Json.createArrayBuilder();
        for (UserDelegationDto dto : list) {
            arr.add(toJson(dto, now));
        }
        return arr;
    }

    private JsonObjectBuilder toJson(UserDelegationDto dto, Date now) {
        JsonArrayBuilder modelsArr = Json.createArrayBuilder();
        JsonArrayBuilder modelIdsArr = Json.createArrayBuilder();
        for (UserDelegationDto.RouteModelRef ref : dto.getRouteModels()) {
            modelIdsArr.add(ref.getId());
            modelsArr.add(Json.createObjectBuilder()
                    .add("id", ref.getId())
                    .add("name", Strings.nullToEmpty(ref.getName()))
                    .add("category", Strings.nullToEmpty(ref.getCategory()))
                    .add("deleted", ref.isDeleted()));
        }
        JsonObjectBuilder b = Json.createObjectBuilder()
                .add("id", dto.getId())
                .add("principal_username", dto.getPrincipalUsername())
                .add("principal_name", JsonUtil.nullable(dto.getPrincipalName()))
                .add("principal_active", dto.isPrincipalActive())
                .add("delegate_username", dto.getDelegateUsername())
                .add("delegate_name", JsonUtil.nullable(dto.getDelegateName()))
                .add("delegate_active", dto.isDelegateActive())
                .add("enabled", dto.isEnabled())
                .add("scope", dto.getScope())
                .add("route_model_ids", modelIdsArr)
                .add("route_models", modelsArr)
                .add("active_route_model_count", dto.getActiveRouteModelCount())
                .add("status", dto.computeStatus(now))
                .add("active_now", dto.isActiveNow(now))
                .add("note", JsonUtil.nullable(dto.getNote()))
                .add("create_date", dto.getCreateTimestamp() != null ? dto.getCreateTimestamp() : 0L)
                .add("update_date", dto.getUpdateTimestamp() != null ? dto.getUpdateTimestamp() : 0L);
        if (dto.getStartTimestamp() != null) {
            b.add("start_date", dto.getStartTimestamp());
        } else {
            b.addNull("start_date");
        }
        if (dto.getEndTimestamp() != null) {
            b.add("end_date", dto.getEndTimestamp());
        } else {
            b.addNull("end_date");
        }
        return b;
    }

    private String parseAndValidateScope(String rawScope) {
        if (rawScope == null || rawScope.trim().isEmpty()) {
            return UserDelegation.SCOPE_ALL;
        }
        String upper = rawScope.trim().toUpperCase(java.util.Locale.ROOT);
        if (!UserDelegation.SCOPE_ALL.equals(upper) && !UserDelegation.SCOPE_WORKFLOW.equals(upper)) {
            throw new ClientException("ValidationError", "Unsupported delegation scope");
        }
        return upper;
    }

    private List<String> validateScopeRouteModels(String scope, List<String> rawIds) {
        if (!UserDelegation.SCOPE_WORKFLOW.equals(scope)) {
            return java.util.Collections.emptyList();
        }
        Set<String> uniqueIds = collectTrimmedIds(rawIds);
        if (uniqueIds.isEmpty()) {
            throw new ClientException("ValidationError", "At least one active workflow template is required for WORKFLOW scope");
        }
        RouteModelDao rmDao = new RouteModelDao();
        List<String> valid = new java.util.ArrayList<>(uniqueIds.size());
        for (String modelId : uniqueIds) {
            RouteModel rm = rmDao.getActiveById(modelId);
            if (rm == null) {
                throw new ClientException("ValidationError", "Workflow template not found or deleted");
            }
            valid.add(rm.getId());
        }
        return valid;
    }

    private List<String> validateScopeRouteModelsOnUpdate(List<String> rawIds) {
        Set<String> uniqueIds = collectTrimmedIds(rawIds);
        RouteModelDao rmDao = new RouteModelDao();
        List<String> activeValid = new java.util.ArrayList<>();
        for (String modelId : uniqueIds) {
            RouteModel active = rmDao.getActiveById(modelId);
            if (active != null) {
                activeValid.add(active.getId());
            } else {
                // Allow previously soft-deleted models to be dropped automatically on edit,
                // but reject completely fabricated non-existent IDs.
                RouteModel any = com.sismics.util.context.ThreadLocalContext.get().getEntityManager()
                        .find(RouteModel.class, modelId);
                if (any == null) {
                    throw new ClientException("ValidationError", "Workflow template not found");
                }
            }
        }
        if (activeValid.isEmpty()) {
            throw new ClientException("ValidationError", "At least one active workflow template is required for WORKFLOW scope");
        }
        return activeValid;
    }

    private static Set<String> collectTrimmedIds(List<String> rawIds) {
        Set<String> set = new java.util.LinkedHashSet<>();
        if (rawIds == null) {
            return set;
        }
        for (String raw : rawIds) {
            if (raw == null) {
                continue;
            }
            for (String part : raw.split(",")) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty()) {
                    set.add(trimmed);
                }
            }
        }
        return set;
    }

    /**
     * Resolves the real actor user ID for audit logs and createdBy:
     * uses the impersonator admin ID when operating under Admin Impersonation, otherwise principal.getId().
     */
    private String resolveAuditActorId() {
        String impersonatorId = getImpersonatorUserId();
        return !Strings.isNullOrEmpty(impersonatorId) ? impersonatorId : principal.getId();
    }

    /**
     * Enforces the global USER_DELEGATION_SELF_MANAGE toggle for standard users.
     * Administrators (both direct and impersonating) are always allowed to manage delegations.
     */
    private void checkCanManageDelegation() {
        if (hasBaseFunction(BaseFunction.ADMIN) || isCurrentRequestImpersonating()) {
            return;
        }
        if (!ConfigUtil.canUserSelfManageDelegation()) {
            throw new WebApplicationException(
                    Response.status(Response.Status.FORBIDDEN)
                            .entity(Json.createObjectBuilder()
                                    .add("type", "DelegationSelfManageDisabled")
                                    .add("message", "Self-management of user delegations is disabled by the administrator")
                                    .build())
                            .build());
        }
    }
}

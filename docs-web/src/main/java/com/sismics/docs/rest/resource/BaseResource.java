package com.sismics.docs.rest.resource;

import com.google.common.base.Strings;
import com.google.common.collect.Lists;
import com.sismics.docs.core.dao.ShareDao;
import com.sismics.docs.core.model.jpa.Share;
import com.sismics.docs.rest.constant.BaseFunction;
import com.sismics.rest.exception.ForbiddenClientException;
import com.sismics.security.IPrincipal;
import com.sismics.security.UserPrincipal;
import com.sismics.util.filter.SecurityFilter;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;

import java.security.Principal;
import java.util.List;
import java.util.Set;

/**
 * Base class of REST resources.
 * 
 * @author jtremeaux
 */
@Consumes(MediaType.APPLICATION_FORM_URLENCODED)
@Produces(MediaType.APPLICATION_JSON)
public abstract class BaseResource {
    /**
     * @apiDefine admin Admin
     * Only the admin user can access this resource
     */

    /**
     * @apiDefine user Authenticated user
     * All authenticated users can access this resource
     */

    /**
     * @apiDefine none Anonymous user
     * This resource can be accessed anonymously
     */

    /**
     * @apiDefine server Server error
     */

    /**
     * @apiDefine client Client error
     */

    /**
     * Injects the HTTP request.
     */
    @Context
    protected HttpServletRequest request;
    
    /**
     * Application key.
     */
    @QueryParam("app_key")
    protected String appKey;
    
    /**
     * Principal of the authenticated user.
     */
    protected IPrincipal principal;

    /**
     * This method is used to check if the user is authenticated.
     * 
     * @return True if the user is authenticated and not anonymous
     */
    protected boolean authenticate() {
        Principal principal = (Principal) request.getAttribute(SecurityFilter.PRINCIPAL_ATTRIBUTE);
        if (principal instanceof IPrincipal) {
            this.principal = (IPrincipal) principal;
            return !this.principal.isAnonymous();
        } else {
            return false;
        }
    }
    
    /**
     * Checks if the user has a base function. Throw an exception if the check fails.
     * 
     * @param baseFunction Base function to check
     */
    void checkBaseFunction(BaseFunction baseFunction) {
        if (!hasBaseFunction(baseFunction)) {
            throw new ForbiddenClientException();
        }
    }
    
    /**
     * Checks if the user has a base function.
     * 
     * @param baseFunction Base function to check
     * @return True if the user has the base function
     */
    boolean hasBaseFunction(BaseFunction baseFunction) {
        if (!(principal instanceof UserPrincipal)) {
            return false;
        }
        Set<String> baseFunctionSet = ((UserPrincipal) principal).getBaseFunctionSet();
        return baseFunctionSet != null && baseFunctionSet.contains(baseFunction.name());
    }

    /**
     * Checks whether the current user is an administrator or belongs to the administrators / tag_editor group
     * (recursively), granting full shared tag management privileges.
     */
    protected boolean canManageTags() {
        if (principal == null || principal.isAnonymous() || principal.isGuest()) {
            return false;
        }
        if (hasBaseFunction(BaseFunction.ADMIN)) {
            return true;
        }
        com.sismics.docs.core.dao.GroupDao groupDao = new com.sismics.docs.core.dao.GroupDao();
        List<com.sismics.docs.core.dao.dto.GroupDto> groups = groupDao.findByCriteria(
                new com.sismics.docs.core.dao.criteria.GroupCriteria()
                        .setUserId(principal.getId())
                        .setRecursive(true),
                null);
        for (com.sismics.docs.core.dao.dto.GroupDto groupDto : groups) {
            if ("administrators".equalsIgnoreCase(groupDto.getName())
                    || "tag_editor".equalsIgnoreCase(groupDto.getName())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks whether the current user is an administrator or belongs to a configured
     * Workflow Manager group (recursively).
     */
    boolean canManageWorkflows() {
        if (hasBaseFunction(BaseFunction.ADMIN)) {
            return true;
        }
        if (!(principal instanceof UserPrincipal) || principal.isGuest()) {
            return false;
        }
        com.sismics.docs.core.model.jpa.Config cfg = new com.sismics.docs.core.dao.ConfigDao()
                .getById(com.sismics.docs.core.constant.ConfigType.WORKFLOW_MANAGER_GROUPS);
        if (cfg == null || Strings.isNullOrEmpty(cfg.getValue())) {
            return false;
        }
        Set<String> userGroups = principal.getGroupIdSet();
        if (userGroups == null || userGroups.isEmpty()) {
            return false;
        }
        for (String gid : cfg.getValue().split(",")) {
            String trimmed = gid.trim();
            if (!trimmed.isEmpty() && userGroups.contains(trimmed)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Enforces workflow management permission (ADMIN or configured Workflow Manager group).
     */
    void checkWorkflowManager() {
        if (!canManageWorkflows()) {
            throw new ForbiddenClientException();
        }
    }

    /**
     * Returns true if the current request was authenticated with a standalone API key (fbv_...).
     */
    protected boolean isApiKeyAuth() {
        return principal instanceof UserPrincipal && ((UserPrincipal) principal).isApiKeyAuth();
    }

    /**
     * Returns true only when authenticated as a direct (non-impersonating, non-API-key) ADMIN
     * and server-side maintenance mode is enabled in server.properties.
     */
    protected boolean isDirectAdminMaintenanceEnabled() {
        return hasBaseFunction(BaseFunction.ADMIN)
                && !isApiKeyAuth()
                && !isCurrentRequestImpersonating()
                && !isCurrentRequestDelegating()
                && com.sismics.docs.core.util.ConfigUtil.isMaintenanceModeEnabled();
    }

    /**
     * Returns true if the current request is executing inside an active user delegation session.
     */
    protected boolean isCurrentRequestDelegating() {
        return principal instanceof UserPrincipal && ((UserPrincipal) principal).isDelegating();
    }

    /**
     * Returns the real delegate actor user ID when delegating, or null for normal sessions.
     */
    protected String getDelegateActorId() {
        return isCurrentRequestDelegating() ? ((UserPrincipal) principal).getDelegateActorId() : null;
    }

    /**
     * Returns the real delegate actor username when delegating, or null for normal sessions.
     */
    protected String getDelegateActorUsername() {
        return isCurrentRequestDelegating() ? ((UserPrincipal) principal).getDelegateActorUsername() : null;
    }

    /**
     * Blocks sensitive personal-security actions (password, 2FA, API keys, delegation config,
     * session revocation, profile edits, backup/restore) while acting as a delegate.
     */
    protected void checkNotDelegating() {
        if (isCurrentRequestDelegating()) {
            throw new jakarta.ws.rs.WebApplicationException(
                    jakarta.ws.rs.core.Response.status(jakarta.ws.rs.core.Response.Status.FORBIDDEN)
                            .entity(jakarta.json.Json.createObjectBuilder()
                                    .add("type", "DelegationActionForbidden")
                                    .add("message", "This action is not allowed while acting as a delegate")
                                    .build())
                            .build());
        }
    }

    /**
     * Blocks security-sensitive account modifications when authenticated via a standalone API key.
     */
    protected void checkNotApiKeyForSensitiveAction() {
        if (isApiKeyAuth()) {
            throw new jakarta.ws.rs.WebApplicationException(
                    jakarta.ws.rs.core.Response.status(jakarta.ws.rs.core.Response.Status.FORBIDDEN)
                            .entity(jakarta.json.Json.createObjectBuilder()
                                    .add("type", "ApiKeyActionForbidden")
                                    .add("message", "This action is not allowed when authenticating with an API key")
                                    .build())
                            .build());
        }
    }

    /**
     * Returns the impersonator user ID if the current HTTP request uses an admin impersonation session cookie,
     * or null otherwise.
     */
    protected String getImpersonatorUserId() {
        if (request == null || request.getCookies() == null) {
            return null;
        }
        String authTokenValue = null;
        for (jakarta.servlet.http.Cookie cookie : request.getCookies()) {
            if ("auth_token".equals(cookie.getName())) {
                authTokenValue = cookie.getValue();
                break;
            }
        }
        if (Strings.isNullOrEmpty(authTokenValue)) {
            return null;
        }
        com.sismics.docs.core.model.jpa.AuthenticationToken token =
                new com.sismics.docs.core.dao.AuthenticationTokenDao().get(authTokenValue);
        if (token != null && !Strings.isNullOrEmpty(token.getImpersonatorUserId())) {
            return token.getImpersonatorUserId();
        }
        return null;
    }

    /**
     * Returns true if the current HTTP request uses an admin impersonation session cookie.
     */
    protected boolean isCurrentRequestImpersonating() {
        return !Strings.isNullOrEmpty(getImpersonatorUserId());
    }

    /**
     * Blocks mutating actions while an administrator is impersonating another user.
     */
    protected void checkNotImpersonating() {
        if (isCurrentRequestImpersonating()) {
            throw new jakarta.ws.rs.WebApplicationException(
                    jakarta.ws.rs.core.Response.status(jakarta.ws.rs.core.Response.Status.FORBIDDEN)
                            .entity(jakarta.json.Json.createObjectBuilder()
                                    .add("type", "ImpersonationActionForbidden")
                                    .add("message", "This action is not allowed while impersonating another user")
                                    .build())
                            .build());
        }
    }
    
    /**
     * Resolves the callback base URL that OnlyOffice Document Server uses to fetch files from FormosaBearV.
     */
    protected String resolveOnlyOfficeCallbackBaseUrl(com.sismics.docs.core.util.ConfigUtil.OnlyOfficeConfig cfg) {
        if (request != null) {
            return com.sismics.docs.core.service.OnlyOfficeService.resolveCallbackBaseUrl(
                    cfg, request.getScheme(), request.getServerName(), request.getServerPort(), request.getContextPath());
        }
        return com.sismics.docs.core.service.OnlyOfficeService.resolveCallbackBaseUrl(cfg);
    }

    /**
     * Returns a list of ACL target ID.
     * 
     * @param shareId Share ID (optional)
     * @return List of ACL target ID
     */
    List<String> getTargetIdList(String shareId) {
        List<String> targetIdList = Lists.newArrayList(principal.getGroupIdSet());
        if (principal.getId() != null) {
            targetIdList.add(principal.getId());
        }
        if (!Strings.isNullOrEmpty(shareId)) {
            Share share = new ShareDao().getActiveById(shareId);
            if (share != null) {
                targetIdList.add(share.getId());
            }
        }
        return targetIdList;
    }
}

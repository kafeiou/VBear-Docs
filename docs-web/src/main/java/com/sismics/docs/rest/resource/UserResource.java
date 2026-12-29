package com.sismics.docs.rest.resource;

import com.google.common.base.Strings;
import com.google.common.collect.Sets;
import com.sismics.docs.core.constant.AclTargetType;
import com.sismics.docs.core.constant.AuditLogType;
import com.sismics.docs.core.constant.ConfigType;
import com.sismics.docs.core.constant.Constants;
import com.sismics.docs.core.dao.*;
import com.sismics.docs.core.dao.criteria.GroupCriteria;
import com.sismics.docs.core.dao.criteria.UserCriteria;
import com.sismics.docs.core.dao.dto.GroupDto;
import com.sismics.docs.core.dao.dto.UserDto;
import com.sismics.docs.core.event.DocumentDeletedAsyncEvent;
import com.sismics.docs.core.event.FileDeletedAsyncEvent;
import com.sismics.docs.core.event.PasswordLostEvent;
import com.sismics.docs.core.model.context.AppContext;
import com.sismics.docs.core.model.jpa.*;
import com.sismics.docs.core.util.AuditLogUtil;
import com.sismics.docs.core.util.ConfigUtil;
import com.sismics.docs.core.util.FileUtil;
import com.sismics.docs.core.util.RoutingUtil;
import com.sismics.docs.core.util.authentication.AuthenticationUtil;
import com.sismics.docs.core.util.jpa.SortCriteria;
import com.sismics.docs.rest.constant.BaseFunction;
import com.sismics.rest.exception.ClientException;
import com.sismics.rest.exception.ForbiddenClientException;
import com.sismics.rest.exception.ServerException;
import com.sismics.rest.util.ValidationUtil;
import com.sismics.security.UserPrincipal;
import com.sismics.util.JsonUtil;
import com.sismics.util.context.ThreadLocalContext;
import com.sismics.util.filter.TokenBasedSecurityFilter;
import com.sismics.util.totp.GoogleAuthenticator;
import com.sismics.util.totp.GoogleAuthenticatorKey;
import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;
import jakarta.servlet.http.Cookie;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.NewCookie;
import jakarta.ws.rs.core.Response;
import org.apache.commons.lang3.StringUtils;

import java.util.Date;
import java.util.List;
import java.util.Set;

/**
 * User REST resources.
 *
 * @author jtremeaux
 */
@Path("/user")
public class UserResource extends BaseResource {
    /**
     * Creates a new user.
     *
     * @api {put} /user Register a new user
     * @apiName PutUser
     * @apiGroup User
     * @apiParam {String{3..50}} username Username
     * @apiParam {String{8..50}} password Password
     * @apiParam {String{1..100}} email E-mail
     * @apiParam {Number} storage_quota Storage quota (in bytes)
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiError (server) PrivateKeyError Error while generating a private key
     * @apiError (client) AlreadyExistingUsername Login already used
     * @apiError (server) UnknownError Unknown server error
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @param username User's username
     * @param password Password
     * @param email E-Mail
     * @return Response
     */
    @PUT
    public Response register(
        @FormParam("username") String username,
        @FormParam("name") String name,
        @FormParam("password") String password,
        @FormParam("email") String email,
        @FormParam("storage_quota") String storageQuotaStr,
        @FormParam("manager_username") String managerUsername,
        @FormParam("job_title") String jobTitle,
        @FormParam("job_rank") String jobRankStr) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        // Validate the input data
        username = ValidationUtil.validateLength(username, "username", 3, 50);
        ValidationUtil.validateUsername(username, "username");
        name = ValidationUtil.validateLength(name, "name", 1, 100, false);
        jobTitle = ValidationUtil.validateLength(jobTitle, "job_title", 0, 100, true);
        Integer jobRank = parseAndValidateJobRank(jobRankStr);
        password = ValidationUtil.validateLength(password, "password", 8, 50);
        email = ValidationUtil.validateLength(email, "email", 1, 100);
        Long storageQuota = ValidationUtil.validateLong(storageQuotaStr, "storage_quota");
        ValidationUtil.validateEmail(email, "email");

        // Create the user
        User user = new User();
        user.setRoleId(Constants.DEFAULT_USER_ROLE);
        user.setUsername(username);
        if (name != null) {
            String trimmedName = name.trim();
            user.setName(trimmedName.isEmpty() ? null : trimmedName);
        }
        if (jobTitle != null) {
            String trimmedTitle = jobTitle.trim();
            user.setJobTitle(trimmedTitle.isEmpty() ? null : trimmedTitle);
        }
        user.setJobRank(jobRank);
        user.setPassword(password);
        user.setEmail(email);
        user.setStorageQuota(storageQuota);
        user.setOnboarding(true);
        if (StringUtils.isNotBlank(managerUsername)) {
            UserDao mgrDao = new UserDao();
            User mgr = mgrDao.getActiveByUsername(managerUsername.trim());
            if (mgr == null || mgr.getDisableDate() != null) {
                throw new ClientException("ValidationError", "Direct manager user not found or disabled");
            }
            user.setManagerId(mgr.getId());
        }

        // Create the user
        UserDao userDao = new UserDao();
        try {
            userDao.create(user, principal.getId());
        } catch (Exception e) {
            if ("AlreadyExistingUsername".equals(e.getMessage())) {
                throw new ClientException("AlreadyExistingUsername", "Login already used", e);
            } else {
                throw new ServerException("UnknownError", "Unknown server error", e);
            }
        }

        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Updates the current user informations.
     *
     * @api {post} /user Update the current user
     * @apiName PostUser
     * @apiGroup User
     * @apiParam {String{8..50}} password Password
     * @apiParam {String{1..100}} email E-mail
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied or connected as guest
     * @apiError (client) ValidationError Validation error
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @param password Password
     * @param email E-Mail
     * @return Response
     */
    @POST
    public Response update(
        @FormParam("password") String password,
        @FormParam("email") String email,
        @FormParam("name") String name) {
        if (!authenticate() || principal.isGuest()) {
            throw new ForbiddenClientException();
        }
        checkNotDelegating();

        // Validate the input data
        password = ValidationUtil.validateLength(password, "password", 8, 50, true);
        email = ValidationUtil.validateLength(email, "email", 1, 100, true);
        if (name != null) {
            name = ValidationUtil.validateLength(name, "name", 1, 100, false);
        }

        // Update the user
        UserDao userDao = new UserDao();
        User user = userDao.getActiveByUsername(principal.getName());
        if (email != null) {
            user.setEmail(email);
        }
        if (name != null) {
            String trimmedName = name.trim();
            user.setName(trimmedName.isEmpty() ? null : trimmedName);
        }
        user = userDao.update(user, principal.getId());

        // If user is disabled, immediately revoke all active authentication tokens (including delegation tokens)
        if (user.getDisableDate() != null) {
            AuthenticationTokenDao authTokenDao = new AuthenticationTokenDao();
            authTokenDao.deleteByUserId(user.getId());
            authTokenDao.deleteDelegationTokensForUser(user.getId());
        }

        // Change the password
        if (StringUtils.isNotBlank(password)) {
            checkNotImpersonatingForSensitiveAction();
            if ("LDAP".equals(user.getAuthSource())) {
                throw new ClientException("LdapUserPasswordChangeForbidden", "Password cannot be changed for LDAP accounts");
            }
            user.setPassword(password);
            userDao.updatePassword(user, principal.getId());
        }

        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Updates a user informations.
     *
     * @api {post} /user/:username Update a user
     * @apiName PostUserUsername
     * @apiGroup User
     * @apiParam {String} username Username
     * @apiParam {String{8..50}} password Password
     * @apiParam {String{1..100}} email E-mail
     * @apiParam {Number} storage_quota Storage quota (in bytes)
     * @apiParam {Boolean} disabled Disabled status
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiError (client) UserNotFound User not found
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @param username Username
     * @param password Password
     * @param email E-Mail
     * @return Response
     */
    @POST
    @Path("{username: [a-zA-Z0-9_@.-]+}")
    public Response update(
        @PathParam("username") String username,
        @FormParam("name") String name,
        @FormParam("password") String password,
        @FormParam("email") String email,
        @FormParam("storage_quota") String storageQuotaStr,
        @FormParam("disabled") Boolean disabled,
        @FormParam("auth_source") String authSource,
        @FormParam("manager_username") String managerUsername,
        @FormParam("job_title") String jobTitle,
        @FormParam("job_rank") String jobRankStr) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        // Validate the input data
        if (name != null) {
            name = ValidationUtil.validateLength(name, "name", 1, 100, false);
        }
        jobTitle = ValidationUtil.validateLength(jobTitle, "job_title", 0, 100, true);
        Integer parsedJobRank = jobRankStr != null ? parseAndValidateJobRank(jobRankStr) : null;
        password = ValidationUtil.validateLength(password, "password", 8, 50, true);
        email = ValidationUtil.validateLength(email, "email", 1, 100, true);

        // Check if the user exists
        UserDao userDao = new UserDao();
        User user = userDao.getActiveByUsername(username);
        if (user == null) {
            throw new ClientException("UserNotFound", "The user does not exist");
        }

        // Update the user
        if (name != null) {
            String trimmedName = name.trim();
            user.setName(trimmedName.isEmpty() ? null : trimmedName);
        }
        if (jobTitle != null) {
            String trimmedTitle = jobTitle.trim();
            user.setJobTitle(trimmedTitle.isEmpty() ? null : trimmedTitle);
        }
        if (jobRankStr != null) {
            user.setJobRank(parsedJobRank);
        }
        if (email != null) {
            user.setEmail(email);
        }
        if (StringUtils.isNotBlank(storageQuotaStr)) {
            Long storageQuota = ValidationUtil.validateLong(storageQuotaStr, "storage_quota");
            user.setStorageQuota(storageQuota);
        }
        if (disabled != null) {
            // Cannot disable the admin user or the guest user
            RoleBaseFunctionDao userBaseFuction = new RoleBaseFunctionDao();
            Set<String> baseFunctionSet = userBaseFuction.findByRoleId(Sets.newHashSet(user.getRoleId()));
            if (Constants.GUEST_USER_ID.equals(username) || baseFunctionSet.contains(BaseFunction.ADMIN.name())) {
                disabled = false;
            }

            if (disabled && user.getDisableDate() == null) {
                // Recording the disabled date
                user.setDisableDate(new Date());
            } else if (!disabled && user.getDisableDate() != null) {
                // Emptying the disabled date
                user.setDisableDate(null);
            }
        }
        if (StringUtils.isNotBlank(authSource)) {
            if ("INTERNAL".equalsIgnoreCase(authSource)) {
                user.setAuthSource("INTERNAL");
            } else if ("LDAP".equalsIgnoreCase(authSource)) {
                if (!Constants.ADMIN_USER_ID.equals(user.getId()) && !"admin".equalsIgnoreCase(username)) {
                    user.setAuthSource("LDAP");
                }
            }
        }
        if (managerUsername != null) {
            String trimmedMgr = managerUsername.trim();
            if (trimmedMgr.isEmpty()) {
                user.setManagerId(null);
            } else {
                User mgr = userDao.getActiveByUsername(trimmedMgr);
                if (mgr == null || mgr.getDisableDate() != null) {
                    throw new ClientException("ValidationError", "Direct manager user not found or disabled");
                }
                if (mgr.getId().equals(user.getId())) {
                    throw new ClientException("ValidationError", "User cannot be their own direct manager");
                }
                // Cycle guard: walk up manager chain to ensure no loop back to user.getId()
                String cursorId = mgr.getManagerId();
                int depth = 0;
                while (cursorId != null && depth < 50) {
                    if (cursorId.equals(user.getId())) {
                        throw new ClientException("ValidationError", "Circular manager hierarchy is not allowed");
                    }
                    User ancestor = userDao.getById(cursorId);
                    cursorId = (ancestor != null && ancestor.getDeleteDate() == null) ? ancestor.getManagerId() : null;
                    depth++;
                }
                user.setManagerId(mgr.getId());
            }
        }
        user = userDao.update(user, principal.getId());

        // If user is disabled, immediately revoke all active authentication tokens (including delegation tokens)
        if (user.getDisableDate() != null) {
            AuthenticationTokenDao authTokenDao = new AuthenticationTokenDao();
            authTokenDao.deleteByUserId(user.getId());
            authTokenDao.deleteDelegationTokensForUser(user.getId());
        }

        // Change the password
        if (StringUtils.isNotBlank(password)) {
            checkNotImpersonatingForSensitiveAction();
            if ("LDAP".equals(user.getAuthSource())) {
                throw new ClientException("LdapUserPasswordChangeForbidden", "Password cannot be changed for LDAP accounts");
            }
            user.setPassword(password);
            userDao.updatePassword(user, principal.getId());
        }

        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }

    /**
     * This resource is used to authenticate the user and create a user session.
     * The "session" is only used to identify the user, no other data is stored in the session.
     *
     * @api {post} /user/login Login a user
     * @apiDescription This resource creates an authentication token and gives it back in a cookie.
     * All authenticated resources will check this cookie to find the user currently logged in.
     * @apiName PostUserLogin
     * @apiGroup User
     * @apiParam {String} username Username
     * @apiParam {String} password Password (optional for guest login)
     * @apiParam {String} code TOTP validation code
     * @apiParam {Boolean} remember If true, create a long lasted token
     * @apiSuccess {String} auth_token A cookie named auth_token containing the token ID
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationCodeRequired A TOTP validation code is required
     * @apiPermission none
     * @apiVersion 1.5.0
     *
     * @param username Username
     * @param password Password
     * @param longLasted Remember the user next time, create a long lasted session.
     * @return Response
     */
    @POST
    @Path("login")
    public Response login(
        @FormParam("username") String username,
        @FormParam("password") String password,
        @FormParam("code") String validationCodeStr,
        @FormParam("remember") boolean longLasted) {
        // Block all logins during startup automatic index rebuild maintenance
        if (com.sismics.docs.core.util.indexing.ReindexProgress.isStartupMaintenance()) {
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .entity(Json.createObjectBuilder()
                            .add("type", "ReindexingInProgress")
                            .add("message", "Search index rebuild is currently in progress. Please try again shortly.")
                            .add("reindexing", com.sismics.docs.core.util.indexing.ReindexProgress.toPublicJson())
                            .build())
                    .build();
        }

        // Validate the input data
        username = StringUtils.strip(username);
        password = StringUtils.strip(password);

        // Get the user
        UserDao userDao = new UserDao();
        User user = null;
        if (Constants.GUEST_USER_ID.equalsIgnoreCase(username)) {
            if (com.sismics.docs.core.util.indexing.ReindexProgress.isRunning()) {
                return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                        .entity(Json.createObjectBuilder()
                                .add("type", "ReindexingInProgress")
                                .add("message", "Search index rebuild is currently in progress. Please try again shortly.")
                                .add("reindexing", com.sismics.docs.core.util.indexing.ReindexProgress.toPublicJson())
                                .build())
                        .build();
            }
            // Guest login is permanently disabled
            throw new ForbiddenClientException();
        } else {
            // Validate username format before passing to the authentication chain.
            // Defence-in-depth against LDAP injection (CWE-90): validateUsername()
            // enforces [a-zA-Z0-9_@.-]+ and rejects LDAP metacharacters (* ( ) \)
            // that were not blocked here at login, only at user creation.
            ValidationUtil.validateUsername(username, "username");
            // Login as a normal user
            user = AuthenticationUtil.authenticate(username, password);
        }
        if (user == null) {
            throw new ForbiddenClientException();
        }

        // During full Restic backup maintenance, block all logins except built-in admin
        if (com.sismics.docs.core.service.SystemRestoreState.isBackingUp()) {
            if (!"admin".equals(user.getId())) {
                return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                        .entity(Json.createObjectBuilder()
                                .add("type", "SystemBackingUp")
                                .add("message", "System backup is currently in progress. Only the built-in administrator can sign in.")
                                .build())
                        .build();
            }
        }

        // During manual index rebuild, block non-admin users while allowing administrators to monitor progress
        if (com.sismics.docs.core.util.indexing.ReindexProgress.isRunning()) {
            Set<String> userFunctions = new com.sismics.docs.core.dao.RoleBaseFunctionDao()
                    .findByRoleId(java.util.Collections.singleton(user.getRoleId()));
            if (userFunctions == null || !userFunctions.contains(BaseFunction.ADMIN.name())) {
                return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                        .entity(Json.createObjectBuilder()
                                .add("type", "ReindexingInProgress")
                                .add("message", "Search index rebuild is currently in progress. Please try again shortly.")
                                .add("reindexing", com.sismics.docs.core.util.indexing.ReindexProgress.toPublicJson())
                                .build())
                        .build();
            }
        }

        // Two factor authentication
        if (user.getTotpKey() != null) {
            // If TOTP is enabled, ask a validation code
            if (Strings.isNullOrEmpty(validationCodeStr)) {
                throw new ClientException("ValidationCodeRequired", "An OTP validation code is required");
            }

            // Check the validation code
            int validationCode = ValidationUtil.validateInteger(validationCodeStr, "code");
            GoogleAuthenticator googleAuthenticator = new GoogleAuthenticator();
            if (!googleAuthenticator.authorize(user.getTotpKey(), validationCode)) {
                throw new ForbiddenClientException();
            }
        }

        // Get the remote IP
        String ip = request.getHeader("x-forwarded-for");
        if (Strings.isNullOrEmpty(ip)) {
            ip = request.getRemoteAddr();
        }

        // Create a new session token
        AuthenticationTokenDao authenticationTokenDao = new AuthenticationTokenDao();
        AuthenticationToken authenticationToken = new AuthenticationToken()
            .setUserId(user.getId())
            .setLongLasted(longLasted)
            .setIp(StringUtils.abbreviate(ip, 45))
            .setUserAgent(StringUtils.abbreviate(request.getHeader("user-agent"), 1000));
        String token = authenticationTokenDao.create(authenticationToken);

        // Cleanup old session tokens
        authenticationTokenDao.deleteOldSessionToken(user.getId());

        JsonObjectBuilder response = Json.createObjectBuilder();
        int maxAge = longLasted ? TokenBasedSecurityFilter.TOKEN_LONG_LIFETIME : -1;
        NewCookie cookie = new NewCookie(TokenBasedSecurityFilter.COOKIE_NAME, token, "/", null, null, maxAge, false);
        return Response.ok().entity(response.build()).cookie(cookie).build();
    }

    /**
     * Logs out the user and deletes the active session.
     *
     * @api {post} /user/logout Logout a user
     * @apiDescription This resource deletes the authentication token created by POST /user/login and removes the cookie.
     * @apiName PostUserLogout
     * @apiGroup User
     * @apiSuccess {String} auth_token An expired cookie named auth_token containing no value
     * @apiError (client) ForbiddenError Access denied
     * @apiError (server) AuthenticationTokenError Error deleting the authentication token
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @POST
    @Path("logout")
    public Response logout() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        // Get the value of the session token
        String authToken = getAuthToken();

        AuthenticationTokenDao authenticationTokenDao = new AuthenticationTokenDao();
        AuthenticationToken authenticationToken = null;
        if (authToken != null) {
            authenticationToken = authenticationTokenDao.get(authToken);
        }

        // No token : nothing to do
        if (authenticationToken == null) {
            throw new ForbiddenClientException();
        }

        // Deletes the server token
        try {
            authenticationTokenDao.delete(authToken);
        } catch (Exception e) {
            throw new ServerException("AuthenticationTokenError", "Error deleting the authentication token: " + authToken, e);
        }

        // Deletes the client token in the HTTP response
        JsonObjectBuilder response = Json.createObjectBuilder();
        NewCookie cookie = new NewCookie(TokenBasedSecurityFilter.COOKIE_NAME, null, "/", null, 1, null, -1, new Date(1), false, false);
        return Response.ok().entity(response.build()).cookie(cookie).build();
    }

    /**
     * Deletes the current user.
     *
     * @api {delete} /user Delete the current user
     * @apiDescription All associated entities will be deleted as well.
     * @apiName DeleteUser
     * @apiGroup User
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied or the user cannot be deleted
     * @apiError (client) UserUsedInRouteModel The user is used in a route model
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @DELETE
    public Response delete() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkNotDelegating();

        // Ensure that the admin or guest users are not deleted
        if (hasBaseFunction(BaseFunction.ADMIN) || principal.isGuest()) {
            throw new ClientException("ForbiddenError", "This user cannot be deleted");
        }
        checkNotImpersonatingForSensitiveAction();

        // Check that this user is not used in any workflow
        String routeModelName = RoutingUtil.findRouteModelNameByTargetName(AclTargetType.USER, principal.getName());
        if (routeModelName != null) {
            throw new ClientException("UserUsedInRouteModel", routeModelName);
        }

        // Find linked data
        DocumentDao documentDao = new DocumentDao();
        List<Document> documentList = documentDao.findByUserId(principal.getId());
        TagDao tagDao = new TagDao();
        List<Tag> tagList = tagDao.findByUserId(principal.getId());
        FileDao fileDao = new FileDao();
        List<File> fileList = fileDao.findByUserId(principal.getId());
        if (!documentList.isEmpty() || !tagList.isEmpty() || !fileList.isEmpty()) {
            throw new ClientException("UserHasAssets",
                    documentList.size() + "," + tagList.size() + "," + fileList.size());
        }

        // Delete the user
        UserDao userDao = new UserDao();
        userDao.delete(principal.getName(), principal.getId());

        sendDeletionEvents(documentList, fileList);

        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Deletes a user.
     *
     * @api {delete} /user/:username Delete a user
     * @apiDescription All associated entities will be deleted as well.
     * @apiName DeleteUserUsername
     * @apiGroup User
     * @apiParam {String} username Username
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied or the user cannot be deleted
     * @apiError (client) UserNotFound The user does not exist
     * @apiError (client) UserUsedInRouteModel The user is used in a route model
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @param username Username
     * @return Response
     */
    @DELETE
    @Path("{username: [a-zA-Z0-9_@.-]+}")
    public Response delete(@PathParam("username") String username) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        // Cannot delete the guest user
        if (Constants.GUEST_USER_ID.equalsIgnoreCase(username)) {
            throw new ClientException("ForbiddenError", "The guest user cannot be deleted");
        }

        // Check that the user exists
        UserDao userDao = new UserDao();
        User user = userDao.getActiveByUsername(username);
        if (user == null) {
            throw new ClientException("UserNotFound", "The user does not exist");
        }

        // Ensure that the admin user is not deleted
        RoleBaseFunctionDao roleBaseFunctionDao = new RoleBaseFunctionDao();
        Set<String> baseFunctionSet = roleBaseFunctionDao.findByRoleId(Sets.newHashSet(user.getRoleId()));
        if (baseFunctionSet.contains(BaseFunction.ADMIN.name())) {
            throw new ClientException("ForbiddenError", "The admin user cannot be deleted");
        }

        // Check that this user is not used in any workflow
        String routeModelName = RoutingUtil.findRouteModelNameByTargetName(AclTargetType.USER, username);
        if (routeModelName != null) {
            throw new ClientException("UserUsedInRouteModel", routeModelName);
        }

        // Find linked data and block deletion if the user still owns documents, tags, or files
        DocumentDao documentDao = new DocumentDao();
        List<Document> documentList = documentDao.findByUserId(user.getId());
        TagDao tagDao = new TagDao();
        List<Tag> tagList = tagDao.findByUserId(user.getId());
        FileDao fileDao = new FileDao();
        List<File> fileList = fileDao.findByUserId(user.getId());
        if (!documentList.isEmpty() || !tagList.isEmpty() || !fileList.isEmpty()) {
            throw new ClientException("UserHasAssets",
                    documentList.size() + "," + tagList.size() + "," + fileList.size());
        }

        // Delete the user and revoke any delegation tokens involving them
        new AuthenticationTokenDao().deleteDelegationTokensForUser(user.getId());
        userDao.delete(user.getUsername(), principal.getId());

        sendDeletionEvents(documentList, fileList);

        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Transfers all assets (tags, documents, files, storage quota, and workflow steps)
     * owned by a user to another active user.
     *
     * @param username Source username
     * @param targetUsername Target username receiving the assets
     * @return Response with transfer counts
     */
    @POST
    @Path("{username: [a-zA-Z0-9_@.-]+}/transfer")
    public Response transferAssets(
            @PathParam("username") String username,
            @FormParam("target_username") String targetUsername) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        ValidationUtil.validateRequired(targetUsername, "target_username");
        targetUsername = StringUtils.strip(targetUsername);

        if (Constants.GUEST_USER_ID.equals(username) || Constants.GUEST_USER_ID.equals(targetUsername)) {
            throw new ClientException("ForbiddenError", "Cannot transfer assets from or to the guest account");
        }

        UserDao userDao = new UserDao();
        User sourceUser = userDao.getActiveByUsername(username);
        if (sourceUser == null) {
            throw new ClientException("UserNotFound", "Source user does not exist");
        }

        User targetUser = userDao.getActiveByUsername(targetUsername);
        if (targetUser == null) {
            throw new ClientException("TargetUserNotFound", "Target user does not exist");
        }
        if (sourceUser.getId().equals(targetUser.getId())) {
            throw new ClientException("SameUserError", "Cannot transfer assets to the same user");
        }
        if (targetUser.getDisableDate() != null) {
            throw new ClientException("TargetUserDisabled", "Cannot transfer assets to a disabled user");
        }

        String transferNote = " (" + sourceUser.getUsername() + " -> " + targetUser.getUsername() + ")";
        AclDao aclDao = new AclDao();
        TagDao tagDao = new TagDao();
        DocumentDao documentDao = new DocumentDao();
        FileDao fileDao = new FileDao();

        // 1. Transfer Tags (update owner, grant targetUser base READ/WRITE ACL, keep sourceUser ACL)
        // If a tag is the departing user's personal root, clear personal_root protection and rename to <username>_personal
        // so the recipient can organize/move/delete it without creating duplicate personal spaces.
        List<Tag> tagList = tagDao.findByUserId(sourceUser.getId());
        java.util.Set<String> targetExistingTagNames = new java.util.HashSet<>();
        for (Tag existingTargetTag : tagDao.findByUserId(targetUser.getId())) {
            if (existingTargetTag.getName() != null) {
                targetExistingTagNames.add(existingTargetTag.getName().toLowerCase(java.util.Locale.ROOT));
            }
        }
        for (Tag tag : tagList) {
            tag.setUserId(targetUser.getId());
            if (tag.isPersonalRoot()) {
                String sanitizedUser = sourceUser.getUsername() == null ? "user"
                        : sourceUser.getUsername().replaceAll("[\\s:]+", "_");
                if (sanitizedUser.isEmpty()) {
                    sanitizedUser = "user";
                }
                String suffix = "_personal";
                String basePrefix = sanitizedUser.length() > (36 - suffix.length())
                        ? sanitizedUser.substring(0, 36 - suffix.length())
                        : sanitizedUser;
                String candidate = basePrefix + suffix;
                int counter = 2;
                while (targetExistingTagNames.contains(candidate.toLowerCase(java.util.Locale.ROOT))) {
                    String numSuffix = "_" + counter++;
                    String p = basePrefix;
                    if (p.length() + suffix.length() + numSuffix.length() > 36) {
                        p = p.substring(0, Math.max(1, 36 - suffix.length() - numSuffix.length()));
                    }
                    candidate = p + suffix + numSuffix;
                }
                targetExistingTagNames.add(candidate.toLowerCase(java.util.Locale.ROOT));
                Integer maxRootOrder = tagDao.getMaxOrderByParent(null);
                int newOrder = maxRootOrder == null ? 0 : Math.max(0, maxRootOrder + 1);
                tag.setPersonalRoot(false);
                tag.setName(candidate);
                tag.setOrder(newOrder);
                ThreadLocalContext.get().getEntityManager()
                        .createQuery("update Tag t set t.userId = :targetUserId, t.personalRoot = false, t.name = :newName, t.order = :newOrder where t.id = :id")
                        .setParameter("targetUserId", targetUser.getId())
                        .setParameter("newName", candidate)
                        .setParameter("newOrder", newOrder)
                        .setParameter("id", tag.getId())
                        .executeUpdate();
            } else {
                ThreadLocalContext.get().getEntityManager()
                        .createQuery("update Tag t set t.userId = :targetUserId where t.id = :id")
                        .setParameter("targetUserId", targetUser.getId())
                        .setParameter("id", tag.getId())
                        .executeUpdate();
            }
            aclDao.ensureDirectUserReadWriteAcl(tag.getId(), targetUser.getId(), principal.getId());
            AuditLogUtil.create(tag, AuditLogType.UPDATE, principal.getId(), tag.getName() + transferNote);
        }

        // 2. Transfer Documents (update owner, grant targetUser base READ/WRITE ACL, keep sourceUser ACL)
        List<Document> documentList = documentDao.findByUserId(sourceUser.getId());
        for (Document document : documentList) {
            document.setUserId(targetUser.getId());
            ThreadLocalContext.get().getEntityManager()
                    .createQuery("update Document d set d.userId = :targetUserId where d.id = :id")
                    .setParameter("targetUserId", targetUser.getId())
                    .setParameter("id", document.getId())
                    .executeUpdate();
            aclDao.ensureDirectUserReadWriteAcl(document.getId(), targetUser.getId(), principal.getId());
            AuditLogUtil.create(document, AuditLogType.UPDATE, principal.getId(), document.getTitle() + transferNote);
        }

        // 3. Transfer Physical Files (move directories or re-encrypt, update FIL_IDUSER_C)
        List<File> fileList = fileDao.findByUserId(sourceUser.getId());
        long transferredBytes = 0L;
        for (File file : fileList) {
            FileUtil.transferFileOwnership(file, sourceUser, targetUser);
            fileDao.update(file);
            if (file.getSize() != null && file.getSize() > 0) {
                transferredBytes += file.getSize();
            }
            AuditLogUtil.create(file, AuditLogType.UPDATE, principal.getId(), file.toMessage() + transferNote);
        }

        // 4. Transfer Storage Usage and auto-expand Target User's Quota if finite and exceeded
        long sourceStorage = sourceUser.getStorageCurrent() != null ? sourceUser.getStorageCurrent() : 0L;
        long effectiveTransferredBytes = Math.max(sourceStorage, transferredBytes);
        long targetCurrent = (targetUser.getStorageCurrent() != null ? targetUser.getStorageCurrent() : 0L) + effectiveTransferredBytes;
        targetUser.setStorageCurrent(targetCurrent);
        if (targetUser.getStorageQuota() != null && targetUser.getStorageQuota() > 0) {
            if (targetCurrent > targetUser.getStorageQuota()) {
                targetUser.setStorageQuota(targetUser.getStorageQuota() + effectiveTransferredBytes);
            }
        }
        sourceUser.setStorageCurrent(0L);
        userDao.updateQuota(targetUser);
        userDao.updateQuota(sourceUser);

        // 5. Transfer Workflow RouteModels and Active RouteSteps
        int routesTransferred = RoutingUtil.transferUserInRoutes(sourceUser, targetUser, principal.getId());

        // 6. Copy all remaining ACL permissions granted to sourceUser on tags/documents/workflows owned by other users
        aclDao.copyUserAcls(sourceUser.getId(), targetUser.getId(), principal.getId());

        // 7. Audit logs for both users
        AuditLogUtil.create(sourceUser, AuditLogType.UPDATE, principal.getId(), sourceUser.getUsername() + " -> " + targetUser.getUsername());
        AuditLogUtil.create(targetUser, AuditLogType.UPDATE, principal.getId(), sourceUser.getUsername() + " -> " + targetUser.getUsername());

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok")
                .add("transferred_documents", documentList.size())
                .add("transferred_tags", tagList.size())
                .add("transferred_files", fileList.size())
                .add("transferred_routes", routesTransferred);
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Disable time-based one-time password for a specific user.
     *
     * @api {post} /user/:username/disable_totp Disable TOTP authentication for a specific user
     * @apiName PostUserUsernameDisableTotp
     * @apiGroup User
     * @apiParam {String} username Username
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied or connected as guest
     * @apiError (client) ValidationError Validation error
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @param username Username
     * @return Response
     */
    @POST
    @Path("{username: [a-zA-Z0-9_@.-]+}/disable_totp")
    public Response disableTotpUsername(@PathParam("username") String username) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        // Get the user
        UserDao userDao = new UserDao();
        User user = userDao.getActiveByUsername(username);
        if (user == null) {
            throw new ForbiddenClientException();
        }

        // Remove the TOTP key
        user.setTotpKey(null);
        userDao.update(user, principal.getId());

        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Returns the information about the connected user.
     *
     * @api {get} /user Get the current user
     * @apiName GetUser
     * @apiGroup User
     * @apiSuccess {Boolean} anonymous True if no user is connected
     * @apiSuccess {Boolean} is_default_password True if the admin has the default password
     * @apiSuccess {Boolean} onboarding True if the UI needs to display the onboarding
     * @apiSuccess {String} username Username
     * @apiSuccess {String} email E-mail
     * @apiSuccess {Number} storage_quota Storage quota (in bytes)
     * @apiSuccess {Number} storage_current Quota used (in bytes)
     * @apiSuccess {Boolean} totp_enabled True if TOTP authentication is enabled
     * @apiSuccess {String[]} base_functions Base functions
     * @apiSuccess {String[]} groups Groups
     * @apiPermission none
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @GET
    public Response info() {
        JsonObjectBuilder response = Json.createObjectBuilder();
        if (!authenticate()) {
            response.add("anonymous", true);

            // Check if admin has the default password
            UserDao userDao = new UserDao();
            User adminUser = userDao.getById("admin");
            if (adminUser != null && adminUser.getDeleteDate() == null) {
                response.add("is_default_password", Constants.DEFAULT_ADMIN_PASSWORD.equals(adminUser.getPassword()));
            }
        } else {
            // Update the last connection date
            String authToken = getAuthToken();
            AuthenticationToken currentAuthToken = null;
            if (authToken != null) {
                AuthenticationTokenDao authenticationTokenDao = new AuthenticationTokenDao();
                authenticationTokenDao.updateLastConnectionDate(authToken);
                currentAuthToken = authenticationTokenDao.get(authToken);
            }

            // Build the response
            response.add("anonymous", false);
            UserDao userDao = new UserDao();
            GroupDao groupDao = new GroupDao();
            User user = userDao.getById(principal.getId());
            List<GroupDto> groupDtoList = groupDao.findByCriteria(new GroupCriteria()
                    .setUserId(user.getId())
                    .setRecursive(true), null);

            User manager = user.getManagerId() != null ? userDao.getById(user.getManagerId()) : null;
            if (manager != null && (manager.getDeleteDate() != null || manager.getDisableDate() != null)) {
                manager = null;
            }
            response.add("username", user.getUsername())
                    .add("name", JsonUtil.nullable(user.getName()))
                    .add("job_title", JsonUtil.nullable(user.getJobTitle()))
                    .add("email", user.getEmail())
                    .add("storage_quota", user.getStorageQuota())
                    .add("storage_current", user.getStorageCurrent())
                    .add("totp_enabled", user.getTotpKey() != null)
                    .add("onboarding", user.isOnboarding())
                    .add("auth_source", user.getAuthSource() != null ? user.getAuthSource() : "INTERNAL")
                    .add("is_ldap", "LDAP".equals(user.getAuthSource()))
                    .add("manager_username", JsonUtil.nullable(manager != null ? manager.getUsername() : null))
                    .add("manager_name", JsonUtil.nullable(manager != null ? manager.getName() : null))
                    .add("can_manage_workflows", canManageWorkflows());
            if (user.getJobRank() != null) {
                response.add("job_rank", user.getJobRank());
            } else {
                response.addNull("job_rank");
            }

            // Base functions
            JsonArrayBuilder baseFunctions = Json.createArrayBuilder();
            for (String baseFunction : ((UserPrincipal) principal).getBaseFunctionSet()) {
                baseFunctions.add(baseFunction);
            }

            // Groups
            JsonArrayBuilder groups = Json.createArrayBuilder();
            for (GroupDto groupDto : groupDtoList) {
                groups.add(groupDto.getName());
            }

            // Effective leaf organizational units (deduplicated)
            JsonArrayBuilder departments = Json.createArrayBuilder();
            for (GroupDto deptDto : groupDao.findEffectiveLeafOrgUnitsByUserId(user.getId())) {
                JsonObjectBuilder deptJson = Json.createObjectBuilder()
                        .add("id", deptDto.getId())
                        .add("name", deptDto.getName())
                        .add("org_level", deptDto.getOrgLevel())
                        .add("display_names", parseJsonObjectOrEmpty(deptDto.getDisplayNames()));
                departments.add(deptJson);
            }
            response.add("departments", departments);

            response.add("base_functions", baseFunctions)
                    .add("groups", groups)
                    .add("is_default_password", hasBaseFunction(BaseFunction.ADMIN) && Constants.DEFAULT_ADMIN_PASSWORD.equals(user.getPassword()));

            if (currentAuthToken != null && !Strings.isNullOrEmpty(currentAuthToken.getImpersonatorUserId())) {
                User impersonator = userDao.getById(currentAuthToken.getImpersonatorUserId());
                if (impersonator != null && impersonator.getDeleteDate() == null && impersonator.getDisableDate() == null) {
                    response.add("impersonating", true)
                            .add("impersonator", Json.createObjectBuilder()
                                    .add("username", impersonator.getUsername())
                                    .add("name", JsonUtil.nullable(impersonator.getName())));
                } else {
                    response.add("impersonating", false);
                }
            } else {
                response.add("impersonating", false);
            }

            if (isCurrentRequestDelegating()) {
                UserPrincipal up = (UserPrincipal) principal;
                response.add("is_delegating", true)
                        .add("delegate_actor", Json.createObjectBuilder()
                                .add("username", JsonUtil.nullable(up.getDelegateActorUsername()))
                                .add("name", JsonUtil.nullable(up.getDelegateActorName())));
                if (up.getDelegationEndDate() != null) {
                    response.add("delegation_end_date", up.getDelegationEndDate());
                } else {
                    response.addNull("delegation_end_date");
                }
            } else {
                response.add("is_delegating", false);
            }
        }

        return Response.ok().entity(response.build()).build();
    }

    /**
     * Returns the information about a user.
     *
     * @api {get} /user/:username Get a user
     * @apiName GetUserUsername
     * @apiGroup User
     * @apiParam {String} username Username
     * @apiSuccess {String} username Username
     * @apiSuccess {String} email E-mail
     * @apiSuccess {Boolean} totp_enabled True if TOTP authentication is enabled
     * @apiSuccess {Number} storage_quota Storage quota (in bytes)
     * @apiSuccess {Number} storage_current Quota used (in bytes)
     * @apiSuccess {String[]} groups Groups
     * @apiSuccess {Boolean} disabled True if the user is disabled
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) UserNotFound The user does not exist
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @param username Username
     * @return Response
     */
    @GET
    @Path("{username: [a-zA-Z0-9_@.-]+}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response view(@PathParam("username") String username) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        UserDao userDao = new UserDao();
        User user = userDao.getActiveByUsername(username);
        if (user == null) {
            throw new ClientException("UserNotFound", "The user does not exist");
        }

        boolean isAdmin = hasBaseFunction(BaseFunction.ADMIN);
        boolean isSelf = principal.getId() != null && principal.getId().equals(user.getId());
        if (!isAdmin && !isSelf) {
            if (user.getDisableDate() != null) {
                throw new ForbiddenClientException();
            }
            com.sismics.docs.core.util.OrgScopeUtil.OrgScope orgScope =
                    com.sismics.docs.core.util.OrgScopeUtil.computeForNonAdmin(principal.getId());
            if (!orgScope.isUserVisible(user.getId())) {
                throw new ForbiddenClientException();
            }
        }

        // Groups
        GroupDao groupDao = new GroupDao();
        List<GroupDto> groupDtoList = groupDao.findByCriteria(
                new GroupCriteria().setUserId(user.getId()),
                new SortCriteria(1, true));
        JsonArrayBuilder groups = Json.createArrayBuilder();
        for (GroupDto groupDto : groupDtoList) {
            groups.add(groupDto.getName());
        }

        DocumentDao documentDao = new DocumentDao();
        TagDao tagDao = new TagDao();
        FileDao fileDao = new FileDao();
        int documentCount = documentDao.findByUserId(user.getId()).size();
        int tagCount = tagDao.findByUserId(user.getId()).size();
        int fileCount = fileDao.findByUserId(user.getId()).size();

        User manager = user.getManagerId() != null ? userDao.getById(user.getManagerId()) : null;
        if (manager != null && manager.getDeleteDate() != null) {
            manager = null;
        }
        RoleBaseFunctionDao roleBaseFunctionDao = new RoleBaseFunctionDao();
        Set<String> targetBaseFunctions = roleBaseFunctionDao.findByRoleId(Sets.newHashSet(user.getRoleId()));
        boolean isTargetAdmin = targetBaseFunctions != null && targetBaseFunctions.contains(BaseFunction.ADMIN.name());

        boolean canViewStorage = isAdmin || isSelf;
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("username", user.getUsername())
                .add("name", JsonUtil.nullable(user.getName()))
                .add("job_title", JsonUtil.nullable(user.getJobTitle()))
                .add("groups", groups)
                .add("email", user.getEmail())
                .add("totp_enabled", user.getTotpKey() != null)
                .add("can_view_storage", canViewStorage)
                .add("disabled", user.getDisableDate() != null)
                .add("is_admin", isTargetAdmin)
                .add("auth_source", user.getAuthSource() != null ? user.getAuthSource() : "INTERNAL")
                .add("is_ldap", "LDAP".equals(user.getAuthSource()))
                .add("manager_username", JsonUtil.nullable(manager != null ? manager.getUsername() : null))
                .add("manager_name", JsonUtil.nullable(manager != null ? manager.getName() : null));
        if (canViewStorage) {
            response.add("storage_quota", user.getStorageQuota())
                    .add("storage_current", user.getStorageCurrent())
                    .add("document_count", documentCount)
                    .add("tag_count", tagCount)
                    .add("file_count", fileCount);
        } else {
            response.addNull("storage_quota")
                    .addNull("storage_current");
        }
        if (user.getJobRank() != null) {
            response.add("job_rank", user.getJobRank());
        } else {
            response.addNull("job_rank");
        }
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Returns all active users.
     *
     * @api {get} /user/list Get users
     * @apiName GetUserList
     * @apiGroup User
     * @apiParam {Number} sort_column Column index to sort on
     * @apiParam {Boolean} asc If true, sort in ascending order
     * @apiParam {String} group Filter on this group
     * @apiSuccess {Object[]} users List of users
     * @apiSuccess {String} users.id ID
     * @apiSuccess {String} users.username Username
     * @apiSuccess {String} users.email E-mail
     * @apiSuccess {Boolean} users.totp_enabled True if TOTP authentication is enabled
     * @apiSuccess {Number} users.storage_quota Storage quota (in bytes)
     * @apiSuccess {Number} users.storage_current Quota used (in bytes)
     * @apiSuccess {Number} users.create_date Create date (timestamp)
     * @apiSuccess {Number} users.disabled True if the user is disabled
     * @apiError (client) ForbiddenError Access denied
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @param sortColumn Sort index
     * @param asc If true, ascending sorting, else descending
     * @param groupName Only return users from this group
     * @return Response
     */
    @GET
    @Path("list")
    public Response list(
            @QueryParam("sort_column") Integer sortColumn,
            @QueryParam("asc") Boolean asc,
            @QueryParam("group") String groupName) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        JsonArrayBuilder users = Json.createArrayBuilder();
        SortCriteria sortCriteria = new SortCriteria(sortColumn, asc);

        // Validate the group
        String groupId = null;
        if (!Strings.isNullOrEmpty(groupName)) {
            GroupDao groupDao = new GroupDao();
            Group group = groupDao.getActiveByName(groupName);
            if (group != null) {
                groupId = group.getId();
            }
        }

        UserDao userDao = new UserDao();
        boolean isAdmin = hasBaseFunction(BaseFunction.ADMIN);
        com.sismics.docs.core.util.OrgScopeUtil.OrgScope orgScope = isAdmin
                ? com.sismics.docs.core.util.OrgScopeUtil.OrgScope.UNRESTRICTED
                : com.sismics.docs.core.util.OrgScopeUtil.computeForNonAdmin(principal.getId());
        List<UserDto> userDtoList = userDao.findByCriteria(
                new UserCriteria().setGroupId(groupId).setExcludeDisabled(!isAdmin),
                sortCriteria);

        // Batch load active group memberships (all + ORG) in a single query for org-level filtering & directory tree
        java.util.Map<String, java.util.List<String>> userOrgGroupIdsMap = new java.util.HashMap<>();
        java.util.Map<String, java.util.List<String>> userAllGroupIdsMap = new java.util.HashMap<>();
        @SuppressWarnings("unchecked")
        List<Object[]> membershipRows = com.sismics.util.context.ThreadLocalContext.get().getEntityManager()
                .createNativeQuery("select ug.UGP_IDUSER_C, ug.UGP_IDGROUP_C, g.GRP_ORGLEVEL_N from T_USER_GROUP ug "
                        + "join T_GROUP g on g.GRP_ID_C = ug.UGP_IDGROUP_C "
                        + "where ug.UGP_DELETEDATE_D is null and g.GRP_DELETEDATE_D is null")
                .getResultList();
        for (Object[] row : membershipRows) {
            String uid = (String) row[0];
            String gid = (String) row[1];
            int lvl = row[2] != null ? ((Number) row[2]).intValue() : 0;
            if (!isAdmin && orgScope.isRestricted() && !orgScope.isGroupVisible(gid, lvl)) {
                continue;
            }
            userAllGroupIdsMap.computeIfAbsent(uid, k -> new java.util.ArrayList<>()).add(gid);
            if (lvl > 0) {
                userOrgGroupIdsMap.computeIfAbsent(uid, k -> new java.util.ArrayList<>()).add(gid);
            }
        }

        for (UserDto userDto : userDtoList) {
            if (Constants.GUEST_USER_ID.equals(userDto.getId()) || "guest".equalsIgnoreCase(userDto.getUsername())) {
                continue;
            }
            if (!isAdmin && !orgScope.isUserVisible(userDto.getId())) {
                continue;
            }
            boolean isSelf = principal.getId() != null && principal.getId().equals(userDto.getId());
            JsonArrayBuilder orgGroupIds = Json.createArrayBuilder();
            for (String ogid : userOrgGroupIdsMap.getOrDefault(userDto.getId(), java.util.Collections.emptyList())) {
                orgGroupIds.add(ogid);
            }
            JsonArrayBuilder allGroupIds = Json.createArrayBuilder();
            for (String agid : userAllGroupIdsMap.getOrDefault(userDto.getId(), java.util.Collections.emptyList())) {
                allGroupIds.add(agid);
            }
            JsonObjectBuilder userBuilder = Json.createObjectBuilder()
                    .add("id", userDto.getId())
                    .add("username", userDto.getUsername())
                    .add("name", JsonUtil.nullable(userDto.getName()))
                    .add("job_title", JsonUtil.nullable(userDto.getJobTitle()))
                    .add("email", userDto.getEmail())
                    .add("totp_enabled", userDto.getTotpKey() != null)
                    .add("create_date", userDto.getCreateTimestamp())
                    .add("disabled", userDto.getDisableTimestamp() != null)
                    .add("auth_source", userDto.getAuthSource() != null ? userDto.getAuthSource() : "INTERNAL")
                    .add("is_ldap", "LDAP".equals(userDto.getAuthSource()))
                    .add("org_group_ids", orgGroupIds)
                    .add("group_ids", allGroupIds);
            if (isAdmin || isSelf) {
                userBuilder.add("storage_quota", userDto.getStorageQuota())
                        .add("storage_current", userDto.getStorageCurrent());
            } else {
                userBuilder.addNull("storage_quota")
                        .addNull("storage_current");
            }
            if (userDto.getJobRank() != null) {
                userBuilder.add("job_rank", userDto.getJobRank());
            } else {
                userBuilder.addNull("job_rank");
            }
            users.add(userBuilder);
        }

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("users", users);
        return Response.ok().entity(response.build()).build();
    }

    private Integer parseAndValidateJobRank(String jobRankStr) {
        if (StringUtils.isBlank(jobRankStr)) {
            return null;
        }
        try {
            int rank = Integer.parseInt(jobRankStr.trim());
            if (rank < 1 || rank > 10) {
                throw new ClientException("ValidationError", "job_rank must be between 1 and 10");
            }
            return rank;
        } catch (NumberFormatException e) {
            throw new ClientException("ValidationError", "job_rank must be an integer between 1 and 10");
        }
    }

    private jakarta.json.JsonObject parseJsonObjectOrEmpty(String raw) {
        if (StringUtils.isBlank(raw)) {
            return Json.createObjectBuilder().build();
        }
        try (jakarta.json.JsonReader reader = Json.createReader(new java.io.StringReader(raw))) {
            return reader.readObject();
        } catch (Exception e) {
            return Json.createObjectBuilder().build();
        }
    }

    /**
     * Returns all active sessions.
     *
     * @api {get} /user/session Get active sessions
     * @apiDescription This resource lists all active token which can be used to log in to the current user account.
     * @apiName GetUserSession
     * @apiGroup User
     * @apiSuccess {Object[]} sessions List of sessions
     * @apiSuccess {Number} create_date Create date of this token
     * @apiSuccess {String} ip IP used to log in
     * @apiSuccess {String} user_agent User agent used to log in
     * @apiSuccess {Number} last_connection_date Last connection date (timestamp)
     * @apiSuccess {Boolean} current If true, this token is the current one
     * @apiError (client) ForbiddenError Access denied
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @GET
    @Path("session")
    public Response session() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkNotDelegating();

        // Get the value of the session token
        String authToken = getAuthToken();

        JsonArrayBuilder sessions = Json.createArrayBuilder();

        // The guest user cannot see other sessions
        if (!principal.isGuest()) {
            AuthenticationTokenDao authenticationTokenDao = new AuthenticationTokenDao();
            for (AuthenticationToken authenticationToken : authenticationTokenDao.getByUserId(principal.getId())) {
                if (AuthenticationTokenDao.REVOKED_DELEGATION_MARKER.equals(authenticationToken.getDelegateUserId())) {
                    continue;
                }
                JsonObjectBuilder session = Json.createObjectBuilder()
                        .add("create_date", authenticationToken.getCreationDate().getTime())
                        .add("ip", JsonUtil.nullable(authenticationToken.getIp()))
                        .add("user_agent", JsonUtil.nullable(authenticationToken.getUserAgent()));
                if (authenticationToken.getLastConnectionDate() != null) {
                    session.add("last_connection_date", authenticationToken.getLastConnectionDate().getTime());
                }
                session.add("current", authenticationToken.getId().equals(authToken));
                sessions.add(session);
            }
        }

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("sessions", sessions);
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Deletes all active sessions except the one used for this request.
     *
     * @api {delete} /user/session Delete all sessions
     * @apiDescription This resource deletes all active token linked to this account, except the one used to make this request.
     * @apiName DeleteUserSession
     * @apiGroup User
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied or connected as guest
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @DELETE
    @Path("session")
    public Response deleteSession() {
        if (!authenticate() || principal.isGuest()) {
            throw new ForbiddenClientException();
        }
        checkNotDelegating();

        // Get the value of the session token
        String authToken = getAuthToken();

        // Remove other tokens
        AuthenticationTokenDao authenticationTokenDao = new AuthenticationTokenDao();
        if (authToken != null) {
            authenticationTokenDao.deleteByUserId(principal.getId(), authToken);
        } else {
            authenticationTokenDao.deleteByUserId(principal.getId());
        }

        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Mark the onboarding experience as passed.
     *
     * @api {post} /user/onboarded Mark the onboarding experience as passed
     * @apiDescription Once the onboarding experience has been passed by the user, this resource prevent it from being displayed again.
     * @apiName PostUserOnboarded
     * @apiGroup User
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiPermission user
     * @apiVersion 1.7.0
     *
     * @return Response
     */
    @POST
    @Path("onboarded")
    public Response onboarded() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        // Save it
        UserDao userDao = new UserDao();
        User user = userDao.getActiveByUsername(principal.getName());
        user.setOnboarding(false);
        userDao.updateOnboarding(user);

        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Enable time-based one-time password.
     *
     * @api {post} /user/enable_totp Enable TOTP authentication
     * @apiDescription This resource enables the Time-based One-time Password authentication.
     * All following login will need a validation code generated from the given secret seed.
     * @apiName PostUserEnableTotp
     * @apiGroup User
     * @apiSuccess {String} secret Secret TOTP seed to initiate the algorithm
     * @apiError (client) ForbiddenError Access denied or connected as guest
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @POST
    @Path("enable_totp")
    public Response enableTotp() {
        if (!authenticate() || principal.isGuest()) {
            throw new ForbiddenClientException();
        }
        checkNotDelegating();
        checkNotImpersonatingForSensitiveAction();

        // Create a new TOTP key
        GoogleAuthenticator gAuth = new GoogleAuthenticator();
        final GoogleAuthenticatorKey key = gAuth.createCredentials();

        // Save it
        UserDao userDao = new UserDao();
        User user = userDao.getActiveByUsername(principal.getName());
        user.setTotpKey(key.getKey());
        userDao.update(user, principal.getId());

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("secret", key.getKey());
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Test time-based one-time password.
     *
     * @api {post} /user/test_totp Test TOTP authentication
     * @apiDescription Test a TOTP validation code.
     * @apiName PostUserTestTotp
     * @apiParam {String} code TOTP validation code
     * @apiGroup User
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError The validation code is not valid or access denied
     * @apiPermission user
     * @apiVersion 1.6.0
     *
     * @return Response
     */
    @POST
    @Path("test_totp")
    public Response testTotp(@FormParam("code") String validationCodeStr) {
        if (!authenticate() || principal.isGuest()) {
            throw new ForbiddenClientException();
        }
        checkNotDelegating();

        // Get the user
        UserDao userDao = new UserDao();
        User user = userDao.getActiveByUsername(principal.getName());

        // Test the validation code
        if (user.getTotpKey() != null) {
            int validationCode = ValidationUtil.validateInteger(validationCodeStr, "code");
            GoogleAuthenticator googleAuthenticator = new GoogleAuthenticator();
            if (!googleAuthenticator.authorize(user.getTotpKey(), validationCode)) {
                throw new ForbiddenClientException();
            }
        }

        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Disable time-based one-time password for the current user.
     *
     * @api {post} /user/disable_totp Disable TOTP authentication for the current user
     * @apiName PostUserDisableTotp
     * @apiGroup User
     * @apiParam {String{1..100}} password Password
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied or connected as guest
     * @apiError (client) ValidationError Validation error
     * @apiPermission user
     * @apiVersion 1.5.0
     *
     * @param password Password
     * @return Response
     */
    @POST
    @Path("disable_totp")
    public Response disableTotp(@FormParam("password") String password) {
        if (!authenticate() || principal.isGuest()) {
            throw new ForbiddenClientException();
        }
        checkNotDelegating();
        checkNotImpersonatingForSensitiveAction();

        // Validate the input data
        password = ValidationUtil.validateLength(password, "password", 1, 100, false);

        // Check the password and get the user
        UserDao userDao = new UserDao();
        User user = userDao.authenticate(principal.getName(), password);
        if (user == null) {
            throw new ForbiddenClientException();
        }

        // Remove the TOTP key
        user.setTotpKey(null);
        userDao.update(user, principal.getId());

        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Create a key to reset a password and send it by email.
     *
     * @api {post} /user/password_lost Create a key to reset a password and send it by email
     * @apiName PostUserPasswordLost
     * @apiGroup User
     * @apiParam {String} username Username
     * @apiSuccess {String} status Status OK
     * @apiError (client) ValidationError Validation error
     * @apiPermission none
     * @apiVersion 1.5.0
     *
     * @param username Username
     * @return Response
     */
    @POST
    @Path("password_lost")
    @Produces(MediaType.APPLICATION_JSON)
    public Response passwordLost(@FormParam("username") String username) {
        authenticate();

        // Validate input data
        ValidationUtil.validateStringNotBlank("username", username);

        // Prepare response
        Response response = Response.ok().entity(Json.createObjectBuilder()
                .add("status", "ok")
                .build()).build();

        // Check for user existence
        UserDao userDao = new UserDao();
        List<UserDto> userDtoList = userDao.findByCriteria(new UserCriteria().setUserName(username), null);
        if (userDtoList.isEmpty()) {
            return response;
        }
        UserDto user = userDtoList.get(0);
        if ("LDAP".equals(user.getAuthSource())) {
            throw new ClientException("LdapUserPasswordResetForbidden", "Password reset is not supported for LDAP accounts");
        }

        // Create the password recovery key
        PasswordRecoveryDao passwordRecoveryDao = new PasswordRecoveryDao();
        PasswordRecovery passwordRecovery = new PasswordRecovery();
        passwordRecovery.setUsername(user.getUsername());
        passwordRecoveryDao.create(passwordRecovery);

        // Fire a password lost event
        PasswordLostEvent passwordLostEvent = new PasswordLostEvent();
        passwordLostEvent.setUser(user);
        passwordLostEvent.setPasswordRecovery(passwordRecovery);
        AppContext.getInstance().getMailEventBus().post(passwordLostEvent);

        // Always return OK
        return response;
    }

    /**
     * Reset the user's password.
     *
     * @api {post} /user/password_reset Reset the user's password
     * @apiName PostUserPasswordReset
     * @apiGroup User
     * @apiParam {String} key Password recovery key
     * @apiParam {String} password New password
     * @apiSuccess {String} status Status OK
     * @apiError (client) KeyNotFound Password recovery key not found
     * @apiError (client) ValidationError Validation error
     * @apiPermission none
     * @apiVersion 1.5.0
     *
     * @param passwordResetKey Password reset key
     * @param password New password
     * @return Response
     */
    @POST
    @Path("password_reset")
    @Produces(MediaType.APPLICATION_JSON)
    public Response passwordReset(
            @FormParam("key") String passwordResetKey,
            @FormParam("password") String password) {
        authenticate();

        // Validate input data
        ValidationUtil.validateRequired("key", passwordResetKey);
        password = ValidationUtil.validateLength(password, "password", 8, 50, true);

        // Load the password recovery key
        PasswordRecoveryDao passwordRecoveryDao = new PasswordRecoveryDao();
        PasswordRecovery passwordRecovery = passwordRecoveryDao.getActiveById(passwordResetKey);
        if (passwordRecovery == null) {
            throw new ClientException("KeyNotFound", "Password recovery key not found");
        }

        UserDao userDao = new UserDao();
        User user = userDao.getActiveByUsername(passwordRecovery.getUsername());
        if (user != null && "LDAP".equals(user.getAuthSource())) {
            throw new ClientException("LdapUserPasswordResetForbidden", "Password reset is not supported for LDAP accounts");
        }

        // Change the password
        user.setPassword(password);
        user = userDao.updatePassword(user, principal.getId());

        // Deletes password recovery requests
        passwordRecoveryDao.deleteActiveByLogin(user.getUsername());

        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Impersonate another non-admin active user (ADMIN only).
     *
     * @param username Target username
     * @return Response
     */
    @POST
    @Path("{username: [a-zA-Z0-9_@.-]+}/impersonate")
    public Response impersonate(@PathParam("username") String username) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        checkNotApiKeyForSensitiveAction();

        if (isImpersonating()) {
            throw new ClientException("AlreadyImpersonating", "Cannot impersonate another user while already impersonating");
        }

        UserDao userDao = new UserDao();
        User targetUser = userDao.getActiveByUsername(username);
        if (targetUser == null) {
            throw new ClientException("UserNotFound", "The user does not exist");
        }
        if (targetUser.getDisableDate() != null) {
            throw new ClientException("UserDisabled", "Cannot impersonate a disabled user");
        }
        if (Constants.GUEST_USER_ID.equals(targetUser.getId()) || Constants.GUEST_USER_ID.equals(targetUser.getUsername())) {
            throw new ClientException("ImpersonationNotAllowed", "Cannot impersonate the guest user");
        }
        if (targetUser.getId().equals(principal.getId())) {
            throw new ClientException("ImpersonationNotAllowed", "Cannot impersonate yourself");
        }

        RoleBaseFunctionDao roleBaseFunctionDao = new RoleBaseFunctionDao();
        Set<String> targetFunctions = roleBaseFunctionDao.findByRoleId(Sets.newHashSet(targetUser.getRoleId()));
        if (targetFunctions != null && targetFunctions.contains(BaseFunction.ADMIN.name())) {
            throw new ClientException("ImpersonationNotAllowed", "Cannot impersonate an administrator account");
        }

        String ip = request.getHeader("x-forwarded-for");
        if (Strings.isNullOrEmpty(ip)) {
            ip = request.getRemoteAddr();
        }

        AuthenticationTokenDao authenticationTokenDao = new AuthenticationTokenDao();
        AuthenticationToken impersonationToken = new AuthenticationToken()
                .setUserId(targetUser.getId())
                .setImpersonatorUserId(principal.getId())
                .setLongLasted(false)
                .setIp(StringUtils.abbreviate(ip, 45))
                .setUserAgent(StringUtils.abbreviate(request.getHeader("user-agent"), 1000));
        String token = authenticationTokenDao.create(impersonationToken);

        AuditLogUtil.create(targetUser, AuditLogType.UPDATE, principal.getId(),
                "Impersonate start: " + principal.getName() + " -> " + targetUser.getUsername());

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok")
                .add("username", targetUser.getUsername())
                .add("name", JsonUtil.nullable(targetUser.getName()));
        NewCookie cookie = new NewCookie(TokenBasedSecurityFilter.COOKIE_NAME, token, "/", null, null, -1, false);
        return Response.ok().entity(response.build()).cookie(cookie).build();
    }

    /**
     * Revert an active impersonation session back to the original administrator.
     *
     * @return Response
     */
    @POST
    @Path("impersonate/revert")
    public Response revertImpersonation() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }

        AuthenticationToken currentToken = getCurrentAuthToken();
        if (currentToken == null || Strings.isNullOrEmpty(currentToken.getImpersonatorUserId())) {
            throw new ClientException("NotImpersonating", "Current session is not an impersonation session");
        }

        UserDao userDao = new UserDao();
        User impersonator = userDao.getById(currentToken.getImpersonatorUserId());
        AuthenticationTokenDao authenticationTokenDao = new AuthenticationTokenDao();

        if (impersonator == null || impersonator.getDeleteDate() != null || impersonator.getDisableDate() != null) {
            try {
                authenticationTokenDao.delete(currentToken.getId());
            } catch (Exception ignored) {
            }
            throw new ForbiddenClientException();
        }

        Set<String> impersonatorFunctions = getEffectiveBaseFunctions(impersonator);
        if (impersonatorFunctions == null || !impersonatorFunctions.contains(BaseFunction.ADMIN.name())) {
            try {
                authenticationTokenDao.delete(currentToken.getId());
            } catch (Exception ignored) {
            }
            throw new ForbiddenClientException();
        }

        User impersonatedUser = userDao.getById(principal.getId());

        // Delete the impersonation token
        try {
            authenticationTokenDao.delete(currentToken.getId());
        } catch (Exception e) {
            throw new ServerException("AuthenticationTokenError", "Error deleting impersonation token: " + currentToken.getId(), e);
        }

        // Create a fresh session token for the original administrator
        String ip = request.getHeader("x-forwarded-for");
        if (Strings.isNullOrEmpty(ip)) {
            ip = request.getRemoteAddr();
        }
        AuthenticationToken restoredToken = new AuthenticationToken()
                .setUserId(impersonator.getId())
                .setLongLasted(false)
                .setIp(StringUtils.abbreviate(ip, 45))
                .setUserAgent(StringUtils.abbreviate(request.getHeader("user-agent"), 1000));
        String newToken = authenticationTokenDao.create(restoredToken);

        if (impersonatedUser != null) {
            AuditLogUtil.create(impersonatedUser, AuditLogType.UPDATE, impersonator.getId(),
                    "Impersonate end: " + impersonator.getUsername() + " <- " + impersonatedUser.getUsername());
        }

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok")
                .add("username", impersonator.getUsername())
                .add("name", JsonUtil.nullable(impersonator.getName()));
        NewCookie cookie = new NewCookie(TokenBasedSecurityFilter.COOKIE_NAME, newToken, "/", null, null, -1, false);
        return Response.ok().entity(response.build()).cookie(cookie).build();
    }

    /**
     * Returns the current authentication token entity if present.
     */
    private AuthenticationToken getCurrentAuthToken() {
        String authToken = getAuthToken();
        if (authToken == null) {
            return null;
        }
        return new AuthenticationTokenDao().get(authToken);
    }

    /**
     * Resolves a user's effective base functions (direct role + all inherited group roles recursively),
     * matching {@link com.sismics.util.filter.SecurityFilter}.
     */
    private Set<String> getEffectiveBaseFunctions(User user) {
        Set<String> roleIds = Sets.newHashSet();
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
        return new RoleBaseFunctionDao().findByRoleId(roleIds);
    }

    /**
     * Returns true if the current session is impersonating another user.
     */
    private boolean isImpersonating() {
        AuthenticationToken token = getCurrentAuthToken();
        return token != null && !Strings.isNullOrEmpty(token.getImpersonatorUserId());
    }

    /**
     * Blocks security-sensitive account modifications during an impersonation session or API key auth.
     */
    private void checkNotImpersonatingForSensitiveAction() {
        checkNotApiKeyForSensitiveAction();
        if (isImpersonating()) {
            throw new jakarta.ws.rs.WebApplicationException(
                    Response.status(Response.Status.FORBIDDEN)
                            .entity(Json.createObjectBuilder()
                                    .add("type", "ImpersonationActionForbidden")
                                    .add("message", "This action is not allowed while impersonating another user")
                                    .build())
                            .build());
        }
    }

    /**
     * Returns the authentication token value.
     *
     * @return Token value
     */
    private String getAuthToken() {
        if (request.getCookies() != null) {
            for (Cookie cookie : request.getCookies()) {
                if (TokenBasedSecurityFilter.COOKIE_NAME.equals(cookie.getName())
                        && !Strings.isNullOrEmpty(cookie.getValue())) {
                    return cookie.getValue();
                }
            }
        }
        String authHeader = request.getHeader("Authorization");
        if (authHeader != null && authHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
            String bearer = authHeader.substring(7).trim();
            if (!bearer.isEmpty()) {
                return bearer;
            }
        }
        return null;
    }

    /**
     * Send the events about documents and files being deleted.
     * @param documentList A document list
     * @param fileList A file list
     */
    private void sendDeletionEvents(List<Document> documentList, List<File> fileList) {
        // Raise deleted events for documents
        for (Document document : documentList) {
            DocumentDeletedAsyncEvent documentDeletedAsyncEvent = new DocumentDeletedAsyncEvent();
            documentDeletedAsyncEvent.setUserId(principal.getId());
            documentDeletedAsyncEvent.setDocumentId(document.getId());
            ThreadLocalContext.get().addAsyncEvent(documentDeletedAsyncEvent);
        }

        // Raise deleted events for files (don't bother sending document updated event)
        for (File file : fileList) {
            FileDeletedAsyncEvent fileDeletedAsyncEvent = new FileDeletedAsyncEvent();
            fileDeletedAsyncEvent.setUserId(principal.getId());
            fileDeletedAsyncEvent.setFileId(file.getId());
            fileDeletedAsyncEvent.setFileSize(file.getSize());
            ThreadLocalContext.get().addAsyncEvent(fileDeletedAsyncEvent);
        }
    }

}
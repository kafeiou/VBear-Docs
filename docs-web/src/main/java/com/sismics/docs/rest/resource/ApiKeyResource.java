package com.sismics.docs.rest.resource;

import com.google.common.base.Strings;
import com.sismics.docs.core.dao.ApiKeyDao;
import com.sismics.docs.core.dao.AuthenticationTokenDao;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.model.jpa.ApiKey;
import com.sismics.docs.core.model.jpa.AuthenticationToken;
import com.sismics.docs.core.model.jpa.User;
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
import jakarta.ws.rs.core.Response;
import java.util.Date;
import java.util.List;

/**
 * Standalone API Key management REST resource.
 * - Any active non-guest user can list/create/revoke their own keys (max 20 active keys).
 * - ADMIN users can list/revoke keys for any target user via ?username=<username>.
 * - Creating or revoking API keys is blocked when authenticating via an API key or during impersonation.
 */
@Path("/apikey")
public class ApiKeyResource extends BaseResource {

    private boolean isImpersonatingSession() {
        String tokenId = null;
        if (request.getCookies() != null) {
            for (Cookie cookie : request.getCookies()) {
                if (TokenBasedSecurityFilter.COOKIE_NAME.equals(cookie.getName()) && !Strings.isNullOrEmpty(cookie.getValue())) {
                    tokenId = cookie.getValue();
                    break;
                }
            }
        }
        if (tokenId == null) {
            String auth = request.getHeader("Authorization");
            if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
                tokenId = auth.substring(7).trim();
            }
        }
        if (Strings.isNullOrEmpty(tokenId) || tokenId.startsWith(ApiKeyDao.KEY_PREFIX)) {
            return false;
        }
        AuthenticationToken token = new AuthenticationTokenDao().get(tokenId);
        return token != null && !Strings.isNullOrEmpty(token.getImpersonatorUserId());
    }

    private void checkCanManageApiKeys() {
        checkNotApiKeyForSensitiveAction();
        checkNotDelegating();
        if (isImpersonatingSession()) {
            throw new WebApplicationException(
                    Response.status(Response.Status.FORBIDDEN)
                            .entity(Json.createObjectBuilder()
                                    .add("type", "ImpersonationActionForbidden")
                                    .add("message", "This action is not allowed while impersonating another user")
                                    .build())
                            .build());
        }
    }

    /**
     * Lists active API keys for the current user (or specified username if caller is ADMIN).
     */
    @GET
    public Response list(@QueryParam("username") String username) {
        if (!authenticate() || principal.isGuest() || "guest".equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }
        checkCanManageApiKeys();

        String targetUserId = principal.getId();
        if (!Strings.isNullOrEmpty(username) && !username.equals(principal.getName())) {
            checkBaseFunction(BaseFunction.ADMIN);
            User targetUser = new UserDao().getActiveByUsername(username);
            if (targetUser == null) {
                throw new NotFoundException();
            }
            targetUserId = targetUser.getId();
        }

        List<ApiKey> keys = new ApiKeyDao().findActiveByUserId(targetUserId);
        Date now = new Date();
        JsonArrayBuilder arr = Json.createArrayBuilder();
        for (ApiKey k : keys) {
            boolean expired = k.getExpiresDate() != null && k.getExpiresDate().before(now);
            arr.add(Json.createObjectBuilder()
                    .add("id", k.getId())
                    .add("name", k.getName())
                    .add("key_prefix", k.getKeyPrefix())
                    .add("create_date", k.getCreateDate().getTime())
                    .add("expires_date", k.getExpiresDate() != null ? Json.createValue(k.getExpiresDate().getTime()) : jakarta.json.JsonValue.NULL)
                    .add("last_used_date", k.getLastUsedDate() != null ? Json.createValue(k.getLastUsedDate().getTime()) : jakarta.json.JsonValue.NULL)
                    .add("expired", expired));
        }

        return Response.ok().entity(Json.createObjectBuilder()
                .add("keys", arr)
                .add("max_keys", ApiKeyDao.MAX_ACTIVE_KEYS_PER_USER)
                .build()).build();
    }

    /**
     * Creates a new personal API key. Plaintext key is returned ONCE in this response.
     */
    @POST
    public Response create(
            @FormParam("name") String name,
            @FormParam("expires_in_days") Integer expiresInDays) {
        if (!authenticate() || principal.isGuest() || "guest".equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }
        checkCanManageApiKeys();

        name = ValidationUtil.validateLength(name, "name", 1, 100, false);

        ApiKeyDao apiKeyDao = new ApiKeyDao();
        if (apiKeyDao.countActiveByUserId(principal.getId()) >= ApiKeyDao.MAX_ACTIVE_KEYS_PER_USER) {
            throw new ClientException("ApiKeyLimitReached", "Maximum number of active API keys reached (" + ApiKeyDao.MAX_ACTIVE_KEYS_PER_USER + ")");
        }

        Date expiresDate = null;
        if (expiresInDays != null && expiresInDays > 0) {
            if (expiresInDays > 3650) {
                throw new ClientException("ValidationError", "expires_in_days must be between 1 and 3650");
            }
            expiresDate = new Date(System.currentTimeMillis() + expiresInDays.longValue() * 86400L * 1000L);
        } else if (expiresInDays != null && expiresInDays < 0) {
            throw new ClientException("ValidationError", "expires_in_days must be positive");
        }

        String plaintext = ApiKeyDao.generatePlaintextKey();
        ApiKey apiKey = new ApiKey()
                .setUserId(principal.getId())
                .setName(name)
                .setKeyPrefix(ApiKeyDao.extractDisplayPrefix(plaintext))
                .setKeyHash(ApiKeyDao.sha256Hex(plaintext))
                .setExpiresDate(expiresDate);
        apiKeyDao.create(apiKey, principal.getId());

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("id", apiKey.getId())
                .add("name", apiKey.getName())
                .add("key", plaintext)
                .add("key_prefix", apiKey.getKeyPrefix())
                .add("create_date", apiKey.getCreateDate().getTime())
                .add("expires_date", expiresDate != null ? Json.createValue(expiresDate.getTime()) : jakarta.json.JsonValue.NULL);
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Revokes an active API key (owner or ADMIN).
     */
    @DELETE
    @Path("{id: [a-z0-9\\-]+}")
    public Response revoke(@PathParam("id") String id) {
        if (!authenticate() || principal.isGuest() || "guest".equalsIgnoreCase(principal.getName())) {
            throw new ForbiddenClientException();
        }
        checkCanManageApiKeys();

        ApiKeyDao apiKeyDao = new ApiKeyDao();
        ApiKey apiKey = apiKeyDao.getActiveById(id);
        if (apiKey == null) {
            throw new NotFoundException();
        }
        if (!apiKey.getUserId().equals(principal.getId()) && !hasBaseFunction(BaseFunction.ADMIN)) {
            throw new ForbiddenClientException();
        }

        apiKeyDao.revoke(id, principal.getId());
        return Response.ok().entity(Json.createObjectBuilder().add("status", "ok").build()).build();
    }
}

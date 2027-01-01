package com.sismics.util.filter;

import com.sismics.docs.core.constant.Constants;
import com.sismics.docs.core.dao.ApiKeyDao;
import com.sismics.docs.core.dao.AuthenticationTokenDao;
import com.sismics.docs.core.dao.GroupDao;
import com.sismics.docs.core.dao.RoleBaseFunctionDao;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.dao.UserDelegationDao;
import com.sismics.docs.core.dao.criteria.GroupCriteria;
import com.sismics.docs.core.dao.dto.GroupDto;
import com.sismics.docs.core.model.jpa.ApiKey;
import com.sismics.docs.core.model.jpa.AuthenticationToken;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.model.jpa.UserDelegation;
import com.sismics.docs.core.util.TransactionUtil;
import com.sismics.util.context.ThreadLocalContext;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.text.MessageFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * This filter is used to authenticate the user having an active session via an authentication token stored in database.
 * The filter extracts the authentication token stored in a cookie.
 * If the cookie exists and the token is valid, the filter injects a UserPrincipal into a request attribute.
 * If not, the user is anonymous, and the filter injects a AnonymousPrincipal into the request attribute.
 *
 * @author jtremeaux
 */
public class TokenBasedSecurityFilter extends SecurityFilter {
    /**
     * Name of the cookie used to store the authentication token.
     */
    public static final String COOKIE_NAME = "auth_token";

    /**
     * Lifetime of the authentication token in seconds, since login.
     */
    public static final int TOKEN_LONG_LIFETIME = 3600 * 24 * 365 * 20;
    
    /**
     * Lifetime of the authentication token in seconds, since last connection.
     */
    private static final int TOKEN_SESSION_LIFETIME = 3600 * 24;

    /**
     * Extracts and returns an authentication token from cookies or Authorization: Bearer header.
     *
     * @param request HTTP servlet request
     * @return nullable auth token
     */
    private String extractAuthToken(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (COOKIE_NAME.equals(cookie.getName()) && !cookie.getValue().isEmpty()) {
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
     * Deletes an expired or revoked authentication token idempotently.
     *
     * @param dao AuthenticationTokenDao
     * @param authTokenID auth token ID
     */
    private void handleExpiredToken(AuthenticationTokenDao dao, String authTokenID) {
        try {
            dao.deleteIfExists(authTokenID);
            TransactionUtil.commit();
        } catch (Exception e) {
            if (LOG.isErrorEnabled()) {
                LOG.error(MessageFormat.format("Error deleting authentication token {0} ", authTokenID), e);
            }
            // Recover a clean active transaction so downstream handlers (e.g. GET /api/user
            // returning anonymous=true) do not fail with HTTP 500 on a rolled-back transaction.
            try {
                jakarta.persistence.EntityManager em = ThreadLocalContext.get().getEntityManager();
                if (em != null && em.isOpen()) {
                    jakarta.persistence.EntityTransaction tx = em.getTransaction();
                    if (tx != null && tx.isActive()) {
                        tx.rollback();
                    }
                    em.clear();
                    if (tx != null && !tx.isActive()) {
                        tx.begin();
                    }
                }
            } catch (Exception re) {
                LOG.error("Error recovering transaction after expired token cleanup failure", re);
            }
        }
    }

    /**
     * Returns true if the token is expired.
     * 
     * @param authenticationToken Authentication token
     * @return Token expired
     */
    private boolean isTokenExpired(AuthenticationToken authenticationToken) {
        final long now = new Date().getTime();
        final long creationDate = authenticationToken.getCreationDate().getTime();
        if (authenticationToken.isLongLasted()) {
            return now >= creationDate + ((long) TOKEN_LONG_LIFETIME) * 1000L;
        } else {
            long date = authenticationToken.getLastConnectionDate() != null ?
                    authenticationToken.getLastConnectionDate().getTime() : creationDate;
            return now >= date + ((long) TOKEN_SESSION_LIFETIME) * 1000L;
        }
    }

    @Override
    protected User authenticate(HttpServletRequest request) {
        // Get the value of the client authentication token (Cookie or Authorization: Bearer)
        String authTokenId = extractAuthToken(request);
        if (authTokenId == null) {
            return null;
        }

        // Standalone API key authentication (fbv_...)
        if (authTokenId.startsWith(ApiKeyDao.KEY_PREFIX)) {
            ApiKeyDao apiKeyDao = new ApiKeyDao();
            ApiKey apiKey = apiKeyDao.findActiveByHash(ApiKeyDao.sha256Hex(authTokenId));
            if (apiKey == null) {
                return null;
            }
            User user = new UserDao().getById(apiKey.getUserId());
            if (user == null || user.getDeleteDate() != null || user.getDisableDate() != null
                    || "guest".equalsIgnoreCase(user.getUsername())) {
                return null;
            }
            apiKeyDao.touchLastUsedThrottled(apiKey);
            request.setAttribute(API_KEY_AUTH_ATTRIBUTE, Boolean.TRUE);
            return user;
        }

        // Skip DB lookup for non-session Bearer tokens (e.g. external HS256 JWTs from OnlyOffice callbacks)
        if (authTokenId.length() > 128 || authTokenId.indexOf('.') >= 0) {
            return null;
        }

        // Get the corresponding server token
        AuthenticationTokenDao authTokenDao = new AuthenticationTokenDao();
        AuthenticationToken authToken = authTokenDao.get(authTokenId);
        if (authToken == null) {
            return null;
        }

        if (isTokenExpired(authToken)) {
            handleExpiredToken(authTokenDao, authTokenId);
            return null;
        }

        User user = new UserDao().getById(authToken.getUserId());
        if (user == null || user.getDeleteDate() != null || user.getDisableDate() != null) {
            handleExpiredToken(authTokenDao, authTokenId);
            if (authToken.getDelegateUserId() != null && !authToken.getDelegateUserId().isEmpty()) {
                request.setAttribute(DELEGATION_EXPIRED_ATTRIBUTE, Boolean.TRUE);
            }
            return null;
        }

        // Validate active user delegation on every request when token is a delegation session
        if (authToken.getDelegateUserId() != null && !authToken.getDelegateUserId().isEmpty()) {
            if (AuthenticationTokenDao.REVOKED_DELEGATION_MARKER.equals(authToken.getDelegateUserId())) {
                handleExpiredToken(authTokenDao, authTokenId);
                request.setAttribute(DELEGATION_EXPIRED_ATTRIBUTE, Boolean.TRUE);
                return null;
            }
            UserDao userDao = new UserDao();
            User delegateActor = userDao.getById(authToken.getDelegateUserId());
            UserDelegation delegation = delegateActor != null
                    ? new UserDelegationDao().findByPair(user.getId(), delegateActor.getId())
                    : null;
            Date now = new Date();
            boolean valid = delegateActor != null
                    && delegateActor.getDeleteDate() == null
                    && delegateActor.getDisableDate() == null
                    && !Constants.GUEST_USER_ID.equals(user.getId())
                    && !Constants.GUEST_USER_ID.equals(delegateActor.getId())
                    && !isUserAdmin(user)
                    && !isUserAdmin(delegateActor)
                    && delegation != null
                    && delegation.isFullScope()
                    && delegation.isEffectiveAt(now);
            if (!valid) {
                handleExpiredToken(authTokenDao, authTokenId);
                request.setAttribute(DELEGATION_EXPIRED_ATTRIBUTE, Boolean.TRUE);
                return null;
            }
            request.setAttribute(DELEGATE_ACTOR_ID_ATTRIBUTE, delegateActor.getId());
            request.setAttribute(DELEGATE_ACTOR_USERNAME_ATTRIBUTE, delegateActor.getUsername());
            if (delegateActor.getName() != null) {
                request.setAttribute(DELEGATE_ACTOR_NAME_ATTRIBUTE, delegateActor.getName());
            }
            if (delegation.getEndDate() != null) {
                request.setAttribute(DELEGATION_END_DATE_ATTRIBUTE, delegation.getEndDate().getTime());
            }
            ThreadLocalContext.get().setDelegateContext(
                    delegateActor.getId(), delegateActor.getUsername(), user.getUsername());
        }

        return user;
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
        return baseFunctions != null && baseFunctions.contains("ADMIN");
    }
}

package com.sismics.util.filter;

import com.sismics.docs.core.dao.ApiKeyDao;
import com.sismics.docs.core.dao.AuthenticationTokenDao;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.model.jpa.ApiKey;
import com.sismics.docs.core.model.jpa.AuthenticationToken;
import com.sismics.docs.core.model.jpa.User;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.text.MessageFormat;
import java.util.Date;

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
     * Deletes an expired authentication token.
     *
     * @param authTokenID auth token ID
     */
    private void handleExpiredToken(AuthenticationTokenDao dao, String authTokenID) {
        try {
            dao.delete(authTokenID);
        } catch (Exception e) {
            if (LOG.isErrorEnabled())
                LOG.error(MessageFormat.format("Error deleting authentication token {0} ", authTokenID), e);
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
            return null;
        }
        return user;
    }
}

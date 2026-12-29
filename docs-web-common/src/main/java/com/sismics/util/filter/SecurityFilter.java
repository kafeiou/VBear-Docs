package com.sismics.util.filter;

import com.google.common.collect.Sets;
import com.sismics.docs.core.constant.Constants;
import com.sismics.docs.core.dao.GroupDao;
import com.sismics.docs.core.dao.RoleBaseFunctionDao;
import com.sismics.docs.core.dao.criteria.GroupCriteria;
import com.sismics.docs.core.dao.dto.GroupDto;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.service.SystemRestoreState;
import com.sismics.security.AnonymousPrincipal;
import com.sismics.security.UserPrincipal;
import org.joda.time.DateTimeZone;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.*;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * An abstract security filter for user authentication, that injects corresponding users into the request.
 * Successfully authenticated users are injected as UserPrincipal, or as AnonymousPrincipal otherwise.
 * If an user has already been authenticated for the request, no further authentication attempt is made.
 *
 * @author pacien
 * @author jtremeaux
 */
public abstract class SecurityFilter implements Filter {
    /**
     * Name of the attribute containing the principal.
     */
    public static final String PRINCIPAL_ATTRIBUTE = "principal";

    /**
     * Name of the request attribute marking API key authentication.
     */
    public static final String API_KEY_AUTH_ATTRIBUTE = "apiKeyAuth";

    /**
     * Request attributes for active user delegation sessions.
     */
    public static final String DELEGATE_ACTOR_ID_ATTRIBUTE = "delegateActorId";
    public static final String DELEGATE_ACTOR_USERNAME_ATTRIBUTE = "delegateActorUsername";
    public static final String DELEGATE_ACTOR_NAME_ATTRIBUTE = "delegateActorName";
    public static final String DELEGATION_END_DATE_ATTRIBUTE = "delegationEndDate";
    public static final String DELEGATION_EXPIRED_ATTRIBUTE = "delegationExpired";

    /**
     * Logger.
     */
    static final Logger LOG = LoggerFactory.getLogger(SecurityFilter.class);

    /**
     * Returns true if the supplied request has an UserPrincipal.
     *
     * @param request HTTP request
     * @return True if the supplied request has an UserPrincipal
     */
    private boolean hasIdentifiedUser(HttpServletRequest request) {
        return request.getAttribute(PRINCIPAL_ATTRIBUTE) instanceof UserPrincipal;
    }

    /**
     * Injects the given user into the request, with the appropriate authentication state.
     *
     * @param request HTTP request
     * @param user nullable User to inject
     */
    private void injectUser(HttpServletRequest request, User user) {
        // Check if the user is still valid
        if (user != null && user.getDeleteDate() == null && user.getDisableDate() == null) {
            injectAuthenticatedUser(request, user);
        } else {
            injectAnonymousUser(request);
        }
    }

    /**
     * Inject an authenticated user into the request attributes.
     *
     * @param request HTTP request
     * @param user User to inject
     */
    private void injectAuthenticatedUser(HttpServletRequest request, User user) {
        UserPrincipal userPrincipal = new UserPrincipal(user.getId(), user.getUsername());

        // Add groups
        GroupDao groupDao = new GroupDao();
        Set<String> groupRoleIdSet = new HashSet<>();
        List<GroupDto> groupDtoList = groupDao.findByCriteria(new GroupCriteria()
                .setUserId(user.getId())
                .setRecursive(true), null);
        Set<String> groupIdSet = Sets.newHashSet();
        for (GroupDto groupDto : groupDtoList) {
            groupIdSet.add(groupDto.getId());
            if (groupDto.getRoleId() != null) {
                groupRoleIdSet.add(groupDto.getRoleId());
            }
        }
        userPrincipal.setGroupIdSet(groupIdSet);

        // Add base functions
        groupRoleIdSet.add(user.getRoleId());
        RoleBaseFunctionDao userBaseFunction = new RoleBaseFunctionDao();
        Set<String> baseFunctionSet = userBaseFunction.findByRoleId(groupRoleIdSet);
        userPrincipal.setBaseFunctionSet(baseFunctionSet);

        // Add email
        userPrincipal.setEmail(user.getEmail());

        // Mark API key authentication if flagged by filter
        userPrincipal.setApiKeyAuth(Boolean.TRUE.equals(request.getAttribute(API_KEY_AUTH_ATTRIBUTE)));

        // Copy active user delegation context if present
        Object delId = request.getAttribute(DELEGATE_ACTOR_ID_ATTRIBUTE);
        if (delId instanceof String && !((String) delId).isEmpty()) {
            userPrincipal.setDelegateActorId((String) delId);
            Object delUser = request.getAttribute(DELEGATE_ACTOR_USERNAME_ATTRIBUTE);
            if (delUser instanceof String) {
                userPrincipal.setDelegateActorUsername((String) delUser);
            }
            Object delName = request.getAttribute(DELEGATE_ACTOR_NAME_ATTRIBUTE);
            if (delName instanceof String) {
                userPrincipal.setDelegateActorName((String) delName);
            }
            Object delEnd = request.getAttribute(DELEGATION_END_DATE_ATTRIBUTE);
            if (delEnd instanceof Long) {
                userPrincipal.setDelegationEndDate((Long) delEnd);
            }
        }

        request.setAttribute(PRINCIPAL_ATTRIBUTE, userPrincipal);
    }

    /**
     * Inject an anonymous user into the request attributes.
     *
     * @param request HTTP request
     */
    private void injectAnonymousUser(HttpServletRequest request) {
        AnonymousPrincipal anonymousPrincipal = new AnonymousPrincipal();
        anonymousPrincipal.setDateTimeZone(DateTimeZone.forID(Constants.DEFAULT_TIMEZONE_ID));

        request.setAttribute(PRINCIPAL_ATTRIBUTE, anonymousPrincipal);
    }

    @Override
    public void init(FilterConfig filterConfig) {
        // NOP
    }

    @Override
    public void destroy() {
        // NOP
    }

    /**
     * Subclasses acting as the final filter in the security chain override this to return true
     * so backup maintenance enforcement runs once after all authentication strategies have resolved.
     */
    protected boolean isFinalSecurityFilter() {
        return false;
    }

    @Override
    public void doFilter(ServletRequest req, ServletResponse response, FilterChain filterChain) throws IOException, ServletException {
        HttpServletRequest request = (HttpServletRequest) req;

        if (!hasIdentifiedUser(request)) {
            User user = authenticate(request);
            if (Boolean.TRUE.equals(request.getAttribute(DELEGATION_EXPIRED_ATTRIBUTE))) {
                if (response instanceof HttpServletResponse) {
                    HttpServletResponse httpResp = (HttpServletResponse) response;
                    Cookie expiredCookie = new Cookie(TokenBasedSecurityFilter.COOKIE_NAME, "");
                    expiredCookie.setPath("/");
                    expiredCookie.setMaxAge(0);
                    expiredCookie.setHttpOnly(true);
                    expiredCookie.setSecure(true);
                    httpResp.addCookie(expiredCookie);
                    httpResp.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                    httpResp.setContentType("application/json; charset=UTF-8");
                    httpResp.getWriter().write("{\"type\":\"DelegationExpired\",\"message\":\"Delegation session has expired or been revoked. Please sign in again.\"}");
                    httpResp.getWriter().flush();
                    return;
                }
            }
            injectUser(request, user);
        }

        if (isFinalSecurityFilter() && SystemRestoreState.isBackingUp() && blockNonAdminDuringBackup(request, response)) {
            return;
        }

        filterChain.doFilter(request, response);
    }

    private boolean blockNonAdminDuringBackup(HttpServletRequest request, ServletResponse response) throws IOException {
        String uri = request.getRequestURI();
        String ctx = request.getContextPath();
        String path = (ctx != null && !ctx.isEmpty() && uri.startsWith(ctx)) ? uri.substring(ctx.length()) : uri;
        String normalizedPath = path.startsWith("/api/") ? path.substring(4) : path;
        String method = request.getMethod();

        HttpServletResponse httpResp = (response instanceof HttpServletResponse)
                ? (HttpServletResponse) response : null;

        // Return empty public announcements without 503 noise on the login page during backup maintenance
        if ("GET".equalsIgnoreCase(method) && "/announcement/public".equals(normalizedPath)) {
            if (httpResp != null) {
                httpResp.setHeader("X-VBear-Backing-Up", "true");
                httpResp.setStatus(HttpServletResponse.SC_OK);
                httpResp.setContentType("application/json; charset=UTF-8");
                httpResp.getWriter().write("{\"announcements\":[]}");
                httpResp.getWriter().flush();
                return true;
            }
        }

        // Always allow status polling, branding assets, login (enforces built-in admin inside UserResource), and logout
        if (("GET".equalsIgnoreCase(method)
                && ("/app".equals(normalizedPath) || normalizedPath.startsWith("/theme")))
                || ("POST".equalsIgnoreCase(method)
                && ("/user/login".equals(normalizedPath) || "/user/logout".equals(normalizedPath)))) {
            if (httpResp != null) {
                httpResp.setHeader("X-VBear-Backing-Up", "true");
            }
            return false;
        }

        // Only allow the active backup initiator session OR direct (non-API-key) built-in admin
        boolean allowedOperator = false;
        Object principalObj = request.getAttribute(PRINCIPAL_ATTRIBUTE);
        if (principalObj instanceof UserPrincipal) {
            UserPrincipal up = (UserPrincipal) principalObj;
            if (!up.isApiKeyAuth()) {
                String rawToken = extractAuthTokenFromRequest(request);
                if ("admin".equals(up.getId()) || SystemRestoreState.isBackupInitiatorToken(rawToken)) {
                    allowedOperator = true;
                }
            }
        }

        if (!allowedOperator) {
            if (httpResp != null) {
                httpResp.setHeader("X-VBear-Backing-Up", "true");
                httpResp.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
                httpResp.setContentType("application/json; charset=UTF-8");
                httpResp.getWriter().write("{\"type\":\"SystemBackingUp\",\"message\":\"System backup is in progress. Only the backup operator or built-in administrator may access the system.\"}");
                httpResp.getWriter().flush();
                return true;
            }
            return false;
        }

        // Allowed operator / built-in admin: signal banner header & enforce strict read-only (GET/HEAD/OPTIONS only)
        if (httpResp != null) {
            httpResp.setHeader("X-VBear-Backing-Up", "true");
        }
        boolean isReadOnlyMethod = "GET".equalsIgnoreCase(method)
                || "HEAD".equalsIgnoreCase(method)
                || "OPTIONS".equalsIgnoreCase(method);
        if (!isReadOnlyMethod && httpResp != null) {
            httpResp.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            httpResp.setContentType("application/json; charset=UTF-8");
            httpResp.getWriter().write("{\"type\":\"SystemBackupReadOnly\",\"message\":\"System is temporarily in read-only mode while full backup is in progress.\"}");
            httpResp.getWriter().flush();
            return true;
        }
        return false;
    }

    private String extractAuthTokenFromRequest(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (TokenBasedSecurityFilter.COOKIE_NAME.equals(cookie.getName())
                        && cookie.getValue() != null && !cookie.getValue().isEmpty()) {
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
     * Authenticates an user from the given request parameters.
     *
     * @param request HTTP request
     * @return nullable User
     */
    protected abstract User authenticate(HttpServletRequest request);

}
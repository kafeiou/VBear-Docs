package com.sismics.util.filter;

import com.sismics.docs.core.model.context.AppContext;
import com.sismics.docs.core.service.ResticBackupService;
import com.sismics.docs.core.service.SystemRestoreState;
import com.sismics.docs.core.util.DirectoryUtil;
import com.sismics.docs.core.util.TransactionUtil;
import com.sismics.util.EnvironmentUtil;
import com.sismics.util.context.ThreadLocalContext;
import com.sismics.util.jpa.EMF;
import jakarta.servlet.*;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.core.HttpHeaders;
import org.apache.log4j.Level;
import org.apache.log4j.PatternLayout;
import org.apache.log4j.RollingFileAppender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.bridge.SLF4JBridgeHandler;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityTransaction;
import java.io.IOException;
import java.text.MessageFormat;

/**
 * Filter used to process a couple things in the request context.
 * 
 * @author jtremeaux
 */
public class RequestContextFilter implements Filter {
    /**
     * Logger.
     */
    private static final Logger log = LoggerFactory.getLogger(RequestContextFilter.class);

    @Override
    public void init(FilterConfig filterConfig) {
        // Initialize the app directory
        if (!filterConfig.getServletContext().getServerInfo().startsWith("Grizzly")) {
            EnvironmentUtil.setWebappContext(true);
        }
        try {
            if (log.isInfoEnabled()) {
                log.info(MessageFormat.format("Using base data directory: {0}", DirectoryUtil.getBaseDataDirectory()));
            }
        } catch (Exception e) {
            log.error("Error initializing base data directory", e);
        }
        
        
        // Initialize file logger
        RollingFileAppender fileAppender = new RollingFileAppender();
        fileAppender.setName("FILE");
        fileAppender.setFile(DirectoryUtil.getLogDirectory().resolve("docs.log").toString());
        fileAppender.setLayout(new PatternLayout("%d{DATE} %p %l %m %n"));
        fileAppender.setThreshold(Level.INFO);
        fileAppender.setAppend(true);
        fileAppender.setMaxFileSize("5MB");
        fileAppender.setMaxBackupIndex(5);
        fileAppender.activateOptions();
        org.apache.log4j.Logger.getRootLogger().addAppender(fileAppender);
        SLF4JBridgeHandler.removeHandlersForRootLogger();
        SLF4JBridgeHandler.install();
        
        // Initialize the application context
        TransactionUtil.handle(AppContext::getInstance);
    }

    @Override
    public void destroy() {
        AppContext.getInstance().shutDown();
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain filterChain) throws IOException, ServletException {
        if (handleRestoreMaintenanceGate(request, response)) {
            return;
        }

        EntityManager em;
        
        try {
            em = EMF.get().createEntityManager();
        } catch (Exception e) {
            throw new ServletException("Cannot create entity manager", e);
        }
        ThreadLocalContext context = ThreadLocalContext.get();
        context.setEntityManager(em);

        boolean shouldFireEvents = false;
        try {
            EntityTransaction tx = em.getTransaction();
            tx.begin();

            addCacheHeaders(response);
            filterChain.doFilter(request, response);

            // No error processing the request : commit / rollback the current transaction depending on the HTTP code
            if (em.isOpen()) {
                EntityTransaction activeTx = em.getTransaction();
                if (activeTx != null && activeTx.isActive()) {
                    HttpServletResponse r = (HttpServletResponse) response;
                    int statusClass = r.getStatus() / 100;
                    if (statusClass == 2 || statusClass == 3) {
                        try {
                            activeTx.commit();
                            shouldFireEvents = true;
                        } catch (Exception e) {
                            log.error("Error during commit", e);
                            if (!r.isCommitted()) {
                                r.sendError(500);
                            }
                        }
                    } else {
                        activeTx.rollback();
                        shouldFireEvents = true;
                    }
                } else {
                    shouldFireEvents = true;
                }
            } else {
                shouldFireEvents = true;
            }
        } catch (Throwable t) {
            // IOException are thrown if the client closes the connection before completion
            if (t instanceof IOException) {
                // Client aborted mid-stream; rollback any open transaction in finally
                shouldFireEvents = true;
            } else {
                log.error("An exception occured, rolling back current transaction", t);
                if (t instanceof Error) {
                    throw (Error) t;
                }
                if (t instanceof ServletException) {
                    throw (ServletException) t;
                }
                throw new ServletException(t);
            }
        } finally {
            if (em.isOpen()) {
                try {
                    EntityTransaction activeTx = em.getTransaction();
                    if (activeTx != null && activeTx.isActive()) {
                        activeTx.rollback();
                    }
                } catch (Exception re) {
                    log.error("Error rolling back transaction in finally", re);
                }
                try {
                    em.close();
                } catch (Exception ce) {
                    log.error("Error closing entity manager", ce);
                }
            }
            context.setEntityManager(null);

            if (shouldFireEvents) {
                // Fire all pending async events after request transaction commit.
                // This way, all modifications done during this request are available in the listeners.
                try {
                    context.fireAllAsyncEvents();
                } catch (Exception fe) {
                    log.error("Error firing async events", fe);
                }
            }

            ThreadLocalContext.cleanup();
        }
    }

    private boolean handleRestoreMaintenanceGate(ServletRequest request, ServletResponse response) throws IOException {
        if (!(request instanceof HttpServletRequest) || !(response instanceof HttpServletResponse)) {
            return false;
        }
        HttpServletRequest httpReq = (HttpServletRequest) request;
        HttpServletResponse httpResp = (HttpServletResponse) response;
        String method = httpReq.getMethod();
        String uri = httpReq.getRequestURI();
        String ctx = httpReq.getContextPath();
        String path = (ctx != null && !ctx.isEmpty() && uri.startsWith(ctx)) ? uri.substring(ctx.length()) : uri;
        String authToken = extractAuthTokenCookie(httpReq);

        // Allow initiating admin to read the final Restic restore result briefly after session wipe
        if (!SystemRestoreState.isRestoring()) {
            if ("GET".equalsIgnoreCase(method)
                    && "/api/backup/restic/status".equals(path)
                    && SystemRestoreState.isRecentFinishedInitiatorToken(authToken)) {
                writeJsonResponse(httpResp, HttpServletResponse.SC_OK, ResticBackupService.getInMemoryStatusJson());
                return true;
            }
            return false;
        }

        // System restore is actively in progress — handle without opening DB connections
        if ("GET".equalsIgnoreCase(method) && "/api/app".equals(path)) {
            writeJsonResponse(httpResp, HttpServletResponse.SC_OK,
                    "{\"restoring\":true,\"reindexing\":{\"running\":false}}");
            return true;
        }
        if ("GET".equalsIgnoreCase(method) && "/api/theme".equals(path)) {
            writeJsonResponse(httpResp, HttpServletResponse.SC_OK, "{\"name\":\"VBear\"}");
            return true;
        }
        if ("GET".equalsIgnoreCase(method)
                && ("/api/announcement/public".equals(path) || "/announcement/public".equals(path))) {
            writeJsonResponse(httpResp, HttpServletResponse.SC_OK, "{\"announcements\":[]}");
            return true;
        }
        if ("GET".equalsIgnoreCase(method)
                && "/api/backup/restic/status".equals(path)
                && SystemRestoreState.isInitiatorToken(authToken)) {
            writeJsonResponse(httpResp, HttpServletResponse.SC_OK, ResticBackupService.getInMemoryStatusJson());
            return true;
        }

        writeJsonResponse(httpResp, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                "{\"type\":\"SystemRestoring\",\"message\":\"System restore is in progress. Please try again later.\"}");
        return true;
    }

    private String extractAuthTokenCookie(HttpServletRequest req) {
        Cookie[] cookies = req.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie c : cookies) {
            if ("auth_token".equals(c.getName())) {
                return c.getValue();
            }
        }
        return null;
    }

    private void writeJsonResponse(HttpServletResponse resp, int status, String json) throws IOException {
        addCacheHeaders(resp);
        resp.setStatus(status);
        resp.setContentType("application/json; charset=UTF-8");
        resp.getWriter().write(json);
        resp.getWriter().flush();
    }

    /**
     * Add no-cache header.
     *
     * @param response Response
     */
    private void addCacheHeaders(ServletResponse response) {
        HttpServletResponse r = (HttpServletResponse) response;
        r.addHeader(HttpHeaders.CACHE_CONTROL, "no-cache");
        r.addHeader(HttpHeaders.EXPIRES, "0");
    }
}

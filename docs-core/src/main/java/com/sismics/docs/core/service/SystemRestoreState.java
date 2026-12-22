package com.sismics.docs.core.service;

import com.sismics.util.jpa.EMF;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Global in-memory maintenance gate active during full system backup or full system restore:
 * <ul>
 *   <li><b>RESTORE</b>: blocks ALL non-whitelisted HTTP traffic with HTTP 503 ({@code SystemRestoring})
 *       before DB transactions open, and wipes ALL sessions upon completion.</li>
 *   <li><b>BACKUP</b>: immediately revokes all non-ADMIN sessions, blocks non-ADMIN users, anonymous
 *       share links, and non-ADMIN logins with HTTP 503 ({@code SystemBackingUp}), while keeping
 *       ADMIN access open to monitor progress.</li>
 * </ul>
 */
public final class SystemRestoreState {
    private static final Logger log = LoggerFactory.getLogger(SystemRestoreState.class);
    private static final long POST_FINISH_GRACE_MS = 30_000L;

    private static final AtomicBoolean RESTORING = new AtomicBoolean(false);
    private static final AtomicBoolean BACKING_UP = new AtomicBoolean(false);
    private static volatile String initiatorToken = null;
    private static volatile long startedAt = 0L;
    private static volatile String lastFinishedInitiatorToken = null;
    private static volatile long finishedGraceUntil = 0L;

    private SystemRestoreState() {
    }

    /**
     * Enters global backup maintenance mode (mutually exclusive with restore).
     */
    public static boolean beginBackup() {
        if (RESTORING.get()) {
            return false;
        }
        if (!BACKING_UP.compareAndSet(false, true)) {
            return false;
        }
        if (RESTORING.get()) {
            BACKING_UP.set(false);
            return false;
        }
        startedAt = System.currentTimeMillis();
        return true;
    }

    /**
     * Exits global backup maintenance mode.
     */
    public static void endBackup() {
        BACKING_UP.set(false);
    }

    public static boolean isBackingUp() {
        return BACKING_UP.get();
    }

    /**
     * Enters global restore maintenance mode (mutually exclusive with backup).
     *
     * @param authToken Auth token cookie of the administrator who triggered the restore (may be null)
     * @return true if entered, false if a backup or restore is already in progress
     */
    public static boolean beginRestore(String authToken) {
        if (BACKING_UP.get()) {
            return false;
        }
        if (!RESTORING.compareAndSet(false, true)) {
            return false;
        }
        if (BACKING_UP.get()) {
            RESTORING.set(false);
            return false;
        }
        initiatorToken = authToken;
        startedAt = System.currentTimeMillis();
        lastFinishedInitiatorToken = null;
        finishedGraceUntil = 0L;
        return true;
    }

    /**
     * Exits global restore maintenance mode. Keeps a short read-only status grace window
     * for the initiating admin token when the restore completed so the UI can display the
     * final result and pre-restore backup path before redirecting to login.
     */
    public static void endRestore(boolean grantStatusGrace) {
        String token = initiatorToken;
        initiatorToken = null;
        if (grantStatusGrace && token != null && !token.isEmpty()) {
            lastFinishedInitiatorToken = token;
            finishedGraceUntil = System.currentTimeMillis() + POST_FINISH_GRACE_MS;
        } else {
            lastFinishedInitiatorToken = null;
            finishedGraceUntil = 0L;
        }
        RESTORING.set(false);
    }

    public static boolean isRestoring() {
        return RESTORING.get();
    }

    public static long getStartedAt() {
        return startedAt;
    }

    public static boolean isInitiatorToken(String token) {
        String current = initiatorToken;
        return RESTORING.get() && current != null && !current.isEmpty() && current.equals(token);
    }

    public static boolean isRecentFinishedInitiatorToken(String token) {
        if (RESTORING.get() || token == null || token.isEmpty()) {
            return false;
        }
        String finished = lastFinishedInitiatorToken;
        if (finished == null || !finished.equals(token)) {
            return false;
        }
        if (System.currentTimeMillis() > finishedGraceUntil) {
            lastFinishedInitiatorToken = null;
            finishedGraceUntil = 0L;
            return false;
        }
        return true;
    }

    /**
     * Wipes all rows in {@code T_AUTHENTICATION_TOKEN} via direct JDBC so every active user
     * (and any stale tokens carried over in the restored dump) must re-authenticate.
     */
    public static void clearAllAuthenticationTokens() {
        Connection conn = null;
        try {
            conn = EMF.obtainConnection();
            conn.setAutoCommit(true);
            try (Statement stmt = conn.createStatement()) {
                int removed = stmt.executeUpdate("DELETE FROM T_AUTHENTICATION_TOKEN");
                log.info("Cleared {} authentication tokens after system restore", removed);
            }
        } catch (Exception e) {
            log.warn("Could not clear authentication tokens after restore: {}", e.getMessage());
        } finally {
            if (conn != null) {
                try {
                    EMF.releaseConnection(conn);
                } catch (Exception ignored) {
                }
            }
        }
    }

    /**
     * Immediately revokes all authentication tokens belonging to non-ADMIN users (plus any
     * impersonated sessions) via direct JDBC at the start of a full backup, while keeping
     * direct and group-inherited ADMIN sessions intact.
     */
    public static void clearNonAdminAuthenticationTokens() {
        Connection conn = null;
        try {
            conn = EMF.obtainConnection();
            conn.setAutoCommit(true);

            // 1. Roles granting ADMIN
            Set<String> adminRoles = new HashSet<>();
            try (Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery(
                         "SELECT RBF_IDROLE_C FROM T_ROLE_BASE_FUNCTION WHERE RBF_IDBASEFUNCTION_C = 'ADMIN'")) {
                while (rs.next()) {
                    String roleId = rs.getString(1);
                    if (roleId != null) {
                        adminRoles.add(roleId);
                    }
                }
            }

            // 2. Groups granting ADMIN directly or via ancestor group
            Map<String, String> groupParent = new HashMap<>();
            Map<String, String> groupRole = new HashMap<>();
            try (Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery(
                         "SELECT GRP_ID_C, GRP_IDPARENT_C, GRP_IDROLE_C FROM T_GROUP WHERE GRP_DELETEDATE_D IS NULL")) {
                while (rs.next()) {
                    String gid = rs.getString(1);
                    if (gid != null) {
                        groupParent.put(gid, rs.getString(2));
                        groupRole.put(gid, rs.getString(3));
                    }
                }
            }
            Set<String> adminGroups = new HashSet<>();
            for (String gid : groupRole.keySet()) {
                String cur = gid;
                Set<String> visited = new HashSet<>();
                while (cur != null && visited.add(cur)) {
                    String roleId = groupRole.get(cur);
                    if (roleId != null && adminRoles.contains(roleId)) {
                        adminGroups.add(gid);
                        break;
                    }
                    cur = groupParent.get(cur);
                }
            }

            // 3. Users with direct ADMIN role or membership in any admin group
            Set<String> adminUserIds = new HashSet<>();
            try (Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery(
                         "SELECT USE_ID_C, USE_IDROLE_C FROM T_USER WHERE USE_DELETEDATE_D IS NULL")) {
                while (rs.next()) {
                    String uid = rs.getString(1);
                    String roleId = rs.getString(2);
                    if (uid != null && roleId != null && adminRoles.contains(roleId)) {
                        adminUserIds.add(uid);
                    }
                }
            }
            if (!adminGroups.isEmpty()) {
                try (Statement stmt = conn.createStatement();
                     ResultSet rs = stmt.executeQuery(
                             "SELECT UGP_IDUSER_C, UGP_IDGROUP_C FROM T_USER_GROUP WHERE UGP_DELETEDATE_D IS NULL")) {
                    while (rs.next()) {
                        String uid = rs.getString(1);
                        String gid = rs.getString(2);
                        if (uid != null && gid != null && adminGroups.contains(gid)) {
                            adminUserIds.add(uid);
                        }
                    }
                }
            }

            // 4. Delete tokens of non-admin users (and any impersonated sessions)
            int removed = 0;
            try (Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery(
                         "SELECT AUT_ID_C, AUT_IDUSER_C, AUT_IMPERSONATORID_C FROM T_AUTHENTICATION_TOKEN");
                 PreparedStatement delPs = conn.prepareStatement(
                         "DELETE FROM T_AUTHENTICATION_TOKEN WHERE AUT_ID_C = ?")) {
                while (rs.next()) {
                    String tokenId = rs.getString(1);
                    String uid = rs.getString(2);
                    String impersonator = rs.getString(3);
                    boolean isImpersonated = impersonator != null && !impersonator.isEmpty();
                    if (isImpersonated || uid == null || !adminUserIds.contains(uid)) {
                        delPs.setString(1, tokenId);
                        removed += delPs.executeUpdate();
                    }
                }
            }
            log.info("Revoked {} non-admin/impersonated authentication tokens for full backup maintenance", removed);
        } catch (Exception e) {
            log.warn("Could not clear non-admin authentication tokens before backup: {}", e.getMessage());
        } finally {
            if (conn != null) {
                try {
                    EMF.releaseConnection(conn);
                } catch (Exception ignored) {
                }
            }
        }
    }
}

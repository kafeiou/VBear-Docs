package com.sismics.docs.core.service;

import com.sismics.util.jpa.EMF;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Global in-memory maintenance gate active during full system backup or full system restore:
 * <ul>
 *   <li><b>RESTORE</b>: blocks ALL non-whitelisted HTTP traffic with HTTP 503 ({@code SystemRestoring})
 *       before DB transactions open, and wipes ALL sessions upon completion.</li>
 *   <li><b>BACKUP</b>: immediately revokes all sessions except the initiating backup operator token
 *       and built-in {@code admin} ({@code USE_ID_C = 'admin'}), blocks all other accounts (including
 *       other administrators/admin groups), API keys, and anonymous share links with HTTP 503
 *       ({@code SystemBackingUp}), and enforces strict read-only mode ({@code 503 SystemBackupReadOnly})
 *       on allowed operators while backup runs.</li>
 * </ul>
 */
public final class SystemRestoreState {
    private static final Logger log = LoggerFactory.getLogger(SystemRestoreState.class);
    private static final long POST_FINISH_GRACE_MS = 30_000L;

    private static final AtomicBoolean RESTORING = new AtomicBoolean(false);
    private static final AtomicBoolean BACKING_UP = new AtomicBoolean(false);
    private static volatile String initiatorToken = null;
    private static volatile String backupInitiatorToken = null;
    private static volatile long startedAt = 0L;
    private static volatile String lastFinishedInitiatorToken = null;
    private static volatile long finishedGraceUntil = 0L;

    private SystemRestoreState() {
    }

    /**
     * Enters global backup maintenance mode (mutually exclusive with restore).
     */
    public static boolean beginBackup() {
        return beginBackup(null);
    }

    /**
     * Enters global backup maintenance mode (mutually exclusive with restore),
     * preserving the initiating operator's session token alongside built-in {@code admin}.
     *
     * @param authToken Auth token of the direct administrator who triggered the backup (may be null)
     * @return true if entered, false if a backup or restore is already in progress
     */
    public static boolean beginBackup(String authToken) {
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
        backupInitiatorToken = authToken;
        startedAt = System.currentTimeMillis();
        return true;
    }

    /**
     * Exits global backup maintenance mode.
     */
    public static void endBackup() {
        backupInitiatorToken = null;
        BACKING_UP.set(false);
    }

    public static boolean isBackingUp() {
        return BACKING_UP.get();
    }

    public static boolean isBackupInitiatorToken(String token) {
        String current = backupInitiatorToken;
        return BACKING_UP.get() && current != null && !current.isEmpty() && current.equals(token);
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
     * Immediately revokes all authentication tokens EXCEPT the initiating backup operator's session
     * token and direct (non-impersonated) built-in {@code admin} ({@code USE_ID_C = 'admin'}) sessions.
     * All other accounts — including other administrators, {@code administrators} group members,
     * regular users, and impersonated sessions — are kicked immediately.
     */
    public static void clearNonAdminAuthenticationTokens() {
        String keepToken = backupInitiatorToken;
        Connection conn = null;
        try {
            conn = EMF.obtainConnection();
            conn.setAutoCommit(true);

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
                    boolean isInitiator = keepToken != null && !keepToken.isEmpty() && keepToken.equals(tokenId);
                    boolean isBuiltInAdmin = "admin".equals(uid);
                    if (isImpersonated || (!isInitiator && !isBuiltInAdmin)) {
                        delPs.setString(1, tokenId);
                        removed += delPs.executeUpdate();
                    }
                }
            }
            log.info("Revoked {} non-operator/non-admin authentication tokens for full backup maintenance", removed);
        } catch (Exception e) {
            log.warn("Could not clear non-operator authentication tokens before backup: {}", e.getMessage());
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

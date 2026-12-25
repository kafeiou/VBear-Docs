package com.sismics.docs.core.util;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lightweight in-memory tracker of active OnlyOffice editing sessions per source file ID.
 * Tracks active co-editors (from status=1 callbacks) and the in-session saved version file ID
 * (so multiple explicit Ctrl+S saves within the same open session merge into a single new version,
 * and active editor counts remain visible on the newly created latest version until the session closes).
 */
public final class OnlyOfficeSessionTracker {
    private static final long SESSION_TTL_MS = 4L * 60L * 60L * 1000L; // 4 hours safety eviction
    private static final ConcurrentHashMap<String, ActiveSession> ACTIVE_SESSIONS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, String> SAVED_TO_SOURCE = new ConcurrentHashMap<>();

    private OnlyOfficeSessionTracker() {
    }

    public static void recordEditingUsers(String sourceFileId, Collection<String> userIds) {
        if (sourceFileId == null || sourceFileId.isEmpty()) {
            return;
        }
        Set<String> clean = new LinkedHashSet<>();
        if (userIds != null) {
            for (String u : userIds) {
                if (u != null && !u.trim().isEmpty()) {
                    clean.add(u.trim());
                }
            }
        }
        ActiveSession existing = ACTIVE_SESSIONS.get(sourceFileId);
        String existingSavedId = (existing != null && !isExpired(existing)) ? existing.savedFileId : null;
        if (clean.isEmpty() && existingSavedId == null) {
            ACTIVE_SESSIONS.remove(sourceFileId);
        } else {
            ACTIVE_SESSIONS.put(sourceFileId, new ActiveSession(clean, existingSavedId, System.currentTimeMillis()));
        }
    }

    public static String getSessionSavedFileId(String sourceFileId) {
        if (sourceFileId == null || sourceFileId.isEmpty()) {
            return null;
        }
        ActiveSession session = ACTIVE_SESSIONS.get(sourceFileId);
        if (session == null || isExpired(session)) {
            if (session != null) {
                evictSession(sourceFileId, session);
            }
            return null;
        }
        return session.savedFileId;
    }

    public static void setSessionSavedFileId(String sourceFileId, String savedFileId) {
        if (sourceFileId == null || sourceFileId.isEmpty() || savedFileId == null || savedFileId.isEmpty()) {
            return;
        }
        ActiveSession existing = ACTIVE_SESSIONS.get(sourceFileId);
        Set<String> users = (existing != null && !isExpired(existing)) ? existing.userIds : Collections.emptySet();
        if (existing != null && existing.savedFileId != null && !existing.savedFileId.equals(savedFileId)) {
            SAVED_TO_SOURCE.remove(existing.savedFileId, sourceFileId);
        }
        ACTIVE_SESSIONS.put(sourceFileId, new ActiveSession(users, savedFileId, System.currentTimeMillis()));
        SAVED_TO_SOURCE.put(savedFileId, sourceFileId);
    }

    public static void clearSession(String fileId) {
        if (fileId == null || fileId.isEmpty()) {
            return;
        }
        String sourceId = SAVED_TO_SOURCE.remove(fileId);
        String effectiveSource = sourceId != null ? sourceId : fileId;
        ActiveSession removed = ACTIVE_SESSIONS.remove(effectiveSource);
        if (removed != null && removed.savedFileId != null) {
            SAVED_TO_SOURCE.remove(removed.savedFileId, effectiveSource);
        }
    }

    public static int getEditingUserCount(String fileId) {
        if (fileId == null || fileId.isEmpty()) {
            return 0;
        }
        ActiveSession session = resolveSession(fileId);
        return session != null ? session.userIds.size() : 0;
    }

    public static Set<String> getEditingUsers(String fileId) {
        if (fileId == null || fileId.isEmpty()) {
            return Collections.emptySet();
        }
        ActiveSession session = resolveSession(fileId);
        return session != null ? Collections.unmodifiableSet(session.userIds) : Collections.emptySet();
    }

    public static void clearAll() {
        ACTIVE_SESSIONS.clear();
        SAVED_TO_SOURCE.clear();
    }

    private static ActiveSession resolveSession(String fileId) {
        ActiveSession direct = ACTIVE_SESSIONS.get(fileId);
        if (direct != null) {
            if (isExpired(direct)) {
                evictSession(fileId, direct);
                return null;
            }
            return direct;
        }
        String sourceId = SAVED_TO_SOURCE.get(fileId);
        if (sourceId != null) {
            ActiveSession mapped = ACTIVE_SESSIONS.get(sourceId);
            if (mapped == null || isExpired(mapped)) {
                SAVED_TO_SOURCE.remove(fileId, sourceId);
                if (mapped != null) {
                    evictSession(sourceId, mapped);
                }
                return null;
            }
            return mapped;
        }
        return null;
    }

    private static boolean isExpired(ActiveSession session) {
        return System.currentTimeMillis() - session.updatedAtMs > SESSION_TTL_MS;
    }

    private static void evictSession(String sourceFileId, ActiveSession session) {
        if (ACTIVE_SESSIONS.remove(sourceFileId, session) && session.savedFileId != null) {
            SAVED_TO_SOURCE.remove(session.savedFileId, sourceFileId);
        }
    }

    private static final class ActiveSession {
        final Set<String> userIds;
        final String savedFileId;
        final long updatedAtMs;

        ActiveSession(Set<String> userIds, String savedFileId, long updatedAtMs) {
            this.userIds = userIds;
            this.savedFileId = savedFileId;
            this.updatedAtMs = updatedAtMs;
        }
    }
}

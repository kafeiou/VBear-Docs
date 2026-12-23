package com.sismics.docs.rest.resource;

import com.google.common.base.Strings;
import com.sismics.docs.core.dao.GroupDao;
import com.sismics.docs.core.dao.SystemAnnouncementDao;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.dao.criteria.GroupCriteria;
import com.sismics.docs.core.dao.dto.GroupDto;
import com.sismics.docs.core.model.jpa.Group;
import com.sismics.docs.core.model.jpa.SystemAnnouncement;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.rest.constant.BaseFunction;
import com.sismics.rest.exception.ClientException;
import com.sismics.rest.exception.ForbiddenClientException;
import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonReader;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.io.StringReader;
import java.util.*;

/**
 * REST resource for system & department announcements.
 */
@Path("/announcement")
public class AnnouncementResource extends BaseResource {
    private static final int MAX_TITLE_LEN = 200;
    private static final int MAX_CONTENT_LEN = 4000;

    /**
     * Public login-page announcements (anonymous allowed; strictly ALL + show_on_login=true + enabled + active schedule).
     */
    @GET
    @Path("public")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getPublicLoginAnnouncements() {
        Date now = new Date();
        List<SystemAnnouncement> list = new SystemAnnouncementDao().findPublicLoginAnnouncements(now);
        JsonArrayBuilder arr = Json.createArrayBuilder();
        for (SystemAnnouncement a : list) {
            JsonObjectBuilder obj = Json.createObjectBuilder()
                    .add("id", a.getId())
                    .add("title", a.getTitle())
                    .add("content", a.getContent())
                    .add("level", a.getLevel())
                    .add("scope", a.getScope())
                    .add("create_date", a.getCreateDate().getTime())
                    .add("update_date", a.getUpdateDate().getTime());
            if (a.getStartDate() != null) {
                obj.add("start_date", a.getStartDate().getTime());
            }
            if (a.getEndDate() != null) {
                obj.add("end_date", a.getEndDate().getTime());
            }
            arr.add(obj);
        }
        return Response.ok().entity(Json.createObjectBuilder().add("announcements", arr).build()).build();
    }

    /**
     * Active undismissed announcements visible to the authenticated user (top banner).
     */
    @GET
    @Path("active")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getActiveAnnouncements() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        Date now = new Date();
        GroupDao groupDao = new GroupDao();
        Set<String> visibleGroupIds = groupDao.findVisibleGroupIdsForUser(principal.getId());
        SystemAnnouncementDao annDao = new SystemAnnouncementDao();
        List<SystemAnnouncement> active = annDao.findActiveForUser(principal.getId(), visibleGroupIds, now);
        return Response.ok().entity(Json.createObjectBuilder()
                .add("announcements", serializeAnnouncements(active, annDao, Collections.emptySet(), now, false, false))
                .build()).build();
    }

    /**
     * Paginated history of published announcements visible to the authenticated user.
     */
    @GET
    @Path("history")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getHistory(
            @QueryParam("limit") @DefaultValue("20") int limit,
            @QueryParam("offset") @DefaultValue("0") int offset) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        int safeLimit = Math.max(1, Math.min(100, limit));
        int safeOffset = Math.max(0, offset);
        Date now = new Date();
        GroupDao groupDao = new GroupDao();
        Set<String> visibleGroupIds = groupDao.findVisibleGroupIdsForUser(principal.getId());
        SystemAnnouncementDao annDao = new SystemAnnouncementDao();
        int total = annDao.countHistoryForUser(visibleGroupIds, now);
        List<SystemAnnouncement> items = annDao.findHistoryForUser(visibleGroupIds, now, safeLimit, safeOffset);
        List<String> ids = new ArrayList<>();
        for (SystemAnnouncement a : items) {
            ids.add(a.getId());
        }
        Set<String> dismissedIds = annDao.findDismissedAnnouncementIds(principal.getId(), ids);
        return Response.ok().entity(Json.createObjectBuilder()
                .add("total", total)
                .add("announcements", serializeAnnouncements(items, annDao, dismissedIds, now, false, false))
                .build()).build();
    }

    /**
     * Dismisses an announcement banner for the current user (idempotent; blocked while impersonating).
     */
    @POST
    @Path("{id: [a-z0-9\\-]+}/dismiss")
    @Consumes(MediaType.WILDCARD)
    @Produces(MediaType.APPLICATION_JSON)
    public Response dismiss(@PathParam("id") String id) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkNotImpersonating();

        SystemAnnouncementDao annDao = new SystemAnnouncementDao();
        SystemAnnouncement ann = annDao.getActiveById(id);
        if (ann == null) {
            throw new ClientException("AnnouncementNotFound", "Announcement not found");
        }
        if (SystemAnnouncement.SCOPE_GROUPS.equals(ann.getScope())) {
            Set<String> visibleGroupIds = new GroupDao().findVisibleGroupIdsForUser(principal.getId());
            List<String> targets = annDao.findGroupIdsByAnnouncementId(id);
            boolean visible = false;
            for (String gid : targets) {
                if (visibleGroupIds.contains(gid)) {
                    visible = true;
                    break;
                }
            }
            if (!visible && !hasBaseFunction(BaseFunction.ADMIN)) {
                throw new ForbiddenClientException();
            }
        }
        annDao.dismiss(id, principal.getId());
        return Response.ok().entity(Json.createObjectBuilder().add("status", "ok").build()).build();
    }

    /**
     * Lists announcements manageable by the current user (ADMIN sees all; department managers see their own).
     */
    @GET
    @Path("manage")
    @Produces(MediaType.APPLICATION_JSON)
    public Response listManageable(
            @QueryParam("limit") @DefaultValue("20") int limit,
            @QueryParam("offset") @DefaultValue("0") int offset,
            @QueryParam("include_disabled") @DefaultValue("true") boolean includeDisabled) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        boolean isAdmin = hasBaseFunction(BaseFunction.ADMIN);
        GroupDao groupDao = new GroupDao();
        List<GroupDto> manageableGroups = isAdmin
                ? groupDao.findByCriteria(new GroupCriteria(), null)
                : groupDao.findManagedGroupsRecursive(principal.getId());
        if (!isAdmin && manageableGroups.isEmpty()) {
            throw new ForbiddenClientException();
        }

        int safeLimit = Math.max(1, Math.min(100, limit));
        int safeOffset = Math.max(0, offset);
        Date now = new Date();
        SystemAnnouncementDao annDao = new SystemAnnouncementDao();
        long total = annDao.countForManagement(isAdmin, principal.getId(), includeDisabled);
        List<SystemAnnouncement> items = annDao.findForManagement(isAdmin, principal.getId(), includeDisabled, safeLimit, safeOffset);

        JsonArrayBuilder groupsArr = Json.createArrayBuilder();
        for (GroupDto g : manageableGroups) {
            groupsArr.add(buildGroupSummary(g.getId(), g.getName(), g.getOrgLevel(), g.getParentId(), g.getDisplayNames()));
        }

        return Response.ok().entity(Json.createObjectBuilder()
                .add("can_publish_all", isAdmin)
                .add("is_impersonating", isCurrentRequestImpersonating())
                .add("manageable_groups", groupsArr)
                .add("total", total)
                .add("announcements", serializeAnnouncements(items, annDao, Collections.emptySet(), now, true, isAdmin))
                .build()).build();
    }

    /**
     * Creates a new system or department announcement.
     */
    @POST
    @Produces(MediaType.APPLICATION_JSON)
    public Response create(
            @FormParam("title") String title,
            @FormParam("content") String content,
            @FormParam("level") @DefaultValue("INFO") String level,
            @FormParam("scope") @DefaultValue("GROUPS") String scope,
            @FormParam("group_ids") List<String> groupIdsParam,
            @FormParam("show_on_login") Boolean showOnLogin,
            @FormParam("enabled") Boolean enabled,
            @FormParam("start_date") String startDateStr,
            @FormParam("end_date") String endDateStr) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkNotApiKeyForSensitiveAction();
        checkNotImpersonating();

        boolean isAdmin = hasBaseFunction(BaseFunction.ADMIN);
        GroupDao groupDao = new GroupDao();
        Set<String> managedGroupIds = isAdmin ? null : collectGroupIds(groupDao.findManagedGroupsRecursive(principal.getId()));
        if (!isAdmin && (managedGroupIds == null || managedGroupIds.isEmpty())) {
            throw new ForbiddenClientException();
        }

        ValidatedPayload payload = validateAndNormalizePayload(
                title, content, level, scope, groupIdsParam, showOnLogin, enabled, startDateStr, endDateStr,
                isAdmin, managedGroupIds, groupDao, false);

        SystemAnnouncement ann = new SystemAnnouncement()
                .setTitle(payload.title)
                .setContent(payload.content)
                .setLevel(payload.level)
                .setScope(payload.scope)
                .setShowOnLogin(payload.showOnLogin)
                .setEnabled(payload.enabled)
                .setStartDate(payload.startDate)
                .setEndDate(payload.endDate)
                .setUserId(principal.getId());

        String id = new SystemAnnouncementDao().create(ann, payload.groupIds, principal.getId());
        return Response.ok().entity(Json.createObjectBuilder()
                .add("status", "ok")
                .add("id", id)
                .build()).build();
    }

    /**
     * Updates an existing system or department announcement.
     */
    @PUT
    @Path("{id: [a-z0-9\\-]+}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response update(
            @PathParam("id") String id,
            @FormParam("title") String title,
            @FormParam("content") String content,
            @FormParam("level") String level,
            @FormParam("scope") String scope,
            @FormParam("group_ids") List<String> groupIdsParam,
            @FormParam("show_on_login") Boolean showOnLogin,
            @FormParam("enabled") Boolean enabled,
            @FormParam("start_date") String startDateStr,
            @FormParam("end_date") String endDateStr) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkNotApiKeyForSensitiveAction();
        checkNotImpersonating();

        SystemAnnouncementDao annDao = new SystemAnnouncementDao();
        SystemAnnouncement existing = annDao.getActiveById(id);
        if (existing == null) {
            throw new ClientException("AnnouncementNotFound", "Announcement not found");
        }

        boolean isAdmin = hasBaseFunction(BaseFunction.ADMIN);
        if (!isAdmin && !principal.getId().equals(existing.getUserId())) {
            throw new ForbiddenClientException();
        }

        GroupDao groupDao = new GroupDao();
        Set<String> managedGroupIds = isAdmin ? null : collectGroupIds(groupDao.findManagedGroupsRecursive(principal.getId()));
        if (!isAdmin && (managedGroupIds == null || managedGroupIds.isEmpty())) {
            // Allow creator to disable their own announcement even if org hierarchy later changed
            boolean disableOnly = Boolean.FALSE.equals(enabled)
                    && Strings.isNullOrEmpty(title) && Strings.isNullOrEmpty(content);
            if (!disableOnly) {
                throw new ForbiddenClientException();
            }
        }

        boolean allowDisableExistingGroups = !isAdmin && Boolean.FALSE.equals(enabled)
                && (groupIdsParam == null || groupIdsParam.isEmpty());
        List<String> effectiveGroupIdsParam = groupIdsParam;
        if (allowDisableExistingGroups && SystemAnnouncement.SCOPE_GROUPS.equals(existing.getScope())) {
            effectiveGroupIdsParam = annDao.findGroupIdsByAnnouncementId(id);
        }

        ValidatedPayload payload = validateAndNormalizePayload(
                title != null ? title : existing.getTitle(),
                content != null ? content : existing.getContent(),
                level != null ? level : existing.getLevel(),
                scope != null ? scope : existing.getScope(),
                effectiveGroupIdsParam,
                showOnLogin != null ? showOnLogin : existing.isShowOnLogin(),
                enabled != null ? enabled : existing.isEnabled(),
                startDateStr != null ? startDateStr : (existing.getStartDate() != null ? String.valueOf(existing.getStartDate().getTime()) : ""),
                endDateStr != null ? endDateStr : (existing.getEndDate() != null ? String.valueOf(existing.getEndDate().getTime()) : ""),
                isAdmin, managedGroupIds, groupDao, allowDisableExistingGroups);

        SystemAnnouncement updated = new SystemAnnouncement()
                .setId(id)
                .setTitle(payload.title)
                .setContent(payload.content)
                .setLevel(payload.level)
                .setScope(payload.scope)
                .setShowOnLogin(payload.showOnLogin)
                .setEnabled(payload.enabled)
                .setStartDate(payload.startDate)
                .setEndDate(payload.endDate);

        annDao.update(updated, payload.groupIds, principal.getId());
        return Response.ok().entity(Json.createObjectBuilder().add("status", "ok").add("id", id).build()).build();
    }

    /**
     * Soft-deletes an announcement (ADMIN or creator department manager; blocked while impersonating).
     */
    @DELETE
    @Path("{id: [a-z0-9\\-]+}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response delete(@PathParam("id") String id) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkNotApiKeyForSensitiveAction();
        checkNotImpersonating();

        SystemAnnouncementDao annDao = new SystemAnnouncementDao();
        SystemAnnouncement existing = annDao.getActiveById(id);
        if (existing == null) {
            throw new ClientException("AnnouncementNotFound", "Announcement not found");
        }
        boolean isAdmin = hasBaseFunction(BaseFunction.ADMIN);
        if (!isAdmin && !principal.getId().equals(existing.getUserId())) {
            throw new ForbiddenClientException();
        }
        annDao.softDelete(id, principal.getId());
        return Response.ok().entity(Json.createObjectBuilder().add("status", "ok").build()).build();
    }

    private static class ValidatedPayload {
        String title;
        String content;
        String level;
        String scope;
        List<String> groupIds;
        boolean showOnLogin;
        boolean enabled;
        Date startDate;
        Date endDate;
    }

    private ValidatedPayload validateAndNormalizePayload(
            String rawTitle, String rawContent, String rawLevel, String rawScope,
            List<String> rawGroupIds, Boolean rawShowOnLogin, Boolean rawEnabled,
            String startDateStr, String endDateStr,
            boolean isAdmin, Set<String> managedGroupIds, GroupDao groupDao,
            boolean skipManagedGroupCheckOnDisable) {
        String title = rawTitle == null ? "" : rawTitle.replace("\0", "").replaceAll("[\\r\\n\\t]+", " ").trim();
        if (title.isEmpty() || title.length() > MAX_TITLE_LEN) {
            throw new ClientException("ValidationError", "Announcement title is required and must be at most " + MAX_TITLE_LEN + " characters");
        }
        String content = rawContent == null ? "" : rawContent.replace("\0", "").trim();
        if (content.isEmpty() || content.length() > MAX_CONTENT_LEN) {
            throw new ClientException("ValidationError", "Announcement content is required and must be at most " + MAX_CONTENT_LEN + " characters");
        }

        String level = rawLevel == null ? SystemAnnouncement.LEVEL_INFO : rawLevel.trim().toUpperCase(Locale.ROOT);
        if (!SystemAnnouncement.LEVEL_INFO.equals(level)
                && !SystemAnnouncement.LEVEL_WARN.equals(level)
                && !SystemAnnouncement.LEVEL_URGENT.equals(level)) {
            throw new ClientException("ValidationError", "Invalid announcement level: must be INFO, WARN, or URGENT");
        }

        String scope = rawScope == null ? SystemAnnouncement.SCOPE_GROUPS : rawScope.trim().toUpperCase(Locale.ROOT);
        if (!SystemAnnouncement.SCOPE_ALL.equals(scope) && !SystemAnnouncement.SCOPE_GROUPS.equals(scope)) {
            throw new ClientException("ValidationError", "Invalid announcement scope: must be ALL or GROUPS");
        }

        boolean showOnLogin = Boolean.TRUE.equals(rawShowOnLogin);
        boolean enabled = rawEnabled == null || rawEnabled;

        if (!isAdmin) {
            if (SystemAnnouncement.SCOPE_ALL.equals(scope)) {
                throw new ForbiddenClientException();
            }
            if (showOnLogin) {
                throw new ForbiddenClientException();
            }
        }

        List<String> parsedGroupIds = parseGroupIdList(rawGroupIds);
        if (SystemAnnouncement.SCOPE_ALL.equals(scope)) {
            parsedGroupIds = Collections.emptyList();
        } else {
            if (showOnLogin) {
                throw new ClientException("ValidationError", "Group-scoped announcements cannot be displayed on the login page");
            }
            if (parsedGroupIds.isEmpty()) {
                throw new ClientException("ValidationError", "At least one target group is required for GROUPS scope");
            }
            for (String gid : parsedGroupIds) {
                Group grp = groupDao.getActiveById(gid);
                if (grp == null) {
                    throw new ClientException("ValidationError", "Target group not found: " + gid);
                }
                if (!isAdmin && !skipManagedGroupCheckOnDisable) {
                    if (managedGroupIds == null || !managedGroupIds.contains(gid)) {
                        throw new ForbiddenClientException();
                    }
                }
            }
        }

        Date startDate = parseOptionalTimestamp(startDateStr, "start_date");
        Date endDate = parseOptionalTimestamp(endDateStr, "end_date");
        if (startDate != null && endDate != null && endDate.before(startDate)) {
            throw new ClientException("ValidationError", "end_date must not be earlier than start_date");
        }

        ValidatedPayload p = new ValidatedPayload();
        p.title = title;
        p.content = content;
        p.level = level;
        p.scope = scope;
        p.groupIds = parsedGroupIds;
        p.showOnLogin = showOnLogin;
        p.enabled = enabled;
        p.startDate = startDate;
        p.endDate = endDate;
        return p;
    }

    private static List<String> parseGroupIdList(List<String> raw) {
        Set<String> ids = new LinkedHashSet<>();
        if (raw != null) {
            for (String entry : raw) {
                if (entry == null) {
                    continue;
                }
                for (String token : entry.split(",")) {
                    String t = token.trim();
                    if (!t.isEmpty()) {
                        ids.add(t);
                    }
                }
            }
        }
        return new ArrayList<>(ids);
    }

    private static Date parseOptionalTimestamp(String val, String fieldName) {
        if (val == null || val.trim().isEmpty()) {
            return null;
        }
        try {
            long ms = Long.parseLong(val.trim());
            if (ms <= 0) {
                return null;
            }
            return new Date(ms);
        } catch (NumberFormatException e) {
            throw new ClientException("ValidationError", fieldName + " must be an epoch millisecond timestamp");
        }
    }

    private static Set<String> collectGroupIds(List<GroupDto> groups) {
        Set<String> ids = new LinkedHashSet<>();
        if (groups != null) {
            for (GroupDto g : groups) {
                if (g.getId() != null) {
                    ids.add(g.getId());
                }
            }
        }
        return ids;
    }

    private JsonArrayBuilder serializeAnnouncements(
            List<SystemAnnouncement> list, SystemAnnouncementDao annDao,
            Set<String> dismissedIds, Date now, boolean includeManagementFields, boolean isAdmin) {
        JsonArrayBuilder arr = Json.createArrayBuilder();
        if (list == null || list.isEmpty()) {
            return arr;
        }
        List<String> annIds = new ArrayList<>(list.size());
        Set<String> creatorIds = new HashSet<>();
        for (SystemAnnouncement a : list) {
            annIds.add(a.getId());
            if (a.getUserId() != null) {
                creatorIds.add(a.getUserId());
            }
        }
        Map<String, List<String>> groupMap = annDao.findGroupIdsByAnnouncementIds(annIds);
        Set<String> allGroupIds = new HashSet<>();
        for (List<String> gids : groupMap.values()) {
            allGroupIds.addAll(gids);
        }

        GroupDao groupDao = new GroupDao();
        Map<String, Group> groupCache = new HashMap<>();
        for (String gid : allGroupIds) {
            Group g = groupDao.getActiveById(gid);
            if (g != null) {
                groupCache.put(gid, g);
            }
        }

        UserDao userDao = new UserDao();
        Map<String, String> creatorDisplayCache = new HashMap<>();
        for (String uid : creatorIds) {
            User u = userDao.getById(uid);
            if (u != null) {
                String disp = !Strings.isNullOrEmpty(u.getName())
                        ? u.getName().trim() + " (" + u.getUsername() + ")"
                        : u.getUsername();
                creatorDisplayCache.put(uid, disp);
            }
        }

        for (SystemAnnouncement a : list) {
            boolean started = a.getStartDate() == null || !a.getStartDate().after(now);
            boolean notExpired = a.getEndDate() == null || !a.getEndDate().before(now);
            boolean activeNow = a.isEnabled() && started && notExpired;
            String lifecycleStatus = !a.isEnabled() ? "DISABLED"
                    : (!started ? "SCHEDULED" : (notExpired ? "ACTIVE" : "EXPIRED"));

            JsonArrayBuilder targetGroupIdsArr = Json.createArrayBuilder();
            JsonArrayBuilder targetGroupsArr = Json.createArrayBuilder();
            for (String gid : groupMap.getOrDefault(a.getId(), Collections.emptyList())) {
                targetGroupIdsArr.add(gid);
                Group g = groupCache.get(gid);
                if (g != null) {
                    targetGroupsArr.add(buildGroupSummary(g.getId(), g.getName(), g.getOrgLevel(), g.getParentId(), g.getDisplayNames()));
                }
            }

            JsonObjectBuilder obj = Json.createObjectBuilder()
                    .add("id", a.getId())
                    .add("title", a.getTitle())
                    .add("content", a.getContent())
                    .add("level", a.getLevel())
                    .add("scope", a.getScope())
                    .add("show_on_login", a.isShowOnLogin())
                    .add("enabled", a.isEnabled())
                    .add("active_now", activeNow)
                    .add("status", lifecycleStatus)
                    .add("dismissed", dismissedIds != null && dismissedIds.contains(a.getId()))
                    .add("creator_id", a.getUserId() != null ? a.getUserId() : "")
                    .add("creator_display", creatorDisplayCache.getOrDefault(a.getUserId(), a.getUserId() != null ? a.getUserId() : ""))
                    .add("target_group_ids", targetGroupIdsArr)
                    .add("target_groups", targetGroupsArr)
                    .add("create_date", a.getCreateDate().getTime())
                    .add("update_date", a.getUpdateDate().getTime());
            if (a.getStartDate() != null) {
                obj.add("start_date", a.getStartDate().getTime());
            }
            if (a.getEndDate() != null) {
                obj.add("end_date", a.getEndDate().getTime());
            }
            if (includeManagementFields) {
                boolean editable = isAdmin || (principal != null && principal.getId().equals(a.getUserId()));
                obj.add("editable", editable);
            }
            arr.add(obj);
        }
        return arr;
    }

    private static JsonObjectBuilder buildGroupSummary(String id, String name, int orgLevel, String parentId, String displayNamesJson) {
        JsonObjectBuilder obj = Json.createObjectBuilder()
                .add("id", id != null ? id : "")
                .add("name", name != null ? name : "")
                .add("org_level", orgLevel);
        if (parentId != null) {
            obj.add("parent_id", parentId);
        }
        if (!Strings.isNullOrEmpty(displayNamesJson)) {
            try (JsonReader reader = Json.createReader(new StringReader(displayNamesJson))) {
                JsonObject dn = reader.readObject();
                obj.add("display_names", dn);
            } catch (Exception ignored) {
            }
        }
        return obj;
    }
}

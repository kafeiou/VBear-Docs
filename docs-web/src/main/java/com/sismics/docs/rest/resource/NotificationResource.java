package com.sismics.docs.rest.resource;

import com.google.common.base.Strings;
import com.sismics.docs.core.dao.GroupDao;
import com.sismics.docs.core.dao.NotificationDao;
import com.sismics.docs.core.dao.SystemAnnouncementDao;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.model.jpa.Notification;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.rest.constant.BaseFunction;
import com.sismics.rest.exception.ClientException;
import com.sismics.rest.exception.ForbiddenClientException;
import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.util.*;

/**
 * REST resource for personal in-app notifications (bell badge, dropdown, full center).
 */
@Path("/notification")
public class NotificationResource extends BaseResource {

    /**
     * Lightweight summary polled alongside workspace badges.
     */
    @GET
    @Path("summary")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getSummary() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        NotificationDao ntfDao = new NotificationDao();
        GroupDao groupDao = new GroupDao();
        SystemAnnouncementDao annDao = new SystemAnnouncementDao();

        long unreadCount = ntfDao.countUnread(principal.getId());
        Set<String> visibleGroupIds = groupDao.findVisibleGroupIdsForUser(principal.getId());
        int activeAnnouncementCount = annDao.findActiveForUser(principal.getId(), visibleGroupIds, new Date()).size();
        boolean canManageAnnouncements = hasBaseFunction(BaseFunction.ADMIN)
                || !groupDao.findManagedGroupsRecursive(principal.getId()).isEmpty();

        return Response.ok().entity(Json.createObjectBuilder()
                .add("unread_count", unreadCount)
                .add("active_announcement_count", activeAnnouncementCount)
                .add("can_manage_announcements", canManageAnnouncements)
                .build()).build();
    }

    /**
     * Paginated list of personal in-app notifications for the current user.
     */
    @GET
    @Path("list")
    @Produces(MediaType.APPLICATION_JSON)
    public Response list(
            @QueryParam("unread_only") @DefaultValue("false") boolean unreadOnly,
            @QueryParam("limit") @DefaultValue("20") int limit,
            @QueryParam("offset") @DefaultValue("0") int offset) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        int safeLimit = Math.max(1, Math.min(100, limit));
        int safeOffset = Math.max(0, offset);

        NotificationDao ntfDao = new NotificationDao();
        long total = ntfDao.countByUser(principal.getId(), unreadOnly);
        long unreadCount = ntfDao.countUnread(principal.getId());
        List<Notification> items = ntfDao.findByUser(principal.getId(), unreadOnly, safeLimit, safeOffset);

        UserDao userDao = new UserDao();
        Map<String, User> senderCache = new HashMap<>();
        for (Notification n : items) {
            if (!Strings.isNullOrEmpty(n.getSenderId()) && !senderCache.containsKey(n.getSenderId())) {
                senderCache.put(n.getSenderId(), userDao.getById(n.getSenderId()));
            }
        }

        JsonArrayBuilder arr = Json.createArrayBuilder();
        for (Notification n : items) {
            User sender = !Strings.isNullOrEmpty(n.getSenderId()) ? senderCache.get(n.getSenderId()) : null;
            String senderUsername = sender != null ? Strings.nullToEmpty(sender.getUsername()) : "";
            String senderDisplay = sender != null
                    ? (!Strings.isNullOrEmpty(sender.getName()) ? sender.getName().trim() + " (" + sender.getUsername() + ")" : sender.getUsername())
                    : "";
            JsonObjectBuilder obj = Json.createObjectBuilder()
                    .add("id", n.getId())
                    .add("type", n.getType())
                    .add("title", Strings.nullToEmpty(n.getTitle()))
                    .add("message", Strings.nullToEmpty(n.getMessage()))
                    .add("target_type", Strings.nullToEmpty(n.getTargetType()))
                    .add("target_id", Strings.nullToEmpty(n.getTargetId()))
                    .add("sender_id", Strings.nullToEmpty(n.getSenderId()))
                    .add("sender_username", senderUsername)
                    .add("sender_display", senderDisplay)
                    .add("read", n.getReadDate() != null)
                    .add("create_date", n.getCreateDate().getTime());
            if (n.getReadDate() != null) {
                obj.add("read_date", n.getReadDate().getTime());
            }
            arr.add(obj);
        }

        return Response.ok().entity(Json.createObjectBuilder()
                .add("total", total)
                .add("unread_count", unreadCount)
                .add("notifications", arr)
                .build()).build();
    }

    /**
     * Marks a single notification as read (blocked while impersonating).
     */
    @POST
    @Path("{id: [a-z0-9\\-]+}/read")
    @Consumes(MediaType.WILDCARD)
    @Produces(MediaType.APPLICATION_JSON)
    public Response markRead(@PathParam("id") String id) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkNotImpersonating();

        NotificationDao ntfDao = new NotificationDao();
        if (!ntfDao.markRead(id, principal.getId())) {
            throw new ClientException("NotificationNotFound", "Notification not found");
        }
        return Response.ok().entity(Json.createObjectBuilder()
                .add("status", "ok")
                .add("unread_count", ntfDao.countUnread(principal.getId()))
                .build()).build();
    }

    /**
     * Marks all unread notifications of the current user as read (blocked while impersonating).
     */
    @POST
    @Path("read_all")
    @Consumes(MediaType.WILDCARD)
    @Produces(MediaType.APPLICATION_JSON)
    public Response markAllRead() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkNotImpersonating();

        NotificationDao ntfDao = new NotificationDao();
        int updated = ntfDao.markAllRead(principal.getId());
        return Response.ok().entity(Json.createObjectBuilder()
                .add("status", "ok")
                .add("updated", updated)
                .add("unread_count", 0)
                .build()).build();
    }

    /**
     * Soft-deletes a single notification belonging to the current user (blocked while impersonating).
     */
    @DELETE
    @Path("{id: [a-z0-9\\-]+}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response deleteOne(@PathParam("id") String id) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkNotImpersonating();

        NotificationDao ntfDao = new NotificationDao();
        if (!ntfDao.softDelete(id, principal.getId())) {
            throw new ClientException("NotificationNotFound", "Notification not found");
        }
        return Response.ok().entity(Json.createObjectBuilder()
                .add("status", "ok")
                .add("unread_count", ntfDao.countUnread(principal.getId()))
                .build()).build();
    }

    /**
     * Soft-deletes all READ notifications of the current user (blocked while impersonating).
     */
    @DELETE
    @Path("read")
    @Produces(MediaType.APPLICATION_JSON)
    public Response deleteAllRead() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkNotImpersonating();

        NotificationDao ntfDao = new NotificationDao();
        int deleted = ntfDao.softDeleteAllRead(principal.getId());
        return Response.ok().entity(Json.createObjectBuilder()
                .add("status", "ok")
                .add("deleted", deleted)
                .build()).build();
    }
}

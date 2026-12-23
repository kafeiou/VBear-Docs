package com.sismics.docs.rest.resource;

import com.google.common.base.Strings;
import com.sismics.docs.core.constant.AclType;
import com.sismics.docs.core.constant.AuditLogType;
import com.sismics.docs.core.constant.ConfigType;
import com.sismics.docs.core.constant.PermType;
import com.sismics.docs.core.dao.AclDao;
import com.sismics.docs.core.dao.DocumentDao;
import com.sismics.docs.core.dao.FileDao;
import com.sismics.docs.core.dao.GroupDao;
import com.sismics.docs.core.dao.NotificationDao;
import com.sismics.docs.core.dao.RoleBaseFunctionDao;
import com.sismics.docs.core.dao.TagDao;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.dao.criteria.GroupCriteria;
import com.sismics.docs.core.dao.criteria.TagCriteria;
import com.sismics.docs.core.dao.criteria.UserCriteria;
import com.sismics.docs.core.dao.dto.AclDto;
import com.sismics.docs.core.dao.dto.GroupDto;
import com.sismics.docs.core.dao.dto.TagDto;
import com.sismics.docs.core.dao.dto.UserDto;
import com.sismics.docs.core.model.jpa.Document;
import com.sismics.docs.core.model.jpa.File;
import com.sismics.docs.core.model.jpa.Group;
import com.sismics.docs.core.model.jpa.Loggable;
import com.sismics.docs.core.model.jpa.Notification;
import com.sismics.docs.core.model.jpa.Tag;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.util.AuditLogUtil;
import com.sismics.docs.core.util.ConfigUtil;
import com.sismics.docs.core.util.TransactionUtil;
import com.sismics.docs.core.util.SecurityUtil;
import com.sismics.docs.rest.constant.BaseFunction;
import com.sismics.rest.exception.ClientException;
import com.sismics.rest.exception.ForbiddenClientException;
import com.sismics.rest.util.ValidationUtil;
import com.sismics.util.EmailUtil;
import com.sismics.util.MessageUtil;
import com.sismics.util.context.ThreadLocalContext;
import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
import jakarta.json.JsonValue;
import jakarta.persistence.EntityManager;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * REST resource for sending manual login-required email notifications for documents and tags.
 */
@Path("/notify")
public class NotifyResource extends BaseResource {
    private static final Logger log = LoggerFactory.getLogger(NotifyResource.class);
    private static final String TYPE_DOCUMENT = "DOCUMENT";
    private static final String TYPE_TAG = "TAG";
    private static final String COMMON_GROUP = "common";

    /**
     * Lists authorized individual USER recipients (direct + inherited READ/WRITE USER ACL targets;
     * groups are strictly excluded) for a document or tag.
     */
    @GET
    @Path("authorized")
    public Response getAuthorized(
            @QueryParam("type") String type,
            @QueryParam("id") String id) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        String normType = normalizeType(type);
        ValidationUtil.validateRequired(id, "id");

        verifyReadPermission(normType, id);

        Set<String> sourceIds = collectSourceIdsForAcls(normType, id);
        AclDao aclDao = new AclDao();
        UserDao userDao = new UserDao();

        Map<String, JsonObject> usersMap = new LinkedHashMap<>();

        for (String sourceId : sourceIds) {
            List<AclDto> acls = aclDao.getBySourceId(sourceId, AclType.USER);
            for (AclDto acl : acls) {
                String tType = acl.getTargetType();
                String tName = acl.getTargetName();
                if (!"USER".equalsIgnoreCase(tType) || Strings.isNullOrEmpty(tName)) {
                    continue;
                }
                if (usersMap.containsKey(tName)) {
                    continue;
                }
                User u = userDao.getActiveByUsername(tName);
                if (u == null || u.getDisableDate() != null) {
                    continue;
                }
                String display = Strings.isNullOrEmpty(u.getName())
                        ? u.getUsername()
                        : u.getName().trim() + " (" + u.getUsername() + ")";
                usersMap.put(tName, Json.createObjectBuilder()
                        .add("type", "USER")
                        .add("name", u.getUsername())
                        .add("label", display)
                        .add("sublabel", Strings.nullToEmpty(u.getEmail()))
                        .build());
            }
        }

        JsonArrayBuilder usersArr = Json.createArrayBuilder();
        usersMap.values().forEach(usersArr::add);

        return Response.ok().entity(Json.createObjectBuilder()
                .add("smtp_configured", EmailUtil.isSmtpConfigured())
                .add("item_notify_email_enabled", ConfigUtil.getConfigBooleanValue(ConfigType.ITEM_NOTIFY_EMAIL_ENABLED, false))
                .add("users", usersArr)
                .build()).build();
    }

    /**
     * Sends in-app notifications (and optionally Email when enabled in system config and requested)
     * for a document or tag to selected individual users.
     * Strictly requires every resolved active recipient to have READ permission on the target.
     */
    @POST
    @Path("send")
    public Response send(
            @FormParam("type") String type,
            @FormParam("id") String id,
            @FormParam("targets") String targetsJson,
            @FormParam("message") String customMessage,
            @FormParam("locale") String localeParam,
            @FormParam("also_send_email") Boolean alsoSendEmail) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkNotImpersonating();

        String normType = normalizeType(type);
        ValidationUtil.validateRequired(id, "id");
        ValidationUtil.validateRequired(targetsJson, "targets");

        boolean wantEmail = Boolean.TRUE.equals(alsoSendEmail);
        if (wantEmail) {
            if (!ConfigUtil.getConfigBooleanValue(ConfigType.ITEM_NOTIFY_EMAIL_ENABLED, false)) {
                throw new ClientException("ItemNotifyEmailDisabled", "Manual email notifications are disabled by system configuration");
            }
            if (!EmailUtil.isSmtpConfigured()) {
                throw new ClientException("SmtpNotConfigured", "SMTP server is not configured");
            }
        }

        Object entity = verifyReadPermission(normType, id);

        JsonArray targetArray;
        try (JsonReader reader = Json.createReader(new StringReader(targetsJson))) {
            targetArray = reader.readArray();
        } catch (Exception e) {
            throw new ClientException("ValidationError", "Invalid targets JSON");
        }
        if (targetArray.isEmpty()) {
            throw new ClientException("ValidationError", "At least one recipient is required");
        }

        UserDao userDao = new UserDao();
        GroupDao groupDao = new GroupDao();
        AclDao aclDao = new AclDao();
        RoleBaseFunctionDao roleBaseFunctionDao = new RoleBaseFunctionDao();

        Map<String, User> resolvedActiveUsers = new LinkedHashMap<>();
        int skippedDisabled = 0;
        List<String> targetAuditLabels = new ArrayList<>();

        for (JsonValue val : targetArray) {
            if (!(val instanceof JsonObject)) {
                continue;
            }
            JsonObject t = (JsonObject) val;
            String tType = t.getString("type", "").trim().toUpperCase();
            String tName = t.getString("name", "").trim();
            if (tName.isEmpty()) {
                continue;
            }
            if ("GROUP".equals(tType)) {
                throw new ClientException("GroupNotifyNotAllowed", "Group email notifications are not allowed");
            }
            if ("USER".equals(tType)) {
                User u = userDao.getActiveByUsername(tName);
                if (u == null) {
                    continue;
                }
                if (u.getDisableDate() != null) {
                    skippedDisabled++;
                    continue;
                }
                resolvedActiveUsers.putIfAbsent(u.getId(), u);
                targetAuditLabels.add(u.getUsername());
            }
        }

        if (resolvedActiveUsers.isEmpty()) {
            throw new ClientException("ValidationError", "No active recipients found");
        }

        // Strict permission check: block if ANY resolved active recipient lacks READ permission
        List<String> unauthorizedUsernames = new ArrayList<>();
        for (User u : resolvedActiveUsers.values()) {
            if (!userCanReadTarget(u, normType, id, groupDao, aclDao, roleBaseFunctionDao)) {
                unauthorizedUsernames.add(u.getUsername());
            }
        }
        if (!unauthorizedUsernames.isEmpty()) {
            JsonArrayBuilder unauthArr = Json.createArrayBuilder();
            unauthorizedUsernames.forEach(unauthArr::add);
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Json.createObjectBuilder()
                            .add("type", "RecipientsUnauthorized")
                            .add("message", "Some recipients do not have READ permission: " + String.join(", ", unauthorizedUsernames))
                            .add("unauthorized", unauthArr)
                            .build())
                    .build();
        }

        // Filter recipients with email addresses ONLY when also_send_email=true
        List<UserDto> emailRecipients = new ArrayList<>();
        int skippedNoEmail = 0;
        if (wantEmail) {
            for (User u : resolvedActiveUsers.values()) {
                if (Strings.isNullOrEmpty(u.getEmail()) || u.getEmail().trim().isEmpty()) {
                    skippedNoEmail++;
                    continue;
                }
                UserDto dto = new UserDto();
                dto.setId(u.getId());
                dto.setUsername(u.getUsername());
                dto.setName(u.getName());
                dto.setEmail(u.getEmail().trim());
                emailRecipients.add(dto);
            }
        }

        // Resolve email locale from sender UI locale param (or fall back to system default)
        final Locale emailLocale = resolveNotifyLocale(localeParam);

        // Build full summary payload
        String baseUrl = ConfigUtil.getBaseUrl();
        String itemTitle;
        String itemDescription;
        String itemMeta;
        String itemUrl;
        String heading;
        String subject;
        String labelTitle;
        String labelMeta;
        Loggable loggable;

        if (TYPE_DOCUMENT.equals(normType)) {
            Document doc = (Document) entity;
            loggable = doc;
            itemTitle = Strings.nullToEmpty(doc.getTitle());
            itemDescription = Strings.nullToEmpty(doc.getDescription());
            List<File> files = new FileDao().getByDocumentId(principal.getId(), doc.getId());
            if (files.isEmpty()) {
                itemMeta = MessageUtil.getMessage(emailLocale, "email.template.item_notify.file_count", 0);
            } else {
                String names = files.stream()
                        .limit(20)
                        .map(f -> Strings.nullToEmpty(f.getName()))
                        .filter(n -> !n.isEmpty())
                        .collect(Collectors.joining("\n"));
                if (files.size() > 20) {
                    names += "\n... (+" + (files.size() - 20) + ")";
                }
                itemMeta = MessageUtil.getMessage(emailLocale, "email.template.item_notify.file_count", files.size()) + "\n" + names;
            }
            itemUrl = baseUrl + "/#/document/view/" + doc.getId() + "/content";
            heading = MessageUtil.getMessage(emailLocale, "email.template.item_notify.doc_heading");
            subject = heading + ": " + itemTitle;
            labelTitle = MessageUtil.getMessage(emailLocale, "email.template.item_notify.label_document");
            labelMeta = MessageUtil.getMessage(emailLocale, "email.template.item_notify.label_attachments");
        } else {
            Tag tag = (Tag) entity;
            loggable = tag;
            itemTitle = Strings.nullToEmpty(tag.getName());
            itemDescription = Strings.nullToEmpty(tag.getDescription());
            EntityManager em = ThreadLocalContext.get().getEntityManager();
            Long docCount = em.createQuery(
                    "select count(distinct dt.documentId) from DocumentTag dt, Document d " +
                            "where dt.tagId = :tagId and dt.documentId = d.id and d.deleteDate is null",
                    Long.class)
                    .setParameter("tagId", tag.getId())
                    .getSingleResult();
            itemMeta = MessageUtil.getMessage(emailLocale, "email.template.item_notify.doc_count", docCount != null ? docCount : 0L);
            itemUrl = baseUrl + "/#/tagadmin/" + tag.getId();
            heading = MessageUtil.getMessage(emailLocale, "email.template.item_notify.tag_heading");
            subject = heading + ": " + itemTitle;
            labelTitle = MessageUtil.getMessage(emailLocale, "email.template.item_notify.label_tag");
            labelMeta = MessageUtil.getMessage(emailLocale, "email.template.item_notify.label_documents");
        }

        User senderUser = userDao.getById(principal.getId());
        String senderDisplay = (senderUser != null && !Strings.isNullOrEmpty(senderUser.getName()))
                ? senderUser.getName().trim() + " (" + senderUser.getUsername() + ")"
                : principal.getName();
        String trimmedMessage = customMessage != null ? customMessage.trim() : "";
        String safeTitle = itemTitle.length() > 250 ? itemTitle.substring(0, 250) : itemTitle;
        String safeMessage = trimmedMessage.length() > 2000 ? trimmedMessage.substring(0, 2000) : trimmedMessage;
        String notifType = TYPE_DOCUMENT.equals(normType) ? Notification.TYPE_DOCUMENT_NOTIFY : Notification.TYPE_TAG_NOTIFY;

        // 1. Always write in-app notifications for every authorized active recipient (zero SMTP dependency)
        NotificationDao notificationDao = new NotificationDao();
        for (User recipient : resolvedActiveUsers.values()) {
            Notification ntf = new Notification()
                    .setUserId(recipient.getId())
                    .setSenderId(principal.getId())
                    .setType(notifType)
                    .setTitle(safeTitle)
                    .setMessage(safeMessage.isEmpty() ? null : safeMessage)
                    .setTargetType(normType)
                    .setTargetId(id);
            notificationDao.create(ntf);
        }

        // Record in Audit Log
        String recipientSummary = resolvedActiveUsers.values().stream()
                .limit(20)
                .map(User::getUsername)
                .collect(Collectors.joining(", "));
        if (resolvedActiveUsers.size() > 20) {
            recipientSummary += " (+" + (resolvedActiveUsers.size() - 20) + ")";
        }
        String auditMsg = (wantEmail && !emailRecipients.isEmpty()
                ? "In-app & email notification sent to "
                : "In-app notification sent to ")
                + resolvedActiveUsers.size() + " user(s) [" + recipientSummary + "]";
        if (wantEmail) {
            auditMsg += " (emailed=" + emailRecipients.size() + ")";
        }
        if (!targetAuditLabels.isEmpty()) {
            auditMsg += " via targets [" + String.join(", ", targetAuditLabels.stream().limit(15).collect(Collectors.toList())) + "]";
        }
        AuditLogUtil.create(loggable, AuditLogType.UPDATE, principal.getId(), auditMsg);

        // 2. Optionally dispatch emails asynchronously ONLY when explicitly enabled & requested
        if (wantEmail && !emailRecipients.isEmpty()) {
            final String finalSubject = subject;
            final String finalHeading = heading;
            final String finalLabelTitle = labelTitle;
            final String finalLabelMeta = labelMeta;
            final String finalItemTitle = itemTitle;
            final String finalItemDesc = itemDescription;
            final String finalItemMeta = itemMeta;
            final String finalItemUrl = itemUrl;
            final String finalSenderDisplay = senderDisplay;
            final String finalCustomMessage = trimmedMessage;
            final String finalNormType = normType;

            Thread t = new Thread(() -> TransactionUtil.handle(() -> {
                for (UserDto recipient : emailRecipients) {
                    try {
                        String recipientDisplay = !Strings.isNullOrEmpty(recipient.getName())
                                ? recipient.getName().trim()
                                : recipient.getUsername();
                        Map<String, Object> params = new HashMap<>();
                        params.put("heading", finalHeading);
                        params.put("greeting", MessageUtil.getMessage(emailLocale, "email.template.item_notify.greeting", recipientDisplay));
                        params.put("intro", MessageUtil.getMessage(emailLocale,
                                TYPE_DOCUMENT.equals(finalNormType)
                                        ? "email.template.item_notify.doc_intro"
                                        : "email.template.item_notify.tag_intro",
                                finalSenderDisplay));
                        params.put("custom_message", finalCustomMessage);
                        params.put("label_title", finalLabelTitle);
                        params.put("item_title", finalItemTitle);
                        params.put("label_description", MessageUtil.getMessage(emailLocale, "email.template.item_notify.label_description"));
                        params.put("item_description", finalItemDesc);
                        params.put("label_meta", finalLabelMeta);
                        params.put("item_meta", finalItemMeta);
                        params.put("label_sender", MessageUtil.getMessage(emailLocale, "email.template.item_notify.label_sender"));
                        params.put("sender_display", finalSenderDisplay);
                        params.put("label_open_link", MessageUtil.getMessage(emailLocale,
                                TYPE_DOCUMENT.equals(finalNormType)
                                        ? "email.template.item_notify.open_document"
                                        : "email.template.item_notify.open_tag"));
                        params.put("item_url", finalItemUrl);
                        params.put("login_required_note", MessageUtil.getMessage(emailLocale, "email.template.item_notify.login_required_note"));
                        EmailUtil.sendEmailWithSubject("item_notify", recipient, finalSubject, params, emailLocale);
                    } catch (Exception e) {
                        log.error("Failed to send notification email to " + recipient.getUsername(), e);
                    }
                }
            }), "vbear-notify-email");
            t.setDaemon(true);
            t.start();
        }

        return Response.ok().entity(Json.createObjectBuilder()
                .add("status", "ok")
                .add("notified_count", resolvedActiveUsers.size())
                .add("sent_count", resolvedActiveUsers.size())
                .add("emailed_count", emailRecipients.size())
                .add("skipped_no_email", skippedNoEmail)
                .add("skipped_disabled", skippedDisabled)
                .build()).build();
    }

    private Locale resolveNotifyLocale(String localeParam) {
        if (!Strings.isNullOrEmpty(localeParam)) {
            String normalized = localeParam.trim().replace('-', '_');
            String[] parts = normalized.split("_");
            if (parts.length == 1 && !parts[0].isEmpty()) {
                return Locale.of(parts[0].toLowerCase());
            } else if (parts.length >= 2 && !parts[0].isEmpty() && !parts[1].isEmpty()) {
                return Locale.of(parts[0].toLowerCase(), parts[1].toUpperCase());
            }
        }
        return EmailUtil.resolveLocale();
    }

    private String normalizeType(String type) {
        String norm = type == null ? "" : type.trim().toUpperCase();
        if (!TYPE_DOCUMENT.equals(norm) && !TYPE_TAG.equals(norm)) {
            throw new ClientException("ValidationError", "type must be DOCUMENT or TAG");
        }
        return norm;
    }

    private Object verifyReadPermission(String normType, String id) {
        if (principal.isGuest()) {
            throw new ForbiddenClientException();
        }
        boolean isAdmin = hasBaseFunction(BaseFunction.ADMIN);
        AclDao aclDao = new AclDao();
        List<String> targetIdList = getTargetIdList(null);
        if (TYPE_DOCUMENT.equals(normType)) {
            Document doc = new DocumentDao().getById(id);
            if (doc == null || doc.getDeleteDate() != null) {
                throw new ClientException("DocumentNotFound", "Document not found");
            }
            if (!isAdmin && !aclDao.checkPermission(id, PermType.READ, targetIdList)) {
                throw new ForbiddenClientException();
            }
            return doc;
        } else {
            Tag tag = new TagDao().getById(id);
            if (tag == null || tag.getDeleteDate() != null) {
                throw new ClientException("TagNotFound", "Tag not found");
            }
            if (!isAdmin && !aclDao.checkPermission(id, PermType.READ, targetIdList)) {
                throw new ForbiddenClientException();
            }
            return tag;
        }
    }

    private Set<String> collectSourceIdsForAcls(String normType, String id) {
        Set<String> sources = new LinkedHashSet<>();
        TagDao tagDao = new TagDao();
        if (TYPE_DOCUMENT.equals(normType)) {
            sources.add(id);
            List<TagDto> docTags = tagDao.findByCriteria(new TagCriteria().setDocumentId(id), null);
            for (TagDto td : docTags) {
                addTagChain(td.getId(), tagDao, sources);
            }
        } else {
            addTagChain(id, tagDao, sources);
        }
        return sources;
    }

    private void addTagChain(String tagId, TagDao tagDao, Set<String> sources) {
        Set<String> visited = new HashSet<>();
        String current = tagId;
        while (!Strings.isNullOrEmpty(current) && visited.add(current)) {
            Tag tag = tagDao.getById(current);
            if (tag == null || tag.getDeleteDate() != null) {
                break;
            }
            sources.add(tag.getId());
            if (!tag.isInheritAcl()) {
                break;
            }
            current = tag.getParentId();
        }
    }

    private boolean userCanReadTarget(User user, String normType, String id,
                                      GroupDao groupDao, AclDao aclDao, RoleBaseFunctionDao roleBaseFunctionDao) {
        if (user.getRoleId() != null) {
            Set<String> fns = roleBaseFunctionDao.findByRoleId(Collections.singleton(user.getRoleId()));
            if (fns.contains(BaseFunction.ADMIN.name())) {
                return true;
            }
        }
        List<GroupDto> groups = groupDao.findByCriteria(new GroupCriteria().setUserId(user.getId()), null);
        List<String> targetIdList = new ArrayList<>();
        targetIdList.add(user.getId());
        for (GroupDto g : groups) {
            targetIdList.add(g.getId());
        }
        Group common = groupDao.getActiveByName(COMMON_GROUP);
        if (common != null && !targetIdList.contains(common.getId())) {
            targetIdList.add(common.getId());
        }
        if (TYPE_DOCUMENT.equals(normType)) {
            return aclDao.checkPermission(id, PermType.READ, targetIdList);
        }
        return aclDao.checkPermission(id, PermType.READ, targetIdList);
    }
}

package com.sismics.docs.core.util;

import com.google.common.base.Strings;
import com.sismics.docs.core.constant.AclType;
import com.sismics.docs.core.constant.ConfigType;
import com.sismics.docs.core.constant.PermType;
import com.sismics.docs.core.dao.AclDao;
import com.sismics.docs.core.dao.ConfigDao;
import com.sismics.docs.core.dao.DocumentDao;
import com.sismics.docs.core.dao.FileDao;
import com.sismics.docs.core.dao.GroupDao;
import com.sismics.docs.core.dao.TagDao;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.event.DocumentCreatedAsyncEvent;
import com.sismics.docs.core.model.context.AppContext;
import com.sismics.docs.core.model.jpa.Acl;
import com.sismics.docs.core.model.jpa.Config;
import com.sismics.docs.core.model.jpa.Document;
import com.sismics.docs.core.model.jpa.DocumentTag;
import com.sismics.docs.core.model.jpa.File;
import com.sismics.docs.core.model.jpa.Group;
import com.sismics.docs.core.model.jpa.Tag;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.model.jpa.UserGroup;
import com.sismics.util.context.ThreadLocalContext;
import jakarta.persistence.EntityManager;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Date;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * Ensures the built-in {@code common} group exists and seeds bundled multi-language
 * user manual PDFs from {@code classpath:manuals/} into a {@code User Manual}
 * document tagged with {@code manuals} (readable by the {@code common} group).
 */
public final class ManualSeedService {
    private static final Logger log = LoggerFactory.getLogger(ManualSeedService.class);

    public static final String COMMON_GROUP_NAME = "common";
    public static final String MANUALS_TAG_NAME = "manuals";
    public static final String MANUALS_DOC_TITLE = "User Manual";

    private static final String MANUALS_RESOURCE_DIR = "manuals";
    private static final String MANUALS_TAG_COLOR = "#2e7d32";
    private static final String MANUAL_PDF_SUFFIX = ".pdf";

    private static final java.util.Map<String, String> FILENAME_TO_LOCALE = createFilenameToLocaleMap();

    private static java.util.Map<String, String> createFilenameToLocaleMap() {
        java.util.Map<String, String> map = new java.util.LinkedHashMap<>();
        map.put("繁體使用手冊.pdf", "zh_TW");
        map.put("简体使用手册.pdf", "zh_CN");
        map.put("User Manual.pdf", "en");
        map.put("日本語ユーザーマニュアル.pdf", "ja");
        map.put("Hướng dẫn sử dụng.pdf", "vi");
        map.put("Benutzerhandbuch.pdf", "de");
        map.put("Manuel utilisateur.pdf", "fr");
        map.put("Manual de usuario.pdf", "es");
        map.put("Manual do Utilizador.pdf", "pt");
        map.put("Manual do Usuário (BR).pdf", "pt_BR");
        map.put("Manuale utente.pdf", "it");
        map.put("Instrukcja obsługi.pdf", "pl");
        map.put("Руководство пользователя.pdf", "ru");
        map.put("Εγχειρίδιο χρήστη.pdf", "el");
        map.put("Manuali i përdoruesit.pdf", "sq_AL");
        map.put("Корисничко упутство.pdf", "sr");
        return java.util.Collections.unmodifiableMap(map);
    }

    private ManualSeedService() {
    }

    /**
     * Ensures the built-in {@code common} group exists and all active non-guest users belong to it.
     * Safe to call repeatedly across startups.
     */
    public static void ensureCommonGroup() {
        TransactionUtil.handle(() -> {
            User admin = resolveAdminUser();
            String actorId = admin != null ? admin.getId() : "admin";
            Group commonGroup = findOrCreateCommonGroupInTx(actorId);
            if (commonGroup == null) {
                return;
            }
            EntityManager em = ThreadLocalContext.get().getEntityManager();
            List<User> activeUsers = em.createQuery(
                    "select u from User u where u.deleteDate is null",
                    User.class)
                    .getResultList();
            for (User u : activeUsers) {
                if (!"guest".equalsIgnoreCase(u.getUsername())) {
                    ensureUserInGroupInTx(em, commonGroup.getId(), u.getId());
                }
            }
            // Ensure built-in Internal Memo workflow model exists (idempotent)
            ensureInternalMemoWorkflowInTx(em, actorId);

            // Ensure built-in workflow models are startable by the common group
            for (String modelId : new String[] { "default-leave-request", "default-document-review", "default-internal-memo" }) {
                Number exists = (Number) em.createNativeQuery(
                        "select count(1) from T_ROUTE_MODEL where RTM_ID_C = :id and RTM_DELETEDATE_D is null")
                        .setParameter("id", modelId)
                        .getSingleResult();
                if (exists != null && exists.longValue() > 0) {
                    ensureAclInTx(em, modelId, commonGroup.getId(), PermType.READ, actorId);
                }
            }
        });
    }

    private static void ensureInternalMemoWorkflowInTx(EntityManager em, String actorId) {
        Number count = (Number) em.createNativeQuery(
                "select count(1) from T_ROUTE_MODEL where RTM_ID_C = 'default-internal-memo'")
                .getSingleResult();
        if (count != null && count.longValue() > 0) {
            return;
        }
        String formFieldsJson = "["
                + "{\"key\":\"priority\",\"type\":\"SELECT\",\"label\":\"Priority\",\"required\":true,\"show_in_summary\":true,\"options\":[\"Normal\",\"Urgent\"]},"
                + "{\"key\":\"recipients\",\"type\":\"TARGET_PICKER\",\"label\":\"Countersign Units / Recipients\",\"required\":true,\"show_in_summary\":true}"
                + "]";
        String stepsJson = "["
                + "{\"type\":\"APPROVE\",\"name\":\"Countersign Review\",\"allow_upload\":true,\"require_upload\":false,\"allow_reject\":true,\"allow_reassign\":true,"
                + "\"multi_mode\":\"PARALLEL\",\"parallel_mode\":\"ALL\",\"group_expand_mode\":\"GROUP_MANAGER\","
                + "\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}],"
                + "\"target\":{\"type\":\"FORM_TARGETS\",\"name\":\"recipients\"}}"
                + "]";
        com.sismics.docs.core.model.jpa.RouteModel rm = new com.sismics.docs.core.model.jpa.RouteModel()
                .setId("default-internal-memo")
                .setName("Internal Memo")
                .setCategory("General")
                .setVersion(1)
                .setRequireFiles(false)
                .setFormFields(formFieldsJson)
                .setSteps(stepsJson)
                .setCreateDate(new Date());
        em.persist(rm);
        ensureAclInTx(em, rm.getId(), actorId, PermType.READ, actorId);
        ensureAclInTx(em, rm.getId(), actorId, PermType.WRITE, actorId);
    }

    /**
     * Adds a newly created non-guest user to the built-in {@code common} group within the current transaction.
     */
    public static void addUserToCommonGroupInTx(String userId, String username) {
        if (Strings.isNullOrEmpty(userId) || "guest".equalsIgnoreCase(username)) {
            return;
        }
        try {
            EntityManager em = ThreadLocalContext.get() != null ? ThreadLocalContext.get().getEntityManager() : null;
            if (em == null) {
                return;
            }
            Group commonGroup = new GroupDao().getActiveByName(COMMON_GROUP_NAME);
            if (commonGroup == null) {
                return;
            }
            ensureUserInGroupInTx(em, commonGroup.getId(), userId);
        } catch (Exception e) {
            log.warn("Could not add user {} to default common group", username, e);
        }
    }

    /**
     * Seeds any bundled {@code FormosaBearV_Manual_*.pdf} files that have not yet been recorded in
     * {@link ConfigType#MANUALS_SEEDED}. Waits until file encryption mode is locked.
     */
    public static void seedBundledManuals() {
        Set<String> bundledFiles = discoverBundledManualPdfs();
        if (bundledFiles.isEmpty()) {
            return;
        }

        TransactionUtil.handle(() -> {
            if (!ConfigUtil.isFileEncryptLocked()) {
                log.debug("Skipping bundled manual seed until file encryption mode is locked");
                return;
            }

            User admin = resolveAdminUser();
            if (admin == null) {
                log.debug("Skipping bundled manual seed because admin user is not initialized");
                return;
            }

            Group commonGroup = findOrCreateCommonGroupInTx(admin.getId());
            ConfigDao configDao = new ConfigDao();
            Config seededConfig = configDao.getById(ConfigType.MANUALS_SEEDED);
            Set<String> seeded = parseSeededSet(seededConfig == null ? null : seededConfig.getValue());

            List<String> unseeded = new ArrayList<>();
            for (String fileName : bundledFiles) {
                String token = toSeedToken(fileName);
                if (!seeded.contains(token) && !seeded.contains(fileName)) {
                    unseeded.add(fileName);
                }
            }

            EntityManager em = ThreadLocalContext.get().getEntityManager();
            String description = buildManualsDescription(bundledFiles);
            if (unseeded.isEmpty()) {
                List<Document> existingDocs = em.createQuery(
                        "select d from Document d where d.title = :title and d.userId = :userId and d.deleteDate is null",
                        Document.class)
                        .setParameter("title", MANUALS_DOC_TITLE)
                        .setParameter("userId", admin.getId())
                        .setMaxResults(1)
                        .getResultList();
                if (!existingDocs.isEmpty()) {
                    Document existingDoc = existingDocs.get(0);
                    if (!Strings.isNullOrEmpty(description) && !description.equals(existingDoc.getDescription())) {
                        existingDoc.setDescription(description);
                        new DocumentDao().update(existingDoc, admin.getId());
                    }
                }
                return;
            }

            String tagId = findOrCreateManualsTag(em, admin.getId(), commonGroup);
            Document document = findOrCreateManualsDocument(em, admin.getId(), commonGroup, tagId, description);

            boolean updated = false;
            for (String fileName : unseeded) {
                if (seedSingleManualPdf(fileName, document, admin.getId())) {
                    seeded.add(toSeedToken(fileName));
                    updated = true;
                }
            }

            if (updated) {
                configDao.update(ConfigType.MANUALS_SEEDED, StringUtils.abbreviate(String.join(",", seeded), 250));
            }
        });
    }

    private static Group findOrCreateCommonGroupInTx(String actorId) {
        GroupDao groupDao = new GroupDao();
        Group existing = groupDao.getActiveByName(COMMON_GROUP_NAME);
        if (existing != null) {
            return existing;
        }
        Group group = new Group();
        group.setName(COMMON_GROUP_NAME);
        group.setDescription("Default group for all users");
        groupDao.create(group, actorId);
        return group;
    }

    private static void ensureUserInGroupInTx(EntityManager em, String groupId, String userId) {
        Long count = em.createQuery(
                "select count(ug) from UserGroup ug where ug.groupId = :groupId and ug.userId = :userId and ug.deleteDate is null",
                Long.class)
                .setParameter("groupId", groupId)
                .setParameter("userId", userId)
                .getSingleResult();
        if (count != null && count > 0) {
            return;
        }
        UserGroup ug = new UserGroup();
        ug.setGroupId(groupId);
        ug.setUserId(userId);
        new GroupDao().addMember(ug);
    }

    private static User resolveAdminUser() {
        UserDao userDao = new UserDao();
        User admin = userDao.getById("admin");
        if (admin != null && admin.getDeleteDate() == null) {
            return admin;
        }
        return userDao.getActiveByUsername("admin");
    }

    private static Set<String> parseSeededSet(String raw) {
        Set<String> result = new LinkedHashSet<>();
        if (Strings.isNullOrEmpty(raw)) {
            return result;
        }
        for (String token : raw.split(",")) {
            String trimmed = token.trim();
            if (!trimmed.isEmpty()) {
                result.add(trimmed);
            }
        }
        return result;
    }

    private static String findOrCreateManualsTag(EntityManager em, String adminId, Group commonGroup) {
        List<Tag> existing = em.createQuery(
                "select t from Tag t where t.name = :name and t.userId = :userId and t.deleteDate is null",
                Tag.class)
                .setParameter("name", MANUALS_TAG_NAME)
                .setParameter("userId", adminId)
                .setMaxResults(1)
                .getResultList();
        if (!existing.isEmpty()) {
            String tagId = existing.get(0).getId();
            ensureAclInTx(em, tagId, adminId, PermType.READ, adminId);
            ensureAclInTx(em, tagId, adminId, PermType.WRITE, adminId);
            if (commonGroup != null) {
                ensureAclInTx(em, tagId, commonGroup.getId(), PermType.READ, adminId);
            }
            return tagId;
        }

        Tag tag = new Tag();
        tag.setName(MANUALS_TAG_NAME);
        tag.setColor(MANUALS_TAG_COLOR);
        tag.setDescription("Built-in user manuals");
        tag.setUserId(adminId);
        tag.setCreateDate(new Date());
        tag.setHidden(false);
        String tagId = new TagDao().create(tag, adminId);

        ensureAclInTx(em, tagId, adminId, PermType.READ, adminId);
        ensureAclInTx(em, tagId, adminId, PermType.WRITE, adminId);
        if (commonGroup != null) {
            ensureAclInTx(em, tagId, commonGroup.getId(), PermType.READ, adminId);
        }
        return tagId;
    }

    private static Document findOrCreateManualsDocument(EntityManager em, String adminId, Group commonGroup, String tagId, String description) {
        List<Document> existing = em.createQuery(
                "select d from Document d where d.title = :title and d.userId = :userId and d.deleteDate is null",
                Document.class)
                .setParameter("title", MANUALS_DOC_TITLE)
                .setParameter("userId", adminId)
                .setMaxResults(1)
                .getResultList();

        TagDao tagDao = new TagDao();
        DocumentDao documentDao = new DocumentDao();
        if (!existing.isEmpty()) {
            Document doc = existing.get(0);
            ensureDocumentHasTag(em, tagDao, doc.getId(), tagId);
            ensureAclInTx(em, doc.getId(), adminId, PermType.READ, adminId);
            ensureAclInTx(em, doc.getId(), adminId, PermType.WRITE, adminId);
            if (commonGroup != null) {
                ensureAclInTx(em, doc.getId(), commonGroup.getId(), PermType.READ, adminId);
            }
            if (!Strings.isNullOrEmpty(description) && !description.equals(doc.getDescription())) {
                doc.setDescription(description);
                documentDao.update(doc, adminId);
            }
            return doc;
        }

        Document doc = new Document();
        doc.setUserId(adminId);
        doc.setTitle(MANUALS_DOC_TITLE);
        doc.setDescription(description);
        doc.setLanguage("eng");
        doc.setCreateDate(new Date());
        String docId = documentDao.create(doc, adminId);

        ensureAclInTx(em, docId, adminId, PermType.READ, adminId);
        ensureAclInTx(em, docId, adminId, PermType.WRITE, adminId);
        if (commonGroup != null) {
            ensureAclInTx(em, docId, commonGroup.getId(), PermType.READ, adminId);
        }
        tagDao.updateTagList(docId, Set.of(tagId));

        DocumentCreatedAsyncEvent event = new DocumentCreatedAsyncEvent();
        event.setUserId(adminId);
        event.setDocumentId(docId);
        ThreadLocalContext.get().addAsyncEvent(event);

        return doc;
    }

    private static void ensureAclInTx(EntityManager em, String sourceId, String targetId, PermType perm, String actorId) {
        Long count = em.createQuery(
                "select count(a) from Acl a where a.sourceId = :sourceId and a.targetId = :targetId and a.perm = :perm and a.deleteDate is null",
                Long.class)
                .setParameter("sourceId", sourceId)
                .setParameter("targetId", targetId)
                .setParameter("perm", perm)
                .getSingleResult();
        if (count != null && count > 0) {
            return;
        }
        Acl acl = new Acl();
        acl.setPerm(perm);
        acl.setType(AclType.USER);
        acl.setSourceId(sourceId);
        acl.setTargetId(targetId);
        new AclDao().create(acl, actorId);
    }

    private static void ensureDocumentHasTag(EntityManager em, TagDao tagDao, String documentId, String tagId) {
        List<DocumentTag> currentTags = em.createQuery(
                "select dt from DocumentTag dt where dt.documentId = :documentId and dt.deleteDate is null",
                DocumentTag.class)
                .setParameter("documentId", documentId)
                .getResultList();
        Set<String> tagIds = new HashSet<>();
        boolean alreadyPresent = false;
        for (DocumentTag dt : currentTags) {
            tagIds.add(dt.getTagId());
            if (tagId.equals(dt.getTagId())) {
                alreadyPresent = true;
            }
        }
        if (!alreadyPresent) {
            tagIds.add(tagId);
            tagDao.updateTagList(documentId, tagIds);
        }
    }

    private static String buildManualsDescription(Set<String> bundledFiles) {
        StringBuilder sb = new StringBuilder();
        sb.append("<p>VBear User Manuals (PDF). Select your language file below:</p>")
          .append("<ul>")
          .append("<li><strong>zh_TW</strong>: 繁體中文 — VBear 使用手冊</li>")
          .append("<li><strong>zh_CN</strong>: 简体中文 — VBear 使用手册</li>")
          .append("<li><strong>en</strong>: English — VBear User Manual</li>")
          .append("<li><strong>ja</strong>: 日本語 — VBear ユーザーマニュアル</li>")
          .append("<li><strong>vi</strong>: Tiếng Việt — Hướng dẫn sử dụng VBear</li>")
          .append("<li><strong>de</strong>: Deutsch — VBear Benutzerhandbuch</li>")
          .append("<li><strong>fr</strong>: Français — Manuel utilisateur VBear</li>")
          .append("<li><strong>es</strong>: Español — Manual de usuario de VBear</li>")
          .append("<li><strong>pt</strong>: Português — Manual do Utilizador VBear</li>")
          .append("<li><strong>pt_BR</strong>: Português (Brasil) — Manual do Usuário VBear</li>")
          .append("<li><strong>it</strong>: Italiano — Manuale utente VBear</li>")
          .append("<li><strong>pl</strong>: Polski — Instrukcja obsługi VBear</li>")
          .append("<li><strong>ru</strong>: Русский — Руководство пользователя VBear</li>")
          .append("<li><strong>el</strong>: Ελληνικά — Εγχειρίδιο χρήστη VBear</li>")
          .append("<li><strong>sq_AL</strong>: Shqip — Manuali i përdoruesit VBear</li>")
          .append("<li><strong>sr</strong>: Српски — Корисничко упутство VBear</li>")
          .append("</ul>");
        return StringUtils.abbreviate(sb.toString(), 4000);
    }

    private static boolean seedSingleManualPdf(String fileName, Document document, String adminId) {
        for (File existingFile : new FileDao().getByDocumentId(adminId, document.getId())) {
            if (fileName.equals(existingFile.getName())) {
                return true;
            }
        }
        String resourcePath = MANUALS_RESOURCE_DIR + "/" + fileName;
        ClassLoader cl = ManualSeedService.class.getClassLoader();
        try (InputStream is = cl.getResourceAsStream(resourcePath)) {
            if (is == null) {
                log.warn("Bundled manual resource not found on classpath: {}", resourcePath);
                return false;
            }
            String tempName = toSeedToken(fileName) + ".pdf";
            Path tempFile = AppContext.getInstance().getFileService().createTemporaryFile(tempName);
            Files.copy(is, tempFile, StandardCopyOption.REPLACE_EXISTING);
            FileUtil.createFile(fileName, null, tempFile, Files.size(tempFile),
                    document.getLanguage(), adminId, document.getId());
            log.info("Seeded bundled manual '{}' into document '{}'", fileName, document.getId());
            return true;
        } catch (Exception e) {
            log.error("Failed to seed bundled manual '{}'", fileName, e);
            return false;
        }
    }

    /**
     * Discovers all {@code FormosaBearV_Manual_*.pdf} files located directly under {@code classpath:manuals/}.
     */
    static Set<String> discoverBundledManualPdfs() {
        Set<String> result = new TreeSet<>();
        ClassLoader cl = ManualSeedService.class.getClassLoader();
        try {
            Enumeration<URL> urls = cl.getResources(MANUALS_RESOURCE_DIR);
            while (urls.hasMoreElements()) {
                URL url = urls.nextElement();
                String protocol = url.getProtocol();
                if ("file".equals(protocol)) {
                    collectFromDirectory(Paths.get(url.toURI()), result);
                } else if ("jar".equals(protocol)) {
                    collectFromJar(url, result);
                }
            }
        } catch (IOException | URISyntaxException e) {
            log.warn("Unable to scan bundled manuals directory on classpath", e);
        }
        return result;
    }

    private static void collectFromDirectory(Path dir, Set<String> result) throws IOException {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile)
                    .map(p -> p.getFileName().toString())
                    .filter(ManualSeedService::isManualPdfName)
                    .forEach(result::add);
        }
    }

    private static void collectFromJar(URL url, Set<String> result) throws IOException {
        JarURLConnection conn = (JarURLConnection) url.openConnection();
        conn.setUseCaches(false);
        String prefix = MANUALS_RESOURCE_DIR + "/";
        try (JarFile jarFile = conn.getJarFile()) {
            Enumeration<JarEntry> entries = jarFile.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName();
                if (name.startsWith(prefix)) {
                    String fileName = name.substring(prefix.length());
                    if (!fileName.contains("/") && isManualPdfName(fileName)) {
                        result.add(fileName);
                    }
                }
            }
        }
    }

    private static boolean isManualPdfName(String fileName) {
        return fileName.endsWith(MANUAL_PDF_SUFFIX) && fileName.length() > MANUAL_PDF_SUFFIX.length();
    }

    private static String toSeedToken(String fileName) {
        String mapped = FILENAME_TO_LOCALE.get(fileName);
        if (mapped != null) {
            return mapped;
        }
        if (isManualPdfName(fileName)) {
            return fileName.substring(0, fileName.length() - MANUAL_PDF_SUFFIX.length());
        }
        return fileName;
    }
}

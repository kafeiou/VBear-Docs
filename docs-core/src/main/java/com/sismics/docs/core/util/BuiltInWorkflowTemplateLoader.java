package com.sismics.docs.core.util;

import com.google.common.base.Strings;
import com.sismics.docs.core.constant.PermType;
import com.sismics.docs.core.dao.AclDao;
import com.sismics.docs.core.dao.GroupDao;
import com.sismics.docs.core.model.jpa.Acl;
import com.sismics.docs.core.model.jpa.Group;
import com.sismics.docs.core.model.jpa.RouteModel;
import com.sismics.docs.core.service.WorkflowDocxTemplateService;
import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Loads localized built-in workflow JSON templates from {@code /workflows/<folder>/<locale>.json}
 * and maps the 16 UI locales to ISO-639-3 document default languages.
 */
public final class BuiltInWorkflowTemplateLoader {
    private static final Logger log = LoggerFactory.getLogger(BuiltInWorkflowTemplateLoader.class);

    public static final List<String> TEMPLATE_FOLDERS = List.of(
            "leave-request",
            "document-review",
            "internal-memo"
    );

    public static final Map<String, String> LOCALE_TO_DOC_LANG = new LinkedHashMap<>();
    static {
        LOCALE_TO_DOC_LANG.put("en", "eng");
        LOCALE_TO_DOC_LANG.put("zh_TW", "chi_tra");
        LOCALE_TO_DOC_LANG.put("zh_CN", "chi_sim");
        LOCALE_TO_DOC_LANG.put("ja", "jpn");
        LOCALE_TO_DOC_LANG.put("vi", "vie");
        LOCALE_TO_DOC_LANG.put("de", "deu");
        LOCALE_TO_DOC_LANG.put("fr", "fra");
        LOCALE_TO_DOC_LANG.put("es", "spa");
        LOCALE_TO_DOC_LANG.put("it", "ita");
        LOCALE_TO_DOC_LANG.put("pt", "por");
        LOCALE_TO_DOC_LANG.put("pt_BR", "por");
        LOCALE_TO_DOC_LANG.put("pl", "pol");
        LOCALE_TO_DOC_LANG.put("ru", "rus");
        LOCALE_TO_DOC_LANG.put("el", "ell");
        LOCALE_TO_DOC_LANG.put("sq_AL", "sqi");
        LOCALE_TO_DOC_LANG.put("sr", "srp");
    }

    private BuiltInWorkflowTemplateLoader() {
    }

    public static boolean isSupportedLocale(String locale) {
        return !Strings.isNullOrEmpty(locale) && LOCALE_TO_DOC_LANG.containsKey(locale.trim());
    }

    public static String normalizeLocale(String locale) {
        if (Strings.isNullOrEmpty(locale)) {
            return "en";
        }
        String trimmed = locale.trim().replace('-', '_');
        if (LOCALE_TO_DOC_LANG.containsKey(trimmed)) {
            return trimmed;
        }
        String lower = trimmed.toLowerCase(java.util.Locale.ROOT);
        for (String key : LOCALE_TO_DOC_LANG.keySet()) {
            if (key.toLowerCase(java.util.Locale.ROOT).equals(lower)) {
                return key;
            }
        }
        if (lower.startsWith("zh")) {
            return (lower.contains("cn") || lower.contains("hans")) ? "zh_CN" : "zh_TW";
        }
        String prefix = lower.contains("_") ? lower.substring(0, lower.indexOf('_')) : lower;
        if (LOCALE_TO_DOC_LANG.containsKey(prefix)) {
            return prefix;
        }
        return "en";
    }

    public static final String DEFAULT_SITE_NAME_ZH_TW = "V熊厲害文管系統";
    public static final String DEFAULT_SITE_NAME_ZH_CN = "V熊厉害文档系统";
    public static final String DEFAULT_SITE_NAME_JA = "VBear 文書管理";
    public static final String DEFAULT_SITE_NAME_OTHER = "VBear Docs";

    public static String toDocumentLanguage(String locale) {
        return LOCALE_TO_DOC_LANG.getOrDefault(normalizeLocale(locale), "eng");
    }

    /**
     * Returns the default localized site name for the given UI locale.
     */
    public static String toDefaultSiteName(String locale) {
        String norm = normalizeLocale(locale);
        if ("zh_TW".equals(norm)) {
            return DEFAULT_SITE_NAME_ZH_TW;
        }
        if ("zh_CN".equals(norm)) {
            return DEFAULT_SITE_NAME_ZH_CN;
        }
        if ("ja".equals(norm)) {
            return DEFAULT_SITE_NAME_JA;
        }
        return DEFAULT_SITE_NAME_OTHER;
    }

    private static String sanitizeLocaleForTemplatePath(String locale) {
        String norm = normalizeLocale(locale);
        if (!LOCALE_TO_DOC_LANG.containsKey(norm)
                || norm.contains("..")
                || norm.contains("/")
                || norm.contains("\\")) {
            throw new IllegalArgumentException("Invalid built-in template locale: " + locale);
        }
        return norm;
    }

    public static JsonObject loadTemplate(String folder, String locale) {
        if (Strings.isNullOrEmpty(folder)) {
            throw new IllegalArgumentException("Invalid built-in template folder: " + folder);
        }
        String safeFolder = folder.trim();
        if (!TEMPLATE_FOLDERS.contains(safeFolder)) {
            throw new IllegalArgumentException("Invalid built-in template folder: " + folder);
        }

        String norm = sanitizeLocaleForTemplatePath(locale);

        String path = "/workflows/" + safeFolder + "/" + norm + ".json";
        InputStream is = BuiltInWorkflowTemplateLoader.class.getResourceAsStream(path);
        if (is == null && !"en".equals(norm)) {
            path = "/workflows/" + safeFolder + "/en.json";
            is = BuiltInWorkflowTemplateLoader.class.getResourceAsStream(path);
        }
        if (is == null) {
            throw new IllegalStateException("Built-in workflow template not found: " + path);
        }
        try (InputStream stream = is;
             JsonReader reader = Json.createReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            return reader.readObject();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to parse built-in workflow template: " + path, e);
        }
    }

    /**
     * Imports or updates the 3 built-in workflow models in the requested locale within the active transaction.
     * Any model that already has live {@code T_ROUTE} instances is preserved untouched.
     */
    public static int applyBuiltInTemplatesInTx(EntityManager em, String locale, String actorId) {
        String norm = normalizeLocale(locale);
        int applied = 0;
        Group commonGroup = new GroupDao().getActiveByName(ManualSeedService.COMMON_GROUP_NAME);

        for (String folder : TEMPLATE_FOLDERS) {
            JsonObject tpl = loadTemplate(folder, norm);
            String id = tpl.getString("id");
            String name = tpl.getString("name");
            String category = tpl.getString("category", null);
            boolean requireFiles = tpl.getBoolean("require_files", false);
            String apiSlug = tpl.getString("api_slug", null);
            JsonArray formFields = tpl.getJsonArray("form_fields");
            JsonArray steps = tpl.getJsonArray("steps");

            // Protect models that already have live workflow instances
            Number routeCount = (Number) em.createNativeQuery(
                    "select count(1) from T_ROUTE where RTE_IDROUTEMODEL_C = :id and RTE_DELETEDATE_D is null")
                    .setParameter("id", id)
                    .getSingleResult();
            if (routeCount != null && routeCount.longValue() > 0) {
                log.info("Skipping built-in workflow template '{}' because live routes already exist", id);
                continue;
            }

            String[] docxInfo = null;
            try {
                docxInfo = saveBuiltInDocxTemplate(folder, norm, tpl);
            } catch (Exception e) {
                log.warn("Failed to attach built-in DOCX template for {}/{}: {}", folder, norm, e.getMessage());
            }

            RouteModel rm = em.find(RouteModel.class, id);
            if (rm != null && rm.getDeleteDate() == null) {
                rm.setName(name)
                        .setCategory(category)
                        .setRequireFiles(requireFiles)
                        .setFormFields(formFields != null ? formFields.toString() : null)
                        .setSteps(steps != null ? steps.toString() : "[]");
                if (docxInfo != null) {
                    rm.setDocxTemplateId(docxInfo[0])
                            .setDocxTemplateName(docxInfo[1])
                            .setDocxAppendHistory(true);
                }
                if (Strings.isNullOrEmpty(rm.getApiSlug()) && !Strings.isNullOrEmpty(apiSlug)) {
                    rm.setApiSlug(apiSlug);
                }
                em.merge(rm);
            } else if (rm == null) {
                rm = new RouteModel()
                        .setId(id)
                        .setName(name)
                        .setCategory(category)
                        .setVersion(1)
                        .setRequireFiles(requireFiles)
                        .setApiEnabled(false)
                        .setApiSlug(apiSlug)
                        .setFormFields(formFields != null ? formFields.toString() : null)
                        .setSteps(steps != null ? steps.toString() : "[]")
                        .setDocxTemplateId(docxInfo != null ? docxInfo[0] : null)
                        .setDocxTemplateName(docxInfo != null ? docxInfo[1] : null)
                        .setDocxAppendHistory(true)
                        .setCreateDate(new Date());
                em.persist(rm);
                ensureAcl(em, id, "administrators", PermType.READ, actorId);
                ensureAcl(em, id, "administrators", PermType.WRITE, actorId);
            }
            if (commonGroup != null) {
                ensureAcl(em, id, commonGroup.getId(), PermType.READ, actorId);
            }
            applied++;
        }
        return applied;
    }

    /**
     * Resolves a static /workflows/{folder}/{locale}.docx resource if present; otherwise generates
     * a clean A4 starter .docx from the localized JSON definition and saves it via WorkflowDocxTemplateService.
     *
     * @return 2-element array [templateUuid, fileName]
     */
    public static String[] saveBuiltInDocxTemplate(String folder, String locale, JsonObject tpl) throws Exception {
        String rawFolder = folder == null ? "" : folder.trim();
        int folderIdx = TEMPLATE_FOLDERS.indexOf(rawFolder);
        if (folderIdx < 0) {
            throw new IllegalArgumentException("Invalid built-in workflow folder: " + rawFolder);
        }
        String safeFolder = TEMPLATE_FOLDERS.get(folderIdx);
        String norm = sanitizeLocaleForTemplatePath(locale);
        String name = tpl != null ? tpl.getString("name", safeFolder) : safeFolder;
        String safeFileBase = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (safeFileBase.isEmpty()) safeFileBase = safeFolder;
        String fileName = safeFileBase + "-" + norm + ".docx";

        byte[] docxBytes;
        String staticPath = "/workflows/" + safeFolder + "/" + norm + ".docx";
        try (InputStream staticIn = BuiltInWorkflowTemplateLoader.class.getResourceAsStream(staticPath)) {
            if (staticIn != null) {
                docxBytes = staticIn.readAllBytes();
            } else {
                String fieldsJson = (tpl != null && tpl.containsKey("form_fields") && !tpl.isNull("form_fields"))
                        ? tpl.getJsonArray("form_fields").toString() : "[]";
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                new WorkflowDocxTemplateService().generateStarterDocx(name, fieldsJson, norm, baos);
                docxBytes = baos.toByteArray();
            }
        }

        WorkflowDocxTemplateService svc = new WorkflowDocxTemplateService();
        String templateId = svc.saveTemplate(new ByteArrayInputStream(docxBytes), fileName);
        return new String[]{templateId, fileName};
    }

    private static void ensureAcl(EntityManager em, String sourceId, String targetId, PermType perm, String actorId) {
        Number exists = (Number) em.createNativeQuery(
                "select count(1) from T_ACL where ACL_SOURCEID_C = :src and ACL_TARGETID_C = :tgt and ACL_PERM_C = :perm and ACL_DELETEDATE_D is null")
                .setParameter("src", sourceId)
                .setParameter("tgt", targetId)
                .setParameter("perm", perm.name())
                .getSingleResult();
        if (exists != null && exists.longValue() > 0) {
            return;
        }
        Acl acl = new Acl();
        acl.setSourceId(sourceId);
        acl.setTargetId(targetId);
        acl.setPerm(perm);
        new AclDao().create(acl, actorId);
    }
}

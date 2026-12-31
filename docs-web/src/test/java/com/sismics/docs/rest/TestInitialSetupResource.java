package com.sismics.docs.rest;

import com.sismics.docs.core.util.BuiltInWorkflowTemplateLoader;
import com.sismics.docs.core.util.WorkflowFormUtil;
import com.sismics.util.filter.TokenBasedSecurityFilter;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Form;
import jakarta.ws.rs.core.Response;
import org.junit.Assert;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

/**
 * Tests for the 48 localized built-in workflow JSON templates and POST /api/app/initial_setup.
 */
public class TestInitialSetupResource extends BaseJerseyTest {

    @Test
    public void testAll48TemplatesValidAndInitialSetupEndpoint() throws Exception {
        // 1. Validate all 48 JSON files (3 folders x 16 locales)
        for (String folder : BuiltInWorkflowTemplateLoader.TEMPLATE_FOLDERS) {
            for (String locale : BuiltInWorkflowTemplateLoader.LOCALE_TO_DOC_LANG.keySet()) {
                JsonObject tpl = BuiltInWorkflowTemplateLoader.loadTemplate(folder, locale);
                Assert.assertNotNull("Template missing for " + folder + "/" + locale, tpl);
                JsonArray validated = WorkflowFormUtil.validateAndNormalizeFieldsArray(tpl.getJsonArray("form_fields"));
                Assert.assertTrue("Expected form_fields in " + folder + "/" + locale, validated.size() >= 2);
                if ("document-review".equals(folder)) {
                    boolean found4ColGrid = false;
                    boolean foundChangeType = false;
                    boolean foundEffectiveDateOptionalAndDcc = false;
                    boolean foundTrainingRequired = false;
                    for (int i = 0; i < validated.size(); i++) {
                        JsonObject f = validated.getJsonObject(i);
                        String k = f.getString("key", "");
                        if ("GRID".equals(f.getString("type", ""))
                                && "revision_items".equals(k)
                                && f.getJsonArray("columns").size() == 4) {
                            found4ColGrid = true;
                        } else if ("change_type".equals(k) && "SELECT".equals(f.getString("type", ""))) {
                            foundChangeType = true;
                        } else if ("effective_date".equals(k) && "DATE".equals(f.getString("type", ""))
                                && !f.getBoolean("required", false)
                                && f.containsKey("editable_by")
                                && f.getJsonArray("editable_by").size() == 2
                                && "INITIATOR".equals(f.getJsonArray("editable_by").getString(0))
                                && "STEP:2".equals(f.getJsonArray("editable_by").getString(1))) {
                            foundEffectiveDateOptionalAndDcc = true;
                        } else if ("training_required".equals(k) && "CHECKBOX".equals(f.getString("type", ""))
                                && !f.getBoolean("required", false)) {
                            foundTrainingRequired = true;
                        }
                    }
                    Assert.assertTrue("document-review/" + locale + " must include 4-column revision_items GRID", found4ColGrid);
                    Assert.assertTrue("document-review/" + locale + " must include top-level change_type SELECT", foundChangeType);
                    Assert.assertTrue("document-review/" + locale + " must include optional top-level effective_date DATE editable by INITIATOR & STEP:2", foundEffectiveDateOptionalAndDcc);
                    Assert.assertTrue("document-review/" + locale + " must include optional top-level training_required CHECKBOX", foundTrainingRequired);
                }
            }
        }

        // 1b. Validate localized default site names across all 16 locales
        Assert.assertEquals("V熊厲害文管系統", BuiltInWorkflowTemplateLoader.toDefaultSiteName("zh_TW"));
        Assert.assertEquals("V熊厉害文档系统", BuiltInWorkflowTemplateLoader.toDefaultSiteName("zh_CN"));
        Assert.assertEquals("VBear 文書管理", BuiltInWorkflowTemplateLoader.toDefaultSiteName("ja"));
        Assert.assertEquals("VBear Docs", BuiltInWorkflowTemplateLoader.toDefaultSiteName("en"));
        Assert.assertEquals("VBear Docs", BuiltInWorkflowTemplateLoader.toDefaultSiteName("vi"));
        for (String locale : BuiltInWorkflowTemplateLoader.LOCALE_TO_DOC_LANG.keySet()) {
            String defName = BuiltInWorkflowTemplateLoader.toDefaultSiteName(locale);
            Assert.assertNotNull(defName);
            Assert.assertTrue("Default site name length out of bounds for " + locale, defName.length() >= 3 && defName.length() <= 30);
        }

        String adminToken = adminToken();
        clientUtil.createUser("setup_user");
        String userToken = clientUtil.login("setup_user");

        // 2. Non-admin gets 403
        Response nonAdminResp = target().path("/app/initial_setup").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .post(Entity.form(new Form().param("locale", "zh_TW").param("file_encrypt", "false")));
        Assert.assertEquals(403, nonAdminResp.getStatus());

        // 3. Invalid locale gets 400
        Response badLocaleResp = target().path("/app/initial_setup").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("locale", "xx_INVALID").param("file_encrypt", "false")));
        Assert.assertEquals(400, badLocaleResp.getStatus());

        // 4. Valid initial setup (zh_TW + unencrypted -> auto-sets localized default site name)
        Response okResp = target().path("/app/initial_setup").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("locale", "zh_TW").param("file_encrypt", "false")));
        Assert.assertEquals(200, okResp.getStatus());
        JsonObject okJson = okResp.readEntity(JsonObject.class);
        Assert.assertEquals("chi_tra", okJson.getString("default_language"));
        Assert.assertEquals("V熊厲害文管系統", okJson.getString("site_name"));
        Assert.assertTrue(okJson.getBoolean("file_encrypt_locked"));
        Assert.assertFalse(okJson.getBoolean("initial_setup_required"));
        Assert.assertEquals(3, okJson.getInt("imported_workflows"));

        // Verify /api/theme and SMTP_FROM_NAME reflect localized site_name
        JsonObject themeJson = target().path("/theme").request()
                .get(JsonObject.class);
        Assert.assertEquals("V熊厲害文管系統", themeJson.getString("name"));
        JsonObject smtpJson = target().path("/app/config_smtp").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals("V熊厲害文管系統", smtpJson.getString("from_name"));

        // Verify /api/app reflects locked state and default_language=chi_tra
        JsonObject appJson = target().path("/app").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertTrue(appJson.getBoolean("file_encrypt_locked"));
        Assert.assertFalse(appJson.getBoolean("initial_setup_required"));
        Assert.assertEquals("chi_tra", appJson.getString("default_language"));

        // Verify the 3 built-in models are now localized to zh_TW and purchase-requisition is absent
        JsonObject modelsResp = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Map<String, String> idToName = new HashMap<>();
        JsonArray rms = modelsResp.getJsonArray("routemodels");
        for (int i = 0; i < rms.size(); i++) {
            JsonObject rm = rms.getJsonObject(i);
            idToName.put(rm.getString("id"), rm.getString("name"));
        }
        Assert.assertEquals("請假申請單", idToName.get("default-leave-request"));
        Assert.assertEquals("文件審查流程", idToName.get("default-document-review"));
        Assert.assertEquals("內部聯絡單", idToName.get("default-internal-memo"));
        Assert.assertFalse("default-purchase-requisition should not exist", idToName.containsKey("default-purchase-requisition"));

        // 5. Verify on-demand Built-in Templates listing & preview in another locale (ja / vi)
        Response jaListResp = target().path("/routemodel/builtin/templates")
                .queryParam("locale", "ja")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get();
        Assert.assertEquals(200, jaListResp.getStatus());
        JsonObject jaListJson = jaListResp.readEntity(JsonObject.class);
        Assert.assertEquals("ja", jaListJson.getString("locale"));
        Assert.assertEquals(16, jaListJson.getJsonArray("locales").size());
        Assert.assertEquals(3, jaListJson.getJsonArray("templates").size());

        Response viPreviewResp = target().path("/routemodel/builtin/preview")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("folder", "document-review").param("locale", "vi")));
        Assert.assertEquals(200, viPreviewResp.getStatus());
        JsonObject viPreviewJson = viPreviewResp.readEntity(JsonObject.class);
        Assert.assertTrue(viPreviewJson.containsKey("workflow"));
        Assert.assertTrue(viPreviewJson.getJsonObject("workflow").getJsonArray("form_fields").size() >= 6);

        // Invalid folder gets 400
        Response badFolderResp = target().path("/routemodel/builtin/preview")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("folder", "unknown-folder").param("locale", "en")));
        Assert.assertEquals(400, badFolderResp.getStatus());

        // 5. Second call must be rejected with 400 FileEncryptLocked
        Response repeatResp = target().path("/app/initial_setup").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("locale", "ja").param("file_encrypt", "false")));
        Assert.assertEquals(400, repeatResp.getStatus());
        Assert.assertEquals("FileEncryptLocked", repeatResp.readEntity(JsonObject.class).getString("type"));
    }
}

package com.sismics.docs.rest;

import com.sismics.docs.core.dao.DocumentDao;
import com.sismics.docs.core.dao.PluginDao;
import com.sismics.docs.core.dao.TagDao;
import com.sismics.docs.core.model.jpa.Document;
import com.sismics.docs.core.model.jpa.Plugin;
import com.sismics.docs.core.model.jpa.Tag;
import com.sismics.docs.core.util.TransactionUtil;
import com.sismics.docs.core.util.plugin.PluginSeedService;
import com.sismics.util.filter.TokenBasedSecurityFilter;
import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Form;
import jakarta.ws.rs.core.Response;
import org.junit.Assert;
import org.junit.Test;

import java.io.StringReader;
import java.util.Date;
import java.util.Set;

/**
 * Exhaustive test for the official built-in plugin platform resource:
 * lazy registration on first enable, Mode B disable (deletes protected tags),
 * manual upgrade, secret masking, and legacy plugins document cleanup.
 */
public class TestPluginResource extends BaseJerseyTest {

    @Test
    public void testOfficialBuiltInPluginLifecycleAndModeBDisable() throws Exception {
        String adminToken = adminToken();
        clientUtil.createUser("plugin_user1");
        String userToken = clientUtil.login("plugin_user1");

        // 1. Third-party upload endpoint is removed (no longer accepted)
        Response uploadRemoved = target().path("/plugin/upload").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()));
        Assert.assertTrue(uploadRemoved.getStatus() == 404 || uploadRemoved.getStatus() == 405);

        // 2. Catalog lists official built-in "online-exam" before any DB registration (zero footprint)
        JsonObject catalogBefore = target().path("/plugin/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        JsonArray pluginsBefore = catalogBefore.getJsonArray("plugins");
        JsonObject examBefore = null;
        for (int i = 0; i < pluginsBefore.size(); i++) {
            JsonObject p = pluginsBefore.getJsonObject(i);
            if ("online-exam".equals(p.getString("id"))) {
                examBefore = p;
                break;
            }
        }
        Assert.assertNotNull("Expected bundled official plugin 'online-exam' in catalog", examBefore);
        Assert.assertTrue(examBefore.getBoolean("official"));
        Assert.assertFalse(examBefore.getBoolean("installed"));
        Assert.assertFalse(examBefore.getBoolean("enabled"));
        Assert.assertFalse(examBefore.getBoolean("upgrade_available"));
        String bundledVersion = examBefore.getString("bundled_version");
        Assert.assertFalse(bundledVersion.isEmpty());
        Assert.assertEquals(1, examBefore.getJsonArray("protected_tags").size());
        Assert.assertFalse(examBefore.getJsonArray("protected_tags").getJsonObject(0).getBoolean("created"));

        // Verify zero footprint: no T_PLUGIN row and no protected tag created yet
        TransactionUtil.handle(() -> {
            Assert.assertNull(new PluginDao().getById("online-exam"));
        });
        Response assetDenied = target().path("/plugin/online-exam/assets/ui/index.html").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get();
        Assert.assertEquals(Response.Status.FORBIDDEN.getStatusCode(), assetDenied.getStatus());

        // 3. First-time enable -> lazy registration + protected tag creation
        JsonObject enResp = target().path("/plugin/online-exam/enable").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()), JsonObject.class);
        Assert.assertTrue(enResp.getBoolean("enabled"));
        Assert.assertEquals(bundledVersion, enResp.getString("version"));

        JsonObject catalogEnabled = target().path("/plugin/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        JsonObject examEnabled = findPlugin(catalogEnabled.getJsonArray("plugins"), "online-exam");
        Assert.assertNotNull(examEnabled);
        Assert.assertTrue(examEnabled.getBoolean("installed"));
        Assert.assertTrue(examEnabled.getBoolean("enabled"));
        String mgmtTagId = examEnabled.getJsonArray("protected_tags").getJsonObject(0).getString("tag_id");

        // Protected tag cannot be renamed or deleted while enabled, but description is customizable
        JsonObject mgmtTagBefore = target().path("/tag/" + mgmtTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        String originalTagName = mgmtTagBefore.getString("name");

        Response updateDescResp = target().path("/tag/" + mgmtTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("name", originalTagName)
                        .param("description", "Admin customized description")));
        Assert.assertEquals(Response.Status.OK.getStatusCode(), updateDescResp.getStatus());

        Response renameBlocked = target().path("/tag/" + mgmtTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("name", "RenamedTag")));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), renameBlocked.getStatus());
        Assert.assertEquals("ProtectedPluginTag", renameBlocked.readEntity(JsonObject.class).getString("type"));

        Response delTagBlocked = target().path("/tag/" + mgmtTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete();
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), delTagBlocked.getStatus());

        // Outsider user not in ExamStudents does not see group-gated online-exam plugin
        JsonObject outsiderEnabledList = target().path("/plugin/enabled").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class);
        Assert.assertEquals(0, outsiderEnabledList.getJsonArray("plugins").size());

        // Add normal user to ExamStudents -> now sees enabled plugin and secret fields in T_PLUGIN_DATA are masked
        target().path("/group/ExamStudents").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "plugin_user1")), JsonObject.class);

        JsonObject enabledList = target().path("/plugin/enabled").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, enabledList.getJsonArray("plugins").size());

        target().path("/plugin/online-exam/data/custom/q1").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.json("{\"prompt\":\"1+1=?\",\"_secret\":\"hidden\",\"correct_answer\":\"2\"}"));

        JsonObject userData = target().path("/plugin/online-exam/data/custom").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class);
        String valStr = userData.getJsonArray("items").getJsonObject(0).getString("value");
        try (JsonReader jr = Json.createReader(new StringReader(valStr))) {
            JsonObject parsed = jr.readObject();
            Assert.assertEquals("1+1=?", parsed.getString("prompt"));
            Assert.assertFalse(parsed.containsKey("_secret"));
            Assert.assertFalse(parsed.containsKey("correct_answer"));
        }

        // 4. Manual upgrade flow: simulate older installed version "1.0.0" -> upgrade_available=true -> POST /upgrade
        TransactionUtil.handle(() -> {
            PluginDao dao = new PluginDao();
            Plugin p = dao.getById("online-exam");
            p.setVersion("1.0.0");
            dao.createOrUpdate(p);
        });

        JsonObject catalogUpgradeAvail = target().path("/plugin/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        JsonObject examNeedsUpgrade = findPlugin(catalogUpgradeAvail.getJsonArray("plugins"), "online-exam");
        Assert.assertEquals("1.0.0", examNeedsUpgrade.getString("version"));
        Assert.assertTrue(examNeedsUpgrade.getBoolean("upgrade_available"));

        JsonObject upgResp = target().path("/plugin/online-exam/upgrade").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()), JsonObject.class);
        Assert.assertEquals(bundledVersion, upgResp.getString("version"));
        Assert.assertTrue(upgResp.getBoolean("enabled"));

        // Upgrading preserves admin-customized protected tag description
        JsonObject mgmtTagPostUpgrade = target().path("/tag/" + mgmtTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals("Admin customized description", mgmtTagPostUpgrade.getString("description"));

        // 5. Mode B Disable: deletes protected tag, demo OnlineExamMaterials tag & textbook doc, preserves T_PLUGIN_DATA
        JsonObject disResp = target().path("/plugin/online-exam/disable").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()), JsonObject.class);
        Assert.assertFalse(disResp.getBoolean("enabled"));

        Response deletedTagGet = target().path("/tag/" + mgmtTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get();
        Assert.assertEquals(Response.Status.NOT_FOUND.getStatusCode(), deletedTagGet.getStatus());

        JsonObject tagsAfterDisable = target().path("/tag/list")
                .queryParam("include_hidden", "true")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        for (int i = 0; i < tagsAfterDisable.getJsonArray("tags").size(); i++) {
            String tName = tagsAfterDisable.getJsonArray("tags").getJsonObject(i).getString("name");
            Assert.assertNotEquals("OnlineExamMaterials", tName);
            Assert.assertNotEquals("SecurityFundamentals", tName);
        }

        // 6. Re-enable recreates protected tag and preserves previously stored T_PLUGIN_DATA
        JsonObject reEnResp = target().path("/plugin/online-exam/enable").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()), JsonObject.class);
        Assert.assertTrue(reEnResp.getBoolean("enabled"));

        JsonObject catalogReEnabled = target().path("/plugin/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        JsonObject examReEnabled = findPlugin(catalogReEnabled.getJsonArray("plugins"), "online-exam");
        String newMgmtTagId = examReEnabled.getJsonArray("protected_tags").getJsonObject(0).getString("tag_id");
        Assert.assertNotEquals(mgmtTagId, newMgmtTagId);

        JsonObject preservedData = target().path("/plugin/online-exam/data/custom").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, preservedData.getJsonArray("items").size());
    }

    @Test
    public void testLegacySeededPluginsCleanup() throws Exception {
        String adminToken = adminToken();

        // Trigger startup seed hook -> must NOT create a legacy "plugins" document or tag
        PluginSeedService.seedBundledPlugins();

        JsonObject adminTags = target().path("/tag/list")
                .queryParam("include_hidden", "true")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        for (int i = 0; i < adminTags.getJsonArray("tags").size(); i++) {
            Assert.assertNotEquals("plugins", adminTags.getJsonArray("tags").getJsonObject(i).getString("name"));
        }

        // Simulate a legacy environment with admin-created "plugins" tag & empty "plugins" doc -> should be cleaned up
        final String[] legacyIds = new String[2];
        TransactionUtil.handle(() -> {
            Tag tag = new Tag();
            tag.setName("plugins");
            tag.setColor("#3a87ad");
            tag.setUserId("admin");
            tag.setHidden(true);
            tag.setInheritAcl(true);
            tag.setCreateDate(new Date());
            legacyIds[0] = new TagDao().create(tag, "admin");

            Document doc = new Document();
            doc.setUserId("admin");
            doc.setTitle("plugins");
            doc.setLanguage("eng");
            doc.setCreateDate(new Date());
            legacyIds[1] = new DocumentDao().create(doc, "admin");
            new TagDao().updateTagList(legacyIds[1], Set.of(legacyIds[0]));
        });

        PluginSeedService.cleanupLegacySeededPlugins();

        TransactionUtil.handle(() -> {
            Tag t = new TagDao().getById(legacyIds[0]);
            Assert.assertTrue(t == null || t.getDeleteDate() != null);
            Document d = new DocumentDao().getById(legacyIds[1]);
            Assert.assertTrue(d == null || d.getDeleteDate() != null);
        });
    }

    private static JsonObject findPlugin(JsonArray arr, String id) {
        for (int i = 0; i < arr.size(); i++) {
            JsonObject p = arr.getJsonObject(i);
            if (id.equals(p.getString("id"))) {
                return p;
            }
        }
        return null;
    }
}

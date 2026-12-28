package com.sismics.docs.rest;

import com.sismics.docs.core.service.ResticBackupService;
import com.sismics.docs.core.service.SystemRestoreState;
import com.sismics.docs.core.util.ConfigUtil;
import com.sismics.docs.core.util.DirectoryUtil;
import com.sismics.util.filter.TokenBasedSecurityFilter;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Form;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.glassfish.jersey.media.multipart.FormDataMultiPart;
import org.glassfish.jersey.media.multipart.MultiPartFeature;
import org.junit.Assert;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Test for backup and restore resource.
 */
public class TestBackupResource extends BaseJerseyTest {

    @Test
    public void testBackupInfoAndExport() throws Exception {
        String adminToken = adminToken();

        // 1. Test GET /backup/info
        JsonObject info = target().path("/backup/info").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);

        Assert.assertNotNull(info);
        Assert.assertTrue(info.containsKey("database_driver"));
        Assert.assertTrue(info.containsKey("storage_path"));
        Assert.assertFalse(info.getString("storage_path").isEmpty());
        Assert.assertFalse("maintenance_mode must default to false", info.getBoolean("maintenance_mode"));

        // 2. Test GET /backup (ZIP export with optional note)
        String zipNote = "升級 4.0 前備份, \"重要\" \\ 100%";
        Response response = target().path("/backup")
                .queryParam("note", zipNote)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get();

        Assert.assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
        Assert.assertEquals("application/zip", response.getMediaType().toString());

        byte[] zipBytes = response.readEntity(byte[].class);
        Assert.assertTrue("ZIP byte array should not be empty", zipBytes.length > 0);

        Set<String> entries = new HashSet<>();
        String manifestContent = null;
        String dumpSqlContent = null;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries.add(entry.getName());
                if ("manifest.json".equals(entry.getName())) {
                    manifestContent = new String(zis.readAllBytes(), StandardCharsets.UTF_8);
                } else if ("dump.sql".equals(entry.getName())) {
                    dumpSqlContent = new String(zis.readAllBytes(), StandardCharsets.UTF_8);
                }
                zis.closeEntry();
            }
        }

        // Verify metadata files are present
        Assert.assertTrue("manifest.json must be present in backup", entries.contains("manifest.json"));
        Assert.assertTrue("config.json must be present in backup", entries.contains("config.json"));
        Assert.assertTrue("dump.sql must be present in backup", entries.contains("dump.sql"));
        Assert.assertNotNull("dump.sql content should be readable", dumpSqlContent);
        Assert.assertTrue("PostgreSQL dump.sql must reset session_replication_role to 'origin'",
                dumpSqlContent.contains("SET session_replication_role = 'origin'"));
        Assert.assertFalse("PostgreSQL dump.sql must not emit invalid quoted 'DEFAULT'",
                dumpSqlContent.contains("session_replication_role = 'DEFAULT'"));
        Assert.assertNotNull("manifest.json content should be readable", manifestContent);
        try (JsonReader reader = Json.createReader(new StringReader(manifestContent))) {
            JsonObject manifest = reader.readObject();
            Assert.assertEquals(zipNote, manifest.getString("note"));
        }

        // 2b. Note > 200 chars is rejected with 400 ValidationError before streaming ZIP
        String overlongNote = "a".repeat(201);
        Response tooLongZipResp = target().path("/backup")
                .queryParam("note", overlongNote)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get();
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), tooLongZipResp.getStatus());
        Assert.assertEquals("ValidationError", tooLongZipResp.readEntity(JsonObject.class).getString("type"));

        // Verify storage files are NOT packaged in the lightweight backup
        for (String entryName : entries) {
            Assert.assertFalse("storage/ files must not be inside lightweight backup ZIP", entryName.startsWith("storage/"));
        }

        // 3. Ensure storage directory exists and create a dummy file
        Path storageDir = DirectoryUtil.getBaseDataDirectory().resolve("storage");
        Files.createDirectories(storageDir);
        Path dummyFile = storageDir.resolve("dummy_test_file.txt");
        Files.writeString(dummyFile, "Important physical data that must not be wiped");

        // Verify dummy file still exists on disk
        Assert.assertTrue("Dummy physical storage file should exist", Files.exists(dummyFile));
    }

    @Test
    public void testResticStatusAndGuardrails() throws Exception {
        String adminToken = adminToken();

        // 1. Direct ADMIN can read Restic status with pagination & search parameters
        Response statusResp = target().path("/backup/restic/status")
                .queryParam("page", 1)
                .queryParam("page_size", 5)
                .queryParam("q", "upgrade")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get();
        Assert.assertEquals(Response.Status.OK.getStatusCode(), statusResp.getStatus());
        JsonObject status = statusResp.readEntity(JsonObject.class);
        Assert.assertTrue(status.containsKey("restic_installed"));
        Assert.assertTrue(status.containsKey("password_configured"));
        Assert.assertTrue(status.containsKey("repository"));
        Assert.assertFalse(status.getString("repository").isEmpty());
        Assert.assertEquals(1, status.getInt("page"));
        Assert.assertEquals(5, status.getInt("page_size"));
        Assert.assertEquals("upgrade", status.getString("search_query"));
        Assert.assertTrue(status.containsKey("total_snapshots_all"));
        Assert.assertTrue(status.containsKey("last_note"));
        Assert.assertTrue(status.containsKey("snapshots"));
        Assert.assertTrue(status.containsKey("last_phase"));
        Assert.assertFalse("maintenance_mode must default to false", status.getBoolean("maintenance_mode"));

        // 2. Non-admin user is forbidden (403)
        clientUtil.createUser("restic_nonadmin");
        String userToken = clientUtil.login("restic_nonadmin");
        Response forbiddenStatus = target().path("/backup/restic/status").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get();
        Assert.assertEquals(Response.Status.FORBIDDEN.getStatusCode(), forbiddenStatus.getStatus());

        Response forbiddenRun = target().path("/backup/restic/run").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .post(null);
        Assert.assertEquals(Response.Status.FORBIDDEN.getStatusCode(), forbiddenRun.getStatus());

        // 3. When Restic is not enabled (no password configured or no binary), run returns 400
        if (!status.getBoolean("enabled")) {
            Response notReadyResp = target().path("/backup/restic/run").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(null);
            Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), notReadyResp.getStatus());
            JsonObject err = notReadyResp.readEntity(JsonObject.class);
            String errType = err.getString("type");
            Assert.assertTrue("Expected ResticNotReady or ResticPasswordRequired, got " + errType,
                    "ResticNotReady".equals(errType) || "ResticPasswordRequired".equals(errType));
        }

        // 4. While maintenance.mode=false, BOTH restore endpoints return 403 MaintenanceModeRequired
        Response blockedResticRestore = target().path("/backup/restic/restore").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("snapshot_id", "../bad;rm -rf")));
        Assert.assertEquals(Response.Status.FORBIDDEN.getStatusCode(), blockedResticRestore.getStatus());
        Assert.assertEquals("MaintenanceModeRequired", blockedResticRestore.readEntity(JsonObject.class).getString("type"));

        try (FormDataMultiPart mp = new FormDataMultiPart()) {
            mp.field("dummy", "1");
            Response blockedZipRestore = target().register(MultiPartFeature.class).path("/backup/restore").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.entity(mp, MediaType.MULTIPART_FORM_DATA_TYPE));
            Assert.assertEquals(Response.Status.FORBIDDEN.getStatusCode(), blockedZipRestore.getStatus());
            Assert.assertEquals("MaintenanceModeRequired", blockedZipRestore.readEntity(JsonObject.class).getString("type"));
        }

        // 4b. When maintenance.mode=true in server.properties, restore endpoints unlock and validate normally
        Path serverProps = ConfigUtil.getServerPropertiesPath();
        try {
            Files.writeString(serverProps, "maintenance.mode=true\n", StandardCharsets.UTF_8);
            ConfigUtil.resetCache();

            JsonObject infoMaint = target().path("/backup/info").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .get(JsonObject.class);
            Assert.assertTrue("maintenance_mode should be true when enabled", infoMaint.getBoolean("maintenance_mode"));

            JsonObject statusMaint = target().path("/backup/restic/status").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .get(JsonObject.class);
            Assert.assertTrue("restic status maintenance_mode should be true when enabled",
                    statusMaint.getBoolean("maintenance_mode"));

            // Invalid snapshot_id format on /backup/restic/restore now passes maintenance gate -> 400 ValidationError
            Response badRestore = target().path("/backup/restic/restore").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form().param("snapshot_id", "../bad;rm -rf")));
            Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), badRestore.getStatus());
            Assert.assertEquals("ValidationError", badRestore.readEntity(JsonObject.class).getString("type"));
        } finally {
            Files.writeString(serverProps, "maintenance.mode=false\n", StandardCharsets.UTF_8);
            ConfigUtil.resetCache();
        }

        // 5. Non-admin cannot call /backup/restic/config or /backup/restic/restore (403)
        Response forbiddenCfg = target().path("/backup/restic/config").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .post(Entity.form(new Form()
                        .param("password", "strongpass123")
                        .param("confirm_password", "strongpass123")));
        Assert.assertEquals(Response.Status.FORBIDDEN.getStatusCode(), forbiddenCfg.getStatus());

        // 6. Overlong note (> 200 chars) on /backup/restic/run is rejected with 400 ValidationError
        Response badNoteRun = target().path("/backup/restic/run").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("note", "x".repeat(201))));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), badNoteRun.getStatus());
        Assert.assertEquals("ValidationError", badNoteRun.readEntity(JsonObject.class).getString("type"));

        // 7. Pure-ASCII note-b64 tag round-trip & plain note: fallback compatibility
        String trickyNote = "升級 4.0 前備份, \"重要\" \\ 100% 简体 日本語 Tiếng Việt";
        String encodedTag = ResticBackupService.encodeNoteTag(trickyNote);
        Assert.assertTrue(encodedTag.startsWith(ResticBackupService.NOTE_B64_TAG_PREFIX));
        Assert.assertTrue("Encoded note tag must be pure ASCII without commas or spaces",
                encodedTag.matches("^[A-Za-z0-9_:\\-]+$"));
        Assert.assertEquals(trickyNote, ResticBackupService.decodeNoteTag(encodedTag));
        Assert.assertEquals("CLI manual note", ResticBackupService.decodeNoteTag("note:CLI manual note"));
        Assert.assertNull(ResticBackupService.decodeNoteTag("vbear-full"));
    }

    @Test
    public void testBackupMaintenanceHardenedProtection() throws Exception {
        String adminToken = adminToken();

        // Create two administrators-group users and one regular user
        clientUtil.createUser("grp_admin_op");
        clientUtil.createUser("grp_admin_other");
        clientUtil.createUser("bak_regular");

        target().path("/group/administrators").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "grp_admin_op")), JsonObject.class);
        target().path("/group/administrators").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "grp_admin_other")), JsonObject.class);

        String opToken = clientUtil.login("grp_admin_op");
        String otherAdminToken = clientUtil.login("grp_admin_other");
        String regularToken = clientUtil.login("bak_regular");

        // Create a standalone API key owned by built-in admin
        JsonObject apiKeyRes = target().path("/apikey").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("name", "backup_test_key")), JsonObject.class);
        String rawApiKey = apiKeyRes.getString("key");

        Assert.assertTrue("beginBackup should succeed", SystemRestoreState.beginBackup(opToken));
        try {
            SystemRestoreState.clearNonAdminAuthenticationTokens();

            // 1. Other administrators-group member is kicked (503 SystemBackingUp) and blocked from login
            Response otherRead = target().path("/document/list").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, otherAdminToken)
                    .get();
            Assert.assertEquals(503, otherRead.getStatus());
            Assert.assertEquals("SystemBackingUp", otherRead.readEntity(JsonObject.class).getString("type"));

            Response otherLogin = target().path("/user/login").request()
                    .post(Entity.form(new Form()
                            .param("username", "grp_admin_other")
                            .param("password", "12345678")));
            Assert.assertEquals(503, otherLogin.getStatus());
            Assert.assertEquals("SystemBackingUp", otherLogin.readEntity(JsonObject.class).getString("type"));

            // 2. Regular user is kicked (503 SystemBackingUp)
            Response regRead = target().path("/document/list").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, regularToken)
                    .get();
            Assert.assertEquals(503, regRead.getStatus());
            Assert.assertEquals("SystemBackingUp", regRead.readEntity(JsonObject.class).getString("type"));

            // 3. Even admin's standalone API key is blocked (503 SystemBackingUp)
            Response apiKeyRead = target().path("/document/list").request()
                    .header("Authorization", "Bearer " + rawApiKey)
                    .get();
            Assert.assertEquals(503, apiKeyRead.getStatus());
            Assert.assertEquals("SystemBackingUp", apiKeyRead.readEntity(JsonObject.class).getString("type"));

            // 4. Backup initiator (grp_admin_op) retains GET access with X-VBear-Backing-Up header, but writes are blocked (503 SystemBackupReadOnly)
            Response opRead = target().path("/document/list").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, opToken)
                    .get();
            Assert.assertEquals(200, opRead.getStatus());
            Assert.assertEquals("true", opRead.getHeaderString("X-VBear-Backing-Up"));

            Response opWrite = target().path("/tag").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, opToken)
                    .put(Entity.form(new Form().param("name", "BlockedDuringBackup").param("color", "#2563eb")));
            Assert.assertEquals(503, opWrite.getStatus());
            Assert.assertEquals("true", opWrite.getHeaderString("X-VBear-Backing-Up"));
            Assert.assertEquals("SystemBackupReadOnly", opWrite.readEntity(JsonObject.class).getString("type"));

            // 5. Built-in admin retains GET access (with header), writes blocked (503 SystemBackupReadOnly), and login/logout whitelisted
            Response adminRead = target().path("/document/list").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .get();
            Assert.assertEquals(200, adminRead.getStatus());
            Assert.assertEquals("true", adminRead.getHeaderString("X-VBear-Backing-Up"));

            Response adminWrite = target().path("/tag").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .put(Entity.form(new Form().param("name", "BlockedAdminWrite").param("color", "#2563eb")));
            Assert.assertEquals(503, adminWrite.getStatus());
            Assert.assertEquals("true", adminWrite.getHeaderString("X-VBear-Backing-Up"));
            Assert.assertEquals("SystemBackupReadOnly", adminWrite.readEntity(JsonObject.class).getString("type"));

            Response adminLogin = target().path("/user/login").request()
                    .post(Entity.form(new Form().param("username", "admin").param("password", "superSecure")));
            Assert.assertEquals(200, adminLogin.getStatus());
            String freshAdminToken = adminLogin.getCookies().get(TokenBasedSecurityFilter.COOKIE_NAME).getValue();

            Response adminLogout = target().path("/user/logout").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, freshAdminToken)
                    .post(null);
            Assert.assertEquals(200, adminLogout.getStatus());
        } finally {
            SystemRestoreState.endBackup();
        }

        // 6. After backup finishes, writes and group-admin logins immediately resume
        Response unlockedWrite = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "AllowedAfterBackup").param("color", "#2563eb")));
        Assert.assertEquals(200, unlockedWrite.getStatus());

        Response otherLoginAfter = target().path("/user/login").request()
                .post(Entity.form(new Form()
                        .param("username", "grp_admin_other")
                        .param("password", "12345678")));
        Assert.assertEquals(200, otherLoginAfter.getStatus());
    }

    @Test
    public void testResticMigrationAndUpgradeGuardrails() throws Exception {
        String adminToken = adminToken();
        clientUtil.createUser("mig_nonadmin");
        String userToken = clientUtil.login("mig_nonadmin");

        // 1. /backup/restic/status exposes binary source, semver & upgrade readiness metadata
        JsonObject status = target().path("/backup/restic/status").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertTrue(status.containsKey("restic_source"));
        Assert.assertTrue(status.containsKey("restic_semver"));
        Assert.assertTrue(status.containsKey("restic_binary_warning"));
        Assert.assertTrue(status.containsKey("upgrade_supported"));
        Assert.assertTrue(status.containsKey("data_bin_writable"));
        Assert.assertTrue(status.containsKey("data_bin_path"));
        Assert.assertTrue(status.containsKey("upgrading"));

        // 2. Non-admin forbidden on upgrade check & upgrade execute
        Response forbiddenCheck = target().path("/backup/restic/upgrade/check").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get();
        Assert.assertEquals(403, forbiddenCheck.getStatus());

        Response forbiddenUpgrade = target().path("/backup/restic/upgrade").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .post(null);
        Assert.assertEquals(403, forbiddenUpgrade.getStatus());

        // 3. Direct admin calling POST /backup/restic/upgrade while maintenance.mode=false is rejected (403)
        Response blockedUpgrade = target().path("/backup/restic/upgrade").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(null);
        Assert.assertEquals(403, blockedUpgrade.getStatus());
        Assert.assertEquals("MaintenanceModeRequired", blockedUpgrade.readEntity(JsonObject.class).getString("type"));

        // 4. Non-admin forbidden on migration endpoints
        Response forbiddenDetect = target().path("/backup/restic/migration/detect").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get();
        Assert.assertEquals(403, forbiddenDetect.getStatus());

        Response forbiddenMigRestore = target().path("/backup/restic/migration/restore").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .post(Entity.form(new Form()
                        .param("password", "secret1234")
                        .param("snapshot_id", "abcdef12")));
        Assert.assertEquals(403, forbiddenMigRestore.getStatus());

        // 5. Before initial setup is locked, GET /app includes restic_migration and migration/detect returns 200
        JsonObject appInfo = target().path("/app").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        if (!appInfo.getBoolean("file_encrypt_locked")) {
            Assert.assertTrue("GET /app must include restic_migration for uninitialized direct admin",
                    appInfo.containsKey("restic_migration"));
            JsonObject migSummary = appInfo.getJsonObject("restic_migration");
            Assert.assertTrue(migSummary.containsKey("restic_installed"));
            Assert.assertTrue(migSummary.containsKey("default_repository"));
            Assert.assertTrue(migSummary.containsKey("repo_detected"));

            Response detectResp = target().path("/backup/restic/migration/detect").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .get();
            Assert.assertEquals(200, detectResp.getStatus());
            JsonObject detectJson = detectResp.readEntity(JsonObject.class);
            Assert.assertFalse(detectJson.getString("default_repository").isEmpty());

            // Missing repository path returns 400 (ResticRepoNotFound or ResticNotReady when restic is absent)
            Path nonExistentRepo = DirectoryUtil.getBaseDataDirectory().resolve("definitely-no-restic-repo-here");
            Response inspectMissing = target().path("/backup/restic/migration/inspect").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form()
                            .param("repository", nonExistentRepo.toAbsolutePath().toString())
                            .param("password", "somepassword")));
            Assert.assertEquals(400, inspectMissing.getStatus());
            String errType = inspectMissing.readEntity(JsonObject.class).getString("type");
            Assert.assertTrue("Expected ResticRepoNotFound or ResticNotReady, got " + errType,
                    "ResticRepoNotFound".equals(errType) || "ResticNotReady".equals(errType));

            // 6. Lock initial setup -> migration endpoints MUST immediately lock down with 403 InitialSetupAlreadyCompleted
            Response lockResp = target().path("/app/file_encrypt").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form().param("enabled", "false")));
            Assert.assertEquals(200, lockResp.getStatus());
        }

        Response lockedDetect = target().path("/backup/restic/migration/detect").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get();
        Assert.assertEquals(403, lockedDetect.getStatus());
        Assert.assertEquals("InitialSetupAlreadyCompleted", lockedDetect.readEntity(JsonObject.class).getString("type"));

        Response lockedInspect = target().path("/backup/restic/migration/inspect").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("password", "secret1234")));
        Assert.assertEquals(403, lockedInspect.getStatus());
        Assert.assertEquals("InitialSetupAlreadyCompleted", lockedInspect.readEntity(JsonObject.class).getString("type"));

        Response lockedMigRestore = target().path("/backup/restic/migration/restore").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("password", "secret1234")
                        .param("snapshot_id", "abcdef12")));
        Assert.assertEquals(403, lockedMigRestore.getStatus());
        Assert.assertEquals("InitialSetupAlreadyCompleted", lockedMigRestore.readEntity(JsonObject.class).getString("type"));
    }

    @Test
    public void testResticSnapshotDeleteAndPruneGuardrailsAndFlow() throws Exception {
        String adminToken = adminToken();
        clientUtil.createUser("prune_nonadmin");
        String userToken = clientUtil.login("prune_nonadmin");

        // Create an API key for admin to confirm API key auth is rejected on maintenance delete/prune endpoints
        JsonObject apiKeyRes = target().path("/apikey").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("name", "restic_del_key")), JsonObject.class);
        String rawApiKey = apiKeyRes.getString("key");

        // 1. Non-admin forbidden (403)
        Response nonAdminDel = target().path("/backup/restic/snapshots/delete").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .post(Entity.form(new Form().param("snapshot_ids", "abcdef12")));
        Assert.assertEquals(403, nonAdminDel.getStatus());

        Response nonAdminPrune = target().path("/backup/restic/prune").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .post(null);
        Assert.assertEquals(403, nonAdminPrune.getStatus());

        // 2. Direct admin blocked while maintenance.mode=false (403 MaintenanceModeRequired)
        Response blockedDel = target().path("/backup/restic/snapshots/delete").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("snapshot_ids", "abcdef12")));
        Assert.assertEquals(403, blockedDel.getStatus());
        Assert.assertEquals("MaintenanceModeRequired", blockedDel.readEntity(JsonObject.class).getString("type"));

        Response blockedPrune = target().path("/backup/restic/prune").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(null);
        Assert.assertEquals(403, blockedPrune.getStatus());
        Assert.assertEquals("MaintenanceModeRequired", blockedPrune.readEntity(JsonObject.class).getString("type"));

        // 3. Enable maintenance.mode=true in server.properties and verify validation & API-key rejection
        Path serverProps = ConfigUtil.getServerPropertiesPath();
        try {
            Files.writeString(serverProps, "maintenance.mode=true\n", StandardCharsets.UTF_8);
            ConfigUtil.resetCache();

            // API key must still be forbidden (403) even in maintenance mode
            Response apiKeyDel = target().path("/backup/restic/snapshots/delete").request()
                    .header("Authorization", "Bearer " + rawApiKey)
                    .post(Entity.form(new Form().param("snapshot_ids", "abcdef12")));
            Assert.assertEquals(403, apiKeyDel.getStatus());

            Response apiKeyPrune = target().path("/backup/restic/prune").request()
                    .header("Authorization", "Bearer " + rawApiKey)
                    .post(null);
            Assert.assertEquals(403, apiKeyPrune.getStatus());

            // Empty snapshot list -> 400 ValidationError
            Response emptyDel = target().path("/backup/restic/snapshots/delete").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form()));
            Assert.assertEquals(400, emptyDel.getStatus());
            Assert.assertEquals("ValidationError", emptyDel.readEntity(JsonObject.class).getString("type"));

            // Command-injection / malformed ID -> 400 ValidationError
            Response badIdDel = target().path("/backup/restic/snapshots/delete").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form().param("snapshot_ids", "--prune")));
            Assert.assertEquals(400, badIdDel.getStatus());
            Assert.assertEquals("ValidationError", badIdDel.readEntity(JsonObject.class).getString("type"));

            // >100 snapshot IDs -> 400 ValidationError
            StringBuilder overLimit = new StringBuilder();
            for (int i = 0; i < 101; i++) {
                if (i > 0) overLimit.append(',');
                overLimit.append(String.format("%08x", i + 1));
            }
            Response overLimitDel = target().path("/backup/restic/snapshots/delete").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form().param("snapshot_ids", overLimit.toString())));
            Assert.assertEquals(400, overLimitDel.getStatus());
            Assert.assertEquals("ValidationError", overLimitDel.readEntity(JsonObject.class).getString("type"));

            // Verify status exposes prune_recommended field
            JsonObject status = target().path("/backup/restic/status")
                    .queryParam("refresh_size", true)
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .get(JsonObject.class);
            Assert.assertTrue(status.containsKey("prune_recommended"));

            // 4. End-to-end live Restic forget (single + batch to 0) & prune test when restic binary is installed
            if (status.getBoolean("restic_installed")) {
                Path tempRepo = Files.createTempDirectory("vbear-restic-forget-prune-test-");
                String repoPwd = "TestResticPass2026!";
                Response cfgResp = target().path("/backup/restic/config").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                        .post(Entity.form(new Form()
                                .param("repository", tempRepo.toAbsolutePath().toString())
                                .param("password", repoPwd)
                                .param("confirm_password", repoPwd)));
                Assert.assertEquals(200, cfgResp.getStatus());

                // Create 3 snapshots sequentially
                for (int i = 1; i <= 3; i++) {
                    Response runResp = target().path("/backup/restic/run").request()
                            .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                            .post(Entity.form(new Form().param("note", "Snap #" + i)));
                    Assert.assertEquals(202, runResp.getStatus());
                    JsonObject afterRun = waitForResticIdle(adminToken);
                    Assert.assertEquals("SUCCESS", afterRun.getString("last_status"));
                }

                JsonObject beforeDel = target().path("/backup/restic/status")
                        .queryParam("page", 1)
                        .queryParam("page_size", 10)
                        .request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                        .get(JsonObject.class);
                Assert.assertEquals(3, beforeDel.getInt("total_snapshots_all"));
                Assert.assertTrue("Local repo_size_bytes must be reported", beforeDel.containsKey("repo_size_bytes"));
                Assert.assertTrue(beforeDel.getJsonNumber("repo_size_bytes").longValue() > 0L);
                Assert.assertFalse(beforeDel.getBoolean("prune_recommended"));

                String snap1 = beforeDel.getJsonArray("snapshots").getJsonObject(0).getString("short_id");
                String snap2 = beforeDel.getJsonArray("snapshots").getJsonObject(1).getString("short_id");
                String snap3 = beforeDel.getJsonArray("snapshots").getJsonObject(2).getString("short_id");

                // Non-existent snapshot ID -> 400 SnapshotNotFound
                Response missingDel = target().path("/backup/restic/snapshots/delete").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                        .post(Entity.form(new Form().param("snapshot_ids", "deadbeef")));
                Assert.assertEquals(400, missingDel.getStatus());
                Assert.assertEquals("SnapshotNotFound", missingDel.readEntity(JsonObject.class).getString("type"));

                // Re-login regular user after backups (backups intentionally clear non-admin sessions)
                userToken = clientUtil.login("prune_nonadmin");

                // Single delete (snap1) -> 202 Accepted; online non-admin user remains unblocked
                Response singleDel = target().path("/backup/restic/snapshots/delete").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                        .post(Entity.form(new Form().param("snapshot_id", snap1)));
                Assert.assertEquals(202, singleDel.getStatus());
                JsonObject singleDelJson = singleDel.readEntity(JsonObject.class);
                Assert.assertEquals(1, singleDelJson.getInt("count"));

                // Non-admin user must remain able to read documents (no kickout during forget)
                Response regUserCheck = target().path("/document/list").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                        .get();
                Assert.assertEquals(200, regUserCheck.getStatus());

                JsonObject afterSingleDel = waitForResticIdle(adminToken);
                Assert.assertEquals("FORGET", afterSingleDel.getString("last_operation"));
                Assert.assertEquals("SUCCESS", afterSingleDel.getString("last_status"));
                Assert.assertEquals("FORGET_DONE", afterSingleDel.getString("last_phase"));
                Assert.assertTrue(afterSingleDel.getBoolean("prune_recommended"));
                Assert.assertEquals(2, afterSingleDel.getInt("total_snapshots_all"));

                // Batch delete remaining 2 snapshots down to 0
                Response batchDel = target().path("/backup/restic/snapshots/delete").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                        .post(Entity.form(new Form().param("snapshot_ids", snap2 + "," + snap3)));
                Assert.assertEquals(202, batchDel.getStatus());
                Assert.assertEquals(2, batchDel.readEntity(JsonObject.class).getInt("count"));

                JsonObject afterBatchDel = waitForResticIdle(adminToken);
                Assert.assertEquals("FORGET", afterBatchDel.getString("last_operation"));
                Assert.assertEquals("SUCCESS", afterBatchDel.getString("last_status"));
                Assert.assertEquals(0, afterBatchDel.getInt("total_snapshots_all"));
                Assert.assertTrue(afterBatchDel.getBoolean("prune_recommended"));

                // Run independent Prune -> 202 Accepted, clears prune_recommended and reports reclaimed bytes
                Response pruneResp = target().path("/backup/restic/prune").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                        .post(null);
                Assert.assertEquals(202, pruneResp.getStatus());

                Response regUserDuringPrune = target().path("/document/list").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                        .get();
                Assert.assertEquals(200, regUserDuringPrune.getStatus());

                JsonObject afterPrune = waitForResticIdle(adminToken);
                Assert.assertEquals("PRUNE", afterPrune.getString("last_operation"));
                Assert.assertEquals("SUCCESS", afterPrune.getString("last_status"));
                Assert.assertEquals("PRUNE_DONE", afterPrune.getString("last_phase"));
                Assert.assertFalse("prune_recommended must reset to false after successful prune",
                        afterPrune.getBoolean("prune_recommended"));
                Assert.assertTrue(afterPrune.containsKey("last_reclaimed_bytes"));
                Assert.assertTrue(afterPrune.getJsonNumber("last_reclaimed_bytes").longValue() >= 0L);
            }
        } finally {
            Files.writeString(serverProps, "maintenance.mode=false\n", StandardCharsets.UTF_8);
            ConfigUtil.resetCache();
        }
    }

    private JsonObject waitForResticIdle(String adminToken) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 60_000L;
        while (System.currentTimeMillis() < deadline) {
            JsonObject st = target().path("/backup/restic/status").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .get(JsonObject.class);
            if (!st.getBoolean("running")) {
                return st;
            }
            Thread.sleep(250L);
        }
        Assert.fail("Timed out waiting for Restic background job to finish");
        return null;
    }
}

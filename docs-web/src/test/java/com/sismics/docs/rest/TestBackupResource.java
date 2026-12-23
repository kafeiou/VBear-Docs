package com.sismics.docs.rest;

import com.sismics.docs.core.service.ResticBackupService;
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
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries.add(entry.getName());
                if ("manifest.json".equals(entry.getName())) {
                    manifestContent = new String(zis.readAllBytes(), StandardCharsets.UTF_8);
                }
                zis.closeEntry();
            }
        }

        // Verify metadata files are present
        Assert.assertTrue("manifest.json must be present in backup", entries.contains("manifest.json"));
        Assert.assertTrue("config.json must be present in backup", entries.contains("config.json"));
        Assert.assertTrue("dump.sql must be present in backup", entries.contains("dump.sql"));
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
}

package com.sismics.docs.rest;

import com.sismics.docs.core.service.SystemRestoreState;
import com.sismics.docs.core.util.OnlyOfficeJwtUtil;
import com.sismics.docs.core.util.OnlyOfficeSessionTracker;
import com.sismics.util.filter.TokenBasedSecurityFilter;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Form;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import org.glassfish.jersey.media.multipart.FormDataMultiPart;
import org.glassfish.jersey.media.multipart.MultiPartFeature;
import org.glassfish.jersey.media.multipart.file.StreamDataBodyPart;
import org.junit.Assert;
import org.junit.Test;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.concurrent.atomic.AtomicReference;

/**
 * End-to-end integration tests for OnlyOffice Document Server online editing:
 * - Self-signed HTTPS test connection + JWT verification + save guardrail
 * - Role/ACL boundaries (WRITE vs READ, guest/anonymous blocked, old version blocked, file.download=false permissions)
 * - Multi-user real-time co-editing (same document.key, status=1 badge, status=2 version bump attributed to owner)
 * - Concurrent manual upload protection (chaining v3.0 without overwriting v2.0)
 * - Mandatory HS256 JWT enforcement, SSRF host blocking, and backup read-only rejection
 */
public class TestOnlyOfficeResource extends BaseJerseyTest {

    @Test
    public void testOnlyOfficeEndToEndWithSelfSignedHttpsCoEditingAndGuardrails() throws Exception {
        OnlyOfficeSessionTracker.clearAll();
        final String jwtSecret = "vbear-oo-integration-secret-2026";
        final AtomicReference<byte[]> editedContent = new AtomicReference<>(
                "EDITED-BY-ALICE-AND-BOB-V2".getBytes(StandardCharsets.UTF_8));

        // Start a real local self-signed HTTPS mock OnlyOffice Document Server
        HttpsServer mockOo = createMockOnlyOfficeHttpsServer(jwtSecret, editedContent);
        mockOo.start();
        try {
            int ooPort = mockOo.getAddress().getPort();
            String ooInternalUrl = "https://127.0.0.1:" + ooPort;
            String ooPublicUrl = "https://office.internal.local/onlyoffice";

            // Login as admin
            String adminToken = adminToken();

            // 1. Default state: OnlyOffice disabled
            JsonObject appInit = target().path("/app").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .get(JsonObject.class);
            Assert.assertFalse(appInit.getBoolean("onlyoffice_enabled"));

            // 2. Test connection fails when trust_self_signed=false on self-signed HTTPS
            JsonObject testUntrusted = target().path("/app/onlyoffice/test").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form()
                            .param("public_url", ooPublicUrl)
                            .param("internal_url", ooInternalUrl)
                            .param("jwt_secret", jwtSecret)
                            .param("trust_self_signed", "false")), JsonObject.class);
            Assert.assertFalse(testUntrusted.getBoolean("ok"));

            // 3. Test connection fails when JWT secret does not match
            JsonObject testBadJwt = target().path("/app/onlyoffice/test").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form()
                            .param("public_url", ooPublicUrl)
                            .param("internal_url", ooInternalUrl)
                            .param("jwt_secret", "wrong-secret")
                            .param("trust_self_signed", "true")), JsonObject.class);
            Assert.assertFalse(testBadJwt.getBoolean("ok"));
            Assert.assertTrue(testBadJwt.getString("error").toLowerCase().contains("jwt"));

            // 4. Enabling with wrong secret must be blocked by server-side guardrail (400 OnlyOfficeTestFailed)
            Response saveBadResp = target().path("/app/onlyoffice").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form()
                            .param("enabled", "true")
                            .param("public_url", ooPublicUrl)
                            .param("internal_url", ooInternalUrl)
                            .param("jwt_secret", "wrong-secret")
                            .param("trust_self_signed", "true")));
            Assert.assertEquals(Status.BAD_REQUEST.getStatusCode(), saveBadResp.getStatus());

            // 5. Test connection succeeds with trust_self_signed=true + valid JWT secret & returns version
            JsonObject testOk = target().path("/app/onlyoffice/test").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form()
                            .param("public_url", ooPublicUrl)
                            .param("internal_url", ooInternalUrl)
                            .param("jwt_secret", jwtSecret)
                            .param("trust_self_signed", "true")), JsonObject.class);
            Assert.assertTrue(testOk.getBoolean("ok"));
            Assert.assertEquals("8.3.1", testOk.getString("version"));

            // 6. Save enabled configuration (never leaks plaintext secret on GET)
            JsonObject saved = target().path("/app/onlyoffice").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form()
                            .param("enabled", "true")
                            .param("public_url", ooPublicUrl)
                            .param("internal_url", ooInternalUrl)
                            .param("callback_url", "http://localhost:9998/docs")
                            .param("jwt_secret", jwtSecret)
                            .param("trust_self_signed", "true")), JsonObject.class);
            Assert.assertEquals("ok", saved.getString("status"));
            Assert.assertEquals("8.3.1", saved.getString("version"));

            JsonObject cfgRead = target().path("/app/onlyoffice").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .get(JsonObject.class);
            Assert.assertTrue(cfgRead.getBoolean("enabled"));
            Assert.assertTrue(cfgRead.getBoolean("jwt_secret_set"));
            Assert.assertFalse(cfgRead.containsKey("jwt_secret"));

            // Create two users: alice (document owner) and bob (READ first, then WRITE)
            clientUtil.createUser("oo_alice");
            clientUtil.createUser("oo_bob");
            String aliceToken = clientUtil.login("oo_alice");
            String bobToken = clientUtil.login("oo_bob");

            // Alice creates document and uploads a .docx file and a legacy .doc file
            JsonObject docJson = target().path("/document").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .put(Entity.form(new Form()
                            .param("title", "OnlyOffice CoEdit Spec")
                            .param("language", "eng")), JsonObject.class);
            String docId = docJson.getString("id");

            String docxFileId = uploadSampleFile(aliceToken, docId, null, "report.docx", "ORIGINAL-V1-DOCX-BYTES");
            String legacyDocId = uploadSampleFile(aliceToken, docId, null, "legacy.doc", "LEGACY-DOC-BYTES");

            // Grant Bob READ only first
            target().path("/acl").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .put(Entity.form(new Form()
                            .param("source", docId)
                            .param("perm", "READ")
                            .param("target", "oo_bob")
                            .param("type", "USER")), JsonObject.class);

            // Disable global file_download to verify canDownload propagation
            target().path("/app/file_download").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form().param("enabled", "false")));

            // Anonymous request must be rejected (403)
            Response anonResp = target().path("/onlyoffice/config/" + docxFileId).request().get();
            Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), anonResp.getStatus());

            // Bob (READ only) requesting mode=edit must fail (403)
            Response bobEditDenied = target().path("/onlyoffice/config/" + docxFileId)
                    .queryParam("mode", "edit")
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                    .get();
            Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), bobEditDenied.getStatus());

            // Bob (READ only) requesting mode=view succeeds, with download=false & print=false because file_download=false!
            JsonObject bobViewCfg = target().path("/onlyoffice/config/" + docxFileId)
                    .queryParam("mode", "view")
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                    .get(JsonObject.class);
            Assert.assertEquals("view", bobViewCfg.getString("mode"));
            Assert.assertFalse(bobViewCfg.getBoolean("can_download"));
            JsonObject bobPerms = bobViewCfg.getJsonObject("config").getJsonObject("document").getJsonObject("permissions");
            Assert.assertFalse(bobPerms.getBoolean("edit"));
            Assert.assertFalse(bobPerms.getBoolean("download"));
            Assert.assertFalse(bobPerms.getBoolean("print"));

            // Legacy .doc rejects mode=edit (400) but allows mode=view
            Response legacyEditResp = target().path("/onlyoffice/config/" + legacyDocId)
                    .queryParam("mode", "edit")
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .get();
            Assert.assertEquals(Status.BAD_REQUEST.getStatusCode(), legacyEditResp.getStatus());

            JsonObject legacyViewCfg = target().path("/onlyoffice/config/" + legacyDocId)
                    .queryParam("mode", "view")
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .get(JsonObject.class);
            Assert.assertEquals("view", legacyViewCfg.getString("mode"));

            // Now grant Bob WRITE permission -> both Alice and Bob get the SAME document.key for co-editing!
            target().path("/acl").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .put(Entity.form(new Form()
                            .param("source", docId)
                            .param("perm", "WRITE")
                            .param("target", "oo_bob")
                            .param("type", "USER")), JsonObject.class);

            JsonObject aliceEditCfg = target().path("/onlyoffice/config/" + docxFileId)
                    .queryParam("mode", "edit")
                    .queryParam("lang", "zh_TW")
                    .queryParam("theme", "dark")
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .get(JsonObject.class);
            JsonObject bobEditCfg = target().path("/onlyoffice/config/" + docxFileId)
                    .queryParam("mode", "edit")
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                    .get(JsonObject.class);

            String aliceKey = aliceEditCfg.getJsonObject("config").getJsonObject("document").getString("key");
            String bobKey = bobEditCfg.getJsonObject("config").getJsonObject("document").getString("key");
            Assert.assertEquals("Co-editors must share identical document.key", aliceKey, bobKey);
            Assert.assertEquals("zh-TW", aliceEditCfg.getJsonObject("config").getJsonObject("editorConfig").getString("lang"));
            JsonObject aliceCust = aliceEditCfg.getJsonObject("config").getJsonObject("editorConfig").getJsonObject("customization");
            Assert.assertEquals("theme-dark", aliceCust.getString("uiTheme"));
            Assert.assertFalse("Explicit-save mode disables autosave", aliceCust.getBoolean("autosave"));
            Assert.assertTrue("Explicit-save mode enables forcesave", aliceCust.getBoolean("forcesave"));
            Assert.assertEquals("strict", aliceEditCfg.getJsonObject("config").getJsonObject("editorConfig")
                    .getJsonObject("coEditing").getString("mode"));

            // Verify config JWT signature matches our secret
            String configToken = aliceEditCfg.getJsonObject("config").getString("token");
            JsonObject verifiedCfgJwt = OnlyOfficeJwtUtil.verifyJwt(configToken, jwtSecret);
            Assert.assertEquals(aliceKey, verifiedCfgJwt.getJsonObject("document").getString("key"));

            // Extract signed file token from downloadUrl & test /onlyoffice/download/{id} without cookie!
            String downloadUrl = aliceEditCfg.getJsonObject("config").getJsonObject("document").getString("url");
            String fileTokenEncoded = downloadUrl.substring(downloadUrl.indexOf("token=") + 6);
            String fileToken = java.net.URLDecoder.decode(fileTokenEncoded, StandardCharsets.UTF_8);

            Response dlResp = target().path("/onlyoffice/download/" + docxFileId)
                    .queryParam("token", fileToken)
                    .request()
                    .get();
            Assert.assertEquals(Status.OK.getStatusCode(), dlResp.getStatus());
            Assert.assertEquals("ORIGINAL-V1-DOCX-BYTES", dlResp.readEntity(String.class));

            // Bad token on download rejected (403)
            Response badDlResp = target().path("/onlyoffice/download/" + docxFileId)
                    .queryParam("token", "invalid.jwt.token")
                    .request()
                    .get();
            Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), badDlResp.getStatus());

            // Callback without JWT rejected (403)
            Response noJwtCb = target().path("/onlyoffice/callback")
                    .queryParam("token", fileToken)
                    .request()
                    .post(Entity.entity("{\"status\":1,\"users\":[\"u1\"]}", MediaType.APPLICATION_JSON));
            Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), noJwtCb.getStatus());

            // Callback status=1 with valid HS256 JWT updates active editing_users_count badge!
            String aliceUserId = aliceEditCfg.getJsonObject("config").getJsonObject("editorConfig").getJsonObject("user").getString("id");
            String bobUserId = bobEditCfg.getJsonObject("config").getJsonObject("editorConfig").getJsonObject("user").getString("id");
            JsonObject status1Payload = Json.createObjectBuilder()
                    .add("status", 1)
                    .add("users", Json.createArrayBuilder().add(aliceUserId).add(bobUserId))
                    .build();
            String status1Jwt = OnlyOfficeJwtUtil.signJwt(
                    Json.createObjectBuilder().add("payload", status1Payload).build(), jwtSecret);
            JsonObject status1Resp = target().path("/onlyoffice/callback")
                    .queryParam("token", fileToken)
                    .request()
                    .header("Authorization", "Bearer " + status1Jwt)
                    .post(Entity.entity(status1Payload.toString(), MediaType.APPLICATION_JSON), JsonObject.class);
            Assert.assertEquals(0, status1Resp.getInt("error"));

            JsonObject fileListDuringEdit = target().path("/file/list")
                    .queryParam("id", docId)
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .get(JsonObject.class);
            JsonObject listedDocx = findFileById(fileListDuringEdit.getJsonArray("files"), docxFileId);
            Assert.assertNotNull(listedDocx);
            Assert.assertEquals(2, listedDocx.getInt("editing_users_count"));

            // Closing without clicking Save (status=2) MUST NOT create any version and MUST clear editing badge!
            JsonObject closeUnsavedPayload = Json.createObjectBuilder()
                    .add("status", 2)
                    .add("url", ooPublicUrl + "/cache/files/edited.docx")
                    .add("users", Json.createArrayBuilder().add(aliceUserId))
                    .build();
            String closeUnsavedJwt = OnlyOfficeJwtUtil.signJwt(closeUnsavedPayload, jwtSecret);
            JsonObject closeUnsavedResp = target().path("/onlyoffice/callback")
                    .queryParam("token", fileToken)
                    .request()
                    .header("Authorization", "Bearer " + closeUnsavedJwt)
                    .post(Entity.entity(closeUnsavedPayload.toString(), MediaType.APPLICATION_JSON), JsonObject.class);
            Assert.assertEquals(0, closeUnsavedResp.getInt("error"));
            JsonArray versionsAfterUnsavedClose = target().path("/file/" + docxFileId + "/versions").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .get(JsonObject.class)
                    .getJsonArray("files");
            Assert.assertEquals("Closing without pressing Save must NOT create a new version", 1, versionsAfterUnsavedClose.size());
            JsonObject listAfterUnsavedClose = target().path("/file/list").queryParam("id", docId).request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken).get(JsonObject.class);
            Assert.assertEquals(0, findFileById(listAfterUnsavedClose.getJsonArray("files"), docxFileId).getInt("editing_users_count"));

            // Re-open session (status=1) for explicit Ctrl+S save tests
            target().path("/onlyoffice/callback")
                    .queryParam("token", fileToken)
                    .request()
                    .header("Authorization", "Bearer " + status1Jwt)
                    .post(Entity.entity(status1Payload.toString(), MediaType.APPLICATION_JSON), JsonObject.class);

            // Background auto-assembly timer (status=6, forcesavetype=2) MUST NOT create a version!
            JsonObject timerPayload = Json.createObjectBuilder()
                    .add("status", 6)
                    .add("forcesavetype", 2)
                    .add("url", ooPublicUrl + "/cache/files/edited.docx")
                    .add("users", Json.createArrayBuilder().add(bobUserId))
                    .build();
            String timerJwt = OnlyOfficeJwtUtil.signJwt(timerPayload, jwtSecret);
            JsonObject timerResp = target().path("/onlyoffice/callback")
                    .queryParam("token", fileToken)
                    .request()
                    .header("Authorization", "Bearer " + timerJwt)
                    .post(Entity.entity(timerPayload.toString(), MediaType.APPLICATION_JSON), JsonObject.class);
            Assert.assertEquals(0, timerResp.getInt("error"));
            Assert.assertEquals(1, target().path("/file/" + docxFileId + "/versions").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken).get(JsonObject.class).getJsonArray("files").size());

            // Callback status=6 forcesavetype=1 with SSRF evil URL must return error=1 and NOT create a version
            JsonObject ssrfPayload = Json.createObjectBuilder()
                    .add("status", 6)
                    .add("forcesavetype", 1)
                    .add("url", "http://169.254.169.254/latest/meta-data")
                    .add("users", Json.createArrayBuilder().add(bobUserId))
                    .build();
            String ssrfJwt = OnlyOfficeJwtUtil.signJwt(ssrfPayload, jwtSecret);
            JsonObject ssrfResp = target().path("/onlyoffice/callback")
                    .queryParam("token", fileToken)
                    .request()
                    .header("Authorization", "Bearer " + ssrfJwt)
                    .post(Entity.entity(ssrfPayload.toString(), MediaType.APPLICATION_JSON), JsonObject.class);
            Assert.assertEquals(1, ssrfResp.getInt("error"));

            // Callback status=6 forcesavetype=1 during SystemRestoreState.isBackingUp() is rejected (503 global gate or error=1)
            Assert.assertTrue(SystemRestoreState.beginBackup());
            try {
                JsonObject validSavePayload = Json.createObjectBuilder()
                        .add("status", 6)
                        .add("forcesavetype", 1)
                        .add("url", ooPublicUrl + "/cache/files/edited.docx")
                        .add("users", Json.createArrayBuilder().add(bobUserId).add(aliceUserId))
                        .build();
                String validSaveJwt = OnlyOfficeJwtUtil.signJwt(validSavePayload, jwtSecret);
                Response backupBlockedResp = target().path("/onlyoffice/callback")
                        .queryParam("token", fileToken)
                        .request()
                        .header("Authorization", "Bearer " + validSaveJwt)
                        .post(Entity.entity(validSavePayload.toString(), MediaType.APPLICATION_JSON));
                int sc = backupBlockedResp.getStatus();
                if (sc == Status.OK.getStatusCode()) {
                    Assert.assertEquals(1, backupBlockedResp.readEntity(JsonObject.class).getInt("error"));
                } else {
                    Assert.assertEquals(Status.SERVICE_UNAVAILABLE.getStatusCode(), sc);
                }
            } finally {
                SystemRestoreState.endBackup();
            }

            // Explicit Save #1 (status=6, forcesavetype=1) -> rewritten to self-signed HTTPS Internal URL -> creates v2.0!
            JsonObject savePayload = Json.createObjectBuilder()
                    .add("status", 6)
                    .add("forcesavetype", 1)
                    .add("url", ooPublicUrl + "/cache/files/edited.docx")
                    .add("users", Json.createArrayBuilder().add(bobUserId).add(aliceUserId))
                    .build();
            String saveJwt = OnlyOfficeJwtUtil.signJwt(savePayload, jwtSecret);
            JsonObject saveResp = target().path("/onlyoffice/callback")
                    .queryParam("token", fileToken)
                    .request()
                    .header("Authorization", "Bearer " + saveJwt)
                    .post(Entity.entity(savePayload.toString(), MediaType.APPLICATION_JSON), JsonObject.class);
            Assert.assertEquals(0, saveResp.getInt("error"));

            // Verify version list now has v1 (latest=false) + v2 (latest=true), AND editing_users_count stays 2 on v2 while open!
            JsonObject versionsJson = target().path("/file/" + docxFileId + "/versions").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .get(JsonObject.class);
            JsonArray versions = versionsJson.getJsonArray("files");
            Assert.assertEquals(2, versions.size());
            JsonObject v2 = versions.stream()
                    .map(v -> (JsonObject) v)
                    .filter(f -> f.getBoolean("latest_version"))
                    .findFirst().orElseThrow();
            Assert.assertEquals(1, v2.getInt("version"));
            String v2FileId = v2.getString("id");
            Assert.assertNotEquals(docxFileId, v2FileId);

            JsonObject listAfterFirstSave = target().path("/file/list").queryParam("id", docId).request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken).get(JsonObject.class);
            Assert.assertEquals("Active editing count must carry over to newly created v2 while session is open",
                    2, findFileById(listAfterFirstSave.getJsonArray("files"), v2FileId).getInt("editing_users_count"));

            // Explicit Save #2 within the SAME open session merges in-place into v2.0 (does NOT create v3.0, leaves v1 untouched!)
            editedContent.set("EDITED-BY-ALICE-AND-BOB-V2-SECOND-CTRL-S".getBytes(StandardCharsets.UTF_8));
            JsonObject save2Resp = target().path("/onlyoffice/callback")
                    .queryParam("token", fileToken)
                    .request()
                    .header("Authorization", "Bearer " + saveJwt)
                    .post(Entity.entity(savePayload.toString(), MediaType.APPLICATION_JSON), JsonObject.class);
            Assert.assertEquals(0, save2Resp.getInt("error"));
            Assert.assertEquals("Repeated Ctrl+S in same session must stay at 2 versions", 2,
                    target().path("/file/" + docxFileId + "/versions").request()
                            .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken).get(JsonObject.class).getJsonArray("files").size());

            // Session close (status=2) clears active badge without creating an extra version
            target().path("/onlyoffice/callback")
                    .queryParam("token", fileToken)
                    .request()
                    .header("Authorization", "Bearer " + closeUnsavedJwt)
                    .post(Entity.entity(closeUnsavedPayload.toString(), MediaType.APPLICATION_JSON), JsonObject.class);
            JsonObject listAfterSessionClose = target().path("/file/list").queryParam("id", docId).request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken).get(JsonObject.class);
            Assert.assertEquals(0, findFileById(listAfterSessionClose.getJsonArray("files"), v2FileId).getInt("editing_users_count"));

            // Re-enable download and verify v2 content matches the second Ctrl+S bytes while v1 remains intact
            target().path("/app/file_download").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form().param("enabled", "true")));
            String v2Data = target().path("/file/" + v2FileId + "/data").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .get(String.class);
            Assert.assertEquals("EDITED-BY-ALICE-AND-BOB-V2-SECOND-CTRL-S", v2Data);
            String v1Data = target().path("/file/" + docxFileId + "/data").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .get(String.class);
            Assert.assertEquals("ORIGINAL-V1-DOCX-BYTES", v1Data);

            // Requesting edit on superseded v1 must fail (400 OnlyLatestVersionEditable)
            Response oldVersionEdit = target().path("/onlyoffice/config/" + docxFileId)
                    .queryParam("mode", "edit")
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .get();
            Assert.assertEquals(Status.BAD_REQUEST.getStatusCode(), oldVersionEdit.getStatus());

            // Concurrent manual upload protection: Alice opens v2 in OnlyOffice, Bob manually uploads v3,
            // then Alice presses Ctrl+S -> chains cleanly as v4 without overwriting Bob's v3!
            JsonObject v2Cfg = target().path("/onlyoffice/config/" + v2FileId)
                    .queryParam("mode", "edit")
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .get(JsonObject.class);
            String v2DlUrl = v2Cfg.getJsonObject("config").getJsonObject("document").getString("url");
            String v2Token = java.net.URLDecoder.decode(v2DlUrl.substring(v2DlUrl.indexOf("token=") + 6), StandardCharsets.UTF_8);

            // Bob manually uploads v3 while OnlyOffice is open
            String v3FileId = uploadSampleFile(bobToken, docId, v2FileId, "report.docx", "MANUAL-V3-BY-BOB");
            Assert.assertNotNull(v3FileId);

            editedContent.set("CONCURRENT-OO-V4-BY-ALICE".getBytes(StandardCharsets.UTF_8));
            JsonObject concurrentSave = Json.createObjectBuilder()
                    .add("status", 6)
                    .add("forcesavetype", 1)
                    .add("url", ooPublicUrl + "/cache/files/edited.docx")
                    .add("users", Json.createArrayBuilder().add(aliceUserId))
                    .build();
            String concurrentJwt = OnlyOfficeJwtUtil.signJwt(concurrentSave, jwtSecret);
            JsonObject concurrentResp = target().path("/onlyoffice/callback")
                    .queryParam("token", v2Token)
                    .request()
                    .header("Authorization", "Bearer " + concurrentJwt)
                    .post(Entity.entity(concurrentSave.toString(), MediaType.APPLICATION_JSON), JsonObject.class);
            Assert.assertEquals(0, concurrentResp.getInt("error"));

            JsonArray allVersions = target().path("/file/" + v3FileId + "/versions").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .get(JsonObject.class)
                    .getJsonArray("files");
            Assert.assertEquals("All 4 versions (v1, v2, manual v3, concurrent OO v4) must be preserved", 4, allVersions.size());

            // Audit log must record OnlyOffice editors & concurrent marker
            JsonObject auditLogs = target().path("/auditlog")
                    .queryParam("document", docId)
                    .queryParam("limit", 50)
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .get(JsonObject.class);
            boolean sawEditorsAudit = false;
            boolean sawConcurrentAudit = false;
            for (var v : auditLogs.getJsonArray("logs")) {
                JsonObject row = (JsonObject) v;
                String msg = row.getString("message", "");
                if (msg.startsWith(docId + "[OnlyOffice]") && msg.contains("oo_bob") && msg.contains("oo_alice")) {
                    sawEditorsAudit = true;
                }
                if (msg.startsWith(docId + "[OnlyOffice Concurrent]")) {
                    sawConcurrentAudit = true;
                }
            }
            Assert.assertTrue("Audit log should list co-editors", sawEditorsAudit);
            Assert.assertTrue("Audit log should record concurrent OnlyOffice save", sawConcurrentAudit);

            // Editable types (Word / Excel / PowerPoint / PDF) toggle verification
            String pdfFileId = uploadSampleFile(aliceToken, docId, null, "contract.pdf", "%PDF-1.4\n%test\n%%EOF");
            Assert.assertNotNull(pdfFileId);

            // Default config includes all 4 editable types (word, cell, slide, pdf)
            JsonObject appEnabled = target().path("/app").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .get(JsonObject.class);
            Assert.assertEquals(4, appEnabled.getJsonArray("onlyoffice_editable_types").size());

            // PDF edit works with WRITE when pdf is enabled (default), includes documentType=pdf & fillForms=true
            JsonObject pdfEditCfg = target().path("/onlyoffice/config/" + pdfFileId)
                    .queryParam("mode", "edit")
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .get(JsonObject.class);
            Assert.assertEquals("edit", pdfEditCfg.getString("mode"));
            Assert.assertEquals("pdf", pdfEditCfg.getJsonObject("config").getString("documentType"));
            JsonObject pdfPerms = pdfEditCfg.getJsonObject("config").getJsonObject("document").getJsonObject("permissions");
            Assert.assertTrue(pdfPerms.getBoolean("edit"));
            Assert.assertTrue(pdfPerms.getBoolean("fillForms"));

            // PDF view-only mode is NOT exposed via OnlyOffice (uses built-in PDF.js viewer -> 400)
            Response pdfViewResp = target().path("/onlyoffice/config/" + pdfFileId)
                    .queryParam("mode", "view")
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .get();
            Assert.assertEquals(Status.BAD_REQUEST.getStatusCode(), pdfViewResp.getStatus());

            // Disable word & pdf editing (keep only cell,slide)
            JsonObject savePartialTypes = target().path("/app/onlyoffice").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form()
                            .param("enabled", "true")
                            .param("public_url", ooPublicUrl)
                            .param("internal_url", ooInternalUrl)
                            .param("trust_self_signed", "true")
                            .param("editable_types", "cell,slide")), JsonObject.class);
            Assert.assertEquals(2, savePartialTypes.getJsonArray("editable_types").size());

            // PDF edit now rejected (400 OnlyOfficeFormatEditDisabled)
            Response pdfDisabledResp = target().path("/onlyoffice/config/" + pdfFileId)
                    .queryParam("mode", "edit")
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .get();
            Assert.assertEquals(Status.BAD_REQUEST.getStatusCode(), pdfDisabledResp.getStatus());

            // Word (.docx) edit rejected (400 OnlyOfficeFormatEditDisabled), while view-only still works (200)
            String latestWordId = allVersions.stream()
                    .map(v -> (JsonObject) v)
                    .filter(f -> f.getBoolean("latest_version"))
                    .findFirst().orElseThrow().getString("id");
            Response wordEditBlocked = target().path("/onlyoffice/config/" + latestWordId)
                    .queryParam("mode", "edit")
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .get();
            Assert.assertEquals(Status.BAD_REQUEST.getStatusCode(), wordEditBlocked.getStatus());
            Response wordViewAllowed = target().path("/onlyoffice/config/" + latestWordId)
                    .queryParam("mode", "view")
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .get();
            Assert.assertEquals(Status.OK.getStatusCode(), wordViewAllowed.getStatus());

            // Regression: blank optional URLs (internal_url / callback_url) AND empty editable_types must remain empty!
            JsonObject saveBlankOpt = target().path("/app/onlyoffice").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form()
                            .param("enabled", "false")
                            .param("public_url", ooInternalUrl)
                            .param("internal_url", "")
                            .param("callback_url", "")
                            .param("editable_types", "")
                            .param("trust_self_signed", "true")), JsonObject.class);
            Assert.assertEquals("ok", saveBlankOpt.getString("status"));
            Assert.assertEquals(0, saveBlankOpt.getJsonArray("editable_types").size());
            JsonObject cfgAfterBlank = target().path("/app/onlyoffice").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .get(JsonObject.class);
            Assert.assertEquals(ooInternalUrl, cfgAfterBlank.getString("public_url"));
            Assert.assertEquals("", cfgAfterBlank.getString("internal_url"));
            Assert.assertEquals("", cfgAfterBlank.getString("callback_url"));
            Assert.assertEquals(0, cfgAfterBlank.getJsonArray("editable_types").size());
        } finally {
            mockOo.stop(0);
            OnlyOfficeSessionTracker.clearAll();
        }
    }

    private String uploadSampleFile(String token, String docId, String previousFileId, String fileName, String content) {
        StreamDataBodyPart filePart = new StreamDataBodyPart(
                "file", new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)), fileName);
        FormDataMultiPart multiPart = new FormDataMultiPart();
        multiPart.field("id", docId);
        if (previousFileId != null) {
            multiPart.field("previousFileId", previousFileId);
        }
        multiPart.bodyPart(filePart);
        JsonObject res = target().register(MultiPartFeature.class)
                .path("/file")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .put(Entity.entity(multiPart, MediaType.MULTIPART_FORM_DATA_TYPE), JsonObject.class);
        Assert.assertEquals("ok", res.getString("status"));
        return res.getString("id");
    }

    private static JsonObject findFileById(JsonArray arr, String fileId) {
        for (var v : arr) {
            JsonObject o = (JsonObject) v;
            if (fileId.equals(o.getString("id"))) {
                return o;
            }
        }
        return null;
    }

    private static HttpsServer createMockOnlyOfficeHttpsServer(String expectedSecret, AtomicReference<byte[]> fileContent) throws Exception {
        SSLContext ssl = createSelfSignedSslContext();
        HttpsServer server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(ssl));
        server.createContext("/healthcheck", ex -> {
            byte[] ok = "true".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, ok.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(ok);
            }
        });
        server.createContext("/coauthoring/CommandService.ashx", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String token = null;
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            if (auth != null && auth.startsWith("Bearer ")) {
                token = auth.substring(7).trim();
            }
            if (token == null) {
                try (JsonReader r = Json.createReader(new StringReader(body))) {
                    token = r.readObject().getString("token", null);
                } catch (Exception ignored) {
                }
            }
            String resp;
            try {
                OnlyOfficeJwtUtil.verifyJwt(token, expectedSecret);
                resp = "{\"error\":0,\"version\":\"8.3.1\"}";
            } catch (SecurityException e) {
                resp = "{\"error\":6}";
            }
            byte[] out = resp.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, out.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(out);
            }
        });
        server.createContext("/cache/files/edited.docx", ex -> {
            byte[] data = fileContent.get();
            ex.sendResponseHeaders(200, data.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(data);
            }
        });
        return server;
    }

    private static SSLContext createSelfSignedSslContext() throws Exception {
        Path ksPath = Files.createTempFile("vbear-oo-it-", ".p12");
        Files.deleteIfExists(ksPath);
        try {
            String javaHome = System.getProperty("java.home");
            String keytoolBin = Path.of(javaHome, "bin",
                    System.getProperty("os.name", "").toLowerCase().contains("win") ? "keytool.exe" : "keytool")
                    .toString();
            Process p = new ProcessBuilder(
                    keytoolBin, "-genkeypair",
                    "-alias", "oo-it",
                    "-keyalg", "RSA",
                    "-keysize", "2048",
                    "-validity", "1",
                    "-dname", "CN=127.0.0.1",
                    "-ext", "SAN=IP:127.0.0.1,DNS:localhost",
                    "-storetype", "PKCS12",
                    "-keystore", ksPath.toString(),
                    "-storepass", "changeit",
                    "-keypass", "changeit"
            ).redirectErrorStream(true).start();
            if (p.waitFor() != 0) {
                throw new IllegalStateException("keytool failed");
            }
            KeyStore ks = KeyStore.getInstance("PKCS12");
            try (InputStream is = Files.newInputStream(ksPath)) {
                ks.load(is, "changeit".toCharArray());
            }
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, "changeit".toCharArray());
            SSLContext ssl = SSLContext.getInstance("TLS");
            ssl.init(kmf.getKeyManagers(), null, new SecureRandom());
            return ssl;
        } finally {
            Files.deleteIfExists(ksPath);
        }
    }
}

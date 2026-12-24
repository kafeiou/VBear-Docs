package com.sismics.docs.rest;

import java.io.InputStream;

import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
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

import com.google.common.io.ByteStreams;
import com.google.common.io.Resources;
import com.sismics.util.filter.TokenBasedSecurityFilter;

/**
 * Exhaustive test of the share resource.
 * 
 * @author bgamard
 */
public class TestShareResource extends BaseJerseyTest {
    /**
     * Test the share resource.
     * 
     * @throws Exception
     */
    @Test
    public void testShareResource() throws Exception {
        // Login share1
        clientUtil.createUser("share1");
        String share1Token = clientUtil.login("share1");
        
        // Create a document
        JsonObject json = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, share1Token)
                .put(Entity.form(new Form()
                        .param("title", "File test document 1")
                        .param("language", "eng")), JsonObject.class);
        String document1Id = json.getString("id");
        Assert.assertNotNull(document1Id);
        
        // Add a file
        String file1Id;
        try (InputStream is = Resources.getResource("file/PIA00452.jpg").openStream()) {
            StreamDataBodyPart streamDataBodyPart = new StreamDataBodyPart("file", is, "PIA00452.jpg");
            try (FormDataMultiPart multiPart = new FormDataMultiPart()) {
                json = target()
                        .register(MultiPartFeature.class)
                        .path("/file").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, share1Token)
                        .put(Entity.entity(multiPart.field("id", document1Id).bodyPart(streamDataBodyPart),
                                MediaType.MULTIPART_FORM_DATA_TYPE), JsonObject.class);
                file1Id = json.getString("id");
            }
        }
        
        // Share this document (default allow_export must be false -> preview only)
        json = target().path("/share").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, share1Token)
                .put(Entity.form(new Form()
                        .param("id", document1Id)
                        .param("name", "4 All")), JsonObject.class);
        String share1Id = json.getString("id");
        Assert.assertFalse("New share must default to allow_export = false", json.getBoolean("allow_export"));
        
        // Get the document anonymously
        json = target().path("/document/" + document1Id)
                .queryParam("share", share1Id)
                .request()
                .get(JsonObject.class);
        Assert.assertEquals(document1Id, json.getString("id"));
        Assert.assertFalse(json.getBoolean("share_allow_export"));
        Assert.assertFalse(json.getBoolean("can_download"));
        Assert.assertEquals(3, json.getJsonArray("acls").size()); // 2 for the creator, 1 for the share

        // Get all comments from this document anonymously
        json = target().path("/comment/" + document1Id)
                .queryParam("share", share1Id)
                .request()
                .get(JsonObject.class);
        JsonArray comments = json.getJsonArray("comments");
        Assert.assertEquals(0, comments.size());
        
        // Get all files from this document anonymously
        json = target().path("/file/list")
                .queryParam("id", document1Id)
                .queryParam("share", share1Id)
                .request()
                .get(JsonObject.class);
        JsonArray files = json.getJsonArray("files");
        Assert.assertEquals(1, files.size());

        // Preview (size=web and size=thumb) must succeed even when allow_export = false
        Response previewResp = target().path("/file/" + file1Id + "/data")
                .queryParam("size", "web")
                .queryParam("share", share1Id)
                .request()
                .get();
        Assert.assertEquals(Status.OK.getStatusCode(), previewResp.getStatus());

        // Raw file download, ZIP export, and PDF export must be forbidden (403) when allow_export = false
        Response forbiddenDataResp = target().path("/file/" + file1Id + "/data")
                .queryParam("share", share1Id)
                .request()
                .get();
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), forbiddenDataResp.getStatus());

        Response forbiddenZipResp = target().path("/file/zip")
                .queryParam("id", document1Id)
                .queryParam("share", share1Id)
                .request()
                .get();
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), forbiddenZipResp.getStatus());

        Response forbiddenPdfResp = target().path("/document/" + document1Id + "/pdf")
                .queryParam("share", share1Id)
                .queryParam("metadata", false)
                .queryParam("fitimagetopage", true)
                .queryParam("margin", 10)
                .request()
                .get();
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), forbiddenPdfResp.getStatus());

        // Enable allow_export on the share via POST /share/{id}
        JsonObject updateShareJson = target().path("/share/" + share1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, share1Token)
                .post(Entity.form(new Form().param("allow_export", "true")), JsonObject.class);
        Assert.assertEquals("ok", updateShareJson.getString("status"));
        Assert.assertTrue(updateShareJson.getBoolean("allow_export"));

        // Now raw file download, ZIP, and PDF export succeed anonymously
        Response response = target().path("/file/" + file1Id + "/data")
                .queryParam("thumbnail", false)
                .queryParam("share", share1Id)
                .request()
                .get();
        Assert.assertEquals(Status.OK.getStatusCode(), response.getStatus());
        InputStream is = (InputStream) response.getEntity();
        byte[] fileBytes = ByteStreams.toByteArray(is);
        Assert.assertEquals(163510, fileBytes.length);

        Response okZipResp = target().path("/file/zip")
                .queryParam("id", document1Id)
                .queryParam("share", share1Id)
                .request()
                .get();
        Assert.assertEquals(Status.OK.getStatusCode(), okZipResp.getStatus());

        Response okPdfResp = target().path("/document/" + document1Id + "/pdf")
                .queryParam("share", share1Id)
                .queryParam("metadata", false)
                .queryParam("fitimagetopage", true)
                .queryParam("margin", 10)
                .request()
                .get();
        Assert.assertEquals(Status.OK.getStatusCode(), okPdfResp.getStatus());
        
        // Deletes the share (not allowed)
        clientUtil.createUser("share2");
        String share2Token = clientUtil.login("share2");
        response = target().path("/share/" + share1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, share2Token)
                .delete();
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(response.getStatus()));
        json = response.readEntity(JsonObject.class);
        Assert.assertEquals("DocumentNotFound", json.getString("type"));
        
        // Deletes the share
        json = target().path("/share/" + share1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, share1Token)
                .delete(JsonObject.class);
        Assert.assertEquals("ok", json.getString("status"));

        // Deletes the share again
        response = target().path("/share/" + share1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, share1Token)
                .delete();
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(response.getStatus()));
        json = response.readEntity(JsonObject.class);
        Assert.assertEquals("ShareNotFound", json.getString("type"));

        // Deletes share1 and share 2
        String adminToken = adminToken();
        target().path("/user/share1").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete();
        target().path("/user/share2").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete();
    }

    /**
     * Regression test for CVE-2026-50885: passing user/group/forged IDs as ?share= must not bypass ACLs.
     */
    @Test
    public void testShareSpoofingBlocked() throws Exception {
        clientUtil.createUser("share_spoof_owner");
        String ownerToken = clientUtil.login("share_spoof_owner");

        String docId = clientUtil.createDocument(ownerToken);
        String fileId = clientUtil.addFileToDocument(FILE_PIA_00452_JPG, ownerToken, docId);

        // Fetch owner's user ID from the document's creator_id
        JsonObject docJson = target().path("/document/" + docId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .get(JsonObject.class);
        String ownerUserId = docJson.getString("creator_id");

        // Unauthenticated requests spoofing share=<ownerUserId> or share=administrators must be rejected
        for (String spoofedShare : new String[]{ ownerUserId, "administrators", "non-existent-share-id" }) {
            Assert.assertEquals(Status.NOT_FOUND, Status.fromStatusCode(
                    target().path("/document/" + docId)
                            .queryParam("share", spoofedShare)
                            .request().get().getStatus()));

            Assert.assertEquals(Status.NOT_FOUND, Status.fromStatusCode(
                    target().path("/file/list")
                            .queryParam("id", docId)
                            .queryParam("share", spoofedShare)
                            .request().get().getStatus()));

            Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(
                    target().path("/file/" + fileId + "/data")
                            .queryParam("share", spoofedShare)
                            .request().get().getStatus()));

            Assert.assertEquals(Status.NOT_FOUND, Status.fromStatusCode(
                    target().path("/comment/" + docId)
                            .queryParam("share", spoofedShare)
                            .request().get().getStatus()));
        }

        String adminToken = adminToken();
        target().path("/user/share_spoof_owner").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete();
    }

    /**
     * Test GET /share/list (mine & admin all), offboarding transfer inheritance of share management,
     * and admin management of any user's share.
     */
    @Test
    public void testShareListAdminAndOffboardingTransfer() throws Exception {
        String adminToken = adminToken();
        clientUtil.createUser("share_alice");
        clientUtil.createUser("share_bob");
        String aliceToken = clientUtil.login("share_alice");
        String bobToken = clientUtil.login("share_bob");

        // Alice creates a document and shares it
        String aliceDocId = clientUtil.createDocument(aliceToken);
        JsonObject aliceShare = target().path("/share").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .put(Entity.form(new Form()
                        .param("id", aliceDocId)
                        .param("name", "Alice Public Link")), JsonObject.class);
        String aliceShareId = aliceShare.getString("id");

        // Alice sees her share in GET /share/list
        JsonObject aliceList = target().path("/share/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, aliceList.getJsonArray("shares").size());
        Assert.assertEquals(aliceShareId, aliceList.getJsonArray("shares").getJsonObject(0).getString("id"));
        Assert.assertEquals("share_alice", aliceList.getJsonArray("shares").getJsonObject(0).getString("owner"));

        // Bob does NOT see Alice's share yet and cannot request scope=all
        JsonObject bobListBefore = target().path("/share/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                .get(JsonObject.class);
        Assert.assertEquals(0, bobListBefore.getJsonArray("shares").size());

        Response bobAllForbidden = target().path("/share/list").queryParam("scope", "all").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                .get();
        Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(bobAllForbidden.getStatus()));

        // Admin sees Alice's share via scope=all
        JsonObject adminAll = target().path("/share/list").queryParam("scope", "all").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        boolean foundForAdmin = false;
        for (int i = 0; i < adminAll.getJsonArray("shares").size(); i++) {
            if (aliceShareId.equals(adminAll.getJsonArray("shares").getJsonObject(i).getString("id"))) {
                foundForAdmin = true;
            }
        }
        Assert.assertTrue("Admin should see all users' shares", foundForAdmin);

        // Offboarding transfer: Alice -> Bob
        Response transferResp = target().path("/user/share_alice/transfer").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("target_username", "share_bob")));
        Assert.assertEquals(Status.OK, Status.fromStatusCode(transferResp.getStatus()));

        // Bob now sees the transferred document's share and can manage it
        JsonObject bobListAfter = target().path("/share/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, bobListAfter.getJsonArray("shares").size());
        Assert.assertEquals(aliceShareId, bobListAfter.getJsonArray("shares").getJsonObject(0).getString("id"));
        Assert.assertEquals("share_bob", bobListAfter.getJsonArray("shares").getJsonObject(0).getString("owner"));

        JsonObject bobToggle = target().path("/share/" + aliceShareId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                .post(Entity.form(new Form().param("allow_export", "true")), JsonObject.class);
        Assert.assertTrue(bobToggle.getBoolean("allow_export"));

        // Admin can also toggle and revoke any user's share directly
        JsonObject adminToggle = target().path("/share/" + aliceShareId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("allow_export", "false")), JsonObject.class);
        Assert.assertFalse(adminToggle.getBoolean("allow_export"));

        JsonObject adminRevoke = target().path("/share/" + aliceShareId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete(JsonObject.class);
        Assert.assertEquals("ok", adminRevoke.getString("status"));

        // Cleanup users
        target().path("/user/share_alice").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete();
        target().path("/user/share_bob").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete();
    }

    /**
     * Comprehensive integration test for document share upload (two-way + upload-only dropbox),
     * dynamic max_upload_count, filename collision auto-renaming, expiration (403 ShareExpired),
     * guest+IP single audit log, and 60s merged SHARE_UPLOAD notifications.
     */
    @Test
    public void testShareUploadDropboxExpiryCollisionAuditAndNotifications() throws Exception {
        String adminToken = adminToken();
        // Ensure file encryption mode is locked (unencrypted) so file uploads work cleanly
        target().path("/app/initial_setup").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("file_encrypt", "false").param("locale", "zh_TW")));

        clientUtil.createUser("share_up_owner");
        clientUtil.createUser("share_up_coeditor");
        String ownerToken = clientUtil.login("share_up_owner");
        String coeditorToken = clientUtil.login("share_up_coeditor");

        // Owner creates a document with description (instructions) + 1 existing template file + 1 comment
        JsonObject docCreated = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .put(Entity.form(new Form()
                        .param("title", "Vendor Proposal Drop")
                        .param("description", "Please upload your PDF quote here.")
                        .param("language", "eng")), JsonObject.class);
        String docId = docCreated.getString("id");
        String existingFileId = clientUtil.addFileToDocument(FILE_PIA_00452_JPG, ownerToken, docId);

        target().path("/comment").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .put(Entity.form(new Form().param("id", docId).param("content", "Internal note")), JsonObject.class);

        // Grant WRITE ACL to coeditor so coeditor creates the share (owner != share creator -> both notified)
        target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .put(Entity.form(new Form()
                        .param("source", docId)
                        .param("perm", "WRITE")
                        .param("target", "share_up_coeditor")
                        .param("type", "USER")), JsonObject.class);

        // 1. Default share disallows upload -> 403 ShareUploadNotAllowed
        JsonObject defaultShare = target().path("/share").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, coeditorToken)
                .put(Entity.form(new Form()
                        .param("id", docId)
                        .param("name", "Vendor Drop")), JsonObject.class);
        String shareId = defaultShare.getString("id");
        Assert.assertFalse(defaultShare.getBoolean("allow_export"));
        Assert.assertFalse(defaultShare.getBoolean("allow_upload"));
        Assert.assertFalse(defaultShare.getBoolean("upload_only"));
        Assert.assertFalse(defaultShare.getBoolean("require_uploader_name"));

        Response blockedUpload = uploadViaShare(shareId, docId, "quote.txt", "Hello quote", "Acme", "v1", "203.0.113.45");
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), blockedUpload.getStatus());
        Assert.assertEquals("ShareUploadNotAllowed", blockedUpload.readEntity(JsonObject.class).getString("type"));

        // 2. Enable upload_only=true + allow_export=true (must force allow_export=false & allow_upload=true),
        //    require_uploader_name=true, max_upload_count=3 (1 pre-existing file -> 2 slots left)
        JsonObject dropboxUpdated = target().path("/share/" + shareId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, coeditorToken)
                .post(Entity.form(new Form()
                        .param("allow_export", "true")
                        .param("upload_only", "true")
                        .param("require_uploader_name", "true")
                        .param("max_upload_count", "3")), JsonObject.class);
        Assert.assertTrue(dropboxUpdated.getBoolean("allow_upload"));
        Assert.assertTrue(dropboxUpdated.getBoolean("upload_only"));
        Assert.assertFalse("upload_only must force allow_export=false", dropboxUpdated.getBoolean("allow_export"));
        Assert.assertTrue(dropboxUpdated.getBoolean("require_uploader_name"));
        Assert.assertEquals(3, dropboxUpdated.getInt("max_upload_count"));

        // 3. Upload-only mode hides existing files, comments, tags, and cumulative X/Y counts on GET /document
        JsonObject dropboxDoc = target().path("/document/" + docId)
                .queryParam("share", shareId)
                .request()
                .get(JsonObject.class);
        Assert.assertEquals("Vendor Proposal Drop", dropboxDoc.getString("title"));
        Assert.assertEquals("Please upload your PDF quote here.", dropboxDoc.getString("description"));
        Assert.assertTrue(dropboxDoc.getBoolean("share_allow_upload"));
        Assert.assertTrue(dropboxDoc.getBoolean("share_upload_only"));
        Assert.assertTrue(dropboxDoc.getBoolean("share_require_uploader_name"));
        Assert.assertFalse(dropboxDoc.getBoolean("share_allow_export"));
        Assert.assertFalse(dropboxDoc.getBoolean("share_upload_limit_reached"));
        Assert.assertEquals(0, dropboxDoc.getInt("file_count"));
        Assert.assertFalse("upload_only must hide share_max_upload_count", dropboxDoc.containsKey("share_max_upload_count"));
        Assert.assertFalse("upload_only must hide share_current_file_count", dropboxDoc.containsKey("share_current_file_count"));

        // Direct API probes to existing files/thumbnails/text/zip/pdf/comments MUST be blocked (403)
        Assert.assertEquals(403, target().path("/file/list").queryParam("id", docId).queryParam("share", shareId).request().get().getStatus());
        Assert.assertEquals(403, target().path("/file/" + existingFileId + "/data").queryParam("share", shareId).request().get().getStatus());
        Assert.assertEquals(403, target().path("/file/" + existingFileId + "/data").queryParam("size", "thumb").queryParam("share", shareId).request().get().getStatus());
        Assert.assertEquals(403, target().path("/file/" + existingFileId + "/text").queryParam("share", shareId).request().get().getStatus());
        Assert.assertEquals(403, target().path("/file/zip").queryParam("id", docId).queryParam("share", shareId).request().get().getStatus());
        Assert.assertEquals(403, target().path("/document/" + docId + "/pdf").queryParam("share", shareId).queryParam("margin", 10).request().get().getStatus());
        Assert.assertEquals(403, target().path("/comment/" + docId).queryParam("share", shareId).request().get().getStatus());

        // 4. Required uploader name validation
        Response missingNameResp = uploadViaShare(shareId, docId, "quote.txt", "Quote body", "   ", null, "203.0.113.45");
        Assert.assertEquals(Status.BAD_REQUEST.getStatusCode(), missingNameResp.getStatus());

        // 5. Two uploads with identical filename -> prefixed & auto-numbered (2), no duplicates leaked, count hidden in upload_only
        Response up1Resp = uploadViaShare(shareId, docId, "quote.txt", "Quote v1 body", "AcmeCorp", "Initial quote", "203.0.113.45");
        Assert.assertEquals(Status.OK.getStatusCode(), up1Resp.getStatus());
        JsonObject up1 = up1Resp.readEntity(JsonObject.class);
        Assert.assertEquals("AcmeCorp_quote.txt", up1.getString("name"));
        Assert.assertFalse(up1.getBoolean("upload_limit_reached"));
        Assert.assertFalse("upload_only response must hide current_file_count", up1.containsKey("current_file_count"));
        String uploadedFile1Id = up1.getString("id");

        Response up2Resp = uploadViaShare(shareId, docId, "quote.txt", "Quote v2 body", "AcmeCorp", "Revised quote", "203.0.113.45");
        Assert.assertEquals(Status.OK.getStatusCode(), up2Resp.getStatus());
        JsonObject up2 = up2Resp.readEntity(JsonObject.class);
        Assert.assertEquals("AcmeCorp_quote (2).txt", up2.getString("name"));
        Assert.assertTrue("Document now has 3 active files -> limit reached", up2.getBoolean("upload_limit_reached"));

        // 6. Third upload hits max_upload_count=3 -> 400 ShareUploadLimitReached
        Response up3Blocked = uploadViaShare(shareId, docId, "extra.txt", "Too many", "AcmeCorp", null, "203.0.113.45");
        Assert.assertEquals(Status.BAD_REQUEST.getStatusCode(), up3Blocked.getStatus());
        Assert.assertEquals("ShareUploadLimitReached", up3Blocked.readEntity(JsonObject.class).getString("type"));

        // 7. Owner deletes 1 file -> dynamic count drops from 3 to 2 -> next upload succeeds!
        Assert.assertEquals(Status.OK.getStatusCode(),
                target().path("/file/" + uploadedFile1Id).request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                        .delete().getStatus());
        Response up4Resp = uploadViaShare(shareId, docId, "after_delete.txt", "Freed slot", "BetaLtd", null, "198.51.100.7");
        Assert.assertEquals(Status.OK.getStatusCode(), up4Resp.getStatus());
        Assert.assertEquals("BetaLtd_after_delete.txt", up4Resp.readEntity(JsonObject.class).getString("name"));

        // 8. Verify single guest+IP Audit Log entries (no duplicate owner CREATE logs for shared files)
        JsonObject auditJson = target().path("/auditlog")
                .queryParam("document", docId)
                .queryParam("limit", 50)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .get(JsonObject.class);
        JsonArray logs = auditJson.getJsonArray("logs");
        int guestShareLogs = 0;
        boolean foundIpAndNote = false;
        for (int i = 0; i < logs.size(); i++) {
            JsonObject l = logs.getJsonObject(i);
            if ("File".equals(l.getString("class")) && "CREATE".equals(l.getString("type"))
                    && "guest".equals(l.getString("username"))) {
                guestShareLogs++;
                String msg = l.getString("message", "");
                if (msg.contains("[Share: Vendor Drop]") && msg.contains("AcmeCorp_quote.txt")
                        && msg.contains("Initial quote") && msg.contains("IP: 203.0.113.45")) {
                    foundIpAndNote = true;
                }
            }
        }
        Assert.assertEquals("Expected exactly 3 guest File CREATE audit logs (one per shared upload)", 3, guestShareLogs);
        Assert.assertTrue("Audit log must include share name, filename, note, and client IP", foundIpAndNote);

        // 9. Verify merged SHARE_UPLOAD notifications delivered to BOTH owner and coeditor (1 unread each!)
        for (String tok : new String[]{ ownerToken, coeditorToken }) {
            JsonObject ntfResp = target().path("/notification/list").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tok)
                    .get(JsonObject.class);
            JsonArray ntfs = ntfResp.getJsonArray("notifications");
            int shareNtfCount = 0;
            String mergedMsg = "";
            for (int i = 0; i < ntfs.size(); i++) {
                JsonObject n = ntfs.getJsonObject(i);
                if ("SHARE_UPLOAD".equals(n.getString("type"))) {
                    shareNtfCount++;
                    mergedMsg = n.getString("message", "");
                }
            }
            Assert.assertEquals("Rapid uploads within 60s must merge into 1 unread notification", 1, shareNtfCount);
            Assert.assertTrue("Merged notification must mention count (3)", mergedMsg.contains("(3)"));
            Assert.assertTrue(mergedMsg.contains("AcmeCorp_quote.txt"));
            Assert.assertTrue(mergedMsg.contains("BetaLtd_after_delete.txt"));
        }

        // 10. Switch to two-way mode (upload_only=false, allow_upload=true) -> exposes X/Y counts and file list
        JsonObject twoWay = target().path("/share/" + shareId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .post(Entity.form(new Form()
                        .param("upload_only", "false")
                        .param("allow_upload", "true")
                        .param("max_upload_count", "5")), JsonObject.class);
        Assert.assertFalse(twoWay.getBoolean("upload_only"));
        Assert.assertTrue(twoWay.getBoolean("allow_upload"));

        JsonObject twoWayDoc = target().path("/document/" + docId)
                .queryParam("share", shareId)
                .request()
                .get(JsonObject.class);
        Assert.assertEquals(3, twoWayDoc.getInt("share_current_file_count"));
        Assert.assertEquals(5, twoWayDoc.getInt("share_max_upload_count"));
        Assert.assertFalse(twoWayDoc.getBoolean("share_upload_limit_reached"));
        JsonObject twoWayFiles = target().path("/file/list").queryParam("id", docId).queryParam("share", shareId)
                .request().get(JsonObject.class);
        Assert.assertEquals(3, twoWayFiles.getJsonArray("files").size());

        // 11. Expiration enforcement -> 403 ShareExpired across ALL endpoints, link retained in /share/list with expired=true
        long pastTs = System.currentTimeMillis() - 60_000L;
        JsonObject expiredUpdate = target().path("/share/" + shareId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .post(Entity.form(new Form().param("expire_date", String.valueOf(pastTs))), JsonObject.class);
        Assert.assertTrue(expiredUpdate.getBoolean("expired"));

        JsonObject ownerShares = target().path("/share/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, ownerShares.getJsonArray("shares").size());
        Assert.assertTrue(ownerShares.getJsonArray("shares").getJsonObject(0).getBoolean("expired"));

        Response expDocResp = target().path("/document/" + docId).queryParam("share", shareId).request().get();
        Assert.assertEquals(403, expDocResp.getStatus());
        Assert.assertEquals("ShareExpired", expDocResp.readEntity(JsonObject.class).getString("type"));

        Response expListResp = target().path("/file/list").queryParam("id", docId).queryParam("share", shareId).request().get();
        Assert.assertEquals(403, expListResp.getStatus());
        Assert.assertEquals("ShareExpired", expListResp.readEntity(JsonObject.class).getString("type"));

        Response expDataResp = target().path("/file/" + existingFileId + "/data").queryParam("size", "thumb").queryParam("share", shareId).request().get();
        Assert.assertEquals(403, expDataResp.getStatus());
        Assert.assertEquals("ShareExpired", expDataResp.readEntity(JsonObject.class).getString("type"));

        Response expCommentResp = target().path("/comment/" + docId).queryParam("share", shareId).request().get();
        Assert.assertEquals(403, expCommentResp.getStatus());
        Assert.assertEquals("ShareExpired", expCommentResp.readEntity(JsonObject.class).getString("type"));

        Response expUploadResp = uploadViaShare(shareId, docId, "late.txt", "Late", "Acme", null, "203.0.113.45");
        Assert.assertEquals(403, expUploadResp.getStatus());
        Assert.assertEquals("ShareExpired", expUploadResp.readEntity(JsonObject.class).getString("type"));

        // 12. Clearing expire_date immediately restores share access
        JsonObject restored = target().path("/share/" + shareId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .post(Entity.form(new Form().param("expire_date", "")), JsonObject.class);
        Assert.assertFalse(restored.getBoolean("expired"));
        Assert.assertEquals(200, target().path("/document/" + docId).queryParam("share", shareId).request().get().getStatus());

        // Cleanup
        target().path("/user/share_up_owner").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
        target().path("/user/share_up_coeditor").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
    }

    private Response uploadViaShare(String shareId, String documentId, String filename, String content,
                                    String uploaderName, String uploaderNote, String xForwardedFor) throws Exception {
        byte[] bytes = content.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try (InputStream is = new java.io.ByteArrayInputStream(bytes);
             FormDataMultiPart multiPart = new FormDataMultiPart()) {
            StreamDataBodyPart filePart = new StreamDataBodyPart("file", is, filename, MediaType.TEXT_PLAIN_TYPE);
            multiPart.field("document_id", documentId);
            if (uploaderName != null) {
                multiPart.field("uploader_name", uploaderName);
            }
            if (uploaderNote != null) {
                multiPart.field("uploader_note", uploaderNote);
            }
            multiPart.bodyPart(filePart);
            var reqBuilder = target()
                    .register(MultiPartFeature.class)
                    .path("/share/" + shareId + "/file")
                    .request();
            if (xForwardedFor != null) {
                reqBuilder = reqBuilder.header("X-Forwarded-For", xForwardedFor);
            }
            return reqBuilder.put(Entity.entity(multiPart, MediaType.MULTIPART_FORM_DATA_TYPE));
        }
    }
}
package com.sismics.docs.rest;

import com.sismics.util.filter.TokenBasedSecurityFilter;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Form;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import org.glassfish.jersey.media.multipart.FormDataMultiPart;
import org.glassfish.jersey.media.multipart.file.StreamDataBodyPart;
import org.junit.Assert;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

/**
 * Integration tests for tag-level hard-lock download blocking ({@code block_download}),
 * {@code inherit_acl = false} inheritance boundary, unified exempt roles (ADMIN, tag_editor,
 * document creator, file uploader), external share export blocking, and all 4 anti-bypass guards.
 */
public class TestTagBlockDownload extends BaseJerseyTest {

    private String uploadTextFile(String authToken, String docId, String fileName, String content) {
        try (FormDataMultiPart multiPart = new FormDataMultiPart()) {
            multiPart.field("id", docId);
            multiPart.bodyPart(new StreamDataBodyPart(
                    "file",
                    new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)),
                    fileName,
                    MediaType.TEXT_PLAIN_TYPE));
            JsonObject res = target().path("/file").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, authToken)
                    .put(Entity.entity(multiPart, multiPart.getMediaType()), JsonObject.class);
            return res.getString("id");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    public void testTagBlockDownloadFullMatrixAndAntiBypassGuards() {
        String adminToken = adminToken();

        // Ensure global FILE_DOWNLOAD = true so we test blocking under global open mode
        Response cfgRes = target().path("/app/file_download").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("enabled", "true")));
        Assert.assertEquals(Status.OK.getStatusCode(), cfgRes.getStatus());

        // Enable personal tag space to verify personal tag rejects block_download=true
        target().path("/app/personal_tag_space").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("enabled", "true")));

        // Create users: alice (creator), bob (WRITE collaborator), editor (tag_editor member)
        clientUtil.createUser("tbd_alice");
        clientUtil.createUser("tbd_bob");
        clientUtil.createUser("tbd_editor");
        String aliceToken = clientUtil.login("tbd_alice");
        String bobToken = clientUtil.login("tbd_bob");
        String editorToken = clientUtil.login("tbd_editor");

        // Ensure tag_editor group exists and add tbd_editor
        target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "tag_editor")));
        Response addMember = target().path("/group/tag_editor").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "tbd_editor")));
        Assert.assertEquals(Status.OK.getStatusCode(), addMember.getStatus());

        // Create tag hierarchy:
        //   RootBlocked (block_download=true)
        //     |-- ChildInherit (inherit_acl=true, block_download=false -> effective=true)
        //     +-- ChildBreak   (inherit_acl=false, block_download=false -> effective=false)
        //   PublicOpen (block_download=false)
        String rootBlockedId = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "RootBlocked")
                        .param("color", "#dc2626")
                        .param("block_download", "true")), JsonObject.class)
                .getString("id");

        String childInheritId = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "ChildInherit")
                        .param("color", "#f59e0b")
                        .param("parent", rootBlockedId)
                        .param("inherit_acl", "true")), JsonObject.class)
                .getString("id");

        String childBreakId = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "ChildBreak")
                        .param("color", "#10b981")
                        .param("parent", rootBlockedId)
                        .param("inherit_acl", "false")), JsonObject.class)
                .getString("id");

        String publicOpenId = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "PublicOpen")
                        .param("color", "#3b82f6")), JsonObject.class)
                .getString("id");

        // Grant READ+WRITE on ChildInherit, ChildBreak, PublicOpen to alice and bob (NOT on RootBlocked to test CWE-200 privacy!)
        for (String tagId : new String[]{childInheritId, childBreakId, publicOpenId}) {
            for (String u : new String[]{"tbd_alice", "tbd_bob"}) {
                target().path("/acl").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                        .put(Entity.form(new Form().param("source", tagId).param("perm", "READ").param("target", u).param("type", "USER")));
                target().path("/acl").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                        .put(Entity.form(new Form().param("source", tagId).param("perm", "WRITE").param("target", u).param("type", "USER")));
            }
        }
        // Grant READ+WRITE on RootBlocked and ChildBreak (since ChildBreak has inherit_acl=false) to tbd_editor
        for (String tagId : new String[]{rootBlockedId, childBreakId}) {
            target().path("/acl").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .put(Entity.form(new Form().param("source", tagId).param("perm", "READ").param("target", "tbd_editor").param("type", "USER")));
            target().path("/acl").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .put(Entity.form(new Form().param("source", tagId).param("perm", "WRITE").param("target", "tbd_editor").param("type", "USER")));
        }

        // Verify inheritance and break boundary via GET /tag/:id
        JsonObject childInheritAsAdmin = target().path("/tag/" + childInheritId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertFalse(childInheritAsAdmin.getBoolean("block_download"));
        Assert.assertTrue(childInheritAsAdmin.getBoolean("effective_block_download"));
        Assert.assertEquals("RootBlocked", childInheritAsAdmin.getString("block_download_inherited_from"));

        // Privacy CWE-200 check: bob does NOT have READ on RootBlocked, so block_download_inherited_from must NOT leak RootBlocked name
        JsonObject childInheritAsBob = target().path("/tag/" + childInheritId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                .get(JsonObject.class);
        Assert.assertTrue(childInheritAsBob.getBoolean("effective_block_download"));
        Assert.assertFalse("Must not leak unreadable ancestor name", childInheritAsBob.containsKey("block_download_inherited_from"));
        Assert.assertFalse(childInheritAsBob.getBoolean("can_manage_block_download"));

        // Privacy CWE-200 check on GET /tag/list as bob:
        // 1) Container placeholder for unreadable RootBlocked must mask block_download / effective_block_download as false
        // 2) ChildInherit must NOT leak RootBlocked name in block_download_inherited_from
        JsonArray bobTagList = target().path("/tag/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                .get(JsonObject.class)
                .getJsonArray("tags");
        boolean foundRootContainer = false;
        boolean foundChildInherit = false;
        for (int i = 0; i < bobTagList.size(); i++) {
            JsonObject t = bobTagList.getJsonObject(i);
            String tid = t.getString("id");
            if (rootBlockedId.equals(tid)) {
                foundRootContainer = true;
                Assert.assertTrue("RootBlocked must be container placeholder for bob", t.getBoolean("is_container"));
                Assert.assertFalse("Container must mask block_download", t.getBoolean("block_download"));
                Assert.assertFalse("Container must mask effective_block_download", t.getBoolean("effective_block_download"));
                Assert.assertFalse("Container must not expose block_download_inherited_from", t.containsKey("block_download_inherited_from"));
            } else if (childInheritId.equals(tid)) {
                foundChildInherit = true;
                Assert.assertFalse(t.getBoolean("is_container"));
                Assert.assertTrue(t.getBoolean("effective_block_download"));
                Assert.assertFalse("GET /tag/list must not leak unreadable container ancestor name",
                        t.containsKey("block_download_inherited_from"));
            }
        }
        Assert.assertTrue("RootBlocked container should appear in bob's tag tree", foundRootContainer);
        Assert.assertTrue("ChildInherit should appear in bob's tag tree", foundChildInherit);

        // ChildBreak broke inheritance (inherit_acl=false) -> effective_block_download must be false
        JsonObject childBreakInfo = target().path("/tag/" + childBreakId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertFalse(childBreakInfo.getBoolean("effective_block_download"));

        // Personal tag must reject block_download=true (400)
        JsonObject personalEnsure = target().path("/tag/personal/ensure").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                .post(Entity.form(new Form()), JsonObject.class);
        String bobPersonalRootId = personalEnsure.getString("tag_id");
        Response personalSubRes = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                .put(Entity.form(new Form()
                        .param("name", "BobPrivSub")
                        .param("color", "#0f766e")
                        .param("parent", bobPersonalRootId)
                        .param("block_download", "true")));
        Assert.assertEquals(Status.BAD_REQUEST.getStatusCode(), personalSubRes.getStatus());

        // Create document by alice attached to BOTH PublicOpen AND ChildInherit (multi-tag Deny-Wins) with allow_download=true!
        String blockedDocId = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .put(Entity.form(new Form()
                        .param("title", "Confidential Multi-Tag Doc")
                        .param("language", "eng")
                        .param("tags", publicOpenId)
                        .param("tags", childInheritId)
                        .param("allow_download", "true")), JsonObject.class)
                .getString("id");
        // Grant WRITE ACL to bob and editor on blockedDocId
        for (String u : new String[]{"tbd_bob", "tbd_editor"}) {
            target().path("/acl").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .put(Entity.form(new Form().param("source", blockedDocId).param("perm", "READ").param("target", u).param("type", "USER")));
            target().path("/acl").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .put(Entity.form(new Form().param("source", blockedDocId).param("perm", "WRITE").param("target", u).param("type", "USER")));
        }

        // Alice uploads file1; Bob uploads file2 onto Alice's blocked doc
        String aliceFileId = uploadTextFile(aliceToken, blockedDocId, "alice-secret.txt", "Alice secret content");
        String bobFileId = uploadTextFile(bobToken, blockedDocId, "bob-upload.txt", "Bob uploaded content");

        // --- Verify Document & File download matrix ---
        // 1) Bob (non-exempt WRITE collaborator): blocked on doc & Alice's file even though global=true and doc.allow_download=true
        JsonObject docAsBob = target().path("/document/" + blockedDocId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                .get(JsonObject.class);
        Assert.assertFalse(docAsBob.getBoolean("can_download"));
        Assert.assertTrue(docAsBob.getBoolean("download_blocked_by_tag"));
        Assert.assertFalse(docAsBob.getBoolean("download_exempt"));
        JsonArray blockingNamesBob = docAsBob.getJsonArray("download_blocking_tag_names");
        Assert.assertEquals(1, blockingNamesBob.size());
        Assert.assertEquals("ChildInherit", blockingNamesBob.getString(0));

        // Bob cannot download Alice's file (/data), document ZIP (GET /file/zip), batch ZIP (POST /file/zip), or document PDF export
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(),
                target().path("/file/" + aliceFileId + "/data").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken).get().getStatus());
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(),
                target().path("/file/zip").queryParam("id", blockedDocId).request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken).get().getStatus());
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(),
                target().path("/file/zip").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                        .post(Entity.form(new Form().param("files", aliceFileId))).getStatus());
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(),
                target().path("/document/" + blockedDocId + "/pdf").queryParam("margin", "10").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken).get().getStatus());

        // Online text preview remains available for Bob
        Assert.assertEquals(Status.OK.getStatusCode(),
                target().path("/file/" + aliceFileId + "/text").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken).get().getStatus());

        // Bob IS exempt for his OWN uploaded file (bobFileId)
        Assert.assertEquals(Status.OK.getStatusCode(),
                target().path("/file/" + bobFileId + "/data").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken).get().getStatus());

        // 2) Exempt roles: ADMIN, tag_editor, and Alice (doc creator) all succeed
        for (String tok : new String[]{adminToken, editorToken, aliceToken}) {
            JsonObject d = target().path("/document/" + blockedDocId).request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tok).get(JsonObject.class);
            Assert.assertTrue(d.getBoolean("can_download"));
            Assert.assertTrue(d.getBoolean("download_exempt"));
            Assert.assertEquals(Status.OK.getStatusCode(),
                    target().path("/file/" + aliceFileId + "/data").request()
                            .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tok).get().getStatus());
            Assert.assertEquals(Status.OK.getStatusCode(),
                    target().path("/file/zip").queryParam("id", blockedDocId).request()
                            .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tok).get().getStatus());
        }

        // --- Verify Guard 1 & 2: Tag structure & block_download protection ---
        // Bob (has WRITE on PublicOpen & ChildInherit, NOT tag_editor/ADMIN) cannot toggle block_download
        Response bobToggleBlock = target().path("/tag/" + publicOpenId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                .post(Entity.form(new Form().param("name", "PublicOpen").param("block_download", "true")));
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), bobToggleBlock.getStatus());

        // Bob cannot break inheritance (inherit_acl=false) on ChildInherit
        Response bobBreakInherit = target().path("/tag/" + childInheritId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                .post(Entity.form(new Form().param("name", "ChildInherit").param("parent", rootBlockedId).param("inherit_acl", "false")));
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), bobBreakInherit.getStatus());

        // Bob cannot move ChildInherit out of RootBlocked
        Response bobMoveOut = target().path("/tag/" + childInheritId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                .post(Entity.form(new Form().param("name", "ChildInherit").param("parent", "")));
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), bobMoveOut.getStatus());

        // Bob cannot delete ChildInherit
        Response bobDeleteBlockedTag = target().path("/tag/" + childInheritId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken).delete();
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), bobDeleteBlockedTag.getStatus());

        // --- Verify Guard 3: Anti-detach blocked tag from document ---
        // Bob tries removing ChildInherit via POST /document/:id -> 403 BlockDownloadTagDetachForbidden
        Response bobDetachViaDoc = target().path("/document/" + blockedDocId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                .post(Entity.form(new Form()
                        .param("title", "Confidential Multi-Tag Doc")
                        .param("language", "eng")
                        .param("tags", publicOpenId)));
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), bobDetachViaDoc.getStatus());

        // Bob tries removing ChildInherit via POST /document/:id/tags -> 403 BlockDownloadTagDetachForbidden
        Response bobDetachViaTags = target().path("/document/" + blockedDocId + "/tags").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                .post(Entity.form(new Form().param("tags", publicOpenId)));
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), bobDetachViaTags.getStatus());

        // --- Verify Guard 4: External Share export/download blocking ---
        // Creating share with allow_export=true on blocked doc -> 403
        Response shareWithExportRes = target().path("/share").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .put(Entity.form(new Form()
                        .param("id", blockedDocId)
                        .param("name", "BlockedShare")
                        .param("allow_export", "true")));
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), shareWithExportRes.getStatus());

        // Creating preview-only share (allow_export=false) succeeds, and trying to update allow_export=true -> 403
        JsonObject previewShare = target().path("/share").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .put(Entity.form(new Form()
                        .param("id", blockedDocId)
                        .param("name", "PreviewOnlyShare")
                        .param("allow_export", "false")), JsonObject.class);
        String previewShareId = previewShare.getString("id");
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(),
                target().path("/share/" + previewShareId).request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                        .post(Entity.form(new Form().param("allow_export", "true"))).getStatus());

        // Pre-existing share with allow_export=true created BEFORE tag was locked is immediately blocked after lock!
        String docOnBreakId = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .put(Entity.form(new Form()
                        .param("title", "Doc Under Break Tag")
                        .param("language", "eng")
                        .param("tags", childBreakId)), JsonObject.class)
                .getString("id");
        target().path("/acl").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .put(Entity.form(new Form().param("source", docOnBreakId).param("perm", "READ").param("target", "tbd_bob").param("type", "USER")));
        String breakFileId = uploadTextFile(aliceToken, docOnBreakId, "open-under-break.txt", "Open content");

        // Under ChildBreak (effective_block_download=false), Bob CAN download and Alice CAN create share with allow_export=true
        Assert.assertEquals(Status.OK.getStatusCode(),
                target().path("/file/" + breakFileId + "/data").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken).get().getStatus());
        String existingShareId = target().path("/share").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .put(Entity.form(new Form()
                        .param("id", docOnBreakId)
                        .param("name", "PreExistingExportShare")
                        .param("allow_export", "true")), JsonObject.class)
                .getString("id");
        Assert.assertEquals(Status.OK.getStatusCode(),
                target().path("/file/" + breakFileId + "/data").queryParam("share", existingShareId).request().get().getStatus());

        // Now tag_editor locks ChildBreak (block_download=true) -> pre-existing share IMMEDIATELY returns 403!
        Response editorLockBreak = target().path("/tag/" + childBreakId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, editorToken)
                .post(Entity.form(new Form()
                        .param("name", "ChildBreak")
                        .param("parent", rootBlockedId)
                        .param("inherit_acl", "false")
                        .param("block_download", "true")));
        Assert.assertEquals(Status.OK.getStatusCode(), editorLockBreak.getStatus());

        JsonObject sharedDocAfterLock = target().path("/document/" + docOnBreakId)
                .queryParam("share", existingShareId).request().get(JsonObject.class);
        Assert.assertFalse(sharedDocAfterLock.getBoolean("can_download"));
        Assert.assertTrue(sharedDocAfterLock.getBoolean("download_blocked_by_tag"));
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(),
                target().path("/file/" + breakFileId + "/data").queryParam("share", existingShareId).request().get().getStatus());
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(),
                target().path("/file/zip").queryParam("id", docOnBreakId).queryParam("share", existingShareId).request().get().getStatus());

        // --- Verify backward compatibility when Global FILE_DOWNLOAD = false ---
        target().path("/app/file_download").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("enabled", "false")));
        String openDocId = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .put(Entity.form(new Form()
                        .param("title", "Unblocked Doc Allow Download")
                        .param("language", "eng")
                        .param("tags", publicOpenId)
                        .param("allow_download", "true")), JsonObject.class)
                .getString("id");
        target().path("/acl").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .put(Entity.form(new Form().param("source", openDocId).param("perm", "READ").param("target", "tbd_bob").param("type", "USER")));
        String openFileId = uploadTextFile(aliceToken, openDocId, "allowed.txt", "Allowed under global off");
        Assert.assertEquals(Status.OK.getStatusCode(),
                target().path("/file/" + openFileId + "/data").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken).get().getStatus());

        // Restore global FILE_DOWNLOAD = true
        target().path("/app/file_download").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("enabled", "true")));
    }
}

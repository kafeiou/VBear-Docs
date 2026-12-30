package com.sismics.docs.rest;

import com.sismics.util.filter.TokenBasedSecurityFilter;
import jakarta.json.Json;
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
 * End-to-end integration tests for workflow-scoped direct delegation:
 * scope validation, Act-As exclusion, 6-layer anti-leak security boundaries,
 * group steps with self-wins priority, parallel batches, reassignment, soft-deleted
 * template tolerance, ACTIVATE_DELEGATION synergy, and pending_count filtering.
 */
public class TestWorkflowScopedDelegation extends BaseJerseyTest {

    @Test
    public void testWorkflowScopedDelegationSecurityAndLifecycle() throws Exception {
        String adminToken = adminToken();

        // Create users: initiator, principal (manager), delegate (direct), delegate2 (for anti-chaining), outsider
        clientUtil.createUser("wsd_init");
        clientUtil.createUser("wsd_mgr");
        clientUtil.createUser("wsd_del");
        clientUtil.createUser("wsd_del2");
        clientUtil.createUser("wsd_out");

        String initToken = clientUtil.login("wsd_init");
        String mgrToken = clientUtil.login("wsd_mgr");
        String delToken = clientUtil.login("wsd_del");
        String del2Token = clientUtil.login("wsd_del2");

        // Enable self-manage for testing user-level delegation configuration too
        Assert.assertEquals(200, target().path("/app/user_delegation_self_manage").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("enabled", "true"))).getStatus());

        // Ensure global file_download = true so we can prove block_download exemption is NOT inherited by delegate
        Assert.assertEquals(200, target().path("/app/file_download").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("enabled", "true"))).getStatus());

        // Create tag_editor group (if missing) & add wsd_mgr to it (so wsd_mgr IS exempt from block_download, while wsd_del is NOT!)
        target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "tag_editor")));
        Assert.assertEquals(200, target().path("/group/tag_editor").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "wsd_mgr"))).getStatus());

        // Create groups for group-step and self-wins tests
        Assert.assertEquals(200, target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "wsd_mgr_grp"))).getStatus());
        Assert.assertEquals(200, target().path("/group/wsd_mgr_grp").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "wsd_mgr"))).getStatus());

        Assert.assertEquals(200, target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "wsd_shared_grp"))).getStatus());
        Assert.assertEquals(200, target().path("/group/wsd_shared_grp").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "wsd_mgr"))).getStatus());
        Assert.assertEquals(200, target().path("/group/wsd_shared_grp").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "wsd_del"))).getStatus());

        // Create 3 workflow models:
        // 1) Leave Model (authorized for wsd_del): Step 1 -> wsd_mgr (allow_upload, allow_reassign), Step 2 -> wsd_mgr (skip_if_same_as_previous=true)
        String leaveSteps = Json.createArrayBuilder()
                .add(Json.createObjectBuilder()
                        .add("type", "APPROVE")
                        .add("name", "Manager Review")
                        .add("allow_upload", true)
                        .add("allow_reassign", true)
                        .add("transitions", Json.createArrayBuilder()
                                .add(Json.createObjectBuilder().add("name", "APPROVED").add("actions", Json.createArrayBuilder()))
                                .add(Json.createObjectBuilder().add("name", "REJECTED").add("actions", Json.createArrayBuilder())))
                        .add("target", Json.createObjectBuilder().add("name", "wsd_mgr").add("type", "USER")))
                .add(Json.createObjectBuilder()
                        .add("type", "APPROVE")
                        .add("name", "Final Confirmation")
                        .add("skip_if_same_as_previous", true)
                        .add("transitions", Json.createArrayBuilder()
                                .add(Json.createObjectBuilder().add("name", "APPROVED").add("actions", Json.createArrayBuilder()))
                                .add(Json.createObjectBuilder().add("name", "REJECTED").add("actions", Json.createArrayBuilder())))
                        .add("target", Json.createObjectBuilder().add("name", "wsd_mgr").add("type", "USER")))
                .build().toString();
        String leaveFields = Json.createArrayBuilder()
                .add(Json.createObjectBuilder()
                        .add("key", "init_secret")
                        .add("label", "Initiator Secret")
                        .add("type", "TEXT")
                        .add("visible_to", Json.createArrayBuilder().add("INITIATOR"))
                        .add("editable_by", Json.createArrayBuilder().add("INITIATOR")))
                .add(Json.createObjectBuilder()
                        .add("key", "mgr_note")
                        .add("label", "Manager Note")
                        .add("type", "TEXT")
                        .add("visible_to", Json.createArrayBuilder().add("STEP:1"))
                        .add("editable_by", Json.createArrayBuilder().add("STEP:1")))
                .build().toString();
        JsonObject leaveModel = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "WSD Leave")
                        .param("category", "HR")
                        .param("steps", leaveSteps)
                        .param("form_fields", leaveFields)), JsonObject.class);
        String leaveModelId = leaveModel.getString("id");

        // 2) Secret Model (completed earlier on same doc, NOT delegated to wsd_del)
        String secretSteps = Json.createArrayBuilder()
                .add(Json.createObjectBuilder()
                        .add("type", "VALIDATE")
                        .add("name", "Secret Audit")
                        .add("transitions", Json.createArrayBuilder()
                                .add(Json.createObjectBuilder().add("name", "VALIDATED").add("actions", Json.createArrayBuilder())))
                        .add("target", Json.createObjectBuilder().add("name", "wsd_init").add("type", "USER")))
                .build().toString();
        String secretModelId = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "WSD Secret Salary")
                        .param("category", "Finance")
                        .param("steps", secretSteps)), JsonObject.class).getString("id");

        // 3) Purchase Model (pending for wsd_mgr, NOT delegated to wsd_del)
        String purchaseSteps = Json.createArrayBuilder()
                .add(Json.createObjectBuilder()
                        .add("type", "APPROVE")
                        .add("name", "Purchase Approval")
                        .add("transitions", Json.createArrayBuilder()
                                .add(Json.createObjectBuilder().add("name", "APPROVED").add("actions", Json.createArrayBuilder()))
                                .add(Json.createObjectBuilder().add("name", "REJECTED").add("actions", Json.createArrayBuilder())))
                        .add("target", Json.createObjectBuilder().add("name", "wsd_mgr").add("type", "USER")))
                .build().toString();
        String purchaseModelId = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "WSD Purchase")
                        .param("category", "Finance")
                        .param("steps", purchaseSteps)), JsonObject.class).getString("id");

        // Grant wsd_init launch ACL on Leave & Secret models (notice wsd_mgr does NOT have launch ACL on Purchase!)
        for (String mid : new String[]{leaveModelId, secretModelId}) {
            Assert.assertEquals(200, target().path("/acl").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .put(Entity.form(new Form()
                            .param("source", mid)
                            .param("perm", "READ")
                            .param("target", "wsd_init")
                            .param("type", "USER"))).getStatus());
        }

        // Standard user wsd_mgr can still fetch /delegation/route_models (even without launch ACL on Purchase!)
        JsonObject selectableModels = target().path("/delegation/route_models").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken)
                .get(JsonObject.class);
        JsonArray selArr = selectableModels.getJsonArray("route_models");
        boolean foundPurchase = false;
        for (int i = 0; i < selArr.size(); i++) {
            if (purchaseModelId.equals(selArr.getJsonObject(i).getString("id"))) {
                foundPurchase = true;
            }
        }
        Assert.assertTrue("Standard reviewer must see active workflow templates in /delegation/route_models", foundPurchase);

        // Validation: WORKFLOW scope with 0 route models -> 400 ValidationError
        Response emptyModelResp = target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken)
                .post(Entity.form(new Form()
                        .param("delegate_username", "wsd_del")
                        .param("scope", "WORKFLOW")));
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(emptyModelResp.getStatus()));
        Assert.assertEquals("ValidationError", emptyModelResp.readEntity(JsonObject.class).getString("type"));

        // Create WORKFLOW-scoped delegation: wsd_mgr -> wsd_del for Leave Model ONLY
        JsonObject wfDelCreated = target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken)
                .post(Entity.form(new Form()
                        .param("delegate_username", "wsd_del")
                        .param("enabled", "true")
                        .param("scope", "WORKFLOW")
                        .param("route_model_id", leaveModelId)
                        .param("note", "Leave approval only")), JsonObject.class);
        String wfDelId = wfDelCreated.getString("id");
        Assert.assertEquals("WORKFLOW", wfDelCreated.getString("scope"));

        // RouteModel delegation_count reflects this binding
        JsonObject delCnt = target().path("/routemodel/" + leaveModelId + "/delegation_count").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, delCnt.getInt("delegation_count"));

        // WORKFLOW delegation MUST NOT appear in /delegation/available and MUST reject /delegation/switch
        JsonObject delAvail = target().path("/delegation/available").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken)
                .get(JsonObject.class);
        Assert.assertEquals(0, delAvail.getJsonArray("delegations").size());

        Response switchResp = target().path("/delegation/switch").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken)
                .post(Entity.form(new Form().param("principal_username", "wsd_mgr")));
        Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(switchResp.getStatus()));
        Assert.assertEquals("DelegationScopeNotSwitchable", switchResp.readEntity(JsonObject.class).getString("type"));

        // Create confidential tag with block_download=true
        String lockedTagId = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "WSD_Confidential_Lock")
                        .param("color", "#dc2626")
                        .param("block_download", "true")), JsonObject.class).getString("id");
        // Allow wsd_init to attach locked tag
        Assert.assertEquals(200, target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("source", lockedTagId)
                        .param("perm", "WRITE")
                        .param("target", "wsd_init")
                        .param("type", "USER"))).getStatus());

        // Create related secret document & main document D (owned by wsd_init, tagged with lockedTag, ZERO ACL for wsd_del)
        String secretRelDocId = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .put(Entity.form(new Form().param("title", "Top Secret Acquisition Plan").param("language", "eng")), JsonObject.class)
                .getString("id");
        String docId = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .put(Entity.form(new Form()
                        .param("title", "Employee Leave Packet")
                        .param("language", "eng")
                        .param("tags", lockedTagId)
                        .param("relations", secretRelDocId)), JsonObject.class).getString("id");

        // Add comment on D (must stay 403 for delegate)
        Assert.assertEquals(200, target().path("/comment").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .put(Entity.form(new Form().param("id", docId).param("content", "Private HR note"))).getStatus());

        // Upload v0 and v1 of a file on D (so v0 is historical, v1 is latest)
        String fileV0Id = uploadTextFile(initToken, docId, null, "leave.txt", "version 0 confidential");
        String fileV1Id = uploadTextFile(initToken, docId, fileV0Id, "leave.txt", "version 1 latest");

        // Run Secret Salary workflow to completion on docId first (Layer #1 trap: unrelated historical route on same doc!)
        target().path("/route/start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .post(Entity.form(new Form()
                        .param("documentId", docId)
                        .param("routeModelId", secretModelId)
                        .param("description", "Secret audit run")), JsonObject.class);
        target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .post(Entity.form(new Form().param("documentId", docId).param("transition", "VALIDATED")), JsonObject.class);

        // Now start Leave workflow on docId (with initiator secret + manager field)
        String leaveFormData = Json.createObjectBuilder()
                .add("init_secret", "TOP_SECRET_INIT_VALUE")
                .add("mgr_note", "initial_mgr_value")
                .build().toString();
        JsonObject startedLeave = target().path("/route/start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .post(Entity.form(new Form()
                        .param("documentId", docId)
                        .param("routeModelId", leaveModelId)
                        .param("description", "Leave application")
                        .param("formData", leaveFormData)), JsonObject.class);
        String leaveStepId = startedLeave.getJsonObject("route_step").getString("id");

        // Also start an unauthorized Purchase workflow on a separate document targeting wsd_mgr
        String purchaseDocId = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("title", "Confidential Purchase Order").param("language", "eng")), JsonObject.class)
                .getString("id");
        target().path("/route/start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("documentId", purchaseDocId)
                        .param("routeModelId", purchaseModelId)
                        .param("description", "Purchase review")), JsonObject.class);

        // === VERIFY DELEGATE VIEW & 6 SECURITY LAYERS ===

        // Pending list + summary + pending_count: sees ONLY Leave, NOT Purchase
        JsonObject pendingList = target().path("/route/list")
                .queryParam("scope", "pending")
                .queryParam("delegationFilter", "delegated")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, pendingList.getInt("total"));
        Assert.assertEquals(0, pendingList.getInt("self_total"));
        Assert.assertEquals(1, pendingList.getInt("delegated_total"));
        JsonObject pendingItem = pendingList.getJsonArray("items").getJsonObject(0);
        String leaveRouteId = pendingItem.getString("route_id");
        Assert.assertTrue(pendingItem.getBoolean("is_delegated"));
        Assert.assertEquals("wsd_mgr", pendingItem.getString("delegated_for_username"));
        Assert.assertEquals(leaveStepId, pendingItem.getString("step_id"));

        JsonObject summary = target().path("/route/summary").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, summary.getInt("pending_count"));
        Assert.assertEquals(0, summary.getInt("self_pending_count"));
        Assert.assertEquals(1, summary.getInt("delegated_pending_count"));

        JsonObject pendingCnt = target().path("/route/pending_count").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken)
                .get(JsonObject.class);
        Assert.assertEquals(0, pendingCnt.getInt("pending_count"));
        Assert.assertEquals(1, pendingCnt.getInt("delegated_pending_count"));
        Assert.assertEquals(1, pendingCnt.getInt("total_pending_count"));
        Assert.assertEquals(1, pendingCnt.getJsonArray("delegations").size());
        Assert.assertEquals(1, pendingCnt.getJsonArray("delegations").getJsonObject(0).getInt("pending_count"));
        Assert.assertEquals("WORKFLOW", pendingCnt.getJsonArray("delegations").getJsonObject(0).getString("scope"));

        // Unauthorized Purchase doc & route remain completely inaccessible (404)
        Assert.assertEquals(404, target().path("/document/" + purchaseDocId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken).get().getStatus());
        Assert.assertEquals(404, target().path("/route").queryParam("documentId", purchaseDocId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken).get().getStatus());

        // Layer #1: GET /api/route?documentId=docId returns ONLY Leave route, NEVER Secret Salary route
        JsonObject docRoutes = target().path("/route").queryParam("documentId", docId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken)
                .get(JsonObject.class);
        Assert.assertEquals("Unrelated historical routes on the same doc must be filtered out",
                1, docRoutes.getJsonArray("routes").size());
        JsonObject visibleLeaveRoute = docRoutes.getJsonArray("routes").getJsonObject(0);
        Assert.assertEquals(leaveRouteId, visibleLeaveRoute.getString("id"));
        // Layer #3: visible_to grants ONLY STEP:1 (mgr_note), NEVER INITIATOR (init_secret)
        JsonArray visFields = visibleLeaveRoute.getJsonArray("form_fields");
        boolean hasMgrNoteField = false;
        boolean hasInitSecretField = false;
        for (int i = 0; i < visFields.size(); i++) {
            String k = visFields.getJsonObject(i).getString("key", "");
            if ("mgr_note".equals(k)) hasMgrNoteField = true;
            if ("init_secret".equals(k)) hasInitSecretField = true;
        }
        Assert.assertTrue("Current delegated step field must be visible", hasMgrNoteField);
        Assert.assertFalse("Initiator-only secret field definition must NOT leak", hasInitSecretField);
        JsonObject visFormData = visibleLeaveRoute.getJsonObject("form_data");
        Assert.assertFalse("Initiator-only secret field data must NOT leak to workflow delegate", visFormData.containsKey("init_secret"));

        // Layer #2: Minimal Document Projection strips tags, acls, inherited_acls, relations, contributors & locks writable=false
        JsonObject docView = target().path("/document/" + docId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken)
                .get(JsonObject.class);
        Assert.assertTrue(docView.getBoolean("workflow_delegated_only"));
        Assert.assertFalse(docView.getBoolean("writable"));
        Assert.assertFalse(docView.getBoolean("can_change_allow_download"));
        Assert.assertEquals(0, docView.getJsonArray("tags").size());
        Assert.assertEquals(0, docView.getJsonArray("acls").size());
        Assert.assertEquals(0, docView.getJsonArray("inherited_acls").size());
        Assert.assertEquals(0, docView.getJsonArray("relations").size());
        Assert.assertEquals(0, docView.getJsonArray("contributors").size());
        Assert.assertTrue("block_download tag still blocks non-exempt delegate", docView.getBoolean("download_blocked_by_tag"));
        // Verify GET /api/document/{id} route_step & route_steps NEVER leak hidden field data via route_form_data
        JsonObject docRouteStep = docView.getJsonObject("route_step");
        Assert.assertNotNull(docRouteStep);
        if (docRouteStep.containsKey("route_form_data")) {
            Assert.assertFalse("GET /document route_step.route_form_data must NOT leak init_secret",
                    docRouteStep.getJsonObject("route_form_data").containsKey("init_secret"));
        }
        JsonArray docRouteSteps = docView.getJsonArray("route_steps");
        for (int i = 0; i < docRouteSteps.size(); i++) {
            JsonObject rsObj = docRouteSteps.getJsonObject(i);
            if (rsObj.containsKey("route_form_data")) {
                Assert.assertFalse("GET /document route_steps[].route_form_data must NOT leak init_secret",
                        rsObj.getJsonObject("route_form_data").containsKey("init_secret"));
            }
        }
        Assert.assertFalse("Delegate must NOT inherit principal's tag_editor download exemption", docView.getBoolean("can_download"));
        Assert.assertEquals(0, docView.getJsonArray("download_blocking_tag_names").size());
        Assert.assertTrue(docView.getJsonObject("route_step").getBoolean("transitionable"));
        Assert.assertTrue(docView.getJsonObject("route_step").getBoolean("is_delegated"));
        Assert.assertEquals("wsd_mgr", docView.getJsonObject("route_step").getString("delegated_for_username"));

        // Layer #4: Latest file list/text preview OK; download blocked by block_download; historical version/versions/comment/auditlog/delete -> 403
        JsonObject fileList = target().path("/file/list").queryParam("id", docId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, fileList.getJsonArray("files").size());
        Assert.assertEquals(200, target().path("/file/" + fileV1Id + "/text").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken).get().getStatus());
        Assert.assertEquals(403, target().path("/file/" + fileV1Id + "/data").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken).get().getStatus());
        Assert.assertEquals(403, target().path("/file/" + fileV1Id + "/versions").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken).get().getStatus());
        Assert.assertEquals(403, target().path("/file/" + fileV0Id + "/data").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken).get().getStatus());
        int commentStatus = target().path("/comment/" + docId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken).get().getStatus();
        Assert.assertTrue("Comments must be denied (403/404), got " + commentStatus, commentStatus == 403 || commentStatus == 404);
        int auditStatus = target().path("/auditlog").queryParam("document", docId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken).get().getStatus();
        Assert.assertTrue("Audit log must be denied (403/404), got " + auditStatus, auditStatus == 403 || auditStatus == 404);
        int delFileStatus = target().path("/file/" + fileV1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken).delete().getStatus();
        Assert.assertTrue("File delete must be denied (403/404), got " + delFileStatus, delFileStatus == 403 || delFileStatus == 404);

        // Step allow_upload permits uploading a NEW attachment, but blocks overwriting existing file version (previousFileId)
        String addedAttachmentId = uploadTextFile(delToken, docId, null, "review-note.txt", "attached during delegated review");
        Assert.assertNotNull(addedAttachmentId);
        FormDataMultiPart overwriteMp = new FormDataMultiPart();
        overwriteMp.field("id", docId);
        overwriteMp.field("previousFileId", fileV1Id);
        overwriteMp.bodyPart(new StreamDataBodyPart("file",
                new ByteArrayInputStream("overwrite".getBytes(StandardCharsets.UTF_8)), "overwrite.txt", MediaType.TEXT_PLAIN_TYPE));
        Response overwriteResp = target().path("/file").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken)
                .put(Entity.entity(overwriteMp, overwriteMp.getMediaType()));
        Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(overwriteResp.getStatus()));

        // Layer #6A: Forged delegatedForUserId -> 403 Forbidden
        Response forgedResp = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken)
                .post(Entity.form(new Form()
                        .param("documentId", docId)
                        .param("stepId", leaveStepId)
                        .param("transition", "APPROVED")
                        .param("delegatedForUserId", "wsd_out")));
        Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(forgedResp.getStatus()));

        // Layer #6B: Anti-chaining: wsd_del delegates ALL to wsd_del2; when wsd_del2 switches Act-As wsd_del,
        // wsd_del2 MUST NOT see wsd_mgr's WORKFLOW-delegated Leave route!
        JsonObject chainDel = target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken)
                .post(Entity.form(new Form()
                        .param("delegate_username", "wsd_del2")
                        .param("enabled", "true")
                        .param("scope", "ALL")), JsonObject.class);
        String chainDelId = chainDel.getString("id");
        Response actAsSwitch = target().path("/delegation/switch").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, del2Token)
                .post(Entity.form(new Form().param("principal_username", "wsd_del")));
        Assert.assertEquals(200, actAsSwitch.getStatus());
        String actAsCookie = actAsSwitch.getCookies().get(TokenBasedSecurityFilter.COOKIE_NAME).getValue();

        JsonObject chainedPending = target().path("/route/list")
                .queryParam("scope", "pending")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, actAsCookie)
                .get(JsonObject.class);
        Assert.assertEquals("Chained delegation inside Act-As session must return 0", 0, chainedPending.getInt("total"));
        Assert.assertEquals(404, target().path("/document/" + docId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, actAsCookie).get().getStatus());

        // Switching an ALL delegation to WORKFLOW immediately revokes its active Act-As token (401 DelegationExpired)!
        Assert.assertEquals(200, target().path("/delegation/" + chainDelId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken)
                .post(Entity.form(new Form()
                        .param("scope", "WORKFLOW")
                        .param("route_model_id", leaveModelId))).getStatus());
        Response revokedActAs = target().path("/user").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, actAsCookie).get();
        Assert.assertEquals(Status.UNAUTHORIZED, Status.fromStatusCode(revokedActAs.getStatus()));

        // === APPROVE STEP DIRECTLY (NO ACCOUNT SWITCH) ===
        String updatedRouteFormData = Json.createObjectBuilder().add("mgr_note", "approved_by_delegate").build().toString();
        JsonObject validateResp = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken)
                .post(Entity.form(new Form()
                        .param("documentId", docId)
                        .param("stepId", leaveStepId)
                        .param("transition", "APPROVED")
                        .param("comment", "Looks good")
                        .param("routeFormData", updatedRouteFormData)), JsonObject.class);
        // Step 2 ALSO targets wsd_mgr with skip_if_same_as_previous=true -> MUST NOT be skipped!
        Assert.assertTrue("Next step also targets wsd_mgr so delegate remains authorized for step 2", validateResp.getBoolean("readable"));
        Assert.assertEquals("Final Confirmation", validateResp.getJsonObject("route_step").getString("name"));
        String step2Id = validateResp.getJsonObject("route_step").getString("id");

        // Verify Step 1 recorded validator=wsd_del, delegated_for=wsd_mgr, updated mgr_note
        JsonObject detailAfterStep1 = target().path("/route/" + leaveRouteId + "/detail").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken)
                .get(JsonObject.class);
        JsonObject step1Json = detailAfterStep1.getJsonArray("steps").getJsonObject(0);
        Assert.assertEquals("wsd_del", step1Json.getString("validator_username"));
        Assert.assertEquals("wsd_mgr", step1Json.getString("delegated_for_username"));
        Assert.assertEquals("Looks good", step1Json.getString("comment"));

        // Approve Step 2 as well -> route finishes -> Layer #5: IMMEDIATE ACCESS REVOCATION!
        JsonObject validateStep2 = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken)
                .post(Entity.form(new Form()
                        .param("documentId", docId)
                        .param("stepId", step2Id)
                        .param("transition", "APPROVED")), JsonObject.class);
        Assert.assertFalse("After completing final delegated step, document must immediately become unreadable",
                validateStep2.getBoolean("readable"));

        Assert.assertEquals(404, target().path("/document/" + docId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken).get().getStatus());
        Assert.assertEquals(404, target().path("/file/list").queryParam("id", docId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken).get().getStatus());
        Assert.assertEquals(403, target().path("/file/" + fileV1Id + "/text").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken).get().getStatus());

        // Delegate can STILL see their reviewed route summary in scope=reviewed & /detail
        JsonObject reviewed = target().path("/route/list").queryParam("scope", "reviewed").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, reviewed.getInt("total"));
        Assert.assertEquals(200, target().path("/route/" + leaveRouteId + "/detail").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken).get().getStatus());

        // === GROUP STEP, SELF-WINS, REASSIGN, SOFT-DELETED MODEL & ACTIVATE_DELEGATION ===

        // Create Group Model: Step 1 targets wsd_mgr_grp (allow_reassign=true), Step 2 targets wsd_shared_grp (self-wins!)
        String grpSteps = Json.createArrayBuilder()
                .add(Json.createObjectBuilder()
                        .add("type", "APPROVE")
                        .add("name", "Mgr Group Step")
                        .add("allow_reassign", true)
                        .add("transitions", Json.createArrayBuilder()
                                .add(Json.createObjectBuilder().add("name", "APPROVED").add("actions", Json.createArrayBuilder()))
                                .add(Json.createObjectBuilder().add("name", "REJECTED").add("actions", Json.createArrayBuilder())))
                        .add("target", Json.createObjectBuilder().add("name", "wsd_mgr_grp").add("type", "GROUP")))
                .add(Json.createObjectBuilder()
                        .add("type", "APPROVE")
                        .add("name", "Shared Group Step")
                        .add("transitions", Json.createArrayBuilder()
                                .add(Json.createObjectBuilder().add("name", "APPROVED").add("actions", Json.createArrayBuilder()))
                                .add(Json.createObjectBuilder().add("name", "REJECTED").add("actions", Json.createArrayBuilder())))
                        .add("target", Json.createObjectBuilder().add("name", "wsd_shared_grp").add("type", "GROUP")))
                .build().toString();
        String grpModelId = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "WSD Group Flow").param("steps", grpSteps)), JsonObject.class)
                .getString("id");

        // Update wsd_mgr -> wsd_del delegation to cover grpModelId ONLY
        Assert.assertEquals(200, target().path("/delegation/" + wfDelId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken)
                .post(Entity.form(new Form()
                        .param("scope", "WORKFLOW")
                        .param("route_models_submitted", "true")
                        .param("route_model_id", grpModelId))).getStatus());

        // Start in-flight route using grpModelId, THEN soft-delete grpModelId!
        String grpDocId = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("title", "Group Workflow Doc").param("language", "eng")), JsonObject.class)
                .getString("id");
        JsonObject grpStarted = target().path("/route/start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("documentId", grpDocId)
                        .param("routeModelId", grpModelId)
                        .param("description", "Group flow test")), JsonObject.class);
        String grpStep1Id = grpStarted.getJsonObject("route_step").getString("id");

        // Soft-delete grpModelId -> delegation shows deleted=true & active_route_model_count=0,
        // yet in-flight route is STILL actionable by wsd_del!
        Assert.assertEquals(200, target().path("/routemodel/" + grpModelId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete().getStatus());

        JsonObject mgrDels = target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken).get(JsonObject.class);
        JsonObject outDel = mgrDels.getJsonArray("outgoing").getJsonObject(0);
        Assert.assertEquals(0, outDel.getInt("active_route_model_count"));
        Assert.assertTrue(outDel.getJsonArray("route_models").getJsonObject(0).getBoolean("deleted"));

        // Editing WORKFLOW delegation without adding a new active model must fail with 400
        Response editDeletedOnlyResp = target().path("/delegation/" + wfDelId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken)
                .post(Entity.form(new Form()
                        .param("scope", "WORKFLOW")
                        .param("route_models_submitted", "true")
                        .param("route_model_id", grpModelId)));
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(editDeletedOnlyResp.getStatus()));

        // Reassign Step 1 (wsd_mgr_grp) via delegate to wsd_out -> succeeds with delegated_for=wsd_mgr!
        JsonObject reassignResp = target().path("/route/step/" + grpStep1Id + "/reassign").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken)
                .post(Entity.form(new Form()
                        .param("targetType", "USER")
                        .param("targetName", "wsd_out")
                        .param("reason", "Delegating to specialist")), JsonObject.class);
        Assert.assertEquals("ok", reassignResp.getString("status"));
        JsonArray reassignLog = reassignResp.getJsonObject("step").getJsonArray("reassign_logs");
        Assert.assertEquals("wsd_del", reassignLog.getJsonObject(0).getString("by"));
        Assert.assertEquals("wsd_mgr", reassignLog.getJsonObject(0).getString("delegated_for"));

        // wsd_out approves Step 1 -> advances to Step 2 (wsd_shared_grp, where BOTH wsd_mgr AND wsd_del belong)
        String outToken = clientUtil.login("wsd_out");
        target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, outToken)
                .post(Entity.form(new Form().param("documentId", grpDocId).param("transition", "APPROVED")), JsonObject.class);

        // Self-Wins Priority: wsd_del sees Step 2 as SELF (is_delegated=false), NOT duplicated as delegated!
        JsonObject selfWinsList = target().path("/route/list").queryParam("scope", "pending").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delToken).get(JsonObject.class);
        Assert.assertEquals(1, selfWinsList.getInt("total"));
        Assert.assertEquals(1, selfWinsList.getInt("self_total"));
        Assert.assertEquals(0, selfWinsList.getInt("delegated_total"));
        Assert.assertFalse(selfWinsList.getJsonArray("items").getJsonObject(0).getBoolean("is_delegated"));

        // === ACTIVATE_DELEGATION SYNERGY (ALL + WORKFLOW ACTIVATED TOGETHER, PRESERVING SCOPE & MODELS) ===
        // Give wsd_mgr two disabled delegates: wsd_del (WORKFLOW -> leaveModelId) and wsd_del2 (ALL)
        Assert.assertEquals(200, target().path("/delegation/" + wfDelId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken)
                .post(Entity.form(new Form()
                        .param("enabled", "false")
                        .param("scope", "WORKFLOW")
                        .param("route_models_submitted", "true")
                        .param("route_model_id", leaveModelId))).getStatus());
        String mgrToDel2Id = target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken)
                .post(Entity.form(new Form()
                        .param("delegate_username", "wsd_del2")
                        .param("enabled", "false")
                        .param("scope", "ALL")), JsonObject.class).getString("id");

        String autoDelSteps = Json.createArrayBuilder()
                .add(Json.createObjectBuilder()
                        .add("type", "APPROVE")
                        .add("name", "HR Approval")
                        .add("transitions", Json.createArrayBuilder()
                                .add(Json.createObjectBuilder().add("name", "APPROVED").add("actions", Json.createArrayBuilder()))
                                .add(Json.createObjectBuilder().add("name", "REJECTED").add("actions", Json.createArrayBuilder())))
                        .add("target", Json.createObjectBuilder().add("name", "wsd_init").add("type", "USER")))
                .add(Json.createObjectBuilder()
                        .add("type", "ACTIVATE_DELEGATION")
                        .add("name", "Auto Activate Delegates")
                        .add("target", Json.createObjectBuilder().add("name", "INITIATOR").add("type", "INITIATOR"))
                        .add("delegation_config", Json.createObjectBuilder()
                                .add("date_range_field", "leave_period"))
                        .add("transitions", Json.createArrayBuilder()
                                .add(Json.createObjectBuilder().add("name", "ACTIVATED").add("actions", Json.createArrayBuilder()))))
                .build().toString();
        String autoDelFields = Json.createArrayBuilder()
                .add(Json.createObjectBuilder()
                        .add("key", "leave_period")
                        .add("label", "Leave Period")
                        .add("type", "DATE_RANGE")
                        .add("required", true))
                .build().toString();
        String autoDelModelId = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "WSD Auto Leave")
                        .param("steps", autoDelSteps)
                        .param("form_fields", autoDelFields)), JsonObject.class).getString("id");
        Assert.assertEquals(200, target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("source", autoDelModelId)
                        .param("perm", "READ")
                        .param("target", "wsd_mgr")
                        .param("type", "USER"))).getStatus());

        String leaveReqDocId = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken)
                .put(Entity.form(new Form().param("title", "Manager Leave Request").param("language", "eng")), JsonObject.class)
                .getString("id");
        String leavePeriodData = Json.createObjectBuilder()
                .add("leave_period", Json.createObjectBuilder()
                        .add("start", "2026-12-01")
                        .add("end", "2027-01-31"))
                .build().toString();
        target().path("/route/start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken)
                .post(Entity.form(new Form()
                        .param("documentId", leaveReqDocId)
                        .param("routeModelId", autoDelModelId)
                        .param("description", "Manager annual leave")
                        .param("formData", leavePeriodData)), JsonObject.class);

        // HR approves -> ACTIVATE_DELEGATION activates BOTH wsd_del (WORKFLOW) & wsd_del2 (ALL) while preserving scope & bound models!
        target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .post(Entity.form(new Form().param("documentId", leaveReqDocId).param("transition", "APPROVED")), JsonObject.class);

        JsonObject afterAuto = target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken).get(JsonObject.class);
        JsonArray outAfter = afterAuto.getJsonArray("outgoing");
        boolean wfActivatedPreserved = false;
        boolean allActivatedPreserved = false;
        for (int i = 0; i < outAfter.size(); i++) {
            JsonObject d = outAfter.getJsonObject(i);
            if (wfDelId.equals(d.getString("id"))) {
                Assert.assertTrue(d.getBoolean("enabled"));
                Assert.assertEquals("WORKFLOW", d.getString("scope"));
                Assert.assertEquals(1, d.getJsonArray("route_model_ids").size());
                Assert.assertEquals(leaveModelId, d.getJsonArray("route_model_ids").getString(0));
                wfActivatedPreserved = true;
            } else if (mgrToDel2Id.equals(d.getString("id"))) {
                Assert.assertTrue(d.getBoolean("enabled"));
                Assert.assertEquals("ALL", d.getString("scope"));
                allActivatedPreserved = true;
            }
        }
        Assert.assertTrue("WORKFLOW delegation must be activated with scope & models preserved", wfActivatedPreserved);
        Assert.assertTrue("ALL delegation must be activated alongside WORKFLOW delegation", allActivatedPreserved);
    }

    private String uploadTextFile(String token, String docId, String previousFileId, String fileName, String content) {
        FormDataMultiPart mp = new FormDataMultiPart();
        mp.field("id", docId);
        if (previousFileId != null) {
            mp.field("previousFileId", previousFileId);
        }
        mp.bodyPart(new StreamDataBodyPart("file",
                new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)), fileName, MediaType.TEXT_PLAIN_TYPE));
        JsonObject res = target().path("/file").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .put(Entity.entity(mp, mp.getMediaType()), JsonObject.class);
        Assert.assertEquals("ok", res.getString("status"));
        return res.getString("id");
    }
}

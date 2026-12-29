package com.sismics.docs.rest;

import com.sismics.util.filter.TokenBasedSecurityFilter;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Form;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import org.junit.Assert;
import org.junit.Test;

/**
 * Exhaustive integration tests for user delegation management, Act-As session switching,
 * immediate revocation, security guardrails, audit trail annotation, and workflow sign-off.
 */
public class TestDelegationResource extends BaseJerseyTest {

    @Test
    public void testDelegationLifecycleAndSecurity() {
        String adminToken = adminToken();

        // Create test users: alice, bob, carol
        clientUtil.createUser("del_alice");
        clientUtil.createUser("del_bob");
        clientUtil.createUser("del_carol");

        String aliceToken = clientUtil.login("del_alice");
        String bobToken = clientUtil.login("del_bob");
        String carolToken = clientUtil.login("del_carol");

        // 0. By default USER_DELEGATION_SELF_MANAGE is false -> standard user blocked (403 DelegationSelfManageDisabled)
        Response selfDisabledResp = target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .post(Entity.form(new Form().param("delegate_username", "del_bob")));
        Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(selfDisabledResp.getStatus()));
        Assert.assertEquals("DelegationSelfManageDisabled", selfDisabledResp.readEntity(JsonObject.class).getString("type"));

        // Enable USER_DELEGATION_SELF_MANAGE for self-management lifecycle tests
        Response enableSelfResp = target().path("/app/user_delegation_self_manage").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("enabled", "true")));
        Assert.assertEquals(Status.OK, Status.fromStatusCode(enableSelfResp.getStatus()));

        // 1. ADMIN cannot create delegation for self or assign admin/guest
        Response resp = target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("delegate_username", "del_bob")));
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(resp.getStatus()));
        Assert.assertEquals("DelegationNotAllowed", resp.readEntity(JsonObject.class).getString("type"));

        resp = target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .post(Entity.form(new Form().param("delegate_username", "admin")));
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(resp.getStatus()));
        Assert.assertEquals("DelegationNotAllowed", resp.readEntity(JsonObject.class).getString("type"));

        resp = target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .post(Entity.form(new Form().param("delegate_username", "guest")));
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(resp.getStatus()));
        Assert.assertEquals("DelegationNotAllowed", resp.readEntity(JsonObject.class).getString("type"));

        // Self-delegation blocked
        resp = target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .post(Entity.form(new Form().param("delegate_username", "del_alice")));
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(resp.getStatus()));
        Assert.assertEquals("DelegationNotAllowed", resp.readEntity(JsonObject.class).getString("type"));

        // Invalid time window: start_date >= end_date
        long now = System.currentTimeMillis();
        resp = target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .post(Entity.form(new Form()
                        .param("delegate_username", "del_bob")
                        .param("start_date", String.valueOf(now + 3600_000L))
                        .param("end_date", String.valueOf(now + 1800_000L))));
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(resp.getStatus()));
        Assert.assertEquals("ValidationError", resp.readEntity(JsonObject.class).getString("type"));

        // 2. Alice assigns Bob (always active: enabled=true, no dates)
        JsonObject created = target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .post(Entity.form(new Form()
                        .param("delegate_username", "del_bob")
                        .param("enabled", "true")
                        .param("note", "Annual leave")), JsonObject.class);
        String aliceToBobId = created.getString("id");
        Assert.assertEquals("ACTIVE", created.getString("status"));

        // Duplicate pair rejected
        resp = target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .post(Entity.form(new Form().param("delegate_username", "del_bob")));
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(resp.getStatus()));
        Assert.assertEquals("DelegationAlreadyExists", resp.readEntity(JsonObject.class).getString("type"));

        // 3. Bidirectional mutual delegation: Bob also assigns Alice (allowed!)
        JsonObject bobToAlice = target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                .post(Entity.form(new Form()
                        .param("delegate_username", "del_alice")
                        .param("enabled", "true")), JsonObject.class);
        Assert.assertEquals("ACTIVE", bobToAlice.getString("status"));

        // Also test future schedule (SCHEDULED) & past schedule (EXPIRED)
        JsonObject scheduled = target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .post(Entity.form(new Form()
                        .param("delegate_username", "del_carol")
                        .param("enabled", "true")
                        .param("start_date", String.valueOf(now + 3600_000L))
                        .param("end_date", String.valueOf(now + 7200_000L))), JsonObject.class);
        String aliceToCarolId = scheduled.getString("id");
        Assert.assertEquals("SCHEDULED", scheduled.getString("status"));

        // Carol should NOT see Alice in /delegation/available yet (future schedule)
        JsonObject carolAvail = target().path("/delegation/available").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, carolToken)
                .get(JsonObject.class);
        Assert.assertEquals(0, carolAvail.getJsonArray("delegations").size());

        // Bob SHOULD see Alice in /delegation/available
        JsonObject bobAvail = target().path("/delegation/available").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, bobAvail.getJsonArray("delegations").size());
        Assert.assertEquals("del_alice", bobAvail.getJsonArray("delegations").getJsonObject(0).getString("principal_username"));

        // 4. Bob switches into Alice's delegation session
        resp = target().path("/delegation/switch").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                .post(Entity.form(new Form().param("principal_username", "del_alice")));
        Assert.assertEquals(Status.OK, Status.fromStatusCode(resp.getStatus()));
        String bobAsAliceToken = resp.getCookies().get(TokenBasedSecurityFilter.COOKIE_NAME).getValue();
        Assert.assertNotNull(bobAsAliceToken);

        // GET /user while delegating reports Alice as principal + delegation metadata
        JsonObject userInfo = target().path("/user").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobAsAliceToken)
                .get(JsonObject.class);
        Assert.assertEquals("del_alice", userInfo.getString("username"));
        Assert.assertTrue(userInfo.getBoolean("is_delegating"));
        Assert.assertEquals("del_bob", userInfo.getJsonObject("delegate_actor").getString("username"));

        // 5. Chain delegation blocked (Bob-as-Alice cannot switch to Bob or anyone else)
        resp = target().path("/delegation/switch").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobAsAliceToken)
                .post(Entity.form(new Form().param("principal_username", "del_bob")));
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(resp.getStatus()));
        Assert.assertEquals("AlreadyDelegating", resp.readEntity(JsonObject.class).getString("type"));

        // 6. Security redlines: high-sensitivity endpoints return 403 DelegationActionForbidden
        resp = target().path("/user").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobAsAliceToken)
                .post(Entity.form(new Form().param("email", "hacked@docs.com")));
        Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(resp.getStatus()));
        Assert.assertEquals("DelegationActionForbidden", resp.readEntity(JsonObject.class).getString("type"));

        resp = target().path("/user/enable_totp").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobAsAliceToken)
                .post(Entity.form(new Form()));
        Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(resp.getStatus()));
        Assert.assertEquals("DelegationActionForbidden", resp.readEntity(JsonObject.class).getString("type"));

        resp = target().path("/user/session").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobAsAliceToken)
                .get();
        Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(resp.getStatus()));
        Assert.assertEquals("DelegationActionForbidden", resp.readEntity(JsonObject.class).getString("type"));

        resp = target().path("/apikey").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobAsAliceToken)
                .get();
        Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(resp.getStatus()));
        Assert.assertEquals("DelegationActionForbidden", resp.readEntity(JsonObject.class).getString("type"));

        resp = target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobAsAliceToken)
                .post(Entity.form(new Form().param("delegate_username", "del_carol")));
        Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(resp.getStatus()));
        Assert.assertEquals("DelegationActionForbidden", resp.readEntity(JsonObject.class).getString("type"));

        // 7. Full business permissions work & AuditLog records [Delegate: del_bob -> del_alice]
        JsonObject docJson = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobAsAliceToken)
                .put(Entity.form(new Form()
                        .param("title", "Delegated Document")
                        .param("language", "eng")), JsonObject.class);
        String docId = docJson.getString("id");
        Assert.assertNotNull(docId);

        JsonObject auditJson = target().path("/auditlog").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .get(JsonObject.class);
        boolean foundDelegateLog = false;
        for (int i = 0; i < auditJson.getJsonArray("logs").size(); i++) {
            JsonObject log = auditJson.getJsonArray("logs").getJsonObject(i);
            if (log.containsKey("message") && !log.isNull("message")
                    && log.getString("message").contains("[Delegate: del_bob -> del_alice]")) {
                foundDelegateLog = true;
                break;
            }
        }
        Assert.assertTrue("Audit log should contain [Delegate: del_bob -> del_alice]", foundDelegateLog);

        // 8. Revert back to Bob
        resp = target().path("/delegation/revert").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobAsAliceToken)
                .post(Entity.form(new Form()));
        Assert.assertEquals(Status.OK, Status.fromStatusCode(resp.getStatus()));
        String revertedBobToken = resp.getCookies().get(TokenBasedSecurityFilter.COOKIE_NAME).getValue();
        JsonObject revertedUser = target().path("/user").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, revertedBobToken)
                .get(JsonObject.class);
        Assert.assertEquals("del_bob", revertedUser.getString("username"));
        Assert.assertFalse(revertedUser.getBoolean("is_delegating"));

        // 9. Immediate revocation when Alice disables delegation switch
        resp = target().path("/delegation/switch").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, revertedBobToken)
                .post(Entity.form(new Form().param("principal_username", "del_alice")));
        Assert.assertEquals(Status.OK, Status.fromStatusCode(resp.getStatus()));
        String bobAsAliceToken2 = resp.getCookies().get(TokenBasedSecurityFilter.COOKIE_NAME).getValue();

        // Alice toggles enabled=false
        JsonObject updated = target().path("/delegation/" + aliceToBobId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .post(Entity.form(new Form().param("enabled", "false")), JsonObject.class);
        Assert.assertEquals("DISABLED", updated.getString("status"));

        // Next request with bobAsAliceToken2 must fail immediately with 401 DelegationExpired
        // and emit a Secure + HttpOnly clearing cookie (CodeQL CWE-614)
        resp = target().path("/document/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobAsAliceToken2)
                .get();
        Assert.assertEquals(Status.UNAUTHORIZED, Status.fromStatusCode(resp.getStatus()));
        String setCookieHeader = resp.getHeaderString("Set-Cookie");
        Assert.assertNotNull("Expected Set-Cookie header clearing auth_token", setCookieHeader);
        Assert.assertTrue("Revocation cookie must set Secure flag", setCookieHeader.toLowerCase().contains("secure"));
        Assert.assertTrue("Revocation cookie must set HttpOnly flag", setCookieHeader.toLowerCase().contains("httponly"));
        Assert.assertEquals("DelegationExpired", resp.readEntity(JsonObject.class).getString("type"));

        // Subsequent request still carrying the revoked cookie (e.g. plain HTTP LAN where Secure cookie is ignored)
        // must NOT loop on 401 DelegationExpired because the token row was already deleted from DB
        Response afterRevokeUserResp = target().path("/user").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobAsAliceToken2)
                .get();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(afterRevokeUserResp.getStatus()));
        Assert.assertTrue(afterRevokeUserResp.readEntity(JsonObject.class).getBoolean("anonymous"));

        // Also test live time-expiry check in TokenBasedSecurityFilter (without explicit token deletion)
        // Re-enable Alice -> Bob with an end_date 2 seconds in the future, switch, wait for expiry, verify 401 DelegationExpired
        long soonEnd = System.currentTimeMillis() + 1500L;
        target().path("/delegation/" + aliceToBobId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .post(Entity.form(new Form()
                        .param("enabled", "true")
                        .param("start_date", "")
                        .param("end_date", String.valueOf(soonEnd))), JsonObject.class);
        resp = target().path("/delegation/switch").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, revertedBobToken)
                .post(Entity.form(new Form().param("principal_username", "del_alice")));
        Assert.assertEquals(Status.OK, Status.fromStatusCode(resp.getStatus()));
        String expiringToken = resp.getCookies().get(TokenBasedSecurityFilter.COOKIE_NAME).getValue();

        try {
            Thread.sleep(1700L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        resp = target().path("/user").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, expiringToken)
                .get();
        Assert.assertEquals(Status.UNAUTHORIZED, Status.fromStatusCode(resp.getStatus()));
        Assert.assertEquals("DelegationExpired", resp.readEntity(JsonObject.class).getString("type"));

        // 10. ADMIN can manage delegations for Alice (e.g. view & delete Carol's scheduled delegation)
        JsonObject adminList = target().path("/delegation/user/del_alice").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals(2, adminList.getJsonArray("delegations").size());

        resp = target().path("/delegation/" + aliceToCarolId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(resp.getStatus()));
    }

    @Test
    public void testDelegationWorkflowSignOffAndLimit() {
        String adminToken = adminToken();

        clientUtil.createUser("wf_del_a");
        clientUtil.createUser("wf_del_b");

        String aToken = clientUtil.login("wf_del_a");
        String bToken = clientUtil.login("wf_del_b");

        // Ensure self-manage enabled for this test
        target().path("/app/user_delegation_self_manage").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("enabled", "true")));

        // A delegates to B
        target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aToken)
                .post(Entity.form(new Form()
                        .param("delegate_username", "wf_del_b")
                        .param("enabled", "true")), JsonObject.class);

        // Create a 2-step route model: Step 1 -> wf_del_a, Step 2 -> wf_del_a (with skip_if_same_as_previous=true)
        String stepsJson = "["
                + "{\"type\":\"VALIDATE\",\"name\":\"Step 1\",\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}],\"target\":{\"name\":\"wf_del_a\",\"type\":\"USER\"}},"
                + "{\"type\":\"VALIDATE\",\"name\":\"Step 2\",\"skip_if_same_as_previous\":true,\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}],\"target\":{\"name\":\"wf_del_a\",\"type\":\"USER\"}}"
                + "]";
        JsonObject rmJson = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "Delegation Signoff Route")
                        .param("steps", stepsJson)), JsonObject.class);
        String routeModelId = rmJson.getString("id");

        // Admin creates a document and starts the route
        JsonObject docJson = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("title", "Workflow Delegation Test Doc")
                        .param("language", "eng")), JsonObject.class);
        String docId = docJson.getString("id");

        target().path("/route/start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", routeModelId)
                        .param("documentId", docId)
                        .param("description", "Delegation signoff test")), JsonObject.class);

        // B switches into A's delegation session
        Response switchResp = target().path("/delegation/switch").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bToken)
                .post(Entity.form(new Form().param("principal_username", "wf_del_a")));
        Assert.assertEquals(Status.OK, Status.fromStatusCode(switchResp.getStatus()));
        String bAsAToken = switchResp.getCookies().get(TokenBasedSecurityFilter.COOKIE_NAME).getValue();

        // B (as A) validates Step 1 with a clean comment
        JsonObject validateResp = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bAsAToken)
                .post(Entity.form(new Form()
                        .param("documentId", docId)
                        .param("transition", "VALIDATED")
                        .param("comment", "Approved cleanly")), JsonObject.class);
        Assert.assertNotNull(validateResp);

        // Inspect route steps
        JsonObject routeList = target().path("/route").queryParam("documentId", docId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        JsonArray steps = routeList.getJsonArray("routes").getJsonObject(0).getJsonArray("steps");
        Assert.assertEquals(2, steps.size());

        JsonObject step1 = steps.getJsonObject(0);
        Assert.assertEquals("VALIDATED", step1.getString("transition"));
        Assert.assertEquals("wf_del_b", step1.getString("validator_username"));
        Assert.assertEquals("wf_del_a", step1.getString("delegated_for_username"));
        // Comment must remain clean (no "[代理 ...]" prefix polluted into RTP_COMMENT_C)
        Assert.assertEquals("Approved cleanly", step1.getString("comment"));

        // Step 2 must NOT have been auto-skipped by skip_if_same_as_previous because Step 1 was delegated
        JsonObject step2 = steps.getJsonObject(1);
        Assert.assertTrue("Step 2 should still be pending (not auto-skipped)",
                !step2.containsKey("transition") || step2.isNull("transition"));

        // Verify 10-delegate cap
        for (int i = 1; i <= 9; i++) {
            String u = "wf_del_cap_" + i;
            clientUtil.createUser(u);
            JsonObject c = target().path("/delegation").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aToken)
                    .post(Entity.form(new Form()
                            .param("delegate_username", u)
                            .param("enabled", "true")), JsonObject.class);
            Assert.assertNotNull(c.getString("id"));
        }
        clientUtil.createUser("wf_del_cap_10");
        Response capResp = target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aToken)
                .post(Entity.form(new Form()
                        .param("delegate_username", "wf_del_cap_10")
                        .param("enabled", "true")));
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(capResp.getStatus()));
        Assert.assertEquals("DelegationLimitReached", capResp.readEntity(JsonObject.class).getString("type"));
    }

    @Test
    public void testImpersonationBatchAndAdminOverview() {
        String adminToken = adminToken();

        clientUtil.createUser("imp_a");
        clientUtil.createUser("imp_b");
        clientUtil.createUser("imp_c");
        clientUtil.createUser("imp_d");
        String bToken = clientUtil.login("imp_b");

        // Explicitly disable self-manage to verify ADMIN (direct + impersonating) is NEVER blocked by the toggle!
        target().path("/app/user_delegation_self_manage").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("enabled", "false")));

        // 1. Admin impersonates imp_a
        Response impResp = target().path("/user/imp_a/impersonate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()));
        Assert.assertEquals(Status.OK, Status.fromStatusCode(impResp.getStatus()));
        String impAToken = impResp.getCookies().get(TokenBasedSecurityFilter.COOKIE_NAME).getValue();
        Assert.assertNotNull(impAToken);

        // 2. While impersonating imp_a, admin CAN batch-create multiple delegates for imp_a
        Form batchForm = new Form()
                .param("delegate_username", "imp_b")
                .param("delegate_username", "imp_c")
                .param("enabled", "true")
                .param("note", "Configured during impersonation");
        JsonObject batchRes = target().path("/delegation/batch").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, impAToken)
                .post(Entity.form(batchForm), JsonObject.class);
        Assert.assertEquals(2, batchRes.getInt("created_count"));
        Assert.assertEquals(0, batchRes.getInt("skipped_count"));
        String firstId = batchRes.getJsonArray("ids").getString(0);

        // Duplicate + new in batchCreate skips duplicates cleanly
        Form dupBatchForm = new Form()
                .param("delegate_username", "imp_b")
                .param("delegate_username", "imp_d")
                .param("enabled", "true");
        JsonObject dupBatchRes = target().path("/delegation/batch").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, impAToken)
                .post(Entity.form(dupBatchForm), JsonObject.class);
        Assert.assertEquals(1, dupBatchRes.getInt("created_count"));
        Assert.assertEquals(1, dupBatchRes.getInt("skipped_count"));

        // While impersonating imp_a, admin CAN update & delete imp_a's delegation
        JsonObject upd = target().path("/delegation/" + firstId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, impAToken)
                .post(Entity.form(new Form().param("note", "Updated during impersonation")), JsonObject.class);
        Assert.assertEquals("ACTIVE", upd.getString("status"));

        // While impersonating imp_a, cannot spoof principal_username to another user (403)
        Response spoofResp = target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, impAToken)
                .post(Entity.form(new Form()
                        .param("principal_username", "imp_b")
                        .param("delegate_username", "imp_c")));
        Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(spoofResp.getStatus()));

        // While impersonating imp_a, stacking delegation switch is STILL blocked (400 AlreadyImpersonating)
        target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("principal_username", "imp_b")
                        .param("delegate_username", "imp_a")
                        .param("enabled", "true")), JsonObject.class);
        Response stackResp = target().path("/delegation/switch").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, impAToken)
                .post(Entity.form(new Form().param("principal_username", "imp_b")));
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(stackResp.getStatus()));
        Assert.assertEquals("AlreadyImpersonating", stackResp.readEntity(JsonObject.class).getString("type"));

        // 3. Verify all-or-nothing 10-delegate cap on batchCreate
        for (int i = 1; i <= 6; i++) {
            String u = "imp_fill_" + i;
            clientUtil.createUser(u);
            target().path("/delegation").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, impAToken)
                    .post(Entity.form(new Form().param("delegate_username", u).param("enabled", "true")), JsonObject.class);
        }
        // imp_a now has 9 delegates (imp_b, imp_c, imp_d + 6 fills); trying to batch-add 2 must fail all-or-nothing
        clientUtil.createUser("imp_over_1");
        clientUtil.createUser("imp_over_2");
        Response overResp = target().path("/delegation/batch").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, impAToken)
                .post(Entity.form(new Form()
                        .param("delegate_username", "imp_over_1")
                        .param("delegate_username", "imp_over_2")
                        .param("enabled", "true")));
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(overResp.getStatus()));
        Assert.assertEquals("DelegationLimitReached", overResp.readEntity(JsonObject.class).getString("type"));

        // Confirm neither imp_over_1 nor imp_over_2 was created (still 9 delegates)
        JsonObject impAList = target().path("/delegation/user/imp_a").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals(9, impAList.getJsonArray("delegations").size());

        // 4. ADMIN global overview + batch DISABLE (immediate 401 revocation) + PURGE_EXPIRED + DELETE
        // Let imp_b switch into imp_a first
        Response sw = target().path("/delegation/switch").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bToken)
                .post(Entity.form(new Form().param("principal_username", "imp_a")));
        Assert.assertEquals(Status.OK, Status.fromStatusCode(sw.getStatus()));
        String bAsAToken = sw.getCookies().get(TokenBasedSecurityFilter.COOKIE_NAME).getValue();

        // Capture existing expired count before creating a new expired row
        JsonObject beforeAdmin = target().path("/delegation/admin/all").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        int beforeExpired = beforeAdmin.getInt("expired_count");

        // Create 1 expired delegation (enabled=true, end_date in the past)
        long pastEnd = System.currentTimeMillis() - 60_000L;
        JsonObject expCreated = target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("principal_username", "imp_a")
                        .param("delegate_username", "imp_over_1")
                        .param("enabled", "true")
                        .param("end_date", String.valueOf(pastEnd))), JsonObject.class);
        Assert.assertEquals("EXPIRED", expCreated.getString("status"));

        // GET /delegation/admin/all
        JsonObject allAdmin = target().path("/delegation/admin/all").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertTrue(allAdmin.getJsonArray("delegations").size() >= 11);
        Assert.assertEquals(beforeExpired + 1, allAdmin.getInt("expired_count"));

        // Batch DISABLE firstId (imp_a -> imp_b) -> bAsAToken immediately returns 401 DelegationExpired
        JsonObject disableRes = target().path("/delegation/admin/batch").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("action", "DISABLE").param("id", firstId)), JsonObject.class);
        Assert.assertEquals(1, disableRes.getInt("affected_count"));

        Response revokedCheck = target().path("/document/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bAsAToken)
                .get();
        Assert.assertEquals(Status.UNAUTHORIZED, Status.fromStatusCode(revokedCheck.getStatus()));
        Assert.assertEquals("DelegationExpired", revokedCheck.readEntity(JsonObject.class).getString("type"));

        // PURGE_EXPIRED deletes ONLY EXPIRED rows (leaves DISABLED firstId intact)
        JsonObject purgeRes = target().path("/delegation/admin/batch").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("action", "PURGE_EXPIRED")), JsonObject.class);
        Assert.assertEquals(beforeExpired + 1, purgeRes.getInt("affected_count"));

        JsonObject afterPurge = target().path("/delegation/admin/all").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals(0, afterPurge.getInt("expired_count"));

        // Batch DELETE firstId
        JsonObject delRes = target().path("/delegation/admin/batch").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("action", "DELETE").param("id", firstId)), JsonObject.class);
        Assert.assertEquals(1, delRes.getInt("affected_count"));
    }

    @Test
    public void testWorkflowActivateDelegationStep() {
        String adminToken = adminToken();

        // Ensure USER_DELEGATION_SELF_MANAGE is FALSE — system workflow step must STILL activate pre-configured delegates
        Response toggleResp = target().path("/app/user_delegation_self_manage").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("enabled", "false")));
        Assert.assertEquals(Status.OK, Status.fromStatusCode(toggleResp.getStatus()));

        // Create test accounts
        clientUtil.createUser("autodel_emp1"); // has 2 pre-configured delegates (1 disabled, 1 permanent)
        clientUtil.createUser("autodel_emp2"); // has 0 delegates
        clientUtil.createUser("autodel_mgr");  // approver
        clientUtil.createUser("autodel_dep1"); // pre-configured delegate 1
        clientUtil.createUser("autodel_dep2"); // pre-configured delegate 2
        clientUtil.createUser("autodel_stranger"); // NOT in emp1's pre-configured delegates

        String emp1Token = clientUtil.login("autodel_emp1");
        String emp2Token = clientUtil.login("autodel_emp2");
        String mgrToken = clientUtil.login("autodel_mgr");

        // Admin pre-configures delegates for autodel_emp1:
        // - autodel_dep1: disabled (enabled=false)
        // - autodel_dep2: enabled, permanent (no start/end dates)
        target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("principal_username", "autodel_emp1")
                        .param("delegate_username", "autodel_dep1")
                        .param("enabled", "false")), JsonObject.class);
        target().path("/delegation").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("principal_username", "autodel_emp1")
                        .param("delegate_username", "autodel_dep2")
                        .param("enabled", "true")), JsonObject.class);

        String dateFormFieldsJson = "["
                + "{\"key\":\"leave_period\",\"label\":\"Leave Period\",\"type\":\"DATE_RANGE\",\"required\":true},"
                + "{\"key\":\"deputy\",\"label\":\"Deputy\",\"type\":\"USER_PICKER\",\"required\":false}"
                + "]";

        // 1a. Guardrail: ACTIVATE_DELEGATION cannot be placed at Step 1 (no prior APPROVE/VALIDATE)
        String badStep1Json = "["
                + "{\"type\":\"ACTIVATE_DELEGATION\",\"name\":\"Auto Del\",\"target\":{\"type\":\"INITIATOR\",\"name\":\"INITIATOR\"},"
                + "\"delegation_config\":{\"date_range_field\":\"leave_period\"},\"transitions\":[{\"name\":\"ACTIVATED\",\"actions\":[]}]}"
                + "]";
        Response bad1 = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "Bad Step1 AutoDel")
                        .param("form_fields", dateFormFieldsJson)
                        .param("steps", badStep1Json)));
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(bad1.getStatus()));
        Assert.assertEquals("ValidationError", bad1.readEntity(JsonObject.class).getString("type"));

        // 1b. Guardrail: ACTIVATE_DELEGATION requires a valid DATE_RANGE/DATETIME_RANGE field
        String badNoFieldJson = "["
                + "{\"type\":\"APPROVE\",\"name\":\"Mgr Approve\",\"allow_reject\":true,\"target\":{\"type\":\"USER\",\"name\":\"autodel_mgr\"},"
                + "\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}]},"
                + "{\"type\":\"ACTIVATE_DELEGATION\",\"name\":\"Auto Del\",\"target\":{\"type\":\"INITIATOR\",\"name\":\"INITIATOR\"},"
                + "\"delegation_config\":{\"date_range_field\":\"non_existent\"},\"transitions\":[{\"name\":\"ACTIVATED\",\"actions\":[]}]}"
                + "]";
        Response bad2 = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "Bad Field AutoDel")
                        .param("form_fields", dateFormFieldsJson)
                        .param("steps", badNoFieldJson)));
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(bad2.getStatus()));
        Assert.assertEquals("ValidationError", bad2.readEntity(JsonObject.class).getString("type"));

        // 2. All-delegates mode + DATE_RANGE (00:00:00 ~ 23:59:59) + subsequent NOTIFY step
        String allModeStepsJson = "["
                + "{\"type\":\"APPROVE\",\"name\":\"Mgr Approve\",\"allow_reject\":true,\"target\":{\"type\":\"USER\",\"name\":\"autodel_mgr\"},"
                + "\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}]},"
                + "{\"type\":\"ACTIVATE_DELEGATION\",\"name\":\"Auto Activate All\",\"target\":{\"type\":\"INITIATOR\",\"name\":\"INITIATOR\"},"
                + "\"delegation_config\":{\"date_range_field\":\"leave_period\"},\"transitions\":[{\"name\":\"ACTIVATED\",\"actions\":[]}]},"
                + "{\"type\":\"NOTIFY\",\"name\":\"Notify Deputy\",\"target\":{\"type\":\"USER\",\"name\":\"autodel_dep1\"},"
                + "\"transitions\":[{\"name\":\"NOTIFIED\",\"actions\":[]}]}"
                + "]";
        JsonObject allModel = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "Leave AutoDel All")
                        .param("form_fields", dateFormFieldsJson)
                        .param("steps", allModeStepsJson)), JsonObject.class);
        String allModelId = allModel.getString("id");

        // Grant READ ACL on allModelId to emp1 & emp2
        target().path("/acl").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("source", allModelId).param("perm", "READ").param("target", "autodel_emp1").param("type", "USER")), JsonObject.class);
        target().path("/acl").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("source", allModelId).param("perm", "READ").param("target", "autodel_emp2").param("type", "USER")), JsonObject.class);

        // emp1 submits leave request (2027-01-10 ~ 2027-01-12)
        JsonObject startAll = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, emp1Token)
                .post(Entity.form(new Form()
                        .param("routeModelId", allModelId)
                        .param("title", "Emp1 Annual Leave")
                        .param("formData", "{\"leave_period\":{\"start\":\"2027-01-10\",\"end\":\"2027-01-12\"}}")), JsonObject.class);
        String doc1Id = startAll.getString("document_id");

        // Manager approves Step 1 -> Step 2 (ACTIVATE_DELEGATION) auto-runs -> Step 3 (NOTIFY) auto-runs -> COMPLETED
        target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken)
                .post(Entity.form(new Form()
                        .param("documentId", doc1Id)
                        .param("transition", "APPROVED")
                        .param("comment", "Have a good vacation")), JsonObject.class);

        String route1Id = target().path("/route").queryParam("documentId", doc1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class).getJsonArray("routes").getJsonObject(0).getString("id");
        JsonObject detail1 = target().path("/route/" + route1Id + "/detail").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals("COMPLETED", detail1.getString("status"));
        JsonArray steps1 = detail1.getJsonArray("steps");
        Assert.assertEquals(3, steps1.size());
        Assert.assertEquals("ACTIVATED", steps1.getJsonObject(1).getString("transition"));
        String comment1 = steps1.getJsonObject(1).getString("comment");
        Assert.assertTrue("Expected structured activated comment, got: " + comment1,
                comment1.startsWith("AUTO_DELEGATION_ACTIVATED|") && comment1.contains("2027-01-10 00:00 ~ 2027-01-12 23:59"));
        Assert.assertEquals("NOTIFIED", steps1.getJsonObject(2).getString("transition"));

        // Verify BOTH autodel_dep1 (previously disabled) and autodel_dep2 (previously permanent) now have enabled=true and overwritten start/end dates
        JsonObject emp1Dels = target().path("/delegation/user/autodel_emp1").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        JsonArray emp1DelArr = emp1Dels.getJsonArray("delegations");
        Assert.assertEquals(2, emp1DelArr.size());
        for (int i = 0; i < emp1DelArr.size(); i++) {
            JsonObject d = emp1DelArr.getJsonObject(i);
            Assert.assertTrue("Delegate should be enabled", d.getBoolean("enabled"));
            Assert.assertFalse("start_date should be set", d.isNull("start_date"));
            Assert.assertFalse("end_date should be set", d.isNull("end_date"));
            Assert.assertTrue(d.getJsonNumber("end_date").longValue() > d.getJsonNumber("start_date").longValue());
        }

        // 3. Zero-delegate initiator (autodel_emp2) -> Step 2 auto-SKIPPED with AUTO_DELEGATION_SKIPPED_NO_DELEGATE & workflow completes
        JsonObject startNoDel = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, emp2Token)
                .post(Entity.form(new Form()
                        .param("routeModelId", allModelId)
                        .param("title", "Emp2 Leave Without Delegate")
                        .param("formData", "{\"leave_period\":{\"start\":\"2027-02-01\",\"end\":\"2027-02-02\"}}")), JsonObject.class);
        target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken)
                .post(Entity.form(new Form()
                        .param("documentId", startNoDel.getString("document_id"))
                        .param("transition", "APPROVED")
                        .param("comment", "OK")), JsonObject.class);
        String noDelRouteId = target().path("/route").queryParam("documentId", startNoDel.getString("document_id")).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class).getJsonArray("routes").getJsonObject(0).getString("id");
        JsonObject detailNoDel = target().path("/route/" + noDelRouteId + "/detail").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals("COMPLETED", detailNoDel.getString("status"));
        Assert.assertEquals("SKIPPED", detailNoDel.getJsonArray("steps").getJsonObject(1).getString("transition"));
        Assert.assertEquals("AUTO_DELEGATION_SKIPPED_NO_DELEGATE",
                detailNoDel.getJsonArray("steps").getJsonObject(1).getString("comment"));

        // 4. Optional USER_PICKER mode + DATETIME_RANGE:
        //    (a) Picked user IS in pre-configured delegates -> ONLY that user updated
        //    (b) Picked user is NOT in pre-configured delegates -> SKIPPED (AUTO_DELEGATION_SKIPPED_NOT_LISTED|autodel_stranger) and NO row created
        String dtFormFieldsJson = "["
                + "{\"key\":\"leave_period\",\"label\":\"Leave Period\",\"type\":\"DATETIME_RANGE\",\"required\":true},"
                + "{\"key\":\"deputy\",\"label\":\"Deputy\",\"type\":\"USER_PICKER\",\"required\":false}"
                + "]";
        String pickerStepsJson = "["
                + "{\"type\":\"APPROVE\",\"name\":\"Mgr Approve\",\"allow_reject\":true,\"target\":{\"type\":\"USER\",\"name\":\"autodel_mgr\"},"
                + "\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}]},"
                + "{\"type\":\"ACTIVATE_DELEGATION\",\"name\":\"Auto Activate Picked\",\"target\":{\"type\":\"INITIATOR\",\"name\":\"INITIATOR\"},"
                + "\"delegation_config\":{\"date_range_field\":\"leave_period\",\"delegate_user_field\":\"deputy\"},"
                + "\"transitions\":[{\"name\":\"ACTIVATED\",\"actions\":[]}]}"
                + "]";
        JsonObject pickerModel = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "Leave AutoDel Picker")
                        .param("form_fields", dtFormFieldsJson)
                        .param("steps", pickerStepsJson)), JsonObject.class);
        String pickerModelId = pickerModel.getString("id");
        target().path("/acl").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("source", pickerModelId).param("perm", "READ").param("target", "autodel_emp1").param("type", "USER")), JsonObject.class);

        // 4a. Pick autodel_dep1 only
        JsonObject startHit = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, emp1Token)
                .post(Entity.form(new Form()
                        .param("routeModelId", pickerModelId)
                        .param("title", "Emp1 Half-Day Leave Picked Dep1")
                        .param("formData", "{\"leave_period\":{\"start\":\"2027-03-15T09:00\",\"end\":\"2027-03-15T13:30\"},\"deputy\":\"autodel_dep1\"}")), JsonObject.class);
        target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken)
                .post(Entity.form(new Form()
                        .param("documentId", startHit.getString("document_id"))
                        .param("transition", "APPROVED")
                        .param("comment", "Approved")), JsonObject.class);
        String hitRouteId = target().path("/route").queryParam("documentId", startHit.getString("document_id")).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class).getJsonArray("routes").getJsonObject(0).getString("id");
        JsonObject detailHit = target().path("/route/" + hitRouteId + "/detail").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals("COMPLETED", detailHit.getString("status"));
        Assert.assertEquals("ACTIVATED", detailHit.getJsonArray("steps").getJsonObject(1).getString("transition"));
        Assert.assertEquals("AUTO_DELEGATION_ACTIVATED|autodel_dep1|2027-03-15 09:00 ~ 2027-03-15 13:30",
                detailHit.getJsonArray("steps").getJsonObject(1).getString("comment"));

        // 4b. Pick autodel_stranger (NOT pre-configured) -> SKIPPED, never auto-created
        JsonObject startMiss = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, emp1Token)
                .post(Entity.form(new Form()
                        .param("routeModelId", pickerModelId)
                        .param("title", "Emp1 Leave Picked Unlisted")
                        .param("formData", "{\"leave_period\":{\"start\":\"2027-04-01T08:30\",\"end\":\"2027-04-01T17:30\"},\"deputy\":\"autodel_stranger\"}")), JsonObject.class);
        target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken)
                .post(Entity.form(new Form()
                        .param("documentId", startMiss.getString("document_id"))
                        .param("transition", "APPROVED")
                        .param("comment", "Approved")), JsonObject.class);
        String missRouteId = target().path("/route").queryParam("documentId", startMiss.getString("document_id")).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class).getJsonArray("routes").getJsonObject(0).getString("id");
        JsonObject detailMiss = target().path("/route/" + missRouteId + "/detail").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals("COMPLETED", detailMiss.getString("status"));
        Assert.assertEquals("SKIPPED", detailMiss.getJsonArray("steps").getJsonObject(1).getString("transition"));
        Assert.assertEquals("AUTO_DELEGATION_SKIPPED_NOT_LISTED|autodel_stranger",
                detailMiss.getJsonArray("steps").getJsonObject(1).getString("comment"));

        // Confirm autodel_emp1 STILL has only 2 delegates (stranger was NOT created)
        JsonObject emp1DelsAfter = target().path("/delegation/user/autodel_emp1").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals(2, emp1DelsAfter.getJsonArray("delegations").size());

        // 5. Built-in leave-request (zh_TW) template loads via /routemodel/builtin/preview and includes ACTIVATE_DELEGATION step
        JsonObject builtinPreview = target().path("/routemodel/builtin/preview").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("folder", "leave-request")
                        .param("locale", "zh_TW")), JsonObject.class);
        JsonObject wfObj = builtinPreview.getJsonObject("workflow");
        JsonArray tplSteps = wfObj.getJsonArray("steps");
        boolean foundAutoDel = false;
        for (int i = 0; i < tplSteps.size(); i++) {
            JsonObject st = tplSteps.getJsonObject(i);
            if ("ACTIVATE_DELEGATION".equals(st.getString("type"))) {
                foundAutoDel = true;
                Assert.assertTrue("ACTIVATE_DELEGATION must not be at index 0", i > 0);
                JsonObject cfg = st.getJsonObject("delegation_config");
                Assert.assertEquals("leave_period", cfg.getString("date_range_field"));
                Assert.assertEquals("deputy", cfg.getString("delegate_user_field"));
            }
        }
        Assert.assertTrue("Built-in leave-request zh_TW template must showcase ACTIVATE_DELEGATION step", foundAutoDel);

        // Ensure HR group referenced by leave-request template exists in test DB (ignore if already seeded)
        target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "HR")));

        // Save built-in template directly into RouteModelResource to confirm it passes full backend validation
        JsonObject savedBuiltin = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", wfObj.getString("name") + " TestImport")
                        .param("category", wfObj.getString("category", ""))
                        .param("form_fields", wfObj.getJsonArray("form_fields").toString())
                        .param("steps", tplSteps.toString())), JsonObject.class);
        Assert.assertNotNull(savedBuiltin.getString("id"));
    }
}

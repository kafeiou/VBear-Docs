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
        resp = target().path("/document/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobAsAliceToken2)
                .get();
        Assert.assertEquals(Status.UNAUTHORIZED, Status.fromStatusCode(resp.getStatus()));
        Assert.assertEquals("DelegationExpired", resp.readEntity(JsonObject.class).getString("type"));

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
}

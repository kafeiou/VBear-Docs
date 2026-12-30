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

import java.util.HashMap;
import java.util.Map;

/**
 * Integration tests for intranet CIDR allowlist unauthenticated access to
 * {@code GET /api/route/pending_count}, X-Forwarded-For anti-spoofing,
 * admin configuration guardrails, and deduplicated active delegation counts.
 */
public class TestPendingCountIntranet extends BaseJerseyTest {

    @Test
    public void testIntranetCidrGuardrailsAndDelegatedPendingCount() {
        String adminToken = adminToken();

        // Create users & shared group
        clientUtil.createUser("pc_delegate");
        clientUtil.createUser("pc_boss1");
        clientUtil.createUser("pc_boss2");
        clientUtil.createUser("pc_boss_expired");
        clientUtil.createUser("pc_boss_disabled");
        clientUtil.createUser("pc_initiator");

        String delegateToken = clientUtil.login("pc_delegate");

        // Create shared group containing both pc_delegate and pc_boss1
        target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "pc_shared_grp")), JsonObject.class);
        target().path("/group/pc_shared_grp").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "pc_delegate")), JsonObject.class);
        target().path("/group/pc_shared_grp").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "pc_boss1")), JsonObject.class);

        try {
            // 1. Non-admin cannot read or write intranet pending_count config
            Response nonAdminGet = target().path("/app/config_pending_count_intranet").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delegateToken)
                    .get();
            Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(nonAdminGet.getStatus()));

            Response nonAdminPost = target().path("/app/config_pending_count_intranet").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delegateToken)
                    .post(Entity.form(new Form().param("enabled", "true").param("cidrs", "127.0.0.1/32")));
            Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(nonAdminPost.getStatus()));

            // 2. Default state: disabled -> unauthenticated pending_count is 403 even from loopback
            Response defaultUnauth = target().path("/route/pending_count")
                    .queryParam("username", "pc_delegate")
                    .request()
                    .get();
            Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(defaultUnauth.getStatus()));

            // 3. Config validation guardrails: wildcard /0, invalid CIDR, enabled with empty CIDRs
            Response wildcardV4 = target().path("/app/config_pending_count_intranet").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form().param("enabled", "true").param("cidrs", "0.0.0.0/0")));
            Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(wildcardV4.getStatus()));

            Response wildcardV6 = target().path("/app/config_pending_count_intranet").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form().param("enabled", "true").param("cidrs", "::/0")));
            Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(wildcardV6.getStatus()));

            Response emptyEnabled = target().path("/app/config_pending_count_intranet").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form().param("enabled", "true").param("cidrs", "  ")));
            Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(emptyEnabled.getStatus()));

            Response badSyntax = target().path("/app/config_pending_count_intranet").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form().param("enabled", "true").param("cidrs", "not-an-ip.local")));
            Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(badSyntax.getStatus()));

            // 4. Enable with non-loopback CIDR (10.99.0.0/16) -> local loopback 127.0.0.1 MUST be rejected
            //    even when spoofing X-Forwarded-For: 10.99.0.5!
            JsonObject nonLoopCfg = target().path("/app/config_pending_count_intranet").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form()
                            .param("enabled", "true")
                            .param("cidrs", "10.99.0.0/16")), JsonObject.class);
            Assert.assertTrue(nonLoopCfg.getBoolean("enabled"));
            Assert.assertEquals("10.99.0.0/16", nonLoopCfg.getString("cidrs"));

            Response spoofedXff = target().path("/route/pending_count")
                    .queryParam("username", "pc_delegate")
                    .request()
                    .header("X-Forwarded-For", "10.99.0.5")
                    .get();
            Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(spoofedXff.getStatus()));

            // 5. Enable loopback CIDR (127.0.0.1/32, ::1/128) -> unauthenticated allowed
            JsonObject loopCfg = target().path("/app/config_pending_count_intranet").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form()
                            .param("enabled", "true")
                            .param("cidrs", "127.0.0.1/32, ::1/128")), JsonObject.class);
            Assert.assertTrue(loopCfg.getBoolean("enabled"));

            // GET /api/app reflects public boolean flag
            JsonObject appInfo = target().path("/app").request().get(JsonObject.class);
            Assert.assertTrue(appInfo.getBoolean("pending_count_intranet_enabled"));

            // Unauthenticated missing username/email -> 400
            Response missingUser = target().path("/route/pending_count").request().get();
            Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(missingUser.getStatus()));

            // Unauthenticated unknown user -> 404
            Response unknownUser = target().path("/route/pending_count")
                    .queryParam("username", "no_such_emp_999")
                    .request()
                    .get();
            Assert.assertEquals(Status.NOT_FOUND, Status.fromStatusCode(unknownUser.getStatus()));

            // 6. Set up delegations for pc_delegate:
            //    - pc_boss1 -> pc_delegate (ACTIVE)
            //    - pc_boss2 -> pc_delegate (ACTIVE)
            //    - pc_boss_expired -> pc_delegate (EXPIRED)
            //    - pc_boss_disabled -> pc_delegate (DISABLED toggle)
            target().path("/delegation").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form()
                            .param("principal_username", "pc_boss1")
                            .param("delegate_username", "pc_delegate")
                            .param("enabled", "true")), JsonObject.class);
            target().path("/delegation").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form()
                            .param("principal_username", "pc_boss2")
                            .param("delegate_username", "pc_delegate")
                            .param("enabled", "true")), JsonObject.class);
            long pastEnd = System.currentTimeMillis() - 60_000L;
            target().path("/delegation").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form()
                            .param("principal_username", "pc_boss_expired")
                            .param("delegate_username", "pc_delegate")
                            .param("enabled", "true")
                            .param("end_date", String.valueOf(pastEnd))), JsonObject.class);
            target().path("/delegation").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form()
                            .param("principal_username", "pc_boss_disabled")
                            .param("delegate_username", "pc_delegate")
                            .param("enabled", "false")), JsonObject.class);

            // Create 6 simple 1-step workflows targeting different actors/groups
            String mSelf = createSingleStepRouteModel(adminToken, "PC Self", "USER", "pc_delegate");
            String mSharedGrp = createSingleStepRouteModel(adminToken, "PC Shared Group", "GROUP", "pc_shared_grp");
            String mBoss1 = createSingleStepRouteModel(adminToken, "PC Boss1", "USER", "pc_boss1");
            String mBoss2 = createSingleStepRouteModel(adminToken, "PC Boss2", "USER", "pc_boss2");
            String mExpired = createSingleStepRouteModel(adminToken, "PC BossExpired", "USER", "pc_boss_expired");
            String mDisabled = createSingleStepRouteModel(adminToken, "PC BossDisabled", "USER", "pc_boss_disabled");

            // Start 1 workflow per model as admin (or initiator)
            startQuickRoute(adminToken, mSelf, "R1 Self Direct");
            startQuickRoute(adminToken, mSharedGrp, "R2 Shared Group (Delegate + Boss1)");
            startQuickRoute(adminToken, mBoss1, "R3 Boss1 Direct");
            startQuickRoute(adminToken, mBoss2, "R4 Boss2 Direct");
            startQuickRoute(adminToken, mExpired, "R5 Expired Delegation Boss");
            startQuickRoute(adminToken, mDisabled, "R6 Disabled Delegation Boss");

            // 7. Unauthenticated intranet query for pc_delegate:
            //    - email MUST be omitted
            //    - self pending_count = 2 (R1 + R2)
            //    - delegations: pc_boss1 = 1 (R3 only, R2 deduplicated!), pc_boss2 = 1 (R4); expired/disabled excluded
            //    - delegated_pending_count = 2, total_pending_count = 4
            JsonObject unauthRes = target().path("/route/pending_count")
                    .queryParam("username", "pc_delegate")
                    .request()
                    .get(JsonObject.class);
            Assert.assertEquals("pc_delegate", unauthRes.getString("username"));
            Assert.assertFalse("Unauthenticated response must omit email", unauthRes.containsKey("email"));
            Assert.assertEquals(2, unauthRes.getInt("pending_count"));
            Assert.assertEquals(2, unauthRes.getInt("delegated_pending_count"));
            Assert.assertEquals(4, unauthRes.getInt("total_pending_count"));

            JsonArray dels = unauthRes.getJsonArray("delegations");
            Assert.assertEquals(2, dels.size());
            Map<String, Integer> delMap = new HashMap<>();
            for (int i = 0; i < dels.size(); i++) {
                JsonObject d = dels.getJsonObject(i);
                delMap.put(d.getString("username"), d.getInt("pending_count"));
            }
            Assert.assertEquals(Integer.valueOf(1), delMap.get("pc_boss1"));
            Assert.assertEquals(Integer.valueOf(1), delMap.get("pc_boss2"));
            Assert.assertFalse(delMap.containsKey("pc_boss_expired"));
            Assert.assertFalse(delMap.containsKey("pc_boss_disabled"));

            // 8. Authenticated self query STILL includes email and identical counts
            JsonObject authSelf = target().path("/route/pending_count").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delegateToken)
                    .get(JsonObject.class);
            Assert.assertTrue("Authenticated response keeps email", authSelf.containsKey("email"));
            Assert.assertEquals(2, authSelf.getInt("pending_count"));
            Assert.assertEquals(2, authSelf.getInt("delegated_pending_count"));
            Assert.assertEquals(4, authSelf.getInt("total_pending_count"));

            // Authenticated non-admin querying another user still returns 403
            Response authOtherForbidden = target().path("/route/pending_count")
                    .queryParam("username", "pc_boss1")
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, delegateToken)
                    .get();
            Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(authOtherForbidden.getStatus()));

            // Authenticated ADMIN querying pc_delegate returns 200 with email
            JsonObject adminQuery = target().path("/route/pending_count")
                    .queryParam("username", "pc_delegate")
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .get(JsonObject.class);
            Assert.assertTrue(adminQuery.containsKey("email"));
            Assert.assertEquals(4, adminQuery.getInt("total_pending_count"));
        } finally {
            // Reset intranet toggle back to disabled
            target().path("/app/config_pending_count_intranet").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form().param("enabled", "false").param("cidrs", "")));
        }
    }

    private String createSingleStepRouteModel(String adminToken, String name, String targetType, String targetName) {
        String stepsJson = "[{\"type\":\"APPROVE\",\"name\":\"Step 1\",\"allow_reject\":true,"
                + "\"target\":{\"type\":\"" + targetType + "\",\"name\":\"" + targetName + "\"},"
                + "\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}]}]";
        JsonObject created = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", name)
                        .param("steps", stepsJson)), JsonObject.class);
        return created.getString("id");
    }

    private void startQuickRoute(String token, String routeModelId, String title) {
        target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .post(Entity.form(new Form()
                        .param("routeModelId", routeModelId)
                        .param("title", title)
                        .param("description", "Pending count integration test")), JsonObject.class);
    }
}

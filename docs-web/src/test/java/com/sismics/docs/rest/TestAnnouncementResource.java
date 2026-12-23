package com.sismics.docs.rest;

import com.sismics.docs.core.service.SystemRestoreState;
import com.sismics.util.filter.TokenBasedSecurityFilter;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Form;
import jakarta.ws.rs.core.NewCookie;
import jakarta.ws.rs.core.Response;
import org.junit.Assert;
import org.junit.Test;

/**
 * Integration tests for AnnouncementResource (public login banner, active banner,
 * department manager sub-tree permissions, impersonation read-only guardrail, and maintenance mode).
 */
public class TestAnnouncementResource extends BaseJerseyTest {

    @Test
    public void testAnnouncementLifecyclePermissionsAndGuardrails() throws Exception {
        String adminToken = adminToken();

        // Create users
        clientUtil.createUser("ann_div_mgr");
        clientUtil.createUser("ann_team_user");
        clientUtil.createUser("ann_fin_user");
        String divMgrToken = clientUtil.login("ann_div_mgr");
        String teamUserToken = clientUtil.login("ann_team_user");
        String finUserToken = clientUtil.login("ann_fin_user");

        // Create org hierarchy: Division (L3, managed by ann_div_mgr) -> Dept (L2) -> Section (L1, member=ann_team_user); Finance (L2, member=ann_fin_user)
        target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "AnnDivision")
                        .param("org_level", "3")
                        .param("manager_username", "ann_div_mgr")), JsonObject.class);

        target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "AnnDept")
                        .param("parent", "AnnDivision")
                        .param("org_level", "2")), JsonObject.class);

        target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "AnnSection")
                        .param("parent", "AnnDept")
                        .param("org_level", "1")), JsonObject.class);

        target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "AnnFinance")
                        .param("org_level", "2")), JsonObject.class);

        // Add members
        target().path("/group/AnnSection").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "ann_team_user")), JsonObject.class);
        target().path("/group/AnnFinance").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "ann_fin_user")), JsonObject.class);

        // Fetch group IDs from /group?sort_column=1
        JsonObject groupsResp = target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        String deptId = null;
        String financeId = null;
        for (int i = 0; i < groupsResp.getJsonArray("groups").size(); i++) {
            JsonObject g = groupsResp.getJsonArray("groups").getJsonObject(i);
            if ("AnnDept".equals(g.getString("name"))) deptId = g.getString("id");
            if ("AnnFinance".equals(g.getString("name"))) financeId = g.getString("id");
        }
        Assert.assertNotNull(deptId);
        Assert.assertNotNull(financeId);

        // 1. ADMIN publishes ALL + show_on_login=true (INFO)
        JsonObject allAnn = target().path("/announcement").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("title", "Scheduled Maintenance")
                        .param("content", "System **backup** at 22:00")
                        .param("level", "INFO")
                        .param("scope", "ALL")
                        .param("show_on_login", "true")), JsonObject.class);
        String allAnnId = allAnn.getString("id");
        Assert.assertNotNull(allAnnId);

        // 2. ADMIN cannot set show_on_login=true on GROUPS scope (400)
        Response badGroupLogin = target().path("/announcement").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("title", "Bad")
                        .param("content", "Body")
                        .param("level", "INFO")
                        .param("scope", "GROUPS")
                        .param("group_ids", deptId)
                        .param("show_on_login", "true")));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), badGroupLogin.getStatus());

        // 3. Invalid schedule end_date < start_date (400)
        Response badSchedule = target().path("/announcement").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("title", "Bad Schedule")
                        .param("content", "Body")
                        .param("scope", "ALL")
                        .param("start_date", String.valueOf(System.currentTimeMillis() + 100000L))
                        .param("end_date", String.valueOf(System.currentTimeMillis() - 100000L))));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), badSchedule.getStatus());

        // 4. Department manager can manage AnnDivision + AnnDept + AnnSection (NOT AnnFinance), can_publish_all=false
        JsonObject mgrManage = target().path("/announcement/manage").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, divMgrToken)
                .get(JsonObject.class);
        Assert.assertFalse(mgrManage.getBoolean("can_publish_all"));
        Assert.assertEquals(3, mgrManage.getJsonArray("manageable_groups").size());

        // 5. Department manager publishes URGENT announcement targeting child AnnDept
        JsonObject deptAnn = target().path("/announcement").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, divMgrToken)
                .post(Entity.form(new Form()
                        .param("title", "R&D Urgent Notice")
                        .param("content", "Please update **VPN** before Friday")
                        .param("level", "URGENT")
                        .param("scope", "GROUPS")
                        .param("group_ids", deptId)), JsonObject.class);
        String deptAnnId = deptAnn.getString("id");
        Assert.assertNotNull(deptAnnId);

        // 6. Department manager guardrails: ALL -> 403, show_on_login -> 403, Finance -> 403, edit ADMIN ann -> 403
        Assert.assertEquals(403, target().path("/announcement").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, divMgrToken)
                .post(Entity.form(new Form()
                        .param("title", "Forbidden All")
                        .param("content", "Body")
                        .param("scope", "ALL"))).getStatus());

        Assert.assertEquals(403, target().path("/announcement").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, divMgrToken)
                .post(Entity.form(new Form()
                        .param("title", "Forbidden Login")
                        .param("content", "Body")
                        .param("scope", "GROUPS")
                        .param("group_ids", deptId)
                        .param("show_on_login", "true"))).getStatus());

        Assert.assertEquals(403, target().path("/announcement").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, divMgrToken)
                .post(Entity.form(new Form()
                        .param("title", "Forbidden Finance")
                        .param("content", "Body")
                        .param("scope", "GROUPS")
                        .param("group_ids", financeId))).getStatus());

        Assert.assertEquals(403, target().path("/announcement/" + allAnnId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, divMgrToken)
                .put(Entity.form(new Form().param("title", "Hijack"))).getStatus());

        Assert.assertEquals(403, target().path("/announcement/" + allAnnId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, divMgrToken)
                .delete().getStatus());

        // 7. Regular non-manager user cannot access /announcement/manage (403)
        Assert.assertEquals(403, target().path("/announcement/manage").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, teamUserToken)
                .get().getStatus());

        // 8. Anonymous /announcement/public ONLY contains ALL + show_on_login=true (never group announcement!)
        JsonObject pub = target().path("/announcement/public").request().get(JsonObject.class);
        JsonArray pubArr = pub.getJsonArray("announcements");
        Assert.assertEquals(1, pubArr.size());
        Assert.assertEquals(allAnnId, pubArr.getJsonObject(0).getString("id"));

        // 9. Team member (in AnnSection L1) sees URGENT AnnDept first, then INFO ALL
        JsonObject teamActive = target().path("/announcement/active").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, teamUserToken)
                .get(JsonObject.class);
        JsonArray teamArr = teamActive.getJsonArray("announcements");
        Assert.assertEquals(2, teamArr.size());
        Assert.assertEquals(deptAnnId, teamArr.getJsonObject(0).getString("id"));
        Assert.assertEquals(allAnnId, teamArr.getJsonObject(1).getString("id"));

        // 10. Finance outsider only sees ALL announcement
        JsonObject finActive = target().path("/announcement/active").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, finUserToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, finActive.getJsonArray("announcements").size());
        Assert.assertEquals(allAnnId, finActive.getJsonArray("announcements").getJsonObject(0).getString("id"));

        // 11. Impersonation read-only guardrail: ADMIN impersonating ann_team_user can read /active but CANNOT dismiss (403)
        Response impResp = target().path("/user/ann_team_user/impersonate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()));
        Assert.assertEquals(200, impResp.getStatus());
        NewCookie impCookie = impResp.getCookies().get(TokenBasedSecurityFilter.COOKIE_NAME);
        Assert.assertNotNull(impCookie);
        String impToken = impCookie.getValue();

        // Can read active announcements
        JsonObject impActive = target().path("/announcement/active").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, impToken)
                .get(JsonObject.class);
        Assert.assertEquals(2, impActive.getJsonArray("announcements").size());

        // Dismiss is blocked with 403 ImpersonationActionForbidden
        Response impDismiss = target().path("/announcement/" + deptAnnId + "/dismiss").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, impToken)
                .post(Entity.form(new Form()));
        Assert.assertEquals(403, impDismiss.getStatus());
        Assert.assertEquals("ImpersonationActionForbidden", impDismiss.readEntity(JsonObject.class).getString("type"));

        // Revert impersonation
        target().path("/user/impersonate/revert").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, impToken)
                .post(Entity.form(new Form()));

        // 12. Real user dismisses deptAnn -> removed from /active, still in /history with dismissed=true
        Response dismissResp = target().path("/announcement/" + deptAnnId + "/dismiss").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, teamUserToken)
                .post(Entity.form(new Form()));
        Assert.assertEquals(200, dismissResp.getStatus());

        JsonObject teamActiveAfter = target().path("/announcement/active").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, teamUserToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, teamActiveAfter.getJsonArray("announcements").size());
        Assert.assertEquals(allAnnId, teamActiveAfter.getJsonArray("announcements").getJsonObject(0).getString("id"));

        JsonObject history = target().path("/announcement/history").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, teamUserToken)
                .get(JsonObject.class);
        Assert.assertEquals(2, history.getInt("total"));

        // 13. Maintenance mode (backup & restore): /announcement/public returns 200 {"announcements":[]} without error
        Assert.assertTrue(SystemRestoreState.beginBackup());
        try {
            Response pubDuringBackup = target().path("/announcement/public").request().get();
            Assert.assertEquals(200, pubDuringBackup.getStatus());
            Assert.assertEquals(0, pubDuringBackup.readEntity(JsonObject.class).getJsonArray("announcements").size());
        } finally {
            SystemRestoreState.endBackup();
        }
        Assert.assertTrue(SystemRestoreState.beginRestore("dummy-token"));
        try {
            Response pubDuringRestore = target().path("/announcement/public").request().get();
            Assert.assertEquals(200, pubDuringRestore.getStatus());
            Assert.assertEquals(0, pubDuringRestore.readEntity(JsonObject.class).getJsonArray("announcements").size());
        } finally {
            SystemRestoreState.endRestore(false);
        }
    }
}

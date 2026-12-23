package com.sismics.docs.rest;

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
 * Integration tests for NotificationResource, upgraded in-app-first NotifyResource,
 * centralized /app/config_notification, and impersonation read-only guardrails.
 */
public class TestNotificationAndNotifyResource extends BaseJerseyTest {

    @Test
    public void testNotificationConfigInAppFirstNotifyAndGuardrails() throws Exception {
        String adminToken = adminToken();

        // 1. Default centralized notification config (both Email toggles FALSE, retention 90 days)
        JsonObject cfg = target().path("/app/config_notification").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertFalse(cfg.getBoolean("workflow_email_enabled"));
        Assert.assertFalse(cfg.getBoolean("item_notify_email_enabled"));
        Assert.assertEquals(90, cfg.getInt("notification_retention_days"));

        // Invalid negative retention days rejected with 400
        Response badRetention = target().path("/app/config_notification").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("notification_retention_days", "-5")));
        Assert.assertEquals(400, badRetention.getStatus());

        // Create sender, authorized recipient (NO email needed!), and unauthorized user
        clientUtil.createUser("ntf_sender");
        clientUtil.createUser("ntf_recipient");
        clientUtil.createUser("ntf_unauth");
        String senderToken = clientUtil.login("ntf_sender");
        String recipientToken = clientUtil.login("ntf_recipient");
        String unauthToken = clientUtil.login("ntf_unauth");

        // Non-admin cannot access /app/config_notification (403)
        Assert.assertEquals(403, target().path("/app/config_notification").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, senderToken)
                .get().getStatus());

        // Sender creates a document and shares READ ACL with ntf_recipient
        JsonObject doc = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, senderToken)
                .put(Entity.form(new Form()
                        .param("title", "Q4 Financial Report")
                        .param("language", "eng")), JsonObject.class);
        String docId = doc.getString("id");

        target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, senderToken)
                .put(Entity.form(new Form()
                        .param("source", docId)
                        .param("perm", "READ")
                        .param("target", "ntf_recipient")
                        .param("type", "USER")), JsonObject.class);

        // 2. GET /notify/authorized returns item_notify_email_enabled=false
        JsonObject authInfo = target().path("/notify/authorized")
                .queryParam("type", "DOCUMENT")
                .queryParam("id", docId)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, senderToken)
                .get(JsonObject.class);
        Assert.assertFalse(authInfo.getBoolean("item_notify_email_enabled"));

        // 3. Passing also_send_email=true while ITEM_NOTIFY_EMAIL_ENABLED=false returns 400 ItemNotifyEmailDisabled
        Response disabledEmail = target().path("/notify/send").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, senderToken)
                .post(Entity.form(new Form()
                        .param("type", "DOCUMENT")
                        .param("id", docId)
                        .param("targets", "[{\"type\":\"USER\",\"name\":\"ntf_recipient\"}]")
                        .param("also_send_email", "true")));
        Assert.assertEquals(400, disabledEmail.getStatus());
        Assert.assertEquals("ItemNotifyEmailDisabled", disabledEmail.readEntity(JsonObject.class).getString("type"));

        // 4. Unauthorized user target is rejected (400 RecipientsUnauthorized)
        Response unauthTarget = target().path("/notify/send").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, senderToken)
                .post(Entity.form(new Form()
                        .param("type", "DOCUMENT")
                        .param("id", docId)
                        .param("targets", "[{\"type\":\"USER\",\"name\":\"ntf_unauth\"}]")));
        Assert.assertEquals(400, unauthTarget.getStatus());
        Assert.assertEquals("RecipientsUnauthorized", unauthTarget.readEntity(JsonObject.class).getString("type"));

        // 5. Group target is rejected (400 GroupNotifyNotAllowed)
        Response groupTarget = target().path("/notify/send").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, senderToken)
                .post(Entity.form(new Form()
                        .param("type", "DOCUMENT")
                        .param("id", docId)
                        .param("targets", "[{\"type\":\"GROUP\",\"name\":\"common\"}]")));
        Assert.assertEquals(400, groupTarget.getStatus());

        // 6. Send in-app notification WITHOUT SMTP configured -> 200 OK!
        JsonObject sendRes = target().path("/notify/send").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, senderToken)
                .post(Entity.form(new Form()
                        .param("type", "DOCUMENT")
                        .param("id", docId)
                        .param("targets", "[{\"type\":\"USER\",\"name\":\"ntf_recipient\"}]")
                        .param("message", "Please review Q4 numbers")), JsonObject.class);
        Assert.assertEquals(1, sendRes.getInt("notified_count"));
        Assert.assertEquals(0, sendRes.getInt("emailed_count"));

        // 7. Recipient immediately sees unread_count=1 in /notification/summary & /notification/list
        JsonObject summary = target().path("/notification/summary").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, recipientToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, summary.getInt("unread_count"));

        JsonObject list = target().path("/notification/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, recipientToken)
                .get(JsonObject.class);
        JsonArray items = list.getJsonArray("notifications");
        Assert.assertEquals(1, items.size());
        JsonObject ntf = items.getJsonObject(0);
        String ntfId = ntf.getString("id");
        Assert.assertEquals("DOCUMENT_NOTIFY", ntf.getString("type"));
        Assert.assertEquals("Q4 Financial Report", ntf.getString("title"));
        Assert.assertEquals("Please review Q4 numbers", ntf.getString("message"));
        Assert.assertEquals(docId, ntf.getString("target_id"));
        Assert.assertFalse(ntf.getBoolean("read"));

        // 8. Cross-user isolation: unauth user cannot mark read or delete recipient's notification (400)
        Assert.assertEquals(400, target().path("/notification/" + ntfId + "/read").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, unauthToken)
                .post(Entity.form(new Form())).getStatus());
        Assert.assertEquals(400, target().path("/notification/" + ntfId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, unauthToken)
                .delete().getStatus());

        // 9. Impersonation read-only guardrail: ADMIN impersonating ntf_recipient can read list, CANNOT mark read/delete/send (403)
        Response impResp = target().path("/user/ntf_recipient/impersonate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()));
        Assert.assertEquals(200, impResp.getStatus());
        NewCookie impCookie = impResp.getCookies().get(TokenBasedSecurityFilter.COOKIE_NAME);
        String impToken = impCookie.getValue();

        JsonObject impList = target().path("/notification/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, impToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, impList.getInt("unread_count"));

        Response impMarkRead = target().path("/notification/" + ntfId + "/read").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, impToken)
                .post(Entity.form(new Form()));
        Assert.assertEquals(403, impMarkRead.getStatus());
        Assert.assertEquals("ImpersonationActionForbidden", impMarkRead.readEntity(JsonObject.class).getString("type"));

        Response impReadAll = target().path("/notification/read_all").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, impToken)
                .post(Entity.form(new Form()));
        Assert.assertEquals(403, impReadAll.getStatus());

        Response impSend = target().path("/notify/send").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, impToken)
                .post(Entity.form(new Form()
                        .param("type", "DOCUMENT")
                        .param("id", docId)
                        .param("targets", "[{\"type\":\"USER\",\"name\":\"ntf_sender\"}]")));
        Assert.assertEquals(403, impSend.getStatus());

        target().path("/user/impersonate/revert").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, impToken)
                .post(Entity.form(new Form()));

        // 10. Real recipient marks notification read -> unread_count=0, then clears read notifications
        JsonObject readRes = target().path("/notification/" + ntfId + "/read").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, recipientToken)
                .post(Entity.form(new Form()), JsonObject.class);
        Assert.assertEquals(0, readRes.getInt("unread_count"));

        JsonObject delReadRes = target().path("/notification/read").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, recipientToken)
                .delete(JsonObject.class);
        Assert.assertEquals(1, delReadRes.getInt("deleted"));

        JsonObject listAfter = target().path("/notification/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, recipientToken)
                .get(JsonObject.class);
        Assert.assertEquals(0, listAfter.getInt("total"));
    }
}

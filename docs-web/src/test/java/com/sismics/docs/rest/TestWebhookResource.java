package com.sismics.docs.rest;

import com.sismics.docs.core.service.WebhookDeliveryService;
import com.sismics.docs.rest.resource.ThirdPartyWebhookResource;
import com.sismics.util.filter.TokenBasedSecurityFilter;
import com.sun.net.httpserver.HttpServer;
import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Form;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.junit.Assert;
import org.junit.Test;

import java.io.StringReader;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * End-to-end tests for Workflow Webhook Callbacks, SSRF guardrails, HMAC-SHA256 signatures,
 * external_ref echoing, delivery monitoring pagination, and manual retry.
 */
public class TestWebhookResource extends BaseJerseyTest {
    private static class CapturedWebhook {
        String event;
        String deliveryId;
        String timestamp;
        String signature;
        String body;
    }

    @Test
    public void testWebhookResource() {
        String adminToken = adminToken();
        clientUtil.createUser("webhook1");
        String webhook1Token = clientUtil.login("webhook1");

        JsonObject json = target().path("/webhook")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        JsonArray webhooks = json.getJsonArray("webhooks");
        Assert.assertEquals(0, webhooks.size());

        target().path("/webhook").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("event", "DOCUMENT_CREATED")
                        .param("url", "http://localhost:" + getPort() + "/docs/thirdpartywebhook")), JsonObject.class);

        json = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, webhook1Token)
                .put(Entity.form(new Form()
                        .param("title", "Webhook document 1")
                        .param("language", "eng")
                        .param("create_date", Long.toString(new java.util.Date().getTime()))), JsonObject.class);
        String document1Id = json.getString("id");

        JsonObject payload = ThirdPartyWebhookResource.getLastPayload();
        Assert.assertEquals("DOCUMENT_CREATED", payload.getString("event"));
        Assert.assertEquals(document1Id, payload.getString("id"));

        json = target().path("/webhook")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        webhooks = json.getJsonArray("webhooks");
        Assert.assertEquals(1, webhooks.size());
        String webhookId = webhooks.getJsonObject(0).getString("id");

        target().path("/webhook/" + webhookId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete(JsonObject.class);

        json = target().path("/webhook")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals(0, json.getJsonArray("webhooks").size());

        target().path("/user/webhook1").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete();
    }

    @Test
    public void testWebhookLifecycleAndSecurity() throws Exception {
        String adminToken = adminToken();
        clientUtil.createUser("wh_user1");
        String userToken = clientUtil.login("wh_user1");

        String stepsJson = "[{\"type\":\"VALIDATE\",\"name\":\"Manager Check\","
                + "\"target\":{\"type\":\"USER\",\"name\":\"admin\"},"
                + "\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}]}]";

        // 1. SSRF Guardrail: Cloud metadata URL is always blocked
        Response metaResp = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "Blocked Metadata WF")
                        .param("steps", stepsJson)
                        .param("webhook_url", "http://169.254.169.254/latest/meta-data")));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), metaResp.getStatus());

        // 2. SSRF Guardrail: Loopback URL is blocked by default when webhook_allow_loopback=false
        Response loopBlocked = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "Blocked Loopback WF")
                        .param("steps", stepsJson)
                        .param("webhook_url", "http://127.0.0.1:19999/hook")));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), loopBlocked.getStatus());

        // 3. Non-admin cannot toggle webhook_allow_loopback or view webhook deliveries
        Response nonAdminCfg = target().path("/app/config_webhook").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .post(Entity.form(new Form().param("allow_loopback", "true")));
        Assert.assertEquals(Response.Status.FORBIDDEN.getStatusCode(), nonAdminCfg.getStatus());

        Response nonAdminList = target().path("/webhook/deliveries").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get();
        Assert.assertEquals(Response.Status.FORBIDDEN.getStatusCode(), nonAdminList.getStatus());

        // 4. Admin enables loopback webhooks for testing
        JsonObject cfgResp = target().path("/app/config_webhook").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("allow_loopback", "true")), JsonObject.class);
        Assert.assertTrue(cfgResp.getBoolean("webhook_allow_loopback"));

        // 5. Start embedded local HTTP receiver on ephemeral port
        List<CapturedWebhook> captured = new CopyOnWriteArrayList<>();
        CountDownLatch completionLatch = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        String secret = "whsec_unit_test_secret_2026";
        server.createContext("/hook", exchange -> {
            CapturedWebhook cw = new CapturedWebhook();
            cw.event = exchange.getRequestHeaders().getFirst("X-VBear-Event");
            cw.deliveryId = exchange.getRequestHeaders().getFirst("X-VBear-Delivery");
            cw.timestamp = exchange.getRequestHeaders().getFirst("X-VBear-Timestamp");
            cw.signature = exchange.getRequestHeaders().getFirst("X-VBear-Signature");
            cw.body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            captured.add(cw);
            if ("ROUTE_COMPLETED".equals(cw.event)) {
                completionLatch.countDown();
            }
            byte[] ok = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, ok.length);
            exchange.getResponseBody().write(ok);
            exchange.close();
        });
        server.start();

        try {
            String hookUrl = "http://127.0.0.1:" + port + "/hook";

            // 6. Create workflow model with webhook config
            JsonObject created = target().path("/routemodel").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .put(Entity.form(new Form()
                            .param("name", "Webhook Demo Flow")
                            .param("category", "ERP")
                            .param("steps", stepsJson)
                            .param("api_enabled", "true")
                            .param("api_slug", "webhook-demo")
                            .param("webhook_url", hookUrl)
                            .param("webhook_secret", secret)
                            .param("webhook_events", "ROUTE_COMPLETED,ROUTE_REJECTED,ROUTE_CANCELLED")
                            .param("webhook_api_only", "false")), JsonObject.class);
            String modelId = created.getString("id");

            // 7. Verify export JSON never leaks webhook_secret
            String exported = target().path("/routemodel/" + modelId + "/export").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .get(String.class);
            Assert.assertFalse("Exported JSON must never contain webhook_secret", exported.contains(secret));

            // 8. Test Webhook endpoint
            JsonObject testResp = target().path("/routemodel/" + modelId + "/webhook/test").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form()), JsonObject.class);
            Assert.assertEquals("SUCCESS", testResp.getString("status"));
            Assert.assertEquals(200, testResp.getInt("http_status"));
            Assert.assertFalse(captured.isEmpty());
            CapturedWebhook testHook = captured.get(0);
            Assert.assertEquals("WEBHOOK_TEST", testHook.event);
            Assert.assertEquals(
                    WebhookDeliveryService.computeSignature(secret, testHook.timestamp, testHook.body),
                    testHook.signature);

            // 9. Trigger workflow via external API with external_ref
            String triggerPayload = "{\"title\":\"ERP Order Approval\",\"description\":\"Auto order\",\"external_ref\":\"PO-2026-8888\"}";
            JsonObject trigResp = target().path("/route/trigger/webhook-demo").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.entity(triggerPayload, MediaType.APPLICATION_JSON), JsonObject.class);
            String routeId = trigResp.getString("route_id");
            String docId = trigResp.getString("document_id");
            Assert.assertEquals("PO-2026-8888", trigResp.getString("external_ref"));

            // Verify detail endpoint echoes external_ref & trigger_source
            JsonObject detail = target().path("/route/" + routeId + "/detail").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .get(JsonObject.class);
            Assert.assertEquals("PO-2026-8888", detail.getString("external_ref"));
            Assert.assertEquals("API", detail.getString("trigger_source"));

            // 10. Validate the only step -> triggers async ROUTE_COMPLETED webhook
            JsonObject valResp = target().path("/route/validate").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form()
                            .param("documentId", docId)
                            .param("transition", "VALIDATED")
                            .param("comment", "Approved for ERP")), JsonObject.class);
            Assert.assertTrue(valResp.getBoolean("readable"));

            // Wait for async delivery
            boolean received = completionLatch.await(8, TimeUnit.SECONDS);
            Assert.assertTrue("Expected async ROUTE_COMPLETED webhook callback", received);

            CapturedWebhook compHook = captured.stream()
                    .filter(c -> "ROUTE_COMPLETED".equals(c.event))
                    .findFirst().orElseThrow();
            Assert.assertEquals(
                    WebhookDeliveryService.computeSignature(secret, compHook.timestamp, compHook.body),
                    compHook.signature);
            try (JsonReader jr = Json.createReader(new StringReader(compHook.body))) {
                JsonObject bodyObj = jr.readObject();
                Assert.assertEquals("COMPLETED", bodyObj.getString("status"));
                Assert.assertEquals("PO-2026-8888", bodyObj.getString("external_ref"));
                Assert.assertEquals("API", bodyObj.getString("trigger_source"));
                Assert.assertEquals(routeId, bodyObj.getString("route_id"));
                Assert.assertEquals(1, bodyObj.getJsonArray("steps").size());
            }

            // 11. Query centralized delivery log & trigger manual retry
            JsonObject listResp = target().path("/webhook/deliveries")
                    .queryParam("status", "SUCCESS")
                    .queryParam("q", "PO-2026-8888")
                    .queryParam("limit", 20)
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .get(JsonObject.class);
            Assert.assertTrue(listResp.getInt("total") >= 1);
            JsonArray deliveries = listResp.getJsonArray("deliveries");
            String deliveryId = deliveries.getJsonObject(0).getString("id");
            Assert.assertEquals("PO-2026-8888", deliveries.getJsonObject(0).getString("external_ref"));

            JsonObject retryResp = target().path("/webhook/deliveries/" + deliveryId + "/retry").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form()), JsonObject.class);
            Assert.assertEquals("SUCCESS", retryResp.getString("status"));
            Assert.assertTrue(retryResp.getInt("attempt_count") >= 2);

            // 12. Verify grouped=true mode (initiator info, event_count, events array)
            JsonObject groupedResp = target().path("/webhook/deliveries")
                    .queryParam("grouped", "true")
                    .queryParam("q", "PO-2026-8888")
                    .queryParam("limit", 20)
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .get(JsonObject.class);
            Assert.assertTrue(groupedResp.getBoolean("grouped"));
            Assert.assertEquals(1, groupedResp.getInt("total"));
            JsonObject grpRow = groupedResp.getJsonArray("deliveries").getJsonObject(0);
            Assert.assertEquals("admin", grpRow.getString("creator_username"));
            Assert.assertTrue(grpRow.getInt("event_count") >= 1);
            Assert.assertEquals(0, grpRow.getInt("failed_count"));
            Assert.assertFalse(grpRow.getJsonArray("events").isEmpty());
        } finally {
            server.stop(0);
            // Reset loopback config back to false
            target().path("/app/config_webhook").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form().param("allow_loopback", "false")));
        }
    }
}

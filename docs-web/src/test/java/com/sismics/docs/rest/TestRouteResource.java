package com.sismics.docs.rest;

import com.sismics.util.filter.TokenBasedSecurityFilter;
import org.junit.Assert;
import org.junit.Test;

import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Form;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;


/**
 * Test the route resource.
 * 
 * @author bgamard
 */
public class TestRouteResource extends BaseJerseyTest {
    /**
     * Test the route resource.
     */
    @Test
    public void testRouteResource() throws Exception {
        // Login route1
        clientUtil.createUser("route1");
        String route1Token = clientUtil.login("route1");

        // Login admin
        String adminToken = adminToken();

        // Verify workflow_email_enabled defaults to false, then enable it for SMTP delivery test
        JsonObject smtpBefore = target().path("/app/config_smtp").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertFalse(smtpBefore.getBoolean("workflow_email_enabled"));

        // Change SMTP configuration to target Wiser and enable workflow emails
        target().path("/app/config_smtp").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("hostname", "localhost")
                        .param("port", "2500")
                        .param("from", "contact@sismicsdocs.com")
                        .param("workflow_email_enabled", "true")
                ), JsonObject.class);

        // Create a 3-step test route model for basic lifecycle assertions
        JsonObject legacyRm = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "Document review")
                        .param("steps", "[{\"type\":\"VALIDATE\",\"target\":{\"name\":\"administrators\",\"type\":\"GROUP\"},\"name\":\"Check the document's metadata\",\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}]},{\"type\":\"VALIDATE\",\"target\":{\"name\":\"administrators\",\"type\":\"GROUP\"},\"name\":\"Add relevant files to the document\",\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}]},{\"type\":\"APPROVE\",\"target\":{\"name\":\"administrators\",\"type\":\"GROUP\"},\"name\":\"Approve the document\",\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}]}]")), JsonObject.class);
        String testReviewModelId = legacyRm.getString("id");

        // Add an ACL READ for route1 with admin on the test workflow
        target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("source", testReviewModelId)
                        .param("perm", "READ")
                        .param("target", "route1")
                        .param("type", "USER")), JsonObject.class);

        // Get all route models
        JsonObject json = target().path("/routemodel")
                .queryParam("sort_column", "2")
                .queryParam("asc", "false")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, route1Token)
                .get(JsonObject.class);
        JsonArray routeModels = json.getJsonArray("routemodels");
        Assert.assertEquals(4, routeModels.size());

        // Create a document
        json = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, route1Token)
                .put(Entity.form(new Form()
                        .param("title", "My super title document 1")
                        .param("language", "eng")), JsonObject.class);
        String document1Id = json.getString("id");

        // Start the default route on document 1
        json = target().path("/route/start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, route1Token)
                .post(Entity.form(new Form()
                        .param("documentId", document1Id)
                        .param("routeModelId", testReviewModelId)
                        .param("description", "Initial review request")), JsonObject.class);
        JsonObject step = json.getJsonObject("route_step");
        Assert.assertEquals("Check the document's metadata", step.getString("name"));
        Assert.assertTrue(popEmail().contains("workflow step"));

        // List all documents with route1
        json = target().path("/document/list")
                .queryParam("sort_column", 3)
                .queryParam("asc", true)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, route1Token)
                .get(JsonObject.class);
        JsonArray documents = json.getJsonArray("documents");
        JsonObject route1Doc = null;
        for (int i = 0; i < documents.size(); i++) {
            if (document1Id.equals(documents.getJsonObject(i).getString("id"))) {
                route1Doc = documents.getJsonObject(i);
                break;
            }
        }
        Assert.assertNotNull(route1Doc);
        Assert.assertFalse(route1Doc.getBoolean("active_route"));

        // List all documents with admin
        json = target().path("/document/list")
                .queryParam("sort_column", 3)
                .queryParam("asc", true)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        documents = json.getJsonArray("documents");
        JsonObject adminDoc = null;
        for (int i = 0; i < documents.size(); i++) {
            if (document1Id.equals(documents.getJsonObject(i).getString("id"))) {
                adminDoc = documents.getJsonObject(i);
                break;
            }
        }
        Assert.assertNotNull(adminDoc);
        Assert.assertTrue(adminDoc.getBoolean("active_route"));
        Assert.assertEquals("Check the document's metadata", adminDoc.getString("current_step_name"));

        // Get the route on document 1
        json = target().path("/route")
                .queryParam("documentId", document1Id)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, route1Token)
                .get(JsonObject.class);
        JsonArray routes = json.getJsonArray("routes");
        Assert.assertEquals(1, routes.size());
        JsonObject route = routes.getJsonObject(0);
        Assert.assertEquals("Document review", route.getString("name"));
        Assert.assertNotNull(route.getJsonNumber("create_date"));
        JsonArray steps = route.getJsonArray("steps");
        Assert.assertEquals(3, steps.size());
        step = steps.getJsonObject(0);
        Assert.assertEquals("Check the document's metadata", step.getString("name"));
        Assert.assertEquals("VALIDATE", step.getString("type"));
        Assert.assertTrue(step.isNull("comment"));
        Assert.assertTrue(step.isNull("end_date"));
        Assert.assertTrue(step.isNull("validator_username"));
        Assert.assertTrue(step.isNull("transition"));
        JsonObject target = step.getJsonObject("target");
        Assert.assertEquals("administrators", target.getString("id"));
        Assert.assertEquals("administrators", target.getString("name"));
        Assert.assertEquals("GROUP", target.getString("type"));

        // Get document 1 as route1
        json = target().path("/document/" + document1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, route1Token)
                .get(JsonObject.class);
        JsonObject routeStep = json.getJsonObject("route_step");
        Assert.assertNotNull(routeStep);
        Assert.assertFalse(routeStep.getBoolean("transitionable"));
        Assert.assertEquals("Check the document's metadata", routeStep.getString("name"));

        // Get document 1 as admin
        json = target().path("/document/" + document1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        routeStep = json.getJsonObject("route_step");
        Assert.assertNotNull(routeStep);
        Assert.assertTrue(routeStep.getBoolean("transitionable"));
        Assert.assertEquals("Check the document's metadata", routeStep.getString("name"));

        // Validate the current step with admin
        json = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("documentId", document1Id)
                        .param("transition", "VALIDATED")), JsonObject.class);
        step = json.getJsonObject("route_step");
        Assert.assertEquals("Add relevant files to the document", step.getString("name"));
        Assert.assertTrue(json.getBoolean("readable"));
        Assert.assertTrue(popEmail().contains("workflow step"));

        // Get the route on document 1
        json = target().path("/route")
                .queryParam("documentId", document1Id)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, route1Token)
                .get(JsonObject.class);
        routes = json.getJsonArray("routes");
        Assert.assertEquals(1, routes.size());
        route = routes.getJsonObject(0);
        Assert.assertNotNull(route.getJsonNumber("create_date"));
        steps = route.getJsonArray("steps");
        Assert.assertEquals(3, steps.size());
        step = steps.getJsonObject(0);
        Assert.assertEquals("VALIDATE", step.getString("type"));
        Assert.assertTrue(step.isNull("comment"));
        Assert.assertFalse(step.isNull("end_date"));
        Assert.assertEquals("admin", step.getString("validator_username"));
        Assert.assertEquals("VALIDATED", step.getString("transition"));

        // Get document 1 as admin
        json = target().path("/document/" + document1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        routeStep = json.getJsonObject("route_step");
        Assert.assertNotNull(routeStep);
        Assert.assertEquals("Add relevant files to the document", routeStep.getString("name"));

        // Validate the current step with admin
        json = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("documentId", document1Id)
                        .param("transition", "VALIDATED")
                        .param("comment", "OK")), JsonObject.class);
        step = json.getJsonObject("route_step");
        Assert.assertEquals("Approve the document", step.getString("name"));
        Assert.assertTrue(json.getBoolean("readable"));
        Assert.assertTrue(popEmail().contains("workflow step"));

        // Get the route on document 1
        json = target().path("/route")
                .queryParam("documentId", document1Id)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, route1Token)
                .get(JsonObject.class);
        routes = json.getJsonArray("routes");
        Assert.assertEquals(1, routes.size());
        route = routes.getJsonObject(0);
        Assert.assertNotNull(route.getJsonNumber("create_date"));
        steps = route.getJsonArray("steps");
        Assert.assertEquals(3, steps.size());
        step = steps.getJsonObject(1);
        Assert.assertEquals("VALIDATE", step.getString("type"));
        Assert.assertEquals("OK", step.getString("comment"));
        Assert.assertFalse(step.isNull("end_date"));
        Assert.assertEquals("admin", step.getString("validator_username"));
        Assert.assertEquals("VALIDATED", step.getString("transition"));

        // Get document 1 as admin
        json = target().path("/document/" + document1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        routeStep = json.getJsonObject("route_step");
        Assert.assertNotNull(routeStep);
        Assert.assertEquals("Approve the document", routeStep.getString("name"));

        // Validate the current step with admin
        json = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("documentId", document1Id)
                        .param("transition", "APPROVED")), JsonObject.class);
        Assert.assertFalse(json.containsKey("route_step"));
        Assert.assertTrue(json.getBoolean("readable")); // Admin can read everything
        Assert.assertNull(popEmail()); // Last step does not send any email

        // Get the route on document 1
        json = target().path("/route")
                .queryParam("documentId", document1Id)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, route1Token)
                .get(JsonObject.class);
        routes = json.getJsonArray("routes");
        Assert.assertEquals(1, routes.size());
        route = routes.getJsonObject(0);
        Assert.assertNotNull(route.getJsonNumber("create_date"));
        steps = route.getJsonArray("steps");
        Assert.assertEquals(3, steps.size());
        step = steps.getJsonObject(2);
        Assert.assertEquals("APPROVE", step.getString("type"));
        Assert.assertTrue(step.isNull("comment"));
        Assert.assertFalse(step.isNull("end_date"));
        Assert.assertEquals("admin", step.getString("validator_username"));
        Assert.assertEquals("APPROVED", step.getString("transition"));

        // Get document 1 as admin
        target().path("/document/" + document1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);

        // Get document 1 as route1
        json = target().path("/document/" + document1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, route1Token)
                .get(JsonObject.class);
        Assert.assertFalse(json.containsKey("route_step"));

        // List all documents with route1
        json = target().path("/document/list")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, route1Token)
                .get(JsonObject.class);
        documents = json.getJsonArray("documents");
        route1Doc = findDocById(documents, document1Id);
        Assert.assertNotNull(route1Doc);
        Assert.assertFalse(route1Doc.getBoolean("active_route"));

        // List all documents with admin
        json = target().path("/document/list")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        documents = json.getJsonArray("documents");
        Assert.assertNotNull(findDocById(documents, document1Id)); // Admin can read all documents

        // Start the default route on document 1
        target().path("/route/start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, route1Token)
                .post(Entity.form(new Form()
                        .param("documentId", document1Id)
                        .param("routeModelId", testReviewModelId)
                        .param("description", "Second review round")), JsonObject.class);
        Assert.assertTrue(popEmail().contains("workflow step"));

        // Get document 1 as route1
        json = target().path("/document/" + document1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, route1Token)
                .get(JsonObject.class);
        Assert.assertTrue(json.containsKey("route_step"));

        // Get document 1 as admin
        Response response = target().path("/document/" + document1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get();
        Assert.assertEquals(Response.Status.OK, Response.Status.fromStatusCode(response.getStatus()));

        // List all documents with route1
        json = target().path("/document/list")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, route1Token)
                .get(JsonObject.class);
        documents = json.getJsonArray("documents");
        route1Doc = findDocById(documents, document1Id);
        Assert.assertNotNull(route1Doc);
        Assert.assertFalse(route1Doc.getBoolean("active_route"));

        // List all documents with admin
        json = target().path("/document/list")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        documents = json.getJsonArray("documents");
        adminDoc = findDocById(documents, document1Id);
        Assert.assertNotNull(adminDoc);
        Assert.assertTrue(adminDoc.getBoolean("active_route"));

        // Search documents with admin
        json = target().path("/document/list")
                .queryParam("search", "workflow:me")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        documents = json.getJsonArray("documents");
        Assert.assertEquals(1, documents.size());

        // Cancel the route on document 1 (with optional reason -> frozen in immutable history)
        target().path("/route")
                .queryParam("documentId", document1Id)
                .queryParam("comment", "Need revision before approval")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, route1Token)
                .delete(JsonObject.class);

        // Verify cancelled route remains permanently in immutable history (2 rounds total: #1 COMPLETED, #2 CANCELLED)
        json = target().path("/route")
                .queryParam("documentId", document1Id)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, route1Token)
                .get(JsonObject.class);
        routes = json.getJsonArray("routes");
        Assert.assertEquals(2, routes.size());
        Assert.assertEquals("CANCELLED", routes.getJsonObject(0).getString("status"));
        Assert.assertEquals("Need revision before approval",
                routes.getJsonObject(0).getJsonArray("steps").getJsonObject(0).getString("comment"));

        // Get document 1 as route1
        json = target().path("/document/" + document1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, route1Token)
                .get(JsonObject.class);
        Assert.assertFalse(json.containsKey("route_step"));

        // Get document 1 as admin
        target().path("/document/" + document1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class); // Admin can see all documents

        // List all documents with route1
        json = target().path("/document/list")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, route1Token)
                .get(JsonObject.class);
        documents = json.getJsonArray("documents");
        route1Doc = findDocById(documents, document1Id);
        Assert.assertNotNull(route1Doc);
        Assert.assertFalse(route1Doc.getBoolean("active_route"));

        // List all documents with admin
        json = target().path("/document/list")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        documents = json.getJsonArray("documents");
        Assert.assertNotNull(findDocById(documents, document1Id));
    }

    /**
     * Test tag actions on workflow step.
     */
    @Test
    public void testTagActions() {
        // Login admin
        String adminToken = adminToken();

        // Create an Approved tag
        JsonObject json = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "Approved")
                        .param("color", "#ff0000")), JsonObject.class);
        String tagApprovedId = json.getString("id");

        // Create a Pending tag
        json = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "Pending")
                        .param("color", "#ff0000")), JsonObject.class);
        String tagPendingId = json.getString("id");

        // Create a new route model with actions
        json = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "Workflow action 1")
                        .param("steps", "[{\"type\":\"APPROVE\",\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[{\"type\":\"ADD_TAG\",\"tag\":\"" + tagApprovedId + "\"}]},{\"name\":\"REJECTED\",\"actions\":[]}],\"target\":{\"name\":\"administrators\",\"type\":\"GROUP\"},\"name\":\"Check the document's metadata\"},{\"type\":\"VALIDATE\",\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[{\"type\":\"REMOVE_TAG\",\"tag\":\"" + tagPendingId + "\"}]}],\"target\":{\"name\":\"administrators\",\"type\":\"GROUP\"},\"name\":\"Check the document's metadata\"}]")), JsonObject.class);
        String routeModelId = json.getString("id");

        // Create a document
        json = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("title", "My super title document 1")
                        .param("description", "My super description for document 1")
                        .param("tags", tagPendingId)
                        .param("language", "eng")), JsonObject.class);
        String document1Id = json.getString("id");

        // Start the route on document 1
        json = target().path("/route/start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("documentId", document1Id)
                        .param("routeModelId", routeModelId)
                        .param("description", "Tag action test round 1")), JsonObject.class);
        JsonObject step = json.getJsonObject("route_step");
        Assert.assertEquals("Check the document's metadata", step.getString("name"));

        // Check tags on document 1
        json = target().path("/document/" + document1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        JsonArray tags = json.getJsonArray("tags");
        Assert.assertEquals(1, tags.size());
        Assert.assertEquals(tagPendingId, tags.getJsonObject(0).getString("id"));

        // Validate the current step with admin
        target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("documentId", document1Id)
                        .param("transition", "APPROVED")), JsonObject.class);

        // Check tags on document 1
        json = target().path("/document/" + document1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        tags = json.getJsonArray("tags");
        Assert.assertEquals(2, tags.size());
        Assert.assertEquals(tagApprovedId, tags.getJsonObject(0).getString("id"));
        Assert.assertEquals(tagPendingId, tags.getJsonObject(1).getString("id"));

        // Validate the current step with admin
        target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("documentId", document1Id)
                        .param("transition", "VALIDATED")), JsonObject.class);

        // Check tags on document 1
        json = target().path("/document/" + document1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        tags = json.getJsonArray("tags");
        Assert.assertEquals(1, tags.size());
        Assert.assertEquals(tagApprovedId, tags.getJsonObject(0).getString("id"));

        // Create a document
        json = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("title", "My super title document 2")
                        .param("tags", tagPendingId)
                        .param("language", "eng")), JsonObject.class);
        String document2Id = json.getString("id");

        // Start the route on document 2
        json = target().path("/route/start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("documentId", document2Id)
                        .param("routeModelId", routeModelId)
                        .param("description", "Tag action test round 2")), JsonObject.class);
        step = json.getJsonObject("route_step");
        Assert.assertEquals("Check the document's metadata", step.getString("name"));

        // Reject step 1 -> immediately terminates & freezes this round (step 2 becomes CANCELLED, no further transition)
        JsonObject rejectRes = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("documentId", document2Id)
                        .param("transition", "REJECTED")
                        .param("comment", "Missing appendix")), JsonObject.class);
        Assert.assertFalse("Rejected round must immediately terminate without next route_step", rejectRes.containsKey("route_step"));

        // Check tags on document 2 (tagPendingId remains because step 2 was never executed)
        json = target().path("/document/" + document2Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        tags = json.getJsonArray("tags");
        Assert.assertEquals(1, tags.size());
        Assert.assertEquals(tagPendingId, tags.getJsonObject(0).getString("id"));
        Assert.assertFalse(json.containsKey("route_step"));

        // Verify route history shows REJECTED round with step 2 marked CANCELLED
        JsonObject doc2Routes = target().path("/route")
                .queryParam("documentId", document2Id)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals("REJECTED", doc2Routes.getJsonArray("routes").getJsonObject(0).getString("status"));
        Assert.assertEquals("CANCELLED", doc2Routes.getJsonArray("routes").getJsonObject(0)
                .getJsonArray("steps").getJsonObject(1).getString("transition"));

        // Delete the documents
        target().path("/document/" + document1Id)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete(JsonObject.class);
        target().path("/document/" + document2Id)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete(JsonObject.class);

        // Delete the route model
        target().path("/routemodel/" + routeModelId)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete(JsonObject.class);
    }

    /**
     * Test Workflow Center APIs (summary, list with date filters, admin all scope),
     * RouteModel version snapshotting, workflow email toggle OFF, and PDF export.
     */
    @Test
    public void testWorkflowCenterVersioningAndPdfExport() throws Exception {
        clientUtil.createUser("wf_author");
        String authorToken = clientUtil.login("wf_author");
        clientUtil.createUser("wf_reviewer");
        String reviewerToken = clientUtil.login("wf_reviewer");
        clientUtil.createUser("wf_outsider");
        String outsiderToken = clientUtil.login("wf_outsider");
        String adminToken = adminToken();

        // Ensure workflow email notifications are disabled (default OFF)
        target().path("/app/config_smtp").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("hostname", "localhost")
                        .param("port", "2500")
                        .param("from", "contact@sismicsdocs.com")
                        .param("workflow_email_enabled", "false")
                ), JsonObject.class);

        // Create a 2-step workflow model (v1)
        String stepsV1 = "[{\"type\":\"VALIDATE\",\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}],\"target\":{\"name\":\"wf_reviewer\",\"type\":\"USER\"},\"name\":\"Initial Check\"},"
                + "{\"type\":\"APPROVE\",\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}],\"target\":{\"name\":\"administrators\",\"type\":\"GROUP\"},\"name\":\"Final Approval\"}]";
        JsonObject rmRes = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "SOP Audit Flow").param("steps", stepsV1)), JsonObject.class);
        String rmId = rmRes.getString("id");

        // Grant wf_author READ ACL on the route model
        target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("source", rmId)
                        .param("perm", "READ")
                        .param("target", "wf_author")
                        .param("type", "USER")), JsonObject.class);

        // Create document by wf_author
        String docId = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, authorToken)
                .put(Entity.form(new Form().param("title", "SOP-2026 Quality Manual").param("language", "eng")), JsonObject.class)
                .getString("id");

        // Start Round #1 (v1) -> workflow email is OFF so popEmail() MUST be null
        target().path("/route/start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, authorToken)
                .post(Entity.form(new Form()
                        .param("documentId", docId)
                        .param("routeModelId", rmId)
                        .param("description", "<p>SOP annual review</p><ul><li>Line 1</li><li>Line 2</li></ul>")), JsonObject.class);
        Assert.assertNull("No workflow email should be sent when workflow_email_enabled is false", popEmail());

        // Admin updates route model to v2 while Round #1 is running -> Round #1 MUST stay v1!
        JsonObject updRm = target().path("/routemodel/" + rmId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("name", "SOP Audit Flow").param("steps", stepsV1)), JsonObject.class);
        Assert.assertEquals(2, updRm.getInt("version"));

        // Reviewer sees pending_count == 1 in /route/summary and 1 item in /route/list?scope=pending
        JsonObject summary = target().path("/route/summary").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, reviewerToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, summary.getInt("pending_count"));

        String todayStr = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString();
        JsonObject pendingList = target().path("/route/list")
                .queryParam("scope", "pending")
                .queryParam("dateFrom", todayStr)
                .queryParam("q", "Quality")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, reviewerToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, pendingList.getInt("total"));
        Assert.assertEquals(1, pendingList.getJsonArray("items").getJsonObject(0).getInt("route_version"));

        // Non-admin calling scope=all must receive 403
        Response nonAdminAll = target().path("/route/list")
                .queryParam("scope", "all")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, authorToken)
                .get();
        Assert.assertEquals(Response.Status.FORBIDDEN.getStatusCode(), nonAdminAll.getStatus());

        // Invalid date range (dateFrom > dateTo) must receive 400
        Response badRange = target().path("/route/list")
                .queryParam("scope", "initiated")
                .queryParam("dateFrom", "2026-12-31")
                .queryParam("dateTo", "2026-01-01")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, authorToken)
                .get();
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), badRange.getStatus());

        // Reviewer validates step 1 with comment -> summary drops to 0, reviewed list has 1 item
        target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, reviewerToken)
                .post(Entity.form(new Form()
                        .param("documentId", docId)
                        .param("transition", "VALIDATED")
                        .param("comment", "Checked and looks good")), JsonObject.class);

        JsonObject summaryAfter = target().path("/route/summary").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, reviewerToken)
                .get(JsonObject.class);
        Assert.assertEquals(0, summaryAfter.getInt("pending_count"));

        JsonObject reviewedList = target().path("/route/list")
                .queryParam("scope", "reviewed")
                .queryParam("dateFrom", todayStr)
                .queryParam("dateTo", todayStr)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, reviewerToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, reviewedList.getInt("total"));
        String round1Id = reviewedList.getJsonArray("items").getJsonObject(0).getString("route_id");

        // Admin completes step 2 with comment; wf_reviewer (no permanent doc READ ACL) can STILL inspect full round detail & see admin's comment
        target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("documentId", docId)
                        .param("transition", "APPROVED")
                        .param("comment", "Final approval OK")), JsonObject.class);

        JsonObject reviewerDetail = target().path("/route/" + round1Id + "/detail").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, reviewerToken)
                .get(JsonObject.class);
        Assert.assertEquals("COMPLETED", reviewerDetail.getString("status"));
        Assert.assertFalse("wf_reviewer has no permanent document READ ACL after routing ended",
                reviewerDetail.getBoolean("document_readable"));
        Assert.assertEquals(2, reviewerDetail.getJsonArray("steps").size());
        Assert.assertEquals("Checked and looks good", reviewerDetail.getJsonArray("steps").getJsonObject(0).getString("comment"));
        Assert.assertEquals("Final approval OK", reviewerDetail.getJsonArray("steps").getJsonObject(1).getString("comment"));

        // Participant wf_reviewer can export PDF for the specific round they participated in
        Response reviewerRoundPdf = target().path("/route/export")
                .queryParam("routeId", round1Id)
                .queryParam("lang", "zh_TW")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, reviewerToken)
                .get();
        Assert.assertEquals(Response.Status.OK.getStatusCode(), reviewerRoundPdf.getStatus());

        // Outsider who never participated in this round MUST receive 403 on detail and single-round export
        Response outsiderDetail = target().path("/route/" + round1Id + "/detail").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, outsiderToken)
                .get();
        Assert.assertEquals(Response.Status.FORBIDDEN.getStatusCode(), outsiderDetail.getStatus());

        Response outsiderRoundPdf = target().path("/route/export")
                .queryParam("routeId", round1Id)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, outsiderToken)
                .get();
        Assert.assertEquals(Response.Status.FORBIDDEN.getStatusCode(), outsiderRoundPdf.getStatus());

        // Author sees initiated list (1 item) & Admin sees all list (>= 1 item)
        JsonObject initiatedList = target().path("/route/list")
                .queryParam("scope", "initiated")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, authorToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, initiatedList.getInt("total"));

        JsonObject adminAllList = target().path("/route/list")
                .queryParam("scope", "all")
                .queryParam("q", "SOP Audit")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertTrue(adminAllList.getInt("total") >= 1);

        // Export workflow PDF as author -> valid PDF starting with %PDF-
        Response pdfResp = target().path("/route/export")
                .queryParam("documentId", docId)
                .queryParam("lang", "zh_TW")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, authorToken)
                .get();
        Assert.assertEquals(Response.Status.OK.getStatusCode(), pdfResp.getStatus());
        byte[] pdfBytes = pdfResp.readEntity(byte[].class);
        Assert.assertTrue("Exported PDF must be non-empty", pdfBytes.length > 500);
        Assert.assertEquals("%PDF-", new String(pdfBytes, 0, 5, java.nio.charset.StandardCharsets.US_ASCII));

        // Outsider without READ permission cannot export PDF (404)
        Response outsiderPdf = target().path("/route/export")
                .queryParam("documentId", docId)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, outsiderToken)
                .get();
        Assert.assertEquals(Response.Status.NOT_FOUND.getStatusCode(), outsiderPdf.getStatus());

        // Clean up test document & route model so sibling tests start with a clean admin document list
        target().path("/document/" + docId)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete(JsonObject.class);
        target().path("/routemodel/" + rmId)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete(JsonObject.class);
    }

    /**
     * Test direct workflow start (POST /api/route/quick_start with 0 files & optional tag),
     * step-scoped upload permission (allow_upload), deletion guard, mandatory upload guard (require_upload),
     * rejection bypass, and immediate revocation of upload permission after step completion.
     */
    @Test
    public void testDirectWorkflowStartAndStepUpload() throws Exception {
        clientUtil.createUser("qs_initiator", "tag_editor");
        String initiatorToken = clientUtil.login("qs_initiator");
        clientUtil.createUser("qs_uploader");
        String uploaderToken = clientUtil.login("qs_uploader");
        String adminToken = adminToken();

        // 1. Invalid route model: require_upload=true without allow_upload=true must be rejected (400)
        String invalidSteps = "[{\"type\":\"APPROVE\",\"allow_upload\":false,\"require_upload\":true,"
                + "\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}],"
                + "\"target\":{\"name\":\"qs_uploader\",\"type\":\"USER\"},\"name\":\"Invalid Step\"}]";
        Response badModel = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "Invalid Upload Flow").param("steps", invalidSteps)));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), badModel.getStatus());

        // 2. Valid 2-step route model: Step 1 allows & requires upload; Step 2 does not
        String validSteps = "[{\"type\":\"APPROVE\",\"allow_upload\":true,\"require_upload\":true,"
                + "\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}],"
                + "\"target\":{\"name\":\"qs_uploader\",\"type\":\"USER\"},\"name\":\"Upload Deliverable\"},"
                + "{\"type\":\"VALIDATE\",\"allow_upload\":false,\"require_upload\":false,"
                + "\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}],"
                + "\"target\":{\"name\":\"administrators\",\"type\":\"GROUP\"},\"name\":\"Final Signoff\"}]";
        JsonObject rmRes = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "Direct Upload Flow").param("steps", validSteps)), JsonObject.class);
        String rmId = rmRes.getString("id");

        // Grant qs_initiator READ ACL on route model
        target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("source", rmId)
                        .param("perm", "READ")
                        .param("target", "qs_initiator")
                        .param("type", "USER")), JsonObject.class);

        // Create a tag owned by qs_initiator
        String tagId = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initiatorToken)
                .put(Entity.form(new Form().param("name", "QuickStartTag").param("color", "#3a87ad")), JsonObject.class)
                .getString("id");

        // 3a. Missing or empty-HTML description must be rejected (400)
        Response emptyDescResp = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initiatorToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "Missing Desc")
                        .param("description", "<div><br></div>")));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), emptyDescResp.getStatus());

        // 3b. Quick-start with 0 files + tag param (0 files must NOT bind tags!)
        JsonObject qsRes = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initiatorToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "Direct Request #1")
                        .param("description", "<p>Created directly from Workflow Center</p><p>Second line</p>")
                        .param("tags", tagId)), JsonObject.class);
        String doc1Id = qsRes.getString("document_id");
        Assert.assertNotNull(doc1Id);
        JsonObject step1 = qsRes.getJsonObject("route_step");
        Assert.assertTrue(step1.getBoolean("allow_upload"));
        Assert.assertTrue(step1.getBoolean("require_upload"));

        // Verify document has 0 files, 0 tags (0-file quick_start ignores tags), and is HIDDEN from /document/list while 0 files
        JsonObject doc1 = target().path("/document/" + doc1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initiatorToken)
                .get(JsonObject.class);
        Assert.assertEquals(0, doc1.getJsonArray("tags").size());
        JsonObject docListBeforeUpload = target().path("/document/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initiatorToken)
                .get(JsonObject.class);
        Assert.assertNull("0-file quick_start workflow container must stay hidden from /document/list",
                findDocById(docListBeforeUpload.getJsonArray("documents"), doc1Id));
        JsonObject filesBefore = target().path("/file/list")
                .queryParam("id", doc1Id)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, uploaderToken)
                .get(JsonObject.class);
        Assert.assertEquals(0, filesBefore.getJsonArray("files").size());

        // 4. Reviewer (READ-only ACL) tries to APPROVE with 0 files -> must fail with 400 UploadRequired
        Response blockedApprove = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, uploaderToken)
                .post(Entity.form(new Form()
                        .param("documentId", doc1Id)
                        .param("transition", "APPROVED")
                        .param("comment", "Approving without file")));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), blockedApprove.getStatus());
        Assert.assertEquals("UploadRequired", blockedApprove.readEntity(JsonObject.class).getString("type"));

        // 5. Reviewer uploads a file during allow_upload step -> must succeed (200)
        String uploadedFileId;
        try (org.glassfish.jersey.media.multipart.FormDataMultiPart multiPart = new org.glassfish.jersey.media.multipart.FormDataMultiPart()) {
            multiPart.field("id", doc1Id);
            multiPart.bodyPart(new org.glassfish.jersey.media.multipart.file.StreamDataBodyPart(
                    "file",
                    new java.io.ByteArrayInputStream("Step deliverable content".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                    "deliverable.txt",
                    jakarta.ws.rs.core.MediaType.TEXT_PLAIN_TYPE));
            Response uploadResp = target().path("/file").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, uploaderToken)
                    .put(Entity.entity(multiPart, multiPart.getMediaType()));
            Assert.assertEquals(Response.Status.OK.getStatusCode(), uploadResp.getStatus());
            uploadedFileId = uploadResp.readEntity(JsonObject.class).getString("id");
            Assert.assertNotNull(uploadedFileId);
        }

        // Once a file is uploaded, the workflow container is promoted and immediately appears in /document/list
        JsonObject docListAfterUpload = target().path("/document/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initiatorToken)
                .get(JsonObject.class);
        Assert.assertNotNull("Document must become visible in /document/list after a file is uploaded",
                findDocById(docListAfterUpload.getJsonArray("documents"), doc1Id));

        // 6. Reviewer STILL cannot delete the file (requires WRITE ACL)
        Response deleteResp = target().path("/file/" + uploadedFileId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, uploaderToken)
                .delete();
        Assert.assertTrue("READ-only step reviewer must not delete files",
                deleteResp.getStatus() == Response.Status.NOT_FOUND.getStatusCode()
                        || deleteResp.getStatus() == Response.Status.FORBIDDEN.getStatusCode());

        // 7. Reviewer now APPROVES with 1 file present -> must succeed (200)
        Response okApprove = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, uploaderToken)
                .post(Entity.form(new Form()
                        .param("documentId", doc1Id)
                        .param("transition", "APPROVED")
                        .param("comment", "Uploaded deliverable and approved")));
        Assert.assertEquals(Response.Status.OK.getStatusCode(), okApprove.getStatus());

        // 8. Step 1 ended -> reviewer's upload permission must be immediately revoked (404)
        try (org.glassfish.jersey.media.multipart.FormDataMultiPart multiPart = new org.glassfish.jersey.media.multipart.FormDataMultiPart()) {
            multiPart.field("id", doc1Id);
            multiPart.bodyPart(new org.glassfish.jersey.media.multipart.file.StreamDataBodyPart(
                    "file",
                    new java.io.ByteArrayInputStream("Late upload".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                    "late.txt",
                    jakarta.ws.rs.core.MediaType.TEXT_PLAIN_TYPE));
            Response lateUploadResp = target().path("/file").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, uploaderToken)
                    .put(Entity.entity(multiPart, multiPart.getMediaType()));
            Assert.assertEquals(Response.Status.NOT_FOUND.getStatusCode(), lateUploadResp.getStatus());
        }

        // 9. REJECTED must NEVER be blocked by require_upload even with 0 files
        JsonObject qsRes2 = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initiatorToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "Direct Request #2 (Reject with 0 files)")
                        .param("description", "Testing rejection without upload")), JsonObject.class);
        String doc2Id = qsRes2.getString("document_id");
        Response rejectResp = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, uploaderToken)
                .post(Entity.form(new Form()
                        .param("documentId", doc2Id)
                        .param("transition", "REJECTED")
                        .param("comment", "Missing info, rejecting without upload")));
        Assert.assertEquals(Response.Status.OK.getStatusCode(), rejectResp.getStatus());

        // 10. Clean up test documents, tag, and route model
        target().path("/document/" + doc1Id).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
        target().path("/document/" + doc2Id).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
        target().path("/tag/" + tagId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, initiatorToken).delete(JsonObject.class);
        target().path("/routemodel/" + rmId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
    }

    /**
     * Test dynamic workflow form fields (initiation + step forms), conditional description requirement,
     * DATE_RANGE validation (end >= start), rejection bypass on required step fields,
     * structured GET /api/route/records JSON query API, and PDF export.
     */
    @Test
    public void testWorkflowDynamicFormFieldsAndRecordsApi() throws Exception {
        clientUtil.createUser("form_initiator");
        String initiatorToken = clientUtil.login("form_initiator");
        clientUtil.createUser("form_approver");
        String approverToken = clientUtil.login("form_approver");
        String adminToken = adminToken();

        String initFields = "["
                + "{\"key\":\"leave_type\",\"type\":\"SELECT\",\"label\":\"Leave Type\",\"required\":true,\"options\":[\"Annual\",\"Sick\",\"Personal\"]},"
                + "{\"key\":\"leave_dates\",\"type\":\"DATE_RANGE\",\"label\":\"Leave Dates\",\"required\":true},"
                + "{\"key\":\"amount\",\"type\":\"NUMBER\",\"label\":\"Allowance\",\"required\":false,\"unit\":\"USD\",\"min\":0}"
                + "]";
        String stepsJson = "[{"
                + "\"type\":\"APPROVE\","
                + "\"allow_upload\":false,\"require_upload\":false,"
                + "\"form_fields\":["
                + "  {\"key\":\"hr_check\",\"type\":\"CHECKBOX\",\"label\":\"HR Verified\",\"required\":true},"
                + "  {\"key\":\"hr_note\",\"type\":\"TEXT\",\"label\":\"HR Note\",\"required\":false}"
                + "],"
                + "\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}],"
                + "\"target\":{\"name\":\"form_approver\",\"type\":\"USER\"},"
                + "\"name\":\"HR Approval\""
                + "}]";

        JsonObject rmRes = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "Leave Request Form")
                        .param("steps", stepsJson)
                        .param("form_fields", initFields)), JsonObject.class);
        String rmId = rmRes.getString("id");

        // Grant form_initiator READ ACL on route model
        target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("source", rmId)
                        .param("perm", "READ")
                        .param("target", "form_initiator")
                        .param("type", "USER")), JsonObject.class);

        // Verify GET /routemodel returns form_fields
        JsonObject rmGet = target().path("/routemodel/" + rmId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals(3, rmGet.getJsonArray("form_fields").size());

        // 1. DATE_RANGE with end < start must fail (400)
        Response badRange = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initiatorToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "Bad Date Range")
                        .param("formData", "{\"leave_type\":\"Annual\",\"leave_dates\":{\"start\":\"2026-12-20\",\"end\":\"2026-12-15\"}}")));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), badRange.getStatus());

        // 2. Valid formData with EMPTY description (conditional required!) must succeed (200)
        JsonObject qsOk = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initiatorToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "December Annual Leave")
                        .param("formData", "{\"leave_type\":\"Annual\",\"leave_dates\":{\"start\":\"2026-12-15\",\"end\":\"2026-12-18\"},\"amount\":250}")), JsonObject.class);
        String doc1Id = qsOk.getString("document_id");
        Assert.assertNotNull(doc1Id);
        Assert.assertEquals(2, qsOk.getJsonObject("route_step").getJsonArray("form_fields").size());

        // 3. Approver tries APPROVED without required hr_check -> 400
        Response missingStepField = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, approverToken)
                .post(Entity.form(new Form()
                        .param("documentId", doc1Id)
                        .param("transition", "APPROVED")
                        .param("comment", "Approved")));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), missingStepField.getStatus());

        // 4. Approver submits APPROVED with valid step formData -> 200
        Response okApprove = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, approverToken)
                .post(Entity.form(new Form()
                        .param("documentId", doc1Id)
                        .param("transition", "APPROVED")
                        .param("comment", "Enjoy your leave")
                        .param("formData", "{\"hr_check\":true,\"hr_note\":\"Balance OK\"}")));
        Assert.assertEquals(Response.Status.OK.getStatusCode(), okApprove.getStatus());

        // 5. Query GET /api/route/records by routeModelId + fieldKey + fieldValue
        JsonObject recordsResp = target().path("/route/records")
                .queryParam("routeModelId", rmId)
                .queryParam("status", "COMPLETED")
                .queryParam("fieldKey", "leave_type")
                .queryParam("fieldValue", "Annual")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initiatorToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, recordsResp.getInt("total"));
        JsonObject rec = recordsResp.getJsonArray("records").getJsonObject(0);
        Assert.assertEquals("Annual", rec.getJsonObject("form_data").getString("leave_type"));
        Assert.assertEquals("2026-12-15", rec.getJsonObject("form_data").getJsonObject("leave_dates").getString("start"));
        Assert.assertEquals("2026-12-18", rec.getJsonObject("form_data").getJsonObject("leave_dates").getString("end"));
        Assert.assertTrue(rec.getJsonArray("steps").getJsonObject(0).getJsonObject("form_data").getBoolean("hr_check"));
        Assert.assertEquals("Balance OK", rec.getJsonArray("steps").getJsonObject(0).getJsonObject("form_data").getString("hr_note"));

        // 5b. Verify Authorization: Bearer <token> header works on GET /api/route/records without Cookie
        JsonObject bearerRecords = target().path("/route/records")
                .queryParam("routeModelId", rmId)
                .queryParam("fieldKey", "leave_type")
                .queryParam("fieldValue", "Annual")
                .request()
                .header("Authorization", "Bearer " + initiatorToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, bearerRecords.getInt("total"));

        // 6. Export PDF with form data -> valid %PDF-
        Response pdfResp = target().path("/route/export")
                .queryParam("documentId", doc1Id)
                .queryParam("lang", "zh_TW")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initiatorToken)
                .get();
        Assert.assertEquals(Response.Status.OK.getStatusCode(), pdfResp.getStatus());
        byte[] pdfBytes = pdfResp.readEntity(byte[].class);
        Assert.assertEquals("%PDF-", new String(pdfBytes, 0, 5, java.nio.charset.StandardCharsets.US_ASCII));

        // 7. REJECTED must NEVER be blocked by required step form fields
        JsonObject qs2 = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initiatorToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "Leave To Reject")
                        .param("formData", "{\"leave_type\":\"Sick\",\"leave_dates\":{\"start\":\"2026-12-21\",\"end\":\"2026-12-21\"}}")), JsonObject.class);
        String doc2Id = qs2.getString("document_id");
        Response rejectOk = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, approverToken)
                .post(Entity.form(new Form()
                        .param("documentId", doc2Id)
                        .param("transition", "REJECTED")
                        .param("comment", "Needs certificate")));
        Assert.assertEquals(Response.Status.OK.getStatusCode(), rejectOk.getStatus());

        // 8. Clean up
        target().path("/document/" + doc1Id).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
        target().path("/document/" + doc2Id).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
        target().path("/routemodel/" + rmId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
    }

    /**
     * Test User Direct Manager management (including self & cycle guards) and
     * dynamic workflow step target resolution (FORM_USER + DIRECT_MANAGER) on built-in default-leave-request.
     */
    @Test
    public void testDirectManagerAndDynamicStepTargets() throws Exception {
        clientUtil.createUser("emp_alice");
        String aliceToken = clientUtil.login("emp_alice");
        clientUtil.createUser("emp_bob");
        String bobToken = clientUtil.login("emp_bob");
        clientUtil.createUser("mgr_carol");
        String carolToken = clientUtil.login("mgr_carol");
        String adminToken = adminToken();

        // 1. User cannot be set as their own direct manager (400)
        Response selfMgr = target().path("/user/emp_alice").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("manager_username", "emp_alice")));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), selfMgr.getStatus());

        // 2. Starting default-leave-request BEFORE configuring direct manager / department -> succeeds (200) with UNASSIGNED steps
        Response noMgrResp = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", "default-leave-request")
                        .param("title", "Alice Leave (No Manager)")
                        .param("formData", "{\"leave_type\":\"Annual Leave\",\"leave_period\":{\"start\":\"2026-12-15T09:00\",\"end\":\"2026-12-16T17:00\"},\"deputy\":\"emp_bob\"}")));
        Assert.assertEquals(Response.Status.OK.getStatusCode(), noMgrResp.getStatus());
        String noMgrDocId = noMgrResp.readEntity(JsonObject.class).getString("document_id");
        JsonObject noMgrRoutes = target().path("/route").queryParam("documentId", noMgrDocId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken).get(JsonObject.class);
        JsonArray noMgrSteps = noMgrRoutes.getJsonArray("routes").getJsonObject(0).getJsonArray("steps");
        Assert.assertEquals("UNASSIGNED", noMgrSteps.getJsonObject(1).getJsonObject("target").getString("type"));
        Assert.assertEquals("UNASSIGNED", noMgrSteps.getJsonObject(2).getJsonObject("target").getString("type"));
        target().path("/document/" + noMgrDocId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);

        // 3. Configure mgr_carol as emp_alice's direct manager AND department manager of DeptOps (to verify auto-skip on default-leave-request)
        Response setMgr = target().path("/user/emp_alice").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("manager_username", "mgr_carol")));
        Assert.assertEquals(Response.Status.OK.getStatusCode(), setMgr.getStatus());
        target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "DeptOps")
                        .param("is_department", "true")
                        .param("manager_username", "mgr_carol")), JsonObject.class);
        target().path("/group/DeptOps").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "emp_alice")), JsonObject.class);

        // Verify GET /api/user returns manager_username for emp_alice
        JsonObject aliceInfo = target().path("/user").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .get(JsonObject.class);
        Assert.assertEquals("mgr_carol", aliceInfo.getString("manager_username"));

        // 4. Circular manager hierarchy (mgr_carol -> emp_alice -> mgr_carol) must be blocked (400)
        Response cycleMgr = target().path("/user/mgr_carol").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("manager_username", "emp_alice")));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), cycleMgr.getStatus());

        // 5. Self-assignment in FORM_USER (deputy = emp_alice) must be blocked (400 SelfAssignmentNotAllowed)
        Response selfDeputy = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", "default-leave-request")
                        .param("title", "Alice Self Deputy")
                        .param("formData", "{\"leave_type\":\"Annual Leave\",\"leave_period\":{\"start\":\"2026-12-15T09:00\",\"end\":\"2026-12-16T17:00\"},\"deputy\":\"emp_alice\"}")));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), selfDeputy.getStatus());
        Assert.assertEquals("SelfAssignmentNotAllowed", selfDeputy.readEntity(JsonObject.class).getString("type"));

        // 6. Valid 3-step default-leave-request: Step 1 -> emp_bob (Deputy), Step 2 -> mgr_carol (Direct Manager), Step 3 -> administrators (HR)
        JsonObject leaveStart = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", "default-leave-request")
                        .param("title", "Alice Annual Leave")
                        .param("formData", "{\"leave_type\":\"Annual Leave\",\"leave_period\":{\"start\":\"2026-12-15T09:00\",\"end\":\"2026-12-18T17:00\"},\"deputy\":\"emp_bob\"}")), JsonObject.class);
        String leaveDocId = leaveStart.getString("document_id");
        Assert.assertEquals("Deputy Confirmation", leaveStart.getJsonObject("route_step").getString("name"));
        Assert.assertEquals("emp_bob", leaveStart.getJsonObject("route_step").getJsonObject("target").getString("name"));

        // Step 1: emp_bob validates
        JsonObject step1Done = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                .post(Entity.form(new Form()
                        .param("documentId", leaveDocId)
                        .param("transition", "VALIDATED")
                        .param("comment", "I will cover for Alice")), JsonObject.class);
        Assert.assertEquals("Direct Manager Approval", step1Done.getJsonObject("route_step").getString("name"));
        Assert.assertEquals("mgr_carol", step1Done.getJsonObject("route_step").getJsonObject("target").getString("name"));

        // Step 2: mgr_carol approves -> Step 3 (Department Manager = mgr_carol, skip_if_same_as_previous=true) auto-skips to Step 4 (HR)!
        JsonObject step2Done = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, carolToken)
                .post(Entity.form(new Form()
                        .param("documentId", leaveDocId)
                        .param("transition", "APPROVED")
                        .param("comment", "Approved by manager")), JsonObject.class);
        Assert.assertEquals("HR Confirmation", step2Done.getJsonObject("route_step").getString("name"));
        Assert.assertEquals("HR", step2Done.getJsonObject("route_step").getJsonObject("target").getString("name"));

        // Verify Step 3 was recorded as SKIPPED
        JsonObject leaveRoutes = target().path("/route").queryParam("documentId", leaveDocId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken).get(JsonObject.class);
        JsonObject skippedStep = leaveRoutes.getJsonArray("routes").getJsonObject(0).getJsonArray("steps").getJsonObject(2);
        Assert.assertEquals("SKIPPED", skippedStep.getString("transition"));
        Assert.assertEquals("AUTO_SKIPPED_SAME_REVIEWER", skippedStep.getString("comment"));

        // Step 4: admin (member of default HR department group) validates with hr_verified=true
        Response step4Done = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("documentId", leaveDocId)
                        .param("transition", "VALIDATED")
                        .param("formData", "{\"hr_verified\":true,\"hr_note\":\"Recorded\"}")));
        Assert.assertEquals(Response.Status.OK.getStatusCode(), step4Done.getStatus());

        // Clean up
        target().path("/document/" + leaveDocId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
    }

    /**
     * Test workflow model categories and category filtering across /route/list and /route/records.
     */
    @Test
    public void testWorkflowCategoriesAndFiltering() {
        String adminToken = adminToken();

        // Create two models: one categorized ("Finance"), one uncategorized ("")
        String stepJson = "[{\"type\":\"VALIDATE\",\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}],\"target\":{\"name\":\"administrators\",\"type\":\"GROUP\"},\"name\":\"Review\"}]";
        JsonObject finModel = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "Expense Claim")
                        .param("category", "Finance")
                        .param("steps", stepJson)), JsonObject.class);
        String finModelId = finModel.getString("id");

        JsonObject uncatModel = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "General Memo")
                        .param("category", "   ")
                        .param("steps", stepJson)), JsonObject.class);
        String uncatModelId = uncatModel.getString("id");

        // Category longer than 100 chars must fail with 400
        StringBuilder tooLong = new StringBuilder();
        for (int i = 0; i < 105; i++) tooLong.append('A');
        Response invalidCat = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "Too Long Cat")
                        .param("category", tooLong.toString())
                        .param("steps", stepJson)));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), invalidCat.getStatus());

        // Start one workflow under each model
        JsonObject finRoute = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", finModelId)
                        .param("title", "Q4 Travel Expense")
                        .param("description", "Flight and hotel")), JsonObject.class);
        String finDocId = finRoute.getString("document_id");

        JsonObject uncatRoute = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", uncatModelId)
                        .param("title", "Office Notice")
                        .param("description", "General announcement")), JsonObject.class);
        String uncatDocId = uncatRoute.getString("document_id");

        // Filter /route/list by category=Finance
        JsonObject finList = target().path("/route/list")
                .queryParam("scope", "all")
                .queryParam("category", "Finance")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, finList.getInt("total"));
        Assert.assertEquals("Finance", finList.getJsonArray("items").getJsonObject(0).getString("route_category"));
        Assert.assertEquals("Q4 Travel Expense", finList.getJsonArray("items").getJsonObject(0).getString("document_title"));

        // Filter /route/records by category=Finance and category=__uncategorized__
        JsonObject finRecs = target().path("/route/records")
                .queryParam("category", "Finance")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, finRecs.getInt("total"));
        Assert.assertEquals("Finance", finRecs.getJsonArray("records").getJsonObject(0).getString("route_category"));

        JsonObject uncatRecs = target().path("/route/records")
                .queryParam("category", "__uncategorized__")
                .queryParam("q", "Office Notice")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, uncatRecs.getInt("total"));
        Assert.assertEquals("", uncatRecs.getJsonArray("records").getJsonObject(0).getString("route_category"));

        // Clean up
        target().path("/document/" + finDocId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
        target().path("/document/" + uncatDocId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
        target().path("/routemodel/" + finModelId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
        target().path("/routemodel/" + uncatModelId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
    }

    /**
     * Test GET /api/route/pending_count by username, email (case-insensitive), Bearer token,
     * self query, non-admin querying others (403), and nonexistent user (404).
     */
    @Test
    public void testPendingCountByUsernameAndEmail() {
        String adminToken = adminToken();
        clientUtil.createUser("pc_reviewer");
        String reviewerToken = clientUtil.login("pc_reviewer");
        clientUtil.createUser("pc_other");
        String otherToken = clientUtil.login("pc_other");

        // Create a route model targeting pc_reviewer
        String stepJson = "[{\"type\":\"VALIDATE\",\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}],\"target\":{\"name\":\"pc_reviewer\",\"type\":\"USER\"},\"name\":\"Check\"}]";
        JsonObject rm = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "Pending Count Test")
                        .param("steps", stepJson)), JsonObject.class);
        String rmId = rm.getString("id");

        // Initially 0 pending
        JsonObject before = target().path("/route/pending_count")
                .queryParam("username", "pc_reviewer")
                .request()
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .get(JsonObject.class);
        Assert.assertEquals("pc_reviewer", before.getString("username"));
        Assert.assertEquals(0, before.getInt("pending_count"));

        // Start 2 workflows targeting pc_reviewer
        JsonObject r1 = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "Pending Task 1")
                        .param("description", "Desc 1")), JsonObject.class);
        JsonObject r2 = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "Pending Task 2")
                        .param("description", "Desc 2")), JsonObject.class);
        String doc1Id = r1.getString("document_id");
        String doc2Id = r2.getString("document_id");

        // Admin queries by username (case-insensitive) via Bearer token -> 2
        JsonObject byUser = target().path("/route/pending_count")
                .queryParam("username", "PC_REVIEWER")
                .request()
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .get(JsonObject.class);
        Assert.assertEquals("pc_reviewer", byUser.getString("username"));
        Assert.assertEquals("pc_reviewer@docs.com", byUser.getString("email"));
        Assert.assertEquals(2, byUser.getInt("pending_count"));

        // Admin queries by email (case-insensitive) via Bearer token -> 2
        JsonObject byEmail = target().path("/route/pending_count")
                .queryParam("email", "PC_REVIEWER@DOCS.COM")
                .request()
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .get(JsonObject.class);
        Assert.assertEquals("pc_reviewer", byEmail.getString("username"));
        Assert.assertEquals(2, byEmail.getInt("pending_count"));

        // User queries self (omitting params) -> 2
        JsonObject selfResp = target().path("/route/pending_count")
                .request()
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken)
                .get(JsonObject.class);
        Assert.assertEquals("pc_reviewer", selfResp.getString("username"));
        Assert.assertEquals(2, selfResp.getInt("pending_count"));

        // Non-admin querying another user -> 403
        Response forbidden = target().path("/route/pending_count")
                .queryParam("username", "pc_reviewer")
                .request()
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + otherToken)
                .get();
        Assert.assertEquals(Response.Status.FORBIDDEN.getStatusCode(), forbidden.getStatus());

        // Nonexistent email -> 404
        Response notFound = target().path("/route/pending_count")
                .queryParam("email", "nobody@example.com")
                .request()
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .get();
        Assert.assertEquals(Response.Status.NOT_FOUND.getStatusCode(), notFound.getStatus());

        // Clean up
        target().path("/document/" + doc1Id).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
        target().path("/document/" + doc2Id).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
        target().path("/routemodel/" + rmId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
    }

    /**
     * Test admin reassignment of pending workflow steps (both current & future steps),
     * mandatory reason validation, non-admin 403, same-target 400, completed-step 400,
     * pending count transfer, reassign_logs audit trail, and PDF export.
     */
    @Test
    public void testAdminReassignRouteStep() {
        String adminToken = adminToken();
        clientUtil.createUser("ra_orig");
        String origToken = clientUtil.login("ra_orig");
        clientUtil.createUser("ra_new1");
        String new1Token = clientUtil.login("ra_new1");
        clientUtil.createUser("ra_new2");
        String new2Token = clientUtil.login("ra_new2");

        // Create a 2-step workflow model: Step 1 -> ra_orig, Step 2 -> ra_orig
        String stepsJson = "["
                + "{\"type\":\"VALIDATE\",\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}],\"target\":{\"name\":\"ra_orig\",\"type\":\"USER\"},\"name\":\"Step 1\"},"
                + "{\"type\":\"APPROVE\",\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}],\"target\":{\"name\":\"ra_orig\",\"type\":\"USER\"},\"name\":\"Step 2\"}"
                + "]";
        JsonObject rm = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "Reassign Test Flow")
                        .param("steps", stepsJson)), JsonObject.class);
        String rmId = rm.getString("id");

        // Start workflow
        JsonObject started = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "Reassign Demo Doc")
                        .param("description", "Testing step reassignment")), JsonObject.class);
        String docId = started.getString("document_id");
        JsonObject routesResp = target().path("/route")
                .queryParam("documentId", docId)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        String routeId = routesResp.getJsonArray("routes").getJsonObject(0).getString("id");

        // Fetch detail to get step IDs
        JsonObject detail = target().path("/route/" + routeId + "/detail").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        JsonArray steps = detail.getJsonArray("steps");
        String step1Id = steps.getJsonObject(0).getString("id");
        String step2Id = steps.getJsonObject(1).getString("id");

        // 1. Non-admin cannot reassign (403)
        Response nonAdmin = target().path("/route/step/" + step1Id + "/reassign").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, origToken)
                .post(Entity.form(new Form()
                        .param("targetType", "USER")
                        .param("targetName", "ra_new1")
                        .param("reason", "Trying without admin")));
        Assert.assertEquals(Response.Status.FORBIDDEN.getStatusCode(), nonAdmin.getStatus());

        // 2. Empty reason must fail (400)
        Response noReason = target().path("/route/step/" + step1Id + "/reassign").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("targetType", "USER")
                        .param("targetName", "ra_new1")
                        .param("reason", "   ")));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), noReason.getStatus());

        // 3. Reassigning to same target must fail (400 SameTargetNotAllowed)
        Response sameTarget = target().path("/route/step/" + step1Id + "/reassign").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("targetType", "USER")
                        .param("targetName", "ra_orig")
                        .param("reason", "Same user")));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), sameTarget.getStatus());
        Assert.assertEquals("SameTargetNotAllowed", sameTarget.readEntity(JsonObject.class).getString("type"));

        // 4. Admin reassigns Step 1 (current) from ra_orig -> ra_new1, and Step 2 (future) from ra_orig -> ra_new2
        JsonObject r1 = target().path("/route/step/" + step1Id + "/reassign").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("targetType", "USER")
                        .param("targetName", "ra_new1")
                        .param("reason", "Original reviewer on leave")), JsonObject.class);
        Assert.assertEquals("ok", r1.getString("status"));
        Assert.assertTrue(r1.getBoolean("is_current_step"));
        Assert.assertEquals("ra_new1", r1.getJsonObject("step").getJsonObject("target").getString("name"));
        Assert.assertEquals(1, r1.getJsonObject("step").getJsonArray("reassign_logs").size());
        Assert.assertEquals("Original reviewer on leave",
                r1.getJsonObject("step").getJsonArray("reassign_logs").getJsonObject(0).getString("reason"));

        JsonObject r2 = target().path("/route/step/" + step2Id + "/reassign").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("targetType", "USER")
                        .param("targetName", "ra_new2")
                        .param("reason", "Department manager changed")), JsonObject.class);
        Assert.assertEquals("ok", r2.getString("status"));
        Assert.assertFalse(r2.getBoolean("is_current_step"));
        Assert.assertEquals("ra_new2", r2.getJsonObject("step").getJsonObject("target").getString("name"));

        // 5. Verify pending count transferred from ra_orig (0) to ra_new1 (1)
        JsonObject origCount = target().path("/route/pending_count")
                .queryParam("username", "ra_orig")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals(0, origCount.getInt("pending_count"));

        JsonObject new1Count = target().path("/route/pending_count")
                .queryParam("username", "ra_new1")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, new1Count.getInt("pending_count"));

        // 6. ra_new1 validates Step 1 -> advances to Step 2 (ra_new2)
        JsonObject step1Done = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, new1Token)
                .post(Entity.form(new Form()
                        .param("documentId", docId)
                        .param("transition", "VALIDATED")
                        .param("comment", "Reviewed by deputy")), JsonObject.class);
        Assert.assertEquals("Step 2", step1Done.getJsonObject("route_step").getString("name"));
        Assert.assertEquals("ra_new2", step1Done.getJsonObject("route_step").getJsonObject("target").getString("name"));

        // 7. Reassigning already-completed Step 1 must fail (400 StepAlreadyCompleted)
        Response alreadyDone = target().path("/route/step/" + step1Id + "/reassign").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("targetType", "USER")
                        .param("targetName", "ra_orig")
                        .param("reason", "Too late")));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), alreadyDone.getStatus());
        Assert.assertEquals("StepAlreadyCompleted", alreadyDone.readEntity(JsonObject.class).getString("type"));

        // 8. ra_new2 approves Step 2 and PDF export succeeds with reassignment logs
        Response step2Done = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, new2Token)
                .post(Entity.form(new Form()
                        .param("documentId", docId)
                        .param("transition", "APPROVED")
                        .param("comment", "Final approval")));
        Assert.assertEquals(Response.Status.OK.getStatusCode(), step2Done.getStatus());

        Response pdfResp = target().path("/route/export")
                .queryParam("routeId", routeId)
                .queryParam("lang", "zh_TW")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get();
        Assert.assertEquals(Response.Status.OK.getStatusCode(), pdfResp.getStatus());
        byte[] pdfBytes = pdfResp.readEntity(byte[].class);
        Assert.assertEquals("%PDF-", new String(pdfBytes, 0, 5, java.nio.charset.StandardCharsets.US_ASCII));

        // Clean up
        target().path("/document/" + docId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
        target().path("/routemodel/" + rmId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
    }

    /**
     * Test enriched /acl/target/search (email + non-common groups + email search)
     * and show_in_summary fields returned in /route/list summary_fields.
     */
    @Test
    public void testUserTargetSearchMetadataAndListSummaryFields() {
        String adminToken = adminToken();
        clientUtil.createUser("utp_user1");

        // Create a department group and add utp_user1
        target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "Engineering")), JsonObject.class);
        target().path("/group/Engineering").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "utp_user1")), JsonObject.class);

        // Search by email substring via /acl/target/search
        JsonObject searchResp = target().path("/acl/target/search")
                .queryParam("search", "utp_user1@docs.com")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        JsonArray users = searchResp.getJsonArray("users");
        Assert.assertEquals(1, users.size());
        JsonObject u = users.getJsonObject(0);
        Assert.assertEquals("utp_user1", u.getString("name"));
        Assert.assertEquals("utp_user1@docs.com", u.getString("email"));
        JsonArray groups = u.getJsonArray("groups");
        Assert.assertTrue(groups.toString().contains("Engineering"));
        Assert.assertFalse(groups.toString().toLowerCase().contains("\"common\""));

        // Create workflow model with 2 summary fields + 1 non-summary field
        String formFieldsJson = "["
                + "{\"key\":\"expense_type\",\"type\":\"SELECT\",\"label\":\"Expense Type\",\"required\":true,\"show_in_summary\":true,\"options\":[\"Travel\",\"Software\"]},"
                + "{\"key\":\"amount\",\"type\":\"NUMBER\",\"label\":\"Amount\",\"unit\":\"TWD\",\"required\":true,\"show_in_summary\":true},"
                + "{\"key\":\"secret_note\",\"type\":\"TEXT\",\"label\":\"Internal Note\",\"required\":false,\"show_in_summary\":false}"
                + "]";
        String stepsJson = "[{\"type\":\"VALIDATE\",\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}],\"target\":{\"name\":\"administrators\",\"type\":\"GROUP\"},\"name\":\"Check\"}]";
        JsonObject rm = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "Summary Test Flow")
                        .param("form_fields", formFieldsJson)
                        .param("steps", stepsJson)), JsonObject.class);
        String rmId = rm.getString("id");

        JsonObject started = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "Biz Trip Q4")
                        .param("formData", "{\"expense_type\":\"Travel\",\"amount\":12500,\"secret_note\":\"Hidden\"}")), JsonObject.class);
        String docId = started.getString("document_id");

        // Verify /route/list returns only the 2 show_in_summary fields
        JsonObject listResp = target().path("/route/list")
                .queryParam("scope", "all")
                .queryParam("q", "Biz Trip Q4")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, listResp.getInt("total"));
        JsonArray summaryFields = listResp.getJsonArray("items").getJsonObject(0).getJsonArray("summary_fields");
        Assert.assertEquals(2, summaryFields.size());
        Assert.assertEquals("Expense Type", summaryFields.getJsonObject(0).getString("label"));
        Assert.assertEquals("Travel", summaryFields.getJsonObject(0).getString("value"));
        Assert.assertEquals("Amount", summaryFields.getJsonObject(1).getString("label"));
        Assert.assertTrue(summaryFields.getJsonObject(1).getString("value").contains("12500"));

        // Clean up
        target().path("/document/" + docId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
        target().path("/routemodel/" + rmId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
    }

    /**
     * Test DB v55 features:
     * 1) Delegated Workflow Manager Groups (config_workflow_managers, model CRUD/ACL, scope=all, step reassignment)
     * 2) Workflow Model Header & Footer (snapshot isolation + PDF export with repeating header/footer)
     * 3) Per-round Public Unauthenticated PDF Share Link (finished-only guard, inline PDF, revoke -> 404, 403 unauthorized)
     */
    @Test
    public void testShareLinkHeaderFooterAndWorkflowManagerGroups() throws Exception {
        String adminToken = adminToken();
        clientUtil.createUser("wf_mgr_user");
        String mgrToken = clientUtil.login("wf_mgr_user");
        clientUtil.createUser("wf_init_user");
        String initToken = clientUtil.login("wf_init_user");
        clientUtil.createUser("wf_rev_user");
        String revToken = clientUtil.login("wf_rev_user");
        clientUtil.createUser("wf_other_user");
        String otherToken = clientUtil.login("wf_other_user");

        // 1. Create group WFManagers and add wf_mgr_user
        target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "WFManagers")), JsonObject.class);
        JsonObject allGroups = target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        String wfMgrGroupId = null;
        for (int i = 0; i < allGroups.getJsonArray("groups").size(); i++) {
            JsonObject g = allGroups.getJsonArray("groups").getJsonObject(i);
            if ("WFManagers".equals(g.getString("name"))) {
                wfMgrGroupId = g.getString("id");
                break;
            }
        }
        Assert.assertNotNull(wfMgrGroupId);
        target().path("/group/WFManagers").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "wf_mgr_user")), JsonObject.class);

        // Configure WFManagers as Workflow Manager Group (ADMIN only)
        Response nonAdminCfg = target().path("/app/config_workflow_managers").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken)
                .post(Entity.form(new Form().param("group_ids", wfMgrGroupId)));
        Assert.assertEquals(Response.Status.FORBIDDEN.getStatusCode(), nonAdminCfg.getStatus());

        Response adminCfg = target().path("/app/config_workflow_managers").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("group_ids", wfMgrGroupId)));
        Assert.assertEquals(Response.Status.OK.getStatusCode(), adminCfg.getStatus());

        JsonObject cfgGet = target().path("/app/config_workflow_managers").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertTrue(cfgGet.getJsonArray("group_ids").toString().contains(wfMgrGroupId));

        // Verify GET /api/user exposes can_manage_workflows correctly
        JsonObject mgrUserInfo = target().path("/user").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken)
                .get(JsonObject.class);
        Assert.assertTrue(mgrUserInfo.getBoolean("can_manage_workflows"));

        JsonObject otherUserInfo = target().path("/user").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, otherToken)
                .get(JsonObject.class);
        Assert.assertFalse(otherUserInfo.getBoolean("can_manage_workflows"));

        // 2. Non-manager cannot create route model (403); Delegated manager CAN create route model with header & footer
        String stepsJson = "[{\"type\":\"APPROVE\",\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}],\"target\":{\"name\":\"wf_rev_user\",\"type\":\"USER\"},\"name\":\"Manager Review\"}]";
        Response forbiddenRm = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, otherToken)
                .put(Entity.form(new Form().param("name", "Unauthorized Flow").param("steps", stepsJson)));
        Assert.assertEquals(Response.Status.FORBIDDEN.getStatusCode(), forbiddenRm.getStatus());

        JsonObject rm = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken)
                .put(Entity.form(new Form()
                        .param("name", "Header Footer Flow")
                        .param("header", "FormosaBear Corp.\nOfficial Approval Form")
                        .param("footer", "Confidential - Internal Use Only")
                        .param("steps", stepsJson)), JsonObject.class);
        String rmId = rm.getString("id");
        Assert.assertNotNull(rmId);

        // Delegated manager can grant READ ACL on the route model to wf_init_user
        Response aclResp = target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken)
                .put(Entity.form(new Form()
                        .param("source", rmId)
                        .param("perm", "READ")
                        .param("target", "wf_init_user")
                        .param("type", "USER")));
        Assert.assertEquals(Response.Status.OK.getStatusCode(), aclResp.getStatus());

        // 3. wf_init_user starts a route -> verify header/footer snapshotted
        JsonObject started = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "Budget Approval #55")
                        .param("description", "Please approve Q1 budget")), JsonObject.class);
        String docId = started.getString("document_id");
        JsonObject docRoutes = target().path("/route")
                .queryParam("documentId", docId)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .get(JsonObject.class);
        JsonObject routeObj = docRoutes.getJsonArray("routes").getJsonObject(0);
        String routeId = routeObj.getString("id");
        String stepId = routeObj.getJsonArray("steps").getJsonObject(0).getString("id");
        Assert.assertEquals("FormosaBear Corp.\nOfficial Approval Form", routeObj.getString("header"));
        Assert.assertEquals("Confidential - Internal Use Only", routeObj.getString("footer"));

        // Update route model header/footer -> existing route snapshot must remain unchanged
        target().path("/routemodel/" + rmId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken)
                .post(Entity.form(new Form()
                        .param("name", "Header Footer Flow")
                        .param("header", "UPDATED HEADER v2")
                        .param("footer", "UPDATED FOOTER v2")
                        .param("steps", stepsJson)), JsonObject.class);

        JsonObject detailBefore = target().path("/route/" + routeId + "/detail").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .get(JsonObject.class);
        Assert.assertEquals("FormosaBear Corp.\nOfficial Approval Form", detailBefore.getString("header"));
        Assert.assertEquals("Confidential - Internal Use Only", detailBefore.getString("footer"));
        Assert.assertFalse("can_manage_share must be false while route is PENDING", detailBefore.getBoolean("can_manage_share"));

        // 4. While PENDING: share link toggle MUST fail with 400 RouteNotFinished
        Response pendingShare = target().path("/route/" + routeId + "/share").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .post(Entity.form(new Form().param("enabled", "true")));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), pendingShare.getStatus());
        Assert.assertEquals("RouteNotFinished", pendingShare.readEntity(JsonObject.class).getString("type"));

        // 5. Delegated workflow manager can view scope=all and reassign pending step from wf_rev_user -> wf_other_user
        JsonObject allList = target().path("/route/list")
                .queryParam("scope", "all")
                .queryParam("q", "Budget Approval #55")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, allList.getInt("total"));

        Response initReassignForbidden = target().path("/route/step/" + stepId + "/reassign").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .post(Entity.form(new Form()
                        .param("targetType", "USER")
                        .param("targetName", "wf_other_user")));
        Assert.assertEquals(Response.Status.FORBIDDEN.getStatusCode(), initReassignForbidden.getStatus());

        Response mgrReassign = target().path("/route/step/" + stepId + "/reassign").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken)
                .post(Entity.form(new Form()
                        .param("targetType", "USER")
                        .param("targetName", "wf_other_user")
                        .param("reason", "Delegated manager reassigned")));
        Assert.assertEquals(Response.Status.OK.getStatusCode(), mgrReassign.getStatus());

        // 6. wf_other_user approves -> route becomes COMPLETED
        Response approveResp = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, otherToken)
                .post(Entity.form(new Form()
                        .param("documentId", docId)
                        .param("transition", "APPROVED")
                        .param("comment", "Approved!")));
        Assert.assertEquals(Response.Status.OK.getStatusCode(), approveResp.getStatus());

        // 7. Share link authorization & unauthenticated inline PDF export
        // Third-party user cannot toggle share (403)
        Response unauthShare = target().path("/route/" + routeId + "/share").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, revToken)
                .post(Entity.form(new Form().param("enabled", "true")));
        Assert.assertEquals(Response.Status.FORBIDDEN.getStatusCode(), unauthShare.getStatus());

        // Initiator enables share -> receives 32-char hex token
        JsonObject shareOn = target().path("/route/" + routeId + "/share").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .post(Entity.form(new Form().param("enabled", "true")), JsonObject.class);
        String shareToken = shareOn.getString("share_token");
        Assert.assertNotNull(shareToken);
        Assert.assertEquals(32, shareToken.length());

        // Unauthenticated GET /api/route/export?shareToken=<token> returns 200 inline PDF
        Response publicPdf = target().path("/route/export")
                .queryParam("shareToken", shareToken)
                .queryParam("lang", "zh_TW")
                .request()
                .get();
        Assert.assertEquals(Response.Status.OK.getStatusCode(), publicPdf.getStatus());
        String contentDisp = publicPdf.getHeaderString(HttpHeaders.CONTENT_DISPOSITION);
        Assert.assertNotNull(contentDisp);
        Assert.assertTrue("Public share PDF should use inline disposition", contentDisp.startsWith("inline;"));
        byte[] pdfBytes = publicPdf.readEntity(byte[].class);
        Assert.assertEquals("%PDF-", new String(pdfBytes, 0, 5, java.nio.charset.StandardCharsets.US_ASCII));

        // Initiator disables share -> old token immediately returns 404
        JsonObject shareOff = target().path("/route/" + routeId + "/share").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .post(Entity.form(new Form().param("enabled", "false")), JsonObject.class);
        Assert.assertFalse(shareOff.getBoolean("enabled"));
        Assert.assertTrue(shareOff.getString("share_token").isEmpty());

        Response revokedPdf = target().path("/route/export")
                .queryParam("shareToken", shareToken)
                .request()
                .get();
        Assert.assertEquals(Response.Status.NOT_FOUND.getStatusCode(), revokedPdf.getStatus());

        // Delegated manager can also enable and disable share on finished route
        JsonObject mgrShareOn = target().path("/route/" + routeId + "/share").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrToken)
                .post(Entity.form(new Form().param("enabled", "true")), JsonObject.class);
        Assert.assertEquals(32, mgrShareOn.getString("share_token").length());

        // 8. Clean up
        target().path("/app/config_workflow_managers").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()));
        target().path("/document/" + docId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
        target().path("/routemodel/" + rmId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
    }

    /**
     * Test DB v56 features:
     * 1) Department groups (is_department, manager_username without requiring membership, parent cycle guard)
     * 2) Multi-department selection (Scheme C: N=0 -> UNASSIGNED, N=2 -> DepartmentRequired + departmentGroupId snapshot)
     * 3) Parent department escalation (skipping self-manager / missing manager up parentId; top-level -> UNASSIGNED)
     * 4) Unassigned summary count, All Workflows unassignedOnly filter, admin reassign from UNASSIGNED, and PDF export
     */
    @Test
    public void testDepartmentManagerEscalationUnassignedAndAutoSkip() throws Exception {
        String adminToken = adminToken();
        clientUtil.createUser("dm_vp");
        String vpToken = clientUtil.login("dm_vp");
        clientUtil.createUser("dm_lead");
        String leadToken = clientUtil.login("dm_lead");
        clientUtil.createUser("dm_emp");
        String empToken = clientUtil.login("dm_emp");
        clientUtil.createUser("dm_nodept");
        String noDeptToken = clientUtil.login("dm_nodept");

        // 1. Create parent department DivTech (manager: dm_vp, who is NOT a member!) and child departments DeptRD (manager: dm_lead) & DeptAI (no manager)
        target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "DivTech")
                        .param("org_level", "3")
                        .param("manager_username", "dm_vp")), JsonObject.class);
        target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "DeptRD")
                        .param("parent", "DivTech")
                        .param("is_department", "true")
                        .param("manager_username", "dm_lead")), JsonObject.class);
        target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "DeptAI")
                        .param("parent", "DivTech")
                        .param("is_department", "true")), JsonObject.class);

        // Verify circular parent group hierarchy (DivTech -> DeptRD -> DivTech) is blocked (400 GroupCycleNotAllowed)
        Response cycleGrp = target().path("/group/DivTech").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("name", "DivTech")
                        .param("parent", "DeptRD")
                        .param("org_level", "3")
                        .param("manager_username", "dm_vp")));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), cycleGrp.getStatus());
        Assert.assertEquals("GroupCycleNotAllowed", cycleGrp.readEntity(JsonObject.class).getString("type"));

        // Add dm_emp to BOTH DeptRD and DeptAI (N=2), and add dm_lead to DeptRD (N=1) and dm_vp to DivTech (N=1)
        target().path("/group/DeptRD").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "dm_emp")), JsonObject.class);
        target().path("/group/DeptAI").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "dm_emp")), JsonObject.class);
        target().path("/group/DeptRD").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "dm_lead")), JsonObject.class);
        target().path("/group/DivTech").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "dm_vp")), JsonObject.class);

        // Verify GET /api/user returns direct departments (non-recursive: dm_lead has ONLY DeptRD, not DivTech!)
        JsonObject leadInfo = target().path("/user").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, leadToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, leadInfo.getJsonArray("departments").size());
        Assert.assertEquals("DeptRD", leadInfo.getJsonArray("departments").getJsonObject(0).getString("name"));

        JsonObject empInfo = target().path("/user").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, empToken)
                .get(JsonObject.class);
        JsonArray empDepts = empInfo.getJsonArray("departments");
        Assert.assertEquals(2, empDepts.size());
        String deptRdId = null;
        String deptAiId = null;
        for (int i = 0; i < empDepts.size(); i++) {
            JsonObject d = empDepts.getJsonObject(i);
            if ("DeptRD".equals(d.getString("name"))) deptRdId = d.getString("id");
            if ("DeptAI".equals(d.getString("name"))) deptAiId = d.getString("id");
        }
        Assert.assertNotNull(deptRdId);
        Assert.assertNotNull(deptAiId);

        // 2. Create a 1-step DEPARTMENT_MANAGER workflow model (with skip_if_same_as_previous + header/footer) accessible to all users
        String stepsJson = "[{\"type\":\"APPROVE\",\"skip_if_same_as_previous\":false,\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}],\"target\":{\"name\":\"DEPARTMENT_MANAGER\",\"type\":\"DEPARTMENT_MANAGER\"},\"name\":\"Dept Manager Signoff\"}]";
        JsonObject rm = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "Dept Expense Flow")
                        .param("header", "Dept Header")
                        .param("footer", "Dept Footer")
                        .param("steps", stepsJson)), JsonObject.class);
        String rmId = rm.getString("id");
        target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("source", rmId).param("perm", "READ").param("target", "common").param("type", "GROUP")), JsonObject.class);

        // 3. N = 0 (dm_nodept) -> allowed to start, step enters UNASSIGNED
        JsonObject noDeptStart = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, noDeptToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "No Dept Expense")
                        .param("description", "Submitted without department")), JsonObject.class);
        String noDeptDocId = noDeptStart.getString("document_id");
        Assert.assertEquals("UNASSIGNED", noDeptStart.getJsonObject("route_step").getJsonObject("target").getString("type"));

        // Verify GET /api/route/summary returns unassigned_count >= 1 for admin and 0 for normal user
        JsonObject adminSummary = target().path("/route/summary").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).get(JsonObject.class);
        Assert.assertTrue(adminSummary.getInt("unassigned_count") >= 1);
        JsonObject empSummary = target().path("/route/summary").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, empToken).get(JsonObject.class);
        Assert.assertEquals(0, empSummary.getInt("unassigned_count"));

        // Verify GET /api/route/list?scope=all&unassignedOnly=true finds the unassigned route
        JsonObject unassignedList = target().path("/route/list")
                .queryParam("scope", "all")
                .queryParam("unassignedOnly", "true")
                .queryParam("q", "No Dept Expense")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, unassignedList.getInt("total"));
        Assert.assertTrue(unassignedList.getJsonArray("items").getJsonObject(0).getBoolean("current_step_unassigned"));

        // Admin reassigns the UNASSIGNED step to dm_vp -> succeeds (200) and dm_vp can approve
        String noDeptStepId = noDeptStart.getJsonObject("route_step").getString("id");
        Response reassignOk = target().path("/route/step/" + noDeptStepId + "/reassign").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("targetType", "USER")
                        .param("targetName", "dm_vp")
                        .param("reason", "Manual assignment for unassigned dept")));
        Assert.assertEquals(Response.Status.OK.getStatusCode(), reassignOk.getStatus());

        // 4. N = 2 (dm_emp) without departmentGroupId -> 400 DepartmentRequired
        Response missingDept = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, empToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "Emp Missing Dept")
                        .param("description", "Forgot dept")));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), missingDept.getStatus());
        Assert.assertEquals("DepartmentRequired", missingDept.readEntity(JsonObject.class).getString("type"));

        // N = 2 picking DeptRD -> resolves directly to dm_lead and snapshots department_name = DeptRD
        JsonObject empRdStart = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, empToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "Emp RD Expense")
                        .param("description", "RD purchase")
                        .param("departmentGroupId", deptRdId)), JsonObject.class);
        String empRdDocId = empRdStart.getString("document_id");
        Assert.assertEquals("dm_lead", empRdStart.getJsonObject("route_step").getJsonObject("target").getString("name"));
        JsonObject rdRoutes = target().path("/route").queryParam("documentId", empRdDocId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, empToken).get(JsonObject.class);
        Assert.assertEquals("DeptRD", rdRoutes.getJsonArray("routes").getJsonObject(0).getString("department_name"));

        // N = 2 picking DeptAI (no manager) -> escalates up parentId to DivTech's manager (dm_vp)!
        JsonObject empAiStart = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, empToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "Emp AI Expense")
                        .param("description", "AI purchase")
                        .param("departmentGroupId", deptAiId)), JsonObject.class);
        String empAiDocId = empAiStart.getString("document_id");
        Assert.assertEquals("dm_vp", empAiStart.getJsonObject("route_step").getJsonObject("target").getString("name"));

        // 5. DeptRD manager (dm_lead) submits -> skips self and escalates to DivTech manager (dm_vp)!
        JsonObject leadStart = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, leadToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "Lead Self Expense")
                        .param("description", "Manager request")), JsonObject.class);
        String leadDocId = leadStart.getString("document_id");
        Assert.assertEquals("dm_vp", leadStart.getJsonObject("route_step").getJsonObject("target").getString("name"));

        // 6. Top-level DivTech manager (dm_vp) submits -> no parent above -> UNASSIGNED!
        JsonObject vpStart = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, vpToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "VP Top Expense")
                        .param("description", "Top manager request")), JsonObject.class);
        String vpDocId = vpStart.getString("document_id");
        Assert.assertEquals("UNASSIGNED", vpStart.getJsonObject("route_step").getJsonObject("target").getString("type"));

        // 7. Export PDF for route with department_name & UNASSIGNED -> valid %PDF-
        Response pdfResp = target().path("/route/export")
                .queryParam("documentId", vpDocId)
                .queryParam("lang", "zh_TW")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, vpToken)
                .get();
        Assert.assertEquals(Response.Status.OK.getStatusCode(), pdfResp.getStatus());
        byte[] pdfBytes = pdfResp.readEntity(byte[].class);
        Assert.assertEquals("%PDF-", new String(pdfBytes, 0, 5, java.nio.charset.StandardCharsets.US_ASCII));

        // 7b. Verify admin can cancel another user's active workflow even without WRITE ACL, while unauthorized third party gets 404
        Response unauthCancel = target().path("/route")
                .queryParam("documentId", vpDocId)
                .queryParam("comment", "Unauthorized cancel")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, empToken)
                .delete();
        Assert.assertEquals(Response.Status.FORBIDDEN.getStatusCode(), unauthCancel.getStatus());

        Response adminCancel = target().path("/route")
                .queryParam("documentId", vpDocId)
                .queryParam("comment", "Admin cancelled stuck workflow")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete();
        Assert.assertEquals(Response.Status.OK.getStatusCode(), adminCancel.getStatus());

        // 8. Clean up
        target().path("/document/" + noDeptDocId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
        target().path("/document/" + empRdDocId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
        target().path("/document/" + empAiDocId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
        target().path("/document/" + leadDocId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
        target().path("/document/" + vpDocId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
        target().path("/routemodel/" + rmId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
    }

    /**
     * Test offboarding asset transfer: inherited 0-file workflows appear in recipient's
     * "Started by Me" (initiated) list and recipient can toggle public PDF share links.
     */
    @Test
    public void testOffboardingTransferWorkflowVisibilityAndShare() {
        String adminToken = adminToken();
        clientUtil.createUser("off_src");
        String srcToken = clientUtil.login("off_src");
        clientUtil.createUser("off_dst");
        String dstToken = clientUtil.login("off_dst");

        String stepsJson = "[{\"type\":\"VALIDATE\",\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}],\"target\":{\"name\":\"administrators\",\"type\":\"GROUP\"},\"name\":\"Admin Check\"}]";
        JsonObject rm = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "Offboard Flow").param("steps", stepsJson)), JsonObject.class);
        String rmId = rm.getString("id");
        target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("source", rmId).param("perm", "READ").param("target", "common").param("type", "GROUP")), JsonObject.class);

        // off_src starts a 0-file workflow and admin completes it
        JsonObject started = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, srcToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "Offboard Zero-File Request")
                        .param("description", "Handover check")), JsonObject.class);
        String docId = started.getString("document_id");
        target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("documentId", docId).param("transition", "VALIDATED")), JsonObject.class);

        // Admin transfers off_src -> off_dst
        Response transferResp = target().path("/user/off_src/transfer").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("target_username", "off_dst")));
        Assert.assertEquals(Response.Status.OK.getStatusCode(), transferResp.getStatus());

        // off_dst sees the inherited 0-file workflow in /route/list?scope=initiated
        JsonObject dstInitList = target().path("/route/list")
                .queryParam("scope", "initiated")
                .queryParam("q", "Offboard Zero-File Request")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, dstToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, dstInitList.getInt("total"));
        String routeId = dstInitList.getJsonArray("items").getJsonObject(0).getString("route_id");

        // off_dst can view detail with can_manage_share=true and toggle share link
        JsonObject detail = target().path("/route/" + routeId + "/detail").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, dstToken)
                .get(JsonObject.class);
        Assert.assertTrue(detail.getBoolean("can_manage_share"));
        JsonObject shareOn = target().path("/route/" + routeId + "/share").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, dstToken)
                .post(Entity.form(new Form().param("enabled", "true")), JsonObject.class);
        Assert.assertEquals(32, shareOn.getString("share_token").length());

        // Clean up
        target().path("/document/" + docId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
        target().path("/routemodel/" + rmId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
    }

    /**
     * Tests DB v57 features:
     * 1. DCC department group & default-document-review require_files enforcement
     * 2. APPROVE allow_reject toggle & dynamic return-to-step preserving audit history and completing as COMPLETED
     * 3. Reviewer self-reassign (allow_reassign=true) to both USER and GROUP
     * 4. Cancel workflow restricted to initiator/admin/wf-manager with mandatory reason
     */
    @Test
    public void testRejectReturnToStepReviewerReassignRequireFilesAndCancelAudit() throws Exception {
        String adminToken = adminToken();

        // 1. Verify DCC group exists and defaults to Functional/Role group (org_level = 0) in DB v58
        JsonObject dccGroup = target().path("/group/DCC").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals("DCC", dccGroup.getString("name"));
        Assert.assertEquals(0, dccGroup.getInt("org_level"));
        Assert.assertFalse(dccGroup.getBoolean("is_department"));

        // 2. Create users & a target group for reviewer transfer
        clientUtil.createUser("v57_init");
        String initToken = clientUtil.login("v57_init");
        clientUtil.createUser("v57_rev1");
        String rev1Token = clientUtil.login("v57_rev1");
        clientUtil.createUser("v57_rev2");
        String rev2Token = clientUtil.login("v57_rev2");
        clientUtil.createUser("v57_rev3");
        String rev3Token = clientUtil.login("v57_rev3");
        clientUtil.createUser("v57_writer");
        String writerToken = clientUtil.login("v57_writer");

        target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "v57_qa_team")), JsonObject.class);
        target().path("/group/v57_qa_team").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "v57_rev3")), JsonObject.class);

        // 3. Starting default-document-review with 0 files -> 400 RouteFilesRequired
        Response zeroFileResp = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", "default-document-review")
                        .param("title", "ISO Doc Without File")
                        .param("formData", "{\"doc_type\":\"ISO9001\"}")));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), zeroFileResp.getStatus());

        // 4. VALIDATE step cannot enable allow_reject
        String badValidateSteps = "[{\"type\":\"VALIDATE\",\"allow_reject\":true,\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}],\"target\":{\"name\":\"v57_rev1\",\"type\":\"USER\"},\"name\":\"Bad Validate\"}]";
        Response badModelResp = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "Bad Validate Reject").param("steps", badValidateSteps)));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), badModelResp.getStatus());

        // 5. Create 3-step workflow:
        //    Step 1: VALIDATE (v57_rev1, allow_reassign=true)
        //    Step 2: APPROVE (v57_rev2, allow_reject=true, allow_reassign=false)
        //    Step 3: APPROVE (v57_rev3, allow_reject=false, allow_reassign=false)
        String stepsJson = "["
                + "{\"type\":\"VALIDATE\",\"allow_reassign\":true,\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}],\"target\":{\"name\":\"v57_rev1\",\"type\":\"USER\"},\"name\":\"Step 1 Check\"},"
                + "{\"type\":\"APPROVE\",\"allow_reject\":true,\"allow_reassign\":false,\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}],\"target\":{\"name\":\"v57_rev2\",\"type\":\"USER\"},\"name\":\"Step 2 Review\"},"
                + "{\"type\":\"APPROVE\",\"allow_reject\":false,\"allow_reassign\":false,\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}],\"target\":{\"name\":\"v57_rev3\",\"type\":\"USER\"},\"name\":\"Step 3 Final\"}"
                + "]";
        JsonObject rm = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "V57 Full Test").param("steps", stepsJson)), JsonObject.class);
        String rmId = rm.getString("id");
        target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("source", rmId).param("perm", "READ").param("target", "common").param("type", "GROUP")), JsonObject.class);

        // Start workflow
        JsonObject started = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "V57 Bounce & Transfer Test")
                        .param("description", "Testing v57 rules")), JsonObject.class);
        String docId = started.getString("document_id");
        String step1Id = started.getJsonObject("route_step").getString("id");

        // 6. Reviewer v57_rev1 transfers Step 1 to USER v57_rev2 (allowed because allow_reassign=true)
        JsonObject transferUserResp = target().path("/route/step/" + step1Id + "/reassign").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, rev1Token)
                .post(Entity.form(new Form()
                        .param("targetType", "USER")
                        .param("targetName", "v57_rev2")
                        .param("reason", "Out of office, handing to rev2")), JsonObject.class);
        Assert.assertEquals("ok", transferUserResp.getString("status"));

        // 7. New assignee v57_rev2 transfers Step 1 again to GROUP v57_qa_team (chained transfer to GROUP!)
        JsonObject transferGroupResp = target().path("/route/step/" + step1Id + "/reassign").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, rev2Token)
                .post(Entity.form(new Form()
                        .param("targetType", "GROUP")
                        .param("targetName", "v57_qa_team")
                        .param("reason", "Delegating to QA team")), JsonObject.class);
        Assert.assertEquals("ok", transferGroupResp.getString("status"));

        // 8. Member v57_rev3 of v57_qa_team validates Step 1 -> advances to Step 2 (v57_rev2)
        target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, rev3Token)
                .post(Entity.form(new Form()
                        .param("documentId", docId)
                        .param("transition", "VALIDATED")
                        .param("comment", "QA checked")), JsonObject.class);

        // 9. Step 2 (allow_reassign=false): v57_rev2 cannot self-reassign -> 403
        JsonObject routesAfterS1 = target().path("/route").queryParam("documentId", docId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken).get(JsonObject.class);
        String step2Id = routesAfterS1.getJsonArray("routes").getJsonObject(0).getJsonArray("steps").getJsonObject(1).getString("id");
        Response forbiddenReassign = target().path("/route/step/" + step2Id + "/reassign").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, rev2Token)
                .post(Entity.form(new Form().param("targetType", "USER").param("targetName", "v57_rev1").param("reason", "Nope")));
        Assert.assertEquals(Response.Status.FORBIDDEN.getStatusCode(), forbiddenReassign.getStatus());

        // 10. Step 2 (allow_reject=true): rejecting without comment -> 400 ValidationError
        Response rejectNoComment = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, rev2Token)
                .post(Entity.form(new Form()
                        .param("documentId", docId)
                        .param("transition", "REJECTED")
                        .param("returnToStepId", step1Id)));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), rejectNoComment.getStatus());

        // Step 2 (allow_reject=true): v57_rev2 REJECTS and returns to Step 1 (GROUP v57_qa_team -> allowed)
        JsonObject returned = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, rev2Token)
                .post(Entity.form(new Form()
                        .param("documentId", docId)
                        .param("transition", "REJECTED")
                        .param("comment", "Please re-check")
                        .param("returnToStepId", step1Id)), JsonObject.class);
        Assert.assertEquals("Step 1 Check", returned.getJsonObject("route_step").getString("name"));

        // Verify returning to a USER step targeting oneself -> 400 ReturnToSelfNotAllowed
        String selfSteps = "["
                + "{\"type\":\"VALIDATE\",\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}],\"target\":{\"name\":\"v57_rev2\",\"type\":\"USER\"},\"name\":\"Self Step 1\"},"
                + "{\"type\":\"APPROVE\",\"allow_reject\":true,\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}],\"target\":{\"name\":\"v57_rev2\",\"type\":\"USER\"},\"name\":\"Self Step 2\"}"
                + "]";
        JsonObject selfRm = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "V57 Self Return Guard").param("steps", selfSteps)), JsonObject.class);
        String selfRmId = selfRm.getString("id");
        JsonObject selfStarted = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("routeModelId", selfRmId).param("title", "Self Return Test").param("description", "Check guard")), JsonObject.class);
        String selfDocId = selfStarted.getString("document_id");
        String selfStep1Id = selfStarted.getJsonObject("route_step").getString("id");
        target().path("/route/validate").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, rev2Token)
                .post(Entity.form(new Form().param("documentId", selfDocId).param("transition", "VALIDATED")), JsonObject.class);
        Response returnToSelfResp = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, rev2Token)
                .post(Entity.form(new Form()
                        .param("documentId", selfDocId)
                        .param("transition", "REJECTED")
                        .param("comment", "Try return to self")
                        .param("returnToStepId", selfStep1Id)));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), returnToSelfResp.getStatus());
        target().path("/document/" + selfDocId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
        target().path("/routemodel/" + selfRmId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);

        // Complete all 3 returned steps: Step 1' (v57_qa_team -> v57_rev3), Step 2' (v57_rev2), Step 3' (v57_rev3)
        target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, rev3Token)
                .post(Entity.form(new Form().param("documentId", docId).param("transition", "VALIDATED").param("comment", "Re-checked")), JsonObject.class);
        target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, rev2Token)
                .post(Entity.form(new Form().param("documentId", docId).param("transition", "APPROVED").param("comment", "Approved now")), JsonObject.class);

        // 11. Step 3' has allow_reject=false -> REJECTED must fail with 400 RejectNotAllowed
        Response noRejectResp = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, rev3Token)
                .post(Entity.form(new Form().param("documentId", docId).param("transition", "REJECTED").param("comment", "Try reject")));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), noRejectResp.getStatus());

        // Approve Step 3' -> route MUST be COMPLETED (not REJECTED) and preserve all 5 immutable step rows!
        target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, rev3Token)
                .post(Entity.form(new Form().param("documentId", docId).param("transition", "APPROVED").param("comment", "Final OK")), JsonObject.class);

        JsonObject finalRoutes = target().path("/route").queryParam("documentId", docId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken).get(JsonObject.class);
        JsonObject finishedRoute = finalRoutes.getJsonArray("routes").getJsonObject(0);
        Assert.assertEquals("COMPLETED", finishedRoute.getString("status"));
        Assert.assertEquals(5, finishedRoute.getJsonArray("steps").size());

        // 12. Cancel workflow permissions & mandatory reason
        JsonObject started2 = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "V57 Cancel Audit Test")
                        .param("description", "Testing cancel rules")), JsonObject.class);
        String doc2Id = started2.getString("document_id");
        // Grant WRITE ACL on doc2 to v57_writer (non-initiator) -> still cannot cancel (403)
        target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .put(Entity.form(new Form().param("source", doc2Id).param("perm", "WRITE").param("target", "v57_writer").param("type", "USER")), JsonObject.class);
        Response writerCancel = target().path("/route").queryParam("documentId", doc2Id).queryParam("comment", "Writer tries cancel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, writerToken).delete();
        Assert.assertEquals(Response.Status.FORBIDDEN.getStatusCode(), writerCancel.getStatus());

        // Initiator without reason -> 400
        Response noReasonCancel = target().path("/route").queryParam("documentId", doc2Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken).delete();
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), noReasonCancel.getStatus());

        // Initiator with reason -> 200 OK & cancel_reason persisted
        Response okCancel = target().path("/route").queryParam("documentId", doc2Id).queryParam("comment", "Withdrawn by initiator").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken).delete();
        Assert.assertEquals(Response.Status.OK.getStatusCode(), okCancel.getStatus());
        JsonObject cancelledRoutes = target().path("/route").queryParam("documentId", doc2Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken).get(JsonObject.class);
        JsonObject cancelledRoute = cancelledRoutes.getJsonArray("routes").getJsonObject(0);
        Assert.assertEquals("CANCELLED", cancelledRoute.getString("status"));
        Assert.assertEquals("Withdrawn by initiator", cancelledRoute.getString("cancel_reason"));
        Assert.assertEquals("v57_init", cancelledRoute.getString("cancel_username"));

        // Clean up
        target().path("/document/" + docId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
        target().path("/document/" + doc2Id).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
        target().path("/routemodel/" + rmId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete(JsonObject.class);
    }

    @Test
    public void testOrgLevelRankAndGroupManagerRouting() {
        String adminToken = adminToken();

        // Create users with job_title & job_rank
        clientUtil.createUser("v58_emp");
        clientUtil.createUser("v58_lead");
        clientUtil.createUser("v58_mgr");
        clientUtil.createUser("v58_dir");
        clientUtil.createUser("v58_fin_mgr");

        // Invalid job_rank (11) -> 400
        Response badRank = target().path("/user/v58_lead").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("job_rank", "11")));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), badRank.getStatus());

        // Assign valid job_title & job_rank
        Assert.assertEquals(200, target().path("/user/v58_lead").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("job_title", "Section Lead").param("job_rank", "4"))).getStatus());
        Assert.assertEquals(200, target().path("/user/v58_mgr").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("job_title", "Dept Manager").param("job_rank", "7"))).getStatus());
        Assert.assertEquals(200, target().path("/user/v58_dir").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("job_title", "Division Director").param("job_rank", "9"))).getStatus());

        // Verify GET /user/v58_dir exposes job_title & job_rank
        JsonObject dirInfo = target().path("/user/v58_dir").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals("Division Director", dirInfo.getString("job_title"));
        Assert.assertEquals(9, dirInfo.getInt("job_rank"));

        // Create L3 -> L2 -> L1 hierarchy + separate Finance L2 group
        Assert.assertEquals(200, target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "v58_div").param("org_level", "3").param("manager_username", "v58_dir"))).getStatus());
        Assert.assertEquals(200, target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "v58_dept").param("org_level", "2").param("parent", "v58_div").param("manager_username", "v58_mgr"))).getStatus());
        Assert.assertEquals(200, target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "v58_sec").param("org_level", "1").param("parent", "v58_dept").param("manager_username", "v58_lead"))).getStatus());
        Assert.assertEquals(200, target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "v58_fin").param("org_level", "2").param("manager_username", "v58_fin_mgr"))).getStatus());

        // Add v58_emp directly to BOTH L1 (v58_sec) and its ancestor L2 (v58_dept) -> smart leaf deduplication should leave only v58_sec!
        Assert.assertEquals(200, target().path("/group/v58_sec").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "v58_emp"))).getStatus());
        Assert.assertEquals(200, target().path("/group/v58_dept").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "v58_emp"))).getStatus());

        String empToken = clientUtil.login("v58_emp");
        JsonObject empInfo = target().path("/user").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, empToken)
                .get(JsonObject.class);
        JsonArray empDepts = empInfo.getJsonArray("departments");
        Assert.assertEquals("Smart leaf deduplication should prune ancestor L2 and keep only leaf L1", 1, empDepts.size());
        Assert.assertEquals("v58_sec", empDepts.getJsonObject(0).getString("name"));

        // Create workflow model using ORG_MANAGER(1), ORG_MANAGER(2), RANK_MANAGER(8), GROUP_MANAGER(v58_fin)
        String stepsJson = "["
                + "{\"type\":\"APPROVE\",\"name\":\"Section Review\",\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}],\"target\":{\"type\":\"ORG_MANAGER\",\"name\":\"1\"}},"
                + "{\"type\":\"APPROVE\",\"name\":\"Dept Review\",\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}],\"target\":{\"type\":\"ORG_MANAGER\",\"name\":\"2\"}},"
                + "{\"type\":\"APPROVE\",\"name\":\"Rank 8+ Review\",\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}],\"target\":{\"type\":\"RANK_MANAGER\",\"name\":\"8\"}},"
                + "{\"type\":\"VALIDATE\",\"name\":\"Finance Manager Check\",\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}],\"target\":{\"type\":\"GROUP_MANAGER\",\"name\":\"v58_fin\"}}"
                + "]";
        JsonObject rmResp = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "v58_org_rank_wf").param("steps", stepsJson)), JsonObject.class);
        String rmId = rmResp.getString("id");
        Assert.assertEquals(200, target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("source", rmId).param("perm", "READ").param("target", "v58_emp").param("type", "USER"))).getStatus());

        // GROUP_MANAGER protects v58_fin from deletion
        Response delFinBlocked = target().path("/group/v58_fin").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete();
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), delFinBlocked.getStatus());
        Assert.assertEquals("GroupUsedInRouteModel", delFinBlocked.readEntity(JsonObject.class).getString("type"));

        // Start workflow as v58_emp WITHOUT departmentGroupId (auto-resolved via smart leaf deduplication)
        JsonObject startResp = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, empToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "v58 Dynamic Routing Test")
                        .param("description", "Testing org level, rank, and group manager")), JsonObject.class);
        String docId = startResp.getString("document_id");

        // Verify all 4 steps resolved to the exact expected managers
        JsonObject routesResp = target().path("/route").queryParam("documentId", docId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, empToken)
                .get(JsonObject.class);
        JsonObject route0 = routesResp.getJsonArray("routes").getJsonObject(0);
        Assert.assertEquals("v58_sec", route0.getString("department_name"));
        JsonArray steps = route0.getJsonArray("steps");
        Assert.assertEquals(4, steps.size());
        Assert.assertEquals("v58_lead", steps.getJsonObject(0).getJsonObject("target").getString("name"));
        Assert.assertEquals("v58_mgr", steps.getJsonObject(1).getJsonObject("target").getString("name"));
        Assert.assertEquals("v58_dir", steps.getJsonObject(2).getJsonObject("target").getString("name"));
        Assert.assertEquals("v58_fin_mgr", steps.getJsonObject(3).getJsonObject("target").getString("name"));

        // Test skip_if_unassigned on an L2-only branch (v58_fin has NO L3 parent):
        // Step 1: ORG_MANAGER(2) -> v58_fin_mgr; Step 2: ORG_MANAGER(3, skip_if_unassigned=true) -> auto SKIPPED; Step 3: USER admin
        clientUtil.createUser("v58_fin_emp");
        Assert.assertEquals(200, target().path("/group/v58_fin").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("username", "v58_fin_emp"))).getStatus());
        String finEmpToken = clientUtil.login("v58_fin_emp");
        String finMgrToken = clientUtil.login("v58_fin_mgr");

        String skipStepsJson = "["
                + "{\"type\":\"APPROVE\",\"name\":\"Dept Approval\",\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}],\"target\":{\"type\":\"ORG_MANAGER\",\"name\":\"2\"}},"
                + "{\"type\":\"APPROVE\",\"name\":\"Optional Div Approval\",\"skip_if_unassigned\":true,\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}],\"target\":{\"type\":\"ORG_MANAGER\",\"name\":\"3\"}},"
                + "{\"type\":\"VALIDATE\",\"name\":\"Final Check\",\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}],\"target\":{\"type\":\"USER\",\"name\":\"admin\"}}"
                + "]";
        JsonObject rmSkipResp = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "v58_skip_unassigned_wf").param("steps", skipStepsJson)), JsonObject.class);
        String rmSkipId = rmSkipResp.getString("id");
        Assert.assertEquals(200, target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("source", rmSkipId).param("perm", "READ").param("target", "v58_fin_emp").param("type", "USER"))).getStatus());

        JsonObject skipStart = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, finEmpToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmSkipId)
                        .param("title", "v58 Skip Unassigned Test")
                        .param("description", "L2-only branch skips L3")), JsonObject.class);
        String skipDocId = skipStart.getString("document_id");
        JsonArray skipSteps = target().path("/route").queryParam("documentId", skipDocId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, finEmpToken)
                .get(JsonObject.class).getJsonArray("routes").getJsonObject(0).getJsonArray("steps");
        Assert.assertEquals("v58_fin_mgr", skipSteps.getJsonObject(0).getJsonObject("target").getString("name"));
        Assert.assertEquals("SKIPPED", skipSteps.getJsonObject(1).getString("transition"));
        Assert.assertEquals("AUTO_SKIPPED_NO_TARGET", skipSteps.getJsonObject(1).getString("comment"));

        // Approve step 1 -> should jump directly over SKIPPED step 2 to step 3 (admin)
        Assert.assertEquals(200, target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, finMgrToken)
                .post(Entity.form(new Form().param("documentId", skipDocId).param("transition", "APPROVED"))).getStatus());
        JsonObject docAfterApprove = target().path("/document/" + skipDocId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals("Final Check", docAfterApprove.getJsonObject("route_step").getString("name"));

        // Guardrail: single-step workflow with skip_if_unassigned=true on L2-only branch must NOT auto-complete (stays UNASSIGNED)
        String allSkipStepsJson = "[{\"type\":\"APPROVE\",\"name\":\"Only Div\",\"skip_if_unassigned\":true,\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}],\"target\":{\"type\":\"ORG_MANAGER\",\"name\":\"3\"}}]";
        JsonObject rmAllSkip = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "v58_all_skip_guard").param("steps", allSkipStepsJson)), JsonObject.class);
        String rmAllSkipId = rmAllSkip.getString("id");
        Assert.assertEquals(200, target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("source", rmAllSkipId).param("perm", "READ").param("target", "v58_fin_emp").param("type", "USER"))).getStatus());
        JsonObject guardStart = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, finEmpToken)
                .post(Entity.form(new Form().param("routeModelId", rmAllSkipId).param("title", "All Skip Guard").param("description", "Must stay unassigned")), JsonObject.class);
        String guardDocId = guardStart.getString("document_id");
        Assert.assertEquals("UNASSIGNED", guardStart.getJsonObject("route_step").getJsonObject("target").getString("type"));

        // Cleanup
        target().path("/document/" + guardDocId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
        target().path("/routemodel/" + rmAllSkipId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
        target().path("/document/" + skipDocId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
        target().path("/routemodel/" + rmSkipId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
        target().path("/document/" + docId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
        target().path("/routemodel/" + rmId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
        target().path("/group/v58_sec").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
        target().path("/group/v58_dept").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
        target().path("/group/v58_div").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
        target().path("/group/v58_fin").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
    }

    @Test
    public void testAdminProxySignAndWorkflowShareList() {
        String adminToken = clientUtil.login("admin", "superSecure", false);
        clientUtil.createUser("proxy_init");
        clientUtil.createUser("proxy_rev");
        clientUtil.createUser("proxy_other");
        String initToken = clientUtil.login("proxy_init");
        String otherToken = clientUtil.login("proxy_other");

        // 2-step workflow: Step 1 -> proxy_rev, Step 2 -> admin (with skip_if_same_as_previous=true)
        String stepsJson = "["
                + "{\"type\":\"APPROVE\",\"name\":\"Reviewer Step\",\"allow_reject\":true,\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}],\"target\":{\"type\":\"USER\",\"name\":\"proxy_rev\"}},"
                + "{\"type\":\"VALIDATE\",\"name\":\"Admin Followup\",\"skip_if_same_as_previous\":true,\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}],\"target\":{\"type\":\"USER\",\"name\":\"admin\"}}"
                + "]";
        JsonObject rm = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "proxy_test_wf").param("steps", stepsJson)), JsonObject.class);
        String rmId = rm.getString("id");
        Assert.assertEquals(200, target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("source", rmId).param("perm", "READ").param("target", "proxy_init").param("type", "USER"))).getStatus());

        // Start workflow as proxy_init
        JsonObject qs = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "Proxy Sign Doc")
                        .param("description", "Testing admin proxy sign")), JsonObject.class);
        String docId = qs.getString("document_id");

        // 1. Admin inspects document -> sees transitionable=true & is_proxy=true
        JsonObject docAsAdmin = target().path("/document/" + docId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertTrue(docAsAdmin.getJsonObject("route_step").getBoolean("transitionable"));
        Assert.assertTrue(docAsAdmin.getJsonObject("route_step").getBoolean("is_proxy"));

        // 2. Non-target non-admin cannot validate (403)
        Response otherTry = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, otherToken)
                .post(Entity.form(new Form().param("documentId", docId).param("transition", "APPROVED").param("comment", "Sneak")));
        Assert.assertEquals(Response.Status.NOT_FOUND.getStatusCode(), otherTry.getStatus());

        // 3. Admin proxy-sign WITHOUT reason must fail with 400 ProxyCommentRequired
        Response blankProxy = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("documentId", docId).param("transition", "APPROVED").param("comment", "   ")));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), blankProxy.getStatus());
        Assert.assertEquals("ProxyCommentRequired", blankProxy.readEntity(JsonObject.class).getString("type"));

        // 4. Admin proxy-sign WITH reason succeeds and MUST NOT auto-skip Step 2 even though Step 2 targets admin with skip_if_same_as_previous=true
        JsonObject proxyOk = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("documentId", docId)
                        .param("transition", "APPROVED")
                        .param("comment", "Reviewer on leave")), JsonObject.class);
        Assert.assertTrue(proxyOk.containsKey("route_step"));
        Assert.assertEquals("Admin Followup", proxyOk.getJsonObject("route_step").getString("name"));
        Assert.assertTrue(proxyOk.getJsonObject("route_step").getBoolean("transitionable"));
        Assert.assertFalse(proxyOk.getJsonObject("route_step").getBoolean("is_proxy"));

        // Verify Step 1 recorded [Proxy: proxy_rev] prefix and admin as validator
        JsonObject routesAfterProxy = target().path("/route").queryParam("documentId", docId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        JsonObject route0 = routesAfterProxy.getJsonArray("routes").getJsonObject(0);
        String routeId = route0.getString("id");
        JsonObject step0 = route0.getJsonArray("steps").getJsonObject(0);
        Assert.assertEquals("admin", step0.getString("validator_username"));
        Assert.assertEquals("[Proxy: proxy_rev] Reviewer on leave", step0.getString("comment"));

        // 5. Admin directly validates Step 2 (no comment required because direct target) -> completes workflow
        JsonObject step2Ok = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("documentId", docId)
                        .param("transition", "VALIDATED")), JsonObject.class);
        Assert.assertFalse(step2Ok.containsKey("route_step"));

        // 6. Enable public PDF share on finished route and verify GET /api/route/share/list
        JsonObject shareOn = target().path("/route/" + routeId + "/share").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .post(Entity.form(new Form().param("enabled", "true")), JsonObject.class);
        String shareToken = shareOn.getString("share_token");
        Assert.assertFalse(shareToken.isEmpty());

        // Initiator sees it in scope=mine
        JsonObject initShares = target().path("/route/share/list").queryParam("scope", "mine").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .get(JsonObject.class);
        Assert.assertTrue(initShares.getJsonArray("shares").getValuesAs(JsonObject.class).stream()
                .anyMatch(s -> routeId.equals(s.getString("route_id")) && shareToken.equals(s.getString("share_token"))));

        // Admin sees it in scope=all
        JsonObject adminAllShares = target().path("/route/share/list").queryParam("scope", "all").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertTrue(adminAllShares.getJsonArray("shares").getValuesAs(JsonObject.class).stream()
                .anyMatch(s -> routeId.equals(s.getString("route_id"))));

        // Unrelated non-admin user does NOT see it even when passing scope=all
        JsonObject otherShares = target().path("/route/share/list").queryParam("scope", "all").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, otherToken)
                .get(JsonObject.class);
        Assert.assertTrue(otherShares.getJsonArray("shares").getValuesAs(JsonObject.class).stream()
                .noneMatch(s -> routeId.equals(s.getString("route_id"))));

        // Revoke share -> disappears from share/list
        target().path("/route/" + routeId + "/share").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("enabled", "false")), JsonObject.class);
        JsonObject afterRevoke = target().path("/route/share/list").queryParam("scope", "all").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertTrue(afterRevoke.getJsonArray("shares").getValuesAs(JsonObject.class).stream()
                .noneMatch(s -> routeId.equals(s.getString("route_id"))));

        // 7. Admin can also proxy-sign an UNASSIGNED step directly (with mandatory reason)
        String unassignedStepsJson = "[{\"type\":\"VALIDATE\",\"name\":\"Unassigned Step\",\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}],\"target\":{\"type\":\"DIRECT_MANAGER\",\"name\":\"DIRECT_MANAGER\"}}]";
        JsonObject rmUn = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "proxy_unassigned_wf").param("steps", unassignedStepsJson)), JsonObject.class);
        String rmUnId = rmUn.getString("id");
        Assert.assertEquals(200, target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("source", rmUnId).param("perm", "READ").param("target", "proxy_init").param("type", "USER"))).getStatus());
        JsonObject qsUn = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .post(Entity.form(new Form().param("routeModelId", rmUnId).param("title", "Unassigned Proxy Doc").param("description", "Unassigned proxy test")), JsonObject.class);
        String unDocId = qsUn.getString("document_id");
        Assert.assertEquals("UNASSIGNED", qsUn.getJsonObject("route_step").getJsonObject("target").getString("type"));

        JsonObject unProxyOk = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("documentId", unDocId).param("transition", "VALIDATED").param("comment", "Emergency bypass")), JsonObject.class);
        Assert.assertFalse(unProxyOk.containsKey("route_step"));
        JsonObject unRoutes = target().path("/route").queryParam("documentId", unDocId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals("[Proxy: UNASSIGNED] Emergency bypass",
                unRoutes.getJsonArray("routes").getJsonObject(0).getJsonArray("steps").getJsonObject(0).getString("comment"));

        // Cleanup
        target().path("/document/" + unDocId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
        target().path("/routemodel/" + rmUnId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
        target().path("/document/" + docId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
        target().path("/routemodel/" + rmId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
    }

    @Test
    public void testConditionalRoutingAndPriorStepReevaluation() {
        String adminToken = clientUtil.login("admin", "superSecure", false);
        clientUtil.createUser("cr_init");
        clientUtil.createUser("cr_buyer");
        clientUtil.createUser("cr_mgr");
        clientUtil.createUser("cr_vp");
        clientUtil.createUser("cr_qa");
        String initToken = clientUtil.login("cr_init");
        String buyerToken = clientUtil.login("cr_buyer");
        String qaToken = clientUtil.login("cr_qa");
        String vpToken = clientUtil.login("cr_vp");

        // 1. Model with init form fields (doc_type, amount, leave_dates) + step 1 (buyer fills quoted_price)
        //    + step 2 (target_rules based on quoted_price >= 100000 -> cr_vp, else cr_mgr)
        //    + step 3 (step_condition: doc_type == ISO13485 AND leave_dates > 3 -> cr_qa)
        String formFieldsJson = "["
                + "{\"key\":\"doc_type\",\"type\":\"SELECT\",\"label\":\"Doc Type\",\"required\":true,\"options\":[\"ISO9001\",\"ISO13485\"]},"
                + "{\"key\":\"amount\",\"type\":\"NUMBER\",\"label\":\"Amount\",\"required\":true},"
                + "{\"key\":\"leave_dates\",\"type\":\"DATE_RANGE\",\"label\":\"Dates\",\"required\":true}"
                + "]";
        String stepsJson = "["
                + "{\"type\":\"APPROVE\",\"name\":\"Buyer Quote\",\"allow_reject\":true,"
                + "\"form_fields\":[{\"key\":\"quoted_price\",\"type\":\"NUMBER\",\"label\":\"Quoted Price\",\"required\":true}],"
                + "\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}],"
                + "\"target\":{\"type\":\"USER\",\"name\":\"cr_buyer\"}},"
                + "{\"type\":\"APPROVE\",\"name\":\"Approval Tier\",\"allow_reject\":true,"
                + "\"target_rules\":[{\"condition\":{\"logic\":\"AND\",\"clauses\":[{\"field\":\"quoted_price\",\"operator\":\"GTE\",\"value\":\"100000\"}]},\"target\":{\"type\":\"USER\",\"name\":\"cr_vp\"}}],"
                + "\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}],"
                + "\"target\":{\"type\":\"USER\",\"name\":\"cr_mgr\"}},"
                + "{\"type\":\"VALIDATE\",\"name\":\"QA Gate\","
                + "\"step_condition\":{\"logic\":\"AND\",\"clauses\":[{\"field\":\"doc_type\",\"operator\":\"EQ\",\"value\":\"ISO13485\"},{\"field\":\"leave_dates\",\"operator\":\"GT\",\"value\":\"3\"}]},"
                + "\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}],"
                + "\"target\":{\"type\":\"USER\",\"name\":\"cr_qa\"}}"
                + "]";
        JsonObject rm = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form()
                        .param("name", "v59_cond_routing")
                        .param("form_fields", formFieldsJson)
                        .param("steps", stepsJson)), JsonObject.class);
        String rmId = rm.getString("id");
        Assert.assertEquals(200, target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("source", rmId).param("perm", "READ").param("target", "cr_init").param("type", "USER"))).getStatus());

        // Start with ISO13485 + 5-day range (QA Gate matches!)
        JsonObject qs1 = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "Cond Route 1")
                        .param("formData", "{\"doc_type\":\"ISO13485\",\"amount\":20000,\"leave_dates\":{\"start\":\"2026-12-01\",\"end\":\"2026-12-05\"}}")), JsonObject.class);
        String doc1Id = qs1.getString("document_id");
        Assert.assertEquals("cr_buyer", qs1.getJsonObject("route_step").getJsonObject("target").getString("name"));

        // Buyer fills quoted_price = 150000 -> Step 2 dynamically switches from cr_mgr to cr_vp!
        JsonObject afterBuyer = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, buyerToken)
                .post(Entity.form(new Form()
                        .param("documentId", doc1Id)
                        .param("transition", "APPROVED")
                        .param("formData", "{\"quoted_price\":150000}")), JsonObject.class);
        Assert.assertEquals("cr_vp", afterBuyer.getJsonObject("route_step").getJsonObject("target").getString("name"));

        // VP approves -> advances to QA Gate (cr_qa)
        JsonObject afterVp = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, vpToken)
                .post(Entity.form(new Form().param("documentId", doc1Id).param("transition", "APPROVED")), JsonObject.class);
        Assert.assertEquals("cr_qa", afterVp.getJsonObject("route_step").getJsonObject("target").getString("name"));

        // QA validates -> completes
        JsonObject afterQa = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, qaToken)
                .post(Entity.form(new Form().param("documentId", doc1Id).param("transition", "VALIDATED")), JsonObject.class);
        Assert.assertFalse(afterQa.containsKey("route_step"));

        // Start #2 with ISO9001 (QA Gate condition fails -> AUTO_SKIPPED_CONDITION!)
        JsonObject qs2 = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmId)
                        .param("title", "Cond Route 2")
                        .param("formData", "{\"doc_type\":\"ISO9001\",\"amount\":5000,\"leave_dates\":{\"start\":\"2026-12-01\",\"end\":\"2026-12-02\"}}")), JsonObject.class);
        String doc2Id = qs2.getString("document_id");
        JsonObject routes2 = target().path("/route").queryParam("documentId", doc2Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        JsonObject qaStep2 = routes2.getJsonArray("routes").getJsonObject(0).getJsonArray("steps").getJsonObject(2);
        Assert.assertEquals("SKIPPED", qaStep2.getString("transition"));
        Assert.assertEquals("AUTO_SKIPPED_CONDITION", qaStep2.getString("comment"));

        // Guardrail: model where ALL steps fail step_condition at start -> 400 NoExecutableSteps
        String allCondSteps = "[{\"type\":\"VALIDATE\",\"name\":\"Only High\",\"step_condition\":{\"logic\":\"AND\",\"clauses\":[{\"field\":\"amount\",\"operator\":\"GTE\",\"value\":\"999999\"}]},\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}],\"target\":{\"type\":\"USER\",\"name\":\"cr_vp\"}}]";
        JsonObject rmAllCond = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "v59_all_cond_guard").param("form_fields", formFieldsJson).param("steps", allCondSteps)), JsonObject.class);
        String rmAllCondId = rmAllCond.getString("id");
        Assert.assertEquals(200, target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("source", rmAllCondId).param("perm", "READ").param("target", "cr_init").param("type", "USER"))).getStatus());
        Response noExecResp = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .post(Entity.form(new Form()
                        .param("routeModelId", rmAllCondId)
                        .param("title", "No Exec Doc")
                        .param("formData", "{\"doc_type\":\"ISO9001\",\"amount\":10,\"leave_dates\":{\"start\":\"2026-12-01\",\"end\":\"2026-12-01\"}}")));
        Assert.assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), noExecResp.getStatus());
        Assert.assertEquals("NoExecutableSteps", noExecResp.readEntity(JsonObject.class).getString("type"));

        // Cleanup
        target().path("/document/" + doc1Id).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
        target().path("/document/" + doc2Id).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
        target().path("/routemodel/" + rmId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
        target().path("/routemodel/" + rmAllCondId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
    }

    @Test
    public void testTargetPickerAndParallelSequentialCountersign() {
        String adminToken = clientUtil.login("admin", "superSecure", false);
        clientUtil.createUser("pc_init");
        clientUtil.createUser("pc_mgr_a");
        clientUtil.createUser("pc_mgr_b");
        clientUtil.createUser("pc_final");
        String initToken = clientUtil.login("pc_init");
        String mgrAToken = clientUtil.login("pc_mgr_a");
        String mgrBToken = clientUtil.login("pc_mgr_b");
        String finalToken = clientUtil.login("pc_final");

        // Create two department groups with managers
        Assert.assertEquals(200, target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "pc_dept_a").param("org_level", "2").param("manager_username", "pc_mgr_a"))).getStatus());
        Assert.assertEquals(200, target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "pc_dept_b").param("org_level", "2").param("manager_username", "pc_mgr_b"))).getStatus());

        String formFieldsJson = "[{\"key\":\"recipients\",\"type\":\"TARGET_PICKER\",\"label\":\"Recipients\",\"required\":true}]";
        String parallelAllSteps = "["
                + "{\"type\":\"APPROVE\",\"name\":\"Dept Countersign\",\"allow_reject\":true,\"multi_mode\":\"PARALLEL\",\"parallel_mode\":\"ALL\",\"group_expand_mode\":\"GROUP_MANAGER\","
                + "\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}],"
                + "\"target\":{\"type\":\"FORM_TARGETS\",\"name\":\"recipients\"}},"
                + "{\"type\":\"VALIDATE\",\"name\":\"Final Archive\",\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}],\"target\":{\"type\":\"USER\",\"name\":\"pc_final\"}}"
                + "]";
        JsonObject rmAll = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "v59_parallel_all").param("form_fields", formFieldsJson).param("steps", parallelAllSteps)), JsonObject.class);
        String rmAllId = rmAll.getString("id");
        Assert.assertEquals(200, target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("source", rmAllId).param("perm", "READ").param("target", "pc_init").param("type", "USER"))).getStatus());

        // 1. Start Parallel ALL with [pc_dept_a, pc_dept_b, pc_mgr_a] -> deduplicates to 2 parallel steps (pc_mgr_a, pc_mgr_b)
        String pickedJson = "{\"recipients\":[{\"type\":\"GROUP\",\"name\":\"pc_dept_a\"},{\"type\":\"GROUP\",\"name\":\"pc_dept_b\"},{\"type\":\"USER\",\"name\":\"pc_mgr_a\"}]}";
        JsonObject qsAll = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .post(Entity.form(new Form().param("routeModelId", rmAllId).param("title", "Memo Parallel ALL").param("formData", pickedJson)), JsonObject.class);
        String docAllId = qsAll.getString("document_id");

        // Both pc_mgr_a and pc_mgr_b see it in document route_steps and workflow pending list
        JsonObject docAsB = target().path("/document/" + docAllId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrBToken)
                .get(JsonObject.class);
        Assert.assertEquals(2, docAsB.getJsonArray("route_steps").size());
        Assert.assertEquals("pc_mgr_b", docAsB.getJsonObject("route_step").getJsonObject("target").getString("name"));
        Assert.assertTrue(docAsB.getJsonObject("route_step").getBoolean("transitionable"));

        JsonObject pendingB = target().path("/route/list").queryParam("scope", "pending").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrBToken)
                .get(JsonObject.class);
        Assert.assertTrue(pendingB.getJsonArray("items").getValuesAs(JsonObject.class).stream()
                .anyMatch(it -> docAllId.equals(it.getString("document_id"))));

        // pc_mgr_b approves first -> batch still waiting on pc_mgr_a!
        JsonObject afterB = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrBToken)
                .post(Entity.form(new Form().param("documentId", docAllId).param("transition", "APPROVED")), JsonObject.class);
        Assert.assertEquals("pc_mgr_a", afterB.getJsonObject("route_step").getJsonObject("target").getString("name"));

        // pc_mgr_a approves -> advances to Final Archive (pc_final)
        JsonObject afterA = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrAToken)
                .post(Entity.form(new Form().param("documentId", docAllId).param("transition", "APPROVED")), JsonObject.class);
        Assert.assertEquals("pc_final", afterA.getJsonObject("route_step").getJsonObject("target").getString("name"));
        Assert.assertEquals(200, target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, finalToken)
                .post(Entity.form(new Form().param("documentId", docAllId).param("transition", "VALIDATED"))).getStatus());

        // 2. Parallel ANY mode: when pc_mgr_a approves, pc_mgr_b is AUTO_SKIPPED_PARALLEL_ANY and advances to pc_final
        String parallelAnySteps = "["
                + "{\"type\":\"APPROVE\",\"name\":\"Any Countersign\",\"allow_reject\":true,\"multi_mode\":\"PARALLEL\",\"parallel_mode\":\"ANY\",\"group_expand_mode\":\"GROUP_MANAGER\","
                + "\"transitions\":[{\"name\":\"APPROVED\",\"actions\":[]},{\"name\":\"REJECTED\",\"actions\":[]}],"
                + "\"target\":{\"type\":\"FORM_TARGETS\",\"name\":\"recipients\"}},"
                + "{\"type\":\"VALIDATE\",\"name\":\"Final\",\"transitions\":[{\"name\":\"VALIDATED\",\"actions\":[]}],\"target\":{\"type\":\"USER\",\"name\":\"pc_final\"}}"
                + "]";
        JsonObject rmAny = target().path("/routemodel").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "v59_parallel_any").param("form_fields", formFieldsJson).param("steps", parallelAnySteps)), JsonObject.class);
        String rmAnyId = rmAny.getString("id");
        Assert.assertEquals(200, target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("source", rmAnyId).param("perm", "READ").param("target", "pc_init").param("type", "USER"))).getStatus());
        JsonObject qsAny = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .post(Entity.form(new Form().param("routeModelId", rmAnyId).param("title", "Memo Parallel ANY").param("formData", pickedJson)), JsonObject.class);
        String docAnyId = qsAny.getString("document_id");

        JsonObject afterAnyA = target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, mgrAToken)
                .post(Entity.form(new Form().param("documentId", docAnyId).param("transition", "APPROVED")), JsonObject.class);
        Assert.assertEquals("pc_final", afterAnyA.getJsonObject("route_step").getJsonObject("target").getString("name"));
        JsonObject anyRoutes = target().path("/route").queryParam("documentId", docAnyId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        JsonObject skippedSibling = anyRoutes.getJsonArray("routes").getJsonObject(0).getJsonArray("steps").getJsonObject(1);
        Assert.assertEquals("SKIPPED", skippedSibling.getString("transition"));
        Assert.assertEquals("AUTO_SKIPPED_PARALLEL_ANY", skippedSibling.getString("comment"));

        // 3. Parallel Reject cancels sibling immediately; also test admin proxy-sign on specific stepId
        JsonObject qsRej = target().path("/route/quick_start").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, initToken)
                .post(Entity.form(new Form().param("routeModelId", rmAllId).param("title", "Memo Parallel Reject").param("formData", pickedJson)), JsonObject.class);
        String docRejId = qsRej.getString("document_id");
        JsonObject docRejAdmin = target().path("/document/" + docRejId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        String stepBId = docRejAdmin.getJsonArray("route_steps").getJsonObject(1).getString("id");
        // Admin proxy-rejects stepB specifically -> cancels stepA and Final Archive
        Assert.assertEquals(200, target().path("/route/validate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("documentId", docRejId)
                        .param("stepId", stepBId)
                        .param("transition", "REJECTED")
                        .param("comment", "Proxy reject test"))).getStatus());
        JsonObject rejRoutes = target().path("/route").queryParam("documentId", docRejId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals("REJECTED", rejRoutes.getJsonArray("routes").getJsonObject(0).getString("status"));
        Assert.assertEquals("CANCELLED", rejRoutes.getJsonArray("routes").getJsonObject(0).getJsonArray("steps").getJsonObject(0).getString("transition"));

        // Cleanup
        target().path("/document/" + docAllId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
        target().path("/document/" + docAnyId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
        target().path("/document/" + docRejId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
        target().path("/routemodel/" + rmAllId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
        target().path("/routemodel/" + rmAnyId).request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
        target().path("/group/pc_dept_a").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
        target().path("/group/pc_dept_b").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken).delete();
    }

    private JsonObject findDocById(JsonArray documents, String id) {
        for (int i = 0; i < documents.size(); i++) {
            JsonObject doc = documents.getJsonObject(i);
            if (id.equals(doc.getString("id"))) {
                return doc;
            }
        }
        return null;
    }
}

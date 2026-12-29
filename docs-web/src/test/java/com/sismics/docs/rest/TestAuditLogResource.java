package com.sismics.docs.rest;

import com.sismics.util.filter.TokenBasedSecurityFilter;
import org.junit.Assert;
import org.junit.Test;

import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Form;
import java.util.Date;

/**
 * Test the audit log resource.
 * 
 * @author bgamard
 */
public class TestAuditLogResource extends BaseJerseyTest {
    /**
     * Test the audit log resource.
     *
     * @throws Exception e
     */
    @Test
    public void testAuditLogResource() throws Exception {
        // Login auditlog1
        clientUtil.createUser("auditlog1", "tag_editor");
        String auditlog1Token = clientUtil.login("auditlog1");
        
        // Create a tag
        JsonObject json = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, auditlog1Token)
                .put(Entity.form(new Form()
                        .param("name", "SuperTag")
                        .param("color", "#ffff00")), JsonObject.class);
        String tag1Id = json.getString("id");
        Assert.assertNotNull(tag1Id);

        // Create a document
        long create1Date = new Date().getTime();
        json = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, auditlog1Token)
                .put(Entity.form(new Form()
                        .param("title", "My super title document 1")
                        .param("description", "My super description for document 1")
                        .param("tags", tag1Id)
                        .param("language", "eng")
                        .param("create_date", Long.toString(create1Date))), JsonObject.class);
        String document1Id = json.getString("id");
        Assert.assertNotNull(document1Id);
        
        // Get all logs for the document
        json = target().path("/auditlog")
                .queryParam("document", document1Id)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, auditlog1Token)
                .get(JsonObject.class);
        JsonArray logs = json.getJsonArray("logs");
        Assert.assertEquals(3, logs.size());
        Assert.assertEquals(countByClass(logs, "Document"), 1);
        Assert.assertEquals(countByClass(logs, "Acl"), 2);
        Assert.assertEquals("auditlog1", logs.getJsonObject(0).getString("username"));
        Assert.assertNotNull(logs.getJsonObject(0).getString("id"));
        Assert.assertNotNull(logs.getJsonObject(0).getString("target"));
        Assert.assertNotNull(logs.getJsonObject(0).getString("type"));
        Assert.assertNotNull(logs.getJsonObject(0).getString("message"));
        Assert.assertNotNull(logs.getJsonObject(0).getJsonNumber("create_date"));
        Assert.assertEquals("auditlog1", logs.getJsonObject(1).getString("username"));
        Assert.assertEquals("auditlog1", logs.getJsonObject(2).getString("username"));
        
        // Get all logs for the current user
        json = target().path("/auditlog").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, auditlog1Token)
                .get(JsonObject.class);
        logs = json.getJsonArray("logs");
        Assert.assertEquals(2, logs.size());
        Assert.assertEquals(countByClass(logs, "Document"), 1);
        Assert.assertEquals(countByClass(logs, "Tag"), 1);
        
        // Deletes a tag
        json = target().path("/tag/" + tag1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, auditlog1Token)
                .delete(JsonObject.class);
        Assert.assertEquals("ok", json.getString("status"));
        
        // Get all logs for the current user
        json = target().path("/auditlog").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, auditlog1Token)
                .get(JsonObject.class);
        logs = json.getJsonArray("logs");
        Assert.assertEquals(3, logs.size());
        Assert.assertEquals(countByClass(logs, "Document"), 1);
        Assert.assertEquals(countByClass(logs, "Tag"), 2);

        // Get document 1
        json = target().path("/document/" + document1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, auditlog1Token)
                .get(JsonObject.class);
        long update1Date = json.getJsonNumber("update_date").longValue();

        // Add a file to the document
        clientUtil.addFileToDocument(FILE_WIKIPEDIA_PDF, auditlog1Token, document1Id);

        // Get document 1
        json = target().path("/document/" + document1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, auditlog1Token)
                .get(JsonObject.class);
        Assert.assertTrue(json.getJsonNumber("update_date").longValue() > update1Date); // Adding a file to a document updates it

        // Get all logs for the document
        json = target().path("/auditlog")
                .queryParam("document", document1Id)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, auditlog1Token)
                .get(JsonObject.class);
        logs = json.getJsonArray("logs");
        Assert.assertEquals(4, logs.size());
        Assert.assertEquals(4, json.getInt("total"));
        Assert.assertEquals(countByClass(logs, "Document"), 1);
        Assert.assertEquals(countByClass(logs, "Acl"), 2);
        Assert.assertEquals(countByClass(logs, "File"), 1);

        // Verify server-side pagination (limit & offset)
        json = target().path("/auditlog")
                .queryParam("document", document1Id)
                .queryParam("limit", 2)
                .queryParam("offset", 0)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, auditlog1Token)
                .get(JsonObject.class);
        Assert.assertEquals(2, json.getJsonArray("logs").size());
        Assert.assertEquals(4, json.getInt("total"));

        json = target().path("/auditlog")
                .queryParam("document", document1Id)
                .queryParam("limit", 2)
                .queryParam("offset", 2)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, auditlog1Token)
                .get(JsonObject.class);
        Assert.assertEquals(2, json.getJsonArray("logs").size());
        Assert.assertEquals(4, json.getInt("total"));

        // Verify type filter (DELETE returns only the deleted tag log for the user)
        json = target().path("/auditlog")
                .queryParam("type", "DELETE")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, auditlog1Token)
                .get(JsonObject.class);
        Assert.assertEquals(1, json.getJsonArray("logs").size());
        Assert.assertEquals("DELETE", json.getJsonArray("logs").getJsonObject(0).getString("type"));

        // Verify invalid type returns 400
        Assert.assertEquals(400, target().path("/auditlog")
                .queryParam("type", "INVALID_TYPE")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, auditlog1Token)
                .get().getStatus());

        // Verify entity_class filter (Tag, Document, WORKFLOW, and combined with type)
        json = target().path("/auditlog")
                .queryParam("entity_class", "Tag")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, auditlog1Token)
                .get(JsonObject.class);
        Assert.assertEquals(2, json.getJsonArray("logs").size());
        Assert.assertEquals(2, countByClass(json.getJsonArray("logs"), "Tag"));

        json = target().path("/auditlog")
                .queryParam("entity_class", "Tag")
                .queryParam("type", "CREATE")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, auditlog1Token)
                .get(JsonObject.class);
        Assert.assertEquals(1, json.getJsonArray("logs").size());
        Assert.assertEquals("Tag", json.getJsonArray("logs").getJsonObject(0).getString("class"));
        Assert.assertEquals("CREATE", json.getJsonArray("logs").getJsonObject(0).getString("type"));

        json = target().path("/auditlog")
                .queryParam("entity_class", "WORKFLOW")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, auditlog1Token)
                .get(JsonObject.class);
        Assert.assertEquals(0, json.getJsonArray("logs").size());

        // Verify invalid entity_class returns 400
        Assert.assertEquals(400, target().path("/auditlog")
                .queryParam("entity_class", "InvalidClass")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, auditlog1Token)
                .get().getStatus());

        // Delete auditlog1
        String adminToken = adminToken();
        target().path("/user/auditlog1").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete();
    }
    
    /**
     * Count logs by class.
     * 
     * @param logs Logs
     * @param clazz Class
     * @return Count by class
     */
    private int countByClass(JsonArray logs, String clazz) {
        int count = 0;
        for (int i = 0; i < logs.size(); i++) {
            if (logs.getJsonObject(i).getString("class").equals(clazz)) {
                count++;
            }
        }
        return count;
    }
}

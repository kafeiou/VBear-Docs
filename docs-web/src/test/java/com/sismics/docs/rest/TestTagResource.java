package com.sismics.docs.rest;

import com.sismics.util.filter.TokenBasedSecurityFilter;
import org.junit.Assert;
import org.junit.Test;

import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Form;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

/**
 * Test the tag resource.
 * 
 * @author bgamard
 */
public class TestTagResource extends BaseJerseyTest {
    /**
     * Test the tag resource.
     */
    @Test
    public void testTagResource() {
        // Login tag1
        clientUtil.createUser("tag1", "tag_editor");
        String tag1Token = clientUtil.login("tag1");

        // Create a tag with a wrong name
        Response response = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .put(Entity.form(new Form()
                        .param("name", "Tag:3")
                        .param("color", "#ff0000")));
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(response.getStatus()));

        // Create a tag with a wrong name
        response = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .put(Entity.form(new Form()
                        .param("name", "Tag 3")
                        .param("color", "#ff0000")));
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(response.getStatus()));

        // Create a tag
        JsonObject json = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .put(Entity.form(new Form()
                        .param("name", "Tag3")
                        .param("color", "#ff0000")), JsonObject.class);
        String tag3Id = json.getString("id");
        Assert.assertNotNull(tag3Id);
        
        // Create a tag
        json = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .put(Entity.form(new Form()
                        .param("name", "Tag4")
                        .param("color", "#00ff00")
                        .param("parent", tag3Id)), JsonObject.class);
        String tag4Id = json.getString("id");
        Assert.assertNotNull(tag4Id);

        // Create a circular reference
        response = target().path("/tag/" + tag3Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .post(Entity.form(new Form()
                        .param("name", "Tag3")
                        .param("color", "#0000ff")
                        .param("parent", tag4Id)));
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(response.getStatus()));

        // Get the tag
        json = target().path("/tag/" + tag4Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .get(JsonObject.class);
        Assert.assertEquals("Tag4", json.getString("name"));
        Assert.assertEquals("tag1", json.getString("creator"));
        Assert.assertEquals("#00ff00", json.getString("color"));
        Assert.assertEquals(tag3Id, json.getString("parent"));
        Assert.assertTrue(json.getBoolean("writable"));
        JsonArray acls = json.getJsonArray("acls");
        Assert.assertEquals(2, acls.size());
        
        // Create a tag with space (not allowed)
        response = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .put(Entity.form(new Form()
                        .param("name", "Tag 4")));
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(response.getStatus()));
        
        // Create a document
        json = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .put(Entity.form(new Form()
                        .param("title", "My super document 1")
                        .param("tags", tag3Id)
                        .param("language", "eng")), JsonObject.class);
        String document1Id = json.getString("id");
        
        // Create a document
        json = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .put(Entity.form(new Form()
                        .param("title", "My super document 2")
                        .param("tags", tag4Id)
                        .param("language", "eng")), JsonObject.class);
        String document2Id = json.getString("id");

        // Search document by parent tag
        json = target().path("/document/list")
                .queryParam("search", "tag:Tag3")
                .queryParam("asc", "true")
                .queryParam("sort_column", "1")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .get(JsonObject.class);
        Assert.assertEquals(2, json.getJsonArray("documents").size());
        Assert.assertEquals(document1Id, json.getJsonArray("documents").getJsonObject(0).getString("id"));
        Assert.assertEquals(document2Id, json.getJsonArray("documents").getJsonObject(1).getString("id"));

        // Search document by children tag
        json = target().path("/document/list")
                .queryParam("search", "tag:Tag4")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .get(JsonObject.class);
        Assert.assertEquals(1, json.getJsonArray("documents").size());
        Assert.assertEquals(document2Id, json.getJsonArray("documents").getJsonObject(0).getString("id"));

        // Check tags on a document
        json = target().path("/document/" + document2Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .get(JsonObject.class);
        JsonArray tags = json.getJsonArray("tags");
        Assert.assertEquals(1, tags.size());
        Assert.assertEquals(tag4Id, tags.getJsonObject(0).getString("id"));
        
        // Update tags on a document
        response = target().path("/document/" + document2Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .post(Entity.form(new Form()
                        .param("title", "My super document 2")
                        .param("language", "eng")
                        .param("tags", tag3Id)
                        .param("tags", tag4Id)));
        Assert.assertEquals(Status.OK, Status.fromStatusCode(response.getStatus()));
        
        // Check tags on a document
        json = target().path("/document/" + document2Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .get(JsonObject.class);
        tags = json.getJsonArray("tags");
        Assert.assertEquals(2, tags.size());
        Assert.assertEquals(tag3Id, tags.getJsonObject(0).getString("id"));
        Assert.assertEquals(tag4Id, tags.getJsonObject(1).getString("id"));
        
        // Update tags on a document
        response = target().path("/document/" + document2Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .post(Entity.form(new Form()
                        .param("title", "My super document 2")
                        .param("language", "eng")
                        .param("tags", tag4Id)));
        Assert.assertEquals(Status.OK, Status.fromStatusCode(response.getStatus()));
        
        // Check tags on a document
        json = target().path("/document/" + document2Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .get(JsonObject.class);
        tags = json.getJsonArray("tags");
        Assert.assertEquals(1, tags.size());
        Assert.assertEquals(tag4Id, tags.getJsonObject(0).getString("id"));
        
        // Get all tags
        json = target().path("/tag/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .get(JsonObject.class);
        tags = json.getJsonArray("tags");
        Assert.assertEquals(2, tags.size());
        Assert.assertEquals("Tag4", tags.getJsonObject(1).getString("name"));
        Assert.assertEquals("#00ff00", tags.getJsonObject(1).getString("color"));
        Assert.assertEquals(tag3Id, tags.getJsonObject(1).getString("parent"));
        
        // Update a tag
        json = target().path("/tag/" + tag4Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .post(Entity.form(new Form()
                        .param("name", "UpdatedName")
                        .param("color", "#0000ff")), JsonObject.class);
        Assert.assertEquals(tag4Id, json.getString("id"));
        
        // Get all tags
        json = target().path("/tag/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .get(JsonObject.class);
        tags = json.getJsonArray("tags");
        Assert.assertEquals(2, tags.size());
        Assert.assertEquals("UpdatedName", tags.getJsonObject(1).getString("name"));
        Assert.assertEquals("#0000ff", tags.getJsonObject(1).getString("color"));
        Assert.assertNull(tags.getJsonObject(1).get("parent"));

        // Update a tag
        json = target().path("/tag/" + tag4Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .post(Entity.form(new Form()
                        .param("name", "UpdatedName")
                        .param("color", "#0000ff")
                        .param("parent", tag3Id)), JsonObject.class);
        Assert.assertEquals(tag4Id, json.getString("id"));

        // Get all tags
        json = target().path("/tag/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .get(JsonObject.class);
        tags = json.getJsonArray("tags");
        Assert.assertEquals(2, tags.size());
        Assert.assertEquals(tag3Id, tags.getJsonObject(1).getString("parent"));

        // Cannot delete tag3 because it has a child (Tag4) -> Guardrail TagHasChildren
        Response failDelete = target().path("/tag/" + tag3Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .delete();
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(failDelete.getStatus()));

        // Both tags still exist
        json = target().path("/tag/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .get(JsonObject.class);
        tags = json.getJsonArray("tags");
        Assert.assertEquals(2, tags.size());

        // Delete child tag4Id first
        Response successDeleteChild = target().path("/tag/" + tag4Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .delete();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(successDeleteChild.getStatus()));

        // Now parent tag3Id can be deleted
        Response successDeleteParent = target().path("/tag/" + tag3Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .delete();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(successDeleteParent.getStatus()));

        // Verify all tags deleted
        json = target().path("/tag/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, tag1Token)
                .get(JsonObject.class);
        tags = json.getJsonArray("tags");
        Assert.assertEquals(0, tags.size());

        // Deletes user tag1
        String adminToken = adminToken();
        target().path("/user/tag1").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete();
    }

    /**
     * Test tag reordering.
     */
    @Test
    public void testTagReorder() {
        clientUtil.createUser("reorder_user", "tag_editor");
        String userToken = clientUtil.login("reorder_user");

        // Create 3 tags
        JsonObject jsonA = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .put(Entity.form(new Form()
                        .param("name", "TagAlpha")
                        .param("color", "#111111")), JsonObject.class);
        String idA = jsonA.getString("id");

        JsonObject jsonB = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .put(Entity.form(new Form()
                        .param("name", "TagBeta")
                        .param("color", "#222222")), JsonObject.class);
        String idB = jsonB.getString("id");

        JsonObject jsonC = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .put(Entity.form(new Form()
                        .param("name", "TagGamma")
                        .param("color", "#333333")), JsonObject.class);
        String idC = jsonC.getString("id");

        // Verify initial creation order (Alpha -> Beta -> Gamma)
        JsonObject listJson = target().path("/tag/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class);
        JsonArray tags = listJson.getJsonArray("tags");
        Assert.assertEquals(idA, tags.getJsonObject(0).getString("id"));
        Assert.assertEquals(idB, tags.getJsonObject(1).getString("id"));
        Assert.assertEquals(idC, tags.getJsonObject(2).getString("id"));

        // Reorder tags: Gamma -> Alpha -> Beta
        Response response = target().path("/tag/reorder").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .post(Entity.form(new Form()
                        .param("tag_ids_csv", idC + "," + idA + "," + idB)));
        Assert.assertEquals(Status.OK, Status.fromStatusCode(response.getStatus()));

        // Verify reordered list
        listJson = target().path("/tag/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class);
        tags = listJson.getJsonArray("tags");
        Assert.assertEquals(idC, tags.getJsonObject(0).getString("id"));
        Assert.assertEquals(idA, tags.getJsonObject(1).getString("id"));
        Assert.assertEquals(idB, tags.getJsonObject(2).getString("id"));

        // Clean up
        target().path("/tag/" + idA).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .delete();
        target().path("/tag/" + idB).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .delete();
        target().path("/tag/" + idC).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .delete();
        String adminToken = adminToken();
        target().path("/user/reorder_user").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete();
    }

    /**
     * Test document reordering within a tag and ghost cleanup.
     */
    @Test
    public void testDocumentReorderInTag() {
        clientUtil.createUser("doc_reorder_user", "tag_editor");
        String userToken = clientUtil.login("doc_reorder_user");

        // Create a tag
        JsonObject tagJson = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .put(Entity.form(new Form()
                        .param("name", "Projects")
                        .param("color", "#abcdef")), JsonObject.class);
        String tagId = tagJson.getString("id");

        // Create 3 documents tagged with 'Projects'
        // Created in order: Zebra, Apple, Mango
        JsonObject doc1Json = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .put(Entity.form(new Form()
                        .param("title", "Zebra Project")
                        .param("language", "eng")
                        .param("tags", tagId)), JsonObject.class);
        String doc1Id = doc1Json.getString("id");

        JsonObject doc2Json = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .put(Entity.form(new Form()
                        .param("title", "Apple Project")
                        .param("language", "eng")
                        .param("tags", tagId)), JsonObject.class);
        String doc2Id = doc2Json.getString("id");

        JsonObject doc3Json = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .put(Entity.form(new Form()
                        .param("title", "Mango Project")
                        .param("language", "eng")
                        .param("tags", tagId)), JsonObject.class);
        String doc3Id = doc3Json.getString("id");

        // Verify initial list (ordered by DOT_ORDER_N ASC, which is creation order 0, 1, 2)
        JsonObject listJson = target().path("/document/list")
                .queryParam("tag_id", tagId)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class);
        JsonArray docs = listJson.getJsonArray("documents");
        Assert.assertEquals(3, docs.size());
        Assert.assertEquals(doc1Id, docs.getJsonObject(0).getString("id"));
        Assert.assertEquals(doc2Id, docs.getJsonObject(1).getString("id"));
        Assert.assertEquals(doc3Id, docs.getJsonObject(2).getString("id"));

        // Reorder documents in this tag: Mango -> Apple -> Zebra
        Response response = target().path("/tag/" + tagId + "/document/reorder").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .post(Entity.form(new Form()
                        .param("document_ids_csv", doc3Id + "," + doc2Id + "," + doc1Id)));
        Assert.assertEquals(Status.OK, Status.fromStatusCode(response.getStatus()));

        // Verify reordered list: Mango -> Apple -> Zebra
        listJson = target().path("/document/list")
                .queryParam("tag_id", tagId)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class);
        docs = listJson.getJsonArray("documents");
        Assert.assertEquals(3, docs.size());
        Assert.assertEquals(doc3Id, docs.getJsonObject(0).getString("id"));
        Assert.assertEquals(doc2Id, docs.getJsonObject(1).getString("id"));
        Assert.assertEquals(doc1Id, docs.getJsonObject(2).getString("id"));

        // Test ghost cleanup: delete Mango document
        target().path("/document/" + doc3Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .delete();

        // Listing documents in tag now only returns 2 active documents (Apple, Zebra)
        listJson = target().path("/document/list")
                .queryParam("tag_id", tagId)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class);
        docs = listJson.getJsonArray("documents");
        Assert.assertEquals(2, docs.size());
        Assert.assertEquals(doc2Id, docs.getJsonObject(0).getString("id"));
        Assert.assertEquals(doc1Id, docs.getJsonObject(1).getString("id"));

        // Clean up remaining documents, tag, and user
        target().path("/document/" + doc1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .delete();
        target().path("/document/" + doc2Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .delete();
        target().path("/tag/" + tagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .delete();
        String adminToken = adminToken();
        target().path("/user/doc_reorder_user").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete();
    }

    /**
     * Test hierarchical tag permissions, inheritance break, union access, and container tags.
     */
    @Test
    public void testHierarchicalTagPermissions() {
        // Create test users
        clientUtil.createUser("h_admin", "tag_editor");
        clientUtil.createUser("h_reader");
        clientUtil.createUser("h_writer");
        clientUtil.createUser("h_unauth");
        String adminUserToken = clientUtil.login("h_admin");
        String readerToken = clientUtil.login("h_reader");
        String writerToken = clientUtil.login("h_writer");
        String unauthToken = clientUtil.login("h_unauth");

        // 1. h_admin creates RootTag
        JsonObject rootJson = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminUserToken)
                .put(Entity.form(new Form()
                        .param("name", "HRoot")
                        .param("color", "#111111")), JsonObject.class);
        String rootTagId = rootJson.getString("id");

        // Grant READ on RootTag to h_reader
        target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminUserToken)
                .put(Entity.form(new Form()
                        .param("source", rootTagId)
                        .param("perm", "READ")
                        .param("target", "h_reader")
                        .param("type", "USER")), JsonObject.class);

        // Grant WRITE on RootTag to h_writer
        target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminUserToken)
                .put(Entity.form(new Form()
                        .param("source", rootTagId)
                        .param("perm", "WRITE")
                        .param("target", "h_writer")
                        .param("type", "USER")), JsonObject.class);

        // 2. h_admin creates ChildTag under RootTag (inherit_acl = true)
        JsonObject childJson = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminUserToken)
                .put(Entity.form(new Form()
                        .param("name", "HChild")
                        .param("color", "#222222")
                        .param("parent", rootTagId)
                        .param("inherit_acl", "true")), JsonObject.class);
        String childTagId = childJson.getString("id");

        // h_admin creates DocInChild tagged with ChildTag
        JsonObject doc1Json = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminUserToken)
                .put(Entity.form(new Form()
                        .param("title", "DocInChild")
                        .param("language", "eng")
                        .param("tags", childTagId)), JsonObject.class);
        String docInChildId = doc1Json.getString("id");

        // Verify ChildTag inherits READ: h_reader can read ChildTag and DocInChild
        JsonObject childGet = target().path("/tag/" + childTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .get(JsonObject.class);
        Assert.assertEquals("HChild", childGet.getString("name"));
        Assert.assertTrue(childGet.getBoolean("inherit_acl"));
        Assert.assertFalse(childGet.getBoolean("is_container"));
        Assert.assertEquals(rootTagId, childGet.getString("parent"));

        JsonObject listReader = target().path("/document/list")
                .queryParam("tag_id", childTagId)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, listReader.getJsonArray("documents").size());
        Assert.assertEquals(docInChildId, listReader.getJsonArray("documents").getJsonObject(0).getString("id"));

        // Verify h_reader cannot WRITE to ChildTag (cannot update it)
        Response failUpdate = target().path("/tag/" + childTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .post(Entity.form(new Form()
                        .param("name", "HChild")
                        .param("color", "#333333")
                        .param("parent", rootTagId)));
        Assert.assertEquals(Status.NOT_FOUND, Status.fromStatusCode(failUpdate.getStatus()));

        // Verify ChildTag inherits WRITE: h_writer CAN update ChildTag
        Response successUpdate = target().path("/tag/" + childTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, writerToken)
                .post(Entity.form(new Form()
                        .param("name", "HChild")
                        .param("color", "#333333")
                        .param("parent", rootTagId)));
        Assert.assertEquals(Status.OK, Status.fromStatusCode(successUpdate.getStatus()));

        // Verify h_unauth cannot see ChildTag or DocInChild
        Response failGetTag = target().path("/tag/" + childTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, unauthToken)
                .get();
        Assert.assertEquals(Status.NOT_FOUND, Status.fromStatusCode(failGetTag.getStatus()));

        // 3. Test Broken Inheritance (inherit_acl = false)
        JsonObject secretJson = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminUserToken)
                .put(Entity.form(new Form()
                        .param("name", "HSecret")
                        .param("color", "#444444")
                        .param("parent", rootTagId)
                        .param("inherit_acl", "false")), JsonObject.class);
        String secretTagId = secretJson.getString("id");

        JsonObject docSecretJson = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminUserToken)
                .put(Entity.form(new Form()
                        .param("title", "DocInSecret")
                        .param("language", "eng")
                        .param("tags", secretTagId)), JsonObject.class);
        String docSecretId = docSecretJson.getString("id");

        // Verify h_reader & h_writer CANNOT access SecretTag or DocInSecret (inheritance broken!)
        Response failReaderSecret = target().path("/tag/" + secretTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .get();
        Assert.assertEquals(Status.NOT_FOUND, Status.fromStatusCode(failReaderSecret.getStatus()));

        Response failWriterSecret = target().path("/tag/" + secretTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, writerToken)
                .get();
        Assert.assertEquals(Status.NOT_FOUND, Status.fromStatusCode(failWriterSecret.getStatus()));

        JsonObject listReaderSecretDocs = target().path("/document/list")
                .queryParam("tag_id", secretTagId)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .get(JsonObject.class);
        Assert.assertEquals(0, listReaderSecretDocs.getJsonArray("documents").size());

        // Grant READ on SecretTag directly to h_unauth
        target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminUserToken)
                .put(Entity.form(new Form()
                        .param("source", secretTagId)
                        .param("perm", "READ")
                        .param("target", "h_unauth")
                        .param("type", "USER")), JsonObject.class);

        // Now h_unauth CAN see SecretTag and DocInSecret
        JsonObject secretGetUnauth = target().path("/tag/" + secretTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, unauthToken)
                .get(JsonObject.class);
        Assert.assertEquals("HSecret", secretGetUnauth.getString("name"));
        Assert.assertFalse(secretGetUnauth.getBoolean("inherit_acl"));

        JsonObject listUnauthDocs = target().path("/document/list")
                .queryParam("tag_id", secretTagId)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, unauthToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, listUnauthDocs.getJsonArray("documents").size());
        Assert.assertEquals(docSecretId, listUnauthDocs.getJsonArray("documents").getJsonObject(0).getString("id"));

        // 4. Test Multi-tag Union Access: DocMulti tagged with both SecretTag and ChildTag
        JsonObject docMultiJson = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminUserToken)
                .put(Entity.form(new Form()
                        .param("title", "DocMulti")
                        .param("language", "eng")
                        .param("tags", secretTagId)
                        .param("tags", childTagId)), JsonObject.class);
        String docMultiId = docMultiJson.getString("id");

        // h_reader can access DocMulti (via ChildTag) even though h_reader has no access to SecretTag
        JsonObject docMultiReader = target().path("/document/" + docMultiId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .get(JsonObject.class);
        Assert.assertEquals(docMultiId, docMultiReader.getString("id"));

        // h_unauth can access DocMulti (via SecretTag) even though h_unauth has no access to ChildTag
        JsonObject docMultiUnauth = target().path("/document/" + docMultiId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, unauthToken)
                .get(JsonObject.class);
        Assert.assertEquals(docMultiId, docMultiUnauth.getString("id"));

        // 5. Test Path Container Tag (is_container: true)
        // h_unauth only has access to SecretTag, parent RootTag must be returned as is_container: true
        JsonObject unauthTagList = target().path("/tag/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, unauthToken)
                .get(JsonObject.class);
        JsonArray unauthTags = unauthTagList.getJsonArray("tags");
        Assert.assertEquals(2, unauthTags.size());
        boolean foundRootContainer = false;
        boolean foundSecretTag = false;
        for (int i = 0; i < unauthTags.size(); i++) {
            JsonObject t = unauthTags.getJsonObject(i);
            if (t.getString("id").equals(rootTagId)) {
                foundRootContainer = true;
                Assert.assertTrue(t.getBoolean("is_container"));
                Assert.assertEquals(0, t.getInt("document_count"));
            } else if (t.getString("id").equals(secretTagId)) {
                foundSecretTag = true;
                Assert.assertFalse(t.getBoolean("is_container"));
                Assert.assertEquals(rootTagId, t.getString("parent"));
            }
        }
        Assert.assertTrue(foundRootContainer);
        Assert.assertTrue(foundSecretTag);

        // 6. Test State Transition: breaking & restoring inheritance on SubTag
        JsonObject subJson = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminUserToken)
                .put(Entity.form(new Form()
                        .param("name", "HSub")
                        .param("color", "#555555")
                        .param("parent", rootTagId)
                        .param("inherit_acl", "true")), JsonObject.class);
        String subTagId = subJson.getString("id");

        // Initially inherits: inherited_acls has RootTag's ACLs
        JsonObject subGet1 = target().path("/tag/" + subTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminUserToken)
                .get(JsonObject.class);
        Assert.assertTrue(subGet1.getJsonArray("inherited_acls").size() >= 2);

        // Break inheritance: POST inherit_acl = false -> parent ACLs copied to direct ACLs
        target().path("/tag/" + subTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminUserToken)
                .post(Entity.form(new Form()
                        .param("name", "HSub")
                        .param("color", "#555555")
                        .param("parent", rootTagId)
                        .param("inherit_acl", "false")));

        JsonObject subGet2 = target().path("/tag/" + subTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminUserToken)
                .get(JsonObject.class);
        Assert.assertFalse(subGet2.getBoolean("inherit_acl"));
        Assert.assertEquals(0, subGet2.getJsonArray("inherited_acls").size());
        Assert.assertTrue(subGet2.getJsonArray("acls").size() >= 2);

        // Restore inheritance: POST inherit_acl = true -> direct ACLs cleared, inherited_acls restored
        target().path("/tag/" + subTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminUserToken)
                .post(Entity.form(new Form()
                        .param("name", "HSub")
                        .param("color", "#555555")
                        .param("parent", rootTagId)
                        .param("inherit_acl", "true")));

        JsonObject subGet3 = target().path("/tag/" + subTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminUserToken)
                .get(JsonObject.class);
        Assert.assertTrue(subGet3.getBoolean("inherit_acl"));
        Assert.assertEquals(0, subGet3.getJsonArray("acls").size());
        Assert.assertTrue(subGet3.getJsonArray("inherited_acls").size() >= 2);

        // 5. Test Tag Report Export endpoint (/tag/export) for JSON, XLSX, HTML, PDF
        // Missing tag_id -> 400 Bad Request
        Response missingTagResp = target().path("/tag/export")
                .queryParam("format", "json")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .get();
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(missingTagResp.getStatus()));

        // Invalid format -> 400 Bad Request
        Response invalidFmtResp = target().path("/tag/export")
                .queryParam("tag_id", rootTagId)
                .queryParam("format", "csv")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .get();
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(invalidFmtResp.getStatus()));

        // Unauthorized user requesting a tag they have no permission on -> 403 Forbidden
        Response unauthExportResp = target().path("/tag/export")
                .queryParam("tag_id", childTagId)
                .queryParam("format", "json")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, unauthToken)
                .get();
        Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(unauthExportResp.getStatus()));

        // Authorized reader exports RootTag with include_children=true in JSON format
        // Note: SecretTag (inherit_acl=false) must NOT be included for h_reader, while RootTag, ChildTag, SubTag are included
        Response jsonExportResp = target().path("/tag/export")
                .queryParam("tag_id", rootTagId)
                .queryParam("format", "json")
                .queryParam("include_children", "true")
                .queryParam("include_date", "false")
                .queryParam("include_description", "false")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .get();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(jsonExportResp.getStatus()));
        Assert.assertTrue(jsonExportResp.getHeaderString("Content-Disposition").contains(".zip"));
        byte[] jsonZipBytes = jsonExportResp.readEntity(byte[].class);
        JsonObject exportedJson = null;
        String readmeContent = null;
        try (java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(
                new java.io.ByteArrayInputStream(jsonZipBytes), java.nio.charset.StandardCharsets.UTF_8)) {
            java.util.zip.ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                String content = new String(zis.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                if (entry.getName().endsWith(".json")) {
                    exportedJson = jakarta.json.Json.createReader(new java.io.StringReader(content)).readObject();
                } else if ("README.md".equals(entry.getName())) {
                    readmeContent = content;
                }
                zis.closeEntry();
            }
        } catch (java.io.IOException e) {
            Assert.fail("Failed to read JSON ZIP export: " + e.getMessage());
        }
        Assert.assertNotNull(exportedJson);
        Assert.assertNotNull(readmeContent);
        Assert.assertTrue(readmeContent.contains("# Tag Report JSON Export Schema"));
        Assert.assertEquals(3, exportedJson.getJsonObject("statistics").getInt("total_tags"));

        // XLSX export
        Response xlsxExportResp = target().path("/tag/export")
                .queryParam("tag_id", rootTagId)
                .queryParam("format", "xlsx")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .get();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(xlsxExportResp.getStatus()));
        Assert.assertTrue(xlsxExportResp.getHeaderString("Content-Disposition").contains(".xlsx"));
        byte[] xlsxBytes = xlsxExportResp.readEntity(byte[].class);
        Assert.assertTrue(xlsxBytes.length > 500);

        // HTML export
        Response htmlExportResp = target().path("/tag/export")
                .queryParam("tag_id", rootTagId)
                .queryParam("format", "html")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .get();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(htmlExportResp.getStatus()));
        Assert.assertTrue(htmlExportResp.getHeaderString("Content-Disposition").contains(".html"));
        String htmlBody = htmlExportResp.readEntity(String.class);
        Assert.assertTrue(htmlBody.contains("HRoot"));
        Assert.assertTrue(htmlBody.contains("HChild"));
        Assert.assertFalse(htmlBody.contains("HSecret"));

        // PDF export
        Response pdfExportResp = target().path("/tag/export")
                .queryParam("tag_id", rootTagId)
                .queryParam("format", "pdf")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .get();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(pdfExportResp.getStatus()));
        Assert.assertTrue(pdfExportResp.getHeaderString("Content-Disposition").contains(".pdf"));
        byte[] pdfBytes = pdfExportResp.readEntity(byte[].class);
        Assert.assertTrue(pdfBytes.length > 500);

        // Cleanup
        target().path("/document/" + docMultiId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminUserToken).delete();
        target().path("/document/" + docSecretId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminUserToken).delete();
        target().path("/document/" + docInChildId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminUserToken).delete();
        target().path("/tag/" + subTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminUserToken).delete();
        target().path("/tag/" + secretTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminUserToken).delete();
        target().path("/tag/" + childTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminUserToken).delete();
        target().path("/tag/" + rootTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminUserToken).delete();
        String sysAdminToken = adminToken();
        target().path("/user/h_admin").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, sysAdminToken).delete();
        target().path("/user/h_reader").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, sysAdminToken).delete();
        target().path("/user/h_writer").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, sysAdminToken).delete();
        target().path("/user/h_unauth").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, sysAdminToken).delete();
    }

    /**
     * Test hidden tag creation, filtering, and visibility toggle.
     */
    @Test
    public void testHiddenTag() {
        clientUtil.createUser("hidden_tag_user", "tag_editor");
        String userToken = clientUtil.login("hidden_tag_user");

        JsonObject visibleJson = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .put(Entity.form(new Form()
                        .param("name", "VisibleTag")
                        .param("color", "#111111")), JsonObject.class);
        String visibleId = visibleJson.getString("id");

        JsonObject hiddenJson = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .put(Entity.form(new Form()
                        .param("name", "SecretHiddenTag")
                        .param("color", "#222222")
                        .param("hidden", "true")), JsonObject.class);
        String hiddenId = hiddenJson.getString("id");

        // Child tag under a hidden parent should also be effectively hidden
        target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .put(Entity.form(new Form()
                        .param("name", "ChildUnderHidden")
                        .param("color", "#333333")
                        .param("parent", hiddenId)), JsonObject.class);

        // Default /tag/list excludes both the hidden parent and its child
        JsonObject defaultList = target().path("/tag/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, defaultList.getJsonArray("tags").size());
        Assert.assertEquals(visibleId, defaultList.getJsonArray("tags").getJsonObject(0).getString("id"));

        // include_hidden=true includes all 3 tags
        JsonObject allList = target().path("/tag/list").queryParam("include_hidden", true).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class);
        Assert.assertEquals(3, allList.getJsonArray("tags").size());

        // Toggle hidden=false on parent restores both parent and child in default /tag/list
        target().path("/tag/" + hiddenId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .post(Entity.form(new Form().param("hidden", "false")), JsonObject.class);
        JsonObject afterToggle = target().path("/tag/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class);
        Assert.assertEquals(3, afterToggle.getJsonArray("tags").size());
    }

    /**
     * Test tag description create, normalize, validation, document response, update and clear.
     */
    @Test
    public void testTagDescription() {
        clientUtil.createUser("tag_desc_user", "tag_editor");
        String userToken = clientUtil.login("tag_desc_user");

        // Reject description longer than 200 characters
        String tooLong = new String(new char[201]).replace('\0', 'a');
        Response tooLongRes = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .put(Entity.form(new Form()
                        .param("name", "TooLongDesc")
                        .param("color", "#3a87ad")
                        .param("description", tooLong)));
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(tooLongRes.getStatus()));

        // Create tag with description containing line breaks & surrounding spaces -> normalized single-line
        JsonObject created = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .put(Entity.form(new Form()
                        .param("name", "DescTag")
                        .param("color", "#3a87ad")
                        .param("description", "  Line 1\r\nLine 2  ")), JsonObject.class);
        String tagId = created.getString("id");

        // GET /tag/{id} returns normalized description
        JsonObject tagDetail = target().path("/tag/" + tagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class);
        Assert.assertEquals("Line 1 Line 2", tagDetail.getString("description"));

        // GET /tag/list returns description
        JsonObject tagList = target().path("/tag/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class);
        Assert.assertEquals("Line 1 Line 2", tagList.getJsonArray("tags").getJsonObject(0).getString("description"));

        // Document tag payload also includes description for tooltip display
        JsonObject docCreated = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .put(Entity.form(new Form()
                        .param("title", "Doc With Described Tag")
                        .param("language", "eng")
                        .param("tags", tagId)), JsonObject.class);
        JsonObject docDetail = target().path("/document/" + docCreated.getString("id")).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class);
        Assert.assertEquals("Line 1 Line 2", docDetail.getJsonArray("tags").getJsonObject(0).getString("description"));

        // POST /tag/{id} omitting description preserves existing description
        target().path("/tag/" + tagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .post(Entity.form(new Form()
                        .param("name", "DescTag")
                        .param("color", "#123456")), JsonObject.class);
        tagDetail = target().path("/tag/" + tagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class);
        Assert.assertEquals("Line 1 Line 2", tagDetail.getString("description"));

        // POST /tag/{id} with new description updates it
        target().path("/tag/" + tagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .post(Entity.form(new Form()
                        .param("description", "Updated description")), JsonObject.class);
        tagDetail = target().path("/tag/" + tagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class);
        Assert.assertEquals("Updated description", tagDetail.getString("description"));

        // POST /tag/{id} with empty description clears it
        target().path("/tag/" + tagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .post(Entity.form(new Form()
                        .param("description", "   ")), JsonObject.class);
        tagDetail = target().path("/tag/" + tagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class);
        Assert.assertFalse(tagDetail.containsKey("description"));
    }

    /**
     * Test direct tag document listing, untagged document listing, and POST /document/{id}/tags
     * (including preserving hidden tags).
     */
    @Test
    public void testTagTreeDocumentsAndQuickTagging() {
        clientUtil.createUser("tag_tree_doc_user", "tag_editor");
        String userToken = clientUtil.login("tag_tree_doc_user");

        // Create parent tag, child tag, and hidden tag
        String parentTagId = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .put(Entity.form(new Form().param("name", "ParentFolder").param("color", "#3a87ad")), JsonObject.class)
                .getString("id");
        String childTagId = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .put(Entity.form(new Form().param("name", "ChildFolder").param("color", "#28a745").param("parent", parentTagId)), JsonObject.class)
                .getString("id");
        String hiddenTagId = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .put(Entity.form(new Form().param("name", "SysHiddenTag").param("color", "#6c757d").param("hidden", "true")), JsonObject.class)
                .getString("id");

        // Create 1 untagged doc and 1 doc directly in ChildFolder + SysHiddenTag
        String untaggedDocId = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .put(Entity.form(new Form().param("title", "Untagged Doc").param("language", "eng")), JsonObject.class)
                .getString("id");
        String childDocId = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .put(Entity.form(new Form()
                        .param("title", "Child Doc")
                        .param("language", "eng")
                        .param("tags", childTagId)
                        .param("tags", hiddenTagId)), JsonObject.class)
                .getString("id");

        // GET /tag/list includes direct_document_count (0 on parent, 1 on child)
        JsonObject tagList = target().path("/tag/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class);
        for (int i = 0; i < tagList.getJsonArray("tags").size(); i++) {
            JsonObject t = tagList.getJsonArray("tags").getJsonObject(i);
            if (parentTagId.equals(t.getString("id"))) {
                Assert.assertEquals(0, t.getInt("direct_document_count"));
            } else if (childTagId.equals(t.getString("id"))) {
                Assert.assertEquals(1, t.getInt("direct_document_count"));
            }
        }

        // Direct docs under parent = 0, under child = 1, untagged = 1
        JsonObject parentDocs = target().path("/tag/" + parentTagId + "/documents").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class);
        Assert.assertEquals(0, parentDocs.getInt("total"));

        JsonObject childDocs = target().path("/tag/" + childTagId + "/documents").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, childDocs.getInt("total"));
        Assert.assertEquals(childDocId, childDocs.getJsonArray("documents").getJsonObject(0).getString("id"));
        Assert.assertEquals("tag_tree_doc_user", childDocs.getJsonArray("documents").getJsonObject(0).getString("creator"));
        Assert.assertEquals(0, childDocs.getJsonArray("documents").getJsonObject(0).getInt("file_count"));
        Assert.assertTrue(childDocs.getJsonArray("documents").getJsonObject(0).getBoolean("writable"));

        JsonObject untaggedDocs = target().path("/tag/untagged/documents").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, untaggedDocs.getInt("total"));
        Assert.assertEquals(untaggedDocId, untaggedDocs.getJsonArray("documents").getJsonObject(0).getString("id"));
        Assert.assertEquals("tag_tree_doc_user", untaggedDocs.getJsonArray("documents").getJsonObject(0).getString("creator"));
        Assert.assertEquals(0, untaggedDocs.getJsonArray("documents").getJsonObject(0).getInt("file_count"));

        // Quick-tag childDoc to move from childTag -> parentTag (omitting hiddenTagId): preserve_hidden keeps hiddenTagId!
        JsonObject updated = target().path("/document/" + childDocId + "/tags").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .post(Entity.form(new Form().param("tags", parentTagId)), JsonObject.class);
        Assert.assertEquals("ok", updated.getString("status"));
        java.util.Set<String> resultingIds = new java.util.HashSet<>();
        for (int i = 0; i < updated.getJsonArray("tags").size(); i++) {
            resultingIds.add(updated.getJsonArray("tags").getJsonObject(i).getString("id"));
        }
        Assert.assertTrue(resultingIds.contains(parentTagId));
        Assert.assertTrue("Hidden tag must be preserved", resultingIds.contains(hiddenTagId));
        Assert.assertFalse(resultingIds.contains(childTagId));

        // Quick-tag untaggedDoc into parentTag -> untagged count drops to 0
        target().path("/document/" + untaggedDocId + "/tags").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .post(Entity.form(new Form().param("tags", parentTagId)), JsonObject.class);
        JsonObject untaggedAfter = target().path("/tag/untagged/documents").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class);
        Assert.assertEquals(0, untaggedAfter.getInt("total"));
    }

    /**
     * Test that a user with only READ permission on a tag cannot attach it to a document
     * or remove it from a document, while retaining the ability to edit other document fields.
     */
    @Test
    public void testReadOnlyTagCannotBeAttachedOrRemoved() {
        clientUtil.createUser("dcc_owner", "tag_editor");
        clientUtil.createUser("dcc_reader");
        String ownerToken = clientUtil.login("dcc_owner");
        String readerToken = clientUtil.login("dcc_reader");

        // Owner creates tag "DCC" and grants dcc_reader READ-only ACL
        String dccTagId = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .put(Entity.form(new Form().param("name", "DCC").param("color", "#3a87ad")), JsonObject.class)
                .getString("id");
        target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .put(Entity.form(new Form()
                        .param("source", dccTagId)
                        .param("perm", "READ")
                        .param("target", "dcc_reader")
                        .param("type", "USER")), JsonObject.class);

        // 1. Reader sees DCC in /tag/list with writable=false
        JsonObject readerTags = target().path("/tag/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .get(JsonObject.class);
        boolean foundDcc = false;
        for (int i = 0; i < readerTags.getJsonArray("tags").size(); i++) {
            JsonObject t = readerTags.getJsonArray("tags").getJsonObject(i);
            if (dccTagId.equals(t.getString("id"))) {
                foundDcc = true;
                Assert.assertFalse("READ-only tag must report writable=false", t.getBoolean("writable"));
            }
        }
        Assert.assertTrue(foundDcc);

        // 2. Reader creating a new document with read-only DCC tag is rejected with 403
        Response createWithRoTag = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .put(Entity.form(new Form()
                        .param("title", "Unauthorized DCC Doc")
                        .param("language", "eng")
                        .param("tags", dccTagId)));
        Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(createWithRoTag.getStatus()));

        // 3. Reader creates an untagged document, then tries to attach DCC via POST /document/{id}/tags -> 403
        String readerDocId = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .put(Entity.form(new Form()
                        .param("title", "Reader Own Doc")
                        .param("language", "eng")), JsonObject.class)
                .getString("id");
        Response attachRoTag = target().path("/document/" + readerDocId + "/tags").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .post(Entity.form(new Form().param("tags", dccTagId)));
        Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(attachRoTag.getStatus()));

        // 4. Owner creates a DCC-tagged doc and grants reader WRITE on the doc itself (still READ-only on DCC)
        String controlledDocId = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .put(Entity.form(new Form()
                        .param("title", "Controlled Doc")
                        .param("language", "eng")
                        .param("tags", dccTagId)), JsonObject.class)
                .getString("id");
        target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .put(Entity.form(new Form()
                        .param("source", controlledDocId)
                        .param("perm", "WRITE")
                        .param("target", "dcc_reader")
                        .param("type", "USER")), JsonObject.class);

        // Reader trying to remove DCC from controlledDoc -> 403
        Response removeRoTag = target().path("/document/" + controlledDocId + "/tags").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .post(Entity.form(new Form()));
        Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(removeRoTag.getStatus()));

        // Reader keeping DCC intact while updating title -> 200 OK
        Response keepRoTag = target().path("/document/" + controlledDocId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .post(Entity.form(new Form()
                        .param("title", "Controlled Doc Updated")
                        .param("language", "eng")
                        .param("tags", dccTagId)));
        Assert.assertEquals(Status.OK, Status.fromStatusCode(keepRoTag.getStatus()));

        // 5. Once granted WRITE on DCC, reader can attach and remove DCC freely
        target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .put(Entity.form(new Form()
                        .param("source", dccTagId)
                        .param("perm", "WRITE")
                        .param("target", "dcc_reader")
                        .param("type", "USER")), JsonObject.class);
        Response attachAllowed = target().path("/document/" + readerDocId + "/tags").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .post(Entity.form(new Form().param("tags", dccTagId)));
        Assert.assertEquals(Status.OK, Status.fromStatusCode(attachAllowed.getStatus()));
    }

    /**
     * Test hierarchical ZIP download under a tag with download permission filtering and _manifest.txt.
     */
    @Test
    public void testTagHierarchyZipDownload() throws Exception {
        clientUtil.createUser("zip_owner", "tag_editor");
        clientUtil.createUser("zip_reader");
        String ownerToken = clientUtil.login("zip_owner");
        String readerToken = clientUtil.login("zip_reader");
        String adminToken = clientUtil.login("admin", "superSecure", false);

        // Disable global file download so per-document allow_download is enforced
        Response disableResp = target().path("/app/file_download").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("enabled", "false")));
        Assert.assertEquals(Status.OK, Status.fromStatusCode(disableResp.getStatus()));

        try {
            // Create Parent -> Child tags and grant zip_reader READ on Parent (inherited by Child)
            String parentId = target().path("/tag").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                    .put(Entity.form(new Form().param("name", "ISO2026").param("color", "#3a87ad")), JsonObject.class)
                    .getString("id");
            String childId = target().path("/tag").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                    .put(Entity.form(new Form().param("name", "Validation").param("color", "#28a745").param("parent", parentId)), JsonObject.class)
                    .getString("id");
            target().path("/acl").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                    .put(Entity.form(new Form()
                            .param("source", parentId)
                            .param("perm", "READ")
                            .param("target", "zip_reader")
                            .param("type", "USER")), JsonObject.class);

            // Create 2 documents under Child: one allow_download=true, one allow_download=false
            String allowedDocId = target().path("/document").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                    .put(Entity.form(new Form()
                            .param("title", "AllowedDoc")
                            .param("language", "eng")
                            .param("allow_download", "true")
                            .param("tags", childId)), JsonObject.class)
                    .getString("id");
            String deniedDocId = target().path("/document").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                    .put(Entity.form(new Form()
                            .param("title", "DeniedDoc")
                            .param("language", "eng")
                            .param("allow_download", "false")
                            .param("tags", childId)), JsonObject.class)
                    .getString("id");

            // Upload 1 text file to each document (and a 2nd version of public.txt to test include_versions=true)
            byte[] allowedBytesV1 = "allowed-content-v1".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] allowedBytesV2 = "allowed-content-v2".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] deniedBytes = "secret-no-download".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            org.glassfish.jersey.media.multipart.FormDataMultiPart mp1 = new org.glassfish.jersey.media.multipart.FormDataMultiPart();
            mp1.field("id", allowedDocId);
            mp1.bodyPart(new org.glassfish.jersey.media.multipart.file.StreamDataBodyPart("file",
                    new java.io.ByteArrayInputStream(allowedBytesV1), "public.txt"));
            String publicV1Id = target().path("/file").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                    .put(Entity.entity(mp1, org.glassfish.jersey.media.multipart.MultiPartMediaTypes.createFormData()), JsonObject.class)
                    .getString("id");

            org.glassfish.jersey.media.multipart.FormDataMultiPart mp1v2 = new org.glassfish.jersey.media.multipart.FormDataMultiPart();
            mp1v2.field("id", allowedDocId);
            mp1v2.field("previousFileId", publicV1Id);
            mp1v2.bodyPart(new org.glassfish.jersey.media.multipart.file.StreamDataBodyPart("file",
                    new java.io.ByteArrayInputStream(allowedBytesV2), "public.txt"));
            target().path("/file").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                    .put(Entity.entity(mp1v2, org.glassfish.jersey.media.multipart.MultiPartMediaTypes.createFormData()), JsonObject.class);

            org.glassfish.jersey.media.multipart.FormDataMultiPart mp2 = new org.glassfish.jersey.media.multipart.FormDataMultiPart();
            mp2.field("id", deniedDocId);
            mp2.bodyPart(new org.glassfish.jersey.media.multipart.file.StreamDataBodyPart("file",
                    new java.io.ByteArrayInputStream(deniedBytes), "restricted.txt"));
            target().path("/file").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                    .put(Entity.entity(mp2, org.glassfish.jersey.media.multipart.MultiPartMediaTypes.createFormData()), JsonObject.class);

            // Download ZIP as zip_reader from Parent tag (latest versions only)
            Response zipResp = target().path("/tag/" + parentId + "/zip").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                    .get();
            Assert.assertEquals(Status.OK, Status.fromStatusCode(zipResp.getStatus()));
            byte[] zipBytes = zipResp.readEntity(byte[].class);

            java.util.Map<String, String> entries = new java.util.HashMap<>();
            try (java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(
                    new java.io.ByteArrayInputStream(zipBytes), java.nio.charset.StandardCharsets.UTF_8)) {
                java.util.zip.ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    entries.put(entry.getName(), new String(zis.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                }
            }

            // Allowed latest file must be present under ISO2026/Validation/AllowedDoc/public.txt
            Assert.assertTrue("Expected allowed file in hierarchical path", entries.containsKey("ISO2026/Validation/AllowedDoc/public.txt"));
            Assert.assertEquals("allowed-content-v2", entries.get("ISO2026/Validation/AllowedDoc/public.txt"));

            // Denied file must NOT be packaged into the ZIP
            Assert.assertFalse("Restricted file must not be included in ZIP", entries.containsKey("ISO2026/Validation/DeniedDoc/restricted.txt"));

            // _manifest.txt must exist and list BOTH the included file and the skipped restricted file
            Assert.assertTrue("Expected _manifest.txt in ZIP", entries.containsKey("_manifest.txt"));
            String manifest = entries.get("_manifest.txt");
            Assert.assertTrue(manifest.contains("[O] ISO2026/Validation/AllowedDoc/public.txt"));
            Assert.assertTrue(manifest.contains("[X] ISO2026/Validation/DeniedDoc/restricted.txt"));

            // Download ZIP with include_versions=true as READ-only reader -> historical versions are restricted to WRITE users
            Response zipHistReaderResp = target().path("/tag/" + parentId + "/zip")
                    .queryParam("include_versions", "true")
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                    .get();
            Assert.assertEquals(Status.OK, Status.fromStatusCode(zipHistReaderResp.getStatus()));
            java.util.Map<String, String> readerHistEntries = new java.util.HashMap<>();
            try (java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(
                    new java.io.ByteArrayInputStream(zipHistReaderResp.readEntity(byte[].class)), java.nio.charset.StandardCharsets.UTF_8)) {
                java.util.zip.ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    readerHistEntries.put(entry.getName(), new String(zis.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                }
            }
            Assert.assertNull("READ-only user must not receive historical v1", readerHistEntries.get("ISO2026/Validation/AllowedDoc/public_#1.txt"));
            Assert.assertEquals("allowed-content-v2", readerHistEntries.get("ISO2026/Validation/AllowedDoc/public.txt"));

            // Download ZIP with include_versions=true as WRITE owner -> multi-version file gets _#1 / _#2
            Response zipHistResp = target().path("/tag/" + parentId + "/zip")
                    .queryParam("include_versions", "true")
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                    .get();
            Assert.assertEquals(Status.OK, Status.fromStatusCode(zipHistResp.getStatus()));
            java.util.Map<String, String> histEntries = new java.util.HashMap<>();
            try (java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(
                    new java.io.ByteArrayInputStream(zipHistResp.readEntity(byte[].class)), java.nio.charset.StandardCharsets.UTF_8)) {
                java.util.zip.ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    histEntries.put(entry.getName(), new String(zis.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                }
            }
            Assert.assertEquals("allowed-content-v1", histEntries.get("ISO2026/Validation/AllowedDoc/public_#1.txt"));
            Assert.assertEquals("allowed-content-v2", histEntries.get("ISO2026/Validation/AllowedDoc/public_#2.txt"));
            String histManifest = histEntries.get("_manifest.txt");
            Assert.assertTrue(histManifest.contains("[O] ISO2026/Validation/AllowedDoc/public_#1.txt"));
            Assert.assertTrue(histManifest.contains("[O] ISO2026/Validation/AllowedDoc/public_#2.txt"));
        } finally {
            target().path("/app/file_download").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form().param("enabled", "true")));
        }
    }

    /**
     * End-to-end positive and negative tests for Personal Tag Space:
     * lazy idempotent provisioning, strict privacy isolation, non-tag-manager 403 boundary,
     * 5-level depth cap, root protection, ACL block, cross-boundary move block, global toggle OFF
     * preservation, and offboarding asset transfer unprotection + rename.
     */
    @Test
    public void testPersonalTagSpaceLifecycleAndGuardrails() throws Exception {
        clientUtil.createUser("ps_alice");
        clientUtil.createUser("ps_bob");
        clientUtil.createUser("ps_charlie");
        String aliceToken = clientUtil.login("ps_alice");
        String bobToken = clientUtil.login("ps_bob");
        String charlieToken = clientUtil.login("ps_charlie");
        String adminToken = clientUtil.login("admin", "superSecure", false);

        try {
            // 1. Default global toggle is enabled in GET /api/app
            JsonObject appInfo = target().path("/app").request().get(JsonObject.class);
            Assert.assertTrue("personal_tag_space_enabled must default to true",
                    appInfo.getBoolean("personal_tag_space_enabled"));

            // 2. Non-tag-manager CANNOT create shared root tag (403 TagManageForbidden)
            Response rootDenied = target().path("/tag").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .put(Entity.form(new Form().param("name", "UnauthorizedRoot").param("color", "#2563eb")));
            Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(rootDenied.getStatus()));
            Assert.assertEquals("TagManageForbidden", rootDenied.readEntity(JsonObject.class).getString("type"));

            // 3. Lazy idempotent provisioning via POST /tag/personal/ensure
            JsonObject ens1 = target().path("/tag/personal/ensure").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .post(Entity.form(new Form()), JsonObject.class);
            Assert.assertTrue(ens1.getBoolean("enabled"));
            String aliceRootId = ens1.getString("tag_id");
            Assert.assertNotNull(aliceRootId);

            JsonObject ens2 = target().path("/tag/personal/ensure").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .post(Entity.form(new Form()), JsonObject.class);
            Assert.assertEquals("Repeated ensure must return the exact same personal root ID",
                    aliceRootId, ens2.getString("tag_id"));

            // 4. Privacy isolation: neither Bob nor ADMIN sees Alice's personal space
            JsonArray bobTags = target().path("/tag/list").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                    .get(JsonObject.class).getJsonArray("tags");
            for (int i = 0; i < bobTags.size(); i++) {
                Assert.assertNotEquals(aliceRootId, bobTags.getJsonObject(i).getString("id"));
            }
            JsonArray adminTags = target().path("/tag/list").queryParam("include_hidden", true).request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .get(JsonObject.class).getJsonArray("tags");
            for (int i = 0; i < adminTags.size(); i++) {
                Assert.assertNotEquals(aliceRootId, adminTags.getJsonObject(i).getString("id"));
            }
            Response adminDirectGet = target().path("/tag/" + aliceRootId).request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .get();
            Assert.assertEquals("ADMIN must receive 404 on direct GET of another user's personal root",
                    Status.NOT_FOUND, Status.fromStatusCode(adminDirectGet.getStatus()));

            // 5. Regular user creates nested subtags under own personal root up to Level 5; Level 6 blocked
            String l2Id = target().path("/tag").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .put(Entity.form(new Form().param("name", "Notes_L2").param("color", "#0f766e")
                            .param("parent", aliceRootId).param("hidden", "true")), JsonObject.class)
                    .getString("id");
            JsonObject l2Detail = target().path("/tag/" + l2Id).request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .get(JsonObject.class);
            Assert.assertTrue(l2Detail.getBoolean("is_personal"));
            Assert.assertFalse(l2Detail.getBoolean("personal_root"));
            Assert.assertFalse("Personal subtags must force hidden=false", l2Detail.getBoolean("hidden"));
            Assert.assertTrue("Personal subtags must force inherit_acl=true", l2Detail.getBoolean("inherit_acl"));

            String l3Id = target().path("/tag").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .put(Entity.form(new Form().param("name", "L3").param("color", "#0f766e").param("parent", l2Id)), JsonObject.class)
                    .getString("id");
            String l4Id = target().path("/tag").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .put(Entity.form(new Form().param("name", "L4").param("color", "#0f766e").param("parent", l3Id)), JsonObject.class)
                    .getString("id");
            String l5Id = target().path("/tag").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .put(Entity.form(new Form().param("name", "L5").param("color", "#0f766e").param("parent", l4Id)), JsonObject.class)
                    .getString("id");
            Assert.assertNotNull(l5Id);

            Response l6Blocked = target().path("/tag").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .put(Entity.form(new Form().param("name", "L6").param("color", "#0f766e").param("parent", l5Id)));
            Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(l6Blocked.getStatus()));
            Assert.assertEquals("TagDepthLimitExceeded", l6Blocked.readEntity(JsonObject.class).getString("type"));

            // 5b. Document tagged exclusively inside Alice's personal space must be invisible to ADMIN too
            String alicePrivateDocId = target().path("/document").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .put(Entity.form(new Form()
                            .param("title", "AlicePersonalSecretOnly")
                            .param("language", "eng")
                            .param("tags", l2Id)), JsonObject.class)
                    .getString("id");
            Response adminDocGet = target().path("/document/" + alicePrivateDocId).request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .get();
            Assert.assertEquals("ADMIN must get 404 on document exclusively in Alice's personal space",
                    Status.NOT_FOUND, Status.fromStatusCode(adminDocGet.getStatus()));
            JsonArray adminSearchDocs = target().path("/document/list")
                    .queryParam("search", "AlicePersonalSecretOnly")
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .get(JsonObject.class).getJsonArray("documents");
            Assert.assertEquals("ADMIN search must not return Alice's purely-personal-space document",
                    0, adminSearchDocs.size());

            // 5c. ADMIN audit log must NOT leak Alice's personal tag names or purely-personal document title
            JsonArray adminAuditLogs = target().path("/auditlog")
                    .queryParam("limit", 100)
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .get(JsonObject.class).getJsonArray("logs");
            for (int i = 0; i < adminAuditLogs.size(); i++) {
                JsonObject logEntry = adminAuditLogs.getJsonObject(i);
                String targetId = logEntry.isNull("target") ? "" : logEntry.getString("target");
                String msg = logEntry.isNull("message") ? "" : logEntry.getString("message");
                Assert.assertNotEquals("ADMIN audit log must not leak Alice personal root", aliceRootId, targetId);
                Assert.assertNotEquals("ADMIN audit log must not leak Alice L2 personal subtag", l2Id, targetId);
                Assert.assertNotEquals("ADMIN audit log must not leak Alice purely-personal doc", alicePrivateDocId, targetId);
                Assert.assertFalse("ADMIN audit log must not leak Alice private doc title", msg.contains("AlicePersonalSecretOnly"));
                Assert.assertFalse("ADMIN audit log must not leak Alice private subtag name", msg.contains("Notes_L2"));
            }

            // 6. Personal root protection: rename, reparent, delete blocked; color & description allowed
            Response rootRename = target().path("/tag/" + aliceRootId).request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .post(Entity.form(new Form().param("name", "HackedName")));
            Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(rootRename.getStatus()));
            Assert.assertEquals("PersonalRootTagProtected", rootRename.readEntity(JsonObject.class).getString("type"));

            Response rootDelete = target().path("/tag/" + aliceRootId).request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .delete();
            Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(rootDelete.getStatus()));
            Assert.assertEquals("PersonalRootTagProtected", rootDelete.readEntity(JsonObject.class).getString("type"));

            Response rootStyleOk = target().path("/tag/" + aliceRootId).request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .post(Entity.form(new Form().param("color", "#1d4ed8").param("description", "Alice private workspace")));
            Assert.assertEquals(Status.OK, Status.fromStatusCode(rootStyleOk.getStatus()));

            // 7. Strict ACL lock on personal root & personal subtag (403 PersonalTagAclForbidden)
            Response shareRootAcl = target().path("/acl").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .put(Entity.form(new Form()
                            .param("source", aliceRootId)
                            .param("perm", "READ")
                            .param("target", "ps_bob")
                            .param("type", "USER")));
            Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(shareRootAcl.getStatus()));
            Assert.assertEquals("PersonalTagAclForbidden", shareRootAcl.readEntity(JsonObject.class).getString("type"));

            Response shareSubAcl = target().path("/acl").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .put(Entity.form(new Form()
                            .param("source", l2Id)
                            .param("perm", "READ")
                            .param("target", "ps_bob")
                            .param("type", "USER")));
            Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(shareSubAcl.getStatus()));
            Assert.assertEquals("PersonalTagAclForbidden", shareSubAcl.readEntity(JsonObject.class).getString("type"));

            // 8. Cross-boundary move protection (personal -> root/public AND public -> personal)
            String pubTagId = target().path("/tag").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .put(Entity.form(new Form().param("name", "PublicCorp").param("color", "#2563eb")), JsonObject.class)
                    .getString("id");
            JsonObject adminEns = target().path("/tag/personal/ensure").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form()), JsonObject.class);
            String adminPersonalRootId = adminEns.getString("tag_id");

            // Personal subtag -> root blocked
            Response moveOut = target().path("/tag/" + l2Id).request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .post(Entity.form(new Form().param("name", "Notes_L2").param("parent", "")));
            Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(moveOut.getStatus()));
            Assert.assertEquals("PersonalTagBoundaryViolation", moveOut.readEntity(JsonObject.class).getString("type"));

            // Public tag -> personal root blocked (even for ADMIN)
            Response moveIn = target().path("/tag/" + pubTagId).request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form().param("name", "PublicCorp").param("parent", adminPersonalRootId)));
            Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(moveIn.getStatus()));
            Assert.assertEquals("PersonalTagBoundaryViolation", moveIn.readEntity(JsonObject.class).getString("type"));

            // 9. Global toggle OFF: preserves existing personal tags, stops new provisioning & new subtag creation
            Response toggleOff = target().path("/app/personal_tag_space").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form().param("enabled", "false")));
            Assert.assertEquals(Status.OK, Status.fromStatusCode(toggleOff.getStatus()));

            JsonObject charlieEnsOff = target().path("/tag/personal/ensure").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, charlieToken)
                    .post(Entity.form(new Form()), JsonObject.class);
            Assert.assertFalse(charlieEnsOff.getBoolean("enabled"));
            Assert.assertTrue("New user must not get personal root while disabled",
                    charlieEnsOff.isNull("tag_id"));

            // Alice's existing personal root & subtags remain visible
            JsonArray aliceTagsWhenOff = target().path("/tag/list").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .get(JsonObject.class).getJsonArray("tags");
            boolean aliceStillSeesRoot = false;
            for (int i = 0; i < aliceTagsWhenOff.size(); i++) {
                if (aliceRootId.equals(aliceTagsWhenOff.getJsonObject(i).getString("id"))) {
                    aliceStillSeesRoot = true;
                }
            }
            Assert.assertTrue("Existing personal space must stay visible when toggle disabled", aliceStillSeesRoot);

            // Creating a new personal subtag is blocked while disabled
            Response blockedSubOff = target().path("/tag").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .put(Entity.form(new Form().param("name", "BlockedSub").param("color", "#0f766e").param("parent", aliceRootId)));
            Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(blockedSubOff.getStatus()));
            Assert.assertEquals("PersonalTagSpaceDisabled", blockedSubOff.readEntity(JsonObject.class).getString("type"));

            // Re-enable toggle for offboarding transfer check
            target().path("/app/personal_tag_space").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form().param("enabled", "true")));

            // 10. Offboarding transfer: Alice's personal root loses personal_root flag & renames to ps_alice_personal
            String bobPersonalRootId = target().path("/tag/personal/ensure").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                    .post(Entity.form(new Form()), JsonObject.class)
                    .getString("tag_id");

            Response transferResp = target().path("/user/ps_alice/transfer").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form().param("target_username", "ps_bob")));
            Assert.assertEquals(Status.OK, Status.fromStatusCode(transferResp.getStatus()));

            JsonObject transferredTag = target().path("/tag/" + aliceRootId).request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                    .get(JsonObject.class);
            Assert.assertFalse("Transferred personal root must no longer be personal_root",
                    transferredTag.getBoolean("personal_root"));
            Assert.assertFalse("Transferred personal root must become normal manageable tag",
                    transferredTag.getBoolean("is_personal"));
            Assert.assertEquals("ps_alice_personal", transferredTag.getString("name"));

            // Bob still has ONLY his own single personal_root tag
            JsonArray bobTagsAfter = target().path("/tag/list").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                    .get(JsonObject.class).getJsonArray("tags");
            int bobPersonalRoots = 0;
            for (int i = 0; i < bobTagsAfter.size(); i++) {
                JsonObject tObj = bobTagsAfter.getJsonObject(i);
                if (tObj.getBoolean("personal_root", false)) {
                    bobPersonalRoots++;
                    Assert.assertEquals(bobPersonalRootId, tObj.getString("id"));
                }
            }
            Assert.assertEquals(1, bobPersonalRoots);
        } finally {
            target().path("/app/personal_tag_space").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form().param("enabled", "true")));
        }
    }

    /**
     * Verifies viewer-relative "Untagged documents" visibility when shared documents (common group
     * or non-common department group) are filed into one user's Personal Space, while keeping
     * purely private personal documents (even with external share links) airtight against ADMIN.
     */
    @Test
    public void testUntaggedSharedDocumentWithPersonalSpace() throws Exception {
        String adminToken = clientUtil.login("admin", "superSecure", false);

        // Create department group ut_sales (admin is NOT a member)
        target().path("/group").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "ut_sales")), JsonObject.class);

        clientUtil.createUser("ut_alice", "ut_sales");
        clientUtil.createUser("ut_bob", "ut_sales");
        clientUtil.createUser("ut_charlie");
        String aliceToken = clientUtil.login("ut_alice");
        String bobToken = clientUtil.login("ut_bob");
        String charlieToken = clientUtil.login("ut_charlie");

        // Provision personal spaces for Alice and Bob
        String aliceRootId = target().path("/tag/personal/ensure").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .post(Entity.form(new Form()), JsonObject.class)
                .getString("tag_id");
        String bobRootId = target().path("/tag/personal/ensure").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                .post(Entity.form(new Form()), JsonObject.class)
                .getString("tag_id");

        // 1. Untagged doc shared with common group (READ + WRITE)
        String commonDocId = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("title", "CommonSharedUntagged").param("language", "eng")), JsonObject.class)
                .getString("id");
        target().path("/acl").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("source", commonDocId).param("perm", "READ").param("target", "common").param("type", "GROUP")));
        target().path("/acl").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("source", commonDocId).param("perm", "WRITE").param("target", "common").param("type", "GROUP")));

        // 2. Untagged doc created by Alice and shared ONLY with ut_sales (not common, not admin)
        String salesDocId = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .put(Entity.form(new Form().param("title", "SalesDeptSharedUntagged").param("language", "eng")), JsonObject.class)
                .getString("id");
        target().path("/acl").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .put(Entity.form(new Form().param("source", salesDocId).param("perm", "READ").param("target", "ut_sales").param("type", "GROUP")));
        target().path("/acl").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .put(Entity.form(new Form().param("source", salesDocId).param("perm", "WRITE").param("target", "ut_sales").param("type", "GROUP")));

        // 3. Purely private personal doc created by Alice (even with an external anonymous T_SHARE link!)
        String purePrivateDocId = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .put(Entity.form(new Form()
                        .param("title", "AlicePurePrivateWithShare")
                        .param("language", "eng")
                        .param("tags", aliceRootId)), JsonObject.class)
                .getString("id");
        target().path("/share").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .put(Entity.form(new Form().param("id", purePrivateDocId).param("name", "ExternalShare")), JsonObject.class);

        // Alice files both CommonSharedUntagged and SalesDeptSharedUntagged into Alice's personal space
        target().path("/document/" + commonDocId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .post(Entity.form(new Form().param("title", "CommonSharedUntagged").param("language", "eng").param("tags", aliceRootId)));
        target().path("/document/" + salesDocId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .post(Entity.form(new Form().param("title", "SalesDeptSharedUntagged").param("language", "eng").param("tags", aliceRootId)));

        // Alice no longer sees them in Alice's untagged folder (they are in Alice's personal space)
        java.util.Set<String> aliceUntagged = getUntaggedDocIds(aliceToken);
        Assert.assertFalse(aliceUntagged.contains(commonDocId));
        Assert.assertFalse(aliceUntagged.contains(salesDocId));

        // Bob MUST still see BOTH shared docs in Bob's untagged folder (not vanished!)
        java.util.Set<String> bobUntagged = getUntaggedDocIds(bobToken);
        Assert.assertTrue("Bob must still see common shared doc in untagged", bobUntagged.contains(commonDocId));
        Assert.assertTrue("Bob must still see ut_sales shared doc in untagged", bobUntagged.contains(salesDocId));
        Assert.assertFalse(bobUntagged.contains(purePrivateDocId));

        // Charlie (in common, not ut_sales) still sees CommonSharedUntagged in untagged
        java.util.Set<String> charlieUntagged = getUntaggedDocIds(charlieToken);
        Assert.assertTrue("Charlie must still see common shared doc in untagged", charlieUntagged.contains(commonDocId));
        Assert.assertFalse(charlieUntagged.contains(salesDocId));

        // ADMIN sees BOTH shared docs in untagged & direct GET (even non-common ut_sales!),
        // WITHOUT leaking Alice's personal tag, while AlicePurePrivateWithShare stays 100% invisible!
        java.util.Set<String> adminUntagged = getUntaggedDocIds(adminToken);
        Assert.assertTrue("ADMIN must see common shared doc in untagged", adminUntagged.contains(commonDocId));
        Assert.assertTrue("ADMIN must see ut_sales shared doc in untagged", adminUntagged.contains(salesDocId));
        Assert.assertFalse("ADMIN untagged must NEVER leak Alice's purely private personal doc",
                adminUntagged.contains(purePrivateDocId));

        JsonObject adminSalesDoc = target().path("/document/" + salesDocId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals(0, adminSalesDoc.getJsonArray("tags").size());

        Response adminPrivateGet = target().path("/document/" + purePrivateDocId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get();
        Assert.assertEquals("ADMIN must get 404 on Alice's purely private personal doc even with T_SHARE",
                Status.NOT_FOUND, Status.fromStatusCode(adminPrivateGet.getStatus()));
        JsonArray adminPrivateSearch = target().path("/document/list")
                .queryParam("search", "AlicePurePrivateWithShare")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class).getJsonArray("documents");
        Assert.assertEquals(0, adminPrivateSearch.size());

        // Bob also files CommonSharedUntagged into Bob's personal space -> Alice's personal tag MUST be preserved!
        target().path("/document/" + commonDocId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                .post(Entity.form(new Form().param("title", "CommonSharedUntagged").param("language", "eng").param("tags", bobRootId)));
        Assert.assertFalse(getUntaggedDocIds(bobToken).contains(commonDocId));
        Assert.assertTrue("Charlie still sees CommonSharedUntagged in untagged", getUntaggedDocIds(charlieToken).contains(commonDocId));
        Assert.assertTrue("ADMIN still sees CommonSharedUntagged in untagged", getUntaggedDocIds(adminToken).contains(commonDocId));
        JsonArray aliceCommonTags = target().path("/document/" + commonDocId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .get(JsonObject.class).getJsonArray("tags");
        Assert.assertEquals(1, aliceCommonTags.size());
        Assert.assertEquals(aliceRootId, aliceCommonTags.getJsonObject(0).getString("id"));

        // Admin attaches a public tag CorpArchive (common READ) -> disappears from Charlie & ADMIN untagged,
        // while preserving both Alice's and Bob's personal tags!
        String corpTagId = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("name", "CorpArchive").param("color", "#2563eb")), JsonObject.class)
                .getString("id");
        target().path("/acl").request().cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .put(Entity.form(new Form().param("source", corpTagId).param("perm", "READ").param("target", "common").param("type", "GROUP")));
        target().path("/document/" + commonDocId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("title", "CommonSharedUntagged").param("language", "eng").param("tags", corpTagId)));

        Assert.assertFalse(getUntaggedDocIds(charlieToken).contains(commonDocId));
        Assert.assertFalse(getUntaggedDocIds(adminToken).contains(commonDocId));
        JsonArray aliceAfterPublic = target().path("/document/" + commonDocId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .get(JsonObject.class).getJsonArray("tags");
        Assert.assertEquals("Alice should see both her personal tag and CorpArchive", 2, aliceAfterPublic.size());

        // Clean up common-shared doc and public tag so sibling tests sharing the test DB remain isolated
        target().path("/document/" + commonDocId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete();
        target().path("/tag/" + corpTagId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete();
    }

    private java.util.Set<String> getUntaggedDocIds(String token) {
        JsonArray docs = target().path("/tag/untagged/documents")
                .queryParam("limit", 100)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .get(JsonObject.class).getJsonArray("documents");
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (int i = 0; i < docs.size(); i++) {
            ids.add(docs.getJsonObject(i).getString("id"));
        }
        return ids;
    }
}

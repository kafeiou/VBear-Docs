package com.sismics.docs.rest;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Date;
import java.util.zip.ZipInputStream;

import org.glassfish.jersey.media.multipart.FormDataMultiPart;
import org.glassfish.jersey.media.multipart.MultiPartFeature;
import org.glassfish.jersey.media.multipart.file.StreamDataBodyPart;
import org.junit.Assert;
import org.junit.Test;

import com.google.common.io.ByteStreams;
import com.google.common.io.Resources;
import com.sismics.docs.core.util.DirectoryUtil;
import com.sismics.util.filter.TokenBasedSecurityFilter;
import com.sismics.util.mime.MimeType;
import com.sismics.util.mime.MimeTypeUtil;

import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Form;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

/**
 * Exhaustive test of the file resource.
 * 
 * @author bgamard
 */
public class TestFileResource extends BaseJerseyTest {
    /**
     * Test the file resource.
     * 
     * @throws Exception e
     */
    @Test
    public void testFileResource() throws Exception {
        // Login file_resources
        clientUtil.createUser("file_resources");
        String file1Token = clientUtil.login("file_resources");
        
        // Create a document
        String document1Id = clientUtil.createDocument(file1Token);
        
        // Add a file
        String file1Id = clientUtil.addFileToDocument(FILE_PIA_00452_JPG, file1Token, document1Id);
        
        // Add a file
        String file2Id = clientUtil.addFileToDocument(FILE_PIA_00452_JPG, file1Token, document1Id);
        
        // Get the file data
        Response response = target().path("/file/" + file1Id + "/data").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, file1Token)
                .get();
        InputStream is = (InputStream) response.getEntity();
        byte[] fileBytes = ByteStreams.toByteArray(is);
        Assert.assertTrue(fileBytes.length > 0);
        
        // Get the thumbnail data
        response = target().path("/file/" + file1Id + "/data")
                .queryParam("size", "thumb")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, file1Token)
                .get();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(response.getStatus()));
        is = (InputStream) response.getEntity();
        fileBytes = ByteStreams.toByteArray(is);
        Assert.assertTrue(fileBytes.length > 0);
        
        // Get the content data
        response = target().path("/file/" + file1Id + "/data")
                .queryParam("size", "content")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, file1Token)
                .get();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(response.getStatus()));

        // Get the web data
        response = target().path("/file/" + file1Id + "/data")
                .queryParam("size", "web")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, file1Token)
                .get();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(response.getStatus()));
        is = (InputStream) response.getEntity();
        fileBytes = ByteStreams.toByteArray(is);
        Assert.assertTrue(fileBytes.length > 0);
        
        // Check that the files are not readable directly from FS
        Path storedFile = DirectoryUtil.getStorageDirectory(null).resolve(file1Id);
        Assert.assertEquals(MimeType.DEFAULT, MimeTypeUtil.guessMimeType(storedFile, null));

        // Get all files from a document
        JsonObject json = target().path("/file/list")
                .queryParam("id", document1Id)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, file1Token)
                .get(JsonObject.class);
        JsonArray files = json.getJsonArray("files");
        Assert.assertEquals(2, files.size());
        Assert.assertEquals(file1Id, files.getJsonObject(0).getString("id"));
        Assert.assertEquals("PIA00452.jpg", files.getJsonObject(0).getString("name"));
        Assert.assertEquals("image/jpeg", files.getJsonObject(0).getString("mimetype"));
        Assert.assertEquals(0, files.getJsonObject(0).getInt("version"));
        Assert.assertEquals(FILE_PIA_00452_JPG_SIZE, files.getJsonObject(0).getJsonNumber("size").longValue());
        Assert.assertEquals(file2Id, files.getJsonObject(1).getString("id"));
        Assert.assertEquals("PIA00452.jpg", files.getJsonObject(1).getString("name"));
        Assert.assertEquals(0, files.getJsonObject(1).getInt("version"));

        // Rename a file
        target().path("file/" + file1Id)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, file1Token)
                .post(Entity.form(new Form()
                        .param("name", "Pale Blue Dot")), JsonObject.class);

        // Get all files from a document
        json = target().path("/file/list")
                .queryParam("id", document1Id)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, file1Token)
                .get(JsonObject.class);
        files = json.getJsonArray("files");
        Assert.assertEquals(2, files.size());
        Assert.assertEquals(file1Id, files.getJsonObject(0).getString("id"));
        Assert.assertEquals("Pale Blue Dot", files.getJsonObject(0).getString("name"));

        // Reorder files
        target().path("/file/reorder").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, file1Token)
                .post(Entity.form(new Form()
                        .param("id", document1Id)
                        .param("order", file2Id)
                        .param("order", file1Id)), JsonObject.class);

        // Get all files from a document
        json = target().path("/file/list")
                .queryParam("id", document1Id)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, file1Token)
                .get(JsonObject.class);
        files = json.getJsonArray("files");
        Assert.assertEquals(2, files.size());
        Assert.assertEquals(file2Id, files.getJsonObject(0).getString("id"));
        Assert.assertEquals(file1Id, files.getJsonObject(1).getString("id"));
        
        // Get a ZIP from all files
        response = target().path("/file/zip")
                .queryParam("id", document1Id)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, file1Token)
                .get();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(response.getStatus()));

        // Deletes a file
        json = target().path("/file/" + file1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, file1Token)
                .delete(JsonObject.class);
        Assert.assertEquals("ok", json.getString("status"));
        
        // Get the file data (not found)
        response = target().path("/file/" + file1Id + "/data").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, file1Token)
                .get();
        Assert.assertEquals(Status.NOT_FOUND, Status.fromStatusCode(response.getStatus()));
        
        // Check that files are deleted from FS
        storedFile = DirectoryUtil.getStorageDirectory(null).resolve(file1Id);
        Path webFile = DirectoryUtil.getStorageDirectory(null).resolve(file1Id + "_web");
        Path thumbnailFile = DirectoryUtil.getStorageDirectory(null).resolve(file1Id + "_thumb");
        Assert.assertFalse(Files.exists(storedFile));
        Assert.assertFalse(Files.exists(webFile));
        Assert.assertFalse(Files.exists(thumbnailFile));
        
        // Get all files from a document
        json = target().path("/file/list")
                .queryParam("id", document1Id)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, file1Token)
                .get(JsonObject.class);
        files = json.getJsonArray("files");
        Assert.assertEquals(1, files.size());

        // Process a file
        target().path("/file/" + file2Id + "/process").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, file1Token)
                .post(Entity.form(new Form()), JsonObject.class);

        // Get all versions from a file
        json = target().path("/file/" + file2Id + "/versions")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, file1Token)
                .get(JsonObject.class);
        files = json.getJsonArray("files");
        Assert.assertEquals(1, files.size());
        JsonObject file = files.getJsonObject(0);
        Assert.assertEquals(file2Id, file.getString("id"));
        Assert.assertEquals("PIA00452.jpg", file.getString("name"));
        Assert.assertEquals("image/jpeg", file.getString("mimetype"));
        Assert.assertEquals(0, file.getInt("version"));
        Assert.assertTrue("Default version_label on newly uploaded file must be null", file.isNull("version_label"));

        // Manually set custom version label on file2Id
        target().path("/file/" + file2Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, file1Token)
                .post(Entity.form(new Form()
                        .param("name", "PIA00452.jpg")
                        .param("version_label", "1.0")), JsonObject.class);

        // Add a new version to a file
        String file3Id;
        try (InputStream is0 = Resources.getResource("file/document.txt").openStream()) {
            StreamDataBodyPart streamDataBodyPart = new StreamDataBodyPart("file", is0, "document.txt");
            try (FormDataMultiPart multiPart = new FormDataMultiPart()) {
                json = target()
                        .register(MultiPartFeature.class)
                        .path("/file").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, file1Token)
                        .put(Entity.entity(
                                multiPart
                                        .field("id", document1Id)
                                        .field("previousFileId", file2Id)
                                        .bodyPart(streamDataBodyPart),
                                MediaType.MULTIPART_FORM_DATA_TYPE), JsonObject.class);
                file3Id = json.getString("id");
                Assert.assertNotNull(file2Id);
            }
        }

        // Get all versions from a file
        json = target().path("/file/" + file2Id + "/versions")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, file1Token)
                .get(JsonObject.class);
        files = json.getJsonArray("files");
        Assert.assertEquals(2, files.size());
        Assert.assertEquals("1.0", files.getJsonObject(0).getString("version_label"));
        Assert.assertFalse(files.getJsonObject(0).getBoolean("latest_version"));
        file = files.getJsonObject(1);
        Assert.assertEquals(file3Id, file.getString("id"));
        Assert.assertEquals("document.txt", file.getString("name"));
        Assert.assertEquals("text/plain", file.getString("mimetype"));
        Assert.assertEquals(1, file.getInt("version"));
        Assert.assertTrue("New uploaded version must also have null version_label by default", file.isNull("version_label"));
        Assert.assertTrue(file.getBoolean("latest_version"));

        // Delete the previous version
        json = target().path("/file/" + file2Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, file1Token)
                .delete(JsonObject.class);
        Assert.assertEquals("ok", json.getString("status"));

        // Check the newly created version
        json = target().path("/file/list")
                .queryParam("id", document1Id)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, file1Token)
                .get(JsonObject.class);
        files = json.getJsonArray("files");
        Assert.assertEquals(1, files.size());
        Assert.assertEquals(file3Id, files.getJsonObject(0).getString("id"));
        Assert.assertEquals("document.txt", files.getJsonObject(0).getString("name"));
        Assert.assertEquals(1, files.getJsonObject(0).getInt("version"));
    }
    
    @Test
    public void testFileResourceZip() throws Exception {
        // Login file_resources
        clientUtil.createUser("file_resources_zip");
        String file1Token = clientUtil.login("file_resources_zip");

        // Create a document
        String document1Id = clientUtil.createDocument(file1Token);

        // Add a file
        String file1Id = clientUtil.addFileToDocument(FILE_PIA_00452_JPG, file1Token, document1Id);

        // Get a ZIP from all files of the document
        Response response = target().path("/file/zip")
                .queryParam("id", document1Id)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, file1Token)
                .get();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(response.getStatus()));
        InputStream is = (InputStream) response.getEntity();
        ZipInputStream zipInputStream = new ZipInputStream(is);
        Assert.assertEquals(zipInputStream.getNextEntry().getName(), "0-PIA00452.jpg");
        Assert.assertNull(zipInputStream.getNextEntry());

        // Fail if we don't have access to the document
        response = target().path("/file/zip")
                .queryParam("id", document1Id)
                .request()
                .get();
        Assert.assertEquals(Status.NOT_FOUND, Status.fromStatusCode(response.getStatus()));

        // Create a document
        String document2Id = clientUtil.createDocument(file1Token);

        // Add a file
        String file2Id = clientUtil.addFileToDocument(FILE_EINSTEIN_ROOSEVELT_LETTER_PNG, file1Token, document2Id);

        // Get a ZIP from both files
        response = target().path("/file/zip")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, file1Token)
                .post(Entity.form(new Form()
                        .param("files", file1Id)
                        .param("files", file2Id)));
        Assert.assertEquals(Status.OK, Status.fromStatusCode(response.getStatus()));
        is = (InputStream) response.getEntity();
        zipInputStream = new ZipInputStream(is);
        Assert.assertNotNull(zipInputStream.getNextEntry().getName());
        Assert.assertNotNull(zipInputStream.getNextEntry().getName());
        Assert.assertNull(zipInputStream.getNextEntry());
        
        // Fail if we don't have access to the files
        response = target().path("/file/zip")
                .request()
                .post(Entity.form(new Form()
                        .param("files", file1Id)
                        .param("files", file2Id)));
        Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(response.getStatus()));
    }

    /**
     * Test using a ZIP file.
     *
     * @throws Exception e
     */
    @Test
    public void testZipFileUpload() throws Exception {
        // Login file_zip
        clientUtil.createUser("file_zip");
        String fileZipToken = clientUtil.login("file_zip");

        // Create a document
        String document1Id = clientUtil.createDocument(fileZipToken);

        // Add a file
        clientUtil.addFileToDocument(FILE_WIKIPEDIA_ZIP, fileZipToken, document1Id);
    }

    /**
     * Test orphan files (without linked document).
     * 
     * @throws Exception e
     */
    @Test
    public void testOrphanFile() throws Exception {
        // Login file_orphan
        clientUtil.createUser("file_orphan");
        String fileOrphanToken = clientUtil.login("file_orphan");
        
        // Add a file
        String file1Id = clientUtil.addFileToDocument(FILE_PIA_00452_JPG, fileOrphanToken, null);

        // Get all orphan files
        JsonObject json = target().path("/file/list").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, fileOrphanToken)
                .get(JsonObject.class);
        JsonArray files = json.getJsonArray("files");
        Assert.assertEquals(1, files.size());

        // Get the thumbnail data
        Response response = target().path("/file/" + file1Id + "/data")
                .queryParam("size", "thumb")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, fileOrphanToken)
                .get();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(response.getStatus()));
        InputStream is = (InputStream) response.getEntity();
        byte[] fileBytes = ByteStreams.toByteArray(is);
        Assert.assertTrue(fileBytes.length > 0);

        // Get the file data
        response = target().path("/file/" + file1Id + "/data").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, fileOrphanToken)
                .get();
        is = (InputStream) response.getEntity();
        fileBytes = ByteStreams.toByteArray(is);
        Assert.assertEquals(FILE_PIA_00452_JPG_SIZE, fileBytes.length);
        
        // Create another document
        String document2Id = clientUtil.createDocument(fileOrphanToken);
        
        // Attach a file to a document
        target().path("/file/" + file1Id + "/attach").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, fileOrphanToken)
                .post(Entity.form(new Form()
                        .param("id", document2Id)), JsonObject.class);
        
        // Get all files from a document
        json = target().path("/file/list")
                .queryParam("id", document2Id)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, fileOrphanToken)
                .get(JsonObject.class);
        files = json.getJsonArray("files");
        Assert.assertEquals(1, files.size());
        
        // Add a file
        String file2Id = clientUtil.addFileToDocument(FILE_PIA_00452_JPG, fileOrphanToken, null);
        
        // Deletes a file
        json = target().path("/file/" + file2Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, fileOrphanToken)
                .delete(JsonObject.class);
        Assert.assertEquals("ok", json.getString("status"));
    }
    
    /**
     * Test user quota.
     * 
     * @throws Exception e
     */
    @Test
    public void testQuota() throws Exception {
        // Login file_quota
        clientUtil.createUser("file_quota");
        String fileQuotaToken = clientUtil.login("file_quota");
        
        // Add a file (292641 bytes large)
        String file1Id = clientUtil.addFileToDocument(FILE_EINSTEIN_ROOSEVELT_LETTER_PNG, fileQuotaToken, null);

        // Check current quota
        Assert.assertEquals(FILE_EINSTEIN_ROOSEVELT_LETTER_PNG_SIZE, getUserQuota(fileQuotaToken));
        
        // Add a file (292641 bytes large)
        clientUtil.addFileToDocument(FILE_EINSTEIN_ROOSEVELT_LETTER_PNG, fileQuotaToken, null);
        
        // Check current quota
        Assert.assertEquals(FILE_EINSTEIN_ROOSEVELT_LETTER_PNG_SIZE * 2, getUserQuota(fileQuotaToken));
        
        // Add a file (292641 bytes large)
        clientUtil.addFileToDocument(FILE_EINSTEIN_ROOSEVELT_LETTER_PNG, fileQuotaToken, null);
        
        // Check current quota
        Assert.assertEquals(FILE_EINSTEIN_ROOSEVELT_LETTER_PNG_SIZE * 3, getUserQuota(fileQuotaToken));
        
        // Add a file (292641 bytes large)
        try {
            clientUtil.addFileToDocument(FILE_EINSTEIN_ROOSEVELT_LETTER_PNG, fileQuotaToken, null);
            Assert.fail();
        } catch (jakarta.ws.rs.BadRequestException ignored) {
        }
        
        // Deletes a file
        JsonObject json = target().path("/file/" + file1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, fileQuotaToken)
                .delete(JsonObject.class);
        Assert.assertEquals("ok", json.getString("status"));
        
        // Check current quota
        Assert.assertEquals(FILE_EINSTEIN_ROOSEVELT_LETTER_PNG_SIZE * 2, getUserQuota(fileQuotaToken));

        // Create a document
        long create1Date = new Date().getTime();
        json = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, fileQuotaToken)
                .put(Entity.form(new Form()
                        .param("title", "File test document 1")
                        .param("language", "eng")
                        .param("create_date", Long.toString(create1Date))), JsonObject.class);
        String document1Id = json.getString("id");
        Assert.assertNotNull(document1Id);

        // Add a file to this document (163510 bytes large)
        clientUtil.addFileToDocument(FILE_PIA_00452_JPG, fileQuotaToken, document1Id);

        // Check current quota
        Assert.assertEquals(FILE_EINSTEIN_ROOSEVELT_LETTER_PNG_SIZE * 2 + FILE_PIA_00452_JPG_SIZE, getUserQuota(fileQuotaToken));

        // Deletes the document
        json = target().path("/document/" + document1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, fileQuotaToken)
                .delete(JsonObject.class);
        Assert.assertEquals("ok", json.getString("status"));

        // Check current quota
        Assert.assertEquals(FILE_EINSTEIN_ROOSEVELT_LETTER_PNG_SIZE * 2, getUserQuota(fileQuotaToken));
    }

    private long getUserQuota(String userToken) {
        return target().path("/user").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                .get(JsonObject.class).getJsonNumber("storage_current").longValue();
    }

    /**
     * Test custom file version label (version_label defaults to null on upload and new version, editable via POST /file/{id}).
     *
     * @throws Exception e
     */
    @Test
    public void testFileVersionLabel() throws Exception {
        clientUtil.createUser("file_version_user");
        String token = clientUtil.login("file_version_user");
        String documentId = clientUtil.createDocument(token);

        // 1. Upload initial file -> version_label must default to null
        String file1Id;
        try (InputStream is0 = Resources.getResource("file/document.txt").openStream()) {
            StreamDataBodyPart streamDataBodyPart = new StreamDataBodyPart("file", is0, "spec-doc.txt");
            try (FormDataMultiPart multiPart = new FormDataMultiPart()) {
                JsonObject json = target()
                        .register(MultiPartFeature.class)
                        .path("/file").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                        .put(Entity.entity(
                                multiPart
                                        .field("id", documentId)
                                        .bodyPart(streamDataBodyPart),
                                MediaType.MULTIPART_FORM_DATA_TYPE), JsonObject.class);
                file1Id = json.getString("id");
                Assert.assertNotNull(file1Id);
            }
        }

        JsonObject listJson = target().path("/file/list")
                .queryParam("id", documentId)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .get(JsonObject.class);
        JsonArray files = listJson.getJsonArray("files");
        Assert.assertEquals(1, files.size());
        Assert.assertEquals(0, files.getJsonObject(0).getInt("version"));
        Assert.assertTrue("Default version_label on newly uploaded file must be null",
                files.getJsonObject(0).isNull("version_label"));

        // 2. Manually set version_label on file1Id
        target().path("/file/" + file1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .post(Entity.form(new Form()
                        .param("name", "spec-doc.txt")
                        .param("version_label", "1.0")), JsonObject.class);

        listJson = target().path("/file/list")
                .queryParam("id", documentId)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .get(JsonObject.class);
        Assert.assertEquals("1.0", listJson.getJsonArray("files").getJsonObject(0).getString("version_label"));

        // 3. Upload a new version with a different base name -> version_label defaults to null and base name inherits from previous version
        String file2Id;
        try (InputStream is0 = Resources.getResource("file/document.txt").openStream()) {
            StreamDataBodyPart streamDataBodyPart = new StreamDataBodyPart("file", is0, "different-upload-name.txt");
            try (FormDataMultiPart multiPart = new FormDataMultiPart()) {
                JsonObject json = target()
                        .register(MultiPartFeature.class)
                        .path("/file").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                        .put(Entity.entity(
                                multiPart
                                        .field("id", documentId)
                                        .field("previousFileId", file1Id)
                                        .bodyPart(streamDataBodyPart),
                                MediaType.MULTIPART_FORM_DATA_TYPE), JsonObject.class);
                file2Id = json.getString("id");
                Assert.assertNotNull(file2Id);
            }
        }

        // 4. Verify version history endpoint (/file/{id}/versions)
        JsonObject versionsJson = target().path("/file/" + file2Id + "/versions")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .get(JsonObject.class);
        JsonArray versionFiles = versionsJson.getJsonArray("files");
        Assert.assertEquals(2, versionFiles.size());
        Assert.assertEquals(file1Id, versionFiles.getJsonObject(0).getString("id"));
        Assert.assertEquals("1.0", versionFiles.getJsonObject(0).getString("version_label"));
        Assert.assertFalse(versionFiles.getJsonObject(0).getBoolean("latest_version"));

        Assert.assertEquals(file2Id, versionFiles.getJsonObject(1).getString("id"));
        Assert.assertEquals("spec-doc.txt", versionFiles.getJsonObject(1).getString("name"));
        Assert.assertEquals(1, versionFiles.getJsonObject(1).getInt("version"));
        Assert.assertTrue("New uploaded version must also have null version_label by default",
                versionFiles.getJsonObject(1).isNull("version_label"));
        Assert.assertTrue(versionFiles.getJsonObject(1).getBoolean("latest_version"));

        // 5. Update historical version label from version history modal (sending only version_label without name)
        target().path("/file/" + file2Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .post(Entity.form(new Form()
                        .param("version_label", "2.0-final")), JsonObject.class);

        versionsJson = target().path("/file/" + file2Id + "/versions")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .get(JsonObject.class);
        Assert.assertEquals("2.0-final", versionsJson.getJsonArray("files").getJsonObject(1).getString("version_label"));

        // 6. Clear version_label back to null
        target().path("/file/" + file2Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .post(Entity.form(new Form()
                        .param("version_label", "")), JsonObject.class);

        versionsJson = target().path("/file/" + file2Id + "/versions")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .get(JsonObject.class);
        Assert.assertTrue(versionsJson.getJsonArray("files").getJsonObject(1).isNull("version_label"));
        Assert.assertFalse(versionsJson.getBoolean("privileged"));

        // 7. Non-privileged user cannot swap a file version (403 Forbidden)
        try (InputStream is = Resources.getResource(FILE_PIA_00452_JPG).openStream()) {
            StreamDataBodyPart streamDataBodyPart = new StreamDataBodyPart("file", is, "PIA00452.jpg");
            try (FormDataMultiPart multiPart = new FormDataMultiPart()) {
                Response forbiddenResp = target()
                        .register(MultiPartFeature.class)
                        .path("/file/" + file1Id + "/swap")
                        .request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                        .post(Entity.entity(multiPart.bodyPart(streamDataBodyPart), MediaType.MULTIPART_FORM_DATA_TYPE));
                Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), forbiddenResp.getStatus());
            }
        }

        // 8. Admin / tag_editor user sees storage_path and can silently swap historical version #1 without audit log
        String adminToken = clientUtil.login("admin", "superSecure", false);
        // Grant READ on document to admin so admin can view versions
        target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .put(Entity.form(new Form()
                        .param("source", documentId)
                        .param("perm", "READ")
                        .param("target", "admin")
                        .param("type", "USER")), JsonObject.class);

        JsonObject logsBefore = target().path("/auditlog")
                .queryParam("document", documentId)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .get(JsonObject.class);
        int logCountBefore = logsBefore.getJsonArray("logs").size();

        JsonObject adminVersionsJson = target().path("/file/" + file2Id + "/versions")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertTrue(adminVersionsJson.getBoolean("privileged"));
        Assert.assertFalse("File swap must be disabled by default", adminVersionsJson.getBoolean("swap_enabled"));
        Assert.assertTrue(adminVersionsJson.getJsonArray("files").getJsonObject(0).getString("storage_path").contains("spec-doc.txt"));

        // Swap & version rename are rejected while the admin setting is disabled (default)
        try (InputStream is = Resources.getResource(FILE_PIA_00452_JPG).openStream()) {
            StreamDataBodyPart streamDataBodyPart = new StreamDataBodyPart("file", is, "PIA00452.jpg");
            try (FormDataMultiPart multiPart = new FormDataMultiPart()) {
                Response disabledResp = target()
                        .register(MultiPartFeature.class)
                        .path("/file/" + file1Id + "/swap")
                        .request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                        .post(Entity.entity(multiPart.bodyPart(streamDataBodyPart), MediaType.MULTIPART_FORM_DATA_TYPE));
                Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), disabledResp.getStatus());
            }
        }
        Response disabledRenameResp = target().path("/file/" + file1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("name", "renamed-v1.txt")
                        .param("from_versions", "true")));
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), disabledRenameResp.getStatus());

        // Deleting a historical version while maintenance mode is disabled must fail with 403
        Response disabledDeleteVerResp = target().path("/file/" + file1Id + "/version").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete();
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), disabledDeleteVerResp.getStatus());

        // Enable server.properties maintenance.mode=true
        java.nio.file.Path srvProps = com.sismics.docs.core.util.ConfigUtil.getServerPropertiesPath();
        java.nio.file.Files.writeString(srvProps, "maintenance.mode=true\n", java.nio.charset.StandardCharsets.UTF_8);
        com.sismics.docs.core.util.ConfigUtil.resetCache();
        adminVersionsJson = target().path("/file/" + file2Id + "/versions")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertTrue(adminVersionsJson.getBoolean("swap_enabled"));
        Assert.assertTrue(adminVersionsJson.containsKey("file_delete"));

        // Non-privileged user cannot delete a historical version (403 Forbidden)
        Response unprivDeleteVerResp = target().path("/file/" + file1Id + "/version").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .delete();
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), unprivDeleteVerResp.getStatus());

        // Even privileged user CANNOT delete the current/latest version (400 Bad Request)
        Response deleteLatestVerResp = target().path("/file/" + file2Id + "/version").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete();
        Assert.assertEquals(Status.BAD_REQUEST.getStatusCode(), deleteLatestVerResp.getStatus());

        // Rename historical version #1 (file1Id) in version history
        JsonObject renameResp = target().path("/file/" + file1Id).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()
                        .param("name", "renamed-v1.txt")
                        .param("version_label", "1.0")
                        .param("from_versions", "true")), JsonObject.class);
        Assert.assertEquals("ok", renameResp.getString("status"));
        Assert.assertEquals("renamed-v1.txt", renameResp.getString("name"));
        Assert.assertTrue(renameResp.getString("storage_path").contains("renamed-v1.txt"));

        // Swap historical version #1 (file1Id) from TXT to JPG (arbitrary format swap)
        try (InputStream is = Resources.getResource(FILE_PIA_00452_JPG).openStream()) {
            StreamDataBodyPart streamDataBodyPart = new StreamDataBodyPart("file", is, "swapped-v1.jpg");
            try (FormDataMultiPart multiPart = new FormDataMultiPart()) {
                JsonObject swapResp = target()
                        .register(MultiPartFeature.class)
                        .path("/file/" + file1Id + "/swap")
                        .request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                        .post(Entity.entity(multiPart.bodyPart(streamDataBodyPart), MediaType.MULTIPART_FORM_DATA_TYPE), JsonObject.class);
                Assert.assertEquals("ok", swapResp.getString("status"));
                Assert.assertEquals("swapped-v1.jpg", swapResp.getString("name"));
                Assert.assertEquals("image/jpeg", swapResp.getString("mimetype"));
            }
        }

        // Verify version #1 metadata updated and NO new audit log was created
        adminVersionsJson = target().path("/file/" + file2Id + "/versions")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        JsonObject v1After = adminVersionsJson.getJsonArray("files").getJsonObject(0);
        Assert.assertEquals(file1Id, v1After.getString("id"));
        Assert.assertEquals("swapped-v1.jpg", v1After.getString("name"));
        Assert.assertEquals("image/jpeg", v1After.getString("mimetype"));
        Assert.assertTrue(v1After.getString("storage_path").contains("swapped-v1.jpg"));

        JsonObject logsAfter = target().path("/auditlog")
                .queryParam("document", documentId)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .get(JsonObject.class);
        Assert.assertEquals("Swapping a file version must not generate any audit log entry",
                logCountBefore, logsAfter.getJsonArray("logs").size());

        // Delete historical version #1 (file1Id) via privileged user
        JsonObject deleteVerJson = target().path("/file/" + file1Id + "/version").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .delete(JsonObject.class);
        Assert.assertEquals("ok", deleteVerJson.getString("status"));

        // Verify version #1 is removed from version history while current version (file2Id) is re-indexed to version 0 (#1)
        adminVersionsJson = target().path("/file/" + file2Id + "/versions")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, adminVersionsJson.getJsonArray("files").size());
        Assert.assertEquals(file2Id, adminVersionsJson.getJsonArray("files").getJsonObject(0).getString("id"));
        Assert.assertEquals(0, adminVersionsJson.getJsonArray("files").getJsonObject(0).getInt("version"));
        Assert.assertTrue(adminVersionsJson.getJsonArray("files").getJsonObject(0).getBoolean("latest_version"));

        // Verify deleting a historical version also did not generate any audit log entry
        logsAfter = target().path("/auditlog")
                .queryParam("document", documentId)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .get(JsonObject.class);
        Assert.assertEquals("Deleting a historical file version must not generate any audit log entry",
                logCountBefore, logsAfter.getJsonArray("logs").size());

        // Upload another new version with a different extension -> inherits base name "spec-doc" + new extension ".jpg" and continues at version 1 (#2)
        String file3Id;
        try (InputStream is = Resources.getResource(FILE_PIA_00452_JPG).openStream()) {
            StreamDataBodyPart streamDataBodyPart = new StreamDataBodyPart("file", is, "completely-different.jpg");
            try (FormDataMultiPart multiPart = new FormDataMultiPart()) {
                JsonObject json = target()
                        .register(MultiPartFeature.class)
                        .path("/file").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                        .put(Entity.entity(
                                multiPart
                                        .field("id", documentId)
                                        .field("previousFileId", file2Id)
                                        .bodyPart(streamDataBodyPart),
                                MediaType.MULTIPART_FORM_DATA_TYPE), JsonObject.class);
                file3Id = json.getString("id");
                Assert.assertNotNull(file3Id);
            }
        }
        versionsJson = target().path("/file/" + file3Id + "/versions")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .get(JsonObject.class);
        Assert.assertEquals(2, versionsJson.getJsonArray("files").size());
        Assert.assertEquals(0, versionsJson.getJsonArray("files").getJsonObject(0).getInt("version"));
        Assert.assertEquals("spec-doc.txt", versionsJson.getJsonArray("files").getJsonObject(0).getString("name"));
        Assert.assertEquals(1, versionsJson.getJsonArray("files").getJsonObject(1).getInt("version"));
        Assert.assertEquals("spec-doc.jpg", versionsJson.getJsonArray("files").getJsonObject(1).getString("name"));

        // Restore default (disabled)
        java.nio.file.Files.writeString(srvProps, "# Server configuration\nmaintenance.mode=false\n", java.nio.charset.StandardCharsets.UTF_8);
        com.sismics.docs.core.util.ConfigUtil.resetCache();
    }

    /**
     * Regression test for CVE-2025-11853: read-only or low-privilege users must not delete files
     * or move files into documents without WRITE permission.
     */
    @Test
    public void testFileWritePermissionEnforced() throws Exception {
        clientUtil.createUser("file_perm_owner");
        clientUtil.createUser("file_perm_reader");
        String ownerToken = clientUtil.login("file_perm_owner");
        String readerToken = clientUtil.login("file_perm_reader");

        String docId = clientUtil.createDocument(ownerToken);
        String fileId = clientUtil.addFileToDocument(FILE_PIA_00452_JPG, ownerToken, docId);

        // Grant READ-only ACL to file_perm_reader
        Response aclRes = target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .put(Entity.form(new Form()
                        .param("source", docId)
                        .param("perm", "READ")
                        .param("target", "file_perm_reader")
                        .param("type", "USER")));
        Assert.assertEquals(Status.OK, Status.fromStatusCode(aclRes.getStatus()));

        // Read-only user must NOT be able to delete the file
        Response deleteRes = target().path("/file/" + fileId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .delete();
        Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(deleteRes.getStatus()));

        // Verify the file is still attached to the document
        JsonObject listJson = target().path("/file/list")
                .queryParam("id", docId)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, listJson.getJsonArray("files").size());

        // Low-privilege user uploads an orphan file and tries to move it to owner's document via POST /file/{id}
        String orphanFileId = clientUtil.addFileToDocument(FILE_PIA_00452_JPG, readerToken, null);
        Response moveRes = target().path("/file/" + orphanFileId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .post(Entity.form(new Form().param("document_id", docId)));
        Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(moveRes.getStatus()));

        // Verify owner's document still has only the original file
        listJson = target().path("/file/list")
                .queryParam("id", docId)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .get(JsonObject.class);
        Assert.assertEquals(1, listJson.getJsonArray("files").size());
        Assert.assertEquals(fileId, listJson.getJsonArray("files").getJsonObject(0).getString("id"));
    }

    /**
     * Regression test: when file encryption is enabled (file.encrypt=true) and duplicate filenames
     * are disallowed (file.duplicate=false), uploading a new version with the same filename (test.txt)
     * must succeed without colliding on disk, and both v1 and v2 must remain independently readable
     * (including backward compatibility when v1 resides at the legacy flat storage/test.txt path).
     */
    @Test
    public void testEncryptedNewVersionSameFilename() throws Exception {
        clientUtil.createUser("enc_ver_user");
        String userToken = clientUtil.login("enc_ver_user");
        String docId = clientUtil.createDocument(userToken);

        com.sismics.docs.core.util.TransactionUtil.handle(() -> {
            com.sismics.docs.core.dao.ConfigDao configDao = new com.sismics.docs.core.dao.ConfigDao();
            configDao.update(com.sismics.docs.core.constant.ConfigType.FILE_ENCRYPT, "true");
            configDao.update(com.sismics.docs.core.constant.ConfigType.FILE_DUPLICATE, "false");
            com.sismics.docs.core.util.ConfigUtil.resetCache();
        });

        try {
            // 1. Upload v1 of test.txt
            byte[] v1Bytes = "encrypted-version-1-content".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            String v1Id;
            try (FormDataMultiPart mp1 = new FormDataMultiPart()) {
                mp1.field("id", docId);
                mp1.bodyPart(new StreamDataBodyPart("file", new java.io.ByteArrayInputStream(v1Bytes), "test.txt"));
                Response r1 = target().register(MultiPartFeature.class).path("/file").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                        .put(Entity.entity(mp1, MediaType.MULTIPART_FORM_DATA_TYPE));
                Assert.assertEquals(Status.OK, Status.fromStatusCode(r1.getStatus()));
                v1Id = r1.readEntity(JsonObject.class).getString("id");
            }

            // Verify v1 is stored in isolated storage/{v1Id}/test.txt
            Path v1Stored = DirectoryUtil.getBaseDataDirectory().resolve("storage/" + v1Id + "/test.txt");
            Assert.assertTrue("v1 should be stored in isolated per-file directory", Files.exists(v1Stored));

            // 2. Upload v2 of test.txt as a new version (same filename, previousFileId = v1Id)
            byte[] v2Bytes = "encrypted-version-2-content-updated".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            String v2Id;
            try (FormDataMultiPart mp2 = new FormDataMultiPart()) {
                mp2.field("id", docId);
                mp2.field("previousFileId", v1Id);
                mp2.bodyPart(new StreamDataBodyPart("file", new java.io.ByteArrayInputStream(v2Bytes), "test.txt"));
                Response r2 = target().register(MultiPartFeature.class).path("/file").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                        .put(Entity.entity(mp2, MediaType.MULTIPART_FORM_DATA_TYPE));
                Assert.assertEquals(Status.OK, Status.fromStatusCode(r2.getStatus()));
                v2Id = r2.readEntity(JsonObject.class).getString("id");
            }
            Assert.assertNotEquals(v1Id, v2Id);

            // Verify both v1 and v2 decrypt back to their distinct original contents
            Response dl1 = target().path("/file/" + v1Id + "/data").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken).get();
            Assert.assertEquals(Status.OK, Status.fromStatusCode(dl1.getStatus()));
            Assert.assertArrayEquals(v1Bytes, ByteStreams.toByteArray((InputStream) dl1.getEntity()));

            Response dl2 = target().path("/file/" + v2Id + "/data").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken).get();
            Assert.assertEquals(Status.OK, Status.fromStatusCode(dl2.getStatus()));
            Assert.assertArrayEquals(v2Bytes, ByteStreams.toByteArray((InputStream) dl2.getEntity()));

            // 3. Simulate legacy flat storage/legacy_enc.txt for v1, then upload v2 with same filename
            byte[] legacyV1Bytes = "legacy-flat-v1".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            String legacyV1Id;
            try (FormDataMultiPart mpL1 = new FormDataMultiPart()) {
                mpL1.field("id", docId);
                mpL1.bodyPart(new StreamDataBodyPart("file", new java.io.ByteArrayInputStream(legacyV1Bytes), "legacy_enc.txt"));
                Response rL1 = target().register(MultiPartFeature.class).path("/file").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                        .put(Entity.entity(mpL1, MediaType.MULTIPART_FORM_DATA_TYPE));
                Assert.assertEquals(Status.OK, Status.fromStatusCode(rL1.getStatus()));
                legacyV1Id = rL1.readEntity(JsonObject.class).getString("id");
            }
            // Move legacy v1 to flat storage/legacy_enc.txt and remove its per-file folder
            Path legacyPerFileDir = DirectoryUtil.getBaseDataDirectory().resolve("storage/" + legacyV1Id);
            Path legacyFlatFile = DirectoryUtil.getBaseDataDirectory().resolve("storage/legacy_enc.txt");
            Files.move(legacyPerFileDir.resolve("legacy_enc.txt"), legacyFlatFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            try (java.util.stream.Stream<Path> s = Files.list(legacyPerFileDir)) {
                for (Path p : s.collect(java.util.stream.Collectors.toList())) {
                    Files.deleteIfExists(p);
                }
            }
            Files.deleteIfExists(legacyPerFileDir);

            // Upload v2 with same filename legacy_enc.txt -> must succeed without colliding with flat file
            byte[] legacyV2Bytes = "new-isolated-v2".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            String legacyV2Id;
            try (FormDataMultiPart mpL2 = new FormDataMultiPart()) {
                mpL2.field("id", docId);
                mpL2.field("previousFileId", legacyV1Id);
                mpL2.bodyPart(new StreamDataBodyPart("file", new java.io.ByteArrayInputStream(legacyV2Bytes), "legacy_enc.txt"));
                Response rL2 = target().register(MultiPartFeature.class).path("/file").request()
                        .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken)
                        .put(Entity.entity(mpL2, MediaType.MULTIPART_FORM_DATA_TYPE));
                Assert.assertEquals(Status.OK, Status.fromStatusCode(rL2.getStatus()));
                legacyV2Id = rL2.readEntity(JsonObject.class).getString("id");
            }

            // Both legacy flat v1 and new isolated v2 must decrypt cleanly
            Response dlL1 = target().path("/file/" + legacyV1Id + "/data").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken).get();
            Assert.assertEquals(Status.OK, Status.fromStatusCode(dlL1.getStatus()));
            Assert.assertArrayEquals(legacyV1Bytes, ByteStreams.toByteArray((InputStream) dlL1.getEntity()));

            Response dlL2 = target().path("/file/" + legacyV2Id + "/data").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, userToken).get();
            Assert.assertEquals(Status.OK, Status.fromStatusCode(dlL2.getStatus()));
            Assert.assertArrayEquals(legacyV2Bytes, ByteStreams.toByteArray((InputStream) dlL2.getEntity()));

            Files.deleteIfExists(legacyFlatFile);
        } finally {
            com.sismics.docs.core.util.TransactionUtil.handle(() -> {
                com.sismics.docs.core.dao.ConfigDao configDao = new com.sismics.docs.core.dao.ConfigDao();
                configDao.update(com.sismics.docs.core.constant.ConfigType.FILE_ENCRYPT, "false");
                configDao.update(com.sismics.docs.core.constant.ConfigType.FILE_ENCRYPT_LOCKED, "false");
                com.sismics.docs.core.util.ConfigUtil.resetCache();
            });
        }
    }

    /**
     * Verify that uploading an orphan file (no document ID) generates thumbnails while skipping
     * heavy content extraction / OCR, and that attaching it to a document extracts content once
     * while preserving thumbnails.
     */
    @Test
    public void testOrphanUploadSkipsExtractionUntilAttach() throws Exception {
        clientUtil.createUser("orphan_no_double_ocr");
        String token = clientUtil.login("orphan_no_double_ocr");

        // 1. Upload wikipedia.pdf as an orphan file (no document ID)
        String orphanFileId = clientUtil.addFileToDocument("file/wikipedia.pdf", token, null);
        Assert.assertNotNull(orphanFileId);

        // Thumbnail must still be generated for orphan preview
        Response thumbResp = target().path("/file/" + orphanFileId + "/data")
                .queryParam("size", "thumb")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .get();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(thumbResp.getStatus()));
        Assert.assertTrue(ByteStreams.toByteArray((InputStream) thumbResp.getEntity()).length > 0);

        // Content extraction must be skipped while file is unattached
        Response orphanContentResp = target().path("/file/" + orphanFileId + "/data")
                .queryParam("size", "content")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .get();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(orphanContentResp.getStatus()));
        String orphanContent = new String(ByteStreams.toByteArray((InputStream) orphanContentResp.getEntity()),
                java.nio.charset.StandardCharsets.UTF_8);
        Assert.assertTrue("Orphan upload must skip content extraction until attached, got: " + orphanContent,
                orphanContent.trim().isEmpty());

        // 2. Create document and attach orphan file -> triggers single content extraction
        String docId = clientUtil.createDocument(token);
        JsonObject attachJson = target().path("/file/" + orphanFileId + "/attach").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .post(Entity.form(new Form().param("id", docId)), JsonObject.class);
        Assert.assertEquals("ok", attachJson.getString("status"));

        // Extracted PDF content must now be populated
        Response attachedContentResp = target().path("/file/" + orphanFileId + "/data")
                .queryParam("size", "content")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .get();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(attachedContentResp.getStatus()));
        String attachedContent = new String(ByteStreams.toByteArray((InputStream) attachedContentResp.getEntity()),
                java.nio.charset.StandardCharsets.UTF_8);
        Assert.assertFalse("Attached PDF must have extracted text content", attachedContent.trim().isEmpty());

        // Thumbnail remains intact after attach
        Response thumbAfterResp = target().path("/file/" + orphanFileId + "/data")
                .queryParam("size", "thumb")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .get();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(thumbAfterResp.getStatus()));
        Assert.assertTrue(ByteStreams.toByteArray((InputStream) thumbAfterResp.getEntity()).length > 0);
    }

    /**
     * Verify that users with only READ permission (via tag ACL) cannot list or access historical file versions,
     * while users granted WRITE permission can.
     */
    @Test
    public void testVersionHistoryRequiresWritePermission() throws Exception {
        clientUtil.createUser("ver_owner", "tag_editor");
        clientUtil.createUser("ver_reader");
        String ownerToken = clientUtil.login("ver_owner");
        String readerToken = clientUtil.login("ver_reader");

        // Owner creates a tag and grants READ-only permission to ver_reader
        JsonObject tagJson = target().path("/tag").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .put(Entity.form(new Form()
                        .param("name", "VerReadOnlyTag")
                        .param("color", "#3a87ad")), JsonObject.class);
        String tagId = tagJson.getString("id");

        target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .put(Entity.form(new Form()
                        .param("source", tagId)
                        .param("perm", "READ")
                        .param("target", "ver_reader")
                        .param("type", "USER")), JsonObject.class);

        // Owner creates a document tagged with VerReadOnlyTag and uploads v1 + v2
        JsonObject docJson = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .put(Entity.form(new Form()
                        .param("title", "Versioned Spec")
                        .param("language", "eng")
                        .param("tags", tagId)), JsonObject.class);
        String docId = docJson.getString("id");

        String v1Id;
        try (FormDataMultiPart mp1 = new FormDataMultiPart()) {
            mp1.field("id", docId);
            mp1.bodyPart(new StreamDataBodyPart("file",
                    new java.io.ByteArrayInputStream("v1-secret-draft".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                    "ver_acl_test.txt"));
            Response r1 = target().register(MultiPartFeature.class).path("/file").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                    .put(Entity.entity(mp1, MediaType.MULTIPART_FORM_DATA_TYPE));
            Assert.assertEquals(Status.OK, Status.fromStatusCode(r1.getStatus()));
            v1Id = r1.readEntity(JsonObject.class).getString("id");
        }

        String v2Id;
        try (FormDataMultiPart mp2 = new FormDataMultiPart()) {
            mp2.field("id", docId);
            mp2.field("previousFileId", v1Id);
            mp2.bodyPart(new StreamDataBodyPart("file",
                    new java.io.ByteArrayInputStream("v2-published".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                    "ver_acl_test.txt"));
            Response r2 = target().register(MultiPartFeature.class).path("/file").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                    .put(Entity.entity(mp2, MediaType.MULTIPART_FORM_DATA_TYPE));
            Assert.assertEquals(Status.OK, Status.fromStatusCode(r2.getStatus()));
            v2Id = r2.readEntity(JsonObject.class).getString("id");
        }

        // 1. Tag READ-only user CAN read latest version (v2)
        Response readerV2Resp = target().path("/file/" + v2Id + "/data").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .get();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(readerV2Resp.getStatus()));

        // 2. Tag READ-only user CANNOT list versions (403)
        Response readerVersionsResp = target().path("/file/" + v2Id + "/versions").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .get();
        Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(readerVersionsResp.getStatus()));

        // 3. Tag READ-only user CANNOT directly download or preview historical v1 (403)
        Response readerV1DataResp = target().path("/file/" + v1Id + "/data").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .get();
        Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(readerV1DataResp.getStatus()));

        Response readerV1PdfResp = target().path("/file/" + v1Id + "/pdf").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .get();
        Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(readerV1PdfResp.getStatus()));

        // 4. Granting WRITE on the tag allows both /versions and historical v1 access
        target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .put(Entity.form(new Form()
                        .param("source", tagId)
                        .param("perm", "WRITE")
                        .param("target", "ver_reader")
                        .param("type", "USER")), JsonObject.class);

        Response writerVersionsResp = target().path("/file/" + v2Id + "/versions").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .get();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(writerVersionsResp.getStatus()));
        Assert.assertEquals(2, writerVersionsResp.readEntity(JsonObject.class).getJsonArray("files").size());

        Response writerV1DataResp = target().path("/file/" + v1Id + "/data").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, readerToken)
                .get();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(writerV1DataResp.getStatus()));
    }

    /**
     * Regression test for GET /file/{id}/pdf:
     * 1) Legacy Office (.xls) converts locally offline to valid PDF (200 + %PDF- header).
     * 2) Unconvertible binary file returns 404 Not Found and NEVER 500 Internal Server Error.
     */
    @Test
    public void testFilePdfLegacyOfficeAndNotFoundStatus() throws Exception {
        clientUtil.createUser("legacy_pdf_user");
        String token = clientUtil.login("legacy_pdf_user");

        JsonObject docJson = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .put(Entity.form(new Form()
                        .param("title", "Legacy Office PDF Test")
                        .param("language", "eng")), JsonObject.class);
        String docId = docJson.getString("id");

        // 1. Upload a genuine legacy Excel 97-2003 (.xls) workbook
        byte[] xlsBytes;
        try (org.apache.poi.hssf.usermodel.HSSFWorkbook wb = new org.apache.poi.hssf.usermodel.HSSFWorkbook();
             java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream()) {
            org.apache.poi.hssf.usermodel.HSSFSheet sheet = wb.createSheet("QC");
            sheet.createRow(0).createCell(0).setCellValue("首件檢查紀錄");
            sheet.createRow(1).createCell(0).setCellValue("PASS");
            wb.write(baos);
            xlsBytes = baos.toByteArray();
        }
        String xlsFileId;
        try (FormDataMultiPart mp = new FormDataMultiPart()) {
            mp.field("id", docId);
            mp.bodyPart(new StreamDataBodyPart("file",
                    new java.io.ByteArrayInputStream(xlsBytes),
                    "QRS_check.xls"));
            Response r = target().register(MultiPartFeature.class).path("/file").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                    .put(Entity.entity(mp, MediaType.MULTIPART_FORM_DATA_TYPE));
            Assert.assertEquals(Status.OK, Status.fromStatusCode(r.getStatus()));
            xlsFileId = r.readEntity(JsonObject.class).getString("id");
        }

        Response xlsPdfResp = target().path("/file/" + xlsFileId + "/pdf").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .get();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(xlsPdfResp.getStatus()));
        byte[] pdfBytes = xlsPdfResp.readEntity(byte[].class);
        Assert.assertTrue("Generated PDF must start with %PDF-",
                pdfBytes.length > 100 && new String(pdfBytes, 0, 5, java.nio.charset.StandardCharsets.US_ASCII).equals("%PDF-"));

        // 2. Upload an unconvertible arbitrary binary file -> /pdf MUST return 404 (not 500)
        byte[] rawBin = new byte[] { 0x00, 0x01, 0x02, 0x7F, (byte) 0xFE, (byte) 0xFF, 0x10, 0x20 };
        String binFileId;
        try (FormDataMultiPart mp = new FormDataMultiPart()) {
            mp.field("id", docId);
            mp.bodyPart(new StreamDataBodyPart("file",
                    new java.io.ByteArrayInputStream(rawBin),
                    "opaque_firmware.bin"));
            Response r = target().register(MultiPartFeature.class).path("/file").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                    .put(Entity.entity(mp, MediaType.MULTIPART_FORM_DATA_TYPE));
            Assert.assertEquals(Status.OK, Status.fromStatusCode(r.getStatus()));
            binFileId = r.readEntity(JsonObject.class).getString("id");
        }

        Response binPdfResp = target().path("/file/" + binFileId + "/pdf").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .get();
        Assert.assertEquals("Unconvertible file /pdf must return 404 instead of 500",
                Status.NOT_FOUND, Status.fromStatusCode(binPdfResp.getStatus()));
    }

    /**
     * Regression test for CodeQL Alert #60 (CWE-22 path injection):
     * POST /file/{id} must reject traversal payloads in name/document_id while allowing valid
     * orphan-to-document attachment and safe rename.
     */
    @Test
    public void testUpdateFilePathTraversalRejectedAndValidAttachAllowed() throws Exception {
        clientUtil.createUser("path_guard_user");
        String token = clientUtil.login("path_guard_user");
        String docId = clientUtil.createDocument(token);

        byte[] content = "safe-orphan-content-for-attach".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String orphanFileId;
        try (FormDataMultiPart mp = new FormDataMultiPart()) {
            mp.bodyPart(new StreamDataBodyPart("file",
                    new java.io.ByteArrayInputStream(content),
                    "orphan_original.txt"));
            Response r = target().register(MultiPartFeature.class).path("/file").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                    .put(Entity.entity(mp, MediaType.MULTIPART_FORM_DATA_TYPE));
            Assert.assertEquals(Status.OK, Status.fromStatusCode(r.getStatus()));
            orphanFileId = r.readEntity(JsonObject.class).getString("id");
        }

        // 1. Path traversal in name -> 400 Bad Request
        Response badNameResp = target().path("/file/" + orphanFileId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .post(Entity.form(new Form().param("name", "../escape.txt")));
        Assert.assertEquals(Status.BAD_REQUEST, Status.fromStatusCode(badNameResp.getStatus()));

        // 2. Path traversal in document_id -> 403 Forbidden
        Response badDocResp = target().path("/file/" + orphanFileId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .post(Entity.form(new Form().param("document_id", "../../escape")));
        Assert.assertEquals(Status.FORBIDDEN, Status.fromStatusCode(badDocResp.getStatus()));

        // 3. Valid attach + safe rename -> 200 OK and file remains downloadable
        Response okResp = target().path("/file/" + orphanFileId).request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .post(Entity.form(new Form()
                        .param("document_id", docId)
                        .param("name", "orphan_renamed_safe.txt")));
        Assert.assertEquals(Status.OK, Status.fromStatusCode(okResp.getStatus()));

        Response dlResp = target().path("/file/" + orphanFileId + "/data").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .get();
        Assert.assertEquals(Status.OK, Status.fromStatusCode(dlResp.getStatus()));
        Assert.assertArrayEquals(content, ByteStreams.toByteArray((InputStream) dlResp.getEntity()));
    }

    /**
     * Verify GET /file/list exposes the uploader's username ("creator") for authenticated non-guest callers
     * (supporting accurate Trash ownership notices) while strictly omitting it on anonymous public shares.
     */
    @Test
    public void testFileListCreatorVisibilityAndShareIsolation() throws Exception {
        clientUtil.createUser("fl_owner");
        clientUtil.createUser("fl_collab");
        String ownerToken = clientUtil.login("fl_owner");
        String collabToken = clientUtil.login("fl_collab");

        String docId = clientUtil.createDocument(ownerToken);
        target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .put(Entity.form(new Form()
                        .param("source", docId)
                        .param("perm", "WRITE")
                        .param("target", "fl_collab")
                        .param("type", "USER")), JsonObject.class);

        String ownerFileId;
        try (FormDataMultiPart mp = new FormDataMultiPart()) {
            mp.field("id", docId);
            mp.bodyPart(new StreamDataBodyPart("file",
                    new java.io.ByteArrayInputStream("owner-bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                    "owner_doc.txt"));
            ownerFileId = target().register(MultiPartFeature.class).path("/file").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                    .put(Entity.entity(mp, MediaType.MULTIPART_FORM_DATA_TYPE), JsonObject.class)
                    .getString("id");
        }

        String collabFileId;
        try (FormDataMultiPart mp = new FormDataMultiPart()) {
            mp.field("id", docId);
            mp.bodyPart(new StreamDataBodyPart("file",
                    new java.io.ByteArrayInputStream("collab-bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                    "collab_doc.txt"));
            collabFileId = target().register(MultiPartFeature.class).path("/file").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, collabToken)
                    .put(Entity.entity(mp, MediaType.MULTIPART_FORM_DATA_TYPE), JsonObject.class)
                    .getString("id");
        }

        // 1. Authenticated /file/list returns creator username for each file
        JsonObject authList = target().path("/file/list")
                .queryParam("id", docId)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, collabToken)
                .get(JsonObject.class);
        JsonArray authFiles = authList.getJsonArray("files");
        Assert.assertEquals(2, authFiles.size());
        java.util.Map<String, String> creatorsById = new java.util.HashMap<>();
        for (int i = 0; i < authFiles.size(); i++) {
            JsonObject f = authFiles.getJsonObject(i);
            creatorsById.put(f.getString("id"), f.getString("creator"));
        }
        Assert.assertEquals("fl_owner", creatorsById.get(ownerFileId));
        Assert.assertEquals("fl_collab", creatorsById.get(collabFileId));

        // 2. Anonymous share link /file/list?share=... MUST NOT leak creator usernames
        String shareId = target().path("/share").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, ownerToken)
                .put(Entity.form(new Form().param("id", docId).param("name", "PublicRead")), JsonObject.class)
                .getString("id");
        JsonObject shareList = target().path("/file/list")
                .queryParam("id", docId)
                .queryParam("share", shareId)
                .request()
                .get(JsonObject.class);
        JsonArray shareFiles = shareList.getJsonArray("files");
        Assert.assertEquals(2, shareFiles.size());
        for (int i = 0; i < shareFiles.size(); i++) {
            Assert.assertFalse("Anonymous share must not expose file creator",
                    shareFiles.getJsonObject(i).containsKey("creator"));
        }
    }

    @Test
    public void testImpersonatedRegularUserPdfImmediateSearchAndTextPreview() throws Exception {
        String adminToken = adminToken();
        clientUtil.createUser("pdf_reg_user");

        // Admin impersonates the regular user (exact reported workflow)
        Response impRes = target().path("/user/pdf_reg_user/impersonate").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form()));
        Assert.assertEquals(Status.OK.getStatusCode(), impRes.getStatus());
        String impersonatedToken = impRes.getCookies().get(TokenBasedSecurityFilter.COOKIE_NAME).getValue();
        Assert.assertNotNull(impersonatedToken);

        // Create a document as the impersonated regular user
        String docId = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, impersonatedToken)
                .put(Entity.form(new Form()
                        .param("title", "Impersonated Two Page PDF Doc")
                        .param("language", "eng")), JsonObject.class)
                .getString("id");

        // Generate a real 2-page PDF in memory with distinct tokens on each page
        byte[] pdfBytes;
        try (org.apache.pdfbox.pdmodel.PDDocument pdDoc = new org.apache.pdfbox.pdmodel.PDDocument();
             java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream()) {
            for (int p = 1; p <= 2; p++) {
                org.apache.pdfbox.pdmodel.PDPage page = new org.apache.pdfbox.pdmodel.PDPage();
                pdDoc.addPage(page);
                try (org.apache.pdfbox.pdmodel.PDPageContentStream cs =
                             new org.apache.pdfbox.pdmodel.PDPageContentStream(pdDoc, page)) {
                    cs.beginText();
                    cs.setFont(org.apache.pdfbox.pdmodel.font.PDType1Font.HELVETICA, 12);
                    cs.newLineAtOffset(50, 700);
                    cs.showText("Regular user upload content on page " + p + " token ZEBRA_PDF_TOKEN_" + p);
                    cs.endText();
                }
            }
            pdDoc.save(baos);
            pdfBytes = baos.toByteArray();
        }

        // Upload the 2-page PDF attached to the document
        String fileId;
        try (FormDataMultiPart mp = new FormDataMultiPart()) {
            mp.field("id", docId);
            mp.bodyPart(new StreamDataBodyPart("file",
                    new java.io.ByteArrayInputStream(pdfBytes),
                    "two_page_impersonated_sample.pdf",
                    MediaType.valueOf("application/pdf")));
            fileId = target().register(MultiPartFeature.class).path("/file").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, impersonatedToken)
                    .put(Entity.entity(mp, MediaType.MULTIPART_FORM_DATA_TYPE), JsonObject.class)
                    .getString("id");
        }
        Assert.assertNotNull(fileId);

        // Immediately verify full-text search finds both page tokens and filename
        for (String query : new String[]{"ZEBRA_PDF_TOKEN_1", "ZEBRA_PDF_TOKEN_2", "two_page_impersonated_sample"}) {
            JsonObject searchRes = target().path("/document/list")
                    .queryParam("search", query)
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, impersonatedToken)
                    .get(JsonObject.class);
            JsonArray docs = searchRes.getJsonArray("documents");
            Assert.assertEquals("Immediate search should find uploaded PDF for query: " + query, 1, docs.size());
            Assert.assertEquals(docId, docs.getJsonObject(0).getString("id"));
        }

        // Verify /file/:id/text?mode=ocr returns extracted content for both pages
        JsonObject ocrTextRes = target().path("/file/" + fileId + "/text")
                .queryParam("mode", "ocr")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, impersonatedToken)
                .get(JsonObject.class);
        String extracted = ocrTextRes.getString("content", "");
        Assert.assertTrue(extracted.contains("ZEBRA_PDF_TOKEN_1"));
        Assert.assertTrue(extracted.contains("ZEBRA_PDF_TOKEN_2"));
    }
}

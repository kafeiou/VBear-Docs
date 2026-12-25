package com.sismics.docs.core.util;

import jakarta.json.Json;
import jakarta.json.JsonObject;
import org.junit.Assert;
import org.junit.Test;

import java.util.Date;
import java.util.List;

/**
 * Unit tests for {@link OnlyOfficeJwtUtil} and {@link OnlyOfficeSessionTracker}.
 */
public class OnlyOfficeJwtUtilTest {

    @Test
    public void testSignAndVerifyJwtAndTampering() {
        String secret = "super-secret-onlyoffice-key-123";
        JsonObject payload = Json.createObjectBuilder()
                .add("c", "version")
                .add("user", "alice")
                .build();

        String jwt = OnlyOfficeJwtUtil.signJwt(payload, secret);
        Assert.assertEquals(3, jwt.split("\\.").length);

        JsonObject verified = OnlyOfficeJwtUtil.verifyJwt(jwt, secret);
        Assert.assertEquals("version", verified.getString("c"));
        Assert.assertEquals("alice", verified.getString("user"));

        // Wrong secret must fail
        try {
            OnlyOfficeJwtUtil.verifyJwt(jwt, "wrong-secret");
            Assert.fail("Expected SecurityException for wrong secret");
        } catch (SecurityException expected) {
            // ok
        }

        // Tampered payload must fail
        String[] parts = jwt.split("\\.");
        String tampered = parts[0] + "." + parts[1] + "a." + parts[2];
        try {
            OnlyOfficeJwtUtil.verifyJwt(tampered, secret);
            Assert.fail("Expected SecurityException for tampered token");
        } catch (SecurityException expected) {
            // ok
        }
    }

    @Test
    public void testExpiredJwtRejected() {
        String secret = "secret-key";
        long pastSec = (System.currentTimeMillis() / 1000L) - 120L;
        JsonObject payload = Json.createObjectBuilder()
                .add("purpose", "onlyoffice_file")
                .add("exp", pastSec)
                .build();
        String jwt = OnlyOfficeJwtUtil.signJwt(payload, secret);
        try {
            OnlyOfficeJwtUtil.verifyJwt(jwt, secret);
            Assert.fail("Expected SecurityException for expired token");
        } catch (SecurityException expected) {
            Assert.assertTrue(expected.getMessage().toLowerCase().contains("expired"));
        }
    }

    @Test
    public void testFileAccessTokenAndDocumentKeyAndExtensions() {
        String secret = "file-token-secret";
        String token = OnlyOfficeJwtUtil.signFileAccessToken("file-1", "doc-1", "alice", "edit", 3600, secret);
        OnlyOfficeJwtUtil.FileAccessClaims claims = OnlyOfficeJwtUtil.verifyFileAccessToken(token, secret);
        Assert.assertEquals("file-1", claims.getFileId());
        Assert.assertEquals("doc-1", claims.getDocumentId());
        Assert.assertEquals("alice", claims.getUserId());
        Assert.assertEquals("edit", claims.getMode());

        // Document key stability & format
        Date d = new Date(1700000000000L);
        String key1 = OnlyOfficeJwtUtil.buildDocumentKey("abc-123", d);
        String key2 = OnlyOfficeJwtUtil.buildDocumentKey("abc-123", d);
        Assert.assertEquals(key1, key2);
        Assert.assertTrue(key1.matches("[0-9a-zA-Z._-]+"));
        Assert.assertTrue(key1.length() <= 128);

        // Editable vs view-only formats
        Assert.assertTrue(OnlyOfficeJwtUtil.isEditableExtension("docx"));
        Assert.assertTrue(OnlyOfficeJwtUtil.isEditableExtension("XLSX"));
        Assert.assertTrue(OnlyOfficeJwtUtil.isEditableExtension("pptx"));
        Assert.assertTrue(OnlyOfficeJwtUtil.isEditableExtension("odt"));
        Assert.assertTrue(OnlyOfficeJwtUtil.isEditableExtension("csv"));
        Assert.assertTrue(OnlyOfficeJwtUtil.isEditableExtension("pdf"));
        Assert.assertFalse(OnlyOfficeJwtUtil.isEditableExtension("doc"));
        Assert.assertFalse(OnlyOfficeJwtUtil.isEditableExtension("xls"));
        Assert.assertFalse(OnlyOfficeJwtUtil.isEditableExtension("ppt"));
        Assert.assertTrue(OnlyOfficeJwtUtil.isViewableExtension("doc"));
        Assert.assertTrue(OnlyOfficeJwtUtil.isViewableExtension("xls"));
        Assert.assertTrue(OnlyOfficeJwtUtil.isViewableExtension("ppt"));
        Assert.assertFalse(OnlyOfficeJwtUtil.isViewableExtension("pdf"));
        Assert.assertEquals("word", OnlyOfficeJwtUtil.getDocumentType("docx"));
        Assert.assertEquals("cell", OnlyOfficeJwtUtil.getDocumentType("xlsx"));
        Assert.assertEquals("slide", OnlyOfficeJwtUtil.getDocumentType("ppt"));
        Assert.assertEquals("pdf", OnlyOfficeJwtUtil.getDocumentType("pdf"));

        // Editable types parsing
        Assert.assertEquals(4, ConfigUtil.parseOnlyOfficeEditableTypes(null).size());
        Assert.assertTrue(ConfigUtil.parseOnlyOfficeEditableTypes("NONE").isEmpty());
        Assert.assertTrue(ConfigUtil.parseOnlyOfficeEditableTypes("").isEmpty());
        Assert.assertEquals(java.util.Set.of("word", "pdf"),
                ConfigUtil.parseOnlyOfficeEditableTypes("pdf, WORD, invalid"));
        Assert.assertEquals("NONE", ConfigUtil.formatOnlyOfficeEditableTypesForStorage(List.of()));
        Assert.assertEquals("word,pdf", ConfigUtil.formatOnlyOfficeEditableTypesForStorage(List.of("pdf", "word")));
    }

    @Test
    public void testSessionTracker() {
        OnlyOfficeSessionTracker.clearAll();
        Assert.assertEquals(0, OnlyOfficeSessionTracker.getEditingUserCount("f1"));
        OnlyOfficeSessionTracker.recordEditingUsers("f1", List.of("alice", "bob"));
        Assert.assertEquals(2, OnlyOfficeSessionTracker.getEditingUserCount("f1"));
        OnlyOfficeSessionTracker.clearSession("f1");
        Assert.assertEquals(0, OnlyOfficeSessionTracker.getEditingUserCount("f1"));
    }
}

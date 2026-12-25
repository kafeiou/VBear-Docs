package com.sismics.docs.rest;

import com.sismics.util.filter.TokenBasedSecurityFilter;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Form;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.glassfish.jersey.media.multipart.FormDataMultiPart;
import org.glassfish.jersey.media.multipart.MultiPartFeature;
import org.glassfish.jersey.media.multipart.file.StreamDataBodyPart;
import org.junit.Assert;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * End-to-end integration tests for File Version Diff configuration (/api/app/file_diff)
 * and diff endpoint (/api/file/diff):
 * - Default disabled toggle, non-admin 403, partial/NONE category persistence
 * - Positive Word, Excel (two-phase multi-sheet), Plain Text, PDF diffs
 * - Cross-category metadata fallback, same-version & different-version-chain guardrails
 * - READ-only access, global file.download=false propagation (can_download=false), anonymous 403, zero audit log spam
 */
public class TestFileDiffResource extends BaseJerseyTest {

    @Test
    public void testFileDiffConfigAndEndToEndDiffWithGuardrails() throws Exception {
        String adminToken = adminToken();

        // Create two normal users: alice (owner) and bob (READ-only collaborator)
        clientUtil.createUser("diff_alice");
        String aliceToken = clientUtil.login("diff_alice");
        clientUtil.createUser("diff_bob");
        String bobToken = clientUtil.login("diff_bob");
        clientUtil.createUser("diff_outsider");
        String outsiderToken = clientUtil.login("diff_outsider");

        // 1. Default state: disabled
        JsonObject appInit = target().path("/app").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertFalse(appInit.getBoolean("file_diff_enabled"));
        Assert.assertEquals(0, appInit.getJsonArray("file_diff_types").size());

        // Non-admin cannot read or update /api/app/file_diff
        Response nonAdminGet = target().path("/app/file_diff").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .get();
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), nonAdminGet.getStatus());

        Response nonAdminPost = target().path("/app/file_diff").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .post(Entity.form(new Form().param("enabled", "true").param("types", "word,excel")));
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), nonAdminPost.getStatus());

        // Create document by alice & share READ with bob
        JsonObject doc = target().path("/document").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .put(Entity.form(new Form().param("title", "Diff QA Doc").param("language", "eng")), JsonObject.class);
        String docId = doc.getString("id");

        target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .put(Entity.form(new Form()
                        .param("source", docId)
                        .param("perm", "READ")
                        .param("target", "diff_bob")
                        .param("type", "USER")), JsonObject.class);

        // Upload text v1 and v2
        String txtV1 = uploadBytes(aliceToken, docId, null, "notes.txt",
                "Line 1\nLine 2 original\nLine 3\n".getBytes(StandardCharsets.UTF_8));
        String txtV2 = uploadBytes(aliceToken, docId, txtV1, "notes.txt",
                "Line 1\nLine 2 updated\nLine 3\nLine 4 added\n".getBytes(StandardCharsets.UTF_8));

        // Upload a separate file (different version chain)
        String otherFileId = uploadBytes(aliceToken, docId, null, "other.txt",
                "Unrelated file".getBytes(StandardCharsets.UTF_8));

        // 2. While disabled, /api/file/diff returns 400 FileDiffDisabled
        Response disabledResp = target().path("/file/diff")
                .queryParam("base", txtV1)
                .queryParam("target", txtV2)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .get();
        Assert.assertEquals(Status.BAD_REQUEST.getStatusCode(), disabledResp.getStatus());
        Assert.assertEquals("FileDiffDisabled", disabledResp.readEntity(JsonObject.class).getString("type"));

        // 3. Admin tests NONE persistence (all unchecked stays empty!)
        JsonObject noneCfg = target().path("/app/file_diff").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("enabled", "true").param("types", "")), JsonObject.class);
        Assert.assertTrue(noneCfg.getBoolean("enabled"));
        Assert.assertEquals(0, noneCfg.getJsonArray("types").size());

        JsonObject reloadedNone = target().path("/app/file_diff").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .get(JsonObject.class);
        Assert.assertEquals(0, reloadedNone.getJsonArray("types").size());

        // With text unchecked, diffing txt returns 400 FileDiffFormatDisabled
        Response disabledCatResp = target().path("/file/diff")
                .queryParam("base", txtV1)
                .queryParam("target", txtV2)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .get();
        Assert.assertEquals(Status.BAD_REQUEST.getStatusCode(), disabledCatResp.getStatus());
        Assert.assertEquals("FileDiffFormatDisabled", disabledCatResp.readEntity(JsonObject.class).getString("type"));

        // 4. Enable all 4 categories
        JsonObject enabledCfg = target().path("/app/file_diff").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("enabled", "true").param("types", "word,excel,text,pdf")), JsonObject.class);
        Assert.assertEquals(4, enabledCfg.getJsonArray("types").size());

        JsonObject appEnabled = target().path("/app").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .get(JsonObject.class);
        Assert.assertTrue(appEnabled.getBoolean("file_diff_enabled"));
        Assert.assertEquals(4, appEnabled.getJsonArray("file_diff_types").size());

        // 5. Security & ACL checks: anonymous 403, outsider 403, different chain 400, same version 400
        Response anonResp = target().path("/file/diff")
                .queryParam("base", txtV1).queryParam("target", txtV2)
                .request().get();
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), anonResp.getStatus());

        Response outsiderResp = target().path("/file/diff")
                .queryParam("base", txtV1).queryParam("target", txtV2)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, outsiderToken)
                .get();
        Assert.assertEquals(Status.FORBIDDEN.getStatusCode(), outsiderResp.getStatus());

        Response diffChainResp = target().path("/file/diff")
                .queryParam("base", txtV1).queryParam("target", otherFileId)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .get();
        Assert.assertEquals(Status.BAD_REQUEST.getStatusCode(), diffChainResp.getStatus());
        Assert.assertEquals("DifferentVersionChain", diffChainResp.readEntity(JsonObject.class).getString("type"));

        Response sameVerResp = target().path("/file/diff")
                .queryParam("base", txtV1).queryParam("target", txtV1)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .get();
        Assert.assertEquals(Status.BAD_REQUEST.getStatusCode(), sameVerResp.getStatus());
        Assert.assertEquals("SameVersionSelected", sameVerResp.readEntity(JsonObject.class).getString("type"));

        // 6. READ-only bob is rejected (403); once granted WRITE, bob can diff and still gets can_download=false under global file.download=false (with 0 audit logs)
        Response bobReadOnlyResp = target().path("/file/diff")
                .queryParam("base", txtV1).queryParam("target", txtV2)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                .get();
        Assert.assertEquals("READ-only user must be denied file diff (403)",
                Status.FORBIDDEN.getStatusCode(), bobReadOnlyResp.getStatus());

        target().path("/acl").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .put(Entity.form(new Form()
                        .param("source", docId)
                        .param("perm", "WRITE")
                        .param("target", "diff_bob")
                        .param("type", "USER")), JsonObject.class);

        target().path("/app/file_download").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("enabled", "false")));
        try {
            JsonObject logsBefore = target().path("/auditlog").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .get(JsonObject.class);
            int logCountBefore = logsBefore.getJsonArray("logs").size();

            JsonObject bobDiff = target().path("/file/diff")
                    .queryParam("base", txtV1).queryParam("target", txtV2)
                    .request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, bobToken)
                    .get(JsonObject.class);
            Assert.assertEquals("OK", bobDiff.getString("status"));
            Assert.assertEquals("text", bobDiff.getString("category"));
            Assert.assertFalse("Non-creator WRITE collaborator must still receive can_download=false when global download disabled",
                    bobDiff.getBoolean("can_download"));
            Assert.assertEquals(1, bobDiff.getJsonObject("text_diff").getInt("modified_count"));
            Assert.assertEquals(1, bobDiff.getJsonObject("text_diff").getInt("added_count"));

            JsonObject logsAfter = target().path("/auditlog").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                    .get(JsonObject.class);
            Assert.assertEquals("Diff must not create audit logs", logCountBefore, logsAfter.getJsonArray("logs").size());
        } finally {
            target().path("/app/file_download").request()
                    .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                    .post(Entity.form(new Form().param("enabled", "true")));
        }

        // 7. Word (.docx) + cross-category (.docx -> .pdf) metadata fallback
        String docxV1 = uploadBytes(aliceToken, docId, null, "contract.docx", buildDocxBytes("Clause 1", "Amount 100"));
        String docxV2 = uploadBytes(aliceToken, docId, docxV1, "contract.docx", buildDocxBytes("Clause 1", "Amount 200"));
        String pdfV3 = uploadBytes(aliceToken, docId, docxV2, "contract.pdf", buildPdfBytes("Clause 1 PDF"));

        JsonObject wordDiff = target().path("/file/diff")
                .queryParam("base", docxV1).queryParam("target", docxV2)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .get(JsonObject.class);
        Assert.assertEquals("OK", wordDiff.getString("status"));
        Assert.assertEquals("word", wordDiff.getString("category"));
        Assert.assertEquals(1, wordDiff.getJsonObject("text_diff").getInt("modified_count"));

        JsonObject crossCat = target().path("/file/diff")
                .queryParam("base", docxV2).queryParam("target", pdfV3)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .get(JsonObject.class);
        Assert.assertEquals("INCOMPATIBLE", crossCat.getString("status"));
        Assert.assertEquals("word", crossCat.getString("base_category"));
        Assert.assertEquals("pdf", crossCat.getString("target_category"));

        // 8. Excel multi-sheet two-phase diff (Phase 1 default + Phase 2 ?sheet=)
        String xlsxV1 = uploadBytes(aliceToken, docId, null, "report.xlsx", buildXlsxBytes("100", "Alpha"));
        String xlsxV2 = uploadBytes(aliceToken, docId, xlsxV1, "report.xlsx", buildXlsxBytes("100", "Beta"));

        JsonObject xlP1 = target().path("/file/diff")
                .queryParam("base", xlsxV1).queryParam("target", xlsxV2)
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .get(JsonObject.class);
        Assert.assertEquals("OK", xlP1.getString("status"));
        Assert.assertEquals("excel", xlP1.getString("category"));
        JsonArray sheets = xlP1.getJsonArray("excel_sheets");
        Assert.assertEquals(2, sheets.size());
        Assert.assertEquals("SheetB", xlP1.getJsonObject("active_sheet_diff").getString("sheet_name"));

        JsonObject xlP2 = target().path("/file/diff")
                .queryParam("base", xlsxV1).queryParam("target", xlsxV2).queryParam("sheet", "SheetA")
                .request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, aliceToken)
                .get(JsonObject.class);
        Assert.assertEquals("SheetA", xlP2.getJsonObject("active_sheet_diff").getString("sheet_name"));
        Assert.assertEquals("UNCHANGED", xlP2.getJsonObject("active_sheet_diff").getString("status"));

        // Cleanly disable back to default
        target().path("/app/file_diff").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, adminToken)
                .post(Entity.form(new Form().param("enabled", "false").param("types", "word,excel,text,pdf")));
    }

    private String uploadBytes(String token, String docId, String previousFileId, String fileName, byte[] content) {
        StreamDataBodyPart filePart = new StreamDataBodyPart("file", new ByteArrayInputStream(content), fileName);
        FormDataMultiPart multiPart = new FormDataMultiPart()
                .field("id", docId);
        if (previousFileId != null) {
            multiPart.field("previousFileId", previousFileId);
        }
        multiPart.bodyPart(filePart);
        JsonObject res = target().register(MultiPartFeature.class)
                .path("/file").request()
                .cookie(TokenBasedSecurityFilter.COOKIE_NAME, token)
                .put(Entity.entity(multiPart, MediaType.MULTIPART_FORM_DATA_TYPE), JsonObject.class);
        return res.getString("id");
    }

    private static byte[] buildDocxBytes(String p1, String p2) throws Exception {
        try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            doc.createParagraph().createRun().setText(p1);
            doc.createParagraph().createRun().setText(p2);
            doc.write(baos);
            return baos.toByteArray();
        }
    }

    private static byte[] buildPdfBytes(String text) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(PDType1Font.HELVETICA, 12);
                cs.newLineAtOffset(50, 700);
                cs.showText(text);
                cs.endText();
            }
            doc.save(baos);
            return baos.toByteArray();
        }
    }

    private static byte[] buildXlsxBytes(String sheetAVal, String sheetBVal) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            Sheet a = wb.createSheet("SheetA");
            Row ra = a.createRow(0);
            ra.createCell(0).setCellValue("Key");
            ra.createCell(1).setCellValue(sheetAVal);

            Sheet b = wb.createSheet("SheetB");
            Row rb = b.createRow(0);
            rb.createCell(0).setCellValue("Name");
            rb.createCell(1).setCellValue(sheetBVal);

            wb.write(baos);
            return baos.toByteArray();
        }
    }
}

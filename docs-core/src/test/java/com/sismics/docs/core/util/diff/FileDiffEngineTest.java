package com.sismics.docs.core.util.diff;

import com.sismics.docs.core.service.FileDiffService;
import com.sismics.docs.core.util.ConfigUtil;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.odftoolkit.odfdom.doc.OdfTextDocument;

import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Semaphore;

/**
 * Comprehensive unit tests for {@link FileDiffExtractors}, {@link XlsxStreamingDiffExtractor},
 * and {@link FileDiffService} covering Word (.docx/.odt), Excel (.xlsx/.csv), Plain Text (UTF-8/MS950),
 * PDF (text/scanned/encrypted), cross-category metadata fallback, size limits, and concurrency semaphore.
 */
public class FileDiffEngineTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final ConfigUtil.FileDiffConfig ALL_ENABLED =
            new ConfigUtil.FileDiffConfig(true, Set.of("word", "excel", "text", "pdf"));

    @Test
    public void testPlainTextUtf8BomAndMs950Big5Fallback() throws Exception {
        Path v1 = tmp.newFile("notes_v1.txt").toPath();
        Path v2 = tmp.newFile("notes_v2.txt").toPath();

        // v1 encoded in MS950 (Taiwan Big5)
        byte[] ms950 = "第一行：採購申請\r\n第二行：舊金額 1000\r\n第三行：不變".getBytes(Charset.forName("MS950"));
        Files.write(v1, ms950);

        // v2 encoded in UTF-8 with BOM
        byte[] bom = new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] utf8Body = "第一行：採購申請\n第二行：新金額 2500\n第三行：不變".getBytes(StandardCharsets.UTF_8);
        byte[] v2Bytes = new byte[bom.length + utf8Body.length];
        System.arraycopy(bom, 0, v2Bytes, 0, bom.length);
        System.arraycopy(utf8Body, 0, v2Bytes, bom.length, utf8Body.length);
        Files.write(v2, v2Bytes);

        FileDiffExtractors.ExtractedLines ex1 = FileDiffExtractors.extractPlainText(v1);
        FileDiffExtractors.ExtractedLines ex2 = FileDiffExtractors.extractPlainText(v2);
        Assert.assertEquals("MS950", ex1.detectedEncoding);
        Assert.assertEquals("UTF-8-BOM", ex2.detectedEncoding);
        Assert.assertEquals("第一行：採購申請", ex1.lines.get(0));

        FileDiffService svc = new FileDiffService();
        FileDiffService.DiffResponse resp = svc.diff(meta("1", "notes.txt", v1), meta("2", "notes.txt", v2), null, ALL_ENABLED);
        Assert.assertEquals(FileDiffService.DiffStatus.OK, resp.status);
        Assert.assertEquals("text", resp.category);
        Assert.assertEquals(1, resp.textDiff.modifiedCount);
        Assert.assertEquals(2, resp.textDiff.unchangedCount);
    }

    @Test
    public void testWordDocxTablesAndCrossFormatOdt() throws Exception {
        Path docxPath = tmp.newFile("contract_v1.docx").toPath();
        try (XWPFDocument doc = new XWPFDocument(); OutputStream os = Files.newOutputStream(docxPath)) {
            XWPFParagraph p1 = doc.createParagraph();
            p1.createRun().setText("服務合約條款");
            XWPFTable table = doc.createTable(2, 2);
            table.getRow(0).getCell(0).setText("項目");
            table.getRow(0).getCell(1).setText("費用");
            table.getRow(1).getCell(0).setText("年度維護");
            table.getRow(1).getCell(1).setText("100,000");
            doc.write(os);
        }

        Path docxV2Path = tmp.newFile("contract_v2.docx").toPath();
        try (XWPFDocument doc = new XWPFDocument(); OutputStream os = Files.newOutputStream(docxV2Path)) {
            XWPFParagraph p1 = doc.createParagraph();
            p1.createRun().setText("服務合約條款");
            XWPFTable table = doc.createTable(2, 2);
            table.getRow(0).getCell(0).setText("項目");
            table.getRow(0).getCell(1).setText("費用");
            table.getRow(1).getCell(0).setText("年度維護");
            table.getRow(1).getCell(1).setText("120,000");
            doc.write(os);
        }

        Path odtPath = tmp.newFile("contract_v3.odt").toPath();
        try (OdfTextDocument odt = OdfTextDocument.newTextDocument()) {
            odt.newParagraph("服務合約條款");
            odt.newParagraph("修訂條款：新增保密義務");
            odt.save(odtPath.toFile());
        }

        FileDiffService svc = new FileDiffService();
        // DOCX vs DOCX catches table cell change
        FileDiffService.DiffResponse r1 = svc.diff(meta("1", "contract.docx", docxPath), meta("2", "contract.docx", docxV2Path), null, ALL_ENABLED);
        Assert.assertEquals(FileDiffService.DiffStatus.OK, r1.status);
        Assert.assertEquals("word", r1.category);
        Assert.assertEquals(1, r1.textDiff.modifiedCount);
        Assert.assertTrue(r1.textDiff.lines.stream().anyMatch(l -> l.op == MyersDiffUtil.OpType.MODIFY && l.targetText.contains("120,000")));

        // DOCX vs ODT cross-format within 'word' category succeeds
        FileDiffService.DiffResponse r2 = svc.diff(meta("1", "contract.docx", docxPath), meta("3", "contract.odt", odtPath), null, ALL_ENABLED);
        Assert.assertEquals(FileDiffService.DiffStatus.OK, r2.status);
        Assert.assertEquals("word", r2.category);
        Assert.assertTrue(r2.textDiff.unchangedCount >= 1);
    }

    @Test
    public void testPdfTextPagesScannedNoTextAndPasswordProtected() throws Exception {
        Path pdf1 = tmp.newFile("spec_v1.pdf").toPath();
        Path pdf2 = tmp.newFile("spec_v2.pdf").toPath();
        Path scannedPdf = tmp.newFile("scanned.pdf").toPath();
        Path lockedPdf = tmp.newFile("locked.pdf").toPath();

        writeSimplePdf(pdf1, List.of("Page one original text", "Page two unchanged"), false);
        writeSimplePdf(pdf2, List.of("Page one revised text", "Page two unchanged"), false);
        writeSimplePdf(scannedPdf, List.of(""), false); // empty page = no text layer
        writeSimplePdf(lockedPdf, List.of("Secret text"), true);

        FileDiffService svc = new FileDiffService();
        // Text PDF diff with page markers
        FileDiffService.DiffResponse r1 = svc.diff(meta("1", "spec.pdf", pdf1), meta("2", "spec.pdf", pdf2), null, ALL_ENABLED);
        Assert.assertEquals(FileDiffService.DiffStatus.OK, r1.status);
        Assert.assertEquals("pdf", r1.category);
        Assert.assertEquals(1, r1.textDiff.modifiedCount);
        Assert.assertTrue(r1.textDiff.lines.stream().anyMatch(l -> "@@PAGE:1@@".equals(l.baseText)));
        Assert.assertTrue(r1.textDiff.lines.stream().anyMatch(l -> "@@PAGE:2@@".equals(l.baseText)));

        // Scanned image-only PDF reports SCANNED_PDF_NO_TEXT (not IDENTICAL!)
        FileDiffService.DiffResponse r2 = svc.diff(meta("1", "spec.pdf", pdf1), meta("3", "spec.pdf", scannedPdf), null, ALL_ENABLED);
        Assert.assertEquals(FileDiffService.DiffStatus.SCANNED_PDF_NO_TEXT, r2.status);

        // Password-protected PDF reports PASSWORD_PROTECTED cleanly
        FileDiffService.DiffResponse r3 = svc.diff(meta("1", "spec.pdf", pdf1), meta("4", "spec.pdf", lockedPdf), null, ALL_ENABLED);
        Assert.assertEquals(FileDiffService.DiffStatus.PASSWORD_PROTECTED, r3.status);
    }

    @Test
    public void testExcelMultiSheetLazyDiffRowInsertAndFormulaValueOnly() throws Exception {
        Path xlsx1 = tmp.newFile("budget_v1.xlsx").toPath();
        Path xlsx2 = tmp.newFile("budget_v2.xlsx").toPath();

        try (XSSFWorkbook wb = new XSSFWorkbook(); OutputStream os = Files.newOutputStream(xlsx1)) {
            // Sheet 1: Unchanged
            Sheet s1 = wb.createSheet("Summary");
            Row r0 = s1.createRow(0);
            r0.createCell(0).setCellValue("Total");
            XSSFCell fc = (XSSFCell) r0.createCell(1);
            fc.setCellFormula("SUM(10,90)");
            fc.setCellValue(100.0); // cached value = 100

            // Sheet 2: Modified (row inserted in middle + cell modified)
            Sheet s2 = wb.createSheet("Details");
            addRow(s2, 0, "Item", "Cost");
            addRow(s2, 1, "Laptop", "30000");
            addRow(s2, 2, "Monitor", "8000");
            addRow(s2, 3, "Keyboard", "2000");

            // Sheet 3: Removed in v2
            Sheet s3 = wb.createSheet("Deprecated");
            addRow(s3, 0, "Legacy");

            wb.write(os);
        }

        try (XSSFWorkbook wb = new XSSFWorkbook(); OutputStream os = Files.newOutputStream(xlsx2)) {
            // Sheet 1: Formula changed from SUM(10,90) to 50+50, cached display value STILL 100 -> UNCHANGED!
            Sheet s1 = wb.createSheet("Summary");
            Row r0 = s1.createRow(0);
            r0.createCell(0).setCellValue("Total");
            XSSFCell fc = (XSSFCell) r0.createCell(1);
            fc.setCellFormula("50+50");
            fc.setCellValue(100.0);

            // Sheet 2: Inserted "Dock" at row 2, Keyboard unchanged -> Row LCS keeps Monitor & Keyboard aligned!
            Sheet s2 = wb.createSheet("Details");
            addRow(s2, 0, "Item", "Cost");
            addRow(s2, 1, "Laptop", "35000");
            addRow(s2, 2, "Dock", "4500");
            addRow(s2, 3, "Monitor", "8000");
            addRow(s2, 4, "Keyboard", "2000");

            // Sheet 4: Added in v2
            Sheet s4 = wb.createSheet("Forecast2027");
            addRow(s4, 0, "Q1", "50000");

            wb.write(os);
        }

        FileDiffService svc = new FileDiffService();
        // Phase 1: default loads summary + first changed sheet ("Details")
        FileDiffService.DiffResponse p1 = svc.diff(meta("1", "budget.xlsx", xlsx1), meta("2", "budget.xlsx", xlsx2), null, ALL_ENABLED);
        Assert.assertEquals(FileDiffService.DiffStatus.OK, p1.status);
        Assert.assertEquals("excel", p1.category);
        Assert.assertEquals(4, p1.excelSheets.size());

        // Verify formula-only change with same cached display value is UNCHANGED
        XlsxStreamingDiffExtractor.SheetSummaryItem sumItem = p1.excelSheets.stream()
                .filter(s -> "Summary".equals(s.name)).findFirst().orElseThrow();
        Assert.assertEquals(XlsxStreamingDiffExtractor.SheetStatus.UNCHANGED, sumItem.status);

        // Verify Details auto-selected & Row LCS aligned Monitor + Keyboard cleanly
        Assert.assertNotNull(p1.activeSheetDiff);
        Assert.assertEquals("Details", p1.activeSheetDiff.sheetName);
        Assert.assertEquals(1, p1.activeSheetDiff.modifiedRows); // Laptop 30000->35000
        Assert.assertEquals(1, p1.activeSheetDiff.addedRows);    // Dock 4500
        Assert.assertEquals(0, p1.activeSheetDiff.removedRows);
        Assert.assertEquals(3, p1.activeSheetDiff.unchangedRows); // Header, Monitor, Keyboard

        // Phase 2: on-demand request for added sheet "Forecast2027"
        FileDiffService.DiffResponse p2 = svc.diff(meta("1", "budget.xlsx", xlsx1), meta("2", "budget.xlsx", xlsx2), "Forecast2027", ALL_ENABLED);
        Assert.assertEquals("Forecast2027", p2.activeSheetDiff.sheetName);
        Assert.assertEquals(XlsxStreamingDiffExtractor.SheetStatus.ADDED, p2.activeSheetDiff.status);
        Assert.assertEquals(1, p2.activeSheetDiff.addedRows);
    }

    @Test
    public void testCsvAndXlsxCrossFormatPairing() throws Exception {
        Path csvPath = tmp.newFile("list_v1.csv").toPath();
        Files.write(csvPath, "Item,Price\r\n\"Apple, Red\",100\r\nBanana,50\r\n".getBytes(Charset.forName("MS950")));

        Path xlsxPath = tmp.newFile("list_v2.xlsx").toPath();
        try (XSSFWorkbook wb = new XSSFWorkbook(); OutputStream os = Files.newOutputStream(xlsxPath)) {
            Sheet s = wb.createSheet("Products");
            addRow(s, 0, "Item", "Price");
            addRow(s, 1, "Apple, Red", "120");
            addRow(s, 2, "Banana", "50");
            wb.write(os);
        }

        FileDiffService svc = new FileDiffService();
        FileDiffService.DiffResponse r = svc.diff(meta("1", "list.csv", csvPath), meta("2", "list.xlsx", xlsxPath), null, ALL_ENABLED);
        Assert.assertEquals(FileDiffService.DiffStatus.OK, r.status);
        Assert.assertEquals("excel", r.category);
        Assert.assertEquals(1, r.excelSheets.size());
        Assert.assertEquals("Products", r.activeSheetDiff.sheetName);
        Assert.assertEquals(1, r.activeSheetDiff.modifiedRows);
        Assert.assertEquals(2, r.activeSheetDiff.unchangedRows);
    }

    @Test
    public void testFastPathIdenticalIncompatibleUnsupportedLimitsAndSemaphoreBusy() throws Exception {
        Path txt1 = tmp.newFile("a.txt").toPath();
        Path txt2 = tmp.newFile("b.txt").toPath();
        Files.writeString(txt1, "Same content", StandardCharsets.UTF_8);
        Files.writeString(txt2, "Same content", StandardCharsets.UTF_8);

        Path pdf = tmp.newFile("c.pdf").toPath();
        writeSimplePdf(pdf, List.of("PDF text"), false);

        Path legacyDoc = tmp.newFile("old.doc").toPath();
        Files.writeString(legacyDoc, "legacy", StandardCharsets.UTF_8);

        FileDiffService svc = new FileDiffService();
        // SHA-256 identical fast path
        FileDiffService.DiffResponse same = svc.diff(meta("1", "a.txt", txt1), meta("2", "a.txt", txt2), null, ALL_ENABLED);
        Assert.assertEquals(FileDiffService.DiffStatus.IDENTICAL, same.status);

        // Cross-category mismatch (.txt vs .pdf)
        FileDiffService.DiffResponse incompat = svc.diff(meta("1", "a.txt", txt1), meta("3", "a.pdf", pdf), null, ALL_ENABLED);
        Assert.assertEquals(FileDiffService.DiffStatus.INCOMPATIBLE, incompat.status);

        // Legacy unsupported (.doc)
        FileDiffService.DiffResponse unsup = svc.diff(meta("1", "old.doc", legacyDoc), meta("2", "old.doc", legacyDoc), null, ALL_ENABLED);
        Assert.assertEquals(FileDiffService.DiffStatus.UNSUPPORTED, unsup.status);

        // Category disabled throws DiffFormatDisabledException
        ConfigUtil.FileDiffConfig noText = new ConfigUtil.FileDiffConfig(true, Set.of("word", "excel", "pdf"));
        try {
            svc.diff(meta("1", "a.txt", txt1), meta("2", "a.txt", txt2), null, noText);
            Assert.fail("Expected DiffFormatDisabledException");
        } catch (FileDiffService.DiffFormatDisabledException expected) {
            Assert.assertEquals("text", expected.category);
        }

        // Size limit guardrail
        FileDiffService tinyLimitSvc = new FileDiffService(new Semaphore(2), 1000, 5, 5);
        try {
            tinyLimitSvc.diff(meta("1", "a.txt", txt1), meta("2", "a.txt", txt2), null, ALL_ENABLED);
            Assert.fail("Expected FileTooLargeException");
        } catch (FileDiffService.FileTooLargeException expected) {
            Assert.assertEquals(5L, expected.maxBytes);
        }

        // Concurrency Semaphore busy guardrail
        Semaphore exhausted = new Semaphore(0);
        FileDiffService busySvc = new FileDiffService(exhausted, 50, 50_000_000, 10_000_000);
        try {
            busySvc.diff(meta("1", "a.txt", txt1), meta("2", "a.txt", txt2), null, ALL_ENABLED);
            Assert.fail("Expected DiffBusyException");
        } catch (FileDiffService.DiffBusyException expected) {
            Assert.assertTrue(expected.getMessage().contains("busy"));
        }
    }

    private static FileDiffService.FileVersionInput meta(String id, String name, Path path) throws Exception {
        return new FileDiffService.FileVersionInput(id, name, "application/octet-stream", 1, null, Files.size(path), 1000L, path, null);
    }

    private static void addRow(Sheet sheet, int rowIdx, String... vals) {
        Row r = sheet.createRow(rowIdx);
        for (int i = 0; i < vals.length; i++) {
            r.createCell(i).setCellValue(vals[i]);
        }
    }

    private static void writeSimplePdf(Path path, List<String> pages, boolean encrypt) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            for (String text : pages) {
                PDPage page = new PDPage();
                doc.addPage(page);
                if (text != null && !text.isEmpty()) {
                    try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                        cs.beginText();
                        cs.setFont(PDType1Font.HELVETICA, 12);
                        cs.newLineAtOffset(50, 700);
                        cs.showText(text);
                        cs.endText();
                    }
                }
            }
            if (encrypt) {
                AccessPermission ap = new AccessPermission();
                StandardProtectionPolicy spp = new StandardProtectionPolicy("owner123", "user123", ap);
                spp.setEncryptionKeyLength(128);
                doc.protect(spp);
            }
            doc.save(path.toFile());
        }
    }
}

package com.sismics.docs.core.util.format;

import com.google.common.io.Closer;
import com.sismics.docs.core.util.indexing.PreviewRebuildService;
import com.sismics.util.mime.MimeType;
import com.sismics.util.mime.MimeTypeUtil;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.poi.hslf.usermodel.HSLFSlide;
import org.apache.poi.hslf.usermodel.HSLFSlideShow;
import org.apache.poi.hslf.usermodel.HSLFTextBox;
import org.apache.poi.hssf.usermodel.HSSFRow;
import org.apache.poi.hssf.usermodel.HSSFSheet;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.Assert;
import org.junit.Test;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

/**
 * Unit tests for pure-Java legacy Office (.doc / .xls / .ppt) local FormatHandlers,
 * MIME type resolution, and PreviewRebuildService category matching.
 */
public class LegacyOfficeFormatHandlerTest {

    @Test
    public void testMimeTypesAndHandlerDiscoveryAndRebuildMatching() throws Exception {
        Path dummy = Files.createTempFile("legacy-mime-", ".tmp");
        try {
            Assert.assertEquals(MimeType.OFFICE_DOCUMENT_LEGACY, MimeTypeUtil.guessMimeType(dummy, "QRS827.doc"));
            Assert.assertEquals(MimeType.OFFICE_SHEET_LEGACY, MimeTypeUtil.guessMimeType(dummy, "Report.xls"));
            Assert.assertEquals(MimeType.OFFICE_PRESENTATION_LEGACY, MimeTypeUtil.guessMimeType(dummy, "Slides.ppt"));
        } finally {
            Files.deleteIfExists(dummy);
        }

        Assert.assertTrue(FormatHandlerUtil.find(MimeType.OFFICE_DOCUMENT_LEGACY) instanceof DocFormatHandler);
        Assert.assertTrue(FormatHandlerUtil.find(MimeType.OFFICE_SHEET_LEGACY) instanceof XlsxFormatHandler);
        Assert.assertTrue(FormatHandlerUtil.find(MimeType.OFFICE_PRESENTATION_LEGACY) instanceof PptFormatHandler);

        Assert.assertTrue(PreviewRebuildService.matchesMimeType(MimeType.OFFICE_DOCUMENT_LEGACY, Set.of("docx")));
        Assert.assertTrue(PreviewRebuildService.matchesMimeType(MimeType.OFFICE_SHEET_LEGACY, Set.of("xlsx")));
        Assert.assertTrue(PreviewRebuildService.matchesMimeType(MimeType.OFFICE_PRESENTATION_LEGACY, Set.of("pptx")));
    }

    @Test
    public void testLegacyXlsExtractionAndPdfConversion() throws Exception {
        Path xlsPath = Files.createTempFile("legacy-test-", ".xls");
        try {
            try (HSSFWorkbook wb = new HSSFWorkbook();
                 OutputStream os = Files.newOutputStream(xlsPath)) {
                HSSFSheet sheet = wb.createSheet("首件檢查");
                HSSFRow r0 = sheet.createRow(0);
                r0.createCell(0).setCellValue("項目");
                r0.createCell(1).setCellValue("結果");
                HSSFRow r1 = sheet.createRow(1);
                r1.createCell(0).setCellValue("QRS827 檢查表");
                r1.createCell(1).setCellValue("PASS");
                wb.write(os);
            }

            XlsxFormatHandler handler = new XlsxFormatHandler();
            String extracted = handler.extractContent("chi_tra", xlsPath);
            Assert.assertTrue("Expected extracted XLS text, got: " + extracted,
                    extracted.contains("QRS827 檢查表") && extracted.contains("PASS"));

            ByteArrayOutputStream pdfOut = new ByteArrayOutputStream();
            try (HSSFWorkbook wb = new HSSFWorkbook(Files.newInputStream(xlsPath))) {
                XlsxFormatHandler.convertToPdf(wb, pdfOut);
            }
            byte[] pdfBytes = pdfOut.toByteArray();
            Assert.assertTrue("Generated PDF should be non-empty", pdfBytes.length > 500);
            Assert.assertEquals("%PDF-", new String(pdfBytes, 0, 5));
        } finally {
            Files.deleteIfExists(xlsPath);
        }
    }

    @Test
    public void testLegacyPptExtractionThumbnailAndPdfAppend() throws Exception {
        Path pptPath = Files.createTempFile("legacy-test-", ".ppt");
        try {
            try (HSLFSlideShow ppt = new HSLFSlideShow();
                 OutputStream os = Files.newOutputStream(pptPath)) {
                HSLFSlide slide = ppt.createSlide();
                HSLFTextBox box = slide.createTextBox();
                box.setAnchor(new Rectangle(40, 40, 500, 120));
                box.setText("FormosaBearV Legacy PPT 測試");
                ppt.write(os);
            }

            PptFormatHandler handler = new PptFormatHandler();
            String text = handler.extractContent("chi_tra", pptPath);
            Assert.assertTrue("Expected PPT text, got: " + text, text.contains("FormosaBearV Legacy PPT"));

            BufferedImage thumb = handler.generateThumbnail(pptPath);
            Assert.assertNotNull(thumb);
            Assert.assertTrue(thumb.getWidth() > 0 && thumb.getHeight() > 0);

            try (PDDocument doc = new PDDocument();
                 Closer closer = Closer.create()) {
                handler.appendToPdf(pptPath, doc, false, 0, MemoryUsageSetting.setupMainMemoryOnly(), closer);
                Assert.assertEquals(1, doc.getNumberOfPages());
            }
        } finally {
            Files.deleteIfExists(pptPath);
        }
    }

    @Test
    public void testDocControlCharCleaningAndRenamedDocxFallback() throws Exception {
        Assert.assertEquals("Hello\nWorld", DocFormatHandler.cleanWordControlChars("Hello\u0007World"));
        Assert.assertEquals("Page 1", DocFormatHandler.cleanWordControlChars("Page \u0013 PAGE \u00141\u0015"));

        // Verify DocFormatHandler gracefully handles an OOXML .docx renamed with .doc extension
        Path renamedDoc = Files.createTempFile("renamed-ooxml-", ".doc");
        try {
            try (XWPFDocument xwpf = new XWPFDocument();
                 OutputStream os = Files.newOutputStream(renamedDoc)) {
                xwpf.createParagraph().createRun().setText("Renamed OOXML QMS Record QRS832");
                xwpf.write(os);
            }
            DocFormatHandler handler = new DocFormatHandler();
            // Direct XWPF conversion through DocFormatHandler fallback
            String text = handler.extractContent("eng", renamedDoc);
            Assert.assertTrue(text.contains("QRS832"));
        } finally {
            Files.deleteIfExists(renamedDoc);
        }
    }
}

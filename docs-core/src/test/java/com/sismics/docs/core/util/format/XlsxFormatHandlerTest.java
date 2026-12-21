package com.sismics.docs.core.util.format;

import com.sismics.util.mime.MimeType;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.Assert;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

public class XlsxFormatHandlerTest {
    @Test
    public void testAcceptAndConvertXlsxToPdfAndExtractContent() throws Exception {
        XlsxFormatHandler handler = new XlsxFormatHandler();
        Assert.assertTrue(handler.accept(MimeType.OFFICE_SHEET));
        Assert.assertFalse(handler.accept("application/vnd.ms-excel"));
        Assert.assertFalse(handler.accept("application/msword"));

        Path tempXlsx = Files.createTempFile("vbear-test-", ".xlsx");
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet s1 = wb.createSheet("財務報表");
            Row r0 = s1.createRow(0);
            r0.createCell(0).setCellValue("項目");
            r0.createCell(1).setCellValue("金額");
            r0.createCell(2).setCellValue("備註");

            Row r1 = s1.createRow(1);
            r1.createCell(0).setCellValue("伺服器費用");
            r1.createCell(1).setCellValue(12000);
            r1.createCell(2).setCellValue("年度續約");

            Row r2 = s1.createRow(2);
            r2.createCell(0).setCellValue("合計");
            r2.createCell(1).setCellFormula("SUM(B2:B2)");
            s1.addMergedRegion(new CellRangeAddress(2, 2, 1, 2));

            Sheet s2 = wb.createSheet("Sheet2");
            Row s2r0 = s2.createRow(0);
            s2r0.createCell(0).setCellValue("Japanese 日本語テスト");

            try (var out = Files.newOutputStream(tempXlsx)) {
                wb.write(out);
            }

            // 1. Extract content
            String content = handler.extractContent("chi_tra", tempXlsx);
            Assert.assertTrue(content.contains("財務報表"));
            Assert.assertTrue(content.contains("伺服器費用"));
            Assert.assertTrue(content.contains("12000"));
            Assert.assertTrue(content.contains("日本語テスト"));

            // 2. Convert to PDF and inspect extracted PDF text
            ByteArrayOutputStream pdfBytes = new ByteArrayOutputStream();
            XlsxFormatHandler.convertToPdf(wb, pdfBytes);
            Assert.assertTrue(pdfBytes.size() > 1000);
            try (PDDocument pdf = PDDocument.load(pdfBytes.toByteArray())) {
                Assert.assertEquals(2, pdf.getNumberOfPages());
                String pdfText = new PDFTextStripper().getText(pdf);
                Assert.assertTrue(pdfText.contains("財務報表"));
                Assert.assertTrue(pdfText.contains("伺服器費用"));
                Assert.assertTrue(pdfText.contains("12000"));
                Assert.assertTrue(pdfText.contains("日本語テスト"));
            }
        } finally {
            Files.deleteIfExists(tempXlsx);
        }
    }
}

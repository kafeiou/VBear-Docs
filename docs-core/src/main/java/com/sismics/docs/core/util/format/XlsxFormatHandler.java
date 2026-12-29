package com.sismics.docs.core.util.format;

import com.google.common.io.Closer;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.sismics.docs.core.model.context.AppContext;
import com.sismics.docs.core.util.PdfUtil;
import com.sismics.util.mime.MimeType;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.poi.hssf.util.HSSFColor;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Format handler for Excel (.xlsx and legacy .xls) files.
 * Converts sheets to landscape A4 PDF tables using Apache POI, OpenPDF, and the bundled Pan-CJK font.
 */
public class XlsxFormatHandler implements FormatHandler {
    private static final Logger log = LoggerFactory.getLogger(XlsxFormatHandler.class);

    private static final int MAX_SHEETS = 20;
    private static final int MAX_COLS_PER_SHEET = 26;
    private static final int MAX_ROWS_PER_SHEET = 500;
    private static final int MAX_EXTRACT_CHARS = 512 * 1024;

    private Path temporaryPdfFile;

    @Override
    public boolean accept(String mimeType) {
        return MimeType.OFFICE_SHEET.equals(mimeType)
                || MimeType.OFFICE_SHEET_LEGACY.equals(mimeType);
    }

    @Override
    public BufferedImage generateThumbnail(Path file) throws Exception {
        return new PdfFormatHandler().generateThumbnail(getGeneratedPdf(file));
    }

    @Override
    public String extractContent(String language, Path file) throws Exception {
        StringBuilder sb = new StringBuilder();
        DataFormatter formatter = new DataFormatter();
        try (InputStream is = Files.newInputStream(file);
             Workbook wb = WorkbookFactory.create(is)) {
            FormulaEvaluator evaluator = createSafeEvaluator(wb);
            int sheetCount = Math.min(wb.getNumberOfSheets(), MAX_SHEETS);
            for (int s = 0; s < sheetCount && sb.length() < MAX_EXTRACT_CHARS; s++) {
                Sheet sheet = wb.getSheetAt(s);
                if (sheet == null) {
                    continue;
                }
                sb.append(sheet.getSheetName()).append('\n');
                int firstRow = sheet.getFirstRowNum();
                int lastRow = sheet.getLastRowNum();
                for (int r = firstRow; r <= lastRow && sb.length() < MAX_EXTRACT_CHARS; r++) {
                    Row row = sheet.getRow(r);
                    if (row == null) {
                        continue;
                    }
                    short lastCell = row.getLastCellNum();
                    if (lastCell <= 0) {
                        continue;
                    }
                    boolean hasContent = false;
                    int maxCol = Math.min(lastCell, MAX_COLS_PER_SHEET);
                    for (int c = 0; c < maxCol; c++) {
                        Cell cell = row.getCell(c, Row.MissingCellPolicy.RETURN_BLANK_AS_NULL);
                        String val = formatCellValue(cell, formatter, evaluator);
                        if (!val.isEmpty()) {
                            if (hasContent) {
                                sb.append('\t');
                            }
                            sb.append(val);
                            hasContent = true;
                        }
                    }
                    if (hasContent) {
                        sb.append('\n');
                    }
                }
                sb.append('\n');
            }
        }
        if (sb.length() > MAX_EXTRACT_CHARS) {
            return sb.substring(0, MAX_EXTRACT_CHARS);
        }
        return sb.toString().trim();
    }

    @Override
    public void appendToPdf(Path file, PDDocument doc, boolean fitImageToPage, int margin, MemoryUsageSetting memUsageSettings, Closer closer) throws Exception {
        new PdfFormatHandler().appendToPdf(getGeneratedPdf(file), doc, fitImageToPage, margin, memUsageSettings, closer);
    }

    private Path getGeneratedPdf(Path file) throws Exception {
        if (temporaryPdfFile == null) {
            temporaryPdfFile = AppContext.getInstance().getFileService().createTemporaryFile();
            try (InputStream is = Files.newInputStream(file);
                 OutputStream os = Files.newOutputStream(temporaryPdfFile);
                 Workbook wb = WorkbookFactory.create(is)) {
                convertToPdf(wb, os);
            }
        }
        return temporaryPdfFile;
    }

    /**
     * Converts a Workbook (.xlsx or .xls) into a landscape A4 PDF using OpenPDF and the bundled Pan-CJK font.
     */
    public static void convertToPdf(Workbook wb, OutputStream outputStream) throws Exception {
        Document pdfDoc = new Document(PageSize.A4.rotate(), 24, 24, 28, 28);
        PdfWriter.getInstance(pdfDoc, outputStream);
        pdfDoc.open();

        Font titleFont = PdfUtil.getFontProvider().getFont(
                PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, 12f, Font.BOLD, new Color(15, 23, 42));
        Font headerFont = PdfUtil.getFontProvider().getFont(
                PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, 8.5f, Font.BOLD, new Color(15, 23, 42));
        Font cellFont = PdfUtil.getFontProvider().getFont(
                PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, 8f, Font.NORMAL, new Color(30, 41, 59));
        Font noteFont = PdfUtil.getFontProvider().getFont(
                PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, 7.5f, Font.ITALIC, new Color(100, 116, 139));

        DataFormatter formatter = new DataFormatter();
        FormulaEvaluator evaluator = createSafeEvaluator(wb);

        int totalSheets = wb.getNumberOfSheets();
        int sheetsToRender = Math.min(totalSheets, MAX_SHEETS);

        if (sheetsToRender == 0) {
            pdfDoc.add(new Paragraph("(Empty workbook)", noteFont));
            pdfDoc.close();
            return;
        }

        for (int s = 0; s < sheetsToRender; s++) {
            Sheet sheet = wb.getSheetAt(s);
            if (sheet == null) {
                continue;
            }
            if (s > 0) {
                pdfDoc.newPage();
            }

            Paragraph sheetTitle = new Paragraph(sheet.getSheetName(), titleFont);
            sheetTitle.setSpacingAfter(8f);
            pdfDoc.add(sheetTitle);

            int firstRow = Math.max(0, sheet.getFirstRowNum());
            int lastRow = sheet.getLastRowNum();
            if (sheet.getPhysicalNumberOfRows() == 0 || lastRow < firstRow) {
                pdfDoc.add(new Paragraph("(Empty sheet)", noteFont));
                continue;
            }

            int maxRowToRender = Math.min(lastRow, firstRow + MAX_ROWS_PER_SHEET - 1);
            int numCols = detectColumnCount(sheet, firstRow, maxRowToRender);
            if (numCols <= 0) {
                pdfDoc.add(new Paragraph("(Empty sheet)", noteFont));
                continue;
            }

            PdfPTable table = new PdfPTable(numCols);
            table.setWidthPercentage(100f);
            table.setSpacingBefore(2f);
            table.setSpacingAfter(6f);

            List<CellRangeAddress> mergedRegions = sheet.getMergedRegions();
            boolean firstRenderedRow = true;

            for (int r = firstRow; r <= maxRowToRender; r++) {
                Row row = sheet.getRow(r);
                if (row == null) {
                    continue;
                }
                if (firstRenderedRow && maxRowToRender > firstRow) {
                    table.setHeaderRows(1);
                }

                for (int c = 0; c < numCols; c++) {
                    CellRangeAddress region = findMergedRegion(mergedRegions, r, c);
                    if (region != null && (region.getFirstRow() != r || region.getFirstColumn() != c)) {
                        continue;
                    }

                    Cell cell = row.getCell(c, Row.MissingCellPolicy.RETURN_BLANK_AS_NULL);
                    String text = formatCellValue(cell, formatter, evaluator);
                    Font useFont = firstRenderedRow ? headerFont : cellFont;
                    PdfPCell pdfCell = new PdfPCell(new Phrase(text, useFont));
                    pdfCell.setPadding(4f);
                    pdfCell.setBorderColor(new Color(203, 213, 225));
                    pdfCell.setVerticalAlignment(Element.ALIGN_MIDDLE);

                    Color bg = extractFillColor(cell);
                    if (bg != null) {
                        pdfCell.setBackgroundColor(bg);
                    } else if (firstRenderedRow) {
                        pdfCell.setBackgroundColor(new Color(241, 245, 249));
                    }

                    if (region != null) {
                        int colspan = Math.min(region.getLastColumn(), numCols - 1) - c + 1;
                        int rowspan = Math.min(region.getLastRow(), maxRowToRender) - r + 1;
                        if (colspan > 1) {
                            pdfCell.setColspan(colspan);
                        }
                        if (rowspan > 1) {
                            pdfCell.setRowspan(rowspan);
                        }
                    }

                    table.addCell(pdfCell);
                }
                firstRenderedRow = false;
            }

            table.completeRow();
            pdfDoc.add(table);

            if (lastRow > maxRowToRender) {
                pdfDoc.add(new Paragraph("... (" + (lastRow - maxRowToRender) + " more row(s) omitted in preview)", noteFont));
            }
        }

        if (totalSheets > sheetsToRender) {
            pdfDoc.add(new Paragraph("... (" + (totalSheets - sheetsToRender) + " more sheet(s) omitted in preview)", noteFont));
        }

        pdfDoc.close();
    }

    private static int detectColumnCount(Sheet sheet, int firstRow, int lastRow) {
        int maxCol = 0;
        for (int r = firstRow; r <= lastRow; r++) {
            Row row = sheet.getRow(r);
            if (row != null && row.getLastCellNum() > maxCol) {
                maxCol = row.getLastCellNum();
            }
        }
        return Math.min(maxCol, MAX_COLS_PER_SHEET);
    }

    private static CellRangeAddress findMergedRegion(List<CellRangeAddress> regions, int row, int col) {
        if (regions == null || regions.isEmpty()) {
            return null;
        }
        for (CellRangeAddress region : regions) {
            if (region.isInRange(row, col)) {
                return region;
            }
        }
        return null;
    }

    private static FormulaEvaluator createSafeEvaluator(Workbook wb) {
        try {
            return wb.getCreationHelper().createFormulaEvaluator();
        } catch (Exception e) {
            log.warn("Unable to create Excel formula evaluator", e);
            return null;
        }
    }

    private static String formatCellValue(Cell cell, DataFormatter formatter, FormulaEvaluator evaluator) {
        if (cell == null) {
            return "";
        }
        try {
            String value = evaluator != null
                    ? formatter.formatCellValue(cell, evaluator)
                    : formatter.formatCellValue(cell);
            return value == null ? "" : value.trim();
        } catch (Exception e) {
            try {
                return formatter.formatCellValue(cell).trim();
            } catch (Exception ignored) {
                return "";
            }
        }
    }

    private static Color extractFillColor(Cell cell) {
        if (cell == null) {
            return null;
        }
        try {
            CellStyle style = cell.getCellStyle();
            if (style == null || style.getFillPattern() == null
                    || style.getFillPattern().getCode() == 0) {
                return null;
            }
            if (style.getFillForegroundColorColor() instanceof XSSFColor xc) {
                byte[] rgb = xc.getRGB();
                if (rgb != null && rgb.length == 3) {
                    int r = rgb[0] & 0xFF;
                    int g = rgb[1] & 0xFF;
                    int b = rgb[2] & 0xFF;
                    if (r == 0 && g == 0 && b == 0) {
                        return null;
                    }
                    return new Color(r, g, b);
                }
            } else if (style.getFillForegroundColorColor() instanceof HSSFColor hc) {
                short[] triplet = hc.getTriplet();
                if (triplet != null && triplet.length == 3) {
                    int r = triplet[0] & 0xFF;
                    int g = triplet[1] & 0xFF;
                    int b = triplet[2] & 0xFF;
                    if ((r == 0 && g == 0 && b == 0) || (r == 255 && g == 255 && b == 255)) {
                        return null;
                    }
                    return new Color(r, g, b);
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }
}

package com.sismics.docs.core.util.format;

import com.google.common.io.Closer;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.Image;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.sismics.docs.core.util.PdfUtil;
import com.sismics.util.mime.MimeType;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.extractor.WordExtractor;
import org.apache.poi.hwpf.usermodel.CharacterRun;
import org.apache.poi.hwpf.usermodel.Picture;
import org.apache.poi.hwpf.usermodel.Range;
import org.apache.poi.hwpf.usermodel.Table;
import org.apache.poi.hwpf.usermodel.TableCell;
import org.apache.poi.hwpf.usermodel.TableRow;
import org.apache.poi.poifs.filesystem.OfficeXmlFileException;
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
 * Pure-Java local format handler for legacy binary Microsoft Word (.doc / application/msword) files.
 * Provides full-text extraction, thumbnail generation, and OpenPDF fallback rendering with bundled Pan-CJK font.
 * When OnlyOffice is enabled, {@link PdfUtil} prefers OnlyOffice high-fidelity PDF conversion and falls back here.
 */
public class DocFormatHandler implements FormatHandler {
    private static final Logger log = LoggerFactory.getLogger(DocFormatHandler.class);
    private static final int MAX_EXTRACT_CHARS = 512 * 1024;
    private static final int MAX_PARAGRAPHS = 5000;
    private static final int MAX_TABLE_COLS = 30;

    @Override
    public boolean accept(String mimeType) {
        return MimeType.OFFICE_DOCUMENT_LEGACY.equals(mimeType);
    }

    @Override
    public BufferedImage generateThumbnail(Path file) throws Exception {
        Path tmpPdf = Files.createTempFile("vbear_doc_thumb_", ".pdf");
        try {
            renderFileToPdf(file, tmpPdf);
            return new PdfFormatHandler().generateThumbnail(tmpPdf);
        } finally {
            Files.deleteIfExists(tmpPdf);
        }
    }

    @Override
    public String extractContent(String language, Path file) throws Exception {
        if (isZipArchive(file)) {
            // Some enterprise .doc files are actually OOXML (.docx) renamed to .doc
            return extractRenamedDocxText(file);
        }
        try (InputStream is = Files.newInputStream(file);
             HWPFDocument doc = new HWPFDocument(is);
             WordExtractor extractor = new WordExtractor(doc)) {
            String text = extractor.getText();
            if (text == null) {
                return "";
            }
            String cleaned = cleanWordControlChars(text).trim();
            return cleaned.length() > MAX_EXTRACT_CHARS ? cleaned.substring(0, MAX_EXTRACT_CHARS) : cleaned;
        } catch (OfficeXmlFileException e) {
            return extractRenamedDocxText(file);
        }
    }

    @Override
    public void appendToPdf(Path file, PDDocument doc, boolean fitImageToPage, int margin, MemoryUsageSetting memUsageSettings, Closer closer) throws Exception {
        Path tmpPdf = Files.createTempFile("vbear_doc_pdf_", ".pdf");
        try {
            renderFileToPdf(file, tmpPdf);
        } catch (Exception e) {
            Files.deleteIfExists(tmpPdf);
            throw e;
        }
        // Register deletion BEFORE PdfFormatHandler registers PDDocument so Closer (LIFO) closes PDDocument first
        closer.register(() -> Files.deleteIfExists(tmpPdf));
        new PdfFormatHandler().appendToPdf(tmpPdf, doc, fitImageToPage, margin, memUsageSettings, closer);
    }

    private static void renderFileToPdf(Path source, Path targetPdf) throws Exception {
        if (isZipArchive(source)) {
            convertRenamedDocxToPdf(source, targetPdf);
            return;
        }
        try (InputStream is = Files.newInputStream(source)) {
            HWPFDocument hwpf;
            try {
                hwpf = new HWPFDocument(is);
            } catch (OfficeXmlFileException e) {
                convertRenamedDocxToPdf(source, targetPdf);
                return;
            }
            try (HWPFDocument doc = hwpf;
                 OutputStream os = Files.newOutputStream(targetPdf)) {
                convertToPdf(doc, os);
            }
        }
    }

    private static String extractRenamedDocxText(Path source) throws Exception {
        try (InputStream docxIn = Files.newInputStream(source);
             org.apache.poi.xwpf.usermodel.XWPFDocument xwpf = new org.apache.poi.xwpf.usermodel.XWPFDocument(docxIn);
             org.apache.poi.xwpf.extractor.XWPFWordExtractor extractor = new org.apache.poi.xwpf.extractor.XWPFWordExtractor(xwpf)) {
            String text = extractor.getText();
            if (text == null) {
                return "";
            }
            String trimmed = text.trim();
            return trimmed.length() > MAX_EXTRACT_CHARS ? trimmed.substring(0, MAX_EXTRACT_CHARS) : trimmed;
        }
    }

    private static void convertRenamedDocxToPdf(Path source, Path targetPdf) throws Exception {
        try (InputStream docxIn = Files.newInputStream(source);
             OutputStream out = Files.newOutputStream(targetPdf);
             org.apache.poi.xwpf.usermodel.XWPFDocument xwpf = new org.apache.poi.xwpf.usermodel.XWPFDocument(docxIn)) {
            DocxFormatHandler.convertToPdf(xwpf, out);
        }
    }

    static boolean isZipArchive(Path file) {
        try (InputStream is = Files.newInputStream(file)) {
            byte[] header = new byte[4];
            int n = is.read(header);
            return n == 4 && header[0] == 'P' && header[1] == 'K' && header[2] == 3 && header[3] == 4;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Converts an HWPFDocument (.doc) to an A4 PDF using OpenPDF and the bundled Pan-CJK font,
     * rendering paragraphs, tables, and embedded images cleanly.
     */
    public static void convertToPdf(HWPFDocument hwpf, OutputStream outputStream) throws Exception {
        Document pdfDoc = new Document(PageSize.A4, 36, 36, 40, 40);
        PdfWriter.getInstance(pdfDoc, outputStream);
        pdfDoc.open();

        Font bodyFont = PdfUtil.getFontProvider().getFont(
                PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, 10.5f, Font.NORMAL, new Color(30, 41, 59));
        Font boldFont = PdfUtil.getFontProvider().getFont(
                PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, 10.5f, Font.BOLD, new Color(15, 23, 42));
        Font headingFont = PdfUtil.getFontProvider().getFont(
                PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, 13.5f, Font.BOLD, new Color(15, 23, 42));
        Font tableFont = PdfUtil.getFontProvider().getFont(
                PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, 9f, Font.NORMAL, new Color(30, 41, 59));
        Font tableHeaderFont = PdfUtil.getFontProvider().getFont(
                PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, 9f, Font.BOLD, new Color(15, 23, 42));
        Font noteFont = PdfUtil.getFontProvider().getFont(
                PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, 8.5f, Font.ITALIC, new Color(100, 116, 139));

        Range range = hwpf.getRange();
        int numParagraphs = Math.min(range.numParagraphs(), MAX_PARAGRAPHS);
        boolean renderedAnything = false;

        int i = 0;
        while (i < numParagraphs) {
            org.apache.poi.hwpf.usermodel.Paragraph p = range.getParagraph(i);
            if (p.isInTable() && p.getTableLevel() == 1) {
                try {
                    Table table = range.getTable(p);
                    renderTable(table, pdfDoc, tableFont, tableHeaderFont);
                    renderedAnything = true;
                    // Advance past all paragraphs belonging to this table
                    int tableEndOffset = table.getEndOffset();
                    while (i < numParagraphs && range.getParagraph(i).getStartOffset() < tableEndOffset) {
                        i++;
                    }
                    continue;
                } catch (Exception e) {
                    log.debug("Fallback to paragraph rendering for malformed HWPF table at paragraph {}", i, e);
                }
            }

            String text = cleanWordControlChars(p.text()).trim();
            if (!text.isEmpty()) {
                Font useFont = selectParagraphFont(p, bodyFont, boldFont, headingFont);
                Paragraph pdfPara = new Paragraph(text, useFont);
                pdfPara.setLeading(useFont.getSize() * 1.4f);
                pdfPara.setSpacingAfter(4f);
                int just = p.getJustification();
                if (just == 1) {
                    pdfPara.setAlignment(Element.ALIGN_CENTER);
                } else if (just == 2) {
                    pdfPara.setAlignment(Element.ALIGN_RIGHT);
                }
                pdfDoc.add(pdfPara);
                renderedAnything = true;
            }
            i++;
        }

        // Render embedded pictures if present
        try {
            if (hwpf.getPicturesTable() != null) {
                List<Picture> pictures = hwpf.getPicturesTable().getAllPictures();
                for (Picture pic : pictures) {
                    byte[] raw = pic.getContent();
                    if (raw == null || raw.length == 0) {
                        continue;
                    }
                    try {
                        Image img = Image.getInstance(raw);
                        float maxW = pdfDoc.getPageSize().getWidth() - pdfDoc.leftMargin() - pdfDoc.rightMargin();
                        float maxH = (pdfDoc.getPageSize().getHeight() - pdfDoc.topMargin() - pdfDoc.bottomMargin()) * 0.65f;
                        if (img.getScaledWidth() > maxW || img.getScaledHeight() > maxH) {
                            img.scaleToFit(maxW, maxH);
                        }
                        img.setSpacingBefore(6f);
                        img.setSpacingAfter(6f);
                        pdfDoc.add(img);
                        renderedAnything = true;
                    } catch (Exception ignored) {
                        // Ignore unsupported WMF/EMF vector blobs gracefully
                    }
                }
            }
        } catch (Exception e) {
            log.debug("Unable to extract embedded pictures from .doc", e);
        }

        if (!renderedAnything) {
            pdfDoc.add(new Paragraph("(Empty document)", noteFont));
        }

        pdfDoc.close();
    }

    private static void renderTable(Table table, Document pdfDoc, Font cellFont, Font headerFont) throws Exception {
        int numRows = table.numRows();
        if (numRows <= 0) {
            return;
        }
        int maxCols = 0;
        for (int r = 0; r < numRows; r++) {
            maxCols = Math.max(maxCols, table.getRow(r).numCells());
        }
        maxCols = Math.min(maxCols, MAX_TABLE_COLS);
        if (maxCols <= 0) {
            return;
        }

        PdfPTable pdfTable = new PdfPTable(maxCols);
        pdfTable.setWidthPercentage(100f);
        pdfTable.setSpacingBefore(4f);
        pdfTable.setSpacingAfter(8f);

        for (int r = 0; r < numRows; r++) {
            TableRow row = table.getRow(r);
            int rowCells = Math.min(row.numCells(), maxCols);
            Font useFont = (r == 0 && numRows > 1) ? headerFont : cellFont;
            for (int c = 0; c < maxCols; c++) {
                String cellText = "";
                if (c < rowCells) {
                    TableCell cell = row.getCell(c);
                    cellText = cleanWordControlChars(cell.text()).trim();
                }
                PdfPCell pdfCell = new PdfPCell(new Phrase(cellText, useFont));
                pdfCell.setPadding(4f);
                pdfCell.setBorderColor(new Color(148, 163, 184));
                pdfCell.setVerticalAlignment(Element.ALIGN_MIDDLE);
                if (r == 0 && numRows > 1) {
                    pdfCell.setBackgroundColor(new Color(241, 245, 249));
                }
                pdfTable.addCell(pdfCell);
            }
        }
        pdfTable.completeRow();
        pdfDoc.add(pdfTable);
    }

    private static Font selectParagraphFont(org.apache.poi.hwpf.usermodel.Paragraph p,
                                            Font bodyFont, Font boldFont, Font headingFont) {
        if (p.numCharacterRuns() <= 0) {
            return bodyFont;
        }
        try {
            CharacterRun run = p.getCharacterRun(0);
            int halfPts = run.getFontSize(); // Word stores font size in half-points (e.g. 28 = 14pt)
            if (halfPts >= 28) {
                return headingFont;
            }
            if (run.isBold()) {
                return boldFont;
            }
        } catch (Exception ignored) {
        }
        return bodyFont;
    }

    /**
     * Strips Word 97-2003 binary control markers (table cell \u0007, field codes \u0013..\u0015, etc.).
     */
    static String cleanWordControlChars(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        boolean inFieldCode = false;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch == '\u0013') {
                inFieldCode = true;
                continue;
            }
            if (ch == '\u0014') {
                inFieldCode = false;
                continue;
            }
            if (ch == '\u0015') {
                inFieldCode = false;
                continue;
            }
            if (inFieldCode) {
                continue;
            }
            if (ch == '\u0007' || ch == '\u000B' || ch == '\r') {
                sb.append('\n');
            } else if (ch == '\n' || ch == '\t' || ch >= 0x20) {
                sb.append(ch);
            }
        }
        return sb.toString().replaceAll("\n{3,}", "\n\n");
    }
}

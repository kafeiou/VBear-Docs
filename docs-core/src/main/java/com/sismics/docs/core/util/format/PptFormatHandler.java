package com.sismics.docs.core.util.format;

import com.google.common.io.Closer;
import com.sismics.docs.core.util.PdfUtil;
import com.sismics.util.mime.MimeType;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.poi.common.usermodel.fonts.FontGroup;
import org.apache.poi.common.usermodel.fonts.FontInfo;
import org.apache.poi.hslf.usermodel.HSLFGroupShape;
import org.apache.poi.hslf.usermodel.HSLFShape;
import org.apache.poi.hslf.usermodel.HSLFSlide;
import org.apache.poi.hslf.usermodel.HSLFSlideShow;
import org.apache.poi.hslf.usermodel.HSLFTable;
import org.apache.poi.hslf.usermodel.HSLFTableCell;
import org.apache.poi.hslf.usermodel.HSLFTextParagraph;
import org.apache.poi.hslf.usermodel.HSLFTextRun;
import org.apache.poi.hslf.usermodel.HSLFTextShape;
import org.apache.poi.poifs.filesystem.OfficeXmlFileException;
import org.apache.poi.sl.draw.DrawFontManager;
import org.apache.poi.sl.draw.DrawFontManagerDefault;
import org.apache.poi.sl.draw.Drawable;
import org.apache.poi.sl.extractor.SlideShowExtractor;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Pure-Java local format handler for legacy binary PowerPoint (.ppt / application/vnd.ms-powerpoint) files.
 */
public class PptFormatHandler implements FormatHandler {
    private HSLFSlideShow slideShow;

    @Override
    public boolean accept(String mimeType) {
        return MimeType.OFFICE_PRESENTATION_LEGACY.equals(mimeType);
    }

    @Override
    public BufferedImage generateThumbnail(Path file) throws Exception {
        if (DocFormatHandler.isZipArchive(file)) {
            return new PptxFormatHandler().generateThumbnail(file);
        }
        try {
            HSLFSlideShow ppt = loadPptFile(file);
            if (!ppt.getSlides().isEmpty()) {
                return generateImageFromSlide(ppt, 0);
            }
            return null;
        } catch (OfficeXmlFileException e) {
            return new PptxFormatHandler().generateThumbnail(file);
        }
    }

    @Override
    public String extractContent(String language, Path file) throws Exception {
        if (DocFormatHandler.isZipArchive(file)) {
            return new PptxFormatHandler().extractContent(language, file);
        }
        try {
            HSLFSlideShow ppt = loadPptFile(file);
            return new SlideShowExtractor<>(ppt).getText();
        } catch (OfficeXmlFileException e) {
            return new PptxFormatHandler().extractContent(language, file);
        }
    }

    @Override
    public void appendToPdf(Path file, PDDocument doc, boolean fitImageToPage, int margin, MemoryUsageSetting memUsageSettings, Closer closer) throws Exception {
        if (DocFormatHandler.isZipArchive(file)) {
            new PptxFormatHandler().appendToPdf(file, doc, fitImageToPage, margin, memUsageSettings, closer);
            return;
        }
        HSLFSlideShow ppt;
        try {
            ppt = loadPptFile(file);
        } catch (OfficeXmlFileException e) {
            new PptxFormatHandler().appendToPdf(file, doc, fitImageToPage, margin, memUsageSettings, closer);
            return;
        }
        List<HSLFSlide> slides = ppt.getSlides();
        Dimension pgsize = ppt.getPageSize();
        for (int slideIndex = 0; slideIndex < slides.size(); slideIndex++) {
            PDPage page = new PDPage(new PDRectangle(pgsize.width, pgsize.height));
            try (PDPageContentStream contentStream = new PDPageContentStream(doc, page)) {
                BufferedImage bim = generateImageFromSlide(ppt, slideIndex);
                PDImageXObject pdImage = LosslessFactory.createFromImage(doc, bim);
                contentStream.drawImage(pdImage, 0, page.getMediaBox().getHeight() - pdImage.getHeight());
            }
            doc.addPage(page);
        }
    }

    private HSLFSlideShow loadPptFile(Path file) throws Exception {
        if (slideShow == null) {
            try (InputStream inputStream = Files.newInputStream(file)) {
                slideShow = new HSLFSlideShow(inputStream);
            }
        }
        return slideShow;
    }

    private BufferedImage generateImageFromSlide(HSLFSlideShow ppt, int slideIndex) {
        PdfUtil.registerFonts();
        HSLFSlide slide = ppt.getSlides().get(slideIndex);
        applyFallbackFontToShapes(slide.getShapes());

        Dimension pgsize = ppt.getPageSize();
        BufferedImage img = new BufferedImage(pgsize.width, pgsize.height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = img.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            graphics.setRenderingHint(Drawable.FONT_HANDLER, new CjkDrawFontManager());

            graphics.setPaint(Color.white);
            graphics.fill(new Rectangle2D.Float(0, 0, pgsize.width, pgsize.height));
            slide.draw(graphics);
        } finally {
            graphics.dispose();
        }
        return img;
    }

    private void applyFallbackFontToShapes(List<HSLFShape> shapes) {
        if (shapes == null) {
            return;
        }
        for (HSLFShape shape : shapes) {
            if (shape instanceof HSLFGroupShape) {
                applyFallbackFontToShapes(((HSLFGroupShape) shape).getShapes());
            } else if (shape instanceof HSLFTable) {
                HSLFTable table = (HSLFTable) shape;
                for (int r = 0; r < table.getNumberOfRows(); r++) {
                    for (int c = 0; c < table.getNumberOfColumns(); c++) {
                        HSLFTableCell cell = table.getCell(r, c);
                        if (cell != null) {
                            applyFallbackFontToParagraphs(cell.getTextParagraphs());
                        }
                    }
                }
            } else if (shape instanceof HSLFTextShape) {
                applyFallbackFontToParagraphs(((HSLFTextShape) shape).getTextParagraphs());
            }
        }
    }

    private void applyFallbackFontToParagraphs(List<HSLFTextParagraph> paragraphs) {
        if (paragraphs == null) {
            return;
        }
        for (HSLFTextParagraph paragraph : paragraphs) {
            for (HSLFTextRun run : paragraph.getTextRuns()) {
                String text = run.getRawText();
                if (text == null || text.isEmpty()) {
                    continue;
                }
                String family = run.getFontFamily();
                boolean needsFallback = true;
                if (family != null && !family.isEmpty()) {
                    Font testFont = new Font(family, Font.PLAIN, 12);
                    if (!"Dialog".equalsIgnoreCase(testFont.getFamily()) && testFont.canDisplayUpTo(text) == -1) {
                        needsFallback = false;
                    }
                }
                if (needsFallback) {
                    run.setFontFamily(PdfUtil.BUNDLED_CJK_FONT_FAMILY, FontGroup.LATIN);
                    run.setFontFamily(PdfUtil.BUNDLED_CJK_FONT_FAMILY, FontGroup.EAST_ASIAN);
                    run.setFontFamily(PdfUtil.BUNDLED_CJK_FONT_FAMILY, FontGroup.COMPLEX_SCRIPT);
                }
            }
        }
    }

    private static class CjkDrawFontManager extends DrawFontManagerDefault implements DrawFontManager {
        private static final FontInfo CJK_FONT_INFO = () -> PdfUtil.BUNDLED_CJK_FONT_FAMILY;

        @Override
        public FontInfo getFallbackFont(Graphics2D graphics, FontInfo fontInfo) {
            return CJK_FONT_INFO;
        }

        @Override
        public Font createAWTFont(Graphics2D graphics, FontInfo fontInfo, double fontSize, boolean bold, boolean italic) {
            int style = (bold ? Font.BOLD : 0) | (italic ? Font.ITALIC : 0);
            String typeface = fontInfo != null ? fontInfo.getTypeface() : PdfUtil.BUNDLED_CJK_FONT_FAMILY;
            Font font = new Font(typeface, style, 12);
            if ("Dialog".equalsIgnoreCase(font.getFamily())) {
                font = new Font(PdfUtil.BUNDLED_CJK_FONT_FAMILY, style, 12);
            }
            return font.deriveFont((float) fontSize);
        }
    }
}

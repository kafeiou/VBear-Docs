package com.sismics.docs.core.util.diff;

import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.odftoolkit.odfdom.doc.OdfTextDocument;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Zero-dependency text & document extractors for File Version Diff:
 * Word (.docx, .odt), Plain Text (UTF-8 BOM + MS950/Big5 fallback), and PDF (PDFBox embedded text only).
 */
public final class FileDiffExtractors {

    public static final long MAX_FILE_BYTES = 50L * 1024L * 1024L;       // 50 MB
    public static final long MAX_TEXT_FILE_BYTES = 10L * 1024L * 1024L;  // 10 MB
    public static final int MAX_WORD_SEGMENTS = 20_000;
    public static final int MAX_TEXT_LINES = 50_000;
    public static final int MAX_PDF_PAGES = 500;
    public static final String PDF_PAGE_MARKER_PREFIX = "@@PAGE:";
    public static final String PDF_PAGE_MARKER_SUFFIX = "@@";

    private static final byte[] OLE2_MAGIC = new byte[]{
            (byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1
    };

    private static final Set<String> WORD_EXTENSIONS = Set.of("docx", "odt");
    private static final Set<String> EXCEL_EXTENSIONS = Set.of("xlsx", "csv");
    private static final Set<String> PDF_EXTENSIONS = Set.of("pdf");
    private static final Set<String> TEXT_EXTENSIONS = Set.of(
            "txt", "md", "markdown", "json", "xml", "yaml", "yml", "log",
            "html", "htm", "ini", "conf", "cfg", "properties", "sql",
            "sh", "bash", "zsh", "bat", "cmd", "ps1",
            "js", "mjs", "cjs", "ts", "tsx", "jsx", "vue", "css", "scss", "less",
            "java", "kt", "kts", "groovy", "gradle", "py", "go", "rs",
            "c", "cpp", "cc", "cxx", "h", "hpp", "cs", "php", "rb", "swift", "dart",
            "toml", "env", "gitignore", "dockerignore", "dockerfile", "tsv"
    );

    private FileDiffExtractors() {
    }

    /**
     * Exception thrown when a document is password-protected / encrypted.
     */
    public static class PasswordProtectedException extends Exception {
        public PasswordProtectedException(String message) {
            super(message);
        }

        public PasswordProtectedException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Extraction result for line-oriented formats (Word, Plain Text, PDF).
     */
    public static final class ExtractedLines {
        public final List<String> lines;
        public final boolean truncated;
        public final int totalUnits;
        public final String detectedEncoding;
        public final boolean scannedPdfNoText;
        public final int totalPdfPages;

        public ExtractedLines(List<String> lines, boolean truncated, int totalUnits,
                              String detectedEncoding, boolean scannedPdfNoText, int totalPdfPages) {
            this.lines = lines;
            this.truncated = truncated;
            this.totalUnits = totalUnits;
            this.detectedEncoding = detectedEncoding;
            this.scannedPdfNoText = scannedPdfNoText;
            this.totalPdfPages = totalPdfPages;
        }
    }

    /**
     * Returns lowercase file extension (without dot), or empty string if none.
     */
    public static String getExtension(String fileName) {
        if (fileName == null || fileName.isEmpty()) {
            return "";
        }
        String trimmed = fileName.trim();
        int slash = Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'));
        String base = slash >= 0 ? trimmed.substring(slash + 1) : trimmed;
        if ("dockerfile".equalsIgnoreCase(base)) {
            return "dockerfile";
        }
        int dot = base.lastIndexOf('.');
        if (dot < 0 || dot == base.length() - 1) {
            return "";
        }
        return base.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /**
     * Classifies a filename into one of the four supported categories:
     * {@code word}, {@code excel}, {@code text}, {@code pdf}, or {@code null} if unsupported.
     * Note: {@code .csv} strictly belongs to {@code excel} (table diff), not {@code text}.
     */
    public static String classifyCategory(String fileName) {
        String ext = getExtension(fileName);
        if (WORD_EXTENSIONS.contains(ext)) {
            return "word";
        }
        if (EXCEL_EXTENSIONS.contains(ext)) {
            return "excel";
        }
        if (PDF_EXTENSIONS.contains(ext)) {
            return "pdf";
        }
        if (TEXT_EXTENSIONS.contains(ext)) {
            return "text";
        }
        return null;
    }

    /**
     * Checks whether the file header starts with the OLE2 magic signature (used by encrypted OOXML files).
     */
    public static boolean hasOle2Header(Path file) throws IOException {
        byte[] header = new byte[8];
        try (InputStream is = Files.newInputStream(file)) {
            int read = is.read(header);
            if (read < 8) {
                return false;
            }
        }
        for (int i = 0; i < 8; i++) {
            if (header[i] != OLE2_MAGIC[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * Decodes raw text bytes supporting UTF-8 BOM, UTF-16 BOM, strict UTF-8, and MS950/Big5 fallback.
     */
    public static DecodedText decodeTextBytes(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return new DecodedText("", "UTF-8");
        }
        // UTF-8 BOM
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            return new DecodedText(new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8), "UTF-8-BOM");
        }
        // UTF-16 BE / LE BOM
        if (bytes.length >= 2) {
            int b0 = bytes[0] & 0xFF;
            int b1 = bytes[1] & 0xFF;
            if (b0 == 0xFE && b1 == 0xFF) {
                return new DecodedText(new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE), "UTF-16BE");
            }
            if (b0 == 0xFF && b1 == 0xFE) {
                return new DecodedText(new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE), "UTF-16LE");
            }
        }
        // Strict UTF-8 validation
        CharsetDecoder utf8 = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            CharBuffer cb = utf8.decode(ByteBuffer.wrap(bytes));
            return new DecodedText(cb.toString(), "UTF-8");
        } catch (CharacterCodingException e) {
            // Fallback to MS950 (superset of Big5, common for Windows Taiwan CSV/TXT files)
            try {
                Charset ms950 = Charset.forName("MS950");
                return new DecodedText(new String(bytes, ms950), "MS950");
            } catch (Exception ignored) {
                return new DecodedText(new String(bytes, StandardCharsets.ISO_8859_1), "ISO-8859-1");
            }
        }
    }

    public static final class DecodedText {
        public final String text;
        public final String encoding;

        public DecodedText(String text, String encoding) {
            this.text = text;
            this.encoding = encoding;
        }
    }

    /**
     * Extracts plain-text lines with encoding detection (UTF-8 BOM / strict UTF-8 / MS950 fallback).
     */
    public static ExtractedLines extractPlainText(Path file) throws IOException {
        byte[] raw = Files.readAllBytes(file);
        DecodedText decoded = decodeTextBytes(raw);
        String normalized = decoded.text.replace("\r\n", "\n").replace("\r", "\n");
        if (normalized.isEmpty()) {
            return new ExtractedLines(List.of(), false, 0, decoded.encoding, false, 0);
        }
        String[] split = normalized.split("\n", -1);
        int total = split.length;
        boolean truncated = total > MAX_TEXT_LINES;
        int limit = Math.min(total, MAX_TEXT_LINES);
        List<String> lines = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            lines.add(split[i]);
        }
        return new ExtractedLines(lines, truncated, total, decoded.encoding, false, 0);
    }

    /**
     * Extracts paragraphs and table rows in exact document order from Word (.docx or .odt).
     */
    public static ExtractedLines extractWord(Path file, String ext) throws Exception {
        if ("docx".equalsIgnoreCase(ext)) {
            return extractDocx(file);
        }
        if ("odt".equalsIgnoreCase(ext)) {
            return extractOdt(file);
        }
        throw new IllegalArgumentException("Unsupported Word extension: " + ext);
    }

    private static ExtractedLines extractDocx(Path file) throws Exception {
        if (hasOle2Header(file)) {
            throw new PasswordProtectedException("DOCX file is password-protected or encrypted");
        }
        List<String> segments = new ArrayList<>();
        int totalUnits = 0;
        boolean truncated = false;

        try (InputStream is = Files.newInputStream(file);
             XWPFDocument doc = new XWPFDocument(is)) {
            for (IBodyElement elem : doc.getBodyElements()) {
                if (elem instanceof XWPFParagraph) {
                    String text = ((XWPFParagraph) elem).getText();
                    if (text != null) {
                        String[] parts = text.replace("\r\n", "\n").replace("\r", "\n").split("\n", -1);
                        for (String part : parts) {
                            String trimmedEnd = rtrim(part);
                            if (trimmedEnd.isEmpty()) {
                                continue;
                            }
                            totalUnits++;
                            if (segments.size() < MAX_WORD_SEGMENTS) {
                                segments.add(trimmedEnd);
                            } else {
                                truncated = true;
                            }
                        }
                    }
                } else if (elem instanceof XWPFTable) {
                    XWPFTable table = (XWPFTable) elem;
                    for (XWPFTableRow row : table.getRows()) {
                        String rowText = formatDocxTableRow(row);
                        if (rowText.isEmpty()) {
                            continue;
                        }
                        totalUnits++;
                        if (segments.size() < MAX_WORD_SEGMENTS) {
                            segments.add(rowText);
                        } else {
                            truncated = true;
                        }
                    }
                }
            }
        } catch (EncryptedDocumentException e) {
            throw new PasswordProtectedException("DOCX file is password-protected", e);
        }
        return new ExtractedLines(segments, truncated, totalUnits, "UTF-8", false, 0);
    }

    private static String formatDocxTableRow(XWPFTableRow row) {
        List<XWPFTableCell> cells = row.getTableCells();
        if (cells == null || cells.isEmpty()) {
            return "";
        }
        List<String> values = new ArrayList<>(cells.size());
        boolean anyNonEmpty = false;
        for (XWPFTableCell cell : cells) {
            String t = cell.getText();
            String cleaned = t == null ? "" : t.replace('\r', ' ').replace('\n', ' ').trim();
            if (!cleaned.isEmpty()) {
                anyNonEmpty = true;
            }
            values.add(cleaned);
        }
        if (!anyNonEmpty) {
            return "";
        }
        return "| " + String.join(" | ", values) + " |";
    }

    private static ExtractedLines extractOdt(Path file) throws Exception {
        List<String> segments = new ArrayList<>();
        int[] totalHolder = new int[]{ 0 };
        boolean[] truncHolder = new boolean[]{ false };

        try (InputStream is = Files.newInputStream(file);
             OdfTextDocument doc = OdfTextDocument.loadDocument(is)) {
            Node contentRoot = doc.getContentRoot();
            if (contentRoot != null) {
                walkOdtNodes(contentRoot, segments, totalHolder, truncHolder);
            }
        } catch (Exception e) {
            String msg = e.getMessage() != null ? e.getMessage().toLowerCase(Locale.ROOT) : "";
            if (msg.contains("encrypt") || msg.contains("password")) {
                throw new PasswordProtectedException("ODT file is password-protected", e);
            }
            throw e;
        }
        return new ExtractedLines(segments, truncHolder[0], totalHolder[0], "UTF-8", false, 0);
    }

    private static void walkOdtNodes(Node node, List<String> segments, int[] totalHolder, boolean[] truncHolder) {
        NodeList children = node.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child.getNodeType() != Node.ELEMENT_NODE) {
                continue;
            }
            String local = child.getLocalName() != null ? child.getLocalName() : child.getNodeName();
            if ("p".equals(local) || "h".equals(local)) {
                String text = rtrim(child.getTextContent() == null ? "" : child.getTextContent().replace("\r\n", "\n").replace("\r", "\n"));
                if (!text.isEmpty()) {
                    for (String part : text.split("\n", -1)) {
                        String p = rtrim(part);
                        if (p.isEmpty()) {
                            continue;
                        }
                        totalHolder[0]++;
                        if (segments.size() < MAX_WORD_SEGMENTS) {
                            segments.add(p);
                        } else {
                            truncHolder[0] = true;
                        }
                    }
                }
            } else if ("table".equals(local)) {
                extractOdtTable(child, segments, totalHolder, truncHolder);
            } else {
                walkOdtNodes(child, segments, totalHolder, truncHolder);
            }
        }
    }

    private static void extractOdtTable(Node tableNode, List<String> segments, int[] totalHolder, boolean[] truncHolder) {
        NodeList children = tableNode.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child.getNodeType() != Node.ELEMENT_NODE) {
                continue;
            }
            String local = child.getLocalName() != null ? child.getLocalName() : child.getNodeName();
            if ("table-row".equals(local)) {
                List<String> cells = new ArrayList<>();
                boolean anyNonEmpty = false;
                NodeList rowKids = child.getChildNodes();
                for (int c = 0; c < rowKids.getLength(); c++) {
                    Node cell = rowKids.item(c);
                    if (cell.getNodeType() != Node.ELEMENT_NODE) {
                        continue;
                    }
                    String cellName = cell.getLocalName() != null ? cell.getLocalName() : cell.getNodeName();
                    if ("table-cell".equals(cellName)) {
                        String text = cell.getTextContent();
                        String cleaned = text == null ? "" : text.replace('\r', ' ').replace('\n', ' ').trim();
                        if (!cleaned.isEmpty()) {
                            anyNonEmpty = true;
                        }
                        cells.add(cleaned);
                    }
                }
                if (anyNonEmpty) {
                    totalHolder[0]++;
                    if (segments.size() < MAX_WORD_SEGMENTS) {
                        segments.add("| " + String.join(" | ", cells) + " |");
                    } else {
                        truncHolder[0] = true;
                    }
                }
            } else if ("table-header-rows".equals(local) || "table-row-group".equals(local)) {
                extractOdtTable(child, segments, totalHolder, truncHolder);
            }
        }
    }

    /**
     * Extracts embedded text page by page from PDF using PDFBox (mixed memory 50 MB, NO live OCR).
     * Emits {@code @@PAGE:N@@} markers before each page and sets {@code scannedPdfNoText=true} when
     * no extractable text exists.
     */
    public static ExtractedLines extractPdf(Path file) throws Exception {
        List<String> lines = new ArrayList<>();
        int nonWhitespaceChars = 0;
        int totalPages;
        boolean truncated;

        try (PDDocument doc = PDDocument.load(file.toFile(), MemoryUsageSetting.setupMixed(MAX_FILE_BYTES))) {
            totalPages = doc.getNumberOfPages();
            truncated = totalPages > MAX_PDF_PAGES;
            int pagesToRead = Math.min(totalPages, MAX_PDF_PAGES);
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);

            for (int page = 1; page <= pagesToRead; page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String pageText = stripper.getText(doc);
                lines.add(PDF_PAGE_MARKER_PREFIX + page + PDF_PAGE_MARKER_SUFFIX);
                if (pageText != null) {
                    String normalized = pageText.replace("\r\n", "\n").replace("\r", "\n");
                    String[] pageLines = normalized.split("\n", -1);
                    for (String pl : pageLines) {
                        String trimmedEnd = rtrim(pl);
                        if (trimmedEnd.isEmpty()) {
                            continue;
                        }
                        for (int k = 0; k < trimmedEnd.length(); k++) {
                            if (!Character.isWhitespace(trimmedEnd.charAt(k))) {
                                nonWhitespaceChars++;
                            }
                        }
                        lines.add(trimmedEnd);
                    }
                }
            }
        } catch (InvalidPasswordException e) {
            throw new PasswordProtectedException("PDF file is password-protected", e);
        }

        boolean scannedNoText = totalPages > 0 && nonWhitespaceChars == 0;
        return new ExtractedLines(lines, truncated, totalPages, "UTF-8", scannedNoText, totalPages);
    }

    private static String rtrim(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        int end = s.length();
        while (end > 0 && Character.isWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(0, end);
    }
}

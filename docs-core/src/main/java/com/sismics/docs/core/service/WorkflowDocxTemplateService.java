package com.sismics.docs.core.service;

import com.google.common.base.Strings;
import com.sismics.docs.core.dao.GroupDao;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.dao.dto.DocumentDto;
import com.sismics.docs.core.dao.dto.RouteDto;
import com.sismics.docs.core.dao.dto.RouteStepDto;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.util.DirectoryUtil;
import com.sismics.docs.core.util.WorkflowFormUtil;
import com.sismics.docs.core.util.format.DocxFormatHandler;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonValue;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.multipdf.PDFMergerUtility;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFFooter;
import org.apache.poi.xwpf.usermodel.XWPFHeader;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRow;

import java.awt.Color;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java DOCX template engine for workflow forms:
 * - Validates and stores immutable versioned .docx templates (up to 100 MB)
 * - Inspects {{...}} placeholders against model form fields and steps
 * - Performs run-preserving placeholder replacement across body, tables, nested tables, headers, and footers
 * - Supports checkbox symbols ({{form.k.check:opt}} -> ☑ / ☐), GRID dynamic row cloning ({{#form.grid}}),
 *   fixed GRID row indexing ({{form.grid.1.col}}), latest-approval step slots ({{step.N.*}}), and {{#steps}} loops
 * - Converts filled DOCX to PDF via DocxFormatHandler, optionally appends approval history on a new page,
 *   and stamps unified continuous x / y page numbers across every page.
 */
public class WorkflowDocxTemplateService {
    public static final long MAX_TEMPLATE_SIZE_BYTES = 100L * 1024L * 1024L; // 100 MB

    private static final Pattern UUID_PATTERN = Pattern.compile("^[a-f0-9\\-]{36}$");
    private static final Pattern TOKEN_PATTERN = Pattern.compile("\\{\\{([^{}]+)\\}\\}");
    private static final Pattern LOOP_OPEN_PATTERN = Pattern.compile("\\{\\{#([^{}]+)\\}\\}");
    private static final Pattern STEP_TOKEN_PATTERN = Pattern.compile("^step\\.(\\d+)\\.(name|signer|signer_title|action|date|datetime|comment)$");
    private static final Pattern GRID_INDEX_PATTERN = Pattern.compile("^form\\.([a-zA-Z0-9_]+)\\.(\\d+)\\.([a-zA-Z0-9_]+)$");
    private static final Pattern CHECK_PATTERN = Pattern.compile("^form\\.([a-zA-Z0-9_]+)\\.check:(.+)$");

    private static final Set<String> SYS_KEYS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "sys.doc_title", "sys.route_name", "sys.case_id",
            "sys.initiator_name", "sys.initiator_username", "sys.initiator_dept", "sys.initiator_title",
            "sys.start_date", "sys.start_datetime", "sys.end_date", "sys.status",
            "sys.header", "sys.footer"
    )));

    private static final Set<String> STEP_LOOP_KEYS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "index", "step_name", "name", "signer", "signer_title", "action", "date", "datetime", "comment"
    )));

    public static class InspectionResult {
        public final List<String> matched;
        public final List<String> unknown;

        public InspectionResult(List<String> matched, List<String> unknown) {
            this.matched = matched;
            this.unknown = unknown;
        }
    }

    public static class TemplateContext {
        public final Map<String, String> values = new HashMap<>();
        public final Map<String, Set<String>> multiValues = new HashMap<>();
        public final Map<String, List<Map<String, String>>> lists = new HashMap<>();
    }

    /**
     * Validates and stores an uploaded DOCX template under workflow_templates/{uuid}.docx.
     *
     * @return Generated template UUID
     */
    public String saveTemplate(InputStream inputStream, String originalFileName) throws IOException {
        if (inputStream == null) {
            throw new IllegalArgumentException("Empty template file");
        }
        String cleanName = Strings.nullToEmpty(originalFileName).trim();
        if (!cleanName.toLowerCase(Locale.ROOT).endsWith(".docx")) {
            throw new IllegalArgumentException("Only .docx files are supported");
        }

        Path templatesDir = DirectoryUtil.getWorkflowTemplatesDirectory();
        String templateId = UUID.randomUUID().toString().toLowerCase(Locale.ROOT);
        Path tmpFile = Files.createTempFile(templatesDir, "upload-", ".tmp");
        try {
            long total = 0L;
            byte[] buf = new byte[8192];
            try (OutputStream fos = Files.newOutputStream(tmpFile)) {
                int read;
                while ((read = inputStream.read(buf)) != -1) {
                    total += read;
                    if (total > MAX_TEMPLATE_SIZE_BYTES) {
                        throw new IllegalArgumentException("Template exceeds maximum size of 100 MB");
                    }
                    fos.write(buf, 0, read);
                }
            }
            if (total == 0L) {
                throw new IllegalArgumentException("Empty template file");
            }
            // Validate OOXML DOCX structure
            try (InputStream verifyIn = Files.newInputStream(tmpFile);
                 XWPFDocument doc = new XWPFDocument(verifyIn)) {
                doc.getParagraphs();
            } catch (Exception e) {
                throw new IllegalArgumentException("Invalid .docx file: " + e.getMessage(), e);
            }

            Path target = templatesDir.resolve(templateId + ".docx");
            Files.move(tmpFile, target, StandardCopyOption.REPLACE_EXISTING);
            return templateId;
        } catch (IOException | RuntimeException e) {
            try {
                Files.deleteIfExists(tmpFile);
            } catch (IOException ignored) {
            }
            throw e;
        }
    }

    /**
     * Safely resolves a template UUID to its on-disk path inside workflow_templates.
     */
    public Path resolveTemplatePath(String templateId) {
        if (Strings.isNullOrEmpty(templateId) || !UUID_PATTERN.matcher(templateId).matches()) {
            return null;
        }
        Path dir = DirectoryUtil.getWorkflowTemplatesDirectory().toAbsolutePath().normalize();
        Path file = dir.resolve(templateId + ".docx").normalize();
        if (!file.startsWith(dir) || !Files.isRegularFile(file)) {
            return null;
        }
        return file;
    }

    /**
     * Inspects all {{...}} placeholders in a DOCX template against the workflow model definition.
     */
    public InspectionResult inspectTemplate(Path templatePath, String formFieldsJson, String stepsJson) throws IOException {
        JsonArray formFields = WorkflowFormUtil.parseArrayOrEmpty(formFieldsJson);
        JsonArray steps = WorkflowFormUtil.parseArrayOrEmpty(stepsJson);

        Set<String> scalarFieldKeys = new HashSet<>();
        Map<String, Set<String>> gridColumns = new HashMap<>();
        for (int i = 0; i < formFields.size(); i++) {
            JsonObject f = formFields.getJsonObject(i);
            String key = f.getString("key", "");
            String type = f.getString("type", "");
            if (key.isEmpty() || "LABEL".equals(type)) {
                continue;
            }
            if ("GRID".equals(type)) {
                Set<String> cols = new HashSet<>();
                if (f.containsKey("columns") && f.get("columns").getValueType() == JsonValue.ValueType.ARRAY) {
                    JsonArray colArr = f.getJsonArray("columns");
                    for (int ci = 0; ci < colArr.size(); ci++) {
                        String ck = colArr.getJsonObject(ci).getString("key", "");
                        if (!ck.isEmpty()) cols.add(ck);
                    }
                }
                gridColumns.put(key, cols);
            } else {
                scalarFieldKeys.add(key);
            }
        }
        int stepCount = steps.size();

        Set<String> matched = new LinkedHashSet<>();
        Set<String> unknown = new LinkedHashSet<>();

        try (InputStream in = Files.newInputStream(templatePath);
             XWPFDocument doc = new XWPFDocument(in)) {
            List<String> allParagraphTexts = collectAllParagraphTexts(doc);
            for (String paraText : allParagraphTexts) {
                inspectParagraphText(paraText, scalarFieldKeys, gridColumns, stepCount, matched, unknown);
            }
            // Inspect table rows with loop context awareness
            for (XWPFTable table : doc.getTables()) {
                inspectTableLoops(table, scalarFieldKeys, gridColumns, stepCount, matched, unknown);
            }
        }
        return new InspectionResult(new ArrayList<>(matched), new ArrayList<>(unknown));
    }

    private void inspectTableLoops(XWPFTable table, Set<String> scalarFieldKeys,
                                   Map<String, Set<String>> gridColumns, int stepCount,
                                   Set<String> matched, Set<String> unknown) {
        for (XWPFTableRow row : table.getRows()) {
            String rowText = getRowFullText(row);
            String loopName = detectLoopName(rowText);
            if (loopName != null) {
                boolean validLoop = "steps".equals(loopName)
                        || (loopName.startsWith("form.") && gridColumns.containsKey(loopName.substring(5)));
                if (validLoop) {
                    matched.add("#" + loopName);
                    unknown.remove("#" + loopName);
                    unknown.remove("/" + loopName);
                    // Re-evaluate inner tokens inside this loop row
                    Matcher m = TOKEN_PATTERN.matcher(rowText);
                    while (m.find()) {
                        String token = m.group(1).trim();
                        if (token.equals("#" + loopName) || token.equals("/" + loopName)) {
                            continue;
                        }
                        if ("steps".equals(loopName) && STEP_LOOP_KEYS.contains(token)) {
                            matched.add(token);
                            unknown.remove(token);
                        } else if (loopName.startsWith("form.")) {
                            String gridKey = loopName.substring(5);
                            Set<String> cols = gridColumns.getOrDefault(gridKey, Collections.emptySet());
                            if (cols.contains(token) || "index".equals(token)) {
                                matched.add(token);
                                unknown.remove(token);
                            }
                        }
                    }
                }
            }
            for (XWPFTableCell cell : row.getTableCells()) {
                for (XWPFTable nested : cell.getTables()) {
                    inspectTableLoops(nested, scalarFieldKeys, gridColumns, stepCount, matched, unknown);
                }
            }
        }
    }

    private void inspectParagraphText(String text, Set<String> scalarFieldKeys,
                                      Map<String, Set<String>> gridColumns, int stepCount,
                                      Set<String> matched, Set<String> unknown) {
        if (text == null || !text.contains("{{")) {
            return;
        }
        Matcher m = TOKEN_PATTERN.matcher(text);
        while (m.find()) {
            String raw = m.group(1).trim();
            if (raw.isEmpty()) continue;
            if (raw.startsWith("#") || raw.startsWith("/")) {
                String target = raw.substring(1).trim();
                boolean valid = "steps".equals(target)
                        || (target.startsWith("form.") && gridColumns.containsKey(target.substring(5)));
                if (valid) {
                    if (raw.startsWith("#")) matched.add(raw);
                } else {
                    unknown.add(raw);
                }
                continue;
            }
            if (isValidScalarToken(raw, scalarFieldKeys, gridColumns, stepCount)) {
                matched.add(raw);
            } else {
                unknown.add(raw);
            }
        }
    }

    private boolean isValidScalarToken(String token, Set<String> scalarFieldKeys,
                                       Map<String, Set<String>> gridColumns, int stepCount) {
        if (SYS_KEYS.contains(token)) {
            return true;
        }
        Matcher checkM = CHECK_PATTERN.matcher(token);
        if (checkM.matches()) {
            return scalarFieldKeys.contains(checkM.group(1));
        }
        Matcher gridIdxM = GRID_INDEX_PATTERN.matcher(token);
        if (gridIdxM.matches()) {
            String gk = gridIdxM.group(1);
            String col = gridIdxM.group(3);
            return gridColumns.containsKey(gk) && gridColumns.get(gk).contains(col);
        }
        if (token.startsWith("form.")) {
            String fk = token.substring(5);
            return scalarFieldKeys.contains(fk);
        }
        Matcher stepM = STEP_TOKEN_PATTERN.matcher(token);
        if (stepM.matches()) {
            int idx = Integer.parseInt(stepM.group(1));
            return idx >= 1 && (stepCount == 0 || idx <= stepCount);
        }
        return false;
    }

    private List<String> collectAllParagraphTexts(XWPFDocument doc) {
        List<String> out = new ArrayList<>();
        for (XWPFParagraph p : doc.getParagraphs()) {
            out.add(p.getText());
        }
        for (XWPFTable t : doc.getTables()) {
            collectTableParagraphTexts(t, out);
        }
        for (XWPFHeader h : doc.getHeaderList()) {
            for (XWPFParagraph p : h.getParagraphs()) out.add(p.getText());
            for (XWPFTable t : h.getTables()) collectTableParagraphTexts(t, out);
        }
        for (XWPFFooter f : doc.getFooterList()) {
            for (XWPFParagraph p : f.getParagraphs()) out.add(p.getText());
            for (XWPFTable t : f.getTables()) collectTableParagraphTexts(t, out);
        }
        return out;
    }

    private void collectTableParagraphTexts(XWPFTable table, List<String> out) {
        for (XWPFTableRow row : table.getRows()) {
            for (XWPFTableCell cell : row.getTableCells()) {
                for (XWPFParagraph p : cell.getParagraphs()) out.add(p.getText());
                for (XWPFTable nested : cell.getTables()) collectTableParagraphTexts(nested, out);
            }
        }
    }

    /**
     * Renders a filled DOCX to the output stream.
     */
    public void renderDocx(Path templatePath, TemplateContext ctx, OutputStream out) throws Exception {
        try (InputStream in = Files.newInputStream(templatePath);
             XWPFDocument doc = new XWPFDocument(in)) {
            applyContextToDocument(doc, ctx);
            doc.write(out);
        }
    }

    /**
     * Renders a filled DOCX template into a PDF, optionally appending the standalone approval history
     * on a new page, and stamps unified continuous x / y page numbers on every page.
     */
    public void renderPdf(Path templatePath,
                          TemplateContext ctx,
                          WorkflowPdfExportService.RoundRecord historyRound,
                          DocumentDto docDto,
                          String exportedBy,
                          boolean appendHistory,
                          String lang,
                          Integer tzOffsetMinutes,
                          OutputStream out) throws Exception {
        byte[] templatePdfBytes;
        try (InputStream in = Files.newInputStream(templatePath);
             XWPFDocument doc = new XWPFDocument(in);
             ByteArrayOutputStream pdfBuf = new ByteArrayOutputStream()) {
            applyContextToDocument(doc, ctx);
            DocxFormatHandler.convertToPdf(doc, pdfBuf);
            templatePdfBytes = pdfBuf.toByteArray();
        }

        byte[] combinedPdfBytes;
        if (appendHistory && historyRound != null) {
            byte[] historyPdfBytes;
            try (ByteArrayOutputStream histBuf = new ByteArrayOutputStream()) {
                new WorkflowPdfExportService().exportApprovalHistoryOnlyPdf(
                        docDto, historyRound, exportedBy, lang, tzOffsetMinutes, histBuf);
                historyPdfBytes = histBuf.toByteArray();
            }
            try (ByteArrayOutputStream mergedBuf = new ByteArrayOutputStream()) {
                PDFMergerUtility merger = new PDFMergerUtility();
                merger.addSource(new ByteArrayInputStream(templatePdfBytes));
                merger.addSource(new ByteArrayInputStream(historyPdfBytes));
                merger.setDestinationStream(mergedBuf);
                merger.mergeDocuments(MemoryUsageSetting.setupMainMemoryOnly());
                combinedPdfBytes = mergedBuf.toByteArray();
            }
        } else {
            combinedPdfBytes = templatePdfBytes;
        }

        stampUnifiedPageNumbers(combinedPdfBytes, out);
    }

    /**
     * Stamps unified "x / y" page numbers at the bottom-right of every page in the PDF.
     */
    public static void stampUnifiedPageNumbers(byte[] pdfBytes, OutputStream out) throws IOException {
        try (PDDocument pdf = PDDocument.load(pdfBytes)) {
            int totalPages = pdf.getNumberOfPages();
            float fontSize = 9f;
            for (int i = 0; i < totalPages; i++) {
                PDPage page = pdf.getPage(i);
                PDRectangle mediaBox = page.getMediaBox();
                String label = (i + 1) + " / " + totalPages;
                float textWidth = PDType1Font.HELVETICA.getStringWidth(label) / 1000f * fontSize;
                float x = mediaBox.getUpperRightX() - 28f - textWidth;
                float y = mediaBox.getLowerLeftY() + 14f;

                try (PDPageContentStream cs = new PDPageContentStream(
                        pdf, page, PDPageContentStream.AppendMode.APPEND, true, true)) {
                    cs.beginText();
                    cs.setFont(PDType1Font.HELVETICA, fontSize);
                    cs.setNonStrokingColor(new Color(71, 85, 105));
                    cs.newLineAtOffset(x, y);
                    cs.showText(label);
                    cs.endText();
                }
            }
            pdf.save(out);
        }
    }

    /**
     * Applies all placeholder replacements and table-row loops to an in-memory XWPFDocument.
     */
    void applyContextToDocument(XWPFDocument doc, TemplateContext ctx) throws Exception {
        for (XWPFParagraph p : doc.getParagraphs()) {
            replaceParagraphTokens(p, ctx, null);
        }
        for (XWPFTable table : doc.getTables()) {
            processTable(table, ctx);
        }
        for (XWPFHeader header : doc.getHeaderList()) {
            for (XWPFParagraph p : header.getParagraphs()) {
                replaceParagraphTokens(p, ctx, null);
            }
            for (XWPFTable table : header.getTables()) {
                processTable(table, ctx);
            }
        }
        for (XWPFFooter footer : doc.getFooterList()) {
            for (XWPFParagraph p : footer.getParagraphs()) {
                replaceParagraphTokens(p, ctx, null);
            }
            for (XWPFTable table : footer.getTables()) {
                processTable(table, ctx);
            }
        }
    }

    private void processTable(XWPFTable table, TemplateContext ctx) throws Exception {
        // Walk rows using index because we may insert/remove cloned rows
        int r = 0;
        while (r < table.getNumberOfRows()) {
            XWPFTableRow row = table.getRow(r);
            String rowText = getRowFullText(row);
            String loopName = detectLoopName(rowText);
            if (loopName != null && ctx.lists.containsKey(loopName)) {
                List<Map<String, String>> items = ctx.lists.get(loopName);
                CTRow templateCtRow = (CTRow) row.getCtRow().copy();
                int insertAt = r + 1;
                for (Map<String, String> item : items) {
                    CTRow clonedCtRow = (CTRow) templateCtRow.copy();
                    XWPFTableRow newRow = new XWPFTableRow(clonedCtRow, table);
                    stripLoopMarkersAndReplaceRow(newRow, loopName, ctx, item);
                    table.addRow(newRow, insertAt++);
                }
                table.removeRow(r);
                r += items.size();
                continue;
            }
            // Normal row
            for (XWPFTableCell cell : row.getTableCells()) {
                for (XWPFParagraph p : cell.getParagraphs()) {
                    replaceParagraphTokens(p, ctx, null);
                }
                for (XWPFTable nested : cell.getTables()) {
                    processTable(nested, ctx);
                }
            }
            r++;
        }
    }

    private void stripLoopMarkersAndReplaceRow(XWPFTableRow row, String loopName,
                                               TemplateContext ctx, Map<String, String> itemScope) throws Exception {
        String openMarker = "{{#" + loopName + "}}";
        String closeMarker = "{{/" + loopName + "}}";
        for (XWPFTableCell cell : row.getTableCells()) {
            for (XWPFParagraph p : cell.getParagraphs()) {
                // Remove loop open/close markers cleanly via token replacement
                Map<String, String> scope = new HashMap<>(itemScope);
                scope.put("#" + loopName, "");
                scope.put("/" + loopName, "");
                // Also handle raw marker text if present
                replaceParagraphTokens(p, ctx, scope);
            }
            for (XWPFTable nested : cell.getTables()) {
                processTable(nested, ctx);
            }
        }
    }

    private static String getRowFullText(XWPFTableRow row) {
        StringBuilder sb = new StringBuilder();
        for (XWPFTableCell cell : row.getTableCells()) {
            for (XWPFParagraph p : cell.getParagraphs()) {
                sb.append(p.getText());
            }
        }
        return sb.toString();
    }

    private static String detectLoopName(String text) {
        if (text == null || !text.contains("{{#")) {
            return null;
        }
        Matcher m = LOOP_OPEN_PATTERN.matcher(text);
        if (m.find()) {
            String name = m.group(1).trim();
            if (text.contains("{{/" + name + "}}")) {
                return name;
            }
        }
        return null;
    }

    /**
     * Replaces all {{...}} tokens inside a paragraph even when Word splits a single token across multiple XWPFRuns,
     * preserving the formatting of the first run in each token span.
     */
    private void replaceParagraphTokens(XWPFParagraph paragraph, TemplateContext ctx, Map<String, String> itemScope) {
        List<XWPFRun> runs = paragraph.getRuns();
        if (runs == null || runs.isEmpty()) {
            return;
        }
        StringBuilder full = new StringBuilder();
        int[] runStart = new int[runs.size()];
        int[] runEnd = new int[runs.size()];
        for (int i = 0; i < runs.size(); i++) {
            String t = runs.get(i).text();
            if (t == null) t = "";
            runStart[i] = full.length();
            full.append(t);
            runEnd[i] = full.length();
        }
        String fullText = full.toString();
        if (!fullText.contains("{{")) {
            return;
        }

        Matcher m = TOKEN_PATTERN.matcher(fullText);
        List<int[]> matches = new ArrayList<>();
        List<String> replacements = new ArrayList<>();
        while (m.find()) {
            String token = m.group(1).trim();
            String val = resolveTokenValue(token, ctx, itemScope);
            if (val != null) {
                matches.add(new int[]{m.start(), m.end()});
                replacements.add(val);
            }
        }
        if (matches.isEmpty()) {
            return;
        }

        // Apply replacements from right to left so earlier character offsets remain valid
        for (int mi = matches.size() - 1; mi >= 0; mi--) {
            int start = matches.get(mi)[0];
            int end = matches.get(mi)[1];
            String replacement = replacements.get(mi);

            int firstRunIdx = -1;
            int lastRunIdx = -1;
            for (int i = 0; i < runs.size(); i++) {
                if (firstRunIdx == -1 && runEnd[i] > start) {
                    firstRunIdx = i;
                }
                if (runStart[i] < end) {
                    lastRunIdx = i;
                }
            }
            if (firstRunIdx == -1 || lastRunIdx == -1) {
                continue;
            }

            if (firstRunIdx == lastRunIdx) {
                XWPFRun run = runs.get(firstRunIdx);
                String t = Strings.nullToEmpty(run.text());
                int localStart = Math.max(0, start - runStart[firstRunIdx]);
                int localEnd = Math.min(t.length(), end - runStart[firstRunIdx]);
                String newText = t.substring(0, localStart) + replacement + t.substring(localEnd);
                setRunTextWithBreaks(run, newText);
            } else {
                XWPFRun firstRun = runs.get(firstRunIdx);
                String firstText = Strings.nullToEmpty(firstRun.text());
                int localStart = Math.max(0, start - runStart[firstRunIdx]);
                String newFirst = firstText.substring(0, localStart) + replacement;
                setRunTextWithBreaks(firstRun, newFirst);

                for (int i = firstRunIdx + 1; i < lastRunIdx; i++) {
                    runs.get(i).setText("", 0);
                }

                XWPFRun lastRun = runs.get(lastRunIdx);
                String lastText = Strings.nullToEmpty(lastRun.text());
                int localEnd = Math.min(lastText.length(), end - runStart[lastRunIdx]);
                lastRun.setText(lastText.substring(localEnd), 0);
            }
        }
    }

    private static void setRunTextWithBreaks(XWPFRun run, String text) {
        if (text == null || !text.contains("\n")) {
            run.setText(Strings.nullToEmpty(text), 0);
            return;
        }
        String[] lines = text.split("\\r?\\n", -1);
        run.setText(lines[0], 0);
        for (int i = 1; i < lines.length; i++) {
            run.addBreak();
            run.setText(lines[i]);
        }
    }

    private String resolveTokenValue(String token, TemplateContext ctx, Map<String, String> itemScope) {
        if (itemScope != null && itemScope.containsKey(token)) {
            return Strings.nullToEmpty(itemScope.get(token));
        }
        // Checkbox symbol syntax: {{form.<key>.check:<option>}}
        // Uses ■ (U+25A0) / □ (U+25A1) which are natively supported by bundled NotoSansCJKtc-Regular.ttf
        Matcher cm = CHECK_PATTERN.matcher(token);
        if (cm.matches()) {
            String fieldKey = cm.group(1);
            String opt = cm.group(2).trim();
            Set<String> selected = ctx.multiValues.get(fieldKey);
            if (selected != null && selected.contains(opt)) {
                return "■";
            }
            String scalar = ctx.values.get("form." + fieldKey);
            if (scalar != null && scalar.trim().equals(opt)) {
                return "■";
            }
            return "□";
        }
        if (ctx.values.containsKey(token)) {
            return Strings.nullToEmpty(ctx.values.get(token));
        }
        // Unfilled step slot -> empty string (e.g. pending step)
        if (STEP_TOKEN_PATTERN.matcher(token).matches()) {
            return "";
        }
        // Unfilled fixed grid index -> empty string
        if (GRID_INDEX_PATTERN.matcher(token).matches()) {
            return "";
        }
        return null;
    }

    /**
     * Builds a TemplateContext from a live workflow route, its steps, document, and user/group directories.
     */
    public TemplateContext buildContext(DocumentDto doc,
                                        RouteDto route,
                                        List<RouteStepDto> steps,
                                        String status,
                                        String lang,
                                        Integer tzOffsetMinutes) {
        TemplateContext ctx = new TemplateContext();
        SimpleDateFormat dateSdf = new SimpleDateFormat("yyyy-MM-dd");
        SimpleDateFormat dtSdf = new SimpleDateFormat("yyyy-MM-dd HH:mm");
        if (tzOffsetMinutes != null) {
            int offsetMs = -tzOffsetMinutes * 60 * 1000;
            TimeZone tz = TimeZone.getTimeZone("GMT");
            tz.setRawOffset(offsetMs);
            dateSdf.setTimeZone(tz);
            dtSdf.setTimeZone(tz);
        }

        UserDao userDao = new UserDao();
        Map<String, User> userCache = new HashMap<>();

        String initiatorUsername = Strings.nullToEmpty(route.getCreatorUsername());
        String initiatorName = Strings.nullToEmpty(route.getCreatorName());
        String initiatorTitle = "";
        if (!initiatorUsername.isEmpty()) {
            User u = lookupUser(userDao, userCache, initiatorUsername);
            if (u != null) {
                if (initiatorName.isEmpty()) initiatorName = Strings.nullToEmpty(u.getName());
                initiatorTitle = Strings.nullToEmpty(u.getJobTitle());
            }
        }
        if (initiatorName.isEmpty()) initiatorName = initiatorUsername;

        long startTs = route.getCreateTimestamp() != null ? route.getCreateTimestamp() : System.currentTimeMillis();
        long endTs = 0L;
        if (!"PENDING".equalsIgnoreCase(status) && steps != null) {
            for (RouteStepDto s : steps) {
                if (s.getEndDateTimestamp() != null && s.getEndDateTimestamp() > endTs) {
                    endTs = s.getEndDateTimestamp();
                }
            }
        }

        ctx.values.put("sys.doc_title", doc != null ? Strings.nullToEmpty(doc.getTitle()) : "");
        ctx.values.put("sys.route_name", Strings.nullToEmpty(route.getName()));
        ctx.values.put("sys.case_id", Strings.nullToEmpty(route.getId()));
        ctx.values.put("sys.initiator_name", initiatorName);
        ctx.values.put("sys.initiator_username", initiatorUsername);
        ctx.values.put("sys.initiator_dept", Strings.nullToEmpty(route.getDepartmentName()));
        ctx.values.put("sys.initiator_title", initiatorTitle);
        ctx.values.put("sys.start_date", dateSdf.format(new Date(startTs)));
        ctx.values.put("sys.start_datetime", dtSdf.format(new Date(startTs)));
        ctx.values.put("sys.end_date", endTs > 0L ? dateSdf.format(new Date(endTs)) : "");
        ctx.values.put("sys.status", localizeStatus(status, lang));
        ctx.values.put("sys.header", Strings.nullToEmpty(route.getHeader()));
        ctx.values.put("sys.footer", Strings.nullToEmpty(route.getFooter()));

        // Populate initiation form fields + any step form fields
        GroupDao groupDao = new GroupDao();
        populateFormFields(ctx, route.getFormFields(), route.getFormData(), lang, userDao, userCache, groupDao);
        if (steps != null) {
            for (RouteStepDto step : steps) {
                if (!Strings.isNullOrEmpty(step.getFormFields()) && !Strings.isNullOrEmpty(step.getFormData())) {
                    populateFormFields(ctx, step.getFormFields(), step.getFormData(), lang, userDao, userCache, groupDao);
                }
            }
        }

        // Populate step slots (latest valid approval per slot; blank for pending/reset; "(略過)" for skipped)
        populateSteps(ctx, steps, lang, dateSdf, dtSdf, userDao, userCache);

        return ctx;
    }

    private void populateFormFields(TemplateContext ctx, String formFieldsJson, String formDataJson, String lang,
                                    UserDao userDao, Map<String, User> userCache, GroupDao groupDao) {
        JsonArray fields = WorkflowFormUtil.parseArrayOrEmpty(formFieldsJson);
        JsonObject data = WorkflowFormUtil.parseObjectOrEmpty(formDataJson);
        for (int i = 0; i < fields.size(); i++) {
            JsonObject fDef = fields.getJsonObject(i);
            String key = fDef.getString("key", "");
            String type = fDef.getString("type", "");
            if (key.isEmpty() || "LABEL".equals(type)) continue;

            JsonValue rawVal = data.containsKey(key) ? data.get(key) : null;
            if ("GRID".equals(type)) {
                List<Map<String, String>> rowsList = new ArrayList<>();
                if (rawVal != null && rawVal.getValueType() == JsonValue.ValueType.ARRAY) {
                    JsonArray arr = (JsonArray) rawVal;
                    for (int ri = 0; ri < arr.size(); ri++) {
                        if (arr.get(ri).getValueType() != JsonValue.ValueType.OBJECT) continue;
                        JsonObject rowObj = arr.getJsonObject(ri);
                        Map<String, String> rowMap = new HashMap<>();
                        rowMap.put("index", String.valueOf(ri + 1));
                        for (String colKey : rowObj.keySet()) {
                            String colVal = jsonScalarToString(rowObj.get(colKey));
                            rowMap.put(colKey, colVal);
                            // Also support fixed 1-based indexing: {{form.<gridKey>.1.<colKey>}}
                            ctx.values.put("form." + key + "." + (ri + 1) + "." + colKey, colVal);
                        }
                        rowsList.add(rowMap);
                    }
                }
                ctx.lists.put("form." + key, rowsList);
            } else if ("USER_PICKER".equals(type)) {
                String rawUsername = jsonScalarToString(rawVal).trim();
                String display = resolveUserDisplayName(userDao, userCache, rawUsername);
                ctx.values.put("form." + key, display);
            } else if ("TARGET_PICKER".equals(type)) {
                String display = resolveTargetPickerDisplay(rawVal, userDao, userCache, groupDao);
                ctx.values.put("form." + key, display);
            } else {
                String formatted = (rawVal == null || rawVal.getValueType() == JsonValue.ValueType.NULL)
                        ? ""
                        : WorkflowFormUtil.formatFieldValue(fDef, rawVal, lang);
                if ("-".equals(formatted) && (rawVal == null || rawVal.getValueType() == JsonValue.ValueType.NULL)) {
                    formatted = "";
                }
                ctx.values.put("form." + key, formatted);

                // Populate multiValues for checkbox matching
                Set<String> selected = new HashSet<>();
                if (rawVal != null) {
                    if (rawVal.getValueType() == JsonValue.ValueType.ARRAY) {
                        for (JsonValue item : (JsonArray) rawVal) {
                            String s = jsonScalarToString(item).trim();
                            if (!s.isEmpty()) selected.add(s);
                        }
                    } else if (rawVal.getValueType() == JsonValue.ValueType.TRUE) {
                        selected.add("true");
                        selected.add("是");
                        selected.add("Yes");
                    } else if (rawVal.getValueType() == JsonValue.ValueType.FALSE) {
                        selected.add("false");
                        selected.add("否");
                        selected.add("No");
                    } else {
                        String s = jsonScalarToString(rawVal).trim();
                        if (!s.isEmpty()) selected.add(s);
                    }
                }
                ctx.multiValues.put(key, selected);
            }
        }
    }

    private static String resolveUserDisplayName(UserDao userDao, Map<String, User> userCache, String username) {
        if (Strings.isNullOrEmpty(username)) return "";
        User u = lookupUser(userDao, userCache, username);
        if (u != null && !Strings.isNullOrEmpty(u.getName())) {
            return u.getName();
        }
        return username;
    }

    private static String resolveTargetPickerDisplay(JsonValue rawVal, UserDao userDao,
                                                     Map<String, User> userCache, GroupDao groupDao) {
        if (rawVal == null || rawVal.getValueType() == JsonValue.ValueType.NULL) return "";
        List<String> parts = new ArrayList<>();
        if (rawVal.getValueType() == JsonValue.ValueType.ARRAY) {
            for (JsonValue item : (JsonArray) rawVal) {
                if (item.getValueType() == JsonValue.ValueType.OBJECT) {
                    JsonObject obj = (JsonObject) item;
                    String t = obj.getString("type", "");
                    String n = obj.getString("name", "");
                    if ("USER".equalsIgnoreCase(t)) {
                        parts.add(resolveUserDisplayName(userDao, userCache, n));
                    } else if (!n.isEmpty()) {
                        parts.add(n);
                    }
                } else {
                    String s = jsonScalarToString(item).trim();
                    if (s.startsWith("USER:")) {
                        parts.add(resolveUserDisplayName(userDao, userCache, s.substring(5)));
                    } else if (s.startsWith("GROUP:")) {
                        parts.add(s.substring(6));
                    } else if (!s.isEmpty()) {
                        parts.add(s);
                    }
                }
            }
        } else {
            String s = jsonScalarToString(rawVal).trim();
            if (s.startsWith("USER:")) {
                parts.add(resolveUserDisplayName(userDao, userCache, s.substring(5)));
            } else if (s.startsWith("GROUP:")) {
                parts.add(s.substring(6));
            } else if (!s.isEmpty()) {
                parts.add(s);
            }
        }
        return String.join(", ", parts);
    }

    private void populateSteps(TemplateContext ctx, List<RouteStepDto> steps, String lang,
                               SimpleDateFormat dateSdf, SimpleDateFormat dtSdf,
                               UserDao userDao, Map<String, User> userCache) {
        List<Map<String, String>> stepsLoopList = new ArrayList<>();
        if (steps == null || steps.isEmpty()) {
            ctx.lists.put("steps", stepsLoopList);
            return;
        }

        // Track logical step slots (1-based). If a step name repeats (due to Return), reuse that slot
        // and clear any subsequent slots because they were reset after the return.
        List<Map<String, String>> slots = new ArrayList<>();
        Map<String, Integer> nameToSlot = new LinkedHashMap<>();

        String skippedLabel = localizeSkipped(lang);

        for (int i = 0; i < steps.size(); i++) {
            RouteStepDto step = steps.get(i);
            String stepName = Strings.nullToEmpty(step.getName());
            boolean isPending = step.getEndDateTimestamp() == null;
            boolean isAutoSkipped = isAutoSkippedComment(step.getComment());

            String signer = "";
            String signerTitle = "";
            String action = "";
            String dateStr = "";
            String dtStr = "";
            String comment = "";

            if (isAutoSkipped) {
                signer = skippedLabel;
                action = skippedLabel;
                if (step.getComment() != null && step.getComment().startsWith("AUTO_DELEGATION_SKIPPED_")) {
                    comment = formatDelegationStepComment(step.getComment(), lang, userDao, userCache);
                }
            } else if (!isPending) {
                String validatorUsername = Strings.nullToEmpty(step.getValidatorUserName());
                if (!validatorUsername.isEmpty()) {
                    User u = lookupUser(userDao, userCache, validatorUsername);
                    if (u != null) {
                        signer = !Strings.isNullOrEmpty(u.getName()) ? u.getName() : validatorUsername;
                        signerTitle = Strings.nullToEmpty(u.getJobTitle());
                    } else {
                        signer = validatorUsername;
                    }
                    if (!Strings.isNullOrEmpty(step.getDelegatedForUserName())) {
                        String principalDisplay = !Strings.isNullOrEmpty(step.getDelegatedForName())
                                ? step.getDelegatedForName()
                                : step.getDelegatedForUserName();
                        String prefix = lang != null && lang.startsWith("zh") ? "代理 "
                                : (lang != null && lang.startsWith("ja") ? "代理: " : "Delegate for ");
                        signer = signer + " (" + prefix + principalDisplay + ")";
                    }
                }
                action = localizeTransition(step.getTransition(), lang);
                Date endDate = new Date(step.getEndDateTimestamp());
                dateStr = dateSdf.format(endDate);
                dtStr = dtSdf.format(endDate);
                comment = formatDelegationStepComment(Strings.nullToEmpty(step.getComment()), lang, userDao, userCache);
            }

            // Full chronological loop record
            Map<String, String> loopItem = new HashMap<>();
            loopItem.put("index", String.valueOf(i + 1));
            loopItem.put("step_name", stepName);
            loopItem.put("name", stepName);
            loopItem.put("signer", signer);
            loopItem.put("signer_title", signerTitle);
            loopItem.put("action", action);
            loopItem.put("date", dateStr);
            loopItem.put("datetime", dtStr);
            loopItem.put("comment", comment);
            stepsLoopList.add(loopItem);

            // Logical slot update (latest valid approval)
            int slotIdx;
            if (!stepName.isEmpty() && nameToSlot.containsKey(stepName)) {
                slotIdx = nameToSlot.get(stepName);
                // Reset subsequent slots because returning to this step invalidates later prior approvals
                for (int later = slotIdx + 1; later < slots.size(); later++) {
                    Map<String, String> cleared = new HashMap<>();
                    cleared.put("name", slots.get(later).getOrDefault("name", ""));
                    cleared.put("signer", "");
                    cleared.put("signer_title", "");
                    cleared.put("action", "");
                    cleared.put("date", "");
                    cleared.put("datetime", "");
                    cleared.put("comment", "");
                    slots.set(later, cleared);
                }
            } else {
                slotIdx = slots.size();
                if (!stepName.isEmpty()) {
                    nameToSlot.put(stepName, slotIdx);
                }
                slots.add(new HashMap<>());
            }

            Map<String, String> slotData = new HashMap<>();
            slotData.put("name", stepName);
            if ("RETURNED".equalsIgnoreCase(step.getTransition())) {
                // Returned step is not a valid approval; clear approval fields for this slot
                slotData.put("signer", "");
                slotData.put("signer_title", "");
                slotData.put("action", "");
                slotData.put("date", "");
                slotData.put("datetime", "");
                slotData.put("comment", "");
            } else {
                slotData.put("signer", signer);
                slotData.put("signer_title", signerTitle);
                slotData.put("action", action);
                slotData.put("date", dateStr);
                slotData.put("datetime", dtStr);
                slotData.put("comment", comment);
            }
            slots.set(slotIdx, slotData);
        }

        ctx.lists.put("steps", stepsLoopList);
        for (int s = 0; s < slots.size(); s++) {
            String prefix = "step." + (s + 1) + ".";
            Map<String, String> sd = slots.get(s);
            ctx.values.put(prefix + "name", sd.getOrDefault("name", ""));
            ctx.values.put(prefix + "signer", sd.getOrDefault("signer", ""));
            ctx.values.put(prefix + "signer_title", sd.getOrDefault("signer_title", ""));
            ctx.values.put(prefix + "action", sd.getOrDefault("action", ""));
            ctx.values.put(prefix + "date", sd.getOrDefault("date", ""));
            ctx.values.put(prefix + "datetime", sd.getOrDefault("datetime", ""));
            ctx.values.put(prefix + "comment", sd.getOrDefault("comment", ""));
        }
    }

    /**
     * Builds a realistic sample TemplateContext + sample RoundRecord for designer template preview.
     */
    public SamplePreviewBundle buildSamplePreview(String routeModelName, String formFieldsJson, String stepsJson, String lang) {
        return buildSamplePreview(routeModelName, formFieldsJson, stepsJson, null, null, lang);
    }

    /**
     * Builds a realistic sample TemplateContext + sample RoundRecord (including header/footer) for designer template preview.
     */
    public SamplePreviewBundle buildSamplePreview(String routeModelName, String formFieldsJson, String stepsJson,
                                                  String header, String footer, String lang) {
        boolean zh = lang != null && lang.toLowerCase(Locale.ROOT).startsWith("zh");
        TemplateContext ctx = new TemplateContext();
        String today = new SimpleDateFormat("yyyy-MM-dd").format(new Date());
        String now = new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date());

        ctx.values.put("sys.doc_title", zh ? "範例申請單 - 測試預覽" : "Sample Request - Preview");
        ctx.values.put("sys.route_name", Strings.nullToEmpty(routeModelName));
        ctx.values.put("sys.case_id", "SAMPLE-0001");
        ctx.values.put("sys.initiator_name", zh ? "王小明" : "Alex Wang");
        ctx.values.put("sys.initiator_username", "alex.wang");
        ctx.values.put("sys.initiator_dept", zh ? "研發部" : "R&D Dept");
        ctx.values.put("sys.initiator_title", zh ? "資深工程師" : "Senior Engineer");
        ctx.values.put("sys.start_date", today);
        ctx.values.put("sys.start_datetime", now);
        ctx.values.put("sys.end_date", today);
        ctx.values.put("sys.status", localizeStatus("COMPLETED", lang));
        ctx.values.put("sys.header", Strings.nullToEmpty(header));
        ctx.values.put("sys.footer", Strings.nullToEmpty(footer));

        JsonArray fields = WorkflowFormUtil.parseArrayOrEmpty(formFieldsJson);
        for (int i = 0; i < fields.size(); i++) {
            JsonObject f = fields.getJsonObject(i);
            String key = f.getString("key", "");
            String type = f.getString("type", "");
            String label = f.getString("label", key);
            if (key.isEmpty() || "LABEL".equals(type)) continue;

            if ("GRID".equals(type)) {
                List<Map<String, String>> sampleRows = new ArrayList<>();
                JsonArray cols = f.containsKey("columns") && f.get("columns").getValueType() == JsonValue.ValueType.ARRAY
                        ? f.getJsonArray("columns") : null;
                for (int r = 1; r <= 2; r++) {
                    Map<String, String> row = new HashMap<>();
                    row.put("index", String.valueOf(r));
                    if (cols != null) {
                        for (int ci = 0; ci < cols.size(); ci++) {
                            JsonObject col = cols.getJsonObject(ci);
                            String ck = col.getString("key", "");
                            String ct = col.getString("type", "TEXT");
                            String cv = "NUMBER".equals(ct) ? String.valueOf(r * 100)
                                    : "DATE".equals(ct) ? today
                                    : (col.getString("label", ck) + " #" + r);
                            row.put(ck, cv);
                            ctx.values.put("form." + key + "." + r + "." + ck, cv);
                        }
                    }
                    sampleRows.add(row);
                }
                ctx.lists.put("form." + key, sampleRows);
            } else if ("SELECT".equals(type) || "RADIO".equals(type) || "MULTI_SELECT".equals(type) || "CHECKBOX_GROUP".equals(type)) {
                String firstOpt = zh ? "選項一" : "Option 1";
                if (f.containsKey("options") && f.get("options").getValueType() == JsonValue.ValueType.ARRAY) {
                    JsonArray opts = f.getJsonArray("options");
                    if (!opts.isEmpty()) {
                        firstOpt = jsonScalarToString(opts.get(0));
                    }
                }
                ctx.values.put("form." + key, firstOpt);
                ctx.multiValues.put(key, Collections.singleton(firstOpt));
            } else if ("BOOLEAN".equals(type) || "CHECKBOX".equals(type)) {
                ctx.values.put("form." + key, zh ? "是" : "Yes");
                ctx.multiValues.put(key, new HashSet<>(Arrays.asList("true", "是", "Yes")));
            } else if ("NUMBER".equals(type)) {
                ctx.values.put("form." + key, "12500");
            } else if ("DATE".equals(type)) {
                ctx.values.put("form." + key, today);
            } else if ("DATE_RANGE".equals(type)) {
                ctx.values.put("form." + key, today + " ~ " + today);
            } else if ("DATETIME_RANGE".equals(type)) {
                ctx.values.put("form." + key, today + " 09:00 ~ " + today + " 18:00");
            } else if ("USER_PICKER".equals(type) || "USER".equals(type)) {
                boolean ja = lang != null && lang.toLowerCase(Locale.ROOT).startsWith("ja");
                boolean vi = lang != null && lang.toLowerCase(Locale.ROOT).startsWith("vi");
                ctx.values.put("form." + key, zh ? "林美華" : ja ? "佐藤花子" : vi ? "Nguyễn Minh" : "Grace Lin");
            } else if ("TARGET_PICKER".equals(type)) {
                boolean ja = lang != null && lang.toLowerCase(Locale.ROOT).startsWith("ja");
                ctx.values.put("form." + key, zh ? "研發部, 林美華" : ja ? "開発部, 佐藤花子" : "R&D Dept, Grace Lin");
            } else {
                ctx.values.put("form." + key, (zh ? "範例：" : "Sample: ") + label);
            }
        }

        JsonArray stepsArr = WorkflowFormUtil.parseArrayOrEmpty(stepsJson);
        List<Map<String, String>> loopSteps = new ArrayList<>();
        List<RouteStepDto> sampleStepDtos = new ArrayList<>();
        long nowMs = System.currentTimeMillis();
        for (int i = 0; i < stepsArr.size(); i++) {
            JsonObject st = stepsArr.getJsonObject(i);
            String sName = st.getString("name", "Step " + (i + 1));
            String signer = zh ? ("核決主管" + (i + 1)) : ("Approver " + (i + 1));
            String title = zh ? "經理" : "Manager";
            String action = localizeTransition("VALIDATED", lang);
            String comment = zh ? "同意核准（測試資料）" : "Approved (Sample)";

            String prefix = "step." + (i + 1) + ".";
            ctx.values.put(prefix + "name", sName);
            ctx.values.put(prefix + "signer", signer);
            ctx.values.put(prefix + "signer_title", title);
            ctx.values.put(prefix + "action", action);
            ctx.values.put(prefix + "date", today);
            ctx.values.put(prefix + "datetime", now);
            ctx.values.put(prefix + "comment", comment);

            Map<String, String> item = new HashMap<>();
            item.put("index", String.valueOf(i + 1));
            item.put("step_name", sName);
            item.put("name", sName);
            item.put("signer", signer);
            item.put("signer_title", title);
            item.put("action", action);
            item.put("date", today);
            item.put("datetime", now);
            item.put("comment", comment);
            loopSteps.add(item);

            RouteStepDto dto = new RouteStepDto();
            dto.setName(sName);
            com.sismics.docs.core.constant.RouteStepType stepTypeEnum;
            try {
                stepTypeEnum = com.sismics.docs.core.constant.RouteStepType.valueOf(st.getString("type", "VALIDATE"));
            } catch (Exception ignored) {
                stepTypeEnum = com.sismics.docs.core.constant.RouteStepType.VALIDATE;
            }
            dto.setType(stepTypeEnum);
            dto.setTargetName(signer);
            dto.setValidatorUserName(signer);
            dto.setTransition("VALIDATED");
            dto.setEndDateTimestamp(nowMs);
            dto.setComment(comment);
            sampleStepDtos.add(dto);
        }
        ctx.lists.put("steps", loopSteps);

        DocumentDto sampleDoc = new DocumentDto();
        sampleDoc.setId("SAMPLE-DOC");
        sampleDoc.setTitle(ctx.values.get("sys.doc_title"));

        RouteDto sampleRoute = new RouteDto();
        sampleRoute.setId("SAMPLE-0001");
        sampleRoute.setName(Strings.nullToEmpty(routeModelName));
        sampleRoute.setVersion(1);
        sampleRoute.setCreateTimestamp(nowMs);
        sampleRoute.setCreatorName(ctx.values.get("sys.initiator_name"));
        sampleRoute.setCreatorUsername("alex.wang");
        sampleRoute.setDepartmentName(ctx.values.get("sys.initiator_dept"));
        sampleRoute.setHeader(Strings.nullToEmpty(header));
        sampleRoute.setFooter(Strings.nullToEmpty(footer));

        WorkflowPdfExportService.RoundRecord roundRecord =
                new WorkflowPdfExportService.RoundRecord(1, sampleRoute, "COMPLETED", sampleStepDtos);
        return new SamplePreviewBundle(ctx, sampleDoc, roundRecord);
    }

    public static class SamplePreviewBundle {
        public final TemplateContext context;
        public final DocumentDto document;
        public final WorkflowPdfExportService.RoundRecord roundRecord;

        public SamplePreviewBundle(TemplateContext context, DocumentDto document, WorkflowPdfExportService.RoundRecord roundRecord) {
            this.context = context;
            this.document = document;
            this.roundRecord = roundRecord;
        }
    }

    private static boolean isAutoSkippedComment(String comment) {
        return "AUTO_SKIPPED_SAME_REVIEWER".equals(comment)
                || "AUTO_SKIPPED_NO_TARGET".equals(comment)
                || "AUTO_SKIPPED_CONDITION".equals(comment)
                || "AUTO_SKIPPED_PARALLEL_ANY".equals(comment)
                || (comment != null && comment.startsWith("AUTO_DELEGATION_SKIPPED_"));
    }

    private static String formatDelegationStepComment(String rawComment, String lang,
                                                      UserDao userDao, Map<String, User> userCache) {
        if (Strings.isNullOrEmpty(rawComment)) {
            return "";
        }
        String l = lang == null ? "en" : lang.toLowerCase(Locale.ROOT);
        boolean zhTw = l.startsWith("zh_tw") || l.startsWith("zh-tw") || l.equals("zh");
        boolean zhCn = l.startsWith("zh_cn") || l.startsWith("zh-cn");
        boolean ja = l.startsWith("ja");
        boolean vi = l.startsWith("vi");

        if ("AUTO_DELEGATION_SKIPPED_NO_DELEGATE".equals(rawComment)) {
            return zhTw ? "系統自動略過（發起人尚未設定有效代理人）"
                    : zhCn ? "系统自动跳过（发起人尚未设置有效代理人）"
                    : ja ? "自動スキップ（起票者に有効な代理人が設定されていません）"
                    : vi ? "Tự động bỏ qua (người khởi tạo chưa thiết lập người ủy quyền hợp lệ)"
                    : "Auto-skipped (initiator has no configured delegate)";
        }
        if ("AUTO_DELEGATION_SKIPPED_NO_DATE".equals(rawComment)) {
            return zhTw ? "系統自動略過（表單未填寫有效的代理日期區間）"
                    : zhCn ? "系统自动跳过（表单未填写有效的代理日期区间）"
                    : ja ? "自動スキップ（有効な代理期間が入力されていません）"
                    : vi ? "Tự động bỏ qua (chưa nhập khoảng thời gian ủy quyền hợp lệ)"
                    : "Auto-skipped (no valid delegation date range provided)";
        }
        if ("AUTO_DELEGATION_SKIPPED_ADMIN".equals(rawComment)) {
            return zhTw ? "系統自動略過（管理者或停用帳號不適用自動代理）"
                    : zhCn ? "系统自动跳过（管理员或停用账号不适用自动代理）"
                    : ja ? "自動スキップ（管理者または無効アカウントは対象外）"
                    : vi ? "Tự động bỏ qua (tài khoản quản trị hoặc đã vô hiệu hóa không áp dụng)"
                    : "Auto-skipped (administrators or inactive accounts are ineligible)";
        }
        if (rawComment.startsWith("AUTO_DELEGATION_SKIPPED_NOT_LISTED|")) {
            String rawUser = rawComment.substring("AUTO_DELEGATION_SKIPPED_NOT_LISTED|".length()).trim();
            User u = lookupUser(userDao, userCache, rawUser);
            String display = (u != null && !Strings.isNullOrEmpty(u.getName())) ? u.getName() : rawUser;
            return zhTw ? "系統自動略過（指定對象 " + display + " 非發起人預先設定之代理人）"
                    : zhCn ? "系统自动跳过（指定对象 " + display + " 非发起人预先设置的代理人）"
                    : ja ? "自動スキップ（指定された " + display + " は事前登録済みの代理人ではありません）"
                    : vi ? "Tự động bỏ qua (" + display + " không nằm trong danh sách người ủy quyền đã thiết lập)"
                    : "Auto-skipped (specified user " + display + " is not in initiator's pre-configured delegates)";
        }
        if (rawComment.startsWith("AUTO_DELEGATION_ACTIVATED|")) {
            String rest = rawComment.substring("AUTO_DELEGATION_ACTIVATED|".length());
            int sep = rest.indexOf('|');
            String csvUsers = sep >= 0 ? rest.substring(0, sep) : rest;
            String period = sep >= 0 ? rest.substring(sep + 1) : "";
            StringBuilder formattedUsers = new StringBuilder();
            for (String token : csvUsers.split(",")) {
                String trimmed = token.trim();
                if (trimmed.isEmpty()) continue;
                if (formattedUsers.length() > 0) formattedUsers.append(", ");
                User u = lookupUser(userDao, userCache, trimmed);
                formattedUsers.append(u != null && !Strings.isNullOrEmpty(u.getName()) ? u.getName() : trimmed);
            }
            String usersStr = formattedUsers.toString();
            return zhTw ? "系統自動啟用職務代理人：" + usersStr + "（" + period + "）"
                    : zhCn ? "系统自动启用职务代理人：" + usersStr + "（" + period + "）"
                    : ja ? "代理人を自動有効化しました：" + usersStr + "（" + period + "）"
                    : vi ? "Đã tự động kích hoạt người ủy quyền: " + usersStr + " (" + period + ")"
                    : "Auto-activated delegate(s): " + usersStr + " (" + period + ")";
        }
        return rawComment;
    }

    private static User lookupUser(UserDao userDao, Map<String, User> cache, String username) {
        if (cache.containsKey(username)) {
            return cache.get(username);
        }
        try {
            User u = userDao.getActiveByUsername(username);
            cache.put(username, u);
            return u;
        } catch (Exception e) {
            cache.put(username, null);
            return null;
        }
    }

    private static String jsonScalarToString(JsonValue v) {
        if (v == null || v.getValueType() == JsonValue.ValueType.NULL) return "";
        switch (v.getValueType()) {
            case STRING:
                return ((jakarta.json.JsonString) v).getString();
            case NUMBER:
                return v.toString();
            case TRUE:
                return "true";
            case FALSE:
                return "false";
            default:
                return v.toString();
        }
    }

    private static String localizeSkipped(String lang) {
        String l = lang == null ? "en" : lang.toLowerCase(Locale.ROOT);
        if (l.startsWith("zh_tw") || l.startsWith("zh-tw") || l.equals("zh")) return "(略過)";
        if (l.startsWith("zh_cn") || l.startsWith("zh-cn")) return "(跳过)";
        if (l.startsWith("ja")) return "(スキップ)";
        if (l.startsWith("vi")) return "(Bỏ qua)";
        return "(Skipped)";
    }

    private static String localizeStatus(String status, String lang) {
        String s = Strings.nullToEmpty(status).toUpperCase(Locale.ROOT);
        String l = lang == null ? "en" : lang.toLowerCase(Locale.ROOT);
        boolean zhTw = l.startsWith("zh_tw") || l.startsWith("zh-tw") || l.equals("zh");
        boolean zhCn = l.startsWith("zh_cn") || l.startsWith("zh-cn");
        boolean ja = l.startsWith("ja");
        boolean vi = l.startsWith("vi");
        switch (s) {
            case "COMPLETED":
            case "APPROVED":
                return zhTw ? "已核准" : zhCn ? "已批准" : ja ? "承認済み" : vi ? "Đã phê duyệt" : "Approved";
            case "REJECTED":
                return zhTw ? "已駁回" : zhCn ? "已驳回" : ja ? "却下" : vi ? "Đã từ chối" : "Rejected";
            case "CANCELLED":
                return zhTw ? "已取消" : zhCn ? "已取消" : ja ? "キャンセル" : vi ? "Đã hủy" : "Cancelled";
            default:
                return zhTw ? "進行中" : zhCn ? "进行中" : ja ? "進行中" : vi ? "Đang xử lý" : "In Progress";
        }
    }

    private static String localizeTransition(String transition, String lang) {
        String t = Strings.nullToEmpty(transition).toUpperCase(Locale.ROOT);
        String l = lang == null ? "en" : lang.toLowerCase(Locale.ROOT);
        boolean zhTw = l.startsWith("zh_tw") || l.startsWith("zh-tw") || l.equals("zh");
        boolean zhCn = l.startsWith("zh_cn") || l.startsWith("zh-cn");
        boolean ja = l.startsWith("ja");
        boolean vi = l.startsWith("vi");
        switch (t) {
            case "VALIDATED":
                return zhTw ? "核准" : zhCn ? "批准" : ja ? "承認" : vi ? "Phê duyệt" : "Approved";
            case "REJECTED":
                return zhTw ? "駁回" : zhCn ? "驳回" : ja ? "却下" : vi ? "Từ chối" : "Rejected";
            case "RETURNED":
                return zhTw ? "退回" : zhCn ? "退回" : ja ? "差戻し" : vi ? "Trả lại" : "Returned";
            case "CANCELLED":
                return zhTw ? "取消" : zhCn ? "取消" : ja ? "キャンセル" : vi ? "Hủy" : "Cancelled";
            case "ACTIVATED":
                return zhTw ? "已啟用代理" : zhCn ? "已启用代理" : ja ? "代理有効化済" : vi ? "Đã kích hoạt đại diện" : "Delegation Activated";
            case "NOTIFIED":
                return zhTw ? "已通知" : zhCn ? "已通知" : ja ? "通知済" : vi ? "Đã thông báo" : "Notified";
            default:
                return t;
        }
    }

    /**
     * Generates a clean, A4 business-style starter .docx blank form template from a workflow model's
     * name and form fields JSON (no signature box — approval history is appended on a new PDF page).
     */
    public void generateStarterDocx(String modelName, String formFieldsJson, String locale, OutputStream out) throws IOException {
        String l = locale == null ? "en" : locale.toLowerCase(Locale.ROOT);
        boolean zhTw = l.startsWith("zh_tw") || l.startsWith("zh-tw") || l.equals("zh");
        boolean zhCn = l.startsWith("zh_cn") || l.startsWith("zh-cn");
        boolean ja = l.startsWith("ja");
        boolean vi = l.startsWith("vi");

        String lblDocTitle = zhTw ? "文件標題" : zhCn ? "文件标题" : ja ? "文書タイトル" : vi ? "Tiêu đề" : "Document Title";
        String lblInitiator = zhTw ? "申請人" : zhCn ? "申请人" : ja ? "申請者" : vi ? "Người đề xuất" : "Initiator";
        String lblDept = zhTw ? "申請部門" : zhCn ? "申请部门" : ja ? "申請部署" : vi ? "Phòng ban" : "Department";
        String lblStartDate = zhTw ? "申請日期" : zhCn ? "申请日期" : ja ? "申請日" : vi ? "Ngày tạo" : "Start Date";
        String lblStatus = zhTw ? "案件狀態" : zhCn ? "案件状态" : ja ? "ステータス" : vi ? "Trạng thái" : "Status";
        String lblEndDate = zhTw ? "結案日期" : zhCn ? "结案日期" : ja ? "完了日" : vi ? "Ngày hoàn tất" : "Completed Date";
        String lblFormSection = zhTw ? "表單內容" : zhCn ? "表单内容" : ja ? "フォーム内容" : vi ? "Nội dung biểu mẫu" : "Form Details";

        try (XWPFDocument doc = new XWPFDocument()) {
            doc.createStyles();

            // Explicit A4 page size & 2cm margins
            org.openxmlformats.schemas.wordprocessingml.x2006.main.CTBody body = doc.getDocument().getBody();
            org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSectPr sectPr =
                    body.isSetSectPr() ? body.getSectPr() : body.addNewSectPr();
            org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPageSz pgSz =
                    sectPr.isSetPgSz() ? sectPr.getPgSz() : sectPr.addNewPgSz();
            pgSz.setW(java.math.BigInteger.valueOf(11906));
            pgSz.setH(java.math.BigInteger.valueOf(16838));
            org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPageMar mar =
                    sectPr.isSetPgMar() ? sectPr.getPgMar() : sectPr.addNewPgMar();
            mar.setTop(java.math.BigInteger.valueOf(1134));
            mar.setBottom(java.math.BigInteger.valueOf(1134));
            mar.setLeft(java.math.BigInteger.valueOf(1134));
            mar.setRight(java.math.BigInteger.valueOf(1134));

            // Header (includes optional {{sys.header}} + route/case ref)
            XWPFHeader header = doc.createHeader(org.apache.poi.wp.usermodel.HeaderFooterType.DEFAULT);
            XWPFParagraph hp = header.createParagraph();
            hp.setAlignment(org.apache.poi.xwpf.usermodel.ParagraphAlignment.CENTER);
            XWPFRun hrTop = hp.createRun();
            hrTop.setBold(true);
            hrTop.setFontSize(9);
            hrTop.setColor("334155");
            hrTop.setText("{{sys.header}}");
            XWPFParagraph hpSub = header.createParagraph();
            hpSub.setAlignment(org.apache.poi.xwpf.usermodel.ParagraphAlignment.RIGHT);
            XWPFRun hr = hpSub.createRun();
            hr.setFontSize(8);
            hr.setColor("64748B");
            hr.setText("{{sys.route_name}}   |   {{sys.case_id}}");

            // Footer (includes optional {{sys.footer}}; page numbers x/y are stamped automatically by PDF export)
            XWPFFooter footer = doc.createFooter(org.apache.poi.wp.usermodel.HeaderFooterType.DEFAULT);
            XWPFParagraph fp = footer.createParagraph();
            fp.setAlignment(org.apache.poi.xwpf.usermodel.ParagraphAlignment.LEFT);
            XWPFRun fr = fp.createRun();
            fr.setFontSize(8.5);
            fr.setColor("475569");
            fr.setText("{{sys.footer}}");

            // Main Title
            XWPFParagraph titleP = doc.createParagraph();
            titleP.setAlignment(org.apache.poi.xwpf.usermodel.ParagraphAlignment.CENTER);
            titleP.setSpacingAfter(180);
            XWPFRun titleR = titleP.createRun();
            titleR.setBold(true);
            titleR.setFontSize(16);
            titleR.setColor("1E3A5F");
            titleR.setText(Strings.isNullOrEmpty(modelName) ? "{{sys.route_name}}" : modelName);

            // 4-column Case Metadata Table (total width ~9638 twips)
            XWPFTable metaTable = doc.createTable(3, 4);
            configureTableGridAndBorders(metaTable, new long[]{1650, 3169, 1650, 3169});
            setStyledCell(metaTable.getRow(0).getCell(0), lblDocTitle, true, "F1F5F9");
            setStyledCell(metaTable.getRow(0).getCell(1), "{{sys.doc_title}}", false, null);
            setStyledCell(metaTable.getRow(0).getCell(2), lblStartDate, true, "F1F5F9");
            setStyledCell(metaTable.getRow(0).getCell(3), "{{sys.start_date}}", false, null);

            setStyledCell(metaTable.getRow(1).getCell(0), lblInitiator, true, "F1F5F9");
            setStyledCell(metaTable.getRow(1).getCell(1), "{{sys.initiator_name}}", false, null);
            setStyledCell(metaTable.getRow(1).getCell(2), lblDept, true, "F1F5F9");
            setStyledCell(metaTable.getRow(1).getCell(3), "{{sys.initiator_dept}}", false, null);

            setStyledCell(metaTable.getRow(2).getCell(0), lblStatus, true, "F1F5F9");
            setStyledCell(metaTable.getRow(2).getCell(1), "{{sys.status}}", false, null);
            setStyledCell(metaTable.getRow(2).getCell(2), lblEndDate, true, "F1F5F9");
            setStyledCell(metaTable.getRow(2).getCell(3), "{{sys.end_date}}", false, null);

            // Form Fields
            JsonArray fields = WorkflowFormUtil.parseArrayOrEmpty(formFieldsJson);
            List<JsonObject> scalarFields = new ArrayList<>();
            List<JsonObject> gridFields = new ArrayList<>();
            for (int i = 0; i < fields.size(); i++) {
                JsonObject f = fields.getJsonObject(i);
                String key = f.getString("key", "");
                String type = f.getString("type", "");
                if (key.isEmpty() || "LABEL".equals(type)) continue;
                if ("GRID".equals(type)) {
                    gridFields.add(f);
                } else {
                    scalarFields.add(f);
                }
            }

            if (!scalarFields.isEmpty()) {
                XWPFParagraph secP = doc.createParagraph();
                secP.setSpacingBefore(220);
                secP.setSpacingAfter(80);
                XWPFRun secR = secP.createRun();
                secR.setBold(true);
                secR.setFontSize(11);
                secR.setColor("1E3A5F");
                secR.setText(lblFormSection);

                XWPFTable formTable = doc.createTable(scalarFields.size(), 2);
                configureTableGridAndBorders(formTable, new long[]{2700, 6938});
                for (int i = 0; i < scalarFields.size(); i++) {
                    JsonObject f = scalarFields.get(i);
                    String key = f.getString("key", "");
                    String label = f.getString("label", key);
                    String type = f.getString("type", "");
                    String valueExpr = "{{form." + key + "}}";
                    if (("SELECT".equals(type) || "CHECKBOX_GROUP".equals(type))
                            && f.containsKey("options")
                            && f.get("options").getValueType() == JsonValue.ValueType.ARRAY) {
                        JsonArray opts = f.getJsonArray("options");
                        if (!opts.isEmpty() && opts.size() <= 8) {
                            StringBuilder sb = new StringBuilder();
                            for (int oi = 0; oi < opts.size(); oi++) {
                                String opt = jsonScalarToString(opts.get(oi)).trim();
                                if (opt.isEmpty()) continue;
                                if (sb.length() > 0) sb.append("   ");
                                sb.append("{{form.").append(key).append(".check:").append(opt).append("}} ").append(opt);
                            }
                            if (sb.length() > 0) valueExpr = sb.toString();
                        }
                    }
                    setStyledCell(formTable.getRow(i).getCell(0), label, true, "F1F5F9");
                    setStyledCell(formTable.getRow(i).getCell(1), valueExpr, false, null);
                }
            }

            // Dedicated tables for each GRID field
            for (JsonObject gf : gridFields) {
                String gKey = gf.getString("key", "");
                String gLabel = gf.getString("label", gKey);
                JsonArray cols = (gf.containsKey("columns") && gf.get("columns").getValueType() == JsonValue.ValueType.ARRAY)
                        ? gf.getJsonArray("columns") : null;
                if (cols == null || cols.isEmpty()) continue;

                XWPFParagraph gp = doc.createParagraph();
                gp.setSpacingBefore(220);
                gp.setSpacingAfter(80);
                XWPFRun gr = gp.createRun();
                gr.setBold(true);
                gr.setFontSize(11);
                gr.setColor("1E3A5F");
                gr.setText(gLabel);

                int colCount = cols.size() + 1; // # + columns
                XWPFTable gridTable = doc.createTable(2, colCount);
                long[] widths = new long[colCount];
                widths[0] = 638;
                long each = (9638L - 638L) / cols.size();
                for (int ci = 0; ci < cols.size(); ci++) {
                    widths[ci + 1] = each;
                }
                configureTableGridAndBorders(gridTable, widths);

                setStyledCell(gridTable.getRow(0).getCell(0), "#", true, "F1F5F9");
                setStyledCell(gridTable.getRow(1).getCell(0), "{{#form." + gKey + "}}{{index}}", false, null);
                for (int ci = 0; ci < cols.size(); ci++) {
                    JsonObject col = cols.getJsonObject(ci);
                    String ck = col.getString("key", "");
                    String cl = col.getString("label", ck);
                    setStyledCell(gridTable.getRow(0).getCell(ci + 1), cl, true, "F1F5F9");
                    String cellExpr = "{{" + ck + "}}";
                    if (ci == cols.size() - 1) {
                        cellExpr += "{{/form." + gKey + "}}";
                    }
                    setStyledCell(gridTable.getRow(1).getCell(ci + 1), cellExpr, false, null);
                }
            }

            doc.write(out);
        }
    }

    private static void configureTableGridAndBorders(XWPFTable table, long[] colWidthsTwips) {
        org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTbl ctTbl = table.getCTTbl();
        org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblPr tblPr =
                ctTbl.getTblPr() != null ? ctTbl.getTblPr() : ctTbl.addNewTblPr();
        long totalW = 0;
        for (long w : colWidthsTwips) totalW += w;
        org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblWidth tblW =
                tblPr.isSetTblW() ? tblPr.getTblW() : tblPr.addNewTblW();
        tblW.setType(org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblWidth.DXA);
        tblW.setW(java.math.BigInteger.valueOf(totalW));

        org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblBorders borders =
                tblPr.isSetTblBorders() ? tblPr.getTblBorders() : tblPr.addNewTblBorders();
        applyThinBorder(borders.isSetTop() ? borders.getTop() : borders.addNewTop());
        applyThinBorder(borders.isSetBottom() ? borders.getBottom() : borders.addNewBottom());
        applyThinBorder(borders.isSetLeft() ? borders.getLeft() : borders.addNewLeft());
        applyThinBorder(borders.isSetRight() ? borders.getRight() : borders.addNewRight());
        applyThinBorder(borders.isSetInsideH() ? borders.getInsideH() : borders.addNewInsideH());
        applyThinBorder(borders.isSetInsideV() ? borders.getInsideV() : borders.addNewInsideV());

        org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblGrid grid =
                ctTbl.getTblGrid() != null ? ctTbl.getTblGrid() : ctTbl.addNewTblGrid();
        while (grid.sizeOfGridColArray() > 0) {
            grid.removeGridCol(0);
        }
        for (long w : colWidthsTwips) {
            grid.addNewGridCol().setW(java.math.BigInteger.valueOf(w));
        }
        for (XWPFTableRow row : table.getRows()) {
            for (int c = 0; c < colWidthsTwips.length && c < row.getTableCells().size(); c++) {
                XWPFTableCell cell = row.getCell(c);
                org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTcPr tcPr =
                        cell.getCTTc().isSetTcPr() ? cell.getCTTc().getTcPr() : cell.getCTTc().addNewTcPr();
                org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblWidth cw =
                        tcPr.isSetTcW() ? tcPr.getTcW() : tcPr.addNewTcW();
                cw.setType(org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblWidth.DXA);
                cw.setW(java.math.BigInteger.valueOf(colWidthsTwips[c]));
            }
        }
    }

    private static void applyThinBorder(org.openxmlformats.schemas.wordprocessingml.x2006.main.CTBorder border) {
        border.setVal(org.openxmlformats.schemas.wordprocessingml.x2006.main.STBorder.SINGLE);
        border.setSz(java.math.BigInteger.valueOf(4));
        border.setSpace(java.math.BigInteger.ZERO);
        border.setColor("CBD5E1");
    }

    private static void setStyledCell(XWPFTableCell cell, String text, boolean bold, String fillHex) {
        if (fillHex != null) {
            cell.setColor(fillHex);
        }
        org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTcPr tcPr =
                cell.getCTTc().isSetTcPr() ? cell.getCTTc().getTcPr() : cell.getCTTc().addNewTcPr();
        org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTcMar mar =
                tcPr.isSetTcMar() ? tcPr.getTcMar() : tcPr.addNewTcMar();
        mar.addNewTop().setW(java.math.BigInteger.valueOf(80));
        mar.addNewBottom().setW(java.math.BigInteger.valueOf(80));
        mar.addNewLeft().setW(java.math.BigInteger.valueOf(110));
        mar.addNewRight().setW(java.math.BigInteger.valueOf(110));

        XWPFParagraph p = cell.getParagraphs().isEmpty() ? cell.addParagraph() : cell.getParagraphs().get(0);
        p.setSpacingBefore(0);
        p.setSpacingAfter(0);
        XWPFRun r = p.createRun();
        r.setBold(bold);
        r.setFontSize(10);
        r.setColor(bold ? "334155" : "0F172A");
        r.setText(Strings.nullToEmpty(text));
    }
}

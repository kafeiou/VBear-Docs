package com.sismics.docs.core.service;

import com.google.common.base.Strings;
import com.lowagie.text.Chunk;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.FontFactory;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.ColumnText;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfPageEventHelper;
import com.lowagie.text.pdf.PdfTemplate;
import com.lowagie.text.pdf.PdfWriter;
import com.sismics.docs.core.constant.RouteStepType;
import com.sismics.docs.core.dao.dto.DocumentDto;
import com.sismics.docs.core.dao.dto.RouteDto;
import com.sismics.docs.core.dao.dto.RouteStepDto;
import com.sismics.docs.core.model.jpa.File;
import com.sismics.docs.core.util.PdfUtil;
import com.sismics.docs.core.util.WorkflowFormUtil;

import jakarta.json.JsonArray;
import jakarta.json.JsonObject;

import java.awt.Color;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * Generates an immutable audit-ready PDF summarizing a document's workflow rounds,
 * model versions, attached file versions, step decisions, and full reviewer comments.
 */
public class WorkflowPdfExportService {

    public static class RoundRecord {
        public final int roundNumber;
        public final RouteDto route;
        public final String status;
        public final List<RouteStepDto> steps;

        public RoundRecord(int roundNumber, RouteDto route, String status, List<RouteStepDto> steps) {
            this.roundNumber = roundNumber;
            this.route = route;
            this.status = status;
            this.steps = steps;
        }
    }

    public void exportPdf(DocumentDto document,
                          List<File> files,
                          List<RoundRecord> rounds,
                          String exportedBy,
                          String lang,
                          Integer tzOffsetMinutes,
                          OutputStream out) throws Exception {
        PdfUtil.registerFonts();
        Map<String, String> l = getLabels(lang);

        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm");
        if (tzOffsetMinutes != null) {
            // JS getTimezoneOffset() is minutes behind UTC (e.g. -480 for UTC+8)
            int offsetMs = -tzOffsetMinutes * 60 * 1000;
            TimeZone tz = TimeZone.getTimeZone("GMT");
            tz.setRawOffset(offsetMs);
            sdf.setTimeZone(tz);
        }

        Font titleFont = FontFactory.getFont(PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, 16f, Font.BOLD, new Color(30, 58, 95));
        Font sectionFont = FontFactory.getFont(PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, 11f, Font.BOLD, Color.WHITE);
        Font metaLabelFont = FontFactory.getFont(PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, 9f, Font.BOLD, new Color(51, 65, 85));
        Font metaValFont = FontFactory.getFont(PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, 9f, Font.NORMAL, new Color(15, 23, 42));
        Font thFont = FontFactory.getFont(PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, 8.5f, Font.BOLD, new Color(30, 41, 59));
        Font tdFont = FontFactory.getFont(PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, 8.5f, Font.NORMAL, new Color(30, 41, 59));
        Font tdBoldFont = FontFactory.getFont(PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, 8.5f, Font.BOLD, new Color(30, 41, 59));
        Font headerFont = FontFactory.getFont(PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, 11f, Font.BOLD, new Color(30, 41, 59));
        Font footerFont = FontFactory.getFont(PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, 9.5f, Font.NORMAL, new Color(51, 65, 85));

        // Resolve repeating page header/footer from exported rounds
        String pageHeader = "";
        String pageFooter = "";
        if (rounds != null) {
            for (RoundRecord rec : rounds) {
                if (pageHeader.isEmpty() && !Strings.isNullOrEmpty(rec.route.getHeader())) {
                    pageHeader = rec.route.getHeader().trim();
                }
                if (pageFooter.isEmpty() && !Strings.isNullOrEmpty(rec.route.getFooter())) {
                    pageFooter = rec.route.getFooter().trim();
                }
            }
        }
        int headerLines = pageHeader.isEmpty() ? 0 : Math.min(pageHeader.split("\\r?\\n").length, 5);
        int footerLines = pageFooter.isEmpty() ? 1 : Math.min(pageFooter.split("\\r?\\n").length, 5);
        float topMargin = headerLines == 0 ? 30f : (26f + headerLines * 15f + 14f);
        float bottomMargin = 26f + footerLines * 14f + 14f;

        boolean useLandscape = hasWideGrid(rounds, 6);
        Rectangle pageRect = useLandscape
                ? new Rectangle(PageSize.A4.getHeight(), PageSize.A4.getWidth())
                : PageSize.A4;
        com.lowagie.text.Document pdfDoc = new com.lowagie.text.Document(
                pageRect, 28f, 28f, topMargin, bottomMargin);
        PdfWriter writer = PdfWriter.getInstance(pdfDoc, out);
        writer.setPageEvent(new HeaderFooterPageEvent(pageHeader, pageFooter, headerFont, footerFont));
        pdfDoc.open();

        // Title
        Paragraph title = new Paragraph(l.get("title"), titleFont);
        title.setSpacingAfter(10f);
        pdfDoc.add(title);

        // Document metadata table
        PdfPTable metaTable = new PdfPTable(new float[]{1.8f, 4.2f, 1.8f, 3.2f});
        metaTable.setWidthPercentage(100f);
        metaTable.setSpacingAfter(10f);
        addMetaRow(metaTable, l.get("doc_title"), Strings.nullToEmpty(document.getTitle()),
                l.get("exported_at"), sdf.format(new Date()), metaLabelFont, metaValFont);
        addMetaRow(metaTable, l.get("doc_id"), Strings.nullToEmpty(document.getId()),
                l.get("exported_by"), Strings.nullToEmpty(exportedBy), metaLabelFont, metaValFont);

        // Attached files & version labels
        StringBuilder fileSummary = new StringBuilder();
        if (files != null && !files.isEmpty()) {
            for (int i = 0; i < files.size(); i++) {
                File f = files.get(i);
                if (i > 0) fileSummary.append("\n");
                fileSummary.append(Strings.nullToEmpty(f.getName()));
                if (!Strings.isNullOrEmpty(f.getVersionLabel())) {
                    fileSummary.append(" [").append(f.getVersionLabel()).append("]");
                } else if (f.getVersion() != null) {
                    fileSummary.append(" [v").append(f.getVersion() + 1).append("]");
                }
            }
        } else {
            fileSummary.append("-");
        }
        PdfPCell flLabel = new PdfPCell(new Phrase(l.get("files"), metaLabelFont));
        flLabel.setBackgroundColor(new Color(241, 245, 249));
        flLabel.setPadding(5f);
        flLabel.setBorderColor(new Color(203, 213, 225));
        metaTable.addCell(flLabel);

        PdfPCell flVal = new PdfPCell(new Phrase(fileSummary.toString(), metaValFont));
        flVal.setColspan(3);
        flVal.setPadding(5f);
        flVal.setBorderColor(new Color(203, 213, 225));
        metaTable.addCell(flVal);
        pdfDoc.add(metaTable);

        // Each workflow round
        com.sismics.docs.core.dao.GroupDao groupDao = new com.sismics.docs.core.dao.GroupDao();
        com.sismics.docs.core.dao.UserDao userDao = new com.sismics.docs.core.dao.UserDao();
        Map<String, String> localizedGroupCache = new HashMap<>();
        Map<String, String> userJobTitleCache = new HashMap<>();
        for (RoundRecord rec : rounds) {
            String creatorDisplay = formatUserWithTitle(rec.route.getCreatorName(), rec.route.getCreatorUsername(), userDao, userJobTitleCache);
            String deptDisplay = resolveLocalizedGroupName(rec.route.getDepartmentName(), lang, groupDao, localizedGroupCache);
            String deptSuffix = !Strings.isNullOrEmpty(deptDisplay)
                    ? ("   |   " + l.get("department") + ": " + deptDisplay)
                    : "";
            String roundHeaderText = String.format("#%d  %s (v%d)   |   %s: %s   |   %s: %s%s   |   %s: %s",
                    rec.roundNumber,
                    Strings.nullToEmpty(rec.route.getName()),
                    rec.route.getVersion(),
                    l.get("status"), translateStatus(l, rec.status),
                    l.get("initiator"), creatorDisplay,
                    deptSuffix,
                    l.get("started_at"), sdf.format(new Date(rec.route.getCreateTimestamp())));

            PdfPTable banner = new PdfPTable(1);
            banner.setWidthPercentage(100f);
            banner.setSpacingBefore(6f);
            banner.setSpacingAfter(0f);
            PdfPCell bCell = new PdfPCell(new Phrase(roundHeaderText, sectionFont));
            bCell.setBackgroundColor(bannerColor(rec.status));
            bCell.setPadding(6f);
            bCell.setBorderColor(bannerColor(rec.status));
            banner.addCell(bCell);
            pdfDoc.add(banner);

            String descPlain = htmlToPlainText(rec.route.getDescription());
            if (!descPlain.isEmpty()) {
                PdfPTable descTable = new PdfPTable(1);
                descTable.setWidthPercentage(100f);
                descTable.setSpacingAfter(4f);
                Phrase descPhrase = new Phrase();
                descPhrase.setLeading(14f);
                descPhrase.add(new Chunk(l.get("description") + ":\n", tdBoldFont));
                descPhrase.add(new Chunk(descPlain, tdFont));
                PdfPCell descCell = new PdfPCell(descPhrase);
                descCell.setBackgroundColor(new Color(248, 250, 252));
                descCell.setBorderColor(new Color(203, 213, 225));
                descCell.setPadding(6f);
                descCell.setLeading(0f, 1.35f);
                descTable.addCell(descCell);
                pdfDoc.add(descTable);
            }

            // Render initiation form fields & values if present
            JsonArray initFields = WorkflowFormUtil.parseArrayOrEmpty(rec.route.getFormFields());
            JsonObject initData = WorkflowFormUtil.parseObjectOrEmpty(rec.route.getFormData());
            if (!initFields.isEmpty()) {
                List<JsonObject> gridFields = new ArrayList<>();
                PdfPTable formTable = new PdfPTable(new float[]{2.5f, 7.5f});
                formTable.setWidthPercentage(100f);
                formTable.setSpacingAfter(4f);
                int scalarCount = 0;
                for (int fi = 0; fi < initFields.size(); fi++) {
                    JsonObject fDef = initFields.getJsonObject(fi);
                    String fType = fDef.getString("type", "");
                    if ("GRID".equals(fType)) {
                        gridFields.add(fDef);
                        continue;
                    }
                    if ("LABEL".equals(fType) && !fDef.getBoolean("show_in_pdf", true)) {
                        continue;
                    }
                    String fKey = fDef.getString("key", "");
                    String fLabel = fDef.getString("label", fKey);
                    String fVal = "LABEL".equals(fType)
                            ? WorkflowFormUtil.formatLabelContentForPdf(fDef.getString("content", ""))
                            : WorkflowFormUtil.formatFieldValue(fDef, initData.get(fKey), lang);

                    PdfPCell lc = new PdfPCell(new Phrase(fLabel, tdBoldFont));
                    lc.setBackgroundColor(new Color(241, 245, 249));
                    lc.setBorderColor(new Color(203, 213, 225));
                    lc.setPadding(5f);
                    formTable.addCell(lc);

                    PdfPCell vc = new PdfPCell(new Phrase(fVal, tdFont));
                    vc.setBorderColor(new Color(203, 213, 225));
                    vc.setPadding(5f);
                    vc.setLeading(0f, 1.3f);
                    formTable.addCell(vc);
                    scalarCount++;
                }
                if (scalarCount > 0) {
                    pdfDoc.add(formTable);
                }
                for (JsonObject gf : gridFields) {
                    addGridPdfTable(pdfDoc, gf, initData.get(gf.getString("key", "")), lang, thFont, tdFont, tdBoldFont);
                }
            }

            // Smart page break before approval history table if remaining space is tight
            if (writer.getVerticalPosition(true) < 180f) {
                pdfDoc.newPage();
            }

            PdfPTable stepsTable = new PdfPTable(new float[]{0.6f, 2.0f, 1.1f, 1.5f, 1.5f, 1.2f, 1.7f, 2.9f});
            stepsTable.setWidthPercentage(100f);
            stepsTable.setSpacingAfter(10f);

            String[] headers = new String[]{
                    "#", l.get("col_step"), l.get("col_type"), l.get("col_target"),
                    l.get("col_validator"), l.get("col_result"), l.get("col_date"), l.get("col_comment")
            };
            for (String h : headers) {
                PdfPCell hc = new PdfPCell(new Phrase(h, thFont));
                hc.setBackgroundColor(new Color(241, 245, 249));
                hc.setPadding(5f);
                hc.setBorderColor(new Color(203, 213, 225));
                hc.setHorizontalAlignment(Element.ALIGN_LEFT);
                stepsTable.addCell(hc);
            }

            int idx = 1;
            for (RouteStepDto step : rec.steps) {
                addCell(stepsTable, String.valueOf(idx++), tdFont, Element.ALIGN_CENTER);
                addCell(stepsTable, Strings.nullToEmpty(step.getName()), tdBoldFont, Element.ALIGN_LEFT);
                addCell(stepsTable, translateStepType(l, step.getType()), tdFont, Element.ALIGN_LEFT);
                String targetDisplay;
                if (com.sismics.docs.core.util.RoutingUtil.UNASSIGNED_TARGET_ID.equals(step.getTargetId())) {
                    targetDisplay = step.getEndDateTimestamp() != null ? "-" : l.get("unassigned");
                } else if ("GROUP".equals(step.getTargetType())) {
                    targetDisplay = resolveLocalizedGroupName(step.getTargetName(), lang, groupDao, localizedGroupCache);
                } else if ("USER".equals(step.getTargetType())) {
                    targetDisplay = formatUserWithTitle(null, step.getTargetName(), userDao, userJobTitleCache);
                } else {
                    targetDisplay = Strings.nullToEmpty(step.getTargetName());
                }
                addCell(stepsTable, targetDisplay, tdFont, Element.ALIGN_LEFT);
                String validatorDisplay = formatValidatorWithDelegation(step, l, userDao, userJobTitleCache);
                addCell(stepsTable, validatorDisplay, tdFont, Element.ALIGN_LEFT);
                String resText = Strings.isNullOrEmpty(step.getTransition())
                        ? l.get("status_pending")
                        : translateTransition(l, step.getTransition());
                addCell(stepsTable, resText, tdBoldFont, Element.ALIGN_LEFT);
                String endText = step.getEndDateTimestamp() == null ? "-" : sdf.format(new Date(step.getEndDateTimestamp()));
                addCell(stepsTable, endText, tdFont, Element.ALIGN_LEFT);

                // Combine step comment + NOTIFY read progress + any submitted step form fields
                StringBuilder commentAndForm = new StringBuilder();
                if (step.getType() == RouteStepType.NOTIFY && step.getEndDateTimestamp() != null) {
                    String readSummary = formatNotifyReadSummary(step.getId(), l);
                    if (!readSummary.isEmpty()) {
                        commentAndForm.append(readSummary);
                    }
                }
                if (!Strings.isNullOrEmpty(step.getComment())) {
                    if (commentAndForm.length() > 0) commentAndForm.append("\n");
                    if ("AUTO_SKIPPED_SAME_REVIEWER".equals(step.getComment())) {
                        commentAndForm.append(l.get("auto_skipped_note"));
                    } else if ("AUTO_SKIPPED_NO_TARGET".equals(step.getComment())) {
                        commentAndForm.append(l.get("auto_skipped_no_target"));
                    } else if ("AUTO_SKIPPED_CONDITION".equals(step.getComment())) {
                        commentAndForm.append(l.get("auto_skipped_condition"));
                    } else if ("AUTO_SKIPPED_PARALLEL_ANY".equals(step.getComment())) {
                        commentAndForm.append(l.get("auto_skipped_parallel_any"));
                    } else {
                        commentAndForm.append(formatLocalizedStepComment(step.getComment(), l, lang, groupDao, localizedGroupCache, userDao, userJobTitleCache));
                    }
                }
                JsonArray sFields = WorkflowFormUtil.parseArrayOrEmpty(step.getFormFields());
                JsonObject sData = WorkflowFormUtil.parseObjectOrEmpty(step.getFormData());
                if (!sFields.isEmpty()) {
                    for (int fi = 0; fi < sFields.size(); fi++) {
                        JsonObject fDef = sFields.getJsonObject(fi);
                        String fKey = fDef.getString("key", "");
                        String fType = fDef.getString("type", "");
                        if ("LABEL".equals(fType)) {
                            if (fDef.getBoolean("show_in_pdf", true)) {
                                String lblContent = WorkflowFormUtil.formatLabelContentForPdf(fDef.getString("content", ""));
                                if (!"-".equals(lblContent)) {
                                    if (commentAndForm.length() > 0) {
                                        commentAndForm.append("\n");
                                    }
                                    commentAndForm.append(fDef.getString("label", fKey))
                                            .append(": ")
                                            .append(lblContent);
                                }
                            }
                            continue;
                        }
                        if (!sData.isEmpty() && sData.containsKey(fKey) && !sData.isNull(fKey)) {
                            if (commentAndForm.length() > 0) {
                                commentAndForm.append("\n");
                            }
                            commentAndForm.append(fDef.getString("label", fKey))
                                    .append(": ")
                                    .append(WorkflowFormUtil.formatFieldValue(fDef, sData.get(fKey), lang));
                        }
                    }
                }
                JsonArray reassignLogs = WorkflowFormUtil.parseArrayOrEmpty(step.getReassignLog());
                if (!reassignLogs.isEmpty()) {
                    SimpleDateFormat compactSdf = new SimpleDateFormat("yyyyMMdd HH:mm");
                    for (int ri = 0; ri < reassignLogs.size(); ri++) {
                        JsonObject rl = reassignLogs.getJsonObject(ri);
                        if (commentAndForm.length() > 0) {
                            commentAndForm.append("\n--\n");
                        }
                        String atStr = rl.containsKey("at") ? compactSdf.format(new Date(rl.getJsonNumber("at").longValue())) : "";
                        String rawFromType = rl.getString("from_type", "");
                        String rawFromName = rl.getString("from_name", "");
                        String fromName;
                        if ("UNASSIGNED".equals(rawFromName)) {
                            fromName = l.get("unassigned");
                        } else if ("GROUP".equalsIgnoreCase(rawFromType)) {
                            fromName = resolveLocalizedGroupName(rawFromName, lang, groupDao, localizedGroupCache);
                        } else {
                            fromName = formatUserWithTitle(null, rawFromName, userDao, userJobTitleCache);
                        }
                        String rawToType = rl.getString("to_type", "");
                        String rawToName = rl.getString("to_name", "");
                        String toName = "GROUP".equalsIgnoreCase(rawToType)
                                ? resolveLocalizedGroupName(rawToName, lang, groupDao, localizedGroupCache)
                                : formatUserWithTitle(null, rawToName, userDao, userJobTitleCache);
                        String rReason = rl.getString("reason", "").trim();
                        String prefix = (lang != null && lang.toLowerCase(Locale.ROOT).startsWith("zh"))
                                ? "[改派]" : "[Reassigned]";
                        commentAndForm.append(prefix);
                        if (!atStr.isEmpty()) {
                            commentAndForm.append(" ").append(atStr);
                        }
                        commentAndForm.append("\n").append(fromName).append(" -> ").append(toName);
                        if (!rReason.isEmpty()) {
                            commentAndForm.append("\n").append(rReason);
                        }
                    }
                }
                addCell(stepsTable, commentAndForm.length() == 0 ? "-" : commentAndForm.toString(), tdFont, Element.ALIGN_LEFT);
            }
            pdfDoc.add(stepsTable);
        }

        // Append Landscape Flowchart page at the end using the latest round
        if (!rounds.isEmpty()) {
            RoundRecord lastRec = rounds.get(rounds.size() - 1);
            String initDisplay = formatUserWithTitle(lastRec.route.getCreatorName(), lastRec.route.getCreatorUsername(), userDao, userJobTitleCache);
            String initDate = sdf.format(new Date(lastRec.route.getCreateTimestamp()));
            addLandscapeFlowchartPage(pdfDoc, writer, tdFont.getBaseFont(), l, lang, initDisplay, initDate, lastRec.steps,
                    userDao, userJobTitleCache, groupDao, localizedGroupCache);
        }

        pdfDoc.close();
    }

    /**
     * Generates a standalone approval history PDF (without page numbers) intended to be merged
     * as new page(s) at the end of a DOCX-template-rendered PDF before unified x/y page stamping.
     */
    public void exportApprovalHistoryOnlyPdf(DocumentDto document,
                                             RoundRecord rec,
                                             String exportedBy,
                                             String lang,
                                             Integer tzOffsetMinutes,
                                             OutputStream out) throws Exception {
        PdfUtil.registerFonts();
        Map<String, String> l = getLabels(lang);

        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm");
        if (tzOffsetMinutes != null) {
            int offsetMs = -tzOffsetMinutes * 60 * 1000;
            TimeZone tz = TimeZone.getTimeZone("GMT");
            tz.setRawOffset(offsetMs);
            sdf.setTimeZone(tz);
        }

        Font titleFont = FontFactory.getFont(PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, 14f, Font.BOLD, new Color(30, 58, 95));
        Font sectionFont = FontFactory.getFont(PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, 10.5f, Font.BOLD, Color.WHITE);
        Font metaLabelFont = FontFactory.getFont(PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, 9f, Font.BOLD, new Color(51, 65, 85));
        Font metaValFont = FontFactory.getFont(PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, 9f, Font.NORMAL, new Color(15, 23, 42));
        Font thFont = FontFactory.getFont(PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, 8.5f, Font.BOLD, new Color(30, 41, 59));
        Font tdFont = FontFactory.getFont(PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, 8.5f, Font.NORMAL, new Color(30, 41, 59));
        Font tdBoldFont = FontFactory.getFont(PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, 8.5f, Font.BOLD, new Color(30, 41, 59));
        Font headerFont = FontFactory.getFont(PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, 11f, Font.BOLD, new Color(30, 41, 59));
        Font footerFont = FontFactory.getFont(PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, 9.5f, Font.NORMAL, new Color(51, 65, 85));

        String pageHeader = rec != null && rec.route != null && !Strings.isNullOrEmpty(rec.route.getHeader())
                ? rec.route.getHeader().trim() : "";
        String pageFooter = rec != null && rec.route != null && !Strings.isNullOrEmpty(rec.route.getFooter())
                ? rec.route.getFooter().trim() : "";
        int headerLines = pageHeader.isEmpty() ? 0 : Math.min(pageHeader.split("\\r?\\n").length, 5);
        int footerLines = pageFooter.isEmpty() ? 1 : Math.min(pageFooter.split("\\r?\\n").length, 5);
        float topMargin = headerLines == 0 ? 30f : (26f + headerLines * 15f + 14f);
        float bottomMargin = 26f + footerLines * 14f + 14f;

        com.lowagie.text.Document pdfDoc = new com.lowagie.text.Document(PageSize.A4, 28f, 28f, topMargin, bottomMargin);
        PdfWriter writer = PdfWriter.getInstance(pdfDoc, out);
        if (!pageHeader.isEmpty() || !pageFooter.isEmpty()) {
            writer.setPageEvent(new HeaderFooterNoPageNumEvent(pageHeader, pageFooter, headerFont, footerFont));
        }
        pdfDoc.open();

        Paragraph title = new Paragraph(l.get("title"), titleFont);
        title.setSpacingAfter(8f);
        pdfDoc.add(title);

        PdfPTable metaTable = new PdfPTable(new float[]{1.8f, 4.2f, 1.8f, 3.2f});
        metaTable.setWidthPercentage(100f);
        metaTable.setSpacingAfter(8f);
        addMetaRow(metaTable, l.get("doc_title"), document != null ? Strings.nullToEmpty(document.getTitle()) : "-",
                l.get("exported_at"), sdf.format(new Date()), metaLabelFont, metaValFont);
        addMetaRow(metaTable, l.get("doc_id"), document != null ? Strings.nullToEmpty(document.getId()) : "-",
                l.get("exported_by"), Strings.nullToEmpty(exportedBy), metaLabelFont, metaValFont);
        pdfDoc.add(metaTable);

        com.sismics.docs.core.dao.GroupDao groupDao = new com.sismics.docs.core.dao.GroupDao();
        com.sismics.docs.core.dao.UserDao userDao = new com.sismics.docs.core.dao.UserDao();
        Map<String, String> localizedGroupCache = new HashMap<>();
        Map<String, String> userJobTitleCache = new HashMap<>();

        String creatorDisplay = formatUserWithTitle(rec.route.getCreatorName(), rec.route.getCreatorUsername(), userDao, userJobTitleCache);
        String deptDisplay = resolveLocalizedGroupName(rec.route.getDepartmentName(), lang, groupDao, localizedGroupCache);
        String deptSuffix = !Strings.isNullOrEmpty(deptDisplay)
                ? ("   |   " + l.get("department") + ": " + deptDisplay)
                : "";
        long createTs = rec.route.getCreateTimestamp() == null ? System.currentTimeMillis() : rec.route.getCreateTimestamp();
        String roundHeaderText = String.format("#%d  %s (v%d)   |   %s: %s   |   %s: %s%s   |   %s: %s",
                rec.roundNumber,
                Strings.nullToEmpty(rec.route.getName()),
                rec.route.getVersion(),
                l.get("status"), translateStatus(l, rec.status),
                l.get("initiator"), creatorDisplay,
                deptSuffix,
                l.get("started_at"), sdf.format(new Date(createTs)));

        PdfPTable banner = new PdfPTable(1);
        banner.setWidthPercentage(100f);
        banner.setSpacingBefore(4f);
        banner.setSpacingAfter(0f);
        PdfPCell bCell = new PdfPCell(new Phrase(roundHeaderText, sectionFont));
        bCell.setBackgroundColor(bannerColor(rec.status));
        bCell.setPadding(6f);
        bCell.setBorderColor(bannerColor(rec.status));
        banner.addCell(bCell);
        pdfDoc.add(banner);

        PdfPTable stepsTable = new PdfPTable(new float[]{0.6f, 2.0f, 1.1f, 1.5f, 1.5f, 1.2f, 1.7f, 2.9f});
        stepsTable.setWidthPercentage(100f);
        stepsTable.setSpacingAfter(8f);

        String[] headers = new String[]{
                "#", l.get("col_step"), l.get("col_type"), l.get("col_target"),
                l.get("col_validator"), l.get("col_result"), l.get("col_date"), l.get("col_comment")
        };
        for (String h : headers) {
            PdfPCell hc = new PdfPCell(new Phrase(h, thFont));
            hc.setBackgroundColor(new Color(241, 245, 249));
            hc.setPadding(5f);
            hc.setBorderColor(new Color(203, 213, 225));
            hc.setHorizontalAlignment(Element.ALIGN_LEFT);
            stepsTable.addCell(hc);
        }

        int idx = 1;
        for (RouteStepDto step : rec.steps) {
            addCell(stepsTable, String.valueOf(idx++), tdFont, Element.ALIGN_CENTER);
            addCell(stepsTable, Strings.nullToEmpty(step.getName()), tdBoldFont, Element.ALIGN_LEFT);
            addCell(stepsTable, translateStepType(l, step.getType()), tdFont, Element.ALIGN_LEFT);
            String targetDisplay;
            if (com.sismics.docs.core.util.RoutingUtil.UNASSIGNED_TARGET_ID.equals(step.getTargetId())) {
                targetDisplay = step.getEndDateTimestamp() != null ? "-" : l.get("unassigned");
            } else if ("GROUP".equals(step.getTargetType())) {
                targetDisplay = resolveLocalizedGroupName(step.getTargetName(), lang, groupDao, localizedGroupCache);
            } else if ("USER".equals(step.getTargetType())) {
                targetDisplay = formatUserWithTitle(null, step.getTargetName(), userDao, userJobTitleCache);
            } else {
                targetDisplay = Strings.nullToEmpty(step.getTargetName());
            }
            addCell(stepsTable, targetDisplay, tdFont, Element.ALIGN_LEFT);
            String validatorDisplay = formatValidatorWithDelegation(step, l, userDao, userJobTitleCache);
            addCell(stepsTable, validatorDisplay, tdFont, Element.ALIGN_LEFT);
            String resText = Strings.isNullOrEmpty(step.getTransition())
                    ? l.get("status_pending")
                    : translateTransition(l, step.getTransition());
            addCell(stepsTable, resText, tdBoldFont, Element.ALIGN_LEFT);
            String endText = step.getEndDateTimestamp() == null ? "-" : sdf.format(new Date(step.getEndDateTimestamp()));
            addCell(stepsTable, endText, tdFont, Element.ALIGN_LEFT);

            StringBuilder commentAndForm = new StringBuilder();
            if (!Strings.isNullOrEmpty(step.getComment())) {
                if ("AUTO_SKIPPED_SAME_REVIEWER".equals(step.getComment())) {
                    commentAndForm.append(l.get("auto_skipped_note"));
                } else if ("AUTO_SKIPPED_NO_TARGET".equals(step.getComment())) {
                    commentAndForm.append(l.get("auto_skipped_no_target"));
                } else if ("AUTO_SKIPPED_CONDITION".equals(step.getComment())) {
                    commentAndForm.append(l.get("auto_skipped_condition"));
                } else if ("AUTO_SKIPPED_PARALLEL_ANY".equals(step.getComment())) {
                    commentAndForm.append(l.get("auto_skipped_parallel_any"));
                } else {
                    commentAndForm.append(formatLocalizedStepComment(step.getComment(), l, lang, groupDao, localizedGroupCache, userDao, userJobTitleCache));
                }
            }
            JsonArray sFields = WorkflowFormUtil.parseArrayOrEmpty(step.getFormFields());
            JsonObject sData = WorkflowFormUtil.parseObjectOrEmpty(step.getFormData());
            if (!sFields.isEmpty()) {
                for (int fi = 0; fi < sFields.size(); fi++) {
                    JsonObject fDef = sFields.getJsonObject(fi);
                    String fKey = fDef.getString("key", "");
                    String fType = fDef.getString("type", "");
                    if ("LABEL".equals(fType)) {
                        if (fDef.getBoolean("show_in_pdf", true)) {
                            String lblContent = WorkflowFormUtil.formatLabelContentForPdf(fDef.getString("content", ""));
                            if (!"-".equals(lblContent)) {
                                if (commentAndForm.length() > 0) commentAndForm.append("\n");
                                commentAndForm.append(fDef.getString("label", fKey)).append(": ").append(lblContent);
                            }
                        }
                        continue;
                    }
                    if (!sData.isEmpty() && sData.containsKey(fKey) && !sData.isNull(fKey)) {
                        if (commentAndForm.length() > 0) commentAndForm.append("\n");
                        commentAndForm.append(fDef.getString("label", fKey)).append(": ")
                                .append(WorkflowFormUtil.formatFieldValue(fDef, sData.get(fKey), lang));
                    }
                }
            }
            JsonArray reassignLogs = WorkflowFormUtil.parseArrayOrEmpty(step.getReassignLog());
            if (!reassignLogs.isEmpty()) {
                SimpleDateFormat compactSdf = new SimpleDateFormat("yyyyMMdd HH:mm");
                for (int ri = 0; ri < reassignLogs.size(); ri++) {
                    JsonObject rl = reassignLogs.getJsonObject(ri);
                    if (commentAndForm.length() > 0) commentAndForm.append("\n--\n");
                    String atStr = rl.containsKey("at") ? compactSdf.format(new Date(rl.getJsonNumber("at").longValue())) : "";
                    String rawFromType = rl.getString("from_type", "");
                    String rawFromName = rl.getString("from_name", "");
                    String fromName;
                    if ("UNASSIGNED".equals(rawFromName)) {
                        fromName = l.get("unassigned");
                    } else if ("GROUP".equalsIgnoreCase(rawFromType)) {
                        fromName = resolveLocalizedGroupName(rawFromName, lang, groupDao, localizedGroupCache);
                    } else {
                        fromName = formatUserWithTitle(null, rawFromName, userDao, userJobTitleCache);
                    }
                    String rawToType = rl.getString("to_type", "");
                    String rawToName = rl.getString("to_name", "");
                    String toName = "GROUP".equalsIgnoreCase(rawToType)
                            ? resolveLocalizedGroupName(rawToName, lang, groupDao, localizedGroupCache)
                            : formatUserWithTitle(null, rawToName, userDao, userJobTitleCache);
                    String rReason = rl.getString("reason", "").trim();
                    String prefix = (lang != null && lang.toLowerCase(Locale.ROOT).startsWith("zh"))
                            ? "[改派]" : "[Reassigned]";
                    commentAndForm.append(prefix);
                    if (!atStr.isEmpty()) commentAndForm.append(" ").append(atStr);
                    commentAndForm.append("\n").append(fromName).append(" -> ").append(toName);
                    if (!rReason.isEmpty()) commentAndForm.append("\n").append(rReason);
                }
            }
            addCell(stepsTable, commentAndForm.length() == 0 ? "-" : commentAndForm.toString(), tdFont, Element.ALIGN_LEFT);
        }
        pdfDoc.add(stepsTable);
        if (rec.steps != null && !rec.steps.isEmpty()) {
            String initDisplay = formatUserWithTitle(rec.route.getCreatorName(), rec.route.getCreatorUsername(), userDao, userJobTitleCache);
            String initDate = sdf.format(new Date(rec.route.getCreateTimestamp()));
            addLandscapeFlowchartPage(pdfDoc, writer, tdFont.getBaseFont(), l, lang, initDisplay, initDate, rec.steps,
                    userDao, userJobTitleCache, groupDao, localizedGroupCache);
        }
        pdfDoc.close();
    }

    private static class HeaderFooterPageEvent extends PdfPageEventHelper {
        private final String headerText;
        private final String footerText;
        private final Font headerFont;
        private final Font footerFont;
        private PdfTemplate totalTemplate;

        HeaderFooterPageEvent(String headerText, String footerText, Font headerFont, Font footerFont) {
            this.headerText = Strings.nullToEmpty(headerText);
            this.footerText = Strings.nullToEmpty(footerText);
            this.headerFont = headerFont;
            this.footerFont = footerFont;
        }

        @Override
        public void onOpenDocument(PdfWriter writer, com.lowagie.text.Document document) {
            totalTemplate = writer.getDirectContent().createTemplate(32, 14);
        }

        @Override
        public void onEndPage(PdfWriter writer, com.lowagie.text.Document document) {
            PdfContentByte cb = writer.getDirectContent();
            Rectangle page = document.getPageSize();
            float left = document.left();
            float right = document.right();

            // Repeating centered Header + thin bottom rule
            if (!headerText.isEmpty()) {
                float headerTop = page.getTop() - 14f;
                float headerBottom = document.top() + 6f;
                ColumnText ct = new ColumnText(cb);
                ct.setSimpleColumn(left, headerBottom, right, headerTop);
                Paragraph hp = new Paragraph(headerText, headerFont);
                hp.setAlignment(Element.ALIGN_CENTER);
                hp.setLeading(15f);
                ct.addElement(hp);
                try {
                    ct.go();
                } catch (Exception ignored) {
                }
                cb.saveState();
                cb.setColorStroke(new Color(203, 213, 225));
                cb.setLineWidth(0.5f);
                cb.moveTo(left, document.top() + 4f);
                cb.lineTo(right, document.top() + 4f);
                cb.stroke();
                cb.restoreState();
            }

            // Repeating thin top rule + left-aligned Footer + right-aligned "page / total"
            float ruleY = document.bottom() - 6f;
            cb.saveState();
            cb.setColorStroke(new Color(203, 213, 225));
            cb.setLineWidth(0.5f);
            cb.moveTo(left, ruleY);
            cb.lineTo(right, ruleY);
            cb.stroke();
            cb.restoreState();

            if (!footerText.isEmpty()) {
                ColumnText fct = new ColumnText(cb);
                fct.setSimpleColumn(left, 12f, right - 64f, ruleY - 2f);
                Paragraph fp = new Paragraph(footerText, footerFont);
                fp.setAlignment(Element.ALIGN_LEFT);
                fp.setLeading(13.5f);
                fct.addElement(fp);
                try {
                    fct.go();
                } catch (Exception ignored) {
                }
            }

            String pageLabel = writer.getPageNumber() + " / ";
            float textY = ruleY - 13f;
            BaseFont bf = footerFont.getBaseFont();
            float labelWidth = bf != null ? bf.getWidthPoint(pageLabel, footerFont.getSize()) : 22f;
            float totalBoxWidth = 20f;
            float startX = right - totalBoxWidth - labelWidth;
            ColumnText.showTextAligned(cb, Element.ALIGN_LEFT, new Phrase(pageLabel, footerFont), startX, textY, 0);
            cb.addTemplate(totalTemplate, right - totalBoxWidth, textY);
        }

        @Override
        public void onCloseDocument(PdfWriter writer, com.lowagie.text.Document document) {
            ColumnText.showTextAligned(totalTemplate, Element.ALIGN_LEFT,
                    new Phrase(String.valueOf(writer.getPageNumber() - 1), footerFont), 0, 0, 0);
        }
    }

    /**
     * Renders repeating header and footer on standalone approval history pages without stamping page numbers
     * (continuous x / y page numbers are stamped after merging with the DOCX template PDF).
     */
    private static class HeaderFooterNoPageNumEvent extends PdfPageEventHelper {
        private final String headerText;
        private final String footerText;
        private final Font headerFont;
        private final Font footerFont;

        HeaderFooterNoPageNumEvent(String headerText, String footerText, Font headerFont, Font footerFont) {
            this.headerText = Strings.nullToEmpty(headerText);
            this.footerText = Strings.nullToEmpty(footerText);
            this.headerFont = headerFont;
            this.footerFont = footerFont;
        }

        @Override
        public void onEndPage(PdfWriter writer, com.lowagie.text.Document document) {
            PdfContentByte cb = writer.getDirectContent();
            Rectangle page = document.getPageSize();
            float left = document.left();
            float right = document.right();

            if (!headerText.isEmpty()) {
                float headerTop = page.getTop() - 14f;
                float headerBottom = document.top() + 6f;
                ColumnText ct = new ColumnText(cb);
                ct.setSimpleColumn(left, headerBottom, right, headerTop);
                Paragraph hp = new Paragraph(headerText, headerFont);
                hp.setAlignment(Element.ALIGN_CENTER);
                hp.setLeading(15f);
                ct.addElement(hp);
                try {
                    ct.go();
                } catch (Exception ignored) {
                }
                cb.saveState();
                cb.setColorStroke(new Color(203, 213, 225));
                cb.setLineWidth(0.5f);
                cb.moveTo(left, document.top() + 4f);
                cb.lineTo(right, document.top() + 4f);
                cb.stroke();
                cb.restoreState();
            }

            if (!footerText.isEmpty()) {
                float ruleY = document.bottom() - 6f;
                cb.saveState();
                cb.setColorStroke(new Color(203, 213, 225));
                cb.setLineWidth(0.5f);
                cb.moveTo(left, ruleY);
                cb.lineTo(right, ruleY);
                cb.stroke();
                cb.restoreState();

                ColumnText fct = new ColumnText(cb);
                fct.setSimpleColumn(left, 12f, right - 64f, ruleY - 2f);
                Paragraph fp = new Paragraph(footerText, footerFont);
                fp.setAlignment(Element.ALIGN_LEFT);
                fp.setLeading(13.5f);
                fct.addElement(fp);
                try {
                    fct.go();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static void addMetaRow(PdfPTable table, String l1, String v1, String l2, String v2, Font lf, Font vf) {
        PdfPCell c1 = new PdfPCell(new Phrase(l1, lf));
        c1.setBackgroundColor(new Color(241, 245, 249));
        c1.setPadding(5f);
        c1.setBorderColor(new Color(203, 213, 225));
        table.addCell(c1);

        PdfPCell c2 = new PdfPCell(new Phrase(v1, vf));
        c2.setPadding(5f);
        c2.setBorderColor(new Color(203, 213, 225));
        table.addCell(c2);

        PdfPCell c3 = new PdfPCell(new Phrase(l2, lf));
        c3.setBackgroundColor(new Color(241, 245, 249));
        c3.setPadding(5f);
        c3.setBorderColor(new Color(203, 213, 225));
        table.addCell(c3);

        PdfPCell c4 = new PdfPCell(new Phrase(v2, vf));
        c4.setPadding(5f);
        c4.setBorderColor(new Color(203, 213, 225));
        table.addCell(c4);
    }

    private static void addCell(PdfPTable table, String text, Font font, int align) {
        PdfPCell cell = new PdfPCell(new Phrase(text, font));
        cell.setPadding(5f);
        cell.setBorderColor(new Color(203, 213, 225));
        cell.setHorizontalAlignment(align);
        cell.setVerticalAlignment(Element.ALIGN_TOP);
        table.addCell(cell);
    }

    private static Color bannerColor(String status) {
        if ("COMPLETED".equalsIgnoreCase(status)) return new Color(21, 128, 61);
        if ("REJECTED".equalsIgnoreCase(status)) return new Color(185, 28, 28);
        if ("CANCELLED".equalsIgnoreCase(status)) return new Color(100, 116, 139);
        return new Color(30, 64, 175);
    }

    private static String formatUser(String name, String username) {
        if (!Strings.isNullOrEmpty(name) && !name.trim().isEmpty()) {
            return name.trim();
        }
        if (!Strings.isNullOrEmpty(username)) return username;
        return "-";
    }

    private static String translateStepType(Map<String, String> l, RouteStepType type) {
        if (type == RouteStepType.APPROVE) return l.get("type_approve");
        if (type == RouteStepType.VALIDATE) return l.get("type_validate");
        if (type == RouteStepType.NOTIFY) return l.getOrDefault("type_notify", "Notify");
        if (type == RouteStepType.ACTIVATE_DELEGATION) return l.getOrDefault("type_activate_delegation", "Auto Delegation");
        return type == null ? "-" : type.name();
    }

    private static String translateTransition(Map<String, String> l, String transition) {
        if ("APPROVED".equalsIgnoreCase(transition)) return l.get("tr_approved");
        if ("REJECTED".equalsIgnoreCase(transition)) return l.get("tr_rejected");
        if ("VALIDATED".equalsIgnoreCase(transition)) return l.get("tr_validated");
        if ("CANCELLED".equalsIgnoreCase(transition)) return l.get("tr_cancelled");
        if ("SKIPPED".equalsIgnoreCase(transition)) return l.get("tr_skipped");
        if ("NOTIFIED".equalsIgnoreCase(transition)) return l.getOrDefault("tr_notified", "Notified");
        if ("ACTIVATED".equalsIgnoreCase(transition)) return l.getOrDefault("tr_activated", "Delegation Activated");
        return transition;
    }

    private static String formatNotifyReadSummary(String routeStepId, Map<String, String> l) {
        try {
            List<Object[]> recs = new com.sismics.docs.core.dao.RouteStepReadDao().findRecipientsByStepId(routeStepId);
            int read = 0;
            for (Object[] r : recs) {
                if (r[3] != null) read++;
            }
            return l.getOrDefault("flow_read_progress", "Read %d/%d").formatted(read, recs.size());
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * Appends a Landscape A4 page rendering a vector flowchart of the workflow steps.
     */
    private static void addLandscapeFlowchartPage(
            com.lowagie.text.Document pdfDoc,
            PdfWriter writer,
            BaseFont baseFont,
            Map<String, String> l,
            String lang,
            String initiatorDisplay,
            String initiatorDate,
            List<RouteStepDto> steps,
            com.sismics.docs.core.dao.UserDao userDao,
            Map<String, String> userJobTitleCache,
            com.sismics.docs.core.dao.GroupDao groupDao,
            Map<String, String> localizedGroupCache) {
        if (steps == null || steps.isEmpty()) return;
        pdfDoc.setPageSize(PageSize.A4.rotate());
        pdfDoc.newPage();

        Font headingFont = new Font(baseFont, 13f, Font.BOLD, new Color(15, 23, 42));
        Font typeFont = new Font(baseFont, 7.5f, Font.BOLD, new Color(71, 85, 105));
        Font nameFont = new Font(baseFont, 9f, Font.BOLD, new Color(15, 23, 42));
        Font metaFont = new Font(baseFont, 7.5f, Font.NORMAL, new Color(71, 85, 105));

        float pageW = pdfDoc.getPageSize().getWidth();
        float pageH = pdfDoc.getPageSize().getHeight();
        float marginX = 34f;
        float topY = pageH - 58f;

        PdfContentByte cb = writer.getDirectContent();
        ColumnText.showTextAligned(cb, Element.ALIGN_LEFT,
                new Phrase(l.getOrDefault("flow_title", "Workflow Flowchart"), headingFont),
                marginX, topY + 18f, 0);

        List<List<RouteStepDto>> cols = new ArrayList<>();
        cols.add(null); // leading initiator node
        for (RouteStepDto s : steps) {
            if (!Strings.isNullOrEmpty(s.getParallelGroup()) && !cols.isEmpty() && cols.get(cols.size() - 1) != null) {
                List<RouteStepDto> prevCol = cols.get(cols.size() - 1);
                if (!prevCol.isEmpty() && s.getParallelGroup().equals(prevCol.get(0).getParallelGroup())) {
                    prevCol.add(s);
                    continue;
                }
            }
            List<RouteStepDto> c = new ArrayList<>();
            c.add(s);
            cols.add(c);
        }

        float boxW = 148f;
        float boxH = 66f;
        float arrowW = 26f;
        float rowGap = 28f;
        float colStepGap = 10f;
        int maxPerRow = Math.max(1, (int) ((pageW - marginX * 2 + arrowW) / (boxW + arrowW)));
        SimpleDateFormat shortSdf = new SimpleDateFormat("yyyy-MM-dd HH:mm");

        float curX = marginX;
        float rowTopY = topY - 12f;
        float maxRowHeight = boxH;
        int colInRow = 0;

        for (int ci = 0; ci < cols.size(); ci++) {
            List<RouteStepDto> col = cols.get(ci);
            int nodeCount = col == null ? 1 : col.size();
            float colH = nodeCount * boxH + (nodeCount - 1) * colStepGap;

            if (colInRow >= maxPerRow) {
                curX = marginX;
                rowTopY -= (maxRowHeight + rowGap);
                maxRowHeight = boxH;
                colInRow = 0;
                if (rowTopY - colH < 48f) {
                    pdfDoc.newPage();
                    rowTopY = pageH - 64f;
                }
            }
            if (colH > maxRowHeight) maxRowHeight = colH;

            float centerY = rowTopY - maxRowHeight / 2f;
            float startY = centerY + colH / 2f;

            if (col == null) {
                drawFlowNodeBox(cb, curX, startY - boxH, boxW, boxH,
                        new Color(241, 245, 249), new Color(100, 116, 139), false,
                        l.getOrDefault("initiator", "Initiator"),
                        truncateText(initiatorDisplay, 22),
                        initiatorDate, "", typeFont, nameFont, metaFont);
            } else {
                for (int si = 0; si < col.size(); si++) {
                    RouteStepDto st = col.get(si);
                    float ny = startY - (si + 1) * boxH - si * colStepGap;
                    Color fill = new Color(255, 255, 255);
                    Color stroke = new Color(148, 163, 184);
                    boolean dashed = false;
                    String tr = Strings.nullToEmpty(st.getTransition());
                    if ("APPROVED".equalsIgnoreCase(tr) || "VALIDATED".equalsIgnoreCase(tr)) {
                        fill = new Color(240, 253, 244);
                        stroke = new Color(22, 163, 74);
                    } else if ("ACTIVATED".equalsIgnoreCase(tr) || st.getType() == RouteStepType.ACTIVATE_DELEGATION) {
                        fill = new Color(240, 253, 250);
                        stroke = new Color(13, 148, 136);
                        dashed = true;
                    } else if ("NOTIFIED".equalsIgnoreCase(tr) || st.getType() == RouteStepType.NOTIFY) {
                        fill = new Color(240, 249, 255);
                        stroke = new Color(2, 132, 199);
                        dashed = true;
                    } else if ("REJECTED".equalsIgnoreCase(tr)) {
                        fill = new Color(254, 242, 242);
                        stroke = new Color(220, 38, 38);
                    } else if (st.getEndDateTimestamp() == null) {
                        fill = new Color(255, 251, 235);
                        stroke = new Color(217, 119, 6);
                    }

                    String actor = st.getType() == RouteStepType.NOTIFY
                            ? formatNotifyReadSummary(st.getId(), l)
                            : (!Strings.isNullOrEmpty(st.getValidatorUserName())
                                    ? formatValidatorWithDelegation(st, l, userDao, userJobTitleCache)
                                    : ("GROUP".equalsIgnoreCase(st.getTargetType())
                                            ? resolveLocalizedGroupName(st.getTargetName(), lang, groupDao, localizedGroupCache)
                                            : formatUserWithTitle(null, st.getTargetName(), userDao, userJobTitleCache)));
                    String statusStr = Strings.isNullOrEmpty(tr) ? l.get("status_pending") : translateTransition(l, tr);
                    String dateStr = st.getEndDateTimestamp() == null ? "" : shortSdf.format(new Date(st.getEndDateTimestamp()));
                    drawFlowNodeBox(cb, curX, ny, boxW, boxH, fill, stroke, dashed,
                            translateStepType(l, st.getType()),
                            truncateText(Strings.nullToEmpty(st.getName()), 18),
                            truncateText(Strings.nullToEmpty(actor), 20),
                            statusStr + (dateStr.isEmpty() ? "" : "  " + dateStr),
                            typeFont, nameFont, metaFont);
                }
            }

            if (ci < cols.size() - 1 && colInRow < maxPerRow - 1) {
                float ax1 = curX + boxW + 2f;
                float ax2 = curX + boxW + arrowW - 3f;
                float ay = centerY;
                cb.saveState();
                cb.setColorStroke(new Color(148, 163, 184));
                cb.setLineWidth(1.4f);
                cb.moveTo(ax1, ay);
                cb.lineTo(ax2, ay);
                cb.moveTo(ax2 - 5f, ay + 4f);
                cb.lineTo(ax2, ay);
                cb.lineTo(ax2 - 5f, ay - 4f);
                cb.stroke();
                cb.restoreState();
            }

            curX += (boxW + arrowW);
            colInRow++;
        }
    }

    private static void drawFlowNodeBox(
            PdfContentByte cb, float x, float y, float w, float h,
            Color fill, Color stroke, boolean dashed,
            String typeText, String nameText, String actorText, String statusText,
            Font typeFont, Font nameFont, Font metaFont) {
        cb.saveState();
        cb.setColorFill(fill);
        cb.setColorStroke(stroke);
        cb.setLineWidth(1.4f);
        if (dashed) {
            cb.setLineDash(4f, 3f);
        }
        cb.roundRectangle(x, y, w, h, 6f);
        cb.fillStroke();
        cb.restoreState();

        ColumnText.showTextAligned(cb, Element.ALIGN_LEFT, new Phrase(typeText, typeFont), x + 8f, y + h - 13f, 0);
        ColumnText.showTextAligned(cb, Element.ALIGN_LEFT, new Phrase(nameText, nameFont), x + 8f, y + h - 29f, 0);
        ColumnText.showTextAligned(cb, Element.ALIGN_LEFT, new Phrase(actorText, metaFont), x + 8f, y + h - 44f, 0);
        ColumnText.showTextAligned(cb, Element.ALIGN_LEFT, new Phrase(statusText, metaFont), x + 8f, y + 7f, 0);
    }

    private static String truncateText(String s, int maxLen) {
        if (s == null) return "";
        return s.length() > maxLen ? s.substring(0, maxLen - 1) + "…" : s;
    }

    private static String translateStatus(Map<String, String> l, String status) {
        if ("COMPLETED".equalsIgnoreCase(status)) return l.get("status_completed");
        if ("REJECTED".equalsIgnoreCase(status)) return l.get("status_rejected");
        if ("CANCELLED".equalsIgnoreCase(status)) return l.get("status_cancelled");
        return l.get("status_pending");
    }

    /**
     * Converts HTML (from rich-text editor) or plain text into clean multi-line plain text for PDF rendering,
     * preserving paragraph breaks, line breaks, and bullet lists.
     */
    private static String htmlToPlainText(String raw) {
        if (Strings.isNullOrEmpty(raw)) {
            return "";
        }
        String s = raw.replace("\r\n", "\n").replace('\r', '\n');
        s = s.replaceAll("(?i)<br\\s*/?>", "\n");
        s = s.replaceAll("(?i)<li[^>]*>", "\n• ");
        s = s.replaceAll("(?i)</(p|div|li|h[1-6]|tr|blockquote)>", "\n");
        s = s.replaceAll("<[^>]+>", "");
        s = s.replace("&nbsp;", " ")
             .replace("&amp;", "&")
             .replace("&lt;", "<")
             .replace("&gt;", ">")
             .replace("&quot;", "\"")
             .replace("&#39;", "'")
             .replace("&apos;", "'");
        String[] lines = s.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        int emptyStreak = 0;
        for (String line : lines) {
            String trimmed = line.replaceAll("[ \\t]+$", "");
            if (trimmed.trim().isEmpty()) {
                emptyStreak++;
                if (sb.length() > 0 && emptyStreak <= 1) {
                    sb.append('\n');
                }
            } else {
                emptyStreak = 0;
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') {
                    sb.append('\n');
                }
                sb.append(trimmed);
            }
        }
        return sb.toString().trim();
    }

    private static Map<String, String> getLabels(String rawLang) {
        String lang = Strings.nullToEmpty(rawLang).trim().toLowerCase(Locale.ROOT).replace('-', '_');
        Map<String, String> m = new HashMap<>();
        if (lang.startsWith("zh_cn") || lang.equals("zh_hans")) {
            m.put("title", "文件签核流程记录表");
            m.put("doc_title", "主题 / 文件");
            m.put("description", "发起说明");
            m.put("doc_id", "文件编号");
            m.put("exported_at", "导出时间");
            m.put("exported_by", "导出人");
            m.put("files", "附件与版本");
            m.put("status", "状态");
            m.put("initiator", "发起人");
            m.put("started_at", "发起时间");
            m.put("col_step", "关卡名称");
            m.put("col_type", "类型");
            m.put("col_target", "指派对象");
            m.put("col_validator", "实际签核人");
            m.put("col_result", "结果");
            m.put("col_date", "签核时间");
            m.put("col_comment", "签核留言");
            m.put("type_approve", "核准");
            m.put("type_validate", "验证");
            m.put("type_notify", "通知");
            m.put("type_activate_delegation", "自动启用代理");
            m.put("tr_approved", "已核准");
            m.put("tr_rejected", "已驳回");
            m.put("tr_validated", "已验证");
            m.put("tr_cancelled", "已取消");
            m.put("tr_skipped", "已略过");
            m.put("tr_notified", "已通知");
            m.put("tr_activated", "已启用代理");
            m.put("flow_title", "签核流程图");
            m.put("flow_read_progress", "已读 %d/%d");
            m.put("department", "申请部门");
            m.put("unassigned", "待指派");
            m.put("proxy_label", "代签");
            m.put("delegated_for_prefix", "代理 ");
            m.put("auto_skipped_note", "系统自动略过（与前一关签核人相同）");
            m.put("auto_skipped_no_target", "系统自动略过（查无符合条件之签核主管）");
            m.put("auto_skipped_condition", "系统自动略过（不符合关卡条件）");
            m.put("auto_skipped_parallel_any", "系统自动略过（平行会签已由他人完成）");
            m.put("auto_del_activated", "系统已自动启用代理人：%s（%s）");
            m.put("auto_del_skipped_no_delegate", "系统自动略过（发起人尚未设置有效代理人）");
            m.put("auto_del_skipped_not_listed", "系统自动略过（指定对象 %s 不在发起人预设代理人名单内）");
            m.put("auto_del_skipped_no_date", "系统自动略过（未填写有效代理日期区间）");
            m.put("auto_del_skipped_admin", "系统自动略过（管理员或停用账号不适用自动代理）");
            m.put("status_pending", "进行中");
            m.put("status_completed", "已完成");
            m.put("status_rejected", "已驳回");
            m.put("status_cancelled", "已取消");
        } else if (lang.startsWith("zh")) {
            m.put("title", "文件簽核流程紀錄表");
            m.put("doc_title", "主旨 / 文件");
            m.put("description", "發起說明");
            m.put("doc_id", "文件編號");
            m.put("exported_at", "匯出時間");
            m.put("exported_by", "匯出人");
            m.put("files", "附件與版本");
            m.put("status", "狀態");
            m.put("initiator", "發起人");
            m.put("started_at", "發起時間");
            m.put("col_step", "關卡名稱");
            m.put("col_type", "類型");
            m.put("col_target", "指派對象");
            m.put("col_validator", "實際簽核人");
            m.put("col_result", "結果");
            m.put("col_date", "簽核時間");
            m.put("col_comment", "簽核留言");
            m.put("type_approve", "核准");
            m.put("type_validate", "驗證");
            m.put("type_notify", "通知");
            m.put("type_activate_delegation", "自動啟用代理");
            m.put("tr_approved", "已核准");
            m.put("tr_rejected", "已駁回");
            m.put("tr_validated", "已驗證");
            m.put("tr_cancelled", "已取消");
            m.put("tr_skipped", "已略過");
            m.put("tr_notified", "已通知");
            m.put("tr_activated", "已啟用代理");
            m.put("flow_title", "簽核流程圖");
            m.put("flow_read_progress", "已讀 %d/%d");
            m.put("department", "申請部門");
            m.put("unassigned", "待指派");
            m.put("proxy_label", "代簽");
            m.put("delegated_for_prefix", "代理 ");
            m.put("auto_skipped_note", "系統自動略過（與前一關簽核人相同）");
            m.put("auto_skipped_no_target", "系統自動略過（查無符合條件之簽核主管）");
            m.put("auto_skipped_condition", "系統自動略過（不符合關卡條件）");
            m.put("auto_skipped_parallel_any", "系統自動略過（平行會簽已由他人完成）");
            m.put("auto_del_activated", "系統已自動啟用代理人：%s（%s）");
            m.put("auto_del_skipped_no_delegate", "系統自動略過（發起人尚未設定有效代理人）");
            m.put("auto_del_skipped_not_listed", "系統自動略過（指定對象 %s 不在發起人預先設定的代理人名單內）");
            m.put("auto_del_skipped_no_date", "系統自動略過（未填寫有效代理時間區間）");
            m.put("auto_del_skipped_admin", "系統自動略過（管理員或停用帳號不適用自動代理）");
            m.put("status_pending", "進行中");
            m.put("status_completed", "已完成");
            m.put("status_rejected", "已駁回");
            m.put("status_cancelled", "已取消");
        } else if (lang.startsWith("ja")) {
            m.put("title", "文書承認ワークフロー履歴書");
            m.put("doc_title", "文書タイトル");
            m.put("doc_id", "文書 ID");
            m.put("exported_at", "出力日時");
            m.put("exported_by", "出力者");
            m.put("files", "添付ファイルと版数");
            m.put("status", "状態");
            m.put("initiator", "起票者");
            m.put("started_at", "開始日時");
            m.put("col_step", "ステップ");
            m.put("col_type", "種別");
            m.put("col_target", "担当者");
            m.put("col_validator", "承認者");
            m.put("col_result", "結果");
            m.put("col_date", "処理日時");
            m.put("col_comment", "コメント");
            m.put("type_approve", "承認");
            m.put("type_validate", "確認");
            m.put("type_notify", "通知");
            m.put("type_activate_delegation", "代理自動有効化");
            m.put("tr_approved", "承認済");
            m.put("tr_rejected", "却下");
            m.put("tr_validated", "確認済");
            m.put("tr_cancelled", "キャンセル");
            m.put("tr_skipped", "スキップ");
            m.put("tr_notified", "通知済");
            m.put("tr_activated", "代理有効化済");
            m.put("flow_title", "承認フロー図");
            m.put("flow_read_progress", "既読 %d/%d");
            m.put("department", "申請部署");
            m.put("unassigned", "未割当");
            m.put("proxy_label", "代理承認");
            m.put("delegated_for_prefix", "代理: ");
            m.put("auto_skipped_note", "自動スキップ（前ステップと同じ承認者）");
            m.put("auto_skipped_no_target", "自動スキップ（該当する承認者なし）");
            m.put("auto_skipped_condition", "自動スキップ（ステップ条件不一致）");
            m.put("auto_skipped_parallel_any", "自動スキップ（並列承認で他者が完了済）");
            m.put("auto_del_activated", "代理人を自動有効化しました：%s（%s）");
            m.put("auto_del_skipped_no_delegate", "自動スキップ（起票者に有効な代理人が設定されていません）");
            m.put("auto_del_skipped_not_listed", "自動スキップ（指定された %s は事前登録済みの代理人ではありません）");
            m.put("auto_del_skipped_no_date", "自動スキップ（有効な代理期間が入力されていません）");
            m.put("auto_del_skipped_admin", "自動スキップ（管理者または無効アカウントは対象外）");
            m.put("status_pending", "進行中");
            m.put("status_completed", "完了");
            m.put("status_rejected", "却下");
            m.put("status_cancelled", "キャンセル");
        } else {
            m.put("title", "Document Workflow Approval Record");
            m.put("doc_title", "Subject / Document");
            m.put("description", "Description");
            m.put("doc_id", "Document ID");
            m.put("exported_at", "Exported At");
            m.put("exported_by", "Exported By");
            m.put("files", "Files & Versions");
            m.put("status", "Status");
            m.put("initiator", "Initiator");
            m.put("started_at", "Started At");
            m.put("col_step", "Step");
            m.put("col_type", "Type");
            m.put("col_target", "Assigned To");
            m.put("col_validator", "Reviewer");
            m.put("col_result", "Result");
            m.put("col_date", "Date");
            m.put("col_comment", "Comment");
            m.put("type_approve", "Approve");
            m.put("type_validate", "Validate");
            m.put("type_notify", "Notify");
            m.put("type_activate_delegation", "Auto Delegation");
            m.put("tr_approved", "Approved");
            m.put("tr_rejected", "Rejected");
            m.put("tr_validated", "Validated");
            m.put("tr_cancelled", "Cancelled");
            m.put("tr_skipped", "Skipped");
            m.put("tr_notified", "Notified");
            m.put("tr_activated", "Delegation Activated");
            m.put("flow_title", "Workflow Flowchart");
            m.put("flow_read_progress", "Read %d/%d");
            m.put("department", "Department");
            m.put("unassigned", "Unassigned");
            m.put("proxy_label", "Proxy");
            m.put("delegated_for_prefix", "Delegate for ");
            m.put("auto_skipped_note", "Auto-skipped (same reviewer as previous step)");
            m.put("auto_skipped_no_target", "Auto-skipped (no matching manager found)");
            m.put("auto_skipped_condition", "Auto-skipped (step condition not matched)");
            m.put("auto_skipped_parallel_any", "Auto-skipped (completed by another parallel reviewer)");
            m.put("auto_del_activated", "Auto-activated delegate(s): %s (%s)");
            m.put("auto_del_skipped_no_delegate", "Auto-skipped (initiator has no configured delegate)");
            m.put("auto_del_skipped_not_listed", "Auto-skipped (specified user %s is not in initiator's pre-configured delegates)");
            m.put("auto_del_skipped_no_date", "Auto-skipped (no valid delegation date range provided)");
            m.put("auto_del_skipped_admin", "Auto-skipped (administrators or inactive accounts are ineligible)");
            m.put("status_pending", "In Progress");
            m.put("status_completed", "Completed");
            m.put("status_rejected", "Rejected");
            m.put("status_cancelled", "Cancelled");
        }
        return m;
    }

    private static String formatValidatorWithDelegation(RouteStepDto step, Map<String, String> l,
                                                        com.sismics.docs.core.dao.UserDao userDao,
                                                        Map<String, String> userJobTitleCache) {
        if (Strings.isNullOrEmpty(step.getValidatorUserName())) {
            return "-";
        }
        String base = formatUserWithTitle(null, step.getValidatorUserName(), userDao, userJobTitleCache);
        if (!Strings.isNullOrEmpty(step.getDelegatedForUserName())) {
            String principalDisplay = !Strings.isNullOrEmpty(step.getDelegatedForName())
                    ? step.getDelegatedForName()
                    : step.getDelegatedForUserName();
            String prefix = l.getOrDefault("delegated_for_prefix", "Delegate for ");
            return base + " (" + prefix + principalDisplay + ")";
        }
        return base;
    }

    private static String formatLocalizedStepComment(String rawComment, Map<String, String> l, String lang,
                                                     com.sismics.docs.core.dao.GroupDao groupDao,
                                                     Map<String, String> localizedGroupCache,
                                                     com.sismics.docs.core.dao.UserDao userDao,
                                                     Map<String, String> userNameCache) {
        if (rawComment != null) {
            if ("AUTO_DELEGATION_SKIPPED_NO_DELEGATE".equals(rawComment)) {
                return l.getOrDefault("auto_del_skipped_no_delegate", "Auto-skipped (no configured delegate)");
            }
            if ("AUTO_DELEGATION_SKIPPED_NO_DATE".equals(rawComment)) {
                return l.getOrDefault("auto_del_skipped_no_date", "Auto-skipped (no valid date range)");
            }
            if ("AUTO_DELEGATION_SKIPPED_ADMIN".equals(rawComment)) {
                return l.getOrDefault("auto_del_skipped_admin", "Auto-skipped (ineligible initiator)");
            }
            if (rawComment.startsWith("AUTO_DELEGATION_SKIPPED_NOT_LISTED|")) {
                String uname = rawComment.substring("AUTO_DELEGATION_SKIPPED_NOT_LISTED|".length()).trim();
                String disp = formatUserWithTitle(null, uname, userDao, userNameCache);
                return String.format(l.getOrDefault("auto_del_skipped_not_listed", "Auto-skipped (%s not listed)"), disp);
            }
            if (rawComment.startsWith("AUTO_DELEGATION_ACTIVATED|")) {
                String[] parts = rawComment.split("\\|", 3);
                String rawUsers = parts.length > 1 ? parts[1] : "";
                String period = parts.length > 2 ? parts[2] : "";
                List<String> formatted = new ArrayList<>();
                for (String u : rawUsers.split(",")) {
                    String trimmed = u.trim();
                    if (!trimmed.isEmpty()) {
                        formatted.add(formatUserWithTitle(null, trimmed, userDao, userNameCache));
                    }
                }
                return String.format(l.getOrDefault("auto_del_activated", "Auto-activated delegate(s): %s (%s)"),
                        String.join(", ", formatted), period);
            }
        }
        if (rawComment != null && rawComment.startsWith("[Proxy: ")) {
            int closeIdx = rawComment.indexOf(']');
            if (closeIdx > 8) {
                String origTarget = rawComment.substring(8, closeIdx).trim();
                String rest = rawComment.substring(closeIdx + 1).trim();
                String proxyLabel = l.getOrDefault("proxy_label", "Proxy");
                String prefix;
                if (origTarget.isEmpty() || "UNASSIGNED".equals(origTarget) || "-".equals(origTarget)) {
                    prefix = "[" + proxyLabel + "]";
                } else {
                    String resolvedGroup = resolveLocalizedGroupName(origTarget, lang, groupDao, localizedGroupCache);
                    String localizedTarget = !origTarget.equals(resolvedGroup)
                            ? resolvedGroup
                            : formatUserWithTitle(null, origTarget, userDao, userNameCache);
                    prefix = "[" + proxyLabel + ": " + localizedTarget + "]";
                }
                return rest.isEmpty() ? prefix : (prefix + "\n\n" + rest);
            }
        }
        return rawComment;
    }

    private static String resolveLocalizedGroupName(String groupCode, String lang,
                                                    com.sismics.docs.core.dao.GroupDao groupDao,
                                                    Map<String, String> cache) {
        if (Strings.isNullOrEmpty(groupCode)) {
            return "";
        }
        if (cache.containsKey(groupCode)) {
            return cache.get(groupCode);
        }
        String resolved = groupCode;
        try {
            com.sismics.docs.core.model.jpa.Group grp = groupDao.getActiveByName(groupCode);
            if (grp != null && !Strings.isNullOrEmpty(grp.getDisplayNames())) {
                try (jakarta.json.JsonReader reader = jakarta.json.Json.createReader(new java.io.StringReader(grp.getDisplayNames()))) {
                    JsonObject dn = reader.readObject();
                    String normalizedLang = Strings.nullToEmpty(lang).replace('-', '_');
                    if (!normalizedLang.isEmpty() && dn.containsKey(normalizedLang) && !dn.isNull(normalizedLang)) {
                        String v = dn.getString(normalizedLang, "").trim();
                        if (!v.isEmpty()) {
                            resolved = v;
                        }
                    } else if (normalizedLang.contains("_")) {
                        String shortLang = normalizedLang.substring(0, normalizedLang.indexOf('_'));
                        if (dn.containsKey(shortLang) && !dn.isNull(shortLang)) {
                            String v = dn.getString(shortLang, "").trim();
                            if (!v.isEmpty()) {
                                resolved = v;
                            }
                        }
                    }
                    if (resolved.equals(groupCode) && dn.containsKey("en") && !dn.isNull("en")) {
                        String v = dn.getString("en", "").trim();
                        if (!v.isEmpty()) {
                            resolved = v;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        cache.put(groupCode, resolved);
        return resolved;
    }

    private static String formatUserWithTitle(String displayName, String username,
                                              com.sismics.docs.core.dao.UserDao userDao,
                                              Map<String, String> userNameCache) {
        if (!Strings.isNullOrEmpty(displayName) && !displayName.trim().isEmpty()) {
            return displayName.trim();
        }
        if (Strings.isNullOrEmpty(username)) {
            return "-";
        }
        String cachedName = userNameCache.get(username);
        if (cachedName == null) {
            cachedName = "";
            try {
                com.sismics.docs.core.model.jpa.User u = userDao.getActiveByUsername(username);
                if (u != null && !Strings.isNullOrEmpty(u.getName())) {
                    cachedName = u.getName().trim();
                }
            } catch (Exception ignored) {
            }
            userNameCache.put(username, cachedName);
        }
        return !cachedName.isEmpty() ? cachedName : username;
    }

    private static boolean hasWideGrid(List<RoundRecord> rounds, int thresholdCols) {
        if (rounds == null) {
            return false;
        }
        for (RoundRecord rec : rounds) {
            if (hasWideGridInFields(WorkflowFormUtil.parseArrayOrEmpty(rec.route.getFormFields()), thresholdCols)) {
                return true;
            }
            if (rec.steps != null) {
                for (RouteStepDto step : rec.steps) {
                    if (hasWideGridInFields(WorkflowFormUtil.parseArrayOrEmpty(step.getFormFields()), thresholdCols)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean hasWideGridInFields(JsonArray fields, int thresholdCols) {
        for (int i = 0; i < fields.size(); i++) {
            JsonObject f = fields.getJsonObject(i);
            if ("GRID".equals(f.getString("type", ""))
                    && f.containsKey("columns")
                    && f.get("columns").getValueType() == jakarta.json.JsonValue.ValueType.ARRAY
                    && f.getJsonArray("columns").size() > thresholdCols) {
                return true;
            }
        }
        return false;
    }

    private static void addGridPdfTable(com.lowagie.text.Document pdfDoc, JsonObject gridField,
                                        jakarta.json.JsonValue rawVal, String lang,
                                        Font thFont, Font tdFont, Font tdBoldFont) throws Exception {
        JsonArray cols = gridField.containsKey("columns")
                && gridField.get("columns").getValueType() == jakarta.json.JsonValue.ValueType.ARRAY
                ? gridField.getJsonArray("columns")
                : jakarta.json.Json.createArrayBuilder().build();
        if (cols.isEmpty()) {
            return;
        }
        JsonArray rows = (rawVal != null && rawVal.getValueType() == jakarta.json.JsonValue.ValueType.ARRAY)
                ? (JsonArray) rawVal
                : jakarta.json.Json.createArrayBuilder().build();

        String label = gridField.getString("label", gridField.getString("key", "Grid"));
        String summary = WorkflowFormUtil.formatFieldValue(gridField, rows, lang);
        Paragraph heading = new Paragraph(label + " (" + summary + ")", tdBoldFont);
        heading.setSpacingBefore(4f);
        heading.setSpacingAfter(3f);
        pdfDoc.add(heading);

        int colCount = cols.size();
        float[] widths = new float[colCount + 1];
        widths[0] = 0.5f;
        for (int i = 0; i < colCount; i++) {
            String ct = cols.getJsonObject(i).getString("type", "TEXT");
            widths[i + 1] = "TEXTAREA".equals(ct) ? 2.2f : ("CHECKBOX".equals(ct) ? 0.9f : 1.4f);
        }
        Font cellFont = colCount > 8
                ? FontFactory.getFont(PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, 7.5f, Font.NORMAL, new Color(30, 41, 59))
                : tdFont;
        Font headFont = colCount > 8
                ? FontFactory.getFont(PdfUtil.BUNDLED_CJK_FONT_FAMILY, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, 7.5f, Font.BOLD, new Color(30, 41, 59))
                : thFont;

        PdfPTable table = new PdfPTable(widths);
        table.setWidthPercentage(100f);
        table.setSpacingAfter(6f);
        table.setHeaderRows(1);

        PdfPCell numH = new PdfPCell(new Phrase("#", headFont));
        numH.setBackgroundColor(new Color(241, 245, 249));
        numH.setBorderColor(new Color(203, 213, 225));
        numH.setPadding(4f);
        table.addCell(numH);
        for (int ci = 0; ci < colCount; ci++) {
            JsonObject col = cols.getJsonObject(ci);
            PdfPCell hc = new PdfPCell(new Phrase(col.getString("label", col.getString("key", "")), headFont));
            hc.setBackgroundColor(new Color(241, 245, 249));
            hc.setBorderColor(new Color(203, 213, 225));
            hc.setPadding(4f);
            table.addCell(hc);
        }

        if (rows.isEmpty()) {
            PdfPCell empty = new PdfPCell(new Phrase("-", cellFont));
            empty.setColspan(colCount + 1);
            empty.setBorderColor(new Color(203, 213, 225));
            empty.setPadding(4f);
            table.addCell(empty);
        } else {
            boolean isZh = lang != null && lang.toLowerCase(Locale.ROOT).startsWith("zh");
            for (int ri = 0; ri < rows.size(); ri++) {
                JsonObject row = rows.get(ri).getValueType() == jakarta.json.JsonValue.ValueType.OBJECT
                        ? rows.getJsonObject(ri)
                        : jakarta.json.Json.createObjectBuilder().build();
                Color bg = (ri % 2 == 1) ? new Color(248, 250, 252) : Color.WHITE;

                PdfPCell idxCell = new PdfPCell(new Phrase(String.valueOf(ri + 1), cellFont));
                idxCell.setBackgroundColor(bg);
                idxCell.setBorderColor(new Color(203, 213, 225));
                idxCell.setPadding(4f);
                table.addCell(idxCell);

                for (int ci = 0; ci < colCount; ci++) {
                    JsonObject col = cols.getJsonObject(ci);
                    String ck = col.getString("key", "");
                    String ct = col.getString("type", "TEXT");
                    jakarta.json.JsonValue cv = row.get(ck);
                    String text = "-";
                    if (cv != null && cv.getValueType() != jakarta.json.JsonValue.ValueType.NULL) {
                        if ("CHECKBOX".equals(ct)) {
                            boolean b = cv.getValueType() == jakarta.json.JsonValue.ValueType.TRUE;
                            text = b ? (isZh ? "是" : "Yes") : (isZh ? "否" : "No");
                        } else if (cv.getValueType() == jakarta.json.JsonValue.ValueType.STRING) {
                            String s = ((jakarta.json.JsonString) cv).getString().trim();
                            text = s.isEmpty() ? "-" : s;
                        } else {
                            text = cv.toString();
                        }
                    }
                    PdfPCell dc = new PdfPCell(new Phrase(text, cellFont));
                    dc.setBackgroundColor(bg);
                    dc.setBorderColor(new Color(203, 213, 225));
                    dc.setPadding(4f);
                    dc.setLeading(0f, 1.25f);
                    table.addCell(dc);
                }
            }
        }
        pdfDoc.add(table);
    }
}

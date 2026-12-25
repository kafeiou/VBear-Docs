package com.sismics.docs.core.util.diff;

import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackageAccess;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.util.XMLHelper;
import org.apache.poi.xssf.eventusermodel.ReadOnlySharedStringsTable;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.eventusermodel.XSSFSheetXMLHandler;
import org.apache.poi.xssf.model.StylesTable;
import org.apache.poi.xssf.usermodel.XSSFComment;
import org.xml.sax.InputSource;
import org.xml.sax.XMLReader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Streaming two-phase Excel (.xlsx via POI SAX XSSFReader + XSSFSheetXMLHandler) and CSV
 * table diff extractor. Reads cached display values only (no formula text comparison or
 * FormulaEvaluator overhead) so large multi-sheet workbooks stay safe under -Xmx1g.
 */
public final class XlsxStreamingDiffExtractor {

    public static final int MAX_SHEETS = 200;
    public static final int MAX_ROWS_PER_SHEET = 10_000;
    public static final int MAX_COLS_PER_SHEET = 100;
    public static final int MAX_DIFF_ROWS = 2_000;
    public static final int CONTEXT_ROWS = 2;
    public static final int FULL_SHEET_RESPONSE_THRESHOLD = 1_500;
    public static final String CSV_SHEET_NAME = "CSV";

    private XlsxStreamingDiffExtractor() {
    }

    public enum SheetStatus {
        UNCHANGED,
        MODIFIED,
        ADDED,
        REMOVED
    }

    public enum CellOp {
        EQUAL,
        MODIFIED,
        ADDED,
        REMOVED
    }

    public static final class SheetFingerprint {
        public final String name;
        public final int rowCount;
        public final int totalRows;
        public final int colCount;
        public final boolean truncatedRows;
        public final boolean truncatedCols;
        public final String sheetHash;
        public final List<Long> rowHashes;

        public SheetFingerprint(String name, int rowCount, int totalRows, int colCount,
                                boolean truncatedRows, boolean truncatedCols,
                                String sheetHash, List<Long> rowHashes) {
            this.name = name;
            this.rowCount = rowCount;
            this.totalRows = totalRows;
            this.colCount = colCount;
            this.truncatedRows = truncatedRows;
            this.truncatedCols = truncatedCols;
            this.sheetHash = sheetHash;
            this.rowHashes = rowHashes;
        }
    }

    public static final class WorkbookSummary {
        public final List<SheetFingerprint> sheets;
        public final int totalSheets;
        public final boolean sheetsTruncated;
        public final String detectedEncoding;

        public WorkbookSummary(List<SheetFingerprint> sheets, int totalSheets, boolean sheetsTruncated, String detectedEncoding) {
            this.sheets = sheets;
            this.totalSheets = totalSheets;
            this.sheetsTruncated = sheetsTruncated;
            this.detectedEncoding = detectedEncoding;
        }
    }

    public static final class SheetSummaryItem {
        public final String name;
        public final String baseSheetName;
        public final String targetSheetName;
        public final SheetStatus status;
        public final int baseRows;
        public final int targetRows;
        public final int addedRows;
        public final int removedRows;
        public final int modifiedRows;
        public final boolean truncatedRows;
        public final boolean truncatedCols;

        public SheetSummaryItem(String name, String baseSheetName, String targetSheetName,
                                SheetStatus status, int baseRows, int targetRows,
                                int addedRows, int removedRows, int modifiedRows,
                                boolean truncatedRows, boolean truncatedCols) {
            this.name = name;
            this.baseSheetName = baseSheetName;
            this.targetSheetName = targetSheetName;
            this.status = status;
            this.baseRows = baseRows;
            this.targetRows = targetRows;
            this.addedRows = addedRows;
            this.removedRows = removedRows;
            this.modifiedRows = modifiedRows;
            this.truncatedRows = truncatedRows;
            this.truncatedCols = truncatedCols;
        }
    }

    public static final class SheetRow {
        public final int rowNumber; // 1-based Excel row number
        public final List<String> cells;

        public SheetRow(int rowNumber, List<String> cells) {
            this.rowNumber = rowNumber;
            this.cells = cells;
        }
    }

    public static final class SheetData {
        public final String name;
        public final List<SheetRow> rows;
        public final int totalRows;
        public final int colCount;
        public final boolean truncatedRows;
        public final boolean truncatedCols;

        public SheetData(String name, List<SheetRow> rows, int totalRows, int colCount,
                         boolean truncatedRows, boolean truncatedCols) {
            this.name = name;
            this.rows = rows;
            this.totalRows = totalRows;
            this.colCount = colCount;
            this.truncatedRows = truncatedRows;
            this.truncatedCols = truncatedCols;
        }
    }

    public static final class CellDiff {
        public final int colIndex;
        public final CellOp op;
        public final String baseValue;
        public final String targetValue;

        public CellDiff(int colIndex, CellOp op, String baseValue, String targetValue) {
            this.colIndex = colIndex;
            this.op = op;
            this.baseValue = baseValue;
            this.targetValue = targetValue;
        }
    }

    public static final class ExcelDiffRow {
        public final MyersDiffUtil.OpType op; // EQUAL, DELETE, INSERT, MODIFY, COLLAPSED
        public final Integer baseRowNum;
        public final Integer targetRowNum;
        public final List<CellDiff> cells;
        public final int skippedCount;

        public ExcelDiffRow(MyersDiffUtil.OpType op, Integer baseRowNum, Integer targetRowNum,
                            List<CellDiff> cells, int skippedCount) {
            this.op = op;
            this.baseRowNum = baseRowNum;
            this.targetRowNum = targetRowNum;
            this.cells = cells;
            this.skippedCount = skippedCount;
        }
    }

    public static final class SheetDiffDetail {
        public final String sheetName;
        public final SheetStatus status;
        public final List<String> columnHeaders;
        public final List<String> headerRowValues;
        public final List<ExcelDiffRow> rows;
        public final int baseRowCount;
        public final int targetRowCount;
        public final int addedRows;
        public final int removedRows;
        public final int modifiedRows;
        public final int unchangedRows;
        public final double changeRatio;
        public final boolean highChurn;
        public final boolean truncatedRows;
        public final boolean truncatedCols;
        public final boolean diffTruncated;
        public final int totalDiffRows;
        public final boolean fullSheetIncluded;
        public final int totalBaseRowsRaw;
        public final int totalTargetRowsRaw;

        public SheetDiffDetail(String sheetName, SheetStatus status,
                               List<String> columnHeaders, List<String> headerRowValues,
                               List<ExcelDiffRow> rows, int baseRowCount, int targetRowCount,
                               int addedRows, int removedRows, int modifiedRows, int unchangedRows,
                               double changeRatio, boolean highChurn,
                               boolean truncatedRows, boolean truncatedCols,
                               boolean diffTruncated, int totalDiffRows, boolean fullSheetIncluded,
                               int totalBaseRowsRaw, int totalTargetRowsRaw) {
            this.sheetName = sheetName;
            this.status = status;
            this.columnHeaders = columnHeaders;
            this.headerRowValues = headerRowValues;
            this.rows = rows;
            this.baseRowCount = baseRowCount;
            this.targetRowCount = targetRowCount;
            this.addedRows = addedRows;
            this.removedRows = removedRows;
            this.modifiedRows = modifiedRows;
            this.unchangedRows = unchangedRows;
            this.changeRatio = changeRatio;
            this.highChurn = highChurn;
            this.truncatedRows = truncatedRows;
            this.truncatedCols = truncatedCols;
            this.diffTruncated = diffTruncated;
            this.totalDiffRows = totalDiffRows;
            this.fullSheetIncluded = fullSheetIncluded;
            this.totalBaseRowsRaw = totalBaseRowsRaw;
            this.totalTargetRowsRaw = totalTargetRowsRaw;
        }
    }

    /**
     * Phase 1: Streams through up to 200 sheets calculating compact row hashes and discarding cell text immediately.
     */
    public static WorkbookSummary summarizeWorkbook(Path file, String ext) throws Exception {
        if ("csv".equalsIgnoreCase(ext)) {
            CsvParsed csv = parseCsv(file);
            SheetFingerprint fp = fingerprintFromSheetData(csv.sheet);
            return new WorkbookSummary(List.of(fp), 1, false, csv.encoding);
        }
        if (FileDiffExtractors.hasOle2Header(file)) {
            throw new FileDiffExtractors.PasswordProtectedException("XLSX file is password-protected or encrypted");
        }
        List<SheetFingerprint> sheets = new ArrayList<>();
        int totalSheets = 0;
        boolean sheetsTruncated = false;

        try (OPCPackage pkg = OPCPackage.open(file.toFile(), PackageAccess.READ)) {
            XSSFReader reader = new XSSFReader(pkg);
            ReadOnlySharedStringsTable sst = new ReadOnlySharedStringsTable(pkg, false);
            StylesTable styles = null;
            try {
                styles = reader.getStylesTable();
            } catch (Exception ignored) {
            }
            XSSFReader.SheetIterator iter = (XSSFReader.SheetIterator) reader.getSheetsData();
            DataFormatter formatter = new DataFormatter(Locale.ROOT);

            while (iter.hasNext()) {
                try (InputStream sheetStream = iter.next()) {
                    totalSheets++;
                    String sheetName = iter.getSheetName();
                    if (sheets.size() >= MAX_SHEETS) {
                        sheetsTruncated = true;
                        continue;
                    }
                    sheets.add(streamSheetFingerprint(sheetName, sheetStream, styles, sst, formatter));
                }
            }
        }
        return new WorkbookSummary(sheets, totalSheets, sheetsTruncated, "UTF-8");
    }

    /**
     * Phase 1 pairing: compares two workbook summaries and pairs sheets (including smart CSV <-> XLSX first-sheet pairing).
     */
    public static List<SheetSummaryItem> compareWorkbookSummaries(
            WorkbookSummary base, String baseExt,
            WorkbookSummary target, String targetExt) {
        List<SheetSummaryItem> items = new ArrayList<>();

        // Smart pairing when comparing single-sheet CSV against XLSX without a literal "CSV" sheet
        boolean baseIsCsv = "csv".equalsIgnoreCase(baseExt);
        boolean targetIsCsv = "csv".equalsIgnoreCase(targetExt);
        if (baseIsCsv != targetIsCsv && !base.sheets.isEmpty() && !target.sheets.isEmpty()) {
            Map<String, SheetFingerprint> xlsxMap = new LinkedHashMap<>();
            List<SheetFingerprint> xlsxSheets = baseIsCsv ? target.sheets : base.sheets;
            for (SheetFingerprint s : xlsxSheets) {
                xlsxMap.put(s.name, s);
            }
            if (!xlsxMap.containsKey(CSV_SHEET_NAME)) {
                SheetFingerprint firstXlsx = xlsxSheets.get(0);
                SheetFingerprint csvSheet = baseIsCsv ? base.sheets.get(0) : target.sheets.get(0);
                SheetFingerprint pairedBase = baseIsCsv ? csvSheet : firstXlsx;
                SheetFingerprint pairedTarget = baseIsCsv ? firstXlsx : csvSheet;
                items.add(buildPairedSummaryItem(firstXlsx.name, pairedBase, pairedTarget));
                for (int i = 1; i < xlsxSheets.size(); i++) {
                    SheetFingerprint extra = xlsxSheets.get(i);
                    if (baseIsCsv) {
                        items.add(new SheetSummaryItem(extra.name, null, extra.name, SheetStatus.ADDED,
                                0, extra.rowCount, extra.rowCount, 0, 0, extra.truncatedRows, extra.truncatedCols));
                    } else {
                        items.add(new SheetSummaryItem(extra.name, extra.name, null, SheetStatus.REMOVED,
                                extra.rowCount, 0, 0, extra.rowCount, 0, extra.truncatedRows, extra.truncatedCols));
                    }
                }
                return items;
            }
        }

        Map<String, SheetFingerprint> baseByName = new LinkedHashMap<>();
        for (SheetFingerprint s : base.sheets) {
            baseByName.put(s.name, s);
        }
        Map<String, SheetFingerprint> targetByName = new LinkedHashMap<>();
        for (SheetFingerprint s : target.sheets) {
            targetByName.put(s.name, s);
        }

        // Preserve target order first, then any removed base sheets in base order
        for (SheetFingerprint ts : target.sheets) {
            SheetFingerprint bs = baseByName.get(ts.name);
            if (bs == null) {
                items.add(new SheetSummaryItem(ts.name, null, ts.name, SheetStatus.ADDED,
                        0, ts.rowCount, ts.rowCount, 0, 0, ts.truncatedRows, ts.truncatedCols));
            } else {
                items.add(buildPairedSummaryItem(ts.name, bs, ts));
            }
        }
        for (SheetFingerprint bs : base.sheets) {
            if (!targetByName.containsKey(bs.name)) {
                items.add(new SheetSummaryItem(bs.name, bs.name, null, SheetStatus.REMOVED,
                        bs.rowCount, 0, 0, bs.rowCount, 0, bs.truncatedRows, bs.truncatedCols));
            }
        }
        return items;
    }

    private static SheetSummaryItem buildPairedSummaryItem(String displayName, SheetFingerprint base, SheetFingerprint target) {
        if (Objects.equals(base.sheetHash, target.sheetHash)
                && base.rowCount == target.rowCount
                && base.truncatedRows == target.truncatedRows
                && base.truncatedCols == target.truncatedCols) {
            return new SheetSummaryItem(displayName, base.name, target.name, SheetStatus.UNCHANGED,
                    base.rowCount, target.rowCount, 0, 0, 0,
                    base.truncatedRows || target.truncatedRows,
                    base.truncatedCols || target.truncatedCols);
        }
        MyersDiffUtil.MyersRawResult raw = MyersDiffUtil.diffLists(base.rowHashes, target.rowHashes, 1000);
        int added = 0;
        int removed = 0;
        int modified = 0;
        int idx = 0;
        int totalOps = raw.ops.size();
        while (idx < totalOps) {
            if (raw.ops.get(idx).op == MyersDiffUtil.OpType.EQUAL) {
                idx++;
                continue;
            }
            int dels = 0;
            int ins = 0;
            while (idx < totalOps && raw.ops.get(idx).op != MyersDiffUtil.OpType.EQUAL) {
                if (raw.ops.get(idx).op == MyersDiffUtil.OpType.DELETE) {
                    dels++;
                } else if (raw.ops.get(idx).op == MyersDiffUtil.OpType.INSERT) {
                    ins++;
                }
                idx++;
            }
            int paired = Math.min(dels, ins);
            modified += paired;
            removed += (dels - paired);
            added += (ins - paired);
        }
        SheetStatus st = (added == 0 && removed == 0 && modified == 0) ? SheetStatus.UNCHANGED : SheetStatus.MODIFIED;
        return new SheetSummaryItem(displayName, base.name, target.name, st,
                base.rowCount, target.rowCount, added, removed, modified,
                base.truncatedRows || target.truncatedRows,
                base.truncatedCols || target.truncatedCols);
    }

    /**
     * Phase 2: Streams ONLY the requested sheet from base & target and builds Row-LCS + Cell Diff detail.
     */
    public static SheetDiffDetail diffSingleSheet(
            Path baseFile, String baseExt, String baseSheetName,
            Path targetFile, String targetExt, String targetSheetName,
            String displayName) throws Exception {
        SheetData baseData = baseSheetName != null ? extractSingleSheet(baseFile, baseExt, baseSheetName) : null;
        SheetData targetData = targetSheetName != null ? extractSingleSheet(targetFile, targetExt, targetSheetName) : null;
        return computeSheetDiff(displayName, baseData, targetData);
    }

    /**
     * Extracts ONLY the specified sheet by name via POI SAX streaming (or CSV parser).
     */
    public static SheetData extractSingleSheet(Path file, String ext, String targetSheetName) throws Exception {
        if ("csv".equalsIgnoreCase(ext)) {
            return parseCsv(file).sheet;
        }
        if (FileDiffExtractors.hasOle2Header(file)) {
            throw new FileDiffExtractors.PasswordProtectedException("XLSX file is password-protected or encrypted");
        }
        try (OPCPackage pkg = OPCPackage.open(file.toFile(), PackageAccess.READ)) {
            XSSFReader reader = new XSSFReader(pkg);
            ReadOnlySharedStringsTable sst = new ReadOnlySharedStringsTable(pkg, false);
            StylesTable styles = null;
            try {
                styles = reader.getStylesTable();
            } catch (Exception ignored) {
            }
            XSSFReader.SheetIterator iter = (XSSFReader.SheetIterator) reader.getSheetsData();
            DataFormatter formatter = new DataFormatter(Locale.ROOT);
            while (iter.hasNext()) {
                try (InputStream sheetStream = iter.next()) {
                    String name = iter.getSheetName();
                    if (Objects.equals(name, targetSheetName)) {
                        return streamSingleSheetData(name, sheetStream, styles, sst, formatter);
                    }
                }
            }
        }
        return null;
    }

    public static SheetDiffDetail computeSheetDiff(String displayName, SheetData base, SheetData target) {
        List<SheetRow> baseRows = base != null ? base.rows : Collections.emptyList();
        List<SheetRow> targetRows = target != null ? target.rows : Collections.emptyList();

        int maxCols = Math.max(base != null ? base.colCount : 0, target != null ? target.colCount : 0);
        maxCols = Math.min(maxCols, MAX_COLS_PER_SHEET);
        List<String> colHeaders = new ArrayList<>(maxCols);
        for (int c = 0; c < maxCols; c++) {
            colHeaders.add(columnIndexToLetter(c));
        }

        List<String> headerRowValues = Collections.emptyList();
        if (!targetRows.isEmpty()) {
            headerRowValues = padToCols(targetRows.get(0).cells, maxCols);
        } else if (!baseRows.isEmpty()) {
            headerRowValues = padToCols(baseRows.get(0).cells, maxCols);
        }

        SheetStatus status;
        if (base == null) {
            status = SheetStatus.ADDED;
        } else if (target == null) {
            status = SheetStatus.REMOVED;
        } else {
            status = SheetStatus.MODIFIED;
        }

        List<String> baseKeys = new ArrayList<>(baseRows.size());
        for (SheetRow r : baseRows) {
            baseKeys.add(rowKey(r.cells));
        }
        List<String> targetKeys = new ArrayList<>(targetRows.size());
        for (SheetRow r : targetRows) {
            targetKeys.add(rowKey(r.cells));
        }

        MyersDiffUtil.MyersRawResult raw = MyersDiffUtil.diffLists(baseKeys, targetKeys, MyersDiffUtil.DEFAULT_MAX_D);

        int rawAdded = 0;
        int rawRemoved = 0;
        int unchangedRows = 0;
        for (MyersDiffUtil.EditOp op : raw.ops) {
            if (op.op == MyersDiffUtil.OpType.EQUAL) {
                unchangedRows++;
            } else if (op.op == MyersDiffUtil.OpType.INSERT) {
                rawAdded++;
            } else if (op.op == MyersDiffUtil.OpType.DELETE) {
                rawRemoved++;
            }
        }

        int denom = baseRows.size() + targetRows.size();
        double changeRatio = denom == 0 ? 0.0 : (rawAdded + rawRemoved) / (double) denom;
        boolean highChurn = changeRatio > MyersDiffUtil.HIGH_CHURN_THRESHOLD;

        List<ExcelDiffRow> allRows = new ArrayList<>(raw.ops.size());
        int addedRows = 0;
        int removedRows = 0;
        int modifiedRows = 0;
        int totalDiffRows = 0;
        boolean diffTruncated = false;

        int idx = 0;
        int totalOps = raw.ops.size();
        while (idx < totalOps) {
            MyersDiffUtil.EditOp op = raw.ops.get(idx);
            if (op.op == MyersDiffUtil.OpType.EQUAL) {
                SheetRow br = baseRows.get(op.baseIndex);
                SheetRow tr = targetRows.get(op.targetIndex);
                allRows.add(new ExcelDiffRow(
                        MyersDiffUtil.OpType.EQUAL,
                        br.rowNumber,
                        tr.rowNumber,
                        buildEqualCells(tr.cells, maxCols),
                        0));
                idx++;
                continue;
            }
            List<MyersDiffUtil.EditOp> deletes = new ArrayList<>();
            List<MyersDiffUtil.EditOp> inserts = new ArrayList<>();
            while (idx < totalOps && raw.ops.get(idx).op != MyersDiffUtil.OpType.EQUAL) {
                MyersDiffUtil.EditOp cur = raw.ops.get(idx);
                if (cur.op == MyersDiffUtil.OpType.DELETE) {
                    deletes.add(cur);
                } else if (cur.op == MyersDiffUtil.OpType.INSERT) {
                    inserts.add(cur);
                }
                idx++;
            }
            int paired = Math.min(deletes.size(), inserts.size());
            for (int p = 0; p < paired; p++) {
                modifiedRows++;
                totalDiffRows++;
                if (totalDiffRows <= MAX_DIFF_ROWS) {
                    SheetRow br = baseRows.get(deletes.get(p).baseIndex);
                    SheetRow tr = targetRows.get(inserts.get(p).targetIndex);
                    allRows.add(new ExcelDiffRow(
                            MyersDiffUtil.OpType.MODIFY,
                            br.rowNumber,
                            tr.rowNumber,
                            buildModifiedCells(br.cells, tr.cells, maxCols),
                            0));
                } else {
                    diffTruncated = true;
                }
            }
            for (int p = paired; p < deletes.size(); p++) {
                removedRows++;
                totalDiffRows++;
                if (totalDiffRows <= MAX_DIFF_ROWS) {
                    SheetRow br = baseRows.get(deletes.get(p).baseIndex);
                    allRows.add(new ExcelDiffRow(
                            MyersDiffUtil.OpType.DELETE,
                            br.rowNumber,
                            null,
                            buildSingleSideCells(br.cells, maxCols, CellOp.REMOVED),
                            0));
                } else {
                    diffTruncated = true;
                }
            }
            for (int p = paired; p < inserts.size(); p++) {
                addedRows++;
                totalDiffRows++;
                if (totalDiffRows <= MAX_DIFF_ROWS) {
                    SheetRow tr = targetRows.get(inserts.get(p).targetIndex);
                    allRows.add(new ExcelDiffRow(
                            MyersDiffUtil.OpType.INSERT,
                            null,
                            tr.rowNumber,
                            buildSingleSideCells(tr.cells, maxCols, CellOp.ADDED),
                            0));
                } else {
                    diffTruncated = true;
                }
            }
        }

        if (base != null && target != null && addedRows == 0 && removedRows == 0 && modifiedRows == 0) {
            status = SheetStatus.UNCHANGED;
        }

        boolean fullSheetIncluded = allRows.size() <= FULL_SHEET_RESPONSE_THRESHOLD;
        List<ExcelDiffRow> emitted = fullSheetIncluded
                ? allRows
                : collapseFarUnchangedRows(allRows, CONTEXT_ROWS);

        return new SheetDiffDetail(
                displayName,
                status,
                colHeaders,
                headerRowValues,
                emitted,
                baseRows.size(),
                targetRows.size(),
                addedRows,
                removedRows,
                modifiedRows,
                unchangedRows,
                changeRatio,
                highChurn,
                (base != null && base.truncatedRows) || (target != null && target.truncatedRows),
                (base != null && base.truncatedCols) || (target != null && target.truncatedCols),
                diffTruncated,
                totalDiffRows,
                fullSheetIncluded,
                base != null ? base.totalRows : 0,
                target != null ? target.totalRows : 0
        );
    }

    private static List<ExcelDiffRow> collapseFarUnchangedRows(List<ExcelDiffRow> rows, int context) {
        int size = rows.size();
        boolean[] keep = new boolean[size];
        for (int i = 0; i < size; i++) {
            if (rows.get(i).op != MyersDiffUtil.OpType.EQUAL) {
                int start = Math.max(0, i - context);
                int end = Math.min(size - 1, i + context);
                for (int k = start; k <= end; k++) {
                    keep[k] = true;
                }
            }
        }
        List<ExcelDiffRow> out = new ArrayList<>();
        int skipped = 0;
        for (int i = 0; i < size; i++) {
            if (keep[i]) {
                if (skipped > 0) {
                    out.add(new ExcelDiffRow(MyersDiffUtil.OpType.COLLAPSED, null, null, Collections.emptyList(), skipped));
                    skipped = 0;
                }
                out.add(rows.get(i));
            } else {
                skipped++;
            }
        }
        if (skipped > 0) {
            out.add(new ExcelDiffRow(MyersDiffUtil.OpType.COLLAPSED, null, null, Collections.emptyList(), skipped));
        }
        return out;
    }

    private static List<CellDiff> buildEqualCells(List<String> cells, int maxCols) {
        List<CellDiff> list = new ArrayList<>(maxCols);
        for (int c = 0; c < maxCols; c++) {
            String val = c < cells.size() ? cells.get(c) : "";
            list.add(new CellDiff(c, CellOp.EQUAL, val, val));
        }
        return list;
    }

    private static List<CellDiff> buildSingleSideCells(List<String> cells, int maxCols, CellOp sideOp) {
        List<CellDiff> list = new ArrayList<>(maxCols);
        for (int c = 0; c < maxCols; c++) {
            String val = c < cells.size() ? cells.get(c) : "";
            if (sideOp == CellOp.REMOVED) {
                list.add(new CellDiff(c, val.isEmpty() ? CellOp.EQUAL : CellOp.REMOVED, val, ""));
            } else {
                list.add(new CellDiff(c, val.isEmpty() ? CellOp.EQUAL : CellOp.ADDED, "", val));
            }
        }
        return list;
    }

    private static List<CellDiff> buildModifiedCells(List<String> baseCells, List<String> targetCells, int maxCols) {
        List<CellDiff> list = new ArrayList<>(maxCols);
        for (int c = 0; c < maxCols; c++) {
            String bv = c < baseCells.size() ? baseCells.get(c) : "";
            String tv = c < targetCells.size() ? targetCells.get(c) : "";
            if (Objects.equals(bv, tv)) {
                list.add(new CellDiff(c, CellOp.EQUAL, bv, tv));
            } else if (bv.isEmpty()) {
                list.add(new CellDiff(c, CellOp.ADDED, bv, tv));
            } else if (tv.isEmpty()) {
                list.add(new CellDiff(c, CellOp.REMOVED, bv, tv));
            } else {
                list.add(new CellDiff(c, CellOp.MODIFIED, bv, tv));
            }
        }
        return list;
    }

    private static List<String> padToCols(List<String> cells, int maxCols) {
        List<String> out = new ArrayList<>(maxCols);
        for (int c = 0; c < maxCols; c++) {
            out.add(c < cells.size() ? cells.get(c) : "");
        }
        return out;
    }

    private static SheetFingerprint streamSheetFingerprint(
            String sheetName, InputStream sheetStream,
            StylesTable styles, ReadOnlySharedStringsTable sst, DataFormatter formatter) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        List<Long> rowHashes = new ArrayList<>();
        int[] stats = new int[]{ 0, 0 }; // [totalNonEmptyRows, maxCols]
        boolean[] truncFlags = new boolean[]{ false, false }; // [truncRows, truncCols]

        parseSheetSax(sheetStream, styles, sst, formatter, (rowNum, cells, sawTruncCol) -> {
            if (sawTruncCol) {
                truncFlags[1] = true;
            }
            if (cells.isEmpty()) {
                return;
            }
            stats[0]++;
            if (cells.size() > stats[1]) {
                stats[1] = cells.size();
            }
            if (rowHashes.size() < MAX_ROWS_PER_SHEET) {
                String key = rowKey(cells);
                long h = fnv1a64(key);
                rowHashes.add(h);
                byte[] bytes = key.getBytes(StandardCharsets.UTF_8);
                sha.update(bytes);
                sha.update((byte) '\n');
            } else {
                truncFlags[0] = true;
            }
        });

        String hashHex = HexFormat.of().formatHex(sha.digest());
        return new SheetFingerprint(sheetName, rowHashes.size(), stats[0], stats[1],
                truncFlags[0], truncFlags[1], hashHex, rowHashes);
    }

    private static SheetData streamSingleSheetData(
            String sheetName, InputStream sheetStream,
            StylesTable styles, ReadOnlySharedStringsTable sst, DataFormatter formatter) throws Exception {
        List<SheetRow> rows = new ArrayList<>();
        int[] stats = new int[]{ 0, 0 }; // [totalNonEmptyRows, maxCols]
        boolean[] truncFlags = new boolean[]{ false, false }; // [truncRows, truncCols]

        parseSheetSax(sheetStream, styles, sst, formatter, (rowNum, cells, sawTruncCol) -> {
            if (sawTruncCol) {
                truncFlags[1] = true;
            }
            if (cells.isEmpty()) {
                return;
            }
            stats[0]++;
            if (cells.size() > stats[1]) {
                stats[1] = cells.size();
            }
            if (rows.size() < MAX_ROWS_PER_SHEET) {
                rows.add(new SheetRow(rowNum + 1, cells));
            } else {
                truncFlags[0] = true;
            }
        });

        return new SheetData(sheetName, rows, stats[0], stats[1], truncFlags[0], truncFlags[1]);
    }

    @FunctionalInterface
    private interface RowConsumer {
        void accept(int zeroBasedRowNum, List<String> trimmedCells, boolean truncatedCols);
    }

    private static void parseSheetSax(
            InputStream sheetStream, StylesTable styles, ReadOnlySharedStringsTable sst,
            DataFormatter formatter, RowConsumer consumer) throws Exception {
        XMLReader parser = XMLHelper.newXMLReader();
        XSSFSheetXMLHandler.SheetContentsHandler contentsHandler = new XSSFSheetXMLHandler.SheetContentsHandler() {
            private int currentRow = -1;
            private int lastCol = -1;
            private boolean rowTruncCols = false;
            private List<String> currentCells = new ArrayList<>();

            @Override
            public void startRow(int rowNum) {
                currentRow = rowNum;
                lastCol = -1;
                rowTruncCols = false;
                currentCells = new ArrayList<>();
            }

            @Override
            public void endRow(int rowNum) {
                // Trim trailing empty cells
                int end = currentCells.size();
                while (end > 0 && currentCells.get(end - 1).isEmpty()) {
                    end--;
                }
                List<String> trimmed = end == 0 ? Collections.emptyList()
                        : new ArrayList<>(currentCells.subList(0, end));
                consumer.accept(currentRow >= 0 ? currentRow : rowNum, trimmed, rowTruncCols);
            }

            @Override
            public void cell(String cellReference, String formattedValue, XSSFComment comment) {
                int colIdx;
                if (cellReference != null && !cellReference.isEmpty()) {
                    colIdx = parseColIndex(cellReference);
                } else {
                    colIdx = lastCol + 1;
                }
                lastCol = colIdx;
                if (colIdx < 0) {
                    return;
                }
                if (colIdx >= MAX_COLS_PER_SHEET) {
                    rowTruncCols = true;
                    return;
                }
                while (currentCells.size() < colIdx) {
                    currentCells.add("");
                }
                String cleaned = formattedValue == null ? "" : formattedValue.trim();
                if (colIdx < currentCells.size()) {
                    currentCells.set(colIdx, cleaned);
                } else {
                    currentCells.add(cleaned);
                }
            }
        };

        // formulasNotResults = false -> always emit cached formatted display value, ignoring formula strings
        XSSFSheetXMLHandler xmlHandler = new XSSFSheetXMLHandler(styles, sst, contentsHandler, formatter, false);
        parser.setContentHandler(xmlHandler);
        parser.parse(new InputSource(sheetStream));
    }

    private static int parseColIndex(String cellRef) {
        int i = 0;
        int len = cellRef.length();
        while (i < len && Character.isLetter(cellRef.charAt(i))) {
            i++;
        }
        if (i == 0) {
            return -1;
        }
        return CellReference.convertColStringToIndex(cellRef.substring(0, i));
    }

    private static final class CsvParsed {
        final SheetData sheet;
        final String encoding;

        CsvParsed(SheetData sheet, String encoding) {
            this.sheet = sheet;
            this.encoding = encoding;
        }
    }

    /**
     * Parses RFC 4180 CSV (supporting UTF-8 BOM + MS950/Big5 fallback, quoted commas/newlines/escaped quotes).
     */
    private static CsvParsed parseCsv(Path file) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        FileDiffExtractors.DecodedText decoded = FileDiffExtractors.decodeTextBytes(bytes);
        String text = decoded.text;
        List<SheetRow> rows = new ArrayList<>();
        int totalRows = 0;
        int maxCols = 0;
        boolean truncRows = false;
        boolean truncCols = false;

        int len = text.length();
        int pos = 0;
        int rowIndex = 0;

        while (pos < len) {
            List<String> cells = new ArrayList<>();
            boolean rowHasTruncCol = false;

            while (true) {
                StringBuilder field = new StringBuilder();
                if (pos < len && text.charAt(pos) == '"') {
                    pos++; // opening quote
                    while (pos < len) {
                        char ch = text.charAt(pos++);
                        if (ch == '"') {
                            if (pos < len && text.charAt(pos) == '"') {
                                field.append('"');
                                pos++;
                            } else {
                                break;
                            }
                        } else {
                            field.append(ch);
                        }
                    }
                    // Consume until comma or newline
                    while (pos < len && text.charAt(pos) != ',' && text.charAt(pos) != '\r' && text.charAt(pos) != '\n') {
                        pos++;
                    }
                } else {
                    while (pos < len && text.charAt(pos) != ',' && text.charAt(pos) != '\r' && text.charAt(pos) != '\n') {
                        field.append(text.charAt(pos++));
                    }
                }

                if (cells.size() < MAX_COLS_PER_SHEET) {
                    cells.add(field.toString().trim());
                } else {
                    rowHasTruncCol = true;
                }

                if (pos < len && text.charAt(pos) == ',') {
                    pos++;
                    continue;
                }
                if (pos < len && text.charAt(pos) == '\r') {
                    pos++;
                    if (pos < len && text.charAt(pos) == '\n') {
                        pos++;
                    }
                } else if (pos < len && text.charAt(pos) == '\n') {
                    pos++;
                }
                break;
            }

            rowIndex++;
            int end = cells.size();
            while (end > 0 && cells.get(end - 1).isEmpty()) {
                end--;
            }
            if (end > 0) {
                totalRows++;
                if (rowHasTruncCol) {
                    truncCols = true;
                }
                if (end > maxCols) {
                    maxCols = end;
                }
                if (rows.size() < MAX_ROWS_PER_SHEET) {
                    rows.add(new SheetRow(rowIndex, new ArrayList<>(cells.subList(0, end))));
                } else {
                    truncRows = true;
                }
            }
        }

        return new CsvParsed(
                new SheetData(CSV_SHEET_NAME, rows, totalRows, maxCols, truncRows, truncCols),
                decoded.encoding);
    }

    private static SheetFingerprint fingerprintFromSheetData(SheetData data) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        List<Long> rowHashes = new ArrayList<>(data.rows.size());
        for (SheetRow r : data.rows) {
            String key = rowKey(r.cells);
            rowHashes.add(fnv1a64(key));
            sha.update(key.getBytes(StandardCharsets.UTF_8));
            sha.update((byte) '\n');
        }
        return new SheetFingerprint(data.name, data.rows.size(), data.totalRows, data.colCount,
                data.truncatedRows, data.truncatedCols, HexFormat.of().formatHex(sha.digest()), rowHashes);
    }

    private static String rowKey(List<String> cells) {
        return String.join("\u001F", cells);
    }

    private static long fnv1a64(String s) {
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            hash ^= (c & 0xFF);
            hash *= 0x100000001b3L;
            hash ^= ((c >>> 8) & 0xFF);
            hash *= 0x100000001b3L;
        }
        return hash;
    }

    public static String columnIndexToLetter(int index) {
        StringBuilder sb = new StringBuilder();
        int n = index;
        while (n >= 0) {
            sb.append((char) ('A' + (n % 26)));
            n = (n / 26) - 1;
        }
        return sb.reverse().toString();
    }
}

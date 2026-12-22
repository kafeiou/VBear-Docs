package com.sismics.docs.core.util;

import com.google.common.base.Strings;
import com.sismics.docs.core.dao.GroupDao;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.model.jpa.Group;
import com.sismics.docs.core.model.jpa.User;

import jakarta.json.*;
import java.io.StringReader;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Utility for validating, normalizing, and formatting dynamic workflow form fields & submitted form data.
 * Supports 10 component types: TEXT, TEXTAREA, NUMBER, DATE, DATE_RANGE, DATETIME_RANGE,
 * SELECT, CHECKBOX_GROUP, CHECKBOX, USER_PICKER.
 */
public final class WorkflowFormUtil {
    public static final Set<String> VALID_TYPES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "TEXT", "TEXTAREA", "NUMBER", "DATE", "DATE_RANGE", "DATETIME_RANGE",
            "SELECT", "CHECKBOX_GROUP", "CHECKBOX", "USER_PICKER", "TARGET_PICKER", "GRID", "LABEL"
    )));

    public static final Set<String> VALID_LABEL_TONES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "default", "info", "warn"
    )));

    private static final java.util.regex.Pattern MD_LINK_PATTERN = java.util.regex.Pattern.compile(
            "\\[([^\\]\\r\\n]+)\\]\\(((?:https?://|mailto:)[^\\s)\\r\\n]+)\\)",
            java.util.regex.Pattern.CASE_INSENSITIVE
    );

    /**
     * Converts LABEL markdown links [text](url) into clean plain text "text (url)" for PDF export.
     */
    public static String formatLabelContentForPdf(String content) {
        if (Strings.isNullOrEmpty(content)) {
            return "-";
        }
        String trimmed = content.trim();
        if (trimmed.isEmpty()) {
            return "-";
        }
        java.util.regex.Matcher m = MD_LINK_PATTERN.matcher(trimmed);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String text = m.group(1).trim();
            String url = m.group(2).trim();
            String replacement = text.equalsIgnoreCase(url) ? url : (text + " (" + url + ")");
            m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    public static final Set<String> VALID_GRID_COLUMN_TYPES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "TEXT", "TEXTAREA", "NUMBER", "DATE", "SELECT", "CHECKBOX"
    )));

    public static final int DEFAULT_GRID_MAX_ROWS = 200;
    public static final int MAX_GRID_MAX_ROWS = 500;
    public static final int MAX_GRID_COLUMNS = 20;

    /**
     * Safely converts a native-query column value (String or H2 java.sql.Clob) to String (or null).
     */
    public static String clobToString(Object val) {
        if (val == null) {
            return null;
        }
        if (val instanceof String) {
            return (String) val;
        }
        if (val instanceof java.sql.Clob) {
            try {
                java.sql.Clob clob = (java.sql.Clob) val;
                long len = clob.length();
                return len <= 0 ? "" : clob.getSubString(1, (int) Math.min(len, Integer.MAX_VALUE));
            } catch (Exception e) {
                return "";
            }
        }
        return String.valueOf(val);
    }

    private WorkflowFormUtil() {
    }

    /**
     * Validates a form_fields JSON array string and returns its canonical JSON string (or null if empty).
     * Throws IllegalArgumentException on validation failure.
     */
    public static String validateAndNormalizeFieldsJson(String rawJson) {
        if (Strings.isNullOrEmpty(rawJson) || rawJson.trim().isEmpty()) {
            return null;
        }
        if (rawJson.length() > 200000) {
            throw new IllegalArgumentException("form_fields exceeds maximum length of 200000 characters");
        }
        JsonArray arr;
        try (JsonReader reader = Json.createReader(new StringReader(rawJson))) {
            arr = reader.readArray();
        } catch (Exception e) {
            throw new IllegalArgumentException("form_fields must be a valid JSON array");
        }
        if (arr.isEmpty()) {
            return null;
        }
        JsonArray normalized = validateAndNormalizeFieldsArray(arr);
        String out = normalized.toString();
        if (out.length() > 200000) {
            throw new IllegalArgumentException("form_fields exceeds maximum length of 200000 characters");
        }
        return out;
    }

    /**
     * Validates and normalizes a JsonArray of field definitions.
     */
    public static JsonArray validateAndNormalizeFieldsArray(JsonArray arr) {
        Set<String> seenKeys = new HashSet<>();
        JsonArrayBuilder out = Json.createArrayBuilder();

        for (int i = 0; i < arr.size(); i++) {
            if (arr.get(i).getValueType() != JsonValue.ValueType.OBJECT) {
                throw new IllegalArgumentException("Each form field must be a JSON object");
            }
            JsonObject f = arr.getJsonObject(i);

            String type = f.getString("type", "").trim().toUpperCase(Locale.ROOT);
            if (!VALID_TYPES.contains(type)) {
                throw new IllegalArgumentException("Unsupported form field type: " + type);
            }

            String label = f.getString("label", "").trim();
            if (label.isEmpty() || label.length() > 100) {
                throw new IllegalArgumentException("Form field label must be 1..100 characters");
            }

            String key = f.getString("key", "").trim();
            if (key.isEmpty()) {
                key = "field_" + (i + 1);
            }
            if (!key.matches("[a-zA-Z0-9_\\-]{1,64}")) {
                throw new IllegalArgumentException("Form field key must match [a-zA-Z0-9_-]{1,64}: " + key);
            }
            if (!seenKeys.add(key)) {
                throw new IllegalArgumentException("Duplicate form field key: " + key);
            }

            boolean isLabel = "LABEL".equals(type);
            boolean required = !isLabel && f.getBoolean("required", false);
            boolean showInSummary = !isLabel && f.getBoolean("show_in_summary", false);
            String placeholder = isLabel ? "" : f.getString("placeholder", "").trim();
            if (placeholder.length() > 200) {
                placeholder = placeholder.substring(0, 200);
            }

            JsonObjectBuilder fb = Json.createObjectBuilder()
                    .add("key", key)
                    .add("type", type)
                    .add("label", label)
                    .add("required", required);
            if (showInSummary) {
                fb.add("show_in_summary", true);
            }
            if (!placeholder.isEmpty()) {
                fb.add("placeholder", placeholder);
            }

            if (isLabel) {
                String content = f.getString("content", "").trim();
                if (content.length() > 2000) {
                    throw new IllegalArgumentException("LABEL field '" + label + "' content exceeds maximum length of 2000 characters");
                }
                String tone = f.getString("tone", "default").trim().toLowerCase(Locale.ROOT);
                if (!VALID_LABEL_TONES.contains(tone)) {
                    tone = "default";
                }
                boolean showInPdf = f.getBoolean("show_in_pdf", true);
                fb.add("content", content);
                fb.add("tone", tone);
                fb.add("show_in_pdf", showInPdf);
            } else {
                JsonArray cleanEditableBy = normalizeStageTokenArray(f, "editable_by", false);
                if (cleanEditableBy != null) {
                    fb.add("editable_by", cleanEditableBy);
                }
            }
            JsonArray cleanVisibleTo = normalizeStageTokenArray(f, "visible_to", true);
            if (cleanVisibleTo != null) {
                fb.add("visible_to", cleanVisibleTo);
            }

            if ("SELECT".equals(type) || "CHECKBOX_GROUP".equals(type)) {
                if (!f.containsKey("options") || f.get("options").getValueType() != JsonValue.ValueType.ARRAY) {
                    throw new IllegalArgumentException(type + " field '" + label + "' requires an options array");
                }
                JsonArray opts = f.getJsonArray("options");
                JsonArrayBuilder cleanOpts = Json.createArrayBuilder();
                int optCount = 0;
                for (int j = 0; j < opts.size(); j++) {
                    if (opts.get(j).getValueType() == JsonValue.ValueType.STRING) {
                        String opt = opts.getString(j).trim();
                        if (!opt.isEmpty()) {
                            cleanOpts.add(opt);
                            optCount++;
                        }
                    }
                }
                if (optCount == 0) {
                    throw new IllegalArgumentException(type + " field '" + label + "' must have at least 1 option");
                }
                fb.add("options", cleanOpts);
            }

            if ("NUMBER".equals(type)) {
                String unit = f.getString("unit", "").trim();
                if (unit.length() > 20) {
                    unit = unit.substring(0, 20);
                }
                if (!unit.isEmpty()) {
                    fb.add("unit", unit);
                }
                Double minVal = readOptionalNumber(f, "min");
                Double maxVal = readOptionalNumber(f, "max");
                if (minVal != null && maxVal != null && minVal > maxVal) {
                    throw new IllegalArgumentException("NUMBER field '" + label + "' min cannot exceed max");
                }
                if (minVal != null) {
                    fb.add("min", minVal);
                }
                if (maxVal != null) {
                    fb.add("max", maxVal);
                }
            }

            if ("GRID".equals(type)) {
                if (!f.containsKey("columns") || f.get("columns").getValueType() != JsonValue.ValueType.ARRAY) {
                    throw new IllegalArgumentException("GRID field '" + label + "' requires a columns array");
                }
                JsonArray cols = f.getJsonArray("columns");
                if (cols.isEmpty() || cols.size() > MAX_GRID_COLUMNS) {
                    throw new IllegalArgumentException("GRID field '" + label + "' must define 1.." + MAX_GRID_COLUMNS + " columns");
                }
                Set<String> seenColKeys = new HashSet<>();
                JsonArrayBuilder cleanCols = Json.createArrayBuilder();
                for (int ci = 0; ci < cols.size(); ci++) {
                    if (cols.get(ci).getValueType() != JsonValue.ValueType.OBJECT) {
                        throw new IllegalArgumentException("Each column in GRID '" + label + "' must be a JSON object");
                    }
                    JsonObject col = cols.getJsonObject(ci);
                    String cType = col.getString("type", "TEXT").trim().toUpperCase(Locale.ROOT);
                    if (!VALID_GRID_COLUMN_TYPES.contains(cType)) {
                        throw new IllegalArgumentException("Unsupported GRID column type: " + cType);
                    }
                    String cLabel = col.getString("label", "").trim();
                    if (cLabel.isEmpty() || cLabel.length() > 100) {
                        throw new IllegalArgumentException("GRID column label must be 1..100 characters");
                    }
                    String cKey = col.getString("key", "").trim();
                    if (cKey.isEmpty()) {
                        cKey = "col_" + (ci + 1);
                    }
                    if (!cKey.matches("[a-zA-Z0-9_\\-]{1,64}")) {
                        throw new IllegalArgumentException("GRID column key must match [a-zA-Z0-9_-]{1,64}: " + cKey);
                    }
                    if (!seenColKeys.add(cKey)) {
                        throw new IllegalArgumentException("Duplicate GRID column key in '" + label + "': " + cKey);
                    }
                    JsonObjectBuilder cb = Json.createObjectBuilder()
                            .add("key", cKey)
                            .add("label", cLabel)
                            .add("type", cType)
                            .add("required", col.getBoolean("required", false));
                    if ("SELECT".equals(cType)) {
                        if (!col.containsKey("options") || col.get("options").getValueType() != JsonValue.ValueType.ARRAY) {
                            throw new IllegalArgumentException("GRID SELECT column '" + cLabel + "' requires an options array");
                        }
                        JsonArray cOpts = col.getJsonArray("options");
                        JsonArrayBuilder cleanCOpts = Json.createArrayBuilder();
                        int cOptCount = 0;
                        for (int oi = 0; oi < cOpts.size(); oi++) {
                            if (cOpts.get(oi).getValueType() == JsonValue.ValueType.STRING) {
                                String opt = cOpts.getString(oi).trim();
                                if (!opt.isEmpty()) {
                                    cleanCOpts.add(opt);
                                    cOptCount++;
                                }
                            }
                        }
                        if (cOptCount == 0) {
                            throw new IllegalArgumentException("GRID SELECT column '" + cLabel + "' must have at least 1 option");
                        }
                        cb.add("options", cleanCOpts);
                    }
                    cleanCols.add(cb);
                }
                int maxRows = DEFAULT_GRID_MAX_ROWS;
                Double rawMaxRows = readOptionalNumber(f, "max_rows");
                if (rawMaxRows != null) {
                    int mr = rawMaxRows.intValue();
                    if (mr < 1 || mr > MAX_GRID_MAX_ROWS) {
                        throw new IllegalArgumentException("GRID field '" + label + "' max_rows must be 1.." + MAX_GRID_MAX_ROWS);
                    }
                    maxRows = mr;
                }
                fb.add("max_rows", maxRows);
                fb.add("columns", cleanCols);
            }

            out.add(fb);
        }
        return out.build();
    }

    /**
     * Checks whether a form_fields JSON string defines at least one field.
     */
    public static boolean hasFormFields(String fieldsJson) {
        if (Strings.isNullOrEmpty(fieldsJson) || fieldsJson.trim().isEmpty()) {
            return false;
        }
        try (JsonReader r = Json.createReader(new StringReader(fieldsJson))) {
            return !r.readArray().isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Validates and normalizes submitted form data JSON against the snapshotted form_fields JSON definition.
     * When enforceRequired is false (e.g., on REJECTED transition), missing required fields are permitted.
     * Returns canonical JSON object string, or null if no fields are defined.
     */
    public static String validateAndNormalizeFormData(String fieldsJson, String rawDataJson, boolean enforceRequired) {
        if (!hasFormFields(fieldsJson)) {
            return null;
        }
        JsonArray fields;
        try (JsonReader r = Json.createReader(new StringReader(fieldsJson))) {
            fields = r.readArray();
        }
        JsonObject input = Json.createObjectBuilder().build();
        if (!Strings.isNullOrEmpty(rawDataJson) && !rawDataJson.trim().isEmpty()) {
            try (JsonReader r = Json.createReader(new StringReader(rawDataJson))) {
                input = r.readObject();
            } catch (Exception e) {
                throw new IllegalArgumentException("formData must be a valid JSON object");
            }
        }

        UserDao userDao = new UserDao();
        JsonObjectBuilder clean = Json.createObjectBuilder();

        for (int i = 0; i < fields.size(); i++) {
            JsonObject field = fields.getJsonObject(i);
            String key = field.getString("key");
            String type = field.getString("type");
            String label = field.getString("label");
            boolean required = enforceRequired && field.getBoolean("required", false);
            JsonValue rawVal = input.get(key);
            boolean isNullOrMissing = rawVal == null || rawVal.getValueType() == JsonValue.ValueType.NULL;

            switch (type) {
                case "LABEL":
                    // Display-only label component; never required and never stored in form_data
                    break;
                case "TEXT":
                case "TEXTAREA": {
                    String str = isNullOrMissing ? "" : readStringValue(rawVal).trim();
                    if (str.isEmpty()) {
                        if (required) throw new IllegalArgumentException("Field '" + label + "' is required");
                    } else {
                        int maxLen = "TEXT".equals(type) ? 500 : 4000;
                        if (str.length() > maxLen) {
                            throw new IllegalArgumentException("Field '" + label + "' exceeds maximum length");
                        }
                        clean.add(key, str);
                    }
                    break;
                }
                case "NUMBER": {
                    String numStr = isNullOrMissing ? "" : readStringValue(rawVal).trim();
                    if (numStr.isEmpty()) {
                        if (required) throw new IllegalArgumentException("Field '" + label + "' is required");
                    } else {
                        BigDecimal bd;
                        try {
                            bd = new BigDecimal(numStr);
                        } catch (NumberFormatException e) {
                            throw new IllegalArgumentException("Field '" + label + "' must be a valid number");
                        }
                        Double min = readOptionalNumber(field, "min");
                        Double max = readOptionalNumber(field, "max");
                        if (min != null && bd.doubleValue() < min) {
                            throw new IllegalArgumentException("Field '" + label + "' must be >= " + min);
                        }
                        if (max != null && bd.doubleValue() > max) {
                            throw new IllegalArgumentException("Field '" + label + "' must be <= " + max);
                        }
                        clean.add(key, bd);
                    }
                    break;
                }
                case "DATE": {
                    String str = isNullOrMissing ? "" : readStringValue(rawVal).trim();
                    if (str.isEmpty()) {
                        if (required) throw new IllegalArgumentException("Field '" + label + "' is required");
                    } else {
                        try {
                            LocalDate.parse(str);
                        } catch (Exception e) {
                            throw new IllegalArgumentException("Field '" + label + "' must be a valid date (yyyy-MM-dd)");
                        }
                        clean.add(key, str);
                    }
                    break;
                }
                case "DATE_RANGE": {
                    String start = "";
                    String end = "";
                    if (!isNullOrMissing && rawVal.getValueType() == JsonValue.ValueType.OBJECT) {
                        JsonObject obj = (JsonObject) rawVal;
                        start = obj.getString("start", "").trim();
                        end = obj.getString("end", "").trim();
                    }
                    if (start.isEmpty() && end.isEmpty()) {
                        if (required) throw new IllegalArgumentException("Field '" + label + "' is required");
                    } else {
                        if (start.isEmpty() || end.isEmpty()) {
                            throw new IllegalArgumentException("Field '" + label + "' requires both start and end dates");
                        }
                        LocalDate sDate;
                        LocalDate eDate;
                        try {
                            sDate = LocalDate.parse(start);
                            eDate = LocalDate.parse(end);
                        } catch (Exception e) {
                            throw new IllegalArgumentException("Field '" + label + "' must contain valid dates (yyyy-MM-dd)");
                        }
                        if (eDate.isBefore(sDate)) {
                            throw new IllegalArgumentException("Field '" + label + "' end date cannot be before start date");
                        }
                        clean.add(key, Json.createObjectBuilder().add("start", start).add("end", end));
                    }
                    break;
                }
                case "DATETIME_RANGE": {
                    String start = "";
                    String end = "";
                    if (!isNullOrMissing && rawVal.getValueType() == JsonValue.ValueType.OBJECT) {
                        JsonObject obj = (JsonObject) rawVal;
                        start = obj.getString("start", "").trim();
                        end = obj.getString("end", "").trim();
                    }
                    if (start.isEmpty() && end.isEmpty()) {
                        if (required) throw new IllegalArgumentException("Field '" + label + "' is required");
                    } else {
                        if (start.isEmpty() || end.isEmpty()) {
                            throw new IllegalArgumentException("Field '" + label + "' requires both start and end date-times");
                        }
                        LocalDateTime sDt;
                        LocalDateTime eDt;
                        try {
                            sDt = LocalDateTime.parse(start);
                            eDt = LocalDateTime.parse(end);
                        } catch (Exception e) {
                            throw new IllegalArgumentException("Field '" + label + "' must contain valid ISO date-times");
                        }
                        if (eDt.isBefore(sDt)) {
                            throw new IllegalArgumentException("Field '" + label + "' end date-time cannot be before start date-time");
                        }
                        clean.add(key, Json.createObjectBuilder().add("start", start).add("end", end));
                    }
                    break;
                }
                case "SELECT": {
                    String str = isNullOrMissing ? "" : readStringValue(rawVal).trim();
                    if (str.isEmpty()) {
                        if (required) throw new IllegalArgumentException("Field '" + label + "' is required");
                    } else {
                        Set<String> allowed = extractOptions(field);
                        if (!allowed.contains(str)) {
                            throw new IllegalArgumentException("Invalid option for field '" + label + "': " + str);
                        }
                        clean.add(key, str);
                    }
                    break;
                }
                case "CHECKBOX_GROUP": {
                    List<String> selected = new ArrayList<>();
                    Set<String> allowed = extractOptions(field);
                    if (!isNullOrMissing && rawVal.getValueType() == JsonValue.ValueType.ARRAY) {
                        JsonArray arr = (JsonArray) rawVal;
                        for (int j = 0; j < arr.size(); j++) {
                            String item = readStringValue(arr.get(j)).trim();
                            if (!item.isEmpty()) {
                                if (!allowed.contains(item)) {
                                    throw new IllegalArgumentException("Invalid option for field '" + label + "': " + item);
                                }
                                if (!selected.contains(item)) {
                                    selected.add(item);
                                }
                            }
                        }
                    }
                    if (selected.isEmpty()) {
                        if (required) throw new IllegalArgumentException("Field '" + label + "' requires at least 1 selection");
                    } else {
                        JsonArrayBuilder ab = Json.createArrayBuilder();
                        for (String s : selected) ab.add(s);
                        clean.add(key, ab);
                    }
                    break;
                }
                case "CHECKBOX": {
                    boolean checked = !isNullOrMissing && (rawVal.getValueType() == JsonValue.ValueType.TRUE
                            || "true".equalsIgnoreCase(readStringValue(rawVal)));
                    if (required && !checked) {
                        throw new IllegalArgumentException("Field '" + label + "' must be checked");
                    }
                    if (checked) {
                        clean.add(key, true);
                    }
                    break;
                }
                case "USER_PICKER": {
                    String username = isNullOrMissing ? "" : readStringValue(rawVal).trim();
                    if (username.isEmpty()) {
                        if (required) throw new IllegalArgumentException("Field '" + label + "' is required");
                    } else {
                        if ("guest".equalsIgnoreCase(username)) {
                            throw new IllegalArgumentException("Invalid user for field '" + label + "': " + username);
                        }
                        User u = userDao.getActiveByUsername(username);
                        if (u == null) {
                            throw new IllegalArgumentException("Invalid user for field '" + label + "': " + username);
                        }
                        clean.add(key, u.getUsername());
                    }
                    break;
                }
                case "TARGET_PICKER": {
                    GroupDao groupDao = new GroupDao();
                    List<JsonObject> normalizedTargets = new ArrayList<>();
                    Set<String> dedup = new HashSet<>();
                    if (!isNullOrMissing && rawVal.getValueType() == JsonValue.ValueType.ARRAY) {
                        JsonArray arr = (JsonArray) rawVal;
                        if (arr.size() > 30) {
                            throw new IllegalArgumentException("Field '" + label + "' cannot exceed 30 targets");
                        }
                        for (int j = 0; j < arr.size(); j++) {
                            if (arr.get(j).getValueType() != JsonValue.ValueType.OBJECT) {
                                throw new IllegalArgumentException("Invalid target item in field '" + label + "'");
                            }
                            JsonObject item = arr.getJsonObject(j);
                            String tType = item.getString("type", "").trim().toUpperCase(Locale.ROOT);
                            String tName = item.getString("name", "").trim();
                            if ((!"USER".equals(tType) && !"GROUP".equals(tType)) || tName.isEmpty()) {
                                throw new IllegalArgumentException("Invalid target in field '" + label + "'");
                            }
                            if ("USER".equals(tType)) {
                                if ("guest".equalsIgnoreCase(tName)) {
                                    throw new IllegalArgumentException("Invalid user for field '" + label + "': " + tName);
                                }
                                User u = userDao.getActiveByUsername(tName);
                                if (u == null || u.getDisableDate() != null) {
                                    throw new IllegalArgumentException("Invalid user for field '" + label + "': " + tName);
                                }
                                tName = u.getUsername();
                            } else {
                                Group g = groupDao.getActiveByName(tName);
                                if (g == null) {
                                    throw new IllegalArgumentException("Invalid group for field '" + label + "': " + tName);
                                }
                                tName = g.getName();
                            }
                            String dedupKey = tType + ":" + tName;
                            if (dedup.add(dedupKey)) {
                                normalizedTargets.add(Json.createObjectBuilder()
                                        .add("type", tType)
                                        .add("name", tName)
                                        .build());
                            }
                        }
                    }
                    if (normalizedTargets.isEmpty()) {
                        if (required) throw new IllegalArgumentException("Field '" + label + "' requires at least 1 selection");
                    } else {
                        JsonArrayBuilder ab = Json.createArrayBuilder();
                        for (JsonObject t : normalizedTargets) {
                            ab.add(t);
                        }
                        clean.add(key, ab);
                    }
                    break;
                }
                case "GRID": {
                    int maxRows = field.getInt("max_rows", DEFAULT_GRID_MAX_ROWS);
                    JsonArray cols = field.containsKey("columns") && field.get("columns").getValueType() == JsonValue.ValueType.ARRAY
                            ? field.getJsonArray("columns")
                            : Json.createArrayBuilder().build();
                    JsonArrayBuilder cleanRows = Json.createArrayBuilder();
                    int rowCount = 0;
                    if (!isNullOrMissing) {
                        if (rawVal.getValueType() != JsonValue.ValueType.ARRAY) {
                            throw new IllegalArgumentException("Field '" + label + "' must be a JSON array of row objects");
                        }
                        JsonArray rawRows = (JsonArray) rawVal;
                        if (rawRows.size() > maxRows) {
                            throw new IllegalArgumentException("Field '" + label + "' exceeds maximum of " + maxRows + " rows");
                        }
                        for (int ri = 0; ri < rawRows.size(); ri++) {
                            if (rawRows.get(ri).getValueType() != JsonValue.ValueType.OBJECT) {
                                throw new IllegalArgumentException("Row #" + (ri + 1) + " in '" + label + "' must be a JSON object");
                            }
                            JsonObject rawRow = rawRows.getJsonObject(ri);
                            JsonObjectBuilder cleanRow = Json.createObjectBuilder();
                            boolean anyCellPopulated = false;
                            // Only keep keys defined in columns[] (silently strip unknown extra ERP keys)
                            for (int ci = 0; ci < cols.size(); ci++) {
                                JsonObject col = cols.getJsonObject(ci);
                                String cKey = col.getString("key");
                                String cLabel = col.getString("label", cKey);
                                String cType = col.getString("type", "TEXT");
                                boolean cReq = enforceRequired && col.getBoolean("required", false);
                                JsonValue cellVal = rawRow.get(cKey);
                                boolean cellEmpty = cellVal == null || cellVal.getValueType() == JsonValue.ValueType.NULL;

                                switch (cType) {
                                    case "NUMBER": {
                                        if (cellEmpty || (cellVal.getValueType() == JsonValue.ValueType.STRING && ((JsonString) cellVal).getString().trim().isEmpty())) {
                                            if (cReq) {
                                                throw new IllegalArgumentException("Row #" + (ri + 1) + " column '" + cLabel + "' in '" + label + "' is required");
                                            }
                                        } else {
                                            BigDecimal bd;
                                            try {
                                                String s = cellVal.getValueType() == JsonValue.ValueType.NUMBER
                                                        ? cellVal.toString()
                                                        : readStringValue(cellVal).trim();
                                                bd = new BigDecimal(s);
                                            } catch (Exception e) {
                                                throw new IllegalArgumentException("Row #" + (ri + 1) + " column '" + cLabel + "' in '" + label + "' must be a valid number");
                                            }
                                            cleanRow.add(cKey, bd);
                                            anyCellPopulated = true;
                                        }
                                        break;
                                    }
                                    case "DATE": {
                                        String ds = cellEmpty ? "" : readStringValue(cellVal).trim();
                                        if (ds.isEmpty()) {
                                            if (cReq) {
                                                throw new IllegalArgumentException("Row #" + (ri + 1) + " column '" + cLabel + "' in '" + label + "' is required");
                                            }
                                        } else {
                                            try {
                                                LocalDate.parse(ds);
                                            } catch (Exception e) {
                                                throw new IllegalArgumentException("Row #" + (ri + 1) + " column '" + cLabel + "' in '" + label + "' must be YYYY-MM-DD");
                                            }
                                            cleanRow.add(cKey, ds);
                                            anyCellPopulated = true;
                                        }
                                        break;
                                    }
                                    case "SELECT": {
                                        String sel = cellEmpty ? "" : readStringValue(cellVal).trim();
                                        if (sel.isEmpty()) {
                                            if (cReq) {
                                                throw new IllegalArgumentException("Row #" + (ri + 1) + " column '" + cLabel + "' in '" + label + "' is required");
                                            }
                                        } else {
                                            Set<String> allowed = extractOptions(col);
                                            if (!allowed.contains(sel)) {
                                                throw new IllegalArgumentException("Row #" + (ri + 1) + " column '" + cLabel + "' in '" + label + "' has invalid option: " + sel);
                                            }
                                            cleanRow.add(cKey, sel);
                                            anyCellPopulated = true;
                                        }
                                        break;
                                    }
                                    case "CHECKBOX": {
                                        boolean b = !cellEmpty && (cellVal.getValueType() == JsonValue.ValueType.TRUE
                                                || "true".equalsIgnoreCase(readStringValue(cellVal).trim()));
                                        if (cReq && !b) {
                                            throw new IllegalArgumentException("Row #" + (ri + 1) + " column '" + cLabel + "' in '" + label + "' must be checked");
                                        }
                                        cleanRow.add(cKey, b);
                                        if (b) {
                                            anyCellPopulated = true;
                                        }
                                        break;
                                    }
                                    default: { // TEXT / TEXTAREA
                                        String str = cellEmpty ? "" : readStringValue(cellVal).trim();
                                        int maxLen = "TEXTAREA".equals(cType) ? 2000 : 500;
                                        if (str.length() > maxLen) {
                                            throw new IllegalArgumentException("Row #" + (ri + 1) + " column '" + cLabel + "' in '" + label + "' exceeds " + maxLen + " characters");
                                        }
                                        if (str.isEmpty()) {
                                            if (cReq) {
                                                throw new IllegalArgumentException("Row #" + (ri + 1) + " column '" + cLabel + "' in '" + label + "' is required");
                                            }
                                        } else {
                                            cleanRow.add(cKey, str);
                                            anyCellPopulated = true;
                                        }
                                        break;
                                    }
                                }
                            }
                            if (anyCellPopulated || rawRow.size() > 0) {
                                cleanRows.add(cleanRow);
                                rowCount++;
                            }
                        }
                    }
                    if (rowCount == 0) {
                        if (required) {
                            throw new IllegalArgumentException("Field '" + label + "' requires at least 1 row");
                        }
                    } else {
                        clean.add(key, cleanRows);
                    }
                    break;
                }
                default:
                    break;
            }
        }

        String out = clean.build().toString();
        if (out.length() > 1000000) {
            throw new IllegalArgumentException("formData exceeds maximum length of 1000000 characters");
        }
        return out;
    }

    /**
     * Formats a single field value into a human-readable string (for PDF export & keyword matching).
     */
    public static String formatFieldValue(JsonObject fieldDef, JsonValue val, String lang) {
        if (val == null || val.getValueType() == JsonValue.ValueType.NULL) {
            return "-";
        }
        String type = fieldDef.getString("type", "TEXT");
        switch (type) {
            case "DATE_RANGE":
            case "DATETIME_RANGE": {
                if (val.getValueType() == JsonValue.ValueType.OBJECT) {
                    JsonObject o = (JsonObject) val;
                    String s = o.getString("start", "").replace('T', ' ');
                    String e = o.getString("end", "").replace('T', ' ');
                    if (!s.isEmpty() || !e.isEmpty()) {
                        return s + " ~ " + e;
                    }
                }
                return "-";
            }
            case "NUMBER": {
                String num = readStringValue(val);
                String unit = fieldDef.getString("unit", "");
                return unit.isEmpty() ? num : (num + " " + unit);
            }
            case "CHECKBOX_GROUP": {
                if (val.getValueType() == JsonValue.ValueType.ARRAY) {
                    JsonArray arr = (JsonArray) val;
                    List<String> items = new ArrayList<>();
                    for (int i = 0; i < arr.size(); i++) {
                        items.add(readStringValue(arr.get(i)));
                    }
                    return items.isEmpty() ? "-" : String.join(", ", items);
                }
                return "-";
            }
            case "USER_PICKER": {
                String raw = readStringValue(val).trim();
                if (raw.isEmpty()) return "-";
                return resolveUserDisplayName(raw);
            }
            case "TARGET_PICKER": {
                if (val.getValueType() == JsonValue.ValueType.ARRAY) {
                    JsonArray arr = (JsonArray) val;
                    List<String> items = new ArrayList<>();
                    for (int i = 0; i < arr.size(); i++) {
                        if (arr.get(i).getValueType() == JsonValue.ValueType.OBJECT) {
                            JsonObject obj = arr.getJsonObject(i);
                            String tType = obj.getString("type", "USER").trim().toUpperCase(Locale.ROOT);
                            String tName = obj.getString("name", "").trim();
                            if (!tName.isEmpty()) {
                                if ("GROUP".equals(tType)) {
                                    items.add(resolveGroupDisplayName(tName, lang));
                                } else {
                                    items.add(resolveUserDisplayName(tName));
                                }
                            }
                        }
                    }
                    return items.isEmpty() ? "-" : String.join(", ", items);
                }
                return "-";
            }
            case "CHECKBOX": {
                boolean b = val.getValueType() == JsonValue.ValueType.TRUE;
                boolean isZh = lang != null && lang.toLowerCase(Locale.ROOT).startsWith("zh");
                return b ? (isZh ? "是" : "Yes") : (isZh ? "否" : "No");
            }
            case "GRID": {
                if (val.getValueType() == JsonValue.ValueType.ARRAY) {
                    int n = ((JsonArray) val).size();
                    if (n == 0) return "-";
                    String l = lang == null ? "en" : lang.toLowerCase(Locale.ROOT);
                    if (l.startsWith("zh_tw") || l.startsWith("zh-tw")) return "共 " + n + " 筆";
                    if (l.startsWith("zh")) return "共 " + n + " 条";
                    if (l.startsWith("ja")) return n + " 件";
                    if (l.startsWith("vi")) return n + " dòng";
                    return n + (n == 1 ? " row" : " rows");
                }
                return "-";
            }
            default:
                String s = readStringValue(val);
                return s.isEmpty() ? "-" : s;
        }
    }

    /**
     * Parses a JSON array safely, returning an empty array on null/error.
     */
    public static JsonArray parseArrayOrEmpty(String json) {
        if (Strings.isNullOrEmpty(json) || json.trim().isEmpty()) {
            return Json.createArrayBuilder().build();
        }
        try (JsonReader r = Json.createReader(new StringReader(json))) {
            return r.readArray();
        } catch (Exception e) {
            return Json.createArrayBuilder().build();
        }
    }

    /**
     * Parses a JSON object safely, returning an empty object on null/error.
     */
    public static JsonObject parseObjectOrEmpty(String json) {
        if (Strings.isNullOrEmpty(json) || json.trim().isEmpty()) {
            return Json.createObjectBuilder().build();
        }
        try (JsonReader r = Json.createReader(new StringReader(json))) {
            return r.readObject();
        } catch (Exception e) {
            return Json.createObjectBuilder().build();
        }
    }

    private static Double readOptionalNumber(JsonObject obj, String key) {
        if (!obj.containsKey(key) || obj.isNull(key)) {
            return null;
        }
        JsonValue v = obj.get(key);
        if (v.getValueType() == JsonValue.ValueType.NUMBER) {
            return ((JsonNumber) v).doubleValue();
        }
        if (v.getValueType() == JsonValue.ValueType.STRING) {
            String s = ((JsonString) v).getString().trim();
            if (s.isEmpty()) return null;
            try {
                return Double.parseDouble(s);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid numeric value for " + key);
            }
        }
        return null;
    }

    private static String readStringValue(JsonValue val) {
        if (val == null || val.getValueType() == JsonValue.ValueType.NULL) {
            return "";
        }
        if (val.getValueType() == JsonValue.ValueType.STRING) {
            return ((JsonString) val).getString();
        }
        return val.toString();
    }

    /**
     * Builds up to {@code maxItems} summary field entries ({key, label, value}) for workflow list display
     * from initiation fields marked with {@code show_in_summary: true}.
     */
    public static JsonArray buildSummaryFields(String formFieldsJson, String formDataJson, String lang, int maxItems) {
        JsonArrayBuilder arr = Json.createArrayBuilder();
        JsonArray fields = parseArrayOrEmpty(formFieldsJson);
        JsonObject data = parseObjectOrEmpty(formDataJson);
        if (fields.isEmpty() || data.isEmpty() || maxItems <= 0) {
            return arr.build();
        }
        int count = 0;
        for (int i = 0; i < fields.size() && count < maxItems; i++) {
            JsonObject f = fields.getJsonObject(i);
            if (!f.getBoolean("show_in_summary", false)) {
                continue;
            }
            String key = f.getString("key", "");
            if (key.isEmpty() || !data.containsKey(key) || data.isNull(key)) {
                continue;
            }
            String formatted = formatFieldValue(f, data.get(key), lang);
            if (formatted == null || formatted.trim().isEmpty() || "-".equals(formatted.trim())) {
                continue;
            }
            arr.add(Json.createObjectBuilder()
                    .add("key", key)
                    .add("label", f.getString("label", key))
                    .add("value", formatted.trim()));
            count++;
        }
        return arr.build();
    }

    private static String resolveUserDisplayName(String username) {
        try {
            com.sismics.util.context.ThreadLocalContext ctx = com.sismics.util.context.ThreadLocalContext.get();
            if (ctx != null && ctx.getEntityManager() != null) {
                com.sismics.docs.core.model.jpa.User u = new com.sismics.docs.core.dao.UserDao().getActiveByUsername(username);
                if (u != null && u.getName() != null && !u.getName().trim().isEmpty()) {
                    return u.getName().trim();
                }
            }
        } catch (Exception ignored) {
        }
        return username;
    }

    private static String resolveGroupDisplayName(String groupName, String lang) {
        try {
            com.sismics.util.context.ThreadLocalContext ctx = com.sismics.util.context.ThreadLocalContext.get();
            if (ctx != null && ctx.getEntityManager() != null) {
                com.sismics.docs.core.model.jpa.Group g = new com.sismics.docs.core.dao.GroupDao().getActiveByName(groupName);
                if (g != null && g.getDisplayNames() != null && !g.getDisplayNames().trim().isEmpty()) {
                    JsonObject dn = parseObjectOrEmpty(g.getDisplayNames());
                    if (lang != null && !lang.isEmpty()) {
                        String exact = dn.getString(lang, "").trim();
                        if (!exact.isEmpty()) return exact;
                        String norm = lang.replace('-', '_');
                        String byNorm = dn.getString(norm, "").trim();
                        if (!byNorm.isEmpty()) return byNorm;
                        String prefix = norm.contains("_") ? norm.substring(0, norm.indexOf('_')) : norm;
                        for (String k : dn.keySet()) {
                            if (k.equalsIgnoreCase(prefix) || k.toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT))) {
                                String v = dn.getString(k, "").trim();
                                if (!v.isEmpty()) return v;
                            }
                        }
                    }
                    String en = dn.getString("en", "").trim();
                    if (!en.isEmpty()) return en;
                }
            }
        } catch (Exception ignored) {
        }
        return groupName;
    }

    private static JsonArray normalizeStageTokenArray(JsonObject field, String propName, boolean isVisibleProp) {
        if (!field.containsKey(propName) || field.get(propName).getValueType() != JsonValue.ValueType.ARRAY) {
            return null;
        }
        JsonArray raw = field.getJsonArray(propName);
        if (raw.isEmpty()) {
            return null;
        }
        Set<String> tokens = new LinkedHashSet<>();
        for (int i = 0; i < raw.size(); i++) {
            if (raw.get(i).getValueType() != JsonValue.ValueType.STRING) {
                continue;
            }
            String t = raw.getString(i).trim().toUpperCase(Locale.ROOT);
            if (t.isEmpty()) {
                continue;
            }
            if ("ALL".equals(t)) {
                if (isVisibleProp) {
                    return null; // ALL is default for visible_to
                }
                return Json.createArrayBuilder().add("ALL").build();
            }
            if (isVisibleProp && "EDITABLE_ONLY".equals(t)) {
                return Json.createArrayBuilder().add("EDITABLE_ONLY").build();
            }
            if ("INITIATOR".equals(t) || t.matches("STEP:[1-9][0-9]*")) {
                tokens.add(t);
            } else {
                throw new IllegalArgumentException("Invalid stage token in " + propName + ": " + t);
            }
        }
        if (tokens.isEmpty()) {
            return null;
        }
        if (!isVisibleProp && tokens.size() == 1 && tokens.contains("INITIATOR")) {
            return null; // INITIATOR-only is default for editable_by
        }
        JsonArrayBuilder ab = Json.createArrayBuilder();
        for (String t : tokens) {
            ab.add(t);
        }
        return ab.build();
    }

    public static boolean isFieldEditableByStage(JsonObject field, String stageToken) {
        if (field == null || Strings.isNullOrEmpty(stageToken)) {
            return false;
        }
        if (!field.containsKey("editable_by") || field.get("editable_by").getValueType() != JsonValue.ValueType.ARRAY) {
            return "INITIATOR".equals(stageToken);
        }
        JsonArray arr = field.getJsonArray("editable_by");
        if (arr.isEmpty()) {
            return "INITIATOR".equals(stageToken);
        }
        for (int i = 0; i < arr.size(); i++) {
            if (arr.get(i).getValueType() == JsonValue.ValueType.STRING) {
                String t = arr.getString(i).trim().toUpperCase(Locale.ROOT);
                if ("ALL".equals(t) || stageToken.equalsIgnoreCase(t)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean isFieldVisibleToStages(JsonObject field, Set<String> viewerStages, boolean isManagerOrAdmin) {
        if (field == null) {
            return false;
        }
        if (isManagerOrAdmin) {
            return true;
        }
        if (!field.containsKey("visible_to") || field.get("visible_to").getValueType() != JsonValue.ValueType.ARRAY) {
            return true; // default ALL
        }
        JsonArray arr = field.getJsonArray("visible_to");
        if (arr.isEmpty()) {
            return true;
        }
        boolean editableOnly = false;
        Set<String> allowed = new HashSet<>();
        for (int i = 0; i < arr.size(); i++) {
            if (arr.get(i).getValueType() == JsonValue.ValueType.STRING) {
                String t = arr.getString(i).trim().toUpperCase(Locale.ROOT);
                if ("ALL".equals(t)) {
                    return true;
                }
                if ("EDITABLE_ONLY".equals(t)) {
                    editableOnly = true;
                } else {
                    allowed.add(t);
                }
            }
        }
        if (viewerStages == null || viewerStages.isEmpty()) {
            return false;
        }
        if (editableOnly) {
            for (String vs : viewerStages) {
                if (isFieldEditableByStage(field, vs)) {
                    return true;
                }
            }
            return false;
        }
        for (String vs : viewerStages) {
            if (allowed.contains(vs.toUpperCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    public static JsonArray filterEditableFields(JsonArray allFields, String stageToken) {
        JsonArrayBuilder out = Json.createArrayBuilder();
        if (allFields != null) {
            for (int i = 0; i < allFields.size(); i++) {
                JsonObject f = allFields.getJsonObject(i);
                if (isFieldEditableByStage(f, stageToken)) {
                    out.add(f);
                }
            }
        }
        return out.build();
    }

    public static JsonArray filterVisibleFields(JsonArray allFields, Set<String> viewerStages, boolean isManagerOrAdmin) {
        JsonArrayBuilder out = Json.createArrayBuilder();
        if (allFields != null) {
            for (int i = 0; i < allFields.size(); i++) {
                JsonObject f = allFields.getJsonObject(i);
                if (isFieldVisibleToStages(f, viewerStages, isManagerOrAdmin)) {
                    out.add(f);
                }
            }
        }
        return out.build();
    }

    public static JsonObject filterVisibleData(JsonArray allFields, JsonObject allData, Set<String> viewerStages, boolean isManagerOrAdmin) {
        if (isManagerOrAdmin || allData == null || allData.isEmpty()) {
            return allData != null ? allData : Json.createObjectBuilder().build();
        }
        Set<String> visibleKeys = new HashSet<>();
        if (allFields != null) {
            for (int i = 0; i < allFields.size(); i++) {
                JsonObject f = allFields.getJsonObject(i);
                if (isFieldVisibleToStages(f, viewerStages, false)) {
                    visibleKeys.add(f.getString("key", ""));
                }
            }
        }
        JsonObjectBuilder out = Json.createObjectBuilder();
        for (Map.Entry<String, JsonValue> entry : allData.entrySet()) {
            if (visibleKeys.contains(entry.getKey())) {
                out.add(entry.getKey(), entry.getValue());
            }
        }
        return out.build();
    }

    /**
     * Validates and normalizes initiation form data strictly for fields editable by INITIATOR.
     */
    public static String validateAndNormalizeForInitiation(String fieldsJson, String rawDataJson, boolean enforceRequired) {
        if (!hasFormFields(fieldsJson)) {
            return null;
        }
        JsonArray allFields = parseArrayOrEmpty(fieldsJson);
        JsonArray initEditable = filterEditableFields(allFields, "INITIATOR");
        if (initEditable.isEmpty()) {
            return "{}";
        }
        return validateAndNormalizeFormData(initEditable.toString(), rawDataJson, enforceRequired);
    }

    /**
     * Whitelist-merges stage-submitted main form updates into existing route form_data JSON.
     * Unauthorized keys are ignored; required checks apply only to fields editable by stageToken when enforceRequired=true.
     */
    public static String mergeStageFormData(String fieldsJson, String existingDataJson, String stageSubmittedJson,
                                            String stageToken, boolean enforceRequired) {
        if (!hasFormFields(fieldsJson)) {
            return existingDataJson;
        }
        JsonArray allFields = parseArrayOrEmpty(fieldsJson);
        JsonArray editableFields = filterEditableFields(allFields, stageToken);
        if (editableFields.isEmpty()) {
            return existingDataJson;
        }
        // Only validate & merge when submitted or when required enforcement applies
        boolean hasSubmission = !Strings.isNullOrEmpty(stageSubmittedJson) && !stageSubmittedJson.trim().isEmpty();
        if (!hasSubmission && !enforceRequired) {
            return existingDataJson;
        }
        JsonObject existing = parseObjectOrEmpty(existingDataJson);
        JsonObject submitted = hasSubmission ? parseObjectOrEmpty(stageSubmittedJson) : Json.createObjectBuilder().build();
        JsonObjectBuilder toValidateBuilder = Json.createObjectBuilder();
        for (int i = 0; i < editableFields.size(); i++) {
            String k = editableFields.getJsonObject(i).getString("key");
            if (submitted.containsKey(k)) {
                toValidateBuilder.add(k, submitted.get(k));
            } else if (existing.containsKey(k)) {
                toValidateBuilder.add(k, existing.get(k));
            }
        }
        String normalizedStage = validateAndNormalizeFormData(editableFields.toString(), toValidateBuilder.build().toString(), enforceRequired);
        JsonObject stageClean = parseObjectOrEmpty(normalizedStage);

        Set<String> editableKeys = new HashSet<>();
        for (int i = 0; i < editableFields.size(); i++) {
            editableKeys.add(editableFields.getJsonObject(i).getString("key"));
        }

        JsonObjectBuilder merged = Json.createObjectBuilder();
        for (Map.Entry<String, JsonValue> e : existing.entrySet()) {
            if (!editableKeys.contains(e.getKey())) {
                merged.add(e.getKey(), e.getValue());
            }
        }
        for (Map.Entry<String, JsonValue> e : stageClean.entrySet()) {
            merged.add(e.getKey(), e.getValue());
        }
        return merged.build().toString();
    }

    /**
     * Maps each RouteStepDto ID to its 1-based logical step token (STEP:1, STEP:2, ...).
     * Parallel countersign siblings sharing the same parallelGroupId share the same token,
     * and steps recreated after a RETURNED transition reuse their original step token.
     */
    public static Map<String, String> buildLogicalStepTokenMap(List<com.sismics.docs.core.dao.dto.RouteStepDto> steps) {
        Map<String, String> idToToken = new LinkedHashMap<>();
        if (steps == null || steps.isEmpty()) {
            return idToToken;
        }
        Map<String, String> parallelGroupToToken = new HashMap<>();
        Map<String, String> nameToToken = new HashMap<>();
        boolean sawReturn = false;
        int nextIdx = 1;
        for (com.sismics.docs.core.dao.dto.RouteStepDto s : steps) {
            String token = null;
            String pg = s.getParallelGroup();
            if (!Strings.isNullOrEmpty(pg) && parallelGroupToToken.containsKey(pg)) {
                token = parallelGroupToToken.get(pg);
            } else if (sawReturn && !Strings.isNullOrEmpty(s.getName()) && nameToToken.containsKey(s.getName())) {
                token = nameToToken.get(s.getName());
            } else {
                token = "STEP:" + (nextIdx++);
            }
            if (!Strings.isNullOrEmpty(pg)) {
                parallelGroupToToken.putIfAbsent(pg, token);
            }
            if (!Strings.isNullOrEmpty(s.getName())) {
                nameToToken.putIfAbsent(s.getName(), token);
            }
            idToToken.put(s.getId(), token);
            if ("RETURNED".equalsIgnoreCase(s.getTransition())) {
                sawReturn = true;
            }
        }
        return idToToken;
    }

    /**
     * Computes all stage tokens (INITIATOR, STEP:k) that a viewer belongs to on a given route.
     */
    public static Set<String> resolveViewerStageTokens(String viewerUserId, Set<String> viewerGroupIds,
                                                       String creatorUserId,
                                                       List<com.sismics.docs.core.dao.dto.RouteStepDto> steps) {
        return resolveViewerStageTokens(viewerUserId, null, viewerGroupIds, creatorUserId, steps);
    }

    public static Set<String> resolveViewerStageTokens(String viewerUserId, String viewerUsername,
                                                       Set<String> viewerGroupIds,
                                                       String creatorUserId,
                                                       List<com.sismics.docs.core.dao.dto.RouteStepDto> steps) {
        Set<String> tokens = new HashSet<>();
        if (Strings.isNullOrEmpty(viewerUserId)) {
            return tokens;
        }
        if (viewerUserId.equals(creatorUserId)) {
            tokens.add("INITIATOR");
        }
        Map<String, String> stepMap = buildLogicalStepTokenMap(steps);
        if (steps != null) {
            for (com.sismics.docs.core.dao.dto.RouteStepDto s : steps) {
                String tok = stepMap.get(s.getId());
                if (tok == null) {
                    continue;
                }
                boolean match = (!Strings.isNullOrEmpty(viewerUsername) && viewerUsername.equalsIgnoreCase(s.getValidatorUserName()))
                        || viewerUserId.equals(s.getTargetId())
                        || (viewerGroupIds != null && s.getTargetId() != null && viewerGroupIds.contains(s.getTargetId()));
                if (match) {
                    tokens.add(tok);
                }
            }
        }
        return tokens;
    }

    private static Set<String> extractOptions(JsonObject field) {
        Set<String> set = new LinkedHashSet<>();
        if (field.containsKey("options") && field.get("options").getValueType() == JsonValue.ValueType.ARRAY) {
            JsonArray arr = field.getJsonArray("options");
            for (int i = 0; i < arr.size(); i++) {
                if (arr.get(i).getValueType() == JsonValue.ValueType.STRING) {
                    set.add(arr.getString(i));
                }
            }
        }
        return set;
    }
}

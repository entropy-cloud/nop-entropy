/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.core.lang.json.JsonTool;
import io.nop.db.migration.api.BeforeImageAspect;
import io.nop.db.migration.api.BeforeImageColumn;
import io.nop.db.migration.api.BeforeImageData;
import io.nop.db.migration.api.BeforeImageDocument;
import io.nop.db.migration.api.BeforeImageKey;
import io.nop.db.migration.api.BeforeImageValue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_REASON;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_BEFORE_IMAGE_UNREADABLE;

/**
 * JSON serialization of the before-image document (plan D4).
 *
 * <p>The format is versioned ({@code formatVersion}) and lossless: every value carries its
 * logical column name and {@link StdSqlType}; DECIMAL keeps its decimal digits,
 * TIMESTAMP its ISO-8601 text and a SQL NULL is explicit. There is no rendered SQL in the
 * document, so it can be re-rendered for any target dialect.</p>
 *
 * <p>Decoding is strict: an unknown version, a missing required section, a wrong shape or
 * a different identity is a typed {@code UNREADABLE} failure. It never falls back to a
 * best-effort parse and never returns a partial document.</p>
 */
public final class BeforeImageDocumentCodec {

    public static final int FORMAT_VERSION = 1;

    private BeforeImageDocumentCodec() {
    }

    // ------------------------------------------------------------------
    // encode
    // ------------------------------------------------------------------

    public static String encode(BeforeImageDocument document) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("formatVersion", document.getFormatVersion());

        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put("version", document.getVersion());
        identity.put("applyAttempt", document.getApplyAttempt());
        identity.put("changeId", document.getChangeId());
        if (document.getChangeType() != null) {
            identity.put("changeType", document.getChangeType());
        }
        root.put("identity", identity);

        if (document.getDeclaredStatus() != null) {
            root.put("status", document.getDeclaredStatus());
        }
        if (document.getDeclaredKind() != null) {
            root.put("capturedAspects", document.getDeclaredKind());
        }
        if (document.getDeclaredReason() != null) {
            root.put("reason", document.getDeclaredReason());
        }

        List<Object> aspects = new ArrayList<>(document.getAspects().size());
        for (BeforeImageAspect aspect : document.getAspects()) {
            aspects.add(encodeAspect(aspect));
        }
        root.put("structure", aspects);

        if (document.getData() != null) {
            root.put("data", encodeData(document.getData()));
        }
        return JsonTool.stringify(root);
    }

    private static Map<String, Object> encodeAspect(BeforeImageAspect aspect) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", aspect.getName());
        map.put("status", aspect.getStatus().name());
        if (aspect.getValue() != null) {
            map.put("value", aspect.getValue());
        }
        if (aspect.getReason() != null) {
            map.put("reason", aspect.getReason());
        }
        if (aspect.getRequiredSource() != null) {
            map.put("requiredSource", aspect.getRequiredSource());
        }
        return map;
    }

    private static Map<String, Object> encodeData(BeforeImageData data) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("tableName", data.getTableName());
        if (data.getEntityName() != null) {
            map.put("entityName", data.getEntityName());
        }
        List<Object> columns = new ArrayList<>(data.getColumns().size());
        for (BeforeImageColumn column : data.getColumns()) {
            Map<String, Object> col = new LinkedHashMap<>();
            col.put("name", column.getName());
            col.put("code", column.getCode());
            col.put("stdSqlType", column.getStdSqlType().name());
            columns.add(col);
        }
        map.put("columns", columns);

        List<Object> keyColumns = new ArrayList<>(data.getKeyColumns().size());
        keyColumns.addAll(data.getKeyColumns());
        map.put("keyColumns", keyColumns);

        List<Object> rows = new ArrayList<>(data.getRows().size());
        for (List<BeforeImageValue> row : data.getRows()) {
            List<Object> cells = new ArrayList<>(row.size());
            for (BeforeImageValue value : row) {
                Map<String, Object> cell = new LinkedHashMap<>();
                cell.put("stdSqlType", value.getStdSqlType().name());
                if (value.isNull()) {
                    cell.put("null", Boolean.TRUE);
                } else {
                    cell.put("value", value.getValue());
                }
                cells.add(cell);
            }
            rows.add(cells);
        }
        map.put("rows", rows);
        map.put("rowCount", data.getRowCount());
        return map;
    }

    // ------------------------------------------------------------------
    // decode
    // ------------------------------------------------------------------

    public static BeforeImageDocument decode(String json, BeforeImageKey key) {
        if (json == null || json.trim().isEmpty()) {
            throw unreadable(key, "the stored content is empty");
        }
        Map<String, Object> root;
        try {
            root = JsonTool.parseMap(json);
        } catch (RuntimeException e) {
            throw unreadable(key, "the stored content is not valid JSON");
        }
        if (root == null) {
            throw unreadable(key, "the stored content is not a JSON object");
        }

        int formatVersion = intValue(root.get("formatVersion"),
                "formatVersion", key);
        if (formatVersion != FORMAT_VERSION) {
            throw unreadable(key, "unknown formatVersion " + formatVersion
                    + " (this runtime reads " + FORMAT_VERSION + ")");
        }

        Map<String, Object> identity = mapValue(root.get("identity"), "identity", key);
        String version = stringValue(identity.get("version"), "identity.version", key);
        int applyAttempt = intValue(identity.get("applyAttempt"), "identity.applyAttempt", key);
        String changeId = stringValue(identity.get("changeId"), "identity.changeId", key);
        String changeType = optionalString(identity.get("changeType"));
        if (!version.equals(key.getVersion()) || applyAttempt != key.getApplyAttempt()
                || !changeId.equals(key.getChangeId())) {
            throw unreadable(key, "the document identity " + version + "/" + applyAttempt
                    + "/" + changeId + " does not match the requested change");
        }

        BeforeImageDocument.Builder builder = BeforeImageDocument.newBuilder(formatVersion,
                version, applyAttempt, changeId, changeType);
        String declaredStatus = optionalString(root.get("status"));
        String declaredKind = optionalString(root.get("capturedAspects"));
        if (declaredKind == null) {
            declaredKind = optionalString(root.get("kind"));
        }
        String declaredReason = optionalString(root.get("reason"));
        if (declaredStatus != null || declaredKind != null || declaredReason != null) {
            builder.declaredHeader(declaredStatus, declaredKind, declaredReason);
        }

        Object structureValue = root.get("structure");
        if (structureValue != null) {
            List<Object> aspects = listValue(structureValue, "structure", key);
            for (int i = 0; i < aspects.size(); i++) {
                builder.aspect(decodeAspect(aspects.get(i), i, key));
            }
        }

        Object dataValue = root.get("data");
        if (dataValue != null) {
            builder.data(decodeData(dataValue, key));
        }
        return builder.build();
    }

    private static BeforeImageAspect decodeAspect(Object value, int index, BeforeImageKey key) {
        Map<String, Object> map = mapValue(value, "structure[" + index + "]", key);
        String name = stringValue(map.get("name"), "structure[" + index + "].name", key);
        String status = stringValue(map.get("status"), "structure[" + index + "].status", key);
        if (BeforeImageAspect.Status.CAPTURED.name().equals(status)) {
            return BeforeImageAspect.captured(name,
                    stringValue(map.get("value"), "structure[" + index + "].value", key));
        }
        if (BeforeImageAspect.Status.UNAVAILABLE.name().equals(status)) {
            return BeforeImageAspect.unavailable(name,
                    stringValue(map.get("reason"), "structure[" + index + "].reason", key),
                    optionalString(map.get("requiredSource")));
        }
        throw unreadable(key, "structure[" + index + "] has unknown status [" + status + "]");
    }

    private static BeforeImageData decodeData(Object value, BeforeImageKey key) {
        Map<String, Object> map = mapValue(value, "data", key);
        String tableName = stringValue(map.get("tableName"), "data.tableName", key);
        String entityName = optionalString(map.get("entityName"));

        List<Object> columnList = listValue(map.get("columns"), "data.columns", key);
        List<BeforeImageColumn> columns = new ArrayList<>(columnList.size());
        for (int i = 0; i < columnList.size(); i++) {
            Map<String, Object> col = mapValue(columnList.get(i), "data.columns[" + i + "]", key);
            columns.add(new BeforeImageColumn(
                    stringValue(col.get("name"), "data.columns[" + i + "].name", key),
                    stringValue(col.get("code"), "data.columns[" + i + "].code", key),
                    sqlType(col.get("stdSqlType"), "data.columns[" + i + "]", key)));
        }

        List<Object> keyColumnList = map.get("keyColumns") == null
                ? java.util.Collections.emptyList() : listValue(map.get("keyColumns"), "data.keyColumns", key);
        List<String> keyColumns = new ArrayList<>(keyColumnList.size());
        for (int i = 0; i < keyColumnList.size(); i++) {
            keyColumns.add(stringValue(keyColumnList.get(i), "data.keyColumns[" + i + "]", key));
        }

        List<Object> rowList = listValue(map.get("rows"), "data.rows", key);
        List<List<BeforeImageValue>> rows = new ArrayList<>(rowList.size());
        for (int r = 0; r < rowList.size(); r++) {
            List<Object> cells = listValue(rowList.get(r), "data.rows[" + r + "]", key);
            if (cells.size() != columns.size()) {
                throw unreadable(key, "data.rows[" + r + "] has " + cells.size()
                        + " cell(s) but the document declares " + columns.size() + " column(s)");
            }
            List<BeforeImageValue> row = new ArrayList<>(cells.size());
            for (int c = 0; c < cells.size(); c++) {
                Map<String, Object> cell = mapValue(cells.get(c), "data.rows[" + r + "][" + c + "]", key);
                StdSqlType cellType = sqlType(cell.get("stdSqlType"), "data.rows[" + r + "][" + c + "]", key);
                if (!cellType.equals(columns.get(c).getStdSqlType())) {
                    throw unreadable(key, "data.rows[" + r + "][" + c + "] has type " + cellType
                            + " but the column declares " + columns.get(c).getStdSqlType());
                }
                boolean isNull = Boolean.TRUE.equals(cell.get("null"));
                if (isNull) {
                    row.add(new BeforeImageValue(cellType, null));
                } else {
                    row.add(new BeforeImageValue(cellType,
                            stringValue(cell.get("value"), "data.rows[" + r + "][" + c + "].value", key)));
                }
            }
            rows.add(row);
        }
        int rowCount = intValue(map.get("rowCount"), "data.rowCount", key);
        if (rowCount != rows.size()) {
            throw unreadable(key, "data.rowCount is " + rowCount + " but " + rows.size()
                    + " row(s) are stored");
        }
        return new BeforeImageData(tableName, entityName, columns, keyColumns, rows, rowCount);
    }

    // ------------------------------------------------------------------
    // typed access
    // ------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapValue(Object value, String what, BeforeImageKey key) {
        if (!(value instanceof Map)) {
            throw unreadable(key, what + " is not a JSON object");
        }
        return (Map<String, Object>) value;
    }

    private static List<Object> listValue(Object value, String what, BeforeImageKey key) {
        if (!(value instanceof List)) {
            throw unreadable(key, what + " is not a JSON array");
        }
        return (List<Object>) value;
    }

    private static String stringValue(Object value, String what, BeforeImageKey key) {
        if (!(value instanceof String)) {
            throw unreadable(key, what + " is not a string");
        }
        return (String) value;
    }

    private static String optionalString(Object value) {
        return value instanceof String ? (String) value : null;
    }

    private static int intValue(Object value, String what, BeforeImageKey key) {
        if (value instanceof Number) {
            Number number = (Number) value;
            if (number.longValue() == number.intValue()) {
                return number.intValue();
            }
        }
        throw unreadable(key, what + " is not an integer");
    }

    private static StdSqlType sqlType(Object value, String what, BeforeImageKey key) {
        String name = stringValue(value, what + ".stdSqlType", key);
        try {
            return StdSqlType.valueOf(name);
        } catch (IllegalArgumentException e) {
            throw unreadable(key, what + " has unknown StdSqlType [" + name + "]");
        }
    }

    private static NopException unreadable(BeforeImageKey key, String reason) {
        return new NopException(ERR_DB_MIGRATION_BEFORE_IMAGE_UNREADABLE)
                .param(ARG_VERSION, key.getVersion())
                .param(ARG_CHANGE_ID, key.getChangeId())
                .param(ARG_REASON, reason);
    }
}

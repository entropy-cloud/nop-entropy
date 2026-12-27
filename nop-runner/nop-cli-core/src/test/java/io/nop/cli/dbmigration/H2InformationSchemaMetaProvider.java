/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.dbmigration;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.api.ISchemaMetaProvider;
import io.nop.db.migration.api.MetaValue;
import io.nop.db.migration.api.SchemaColumnMeta;
import io.nop.db.migration.api.SchemaForeignKeyMeta;
import io.nop.db.migration.api.SchemaIndexMeta;
import io.nop.db.migration.api.SchemaTableMeta;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static io.nop.db.migration.DbMigrationErrors.ARG_ASPECT;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ARG_TABLE_NAME;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SCHEMA_META_LOOKUP_FAILED;

/**
 * The first-version {@link ISchemaMetaProvider} implementation (plan 2681 D4/D5/F9): an
 * H2 {@code information_schema} read-back for test and local scenarios. It lives in the
 * CLI test scope on purpose: the production assembly is deferred (D5, "default not
 * injected"), and nop-db-migration main sources must not carry hand-written
 * {@code INFORMATION_SCHEMA} probes (the module's guard test enforces that).
 *
 * <p>All probes go through {@link IJdbcTemplate#runWithConnection} — the platform JDBC
 * seam, never a raw {@code DriverManager} connection. Aspects not consumed by any closed
 * loop in the first version (foreign keys, view definitions, sequences) return the
 * explicit {@link MetaValue#notAvailable()} constant with this declaration instead of a
 * silent empty answer (F9: visible through the three-value semantics, not skipped).</p>
 */
public class H2InformationSchemaMetaProvider implements ISchemaMetaProvider {

    private final IJdbcTemplate jdbcTemplate;

    public H2InformationSchemaMetaProvider(IJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public MetaValue<SchemaTableMeta> getTableMeta(String querySpace, String tableName) {
        Boolean exists = probe("table", tableName, querySpace, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = ?")) {
                statement.setString(1, tableName.toUpperCase());
                try (ResultSet resultSet = statement.executeQuery()) {
                    resultSet.next();
                    return resultSet.getInt(1) > 0;
                }
            }
        });
        if (Boolean.TRUE.equals(exists)) {
            return MetaValue.of(new SchemaTableMeta(tableName));
        }
        // H2 can always answer the presence question; "absent" is not-available, not unknown
        return MetaValue.notAvailable();
    }

    @Override
    public MetaValue<List<SchemaColumnMeta>> getColumnMetas(String querySpace, String tableName) {
        List<Map<String, Object>> rows = probe("column", tableName, querySpace, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT COLUMN_NAME, DATA_TYPE, CHARACTER_MAXIMUM_LENGTH, NUMERIC_PRECISION, "
                            + "NUMERIC_SCALE, IS_NULLABLE, COLUMN_DEFAULT, REMARKS "
                            + "FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = ? ORDER BY ORDINAL_POSITION")) {
                statement.setString(1, tableName.toUpperCase());
                try (ResultSet resultSet = statement.executeQuery()) {
                    List<Map<String, Object>> found = new ArrayList<>();
                    while (resultSet.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("columnName", resultSet.getString("COLUMN_NAME"));
                        row.put("dataType", resultSet.getString("DATA_TYPE"));
                        row.put("charLength", getInteger(resultSet, "CHARACTER_MAXIMUM_LENGTH"));
                        row.put("numericPrecision", getInteger(resultSet, "NUMERIC_PRECISION"));
                        row.put("numericScale", getInteger(resultSet, "NUMERIC_SCALE"));
                        row.put("nullable", "YES".equals(resultSet.getString("IS_NULLABLE")));
                        row.put("defaultValue", resultSet.getString("COLUMN_DEFAULT"));
                        row.put("remarks", resultSet.getString("REMARKS"));
                        found.add(row);
                    }
                    return found;
                }
            }
        });
        if (rows == null) {
            return MetaValue.notAvailable();
        }
        List<String> primaryKeyColumns = primaryKeyColumns(querySpace, tableName);
        List<SchemaColumnMeta> columns = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String columnName = (String) row.get("columnName");
            columns.add(new SchemaColumnMeta(
                    columnName,
                    sqlType((String) row.get("dataType")),
                    precision(row),
                    scale(row),
                    MetaValue.of((Boolean) row.get("nullable")),
                    stringOrNotAvailable((String) row.get("defaultValue")),
                    stringOrNotAvailable((String) row.get("remarks")),
                    MetaValue.of(primaryKeyColumns.contains(columnName))));
        }
        return MetaValue.of(columns);
    }

    @Override
    public MetaValue<List<SchemaIndexMeta>> getIndexMetas(String querySpace, String tableName) {
        List<Map<String, Object>> rows = probe("index", tableName, querySpace, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT IX.INDEX_NAME, IX.INDEX_TYPE_NAME, IXC.COLUMN_NAME, IXC.ORDINAL_POSITION "
                            + "FROM INFORMATION_SCHEMA.INDEXES IX "
                            + "JOIN INFORMATION_SCHEMA.INDEX_COLUMNS IXC "
                            + "ON IX.INDEX_SCHEMA = IXC.INDEX_SCHEMA AND IX.INDEX_NAME = IXC.INDEX_NAME "
                            + "WHERE IX.TABLE_NAME = ? ORDER BY IX.INDEX_NAME, IXC.ORDINAL_POSITION")) {
                statement.setString(1, tableName.toUpperCase());
                try (ResultSet resultSet = statement.executeQuery()) {
                    List<Map<String, Object>> found = new ArrayList<>();
                    while (resultSet.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("indexName", resultSet.getString("INDEX_NAME"));
                        row.put("indexTypeName", resultSet.getString("INDEX_TYPE_NAME"));
                        row.put("columnName", resultSet.getString("COLUMN_NAME"));
                        found.add(row);
                    }
                    return found;
                }
            }
        });
        if (rows == null) {
            return MetaValue.notAvailable();
        }
        Map<String, List<String>> columnsByIndex = new LinkedHashMap<>();
        Map<String, String> typesByIndex = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            String indexName = (String) row.get("indexName");
            columnsByIndex.computeIfAbsent(indexName, k -> new ArrayList<>())
                    .add((String) row.get("columnName"));
            typesByIndex.putIfAbsent(indexName, (String) row.get("indexTypeName"));
        }
        List<SchemaIndexMeta> indexes = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : columnsByIndex.entrySet()) {
            String typeName = typesByIndex.get(entry.getKey());
            boolean unique = typeName != null && typeName.toLowerCase().contains("unique");
            indexes.add(new SchemaIndexMeta(entry.getKey(),
                    MetaValue.of(unique),
                    MetaValue.of(entry.getValue()),
                    typeName == null ? MetaValue.<String>notAvailable() : MetaValue.of(typeName)));
        }
        return MetaValue.of(indexes);
    }

    /**
     * F9 first-version constant: no closed loop consumes foreign-key metadata yet. The
     * three-value {@code NOT_AVAILABLE} keeps this explicit; a future consumer upgrades
     * this to a real {@code information_schema} probe.
     */
    @Override
    public MetaValue<List<SchemaForeignKeyMeta>> getForeignKeyMetas(String querySpace, String tableName) {
        return MetaValue.notAvailable();
    }

    /**
     * F9 first-version constant: no closed loop consumes view definitions yet.
     */
    @Override
    public MetaValue<String> getViewDefinition(String querySpace, String viewName) {
        return MetaValue.notAvailable();
    }

    /**
     * F9 first-version constant: no closed loop consumes sequence names yet.
     */
    @Override
    public MetaValue<List<String>> getSequenceNames(String querySpace) {
        return MetaValue.notAvailable();
    }

    private List<String> primaryKeyColumns(String querySpace, String tableName) {
        List<Map<String, Object>> rows = probe("primaryKey", tableName, querySpace, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT KCU.COLUMN_NAME FROM INFORMATION_SCHEMA.KEY_COLUMN_USAGE KCU "
                            + "JOIN INFORMATION_SCHEMA.TABLE_CONSTRAINTS TC "
                            + "ON KCU.CONSTRAINT_SCHEMA = TC.CONSTRAINT_SCHEMA "
                            + "AND KCU.CONSTRAINT_NAME = TC.CONSTRAINT_NAME "
                            + "WHERE TC.CONSTRAINT_TYPE = 'PRIMARY KEY' AND TC.TABLE_NAME = ? "
                            + "ORDER BY KCU.ORDINAL_POSITION")) {
                statement.setString(1, tableName.toUpperCase());
                try (ResultSet resultSet = statement.executeQuery()) {
                    List<Map<String, Object>> found = new ArrayList<>();
                    while (resultSet.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("columnName", resultSet.getString("COLUMN_NAME"));
                        found.add(row);
                    }
                    return found;
                }
            }
        });
        List<String> names = new ArrayList<>();
        if (rows != null) {
            for (Map<String, Object> row : rows) {
                names.add((String) row.get("columnName"));
            }
        }
        return names;
    }

    /**
     * The probe callback: SQL work that may throw {@link SQLException}.
     */
    @FunctionalInterface
    private interface SqlProbe<T> {
        T run(Connection connection) throws SQLException;
    }

    /**
     * The single probe channel: the platform template hands out the connection, the
     * callback never creates one. A broken probe is a typed failure, distinguishable
     * from a three-value {@code not-available} answer.
     */
    private <T> T probe(String aspect, String tableName, String querySpace, SqlProbe<T> callback) {
        try {
            return jdbcTemplate.runWithConnection(new SQL("schema meta probe " + aspect),
                    connection -> {
                        try {
                            return callback.run(connection);
                        } catch (SQLException e) {
                            throw new IllegalStateException(e.getMessage(), e);
                        }
                    });
        } catch (Exception e) {
            throw new NopException(ERR_DB_MIGRATION_SCHEMA_META_LOOKUP_FAILED)
                    .param(ARG_ASPECT, aspect)
                    .param(ARG_TABLE_NAME, tableName)
                    .param(ARG_QUERY_SPACE, querySpace)
                    .param(ARG_DETAIL, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    private static Integer getInteger(ResultSet resultSet, String column) throws SQLException {
        int value = resultSet.getInt(column);
        return resultSet.wasNull() ? null : value;
    }

    /**
     * Best-effort mapping of the H2 type name to a {@link StdSqlType}; an unknown name
     * stays explicitly {@code NOT_AVAILABLE} instead of silently defaulting.
     */
    private static MetaValue<StdSqlType> sqlType(String dataType) {
        if (dataType == null) {
            return MetaValue.notAvailable();
        }
        String name = dataType.toUpperCase();
        // H2 spells the varying character type out in full in DATA_TYPE; the
        // db-migration drift-face provider carries the same normalization
        if (name.contains("CHARACTER VARYING")) {
            name = "VARCHAR";
        }
        try {
            return MetaValue.of(StdSqlType.valueOf(name));
        } catch (IllegalArgumentException e) {
            return MetaValue.notAvailable();
        }
    }

    private static MetaValue<Integer> precision(Map<String, Object> row) {
        Integer numeric = (Integer) row.get("numericPrecision");
        Integer charLength = (Integer) row.get("charLength");
        if (numeric != null) {
            return MetaValue.of(numeric);
        }
        if (charLength != null) {
            return MetaValue.of(charLength);
        }
        return MetaValue.notAvailable();
    }

    private static MetaValue<Integer> scale(Map<String, Object> row) {
        Integer scale = (Integer) row.get("numericScale");
        return scale == null ? MetaValue.notAvailable() : MetaValue.of(scale);
    }

    /** A null database value is an explicit NOT_AVAILABLE, never an AVAILABLE(null). */
    private static MetaValue<String> stringOrNotAvailable(String value) {
        return value == null ? MetaValue.notAvailable() : MetaValue.of(value);
    }
}

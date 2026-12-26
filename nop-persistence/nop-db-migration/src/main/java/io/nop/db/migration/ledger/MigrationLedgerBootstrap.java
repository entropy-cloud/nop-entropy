package io.nop.db.migration.ledger;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dataset.IDataFieldMeta;
import io.nop.dataset.IDataSetMeta;
import io.nop.orm.ddl.DdlSqlCreator;
import io.nop.orm.model.IColumnModel;
import io.nop.orm.model.IEntityModel;
import io.nop.orm.model.OrmEntityModel;
import io.nop.orm.model.OrmIndexModel;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static io.nop.db.migration.DbMigrationErrors.ARG_ACTUAL;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPECTED;
import static io.nop.db.migration.DbMigrationErrors.ARG_TABLE_NAME;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH;

/**
 * Bootstraps and self-heals the migration ledger tables from the single ORM
 * model (design 01 §6.1, design 04 §7.7, WI2 decisions D4/D5).
 *
 * <p>The only implicit DDL is additive: create a missing table (with its
 * declared indexes), add missing columns and add missing indexes. Extra
 * columns, column type differences and legacy (v1) shapes are rejected with
 * {@code LEDGER_SCHEMA_MISMATCH} and <b>no DDL at all</b> is executed for that
 * call; only the explicit {@code upgrade-ledger} command may upgrade such a
 * ledger.
 *
 * <p>The caller is responsible for holding the cross-process DDL guard lock
 * ({@code MigrationHistoryManager.GUARD_LOCK_DDL}) around
 * {@link #bootstrap(IDialect)}.
 */
public class MigrationLedgerBootstrap {
    private final IJdbcTemplate jdbcTemplate;
    private final String querySpace;
    private final MigrationLedgerModel ledgerModel;

    public MigrationLedgerBootstrap(IJdbcTemplate jdbcTemplate, String querySpace) {
        this(jdbcTemplate, querySpace, MigrationLedgerModel.load());
    }

    public MigrationLedgerBootstrap(IJdbcTemplate jdbcTemplate, String querySpace,
                                    MigrationLedgerModel ledgerModel) {
        this.jdbcTemplate = jdbcTemplate;
        this.querySpace = querySpace != null ? querySpace : "default";
        this.ledgerModel = ledgerModel;
    }

    public MigrationLedgerModel getLedgerModel() {
        return ledgerModel;
    }

    /**
     * Read-only inspection of both ledger tables; never executes DDL.
     */
    public List<LedgerTableInspection> inspect() {
        List<LedgerTableInspection> inspections = new ArrayList<>();
        for (IEntityModel entity : ledgerModel.getLedgerEntities()) {
            inspections.add(inspect(entity));
        }
        return inspections;
    }

    /**
     * Creates missing ledger tables, heals missing columns/indexes and rejects
     * incompatible structures.
     */
    public void bootstrap(IDialect dialect) {
        List<LedgerTableInspection> inspections = inspect();
        for (LedgerTableInspection inspection : inspections) {
            if (inspection.isMismatch()) {
                IEntityModel entity = ledgerModel.getEntityByTableName(inspection.getTableName());
                throw new NopException(ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH)
                        .param(ARG_TABLE_NAME, inspection.getTableName())
                        .param(ARG_EXPECTED, inspection.getExpectedSummary((OrmEntityModel) entity))
                        .param(ARG_ACTUAL, inspection.getActualSummary());
            }
        }

        DdlSqlCreator ddl = DdlSqlCreator.forDialect(dialect);
        for (LedgerTableInspection inspection : inspections) {
            IEntityModel entity = ledgerModel.getEntityByTableName(inspection.getTableName());
            if (inspection.isAbsent()) {
                createTable(ddl, entity);
            } else if (inspection.isHealable()) {
                heal(ddl, entity, inspection);
            }
        }
    }

    private void createTable(DdlSqlCreator ddl, IEntityModel entity) {
        execute("create-ledger-table-" + entity.getTableName(), ddl.createTable(entity, false));
        for (OrmIndexModel index : ((OrmEntityModel) entity).getIndexes()) {
            // oracle 无法在 PK 已覆盖的列组上再建第二个同列唯一索引（ORA-01408）：
            // 创建失败时重新探测，功能等价的索引已存在则视为创建完成
            createIndexTolerant(ddl, entity, index, "create-ledger-index-" + index.getName());
        }
    }

    private void heal(DdlSqlCreator ddl, IEntityModel entity, LedgerTableInspection inspection) {
        for (IColumnModel column : inspection.getMissingColumns()) {
            execute("add-ledger-column-" + column.getCode(), ddl.addColumn(column));
        }
        for (OrmIndexModel index : inspection.getMissingIndexes()) {
            createIndexTolerant(ddl, entity, index, "create-ledger-index-" + index.getName());
        }
    }

    /**
     * Index existence probe with catalog-query fallbacks（见
     * {@link CatalogProbeFallback}）：oracle 家族的 JDBC getIndexInfo 对 null schema
     * 返回空（WI17 T3 真库证据），PK 同列组的功能等价索引由 user_ind_columns 识别。
     */
    private boolean indexExists(String tableName, OrmIndexModel index) {
        String firstColumn = index.getColumns() == null || index.getColumns().isEmpty()
                ? null : index.getColumns().get(0).getName();
        return CatalogProbeFallback.indexExists(jdbcTemplate, querySpace, tableName,
                index.getName(), firstColumn);
    }

    /** 索引创建容错：创建失败时重新探测，功能等价索引已存在则视为创建完成。 */
    private void createIndexTolerant(DdlSqlCreator ddl, IEntityModel entity, OrmIndexModel index,
                                     String stepName) {
        try {
            execute(stepName, ddl.addIndex(entity, index));
        } catch (RuntimeException e) {
            if (!indexExists(entity.getTableName(), index)) {
                throw e;
            }
        }
    }

    private void execute(String name, String sql) {
        jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace).name(name).sql(sql).end());
    }

    public LedgerTableInspection inspect(IEntityModel entity) {
        String tableName = entity.getTableName();
        if (!jdbcTemplate.existsTable(querySpace, tableName)) {
            return new LedgerTableInspection(tableName, LedgerTableState.ABSENT,
                    new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), null);
        }

        IDataSetMeta meta = jdbcTemplate.getTableMeta(querySpace, tableName);
        Map<String, IDataFieldMeta> actualColumns = new LinkedHashMap<>();
        for (IDataFieldMeta field : meta.getFieldMetas()) {
            actualColumns.put(normalize(field.getFieldName()), field);
        }

        List<IColumnModel> missingColumns = new ArrayList<>();
        List<String> typeMismatches = new ArrayList<>();
        Map<String, IColumnModel> expectedColumns = new LinkedHashMap<>();
        for (IColumnModel column : entity.getColumns()) {
            String key = normalize(column.getCode());
            expectedColumns.put(key, column);
            IDataFieldMeta actual = actualColumns.get(key);
            if (actual == null) {
                missingColumns.add(column);
            } else if (!isCompatibleType(column.getStdSqlType(), actual.getStdSqlType())) {
                typeMismatches.add(column.getCode() + ": expected " + column.getStdSqlType()
                        + ", actual " + actual.getStdSqlType());
            }
        }

        List<String> extraColumns = new ArrayList<>();
        for (Map.Entry<String, IDataFieldMeta> entry : actualColumns.entrySet()) {
            if (!expectedColumns.containsKey(entry.getKey())) {
                extraColumns.add(entry.getValue().getFieldName());
            }
        }

        List<OrmIndexModel> missingIndexes = new ArrayList<>();
        for (OrmIndexModel index : ((OrmEntityModel) entity).getIndexes()) {
            if (!indexExists(tableName, index)) {
                missingIndexes.add(index);
            }
        }

        String legacyShape = detectLegacyShape(entity, actualColumns);

        LedgerTableState state;
        if (!extraColumns.isEmpty() || !typeMismatches.isEmpty()
                || legacyShape != null || !missingPrimaryKeyColumns(missingColumns, entity).isEmpty()) {
            state = LedgerTableState.MISMATCH;
        } else if (!missingColumns.isEmpty() || !missingIndexes.isEmpty()) {
            state = LedgerTableState.HEALABLE;
        } else {
            state = LedgerTableState.COMPATIBLE;
        }

        return new LedgerTableInspection(tableName, state, missingColumns, missingIndexes,
                extraColumns, typeMismatches, legacyShape);
    }

    /**
     * A missing primary key column cannot be healed by {@code addColumn}: the
     * column is part of the table identity, so it is a structural mismatch.
     */
    private static List<IColumnModel> missingPrimaryKeyColumns(List<IColumnModel> missingColumns,
                                                               IEntityModel entity) {
        List<IColumnModel> ret = new ArrayList<>();
        for (IColumnModel column : missingColumns) {
            if (column.isPrimary()) {
                ret.add(column);
            }
        }
        return ret;
    }

    private static String detectLegacyShape(IEntityModel entity, Map<String, IDataFieldMeta> actualColumns) {
        if (!MigrationLedgerModel.HISTORY_TABLE_NAME.equals(entity.getTableName())) {
            return null;
        }
        boolean hasSuccess = actualColumns.containsKey(normalize("SUCCESS"));
        boolean hasId = actualColumns.containsKey(normalize("ID"));
        if (!hasSuccess && !hasId) {
            return null;
        }
        if (hasSuccess && !hasId && actualColumns.size() == 8) {
            return LedgerTableInspection.LEGACY_SHAPE_V1_A;
        }
        if (hasId && actualColumns.containsKey(normalize("ERROR_MESSAGE"))
                && actualColumns.containsKey(normalize("CREATE_TIME"))) {
            return LedgerTableInspection.LEGACY_SHAPE_V1_B;
        }
        return LedgerTableInspection.LEGACY_SHAPE_V1_UNKNOWN;
    }

    /**
     * Default metadata only exposes {@code StdSqlType}; a column is compatible
     * when the model type matches the database type exactly or both fall into
     * the same declared materialization equivalence family. Precision, scale,
     * nullable and default can not be observed and are therefore not compared.
     *
     * <p>Equivalence families (WI17 T3 real-database evidence, plan 2679
     * Phase 3 fix): the ledger columns are plain scalar/long-text columns, but
     * each database materializes the same model type with a different native
     * form and the dialect metadata maps those native forms back to a different
     * {@code StdSqlType}:
     * <ul>
     * <li>text family: CLOB is stored as TEXT/LONGTEXT and read back as
     * VARCHAR on postgresql/mysql/oracle-free — the whole character family
     * (CLOB, VARCHAR, CHAR, JSON) is interchangeable;</li>
     * <li>boolean family: BOOLEAN is materialized as BIT/TINYINT/CHAR(1)
     * (mysql reports BIT which the dialect metadata leaves unmapped, mssql
     * reports BIT as CHAR);</li>
     * <li>integer family: INTEGER/BIGINT are read back as NUMERIC/DECIMAL on
     * mssql (scale is not observable in the metadata and the ledger columns
     * are scale-0 counters).</li>
     * </ul>
     * Drift detection is preserved: missing columns, wrong table names and
     * out-of-family types (e.g. DATE vs INTEGER) still report
     * {@code LEDGER_SCHEMA_MISMATCH}.
     *
     * <p>TIMESTAMP and DATETIME are the same SQL family: the JDBC/dialect type
     * mapping reports a TIMESTAMP column as DATETIME on some databases (H2),
     * so the two tokens must not be treated as a structural mismatch. An
     * {@code actual} of {@code null} means the dialect metadata could not map
     * the native form at all (unknown); the column-existence check remains in
     * force, so an unknown read-back type is tolerated instead of reported as
     * a typed mismatch.
     */
    static boolean isCompatibleType(StdSqlType expected, StdSqlType actual) {
        if (expected == actual || actual == null) {
            return true;
        }
        if (isTimestampFamily(expected) && isTimestampFamily(actual)) {
            return true;
        }
        Integer family = familyOf(expected);
        return family != null && family.equals(familyOf(actual))
                || (isBooleanFamily(expected) && actual == StdSqlType.CHAR);
    }

    private static boolean isBooleanFamily(StdSqlType type) {
        return type == StdSqlType.BOOLEAN || type == StdSqlType.TINYINT;
    }

    /** Equivalence family token; {@code null} keeps exact-match semantics. */
    private static Integer familyOf(StdSqlType type) {
        if (type == null) {
            return null;
        }
        switch (type) {
            case CLOB:
            case VARCHAR:
            case CHAR:
            case JSON:
                return 1; // text family
            case BOOLEAN:
            case TINYINT:
                return 2; // boolean family
            case INTEGER:
            case BIGINT:
            case NUMERIC:
            case DECIMAL:
                return 3; // scale-0 integer family
            default:
                return null;
        }
    }

    private static boolean isTimestampFamily(StdSqlType type) {
        return type == StdSqlType.TIMESTAMP || type == StdSqlType.DATETIME;
    }

    private static String normalize(String name) {
        return name == null ? null : name.toUpperCase(Locale.ROOT);
    }
}

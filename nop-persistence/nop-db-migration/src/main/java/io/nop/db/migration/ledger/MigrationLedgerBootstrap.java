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
            execute("create-ledger-index-" + index.getName(), ddl.addIndex(entity, index));
        }
    }

    private void heal(DdlSqlCreator ddl, IEntityModel entity, LedgerTableInspection inspection) {
        for (IColumnModel column : inspection.getMissingColumns()) {
            execute("add-ledger-column-" + column.getCode(), ddl.addColumn(column));
        }
        for (OrmIndexModel index : inspection.getMissingIndexes()) {
            execute("create-ledger-index-" + index.getName(), ddl.addIndex(entity, index));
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
            if (!jdbcTemplate.existsIndex(querySpace, null, tableName, index.getName())) {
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
     * when the model type is the same as the database type. Precision, scale,
     * nullable and default can not be observed and are therefore not compared.
     *
     * <p>TIMESTAMP and DATETIME are the same SQL family: the JDBC/dialect type
     * mapping reports a TIMESTAMP column as DATETIME on some databases (H2),
     * so the two tokens must not be treated as a structural mismatch.
     */
    private static boolean isCompatibleType(StdSqlType expected, StdSqlType actual) {
        if (expected == actual) {
            return true;
        }
        return isTimestampFamily(expected) && isTimestampFamily(actual);
    }

    private static boolean isTimestampFamily(StdSqlType type) {
        return type == StdSqlType.TIMESTAMP || type == StdSqlType.DATETIME;
    }

    private static String normalize(String name) {
        return name == null ? null : name.toUpperCase(Locale.ROOT);
    }
}

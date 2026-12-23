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
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EXISTING_SCHEMA_WITHOUT_LEDGER;
import static io.nop.db.migration.core.MigrationInfoState.APPLIED;
import static io.nop.db.migration.core.MigrationInfoState.BASELINE;
import static io.nop.db.migration.core.MigrationProblemCode.EXISTING_SCHEMA_WITHOUT_LEDGER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The takeover guard of a non-empty schema without a ledger (plan Phase 3, D6, design 04
 * §7.3): {@code migrate} rejects it with a typed error, {@code validate} warns for the same
 * probe, {@code baseline} is the takeover path and {@code --allow-existing} is the explicit
 * bypass that writes no baseline row. The probe is best effort: with nothing to probe the
 * command warns and continues.
 */
class TestExistingSchemaGuard extends AbstractMigrationTestCase {

    private static final String QS = "default";
    private static final String V1 = "V1.0.0__create_user";
    private static final String V2 = "V2.0.0__create_order";

    private MigrationEngine engine;
    private MigrationLedgerStore store;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new MigrationEngine();
        store = new MigrationLedgerStore(jdbcTemplate, QS);
    }

    @Test
    void testNonEmptySchemaWithoutLedgerIsRejectedByMigrate() {
        executeSql("CREATE TABLE t_user (id INTEGER PRIMARY KEY)");
        DbMigrationModel migration = migration(V1, createTable("c1", "t_user"));

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(migration)));

        assertEquals(ERR_DB_MIGRATION_EXISTING_SCHEMA_WITHOUT_LEDGER.getErrorCode(),
                error.getErrorCode());
        assertTrue(error.getMessage().contains("t_user"), error.getMessage());
        assertFalse(tableExists("nop_db_migration_history"),
                "the guard runs before the ledger bootstrap");
    }

    @Test
    void testValidateWarnsForTheSameProbe() {
        executeSql("CREATE TABLE t_user (id INTEGER PRIMARY KEY)");
        DbMigrationModel migration = migration(V1, createTable("c1", "t_user"));

        MigrationValidationResult result = engine.validate(context(migration));

        assertEquals(1, result.getProblems(EXISTING_SCHEMA_WITHOUT_LEDGER).size());
        assertEquals(MigrationProblem.Severity.WARN,
                result.getProblems(EXISTING_SCHEMA_WITHOUT_LEDGER).get(0).getSeverity());
        assertTrue(result.getProblems(EXISTING_SCHEMA_WITHOUT_LEDGER).get(0).getDetail()
                .contains("t_user"));
    }

    @Test
    void testAllowExistingRunsWithoutWritingABaselineRow() {
        executeSql("CREATE TABLE t_user (id INTEGER PRIMARY KEY)");
        DbMigrationModel addColumn = migration(V1, addColumn("c1", "t_user", "email"));
        DbMigrationModel createOrder = migration(V2, createTable("c2", "t_order"));
        MigrationContext context = context(addColumn, createOrder);
        context.setAllowExisting(true);

        MigrationResult result = engine.migrate(context);

        assertEquals(2, result.getExecutedCount());
        assertTrue(tableExists("t_order"));
        assertFalse(result.getBaselineSkippedVersions().contains(V1));
        for (NopDbMigrationHistory row : store.loadAllHistory()) {
            assertFalse(Boolean.TRUE.equals(row.getBaseline()),
                    "the bypass writes no baseline row: " + row.getVersion());
        }
    }

    @Test
    void testEmptySchemaIsNotRejected() {
        DbMigrationModel migration = migration(V1, createTable("c1", "t_user"));

        MigrationResult result = engine.migrate(context(migration));

        assertEquals(1, result.getExecutedCount());
        assertTrue(tableExists("t_user"));
    }

    @Test
    void testUnprovableProbeWarnsAndContinues() {
        // an empty changeset references no table: the probe can not prove the schema empty
        DbMigrationModel migration = migration(V1);

        MigrationResult result = engine.migrate(context(migration));

        assertEquals(1, result.getDiagnostics(MigrationDiagnostic.Severity.WARN).size(),
                "the unprovable probe is recorded, not silently ignored");
        assertTrue(result.getDiagnostics(MigrationDiagnostic.Severity.WARN).get(0).getMessage()
                .contains("unprovable"));
        assertNotNull(store.loadHistory(V1), "the command continues and applies the migration");
    }

    @Test
    void testBaselineTakesOverAnExistingDatabaseEndToEnd() {
        executeSql("CREATE TABLE t_user (id INTEGER PRIMARY KEY)");
        DbMigrationModel user = migration(V1, createTable("c1", "t_user"));
        DbMigrationModel order = migration(V2, createTable("c2", "t_order"));

        assertThrows(NopException.class, () -> engine.migrate(context(user, order)));

        engine.baseline(V1, false, context(user, order));
        MigrationResult first = engine.migrate(context(user, order));

        assertEquals(1, first.getExecutedCount(), "only the version above the baseline runs");
        assertTrue(tableExists("t_order"));
        assertNull(store.loadHistory("V0.9.0__before"));
        assertEquals(Boolean.TRUE, store.loadHistory(V1).getBaseline());

        MigrationInfoResult info = engine.info(context(user, order));
        assertEquals(BASELINE, info.getState(V1));
        assertEquals(APPLIED, info.getState(V2));

        int rows = countRows("nop_db_migration_history");
        MigrationResult second = engine.migrate(context(user, order));
        assertEquals(0, second.getExecutedCount(), "the second migrate is a no-op");
        assertEquals(rows, countRows("nop_db_migration_history"));
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private MigrationContext context(DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        return context;
    }

    private DbMigrationModel migration(String version, DbChangeModel... changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("migration " + version);
        migration.setChangeset(new ArrayList<>(Arrays.asList(changes)));
        return migration;
    }

    private CreateTableChange createTable(String id, String tableName) {
        CreateTableChange change = new CreateTableChange();
        change.setId(id);
        change.setType("createTable");
        change.setName(tableName);
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.INTEGER);
        column.setPrimaryKey(true);
        column.setNullable(false);
        change.setColumns(new ArrayList<>(List.of(column)));
        return change;
    }

    private AddColumnChange addColumn(String id, String tableName, String columnName) {
        AddColumnChange change = new AddColumnChange();
        change.setId(id);
        change.setType("addColumn");
        change.setTableName(tableName);
        ColumnDefinition column = new ColumnDefinition();
        column.setName(columnName);
        column.setType(StdSqlType.VARCHAR);
        change.setColumns(new ArrayList<>(List.of(column)));
        return change;
    }
}

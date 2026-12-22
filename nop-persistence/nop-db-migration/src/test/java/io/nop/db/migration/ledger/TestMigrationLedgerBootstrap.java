/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.ledger;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationEngine;
import io.nop.db.migration.core.MigrationHistoryManager;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.RollbackDefinition;
import io.nop.db.migration.model.SqlChange;
import io.nop.dataset.IDataSetMeta;
import io.nop.orm.ddl.DdlSqlCreator;
import io.nop.orm.model.IColumnModel;
import io.nop.orm.model.IEntityModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_WITHOUT_APPLIED_ATTEMPT;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Bootstrap/self-heal/structural fingerprint of the ledger tables: additive DDL
 * only, explicit rejection of incompatible structures, and no silent skip.
 */
class TestMigrationLedgerBootstrap extends AbstractMigrationTestCase {

    private static final String HISTORY = MigrationLedgerModel.HISTORY_TABLE_NAME;
    private static final String CHANGE = MigrationLedgerModel.CHANGE_TABLE_NAME;
    private static final String QUERY_SPACE = "default";

    private MigrationLedgerModel ledgerModel;
    private MigrationLedgerBootstrap bootstrap;

    @BeforeEach
    void setUpLedger() throws Exception {
        super.setUp();
        ledgerModel = MigrationLedgerModel.load();
        bootstrap = new MigrationLedgerBootstrap(jdbcTemplate, QUERY_SPACE, ledgerModel);
    }

    @Test
    void testEmptyDatabaseBootstrapCreatesTablesIndexesAndMatchingColumns() {
        bootstrap.bootstrap(dialect);

        assertTrue(tableExists(HISTORY));
        assertTrue(tableExists(CHANGE));
        assertTrue(jdbcTemplate.existsIndex(QUERY_SPACE, null, HISTORY,
                        "uk_nop_db_migration_history_version"),
                "the version unique index must be observable through existsIndex (D3)");
        assertTrue(jdbcTemplate.existsIndex(QUERY_SPACE, null, HISTORY,
                "idx_nop_db_migration_history_installed_on"));

        for (IEntityModel entity : ledgerModel.getLedgerEntities()) {
            assertMetaColumnsMatchModel(entity);
        }
        assertAllCompatible(bootstrap.inspect());
    }

    @Test
    void testSecondBootstrapIsIdempotentAndRunsNoDdl() {
        bootstrap.bootstrap(dialect);

        for (LedgerTableInspection inspection : bootstrap.inspect()) {
            assertTrue(inspection.isCompatible(), inspection.getActualSummary());
        }

        assertDoesNotThrow(() -> bootstrap.bootstrap(dialect));
        assertAllCompatible(bootstrap.inspect());
    }

    @Test
    void testMissingColumnIsHealed() {
        bootstrap.bootstrap(dialect);
        List<String> before = metaColumns(HISTORY);

        executeSql("ALTER TABLE " + HISTORY + " DROP COLUMN labels");

        LedgerTableInspection inspection = inspection(HISTORY);
        assertTrue(inspection.isHealable(), inspection.getActualSummary());
        assertEquals(List.of("LABELS"),
                inspection.getMissingColumns().stream().map(IColumnModel::getCode).collect(Collectors.toList()));

        bootstrap.bootstrap(dialect);

        assertTrue(jdbcTemplate.existsColumn(QUERY_SPACE, null, HISTORY, "LABELS"));
        assertEquals(before, metaColumns(HISTORY), "only the dropped column is restored");
    }

    @Test
    void testMissingIndexIsHealed() {
        bootstrap.bootstrap(dialect);
        executeSql("DROP INDEX uk_nop_db_migration_history_version");
        assertFalse(jdbcTemplate.existsIndex(QUERY_SPACE, null, HISTORY,
                "uk_nop_db_migration_history_version"));

        LedgerTableInspection inspection = inspection(HISTORY);
        assertTrue(inspection.isHealable(), inspection.getActualSummary());
        assertEquals(List.of("uk_nop_db_migration_history_version"),
                inspection.getMissingIndexes().stream().map(index -> index.getName()).collect(Collectors.toList()));

        bootstrap.bootstrap(dialect);

        assertTrue(jdbcTemplate.existsIndex(QUERY_SPACE, null, HISTORY,
                "uk_nop_db_migration_history_version"));
    }

    @Test
    void testExtraColumnIsRejectedWithoutDdl() {
        bootstrap.bootstrap(dialect);
        executeSql("ALTER TABLE " + HISTORY + " ADD COLUMN extra_col VARCHAR(10)");

        List<String> historyBefore = metaColumns(HISTORY);
        List<String> changeBefore = metaColumns(CHANGE);

        NopException e = assertThrows(NopException.class, () -> bootstrap.bootstrap(dialect));
        assertEquals(ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH.getErrorCode(), e.getErrorCode());
        assertTrue(e.getMessage().contains("upgrade-ledger"),
                "the error must point to the explicit upgrade command: " + e.getMessage());

        assertEquals(historyBefore, metaColumns(HISTORY), "no DDL may run on a mismatched ledger");
        assertEquals(changeBefore, metaColumns(CHANGE));
    }

    @Test
    void testColumnTypeMismatchIsRejectedWithoutAlter() {
        bootstrap.bootstrap(dialect);
        executeSql("ALTER TABLE " + HISTORY + " DROP COLUMN state");
        executeSql("ALTER TABLE " + HISTORY + " ADD COLUMN state INT");

        List<String> before = metaColumns(HISTORY);

        NopException e = assertThrows(NopException.class, () -> bootstrap.bootstrap(dialect));
        assertEquals(ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH.getErrorCode(), e.getErrorCode());
        assertEquals(before, metaColumns(HISTORY), "a type mismatch must not be altered implicitly");
    }

    @Test
    void testV1ShapeAIsRejectedWithUpgradeHint() {
        executeSql("CREATE TABLE " + HISTORY + " (" +
                "version VARCHAR(200) NOT NULL PRIMARY KEY, " +
                "description VARCHAR(500), " +
                "type VARCHAR(20), " +
                "checksum VARCHAR(100), " +
                "installed_on TIMESTAMP, " +
                "execution_time BIGINT, " +
                "success BOOLEAN, " +
                "installed_by VARCHAR(100))");

        LedgerTableInspection inspection = inspection(HISTORY);
        assertEquals(LedgerTableInspection.LEGACY_SHAPE_V1_A, inspection.getLegacyShape());
        assertTrue(inspection.isMismatch());

        List<String> before = metaColumns(HISTORY);
        NopException e = assertThrows(NopException.class, () -> bootstrap.bootstrap(dialect));
        assertEquals(ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH.getErrorCode(), e.getErrorCode());
        assertTrue(e.getMessage().contains("upgrade-ledger"));
        assertEquals(before, metaColumns(HISTORY));
        assertFalse(tableExists(CHANGE), "no ledger DDL may run when the history table is a v1 shape");
    }

    @Test
    void testV1ShapeBIsRejectedWithUpgradeHint() {
        executeSql("CREATE TABLE " + HISTORY + " (" +
                "id VARCHAR(36) NOT NULL PRIMARY KEY, " +
                "version VARCHAR(100) NOT NULL, " +
                "description VARCHAR(500), " +
                "type VARCHAR(20) NOT NULL, " +
                "checksum VARCHAR(64), " +
                "installed_on TIMESTAMP NOT NULL, " +
                "execution_time INTEGER NOT NULL, " +
                "success BOOLEAN NOT NULL, " +
                "installed_by VARCHAR(100), " +
                "context VARCHAR(100), " +
                "labels VARCHAR(500), " +
                "error_message CLOB, " +
                "create_time TIMESTAMP)");
        executeSql("CREATE UNIQUE INDEX uk_version ON " + HISTORY + " (version)");

        LedgerTableInspection inspection = inspection(HISTORY);
        assertEquals(LedgerTableInspection.LEGACY_SHAPE_V1_B, inspection.getLegacyShape());

        NopException e = assertThrows(NopException.class, () -> bootstrap.bootstrap(dialect));
        assertEquals(ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH.getErrorCode(), e.getErrorCode());
        assertTrue(e.getMessage().contains("upgrade-ledger"));
        assertFalse(tableExists(CHANGE));
    }

    @Test
    void testUnknownTableShapeIsRejectedNotSkipped() {
        executeSql("CREATE TABLE " + HISTORY + " (foo INT)");

        NopException e = assertThrows(NopException.class, () -> bootstrap.bootstrap(dialect));
        assertEquals(ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH.getErrorCode(), e.getErrorCode());
    }

    @Test
    void testCreateTablesRendersIndexesButCreateTableDoesNot() {
        DdlSqlCreator ddl = DdlSqlCreator.forDialect(dialect);

        String all = ddl.createTables(ledgerModel.getLedgerEntities(), false, false);
        assertTrue(all.contains(HISTORY), all);
        assertTrue(all.contains(CHANGE), all);
        assertTrue(all.toLowerCase(Locale.ROOT)
                        .contains("create unique index uk_nop_db_migration_history_version"),
                "the plural entry renders the declared indexes: " + all);

        String single = ddl.createTable(ledgerModel.getHistoryEntity(), false);
        assertFalse(single.toLowerCase(Locale.ROOT).contains("uk_nop_db_migration_history_version"),
                "the singular entry does not render indexes: " + single);
    }

    @Test
    void testConcurrentBootstrapCreatesEachTableOnce() throws Exception {
        AtomicInteger tableCreates = new AtomicInteger();
        IJdbcTemplate counting = countingJdbcTemplate(jdbcTemplate, tableCreates);

        int threads = 2;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Throwable> errors = new CopyOnWriteArrayList<>();
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                try {
                    go.await();
                    // separate managers = separate guard instances, like two nodes
                    new MigrationHistoryManager(counting, QUERY_SPACE).ensureHistoryTableExists(dialect);
                } catch (Throwable e) {
                    errors.add(e);
                }
            }));
        }
        go.countDown();
        for (Future<?> future : futures) {
            future.get(60, TimeUnit.SECONDS);
        }
        pool.shutdown();

        assertEquals(List.of(), errors, "concurrent ledger bootstrap must not fail");
        assertEquals(2, tableCreates.get(),
                "the DDL guard must let exactly one thread create each of the two ledger tables");
        assertTrue(tableExists(HISTORY));
        assertTrue(tableExists(CHANGE));
    }

    @Test
    void testReadOnlyEntriesDoNotCreateTables() {
        MigrationHistoryManager manager = new MigrationHistoryManager(jdbcTemplate, QUERY_SPACE, ledgerModel);

        assertTrue(manager.getExecutedVersions().isEmpty());
        assertNull(manager.getMigrationByVersion("1.0.0"));
        assertFalse(tableExists(HISTORY), "read-only entries must not create the ledger");
        assertFalse(tableExists(CHANGE));
    }

    @Test
    void testMigrateOnEmptyDatabaseCreatesLedgerBeforeScanning() {
        MigrationEngine engine = new MigrationEngine();
        MigrationContext context = newContext(Collections.emptyList());

        assertDoesNotThrow(() -> engine.migrate(context));

        assertTrue(tableExists(HISTORY));
        assertTrue(tableExists(CHANGE));
    }

    @Test
    void testRollbackGoesThroughLedgerBootstrap() {
        executeSql("CREATE TABLE probe_rollback_t (id INT)");

        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion("1.0.0");
        migration.setDescription("rollback wiring");
        SqlChange change = new SqlChange();
        change.setId("drop-probe");
        change.setType("sql");
        change.setBody("DROP TABLE probe_rollback_t");
        RollbackDefinition rollback = new RollbackDefinition();
        rollback.setChanges(new ArrayList<>(List.of(change)));
        migration.setRollback(rollback);

        // v2 contract: a version without an applied history row can not be rolled
        // back. Rollback still bootstraps the ledger before the state check, and no
        // inverse operation runs.
        NopException e = assertThrows(NopException.class,
            () -> new MigrationEngine().rollback(migration, newContext(Collections.emptyList())));
        assertEquals(ERR_DB_MIGRATION_ROLLBACK_WITHOUT_APPLIED_ATTEMPT.getErrorCode(), e.getErrorCode());
        assertTrue(tableExists("probe_rollback_t"), "no inverse operation may run without an applied attempt");
        assertTrue(tableExists(HISTORY), "rollback must bootstrap the ledger too");
        assertTrue(tableExists(CHANGE));
    }

    private LedgerTableInspection inspection(String tableName) {
        return bootstrap.inspect().stream()
                .filter(item -> tableName.equals(item.getTableName()))
                .findFirst().orElseThrow();
    }

    private static void assertAllCompatible(List<LedgerTableInspection> inspections) {
        for (LedgerTableInspection inspection : inspections) {
            assertTrue(inspection.isCompatible(), inspection.getActualSummary());
        }
    }

    private void assertMetaColumnsMatchModel(IEntityModel entity) {
        IDataSetMeta meta = jdbcTemplate.getTableMeta(QUERY_SPACE, entity.getTableName());
        List<String> actual = meta.getFieldMetas().stream()
                .map(field -> field.getFieldName().toUpperCase(Locale.ROOT))
                .sorted().collect(Collectors.toList());
        List<String> expected = entity.getColumns().stream()
                .map(column -> column.getCode().toUpperCase(Locale.ROOT))
                .sorted().collect(Collectors.toList());
        assertEquals(expected, actual, entity.getTableName() + " column set must match the ORM model");
    }

    private List<String> metaColumns(String tableName) {
        IDataSetMeta meta = jdbcTemplate.getTableMeta(QUERY_SPACE, tableName);
        return meta.getFieldMetas().stream()
                .map(field -> field.getFieldName().toUpperCase(Locale.ROOT) + ":" + field.getStdSqlType())
                .sorted().collect(Collectors.toList());
    }

    private MigrationContext newContext(List<DbMigrationModel> migrations) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QUERY_SPACE);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(migrations);
        return context;
    }

    /**
     * Delegating proxy counting the CREATE TABLE statements of the two ledger tables.
     */
    private static IJdbcTemplate countingJdbcTemplate(IJdbcTemplate delegate, AtomicInteger tableCreates) {
        return (IJdbcTemplate) Proxy.newProxyInstance(
                IJdbcTemplate.class.getClassLoader(),
                new Class<?>[]{IJdbcTemplate.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("executeUpdate") && args != null && args.length == 1
                            && args[0] instanceof SQL) {
                        String text = args[0].toString().toUpperCase(Locale.ROOT);
                        if (text.contains("CREATE TABLE")
                                && (text.contains(HISTORY.toUpperCase(Locale.ROOT))
                                || text.contains(CHANGE.toUpperCase(Locale.ROOT)))) {
                            tableCreates.incrementAndGet();
                        }
                    }
                    try {
                        return method.invoke(delegate, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }
}

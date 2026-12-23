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
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.IInverseChangeGenerator;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.model.RenameTableChange;
import io.nop.db.migration.model.RollbackDefinition;
import io.nop.db.migration.model.SqlChange;
import io.nop.db.migration.render.RenameTableHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pairing and precedence of the inverse sources (plan Phase 1, D2):
 *
 * <ul>
 *   <li>an explicit {@code <rollback>} block wins over a generated inverse, position by
 *       position;</li>
 *   <li>a count mismatch is a typed rejection before any write, never a warning;</li>
 *   <li>an imported history row without forward change rows can only be rolled back with an
 *       explicit block;</li>
 *   <li>a repeatable migration pairs only the current apply attempt;</li>
 *   <li>{@code rollback/impossible=true} is always rejected, and a destructive inverse needs
 *       the explicit permission.</li>
 * </ul>
 */
class TestRollbackPairing extends AbstractMigrationTestCase {

    private static final String QS = "default";
    private static final String WI11_PATH = "/nop/db-migration/wi11-inverse";

    private MigrationEngine engine;
    private MigrationLedgerStore store;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new MigrationEngine();
        store = new MigrationLedgerStore(jdbcTemplate, QS);
        new MigrationHistoryManager(jdbcTemplate, QS).ensureHistoryTableExists(dialect);
    }

    // ------------------------------------------------------------------
    // explicit block wins
    // ------------------------------------------------------------------

    @Test
    void testExplicitRollbackWinsOverTheGeneratedInverse() {
        executeSql("CREATE TABLE pair_priority_a (id INT)");
        DbMigrationModel migration = migration("1.0.0",
                changes(renameTable("c0", "pair_priority_a", "pair_priority_b")),
                changes(renameTable("r0", "pair_priority_b", "pair_priority_c")));
        engine.migrate(context(migration));
        assertTrue(tableExists("pair_priority_b"));

        engine.rollback("1.0.0", context(migration));

        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("1.0.0").getState());
        assertFalse(tableExists("pair_priority_b"));
        assertFalse(tableExists("pair_priority_a"),
                "the generated inverse (rename back to a) did not run");
        assertTrue(tableExists("pair_priority_c"), "the explicit inverse ran");
    }

    // ------------------------------------------------------------------
    // count mismatch: typed rejection, zero writes
    // ------------------------------------------------------------------

    @Test
    void testExplicitRollbackWithFewerChangesIsATypedRejection() {
        DbMigrationModel migration = migration("1.0.0",
                changes(createTable("c0", "pair_count_a"), createTable("c1", "pair_count_b")),
                changes(dropTable("r0", "pair_count_a")));
        engine.migrate(context(migration));

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback("1.0.0", context(migration)));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains(CompensabilityReason.PAIRING_COUNT_MISMATCH.name()),
                String.valueOf(error.getParam(ARG_DETAIL)));
        assertTrue(tableExists("pair_count_a"));
        assertTrue(tableExists("pair_count_b"), "nothing was rolled back");
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
        assertTrue(store.loadChangesByApplyAttempt("1.0.0", 1,
                LedgerRunKind.ROLLBACK.name()).isEmpty(), "no inverse row was written");
    }

    @Test
    void testExplicitRollbackWithMoreChangesIsATypedRejection() {
        DbMigrationModel migration = migration("1.0.0",
                changes(createTable("c0", "pair_count_c")),
                changes(dropTable("r0", "pair_count_c"), dropTable("r1", "pair_count_d")));
        engine.migrate(context(migration));

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback("1.0.0", context(migration)));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains(CompensabilityReason.PAIRING_COUNT_MISMATCH.name()),
                String.valueOf(error.getParam(ARG_DETAIL)));
        assertTrue(tableExists("pair_count_c"));
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
    }

    // ------------------------------------------------------------------
    // imported history row: only an explicit block
    // ------------------------------------------------------------------

    @Test
    void testImportedHistoryRowWithoutExplicitRollbackIsRejected() {
        DbMigrationModel applied = migration("1.0.0",
                changes(createTable("c0", "pair_imported_t")), null);
        engine.migrate(context(applied));
        // a v1 import has a history row but no forward change rows
        executeSql("DELETE FROM NOP_DB_MIGRATION_CHANGE");

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback("1.0.0", context(applied)));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains(CompensabilityReason.INVERSE_SOURCE_MISSING.name()),
                String.valueOf(error.getParam(ARG_DETAIL)));
        assertTrue(tableExists("pair_imported_t"));
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
    }

    @Test
    void testImportedHistoryRowRollsBackWithAnExplicitBlock() {
        DbMigrationModel applied = migration("1.0.0",
                changes(createTable("c0", "pair_imported2_t")), null);
        engine.migrate(context(applied));
        executeSql("DELETE FROM NOP_DB_MIGRATION_CHANGE");
        DbMigrationModel withRollback = migration("1.0.0", changes(createTable("c0", "pair_imported2_t")),
                changes(dropTable("r0", "pair_imported2_t")));

        engine.rollback("1.0.0", context(withRollback));

        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("1.0.0").getState());
        assertFalse(tableExists("pair_imported2_t"));
    }

    // ------------------------------------------------------------------
    // repeatable migration: only the current apply attempt
    // ------------------------------------------------------------------

    @Test
    void testRepeatableMigrationPairsOnlyTheCurrentAttempt() {
        DbMigrationModel migration = migration("R__pair", changes(createTable("c0", "pair_r_t")), null);
        seedHistory("R__pair", LedgerStates.SUCCEEDED, 2, 2, LedgerRunKind.APPLY.name());
        NopDbMigrationChange earlier = insertChange("R__pair", migration.getChangeset().get(0), 0,
                LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);
        NopDbMigrationChange current = insertChange("R__pair", migration.getChangeset().get(0), 0,
                LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 2, 2);
        executeSql("CREATE TABLE pair_r_t (id INT)");

        engine.rollback("R__pair", contextAllowDestructive(migration));

        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("R__pair").getState());
        assertFalse(tableExists("pair_r_t"));
        NopDbMigrationChange currentAfter = store.loadChange("R__pair", 2, "c0");
        assertEquals(LedgerStates.COMPENSATED, currentAfter.getState());
        assertEquals(store.loadHistory("R__pair").getAttempt(), currentAfter.getCompensatedByAttempt());
        NopDbMigrationChange earlierAfter = store.loadChange("R__pair", 1, "c0");
        assertEquals(LedgerStates.SUCCEEDED, earlierAfter.getState());
        assertNull(earlierAfter.getCompensatedByAttempt(), "an earlier apply attempt is audit only");
        assertEquals(earlier.getChangeId(), current.getChangeId());
    }

    // ------------------------------------------------------------------
    // destructive gate
    // ------------------------------------------------------------------

    @Test
    void testLossyGeneratedInverseRequiresTheDestructivePermission() {
        DbMigrationModel migration = migration("1.0.0", changes(createTable("c0", "pair_lossy_t")), null);
        engine.migrate(context(migration));

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback("1.0.0", context(migration)));
        assertEquals(ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains(CompensabilityReason.DESTRUCTIVE_NOT_ALLOWED.name()),
                String.valueOf(error.getParam(ARG_DETAIL)));
        assertTrue(tableExists("pair_lossy_t"));
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());

        engine.rollback("1.0.0", contextAllowDestructive(migration));

        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("1.0.0").getState());
        assertFalse(tableExists("pair_lossy_t"), "the authorized LOSSY inverse executed");
    }

    @Test
    void testLossyAddColumnInverseRequiresTheDestructivePermission() {
        executeSql("CREATE TABLE pair_addcol_t (id INT)");
        DbMigrationModel migration = migration("1.0.0",
                changes(addColumn("c0", "pair_addcol_t", "extra")), null);
        engine.migrate(context(migration));
        assertTrue(jdbcTemplate.existsColumn(QS, null, "pair_addcol_t", "extra"));

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback("1.0.0", context(migration)));
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL))
                        .contains(CompensabilityReason.DESTRUCTIVE_NOT_ALLOWED.name()),
                String.valueOf(error.getParam(ARG_DETAIL)));
        assertTrue(jdbcTemplate.existsColumn(QS, null, "pair_addcol_t", "extra"),
                "an unauthorized LOSSY inverse executes nothing");

        engine.rollback("1.0.0", contextAllowDestructive(migration));

        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("1.0.0").getState());
        assertFalse(jdbcTemplate.existsColumn(QS, null, "pair_addcol_t", "extra"),
                "the authorized addColumn inverse (dropColumn) executed");
    }

    @Test
    void testExplicitRollbackOfAnImpossibleHandlerNeedsTheDestructivePermission() {
        DbMigrationModel migration = migration("1.0.0",
                changes(sql("c0", "CREATE TABLE pair_sql_t (id INT)")),
                changes(sql("r0", "DROP TABLE pair_sql_t")));
        engine.migrate(context(migration));
        assertTrue(tableExists("pair_sql_t"));

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback("1.0.0", context(migration)));
        assertEquals(ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains(CompensabilityReason.DESTRUCTIVE_NOT_ALLOWED.name()),
                String.valueOf(error.getParam(ARG_DETAIL)));
        assertTrue(tableExists("pair_sql_t"));

        engine.rollback("1.0.0", contextAllowDestructive(migration));
        assertFalse(tableExists("pair_sql_t"));
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("1.0.0").getState());
    }

    @Test
    void testRollbackImpossibleIsAlwaysRejectedEvenWithAnExplicitBlock() {
        DbMigrationModel migration = migration("1.0.0",
                changes(createTable("c0", "pair_impossible_t")),
                changes(dropTable("r0", "pair_impossible_t")));
        migration.getRollback().setImpossible(true);
        engine.migrate(context(migration));

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback("1.0.0", contextAllowDestructive(migration)));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL))
                        .contains(CompensabilityReason.ROLLBACK_IMPOSSIBLE_DECLARED.name()),
                String.valueOf(error.getParam(ARG_DETAIL)));
        assertTrue(tableExists("pair_impossible_t"));
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
    }

    // ------------------------------------------------------------------
    // wiring + file-driven end to end
    // ------------------------------------------------------------------

    @Test
    void testRollbackEntryInvokesTheRegisteredGenerator() {
        CountingRenameTableHandler counting = new CountingRenameTableHandler();
        engine.overrideHandler(counting);
        executeSql("CREATE TABLE pair_wire_a (id INT)");
        DbMigrationModel migration = migration("1.0.0",
                changes(renameTable("c0", "pair_wire_a", "pair_wire_b")), null);
        engine.migrate(context(migration));

        engine.rollback("1.0.0", context(migration));

        assertEquals(1, counting.generated,
                "the rollback entry itself resolves the inverse through the handler generator");
        assertTrue(tableExists("pair_wire_a"));
        assertFalse(tableExists("pair_wire_b"));
    }

    @Test
    void testFileDrivenApplyThenRollbackRestoresTheStructure() {
        executeSql("CREATE TABLE wi11_orig (id INT, name VARCHAR(20))");
        MigrationContext context = fileContext();

        engine.migrate(context);
        assertFalse(tableExists("wi11_orig"));
        assertTrue(tableExists("wi11_renamed"));

        engine.rollback("1.0.0", fileContext());

        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("1.0.0").getState());
        assertTrue(tableExists("wi11_orig"), "the generated inverse restored the original table");
        assertFalse(tableExists("wi11_renamed"));
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private MigrationContext context(DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        context.setAllowExisting(true);
        return context;
    }

    private MigrationContext contextAllowDestructive(DbMigrationModel... migrations) {
        MigrationContext context = context(migrations);
        context.setAllowDestructiveRollback(true);
        return context;
    }

    private MigrationContext fileContext() {
        MigrationContext context = new MigrationContext();
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>(List.of(WI11_PATH)));
        context.setMigrations(new ArrayList<>());
        context.setAllowExisting(true);
        return context;
    }

    private DbMigrationModel migration(String version, List<DbChangeModel> changes,
                                       List<DbChangeModel> rollbackChanges) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("pairing " + version);
        migration.setChangeset(new ArrayList<>(changes));
        if (rollbackChanges != null) {
            RollbackDefinition rollback = new RollbackDefinition();
            rollback.setChanges(new ArrayList<>(rollbackChanges));
            migration.setRollback(rollback);
        }
        return migration;
    }

    private static List<DbChangeModel> changes(DbChangeModel... changes) {
        return new ArrayList<>(Arrays.asList(changes));
    }

    private static CreateTableChange createTable(String id, String tableName) {
        CreateTableChange change = new CreateTableChange();
        change.setId(id);
        change.setType("createTable");
        change.setName(tableName);
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.INTEGER);
        column.setPrimaryKey(true);
        column.setNullable(false);
        change.setColumns(List.of(column));
        return change;
    }

    private static RenameTableChange renameTable(String id, String oldName, String newName) {
        RenameTableChange change = new RenameTableChange();
        change.setId(id);
        change.setType("renameTable");
        change.setOldTableName(oldName);
        change.setNewTableName(newName);
        return change;
    }

    private static DropTableChange dropTable(String id, String tableName) {
        DropTableChange change = new DropTableChange();
        change.setId(id);
        change.setType("dropTable");
        change.setName(tableName);
        return change;
    }

    private static AddColumnChange addColumn(String id, String tableName, String columnName) {
        AddColumnChange change = new AddColumnChange();
        change.setId(id);
        change.setType("addColumn");
        change.setTableName(tableName);
        ColumnDefinition column = new ColumnDefinition();
        column.setName(columnName);
        column.setType(StdSqlType.INTEGER);
        column.setNullable(true);
        change.setColumns(List.of(column));
        return change;
    }

    private static SqlChange sql(String id, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setBody(body);
        change.setReason("phase 1 pairing probe");
        return change;
    }

    private NopDbMigrationHistory seedHistory(String version, String state, int attempt,
                                              int applyAttempt, String attemptKind) {
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion(version);
        row.setState(state);
        row.setAttempt(attempt);
        row.setApplyAttempt(applyAttempt);
        row.setAttemptKind(attemptKind);
        row.setDescription("seeded " + version);
        row.setType(version.startsWith("R__") ? "REPEATABLE" : "VERSIONED");
        row.setChecksum("seed-checksum");
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledBy("test");
        row.setInstalledOn(LocalDateTime.now());
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        store.insertHistoryIfAbsent(row);
        return row;
    }

    private NopDbMigrationChange insertChange(String version, DbChangeModel change, int order,
                                              String state, LedgerRunKind runKind, int attempt,
                                              int applyAttempt) {
        NopDbMigrationChange row = store.getLedgerModel().newChangeEntity();
        row.setVersion(version);
        row.setAttempt(attempt);
        row.setChangeId(change.getId());
        row.setRunKind(runKind.name());
        row.setApplyAttempt(applyAttempt);
        row.setChangeOrder(order);
        row.setChangeType(change.getType());
        row.setState(state);
        row.setChecksum(MigrationChecksumAlgorithms.changeChecksum(
                MigrationChecksumAlgorithms.currentVersion(), change));
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledOn(LocalDateTime.now());
        store.insertChange(row);
        return row;
    }

    /** Records that the rollback entry asked the handler's generator for an inverse. */
    static final class CountingRenameTableHandler extends RenameTableHandler {
        int generated;

        @Override
        public IInverseChangeGenerator getInverseGenerator() {
            IInverseChangeGenerator delegate = super.getInverseGenerator();
            return context -> {
                generated++;
                return delegate.generate(context);
            };
        }
    }
}

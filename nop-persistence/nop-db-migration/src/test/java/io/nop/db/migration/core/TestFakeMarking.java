/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.core.lang.sql.SQL;
import io.nop.dataset.IDataRow;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_FAKE_CONFIRMATION_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_FAKE;
import static io.nop.db.migration.core.MigrationInfoState.APPLIED;
import static io.nop.db.migration.core.MigrationProblemCode.CHECKSUM_MISMATCH;
import static io.nop.db.migration.core.RepairOption.Kind.ALIGN_CHECKSUM;
import static io.nop.db.migration.core.RepairOption.Kind.MARK_APPLIED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The fake entries of the migration commands (plan Phase 5, D9, design 04 §7.6):
 *
 * <ul>
 *   <li>{@code migrate --fake --version V} writes one {@code SUCCEEDED+fake} history row in a
 *       single conditional update: no DDL, no business SQL, no change row and no
 *       {@code RUNNING} window;</li>
 *   <li>it short-circuits after the read-only residue check: a residue is rejected as-is and
 *       never finalized or marked {@code DIRTY};</li>
 *   <li>{@code rollback --fake --version V} only cancels the marker (no inverse operation, no
 *       ROLLBACK attempt), works on a non-latest marker and needs {@code --confirm} for a
 *       {@code SUCCEEDED+fake} row;</li>
 *   <li>a fake row is applied for {@code info} / {@code validate} / {@code migrate}, keeps the
 *       checksum drift visible and can be aligned by {@code repair --align-checksum}.</li>
 * </ul>
 */
class TestFakeMarking extends AbstractMigrationTestCase {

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

    // ------------------------------------------------------------------
    // migrate --fake: the written row
    // ------------------------------------------------------------------

    @Test
    void testMigrateFakeWritesOneSucceededFakeRowAndExecutesNothing() {
        DbMigrationModel migration = migration(V2, createTable("c2", "fake_order_t"));

        MigrationResult result = engine.migrate(fakeContext(V2, migration));

        assertTrue(result.isSuccess());
        assertEquals(1, result.getRecords().size());
        MigrationRecord record = result.getRecords().get(0);
        assertEquals(LedgerStates.SUCCEEDED, record.getState());
        assertTrue(record.isFake(), "the result carries the fake flag, not only the ledger");
        assertEquals(1, record.getAttempt());
        assertEquals(1, record.getApplyAttempt());
        assertEquals(0, result.getExecutedCount(),
                "a fake row is applied but never executed, so it does not count as executed");

        NopDbMigrationHistory row = store.loadHistory(V2);
        assertNotNull(row);
        assertEquals(LedgerStates.SUCCEEDED, row.getState());
        assertEquals(Boolean.TRUE, row.getFake());
        assertEquals(1, row.getAttempt(), "one APPLY attempt is allocated by the same update");
        assertEquals(1, row.getApplyAttempt());
        assertEquals(LedgerRunKind.APPLY.name(), row.getAttemptKind());
        assertEquals("VERSIONED", row.getType());
        assertEquals(MigrationChecksumAlgorithms.checksum(
                MigrationChecksumAlgorithms.currentVersion(), migration), row.getChecksum());
        assertEquals(MigrationChecksumAlgorithms.currentVersion(), row.getChecksumVersion());
        assertEquals("test-user", row.getInstalledBy());
        assertNotNull(row.getInstalledOn());
        assertNull(row.getBaseline(), "a fake row is not a baseline row");

        assertEquals(0, countRows("nop_db_migration_change"), "fake writes no change row");
        assertFalse(tableExists("fake_order_t"), "fake executes no DDL");
    }

    @Test
    void testMigrateFakeOnAnExistingPendingSeedAllocatesOneAttempt() {
        new MigrationHistoryManager(jdbcTemplate, QS).ensureHistoryTableExists(dialect);
        store.insertHistoryIfAbsent(history(V1, LedgerStates.PENDING));
        assertEquals(0, store.loadHistory(V1).getAttempt());

        engine.migrate(fakeContext(V1, migration(V1, createTable("c1", "fake_seed_t"))));

        NopDbMigrationHistory row = store.loadHistory(V1);
        assertEquals(LedgerStates.SUCCEEDED, row.getState());
        assertEquals(Boolean.TRUE, row.getFake());
        assertEquals(1, row.getAttempt());
        assertEquals(1, row.getApplyAttempt());
        assertEquals(0, countRows("nop_db_migration_change"));
        assertFalse(tableExists("fake_seed_t"));
    }

    @Test
    void testFakeProbeExecutesNoBusinessSql() {
        int[] probeCount = {0};
        engine.registerExecutor("probeType", (change, context, dialect) -> probeCount[0]++);
        CreateTableChange probe = createTable("probe-1", "fake_probe_t");
        probe.setType("probeType");

        MigrationResult result = engine.migrate(fakeContext(V1, migration(V1, probe)));

        assertTrue(result.isSuccess());
        assertEquals(0, probeCount[0], "the fake path never executes a change");
        assertFalse(tableExists("fake_probe_t"));
        assertEquals(0, countRows("nop_db_migration_change"));
    }

    // ------------------------------------------------------------------
    // migrate --fake: short-circuit before the recovery
    // ------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {LedgerStates.RUNNING, LedgerStates.ROLLING_BACK, LedgerStates.DIRTY})
    void testMigrateFakeShortCircuitsBeforeRecovery(String residueState) {
        bootstrapLedger();
        NopDbMigrationHistory residue = history(V1, residueState);
        residue.setAttempt(1);
        residue.setApplyAttempt(1);
        if (LedgerStates.ROLLING_BACK.equals(residueState)) {
            residue.setAttemptKind(LedgerRunKind.ROLLBACK.name());
        }
        store.insertHistoryIfAbsent(residue);
        insertChange(V1, 1, "c1", LedgerStates.SUCCEEDED);
        String historyFingerprint = fingerprint("nop_db_migration_history");
        String changeFingerprint = fingerprint("nop_db_migration_change");

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(fakeContext(V2, migration(V2, createTable("c2", "fake_res_t")))));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode(),
                "any residue, including ROLLING_BACK, is the exit-code-3 error: " + residueState);
        assertEquals(historyFingerprint, fingerprint("nop_db_migration_history"),
                "the fake path never finalizes, marks DIRTY or otherwise rewrites the residue");
        assertEquals(changeFingerprint, fingerprint("nop_db_migration_change"));
        assertEquals(residueState, store.loadHistory(V1).getState());
        assertNull(store.loadHistory(V2), "no fake row is written when a residue blocks");
    }

    // ------------------------------------------------------------------
    // a fake row is a real applied fact for the other commands
    // ------------------------------------------------------------------

    @Test
    void testFakeRowIsAppliedForInfoValidateAndMigrate() {
        DbMigrationModel migration = migration(V1, createTable("c1", "fake_applied_t"));
        engine.migrate(fakeContext(V1, migration));

        MigrationInfoResult info = engine.info(context(migration));
        assertEquals(APPLIED, info.getState(V1));
        assertEquals(LedgerStates.SUCCEEDED, info.getEntry(V1).getLedgerState());
        assertTrue(info.getEntry(V1).getFlags().contains(FLAG_FAKE));

        MigrationValidationResult validation = engine.validate(context(migration));
        assertTrue(validation.getProblems(CHECKSUM_MISMATCH).isEmpty());
        assertFalse(validation.getProblems().stream()
                        .anyMatch(problem -> V1.equals(problem.getVersion()) && problem.isError()),
                "a fake row is applied: validate does not treat it as pending");

        MigrationResult again = engine.migrate(context(migration));
        assertTrue(again.isSuccess());
        assertEquals(0, again.getExecutedCount(), "the fake row is not re-executed");
        assertFalse(tableExists("fake_applied_t"));
        assertEquals(1, store.loadHistory(V1).getAttempt(), "no second attempt is allocated");
    }

    // ------------------------------------------------------------------
    // rollback --fake: only the marker is cancelled
    // ------------------------------------------------------------------

    @Test
    void testRollbackFakeReturnsToPendingAndNextMigrateExecutes() {
        DbMigrationModel migration = migration(V1, createTable("c1", "fake_cycle_t"));
        engine.migrate(fakeContext(V1, migration));
        NopDbMigrationHistory before = store.loadHistory(V1);

        MigrationResult unmark = engine.rollback(V1, fakeRollbackContext(true, migration));

        assertTrue(unmark.isSuccess(), "a cancelled marker is a successful command");
        assertEquals(LedgerStates.PENDING, unmark.getRecords().get(0).getState());
        NopDbMigrationHistory row = store.loadHistory(V1);
        assertEquals(LedgerStates.PENDING, row.getState());
        assertNull(row.getFake(), "the fake flag is cleared back to null, not rewritten as false");
        assertEquals(before.getAttempt(), row.getAttempt(), "the attempt audit value is unchanged");
        assertEquals(before.getApplyAttempt(), row.getApplyAttempt());
        assertEquals(before.getChecksum(), row.getChecksum());
        assertEquals(0, countRows("nop_db_migration_change"),
                "a fake unmark creates no ROLLBACK change row");

        MigrationResult applied = engine.migrate(context(migration));
        assertTrue(applied.isSuccess());
        assertTrue(tableExists("fake_cycle_t"), "the next migrate really executes the migration");
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory(V1).getState());
        assertEquals(2, store.loadHistory(V1).getAttempt(), "a new APPLY attempt follows the fake one");
    }

    @Test
    void testFakeLifecycleEndToEnd() {
        DbMigrationModel migration = migration(V1, createTable("c1", "fake_lifecycle_t"));

        // 1. fake apply
        MigrationResult faked = engine.migrate(fakeContext(V1, migration));
        assertTrue(faked.isSuccess());
        // 2. info shows the applied fake marker
        MigrationInfoResult info = engine.info(context(migration));
        assertEquals(APPLIED, info.getState(V1));
        assertTrue(info.getEntry(V1).getFlags().contains(FLAG_FAKE));
        // 3. a real migrate is a no-op
        MigrationResult noop = engine.migrate(context(migration));
        assertEquals(0, noop.getExecutedCount());
        assertFalse(tableExists("fake_lifecycle_t"));
        // 4. cancel the marker explicitly
        MigrationResult unmark = engine.rollback(V1, fakeRollbackContext(true, migration));
        assertTrue(unmark.isSuccess());
        assertEquals(LedgerStates.PENDING, store.loadHistory(V1).getState());
        // 5. the next migrate really executes it
        MigrationResult applied = engine.migrate(context(migration));
        assertEquals(1, applied.getExecutedCount());
        assertTrue(tableExists("fake_lifecycle_t"));
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory(V1).getState());
    }

    @Test
    void testRollbackFakeCancelsANonLatestMarker() {
        DbMigrationModel one = migration(V1, createTable("c1", "fake_nonlatest_one_t"));
        DbMigrationModel two = migration(V2, createTable("c2", "fake_nonlatest_two_t"));
        engine.migrate(fakeContext(V1, one));
        engine.migrate(fakeContext(V2, one, two));

        // V2 is the latest applied version; V1 is cancelled without touching it
        MigrationResult result = engine.rollback(V1, fakeRollbackContext(true, one, two));

        assertTrue(result.isSuccess());
        assertEquals(LedgerStates.PENDING, store.loadHistory(V1).getState());
        NopDbMigrationHistory latest = store.loadHistory(V2);
        assertEquals(LedgerStates.SUCCEEDED, latest.getState());
        assertEquals(Boolean.TRUE, latest.getFake(), "the newer marker is untouched");
    }

    @Test
    void testRollbackFakeOfSucceededFakeRequiresConfirmation() {
        DbMigrationModel migration = migration(V1, createTable("c1", "fake_confirm_t"));
        engine.migrate(fakeContext(V1, migration));
        String fingerprint = fingerprint("nop_db_migration_history");

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback(V1, fakeRollbackContext(false, migration)));

        assertEquals(ERR_DB_MIGRATION_FAKE_CONFIRMATION_REQUIRED.getErrorCode(), error.getErrorCode());
        assertEquals(fingerprint, fingerprint("nop_db_migration_history"), "zero writes without --confirm");
    }

    @Test
    void testRollbackFakeOfMarkedRanNeedsNoConfirmation() {
        bootstrapLedger();
        store.insertHistoryIfAbsent(history(V1, LedgerStates.MARKED_RAN));

        MigrationResult result = engine.rollback(V1, fakeRollbackContext(false,
                migration(V1, createTable("c1", "fake_marked_t"))));

        assertTrue(result.isSuccess());
        assertEquals(LedgerStates.PENDING, store.loadHistory(V1).getState(),
                "a non-baseline MARKED_RAN row is cancelled without --confirm");
    }

    // ------------------------------------------------------------------
    // checksum interaction
    // ------------------------------------------------------------------

    @Test
    void testFakeThenFileChangeIsChecksumMismatchRepairableByAlign() {
        engine.migrate(fakeContext(V1, migration(V1, createTable("c1", "fake_checksum_t"))));
        DbMigrationModel changed = migration(V1, createTable("c1", "fake_checksum_changed_t"));

        MigrationValidationResult validation = engine.validate(context(changed));
        assertEquals(1, validation.getProblems(CHECKSUM_MISMATCH).size(),
                "a fake row carries the checksum, so a changed file is a mismatch like any applied row");

        engine.repair(MigrationRepairRequest.of(ALIGN_CHECKSUM, V1).withConfirmation(),
                context(changed));

        assertTrue(engine.validate(context(changed)).getProblems(CHECKSUM_MISMATCH).isEmpty(),
                "repair --align-checksum is the explicit path out of the drift");
        assertEquals(Boolean.TRUE, store.loadHistory(V1).getFake(),
                "the alignment keeps the fake marker");
    }

    // ------------------------------------------------------------------
    // audit source of the cancelled marker
    // ------------------------------------------------------------------

    @Test
    void testMarkAppliedFakeRowIsCancelledAndTheAuditRecordsItsSource() {
        DbMigrationModel migration = migration(V1, createTable("c1", "fake_audit_t"));
        bootstrapLedger();
        store.insertHistoryIfAbsent(history(V1, LedgerStates.PENDING));
        executeSql("UPDATE nop_db_migration_history SET state = 'RUNNING', attempt = 1 "
                + "WHERE version = '" + V1 + "'");
        insertChange(V1, 1, "c1", LedgerStates.FAILED);
        executeSql("UPDATE nop_db_migration_history SET state = 'DIRTY' WHERE version = '" + V1 + "'");

        engine.repair(MigrationRepairRequest.of(MARK_APPLIED, V1).withConfirmation(),
                context(migration));
        NopDbMigrationHistory marked = store.loadHistory(V1);
        assertEquals(LedgerStates.SUCCEEDED, marked.getState());
        assertEquals(Boolean.TRUE, marked.getFake());

        String audit = captureFakeAudit(() ->
                engine.rollback(V1, fakeRollbackContext(true, migration)));

        assertTrue(audit.contains("source=REPAIR_MARK_APPLIED"), audit);
        assertEquals(LedgerStates.PENDING, store.loadHistory(V1).getState());
    }

    @Test
    void testMigrateFakeAuditRecordsTheMigrateSource() {
        DbMigrationModel migration = migration(V1, createTable("c1", "fake_audit_migrate_t"));
        engine.migrate(fakeContext(V1, migration));

        String audit = captureFakeAudit(() ->
                engine.rollback(V1, fakeRollbackContext(true, migration)));

        assertTrue(audit.contains("source=MIGRATE_FAKE"), audit);
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private String captureFakeAudit(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(MigrationEngine.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .filter(message -> message.contains("nop.db-migration.fake-unmarked:"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no fake unmark audit line: " + appender.list));
    }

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

    private MigrationContext fakeContext(String version, DbMigrationModel... migrations) {
        MigrationContext context = context(migrations);
        context.setFake(true);
        context.setFakeVersion(version);
        return context;
    }

    private MigrationContext fakeRollbackContext(boolean confirm, DbMigrationModel... migrations) {
        MigrationContext context = context(migrations);
        context.setFake(true);
        context.setFakeConfirmed(confirm);
        return context;
    }

    private void bootstrapLedger() {
        new MigrationHistoryManager(jdbcTemplate, QS).ensureHistoryTableExists(dialect);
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

    private NopDbMigrationHistory history(String version, String state) {
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion(version);
        row.setState(state);
        row.setAttempt(0);
        row.setAttemptKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(0);
        row.setDescription("constructed " + version);
        row.setType(MigrationVersionComparator.isRepeatable(version) ? "REPEATABLE" : "VERSIONED");
        row.setInstalledBy("test");
        row.setInstalledOn(LocalDateTime.now());
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        return row;
    }

    private void insertChange(String version, int attempt, String changeId, String state) {
        NopDbMigrationChange row = store.getLedgerModel().newChangeEntity();
        row.setVersion(version);
        row.setAttempt(attempt);
        row.setChangeId(changeId);
        row.setRunKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(attempt);
        row.setChangeOrder(0);
        row.setChangeType("createTable");
        row.setState(state);
        row.setChecksum("change-checksum-" + changeId);
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledOn(LocalDateTime.now());
        store.insertChange(row);
    }

    private String fingerprint(String tableName) {
        StringBuilder text = new StringBuilder();
        jdbcTemplate.executeQuery(SQL.begin().querySpace(QS).name("test-fingerprint")
                .sql("SELECT * FROM " + tableName + " ORDER BY 1").end(), dataSet -> {
            for (IDataRow row : dataSet) {
                text.append(Arrays.deepToString(row.getFieldValues())).append('\n');
            }
            return null;
        });
        return text.toString();
    }
}

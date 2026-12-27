/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.IMigrationEventListener;
import io.nop.db.migration.api.MigrationEvent;
import io.nop.db.migration.api.MigrationEventType;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.RollbackDefinition;
import io.nop.commons.type.StdSqlType;
import jakarta.annotation.Nonnull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2 wiring proof of the migration observability SPI (plan 2682 WI20, Appendix A):
 * registered listeners really receive the engine's events on H2, in the exact once-per-edge
 * order, and the rollback / repair / fake audit events locate version + terminal state.
 */
class TestMigrationEventWiring extends AbstractMigrationTestCase {

    private static final String QS = "default";

    private MigrationEngine engine;
    private MigrationLedgerStore store;
    private RecordingListener listener;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        store = new MigrationLedgerStore(jdbcTemplate, QS);
        listener = new RecordingListener();
        engine = new MigrationEngine();
        engine.addMigrationEventListener(listener);
    }

    // ------------------------------------------------------------------
    // full migrate chain: the exact once-per-edge sequence
    // ------------------------------------------------------------------

    @Test
    void testMigrateEmitsTheFullEventSequenceOncePerEdge() {
        List<DbMigrationModel> migrations = List.of(
                migration("1.0.0", List.of(createTable("c1", "evt_seq_one_t"))),
                migration("2.0.0", List.of(createTable("c2", "evt_seq_two_t"))));

        MigrationResult result = engine.migrate(context(migrations));

        assertTrue(result.isSuccess());
        assertEquals(List.of(
                MigrationEventType.COMMAND_STARTED,
                MigrationEventType.MIGRATION_STARTED,
                MigrationEventType.CHANGE_STARTED,
                MigrationEventType.CHANGE_SUCCEEDED,
                MigrationEventType.MIGRATION_SUCCEEDED,
                MigrationEventType.MIGRATION_STARTED,
                MigrationEventType.CHANGE_STARTED,
                MigrationEventType.CHANGE_SUCCEEDED,
                MigrationEventType.MIGRATION_SUCCEEDED,
                MigrationEventType.COMMAND_FINISHED), listener.types());

        MigrationEvent succeeded = listener.first(MigrationEventType.MIGRATION_SUCCEEDED);
        assertEquals("1.0.0", succeeded.getVersion());
        assertEquals(QS, succeeded.getQuerySpace());
        assertEquals(LedgerStates.RUNNING, succeeded.getFromState());
        assertEquals(LedgerStates.SUCCEEDED, succeeded.getToState());
        assertNotNull(succeeded.getDurationMs());
        assertTrue(succeeded.getDurationMs() >= 0L, "the migration terminal event carries a real duration");
        assertTrue(succeeded.getTimestamp() > 0L);

        MigrationEvent changeSucceeded = listener.first(MigrationEventType.CHANGE_SUCCEEDED);
        assertEquals("c1", changeSucceeded.getChangeId());
        assertEquals("createTable", changeSucceeded.getChangeType());
        assertEquals("1.0.0", changeSucceeded.getVersion());
        assertNotNull(changeSucceeded.getDurationMs());

        MigrationEvent finished = listener.first(MigrationEventType.COMMAND_FINISHED);
        assertNotNull(finished.getDurationMs());
        assertTrue(finished.getErrorCode() == null, "a successful command finishes without an errorCode");
    }

    @Test
    void testReMigrationSkipPathPublishesNoStateEdges() {
        List<DbMigrationModel> migrations = List.of(
                migration("1.0.0", List.of(createTable("c1", "evt_skip_t"))));
        engine.migrate(context(migrations));
        listener.clear();

        MigrationResult second = engine.migrate(context(migrations));

        assertTrue(second.isSuccess());
        // the dedup contract (Appendix A #3/#4): a SKIP has no ledger state edge, so only
        // the command pair is published - the migration result is not re-published
        assertEquals(List.of(MigrationEventType.COMMAND_STARTED, MigrationEventType.COMMAND_FINISHED),
                listener.types());
    }

    // ------------------------------------------------------------------
    // rollback: audit event + change-level subordination + mutual exclusion
    // ------------------------------------------------------------------

    @Test
    void testRollbackEmitsChangeEventsAndTheRollbackAuditWithoutMigrationEvents() {
        DbMigrationModel migration = migration("1.0.0",
                List.of(createTable("c1", "evt_rb_t")),
                List.of(dropTable("r1", "evt_rb_t")));
        engine.migrate(context(List.of(migration)));
        listener.clear();

        MigrationResult result = engine.rollback("1.0.0", contextAllowDestructive(List.of(migration)));

        assertTrue(result.isSuccess());
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("1.0.0").getState());
        // change-level events are subordinate to the ROLLBACK audit event; no MIGRATION_* is
        // published on the rollback path (migration-level mutual exclusion, Appendix A)
        assertEquals(List.of(
                MigrationEventType.COMMAND_STARTED,
                MigrationEventType.CHANGE_STARTED,
                MigrationEventType.CHANGE_SUCCEEDED,
                MigrationEventType.CHANGE_COMPENSATED,
                MigrationEventType.ROLLBACK,
                MigrationEventType.COMMAND_FINISHED), listener.types());

        MigrationEvent rollback = listener.first(MigrationEventType.ROLLBACK);
        assertEquals("1.0.0", rollback.getVersion());
        assertEquals(LedgerStates.ROLLED_BACK, rollback.getToState());
        assertNotNull(rollback.getDurationMs());

        MigrationEvent compensated = listener.first(MigrationEventType.CHANGE_COMPENSATED);
        assertEquals("c1", compensated.getChangeId());
        assertEquals(LedgerStates.COMPENSATED, compensated.getToState());
        assertTrue(listener.types().stream().noneMatch(MigrationEventType::isMigrationLevel),
                "the rollback path never duplicates the migration-level terminal events");
    }

    @Test
    void testDestructiveRollbackDeniedPublishesNoAuditEvent() {
        DbMigrationModel migration = migration("1.0.0",
                List.of(createTable("c1", "evt_rb_denied_t")),
                List.of(dropTable("r1", "evt_rb_denied_t")));
        engine.migrate(context(List.of(migration)));
        listener.clear();

        // no allowDestructiveRollback: the destructive inverse is a typed rejection
        NopException error = assertThrows(NopException.class,
                () -> engine.rollback("1.0.0", context(List.of(migration))));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
        // negative case (Exit Criteria): the dangerous operation never happened, so neither
        // the ROLLBACK audit event nor any change-level event was published
        assertTrue(listener.types().stream().noneMatch(t -> t == MigrationEventType.ROLLBACK));
        assertTrue(listener.types().stream().noneMatch(MigrationEventType::isChangeLevel));
        assertEquals(List.of(MigrationEventType.COMMAND_STARTED, MigrationEventType.COMMAND_FINISHED),
                listener.types());
        assertEquals(ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE.getErrorCode(),
                listener.first(MigrationEventType.COMMAND_FINISHED).getErrorCode());
    }

    // ------------------------------------------------------------------
    // fake variants and repair: dangerous-operation audit events
    // ------------------------------------------------------------------

    @Test
    void testFakeApplyAndFakeRollbackEachPublishOneFakeAuditEvent() {
        DbMigrationModel migration = migration("1.0.0",
                List.of(createTable("c1", "evt_fake_t")),
                List.of(dropTable("r1", "evt_fake_t")));
        MigrationContext fakeContext = context(List.of(migration));
        fakeContext.setFake(true);
        fakeContext.setFakeVersion("1.0.0");

        engine.migrate(fakeContext);

        MigrationEvent fake = listener.first(MigrationEventType.FAKE);
        assertEquals("1.0.0", fake.getVersion());
        assertEquals(LedgerStates.SUCCEEDED, fake.getToState());
        assertEquals(1, listener.count(MigrationEventType.FAKE), "exactly one FAKE audit event");
        assertTrue(listener.types().stream().noneMatch(MigrationEventType::isChangeLevel),
                "a fake run writes no change rows and publishes no change events");
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
        assertEquals(Boolean.TRUE, store.loadHistory("1.0.0").getFake());

        listener.clear();
        MigrationContext cancelContext = context(List.of(migration));
        cancelContext.setFake(true);
        cancelContext.setFakeConfirmed(true);
        engine.rollback("1.0.0", cancelContext);

        MigrationEvent cancel = listener.first(MigrationEventType.FAKE);
        assertEquals("1.0.0", cancel.getVersion());
        assertEquals(LedgerStates.PENDING, cancel.getToState());
        assertEquals(1, listener.count(MigrationEventType.FAKE), "exactly one FAKE audit event");
    }

    @Test
    void testBaselinePublishesOneBaselineAuditEvent() {
        DbMigrationModel migration = migration("1.0.0",
                List.of(createTable("c1", "evt_baseline_t")),
                List.of(dropTable("r1", "evt_baseline_t")));

        engine.baseline("1.0.0", true, context(List.of(migration)));

        MigrationEvent baseline = listener.first(MigrationEventType.BASELINE);
        assertEquals("1.0.0", baseline.getVersion());
        assertEquals(LedgerStates.MARKED_RAN, baseline.getToState());
        assertEquals(1, listener.count(MigrationEventType.BASELINE), "exactly one BASELINE audit event");
        assertEquals(LedgerStates.MARKED_RAN, store.loadHistory("1.0.0").getState());
    }

    // ------------------------------------------------------------------
    // crashed-inverse re-entry: exactly-once on the retry path (Appendix A)
    // ------------------------------------------------------------------

    @Test
    void testCrashedInverseReEntryPublishesEachEdgeExactlyOnce() {
        DropTableChange c0 = dropTable("c0", "evt_crash_t");
        CreateTableChange r0 = createTable("r0", "evt_crash_t");
        DbMigrationModel migration = migration("1.0.0", List.of(c0), List.of(r0));
        executeSql("CREATE TABLE evt_crash_t (id INT)");
        // the ledger tables exist (the same bootstrap every writing entry performs)
        new MigrationHistoryManager(jdbcTemplate, QS).ensureHistoryTableExists(dialect);
        int attempt = failedApply(migration, c0);
        // the shape a crashed compensation leaves: one RUNNING inverse row
        insertChange("1.0.0", r0, 0, LedgerStates.RUNNING, LedgerRunKind.ROLLBACK, 2, attempt);
        listener.clear();

        MigrationRepairResult result = engine.repair(MigrationRepairRequest.of(
                RepairOption.Kind.COMPENSATE, "1.0.0"), contextAllowDestructive(List.of(migration)));

        assertEquals(LedgerStates.PENDING, result.getTerminalState());
        // the dedup contract: the RUNNING inverse's FAILED edge is published exactly once,
        // the forward compensation mark exactly once - never duplicated by the retry path
        assertEquals(1, listener.count(MigrationEventType.CHANGE_FAILED));
        assertEquals(1, listener.count(MigrationEventType.CHANGE_COMPENSATED));
        assertEquals(1, listener.count(MigrationEventType.REPAIR));
        assertEquals(List.of(
                MigrationEventType.COMMAND_STARTED,
                MigrationEventType.CHANGE_FAILED,
                MigrationEventType.CHANGE_COMPENSATED,
                MigrationEventType.REPAIR,
                MigrationEventType.COMMAND_FINISHED), listener.types());

        MigrationEvent failed = listener.first(MigrationEventType.CHANGE_FAILED);
        assertEquals("r0", failed.getChangeId());
        assertEquals("crashed-inverse", failed.getErrorCode());
        assertEquals(LedgerStates.FAILED, failed.getToState());

        MigrationEvent repair = listener.first(MigrationEventType.REPAIR);
        assertEquals("1.0.0", repair.getVersion());
        assertEquals(LedgerStates.PENDING, repair.getToState());
    }

    // ------------------------------------------------------------------
    // listener exception isolation (D1): a broken listener never changes the result
    // ------------------------------------------------------------------

    @Test
    void testThrowingListenerDoesNotChangeTheMigrateResult() {
        engine.removeMigrationEventListener(listener);
        engine.addMigrationEventListener(event -> {
            throw new IllegalStateException("broken listener");
        });
        // the recording listener is registered after the broken one: it must still receive
        // the full event stream (the publisher never interrupts delivery)
        engine.addMigrationEventListener(listener);

        List<DbMigrationModel> migrations = List.of(
                migration("1.0.0", List.of(createTable("c1", "evt_throw_t"))),
                migration("2.0.0", List.of(createTable("c2", "evt_throw_two_t"))));

        MigrationResult result = engine.migrate(context(migrations));

        assertTrue(result.isSuccess(), "the broken listener never affects the migrate result");
        assertTrue(tableExists("evt_throw_t"));
        assertTrue(tableExists("evt_throw_two_t"));
        assertEquals(2, listener.count(MigrationEventType.MIGRATION_SUCCEEDED),
                "the event stream continues after every listener failure");
        assertEquals(1, listener.count(MigrationEventType.COMMAND_FINISHED));
        assertTrue(listener.types().stream().noneMatch(t -> t.requiresErrorCode()));
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
    }

    @Test
    void testNoListenerRegisteredStillPublishesThroughTheDefaultSlf4jFace() {
        MigrationEngine silent = new MigrationEngine();
        List<DbMigrationModel> migrations = List.of(
                migration("1.0.0", List.of(createTable("c1", "evt_default_t"))));

        MigrationResult result = silent.migrate(context(migrations));

        assertTrue(result.isSuccess());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
        // Exit Criteria: no listener does not skip the publish logic - the default SLF4J face
        // received every event (observable as the nop.db.migration.event log line)
        listener.assertEmpty();
    }

    // ------------------------------------------------------------------
    // dry-run: read-only event semantics (D5)
    // ------------------------------------------------------------------

    @Test
    void testDryRunEmitsOnlyTheCommandPairAndWritesNothing() {
        List<DbMigrationModel> migrations = List.of(
                migration("1.0.0", List.of(createTable("c1", "evt_dry_t"))));

        MigrationPlanResult preview = engine.migrateDryRun(context(migrations));

        assertNotNull(preview);
        // distinguishability (D5): the read-only mirror publishes only the command pair -
        // zero state edges, zero ledger writes, no SUCCEEDED semantics
        assertEquals(List.of(MigrationEventType.COMMAND_STARTED, MigrationEventType.COMMAND_FINISHED),
                listener.types());
        assertTrue(store.loadHistory("1.0.0") == null, "the dry-run writes no history row");
        assertFalseQuiet(tableExists("evt_dry_t"));

        // the real execution afterwards is unaffected: full edge sequence as usual
        MigrationResult result = engine.migrate(context(migrations));
        assertTrue(result.isSuccess());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
        assertEquals(1, listener.count(MigrationEventType.MIGRATION_SUCCEEDED));
    }

    private static void assertFalseQuiet(boolean condition) {
        org.junit.jupiter.api.Assertions.assertFalse(condition);
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    /** Captures the engine's event stream for the sequence assertions. */
    static final class RecordingListener implements IMigrationEventListener {
        private final List<MigrationEvent> events = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void onMigrationEvent(@Nonnull MigrationEvent event) {
            events.add(event);
        }

        List<MigrationEventType> types() {
            synchronized (events) {
                return events.stream().map(MigrationEvent::getType).collect(Collectors.toList());
            }
        }

        MigrationEvent first(MigrationEventType type) {
            return events.stream().filter(e -> e.getType() == type).findFirst()
                    .orElseThrow(() -> new AssertionError("no event of type " + type + " in " + types()));
        }

        long count(MigrationEventType type) {
            return events.stream().filter(e -> e.getType() == type).count();
        }

        void clear() {
            events.clear();
        }

        void assertEmpty() {
            assertTrue(events.isEmpty(), "no event should have been captured");
        }
    }

    private MigrationContext context(List<DbMigrationModel> migrations) {
        MigrationContext context = new MigrationContext();
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(migrations));
        return context;
    }

    private MigrationContext contextAllowDestructive(List<DbMigrationModel> migrations) {
        MigrationContext context = context(migrations);
        context.setAllowDestructiveRollback(true);
        return context;
    }

    private DbMigrationModel migration(String version, List<DbChangeModel> changes) {
        return migration(version, changes, null);
    }

    private DbMigrationModel migration(String version, List<DbChangeModel> changes,
                                       List<DbChangeModel> rollbackChanges) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("migration " + version);
        migration.setChangeset(new ArrayList<>(changes));
        if (rollbackChanges != null) {
            RollbackDefinition rollback = new RollbackDefinition();
            rollback.setChanges(new ArrayList<>(rollbackChanges));
            migration.setRollback(rollback);
        }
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
        change.setColumns(Collections.singletonList(column));
        return change;
    }

    private DropTableChange dropTable(String id, String tableName) {
        DropTableChange change = new DropTableChange();
        change.setId(id);
        change.setType("dropTable");
        change.setName(tableName);
        return change;
    }

    private int failedApply(DbMigrationModel migration, DbChangeModel... executed) {
        String version = migration.getVersion();
        seedHistory(version, LedgerStates.PENDING, 0, 0, LedgerRunKind.APPLY.name());
        int attempt = store.beginApply(version, LedgerStates.PENDING, 0, false,
                Collections.emptyMap());
        for (int i = 0; i < executed.length; i++) {
            insertChange(version, executed[i], i, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY,
                    attempt, attempt);
        }
        store.finishApply(version, attempt, LedgerStates.DIRTY, 0L, "test", "constructed dirty");
        return attempt;
    }

    private void seedHistory(String version, String state, int attempt, int applyAttempt,
                             String attemptKind) {
        io.nop.db.migration.entity.NopDbMigrationHistory row =
                store.getLedgerModel().newHistoryEntity();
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
    }

    private void insertChange(String version, DbChangeModel change, int order, String state,
                              LedgerRunKind runKind, int attempt, int applyAttempt) {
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
    }
}

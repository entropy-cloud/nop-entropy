/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.ledger;

import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationEngine;
import io.nop.db.migration.core.MigrationHistoryManager;
import io.nop.db.migration.core.MigrationResult;
import io.nop.db.migration.core.NonExcludingLockManager;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.RollbackDefinition;
import io.nop.db.migration.model.SqlChange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CONCURRENT_MODIFICATION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_INCONSISTENT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_STATE_TRANSITION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_WITHOUT_APPLIED_ATTEMPT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION;
import static io.nop.db.migration.ledger.LedgerStateMachine.Support.INVALID;
import static io.nop.db.migration.ledger.LedgerStateMachine.Support.SUPPORTED;
import static io.nop.db.migration.ledger.LedgerStateMachine.Support.UNSUPPORTED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * State machine and fencing of the migration ledger: explicit history/change
 * edges, insert-if-absent, single-shot attempt allocation, conditional state
 * transitions and the forward/rollback change row relationship.
 */
class TestMigrationLedgerStateMachine extends AbstractMigrationTestCase {

    private static final String QUERY_SPACE = "default";
    private static final String VERSION = "1.0.0";

    private MigrationLedgerStore store;

    @BeforeEach
    void setUpLedger() throws Exception {
        super.setUp();
        store = new MigrationLedgerStore(jdbcTemplate, QUERY_SPACE);
        bootstrap();
    }

    // ------------------------------------------------------------------
    // explicit transition tables
    // ------------------------------------------------------------------

    @Test
    void testSupportedHistoryEdges() {
        assertHistory(SUPPORTED, null, LedgerStates.PENDING, false);
        assertHistory(SUPPORTED, LedgerStates.PENDING, LedgerStates.RUNNING, false);
        assertHistory(SUPPORTED, LedgerStates.PENDING, LedgerStates.MARKED_RAN, false);
        assertHistory(SUPPORTED, LedgerStates.RUNNING, LedgerStates.SUCCEEDED, false);
        assertHistory(SUPPORTED, LedgerStates.RUNNING, LedgerStates.FAILED, false);
        assertHistory(SUPPORTED, LedgerStates.RUNNING, LedgerStates.DIRTY, false);
        assertHistory(SUPPORTED, LedgerStates.SUCCEEDED, LedgerStates.RUNNING, true);
        assertHistory(SUPPORTED, LedgerStates.SUCCEEDED, LedgerStates.ROLLING_BACK, false);
        assertHistory(SUPPORTED, LedgerStates.ROLLING_BACK, LedgerStates.ROLLED_BACK, false);
        assertHistory(SUPPORTED, LedgerStates.ROLLING_BACK, LedgerStates.DIRTY, false);
        assertHistory(SUPPORTED, LedgerStates.ROLLED_BACK, LedgerStates.PENDING, false);
    }

    @Test
    void testRepeatableOnlyEdge() {
        // SUCCEEDED -> RUNNING is only legal for repeatable migrations
        assertEquals(SUPPORTED, LedgerStateMachine.historyTransition(
                LedgerStates.SUCCEEDED, LedgerStates.RUNNING, true));
        assertEquals(INVALID, LedgerStateMachine.historyTransition(
                LedgerStates.SUCCEEDED, LedgerStates.RUNNING, false));
    }

    @Test
    void testUnsupportedHistoryEdgesAreTypedNotSilent() {
        assertHistory(UNSUPPORTED, LedgerStates.FAILED, LedgerStates.RUNNING, false);
        assertHistory(UNSUPPORTED, LedgerStates.FAILED, LedgerStates.PENDING, false);
        assertHistory(UNSUPPORTED, LedgerStates.DIRTY, LedgerStates.RUNNING, false);
        assertHistory(UNSUPPORTED, LedgerStates.DIRTY, LedgerStates.SUCCEEDED, false);
        assertHistory(UNSUPPORTED, LedgerStates.DIRTY, LedgerStates.PENDING, false);
        // PENDING -> MARKED_RAN is supported (precondition MARK_RAN); the reverse stays
        // reserved for `rollback --fake` (WI13)
        assertHistory(UNSUPPORTED, LedgerStates.MARKED_RAN, LedgerStates.PENDING, false);

        NopException e = assertThrows(NopException.class,
                () -> LedgerStateMachine.requireHistoryTransition(VERSION, LedgerStates.DIRTY,
                        LedgerStates.RUNNING, false));
        assertEquals(ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION.getErrorCode(), e.getErrorCode());
    }

    @Test
    void testRepairEdgesAreOnlyOnTheRepairSurface() {
        // repair --resume
        assertEquals(SUPPORTED, LedgerStateMachine.repairHistoryTransition(
                LedgerStates.FAILED, LedgerStates.RUNNING, false));
        assertEquals(SUPPORTED, LedgerStateMachine.repairHistoryTransition(
                LedgerStates.DIRTY, LedgerStates.RUNNING, false));
        LedgerStateMachine.requireRepairHistoryTransition(VERSION, LedgerStates.DIRTY,
                LedgerStates.RUNNING, false);

        // repair --mark-applied
        assertEquals(SUPPORTED, LedgerStateMachine.repairHistoryTransition(
                LedgerStates.DIRTY, LedgerStates.SUCCEEDED, false));
        LedgerStateMachine.requireRepairHistoryTransition(VERSION, LedgerStates.DIRTY,
                LedgerStates.SUCCEEDED, false);

        // repair --remove-failed
        assertEquals(SUPPORTED, LedgerStateMachine.repairHistoryTransition(
                LedgerStates.FAILED, LedgerStates.PENDING, false));
        assertEquals(SUPPORTED, LedgerStateMachine.repairHistoryTransition(
                LedgerStates.DIRTY, LedgerStates.PENDING, false));
        LedgerStateMachine.requireRepairHistoryTransition(VERSION, LedgerStates.FAILED,
                LedgerStates.PENDING, false);
        LedgerStateMachine.requireRepairHistoryTransition(VERSION, LedgerStates.DIRTY,
                LedgerStates.PENDING, false);

        // the normal command surface still rejects every repair edge
        assertEquals(UNSUPPORTED, LedgerStateMachine.historyTransition(
                LedgerStates.DIRTY, LedgerStates.RUNNING, false));
        assertEquals(UNSUPPORTED, LedgerStateMachine.historyTransition(
                LedgerStates.DIRTY, LedgerStates.SUCCEEDED, false));
        assertEquals(UNSUPPORTED, LedgerStateMachine.historyTransition(
                LedgerStates.FAILED, LedgerStates.PENDING, false));
        assertEquals(UNSUPPORTED, LedgerStateMachine.historyTransition(
                LedgerStates.DIRTY, LedgerStates.PENDING, false));
        for (String[] edge : new String[][]{
                {LedgerStates.FAILED, LedgerStates.RUNNING},
                {LedgerStates.DIRTY, LedgerStates.RUNNING},
                {LedgerStates.DIRTY, LedgerStates.SUCCEEDED},
                {LedgerStates.FAILED, LedgerStates.PENDING},
                {LedgerStates.DIRTY, LedgerStates.PENDING}}) {
            NopException e = assertThrows(NopException.class,
                    () -> LedgerStateMachine.requireHistoryTransition(VERSION, edge[0], edge[1], false),
                    edge[0] + " -> " + edge[1]);
            assertEquals(ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION.getErrorCode(), e.getErrorCode());
        }

        // no repair surface edge outside design 01 §6.2: no FAILED -> SUCCEEDED, no -> ROLLING_BACK
        assertEquals(INVALID, LedgerStateMachine.repairHistoryTransition(
                LedgerStates.FAILED, LedgerStates.SUCCEEDED, false));
        assertEquals(INVALID, LedgerStateMachine.repairHistoryTransition(
                LedgerStates.DIRTY, LedgerStates.ROLLING_BACK, false));
    }

    @Test
    void testHistoryEdgesOutsideTheTableAreRejected() {
        assertHistory(INVALID, LedgerStates.PENDING, LedgerStates.SUCCEEDED, false);
        assertHistory(INVALID, LedgerStates.RUNNING, LedgerStates.PENDING, false);
        assertHistory(INVALID, LedgerStates.ROLLED_BACK, LedgerStates.RUNNING, false);
        assertHistory(INVALID, LedgerStates.SUCCEEDED, LedgerStates.FAILED, false);

        NopException e = assertThrows(NopException.class,
                () -> LedgerStateMachine.requireHistoryTransition(VERSION, LedgerStates.PENDING,
                        LedgerStates.SUCCEEDED, false));
        assertEquals(ERR_DB_MIGRATION_INVALID_STATE_TRANSITION.getErrorCode(), e.getErrorCode());
    }

    @Test
    void testSupportedChangeEdges() {
        assertChange(SUPPORTED, null, LedgerStates.RUNNING);
        assertChange(SUPPORTED, null, LedgerStates.SKIPPED);
        assertChange(SUPPORTED, LedgerStates.RUNNING, LedgerStates.SUCCEEDED);
        assertChange(SUPPORTED, LedgerStates.RUNNING, LedgerStates.FAILED);
        assertChange(SUPPORTED, LedgerStates.RUNNING, LedgerStates.ALREADY_SATISFIED);
        assertChange(SUPPORTED, LedgerStates.SUCCEEDED, LedgerStates.COMPENSATED);
        assertChange(SUPPORTED, LedgerStates.SUCCEEDED, LedgerStates.COMPENSATION_FAILED);
        assertChange(SUPPORTED, LedgerStates.COMPENSATION_FAILED, LedgerStates.COMPENSATED);
    }

    @Test
    void testUnsupportedChangeEdgesAreTypedNotSilent() {
        // F12: enabling the guard edge must not open the "start over" edge.
        // The recovery decision table deliberately keeps RUNNING -> PENDING
        // reserved: it is not enabled by recovery (no "start over" in WI7); the
        // repair command owned by WI8/WI13 is the only future entry.
        assertChange(UNSUPPORTED, LedgerStates.RUNNING, LedgerStates.PENDING);

        NopException e = assertThrows(NopException.class,
                () -> LedgerStateMachine.requireChangeTransition(VERSION, LedgerStates.RUNNING,
                        LedgerStates.PENDING));
        assertEquals(ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION.getErrorCode(), e.getErrorCode());
        assertTrue(String.valueOf(e.getParam(DbMigrationErrors.ARG_DETAIL)).contains("reserved"),
                "the edge is explicitly reserved for repair/recovery, not silently skipped: "
                        + e.getParam(DbMigrationErrors.ARG_DETAIL));
    }

    @Test
    void testUnknownStateIsATypedError() {
        assertFalse(LedgerStateMachine.isKnownHistoryState("BOGUS"));

        NopException e = assertThrows(NopException.class,
                () -> LedgerStateMachine.requireKnownHistoryState("BOGUS", "t"));
        assertEquals(ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE.getErrorCode(), e.getErrorCode());

        e = assertThrows(NopException.class,
                () -> LedgerStateMachine.requireHistoryTransition(VERSION, "BOGUS", LedgerStates.RUNNING, false));
        assertEquals(ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE.getErrorCode(), e.getErrorCode());
    }

    // ------------------------------------------------------------------
    // datetime column round trip
    // ------------------------------------------------------------------

    @Test
    void testDatetimeColumnsRoundTripThroughLedgerStore() {
        LocalDateTime installedOn = LocalDateTime.of(2026, 12, 22, 10, 30, 45, 123_000_000);

        NopDbMigrationHistory seed = pendingSeed("1.2.3");
        seed.setInstalledOn(installedOn);
        seed.setCreateTime(installedOn.plusMinutes(1));
        seed.setUpdateTime(installedOn.plusMinutes(2));
        store.insertHistoryIfAbsent(seed);

        NopDbMigrationHistory history = store.loadHistory("1.2.3");
        assertNotNull(history);
        assertEquals(installedOn, history.getInstalledOn());
        assertEquals(installedOn.plusMinutes(1), history.getCreateTime());
        assertEquals(installedOn.plusMinutes(2), history.getUpdateTime());

        NopDbMigrationChange change = newChangeRow("change-ts", 1, LedgerRunKind.APPLY, 1);
        change.setInstalledOn(installedOn);
        store.insertChange(change);

        NopDbMigrationChange loaded = store.loadChange(VERSION, 1, "change-ts");
        assertNotNull(loaded);
        assertEquals(installedOn, loaded.getInstalledOn());
    }

    // ------------------------------------------------------------------
    // fencing at the row level
    // ------------------------------------------------------------------

    @Test
    void testInsertIfAbsentHasExactlyOneWinner() throws Exception {
        List<Throwable> failures = new CopyOnWriteArrayList<>();
        runConcurrently(2, () -> {
            try {
                store.insertHistoryIfAbsent(pendingSeed("race-insert"));
            } catch (Throwable e) {
                failures.add(e);
            }
        });

        assertEquals(1, failures.size(), "exactly one insert may lose: " + failures);
        NopException e = (NopException) failures.get(0);
        assertEquals(ERR_DB_MIGRATION_CONCURRENT_MODIFICATION.getErrorCode(), e.getErrorCode());
        assertEquals(1, countHistoryRows("race-insert"), "the loser must not overwrite or duplicate the row");
    }

    @Test
    void testAttemptAllocationHasExactlyOneWinner() throws Exception {
        store.insertHistoryIfAbsent(pendingSeed("race-attempt"));

        List<Object> outcomes = new CopyOnWriteArrayList<>();
        runConcurrently(2, () -> {
            try {
                outcomes.add(store.beginApply("race-attempt", LedgerStates.PENDING, 0, false,
                        new LinkedHashMap<>()));
            } catch (Throwable e) {
                outcomes.add(e);
            }
        });

        assertEquals(1, outcomes.stream().filter(o -> o instanceof Integer).count(), "exactly one allocation wins");
        assertEquals(Integer.valueOf(1), outcomes.stream().filter(o -> o instanceof Integer).findFirst().orElseThrow());
        NopException e = (NopException) outcomes.stream().filter(o -> o instanceof Throwable).findFirst().orElseThrow();
        assertEquals(ERR_DB_MIGRATION_CONCURRENT_MODIFICATION.getErrorCode(), e.getErrorCode());

        NopDbMigrationHistory row = store.loadHistory("race-attempt");
        assertEquals(LedgerStates.RUNNING, row.getState());
        assertEquals(Integer.valueOf(1), row.getAttempt(), "the attempt sequence is advanced exactly once");
    }

    @Test
    void testSameStateTransitionHasExactlyOneWinner() throws Exception {
        store.insertHistoryIfAbsent(pendingSeed("race-finish"));
        int attempt = store.beginApply("race-finish", LedgerStates.PENDING, 0, false, new LinkedHashMap<>());

        List<Throwable> failures = new CopyOnWriteArrayList<>();
        AtomicInteger successes = new AtomicInteger();
        runConcurrently(2, () -> {
            try {
                store.finishApply("race-finish", attempt, LedgerStates.SUCCEEDED, 1L, null, null);
                successes.incrementAndGet();
            } catch (Throwable e) {
                failures.add(e);
            }
        });

        assertEquals(1, successes.get(), "exactly one conditional update may succeed");
        assertEquals(1, failures.size());
        assertEquals(ERR_DB_MIGRATION_CONCURRENT_MODIFICATION.getErrorCode(),
                ((NopException) failures.get(0)).getErrorCode());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("race-finish").getState());
    }

    // ------------------------------------------------------------------
    // attempt sequence and change-row relationship in the engine
    // ------------------------------------------------------------------

    @Test
    void testMarkRanKeepsTheSeedAttemptAndFencesOnIt() {
        store.insertHistoryIfAbsent(pendingSeed("mark-ran-1"));
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("checksum", "checksum-after-mark-ran");
        metadata.put("installedBy", "test");

        store.markRan("mark-ran-1", 0, metadata);

        NopDbMigrationHistory row = store.loadHistory("mark-ran-1");
        assertEquals(LedgerStates.MARKED_RAN, row.getState());
        assertEquals(Integer.valueOf(0), row.getAttempt(), "no APPLY attempt is allocated");
        assertEquals(LedgerRunKind.APPLY.name(), row.getAttemptKind());
        assertEquals(Integer.valueOf(0), row.getApplyAttempt());
        assertEquals("checksum-after-mark-ran", row.getChecksum(),
            "the current model checksum is saved in the same conditional update");
        assertTrue(store.loadChanges("mark-ran-1", 0).isEmpty(), "no change row is written");

        // the conditional update is fenced by PENDING + attempt: a second write is a
        // typed conflict, never a retry or an overwrite
        NopException e = assertThrows(NopException.class,
            () -> store.markRan("mark-ran-1", 0, metadata));
        assertEquals(ERR_DB_MIGRATION_CONCURRENT_MODIFICATION.getErrorCode(), e.getErrorCode());
        assertEquals(LedgerStates.MARKED_RAN, store.loadHistory("mark-ran-1").getState());
    }

    @Test
    void testMarkRanFencesOnTheExpectedAttempt() {
        NopDbMigrationHistory seed = pendingSeed("mark-ran-2");
        seed.setAttempt(2);
        store.insertHistoryIfAbsent(seed);

        NopException e = assertThrows(NopException.class,
            () -> store.markRan("mark-ran-2", 1, new LinkedHashMap<>()));
        assertEquals(ERR_DB_MIGRATION_CONCURRENT_MODIFICATION.getErrorCode(), e.getErrorCode());
        assertEquals(LedgerStates.PENDING, store.loadHistory("mark-ran-2").getState(),
            "the failed conditional update never changes the row");
        assertEquals(Integer.valueOf(2), store.loadHistory("mark-ran-2").getAttempt());
    }

    @Test
    void testAttemptSequenceApplyRollbackApply() {
        DbMigrationModel migration = newMigration(VERSION, "attempt sequence",
                List.of(sqlChange("c1", "CREATE TABLE probe_attempt_t (id INT)")),
                List.of(sqlChange("r1", "DROP TABLE probe_attempt_t")));

        newEngine().migrate(newContext(Collections.singletonList(migration)));
        NopDbMigrationHistory afterApply = store.loadHistory(VERSION);
        assertEquals(LedgerStates.SUCCEEDED, afterApply.getState());
        assertEquals(Integer.valueOf(1), afterApply.getAttempt());
        assertEquals(LedgerRunKind.APPLY.name(), afterApply.getAttemptKind());
        assertEquals(Integer.valueOf(1), afterApply.getApplyAttempt());

        newEngine().rollback(migration, newContext(Collections.singletonList(migration)));
        NopDbMigrationHistory afterRollback = store.loadHistory(VERSION);
        assertEquals(LedgerStates.ROLLED_BACK, afterRollback.getState());
        assertEquals(Integer.valueOf(2), afterRollback.getAttempt());
        assertEquals(LedgerRunKind.ROLLBACK.name(), afterRollback.getAttemptKind());
        assertEquals(Integer.valueOf(1), afterRollback.getApplyAttempt(),
                "the compensated forward attempt is preserved");

        newEngine().migrate(newContext(Collections.singletonList(migration)));
        NopDbMigrationHistory afterSecondApply = store.loadHistory(VERSION);
        assertEquals(LedgerStates.SUCCEEDED, afterSecondApply.getState());
        assertEquals(Integer.valueOf(3), afterSecondApply.getAttempt());
        assertEquals(LedgerRunKind.APPLY.name(), afterSecondApply.getAttemptKind());
        assertEquals(Integer.valueOf(3), afterSecondApply.getApplyAttempt());

        assertEquals(Set.of(1, 2, 3), Set.of(afterApply.getAttempt(), afterRollback.getAttempt(),
                afterSecondApply.getAttempt()), "every run gets a distinct attempt");
    }

    @Test
    void testThreeWayChangeRowRelationship() {
        DbMigrationModel migration = newMigration(VERSION, "relationship",
                List.of(sqlChange("c1", "CREATE TABLE probe_rel_t (id INT)")),
                List.of(sqlChange("r1", "DROP TABLE probe_rel_t")));

        newEngine().migrate(newContext(Collections.singletonList(migration)));
        newEngine().rollback(migration, newContext(Collections.singletonList(migration)));

        List<NopDbMigrationChange> applyRows = store.loadChanges(VERSION, 1);
        assertEquals(1, applyRows.size());
        for (NopDbMigrationChange row : applyRows) {
            assertEquals(LedgerRunKind.APPLY.name(), row.getRunKind());
            assertEquals(row.getAttempt(), row.getApplyAttempt(),
                    "a forward row applies itself: apply_attempt = attempt");
            assertEquals(Integer.valueOf(2), row.getCompensatedByAttempt(),
                    "a compensated forward row points at the rollback attempt");
            assertEquals(LedgerStates.COMPENSATED, row.getState());
        }

        List<NopDbMigrationChange> rollbackRows = store.loadChanges(VERSION, 2);
        assertEquals(1, rollbackRows.size());
        for (NopDbMigrationChange row : rollbackRows) {
            assertEquals(LedgerRunKind.ROLLBACK.name(), row.getRunKind());
            assertEquals(Integer.valueOf(2), row.getAttempt());
            assertEquals(Integer.valueOf(1), row.getApplyAttempt(),
                    "a rollback row points at the forward attempt it compensates");
            assertNull(row.getCompensatedByAttempt());
        }

        for (int attempt : List.of(1, 2)) {
            for (NopDbMigrationChange row : store.loadChanges(VERSION, attempt)) {
                if (row.getCompensatedByAttempt() != null) {
                    assertTrue(LedgerRunKind.APPLY.name().equals(row.getRunKind())
                                    && LedgerStates.COMPENSATED.equals(row.getState()),
                            "compensated_by_attempt may only appear on a successfully compensated forward row");
                }
            }
        }
    }

    @Test
    void testRollbackKeepsForwardChangeRows() {
        DbMigrationModel migration = newMigration(VERSION, "keep rows",
                List.of(sqlChange("c1", "CREATE TABLE probe_keep_t (id INT)")),
                List.of(sqlChange("r1", "DROP TABLE probe_keep_t")));

        newEngine().migrate(newContext(Collections.singletonList(migration)));
        NopDbMigrationChange before = store.loadChanges(VERSION, 1).get(0);

        newEngine().rollback(migration, newContext(Collections.singletonList(migration)));

        NopDbMigrationChange after = store.loadChange(VERSION, before.getAttempt(), before.getChangeId());
        assertNotNull(after, "rollback never deletes forward change rows");
        assertEquals(before.getChangeId(), after.getChangeId());
        assertEquals(before.getAttempt(), after.getAttempt());
        assertEquals(before.getRunKind(), after.getRunKind());
        assertEquals(before.getApplyAttempt(), after.getApplyAttempt());
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory(VERSION).getState());
    }

    @Test
    void testRepeatableRollbackOnlyCompensatesLatestAttempt() {
        executeSql("CREATE TABLE rep_log (id INT PRIMARY KEY)");
        DbMigrationModel migration = newMigration("R__rep", "repeatable",
                List.of(sqlChange("c1", "INSERT INTO rep_log VALUES (1)")),
                List.of(sqlChange("r1", "DELETE FROM rep_log WHERE id = 1")));

        newEngine().migrate(newContext(Collections.singletonList(migration)));
        // different content -> checksum mismatch -> repeatable re-run
        DbMigrationModel changed = newMigration("R__rep", "repeatable",
                List.of(sqlChange("c1", "INSERT INTO rep_log VALUES (2)")),
                List.of(sqlChange("r1", "DELETE FROM rep_log WHERE id = 2")));
        newEngine().migrate(newContext(Collections.singletonList(changed)));

        NopDbMigrationHistory beforeRollback = store.loadHistory("R__rep");
        assertEquals(Integer.valueOf(2), beforeRollback.getAttempt());

        newEngine().rollback(changed, newContext(Collections.singletonList(changed)));

        for (NopDbMigrationChange row : store.loadChanges("R__rep", 1)) {
            assertEquals(LedgerStates.SUCCEEDED, row.getState(),
                    "an earlier repeatable attempt is audit only and never compensated");
            assertNull(row.getCompensatedByAttempt());
        }
        for (NopDbMigrationChange row : store.loadChanges("R__rep", 2)) {
            assertEquals(LedgerStates.COMPENSATED, row.getState());
            assertEquals(Integer.valueOf(3), row.getCompensatedByAttempt());
        }
        NopDbMigrationHistory afterRollback = store.loadHistory("R__rep");
        assertEquals(Integer.valueOf(3), afterRollback.getAttempt());
        assertEquals(LedgerRunKind.ROLLBACK.name(), afterRollback.getAttemptKind());
    }

    // ------------------------------------------------------------------
    // rollback rejection and failure
    // ------------------------------------------------------------------

    @Test
    void testSecondRollbackAfterRolledBackIsRejected() {
        DbMigrationModel migration = newMigration(VERSION, "double rollback",
                List.of(sqlChange("c1", "CREATE TABLE probe_double_t (id INT)")),
                List.of(sqlChange("r1", "DROP TABLE probe_double_t")));

        MigrationContext context = newContext(Collections.singletonList(migration));
        newEngine().migrate(context);
        newEngine().rollback(migration, newContext(Collections.singletonList(migration)));

        NopException e = assertThrows(NopException.class,
                () -> newEngine().rollback(migration, newContext(Collections.singletonList(migration))));
        assertEquals(ERR_DB_MIGRATION_INVALID_STATE_TRANSITION.getErrorCode(), e.getErrorCode(),
                "a second rollback is a typed rejection, not a silent no-op");
    }

    @Test
    void testRollbackWithoutAppliedAttemptIsRejected() {
        DbMigrationModel migration = newMigration(VERSION, "never applied",
                List.of(sqlChange("c1", "CREATE TABLE probe_never_t (id INT)")),
                List.of(sqlChange("r1", "DROP TABLE probe_never_t")));

        NopException e = assertThrows(NopException.class,
                () -> newEngine().rollback(migration, newContext(Collections.singletonList(migration))));
        assertEquals(ERR_DB_MIGRATION_ROLLBACK_WITHOUT_APPLIED_ATTEMPT.getErrorCode(), e.getErrorCode());
        assertFalse(tableExists("probe_never_t"), "no inverse operation may run without an applied attempt");
    }

    @Test
    void testRollbackFailureSetsDirtyAndRejectsSecondRollback() {
        DbMigrationModel migration = newMigration(VERSION, "rollback failure",
                List.of(sqlChange("c1", "CREATE TABLE probe_fail_t (id INT)")),
                List.of(sqlChange("r-fail", "DROP TABLE no_such_table")));

        newEngine().migrate(newContext(Collections.singletonList(migration)));

        MigrationContext rollbackContext = newContext(Collections.singletonList(migration));
        rollbackContext.setFailFast(false);
        MigrationResult result = newEngine().rollback(migration, rollbackContext);

        NopDbMigrationHistory history = store.loadHistory(VERSION);
        assertEquals(LedgerStates.DIRTY, history.getState());
        assertEquals(Integer.valueOf(2), history.getAttempt());
        assertEquals(LedgerRunKind.ROLLBACK.name(), history.getAttemptKind());

        NopDbMigrationChange forward = store.loadChanges(VERSION, 1).get(0);
        assertEquals(LedgerStates.COMPENSATION_FAILED, forward.getState());
        assertNull(forward.getCompensatedByAttempt(),
                "a failed compensation never writes compensated_by_attempt");

        NopDbMigrationChange inverse = store.loadChanges(VERSION, 2).get(0);
        assertEquals(LedgerRunKind.ROLLBACK.name(), inverse.getRunKind());
        assertEquals(LedgerStates.FAILED, inverse.getState());

        assertFalse(result.isSuccess());
        NopException e = assertThrows(NopException.class,
                () -> newEngine().rollback(migration, newContext(Collections.singletonList(migration))));
        assertEquals(ERR_DB_MIGRATION_INVALID_STATE_TRANSITION.getErrorCode(), e.getErrorCode(),
                "DIRTY is repaired, never rolled back implicitly");
    }

    @Test
    void testCompensationFailureRetriedInNewAttemptAtChangeLevel() {
        // The retry itself only belongs to a repair entry point (not implemented here);
        // this verifies the change-level transition it will use.
        NopDbMigrationChange forward = newChangeRow("c1", 1, LedgerRunKind.APPLY, 1);
        forward.setState(LedgerStates.SUCCEEDED);
        store.insertChange(forward);

        assertTrue(store.markCompensationFailed(forward));
        assertEquals(LedgerStates.COMPENSATION_FAILED, forward.getState());
        assertNull(forward.getCompensatedByAttempt());

        // a new rollback attempt retries the inverse and succeeds
        store.markCompensated(forward, 9);
        assertEquals(LedgerStates.COMPENSATED, forward.getState());
        assertEquals(Integer.valueOf(9), forward.getCompensatedByAttempt());

        NopDbMigrationChange reloaded = store.loadChange(VERSION, 1, "c1");
        assertEquals(LedgerStates.COMPENSATED, reloaded.getState());
        assertEquals(Integer.valueOf(9), reloaded.getCompensatedByAttempt());
    }

    @Test
    void testUnknownHistoryStateInDbIsRejected() {
        DbMigrationModel migration = newMigration(VERSION, "unknown state",
                List.of(sqlChange("c1", "CREATE TABLE probe_unknown_t (id INT)")), null);

        newEngine().migrate(newContext(Collections.singletonList(migration)));
        executeSql("UPDATE " + MigrationLedgerModel.HISTORY_TABLE_NAME
                + " SET state = 'BOGUS' WHERE version = '" + VERSION + "'");

        NopException e = assertThrows(NopException.class,
                () -> newEngine().migrate(newContext(Collections.singletonList(migration))));
        assertEquals(ERR_DB_MIGRATION_LEDGER_INCONSISTENT.getErrorCode(), e.getErrorCode(),
                "an unknown state token is never treated as 'not applied'; the residual scan "
                        + "reports it as a ledger inconsistency (R0)");
    }

    // ------------------------------------------------------------------
    // apply outcome rows
    // ------------------------------------------------------------------

    @Test
    void testSuccessfulApplyRecordsOneSucceededRowPerChange() {
        DbMigrationModel migration = newMigration(VERSION, "two changes",
                List.of(sqlChange("c1", "CREATE TABLE probe_ok_a (id INT)"),
                        sqlChange("c2", "CREATE TABLE probe_ok_b (id INT)")), null);

        MigrationResult result = newEngine().migrate(newContext(Collections.singletonList(migration)));

        assertTrue(result.isSuccess());
        NopDbMigrationHistory history = store.loadHistory(VERSION);
        assertEquals(LedgerStates.SUCCEEDED, history.getState());

        List<NopDbMigrationChange> rows = store.loadChanges(VERSION, 1);
        assertEquals(2, rows.size(), "one change row per executed change");
        for (NopDbMigrationChange row : rows) {
            assertEquals(LedgerStates.SUCCEEDED, row.getState());
            assertEquals(LedgerRunKind.APPLY.name(), row.getRunKind());
            assertEquals(LedgerChecksumVersions.V2, row.getChecksumVersion());
            assertNotNull(row.getChecksum());
        }
    }

    @Test
    void testFailedApplyAfterPrefixIsDirtyWithSkippedRest() {
        DbMigrationModel migration = newMigration(VERSION, "partial",
                List.of(sqlChange("c1", "CREATE TABLE probe_partial_t (id INT)"),
                        invalidChange("c2"),
                        sqlChange("c3", "CREATE TABLE probe_never_executed_t (id INT)")), null);

        MigrationContext context = newContext(Collections.singletonList(migration));
        context.setFailFast(false);
        assertThrows(NopException.class, () -> newEngine().migrate(context),
                "a succeeded prefix means a partial database change: DIRTY always stops the command");

        assertEquals(LedgerStates.DIRTY, store.loadHistory(VERSION).getState());

        List<NopDbMigrationChange> rows = store.loadChanges(VERSION, 1);
        assertEquals(3, rows.size());
        assertEquals(LedgerStates.SUCCEEDED, rows.get(0).getState());
        assertEquals(LedgerStates.FAILED, rows.get(1).getState());
        assertEquals(LedgerStates.SKIPPED, rows.get(2).getState());
        assertFalse(tableExists("probe_never_executed_t"));
    }

    @Test
    void testFailedApplyWithoutPrefixIsFailed() {
        DbMigrationModel migration = newMigration(VERSION, "first change fails",
                List.of(invalidChange("c1"),
                        sqlChange("c2", "CREATE TABLE probe_after_fail_t (id INT)")), null);

        MigrationContext context = newContext(Collections.singletonList(migration));
        context.setFailFast(false);
        newEngine().migrate(context);

        assertEquals(LedgerStates.FAILED, store.loadHistory(VERSION).getState());
        List<NopDbMigrationChange> rows = store.loadChanges(VERSION, 1);
        assertEquals(LedgerStates.FAILED, rows.get(0).getState());
        assertEquals(LedgerStates.SKIPPED, rows.get(1).getState());
    }

    // ------------------------------------------------------------------
    // end-to-end and concurrency
    // ------------------------------------------------------------------

    @Test
    void testEndToEndMigrateRollbackMigrate() {
        DbMigrationModel migration = newMigration(VERSION, "e2e",
                List.of(sqlChange("c1", "CREATE TABLE probe_e2e_t (id INT)")),
                List.of(sqlChange("r1", "DROP TABLE probe_e2e_t")));

        newEngine().migrate(newContext(Collections.singletonList(migration)));
        assertTrue(tableExists("probe_e2e_t"));

        newEngine().rollback(migration, newContext(Collections.singletonList(migration)));
        assertFalse(tableExists("probe_e2e_t"));
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory(VERSION).getState());

        newEngine().migrate(newContext(Collections.singletonList(migration)));
        assertTrue(tableExists("probe_e2e_t"));
        NopDbMigrationHistory history = store.loadHistory(VERSION);
        assertEquals(LedgerStates.SUCCEEDED, history.getState());
        assertEquals(Integer.valueOf(3), history.getAttempt());
    }

    @Test
    void testConcurrentMigrateExecutesChangeOnce() throws Exception {
        CountDownLatch probeEntered = new CountDownLatch(1);
        CountDownLatch releaseProbe = new CountDownLatch(1);
        AtomicInteger executions = new AtomicInteger();

        MigrationEngine engine = newEngine();
        engine.registerExecutor("probe", (change, context, dialect) -> {
            executions.incrementAndGet();
            probeEntered.countDown();
            try {
                releaseProbe.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        CreateTableChange probe = new CreateTableChange();
        probe.setId("probe-1");
        probe.setType("probe");
        DbMigrationModel migration = newMigration(VERSION, "concurrent",
                List.of(probe), null);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // This case proves the fencing second line of defense: the command-level
            // migration lock is deliberately isolated (non-excluding manager) so both
            // participants enter concurrently. The command lock's own concurrency evidence
            // is WI4's two-process case.
            NonExcludingLockManager lockManager = new NonExcludingLockManager();
            Future<MigrationResult> first = pool.submit(() -> {
                MigrationContext context = newContext(Collections.singletonList(migration));
                context.setLockManager(lockManager);
                return engine.migrate(context);
            });
            assertTrue(probeEntered.await(30, TimeUnit.SECONDS), "the winner must reach the change");

            Future<MigrationResult> second = pool.submit(() -> {
                MigrationContext context = newContext(Collections.singletonList(migration));
                context.setLockManager(lockManager);
                return engine.migrate(context);
            });
            ExecutionException conflict = assertThrows(ExecutionException.class,
                    () -> second.get(30, TimeUnit.SECONDS));
            assertTrue(conflict.getCause() instanceof NopException, "the loser exits typed");
            assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(),
                    ((NopException) conflict.getCause()).getErrorCode(),
                    "the loser sees the residual RUNNING row as a blocking dirty state");

            releaseProbe.countDown();
            // Phase 3 recovery fenced the still-RUNNING attempt: the unprovable residue was
            // marked DIRTY, so the in-flight process can no longer commit its history row.
            ExecutionException fenced = assertThrows(ExecutionException.class,
                    () -> first.get(30, TimeUnit.SECONDS));
            assertEquals(ERR_DB_MIGRATION_CONCURRENT_MODIFICATION.getErrorCode(),
                    ((NopException) fenced.getCause()).getErrorCode(),
                    "the recovery write makes the stale history write fail typed");
        } finally {
            releaseProbe.countDown();
            pool.shutdown();
        }

        assertEquals(1, executions.get(), "the migration must not execute twice");
        assertEquals(LedgerStates.DIRTY, store.loadHistory(VERSION).getState(),
                "the loser could not prove the RUNNING change safe, so it marked DIRTY");
    }

    // ------------------------------------------------------------------
    // wiring: model-driven SQL, no legacy upsert
    // ------------------------------------------------------------------

    @Test
    void testLedgerSqlIsModelDrivenAndEngineDoesNotUseLegacyUpsert() {
        List<SQL> captured = new CopyOnWriteArrayList<>();
        IJdbcTemplate capturing = capturingTemplate(captured);

        DbMigrationModel migration = newMigration(VERSION, "wiring",
                List.of(sqlChange("c1", "CREATE TABLE probe_wiring_t (id INT)")),
                List.of(sqlChange("r1", "DROP TABLE probe_wiring_t")));

        MigrationContext context = newContext(capturing, Collections.singletonList(migration));
        newEngine().migrate(context);
        newEngine().rollback(migration, newContext(capturing, Collections.singletonList(migration)));

        Set<String> historyColumns = columnCodes(MigrationLedgerModel.HISTORY_TABLE_NAME);
        Set<String> changeColumns = columnCodes(MigrationLedgerModel.CHANGE_TABLE_NAME);
        // the before-image columns (especially the content CLOB) are deliberately excluded
        // from every standard projection: they are only reachable through the dedicated
        // before-image entries of the ledger store
        Set<String> beforeImageColumns = new HashSet<>();
        for (String prop : MigrationLedgerModel.CHANGE_BEFORE_IMAGE_PROPS) {
            beforeImageColumns.add(MigrationLedgerModel.columnCode(
                    store.getLedgerModel().getChangeEntity(), prop));
        }
        changeColumns.removeAll(beforeImageColumns);
        Set<String> historySeen = new HashSet<>();
        Set<String> changeSeen = new HashSet<>();

        for (SQL sql : captured) {
            String text = sql.getText().toUpperCase(Locale.ROOT);
            Set<String> tokens = tokens(text);

            assertFalse(tokens.contains("SUCCESS"), "the removed v1 success column must not be used: " + sql);

            String name = sql.getName();
            assertFalse("update-migration-record".equals(name) || "record-migration".equals(name)
                            || "record-migration-conflict-fallback".equals(name),
                    "the engine must not use the legacy upsert path: " + name);

            if (text.contains(MigrationLedgerModel.HISTORY_TABLE_NAME.toUpperCase(Locale.ROOT))) {
                tokens.retainAll(historyColumns);
                historySeen.addAll(tokens);
            } else if (text.contains(MigrationLedgerModel.CHANGE_TABLE_NAME.toUpperCase(Locale.ROOT))) {
                tokens.retainAll(changeColumns);
                changeSeen.addAll(tokens);
            }
        }

        assertEquals(historyColumns, historySeen,
                "every history column is referenced from IEntityModel metadata (no hand-written list)");
        assertEquals(changeColumns, changeSeen,
                "every standard change column is referenced from IEntityModel metadata "
                        + "(no hand-written list)");
        Set<String> beforeImageSeen = new HashSet<>(changeSeen);
        beforeImageSeen.retainAll(beforeImageColumns);
        assertEquals(Set.of(), beforeImageSeen,
                "the standard projection never reads a before-image column");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private MigrationEngine newEngine() {
        return new MigrationEngine();
    }

    private void bootstrap() {
        new MigrationHistoryManager(jdbcTemplate, QUERY_SPACE).ensureHistoryTableExists(dialect);
    }

    private NopDbMigrationHistory pendingSeed(String version) {
        NopDbMigrationHistory seed = store.getLedgerModel().newHistoryEntity();
        seed.setVersion(version);
        seed.setState(LedgerStates.PENDING);
        seed.setAttempt(0);
        seed.setAttemptKind(LedgerRunKind.APPLY.name());
        seed.setApplyAttempt(0);
        seed.setInstalledOn(LocalDateTime.now());
        return seed;
    }

    private NopDbMigrationChange newChangeRow(String changeId, int attempt, LedgerRunKind runKind,
                                              int applyAttempt) {
        NopDbMigrationChange row = store.getLedgerModel().newChangeEntity();
        row.setVersion(VERSION);
        row.setAttempt(attempt);
        row.setChangeId(changeId);
        row.setRunKind(runKind.name());
        row.setApplyAttempt(applyAttempt);
        row.setChangeOrder(0);
        row.setChangeType("sql");
        row.setChecksum("checksum-" + changeId);
        row.setChecksumVersion(LedgerChecksumVersions.V2);
        row.setInstalledOn(LocalDateTime.now());
        return row;
    }

    private MigrationContext newContext(List<DbMigrationModel> migrations) {
        return newContext(jdbcTemplate, migrations);
    }

    private MigrationContext newContext(IJdbcTemplate template, List<DbMigrationModel> migrations) {
        MigrationContext context = new MigrationContext();
        // this test deliberately uses the <sql> escape hatch / legacy SQL
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(template);
        context.setDialect(dialect);
        context.setQuerySpace(QUERY_SPACE);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(migrations);
        // the fixtures pair <sql> forward changes with explicit <sql> rollback entries:
        // a handler-level IMPOSSIBLE inverse needs the explicit destructive permission
        context.setAllowDestructiveRollback(true);
        return context;
    }

    private DbMigrationModel newMigration(String version, String description,
                                          List<DbChangeModel> changes, List<DbChangeModel> rollbackChanges) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription(description);
        migration.setChangeset(new ArrayList<>(changes));
        if (rollbackChanges != null) {
            RollbackDefinition rollback = new RollbackDefinition();
            rollback.setChanges(new ArrayList<>(rollbackChanges));
            migration.setRollback(rollback);
        }
        return migration;
    }

    private DbChangeModel sqlChange(String id, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setBody(body);
        return change;
    }

    private DbChangeModel invalidChange(String id) {
        CreateTableChange change = new CreateTableChange();
        change.setId(id);
        change.setType("invalidType");
        return change;
    }

    private int countHistoryRows(String version) {
        Long count = jdbcTemplate.findLong(SQL.begin()
                .sql("SELECT COUNT(*) FROM " + MigrationLedgerModel.HISTORY_TABLE_NAME + " WHERE version = ?",
                        version)
                .end(), 0L);
        return count == null ? 0 : count.intValue();
    }

    private Set<String> columnCodes(String tableName) {
        return store.getLedgerModel().getEntityByTableName(tableName).getColumns().stream()
                .map(column -> column.getCode().toUpperCase(Locale.ROOT))
                .collect(Collectors.toCollection(HashSet::new));
    }

    private static Set<String> tokens(String text) {
        Set<String> set = new HashSet<>();
        for (String token : text.split("[^A-Z0-9_]+")) {
            if (!token.isEmpty()) {
                set.add(token);
            }
        }
        return set;
    }

    private static void assertHistory(LedgerStateMachine.Support expected, String from, String to,
                                      boolean repeatable) {
        assertEquals(expected, LedgerStateMachine.historyTransition(from, to, repeatable),
                "history edge " + from + " -> " + to + " (repeatable=" + repeatable + ")");
    }

    private static void assertChange(LedgerStateMachine.Support expected, String from, String to) {
        assertEquals(expected, LedgerStateMachine.changeTransition(from, to),
                "change edge " + from + " -> " + to);
    }

    private void runConcurrently(int threads, Runnable action) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    go.await();
                    action.run();
                    return null;
                }));
            }
            go.countDown();
            for (Future<?> future : futures) {
                future.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdown();
        }
    }

    private IJdbcTemplate capturingTemplate(List<SQL> captured) {
        return (IJdbcTemplate) Proxy.newProxyInstance(
                IJdbcTemplate.class.getClassLoader(),
                new Class<?>[]{IJdbcTemplate.class},
                (proxy, method, args) -> {
                    if (args != null && args.length > 0 && args[0] instanceof SQL) {
                        String name = method.getName();
                        if (name.equals("executeUpdate") || name.equals("executeQuery") || name.equals("exists")) {
                            captured.add((SQL) args[0]);
                        }
                    }
                    try {
                        return method.invoke(jdbcTemplate, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }
}

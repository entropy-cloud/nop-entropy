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
import io.nop.core.initialize.CoreInitialization;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerModel;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbMigrationModel;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CHECKSUM_MISMATCH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CONCURRENT_MODIFICATION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNSUPPORTED_CHECKSUM_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE;
import static io.nop.db.migration.core.MigrationDecisionReason.ALREADY_APPLIED;
import static io.nop.db.migration.core.MigrationDecisionReason.BASELINE_TAKEOVER;
import static io.nop.db.migration.core.MigrationDecisionReason.LEDGER_ONLY;
import static io.nop.db.migration.core.MigrationDecisionReason.LEGACY_CHECKSUM_NOT_COMPARED;
import static io.nop.db.migration.core.MigrationDecisionReason.MARKED_RAN;
import static io.nop.db.migration.core.MigrationDecisionReason.PENDING;
import static io.nop.db.migration.core.MigrationDecisionReason.REPEATABLE_CHANGED;
import static io.nop.db.migration.core.MigrationDecisionReason.REPEATABLE_UNCHANGED;
import static io.nop.db.migration.core.MigrationDecisionReason.ROLLED_BACK_WOULD_RESET;
import static io.nop.db.migration.core.MigrationUnitDecision.Kind.ERROR;
import static io.nop.db.migration.core.MigrationUnitDecision.Kind.EXECUTE;
import static io.nop.db.migration.core.MigrationUnitDecision.Kind.SKIP;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The full unit decision (plan D2): every history state and every checksum state has exactly
 * one constructed case, the function is total over the known inputs, and the reason vocabulary
 * observed by the matrix is pinned. The decision is pure: this test needs no database.
 */
class TestMigrationUnitDecider {

    @BeforeAll
    static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    private static final String V1 = "V1.0.0__create_user";
    private static final String V2 = "V2.0.0__create_order";
    private static final String R1 = "R__view";

    @Test
    void testEveryHistoryStateHasExactlyOneDecision() {
        DbMigrationModel migration = migration(V1);
        for (String state : List.of(LedgerStates.PENDING, LedgerStates.RUNNING,
                LedgerStates.SUCCEEDED, LedgerStates.FAILED, LedgerStates.DIRTY,
                LedgerStates.MARKED_RAN, LedgerStates.ROLLING_BACK, LedgerStates.ROLLED_BACK)) {
            MigrationUnitDecision decision = MigrationUnitDecider.decide(
                    row(V1, state, checksumOf(migration)), migration, false);
            assertNotNull(decision, state);
            assertNotNull(decision.getKind(), state);
            assertEquals(1, kindsOf(decision), "exactly one outcome for " + state);
        }
    }

    @Test
    void testNoRowIsExecutePending() {
        MigrationUnitDecision decision = MigrationUnitDecider.decide(null, migration(V1), false);

        assertEquals(EXECUTE, decision.getKind());
        assertEquals(PENDING, decision.getReason());
    }

    @Test
    void testPendingIsExecute() {
        MigrationUnitDecision decision = MigrationUnitDecider.decide(
                row(V1, LedgerStates.PENDING, null), migration(V1), false);

        assertEquals(EXECUTE, decision.getKind());
        assertEquals(PENDING, decision.getReason());
    }

    @Test
    void testMarkedRanIsSkipped() {
        MigrationUnitDecision decision = MigrationUnitDecider.decide(
                row(V1, LedgerStates.MARKED_RAN, null), migration(V1), false);

        assertEquals(SKIP, decision.getKind());
        assertEquals(MARKED_RAN, decision.getReason());
    }

    @Test
    void testBaselineRowIsTakenOver() {
        NopDbMigrationHistory row = row(V1, LedgerStates.MARKED_RAN, null);
        row.setBaseline(Boolean.TRUE);

        MigrationUnitDecision decision = MigrationUnitDecider.decide(row, migration(V1), false);

        assertEquals(SKIP, decision.getKind());
        assertEquals(BASELINE_TAKEOVER, decision.getReason(),
                "a baseline row was applied by takeover, not executed");
    }

    @Test
    void testAppliedWithMatchingChecksumSkips() {
        DbMigrationModel migration = migration(V1);

        MigrationUnitDecision versioned = MigrationUnitDecider.decide(
                row(V1, LedgerStates.SUCCEEDED, checksumOf(migration)), migration, false);
        MigrationUnitDecision repeatable = MigrationUnitDecider.decide(
                row(R1, LedgerStates.SUCCEEDED, checksumOf(migration(R1))), migration(R1), true);

        assertEquals(SKIP, versioned.getKind());
        assertEquals(ALREADY_APPLIED, versioned.getReason());
        assertEquals(SKIP, repeatable.getKind());
        assertEquals(REPEATABLE_UNCHANGED, repeatable.getReason());
    }

    @Test
    void testRepeatableWithChangedChecksumReruns() {
        DbMigrationModel migration = migration(R1);

        MigrationUnitDecision decision = MigrationUnitDecider.decide(
                row(R1, LedgerStates.SUCCEEDED, "stale-checksum"), migration, true);

        assertEquals(EXECUTE, decision.getKind());
        assertEquals(REPEATABLE_CHANGED, decision.getReason(),
                "a changed repeatable migration is a rerun signal, not a failure");
    }

    @Test
    void testVersionedChecksumMismatchIsAHardError() {
        DbMigrationModel migration = migration(V1);

        MigrationUnitDecision decision = MigrationUnitDecider.decide(
                row(V1, LedgerStates.SUCCEEDED, "stale-checksum"), migration, false);

        assertEquals(ERROR, decision.getKind());
        assertEquals(ERR_DB_MIGRATION_CHECKSUM_MISMATCH, decision.getErrorCode());
    }

    @Test
    void testLegacyChecksumIsNotCompared() {
        DbMigrationModel migration = migration(V1);
        NopDbMigrationHistory row = row(V1, LedgerStates.SUCCEEDED, "legacy");
        row.setChecksumVersion("LEGACY_UNKNOWN");

        MigrationUnitDecision decision = MigrationUnitDecider.decide(row, migration, false);

        assertEquals(SKIP, decision.getKind());
        assertEquals(LEGACY_CHECKSUM_NOT_COMPARED, decision.getReason());
    }

    @Test
    void testUnsupportedChecksumVersionIsATypedError() {
        DbMigrationModel migration = migration(V1);
        NopDbMigrationHistory row = row(V1, LedgerStates.SUCCEEDED, "whatever");
        row.setChecksumVersion("NO_SUCH_ALGORITHM");

        MigrationUnitDecision decision = MigrationUnitDecider.decide(row, migration, false);

        assertEquals(ERROR, decision.getKind());
        assertEquals(ERR_DB_MIGRATION_UNSUPPORTED_CHECKSUM_VERSION, decision.getErrorCode());
    }

    @Test
    void testRunningAndRollingBackAreErrors() {
        MigrationUnitDecision running = MigrationUnitDecider.decide(
                row(V1, LedgerStates.RUNNING, null), migration(V1), false);
        MigrationUnitDecision rollingBack = MigrationUnitDecider.decide(
                row(V1, LedgerStates.ROLLING_BACK, null), migration(V1), false);

        assertEquals(ERROR, running.getKind());
        assertEquals(ERR_DB_MIGRATION_CONCURRENT_MODIFICATION, running.getErrorCode());
        assertEquals(ERROR, rollingBack.getKind());
        assertEquals(ERR_DB_MIGRATION_CONCURRENT_MODIFICATION, rollingBack.getErrorCode());
    }

    @Test
    void testFailedAndDirtyAreUnsupportedTransitions() {
        for (String state : List.of(LedgerStates.FAILED, LedgerStates.DIRTY)) {
            MigrationUnitDecision decision = MigrationUnitDecider.decide(
                    row(V1, state, null), migration(V1), false);
            assertEquals(ERROR, decision.getKind(), state);
            assertEquals(ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION, decision.getErrorCode(), state);
        }
    }

    @Test
    void testRolledBackWouldReset() {
        MigrationUnitDecision decision = MigrationUnitDecider.decide(
                row(V1, LedgerStates.ROLLED_BACK, null), migration(V1), false);

        assertEquals(EXECUTE, decision.getKind());
        assertEquals(ROLLED_BACK_WOULD_RESET, decision.getReason());
    }

    @Test
    void testLedgerOnlyVersionIsSkipped() {
        for (String state : List.of(LedgerStates.PENDING, LedgerStates.SUCCEEDED,
                LedgerStates.FAILED, LedgerStates.DIRTY, LedgerStates.RUNNING,
                LedgerStates.MARKED_RAN, LedgerStates.ROLLING_BACK, LedgerStates.ROLLED_BACK)) {
            MigrationUnitDecision decision = MigrationUnitDecider.decide(row(V2, state, null), null, false);
            assertEquals(SKIP, decision.getKind(), state);
            assertEquals(LEDGER_ONLY, decision.getReason(), state);
        }
    }

    @Test
    void testUnknownTokenIsATypedFailureNeverADefaultBranch() {
        NopException error = assertThrows(NopException.class, () -> MigrationUnitDecider.decide(
                row(V1, "BOGUS", null), migration(V1), false));

        assertEquals(ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE.getErrorCode(), error.getErrorCode());
    }

    @Test
    void testDecisionReasonsCoverTheWholeUnitVocabulary() {
        Set<MigrationDecisionReason> observed = EnumSet.noneOf(MigrationDecisionReason.class);
        List<DbMigrationModel> models = List.of(migration(V1), migration(R1));
        for (DbMigrationModel migration : models) {
            boolean repeatable = MigrationVersionComparator.isRepeatable(migration.getVersion());
            for (String state : List.of(LedgerStates.PENDING, LedgerStates.RUNNING,
                    LedgerStates.SUCCEEDED, LedgerStates.FAILED, LedgerStates.DIRTY,
                    LedgerStates.MARKED_RAN, LedgerStates.ROLLING_BACK, LedgerStates.ROLLED_BACK)) {
                for (String checksum : List.of(checksumOf(migration), "stale-checksum")) {
                    MigrationUnitDecision decision = MigrationUnitDecider.decide(
                            row(migration.getVersion(), state, checksum), migration, repeatable);
                    if (decision.getReason() != null) {
                        observed.add(decision.getReason());
                    }
                }
            }
            NopDbMigrationHistory legacy = row(migration.getVersion(), LedgerStates.SUCCEEDED, "x");
            legacy.setChecksumVersion("LEGACY_UNKNOWN");
            observed.add(MigrationUnitDecider.decide(legacy, migration, repeatable).getReason());
        }
        NopDbMigrationHistory baseline = row(V1, LedgerStates.MARKED_RAN, null);
        baseline.setBaseline(Boolean.TRUE);
        observed.add(MigrationUnitDecider.decide(baseline, migration(V1), false).getReason());
        observed.add(MigrationUnitDecider.decide(null, migration(V1), false).getReason());
        observed.add(MigrationUnitDecider.decide(row(V2, LedgerStates.PENDING, null), null, false).getReason());

        assertEquals(EnumSet.of(PENDING, REPEATABLE_CHANGED, ROLLED_BACK_WOULD_RESET,
                REPEATABLE_UNCHANGED, ALREADY_APPLIED, LEGACY_CHECKSUM_NOT_COMPARED, MARKED_RAN,
                BASELINE_TAKEOVER, LEDGER_ONLY), observed,
                "every unit-decision reason is reachable and no other reason is produced");
    }

    private static int kindsOf(MigrationUnitDecision decision) {
        int count = 0;
        if (decision.isExecute()) {
            count++;
        }
        if (decision.isSkip()) {
            count++;
        }
        if (decision.isError()) {
            count++;
        }
        return count;
    }

    static DbMigrationModel migration(String version) {
        CreateTableChange change = new CreateTableChange();
        change.setId("c-" + version);
        change.setType("createTable");
        change.setName("t_" + version.replaceAll("[^A-Za-z0-9]", "_"));
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.INTEGER);
        column.setPrimaryKey(true);
        column.setNullable(false);
        change.setColumns(new ArrayList<>(List.of(column)));
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("migration " + version);
        migration.setChangeset(new ArrayList<>(Arrays.asList(change)));
        return migration;
    }

    static NopDbMigrationHistory row(String version, String state, String checksum) {
        NopDbMigrationHistory row = MigrationLedgerModel.load().newHistoryEntity();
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
        if (checksum != null) {
            row.setChecksum(checksum);
            row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        }
        return row;
    }

    static String checksumOf(DbMigrationModel migration) {
        return MigrationChecksumAlgorithms.checksum(
                MigrationChecksumAlgorithms.currentVersion(), migration);
    }
}

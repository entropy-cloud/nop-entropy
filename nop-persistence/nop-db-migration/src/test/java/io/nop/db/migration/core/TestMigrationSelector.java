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
import io.nop.db.migration.RunOnChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbMigrationModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CHECKSUM_MISMATCH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static io.nop.db.migration.core.MigrationDecisionReason.ALREADY_APPLIED;
import static io.nop.db.migration.core.MigrationDecisionReason.BASELINE_TAKEOVER;
import static io.nop.db.migration.core.MigrationDecisionReason.CONTEXT;
import static io.nop.db.migration.core.MigrationDecisionReason.IGNORED;
import static io.nop.db.migration.core.MigrationDecisionReason.LABEL;
import static io.nop.db.migration.core.MigrationDecisionReason.OUT_OF_ORDER_EXECUTE;
import static io.nop.db.migration.core.MigrationDecisionReason.OUT_OF_ORDER_FAIL;
import static io.nop.db.migration.core.MigrationDecisionReason.OUT_OF_ORDER_IGNORE;
import static io.nop.db.migration.core.MigrationDecisionReason.PENDING;
import static io.nop.db.migration.core.MigrationDecisionReason.RUN_ON_NEVER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The single selection (plan D1/R2-M1) wired into plan and migrate: filters, baseline
 * takeover, the unit decision and the three out-of-order policies, plus the parity probe
 * "the versions plan marks selected are exactly the versions migrate renders/executes".
 */
class TestMigrationSelector extends AbstractMigrationTestCase {

    private static final String QS = "default";
    private static final String V1 = "V1.0.0__one";
    private static final String V2 = "V2.0.0__two";
    private static final String V3 = "V3.0.0__three";
    private static final String R1 = "R__view";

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
    // filters
    // ------------------------------------------------------------------

    @Test
    void testEachFilterHasItsOwnReason() {
        DbMigrationModel ignored = migration(V1);
        ignored.setIgnore(true);
        assertSelection(ignored, context(), IGNORED);

        DbMigrationModel never = migration(V1);
        never.setRunOn(RunOnChange.NEVER);
        assertSelection(never, context(), RUN_ON_NEVER);

        DbMigrationModel contexted = migration(V1);
        contexted.setContexts("dev");
        MigrationContext prod = context();
        prod.setContext("prod");
        assertSelection(contexted, prod, CONTEXT);

        DbMigrationModel labeled = migration(V1);
        labeled.setLabels("a");
        MigrationContext otherLabel = context();
        otherLabel.setLabels(new ArrayList<>(List.of("b")));
        assertSelection(labeled, otherLabel, LABEL);

        DbMigrationModel plain = migration(V1);
        MigrationSelection selected = select(plain, context());
        assertTrue(selected.isSelected());
        assertEquals(MigrationDecisionReason.SELECTED, selected.getReason());
    }

    @Test
    void testBaselineTakeoverIsALoopSkip() {
        DbMigrationModel migration = migration(V1);
        MigrationContext context = context();
        context.setBaselineVersion("2.0.0");

        MigrationSelection selection = select(migration, context);

        assertFalse(selection.isSelected());
        assertEquals(BASELINE_TAKEOVER, selection.getReason());
        assertTrue(selection.isLoopSkip());
    }

    @Test
    void testAppliedVersionIsAUnitSkip() {
        bootstrapLedger();
        DbMigrationModel migration = migration(V1);
        seedApplied(V1, migration);

        MigrationSelection selection = select(migration, context());

        assertFalse(selection.isSelected());
        assertEquals(MigrationSelection.Disposition.UNIT, selection.getDisposition());
        assertEquals(ALREADY_APPLIED, selection.getDecision().getReason());
    }

    @Test
    void testOutOfOrderPolicySelectsOnlyExecute() {
        bootstrapLedger();
        DbMigrationModel higher = migration(V2);
        seedApplied(V2, higher);
        DbMigrationModel lower = migration(V1);

        MigrationContext fail = context(lower, higher);
        fail.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.FAIL);
        MigrationSelection failSelection = select(lower, fail);
        assertEquals(OUT_OF_ORDER_FAIL, failSelection.getReason());
        assertFalse(failSelection.isSelected());

        MigrationContext ignore = context(lower, higher);
        ignore.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.IGNORE);
        MigrationSelection ignoreSelection = select(lower, ignore);
        assertEquals(OUT_OF_ORDER_IGNORE, ignoreSelection.getReason());
        assertFalse(ignoreSelection.isSelected());

        MigrationContext execute = context(lower, higher);
        execute.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.EXECUTE);
        MigrationSelection executeSelection = select(lower, execute);
        assertEquals(OUT_OF_ORDER_EXECUTE, executeSelection.getReason());
        assertTrue(executeSelection.isSelected());
        assertEquals(MigrationSelection.Disposition.EXECUTE, executeSelection.getDisposition());
    }

    // ------------------------------------------------------------------
    // plan / migrate parity
    // ------------------------------------------------------------------

    @Test
    void testPlanSelectedSetEqualsMigrateExecutedSet() {
        bootstrapLedger();
        DbMigrationModel applied = migration(V2);
        seedApplied(V2, applied);
        DbMigrationModel ignored = migration("V4.0.0__ignored");
        ignored.setIgnore(true);
        List<DbMigrationModel> migrations = List.of(
                migration(V1), applied, migration(V3), ignored, migration(R1));

        MigrationContext planContext = context(migrations.toArray(new DbMigrationModel[0]));
        planContext.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.EXECUTE);
        MigrationPlanResult plan = engine.plan(planContext);
        Set<String> planned = new TreeSet<>();
        for (MigrationPlanEntry entry : plan.getEntries()) {
            if (entry.isSelected()) {
                planned.add(entry.getVersion());
            }
        }
        assertEquals(Set.of(V1, V3, R1), planned,
                "applied and filtered versions are not selected");

        RecordingEngine recording = new RecordingEngine();
        MigrationContext migrateContext = context(migrations.toArray(new DbMigrationModel[0]));
        migrateContext.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.EXECUTE);
        recording.migrate(migrateContext);

        assertEquals(planned, new TreeSet<>(recording.executedVersions()),
                "the single selection predicts exactly what migrate executes");
        assertEquals(List.of(V1, V3, R1), recording.executedVersions(),
                "and in migration order, repeatables last");
    }

    // ------------------------------------------------------------------
    // the unit decision against the real migrate
    // ------------------------------------------------------------------

    @Test
    void testChecksumMismatchIsAHardFailureWithTheSameErrorCode() {
        bootstrapLedger();
        DbMigrationModel migration = migration(V1);
        NopDbMigrationHistory row = history(V1, LedgerStates.SUCCEEDED);
        row.setChecksum("stale-checksum");
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        store.insertHistoryIfAbsent(row);

        MigrationUnitDecision decision = MigrationUnitDecider.decide(row, migration, false);
        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(migration)));

        assertEquals(MigrationUnitDecision.Kind.ERROR, decision.getKind());
        assertEquals(ERR_DB_MIGRATION_CHECKSUM_MISMATCH.getErrorCode(),
                decision.getErrorCode().getErrorCode());
        assertEquals(decision.getErrorCode().getErrorCode(), error.getErrorCode(),
                "the shared decision and the real migrate report the same error code");
        assertEquals(0, countRows("nop_db_migration_change"), "nothing executed");
    }

    @Test
    void testResidueGateOutranksTheUnitDecision() {
        bootstrapLedger();
        DbMigrationModel migration = migration(V1);
        store.insertHistoryIfAbsent(history(V1, LedgerStates.RUNNING));

        MigrationUnitDecision decision = MigrationUnitDecider.decide(
                store.loadHistory(V1), migration, false);
        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(migration)));

        assertEquals(MigrationUnitDecision.Kind.ERROR, decision.getKind());
        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode(),
                "a residue blocks the whole command before its unit decision runs");
    }

    @Test
    void testRolledBackVersionExecutesAgainInMigrate() {
        bootstrapLedger();
        DbMigrationModel migration = migration(V1);
        store.insertHistoryIfAbsent(history(V1, LedgerStates.ROLLED_BACK));
        assertEquals(MigrationUnitDecision.Kind.EXECUTE,
                MigrationUnitDecider.decide(store.loadHistory(V1), migration, false).getKind());

        engine.migrate(context(migration));

        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory(V1).getState());
        assertTrue(tableExists("t_V1_0_0__one"));
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private void assertSelection(DbMigrationModel migration, MigrationContext context,
                                 MigrationDecisionReason reason) {
        MigrationSelection selection = select(migration, context);
        assertFalse(selection.isSelected(), reason + " must not be selected");
        assertEquals(reason, selection.getReason());
        assertTrue(selection.isLoopSkip());
    }

    private MigrationSelection select(DbMigrationModel migration, MigrationContext context) {
        MigrationLedgerSnapshot snapshot = MigrationLedgerSnapshot.read(store,
                context.getMigrations(), context);
        return MigrationSelector.select(migration, snapshot, context);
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

    private void bootstrapLedger() {
        new MigrationHistoryManager(jdbcTemplate, QS).ensureHistoryTableExists(dialect);
    }

    private DbMigrationModel migration(String version) {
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

    private void seedApplied(String version, DbMigrationModel migration) {
        NopDbMigrationHistory row = history(version, LedgerStates.SUCCEEDED);
        row.setChecksum(MigrationChecksumAlgorithms.checksum(
                MigrationChecksumAlgorithms.currentVersion(), migration));
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        store.insertHistoryIfAbsent(row);
    }

    /** Records the version of every change the execution path really executes. */
    static final class RecordingEngine extends MigrationEngine {
        final List<String> executedChangeIds = new ArrayList<>();

        RecordingEngine() {
            // the execution-only seam: it records the executed change instead of running it
            registerExecutor("createTable", (change, context, dialect) ->
                    executedChangeIds.add(((io.nop.db.migration.model.IDbChange) change).getId()));
        }

        List<String> executedVersions() {
            List<String> versions = new ArrayList<>();
            for (String changeId : executedChangeIds) {
                versions.add(changeId.substring("c-".length()));
            }
            return versions;
        }
    }
}

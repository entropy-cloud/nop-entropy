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
import io.nop.core.lang.json.JsonTool;
import io.nop.core.lang.sql.SQL;
import io.nop.dataset.IDataRow;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.RunOnChange;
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

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EXISTING_SCHEMA_WITHOUT_LEDGER;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_VALIDATION_FAILED;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_BASELINE;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_FAKE;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_IGNORED;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_MARKED_RAN;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_OUT_OF_ORDER;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_OUT_OF_ORDER_EXECUTED;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_ROLLING_BACK;
import static io.nop.db.migration.core.MigrationInfoState.APPLIED;
import static io.nop.db.migration.core.MigrationInfoState.BASELINE;
import static io.nop.db.migration.core.MigrationInfoState.DIRTY;
import static io.nop.db.migration.core.MigrationInfoState.FAILED;
import static io.nop.db.migration.core.MigrationInfoState.FUTURE;
import static io.nop.db.migration.core.MigrationInfoState.IGNORED;
import static io.nop.db.migration.core.MigrationInfoState.MARKED_RAN;
import static io.nop.db.migration.core.MigrationInfoState.MISSING;
import static io.nop.db.migration.core.MigrationInfoState.PENDING;
import static io.nop.db.migration.core.MigrationInfoState.ROLLED_BACK;
import static io.nop.db.migration.core.MigrationInfoState.RUNNING;
import static io.nop.db.migration.core.MigrationProblem.Severity.ERROR;
import static io.nop.db.migration.core.MigrationProblem.Severity.WARN;
import static io.nop.db.migration.core.MigrationProblemCode.CHECKSUM_MISMATCH;
import static io.nop.db.migration.core.RepairOption.Kind.ALIGN_CHECKSUM;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The named cross-command journeys of plan Phase 7 (Scenarios A, B1, B2, B3, C): each one
 * drives the {@link MigrationEngine} facade end to end over H2 and asserts every state it
 * passes, not only the final table effect.
 *
 * <ul>
 *   <li>A: empty database -&gt; migrate -&gt; file changed -&gt; validate reports
 *       {@code CHECKSUM_MISMATCH} -&gt; repair align -&gt; validate clean.</li>
 *   <li>B1: existing schema -&gt; migrate rejects -&gt; baseline -&gt; migrate only the
 *       higher version -&gt; second migrate is a no-op.</li>
 *   <li>B2: V2 applied then V1 added -&gt; fail blocks, ignore skips with zero writes,
 *       execute runs and info marks it.</li>
 *   <li>B3: one mixed ledger -&gt; info derives every one of the twelve display states.</li>
 *   <li>C: fake apply -&gt; info -&gt; migrate no-op -&gt; changed file -&gt; fake cancel -&gt;
 *       real execution.</li>
 * </ul>
 */
class TestWi13EndToEndJourney extends AbstractMigrationTestCase {

    private static final String QS = "default";

    private static final String A_ORIGINAL = "/nop/db-migration/wi13/scenario-a/original";
    private static final String A_CHANGED = "/nop/db-migration/wi13/scenario-a/changed";
    private static final String B1_LOCATION = "/nop/db-migration/wi13/scenario-b1";
    private static final String B2_V2_ONLY = "/nop/db-migration/wi13/scenario-b2/v2-only";
    private static final String B2_BOTH = "/nop/db-migration/wi13/scenario-b2/both";
    private static final String C_ORIGINAL = "/nop/db-migration/wi13/scenario-c/original";
    private static final String C_CHANGED = "/nop/db-migration/wi13/scenario-c/changed";

    private static final String V1 = "V1.0.0__create_user";
    private static final String V2 = "V2.0.0__create_order";
    private static final String V3 = "V3.0.0__create_item";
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
    // Scenario A: diagnose, repair, clean
    // ------------------------------------------------------------------

    @Test
    void testScenarioA_DiagnoseChangeRepairAndClean() {
        MigrationResult migrated = engine.migrate(context(A_ORIGINAL));
        assertEquals(1, migrated.getExecutedCount());
        assertTrue(tableExists("wi13_account"));
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());

        // the file changed: same version, different content
        MigrationValidationResult drift = engine.validate(context(A_CHANGED));
        assertEquals(List.of(CHECKSUM_MISMATCH), codesOf(drift, "1.0.0"));
        assertEquals(ERROR, drift.getProblems(CHECKSUM_MISMATCH).get(0).getSeverity());
        assertEquals(List.of(ALIGN_CHECKSUM),
                drift.getProblems(CHECKSUM_MISMATCH).get(0).getRepairActions());
        assertTrue(drift.hasErrors());
        Map<String, Object> driftJson = JsonTool.parseMap(drift.toJson());
        assertEquals(1, driftJson.get("errorCount"), "the JSON form is parseable and structured");

        MigrationRepairResult repair = engine.repair(
                MigrationRepairRequest.of(ALIGN_CHECKSUM, "1.0.0").withConfirmation(),
                context(A_CHANGED));
        assertEquals(ALIGN_CHECKSUM, repair.getAction());
        assertEquals("1.0.0", repair.getVersion());

        MigrationValidationResult after = engine.validate(context(A_CHANGED));
        assertTrue(after.isClean(), after.toText());
        assertEquals(0, after.getErrorCount());
        assertEquals(0, after.getWarningCount());
    }

    // ------------------------------------------------------------------
    // Scenario B1: takeover of an existing schema
    // ------------------------------------------------------------------

    @Test
    void testScenarioB1_TakeOverAnExistingSchema() {
        // the existing database already has the table of 1.0.0 and no ledger
        executeSql("CREATE TABLE wi13_legacy (id INTEGER PRIMARY KEY)");

        NopException rejected = assertThrows(NopException.class,
                () -> engine.migrate(context(B1_LOCATION)));
        assertEquals(ERR_DB_MIGRATION_EXISTING_SCHEMA_WITHOUT_LEDGER.getErrorCode(),
                rejected.getErrorCode());
        assertFalse(tableExists("nop_db_migration_history"),
                "the takeover guard runs before the ledger bootstrap");

        engine.baseline("1.0.0", false, context(B1_LOCATION));
        NopDbMigrationHistory baseline = store.loadHistory("1.0.0");
        assertEquals(LedgerStates.MARKED_RAN, baseline.getState());
        assertEquals(Boolean.TRUE, baseline.getBaseline());

        MigrationResult first = engine.migrate(context(B1_LOCATION));
        assertEquals(1, first.getExecutedCount(), "only the version above the baseline runs");
        assertEquals(List.of("0.9.0"), first.getBaselineSkippedVersions(),
                "the pending migration below the baseline is reported as taken over");
        assertTrue(tableExists("wi13_after_baseline"));
        assertFalse(tableExists("wi13_pre_baseline"), "a below-baseline migration never executes");
        assertNull(store.loadHistory("0.9.0"), "a below-baseline migration never seeds a row");
        assertEquals(LedgerStates.MARKED_RAN, store.loadHistory("1.0.0").getState(),
                "the baseline row is never executed or rewritten");

        MigrationInfoResult info = engine.info(context(B1_LOCATION));
        assertEquals(BASELINE, info.getState("1.0.0"));
        assertEquals(APPLIED, info.getState("2.0.0"));

        int rows = countRows("nop_db_migration_history");
        MigrationResult second = engine.migrate(context(B1_LOCATION));
        assertEquals(0, second.getExecutedCount(), "the second migrate is a no-op");
        assertEquals(rows, countRows("nop_db_migration_history"));
    }

    // ------------------------------------------------------------------
    // Scenario B2: the three out-of-order policies
    // ------------------------------------------------------------------

    @Test
    void testScenarioB2_OutOfOrderFail() {
        MigrationContext context = appliedHigherThenLower();

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context));

        assertEquals(ERR_DB_MIGRATION_VALIDATION_FAILED.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(DbMigrationErrors.ARG_PROBLEM_CODES))
                .contains(MigrationProblemCode.OUT_OF_ORDER.name()));
        assertFalse(tableExists("wi13_first"), "fail executes nothing");
        assertNull(store.loadHistory("1.0.0"), "fail writes no seed row");
    }

    @Test
    void testScenarioB2_OutOfOrderIgnore() {
        MigrationContext context = appliedHigherThenLower();
        context.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.IGNORE);
        String ledger = ledgerFingerprint();

        MigrationResult result = engine.migrate(context);

        assertTrue(result.isSuccess());
        assertEquals(0, result.getExecutedCount());
        assertEquals(List.of("1.0.0"), result.getOutOfOrderSkippedVersions(),
                "the skipped version is a structured result, not a log line");
        assertFalse(tableExists("wi13_first"));
        assertEquals(ledger, ledgerFingerprint(), "ignore writes no ledger row");

        MigrationValidationResult validation = engine.validate(context);
        assertEquals(List.of(MigrationProblemCode.OUT_OF_ORDER), codesOf(validation, "1.0.0"));
        assertEquals(WARN, validation.getProblems(MigrationProblemCode.OUT_OF_ORDER).get(0).getSeverity(),
                "ignore only warns");
        assertEquals(MigrationInfoState.OUT_OF_ORDER, engine.info(context).getState("1.0.0"));
    }

    @Test
    void testScenarioB2_OutOfOrderExecute() {
        MigrationContext context = appliedHigherThenLower();
        context.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.EXECUTE);

        MigrationValidationResult validation = engine.validate(context);
        assertEquals(WARN,
                validation.getProblems(MigrationProblemCode.OUT_OF_ORDER).get(0).getSeverity(),
                "execute only warns: the policy-aware severity is the D1 matrix");

        MigrationResult result = engine.migrate(context);

        assertTrue(result.isSuccess());
        assertEquals(1, result.getExecutedCount());
        assertEquals(List.of("1.0.0"), result.getOutOfOrderExecutedVersions());
        assertTrue(tableExists("wi13_first"), "execute runs the migration");

        MigrationInfoResult info = engine.info(context);
        assertEquals(APPLIED, info.getState("1.0.0"));
        assertTrue(info.getEntry("1.0.0").hasFlag(FLAG_OUT_OF_ORDER_EXECUTED),
                "info derives the execution order from installedOn: " + info.toText());
        assertTrue(engine.validate(context).getProblems(MigrationProblemCode.OUT_OF_ORDER).isEmpty(),
                "after the execution the version is applied: it is no out-of-order candidate");
    }

    // ------------------------------------------------------------------
    // Scenario B3: the twelve info states of one mixed ledger
    // ------------------------------------------------------------------

    @Test
    void testScenarioB3_InfoStatesOfAMixedLedger() {
        bootstrapLedger();
        DbMigrationModel v1 = migration(V1, createTable("c1", "b3_user"));
        DbMigrationModel v2 = migration(V2, createTable("c2", "b3_order"));
        DbMigrationModel v3 = migration(V3, createTable("c3", "b3_item"));
        v3.setRunOn(RunOnChange.NEVER);
        DbMigrationModel v4 = migration("V4.0.0__marked", createTable("c4", "b3_marked"));
        DbMigrationModel v6 = migration("V6.0.0__create_fake", createTable("c6", "b3_fake"));
        DbMigrationModel v62 = migration("V6.2.0__create_excluded", createTable("c62", "b3_excluded"));
        v62.setRunOn(RunOnChange.NEVER);
        DbMigrationModel v65 = migration("V6.5.0__create_late", createTable("c65", "b3_late"));
        DbMigrationModel v7 = migration("V7.0.0__dirty", createTable("c7", "b3_dirty"));
        DbMigrationModel v75 = migration("V7.5.0__failed", createTable("c75", "b3_failed"));
        DbMigrationModel v8 = migration("V8.0.0__rolling", createTable("c8", "b3_rolling"));
        DbMigrationModel v85 = migration("V8.5.0__rolled", createTable("c85", "b3_rolled"));
        DbMigrationModel r1 = migration(R1, createTable("r1", "b3_view"));

        seed("V0.5.0__before", LedgerStates.SUCCEEDED, null, null, LocalDateTime.of(2020, 1, 1, 0, 0));
        seed(V1, LedgerStates.SUCCEEDED, null, null, LocalDateTime.of(2020, 1, 2, 0, 0));
        seed(V2, LedgerStates.SUCCEEDED, null, null, LocalDateTime.of(2020, 1, 1, 0, 0));
        seed(V3, LedgerStates.PENDING, null, null, null);
        seed("V4.0.0__marked", LedgerStates.MARKED_RAN, null, null, LocalDateTime.of(2020, 1, 1, 0, 0));
        seed("V5.0.0__baseline", LedgerStates.MARKED_RAN, Boolean.TRUE,
                MigrationLedgerStore.HISTORY_TYPE_BASELINE, LocalDateTime.of(2020, 1, 1, 0, 0));
        seed("V2.5.0__orphan", LedgerStates.PENDING, null, null, null);
        seed(v6.getVersion(), LedgerStates.SUCCEEDED, null, null, LocalDateTime.of(2020, 1, 1, 0, 0));
        markRowFake(v6.getVersion());
        seed("V7.0.0__dirty", LedgerStates.DIRTY, null, null, null);
        seed("V7.5.0__failed", LedgerStates.FAILED, null, null, null);
        seed("V8.0.0__rolling", LedgerStates.ROLLING_BACK, null, null, null);
        seed("V8.5.0__rolled", LedgerStates.ROLLED_BACK, null, null, null);
        seed("V9.0.0__future", LedgerStates.SUCCEEDED, null, null, LocalDateTime.of(2020, 1, 3, 0, 0));

        MigrationInfoResult info = engine.info(
                contextOf(v1, v2, v3, v4, v6, v62, v65, v7, v75, v8, v85, r1));

        assertEquals(APPLIED, info.getState(V1));
        assertEquals(APPLIED, info.getState(V2));
        assertEquals(IGNORED, info.getState(v62.getVersion()),
                "runOn=NEVER excludes an unapplied migration above the baseline");
        assertEquals(MARKED_RAN, info.getState("V4.0.0__marked"));
        assertTrue(info.getEntry("V4.0.0__marked").hasFlag(FLAG_MARKED_RAN));
        assertEquals(BASELINE, info.getState("V5.0.0__baseline"));
        assertTrue(info.getEntry("V5.0.0__baseline").hasFlag(FLAG_BASELINE));
        assertEquals(MISSING, info.getState("V0.5.0__before"));
        assertEquals(FUTURE, info.getState("V9.0.0__future"));
        assertEquals(PENDING, info.getState("V2.5.0__orphan"),
                "a PENDING orphan row stays PENDING");
        assertEquals(APPLIED, info.getState(v6.getVersion()));
        assertTrue(info.getEntry(v6.getVersion()).hasFlag(FLAG_FAKE));
        assertEquals(MigrationInfoState.OUT_OF_ORDER, info.getState(v65.getVersion()));
        assertTrue(info.getEntry(v65.getVersion()).hasFlag(FLAG_OUT_OF_ORDER));
        assertEquals(DIRTY, info.getState("V7.0.0__dirty"));
        assertEquals(FAILED, info.getState("V7.5.0__failed"));
        assertEquals(RUNNING, info.getState("V8.0.0__rolling"));
        assertTrue(info.getEntry("V8.0.0__rolling").hasFlag(FLAG_ROLLING_BACK));
        assertEquals(ROLLED_BACK, info.getState("V8.5.0__rolled"));
        assertEquals(PENDING, info.getState(R1), "the repeatable is the last entry and pending");

        // every state of the vocabulary appears in this one mixed ledger: no state is untested
        for (MigrationInfoState state : MigrationInfoState.values()) {
            assertTrue(info.getStates().contains(state), "missing state " + state
                    + " in " + info.getStates());
        }
        assertEquals(R1, info.getEntries().get(info.getEntries().size() - 1).getVersion(),
                "the repeatable sorts last");
    }

    // ------------------------------------------------------------------
    // Scenario C: the fake lifecycle
    // ------------------------------------------------------------------

    @Test
    void testScenarioC_FakeLifecycle() {
        MigrationContext fakeApply = context(C_ORIGINAL);
        fakeApply.setFake(true);
        fakeApply.setFakeVersion("1.0.0");
        MigrationResult fake = engine.migrate(fakeApply);
        assertTrue(fake.isSuccess());
        assertTrue(fake.getRecords().get(0).isFake());
        assertEquals(0, fake.getExecutedCount());
        assertFalse(tableExists("wi13_fake"), "fake executes no SQL");
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
        assertEquals(Boolean.TRUE, store.loadHistory("1.0.0").getFake());

        MigrationInfoResult info = engine.info(context(C_ORIGINAL));
        assertEquals(APPLIED, info.getState("1.0.0"));
        assertTrue(info.getEntry("1.0.0").hasFlag(FLAG_FAKE));

        MigrationResult noOp = engine.migrate(context(C_ORIGINAL));
        assertEquals(0, noOp.getExecutedCount(), "a fake row is applied: migrate does not rerun it");
        assertFalse(tableExists("wi13_fake"));

        MigrationValidationResult drift = engine.validate(context(C_CHANGED));
        assertEquals(List.of(CHECKSUM_MISMATCH), codesOf(drift, "1.0.0"),
                "the fake row carries a checksum and participates in the comparison");

        MigrationContext fakeCancel = context(C_CHANGED);
        fakeCancel.setFake(true);
        fakeCancel.setFakeConfirmed(true);
        MigrationResult cancelled = engine.rollback("1.0.0", fakeCancel);
        assertTrue(cancelled.isSuccess());
        NopDbMigrationHistory pending = store.loadHistory("1.0.0");
        assertEquals(LedgerStates.PENDING, pending.getState());
        assertNull(pending.getFake(), "the cancellation clears the fake marker");
        assertFalse(tableExists("wi13_fake"), "cancelling a fake executes no inverse either");

        MigrationResult real = engine.migrate(context(C_CHANGED));
        assertEquals(1, real.getExecutedCount());
        assertTrue(tableExists("wi13_fake"), "the next migrate really executes");
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
        assertNull(store.loadHistory("1.0.0").getFake());
    }

    // ------------------------------------------------------------------
    // helpers: contexts and fixtures
    // ------------------------------------------------------------------

    private MigrationContext appliedHigherThenLower() {
        engine.migrate(context(B2_V2_ONLY));
        assertTrue(tableExists("wi13_second"));
        // deterministically older than the V1 execution that follows: info derives the
        // out-of-order execution from the timestamps, so the order must be observable
        executeSql("UPDATE nop_db_migration_history SET installed_on = "
                + "TIMESTAMP '2020-01-01 00:00:00' WHERE version = '2.0.0'");
        return context(B2_BOTH);
    }

    private MigrationContext context(String... locations) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>(Arrays.asList(locations)));
        return context;
    }

    private MigrationContext contextOf(DbMigrationModel... migrations) {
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

    private NopDbMigrationHistory seed(String version, String state, Boolean baseline,
                                       String type, LocalDateTime installedOn) {
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion(version);
        row.setState(state);
        row.setAttempt(0);
        row.setAttemptKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(0);
        row.setBaseline(baseline);
        row.setDescription("constructed " + version);
        row.setType(type != null ? type
                : MigrationVersionComparator.isRepeatable(version) ? "REPEATABLE" : "VERSIONED");
        row.setInstalledBy("test");
        row.setInstalledOn(installedOn);
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        store.insertHistoryIfAbsent(row);
        return row;
    }

    private void markRowFake(String version) {
        executeSql("UPDATE nop_db_migration_history SET fake = TRUE WHERE version = '"
                + version + "'");
    }

    private static List<MigrationProblemCode> codesOf(MigrationValidationResult result, String version) {
        List<MigrationProblemCode> codes = new ArrayList<>();
        for (MigrationProblem problem : result.getProblems()) {
            if (version == null ? problem.getVersion() == null : version.equals(problem.getVersion())) {
                codes.add(problem.getCode());
            }
        }
        return codes;
    }

    private String ledgerFingerprint() {
        StringBuilder text = new StringBuilder();
        for (NopDbMigrationHistory row : store.loadAllHistory()) {
            text.append(row.getVersion()).append('|').append(row.getState()).append('|')
                    .append(row.getAttempt()).append('|').append(row.getApplyAttempt()).append('|')
                    .append(row.getFake()).append('|').append(row.getBaseline()).append('|')
                    .append(row.getChecksum()).append('\n');
        }
        jdbcTemplate.executeQuery(SQL.begin().querySpace(QS).name("test-change-fingerprint")
                .sql("SELECT * FROM " + store.changeTable() + " ORDER BY 1").end(), dataSet -> {
            for (IDataRow row : dataSet) {
                text.append(Arrays.deepToString(row.getFieldValues())).append('\n');
            }
            return null;
        });
        return text.toString();
    }
}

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
import io.nop.db.migration.DbMigrationErrors;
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

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_VALIDATION_FAILED;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_OUT_OF_ORDER_EXECUTED;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_OUT_OF_ORDER_EXECUTED_UNKNOWN;
import static io.nop.db.migration.core.MigrationInfoState.APPLIED;
import static io.nop.db.migration.core.MigrationProblem.Severity.ERROR;
import static io.nop.db.migration.core.MigrationProblem.Severity.WARN;
import static io.nop.db.migration.core.MigrationProblemCode.OUT_OF_ORDER;
import static io.nop.db.migration.core.RepairOption.Kind.MARK_APPLIED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The out-of-order policies of {@code migrate} (plan Phase 4, D7, design 04 §7.4):
 *
 * <ul>
 *   <li>{@code fail} (the default) blocks in the in-lock precheck before any seed row;</li>
 *   <li>{@code ignore} skips the candidate with zero ledger writes and lists it;</li>
 *   <li>{@code execute} runs it in file order and {@code info} derives the marking from
 *       {@code installedOn};</li>
 *   <li>repeatable, below-baseline, fake and {@code MARKED_RAN} rows follow the documented
 *       exemption / max-applied rules;</li>
 *   <li>an unknown configuration value is a typed failure, never the default.</li>
 * </ul>
 */
class TestOutOfOrderPolicy extends AbstractMigrationTestCase {

    private static final String QS = "default";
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
        new MigrationHistoryManager(jdbcTemplate, QS).ensureHistoryTableExists(dialect);
    }

    // ------------------------------------------------------------------
    // fail (default): ERROR in the precheck, before any seed row
    // ------------------------------------------------------------------

    @Test
    void testFailIsTheDefaultAndBlocksBeforeAnySeedRow() {
        DbMigrationModel higher = migration(V2, createTable("c2", "t_order"));
        seedApplied(V2, higher);
        DbMigrationModel lower = migration(V1, createTable("c1", "t_user"));
        MigrationContext context = context(lower, higher);

        assertEquals(MigrationOutOfOrderPolicy.FAIL, context.getOutOfOrderPolicy(),
                "fail is the default policy");

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context));

        assertEquals(ERR_DB_MIGRATION_VALIDATION_FAILED.getErrorCode(), error.getErrorCode(),
                "the single judge aggregates the failure; no second out-of-order error exists");
        assertTrue(String.valueOf(error.getParam(DbMigrationErrors.ARG_PROBLEM_CODES))
                .contains(OUT_OF_ORDER.name()), "OUT_OF_ORDER is one entry of the aggregated codes");
        assertFalse(tableExists("t_user"), "a blocking policy executes nothing");
        assertNull(store.loadHistory(V1), "a blocking policy writes no seed row");
        assertEquals(ERROR, engine.validate(context(lower, higher))
                        .getProblems(OUT_OF_ORDER).get(0).getSeverity(),
                "validate reports ERROR under fail");
    }

    // ------------------------------------------------------------------
    // ignore: skip with zero ledger writes, list the skipped version
    // ------------------------------------------------------------------

    @Test
    void testIgnoreSkipsWithZeroLedgerWritesAndListsTheVersion() {
        DbMigrationModel higher = migration(V2, createTable("c2", "t_order"));
        seedApplied(V2, higher);
        DbMigrationModel lower = migration(V1, createTable("c1", "t_user"));
        String before = ledgerFingerprint();
        MigrationContext context = context(lower, higher);
        context.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.IGNORE);

        MigrationResult result = engine.migrate(context);

        assertTrue(result.isSuccess(), "ignore only warns, so the command succeeds");
        assertEquals(MigrationOutOfOrderPolicy.IGNORE, result.getOutOfOrderPolicy());
        assertEquals(List.of(V1), result.getOutOfOrderVersions(), "the candidate is reported");
        assertEquals(List.of(V1), result.getOutOfOrderSkippedVersions(),
                "the skipped version is a structured field, not log text");
        assertEquals(List.of(), result.getOutOfOrderExecutedVersions());
        assertEquals(List.of(), result.getRecords(), "nothing was executed");
        assertFalse(tableExists("t_user"));
        assertNull(store.loadHistory(V1), "ignore writes no ledger row");
        assertEquals(before, ledgerFingerprint(), "the ledger is byte-for-byte unchanged");
        assertEquals(WARN, result.getPrecheck().getProblems(OUT_OF_ORDER).get(0).getSeverity(),
                "the judge is the same, only the severity follows the policy");
    }

    // ------------------------------------------------------------------
    // execute: run in file order, info derives the marking from installedOn
    // ------------------------------------------------------------------

    @Test
    void testExecuteRunsTheLowerVersionAndInfoMarksIt() {
        DbMigrationModel higher = migration(V2, createTable("c2", "t_order"));
        seedApplied(V2, higher, LocalDateTime.now().minusHours(2));
        DbMigrationModel lower = migration(V1, createTable("c1", "t_user"));
        MigrationContext context = context(lower, higher);
        context.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.EXECUTE);

        MigrationResult result = engine.migrate(context);

        assertTrue(result.isSuccess());
        assertTrue(tableExists("t_user"), "execute runs the out-of-order migration");
        NopDbMigrationHistory applied = store.loadHistory(V1);
        assertEquals(LedgerStates.SUCCEEDED, applied.getState());
        assertEquals(List.of(V1), result.getOutOfOrderExecutedVersions());
        assertTrue(applied.getInstalledOn().isAfter(store.loadHistory(V2).getInstalledOn()),
                "the ledger timestamp records the real execution order");
        assertEquals(WARN, result.getPrecheck().getProblems(OUT_OF_ORDER).get(0).getSeverity(),
                "execute only warns in the precheck");

        MigrationInfoEntry entry = engine.info(context(lower, higher)).getEntry(V1);
        assertEquals(APPLIED, entry.getState());
        assertTrue(entry.hasFlag(FLAG_OUT_OF_ORDER_EXECUTED),
                "info derives the out-of-order execution from installedOn");
        assertFalse(entry.hasFlag(FLAG_OUT_OF_ORDER_EXECUTED_UNKNOWN));
    }

    @Test
    void testExecuteInfoIsUnknownWhenInstalledOnIsMissing() {
        DbMigrationModel higher = migration(V2, createTable("c2", "t_order"));
        seedApplied(V2, higher, null);
        DbMigrationModel lower = migration(V1, createTable("c1", "t_user"));
        MigrationContext context = context(lower, higher);
        context.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.EXECUTE);

        engine.migrate(context);

        MigrationInfoEntry entry = engine.info(context(lower, higher)).getEntry(V1);
        assertTrue(entry.hasFlag(FLAG_OUT_OF_ORDER_EXECUTED_UNKNOWN),
                "a missing timestamp is unknown, never a guess");
        assertFalse(entry.hasFlag(FLAG_OUT_OF_ORDER_EXECUTED));
    }

    // ------------------------------------------------------------------
    // exemptions and max applied
    // ------------------------------------------------------------------

    @Test
    void testRepeatableIsNotOutOfOrder() {
        DbMigrationModel higher = migration(V2, createTable("c2", "t_order"));
        seedApplied(V2, higher);
        DbMigrationModel repeatable = migration(R1, createTable("c1", "t_view"));

        MigrationResult result = engine.migrate(context(repeatable, higher));

        assertTrue(result.isSuccess(), "a repeatable migration never participates");
        assertTrue(tableExists("t_view"), "the repeatable migration still runs");
        assertTrue(result.getOutOfOrderVersions().isEmpty());
        assertTrue(result.getPrecheck().getProblems(OUT_OF_ORDER).isEmpty());
    }

    @Test
    void testBelowBaselineIsNotOutOfOrder() {
        DbMigrationModel higher = migration(V2, createTable("c2", "t_order"));
        seedBaseline(V2, higher);
        DbMigrationModel lower = migration(V1, createTable("c1", "t_user"));

        MigrationResult result = engine.migrate(context(lower, higher));

        assertTrue(result.isSuccess(), "a taken-over migration is never out of order");
        assertEquals(List.of(V1), result.getBaselineSkippedVersions());
        assertTrue(result.getOutOfOrderVersions().isEmpty());
        assertTrue(result.getPrecheck().getProblems(OUT_OF_ORDER).isEmpty());
        assertFalse(tableExists("t_user"));
        assertNull(store.loadHistory(V1), "a taken-over migration is never seeded");
    }

    @Test
    void testMarkedRanCountsAsMaxApplied() {
        DbMigrationModel higher = migration(V2, createTable("c2", "t_order"));
        seedHistory(V2, LedgerStates.MARKED_RAN, 0, 0, null, null, LocalDateTime.now());
        DbMigrationModel lower = migration(V1, createTable("c1", "t_user"));

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(lower, higher)));

        assertEquals(ERR_DB_MIGRATION_VALIDATION_FAILED.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(DbMigrationErrors.ARG_PROBLEM_CODES))
                .contains(OUT_OF_ORDER.name()), "a MARKED_RAN row is applied evidence");
    }

    @Test
    void testFakeRowFromRepairMarkAppliedCountsAsMaxApplied() {
        DbMigrationModel higher = migration(V2, createTable("c2", "t_order"));
        seedPending(higher);
        store.beginApply(V2, LedgerStates.PENDING, 0, false, Collections.emptyMap());
        insertModelChange(higher, 0, LedgerStates.FAILED, 1, 1);
        NopDbMigrationHistory running = store.loadHistory(V2);
        store.finishApply(V2, running.getAttempt(), LedgerStates.DIRTY, 0L, "test",
                "constructed dirty");

        engine.repair(MigrationRepairRequest.of(MARK_APPLIED, V2).withConfirmation(),
                context(higher));

        NopDbMigrationHistory fake = store.loadHistory(V2);
        assertEquals(LedgerStates.SUCCEEDED, fake.getState());
        assertEquals(Boolean.TRUE, fake.getFake(), "the fake row is constructed by the delivered repair");

        DbMigrationModel lower = migration(V1, createTable("c1", "t_user"));
        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(lower, higher)));

        assertEquals(ERR_DB_MIGRATION_VALIDATION_FAILED.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(DbMigrationErrors.ARG_PROBLEM_CODES))
                .contains(OUT_OF_ORDER.name()), "a fake SUCCEEDED row counts into max applied");
        assertFalse(tableExists("t_user"));
    }

    // ------------------------------------------------------------------
    // strict configuration
    // ------------------------------------------------------------------

    @Test
    void testUnknownPolicyValueIsATypedConfigurationFailure() {
        NopException error = assertThrows(NopException.class,
                () -> MigrationOutOfOrderPolicy.parse("sometimes"));
        assertEquals(ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID.getErrorCode(), error.getErrorCode());

        MigrationEntryConfig config = new MigrationEntryConfig();
        config.setOutOfOrder("nope");
        assertThrows(NopException.class, config::getOutOfOrderPolicy,
                "an unknown value never falls back to the default");

        config.setOutOfOrder("execute");
        assertEquals(MigrationOutOfOrderPolicy.EXECUTE, config.getOutOfOrderPolicy());
        MigrationContext context = new MigrationContextFactory(config).create(QS, jdbcTemplate);
        assertEquals(MigrationOutOfOrderPolicy.EXECUTE, context.getOutOfOrderPolicy(),
                "the entry configuration reaches the context through the shared factory");

        config.setOutOfOrder(null);
        assertEquals(MigrationOutOfOrderPolicy.FAIL, config.getOutOfOrderPolicy(),
                "unset keeps the default");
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
        change.setColumns(Collections.singletonList(column));
        return change;
    }

    private void seedApplied(String version, DbMigrationModel migration) {
        seedApplied(version, migration, LocalDateTime.now());
    }

    private void seedApplied(String version, DbMigrationModel migration, LocalDateTime installedOn) {
        seedHistory(version, LedgerStates.SUCCEEDED, 1, 1,
                MigrationChecksumAlgorithms.checksum(
                        MigrationChecksumAlgorithms.currentVersion(), migration),
                MigrationChecksumAlgorithms.currentVersion(), installedOn);
    }

    private void seedBaseline(String version, DbMigrationModel migration) {
        NopDbMigrationHistory row = historyEntity(version, LedgerStates.MARKED_RAN, 0, 0,
                MigrationChecksumAlgorithms.checksum(
                        MigrationChecksumAlgorithms.currentVersion(), migration),
                MigrationChecksumAlgorithms.currentVersion(), LocalDateTime.now());
        row.setBaseline(Boolean.TRUE);
        row.setType("BASELINE");
        store.insertHistoryIfAbsent(row);
    }

    private void seedPending(DbMigrationModel migration) {
        seedHistory(migration.getVersion(), LedgerStates.PENDING, 0, 0,
                MigrationChecksumAlgorithms.checksum(
                        MigrationChecksumAlgorithms.currentVersion(), migration),
                MigrationChecksumAlgorithms.currentVersion(), LocalDateTime.now());
    }

    private NopDbMigrationHistory seedHistory(String version, String state, Integer attempt,
                                              Integer applyAttempt, String checksum,
                                              String checksumVersion, LocalDateTime installedOn) {
        NopDbMigrationHistory row = historyEntity(version, state, attempt, applyAttempt,
                checksum, checksumVersion, installedOn);
        store.insertHistoryIfAbsent(row);
        return row;
    }

    private NopDbMigrationHistory historyEntity(String version, String state, Integer attempt,
                                                Integer applyAttempt, String checksum,
                                                String checksumVersion, LocalDateTime installedOn) {
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion(version);
        row.setState(state);
        row.setAttempt(attempt);
        row.setAttemptKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(applyAttempt);
        row.setDescription("constructed " + version);
        row.setType(MigrationVersionComparator.isRepeatable(version) ? "REPEATABLE" : "VERSIONED");
        row.setChecksum(checksum);
        row.setChecksumVersion(checksumVersion);
        row.setInstalledBy("test");
        row.setInstalledOn(installedOn);
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        return row;
    }

    private NopDbMigrationChange insertModelChange(DbMigrationModel migration, int order,
                                                   String state, int attempt, int applyAttempt) {
        DbChangeModel modelChange = migration.getChangeset().get(order);
        NopDbMigrationChange row = store.getLedgerModel().newChangeEntity();
        row.setVersion(migration.getVersion());
        row.setAttempt(attempt);
        row.setChangeId(modelChange.getId());
        row.setRunKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(applyAttempt);
        row.setChangeOrder(order);
        row.setChangeType(modelChange.getType());
        row.setState(state);
        row.setChecksum(MigrationChecksumAlgorithms.changeChecksum(
                MigrationChecksumAlgorithms.currentVersion(), modelChange));
        store.insertChange(row);
        return row;
    }

    /**
     * Content fingerprint of the ledger: every history field the commands write and every
     * change row. Two equal fingerprints are the zero-write evidence of {@code ignore}.
     */
    private String ledgerFingerprint() {
        StringBuilder text = new StringBuilder();
        for (NopDbMigrationHistory row : store.loadAllHistory()) {
            text.append(row.getVersion()).append('|').append(row.getState())
                    .append('|').append(row.getAttempt()).append('|').append(row.getApplyAttempt())
                    .append('|').append(row.getFake()).append('|').append(row.getBaseline())
                    .append('|').append(row.getChecksum()).append('\n');
        }
        for (NopDbMigrationChange change : store.loadAllChanges()) {
            text.append(change.getVersion()).append('|').append(change.getAttempt())
                    .append('|').append(change.getChangeId()).append('|')
                    .append(change.getState()).append('\n');
        }
        return text.toString();
    }
}

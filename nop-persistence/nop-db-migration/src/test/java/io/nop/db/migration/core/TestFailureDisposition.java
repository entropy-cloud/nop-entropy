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
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.BeforeImage;
import io.nop.db.migration.api.BeforeImageKey;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.IBeforeImageProvider;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.executor.IChangeExecutor;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DropColumnChange;
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.model.InsertColumnModel;
import io.nop.db.migration.model.InsertDataChange;
import io.nop.db.migration.model.RollbackDefinition;
import io.nop.db.migration.model.SqlChange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_REASON;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_COMPENSATION_FAILED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Failure disposition of a non-transactional unit and the {@code failOnError} semantics
 * (plan Phase 4, D8/D9): a compensable successful prefix is compensated and the history row
 * ends {@code FAILED} (never {@code SUCCEEDED}); a non-compensable prefix or a failed
 * compensation ends {@code DIRTY}; {@code failOnError=false} only continues after
 * {@code FAILED}; the transactional path compensates nothing; and the recovery never
 * finalizes a compensated attempt as {@code SUCCEEDED}.
 */
class TestFailureDisposition extends AbstractMigrationTestCase {

    private static final String QS = "default";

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

    // ==================================================================
    // D8: compensable prefix -> compensation, history FAILED (never SUCCEEDED)
    // ==================================================================

    @Test
    void testCompensableFailureCompensatesPrefixAndRecordsFailed() {
        DbMigrationModel migration = migration("1.0.0",
                changes(createTable("c0", "fd_ok_t"),
                        addColumn("c1", "fd_missing_t", "col"),
                        createTable("c2", "fd_later_t")),
                changes(dropTable("r0", "fd_ok_t"), dropColumn("r1", "fd_missing_t", "col"),
                        dropTable("r2", "fd_later_t")));

        Logger logger = (Logger) LoggerFactory.getLogger(FailureDisposition.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertThrows(NopException.class,
                    () -> engine.migrate(contextAllowDestructive(migration)));
        } finally {
            logger.detachAppender(appender);
        }

        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.FAILED, history.getState(), "a compensated failure is FAILED");
        assertNotEquals(LedgerStates.SUCCEEDED, history.getState(), "a failed migration is never SUCCEEDED");
        assertNotNull(history.getErrorCode(), "the failure summary is complete");
        assertNotNull(history.getErrorMessage());

        List<NopDbMigrationChange> apply = changes("1.0.0", history.getAttempt());
        assertEquals(3, apply.size());
        assertEquals(LedgerStates.COMPENSATED, apply.get(0).getState());
        assertNotNull(apply.get(0).getCompensatedByAttempt(),
                "a successful compensation writes compensated_by_attempt");
        assertEquals(LedgerStates.FAILED, apply.get(1).getState());
        assertEquals(LedgerStates.SKIPPED, apply.get(2).getState());

        List<NopDbMigrationChange> inverse = store.loadChanges("1.0.0",
                apply.get(0).getCompensatedByAttempt());
        assertEquals(1, inverse.size(), "only the executed prefix position has an inverse");
        assertEquals("r0", inverse.get(0).getChangeId());
        assertEquals(LedgerRunKind.ROLLBACK.name(), inverse.get(0).getRunKind());
        assertEquals(LedgerStates.SUCCEEDED, inverse.get(0).getState());
        assertEquals(history.getAttempt(), inverse.get(0).getApplyAttempt(),
                "the inverse lives in its own attempt but points at the forward attempt");
        assertFalse(tableExists("fd_ok_t"), "the inverse dropped the created table");
        assertFalse(tableExists("fd_later_t"), "a skipped change never runs");

        String audit = appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .filter(message -> message.contains("nop.db.migration.auto-compensate:"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no auto-compensation audit line: " + appender.list));
        assertTrue(audit.contains("version=1.0.0"), audit);
        assertTrue(audit.contains("result=COMPENSATED"), audit);
        assertTrue(audit.contains("terminalState=FAILED"), audit);
        assertFalse(audit.contains("before-image"), "the audit never logs before-image content: " + audit);
    }

    @Test
    void testAlreadySatisfiedPrefixRowIsNotRewritten() {
        executeSql("CREATE TABLE fd_preexisting_t (id INT)");
        DbMigrationModel migration = migration("1.0.0",
                changes(createTable("c0", "fd_sat_ok_t"),
                        createTable("c1", "fd_preexisting_t"),
                        addColumn("c2", "fd_sat_missing_t", "col")),
                changes(dropTable("r0", "fd_sat_ok_t"), dropTable("r1", "fd_preexisting_t"),
                        dropColumn("r2", "fd_sat_missing_t", "col")));

        assertThrows(NopException.class, () -> engine.migrate(contextAllowDestructive(migration)));

        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.FAILED, history.getState());
        List<NopDbMigrationChange> apply = changes("1.0.0", history.getAttempt());
        assertEquals(LedgerStates.COMPENSATED, apply.get(0).getState());
        NopDbMigrationChange satisfied = apply.get(1);
        assertEquals(LedgerStates.ALREADY_SATISFIED, satisfied.getState(),
                "ALREADY_SATISFIED stays ALREADY_SATISFIED, it is never rewritten as COMPENSATED");
        assertNull(satisfied.getCompensatedByAttempt());
        assertTrue(tableExists("fd_preexisting_t"),
                "the skipped effect was never executed and is never dropped");
        assertFalse(tableExists("fd_sat_ok_t"));
    }

    @Test
    void testBeforeImageProviderIsCalledByTheAutomaticDecision() {
        executeSql("CREATE TABLE fd_bi_t (id INT, col INT)");
        DbMigrationModel migration = migration("1.0.0",
                changes(dropColumn("c0", "fd_bi_t", "col"),
                        addColumn("c1", "fd_bi_missing_t", "col")),
                changes(addColumn("r0", "fd_bi_t", "col"),
                        dropColumn("r1", "fd_bi_missing_t", "col")));
        RecordingBeforeImageProvider provider = new RecordingBeforeImageProvider(
                BeforeImage.captured(BeforeImageRequirement.STRUCTURE_AND_DATA));
        engine = engineWithBeforeImage(provider);

        assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        assertEquals(LedgerStates.FAILED, history("1.0.0").getState());
        assertEquals(1, provider.keys.size(), "the provider is really consumed by the decision");
        BeforeImageKey key = provider.keys.get(0);
        assertEquals("1.0.0", key.getVersion());
        assertEquals(history("1.0.0").getAttempt(), key.getApplyAttempt());
        assertEquals("c0", key.getChangeId());
        assertEquals(LedgerStates.COMPENSATED, changes("1.0.0", key.getApplyAttempt()).get(0).getState());
        assertTrue(jdbcTemplate.existsColumn(QS, null, "fd_bi_t", "col"),
                "the inverse of the dropped column executed");
    }

    // ==================================================================
    // D8: non-compensable prefix -> DIRTY with a typed reason
    // ==================================================================

    @Test
    void testNonCompensableFailureStaysDirtyWithTypedReason() {
        AtomicInteger probe = new AtomicInteger();
        engine.registerExecutor("countProbe", countingExecutor(probe));
        DbMigrationModel migration = migration("1.0.0",
                changes(sql("c0", "CREATE TABLE fd_sql_t (id INT)"),
                        sql("c1", "CREATE TABLE broken_tbl (id INT")),
                null);
        DbMigrationModel next = migration("1.0.1", changes(typedChange("n1", "countProbe")), null);

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(migration, next)));

        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
        assertNotEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
        assertNull(history("1.0.1"), "a DIRTY migration stops the command");
        assertEquals(0, probe.get());
        String reason = String.valueOf(error.getParam(ARG_REASON));
        assertTrue(reason.contains(CompensabilityReason.FAILED_CHANGE_MAY_HAVE_EXECUTED.name()), reason);
        assertTrue(store.loadChangesByApplyAttempt("1.0.0", history("1.0.0").getAttempt(),
                LedgerRunKind.ROLLBACK.name()).isEmpty(), "a rejected compensation executes no inverse");
    }

    @Test
    void testLossyPrefixWithoutDestructivePolicyStaysDirty() {
        // the automatic path only uses the MigrationContext policy: there is no repair request
        // bit to allow the destructive inverse
        DbMigrationModel migration = migration("1.0.0",
                changes(createTable("c0", "fd_policy_t"),
                        addColumn("c1", "fd_policy_missing_t", "col")),
                changes(dropTable("r0", "fd_policy_t"),
                        dropColumn("r1", "fd_policy_missing_t", "col")));

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(migration)));

        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
        String reason = String.valueOf(error.getParam(ARG_REASON));
        assertTrue(reason.contains(CompensabilityReason.DESTRUCTIVE_NOT_ALLOWED.name()), reason);
        assertTrue(store.loadChangesByApplyAttempt("1.0.0", history("1.0.0").getAttempt(),
                LedgerRunKind.ROLLBACK.name()).isEmpty(),
                "no inverse runs when the destructive policy is not in effect");
    }

    // ==================================================================
    // D8: compensation failure -> DIRTY, stop, evidence kept
    // ==================================================================

    @Test
    void testCompensationFailureKeepsDirtyAndStops() {
        AtomicInteger probe = new AtomicInteger();
        engine.registerExecutor("countProbe", countingExecutor(probe));
        DbMigrationModel migration = migration("1.0.0",
                changes(createTable("c0", "fd_cfail_t"),
                        addColumn("c1", "fd_cfail_missing_t", "col")),
                changes(sql("r0", "DROP TABLE fd_no_such_table"),
                        dropColumn("r1", "fd_cfail_missing_t", "col")));
        DbMigrationModel next = migration("1.0.1", changes(typedChange("n1", "countProbe")), null);

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(contextAllowDestructive(migration, next)));

        assertEquals(ERR_DB_MIGRATION_COMPENSATION_FAILED.getErrorCode(), error.getErrorCode());
        assertEquals("c0", error.getParam(ARG_CHANGE_ID), "the error carries the failed forward change id");
        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.DIRTY, history.getState());
        assertNull(history("1.0.1"),
                "a failed compensation is DIRTY and is never crossed (failOnError=true)");
        assertEquals(0, probe.get());
        List<NopDbMigrationChange> apply = changes("1.0.0", history.getAttempt());
        assertEquals(LedgerStates.COMPENSATION_FAILED, apply.get(0).getState());
        assertNull(apply.get(0).getCompensatedByAttempt(),
                "a failed compensation never writes compensated_by_attempt");
        int compensationAttempt = maxChangeAttempt("1.0.0");
        List<NopDbMigrationChange> inverse = store.loadChanges("1.0.0", compensationAttempt);
        assertEquals(1, inverse.size(), "the remaining inverse operations are not executed");
        assertEquals(LedgerStates.FAILED, inverse.get(0).getState());
    }

    // ==================================================================
    // D9: failOnError only continues after FAILED
    // ==================================================================

    @Test
    void testFailOnErrorFalseContinuesAfterCompensatedFailure() {
        AtomicInteger probe = new AtomicInteger();
        engine.registerExecutor("countProbe", countingExecutor(probe));
        DbMigrationModel failing = compensableFailingMigration("1.0.0");
        failing.setFailOnError(false);
        DbMigrationModel next = migration("1.0.1", changes(typedChange("n1", "countProbe")), null);

        engine.migrate(contextAllowDestructive(failing, next));

        assertEquals(LedgerStates.FAILED, history("1.0.0").getState());
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.1").getState(),
                "failOnError=false continues with the next migration after FAILED");
        assertEquals(1, probe.get(), "the next migration really executed");
    }

    @Test
    void testFailOnErrorTrueStopsAfterCompensatedFailure() {
        AtomicInteger probe = new AtomicInteger();
        engine.registerExecutor("countProbe", countingExecutor(probe));
        DbMigrationModel failing = compensableFailingMigration("1.0.0");
        DbMigrationModel next = migration("1.0.1", changes(typedChange("n1", "countProbe")), null);

        assertThrows(NopException.class,
                () -> engine.migrate(contextAllowDestructive(failing, next)));

        assertEquals(LedgerStates.FAILED, history("1.0.0").getState());
        assertNull(history("1.0.1"), "failOnError=true stops the command");
        assertEquals(0, probe.get());
    }

    @Test
    void testDirtyIsNotCrossedEvenWhenFailOnErrorAndFailFastAreFalse() {
        AtomicInteger probe = new AtomicInteger();
        engine.registerExecutor("countProbe", countingExecutor(probe));
        DbMigrationModel failing = migration("1.0.0",
                changes(sql("c0", "CREATE TABLE fd_dirty_t (id INT)"),
                        sql("c1", "CREATE TABLE broken_tbl (id INT")), null);
        failing.setFailOnError(false);
        DbMigrationModel next = migration("1.0.1", changes(typedChange("n1", "countProbe")), null);

        MigrationContext context = context(failing, next);
        context.setFailFast(false);
        assertThrows(NopException.class, () -> engine.migrate(context));

        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
        assertNull(history("1.0.1"), "DIRTY always stops the command");
        assertEquals(0, probe.get());
    }

    @Test
    void testCompensationFailureIsNotCrossedByFailOnErrorFalse() {
        AtomicInteger probe = new AtomicInteger();
        engine.registerExecutor("countProbe", countingExecutor(probe));
        DbMigrationModel failing = migration("1.0.0",
                changes(createTable("c0", "fd_cfail2_t"),
                        addColumn("c1", "fd_cfail2_missing_t", "col")),
                changes(sql("r0", "DROP TABLE fd_no_such_table"),
                        dropColumn("r1", "fd_cfail2_missing_t", "col")));
        failing.setFailOnError(false);
        DbMigrationModel next = migration("1.0.1", changes(typedChange("n1", "countProbe")), null);

        assertThrows(NopException.class,
                () -> engine.migrate(contextAllowDestructive(failing, next)));

        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
        assertNull(history("1.0.1"), "a failed compensation is DIRTY and is never crossed");
        assertEquals(0, probe.get());
    }

    // ==================================================================
    // the transactional path compensates nothing (the unit rollback is the disposition)
    // ==================================================================

    @Test
    void testTransactionalPathRollsTheUnitBackWithoutCompensation() {
        executeSql("CREATE TABLE fd_probe (id INT)");
        MigrationTransactionTestSupport.RecordingTransactionTemplate recorder =
                new MigrationTransactionTestSupport.RecordingTransactionTemplate(
                        transactionTemplate, MigrationTransactionTestSupport.events());
        DbMigrationModel migration = migration("1.0.0",
                changes(insert("t1", "fd_probe", 1),
                        sql("t2", "INSERT INTO fd_missing_table (id) VALUES (1)")),
                changes(sql("r0", "DELETE FROM fd_probe"), sql("r1", "DELETE FROM fd_missing_table")));

        assertThrows(NopException.class, () -> engine.migrate(context(recorder, true, migration)));

        assertEquals(LedgerStates.FAILED, history("1.0.0").getState());
        assertEquals(0, countRows("fd_probe"),
                "H2 DML is transactional: the failed unit's DML is rolled back");
        assertTrue(recorder.getOpenedUnitCount() > 0, "the capability override really opened a unit");
        assertTrue(allChanges().stream().noneMatch(
                        row -> LedgerRunKind.ROLLBACK.name().equals(row.getRunKind())),
                "the transactional path executes no inverse operation");
    }

    // ==================================================================
    // D8 crash window: compensation evidence forbids R12 -> SUCCEEDED
    // ==================================================================

    @Test
    void testRecoveryDoesNotFinalizeACompensatedAttemptAsSucceeded() {
        DbMigrationModel migration = migration("1.0.0",
                changes(createTable("c0", "fd_crash_a"), createTable("c1", "fd_crash_b")),
                changes(dropTable("r0", "fd_crash_a"), dropTable("r1", "fd_crash_b")));
        seedHistory(migration, LedgerStates.RUNNING, 1, 1, LedgerRunKind.APPLY.name());
        insertChange("1.0.0", migration.getChangeset().get(0), 0, LedgerStates.SUCCEEDED,
                LedgerRunKind.APPLY, 1, 1);
        insertChange("1.0.0", migration.getChangeset().get(1), 1, LedgerStates.SUCCEEDED,
                LedgerRunKind.APPLY, 1, 1);
        // the inverse operations all succeeded but the history terminal state was never written
        insertChange("1.0.0", migration.getRollback().getChanges().get(1), 0, LedgerStates.SUCCEEDED,
                LedgerRunKind.ROLLBACK, 2, 1);
        insertChange("1.0.0", migration.getRollback().getChanges().get(0), 1, LedgerStates.SUCCEEDED,
                LedgerRunKind.ROLLBACK, 2, 1);

        Logger logger = (Logger) LoggerFactory.getLogger(MigrationEngine.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertThrows(NopException.class, () -> engine.migrate(context(migration)));
        } finally {
            logger.detachAppender(appender);
        }

        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.DIRTY, history.getState(),
                "compensation evidence forbids finalizing the attempt as SUCCEEDED");
        assertNotEquals(LedgerStates.SUCCEEDED, history.getState());
        assertTrue(appender.list.stream().map(ILoggingEvent::getFormattedMessage)
                        .anyMatch(message -> message.contains("rule=R12B")),
                "the hardening rule R12B decided, not a checksum/shape accident: " + appender.list);
    }

    // ==================================================================
    // helpers
    // ==================================================================

    private static IChangeExecutor countingExecutor(AtomicInteger counter) {
        return (change, context, dialect) -> counter.incrementAndGet();
    }

    private DbMigrationModel compensableFailingMigration(String version) {
        return migration(version,
                changes(createTable("c0", "fd_next_ok_t"),
                        addColumn("c1", "fd_next_missing_t", "col")),
                changes(dropTable("r0", "fd_next_ok_t"),
                        dropColumn("r1", "fd_next_missing_t", "col")));
    }

    private MigrationEngine engineWithBeforeImage(IBeforeImageProvider provider) {
        return new MigrationEngine() {
            @Override
            protected MigrationCommandSession newCommandSession(MigrationContext context,
                                                                MigrationLedgerStore store) {
                return new MigrationCommandSession(context, store, provider);
            }
        };
    }

    private final class RecordingBeforeImageProvider implements IBeforeImageProvider {
        private final BeforeImage answer;
        private final List<BeforeImageKey> keys = new ArrayList<>();

        RecordingBeforeImageProvider(BeforeImage answer) {
            this.answer = answer;
        }

        @Override
        public BeforeImage lookup(BeforeImageKey key, BeforeImageRequirement requirement) {
            keys.add(key);
            return answer;
        }
    }

    private List<NopDbMigrationChange> allChanges() {
        return store.loadAllChanges();
    }

    private int maxChangeAttempt(String version) {
        int max = 0;
        for (NopDbMigrationChange row : store.loadAllChanges()) {
            if (version.equals(row.getVersion()) && row.getAttempt() != null && row.getAttempt() > max) {
                max = row.getAttempt();
            }
        }
        return max;
    }

    private NopDbMigrationHistory history(String version) {
        return store.loadHistory(version);
    }

    private List<NopDbMigrationChange> changes(String version, int attempt) {
        return store.loadChanges(version, attempt);
    }

    private NopDbMigrationHistory seedHistory(DbMigrationModel migration, String state, int attempt,
                                              int applyAttempt, String attemptKind) {
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion(migration.getVersion());
        row.setState(state);
        row.setAttempt(attempt);
        row.setApplyAttempt(applyAttempt);
        row.setAttemptKind(attemptKind);
        row.setDescription(migration.getDescription());
        row.setType(migration.getVersion().startsWith("R__") ? "REPEATABLE" : "VERSIONED");
        row.setChecksum(MigrationChecksumAlgorithms.checksum(
                MigrationChecksumAlgorithms.currentVersion(), migration));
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

    private MigrationContext context(DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        // the failure fixtures deliberately use the <sql> escape hatch
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        // the fixture pre-creates the target table to exercise the failure disposition
        context.setAllowExisting(true);
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        return context;
    }

    private MigrationContext contextAllowDestructive(DbMigrationModel... migrations) {
        MigrationContext context = context(migrations);
        context.setAllowDestructiveRollback(true);
        return context;
    }

    private MigrationContext context(MigrationTransactionTestSupport.RecordingTransactionTemplate template,
                                     boolean ddlTransaction, DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(MigrationTransactionTestSupport.jdbcSeam(jdbcTemplate, template,
                querySpace -> ddlTransaction
                        ? MigrationTransactionTestSupport.withDdlTransactionSupport(dialect, true)
                        : dialect));
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setAllowExisting(true);
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        return context;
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

    private static List<DbChangeModel> changes(DbChangeModel... changes) {
        return new ArrayList<>(Arrays.asList(changes));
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

    private AddColumnChange addColumn(String id, String tableName, String columnName) {
        AddColumnChange change = new AddColumnChange();
        change.setId(id);
        change.setType("addColumn");
        change.setTableName(tableName);
        ColumnDefinition column = new ColumnDefinition();
        column.setName(columnName);
        column.setType(StdSqlType.INTEGER);
        change.setColumns(Collections.singletonList(column));
        return change;
    }

    private DropColumnChange dropColumn(String id, String tableName, String columnName) {
        DropColumnChange change = new DropColumnChange();
        change.setId(id);
        change.setType("dropColumn");
        change.setTableName(tableName);
        change.setColumnName(columnName);
        return change;
    }

    private SqlChange sql(String id, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setBody(body);
        change.setReason("test");
        return change;
    }

    private SqlChange typedChange(String id, String type) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType(type);
        change.setBody("SELECT 1");
        return change;
    }

    private InsertDataChange insert(String id, String table, Number value) {
        InsertDataChange change = new InsertDataChange();
        change.setId(id);
        change.setType("insertData");
        change.setTableName(table);
        InsertColumnModel column = new InsertColumnModel();
        column.setName("id");
        column.setValueNumeric(value);
        change.setColumns(new ArrayList<>(List.of(column)));
        return change;
    }
}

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
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.SqlEscapeHatchPolicy;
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
import io.nop.commons.type.StdSqlType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_ACTION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_REPAIR_ACTION_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_REPAIR_ACTION_UNKNOWN;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_REPAIR_MULTIPLE_ACTIONS;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_REPAIR_VERSION_REQUIRED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The repair decision entry (plan Phase 1, D1): exactly one explicit action and one explicit
 * version, no default, no batch, a whole-command lock, and no ledger/DDL effect for a rejected
 * request.
 */
class TestRepairEntry extends AbstractMigrationTestCase {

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

    // ------------------------------------------------------------------
    // usage errors: typed, zero ledger rows, zero DDL
    // ------------------------------------------------------------------

    @Test
    void testNoActionIsTypedAndWritesNothing() {
        NopException error = assertThrows(NopException.class,
                () -> engine.repair(MigrationRepairRequest.ofTokens("1.0.0"), context()));

        assertEquals(ERR_DB_MIGRATION_REPAIR_ACTION_REQUIRED.getErrorCode(), error.getErrorCode());
        assertNoBusinessDdl();
        assertLedgerUnchanged();
    }

    @Test
    void testMultipleActionsAreTypedAndWriteNothing() {
        NopException error = assertThrows(NopException.class,
                () -> engine.repair(MigrationRepairRequest.of(
                        Arrays.asList(RepairOption.Kind.RESUME, RepairOption.Kind.COMPENSATE), "1.0.0"),
                        context()));

        assertEquals(ERR_DB_MIGRATION_REPAIR_MULTIPLE_ACTIONS.getErrorCode(), error.getErrorCode());
        assertNoBusinessDdl();
        assertLedgerUnchanged();
    }

    @Test
    void testUnknownActionTokenIsTypedAndWritesNothing() {
        NopException error = assertThrows(NopException.class,
                () -> engine.repair(MigrationRepairRequest.ofTokens("1.0.0", "NO_SUCH_ACTION"), context()));

        assertEquals(ERR_DB_MIGRATION_REPAIR_ACTION_UNKNOWN.getErrorCode(), error.getErrorCode());
        assertEquals("NO_SUCH_ACTION", error.getParam(ARG_ACTION),
                "the fixed unknown token is reported verbatim");
        assertNoBusinessDdl();
        assertLedgerUnchanged();
    }

    @Test
    void testCompensateIsRegisteredAndDispatchedOnceItsPhaseLands() {
        // COMPENSATE belongs to the five-value vocabulary and is registered once the
        // compensation phase lands: the same request now reaches the action dispatch and
        // fails for the target (no such migration), not as an unknown action.
        NopException error = assertThrows(NopException.class,
                () -> engine.repair(MigrationRepairRequest.of(RepairOption.Kind.COMPENSATE, "1.0.0"),
                        context()));

        assertEquals(ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE.getErrorCode(), error.getErrorCode());
        assertEquals("COMPENSATE", error.getParam(ARG_ACTION));
        assertLedgerUnchanged();
    }

    @Test
    void testMissingVersionIsTypedAndWritesNothing() {
        NopException error = assertThrows(NopException.class,
                () -> engine.repair(MigrationRepairRequest.of(RepairOption.Kind.RESUME, null), context()));

        assertEquals(ERR_DB_MIGRATION_REPAIR_VERSION_REQUIRED.getErrorCode(), error.getErrorCode());
        assertEquals("RESUME", error.getParam(ARG_ACTION));
        assertNoBusinessDdl();
        assertLedgerUnchanged();
    }

    @Test
    void testActionVocabularyIsTheSingleFiveValueEnum() {
        assertEquals(5, RepairOption.Kind.values().length,
                "the repair request, the repair options and the errors share one vocabulary");
        assertTrue(Arrays.asList(RepairOption.Kind.values()).contains(RepairOption.Kind.ALIGN_CHECKSUM));

        assertEquals(RepairOption.Kind.RESUME, MigrationRepairRequest.parseAction("RESUME"));
        assertEquals(RepairOption.Kind.RESUME, MigrationRepairRequest.parseAction("--resume"));
        assertEquals(RepairOption.Kind.ALIGN_CHECKSUM,
                MigrationRepairRequest.parseAction("--align-checksum"));
        assertNull(MigrationRepairRequest.parseAction("NO_SUCH_ACTION"));
    }

    @Test
    void testEveryVocabularyKindIsRegisteredByTheRepairEntry() {
        // the decision table may advertise any Kind; none of them may be rejected as unknown
        for (RepairOption.Kind kind : RepairOption.Kind.values()) {
            NopException error = assertThrows(NopException.class,
                    () -> engine.repair(MigrationRepairRequest.of(kind, "1.0.0"), context()));
            assertNotEquals(ERR_DB_MIGRATION_REPAIR_ACTION_UNKNOWN.getErrorCode(),
                    error.getErrorCode(), kind + " is part of the single registered vocabulary");
        }
    }

    // ------------------------------------------------------------------
    // whole-command lock and the repair command surface
    // ------------------------------------------------------------------

    @Test
    void testRepairAcquiresTheWholeCommandLockAroundTheWork() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "repair_lock_t"));
        seedPending(migration);
        markRunning("1.0.0");

        RecordingMigrationLock lock = new RecordingMigrationLock(MigrationLockProvider.RESOURCE_LOCK,
                null, () -> history("1.0.0").getState());
        MigrationEngine lockedEngine = new MigrationEngine() {
            @Override
            protected IMigrationLock newCommandLock(MigrationContext context) {
                return lock;
            }
        };

        MigrationRepairResult result = lockedEngine.repair(
                MigrationRepairRequest.of(RepairOption.Kind.RESUME, "1.0.0"), context(migration));

        assertEquals(List.of("acquire", "release"), lock.actions(),
                "the repair command holds the whole-command lock exactly once");
        assertEquals("db-migration/" + QS, lock.events.get(0).resourceId);
        assertEquals(LedgerStates.SUCCEEDED, lock.releaseProbes.get(0),
                "the repair ledger write is visible before the lock is released");
        assertEquals(LedgerStates.SUCCEEDED, result.getTerminalState());
        assertTrue(tableExists("repair_lock_t"));
    }

    @Test
    void testRepairWritesOneStructuredAuditLine() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "repair_audit_t"));
        seedPending(migration);
        markRunning("1.0.0");

        Logger logger = (Logger) LoggerFactory.getLogger(MigrationEngine.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            engine.repair(MigrationRepairRequest.of(RepairOption.Kind.RESUME, "1.0.0"),
                    context(migration));
        } finally {
            logger.detachAppender(appender);
        }

        String audit = appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .filter(message -> message.contains("nop.db-migration.repair:"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no repair audit line: " + appender.list));
        assertTrue(audit.contains("action=RESUME"), audit);
        assertTrue(audit.contains("version=1.0.0"), audit);
        assertTrue(audit.contains("terminalState=SUCCEEDED"), audit);
        assertTrue(audit.contains("installedBy=test-user"), audit);
        assertFalse(audit.contains("before-image"), "the audit never logs before-image content: " + audit);
    }

    @Test
    void testOtherResiduesAreReportedButNotModified() {
        // target A: DIRTY with a successful prefix and an unstarted second change
        DbMigrationModel target = migration("1.0.0",
                createTable("a1", "repair_target_a_t"), createTable("a2", "repair_target_b_t"));
        executeSql("CREATE TABLE repair_target_a_t (id INT)");
        seedPending(target);
        markRunning("1.0.0");
        insertChangeRow(target, 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);
        markDirty("1.0.0");

        // other residue B: DIRTY, complete attempt, must stay byte-for-byte untouched
        DbMigrationModel other = migration("2.0.0", createTable("b1", "repair_other_t"));
        seedPending(other);
        markRunning("2.0.0");
        insertChangeRow(other, 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);
        markDirty("2.0.0");
        NopDbMigrationHistory otherBefore = history("2.0.0");
        int otherRowsBefore = changeRows("2.0.0", 1).size();

        MigrationRepairResult result = engine.repair(
                MigrationRepairRequest.of(RepairOption.Kind.RESUME, "1.0.0"),
                context(target, other));

        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
        assertTrue(tableExists("repair_target_b_t"));
        assertEquals(List.of("2.0.0"), result.getReportedResidues(),
                "the other residue is reported, never selected implicitly");
        assertEquals(LedgerStates.DIRTY, history("2.0.0").getState());
        assertEquals(otherBefore.getAttempt(), history("2.0.0").getAttempt());
        assertEquals(otherRowsBefore, changeRows("2.0.0", 1).size());
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private void assertNoBusinessDdl() {
        assertFalse(tableExists("repair_probe_t"), "a rejected repair executes no DDL");
    }

    private void assertLedgerUnchanged() {
        assertTrue(store.loadAllHistory().isEmpty(), "a rejected repair writes no history row");
        assertTrue(store.loadAllChanges().isEmpty(), "a rejected repair writes no change row");
    }

    private NopDbMigrationHistory seedPending(DbMigrationModel migration) {
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion(migration.getVersion());
        row.setState(LedgerStates.PENDING);
        row.setAttempt(0);
        row.setAttemptKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(0);
        row.setDescription("constructed " + migration.getVersion());
        row.setType("VERSIONED");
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

    private void markRunning(String version) {
        store.beginApply(version, LedgerStates.PENDING, 0, false, Collections.emptyMap());
    }

    private void markDirty(String version) {
        NopDbMigrationHistory row = history(version);
        store.finishApply(version, row.getAttempt(), LedgerStates.DIRTY, 0L, "test", "constructed dirty");
    }

    private NopDbMigrationHistory history(String version) {
        return store.loadHistory(version);
    }

    private List<NopDbMigrationChange> changeRows(String version, int attempt) {
        return store.loadChanges(version, attempt);
    }

    private NopDbMigrationChange insertChangeRow(DbMigrationModel migration, int order, String state,
                                                 LedgerRunKind runKind, int attempt, int applyAttempt) {
        DbChangeModel modelChange = migration.getChangeset().get(order);
        NopDbMigrationChange row = store.getLedgerModel().newChangeEntity();
        row.setVersion(migration.getVersion());
        row.setAttempt(attempt);
        row.setChangeId(modelChange.getId());
        row.setRunKind(runKind.name());
        row.setApplyAttempt(applyAttempt);
        row.setChangeOrder(order);
        row.setChangeType(modelChange.getType());
        row.setState(state);
        row.setChecksum(MigrationChecksumAlgorithms.changeChecksum(
                MigrationChecksumAlgorithms.currentVersion(), modelChange));
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledOn(LocalDateTime.now());
        store.insertChange(row);
        return row;
    }

    private MigrationContext context(DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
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

}

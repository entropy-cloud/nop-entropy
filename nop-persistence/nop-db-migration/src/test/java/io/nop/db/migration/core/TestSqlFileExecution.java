/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.metrics.GlobalMeterRegistry;
import io.nop.commons.type.StdSqlType;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.LoadDataColumnType;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.MigrationEventType;
import io.nop.db.migration.api.MigrationFileFingerprint;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.LoadDataChange;
import io.nop.db.migration.model.LoadDataColumnModel;
import io.nop.db.migration.model.SqlFileChange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_PROBLEM_CODES;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_VALIDATION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Execution, durable disposition and metric evidence of {@code <sqlFile>} and the
 * shared inline {@code <sql>} seam. All database assertions observe real H2 state;
 * driver failures are injected at the {@link IJdbcTemplate#executeUpdate} boundary.
 */
class TestSqlFileExecution extends AbstractMigrationTestCase {

    private static final String QS = "default";
    private static final String DIR = "/nop/db-migration/v3/sqlfile/";

    private MigrationEngine engine;
    private MigrationLedgerStore store;
    private List<io.nop.db.migration.api.MigrationEvent> events;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new MigrationEngine();
        store = new MigrationLedgerStore(jdbcTemplate, QS);
        new MigrationHistoryManager(jdbcTemplate, QS).ensureHistoryTableExists(dialect);
        events = new ArrayList<>();
        engine.addMigrationEventListener(events::add);
    }

    @Test
    void testSuccessfulFileExecutesEachUnitReportsBytesAndLeavesRowSlotsNull() throws Exception {
        long meterBefore = unsafeSqlMeter();
        DbMigrationModel migration = migration("40.0.1", file("sf-ok", DIR + "valid_two.sql", null));
        assertTrue(engine.migrate(context(migration)).isSuccess());
        assertEquals(2L, longValue("select count(*) from sf_ok"));
        assertEquals("SUCCEEDED", store.loadHistory("40.0.1").getState());
        assertEquals(1, eventsOf(MigrationEventType.CHANGE_SUCCEEDED, "sf-ok").size());
        assertEquals(3L, unsafeSqlMeter() - meterBefore);

        io.nop.db.migration.api.MigrationEvent event = singleEvent(
                MigrationEventType.CHANGE_SUCCEEDED, "sf-ok");
        long bytes = Files.size(Path.of("src/test/resources/_vfs" + DIR + "valid_two.sql"));
        assertEquals(bytes, event.getSourceBytes());
        assertNull(event.getDataRows());
        assertNull(event.getProcessedRows());
        assertNull(event.getInsertedRows());
        String evidence = store.loadBeforeImageContent("40.0.1",
                store.loadHistory("40.0.1").getApplyAttempt(), "sf-ok");
        assertNotNull(MigrationSourceEvidence.fingerprintOf(evidence));
        assertEquals(3L, MigrationSourceEvidence.fingerprintOf(evidence).getRowCount());
    }

    @Test
    void testPrefixFailureKeepsEarlierUnitsRetainsCountsAndMarksDirty() throws Exception {
        long meterBefore = unsafeSqlMeter();
        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                context(migration("40.0.2", file("sf-part", DIR + "partial.sql", null)))));
        assertEquals(ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE.getErrorCode(), error.getErrorCode());
        assertEquals("sf-part", error.getParam(ARG_CHANGE_ID));
        String detail = String.valueOf(error.getParam(ARG_DETAIL));
        assertTrue(detail.contains("failed after 2 successfully executed statement"), detail);
        assertFalse(detail.toLowerCase().contains("insert"), "the detail must not leak SQL text");
        assertFalse(detail.toLowerCase().contains("sf_part"), "the detail must not leak SQL or data");
        assertEquals(2L, unsafeSqlMeter() - meterBefore,
                "the committed first and second units are counted, the failed unit is not");
        assertEquals("DIRTY", store.loadHistory("40.0.2").getState());
        assertEquals(1L, longValue("select count(*) from sf_part"));
        io.nop.db.migration.api.MigrationEvent failed = singleEvent(
                MigrationEventType.CHANGE_FAILED, "sf-part");
        long bytes = Files.size(Path.of("src/test/resources/_vfs" + DIR + "partial.sql"));
        assertEquals(bytes, failed.getSourceBytes());
        assertNull(failed.getDataRows());
        assertNull(failed.getProcessedRows());
        assertNull(failed.getInsertedRows());
    }

    @Test
    void testH2FirstStatementRejectionIsCleanOnlyForProvablyRejectedSqlStateClass() {
        long meterBefore = unsafeSqlMeter();
        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                context(migration("40.0.3", file("sf-first-fail", DIR + "first_fail.sql", null)))));
        assertNotEquals(ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE.getErrorCode(), error.getErrorCode());
        assertEquals("FAILED", store.loadHistory("40.0.3").getState());
        assertEquals(0L, unsafeSqlMeter() - meterBefore);
        assertFalse(tableExists("no_such_sf_table"));
    }

    @Test
    void testSqlExceptionStateChainConflictsAndOrdinaryErrorsAreUnknownDirty() {
        assertUnknownFailure("40.1.0", sqlFailure("08006"), "state-08");
    }

    @Test
    void testSqlExceptionNextChainWithAnAllowedAndARejectedStateIsUnknownDirty() {
        SQLException allowedNext = new SQLException("allowed next", "23000");
        SQLException rejected = new SQLException("rejected first", "08006");
        rejected.setNextException(allowedNext);
        assertUnknownFailure("40.1.1", rejected, "get-next-mixed");
    }

    @Test
    void testSqlExceptionNextChainWithOnlyAllowedStatesIsClean() {
        SQLException bothAllowedFirst = new SQLException("allowed first", "23000");
        bothAllowedFirst.setNextException(new SQLException("allowed next", "42S02"));
        RuntimeException allowed = assertThrows(RuntimeException.class, () -> engine.migrate(
                context(migration("40.0.4", file("sf-two-allowed",
                        DIR + "first_fail.sql", null)),
                        failingSql(sqlFailureRuntime(bothAllowedFirst)))));
        assertFalse(allowed instanceof NopException
                && ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE.getErrorCode().equals(
                        ((NopException) allowed).getErrorCode()));
        assertEquals("FAILED", store.loadHistory("40.0.4").getState());
    }

    @Test
    void testOrdinaryNonSqlExceptionIsUnknownDirty() {
        assertUnknownFailure("40.1.2", new IllegalStateException("driver ack lost"), "ordinary");
    }

    private void assertFingerprintDriftRejected(DbMigrationModel migration) {
        NopException error = assertThrows(NopException.class, () -> engine.migrate(context(migration)));
        assertEquals(ERR_DB_MIGRATION_VALIDATION_FAILED.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_PROBLEM_CODES))
                .contains("SOURCE_FINGERPRINT_MISMATCH"), error.toString());
        assertEquals(1, engine.validate(context(migration)).getProblems(
                MigrationProblemCode.SOURCE_FINGERPRINT_MISMATCH).size());
    }

    private void assertUnknownFailure(String version, Throwable failure, String tag) {
        RuntimeException wrapped = failure instanceof RuntimeException
                ? (RuntimeException) failure : new RuntimeException(failure);
        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                context(migration(version, file("sf-" + tag, DIR + "first_fail.sql", null)),
                        failingSql(wrapped))));
        assertEquals(ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE.getErrorCode(), error.getErrorCode(), tag);
        assertEquals("DIRTY", store.loadHistory(version).getState(), tag);
    }

    @Test
    void testOpaqueWholeScriptIsDirtyEvenWhenH2ExecutedItAndTheFailureIsInAnAllowedClass()
            throws Exception {
        SqlFileChange change = file("sf-opaque", DIR + "filtered.sql", null);
        change.setSplitStatements(false);
        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                context(migration("40.0.5", change),
                        afterDelegate(new RuntimeException(SQL_FAILURE_23000)))));
        assertEquals(ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE.getErrorCode(), error.getErrorCode());
        assertEquals("DIRTY", store.loadHistory("40.0.5").getState());
        assertTrue(error.getParam(ARG_DETAIL).toString().contains("unknown at statement"));
    }

    @Test
    void testNonH2SingleCommandIsDirtyEvenWithAllowedStateBecauseH2ProofDoesNotApply() {
        IDialect named = namedDialect("mssql");
        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                context(migration("40.0.6", file("sf-mssql", DIR + "first_fail.sql", null)),
                        withDialect(failingSql(sqlFailureRuntime(SQL_FAILURE_23000)), named), named)));
        assertEquals(ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE.getErrorCode(), error.getErrorCode());
        assertEquals("DIRTY", store.loadHistory("40.0.6").getState());
    }

    @Test
    void testOpaqueMultiCommandFirstCommitThenClass23StaysDirty() {
        executeSql("CREATE TABLE sf_multi_first (id INT)");
        AtomicInteger calls = new AtomicInteger();
        SqlFileChange change = file("sf-opaque-multi", DIR + "mssql_multi.sql", null);
        change.setSplitStatements(false);
        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                context(migration("40.2.1", change), firstCommandCommitsThenFails(calls))));
        assertEquals(ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE.getErrorCode(), error.getErrorCode());
        assertEquals(1, calls.get(), "the whole opaque script is one executeUpdate");
        assertEquals("DIRTY", store.loadHistory("40.2.1").getState());
        assertEquals(1L, longValue("select count(*) from sf_multi_first"));
    }

    @Test
    void testSqlServerSplitTrueNoSemicolonMultiCommandFirstCommitThenClass23StaysDirty() {
        executeSql("CREATE TABLE sf_multi_first (id INT)");
        AtomicInteger calls = new AtomicInteger();
        IDialect named = namedDialect("mssql");
        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                context(migration("40.2.2", file("sf-mssql-multi", DIR + "mssql_multi.sql", null)),
                        withDialect(firstCommandCommitsThenFails(calls), named), named)));
        assertEquals(ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE.getErrorCode(), error.getErrorCode());
        assertEquals(1, calls.get(), "H2-side proof cannot split or validate the T-SQL batch");
        assertEquals("DIRTY", store.loadHistory("40.2.2").getState());
        assertEquals(1L, longValue("select count(*) from sf_multi_first"));
    }

    @Test
    void testInlineStripTrueExecutesStrippedEffectiveUnitsAndKeepsLegacyMeter() {
        String body = "--gone inline comment\n"
                + "CREATE TABLE sf_inline_strip (id INT);\n/*gone block*/ INSERT INTO sf_inline_strip VALUES (1);";
        io.nop.db.migration.model.SqlChange inline = inline("in-strip-exec", body);
        inline.setStripComments(true);
        List<String> executed = new ArrayList<>();
        long meterBefore = unsafeSqlMeter();
        assertTrue(engine.migrate(context(migration("40.3.0", inline),
                interceptSql(sql -> {
                    executed.add(sql.getText());
                    return jdbcTemplate.executeUpdate(sql);
                }))).isSuccess());
        assertEquals(2, executed.size());
        for (String sql : executed) {
            assertFalse(sql.contains("gone"), "stripComments must be consumed by execution");
        }
        assertEquals(1L, longValue("select count(*) from sf_inline_strip"));
        assertEquals(1L, unsafeSqlMeter() - meterBefore,
                "all-success inline still increments once, after all units succeed");
    }

    @Test
    void testFilteredMigrationRecordsRawZeroStatementFingerprintWithoutExecuting() throws Exception {
        long meterBefore = unsafeSqlMeter();
        SqlFileChange filtered = file("sf-filtered-evidence", DIR + "filtered.sql", Set.of("mssql"));
        assertTrue(engine.migrate(context(migration("40.3.1", filtered))).isSuccess());
        assertEquals("SUCCEEDED", store.loadHistory("40.3.1").getState());
        byte[] raw = Files.readAllBytes(Path.of("src/test/resources/_vfs" + DIR + "filtered.sql"));
        String evidence = store.loadBeforeImageContent("40.3.1",
                store.loadHistory("40.3.1").getApplyAttempt(), "sf-filtered-evidence");
        MigrationFileFingerprint fingerprint = MigrationSourceEvidence.fingerprintOf(evidence);
        assertNotNull(fingerprint);
        assertEquals(0L, fingerprint.getRowCount());
        assertEquals((long) raw.length, fingerprint.getByteCount());
        assertEquals(sha256(raw), fingerprint.getChecksum());
        assertEquals(DIR + "filtered.sql", MigrationSourceEvidence.resourcePathOf(evidence));
        assertEquals(0L, unsafeSqlMeter() - meterBefore);
        io.nop.db.migration.api.MigrationEvent event = singleEvent(
                MigrationEventType.CHANGE_SUCCEEDED, "sf-filtered-evidence");
        assertEquals((long) raw.length, event.getSourceBytes());
        assertNull(event.getDataRows());
        assertNull(event.getProcessedRows());
        assertNull(event.getInsertedRows());
    }

    @Test
    void testCommentOrWhitespaceDriftBlocksUntilOriginalBytesAreRestored() throws Exception {
        String name = "mutable-restore-" + java.util.UUID.randomUUID().toString().replace("-", "") + ".sql";
        String path = DIR + name;
        String original = "CREATE TABLE sf_drift_restore (id INT);\nINSERT INTO sf_drift_restore VALUES (1);\n";
        writeTemp(name, original);
        try {
            DbMigrationModel migration = migration("40.3.2", file("sf-drift-restore", path, null));
            assertTrue(engine.migrate(context(migration)).isSuccess());
            String originalEvidence = store.loadBeforeImageContent("40.3.2",
                    store.loadHistory("40.3.2").getApplyAttempt(), "sf-drift-restore");
            for (String changed : List.of(original + "   \n\t\n", original + "\n-- comment only\n")) {
                writeTemp(name, changed);
                assertFingerprintDriftRejected(migration);
                assertEquals("SUCCEEDED", store.loadHistory("40.3.2").getState());
                assertEquals(1L, longValue("select count(*) from sf_drift_restore"));
            }
            writeTemp(name, original);
            assertTrue(engine.migrate(context(migration)).isSuccess());
            assertEquals("SUCCEEDED", store.loadHistory("40.3.2").getState());
            assertEquals(1L, longValue("select count(*) from sf_drift_restore"),
                    "restoring original bytes permits idempotent skip, never re-execution");
            String restoredEvidence = store.loadBeforeImageContent("40.3.2",
                    store.loadHistory("40.3.2").getApplyAttempt(), "sf-drift-restore");
            assertEquals(originalEvidence, restoredEvidence);
        } finally {
            deleteTemp(name);
        }
    }

    @Test
    void testLostAcknowledgementAfterRealExecuteIsPartialWithCommittedData() {
        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                context(migration("40.0.7", file("sf-ack",
                        DIR + "mssql_unit.sql", null)),
                        withDialect(afterDelegate(new IllegalStateException("commit acknowledgement lost")),
                                namedDialect("mssql")), namedDialect("mssql"))));
        assertEquals(ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE.getErrorCode(), error.getErrorCode());
        assertEquals("DIRTY", store.loadHistory("40.0.7").getState());
        assertTrue(tableExists("sf_ms"));
        assertEquals(0L, longValue("select count(*) from sf_ms"));
    }

    @Test
    void testOpaqueOuterH2ExecuteAlwaysDirtyEvenForAllowedClass() {
        SqlFileChange change = file("sf-opaque2", DIR + "mssql_unit.sql", null);
        change.setSplitStatements(false);
        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                context(migration("40.0.8", change),
                        afterDelegate(new RuntimeException(SQL_FAILURE_23000)))));
        assertEquals(ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE.getErrorCode(), error.getErrorCode());
        assertEquals("DIRTY", store.loadHistory("40.0.8").getState());
        assertTrue(tableExists("sf_ms"), "real H2 execution followed by the lost acknowledgement");
    }

    @Test
    void testOuterDdlTransactionFailureRollsBackWholeScriptAndKeepsOriginalCleanFailure()
            throws Exception {
        executeSql("CREATE TABLE sf_tx (id INT PRIMARY KEY)");
        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                ddlContext(migration("40.0.9", file("sf-tx", DIR + "tx_two_inserts.sql", null)))));
        assertNotEquals(ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE.getErrorCode(), error.getErrorCode());
        assertEquals("FAILED", store.loadHistory("40.0.9").getState());
        assertEquals(0L, longValue("select count(*) from sf_tx"));
        assertEquals(0L, longValue("select count(*) from nop_db_migration_change "
                + "where version = '40.0.9'"));
    }

    @Test
    void testInlineScriptKeepsLegacyAtomicMeterAndMultiStatementExecution() {
        long meterBefore = unsafeSqlMeter();
        io.nop.db.migration.model.SqlChange inline = inline("in-one", "CREATE TABLE sf_inline (id INT); "
                + "INSERT INTO sf_inline VALUES (1);");
        assertTrue(engine.migrate(context(migration("40.0.10", inline))).isSuccess());
        assertEquals(1L, unsafeSqlMeter() - meterBefore,
                "an all-success inline script increments the legacy meter once, not once per unit");
        assertEquals(1L, longValue("select count(*) from sf_inline"));
        assertNull(singleEvent(MigrationEventType.CHANGE_SUCCEEDED, "in-one").getSourceBytes());
    }

    @Test
    void testInlineFailureAfterFirstUnitIsDirtyAndIncrementsNoMeter() {
        long meterBefore = unsafeSqlMeter();
        io.nop.db.migration.model.SqlChange inline = inline("in-fail",
                "CREATE TABLE sf_inline_fail (id INT PRIMARY KEY); INSERT INTO sf_inline_fail VALUES (1); "
                        + "INSERT INTO sf_inline_fail VALUES (1);");
        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                context(migration("40.0.11", inline))));
        assertEquals(ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE.getErrorCode(), error.getErrorCode());
        assertEquals(0L, unsafeSqlMeter() - meterBefore);
        assertEquals("DIRTY", store.loadHistory("40.0.11").getState());
        assertEquals(1L, longValue("select count(*) from sf_inline_fail"));
    }

    @Test
    void testInlineOpaqueFailureIsDirty() {
        io.nop.db.migration.model.SqlChange opaque = inline("in-opaque",
                "INSERT INTO no_such_inline_table VALUES (1); SELECT 1;");
        opaque.setSplitStatements(false);
        NopException opaqueError = assertThrows(NopException.class, () -> engine.migrate(
                context(migration("40.0.12", opaque))));
        assertEquals(ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE.getErrorCode(), opaqueError.getErrorCode());
        assertEquals("DIRTY", store.loadHistory("40.0.12").getState());
    }

    @Test
    void testInlineMalformedScriptHasNoDatabaseEffect() {
        io.nop.db.migration.model.SqlChange malformed = inline("in-malformed",
                "CREATE TABLE sf_never (id INT); SELECT 'unterminated");
        NopException malformedError = assertThrows(NopException.class, () -> engine.migrate(
                context(migration("40.0.13", malformed))));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_SQL_SCRIPT_MALFORMED.getErrorCode(),
                malformedError.getErrorCode());
        assertFalse(tableExists("sf_never"));
    }

    @Test
    @Timeout(20)
    void testInlineQuotedIdentifierOnlySegmentTerminatesAsTypedExecutionFailure() {
        io.nop.db.migration.model.SqlChange inline = inline("quoted-inline-exec", "`foo`;");
        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                context(migration("40.4.1", inline))));
        assertNotNull(error.getErrorCode());
        assertEquals("FAILED", store.loadHistory("40.4.1").getState());
    }

    @Test
    @Timeout(20)
    void testSqlFileQuotedIdentifierOnlySegmentTerminatesAsTypedExecutionFailure() {
        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                context(migration("40.4.2",
                        file("quoted-file-exec", DIR + "quoted_identifier_only.sql", null)))));
        assertNotNull(error.getErrorCode());
        assertEquals("FAILED", store.loadHistory("40.4.2").getState());
    }

    @Test
    void testPriorSuccessfulChangeIsNotAutomaticallyCompensatedForSqlPartial() {
        NopException sqlError = assertThrows(NopException.class, () -> engine.migrate(
                destructiveContext(migration("40.0.14",
                        createTable("keep-before-sql", "sf_keep_before"),
                        file("sf-later-part", DIR + "partial.sql", null)))));
        assertEquals(ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE.getErrorCode(), sqlError.getErrorCode());
        assertEquals("DIRTY", store.loadHistory("40.0.14").getState());
        assertTrue(tableExists("sf_keep_before"), "the previous successful change must remain");
        assertNotNull(sqlError.getParam(DbMigrationErrors.ARG_REASON));
    }

    @Test
    void testPriorSuccessfulChangeIsNotAutomaticallyCompensatedForLoadPartial() throws Exception {
        executeSql("CREATE TABLE ld_prev_target (id INTEGER PRIMARY KEY, name VARCHAR(20))");
        executeSql("INSERT INTO ld_prev_target VALUES (3, 'existing')");
        LoadDataChange load = load("ld-part", "ld_prev_target", "partial.csv");
        NopException loadError = assertThrows(NopException.class, () -> engine.migrate(
                destructiveContext(migration("40.0.15",
                        createTable("keep-before-load", "ld_keep_before"), load))));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_LOAD_DATA_PARTIAL_FAILURE.getErrorCode(),
                loadError.getErrorCode());
        assertEquals("DIRTY", store.loadHistory("40.0.15").getState());
        assertTrue(tableExists("ld_keep_before"),
                "partial loadData must not trigger automatic compensation of an earlier change");
    }

    @Test
    void testMutationAfterApplyIsRejectedByFingerprintValidationBeforeExecution() throws Exception {
        String name = "mutable-exec-" + java.util.UUID.randomUUID().toString().replace("-", "") + ".sql";
        String path = DIR + name;
        writeTemp(name, "CREATE TABLE sf_drift (id INT);\n");
        try {
            assertTrue(engine.migrate(context(migration("40.0.16", file("sf-drift", path, null))))
                    .isSuccess());
            assertEquals("SUCCEEDED", store.loadHistory("40.0.16").getState());
            writeTemp(name, "CREATE TABLE sf_drift_extra (id INT);\n");
            NopException error = assertThrows(NopException.class, () -> engine.migrate(
                    context(migration("40.0.16", file("sf-drift", path, null)))));
            assertEquals(ERR_DB_MIGRATION_VALIDATION_FAILED.getErrorCode(), error.getErrorCode());
            assertTrue(String.valueOf(error.getParam(ARG_PROBLEM_CODES))
                    .contains("SOURCE_FINGERPRINT_MISMATCH"), error.toString());
            assertEquals(1, engine.validate(context(migration("40.0.16",
                    file("sf-drift", path, null)))).getProblems(
                    MigrationProblemCode.SOURCE_FINGERPRINT_MISMATCH).size());
            assertFalse(tableExists("sf_drift_extra"), "no changed SQL or re-execution happened");
        } finally {
            deleteTemp(name);
        }
    }

    @Test
    void testDeferredSuccessEventIsPublishedOnlyAfterOuterCommitWithSqlFileBytes()
            throws Exception {
        executeSql("CREATE TABLE sf_tx (id INT PRIMARY KEY)");
        List<io.nop.db.migration.api.MigrationEvent> successEvents = new ArrayList<>();
        long[] rowsAtEvent = {-1};
        io.nop.db.migration.api.IMigrationEventListener listener = event -> {
            if (event.getType() == MigrationEventType.CHANGE_SUCCEEDED
                    && "sf-deferred".equals(event.getChangeId())) {
                rowsAtEvent[0] = longValue("select count(*) from sf_tx");
                successEvents.add(event);
            }
        };
        engine.addMigrationEventListener(listener);
        try {
            assertTrue(engine.migrate(ddlContext(migration("40.0.17",
                    file("sf-deferred", DIR + "tx_two_ok.sql", null)))).isSuccess());
        } finally {
            engine.removeMigrationEventListener(listener);
        }
        assertEquals(1, successEvents.size(), "one deferred event after the outer commit");
        assertEquals(2L, rowsAtEvent[0], "both inserts are visible when the event is published");
        long bytes = Files.size(Path.of("src/test/resources/_vfs" + DIR + "tx_two_ok.sql"));
        assertEquals(bytes, successEvents.get(0).getSourceBytes());
        assertNull(successEvents.get(0).getDataRows());
        assertNull(successEvents.get(0).getProcessedRows());
        assertNull(successEvents.get(0).getInsertedRows());
    }

    @Test
    void testCommitAcknowledgementLossDoesNotPublishADeferredSqlFileSuccessEvent()
            throws Exception {
        executeSql("CREATE TABLE sf_tx (id INT PRIMARY KEY)");
        List<String> txnEvents = new ArrayList<>();
        MigrationTransactionTestSupport.RecordingTransactionTemplate recorder =
                new MigrationTransactionTestSupport.RecordingTransactionTemplate(
                        jdbcTemplate.txn(), txnEvents);
        recorder.setAfterFirstOpenedUnit(() -> {
        });
        IDialect overridden = MigrationTransactionTestSupport.withDdlTransactionSupport(dialect, true);
        IJdbcTemplate seam = MigrationTransactionTestSupport.jdbcSeam(jdbcTemplate, recorder,
                querySpace -> overridden);
        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                context(migration("40.0.18", file("sf-ack-commit", DIR + "tx_two_ok.sql", null)),
                        seam, overridden)));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_TXN_OUTCOME_UNKNOWN.getErrorCode(),
                error.getErrorCode());
        assertEquals("SUCCEEDED", store.loadHistory("40.0.18").getState());
        assertEquals(2L, longValue("select count(*) from sf_tx"));
        assertTrue(eventsOf(MigrationEventType.CHANGE_SUCCEEDED, "sf-ack-commit").isEmpty(),
                "an unacknowledged commit must never emit a success event");
    }

    // ------------------------------------------------------------------
    // execution boundary helpers
    // ------------------------------------------------------------------

    private static final SQLException SQL_FAILURE_23000 =
            new SQLException("rejected", "23000");

    private static RuntimeException sqlFailure(String state) {
        return new RuntimeException("driver failure", new SQLException("rejected", state));
    }

    private static RuntimeException sqlFailureRuntime(SQLException error) {
        return new RuntimeException("driver failure", error);
    }

    private IJdbcTemplate failingSql(RuntimeException failure) {
        return interceptSql(sql -> {
            throw failure;
        });
    }

    private IJdbcTemplate afterDelegate(RuntimeException failure) {
        return interceptSql(sql -> {
            jdbcTemplate.executeUpdate(sql);
            throw failure;
        });
    }

    private IJdbcTemplate firstCommandCommitsThenFails(AtomicInteger calls) {
        return interceptSql(sql -> {
            calls.incrementAndGet();
            assertTrue(sql.getText().contains("sf_multi_first"));
            jdbcTemplate.executeUpdate(io.nop.core.lang.sql.SQL.begin()
                    .append("INSERT INTO sf_multi_first VALUES (1)").end());
            throw sqlFailureRuntime(SQL_FAILURE_23000);
        });
    }

    private IJdbcTemplate interceptSql(Function<io.nop.core.lang.sql.SQL, Object> migrationSql) {
        return (IJdbcTemplate) Proxy.newProxyInstance(IJdbcTemplate.class.getClassLoader(),
                new Class<?>[]{IJdbcTemplate.class}, (proxy, method, args) -> {
                    if ("executeUpdate".equals(method.getName()) && args != null && args.length == 1
                            && args[0] instanceof io.nop.core.lang.sql.SQL
                            && "migration-sql".equals(((io.nop.core.lang.sql.SQL) args[0]).getName())) {
                        return migrationSql.apply((io.nop.core.lang.sql.SQL) args[0]);
                    }
                    try {
                        return method.invoke(jdbcTemplate, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private IJdbcTemplate withDialect(IJdbcTemplate template, IDialect selectedDialect) {
        return (IJdbcTemplate) Proxy.newProxyInstance(IJdbcTemplate.class.getClassLoader(),
                new Class<?>[]{IJdbcTemplate.class}, (proxy, method, args) -> {
                    if ("getDialectForQuerySpace".equals(method.getName())) {
                        return selectedDialect;
                    }
                    try {
                        return method.invoke(template, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private IDialect namedDialect(String name) {
        return (IDialect) Proxy.newProxyInstance(IDialect.class.getClassLoader(),
                new Class<?>[]{IDialect.class}, (proxy, method, args) -> {
                    if ("getName".equals(method.getName())) {
                        return name;
                    }
                    try {
                        return method.invoke(dialect, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    // ------------------------------------------------------------------
    // context and model helpers
    // ------------------------------------------------------------------

    private MigrationContext context(DbMigrationModel migration) {
        return context(migration, null, dialect);
    }

    private MigrationContext context(DbMigrationModel migration, IJdbcTemplate template) {
        return context(migration, template, dialect);
    }

    private MigrationContext context(DbMigrationModel migration, IJdbcTemplate template,
                                     IDialect selectedDialect) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(template == null ? jdbcTemplate : template);
        context.setDialect(selectedDialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setAllowExisting(true);
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(List.of(migration)));
        return context;
    }

    private MigrationContext destructiveContext(DbMigrationModel migration) {
        MigrationContext context = context(migration);
        context.setAllowDestructiveRollback(true);
        return context;
    }

    private MigrationContext ddlContext(DbMigrationModel migration) {
        IDialect overridden = MigrationTransactionTestSupport.withDdlTransactionSupport(dialect, true);
        IJdbcTemplate seam = MigrationTransactionTestSupport.jdbcSeam(jdbcTemplate, jdbcTemplate.txn(),
                querySpace -> overridden);
        return context(migration, seam, overridden);
    }

    private DbMigrationModel migration(String version, DbChangeModel... changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("sqlFile execution test");
        migration.setChangeset(new ArrayList<>(Arrays.asList(changes)));
        return migration;
    }

    private SqlFileChange file(String id, String path, Set<String> filter) {
        SqlFileChange change = new SqlFileChange();
        change.setId(id);
        change.setType("sqlFile");
        change.setPath(path.startsWith("/") ? path.substring(1) : path);
        change.setDbTypeFilter(filter == null ? null : new java.util.LinkedHashSet<>(filter));
        return change;
    }

    private io.nop.db.migration.model.SqlChange inline(String id, String body) {
        io.nop.db.migration.model.SqlChange change = new io.nop.db.migration.model.SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setBody(body);
        change.setReason("test");
        return change;
    }

    private CreateTableChange createTable(String id, String name) {
        CreateTableChange change = new CreateTableChange();
        change.setId(id);
        change.setType("createTable");
        change.setName(name);
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.INTEGER);
        column.setPrimaryKey(true);
        column.setNullable(false);
        change.setColumns(List.of(column));
        return change;
    }

    private LoadDataChange load(String id, String table, String file) {
        LoadDataChange load = new LoadDataChange();
        load.setId(id);
        load.setType("loadData");
        load.setTableName(table);
        load.setFile("nop/db-migration/v3/" + file);
        load.setColumns(List.of(column("id", LoadDataColumnType.NUMERIC),
                column("name", LoadDataColumnType.STRING)));
        load.setBatchSize(1);
        return load;
    }

    private static LoadDataColumnModel column(String name, LoadDataColumnType type) {
        LoadDataColumnModel column = new LoadDataColumnModel();
        column.setName(name);
        column.setType(type);
        return column;
    }

    private List<io.nop.db.migration.api.MigrationEvent> eventsOf(
            MigrationEventType type, String changeId) {
        List<io.nop.db.migration.api.MigrationEvent> matching = new ArrayList<>();
        for (io.nop.db.migration.api.MigrationEvent event : events) {
            if (event.getType() == type && changeId.equals(event.getChangeId())) {
                matching.add(event);
            }
        }
        return matching;
    }

    private io.nop.db.migration.api.MigrationEvent singleEvent(MigrationEventType type,
                                                               String changeId) {
        List<io.nop.db.migration.api.MigrationEvent> matching = eventsOf(type, changeId);
        assertEquals(1, matching.size(), "expected one " + type + " for " + changeId);
        return matching.get(0);
    }

    private static long unsafeSqlMeter() {
        return (long) GlobalMeterRegistry.instance().counter(MigrationMetrics.METRIC_UNSAFE_SQL).count();
    }

    private long longValue(String sql) {
        Long value = jdbcTemplate.findLong(io.nop.core.lang.sql.SQL.begin().append(sql).end(), -1L);
        return value == null ? -1L : value;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void writeTemp(String name, String content) throws Exception {
        for (Path path : List.of(Path.of("src/test/resources/_vfs" + DIR + name),
                Path.of("target/test-classes/_vfs" + DIR + name))) {
            Files.createDirectories(path.getParent());
            Files.write(path, content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        io.nop.core.resource.VirtualFileSystem.instance().refresh(false);
    }

    private static void deleteTemp(String name) throws Exception {
        for (Path path : List.of(Path.of("src/test/resources/_vfs" + DIR + name),
                Path.of("target/test-classes/_vfs" + DIR + name))) {
            Files.deleteIfExists(path);
        }
        io.nop.core.resource.VirtualFileSystem.instance().refresh(false);
    }
}

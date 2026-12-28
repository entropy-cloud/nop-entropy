/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.sql.SQL;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.LoadDataColumnType;
import io.nop.db.migration.ScriptDryRun;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.IInverseChangeGenerator;
import io.nop.db.migration.api.IMigrationEventListener;
import io.nop.db.migration.api.InverseChangeContext;
import io.nop.db.migration.api.LoadDataStatement;
import io.nop.db.migration.api.MigrationEvent;
import io.nop.db.migration.api.MigrationEventType;
import io.nop.db.migration.api.MigrationFileFingerprint;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.executor.MigrationStatementExecutor;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.LoadDataChange;
import io.nop.db.migration.model.LoadDataColumnModel;
import io.nop.db.migration.model.SqlChange;
import io.nop.db.migration.render.MigrationRenderer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static io.nop.db.migration.DbMigrationErrors.ARG_ROW_INDEX;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOAD_DATA_PARTIAL_FAILURE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SOURCE_FINGERPRINT_MISMATCH;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * v3 WI1 execution closure: explicit per-chunk transactions, execution-stream fingerprint
 * verification and evidence persistence, inverse limit preservation, and dry-run
 * record/counter snapshots.
 */
class TestLoadDataExecutionSafety extends AbstractMigrationTestCase {
    private static final String QS = "default";
    private static final String DIR = "nop/db-migration/v3/";
    private static final String LOAD_DATA = ChangeTypes.LOAD_DATA;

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
    // explicit chunk transaction
    // ------------------------------------------------------------------

    @Test
    void testChunkTransactionRollsBackAllRowsOfAFailedBatch() {
        executeSql("CREATE TABLE ld_chunk_atomic (id INTEGER PRIMARY KEY, name VARCHAR(20))");
        executeSql("INSERT INTO ld_chunk_atomic (id, name) VALUES (2, 'existing')");
        LoadDataChange load = load("chunk-atomic", "ld_chunk_atomic", "partial.csv",
                List.of(col("id", LoadDataColumnType.NUMERIC), col("name", LoadDataColumnType.STRING)));
        load.setBatchSize(2);

        assertThrows(NopException.class, () -> engine.migrate(context(migration("3.5.0", load))));

        assertEquals(0L, longValue("select count(*) from ld_chunk_atomic where id = 1"),
                "the first row of a failed SELECT-less JDBC batch must be rolled back with its chunk");
        assertEquals(0L, longValue("select count(*) from ld_chunk_atomic where id = 3"));
        assertEquals(1L, longValue("select count(*) from ld_chunk_atomic"),
                "only the pre-existing row survives a chunk rolled back before any commit");
        assertEquals("FAILED", store.loadHistory("3.5.0").getState(),
                "no prior committed chunk exists, so a fully rolled-back first chunk is a clean FAILED");
        assertEquals(0L, longValue("select count(*) from ld_chunk_atomic where id = 1"));
    }

    @Test
    void testNonDivisibleFinalChunkCommitsAllRowsAndInverseDeletesAll() throws Exception {
        executeSql("CREATE TABLE ld_chunk_final (id INTEGER PRIMARY KEY, name VARCHAR(20))");
        long bytes = Files.size(Path.of("src/test/resources/_vfs/nop/db-migration/v3/partial.csv"));
        LoadDataChange load = load("chunk-final", "ld_chunk_final", "partial.csv",
                List.of(col("id", LoadDataColumnType.NUMERIC), col("name", LoadDataColumnType.STRING)));
        load.setDeleteKey("id");
        load.setBatchSize(2);
        load.setMaxBytes(bytes + 17);
        load.setMaxRows(3);
        DbMigrationModel migration = migration("3.6.0", load);
        assertTrue(engine.migrate(context(migration)).isSuccess());
        assertEquals(3L, longValue("select count(*) from ld_chunk_final"),
                "the non-divisible final chunk (size 1) must commit after the size-2 chunk");

        IInverseChangeGenerator generator = engine.getHandlerRegistry()
                .get(ChangeTypes.LOAD_DATA).getInverseGenerator();
        assertNotNull(generator);
        DbChangeModel generated = generator.generate(
                new InverseChangeContext(load, "3.6.0", 0, 1, null, null));
        assertTrue(generated instanceof LoadDataChange);
        LoadDataChange inverse = (LoadDataChange) generated;
        assertEquals(load.getMaxBytes(), inverse.getMaxBytes(), "inverse must preserve maxBytes");
        assertEquals(load.getMaxRows(), inverse.getMaxRows(), "inverse must preserve maxRows");
        assertTrue(inverse.isCompensation());

        assertTrue(engine.rollback(RollbackSelection.last(),
                context(migration)).isSuccess());
        assertEquals(0L, longValue("select count(*) from ld_chunk_final"),
                "compensation deletes the final non-divisible chunk too");
    }

    // ------------------------------------------------------------------
    // execution-stream fingerprint verification
    // ------------------------------------------------------------------

    @Test
    void testMutationBetweenRenderAndExecuteIsDetectedBeforeAnyCommitWithLargeBatch() throws Exception {
        executeSql("CREATE TABLE ld_mut_nocommit (id INTEGER PRIMARY KEY, name VARCHAR(20))");
        String file = tempName("nocommit");
        writeTempCsv(file, "id,name\n1,alpha\n2,beta\n");
        try {
            LoadDataChange load = load("mut-nocommit", "ld_mut_nocommit", file,
                    List.of(col("id", LoadDataColumnType.NUMERIC), col("name", LoadDataColumnType.STRING)));
            load.setBatchSize(10);
            MigrationContext renderContext = renderContext();
            MigrationRenderer renderer = new MigrationRenderer(engine.getHandlerRegistry(),
                    renderContext, dialect);
            List<MigrationStatement> statements = renderer.render(load, "3.7.0", 0);
            LoadDataStatement statement = (LoadDataStatement) statements.get(0);
            MigrationFileFingerprint rendered = statement.getFingerprint();

            writeTempCsv(file, "id,name\n1,alpha\n2,changed\n");

            MigrationContext executeContext = renderContext();
            NopException error = assertThrows(NopException.class,
                    () -> new MigrationStatementExecutor().executeAll(statements, executeContext));
            assertEquals(ERR_DB_MIGRATION_SOURCE_FINGERPRINT_MISMATCH.getErrorCode(), error.getErrorCode());
            assertEquals(0L, longValue("select count(*) from ld_mut_nocommit"),
                    "a batch held until EOF verifies the digest before its first commit");
            assertNull(executeContext.getVerifiedSourceFingerprint(),
                    "a failed verification must not supply success evidence");
            assertNotEquals(rendered, renderContext.getVerifiedSourceFingerprint());
        } finally {
            deleteTempCsv(file);
        }
    }

    @Test
    void testMutationBetweenRenderAndExecuteAfterEarlierChunkCommitsIsPartialAndReportsActualRows() throws Exception {
        executeSql("CREATE TABLE ld_mut_partial (id INTEGER PRIMARY KEY, name VARCHAR(20))");
        String file = tempName("partial");
        writeTempCsv(file, "id,name\n1,alpha\n2,beta\n");
        try {
            LoadDataChange load = load("mut-partial", "ld_mut_partial", file,
                    List.of(col("id", LoadDataColumnType.NUMERIC), col("name", LoadDataColumnType.STRING)));
            load.setBatchSize(1);
            MigrationContext renderContext = renderContext();
            MigrationRenderer renderer = new MigrationRenderer(engine.getHandlerRegistry(),
                    renderContext, dialect);
            List<MigrationStatement> statements = renderer.render(load, "3.8.0", 0);

            writeTempCsv(file, "id,name\n1,alpha\n2,changed\n");

            NopException error = assertThrows(NopException.class,
                    () -> new MigrationStatementExecutor().executeAll(statements, renderContext));
            assertEquals(ERR_DB_MIGRATION_LOAD_DATA_PARTIAL_FAILURE.getErrorCode(), error.getErrorCode());
            assertEquals(2L, error.getParam(ARG_ROW_INDEX),
                    "the error reports actual committed rows, not a batchSize multiple");
            assertEquals(2L, longValue("select count(*) from ld_mut_partial"));
            assertNull(renderContext.getVerifiedSourceFingerprint());
        } finally {
            deleteTempCsv(file);
        }
    }

    @Test
    void testEvidenceCapturePersistsExecutionFingerprintAndNeverReReadsTheMutatedFile() throws Exception {
        executeSql("CREATE TABLE ld_capture_mut (id INTEGER PRIMARY KEY, name VARCHAR(20))");
        String file = tempName("capture");
        writeTempCsv(file, "id,name\n1,alpha\n2,beta\n");
        try {
            LoadDataChange load = load("capture-mut", "ld_capture_mut", file,
                    List.of(col("id", LoadDataColumnType.NUMERIC), col("name", LoadDataColumnType.STRING)));
            MigrationContext executeContext = renderContext();
            MigrationRenderer renderer = new MigrationRenderer(engine.getHandlerRegistry(),
                    executeContext, dialect);
            engine.executeChange(load, executeContext, renderer, "3.9.0", 0);
            MigrationFileFingerprint executed = executeContext.getVerifiedSourceFingerprint();
            assertNotNull(executed);
            assertEquals(2L, executed.getRowCount());

            // A RUNNING intent row is the fencing state that updateBeforeImage requires.
            NopDbMigrationChange changeRow = newRunningChange("3.9.0", 1, "capture-mut");
            store.insertChange(changeRow);

            // Mutate after execution but before evidence capture would previously be visible
            // to captureSourceEvidence because it called provider.currentFingerprint again.
            writeTempCsv(file, "id,name\n1,alpha\n2,beta\n3,gamma\n");
            Method capture = MigrationEngine.class.getDeclaredMethod("captureSourceEvidence",
                    MigrationLedgerStore.class, NopDbMigrationChange.class, DbChangeModel.class,
                    MigrationContext.class);
            capture.setAccessible(true);
            try {
                capture.invoke(engine, store, changeRow, load, executeContext);
            } catch (InvocationTargetException e) {
                throw new AssertionError("captureSourceEvidence failed", e.getCause());
            }

            String evidence = store.loadBeforeImageContent("3.9.0", 1, "capture-mut");
            MigrationFileFingerprint persisted = MigrationSourceEvidence.fingerprintOf(evidence);
            assertEquals(executed, persisted,
                    "evidence must contain the execution-stream fingerprint, not a re-read of the changed file");
            assertEquals(2L, persisted.getRowCount());
        } finally {
            deleteTempCsv(file);
        }
    }

    @Test
    void testEvidenceCaptureFailureLeavesDirtyNotCleanFailedOrRunning() {
        executeSql("CREATE TABLE ld_evidence_fail (id INTEGER PRIMARY KEY, name VARCHAR(20))");
        LoadDataChange load = load("evidence-fail", "ld_evidence_fail", "partial.csv",
                List.of(col("id", LoadDataColumnType.NUMERIC), col("name", LoadDataColumnType.STRING)));
        DbMigrationModel migration = migration("3.13.0", load);
        MigrationContext context = context(migration);
        context.setJdbcTemplate(templateFailingSql("update-migration-before-image"));
        assertThrows(RuntimeException.class, () -> engine.migrate(context));

        assertEquals(3L, longValue("select count(*) from ld_evidence_fail"),
                "the SQL load executed and committed before the evidence write failed");
        NopDbMigrationHistory history = store.loadHistory("3.13.0");
        assertEquals("DIRTY", history.getState(),
                "a post-execution evidence failure must not look like a clean FAILED");
        NopDbMigrationChange change = store.loadChange("3.13.0", history.getApplyAttempt(),
                "evidence-fail");
        assertNotNull(change);
        assertEquals("FAILED", change.getState());
        assertNull(store.loadBeforeImageContent("3.13.0", history.getApplyAttempt(), "evidence-fail"));
    }

    // ------------------------------------------------------------------
    // F17 CLOB lifecycle re-check evidence
    // ------------------------------------------------------------------

    @Test
    void testFingerprintEvidenceIsWrittenWhileRunningAndReadableAfterSuccess() {
        executeSql("CREATE TABLE ld_lifecycle (id INTEGER PRIMARY KEY, name VARCHAR(20))");
        LoadDataChange load = load("lifecycle", "ld_lifecycle", "partial.csv",
                List.of(col("id", LoadDataColumnType.NUMERIC), col("name", LoadDataColumnType.STRING)));
        DbMigrationModel migration = migration("3.10.0", load);
        assertTrue(engine.migrate(context(migration)).isSuccess());

        NopDbMigrationHistory history = store.loadHistory("3.10.0");
        assertEquals("SUCCEEDED", history.getState());
        NopDbMigrationChange row = store.loadBeforeImageHeader("3.10.0", history.getApplyAttempt(),
                "lifecycle");
        assertEquals("NOT_CAPTURED", row.getBeforeImageStatus());
        assertEquals("FINGERPRINT", row.getBeforeImageKind());
        String evidence = store.loadBeforeImageContent("3.10.0", history.getApplyAttempt(), "lifecycle");
        assertNotNull(MigrationSourceEvidence.fingerprintOf(evidence),
                "the SUCCEEDED change still exposes the fingerprint sub-document after terminalization");

        // Store-level lifecycle: updateBeforeImage is fenced to a RUNNING row; the same
        // CLOB remains readable after the row transitions to SUCCEEDED.
        NopDbMigrationChange running = newRunningChange("3.10.0", 9, "lifecycle-running");
        store.insertChange(running);
        store.updateBeforeImage(running, MigrationSourceEvidence.STATUS, MigrationSourceEvidence.KIND,
                MigrationSourceEvidence.REASON, evidence);
        NopDbMigrationChange whileRunning = store.loadBeforeImageHeader("3.10.0", 9,
                "lifecycle-running");
        assertEquals("NOT_CAPTURED", whileRunning.getBeforeImageStatus());
        assertEquals("FINGERPRINT", whileRunning.getBeforeImageKind());
        assertEquals(evidence, store.loadBeforeImageContent("3.10.0", 9, "lifecycle-running"));

        store.finishChange(running, "SUCCEEDED", 0L, null, null);
        assertEquals("SUCCEEDED", store.loadChange("3.10.0", 9, "lifecycle-running").getState());
        NopDbMigrationChange afterSuccess = store.loadBeforeImageHeader("3.10.0", 9,
                "lifecycle-running");
        assertEquals("NOT_CAPTURED", afterSuccess.getBeforeImageStatus());
        assertEquals(evidence, store.loadBeforeImageContent("3.10.0", 9, "lifecycle-running"),
                "the beforeImage CLOB survives the RUNNING -> SUCCEEDED terminalization");
        assertNotNull(MigrationSourceEvidence.fingerprintOf(
                store.loadBeforeImageContent("3.10.0", 9, "lifecycle-running")));
    }

    private NopDbMigrationChange newRunningChange(String version, int attempt, String changeId) {
        NopDbMigrationChange row = store.getLedgerModel().newChangeEntity();
        row.setVersion(version);
        row.setAttempt(attempt);
        row.setApplyAttempt(attempt);
        row.setChangeId(changeId);
        row.setRunKind("APPLY");
        row.setChangeOrder(0);
        row.setChangeType(LOAD_DATA);
        row.setState("RUNNING");
        row.setChecksum(changeId + "-checksum");
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledOn(LocalDateTime.now());
        return row;
    }

    // ------------------------------------------------------------------
    // dry-run zero-write record + counter snapshot
    // ------------------------------------------------------------------

    @Test
    void testDryRunSkipAndExecuteLeaveEveryLedgerRecordAndWriteCounterUnchanged() {
        String skipFile = DIR + "missing-" + UUID.randomUUID().toString().replace("-", "") + ".csv";
        LoadDataChange skip = load("dry-skip-snap", "ld_not_created", skipFile,
                List.of(col("id", LoadDataColumnType.NUMERIC), col("name", LoadDataColumnType.STRING)));
        DbMigrationModel skipMigration = migration("3.11.0", skip);
        MigrationContext skipContext = context(skipMigration);
        skipContext.setSqlPreview(true);
        List<String> skipWrites = new ArrayList<>();
        skipContext.setJdbcTemplate(countingTemplate(skipWrites));
        List<String> skipBefore = ledgerSnapshot();
        MigrationPlanResult skipPlan = engine.migrateDryRun(skipContext);
        assertNotNull(skipPlan);
        assertEquals(skipBefore, ledgerSnapshot(), "dryRun=skip must not change any ledger row or CLOB");
        assertOnlyLockCarrierWrites(skipWrites);

        executeSql("CREATE TABLE ld_dry_snapshot (id INTEGER PRIMARY KEY, name VARCHAR(20))");
        LoadDataChange execute = load("dry-exec-snap", "ld_dry_snapshot", "partial.csv",
                List.of(col("id", LoadDataColumnType.NUMERIC), col("name", LoadDataColumnType.STRING)));
        execute.setDryRun(ScriptDryRun.EXECUTE);
        DbMigrationModel executeMigration = migration("3.12.0", execute);
        MigrationContext executeContext = context(executeMigration);
        executeContext.setSqlPreview(true);
        List<String> executeWrites = new ArrayList<>();
        executeContext.setJdbcTemplate(countingTemplate(executeWrites));
        List<String> executeBefore = ledgerSnapshot();
        MigrationPlanResult executePlan = engine.migrateDryRun(executeContext);
        assertNotNull(executePlan);
        assertEquals(executeBefore, ledgerSnapshot(),
                "dryRun=execute validates and renders but changes no history/change/before-image row");
        assertOnlyLockCarrierWrites(executeWrites);
        assertEquals(0L, longValue("select count(*) from ld_dry_snapshot"));
        assertNull(store.loadHistory("3.12.0"));
        MigrationPlanEntry entry = executePlan.getEntries().stream()
                .filter(e -> "3.12.0".equals(e.getVersion())).findFirst().orElseThrow();
        assertTrue(entry.getChanges().get(0).getStatements().get(0).isExecutable());
    }

    // ------------------------------------------------------------------
    // DDL-transaction-capable units: chunk REQUIRED joins the outer transaction
    // ------------------------------------------------------------------

    @Test
    void testDdlTransactionUnitRollsBackEarlierLoadDataChunksBeforeCleanFailed() {
        executeSql("CREATE TABLE ld_ddl_chunk (id INTEGER PRIMARY KEY, name VARCHAR(20))");
        executeSql("INSERT INTO ld_ddl_chunk (id, name) VALUES (2, 'existing')");
        LoadDataChange load = load("ddl-chunk", "ld_ddl_chunk", "partial.csv",
                List.of(col("id", LoadDataColumnType.NUMERIC), col("name", LoadDataColumnType.STRING)));
        load.setBatchSize(1);

        MigrationContext context = ddlTransactionalContext(jdbcTemplate, migration("3.16.0", load));
        assertThrows(RuntimeException.class, () -> engine.migrate(context));

        assertEquals(1L, longValue("select count(*) from ld_ddl_chunk"),
                "the outer unit rolls back the already-batched first chunk and the failed chunk");
        assertEquals(1L, longValue("select count(*) from ld_ddl_chunk where id = 2"));
        assertEquals("FAILED", store.loadHistory("3.16.0").getState(),
                "a fully rolled-back transactional unit is a clean FAILED, not DIRTY");
        assertEquals(0L, longValue("select count(*) from nop_db_migration_change where version = '3.16.0'"),
                "the rolled-back unit leaves no change ledger row");
    }

    @Test
    void testDdlTransactionUnitRollsBackLoadDataWhenEvidenceWriteFails() {
        executeSql("CREATE TABLE ld_ddl_evidence (id INTEGER PRIMARY KEY, name VARCHAR(20))");
        LoadDataChange load = load("ddl-evidence", "ld_ddl_evidence", "partial.csv",
                List.of(col("id", LoadDataColumnType.NUMERIC), col("name", LoadDataColumnType.STRING)));
        load.setBatchSize(2);

        List<MigrationEvent> events = new ArrayList<>();
        IMigrationEventListener listener = events::add;
        engine.addMigrationEventListener(listener);
        MigrationContext context = ddlTransactionalContext(templateFailingSql("update-migration-before-image"),
                migration("3.17.0", load));
        assertThrows(RuntimeException.class, () -> engine.migrate(context));

        assertEquals(0L, longValue("select count(*) from ld_ddl_evidence"),
                "an evidence failure rolls back all data chunks of the outer unit");
        assertEquals("FAILED", store.loadHistory("3.17.0").getState(),
                "rolled-back data is a clean FAILED, not a false DIRTY partial effect");
        assertEquals(0L, longValue("select count(*) from nop_db_migration_change where version = '3.17.0'"));
        assertFalse(hasLoadDataSuccessEvent(events),
                "a rolled-back evidence failure must not publish a loadData success event");
        engine.removeMigrationEventListener(listener);
    }

    @Test
    void testDdlTransactionUnitRollsBackLoadDataWhenLaterChangeFails() {
        executeSql("CREATE TABLE ld_ddl_later (id INTEGER PRIMARY KEY, name VARCHAR(20))");
        LoadDataChange load = load("ddl-later", "ld_ddl_later", "partial.csv",
                List.of(col("id", LoadDataColumnType.NUMERIC), col("name", LoadDataColumnType.STRING)));
        load.setBatchSize(1);
        SqlChange later = new SqlChange();
        later.setId("ddl-later-fail");
        later.setType("sql");
        later.setBody("INSERT INTO ld_ddl_missing_table (id) VALUES (1)");

        List<MigrationEvent> events = new ArrayList<>();
        IMigrationEventListener listener = events::add;
        engine.addMigrationEventListener(listener);
        MigrationContext context = ddlTransactionalContext(jdbcTemplate,
                migration("3.18.0", load, later));
        assertThrows(RuntimeException.class, () -> engine.migrate(context));

        assertEquals(0L, longValue("select count(*) from ld_ddl_later"),
                "a later failing change rolls back the successful loadData chunks and its ledger rows");
        assertEquals("FAILED", store.loadHistory("3.18.0").getState());
        assertEquals(0L, longValue("select count(*) from nop_db_migration_change where version = '3.18.0'"));
        assertFalse(hasLoadDataSuccessEvent(events),
                "a rolled-back later change must not publish the deferred loadData success event");
        engine.removeMigrationEventListener(listener);
    }

    @Test
    void testDdlTransactionSuccessPublishesLoadDataMetricsOnlyAfterOuterCommit() throws Exception {
        executeSql("CREATE TABLE ld_ddl_metrics_success (id INTEGER PRIMARY KEY, name VARCHAR(20))");
        LoadDataChange load = load("ddl-metrics-success", "ld_ddl_metrics_success", "partial.csv",
                List.of(col("id", LoadDataColumnType.NUMERIC), col("name", LoadDataColumnType.STRING)));
        load.setBatchSize(2);
        List<MigrationEvent> successEvents = new ArrayList<>();
        long[] rowsObservedAtEvent = {-1};
        IMigrationEventListener listener = event -> {
            if (event.getType() == MigrationEventType.CHANGE_SUCCEEDED
                    && LOAD_DATA.equals(event.getChangeType())) {
                rowsObservedAtEvent[0] = longValue(
                        "select count(*) from ld_ddl_metrics_success");
                successEvents.add(event);
            }
        };
        engine.addMigrationEventListener(listener);
        assertTrue(engine.migrate(ddlTransactionalContext(jdbcTemplate, migration("3.20.0", load))).isSuccess());

        assertEquals(1, successEvents.size());
        MigrationEvent success = successEvents.get(0);
        assertEquals(3L, rowsObservedAtEvent[0],
                "listeners receive the loadData success event only after the outer unit committed");
        assertEquals(Files.size(Path.of("src/test/resources/_vfs/" + DIR + "partial.csv")),
                success.getSourceBytes());
        assertEquals(3L, success.getDataRows());
        assertEquals(3L, success.getProcessedRows());
        assertEquals(3L, success.getInsertedRows());
        engine.removeMigrationEventListener(listener);
    }

    // ------------------------------------------------------------------
    // compensation execution uses the render fingerprint on the execution stream
    // ------------------------------------------------------------------

    @Test
    void testCompensationMutationBetweenRenderAndExecuteIsRejectedBeforeAnyDelete() throws Exception {
        // 12 rows / chunk 2 exercises multiple batches before the EOF verification.
        assertCompensationMutationRejectsAllDeletes("many", 12, 2, "3.19.0");
        // Exactly one full batch: the first chunk must not commit before fingerprint verification.
        assertCompensationMutationRejectsAllDeletes("exact", 6, 6, "3.21.0");
    }

    private void assertCompensationMutationRejectsAllDeletes(String tag, int rows, int batchSize,
                                                             String version) throws Exception {
        String table = "ld_comp_mut_" + tag;
        executeSql("CREATE TABLE " + table + " (id INTEGER PRIMARY KEY, name VARCHAR(20))");
        String file = tempName("comp-mut-" + tag);
        writeTempCsv(file, csvRows(rows, false));
        try {
            LoadDataChange load = load("comp-mut-" + tag, table, file,
                    List.of(col("id", LoadDataColumnType.NUMERIC), col("name", LoadDataColumnType.STRING)));
            load.setDeleteKey("id");
            load.setBatchSize(batchSize);
            assertTrue(engine.migrate(context(migration(version, load))).isSuccess());
            assertEquals(rows, longValue("select count(*) from " + table));

            IInverseChangeGenerator generator = engine.getHandlerRegistry()
                    .get(ChangeTypes.LOAD_DATA).getInverseGenerator();
            LoadDataChange inverse = (LoadDataChange) generator.generate(
                    new InverseChangeContext(load, version, 0, 1, null, null));
            assertTrue(inverse.isCompensation());
            MigrationContext renderContext = renderContext();
            MigrationRenderer renderer = new MigrationRenderer(engine.getHandlerRegistry(),
                    renderContext, dialect);
            List<MigrationStatement> statements = renderer.render(inverse, version, 0);
            assertTrue(((LoadDataStatement) statements.get(0)).isCompensation());

            writeTempCsv(file, csvRows(rows, true));
            NopException error = assertThrows(NopException.class,
                    () -> new MigrationStatementExecutor().executeAll(statements, renderContext));
            assertEquals(ERR_DB_MIGRATION_SOURCE_FINGERPRINT_MISMATCH.getErrorCode(),
                    error.getErrorCode(), "the DELETE stream must be verified against the rendered fingerprint");
            assertEquals(rows, longValue("select count(*) from " + table),
                    "no row is deleted from bytes that changed after render, even across full chunks");
        } finally {
            deleteTempCsv(file);
        }
    }

    private static String csvRows(int rows, boolean mutateLast) {
        StringBuilder csv = new StringBuilder("id,name\n");
        for (int i = 1; i <= rows; i++) {
            csv.append(i).append(',')
                    .append(mutateLast && i == rows ? "changed" : "row" + i).append('\n');
        }
        return csv.toString();
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private IJdbcTemplate countingTemplate(List<String> writes) {
        return (IJdbcTemplate) Proxy.newProxyInstance(IJdbcTemplate.class.getClassLoader(),
                new Class<?>[]{IJdbcTemplate.class}, (proxy, method, args) -> {
                    String name = method.getName();
                    if ("executeUpdate".equals(name) || "executeBatch".equals(name)
                            || "executeMultiSql".equals(name) || "upsertBatch".equals(name)) {
                        String sqlName = args != null && args.length > 0 && args[0] instanceof SQL
                                ? ((SQL) args[0]).getName() : "?";
                        writes.add(name + ":" + sqlName);
                    }
                    try {
                        return method.invoke(jdbcTemplate, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private IJdbcTemplate templateFailingSql(String failingSqlName) {
        return (IJdbcTemplate) Proxy.newProxyInstance(IJdbcTemplate.class.getClassLoader(),
                new Class<?>[]{IJdbcTemplate.class}, (proxy, method, args) -> {
                    if ("executeUpdate".equals(method.getName()) && args != null && args.length > 0
                            && args[0] instanceof SQL
                            && failingSqlName.equals(((SQL) args[0]).getName())) {
                        throw new IllegalStateException("simulated failure of " + failingSqlName);
                    }
                    try {
                        return method.invoke(jdbcTemplate, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private static boolean hasLoadDataSuccessEvent(List<MigrationEvent> events) {
        return events.stream().anyMatch(event -> event.getType() == MigrationEventType.CHANGE_SUCCEEDED
                && LOAD_DATA.equals(event.getChangeType()));
    }

    private MigrationContext ddlTransactionalContext(IJdbcTemplate delegate, DbMigrationModel... migrations) {
        IDialect overridden = MigrationTransactionTestSupport.withDdlTransactionSupport(dialect, true);
        IJdbcTemplate seam = MigrationTransactionTestSupport.jdbcSeam(delegate, delegate.txn(),
                querySpace -> overridden);
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(seam);
        context.setDialect(overridden);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        context.setAllowExisting(true);
        return context;
    }

    private void assertOnlyLockCarrierWrites(List<String> writes) {
        List<String> nonLock = writes.stream()
                .filter(w -> !w.startsWith("executeUpdate:migration-lock-lease-"))
                .collect(java.util.stream.Collectors.toList());
        assertEquals(Collections.emptyList(), nonLock,
                "the only permitted dry-run writes are lock carrier lease bookkeeping; got " + writes);
        assertFalse(writes.isEmpty(), "the dry-run lock carrier should show its bookkeeping writes");
    }

    /** Complete record snapshot of every ledger table (including before-image CLOB content). */
    private List<String> ledgerSnapshot() {
        List<String> snapshot = new ArrayList<>();
        for (String table : List.of("nop_db_migration_history", "nop_db_migration_change",
                "nop_db_migration_ledger_upgrade", "nop_db_migration_lock_lease",
                "nop_db_migration_lock_guard")) {
            if (!jdbcTemplate.existsTable(QS, table)) {
                continue;
            }
            List<String> rows = jdbcTemplate.findAll(
                    SQL.begin().append("select * from " + table + " order by 1").end(),
                    (r, n, c) -> Arrays.deepToString(r.getFieldValues()));
            snapshot.add(table + ":" + rows.size());
            snapshot.addAll(rows);
        }
        return snapshot;
    }

    private List<Path> fixturePaths(String file) {
        List<Path> paths = new ArrayList<>();
        paths.add(Path.of("src/test/resources/_vfs/" + DIR + file));
        paths.add(Path.of("target/test-classes/_vfs/" + DIR + file));
        return paths;
    }

    private String tempName(String tag) {
        return "execution-" + tag + "-" + UUID.randomUUID().toString().replace("-", "") + ".csv";
    }

    private void writeTempCsv(String file, String content) throws Exception {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        for (Path path : fixturePaths(file)) {
            Files.createDirectories(path.getParent());
            Files.write(path, bytes);
        }
        VirtualFileSystem.instance().refresh(false);
    }

    private void deleteTempCsv(String file) throws Exception {
        for (Path path : fixturePaths(file)) {
            Files.deleteIfExists(path);
        }
        VirtualFileSystem.instance().refresh(false);
    }

    private String stringValue(String sql) {
        return jdbcTemplate.findFirst(SQL.begin().append(sql).end(), (r, n, c) -> r.getString(0));
    }

    private long longValue(String sql) {
        Long value = jdbcTemplate.findLong(SQL.begin().append(sql).end(), -1L);
        return value == null ? -1L : value;
    }

    private LoadDataChange load(String id, String table, String file, List<LoadDataColumnModel> columns) {
        LoadDataChange load = new LoadDataChange();
        load.setId(id);
        load.setType(LOAD_DATA);
        load.setTableName(table);
        load.setFile(file.startsWith(DIR) ? file : DIR + file);
        load.setRelativeToMigrationFile(false);
        load.setColumns(columns);
        return load;
    }

    private static LoadDataColumnModel col(String name, LoadDataColumnType type) {
        LoadDataColumnModel column = new LoadDataColumnModel();
        column.setName(name);
        column.setType(type);
        return column;
    }

    private DbMigrationModel migration(String version, DbChangeModel... changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("loadData execution safety " + version);
        migration.setChangeset(new ArrayList<>(Arrays.asList(changes)));
        return migration;
    }

    private MigrationContext renderContext() {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setMigrationPaths(new ArrayList<>());
        return context;
    }

    private MigrationContext context(DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        context.setAllowExisting(true);
        return context;
    }
}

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
import io.nop.core.lang.sql.SqlHelper;
import io.nop.core.resource.ResourceHelper;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.dao.dialect.DialectManager;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dataset.IDataRow;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationEngine;
import io.nop.db.migration.core.MigrationOutOfOrderPolicy;
import io.nop.db.migration.core.MigrationResult;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.entity.NopDbMigrationLedgerUpgrade;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.RollbackDefinition;
import io.nop.db.migration.model.SqlChange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static io.nop.db.migration.DbMigrationErrors.ARG_BACKUP_TABLE_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_CAPABILITY;
import static io.nop.db.migration.DbMigrationErrors.ARG_DIALECT_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_INDEX_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_MAPPED_ROW_COUNT;
import static io.nop.db.migration.DbMigrationErrors.ARG_SOURCE_ROW_COUNT;
import static io.nop.db.migration.DbMigrationErrors.ARG_STAGE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNSUPPORTED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_BACKUP_INDEX_CONFLICT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_UPGRADE_IMPORT_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_UPGRADE_STATE_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_LOST;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The staged upgrade-ledger protocol (Phase 4): source shape detection,
 * independent marker bootstrap, D12 row mapping, stage re-entry after a crash,
 * the incomplete-upgrade rejection gate, dry-run/cleanup and the rollback policy
 * of imported versions.
 */
class TestMigrationLedgerUpgrade extends AbstractMigrationTestCase {

    private static final String QS = "default";
    private static final String HISTORY = MigrationLedgerModel.HISTORY_TABLE_NAME;
    private static final String CHANGE = MigrationLedgerModel.CHANGE_TABLE_NAME;
    private static final String MARKER = MigrationLedgerModel.MARKER_TABLE_NAME;
    private static final String BACKUP = HISTORY + "_v1";
    private static final String LONG_VERSION = "LONG" + "X".repeat(196);

    private MigrationLedgerModel ledgerModel;
    private MigrationLedgerStore store;
    private LedgerUpgradeMarkerStore markerStore;
    private MigrationLedgerUpgrade upgrade;

    @BeforeEach
    void setUpLedger() throws Exception {
        super.setUp();
        ledgerModel = MigrationLedgerModel.load();
        store = new MigrationLedgerStore(jdbcTemplate, QS, ledgerModel);
        markerStore = new LedgerUpgradeMarkerStore(jdbcTemplate, QS, ledgerModel);
        upgrade = new MigrationLedgerUpgrade(jdbcTemplate, QS, ledgerModel);
    }

    // ------------------------------------------------------------------
    // shape A / shape B mapping
    // ------------------------------------------------------------------

    @Test
    void testShapeAUpgradeMapsEveryRow() {
        executeScript("shape-a.sql");

        LedgerUpgradeResult result = runUpgrade();

        assertEquals(LedgerUpgradeStage.DONE.name(), result.getStage());
        assertEquals(LedgerTableInspection.LEGACY_SHAPE_V1_A, result.getSourceShape());
        assertEquals(5, result.getSourceRowCount());
        assertEquals(5, result.getMappedRowCount());
        assertEquals(LedgerUpgradeStage.DONE.name(), markerStage());
        assertTrue(tableExists(BACKUP), "the source table is kept as backup until cleanup");
        assertTrue(tableExists(CHANGE));
        assertTrue(jdbcTemplate.existsIndex(QS, null, HISTORY,
                "uk_nop_db_migration_history_version"));

        NopDbMigrationHistory init = store.loadHistory("1.0.0");
        assertEquals(LedgerStates.SUCCEEDED, init.getState());
        assertEquals("md5-a", init.getChecksum(), "the old checksum value is kept for audit");
        assertEquals(LedgerChecksumVersions.LEGACY_UNKNOWN, init.getChecksumVersion());
        assertEquals(Integer.valueOf(1), init.getAttempt());
        assertEquals(Integer.valueOf(1), init.getApplyAttempt());
        assertEquals(LedgerRunKind.APPLY.name(), init.getAttemptKind());
        assertEquals("VERSIONED", init.getType());
        assertNotNull(init.getInstalledOn());
        assertEquals(Long.valueOf(12L), init.getExecutionTime());

        assertEquals(LedgerStates.FAILED, store.loadHistory("1.0.1").getState());

        NopDbMigrationHistory unknown = store.loadHistory("1.0.2");
        assertEquals(LedgerStates.DIRTY, unknown.getState(), "success=null is an unknown outcome");
        assertNull(unknown.getChecksum());
        assertEquals(LedgerChecksumVersions.LEGACY_UNKNOWN, unknown.getChecksumVersion());
        assertNull(unknown.getInstalledOn());
        assertNull(unknown.getExecutionTime());
        assertEquals("VERSIONED", unknown.getType(), "a null type is derived from the version key");

        NopDbMigrationHistory repeatable = store.loadHistory("R__seed");
        assertEquals("REPEATABLE", repeatable.getType());
        assertEquals("md5-r", repeatable.getChecksum());

        NopDbMigrationHistory longVersion = store.loadHistory(LONG_VERSION);
        assertNotNull(longVersion, "a 200 character version must fit the v2 column precision");
        assertEquals(LedgerStates.SUCCEEDED, longVersion.getState());
    }

    @Test
    void testShapeBUpgradeDropsIdAndKeepsV1Columns() {
        executeScript("shape-b.sql");

        LedgerUpgradeResult result = runUpgrade();

        assertEquals(LedgerUpgradeStage.DONE.name(), result.getStage());
        assertEquals(LedgerTableInspection.LEGACY_SHAPE_V1_B, result.getSourceShape());
        assertTrue(tableExists(BACKUP));
        assertTrue(jdbcTemplate.existsIndex(QS, null, HISTORY,
                "uk_nop_db_migration_history_version"));

        NopDbMigrationHistory first = store.loadHistory("1.0.0");
        assertEquals(LedgerStates.SUCCEEDED, first.getState());
        assertEquals("dev", first.getContext());
        assertEquals("a,b", first.getLabels());
        assertEquals("boom", first.getErrorMessage());
        assertEquals(Long.valueOf(7L), first.getExecutionTime());
        assertEquals(LedgerChecksumVersions.LEGACY_UNKNOWN, first.getChecksumVersion());
        assertEquals("md5-b1", first.getChecksum());

        assertEquals(LedgerStates.FAILED, store.loadHistory("1.0.1").getState());
        assertEquals(2, historyVersions().size());
        assertEquals(2, new HashSet<>(historyVersions()).size(), "versions stay unique");
        assertNull(ledgerModel.getHistoryEntity().getColumn("id", true), "the v1 id column is dropped");
    }

    /**
     * Index names are schema-global: a v1 raw unique index named uk_version
     * stays on the backup after the rename. Because the v2 index names are
     * table-qualified they do not collide, and the upgrade never drops an index
     * of the backup.
     */
    @Test
    void testShapeBWithRawUniqueIndexKeepsTheBackupIndex() {
        executeScript("shape-b-raw-index.sql");
        assertTrue(jdbcTemplate.existsIndex(QS, null, HISTORY, "uk_version"));

        LedgerUpgradeResult result = runUpgrade();

        assertEquals(LedgerUpgradeStage.DONE.name(), result.getStage());
        assertTrue(jdbcTemplate.existsIndex(QS, null, BACKUP, "uk_version"),
                "the backup keeps its v1 index untouched");
        assertTrue(jdbcTemplate.existsIndex(QS, null, HISTORY,
                        "uk_nop_db_migration_history_version"),
                "the v2 history has its table-qualified unique index");
        assertEquals(2, countRows(BACKUP), "the backup keeps every row");
        assertEquals(2, historyVersions().size());
    }

    /**
     * If a v2 index name is already owned by the backup, the upgrade fails typed
     * and never drops the backup index (D4: the upgrade only adds).
     */
    @Test
    void testBackupIndexNameConflictIsTypedAndNeverDropsTheBackupIndex() {
        executeScript("shape-b.sql");
        executeSql("CREATE UNIQUE INDEX uk_nop_db_migration_history_version ON "
                + HISTORY + " (version)");

        NopException e = assertThrows(NopException.class, this::runUpgrade);

        assertEquals(ERR_DB_MIGRATION_LEDGER_BACKUP_INDEX_CONFLICT.getErrorCode(), e.getErrorCode());
        assertEquals("uk_nop_db_migration_history_version", e.getParam(ARG_INDEX_NAME));
        assertEquals(BACKUP, e.getParam(ARG_BACKUP_TABLE_NAME));
        assertTrue(tableExists(BACKUP));
        assertFalse(tableExists(HISTORY), "no v2 ledger may be created after the conflict");
        assertTrue(jdbcTemplate.existsIndex(QS, null, BACKUP,
                "uk_nop_db_migration_history_version"), "the backup index is never dropped");
        assertEquals(LedgerUpgradeStage.RENAMED.name(), markerStage());
    }

    /**
     * A lease lost between two stages aborts at the next stage boundary: the marker of the
     * finished stage is kept and no later stage writes anything.
     */
    @Test
    void testLostLeaseBetweenStagesAbortsBeforeNextMarkerWrite() {
        executeScript("shape-a.sql");
        AtomicInteger boundaries = new AtomicInteger();
        LedgerUpgradeOptions options = LedgerUpgradeOptions.defaults().withBoundaryCheck(() -> {
            if (boundaries.incrementAndGet() == 2) {
                throw new NopException(ERR_DB_MIGRATION_LOCK_LOST);
            }
        });

        NopException e = assertThrows(NopException.class, () -> upgrade.upgrade(dialect, options));

        assertEquals(ERR_DB_MIGRATION_LOCK_LOST.getErrorCode(), e.getErrorCode());
        assertEquals(2, boundaries.get(), "the boundary before the second stage is the abort point");
        assertEquals(LedgerUpgradeStage.RENAMED.name(), markerStage(),
                "the first stage's marker is kept; no later marker is written");
        assertTrue(tableExists(BACKUP), "the source was renamed by the first stage");
        assertFalse(tableExists(HISTORY), "the aborted stage created no ledger table");
    }

    // ------------------------------------------------------------------
    // re-entry, crash injection
    // ------------------------------------------------------------------

    @Test
    void testRerunFromImportedInsertsNothingAndStillReachesDone() {
        executeScript("shape-a.sql");
        runUpgrade();

        NopDbMigrationLedgerUpgrade marker = markerStore.load();
        markerStore.updateStage(LedgerUpgradeStage.DONE, LedgerUpgradeStage.IMPORTED,
                marker.getSourceRowCount(), marker.getMappedRowCount(), null);

        LedgerUpgradeResult rerun = runUpgrade();

        assertEquals(LedgerUpgradeStage.DONE.name(), rerun.getStage());
        assertEquals(0, rerun.getInsertedRowCount(),
                "VERIFIED counts mapped rows, not rows inserted by this pass");
        assertEquals(5, rerun.getMappedRowCount());
        assertAllRowsImported(5);
    }

    static Stream<Arguments> crashPoints() {
        return Stream.of(
                Arguments.of("upgrade-rename-ledger-source", 1, LedgerUpgradeStage.DETECTED),
                Arguments.of("update-ledger-upgrade-marker", 1, LedgerUpgradeStage.DETECTED),
                Arguments.of("update-ledger-upgrade-marker", 2, LedgerUpgradeStage.RENAMED),
                Arguments.of("update-ledger-upgrade-marker", 3, LedgerUpgradeStage.CREATED),
                Arguments.of("update-ledger-upgrade-marker", 4, LedgerUpgradeStage.IMPORTED),
                Arguments.of("update-ledger-upgrade-marker", 5, LedgerUpgradeStage.VERIFIED));
    }

    @ParameterizedTest
    @MethodSource("crashPoints")
    void testCrashAtEachStageIsResumedWithoutDuplicateRows(String sqlName, int occurrence,
                                                           LedgerUpgradeStage expectedStage) {
        executeScript("shape-a.sql");
        MigrationLedgerUpgrade crashing = new MigrationLedgerUpgrade(
                crashingJdbcTemplate(jdbcTemplate, sqlName, occurrence), QS, ledgerModel);

        assertThrows(RuntimeException.class,
                () -> crashing.upgrade(dialect, LedgerUpgradeOptions.defaults()));
        assertEquals(expectedStage.name(), markerStage());

        LedgerUpgradeResult resumed = runUpgrade();

        assertEquals(LedgerUpgradeStage.DONE.name(), resumed.getStage());
        assertAllRowsImported(5);
    }

    // ------------------------------------------------------------------
    // rejection gate
    // ------------------------------------------------------------------

    @ParameterizedTest
    @EnumSource(value = LedgerUpgradeStage.class,
            names = {"DETECTED", "RENAMED", "CREATED", "IMPORTED", "VERIFIED"})
    void testIncompleteStageBlocksMigrateAndRollback(LedgerUpgradeStage stage) {
        executeScript("shape-a.sql");
        markerStore.ensureTable(dialect);
        markerStore.insert(LedgerTableInspection.LEGACY_SHAPE_V1_A, HISTORY);
        if (stage != LedgerUpgradeStage.DETECTED) {
            markerStore.updateStage(LedgerUpgradeStage.DETECTED, stage, null, null, null);
        }

        NopException migrateError = assertThrows(NopException.class,
                () -> new MigrationEngine().migrate(newContext(Collections.emptyList())));
        assertEquals(ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE.getErrorCode(),
                migrateError.getErrorCode());
        assertEquals(stage.name(), migrateError.getParam(ARG_STAGE));

        NopException rollbackError = assertThrows(NopException.class,
                () -> new MigrationEngine().rollback(
                        migrationWithRollback("1.0.0", "DROP TABLE never_runs"),
                        newContext(Collections.emptyList())));
        assertEquals(ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE.getErrorCode(),
                rollbackError.getErrorCode());
    }

    @Test
    void testUpgradeBootstrapsMarkerIndependentlyAndMigrateStaysRejected() {
        executeScript("shape-a.sql");
        List<String> v1Columns = metaColumns(HISTORY);

        NopException mismatch = assertThrows(NopException.class,
                () -> new MigrationEngine().migrate(newContext(Collections.emptyList())));
        assertEquals(ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH.getErrorCode(), mismatch.getErrorCode());
        assertTrue(mismatch.getMessage().contains("upgrade-ledger"));
        assertFalse(tableExists(CHANGE), "the v1 ledger is never half-bootstrapped");
        assertEquals(v1Columns, metaColumns(HISTORY));

        MigrationLedgerUpgrade crashing = new MigrationLedgerUpgrade(
                crashingJdbcTemplate(jdbcTemplate, "upgrade-rename-ledger-source", 1), QS, ledgerModel);
        assertThrows(RuntimeException.class,
                () -> crashing.upgrade(dialect, LedgerUpgradeOptions.defaults()));

        assertTrue(tableExists(MARKER), "the marker table is created before the ledger is touched");
        assertEquals(LedgerUpgradeStage.DETECTED.name(), markerStage());
        assertFalse(tableExists(BACKUP));

        NopException blocked = assertThrows(NopException.class,
                () -> new MigrationEngine().migrate(newContext(Collections.emptyList())));
        assertEquals(ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE.getErrorCode(), blocked.getErrorCode());

        runUpgrade();
        assertUpgradeGateLiftedButImportedRowIsDirty();
    }

    // ------------------------------------------------------------------
    // dry-run / cleanup / unsupported dialect
    // ------------------------------------------------------------------

    @Test
    void testDryRunWritesNothing() {
        executeScript("shape-a.sql");
        List<String> before = metaColumns(HISTORY);
        int rowsBefore = countRows(HISTORY);

        LedgerUpgradeResult result = upgrade.upgrade(dialect, LedgerUpgradeOptions.dryRun());

        assertTrue(result.isDryRun());
        assertEquals(LedgerUpgradeStage.DETECTED.name(), result.getStage());
        assertEquals(5, result.getSourceRowCount());
        assertEquals(0, result.getMappedRowCount());
        assertFalse(tableExists(MARKER), "dry-run must not create the marker");
        assertFalse(tableExists(BACKUP), "dry-run must not rename");
        assertEquals(rowsBefore, countRows(HISTORY));
        assertEquals(before, metaColumns(HISTORY));
    }

    @Test
    void testCleanupRequiresDoneThenDropsBackupAndMarker() {
        executeScript("shape-a.sql");
        runUpgrade();
        assertTrue(tableExists(BACKUP));

        NopDbMigrationLedgerUpgrade marker = markerStore.load();
        markerStore.updateStage(LedgerUpgradeStage.DONE, LedgerUpgradeStage.IMPORTED,
                marker.getSourceRowCount(), marker.getMappedRowCount(), null);

        NopException notDone = assertThrows(NopException.class,
                () -> upgrade.upgrade(dialect, LedgerUpgradeOptions.cleanup()));
        assertEquals(ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE.getErrorCode(), notDone.getErrorCode());
        assertTrue(tableExists(BACKUP), "a non-DONE upgrade must not drop the backup");

        markerStore.updateStage(LedgerUpgradeStage.IMPORTED, LedgerUpgradeStage.DONE,
                marker.getSourceRowCount(), marker.getMappedRowCount(), null);

        LedgerUpgradeResult dry = upgrade.upgrade(dialect, LedgerUpgradeOptions.dryRunCleanup());
        assertFalse(dry.isCleanedUp());
        assertTrue(tableExists(BACKUP));

        LedgerUpgradeResult cleaned = upgrade.upgrade(dialect, LedgerUpgradeOptions.cleanup());
        assertTrue(cleaned.isCleanedUp());
        assertFalse(tableExists(BACKUP));
        assertNull(markerStore.load());

        assertUpgradeGateLiftedButImportedRowIsDirty();
    }

    /**
     * After a shape-A upgrade the v1 row whose {@code success} was NULL is imported as
     * {@code DIRTY}. The global gate therefore blocks migrate with a typed DIRTY error: the
     * upgrade gate is lifted (the error is no longer {@code LEDGER_UPGRADE_INCOMPLETE}), but the
     * unknown result still needs an explicit repair.
     */
    private void assertUpgradeGateLiftedButImportedRowIsDirty() {
        NopException dirty = assertThrows(NopException.class,
                () -> new MigrationEngine().migrate(newContext(Collections.emptyList())));
        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), dirty.getErrorCode(),
                "the upgrade gate is lifted; the imported unknown-result row blocks as DIRTY");
    }

    @Test
    void testUnsupportedRenameDialectIsTypedAndDoesNotEnterRenamed() {
        executeScript("shape-a.sql");
        MigrationLedgerUpgrade mysqlRename = mysqlRenameUpgrade();

        NopException e = assertThrows(NopException.class,
                () -> mysqlRename.upgrade(dialect, LedgerUpgradeOptions.defaults()));

        assertEquals(ERR_DB_MIGRATION_DIALECT_UNSUPPORTED.getErrorCode(), e.getErrorCode());
        assertEquals("renameTable", e.getParam(ARG_CAPABILITY));
        assertEquals("mysql", e.getParam(ARG_DIALECT_NAME));
        assertEquals(LedgerUpgradeStage.DETECTED.name(), markerStage(),
                "the marker must not enter RENAMED when the dialect can not rename");
        assertFalse(tableExists(BACKUP));
    }

    @Test
    void testUnsupportedRenameDialectDryRunWritesNoMarker() {
        executeScript("shape-a.sql");
        MigrationLedgerUpgrade mysqlRename = mysqlRenameUpgrade();

        NopException e = assertThrows(NopException.class,
                () -> mysqlRename.upgrade(dialect, LedgerUpgradeOptions.dryRun()));

        assertEquals(ERR_DB_MIGRATION_DIALECT_UNSUPPORTED.getErrorCode(), e.getErrorCode());
        assertFalse(tableExists(MARKER));
    }

    // ------------------------------------------------------------------
    // mapping failures, unknown tokens
    // ------------------------------------------------------------------

    @Test
    void testUnmappableRowStopsAtImportedWithCounts() {
        executeScript("shape-a-null-version.sql");

        NopException e = assertThrows(NopException.class, this::runUpgrade);

        assertEquals(ERR_DB_MIGRATION_LEDGER_UPGRADE_IMPORT_FAILED.getErrorCode(), e.getErrorCode());
        assertEquals(2, e.getParam(ARG_SOURCE_ROW_COUNT));
        assertEquals(1, e.getParam(ARG_MAPPED_ROW_COUNT));
        assertEquals(LedgerUpgradeStage.IMPORTED.name(), markerStage());
        assertEquals("1.0.0", store.loadHistory("1.0.0").getVersion());
        assertEquals(1, historyVersions().size());
    }

    @Test
    void testUnknownSourceShapeIsTypedError() {
        executeSql("CREATE TABLE " + HISTORY + " (foo INT)");

        NopException e = assertThrows(NopException.class, this::runUpgrade);

        assertEquals(ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH.getErrorCode(), e.getErrorCode());
        assertFalse(tableExists(MARKER));
    }

    @Test
    void testUnknownStageStringIsTypedError() {
        markerStore.ensureTable(dialect);
        markerStore.insert(LedgerTableInspection.LEGACY_SHAPE_V1_A, HISTORY);
        executeSql("UPDATE " + MARKER + " SET stage = 'BOGUS' WHERE id = 'upgrade'");

        NopException e = assertThrows(NopException.class, this::runUpgrade);
        assertEquals(ERR_DB_MIGRATION_LEDGER_UPGRADE_STATE_INVALID.getErrorCode(), e.getErrorCode());
        assertEquals("BOGUS", e.getParam(ARG_STAGE));

        NopException gate = assertThrows(NopException.class,
                () -> new MigrationEngine().migrate(newContext(Collections.emptyList())));
        assertEquals(ERR_DB_MIGRATION_LEDGER_UPGRADE_STATE_INVALID.getErrorCode(), gate.getErrorCode());
    }

    @Test
    void testMarkerIsAuxiliaryNotOneOfTheLedgerDataTables() {
        assertEquals(2, ledgerModel.getLedgerEntities().size());
        assertFalse(ledgerModel.getLedgerEntities().contains(ledgerModel.getMarkerEntity()));
        assertEquals(MARKER, ledgerModel.getMarkerEntity().getTableName());
        assertFalse(MARKER.equals(HISTORY));
        assertFalse(MARKER.equals(CHANGE));
    }

    // ------------------------------------------------------------------
    // end to end: v1 ledger + pending migration
    // ------------------------------------------------------------------

    @Test
    void testShapeAUpgradeThenMigratePendingVersion() {
        executeScript("shape-a.sql");
        runUpgrade();

        DbMigrationModel pending = migrationWithChanges("2.0.0",
                List.of(sqlChange("create-pending", "CREATE TABLE pending_e2e_t (id INT)")));

        MigrationEngine engine = new MigrationEngine();
        NopException dirty = assertThrows(NopException.class,
                () -> engine.migrate(newContext(List.of(pending))));
        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), dirty.getErrorCode(),
                "the imported unknown-result row blocks every migration until an explicit repair");
        assertFalse(tableExists("pending_e2e_t"));

        // the explicit repair is a later work item; simulate its ledger effect
        executeSql("UPDATE nop_db_migration_history SET state = 'SUCCEEDED' WHERE state IN ('DIRTY', 'FAILED')");
        MigrationContext migrateContext = newContext(List.of(pending));
        // the imported v1 ledger keeps a 200-char non-numeric applied version above 2.0.0,
        // so the pending version is out of order: the scenario explicitly chooses execute
        // (fail is the default policy)
        migrateContext.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.EXECUTE);
        MigrationResult result = engine.migrate(migrateContext);

        assertTrue(result.isSuccess());
        assertTrue(tableExists("pending_e2e_t"));
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("2.0.0").getState());
    }

    // ------------------------------------------------------------------
    // imported version rollback policy (D12)
    // ------------------------------------------------------------------

    @Test
    void testImportedVersionRollbackCreatesRollbackRunAndInverseRows() {
        executeScript("shape-a.sql");
        runUpgrade();
        executeSql("CREATE TABLE imported_probe (id INT)");

        MigrationResult result = new MigrationEngine().rollback(
                migrationWithRollback("1.0.0", "DROP TABLE imported_probe"),
                newContext(Collections.emptyList()));

        assertTrue(result.isSuccess());
        assertFalse(tableExists("imported_probe"));

        NopDbMigrationHistory row = store.loadHistory("1.0.0");
        assertEquals(LedgerStates.ROLLED_BACK, row.getState());
        assertEquals(Integer.valueOf(2), row.getAttempt());
        assertEquals(LedgerRunKind.ROLLBACK.name(), row.getAttemptKind());
        assertEquals(Integer.valueOf(1), row.getApplyAttempt(),
                "the imported forward attempt is preserved, not overwritten");

        assertTrue(store.loadChanges("1.0.0", 1).isEmpty(),
                "imported rows have no forward change rows and rollback must not fabricate them");
        List<NopDbMigrationChange> inverseRows = store.loadChanges("1.0.0", 2);
        assertEquals(1, inverseRows.size());
        NopDbMigrationChange inverse = inverseRows.get(0);
        assertEquals(LedgerRunKind.ROLLBACK.name(), inverse.getRunKind());
        assertEquals(Integer.valueOf(2), inverse.getAttempt());
        assertEquals(Integer.valueOf(1), inverse.getApplyAttempt());
        assertEquals(LedgerStates.SUCCEEDED, inverse.getState());
        assertNull(inverse.getCompensatedByAttempt());
    }

    @Test
    void testImportedVersionRollbackWithoutExplicitRollbackIsRejected() {
        executeScript("shape-a.sql");
        runUpgrade();

        DbMigrationModel noRollback = new DbMigrationModel();
        noRollback.setVersion("1.0.0");
        noRollback.setDescription("no rollback");

        NopException e = assertThrows(NopException.class,
                () -> new MigrationEngine().rollback(noRollback, newContext(Collections.emptyList())));
        assertEquals(ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE.getErrorCode(), e.getErrorCode());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
    }

    @Test
    void testImportedVersionRollbackMarkedImpossibleIsRejected() {
        executeScript("shape-a.sql");
        runUpgrade();

        DbMigrationModel impossible = new DbMigrationModel();
        impossible.setVersion("1.0.0");
        impossible.setDescription("impossible");
        RollbackDefinition rollback = new RollbackDefinition();
        rollback.setImpossible(true);
        impossible.setRollback(rollback);

        NopException e = assertThrows(NopException.class,
                () -> new MigrationEngine().rollback(impossible, newContext(Collections.emptyList())));
        assertEquals(ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE.getErrorCode(), e.getErrorCode());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
    }

    @Test
    void testImportedVersionRollbackFailureMarksDirty() {
        executeScript("shape-a.sql");
        runUpgrade();

        MigrationContext context = newContext(Collections.emptyList());
        context.setFailFast(false);
        MigrationResult result = new MigrationEngine().rollback(
                migrationWithRollback("1.0.0", "DROP TABLE does_not_exist_t"), context);

        assertFalse(result.isSuccess());
        assertEquals(LedgerStates.DIRTY, store.loadHistory("1.0.0").getState());
        List<NopDbMigrationChange> inverseRows = store.loadChanges("1.0.0", 2);
        assertEquals(1, inverseRows.size());
        assertEquals(LedgerStates.FAILED, inverseRows.get(0).getState());
        assertNull(inverseRows.get(0).getCompensatedByAttempt());
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private LedgerUpgradeResult runUpgrade() {
        return upgrade.upgrade(dialect, LedgerUpgradeOptions.defaults());
    }

    /**
     * Renders the rename through the mysql template (which has no RenameTable
     * override) while every other statement still runs on H2.
     */
    private MigrationLedgerUpgrade mysqlRenameUpgrade() {
        return new MigrationLedgerUpgrade(jdbcTemplate, QS, ledgerModel) {
            @Override
            protected String renderRename(IDialect ignored, String tableName, String newTableName) {
                return super.renderRename(DialectManager.instance().getDialect("mysql"),
                        tableName, newTableName);
            }
        };
    }

    private String markerStage() {
        NopDbMigrationLedgerUpgrade marker = markerStore.load();
        return marker == null ? null : marker.getStage();
    }

    private void executeScript(String name) {
        String text = ResourceHelper.readText(VirtualFileSystem.instance()
                .getResource("/nop/db-migration/upgrade/" + name));
        for (SQL sql : SqlHelper.splitSqlText(text)) {
            jdbcTemplate.executeUpdate(sql);
        }
    }

    private List<String> historyVersions() {
        List<String> versions = new ArrayList<>();
        jdbcTemplate.executeQuery(
                SQL.begin().querySpace(QS).sql("SELECT version FROM " + HISTORY).end(),
                dataSet -> {
                    for (IDataRow row : dataSet) {
                        versions.add(row.getString(0));
                    }
                    return null;
                });
        return versions;
    }

    private void assertAllRowsImported(int expected) {
        List<String> versions = historyVersions();
        assertEquals(expected, versions.size());
        assertEquals(expected, new HashSet<>(versions).size(), "no duplicated version row");
    }

    private List<String> metaColumns(String tableName) {
        return jdbcTemplate.getTableMeta(QS, tableName).getFieldMetas().stream()
                .map(field -> field.getFieldName().toUpperCase(Locale.ROOT) + ":" + field.getStdSqlType())
                .sorted().collect(Collectors.toList());
    }

    private MigrationContext newContext(List<DbMigrationModel> migrations) {
        MigrationContext context = new MigrationContext();
        // this test deliberately uses the <sql> escape hatch / legacy SQL
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(migrations);
        return context;
    }

    private DbMigrationModel migrationWithRollback(String version, String inverseSql) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("rollback " + version);
        RollbackDefinition rollback = new RollbackDefinition();
        rollback.setChanges(new ArrayList<>(List.of(sqlChange("inverse-1", inverseSql))));
        migration.setRollback(rollback);
        return migration;
    }

    private DbMigrationModel migrationWithChanges(String version, List<SqlChange> changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("pending " + version);
        migration.setChangeset(new ArrayList<>(changes));
        return migration;
    }

    private static SqlChange sqlChange(String id, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setBody(body);
        return change;
    }

    /**
     * Delegating {@link IJdbcTemplate} that throws before the {@code occurrence}-th
     * execution of the named SQL statement, simulating a crash at that point.
     */
    private static IJdbcTemplate crashingJdbcTemplate(IJdbcTemplate delegate, String sqlName,
                                                      int occurrence) {
        AtomicInteger counter = new AtomicInteger();
        return (IJdbcTemplate) Proxy.newProxyInstance(
                IJdbcTemplate.class.getClassLoader(),
                new Class<?>[]{IJdbcTemplate.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("executeUpdate") && args != null && args.length == 1
                            && args[0] instanceof SQL) {
                        SQL sql = (SQL) args[0];
                        if (sqlName.equals(sql.getName()) && counter.incrementAndGet() == occurrence) {
                            throw new IllegalStateException(
                                    "injected crash at " + sqlName + " #" + occurrence);
                        }
                    }
                    try {
                        return method.invoke(delegate, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }
}

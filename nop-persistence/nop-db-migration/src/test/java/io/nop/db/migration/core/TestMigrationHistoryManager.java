/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.ledger.LedgerChecksumVersions;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerModel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Test cases for MigrationHistoryManager. The persisted fact is the ledger
 * {@code state}; {@code success} is only a derived view, so every assertion
 * about "success" is expressed as a state assertion.
 */
class TestMigrationHistoryManager extends AbstractMigrationTestCase {

    private MigrationHistoryManager historyManager;

    @BeforeEach
    void setUpHistoryManager() throws Exception {
        super.setUp();
        historyManager = new MigrationHistoryManager(jdbcTemplate, "default");
    }

    @AfterEach
    void tearDownHistoryManager() throws Exception {
        super.tearDown();
    }

    @Test
    void testEnsureHistoryTableExists() {
        // Tables should not exist initially
        assertFalse(tableExists(MigrationHistoryManager.TABLE_NAME),
            "History table should not exist before ensureHistoryTableExists is called");

        // Create tables
        historyManager.ensureHistoryTableExists(dialect);

        // Tables should now exist
        assertTrue(tableExists(MigrationHistoryManager.TABLE_NAME),
            "History table should exist after ensureHistoryTableExists is called");
        assertTrue(tableExists(MigrationLedgerModel.CHANGE_TABLE_NAME),
            "Change table is part of the same ledger bootstrap");

        // Calling again should not fail (idempotent)
        historyManager.ensureHistoryTableExists(dialect);
        assertTrue(tableExists(MigrationHistoryManager.TABLE_NAME),
            "History table should still exist after calling ensureHistoryTableExists twice");
    }

    @Test
    void testGetExecutedVersions_NoTable() {
        Set<String> versions = historyManager.getExecutedVersions();
        assertNotNull(versions, "getExecutedVersions should return a non-null set");
        assertTrue(versions.isEmpty(), "getExecutedVersions should return empty set when table doesn't exist");
    }

    @Test
    void testGetExecutedVersions_EmptyTable() {
        historyManager.ensureHistoryTableExists(dialect);

        Set<String> versions = historyManager.getExecutedVersions();
        assertNotNull(versions, "getExecutedVersions should return a non-null set");
        assertTrue(versions.isEmpty(), "getExecutedVersions should return empty set when table is empty");
    }

    @Test
    void testGetExecutedVersions_WithMigrations() {
        historyManager.ensureHistoryTableExists(dialect);

        historyManager.recordMigration(newRecord("1.0.0", LedgerStates.SUCCEEDED, "Initial migration"));
        historyManager.recordMigration(newRecord("1.1.0", LedgerStates.SUCCEEDED, "Add users table"));
        historyManager.recordMigration(newRecord("1.2.0", LedgerStates.SUCCEEDED, "Add indexes"));

        Set<String> versions = historyManager.getExecutedVersions();
        assertEquals(3, versions.size(), "Should return 3 executed versions");
        assertTrue(versions.contains("1.0.0"), "Should contain version 1.0.0");
        assertTrue(versions.contains("1.1.0"), "Should contain version 1.1.0");
        assertTrue(versions.contains("1.2.0"), "Should contain version 1.2.0");
    }

    @Test
    void testGetExecutedVersionsUsesStatePredicate() {
        historyManager.ensureHistoryTableExists(dialect);

        historyManager.recordMigration(newRecord("applied", LedgerStates.SUCCEEDED, "applied"));
        historyManager.recordMigration(newRecord("marked", LedgerStates.MARKED_RAN, "marked ran"));
        historyManager.recordMigration(newRecord("failed", LedgerStates.FAILED, "failed"));
        historyManager.recordMigration(newRecord("dirty", LedgerStates.DIRTY, "dirty"));
        historyManager.recordMigration(newRecord("running", LedgerStates.RUNNING, "running"));
        historyManager.recordMigration(newRecord("rolled-back", LedgerStates.ROLLED_BACK, "rolled back"));

        Set<String> versions = historyManager.getExecutedVersions();
        assertEquals(Set.of("applied", "marked"), versions,
            "only SUCCEEDED/MARKED_RAN count as executed; FAILED/DIRTY/RUNNING/ROLLED_BACK do not");
    }

    @Test
    void testRecordMigration() {
        historyManager.ensureHistoryTableExists(dialect);

        MigrationRecord record = newRecord("1.0.0", LedgerStates.SUCCEEDED, "Test migration");
        record.setType("VERSIONED");
        record.setChecksum("test-checksum");
        record.setExecutionTime(100);
        record.setInstalledBy("test-user");

        historyManager.recordMigration(record);

        // Verify migration was recorded
        MigrationRecord retrieved = historyManager.getMigrationByVersion("1.0.0");
        assertNotNull(retrieved, "Migration should be retrievable after recording");
        assertEquals("1.0.0", retrieved.getVersion());
        assertEquals("Test migration", retrieved.getDescription());
        assertEquals("VERSIONED", retrieved.getType());
        assertEquals("test-checksum", retrieved.getChecksum());
        assertEquals(100, retrieved.getExecutionTime());
        assertEquals("test-user", retrieved.getInstalledBy());
        assertEquals(LedgerStates.SUCCEEDED, retrieved.getState());
        assertEquals(LedgerChecksumVersions.LEGACY_UNKNOWN, retrieved.getChecksumVersion(),
            "Phase 1 checksums have no algorithm version yet and must never be compared (D8)");
        assertEquals(Integer.valueOf(1), retrieved.getAttempt());
        assertEquals(LedgerRunKind.APPLY.name(), retrieved.getAttemptKind());
        assertEquals(Integer.valueOf(1), retrieved.getApplyAttempt());
        assertNotNull(retrieved.getInstalledOn(), "installed_on timestamp should be set");
    }

    @Test
    void testGetMigrationByVersion_NoTable() {
        MigrationRecord record = historyManager.getMigrationByVersion("1.0.0");
        assertNull(record, "Should return null when table doesn't exist");
    }

    @Test
    void testGetMigrationByVersion_NotFound() {
        historyManager.ensureHistoryTableExists(dialect);

        MigrationRecord record = historyManager.getMigrationByVersion("1.0.0");
        assertNull(record, "Should return null for non-existent version");
    }

    @Test
    void testGetMigrationByVersion_Found() {
        historyManager.ensureHistoryTableExists(dialect);

        MigrationRecord original = newRecord("1.5.0", LedgerStates.SUCCEEDED, "Found test");
        original.setType("REPEATABLE");
        original.setChecksum("found-checksum");
        original.setExecutionTime(200);
        original.setInstalledBy("test-user");
        original.setInstalledOn(new Date());

        historyManager.recordMigration(original);

        MigrationRecord retrieved = historyManager.getMigrationByVersion("1.5.0");
        assertNotNull(retrieved);
        assertEquals("1.5.0", retrieved.getVersion());
        assertEquals("Found test", retrieved.getDescription());
        assertEquals("REPEATABLE", retrieved.getType());
        assertEquals("found-checksum", retrieved.getChecksum());
        assertEquals(200, retrieved.getExecutionTime());
        assertEquals("test-user", retrieved.getInstalledBy());
        assertEquals(LedgerStates.SUCCEEDED, retrieved.getState());
    }

    @Test
    void testInstalledOnDateRoundTripsThroughLocalDateTimeBoundary() {
        historyManager.ensureHistoryTableExists(dialect);

        // the record keeps java.util.Date while the ledger column is a
        // java.time.LocalDateTime (ORM datetime domain): the boundary conversion
        // must preserve the instant to the millisecond
        Date installedOn = new Date(1_766_000_000_123L);
        MigrationRecord original = newRecord("1.7.0", LedgerStates.SUCCEEDED, "Boundary test");
        original.setInstalledOn(installedOn);

        historyManager.recordMigration(original);

        MigrationRecord retrieved = historyManager.getMigrationByVersion("1.7.0");
        assertNotNull(retrieved);
        assertNotNull(retrieved.getInstalledOn());
        assertEquals(installedOn.getTime(), retrieved.getInstalledOn().getTime(),
                "Date -> LocalDateTime -> Date must preserve the epoch milliseconds");
    }

    @Test
    void testMultipleQueries() {
        historyManager.ensureHistoryTableExists(dialect);

        // Record migrations in non-sequential order
        historyManager.recordMigration(newRecord("2.0.0", LedgerStates.SUCCEEDED, "Second migration"));
        MigrationRecord first = new MigrationRecord("1.0.0", "First migration", "c1", 50, "test");
        historyManager.recordMigration(first);
        historyManager.recordMigration(newRecord("3.0.0", LedgerStates.SUCCEEDED, "Third migration"));

        // getExecutedVersions should return all versions
        Set<String> versions = historyManager.getExecutedVersions();
        assertEquals(3, versions.size());

        // Each version should be retrievable
        assertNotNull(historyManager.getMigrationByVersion("1.0.0"));
        assertNotNull(historyManager.getMigrationByVersion("2.0.0"));
        assertNotNull(historyManager.getMigrationByVersion("3.0.0"));
    }

    @Test
    void testRecordMigrationFailedWithoutErrorMessageStaysFailed() {
        historyManager.ensureHistoryTableExists(dialect);

        // A failed record without an error message (e.g. an exception whose
        // getMessage() is null) must NOT be flipped to success, otherwise the
        // failed migration is skipped on every later run
        MigrationRecord failed = newRecord("1.0.0", LedgerStates.FAILED, "Failed migration");
        failed.setErrorMessage(null);
        historyManager.recordMigration(failed);

        assertFalse(historyManager.getExecutedVersions().contains("1.0.0"),
            "a failed record without error message must not be treated as executed");
        MigrationRecord retrieved = historyManager.getMigrationByVersion("1.0.0");
        assertNotNull(retrieved);
        assertEquals(LedgerStates.FAILED, retrieved.getState(),
            "the failed state must be persisted as explicitly set");
    }

    @Test
    void testErrorMessageIsPersisted() {
        historyManager.ensureHistoryTableExists(dialect);

        MigrationRecord failed = newRecord("1.0.0", LedgerStates.FAILED, "Failed migration");
        failed.setErrorCode("nop.err.test.boom");
        failed.setErrorMessage("boom");
        historyManager.recordMigration(failed);

        MigrationRecord retrieved = historyManager.getMigrationByVersion("1.0.0");
        assertEquals("boom", retrieved.getErrorMessage());
        assertEquals("nop.err.test.boom", retrieved.getErrorCode());
    }

    @Test
    void testRecordMigrationRejectsMissingState() {
        historyManager.ensureHistoryTableExists(dialect);

        MigrationRecord record = new MigrationRecord();
        record.setVersion("1.0.0");

        NopException e = assertThrows(NopException.class, () -> historyManager.recordMigration(record));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_INVALID_STATE_TRANSITION.getErrorCode(), e.getErrorCode());
    }

    @Test
    void testRecordMigrationReplacesExistingRecord() {
        historyManager.ensureHistoryTableExists(dialect);

        historyManager.recordMigration(newRecord("1.0.0", LedgerStates.FAILED, "Failed attempt"));

        // A retried migration succeeds: the failed row must be replaced, not
        // rejected with a primary key violation
        MigrationRecord success = newRecord("1.0.0", LedgerStates.SUCCEEDED, "Retry");
        success.setInstalledBy("test");
        assertDoesNotThrow(() -> historyManager.recordMigration(success));

        assertTrue(historyManager.getExecutedVersions().contains("1.0.0"),
            "replaced record should be the successful one");
        MigrationRecord retrieved = historyManager.getMigrationByVersion("1.0.0");
        assertNotNull(retrieved);
        assertEquals(LedgerStates.SUCCEEDED, retrieved.getState());
        assertEquals("Retry", retrieved.getDescription());
    }

    @Test
    void testRecordMigrationKeepsExistingRowWhenWriteFails() {
        historyManager.ensureHistoryTableExists(dialect);

        historyManager.recordMigration(newRecord("1.0.0", LedgerStates.SUCCEEDED, "old"));

        // A description longer than VARCHAR(500) makes the write fail. The old
        // DELETE+INSERT implementation deleted the previous row first, so the
        // failed write lost the version's history and the migration re-executed
        MigrationRecord tooLong = newRecord("1.0.0", LedgerStates.SUCCEEDED, "x".repeat(501));
        assertThrows(Exception.class, () -> historyManager.recordMigration(tooLong),
            "writing a too-long description must fail");

        MigrationRecord surviving = historyManager.getMigrationByVersion("1.0.0");
        assertNotNull(surviving, "the previous history row must survive a failed record attempt");
        assertEquals("old", surviving.getDescription());
    }

    @Test
    void testGetExecutedVersionsPropagatesFailure() {
        // Connection failures must not be swallowed into "table does not
        // exist", which would make every already-executed migration run again
        IJdbcTemplate failing = newRejectingJdbcTemplate(jdbcTemplate);
        MigrationHistoryManager manager = new MigrationHistoryManager(failing, "default");
        NopException e = assertThrows(NopException.class, manager::getExecutedVersions);
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_HISTORY_QUERY_FAILED.getErrorCode(), e.getErrorCode());
    }

    private MigrationRecord newRecord(String version, String state, String description) {
        MigrationRecord record = new MigrationRecord();
        record.setVersion(version);
        record.setDescription(description);
        record.setState(state);
        record.setInstalledBy("test");
        return record;
    }

    /**
     * Delegating proxy that fails every table existence probe, simulating an
     * unreachable database.
     */
    private static IJdbcTemplate newRejectingJdbcTemplate(IJdbcTemplate delegate) {
        return (IJdbcTemplate) java.lang.reflect.Proxy.newProxyInstance(
            IJdbcTemplate.class.getClassLoader(),
            new Class<?>[]{IJdbcTemplate.class},
            (proxy, method, args) -> {
                if (method.getName().equals("existsTable")) {
                    throw new IllegalStateException("connection rejected by test");
                }
                try {
                    return method.invoke(delegate, args);
                } catch (java.lang.reflect.InvocationTargetException ex) {
                    throw ex.getCause();
                }
            });
    }
}

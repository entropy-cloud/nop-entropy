/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.nop.api.core.exceptions.NopException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EXECUTION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static io.nop.db.migration.core.MigrationStartupStatus.FailureKind.CONFIGURATION;
import static io.nop.db.migration.core.MigrationStartupStatus.FailureKind.MIGRATION_EXECUTION;
import static io.nop.db.migration.core.MigrationStartupStatus.Outcome.DIRTY;
import static io.nop.db.migration.core.MigrationStartupStatus.Outcome.FAILED;
import static io.nop.db.migration.core.MigrationStartupStatus.Outcome.SUCCESS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D11/D2: the startup status carrier records failures under both policies, aggregates the
 * outcome matrix (dirty dominates failed dominates success) and only lets the warn policy
 * downgrade migration execution failures.
 */
class TestMigrationStartupStatus {

    private MigrationStartupStatus status;
    private long now;

    @BeforeEach
    void setUp() {
        status = new MigrationStartupStatus();
        now = 1_000L;
        status.setClock(() -> now);
    }

    @Test
    void testSuccessMatrix() {
        status.begin();
        now = 1_010L;
        status.recordSuccess("default");
        now = 1_020L;
        status.recordSuccess("secondary");
        now = 1_030L;
        status.finish();

        assertEquals(SUCCESS, status.getOutcome());
        assertFalse(status.hasFailure());
        assertTrue(status.isCompleted());
        assertEquals(1_000L, status.getStartTime());
        assertEquals(1_030L, status.getEndTime());
        assertEquals(2, status.getQuerySpaceStatuses().size());
        assertTrue(status.getQuerySpaceStatuses().get(0).isSuccess());
        assertEquals("secondary", status.getQuerySpaceStatuses().get(1).getQuerySpace());
    }

    @Test
    void testFailureIsKeptEvenWhenALaterQuerySpaceSucceeds() {
        status.begin();
        NopException error = new NopException(ERR_DB_MIGRATION_EXECUTION_FAILED)
                .param(ARG_VERSION, "1.0.0");
        status.recordFailure("alpha", error);
        status.recordSuccess("beta");
        status.finish();

        assertEquals(FAILED, status.getOutcome());
        assertEquals("alpha", status.getQuerySpace());
        assertEquals(ERR_DB_MIGRATION_EXECUTION_FAILED.getErrorCode(), status.getErrorCode());
        assertTrue(status.getMessage().contains(ERR_DB_MIGRATION_EXECUTION_FAILED.getErrorCode()));
        assertSame(error, status.getFirstFailure());
    }

    @Test
    void testDirtyDominatesFailedAndSuccess() {
        status.begin();
        status.recordSuccess("a");
        status.recordFailure("b", new NopException(ERR_DB_MIGRATION_EXECUTION_FAILED).param(ARG_VERSION, "1"));
        status.recordFailure("c", new NopException(ERR_DB_MIGRATION_MIGRATION_DIRTY));
        status.finish();

        assertEquals(DIRTY, status.getOutcome(), "a dirty run is never reported as a plain failure");
        assertEquals("b", status.getQuerySpace(), "the first failure keeps the querySpace identity");
        assertEquals(3, status.getQuerySpaceStatuses().size());
    }

    @Test
    void testWarnPolicyRecordsTheFailureAndContinues() {
        Logger logger = (Logger) LoggerFactory.getLogger(MigrationStartupStatus.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            status.begin();
            NopException error = new NopException(ERR_DB_MIGRATION_EXECUTION_FAILED).param(ARG_VERSION, "1.0.0");

            boolean mayContinue = status.handleFailure(
                    MigrationStartupFailPolicy.WARN, MIGRATION_EXECUTION, "default", error);

            assertTrue(mayContinue, "warn covers a migration execution failure");
            assertEquals(FAILED, status.getOutcome(), "warn still records the error state");
            assertEquals(ERR_DB_MIGRATION_EXECUTION_FAILED.getErrorCode(), status.getErrorCode());
            assertTrue(appender.list.stream().anyMatch(event -> event.getLevel() == Level.ERROR),
                    "warn logs the failure as an ERROR (not silent)");
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void testFailPolicyRethrowsTheOriginalError() {
        status.begin();
        NopException error = new NopException(ERR_DB_MIGRATION_EXECUTION_FAILED).param(ARG_VERSION, "1.0.0");

        NopException thrown = assertThrows(NopException.class,
                () -> status.handleFailure(MigrationStartupFailPolicy.FAIL, MIGRATION_EXECUTION, "default", error));

        assertSame(error, thrown, "the original typed error is preserved, not wrapped");
        assertEquals(FAILED, status.getOutcome());
        assertNotNull(status.getFirstFailure());
    }

    @Test
    void testWarnPolicyNeverDowngradesConfigurationFailures() {
        status.begin();
        NopException error = new NopException(ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID);

        NopException thrown = assertThrows(NopException.class,
                () -> status.handleFailure(MigrationStartupFailPolicy.WARN, CONFIGURATION, "default", error));

        assertSame(error, thrown, "warn covers the migration execution, not the entry configuration");
        assertEquals(FAILED, status.getOutcome());
    }

    @Test
    void testRecordingAfterCompletionIsRejected() {
        status.begin();
        status.finish();

        assertThrows(IllegalStateException.class, () -> status.recordSuccess("late"));

        status.begin();
        status.recordSuccess("fresh");
        assertEquals(SUCCESS, status.getOutcome(), "begin() starts a new run");
        assertEquals(1, status.getQuerySpaceStatuses().size());
    }
}

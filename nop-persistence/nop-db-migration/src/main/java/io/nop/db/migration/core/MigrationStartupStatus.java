/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.LongSupplier;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_COMPENSATION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;

/**
 * The startup migration status carrier (D11): the last startup run's outcome, error code,
 * message, failing querySpace, start/end times and one summary per querySpace.
 *
 * <p>Both startup policies write it: {@code fail} records the state and then aborts the
 * startup, {@code warn} records the same state, logs the error and lets the application
 * continue. The carrier is therefore never a success-only view: a failure under
 * {@code warn} stays queryable as {@link Outcome#FAILED} / {@link Outcome#DIRTY}.</p>
 *
 * <p>{@link #handleFailure} is also the single place that decides whether a failure may be
 * downgraded. Only a migration <em>execution</em> failure under {@code warn} can be; a
 * configuration or precheck failure is always rethrown, because the policy covers the
 * migration execution, not the entry configuration (D2).</p>
 *
 * <p>The container declares one singleton instance; this class holds no static state.</p>
 */
public class MigrationStartupStatus {
    private static final Logger LOG = LoggerFactory.getLogger(MigrationStartupStatus.class);

    /**
     * The outcome of a startup migration. The severity order is the aggregation order:
     * a dirty run is never reported as a plain failure or a success.
     */
    public enum Outcome {
        SUCCESS(0), FAILED(1), DIRTY(2);

        private final int severity;

        Outcome(int severity) {
            this.severity = severity;
        }

        public int getSeverity() {
            return severity;
        }

        public Outcome worst(Outcome other) {
            if (other == null || other.severity <= severity) {
                return this;
            }
            return other;
        }
    }

    /**
     * The kind of a startup failure. The startup policy may only downgrade
     * {@link #MIGRATION_EXECUTION}; configuration and precheck failures always abort.
     */
    public enum FailureKind {
        MIGRATION_EXECUTION,
        CONFIGURATION
    }

    /**
     * One querySpace's summary of the last startup run.
     */
    public static final class QuerySpaceStatus {
        private final String querySpace;
        private final Outcome outcome;
        private final String errorCode;
        private final String message;
        private final long time;

        QuerySpaceStatus(String querySpace, Outcome outcome, String errorCode, String message, long time) {
            this.querySpace = querySpace;
            this.outcome = outcome;
            this.errorCode = errorCode;
            this.message = message;
            this.time = time;
        }

        public String getQuerySpace() {
            return querySpace;
        }

        public Outcome getOutcome() {
            return outcome;
        }

        public String getErrorCode() {
            return errorCode;
        }

        public String getMessage() {
            return message;
        }

        public long getTime() {
            return time;
        }

        public boolean isSuccess() {
            return outcome == Outcome.SUCCESS;
        }

        @Override
        public String toString() {
            return "QuerySpaceStatus[querySpace=" + querySpace + ",outcome=" + outcome
                    + ",errorCode=" + errorCode + "]";
        }
    }

    private LongSupplier clock = System::currentTimeMillis;

    private final List<QuerySpaceStatus> querySpaceStatuses = new ArrayList<>();

    private Outcome outcome;
    private String errorCode;
    private String message;
    private String querySpace;
    private long startTime = -1L;
    private long endTime = -1L;
    private boolean started;
    private boolean completed;
    private Throwable firstFailure;

    /**
     * Test seam: the time source of the status entries.
     */
    public void setClock(LongSupplier clock) {
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }

    /**
     * Starts a new run: clears the previous status and records the start time.
     */
    public synchronized void begin() {
        querySpaceStatuses.clear();
        outcome = null;
        errorCode = null;
        message = null;
        querySpace = null;
        startTime = clock.getAsLong();
        endTime = -1L;
        started = true;
        completed = false;
        firstFailure = null;
    }

    public synchronized void recordSuccess(String querySpace) {
        ensureStarted();
        querySpaceStatuses.add(new QuerySpaceStatus(querySpace, Outcome.SUCCESS, null, null, clock.getAsLong()));
        outcome = outcome == null ? Outcome.SUCCESS : outcome.worst(Outcome.SUCCESS);
    }

    public synchronized void recordFailure(String querySpace, Throwable error) {
        Outcome failureOutcome = classify(error);
        recordFailure(querySpace, failureOutcome, errorCodeOf(error), messageOf(error), error);
    }

    public synchronized void recordFailure(String querySpace, Outcome failureOutcome,
                                           String errorCode, String message) {
        recordFailure(querySpace, failureOutcome, errorCode, message, null);
    }

    private void recordFailure(String querySpace, Outcome failureOutcome, String errorCode,
                               String message, Throwable error) {
        ensureStarted();
        Outcome recorded = failureOutcome == null ? Outcome.FAILED : failureOutcome;
        querySpaceStatuses.add(
                new QuerySpaceStatus(querySpace, recorded, errorCode, message, clock.getAsLong()));
        outcome = outcome == null ? recorded : outcome.worst(recorded);
        if (this.errorCode == null) {
            this.errorCode = errorCode;
            this.message = message;
            this.querySpace = querySpace;
            this.firstFailure = error;
        }
    }

    /**
     * Seals the run: aggregates the per-querySpace outcomes (dirty dominates failed, failed
     * dominates success) and records the end time.
     */
    public synchronized void finish() {
        ensureStarted();
        if (outcome == null) {
            outcome = Outcome.SUCCESS;
        }
        endTime = clock.getAsLong();
        completed = true;
    }

    /**
     * Records a failure and decides whether the startup may continue.
     *
     * <p>The {@code warn} policy downgrades only a {@link FailureKind#MIGRATION_EXECUTION}
     * failure: it records the state, logs an ERROR and returns {@code true}. Every other
     * combination (the {@code fail} policy, or any configuration/precheck failure) records
     * the state and rethrows the original error, so a {@code warn} policy never hides an
     * invalid configuration.</p>
     *
     * @return {@code true} when the caller may continue the startup
     */
    public synchronized boolean handleFailure(MigrationStartupFailPolicy policy, FailureKind kind,
                                              String querySpace, RuntimeException error) {
        recordFailure(querySpace, error);
        if (policy == MigrationStartupFailPolicy.WARN && kind == FailureKind.MIGRATION_EXECUTION) {
            LOG.error("nop.db.migration.startup-failed: querySpace={}, outcome={}, errorCode={}, "
                            + "policy={}: the failure is recorded and the startup continues",
                    querySpace, outcome, errorCode, policy, error);
            return true;
        }
        throw error;
    }

    public synchronized Outcome getOutcome() {
        return outcome;
    }

    public synchronized String getErrorCode() {
        return errorCode;
    }

    public synchronized String getMessage() {
        return message;
    }

    /**
     * The querySpace of the first recorded failure.
     */
    public synchronized String getQuerySpace() {
        return querySpace;
    }

    public synchronized long getStartTime() {
        return startTime;
    }

    public synchronized long getEndTime() {
        return endTime;
    }

    public synchronized boolean isStarted() {
        return started;
    }

    public synchronized boolean isCompleted() {
        return completed;
    }

    public synchronized boolean hasFailure() {
        return outcome != null && outcome != Outcome.SUCCESS;
    }

    public synchronized List<QuerySpaceStatus> getQuerySpaceStatuses() {
        return Collections.unmodifiableList(new ArrayList<>(querySpaceStatuses));
    }

    /**
     * The first failure as a throwable, or {@code null} when none was recorded.
     */
    public synchronized Throwable getFirstFailure() {
        return firstFailure;
    }

    private void ensureStarted() {
        if (completed) {
            throw new IllegalStateException(
                    "the startup status is already completed; call begin() to start a new run");
        }
        if (!started) {
            begin();
        }
    }

    /**
     * A dirty error is reported as {@link Outcome#DIRTY}; every other error as
     * {@link Outcome#FAILED}.
     */
    static Outcome classify(Throwable error) {
        String code = errorCodeOf(error);
        if (ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode().equals(code)
                || ERR_DB_MIGRATION_COMPENSATION_FAILED.getErrorCode().equals(code)) {
            return Outcome.DIRTY;
        }
        return Outcome.FAILED;
    }

    static String errorCodeOf(Throwable error) {
        Throwable current = error;
        // the typed error may be wrapped by an adapter: the first NopException wins
        while (current != null) {
            if (current instanceof NopException) {
                return ((NopException) current).getErrorCode();
            }
            current = current.getCause();
        }
        return null;
    }

    static String messageOf(Throwable error) {
        return error == null ? null : error.getMessage();
    }
}

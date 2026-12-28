/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.api.IMigrationRenderer;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerResidue;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.DbMigrationModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_REASON;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOAD_DATA_PARTIAL_FAILURE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE;

/**
 * The failure disposition of one non-transactional migration unit (plan D8/D9, design 04 §6.1).
 *
 * <p>A failure with a successful prefix is adjudicated before the history terminal state is
 * written: when the prefix is compensable and the policy allows it, the prefix is compensated
 * in stable reverse order and the history row ends {@code FAILED} (never {@code SUCCEEDED});
 * otherwise the row ends {@code DIRTY}. A failure without a successful prefix stays a clean
 * {@code FAILED}, exactly as before.</p>
 *
 * <p>The compensation runs while the history row is still {@code RUNNING} (no
 * {@code ROLLING_BACK}, no new history state); its attempt only lives in the change rows of
 * {@code run_kind=ROLLBACK}. The terminal mapping is the design edge {@code RUNNING -> FAILED}
 * on success and {@code RUNNING -> DIRTY} on a compensation failure. The transactional path
 * never reaches this class: its unit is rolled back as a whole.</p>
 */
final class FailureDisposition {

    private static final Logger LOG = LoggerFactory.getLogger(FailureDisposition.class);

    private final MigrationEngine engine;
    private final DbMigrationModel migration;
    private final MigrationContext context;
    private final MigrationTransactionCoordinator coordinator;
    private final MigrationLedgerStore store;
    private final IMigrationRenderer renderer;
    private final int applyAttempt;
    private final int executedPrefix;
    private final long executionTime;
    private final Throwable failure;
    private final MigrationCommandSession session;
    private final boolean postExecutionEvidenceFailure;

    private String terminalState;
    private RuntimeException error;
    private final List<String> changeIds = new ArrayList<>();

    FailureDisposition(MigrationEngine engine, DbMigrationModel migration, MigrationContext context,
                       MigrationTransactionCoordinator coordinator, MigrationLedgerStore store,
                       IMigrationRenderer renderer, int applyAttempt, int executedPrefix,
                       long executionTime, Throwable failure, MigrationCommandSession session,
                       boolean postExecutionEvidenceFailure) {
        this.engine = engine;
        this.migration = migration;
        this.context = context;
        this.coordinator = coordinator;
        this.store = store;
        this.renderer = renderer;
        this.applyAttempt = applyAttempt;
        this.executedPrefix = executedPrefix;
        this.executionTime = executionTime;
        this.failure = failure;
        this.session = session;
        this.postExecutionEvidenceFailure = postExecutionEvidenceFailure;
    }

    /**
     * Adjudicates the failure and writes its history terminal state. Every branch either ends in
     * a written terminal state or throws: there is no "leave it RUNNING and pretend" branch.
     */
    FailureDisposition run() {
        String version = migration.getVersion();
        if (postExecutionEvidenceFailure) {
            // The change's data effect is already committed, but its source-fingerprint
            // evidence could not be recorded. This is a partial effect with missing
            // evidence, never a clean FAILED: repair must adjudicate it explicitly.
            finishDirty(version, "the change executed but its post-execution source evidence "
                    + "could not be recorded; the effect requires repair");
            return this;
        }
        if (isPartialEffectFailure(failure)) {
            // Both a committed prefix and an unknown outcome can come from a
            // multi-unit SQL change; neither may enter automatic compensation even
            // when there are earlier successful changes.
            finishDirty(version, isSqlPartialFailure(failure)
                    ? "the SQL script change has a committed or unknown execution outcome; "
                    + "a partial effect exists and requires repair"
                    : "the loadData change committed a prefix of its chunks before failing: "
                    + "a partial effect exists and requires repair");
            return this;
        }
        if (executedPrefix == 0) {
            // no database effect is known to exist: a clean failure, no compensation attempt
            store.finishApply(version, applyAttempt, LedgerStates.FAILED, executionTime,
                    MigrationEngine.errorCode(failure), MigrationEngine.errorMessage(failure));
            terminalState = LedgerStates.FAILED;
            return this;
        }

        NopDbMigrationHistory history = store.loadHistory(version);
        MigrationLedgerResidue residue = engine.residueForAttempt(history, applyAttempt, store);
        CompensationRequest request = new CompensationRequest(migration, residue, applyAttempt,
                context.isAllowDestructiveRollback(), session.getBeforeImageProvider(),
                CompensationRequest.Trigger.AUTOMATIC);
        IMigrationCompensator compensator = engine.newCompensator(store, context, coordinator, renderer);
        IMigrationRecovery recovery = engine.newRecovery(store, context, compensator, session);

        CompensabilityReport report;
        try {
            report = recovery.decide(request);
        } catch (RuntimeException decisionFailure) {
            if (MigrationLockSession.isLockLost(decisionFailure)) {
                throw NopException.adapt(decisionFailure);
            }
            failure.addSuppressed(decisionFailure);
            finishDirty(version, "the compensation decision failed: "
                    + MigrationEngine.errorMessage(decisionFailure));
            return this;
        }
        if (!report.isCompensable()) {
            finishDirty(version, report.summary());
            return this;
        }

        CompensationOutcome outcome;
        try {
            outcome = recovery.recover(request, report);
        } catch (RuntimeException compensationFailure) {
            if (MigrationLockSession.isLockLost(compensationFailure)) {
                throw NopException.adapt(compensationFailure);
            }
            NopDbMigrationHistory after = store.loadHistory(version);
            if (after == null || !LedgerStates.DIRTY.equals(after.getState())) {
                // the ledger could not be finalized: never claim a terminal state that is not
                // written, and never mask the compensation failure
                throw compensationFailure;
            }
            terminalState = LedgerStates.DIRTY;
            error = NopException.adapt(compensationFailure);
            Object failedChangeId = error instanceof NopException
                    ? ((NopException) error).getParam(ARG_CHANGE_ID) : null;
            if (failedChangeId != null) {
                changeIds.add(String.valueOf(failedChangeId));
            }
            LOG.warn("nop.db.migration.auto-compensate: version={}, attempt={}, prefix={}, result=FAILED, "
                            + "changeIds={}, terminalState={}, reason={}, originalFailure={}",
                    version, applyAttempt, executedPrefix, changeIds, terminalState,
                    MigrationEngine.errorMessage(compensationFailure),
                    MigrationEngine.errorMessage(failure));
            return this;
        }

        Integer compensationAttempt = outcome.getCompensationAttempt();
        boolean destructive = report.isDestructive();
        changeIds.addAll(outcome.getChangeIds());
        terminalState = LedgerStates.FAILED;
        // the terminal write of the recovery carries the state edge but no failure summary:
        // complete the audit fields of the failed migration (the migration is FAILED, never
        // SUCCEEDED)
        store.updateErrorSummary(version, applyAttempt, LedgerStates.FAILED,
                MigrationEngine.errorCode(failure), MigrationEngine.errorMessage(failure));
        LOG.info("nop.db.migration.auto-compensate: version={}, attempt={}, prefix={}, result=COMPENSATED, "
                        + "changeIds={}, compensationAttempt={}, destructive={}, terminalState={}",
                version, applyAttempt, executedPrefix, changeIds, compensationAttempt, destructive,
                terminalState);
        return this;
    }

    private static boolean isPartialEffectFailure(Throwable failure) {
        if (!(failure instanceof NopException)) {
            return false;
        }
        String code = ((NopException) failure).getErrorCode();
        return ERR_DB_MIGRATION_LOAD_DATA_PARTIAL_FAILURE.getErrorCode().equals(code)
                || ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE.getErrorCode().equals(code);
    }

    private static boolean isSqlPartialFailure(Throwable failure) {
        return failure instanceof NopException
                && ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE.getErrorCode()
                .equals(((NopException) failure).getErrorCode());
    }

    private void finishDirty(String version, String reason) {
        store.finishApply(version, applyAttempt, LedgerStates.DIRTY, executionTime,
                MigrationEngine.errorCode(failure), MigrationEngine.errorMessage(failure));
        terminalState = LedgerStates.DIRTY;
        RuntimeException adapted = NopException.adapt(failure);
        if (adapted instanceof NopException
                && ((NopException) adapted).getParam(ARG_REASON) == null) {
            // the typed reason of the un-attempted compensation is never dropped
            ((NopException) adapted).param(ARG_REASON, reason);
        }
        error = adapted;
        LOG.warn("nop.db.migration.auto-compensate: version={}, attempt={}, prefix={}, result=NOT_COMPENSATED, "
                        + "changeIds={}, terminalState={}, reason={}",
                version, applyAttempt, executedPrefix, changeIds, terminalState, reason);
    }

    /** The history state this disposition wrote ({@code FAILED} or {@code DIRTY}). */
    String getTerminalState() {
        return terminalState;
    }

    /** The typed error to throw when the disposition ended {@code DIRTY}, else {@code null}. */
    RuntimeException getError() {
        return error;
    }

    boolean isDirty() {
        return LedgerStates.DIRTY.equals(terminalState);
    }
}

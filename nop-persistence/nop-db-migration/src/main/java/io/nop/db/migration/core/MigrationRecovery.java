/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.api.IBeforeImageProvider;
import io.nop.db.migration.api.MigrationEvent;
import io.nop.db.migration.api.MigrationEventType;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.DbChangeModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * The compensation decision and orchestration (plan D3, design 01 §四).
 *
 * <p>It decides compensability with {@link CompensabilityEvaluator}, fixes the pairing
 * ({@code inv[n-1-j] <-> f[j]} for the executed prefix, executed in stable reverse order),
 * delegates the inverse execution to {@link IMigrationCompensator} and writes the history
 * terminal state. It executes no SQL itself.</p>
 */
public final class MigrationRecovery implements IMigrationRecovery {

    private static final Logger LOG = LoggerFactory.getLogger(MigrationRecovery.class);

    private final MigrationEngine engine;
    private final MigrationHandlerRegistry handlers;
    private final MigrationLedgerStore store;
    private final MigrationContext context;
    private final IMigrationCompensator compensator;
    private final IBeforeImageProvider beforeImageProvider;

    public MigrationRecovery(MigrationEngine engine, MigrationHandlerRegistry handlers,
                             MigrationLedgerStore store, MigrationContext context,
                             IMigrationCompensator compensator,
                             IBeforeImageProvider beforeImageProvider) {
        this.engine = engine;
        this.handlers = handlers;
        this.store = store;
        this.context = context;
        this.compensator = compensator;
        this.beforeImageProvider = beforeImageProvider;
    }

    /** The command session's provider used when a plan has to re-resolve the inverse. */
    public IBeforeImageProvider getBeforeImageProvider() {
        return beforeImageProvider;
    }

    @Override
    public CompensabilityReport decide(CompensationRequest request) {
        CompensabilityReport report = CompensabilityEvaluator.evaluate(request, handlers,
                (change, order) -> engine.evaluateGuard(change, context, request.getVersion(), order));
        LOG.info("nop.db.migration.compensate-decision: version={}, applyAttempt={}, prefix={}, "
                        + "destructive={}, compensable={}, reasons={}",
                request.getVersion(), request.getApplyAttempt(), report.hasSuccessPrefix(),
                report.isDestructive(), report.isCompensable(), report.summary());
        return report;
    }

    @Override
    public CompensationOutcome recover(CompensationRequest request, CompensabilityReport report) {
        if (report == null || !report.isCompensable()) {
            throw new IllegalStateException("recover requires a compensable decision: " + report);
        }
        CompensationPlan plan = plan(request, report);
        LOG.info("nop.db.migration.compensate-plan: version={}, applyAttempt={}, lastCompensationAttempt={}, "
                        + "steps={}", request.getVersion(), request.getApplyAttempt(),
                plan.getLastCompensationAttempt(), plan.getSteps());

        CompensationOutcome outcome;
        try {
            outcome = compensator.compensate(plan);
        } catch (RuntimeException failure) {
            if (!request.isRepair()) {
                // automatic failure disposition: the compensation runs while the history row is
                // RUNNING; a failure ends it as DIRTY (never as FAILED/SUCCEEDED)
                io.nop.db.migration.entity.NopDbMigrationHistory history =
                        store.loadHistory(request.getVersion());
                if (history != null && LedgerStates.RUNNING.equals(history.getState())) {
                    store.finishApply(request.getVersion(), request.getApplyAttempt(),
                            LedgerStates.DIRTY, 0L, MigrationEngine.errorCode(failure),
                            MigrationEngine.errorMessage(failure));
                }
            }
            throw failure;
        }
        applyTerminalState(request, outcome);
        return outcome;
    }

    /**
     * Builds the ordered compensation plan. The pairing is fixed by changeset positions, not
     * by current row state: a re-entrant call pairs the same inverse with the same forward row.
     */
    public CompensationPlan plan(CompensationRequest request, CompensabilityReport report) {
        List<NopDbMigrationChange> rows = CompensabilityEvaluator.applyRows(request.getResidue(), null);
        int prefix = CompensabilityEvaluator.executedPrefixSize(rows);
        InverseResolution resolution = report.getInverseResolution() != null
                ? report.getInverseResolution()
                : CompensabilityEvaluator.resolveInverse(request, handlers, beforeImageProvider);
        List<DbChangeModel> inverse = resolution.getInverseChanges();
        int inverseSize = inverse.size();
        List<NopDbMigrationChange> existing = store.loadChangesByApplyAttempt(
                request.getVersion(), request.getApplyAttempt(), LedgerRunKind.ROLLBACK.name());

        int lastCompensationAttempt = 0;
        for (NopDbMigrationChange row : existing) {
            if (row.getAttempt() != null && row.getAttempt() > lastCompensationAttempt) {
                lastCompensationAttempt = row.getAttempt();
            }
        }
        // the forward rows' compensated_by_attempt is part of the same re-entry high-water mark
        for (NopDbMigrationChange row : rows) {
            if (row.getCompensatedByAttempt() != null
                    && row.getCompensatedByAttempt() > lastCompensationAttempt) {
                lastCompensationAttempt = row.getCompensatedByAttempt();
            }
        }

        List<CompensationStep> steps = new ArrayList<>();
        for (int j = prefix - 1; j >= 0; j--) {
            NopDbMigrationChange forward = rows.get(j);
            int k = inverseSize - 1 - j;
            DbChangeModel inverseChange = inverse.get(k);
            CompensationStep.Mode mode;
            NopDbMigrationChange existingRow = null;
            String state = forward.getState();
            if (LedgerStates.ALREADY_SATISFIED.equals(state)) {
                mode = CompensationStep.Mode.SKIP_ALREADY_SATISFIED;
            } else if (LedgerStates.COMPENSATED.equals(state)) {
                mode = CompensationStep.Mode.SKIP_FORWARD_COMPENSATED;
            } else {
                List<NopDbMigrationChange> ofChange = new ArrayList<>();
                for (NopDbMigrationChange row : existing) {
                    if (inverseChange.getId().equals(row.getChangeId())) {
                        ofChange.add(row);
                    }
                }
                NopDbMigrationChange succeeded = highest(ofChange, LedgerStates.SUCCEEDED);
                NopDbMigrationChange running = highest(ofChange, LedgerStates.RUNNING);
                NopDbMigrationChange latest = highest(ofChange, null);
                if (succeeded != null) {
                    mode = CompensationStep.Mode.SKIP_INVERSE_SUCCEEDED;
                    existingRow = succeeded;
                } else if (running != null) {
                    mode = CompensationStep.Mode.RESOLVE_RUNNING_INVERSE;
                    existingRow = running;
                } else if (latest != null) {
                    mode = CompensationStep.Mode.RETRY_INVERSE;
                    existingRow = latest;
                } else {
                    mode = CompensationStep.Mode.EXECUTE;
                }
            }
            steps.add(new CompensationStep(forward, j, inverseChange, k, mode, existingRow));
        }
        return new CompensationPlan(request, report, steps, lastCompensationAttempt);
    }

    private static NopDbMigrationChange highest(List<NopDbMigrationChange> rows, String state) {
        NopDbMigrationChange result = null;
        for (NopDbMigrationChange row : rows) {
            if (state != null && !state.equals(row.getState())) {
                continue;
            }
            if (result == null || (row.getAttempt() != null && result.getAttempt() != null
                    && row.getAttempt() > result.getAttempt())) {
                result = row;
            }
        }
        return result;
    }

    /**
     * The history terminal state of a finished compensation. Repair: the design edge
     * {@code DIRTY -> PENDING}. Automatic disposition: the design edge {@code RUNNING -> FAILED}
     * (the failed migration is never recorded as succeeded).
     */
    private void applyTerminalState(CompensationRequest request, CompensationOutcome outcome) {
        if (request.isRepair()) {
            store.finishCompensation(request.getVersion(), request.getApplyAttempt(),
                    MigrationVersionComparator.isRepeatable(request.getVersion()));
            outcome.setTerminalState(LedgerStates.PENDING);
        } else {
            store.finishApply(request.getVersion(), request.getApplyAttempt(), LedgerStates.FAILED,
                    outcome.getExecutionTime(), null, null);
            outcome.setTerminalState(LedgerStates.FAILED);
        }
        outcome.setSuccess(true);
        outcome.setDetail(outcome.getExecutedInverses() + " inverse operation(s) executed, "
                + outcome.getSkippedInverses() + " skipped");
        if (request.isRepair()) {
            // the REPAIR audit event of --compensate (Appendix A #12): at the terminal
            // result write of the repair call; the :201 log point itself publishes nothing
            engine.publishEvent(MigrationEvent.builder(MigrationEventType.REPAIR)
                    .querySpace(querySpaceOf(context)).version(request.getVersion())
                    .toState(outcome.getTerminalState() == null ? "-"
                            : outcome.getTerminalState())
                    .durationMs(outcome.getExecutionTime())
                    .build());
        }
        LOG.info("nop.db.migration.compensate-finished: version={}, applyAttempt={}, compensationAttempt={}, "
                + "terminalState={}, executed={}, skipped={}",
                request.getVersion(), request.getApplyAttempt(), outcome.getCompensationAttempt(),
                outcome.getTerminalState(), outcome.getExecutedInverses(), outcome.getSkippedInverses());
    }

    /** The querySpace identity of the event; a missing querySpace degrades to "-" (never null). */
    private static String querySpaceOf(MigrationContext context) {
        String querySpace = context == null ? null : context.getQuerySpace();
        return querySpace == null || querySpace.isEmpty() ? "-" : querySpace;
    }

}

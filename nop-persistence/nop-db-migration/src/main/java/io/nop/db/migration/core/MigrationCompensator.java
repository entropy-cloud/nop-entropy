/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.time.CoreMetrics;
import io.nop.db.migration.api.Atomicity;
import io.nop.db.migration.api.GuardOutcome;
import io.nop.db.migration.api.GuardResult;
import io.nop.db.migration.api.IExecutionOnlyProbe;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.IMigrationRenderer;
import io.nop.db.migration.api.MigrationEvent;
import io.nop.db.migration.api.MigrationEventType;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.DbChangeModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_ATTEMPT;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_REASON;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_COMPENSATION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_COMPENSATION_NOT_POSSIBLE;

/**
 * Executes the inverse operations of a compensation plan (plan D3/D5/D6).
 *
 * <p>Each inverse operation is a normal change model executed through the same renderer,
 * handler, executor and ledger as a forward change, in the stable reverse order of the plan.
 * Its ledger row lives in its own compensation attempt ({@code run_kind=ROLLBACK},
 * {@code apply_attempt}=the forward attempt); the history row keeps the forward APPLY attempt
 * and its state ({@code DIRTY} for a repair) for the whole run.</p>
 *
 * <p>A failed inverse stops the run: the inverse row is {@code FAILED}, its forward row
 * {@code COMPENSATION_FAILED} (never {@code compensated_by_attempt}) and the remaining inverse
 * operations are not executed.</p>
 */
public final class MigrationCompensator implements IMigrationCompensator {

    private static final Logger LOG = LoggerFactory.getLogger(MigrationCompensator.class);

    private final MigrationEngine engine;
    private final MigrationHandlerRegistry handlers;
    private final MigrationLedgerStore store;
    private final MigrationContext context;
    private final MigrationTransactionCoordinator coordinator;
    private final IMigrationRenderer renderer;

    public MigrationCompensator(MigrationEngine engine, MigrationHandlerRegistry handlers,
                                MigrationLedgerStore store, MigrationContext context,
                                MigrationTransactionCoordinator coordinator,
                                IMigrationRenderer renderer) {
        this.engine = engine;
        this.handlers = handlers;
        this.store = store;
        this.context = context;
        this.coordinator = coordinator;
        this.renderer = renderer;
    }

    @Override
    public CompensationOutcome compensate(CompensationPlan plan) {
        CompensationRequest request = plan.getRequest();
        String version = request.getVersion();
        int applyAttempt = request.getApplyAttempt();
        long start = CoreMetrics.currentTimeMillis();
        CompensationOutcome outcome = new CompensationOutcome(request);

        InverseResolution resolution = plan.getReport().getInverseResolution() != null
                ? plan.getReport().getInverseResolution()
                : CompensabilityEvaluator.resolveInverse(request, handlers);
        List<DbChangeModel> inverse = resolution.getInverseChanges();
        // model-level validation (identity, per-change checksum) before any ledger write
        List<MigrationEngine.PreparedChange> prepared = engine.prepareChanges(version, inverse);
        for (CompensationStep step : plan.getSteps()) {
            if (mayExecute(step)) {
                validateRenderable(version, step, prepared);
            }
        }

        int compensationAttempt = 0;
        for (CompensationStep step : plan.getSteps()) {
            MigrationLockSession.checkBoundary();
            switch (step.getMode()) {
                case SKIP_ALREADY_SATISFIED:
                case SKIP_FORWARD_COMPENSATED:
                    // B3: the position is consumed, no inverse runs and the row state is not rewritten
                    outcome.incrementSkippedInverses();
                    break;
                case SKIP_INVERSE_SUCCEEDED:
                    if (!LedgerStates.COMPENSATED.equals(step.getForwardRow().getState())) {
                        // the inverse already ran in an earlier attempt: only the forward mark is missing
                        store.markCompensated(step.getForwardRow(),
                                step.getExistingInverseRow().getAttempt());
                        emit(MigrationEventType.CHANGE_COMPENSATED, version,
                                step.getForwardRow().getChangeId(),
                                step.getForwardRow().getChangeType(),
                                step.getForwardRow().getState(), LedgerStates.COMPENSATED,
                                null, null);
                    }
                    outcome.incrementSkippedInverses();
                    outcome.addChangeId(step.getInverseChangeId());
                    break;
                case RESOLVE_RUNNING_INVERSE:
                    compensationAttempt = resolveRunningInverse(request, step, outcome,
                            compensationAttempt);
                    break;
                case RETRY_INVERSE:
                case EXECUTE:
                    compensationAttempt = executeInverse(request, step, outcome, compensationAttempt);
                    break;
                default:
                    throw new IllegalStateException("unsupported compensation mode: " + step.getMode());
            }
        }
        if (compensationAttempt > 0) {
            outcome.setCompensationAttempt(compensationAttempt);
        }
        outcome.setExecutionTime(CoreMetrics.currentTimeMillis() - start);
        return outcome;
    }

    private static boolean mayExecute(CompensationStep step) {
        return step.getMode() == CompensationStep.Mode.EXECUTE
                || step.getMode() == CompensationStep.Mode.RETRY_INVERSE
                || step.getMode() == CompensationStep.Mode.RESOLVE_RUNNING_INVERSE;
    }

    /**
     * Proves that the paired inverse change can be rendered before any inverse executes or any
     * ledger row is written. A render failure is a typed rejection of the whole pair list.
     */
    private void validateRenderable(String version, CompensationStep step,
                                    List<MigrationEngine.PreparedChange> prepared) {
        int k = step.getInverseOrder();
        DbChangeModel change = prepared.get(k).getChange();
        IMigrationChangeHandler handler = handlers.get(change.getType());
        if (handler instanceof IExecutionOnlyProbe
                && ((IExecutionOnlyProbe) handler).isExecutionOnlyProbe()) {
            return;
        }
        try {
            renderer.render(change, version, k);
        } catch (RuntimeException notRenderable) {
            throw notPossible(version, step, CompensabilityReason.PAIRING_POSITION_MISSING,
                    "the paired inverse change " + change.getId() + " of type [" + change.getType()
                            + "] can not be rendered: " + MigrationEngine.errorMessage(notRenderable));
        }
    }

    /**
     * M3: a RUNNING inverse row of a crashed compensation attempt. It is first recorded
     * {@code FAILED} (reason {@code crashed inverse}, visible in the audit), then its guard
     * decides: {@code SATISFIED} proves the inverse effect exists and only the forward mark is
     * missing; {@code UNSATISFIED} on a single-statement change is retried in a new attempt;
     * anything else is a typed rejection that keeps the history {@code DIRTY}.
     */
    private int resolveRunningInverse(CompensationRequest request, CompensationStep step,
                                      CompensationOutcome outcome, int compensationAttempt) {
        String version = request.getVersion();
        NopDbMigrationChange old = step.getExistingInverseRow();

        MigrationLockSession.checkBoundary();
        store.finishChange(old, LedgerStates.FAILED, 0L, "crashed-inverse",
                "the inverse operation was left RUNNING by a crashed compensation attempt; "
                        + "it is adjudicated by the re-entry");
        // the crashed-inverse FAILED edge is a real state edge and publishes once (Appendix A #9)
        emit(MigrationEventType.CHANGE_FAILED, version, old.getChangeId(), old.getChangeType(),
                LedgerStates.RUNNING, LedgerStates.FAILED, 0L, "crashed-inverse");

        GuardOutcome guard;
        try {
            guard = engine.evaluateGuard(step.getInverseChange(), context, version,
                    step.getInverseOrder());
        } catch (NopException conflict) {
            throw notPossible(version, step, CompensabilityReason.CRASHED_INVERSE_UNRESOLVED,
                    "the guard of the crashed inverse reports a conflict: " + conflict.getMessage());
        }
        if (guard != null && guard.getResult() == GuardResult.SATISFIED) {
            store.markCompensated(step.getForwardRow(), old.getAttempt());
            emit(MigrationEventType.CHANGE_COMPENSATED, version,
                    step.getForwardRow().getChangeId(), step.getForwardRow().getChangeType(),
                    step.getForwardRow().getState(), LedgerStates.COMPENSATED, null, null);
            outcome.incrementSkippedInverses();
            outcome.addChangeId(step.getInverseChangeId());
            LOG.info("nop.db.migration.compensate-crashed-inverse-satisfied: version={}, applyAttempt={}, "
                            + "inverseAttempt={}, changeId={}", version, request.getApplyAttempt(),
                    old.getAttempt(), step.getInverseChangeId());
            return compensationAttempt;
        }
        IMigrationChangeHandler handler = handlers.get(step.getInverseChange().getType());
        boolean single = handler != null
                && handler.getDeclarations().getAtomicity() == Atomicity.SINGLE_STATEMENT;
        if (guard != null && guard.getResult() == GuardResult.UNSATISFIED && single) {
            return executeInverse(request, step, outcome, compensationAttempt);
        }
        throw notPossible(version, step, CompensabilityReason.CRASHED_INVERSE_UNRESOLVED,
                "the crashed inverse " + step.getInverseChangeId() + " was recorded FAILED and its guard "
                        + "is " + (guard == null ? "not available (no guard)" : guard.getResult())
                        + (single ? "" : " (the change is not single-statement)")
                        + ": use --mark-applied or --remove-failed after adjudicating it");
    }

    private int executeInverse(CompensationRequest request, CompensationStep step,
                               CompensationOutcome outcome, int compensationAttempt) {
        String version = request.getVersion();
        int applyAttempt = request.getApplyAttempt();
        int attempt = compensationAttempt == 0 ? beginAttempt(request) : compensationAttempt;
        int k = step.getInverseOrder();
        DbChangeModel change = step.getInverseChange();

        MigrationLockSession.checkBoundary();
        NopDbMigrationChange inverseRow = engine.newChangeRow(store, version, attempt, applyAttempt,
                LedgerRunKind.ROLLBACK, k, engine.prepareChanges(version,
                        java.util.Collections.singletonList(change)).get(0), LedgerStates.RUNNING);
        store.insertChange(inverseRow);
        emit(MigrationEventType.CHANGE_STARTED, version, inverseRow.getChangeId(),
                inverseRow.getChangeType(), "-", LedgerStates.RUNNING, null, null);
        long changeStart = CoreMetrics.currentTimeMillis();
        try {
            engine.executeChange(change, context, renderer, version, k);
        } catch (Exception failure) {
            if (MigrationLockSession.isLockLost(failure)) {
                throw NopException.adapt(failure);
            }
            store.finishChange(inverseRow, LedgerStates.FAILED,
                    CoreMetrics.currentTimeMillis() - changeStart,
                    MigrationEngine.errorCode(failure), MigrationEngine.errorMessage(failure));
            emit(MigrationEventType.CHANGE_FAILED, version, inverseRow.getChangeId(),
                    inverseRow.getChangeType(), LedgerStates.RUNNING, LedgerStates.FAILED,
                    CoreMetrics.currentTimeMillis() - changeStart, MigrationEngine.errorCode(failure));
            store.markCompensationFailed(step.getForwardRow());
            store.updateErrorSummary(version, applyAttempt,
                    request.isRepair() ? LedgerStates.DIRTY : LedgerStates.RUNNING,
                    MigrationEngine.errorCode(failure), MigrationEngine.errorMessage(failure));
            outcome.setFailureChangeId(step.getForwardRow().getChangeId());
            throw new NopException(ERR_DB_MIGRATION_COMPENSATION_FAILED, failure)
                    .param(ARG_VERSION, version)
                    .param(ARG_CHANGE_ID, step.getForwardRow().getChangeId())
                    .param(ARG_CHANGE_TYPE, step.getForwardRow().getChangeType())
                    .param(ARG_ATTEMPT, attempt)
                    .param(ARG_DETAIL, "the inverse change " + step.getInverseChangeId()
                            + " failed: " + MigrationEngine.errorMessage(failure));
        }
        coordinator.assertQuerySpaceIdentity();
        MigrationLockSession.checkBoundary();
        store.finishChange(inverseRow, LedgerStates.SUCCEEDED,
                CoreMetrics.currentTimeMillis() - changeStart, null, null);
        emit(MigrationEventType.CHANGE_SUCCEEDED, version, inverseRow.getChangeId(),
                inverseRow.getChangeType(), LedgerStates.RUNNING, LedgerStates.SUCCEEDED,
                CoreMetrics.currentTimeMillis() - changeStart, null);
        store.markCompensated(step.getForwardRow(), attempt);
        emit(MigrationEventType.CHANGE_COMPENSATED, version, step.getForwardRow().getChangeId(),
                step.getForwardRow().getChangeType(), step.getForwardRow().getState(),
                LedgerStates.COMPENSATED, null, null);
        outcome.incrementExecutedInverses();
        outcome.addChangeId(step.getInverseChangeId());
        LOG.info("nop.db.migration.compensate-inverse-succeeded: version={}, applyAttempt={}, "
                        + "compensationAttempt={}, forwardChangeId={}, inverseChangeId={}, position={}",
                version, applyAttempt, attempt, step.getForwardRow().getChangeId(),
                step.getInverseChangeId(), k);
        return attempt;
    }

    private int beginAttempt(CompensationRequest request) {
        return store.beginCompensation(request.getVersion(), request.getApplyAttempt(),
                request.isRepair() ? LedgerStates.DIRTY : LedgerStates.RUNNING);
    }

    /**
     * The single publish seam of the compensator: builds the change-level payload and hands it
     * to the engine's publisher (synchronous, never throws - D1).
     */
    private void emit(MigrationEventType type, String version, String changeId, String changeType,
                      String fromState, String toState, Long durationMs, String errorCode) {
        engine.publishEvent(MigrationEvent.builder(type).querySpace(querySpaceOf(context))
                .version(orDash(version)).changeId(orDash(changeId)).changeType(orDash(changeType))
                .fromState(orDash(fromState)).toState(orDash(toState))
                .durationMs(durationMs).errorCode(errorCode).build());
    }

    /** The querySpace identity of the event; a missing querySpace degrades to "-" (never null). */
    private static String querySpaceOf(MigrationContext context) {
        String querySpace = context == null ? null : context.getQuerySpace();
        return querySpace == null || querySpace.isEmpty() ? "-" : querySpace;
    }

    private static String orDash(String value) {
        return value == null || value.isEmpty() ? "-" : value;
    }

    private NopException notPossible(String version, CompensationStep step,
                                     CompensabilityReason reason, String detail) {
        return new NopException(ERR_DB_MIGRATION_COMPENSATION_NOT_POSSIBLE)
                .param(ARG_VERSION, version)
                .param(ARG_CHANGE_ID, step.getForwardRow().getChangeId())
                .param(ARG_CHANGE_TYPE, step.getForwardRow().getChangeType())
                .param(ARG_REASON, reason.name())
                .param(ARG_DETAIL, detail);
    }
}

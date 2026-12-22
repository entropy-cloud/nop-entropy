/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.api.BeforeImage;
import io.nop.db.migration.api.BeforeImageKey;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.GuardKind;
import io.nop.db.migration.api.GuardOutcome;
import io.nop.db.migration.api.GuardResult;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.IBeforeImageProvider;
import io.nop.db.migration.api.Reversibility;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerResidue;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_BEFORE_IMAGE_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_GUARD_CONFLICT;

/**
 * The per-change compensability rules (plan D4).
 *
 * <p>Every condition of the decision table is checked here, in order, and the first failing
 * one produces a typed {@link CompensabilityIssue}: handler registered, inverse source,
 * reversibility, captured before-image, destructive permission and the adjudication of the
 * failed change. Nothing is guessed: a missing proof is a rejection, never "probably fine".</p>
 *
 * <p>The same evaluator feeds the repair entry (with the live guard and the configured
 * before-image provider) and the recovery gate's option generation (conservatively: no
 * destructive permission, no before-image provider).</p>
 */
public final class CompensabilityEvaluator {

    /** Evaluates the live guard of one forward change; may return {@code null} when undecidable. */
    @FunctionalInterface
    public interface GuardEvaluator {
        GuardOutcome evaluate(DbChangeModel change, int changeOrder);
    }

    private CompensabilityEvaluator() {
    }

    public static CompensabilityReport evaluate(CompensationRequest request,
                                                MigrationHandlerRegistry handlers,
                                                GuardEvaluator guardEvaluator) {
        CompensabilityReport report = new CompensabilityReport();
        DbMigrationModel migration = request.getMigration();
        MigrationLedgerResidue residue = request.getResidue();
        String version = request.getVersion();

        String requiredState = request.isRepair() ? LedgerStates.DIRTY : LedgerStates.RUNNING;
        if (!requiredState.equals(residue.getState())) {
            report.addIssue(CompensabilityReason.HISTORY_STATE_NOT_COMPENSABLE, null,
                    "the history state is [" + residue.getState() + "], not [" + requiredState + "]");
            return report;
        }
        if (!LedgerRunKind.APPLY.name().equals(residue.getAttemptKind())) {
            report.addIssue(CompensabilityReason.ATTEMPT_KIND_NOT_APPLY, null,
                    "the attempt kind is [" + residue.getAttemptKind() + "]: only an APPLY attempt is compensated");
            return report;
        }

        List<DbChangeModel> changeset = migration.getChangeset() == null
                ? Collections.emptyList() : migration.getChangeset();
        List<NopDbMigrationChange> rows = applyRows(residue, report);
        int prefix = executedPrefixSize(rows);
        report.setSuccessPrefix(prefix > 0);
        if (prefix == 0) {
            report.addIssue(CompensabilityReason.NO_SUCCESS_PREFIX, null,
                    "no executed change row exists in attempt " + request.getApplyAttempt());
            return report;
        }
        if (rows.size() > prefix && isExecuted(rows.get(prefix).getState())) {
            report.addIssue(CompensabilityReason.SUCCESS_PREFIX_NOT_CONTIGUOUS, null,
                    "an executed change row exists after the first non-executed position " + prefix);
        }
        if (prefix > changeset.size()) {
            report.addIssue(CompensabilityReason.PAIRING_POSITION_MISSING, null,
                    "the attempt has " + prefix + " executed rows but the model has only "
                            + changeset.size() + " change(s)");
            return report;
        }

        adjudicateFailedChange(rows, prefix, changeset, handlers, guardEvaluator, report);

        if (migration.getRollback() != null && Boolean.TRUE.equals(migration.getRollback().isImpossible())) {
            report.addIssue(CompensabilityReason.ROLLBACK_IMPOSSIBLE_DECLARED, null,
                    "the migration marks rollback/impossible=true: it is never compensated, not even with "
                            + "allow-destructive-rollback");
            return report;
        }

        boolean hasRollbackChanges = migration.getRollback() != null
                && migration.getRollback().getChanges() != null;
        List<DbChangeModel> inverse = inverseChanges(migration);
        if (hasRollbackChanges && inverse.size() != changeset.size()) {
            report.addIssue(CompensabilityReason.PAIRING_COUNT_MISMATCH, null,
                    "the rollback changeset has " + inverse.size() + " change(s) but the forward changeset has "
                            + changeset.size() + ": the positions can not be paired one to one");
            return report;
        }

        for (int j = 0; j < prefix; j++) {
            NopDbMigrationChange row = rows.get(j);
            if (row.getChangeOrder() == null || row.getChangeOrder() != j) {
                report.addIssue(CompensabilityReason.PAIRING_POSITION_MISSING, row.getChangeId(),
                        "the row is at position " + row.getChangeOrder() + " but the prefix position is " + j);
                continue;
            }
            String state = row.getState();
            if (LedgerStates.ALREADY_SATISFIED.equals(state)) {
                // B3: the pairing position is consumed, but no statement ran and there is nothing to undo
                continue;
            }
            if (LedgerStates.COMPENSATED.equals(state)) {
                continue;
            }
            DbChangeModel modelChange = changeset.get(j);
            if (!row.getChangeId().equals(modelChange.getId())
                    || !row.getChangeType().equals(modelChange.getType())) {
                report.addIssue(CompensabilityReason.PAIRING_POSITION_MISSING, row.getChangeId(),
                        "the ledger row at position " + j + " is " + row.getChangeId() + "/"
                                + row.getChangeType() + " but the model is " + modelChange.getId() + "/"
                                + modelChange.getType());
                continue;
            }
            IMigrationChangeHandler handler = handlers.get(modelChange.getType());
            if (handler == null) {
                report.addIssue(CompensabilityReason.HANDLER_NOT_REGISTERED, row.getChangeId(),
                        "no handler is registered for change type [" + modelChange.getType() + "]");
                continue;
            }
            DbChangeModel inverseChange = inverse.isEmpty() ? null : inverse.get(inverse.size() - 1 - j);
            if (inverseChange == null) {
                ChangeDeclarations declarations = handler.getDeclarations();
                if (declarations.hasInverse()) {
                    report.addIssue(CompensabilityReason.INVERSE_REGISTRY_UNAVAILABLE, row.getChangeId(),
                            "the handler declares inverse change type [" + declarations.getInverseChangeType()
                                    + "] but the inverse registry is not available (WI11) and the migration "
                                    + "declares no explicit <rollback> entry at the paired position");
                } else {
                    report.addIssue(CompensabilityReason.INVERSE_SOURCE_MISSING, row.getChangeId(),
                            "there is neither an explicit <rollback> entry at the paired position nor a "
                                    + "declared inverse change type");
                }
                continue;
            }
            if (handlers.get(inverseChange.getType()) == null) {
                report.addIssue(CompensabilityReason.PAIRING_POSITION_MISSING, row.getChangeId(),
                        "the paired inverse change " + inverseChange.getId() + " of type ["
                                + inverseChange.getType() + "] is not supported by any handler");
                continue;
            }
            if (inverseChange.getId() == null || inverseChange.getId().isEmpty()) {
                report.addIssue(CompensabilityReason.PAIRING_POSITION_MISSING, row.getChangeId(),
                        "the paired inverse change at position " + j + " has no change id");
                continue;
            }
            evaluateReversibility(request, row, handler, report);
        }
        return report;
    }

    private static void evaluateReversibility(CompensationRequest request, NopDbMigrationChange row,
                                              IMigrationChangeHandler handler,
                                              CompensabilityReport report) {
        ChangeDeclarations declarations = handler.getDeclarations();
        Reversibility reversibility = declarations.getReversibility();
        boolean allowDestructive = request.isAllowDestructive();

        switch (reversibility) {
            case EXACT:
                return;
            case CONDITIONAL: {
                BeforeImageRequirement required = declarations.getBeforeImageRequirement();
                IBeforeImageProvider provider = request.getBeforeImageProvider();
                if (provider == null) {
                    if (allowDestructive) {
                        report.setDestructive(true);
                        return;
                    }
                    report.addIssue(CompensabilityReason.BEFORE_IMAGE_REQUIRED, row.getChangeId(),
                            "the change is CONDITIONAL and needs a captured before-image of kind "
                                    + required + ": no before-image provider is configured and "
                                    + "allow-destructive-rollback is false");
                    return;
                }
                BeforeImage image = provider.lookup(
                        new BeforeImageKey(row.getVersion(), request.getApplyAttempt(), row.getChangeId()),
                        required);
                if (image == null) {
                    throw new NopException(ERR_DB_MIGRATION_BEFORE_IMAGE_INVALID)
                            .param(ARG_VERSION, row.getVersion())
                            .param(ARG_CHANGE_ID, row.getChangeId())
                            .param(ARG_DETAIL, "the before-image provider returned null instead of a "
                                    + "CAPTURED / NOT_CAPTURED / UNREADABLE answer");
                }
                if (image.satisfies(required)) {
                    return;
                }
                if (image.getStatus() == BeforeImage.Status.UNREADABLE) {
                    report.addIssue(CompensabilityReason.BEFORE_IMAGE_UNREADABLE, row.getChangeId(),
                            "the before-image of kind " + required + " can not be read: " + image.getReason());
                    return;
                }
                if (allowDestructive) {
                    // explicit rollback + explicit destructive permission: the operator accepts the loss
                    report.setDestructive(true);
                    return;
                }
                report.addIssue(CompensabilityReason.BEFORE_IMAGE_REQUIRED, row.getChangeId(),
                        "the change is CONDITIONAL and the before-image of kind " + required
                                + " is not available (" + image.getStatus()
                                + (image.getReason() == null ? "" : ": " + image.getReason())
                                + "); a destructive inverse needs allow-destructive-rollback");
                return;
            }
            case LOSSY:
                if (allowDestructive) {
                    report.setDestructive(true);
                    return;
                }
                report.addIssue(CompensabilityReason.DESTRUCTIVE_NOT_ALLOWED, row.getChangeId(),
                        "the change is LOSSY (the inverse restores structure but not data): "
                                + "allow-destructive-rollback is required");
                return;
            case IMPOSSIBLE:
            default:
                if (allowDestructive) {
                    // M6: handler IMPOSSIBLE is allowed only with an explicit <rollback> and the
                    // destructive permission; rollback/impossible=true was rejected above
                    report.setDestructive(true);
                    return;
                }
                report.addIssue(CompensabilityReason.DESTRUCTIVE_NOT_ALLOWED, row.getChangeId(),
                        "the handler declares no provably lossless inverse (IMPOSSIBLE): the explicit "
                                + "<rollback> is destructive and needs allow-destructive-rollback");
        }
    }

    private static void adjudicateFailedChange(List<NopDbMigrationChange> rows, int prefix,
                                               List<DbChangeModel> changeset,
                                               MigrationHandlerRegistry handlers,
                                               GuardEvaluator guardEvaluator,
                                               CompensabilityReport report) {
        if (prefix >= rows.size()) {
            return;
        }
        NopDbMigrationChange failed = rows.get(prefix);
        String state = failed.getState();
        if (LedgerStates.SKIPPED.equals(state)) {
            return;
        }
        if (LedgerStates.RUNNING.equals(state)) {
            report.addIssue(CompensabilityReason.FORWARD_CHANGE_RUNNING, failed.getChangeId(),
                    "the forward change is RUNNING: the attempt must be closed (resume or remove-failed) "
                            + "before a compensation");
            return;
        }
        if (!LedgerStates.FAILED.equals(state)) {
            report.addIssue(CompensabilityReason.FAILED_CHANGE_MAY_HAVE_EXECUTED, failed.getChangeId(),
                    "the first non-executed row is in state [" + state
                            + "], which does not prove that the change was not applied");
            return;
        }
        Integer order = failed.getChangeOrder();
        if (order == null || order < 0 || order >= changeset.size()) {
            report.addIssue(CompensabilityReason.PAIRING_POSITION_MISSING, failed.getChangeId(),
                    "the failed change has no model position");
            return;
        }
        IMigrationChangeHandler handler = handlers.get(failed.getChangeType());
        if (handler == null) {
            report.addIssue(CompensabilityReason.HANDLER_NOT_REGISTERED, failed.getChangeId(),
                    "no handler is registered for the failed change type [" + failed.getChangeType() + "]");
            return;
        }
        ChangeDeclarations declarations = handler.getDeclarations();
        if (declarations.getAtomicity() != io.nop.db.migration.api.Atomicity.SINGLE_STATEMENT) {
            report.addIssue(CompensabilityReason.FAILED_CHANGE_MAY_HAVE_EXECUTED, failed.getChangeId(),
                    "the failed change is " + declarations.getAtomicity()
                            + ": it may have partially executed");
            return;
        }
        if (declarations.getGuardKind() == null || declarations.getGuardKind() == GuardKind.NONE) {
            report.addIssue(CompensabilityReason.FAILED_CHANGE_MAY_HAVE_EXECUTED, failed.getChangeId(),
                    "the failed change declares no guard: there is no evidence that it did not execute");
            return;
        }
        if (guardEvaluator == null) {
            report.addIssue(CompensabilityReason.FAILED_CHANGE_MAY_HAVE_EXECUTED, failed.getChangeId(),
                    "the guard of the failed change was not evaluated: it is not proven that it did not execute");
            return;
        }
        GuardOutcome guard;
        try {
            guard = guardEvaluator.evaluate(changeset.get(order), order);
        } catch (NopException guardFailure) {
            if (ERR_DB_MIGRATION_GUARD_CONFLICT.getErrorCode().equals(guardFailure.getErrorCode())) {
                report.addIssue(CompensabilityReason.FAILED_CHANGE_MAY_HAVE_EXECUTED, failed.getChangeId(),
                        "the guard of the failed change reports CONFLICT: the effect may already exist");
                return;
            }
            throw guardFailure;
        }
        if (guard == null || guard.getResult() != GuardResult.UNSATISFIED) {
            report.addIssue(CompensabilityReason.FAILED_CHANGE_MAY_HAVE_EXECUTED, failed.getChangeId(),
                    "the guard of the failed change is "
                            + (guard == null ? "not available" : guard.getResult())
                            + ": it is not proven that the change did not execute");
        }
    }

    /**
     * The APPLY rows of the residue attempt, ordered by changeset position. A ROLLBACK row in
     * an APPLY attempt is a mixed-attempt shape: it is reported, never silently skipped.
     */
    static List<NopDbMigrationChange> applyRows(MigrationLedgerResidue residue, CompensabilityReport report) {
        List<NopDbMigrationChange> rows = new ArrayList<>();
        for (NopDbMigrationChange row : residue.getAttemptChanges()) {
            if (LedgerRunKind.APPLY.name().equals(row.getRunKind())) {
                rows.add(row);
            } else if (report != null) {
                report.addIssue(CompensabilityReason.MIXED_ATTEMPT_ROWS, row.getChangeId(),
                        "the APPLY attempt contains a " + row.getRunKind() + " change row");
            }
        }
        rows.sort(Comparator.comparingInt(row -> row.getChangeOrder() == null ? 0 : row.getChangeOrder()));
        return rows;
    }

    /**
     * The size of the executed prefix: every row up to the first never-executed position.
     * {@code COMPENSATED} / {@code COMPENSATION_FAILED} rows belong to it because they were
     * successful forward rows that a previous compensation already touched.
     */
    static int executedPrefixSize(List<NopDbMigrationChange> rows) {
        int prefix = 0;
        while (prefix < rows.size() && isExecuted(rows.get(prefix).getState())) {
            prefix++;
        }
        return prefix;
    }

    private static boolean isExecuted(String state) {
        return LedgerStates.SUCCEEDED.equals(state)
                || LedgerStates.ALREADY_SATISFIED.equals(state)
                || LedgerStates.COMPENSATED.equals(state)
                || LedgerStates.COMPENSATION_FAILED.equals(state);
    }

    /** The explicit rollback changeset in execution order ({@code reverse(rollback)}). */
    static List<DbChangeModel> inverseChanges(DbMigrationModel migration) {
        if (migration.getRollback() == null || migration.getRollback().getChanges() == null) {
            return Collections.emptyList();
        }
        List<DbChangeModel> reversed = new ArrayList<>(migration.getRollback().getChanges());
        Collections.reverse(reversed);
        return reversed;
    }
}

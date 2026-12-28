/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.model.DbMigrationModel;

import java.util.ArrayList;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CHECKSUM_MISMATCH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CONCURRENT_MODIFICATION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION;

/**
 * The single plan judgement (plan D1/M9): it turns one version key's derived {@code info} state,
 * the full unit decision and the single selection into exactly one
 * {@code {action, reason, executable}} triple.
 *
 * <p>It also owns the blocking classification shared by the {@code migrate} in-lock precheck
 * and the plan, so there is no second rule for "does this problem block". A problem blocks when
 * it is an ERROR and either global (ledger/state problem) or attached to a version the command
 * would process. An ERROR on an already applied version outside the selection set stays a
 * diagnostic: it fails {@code validate}, but it must not permanently block pending work.</p>
 */
public final class MigrationPlanClassifier {

    private MigrationPlanClassifier() {
    }

    /** Whether an ERROR problem blocks the command (shared with the migrate precheck). */
    public static boolean isBlocking(MigrationProblem problem, MigrationLedgerSnapshot snapshot) {
        if (!problem.isError()) {
            return false;
        }
        if (problem.getCode() == MigrationProblemCode.SOURCE_FINGERPRINT_MISMATCH) {
            // A changed external source no longer describes the SQL that was applied. The
            // command must fail even though the non-repeatable version is already applied;
            // exactly-once then still skips a matching source without executing it again.
            return !snapshot.getResolved(problem.getVersion()).isEmpty();
        }
        if (isGlobalProblem(problem.getCode())) {
            return true;
        }
        String version = problem.getVersion();
        if (version == null) {
            // an unattributable ERROR can not be proven to be outside the selection set
            return true;
        }
        return isSelectedVersion(version, snapshot);
    }

    /** The problem codes that block the whole command, independent of the version. */
    public static boolean isGlobalProblem(MigrationProblemCode code) {
        return code == MigrationProblemCode.DUPLICATE_VERSION
                || code == MigrationProblemCode.BASELINE_MISMATCH
                || code == MigrationProblemCode.LEDGER_SCHEMA_MISMATCH
                || code == MigrationProblemCode.RUNNING_MIGRATION
                || code == MigrationProblemCode.DIRTY_MIGRATION
                || code == MigrationProblemCode.FAILED_MIGRATION;
    }

    /**
     * Whether the command will process this version: a resolved, unfiltered, unapplied
     * migration above the effective baseline, or an applied repeatable one (which re-runs).
     * A ledger-only row and a version taken over by the baseline are never executed.
     */
    static boolean isSelectedVersion(String version, MigrationLedgerSnapshot snapshot) {
        List<DbMigrationModel> models = snapshot.getResolved(version);
        if (models.isEmpty()) {
            return false;
        }
        if (snapshot.isApplied(version)) {
            NopDbMigrationHistory row = snapshot.getHistory(version);
            return MigrationVersionComparator.isRepeatable(version)
                    && row != null
                    && !LedgerStates.MARKED_RAN.equals(row.getState())
                    && !Boolean.TRUE.equals(row.getBaseline());
        }
        String baseline = snapshot.getEffectiveBaseline();
        if (baseline != null
                && MigrationVersionComparator.compareVersions(version, baseline) <= 0) {
            return false;
        }
        for (DbMigrationModel migration : models) {
            if (!snapshot.isFiltered(migration)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Classifies one version key.
     *
     * @param info       the derived info row (the twelve-state vocabulary)
     * @param migration  the first resolved model, or {@code null} for a ledger-only version
     * @param selection  the single selection, or {@code null} when there is no model
     * @param decision   the full unit decision
     * @param snapshot   the resolved×ledger snapshot
     * @param validation the single judge result
     * @param policy     the effective out-of-order policy
     * @param changes    the declared change metadata of the model
     */
    public static MigrationPlanEntry classify(MigrationInfoEntry info, DbMigrationModel migration,
                                              MigrationSelection selection, MigrationUnitDecision decision,
                                              MigrationLedgerSnapshot snapshot,
                                              MigrationValidationResult validation,
                                              MigrationOutOfOrderPolicy policy,
                                              List<MigrationChangePlan> changes) {
        String version = info.getVersion();
        boolean resolved = migration != null;
        MigrationInfoState state = info.getState();

        MigrationPlanAction action = actionOf(state, resolved, decision, policy);
        MigrationPlanReason reason = reasonOf(state, resolved, decision, selection, policy);

        boolean blocked = blockingProblem(version, validation, snapshot) != null;
        MigrationProblem ownError = ownError(version, validation);
        if (ownError != null) {
            // the reason of this version comes from its own problem, never from another
            // version's: a global blocking problem still flips blocked/executable only
            reason = reasonOf(ownError.getCode());
        }
        boolean selected = selection != null && selection.isSelected();
        boolean executable = executableOf(selected, decision, blocked);

        List<MigrationProblemCode> problemCodes = new ArrayList<>();
        if (validation != null) {
            for (MigrationProblem problem : validation.getProblems()) {
                if (version.equals(problem.getVersion()) && !problemCodes.contains(problem.getCode())) {
                    problemCodes.add(problem.getCode());
                }
            }
        }

        return new MigrationPlanEntry(version, info.getType(), state, info.getLedgerState(),
                info.isApplied(), info.getFlags(), action, reason, selected, executable, blocked,
                info.getDescription(), info.getInstalledOn(), info.getExecutionTime(),
                info.getChecksum(), info.getChecksumVersion(), info.getErrorCode(),
                info.getErrorMessage(), problemCodes, info.getRepairActions(), changes);
    }

    /**
     * The single executability rule (plan D1/M9): {@code executable = selected && the unit
     * decision is EXECUTE && no blocking problem}. The truth table is pinned by test.
     */
    static boolean executableOf(boolean selected, MigrationUnitDecision decision, boolean blocked) {
        return selected && decision != null && decision.isExecute() && !blocked;
    }

    /**
     * The first blocking problem that applies to this entry: a problem of this version or a
     * global ledger/state problem (which blocks every entry).
     */
    static MigrationProblem blockingProblem(String version, MigrationValidationResult validation,
                                            MigrationLedgerSnapshot snapshot) {
        if (validation == null) {
            return null;
        }
        for (MigrationProblem problem : validation.getProblems()) {
            if (!isBlocking(problem, snapshot)) {
                continue;
            }
            String problemVersion = problem.getVersion();
            if (problemVersion == null || problemVersion.equals(version)
                    || isGlobalProblem(problem.getCode())) {
                return problem;
            }
        }
        return null;
    }

    /** The first ERROR problem attached to this version (even if it does not block the command). */
    static MigrationProblem ownError(String version, MigrationValidationResult validation) {
        if (validation == null) {
            return null;
        }
        for (MigrationProblem problem : validation.getProblems()) {
            if (problem.isError() && version.equals(problem.getVersion())) {
                return problem;
            }
        }
        return null;
    }

    private static MigrationPlanAction actionOf(MigrationInfoState state, boolean resolved,
                                                MigrationUnitDecision decision,
                                                MigrationOutOfOrderPolicy policy) {
        if (!resolved) {
            // a baseline row is a baseline even without a model (design 01 §5.2)
            if (state == MigrationInfoState.BASELINE) {
                return MigrationPlanAction.BASELINE;
            }
            // a ledger-only PENDING / ROLLED_BACK orphan has no model to plan; every other
            // ledger-only row is displayed as MISSING / FUTURE and planned as MISSING
            return state == MigrationInfoState.PENDING || state == MigrationInfoState.ROLLED_BACK
                    ? MigrationPlanAction.NONE : MigrationPlanAction.MISSING;
        }
        switch (state) {
            case PENDING:
            case ROLLED_BACK:
                return MigrationPlanAction.EXECUTE;
            case APPLIED:
                return decision != null && decision.isExecute()
                        ? MigrationPlanAction.EXECUTE : MigrationPlanAction.APPLIED;
            case MARKED_RAN:
                return MigrationPlanAction.APPLIED;
            case OUT_OF_ORDER:
                return policy == MigrationOutOfOrderPolicy.EXECUTE
                        ? MigrationPlanAction.EXECUTE : MigrationPlanAction.OUT_OF_ORDER;
            case BASELINE:
                return MigrationPlanAction.BASELINE;
            case IGNORED:
                return MigrationPlanAction.IGNORED;
            case FAILED:
            case DIRTY:
            case RUNNING:
                return MigrationPlanAction.FAILED;
            case MISSING:
            case FUTURE:
            default:
                return MigrationPlanAction.MISSING;
        }
    }

    private static MigrationPlanReason reasonOf(MigrationInfoState state, boolean resolved,
                                                MigrationUnitDecision decision,
                                                MigrationSelection selection,
                                                MigrationOutOfOrderPolicy policy) {
        if (!resolved) {
            if (state == MigrationInfoState.BASELINE) {
                return MigrationPlanReason.BASELINE_TAKEOVER;
            }
            return state == MigrationInfoState.PENDING || state == MigrationInfoState.ROLLED_BACK
                    ? MigrationPlanReason.LEDGER_ONLY : MigrationPlanReason.MISSING_MODEL;
        }
        switch (state) {
            case BASELINE:
                return MigrationPlanReason.BASELINE_TAKEOVER;
            case MARKED_RAN:
                return MigrationPlanReason.MARKED_RAN;
            case APPLIED:
                if (decision != null && decision.isExecute()) {
                    return MigrationPlanReason.REPEATABLE_CHANGED;
                }
                if (decision != null && decision.isError()) {
                    return errorReason(decision);
                }
                return MigrationPlanReason.ALREADY_APPLIED;
            case FAILED:
                return MigrationPlanReason.RESIDUE_FAILED;
            case DIRTY:
                return MigrationPlanReason.RESIDUE_DIRTY;
            case RUNNING:
                return MigrationPlanReason.RESIDUE_RUNNING;
            case IGNORED:
                return MigrationPlanReason.FILTERED;
            case OUT_OF_ORDER:
                if (policy == MigrationOutOfOrderPolicy.IGNORE) {
                    return MigrationPlanReason.OUT_OF_ORDER_IGNORE;
                }
                if (policy == MigrationOutOfOrderPolicy.EXECUTE) {
                    return MigrationPlanReason.OUT_OF_ORDER_EXECUTE;
                }
                return MigrationPlanReason.OUT_OF_ORDER_FAIL;
            case ROLLED_BACK:
                return MigrationPlanReason.ROLLED_BACK_WOULD_RESET;
            case PENDING:
            default:
                if (decision != null && decision.isExecute()) {
                    return MigrationPlanReason.PENDING;
                }
                if (selection != null && selection.getReason() == MigrationDecisionReason.BASELINE_TAKEOVER) {
                    return MigrationPlanReason.BASELINE_TAKEOVER;
                }
                if (selection != null && isFilterReason(selection.getReason())) {
                    return MigrationPlanReason.FILTERED;
                }
                return MigrationPlanReason.PENDING;
        }
    }

    private static boolean isFilterReason(MigrationDecisionReason reason) {
        return reason == MigrationDecisionReason.IGNORED
                || reason == MigrationDecisionReason.CONTEXT
                || reason == MigrationDecisionReason.LABEL
                || reason == MigrationDecisionReason.RUN_ON_NEVER;
    }

    private static MigrationPlanReason errorReason(MigrationUnitDecision decision) {
        if (decision.getErrorCode() == null) {
            return MigrationPlanReason.BLOCKED;
        }
        String code = decision.getErrorCode().getErrorCode();
        if (ERR_DB_MIGRATION_CHECKSUM_MISMATCH.getErrorCode().equals(code)) {
            return MigrationPlanReason.CHECKSUM_MISMATCH;
        }
        if (ERR_DB_MIGRATION_CONCURRENT_MODIFICATION.getErrorCode().equals(code)) {
            return MigrationPlanReason.RESIDUE_RUNNING;
        }
        if (ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION.getErrorCode().equals(code)) {
            return MigrationPlanReason.BLOCKED;
        }
        return MigrationPlanReason.BLOCKED;
    }

    /** The reason token of a blocking problem code. */
    static MigrationPlanReason reasonOf(MigrationProblemCode code) {
        switch (code) {
            case CHECKSUM_MISMATCH:
                return MigrationPlanReason.CHECKSUM_MISMATCH;
            case DIALECT_UNSUPPORTED:
                return MigrationPlanReason.DIALECT_UNSUPPORTED;
            case OUT_OF_ORDER:
                return MigrationPlanReason.OUT_OF_ORDER_FAIL;
            case MISSING_MIGRATION:
                return MigrationPlanReason.MISSING_MODEL;
            case FAILED_MIGRATION:
                return MigrationPlanReason.RESIDUE_FAILED;
            case DIRTY_MIGRATION:
                return MigrationPlanReason.RESIDUE_DIRTY;
            case RUNNING_MIGRATION:
                return MigrationPlanReason.RESIDUE_RUNNING;
            default:
                return MigrationPlanReason.BLOCKED;
        }
    }
}

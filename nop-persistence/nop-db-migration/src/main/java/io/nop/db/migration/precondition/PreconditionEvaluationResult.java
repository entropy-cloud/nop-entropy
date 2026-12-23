package io.nop.db.migration.precondition;

import io.nop.db.migration.PreconditionOnFail;
import io.nop.db.migration.core.MigrationDiagnostic;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Outcome of evaluating a precondition tree (D2/D3): whether the root holds, the
 * resolved action when it does not, every contributing failure and the structured
 * diagnostics of the {@code CONTINUE} / {@code WARN} failures.
 */
public final class PreconditionEvaluationResult {

    private final boolean satisfied;
    private final PreconditionOnFail action;
    private final List<PreconditionFailure> failures;
    private final List<MigrationDiagnostic> diagnostics;

    public PreconditionEvaluationResult(boolean satisfied, PreconditionOnFail action,
                                        List<PreconditionFailure> failures, String version) {
        this.satisfied = satisfied;
        this.action = action;
        this.failures = failures == null ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(failures));

        List<MigrationDiagnostic> collected = new ArrayList<>();
        for (PreconditionFailure failure : this.failures) {
            if (failure.getOnFail() == PreconditionOnFail.CONTINUE) {
                collected.add(new MigrationDiagnostic(MigrationDiagnostic.Severity.INFO, version,
                        failure.getId(), failure.getType(), failure.getMessage()));
            } else if (failure.getOnFail() == PreconditionOnFail.WARN) {
                collected.add(new MigrationDiagnostic(MigrationDiagnostic.Severity.WARN, version,
                        failure.getId(), failure.getType(), failure.getMessage()));
            }
        }
        this.diagnostics = Collections.unmodifiableList(collected);
    }

    public boolean isSatisfied() {
        return satisfied;
    }

    /**
     * The most severe effective action of the contributing failures; {@code null} when
     * the root is satisfied.
     */
    public PreconditionOnFail getAction() {
        return action;
    }

    public List<PreconditionFailure> getFailures() {
        return failures;
    }

    /**
     * INFO diagnostics for {@code CONTINUE} failures and WARN diagnostics for
     * {@code WARN} failures. They are the testable signal, not log text.
     */
    public List<MigrationDiagnostic> getDiagnostics() {
        return diagnostics;
    }

    /**
     * The failure that owns the resolved action (the first one when several share it),
     * or {@code null} when the root is satisfied.
     */
    public PreconditionFailure getBlockingFailure() {
        if (failures.isEmpty()) {
            return null;
        }
        for (PreconditionFailure failure : failures) {
            if (failure.getOnFail() == action) {
                return failure;
            }
        }
        return failures.get(0);
    }
}

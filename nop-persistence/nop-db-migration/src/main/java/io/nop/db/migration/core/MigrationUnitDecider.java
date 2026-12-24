/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerStateMachine;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerModel;
import io.nop.db.migration.model.DbMigrationModel;

import java.util.Objects;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CHECKSUM_MISMATCH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CONCURRENT_MODIFICATION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNSUPPORTED_CHECKSUM_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION;
import static io.nop.db.migration.core.MigrationDecisionReason.ALREADY_APPLIED;
import static io.nop.db.migration.core.MigrationDecisionReason.BASELINE_TAKEOVER;
import static io.nop.db.migration.core.MigrationDecisionReason.LEDGER_ONLY;
import static io.nop.db.migration.core.MigrationDecisionReason.LEGACY_CHECKSUM_NOT_COMPARED;
import static io.nop.db.migration.core.MigrationDecisionReason.MARKED_RAN;
import static io.nop.db.migration.core.MigrationDecisionReason.PENDING;
import static io.nop.db.migration.core.MigrationDecisionReason.REPEATABLE_CHANGED;
import static io.nop.db.migration.core.MigrationDecisionReason.REPEATABLE_UNCHANGED;
import static io.nop.db.migration.core.MigrationDecisionReason.ROLLED_BACK_WOULD_RESET;

/**
 * The single unit decision of one version key (plan D2): a <b>total</b> function
 * {@code decide(row, migration, repeatable, checksumState) -> EXECUTE | SKIP(reason) |
 * ERROR(code, detail)}.
 *
 * <p>It covers every history state the ledger can hold, so no branch is an implicit
 * {@code continue}: an unknown state is rejected by the state machine before the switch and
 * the switch itself has no optimistic default. The function is read-only; the write parts
 * of a unit (seed row, {@code ROLLED_BACK} reset, attempt allocation, {@code RUNNING} intent,
 * change/result rows) stay in the caller, which is why the same decision serves the real
 * {@code migrate} unit and the plan preview.</p>
 *
 * <p>{@link ChecksumState} is computed from the stored row and the current model. It is a
 * separate input so a caller can hand in the already-computed state (the preview and the
 * unit must not compute it twice with different rules).</p>
 */
public final class MigrationUnitDecider {

    /** The comparison of the stored checksum with the current migration content. */
    public enum ChecksumState {
        /** No row, or the row is not applied: there is no checksum evidence. */
        NOT_APPLICABLE,
        /** The stored checksum equals the recomputed one (or no stored value exists). */
        MATCHES,
        /** The stored checksum differs from the recomputed one. */
        MISMATCH,
        /** The stored checksum version is legacy: it can not be recomputed, never compared. */
        LEGACY,
        /** The stored checksum version is not registered: a typed failure. */
        UNSUPPORTED_VERSION
    }

    private MigrationUnitDecider() {
    }

    /**
     * The checksum state of one history row against the current model. A missing stored
     * checksum is "nothing to compare" ({@link ChecksumState#MATCHES}), exactly like the
     * unit's existing comparison.
     */
    public static ChecksumState checksumState(NopDbMigrationHistory row, DbMigrationModel migration) {
        if (row == null || migration == null || !LedgerStates.isApplied(row.getState())) {
            return ChecksumState.NOT_APPLICABLE;
        }
        String checksumVersion = row.getChecksumVersion();
        if (MigrationChecksumAlgorithms.isLegacy(checksumVersion)) {
            return ChecksumState.LEGACY;
        }
        if (!MigrationChecksumAlgorithms.isRegistered(checksumVersion)) {
            return ChecksumState.UNSUPPORTED_VERSION;
        }
        String recomputed = MigrationChecksumAlgorithms.checksum(checksumVersion, migration);
        if (row.getChecksum() != null && !row.getChecksum().equals(recomputed)) {
            return ChecksumState.MISMATCH;
        }
        return ChecksumState.MATCHES;
    }

    /** Convenience overload: it computes the checksum state with {@link #checksumState}. */
    public static MigrationUnitDecision decide(NopDbMigrationHistory row, DbMigrationModel migration,
                                               boolean repeatable) {
        return decide(row, migration, repeatable, checksumState(row, migration));
    }

    /**
     * The full function. Every combination of the inputs has exactly one outcome:
     * <ul>
     *   <li>no row / {@code PENDING} → {@code EXECUTE(PENDING)} (the real run seeds);</li>
     *   <li>{@code ROLLED_BACK} → {@code EXECUTE(ROLLED_BACK_WOULD_RESET)} (the real run resets);</li>
     *   <li>baseline row → {@code SKIP(BASELINE_TAKEOVER)};</li>
     *   <li>{@code MARKED_RAN} → {@code SKIP(MARKED_RAN)};</li>
     *   <li>applied: legacy → {@code SKIP(LEGACY_CHECKSUM_NOT_COMPARED)}, unsupported version →
     *       {@code ERROR}, mismatch → repeatable {@code EXECUTE(REPEATABLE_CHANGED)} / hard
     *       {@code ERROR(CHECKSUM_MISMATCH)}, unchanged repeatable → {@code SKIP(REPEATABLE_UNCHANGED)},
     *       unchanged versioned → {@code SKIP(ALREADY_APPLIED)};</li>
     *   <li>{@code RUNNING} / {@code ROLLING_BACK} → {@code ERROR(CONCURRENT_MODIFICATION)};</li>
     *   <li>{@code FAILED} / {@code DIRTY} → {@code ERROR(UNSUPPORTED_STATE_TRANSITION)};</li>
     *   <li>no model → {@code SKIP(LEDGER_ONLY)}.</li>
     * </ul>
     */
    public static MigrationUnitDecision decide(NopDbMigrationHistory row, DbMigrationModel migration,
                                               boolean repeatable, ChecksumState checksumState) {
        Objects.requireNonNull(checksumState, "checksumState");
        if (migration == null) {
            // a ledger-only version: nothing can be executed for it
            return MigrationUnitDecision.skip(LEDGER_ONLY);
        }
        if (row == null) {
            // no row yet: the real run inserts the PENDING seed row and executes
            return MigrationUnitDecision.execute(PENDING);
        }
        String state = row.getState();
        // the token gate: an unknown token is a typed failure, never a default branch
        LedgerStateMachine.requireKnownHistoryState(state, MigrationLedgerModel.HISTORY_TABLE_NAME);

        if (Boolean.TRUE.equals(row.getBaseline())) {
            // the baseline row was applied by takeover, not by execution
            return MigrationUnitDecision.skip(BASELINE_TAKEOVER);
        }
        switch (state) {
            case LedgerStates.PENDING:
                return MigrationUnitDecision.execute(PENDING);
            case LedgerStates.MARKED_RAN:
                return MigrationUnitDecision.skip(MARKED_RAN);
            case LedgerStates.SUCCEEDED:
                return decideApplied(repeatable, checksumState);
            case LedgerStates.RUNNING:
            case LedgerStates.ROLLING_BACK:
                return MigrationUnitDecision.error(ERR_DB_MIGRATION_CONCURRENT_MODIFICATION,
                        "the version is " + state + " (another run or a crash residue owns it)");
            case LedgerStates.FAILED:
            case LedgerStates.DIRTY:
                return MigrationUnitDecision.error(ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION,
                        "the version is " + state + " and needs an explicit repair");
            case LedgerStates.ROLLED_BACK:
                return MigrationUnitDecision.execute(ROLLED_BACK_WOULD_RESET);
            default:
                // unreachable: the token gate above rejects every unknown state
                throw new IllegalStateException("unhandled history state: " + state);
        }
    }

    private static MigrationUnitDecision decideApplied(boolean repeatable, ChecksumState checksumState) {
        switch (checksumState) {
            case LEGACY:
                return MigrationUnitDecision.skip(LEGACY_CHECKSUM_NOT_COMPARED);
            case UNSUPPORTED_VERSION:
                return MigrationUnitDecision.error(ERR_DB_MIGRATION_UNSUPPORTED_CHECKSUM_VERSION,
                        "the stored checksum version can not be recomputed");
            case MISMATCH:
                if (repeatable) {
                    // Flyway semantics: a changed repeatable migration reruns
                    return MigrationUnitDecision.execute(REPEATABLE_CHANGED);
                }
                return MigrationUnitDecision.error(ERR_DB_MIGRATION_CHECKSUM_MISMATCH,
                        "the stored checksum does not match the current migration content");
            case NOT_APPLICABLE:
            case MATCHES:
            default:
                return MigrationUnitDecision.skip(repeatable ? REPEATABLE_UNCHANGED : ALREADY_APPLIED);
        }
    }
}

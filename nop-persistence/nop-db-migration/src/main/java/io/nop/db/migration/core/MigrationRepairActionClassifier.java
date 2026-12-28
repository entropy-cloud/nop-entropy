/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.ledger.MigrationLedgerResidue;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The single repair decision table of the diagnostics (plan D8, design 04 §7.5): which repair
 * actions a {@code validate} problem exposes, and which actions an {@code info} state
 * exposes.
 *
 * <p>There is exactly one action vocabulary, {@link RepairOption.Kind}: this class never
 * defines a token, an enum or a second table of action names. The availability of an action is
 * not invented here either:</p>
 *
 * <ul>
 *   <li>a <b>residue</b> problem ({@code RUNNING_MIGRATION} / {@code DIRTY_MIGRATION} /
 *       {@code FAILED_MIGRATION}) reads its options from {@link MigrationRecoveryGate}'s
 *       {@link RepairOptions} (the ledger stage plus the read-only model/guard refinement), and
 *       only keeps the kinds the D8 row of that problem allows;</li>
 *   <li>a <b>non-residue</b> problem is decided by the explicit table below, one row per
 *       problem code. The switch is an exhaustive switch expression: adding a problem code
 *       without classifying it is a compile error, never a silent empty action list.</li>
 * </ul>
 *
 * <p>The classifier only <b>describes</b>: it never selects, executes or defaults an action.
 * {@code repair} still requires exactly one explicit action, one explicit version and the
 * required confirmations, and it re-checks every precondition of the action it runs.</p>
 */
public final class MigrationRepairActionClassifier {

    private static final Logger LOG = LoggerFactory.getLogger(MigrationRepairActionClassifier.class);

    /** The D8 residue rows: the action kinds each residue problem may expose. */
    private static final List<RepairOption.Kind> RUNNING_ACTIONS =
            List.of(RepairOption.Kind.RESUME);
    private static final List<RepairOption.Kind> DIRTY_ACTIONS = List.of(
            RepairOption.Kind.RESUME, RepairOption.Kind.COMPENSATE,
            RepairOption.Kind.MARK_APPLIED, RepairOption.Kind.REMOVE_FAILED);
    private static final List<RepairOption.Kind> FAILED_ACTIONS = List.of(
            RepairOption.Kind.RESUME, RepairOption.Kind.MARK_APPLIED,
            RepairOption.Kind.REMOVE_FAILED);

    private final MigrationLedgerSnapshot snapshot;
    private final MigrationRecoveryGate recoveryGate;
    private final MigrationContext context;

    public MigrationRepairActionClassifier(MigrationLedgerSnapshot snapshot,
                                           MigrationRecoveryGate recoveryGate,
                                           MigrationContext context) {
        this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
        this.recoveryGate = Objects.requireNonNull(recoveryGate, "recoveryGate");
        this.context = context;
    }

    /**
     * The available actions of one problem, in the deterministic declaration order of
     * {@link RepairOption.Kind}. Empty means "no repair action": the problem's detail names the
     * next step instead.
     */
    public List<RepairOption.Kind> actions(MigrationProblemCode code, String version) {
        Objects.requireNonNull(code, "code");
        return switch (code) {
            case RUNNING_MIGRATION -> residueActions(version, RUNNING_ACTIONS, true);
            case DIRTY_MIGRATION -> residueActions(version, DIRTY_ACTIONS, false);
            case FAILED_MIGRATION -> residueActions(version, FAILED_ACTIONS, false);
            case CHECKSUM_MISMATCH -> List.of(RepairOption.Kind.ALIGN_CHECKSUM);
            case MISSING_MIGRATION, OUT_OF_ORDER, DUPLICATE_VERSION, UNSUPPORTED_CHECKSUM_VERSION,
                 CHECKSUM_UNKNOWN, DIALECT_UNSUPPORTED, LEDGER_SCHEMA_MISMATCH,
                 EXISTING_SCHEMA_WITHOUT_LEDGER, BASELINE_MISMATCH, ROLLBACK_IMPOSSIBLE,
                 SOURCE_FINGERPRINT_MISMATCH -> List.of();
        };
    }

    /**
     * The problem code an {@code info} display state stands for, or {@code null} when the
     * state exposes no repair action. The mapping is one table for both commands, so
     * {@code info} and {@code validate} never disagree about the actions of a residue.
     */
    public static MigrationProblemCode problemCodeOf(MigrationInfoState state) {
        Objects.requireNonNull(state, "state");
        return switch (state) {
            case FAILED -> MigrationProblemCode.FAILED_MIGRATION;
            case DIRTY -> MigrationProblemCode.DIRTY_MIGRATION;
            case RUNNING -> MigrationProblemCode.RUNNING_MIGRATION;
            case PENDING, APPLIED, MISSING, FUTURE, OUT_OF_ORDER, IGNORED, BASELINE, MARKED_RAN,
                 ROLLED_BACK -> null;
        };
    }

    /**
     * The residue actions of one problem: the gate's options intersected with the D8 row of the
     * problem. {@code requireProven} is the {@code RUNNING_MIGRATION} rule - a running attempt
     * only exposes {@code RESUME} when the decision table proves it safe ({@code AVAILABLE});
     * every other residue exposes each option the gate did not mark {@code UNAVAILABLE}.
     */
    private List<RepairOption.Kind> residueActions(String version, List<RepairOption.Kind> allowed,
                                                   boolean requireProven) {
        MigrationLedgerResidue residue = snapshot.getResidueFor(version);
        if (residue == null) {
            return List.of();
        }
        RepairOptions options = recoveryGate.ledgerOptions(residue);
        try {
            recoveryGate.enrichOptions(residue, snapshot.getResolvedOne(version), options, context);
        } catch (RuntimeException enrichmentFailure) {
            // a read-only enrichment failure never changes the blocking conclusion and never
            // invents an option: the ledger-derived options stay as they are, and the repair
            // command re-checks every precondition of the action it runs
            LOG.warn("nop.db.migration.repair-option-enrichment-failed: version={}, detail={}",
                    version, MigrationEngine.errorMessage(enrichmentFailure));
        }
        List<RepairOption.Kind> actions = new ArrayList<>();
        for (RepairOption option : options.all()) {
            if (!allowed.contains(option.getKind())
                    || option.getAvailability() == RepairOption.Availability.UNAVAILABLE) {
                continue;
            }
            if (requireProven && option.getAvailability() != RepairOption.Availability.AVAILABLE) {
                continue;
            }
            actions.add(option.getKind());
        }
        return actions;
    }
}

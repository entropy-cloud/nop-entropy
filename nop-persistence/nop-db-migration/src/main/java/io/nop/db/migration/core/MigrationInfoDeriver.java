/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.commons.util.StringHelper;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.model.DbMigrationModel;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_BASELINE;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_FAKE;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_IGNORED;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_MARKED_RAN;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_OUT_OF_ORDER;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_OUT_OF_ORDER_EXECUTED;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_OUT_OF_ORDER_EXECUTED_UNKNOWN;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_ROLLING_BACK;
import static io.nop.db.migration.core.MigrationInfoState.APPLIED;
import static io.nop.db.migration.core.MigrationInfoState.BASELINE;
import static io.nop.db.migration.core.MigrationInfoState.DIRTY;
import static io.nop.db.migration.core.MigrationInfoState.FAILED;
import static io.nop.db.migration.core.MigrationInfoState.IGNORED;
import static io.nop.db.migration.core.MigrationInfoState.MARKED_RAN;
import static io.nop.db.migration.core.MigrationInfoState.OUT_OF_ORDER;
import static io.nop.db.migration.core.MigrationInfoState.PENDING;
import static io.nop.db.migration.core.MigrationInfoState.ROLLED_BACK;
import static io.nop.db.migration.core.MigrationInfoState.RUNNING;

/**
 * The pure derivation of the twelve {@code info} states (plan D4, design 04 §7.2).
 *
 * <p>It only reads the already-read {@link MigrationLedgerSnapshot} (and the read-only repair
 * decision table for the actions of a residue): no table is created, no row is written and no
 * lock is taken. Every version key of "resolved set ∪ ledger" gets exactly one display state;
 * the raw ledger token stays in the entry, so a display state never replaces the evidence.
 * The priority order is the one of plan D4:</p>
 *
 * <ol>
 *   <li>a baseline history row is {@code BASELINE};</li>
 *   <li>a resolved versioned migration at or below the effective baseline (no row or a
 *       {@code PENDING} row) is {@code BASELINE}: taken over, never executed;</li>
 *   <li>{@code MARKED_RAN} (non-baseline) is {@code MARKED_RAN};</li>
 *   <li>{@code SUCCEEDED} is {@code APPLIED} (a fake row keeps the fake flag);</li>
 *   <li>{@code FAILED} / {@code DIRTY} / {@code RUNNING} / {@code ROLLING_BACK} /
 *       {@code ROLLED_BACK} keep their state ({@code ROLLING_BACK} displays as
 *       {@code RUNNING});</li>
 *   <li>a resolved, unapplied migration excluded by ignore / context / label / runOn=NEVER
 *       is {@code IGNORED};</li>
 *   <li>a resolved, unapplied, unfiltered versioned migration below the highest applied
 *       version and above the baseline is {@code OUT_OF_ORDER};</li>
 *   <li>a ledger-only row keeps {@code PENDING} / {@code ROLLED_BACK}, and is
 *       {@code FUTURE} / {@code MISSING} otherwise (above every resolved version, or no
 *       resolved version at all, is {@code FUTURE});</li>
 *   <li>everything else is {@code PENDING}.</li>
 * </ol>
 */
public final class MigrationInfoDeriver {

    private MigrationInfoDeriver() {
    }

    /**
     * Derives the info result of one snapshot, in version order (repeatables last). The
     * classifier is the same repair decision table {@code validate} uses, so a residue state
     * never exposes different actions in the two commands.
     */
    public static MigrationInfoResult derive(MigrationLedgerSnapshot snapshot,
                                             MigrationRepairActionClassifier repairActions) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(repairActions, "repairActions");
        Set<String> versions = new TreeSet<>(MigrationValidator.VERSION_KEY_ORDER);
        for (NopDbMigrationHistory row : snapshot.getHistory()) {
            versions.add(row.getVersion());
        }
        for (DbMigrationModel migration : snapshot.getResolved()) {
            versions.add(migration.getVersion());
        }
        List<MigrationInfoEntry> entries = new ArrayList<>(versions.size());
        for (String version : versions) {
            entries.add(deriveEntry(snapshot, version, repairActions));
        }
        return new MigrationInfoResult(snapshot.getQuerySpace(), entries);
    }

    /** Derives exactly one version key; it is unique in the result set by construction. */
    static MigrationInfoEntry deriveEntry(MigrationLedgerSnapshot snapshot, String version,
                                          MigrationRepairActionClassifier repairActions) {
        NopDbMigrationHistory row = snapshot.getHistory(version);
        DbMigrationModel migration = snapshot.getResolvedOne(version);
        boolean resolved = migration != null;
        boolean repeatable = MigrationVersionComparator.isRepeatable(version);
        String ledgerState = row == null ? null : row.getState();
        boolean baselineRow = row != null && Boolean.TRUE.equals(row.getBaseline());
        boolean filtered = resolved && snapshot.isFiltered(migration);
        String baseline = snapshot.getEffectiveBaseline();
        boolean unapplied = row == null || LedgerStates.PENDING.equals(ledgerState);

        MigrationInfoState state;
        if (baselineRow) {
            state = BASELINE;
        } else if (!resolved && row != null) {
            // the file is gone: the snapshot owns the ledger-only display (a PENDING row
            // stays PENDING, a ROLLED_BACK one keeps its token, an applied or residual row
            // is FUTURE above every resolved version and MISSING otherwise)
            state = MigrationInfoState.valueOf(snapshot.ledgerOnlyDisplayState(version));
        } else if (unapplied && resolved && !repeatable && baseline != null
                && MigrationVersionComparator.compareVersions(version, baseline) <= 0) {
            state = BASELINE;
        } else if (LedgerStates.MARKED_RAN.equals(ledgerState)) {
            state = MARKED_RAN;
        } else if (LedgerStates.SUCCEEDED.equals(ledgerState)) {
            state = APPLIED;
        } else if (LedgerStates.FAILED.equals(ledgerState)) {
            state = FAILED;
        } else if (LedgerStates.DIRTY.equals(ledgerState)) {
            state = DIRTY;
        } else if (LedgerStates.RUNNING.equals(ledgerState)
                || LedgerStates.ROLLING_BACK.equals(ledgerState)) {
            state = RUNNING;
        } else if (LedgerStates.ROLLED_BACK.equals(ledgerState)) {
            state = ROLLED_BACK;
        } else if (unapplied && resolved && filtered) {
            state = IGNORED;
        } else if (unapplied && resolved && snapshot.isOutOfOrder(migration)) {
            // the snapshot owns the criterion shared with validate and the execution path
            state = OUT_OF_ORDER;
        } else {
            state = PENDING;
        }

        List<String> flags = new ArrayList<>();
        if (row != null && Boolean.TRUE.equals(row.getFake())) {
            flags.add(FLAG_FAKE);
        }
        if (baselineRow) {
            flags.add(FLAG_BASELINE);
        }
        if (LedgerStates.MARKED_RAN.equals(ledgerState)) {
            flags.add(FLAG_MARKED_RAN);
        }
        if (filtered) {
            // an applied migration excluded by context / label / ignore is still shown
            // with its ledger state; IGNORED is only the display state of an unapplied one
            flags.add(FLAG_IGNORED);
        }
        if (state == OUT_OF_ORDER) {
            flags.add(FLAG_OUT_OF_ORDER);
        }
        if (LedgerStates.ROLLING_BACK.equals(ledgerState)) {
            flags.add(FLAG_ROLLING_BACK);
        }
        Boolean executedOutOfOrder = deriveOutOfOrderExecuted(snapshot, version, row, repeatable);
        if (Boolean.TRUE.equals(executedOutOfOrder)) {
            flags.add(FLAG_OUT_OF_ORDER_EXECUTED);
        } else if (executedOutOfOrder == null) {
            flags.add(FLAG_OUT_OF_ORDER_EXECUTED_UNKNOWN);
        }

        MigrationInfoEntry.Type type = !resolved ? MigrationInfoEntry.Type.LEDGER_ONLY
                : repeatable ? MigrationInfoEntry.Type.REPEATABLE
                : MigrationInfoEntry.Type.VERSIONED;
        MigrationProblemCode problemCode = MigrationRepairActionClassifier.problemCodeOf(state);
        return new MigrationInfoEntry(version, type, state, row, flags,
                row == null ? null : row.getInstalledOn(), descriptionOf(row, migration),
                problemCode == null ? List.of() : repairActions.actions(problemCode, version));
    }

    private static String descriptionOf(NopDbMigrationHistory row, DbMigrationModel migration) {
        if (row != null && !StringHelper.isBlank(row.getDescription())) {
            return row.getDescription();
        }
        return migration == null ? null : migration.getDescription();
    }

    /**
     * Whether an applied version was executed after a higher version was already applied.
     * The only evidence is {@code installedOn}: a lower version installed later than the
     * highest applied version above it proves an out-of-order execution. A missing or equal
     * timestamp is {@code null} (unknown) instead of a guess. Never-executed applied rows
     * ({@code MARKED_RAN}, baseline) are not execution evidence and return {@code false}.
     */
    static Boolean deriveOutOfOrderExecuted(MigrationLedgerSnapshot snapshot, String version,
                                            NopDbMigrationHistory row, boolean repeatable) {
        if (row == null || repeatable || !LedgerStates.SUCCEEDED.equals(row.getState())
                || Boolean.TRUE.equals(row.getBaseline())) {
            return Boolean.FALSE;
        }
        LocalDateTime installedOn = row.getInstalledOn();
        if (installedOn == null) {
            return null;
        }
        boolean anyHigher = false;
        LocalDateTime latestHigher = null;
        for (NopDbMigrationHistory other : snapshot.getHistory()) {
            if (MigrationVersionComparator.isRepeatable(other.getVersion())
                    || !LedgerStates.isApplied(other.getState())
                    || MigrationVersionComparator.compareVersions(other.getVersion(), version) <= 0) {
                continue;
            }
            anyHigher = true;
            if (other.getInstalledOn() == null) {
                return null;
            }
            if (latestHigher == null || other.getInstalledOn().isAfter(latestHigher)) {
                latestHigher = other.getInstalledOn();
            }
        }
        if (!anyHigher) {
            return Boolean.FALSE;
        }
        int compared = installedOn.compareTo(latestHigher);
        if (compared > 0) {
            return Boolean.TRUE;
        }
        return compared == 0 ? null : Boolean.FALSE;
    }
}

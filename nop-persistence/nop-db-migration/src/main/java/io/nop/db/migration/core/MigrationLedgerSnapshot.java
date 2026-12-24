/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationLedgerUpgrade;
import io.nop.db.migration.ledger.LedgerStateMachine;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.LedgerUpgradeMarkerStore;
import io.nop.db.migration.ledger.LedgerTableInspection;
import io.nop.db.migration.ledger.LedgerUpgradeStage;
import io.nop.db.migration.ledger.MigrationLedgerBootstrap;
import io.nop.db.migration.ledger.MigrationLedgerModel;
import io.nop.db.migration.ledger.MigrationLedgerResidue;
import io.nop.db.migration.ledger.MigrationLedgerResidueScanner;
import io.nop.db.migration.ledger.MigrationLedgerScan;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.DbMigrationModel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The read-only resolved×ledger snapshot of one diagnostic command (plan D2/D4): the sorted
 * resolved migration set (duplicates kept), the whole history, the residual scan, the ledger
 * structure inspection and the upgrade marker stage, plus the derived values every problem
 * judgement shares (filtered migrations, effective baseline, highest applied and highest
 * resolved version).
 *
 * <p>Reading it creates no table, writes no row and takes no whole-command lock: the ledger
 * store's read surface returns an empty ledger when the tables are absent, the bootstrap
 * inspection is read-only and the marker store only loads. An unknown ledger state token is
 * a typed failure of the residue scanner, never "not applied".</p>
 */
public final class MigrationLedgerSnapshot {

    /** Display state of a ledger-only row above every resolved version (plan D4/F16). */
    public static final String FUTURE = "FUTURE";
    /** Display state of a ledger-only row at or below the highest resolved version. */
    public static final String MISSING = "MISSING";
    /** Display state of a ledger-only PENDING row (plan D4 priority 9). */
    public static final String PENDING = "PENDING";
    /** Display state of a ledger-only ROLLED_BACK row (plan D4 priority 5). */
    public static final String ROLLED_BACK = "ROLLED_BACK";

    private final String querySpace;
    private final MigrationLedgerStore store;
    private final List<DbMigrationModel> resolved;
    private final Map<String, List<DbMigrationModel>> resolvedByVersion;
    private final List<NopDbMigrationHistory> history;
    private final Map<String, NopDbMigrationHistory> historyByVersion;
    private final MigrationLedgerScan residueScan;
    private final List<LedgerTableInspection> ledgerInspections;
    private final LedgerUpgradeStage upgradeStage;
    private final Set<DbMigrationModel> filtered;
    private final String effectiveBaseline;
    private final String maxAppliedVersion;
    private final String maxResolvedVersion;
    /** Lazy change-row read for the residue of a non-residual repair target (plan D8). */
    private List<NopDbMigrationChange> allChangeRows;

    private MigrationLedgerSnapshot(MigrationLedgerStore store, String querySpace,
                                    List<DbMigrationModel> resolved,
                                    List<NopDbMigrationHistory> history, MigrationLedgerScan residueScan,
                                    List<LedgerTableInspection> ledgerInspections,
                                    LedgerUpgradeStage upgradeStage, Set<DbMigrationModel> filtered,
                                    String configuredBaseline) {
        this.store = store;
        this.querySpace = querySpace;
        this.resolved = Collections.unmodifiableList(new ArrayList<>(resolved));
        Map<String, List<DbMigrationModel>> byVersion = new LinkedHashMap<>();
        for (DbMigrationModel migration : this.resolved) {
            byVersion.computeIfAbsent(migration.getVersion(), key -> new ArrayList<>()).add(migration);
        }
        this.resolvedByVersion = Collections.unmodifiableMap(byVersion);

        this.history = Collections.unmodifiableList(new ArrayList<>(history));
        Map<String, NopDbMigrationHistory> historyByVersionMap = new LinkedHashMap<>();
        for (NopDbMigrationHistory row : this.history) {
            // the version key is the table identity: a second row is a ledger inconsistency
            if (historyByVersionMap.put(row.getVersion(), row) != null) {
                throw new IllegalStateException("duplicate history row for version " + row.getVersion());
            }
        }
        this.historyByVersion = Collections.unmodifiableMap(historyByVersionMap);
        this.residueScan = residueScan;
        this.ledgerInspections = Collections.unmodifiableList(new ArrayList<>(ledgerInspections));
        this.upgradeStage = upgradeStage;
        this.filtered = filtered;
        this.effectiveBaseline = effectiveBaseline(this.history, configuredBaseline);
        this.maxAppliedVersion = computeMaxApplied(this.history);
        this.maxResolvedVersion = computeMaxResolved(this.resolved);
    }

    /**
     * Reads the snapshot. Nothing is created and nothing is written; the context supplies the
     * plan filters (ignore / context / label / runOn) exactly like the migrate loop.
     */
    public static MigrationLedgerSnapshot read(MigrationLedgerStore store,
                                               List<DbMigrationModel> resolvedMigrations,
                                               MigrationContext context) {
        if (store == null) {
            throw new IllegalArgumentException("the ledger store must not be null");
        }
        String querySpace = store.getQuerySpace();
        MigrationLedgerModel ledgerModel = store.getLedgerModel();
        // M13: inspect the structure before any v2 column query. A v1 shape has no v2 columns,
        // so loadAllHistory() would fail with a raw SQL error instead of the structural
        // mismatch the judge can report.
        List<LedgerTableInspection> inspections =
                new MigrationLedgerBootstrap(store.getJdbcTemplate(), querySpace, ledgerModel).inspect();
        boolean structureReadable = true;
        for (LedgerTableInspection inspection : inspections) {
            if (inspection.isMismatch()) {
                structureReadable = false;
                break;
            }
        }

        List<NopDbMigrationHistory> history;
        MigrationLedgerScan residueScan;
        if (structureReadable) {
            history = store.loadAllHistory();
            // the single state-token gate of the history: an unknown token is a typed failure,
            // never "not applied" and never any known state
            for (NopDbMigrationHistory row : history) {
                LedgerStateMachine.requireKnownHistoryState(row.getState(),
                        MigrationLedgerModel.HISTORY_TABLE_NAME);
            }
            // the residual scan is also the single state-token gate: an unknown token fails typed
            residueScan = new MigrationLedgerResidueScanner(store).scan();
        } else {
            // the incompatible shape is reported by the judge as LEDGER_SCHEMA_MISMATCH: an
            // empty history and an empty scan, with zero writes and no raw SQL error
            history = new ArrayList<>();
            residueScan = MigrationLedgerScan.empty();
        }

        LedgerUpgradeStage upgradeStage = null;
        if (store.getJdbcTemplate().existsTable(querySpace, MigrationLedgerModel.MARKER_TABLE_NAME)) {
            NopDbMigrationLedgerUpgrade marker = new LedgerUpgradeMarkerStore(store.getJdbcTemplate(),
                    querySpace, ledgerModel).load();
            if (marker != null) {
                upgradeStage = LedgerUpgradeStage.parse(marker.getStage());
            }
        }

        Set<DbMigrationModel> filtered =
                Collections.newSetFromMap(new IdentityHashMap<>());
        for (DbMigrationModel migration : resolvedMigrations) {
            if (!MigrationRecoveryGate.matchesCommandFilters(context, migration)) {
                filtered.add(migration);
            }
        }
        return new MigrationLedgerSnapshot(store, querySpace, resolvedMigrations, history, residueScan,
                inspections, upgradeStage, filtered,
                context == null ? null : context.getBaselineVersion());
    }

    /**
     * The effective baseline is the highest version among the explicit
     * {@code baseline=true} history rows and the configured
     * {@code nop.db.migration.baseline-version} lower bound (plan D5). The configured value
     * is memory-only: it suppresses migrations without writing a ledger row, so it joins the
     * same comparison as the rows instead of being a second baseline concept.
     */
    public static String effectiveBaseline(List<NopDbMigrationHistory> history,
                                           String configuredBaseline) {
        String baseline = configuredBaseline;
        for (NopDbMigrationHistory row : history) {
            if (!Boolean.TRUE.equals(row.getBaseline())) {
                continue;
            }
            if (baseline == null
                    || MigrationVersionComparator.compareVersions(row.getVersion(), baseline) > 0) {
                baseline = row.getVersion();
            }
        }
        return baseline;
    }

    private static String computeMaxApplied(List<NopDbMigrationHistory> history) {
        String max = null;
        for (NopDbMigrationHistory row : history) {
            if (!LedgerStates.isApplied(row.getState())
                    || MigrationVersionComparator.isRepeatable(row.getVersion())) {
                continue;
            }
            if (max == null || MigrationVersionComparator.compareVersions(row.getVersion(), max) > 0) {
                max = row.getVersion();
            }
        }
        return max;
    }

    private static String computeMaxResolved(List<DbMigrationModel> resolved) {
        String max = null;
        for (DbMigrationModel migration : resolved) {
            String version = migration.getVersion();
            if (MigrationVersionComparator.isRepeatable(version)) {
                continue;
            }
            if (max == null || MigrationVersionComparator.compareVersions(version, max) > 0) {
                max = version;
            }
        }
        return max;
    }

    public String getQuerySpace() {
        return querySpace;
    }

    /** The resolved migrations in version order; a duplicated version appears twice. */
    public List<DbMigrationModel> getResolved() {
        return resolved;
    }

    /** Every resolved migration of one version key (usually exactly one). */
    public List<DbMigrationModel> getResolved(String version) {
        List<DbMigrationModel> list = resolvedByVersion.get(version);
        return list == null ? Collections.emptyList() : Collections.unmodifiableList(list);
    }

    /** The first resolved migration of one version key, or {@code null}. */
    public DbMigrationModel getResolvedOne(String version) {
        List<DbMigrationModel> list = resolvedByVersion.get(version);
        return list == null || list.isEmpty() ? null : list.get(0);
    }

    public boolean isResolved(String version) {
        return resolvedByVersion.containsKey(version);
    }

    /** The whole history, read-only. */
    public List<NopDbMigrationHistory> getHistory() {
        return history;
    }

    public NopDbMigrationHistory getHistory(String version) {
        return historyByVersion.get(version);
    }

    public boolean isApplied(String version) {
        NopDbMigrationHistory row = historyByVersion.get(version);
        return row != null && LedgerStates.isApplied(row.getState());
    }

    public MigrationLedgerScan getResidueScan() {
        return residueScan;
    }

    public MigrationLedgerResidue getResidue(String version) {
        for (MigrationLedgerResidue residue : residueScan.getResidues()) {
            if (residue.getVersion().equals(version)) {
                return residue;
            }
        }
        return null;
    }

    /**
     * The residue of one history row for the repair decision table (plan D8): the residual
     * scan owns the {@code RUNNING} / {@code ROLLING_BACK} / {@code DIRTY} rows, while a
     * {@code FAILED} row is not a residual state of the scanner but is a repair target. The
     * missing one is constructed from the same read-only change rows, exactly like the
     * repair entry's target residue; no row is written.
     */
    public MigrationLedgerResidue getResidueFor(String version) {
        MigrationLedgerResidue residue = getResidue(version);
        if (residue != null) {
            return residue;
        }
        NopDbMigrationHistory row = getHistory(version);
        if (row == null) {
            return null;
        }
        int attempt = row.getAttempt() == null ? 0 : row.getAttempt();
        List<NopDbMigrationChange> attemptChanges = new ArrayList<>();
        List<NopDbMigrationChange> otherChanges = new ArrayList<>();
        for (NopDbMigrationChange change : allChangeRows()) {
            if (!version.equals(change.getVersion())) {
                continue;
            }
            if (Integer.valueOf(attempt).equals(change.getAttempt())) {
                attemptChanges.add(change);
            } else {
                otherChanges.add(change);
            }
        }
        return new MigrationLedgerResidue(row, attemptChanges, otherChanges);
    }

    private List<NopDbMigrationChange> allChangeRows() {
        if (allChangeRows == null) {
            allChangeRows = store.loadAllChanges();
        }
        return allChangeRows;
    }

    public List<LedgerTableInspection> getLedgerInspections() {
        return ledgerInspections;
    }

    /** The marker stage, or {@code null} when there is no upgrade marker. */
    public LedgerUpgradeStage getUpgradeStage() {
        return upgradeStage;
    }

    /** Whether the resolved migration is excluded by ignore / context / label / runOn. */
    public boolean isFiltered(DbMigrationModel migration) {
        return filtered.contains(migration);
    }

    /**
     * Whether this resolved migration is an out-of-order candidate (plan D7, design 04 §7.4):
     * a versioned migration that is not applied, not excluded by ignore / context / label /
     * runOn, above the effective baseline and below the highest applied version. Repeatable
     * migrations never participate, and a migration taken over by the baseline is not out of
     * order because it is never executed.
     *
     * <p>This is the single criterion shared by the validate judge and the migrate execution
     * path: the policy ({@code fail} / {@code ignore} / {@code execute}) decides what happens
     * with a candidate, never whether it is one.</p>
     */
    public boolean isOutOfOrder(DbMigrationModel migration) {
        if (migration == null || maxAppliedVersion == null) {
            return false;
        }
        String version = migration.getVersion();
        if (MigrationVersionComparator.isRepeatable(version)) {
            return false;
        }
        if (isApplied(version) || isFiltered(migration)) {
            return false;
        }
        if (effectiveBaseline != null
                && MigrationVersionComparator.compareVersions(version, effectiveBaseline) <= 0) {
            return false;
        }
        return MigrationVersionComparator.compareVersions(version, maxAppliedVersion) < 0;
    }

    /**
     * The out-of-order candidate versions in version order, one entry per version key. A
     * version is a candidate when any of its resolved migrations is (a duplicated version is
     * already a global problem, but the judgement and the execution path must agree on it).
     */
    public List<String> getOutOfOrderVersions() {
        Set<String> versions = new LinkedHashSet<>();
        for (DbMigrationModel migration : resolved) {
            if (isOutOfOrder(migration)) {
                versions.add(migration.getVersion());
            }
        }
        return new ArrayList<>(versions);
    }

    /**
     * The effective baseline: the highest version of a baseline history row and the
     * configured {@code nop.db.migration.baseline-version} lower bound.
     */
    public String getEffectiveBaseline() {
        return effectiveBaseline;
    }

    /** The highest applied versioned version (SUCCEEDED / MARKED_RAN, baseline and fake included). */
    public String getMaxAppliedVersion() {
        return maxAppliedVersion;
    }

    /** The highest resolved versioned version, or {@code null} when only repeatables are resolved. */
    public String getMaxResolvedVersion() {
        return maxResolvedVersion;
    }

    /**
     * The display state of a ledger row without a resolved migration (plan D4 priorities 5,
     * 8 and 9): an applied or residual row is {@code FUTURE} above every resolved version
     * and {@code MISSING} otherwise - with an empty resolved set every row is {@code FUTURE}
     * (F16); a PENDING orphan is {@code PENDING} and a ROLLED_BACK one keeps its token.
     * The full twelve-state derivation belongs to the info phase.
     */
    public String ledgerOnlyDisplayState(String version) {
        if (isResolved(version)) {
            return null;
        }
        NopDbMigrationHistory row = historyByVersion.get(version);
        if (row == null) {
            return null;
        }
        String state = row.getState();
        if (LedgerStates.PENDING.equals(state)) {
            return PENDING;
        }
        if (LedgerStates.ROLLED_BACK.equals(state)) {
            return ROLLED_BACK;
        }
        if (maxResolvedVersion == null
                || MigrationVersionComparator.compareVersions(version, maxResolvedVersion) > 0) {
            return FUTURE;
        }
        return MISSING;
    }
}

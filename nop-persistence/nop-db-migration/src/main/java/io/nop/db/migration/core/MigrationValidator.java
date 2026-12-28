/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.StringHelper;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.IMigrationRenderer;
import io.nop.db.migration.api.ISourceFingerprintProvider;
import io.nop.db.migration.api.MigrationFileFingerprint;
import io.nop.db.migration.api.Reversibility;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.LedgerTableInspection;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.RollbackDefinition;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNSUPPORTED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_NO_SQL_FOR_DIALECT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_RENAME_COLUMN_UNSUPPORTED_DIALECT;
import static io.nop.db.migration.core.MigrationProblemCode.BASELINE_MISMATCH;
import static io.nop.db.migration.core.MigrationProblemCode.CHECKSUM_MISMATCH;
import static io.nop.db.migration.core.MigrationProblemCode.CHECKSUM_UNKNOWN;
import static io.nop.db.migration.core.MigrationProblemCode.DIALECT_UNSUPPORTED;
import static io.nop.db.migration.core.MigrationProblemCode.DIRTY_MIGRATION;
import static io.nop.db.migration.core.MigrationProblemCode.DUPLICATE_VERSION;
import static io.nop.db.migration.core.MigrationProblemCode.EXISTING_SCHEMA_WITHOUT_LEDGER;
import static io.nop.db.migration.core.MigrationProblemCode.FAILED_MIGRATION;
import static io.nop.db.migration.core.MigrationProblemCode.LEDGER_SCHEMA_MISMATCH;
import static io.nop.db.migration.core.MigrationProblemCode.MISSING_MIGRATION;
import static io.nop.db.migration.core.MigrationProblemCode.OUT_OF_ORDER;
import static io.nop.db.migration.core.MigrationProblemCode.ROLLBACK_IMPOSSIBLE;
import static io.nop.db.migration.core.MigrationProblemCode.RUNNING_MIGRATION;
import static io.nop.db.migration.core.MigrationProblemCode.SOURCE_FINGERPRINT_MISMATCH;
import static io.nop.db.migration.core.MigrationProblemCode.UNSUPPORTED_CHECKSUM_VERSION;

/**
 * The single validate judge (plan D1/D2): it turns the read-only
 * {@link MigrationLedgerSnapshot} plus the effective configuration into the structured
 * problem list. The {@code validate} command reports it; the {@code migrate} precheck
 * (later phase) re-runs the same judge inside the command lock, so there is no second
 * classification.
 *
 * <p>The judge never writes: it reads through the snapshot and the renderer, and the repair
 * actions of every problem come from the single decision table
 * ({@link MigrationRepairActionClassifier}). It creates no table, writes no row and takes no
 * lock. Rendering is the dialect capability check: a change that can not be rendered for the
 * target dialect is a {@code DIALECT_UNSUPPORTED} problem, and no statement is executed.</p>
 *
 * <p>Every version may carry several problems. Their order is the declaration order of
 * {@link MigrationProblemCode}: the first problem of a version owns the primary repair
 * action, so display order and action priority are the same order.</p>
 */
public final class MigrationValidator {

    /**
     * The total order of version keys: the migration version order (repeatables last), with
     * the raw key as tie-break so two distinct keys of the same semantic version stay two
     * entries instead of collapsing into one set element.
     */
    static final Comparator<String> VERSION_KEY_ORDER = (left, right) -> {
        int compared = MigrationVersionComparator.compareVersions(left, right);
        return compared != 0 ? compared : left.compareTo(right);
    };

    /** The error codes that mean "this change can not be rendered for the dialect". */
    private static final Set<String> DIALECT_UNSUPPORTED_CODES = Set.of(
            ERR_DB_MIGRATION_DIALECT_UNSUPPORTED.getErrorCode(),
            ERR_DB_MIGRATION_NO_SQL_FOR_DIALECT.getErrorCode(),
            ERR_DB_MIGRATION_RENAME_COLUMN_UNSUPPORTED_DIALECT.getErrorCode());

    private final MigrationContext context;
    private final MigrationHandlerRegistry handlers;
    private final IMigrationRenderer renderer;
    private final MigrationLedgerSnapshot snapshot;
    private final MigrationOutOfOrderPolicy outOfOrderPolicy;
    private final MigrationRepairActionClassifier repairActions;

    public MigrationValidator(MigrationContext context, MigrationHandlerRegistry handlers,
                              IMigrationRenderer renderer, MigrationLedgerSnapshot snapshot,
                              MigrationOutOfOrderPolicy outOfOrderPolicy,
                              MigrationRecoveryGate recoveryGate) {
        this.context = Objects.requireNonNull(context, "context");
        this.handlers = Objects.requireNonNull(handlers, "handlers");
        this.renderer = Objects.requireNonNull(renderer, "renderer");
        this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
        this.outOfOrderPolicy = outOfOrderPolicy == null
                ? MigrationOutOfOrderPolicy.DEFAULT : outOfOrderPolicy;
        this.repairActions = new MigrationRepairActionClassifier(snapshot,
                Objects.requireNonNull(recoveryGate, "recoveryGate"), context);
    }

    /**
     * Runs the whole judgement. It never throws for a problem: problems are data. A ledger
     * read failure or an unknown ledger token is thrown by the snapshot / residue scanner
     * before this method runs.
     */
    public MigrationValidationResult validate() {
        ProblemCollector problems = new ProblemCollector(repairActions);
        validateLedger(problems);
        validateVersions(problems);
        validateOutOfOrder(problems);
        validateDialect(problems);
        validateSourceFingerprints(problems);
        return new MigrationValidationResult(snapshot.getQuerySpace(), problems.all(),
                outOfOrderPolicy);
    }

    // ------------------------------------------------------------------
    // ledger structure and existing schema
    // ------------------------------------------------------------------

    private void validateLedger(ProblemCollector problems) {
        List<String> details = new ArrayList<>();
        for (LedgerTableInspection inspection : snapshot.getLedgerInspections()) {
            if (inspection.isMismatch()) {
                details.add(inspection.getTableName() + " " + inspection.getActualSummary());
            }
        }
        if (snapshot.getUpgradeStage() != null && !snapshot.getUpgradeStage().isDone()) {
            details.add("upgradeStage=" + snapshot.getUpgradeStage());
        }
        if (!details.isEmpty()) {
            problems.add(LEDGER_SCHEMA_MISMATCH, null,
                    "the ledger must be compatible or upgraded explicitly: " + String.join("; ", details));
        }

        if (!snapshot.getHistory().isEmpty()) {
            return;
        }
        IJdbcTemplate jdbcTemplate = context.getJdbcTemplate();
        if (jdbcTemplate == null) {
            return;
        }
        // the same best-effort probe as the migrate takeover guard (plan D6): migrate
        // rejects the very database this WARN points at
        ExistingSchemaProbe probe = ExistingSchemaProbe.probe(jdbcTemplate,
                snapshot.getQuerySpace(), snapshot.getResolved());
        if (probe.hasExistingTables()) {
            problems.add(EXISTING_SCHEMA_WITHOUT_LEDGER, null,
                    "run baseline or pass --allow-existing before migrating: tables="
                            + probe.getExistingTables());
        }
    }

    // ------------------------------------------------------------------
    // per version: state, checksum, missing, duplicate, baseline, rollback
    // ------------------------------------------------------------------

    private void validateVersions(ProblemCollector problems) {
        Set<String> versions = new TreeSet<>(VERSION_KEY_ORDER);
        versions.addAll(snapshot.getHistory().stream().map(NopDbMigrationHistory::getVersion).toList());
        versions.addAll(snapshot.getResolved().stream().map(DbMigrationModel::getVersion).toList());

        String baselineVersion = snapshot.getEffectiveBaseline();
        for (String version : versions) {
            NopDbMigrationHistory history = snapshot.getHistory(version);
            List<DbMigrationModel> models = snapshot.getResolved(version);
            DbMigrationModel migration = models.isEmpty() ? null : models.get(0);
            boolean repeatable = MigrationVersionComparator.isRepeatable(version);
            boolean baseline = history != null && Boolean.TRUE.equals(history.getBaseline());

            if (history != null) {
                validateState(problems, version, history);
                validateChecksum(problems, version, history, migration, repeatable, baseline);
                validateMissing(problems, version, history, migration, baseline);
                validateBaselineMismatch(problems, version, history, baseline, baselineVersion);
            }
            if (models.size() > 1) {
                problems.add(DUPLICATE_VERSION, version,
                        "rename or remove the duplicated migration file: count=" + models.size());
            }
            if (history != null && migration != null && !baseline
                    && LedgerStates.isApplied(history.getState())) {
                validateRollbackPossible(problems, version, migration);
            }
        }
    }

    private void validateState(ProblemCollector problems, String version, NopDbMigrationHistory history) {
        String state = history.getState();
        String detail = "ledgerState=" + state + " attempt=" + history.getAttempt();
        if (LedgerStates.RUNNING.equals(state) || LedgerStates.ROLLING_BACK.equals(state)) {
            addResidue(problems, RUNNING_MIGRATION, version, detail);
        } else if (LedgerStates.DIRTY.equals(state)) {
            addResidue(problems, DIRTY_MIGRATION, version, detail);
        } else if (LedgerStates.FAILED.equals(state)) {
            addResidue(problems, FAILED_MIGRATION, version, detail);
        }
    }

    private void addResidue(ProblemCollector problems, MigrationProblemCode code, String version,
                            String detail) {
        problems.add(code, version, "use the repair command with one explicit action: " + detail);
    }

    private void validateChecksum(ProblemCollector problems, String version,
                                  NopDbMigrationHistory history, DbMigrationModel migration,
                                  boolean repeatable, boolean baseline) {
        if (baseline && StringHelper.isBlank(history.getChecksum())) {
            // a baseline row without checksum carries no checksum evidence at all
            return;
        }
        String checksumVersion = history.getChecksumVersion();
        if (MigrationChecksumAlgorithms.isLegacy(checksumVersion)) {
            problems.add(CHECKSUM_UNKNOWN, version,
                    "the checksum is kept for audit only and is never compared: checksumVersion="
                            + checksumVersion);
            return;
        }
        if (!MigrationChecksumAlgorithms.isRegistered(checksumVersion)) {
            problems.add(UNSUPPORTED_CHECKSUM_VERSION, version,
                    "restore a supported checksum version or rewrite the ledger explicitly: "
                            + "checksumVersion=" + checksumVersion);
            return;
        }
        if (!LedgerStates.isApplied(history.getState()) || baseline
                || LedgerStates.MARKED_RAN.equals(history.getState())
                || repeatable || migration == null) {
            // a repeatable checksum change is a rerun signal, a MARKED_RAN / baseline row
            // was never executed and a missing model is reported as MISSING_MIGRATION
            return;
        }
        String recomputed = MigrationChecksumAlgorithms.checksum(checksumVersion, migration);
        if (!Objects.equals(history.getChecksum(), recomputed)) {
            problems.add(CHECKSUM_MISMATCH, version,
                    "restore the migration file or run repair --align-checksum --confirm: stored="
                            + history.getChecksum() + " recomputed=" + recomputed
                            + " checksumVersion=" + checksumVersion);
        }
    }

    private void validateMissing(ProblemCollector problems, String version,
                                 NopDbMigrationHistory history, DbMigrationModel migration,
                                 boolean baseline) {
        if (migration != null || baseline || isOrphanExempt(history.getState())) {
            return;
        }
        String display = snapshot.ledgerOnlyDisplayState(version);
        problems.add(MISSING_MIGRATION, version,
                "restore the migration file or repair the ledger explicitly: ledgerState="
                        + history.getState() + " display=" + display);
    }

    /**
     * The ledger row has no migration file but is not reported as missing: a PENDING row
     * was never applied and a ROLLED_BACK row is historical (lead adjudication F12).
     */
    private static boolean isOrphanExempt(String state) {
        return LedgerStates.PENDING.equals(state) || LedgerStates.ROLLED_BACK.equals(state);
    }

    private void validateBaselineMismatch(ProblemCollector problems, String version,
                                          NopDbMigrationHistory history, boolean baseline,
                                          String baselineVersion) {
        if (baselineVersion == null || baseline || !LedgerStates.isApplied(history.getState())) {
            return;
        }
        if (MigrationVersionComparator.compareVersions(version, baselineVersion) < 0) {
            problems.add(BASELINE_MISMATCH, version,
                    "raise the baseline or repair the ledger explicitly: baseline="
                            + baselineVersion + " ledgerState=" + history.getState());
        }
    }

    private void validateRollbackPossible(ProblemCollector problems, String version,
                                          DbMigrationModel migration) {
        RollbackDefinition rollback = migration.getRollback();
        List<DbChangeModel> explicit = rollback == null ? null : rollback.getChanges();
        List<String> impossible = new ArrayList<>();
        if (rollback != null && Boolean.TRUE.equals(rollback.isImpossible())) {
            impossible.add("rollback/impossible=true");
        }
        if (migration.getChangeset() != null) {
            for (int i = 0; i < migration.getChangeset().size(); i++) {
                DbChangeModel change = migration.getChangeset().get(i);
                if (handlers.get(change.getType()) == null) {
                    continue;
                }
                boolean loadDataWithoutKey = change instanceof io.nop.db.migration.model.LoadDataChange
                        && StringHelper.isBlank(((io.nop.db.migration.model.LoadDataChange) change).getDeleteKey());
                if (!loadDataWithoutKey
                        && handlers.get(change.getType()).getDeclarations().getReversibility()
                        != Reversibility.IMPOSSIBLE) {
                    continue;
                }
                if (explicit != null && i < explicit.size()) {
                    // the explicit rollback changeset covers this position
                    continue;
                }
                impossible.add(change.getId() + "(" + change.getType() + ")");
            }
        }
        if (!impossible.isEmpty()) {
            problems.add(ROLLBACK_IMPOSSIBLE, version,
                    "add an explicit <rollback> changeset or keep the migration: changes="
                            + impossible);
        }
    }

    /**
     * v3: for every applied version whose change declares an external source file, compare
     * the fingerprint stored in the change row's beforeImage evidence (F17) with the
     * current file. A changed, missing or unreadable source file is a typed problem: it is
     * never silently ignored. The judge never throws for a problem.
     */
    private void validateSourceFingerprints(ProblemCollector problems) {
        MigrationLedgerStore store = new MigrationLedgerStore(context.getJdbcTemplate(),
                snapshot.getQuerySpace());
        for (DbMigrationModel migration : snapshot.getResolved()) {
            String version = migration.getVersion();
            NopDbMigrationHistory history = snapshot.getHistory(version);
            if (history == null || !LedgerStates.isApplied(history.getState())
                    || Boolean.TRUE.equals(history.getBaseline())) {
                continue;
            }
            Integer applyAttempt = history.getApplyAttempt() != null
                    ? history.getApplyAttempt() : history.getAttempt();
            if (applyAttempt == null || migration.getChangeset() == null) {
                continue;
            }
            for (DbChangeModel change : migration.getChangeset()) {
                IMigrationChangeHandler handler = handlers.get(change.getType());
                if (!(handler instanceof ISourceFingerprintProvider)) {
                    continue;
                }
                ISourceFingerprintProvider provider = (ISourceFingerprintProvider) handler;
                String detail = "changeId=" + change.getId();
                try {
                    String content = store.loadBeforeImageContent(version, applyAttempt, change.getId());
                    MigrationFileFingerprint recorded = MigrationSourceEvidence.fingerprintOf(content);
                    if (recorded == null) {
                        problems.add(SOURCE_FINGERPRINT_MISMATCH, version, detail
                                + " no source fingerprint evidence is recorded in the ledger");
                        continue;
                    }
                    String recordedPath = MigrationSourceEvidence.resourcePathOf(content);
                    String currentPath = provider.currentResourcePath(change, context);
                    MigrationFileFingerprint current = provider.currentFingerprint(change, context);
                    if (!recorded.equals(current) || !Objects.equals(recordedPath, currentPath)) {
                        problems.add(SOURCE_FINGERPRINT_MISMATCH, version, detail
                                + " restore the source file or keep the migration: recordedChecksum="
                                + recorded.getChecksum() + " currentChecksum=" + current.getChecksum()
                                + " recordedRows=" + recorded.getRowCount() + " currentRows="
                                + current.getRowCount() + " recordedPath=" + recordedPath
                                + " currentPath=" + currentPath);
                    }
                } catch (RuntimeException e) {
                    String errorCode = e instanceof NopException
                            ? ((NopException) e).getErrorCode() : e.getClass().getName();
                    problems.add(SOURCE_FINGERPRINT_MISMATCH, version, detail
                            + " the source file or its fingerprint evidence can not be read: "
                            + errorCode + " detail=" + MigrationEngine.errorMessage(e));
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // out-of-order and dialect capability
    // ------------------------------------------------------------------

    private void validateOutOfOrder(ProblemCollector problems) {
        String maxApplied = snapshot.getMaxAppliedVersion();
        if (maxApplied == null) {
            return;
        }
        // the snapshot owns the criterion (applied / filtered / baseline / repeatable
        // exemptions); this judge only turns a candidate into a problem with the
        // policy-dependent severity
        for (String version : snapshot.getOutOfOrderVersions()) {
            problems.addSeverity(OUT_OF_ORDER,
                    outOfOrderPolicy.isFail()
                            ? MigrationProblem.Severity.ERROR : MigrationProblem.Severity.WARN,
                    version,
                    "maxApplied=" + maxApplied + " policy=" + outOfOrderPolicy.getToken());
        }
    }

    private void validateDialect(ProblemCollector problems) {
        Map<String, List<String>> unsupported = new LinkedHashMap<>();
        Set<String> seen = new TreeSet<>(VERSION_KEY_ORDER);
        for (DbMigrationModel migration : snapshot.getResolved()) {
            String version = migration.getVersion();
            if (!seen.add(version) || migration.getChangeset() == null) {
                continue;
            }
            for (int i = 0; i < migration.getChangeset().size(); i++) {
                DbChangeModel change = migration.getChangeset().get(i);
                try {
                    renderer.render(change, version, i);
                } catch (NopException e) {
                    if (!isDialectUnsupported(e)) {
                        throw e;
                    }
                    unsupported.computeIfAbsent(version, key -> new ArrayList<>())
                            .add(change.getId() + "(" + change.getType() + "): " + e.getMessage());
                }
            }
        }
        for (Map.Entry<String, List<String>> entry : unsupported.entrySet()) {
            problems.add(DIALECT_UNSUPPORTED, entry.getKey(),
                    "change the dialect or the migration: changes=" + entry.getValue());
        }
    }

    private static boolean isDialectUnsupported(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof NopException
                    && DIALECT_UNSUPPORTED_CODES.contains(((NopException) current).getErrorCode())) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    // ------------------------------------------------------------------
    // collector: at most one problem per (version, code)
    // ------------------------------------------------------------------

    /**
     * Collects the problems and enforces the invariant that a (version, code) pair has
     * exactly one entry: a second one would be a judge bug, never a silent overwrite.
     */
    private static final class ProblemCollector {
        private final Map<String, MigrationProblem> problems = new LinkedHashMap<>();
        private final MigrationRepairActionClassifier repairActions;

        ProblemCollector(MigrationRepairActionClassifier repairActions) {
            this.repairActions = repairActions;
        }

        void add(MigrationProblemCode code, String version, String detail) {
            addSeverity(code, code.severityFor(MigrationOutOfOrderPolicy.DEFAULT), version, detail);
        }

        void addSeverity(MigrationProblemCode code, MigrationProblem.Severity severity,
                         String version, String detail) {
            String key = (version == null ? "" : version) + '|' + code.name();
            if (problems.containsKey(key)) {
                throw new IllegalStateException("the judge produced two problems for one "
                        + "(version, code): " + key);
            }
            // the single decision table (D8) owns the actions of every problem; the judge
            // never builds an action list of its own
            problems.put(key, new MigrationProblem(code, severity, version, code.getMessage(),
                    detail, code.getSource(), repairActions.actions(code, version)));
        }

        List<MigrationProblem> all() {
            return new ArrayList<>(problems.values());
        }
    }
}

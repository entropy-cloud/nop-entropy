package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.StringHelper;
import io.nop.db.migration.RunOnChange;
import io.nop.db.migration.api.GuardEvaluationContext;
import io.nop.db.migration.api.GuardKind;
import io.nop.db.migration.api.GuardOutcome;
import io.nop.db.migration.api.IBeforeImageProvider;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerResidue;
import io.nop.db.migration.ledger.MigrationLedgerResidueScanner;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static io.nop.db.migration.DbMigrationErrors.ARG_ATTEMPT;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_REPAIR_OPTIONS;
import static io.nop.db.migration.DbMigrationErrors.ARG_STATE;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static io.nop.db.migration.core.RepairOption.Availability.AVAILABLE;
import static io.nop.db.migration.core.RepairOption.Availability.NEEDS_EXTERNAL_EVIDENCE;
import static io.nop.db.migration.core.RepairOption.Availability.REQUIRES_CONFIRMATION;
import static io.nop.db.migration.core.RepairOption.Availability.UNAVAILABLE;
import static io.nop.db.migration.core.RepairOption.Kind.ALIGN_CHECKSUM;
import static io.nop.db.migration.core.RepairOption.Kind.COMPENSATE;
import static io.nop.db.migration.core.RepairOption.Kind.MARK_APPLIED;
import static io.nop.db.migration.core.RepairOption.Kind.REMOVE_FAILED;
import static io.nop.db.migration.core.RepairOption.Kind.RESUME;
import static io.nop.db.migration.core.RepairOption.Stage.LEDGER;
import static io.nop.db.migration.core.RepairOption.Stage.MODEL;

/**
 * The recovery gate of a writing command (plan Phase 1, design 04 §五, D1/D5).
 *
 * <p>It runs inside the whole-command lock, after the ledger bootstrap/upgrade gate and
 * before any migration file is planned or executed:</p>
 *
 * <ol>
     *   <li>{@link #scan()} reads the ledger residue (read-only) and generates the
     *       <b>ledger-derivable</b> repair options. An unknown state token is rejected by the
     *       scanner with a typed {@code LEDGER_INCONSISTENT} (nothing can be written for a
     *       token the state machine does not know); a shape problem of a <b>known</b> state is
     *       left in the residue and classified by the decision table as {@code R1}, which the
     *       recovery execution turns into a conditional {@code DIRTY} write.</li>
 *   <li>{@link #enrich(MigrationRecoveryScan, List, MigrationContext)} refines them with
 *       model/handler/live-guard evidence. It is still read-only: no ledger write and no
 *       business statement.</li>
 *   <li>{@link #blockingError(MigrationRecoveryScan)} builds the typed blocking error that
 *       carries the residual row identity and the final options.</li>
 * </ol>
 *
 * <p>The gate itself performs no repair action: it classifies and blocks. Repair actions are
 * executed only through the explicit {@code repair} command entry, which consumes the options
 * generated here. The {@code DIRTY} gate is global: it is checked
 * before the per-version loop, so an earlier pending migration can not execute while a later
 * version is dirty.</p>
 */
public class MigrationRecoveryGate {

    private final MigrationLedgerStore store;
    private final MigrationHandlerRegistry handlers;
    private IBeforeImageProvider beforeImageProvider;

    public MigrationRecoveryGate(MigrationLedgerStore store, MigrationHandlerRegistry handlers) {
        this.store = store;
        this.handlers = handlers;
    }

    /**
     * The before-image provider of the command session. It is read-only evidence for the
     * option refinement; the gate still assumes no destructive permission.
     */
    void setBeforeImageProvider(IBeforeImageProvider beforeImageProvider) {
        this.beforeImageProvider = beforeImageProvider;
    }

    /**
     * Stage 1: read the residual rows and generate the ledger-derivable repair options.
     * Read-only: it creates no table and writes no ledger row.
     */
    public MigrationRecoveryScan scan() {
        MigrationRecoveryScan scan = new MigrationRecoveryScan(
                new MigrationLedgerResidueScanner(store).scan());
        for (MigrationLedgerResidue residue : scan.getResidues()) {
            scan.setOptions(residue.getVersion(), ledgerOptions(residue));
        }
        return scan;
    }

    /**
     * Stage 2: refine the options with the migration model, handler declarations and live
     * guard results. A failure of this read-only enrichment is recorded on the scan and never
     * changes the blocking conclusion (plan F2).
     */
    public void enrich(MigrationRecoveryScan scan, List<DbMigrationModel> migrations,
                       MigrationContext context) {
        Map<String, DbMigrationModel> byVersion = new LinkedHashMap<>();
        if (migrations != null) {
            for (DbMigrationModel migration : migrations) {
                byVersion.put(migration.getVersion(), migration);
            }
        }
        for (MigrationLedgerResidue residue : scan.getResidues()) {
            RepairOptions options = scan.getOptions(residue.getVersion());
            try {
                enrichOptions(residue, byVersion.get(residue.getVersion()), options, context);
            } catch (RuntimeException enrichmentFailure) {
                options.put(new RepairOption(RESUME, NEEDS_EXTERNAL_EVIDENCE, MODEL,
                        "the model/guard enrichment failed: " + MigrationEngine.errorMessage(enrichmentFailure)));
                scan.recordEnrichmentFailure(enrichmentFailure);
            }
        }
        classifyResidues(scan, byVersion, context);
    }

    /**
     * Runs the decision table for every residue (read-only). It stores the unique decision
     * on the scan so it can be reported and reused; it performs no repair action.
     *
     * <p>The live guard is evaluated in its own pass: a database / permission / IO error of
     * the guard is propagated unchanged (D7) instead of being recorded as an enrichment
     * failure, because an unknown guard result must never be turned into {@code DIRTY} (or
     * into a resume) by this phase.</p>
     */
    private void classifyResidues(MigrationRecoveryScan scan, Map<String, DbMigrationModel> byVersion,
                                  MigrationContext context) {
        Map<String, GuardOutcome> guardOutcomes = new LinkedHashMap<>();
        for (MigrationLedgerResidue residue : scan.getResidues()) {
            guardOutcomes.put(residue.getVersion(),
                    evaluateGuardForResidue(residue, byVersion.get(residue.getVersion()), context));
        }
        for (MigrationLedgerResidue residue : scan.getResidues()) {
            DbMigrationModel migration = byVersion.get(residue.getVersion());
            GuardOutcome guard = guardOutcomes.get(residue.getVersion());
            try {
                MigrationRecoveryDecision decision = MigrationRecoveryClassifier.classify(
                        residue, migration, handlers,
                        (change, handler) -> guard,
                        ddlTransactionSupported(context),
                        matchesCommandFilters(context, migration),
                        currentChecksum(residue, migration));
                scan.setDecision(residue.getVersion(), decision);
                if (decision.getRule() == MigrationRecoveryDecision.Rule.R14A) {
                    // the rollback is provably complete: no repair is needed and no
                    // option may suggest one (the finalize itself belongs to the
                    // recovery execution phase)
                    RepairOptions options = scan.getOptions(residue.getVersion());
                    if (options != null) {
                        options.clear();
                    }
                }
            } catch (RuntimeException classificationFailure) {
                scan.recordEnrichmentFailure(classificationFailure);
            }
        }
    }

    /**
     * Evaluates the live guard of the single RUNNING change of an APPLY attempt, only when
     * the row identity is consistent with the model. It returns {@code null} when there is
     * nothing to evaluate; database / permission / IO errors propagate unchanged.
     */
    private GuardOutcome evaluateGuardForResidue(MigrationLedgerResidue residue,
                                                 DbMigrationModel migration,
                                                 MigrationContext context) {
        if (migration == null || context == null || context.getJdbcTemplate() == null) {
            return null;
        }
        if (LedgerRunKind.ROLLBACK.name().equals(residue.getAttemptKind())) {
            return null;
        }
        List<NopDbMigrationChange> running = residue.getRunningChanges();
        if (running.size() != 1) {
            return null;
        }
        NopDbMigrationChange row = running.get(0);
        List<DbChangeModel> changeset = migration.getChangeset() == null
                ? Collections.emptyList() : migration.getChangeset();
        Integer order = row.getChangeOrder();
        if (order == null || order < 0 || order >= changeset.size()) {
            return null;
        }
        DbChangeModel change = changeset.get(order);
        if (!Objects.equals(row.getChangeId(), change.getId())
                || !Objects.equals(row.getChangeType(), change.getType())) {
            return null;
        }
        IMigrationChangeHandler handler = handlers.get(row.getChangeType());
        if (handler == null || handler.getDeclarations().getGuardKind() == GuardKind.NONE) {
            return null;
        }
        return MigrationGuardEvaluator.evaluate(handler, change,
                new GuardEvaluationContext(context.getJdbcTemplate(), context.getQuerySpace(),
                        residue.getVersion(), row.getChangeId(), row.getChangeType()));
    }

    private static boolean ddlTransactionSupported(MigrationContext context) {
        return context != null && context.getDialect() != null
                && context.getDialect().isSupportDdlTransaction();
    }

    /**
     * The same plan filter as {@code MigrationEngine} (ignore / runOn=NEVER / contexts /
     * labels). A filtered migration can still get a ledger-only decision, but recovery must
     * never execute it.
     */
    static boolean matchesCommandFilters(MigrationContext context, DbMigrationModel migration) {
        if (migration == null) {
            return true;
        }
        if (migration.isIgnore() || migration.getRunOn() == RunOnChange.NEVER) {
            return false;
        }
        if (context == null) {
            return true;
        }
        if (!context.matchesContext(migration.getContexts())) {
            return false;
        }
        List<String> contextLabels = context.getLabels();
        if (contextLabels == null || contextLabels.isEmpty()
                || StringHelper.isBlank(migration.getLabels())) {
            return true;
        }
        return ContextExpression.parse(migration.getLabels())
                .matches(new HashSet<>(contextLabels));
    }

    private static String currentChecksum(MigrationLedgerResidue residue, DbMigrationModel migration) {
        if (migration == null) {
            return null;
        }
        String checksumVersion = residue.getHistory().getChecksumVersion();
        if (!MigrationChecksumAlgorithms.isRegistered(checksumVersion)) {
            return null;
        }
        return MigrationChecksumAlgorithms.checksum(checksumVersion, migration);
    }

    /**
     * The typed blocking error of a residual scan. It carries the first residual row's
     * version / attempt / state / change identity and the generated repair options; it is not
     * a generic concurrent-modification error and it is not governed by
     * {@code failOnError} / {@code failFast}.
     */
    public NopException blockingError(MigrationRecoveryScan scan) {
        MigrationLedgerResidue residue = scan.getFirstResidue();
        if (residue == null) {
            throw new IllegalStateException("blockingError requires at least one residual ledger row");
        }
        RepairOptions options = scan.getOptions(residue.getVersion());
        NopDbMigrationChange change = firstRelevantChange(residue);

        StringBuilder detail = new StringBuilder(
                "the ledger row blocks execution until an explicit repair");
        if (scan.getScanFailure() != null) {
            detail.append("; the read-only change scan failed: ")
                    .append(MigrationEngine.errorMessage(scan.getScanFailure()));
        }
        if (!scan.getEnrichmentFailures().isEmpty()) {
            detail.append("; the model/guard enrichment failed: ")
                    .append(MigrationEngine.errorMessage(scan.getEnrichmentFailures().get(0)));
        }
        if (scan.getResidues().size() > 1) {
            detail.append("; ").append(scan.getResidues().size() - 1)
                    .append(" further residue(s) are not processed");
        }
        MigrationRecoveryDecision decision = scan.getDecision(residue.getVersion());
        if (decision != null) {
            detail.append("; decision=").append(decision.getRule())
                    .append('/').append(decision.getVerdict())
                    .append(": ").append(decision.getDetail());
        }

        NopException error = new NopException(ERR_DB_MIGRATION_MIGRATION_DIRTY)
                .param(ARG_VERSION, residue.getVersion())
                .param(ARG_ATTEMPT, residue.getAttempt())
                .param(ARG_STATE, residue.getState())
                .param(ARG_CHANGE_ID, change == null ? "<none>" : change.getChangeId())
                .param(ARG_CHANGE_TYPE, change == null ? "<none>" : change.getChangeType())
                .param(ARG_DETAIL, detail.toString())
                .param(ARG_REPAIR_OPTIONS, options == null ? "" : options.toParam());
        if (scan.getScanFailure() != null) {
            error.addSuppressed(scan.getScanFailure());
        }
        for (RuntimeException enrichmentFailure : scan.getEnrichmentFailures()) {
            error.addSuppressed(enrichmentFailure);
        }
        return error;
    }

    // ------------------------------------------------------------------
    // stage 1: shape rules and ledger-only options
    // ------------------------------------------------------------------

    /**
     * The ledger-derivable repair options of one residue (stage 1). Model-dependent
     * availability is deliberately left at {@code NEEDS_EXTERNAL_EVIDENCE}; stage 2 refines it.
     */
    public RepairOptions ledgerOptions(MigrationLedgerResidue residue) {
        RepairOptions options = new RepairOptions();
        boolean rollback = residue.isRollbackResidue();
        int successPrefix = residue.getSuccessPrefixCount();
        boolean running = residue.hasRunningChange();

        if (rollback) {
            options.put(new RepairOption(RESUME, UNAVAILABLE, LEDGER,
                    "a rollback run is in progress: continuing the inverse operations is not a resume"));
        } else {
            options.put(new RepairOption(RESUME, NEEDS_EXTERNAL_EVIDENCE, LEDGER,
                    "the migration model and live guard evidence are required before a resume can be offered"));
        }

        if (successPrefix == 0) {
            options.put(new RepairOption(COMPENSATE, UNAVAILABLE, LEDGER,
                    "there is no successful prefix to compensate"));
        } else {
            options.put(new RepairOption(COMPENSATE, NEEDS_EXTERNAL_EVIDENCE, LEDGER,
                    "the successful prefix needs an inverse source and before-image evidence "
                            + "before a compensation can be offered"));
        }

        if (residue.hasAnyRowInState(LedgerStates.COMPENSATED, LedgerStates.COMPENSATION_FAILED)
                || hasUnfinishedInverseRow(residue)) {
            options.put(new RepairOption(MARK_APPLIED, UNAVAILABLE, LEDGER,
                    "the ledger contains a compensated forward row or an unfinished inverse row"));
        } else {
            options.put(new RepairOption(MARK_APPLIED, REQUIRES_CONFIRMATION, LEDGER,
                    "the operator must confirm that the database already has the target effect"));
        }

        if (successPrefix > 0 || running || hasExecutedRow(residue)) {
            options.put(new RepairOption(REMOVE_FAILED, UNAVAILABLE, LEDGER,
                    "executed or possibly executed changes exist; removing the rows would lose the evidence"));
        } else {
            options.put(new RepairOption(REMOVE_FAILED, REQUIRES_CONFIRMATION, LEDGER,
                    "confirm that the database was not affected before removing the rows"));
        }
        return options;
    }

    private static boolean hasExecutedRow(MigrationLedgerResidue residue) {
        return residue.hasAnyRowInState(LedgerStates.SUCCEEDED, LedgerStates.ALREADY_SATISFIED,
                LedgerStates.COMPENSATED, LedgerStates.COMPENSATION_FAILED);
    }

    /**
     * Whether any inverse row of the version is not successfully finished. A failed or
     * interrupted compensation is not a completed rollback, so "mark applied" would
     * contradict the ledger.
     */
    private static boolean hasUnfinishedInverseRow(MigrationLedgerResidue residue) {
        List<NopDbMigrationChange> all = new ArrayList<>(residue.getAttemptChanges());
        all.addAll(residue.getOtherAttemptChanges());
        for (NopDbMigrationChange row : all) {
            if (LedgerRunKind.ROLLBACK.name().equals(row.getRunKind())
                    && !LedgerStates.SUCCEEDED.equals(row.getState())) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------
    // stage 2: model / handler / guard dependent refinement
    // ------------------------------------------------------------------

    /**
     * Refines one residue's options with model evidence. It never promotes an option by
     * guess: the only {@code AVAILABLE} outcomes are "the RUNNING change is guard-proven
     * satisfied and no later change was started" and "every model change has a successful
     * row". The remaining rows are decided by MigrationRecoveryClassifier.
     */
    public void enrichOptions(MigrationLedgerResidue residue, DbMigrationModel migration,
                              RepairOptions options, MigrationContext context) {
        if (migration == null) {
            options.put(new RepairOption(RESUME, UNAVAILABLE, MODEL,
                    "no migration model is available for version " + residue.getVersion()));
            options.put(new RepairOption(COMPENSATE, NEEDS_EXTERNAL_EVIDENCE, MODEL,
                    "the migration model is needed to inspect the inverse operations"));
            return;
        }
        if (residue.isRollbackResidue()) {
            options.put(new RepairOption(RESUME, UNAVAILABLE, MODEL,
                    "a rollback run has its own inverse ordering; a resume is not offered"));
            refineCompensateRollbackResidue(residue, options);
            return;
        }

        List<DbChangeModel> modelChanges = migration.getChangeset() == null
                ? Collections.emptyList() : migration.getChangeset();
        String identityProblem = checkChangeIdentity(residue, modelChanges);
        if (identityProblem != null) {
            options.put(new RepairOption(RESUME, UNAVAILABLE, MODEL, identityProblem));
        } else {
            refineResume(residue, modelChanges, options, context);
        }
        refineAlignChecksum(residue, migration, options);
        refineCompensate(residue, migration, options, context);
    }

    /**
     * Generates the {@code ALIGN_CHECKSUM} option only when every precondition of plan D13
     * holds: an existing history row in a repairable state, a model, a registered (non-legacy)
     * stored checksum version, no RUNNING change row, a versioned migration and a stored
     * checksum that really differs from the model checksum. Otherwise the option is not
     * produced at all: "nothing to align" is not an option the operator can select.
     */
    private void refineAlignChecksum(MigrationLedgerResidue residue, DbMigrationModel migration,
                                     RepairOptions options) {
        NopDbMigrationHistory history = residue.getHistory();
        String state = history.getState();
        if (!LedgerStates.SUCCEEDED.equals(state) && !LedgerStates.FAILED.equals(state)
                && !LedgerStates.DIRTY.equals(state) && !LedgerStates.MARKED_RAN.equals(state)) {
            return;
        }
        if (MigrationVersionComparator.isRepeatable(history.getVersion())) {
            return;
        }
        if (!MigrationChecksumAlgorithms.isRegistered(history.getChecksumVersion())) {
            return;
        }
        if (residue.hasRunningChange() || !residue.getForeignAttemptRunningChanges().isEmpty()) {
            return;
        }
        String checksum;
        try {
            checksum = MigrationChecksumAlgorithms.checksum(history.getChecksumVersion(), migration);
        } catch (RuntimeException notProjectable) {
            return;
        }
        if (Objects.equals(history.getChecksum(), checksum)) {
            return;
        }
        options.put(new RepairOption(ALIGN_CHECKSUM, REQUIRES_CONFIRMATION, MODEL,
                "the stored checksum differs from the model checksum computed with the stored "
                        + "version " + history.getChecksumVersion() + "; aligning it keeps the version "
                        + "and needs an explicit confirmation"));
    }

    private static String checkChangeIdentity(MigrationLedgerResidue residue,
                                              List<DbChangeModel> modelChanges) {
        int lastOrder = -1;
        for (NopDbMigrationChange row : residue.getAttemptChanges()) {
            int order = row.getChangeOrder();
            if (order >= modelChanges.size()) {
                return "change row " + row.getChangeId() + " has position " + order
                        + " but the model has only " + modelChanges.size() + " change(s)";
            }
            if (order <= lastOrder) {
                return "change rows are duplicated or out of order at position " + order;
            }
            lastOrder = order;
            DbChangeModel modelChange = modelChanges.get(order);
            if (!Objects.equals(row.getChangeId(), modelChange.getId())) {
                return "change at position " + order + " is " + row.getChangeId()
                        + " in the ledger but " + modelChange.getId() + " in the model";
            }
            if (!Objects.equals(row.getChangeType(), modelChange.getType())) {
                return "change " + row.getChangeId() + " is " + row.getChangeType()
                        + " in the ledger but " + modelChange.getType() + " in the model";
            }
        }
        return null;
    }

    private void refineResume(MigrationLedgerResidue residue, List<DbChangeModel> modelChanges,
                              RepairOptions options, MigrationContext context) {
        String version = residue.getVersion();
        List<NopDbMigrationChange> running = residue.getRunningChanges();
        if (running.size() > 1) {
            options.put(new RepairOption(RESUME, UNAVAILABLE, MODEL,
                    "more than one RUNNING change row belongs to the attempt"));
            return;
        }
        if (running.isEmpty()) {
            boolean allSucceeded = residue.getAttemptChanges().size() == modelChanges.size()
                    && residue.getSuccessPrefixCount() == modelChanges.size();
            if (allSucceeded) {
                options.put(new RepairOption(RESUME, AVAILABLE, MODEL,
                        "every model change has a successful ledger row; only the history terminal state is missing"));
            } else {
                options.put(new RepairOption(RESUME, NEEDS_EXTERNAL_EVIDENCE, MODEL,
                        "no RUNNING row exists; unstarted changes remain and are not classified in this phase"));
            }
            return;
        }

        NopDbMigrationChange row = running.get(0);
        int order = row.getChangeOrder();
        DbChangeModel change = modelChanges.get(order);
        IMigrationChangeHandler handler = handlers == null ? null : handlers.get(row.getChangeType());
        if (handler == null) {
            options.put(new RepairOption(RESUME, UNAVAILABLE, MODEL,
                    "no handler is registered for change type " + row.getChangeType()));
            return;
        }
        if (handler.getDeclarations().getGuardKind() == GuardKind.NONE) {
            options.put(new RepairOption(RESUME, UNAVAILABLE, MODEL,
                    "change " + row.getChangeId() + " declares no guard: "
                            + "there is no evidence that its effect was reached"));
            return;
        }
        if (context == null || context.getJdbcTemplate() == null) {
            options.put(new RepairOption(RESUME, NEEDS_EXTERNAL_EVIDENCE, MODEL,
                    "no JDBC context is available to evaluate the guard"));
            return;
        }

        GuardOutcome outcome = MigrationGuardEvaluator.evaluate(handler, change,
                new GuardEvaluationContext(context.getJdbcTemplate(), context.getQuerySpace(),
                        version, row.getChangeId(), row.getChangeType()));
        switch (outcome.getResult()) {
            case SATISFIED:
                if (residue.getSuccessPrefixCount() == order
                        && residue.getAttemptChanges().size() == order + 1) {
                    options.put(new RepairOption(RESUME, AVAILABLE, MODEL,
                            "the RUNNING change is guard-proven satisfied and no later change was started"));
                } else {
                    options.put(new RepairOption(RESUME, NEEDS_EXTERNAL_EVIDENCE, MODEL,
                            "the RUNNING change is guard-proven satisfied, but the remaining changes are "
                                    + "not classified in this phase"));
                }
                break;
            case UNSATISFIED:
                options.put(new RepairOption(RESUME, UNAVAILABLE, MODEL,
                        "the guard reports that the effect is not reached; automatic retry is not part of this phase"));
                break;
            case CONFLICT:
                options.put(new RepairOption(RESUME, UNAVAILABLE, MODEL,
                        "the guard reports CONFLICT: expected " + outcome.getExpected()
                                + ", actual " + outcome.getActual()));
                break;
            case UNKNOWN:
            default:
                options.put(new RepairOption(RESUME, UNAVAILABLE, MODEL,
                        "the guard can not decide whether the effect was reached: " + outcome.getActual()));
                break;
        }
    }

    private void refineCompensateRollbackResidue(MigrationLedgerResidue residue,
                                                 RepairOptions options) {
        if (residue.getSuccessPrefixCount() == 0) {
            // the ledger stage already reports UNAVAILABLE: no successful prefix
            return;
        }
        boolean forwardSuccess = false;
        for (NopDbMigrationChange row : residue.getOtherAttemptChanges()) {
            if (LedgerRunKind.APPLY.name().equals(row.getRunKind())
                    && MigrationLedgerResidue.isSuccess(row.getState())) {
                forwardSuccess = true;
                break;
            }
        }
        if (!forwardSuccess) {
            options.put(new RepairOption(COMPENSATE, UNAVAILABLE, MODEL,
                    "there is no successful forward prefix to compensate"));
        } else {
            options.put(new RepairOption(COMPENSATE, NEEDS_EXTERNAL_EVIDENCE, MODEL,
                    "the forward prefix exists, but before-image evidence is not available "
                            + "for the inverse operations"));
        }
    }

    /**
     * Derives the {@code COMPENSATE} availability from the same per-change rules the repair
     * entry uses (plan D4). The gate is read-only and conservative: no destructive permission
     * and no before-image provider are assumed, so a LOSSY inverse is
     * {@code REQUIRES_CONFIRMATION} and a CONDITIONAL one is {@code NEEDS_EXTERNAL_EVIDENCE}.
     */
    private void refineCompensate(MigrationLedgerResidue residue, DbMigrationModel migration,
                                  RepairOptions options, MigrationContext context) {
        if (residue.getSuccessPrefixCount() == 0) {
            // the ledger stage already reports UNAVAILABLE: no successful prefix
            return;
        }
        if (!LedgerStates.DIRTY.equals(residue.getState())) {
            options.put(new RepairOption(COMPENSATE, UNAVAILABLE, MODEL,
                    "compensation is a repair action of a DIRTY apply attempt: the history state is "
                            + residue.getState()));
            return;
        }
        int attempt = residue.getAttempt() == null ? 0 : residue.getAttempt();
        CompensationRequest request = CompensationRequest.forRepair(migration, residue, attempt,
                false, beforeImageProvider);
        CompensabilityReport report = CompensabilityEvaluator.evaluate(request, handlers,
                (change, order) -> evaluateCompensateGuard(residue, change, context));

        RepairOption.Availability availability;
        if (report.isCompensable()) {
            availability = AVAILABLE;
        } else if (report.onlyDestructivePermissionMissing()) {
            availability = REQUIRES_CONFIRMATION;
        } else if (report.onlyEvidenceGaps()) {
            availability = NEEDS_EXTERNAL_EVIDENCE;
        } else {
            availability = UNAVAILABLE;
        }
        options.put(new RepairOption(COMPENSATE, availability, MODEL, report.summary()));
    }

    private GuardOutcome evaluateCompensateGuard(MigrationLedgerResidue residue,
                                                 DbChangeModel change,
                                                 MigrationContext context) {
        if (context == null || context.getJdbcTemplate() == null) {
            return null;
        }
        IMigrationChangeHandler handler = handlers == null ? null : handlers.get(change.getType());
        if (handler == null || handler.getDeclarations().getGuardKind() == GuardKind.NONE) {
            return null;
        }
        return MigrationGuardEvaluator.evaluate(handler, change,
                new GuardEvaluationContext(context.getJdbcTemplate(), context.getQuerySpace(),
                        residue.getVersion(), change.getId(), change.getType()));
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static NopDbMigrationChange firstRelevantChange(MigrationLedgerResidue residue) {
        NopDbMigrationChange running = residue.getRunningChanges().isEmpty()
                ? null : residue.getRunningChanges().get(0);
        if (running != null) {
            return running;
        }
        NopDbMigrationChange nonSuccess = residue.getFirstNonSuccessChange();
        if (nonSuccess != null) {
            return nonSuccess;
        }
        return residue.getAttemptChanges().isEmpty() ? null : residue.getAttemptChanges().get(0);
    }

}

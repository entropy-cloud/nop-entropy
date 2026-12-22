package io.nop.db.migration.core;

/**
 * The unique outcome of the recovery decision table for one residual ledger row
 * (plan D3, design 04 §五).
 *
 * <p>A decision is pure data: it names the matched rule, the verdict, the action
 * that a later phase would execute, and whether that action executes business
 * statements or writes the ledger. The classifier never performs the action
 * itself. Every rule of the table is represented, including the {@code R_else}
 * fallback: there is no "no decision" or default "continue" value.</p>
 */
public final class MigrationRecoveryDecision {

    /**
     * The matched row of the decision table. {@code P1} / {@code P3} are the hard
     * preconditions of D3 that are not themselves numbered rows; {@code P2} is
     * folded into {@code R1} and {@code P4} into {@code R7}/{@code R7B}/{@code R12}.
     */
    public enum Rule {
        R0,
        R1,
        R2,
        R3,
        R4,
        R5,
        R6,
        R7,
        R7B,
        R8,
        R9,
        R10,
        R11,
        R12,
        R12B,
        R13,
        R14A,
        R14B,
        R15,
        R_ELSE,
        P1,
        P3
    }

    /**
     * The verdict column of the decision table.
     */
    public enum Verdict {
        LEDGER_INCONSISTENT,
        SAFE_CONTINUE_FIRST,
        ALREADY_SATISFIED,
        UNSAFE,
        FINALIZE_SUCCEEDED,
        SAFE_CONTINUE_NEXT,
        FINALIZE_ROLLED_BACK,
        BLOCKED
    }

    /**
     * What the recovery would do with this residue. The names say which history
     * edge is written: an apply residue is marked {@code DIRTY}, a rollback
     * residue is finished as {@code DIRTY}, and only the provable cases write
     * {@code SUCCEEDED} / {@code ROLLED_BACK}.
     */
    public enum Action {
        /** R0: throw the typed inconsistency and write nothing. */
        THROW_INCONSISTENT,
        /** Conditional update of a {@code RUNNING} history row to {@code DIRTY}. */
        MARK_APPLY_DIRTY,
        /** Conditional update of a {@code ROLLING_BACK} history row to {@code DIRTY}. */
        MARK_ROLLBACK_DIRTY,
        /** R2: start the resume unit at the first change. */
        START_RESUME_UNIT,
        /** R3: record the RUNNING change as {@code ALREADY_SATISFIED} and execute nothing. */
        MARK_ALREADY_SATISFIED,
        /** R12: finish the apply attempt as {@code SUCCEEDED}. */
        FINALIZE_APPLY_SUCCEEDED,
        /** R13: continue the resume unit at the next unstarted change. */
        CONTINUE_NEXT_CHANGE,
        /** R14a: finish the rollback attempt as {@code ROLLED_BACK} and end the command. */
        FINALIZE_ROLLBACK_ROLLED_BACK,
        /** R15: no ledger action; generate the repair options and stop the command. */
        BLOCK
    }

    private final Rule rule;
    private final Verdict verdict;
    private final Action action;
    private final boolean executesBusinessStatements;
    private final boolean writesLedger;
    private final String detail;
    private final MigrationRecoveryDecision repairCandidate;

    MigrationRecoveryDecision(Rule rule, Verdict verdict, Action action,
                              boolean executesBusinessStatements, boolean writesLedger,
                              String detail, MigrationRecoveryDecision repairCandidate) {
        if (rule == null || verdict == null || action == null) {
            throw new IllegalArgumentException("a recovery decision needs a rule, a verdict and an action");
        }
        if (detail == null || detail.isEmpty()) {
            throw new IllegalArgumentException("a recovery decision needs a non-empty detail/evidence");
        }
        this.rule = rule;
        this.verdict = verdict;
        this.action = action;
        this.executesBusinessStatements = executesBusinessStatements;
        this.writesLedger = writesLedger;
        this.detail = detail;
        this.repairCandidate = repairCandidate;
    }

    public Rule getRule() {
        return rule;
    }

    public Verdict getVerdict() {
        return verdict;
    }

    public Action getAction() {
        return action;
    }

    /** Whether the action runs forward business statements (only R2 / R13). */
    public boolean isExecutesBusinessStatements() {
        return executesBusinessStatements;
    }

    /** Whether the action writes the ledger (false for R0 and R15). */
    public boolean isWritesLedger() {
        return writesLedger;
    }

    public String getDetail() {
        return detail;
    }

    /**
     * The classification of the same residue as if its history row were
     * {@code RUNNING} (or {@code ROLLING_BACK}); only R15 sets it, so the repair
     * options of an existing {@code DIRTY} row can be recomputed from the current
     * ledger and guard evidence (plan D6). It is diagnostic: it never executes.
     */
    public MigrationRecoveryDecision getRepairCandidate() {
        return repairCandidate;
    }

    /**
     * Whether a repair {@code --resume} could continue this residue: exactly the
     * rows that either continue the unit or finalize it from proved evidence.
     */
    public boolean isResumeSafe() {
        return rule == Rule.R2 || rule == Rule.R3 || rule == Rule.R12 || rule == Rule.R13;
    }

    public boolean isLedgerInconsistent() {
        return verdict == Verdict.LEDGER_INCONSISTENT;
    }

    @Override
    public String toString() {
        return rule + "/" + verdict + "/" + action
                + (executesBusinessStatements ? "/executes" : "/no-execution")
                + ": " + detail;
    }
}

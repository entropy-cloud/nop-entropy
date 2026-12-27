/**
 * Copyright (c) 2017-2024 nop Commerce (c) 2025
 */
package io.nop.db.migration;

/**
 * Dry-run execution strategy of a {@code <script>} change (WI23 / D3).
 *
 * <p>{@code SKIP} is the default: under a dry run the script is not executed and
 * the plan reports it as skipped. {@code EXECUTE} runs the script under the dry
 * run with {@code isDryRun=true} injected into the script context; the author
 * contract (xdef annotation + threat model) requires the script to stay
 * read-only in that mode — this is the single explicit carve-out of the
 * design 04 zero-write dry-run invariant.</p>
 */
public enum ScriptDryRun {
    /**
     * Under a dry run the script is not executed; the plan reports the skip.
     * Real runs execute normally.
     */
    SKIP,

    /**
     * Under a dry run the script executes with {@code isDryRun=true}; it must
     * stay read-only (author contract, not engine-verifiable). Not executed
     * twice in a real run.
     */
    EXECUTE;

    /**
     * Effective strategy: a declared value wins, otherwise {@code SKIP}.
     */
    public static ScriptDryRun effective(ScriptDryRun own) {
        return own == null ? SKIP : own;
    }
}

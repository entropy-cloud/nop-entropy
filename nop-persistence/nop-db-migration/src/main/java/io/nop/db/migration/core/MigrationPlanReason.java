/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

/**
 * The stable reason token of one plan entry (plan D1): it explains the {@link MigrationPlanAction}
 * without inventing a second state vocabulary.
 *
 * <p>The tokens are display vocabulary, not ledger states: {@link #FILTERED},
 * {@link #BASELINE_TAKEOVER} and the out-of-order tokens summarize the selection, while
 * {@link #RESIDUE_FAILED} / {@link #RESIDUE_DIRTY} / {@link #RESIDUE_RUNNING} name the residual
 * class of a blocking row. {@link #NONE} is used when there is nothing to explain (a clean
 * applied row without any decision).</p>
 */
public enum MigrationPlanReason {

    /** No reason: the default of an entry that needs none. */
    NONE,

    // ---- pending work ----
    /** A pending migration: the command would execute it. */
    PENDING,
    /** A repeatable migration whose checksum changed: rerun signal. */
    REPEATABLE_CHANGED,
    /** A {@code ROLLED_BACK} row with a model: the real run resets it to {@code PENDING} first. */
    ROLLED_BACK_WOULD_RESET,

    // ---- already applied ----
    /** An applied row (no rerun signal). */
    ALREADY_APPLIED,
    /** A {@code MARKED_RAN} row: applied without having been executed. */
    MARKED_RAN,

    // ---- baseline ----
    /** Taken over by the effective baseline. */
    BASELINE_TAKEOVER,

    // ---- filtered ----
    /** Excluded by ignore / context / label / runOn=NEVER. */
    FILTERED,

    // ---- out of order ----
    OUT_OF_ORDER_FAIL,
    OUT_OF_ORDER_IGNORE,
    OUT_OF_ORDER_EXECUTE,

    // ---- residuals ----
    RESIDUE_FAILED,
    RESIDUE_DIRTY,
    RESIDUE_RUNNING,

    // ---- ledger-only ----
    /** A ledger-only version with no model. */
    MISSING_MODEL,
    /** A ledger-only {@code PENDING} / {@code ROLLED_BACK} orphan: no action at all. */
    LEDGER_ONLY,

    // ---- blocking problems ----
    /** The stored checksum does not match the current content: a hard failure. */
    CHECKSUM_MISMATCH,
    /** The migration can not be rendered for the target dialect. */
    DIALECT_UNSUPPORTED,
    /** Any other blocking problem (duplicate version, baseline mismatch, ledger mismatch...). */
    BLOCKED
}

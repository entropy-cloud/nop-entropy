/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

/**
 * The reason vocabulary of the single selection (plan D1) and of the full unit decision
 * (plan D2). One token per outcome, so no branch is an invisible default.
 */
public enum MigrationDecisionReason {

    // ---- selection: filters ----
    /** Nothing excluded the migration. */
    SELECTED,
    /** {@code migration/ignore=true}. */
    IGNORED,
    /** The active context does not match the migration context. */
    CONTEXT,
    /** The active label does not match the migration labels. */
    LABEL,
    /** {@code runOn=NEVER}. */
    RUN_ON_NEVER,

    // ---- selection: baseline ----
    /** A version at or below the effective baseline: never executed, never seeded. */
    BASELINE_TAKEOVER,

    // ---- unit decision: execute ----
    /** No row, or a {@code PENDING} row: the real run seeds/executes. */
    PENDING,
    /** A repeatable migration with a changed checksum: rerun. */
    REPEATABLE_CHANGED,
    /** A {@code ROLLED_BACK} row: the real run resets it to {@code PENDING} first. */
    ROLLED_BACK_WOULD_RESET,

    // ---- unit decision: skip ----
    /** A repeatable migration whose checksum did not change. */
    REPEATABLE_UNCHANGED,
    /** An applied version with nothing to rerun. */
    ALREADY_APPLIED,
    /** An applied row with a legacy checksum: it can not be recomputed and is not compared. */
    LEGACY_CHECKSUM_NOT_COMPARED,
    /** A {@code MARKED_RAN} row (baseline or precondition): applied but never executed. */
    MARKED_RAN,
    /** A ledger-only version without a migration model. */
    LEDGER_ONLY,

    // ---- selection: out of order ----
    OUT_OF_ORDER_FAIL,
    OUT_OF_ORDER_IGNORE,
    OUT_OF_ORDER_EXECUTE
}

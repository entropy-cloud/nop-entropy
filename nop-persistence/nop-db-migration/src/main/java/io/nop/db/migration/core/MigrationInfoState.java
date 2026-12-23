/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

/**
 * The twelve display states of {@code info} (plan D4, design 04 §7.2).
 *
 * <p>They are purely derived from "resolved migration set × ledger": nothing is stored, and
 * the raw ledger token of a row is kept separately in the entry's {@code ledgerState}. The
 * declaration order is the order of design 04 §7.2 and is the only order of the vocabulary;
 * the display order of the entries themselves is the version order.</p>
 */
public enum MigrationInfoState {

    /** Resolved but not applied (no row or a PENDING row), and not otherwise classified. */
    PENDING,
    /** The ledger row is SUCCEEDED (a fake row keeps this state plus the fake flag). */
    APPLIED,
    /** The ledger row is FAILED. */
    FAILED,
    /** The ledger row is DIRTY. */
    DIRTY,
    /** The ledger row is RUNNING or ROLLING_BACK (the latter keeps its raw token as a flag). */
    RUNNING,
    /** A ledger row without a migration file, at or below the highest resolved version. */
    MISSING,
    /** A ledger row without a migration file, above every resolved version (or no resolved set). */
    FUTURE,
    /** Resolved, unapplied, unfiltered, versioned, below the highest applied version. */
    OUT_OF_ORDER,
    /** Resolved, unapplied and excluded by ignore / context / label / runOn=NEVER. */
    IGNORED,
    /** A baseline row, or a migration taken over by the effective baseline. */
    BASELINE,
    /** The ledger row is MARKED_RAN (applied without having been executed), non-baseline. */
    MARKED_RAN,
    /** The ledger row is ROLLED_BACK. */
    ROLLED_BACK
}

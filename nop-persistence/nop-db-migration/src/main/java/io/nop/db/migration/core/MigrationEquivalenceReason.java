/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

/**
 * The reason vocabulary of the dry-run equivalence classifier (plan D12). Each token names
 * one exclusion category; an {@code IN} entry carries {@code null}.
 */
public enum MigrationEquivalenceReason {

    /**
     * (a) The decision or its evaluation context depends on the ledger rows this very run
     * writes: a migration that would seed its {@code PENDING} row or reset a
     * {@code ROLLED_BACK} row while carrying preconditions - the real run evaluates them
     * against a row that does not exist (or a different state) at dry-run time.
     */
    STATE_DEPENDENT,

    /**
     * (b) A precondition reads the ledger the real run writes first (for example
     * {@code changeSetApplied} on a version executed earlier in the same round).
     */
    LEDGER_DEPENDENT_PRECONDITION,

    /**
     * (c) A guard of the change probes an object an earlier change of this same run creates:
     * the real run skips the change (guard {@code SATISFIED}) while the dry-run renders it.
     */
    GUARD_DEPENDS_ON_EARLIER_OBJECT,

    /**
     * (c) A guard of the change probes an object an earlier change of this same run alters
     * (column or rename) or drops and re-creates: the guard answer may differ between the
     * dry-run snapshot and the real execution order.
     */
    ALTERED_OBJECT,

    /**
     * (d) The rendering depends on the logical schema projection of the objects earlier
     * changes create; the projection belongs to WI18 and is not implemented in this baseline.
     */
    LOGICAL_SCHEMA_PROJECTION
}

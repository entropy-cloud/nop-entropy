/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

/**
 * The frozen event type set of the migration observability SPI (design 04 §九, list at
 * 04:404). The set is the single vocabulary: exactly these fourteen types exist, no
 * extension without a design 04 revision.
 *
 * <p>Semantics (plan 2682 WI20 D1/D4, mapping appendix F3): command events wrap one engine
 * command invocation; migration events carry a migration-level ledger state edge; change
 * events carry a change-level ledger state edge (forward and inverse share the same types);
 * the audit types (rollback/repair/baseline/fake) mark one dangerous operation completion and
 * never duplicate the state-edge events of the same action.</p>
 */
public enum MigrationEventType {
    /** One engine command invocation begins (migrate/rollback/repair/baseline/fake/validate/info/...). */
    COMMAND_STARTED,
    /** The same command invocation ends; pairs with {@link #COMMAND_STARTED} exactly once. */
    COMMAND_FINISHED,
    /** A migration unit begins execution (history row enters RUNNING). */
    MIGRATION_STARTED,
    /** The history row enters SUCCEEDED (apply path only; the rollback path emits ROLLBACK). */
    MIGRATION_SUCCEEDED,
    /** The history row enters FAILED. */
    MIGRATION_FAILED,
    /** The history row enters DIRTY. */
    MIGRATION_DIRTY,
    /** A change (forward or inverse) begins execution (change row enters RUNNING). */
    CHANGE_STARTED,
    /** A change row enters SUCCEEDED. */
    CHANGE_SUCCEEDED,
    /** A change row enters FAILED. */
    CHANGE_FAILED,
    /** A forward change row is marked COMPENSATED. */
    CHANGE_COMPENSATED,
    /** Audit: one rollback command completed one migration's terminal history edge. */
    ROLLBACK,
    /** Audit: one repair sub-action completed its result write for one version. */
    REPAIR,
    /** Audit: a baseline history row was written. */
    BASELINE,
    /** Audit: a fake variant completed its single conditional ledger update. */
    FAKE;

    /** True for the command lifecycle pair. */
    public boolean isCommandLevel() {
        return this == COMMAND_STARTED || this == COMMAND_FINISHED;
    }

    /** True for the migration-level state edge types. */
    public boolean isMigrationLevel() {
        return this == MIGRATION_STARTED || this == MIGRATION_SUCCEEDED
                || this == MIGRATION_FAILED || this == MIGRATION_DIRTY;
    }

    /** True for the change-level state edge types (forward and inverse). */
    public boolean isChangeLevel() {
        return this == CHANGE_STARTED || this == CHANGE_SUCCEEDED
                || this == CHANGE_FAILED || this == CHANGE_COMPENSATED;
    }

    /** True for the dangerous-operation audit types (04:412: must locate version + changeId). */
    public boolean isAudit() {
        return this == ROLLBACK || this == REPAIR || this == BASELINE || this == FAKE;
    }

    /** True for the types that must carry an {@code errorCode} (every failure/dirty outcome). */
    public boolean requiresErrorCode() {
        return this == MIGRATION_FAILED || this == MIGRATION_DIRTY || this == CHANGE_FAILED;
    }
}

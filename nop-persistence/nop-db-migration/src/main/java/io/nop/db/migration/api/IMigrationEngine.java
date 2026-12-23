/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationRepairRequest;
import io.nop.db.migration.core.MigrationRepairResult;
import io.nop.db.migration.core.MigrationResult;
import io.nop.db.migration.core.RollbackPlan;
import io.nop.db.migration.core.RollbackSelection;
import io.nop.db.migration.ledger.LedgerUpgradeOptions;
import io.nop.db.migration.ledger.LedgerUpgradeResult;

/**
 * The command facade of the migration engine (design 01 §四/§十, design 04 §8.3): the
 * programmatic API surface of the commands that are available to the migration entries.
 *
 * <p>The caller provides a fully populated {@link MigrationContext} (querySpace, dialect,
 * JDBC seam, lock options, command options). The facade never reads a global singleton and
 * never depends on CLI arguments.</p>
 *
 * <p>Every writing command holds the whole-command migration lock. The lock carrier is
 * resolved exactly once per engine instance and shared by all commands, so
 * {@code upgrade-ledger} and {@code migrate} can not end up on two different locks.</p>
 *
 * <p>Only the commands of this work item are declared. A command that is not declared is not
 * available through the facade; there are no placeholder methods that silently do nothing
 * (the plan / validate / info / baseline / fake / generate commands belong to later work
 * items).</p>
 */
public interface IMigrationEngine {

    /**
     * Applies every pending migration of the context, holding the whole-command lock.
     *
     * @param context the command context; it must carry a {@code IJdbcTemplate}
     * @return the result of the applied migrations
     */
    MigrationResult migrate(MigrationContext context);

    /**
     * Rolls back exactly one version, addressed by version key. Only the latest applied
     * version is accepted: the latest check, the version to migration model resolution and
     * the rollback itself run in one whole-command lock critical section, so no other
     * instance can apply a newer version in between.
     *
     * @param version the version key to roll back (must be the latest applied version)
     * @param context the command context; it must carry a {@code IJdbcTemplate}
     * @return the result of the rollback run
     */
    MigrationResult rollback(String version, MigrationContext context);

    /**
     * Rolls back every version selected by {@code --last} / {@code --count N} /
     * {@code --to V} (or the legacy {@code --version V}), holding the whole-command lock.
     *
     * <p>The selection, the state gate over every history row above the selection lower
     * bound, the per-version precheck and the rollback runs share one critical section. Each
     * selected version gets its own {@code ROLLBACK} attempt and the forward rows are only
     * marked {@code COMPENSATED}; a failed version is {@code DIRTY} and stops the command.</p>
     *
     * @param selection exactly one selector
     * @param context   the command context; it must carry a {@code IJdbcTemplate}
     * @return the result of the rolled-back versions
     */
    MigrationResult rollback(RollbackSelection selection, MigrationContext context);

    /**
     * The read-only preview of a rollback ({@code --dry-run}): the same selection,
     * precheck, inverse set and destructive verdict, without executing or writing anything.
     * It takes no whole-command lock (design 04 §8.5) and aggregates every blocking finding
     * instead of stopping at the first one.
     *
     * @param selection exactly one selector
     * @param context   the command context; it must carry a {@code IJdbcTemplate}
     * @return the per-version inverse plan and the aggregated findings
     */
    RollbackPlan planRollback(RollbackSelection selection, MigrationContext context);

    /**
     * Executes exactly one explicit repair action for one explicit version.
     *
     * @param request the repair request (one action, one version, confirmations)
     * @param context the command context; it must carry a {@code IJdbcTemplate}
     * @return the result of the repair action
     */
    MigrationRepairResult repair(MigrationRepairRequest request, MigrationContext context);

    /**
     * Upgrades a v1 ledger to the v2 ledger, holding the whole-command lock across all
     * upgrade stages.
     *
     * <p>The command normalizes the querySpace like {@link #migrate} does (null/blank means
     * {@code default}) and uses the lock factory already resolved by this engine: it never
     * selects a carrier or creates a second lock. It does not take an additional outer
     * command lock, because the upgrade command holds its own lock around every stage.</p>
     *
     * @param options the upgrade options (dry-run / cleanup / stage boundary check)
     * @param context the command context; it must carry a {@code IJdbcTemplate}
     * @return the result of the upgrade stages reached by this run
     */
    LedgerUpgradeResult upgradeLedger(LedgerUpgradeOptions options, MigrationContext context);
}

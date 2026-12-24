/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationInfoResult;
import io.nop.db.migration.core.MigrationPlanResult;
import io.nop.db.migration.core.MigrationRepairRequest;
import io.nop.db.migration.core.MigrationRepairResult;
import io.nop.db.migration.core.MigrationResult;
import io.nop.db.migration.core.MigrationValidationResult;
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
 * <p>Only the commands that are implemented are declared. A command that is not declared is
 * not available through the facade; there are no placeholder methods that silently do
 * nothing. {@code baseline} is a declared command, and the fake variants are delivered
 * through {@link MigrationContext#isFake()} on {@link #migrate} and {@link #rollback}
 * (design 04 §7.6); {@code generate} still belongs to a later work item.</p>
 */
public interface IMigrationEngine {

    /**
     * Applies every pending migration of the context, holding the whole-command lock.
     *
     * <p>When {@link MigrationContext#isFake()} is set, the command writes exactly one
     * {@code SUCCEEDED+fake} history row for {@link MigrationContext#getFakeVersion()}
     * without executing SQL, without a change row and without running the recovery
     * (design 04 §7.6).</p>
     *
     * @param context the command context; it must carry a {@code IJdbcTemplate}
     * @return the result of the applied migrations
     */
    MigrationResult migrate(MigrationContext context);

    /**
     * {@code migrate --dry-run} (design 01 §5.2, design 04 §8.5, plan D4): the lock-precise
     * preview of one querySpace. It holds the whole-command lock (a COMMAND entry), reads
     * the newest ledger inside the lock, reuses the takeover probe (including the
     * {@code --allow-existing} semantics), the read-only residue classification, the in-lock
     * precheck, the single selection, the full unit decision, the precondition evaluator and
     * the guard evaluator of the real execution, and renders the ordered statements on
     * demand through the same renderer factory.
     *
     * <p>It bootstraps no ledger, writes no ledger row (no seed row, no {@code RUNNING}
     * intent, no change/history row, no {@code MARKED_RAN}, no reset), executes no statement
     * and captures no before-image; a residue is classified read-only and blocks the
     * command. It is mutually exclusive with {@link MigrationContext#isFake()} - the
     * conflict is a typed rejection (plan m6).</p>
     *
     * @param context the command context; it must carry a {@code IJdbcTemplate}
     * @return the per-version plan, its summary, the dry-run outcome
     *         ({@code wouldSkip} / {@code wouldMarkRan} / equivalence domain) and the
     *         problem list of the single judge
     */
    MigrationPlanResult migrateDryRun(MigrationContext context);

    /**
     * Runs the read-only diagnostic judgement of one querySpace: the resolved migration
     * set against the ledger, the ledger structure and the target dialect.
     *
     * <p>It takes no whole-command lock (design 04 §8.5) and writes nothing: no table is
     * created, no marker is written and no history row is touched. The result is a snapshot;
     * a writing command re-runs the same judgement inside its lock and never treats this
     * snapshot as an authorization.</p>
     *
     * @param context the command context; it must carry a {@code IJdbcTemplate}
     * @return the ordered problem list, its severity counts and the out-of-order policy
     */
    MigrationValidationResult validate(MigrationContext context);

    /**
     * Derives the twelve display states of one querySpace (design 04 §7.2): every version of
     * the resolved migration set and of the ledger gets exactly one state, derived from the
     * pair and never stored.
     *
     * <p>Like {@link #validate} it is a read-only diagnostic: it takes no whole-command lock
     * (design 04 §8.5), creates no table, writes no row and reads the primary database in the
     * effective querySpace. The raw ledger token of every row is kept in the result next to
     * the derived state. An unknown ledger token is a typed failure, never a display state.</p>
     *
     * @param context the command context; it must carry a {@code IJdbcTemplate}
     * @return one derived row per version key, in version order
     */
    MigrationInfoResult info(MigrationContext context);

    /**
     * Plans one querySpace without writing anything (design 01 §5.2, plan D1): every version
     * key of "resolved set ∪ ledger" gets exactly one derived {@code info} state, one
     * {@code {action, reason, executable}} triple of the seven plan views (plus the explicit
     * {@code NONE}) and the declared metadata of its changes.
     *
     * <p>It is a read-only gate: it takes no whole-command lock (design 04 §8.5), creates no
     * ledger table, writes no row, executes no statement and captures no before-image. It
     * reads the primary database in the effective querySpace. Like {@link #validate} the
     * result is a snapshot; a writing command re-runs the same judgement inside its lock.</p>
     *
     * @param context the command context; it must carry a {@code IJdbcTemplate}
     * @return the per-version plan, its summary and the problem list of the single judge
     */
    MigrationPlanResult plan(MigrationContext context);

    /**
     * Writes one explicit baseline history row at the given versioned key (design 04 §7.3,
     * plan D5), holding the whole-command lock.
     *
     * <p>Every resolved migration at or below the effective baseline is taken over: it is
     * never executed and never seeds a row. The target row must be a pristine seed row
     * ({@code PENDING}, attempt 0, no change row); the baseline only moves forward and a
     * raise needs an explicit confirmation. Any ledger residue rejects the command before
     * any write.</p>
     *
     * @param version the versioned migration key to take over (never repeatable)
     * @param confirm explicit confirmation for raising the baseline
     * @param context the command context; it must carry a {@code IJdbcTemplate}
     * @return the result carrying the written baseline record
     */
    MigrationResult baseline(String version, boolean confirm, MigrationContext context);

    /**
     * Rolls back exactly one version, addressed by version key. Only the latest applied
     * version is accepted: the latest check, the version to migration model resolution and
     * the rollback itself run in one whole-command lock critical section, so no other
     * instance can apply a newer version in between.
     *
     * <p>When {@link MigrationContext#isFake()} is set, this entry only cancels the marker of
     * V (a {@code SUCCEEDED+fake} row needs {@link MigrationContext#isFakeConfirmed()}, a
     * non-baseline {@code MARKED_RAN} row does not): the normal selector, state gate and
     * latest requirement are not used and no inverse operation runs (design 04 §7.6).</p>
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

/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.RunOnChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.model.DbMigrationModel;

import static io.nop.db.migration.DbMigrationErrors.ARG_PROBLEM_CODES;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_VALIDATION_FAILED;
import static io.nop.db.migration.core.MigrationDecisionReason.BASELINE_TAKEOVER;
import static io.nop.db.migration.core.MigrationDecisionReason.CONTEXT;
import static io.nop.db.migration.core.MigrationDecisionReason.IGNORED;
import static io.nop.db.migration.core.MigrationDecisionReason.LABEL;
import static io.nop.db.migration.core.MigrationDecisionReason.OUT_OF_ORDER_EXECUTE;
import static io.nop.db.migration.core.MigrationDecisionReason.OUT_OF_ORDER_FAIL;
import static io.nop.db.migration.core.MigrationDecisionReason.OUT_OF_ORDER_IGNORE;
import static io.nop.db.migration.core.MigrationDecisionReason.RUN_ON_NEVER;
import static io.nop.db.migration.core.MigrationDecisionReason.SELECTED;

/**
 * The single selection function (plan D1): {@code select(migration, snapshot, context)}.
 *
 * <p>{@code plan}, {@code migrate --dry-run} and the {@code migrate} execution loop use this
 * one function; none of them assembles its own filter chain. It combines, in order:</p>
 * <ol>
 *   <li>the loop filters (ignore / context / label / {@code runOn=NEVER});</li>
 *   <li>the effective baseline takeover;</li>
 *   <li>the full unit decision ({@link MigrationUnitDecider});</li>
 *   <li>the out-of-order policy ({@code fail} / {@code ignore} / {@code execute}).</li>
 * </ol>
 *
 * <p>It is read-only and never writes a row: the caller owns the ledger effects of the
 * decision.</p>
 */
public final class MigrationSelector {

    private MigrationSelector() {
    }

    public static MigrationSelection select(DbMigrationModel migration,
                                            MigrationLedgerSnapshot snapshot,
                                            MigrationContext context) {
        if (migration == null) {
            throw new IllegalArgumentException("the migration must not be null");
        }
        // 1. loop filters, with the same order as the migrate loop
        if (migration.isIgnore()) {
            return loopSkip(IGNORED);
        }
        if (migration.getRunOn() == RunOnChange.NEVER) {
            return loopSkip(RUN_ON_NEVER);
        }
        if (context != null && !context.matchesContext(migration.getContexts())) {
            return loopSkip(CONTEXT);
        }
        if (!matchesLabels(context, migration)) {
            return loopSkip(LABEL);
        }
        // 2. effective baseline takeover: never executed, never seeded
        if (isTakenOverByBaseline(migration, snapshot)) {
            return loopSkip(BASELINE_TAKEOVER);
        }
        // 3. the full unit decision
        NopDbMigrationHistory row = snapshot.getHistory(migration.getVersion());
        boolean repeatable = MigrationVersionComparator.isRepeatable(migration.getVersion());
        MigrationUnitDecision decision = MigrationUnitDecider.decide(row, migration, repeatable);
        if (!decision.isExecute()) {
            return new MigrationSelection(false, decision.isSkip() ? decision.getReason() : null,
                    decision, MigrationSelection.Disposition.UNIT);
        }
        // 4. out-of-order policy
        if (snapshot.isOutOfOrder(migration)) {
            MigrationOutOfOrderPolicy policy = context == null
                    ? MigrationOutOfOrderPolicy.DEFAULT : context.getOutOfOrderPolicy();
            if (policy == null) {
                policy = MigrationOutOfOrderPolicy.DEFAULT;
            }
            switch (policy) {
                case IGNORE:
                    return new MigrationSelection(false, OUT_OF_ORDER_IGNORE, decision,
                            MigrationSelection.Disposition.LOOP_SKIP);
                case FAIL:
                    return new MigrationSelection(false, OUT_OF_ORDER_FAIL, decision,
                            MigrationSelection.Disposition.LOOP_SKIP);
                case EXECUTE:
                default:
                    return new MigrationSelection(true, OUT_OF_ORDER_EXECUTE, decision,
                            MigrationSelection.Disposition.EXECUTE);
            }
        }
        return new MigrationSelection(true, SELECTED, decision,
                MigrationSelection.Disposition.EXECUTE);
    }

    private static MigrationSelection loopSkip(MigrationDecisionReason reason) {
        return new MigrationSelection(false, reason, null, MigrationSelection.Disposition.LOOP_SKIP);
    }

    /**
     * The baseline takeover of the selection: the same rule as the migrate loop. Repeatables
     * are never suppressed and an applied row already has its evidence.
     */
    static boolean isTakenOverByBaseline(DbMigrationModel migration, MigrationLedgerSnapshot snapshot) {
        String baseline = snapshot.getEffectiveBaseline();
        if (baseline == null || MigrationVersionComparator.isRepeatable(migration.getVersion())
                || snapshot.isApplied(migration.getVersion())) {
            return false;
        }
        return MigrationVersionComparator.compareVersions(migration.getVersion(), baseline) <= 0;
    }

    private static boolean matchesLabels(MigrationContext context, DbMigrationModel migration) {
        return MigrationRecoveryGate.matchesCommandFilters(context, migration);
    }

    /**
     * The defensive out-of-order failure of the execution loop: under the {@code fail} policy
     * the precheck already blocks, so reaching the loop with a candidate must never execute
     * silently.
     */
    public static NopException outOfOrderError(MigrationContext context) {
        return new NopException(ERR_DB_MIGRATION_VALIDATION_FAILED)
                .param(ARG_QUERY_SPACE, context.getQuerySpace())
                .param(ARG_PROBLEM_CODES, "[" + MigrationProblemCode.OUT_OF_ORDER.name() + "]");
    }
}

/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.model.CreateViewChange;
import io.nop.db.migration.model.DbPreconditionModel;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.IPreconditionContainer;
import io.nop.db.migration.api.ChangeTypes;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The dry-run equivalence-domain classifier (plan D12/B1). It is a real, test-visible
 * judgement computed from the migration model, the unit decision and the run order - not a
 * documentation slogan. One entry gets exactly one {@code {domain, reason}} pair; the
 * categories are checked in the fixed order (b) - (c exists) - (c altered) - (a) - (d), and
 * no category has a silent default.
 *
 * <p>Categories (plan D12):</p>
 * <ul>
 *   <li>(a) {@code STATE_DEPENDENT}: the entry would seed its own row or reset a
 *       {@code ROLLED_BACK} row while carrying preconditions: the real run evaluates the
 *       preconditions against a ledger row that differs from the dry-run snapshot;</li>
 *   <li>(b) {@code LEDGER_DEPENDENT_PRECONDITION}: a {@code changeSetApplied} precondition
 *       reads rows the real run writes first;</li>
 *   <li>(c) {@code GUARD_DEPENDS_ON_EARLIER_OBJECT} / {@code ALTERED_OBJECT}: an
 *       {@code EXISTS} guard probes a table an earlier change of this run creates, alters
 *       or renames;</li>
 *   <li>(d) {@code LOGICAL_SCHEMA_PROJECTION}: the rendering depends on the logical schema
 *       projection owned by WI18 (no producer exists in this baseline; the classifier keeps
 *       the category live for the change type that will need it).</li>
 * </ul>
 */
public final class MigrationEquivalenceClassifier {

    /** The precondition type that reads the ledger the current run writes. */
    private static final String LEDGER_PRECONDITION_TYPE = "changeSetApplied";

    private MigrationEquivalenceClassifier() {
    }

    /**
     * One guard reference of the run-order analysis: the guarded change and the table its
     * guard probes (the change's own table reference; {@code null} when it has none).
     */
    public static final class GuardedChange {
        private final DbChangeModel change;
        private final String tableName;

        public GuardedChange(DbChangeModel change, String tableName) {
            this.change = change;
            this.tableName = tableName;
        }

        public DbChangeModel getChange() {
            return change;
        }

        public String getTableName() {
            return tableName;
        }
    }

    /** The classification outcome: domain and reason ({@code null} reason means {@code IN}). */
    public static final class Result {
        private final MigrationEquivalenceDomain domain;
        private final MigrationEquivalenceReason reason;

        Result(MigrationEquivalenceDomain domain, MigrationEquivalenceReason reason) {
            this.domain = domain;
            this.reason = reason;
        }

        public MigrationEquivalenceDomain getDomain() {
            return domain;
        }

        public MigrationEquivalenceReason getReason() {
            return reason;
        }
    }

    private static final Result IN = new Result(MigrationEquivalenceDomain.IN, null);

    /**
     * Classifies one selected migration of the current run.
     *
     * @param wouldSeedOrReset  whether the unit decision seeds a row (no history row) or
     *                          resets a {@code ROLLED_BACK} row before the real execution
     * @param preconditions the migration's precondition trees (empty when absent)
     * @param guardedChanges    the changes of the migration whose handler declares an
     *                          {@code EXISTS} guard, in changeset order, each with its table
     *                          reference ({@code null} table when the change has none)
     * @param tablesCreated     every table an earlier change of this run creates
     * @param tablesAltered     every table an earlier change of this run alters, renames or
     *                          recreates
     * @param hasProjectionNeed whether any change of the migration renders through the
     *                          logical schema projection (WI18)
     */
    public static Result classify(boolean wouldSeedOrReset, List<DbPreconditionModel> preconditions,
                                  Iterable<GuardedChange> guardedChanges, Set<String> tablesCreated,
                                  Set<String> tablesAltered, boolean hasProjectionNeed) {
        // (b) ledger-dependent precondition
        if (hasPreconditionOfType(preconditions, LEDGER_PRECONDITION_TYPE)) {
            return out(MigrationEquivalenceReason.LEDGER_DEPENDENT_PRECONDITION);
        }
        // (c) guard depends on an object an earlier change of this run creates / alters
        if (guardedChanges != null) {
            for (GuardedChange guarded : guardedChanges) {
                String table = guarded.getTableName();
                if (table == null) {
                    continue;
                }
                if (tablesCreated != null && tablesCreated.contains(table)) {
                    return out(MigrationEquivalenceReason.GUARD_DEPENDS_ON_EARLIER_OBJECT);
                }
                if (tablesAltered != null && tablesAltered.contains(table)) {
                    return out(MigrationEquivalenceReason.ALTERED_OBJECT);
                }
            }
        }
        // (a) the evaluation context depends on rows this run writes
        if (wouldSeedOrReset && preconditions != null && !preconditions.isEmpty()) {
            return out(MigrationEquivalenceReason.STATE_DEPENDENT);
        }
        // (d) logical schema projection (WI18)
        if (hasProjectionNeed) {
            return out(MigrationEquivalenceReason.LOGICAL_SCHEMA_PROJECTION);
        }
        return IN;
    }

    private static Result out(MigrationEquivalenceReason reason) {
        return new Result(MigrationEquivalenceDomain.OUT, reason);
    }

    private static boolean hasPreconditionOfType(List<DbPreconditionModel> models, String type) {
        if (models == null) {
            return false;
        }
        for (DbPreconditionModel model : models) {
            if (hasPreconditionOfType(model, type)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasPreconditionOfType(DbPreconditionModel model, String type) {
        if (type.equals(model.getType())) {
            return true;
        }
        if (model instanceof IPreconditionContainer) {
            for (DbPreconditionModel child : ((IPreconditionContainer) model).getPreconditions()) {
                if (hasPreconditionOfType(child, type)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Collects every precondition type token of the tree (test helper). */
    public static Set<String> preconditionTypes(List<DbPreconditionModel> models) {
        Set<String> types = new LinkedHashSet<>();
        if (models != null) {
            for (DbPreconditionModel model : models) {
                collectTypes(model, types);
            }
        }
        return types;
    }

    private static void collectTypes(DbPreconditionModel model, Set<String> types) {
        if (model == null) {
            return;
        }
        types.add(model.getType());
        if (model instanceof IPreconditionContainer) {
            for (DbPreconditionModel child : ((IPreconditionContainer) model).getPreconditions()) {
                collectTypes(child, types);
            }
        }
    }

    /** Whether the change type renders through the logical schema projection (WI18, category d). */
    public static boolean needsProjection(DbChangeModel change) {
        return needsProjection(change, io.nop.db.migration.MigrationParseMode.STRICT);
    }

    /**
     * Whether the change renders through the logical schema projection (WI18, category d),
     * under the given parse mode (WI18 Phase 4 / D5): the {@code eql} change, the EQL
     * {@code <body>} of {@code createView} and - in STRICT parse mode - the EQL
     * {@code <where>} predicate of {@code updateData} / {@code deleteData} all resolve
     * entity and property names against the ORM model at plan time. A LEGACY raw SQL
     * predicate (escape hatch) is not resolved against the model and has no projection need.
     */
    public static boolean needsProjection(DbChangeModel change,
                                          io.nop.db.migration.MigrationParseMode parseMode) {
        if (change == null) {
            return false;
        }
        String type = change.getType();
        if (io.nop.db.migration.api.ChangeTypes.EQL.equals(type)) {
            return true;
        }
        // WI18 Phase 3: an EQL view body renders through the projection too - its
        // entity references are resolved against the ORM model at plan time
        if (io.nop.db.migration.api.ChangeTypes.CREATE_VIEW.equals(type)
                && change instanceof CreateViewChange
                && ((CreateViewChange) change).getBody() != null) {
            return true;
        }
        // WI18 Phase 4: the STRICT <where> predicate of the data changes is an EQL boolean
        // expression resolved against the ORM model (design 02 §4.2)
        if ((io.nop.db.migration.api.ChangeTypes.UPDATE_DATA.equals(type)
                || io.nop.db.migration.api.ChangeTypes.DELETE_DATA.equals(type))
                && io.nop.commons.util.StringHelper.isNotBlank(dataChangeWhere(change))) {
            return parseMode != io.nop.db.migration.MigrationParseMode.LEGACY;
        }
        return false;
    }

    private static String dataChangeWhere(DbChangeModel change) {
        if (change instanceof io.nop.db.migration.model.UpdateDataChange) {
            return ((io.nop.db.migration.model.UpdateDataChange) change).getWhere();
        }
        if (change instanceof io.nop.db.migration.model.DeleteDataChange) {
            return ((io.nop.db.migration.model.DeleteDataChange) change).getWhere();
        }
        return null;
    }

    /** Convenience: an empty unmodifiable set for callers without earlier tables. */
    public static Set<String> noTables() {
        return new HashSet<>();
    }
}

/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.commons.util.StringHelper;
import io.nop.db.migration.api.Atomicity;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.GuardKind;
import io.nop.db.migration.api.IExecutionOnlyProbe;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.InverseChangeContext;
import io.nop.db.migration.api.ReplayClass;
import io.nop.db.migration.api.Reversibility;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DeleteDataChange;
import io.nop.db.migration.model.RollbackDefinition;
import io.nop.db.migration.model.ScriptChange;
import io.nop.db.migration.model.UpdateDataChange;

import java.util.ArrayList;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SCRIPT_DUAL_COMPENSATE;
import io.nop.api.core.exceptions.NopException;
/**
 * Builds the per-change plan metadata (plan D1/M3) from the handler declarations and the
 * migration model. It is pure: no database access, no guard evaluation, no inverse generation
 * and no before-image read.
 */
public final class MigrationChangePlanner {

    private MigrationChangePlanner() {
    }

    /** The planned changes of one migration, in changeset order. */
    public static List<MigrationChangePlan> plan(DbMigrationModel migration,
                                                MigrationHandlerRegistry handlers) {
        List<MigrationChangePlan> planned = new ArrayList<>();
        if (migration == null || migration.getChangeset() == null) {
            return planned;
        }
        RollbackDefinition rollback = migration.getRollback();
        List<DbChangeModel> explicitInverses = rollback == null ? null : rollback.getChanges();
        boolean rollbackImpossible = rollback != null && Boolean.TRUE.equals(rollback.isImpossible());
        int forwardCount = migration.getChangeset().size();
        int inverseCount = explicitInverses == null ? 0 : explicitInverses.size();
        // design 02 §七: f[j] pairs with reverse(rollback)[j] == rollback[n-1-j], and the
        // pairing is only meaningful when both sides have the same size
        boolean pairable = explicitInverses != null && inverseCount == forwardCount;

        for (int j = 0; j < forwardCount; j++) {
            DbChangeModel change = migration.getChangeset().get(j);
            IMigrationChangeHandler handler = change == null ? null : handlers.get(change.getType());
            ChangeDeclarations declarations = handler == null ? null : handler.getDeclarations();
            DbChangeModel explicit = pairable ? explicitInverses.get(forwardCount - 1 - j) : null;

            // WI23 D6: a script change defines its reverse in exactly one place. An
            // inline <compensate> together with a reverse <script> at the paired
            // rollback position is a typed rejection before any execution.
            if (change instanceof ScriptChange && explicit instanceof ScriptChange
                    && ((ScriptChange) change).getCompensate() != null) {
                throw new NopException(ERR_DB_MIGRATION_SCRIPT_DUAL_COMPENSATE)
                        .param(ARG_CHANGE_ID, change.getId())
                        .param(ARG_VERSION, migration.getVersion())
                        .param(ARG_DETAIL, "inline <compensate> on [" + change.getId()
                                + "] and a reverse script [" + explicit.getId()
                                + "] at the paired rollback position");
            }

            ReplayClass replayClass = declarations == null ? null : declarations.getReplayClass();
            Atomicity atomicity = declarations == null ? null : declarations.getAtomicity();
            Reversibility reversibility = declarations == null ? null : declarations.getReversibility();
            BeforeImageRequirement beforeImage = declarations == null ? null
                    : declarations.getBeforeImageRequirement();

            MigrationGuardPlan guard = new MigrationGuardPlan(
                    declarations == null ? GuardKind.NONE : declarations.getGuardKind(),
                    change == null ? "NONE" : change.getType() + "(" + change.getId() + ")");

            String inverseId = explicit != null ? explicit.getId()
                    : declarations != null && declarations.hasInverse()
                    ? InverseChangeContext.generatedChangeId(change == null ? null : change.getId())
                    : null;
            String inverseType = explicit != null ? explicit.getType()
                    : declarations == null ? null : declarations.getInverseChangeType();
            boolean destructive = reversibility == Reversibility.LOSSY
                    || (reversibility == Reversibility.IMPOSSIBLE && explicit != null);
            String impossibleReason = null;
            if (inverseType == null && explicit == null) {
                impossibleReason = rollbackImpossible
                        ? "the migration declares rollback/impossible=true"
                        : "the " + (change == null ? "unknown" : change.getType())
                        + " change declares no inverse";
            }
            MigrationInverseSummary inverse = new MigrationInverseSummary(inverseId, inverseType,
                    destructive, beforeImage == null ? "NONE" : beforeImage.name(), impossibleReason);

            boolean previewable = true;
            String note = null;
            if (handler instanceof IExecutionOnlyProbe && ((IExecutionOnlyProbe) handler).isExecutionOnlyProbe()) {
                previewable = false;
                note = "execution-only probe: no statement model";
            } else if (ChangeTypes.CUSTOM_CHANGE.equals(change == null ? null : change.getType())) {
                previewable = false;
                note = "customChange runs XPL: no SQL preview";
            }

            planned.add(new MigrationChangePlan(
                    change == null ? null : change.getId(),
                    change == null ? null : change.getType(), j,
                    replayClass, atomicity, reversibility, guard, inverse,
                    riskFlags(change, replayClass, atomicity, reversibility, beforeImage),
                    previewable, note, List.of()));
        }
        return planned;
    }

    private static List<MigrationRiskFlag> riskFlags(DbChangeModel change, ReplayClass replayClass,
                                                     Atomicity atomicity,
                                                     Reversibility reversibility,
                                                     BeforeImageRequirement beforeImage) {
        List<MigrationRiskFlag> flags = new ArrayList<>();
        if (change != null && (ChangeTypes.SQL.equals(change.getType())
                || ChangeTypes.SQL_FILE.equals(change.getType()))) {
            flags.add(MigrationRiskFlag.UNSAFE_SQL);
        }
        if (hasLegacyWhere(change)) {
            flags.add(MigrationRiskFlag.LEGACY_WHERE);
        }
        if (atomicity == Atomicity.MULTI_STATEMENT) {
            flags.add(MigrationRiskFlag.MULTI_STATEMENT);
        }
        if (replayClass == ReplayClass.NON_REPLAYABLE) {
            flags.add(MigrationRiskFlag.NON_REPLAYABLE);
        }
        if (replayClass == ReplayClass.MANUAL) {
            flags.add(MigrationRiskFlag.MANUAL);
        }
        if (reversibility == Reversibility.LOSSY) {
            flags.add(MigrationRiskFlag.DESTRUCTIVE_INVERSE);
        }
        if (beforeImage != null && beforeImage != BeforeImageRequirement.NONE) {
            flags.add(MigrationRiskFlag.BEFORE_IMAGE_REQUIRED);
        }
        if (flags.isEmpty()) {
            flags.add(MigrationRiskFlag.NONE);
        }
        return flags;
    }

    private static boolean hasLegacyWhere(DbChangeModel change) {
        if (change instanceof UpdateDataChange) {
            return StringHelper.isNotBlank(((UpdateDataChange) change).getWhere());
        }
        if (change instanceof DeleteDataChange) {
            return StringHelper.isNotBlank(((DeleteDataChange) change).getWhere());
        }
        return false;
    }
}

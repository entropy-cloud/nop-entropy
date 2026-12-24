/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.api.Atomicity;
import io.nop.db.migration.api.ReplayClass;
import io.nop.db.migration.api.Reversibility;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * One planned change of a migration (plan D1/M3): its identity, the handler declarations
 * (replay class, atomicity, reversibility), the declared guard and inverse summary, the
 * risk flags and, when the SQL preview was requested, the ordered preview statements.
 *
 * <p>Every key is always present; a value the change does not declare is {@code null} (or
 * {@code NONE} for the guard and risk flags). {@code previewable} is a property of the
 * change: a {@code customChange} (XPL) and an execution-only probe have no statement model,
 * so their absence is an explicit {@code NOT PREVIEWABLE} marker with a {@code note},
 * never a silent omission. The change carries no before-image content and no data value.</p>
 */
public final class MigrationChangePlan {

    private final String changeId;
    private final String changeType;
    private final int changeOrder;
    private final ReplayClass replayClass;
    private final Atomicity atomicity;
    private final Reversibility reversibility;
    private final MigrationGuardPlan guard;
    private final MigrationInverseSummary inverseSummary;
    private final List<MigrationRiskFlag> riskFlags;
    private final boolean previewable;
    private final String note;
    private final List<MigrationPreviewStatement> statements;

    public MigrationChangePlan(String changeId, String changeType, int changeOrder,
                               ReplayClass replayClass, Atomicity atomicity,
                               Reversibility reversibility, MigrationGuardPlan guard,
                               MigrationInverseSummary inverseSummary,
                               List<MigrationRiskFlag> riskFlags) {
        this(changeId, changeType, changeOrder, replayClass, atomicity, reversibility, guard,
                inverseSummary, riskFlags, true, null, List.of());
    }

    public MigrationChangePlan(String changeId, String changeType, int changeOrder,
                               ReplayClass replayClass, Atomicity atomicity,
                               Reversibility reversibility, MigrationGuardPlan guard,
                               MigrationInverseSummary inverseSummary,
                               List<MigrationRiskFlag> riskFlags, boolean previewable,
                               String note, List<MigrationPreviewStatement> statements) {
        this.changeId = changeId;
        this.changeType = changeType;
        this.changeOrder = changeOrder;
        this.replayClass = replayClass;
        this.atomicity = atomicity;
        this.reversibility = reversibility;
        this.guard = guard == null ? MigrationGuardPlan.none() : guard;
        this.inverseSummary = inverseSummary;
        List<MigrationRiskFlag> flags = riskFlags == null ? List.of() : riskFlags;
        this.riskFlags = Collections.unmodifiableList(new ArrayList<>(
                flags.isEmpty() ? List.of(MigrationRiskFlag.NONE) : flags));
        this.previewable = previewable;
        this.note = note;
        this.statements = Collections.unmodifiableList(new ArrayList<>(
                statements == null ? List.of() : statements));
    }

    /** The same declared metadata with the preview outcome attached. */
    public MigrationChangePlan withPreview(boolean previewable, String note,
                                           List<MigrationPreviewStatement> statements) {
        return new MigrationChangePlan(changeId, changeType, changeOrder, replayClass, atomicity,
                reversibility, guard, inverseSummary, riskFlags, previewable, note, statements);
    }

    public String getChangeId() {
        return changeId;
    }

    public String getChangeType() {
        return changeType;
    }

    public int getChangeOrder() {
        return changeOrder;
    }

    /** The handler replay class, or {@code null} for an unregistered change type. */
    public ReplayClass getReplayClass() {
        return replayClass;
    }

    public Atomicity getAtomicity() {
        return atomicity;
    }

    public Reversibility getReversibility() {
        return reversibility;
    }

    public MigrationGuardPlan getGuard() {
        return guard;
    }

    /** The declared inverse summary, or {@code null} when no handler declares one. */
    public MigrationInverseSummary getInverseSummary() {
        return inverseSummary;
    }

    public List<MigrationRiskFlag> getRiskFlags() {
        return riskFlags;
    }

    public boolean hasRiskFlag(MigrationRiskFlag flag) {
        return riskFlags.contains(flag);
    }

    /** Whether this change has a statement model the preview can show. */
    public boolean isPreviewable() {
        return previewable;
    }

    /** The explicit marker of a non-previewable change or a render failure, or {@code null}. */
    public String getNote() {
        return note;
    }

    /** The ordered preview statements; empty unless the SQL preview was requested. */
    public List<MigrationPreviewStatement> getStatements() {
        return statements;
    }

    /** The fixed JSON shape of D6 (all keys always present, missing values as {@code null}). */
    public java.util.Map<String, Object> toJsonMap() {
        java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
        map.put("changeId", changeId);
        map.put("changeType", changeType);
        map.put("changeOrder", changeOrder);
        map.put("replayClass", replayClass == null ? null : replayClass.name());
        map.put("atomicity", atomicity == null ? null : atomicity.name());
        map.put("reversibility", reversibility == null ? null : reversibility.name());
        map.put("guard", guard.toJsonMap());
        map.put("inverseSummary", inverseSummary == null ? null : inverseSummary.toJsonMap());
        List<String> flags = new ArrayList<>(riskFlags.size());
        for (MigrationRiskFlag flag : riskFlags) {
            flags.add(flag.name());
        }
        map.put("riskFlags", flags);
        map.put("previewable", previewable);
        map.put("note", note);
        List<java.util.Map<String, Object>> jsonStatements = new ArrayList<>(statements.size());
        for (MigrationPreviewStatement statement : statements) {
            jsonStatements.add(statement.toJsonMap());
        }
        map.put("statements", jsonStatements);
        return map;
    }

    @Override
    public String toString() {
        return changeId + " (" + changeType + ") order=" + changeOrder
                + " replayClass=" + replayClass + " atomicity=" + atomicity
                + " reversibility=" + reversibility + " guard=" + guard
                + " inverse=" + inverseSummary + " risk=" + riskFlags
                + (previewable ? "" : " NOT PREVIEWABLE: " + note)
                + (statements.isEmpty() ? "" : " statements=" + statements.size());
    }
}

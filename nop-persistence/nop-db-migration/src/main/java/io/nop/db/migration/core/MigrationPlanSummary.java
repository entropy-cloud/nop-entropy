/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * The summary vocabulary of {@code plan} (plan D1/m1): one count per {@link MigrationPlanAction}
 * (the seven views plus the explicit {@code NONE}), a separate {@code running} count
 * ({@code RUNNING} / {@code ROLLING_BACK} rows are refined out of the {@code FAILED} action, never
 * merged into {@code failed}), and the derived {@code attention} signal.
 *
 * <p>{@code blocked} counts entries whose {@code EXECUTE} action can not run because of a
 * blocking problem. {@code attention} is the union of the four attention classes
 * ({@code running}, {@code failed}, {@code blocked}, out-of-order under the {@code fail}
 * policy); the classes rarely overlap, so it usually equals their sum, but it never counts an
 * entry twice. It is a signal, not a ninth bucket.</p>
 */
public final class MigrationPlanSummary {

    private final Map<MigrationPlanAction, Integer> counts;
    private final int running;
    private final int blocked;
    private final int attention;
    private final int changes;
    private final int statements;
    private final boolean rendered;

    private MigrationPlanSummary(Map<MigrationPlanAction, Integer> counts, int running,
                                 int blocked, int attention, int changes, int statements,
                                 boolean rendered) {
        this.counts = counts;
        this.running = running;
        this.blocked = blocked;
        this.attention = attention;
        this.changes = changes;
        this.statements = statements;
        this.rendered = rendered;
    }

    /**
     * Counts one plan. Every entry lands in exactly one action bucket, except a
     * {@code RUNNING} / {@code ROLLING_BACK} entry, which lands in {@code running} instead of
     * {@code failed}.
     */
    public static MigrationPlanSummary of(List<MigrationPlanEntry> entries,
                                          MigrationOutOfOrderPolicy policy) {
        return of(entries, policy, false);
    }

    /**
     * Counts one plan. Every entry lands in exactly one action bucket, except a
     * {@code RUNNING} / {@code ROLLING_BACK} entry, which lands in {@code running} instead of
     * {@code failed}. {@code rendered} says whether the SQL preview was requested; the
     * statement count is the number of preview statements carried by the entries.
     */
    public static MigrationPlanSummary of(List<MigrationPlanEntry> entries,
                                          MigrationOutOfOrderPolicy policy, boolean rendered) {
        Map<MigrationPlanAction, Integer> counts = new EnumMap<>(MigrationPlanAction.class);
        for (MigrationPlanAction action : MigrationPlanAction.values()) {
            counts.put(action, 0);
        }
        int running = 0;
        int blocked = 0;
        int attention = 0;
        int changes = 0;
        int statements = 0;
        for (MigrationPlanEntry entry : entries) {
            boolean isRunning = entry.getState() == MigrationInfoState.RUNNING;
            if (isRunning) {
                running++;
            } else {
                counts.merge(entry.getAction(), 1, Integer::sum);
            }
            if (entry.isBlocked()) {
                blocked++;
            }
            boolean needsAttention = isRunning
                    || entry.getAction() == MigrationPlanAction.FAILED
                    || entry.isBlocked()
                    || (entry.getAction() == MigrationPlanAction.OUT_OF_ORDER
                    && policy != null && policy.isFail());
            if (needsAttention) {
                attention++;
            }
            changes += entry.getChanges().size();
            for (MigrationChangePlan change : entry.getChanges()) {
                statements += change.getStatements().size();
            }
        }
        return new MigrationPlanSummary(counts, running, blocked, attention, changes, statements,
                rendered);
    }

    public int get(MigrationPlanAction action) {
        return counts.getOrDefault(action, 0);
    }

    public int getExecute() {
        return get(MigrationPlanAction.EXECUTE);
    }

    public int getApplied() {
        return get(MigrationPlanAction.APPLIED);
    }

    public int getFailed() {
        return get(MigrationPlanAction.FAILED);
    }

    public int getMissing() {
        return get(MigrationPlanAction.MISSING);
    }

    public int getOutOfOrder() {
        return get(MigrationPlanAction.OUT_OF_ORDER);
    }

    public int getBaseline() {
        return get(MigrationPlanAction.BASELINE);
    }

    public int getIgnored() {
        return get(MigrationPlanAction.IGNORED);
    }

    public int getNone() {
        return get(MigrationPlanAction.NONE);
    }

    /** The separate count of {@code RUNNING} / {@code ROLLING_BACK} rows. */
    public int getRunning() {
        return running;
    }

    /** Entries whose {@code EXECUTE} action is blocked by a problem. */
    public int getBlocked() {
        return blocked;
    }

    /** The derived attention signal (union of running / failed / blocked / out-of-order-fail). */
    public int getAttention() {
        return attention;
    }

    public int getChanges() {
        return changes;
    }

    /** Rendered preview statements (0 when the SQL preview was not requested). */
    public int getStatements() {
        return statements;
    }

    /** Whether the SQL preview was requested for this plan. */
    public boolean isRendered() {
        return rendered;
    }

    /** The fixed JSON shape of D6 (every action key is always present). */
    public java.util.Map<String, Object> toJsonMap() {
        java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
        map.put("execute", getExecute());
        map.put("applied", getApplied());
        map.put("failed", getFailed());
        map.put("running", running);
        map.put("missing", getMissing());
        map.put("outOfOrder", getOutOfOrder());
        map.put("baseline", getBaseline());
        map.put("ignored", getIgnored());
        map.put("none", getNone());
        map.put("blocked", blocked);
        map.put("attention", attention);
        map.put("changes", changes);
        map.put("statements", statements);
        map.put("rendered", rendered);
        return map;
    }

    public String toText() {
        return "summary: execute=" + getExecute()
                + " applied=" + getApplied()
                + " failed=" + getFailed()
                + " running=" + running
                + " missing=" + getMissing()
                + " outOfOrder=" + getOutOfOrder()
                + " baseline=" + getBaseline()
                + " ignored=" + getIgnored()
                + " none=" + getNone()
                + " blocked=" + blocked
                + " attention=" + attention
                + " changes=" + changes
                + " statements=" + statements
                + " rendered=" + rendered;
    }

    @Override
    public String toString() {
        return toText();
    }
}

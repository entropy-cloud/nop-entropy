/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

/**
 * The declared inverse of one planned change (plan D1/M3): the inverse change identity when it
 * is derivable, whether it is destructive, its before-image requirement, or the impossible
 * reason.
 *
 * <p>The summary comes from the explicit {@code <rollback>} changeset or from the inverse
 * registry declarations. It never invokes an inverse generator and never reads a before-image
 * content: the plan is a declaration view, not a rollback run.</p>
 */
public final class MigrationInverseSummary {

    private final String inverseChangeId;
    private final String inverseChangeType;
    private final boolean destructive;
    private final String beforeImage;
    private final String impossibleReason;

    public MigrationInverseSummary(String inverseChangeId, String inverseChangeType,
                                   boolean destructive, String beforeImage, String impossibleReason) {
        this.inverseChangeId = inverseChangeId;
        this.inverseChangeType = inverseChangeType;
        this.destructive = destructive;
        this.beforeImage = beforeImage;
        this.impossibleReason = impossibleReason;
    }

    /** The inverse change id, or {@code null} when there is no declared inverse. */
    public String getInverseChangeId() {
        return inverseChangeId;
    }

    /** The inverse change type, or {@code null} when there is no declared inverse. */
    public String getInverseChangeType() {
        return inverseChangeType;
    }

    public boolean isDestructive() {
        return destructive;
    }

    /** The before-image requirement token ({@code NONE} / {@code STRUCTURE} / ...). */
    public String getBeforeImage() {
        return beforeImage;
    }

    /** The reason the inverse is impossible, or {@code null} when one is declared. */
    public String getImpossibleReason() {
        return impossibleReason;
    }

    public boolean isImpossible() {
        return impossibleReason != null;
    }

    /** The fixed JSON shape of D6. {@code beforeImage} is the three-valued status token, never content. */
    public java.util.Map<String, Object> toJsonMap() {
        java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
        map.put("inverseChangeId", inverseChangeId);
        map.put("inverseChangeType", inverseChangeType);
        map.put("destructive", destructive);
        map.put("beforeImage", beforeImage);
        map.put("impossibleReason", impossibleReason);
        return map;
    }

    @Override
    public String toString() {
        if (impossibleReason != null) {
            return "IMPOSSIBLE: " + impossibleReason;
        }
        return inverseChangeId + "/" + inverseChangeType
                + " destructive=" + destructive + " beforeImage=" + beforeImage;
    }
}

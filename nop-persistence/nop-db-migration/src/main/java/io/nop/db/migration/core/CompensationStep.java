/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.model.DbChangeModel;

import java.util.Objects;

/**
 * One entry of a compensation plan (plan D5/B4): a forward row and its paired inverse
 * change, fixed by stable reverse position before anything is executed.
 */
public final class CompensationStep {

    public enum Mode {
        /** The forward row is {@code ALREADY_SATISFIED}: the position is consumed, nothing runs. */
        SKIP_ALREADY_SATISFIED,
        /** The forward row is already {@code COMPENSATED}: never run its inverse again. */
        SKIP_FORWARD_COMPENSATED,
        /** The paired inverse already succeeded in an earlier compensation attempt: only mark the forward row. */
        SKIP_INVERSE_SUCCEEDED,
        /** The paired inverse is RUNNING from a crashed attempt: resolve it by the M3 branches. */
        RESOLVE_RUNNING_INVERSE,
        /** The paired inverse failed earlier: retry it in a new compensation attempt. */
        RETRY_INVERSE,
        /** Execute the inverse in a new compensation attempt. */
        EXECUTE
    }

    private final NopDbMigrationChange forwardRow;
    private final int forwardOrder;
    private final DbChangeModel inverseChange;
    private final int inverseOrder;
    private final String inverseChangeId;
    private final Mode mode;
    private final NopDbMigrationChange existingInverseRow;

    public CompensationStep(NopDbMigrationChange forwardRow, int forwardOrder,
                            DbChangeModel inverseChange, int inverseOrder,
                            Mode mode, NopDbMigrationChange existingInverseRow) {
        this.forwardRow = Objects.requireNonNull(forwardRow, "forwardRow");
        this.forwardOrder = forwardOrder;
        this.inverseChange = Objects.requireNonNull(inverseChange, "inverseChange");
        this.inverseOrder = inverseOrder;
        this.inverseChangeId = inverseChange.getId();
        this.mode = Objects.requireNonNull(mode, "mode");
        this.existingInverseRow = existingInverseRow;
    }

    public NopDbMigrationChange getForwardRow() {
        return forwardRow;
    }

    /** The forward changeset position ({@code j}). */
    public int getForwardOrder() {
        return forwardOrder;
    }

    public DbChangeModel getInverseChange() {
        return inverseChange;
    }

    /** The inverse changeset position ({@code k = n - 1 - j}). */
    public int getInverseOrder() {
        return inverseOrder;
    }

    public String getInverseChangeId() {
        return inverseChangeId;
    }

    public Mode getMode() {
        return mode;
    }

    /** The inverse row of an earlier compensation attempt this step builds on; may be null. */
    public NopDbMigrationChange getExistingInverseRow() {
        return existingInverseRow;
    }

    @Override
    public String toString() {
        return "CompensationStep{j=" + forwardOrder + ", forward=" + forwardRow.getChangeId()
                + ", k=" + inverseOrder + ", inverse=" + inverseChangeId + ", mode=" + mode
                + ", existingAttempt=" + (existingInverseRow == null ? null : existingInverseRow.getAttempt())
                + '}';
    }
}

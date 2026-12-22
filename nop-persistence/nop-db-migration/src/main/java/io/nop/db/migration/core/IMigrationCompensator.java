/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

/**
 * Execution of the inverse operations of one decided compensation plan (plan D3,
 * design 01 §四).
 *
 * <p>For each step it writes the inverse change row of its own compensation attempt
 * ({@code run_kind=ROLLBACK}, {@code apply_attempt}=the forward attempt), executes the inverse
 * change through the same renderer / handler / executor as any other change, records the
 * per-inverse state and marks the forward row {@code COMPENSATED} (or
 * {@code COMPENSATION_FAILED}). It never decides policy and never crosses into another
 * migration.</p>
 */
public interface IMigrationCompensator {

    /**
     * Executes the plan in its fixed order, stopping at the first failure.
     *
     * @throws io.nop.api.core.exceptions.NopException a typed failure carrying the failed
     *                                                change id when an inverse operation
     *                                                can not be executed
     */
    CompensationOutcome compensate(CompensationPlan plan);
}

/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

/**
 * Decision and orchestration of a failure compensation (plan D3, design 01 §四).
 *
 * <p>It consumes the residual ledger rows, the migration model, the handler declarations and
 * the policy, decides whether the successful prefix is compensable, fixes the inverse order,
 * delegates the execution to {@link IMigrationCompensator} and maps the outcome to the
 * history terminal state and to typed errors. It executes no SQL and writes no change row by
 * itself.</p>
 */
public interface IMigrationRecovery {

    /** Decides compensability of the request's successful prefix (read-only, no ledger write). */
    CompensabilityReport decide(CompensationRequest request);

    /**
     * Executes an already decided compensation through the compensator and writes the history
     * terminal state.
     *
     * @param decided the report of {@link #decide}; it must be compensable
     * @throws io.nop.api.core.exceptions.NopException a typed failure when an inverse operation
     *                                                can not be executed
     */
    CompensationOutcome recover(CompensationRequest request, CompensabilityReport decided);
}

/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The decided compensation (plan D3/D5): the ordered inverse steps (stable reverse order of
 * the successful prefix) plus the compensability evidence they were derived from.
 *
 * <p>The plan is data: {@link MigrationRecovery} decides it before any ledger write, and
 * {@link MigrationCompensator} executes it. A rejected prefix produces no plan (the typed
 * rejection carries the report).</p>
 */
public final class CompensationPlan {

    private final CompensationRequest request;
    private final CompensabilityReport report;
    private final List<CompensationStep> steps;
    private final int lastCompensationAttempt;

    public CompensationPlan(CompensationRequest request, CompensabilityReport report,
                            List<CompensationStep> steps, int lastCompensationAttempt) {
        this.request = request;
        this.report = report;
        this.steps = Collections.unmodifiableList(new ArrayList<>(steps));
        this.lastCompensationAttempt = lastCompensationAttempt;
    }

    public CompensationRequest getRequest() {
        return request;
    }

    public CompensabilityReport getReport() {
        return report;
    }

    /** The steps in execution order (highest forward position first). */
    public List<CompensationStep> getSteps() {
        return steps;
    }

    /** The highest compensation attempt already present in the ledger (0 when none). */
    public int getLastCompensationAttempt() {
        return lastCompensationAttempt;
    }

    public int getSuccessPrefixCount() {
        return steps.size();
    }

    @Override
    public String toString() {
        return "CompensationPlan{version=" + request.getVersion() + ", applyAttempt="
                + request.getApplyAttempt() + ", steps=" + steps
                + ", lastCompensationAttempt=" + lastCompensationAttempt + '}';
    }
}

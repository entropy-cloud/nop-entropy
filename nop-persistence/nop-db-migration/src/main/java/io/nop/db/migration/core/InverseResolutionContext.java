/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.api.IBeforeImageProvider;
import io.nop.orm.model.IOrmModel;

import java.util.Collections;
import java.util.Set;

/**
 * The evidence available while resolving the inverse operations of one migration
 * (plan D1/D12): the forward attempt whose before-images are addressed, the effective
 * destructive permission and the optional before-image / ORM sources.
 */
public final class InverseResolutionContext {

    private final int applyAttempt;
    private final boolean allowDestructive;
    private final IBeforeImageProvider beforeImageProvider;
    private final IOrmModel ormModel;
    private final Set<Integer> skippedPositions;

    public InverseResolutionContext(int applyAttempt, boolean allowDestructive,
                                    IBeforeImageProvider beforeImageProvider, IOrmModel ormModel) {
        this(applyAttempt, allowDestructive, beforeImageProvider, ormModel, Collections.emptySet());
    }

    /**
     * @param skippedPositions forward positions that need no inverse because their effect was
     *                         already present at apply time ({@code ALREADY_SATISFIED}), or
     *                         because a previous rollback run already compensated them
     */
    public InverseResolutionContext(int applyAttempt, boolean allowDestructive,
                                    IBeforeImageProvider beforeImageProvider, IOrmModel ormModel,
                                    Set<Integer> skippedPositions) {
        this.applyAttempt = applyAttempt;
        this.allowDestructive = allowDestructive;
        this.beforeImageProvider = beforeImageProvider;
        this.ormModel = ormModel;
        this.skippedPositions = skippedPositions == null
                ? Collections.emptySet() : Collections.unmodifiableSet(skippedPositions);
    }

    public int getApplyAttempt() {
        return applyAttempt;
    }

    public boolean isAllowDestructive() {
        return allowDestructive;
    }

    public IBeforeImageProvider getBeforeImageProvider() {
        return beforeImageProvider;
    }

    public IOrmModel getOrmModel() {
        return ormModel;
    }

    /**
     * Whether the forward position needs no inverse. A skipped position is not an inverse
     * source gap: the position was already consumed at apply time or by an earlier rollback.
     */
    public boolean isSkipped(int position) {
        return skippedPositions.contains(position);
    }
}

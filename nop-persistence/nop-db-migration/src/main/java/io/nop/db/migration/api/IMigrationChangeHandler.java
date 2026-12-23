/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.db.migration.model.DbChangeModel;

/**
 * The single contract of one change type (D1): type identity, model class,
 * static declarations, validation and rendering. Guard evaluation, inverse
 * execution and before-image capture are not part of this work item; the
 * declarations expose their contract to the later phases.
 */
public interface IMigrationChangeHandler {
    String getChangeType();

    Class<? extends AbstractComponentModel> getChangeModelClass();

    ChangeDeclarations getDeclarations();

    default HandlerKind getKind() {
        return HandlerKind.NATIVE;
    }

    /**
     * The DDL rendering source of a structural change (D3). Non-DDL changes
     * return {@link DdlRendering#notApplicable()}; every DDL handler must
     * declare whether its text comes from {@code DdlSqlCreator} or from the
     * transitional construction with its WI15 target tag.
     */
    default DdlRendering getDdlRendering() {
        return DdlRendering.notApplicable();
    }

    /**
     * The inverse generation contract of this handler (plan D1), or {@code null} exactly
     * when the declarations are {@link Reversibility#IMPOSSIBLE}.
     *
     * <p>It lives on the handler so there is no second type-to-inverse table. The registry
     * enforces the biconditional at registration time: an {@code IMPOSSIBLE} handler must
     * not provide a generator and a reversible handler must provide one.</p>
     */
    default IInverseChangeGenerator getInverseGenerator() {
        return null;
    }

    void validate(DbChangeModel change, MigrationRenderContext context);

    RenderOutcome render(DbChangeModel change, MigrationRenderContext context);

    /**
     * Evaluates the effect guard (D5). Only handlers declaring
     * {@link GuardKind#EXISTS} are asked; a handler without a guard
     * ({@link GuardKind#NONE}) is never evaluated, so "no guard" is never
     * confused with an undecidable one.
     *
     * <p>The default is "no guard implementation": the guard evaluator turns it
     * into {@link GuardResult#UNKNOWN} (an undecidable guard), never into an
     * optimistic success. A handler with a real existence guard overrides this
     * method and answers only with {@code exists*} / {@code getTableMeta}.</p>
     */
    default GuardOutcome evaluateGuard(DbChangeModel change, GuardEvaluationContext context) {
        throw new UnsupportedOperationException(
                "change type " + getChangeType() + " has no guard implementation");
    }
}

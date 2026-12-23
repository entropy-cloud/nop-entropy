/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import io.nop.db.migration.model.DbChangeModel;

/**
 * The inverse generation contract of one change handler (plan D1).
 *
 * <p>It is attached to the handler itself, so the handler table stays the single dispatch
 * source: there is no parallel inverse map to drift from it. A handler either declares
 * {@link Reversibility#IMPOSSIBLE} (no inverse type and no generator) or declares an inverse
 * type and implements this contract.</p>
 *
 * <p>The generator is a pure function: it receives the forward change model, the migration
 * identity, the captured before-image header (possibly absent) and the ORM model view
 * (possibly absent). It returns an ordinary {@link DbChangeModel} with a stable id and
 * properties; it never reads the current database, renders SQL or writes the ledger.</p>
 *
 * <p>A generation that is not possible is a typed rejection
 * ({@code ERR_DB_MIGRATION_INVERSE_NOT_GENERATABLE} with the reason and the required
 * evidence), never {@code null} and never an empty result.</p>
 */
@FunctionalInterface
public interface IInverseChangeGenerator {

    /**
     * Generates the inverse change of one forward change.
     *
     * @param context the forward change, its migration identity and the available evidence
     * @return a non-null ordinary change model whose type is the declared inverse type
     * @throws io.nop.api.core.exceptions.NopException a typed rejection when the inverse is
     *         not possible with the available evidence
     */
    DbChangeModel generate(InverseChangeContext context);
}

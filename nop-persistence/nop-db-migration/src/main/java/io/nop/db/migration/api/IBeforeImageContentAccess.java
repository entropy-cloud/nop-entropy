/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import io.nop.api.core.annotations.core.Internal;

/**
 * Internal read seam of the before-image content (plan D4/D5).
 *
 * <p>{@link IBeforeImageProvider} stays content-free: it only answers presence and kind.
 * Only an inverse generator, inside the same call, reads the content through this seam.
 * The content must never be returned to a compensator, a log, an error message or a
 * metric.</p>
 *
 * <p>A corrupt document or an unknown {@code formatVersion} is a typed failure
 * ({@code UNREADABLE}), never a best-effort parse.</p>
 */
@Internal
public interface IBeforeImageContentAccess {

    /**
     * Reads and validates the before-image document of one forward change.
     *
     * @param key the forward change's ledger identity
     * @return the parsed document, never {@code null}
     * @throws io.nop.api.core.exceptions.NopException a typed {@code UNREADABLE} failure
     *         when the content is absent, corrupt, of an unknown version or of another
     *         identity
     */
    BeforeImageDocument readDocument(BeforeImageKey key);
}

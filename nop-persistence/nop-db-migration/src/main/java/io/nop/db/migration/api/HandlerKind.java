/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

/**
 * The migration state of a handler (D1).
 *
 * <p>{@link #TRANSITIONAL} used to wrap legacy executors; the Phase 2 ratchet
 * is empty and no default handler is transitional any more. {@link #PROBE} is
 * the test-only execution seam registered by the legacy
 * {@code registerExecutor} API; it is never part of the default registry.</p>
 */
public enum HandlerKind {
    NATIVE,
    TRANSITIONAL,
    PROBE
}

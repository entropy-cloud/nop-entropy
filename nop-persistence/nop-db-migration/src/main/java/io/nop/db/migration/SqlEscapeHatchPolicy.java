/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration;

/**
 * Policy of the {@code sql} escape hatch and of legacy SQL {@code <where>}
 * predicates (D9/D14).
 *
 * <p>{@link #FORBID} is the default: using the escape hatch is a typed
 * plan-time failure, never a silent pass. {@link #ALLOW} must be explicit and
 * marks the resulting statements as unsafe for audit.</p>
 */
public enum SqlEscapeHatchPolicy {
    FORBID,
    ALLOW
}

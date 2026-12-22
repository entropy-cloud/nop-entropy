/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

/**
 * The four-valued guard result (D5, design 04 §3.1). There is no fifth value:
 * "no guard" is expressed by {@link GuardKind#NONE}, not by a result value.
 */
public enum GuardResult {
    /** The object does not exist and its absence means the effect is not reached. */
    UNSATISFIED,
    /** The effect is already reached (proven from existence or comparable metadata). */
    SATISFIED,
    /** The object exists but equivalence can not be proven (metadata is insufficient, no exception). */
    CONFLICT,
    /** Existence itself can not be decided (the platform interface is unsupported). */
    UNKNOWN
}

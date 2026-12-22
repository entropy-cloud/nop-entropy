/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

/**
 * Reversibility level of a change type (D6, design 02 §七).
 */
public enum Reversibility {
    /** The inverse restores structure and data exactly. */
    EXACT,
    /** The inverse is exact only when a before-image was captured. */
    CONDITIONAL,
    /** The inverse restores structure but not data. */
    LOSSY,
    /** No inverse exists. */
    IMPOSSIBLE
}

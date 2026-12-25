/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

/**
 * Three-value availability of a schema metadata aspect. Missing metadata is always
 * explicit; it is never silently treated as "absent"/"empty".
 */
public enum MetaAvailability {
    /**
     * The aspect was probed and the value is present.
     */
    AVAILABLE,
    /**
     * The dialect/database does not support probing this aspect. First-version provider
     * implementations may return this constant for aspects that are not yet consumed by
     * any closed loop, declared in their javadoc.
     */
    NOT_AVAILABLE,
    /**
     * The aspect could not be determined (probe failure, ambiguous answer). Never
     * conflated with {@link #NOT_AVAILABLE}.
     */
    UNKNOWN
}

/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

/**
 * What a failed startup migration does to the application start (D2):
 *
 * <ul>
 *   <li>{@link #FAIL} (default): the original typed error is rethrown and the container
 *       startup fails;</li>
 *   <li>{@link #WARN}: the failure is recorded in the startup status carrier and logged as
 *       an ERROR, and the application keeps starting.</li>
 * </ul>
 *
 * <p>The policy only covers migration <em>execution</em> failures. Configuration and
 * precheck errors (invalid values, missing locations, schema owner conflicts, lock
 * configuration) always abort the startup; see
 * {@link MigrationStartupStatus#handleFailure}.</p>
 */
public enum MigrationStartupFailPolicy {
    FAIL,
    WARN
}

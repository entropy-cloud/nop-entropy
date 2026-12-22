/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.model.DbChangeModel;

/**
 * Test-only execution seam (D7): a probe registered through the legacy
 * {@code registerExecutor} API runs at execution time and produces no
 * statements. It exists so existing tests can observe the live context; it is
 * never part of the default registry.
 */
public interface IExecutionOnlyProbe {
    /**
     * Whether this handler is actually in probe mode. A handler class may
     * implement the interface while only some instances are probes (the
     * transitional wrapper is not a probe by default).
     */
    boolean isExecutionOnlyProbe();

    void executeProbe(DbChangeModel change, MigrationContext context);
}

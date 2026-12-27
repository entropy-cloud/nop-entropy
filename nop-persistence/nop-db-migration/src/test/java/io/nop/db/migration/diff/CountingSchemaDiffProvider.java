/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.diff;

import io.nop.db.migration.api.ISchemaDiffProvider;
import io.nop.db.migration.api.SchemaDiffOptions;
import io.nop.db.migration.api.SchemaDiffResult;
import io.nop.orm.model.OrmModel;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Wiring-evidence decorator (plan 2681 Phase 4 exit criterion): counts every
 * {@link ISchemaDiffProvider#diff} call so the closed-loop test can prove the semantic
 * SPI is really on the chain, not bypassed.
 */
public class CountingSchemaDiffProvider implements ISchemaDiffProvider {

    private final ISchemaDiffProvider delegate;
    private final AtomicInteger calls = new AtomicInteger();

    public CountingSchemaDiffProvider(ISchemaDiffProvider delegate) {
        this.delegate = delegate;
    }

    @Override
    public SchemaDiffResult diff(OrmModel oldModel, OrmModel newModel, SchemaDiffOptions options) {
        calls.incrementAndGet();
        return delegate.diff(oldModel, newModel, options);
    }

    public int getCalls() {
        return calls.get();
    }
}

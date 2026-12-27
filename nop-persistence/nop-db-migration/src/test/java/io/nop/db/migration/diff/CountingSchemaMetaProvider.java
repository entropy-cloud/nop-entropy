/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.diff;

import io.nop.db.migration.api.ISchemaMetaProvider;
import io.nop.db.migration.api.MetaValue;
import io.nop.db.migration.api.SchemaColumnMeta;
import io.nop.db.migration.api.SchemaForeignKeyMeta;
import io.nop.db.migration.api.SchemaIndexMeta;
import io.nop.db.migration.api.SchemaTableMeta;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Wiring-evidence decorator (plan 2681 Phase 4 exit criterion): counts the
 * {@link ISchemaMetaProvider} answers consumed by {@link H2SchemaProjector} so the
 * closed-loop test can prove the meta SPI is really on the drift chain.
 */
public class CountingSchemaMetaProvider implements ISchemaMetaProvider {

    private final ISchemaMetaProvider delegate;
    final AtomicInteger tableCalls = new AtomicInteger();
    final AtomicInteger columnCalls = new AtomicInteger();
    final AtomicInteger indexCalls = new AtomicInteger();

    public CountingSchemaMetaProvider(ISchemaMetaProvider delegate) {
        this.delegate = delegate;
    }

    @Override
    public MetaValue<SchemaTableMeta> getTableMeta(String querySpace, String tableName) {
        tableCalls.incrementAndGet();
        return delegate.getTableMeta(querySpace, tableName);
    }

    @Override
    public MetaValue<List<SchemaColumnMeta>> getColumnMetas(String querySpace, String tableName) {
        columnCalls.incrementAndGet();
        return delegate.getColumnMetas(querySpace, tableName);
    }

    @Override
    public MetaValue<List<SchemaIndexMeta>> getIndexMetas(String querySpace, String tableName) {
        indexCalls.incrementAndGet();
        return delegate.getIndexMetas(querySpace, tableName);
    }

    @Override
    public MetaValue<List<SchemaForeignKeyMeta>> getForeignKeyMetas(String querySpace, String tableName) {
        return delegate.getForeignKeyMetas(querySpace, tableName);
    }

    @Override
    public MetaValue<String> getViewDefinition(String querySpace, String viewName) {
        return delegate.getViewDefinition(querySpace, viewName);
    }

    @Override
    public MetaValue<List<String>> getSequenceNames(String querySpace) {
        return delegate.getSequenceNames(querySpace);
    }

    public int getColumnCalls() {
        return columnCalls.get();
    }

    public int getIndexCalls() {
        return indexCalls.get();
    }
}

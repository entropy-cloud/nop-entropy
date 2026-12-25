/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import java.util.List;

/**
 * Recovered metadata of one index: uniqueness, column order and (when the dialect
 * exposes it) the index method. Every aspect is individually three-valued.
 */
public final class SchemaIndexMeta {
    private final String indexName;
    private final MetaValue<Boolean> unique;
    private final MetaValue<List<String>> columnNames;
    private final MetaValue<String> indexMethod;

    public SchemaIndexMeta(String indexName, MetaValue<Boolean> unique,
                           MetaValue<List<String>> columnNames, MetaValue<String> indexMethod) {
        this.indexName = indexName;
        this.unique = unique;
        this.columnNames = columnNames;
        this.indexMethod = indexMethod;
    }

    public String getIndexName() {
        return indexName;
    }

    public MetaValue<Boolean> getUnique() {
        return unique;
    }

    public MetaValue<List<String>> getColumnNames() {
        return columnNames;
    }

    public MetaValue<String> getIndexMethod() {
        return indexMethod;
    }
}

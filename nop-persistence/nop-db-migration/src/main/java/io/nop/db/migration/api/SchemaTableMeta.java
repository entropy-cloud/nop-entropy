/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

/**
 * Recovered metadata of one table. Presence of the table itself is carried by the
 * {@link MetaValue} wrapping this object in
 * {@link ISchemaMetaProvider#getTableMeta}.
 */
public final class SchemaTableMeta {
    private final String tableName;

    public SchemaTableMeta(String tableName) {
        this.tableName = tableName;
    }

    public String getTableName() {
        return tableName;
    }
}

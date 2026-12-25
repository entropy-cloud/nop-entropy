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
 * Recovered metadata of one foreign key: the referencing columns and the referenced
 * table/columns. Not consumed by any closed loop in the first version; provider
 * implementations may ship a {@code NOT_AVAILABLE} constant for it (declared in their
 * javadoc), which the three-value semantics keep explicit.
 */
public final class SchemaForeignKeyMeta {
    private final String constraintName;
    private final MetaValue<List<String>> columnNames;
    private final MetaValue<String> referencedTableName;
    private final MetaValue<List<String>> referencedColumnNames;

    public SchemaForeignKeyMeta(String constraintName, MetaValue<List<String>> columnNames,
                                MetaValue<String> referencedTableName,
                                MetaValue<List<String>> referencedColumnNames) {
        this.constraintName = constraintName;
        this.columnNames = columnNames;
        this.referencedTableName = referencedTableName;
        this.referencedColumnNames = referencedColumnNames;
    }

    public String getConstraintName() {
        return constraintName;
    }

    public MetaValue<List<String>> getColumnNames() {
        return columnNames;
    }

    public MetaValue<String> getReferencedTableName() {
        return referencedTableName;
    }

    public MetaValue<List<String>> getReferencedColumnNames() {
        return referencedColumnNames;
    }
}

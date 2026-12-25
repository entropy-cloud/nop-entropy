/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import io.nop.commons.type.StdSqlType;

/**
 * Recovered per-aspect metadata of one column. Every aspect is individually
 * three-valued: aspects that the dialect cannot recover are
 * {@code NOT_AVAILABLE}/{@code UNKNOWN}, never silently defaulted.
 */
public final class SchemaColumnMeta {
    private final String columnName;
    private final MetaValue<StdSqlType> sqlType;
    private final MetaValue<Integer> precision;
    private final MetaValue<Integer> scale;
    private final MetaValue<Boolean> nullable;
    private final MetaValue<String> defaultValue;
    private final MetaValue<String> comment;
    private final MetaValue<Boolean> primaryKeyMember;

    public SchemaColumnMeta(String columnName, MetaValue<StdSqlType> sqlType,
                            MetaValue<Integer> precision, MetaValue<Integer> scale,
                            MetaValue<Boolean> nullable, MetaValue<String> defaultValue,
                            MetaValue<String> comment, MetaValue<Boolean> primaryKeyMember) {
        this.columnName = columnName;
        this.sqlType = sqlType;
        this.precision = precision;
        this.scale = scale;
        this.nullable = nullable;
        this.defaultValue = defaultValue;
        this.comment = comment;
        this.primaryKeyMember = primaryKeyMember;
    }

    public String getColumnName() {
        return columnName;
    }

    public MetaValue<StdSqlType> getSqlType() {
        return sqlType;
    }

    public MetaValue<Integer> getPrecision() {
        return precision;
    }

    public MetaValue<Integer> getScale() {
        return scale;
    }

    public MetaValue<Boolean> getNullable() {
        return nullable;
    }

    public MetaValue<String> getDefaultValue() {
        return defaultValue;
    }

    public MetaValue<String> getComment() {
        return comment;
    }

    public MetaValue<Boolean> getPrimaryKeyMember() {
        return primaryKeyMember;
    }
}

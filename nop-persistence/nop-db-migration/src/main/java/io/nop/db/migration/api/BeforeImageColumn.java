/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import io.nop.commons.type.StdSqlType;

import java.util.Objects;

/**
 * One logical column of a captured data row (plan D4): its logical name and the SQL type
 * the value was read as. Only scalar types the ORM metadata can express are captured.
 */
public final class BeforeImageColumn {

    private final String name;
    private final String code;
    private final StdSqlType stdSqlType;

    public BeforeImageColumn(String name, String code, StdSqlType stdSqlType) {
        this.name = Objects.requireNonNull(name, "name");
        this.code = Objects.requireNonNull(code, "code");
        this.stdSqlType = Objects.requireNonNull(stdSqlType, "stdSqlType");
    }

    /** The logical ORM property name (used to pair the image with the forward change). */
    public String getName() {
        return name;
    }

    /** The physical column code of the ORM model (used for the rendered DML identifiers). */
    public String getCode() {
        return code;
    }

    public StdSqlType getStdSqlType() {
        return stdSqlType;
    }

    @Override
    public String toString() {
        return "BeforeImageColumn{" + name + "/" + code + ":" + stdSqlType + '}';
    }
}

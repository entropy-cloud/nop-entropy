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
 * One typed cell of a captured data row (plan D4).
 *
 * <p>The value is kept as its lossless textual encoding: DECIMAL keeps its decimal
 * digits, TIMESTAMP its ISO-8601 form, and a SQL {@code NULL} is explicit
 * ({@link #isNull()}), never an absent entry. The {@link StdSqlType} travels with the value
 * so a later inverse can re-bind it without guessing.</p>
 */
public final class BeforeImageValue {

    private final StdSqlType stdSqlType;
    private final String value;

    public BeforeImageValue(StdSqlType stdSqlType, String value) {
        this.stdSqlType = Objects.requireNonNull(stdSqlType, "stdSqlType");
        this.value = value;
    }

    public StdSqlType getStdSqlType() {
        return stdSqlType;
    }

    /** The textual value, or {@code null} for a SQL NULL. */
    public String getValue() {
        return value;
    }

    public boolean isNull() {
        return value == null;
    }

    @Override
    public String toString() {
        // never the value: a data row may contain sensitive content
        return "BeforeImageValue{" + stdSqlType + (value == null ? ", null" : ", present") + '}';
    }
}

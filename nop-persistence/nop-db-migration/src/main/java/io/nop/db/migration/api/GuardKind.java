/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

/**
 * What kind of effect guard a change handler derives (D5).
 *
 * <p>{@link #NONE} means "there is no guard"; it is not the same as an
 * {@code UNKNOWN} result, which means "a guard exists but could not be
 * evaluated". Both must never be treated as replayable evidence.</p>
 */
public enum GuardKind {
    /** No guard: the handler can not prove the effect from platform metadata. */
    NONE,
    /** Existence guard: evaluated only through {@code IJdbcTemplate.exists*} / {@code getTableMeta}. */
    EXISTS
}

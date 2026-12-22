/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

/**
 * Atomicity floor declared by a handler (D6): the effective value is the max of
 * this floor and the actual statement count.
 */
public enum Atomicity {
    SINGLE_STATEMENT,
    MULTI_STATEMENT;

    public Atomicity max(Atomicity other) {
        if (other == null) {
            return this;
        }
        return this.ordinal() >= other.ordinal() ? this : other;
    }
}

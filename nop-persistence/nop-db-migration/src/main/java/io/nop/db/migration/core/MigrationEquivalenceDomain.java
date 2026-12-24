/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

/**
 * The statement-equivalence domain of one dry-run entry (plan D12/B1): {@code IN} means the
 * dry-run statement sequence of the entry is provably identical to what the real execution
 * will send; {@code OUT} means an exclusion category applies and no equivalence is claimed
 * (the entry is still previewed, with {@code equivalenceReason} naming the category).
 */
public enum MigrationEquivalenceDomain {
    /** The previewed statements equal the real execution statement by statement (D12 test). */
    IN,
    /** An exclusion category (a/b/c/d of plan D12) applies; no equivalence is claimed. */
    OUT
}

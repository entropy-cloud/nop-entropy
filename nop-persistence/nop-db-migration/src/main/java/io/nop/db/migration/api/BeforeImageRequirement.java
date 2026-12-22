/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

/**
 * What a handler needs captured before execution to make its inverse possible
 * (D6). It is a declaration only in this work item; capture belongs to WI11.
 */
public enum BeforeImageRequirement {
    NONE,
    STRUCTURE,
    DATA,
    STRUCTURE_AND_DATA
}

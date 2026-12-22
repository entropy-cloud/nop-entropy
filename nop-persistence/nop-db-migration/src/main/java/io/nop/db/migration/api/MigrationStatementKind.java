/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

/**
 * The exactly four statement kinds of design 03 §4.1 (D2). This work item
 * only produces {@link #DDL}, {@link #DML} and {@link #ESCAPE_HATCH};
 * {@link #EQL} has no producer before WI18.
 */
public enum MigrationStatementKind {
    DDL,
    EQL,
    DML,
    ESCAPE_HATCH
}

/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

/**
 * The statement kinds of design 03 §4.1 (D2). {@code loadData} (v3 WI1) is
 * rendered as its own {@link #LOAD_DATA} kind: unlike a SQL literal it is executed
 * by streaming the source CSV through the same escaping renderer.
 */
public enum MigrationStatementKind {
    DDL,
    EQL,
    DML,
    ESCAPE_HATCH,
    LOAD_DATA,
    SQL_FILE
}

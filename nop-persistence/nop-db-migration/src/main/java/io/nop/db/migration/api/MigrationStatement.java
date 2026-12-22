/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

/**
 * The single intermediate representation shared by preview and execution
 * (A9, D2). A statement is pure data: it never carries an executor, a lambda,
 * a renderer, a connection or an execution callback.
 */
public abstract class MigrationStatement {
    public abstract MigrationStatementKind getKind();
}

/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

/**
 * Creates the command-level lock of one writing entry. {@code migrate}, {@code rollback} and
 * {@code upgrade-ledger} share the same factory type, so no entry can construct its own lock
 * semantics (D8).
 */
public interface IMigrationLockFactory {

    /**
     * Creates the lock of one command. The carrier is already resolved; implementations never
     * select or switch it.
     */
    IMigrationLock newCommandLock();
}

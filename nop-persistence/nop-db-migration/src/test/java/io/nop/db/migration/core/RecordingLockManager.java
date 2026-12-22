/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.commons.concurrent.lock.IResourceLock;
import io.nop.commons.concurrent.lock.IResourceLockManager;
import io.nop.commons.concurrent.lock.IResourceLockState;
import jakarta.annotation.Nonnull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Lock manager that must not be used: every access is recorded and then fails loudly. A test
 * asserting {@code calls} stays empty proves the command did not touch the manager (for
 * example when the guard-table carrier is selected explicitly).
 */
class RecordingLockManager implements IResourceLockManager {

    final List<String> calls = Collections.synchronizedList(new ArrayList<>());

    @Override
    public long getDefaultWaitTime() {
        calls.add("getDefaultWaitTime");
        return 0;
    }

    @Override
    public long getDefaultLeaseTime() {
        calls.add("getDefaultLeaseTime");
        return 0;
    }

    @Override
    public IResourceLock getLock(@Nonnull String resourceId, String holderId) {
        calls.add("getLock:" + resourceId);
        throw new IllegalStateException("the lock manager must not be used: " + resourceId);
    }

    @Override
    public IResourceLockState getLockState(@Nonnull String resourceId) {
        calls.add("getLockState:" + resourceId);
        throw new IllegalStateException("the lock manager must not be used: " + resourceId);
    }

    @Override
    public boolean forceUnlock(String resourceId) {
        calls.add("forceUnlock:" + resourceId);
        throw new IllegalStateException("the lock manager must not be used: " + resourceId);
    }
}

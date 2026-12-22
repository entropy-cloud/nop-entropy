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
import io.nop.commons.concurrent.lock.impl.IResourceLockManagerImplementor;
import io.nop.commons.concurrent.lock.impl.ResourceLock;
import io.nop.commons.concurrent.lock.impl.ResourceLockState;
import jakarta.annotation.Nonnull;

/**
 * Test-only lock manager that never excludes: every acquisition succeeds immediately.
 *
 * <p>Used by the concurrency-fencing cases that must let two participants enter at the same
 * time: they verify the fencing second line of defense, so the command-level migration lock
 * is deliberately isolated. The command lock's own concurrency evidence is WI4's two-process
 * case.</p>
 */
public class NonExcludingLockManager implements IResourceLockManager, IResourceLockManagerImplementor {

    @Override
    public long getDefaultWaitTime() {
        return 0;
    }

    @Override
    public long getDefaultLeaseTime() {
        return 0;
    }

    @Override
    public IResourceLock getLock(@Nonnull String resourceId, String holderId) {
        return new ResourceLock(this, resourceId, holderId, 0, 0);
    }

    @Override
    public IResourceLockState getLockState(@Nonnull String resourceId) {
        return null;
    }

    @Override
    public boolean forceUnlock(String resourceId) {
        return false;
    }

    @Override
    public IResourceLockState tryLockWithLease(String resourceId, String lockerId,
                                              long waitTime, long leaseTime, String lockReason) {
        ResourceLockState state = new ResourceLockState();
        state.setResourceId(resourceId);
        state.setLockerId(lockerId);
        state.setLockReason(lockReason);
        return state;
    }

    @Override
    public boolean tryResetLease(IResourceLockState lock, long leaseTime) {
        return true;
    }

    @Override
    public boolean isHoldingLock(IResourceLockState lock) {
        return true;
    }

    @Override
    public void releaseLock(IResourceLockState lock) {
    }
}

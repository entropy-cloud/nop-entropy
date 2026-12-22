/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The set of leases a command currently holds (D6): the whole-command lock plus every inner
 * guard acquired meanwhile. Registration, deregistration and renewal all synchronize on one
 * monitor, so a handle that is being released is never renewed (and a renewal never races a
 * deregistration).
 *
 * <p>The monitor is the handle lock of the command: renewal of every registered handle and the
 * identity check at a change boundary run under it. Two places accept a bounded wait instead
 * of blocking forever, because a renewal stuck in a database call must not hang the command:
 * {@link #unregisterBounded} during release and {@link #findNotHolding} during a boundary
 * check. Both log or fail visibly, they never silently skip.</p>
 */
public final class MigrationLeaseRegistry {

    private static final Logger LOG = LoggerFactory.getLogger(MigrationLeaseRegistry.class);

    private final ReentrantLock monitor = new ReentrantLock();
    private final Set<IMigrationLockHandle> leases = new LinkedHashSet<>();

    /**
     * Registers a held lease. Registering an already released or already registered lease is
     * a programming error and fails loudly.
     */
    public void register(IMigrationLockHandle lease) {
        if (lease == null) {
            throw new IllegalArgumentException("lease must not be null");
        }
        monitor.lock();
        try {
            if (!lease.isHeld()) {
                throw new IllegalStateException("cannot register a lease that is not held: " + lease);
            }
            if (!leases.add(lease)) {
                throw new IllegalStateException("lease is already registered: " + lease);
            }
            if (lease instanceof AbstractMigrationLockHandle) {
                ((AbstractMigrationLockHandle) lease).attachRegistry(this);
            }
        } finally {
            monitor.unlock();
        }
    }

    /**
     * Removes a lease before it is released. Idempotent: a lease that is not registered (for
     * example one already dropped after a lost renewal) is ignored.
     */
    public boolean unregister(IMigrationLockHandle lease) {
        if (lease == null) {
            return false;
        }
        monitor.lock();
        try {
            return leases.remove(lease);
        } finally {
            monitor.unlock();
        }
    }

    /**
     * Bounded form of {@link #unregister(IMigrationLockHandle)} used by the release path: if
     * the renewal still holds the monitor after {@code timeoutMillis}, the lease stays in the
     * set, a warning is logged and the release continues (the handle is already in
     * {@code RELEASING}, so a later renewal can not resurrect it).
     */
    public boolean unregisterBounded(IMigrationLockHandle lease, long timeoutMillis) {
        if (lease == null) {
            return false;
        }
        boolean locked;
        try {
            locked = monitor.tryLock(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOG.warn("nop.db-migration.lease-unregister-interrupted: lease={}", lease);
            return false;
        }
        if (!locked) {
            LOG.warn("nop.db-migration.lease-unregister-timeout: the renewal still holds the lease monitor "
                    + "after {}ms; the release continues and the lease is abandoned: {}", timeoutMillis, lease);
            return false;
        }
        try {
            return leases.remove(lease);
        } finally {
            monitor.unlock();
        }
    }

    /**
     * Renews every registered lease under the registry monitor. Stops at the first lost lease:
     * the command is aborted, renewing the rest is pointless.
     */
    public RenewalOutcome renewAllWithOutcome() {
        monitor.lock();
        try {
            Iterator<IMigrationLockHandle> it = leases.iterator();
            while (it.hasNext()) {
                IMigrationLockHandle lease = it.next();
                try {
                    if (!lease.renew()) {
                        it.remove();
                        return RenewalOutcome.lost(lease, lostCauseOf(lease));
                    }
                } catch (RuntimeException e) {
                    it.remove();
                    return RenewalOutcome.lost(lease, e);
                }
            }
            return RenewalOutcome.held();
        } finally {
            monitor.unlock();
        }
    }

    /**
     * @return {@code true} when all leases are still held; a lost lease is removed from the
     *         set and reported as {@code false}
     */
    public boolean renewAll() {
        return renewAllWithOutcome().isAllHeld();
    }

    /**
     * Identity check at a change boundary: returns the first lease that reports (twice in a
     * row: a single {@code false} is confirmed before it is treated as lost) that it no longer
     * holds the lock, or {@code null} when every lease is still held.
     *
     * @throws IllegalStateException when the renewal holds the monitor longer than the bound
     */
    public IMigrationLockHandle findNotHolding(long timeoutMillis) {
        boolean locked;
        try {
            locked = monitor.tryLock(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for the lease monitor", e);
        }
        if (!locked) {
            throw new IllegalStateException("the renewal held the lease monitor for more than "
                    + timeoutMillis + "ms; the lock ownership can not be verified");
        }
        try {
            for (IMigrationLockHandle lease : leases) {
                // second confirmation: only a repeated false is a lost lease
                if (!lease.isHoldingLock() && !lease.isHoldingLock()) {
                    return lease;
                }
            }
            return null;
        } finally {
            monitor.unlock();
        }
    }

    public boolean contains(IMigrationLockHandle lease) {
        monitor.lock();
        try {
            return leases.contains(lease);
        } finally {
            monitor.unlock();
        }
    }

    public int size() {
        monitor.lock();
        try {
            return leases.size();
        } finally {
            monitor.unlock();
        }
    }

    public boolean isEmpty() {
        return size() == 0;
    }

    private static Throwable lostCauseOf(IMigrationLockHandle lease) {
        return lease instanceof AbstractMigrationLockHandle
                ? ((AbstractMigrationLockHandle) lease).getLostCause() : null;
    }

    /**
     * Result of one renewal round: either every lease is still held, or the first lost lease
     * together with its cause (an exception or the {@code LOCK_LOST} error built by the handle).
     */
    public static final class RenewalOutcome {
        private static final RenewalOutcome HELD = new RenewalOutcome(true, null, null);

        private final boolean allHeld;
        private final IMigrationLockHandle lostHandle;
        private final Throwable cause;

        private RenewalOutcome(boolean allHeld, IMigrationLockHandle lostHandle, Throwable cause) {
            this.allHeld = allHeld;
            this.lostHandle = lostHandle;
            this.cause = cause;
        }

        static RenewalOutcome held() {
            return HELD;
        }

        static RenewalOutcome lost(IMigrationLockHandle lostHandle, Throwable cause) {
            return new RenewalOutcome(false, lostHandle, cause);
        }

        public boolean isAllHeld() {
            return allHeld;
        }

        public IMigrationLockHandle getLostHandle() {
            return lostHandle;
        }

        public Throwable getCause() {
            return cause;
        }
    }
}

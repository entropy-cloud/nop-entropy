/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

/**
 * A lease handle of one acquired command lock (D1/D6).
 *
 * <p>Lifecycle of one handle: {@link #renew()} keeps the lease alive and returns
 * {@code false} as soon as the lease is no longer held (that is the "lost" signal, not an
 * exception); {@link #release()} gives the lease back exactly once and is idempotent.</p>
 *
 * <p>The automatic renewal thread and the full {@code HELD -> RELEASING -> RELEASED}
 * registration state machine are delivered by the renewal phase; this phase defines the
 * explicit semantics the later phases build on.</p>
 */
public interface IMigrationLockHandle {

    /**
     * The locked resource, {@code db-migration/<querySpace>}.
     */
    String getResourceId();

    /**
     * This process instance's holder identity, {@code db-migration:<pid>#<uuid8>} (at most
     * 100 characters, the platform lock holder column precision).
     */
    String getHolderId();

    /**
     * Whether this handle still owns the lease locally (not released). A leased carrier may
     * still have expired it: {@link #renew()} is the authoritative check.
     */
    boolean isHeld();

    /**
     * Whether the carrier still owns the lease (D6): the platform lock still holds it, or the
     * guard row still carries this handle's owner and fencing version. This is the synchronous
     * identity check performed at every change boundary: a {@code false} means the command must
     * stop, and a single {@code false} is confirmed a second time before it is treated as lost.
     *
     * <p>It never throws for a lost lease; a carrier/query failure is a typed exception.</p>
     */
    boolean isHoldingLock();

    /**
     * Extends the lease (or verifies ownership for a carrier without lease).
     *
     * @return {@code false} when the lease is already lost; callers must abort the command
     */
    boolean renew();

    /**
     * Releases the lease. Idempotent; a release failure is logged and never masks the
     * command result (an expired lease is recoverable).
     */
    void release();
}

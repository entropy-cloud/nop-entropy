/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.dao.jdbc.datasource.ReadWriteHint;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Recording test double of the command lock: it records acquire / renew / release with the
 * resource name and the executing thread, can fail acquisition with a given exception, and can
 * probe command-visible state at release time (to prove the work happened before release).
 */
class RecordingMigrationLock implements IMigrationLock {

    static final class Event {
        final String action;
        final String resourceId;
        final String thread;

        Event(String action, String resourceId, String thread) {
            this.action = action;
            this.resourceId = resourceId;
            this.thread = thread;
        }
    }

    private final MigrationLockProvider provider;
    private final NopException acquireFailure;
    private final Supplier<Object> releaseProbe;
    private final long leaseTimeMillis;
    private final MigrationLeaseRegistry leaseRegistry = new MigrationLeaseRegistry();

    final List<Event> events = Collections.synchronizedList(new ArrayList<>());
    final List<Object> releaseProbes = Collections.synchronizedList(new ArrayList<>());
    final List<ReadWriteHint.Hint> renewHints = Collections.synchronizedList(new ArrayList<>());
    final AtomicInteger holdingChecks = new AtomicInteger();

    private volatile boolean held;

    RecordingMigrationLock(MigrationLockProvider provider) {
        this(provider, null, null, MigrationLockConfig.DEFAULT_LEASE_TIME_MILLIS);
    }

    RecordingMigrationLock(MigrationLockProvider provider, NopException acquireFailure,
                           Supplier<Object> releaseProbe) {
        this(provider, acquireFailure, releaseProbe, MigrationLockConfig.DEFAULT_LEASE_TIME_MILLIS);
    }

    RecordingMigrationLock(MigrationLockProvider provider, NopException acquireFailure,
                           Supplier<Object> releaseProbe, long leaseTimeMillis) {
        this.provider = provider;
        this.acquireFailure = acquireFailure;
        this.releaseProbe = releaseProbe;
        this.leaseTimeMillis = leaseTimeMillis;
    }

    @Override
    public MigrationLockProvider getProvider() {
        return provider;
    }

    @Override
    public MigrationLeaseRegistry getLeaseRegistry() {
        return leaseRegistry;
    }

    @Override
    public long getLeaseTimeMillis() {
        return leaseTimeMillis;
    }

    @Override
    public IMigrationLockHandle acquire(String querySpace) {
        String resourceId = IMigrationLock.resourceId(querySpace);
        String thread = Thread.currentThread().getName();
        if (acquireFailure != null) {
            events.add(new Event("acquire-failed", resourceId, thread));
            throw acquireFailure;
        }
        events.add(new Event("acquire", resourceId, thread));
        held = true;
        IMigrationLockHandle handle = new IMigrationLockHandle() {
            @Override
            public String getResourceId() {
                return resourceId;
            }

            @Override
            public String getHolderId() {
                return "recording-holder";
            }

            @Override
            public boolean isHeld() {
                return held;
            }

            @Override
            public boolean isHoldingLock() {
                holdingChecks.incrementAndGet();
                return held;
            }

            @Override
            public boolean renew() {
                events.add(new Event("renew", resourceId, Thread.currentThread().getName()));
                renewHints.add(ReadWriteHint.currentHint());
                return held;
            }

            @Override
            public void release() {
                if (!held) {
                    return;
                }
                leaseRegistry.unregister(this);
                if (releaseProbe != null) {
                    releaseProbes.add(releaseProbe.get());
                }
                held = false;
                events.add(new Event("release", resourceId, Thread.currentThread().getName()));
            }
        };
        leaseRegistry.register(handle);
        return handle;
    }

    List<String> actions() {
        synchronized (events) {
            return events.stream().map(event -> event.action).collect(Collectors.toList());
        }
    }

    List<Event> events() {
        synchronized (events) {
            return new ArrayList<>(events);
        }
    }
}

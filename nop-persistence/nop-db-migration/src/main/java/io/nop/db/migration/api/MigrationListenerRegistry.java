/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The registration face of the migration observability SPI (plan 2682 WI20 D1): engine-level
 * add/remove of listeners. Thread-safe; each publish uses an immutable snapshot of the current
 * listeners, so a concurrent add/remove never affects an in-flight publish.
 *
 * <p>Default behavior when no listener is registered: the publisher falls back to the default
 * SLF4J implementation ({@link Slf4jMigrationEventListener}), so every event type stays
 * observable — there is no "no listener, skip publishing" branch.</p>
 */
public final class MigrationListenerRegistry {

    private final List<IMigrationEventListener> listeners = new ArrayList<>();

    /** Adds a listener; null is a typed rejection. De-duplication is the caller's duty. */
    public synchronized void addListener(IMigrationEventListener listener) {
        if (listener == null) {
            throw new IllegalArgumentException("migration event listener must not be null");
        }
        listeners.add(listener);
    }

    /** Removes a previously added listener; removing an unknown listener is a no-op. */
    public synchronized void removeListener(IMigrationEventListener listener) {
        listeners.remove(listener);
    }

    /** An immutable snapshot of the currently registered listeners. */
    public synchronized List<IMigrationEventListener> getListeners() {
        return Collections.unmodifiableList(new ArrayList<>(listeners));
    }

    /** True when no listener is registered (the publisher then uses the default SLF4J face). */
    public synchronized boolean isEmpty() {
        return listeners.isEmpty();
    }
}

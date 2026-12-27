/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.List;

/**
 * The single publish seam of the migration observability SPI (plan 2682 WI20 D1/F3). Phase 2
 * wires every frozen publish point (mapping appendix F3) through instances of this class.
 *
 * <p>Hard contract (D1, lead-adjudicated):</p>
 * <ul>
 * <li>Delivery is synchronous on the engine's calling thread, in listener registration order,
 * exactly once per event occurrence.</li>
 * <li>Any {@link Throwable} thrown by a listener is caught here, recorded as a degraded audit
 * log line, and never propagates: a broken listener can never change a migration result. The
 * degraded record carries the listener identity and the exception class name only — exception
 * <em>messages</em> may carry data values and are therefore not logged (the D3 sensitive-value
 * ban).</li>
 * <li>With no listener registered, events go to the default SLF4J face
 * ({@link Slf4jMigrationEventListener}): there is no "no listener, skip publishing" branch.</li>
 * </ul>
 */
public final class MigrationEventPublisher {

    private static final Logger LOG = LoggerFactory.getLogger(MigrationEventPublisher.class);

    private final MigrationListenerRegistry registry;

    public MigrationEventPublisher(MigrationListenerRegistry registry) {
        if (registry == null) {
            throw new IllegalArgumentException("migration listener registry must not be null");
        }
        this.registry = registry;
    }

    /** The registry this publisher reads its listeners from. */
    public MigrationListenerRegistry getRegistry() {
        return registry;
    }

    /**
     * Publishes one event synchronously to all registered listeners (or to the default SLF4J
     * face when none is registered). Never throws; a null event is a typed rejection before any
     * listener runs.
     */
    public void publish(MigrationEvent event) {
        if (event == null) {
            throw new IllegalArgumentException("migration event must not be null");
        }
        List<IMigrationEventListener> snapshot = registry.isEmpty()
                ? Collections.singletonList(Slf4jMigrationEventListener.INSTANCE)
                : registry.getListeners();
        for (IMigrationEventListener listener : snapshot) {
            try {
                listener.onMigrationEvent(event);
            } catch (Throwable listenerFailure) {
                LOG.warn("nop.db.migration.event-listener-degraded: listener={}, errorType={} "
                                + "- the migration result is unaffected",
                        listener.getClass().getName(), listenerFailure.getClass().getName());
            }
        }
    }
}

/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

/**
 * The listener contract of the migration observability SPI (plan 2682 WI20 D1).
 *
 * <p>Hard contract (D1, lead-adjudicated):</p>
 * <ul>
 * <li>Delivery is <b>synchronous</b>, on the engine's calling thread, exactly once per
 * migration state edge, in engine publish order. No queue, no replay, no merge.</li>
 * <li>A listener must never affect the migration result: the publisher catches any
 * {@link Throwable} a listener throws, writes a degraded audit record and continues. A
 * listener therefore may not rely on exceptions to signal anything.</li>
 * <li>The caller must not retain references to the event; payloads are immutable but the
 * engine may reuse builder instances internally.</li>
 * </ul>
 */
public interface IMigrationEventListener {

    /**
     * Receives one migration event. Any exception (including {@link Error}) is caught by the
     * publisher and never propagates to the migration execution.
     *
     * @param event the immutable event payload
     */
    void onMigrationEvent(MigrationEvent event);
}

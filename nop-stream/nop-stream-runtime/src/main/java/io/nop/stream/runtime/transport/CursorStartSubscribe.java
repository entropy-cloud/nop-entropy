/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.transport;

import io.nop.api.core.message.IMessageConsumer;
import io.nop.api.core.message.IMessageSubscription;

/**
 * Parallel2Pc recovery protocol (2026-11-29 residual fix): a queue message
 * service whose subscriptions can START at an explicit durable cursor.
 * Implemented by {@code PollingJdbcMessageService}; consumed by
 * {@code RemoteInputChannel} when a recovery redeploy activates its deferred
 * subscription with the checkpointed per-channel consumption cursor, so the
 * durable queue replays exactly the post-cut backlog once.
 *
 * <p>Runtime-internal seam — the platform {@code IMessageService} API
 * (nop-api-core, a protected area) is deliberately unchanged; backends without
 * cursor-addressable logs never implement it, and the channel then falls back
 * to the legacy from-start subscription (logged, at-least-once fencing
 * behavior unchanged).
 */
public interface CursorStartSubscribe {

    /**
     * Subscribes {@code listener} to {@code topic} with the initial dispatch
     * cursor at {@code startCursor}: only messages with a durable id strictly
     * greater than {@code startCursor} are delivered.
     *
     * @param topic       the topic to subscribe (non-empty)
     * @param listener    the consumer (non-null)
     * @param startCursor the exclusive lower bound of the durable dispatch id
     * @return the active subscription
     */
    IMessageSubscription subscribeFromCursor(String topic, IMessageConsumer listener, long startCursor);
}

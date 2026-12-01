/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.transport;

import io.nop.api.core.message.IMessageConsumeContext;

/**
 * Parallel2Pc recovery protocol (2026-11-29 residual fix): a message consumer
 * that wants to observe the durable per-row dispatch id of every delivered
 * message. Implemented by {@code RemoteInputChannel.EnvelopeConsumer} so the
 * channel can record the transport dispatch cursor at each checkpoint-barrier
 * delivery — the consistent-cut consumption cursor persisted into the
 * checkpoint snapshot and restored as the re-subscription start cursor on
 * recovery redeploy (see {@code RemoteInputChannel#consumedMessageCursor}).
 *
 * <p>Runtime-internal seam for queue backends that dispatch from an ordered,
 * id-carrying durable log (e.g. {@code PollingJdbcMessageService}); backends
 * without ids simply never check for it. {@code dispatchId} is the backend's
 * monotonic row/ordering id of THIS message.
 */
public interface DispatchIdAwareMessageConsumer {

    /**
     * Called instead of / in addition to the plain consumer callback for
     * backends that carry dispatch ids, so the consumer can correlate the
     * delivery with its durable position.
     *
     * @param topic     the delivery topic
     * @param message   the decoded message (same object the plain callback gets)
     * @param context   the consume context
     * @param dispatchId the backend's monotonic durable id of this message
     */
    void onDispatch(String topic, Object message, IMessageConsumeContext context, long dispatchId);
}

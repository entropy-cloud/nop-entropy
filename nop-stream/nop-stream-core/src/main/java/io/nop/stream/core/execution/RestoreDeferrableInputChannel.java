/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.execution;

/**
 * Parallel2Pc recovery protocol (2026-11-29 residual fix): an input channel
 * that can defer its subscription on a recovery restore deployment and later
 * activate it at the checkpointed durable consumption cursor.
 *
 * <p>Implemented by the remote transport channels; in-memory LOCAL channels
 * never implement it and keep their immediate-subscription semantics. The
 * remote restore path ({@code RemoteTaskDeploySupport}) activates every
 * deferred channel after operator state restore — from-start subscriptions at
 * construction replayed the whole durable queue history on every recovery
 * redeploy and re-derived already-committed outputs (the duplicate-commit
 * convergence failure).
 */
public interface RestoreDeferrableInputChannel {

    /** The data-plane topic this channel consumes. */
    String channelTopic();

    /** Whether this deployment deferred the subscription for a restore. */
    boolean isRestoreDeferredChannel();

    /**
     * Activates the deferred subscription starting strictly after
     * {@code startCursor} (the checkpointed consumption cut;
     * {@code < 0} = no checkpointed cursor for this channel — the
     * implementation falls back to its legacy from-start behavior, logged).
     * Idempotent.
     */
    void activateRestoredSubscription(long startCursor);
}

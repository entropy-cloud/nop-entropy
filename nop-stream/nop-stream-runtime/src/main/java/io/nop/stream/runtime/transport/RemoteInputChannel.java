/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.transport;

import io.nop.api.core.message.IMessageConsumeContext;
import io.nop.api.core.message.IMessageConsumer;
import io.nop.api.core.message.IMessageService;
import io.nop.api.core.message.IMessageSubscription;
import io.nop.api.core.time.CoreMetrics;
import io.nop.stream.core.exceptions.NopStreamErrors;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.execution.InputChannel;
import io.nop.stream.core.execution.RestoreDeferrableInputChannel;
import io.nop.stream.core.execution.ResultPartition;
import io.nop.stream.core.execution.transport.StreamElementCodec;
import io.nop.stream.core.execution.transport.StreamMessageEnvelope;
import io.nop.stream.core.streamrecord.StreamElement;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_TIMEOUT_MS;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_TOPIC;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_CHANNEL_OVERFLOW;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_CHANNEL_TIMEOUT;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_STATE;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_STATE_ERROR;

/**
 * Remote (topic-mediated) input channel: subscribes to an edge topic on a
 * {@link IMessageService}, decodes {@link StreamMessageEnvelope} traffic into a
 * bounded local queue and hands elements to the task reader thread.
 *
 * <p><strong>Fencing:</strong> only envelopes whose monotonic fencing epoch
 * ({@code epochId}) matches the expected value are accepted; a mismatched
 * record is a stale producer's output and is discarded with a counted WARN
 * ({@link #getStaleEpochDropCount()}). The single long epoch key encodes both
 * leadership switch and same-leader recovery (see
 * {@code JobCoordinator.deriveHaFencingEpoch}), so both fencing invariants
 * hold. {@link #advanceExpectedEpoch(long)} raises the fence monotonically
 * before a recovery redeploy accepts current-generation traffic (OA-1).
 *
 * <p><strong>Parallel2Pc recovery protocol (WI6):</strong> restore-deferred
 * subscription activation at a checkpointed consumption cursor
 * ({@link #activateRestoredSubscription(long)}); on a restore-activated
 * channel ({@code recoveryReplayMode}) DATA-face envelopes BELOW the expected
 * epoch are the durable queue's recovery replay and are delivered rather than
 * fenced; dispatch-id tracking for consistent-cut cursors; and typed failure
 * of stalled channels (no silent record loss). Since the cut-cursor capture
 * fix (commit 4263ca31b2) barrier-to-cursor capture lives in
 * {@code InputGate.emitCompletedAlignment}; this channel only tracks the last
 * consumed dispatch id.
 *
 * <p><strong>Liveness:</strong> when {@code channelTimeoutMs > 0}, the read
 * path fails fast with {@link ERR_STREAM_CHANNEL_TIMEOUT} if no accepted
 * message (data, barrier, watermark, or control) arrived within the window.
 * Only messages that PASS the fencing filter refresh the liveness clock — a
 * wrong-epoch message never counts as producer liveness.
 *
 * <p><strong>Overflow:</strong> a full queue with zero consumer progress for
 * the bounded enqueue window fails the channel typed
 * ({@link ERR_STREAM_CHANNEL_OVERFLOW}) — the dispatch thread is never blocked
 * indefinitely and the failure is observable/recoverable (recovery
 * re-subscription replays from the backend).
 */
public class RemoteInputChannel extends InputChannel implements WireDecodeFailureAware,
        RestoreDeferrableInputChannel {

    private static final Logger LOG = LoggerFactory.getLogger(RemoteInputChannel.class);

    /**
     * Default bounded enqueue wait. A full queue with ZERO consumer progress
     * for this whole window is a stalled downstream — the channel fails typed
     * (ERR_STREAM_CHANNEL_OVERFLOW) instead of blocking the message-backend
     * dispatch thread forever. 10s keeps a safety margin against the 60s
     * per-task liveness timeout and the 30s lease expiry threshold.
     */
    static final long DEFAULT_ENQUEUE_OFFER_TIMEOUT_MS = 10_000L;

    /** Sentinel placed into the queue to signal end-of-stream. */
    private static final StreamElement END_OF_STREAM = new StreamElement() {
    };

    private final LinkedBlockingQueue<StreamElement> queue;

    /** The configured queue capacity (queue fill-ratio denominator). */
    public static final int DEFAULT_QUEUE_CAPACITY = 1024;

    private final int queueCapacity;
    private final String topic;

    /**
     * Expected monotonic fencing epoch. Volatile: raised on the restore path
     * via {@link #advanceExpectedEpoch(long)} while the dispatch threads read
     * it per message (OA-1: only ever advanced, never lowered).
     */
    private volatile long expectedEpochId;
    private IMessageSubscription subscription;
    private final IMessageService messageService;
    private volatile boolean finished;
    private volatile Throwable decodeError;

    /**
     * Bounded enqueue wait in ms (see {@link #DEFAULT_ENQUEUE_OFFER_TIMEOUT_MS}).
     */
    private final long enqueueOfferTimeoutMs;

    /**
     * Typed overflow failure set when a bounded enqueue wait expired with zero
     * consumer progress. The reader thread surfaces it as a typed
     * StreamException — never as a normal end-of-stream (that would silently
     * acknowledge truncated data).
     */
    private volatile Throwable overflowError;

    /**
     * Whether this channel subscribed at construction. Scope-converged builds
     * construct channels WITHOUT subscribing; reading such a channel is a
     * wiring error and fails fast with a typed error.
     */
    private final boolean subscriptionActive;

    /**
     * The subscription was deferred because this deployment is a recovery
     * restore — {@link #activateRestoredSubscription(long)} starts it at the
     * checkpointed per-channel consumption cursor.
     */
    private final boolean restoreDeferred;

    /**
     * True once the subscription was activated by
     * {@link #activateRestoredSubscription(long)}: the below-expected-epoch
     * DATA-face replay allowance applies (the backlog behind the restored
     * cursor is exactly the post-kill gap filler). A channel subscribed from
     * start keeps STRICT fencing for below-epoch records.
     */
    private volatile boolean recoveryReplayMode;

    /**
     * F-nop-stream-runtime-03 fix: the durable dispatch id staged by
     * {@code EnvelopeConsumer#onDispatch}. The id is only STAGED here — it
     * joins {@link #pendingDispatchIds} in {@code onMessage} when the element
     * actually enters the local queue, so fenced/non-envelope/undeliverable
     * rows never leave orphan ids behind (an orphan id drags the consumption
     * cursor backwards and replays duplicates on recovery). The dispatcher is
     * the single in-order poller of this channel's topic, so the staged value
     * always belongs to the message passed to the next {@code onMessage}.
     */
    private volatile long stagedDispatchId = -1L;

    /**
     * Parallel2Pc recovery protocol: dispatch ids of the rows handed to the
     * local queue but not yet consumed by the task (FIFO — the dispatcher
     * enqueues an id immediately before its element).
     * {@link #read()} pops the head when the task consumes an element, so
     * {@link #lastConsumedDispatchId} is the exact task-consumed durable
     * position at any time.
     */
    private final ConcurrentLinkedQueue<Long> pendingDispatchIds = new ConcurrentLinkedQueue<>();

    /**
     * Count of messages discarded by the epoch fence (observable diagnostic —
     * a fenced drop is never a silent DEBUG-only event).
     */
    private final AtomicLong staleEpochDrops = new AtomicLong();

    /**
     * F-nop-stream-runtime-08: the fenced-drop WARN is rate-limited (first
     * entry full, then one aggregate line per window) — a desynced epoch on a
     * high-frequency topic would otherwise emit one WARN per record and flood
     * the log surface. The counter itself stays fully observable.
     */
    private final io.nop.stream.runtime.support.PeriodicFailureSuppressor staleDropLogSuppressor =
            new io.nop.stream.runtime.support.PeriodicFailureSuppressor(
                    "remote-input-channel.fenced-drop:" + System.identityHashCode(this), 30_000L);

    /**
     * The cut is what the TASK consumed, not what the dispatcher delivered —
     * rows dispatched beyond this id may still sit in the local queue (a
     * redeploy discards them); they stay above the cursor and are replayed by
     * the recovery redeploy.
     */
    private volatile long lastConsumedDispatchId = -1L;

    /**
     * Channel liveness (inactivity) timeout in ms. When {@code > 0}, the read
     * path fails fast with {@link ERR_STREAM_CHANNEL_TIMEOUT} if no accepted
     * message arrived within this window. {@code <= 0} disables timeout
     * detection (back-compat default).
     */
    private final long channelTimeoutMs;

    /**
     * Monotonic timestamp of the last <em>accepted</em> message of any kind.
     * Updated by {@link EnvelopeConsumer} only AFTER the fencing filter
     * passes, so a wrong-epoch message never refreshes liveness.
     */
    private volatile long lastReceivedTime;

    /**
     * The queue-depth gauge holder this channel is bound to (nullable —
     * construct-only channels never bind). Package-private: owned by
     * {@link ChannelQueueGauges}; {@link #close()} releases the binding.
     */
    volatile AtomicReference<RemoteInputChannel> queueGaugeHolder;

    /**
     * Creates a channel that subscribes to the given topic.
     *
     * @param messageService  the message service to subscribe to
     * @param topic           the topic to subscribe to
     * @param expectedEpochId expected monotonic fencing epoch for message filtering
     */
    public RemoteInputChannel(IMessageService messageService, String topic, long expectedEpochId) {
        this(messageService, topic, expectedEpochId, DEFAULT_QUEUE_CAPACITY, 0L);
    }

    /**
     * Creates a channel with a custom queue capacity.
     *
     * @param queueCapacity capacity of the local element queue
     */
    public RemoteInputChannel(IMessageService messageService, String topic, long expectedEpochId,
                              int queueCapacity) {
        this(messageService, topic, expectedEpochId, queueCapacity, 0L);
    }

    /**
     * Creates a channel with liveness timeout detection. The liveness clock
     * starts at subscription time, so a producer that never sends anything is
     * detected within one window.
     *
     * @param channelTimeoutMs channel heartbeat timeout in ms; {@code <= 0} disables
     */
    public RemoteInputChannel(IMessageService messageService, String topic, long expectedEpochId,
                              int queueCapacity, long channelTimeoutMs) {
        this(messageService, topic, expectedEpochId, queueCapacity, channelTimeoutMs,
                DEFAULT_ENQUEUE_OFFER_TIMEOUT_MS, true);
    }

    /**
     * Full-form constructor with subscription activation control and bounded
     * enqueue wait.
     *
     * @param subscribe {@code true} = subscribe at construction (full
     *                  subscription semantics); {@code false} = construct
     *                  WITHOUT subscribing (subscription-scope convergence:
     *                  the channel only mirrors the plan structure; reading it
     *                  fails fast as a wiring error)
     */
    public RemoteInputChannel(IMessageService messageService, String topic, long expectedEpochId,
                              int queueCapacity, long channelTimeoutMs, long enqueueOfferTimeoutMs,
                              boolean subscribe) {
        this(messageService, topic, expectedEpochId, queueCapacity, channelTimeoutMs,
                enqueueOfferTimeoutMs, subscribe, false);
    }

    /**
     * Parallel2Pc recovery protocol: full form with restore-deferred
     * subscription. When {@code restoreDeferred} is {@code true} (recovery
     * redeploy), the channel is CONSTRUCTED WITHOUT subscribing — subscribing
     * at construction would replay the whole durable backlog from cursor 0
     * before the restored consumption cursors are known. The recovery restore
     * path then calls {@link #activateRestoredSubscription(long)} with the
     * checkpointed per-channel cursor once operator state is restored.
     */
    public RemoteInputChannel(IMessageService messageService, String topic, long expectedEpochId,
                              int queueCapacity, long channelTimeoutMs, long enqueueOfferTimeoutMs,
                              boolean subscribe, boolean restoreDeferred) {
        // Pass a dummy partition to the parent; all read methods are overridden.
        super(new ResultPartition(1));
        this.queue = new LinkedBlockingQueue<>(queueCapacity);
        this.queueCapacity = queueCapacity;
        this.topic = topic;
        this.expectedEpochId = expectedEpochId;
        this.finished = false;
        this.channelTimeoutMs = channelTimeoutMs;
        this.enqueueOfferTimeoutMs = enqueueOfferTimeoutMs;
        this.lastReceivedTime = CoreMetrics.currentTimeMillis();
        this.subscriptionActive = subscribe;
        this.restoreDeferred = subscribe && restoreDeferred;
        // Parallel2Pc recovery protocol: retained for the deferred-restore
        // activation face (activateRestoredSubscription).
        this.messageService = messageService;

        if (subscribe && !restoreDeferred) {
            this.subscription = messageService.subscribe(topic, new EnvelopeConsumer());
        } else if (restoreDeferred) {
            LOG.info("RemoteInputChannel constructed with RESTORE-DEFERRED subscription "
                    + "for topic={}, epochId={}", topic, expectedEpochId);
        } else {
            // Constructed-but-not-subscribed channel. Producers keep their
            // fan-out capability (the send side never subscribes); this channel
            // simply never joins the delivery surface.
            this.subscription = null;
            LOG.info("RemoteInputChannel constructed WITHOUT subscription (scope-converged) "
                    + "for topic={}, epochId={}", topic, expectedEpochId);
            return;
        }
        LOG.info("RemoteInputChannel subscribed to topic={}, epochId={}, channelTimeoutMs={}, "
                + "enqueueOfferTimeoutMs={}", topic, expectedEpochId, channelTimeoutMs, enqueueOfferTimeoutMs);
    }

    /**
     * Whether this channel is an active subscriber. Test and diagnostic hook
     * for subscription-scope assertions.
     */
    public boolean isSubscriptionActive() {
        return subscriptionActive;
    }

    @Override
    public String channelTopic() {
        return topic;
    }

    @Override
    public boolean isRestoreDeferredChannel() {
        return restoreDeferred;
    }

    /**
     * Restore-face activation of a RESTORE-DEFERRED channel: (re)subscribe at
     * the checkpointed consumption cut. When the message service supports
     * {@link CursorStartSubscribe} the subscription starts exactly at
     * {@code startCursor}; otherwise it falls back to a from-start subscription
     * and switches to recovery-replay delivery (pre-cut records are
     * re-delivered and fenced/deduplicated downstream). Idempotent: only the
     * first call activates.
     */
    public synchronized void activateRestoredSubscription(long startCursor) {
        if (subscription == null && restoreDeferred) {
            EnvelopeConsumer consumer = new EnvelopeConsumer();
            if (startCursor >= 0L && messageService instanceof CursorStartSubscribe) {
                this.subscription = ((CursorStartSubscribe) messageService)
                        .subscribeFromCursor(topic, consumer, startCursor);
                this.recoveryReplayMode = true;
                LOG.info("RemoteInputChannel RESTORED subscription activated for topic={}, "
                        + "startCursor={} (checkpointed consumption cut)", topic, startCursor);
            } else {
                if (startCursor >= 0L) {
                    LOG.warn("RemoteInputChannel message service has no cursor-start capability ({}); "
                            + "falling back to from-start subscription for topic={} (restored cursor {} "
                            + "unused; pre-cut records will be re-delivered)",
                            messageService.getClass().getName(), topic, startCursor);
                }
                this.subscription = messageService.subscribe(topic, consumer);
                this.recoveryReplayMode = true;
                LOG.info("RemoteInputChannel RESTORED subscription activated (legacy from-start) "
                        + "for topic={}, epochId={}", topic, expectedEpochId);
            }
        }
    }

    /**
     * OA-1 epoch-source fix: before a recovery redeploy the deployment face
     * raises this channel's fence to the restore manifest's epoch
     * monotonically. Never lowered — out-of-order manifests from multiple
     * sources must not roll the fence back to an older generation.
     */
    public synchronized void advanceExpectedEpoch(long manifestEpochId) {
        if (manifestEpochId > expectedEpochId) {
            LOG.info("RemoteInputChannel expectedEpochId advanced {} -> {} (restore manifest epoch) "
                    + "for topic={}", expectedEpochId, manifestEpochId, topic);
            this.expectedEpochId = manifestEpochId;
        }
    }

    /**
     * Count of messages discarded by the epoch fence. Observable diagnostic —
     * a fenced drop is never a silent DEBUG-only event.
     */
    public long getStaleEpochDropCount() {
        return staleEpochDrops.get();
    }

    /**
     * Returns the consumption cut (last consumed dispatch id) for the given
     * barrier. Since the cut-cursor capture fix the cut is tracked directly on
     * the task consume path; the barrier id is retained as a call-shape
     * parameter for interface compatibility.
     */
    @Override
    public long consumedMessageCursor(long barrierId) {
        return lastConsumedDispatchId;
    }

    /**
     * Reads the next element from the local queue (blocking).
     *
     * @return the next element, or null if end-of-stream
     * @throws InterruptedException if interrupted while waiting
     */
    @Override
    public StreamElement read() throws InterruptedException {
        checkReadable();
        checkChannelError();
        // Liveness-timeout detection piggybacks on the read path — no
        // dedicated timer thread per channel.
        checkChannelTimeout();
        StreamElement element = queue.take();
        // An overflow/decode failure may have been flagged while this reader
        // was blocked in take(); the EOS sentinel placed by the failure path
        // wakes us up — surface the typed error, never a clean end-of-stream.
        checkChannelError();
        if (element == END_OF_STREAM) {
            return null;
        }
        trackConsumedDispatchId();
        return element;
    }

    /**
     * Reads the next element with a timeout.
     *
     * @return the next element, or null on timeout / end-of-stream
     * @throws InterruptedException if interrupted while waiting
     */
    @Override
    public StreamElement read(long timeout, TimeUnit unit) throws InterruptedException {
        checkReadable();
        checkChannelError();
        // Liveness-timeout detection piggybacks on the read path.
        checkChannelTimeout();
        StreamElement element = queue.poll(timeout, unit);
        // See read() — a flagged failure must surface as the typed error even
        // when the wake-up element is the EOS sentinel.
        checkChannelError();
        if (element == null) {
            return null;
        }
        if (element == END_OF_STREAM) {
            return null;
        }
        trackConsumedDispatchId();
        return element;
    }

    /**
     * Parallel2Pc recovery protocol: advances the task-consumed durable
     * position by one row — the element just returned came from the queue the
     * dispatcher filled id-then-element, so the queue head is its id.
     */
    private void trackConsumedDispatchId() {
        Long id = pendingDispatchIds.poll();
        if (id != null) {
            lastConsumedDispatchId = id;
        }
    }

    /**
     * Returns whether the upstream producer has finished sending.
     */
    @Override
    public boolean isFinished() {
        return finished;
    }

    /**
     * {@code true} when detection is enabled, the channel is not finished, no
     * decode error occurred, and no accepted message arrived within
     * {@code channelTimeoutMs}. EOS sets {@code finished=true} and therefore
     * suppresses timeout (EOS is a normal, distinguishable completion).
     */
    public boolean isChannelTimedOut() {
        if (channelTimeoutMs <= 0 || finished || decodeError != null) {
            return false;
        }
        return (CoreMetrics.currentTimeMillis() - lastReceivedTime) > channelTimeoutMs;
    }

    /**
     * Throws {@link ERR_STREAM_CHANNEL_TIMEOUT} if {@link #isChannelTimedOut()}
     * holds, so the task thread fails fast instead of blocking forever.
     */
    private void checkChannelTimeout() {
        if (isChannelTimedOut()) {
            throw new StreamException(ERR_STREAM_CHANNEL_TIMEOUT)
                    .param(ARG_TIMEOUT_MS, channelTimeoutMs);
        }
    }

    private void checkDecodeError() {
        if (decodeError != null) {
            throw new StreamException(ERR_STREAM_STATE_ERROR, decodeError)
                    .param(ARG_DETAIL, "Decode error in RemoteInputChannel");
        }
    }

    /**
     * Surfaces the first flagged channel failure (decode or overflow) as a
     * typed StreamException. Overflow carries its own error code so recovery
     * can distinguish "downstream stalled" from "decode corruption".
     */
    private void checkChannelError() {
        if (overflowError != null) {
            throw new StreamException(ERR_STREAM_CHANNEL_OVERFLOW, overflowError)
                    .param(ARG_TIMEOUT_MS, enqueueOfferTimeoutMs)
                    .param(ARG_TOPIC, topic);
        }
        checkDecodeError();
    }

    /**
     * Reading a channel that was constructed without a subscription is a
     * wiring error (scope-converged channels exist only to mirror the plan
     * structure). Fail fast with a typed error instead of blocking forever.
     */
    private void checkReadable() {
        if (!subscriptionActive) {
            throw new StreamException(ERR_STREAM_INVALID_STATE)
                    .param(ARG_DETAIL, "RemoteInputChannel is not subscribed (scope-converged, "
                            + "construct-only) — reading it is a wiring error");
        }
    }

    /** The configured channel liveness timeout in ms ({@code <= 0} = disabled). */
    public long getChannelTimeoutMs() {
        return channelTimeoutMs;
    }

    /** Monotonic timestamp of the last accepted message. Test/diagnostic hook. */
    public long getLastReceivedTime() {
        return lastReceivedTime;
    }

    /**
     * AR-1 fix: NON-DESTRUCTIVE snapshot of the buffered elements (copy, not
     * drain — mirrors {@code InputChannel#captureInFlightData}). Aligned
     * channels (barrierReceived=true) capture nothing: their buffered records
     * are post-barrier and stay in the live queue for the next epoch.
     * Non-aligned channels snapshot their pre-barrier records while the queue
     * keeps them for live consumption. Weakly consistent under concurrent
     * transport-thread writes; the EOS sentinel is excluded by identity.
     *
     * @return the snapshot of in-flight elements (possibly empty); never null
     */
    @Override
    public List<StreamElement> captureInFlightData(boolean barrierReceived) {
        if (barrierReceived) {
            return new ArrayList<>();
        }
        ArrayList<StreamElement> snapshot = new ArrayList<>();
        for (Object o : queue.toArray()) {
            StreamElement e = (StreamElement) o;
            if (e != END_OF_STREAM) {
                snapshot.add(e);
            }
        }
        return snapshot;
    }

    /**
     * Recovery injection: replays captured in-flight records ahead of the
     * current buffer contents, preserving the EOS sentinel if present. Every
     * offer is verified — dropping recovery data silently would corrupt
     * exactly-once replay semantics (no silent no-op).
     */
    @Override
    public void injectElements(List<StreamElement> elements) {
        if (elements == null || elements.isEmpty()) {
            return;
        }
        // Drain current contents (preserve EOS sentinel if present).
        ArrayList<StreamElement> existing = new ArrayList<>();
        boolean sawEos = false;
        StreamElement e;
        while ((e = queue.poll()) != null) {
            if (e == END_OF_STREAM) {
                sawEos = true;
                break;
            }
            existing.add(e);
        }
        // Replayed in-flight records first, then existing content, then EOS.
        for (StreamElement injected : elements) {
            if (!queue.offer(injected)) {
                flagOverflow("injectElements could not enqueue a replayed in-flight record (queue full)");
                throw new StreamException(ERR_STREAM_CHANNEL_OVERFLOW)
                        .param(ARG_TOPIC, topic)
                        .param(ARG_DETAIL, "Recovery injection exceeded the channel queue capacity");
            }
        }
        for (StreamElement old : existing) {
            if (!queue.offer(old)) {
                flagOverflow("injectElements could not re-enqueue existing buffered content (queue full)");
                throw new StreamException(ERR_STREAM_CHANNEL_OVERFLOW)
                        .param(ARG_TOPIC, topic)
                        .param(ARG_DETAIL, "Recovery injection exceeded the channel queue capacity");
            }
        }
        if (sawEos && !queue.offer(END_OF_STREAM)) {
            flagOverflow("injectElements could not re-place the EOS sentinel (queue full)");
        }
    }

    /**
     * Cancels the message subscription and releases resources. Idempotent.
     * The queue-gauge binding is released FIRST so the gauge stops reporting
     * this channel's residual queue (holder → null ⇒ 0), never a frozen
     * post-close value.
     */
    public void close() {
        if (subscription != null && !subscription.isCancelled()) {
            subscription.cancel();
        }
        ChannelQueueGauges.release(this);
        // Ensure readers can unblock.
        if (!finished) {
            finished = true;
            enqueueTerminalSentinel();
        }
    }

    /**
     * Offers the end-of-stream sentinel and guarantees the outcome is
     * observed: when the queue is full the channel is flagged with a typed
     * overflow failure so the reader surfaces it instead of waiting forever on
     * a finished channel.
     */
    private void enqueueTerminalSentinel() {
        if (queue.offer(END_OF_STREAM)) {
            return;
        }
        flagOverflow("could not enqueue the EOS sentinel (queue full) - reader unblocked via typed failure");
    }

    /**
     * Flags a typed overflow failure (once) so the next {@link #read()} entry
     * throws {@link ERR_STREAM_CHANNEL_OVERFLOW}. Never throws by itself.
     */
    private void flagOverflow(String detail) {
        if (overflowError == null) {
            overflowError = new IllegalStateException(detail + " on topic=" + topic);
        }
        LOG.error("RemoteInputChannel overflow on topic={}: {}", topic, detail);
    }

    /** The configured queue capacity (fill-ratio denominator). */
    public int getCapacity() {
        return queueCapacity;
    }

    /** Current number of elements waiting in the local queue. */
    public int queueSize() {
        return queue.size();
    }

    /**
     * Binds this channel to its queue-depth gauge holder. Package-private —
     * invoked only by {@link ChannelQueueGauges} at subscription time.
     */
    void bindQueueGaugeHolder(AtomicReference<RemoteInputChannel> holder) {
        this.queueGaugeHolder = holder;
    }

    /**
     * Whether the bounded enqueue wait expired with zero consumer progress
     * (typed overflow failure flagged). Observable diagnostic hook.
     */
    public boolean isOverflowed() {
        return overflowError != null;
    }

    /** The configured bounded enqueue wait in ms. */
    public long getEnqueueOfferTimeoutMs() {
        return enqueueOfferTimeoutMs;
    }

    /**
     * A wire-level decode failure is corruption or version skew, not fencing
     * — stale-epoch messages are valid envelopes filtered by the epoch check.
     * The channel therefore fails typed: the reader must never observe a
     * silent gap in its data stream.
     */
    @Override
    public void onWireDecodeFailure(String topic, Object message, Throwable cause) {
        if (finished) {
            return;
        }
        decodeError = (cause != null) ? cause
                : new IllegalStateException("Undecodable wire message on topic=" + topic + ": " + message);
        finished = true;
        enqueueTerminalSentinel();
        LOG.error("Wire-level decode failure on topic={} - failing channel typed "
                + "(a data-plane consumer must never silently lose a record)", topic, cause);
    }

    /**
     * IMessageConsumer that decodes envelopes and puts elements into the
     * local queue. Implements {@link WireDecodeFailureAware} (delegating to
     * the channel) so the {@link DataPlaneMessageServiceAdapter} can surface
     * wire-level decode failures as typed channel failures.
     */
    private class EnvelopeConsumer implements IMessageConsumer, WireDecodeFailureAware,
            DispatchIdAwareMessageConsumer {

        @Override
        public void onWireDecodeFailure(String topic, Object message, Throwable cause) {
            RemoteInputChannel.this.onWireDecodeFailure(topic, message, cause);
        }

        /**
         * F-nop-stream-runtime-03 fix: only STAGE the durable dispatch id —
         * do NOT enqueue it. The id joins {@code pendingDispatchIds} in
         * {@link #onMessage}, immediately before its element is offered to the
         * local queue, so rows that never become queue elements (fenced,
         * non-envelope, EOS control, enqueue-overflow) never leave orphan ids.
         * The dispatcher is the single in-order poller of this channel's
         * topic, so the staged value always belongs to the next onMessage.
         */
        @Override
        public void onDispatch(String dispatchTopic, Object message, IMessageConsumeContext context,
                               long dispatchId) {
            RemoteInputChannel.this.stagedDispatchId = dispatchId;
        }

        /**
         * Single monotonic long epoch fencing comparison: the one long key
         * encodes both leadership switch and same-leader recovery, so both
         * fencing invariants hold.
         *
         * <p>WI6 gating refinement: DATA-face envelopes BELOW the expected
         * epoch are delivered ONLY on a restore-activated channel
         * ({@code recoveryReplayMode} — subscription started at the
         * checkpointed consumption cursor, whose backlog is exactly the
         * post-kill gap filler). A channel subscribed from start keeps STRICT
         * fencing: a below-expected-epoch record is a stale producer's output
         * and must be discarded. Barrier/control faces keep strict equality: a
         * stale barrier must not re-enter the alignment state machine.
         */
        @Override
        public Object onMessage(String topic, Object message, IMessageConsumeContext context) {
            if (finished) {
                return null;
            }
            if (!(message instanceof StreamMessageEnvelope)) {
                LOG.warn("Ignoring non-envelope message on topic={}: {}", topic, message);
                return null;
            }
            StreamMessageEnvelope envelope = (StreamMessageEnvelope) message;
            String messageType = envelope.getType();

            boolean dataFaceReplay = recoveryReplayMode
                    && envelope.getEpochId() < expectedEpochId
                    && (StreamMessageEnvelope.TYPE_STREAM_RECORD.equals(messageType)
                    || StreamMessageEnvelope.TYPE_SIDE_OUTPUT_RECORD.equals(messageType)
                    || StreamMessageEnvelope.TYPE_WATERMARK.equals(messageType)
                    || StreamMessageEnvelope.TYPE_WATERMARK_STATUS.equals(messageType));
            if (envelope.getEpochId() != expectedEpochId && !dataFaceReplay) {
                long drops = staleEpochDrops.incrementAndGet();
                io.nop.stream.runtime.support.PeriodicFailureSuppressor.Action action =
                        staleDropLogSuppressor.failure("expected epochId=" + expectedEpochId
                                + ", got=" + envelope.getEpochId() + " type=" + messageType
                                + " topic=" + topic);
                if (action == io.nop.stream.runtime.support.PeriodicFailureSuppressor.Action.LOG_FULL) {
                    LOG.warn("Discarding fenced message: expected epochId={}, got={} type={} topic={} "
                            + "(got>expected after recovery = epoch desync; drops={})",
                            expectedEpochId, envelope.getEpochId(), messageType, topic, drops);
                } else if (action == io.nop.stream.runtime.support.PeriodicFailureSuppressor.Action.LOG_AGGREGATE) {
                    LOG.warn("Discarding fenced messages on topic={} — {} suppressed in the last {}ms "
                            + "(expected epochId={}, last got={} type={}); drops={}",
                            topic, staleDropLogSuppressor.getLastWindowSuppressedCount(),
                            staleDropLogSuppressor.getWindowMs(), expectedEpochId,
                            envelope.getEpochId(), messageType, drops);
                }
                return null;
            }

            // Any message that passed the fencing filter counts as producer
            // liveness. Refresh BEFORE branching on type so data, barrier,
            // watermark and control messages all reset the timeout window. A
            // wrong-epoch message (handled above) never reaches here, so stale
            // traffic does NOT count as liveness (fencing invariant).
            lastReceivedTime = CoreMetrics.currentTimeMillis();

            // Handle control messages.
            if (StreamMessageEnvelope.TYPE_CONTROL.equals(envelope.getType())) {
                Object payload = envelope.getPayload();
                if (StreamMessageEnvelope.CONTROL_END_OF_STREAM.equals(payload)) {
                    finished = true;
                    enqueueTerminalSentinel();
                    return null;
                }
                // Unknown control payload: explicit, observable — not silently swallowed.
                LOG.warn("Ignoring unknown control payload on topic={}: {}", topic, payload);
                return null;
            }

            try {
                StreamElement element = StreamElementCodec.decode(envelope);
                // F-nop-stream-runtime-03 fix: the id joins the FIFO id queue
                // only when its element actually enters the local queue (id
                // immediately BEFORE the element offer keeps the pairing race
                // free for the consuming task thread).
                long dispatchId = stagedDispatchId;
                // re-check finished flag after decode to avoid race with close()
                if (!finished) {
                    if (dispatchId >= 0L) {
                        pendingDispatchIds.add(dispatchId);
                    }
                    // Bounded enqueue wait: a plain queue.put(element) blocks
                    // FOREVER once the queue is full — a full queue with zero
                    // consumer progress for the whole window is a stalled
                    // downstream: fail the channel typed (observable,
                    // recoverable) instead. Healthy slow consumers never trip
                    // this — any freed slot within the window lets the offer
                    // succeed (dispatch-level backpressure is preserved).
                    if (!queue.offer(element, enqueueOfferTimeoutMs, TimeUnit.MILLISECONDS)) {
                        // Element was NOT delivered: retract its id so no
                        // orphan drags the consumption cursor backwards. The
                        // channel fails typed below, so no checkpoint can be
                        // taken through it either way.
                        pendingDispatchIds.remove(dispatchId);
                        overflowError = new IllegalStateException(
                                "Enqueue offer timed out after " + enqueueOfferTimeoutMs
                                        + "ms with a full queue (no consumer progress) on topic=" + topic);
                        finished = true;
                        enqueueTerminalSentinel();
                        LOG.error("RemoteInputChannel enqueue overflow on topic={}: queue full with no "
                                + "consumer progress for {}ms — failing channel typed (downstream "
                                + "stalled); recovery re-subscription replays from the backend",
                                topic, enqueueOfferTimeoutMs);
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                decodeError = e;
                finished = true;
                enqueueTerminalSentinel();
                LOG.warn("Interrupted while enqueueing decoded element", e);
            } catch (Exception e) {
                decodeError = e;
                finished = true;
                enqueueTerminalSentinel();
                LOG.error("Failed to decode envelope on topic={}", topic, e);
            }

            return null;
        }
    }
}

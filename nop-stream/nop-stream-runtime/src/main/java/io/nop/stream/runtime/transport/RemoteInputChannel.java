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
import io.nop.stream.runtime.transport.ChannelQueueGauges;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class RemoteInputChannel
extends InputChannel
implements WireDecodeFailureAware,
RestoreDeferrableInputChannel {
    private static final Logger LOG = LoggerFactory.getLogger(RemoteInputChannel.class);
    static final long DEFAULT_ENQUEUE_OFFER_TIMEOUT_MS = 10000L;
    private static final StreamElement END_OF_STREAM = new StreamElement() {
    };
    private final LinkedBlockingQueue<StreamElement> queue;
    public static final int DEFAULT_QUEUE_CAPACITY = 1024;
    private final int queueCapacity;
    private final String topic;
    private volatile long expectedEpochId;
    private IMessageSubscription subscription;
    private final IMessageService messageService;
    private volatile boolean finished;
    private volatile Throwable decodeError;
    private final long enqueueOfferTimeoutMs;
    private volatile Throwable overflowError;
    private final boolean subscriptionActive;
    private final boolean restoreDeferred;

    /**
     * Parallel2Pc recovery protocol: DATA-face envelopes below the expected epoch
     * are delivered (not fenced) ONLY on a channel whose subscription was activated
     * at a restored consumption cursor — that backlog is exactly the post-kill gap
     * filler. A channel subscribed from start (normal deployment) keeps STRICT
     * fencing: a below-expected-epoch record is a stale producer's output and must
     * be discarded (sys-dao data-plane fencing contract, plan 2331/2525).
     */
    private volatile boolean recoveryReplayMode;
    private final ConcurrentLinkedQueue<Long> pendingDispatchIds = new ConcurrentLinkedQueue<>();
    private long staleEpochDrops;
    private volatile long lastConsumedDispatchId = -1L;
    private final long channelTimeoutMs;
    private volatile long lastReceivedTime;
    volatile AtomicReference<RemoteInputChannel> queueGaugeHolder;

    public RemoteInputChannel(IMessageService messageService, String topic, long expectedEpochId) {
        this(messageService, topic, expectedEpochId, 1024, 0L);
    }

    public RemoteInputChannel(IMessageService messageService, String topic, long expectedEpochId, int queueCapacity) {
        this(messageService, topic, expectedEpochId, queueCapacity, 0L);
    }

    public RemoteInputChannel(IMessageService messageService, String topic, long expectedEpochId, int queueCapacity, long channelTimeoutMs) {
        this(messageService, topic, expectedEpochId, queueCapacity, channelTimeoutMs, 10000L, true);
    }

    public RemoteInputChannel(IMessageService messageService, String topic, long expectedEpochId, int queueCapacity, long channelTimeoutMs, long enqueueOfferTimeoutMs, boolean subscribe) {
        this(messageService, topic, expectedEpochId, queueCapacity, channelTimeoutMs, enqueueOfferTimeoutMs, subscribe, false);
    }

    public RemoteInputChannel(IMessageService messageService, String topic, long expectedEpochId, int queueCapacity, long channelTimeoutMs, long enqueueOfferTimeoutMs, boolean subscribe, boolean restoreDeferred) {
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
        this.messageService = messageService;
        if (subscribe && !restoreDeferred) {
            this.subscription = messageService.subscribe(topic, new EnvelopeConsumer());
        } else if (restoreDeferred) {
            LOG.info("RemoteInputChannel constructed with RESTORE-DEFERRED subscription for topic={}, epochId={}", (Object)topic, expectedEpochId);
        } else {
            this.subscription = null;
            LOG.info("RemoteInputChannel constructed WITHOUT subscription (scope-converged) for topic={}, epochId={}", (Object)topic, expectedEpochId);
            return;
        }
        LOG.info("RemoteInputChannel subscribed to topic={}, epochId={}, channelTimeoutMs={}, enqueueOfferTimeoutMs={}", topic, expectedEpochId, channelTimeoutMs, enqueueOfferTimeoutMs);
    }

    public boolean isSubscriptionActive() {
        return this.subscriptionActive;
    }

    public String channelTopic() {
        return this.topic;
    }

    public boolean isRestoreDeferredChannel() {
        return this.restoreDeferred;
    }

    public synchronized void activateRestoredSubscription(long startCursor) {
        if (this.subscription == null && this.restoreDeferred) {
            EnvelopeConsumer consumer = new EnvelopeConsumer();
            if (startCursor >= 0L && this.messageService instanceof CursorStartSubscribe) {
                this.subscription = ((CursorStartSubscribe)this.messageService).subscribeFromCursor(this.topic, consumer, startCursor);
                this.recoveryReplayMode = true;
                LOG.info("RemoteInputChannel RESTORED subscription activated for topic={}, startCursor={} (checkpointed consumption cut)", this.topic, startCursor);
            } else {
                if (startCursor >= 0L) {
                    LOG.warn("RemoteInputChannel message service has no cursor-start capability ({}); falling back to from-start subscription for topic={} (restored cursor {} unused; pre-cut records will be re-delivered)", this.messageService.getClass().getName(), this.topic, startCursor);
                }
                this.subscription = this.messageService.subscribe(this.topic, consumer);
                this.recoveryReplayMode = true;
                LOG.info("RemoteInputChannel RESTORED subscription activated (legacy from-start) for topic={}, epochId={}", this.topic, this.expectedEpochId);
            }
        }
    }

    public synchronized void advanceExpectedEpoch(long manifestEpochId) {
        if (manifestEpochId > this.expectedEpochId) {
            LOG.info("RemoteInputChannel expectedEpochId advanced {} -> {} (restore manifest epoch) for topic={}", this.expectedEpochId, manifestEpochId, this.topic);
            this.expectedEpochId = manifestEpochId;
        }
    }

    public long getStaleEpochDropCount() {
        return this.staleEpochDrops;
    }

    public long consumedMessageCursor(long barrierId) {
        return this.lastConsumedDispatchId;
    }

    public StreamElement read() throws InterruptedException {
        this.checkReadable();
        this.checkChannelError();
        this.checkChannelTimeout();
        StreamElement element = this.queue.take();
        this.checkChannelError();
        if (element == END_OF_STREAM) {
            return null;
        }
        this.trackConsumedDispatchId();
        return element;
    }

    public StreamElement read(long timeout, TimeUnit unit) throws InterruptedException {
        this.checkReadable();
        this.checkChannelError();
        this.checkChannelTimeout();
        StreamElement element = this.queue.poll(timeout, unit);
        this.checkChannelError();
        if (element == null) {
            return null;
        }
        if (element == END_OF_STREAM) {
            return null;
        }
        this.trackConsumedDispatchId();
        return element;
    }

    private void trackConsumedDispatchId() {
        Long id = this.pendingDispatchIds.poll();
        if (id != null) {
            this.lastConsumedDispatchId = id;
        }
    }

    public boolean isFinished() {
        return this.finished;
    }

    public boolean isChannelTimedOut() {
        if (this.channelTimeoutMs <= 0L || this.finished || this.decodeError != null) {
            return false;
        }
        return CoreMetrics.currentTimeMillis() - this.lastReceivedTime > this.channelTimeoutMs;
    }

    private void checkChannelTimeout() {
        if (this.isChannelTimedOut()) {
            throw new StreamException(NopStreamErrors.ERR_STREAM_CHANNEL_TIMEOUT).param("timeoutMs", this.channelTimeoutMs);
        }
    }

    private void checkDecodeError() {
        if (this.decodeError != null) {
            throw new StreamException(NopStreamErrors.ERR_STREAM_STATE_ERROR, this.decodeError).param("detail", (Object)"Decode error in RemoteInputChannel");
        }
    }

    private void checkChannelError() {
        if (this.overflowError != null) {
            throw new StreamException(NopStreamErrors.ERR_STREAM_CHANNEL_OVERFLOW, this.overflowError).param("timeoutMs", (Object)this.enqueueOfferTimeoutMs).param("topic", this.topic);
        }
        this.checkDecodeError();
    }

    private void checkReadable() {
        if (!this.subscriptionActive) {
            throw new StreamException(NopStreamErrors.ERR_STREAM_INVALID_STATE).param("detail", (Object)"RemoteInputChannel is not subscribed (scope-converged, construct-only) \u2014 reading it is a wiring error");
        }
    }

    public long getChannelTimeoutMs() {
        return this.channelTimeoutMs;
    }

    public long getLastReceivedTime() {
        return this.lastReceivedTime;
    }

    public List<StreamElement> captureInFlightData(boolean barrierReceived) {
        StreamElement e;
        ArrayList<StreamElement> drained = new ArrayList<>();
        while ((e = this.queue.poll()) != null) {
            if (e == END_OF_STREAM) {
                if (this.queue.offer(END_OF_STREAM)) break;
                this.flagOverflow("captureInFlightData could not re-place the EOS sentinel (queue full)");
                break;
            }
            drained.add(e);
        }
        return drained;
    }

    public void injectElements(List<StreamElement> elements) {
        StreamElement e;
        if (elements == null || elements.isEmpty()) {
            return;
        }
        ArrayList<StreamElement> existing = new ArrayList<>();
        boolean sawEos = false;
        while ((e = this.queue.poll()) != null) {
            if (e == END_OF_STREAM) {
                sawEos = true;
                break;
            }
            existing.add(e);
        }
        for (StreamElement injected : elements) {
            if (this.queue.offer(injected)) continue;
            this.flagOverflow("injectElements could not enqueue a replayed in-flight record (queue full)");
            throw new StreamException(NopStreamErrors.ERR_STREAM_CHANNEL_OVERFLOW).param("topic", this.topic).param("detail", (Object)"Recovery injection exceeded the channel queue capacity");
        }
        for (StreamElement old : existing) {
            if (this.queue.offer(old)) continue;
            this.flagOverflow("injectElements could not re-enqueue existing buffered content (queue full)");
            throw new StreamException(NopStreamErrors.ERR_STREAM_CHANNEL_OVERFLOW).param("topic", this.topic).param("detail", (Object)"Recovery injection exceeded the channel queue capacity");
        }
        if (sawEos && !this.queue.offer(END_OF_STREAM)) {
            this.flagOverflow("injectElements could not re-place the EOS sentinel (queue full)");
        }
    }

    public void close() {
        if (this.subscription != null && !this.subscription.isCancelled()) {
            this.subscription.cancel();
        }
        ChannelQueueGauges.release(this);
        if (!this.finished) {
            this.finished = true;
            this.enqueueTerminalSentinel();
        }
    }

    private void enqueueTerminalSentinel() {
        if (this.queue.offer(END_OF_STREAM)) {
            return;
        }
        this.flagOverflow("could not enqueue the EOS sentinel (queue full) - reader unblocked via typed failure");
    }

    private void flagOverflow(String detail) {
        if (this.overflowError == null) {
            this.overflowError = new IllegalStateException(detail + " on topic=" + this.topic);
        }
        LOG.error("RemoteInputChannel overflow on topic={}: {}", this.topic, (Object)detail);
    }

    public int getCapacity() {
        return this.queueCapacity;
    }

    public int queueSize() {
        return this.queue.size();
    }

    void bindQueueGaugeHolder(AtomicReference<RemoteInputChannel> holder) {
        this.queueGaugeHolder = holder;
    }

    public boolean isOverflowed() {
        return this.overflowError != null;
    }

    public long getEnqueueOfferTimeoutMs() {
        return this.enqueueOfferTimeoutMs;
    }

    @Override
    public void onWireDecodeFailure(String topic, Object message, Throwable cause) {
        if (this.finished) {
            return;
        }
        this.decodeError = cause != null ? cause : new IllegalStateException("Undecodable wire message on topic=" + topic + ": " + String.valueOf(message));
        this.finished = true;
        this.enqueueTerminalSentinel();
        LOG.error("Wire-level decode failure on topic={} - failing channel typed (a data-plane consumer must never silently lose a record)", (Object)topic, (Object)cause);
    }

    private class EnvelopeConsumer
    implements IMessageConsumer,
    WireDecodeFailureAware,
    DispatchIdAwareMessageConsumer {
        private EnvelopeConsumer() {
        }

        @Override
        public void onWireDecodeFailure(String topic, Object message, Throwable cause) {
            RemoteInputChannel.this.onWireDecodeFailure(topic, message, cause);
        }

        @Override
        public void onDispatch(String dispatchTopic, Object message, IMessageConsumeContext context, long dispatchId) {
            RemoteInputChannel.this.pendingDispatchIds.add(dispatchId);
        }

        public Object onMessage(String topic, Object message, IMessageConsumeContext context) {
            boolean dataFaceReplay;
            if (RemoteInputChannel.this.finished) {
                return null;
            }
            if (!(message instanceof StreamMessageEnvelope)) {
                LOG.warn("Ignoring non-envelope message on topic={}: {}", (Object)topic, message);
                return null;
            }
            StreamMessageEnvelope envelope = (StreamMessageEnvelope)message;
            String messageType = envelope.getType();
            // WI6 S-E2 residual-fix refinement: the below-expected-epoch replay
            // allowance applies ONLY on a restore-activated channel
            // (recoveryReplayMode — subscription started at the checkpointed
            // consumption cursor, whose backlog is exactly the post-kill gap
            // filler). A channel subscribed from start keeps STRICT fencing: a
            // below-expected-epoch record is a stale producer's output and must
            // be discarded (sys-dao data-plane fencing contract).
            boolean bl = dataFaceReplay = RemoteInputChannel.this.recoveryReplayMode
                    && envelope.getEpochId() < RemoteInputChannel.this.expectedEpochId && ("STREAM_RECORD".equals(messageType) || "SIDE_OUTPUT_RECORD".equals(messageType) || "WATERMARK".equals(messageType) || "WATERMARK_STATUS".equals(messageType));
            if (envelope.getEpochId() != RemoteInputChannel.this.expectedEpochId && !dataFaceReplay) {
                ++RemoteInputChannel.this.staleEpochDrops;
                LOG.warn("Discarding fenced message: expected epochId={}, got={} type={} topic={} (got>expected after recovery = epoch desync; drops={})", RemoteInputChannel.this.expectedEpochId, envelope.getEpochId(), messageType, topic, RemoteInputChannel.this.staleEpochDrops);
                return null;
            }
            RemoteInputChannel.this.lastReceivedTime = CoreMetrics.currentTimeMillis();
            if ("CONTROL".equals(envelope.getType())) {
                Object payload = envelope.getPayload();
                if ("END_OF_STREAM".equals(payload)) {
                    RemoteInputChannel.this.finished = true;
                    RemoteInputChannel.this.enqueueTerminalSentinel();
                    return null;
                }
                LOG.warn("Ignoring unknown control payload on topic={}: {}", (Object)topic, payload);
                return null;
            }
            try {
                StreamElement element = StreamElementCodec.decode((StreamMessageEnvelope)envelope);
                if (!RemoteInputChannel.this.finished && !RemoteInputChannel.this.queue.offer(element, RemoteInputChannel.this.enqueueOfferTimeoutMs, TimeUnit.MILLISECONDS)) {
                    RemoteInputChannel.this.overflowError = new IllegalStateException("Enqueue offer timed out after " + RemoteInputChannel.this.enqueueOfferTimeoutMs + "ms with a full queue (no consumer progress) on topic=" + topic);
                    RemoteInputChannel.this.finished = true;
                    RemoteInputChannel.this.enqueueTerminalSentinel();
                    LOG.error("RemoteInputChannel enqueue overflow on topic={}: queue full with no consumer progress for {}ms \u2014 failing channel typed (downstream stalled); recovery re-subscription replays from the backend", (Object)topic, (Object)RemoteInputChannel.this.enqueueOfferTimeoutMs);
                }
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                RemoteInputChannel.this.decodeError = e;
                RemoteInputChannel.this.finished = true;
                RemoteInputChannel.this.enqueueTerminalSentinel();
                LOG.warn("Interrupted while enqueueing decoded element", (Throwable)e);
            }
            catch (Exception e) {
                RemoteInputChannel.this.decodeError = e;
                RemoteInputChannel.this.finished = true;
                RemoteInputChannel.this.enqueueTerminalSentinel();
                LOG.error("Failed to decode envelope on topic={}", (Object)topic, (Object)e);
            }
            return null;
        }
    }
}

/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.fraud.scenario;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import io.nop.api.core.util.ICancellable;
import io.nop.commons.lang.impl.Cancellable;
import io.nop.message.debezium.ChangeEvent;
import io.nop.message.debezium.ChangeEventMetadata;
import io.nop.message.debezium.DebeziumConfig;
import io.nop.message.debezium.DebeziumMessageSource;
import io.nop.message.debezium.engine.NopStreamOffsetBackingStore;
import io.nop.stream.connector.debezium.DebeziumCdcSourceFunction;
import io.nop.stream.core.exceptions.StreamException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_STATE_ERROR;

/**
 * S1 scenario CDC source: a deterministic replayable CDC event source built on the
 * production {@link DebeziumCdcSourceFunction} (composite-scenario-design.md §3.4.1 D1).
 *
 * <p>Only the message engine is a test double — injected through the documented
 * {@code createMessageSource} factory seam. Everything else is the production code
 * path: the replay position is tracked in {@link NopStreamOffsetBackingStore},
 * checkpointed into operator state under {@value DebeziumCdcSourceFunction#CDC_OFFSETS_KEY}
 * by the production {@code snapshotState}, and restored by the production
 * {@code initializeState}, so a recovered run resumes from the checkpointed replay
 * position (exactly-once source semantics, consistency REPLAYABLE).
 *
 * <p>Swapping this bean for a real {@code DebeziumCdcSourceFunction} (engine-backed)
 * is the "change one bean to get real CDC" upgrade path: the record shape
 * ({@link ChangeEvent}) and the source base class are identical.
 */
public class ReplayableCdcSourceFunction extends DebeziumCdcSourceFunction
        implements io.nop.stream.core.common.functions.source.RecoveryTailResumeSource {

    private static final long serialVersionUID = 1L;

    private static final Logger LOG = LoggerFactory.getLogger(ReplayableCdcSourceFunction.class);

    /**
     * Offset-store partition key holding the next-to-replay index (Debezium
     * next-to-consume semantics: the stored value is the index of the next event a
     * fresh engine would read).
     */
    static final ByteBuffer REPLAY_INDEX_KEY =
            ByteBuffer.wrap("fraud-s1-replay-idx".getBytes(StandardCharsets.UTF_8));

    private final List<Map<String, Object>> eventSpecs;
    private final long emitDelayMs;
    /**
     * Park time after the last event before signalling completion: gives the
     * engine's periodic checkpoint scheduler time to durably commit the rows
     * fired by the final watermarks (bounded-run determinism for scenario tests).
     */
    private final long finishLingerMs;
    /**
     * WI6 gated-scenario fixture (graph-ir plan 2591): hold-open window after the
     * fixture is exhausted — the source keeps the task in its main loop (emitting
     * cycled noise specs, NOT advancing the replay offset) until the deadline or
     * cancel. Kill drills fire MID-HOLD so the recovery trigger model has live
     * tasks to act on: with a fully drained bounded fixture the coordinator sees
     * COMPLETED subtasks (exempt from stall/liveness paths) and no recovery —
     * the fencing-rotation acceptance point is unsatisfiable in that topology.
     * 0 = off (bounded-run semantics unchanged).
     */
    private long holdOpenMs;
    /** Noise specs cycled during the hold window (never advancing the offset). */
    private List<Map<String, Object>> holdEventSpecs;

    /**
     * Parallel2Pc recovery protocol (see
     * {@link io.nop.stream.core.common.functions.source.RecoveryTailResumeSource}):
     * set by the distributed restore path — the durable edge queues are the
     * authoritative replay face, so this source suppresses its own fixture
     * replay (replay position pinned at end-of-input; the hold-open window
     * still runs so the recovery window keeps live tasks). volatile: written on
     * the restore/deploy wiring thread, read on the replay emitter thread.
     */
    private transient volatile boolean recoveryReplaySuppressed;

    /**
     * @param config     Debezium config; {@code name} must be set (connector-name
     *                   fail-fast is inherited)
     * @param eventSpecs the deterministic event fixture: each spec map holds
     *                   {@code op} ("c"/"u"/"d"), {@code ts} (event-time millis) and
     *                   {@code after} (column map with transactionId/userId/amount/
     *                   city/eventType). Serializable so subtask copies survive.
     * @param emitDelayMs pacing between emitted events (0 for maximal speed); lets
     *                   periodic checkpoints interleave with emission
     */
    public ReplayableCdcSourceFunction(DebeziumConfig config,
                                       List<Map<String, Object>> eventSpecs, long emitDelayMs) {
        this(config, eventSpecs, emitDelayMs, 0L);
    }

    public ReplayableCdcSourceFunction(DebeziumConfig config,
                                       List<Map<String, Object>> eventSpecs,
                                       long emitDelayMs, long finishLingerMs) {
        super(config);
        this.eventSpecs = new ArrayList<>(eventSpecs);
        this.emitDelayMs = emitDelayMs;
        this.finishLingerMs = finishLingerMs;
    }

    /** WI6 gated-drill option: keep the task alive (emitting cycled noise) for
     * {@code holdOpenMs} after the fixture drains; see the field javadoc. */
    public ReplayableCdcSourceFunction holdOpen(long holdOpenMs,
                                                List<Map<String, Object>> holdEventSpecs) {
        this.holdOpenMs = holdOpenMs;
        this.holdEventSpecs = holdEventSpecs == null ? null : new ArrayList<>(holdEventSpecs);
        return this;
    }

    /**
     * CRA 8.45 R4-05 W-02 (1.3-MA-03): the replay engine's failure channel. The
     * emitter records a replay failure here (volatile write); the finally-cancel in
     * the emitter only UNLOCKS super.run()'s wait loop — after super.run() returns,
     * {@link #run} rethrows the recorded failure typed so the task ends FAILED
     * instead of a disguised EOS. Subclass-owned field: the parent's pendingError is
     * private and reset on the parent's run entry, so it cannot carry this signal.
     * transient (deployment serialization face) / volatile (emitter → task thread
     * happens-before).
     */
    private transient volatile Throwable pendingReplayError;

    /**
     * CRA 8.45 R4-05 W-02 (1.3-MA-03): zero-parent-seam failure propagation. Entry
     * stale-reset mirrors the parent's pendingError reset (the same cross-run
     * lifecycle discipline as the 2512-④ cancelled reset): a late failure from a
     * PREVIOUS run must not kill a new run on a reused instance. super.run()'s own
     * failures stay authoritative (rethrown unchanged, the replay failure attached
     * as suppressed — same priority/suppressed doctrine as the parent family); a
     * recorded replay failure is rethrown after a NORMAL super.run() return, in the
     * parent's throwPendingError form (Exception rethrown directly, Throwable
     * wrapped in a typed StreamException). Declared residual (design C.1 S-1,
     * watch-only): a replay failure arriving AFTER run() returned is LOG-only.
     */
    @Override
    public void run(io.nop.stream.core.common.functions.source.SourceFunction.SourceContext<ChangeEvent> ctx)
            throws Exception {
        pendingReplayError = null;
        try {
            super.run(ctx);
        } catch (Exception parentError) {
            Throwable replay = pendingReplayError;
            if (replay != null && replay != parentError) {
                parentError.addSuppressed(replay);
            }
            throw parentError;
        }
        Throwable replay = pendingReplayError;
        if (replay != null) {
            if (replay instanceof Exception) {
                throw (Exception) replay;
            }
            throw new StreamException(ERR_STREAM_STATE_ERROR).param(ARG_DETAIL,
                    "CDC replay engine failed: " + replay);
        }
    }

    public List<Map<String, Object>> getEventSpecs() {
        return Collections.unmodifiableList(eventSpecs);
    }

    /**
     * Parallel2Pc recovery protocol: pins the replay position at end-of-input
     * (no fixture re-emission — the durable edge queues replay the post-cut
     * backlog); the hold-open window continues so the recovery window keeps
     * live tasks.
     */
    @Override
    public void resumeAtTail() {
        this.recoveryReplaySuppressed = true;
    }

    /**
     * 2511 C8-001 residual-face completion: the production {@code snapshotState} replaces the
     * store snapshot with the {@link io.nop.stream.connector.debezium.LastEmittedOffsetTracker}
     * last-emitted map (marker + per-server entries) once any event was emitted. This fixture's
     * resume position lives in its OWN store key {@link #REPLAY_INDEX_KEY}, which that synthesized
     * map does not carry — a restore would drop it and the replay engine would restart from index
     * 0 (re-emitting the already-consumed prefix). Merge the replay-index entry back into the
     * checkpoint map (same base64 byte encoding as
     * {@code NopStreamOffsetBackingStore.toSerializable}) so restore resumes at the consumed
     * boundary. The emitter writes the index AFTER the tracker's {@code onEmitted} on the same
     * thread, so the merged value is never fresher than the tracker boundary.
     */
    @Override
    public io.nop.stream.core.checkpoint.OperatorSnapshotResult snapshotState(long checkpointId)
            throws Exception {
        io.nop.stream.core.checkpoint.OperatorSnapshotResult result = super.snapshotState(checkpointId);
        NopStreamOffsetBackingStore store = getOffsetStore();
        if (store == null) {
            return result;
        }
        java.nio.ByteBuffer indexValue = store.getOffsets().get(REPLAY_INDEX_KEY);
        if (indexValue == null) {
            return result;
        }
        Map<String, String> offsets = castOffsetMap(
                result.getOperatorState(DebeziumCdcSourceFunction.CDC_OFFSETS_KEY));
        if (offsets == null) {
            return result;
        }
        offsets.put(base64Utf8(REPLAY_INDEX_KEY.array()), base64Utf8(indexValue.array()));
        return result;
    }

    private static String base64Utf8(byte[] bytes) {
        return java.util.Base64.getEncoder().encodeToString(bytes);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> castOffsetMap(Object raw) {
        return raw instanceof Map ? (Map<String, String>) raw : null;
    }

    @Override
    protected DebeziumMessageSource createMessageSource(DebeziumConfig config,
                                                        NopStreamOffsetBackingStore offsetStore) {
        List<ChangeEvent> events = new ArrayList<>(eventSpecs.size());
        for (Map<String, Object> spec : eventSpecs) {
            events.add(CdcEventFixtures.toChangeEvent(spec));
        }
        return new ReplayEngine(config, offsetStore, events);
    }

    /**
     * Deterministic replay engine: emits the fixture events from the offset-store
     * replay position, advancing the offset after every event, then signals source
     * completion by cancelling the outer source function (bounded run semantics).
     */
    private final class ReplayEngine extends DebeziumMessageSource {

        private final NopStreamOffsetBackingStore offsetStore;
        private final List<ChangeEvent> events;
        private volatile boolean cancelled;

        /**
         * CRA 8.45 R4-05 W-10 (1.3-C6-005): single-subscription gate + the engine
         * level reference stop() drives. A replay engine is ONE-SHOT — a second
         * subscription would concurrently replay the fixture and interleave
         * writeReplayIndex (the REPLAYABLE exactly-once violation); the gate makes
         * that usage typed-fail instead. {@code subscriptionRef} is written once
         * (CAS-guarded) and published before any stop(); volatile is sufficient.
         */
        private final AtomicBoolean subscribed = new AtomicBoolean(false);
        private volatile ReplaySubscription subscriptionRef;

        ReplayEngine(DebeziumConfig config, NopStreamOffsetBackingStore offsetStore,
                     List<ChangeEvent> events) {
            super(config, offsetStore);
            this.offsetStore = offsetStore;
            this.events = events;
        }

        @Override
        public ICancellable subscribe(Consumer<ChangeEvent> action) {
            // CRA 8.45 R4-05 W-10 (1.3-C6-005): typed rejection aligned with the
            // production DebeziumMessageSource.subscribe reject-if-stopped style
            // (typed + guidance detail; carrier semantics differ — a one-shot replay
            // engine, not a multi-subscription dispatch source).
            if (!subscribed.compareAndSet(false, true)) {
                throw new StreamException(ERR_STREAM_STATE_ERROR).param(ARG_DETAIL,
                        "subscribe() already called on this ReplayEngine; a second subscription "
                                + "would concurrently replay events and interleave writeReplayIndex "
                                + "(REPLAYABLE exactly-once violation) — create a new engine");
            }
            Thread emitter = new Thread(() -> runReplay(action), "fraud-s1-replay-cdc");
            emitter.setDaemon(true);
            emitter.start();
            ReplaySubscription sub = new ReplaySubscription();
            this.subscriptionRef = sub;
            return sub;
        }

        /**
         * CRA 8.45 R4-05 W-03 (1.3-MA-04): the cancel-callback registry delegates to
         * the platform {@link Cancellable} — check-and-set idempotent cancel, a
         * synchronized callback list, and per-callback isolation (one throwing
         * callback neither runs twice nor blocks the rest) replace the bare
         * ArrayList + full-replay loop. The engine loop's own cancelled flag stays
         * the emitter's exit mechanism (unchanged); every cancellation path (external
         * cancel / stop / parent teardown) drives the same delegate, so callbacks run
         * exactly once.
         */
        private final class ReplaySubscription implements ICancellable {
            private final Cancellable delegate = new Cancellable();

            @Override
            public boolean isCancelled() {
                return delegate.isCancelled();
            }

            @Override
            public String getCancelReason() {
                return delegate.getCancelReason();
            }

            @Override
            public void cancel(String reason) {
                ReplayEngine.this.cancelled = true;
                delegate.cancel(reason);
            }

            @Override
            public void appendOnCancel(Consumer<String> task) {
                delegate.appendOnCancel(task);
            }

            @Override
            public void removeOnCancel(Consumer<String> task) {
                delegate.removeOnCancel(task);
            }
        }

        private void runReplay(Consumer<ChangeEvent> action) {
            try {
                long resumeIndex = recoveryReplaySuppressed
                        ? events.size()
                        : readReplayIndex();
                for (int i = (int) resumeIndex; i < events.size(); i++) {
                    if (cancelled) {
                        break;
                    }
                    action.accept(events.get(i));
                    writeReplayIndex(i + 1L);
                    if (emitDelayMs > 0) {
                        Thread.sleep(emitDelayMs);
                    }
                }
                if (holdOpenMs > 0 && !cancelled) {
                    runHoldOpen(action);
                }
                if (finishLingerMs > 0 && !cancelled) {
                    Thread.sleep(finishLingerMs);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                // CRA 8.45 R4-05 W-02 (1.3-MA-03): record the failure on the
                // subclass-owned volatile channel — the finally-cancel below only
                // unlocks super.run()'s wait loop; run() rethrows the recorded
                // failure typed after super.run() returns, so the task ends FAILED
                // instead of a disguised EOS. LOG stays (observability face).
                ReplayableCdcSourceFunction.this.pendingReplayError = e;
                LOG.error("CDC replay engine failed; cancelling source so the job fails loudly", e);
            } finally {
                // Bounded source completion: the production run() loop only exits on
                // cancel/drain, so a completed replay must cancel its own source.
                ReplayableCdcSourceFunction.this.cancel();
            }
        }

        /**
         * Hold-open window: cycled noise emission, replay offset NOT advanced (the
         * noise is ephemeral — a recovery resumes at the fixture boundary and
         * re-enters the same hold). Timestamps roll forward monotonically from the
         * last fixture event so watermarks keep advancing; noise users never match
         * the fraud patterns, so the expected output set is unchanged.
         */
        private void runHoldOpen(Consumer<ChangeEvent> action) throws Exception {
            if (holdEventSpecs == null || holdEventSpecs.isEmpty()) {
                long deadline = System.currentTimeMillis() + holdOpenMs;
                while (!cancelled && System.currentTimeMillis() < deadline) {
                    Thread.sleep(Math.min(emitDelayMs > 0 ? emitDelayMs : 100L, 500L));
                }
                return;
            }
            long lastTs = 0L;
            for (Map<String, Object> spec : eventSpecs) {
                Object ts = spec.get("ts");
                if (ts instanceof Number n) {
                    lastTs = Math.max(lastTs, n.longValue());
                }
            }
            long ts = lastTs + 1000L;
            long deadline = System.currentTimeMillis() + holdOpenMs;
            int i = 0;
            while (!cancelled && System.currentTimeMillis() < deadline) {
                Map<String, Object> spec = new java.util.HashMap<>(holdEventSpecs.get(i % holdEventSpecs.size()));
                spec.put("ts", ts);
                ts += 1000L;
                i++;
                action.accept(CdcEventFixtures.toChangeEvent(spec));
                if (emitDelayMs > 0) {
                    Thread.sleep(emitDelayMs);
                }
            }
        }

        private long readReplayIndex() {
            if (offsetStore == null) {
                return 0L;
            }
            ByteBuffer value = offsetStore.getOffsets().get(REPLAY_INDEX_KEY);
            if (value == null) {
                return 0L;
            }
            String text = StandardCharsets.UTF_8.decode(
                    ByteBuffer.wrap(value.array(), value.position(), value.remaining())).toString();
            return Long.parseLong(text.trim());
        }

        private void writeReplayIndex(long nextIndex) {
            if (offsetStore == null) {
                return;
            }
            byte[] bytes = String.valueOf(nextIndex).getBytes(StandardCharsets.UTF_8);
            offsetStore.set(Collections.singletonMap(REPLAY_INDEX_KEY, ByteBuffer.wrap(bytes)), null);
        }

        @Override
        public synchronized void stop() {
            // CRA 8.45 R4-05 W-03 (1.3-MA-04): stop() is symmetric with cancel() —
            // it drives the registered subscription (whose cancel cascades to the
            // delegate registry AND the engine loop flag) instead of silently
            // bypassing the registry. Idempotent via the delegate's check-and-set:
            // a later external cancel() runs no callbacks a second time.
            cancelled = true;
            ReplaySubscription sub = this.subscriptionRef;
            if (sub != null) {
                sub.cancel(ICancellable.CANCEL_REASON_STOP);
            }
        }
    }

    /**
     * Fixture helpers shared by the source and the scenario tests: converts a
     * serializable event spec map into a {@link ChangeEvent} with the same record
     * shape a real Debezium engine produces.
     */
    public static final class CdcEventFixtures {

        private CdcEventFixtures() {
        }

        public static Map<String, Object> spec(String op, long ts, String transactionId, String userId,
                                               String amount, String city, String eventType) {
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("transactionId", transactionId);
            after.put("userId", userId);
            after.put("amount", amount);
            after.put("city", city);
            after.put("eventType", eventType);

            Map<String, Object> spec = new LinkedHashMap<>();
            spec.put("op", op);
            spec.put("ts", ts);
            spec.put("after", after);
            return spec;
        }

        public static ChangeEvent toChangeEvent(Map<String, Object> spec) {
            String op = String.valueOf(spec.get("op"));
            long ts = ((Number) spec.get("ts")).longValue();

            @SuppressWarnings("unchecked")
            Map<String, Object> after = (Map<String, Object>) spec.get("after");

            // plan 2511 C8-001 contract: the LastEmittedOffsetTracker requires a
            // usable position field (lsn here) plus a non-empty serverName on
            // every emitted event — position-less events fail typed. The replay
            // fixture synthesizes a deterministic lsn from the event ts so the
            // scenario satisfies the same contract as a real Debezium stream.
            ChangeEventMetadata metadata = new ChangeEventMetadata(
                    null, "fraud-server", "fraud", null, "transactions", "data",
                    null, null, ts, null);
            Map<String, Object> key = new LinkedHashMap<>();
            key.put("transactionId", after.get("transactionId"));
            return new ChangeEvent(metadata, op, null, after, key, ts);
        }
    }
}

/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.nop.stream.cep.operator;

import io.nop.core.lang.json.JsonTool;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ScheduledFuture;
import java.util.function.BiConsumer;
import java.util.stream.Stream;

import jakarta.annotation.Nullable;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.nop.api.core.util.Guard;
import io.nop.commons.tuple.Tuple2;
import io.nop.stream.cep.EventComparator;
import io.nop.stream.cep.NopCepConfigs;
import io.nop.stream.cep.configuration.SharedBufferCacheConfig;
import io.nop.stream.cep.functions.PatternProcessFunction;
import io.nop.stream.cep.functions.TimedOutPartialMatchHandler;
import io.nop.stream.cep.nfa.ComputationState;
import io.nop.stream.cep.nfa.NFA;
import io.nop.stream.cep.nfa.NFAState;
import io.nop.stream.cep.nfa.aftermatch.AfterMatchSkipStrategy;
import io.nop.stream.cep.nfa.compiler.NFACompiler;
import io.nop.stream.cep.nfa.sharedbuffer.SharedBuffer;
import io.nop.stream.cep.nfa.sharedbuffer.SharedBufferAccessor;
import io.nop.stream.cep.time.TimeContext;
import io.nop.stream.core.util.SnapshotCopyUtil;
import io.nop.stream.core.common.state.KeyedStateStore;
import io.nop.stream.core.common.state.MapState;
import io.nop.stream.core.common.state.MapStateDescriptor;
import io.nop.stream.core.common.state.ValueState;
import io.nop.stream.core.common.state.ValueStateDescriptor;
import io.nop.stream.core.common.state.VoidNamespace;
import io.nop.stream.core.common.state.backend.IKeyedStateBackend;
import io.nop.stream.core.common.state.backend.memory.MemoryKeyedStateBackend;
import io.nop.stream.core.common.typeutils.TypeSerializer;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.checkpoint.OperatorSnapshotResult;
import io.nop.stream.core.checkpoint.StateSnapshotContext;
import io.nop.stream.core.checkpoint.TaskLocation;
import io.nop.stream.core.operators.AbstractUdfStreamOperator;
import io.nop.stream.core.operators.TimerStateKeys;
import io.nop.stream.core.operators.InternalTimerService;
import io.nop.stream.core.operators.OneInputStreamOperator;
import io.nop.stream.core.operators.TimestampedCollector;
import io.nop.stream.core.metrics.StreamMetricsRegistries;
import io.nop.stream.core.streamrecord.StreamRecord;
import io.nop.stream.core.streamrecord.watermark.Watermark;
import io.nop.stream.core.util.OutputTag;

import io.micrometer.core.instrument.Counter;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_STATE;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_STATE_ERROR;

/**
 * CEP pattern operator for a keyed input stream. For each key, the operator creates a {@link NFA}
 * and a priority queue to buffer out of order elements. Both data structures are stored using the
 * managed keyed state.
 *
 * <p><b>Design note:</b> This operator uses a pluggable state backend architecture. The
 * {@link io.nop.stream.core.common.state.backend.IStateBackend} is injected via
 * {@link #setStateBackend(io.nop.stream.core.common.state.backend.IStateBackend)} before
 * {@link #open()} is called. In {@code open()}, the operator creates a keyed state backend from
 * the injected factory via {@code stateBackend.createKeyedStateBackend()}. If no state backend
 * is configured, the operator falls back to an in-memory keyed state store.
 *
 * <p>The keyed state restoration lifecycle uses deferred restore: during checkpoint recovery,
 * {@link #restoreState(io.nop.stream.core.checkpoint.OperatorSnapshotResult)} saves the pending
 * keyed state. When {@code open()} creates the keyed state backend,
 * {@link #applyPendingRestoreState()} is called to replay the saved state into the backend.
 *
 * @param <IN>  Type of the input elements
 * @param <KEY> Type of the key on which the input stream is keyed
 * @param <OUT> Type of the output elements
 */
public class CepOperator<IN, KEY, OUT>
        extends AbstractUdfStreamOperator<OUT, PatternProcessFunction<IN, OUT>>
        implements OneInputStreamOperator<IN, OUT>
{

    private static final long serialVersionUID = -4166778210774160757L;
    private static final Logger LOG = LoggerFactory.getLogger(CepOperator.class);

    private static final String LATE_ELEMENTS_DROPPED_METRIC_NAME = "numLateRecordsDropped";

    private final boolean isProcessingTime;

    @Nullable
    private final TypeSerializer<IN> inputSerializer;

    /**
     * The explicit key class
     * channel. Non-null pins the keyed state backend's key type at {@link #open()} —
     * the non-keyed global path always passes {@code Byte.class} (its
     * {@code NullByteKeySelector} is deterministic); keyed jobs may leave it null, in
     * which case the class is (i) captured from the first live key and (ii) persisted
     * into every checkpoint that carries keyed state, so a restore re-materializes it
     * BEFORE the backend is created and the {@code MemoryStateSerDe} key
     * re-materialization guard fires for all CEP keyed state.
     */
    @Nullable
    private final Class<KEY> keyClass;

    /**
     * Key class observed from the first live key (or an explicit restore).
     * Transient — it travels through checkpoints as the {@code cep-key-class} operator
     * state entry, never through Java serialization of the operator.
     */
    private transient Class<?> capturedKeyClass;

    /**
     * Key class read from a checkpoint in {@link #restoreState} (which runs
     * BEFORE {@link #open()}). Consumed once by {@link #resolveEffectiveKeyClass()}.
     */
    private transient Class<?> restoredKeyClass;

    ///////////////			State			//////////////

    private static final String NFA_STATE_NAME = "nfaStateName";

    /**
     * WI6 recovery-convergence diagnostic switch (system property, off by
     * default): when enabled, logs the consumed-record counter every 50 inputs
     * to distinguish "subscription dead, zero consumption" from "consuming but
     * the NFA never advances". Values are logged at DEBUG and never include the
     * business key, to keep user data out of the logs.
     */
    private static final boolean CEP_INPUT_TRACE =
            Boolean.getBoolean("nop.stream.cep.input-trace");
    private transient long traceCount;
    private static final String EVENT_QUEUE_STATE_NAME = "eventQueuesStateName";

    private final NFACompiler.NFAFactory<IN> nfaFactory;

    private transient ValueState<NFAState> computationStates;
    private transient MapState<Long, List<IN>> elementQueueState;
    private transient SharedBuffer<IN> partialMatches;

    private transient KeyedStateStore keyedStateStore;

    private transient InternalTimerService<VoidNamespace> internalTimerService;

    private transient NFA<IN> nfa;

    /**
     * Ledger of pending timers, scoped per key: key -> sorted pending
     * timestamps. In event-time mode it carries the event-time timers (driven by
     * watermark advancement via {@code processWatermark}); in processing-time
     * mode it mirrors every processing-time registration (bucket + window
     * timers, CEP-01) because the bucket drain reads its candidates from this
     * ledger. Timers are registered under the key that is current at registration
     * time (set by the upstream {@code KeyExtractingOutput} before
     * {@code processElement}); the watermark drain
     * ({@link #processWatermark}) switches to each key's context before running
     * {@link #onEventTime(long)} so every key's queue and NFA state are advanced, not
     * just the last processed element's key — the processing-time callbacks capture
     * and restore their owning key the same way.
     *
     * <p>A key's entry is removed once all of its timers are consumed, so the map is
     * bounded by the number of keys with genuinely pending work.
     */
    private transient Map<Object, TreeSet<Long>> registeredEventTimeTimersByKey;

    /**
     * Keys whose restored ledger has been reconciled against their queue buckets
     * (plan 2279 Q1). Legacy checkpoints may carry queue buckets without matching
     * ledger entries; the first drain of a key backfills its ledger from the
     * observed buckets, after which the ledger-superset invariant (every bucket has
     * a ledger entry, maintained by {@code registerTimer}) holds for that key.
     */
    private transient Set<Object> reconciledTimerKeys;

    /**
     * CRA 8.43 R4-03 W-10 (C8-002, adjudication C.2): subtask-level count of
     * in-flight buffered match events across ALL keys (incremented at
     * {@link #bufferEvent}, decremented at the drainDueBuckets bucket-removal
     * point). Single-task-thread mailbox model — a plain field, no atomics.
     * Transient: a restore restarts the count at 0, so the protection covers
     * the post-restore growth (under-counts the restored backlog itself — a
     * guard weakening, not a false kill; declared in the owner doc).
     */
    private transient long bufferedEvents;

    /**
     * CRA 8.43 R4-03 W-10: the subtask-level match-buffer cap, loaded from
     * {@link NopCepConfigs#MATCH_BUFFER_MAX_EVENTS} at {@link #open()} and
     * fail-fast rejected when {@code <= 0}.
     */
    private transient long matchBufferMaxEvents;

    /**
     * Comparator for secondary sorting. Primary sorting is always done on time.
     */
    private final EventComparator<IN> comparator;

    /**
     * {@link OutputTag} to use for late arriving events. Elements with timestamp smaller than the
     * current watermark will be emitted to this.
     */
    private final OutputTag<IN> lateDataOutputTag;

    /**
     * Strategy which element to skip after a match was found.
     */
    private final AfterMatchSkipStrategy afterMatchSkipStrategy;

    /**
     * Context passed to user function.
     */
    private transient ContextFunctionImpl context;

    /**
     * Main output collector, that sets a proper timestamp to the StreamRecord.
     */
    private transient TimestampedCollector<OUT> collector;

    /**
     * Wrapped RuntimeContext that limits the underlying context features.
     */
    private transient CepRuntimeContext cepRuntimeContext;

    /**
     * Thin context passed to NFA that gives access to time related characteristics.
     * RF-4 (nop-stream-refactor-roadmap): the former single-method
     * {@code cep/time/TimerService} was a strict subset of {@link TimeContext} and
     * was deleted — the NFA now receives the operator's {@link ContextFunctionImpl}
     * (a {@code PatternProcessFunction.Context}, itself a {@code TimeContext}) so
     * cep/time converges on the single {@code TimeContext} interface.
     */
    private transient TimeContext userTimerService;

    // ------------------------------------------------------------------------
    // Metrics
    // ------------------------------------------------------------------------

    /**
     * Counter for events dropped because they arrived late (event timestamp at or
     * before the current watermark and no late-data side output configured).
     * Registered against the process metrics registry in {@link #open()}.
     */
    private transient Counter numLateRecordsDropped;

    /**
     * R5-CEP-03: per-instance scope tags for {@link #numLateRecordsDropped}.
     * A single JVM-level untagged counter was shared by every CepOperator
     * instance (all subtasks, all jobs, all patterns), cross-contaminating
     * drop counts. The deployment {@code TaskLocation} flows in through
     * the provider's setup context; instances opened without a location
     * (embedded/test usage) fall back to instance identity so two instances
     * never share a meter.
     */
    private transient String lateDropMetricOperator;
    private transient String lateDropMetricSubtask;

    private transient long currentWatermark = Long.MIN_VALUE;

    private transient boolean watermarkRestored = false;

    /**
     * Handle of the periodic cache-statistics timer registered via
     * {@link ProcessingTimeService#registerTimer(long, ProcessingTimeCallback)}. Held so that
     * {@link #close()} can cancel it via {@link #releaseCacheStatisticsTimer()}.
     *
     * <p>This timer is intentionally <b>separate</b> from {@link #internalTimerService}
     * ({@code InternalTimerService<VoidNamespace>}) and {@link #userTimerService}: those route
     * to {@link #onProcessingTime(long)} which performs CEP event processing
     * (drain elementQueue / advanceTime / processEvent / updateNFA). The cache-statistics
     * timer uses a dedicated {@code ProcessingTimeCallback} ({@link #onCacheStatisticsTimer})
     * so periodic logging never triggers CEP event processing.
     */
    private transient ScheduledFuture<?> cacheStatsTimerFuture;

    /**
     * Cache-statistics logging interval in milliseconds, captured from
     * {@link NopCepConfigs#CEP_CACHE_STATISTICS_INTERVAL} at {@link #open()} time and reused
     * by {@link #onCacheStatisticsTimer} when re-arming the timer (anchored to fire time, not
     * current time, to avoid drift).
     */
    private transient long cacheStatsIntervalMs;

    public CepOperator(
            @Nullable final TypeSerializer<IN> inputSerializer,
            final boolean isProcessingTime,
            final NFACompiler.NFAFactory<IN> nfaFactory,
            @Nullable final EventComparator<IN> comparator,
            @Nullable final AfterMatchSkipStrategy afterMatchSkipStrategy,
            final PatternProcessFunction<IN, OUT> function,
            @Nullable final OutputTag<IN> lateDataOutputTag) {
        this(inputSerializer, isProcessingTime, nfaFactory, comparator, afterMatchSkipStrategy,
                function, lateDataOutputTag, null);
    }

    /**
     * Full constructor with the explicit key class channel. See
     * {@link #keyClass}.
     */
    public CepOperator(
            @Nullable final TypeSerializer<IN> inputSerializer,
            final boolean isProcessingTime,
            final NFACompiler.NFAFactory<IN> nfaFactory,
            @Nullable final EventComparator<IN> comparator,
            @Nullable final AfterMatchSkipStrategy afterMatchSkipStrategy,
            final PatternProcessFunction<IN, OUT> function,
            @Nullable final OutputTag<IN> lateDataOutputTag,
            @Nullable final Class<KEY> keyClass) {
        super(function);

        this.inputSerializer = inputSerializer; // nullable: SharedBuffer accepts but does not use the serializer
        this.nfaFactory = Guard.notNull(nfaFactory, "nfaFactory");
        this.keyClass = keyClass;

        this.isProcessingTime = isProcessingTime;
        this.comparator = comparator;
        this.lateDataOutputTag = lateDataOutputTag;

        if (afterMatchSkipStrategy == null) {
            this.afterMatchSkipStrategy = AfterMatchSkipStrategy.noSkip();
        } else {
            this.afterMatchSkipStrategy = afterMatchSkipStrategy;
        }
    }

    /**
     * Provider-based per-subtask instantiation (graph-ir design §3.5). A private
     * instance per subtask closes the three faces of the removed shared-instance
     * path (runtime context last-writer-wins, N-times open, first-close releases
     * all resources). NFA factory and user function go through
     * {@link #serializationRoundTripCopy} (private per-subtask copies; the ONLY
     * exception remains the explicit shareable-leaf carve-out for compiled XLang
     * functions). R5-CEP-03: the deployment {@code TaskLocation} from the setup
     * context flows into the copy so the {@code numLateRecordsDropped} counter
     * registers under a per-job/per-vertex/per-subtask scope.
     */
    @Override
    public io.nop.stream.core.assembly.OperatorProvider provider() {
        return ctx -> {
            CepOperator<IN, KEY, OUT> copy = new CepOperator<>(
                    inputSerializer,
                    isProcessingTime,
                    serializationRoundTripCopy(nfaFactory),
                    // Audit 2026-12-30 (CEP finding 2): the comparator was passed by
                    // REFERENCE while nfaFactory/userFunction got private copies — a
                    // stateful user EventComparator (consumed by sort()) would be shared
                    // by all subtasks (cross-thread mutation, nondeterministic bucket
                    // ordering), contradicting the per-subtask-private-copy doctrine this
                    // provider documents. Same round-trip isolation as the other
                    // user-supplied objects; non-serializable comparators fail typed.
                    serializationRoundTripCopy(comparator),
                    afterMatchSkipStrategy,
                    serializationRoundTripCopy(getUserFunction()),
                    lateDataOutputTag,
                    keyClass);
            io.nop.stream.core.checkpoint.TaskLocation location = ctx.getLocation();
            copy.lateDropMetricOperator = location.getJobId() + "." + location.getPipelineId()
                    + "." + location.getVertexId();
            copy.lateDropMetricSubtask = String.valueOf(location.getTaskIndex());
            return copy;
        };
    }

    /**
     * plan 2511 C1-001: Java-serialization round-trip deep copy. Used by
     * {@link #provider()} setup to give every subtask private NFA condition
     * graphs and a private user function. Non-serializable user conditions or
     * functions fail typed here with guidance instead of silently falling back
     * to the shared (unsafe) instance.
     *
     * <p><b>Shareable-leaf carve-out (plan 2511 deviation, live evidence
     * {@code TestS1CdcPipelineE2E}, red log {@code _tmp/2511-s1-solo.log}):</b>
     * XPL-script pattern conditions wrap compiled XLang functions
     * (e.g. {@code io.nop.xlang.exec.MakeScopeEvalFunction}) which are NOT
     * {@link Serializable} — the scripted-scenario form of the E2E fraud
     * pipeline round-trip failed typed with {@code NotSerializableException},
     * blocking a legitimate production shape. Compiled XLang functions are
     * immutable executables evaluated against a CALLER-PROVIDED
     * {@code IEvalScope}; they carry no per-subtask state and implement no
     * RichFunction lifecycle ({@code setRuntimeContext}/open/close never touch
     * them — {@code FunctionUtils} only dispatches to {@code RichFunction}).
     * Sharing such a leaf by reference therefore reopens NONE of the three
     * adjudication-② faces (condition graph privacy, ctx slots, udf lifecycle —
     * the udf face depends solely on RichFunction state these objects do not
     * have). During the round trip they are substituted by a {@link ShareRef}
     * whose {@code readResolve} hands back the SAME shared instance; the
     * surrounding condition objects are still deep-copied, so the condition
     * graph stays private per subtask. The carve-out is name-scoped to
     * {@code io.nop.xlang.*} classes: any OTHER non-Serializable leaf still
     * fails typed — there is no general silent sharing fallback.
     */
    private static <X> X serializationRoundTripCopy(X obj) {
        if (obj == null) {
            return null;
        }
        try {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            try (java.io.ObjectOutputStream oos = new java.io.ObjectOutputStream(bos) {
                {
                    // The default ObjectOutputStream does NOT enable object
                    // replacement; the shareable-leaf carve-out needs it on.
                    enableReplaceObject(true);
                }

                @Override
                protected Object replaceObject(Object o) {
                    if (isShareableCompiledXlangFunction(o)) {
                        return new ShareRef(o);
                    }
                    return o;
                }
            }) {
                oos.writeObject(obj);
            }
            try (java.io.ObjectInputStream ois = new java.io.ObjectInputStream(
                    new java.io.ByteArrayInputStream(bos.toByteArray()))) {
                @SuppressWarnings("unchecked")
                X copy = (X) ois.readObject();
                return copy;
            }
        } catch (Exception e) {
            throw new StreamException(ERR_STREAM_INVALID_STATE, e)
                    .param(ARG_DETAIL, "per-subtask CEP instantiation requires the NFA factory, the pattern conditions "
                            + "and the user function to be Serializable (per-subtask private copies; only "
                            + "stateless compiled io.nop.xlang.* eval functions are exempted as shareable "
                            + "leaves): " + obj.getClass().getName() + " failed serialization round-trip");
        }
    }

    /**
     * The explicit whitelist of the shareable-leaf carve-out: a compiled XLang
     * eval function — NOT user-serializable, NOT a RichFunction (no udf
     * lifecycle state), and defined by the {@code io.nop.xlang} engine (whose
     * compiled functions are immutable executables over caller-provided scopes).
     * Everything else that is not Serializable keeps failing typed.
     */
    private static boolean isShareableCompiledXlangFunction(Object o) {
        return o instanceof io.nop.core.lang.eval.IEvalFunction
                && !(o instanceof java.io.Serializable)
                && !(o instanceof io.nop.stream.core.common.functions.RichFunction)
                && o.getClass().getName().startsWith("io.nop.xlang.");
    }

    /**
     * Serializable stand-in for a shareable leaf: holds only an id on the wire
     * and resolves back to the shared instance on read. The pool is
     * JVM-scoped and bounded by the number of distinct compiled XLang functions
     * in deployed job graphs (a handful per job) — the shared references are the
     * same immutable compiled objects the rest of the platform reuses anyway.
     */
    private static final java.util.concurrent.ConcurrentHashMap<Integer, Object>
            SHAREABLE_LEAF_POOL = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Upper bound on pooled shareable leaves. The pool has no eviction (entries are read
     * back via {@code readResolve} by deserializing copies), so a pathological graph that
     * produces a distinct non-serializable leaf per copy would otherwise grow it without
     * limit. Past the cap new leaves are simply not pooled — each deserialization of the
     * same id fails typed, and fresh ids behave as ordinary serialized objects.
     */
    private static final int SHAREABLE_LEAF_POOL_MAX_ENTRIES = 1024;

    private static final java.util.concurrent.atomic.AtomicInteger
            SHAREABLE_LEAF_SEQ = new java.util.concurrent.atomic.AtomicInteger();

    private static final class ShareRef implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        private final int id;

        ShareRef(Object target) {
            // Bounded pool (see SHAREABLE_LEAF_POOL_MAX_ENTRIES): past the cap fail typed
            // at copy time — the shareable carve-out cannot fall back to plain
            // serialization (the target is deliberately non-Serializable), so an unpooled
            // id would only defer the failure to readResolve.
            if (SHAREABLE_LEAF_POOL.size() >= SHAREABLE_LEAF_POOL_MAX_ENTRIES) {
                throw new StreamException(ERR_STREAM_INVALID_STATE)
                        .param(ARG_DETAIL, "shareable XLang function copy pool exceeded "
                                + SHAREABLE_LEAF_POOL_MAX_ENTRIES + " entries; refusing to pool "
                                + "further leaves: " + target.getClass().getName());
            }
            this.id = SHAREABLE_LEAF_SEQ.incrementAndGet();
            SHAREABLE_LEAF_POOL.put(id, target);
        }

        private Object readResolve() {
            Object shared = SHAREABLE_LEAF_POOL.get(id);
            if (shared == null) {
                throw new StreamException(ERR_STREAM_INVALID_STATE)
                        .param(ARG_DETAIL, "shareable XLang function leaf lost from the copy pool: id=" + id);
            }
            return shared;
        }
    }

    /** Scope tag this instance's drop counter registers under (test-visible). */
    String getLateDropMetricOperatorTag() {
        return effectiveLateDropOperatorTag();
    }

    /** Subtask scope tag this instance's drop counter registers under (test-visible). */
    String getLateDropMetricSubtaskTag() {
        return effectiveLateDropSubtaskTag();
    }

    private String effectiveLateDropOperatorTag() {
        return lateDropMetricOperator != null
                ? lateDropMetricOperator
                : "cep@" + Integer.toHexString(System.identityHashCode(this));
    }

    private String effectiveLateDropSubtaskTag() {
        return lateDropMetricSubtask != null ? lateDropMetricSubtask : "-1";
    }

    @Override
    public void open() throws Exception {
        super.open();
        if (!watermarkRestored) {
            currentWatermark = Long.MIN_VALUE;
        }
        watermarkRestored = false;

        // Ordering invariant: restoreState() runs BEFORE open() — resolveKeyedBackend()
        // replays the deferred checkpoint restore, and initTimerLedger() keeps every
        // timer already restored from a checkpoint.
        resolveKeyedBackend();
        initStateAccess();
        initTimerLedger();

        // CRA 8.43 R4-03 W-10: load the match-buffer envelope at open and fail
        // fast on a nonsensical (non-positive) declaration.
        this.matchBufferMaxEvents = NopCepConfigs.MATCH_BUFFER_MAX_EVENTS.get();
        if (this.matchBufferMaxEvents <= 0) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "Invalid CEP config: nop.cep.pipeline.match-buffer.max-events ("
                            + this.matchBufferMaxEvents + ") must be > 0 — it bounds the "
                            + "subtask-level in-flight match-buffer events");
        }
        this.bufferedEvents = 0;

        internalTimerService = createTimerService();

        // R5 CEP-7: processing-time mode must re-arm wall-clock timers from the
        // restored ledger — the ledger survives the checkpoint but the wall-clock
        // registrations do not, and without re-arm a quiet key's window timeout
        // never fires (in-flight matches lost + state leak). Only the earliest
        // pending timestamp per key gets a wall-clock registration: the fire
        // callback drains the full due set for that key (audit-sanctioned shape).
        // Event-time mode self-heals via watermark + ledger and is untouched.
        if (isProcessingTime && registeredEventTimeTimersByKey != null
                && getProcessingTimeService() != null) {
            for (Map.Entry<Object, java.util.TreeSet<Long>> entry : registeredEventTimeTimersByKey.entrySet()) {
                Object key = entry.getKey();
                if (key == null || entry.getValue().isEmpty()) {
                    continue;
                }
                setCurrentKey(key);
                internalTimerService.registerProcessingTimeTimer(
                        io.nop.stream.core.common.state.VoidNamespace.INSTANCE,
                        entry.getValue().first() + 1);
            }
        }

        initNfa();

        context = new ContextFunctionImpl();
        collector = new TimestampedCollector<>(output);
        userTimerService = context;

        // R5-CEP-03: register the drop counter under an operator/subtask scope —
        // the previously shared JVM-level counter accumulated every instance's
        // drops (multi subtask / multi job) into one number. The scope comes
        // from the deployment TaskLocation (provider setup context);
        // location-less instances fall back to instance identity.
        this.numLateRecordsDropped = StreamMetricsRegistries.registry()
                .counter(LATE_ELEMENTS_DROPPED_METRIC_NAME,
                        "operator", effectiveLateDropOperatorTag(),
                        "subtask", effectiveLateDropSubtaskTag());

        // Register the periodic cache-statistics timer on a dedicated ProcessingTimeCallback
        // (NOT via internalTimerService/userTimerService — those route to onProcessingTime
        // which drives CEP event processing). See SharedBuffer.logCacheStatistics() and
        // onCacheStatisticsTimer for the consumer side.
        registerCacheStatisticsTimer();
    }

    /**
     * Creates the keyed state backend and binds {@link #keyedStateStore} to it. The
     * backend is created from the injected {@code stateBackend} with the resolved
     * key class; when no state backend is configured the operator falls back to an
     * in-memory keyed state store. A successfully created backend also replays the
     * deferred restore saved by
     * {@link #restoreState(OperatorSnapshotResult)}, which runs BEFORE {@link #open()}.
     */
    private void resolveKeyedBackend() throws Exception {
        IKeyedStateBackend<?> backend = getKeyedStateBackend();
        if (backend == null && this.stateBackend != null) {
            // Create the keyed backend with the RESOLVED key class, never
            // a bare Object.class: an explicit key class (non-keyed path pins
            // Byte.class) or the class carried by the restored checkpoint makes the
            // MemoryStateSerDe key re-materialization guard fire for every CEP keyed
            // state (nfaState / eventQueues / SharedBuffer) — without it, non-String
            // keys came back from the JSON persist round-trip as drifted classes
            // (e.g. Long -> Integer) and every runtime lookup missed (silent state
            // loss). A fresh keyed run with unknown class keeps Object.class (safe
            // in-memory; the first live key's class is captured and persisted so the
            // NEXT restore resolves it).
            Class<?> effectiveKeyClass = resolveEffectiveKeyClass();
            // R5 CEP-1: the RocksDB backend ignores the JavaStreamSerializer
            // contract the CEP descriptors rely on (SharedBuffer Lockable is not
            // JSON-serializable) — the known-unusable combination is pinned as a
            // deployment-time typed error instead of silent first-read corruption.
            if (this.stateBackend.getClass().getName().contains("RocksDB")) {
                throw new StreamException(ERR_STREAM_STATE_ERROR)
                        .param(ARG_DETAIL, "CEP operators do not support the RocksDB state"
                                + " backend (SharedBuffer Lockable is not JSON-serializable and"
                                + " the RocksDB backend ignores the JavaStreamSerializer"
                                + "contract) — use the Memory state backend");
            }
            this.keyedStateBackend = this.stateBackend.createKeyedStateBackend(effectiveKeyClass);
            // Apply deferred state restore (from checkpoint recovery before open())
            applyPendingRestoreState();
            backend = getKeyedStateBackend();
        }
        if (backend != null) {
            keyedStateStore = backend;
        } else {
            LOG.warn("CepOperator opened without a configured state backend; falling back to " +
                    "MemoryKeyedStateBackend. Checkpoint consistency is not guaranteed. " +
                    "Ensure a state backend is configured when checkpointing is enabled.");
            keyedStateStore = new MemoryKeyedStateBackend<>(resolveEffectiveKeyClass());
        }
    }

    /**
     * Assembles the keyed state access: the NFA computation states (carried
     * through checkpoints as a Java-stream serialized byte[]), the per-timestamp event
     * queues and the SharedBuffer holding the partial matches.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private void initStateAccess() {
        // The NFA state graph (queues / DeweyNumber / node
        // references) is not JSON-@DataBean-shaped, so its ValueState uses a
        // Java-stream serializer and travels through the JSON snapshot as byte[].
        // Without this, every checkpoint persist of a CEP operator failed with
        // only-data-bean-is-serializable and the sink never committed.
        ValueStateDescriptor<NFAState> nfaStateDescriptor =
                new ValueStateDescriptor<>(NFA_STATE_NAME, NFAState.class);
        nfaStateDescriptor.setSerializer(
                io.nop.stream.core.common.typeutils.JavaStreamSerializer.of());
        computationStates = keyedStateStore.getState(nfaStateDescriptor);
        // MapStateDescriptor does not support generic type tokens for value class;
        // (Class) List.class is used as a raw class hint, actual generic safety is ensured by usage
        // raw cast intentional - type erased at runtime
        elementQueueState = keyedStateStore.getMapState(
                new MapStateDescriptor<>(EVENT_QUEUE_STATE_NAME, Long.class, (Class) List.class));
        partialMatches = new SharedBuffer<>(keyedStateStore, inputSerializer, new SharedBufferCacheConfig());
    }

    /**
     * Initializes the per-key event-time timer ledger. restoreState() may run
     * BEFORE open() (the order pinned by TestCepCheckpointRestoreE2E), so only
     * initialize the timer registry when it is still null. An unconditional
     * rebuild would wipe every timer restored from a checkpoint — the storage side
     * persists them, but the consumption side would silently lose them on open().
     */
    private void initTimerLedger() {
        if (registeredEventTimeTimersByKey == null) {
            registeredEventTimeTimersByKey = new LinkedHashMap<>();
        }
    }

    /**
     * Creates the {@link InternalTimerService} that drives CEP timer callbacks.
     * Processing-time timer registrations capture the registering key, because the
     * processing-time service delivers callbacks without any key context; event-time
     * timers are tracked in the per-key ledger
     * ({@link #registeredEventTimeTimersByKey}) and iterated from its snapshot.
     */
    private InternalTimerService<VoidNamespace> createTimerService() {
        return new InternalTimerService<VoidNamespace>() {
            @Override
            public long currentProcessingTime() {
                return getProcessingTimeService().getCurrentProcessingTime();
            }

            @Override
            public long currentWatermark() {
                return CepOperator.this.currentWatermark;
            }

            @Override
            public void registerProcessingTimeTimer(VoidNamespace namespace, long time) {
                // Capture the registering key: the processing-time service delivers
                // callbacks on the task thread but WITHOUT any key context, so the
                // callback must restore the owning key's context before running the
                // per-key drain (onProcessingTime). Without this, a multi-key stream
                // would drain only whatever key happened to be current at fire time.
                Object registeringKey = currentRegistrationKey();
                getProcessingTimeService().registerTimer(time, t -> {
                    try {
                        setCurrentKey(registeringKey);
                        onProcessingTime(t);
                    } catch (Exception e) {
                        throw new StreamException(ERR_STREAM_STATE_ERROR, e).param(ARG_DETAIL, "onProcessingTime timer callback");
                    }
                });
            }

            @Override
            public void deleteProcessingTimeTimer(VoidNamespace namespace, long time) {
            }

            @Override
            public void registerEventTimeTimer(VoidNamespace namespace, long time) {
                registerEventTimeTimerForKey(currentRegistrationKey(), time);
            }

            @Override
            public void deleteEventTimeTimer(VoidNamespace namespace, long time) {
                deleteEventTimeTimerForKey(currentRegistrationKey(), time);
            }

            @Override
            public void forEachEventTimeTimer(BiConsumer<VoidNamespace, Long> consumer) {
                for (Map.Entry<Object, TreeSet<Long>> entry : snapshotTimersByKey().entrySet()) {
                    for (Long time : new TreeSet<>(entry.getValue())) {
                        consumer.accept(VoidNamespace.INSTANCE, time);
                    }
                }
            }

            @Override
            public void forEachProcessingTimeTimer(BiConsumer<VoidNamespace, Long> consumer) {
            }
        };
    }

    /**
     * Creates the per-subtask {@link NFA} and opens it with a {@link CepRuntimeContext}
     * bound to the keyed state store.
     */
    private void initNfa() {
        nfa = nfaFactory.createNFA();

        cepRuntimeContext = new CepRuntimeContext(new io.nop.stream.core.common.functions.RuntimeContext() {
            @Override public int getIndexOfThisSubtask() { return 0; }
            @Override public int getNumberOfParallelSubtasks() { return 1; }
            @Override public String getTaskName() { return "cep-operator"; }
        }, keyedStateStore);
        // Pass an empty Configuration (same as AbstractUdfStreamOperator.open() gives the UDF)
        // so user RichIterativeCondition.open(Configuration) implementations can safely
        // dereference their parameters argument.
        nfa.open(cepRuntimeContext, new io.nop.stream.core.configuration.Configuration() {});
    }

    /**
     * Registers the first fire of the cache-statistics timer via
     * {@link ProcessingTimeService#registerTimer(long, ProcessingTimeCallback)} and stores the
     * returned {@link ScheduledFuture} so {@link #releaseCacheStatisticsTimer()} can cancel it
     * on {@link #close()}.
     */
    private void registerCacheStatisticsTimer() {
        java.time.Duration interval = NopCepConfigs.CEP_CACHE_STATISTICS_INTERVAL.get();
        this.cacheStatsIntervalMs = interval.toMillis();
        if (cacheStatsIntervalMs <= 0) {
            // Non-positive interval disables periodic statistics; do not register a timer that
            // would never fire or fire in a tight loop. Explicit rather than silently skipping.
            LOG.warn("CEP cache statistics timer disabled: interval={}ms (non-positive)",
                    cacheStatsIntervalMs);
            return;
        }
        if (getProcessingTimeService() == null) {
            // Production path injects a real service before open(); a null here means the
            // operator was opened outside a task (direct unit-test usage) with no service.
            // Explicit WARN (not silent skip) so a missing wiring is visible in logs.
            LOG.warn("CEP cache statistics timer not registered: no ProcessingTimeService was "
                    + "injected into the operator chain before open()");
            return;
        }
        long firstFire = getProcessingTimeService().getCurrentProcessingTime() + cacheStatsIntervalMs;
        this.cacheStatsTimerFuture = getProcessingTimeService().registerTimer(
                firstFire, this::onCacheStatisticsTimer);
    }

    /**
     * Dedicated {@link ProcessingTimeService.ProcessingTimeCallback} for periodic cache
     * statistics logging. Logs current stats via {@link SharedBuffer#logCacheStatistics()} and
     * re-arms the timer anchored to the fire timestamp (not current time) to avoid drift.
     *
     * <p><b>Must remain separate from {@link #onProcessingTime(long)}</b>: that callback
     * performs CEP event processing (drain elementQueue / advanceTime / processEvent /
     * updateNFA) and must not be triggered by the cache-statistics timer.
     */
    void onCacheStatisticsTimer(long timestamp) {
        if (partialMatches != null) {
            partialMatches.logCacheStatistics();
        }
        if (cacheStatsIntervalMs > 0) {
            // Re-arm anchored to the fire time (not current time) to avoid drift.
            cacheStatsTimerFuture = getProcessingTimeService().registerTimer(
                    timestamp + cacheStatsIntervalMs, this::onCacheStatisticsTimer);
        }
    }

    /**
     * Cancels the periodic cache-statistics timer (if registered). Called from {@link #close()}.
     *
     * <p>Idempotent: a {@code null} future (timer never registered, or close called twice)
     * is a no-op — there is genuinely nothing to release.
     */
    void releaseCacheStatisticsTimer() {
        if (cacheStatsTimerFuture != null) {
            cacheStatsTimerFuture.cancel(false);
            cacheStatsTimerFuture = null;
        }
    }

    @Override
    public void close() throws Exception {
        super.close();
        // Cancel the periodic cache-statistics timer (close-time cleanup). Done before
        // releasing partialMatches so the timer does not fire during teardown.
        releaseCacheStatisticsTimer();
        if (nfa != null) {
            nfa.close();
        }
    }

    private static final String WATERMARK_STATE_NAME = "cep-current-watermark";
    private static final String EVENT_TIME_TIMERS_STATE_NAME = TimerStateKeys.CEP_EVENT_TIME_TIMERS;

    @Override
    public OperatorSnapshotResult snapshotState(StateSnapshotContext context) throws Exception {
        OperatorSnapshotResult result = super.snapshotState(context);
        result.putOperatorState(WATERMARK_STATE_NAME, currentWatermark);
        // Persist the effective key class so the NEXT restore creates the
        // keyed backend typed (MemoryStateSerDe re-materialization guard fires). Only
        // meaningful when the class is actually known (explicit channel or captured
        // from the first live key); Object.class is the "unknown" sentinel and is not
        // persisted (restoring it would pin the drift-prone untyped backend).
        Class<?> effectiveKeyClass = resolveEffectiveKeyClass();
        if (effectiveKeyClass != Object.class) {
            result.putOperatorState(KEY_CLASS_STATE_NAME, effectiveKeyClass.getName());
        }
        if (registeredEventTimeTimersByKey != null) {
            // Per-key JSON-safe form with TYPED keys — {"keyClass": name,
            // "key": k, "timers": [t1, t2, ...]}. The key class + canonical value let
            // the restore re-materialize the exact original key (a bare JSON key
            // drifts: Long(123) came back as Integer(123), so the drained "key" was
            // never the real backend key and pending timers silently never fired for
            // it). String keys and other JSON-stable classes round-trip unchanged.
            List<Map<String, Object>> timersForm = new ArrayList<>();
            for (Map.Entry<Object, TreeSet<Long>> entry : registeredEventTimeTimersByKey.entrySet()) {
                Map<String, Object> form = new LinkedHashMap<>();
                Object ledgerKey = entry.getKey();
                form.put("keyClass", ledgerKey != null ? ledgerKey.getClass().getName() : null);
                // R5 ST-13: freeze the ledger key (typedCopy keeps the class so
                // the restore-side keyClass rematerialization stays consistent).
                form.put("key", SnapshotCopyUtil.typedCopy(ledgerKey));
                form.put("timers", new ArrayList<>(entry.getValue()));
                timersForm.add(form);
            }
            result.putOperatorState(EVENT_TIME_TIMERS_STATE_NAME, timersForm);
        }
        return result;
    }

    @Override
    public void restoreState(OperatorSnapshotResult snapshotResult) throws Exception {
        super.restoreState(snapshotResult);
        if (snapshotResult != null) {
            Object wmObj = snapshotResult.getOperatorState(WATERMARK_STATE_NAME);
            if (wmObj instanceof Number) {
                currentWatermark = ((Number) wmObj).longValue();
                watermarkRestored = true;
            }
            // Resolve the checkpoint-carried key class BEFORE open()
            // creates the keyed backend — that is the whole point of carrying it.
            Object keyClassObj = snapshotResult.getOperatorState(KEY_CLASS_STATE_NAME);
            if (keyClassObj instanceof String className && !className.isBlank()) {
                try {
                    restoredKeyClass = Class.forName(className, true,
                            CepOperator.class.getClassLoader());
                } catch (ClassNotFoundException e) {
                    throw new StreamException(ERR_STREAM_STATE_ERROR, e)
                            .param(ARG_DETAIL, "Checkpointed CEP key class " + className
                                    + " is not on the classpath; cannot create a typed keyed"
                                    + " state backend for restore");
                }
            }
            Object timersObj = snapshotResult.getOperatorState(EVENT_TIME_TIMERS_STATE_NAME);
            if (timersObj instanceof List) {
                List<?> timersList = (List<?>) timersObj;
                if (registeredEventTimeTimersByKey == null) {
                    registeredEventTimeTimersByKey = new LinkedHashMap<>();
                }
                if (isPerKeyTimersForm(timersList)) {
                    // Current format: list of {"keyClass": cn, "key": k, "timers":
                    // [t...]} maps (typed form; legacy entries without the keyClass
                    // member fall back to the raw key with a WARN).
                    // Timer values may arrive as Integer or Long after the JSON persist
                    // path.
                    for (Object element : timersList) {
                        Map<?, ?> form = (Map<?, ?>) element;
                        Object ledgerKey = rematerializeLedgerKey(
                                form.get("keyClass"), form.get("key"));
                        TreeSet<Long> timers = registeredEventTimeTimersByKey
                                .computeIfAbsent(ledgerKey, k -> new TreeSet<>());
                        addAllTimerTimestamps(form.get("timers"), timers);
                    }
                } else {
                    // Legacy flat List<Long> (written before timers carried a key
                    // dimension). The key association was never recorded, so attach the
                    // timestamps to the null-key bucket: pre-key-aware checkpoints were
                    // only ever correct for single-key usage, which restores to one bucket.
                    TreeSet<Long> timers = registeredEventTimeTimersByKey
                            .computeIfAbsent(null, k -> new TreeSet<>());
                    addAllTimerTimestamps(timersList, timers);
                }
            }
        }
    }

    /**
     * Re-materialize a ledger key from its typed snapshot form. The canonical
     * mechanism mirrors {@code MemoryStateSerDe.deserializeKey}: JSON-serialize the
     * (possibly drifted — Integer after a JSON round-trip) raw value and parse it back
     * as the recorded class, so {@code Long(123)} restored as {@code Integer(123)}
     * comes back as {@code Long(123)} and the drain loop addresses the REAL backend
     * key. Entries without a recorded class (legacy checkpoints) keep the raw key
     * and log a WARN — no silent drop, and the class is present on every checkpoint
     * this build writes.
     */
    private static Object rematerializeLedgerKey(Object keyClassName, Object rawKey) {
        if (rawKey == null) {
            return null;
        }
        if (!(keyClassName instanceof String className) || className.isBlank()) {
            LOG.warn("CEP timer ledger entry for key {} carries no keyClass (pre-AR-11"
                    + " checkpoint form); restoring the raw key untyped", rawKey);
            return rawKey;
        }
        if (rawKey.getClass().getName().equals(className)) {
            return rawKey;
        }
        try {
            Class<?> target = Class.forName(className, true, CepOperator.class.getClassLoader());
            String json = io.nop.core.lang.json.JsonTool.serialize(rawKey, false);
            Object rematerialized = io.nop.core.lang.json.JsonTool.parseBeanFromText(json, target);
            if (rematerialized == null || !target.isInstance(rematerialized)) {
                throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL, "re-materialized key is not a " + className);
            }
            return rematerialized;
        } catch (Exception e) {
            throw new StreamException(ERR_STREAM_STATE_ERROR, e)
                    .param(ARG_DETAIL, "Failed to re-materialize CEP timer ledger key " + rawKey
                            + " as " + className + " during restore");
        }
    }

    @Override
    public void processWatermark(Watermark mark) throws Exception {
        long newWatermark = mark.getTimestamp();
        if (newWatermark > currentWatermark) {
            currentWatermark = newWatermark;
            if (!isProcessingTime) {
                // Watermark delivery carries no key context (the upstream
                // KeyExtractingOutput sets the key only for elements), so the drain must
                // explicitly visit every key that has at least one due event-time timer,
                // switching to that key's context first. Without this, onEventTime would
                // only ever drain the last processed element's key: other keys' buffered
                // events would linger in elementQueueState, their partial matches would
                // never time out and their SharedBuffer entries would leak.
                //
                // plan 2279 Q1: the due keys are collected by iterating the LIVE
                // ledger (no snapshot map copy — that copy measured as the top
                // remaining cost). Collecting never mutates the map; mutations
                // happen in the drain phase afterwards. Keyed state isolation makes
                // the collected decisions stable: draining key A cannot add/remove
                // timers of key B, so a key collected as due stays due.
                List<Object> dueKeys = null;
                if (registeredEventTimeTimersByKey != null) {
                    for (Map.Entry<Object, TreeSet<Long>> entry : registeredEventTimeTimersByKey.entrySet()) {
                        TreeSet<Long> pending = entry.getValue();
                        if (pending.isEmpty() || pending.first() > currentWatermark) {
                            continue;
                        }
                        if (dueKeys == null) {
                            dueKeys = new ArrayList<>();
                        }
                        dueKeys.add(entry.getKey());
                    }
                }
                if (dueKeys != null) {
                    for (Object key : dueKeys) {
                        // Re-check: an earlier drain's ledger cleanup may have emptied
                        // this key's timer set (no longer anything due).
                        TreeSet<Long> pending = registeredEventTimeTimersByKey.get(key);
                        if (pending == null || pending.isEmpty() || pending.first() > currentWatermark) {
                            continue;
                        }
                        setCurrentKey(key);
                        onEventTime(currentWatermark);
                    }
                }
            }
        }
        super.processWatermark(mark);
    }

    @Override
    public void processElement(StreamRecord<IN> element) throws Exception {
        // First-key capture: the upstream KeyExtractingOutput has already
        // set the backend's current key — observe its class once so checkpoints carry
        // the key type for the next restore.
        captureKeyClass(getCurrentKey());
        if (CEP_INPUT_TRACE && (++traceCount % 50) == 0) {
            LOG.debug("CEP input trace [{}]: {} records consumed",
                    getClass().getSimpleName(), traceCount);
        }
        if (isProcessingTime) {
            if (getProcessingTimeService() == null) {
                // Explicit fail-fast instead of the silent NPE this branch previously produced:
                // processing-time mode requires a real ProcessingTimeService. The production
                // task wiring injects one before open(); a null here means the operator was
                // opened outside a task with no service — fail visibly, never silently drop.
                throw new StreamException(ERR_STREAM_STATE_ERROR).param(ARG_DETAIL,
                        "CepOperator in processing-time mode requires a ProcessingTimeService; "
                                + "none was injected into the operator chain before open()");
            }
            if (comparator == null) {
                NFAState nfaState = getNFAState();
                long timestamp = getProcessingTimeService().getCurrentProcessingTime();
                advanceTime(nfaState, timestamp);
                processEvent(nfaState, element.getValue(), timestamp);
                updateNFA(nfaState);
            } else {
                long currentTime = internalTimerService.currentProcessingTime();
                bufferEvent(element.getValue(), currentTime);
            }

        } else {

            long timestamp = element.getTimestamp();
            IN value = element.getValue();

            if (timestamp > internalTimerService.currentWatermark()) {
                bufferEvent(value, timestamp);
            } else if (lateDataOutputTag != null) {
                output.collect(lateDataOutputTag, element);
            } else {
                numLateRecordsDropped.increment();
            }
        }
    }

    private void registerTimer(long timestamp) {
        if (isProcessingTime) {
            internalTimerService.registerProcessingTimeTimer(VoidNamespace.INSTANCE, timestamp + 1);
            // CEP-01 (R5 audit): the bucket drain (drainDueBuckets) reads its candidate
            // timestamps from the per-key timer ledger, but this branch used to register
            // ONLY the wall-clock timer without writing a ledger entry — and the per-key
            // reconciliation (reconcileTimerLedgerIfNeeded) runs exactly once per key.
            // After a key's first timer round, every newly buffered bucket was therefore
            // permanently invisible to the drain: matches were silently lost and
            // elementQueueState grew without bound (PT mode has no watermark self-heal).
            // Mirror every processing-time registration into the ledger (the same
            // superset invariant the event-time branch already maintains); consumed
            // entries are removed by onProcessingTime.
            registerEventTimeTimerForKey(currentRegistrationKey(), timestamp);
        } else {
            internalTimerService.registerEventTimeTimer(VoidNamespace.INSTANCE, timestamp);
        }
    }

    /**
     * The key under which a timer registration belongs: the keyed state backend's
     * current key (set by the upstream {@code KeyExtractingOutput} before
     * {@code processElement}, or by this operator's own per-key drain). {@code null}
     * when no keyed backend is wired (unit-test fallback store) — matching the single
     * null-key bucket that fallback uses for all state.
     */
    private Object currentRegistrationKey() {
        IKeyedStateBackend<?> backend = getKeyedStateBackend();
        Object key = backend != null ? backend.getCurrentKey() : null;
        captureKeyClass(key);
        return key;
    }

    /**
     * Remember the class of the first live key observed.
     * The class is persisted with every checkpoint that carries keyed state, so a
     * restore resolves the key type BEFORE the backend is created. Capture is
     * write-once (the first non-null key of a run defines the stream's key class).
     */
    private void captureKeyClass(Object key) {
        if (capturedKeyClass == null && key != null) {
            capturedKeyClass = key.getClass();
        }
    }

    /**
     * The key class the keyed backend is created with. Explicit constructor
     * channel wins (non-keyed path pins {@code Byte.class}); then the class carried by
     * the restored checkpoint; then {@code Object.class} (fresh keyed run — safe
     * in-memory, and the captured class makes the next restore typed).
     */
    private Class<?> resolveEffectiveKeyClass() {
        if (keyClass != null) {
            return keyClass;
        }
        if (capturedKeyClass != null && capturedKeyClass != Object.class) {
            return capturedKeyClass;
        }
        if (restoredKeyClass != null && restoredKeyClass != Object.class) {
            return restoredKeyClass;
        }
        return Object.class;
    }

    /** Operator-state key under which the captured key class travels in checkpoints. */
    static final String KEY_CLASS_STATE_NAME = "cep-key-class";

    private void registerEventTimeTimerForKey(Object key, long time) {
        if (registeredEventTimeTimersByKey == null) {
            registeredEventTimeTimersByKey = new LinkedHashMap<>();
        }
        registeredEventTimeTimersByKey.computeIfAbsent(key, k -> new TreeSet<>()).add(time);
    }

    private void deleteEventTimeTimerForKey(Object key, long time) {
        if (registeredEventTimeTimersByKey == null) {
            return;
        }
        TreeSet<Long> timers = registeredEventTimeTimersByKey.get(key);
        if (timers != null) {
            timers.remove(time);
            if (timers.isEmpty()) {
                registeredEventTimeTimersByKey.remove(key);
            }
        }
    }

    /**
     * Re-arms the CURRENT key's per-state window timers at their ENFORCED deadlines
     * after a drain consumed the (earlier) registered guesses.
     *
     * <p>Per-state (PREVIOUS_AND_CURRENT) window timers are registered at
     * {@code matchStartTimestamp + windowTime} (processElement, only on a new start
     * partial match), but {@link NFA#advanceTime} enforces
     * {@code previousTimestamp + windowTime} per live computation state — a deadline
     * that moves FORWARD with every taken event. Because the guess always fires at or
     * before the enforced deadline (previous event timestamp >= start timestamp in
     * both clocks), recomputing the live deadlines here at every fire keeps the
     * ledger routing the key until the real deadline arrives, so quiet keys still
     * reach their timeout and release their SharedBuffer state.
     *
     * <p>States whose windowTime equals the global within window are skipped (the
     * global first/last timer, registered at the self-consistent start-based
     * deadline, already covers them) — mirroring the registration-side guard.
     */
    private void rearmWindowTimersForKey(NFAState nfaState, long drainedUpTo) {
        Map<String, Long> windowTimes = nfa.getWindowTimes();
        if (windowTimes == null || windowTimes.isEmpty()) {
            return;
        }
        long globalWindow = nfa.getWindowTime();
        TreeSet<Long> futureDeadlines = null;
        for (ComputationState state : nfaState.getPartialMatches()) {
            // family-resolved lookup (see NFA.windowTimeForState) — the live state's
            // bare looping name may not be the windowTimes key
            Long stateWindowTime = NFA.windowTimeForState(windowTimes, state.getCurrentStateName());
            if (stateWindowTime == null || stateWindowTime <= 0 || stateWindowTime == globalWindow) {
                continue;
            }
            long enforcedDeadline = state.getPreviousTimestamp() + stateWindowTime;
            if (enforcedDeadline > drainedUpTo) {
                if (futureDeadlines == null) {
                    futureDeadlines = new TreeSet<>();
                }
                futureDeadlines.add(enforcedDeadline);
            }
        }
        if (futureDeadlines == null) {
            return;
        }
        Object key = currentRegistrationKey();
        TreeSet<Long> timers = registeredEventTimeTimersByKey.computeIfAbsent(key, k -> new TreeSet<>());
        timers.addAll(futureDeadlines);
    }

    /**
     * Key-stable snapshot of the per-key timer ledger. The watermark-drain path no
     * longer goes through here (plan 2279 Q1b: {@link #processWatermark} collects
     * due keys by live iteration); this shallow map copy now only serves
     * {@link #forEachEventTimeTimer}, which makes its own per-key defensive copies
     * before consuming entries. All timer bookkeeping is task-thread confined.
     */
    private Map<Object, TreeSet<Long>> snapshotTimersByKey() {
        if (registeredEventTimeTimersByKey == null) {
            return Collections.emptyMap();
        }
        return new LinkedHashMap<>(registeredEventTimeTimersByKey);
    }

    /**
     * Detects the current per-key snapshot form: a non-empty list whose elements are
     * maps (vs. the legacy flat {@code List<Long>} form which holds numbers).
     */
    private static boolean isPerKeyTimersForm(List<?> timersList) {
        return !timersList.isEmpty() && timersList.get(0) instanceof Map;
    }

    /**
     * Adds timer timestamps from a snapshot form (live {@code List<Long>} or a JSON
     * round-tripped list whose elements may be {@code Integer}/{@code Long}).
     */
    private static void addAllTimerTimestamps(Object timersForm, TreeSet<Long> target) {
        if (!(timersForm instanceof List)) {
            return;
        }
        for (Object timer : (List<?>) timersForm) {
            if (timer instanceof Number) {
                target.add(((Number) timer).longValue());
            }
        }
    }

    private void bufferEvent(IN event, long currentTime) throws Exception {
        // CRA 8.43 R4-03 W-10: subtask-level in-flight envelope — reject BEFORE
        // buffering (no queue pollution) when the event would exceed the cap.
        // The check shares the bufferEvent call site with the existing late-event
        // branch semantics (a separate, parallel branch — late-record counting is
        // NOT merged into this path).
        if (bufferedEvents + 1 > matchBufferMaxEvents) {
            throw new StreamException(ERR_STREAM_STATE_ERROR).param(ARG_DETAIL,
                    "CEP match-buffer overflow: in-flight buffered events would exceed "
                            + "nop.cep.pipeline.match-buffer.max-events=" + matchBufferMaxEvents
                            + " (current in-flight count: " + bufferedEvents + ", key: "
                            + currentRegistrationKey() + ", event timestamp: " + currentTime
                            + "). Check watermark progress (idle source partitions stall "
                            + "the drain), add a within clause to the pattern, or raise "
                            + "nop.cep.pipeline.match-buffer.max-events");
        }
        List<IN> elementsForTimestamp = elementQueueState.get(currentTime);
        if (elementsForTimestamp == null) {
            elementsForTimestamp = new ArrayList<>();
            registerTimer(currentTime);
        }

        elementsForTimestamp.add(event);
        elementQueueState.put(currentTime, elementsForTimestamp);
        bufferedEvents++;
    }

    /**
     * Drains the event queue and advances the NFA of the CURRENT key context only
     * (all state touched here — elementQueueState, computationStates, SharedBuffer —
     * is keyed). Callers must ensure the key context is set to the owning key:
     * {@link #processWatermark} switches to each key with due timers before calling
     * this; processing-time callbacks restore the key captured at registration time.
     */
    public void onEventTime(long time) throws Exception {

        // STEP 1
        NFAState nfaState = getNFAState();

        // STEP 2
        drainDueBuckets(nfaState, internalTimerService.currentWatermark(), true,
                "onEventTime processEvent");

        // STEP 3
        advanceTime(nfaState, internalTimerService.currentWatermark());

        // STEP 4
        updateNFA(nfaState);

        // STEP 5: idle-state reset if the only remaining partial match (the start state,
        // which is always re-created on the next event) has fully passed its window.
        resetNfaStateIfFullyTimedOut(nfaState, internalTimerService.currentWatermark());

        // Bookkeeping semantics: the registry is a LEDGER of pending
        // event-time timers, not a trigger mechanism — onEventTime is driven by
        // watermark advancement (STEP 2 drains every queue bucket <= watermark
        // directly). A registry entry's work is done once the watermark reaches
        // it: its queue bucket has been consumed (STEP 2) and window cleanup
        // performed (STEP 3-5). Expired entries of the CURRENT key are removed
        // here so the registry (which is checkpointed in FULL on every snapshot)
        // does not grow without bound, and so a restored registry only ever
        // contains genuinely pending timers.
        if (registeredEventTimeTimersByKey != null) {
            Object key = currentRegistrationKey();
            TreeSet<Long> timers = registeredEventTimeTimersByKey.get(key);
            if (timers != null) {
                timers.removeIf(timer -> timer <= time);
                // Audit 2026-12-30 (CEP finding 1): a fired per-state (PREVIOUS_AND_CURRENT)
                // window timer was registered at the match-START guess (start + w), while
                // NFA.advanceTime enforces the TRUE deadline (previousTimestamp + w, which
                // is >= the guess because the previous event's timestamp >= the start
                // event's). The pre-fix removeIf dropped the entry even though the enforced
                // deadline had not arrived yet, and since processWatermark selects due keys
                // ONLY from this ledger, a quiet key never saw advanceTime again — the
                // per-state timeout never fired and the match's SharedBuffer entries +
                // partial match leaked in keyed state forever. Recompute the live enforced
                // deadlines from the (already advanced) NFA state and re-arm every still-
                // future one so the ledger keeps routing the key until the real deadline.
                rearmWindowTimersForKey(nfaState, time);
                // R6 CEP-01 (plan 2326): chain-re-arm the NEXT pending timer for
                // this key. The drain consumed everything due at `time`, but the
                // ledger may still hold LATER buckets whose wall-clock registration
                // was consumed by the previous fire — without this re-arm they
                // never trigger (R5 CEP-7 fixed the restore side; this closes the
                // fire side of the same chain). Mirrors the open() re-arm shape.
                if (isProcessingTime && !timers.isEmpty() && getProcessingTimeService() != null) {
                    internalTimerService.registerProcessingTimeTimer(
                            io.nop.stream.core.common.state.VoidNamespace.INSTANCE,
                            timers.first() + 1);
                }
                if (timers.isEmpty()) {
                    registeredEventTimeTimersByKey.remove(key);
                }
            }
        }
    }

    public void onProcessingTime(long time) throws Exception {
        // STEP 1
        NFAState nfaState = getNFAState();

        // STEP 2
        // 2026-11-29 audit OA-4 fix: bound the drain at the CURRENT processing
        // time. The open() restore path re-arms an expired first bucket at
        // first()+1, and this fire used to drain with Long.MAX_VALUE — after a
        // downtime-then-recover, the first overdue fire also consumed buckets
        // whose deadline is still IN THE FUTURE, prematurely timing out
        // within() patterns (early match/timeout output). Normal operation is
        // unaffected (a fire at time T only ever has buckets with deadline <= T
        // to drain); the unbounded drain is only reachable on the recovery path.
        // dueOnly=true + limit `time` = drain exactly the buckets whose deadline
        // has passed at this fire (the previous `Long.MAX_VALUE, false` shape
        // visited the key's ENTIRE ledger every fire).
        drainDueBuckets(nfaState, time, true,
                "onProcessingTime processEvent");

        // STEP 3
        advanceTime(nfaState, internalTimerService.currentProcessingTime());

        // STEP 4
        updateNFA(nfaState);

        // STEP 5: idle-state reset (same logic as onEventTime)
        resetNfaStateIfFullyTimedOut(nfaState, internalTimerService.currentProcessingTime());

        // STEP 6 (CEP-01): the ledger now mirrors every processing-time bucket and
        // window-timer registration (see registerTimer). This drain consumed the
        // buckets and advanced the windows of the CURRENT key, so its entries with
        // timestamp <= the fire time have done their work — remove them so the
        // ledger (which is checkpointed in FULL on every snapshot) does not grow
        // without bound. Same bookkeeping semantics as the event-time cleanup in
        // onEventTime; future window entries survive until their own fire time.
        if (registeredEventTimeTimersByKey != null) {
            Object key = currentRegistrationKey();
            TreeSet<Long> timers = registeredEventTimeTimersByKey.get(key);
            if (timers != null) {
                timers.removeIf(timer -> timer <= time);
                // Audit 2026-12-30 (CEP finding 1): a fired per-state (PREVIOUS_AND_CURRENT)
                // window timer was registered at the match-START guess (start + w), while
                // NFA.advanceTime enforces the TRUE deadline (previousTimestamp + w, which
                // is >= the guess because the previous event's timestamp >= the start
                // event's). The pre-fix removeIf dropped the entry even though the enforced
                // deadline had not arrived yet, and since processWatermark selects due keys
                // ONLY from this ledger, a quiet key never saw advanceTime again — the
                // per-state timeout never fired and the match's SharedBuffer entries +
                // partial match leaked in keyed state forever. Recompute the live enforced
                // deadlines from the (already advanced) NFA state and re-arm every still-
                // future one so the ledger keeps routing the key until the real deadline.
                rearmWindowTimersForKey(nfaState, time);
                // R6 CEP-01 (plan 2326): chain-re-arm the NEXT pending timer for
                // this key. The drain consumed everything due at `time`, but the
                // ledger may still hold LATER buckets whose wall-clock registration
                // was consumed by the previous fire — without this re-arm they
                // never trigger (R5 CEP-7 fixed the restore side; this closes the
                // fire side of the same chain). Mirrors the open() re-arm shape.
                if (isProcessingTime && !timers.isEmpty() && getProcessingTimeService() != null) {
                    internalTimerService.registerProcessingTimeTimer(
                            io.nop.stream.core.common.state.VoidNamespace.INSTANCE,
                            timers.first() + 1);
                }
                if (timers.isEmpty()) {
                    registeredEventTimeTimersByKey.remove(key);
                }
            }
        }
    }

    /**
     * Idle-state reset shared by {@link #onEventTime(long)} and {@link #onProcessingTime(long)}:
     * when the only remaining partial match is the start state and its window has fully passed,
     * clear the keyed NFA state (the start state carries no user data and is re-created lazily by
     * {@link #getNFAState()} on the next event).
     *
     * <p>Invariant: {@code partialMatches.size() == 1} implies the single element is the start
     * state — {@code NFA.doProcess} always re-adds it, and neither {@code NFA.advanceTime}
     * (whose {@code isStateTimedOut} excludes start states) nor the after-match skip strategies
     * ever prune it. Start states hold no SharedBuffer entry ({@code previousBufferEntry == null}),
     * so no buffer release is needed here: entries of timed-out partial matches are released by
     * {@code NFA.advanceTime} itself.
     */
    private void resetNfaStateIfFullyTimedOut(NFAState nfaState, long currentTime) throws IOException {
        if (nfaState.getPartialMatches().size() != 1 || !nfaState.getCompletedMatches().isEmpty()) {
            return;
        }
        for (io.nop.stream.cep.nfa.ComputationState computationState : nfaState.getPartialMatches()) {
            String stateName = computationState.getCurrentStateName();
            Map<String, Long> windowTimes = nfa.getWindowTimes();
            long windowTime = windowTimes.containsKey(stateName)
                    ? windowTimes.get(stateName) : nfa.getWindowTime();
            if (windowTime <= 0 || currentTime < computationState.getStartTimestamp() + windowTime) {
                return;
            }
        }
        computationStates.clear();
        // CRA 8.43 R4-03 W-07 (MA-16=C5-001, adjudication D.1): the key's NFA
        // state is fully gone — its reconciled-ledger marker must go with it.
        // Pre-fix reconciledTimerKeys grew monotonically per distinct key (every
        // key ever drained stayed forever, holding a strong key reference — a
        // stable per-subtask leak under unbounded key cardinality). Removal is
        // re-reconcile-safe: the backfill is idempotent (a re-drained key whose
        // legacy delta is empty observes a no-op), so "once per instance
        // lifetime" becomes "once per key lifetime" — the set's watermark is
        // bounded by the live key cardinality. Mirrors the
        // registeredEventTimeTimersByKey "consume-or-remove" cleanup semantics.
        if (reconciledTimerKeys != null) {
            reconciledTimerKeys.remove(currentRegistrationKey());
        }
    }

    private Stream<IN> sort(Collection<IN> elements) {
        Stream<IN> stream = elements.stream();
        return (comparator == null) ? stream : stream.sorted(comparator);
    }

    private NFAState getNFAState() throws IOException {
        NFAState nfaState = computationStates.value();
        return nfaState != null ? nfaState : nfa.createInitialNFAState();
    }

    private void updateNFA(NFAState nfaState) throws IOException {
        if (nfaState.isStateChanged()) {
            nfaState.resetStateChanged();
            nfaState.resetNewStartPartialMatch();
            computationStates.update(nfaState);
        }
    }

    /**
     * Drains the current key's queue buckets whose timestamp passes the filter
     * (event-time mode: {@code timestamp <= limitTimestamp}; processing-time mode:
     * every bucket), feeding each drained event to {@link #processEvent}.
     *
     * <p>The per-key timer ledger is a superset of the queue buckets — every bucket
     * registers its timestamp on the first buffered event — so the due set is read
     * from the ledger instead of scanning every bucket via
     * {@code elementQueueState.keys()}. A due ledger timestamp without a bucket is a
     * window timer (registered by {@code processEvent}; its timeout semantics run
     * through {@code advanceTime} in STEP 3, exactly as before) — it has no queued
     * events and is skipped, preserving the bucket-driven behavior where such
     * timestamps were never visited. Iteration goes over a snapshot of the due
     * subset because draining may register new timers for the same key.
     *
     * <p>Buckets restored from legacy checkpoints may lack ledger entries; the
     * per-key reconciliation below backfills the ledger from the observed buckets
     * on the key's first drain, after which the superset invariant holds.
     */
    private void drainDueBuckets(NFAState nfaState, long limitTimestamp, boolean dueOnly,
                                 String processEventDetail) throws Exception {
        Object key = currentRegistrationKey();
        reconcileTimerLedgerIfNeeded(key);
        TreeSet<Long> ledger = registeredEventTimeTimersByKey == null
                ? null
                : registeredEventTimeTimersByKey.get(key);
        if (ledger == null || ledger.isEmpty()) {
            // Reconciled invariant: no ledger entries means no queued buckets.
            return;
        }
        Collection<Long> dueTimestamps = dueOnly ? ledger.headSet(limitTimestamp, true) : ledger;
        if (dueTimestamps.isEmpty()) {
            return;
        }
        for (Long timestamp : new ArrayList<>(dueTimestamps)) {
            List<IN> elements = elementQueueState.get(timestamp);
            if (elements == null) {
                LOG.trace("Timer timestamp {} has no queued bucket for the current key; "
                        + "nothing to drain", timestamp);
                continue;
            }
            advanceTime(nfaState, timestamp);
            try (Stream<IN> stream = sort(elements)) {
                stream.forEachOrdered(
                        event -> {
                            try {
                                processEvent(nfaState, event, timestamp);
                            } catch (Exception e) {
                                throw new StreamException(ERR_STREAM_STATE_ERROR, e).param(ARG_DETAIL, processEventDetail);
                            }
                        });
            }
            // CRA 8.43 R4-03 W-10: the bucket is consumed — its events leave the
            // in-flight envelope (decrement by the bucket size at the removal
            // point, keeping bufferedEvents == live buffered events).
            bufferedEvents -= elements.size();
            elementQueueState.remove(timestamp);
        }
    }

    /**
     * Backfills the current key's timer ledger with any queue-bucket timestamps the
     * ledger does not know about. Only needed for state restored from checkpoints
     * whose ledger was partial or absent; on a fresh (or fully restored) operator the
     * scan observes an empty delta and the call is cheap (one bucket-keys iteration
     * per key, once).
     */
    private void reconcileTimerLedgerIfNeeded(Object key) throws Exception {
        if (reconciledTimerKeys != null && reconciledTimerKeys.contains(key)) {
            return;
        }
        if (reconciledTimerKeys == null) {
            reconciledTimerKeys = new HashSet<>();
        }
        reconciledTimerKeys.add(key);
        TreeSet<Long> observed = null;
        for (Long timestamp : elementQueueState.keys()) {
            if (observed == null) {
                observed = new TreeSet<>();
            }
            observed.add(timestamp);
        }
        if (observed == null) {
            return;
        }
        if (registeredEventTimeTimersByKey == null) {
            registeredEventTimeTimersByKey = new LinkedHashMap<>();
        }
        TreeSet<Long> ledger = registeredEventTimeTimersByKey.computeIfAbsent(
                key, k -> new TreeSet<>());
        ledger.addAll(observed);
    }

    private void processEvent(NFAState nfaState, IN event, long timestamp) throws Exception {
        try (SharedBufferAccessor<IN> sharedBufferAccessor = partialMatches.getAccessor(getCurrentKey())) {
            Collection<Map<String, List<IN>>> patterns =
                    nfa.process(
                            sharedBufferAccessor,
                            nfaState,
                            event,
                            timestamp,
                            afterMatchSkipStrategy,
                            userTimerService);
            if (nfa.getWindowTime() > 0 && nfaState.isNewStartPartialMatch()) {
                registerTimer(timestamp + nfa.getWindowTime());
            }
            if (nfaState.isNewStartPartialMatch()) {
                Map<String, Long> perStateWindowTimes = nfa.getWindowTimes();
                if (perStateWindowTimes != null) {
                    for (Map.Entry<String, Long> entry : perStateWindowTimes.entrySet()) {
                        long stateWindowTime = entry.getValue();
                        if (stateWindowTime > 0 && stateWindowTime != nfa.getWindowTime()) {
                            registerTimer(timestamp + stateWindowTime);
                        }
                    }
                }
            }
            processMatchedSequences(patterns, timestamp);
        }
    }

    private void advanceTime(NFAState nfaState, long timestamp) throws Exception {
        try (SharedBufferAccessor<IN> sharedBufferAccessor = partialMatches.getAccessor(getCurrentKey())) {
            Tuple2<
                    Collection<Map<String, List<IN>>>,
                    Collection<Tuple2<Map<String, List<IN>>, Long>>>
                    pendingMatchesAndTimeout =
                    nfa.advanceTime(
                            sharedBufferAccessor,
                            nfaState,
                            timestamp,
                            afterMatchSkipStrategy);

            Collection<Map<String, List<IN>>> pendingMatches = pendingMatchesAndTimeout.f0;
            Collection<Tuple2<Map<String, List<IN>>, Long>> timedOut = pendingMatchesAndTimeout.f1;

            if (!pendingMatches.isEmpty()) {
                processMatchedSequences(pendingMatches, timestamp);
            }
            if (!timedOut.isEmpty()) {
                processTimedOutSequences(timedOut);
            }
        }
    }

    private void processMatchedSequences(
            Iterable<Map<String, List<IN>>> matchingSequences, long timestamp) throws Exception {
        PatternProcessFunction<IN, OUT> function = getUserFunction();
        setTimestamp(timestamp);
        for (Map<String, List<IN>> matchingSequence : matchingSequences) {
            function.processMatch(matchingSequence, context, collector);
        }
    }

    private void processTimedOutSequences(
            Collection<Tuple2<Map<String, List<IN>>, Long>> timedOutSequences) throws Exception {
        PatternProcessFunction<IN, OUT> function = getUserFunction();
        if (function instanceof TimedOutPartialMatchHandler) {

            @SuppressWarnings("unchecked")
            TimedOutPartialMatchHandler<IN> timeoutHandler =
                    (TimedOutPartialMatchHandler<IN>) function;

            for (Tuple2<Map<String, List<IN>>, Long> matchingSequence : timedOutSequences) {
                setTimestamp(matchingSequence.f1);
                timeoutHandler.processTimedOutMatch(matchingSequence.f0, context);
            }
        }
    }

    private void setTimestamp(long timestamp) {
        if (!isProcessingTime) {
            collector.setAbsoluteTimestamp(timestamp);
        }

        context.setTimestamp(timestamp);
    }

    /**
     * Implementation of {@link PatternProcessFunction.Context}. Design to be instantiated once per
     * operator. It serves three methods:
     *
     * <ul>
     *   <li>gives access to currentProcessingTime through {@link InternalTimerService}
     *   <li>gives access to timestamp of current record (or null if Processing time)
     *   <li>enables side outputs with proper timestamp of StreamRecord handling based on either
     *       Processing or Event time
     * </ul>
     */
    private class ContextFunctionImpl implements PatternProcessFunction.Context {

        private Long timestamp;

        @Override
        public <X> void output(final OutputTag<X> outputTag, final X value) {
            final StreamRecord<X> record;
            if (isProcessingTime) {
                record = new StreamRecord<>(value);
            } else {
                record = new StreamRecord<>(value, timestamp());
            }
            output.collect(outputTag, record);
        }

        void setTimestamp(long timestamp) {
            this.timestamp = timestamp;
        }

        @Override
        public long timestamp() {
            return timestamp;
        }

        @Override
        public long currentProcessingTime() {
            return internalTimerService.currentProcessingTime();
        }
    }

    //////////////////////			Testing Methods			//////////////////////

    // Test-only observation hooks — not used by production code paths.

    boolean hasNonEmptySharedBuffer(KEY key) throws Exception {
        setCurrentKey(key);
        return !partialMatches.isEmpty();
    }

    boolean hasNonEmptyPQ(KEY key) throws Exception {
        setCurrentKey(key);
        return !elementQueueState.isEmpty();
    }

    /**
     * CRA 8.43 R4-03 W-07 (S8 seam): package-visible watermark of the
     * reconciled-ledger marker set — the red ⑦ convergence assertion point.
     * Zero public API surface.
     */
    int reconciledTimerKeysSizeForTesting() {
        return reconciledTimerKeys == null ? 0 : reconciledTimerKeys.size();
    }

    int getPQSize(KEY key) throws Exception {
        setCurrentKey(key);
        int counter = 0;
        for (List<IN> elements : elementQueueState.values()) {
            counter += elements.size();
        }
        return counter;
    }

    public NFAState getNFAStateForTesting() throws IOException {
        return getNFAState();
    }

    public void updateNFAStateForTesting(NFAState state) throws IOException {
        computationStates.update(state);
    }

    public KeyedStateStore getKeyedStateStore() {
        return keyedStateStore;
    }

    public CepRuntimeContext getCepRuntimeContext() {
        return cepRuntimeContext;
    }

    public SharedBuffer<IN> getPartialMatches() {
        return partialMatches;
    }

    public long getCurrentWatermark() {
        return currentWatermark;
    }

    /**
     * Testing accessor for the event-time timer bookkeeping registry.
     *
     * @return the union of currently registered (pending) event-time timers across all
     *         keys; empty when the registry has not been initialized yet
     */
    java.util.Set<Long> getRegisteredEventTimeTimersForTesting() {
        if (registeredEventTimeTimersByKey == null) {
            return java.util.Collections.emptySet();
        }
        TreeSet<Long> union = new TreeSet<>();
        for (TreeSet<Long> timers : registeredEventTimeTimersByKey.values()) {
            union.addAll(timers);
        }
        return java.util.Collections.unmodifiableSet(union);
    }

    /**
     * Testing accessor for the raw
     * per-key timer ledger — assertions can inspect the exact ledger KEY OBJECTS
     * (class identity after restore) and their pending timestamps.
     */
    Map<Object, TreeSet<Long>> getLedgerForTesting() {
        return registeredEventTimeTimersByKey == null
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(registeredEventTimeTimersByKey);
    }

    /** Testing accessor for the resolved effective key class. */
    Class<?> resolveEffectiveKeyClassForTesting() {
        return resolveEffectiveKeyClass();
    }
}

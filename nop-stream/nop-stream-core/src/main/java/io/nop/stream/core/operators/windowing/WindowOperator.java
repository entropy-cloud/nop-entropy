/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.nop.stream.core.operators.windowing;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

import io.nop.api.core.annotations.core.Internal;
import static io.nop.api.core.util.Guard.checkArgument;
import static io.nop.api.core.util.Guard.notNull;


import io.nop.stream.core.checkpoint.OperatorSnapshotResult;
import io.nop.stream.core.checkpoint.StateSnapshotContext;
import io.nop.stream.core.checkpoint.TaskLocation;
import io.nop.stream.core.exceptions.StreamException;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ACTUAL_TYPE;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ARG_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DESCRIPTOR_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_EXPECTED_TYPE;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_MAX_DELAY;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_OPERATION;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_PROCESSING_TIME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_WATERMARK;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_WINDOW;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_STATE;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_WINDOW_MAX_DELAY_UNSUPPORTED_PROCESSING_TIME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_NULL_ARG;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_STATE_ERROR;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_TYPE_MISMATCH;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_UNSUPPORTED;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_WINDOW_MERGE_INVALID_PROCESSING_TIME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_WINDOW_MERGE_INVALID_WATERMARK;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_WINDOW_NON_ACCUMULATOR_MERGE_CONFLICT;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_WINDOW_TRIGGER_STATE_ACCUMULATOR_FAILED;
import io.nop.stream.core.checkpoint.TaskStateSnapshot;
import io.nop.stream.core.common.accumulators.SimpleAccumulator;
import io.nop.stream.core.common.functions.AggregateFunction;
import io.nop.stream.core.common.functions.KeySelector;
import io.nop.stream.core.common.state.AggregatingState;
import io.nop.stream.core.common.state.AggregatingStateDescriptor;
import io.nop.stream.core.common.state.ListState;
import io.nop.stream.core.common.state.ReducingState;
import io.nop.stream.core.common.state.ValueState;
import io.nop.stream.core.common.state.ValueStateDescriptor;
import io.nop.stream.core.common.state.backend.IInternalStateBackend;
import io.nop.stream.core.common.state.backend.IKeyedStateBackend;
import io.nop.stream.core.common.state.backend.memory.MemoryStateBackend;
import io.nop.stream.core.common.state.InternalAppendingState;
import io.nop.stream.core.common.state.InternalListState;
import io.nop.stream.core.common.state.KeyedStateStore;
import io.nop.stream.core.common.state.ListStateDescriptor;
import io.nop.stream.core.common.state.MapState;
import io.nop.stream.core.common.state.MapStateDescriptor;
import io.nop.stream.core.common.state.ReducingStateDescriptor;
import io.nop.stream.core.common.state.StateDescriptor;
import io.nop.stream.core.common.state.VoidNamespace;
import io.nop.stream.core.common.typeutils.TypeSerializer;
import io.nop.stream.core.operators.AbstractUdfStreamOperator;
import io.nop.stream.core.operators.HeapInternalTimerService;
import io.nop.stream.core.operators.InternalTimer;
import io.nop.stream.core.operators.InternalTimerService;
import io.nop.stream.core.operators.OneInputStreamOperator;
import io.nop.stream.core.operators.TimerStateKeys;
import io.nop.stream.core.operators.TimestampedCollector;
import io.nop.stream.core.operators.Triggerable;
import io.nop.stream.core.streamrecord.StreamRecord;
import io.nop.stream.core.streamrecord.watermark.Watermark;
import io.nop.stream.core.streamrecord.watermark.WatermarkStatus;
import io.nop.stream.core.util.OutputTag;
import io.nop.stream.core.windowing.AccumulationMode;
import io.nop.stream.core.windowing.PaneInfo;
import io.nop.stream.core.windowing.WindowLifecycleEvent;
import io.nop.stream.core.windowing.assigners.MergingWindowAssigner;
import io.nop.stream.core.windowing.assigners.WindowAssigner;
import io.nop.stream.core.windowing.triggers.Trigger;
import io.nop.stream.core.windowing.triggers.TriggerResult;
import io.nop.stream.core.windowing.evictors.Evictor;
import io.nop.stream.core.windowing.utils.TimestampedValue;
import io.nop.stream.core.windowing.windows.TimeWindow;
import io.nop.stream.core.windowing.windows.Window;
import io.nop.stream.core.operators.windowing.functions.InternalWindowFunction;

/**
 * An operator that implements the logic for windowing based on a {@link WindowAssigner} and {@link
 * Trigger}.
 *
 * <p>When an element arrives it gets assigned a key using a {@link KeySelector} and it gets
 * assigned to zero or more windows using a {@link WindowAssigner}. Based on this, the element is
 * put into panes. A pane is the bucket of elements that have the same key and same {@code Window}.
 * An element can be in multiple panes if it was assigned to multiple windows by the {@code
 * WindowAssigner}.
 *
 * <p>Each pane gets its own instance of the provided {@code Trigger}. This trigger determines when
 * the contents of the pane should be processed to emit results. When a trigger fires, the given
 * {@link InternalWindowFunction} is invoked to produce the results that are emitted for the pane to
 * which the {@code Trigger} belongs.
 *
 * @param <K>   The type of key returned by the {@code KeySelector}.
 * @param <IN>  The type of the incoming elements.
 * @param <OUT> The type of elements emitted by the {@code InternalWindowFunction}.
 * @param <W>   The type of {@code Window} that the {@code WindowAssigner} assigns.
 */
@Internal
public class WindowOperator<K, IN, ACC, OUT, W extends Window>
        extends AbstractUdfStreamOperator<OUT, InternalWindowFunction<ACC, OUT, K, W>>
        implements OneInputStreamOperator<IN, OUT>, Triggerable<K, W> {

    private static final long serialVersionUID = 1L;
    private static final String WINDOW_VALUE_KEY = "__window_value__";
    private static final String ELEMENT_TIMESTAMPS_KEY = "__element_timestamps__";
    private static final String STATE_KEY_SEPARATOR = "\u0000";
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(WindowOperator.class);

    // ------------------------------------------------------------------------
    // Configuration values and user functions
    // ------------------------------------------------------------------------

    protected final WindowAssigner<? super IN, W> windowAssigner;

    protected final KeySelector<IN, K> keySelector;

    protected final Trigger<? super IN, ? super W> trigger;

    protected transient InternalAppendingState<K, W, IN, ACC, ACC> windowState;

    protected transient InternalAppendingState<K, W, IN, ACC, ACC> newAppendingWindowState;

    protected transient InternalListState<K, W, IN> newListWindowState;

    /**
     * For serializing the key in checkpoints.
     */
    protected final TypeSerializer<K> keySerializer;

    /**
     * The class of the key type, used for state backend creation.
     */
    protected final Class<K> keyClass;

    /**
     * For serializing the window in checkpoints.
     */
    protected final TypeSerializer<W> windowSerializer;

    /**
     * The allowed lateness for elements. This is used for:
     *
     * <ul>
     *   <li>Deciding if an element should be dropped from a window due to lateness.
     *   <li>Clearing the state of a window if the system time passes the {@code window.maxTimestamp
     *       + allowedLateness} landmark.
     * </ul>
     */
    protected final long allowedLateness;

    /**
     * {@link OutputTag} to use for late arriving events. Elements for which {@code
     * window.maxTimestamp + allowedLateness} is smaller than the current watermark will be emitted
     * to this.
     */
    protected final OutputTag<IN> lateDataOutputTag;

    protected final Class<?> accClass;

    protected final StateDescriptor<?> windowStateDescriptor;

    protected final BiFunction<ACC, ACC, ACC> mergeFunction;

    protected final Evictor<IN, W> evictor;

    protected final AccumulationMode accumulationMode;

    private static final String LATE_ELEMENTS_DROPPED_METRIC_NAME = "numLateRecordsDropped";

    /**
     * Counter for records dropped because they arrived late (skipped window and
     * past the allowed-lateness bound) with no late-data side output configured.
     * Registered against the process metrics registry in {@link #open()}.
     */
    private transient io.micrometer.core.instrument.Counter numLateRecordsDropped;

    /**
     * W-M1 (plan 369 Phase 2, R5-CEP-03 scheme): per-instance scope tags for
     * {@link #numLateRecordsDropped}. A single JVM-level untagged counter was shared by
     * every WindowOperator instance (all subtasks, all jobs), cross-contaminating drop
     * counts. The deployment {@code TaskLocation} flows in from the provider
     * setup context; instances opened without a location
     * (embedded/test usage) fall back to instance identity so two instances never
     * share a meter.
     */
    private transient String lateDropMetricOperator;
    private transient String lateDropMetricSubtask;

    /**
     * Per-(key,window) pane tracking: pane index + onTimeEmitted flag. Used by
     * {@link #computePaneInfo} to classify firings as EARLY/ON_TIME/LATE and assign
     * pane indices. Participates in checkpoint/restore (TimeWindow-scoped only).
     */
    private transient Map<String, PaneTrackingInfo> paneTracking;

    /**
     * WI8 (plan 2332): max-delay fallback window in ms past window end, measured on the
     * PROCESSING-time clock. 0 = disabled. Event-time windows only — a processing-time
     * window's cleanup timer fires at window end, strictly before any maxDelay deadline,
     * so the combination is rejected at construction (no-silent-skip).
     */
    protected final long maxDelay;

    /**
     * WI8 (plan 2332): opt-in window lifecycle event surface (OPEN/CLOSE/IDLE/RESUME).
     * Default off — no side output is ever produced unless the caller enabled events via
     * {@code WindowedStream#emitWindowEvents()}.
     */
    protected final boolean emitWindowEvents;

    /**
     * Dedicated side-output channel for {@link WindowLifecycleEvent}s. Non-null iff
     * {@link #emitWindowEvents} is true (constructor-guarded). The tag id is derived
     * from the owning operator's uid ({@code <operatorUid>:window-events}) so two
     * window operators never clobber each other's side-output registration.
     */
    protected final OutputTag<WindowLifecycleEvent> windowEventsOutputTag;

    /** WI8: configured max-delay fallback (ms past window end; 0 = disabled). */
    public long getMaxDelay() {
        return maxDelay;
    }

    /** WI8: whether lifecycle events (OPEN/CLOSE/IDLE/RESUME) are emitted. */
    public boolean isEmitWindowEvents() {
        return emitWindowEvents;
    }

    /** WI8: the dedicated window-events side-output tag (null when events are off). */
    public OutputTag<WindowLifecycleEvent> getWindowEventsOutputTag() {
        return windowEventsOutputTag;
    }

    /**
     * R-registry (plan 2332 B1): active-window registry — paneKey-keyed operator-state
     * map (NOT keyed state: keyed state cannot enumerate across keys, and IDLE must be
     * enumerable over the whole operator). Each entry carries the actual window plus its
     * key so lifecycle events can name both. OPEN = first insertion of the window;
     * entries survive window-content clears (DISCARDING fires do not re-OPEN) and are
     * removed by purge/FIRE_AND_PURGE, cleanup (CLOSE) and merges. Participates in
     * checkpoint/restore (TimeWindow-scoped entries only — same restriction as
     * {@link #paneTracking}).
     */
    private transient Map<String, Set<ActiveWindow<K, W>>> activeWindows;

    /**
     * True between an IDLE status arrival and the matching resume (ACTIVE status or
     * first record). Drives the one-shot IDLE/RESUME event emission.
     */
    private transient boolean watermarkIdle;

    /**
     * WI8 R-maxdelay: keyed flag marking windows whose maxDelay timer has not fired yet.
     * The timer callback consults the flag FIRST: a hit means the firing is the
     * max-delay fallback (the user trigger is deliberately not invoked); a miss means an
     * ordinary processing-time timer (user trigger or cleanup). Keyed state with the
     * window namespace — participates in checkpoint via the state backend like every
     * other keyed state.
     */
    private transient ValueState<Boolean> pendingMaxDelayState;

    /**
     * Snapshot captured by {@link #restoreState} (runs before {@link #open()}).
     * Applied deferredly in {@link #open()} after {@code activeWindows} is initialized.
     */
    private transient ActiveWindowSnapshot restoredActiveWindowSnapshot;

    // ------------------------------------------------------------------------
    // State that is not checkpointed
    // ------------------------------------------------------------------------

    /** The state in which the window contents is stored. Each window is a namespace */

    /**
     * The state that holds the merging window metadata (the sets that describe what is merged).
     * BS-1 fix: elements are the {@link MergingWindowEntry} DataBean (was the non-DataBean
     * {@code Tuple2} which the JSON snapshot gate rejects / round-trip degrades).
     */
    private transient InternalListState<K, VoidNamespace, MergingWindowEntry> mergingSetsState;

    /**
     * This is given to the {@code InternalWindowFunction} for emitting elements with a given
     * timestamp.
     */
    protected transient TimestampedCollector<OUT> timestampedCollector;

    protected transient Context triggerContext = new Context(null, null);

    protected transient WindowContext processContext;

    protected transient WindowAssigner.WindowAssignerContext windowAssignerContext;

    // ------------------------------------------------------------------------
    // State that needs to be checkpointed
    // ------------------------------------------------------------------------

    protected transient HeapInternalTimerService<K, W> internalTimerService;

    /**
     * Test-visible probe (cross-package E2E, WI7 plan 2417): pending processing-time
     * timer count, mirroring the codebase's hasPendingRestoredBuffer pattern for
     * white-box assertions that must reach across module test trees.
     */
    public int numPendingProcessingTimeTimers() {
        return internalTimerService == null ? 0 : internalTimerService.numProcessingTimeTimers();
    }

    /**
     * Timer snapshot captured by {@link #restoreState} when the timer service is not yet
     * created (restoreState runs before open). Applied deferredly in {@link #open()} after
     * {@code internalTimerService} is constructed. See {@code TestCheckpointRecovery.java:478}
     * for the lifecycle constraint that motivates this pattern.
     */
    private transient HeapInternalTimerService.TimerSnapshot<K, W> restoredTimerSnapshot;

    /**
     * Pane-tracking snapshot captured by {@link #restoreState} (runs before {@link #open()}).
     * Applied deferredly in {@link #open()} after {@code paneTracking} is initialized.
     *
     * <p>Only {@code TimeWindow}-scoped panes participate (see {@link #isTimeWindowPaneKey}).
     * Non-TimeWindow panes are skipped because {@code windowNamespace} is irreversible for them,
     * which could cause restore mismatch.
     */
    private transient PaneTrackingSnapshot restoredPaneTrackingSnapshot;

    /**
     * Namespace-backed window contents state.
     *
     * <p>Uses `currentKey + namespace(window)` to scope each pane.
     */
    private transient MapState<String, ACC> windowContentsState;

    private transient MapState<String, List<Long>> elementTimestampsState;

    /**
     * Per-trigger SimpleAccumulator state, keyed by composite key (key + window + descriptor name).
     * Used by triggers like CountTrigger that need to maintain state via getSimpleAccumulator().
     */
    protected Map<String, SimpleAccumulator<?>> triggerAccumulators;

    /**
     * Reverse index for {@link #removeTriggerAccumulators}: pane prefix → the
     * stateKeys created for that pane. Maintained only at accumulator-creation
     * points (once per window lifetime per trigger descriptor) and rebuilt on
     * restore, so the per-record trigger path is untouched while window cleanup
     * drops from an O(W) prefix scan over the whole map to O(entries of the pane).
     */
    protected transient Map<String, List<String>> triggerAccumulatorIndex;

    public WindowOperator(
            WindowAssigner<? super IN, W> windowAssigner,
            TypeSerializer<W> windowSerializer,
            KeySelector<IN, K> keySelector,
            TypeSerializer<K> keySerializer,
            Class<K> keyClass,
            InternalWindowFunction<ACC, OUT, K, W> windowFunction,
            Trigger<? super IN, ? super W> trigger,
            long allowedLateness,
            OutputTag<IN> lateDataOutputTag) {
        this(windowAssigner, windowSerializer, keySelector, keySerializer, keyClass,
                windowFunction, trigger, allowedLateness, lateDataOutputTag,
                (Class<ACC>) (Class<?>) Object.class, null, null, null, null);
    }

    public WindowOperator(
            WindowAssigner<? super IN, W> windowAssigner,
            TypeSerializer<W> windowSerializer,
            KeySelector<IN, K> keySelector,
            TypeSerializer<K> keySerializer,
            Class<K> keyClass,
            InternalWindowFunction<ACC, OUT, K, W> windowFunction,
            Trigger<? super IN, ? super W> trigger,
            long allowedLateness,
            OutputTag<IN> lateDataOutputTag,
            Class<ACC> accClass) {
        this(windowAssigner, windowSerializer, keySelector, keySerializer, keyClass,
                windowFunction, trigger, allowedLateness, lateDataOutputTag,
                accClass, null, null, null, null);
    }

    public WindowOperator(
            WindowAssigner<? super IN, W> windowAssigner,
            TypeSerializer<W> windowSerializer,
            KeySelector<IN, K> keySelector,
            TypeSerializer<K> keySerializer,
            Class<K> keyClass,
            InternalWindowFunction<ACC, OUT, K, W> windowFunction,
            Trigger<? super IN, ? super W> trigger,
            long allowedLateness,
            OutputTag<IN> lateDataOutputTag,
            StateDescriptor<?> windowStateDescriptor,
            BiFunction<ACC, ACC, ACC> mergeFunction) {
        this(windowAssigner, windowSerializer, keySelector, keySerializer, keyClass,
                windowFunction, trigger, allowedLateness, lateDataOutputTag,
                (Class<ACC>) (Class<?>) Object.class, windowStateDescriptor, mergeFunction, null, null);
    }

    WindowOperator(
            WindowAssigner<? super IN, W> windowAssigner,
            TypeSerializer<W> windowSerializer,
            KeySelector<IN, K> keySelector,
            TypeSerializer<K> keySerializer,
            Class<K> keyClass,
            InternalWindowFunction<ACC, OUT, K, W> windowFunction,
            Trigger<? super IN, ? super W> trigger,
            long allowedLateness,
            OutputTag<IN> lateDataOutputTag,
            Class<ACC> accClass,
            StateDescriptor<?> windowStateDescriptor,
            BiFunction<ACC, ACC, ACC> mergeFunction,
            Evictor<IN, W> evictor,
            AccumulationMode accumulationMode) {
        this(windowAssigner, windowSerializer, keySelector, keySerializer, keyClass,
                windowFunction, trigger, allowedLateness, lateDataOutputTag,
                accClass, windowStateDescriptor, mergeFunction, evictor, accumulationMode,
                0L, false, null);
    }

    /**
     * WI8 (plan 2332): full constructor carrying the max-delay fallback configuration
     * and the window lifecycle event surface.
     *
     * @param maxDelay               processing-time fallback window in ms past window end
     *                               (0 = disabled); requires an event-time assigner
     * @param emitWindowEvents       when true, lifecycle events (OPEN/CLOSE/IDLE/RESUME)
     *                               are emitted to {@code windowEventsOutputTag}
     * @param windowEventsOutputTag  the dedicated side-output tag for lifecycle events;
     *                               must be non-null when {@code emitWindowEvents} is true
     */
    WindowOperator(
            WindowAssigner<? super IN, W> windowAssigner,
            TypeSerializer<W> windowSerializer,
            KeySelector<IN, K> keySelector,
            TypeSerializer<K> keySerializer,
            Class<K> keyClass,
            InternalWindowFunction<ACC, OUT, K, W> windowFunction,
            Trigger<? super IN, ? super W> trigger,
            long allowedLateness,
            OutputTag<IN> lateDataOutputTag,
            Class<ACC> accClass,
            StateDescriptor<?> windowStateDescriptor,
            BiFunction<ACC, ACC, ACC> mergeFunction,
            Evictor<IN, W> evictor,
            AccumulationMode accumulationMode,
            long maxDelay,
            boolean emitWindowEvents,
            OutputTag<WindowLifecycleEvent> windowEventsOutputTag) {

        super(windowFunction);

        checkArgument(allowedLateness >= 0);
        checkArgument(maxDelay >= 0, "maxDelay must be >= 0 (0 = disabled)");

        // WI8 R-maxdelay (M3): maxDelay is defined only for event-time windows — a
        // processing-time window's cleanup timer fires at window end (cleanupTime =
        // window.maxTimestamp()), strictly before any maxDelay deadline, so the
        // combination can never fire and is a construction error. Rejected here so
        // every construction path (builder, hand-built, factory) fails identically.
        if (maxDelay > 0 && !windowAssigner.isEventTime()) {
            throw new StreamException(ERR_STREAM_WINDOW_MAX_DELAY_UNSUPPORTED_PROCESSING_TIME)
                    .param(ARG_MAX_DELAY, maxDelay);
        }
        if (emitWindowEvents && windowEventsOutputTag == null) {
            throw new StreamException(ERR_STREAM_NULL_ARG)
                    .param(ARG_ARG_NAME, "windowEventsOutputTag")
                    .param(ARG_DETAIL, "emitWindowEvents=true requires the window-events "
                            + "OutputTag; without it lifecycle events would be silently dropped");
        }

        this.windowAssigner = notNull(windowAssigner, "windowAssigner");
        this.windowSerializer = notNull(windowSerializer, "windowSerializer");
        this.keySelector = notNull(keySelector, "keySelector");
        this.keySerializer = notNull(keySerializer, "keySerializer");
        this.keyClass = notNull(keyClass, "keyClass");
        this.trigger = notNull(trigger, "trigger");
        this.allowedLateness = allowedLateness;
        this.lateDataOutputTag = lateDataOutputTag;
        this.accClass = notNull(accClass, "accClass");
        this.windowStateDescriptor = windowStateDescriptor;
        this.mergeFunction = mergeFunction;
        this.evictor = evictor;
        this.accumulationMode = accumulationMode != null ? accumulationMode : AccumulationMode.ACCUMULATING;
        this.maxDelay = maxDelay;
        this.emitWindowEvents = emitWindowEvents;
        this.windowEventsOutputTag = windowEventsOutputTag;
    }

    /**
     * Package-private copy constructor used by {@link #provider()}.
     *
     * <p>Copies the immutable configuration (window assigner, serializers,
     * trigger, accumulator class, descriptors, merge function, evictor,
     * accumulation mode, user function) by reference — they are shared across
     * subtasks. All transient per-subtask state (timer service, collectors,
     * contexts, in-flight window contents) is left null and re-initialized by
     * {@link #open()}.
     *
     * @param other the source operator to copy configuration from
     */
    WindowOperator(WindowOperator<K, IN, ACC, OUT, W> other) {
        super(other.userFunction);
        this.windowAssigner = other.windowAssigner;
        this.windowSerializer = other.windowSerializer;
        this.keySelector = other.keySelector;
        this.keySerializer = other.keySerializer;
        this.keyClass = other.keyClass;
        this.trigger = other.trigger;
        this.allowedLateness = other.allowedLateness;
        this.lateDataOutputTag = other.lateDataOutputTag;
        this.accClass = other.accClass;
        this.windowStateDescriptor = other.windowStateDescriptor;
        this.mergeFunction = other.mergeFunction;
        this.evictor = other.evictor;
        this.accumulationMode = other.accumulationMode;
        // WI8 (plan 2332): these MUST be carried over — missing them here would fork
        // behavior per subtask (events emitted by one subtask only, maxDelay fallback
        // active on some subtasks but not others).
        this.maxDelay = other.maxDelay;
        this.emitWindowEvents = other.emitWindowEvents;
        this.windowEventsOutputTag = other.windowEventsOutputTag;
    }

    /**
     * {@inheritDoc}
     *
     * <p>Window operator: immutable configuration is shared across subtasks,
     * per-subtask mutable state (timer service, collectors, contexts, in-flight
     * window contents, pane tracking) is left null and re-initialized by
     * {@link #open()}.
     */
    @Override
    public io.nop.stream.core.assembly.OperatorProvider provider() {
        return ctx -> {
            WindowOperator<K, IN, ACC, OUT, W> copy = new WindowOperator<>(this);
            io.nop.stream.core.checkpoint.TaskLocation location = ctx.getLocation();
            if (copy.lateDropMetricOperator == null) {
                copy.lateDropMetricOperator = location.getJobId() + "." + location.getPipelineId()
                        + "." + location.getVertexId();
            }
            copy.lateDropMetricSubtask = String.valueOf(location.getTaskIndex());
            return copy;
        };
    }



    /**
     * Scope tag this instance's drop counter registers under (test-visible).
     * W-15 (CRA 8.41 R4-01, ruling E.3): the no-location fallback is the stable
     * literal {@code "window"} + the subtask tag — the pre-fix
     * {@code identityHashCode} suffix minted a fresh meter on every redeploy
     * (the counter fleet grew with every restart). Registered deviation from
     * ruling E.3's {@code vertexId|subtaskIndex}: the operator has no vertexId
     * source without a deployment location.
     */
    String getLateDropMetricOperatorTag() {
        return lateDropMetricOperator != null
                ? lateDropMetricOperator
                : "window";
    }

    /** Subtask scope tag this instance's drop counter registers under (test-visible). */
    String getLateDropMetricSubtaskTag() {
        return lateDropMetricSubtask != null ? lateDropMetricSubtask : "-1";
    }

    @Override
    public void open() throws Exception {
        super.open();

        if (accumulationMode == AccumulationMode.ACCUMULATING_AND_RETRACTING) {
            throw new StreamException(ERR_STREAM_UNSUPPORTED)
                    .param(ARG_OPERATION, "WindowOperator.emitWindowContents")
                    .param(ARG_DETAIL, "AccumulationMode.ACCUMULATING_AND_RETRACTING is spec-only "
                            + "and not implemented; retract logic has no downstream consumer. "
                            + "Use DISCARDING or ACCUMULATING instead.");
        }

        timestampedCollector = new TimestampedCollector<>(output);
        if (this.triggerAccumulators == null) {
            this.triggerAccumulators = new HashMap<>();
        }
        if (this.triggerAccumulatorIndex == null) {
            this.triggerAccumulatorIndex = new HashMap<>();
        }
        if (this.paneTracking == null) {
            this.paneTracking = new HashMap<>();
        }
        if (this.activeWindows == null) {
            this.activeWindows = new HashMap<>();
        }

        // Apply any active-window registry snapshot captured by restoreState() (called
        // before open()). Restores the in-flight window set so post-recovery lifecycle
        // events do not re-announce windows that were already open (R-registry:
        // restore never re-emits OPEN). Only TimeWindow-scoped entries are snapshotted.
        if (restoredActiveWindowSnapshot != null) {
            applyRestoredActiveWindowSnapshot();
        }

        // W-M1: register the drop counter under an operator/subtask scope — the
        // previously shared JVM-level counter accumulated every instance's drops
        // (multi subtask / multi job) into one number. The scope comes from the
        // deployment TaskLocation (provider setup context); location-less
        // instances fall back to instance identity.
        this.numLateRecordsDropped = io.nop.stream.core.metrics.StreamMetricsRegistries.registry()
                .counter(LATE_ELEMENTS_DROPPED_METRIC_NAME,
                        "operator", getLateDropMetricOperatorTag(),
                        "subtask", getLateDropMetricSubtaskTag());

        // Apply any pane-tracking snapshot captured by restoreState() (called before open()).
        // Restores pane index / onTimeEmitted so that post-recovery firings are not mistaken
        // for ON_TIME / isFirst. Only TimeWindow-scoped panes are snapshotted.
        if (restoredPaneTrackingSnapshot != null) {
            for (PaneTrackingSnapshot.PaneTrackingEntry entry : restoredPaneTrackingSnapshot.getEntries()) {
                PaneTrackingInfo info = new PaneTrackingInfo();
                info.paneIndex = entry.getPaneIndex();
                info.onTimeEmitted = entry.isOnTimeEmitted();
                this.paneTracking.put(entry.getPaneKey(), info);
            }
            restoredPaneTrackingSnapshot = null;
        }

        if (this.stateBackend == null) {
            this.stateBackend = new MemoryStateBackend();
        }
        this.keyedStateBackend = this.stateBackend.createKeyedStateBackend(keyClass);

        // WI8 R-maxdelay: the pending-max-delay flag lives in keyed state so it
        // participates in checkpoint/restore through the state backend exactly like
        // the window contents state. Initialized AFTER the backend creation above.
        this.pendingMaxDelayState = this.<K>getKeyedStateBackend()
                .getState(new ValueStateDescriptor<>("window-pending-max-delay", Boolean.class));

        // Register the live
        // descriptor's aggregate function BEFORE the deferred keyed-state
        // restore (applyPendingRestoreState) runs, so the serde restore path
        // reuses the live function instance instead of failing to reflectively
        // recreate capturing anonymous classes / lambdas. Also covers the
        // region-restart path (rebuildTask restores before open; the provider
        // is re-registered here on the fresh operator).
        registerRestoreAggregateFunctionIfPresent();

        applyPendingRestoreState();

        if (windowStateDescriptor != null && keyedStateBackend instanceof IInternalStateBackend) {
            @SuppressWarnings("unchecked")
            IInternalStateBackend<K> internalBackend = (IInternalStateBackend<K>) keyedStateBackend;

            if (windowStateDescriptor instanceof AggregatingStateDescriptor) {
                @SuppressWarnings("unchecked")
                AggregatingStateDescriptor<IN, ACC, ?> aggDesc =
                        (AggregatingStateDescriptor<IN, ACC, ?>) windowStateDescriptor;
                newAppendingWindowState =
                        (InternalAppendingState<K, W, IN, ACC, ACC>)
                                (InternalAppendingState<?, ?, ?, ?, ?>)
                                        internalBackend.getInternalAppendingState(aggDesc);
            } else if (windowStateDescriptor instanceof ListStateDescriptor) {
                @SuppressWarnings("unchecked")
                ListStateDescriptor<IN> listDesc = (ListStateDescriptor<IN>) windowStateDescriptor;
                newListWindowState = internalBackend.getInternalListState(listDesc);
            }
        } else {
            @SuppressWarnings("unchecked")
            Class<ACC> accType = (Class<ACC>) accClass;
            MapStateDescriptor<String, ACC> windowContentsDescriptor =
                    new MapStateDescriptor<>("window-contents", String.class, accType);
            windowContentsState = this.keyedStateBackend.getMapState(windowContentsDescriptor);
        }

        // The element-timestamps side store is
        // created on BOTH state layouts when an evictor is present — internal-descriptor
        // path (Memory/RocksDB via builder) and the fallback MapState path. The side store
        // must exist on both paths: without it, every TimestampedValue seen by an evictor
        // on the descriptor path is stamped with the current watermark (fake timestamp →
        // TimeEvictor never evicts). Created only when evictor != null so non-evictor jobs
        // keep a byte-identical checkpoint payload (no extra registered state).
        if (evictor != null) {
            @SuppressWarnings("unchecked")
            MapStateDescriptor<String, List<Long>> timestampsDescriptor =
                    new MapStateDescriptor<>("element-timestamps", String.class,
                            (Class<List<Long>>) (Class<?>) List.class);
            elementTimestampsState = this.keyedStateBackend.getMapState(timestampsDescriptor);
        }

        internalTimerService = new HeapInternalTimerService<>(this,
                () -> getKeyedStateBackend() != null ? (K) getKeyedStateBackend().getCurrentKey() : null);
        // Declare the operator's key class so restored timer keys are
        // re-materialized to it — the JSON checkpoint persist path (storageType=local)
        // round-trips Long keys < 2^31 as Integer and @DataBean POJO keys as
        // LinkedHashMap, and the class-sensitive TypedNamespaceAndKey lookups in
        // onEventTime/onProcessingTime would silently miss (window output lost).
        internalTimerService.setKeyType(keyClass);

        // Register with the task's TimerServiceManager (mirroring ProcessOperator.open()).
        // Null-guarded: direct unit-test usage without a task has no manager — the timer
        // service still works standalone (fired via advanceWatermark/onProcessingTime).
        if (timeServiceManager != null) {
            timeServiceManager.registerTimerService(internalTimerService);
        }

        // Explicit warning instead of silent zero output:
        // a processing-time window without a wired ProcessingTimeService/TimerServiceManager
        // has no driver to fire its timers — without this WARN the job would silently never
        // emit. The production task wiring always injects both before open(); this fires only
        // when the operator is opened outside a task (direct unit-test usage).
        if (!windowAssigner.isEventTime() && getProcessingTimeService() == null) {
            LOG.warn("Processing-time window operator opened without a ProcessingTimeService; "
                    + "its processing-time timers will never fire (no processing-time driver). "
                    + "The production task wiring injects the service before open(); "
                    + "direct open() outside a task has no driver.");
        }

        // Apply any timer snapshot captured by restoreState() (called before open()).
        // This deferred-application pattern is required because restoreState() runs
        // before open() creates the timer service (see TestCheckpointRecovery).
        if (restoredTimerSnapshot != null) {
            internalTimerService.restoreTimers(restoredTimerSnapshot);
            restoredTimerSnapshot = null;
        }

        triggerContext = new Context(null, null);
        processContext = new WindowContext(null);

        windowAssignerContext =
                new WindowAssigner.WindowAssignerContext() {
                    @Override
                    public long getCurrentProcessingTime() {
                        return internalTimerService.currentProcessingTime();
                    }
                };

        if (windowAssigner instanceof MergingWindowAssigner) {

            // BS-1 fix (audit 2026-12-02): the element must be a @DataBean so the
            // default nop.core.json.serialize-only-data-bean=true gate accepts the
            // checkpoint snapshot, and so the JSON round-trip re-materializes real
            // typed fields instead of degrading to LinkedHashMap keys. Existing
            // Tuple2-element checkpoints are NOT compatible (they could not be taken
            // under the default gate anyway).
            final ListStateDescriptor<MergingWindowEntry> mergingSetsStateDescriptor =
                    new ListStateDescriptor<>("merging-window-set", MergingWindowEntry.class);

            if (keyedStateBackend instanceof IInternalStateBackend) {
                @SuppressWarnings("unchecked")
                IInternalStateBackend<K> internalBackend = (IInternalStateBackend<K>) keyedStateBackend;
                mergingSetsState = internalBackend.getInternalListState(mergingSetsStateDescriptor);
                mergingSetsState.setCurrentNamespace(VoidNamespace.INSTANCE);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void applyRestoredActiveWindowSnapshot() {
        for (ActiveWindowSnapshot.ActiveWindowEntry entry : restoredActiveWindowSnapshot.getEntries()) {
            W window = (W) new TimeWindow(entry.getWindowStart(), entry.getWindowEnd());
            // 2026-11-29 audit DA-WIN1 fix: a JSON round-trip can demote the
            // key's numeric type (Long → Integer); a raw cast leaves the
            // registry holding a key that no longer equals the keys derived
            // from restored records, so lifecycle events (IDLE/CLOSE
            // dedup) silently miss the window. Rematerialize by the declared
            // key type — same family fix as the timer service
            // (HeapInternalTimerService.rematerializeEntry) and the keyed-state
            // backend (StateKeyRematerializer.rematerializeKey).
            K key = (K) io.nop.stream.core.common.state.shard.StateKeyRematerializer
                    .rematerializeKey(entry.getKey(), keyClass);
            ActiveWindow<K, W> active = new ActiveWindow<>(key, window);
            this.activeWindows
                    .computeIfAbsent(entry.getPaneKey(), k -> new LinkedHashSet<>())
                    .add(active);
        }
        restoredActiveWindowSnapshot = null;
    }

    @Override
    public void processWatermark(Watermark mark) throws Exception {
        internalTimerService.advanceWatermark(mark.getTimestamp());
        super.processWatermark(mark);
    }

    /**
     * WI8 R-status (plan 2332 M1): IDLE/RESUME window lifecycle events ride the
     * watermark-status channel. The received status is ALWAYS forwarded downstream
     * first-order — cutting the {@code output.emitWatermarkStatus} propagation would
     * break downstream idleness tracking (same contract as the
     * {@code OverWindowOperator} override).
     *
     * <p>IDLE arrival emits IDLE for every active window in the registry; the matching
     * RESUME is emitted either on an ACTIVE status arrival or on the first record
     * processed while idle (see {@link #processElement}).
     */
    @Override
    public void processWatermarkStatus(WatermarkStatus status) throws Exception {
        output.emitWatermarkStatus(status);
        if (!emitWindowEvents) {
            return;
        }
        if (status.isIdle()) {
            if (!watermarkIdle) {
                watermarkIdle = true;
                emitLifecycleEventToAllActive(WindowLifecycleEvent.Type.IDLE);
            }
        } else if (watermarkIdle) {
            watermarkIdle = false;
            emitLifecycleEventToAllActive(WindowLifecycleEvent.Type.RESUME);
        }
    }

    @Override
    public void close() throws Exception {
        // W-15 (CRA 8.41 R4-01, ruling E.3): remove this instance's drop counter
        // from the registry — matched removal, idempotent (close runs once per
        // operator lifecycle; the shared counter disappears when the LAST instance
        // on its scope closes).
        if (numLateRecordsDropped != null) {
            io.nop.stream.core.metrics.StreamMetricsRegistries.registry()
                    .remove(numLateRecordsDropped.getId());
            numLateRecordsDropped = null;
        }
        super.close();
        timestampedCollector = null;
        triggerContext = null;
        processContext = null;
        windowAssignerContext = null;
        windowContentsState = null;
        elementTimestampsState = null;
        triggerAccumulators = null;
        triggerAccumulatorIndex = null;
        lastPaneKeyKey = null;
        lastPaneKeyWindow = null;
        lastPaneKeyValue = null;
        paneTracking = null;
        activeWindows = null;
        pendingMaxDelayState = null;
    }

    @Override
    public OperatorSnapshotResult snapshotState(StateSnapshotContext context) throws Exception {
        OperatorSnapshotResult result = super.snapshotState(context);
        if (triggerAccumulators != null) {
            Map<String, SimpleAccumulator<?>> snapshot = new HashMap<>();
            for (Map.Entry<String, SimpleAccumulator<?>> entry : triggerAccumulators.entrySet()) {
                @SuppressWarnings("unchecked")
                SimpleAccumulator<?> cloned = (SimpleAccumulator<?>) entry.getValue().clone();
                snapshot.put(entry.getKey(), cloned);
            }
            result.putOperatorState("trigger-accumulators", snapshot);
        }
        // Include in-flight timers in the checkpoint so that event-time and
        // processing-time timers registered before the checkpoint fire correctly
        // after restore. checkpoint-design.md §2.1 lists "timer state" as part of
        // the epoch binding. Only already-registered (not-yet-fired) timers are
        // snapshotted — fired timers are naturally excluded because they are removed
        // from the internal data structures when they fire (no double-fire risk).
        if (internalTimerService != null) {
            result.putOperatorState(TimerStateKeys.WINDOW_INTERNAL_TIMERS, internalTimerService.snapshotTimers());
        }
        // Persist pane-tracking (pane index + onTimeEmitted) so that post-recovery
        // window firings are not mistaken for ON_TIME / isFirst. Only TimeWindow-scoped
        // panes participate (see isTimeWindowPaneKey); non-TimeWindow panes are skipped
        // because their windowNamespace is irreversible.
        if (paneTracking != null && !paneTracking.isEmpty()) {
            result.putOperatorState("pane-tracking", snapshotPaneTracking());
        }
        // WI8 R-registry: persist the active-window set so post-recovery lifecycle
        // events continue from the restored window set (restore never re-emits OPEN).
        // Only TimeWindow-scoped entries participate (isTimeWindowPaneKey).
        if (activeWindows != null && !activeWindows.isEmpty()) {
            ActiveWindowSnapshot snapshot = snapshotActiveWindows();
            if (snapshot != null) {
                result.putOperatorState("active-windows", snapshot);
            }
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    @Override
    public void restoreState(io.nop.stream.core.checkpoint.OperatorSnapshotResult snapshotResult) throws Exception {
        registerRestoreAggregateFunctionIfPresent();
        super.restoreState(snapshotResult);
        if (snapshotResult != null) {
            Object restored = snapshotResult.getOperatorState("trigger-accumulators");
            if (restored instanceof Map) {
                Map<?, ?> restoredMap = (Map<?, ?>) restored;
                for (Map.Entry<?, ?> entry : restoredMap.entrySet()) {
                    if (!(entry.getValue() instanceof SimpleAccumulator)) {
                        throw new StreamException(ERR_STREAM_TYPE_MISMATCH)
                                .param(ARG_EXPECTED_TYPE, "SimpleAccumulator")
                                .param(ARG_ACTUAL_TYPE, entry.getValue().getClass().getName());
                    }
                }
                this.triggerAccumulators = (Map<String, SimpleAccumulator<?>>) restored;
                // rebuild the pane reverse index from the restored keys — restored
                // entries bypass the creation point that normally maintains it
                this.triggerAccumulatorIndex = new HashMap<>();
                for (String stateKey : this.triggerAccumulators.keySet()) {
                    indexTriggerAccumulator(stateKey);
                }
            }
            // Capture timer snapshot for deferred application in open(). At this
            // point internalTimerService is still null (restoreState runs before
            // open()), so we cannot apply the snapshot immediately — we store it
            // and apply it in open() after the timer service is constructed.
            Object timerSnapshot = snapshotResult.getOperatorState(TimerStateKeys.WINDOW_INTERNAL_TIMERS);
            if (timerSnapshot instanceof HeapInternalTimerService.TimerSnapshot) {
                this.restoredTimerSnapshot =
                        (HeapInternalTimerService.TimerSnapshot<K, W>) timerSnapshot;
            }
            // Capture pane-tracking snapshot for deferred application in open().
            Object paneSnapshot = snapshotResult.getOperatorState("pane-tracking");
            if (paneSnapshot instanceof PaneTrackingSnapshot) {
                this.restoredPaneTrackingSnapshot = (PaneTrackingSnapshot) paneSnapshot;
            }
            // Capture active-window registry snapshot for deferred application in open().
            Object activeWindowSnapshot = snapshotResult.getOperatorState("active-windows");
            if (activeWindowSnapshot instanceof ActiveWindowSnapshot) {
                this.restoredActiveWindowSnapshot = (ActiveWindowSnapshot) activeWindowSnapshot;
            }
        }
    }

    /**
     * Registers the live {@code windowStateDescriptor}'s aggregate
     * function into the keyed state backend's restore-function provider (when
     * both exist), so the serde restore path prefers the live instance over
     * class-name reflection. No-op when the window contents state is not an
     * aggregating descriptor (evictor path uses a list descriptor) or the
     * backend is not yet created.
     */
    @SuppressWarnings("unchecked")
    private void registerRestoreAggregateFunctionIfPresent() {
        if (keyedStateBackend == null || !(windowStateDescriptor instanceof AggregatingStateDescriptor)) {
            return;
        }
        AggregatingStateDescriptor<IN, ACC, ?> aggDesc =
                (AggregatingStateDescriptor<IN, ACC, ?>) windowStateDescriptor;
        keyedStateBackend.registerRestoreAggregateFunction(
                aggDesc.getName(), aggDesc.getAggregateFunction());
    }

    @Override
    public void processElement(StreamRecord<IN> element) throws Exception {
        // WI8 R-status: a record arriving while the watermark was declared idle is the
        // resume signal — announce RESUME for the active windows before processing it.
        if (watermarkIdle) {
            watermarkIdle = false;
            if (emitWindowEvents) {
                emitLifecycleEventToAllActive(WindowLifecycleEvent.Type.RESUME);
            }
        }

        final Collection<W> elementWindows =
                windowAssigner.assignWindows(
                        element.getValue(), element.getTimestamp(), windowAssignerContext);

        boolean isSkippedElement = true;

        final K key = keySelector.getKey(element.getValue());
        if (keyedStateBackend != null) {
            this.<K>getKeyedStateBackend().setCurrentKey(key);
        }

        final long elementTimestamp = element.getTimestamp();

        if (windowAssigner instanceof MergingWindowAssigner) {
            isSkippedElement = processElementForMergingWindow(element, elementWindows, key, elementTimestamp);
        } else {
            isSkippedElement = processElementForRegularWindow(element, elementWindows, key, elementTimestamp);
        }

        if (isSkippedElement && isElementLate(element)) {
            if (lateDataOutputTag != null) {
                sideOutput(element);
            } else {
                // Late record with no side output channel: dropped. Count it so
                // the data-loss observability gap is visible at operator level.
                numLateRecordsDropped.increment();
            }
        }
    }

    private boolean processElementForMergingWindow(
            StreamRecord<IN> element, Collection<W> elementWindows, K key, long elementTimestamp) throws Exception {
        MergingWindowSet<W> mergingWindows = getMergingWindowSet();
        boolean isSkippedElement = true;

        for (W window : elementWindows) {
            W actualWindow =
                    mergingWindows.addWindow(
                            window,
                            new MergingWindowSet.MergeFunction<W>() {
                                @Override
                                public void merge(
                                        W mergeResult,
                                        Collection<W> mergedWindows,
                                        W stateWindowResult,
                                        Collection<W> mergedStateWindows)
                                        throws Exception {

                                    if ((windowAssigner.isEventTime()
                                            && mergeResult.maxTimestamp() + allowedLateness
                                            <= internalTimerService
                                            .currentWatermark())) {
                                        throw new StreamException(ERR_STREAM_WINDOW_MERGE_INVALID_WATERMARK)
                                                .param(ARG_WATERMARK, internalTimerService.currentWatermark())
                                                .param(ARG_WINDOW, mergeResult);
                                    } else if (!windowAssigner.isEventTime()) {
                                        long currentProcessingTime =
                                                internalTimerService.currentProcessingTime();
                                        if (mergeResult.maxTimestamp()
                                                <= currentProcessingTime) {
                                            throw new StreamException(ERR_STREAM_WINDOW_MERGE_INVALID_PROCESSING_TIME)
                                                    .param(ARG_PROCESSING_TIME, currentProcessingTime)
                                                    .param(ARG_WINDOW, mergeResult);
                                        }
                                    }

                                    triggerContext.key = key;
                                    triggerContext.window = mergeResult;

                                    triggerContext.onMerge(mergedWindows);

                                    for (W m : mergedWindows) {
                                        triggerContext.window = m;
                                        triggerContext.clear();
                                        // Delete with the MERGED window m as the
                                        // baseline — the trigger accumulator stateKey embeds
                                        // triggerContext.window (the actual/merged window),
                                        // which differs from the stateWindow in merge
                                        // scenarios. Must run after triggerContext.clear()
                                        // (which may rebuild the entry via getSimpleAccumulator).
                                        removeTriggerAccumulators(key, m);
                                        // Pane entries are
                                        // registered by the actual window a firing saw; a
                                        // merged-away window's pane entry dies with the merge.
                                        if (paneTracking != null) {
                                            paneTracking.remove(paneKey(key, m));
                                        }
                                        // WI8 R-registry: the merged-away window's registry
                                        // entry dies with the merge; its pending max-delay
                                        // marker and timer are dropped with it.
                                        removeActiveWindow(key, m);
                                        clearPendingMaxDelay(key, m);
                                        deleteMaxDelayTimer(m);
                                        // G-3: per-window user state (ctx.windowState()) of a
                                        // merged-away ACTUAL window dies with the merge. Required
                                        // IN ADDITION to the mergeWindowContents wiring below:
                                        // on the first merge the surviving window's state window
                                        // is REUSED as the representative (mergedStateWindows is
                                        // empty), so the retired actual window would otherwise
                                        // never reach any discard path.
                                        clearUserWindowState(m);
                                        deleteCleanupTimer(m);
                                    }

                                    // WI8 R-registry: transfer the surviving window's registry
                                    // entry to the new actual window. Merging never re-announces
                                    // the window — no OPEN is emitted on a merge.
                                    transferActiveWindow(key, mergeResult);
                                    // WI8 R-maxdelay: the merged window's deadline moved with
                                    // its new end — re-register exactly like the cleanup timer
                                    // is re-registered by the element path, and (re-)mark the
                                    // pending flag under the merged window's namespace.
                                    registerMaxDelayTimer(key, mergeResult);

                                    mergeWindowContents(key, stateWindowResult, mergedStateWindows);
                                }
                            });

            if (isWindowLate(actualWindow)) {
                mergingWindows.retireWindow(actualWindow);
                continue;
            }
            isSkippedElement = false;

            W stateWindow = mergingWindows.getStateWindow(actualWindow);
            if (stateWindow == null) {
                throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL,
                        "Window " + window + " is not in in-flight window set.");
            }
            processWindowElement(key, actualWindow, stateWindow, element, elementTimestamp);
        }

        mergingWindows.persist();
        return isSkippedElement;
    }

    /**
     * Shared element-processing skeleton for one accepted window — used by BOTH
     * the merging and the regular element paths (the two paths differ only in how the pane's stateWindow is resolved:
     * merging windows keep the pane state under the possibly-different state
     * window returned by {@link MergingWindowSet#getStateWindow}, regular
     * windows pass the actual window itself as the state window).
     */
    private void processWindowElement(K key, W actualWindow, W stateWindow,
                                      StreamRecord<IN> element, long elementTimestamp) throws Exception {
        // WI8 R-registry: OPEN fires when the window is FIRST registered in the
        // active-window registry. Entries survive content clears (a DISCARDING fire
        // must not re-announce the window), so a later element in the same window is
        // a no-op here.
        if (registerActiveWindow(key, actualWindow)) {
            emitLifecycleEvent(WindowLifecycleEvent.Type.OPEN, key, actualWindow);
        }

        addWindowElement(key, stateWindow, element.getValue(), elementTimestamp);

        triggerContext.key = key;
        triggerContext.window = actualWindow;

        TriggerResult triggerResult = triggerContext.onElement(element);

        if (triggerResult.isFire()) {
            ACC contents = getWindowContents(key, stateWindow);
            if (contents != null) {
                emitWindowContents(key, actualWindow, stateWindow, contents);
            }
        }

        if (triggerResult.isPurge()) {
            clearWindowContents(key, actualWindow, stateWindow);
            // The purge path must ALSO clear the trigger state — the
            // accumulator entries are keyed with triggerContext.window (the
            // ACTUAL window, not the stateWindow), so the delete baseline is
            // actualWindow; and the delete must run AFTER triggerContext.clear()
            // (the clear may rebuild the entry via getSimpleAccumulator).
            triggerContext.clear();
            removeTriggerAccumulators(key, actualWindow);
            // G-3: per-window user state (ctx.windowState()) must be released
            // with the window (Flink clearAllState → processContext.clear()).
            clearUserWindowState(actualWindow);
            // WI8 R-registry: FIRE_AND_PURGE ends the window instance — drop the
            // registry entry (without a CLOSE event) so a later record in the same
            // range is a NEW window instance and re-announces OPEN.
            removeActiveWindow(key, actualWindow);
        }
        registerCleanupTimer(actualWindow);
        registerMaxDelayTimer(key, actualWindow);
    }

    private boolean processElementForRegularWindow(
            StreamRecord<IN> element, Collection<W> elementWindows, K key, long elementTimestamp) throws Exception {
        boolean isSkippedElement = true;

        for (W window : elementWindows) {
            boolean late = isWindowLate(window);
            if (late) {
                continue;
            }
            isSkippedElement = false;
            processWindowElement(key, window, window, element, elementTimestamp);
        }

        return isSkippedElement;
    }

    @Override
    public void onEventTime(InternalTimer<K, W> timer) throws Exception {
        onTimer(timer, true);
    }

    @Override
    public void onProcessingTime(InternalTimer<K, W> timer) throws Exception {
        onTimer(timer, false);
    }

    /**
     * Shared template for {@link #onEventTime} and {@link #onProcessingTime}, which were
     * near-verbatim copies except for three points, parameterized here:
     * <ol>
     *   <li>Trigger callback: {@code isEventTime} selects {@link Context#onEventTime(long)}
     *       vs {@link Context#onProcessingTime(long)}.</li>
     *   <li>Cleanup branch polarity: {@code windowAssigner.isEventTime() == isEventTime}
     *       reproduces {@code windowAssigner.isEventTime()} on the event-time path and
     *       {@code !windowAssigner.isEventTime()} on the processing-time path.</li>
     *   <li>Comments: unified into the fuller event-time wording (semantically identical
     *       on both paths).</li>
     * </ol>
     */
    private void onTimer(InternalTimer<K, W> timer, boolean isEventTime) throws Exception {
        triggerContext.key = timer.getKey();
        triggerContext.window = timer.getNamespace();

        // Restore the key context before reading any key-scoped state (e.g.
        // MergingWindowSet). Timers fire in timestamp order across all keys, so
        // the backend's current key may still point at whichever key was being
        // processed when this timer was registered. Without this, getMergingWindowSet()
        // would read the wrong key's mapping and getStateWindow() would return null,
        // silently dropping the window's output.
        if (keyedStateBackend != null) {
            this.<K>getKeyedStateBackend().setCurrentKey(triggerContext.key);
        }

        MergingWindowSet<W> mergingWindows;

        if (windowAssigner instanceof MergingWindowAssigner) {
            mergingWindows = getMergingWindowSet();
            W stateWindow = mergingWindows.getStateWindow(triggerContext.window);
            if (stateWindow == null) {
                // Timer firing for non-existent window, this can only happen if a
                // trigger did not clean up timers. We have already cleared the merging
                // window and therefore the Trigger state, however, so nothing to do.
                return;
            }
        } else {
            mergingWindows = null;
        }

        // WI8 R-maxdelay: consult the pending flag FIRST. A hit means this timer is the
        // max-delay fallback deadline — force one emission WITHOUT invoking the user
        // trigger (its state/timers must not observe a synthetic firing, so a user
        // processing-time trigger is never fed by the fallback). FIRE, no purge — the
        // allowedLateness window stays intact.
        if (!isEventTime && maxDelay > 0
                && clearPendingMaxDelayIfMarked(triggerContext.key, triggerContext.window)) {
            W stateWindow = mergingWindows != null
                    ? mergingWindows.getStateWindow(triggerContext.window)
                    : triggerContext.window;
            if (stateWindow != null) {
                ACC contents = getWindowContents(triggerContext.key, stateWindow);
                if (contents != null) {
                    emitWindowContents(triggerContext.key, triggerContext.window, stateWindow, contents);
                }
            }
            if (mergingWindows != null) {
                mergingWindows.persist();
            }
            return;
        }

        TriggerResult triggerResult = isEventTime
                ? triggerContext.onEventTime(timer.getTimestamp())
                : triggerContext.onProcessingTime(timer.getTimestamp());

        if (triggerResult.isFire()) {
            W stateWindow = mergingWindows != null
                    ? mergingWindows.getStateWindow(triggerContext.window)
                    : triggerContext.window;
            ACC contents = getWindowContents(triggerContext.key, stateWindow);
            if (contents != null) {
                emitWindowContents(triggerContext.key, triggerContext.window, stateWindow, contents);
            }
        }

        if (triggerResult.isPurge()) {
            W stateWindow = mergingWindows != null
                    ? mergingWindows.getStateWindow(triggerContext.window)
                    : triggerContext.window;
            clearWindowContents(triggerContext.key, triggerContext.window, stateWindow);
            // Symmetric with the element paths — the timer PURGE branch
            // cleared window contents without clearing the trigger state (leaking
            // both the accumulator entry AND the trigger's registered timers).
            triggerContext.clear();
            removeTriggerAccumulators(triggerContext.key, triggerContext.window);
            // G-3: release per-window user state together with the window.
            clearUserWindowState(triggerContext.window);
            // WI8 R-registry: FIRE_AND_PURGE ends the window instance (no CLOSE
            // event) — a later record in the same range is a new window instance.
            removeActiveWindow(triggerContext.key, triggerContext.window);
        }

        if (windowAssigner.isEventTime() == isEventTime
                && isCleanupTime(triggerContext.window, timer.getTimestamp())) {
            W stateWindow = mergingWindows != null
                    ? mergingWindows.getStateWindow(triggerContext.window)
                    : triggerContext.window;
            if (stateWindow != null) {
                // WI8 R-registry: the window's lifetime ends here — announce CLOSE
                // while the entry is still registered, then drop it.
                emitLifecycleEvent(WindowLifecycleEvent.Type.CLOSE,
                        triggerContext.key, triggerContext.window);
                removeActiveWindow(triggerContext.key, triggerContext.window);
                // WI8 R-maxdelay: a surviving maxDelay deadline must never fire for a
                // cleaned-up window.
                clearPendingMaxDelay(triggerContext.key, triggerContext.window);
                deleteMaxDelayTimer(triggerContext.window);
                clearWindowContents(triggerContext.key, triggerContext.window, stateWindow);
                triggerContext.clear();
                // Delete after the last clear (the clear may rebuild).
                removeTriggerAccumulators(triggerContext.key, triggerContext.window);
                // G-3: release per-window user state together with the window.
                // processContext.window is only assigned on the emit path, so it
                // must be re-pointed at the expiring window before the clear.
                clearUserWindowState(triggerContext.window);
                // Retire the in-flight window (= cleanup timer namespace =
                // MergingWindowSet mapping KEY) so the mapping converges after cleanup —
                // otherwise the cleaned window leaks into the checkpointed merging-sets
                // state (unbounded growth) and later overlapping elements merge into a
                // stale range. Retiring the state-window VALUE instead would throw
                // StreamException (key not found, MergingWindowSet).
                if (mergingWindows != null) {
                    mergingWindows.retireWindow(triggerContext.window);
                }
            }
        }

        if (mergingWindows != null) {
            // need to make sure to update the merging state in state
            mergingWindows.persist();
        }
    }

    /**
     * Removes every {@link #triggerAccumulators} entry
     * whose stateKey was built for {@code (key, window)} — the exact prefix
     * constructed by {@code Context#getSimpleAccumulator}
     * ({@code "trigger_" + key + STATE_KEY_SEPARATOR + window + STATE_KEY_SEPARATOR}).
     *
     * <p><b>Call-site contract:</b> must run AFTER the last
     * {@code triggerContext.clear()} on the path. {@code CountTrigger.clear} /
     * {@code ContinuousProcessingTimeTrigger.clear} call
     * {@code getSimpleAccumulator()}, which RE-CREATES a deleted entry on miss
     * (the {@code accums.put} in getSimpleAccumulator), so deleting inside
     * {@code clearWindowContents} (which purge paths run BEFORE the trigger
     * clear) would be silently undone. After the final clear, no further
     * {@code getSimpleAccumulator} call can occur for this window, so the
     * prefix delete is the terminal state. This closes the unbounded-growth
     * defect: entries were only ever put (single write point) and never
     * removed — purged/cleaned/merged windows leaked into the map, the
     * checkpoint, and the restored operator forever.
     */
    private void removeTriggerAccumulators(K key, W window) {
        if (triggerAccumulators == null || triggerAccumulators.isEmpty()) {
            return;
        }
        String prefix = "trigger_" + key + STATE_KEY_SEPARATOR + window + STATE_KEY_SEPARATOR;
        List<String> indexed = triggerAccumulatorIndex != null
                ? triggerAccumulatorIndex.remove(prefix)
                : null;
        if (indexed != null) {
            // indexed path: O(entries of this pane) instead of an O(W) scan over
            // the whole accumulator map (PF-04)
            for (String stateKey : indexed) {
                triggerAccumulators.remove(stateKey);
            }
            return;
        }
        // fail-safe: entries without an index entry (foreign restore shapes) keep
        // the original prefix-scan semantics — never silently leak
        triggerAccumulators.keySet().removeIf(stateKey -> stateKey.startsWith(prefix));
    }

    /**
     * Registers {@code stateKey} under its pane prefix in the reverse index
     * (creation point and restore rebuild only — never on the per-record path).
     */
    private void indexTriggerAccumulator(String stateKey) {
        if (triggerAccumulatorIndex == null) {
            this.triggerAccumulatorIndex = new HashMap<>();
        }
        String prefix = stateKey.substring(0,
                stateKey.lastIndexOf(STATE_KEY_SEPARATOR) + 1);
        triggerAccumulatorIndex.computeIfAbsent(prefix, p -> new ArrayList<>()).add(stateKey);
    }

    /**
     * {@code window} is the ACTUAL window (used for
     * pane tracking, user-function context and output timestamp); {@code stateWindow} is
     * the STATE window (namespace under which contents and element timestamps live —
     * differs from the actual window after a merging-assigner merge). The timestamps
     * must be written and read through the same (state) window, otherwise every
     * merging fire reads null and the DISCARDING clear hits the wrong namespace.
     */
    @SuppressWarnings("unchecked")
    private void emitWindowContents(K key, W window, W stateWindow, ACC contents) throws Exception {
        timestampedCollector.setAbsoluteTimestamp(window.maxTimestamp());
        processContext.window = window;

        PaneInfo paneInfo = computePaneInfo(key, window);
        processContext.currentPaneInfo = paneInfo;

        if (evictor != null) {
            if (newAppendingWindowState != null) {
                // The builder never combines an appending descriptor with an evictor
                // (evictor ⇒ ListStateDescriptor); reaching here means a hand-built
                // operator has an incompatible layout — fail fast instead of CCE-ing
                // on the Iterable cast below (no-silent-skip, plan guide #24).
                throw new StreamException(ERR_STREAM_UNSUPPORTED)
                        .param(ARG_OPERATION, "WindowOperator.emitWindowContents")
                        .param(ARG_DETAIL, "Evictor path requires a list or map window-contents state, "
                                + "but an appending-state descriptor is configured");
            }
            Iterable<IN> elements = (Iterable<IN>) contents;
            List<TimestampedValue<IN>> wrapped = new ArrayList<>();
            List<Long> storedTimestamps = getElementTimestamps(key, stateWindow);
            int idx = 0;
            for (IN element : elements) {
                long elementTimestamp;
                if (storedTimestamps != null && idx < storedTimestamps.size()) {
                    elementTimestamp = storedTimestamps.get(idx);
                } else {
                    elementTimestamp = internalTimerService.currentWatermark();
                }
                wrapped.add(new TimestampedValue<>(element, elementTimestamp));
                idx++;
            }
            Evictor.EvictorContext evictorContext = new Evictor.EvictorContext() {
                @Override
                public long getCurrentProcessingTime() {
                    return internalTimerService.currentProcessingTime();
                }

                @Override
                public long getCurrentWatermark() {
                    return internalTimerService.currentWatermark();
                }
            };
            // Flink semantics pass the PRE-eviction element count to both
            // evictBefore and evictAfter (Flink WindowOperator captures the count once
            // before evictBefore). Passing a shrunk count to evictAfter would skew every
            // size-aware evictor's decision.
            int preEvictionSize = wrapped.size();
            evictor.evictBefore(wrapped, preEvictionSize, window, evictorContext);
            List<IN> evictedElements = new ArrayList<>();
            for (TimestampedValue<IN> tv : wrapped) {
                evictedElements.add(tv.getValue());
            }
            userFunction.process(
                    key, window, processContext, (ACC) (Iterable<IN>) evictedElements, timestampedCollector);
            evictor.evictAfter(wrapped, preEvictionSize, window, evictorContext);
            // Eviction must physically shrink the window state (Flink's
            // iterator.remove() on the pane list). Trimming only the local `wrapped`
            // copy would let evicted elements return on every subsequent fire and
            // GlobalWindows+evictor (countWindow(size, slide)) grow without bound.
            writeBackEvictedWindow(key, stateWindow, wrapped);
        } else {
            userFunction.process(
                    key, window, processContext, contents, timestampedCollector);
        }

        // WI10/D9: skip purge when allowedLateness > 0 on an event-time window.
        // The cleanup timer (at window.maxTimestamp + allowedLateness) already
        // clears contents at the cleanup point; purging on fire would reduce
        // the late re-fire to a partial aggregate, breaking D1=(a) full-aggregate.
        // GlobalWindows (not event-time) and processing-time paths keep eager
        // purge (no lateness semantics; prevents unbounded state growth).
        boolean skipPurgeForLateness = allowedLateness > 0 && windowAssigner.isEventTime();
        if (accumulationMode == AccumulationMode.DISCARDING && !skipPurgeForLateness) {
            // DISCARDING under a merging
            // assigner must clear the STATE window namespace (where contents live),
            // not the actual window (a clear on the actual window would be a silent no-op).
            clearWindowContents(key, window, stateWindow);
        }
    }

    /**
     * Writes the surviving elements (post-evictAfter) back to the window-contents
     * state and trims the element-timestamps side store in lockstep so index alignment
     * between the two survives eviction.
     */
    @SuppressWarnings("unchecked")
    private void writeBackEvictedWindow(K key, W stateWindow, List<TimestampedValue<IN>> survivors) throws Exception {
        List<IN> survivingElements = new ArrayList<>(survivors.size());
        for (TimestampedValue<IN> tv : survivors) {
            survivingElements.add(tv.getValue());
        }

        if (newListWindowState != null) {
            IKeyedStateBackend<K> typedBackend = this.getKeyedStateBackend();
            typedBackend.setCurrentKey(key);
            newListWindowState.setCurrentNamespace(stateWindow);
            try {
                newListWindowState.update(survivingElements);
            } catch (java.io.IOException e) {
                throw new StreamException(ERR_STREAM_STATE_ERROR, e)
                        .param(ARG_DETAIL, "Failed to write back evicted window contents");
            }
        } else {
            setWindowContents(key, stateWindow, (ACC) survivingElements);
        }

        if (elementTimestampsState != null) {
            IKeyedStateBackend<K> typedBackend = this.getKeyedStateBackend();
            typedBackend.setCurrentKey(key);
            typedBackend.setCurrentNamespace(windowNamespace(stateWindow));
            List<Long> survivingTimestamps = new ArrayList<>(survivors.size());
            for (TimestampedValue<IN> tv : survivors) {
                survivingTimestamps.add(tv.getTimestamp());
            }
            elementTimestampsState.put(ELEMENT_TIMESTAMPS_KEY, survivingTimestamps);
        }
    }

    private PaneInfo computePaneInfo(K key, W window) {
        String paneKey = paneKey(key, window);
        PaneTrackingInfo tracking = paneTracking.get(paneKey);
        if (tracking == null) {
            tracking = new PaneTrackingInfo();
            paneTracking.put(paneKey, tracking);
        }

        long watermark = internalTimerService.currentWatermark();
        PaneInfo.PaneTiming timing;
        boolean isOnTimeOrLate = watermark >= window.maxTimestamp();

        if (isOnTimeOrLate && !tracking.onTimeEmitted) {
            timing = PaneInfo.PaneTiming.ON_TIME;
            tracking.onTimeEmitted = true;
        } else if (isOnTimeOrLate && tracking.onTimeEmitted) {
            timing = PaneInfo.PaneTiming.LATE;
        } else {
            timing = PaneInfo.PaneTiming.EARLY;
        }

        boolean isFirst = tracking.paneIndex == 0;
        int index = tracking.paneIndex;
        tracking.paneIndex++;

        return new PaneInfo(index, isFirst, false, timing);
    }

    /**
     * Single-slot memo for {@link #paneKey(Object, Window)} (plan 2601 C9-009):
     * consecutive records target the same (key, window) pair, so the composite
     * pane-key string is rebuilt once per (key, window) switch instead of once
     * per record. paneKey is a pure function of its two arguments — merge/purge/
     * transfer/clear do not affect its computation, so no invalidation points
     * are needed. Task-thread confined; compared by value ({@code Objects.equals}
     * on both components), so a stale entry can never yield a wrong pane key.
     */
    private transient K lastPaneKeyKey;
    private transient W lastPaneKeyWindow;
    private transient String lastPaneKeyValue;

    private String paneKey(K key, W window) {
        if (lastPaneKeyValue != null && java.util.Objects.equals(key, lastPaneKeyKey)
                && java.util.Objects.equals(window, lastPaneKeyWindow)) {
            return lastPaneKeyValue;
        }
        String paneKey = key + STATE_KEY_SEPARATOR + windowNamespace(window);
        lastPaneKeyKey = key;
        lastPaneKeyWindow = window;
        lastPaneKeyValue = paneKey;
        return paneKey;
    }

    /**
     * Returns true if the pane key corresponds to a {@link TimeWindow}-scoped pane. Only such
     * panes participate in checkpoint/restore because {@link #windowNamespace} is reversible
     * (stable, unique {@code TW:start,end}) for TimeWindow but irreversible
     * ({@code className#toString}) for other window types.
     */
    private static boolean isTimeWindowPaneKey(String paneKey) {
        return paneKey != null && paneKey.contains(STATE_KEY_SEPARATOR + "TW:");
    }

    /**
     * Snapshots the TimeWindow-scoped pane-tracking entries into a serializable DTO.
     */
    private PaneTrackingSnapshot snapshotPaneTracking() {
        List<PaneTrackingSnapshot.PaneTrackingEntry> entries = new ArrayList<>();
        for (Map.Entry<String, PaneTrackingInfo> e : paneTracking.entrySet()) {
            if (!isTimeWindowPaneKey(e.getKey())) {
                continue;
            }
            PaneTrackingInfo info = e.getValue();
            entries.add(new PaneTrackingSnapshot.PaneTrackingEntry(
                    e.getKey(), info.paneIndex, info.onTimeEmitted));
        }
        return new PaneTrackingSnapshot(entries);
    }

    private static class PaneTrackingInfo {
        int paneIndex = 0;
        boolean onTimeEmitted = false;
    }

    /**
     * Serializable snapshot DTO of the pane-tracking map. Only TimeWindow-scoped
     * entries are stored (see {@link #isTimeWindowPaneKey}).
     *
     * <p>The JSON checkpoint persist path ({@code CheckpointSerDe}) converts this DTO
     * to a plain JSON-safe map form via {@link #toSerializableForm()} / {@link
     * #fromSerializableForm(Map)} — the DTO itself is not a Nop {@code @DataBean}.
     */
    public static final class PaneTrackingSnapshot implements java.io.Serializable {
        private static final long serialVersionUID = 1L;

        private static final String FORM_TYPE_PANE_TRACKING = "PaneTrackingSnapshot";

        private final List<PaneTrackingEntry> entries;

        public PaneTrackingSnapshot(List<PaneTrackingEntry> entries) {
            this.entries = entries != null ? entries : new ArrayList<>();
        }

        public List<PaneTrackingEntry> getEntries() {
            return entries;
        }

        /**
         * JSON-safe map form used by the checkpoint persist path. Self-describing via
         * {@code "@type"}.
         */
        @SuppressWarnings("unchecked")
        public Map<String, Object> toSerializableForm() {
            java.util.LinkedHashMap<String, Object> form = new java.util.LinkedHashMap<>();
            form.put("@type", FORM_TYPE_PANE_TRACKING);
            List<Object> entryForms = new ArrayList<>();
            for (PaneTrackingEntry entry : entries) {
                entryForms.add(entry.toSerializableForm());
            }
            form.put("entries", entryForms);
            return form;
        }

        /**
         * Rebuilds a {@link PaneTrackingSnapshot} from the JSON-safe form produced by
         * {@link #toSerializableForm()}. Returns {@code null} for non-pane-tracking maps.
         */
        @SuppressWarnings("unchecked")
        public static PaneTrackingSnapshot fromSerializableForm(Map<String, Object> form) {
            if (form == null || !FORM_TYPE_PANE_TRACKING.equals(form.get("@type"))) {
                return null;
            }
            List<PaneTrackingEntry> result = new ArrayList<>();
            List<Object> entryForms = (List<Object>) form.get("entries");
            if (entryForms != null) {
                for (Object f : entryForms) {
                    if (f instanceof Map) {
                        result.add(PaneTrackingEntry.fromSerializableForm((Map<String, Object>) f));
                    }
                }
            }
            return new PaneTrackingSnapshot(result);
        }

        public static final class PaneTrackingEntry implements java.io.Serializable {
            private static final long serialVersionUID = 1L;

            private final String paneKey;
            private final int paneIndex;
            private final boolean onTimeEmitted;

            public PaneTrackingEntry(String paneKey, int paneIndex, boolean onTimeEmitted) {
                this.paneKey = paneKey;
                this.paneIndex = paneIndex;
                this.onTimeEmitted = onTimeEmitted;
            }

            public String getPaneKey() {
                return paneKey;
            }

            public int getPaneIndex() {
                return paneIndex;
            }

            public boolean isOnTimeEmitted() {
                return onTimeEmitted;
            }

            public Map<String, Object> toSerializableForm() {
                java.util.LinkedHashMap<String, Object> form = new java.util.LinkedHashMap<>();
                form.put("paneKey", paneKey);
                form.put("paneIndex", paneIndex);
                form.put("onTimeEmitted", onTimeEmitted);
                return form;
            }

            public static PaneTrackingEntry fromSerializableForm(Map<String, Object> form) {
                return new PaneTrackingEntry(
                        (String) form.get("paneKey"),
                        form.get("paneIndex") instanceof Number ? ((Number) form.get("paneIndex")).intValue() : 0,
                        Boolean.TRUE.equals(form.get("onTimeEmitted")));
            }
        }
    }

    /**
     * WI8 R-registry: one active window in the registry — the actual window plus the
     * key it belongs to, so lifecycle events (IDLE enumeration in particular) can name
     * both. Equality is (key, window) value equality (TimeWindow compares start/end).
     */
    static final class ActiveWindow<K, W extends Window> implements java.io.Serializable {
        private static final long serialVersionUID = 1L;

        final K key;
        final W window;

        ActiveWindow(K key, W window) {
            this.key = key;
            this.window = window;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof ActiveWindow)) {
                return false;
            }
            ActiveWindow<?, ?> other = (ActiveWindow<?, ?>) o;
            return java.util.Objects.equals(key, other.key)
                    && java.util.Objects.equals(window, other.window);
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hashCode(key) * 31 + java.util.Objects.hashCode(window);
        }

        @Override
        public String toString() {
            return "ActiveWindow{key=" + key + ", window=" + window + "}";
        }
    }

    /**
     * Serializable snapshot DTO of the active-window registry. Only TimeWindow-scoped
     * entries are stored (see {@link #isTimeWindowPaneKey}) — same restriction as the
     * pane-tracking snapshot.
     *
     * <p>The JSON checkpoint persist path converts this DTO to a plain JSON-safe map
     * form via {@link #toSerializableForm()} / {@link #fromSerializableForm(Map)}.
     */
    public static final class ActiveWindowSnapshot implements java.io.Serializable {
        private static final long serialVersionUID = 1L;

        private static final String FORM_TYPE_ACTIVE_WINDOWS = "ActiveWindowSnapshot";

        private final List<ActiveWindowEntry> entries;

        public ActiveWindowSnapshot(List<ActiveWindowEntry> entries) {
            this.entries = entries != null ? entries : new ArrayList<>();
        }

        public List<ActiveWindowEntry> getEntries() {
            return entries;
        }

        /**
         * JSON-safe map form used by the checkpoint persist path. Self-describing via
         * {@code "@type"}.
         */
        public Map<String, Object> toSerializableForm() {
            java.util.LinkedHashMap<String, Object> form = new java.util.LinkedHashMap<>();
            form.put("@type", FORM_TYPE_ACTIVE_WINDOWS);
            List<Object> entryForms = new ArrayList<>();
            for (ActiveWindowEntry entry : entries) {
                entryForms.add(entry.toSerializableForm());
            }
            form.put("entries", entryForms);
            return form;
        }

        /**
         * Rebuilds an {@link ActiveWindowSnapshot} from the JSON-safe form produced by
         * {@link #toSerializableForm()}. Returns {@code null} for non-registry maps.
         */
        @SuppressWarnings("unchecked")
        public static ActiveWindowSnapshot fromSerializableForm(Map<String, Object> form) {
            if (form == null || !FORM_TYPE_ACTIVE_WINDOWS.equals(form.get("@type"))) {
                return null;
            }
            List<ActiveWindowEntry> result = new ArrayList<>();
            List<Object> entryForms = (List<Object>) form.get("entries");
            if (entryForms != null) {
                for (Object f : entryForms) {
                    if (f instanceof Map) {
                        result.add(ActiveWindowEntry.fromSerializableForm((Map<String, Object>) f));
                    }
                }
            }
            return new ActiveWindowSnapshot(result);
        }

        public static final class ActiveWindowEntry implements java.io.Serializable {
            private static final long serialVersionUID = 1L;

            private final String paneKey;
            private final Object key;
            private final long windowStart;
            private final long windowEnd;

            public ActiveWindowEntry(String paneKey, Object key, long windowStart, long windowEnd) {
                this.paneKey = paneKey;
                this.key = key;
                this.windowStart = windowStart;
                this.windowEnd = windowEnd;
            }

            public String getPaneKey() {
                return paneKey;
            }

            public Object getKey() {
                return key;
            }

            public long getWindowStart() {
                return windowStart;
            }

            public long getWindowEnd() {
                return windowEnd;
            }

            public Map<String, Object> toSerializableForm() {
                java.util.LinkedHashMap<String, Object> form = new java.util.LinkedHashMap<>();
                form.put("paneKey", paneKey);
                form.put("key", key);
                form.put("windowStart", windowStart);
                form.put("windowEnd", windowEnd);
                return form;
            }

            public static ActiveWindowEntry fromSerializableForm(Map<String, Object> form) {
                long start = form.get("windowStart") instanceof Number
                        ? ((Number) form.get("windowStart")).longValue() : 0L;
                long end = form.get("windowEnd") instanceof Number
                        ? ((Number) form.get("windowEnd")).longValue() : 0L;
                return new ActiveWindowEntry(
                        (String) form.get("paneKey"),
                        form.get("key"),
                        start,
                        end);
            }
        }
    }

    /**
     * Snapshots the TimeWindow-scoped active-window registry entries into a
     * serializable DTO. Returns {@code null} when nothing participates.
     */
    private ActiveWindowSnapshot snapshotActiveWindows() {
        List<ActiveWindowSnapshot.ActiveWindowEntry> entries = new ArrayList<>();
        for (Map.Entry<String, Set<ActiveWindow<K, W>>> e : activeWindows.entrySet()) {
            if (!isTimeWindowPaneKey(e.getKey())) {
                continue;
            }
            for (ActiveWindow<K, W> active : e.getValue()) {
                entries.add(new ActiveWindowSnapshot.ActiveWindowEntry(
                        e.getKey(), active.key,
                        windowStart(active.window), windowEnd(active.window)));
            }
        }
        if (entries.isEmpty()) {
            return null;
        }
        return new ActiveWindowSnapshot(entries);
    }

    /**
     * Write skipped late arriving element to SideOutput.
     *
     * @param element skipped late arriving element to side output
     */
    protected void sideOutput(StreamRecord<IN> element) {
        output.collect(lateDataOutputTag, element);
    }

    /**
     * Retrieves the {@link MergingWindowSet} for the currently active key. The caller must ensure
     * that the correct key is set in the state backend.
     *
     * <p>The caller must also ensure to properly persist changes to state using {@link
     * MergingWindowSet#persist()}.
     */
    @SuppressWarnings("unchecked")
    protected MergingWindowSet<W> getMergingWindowSet() throws Exception {
        @SuppressWarnings("unchecked")
        MergingWindowAssigner<? super IN, W> mergingAssigner =
                (MergingWindowAssigner<? super IN, W>) windowAssigner;
        return new MergingWindowSet<>(mergingAssigner, mergingSetsState);
    }

    /**
     * Returns {@code true} if the watermark is after the end timestamp plus the allowed lateness of
     * the given window.
     */
    protected boolean isWindowLate(W window) {
        return (windowAssigner.isEventTime()
                && (cleanupTime(window) <= internalTimerService.currentWatermark()));
    }

    /**
     * Decide if a record is currently late, based on current watermark and allowed lateness.
     *
     * @param element The element to check
     * @return The element for which should be considered when sideoutputs
     */
    protected boolean isElementLate(StreamRecord<IN> element) {
        return (windowAssigner.isEventTime())
                && (element.getTimestamp() + allowedLateness
                <= internalTimerService.currentWatermark());
    }

    /**
     * Registers a timer to cleanup the content of the window.
     *
     * @param window the window whose state to discard
     */
    protected void registerCleanupTimer(W window) {
        long cleanupTime = cleanupTime(window);
        if (cleanupTime == Long.MAX_VALUE) {
            // don't set a GC timer for "end of time"
            return;
        }

        if (windowAssigner.isEventTime()) {
            triggerContext.registerEventTimeTimer(cleanupTime);
        } else {
            triggerContext.registerProcessingTimeTimer(cleanupTime);
        }
    }

    /**
     * Deletes the cleanup timer set for the contents of the provided window.
     *
     * @param window the window whose state to discard
     */
    protected void deleteCleanupTimer(W window) {
        long cleanupTime = cleanupTime(window);
        if (cleanupTime == Long.MAX_VALUE) {
            // no need to clean up because we didn't set one
            return;
        }
        if (windowAssigner.isEventTime()) {
            triggerContext.deleteEventTimeTimer(cleanupTime);
        } else {
            triggerContext.deleteProcessingTimeTimer(cleanupTime);
        }
    }

    /**
     * Returns the cleanup time for a window, which is {@code window.maxTimestamp +
     * allowedLateness}. In case this leads to a value greater than {@link Long#MAX_VALUE} then a
     * cleanup time of {@link Long#MAX_VALUE} is returned.
     *
     * @param window the window whose cleanup time we are computing.
     */
    private long cleanupTime(W window) {
        if (windowAssigner.isEventTime()) {
            long cleanupTime = window.maxTimestamp() + allowedLateness;
            return cleanupTime >= window.maxTimestamp() ? cleanupTime : Long.MAX_VALUE;
        } else {
            return window.maxTimestamp();
        }
    }

    /**
     * Returns {@code true} if the given time is the cleanup time for the given window.
     */
    protected final boolean isCleanupTime(W window, long time) {
        return time == cleanupTime(window);
    }

    // ------------------------------------------------------------------------
    // WI8 (plan 2332): active-window registry, lifecycle events, maxDelay fallback
    // ------------------------------------------------------------------------

    /**
     * Registers the window in the active-window registry.
     *
     * @return {@code true} if the window was newly inserted (the OPEN signal);
     * {@code false} when the window was already active (no re-announcement).
     */
    private boolean registerActiveWindow(K key, W window) {
        return activeWindows.computeIfAbsent(paneKey(key, window), k -> new LinkedHashSet<>())
                .add(new ActiveWindow<>(key, window));
    }

    /**
     * R-registry merge semantics: moves the surviving window's registry entry to the
     * new actual window WITHOUT emitting OPEN — a merge continues an existing window
     * instance, it does not create one.
     */
    private void transferActiveWindow(K key, W newActualWindow) {
        activeWindows.computeIfAbsent(paneKey(key, newActualWindow), k -> new LinkedHashSet<>())
                .add(new ActiveWindow<>(key, newActualWindow));
    }

    private void removeActiveWindow(K key, W window) {
        if (activeWindows == null) {
            return;
        }
        // one paneKey computation serves both the lookup and the empty-set removal
        String pane = paneKey(key, window);
        Set<ActiveWindow<K, W>> set = activeWindows.get(pane);
        if (set != null) {
            set.remove(new ActiveWindow<>(key, window));
            if (set.isEmpty()) {
                activeWindows.remove(pane);
            }
        }
    }

    /** Test accessor for the active-window registry (read-only use). */
    Map<String, Set<ActiveWindow<K, W>>> activeWindowsForTest() {
        return activeWindows;
    }

    // ----------------------------------------------------------------
    // WI8: lifecycle event emission (default OFF — every helper is a no-op
    // unless emitWindowEvents was enabled and the tag configured)
    // ----------------------------------------------------------------

    private void emitLifecycleEvent(WindowLifecycleEvent.Type type, K key, W window) {
        if (!emitWindowEvents || windowEventsOutputTag == null) {
            return;
        }
        // WindowContext.output reads window.maxTimestamp() — the context window must
        // point at the event's window BEFORE emitting (same discipline as the
        // late-data side-output path).
        processContext.window = window;
        processContext.output(windowEventsOutputTag,
                new WindowLifecycleEvent(type, key, windowStart(window), windowEnd(window)));
    }

    private void emitLifecycleEventToAllActive(WindowLifecycleEvent.Type type) {
        if (activeWindows == null || activeWindows.isEmpty()) {
            return;
        }
        for (Map.Entry<String, Set<ActiveWindow<K, W>>> entry : activeWindows.entrySet()) {
            for (ActiveWindow<K, W> active : entry.getValue()) {
                emitLifecycleEvent(type, active.key, active.window);
            }
        }
    }

    private static long windowStart(Window window) {
        return window instanceof TimeWindow ? ((TimeWindow) window).getStart() : 0L;
    }

    private static long windowEnd(Window window) {
        return window instanceof TimeWindow ? ((TimeWindow) window).getEnd() : window.maxTimestamp();
    }

    // ----------------------------------------------------------------
    // WI8 R-maxdelay: fallback emission driven by a processing-time timer at
    // window.maxTimestamp() + 1 + maxDelay
    // ----------------------------------------------------------------

    /**
     * The processing-time deadline of the max-delay fallback for the given window:
     * {@code window.maxTimestamp() + 1 + maxDelay} (window end + maxDelay; the +1
     * converts the inclusive maxTimestamp to the exclusive end, mirroring the cleanup
     * timer's {@code maxTimestamp + allowedLateness} offset style). Negative on
     * overflow — the caller then skips registration (mirrors {@link #cleanupTime}).
     */
    private long maxDelayDeadline(W window) {
        long deadline = window.maxTimestamp() + 1 + maxDelay;
        return deadline >= window.maxTimestamp() ? deadline : -1L;
    }

    /**
     * Ensures the window carries a pending maxDelay marker and a processing-time
     * timer at its deadline. Idempotent per window: the timer set deduplicates
     * identical (namespace, timestamp) entries and the marker is only written when
     * absent (per-element calls stay cheap).
     */
    protected void registerMaxDelayTimer(K key, W window) {
        if (maxDelay <= 0) {
            return;
        }
        long deadline = maxDelayDeadline(window);
        if (deadline < 0) {
            return;
        }
        triggerContext.key = key;
        triggerContext.window = window;
        if (!hasPendingMaxDelay(key, window)) {
            markPendingMaxDelay(key, window);
        }
        triggerContext.registerProcessingTimeTimer(deadline);
    }

    protected void deleteMaxDelayTimer(W window) {
        if (maxDelay <= 0) {
            return;
        }
        long deadline = maxDelayDeadline(window);
        if (deadline < 0) {
            return;
        }
        triggerContext.window = window;
        triggerContext.deleteProcessingTimeTimer(deadline);
    }

    private boolean hasPendingMaxDelay(K key, W window) {
        if (pendingMaxDelayState == null || keyedStateBackend == null) {
            return false;
        }
        try {
            IKeyedStateBackend<K> typedBackend = this.<K>getKeyedStateBackend();
            typedBackend.setCurrentKey(key);
            typedBackend.setCurrentNamespace(windowNamespace(window));
            return Boolean.TRUE.equals(pendingMaxDelayState.value());
        } catch (java.io.IOException e) {
            throw new StreamException(ERR_STREAM_STATE_ERROR, e)
                    .param(ARG_DETAIL, "Failed to read the pending maxDelay marker");
        }
    }

    private void markPendingMaxDelay(K key, W window) {
        IKeyedStateBackend<K> typedBackend = this.<K>getKeyedStateBackend();
        try {
            typedBackend.setCurrentKey(key);
            typedBackend.setCurrentNamespace(windowNamespace(window));
            pendingMaxDelayState.update(Boolean.TRUE);
        } catch (java.io.IOException e) {
            throw new StreamException(ERR_STREAM_STATE_ERROR, e)
                    .param(ARG_DETAIL, "Failed to write the pending maxDelay marker");
        }
    }

    private void clearPendingMaxDelay(K key, W window) {
        if (pendingMaxDelayState == null || keyedStateBackend == null) {
            return;
        }
        // ValueState.clear() does not throw — no IO failure path to wrap.
        IKeyedStateBackend<K> typedBackend = this.<K>getKeyedStateBackend();
        typedBackend.setCurrentKey(key);
        typedBackend.setCurrentNamespace(windowNamespace(window));
        pendingMaxDelayState.clear();
    }

    /**
     * Test-and-clear of the pending maxDelay marker.
     *
     * @return {@code true} when the marker was set (this timer IS the maxDelay
     * fallback for the window); the marker is cleared as a side effect so the
     * fallback fires exactly once per marking.
     */
    private boolean clearPendingMaxDelayIfMarked(K key, W window) {
        if (!hasPendingMaxDelay(key, window)) {
            return false;
        }
        clearPendingMaxDelay(key, window);
        return true;
    }

    @SuppressWarnings("unchecked")
    private void addWindowElement(K key, W window, IN value, long elementTimestamp) {
        if (newAppendingWindowState != null) {
            IKeyedStateBackend<K> typedBackend = this.getKeyedStateBackend();
            typedBackend.setCurrentKey(key);
            newAppendingWindowState.setCurrentNamespace(window);
            try {
                newAppendingWindowState.add(value);
            } catch (java.io.IOException e) {
                throw new StreamException(ERR_STREAM_STATE_ERROR, e)
                        .param(ARG_DETAIL, "Failed to add element to appending window state");
            }
            return;
        }

        if (newListWindowState != null) {
            IKeyedStateBackend<K> typedBackend = this.getKeyedStateBackend();
            typedBackend.setCurrentKey(key);
            newListWindowState.setCurrentNamespace(window);
            try {
                newListWindowState.add(value);
            } catch (java.io.IOException e) {
                throw new StreamException(ERR_STREAM_STATE_ERROR, e)
                        .param(ARG_DETAIL, "Failed to add element to list window state");
            }
            // The descriptor (internal-backend) path
            // must store element timestamps in lockstep with the list append
            // (index-aligned), otherwise the evictor branch sees
            // null storedTimestamps and stamps every element with the current
            // watermark.
            storeElementTimestamp(key, window, elementTimestamp);
            return;
        }

        IKeyedStateBackend<K> typedBackend = this.getKeyedStateBackend();
        typedBackend.setCurrentKey(key);
        typedBackend.setCurrentNamespace(windowNamespace(window));

        ACC current = windowContentsState.get(WINDOW_VALUE_KEY);
        if (current == null) {
            if (evictor != null) {
                List<IN> list = new ArrayList<>();
                list.add(value);
                setWindowContents(key, window, (ACC) list);
            } else {
                SimpleAccumulator<IN> accumulator = createAccumulatorForWindow();
                if (accumulator != null) {
                    accumulator.add(value);
                    setWindowContents(key, window, (ACC) accumulator);
                } else {
                    try {
                        setWindowContents(key, window, (ACC) value);
                    } catch (ClassCastException e) {
                        throw new StreamException(ERR_STREAM_TYPE_MISMATCH, e)
                                .param(ARG_EXPECTED_TYPE, accClass.getName())
                                .param(ARG_ACTUAL_TYPE, value.getClass().getName());
                    }
                }
            }
            storeElementTimestamp(key, window, elementTimestamp);
            return;
        }

        if (current instanceof SimpleAccumulator) {
            SimpleAccumulator<IN> accumulator = (SimpleAccumulator<IN>) current;
            accumulator.add(value);
            setWindowContents(key, window, (ACC) accumulator);
            storeElementTimestamp(key, window, elementTimestamp);
            return;
        }

        if (current instanceof List) {
            @SuppressWarnings("unchecked")
            List<IN> list = (List<IN>) current;
            list.add(value);
            // The mutated list MUST be written back: with copy-semantics
            // backends (e.g. RocksDBMapState.get returns a deserialized copy)
            // the in-place add above is otherwise lost and only the pane's
            // first record would survive. The memory backend returns a live
            // reference, where the write-back is redundant but harmless.
            setWindowContents(key, window, (ACC) list);
            storeElementTimestamp(key, window, elementTimestamp);
            return;
        }

        if (evictor != null) {
            List<IN> list = new ArrayList<>();
            list.add((IN) current);
            list.add(value);
            setWindowContents(key, window, (ACC) list);
            storeElementTimestamp(key, window, elementTimestamp);
            return;
        }

        try {
            setWindowContents(key, window, (ACC) value);
        } catch (ClassCastException e) {
            throw new StreamException(ERR_STREAM_TYPE_MISMATCH, e)
                    .param(ARG_EXPECTED_TYPE, accClass.getName())
                    .param(ARG_ACTUAL_TYPE, value.getClass().getName());
        }
        storeElementTimestamp(key, window, elementTimestamp);
    }

    /**
     * Creates a new SimpleAccumulator for a window.
     * Returns null if no accumulator factory is available.
     * Subclasses can override to provide custom accumulator creation logic.
     */
    @SuppressWarnings("unchecked")
    protected SimpleAccumulator<IN> createAccumulatorForWindow() {
        return null;
    }

    private void storeElementTimestamp(K key, W window, long timestamp) {
        if (elementTimestampsState == null || evictor == null) {
            return;
        }
        IKeyedStateBackend<K> typedBackend = this.getKeyedStateBackend();
        typedBackend.setCurrentKey(key);
        typedBackend.setCurrentNamespace(windowNamespace(window));
        List<Long> timestamps = elementTimestampsState.get(ELEMENT_TIMESTAMPS_KEY);
        if (timestamps == null) {
            timestamps = new ArrayList<>();
        }
        timestamps.add(timestamp);
        elementTimestampsState.put(ELEMENT_TIMESTAMPS_KEY, timestamps);
    }

    private List<Long> getElementTimestamps(K key, W window) {
        if (elementTimestampsState == null) {
            return null;
        }
        IKeyedStateBackend<K> typedBackend = this.getKeyedStateBackend();
        typedBackend.setCurrentKey(key);
        typedBackend.setCurrentNamespace(windowNamespace(window));
        return elementTimestampsState.get(ELEMENT_TIMESTAMPS_KEY);
    }

    @SuppressWarnings("unchecked")
    private ACC getWindowContents(K key, W window) {
        if (newAppendingWindowState != null) {
            IKeyedStateBackend<K> typedBackend = this.getKeyedStateBackend();
            typedBackend.setCurrentKey(key);
            newAppendingWindowState.setCurrentNamespace(window);
            try {
                ACC acc = newAppendingWindowState.getAccumulator();
                return acc;
            } catch (Exception e) {
                throw new StreamException(ERR_STREAM_STATE_ERROR, e)
                        .param(ARG_DETAIL, "Failed to get window contents from appending state");
            }
        }

        if (newListWindowState != null) {
            IKeyedStateBackend<K> typedBackend = this.getKeyedStateBackend();
            typedBackend.setCurrentKey(key);
            newListWindowState.setCurrentNamespace(window);
            try {
                Iterable<IN> elements = newListWindowState.get();
                return (ACC) elements;
            } catch (java.io.IOException e) {
                throw new StreamException(ERR_STREAM_STATE_ERROR, e)
                        .param(ARG_DETAIL, "Failed to get window contents from list state");
            }
        }

        IKeyedStateBackend<K> typedBackend = this.getKeyedStateBackend();
        typedBackend.setCurrentKey(key);
        typedBackend.setCurrentNamespace(windowNamespace(window));
        return windowContentsState.get(WINDOW_VALUE_KEY);
    }

    /**
     * Pane-tracking entries are registered by the ACTUAL
     * window ({@link #computePaneInfo} is called with the window the user function sees),
     * while window contents/timestamps live under the STATE window namespace (differs
     * after a merging-assigner merge). Both keys are therefore removed explicitly:
     * keying everything by a single window would leave the pane entry (registered by
     * actualWindow, deleted by stateWindow) alive under a merging assigner, leaking
     * into every checkpoint.
     */
    private void clearWindowContents(K key, W actualWindow, W stateWindow) {
        String paneKey = paneKey(key, actualWindow);
        if (paneTracking != null) {
            paneTracking.remove(paneKey);
        }
        // R6 WIN-05 (plan 2326): the element-timestamps side store (evictor paths)
        // shares the window's lifecycle — previously it was only cleared in the
        // MapState fallback branch, so appending/list-state evictor windows leaked
        // their timestamps unboundedly and stale timestamps polluted the evictor's
        //驱逐判定 when the same namespace was reused. Promoted to a common tail.
        clearElementTimestamps(key, stateWindow);

        if (newAppendingWindowState != null) {
            IKeyedStateBackend<K> typedBackend = this.getKeyedStateBackend();
            typedBackend.setCurrentKey(key);
            newAppendingWindowState.setCurrentNamespace(stateWindow);
            newAppendingWindowState.clear();
            return;
        }

        if (newListWindowState != null) {
            IKeyedStateBackend<K> typedBackend = this.getKeyedStateBackend();
            typedBackend.setCurrentKey(key);
            newListWindowState.setCurrentNamespace(stateWindow);
            newListWindowState.clear();
            return;
        }

        IKeyedStateBackend<K> typedBackend = this.getKeyedStateBackend();
        typedBackend.setCurrentKey(key);
        typedBackend.setCurrentNamespace(windowNamespace(stateWindow));
        windowContentsState.remove(WINDOW_VALUE_KEY);
    }

    /**
     * R6 WIN-05 (plan 2326): clears the evictor element-timestamps side store for
     * the given state window. Null-safe: elementTimestampsState exists only when
     * an evictor is configured.
     */
    private void clearElementTimestamps(K key, W stateWindow) {
        if (elementTimestampsState == null) {
            return;
        }
        IKeyedStateBackend<K> typedBackend = this.getKeyedStateBackend();
        typedBackend.setCurrentKey(key);
        typedBackend.setCurrentNamespace(windowNamespace(stateWindow));
        elementTimestampsState.remove(ELEMENT_TIMESTAMPS_KEY);
    }

    /**
     * G-3 (plan 369 Phase 2, Flink {@code clearAllState} alignment): invokes
     * {@link InternalWindowFunction#clear} via {@link #processContext} so per-window user
     * state written through {@code ctx.windowState()} is released whenever the window is
     * discarded (trigger purge, cleanup time, merge retirement).
     *
     * <p>{@code processContext.window} is only assigned on the emit path, so every caller
     * must go through this helper to re-point the context at the window being cleared.
     */
    private void clearUserWindowState(W window) throws Exception {
        if (processContext == null) {
            return;
        }
        processContext.window = window;
        processContext.clear();
    }

    private void setWindowContents(K key, W window, ACC value) {
        IKeyedStateBackend<K> typedBackend = this.getKeyedStateBackend();
        typedBackend.setCurrentKey(key);

        if (newAppendingWindowState != null) {
            newAppendingWindowState.setCurrentNamespace(window);
            try {
                newAppendingWindowState.add((IN) value);
            } catch (java.io.IOException e) {
                throw new StreamException(ERR_STREAM_STATE_ERROR, e)
                        .param(ARG_DETAIL, "Failed to set window contents in appending state");
            }
            return;
        }

        if (newListWindowState != null) {
            newListWindowState.setCurrentNamespace(window);
            try {
                newListWindowState.add((IN) value);
            } catch (java.io.IOException e) {
                throw new StreamException(ERR_STREAM_STATE_ERROR, e)
                        .param(ARG_DETAIL, "Failed to set window contents in list state");
            }
            return;
        }

        typedBackend.setCurrentNamespace(windowNamespace(window));
        windowContentsState.put(WINDOW_VALUE_KEY, value);
    }

    @SuppressWarnings("unchecked")
    private void mergeWindowContents(K key, W targetWindow, Collection<W> sourceWindows) throws Exception {
        if (sourceWindows == null || sourceWindows.isEmpty()) {
            return;
        }

        // R6 WIN-05 (plan 2326): merge the evictor element-timestamps side store —
        // source windows' timestamps concatenate onto the target (in source order,
        // matching element order below) and the source entries are cleared. Before
        // this, merged-away windows left their timestamps orphaned (unbounded
        // growth) and the target's evictor judged freshness from a partial list.
        if (elementTimestampsState != null) {
            IKeyedStateBackend<K> typedBackend = this.getKeyedStateBackend();
            typedBackend.setCurrentKey(key);
            typedBackend.setCurrentNamespace(windowNamespace(targetWindow));
            List<Long> mergedTimestamps = new ArrayList<>();
            try {
                Iterable<Long> existing = elementTimestampsState.get(ELEMENT_TIMESTAMPS_KEY);
                if (existing != null) {
                    existing.forEach(mergedTimestamps::add);
                }
            } catch (Exception e) {
                throw new StreamException(ERR_STREAM_STATE_ERROR, e)
                        .param(ARG_DETAIL, "Failed to read target element timestamps during merge");
            }
            for (W sourceWindow : sourceWindows) {
                if (sourceWindow == null || sourceWindow.equals(targetWindow)) {
                    continue;
                }
                typedBackend.setCurrentNamespace(windowNamespace(sourceWindow));
                try {
                    Iterable<Long> sourceTimestamps = elementTimestampsState.get(ELEMENT_TIMESTAMPS_KEY);
                    if (sourceTimestamps != null) {
                        sourceTimestamps.forEach(mergedTimestamps::add);
                    }
                } catch (Exception e) {
                    throw new StreamException(ERR_STREAM_STATE_ERROR, e)
                            .param(ARG_DETAIL, "Failed to read source element timestamps during merge");
                }
                elementTimestampsState.remove(ELEMENT_TIMESTAMPS_KEY);
            }
            typedBackend.setCurrentNamespace(windowNamespace(targetWindow));
            elementTimestampsState.put(ELEMENT_TIMESTAMPS_KEY, mergedTimestamps);
        }

        if (newAppendingWindowState != null && mergeFunction != null) {
            IKeyedStateBackend<K> typedBackend = this.getKeyedStateBackend();
            typedBackend.setCurrentKey(key);

            newAppendingWindowState.setCurrentNamespace(targetWindow);
            ACC targetValue;
            try {
                targetValue = newAppendingWindowState.getAccumulator();
            } catch (Exception e) {
                throw new StreamException(ERR_STREAM_STATE_ERROR, e)
                        .param(ARG_DETAIL, "Failed to get target accumulator during merge");
            }

            for (W sourceWindow : sourceWindows) {
                if (sourceWindow == null || sourceWindow.equals(targetWindow)) {
                    continue;
                }

                newAppendingWindowState.setCurrentNamespace(sourceWindow);
                ACC sourceValue;
                try {
                    sourceValue = newAppendingWindowState.getAccumulator();
                } catch (Exception e) {
                    throw new StreamException(ERR_STREAM_STATE_ERROR, e)
                            .param(ARG_DETAIL, "Failed to get source accumulator during merge");
                }

                if (sourceValue == null) {
                    continue;
                }

                if (targetValue == null) {
                    targetValue = sourceValue;
                } else {
                    targetValue = mergeFunction.apply(targetValue, sourceValue);
                }

                newAppendingWindowState.setCurrentNamespace(sourceWindow);
                newAppendingWindowState.clear();
                // G-3: the retired source window's user state dies with the merge.
                clearUserWindowState(sourceWindow);
            }

            if (targetValue != null) {
                newAppendingWindowState.setCurrentNamespace(targetWindow);
                try {
                    newAppendingWindowState.setAccumulator(targetValue);
                } catch (Exception e) {
                    throw new StreamException(ERR_STREAM_STATE_ERROR, e)
                            .param(ARG_DETAIL, "Failed to set merged accumulator");
                }
            }
            return;
        }

        if (newListWindowState != null) {
            IKeyedStateBackend<K> typedBackend = this.getKeyedStateBackend();
            typedBackend.setCurrentKey(key);

            newListWindowState.setCurrentNamespace(targetWindow);
            List<IN> targetElements = new ArrayList<>();
            try {
                Iterable<IN> existing = newListWindowState.get();
                if (existing != null) {
                    for (IN e : existing) {
                        targetElements.add(e);
                    }
                }
            } catch (java.io.IOException e) {
                throw new StreamException(ERR_STREAM_STATE_ERROR, e)
                        .param(ARG_DETAIL, "Failed to get target list during merge");
            }

            for (W sourceWindow : sourceWindows) {
                if (sourceWindow == null || sourceWindow.equals(targetWindow)) {
                    continue;
                }

                newListWindowState.setCurrentNamespace(sourceWindow);
                try {
                    Iterable<IN> sourceElements = newListWindowState.get();
                    if (sourceElements != null) {
                        for (IN e : sourceElements) {
                            targetElements.add(e);
                        }
                    }
                } catch (java.io.IOException e) {
                    throw new StreamException(ERR_STREAM_STATE_ERROR, e)
                            .param(ARG_DETAIL, "Failed to get source list during merge");
                }

                newListWindowState.clear();
                // G-3: the retired source window's user state dies with the merge.
                clearUserWindowState(sourceWindow);
            }

            newListWindowState.setCurrentNamespace(targetWindow);
            try {
                newListWindowState.update(targetElements);
            } catch (java.io.IOException e) {
                throw new StreamException(ERR_STREAM_STATE_ERROR, e)
                        .param(ARG_DETAIL, "Failed to update target list during merge");
            }
            return;
        }

        ACC targetValue = getWindowContents(key, targetWindow);
        for (W sourceWindow : sourceWindows) {
            if (sourceWindow == null || sourceWindow.equals(targetWindow)) {
                continue;
            }

            ACC sourceValue = getWindowContents(key, sourceWindow);
            if (sourceValue == null) {
                continue;
            }

            if (targetValue == null) {
                targetValue = sourceValue;
            } else if (targetValue instanceof SimpleAccumulator) {
                SimpleAccumulator<ACC> accumulator = (SimpleAccumulator<ACC>) targetValue;
                if (sourceValue instanceof SimpleAccumulator) {
                    accumulator.merge((SimpleAccumulator<ACC>) sourceValue);
                } else {
                    throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL,
                            "Cannot merge non-accumulator value into accumulator target. " +
                            "targetType=" + targetValue.getClass().getName() +
                            ", sourceType=" + sourceValue.getClass().getName());
                }
                targetValue = (ACC) accumulator;
            } else {
                throw new StreamException(ERR_STREAM_WINDOW_NON_ACCUMULATOR_MERGE_CONFLICT)
                        .param(ARG_DETAIL,
                                "Cannot merge multiple non-accumulator values. targetType="
                                + targetValue.getClass().getName());
            }

            clearWindowContents(key, sourceWindow, sourceWindow);
            // G-3 (merge-clear path): the retired source window's user state dies
            // with the merge — the fallback (MapState) clear above only removes the
            // window CONTENTS, never the ctx.windowState() namespaces.
            clearUserWindowState(sourceWindow);
        }

        if (targetValue != null) {
            setWindowContents(key, targetWindow, targetValue);
        }
    }

    /**
     * Single-slot memo for {@link #windowNamespace(W)} (plan 2279 Q3/F4): consecutive
     * state operations target the same window, so the namespace string is rebuilt
     * once per window switch instead of once per state operation. Task-thread
     * confined; {@code W} is compared by value ({@code TimeWindow} equals on
     * start/end), so a stale entry can never yield a wrong namespace.
     */
    private W lastNamespacedWindow;
    private String lastNamespacedValue;

    private String windowNamespace(W window) {
        if (window == null) {
            return "_null_window_";
        }
        if (lastNamespacedValue != null && window.equals(lastNamespacedWindow)) {
            return lastNamespacedValue;
        }
        String namespace = computeWindowNamespace(window);
        lastNamespacedWindow = window;
        lastNamespacedValue = namespace;
        return namespace;
    }

    private String computeWindowNamespace(W window) {
        if (window instanceof TimeWindow) {
            TimeWindow tw = (TimeWindow) window;
            return "TW:" + tw.getStart() + "," + tw.getEnd();
        }
        return window.getClass().getName() + "#" + window.toString();
    }

    /**
     * A utility class for handling {@code ProcessWindowFunction} invocations. This can be reused by
     * setting the {@code key} and {@code window} fields. No internal state must be kept in the
     * {@code WindowContext}.
     */
    public class WindowContext implements InternalWindowFunction.InternalWindowContext {
        protected W window;
        protected PaneInfo currentPaneInfo;

        public WindowContext(W window) {
            this.window = window;
        }

        @Override
        public String toString() {
            return "WindowContext{Window = " + window.toString() + "}";
        }

        public void clear() throws Exception {
            userFunction.clear(window, this);
        }

        @Override
        public long currentProcessingTime() {
            return internalTimerService.currentProcessingTime();
        }

        @Override
        public long currentWatermark() {
            return internalTimerService.currentWatermark();
        }

        @Override
        public KeyedStateStore windowState() {
            IKeyedStateBackend<K> backend = WindowOperator.this.getKeyedStateBackend();
            if (backend == null) {
                return null;
            }
            return new PerWindowKeyedStateStore<>(backend, windowNamespace(window));
        }

        @Override
        public KeyedStateStore globalState() {
            IKeyedStateBackend<K> backend = WindowOperator.this.getKeyedStateBackend();
            if (backend == null) {
                return null;
            }
            return new GlobalKeyedStateStore<>(backend);
        }

        @Override
        public <X> void output(OutputTag<X> outputTag, X value) {
            if (outputTag == null) {
                throw new StreamException(ERR_STREAM_NULL_ARG).param(ARG_ARG_NAME, "outputTag");
            }
            output.collect(outputTag, new StreamRecord<>(value, window.maxTimestamp()));
        }

        @Override
        public PaneInfo getPaneInfo() {
            return currentPaneInfo;
        }
    }

    /**
     * {@code Context} is a utility for handling {@code Trigger} invocations. It can be reused by
     * setting the {@code key} and {@code window} fields. No internal state must be kept in the
     * {@code Context}
     */
    public class Context implements Trigger.OnMergeContext {
        protected K key;
        protected W window;

        protected Collection<W> mergedWindows;

        public Context(K key, W window) {
            this.key = key;
            this.window = window;
        }

        public long getCurrentWatermark() {
            return internalTimerService.currentWatermark();
        }

        @Override
        public long getCurrentProcessingTime() {
            return internalTimerService.currentProcessingTime();
        }

        @Override
        public void registerProcessingTimeTimer(long time) {
            internalTimerService.registerProcessingTimeTimer(window, time);
        }

        @Override
        public void registerEventTimeTimer(long time) {
            internalTimerService.registerEventTimeTimer(window, time);
        }

        @Override
        public void deleteProcessingTimeTimer(long time) {
            internalTimerService.deleteProcessingTimeTimer(window, time);
        }

        @Override
        public void deleteEventTimeTimer(long time) {
            internalTimerService.deleteEventTimeTimer(window, time);
        }

        public TriggerResult onElement(StreamRecord<IN> element) throws Exception {
            return trigger.onElement(element.getValue(), element.getTimestamp(), window, this);
        }

        public TriggerResult onProcessingTime(long time) throws Exception {
            return trigger.onProcessingTime(time, window, this);
        }

        public TriggerResult onEventTime(long time) throws Exception {
            return trigger.onEventTime(time, window, this);
        }

        public void onMerge(Collection<W> mergedWindows) throws Exception {
            this.mergedWindows = mergedWindows;
            trigger.onMerge(window, this);
        }

        public void clear() throws Exception {
            trigger.clear(window, this);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> SimpleAccumulator<T> getSimpleAccumulator(StateDescriptor<T> descriptor) {
            Map<String, SimpleAccumulator<?>> accums = triggerAccumulators;
            if (accums == null) {
                throw new StreamException(ERR_STREAM_INVALID_STATE)
                        .param(ARG_DETAIL, "triggerAccumulators already cleared (operator closed)");
            }

            String stateKey = "trigger_" + key + STATE_KEY_SEPARATOR + window + STATE_KEY_SEPARATOR + descriptor.getName();

            SimpleAccumulator<T> existing = (SimpleAccumulator<T>) accums.get(stateKey);
            if (existing != null) {
                return existing;
            }

            // Create new accumulator from ReducingStateDescriptor if applicable
            if (descriptor instanceof ReducingStateDescriptor) {
                ReducingStateDescriptor<T> rsd = (ReducingStateDescriptor<T>) descriptor;
                try {
                    SimpleAccumulator<T> acc = rsd.getAccumulatorType().getDeclaredConstructor().newInstance();
                    accums.put(stateKey, acc);
                    indexTriggerAccumulator(stateKey);
                    return acc;
                } catch (Exception e) {
                    throw new StreamException(ERR_STREAM_WINDOW_TRIGGER_STATE_ACCUMULATOR_FAILED, e)
                            .param(ARG_DESCRIPTOR_NAME, "trigger-state");
                }
            }
            throw new StreamException(ERR_STREAM_UNSUPPORTED)
                    .param(ARG_OPERATION, "getSimpleAccumulator for descriptor: " + descriptor.getName());
        }

        @Override
        public String toString() {
            return "Context{" + "key=" + key + ", window=" + window + '}';
        }
    }

    // ------------------------------------------------------------------------
    // Getters for testing
    // ------------------------------------------------------------------------

    public KeySelector<IN, K> getKeySelector() {
        return keySelector;
    }

    public WindowAssigner<? super IN, W> getWindowAssigner() {
        return windowAssigner;
    }

    /**
     * Test accessor for the pane-tracking map. The returned
     * map is the live instance — assertions should only read it.
     */
    Map<String, PaneTrackingInfo> paneTrackingForTest() {
        return paneTracking;
    }

    /**
     * Test accessor for the descriptor-path list
     * window state (boundedness / eviction write-back assertions).
     */
    InternalListState<K, W, IN> newListWindowStateForTest() {
        return newListWindowState;
    }

    /**
     * Test accessor for the element-timestamps side store.
     */
    MapState<String, List<Long>> elementTimestampsStateForTest() {
        return elementTimestampsState;
    }

    /** WI8 test accessors: configuration transparency across per-subtask setup. */
    long maxDelayForTest() {
        return maxDelay;
    }

    boolean emitWindowEventsForTest() {
        return emitWindowEvents;
    }

    OutputTag<WindowLifecycleEvent> windowEventsOutputTagForTest() {
        return windowEventsOutputTag;
    }
}

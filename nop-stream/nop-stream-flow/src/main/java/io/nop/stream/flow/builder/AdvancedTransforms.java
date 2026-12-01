/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://github.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.flow.builder;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ACTUAL_STREAM_TYPE;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ARG_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ATTR_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ATTR_VALUE;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ELEMENT;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_EXPECTED_STREAM_TYPE;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_REF_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_REF_TYPE;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_NOT_IMPLEMENTED;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_REF_UNKNOWN;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_REQUIRED_ATTR;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_REQUIRED_BODY;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_UPSTREAM_NULL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_UPSTREAM_NOT_STREAM;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_UPSTREAM_TYPE;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_WINDOW_ATTR_UNSUPPORTED;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.nop.stream.cep.CEP;
import io.nop.stream.cep.PatternStream;
import io.nop.stream.cep.functions.PatternProcessFunction;
import io.nop.stream.cep.model.CepPatternModel;
import io.nop.stream.cep.model.builder.CepPatternBuilder;
import io.nop.stream.cep.pattern.Pattern;
import io.nop.stream.core.common.functions.AggregateFunction;
import io.nop.stream.core.common.functions.KeyedProcessFunction;
import io.nop.stream.core.common.functions.ProcessFunction;
import io.nop.stream.core.common.functions.ReduceFunction;
import io.nop.stream.core.common.eventtime.TimestampAssigner;
import io.nop.stream.core.common.eventtime.TimestampAssignerSupplier;
import io.nop.stream.core.common.eventtime.WatermarkGenerator;
import io.nop.stream.core.common.eventtime.WatermarkGeneratorSupplier;
import io.nop.stream.core.common.eventtime.WatermarkOutput;
import io.nop.stream.core.common.eventtime.WatermarkStrategy;
import io.nop.stream.core.common.typeinfo.TypeInformation;
import io.nop.stream.core.common.typeinfo.UnknownTypeInformation;
import io.nop.stream.core.model.JoinSideRecord;
import io.nop.stream.core.datastream.DataStream;
import io.nop.stream.core.datastream.KeyedStream;
import io.nop.stream.core.datastream.SingleOutputStreamOperator;
import io.nop.stream.core.datastream.WindowedStream;
import io.nop.stream.core.environment.StreamExecutionEnvironment;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.operators.OneInputStreamOperator;
import io.nop.stream.core.operators.join.EquiJoinOperator;
import io.nop.stream.core.util.Collector;
import io.nop.stream.core.util.OutputTag;
import io.nop.stream.core.windowing.AccumulationMode;
import io.nop.stream.core.windowing.StreamEmitMode;
import io.nop.stream.core.windowing.triggers.EmitUpdateTrigger;
import io.nop.stream.core.windowing.assigners.WindowAssigner;
import io.nop.stream.flow.builder.functions.JoinSideKeySelector;
import io.nop.stream.flow.builder.functions.JoinSideTagFunction;
import io.nop.stream.flow.builder.functions.XplReduceFunction;
import io.nop.stream.flow.model.StreamAggregateModel;
import io.nop.stream.flow.model.StreamCepModel;
import io.nop.stream.flow.model.StreamJoinModel;
import io.nop.stream.flow.model.StreamJoinSpecModel;
import io.nop.stream.flow.model.StreamCustomModel;
import io.nop.stream.flow.model.StreamProcessModel;
import io.nop.stream.flow.model.StreamReduceModel;
import io.nop.stream.flow.model.StreamSideOutputModel;
import io.nop.stream.flow.model.StreamTimestampsAndWatermarksModel;
import io.nop.stream.flow.model.StreamTransformModel;
import io.nop.stream.flow.model.StreamAggregatorModel;
import io.nop.stream.flow.model.StreamUnionModel;
import io.nop.stream.flow.spi.IAggregatorFunctionResolver;
import io.nop.stream.flow.model.StreamWindowModel;
import io.nop.stream.flow.model.WindowingStrategyModel;

/**
 * Implements the advanced transform translations declared in {@code stream.xdef} that
 * {@link StreamModelDslBuilder} does not handle inline.
 *
 * <p>Every branch is either a real DataStream-API call or fails fast with a
 * {@link StreamException} carrying an {@code ERR_STREAM_*} code — no silent no-ops. The
 * {@code <union>} transform (WI6) builds a real multi-input merge over the declared
 * edges. {@code <sideOutput>} (WI8 Phase 2, plan 2332) builds a pass-through tap vertex
 * that copies condition-matching records into the declared tag channel; the tag
 * channel's graph-level consumer is the target of the declared
 * {@code <edge ... outputTag>} edge.
 *
 * <p>P1-XDSL-6 (updated WI38/D10): the window strategy {@code accumulationMode}
 * declaration is released — consumed by buildWindow and passed to the operator
 * (D10 2026-10-08 revision; {@code ACCUMULATING_AND_RETRACTING} stays rejected as
 * spec-only). {@code triggerId} (strategy- and node-level, node overrides strategy)
 * was released by WI5 (plan 2351): consumed by buildWindow via the trigger catalog
 * (bean name first, then the catalog grammar; the emit=UPDATE declaration is
 * mutually exclusive with an explicit trigger). allowedLateness was released by
 * D9: consumed by buildWindow and passed to the operator. maxDelay was released by WI8
 * (plan 2332): consumed by buildWindow and passed to the operator (event-time assigners
 * only — the operator constructor rejects the processing-time combination).
 */
final class AdvancedTransforms {

    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(AdvancedTransforms.class);

    private static final long XDEF_DEFAULT_ALLOWED_LATENESS = 0L;

    private AdvancedTransforms() {
    }

    static Object build(StreamModelDslBuilder owner, StreamExecutionEnvironment env,
                        StreamTransformModel t, Set<String> upstreamIds,
                        Map<String, Object> streamRegistry) {
        if (t instanceof StreamWindowModel) {
            return buildWindow(owner, t, upstreamIds, streamRegistry, (StreamWindowModel) t);
        }
        if (t instanceof StreamAggregateModel) {
            return buildAggregate(owner, t, upstreamIds, streamRegistry, (StreamAggregateModel) t);
        }
        if (t instanceof StreamJoinModel) {
            return buildJoin(owner, t, upstreamIds, streamRegistry, (StreamJoinModel) t);
        }
        if (t instanceof StreamReduceModel) {
            return buildReduce(owner, t, upstreamIds, streamRegistry, (StreamReduceModel) t);
        }
        if (t instanceof StreamProcessModel) {
            return buildProcess(owner, t, upstreamIds, streamRegistry, (StreamProcessModel) t);
        }
        if (t instanceof StreamUnionModel) {
            return buildUnion(owner, t, upstreamIds, streamRegistry);
        }
        if (t instanceof StreamCustomModel) {
            return buildCustom(owner, t, upstreamIds, streamRegistry, (StreamCustomModel) t);
        }
        if (t instanceof StreamCepModel) {
            return buildCep(owner, t, upstreamIds, streamRegistry, (StreamCepModel) t);
        }
        if (t instanceof StreamSideOutputModel) {
            return buildSideOutput(owner, t, upstreamIds, streamRegistry, (StreamSideOutputModel) t);
        }
        if (t instanceof StreamTimestampsAndWatermarksModel) {
            return buildTimestampsAndWatermarks(owner, t, upstreamIds, streamRegistry,
                    (StreamTimestampsAndWatermarksModel) t);
        }
        throw new StreamException(ERR_STREAM_NOT_IMPLEMENTED)
                .param(ARG_DETAIL, "unknown transform type " + t.getClass().getName())
                .loc(t.getLocation());
    }

    // ----------------------------------------------------------------
    // window / aggregate / reduce
    // ----------------------------------------------------------------

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <T, K> WindowedStream<?, ?, ?> buildWindow(StreamModelDslBuilder owner,
                                                               StreamTransformModel t,
                                                               Set<String> upstreamIds,
                                                               Map<String, Object> streamRegistry,
                                                               StreamWindowModel m) {
        Object in = requireSingleInput(upstreamIds, streamRegistry, owner, t);
        if (!(in instanceof KeyedStream)) {
            throw new StreamException(ERR_STREAM_UPSTREAM_TYPE)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_EXPECTED_STREAM_TYPE, "KeyedStream")
                    .param(ARG_ACTUAL_STREAM_TYPE, in == null ? "null" : in.getClass().getName())
                    .loc(t.getLocation());
        }
        if (m.getStrategyRef() == null) {
            throw new StreamException(ERR_STREAM_REQUIRED_ATTR)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_ATTR_NAME, "strategyRef")
                    .loc(t.getLocation());
        }
        // Item 29: <window> is a virtual build point — it wraps the upstream
        // KeyedStream and produces NO vertex of its own (the window function
        // operator belongs to the following <aggregate>/<reduce>/<process> element,
        // which declares its own parallelism). A parallelism declaration here has
        // no consumer and would silently retarget the upstream keyBy vertex if
        // applied — fail fast instead (same policy as the FL-1 declarations).
        if (t.getParallelism() != null && t.getParallelism() > 0) {
            throw new StreamException(ERR_STREAM_NOT_IMPLEMENTED)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_ATTR_NAME, "parallelism")
                    .param(ARG_DETAIL, "<window> is a virtual element with no execution vertex; "
                            + "declare parallelism on the <aggregate>/<reduce>/<process> "
                            + "element that owns the window operator instead")
                    .loc(t.getLocation());
        }
        WindowingStrategyModel strategy = owner.model().getStrategy(m.getStrategyRef());
        if (strategy == null) {
            throw new StreamException(ERR_STREAM_REF_UNKNOWN)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_REF_TYPE, "<windowingStrategies>/<strategy>")
                    .param(ARG_REF_NAME, m.getStrategyRef())
                    .loc(t.getLocation());
        }
        failFastOnUnsupportedWindowStrategy(t, strategy);
        failFastOnUnsupportedWindowNodeAttrs(t, m);
        WindowAssigner assigner = (WindowAssigner) resolveWindowAssigner(owner, t, strategy);
        KeyedStream keyed = (KeyedStream<T, K>) in;
        io.nop.stream.core.datastream.WindowedStreamImpl<?, ?, ?> windowed =
                (io.nop.stream.core.datastream.WindowedStreamImpl<?, ?, ?>) keyed.window(assigner);
        // WI10/D9: consume the merged allowedLateness (node-level explicit Long
        // overrides strategy-level long; null node means strategy value applies).
        long lateness = m.getAllowedLateness() != null
                ? m.getAllowedLateness()
                : strategy.getAllowedLateness();
        if (lateness > 0) {
            windowed.allowedLateness(lateness);
        }
        // WI10 (plan 2356): consume the declared late-data side-output tag. The
        // structural pairing checks (non-blank, unique, exactly-one host and
        // consumer edge) already ran in validateSideOutputDeclarations; here we
        // only wire the tag into the windowed stream so the window operator
        // routes skipped late records (ts + allowedLateness <= watermark) onto
        // the tag channel instead of counting them as dropped.
        if (m.getLateData() != null) {
            windowed.sideOutputLateData(
                    new OutputTag(m.getLateData(), UnknownTypeInformation.INSTANCE));
        }
        // WI8 (plan 2332): consume the strategy-level maxDelay fallback (null/0 =
        // disabled). Flows through the WindowedStream API into the window operator;
        // the operator constructor rejects a processing-time assigner combined with
        // maxDelay > 0 (typed build-time failure — no silent skip).
        Long maxDelay = strategy.getMaxDelay();
        if (maxDelay != null && maxDelay > 0) {
            windowed.maxDelay(maxDelay);
        }
        // WI38 (plan 03, FU-8 fix / D10 release): consume the strategy-level
        // accumulationMode so the declared value reaches the window operator
        // (previously the declaration never left this builder — every model-built
        // window ran the operator default ACCUMULATING). Null (programmatically
        // built strategy without the xdef default injected) normalizes to
        // DISCARDING so the declaration default does not depend on parser behavior.
        AccumulationMode mode = strategy.getAccumulationMode() != null
                ? strategy.getAccumulationMode()
                : AccumulationMode.DISCARDING;
        windowed.accumulationMode(mode);
        // WI37 (D11 release): consume the two-tier emit declaration. UPDATE fires the
        // window on every element and unconditionally forces ACCUMULATING (the xdef
        // default back-fill makes an explicit DISCARDING indistinguishable from the
        // omitted declaration, so "update" overrides the accumulation mode rather than
        // conflicting with it); CLOSE keeps the legacy default trigger and the declared
        // accumulation mode.
        // WI5 (plan 2351) + WI8 (plan 2354): the trigger slot ownership contract.
        // Three faces own the SAME slot — an explicit triggerId (either level), an
        // explicit emit=UPDATE (EmitUpdateTrigger), and an explicit
        // earlyResultsPeriod (either level, ContinuousEventTimeTrigger). Any two of
        // the three on the same window conflict, checked BEFORE any resolution so the
        // error precedence is stable and no throwaway trigger is built. evictorId is
        // orthogonal (fire-path pane pruning, not a trigger).
        String nodeTriggerId = m.getTriggerId();
        String strategyTriggerId = strategy.getTriggerId();
        String nodeEarly = m.getEarlyResultsPeriod();
        String strategyEarly = strategy.getEarlyResultsPeriod();
        // count FACES, not declarations: the node level overrides the strategy level
        // within one face (allowedLateness/triggerId precedent), so both levels of a
        // single face co-ex legally.
        int triggerSlotFaces = 0;
        if (nodeTriggerId != null || strategyTriggerId != null) triggerSlotFaces++;
        if (strategy.getEmit() == StreamEmitMode.UPDATE) triggerSlotFaces++;
        if (nodeEarly != null || strategyEarly != null) triggerSlotFaces++;
        if (triggerSlotFaces > 1) {
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_ARG_NAME, "triggerId")
                    .param(ARG_DETAIL, "the window trigger slot is owned by ONE of: triggerId, "
                            + "emit=\"UPDATE\", earlyResultsPeriod — found " + triggerSlotFaces
                            + " competing declarations (triggerId=[" + strategyTriggerId + "/" + nodeTriggerId
                            + "], emit=" + strategy.getEmit() + ", earlyResultsPeriod=["
                            + strategyEarly + "/" + nodeEarly + "])")
                    .loc(t.getLocation());
        }
        String nodeEvictorId = m.getEvictorId();
        String strategyEvictorId = strategy.getEvictorId();
        String evictorId = nodeEvictorId != null ? nodeEvictorId : strategyEvictorId;
        if (evictorId != null) {
            // WI5/WI6: the two declaration faces are orthogonal — the trigger owns
            // WHEN the window fires, the evictor prunes the fired pane copy on the
            // fire path (emit=UPDATE only owns the trigger slot, so it co-exists
            // with an explicit evictor). This comment closes the WI5 deferred
            // trigger×evictor matrix slot.
            io.nop.stream.core.windowing.evictors.Evictor<?, ?> evictor =
                    resolveEvictor(owner, t, evictorId);
            windowed.evictor((io.nop.stream.core.windowing.evictors.Evictor) evictor);
        }
        String triggerId = nodeTriggerId != null ? nodeTriggerId : strategyTriggerId;
        if (triggerId != null) {
            io.nop.stream.core.windowing.triggers.Trigger<?, ?> trigger =
                    resolveTrigger(owner, t, triggerId, 0);
            WindowAssigner<?, ?> declaredAssigner =
                    (WindowAssigner<?, ?>) windowed.getWindowAssigner();
            if (declaredAssigner instanceof io.nop.stream.core.windowing.assigners.MergingWindowAssigner
                    && !trigger.canMerge()) {
                throw new StreamException(ERR_STREAM_INVALID_ARG)
                        .param(ARG_ARG_NAME, "triggerId")
                        .param(ARG_DETAIL, "trigger '" + triggerId + "' cannot merge (canMerge=false) and is "
                                + "not usable on a merging window assigner ("
                                + declaredAssigner.getClass().getSimpleName()
                                + ") — the runtime onMerge contract would reject it")
                        .loc(t.getLocation());
            }
            windowed.trigger((io.nop.stream.core.windowing.triggers.Trigger) trigger);
        }
        // WI8 (plan 2354): earlyResultsPeriod — periodic pre-window-end fires on the
        // event-time axis (the processing-time axis stays with the triggerId catalog's
        // continuous-processing-time:<dur>). The mutual-exclusion block above
        // guarantees this is the only trigger-slot face present.
        String earlyPeriod = nodeEarly != null ? nodeEarly : strategyEarly;
        if (earlyPeriod != null) {
            long periodMillis = parseDurationMillis(earlyPeriod);
            io.nop.stream.core.windowing.triggers.Trigger<?, ?> earlyTrigger =
                    io.nop.stream.core.windowing.triggers.ContinuousEventTimeTrigger.of(
                            java.time.Duration.ofMillis(periodMillis));
            // same canMerge-merging guard as the triggerId face (CETT canMerge=true —
            // always passes; unified path)
            WindowAssigner<?, ?> declaredAssigner =
                    (WindowAssigner<?, ?>) windowed.getWindowAssigner();
            if (declaredAssigner instanceof io.nop.stream.core.windowing.assigners.MergingWindowAssigner
                    && !earlyTrigger.canMerge()) {
                throw new StreamException(ERR_STREAM_INVALID_ARG)
                        .param(ARG_ARG_NAME, "earlyResultsPeriod")
                        .param(ARG_DETAIL, "early-results trigger cannot merge and is not usable "
                                + "on a merging window assigner ("
                                + declaredAssigner.getClass().getSimpleName() + ")")
                        .loc(t.getLocation());
            }
            windowed.trigger((io.nop.stream.core.windowing.triggers.Trigger) earlyTrigger);
        }
        if (strategy.getEmit() == StreamEmitMode.UPDATE) {
            windowed.trigger(new EmitUpdateTrigger<>());
            windowed.accumulationMode(AccumulationMode.ACCUMULATING);
        }
        return windowed;
    }

    /**
     * WI5 (plan 2351): the trigger declaration catalog. Resolution order mirrors the
     * windowFnId face: a bean name carrying a {@link Trigger} instance wins, then the
     * catalog grammar, then {@code ERR_STREAM_REF_UNKNOWN} — never a silent default.
     *
     * <p>Catalog grammar (duration forms reuse {@link #parseDurationMillis}):
     * <ul>
     *   <li>{@code event-time} / {@code processing-time} — the default-family
     *       assigner-aligned triggers</li>
     *   <li>{@code count:N} — N-th element (no watermark needed; canMerge=false)</li>
     *   <li>{@code continuous-event-time:<dur>} / {@code continuous-processing-time:<dur>}
     *       — interval triggers, fire capped at window end (canMerge=true)</li>
     *   <li>{@code purging:<inner>} — upgrades the nested trigger's FIRE to
     *       FIRE_AND_PURGE (canMerge delegates to the nested trigger)</li>
     *   <li>{@code processing-timeout:<inner>:<dur>} — arms a processing-time timeout
     *       around the nested trigger (no canMerge override — unusable on merging
     *       assigners)</li>
     * </ul>
     * DeltaTrigger and any custom trigger are consumed as beans (the delta form needs
     * a {@code DeltaFunction} bean, so no catalog syntax). The emit=UPDATE slot is
     * owned by EmitUpdateTrigger and mutually exclusive with this surface.
     */
    private static io.nop.stream.core.windowing.triggers.Trigger<?, ?> resolveTrigger(
            StreamModelDslBuilder owner, StreamTransformModel t, String triggerId, int depth) {
        if (depth > 4) {
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_ARG_NAME, "triggerId")
                    .param(ARG_DETAIL, "trigger nesting deeper than 4 levels: " + triggerId)
                    .loc(t.getLocation());
        }
        if (owner.beanResolver().contains(triggerId)) {
            return owner.resolveBean(t, triggerId, io.nop.stream.core.windowing.triggers.Trigger.class);
        }
        switch (triggerId) {
            case "event-time":
                return io.nop.stream.core.windowing.triggers.EventTimeTrigger.create();
            case "processing-time":
                return io.nop.stream.core.windowing.triggers.ProcessingTimeTrigger.create();
            default:
                break;
        }
        if (triggerId.startsWith("count:")) {
            long maxCount = parseCount(t, triggerId.substring("count:".length()), triggerId);
            return io.nop.stream.core.windowing.triggers.CountTrigger.of(maxCount);
        }
        if (triggerId.startsWith("continuous-event-time:")) {
            long millis = parseDurationMillis(triggerId.substring("continuous-event-time:".length()));
            return io.nop.stream.core.windowing.triggers.ContinuousEventTimeTrigger.of(
                    java.time.Duration.ofMillis(millis));
        }
        if (triggerId.startsWith("continuous-processing-time:")) {
            long millis = parseDurationMillis(triggerId.substring("continuous-processing-time:".length()));
            return io.nop.stream.core.windowing.triggers.ContinuousProcessingTimeTrigger.of(
                    java.time.Duration.ofMillis(millis));
        }
        if (triggerId.startsWith("purging:")) {
            io.nop.stream.core.windowing.triggers.Trigger<?, ?> nested =
                    resolveTrigger(owner, t, triggerId.substring("purging:".length()), depth + 1);
            return io.nop.stream.core.windowing.triggers.PurgingTrigger.of(nested);
        }
        if (triggerId.startsWith("processing-timeout:")) {
            String rest = triggerId.substring("processing-timeout:".length());
            int lastColon = rest.lastIndexOf(':');
            if (lastColon <= 0) {
                throw new StreamException(ERR_STREAM_INVALID_ARG)
                        .param(ARG_ARG_NAME, "triggerId")
                        .param(ARG_DETAIL, "processing-timeout trigger requires '<inner>:<duration>' "
                                + "after the prefix, got: " + triggerId)
                        .loc(t.getLocation());
            }
            long timeout = parseDurationMillis(rest.substring(lastColon + 1));
            io.nop.stream.core.windowing.triggers.Trigger<?, ?> nested =
                    resolveTrigger(owner, t, rest.substring(0, lastColon), depth + 1);
            return io.nop.stream.core.windowing.triggers.ProcessingTimeoutTrigger.of(
                    nested, java.time.Duration.ofMillis(timeout));
        }
        throw new StreamException(ERR_STREAM_REF_UNKNOWN)
                .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                .param(ARG_REF_TYPE, "triggerId").param(ARG_REF_NAME, triggerId)
                .loc(t.getLocation());
    }

    /**
     * WI6 (plan 2352): the evictor declaration catalog. Resolution order mirrors the
     * trigger face: a bean name carrying an {@link Evictor} instance wins, then the
     * flat catalog grammar, then {@code ERR_STREAM_REF_UNKNOWN}.
     *
     * <p>Catalog grammar: {@code count:N} (keep the newest N records) and
     * {@code time:<dur>} (drop records at or before paneMaxElementTimestamp − dur;
     * durations reuse {@link #parseDurationMillis}). {@code DeltaEvictor} needs a
     * {@code DeltaFunction}, so delta eviction is consumed as a bean. SPI timing
     * contract (documented, unchanged): both callbacks run on the FIRE path —
     * evictBefore → window function → evictAfter → physical write-back of the
     * survivors (the GlobalWindows + evictor state-boundedness guarantee); both
     * receive the pre-eviction element count (Flink semantics); TimeEvictor judges
     * by the element's OWN event time. Trigger×evictor are orthogonal faces (see
     * buildWindow).
     */
    private static io.nop.stream.core.windowing.evictors.Evictor<?, ?> resolveEvictor(
            StreamModelDslBuilder owner, StreamTransformModel t, String evictorId) {
        if (owner.beanResolver().contains(evictorId)) {
            return owner.resolveBean(t, evictorId,
                    io.nop.stream.core.windowing.evictors.Evictor.class);
        }
        if (evictorId.startsWith("count:")) {
            long maxCount = parseCount(t, evictorId.substring("count:".length()), evictorId);
            return io.nop.stream.core.windowing.evictors.CountEvictor.of(maxCount);
        }
        if (evictorId.startsWith("time:")) {
            long millis = parseDurationMillis(evictorId.substring("time:".length()));
            return io.nop.stream.core.windowing.evictors.TimeEvictor.of(
                    java.time.Duration.ofMillis(millis));
        }
        throw new StreamException(ERR_STREAM_REF_UNKNOWN)
                .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                .param(ARG_REF_TYPE, "evictorId").param(ARG_REF_NAME, evictorId)
                .loc(t.getLocation());
    }

    private static long parseCount(StreamTransformModel t, String raw, String triggerId) {
        try {
            long value = Long.parseLong(raw.trim());
            if (value <= 0) {
                throw new NumberFormatException("non-positive");
            }
            return value;
        } catch (NumberFormatException e) {
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_ARG_NAME, "triggerId")
                    .param(ARG_DETAIL, "count trigger requires a positive integer, got: " + triggerId)
                    .loc(t.getLocation());
        }
    }

    /**
     * P1-XDSL-6 (updated WI10/D9): strategy-level windowing attributes that the core
     * pipeline cannot express (triggers would require a trigger registry) must fail fast
     * on non-default values. allowedLateness was released by D9 (WI10): consumed by
     * buildWindow and passed to the operator. xdef defaults: allowedLateness=0,
     * accumulationMode=DISCARDING, triggerId unset.
     */
    private static void failFastOnUnsupportedWindowStrategy(StreamTransformModel t,
                                                            WindowingStrategyModel strategy) {
        // WI5 (plan 2351): strategy-level triggerId is now released — resolved by
        // resolveTrigger (node level overrides strategy level, the allowedLateness
        // precedent). ACCUMULATING_AND_RETRACTING stays rejected (D10 spec-only).
        // WI10/D9: allowedLateness is now released — consumed by buildWindow.

        // WI38/D10 (2026-10-08 revision): ACCUMULATING is released and wired through
        // buildWindow; only the spec-only ACCUMULATING_AND_RETRACTING stays rejected.
        if (strategy.getAccumulationMode() == AccumulationMode.ACCUMULATING_AND_RETRACTING) {
            throw new StreamException(ERR_STREAM_WINDOW_ATTR_UNSUPPORTED)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_ATTR_NAME, "accumulationMode")
                    .param(ARG_ATTR_VALUE, strategy.getAccumulationMode())
                    .loc(t.getLocation());
        }
    }

    /**
     * AR-12 (updated WI10/D9): window node-level {@code triggerId} children fail fast.
     * allowedLateness was released by D9 — consumed by buildWindow.
     */
    private static void failFastOnUnsupportedWindowNodeAttrs(StreamTransformModel t,
                                                             StreamWindowModel m) {
        // WI10/D9: node-level allowedLateness is now released — consumed by buildWindow.
        // WI5 (plan 2351): node-level triggerId is now released — resolveTrigger
        // lets an explicit node declaration override the strategy-level trigger.
    }

    private static WindowAssigner<? super Object, ?> resolveWindowAssigner(
            StreamModelDslBuilder owner, StreamTransformModel t, WindowingStrategyModel strategy) {
        String windowFnId = strategy.getWindowFnId();
        // WI10: bean takes priority over the parameterized path (review m1: bean
        // precedes duration conflict check to preserve existing semantics).
        if (owner.beanResolver().contains(windowFnId)) {
            return owner.resolveBean(t, windowFnId, WindowAssigner.class);
        }
        // WI10: duration + legacy id together is a conflict (no silent ignore).
        if (strategy.getDuration() != null && isLegacyWindowId(windowFnId))
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_ARG_NAME, "duration")
                    .param(ARG_DETAIL, "windowingStrategies: duration cannot be combined with legacy windowFnId="
                            + windowFnId + " (declare windowFnId=\"tumbling-event-time\" + duration instead)")
                    .loc(t.getLocation());
        // WI10: parameterized kind + duration declaration — arbitrary window size
        // without pre-registered beans or whitelisted ids. Exact match (not
        // startsWith) so legacy tumbling-event-time-1s/5s fall through to the
        // whitelist below.
        if (windowFnId.equals("tumbling-event-time")) {
            if (strategy.getDuration() == null)
                throw new StreamException(ERR_STREAM_INVALID_ARG)
                        .param(ARG_ARG_NAME, "duration")
                        .param(ARG_DETAIL, "windowingStrategies: parameterized windowFnId="
                                + windowFnId + " requires a duration declaration (e.g. duration=\"2s\")")
                        .loc(t.getLocation());
            long millis = parseDurationMillis(strategy.getDuration());
            return io.nop.stream.core.windowing.assigners.TumblingEventTimeWindows.of(millis);
        }
        // WI26: HOP — parameterized sliding window (duration=size, slide=slide; the
        // repository ruling slide<=size is enforced here for the raw-DSL face too;
        // the engine's validateSliding only checks positivity/ratio).
        if (windowFnId.equals("sliding-event-time")) {
            if (strategy.getDuration() == null || strategy.getSlide() == null)
                throw new StreamException(ERR_STREAM_INVALID_ARG)
                        .param(ARG_ARG_NAME, "slide")
                        .param(ARG_DETAIL, "windowingStrategies: parameterized windowFnId="
                                + windowFnId + " requires duration (size) and slide declarations")
                        .loc(t.getLocation());
            long size = parseDurationMillis(strategy.getDuration());
            long slide = parseDurationMillis(strategy.getSlide());
            if (slide <= 0 || slide > size) {
                throw new StreamException(ERR_STREAM_INVALID_ARG)
                        .param(ARG_ARG_NAME, "slide")
                        .param(ARG_DETAIL, "windowingStrategies: slide (" + slide
                                + "ms) must be positive and not exceed the window size ("
                                + size + "ms)")
                        .loc(t.getLocation());
            }
            return io.nop.stream.core.windowing.assigners.SlidingEventTimeWindows.of(size, slide);
        }
        // WI26: SESSION — parameterized session window (duration=gap).
        if (windowFnId.equals("session-event-time")) {
            if (strategy.getDuration() == null)
                throw new StreamException(ERR_STREAM_INVALID_ARG)
                        .param(ARG_ARG_NAME, "duration")
                        .param(ARG_DETAIL, "windowingStrategies: parameterized windowFnId="
                                + windowFnId + " requires a gap duration declaration")
                        .loc(t.getLocation());
            long gap = parseDurationMillis(strategy.getDuration());
            return io.nop.stream.core.windowing.assigners.EventTimeSessionWindows.withGap(gap);
        }
        // A small builtin catalog for backward compatibility (legacy ids without duration).
        switch (windowFnId) {
            case "tumbling-global":
            case "global":
                return io.nop.stream.core.windowing.assigners.GlobalWindows.create();
            case "tumbling-event-time-1s":
                return io.nop.stream.core.windowing.assigners.TumblingEventTimeWindows.of(1000L);
            case "tumbling-event-time-5s":
                return io.nop.stream.core.windowing.assigners.TumblingEventTimeWindows.of(5000L);
            default:
                throw new StreamException(ERR_STREAM_REF_UNKNOWN)
                        .param(ARG_ELEMENT, "windowingStrategies")
                        .param(ARG_REF_TYPE, "windowFnId").param(ARG_REF_NAME, windowFnId)
                        .loc(t.getLocation());
        }
    }

    static boolean isLegacyWindowId(String windowFnId) {
        switch (windowFnId) {
            case "tumbling-global":
            case "global":
            case "tumbling-event-time-1s":
            case "tumbling-event-time-5s":
                return true;
            default:
                return false;
        }
    }

    /**
     * WI10: parses a duration string with ms/s/m suffix into milliseconds.
     * Plain numbers are interpreted as milliseconds.
     */
    static long parseDurationMillis(String duration) {
        if (duration == null || duration.isEmpty())
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_ARG_NAME, "duration").param(ARG_DETAIL, "duration must not be empty");
        String unit = "ms";
        String num = duration;
        if (duration.endsWith("ms")) {
            num = duration.substring(0, duration.length() - 2);
        } else if (duration.endsWith("s") || duration.endsWith("m")) {
            unit = duration.substring(duration.length() - 1);
            num = duration.substring(0, duration.length() - 1);
        }
        long value;
        try {
            value = Long.parseLong(num.trim());
        } catch (NumberFormatException e) {
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_ARG_NAME, "duration").param(ARG_DETAIL, "invalid duration: " + duration);
        }
        // WI10/M-C: non-positive values are rejected (zero or negative window
        // size is a semantic error, not a valid parameterization).
        if (value <= 0)
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_ARG_NAME, "duration").param(ARG_DETAIL, "duration must be positive: " + duration);
        switch (unit) {
            case "s":
                return value * 1000L;
            case "m":
                return value * 60_000L;
            case "ms":
                return value;
            default:
                throw new StreamException(ERR_STREAM_INVALID_ARG)
                        .param(ARG_ARG_NAME, "duration").param(ARG_DETAIL, "unknown duration unit: " + duration);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <T, ACC, R> SingleOutputStreamOperator<R> buildAggregate(
            StreamModelDslBuilder owner, StreamTransformModel t, Set<String> upstreamIds,
            Map<String, Object> streamRegistry, StreamAggregateModel m) {
        Object in = requireSingleInput(upstreamIds, streamRegistry, owner, t);
        if (!(in instanceof WindowedStream)) {
            throw new StreamException(ERR_STREAM_UPSTREAM_TYPE)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_EXPECTED_STREAM_TYPE, "WindowedStream")
                    .param(ARG_ACTUAL_STREAM_TYPE, in == null ? "null" : in.getClass().getName())
                    .loc(t.getLocation());
        }
        // WI8c exactly-one adjudication: bean and aggregatorRef are mutually exclusive
        // and at least one must be declared — both together or neither fail fast (this
        // replaces the former bean-required error).
        if ((m.getBean() == null) == (m.getAggregatorRef() == null)) {
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_DETAIL, "<aggregate> requires exactly one of bean or aggregatorRef, found "
                            + (m.getBean() == null ? "neither" : "both"))
                    .loc(t.getLocation());
        }
        WindowedStream windowed = (WindowedStream) in;
        AggregateFunction fn;
        if (m.getBean() != null) {
            fn = owner.resolveBean(t, m.getBean(), AggregateFunction.class);
        } else {
            fn = resolveAggregatorRef(owner, t, m);
        }
        return StreamModelDslBuilder.applyDeclaredParallelism(
                (SingleOutputStreamOperator<R>) windowed.aggregate(fn), t);
    }

    /**
     * WI8c: resolves an {@code aggregatorRef} declaration in the A4 order — the
     * registry entry lookup (unknown id fails fast), then the A4 bean-first check
     * ({@code beanResolver.contains(fnId)} keeps custom aggregate beans usable), and
     * finally the {@link IAggregatorFunctionResolver} provider looked up by type in
     * the BeanContainer. No provider (including an uninitialized container) fails
     * fast naming the missing nop-stream-sql dependency — never a silent fallback.
     */
    private static AggregateFunction<?, ?, ?> resolveAggregatorRef(
            StreamModelDslBuilder owner, StreamTransformModel t, StreamAggregateModel m) {
        StreamAggregatorModel entry = owner.model().getAggregator(m.getAggregatorRef());
        if (entry == null) {
            throw new StreamException(ERR_STREAM_REF_UNKNOWN)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_REF_TYPE, "<aggregators>/<aggregator>")
                    .param(ARG_REF_NAME, m.getAggregatorRef())
                    .loc(t.getLocation());
        }
        String fnId = entry.getFnId();
        // A4 ordering: an explicitly registered aggregate bean for the fnId wins over
        // the builtin catalog.
        if (owner.beanResolver().contains(fnId)) {
            return owner.resolveBean(t, fnId, AggregateFunction.class);
        }
        if (!io.nop.api.core.ioc.BeanContainer.isInitialized()) {
            throw noProvider(m);
        }
        IAggregatorFunctionResolver resolver =
                io.nop.api.core.ioc.BeanContainer.instance()
                        .tryGetBeanByType(IAggregatorFunctionResolver.class);
        if (resolver == null) {
            throw noProvider(m);
        }
        return resolver.resolve(fnId, entry.getExpr(), owner.columnTypeLookup(entry.getSchemaId()));
    }

    private static StreamException noProvider(StreamAggregateModel m) {
        // param()/loc() are declared on NopException; the chain returns this
        return (StreamException) new StreamException(ERR_STREAM_INVALID_ARG)
                .param(ARG_DETAIL, "aggregate '" + m.getId() + "' declares aggregatorRef='"
                        + m.getAggregatorRef() + "' but no " + IAggregatorFunctionResolver.class.getName()
                        + " provider is registered; add io.github.entropy-cloud:nop-stream-sql to the classpath")
                .loc(m.getLocation());
    }

    /**
     * D1=(a) SEMANTICS ANNOTATION (WI11): the windowless {@code <reduce>} transform
     * maps SQL continuous GROUP BY to keyBy + reduce with LAST-VALUE-WINS final-value
     * semantics — the output emits the running reduction per input element and is
     * NOT append-only and NOT a retract stream. See
     * sql-subset-and-semantics.md §1.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <T> SingleOutputStreamOperator<T> buildReduce(
            StreamModelDslBuilder owner, StreamTransformModel t, Set<String> upstreamIds,
            Map<String, Object> streamRegistry, StreamReduceModel m) {
        Object in = requireSingleInput(upstreamIds, streamRegistry, owner, t);
        ReduceFunction<T> fn;
        if (m.getBean() != null) {
            fn = owner.resolveBean(t, m.getBean(), ReduceFunction.class);
        } else if (m.getSource() != null) {
            fn = new XplReduceFunction<>(m.getSource());
        } else {
            throw new StreamException(ERR_STREAM_REQUIRED_BODY)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .loc(t.getLocation());
        }
        if (in instanceof KeyedStream) {
            KeyedStream<T, Object> keyed = (KeyedStream<T, Object>) in;
            return StreamModelDslBuilder.applyDeclaredParallelism(
                    (SingleOutputStreamOperator<T>) keyed.reduce((ReduceFunction) fn), t);
        }
        if (in instanceof WindowedStream) {
            WindowedStream windowed = (WindowedStream) in;
            return StreamModelDslBuilder.applyDeclaredParallelism(
                    (SingleOutputStreamOperator<T>) windowed.reduce((ReduceFunction) fn), t);
        }
        throw new StreamException(ERR_STREAM_UPSTREAM_TYPE)
                .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                .param(ARG_EXPECTED_STREAM_TYPE, "KeyedStream or WindowedStream")
                .param(ARG_ACTUAL_STREAM_TYPE, in == null ? "null" : in.getClass().getName())
                .loc(t.getLocation());
    }

    /**
     * WI13: consumes the validated joinRef declaration (WI8d's build-time validation
     * has already guaranteed: spec exists, joinType set, equal-arity non-empty key
     * sets, exactly two upstream edges, no HASH edge, windowStrategyRef resolvable
     * and window join restricted to INNER/LEFT). Assembles the runtime:
     *
     * <pre>left --- map(side-tag) ---\
     *                              union --- keyBy(equiKey) --- EquiJoinOperator</pre>
     *
     * <pre>right -- map(side-tag) ---/</pre>
     *
     * The side-tag map evaluates the side's key expressions once per record (the
     * operator itself evaluates nothing); keyBy on the pre-computed equi-key
     * co-locates same-key records from both sides on one keyed subtask. Key
     * expression format: comma-separated XLang expressions with {@code event} bound
     * to the record (the same binding as {@code <keyBy keyExpr>}), compiled with
     * {@link io.nop.xlang.api.XLang} — flow needs no SQL-expression dependency.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object buildJoin(StreamModelDslBuilder owner, StreamTransformModel t,
                                    Set<String> upstreamIds, Map<String, Object> streamRegistry,
                                    StreamJoinModel m) {
        StreamJoinSpecModel spec = owner.model().getJoinSpec(m.getJoinRef());
        // defensive lookup (validated non-null, but never dereference without a check)
        if (spec == null) {
            throw new StreamException(ERR_STREAM_REF_UNKNOWN)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_REF_TYPE, "<joins>/<joinSpec>")
                    .param(ARG_REF_NAME, m.getJoinRef())
                    .loc(m.getLocation());
        }

        // declared edge order determines left/right; DECLARED EDGES, not distinct
        // upstream ids — a self-join declares two edges from the same source
        // (roadmap WI8d completion criterion) and joins that stream with itself
        List<String> ordered = new ArrayList<>(2);
        for (io.nop.stream.flow.model.StreamEdgeModel e : owner.model().getEdges()) {
            if (t.getId().equals(e.getTo()) && upstreamIds.contains(e.getFrom())) {
                ordered.add(e.getFrom());
            }
        }
        if (ordered.size() != 2) {
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_DETAIL, "<join id='" + t.getId() + "'> requires exactly two "
                            + "upstream edges (left/right), resolved " + ordered.size())
                    .loc(m.getLocation());
        }
        DataStream left = joinInput(owner, t, streamRegistry, ordered.get(0));
        DataStream right = joinInput(owner, t, streamRegistry, ordered.get(1));

        List<io.nop.core.lang.eval.IEvalAction> leftKeys = compileJoinKeyExprs(spec, true);
        List<io.nop.core.lang.eval.IEvalAction> rightKeys = compileJoinKeyExprs(spec, false);

        Long windowDuration = null;
        long timeout = 0L;
        long leftTimeout = 0L;
        long rightTimeout = 0L;
        if (spec.getWindowStrategyRef() != null) {
            // window join: duration is mandatory (parameterized tumbling), timeout
            // reuses the WI10 duration parser (D9-released lateness grace)
            WindowingStrategyModel strategy = owner.model().getStrategy(spec.getWindowStrategyRef());
            if (strategy == null || strategy.getDuration() == null) {
                throw new StreamException(ERR_STREAM_INVALID_ARG)
                        .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                        .param(ARG_DETAIL, "join spec '" + spec.getJoinId() + "' window join requires "
                                + "windowingStrategies/<strategy> with a parameterized duration "
                                + "(windowFnId=\"tumbling-event-time\" + duration=\"...\"), found "
                                + (strategy == null ? "missing strategy" : "strategy without duration"))
                        .loc(m.getLocation());
            }
            windowDuration = parseDurationMillis(strategy.getDuration());
            if (spec.getTimeout() != null) {
                timeout = parseDurationMillis(spec.getTimeout());
            }
            // WI27: per-side asymmetric grace (mutually exclusive with the symmetric
            // timeout — validated); the undeclared side defaults to 0 (complete at
            // window end). The symmetric timeout form maps both sides to the same
            // value.
            leftTimeout = timeout;
            rightTimeout = timeout;
            if (spec.getLeftTimeout() != null) {
                leftTimeout = parseDurationMillis(spec.getLeftTimeout());
            }
            if (spec.getRightTimeout() != null) {
                rightTimeout = parseDurationMillis(spec.getRightTimeout());
            }
            // WI37 (D11 release): the join window path does not consume the emit tier —
            // an emit=update strategy referenced by a window join is a typed rejection,
            // never a silent ignore.
            if (strategy.getEmit() == StreamEmitMode.UPDATE) {
                throw new StreamException(ERR_STREAM_WINDOW_ATTR_UNSUPPORTED)
                        .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                        .param(ARG_ATTR_NAME, "emit")
                        .param(ARG_ATTR_VALUE, "update")
                        .loc(m.getLocation());
            }
        }

        DataStream<JoinSideRecord<Object>> tagged = left
                .map(new JoinSideTagFunction(true, leftKeys))
                .union(right.map(new JoinSideTagFunction(false, rightKeys)));
        KeyedStream<JoinSideRecord<Object>, Object> keyed = tagged.keyBy(JoinSideKeySelector.INSTANCE);
        EquiJoinOperator joinOp = new EquiJoinOperator(spec.getJoinType(), windowDuration,
                leftTimeout, rightTimeout);
        return StreamModelDslBuilder.applyDeclaredParallelism(
                (SingleOutputStreamOperator) keyed.transform("Join:" + m.getId(),
                        UnknownTypeInformation.INSTANCE, joinOp), t);
    }

    private static DataStream<?> joinInput(StreamModelDslBuilder owner, StreamTransformModel t,
                                           Map<String, Object> streamRegistry, String upstreamId) {
        Object in = streamRegistry.get(upstreamId);
        if (!(in instanceof DataStream) || in instanceof KeyedStream || in instanceof WindowedStream) {
            throw new StreamException(ERR_STREAM_UPSTREAM_TYPE)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_EXPECTED_STREAM_TYPE, "DataStream (non-keyed, non-windowed)")
                    .param(ARG_ACTUAL_STREAM_TYPE, in == null ? "null" : in.getClass().getName())
                    .loc(t.getLocation());
        }
        return owner.applyEdgePartition((DataStream<?>) in, upstreamId, t.getId(), t.getParallelism());
    }

    /**
     * Compiles the side's comma-separated key expressions into XLang actions
     * ({@code event} binding). Compilation failure fails fast with the side named.
     */
    private static List<io.nop.core.lang.eval.IEvalAction> compileJoinKeyExprs(StreamJoinSpecModel spec, boolean left) {
        String exprs = left ? spec.getLeftKeyExprs() : spec.getRightKeyExprs();
        String[] parts = exprs.split(",");
        List<io.nop.core.lang.eval.IEvalAction> actions = new ArrayList<>(parts.length);
        // key expressions reference the runtime-bound record ({@code event}, the
        // same binding as <keyBy keyExpr>) — the compile-time scope check must not
        // reject it as unresolved
        io.nop.xlang.api.XLangCompileTool tool = io.nop.xlang.api.XLang.newCompileTool()
                .allowUnregisteredScopeVar(true);
        for (int i = 0; i < parts.length; i++) {
            String text = parts[i].trim();
            try {
                actions.add(tool.compileSimpleExpr(spec.getLocation(), text));
            } catch (Exception e) {
                throw new StreamException(ERR_STREAM_INVALID_ARG)
                        .param(ARG_ELEMENT, "joinSpec '" + spec.getJoinId() + "'")
                        .param(ARG_DETAIL, (left ? "leftKeyExprs" : "rightKeyExprs") + "[" + i + "]='"
                                + text + "' is not a valid expression: " + e.getMessage())
                        .loc(spec.getLocation());
            }
        }
        return actions;
    }

    // ----------------------------------------------------------------
    // process
    // ----------------------------------------------------------------

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <T, R> SingleOutputStreamOperator<R> buildProcess(
            StreamModelDslBuilder owner, StreamTransformModel t, Set<String> upstreamIds,
            Map<String, Object> streamRegistry, StreamProcessModel m) {
        if (m.getBean() == null) {
            throw new StreamException(ERR_STREAM_REQUIRED_ATTR)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_ATTR_NAME, "bean")
                    .loc(t.getLocation());
        }
        Object in = requireSingleInput(upstreamIds, streamRegistry, owner, t);
        if (in instanceof KeyedStream) {
            KeyedProcessFunction<Object, T, R> fn = owner.resolveBean(t, m.getBean(), KeyedProcessFunction.class);
            KeyedStream<T, Object> keyed = (KeyedStream<T, Object>) in;
            return StreamModelDslBuilder.applyDeclaredParallelism(
                    (SingleOutputStreamOperator<R>) keyed.process((KeyedProcessFunction) fn), t);
        }
        if (in instanceof DataStream) {
            ProcessFunction<T, R> fn = owner.resolveBean(t, m.getBean(), ProcessFunction.class);
            DataStream<T> dataStream = (DataStream<T>) in;
            return StreamModelDslBuilder.applyDeclaredParallelism(
                    (SingleOutputStreamOperator<R>) dataStream.process((ProcessFunction) fn), t);
        }
        throw new StreamException(ERR_STREAM_UPSTREAM_TYPE)
                .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                .param(ARG_EXPECTED_STREAM_TYPE, "DataStream or KeyedStream")
                .param(ARG_ACTUAL_STREAM_TYPE, in == null ? "null" : in.getClass().getName())
                .loc(t.getLocation());
    }

    // ----------------------------------------------------------------
    // union — WI6: real multi-input merge over the declared edges
    // ----------------------------------------------------------------

    /**
     * WI6: builds the union stream from every upstream edge, in edge declaration
     * order (the registry's upstream ids are an unordered Set). Every upstream must
     * be a plain {@link DataStream} — KeyedStream/WindowedStream shapes are rejected
     * (key partitioning is declared AFTER the union, see the HASH-edge fail-fast in
     * {@code StreamModelDslBuilder.validateEdgeDeclarations}); each upstream still
     * runs through {@code applyEdgePartition} so undeclared non-HASH edges pass
     * through untouched and the registry-level guard stays in one place.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object buildUnion(StreamModelDslBuilder owner, StreamTransformModel t,
                                     Set<String> upstreamIds, Map<String, Object> streamRegistry) {
        if (upstreamIds.isEmpty()) {
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_ARG_NAME, "upstream edges")
                    .param(ARG_DETAIL, "<union id='" + t.getId() + "'> requires at least one "
                            + "upstream edge, found none")
                    .loc(t.getLocation());
        }
        // Preserve the declared edge order for deterministic merge order. A source
        // declaring TWO edges into the same <union> merges twice (self-union) — each
        // declared edge is one merge input, matching the runtime's one-channel-per-
        // declared-edge contract (WI6 constraint 2); silently dropping the duplicate
        // edge would violate the builder's no-silent-drop rule.
        List<String> ordered = new ArrayList<>(upstreamIds.size());
        for (io.nop.stream.flow.model.StreamEdgeModel e : owner.model().getEdges()) {
            if (t.getId().equals(e.getTo()) && upstreamIds.contains(e.getFrom())) {
                ordered.add(e.getFrom());
            }
        }
        // Registry ids that no declared edge reaches (defensive — validateDag derives
        // upstreamIds from the same edge list, so this stays empty in practice).
        for (String id : upstreamIds) {
            if (!ordered.contains(id)) {
                ordered.add(id);
            }
        }

        DataStream merged = null;
        for (String upstreamId : ordered) {
            Object in = streamRegistry.get(upstreamId);
            if (!(in instanceof DataStream) || in instanceof KeyedStream || in instanceof WindowedStream) {
                throw new StreamException(ERR_STREAM_UPSTREAM_TYPE)
                        .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                        .param(ARG_EXPECTED_STREAM_TYPE, "DataStream (non-keyed, non-windowed)")
                        .param(ARG_ACTUAL_STREAM_TYPE, in == null ? "null" : in.getClass().getName())
                        .loc(t.getLocation());
            }
            DataStream input = owner.applyEdgePartition((DataStream<?>) in, upstreamId,
                    t.getId(), t.getParallelism());
            merged = merged == null ? input : merged.union(input);
        }
        return StreamModelDslBuilder.applyDeclaredParallelism(merged, t);
    }

    // ----------------------------------------------------------------
    // custom
    // ----------------------------------------------------------------

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <T, R> SingleOutputStreamOperator<R> buildCustom(
            StreamModelDslBuilder owner, StreamTransformModel t, Set<String> upstreamIds,
            Map<String, Object> streamRegistry, StreamCustomModel m) {
        if (m.getCustomType() == null) {
            throw new StreamException(ERR_STREAM_REQUIRED_ATTR)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_ATTR_NAME, "customType")
                    .loc(t.getLocation());
        }
        // Item 11 FL-1 (custom side, mirrors the source/sink fail-fast in the builder):
        // <params> has no execution consumer and must not be silently dropped.
        if (m.hasParams()) {
            throw new StreamException(ERR_STREAM_NOT_IMPLEMENTED)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_ATTR_NAME, "params")
                    .param(ARG_DETAIL, "<params> on <custom> has no execution consumer; "
                            + "configure the custom operator bean constructor instead")
                    .loc(t.getLocation());
        }
        // R5-AR-02: the <custom><source> xpl body is xdef-declared and parsed into
        // the model but has no execution consumer — the custom operator bean is
        // resolved purely from customType. Fail fast instead of silently dropping
        // the declared transformation logic.
        if (m.getSource() != null) {
            throw new StreamException(ERR_STREAM_NOT_IMPLEMENTED)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_ATTR_NAME, "source")
                    .param(ARG_DETAIL, "<source> on <custom> has no execution consumer; the custom "
                            + "operator bean resolved from customType receives the upstream input "
                            + "directly. Implement the transformation inside the operator bean or "
                            + "use <map>/<filter> with an inline xpl body instead")
                    .loc(t.getLocation());
        }
        Object in = requireSingleInput(upstreamIds, streamRegistry, owner, t);
        if (!(in instanceof DataStream)) {
            throw new StreamException(ERR_STREAM_UPSTREAM_TYPE)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_EXPECTED_STREAM_TYPE, "DataStream")
                    .param(ARG_ACTUAL_STREAM_TYPE, in == null ? "null" : in.getClass().getName())
                    .loc(t.getLocation());
        }
        OneInputStreamOperator<T, R> operator = owner.resolveBean(t, m.getCustomType(), OneInputStreamOperator.class);
        DataStream<T> dataStream = (DataStream<T>) in;
        TypeInformation<R> outType = (TypeInformation<R>) UnknownTypeInformation.INSTANCE;
        return StreamModelDslBuilder.applyDeclaredParallelism(
                (SingleOutputStreamOperator<R>) dataStream.transform(
                        "Custom:" + m.getCustomType(), outType, (OneInputStreamOperator) operator), t);
    }

    // ----------------------------------------------------------------
    // CEP
    // ----------------------------------------------------------------

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <T, K, R> SingleOutputStreamOperator<R> buildCep(
            StreamModelDslBuilder owner, StreamTransformModel t, Set<String> upstreamIds,
            Map<String, Object> streamRegistry, StreamCepModel m) {
        // R5 CEP-2: event-time CEP requires an upstream watermark supply. Scan
        // the model for a <timestampsAndWatermarks> node; without one the
        // pipeline never emits watermarks and every in-flight match stays
        // buffered forever (silent no-output + unbounded state). Build-time
        // WARN per the audit's 起步 ruling; typed rejection is the end state.
        boolean hasWatermarkSupply = owner.model().getTransforms() != null && owner.model().getTransforms().stream()
                .anyMatch(x -> x instanceof io.nop.stream.flow.model.StreamTimestampsAndWatermarksModel);
        if (!hasWatermarkSupply) {
            LOG.warn("CEP pattern [{}] runs in event-time mode but the pipeline declares no"
                    + " <timestampsAndWatermarks> node — no watermark will ever fire and"
                    + " matches will never complete", m.getId());
        }
        Object in = requireSingleInput(upstreamIds, streamRegistry, owner, t);
        if (!(in instanceof KeyedStream)) {
            throw new StreamException(ERR_STREAM_UPSTREAM_TYPE)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_EXPECTED_STREAM_TYPE, "KeyedStream")
                    .param(ARG_ACTUAL_STREAM_TYPE, in == null ? "null" : in.getClass().getName())
                    .loc(t.getLocation());
        }
        if (m.getPatternRef() == null && (m.getPatterns() == null || m.getPatterns().isEmpty())) {
            throw new StreamException(ERR_STREAM_REQUIRED_ATTR)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_ATTR_NAME, "patternRef")
                    .param(ARG_DETAIL, "declare exactly one of patternRef (single pattern) "
                            + "or <pattern> children (WI8 multi-pattern multi-output)")
                    .loc(t.getLocation());
        }
        if (m.getPatternRef() != null && m.getPatterns() != null && !m.getPatterns().isEmpty()) {
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_DETAIL, "patternRef and <pattern> children are mutually "
                            + "exclusive cep declarations (WI8 multi-pattern mode uses "
                            + "the children shape)")
                    .loc(t.getLocation());
        }
        // WI8 multi-pattern multi-output: one <cep> declaration, N pattern operators
        // SHARING the keyed upstream (the source/timestamps/keyBy chain is NOT
        // duplicated — design §3.3). Each pattern's output is a named stream channel
        // (as=) registered under the channel name; consumers bind via input=.
        if (m.getPatterns() != null && !m.getPatterns().isEmpty()) {
            return buildCepMultiPattern(owner, t, upstreamIds, streamRegistry, m);
        }
        CepPatternModel patternModel = owner.model().getPattern(m.getPatternRef());
        if (patternModel == null) {
            throw new StreamException(ERR_STREAM_REF_UNKNOWN)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_REF_TYPE, "<patterns>/<pattern>").param(ARG_REF_NAME, m.getPatternRef())
                    .loc(t.getLocation());
        }
        Pattern<T, ?> pattern = (Pattern<T, ?>) new CepPatternBuilder().buildFromModel(patternModel);
        KeyedStream<T, K> keyed = (KeyedStream<T, K>) in;
        PatternStream<T> patternStream = CEP.pattern((DataStream) keyed, (Pattern) pattern);
        if (m.getBean() == null) {
            throw new StreamException(ERR_STREAM_REQUIRED_ATTR)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_ATTR_NAME, "bean")
                    .loc(t.getLocation());
        }
        PatternProcessFunction<T, R> selectFn = owner.resolveBean(t, m.getBean(), PatternProcessFunction.class);
        TypeInformation<R> outType = (TypeInformation<R>) UnknownTypeInformation.INSTANCE;
        return StreamModelDslBuilder.applyDeclaredParallelism(
                (SingleOutputStreamOperator<R>) patternStream.process(
                        (PatternProcessFunction) selectFn, outType), t);
    }

    /**
     * WI8 multi-pattern multi-output (stream-dsl-design §3.3): the shared keyed
     * upstream feeds one CEP operator per declared {@code <pattern>} child — each
     * with its own pattern NFA and process function — and each operator's MAIN
     * output is registered under the child's {@code as=} channel name so
     * {@code input=} consumers bind to their own pattern's stream. The first
     * output is also the node's return value (registered under the node id by
     * the build walk), so a node-id consumer keeps single-pattern semantics.
     */
    private static <T, K, R> SingleOutputStreamOperator<R> buildCepMultiPattern(
            StreamModelDslBuilder owner, StreamTransformModel t, Set<String> upstreamIds,
            Map<String, Object> streamRegistry, StreamCepModel m) {
        // E3 R2 minor: the watermark-supply warning must reflect THIS node's upstream
        // chain, not the whole model — an unrelated <timestampsAndWatermarks> elsewhere
        // must not silence the warning for a chain that has none.
        if (!upstreamDeclaresWatermarks(owner, upstreamIds)) {
            LOG.warn("CEP multi-pattern node [{}] runs in event-time mode but the pipeline "
                    + "declares no <timestampsAndWatermarks> node — no watermark will ever "
                    + "fire and matches will never complete", m.getId());
        }
        Object in = requireSingleInput(upstreamIds, streamRegistry, owner, t);
        if (!(in instanceof KeyedStream)) {
            throw new StreamException(ERR_STREAM_UPSTREAM_TYPE)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_EXPECTED_STREAM_TYPE, "KeyedStream")
                    .param(ARG_ACTUAL_STREAM_TYPE, in == null ? "null" : in.getClass().getName())
                    .loc(t.getLocation());
        }
        KeyedStream<T, K> keyed = (KeyedStream<T, K>) in;
        SingleOutputStreamOperator<R> first = null;
        java.util.Set<String> seenPatternNames = new java.util.HashSet<>();
        for (io.nop.stream.flow.model.StreamCepPatternModel child : m.getPatterns()) {
            // E3 R2 minor: builder side mirrors the normalizer's duplicate-pattern-name
            // typed fail — two <pattern> children referencing the same pattern name is
            // a declaration error, not a legitimate double registration.
            if (!seenPatternNames.add(child.getName())) {
                throw new StreamException(ERR_STREAM_INVALID_ARG)
                        .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                        .param(ARG_DETAIL, "duplicate <pattern name=\"" + child.getName()
                                + "\"/> reference inside cep node '" + m.getId() + "'")
                        .loc(t.getLocation());
            }
            if (streamRegistry.containsKey(child.getAs())) {
                throw new StreamException(ERR_STREAM_INVALID_ARG)
                        .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                        .param(ARG_DETAIL, "named stream channel '" + child.getAs()
                                + "' collides with an existing registry key")
                        .loc(t.getLocation());
            }
            CepPatternModel patternModel = owner.model().getPattern(child.getName());
            if (patternModel == null) {
                throw new StreamException(ERR_STREAM_REF_UNKNOWN)
                        .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                        .param(ARG_REF_TYPE, "<patterns>/<pattern>").param(ARG_REF_NAME, child.getName())
                        .loc(t.getLocation());
            }
            Pattern<T, ?> pattern = (Pattern<T, ?>) new CepPatternBuilder().buildFromModel(patternModel);
            String fnBean = child.getBean() != null ? child.getBean() : m.getBean();
            if (fnBean == null) {
                throw new StreamException(ERR_STREAM_REQUIRED_ATTR)
                        .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                        .param(ARG_ATTR_NAME, "bean")
                        .param(ARG_DETAIL, "pattern '" + child.getName() + "' needs a "
                                + "PatternProcessFunction bean (child bean= or node bean=)")
                        .loc(t.getLocation());
            }
            PatternProcessFunction<T, R> selectFn =
                    owner.resolveBean(t, fnBean, PatternProcessFunction.class);
            TypeInformation<R> outType = (TypeInformation<R>) UnknownTypeInformation.INSTANCE;
            SingleOutputStreamOperator<R> op = StreamModelDslBuilder.applyDeclaredParallelism(
                    (SingleOutputStreamOperator<R>) CEP.pattern((DataStream) keyed, (Pattern) pattern)
                            .process((PatternProcessFunction) selectFn, outType), t);
            streamRegistry.put(child.getAs(), op);
            if (first == null) {
                first = op;
            }
        }
        return first;
    }

    /** BFS over the declared upstream chain: does any transitive upstream transform
     * supply timestamps/watermarks? (E3 R2: upstream-scoped, not whole-model.) */
    private static boolean upstreamDeclaresWatermarks(StreamModelDslBuilder owner, Set<String> upstreamIds) {
        java.util.Deque<String> pending = new java.util.ArrayDeque<>(upstreamIds);
        java.util.Set<String> visited = new java.util.HashSet<>();
        while (!pending.isEmpty()) {
            String id = pending.poll();
            if (!visited.add(id)) {
                continue;
            }
            io.nop.stream.flow.model.StreamTransformModel upstream = owner.model().getTransform(id);
            if (upstream instanceof io.nop.stream.flow.model.StreamTimestampsAndWatermarksModel) {
                return true;
            }
            if (upstream != null && upstream.getInput() != null) {
                pending.add(upstream.getInput());
            }
        }
        return false;
    }

    // ----------------------------------------------------------------
    // sideOutput — WI8 Phase 2 (plan 2332): a <sideOutput tag condition> node is a
    // pass-through tap vertex. Its declared upstream transform's records flow through
    // the main output unchanged; records matching the condition are COPIED into the
    // tag channel. The tag channel's consumer is the target of the declared
    // <edge from="<sideOutput node>" to="<transform>" outputTag="<tag>"> edge —
    // validated by StreamModelDslBuilder.validateSideOutputDeclarations and routed by
    // the graph/deployment layers (StreamEdge.outputTag → JobEdge.outputTagId →
    // registered tag-edge consumer feeding the target operator chain).
    // ----------------------------------------------------------------

    /**
     * Builds the {@code <sideOutput>} node as a {@link SideOutputTapOperator} vertex:
     * main output = the upstream stream unchanged, plus a copy of every
     * condition-matching record emitted into the declared tag channel. The returned
     * stream object stays the node's main output — downstream main-path consumers wire
     * to it like any transform; tag consumers wire via their {@code outputTag} edge
     * (wired by {@code StreamModelDslBuilder.applyTagEdgeDeclaration}, never as a
     * regular upstream — a regular wire would double-deliver records).
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object buildSideOutput(StreamModelDslBuilder owner, StreamTransformModel t,
                                          Set<String> upstreamIds, Map<String, Object> streamRegistry,
                                          StreamSideOutputModel m) {
        Object in = requireSingleInput(upstreamIds, streamRegistry, owner, t);
        if (in instanceof WindowedStream) {
            // WindowedStream exposes no single-input transform entry point for the tap;
            // the tap's WindowingStrategy-free main output would silently drop the
            // windowing context if accepted.
            throw new StreamException(ERR_STREAM_UPSTREAM_TYPE)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_EXPECTED_STREAM_TYPE, "DataStream or KeyedStream")
                    .param(ARG_ACTUAL_STREAM_TYPE, WindowedStream.class.getName())
                    .loc(t.getLocation());
        }
        DataStream dataStream = (DataStream) in;
        OutputTag tag = new OutputTag(m.getTag(), UnknownTypeInformation.INSTANCE);
        SideOutputTapOperator<?> tap = new SideOutputTapOperator<>(tag, m.getCondition());
        return StreamModelDslBuilder.applyDeclaredParallelism(
                dataStream.transform("SideOutput:" + m.getId(),
                        dataStream.getType(), (OneInputStreamOperator) tap), t);
    }

    // ----------------------------------------------------------------
    // timestampsAndWatermarks
    // ----------------------------------------------------------------

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <T> SingleOutputStreamOperator<T> buildTimestampsAndWatermarks(
            StreamModelDslBuilder owner, StreamTransformModel t, Set<String> upstreamIds,
            Map<String, Object> streamRegistry, StreamTimestampsAndWatermarksModel m) {
        Object in = requireSingleInput(upstreamIds, streamRegistry, owner, t);
        if (!(in instanceof DataStream)) {
            throw new StreamException(ERR_STREAM_UPSTREAM_TYPE)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_EXPECTED_STREAM_TYPE, "DataStream")
                    .param(ARG_ACTUAL_STREAM_TYPE, in == null ? "null" : in.getClass().getName())
                    .loc(t.getLocation());
        }
        // R5 FLOW-4: three-source-all-missing guard — an all-empty declaration
        // assembles a NoOp pass-through operator that never emits a watermark,
        // silently starving every downstream event-time consumer (windows/CEP).
        if (m.getWatermarkStrategyBean() == null && m.getTimestampAssigner() == null
                && m.getWatermarkGenerator() == null) {
            throw new StreamException(io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_REQUIRED_BODY)
                    .param(io.nop.stream.core.exceptions.NopStreamErrors.ARG_ELEMENT,
                            "timestampsAndWatermarks[" + t.getId() + "]")
                    .param(io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL,
                            "at least one of watermarkStrategyBean / timestampAssigner /"
                            + " watermarkGenerator must be declared")
                    .loc(t.getLocation());
        }
        WatermarkStrategy<T> strategy;
        if (m.getWatermarkStrategyBean() != null) {
            strategy = owner.resolveBean(t, m.getWatermarkStrategyBean(), WatermarkStrategy.class);
        } else {
            strategy = new io.nop.stream.flow.builder.functions.XplWatermarkStrategy<>(
                    m.getTimestampAssigner(), m.getWatermarkGenerator());
        }
        DataStream<T> dataStream = (DataStream<T>) in;
        // F-04a (plan 1326-2 Phase 4): the node-level watermarkInterval declaration is
        // now WIRED — the declared value (default 200, or 0 = per-event emission)
        // reaches the operator instead of being silently replaced by the env-level
        // interval. Quickstart topologies declaring watermarkInterval="0" get real
        // per-event watermarks as their comments promise.
        return StreamModelDslBuilder.applyDeclaredParallelism(
                (SingleOutputStreamOperator<T>) dataStream.assignTimestampsAndWatermarks(
                        (WatermarkStrategy) strategy, m.getWatermarkInterval()), t);
    }

    // ----------------------------------------------------------------
    // helpers
    // ----------------------------------------------------------------

    private static DataStream<?> requireSingleInput(Set<String> upstreamIds,
                                                    Map<String, Object> streamRegistry,
                                                    StreamModelDslBuilder owner,
                                                    StreamTransformModel t) {
        // E3 R1 M1 (WI8): named-channel preference — a multi-output producer (cep
        // <pattern as=...>) registers each output under its channel name; the node-id
        // registry entry is only the FIRST pattern's output. Mirrors the builder's
        // requireSingleInput channel branch.
        if (t.getInput() != null && streamRegistry.containsKey(t.getInput())) {
            Object channel = streamRegistry.get(t.getInput());
            if (!(channel instanceof DataStream) && !(channel instanceof KeyedStream)
                    && !(channel instanceof WindowedStream)) {
                throw new StreamException(ERR_STREAM_UPSTREAM_NULL)
                        .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                        .param(ARG_DETAIL, "named channel '" + t.getInput()
                                + "' resolved to a non-stream registry entry")
                        .loc(t.getLocation());
            }
            return (DataStream<?>) channel;
        }
        if (upstreamIds.size() != 1) {
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_ARG_NAME, "upstream edges")
                    .param(ARG_DETAIL, "exactly one upstream edge required, found " + upstreamIds.size())
                    .loc(t.getLocation());
        }
        String upstream = upstreamIds.iterator().next();
        Object in = streamRegistry.get(upstream);
        if (in == null) {
            throw new StreamException(ERR_STREAM_UPSTREAM_NULL)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .loc(t.getLocation());
        }
        if (!(in instanceof DataStream) && !(in instanceof KeyedStream) && !(in instanceof WindowedStream)) {
            throw new StreamException(ERR_STREAM_UPSTREAM_NOT_STREAM)
                    .param(ARG_ELEMENT, StreamModelDslBuilder.elementDesc(t))
                    .param(ARG_ACTUAL_STREAM_TYPE, in.getClass().getName())
                    .loc(t.getLocation());
        }
        // P1-XDSL-5: apply the declared edge partition (HASH + keyExpr) to the input stream.
        // Item 29: the target's declared parallelism rides along so a HASH edge into a
        // wider target spreads across the target's subtasks (see applyEdgePartition).
        return owner.applyEdgePartition((DataStream<?>) in, upstream, t.getId(), t.getParallelism());
    }

}

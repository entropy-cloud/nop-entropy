/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Tags;

/**
 * Micrometer-backed {@link StreamTaskMetrics} (item 16, P-REQ-1 operator/io
 * layers). Registers per-task meters tagged with jobId/vertexId/subtask.
 *
 * <p>Meter names follow the {@code nop.stream.<layer>.<name>} convention;
 * the authoritative name table lives in docs-for-ai/03-modules/nop-stream.md.
 */
public class MicrometerStreamTaskMetrics implements StreamTaskMetrics {

    public static final String METRIC_OPERATOR_RECORDS_IN = "nop.stream.operator.records.in.total";
    public static final String METRIC_OPERATOR_RECORDS_OUT = "nop.stream.operator.records.out.total";
    public static final String METRIC_OPERATOR_PROCESSING_TIME = "nop.stream.operator.processing.time";
    public static final String METRIC_IO_RECORDS_CONSUMED = "nop.stream.io.records.consumed.total";
    public static final String METRIC_IO_RECORDS_EMITTED = "nop.stream.io.records.emitted.total";
    public static final String METRIC_IO_EMIT_TIME = "nop.stream.io.emit.time";

    // WI16 (plan 2337): operator-layer time-share + watermark cascading observability
    public static final String METRIC_OPERATOR_TIME_BUSY_RATIO = "nop.stream.operator.time.busy.ratio";
    public static final String METRIC_OPERATOR_TIME_BACKPRESSURED_RATIO = "nop.stream.operator.time.backpressured.ratio";
    public static final String METRIC_OPERATOR_TIME_IDLE_RATIO = "nop.stream.operator.time.idle.ratio";
    public static final String METRIC_OPERATOR_TIME_IDLE_NANOS = "nop.stream.operator.time.idle.nanos";
    public static final String METRIC_OPERATOR_TIME_ELAPSED_NANOS = "nop.stream.operator.time.elapsed.nanos";
    public static final String METRIC_OPERATOR_WATERMARK = "nop.stream.operator.watermark";
    public static final String METRIC_OPERATOR_WATERMARK_CHANNEL_LAG = "nop.stream.operator.watermark.channel.lag";

    public static final String TAG_JOB_ID = "jobId";
    public static final String TAG_VERTEX_ID = "vertexId";
    public static final String TAG_SUBTASK = "subtask";

    private final io.micrometer.core.instrument.Counter recordsIn;
    private final io.micrometer.core.instrument.Counter recordsOut;
    private final io.micrometer.core.instrument.Counter recordsConsumed;
    private final io.micrometer.core.instrument.Counter recordsEmitted;
    private final io.micrometer.core.instrument.Timer processingTime;
    private final io.micrometer.core.instrument.Timer emitTime;
    private final io.micrometer.core.instrument.Counter idleNanos;
    private final io.micrometer.core.instrument.Counter elapsedNanos;
    private final io.micrometer.core.instrument.MeterRegistry registry;
    private final io.micrometer.core.instrument.Tags tags;

    // WI16: holder-rebind pattern (ChannelQueueGauges D2c) — Micrometer gauges hold a
    // WEAK reference to their state object and silently drop same-id re-registrations.
    // Every WI16 gauge therefore reads through a STATIC strong holder keyed by the
    // meter identity; a task instance registers into it and recovery rebuilds rebind.
    // Package-visible below: red⑧ (CRA 8.41 R4-01, C10-023) asserts the holder map
    // from the same package (S5 seam — review R1 Minor-1, registered product diff).
    static final java.util.concurrent.ConcurrentMap<String, java.util.concurrent.atomic.AtomicReference<MicrometerStreamTaskMetrics>> TASK_HOLDERS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private final java.util.concurrent.atomic.AtomicReference<io.nop.stream.core.execution.InputGate> gateRef =
            new java.util.concurrent.atomic.AtomicReference<>();
    private volatile boolean watermarkGaugesRegistered;

    public MicrometerStreamTaskMetrics(MeterRegistry registry,
                                       String jobId, String vertexId, int subtaskIndex) {
        Tags tags = Tags.of(
                Tag.of(TAG_JOB_ID, jobId == null ? "unknown" : jobId),
                Tag.of(TAG_VERTEX_ID, vertexId == null ? "unknown" : vertexId),
                Tag.of(TAG_SUBTASK, String.valueOf(subtaskIndex)));

        this.recordsIn = registry.counter(METRIC_OPERATOR_RECORDS_IN, tags);
        this.recordsOut = registry.counter(METRIC_OPERATOR_RECORDS_OUT, tags);
        this.recordsConsumed = registry.counter(METRIC_IO_RECORDS_CONSUMED, tags);
        this.recordsEmitted = registry.counter(METRIC_IO_RECORDS_EMITTED, tags);
        this.processingTime = registry.timer(METRIC_OPERATOR_PROCESSING_TIME, tags);
        this.emitTime = registry.timer(METRIC_IO_EMIT_TIME, tags);
        this.idleNanos = registry.counter(METRIC_OPERATOR_TIME_IDLE_NANOS, tags);
        this.elapsedNanos = registry.counter(METRIC_OPERATOR_TIME_ELAPSED_NANOS, tags);
        this.registry = registry;
        this.tags = tags;

        // derived time-share gauges (review F1 ruling B'): busy = (processing − emit)/elapsed,
        // backpressured = emit/elapsed, idle = idle/elapsed — NaN while elapsed is 0.
        // All read through the static strong holder (weak-gauge trap, D2c).
        java.util.concurrent.atomic.AtomicReference<MicrometerStreamTaskMetrics> holder =
                TASK_HOLDERS.computeIfAbsent(holderKey(jobId, vertexId, subtaskIndex),
                        k -> new java.util.concurrent.atomic.AtomicReference<>(this));
        holder.set(this);
        io.micrometer.core.instrument.Gauge.builder(METRIC_OPERATOR_TIME_BUSY_RATIO, holder,
                h -> {
                    MicrometerStreamTaskMetrics m = h.get();
                    return m == null ? Double.NaN
                            : ratio(Math.max(0L, m.processingTime.totalTime(java.util.concurrent.TimeUnit.NANOSECONDS)
                                    - m.emitTime.totalTime(java.util.concurrent.TimeUnit.NANOSECONDS)),
                                    m.elapsedNanos.count());
                })
                .tags(tags)
                .register(registry);
        io.micrometer.core.instrument.Gauge.builder(METRIC_OPERATOR_TIME_BACKPRESSURED_RATIO, holder,
                h -> {
                    MicrometerStreamTaskMetrics m = h.get();
                    return m == null ? Double.NaN
                            : ratio(m.emitTime.totalTime(java.util.concurrent.TimeUnit.NANOSECONDS),
                                    m.elapsedNanos.count());
                })
                .tags(tags)
                .register(registry);
        io.micrometer.core.instrument.Gauge.builder(METRIC_OPERATOR_TIME_IDLE_RATIO, holder,
                h -> {
                    MicrometerStreamTaskMetrics m = h.get();
                    return m == null ? Double.NaN : ratio(m.idleNanos.count(), m.elapsedNanos.count());
                })
                .tags(tags)
                .register(registry);

        // Audit 2026-12-30 (metrics finding 6): a previous generation's releaseHolder
        // sweeps meter ids AFTER its holder CAS — Micrometer dedupes by id, so when a
        // rebuild (recovery region restart) registers the SAME ids in that window, the
        // in-flight sweep detaches the new generation's meters (metrics silently go
        // dark/reset). Self-heal at construction: re-verify every id actually resolved
        // into the registry and re-create any the concurrent sweep removed.
        reverifyMetersAfterRegistration(registry, tags, holder);
    }

    private void reverifyMetersAfterRegistration(io.micrometer.core.instrument.MeterRegistry reg,
                                                 io.micrometer.core.instrument.Tags meterTags,
                                                 java.util.concurrent.atomic.AtomicReference<MicrometerStreamTaskMetrics> holder) {
        reverifyCounter(reg, METRIC_OPERATOR_RECORDS_IN, meterTags, this.recordsIn);
        reverifyCounter(reg, METRIC_OPERATOR_RECORDS_OUT, meterTags, this.recordsOut);
        reverifyCounter(reg, METRIC_IO_RECORDS_CONSUMED, meterTags, this.recordsConsumed);
        reverifyCounter(reg, METRIC_IO_RECORDS_EMITTED, meterTags, this.recordsEmitted);
        reverifyCounter(reg, METRIC_OPERATOR_TIME_IDLE_NANOS, meterTags, this.idleNanos);
        reverifyCounter(reg, METRIC_OPERATOR_TIME_ELAPSED_NANOS, meterTags, this.elapsedNanos);
        reverifyTimer(reg, METRIC_OPERATOR_PROCESSING_TIME, meterTags, this.processingTime);
        reverifyTimer(reg, METRIC_IO_EMIT_TIME, meterTags, this.emitTime);
        reverifyGauge(reg, METRIC_OPERATOR_TIME_BUSY_RATIO, meterTags, holder);
        reverifyGauge(reg, METRIC_OPERATOR_TIME_BACKPRESSURED_RATIO, meterTags, holder);
        reverifyGauge(reg, METRIC_OPERATOR_TIME_IDLE_RATIO, meterTags, holder);
    }

    private void reverifyGauge(io.micrometer.core.instrument.MeterRegistry reg, String name,
                               io.micrometer.core.instrument.Tags tags,
                               java.util.concurrent.atomic.AtomicReference<MicrometerStreamTaskMetrics> holder) {
        if (reg.find(name).tags(tags).meter() == null) {
            // gauge re-registration rebinds through the SAME strong holder the
            // constructor used (holder.set(this) already ran) — no tag parsing needed
            reg.remove(new io.micrometer.core.instrument.Meter.Id(name, tags, null, null,
                    io.micrometer.core.instrument.Meter.Type.GAUGE));
            registerHolderGauge(reg, name, tags, holder);
        }
    }

    private static void registerHolderGauge(io.micrometer.core.instrument.MeterRegistry reg,
                                            String name, io.micrometer.core.instrument.Tags tags,
                                            java.util.concurrent.atomic.AtomicReference<MicrometerStreamTaskMetrics> holder) {
        io.micrometer.core.instrument.Gauge.builder(name, holder, h -> {
                    MicrometerStreamTaskMetrics m = h.get();
                    if (m == null) {
                        return Double.NaN;
                    }
                    return switch (name) {
                        case METRIC_OPERATOR_TIME_BUSY_RATIO -> ratio(Math.max(0L,
                                m.processingTime.totalTime(java.util.concurrent.TimeUnit.NANOSECONDS)
                                        - m.emitTime.totalTime(java.util.concurrent.TimeUnit.NANOSECONDS)),
                                m.elapsedNanos.count());
                        case METRIC_OPERATOR_TIME_BACKPRESSURED_RATIO ->
                                ratio(m.emitTime.totalTime(java.util.concurrent.TimeUnit.NANOSECONDS),
                                        m.elapsedNanos.count());
                        default -> ratio(m.idleNanos.count(), m.elapsedNanos.count());
                    };
                })
                .tags(tags)
                .register(reg);
    }

    private static void reverifyCounter(io.micrometer.core.instrument.MeterRegistry reg, String name,
                                        io.micrometer.core.instrument.Tags tags,
                                        io.micrometer.core.instrument.Counter registered) {
        io.micrometer.core.instrument.Meter found = reg.find(name).tags(tags).meter();
        if (found != registered) {
            // the id was concurrently removed (release sweep race) or maps to a
            // detached meter — resolve a fresh live meter into the field
            reg.remove(new io.micrometer.core.instrument.Meter.Id(name, tags, null, null,
                    io.micrometer.core.instrument.Meter.Type.COUNTER));
            reg.counter(name, tags);
        }
    }

    private static void reverifyTimer(io.micrometer.core.instrument.MeterRegistry reg, String name,
                                      io.micrometer.core.instrument.Tags tags,
                                      io.micrometer.core.instrument.Timer registered) {
        io.micrometer.core.instrument.Meter found = reg.find(name).tags(tags).meter();
        if (found != registered) {
            reg.remove(new io.micrometer.core.instrument.Meter.Id(name, tags, null, null,
                    io.micrometer.core.instrument.Meter.Type.TIMER));
            reg.timer(name, tags);
        }
    }

    private static String holderKey(String jobId, String vertexId, int subtaskIndex) {
        return jobId + "|" + vertexId + "|" + subtaskIndex;
    }

    // Package-visible: S5 seam (red⑧, review R1 Minor-1 registered product diff).
    String myHolderKey() {
        return holderKey(processingTime.getId().getTag(TAG_JOB_ID),
                processingTime.getId().getTag(TAG_VERTEX_ID),
                processingTime.getId().getTag(TAG_SUBTASK));
    }

    /**
     * WI16 holder detach, upgraded by W-14 (CRA 8.41 R4-01, finding 1.1-C7-007 /
     * C10-023; plan 2534 ruling E.2): the RELEASE removes the whole meter surface —
     * every registered meter id is removed from the registry (the scrape sequence
     * disappears, aligned with the {@code EngineMetrics.releaseJob} family; the
     * pre-fix "sequence stays, reads NaN" contract is superseded — owner doc
     * synced) — and the static holder entry is dropped, so jobId churn no longer
     * leaks ~11 meters per job.
     *
     * <p>Generation-safe (review R1 Major-1): {@code computeIfAbsent} reuses the
     * SAME holder reference across rebuilds, so a stale instance releasing after a
     * rebuild is a NO-OP (the CAS fails) — the newer generation keeps its entry and
     * gauges; the live generation's release removes the entry with a
     * key+reference matched remove and reinstalls it if a rebuild grabbed the same
     * reference in between.
     */
    public void releaseHolder() {
        java.util.concurrent.atomic.AtomicReference<MicrometerStreamTaskMetrics> holder =
                TASK_HOLDERS.get(myHolderKey());
        if (holder == null || !holder.compareAndSet(this, null)) {
            // a newer generation owns the entry (or none does) — its own release
            // removes its meters; nothing to clean here
            return;
        }
        removeRegisteredMeterIds();
        String key = myHolderKey();
        TASK_HOLDERS.remove(key, holder);
        if (holder.get() != null) {
            // a rebuild grabbed the same reference between our CAS and the remove —
            // reinstall so the new generation keeps serving (generation-safe)
            TASK_HOLDERS.putIfAbsent(key, holder);
        }
    }

    /** W-14: matched removal of every meter id this instance registered. */
    private void removeRegisteredMeterIds() {
        removeMeterId(METRIC_OPERATOR_RECORDS_IN, io.micrometer.core.instrument.Meter.Type.COUNTER);
        removeMeterId(METRIC_OPERATOR_RECORDS_OUT, io.micrometer.core.instrument.Meter.Type.COUNTER);
        removeMeterId(METRIC_IO_RECORDS_CONSUMED, io.micrometer.core.instrument.Meter.Type.COUNTER);
        removeMeterId(METRIC_IO_RECORDS_EMITTED, io.micrometer.core.instrument.Meter.Type.COUNTER);
        removeMeterId(METRIC_OPERATOR_PROCESSING_TIME, io.micrometer.core.instrument.Meter.Type.TIMER);
        removeMeterId(METRIC_IO_EMIT_TIME, io.micrometer.core.instrument.Meter.Type.TIMER);
        removeMeterId(METRIC_OPERATOR_TIME_IDLE_NANOS, io.micrometer.core.instrument.Meter.Type.COUNTER);
        removeMeterId(METRIC_OPERATOR_TIME_ELAPSED_NANOS, io.micrometer.core.instrument.Meter.Type.COUNTER);
        removeMeterId(METRIC_OPERATOR_TIME_BUSY_RATIO, io.micrometer.core.instrument.Meter.Type.GAUGE);
        removeMeterId(METRIC_OPERATOR_TIME_BACKPRESSURED_RATIO, io.micrometer.core.instrument.Meter.Type.GAUGE);
        removeMeterId(METRIC_OPERATOR_TIME_IDLE_RATIO, io.micrometer.core.instrument.Meter.Type.GAUGE);
        if (watermarkGaugesRegistered) {
            removeMeterId(METRIC_OPERATOR_WATERMARK, io.micrometer.core.instrument.Meter.Type.GAUGE);
            removeMeterId(METRIC_OPERATOR_WATERMARK_CHANNEL_LAG, io.micrometer.core.instrument.Meter.Type.GAUGE);
        }
    }

    private void removeMeterId(String name, io.micrometer.core.instrument.Meter.Type type) {
        registry.remove(new io.micrometer.core.instrument.Meter.Id(name, tags, null, null, type));
    }

    private static double ratio(double numerator, double denominator) {
        return denominator <= 0 ? Double.NaN : numerator / denominator;
    }

    /**
     * WI16: binds the watermark cascading gauges to this task's input gate (holder
     * rebind pattern — repeated wiring rebinds the same meter ids). SOURCE and
     * SELF_CONTAINED roles have no input gate and never call this; before the first
     * watermark the gauges read NaN (declared sentinel, never Long.MIN_VALUE).
     */
    public void bindWatermarkGauges(io.nop.stream.core.execution.InputGate gate) {
        this.gateRef.set(gate);
        java.util.concurrent.atomic.AtomicReference<MicrometerStreamTaskMetrics> holder =
                TASK_HOLDERS.computeIfAbsent(watermarkHolderKey(),
                        k -> new java.util.concurrent.atomic.AtomicReference<>(this));
        holder.set(this);
        if (watermarkGaugesRegistered) {
            return;
        }
        watermarkGaugesRegistered = true;
        io.micrometer.core.instrument.Tags wmTags = io.micrometer.core.instrument.Tags.of(
                io.micrometer.core.instrument.Tag.of(TAG_JOB_ID,
                        processingTime.getId().getTag(TAG_JOB_ID) == null ? "unknown"
                                : processingTime.getId().getTag(TAG_JOB_ID)),
                io.micrometer.core.instrument.Tag.of(TAG_VERTEX_ID,
                        processingTime.getId().getTag(TAG_VERTEX_ID) == null ? "unknown"
                                : processingTime.getId().getTag(TAG_VERTEX_ID)),
                io.micrometer.core.instrument.Tag.of(TAG_SUBTASK,
                        processingTime.getId().getTag(TAG_SUBTASK) == null ? "unknown"
                                : processingTime.getId().getTag(TAG_SUBTASK)));
        io.micrometer.core.instrument.Gauge.builder(METRIC_OPERATOR_WATERMARK, holder,
                h -> mergedWatermarkOrNaN(h.get() == null ? null : h.get().gateRef.get()))
                .tags(wmTags)
                .register(registry);
        io.micrometer.core.instrument.Gauge.builder(METRIC_OPERATOR_WATERMARK_CHANNEL_LAG, holder,
                h -> channelLagOrNaN(h.get() == null ? null : h.get().gateRef.get()))
                .tags(wmTags)
                .register(registry);
        // Audit 2026-12-30 (metrics finding 6): a concurrent releaseHolder sweep can
        // detach these two gauges the same way it can detach the constructor meters —
        // re-verify and re-register if a sweep removed them.
        reverifyWatermarkGauge(METRIC_OPERATOR_WATERMARK, wmTags, holder,
                h -> mergedWatermarkOrNaN(h.get() == null ? null : h.get().gateRef.get()));
        reverifyWatermarkGauge(METRIC_OPERATOR_WATERMARK_CHANNEL_LAG, wmTags, holder,
                h -> channelLagOrNaN(h.get() == null ? null : h.get().gateRef.get()));
    }

    private void reverifyWatermarkGauge(String name, io.micrometer.core.instrument.Tags wmTags,
                                        java.util.concurrent.atomic.AtomicReference<MicrometerStreamTaskMetrics> holder,
                                        java.util.function.ToDoubleFunction<java.util.concurrent.atomic.AtomicReference<MicrometerStreamTaskMetrics>> valueFunction) {
        if (registry.find(name).tags(wmTags).meter() == null) {
            registry.remove(new io.micrometer.core.instrument.Meter.Id(name, wmTags, null, null,
                    io.micrometer.core.instrument.Meter.Type.GAUGE));
            io.micrometer.core.instrument.Gauge.builder(name, holder, valueFunction)
                    .tags(wmTags)
                    .register(registry);
        }
    }

    private String watermarkHolderKey() {
        // jobId included: two jobs on one process with identical vertex/subtask ids must
        // not cross-attribute watermark gauges (audit M4)
        return holderKey(
                processingTime.getId().getTag(TAG_JOB_ID) == null ? "unknown"
                        : processingTime.getId().getTag(TAG_JOB_ID),
                processingTime.getId().getTag(TAG_VERTEX_ID) == null ? "unknown"
                        : processingTime.getId().getTag(TAG_VERTEX_ID),
                processingTime.getId().getTag(TAG_SUBTASK) == null ? "unknown"
                        : processingTime.getId().getTag(TAG_SUBTASK));
    }

    private String holderKey(String jobId, String vertexId, String subtask) {
        return jobId + "|" + vertexId + "|" + subtask;
    }

    private static double mergedWatermarkOrNaN(io.nop.stream.core.execution.InputGate gate) {
        if (gate == null) {
            return Double.NaN;
        }
        long wm = gate.getCurrentWatermark();
        return wm == Long.MIN_VALUE ? Double.NaN : wm;
    }

    private static double channelLagOrNaN(io.nop.stream.core.execution.InputGate gate) {
        if (gate == null) {
            return Double.NaN;
        }
        long merged = gate.getCurrentWatermark();
        if (merged == Long.MIN_VALUE) {
            return Double.NaN;
        }
        long max = gate.getMaxActiveChannelWatermark();
        if (max == Long.MIN_VALUE) {
            return Double.NaN;
        }
        return Math.max(0L, max - merged);
    }

    @Override
    public void recordsIn(long n) {
        if (n > 0) {
            recordsIn.increment(n);
        }
    }

    @Override
    public void recordsOut(long n) {
        if (n > 0) {
            recordsOut.increment(n);
        }
    }

    @Override
    public void recordsConsumed(long n) {
        if (n > 0) {
            recordsConsumed.increment(n);
        }
    }

    @Override
    public void recordsEmitted(long n) {
        if (n > 0) {
            recordsEmitted.increment(n);
        }
    }

    @Override
    public void emitTime(long nanos) {
        if (nanos > 0) {
            // record(long, TimeUnit) — the Duration overload
            // allocated a Duration object per record on the data-plane hot path.
            emitTime.record(nanos, java.util.concurrent.TimeUnit.NANOSECONDS);
        }
    }

    @Override
    public void processingTime(long nanos) {
        if (nanos > 0) {
            processingTime.record(nanos, java.util.concurrent.TimeUnit.NANOSECONDS);
        }
    }

    @Override
    public void idleTime(long nanos) {
        if (nanos > 0) {
            idleNanos.increment(nanos);
        }
    }

    @Override
    public void elapsedTime(long nanos) {
        if (nanos > 0) {
            elapsedNanos.increment(nanos);
        }
    }
}

/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.observability.trace;

import io.nop.api.core.config.AppConfig;
import io.nop.api.core.util.SourceLocation;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import java.util.Collection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * span 摘要有界环形缓冲（observability WI13，Plan 2630；设计 §8）。
 *
 * <p>定长数组环形缓冲：record 满时覆盖最旧；synchronized 保证并发不丢不重。
 * 容量 {@code nop.span-summary.size}（缺省 4096）。仅已 close 的 span 入缓冲
 * （SimpleSpanProcessor onEnd 语义）。</p>
 */
public class SpanSummaryBuffer implements SpanExporter {
    static final SourceLocation s_loc = SourceLocation.fromClass(SpanSummaryBuffer.class);
    static final int DEFAULT_CAPACITY = 4096;

    private static final SpanSummaryBuffer DEFAULT = new SpanSummaryBuffer(defaultCapacity());

    public static SpanSummaryBuffer instance() {
        return DEFAULT;
    }

    private final SpanSummary[] ring;
    private int writePos;
    private int size;

    private static int defaultCapacity() {
        return AppConfig.varRef(s_loc, "nop.span-summary.size", Integer.class, DEFAULT_CAPACITY).get();
    }

    public SpanSummaryBuffer(int capacity) {
        if (capacity < 1)
            throw new IllegalArgumentException("capacity must be >= 1");
        this.ring = new SpanSummary[capacity];
    }

    public synchronized void record(SpanSummary summary) {
        ring[writePos] = summary;
        writePos = (writePos + 1) % ring.length;
        if (size < ring.length)
            size++;
    }

    /**
     * @return 最新优先不可变快照，最多 limit 条。
     */
    public synchronized List<SpanSummary> snapshot(int limit) {
        List<SpanSummary> ret = new ArrayList<>();
        for (int i = 0; i < size && ret.size() < limit; i++) {
            int pos = (writePos - 1 - i + ring.length * 1000) % ring.length;
            ret.add(ring[pos]);
        }
        return Collections.unmodifiableList(ret);
    }

    /**
     * 按 traceId 检索该 trace 的全部 span（环形缓冲内有界遍历）。
     *
     * @return 按 startAt 升序的不可变列表，最多 limit 条；无命中返回空列表。
     */
    public synchronized List<SpanSummary> findByTraceId(String traceId, int limit) {
        List<SpanSummary> ret = new ArrayList<>();
        if (traceId == null || traceId.isEmpty())
            return Collections.unmodifiableList(ret);
        for (int i = 0; i < size && ret.size() < limit; i++) {
            int pos = (writePos - 1 - i + ring.length * 1000) % ring.length;
            SpanSummary s = ring[pos];
            if (s != null && traceId.equals(s.getTraceId()))
                ret.add(s);
        }
        ret.sort((a, b) -> Long.compare(a.getStartAt(), b.getStartAt()));
        return Collections.unmodifiableList(ret);
    }

    public synchronized int size() {
        return size;
    }

    public synchronized void clear() {
        java.util.Arrays.fill(ring, null);
        writePos = 0;
        size = 0;
    }

    // ---- SpanExporter：从 SpanData 抽取摘要 ----

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
        for (SpanData span : spans) {
            long durationMs = (span.getEndEpochNanos() - span.getStartEpochNanos()) / 1_000_000;
            String[] errorCode = new String[1];
            String[] moduleId = new String[1];
            String[] bizMethod = new String[1];
            String[] bizObject = new String[1];
            var attributes = span.getAttributes();
            attributes.forEach((key, value) -> {
                String k = key.getKey();
                if ("errorCode".equals(k))
                    errorCode[0] = attributes.get(AttributeKey.stringKey(k));
                else if ("moduleId".equals(k))
                    moduleId[0] = attributes.get(AttributeKey.stringKey(k));
                else if ("bizMethod".equals(k))
                    bizMethod[0] = attributes.get(AttributeKey.stringKey(k));
                else if ("bizObject".equals(k))
                    bizObject[0] = attributes.get(AttributeKey.stringKey(k));
            });
            record(new SpanSummary(span.getName(), durationMs,
                    span.getStatus().getStatusCode() == io.opentelemetry.api.trace.StatusCode.ERROR,
                    moduleId[0], bizMethod[0], span.getStartEpochNanos() / 1_000_000,
                    span.getTraceId(), span.getSpanId(), span.getParentSpanId(),
                    errorCode[0], bizObject[0]));
        }
        return CompletableResultCode.ofSuccess();
    }

    @Override
    public CompletableResultCode flush() {
        return CompletableResultCode.ofSuccess();
    }

    @Override
    public CompletableResultCode shutdown() {
        return CompletableResultCode.ofSuccess();
    }

    /** span 摘要不可变条目。 */
    public static final class SpanSummary {
        private final String name;
        private final long durationMs;
        private final boolean error;
        private final String moduleId;
        private final String bizMethod;
        private final long startAt;
        private final String traceId;
        private final String spanId;
        private final String parentSpanId;
        private final String errorCode;
        private final String bizObject;

        /**
         * 兼容构造器（R1.3 前调用方）：id 与 errorCode/bizObject 字段为空。
         */
        public SpanSummary(String name, long durationMs, boolean error,
                           String moduleId, String bizMethod, long startAt) {
            this(name, durationMs, error, moduleId, bizMethod, startAt, null, null, null, null, null);
        }

        public SpanSummary(String name, long durationMs, boolean error,
                           String moduleId, String bizMethod, long startAt,
                           String traceId, String spanId, String parentSpanId,
                           String errorCode, String bizObject) {
            this.name = name;
            this.durationMs = durationMs;
            this.error = error;
            this.moduleId = moduleId;
            this.bizMethod = bizMethod;
            this.startAt = startAt;
            this.traceId = traceId;
            this.spanId = spanId;
            this.parentSpanId = parentSpanId;
            this.errorCode = errorCode;
            this.bizObject = bizObject;
        }

        public String getName() { return name; }
        public long getDurationMs() { return durationMs; }
        public boolean isError() { return error; }
        public String getModuleId() { return moduleId; }
        public String getBizMethod() { return bizMethod; }
        public long getStartAt() { return startAt; }
        public String getTraceId() { return traceId; }
        public String getSpanId() { return spanId; }
        public String getParentSpanId() { return parentSpanId; }
        public String getErrorCode() { return errorCode; }
        public String getBizObject() { return bizObject; }
    }
}

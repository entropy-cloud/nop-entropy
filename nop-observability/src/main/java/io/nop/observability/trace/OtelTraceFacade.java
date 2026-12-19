/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.observability.trace;

import io.nop.api.core.config.AppConfig;
import io.nop.api.core.trace.NoopTraceFacade;
import io.nop.api.core.trace.TraceFacade;
import io.nop.api.core.trace.TraceScope;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.samplers.Sampler;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 门面 {@link TraceFacade} 的 OTel-backed 实现（roadmap WI2，Plan 2620）。
 *
 * <p>tracer 解析顺序（设计 §3.2，惰性一次性）：</p>
 * <ol>
 *   <li>{@code GlobalOpenTelemetry.get()} 已被运行时（quarkus-opentelemetry / micrometer-tracing
 *       bridge-otel）初始化为 recording 实例 → 复用之；</li>
 *   <li>否则自建最小 {@link OpenTelemetrySdk}（采样可配，无 exporter——exporter 归 WI15）；</li>
 *   <li>OTel 完全不可用（探测 span 非 recording 且自建失败）→ 委托 no-op 门面（退化不低于 Plan 2616）。</li>
 * </ol>
 *
 * <p>traceId 读序：OTel Span current context 有效值 → no-op 门面局部生成器当前值。</p>
 */
public final class OtelTraceFacade implements TraceFacade {
    public static final String INSTRUMENTATION_NAME = "nop-observability";

    static final String CFG_SAMPLER = "nop.trace.sampler";
    static final String CFG_SAMPLER_ARG = "nop.trace.sampler.arg";
    static final String SAMPLER_PARENT_ALWAYS_ON = "parentbased_always_on";
    static final String SAMPLER_PARENT_RATIO = "parentbased_traceidratio";

    private final AtomicReference<Tracer> tracerRef = new AtomicReference<>();
    // OTel 完全不可用时的退化实现（与全局 no-op 默认同实例）
    private volatile boolean degradedToNoop;

    OtelTraceFacade() {
    }

    /**
     * 仅供同包测试注入确定性 OpenTelemetry 实例（跳过全局探测/自建链路）。非公共契约。
     */
    OtelTraceFacade(OpenTelemetry otel) {
        tracerRef.set(otel.getTracer(INSTRUMENTATION_NAME));
    }

    @Override
    public TraceScope startSpan(String name, Map<String, Object> attributes) {
        Tracer tracer = tracer();
        if (tracer == null) {
            // 退化路径：局部生成器语义与 no-op 默认完全一致
            return NoopTraceFacade.INSTANCE.startSpan(name, attributes);
        }
        SpanBuilder builder = tracer.spanBuilder(name).setSpanKind(SpanKind.INTERNAL);
        if (attributes != null && !attributes.isEmpty()) {
            for (Map.Entry<String, Object> entry : attributes.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null)
                    builder.setAttribute(entry.getKey(), String.valueOf(entry.getValue()));
            }
        }
        Span span = builder.startSpan();
        Scope scope = span.makeCurrent();
        return new OtelTraceScope(new OtelTraceSpan(name, span, attributes), scope);
    }

    @Override
    public String currentTraceId() {
        if (degradedToNoop)
            return NoopTraceFacade.INSTANCE.currentTraceId();
        Span current = Span.current();
        if (current.getSpanContext().isValid())
            return current.getSpanContext().getTraceId();
        // OTel 无活动 span 时回落到局部生成器当前值（设计 §3.2 读序）
        return NoopTraceFacade.peekTraceId();
    }

    /**
     * 惰性解析 tracer（一次性）。探测 span 仅在首次解析时创建，不在热路径。
     */
    private Tracer tracer() {
        Tracer tracer = tracerRef.get();
        if (tracer != null)
            return degradedToNoop ? null : tracer;
        synchronized (this) {
            if (tracerRef.get() != null)
                return degradedToNoop ? null : tracerRef.get();
            Tracer resolved = resolveTracer();
            if (resolved == null) {
                degradedToNoop = true;
                return null;
            }
            tracerRef.set(resolved);
            return resolved;
        }
    }

    /**
     * 解析顺序见类 javadoc。返回 null 表示 OTel 不可用，需退化 no-op。
     */
    private Tracer resolveTracer() {
        // 1) 运行时全局 OTel（quarkus 扩展 / bridge-otel 已初始化）
        try {
            OpenTelemetry global = GlobalOpenTelemetry.get();
            if (isRecording(global)) {
                return global.getTracer(INSTRUMENTATION_NAME);
            }
        } catch (Throwable t) {
            // GlobalOpenTelemetry 自动装配失败等：走自建路径
        }

        // 2) 自建最小 SDK（采样可配，无 exporter——exporter 归 WI15）
        try {
            SdkTracerProvider provider = SdkTracerProvider.builder()
                    .setSampler(buildSampler())
                    .build();
            OpenTelemetrySdk sdk = OpenTelemetrySdk.builder()
                    .setTracerProvider(provider)
                    .build();
            return sdk.getTracer(INSTRUMENTATION_NAME);
        } catch (Throwable t) {
            return null;
        }
    }

    static boolean isRecording(OpenTelemetry otel) {
        try {
            return otel.getTracer(INSTRUMENTATION_NAME)
                    .spanBuilder("nop-trace-facade-probe")
                    .startSpan()
                    .isRecording();
        } catch (Throwable t) {
            return false;
        }
    }

    static Sampler buildSampler() {
        String sampler = AppConfig.var(CFG_SAMPLER, SAMPLER_PARENT_ALWAYS_ON);
        if (SAMPLER_PARENT_RATIO.equalsIgnoreCase(sampler)) {
            double ratio = parseRatio(AppConfig.var(CFG_SAMPLER_ARG, "1.0"));
            return Sampler.parentBased(Sampler.traceIdRatioBased(ratio));
        }
        return Sampler.parentBased(Sampler.alwaysOn());
    }

    static double parseRatio(String raw) {
        try {
            double v = Double.parseDouble(raw.trim());
            return Math.max(0.0, Math.min(1.0, v));
        } catch (NumberFormatException e) {
            return 1.0;
        }
    }
}

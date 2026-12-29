/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.observability.trace;

import io.nop.api.core.config.AppConfig;
import io.nop.api.core.trace.ITraceSpan;
import io.nop.api.core.trace.TraceIds;
import io.nop.api.core.trace.NoopTraceFacade;
import io.nop.api.core.util.SourceLocation;
import io.nop.api.core.trace.TraceFacade;
import io.nop.api.core.trace.TraceScope;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.baggage.Baggage;
import io.opentelemetry.api.baggage.BaggageBuilder;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.context.propagation.TextMapPropagator;
import io.opentelemetry.context.propagation.TextMapSetter;
import io.opentelemetry.api.baggage.propagation.W3CBaggagePropagator;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporter;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.opentelemetry.sdk.trace.samplers.Sampler;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 门面 {@link TraceFacade} 的 OTel-backed 实现（roadmap WI2/WI3，Plan 2620/2621）。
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
 *
 * <p>传播（WI3）：入站 {@code extractFromHeaders} 经 W3C propagator 解析 {@code traceparent}
 * （+{@code baggage}）建 child span current；出站 {@code injectToHeaders} 写 {@code traceparent}
 * 与白名单内 baggage（{@code nop.trace.baggage.allowed-keys}，总长上限 4KiB，超限保留
 * traceparent 丢弃 baggage）。header 名大小写不敏感、List 值解包、多 traceparent → 非法 → 新 root。</p>
 */
public final class OtelTraceFacade implements TraceFacade {
    static final SourceLocation s_loc = SourceLocation.fromClass(OtelTraceFacade.class);
    static final Logger LOG = LoggerFactory.getLogger(OtelTraceFacade.class);
    public static final String INSTRUMENTATION_NAME = "nop-observability";

    static final String CFG_SAMPLER = "nop.trace.sampler";
    static final String CFG_SAMPLER_ARG = "nop.trace.sampler.arg";
    static final String CFG_BAGGAGE_ALLOWED_KEYS = "nop.trace.baggage.allowed-keys";
    static final String DEFAULT_BAGGAGE_KEYS = "tenantId,userId";
    static final String SAMPLER_PARENT_ALWAYS_ON = "parentbased_always_on";
    static final String SAMPLER_PARENT_RATIO = "parentbased_traceidratio";
    static final String CFG_OTLP_ENABLED = "nop.trace.otlp.enabled";
    static final String CFG_OTLP_ENDPOINT = "nop.trace.otlp.endpoint";
    static final String CFG_OTLP_EXPORT_TIMEOUT = "nop.trace.otlp.export-timeout";
    static final String DEFAULT_OTLP_ENDPOINT = "http://localhost:4317";
    static final long DEFAULT_OTLP_EXPORT_TIMEOUT_MS = 2000;
    static final int MAX_PROPAGATION_HEADERS_BYTES = 4 * 1024;

    private final AtomicReference<OpenTelemetry> otelRef = new AtomicReference<>();
    // OTel 完全不可用时的退化实现（与全局 no-op 默认同实例）
    private volatile boolean degradedToNoop;
    // 退化原因只 warn 一次（可诊断但不刷屏）
    private volatile boolean loggedDegraded;
    // 仅自建 SDK 路径持有的 provider：close() 时 shutdown（复用全局 OTel 时不拥有，不 shutdown）
    private volatile SdkTracerProvider ownedProvider;

    OtelTraceFacade() {
    }

    /**
     * 公共工厂：创建基于自建 SDK/全局复用解析链的 OTel 门面实例（供高级装配场景，
     * 如非 IoC 环境的注册；常规路径经 {@code OtelTraceFacadeRegistrar}）。
     */
    public static OtelTraceFacade create() {
        return new OtelTraceFacade();
    }

    /**
     * 仅供测试注入确定性 OpenTelemetry 实例（跳过全局探测/自建链路）。
     * 非常规装配契约——生产路径经 {@code OtelTraceFacadeRegistrar} / {@link #create()}。
     */
    public static OtelTraceFacade forTesting(OpenTelemetry otel) {
        OtelTraceFacade facade = new OtelTraceFacade();
        facade.otelRef.set(otel);
        return facade;
    }

    private OpenTelemetry otel() {
        OpenTelemetry otel = otelRef.get();
        if (otel != null)
            return otel;
        synchronized (this) {
            if (otelRef.get() != null)
                return otelRef.get();
            OpenTelemetry resolved = resolveOtel();
            if (resolved == null) {
                degradedToNoop = true;
                if (!loggedDegraded) {
                    loggedDegraded = true;
                    LOG.warn("nop.warn.otel.degrade-to-noop: OTel unavailable, trace facade degrades to no-op");
                }
                return null;
            }
            otelRef.set(resolved);
            return resolved;
        }
    }

    private Tracer tracer() {
        OpenTelemetry otel = otel();
        return otel == null ? null : otel.getTracer(INSTRUMENTATION_NAME);
    }

    /**
     * 解析顺序见类 javadoc。返回 null 表示 OTel 不可用，需退化 no-op。
     */
    private OpenTelemetry resolveOtel() {
        // 1) 运行时全局 OTel（quarkus 扩展 / bridge-otel 已初始化）
        try {
            OpenTelemetry global = GlobalOpenTelemetry.get();
            if (isRecording(global)) {
                // F-kernel-observability-10 已知限制：复用运行时全局 OTel（Quarkus 部署形态）
                // 分支下无法附加 SpanSummaryBuffer——OTel 1.55+ 的 SdkTracerProvider 已移除
                // addSpanProcessor（只能在 builder 构建期挂接，全局实例不可重建），该形态下
                // DevTraceBizModel.spanSummaries 恒为空（span 摘要观测仅自建 SDK 路径可用）。
                return global;
            }
        } catch (Throwable t) {
            // F-kernel-observability-09：退化原因可诊断（GlobalOpenTelemetry 自动装配失败等）
            LOG.warn("nop.warn.otel.global-resolve-failed: global OpenTelemetry probe failed, fallback to self-built SDK", t);
        }

        // 2) 自建最小 SDK（采样可配；OTLP exporter 开关化配置，异步批处理导出）
        try {
            return buildSdkForTesting(otlpExporter());
        } catch (Throwable t) {
            return null;
        }
    }

    private SpanExporter otlpExporter() {
        // observability WI15（Plan 2631）：OTLP exporter 开关化配置（部署面）
        if (!AppConfig.varRef(s_loc, CFG_OTLP_ENABLED, Boolean.class, false).get())
            return null;
        String endpoint = AppConfig.var(CFG_OTLP_ENDPOINT, DEFAULT_OTLP_ENDPOINT);
        long timeoutMs = AppConfig.varRef(s_loc, CFG_OTLP_EXPORT_TIMEOUT, Long.class,
                DEFAULT_OTLP_EXPORT_TIMEOUT_MS).get();
        return OtlpGrpcSpanExporter.builder()
                .setEndpoint(endpoint)
                .setTimeout(Duration.ofMillis(timeoutMs))
                .build();
    }

    /**
     * 释放自建 SDK 资源（SdkTracerProvider shutdown，仅自建实例）。
     * 容器 destroy（{@code OtelTraceFacadeRegistrar}）与高级装配场景调用；
     * 复用运行时全局 OTel 时本门面不拥有 provider，close 为空操作。
     */
    public void close() {
        SdkTracerProvider provider = ownedProvider;
        ownedProvider = null;
        if (provider != null)
            provider.shutdown();
    }

    /**
     * 测试注入接缝（plan 2651 Phase 1）：以给定 OTLP exporter 构建自建 SDK
     * 并接线到本 facade（生产路径 exporter 由 {@link #otlpExporter()} 按配置构造）。
     *
     * <p>失败隔离契约（F-02）：OTLP 导出经 {@link BatchSpanProcessor} 异步批处理，
     * span end 不在业务线程同步 export；exporter 阻塞/不可达不影响业务线程。
     */
    OpenTelemetrySdk buildSdkForTesting(SpanExporter otlpExporter) {
        var providerBuilder = SdkTracerProvider.builder()
                .setSampler(buildSampler())
                .addSpanProcessor(SimpleSpanProcessor.create(SpanSummaryBuffer.instance()));
        if (otlpExporter != null) {
            providerBuilder.addSpanProcessor(BatchSpanProcessor.builder(otlpExporter)
                    .setExporterTimeout(Duration.ofMillis(AppConfig.varRef(s_loc,
                            CFG_OTLP_EXPORT_TIMEOUT, Long.class, DEFAULT_OTLP_EXPORT_TIMEOUT_MS).get()))
                    .build());
        }
        SdkTracerProvider provider = providerBuilder.build();
        ownedProvider = provider;
        OpenTelemetrySdk sdk = OpenTelemetrySdk.builder()
                .setTracerProvider(provider)
                .build();
        otelRef.set(sdk);
        return sdk;
    }

    static boolean isRecording(OpenTelemetry otel) {
        try {
            Span probe = otel.getTracer(INSTRUMENTATION_NAME)
                    .spanBuilder("nop-trace-facade-probe")
                    .startSpan();
            try {
                return probe.isRecording();
            } finally {
                // F-kernel-observability-09：探测 span 必须 end，复用全局 SDK 时避免泄漏
                // 一个未结束的 sampled span
                probe.end();
            }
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

    /**
     * W3C Trace Context + Baggage 组合 propagator（设计 §4：线上协议仅 W3C）。
     * 显式组合而非依赖 SDK 默认（裸 SdkOpenTelemetry 默认 propagator 为 noop）。
     */
    static TextMapPropagator propagator() {
        return TextMapPropagator.composite(
                W3CTraceContextPropagator.getInstance(),
                W3CBaggagePropagator.getInstance());
    }

    static double parseRatio(String raw) {
        try {
            double v = Double.parseDouble(raw.trim());
            return Math.max(0.0, Math.min(1.0, v));
        } catch (NumberFormatException e) {
            return 1.0;
        }
    }

    // ==================== TraceFacade ====================

    @Override
    public TraceScope startSpan(String name, Map<String, Object> attributes) {
        Tracer tracer = tracer();
        if (tracer == null) {
            // 退化路径：局部生成器语义与 no-op 默认完全一致
            return NoopTraceFacade.INSTANCE.startSpan(name, attributes);
        }
        Map<String, Object> effective = attributes == null ? new HashMap<>() : new HashMap<>(attributes);
        String requestId = TraceAttributes.currentRequestId();
        if (requestId != null && !effective.containsKey(TraceAttributes.ATTR_REQUEST_ID))
            effective.put(TraceAttributes.ATTR_REQUEST_ID, requestId);
        SpanBuilder builder = tracer.spanBuilder(name).setSpanKind(SpanKind.INTERNAL);
        if (!effective.isEmpty()) {
            for (Map.Entry<String, Object> entry : effective.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null)
                    builder.setAttribute(entry.getKey(), String.valueOf(entry.getValue()));
            }
        }
        Span span = builder.startSpan();
        Scope scope = span.makeCurrent();
        return new OtelTraceScope(new OtelTraceSpan(name, span, effective), scope);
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

    @Override
    public TraceScope attachTraceId(String traceId) {
        if (traceId == null)
            return NoopTraceFacade.INSTANCE.attachTraceId(null);
        // 跨线程视图恢复（设计 §9.6）：以远端 parent 形态恢复 traceId 上下文。
        // spanId 为合成值（恢复场景无原始 spanId），worker 内新建 span 会挂到合成
        // parent——traceId 正确、父 span 链路近似，javadoc 契约见 TraceFacade。
        io.opentelemetry.api.trace.SpanContext remote = io.opentelemetry.api.trace.SpanContext
                .createFromRemoteParent(traceId, TraceIds.newSpanId(),
                        io.opentelemetry.api.trace.TraceFlags.getSampled(),
                        io.opentelemetry.api.trace.TraceState.getDefault());
        Scope scope = Span.wrap(remote).makeCurrent();
        return new TraceScope() {
            @Override
            public ITraceSpan getSpan() {
                return null;
            }

            @Override
            public String getTraceId() {
                return traceId;
            }

            @Override
            public void close() {
                scope.close();
            }
        };
    }

    @Override
    public String currentSpanId() {
        if (degradedToNoop)
            return NoopTraceFacade.peekSpanId();
        Span current = Span.current();
        if (current.getSpanContext().isValid())
            return current.getSpanContext().getSpanId();
        return NoopTraceFacade.peekSpanId();
    }

    @Override
    public TraceScope captureScope() {
        if (degradedToNoop)
            return NoopTraceFacade.INSTANCE.captureScope();
        return new OtelContextSnapshot(Context.current());
    }

    @Override
    public TraceScope resumeScope(TraceScope captured) {
        if (!(captured instanceof OtelContextSnapshot) || otel() == null)
            return attachTraceId(captured == null ? null : captured.getTraceId());
        OtelContextSnapshot snapshot = (OtelContextSnapshot) captured;
        Scope scope = snapshot.context.makeCurrent();
        return new OtelResumedScope(snapshot, scope);
    }

    @Override
    public TraceScope extractFromHeaders(Map<String, Object> headers) {
        Span hostSpan = Span.current();
        if (hostSpan.getSpanContext().isValid()) {
            // 复用宿主/上游当前 SERVER span；requestId 必须在 span 结束前写到该 span 上。
            String requestId = TraceAttributes.currentRequestId();
            if (requestId != null)
                hostSpan.setAttribute(TraceAttributes.ATTR_REQUEST_ID, requestId);
            return captureScope();
        }
        if (headers == null)
            return NoopTraceFacade.INSTANCE.extractFromHeaders(null);
        OpenTelemetry otel = otel();
        if (otel == null)
            return NoopTraceFacade.INSTANCE.extractFromHeaders(headers);
        Tracer tracer = otel.getTracer(INSTRUMENTATION_NAME);
        Context extracted = propagator().extract(Context.root(), headers, HeadersGetter.INSTANCE);
        String requestId = TraceAttributes.currentRequestId();
        Span span = tracer.spanBuilder("trace-context")
                .setParent(extracted)
                .setSpanKind(SpanKind.INTERNAL)
                .startSpan();
        if (requestId != null)
            span.setAttribute(TraceAttributes.ATTR_REQUEST_ID, requestId);
        // 入站 baggage（propagator 已并入 extracted）随 current context 存续
        Scope scope = extracted.with(span).makeCurrent();
        Map<String, Object> attrs = requestId == null ? null
                : java.util.Collections.singletonMap(TraceAttributes.ATTR_REQUEST_ID, requestId);
        return new OtelTraceScope(new OtelTraceSpan("trace-context", span, attrs), scope);
    }

    @Override
    public String currentTraceparent() {
        Span current = Span.current();
        io.opentelemetry.api.trace.SpanContext sc = current.getSpanContext();
        if (!sc.isValid())
            return null;
        // 显式 W3C 格式（SpanContext.toString 不保证 traceparent 形态）
        return "00-" + sc.getTraceId() + "-" + sc.getSpanId() + "-" + sc.getTraceFlags().asHex();
    }

    @Override
    public void injectToHeaders(Map<String, List<String>> headers) {
        if (headers == null)
            return;
        OpenTelemetry otel = otel();
        if (otel == null)
            return; // 有意空操作：no-op 退化不跨进程传播
        Context current = Context.current();
        // baggage 白名单过滤 + 4KiB 总长上限（超限保留 traceparent、丢弃 baggage）
        Context injectContext = filterBaggage(current);
        propagator().inject(injectContext, headers, HeadersSetter.INSTANCE);
        // 确定性兜底：propagator 未写入（如运行时自定义 propagator 组合）时按当前 span
        // 显式补 traceparent，保证「注入后存在可解析 traceparent」契约成立
        if (!headers.containsKey("traceparent")) {
            String tp = currentTraceparent();
            if (tp != null)
                HeadersSetter.INSTANCE.set(headers, "traceparent", tp);
        }
    }

    /**
     * 出站 baggage 白名单过滤（设计 §4：仅平台键经显式允许）+ 总长上限。
     */
    private Context filterBaggage(Context current) {
        Baggage baggage = Baggage.fromContext(current);
        if (baggage.isEmpty())
            return current;
        String allowed = AppConfig.var(CFG_BAGGAGE_ALLOWED_KEYS, DEFAULT_BAGGAGE_KEYS);
        Map<String, Boolean> whitelist = new HashMap<>();
        for (String key : allowed.split(",")) {
            String k = key.trim();
            if (!k.isEmpty())
                whitelist.put(k, Boolean.TRUE);
        }
        // 契约裁定（plan 2651）：空白名单 = 不允许任何键出站 → 不注入 baggage（保留 traceparent）
        if (whitelist.isEmpty())
            return Baggage.empty().storeInContext(current);
        Map<String, String> filtered = new LinkedHashMap<>();
        baggage.forEach((key, entry) -> {
            if (!whitelist.containsKey(key))
                return;
            filtered.put(key, entry.getValue());
        });
        // 契约裁定（plan 2651）：合规集为空 → 不注入 baggage
        if (filtered.isEmpty())
            return Baggage.empty().storeInContext(current);
        // 上限约束最终序列化总长（同键去重后）：超限整段丢弃，保留 traceparent
        int total = 0;
        for (Map.Entry<String, String> entry : filtered.entrySet()) {
            total += entry.getKey().length() + entry.getValue().length() + 3; // '=' 与 '; ' 分隔
        }
        // 契约裁定（plan 2651）：超限整段丢弃 baggage、保留 traceparent
        if (total > MAX_PROPAGATION_HEADERS_BYTES)
            return Baggage.empty().storeInContext(current);
        BaggageBuilder builder = Baggage.builder();
        filtered.forEach(builder::put);
        return builder.build().storeInContext(current);
    }

    /**
     * 完整 OTel Context 的快照句柄：close/detach 不改线程状态，也不能结束被捕获 span。
     */
    static final class OtelContextSnapshot implements TraceScope {
        final Context context;
        final ITraceSpan span;

        OtelContextSnapshot(Context context) {
            this.context = context;
            Span current = Span.fromContext(context);
            this.span = new OtelTraceSpan("captured-context", current, null, false);
        }

        @Override
        public ITraceSpan getSpan() {
            return span;
        }

        @Override
        public String getTraceId() {
            return span.getTraceId();
        }

        @Override
        public void close() {
            // 快照句柄不触碰任何线程状态，也不结束被捕获 span
        }

        @Override
        public void detach() {
            // 同名契约：无绑定可解除
        }
    }

    /**
     * 在目标线程恢复完整 Context 的作用域；close 只还原线程 current，不结束快照中的 span。
     */
    static final class OtelResumedScope implements TraceScope {
        private final OtelContextSnapshot snapshot;
        private Scope scope;

        OtelResumedScope(OtelContextSnapshot snapshot, Scope scope) {
            this.snapshot = snapshot;
            this.scope = scope;
        }

        @Override
        public ITraceSpan getSpan() {
            return snapshot.getSpan();
        }

        @Override
        public String getTraceId() {
            return snapshot.getTraceId();
        }

        @Override
        public void close() {
            if (scope != null) {
                scope.close();
                scope = null;
            }
        }

        @Override
        public void detach() {
            close();
        }
    }

    /**
     * {@code Map<String,Object>} 载体访问器：key 大小写不敏感（统一 lower-case 归一），
     * List 值取第一个；多个 traceparent 值的场景由 OTel propagator 按 W3C 规则判非法。
     */
    static final class HeadersGetter implements TextMapGetter<Map<String, Object>> {
        static final HeadersGetter INSTANCE = new HeadersGetter();

        @Override
        public Iterable<String> keys(Map<String, Object> carrier) {
            return carrier.keySet();
        }

        @Override
        public String get(Map<String, Object> carrier, String key) {
            if (carrier == null || key == null)
                return null;
            Object value = carrier.get(key);
            if (value == null) {
                // 大小写归一兜底
                for (Map.Entry<String, Object> entry : carrier.entrySet()) {
                    if (key.equalsIgnoreCase(entry.getKey())) {
                        value = entry.getValue();
                        break;
                    }
                }
            }
            if (value == null)
                return null;
            if (value instanceof List) {
                List<?> list = (List<?>) value;
                // 多个 traceparent 值 → W3C 规则非法 → 返回 null（等价缺失）→ 提取侧新建 root
                if (list.size() != 1)
                    return null;
                Object first = list.get(0);
                return first == null ? null : String.valueOf(first);
            }
            return String.valueOf(value);
        }
    }

    /**
     * {@code Map<String,List<String>>} 出站载体写入器。
     */
    static final class HeadersSetter implements TextMapSetter<Map<String, List<String>>> {
        static final HeadersSetter INSTANCE = new HeadersSetter();

        @Override
        public void set(Map<String, List<String>> carrier, String key, String value) {
            if (carrier == null || key == null || value == null)
                return;
            carrier.put(key, java.util.Collections.singletonList(value));
        }
    }
}

/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.flow.equivalence;

import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.stream.core.assembly.AssemblyContext;
import io.nop.stream.core.common.functions.SinkFunction;
import io.nop.stream.core.common.functions.source.SourceFunction;
import io.nop.stream.core.environment.StreamExecutionEnvironment;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.flow.assembly.IrStreamLauncher;
import io.nop.stream.flow.builder.InMemoryBeanFunctionResolver;
import io.nop.stream.flow.builder.StreamModelDslBuilder;
import io.nop.stream.flow.model.StreamModel;
import io.nop.xlang.xdsl.DslModelParser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ACTUAL_TYPE;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_BEAN_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_EXPECTED_TYPE;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_BEAN_NOT_FOUND;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_BEAN_TYPE_MISMATCH;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Dual-path runtime equivalence test harness (plan 2599, contract owner:
 * {@code ai-dev/design/nop-stream/dual-path-equivalence-design.md}).
 *
 * <p>Executes the <b>same</b> XDSL {@link XNode} model end-to-end on both build paths:
 * <ul>
 *   <li><b>Path A</b>: {@link DslModelParser} → {@link StreamModelDslBuilder#of(StreamModel, io.nop.stream.flow.builder.BeanFunctionResolver)}
 *       → {@code build()} (which creates its own isolated {@link StreamExecutionEnvironment#createTestEnvironment()})
 *       → {@code execute(jobName + "-pathA")}.</li>
 *   <li><b>Path B</b>: {@link DslModelParser} → 5-arg compiled-model
 *       {@link IrStreamLauncher#launch(String, XNode, StreamModel, AssemblyContext, StreamExecutionEnvironment)}
 *       on a separate {@link StreamExecutionEnvironment#createTestEnvironment()}.</li>
 * </ul>
 *
 * <p>Isolation guarantees (§3.3 of the contract):
 * <ol>
 *   <li>Separate single-use {@code StreamExecutionEnvironment} per path.</li>
 *   <li>Cloned {@link XNode} + freshly parsed {@link StreamModel} per path.</li>
 *   <li>Every registered bean (in-memory sources, sinks, stateful UDFs) is instantiated
 *       freshly per path via {@link Supplier} factories — no cursor exhaustion and no
 *       cross-path sink contamination.</li>
 *   <li>Deterministic event-time emission helpers ({@link #registerEventTimeSource}) and
 *       explicit {@code watermarkInterval="0"} eliminate wall-clock timer drift.</li>
 * </ol>
 */
public final class DualPathEquivalenceHarness {

    public static final String XDEF_ATTRS =
            "x:schema=\"/nop/schema/stream/stream.xdef\" xmlns:x=\"/nop/schema/xdsl.xdef\"";

    private static final List<Object> XPL_SINK_BUFFER =
            Collections.synchronizedList(new ArrayList<>());

    private final Map<String, Supplier<Object>> beanFactories = new LinkedHashMap<>();
    private final Map<String, Function<Object, Object>> sinkNormalizers = new LinkedHashMap<>();

    public static DualPathEquivalenceHarness create() {
        return new DualPathEquivalenceHarness();
    }

    /**
     * Static sink capture hook callable from inline XPL {@code <sink><source>} scripts.
     * Cleared and snapshotted independently for Path A and Path B runs.
     */
    public static void recordXplSink(Object value) {
        XPL_SINK_BUFFER.add(value);
    }

    public static String streamXml(String rootAttrs, String body) {
        String extra = (rootAttrs == null || rootAttrs.isBlank()) ? "" : " " + rootAttrs.trim();
        return "<stream " + XDEF_ATTRS + extra + ">" + body + "</stream>";
    }

    public DualPathEquivalenceHarness registerBean(String beanName, Supplier<Object> factory) {
        beanFactories.put(beanName, factory);
        return this;
    }

    public <T> DualPathEquivalenceHarness registerSource(String beanName, List<T> items) {
        List<T> snapshot = List.copyOf(items);
        return registerBean(beanName, () -> boundedSource(snapshot));
    }

    public <T> DualPathEquivalenceHarness registerEventTimeSource(
            String beanName, List<T> items, ToLongFunction<T> tsExtractor, boolean emitEndWatermark) {
        List<T> snapshot = List.copyOf(items);
        return registerBean(beanName, () -> eventTimeSource(snapshot, tsExtractor, emitEndWatermark));
    }

    public DualPathEquivalenceHarness registerSink(String beanName) {
        return registerSink(beanName, Function.identity());
    }

    public DualPathEquivalenceHarness registerSink(String beanName, Function<Object, Object> normalizer) {
        sinkNormalizers.put(beanName, normalizer);
        return this;
    }

    public DualPathResult run(String jobName, String streamXml) throws Exception {
        XNode streamNode = XNodeParser.instance().parseFromText(null, streamXml);
        return run(jobName, streamNode);
    }

    public DualPathResult run(String jobName, XNode streamNode) throws Exception {
        SinglePathOutcome outcomeA = runPathA(jobName, streamNode);
        SinglePathOutcome outcomeB = runPathB(jobName, streamNode);
        return new DualPathResult(
                outcomeA.sinks, outcomeB.sinks,
                outcomeA.xplSink, outcomeB.xplSink,
                outcomeA.env, outcomeB.env);
    }

    public SinglePathOutcome runPathA(String jobName, XNode streamNode) throws Exception {
        XPL_SINK_BUFFER.clear();
        XNode nodeA = streamNode.cloneInstance();
        StreamModel modelA = (StreamModel) new DslModelParser().parseFromNode(nodeA);

        InMemoryBeanFunctionResolver resolverA = new InMemoryBeanFunctionResolver();
        for (Map.Entry<String, Supplier<Object>> en : beanFactories.entrySet()) {
            resolverA.register(en.getKey(), en.getValue().get());
        }
        Map<String, List<Object>> sinksA = new LinkedHashMap<>();
        for (Map.Entry<String, Function<Object, Object>> en : sinkNormalizers.entrySet()) {
            List<Object> buf = Collections.synchronizedList(new ArrayList<>());
            sinksA.put(en.getKey(), buf);
            Function<Object, Object> norm = en.getValue();
            resolverA.register(en.getKey(), (SinkFunction<Object>) v -> buf.add(norm.apply(v)));
        }

        StreamExecutionEnvironment envA = StreamModelDslBuilder.of(modelA, resolverA).build();
        envA.execute(jobName + "-pathA");
        List<Object> xplOut = new ArrayList<>(XPL_SINK_BUFFER);
        XPL_SINK_BUFFER.clear();
        return new SinglePathOutcome(copySinkLists(sinksA), xplOut, envA);
    }

    public SinglePathOutcome runPathB(String jobName, XNode streamNode) throws Exception {
        XPL_SINK_BUFFER.clear();
        XNode nodeB = streamNode.cloneInstance();
        StreamModel modelB = (StreamModel) new DslModelParser().parseFromNode(nodeB);

        Map<String, Object> beansB = new LinkedHashMap<>();
        for (Map.Entry<String, Supplier<Object>> en : beanFactories.entrySet()) {
            beansB.put(en.getKey(), en.getValue().get());
        }
        Map<String, List<Object>> sinksB = new LinkedHashMap<>();
        for (Map.Entry<String, Function<Object, Object>> en : sinkNormalizers.entrySet()) {
            List<Object> buf = Collections.synchronizedList(new ArrayList<>());
            sinksB.put(en.getKey(), buf);
            Function<Object, Object> norm = en.getValue();
            beansB.put(en.getKey(), (SinkFunction<Object>) v -> buf.add(norm.apply(v)));
        }

        AssemblyContext ctxB = new AssemblyContext((ref, expectedType) -> {
            Object bean = beansB.get(ref);
            if (bean == null) {
                throw new StreamException(ERR_STREAM_BEAN_NOT_FOUND)
                        .param(ARG_BEAN_NAME, ref);
            }
            if (!expectedType.isInstance(bean)) {
                throw new StreamException(ERR_STREAM_BEAN_TYPE_MISMATCH)
                        .param(ARG_BEAN_NAME, ref)
                        .param(ARG_EXPECTED_TYPE, expectedType.getName())
                        .param(ARG_ACTUAL_TYPE, bean.getClass().getName());
            }
            return bean;
        });

        StreamExecutionEnvironment envB = StreamExecutionEnvironment.createTestEnvironment();
        IrStreamLauncher.launch(jobName + "-pathB", nodeB, modelB, ctxB, envB);
        List<Object> xplOut = new ArrayList<>(XPL_SINK_BUFFER);
        XPL_SINK_BUFFER.clear();
        return new SinglePathOutcome(copySinkLists(sinksB), xplOut, envB);
    }

    private static Map<String, List<Object>> copySinkLists(Map<String, List<Object>> raw) {
        Map<String, List<Object>> copy = new LinkedHashMap<>();
        for (Map.Entry<String, List<Object>> en : raw.entrySet()) {
            synchronized (en.getValue()) {
                copy.put(en.getKey(), new ArrayList<>(en.getValue()));
            }
        }
        return copy;
    }

    public static <T> SourceFunction<T> boundedSource(List<T> items) {
        return new SourceFunction<T>() {
            private static final long serialVersionUID = 1L;

            @Override
            public void run(SourceContext<T> ctx) {
                for (T item : items) {
                    ctx.collect(item);
                }
            }

            @Override
            public void cancel() {
            }
        };
    }

    public static <T> SourceFunction<T> eventTimeSource(
            List<T> items, ToLongFunction<T> tsExtractor, boolean emitEndWatermark) {
        return new SourceFunction<T>() {
            private static final long serialVersionUID = 1L;

            @Override
            public void run(SourceContext<T> ctx) {
                for (T item : items) {
                    ctx.collectWithTimestamp(item, tsExtractor.applyAsLong(item));
                }
                if (emitEndWatermark) {
                    ctx.emitWatermark(Long.MAX_VALUE);
                }
            }

            @Override
            public void cancel() {
            }
        };
    }

    public static Map<Object, Integer> toMultiset(List<?> values) {
        Map<Object, Integer> counts = new LinkedHashMap<>();
        for (Object v : values) {
            counts.merge(v, 1, Integer::sum);
        }
        return counts;
    }

    public static final class SinglePathOutcome {
        private final Map<String, List<Object>> sinks;
        private final List<Object> xplSink;
        private final StreamExecutionEnvironment env;

        SinglePathOutcome(Map<String, List<Object>> sinks, List<Object> xplSink,
                          StreamExecutionEnvironment env) {
            this.sinks = sinks;
            this.xplSink = xplSink;
            this.env = env;
        }

        public List<Object> sink(String sinkName) {
            return sinks.get(sinkName);
        }

        public List<Object> xplSink() {
            return xplSink;
        }

        public StreamExecutionEnvironment env() {
            return env;
        }
    }

    public static final class DualPathResult {
        private final Map<String, List<Object>> sinksA;
        private final Map<String, List<Object>> sinksB;
        private final List<Object> xplSinkA;
        private final List<Object> xplSinkB;
        private final StreamExecutionEnvironment envA;
        private final StreamExecutionEnvironment envB;

        DualPathResult(Map<String, List<Object>> sinksA, Map<String, List<Object>> sinksB,
                       List<Object> xplSinkA, List<Object> xplSinkB,
                       StreamExecutionEnvironment envA, StreamExecutionEnvironment envB) {
            this.sinksA = sinksA;
            this.sinksB = sinksB;
            this.xplSinkA = xplSinkA;
            this.xplSinkB = xplSinkB;
            this.envA = envA;
            this.envB = envB;
        }

        public List<Object> pathA(String sinkName) {
            List<Object> list = sinksA.get(sinkName);
            assertNotNull(list, "sink '" + sinkName + "' was not registered in harness");
            return list;
        }

        public List<Object> pathB(String sinkName) {
            List<Object> list = sinksB.get(sinkName);
            assertNotNull(list, "sink '" + sinkName + "' was not registered in harness");
            return list;
        }

        public List<Object> xplSinkA() {
            return xplSinkA;
        }

        public List<Object> xplSinkB() {
            return xplSinkB;
        }

        public StreamExecutionEnvironment envA() {
            return envA;
        }

        public StreamExecutionEnvironment envB() {
            return envB;
        }

        public List<Object> assertOrderedEquals(String sinkName) {
            List<Object> a = pathA(sinkName);
            List<Object> b = pathB(sinkName);
            assertEquals(a, b, "ordered output mismatch on sink '" + sinkName
                    + "': pathA=" + a + ", pathB=" + b);
            return a;
        }

        public void assertOrderedEquals(String sinkName, List<?> expected) {
            List<Object> a = pathA(sinkName);
            List<Object> b = pathB(sinkName);
            assertEquals(expected, a, "pathA output mismatch on sink '" + sinkName + "'");
            assertEquals(a, b, "dual-path ordered output mismatch on sink '" + sinkName
                    + "': pathA=" + a + ", pathB=" + b);
        }

        public void assertMultisetEquals(String sinkName) {
            List<Object> a = pathA(sinkName);
            List<Object> b = pathB(sinkName);
            assertEquals(toMultiset(a), toMultiset(b),
                    "multiset output mismatch on sink '" + sinkName
                            + "': pathA=" + a + ", pathB=" + b);
        }

        public void assertMultisetEquals(String sinkName, List<?> expected) {
            List<Object> a = pathA(sinkName);
            List<Object> b = pathB(sinkName);
            assertEquals(toMultiset(expected), toMultiset(a),
                    "pathA multiset mismatch on sink '" + sinkName + "': actual=" + a);
            assertEquals(toMultiset(a), toMultiset(b),
                    "dual-path multiset mismatch on sink '" + sinkName
                            + "': pathA=" + a + ", pathB=" + b);
        }

        public void assertXplSinkOrderedEquals(List<?> expected) {
            assertEquals(expected, xplSinkA, "pathA xpl sink mismatch");
            assertEquals(xplSinkA, xplSinkB, "dual-path xpl sink ordered mismatch: pathA="
                    + xplSinkA + ", pathB=" + xplSinkB);
        }

        public void assertXplSinkMultisetEquals(List<?> expected) {
            assertEquals(toMultiset(expected), toMultiset(xplSinkA),
                    "pathA xpl sink multiset mismatch: actual=" + xplSinkA);
            assertEquals(toMultiset(xplSinkA), toMultiset(xplSinkB),
                    "dual-path xpl sink multiset mismatch: pathA="
                            + xplSinkA + ", pathB=" + xplSinkB);
        }
    }
}

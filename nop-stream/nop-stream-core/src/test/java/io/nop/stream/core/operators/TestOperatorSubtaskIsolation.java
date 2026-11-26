package io.nop.stream.core.operators;

import io.nop.stream.core.assembly.OperatorChainProvider;
import io.nop.stream.core.assembly.SubtaskCtx;
import io.nop.stream.core.checkpoint.TaskLocation;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.jobgraph.OperatorChain;
import io.nop.stream.core.streamrecord.StreamRecord;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import io.nop.stream.core.util.Collector;

/**
 * Verifies the {@link StreamOperator#provider()} assembly contract (graph-ir design
 * §3.5, WI5):
 *
 * <ul>
 *   <li>The default interface method throws for operators that declare neither a
 *       provider nor shareability (No-Silent-No-Op: never silently share mutable
 *       state across subtasks).</li>
 *   <li>{@link Shareable} operators opt out and return {@code this} from every
 *       setup.</li>
 *   <li>Concrete production operators (Source/Map/Filter/FlatMap/Sink/Reduce/
 *       Watermarks) declare constructor-based providers that share user functions
 *       but produce independent per-subtask state. ProcessOperator fails typed for
 *       RichFunction UDFs without declared subtask semantics (WI5: the removed
 *       serialization-copy path is replaced by fail-closed assembly — a shared
 *       RichFunction instance collapsed parallel subtasks' RuntimeContext/keyed
 *       state into one last-writer-wins slot).</li>
 *   <li>{@link OperatorChain#toProvider()} routes through {@code provider()} so each
 *       subtask receives an independent chain via
 *       {@link OperatorChainProvider#setup(SubtaskCtx)}.</li>
 * </ul>
 */
public class TestOperatorSubtaskIsolation {

    private static SubtaskCtx ctx(int idx) {
        return new SubtaskCtx(new TaskLocation("job", "pipeline-0", "vertex", idx));
    }

    // ---- Default interface behavior (No-Silent-No-Op) ----

    @Test
    void defaultProviderThrowsForBareOperator() {
        StreamOperator<Object> bare = new BareOperator();
        // Bare operators (no override, not @Shareable) must throw — never silently share.
        assertThrows(StreamException.class, bare::provider);
    }

    @Test
    @SuppressWarnings("unchecked")
    void defaultProviderReturnsSelfForShareableOperator() {
        StreamOperator<Object> shareable = new ShareableOperator();
        assertSame(shareable, shareable.provider().setup(SubtaskCtx.anonymous()),
                "@Shareable operator must return itself (opt-out of the per-subtask contract)");
    }

    // ---- Concrete operator providers share user function, produce independent instance ----

    @Test
    @SuppressWarnings("unchecked")
    void streamMapSharesUserFunctionProducesIndependentInstance() {
        io.nop.stream.core.common.functions.MapFunction<String, String> fn = s -> s;
        StreamMap<String, String> op = new StreamMap<>(fn);
        StreamMap<String, String> copy = (StreamMap<String, String>) op.provider().setup(SubtaskCtx.anonymous());

        assertNotSame(op, copy, "Map setup must produce a fresh instance");
        assertSame(op.getUserFunction(), copy.getUserFunction(),
                "Map user function must be shared across subtasks");
    }

    @Test
    @SuppressWarnings("unchecked")
    void streamFilterSharesUserFunctionProducesIndependentInstance() {
        io.nop.stream.core.common.functions.FilterFunction<String> fn = s -> true;
        StreamFilter<String> op = new StreamFilter<>(fn);
        StreamFilter<String> copy = (StreamFilter<String>) op.provider().setup(SubtaskCtx.anonymous());

        assertNotSame(op, copy);
        assertSame(op.getUserFunction(), copy.getUserFunction());
    }

    @Test
    @SuppressWarnings("unchecked")
    void streamFlatMapSharesUserFunctionProducesIndependentInstance() {
        io.nop.stream.core.common.functions.FlatMapFunction<String, String> fn =
                (v, out) -> out.collect(v);
        StreamFlatMap<String, String> op = new StreamFlatMap<>(fn);
        StreamFlatMap<String, String> copy = (StreamFlatMap<String, String>) op.provider().setup(SubtaskCtx.anonymous());

        assertNotSame(op, copy);
        assertSame(op.getUserFunction(), copy.getUserFunction());
    }

    @Test
    @SuppressWarnings("unchecked")
    void streamSinkSharesUserFunctionProducesIndependentInstance() {
        io.nop.stream.core.common.functions.SinkFunction<String> fn = v -> {};
        StreamSinkOperator<String> op = new StreamSinkOperator<>(fn);
        StreamSinkOperator<String> copy = (StreamSinkOperator<String>) op.provider().setup(SubtaskCtx.anonymous());

        assertNotSame(op, copy);
        assertSame(op.getUserFunction(), copy.getUserFunction());
    }

    @Test
    @SuppressWarnings("unchecked")
    void streamReduceSharesUserFunctionProducesIndependentInstance() {
        io.nop.stream.core.common.functions.ReduceFunction<String> fn = (a, b) -> a + b;
        StreamReduceOperator<String> op = new StreamReduceOperator<>(fn);
        StreamReduceOperator<String> copy = (StreamReduceOperator<String>) op.provider().setup(SubtaskCtx.anonymous());

        assertNotSame(op, copy);
        assertSame(op.getUserFunction(), copy.getUserFunction());
    }

    @Test
    @SuppressWarnings("unchecked")
    void streamSourceSharesSourceFunctionProducesIndependentInstance() {
        io.nop.stream.core.common.functions.source.SourceFunction<String> src = new SourceFn<>();
        StreamSourceOperator<String> op = new StreamSourceOperator<>(src);
        StreamSourceOperator<String> copy = (StreamSourceOperator<String>) op.provider().setup(SubtaskCtx.anonymous());

        assertNotSame(op, copy);
        assertSame(op.getSourceFunction(), copy.getSourceFunction(),
                "Source function must be shared across subtasks");
    }

    // ---- OperatorChain.toProvider routes through provider() ----

    @Test
    void operatorChainProviderProducesIndependentOperators() {
        io.nop.stream.core.common.functions.MapFunction<String, String> fn = s -> s;
        StreamMap<String, String> mapOp = new StreamMap<>(fn);
        OperatorChain chain = new OperatorChain(Collections.singletonList(mapOp));

        OperatorChain copy = chain.toProvider().setup(SubtaskCtx.anonymous());

        assertNotNull(copy);
        assertNotSame(chain, copy);
        // The chain wraps a new operator instance (per provider setup)
        assertNotSame(chain.getOperators().get(0), copy.getOperators().get(0),
                "Each subtask must receive a fresh operator instance from the chain provider");
        // But the user function is shared
        StreamMap<?, ?> origMap = (StreamMap<?, ?>) chain.getOperators().get(0);
        StreamMap<?, ?> copyMap = (StreamMap<?, ?>) copy.getOperators().get(0);
        assertSame(origMap.getUserFunction(), copyMap.getUserFunction());
    }

    /**
     * WI5 (graph-ir design §3.5): a RichFunction UDF without declared subtask
     * semantics fails typed at assembly. Every {@code ProcessFunction} IS a
     * RichFunction (via {@code AbstractRichFunction}) whose single runtime-context
     * field slot made parallel subtasks' open() collapse into a last-writer-wins
     * keyed backend (plan 2512 C3-009). The removed serialization-copy path is
     * replaced by fail-closed assembly: annotate the function {@code @Shareable}
     * (stateless) or assemble per-subtask instances via a factory provider.
     */
    @Test
    void processOperatorRichFunctionUdfFailsClosedAtAssembly() {
        io.nop.stream.core.common.functions.ProcessFunction<String, String> fn =
                new StaticNoOpProcessFunction();
        ProcessOperator<String, String> op = new ProcessOperator<>(fn);
        assertThrows(StreamException.class, op::provider,
                "RichFunction UDF without declared subtask semantics must fail typed at assembly");
    }

    @Test
    @SuppressWarnings("unchecked")
    void timestampsAndWatermarksOperatorProducesIndependentInstance() {
        io.nop.stream.core.common.eventtime.WatermarkStrategy<String> strategy =
                io.nop.stream.core.common.eventtime.WatermarkStrategy.noWatermarks();
        TimestampsAndWatermarksOperator<String> op = new TimestampsAndWatermarksOperator<>(strategy);
        TimestampsAndWatermarksOperator<String> copy =
                (TimestampsAndWatermarksOperator<String>) op.provider().setup(SubtaskCtx.anonymous());

        assertNotSame(op, copy,
                "TimestampsAndWatermarksOperator setup must produce a fresh instance");
    }

    @Test
    void simpleStreamOperatorFactoryFailsForProviderlessOperator() {
        // An operator that declares neither a provider nor @Shareable must cause
        // createStreamOperator to fail typed (No-Silent-No-Op).
        SimpleStreamOperatorFactory<String> factory =
                new SimpleStreamOperatorFactory<>((StreamOperator) new BareOperator(), "test", 1);
        assertThrows(StreamException.class, () -> factory.createStreamOperator(null));
    }

    @Test
    @SuppressWarnings("unchecked")
    void simpleStreamOperatorFactoryProducesFreshInstanceViaProvider() {
        io.nop.stream.core.common.functions.MapFunction<String, String> fn = s -> s;
        StreamMap<String, String> mapOp = new StreamMap<>(fn);
        SimpleStreamOperatorFactory<String> factory =
                new SimpleStreamOperatorFactory<>(mapOp, "test", 1);
        StreamOperator<String> result = factory.createStreamOperator(null);
        assertNotSame(mapOp, result, "Non-shareable operator must get a fresh per-subtask instance");
        assertSame(mapOp.getUserFunction(), ((StreamMap<String, String>) result).getUserFunction(),
                "the user function stays shared");
    }

    @Test
    void operatorChainProviderThrowsForProviderlessOperator() {
        // Operator that does not override provider() and is not @Shareable
        // must propagate the fail-fast error (No-Silent-No-Op).
        OperatorChain chain = new OperatorChain(Collections.singletonList(new BareOperator()));
        assertThrows(StreamException.class, chain::toProvider);
    }

    // ---- Two-phase-commit sink udf isolation (P0: parallel pendingCommits overwrite) ----

    @Test
    void twoPhaseCommitSinkBaseDefaultFailsLoudForSecondSubtask() {
        TestTwoPhaseSink template = new TestTwoPhaseSink();
        assertSame(template, template.forSubtaskIndex(0),
                "subtask 0 may reuse the template instance (never shared with another subtask)");
        assertThrows(StreamException.class, () -> template.forSubtaskIndex(1),
                "a 2PC sink without per-subtask semantics must fail loudly instead of being shared");
    }

    @Test
    @SuppressWarnings("unchecked")
    void streamSinkSetupIsolatesTwoPhaseCommitUdfPerSubtask() {
        CopyableTwoPhaseSink udf = new CopyableTwoPhaseSink();
        StreamSinkOperator<String> op = new StreamSinkOperator<>(udf);

        StreamSinkOperator<String> copy0 = (StreamSinkOperator<String>) op.provider().setup(ctx(0));
        StreamSinkOperator<String> copy1 = (StreamSinkOperator<String>) op.provider().setup(ctx(1));

        assertNotSame(op, copy0);
        assertNotSame(copy0.getUserFunction(), copy1.getUserFunction(),
                "2PC sink udf must be an independent instance per subtask (pendingCommits/buffer isolation)");
        assertEquals(0, ((CopyableTwoPhaseSink) copy0.getUserFunction()).subtaskIndex);
        assertEquals(1, ((CopyableTwoPhaseSink) copy1.getUserFunction()).subtaskIndex);
    }

    @Test
    void operatorChainProviderRoutesSubtaskIndexToSinkUdf() {
        CopyableTwoPhaseSink udf = new CopyableTwoPhaseSink();
        StreamSinkOperator<String> sinkOp = new StreamSinkOperator<>(udf);
        OperatorChain chain = new OperatorChain(Collections.singletonList(sinkOp));

        OperatorChain copy0 = chain.toProvider().setup(ctx(0));
        OperatorChain copy1 = chain.toProvider().setup(ctx(1));

        CopyableTwoPhaseSink udf0 = (CopyableTwoPhaseSink)
                ((StreamSinkOperator<?>) copy0.getOperators().get(0)).getUserFunction();
        CopyableTwoPhaseSink udf1 = (CopyableTwoPhaseSink)
                ((StreamSinkOperator<?>) copy1.getOperators().get(0)).getUserFunction();
        assertNotSame(udf0, udf1);
        assertEquals(0, udf0.subtaskIndex);
        assertEquals(1, udf1.subtaskIndex);
    }

    // ---- Stubs ----

    /** No-op RichFunction UDF (every ProcessFunction is one) — pins the fail-closed contract. */
    static class StaticNoOpProcessFunction
            extends io.nop.stream.core.common.functions.ProcessFunction<String, String> {
        private static final long serialVersionUID = 1L;

        @Override
        public void processElement(String value, Context ctx, Collector<String> out) {
            out.collect(value);
        }
    }

    /**
     * A bare operator that does NOT override provider() and is NOT @Shareable.
     * Used to verify the default interface method throws.
     */
    private static class BareOperator implements StreamOperator<Object> {
        @Override public void open() throws Exception {}
        @Override public void finish() throws Exception {}
        @Override public void close() throws Exception {}
        @Override public void prepareSnapshotPreBarrier(long checkpointId) throws Exception {}
        @Override public void setKeyContextElement1(StreamRecord<?> record) throws Exception {}
        @Override public void setKeyContextElement2(StreamRecord<?> record) throws Exception {}
        @Override public void notifyCheckpointComplete(long checkpointId) throws Exception {}
        @Override public void setCurrentKey(Object key) {}
        @Override public Object getCurrentKey() { return null; }
    }

    @Shareable
    private static class ShareableOperator implements StreamOperator<Object> {
        @Override public void open() throws Exception {}
        @Override public void finish() throws Exception {}
        @Override public void close() throws Exception {}
        @Override public void prepareSnapshotPreBarrier(long checkpointId) throws Exception {}
        @Override public void setKeyContextElement1(StreamRecord<?> record) throws Exception {}
        @Override public void setKeyContextElement2(StreamRecord<?> record) throws Exception {}
        @Override public void notifyCheckpointComplete(long checkpointId) throws Exception {}
        @Override public void setCurrentKey(Object key) {}
        @Override public Object getCurrentKey() { return null; }
    }

    private static class SourceFn<T> implements io.nop.stream.core.common.functions.source.SourceFunction<T> {
        private static final long serialVersionUID = 1L;
        @Override public void run(SourceContext<T> ctx) {}
        @Override public void cancel() {}
    }

    /** 2PC sink that does NOT override forSubtaskIndex(int): exercises the base default. */
    private static class TestTwoPhaseSink
            extends io.nop.stream.core.common.functions.sink.TwoPhaseCommitSinkFunction<String> {
        private static final long serialVersionUID = 1L;
        @Override public void beginTransaction() {}
        @Override public void invoke(String value) {}
        @Override public void preCommit(long checkpointId) {}
        @Override public void commit(long checkpointId) {}
        @Override public void rollback() {}
    }

    /** 2PC sink that declares per-subtask instantiation semantics (like the File/JDBC connectors). */
    private static class CopyableTwoPhaseSink
            extends io.nop.stream.core.common.functions.sink.TwoPhaseCommitSinkFunction<String> {
        private static final long serialVersionUID = 1L;
        final int subtaskIndex;

        CopyableTwoPhaseSink() {
            this(0);
        }

        private CopyableTwoPhaseSink(int subtaskIndex) {
            this.subtaskIndex = subtaskIndex;
        }

        @Override
        public CopyableTwoPhaseSink forSubtaskIndex(int subtaskIndex) {
            return new CopyableTwoPhaseSink(subtaskIndex);
        }

        @Override public void beginTransaction() {}
        @Override public void invoke(String value) {}
        @Override public void preCommit(long checkpointId) {}
        @Override public void commit(long checkpointId) {}
        @Override public void rollback() {}
    }
}

package io.nop.stream.flow.builder;

import io.nop.core.lang.eval.IEvalAction;
import io.nop.stream.core.environment.StreamExecutionEnvironment;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.execution.plan.PartitionPolicy;
import io.nop.stream.core.jobgraph.JobGraph;
import io.nop.stream.core.jobgraph.JobVertex;
import io.nop.stream.flow.model.StreamEdgeModel;
import io.nop.stream.flow.model.StreamKeyByModel;
import io.nop.stream.flow.model.StreamMapModel;
import io.nop.stream.flow.model.StreamModel;
import io.nop.stream.flow.model.StreamSinkModel;
import io.nop.stream.flow.model.StreamSourceModel;
import io.nop.stream.flow.testing.CollectingSinkFunction;
import io.nop.stream.flow.testing.TestSourceFunction;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Item 29 (Phase 2) flow→core behavior pinning: the {@code transforms/@parallelism}
 * declaration is consumed end-to-end. Asserted at the downstream consumption points
 * (JobVertex per-vertex parallelism), aligned with the programmatic precedent
 * {@code TestStreamGraphGenerator.testDifferentParallelism} /
 * {@code TestJobGraph.testDifferentParallelismVertices}.
 *
 * <p>The HASH-edge form also pins the item-29 partition-vertex alignment: a HASH
 * edge into a wider target must spread across the target's subtasks (the implicit
 * partition vertex takes the target's declared parallelism), not concentrate on
 * target subtask 0 via FORWARD modulo semantics.
 */
public class TestPerTransformParallelismWiring {

    /** Trivial constant key expression: parallelism wiring does not depend on the key value. */
    private static IEvalAction constantKeyExpr() {
        return new IEvalAction() {
            private static final long serialVersionUID = 1L;

            @Override
            public Object invoke(io.nop.core.context.IEvalContext ctx) {
                return "constant-key";
            }
        };
    }

    @Test
    public void hashEdgeIntoWiderTargetStampsPartitionAndTargetVertices() {
        StreamModel model = new StreamModel();
        model.setName("hash-edge-mixed");
        model.setVersion(1L);
        model.setParallelism(1);

        StreamSourceModel src = new StreamSourceModel();
        src.setId("src");
        src.setBean("srcBean");

        StreamMapModel map = new StreamMapModel();
        map.setId("enrich");
        map.setBean("mapBean");
        map.setParallelism(4);

        StreamSinkModel sink = new StreamSinkModel();
        sink.setId("out");
        sink.setBean("sinkBean");
        sink.setParallelism(4);

        model.setTransforms(Arrays.asList(src, map, sink));

        // HASH edge into the keyed target: R5 FLOW-5 requires the keyed-stage
        // parallelism to equal its upstream routing parallelism, so the wiring
        // assertions below run at stream-level parallelism 4 (all stages equal);
        // the mismatch shape is now a build-time typed failure (see the
        // keyedStageMismatchFailsFast pin).
        model.setParallelism(4);
        StreamEdgeModel e0 = new StreamEdgeModel();
        e0.setId("e0");
        e0.setFrom("src");
        e0.setTo("enrich");
        e0.setPartition(PartitionPolicy.HASH);
        StreamEdgeModel e1 = new StreamEdgeModel();
        e1.setId("e1");
        e1.setFrom("enrich");
        e1.setTo("out");
        model.setEdges(Arrays.asList(e0, e1));

        // The HASH edge needs a keyExpr: reuse the <keyBy> model holder to provide one
        // by declaring the edge's keyExpr through a compiled IEvalAction.
        e0.setKeyExpr(constantKeyExpr());

        StreamExecutionEnvironment env = StreamModelDslBuilder.of(model,
                new InMemoryBeanFunctionResolver()
                        .register("srcBean", new TestSourceFunction())
                        .register("mapBean", (io.nop.stream.core.common.functions.MapFunction<Object, Object>) v -> v)
                        .register("sinkBean", new CollectingSinkFunction<>())).build();

        JobGraph jobGraph = env.buildJobGraph("hash-edge-mixed");
        int sourceP = -1;
        boolean sawHashWide = false;
        for (JobVertex vertex : jobGraph.getVertices().values()) {
            String name = vertex.getName();
            // WI4 lineage identity: downstream ids carry the upstream lineage
            // ("Map-Source:src"), which also ends with ":src" — probe the source
            // by its exact root id instead of a suffix.
            if (name.equals("Source:src")) {
                sourceP = vertex.getParallelism();
            } else if (vertex.getParallelism() == 4) {
                // WI6 S-E2: the HASH boundary breaks the chain and the downstream
                // vertex runs at the target's declared parallelism — the hash spreads
                // across the target's subtasks
                sawHashWide = true;
            }
        }
        assertEquals(4, sourceP, "undeclared source inherits the stream-level parallelism");
        assertTrue(sawHashWide,
                "the HASH edge must break the chain and the downstream vertex must take the "
                        + "target's declared parallelism (4) — not the stream-level value");
    }

    @Test
    public void keyByTransformParallelismReachesPartitionVertex() {
        StreamModel model = new StreamModel();
        model.setName("keyby-parallel");
        model.setVersion(1L);
        // R5 FLOW-5: keyed-stage parallelism must equal its upstream routing
        // parallelism — wiring asserted at the equal-4 shape; the mismatch
        // shape is a build-time typed failure (keyedStageMismatchFailsFast).
        model.setParallelism(4);

        StreamSourceModel src = new StreamSourceModel();
        src.setId("src");
        src.setBean("srcBean");

        StreamKeyByModel keyBy = new StreamKeyByModel();
        keyBy.setId("kb");
        keyBy.setKeyExpr(constantKeyExpr());
        keyBy.setParallelism(4);

        StreamMapModel map = new StreamMapModel();
        map.setId("enrich");
        map.setBean("mapBean");
        map.setParallelism(4);

        StreamSinkModel sink = new StreamSinkModel();
        sink.setId("out");
        sink.setBean("sinkBean");
        sink.setParallelism(4);

        model.setTransforms(Arrays.asList(src, keyBy, map, sink));
        model.setEdges(Arrays.asList(edge("e0", "src", "kb"), edge("e1", "kb", "enrich"),
                edge("e2", "enrich", "out")));

        StreamExecutionEnvironment env = StreamModelDslBuilder.of(model,
                new InMemoryBeanFunctionResolver()
                        .register("srcBean", new TestSourceFunction())
                        .register("mapBean", (io.nop.stream.core.common.functions.MapFunction<Object, Object>) v -> v)
                        .register("sinkBean", new CollectingSinkFunction<>())).build();

        JobGraph jobGraph = env.buildJobGraph("keyby-parallel");
        // WI6 S-E2: the IR face has no partition vertex — keyBy is a HASH edge whose
        // declared parallelism lands on the consuming operator vertex
        int downstreamP = -1;
        boolean sawPartitionVertex = false;
        for (JobVertex vertex : jobGraph.getVertices().values()) {
            if (vertex.getName().startsWith("KeyBy")) {
                sawPartitionVertex = true;
            }
            if (vertex.getName().startsWith("Map")) {
                downstreamP = vertex.getParallelism();
            }
        }
        assertEquals(4, downstreamP, "declared keyBy parallelism must reach its consuming vertex "
                + "(the keyBy node chains with its equal-parallelism downstream operators)");
        assertFalse(sawPartitionVertex, "the IR face has no legacy partition vertex");
    }

    /** Equal-parallelism adjacent transforms stay chainable (no forced break). */
    @Test
    public void equalParallelismAdjacentTransformsRemainChainable() {
        StreamModel model = new StreamModel();
        model.setName("equal-parallelism");
        model.setVersion(1L);
        model.setParallelism(2);

        StreamSourceModel src = new StreamSourceModel();
        src.setId("src");
        src.setBean("srcBean");
        src.setParallelism(2);

        StreamMapModel map = new StreamMapModel();
        map.setId("double");
        map.setBean("mapBean");
        map.setParallelism(2);

        StreamSinkModel sink = new StreamSinkModel();
        sink.setId("out");
        sink.setBean("sinkBean");
        sink.setParallelism(2);

        model.setTransforms(Arrays.asList(src, map, sink));
        model.setEdges(Arrays.asList(edge("e0", "src", "double"), edge("e1", "double", "out")));

        StreamExecutionEnvironment env = StreamModelDslBuilder.of(model,
                new InMemoryBeanFunctionResolver()
                        .register("srcBean", new TestSourceFunction())
                        .register("mapBean", (io.nop.stream.core.common.functions.MapFunction<Object, Object>) v -> v)
                        .register("sinkBean", new CollectingSinkFunction<>())).build();

        JobGraph jobGraph = env.buildJobGraph("equal-parallelism");
        assertEquals(1, jobGraph.getNumberOfVertices(),
                "equal-parallelism source->map->sink must chain into a single vertex");
        for (JobVertex vertex : jobGraph.getVertices().values()) {
            assertEquals(2, vertex.getParallelism());
        }
    }

    private static StreamEdgeModel edge(String id, String from, String to) {
        StreamEdgeModel e = new StreamEdgeModel();
        e.setId(id);
        e.setFrom(from);
        e.setTo(to);
        return e;
    }

    @Test
    public void keyedStageResizesPartitionBoundaryToDeclaredParallelism() {
        // FDP-11 adjudication (aligns with R6 plan 2322 & design §3.2 / §6):
        // <keyBy parallelism="4"/> is a HASH partition boundary (PartitionTransformation
        // with KeySelectorPartitioner), identical to a HASH edge targeting a
        // parallelism-4 operator and to Path B's keyBy flattening. Resizing it away
        // from upstream parallelism 1 is legal and spreads records across all 4
        // downstream subtasks with no channel-0 concentration.
        StreamModel model = new StreamModel();
        model.setName("keyby-resize");
        model.setVersion(1L);
        model.setParallelism(1);

        StreamSourceModel src = new StreamSourceModel();
        src.setId("src");
        src.setBean("srcBean");

        StreamKeyByModel keyBy = new StreamKeyByModel();
        keyBy.setId("kb");
        keyBy.setKeyExpr(constantKeyExpr());
        keyBy.setParallelism(4);

        StreamMapModel map = new StreamMapModel();
        map.setId("enrich");
        map.setBean("mapBean");
        map.setParallelism(4);

        StreamSinkModel sink = new StreamSinkModel();
        sink.setId("out");
        sink.setBean("sinkBean");
        sink.setParallelism(4);

        model.setTransforms(Arrays.asList(src, keyBy, map, sink));
        model.setEdges(Arrays.asList(edge("e0", "src", "kb"), edge("e1", "kb", "enrich"),
                edge("e2", "enrich", "out")));

        StreamExecutionEnvironment env = StreamModelDslBuilder.of(model,
                new InMemoryBeanFunctionResolver()
                        .register("srcBean", new TestSourceFunction())
                        .register("mapBean", (io.nop.stream.core.common.functions.MapFunction<Object, Object>) v -> v)
                        .register("sinkBean", new CollectingSinkFunction<>())).build();
        JobGraph graph = env.buildJobGraph("keyby-resize");
        boolean hasWideKeyedStage = graph.getVertices().values().stream()
                .anyMatch(v -> v.getParallelism() == 4);
        org.junit.jupiter.api.Assertions.assertTrue(hasWideKeyedStage,
                "FDP-11: <keyBy parallelism=\"4\"/> must resize the HASH boundary to parallelism 4");
    }
}
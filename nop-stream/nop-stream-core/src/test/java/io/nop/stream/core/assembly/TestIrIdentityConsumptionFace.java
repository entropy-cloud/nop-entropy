package io.nop.stream.core.assembly;

import io.nop.stream.core.execution.plan.PartitionedPlan;
import io.nop.stream.core.jobgraph.JobGraph;
import io.nop.stream.core.jobgraph.JobVertex;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphIRBuilder;
import io.nop.stream.core.graph.PartitionedPlanGenerator;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI4 identity-migration-list #5–#10 / WI6 dagTopologyHash-clearance pins: on the
 * IR-driven compile path the JobGraph must carry NO StreamModel (the dual key
 * space is abolished, so the v1 dagTopologyHash producer is unreachable), the
 * vertex keys and PartitionedPlan identity faces must BE the IR node ids, and the
 * v1 fingerprint validation must be a legacy-only branch that never fires for IR
 * jobs (fingerprint=null is passed by every IR-path caller).
 */
class TestIrIdentityConsumptionFace {

    private static GraphIR buildSampleIr() {
        GraphIRBuilder b = new GraphIRBuilder();
        b.operator("map1", "map", n -> n.getParams().put("source", "mapFn"));
        b.operator("filter1", "filter", n -> n.getParams().put("source", "filterFn"));
        b.source("src1", s -> {
            s.getParams().put("bean", "testSource");
            s.setParallelism(1);
            s.getOutputs().add("raw");
        });
        b.sink("snk1", s -> {
            s.getParams().put("bean", "testSink");
            s.setInput("filtered");
        });
        b.stream("e1", "src1", "map1", st -> {
        });
        b.stream("e2", "map1", "filter1", st -> {
        });
        b.stream("filtered", "filter1", "snk1", st -> {
        });
        return b.build();
    }

    private static JobGraph compileSampleJobGraph() {
        // assembly resolves the function references; identity pins only need the
        // topology, so no-op functions suffice (source is an empty bounded list)
        AssemblyContext ctx = new AssemblyContext((ref, expectedType) -> {
            switch (ref) {
                case "mapFn":
                    return (io.nop.stream.core.common.functions.MapFunction<String, String>) v -> v;
                case "filterFn":
                    return (io.nop.stream.core.common.functions.FilterFunction<String>) v -> true;
                case "testSource":
                    return new io.nop.stream.core.common.functions.source.SourceFunction<String>() {
                        @Override
                        public void run(io.nop.stream.core.common.functions.source.SourceFunction.SourceContext<String> ctx1) {
                        }

                        @Override
                        public void cancel() {
                        }
                    };
                case "testSink":
                    return (io.nop.stream.core.common.functions.SinkFunction<String>) v -> {
                    };
                default:
                    throw new IllegalArgumentException("unknown ref " + ref);
            }
        });
        return new IrJobGraphCompiler(buildSampleIr(), ctx).compile("ir-identity-pins");
    }

    private static Set<String> sampleIrNodeIds() {
        GraphIR ir = buildSampleIr();
        Set<String> ids = new HashSet<>();
        ir.getSources().forEach(s -> ids.add(s.getId()));
        ir.getOperators().forEach(n -> ids.add(n.getId()));
        ir.getSinks().forEach(s -> ids.add(s.getId()));
        return ids;
    }

    @Test
    void irJobGraphCarriesNoStreamModel() {
        JobGraph jobGraph = compileSampleJobGraph();
        // dual key space abolished: the v1 dagTopologyHash producer
        // (StreamModel.computeFingerprint) is unreachable on the IR path
        assertNull(jobGraph.getStreamModel());
    }

    @Test
    void vertexKeysAndChainMembersAreIrNodeIds() {
        JobGraph jobGraph = compileSampleJobGraph();
        Set<String> irNodeIds = sampleIrNodeIds();

        Set<String> seenHeads = new HashSet<>();
        for (JobVertex vertex : jobGraph.getVertices().values()) {
            // WI4 #7: the JobGraph vertex key (= TaskLocation.vertexId face) is the
            // chain-head IR node id
            assertTrue(irNodeIds.contains(vertex.getId()),
                    "vertex key must be an IR node id: " + vertex.getId());
            assertNotNull(vertex.getIrNodeIds(), "IR vertex must declare its chain members");
            assertTrue(irNodeIds.contains(vertex.getIrNodeIds().get(0)),
                    "chain head must be an IR node id: " + vertex.getIrNodeIds().get(0));
            for (String member : vertex.getIrNodeIds()) {
                assertTrue(irNodeIds.contains(member), "chain member must be an IR node id: " + member);
            }
            seenHeads.add(vertex.getIrNodeIds().get(0));
        }
        // every IR node is claimed by exactly one chain head (no orphan identities)
        int claimed = 0;
        for (JobVertex vertex : jobGraph.getVertices().values()) {
            claimed += vertex.getIrNodeIds().size();
        }
        assertEquals(irNodeIds.size(), claimed, "chain membership must partition the IR nodes");
        assertEquals(jobGraph.getVertices().size(), seenHeads.size());
    }

    @Test
    void partitionedPlanIdentityFacesAreIrNodeIds() {
        JobGraph jobGraph = compileSampleJobGraph();
        PartitionedPlan plan = new PartitionedPlanGenerator().generate(jobGraph, null);

        Set<String> irNodeIds = sampleIrNodeIds();

        // WI4 #6: operatorId is the IR node id (chain head), not a display-name alias
        for (PartitionedPlan.VertexPlan vp : plan.getVertexPlans().values()) {
            assertTrue(irNodeIds.contains(vp.getVertexId()),
                    "VertexPlan.vertexId must be an IR node id: " + vp.getVertexId());
            assertEquals(vp.getVertexId(), vp.getOperatorId(),
                    "operatorId must be the IR node id on the IR path");
        }
        // WI4 #7: the checkpoint ACK set is keyed by the IR node ids
        assertEquals(plan.getVertexPlans().keySet(), plan.getCheckpointAckSet());
        for (String ack : plan.getCheckpointAckSet()) {
            assertTrue(irNodeIds.contains(ack), "ACK id must be an IR node id: " + ack);
        }
        // v1 fingerprint is not produced on the IR path
        assertNull(plan.getFingerprint());
    }
}

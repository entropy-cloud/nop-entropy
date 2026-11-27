package io.nop.stream.core.environment;

import io.nop.stream.core.common.functions.SinkFunction;
import io.nop.stream.core.common.functions.sink.SinkConsistencyCapability;
import io.nop.stream.core.common.functions.sink.TwoPhaseCommitSinkFunction;
import io.nop.stream.core.common.functions.source.SourceConsistencyCapability;
import io.nop.stream.core.common.functions.source.SourceFunction;
import io.nop.stream.core.model.graph.GraphRequirement;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI3 重开契约（Java API 入口）：declared capability/commitProtocol 从<b>实际</b>
 * source/sink 函数能力生成，不再写死 AT_LEAST_ONCE / none；需求集合进入
 * {@code GraphIR.requirements}（唯一 canonical 需求源）。
 */
public class TestApiIrCapabilityDeclaration {

    private static SourceFunction<String> source(SourceConsistencyCapability capability) {
        return new SourceFunction<String>() {
            @Override
            public void run(SourceContext<String> ctx) {
            }

            @Override
            public void cancel() {
            }

            @Override
            public SourceConsistencyCapability getSourceConsistency() {
                return capability;
            }
        };
    }

    private static SinkFunction<String> sink(SinkConsistencyCapability capability) {
        return new SinkFunction<String>() {
            @Override
            public void consume(String value) {
            }

            @Override
            public SinkConsistencyCapability getSinkConsistency() {
                return capability;
            }
        };
    }

    @Test
    public void sourceDeclaresItsActualCapability() {
        ApiIrGraph api = new ApiIrGraph();
        api.addSource("src", source(SourceConsistencyCapability.REPLAYABLE), 1);
        assertEquals("REPLAYABLE",
                api.ir().getSources().get(0).getParams().get("consistencyCapability"),
                "declared capability = actual SourceFunction capability (WI3: no hardcoded "
                        + "AT_LEAST_ONCE)");
    }

    @Test
    public void sinkCommitProtocolDerivesFromActualCapability() {
        ApiIrGraph api = new ApiIrGraph();
        api.addSink("out", sink(SinkConsistencyCapability.IDEMPOTENT), 1);
        assertEquals("idempotent",
                api.ir().getSinks().get(0).getCommitProtocol(),
                "commitProtocol = canonical hyphen mapping of the actual capability (WI3: no "
                        + "hardcoded none)");
    }

    @Test
    public void twoPhaseSinkProducesCanonicalCommitRequirement() {
        TwoPhaseCommitSinkFunction<String> tpc = new TwoPhaseCommitSinkFunction<String>() {
            @Override
            public void beginTransaction() {
            }

            @Override
            public void invoke(String value) {
            }

            @Override
            public void preCommit(long checkpointId) {
            }

            @Override
            public void commit(long checkpointId) {
            }

            @Override
            public void rollback() {
            }

            @Override
            public SinkConsistencyCapability getSinkConsistency() {
                return SinkConsistencyCapability.TWO_PHASE_COMMIT;
            }
        };
        ApiIrGraph api = new ApiIrGraph();
        api.addSink("out", tpc, 1);
        assertEquals("two-phase-commit",
                api.ir().getSinks().get(0).getCommitProtocol());
        assertTrue(api.ir().getRequirements().contains(GraphRequirement.TWO_PHASE_COMMIT_SINK),
                "canonical requirements list carries the commit requirement: "
                        + api.ir().getRequirements());
        assertTrue(api.requires(ApiIrGraph.StreamRequirement_.TWO_PHASE_COMMIT_SINK),
                "the env gate reads the canonical list (single truth source)");
        // sanity: a plain sink declares no capability it does not have
        ApiIrGraph plain = new ApiIrGraph();
        plain.addSink("out2", sink(SinkConsistencyCapability.BEST_EFFORT), 1);
        assertEquals(Collections.emptyList(), plain.ir().getRequirements(),
                "BEST_EFFORT sink produces no commit requirement");
    }
}

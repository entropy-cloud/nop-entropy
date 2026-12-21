package io.nop.stream.runtime.execution;

import io.nop.stream.core.checkpoint.CheckpointConfig;
import io.nop.stream.core.checkpoint.ProcessingGuarantee;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.jobgraph.JobGraph;
import io.nop.stream.core.model.GraphIRContracts;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphRequirement;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI6 全枚举消费矩阵（graph-ir plan 2591）：GraphRequirement 全部 20 值逐值钉住
 * 处置——enforced/satisfied 或 typed fail，无静默忽略。UNSUPPORTED 集合的完整性
 * 由本测试的「每个值必有一个处置分支」反射钉兜底。
 */
public class TestGraphRequirementsConsumptionMatrix {

    private static Set<GraphRequirement> validate(GraphIR ir, CheckpointConfig config) {
        JobGraph jobGraph = new JobGraph("req-matrix-job");
        jobGraph.setGraphIR(ir);
        return GraphRequirementsConsumptionMatrix.validate(ir, config, "req-matrix-job");
    }

    private static GraphIR ir(GraphRequirement... reqs) {
        GraphIR g = new GraphIR();
        g.setRequirements(GraphIRContracts.canonicalRequirements(Arrays.asList(reqs)));
        return g;
    }

    private static CheckpointConfig config(ProcessingGuarantee guarantee, boolean enabled) {
        CheckpointConfig config = new CheckpointConfig();
        config.setCheckpointEnabled(enabled);
        config.setProcessingGuarantee(guarantee);
        return config;
    }

    /** 全 20 值逐值处置钉：每个枚举值要么被 satisfied、要么落在 UNSUPPORTED。 */
    @Test
    public void everyEnumValueHasADisposition() {
        Set<GraphRequirement> unsupported = GraphRequirementsConsumptionMatrix.UNSUPPORTED;
        for (GraphRequirement value : GraphRequirement.values()) {
            CheckpointConfig full = config(ProcessingGuarantee.STRICT_EXACTLY_ONCE, true);
            boolean ok = switch (value) {
                // guarantee 三元 + durable/unaligned/commit 族 + 结构性满足
                case STRICT_EXACTLY_ONCE, EFFECTIVELY_ONCE, AT_LEAST_ONCE,
                        DURABLE_CHECKPOINT, UNALIGNED_CHECKPOINT,
                        TWO_PHASE_COMMIT_SINK, STAGED_ATOMIC_COMMIT_SINK, OUTBOX_EPOCH_LOG_SINK,
                        STATEFUL_PROCESSING, KEYED_STATE_PROCESSING, DISTRIBUTED_EXECUTION ->
                        validate(ir(value), full).contains(value);
                default -> unsupported.contains(value);
            };
            assertTrue(ok, "requirement " + value
                    + " must have exactly one disposition (satisfied or UNSUPPORTED)");
        }
        assertEquals(EnumSet.of(
                        GraphRequirement.SPLITTABLE_SOURCE,
                        GraphRequirement.BUNDLE_FINALIZATION,
                        GraphRequirement.STABLE_INPUT,
                        GraphRequirement.TIME_SORTED_INPUT,
                        GraphRequirement.INCREMENTAL_CHECKPOINT,
                        GraphRequirement.REMOTE_STATE_SERVICE,
                        GraphRequirement.RESCALABLE_STATE,
                        GraphRequirement.PROTOCOL_LEVEL_METRICS,
                        GraphRequirement.SAMPLED_DATA_TRACING),
                unsupported, "UNSUPPORTED set is the canonical no-consumer list");
    }

    /** EFFECTIVELY_ONCE 声明 + AT_LEAST_ONCE 配置 = 声明强于实际，typed fail。 */
    @Test
    public void effectivelyOnceOverAtLeastOnceFailsTyped() {
        StreamException ex = assertThrows(StreamException.class,
                () -> validate(ir(GraphRequirement.EFFECTIVELY_ONCE),
                        config(ProcessingGuarantee.AT_LEAST_ONCE, true)));
        assertTrue(String.valueOf(ex.getParams().get("detail")).contains("EFFECTIVELY_ONCE"));
    }

    /** UNALIGNED_CHECKPOINT 声明 + unaligned 未启用 = typed fail。 */
    @Test
    public void unalignedRequirementRequiresUnalignedEnabled() {
        CheckpointConfig config = config(ProcessingGuarantee.AT_LEAST_ONCE, true);
        config.setUnalignedCheckpointEnabled(false);
        StreamException ex = assertThrows(StreamException.class,
                () -> validate(ir(GraphRequirement.UNALIGNED_CHECKPOINT), config));
        assertTrue(String.valueOf(ex.getParams().get("detail")).contains("UNALIGNED_CHECKPOINT"));
    }

    /** INCREMENTAL_CHECKPOINT 无消费面 = typed fail（点名不支持值）。 */
    @Test
    public void incrementalCheckpointIsUnsupportedTyped() {
        StreamException ex = assertThrows(StreamException.class,
                () -> validate(ir(GraphRequirement.INCREMENTAL_CHECKPOINT),
                        config(ProcessingGuarantee.AT_LEAST_ONCE, true)));
        assertTrue(String.valueOf(ex.getParams().get("detail")).contains("no runtime consumer"));
    }

    /** commit sink 族 + config 缺失 = typed fail（2PC 准备/提交前提）。 */
    @Test
    public void commitSinkFamilyRequiresCheckpointConfig() {
        assertThrows(StreamException.class,
                () -> validate(ir(GraphRequirement.STAGED_ATOMIC_COMMIT_SINK), null));
        assertThrows(StreamException.class,
                () -> validate(ir(GraphRequirement.OUTBOX_EPOCH_LOG_SINK), null));
    }

    /** 结构性满足面：stateful/keyed/distributed + 全支持集全绿。 */
    @Test
    public void supportedFaceSatisfied() {
        Set<GraphRequirement> satisfied = validate(
                ir(GraphRequirement.STATEFUL_PROCESSING, GraphRequirement.KEYED_STATE_PROCESSING,
                        GraphRequirement.DISTRIBUTED_EXECUTION, GraphRequirement.AT_LEAST_ONCE),
                config(ProcessingGuarantee.AT_LEAST_ONCE, true));
        assertEquals(4, satisfied.size());
    }

    /**
     * F-nop-stream-runtime-06 pin: the per-job metric face must be removable —
     * unregister(jobId) drops both gauge bindings so a long-running shared
     * process does not accumulate one gauge pair per submitted jobId.
     */
    @Test
    public void unregisterRemovesTheJobMetricFace() {
        String jobId = "f06-metrics-cleanup-job";
        GraphRequirementsConsumptionMatrix.validate(
                ir(GraphRequirement.STATEFUL_PROCESSING, GraphRequirement.AT_LEAST_ONCE),
                config(ProcessingGuarantee.AT_LEAST_ONCE, true), jobId);
        io.micrometer.core.instrument.MeterRegistry registry =
                io.nop.stream.runtime.metrics.RuntimeMetrics.registry();
        assertNotNull(registry.find("nop.stream.engine.requirements.requested")
                .tag("jobId", jobId).gauge(),
                "validation must register the requested gauge");
        assertNotNull(registry.find("nop.stream.engine.requirements.satisfied")
                .tag("jobId", jobId).gauge(),
                "validation must register the satisfied gauge");

        GraphRequirementsConsumptionMatrix.unregister(jobId);
        assertNull(registry.find("nop.stream.engine.requirements.requested")
                .tag("jobId", jobId).gauge(),
                "unregister must remove the requested gauge");
        assertNull(registry.find("nop.stream.engine.requirements.satisfied")
                .tag("jobId", jobId).gauge(),
                "unregister must remove the satisfied gauge");
        // Idempotent: a second unregister of an unknown id is a no-op.
        GraphRequirementsConsumptionMatrix.unregister(jobId);
    }
}

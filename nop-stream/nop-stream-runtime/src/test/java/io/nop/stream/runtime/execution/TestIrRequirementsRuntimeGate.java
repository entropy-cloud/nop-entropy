package io.nop.stream.runtime.execution;

import io.nop.stream.core.checkpoint.CheckpointConfig;
import io.nop.stream.core.checkpoint.ProcessingGuarantee;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.jobgraph.JobGraph;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.GraphIRContracts;
import io.nop.stream.core.model.graph.GraphRequirement;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI6 声明消费门（runtime 侧）：GraphIR.requirements 是 canonical 需求面——
 * 严格 exactly-once 语义与 durable checkpoint 要求被直接消费，并与实际
 * runtime 配置双向校验：声明强于实际 = typed fail，绝不静默降级。
 */
public class TestIrRequirementsRuntimeGate {

    private static JobGraph graphWithRequirements(GraphRequirement... reqs) {
        GraphIR ir = new GraphIR();
        ir.setRequirements(GraphIRContracts.canonicalRequirements(Arrays.asList(reqs)));
        JobGraph jobGraph = new JobGraph("req-gate-job");
        jobGraph.setGraphIR(ir);
        return jobGraph;
    }

    private static CheckpointConfig config(ProcessingGuarantee guarantee, boolean enabled) {
        CheckpointConfig config = new CheckpointConfig();
        config.setCheckpointEnabled(enabled);
        config.setProcessingGuarantee(guarantee);
        return config;
    }

    /** 正例：STRICT 要求 + STRICT 配置通过。 */
    @Test
    public void strictRequirementWithMatchingConfigPasses() {
        JobGraph jobGraph = graphWithRequirements(
                GraphRequirement.STRICT_EXACTLY_ONCE, GraphRequirement.DURABLE_CHECKPOINT);
        assertDoesNotThrow(() -> GraphModelCheckpointExecutor.gateTwoPhaseRequiresConfig(
                jobGraph, config(ProcessingGuarantee.STRICT_EXACTLY_ONCE, true)));
    }

    /** 反例：STRICT 要求 + AT_LEAST_ONCE 配置 = 声明强于实际，typed fail。 */
    @Test
    public void strictRequirementWithWeakerConfigFailsTyped() {
        JobGraph jobGraph = graphWithRequirements(GraphRequirement.STRICT_EXACTLY_ONCE);
        StreamException ex = assertThrows(StreamException.class,
                () -> GraphModelCheckpointExecutor.gateTwoPhaseRequiresConfig(
                        jobGraph, config(ProcessingGuarantee.AT_LEAST_ONCE, true)));
        assertTrue(String.valueOf(ex.getParams().get("detail")).contains("STRICT_EXACTLY_ONCE"),
                () -> "typed detail expected, got: " + ex.getParams().get("detail"));
    }

    /** 反例：DURABLE_CHECKPOINT 要求 + checkpointing 关闭，typed fail。 */
    @Test
    public void durableRequirementWithCheckpointingDisabledFailsTyped() {
        JobGraph jobGraph = graphWithRequirements(GraphRequirement.DURABLE_CHECKPOINT);
        StreamException ex = assertThrows(StreamException.class,
                () -> GraphModelCheckpointExecutor.gateTwoPhaseRequiresConfig(
                        jobGraph, config(ProcessingGuarantee.STRICT_EXACTLY_ONCE, false)));
        assertTrue(String.valueOf(ex.getParams().get("detail")).contains("DURABLE_CHECKPOINT"),
                () -> "typed detail expected, got: " + ex.getParams().get("detail"));
    }

    /** 无 IR（legacy 路径）不触发本门——2PC 门保持既有语义。 */
    @Test
    public void legacyGraphWithoutIrIsUntouched() {
        JobGraph jobGraph = new JobGraph("legacy-job");
        assertDoesNotThrow(() -> GraphModelCheckpointExecutor.gateTwoPhaseRequiresConfig(
                jobGraph, config(ProcessingGuarantee.AT_LEAST_ONCE, false)));
    }

    /** IR 声明的 TWO_PHASE_COMMIT_SINK 需求 + checkpointConfig 缺失 = typed fail
     * （2PC 探测消费 sink 声明，不依赖模板链——DSL 路径 derive() 从 commitProtocol
     * 派生该需求，provider-held 顶点无模板链可扫，此前会被静默放过）。 */
    @Test
    public void irDeclaredTwoPhaseSinkWithoutCheckpointConfigFailsTyped() {
        JobGraph jobGraph = graphWithRequirements(GraphRequirement.TWO_PHASE_COMMIT_SINK);
        StreamException ex = assertThrows(StreamException.class,
                () -> GraphModelCheckpointExecutor.gateTwoPhaseRequiresConfig(jobGraph, null));
        assertTrue(String.valueOf(ex.getParams().get("detail")).contains("2PC prepare/commit"),
                () -> "typed detail expected, got: " + ex.getParams().get("detail"));
    }

    /** 同一声明 + 合法 checkpointConfig 通过（声明不冤枉合法配置）。 */
    @Test
    public void irDeclaredTwoPhaseSinkWithConfigPasses() {
        JobGraph jobGraph = graphWithRequirements(GraphRequirement.TWO_PHASE_COMMIT_SINK);
        assertDoesNotThrow(() -> GraphModelCheckpointExecutor.gateTwoPhaseRequiresConfig(
                jobGraph, config(ProcessingGuarantee.AT_LEAST_ONCE, true)));
    }
}

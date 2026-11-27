package io.nop.stream.runtime.checkpoint;

import io.nop.stream.core.assembly.AssemblyContext;
import io.nop.stream.core.assembly.IrJobGraphCompiler;
import io.nop.stream.core.checkpoint.EpochManifest;
import io.nop.stream.core.checkpoint.TaskLocation;
import io.nop.stream.core.common.functions.source.SourceFunction;
import io.nop.stream.core.checkpoint.CheckpointConfig;
import io.nop.stream.core.environment.StreamExecutionEnvironment;
import io.nop.stream.core.jobgraph.JobGraph;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphIRBuilder;
import io.nop.stream.runtime.execution.GraphModelCheckpointExecutor;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI6 S-B checkpoint differential (roadmap E2): the same bounded 2PC pipeline runs
 * under checkpointing on BOTH compile paths — legacy Transformation path
 * ({@code env.buildJobGraph}) and the IR-driven path
 * ({@code GraphIR → IrJobGraphCompiler}) — and the three WI6 comparison artifacts
 * must agree:
 * <ol>
 *   <li>committed sink record multiset (exactly the declared input on both paths)</li>
 *   <li>epoch manifest whitelisted fields (shape-normalized taskSnapshots; pinned
 *       asymmetry: the IR manifest additionally carries {@code graphIRFingerprint},
 *       the legacy JobGraph-entry manifest has no v1 fingerprint either)</li>
 *   <li>manifest-first restore continuation on the second run of each path
 *       (restored pendings; no fresh-start)</li>
 * </ol>
 * Slice scope: FORWARD-only topology (keyBy continuation diff lands with the
 * flow-level key-selector resolver, WI6 S-D).
 */
class TestIrLegacyCheckpointDifferential {

    private static final List<Integer> INPUT = input(0, 40);
    private static final int EXPECTED_COMMITS = INPUT.size();

    private static List<Integer> input(int from, int to) {
        List<Integer> out = new ArrayList<>();
        for (int i = from; i < to; i++) {
            out.add(i);
        }
        return out;
    }

    /** The shared pipeline functions: pacing source, sentinel filter, identity map, 2PC sink. */
    private static final class Functions {
        final TestCheckpointDualRunDifferential.PacingInput<Integer> source;
        final TestCheckpointDualRunDifferential.RecordingTwoPhaseSink sink;

        Functions(String jobId, List<Integer> committed,
                  java.util.concurrent.atomic.AtomicInteger commitSignal) {
            this.source = new TestCheckpointDualRunDifferential.PacingInput<>(
                    INPUT, -1, commitSignal);
            this.sink = new TestCheckpointDualRunDifferential.RecordingTwoPhaseSink(
                    jobId, committed, EXPECTED_COMMITS, commitSignal);
        }
    }

    private static CheckpointConfig config(Path storageDir, String jobId) throws Exception {
        CheckpointConfig config = new CheckpointConfig();
        config.setCheckpointEnabled(true);
        config.setProcessingGuarantee(
                io.nop.stream.core.checkpoint.ProcessingGuarantee.AT_LEAST_ONCE);
        config.setCheckpointInterval(150L);
        config.setCheckpointTimeout(30_000L);
        config.setMaxRetainedCheckpoints(5);
        config.setStorageProperty("path", storageDir.toFile().getAbsolutePath());
        config.setJobId(jobId);
        config.setPipelineId("pipeline-0");
        return config;
    }

    // ==================== legacy leg ====================

    private static JobGraph legacyJobGraph(StreamExecutionEnvironment env,
                                           TestCheckpointDualRunDifferential.PacingInput<Integer> source,
                                           TestCheckpointDualRunDifferential.RecordingTwoPhaseSink sink) {
        env.setParallelism(1);
        env.enableCheckpointing(150L);
        env.getCheckpointConfig().setProcessingGuarantee(
                io.nop.stream.core.checkpoint.ProcessingGuarantee.AT_LEAST_ONCE);
        env.addSource(source, "paced-source")
                .filter(v -> v >= 0)
                .map(v -> v)
                .sink(sink);
        return env.buildJobGraph("ir-diff-legacy");
    }

    // ==================== IR keyed leg (restore continuation) ====================

    /**
     * WI6 S-D4: the keyed pipeline (keyBy %2 → reduce sum → 2PC sink) on the IR
     * compile path, two runs with manifest-first restore — the same continuation
     * semantics the legacy dual-run harness pins (restored keyed accumulators, not a
     * fresh start). Join stays out of scope here (its graph rewrite is S-D5 surface).
     */
    private static JobGraph irKeyedJobGraph(Functions fns, List<Integer> input) {
        AssemblyContext.FunctionResolver base = new AssemblyContext.FunctionResolver() {
            @Override
            public Object resolve(String ref, Class<?> expectedType) {
                switch (ref) {
                    case "pacedSource":
                        return (SourceFunction<Integer>) fns.source;
                    case "diffSink":
                        return fns.sink;
                    case "sentinel":
                        return (io.nop.stream.core.common.functions.FilterFunction<Integer>) v -> v >= 0;
                    case "identity":
                        return (io.nop.stream.core.common.functions.MapFunction<Integer, Integer>) v -> v;
                    case "keyMod2":
                        return (io.nop.stream.core.common.functions.KeySelector<Integer, Integer>) v -> v % 2;
                    case "sum":
                        return (io.nop.stream.core.common.functions.ReduceFunction<Integer>) Integer::sum;
                    default:
                        throw new IllegalArgumentException("unknown ref " + ref);
                }
            }
        };
        // registry for keyExpr keyed by node id (the launcher's XPL decorator is not
        // on the runtime-module classpath; refs are explicit test bindings)
        AssemblyContext ctx = new AssemblyContext(new AssemblyContext.FunctionResolver() {
            private final Map<String, Object> byId = new HashMap<>();

            {
                byId.put("reduce1", base.resolve("sum", io.nop.stream.core.common.functions.ReduceFunction.class));
            }

            @Override
            public Object resolve(String ref, Class<?> expectedType) {
                if (byId.containsKey(ref)) {
                    return byId.get(ref);
                }
                return base.resolve(ref, expectedType);
            }
        });
        GraphIRBuilder b = new GraphIRBuilder();
        b.operator("filter1", "filter", n -> n.getParams().put("source", "sentinel"));
        b.operator("map1", "map", n -> n.getParams().put("source", "identity"));
        b.operator("reduce1", "reduce", n -> {
            n.getParams().put("source", "reduce1");
            io.nop.stream.core.model.graph.KeyingSpec keying =
                    new io.nop.stream.core.model.graph.KeyingSpec();
            keying.setKeyExpr("keyMod2");
            keying.setMaxParallelism(128);
            n.setKeying(keying);
        });
        b.source("paced", s -> {
            s.getParams().put("bean", "pacedSource");
            s.getOutputs().add("raw");
        });
        b.sink("committed", s -> {
            s.getParams().put("bean", "diffSink");
            s.setInput("summed");
        });
        b.stream("raw", "paced", "filter1", st -> {
        });
        b.stream("sentineled", "filter1", "map1", st -> {
        });
        b.stream("mapped", "map1", "reduce1", st -> {
            io.nop.stream.core.model.graph.EdgePartitioning part =
                    new io.nop.stream.core.model.graph.EdgePartitioning();
            part.setType("HASH");
            part.setKeyExpr("keyMod2");
            st.setPartitioning(part);
        });
        b.stream("summed", "reduce1", "committed", st -> {
        });
        GraphIR ir = b.build();
        return new IrJobGraphCompiler(ir, ctx).compile("ir-diff-ir-keyed");
    }

    @Test
    void irKeyedRestoreContinuationMatchesLegacySemantics() throws Exception {
        Path irKeyedDir = Files.createTempDirectory("ir-diff-ir-keyed");
        List<Integer> run1 = Collections.synchronizedList(new ArrayList<>());
        Functions f1 = new Functions("ir-diff-ir-keyed", run1, new java.util.concurrent.atomic.AtomicInteger(0));
        GraphModelCheckpointExecutor.executeWithCheckpoint(
                irKeyedJobGraph(f1, INPUT), "ir-diff-ir-keyed", config(irKeyedDir, "ir-diff-ir-keyed"));

        List<Integer> run2 = Collections.synchronizedList(new ArrayList<>());
        Functions f2 = new Functions("ir-diff-ir-keyed", run2, new java.util.concurrent.atomic.AtomicInteger(0));
        GraphModelCheckpointExecutor.executeWithCheckpoint(
                irKeyedJobGraph(f2, INPUT), "ir-diff-ir-keyed", config(irKeyedDir, "ir-diff-ir-keyed"));

        // restore continuation (same invariant the legacy dual-run harness pins):
        // run 2 emits one value per input; even indices = key-0 emissions whose
        // consecutive diffs are 2,4,...,38; odd = key-1 with diffs 3,5,...,39; each
        // key's first run-2 emission must start from a RESTORED (non-zero, run-1)
        // accumulator — a fresh start would emit the bare first input.
        assertEquals(INPUT.size(), run2.size(), "run 2 emits one value per input");
        int key0First = run2.get(0) - 0;
        int key1First = run2.get(1) - 1;
        assertTrue(key0First > 0, "key-0 run-2 must start from a restored accumulator");
        assertTrue(run1.contains(key0First), "key-0 restored accumulator must be a run-1 value");
        assertTrue(key1First > 1, "key-1 run-2 must start from a restored accumulator");
        assertTrue(run1.contains(key1First), "key-1 restored accumulator must be a run-1 value");
        for (int i = 2; i < run2.size(); i++) {
            int key = i % 2;
            assertEquals(2L * (i / 2) + key,
                    run2.get(i) - (long) run2.get(i - 2),
                    "continuation diff at step " + i + " (key " + key + ")");
        }
    }

    // ==================== IR leg ====================

    private static JobGraph irJobGraph(Functions fns) {
        AssemblyContext.FunctionResolver resolver = new AssemblyContext.FunctionResolver() {
            @Override
            public Object resolve(String ref, Class<?> expectedType) {
                switch (ref) {
                    case "pacedSource":
                        return (SourceFunction<Integer>) fns.source;
                    case "diffSink":
                        return fns.sink;
                    case "sentinel":
                        return (io.nop.stream.core.common.functions.FilterFunction<Integer>) v -> v >= 0;
                    case "identity":
                        return (io.nop.stream.core.common.functions.MapFunction<Integer, Integer>) v -> v;
                    default:
                        throw new IllegalArgumentException("unknown ref " + ref);
                }
            }
        };
        AssemblyContext ctx = new AssemblyContext(resolver);
        GraphIRBuilder b = new GraphIRBuilder();
        b.operator("map1", "map", n -> n.getParams().put("source", "identity"));
        b.operator("filter1", "filter", n -> n.getParams().put("source", "sentinel"));
        b.source("paced", s -> {
            s.getParams().put("bean", "pacedSource");
            s.getOutputs().add("raw");
        });
        b.sink("committed", s -> {
            s.getParams().put("bean", "diffSink");
            s.setInput("mapped");
        });
        b.stream("raw", "paced", "filter1", st -> {
        });
        b.stream("sentineled", "filter1", "map1", st -> {
        });
        b.stream("mapped", "map1", "committed", st -> {
        });
        GraphIR ir = b.build();
        return new IrJobGraphCompiler(ir, ctx).compile("ir-diff-irpath");
    }

    // ==================== the differential ====================

    @Test
    void legacyAndIrCheckpointPathsAgree() throws Exception {
        Path legacyDir = Files.createTempDirectory("ir-diff-legacy");
        Path irDir = Files.createTempDirectory("ir-diff-ir");

        // ---- legacy: run1 + run2 (manifest-first restore)
        List<Integer> legacyRun1 = Collections.synchronizedList(new ArrayList<>());
        Functions l1 = new Functions("ir-diff-legacy", legacyRun1, new java.util.concurrent.atomic.AtomicInteger(0));
        GraphModelCheckpointExecutor.executeWithCheckpoint(
                legacyJobGraph(StreamExecutionEnvironment.createTestEnvironment(), l1.source, l1.sink),
                "ir-diff-legacy", config(legacyDir, "ir-diff-legacy"));
        assertEquals(frequency(INPUT), frequency(legacyRun1),
                "legacy run 1 commits exactly the declared input");

        List<Integer> legacyRun2 = Collections.synchronizedList(new ArrayList<>());
        Functions l2 = new Functions("ir-diff-legacy", legacyRun2, new java.util.concurrent.atomic.AtomicInteger(0));
        GraphModelCheckpointExecutor.executeWithCheckpoint(
                legacyJobGraph(StreamExecutionEnvironment.createTestEnvironment(), l2.source, l2.sink),
                "ir-diff-legacy", config(legacyDir, "ir-diff-legacy"));
        assertTrue(l2.sink.lastRestoredEpoch >= 0,
                "legacy run 2 must restore from a durable epoch (manifest-first), got "
                        + l2.sink.lastRestoredEpoch);

        // ---- IR: run1 + run2 (same semantics, IR compile path)
        List<Integer> irRun1 = Collections.synchronizedList(new ArrayList<>());
        Functions i1 = new Functions("ir-diff-ir", irRun1, new java.util.concurrent.atomic.AtomicInteger(0));
        GraphModelCheckpointExecutor.executeWithCheckpoint(
                irJobGraph(i1), "ir-diff-ir", config(irDir, "ir-diff-ir"));
        assertEquals(frequency(INPUT), frequency(irRun1),
                "IR run 1 commits exactly the declared input");

        List<Integer> irRun2 = Collections.synchronizedList(new ArrayList<>());
        Functions i2 = new Functions("ir-diff-ir", irRun2, new java.util.concurrent.atomic.AtomicInteger(0));
        GraphModelCheckpointExecutor.executeWithCheckpoint(
                irJobGraph(i2), "ir-diff-ir", config(irDir, "ir-diff-ir"));
        assertTrue(i2.sink.lastRestoredEpoch >= 0,
                "IR run 2 must restore from a durable epoch (manifest-first), got "
                        + i2.sink.lastRestoredEpoch);

        // ---- differential artifact 1: committed sink multisets agree across paths
        assertEquals(frequency(legacyRun1), frequency(irRun1),
                "run-1 committed sink multisets must agree across compile paths");

        // ---- differential artifact 2: epoch manifest whitelisted fields
        EpochManifest legacyManifest = loadLatestManifest(legacyDir, "ir-diff-legacy");
        EpochManifest irManifest = loadLatestManifest(irDir, "ir-diff-ir");
        assertEquals(legacyManifest.getCheckpointType(), irManifest.getCheckpointType(),
                "checkpointType");
        assertEquals(legacyManifest.getStateFormatVersion(), irManifest.getStateFormatVersion(),
                "stateFormatVersion");
        // WI4/WI6 identity contract: the vertex KEY differs by design — legacy =
        // generated chain name (vertex-<id>), IR = the IR node id. The differential
        // compares the SHAPE (subtask count + task-index set), not the identity.
        assertEquals(snapshotShapes(legacyManifest).size(), snapshotShapes(irManifest).size(),
                "taskSnapshots subtask count must agree across compile paths");
        assertEquals(taskIndices(legacyManifest), taskIndices(irManifest),
                "task-index sets must agree across compile paths");
        assertEquals(legacyManifest.getStreamModelFingerprint(),
                irManifest.getStreamModelFingerprint(),
                "v1 fingerprint retired: the producer is gone, both JobGraph entries carry none");
        // WI6 S-E2 convergence: both legs compile through the same IR face now.
        // The v1 fingerprint field stays null on both; each manifest carries the
        // IR fingerprint of ITS OWN source IR. Cross-leg fingerprint EQUALITY is
        // deliberately not asserted: the DataStream API assigns generated node
        // ids while the hand-built IR uses explicit ids — under the WI3/WI4
        // identity contract, differently-named but structurally equivalent jobs
        // legitimately produce different fingerprints (byte-identity is only
        // pinned for same-identity fixtures, see TestDualPathIREquivalence).
        assertNotNull(irManifest.getGraphIRFingerprint(),
                "IR-path manifest must persist the graphIRFingerprint");
        assertNotNull(legacyManifest.getGraphIRFingerprint(),
                "the DataStream-entry manifest must also persist the graphIRFingerprint");
    }

    private static EpochManifest loadLatestManifest(Path storageDir, String jobId) throws Exception {
        // Same loading contract as the harness's loadLatestPeriodicManifest: retained
        // epoch manifests via the storage API, latest CHECKPOINT-type entry.
        io.nop.stream.runtime.checkpoint.storage.LocalFileCheckpointStorage storage =
                new io.nop.stream.runtime.checkpoint.storage.LocalFileCheckpointStorage(
                        storageDir.toFile().getAbsolutePath());
        EpochManifest latest = null;
        long latestEpoch = -1;
        for (EpochManifest m : storage.loadRetainedEpochManifests(jobId, "pipeline-0", 10)) {
            if (m.getEpochId() > latestEpoch) {
                latestEpoch = m.getEpochId();
                latest = m;
            }
        }
        return latest;
    }

    private static List<String> snapshotShapes(EpochManifest manifest) {
        List<String> shapes = new ArrayList<>();
        if (manifest.getTaskSnapshots() == null) {
            return shapes;
        }
        List<String> keys = new ArrayList<>();
        for (TaskLocation loc : manifest.getTaskSnapshots().keySet()) {
            keys.add(loc.getVertexId() + "#" + loc.getTaskIndex());
        }
        Collections.sort(keys);
        shapes.addAll(keys);
        return shapes;
    }

    private static List<Integer> taskIndices(EpochManifest manifest) {
        List<Integer> indices = new ArrayList<>();
        if (manifest.getTaskSnapshots() != null) {
            for (TaskLocation loc : manifest.getTaskSnapshots().keySet()) {
                indices.add(loc.getTaskIndex());
            }
        }
        Collections.sort(indices);
        return indices;
    }

    private static Map<Integer, Integer> frequency(List<Integer> values) {
        Map<Integer, Integer> m = new HashMap<>();
        for (Integer v : values) {
            m.merge(v, 1, Integer::sum);
        }
        return m;
    }
}

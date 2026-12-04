package io.nop.devtools.recorder;

import io.nop.api.core.exceptions.NopException;
import io.nop.devtools.recorder.export.RecordingBundleData;
import io.nop.devtools.recorder.export.RecordingBundleExporter;
import io.nop.devtools.recorder.lineage.LineageEntityMeta;
import io.nop.devtools.recorder.lineage.RecordedStep;
import io.nop.devtools.recorder.lineage.LineageEntityMetaProvider;
import io.nop.devtools.recorder.replay.PreservePkFixtureLoader;
import io.nop.devtools.recorder.replay.ReplayEngineAdapter;
import io.nop.devtools.recorder.replay.ReplayResult;
import io.nop.devtools.recorder.replay.RecordingBundlePlayer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_MATCH_FAIL;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_PROTOCOL_UNSUPPORTED;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_REPLAY_ENV_MISSING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class TestRecordingBundlePlayer {
    @TempDir
    File tempDir;

    private final Map<String, LineageEntityMeta> metas = new LinkedHashMap<>();
    private final LineageEntityMetaProvider provider = metas::get;

    private LineageEntityMeta entity(String name, String... pkCols) {
        LineageEntityMeta meta = new LineageEntityMeta(name);
        for (String pk : pkCols)
            meta.column(pk, new LineageEntityMeta.ColumnMeta(pk, "Long", true, true));
        metas.put(name, meta);
        return meta;
    }

    /** 构造两步骤 bundle：step0 新建 Order（响应产出 1001），step1 用该 ID 更新。 */
    private File exportTwoStepBundle(String dirName) {
        entity("io.nop.demo.Order", "orderId");

        RecordedStep s0 = new RecordedStep(0, "req-0", "graphql", "createOrder", 0, 0);
        Map<String, Object> req0 = new LinkedHashMap<>();
        req0.put("query", "mutation { createOrder }");
        s0.setRequest(req0);
        Map<String, Object> resp0 = new LinkedHashMap<>();
        resp0.put("status", 0);
        resp0.put("data", Map.of("createOrder", Map.of("orderId", 1001L)));
        s0.setResponse(resp0);

        // 新建行在 step0 提交：step1 引用其产出 ID
        Map<String, Object> write = new LinkedHashMap<>();
        write.put("entity", "io.nop.demo.Order");
        write.put("rowKey", "Order#1001");
        write.put("op", "insert");
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("orderId", 1001L);
        write.put("afterData", after);
        s0.setCommittedWrites(List.of(write));

        RecordedStep s1 = new RecordedStep(1, "req-1", "graphql", "updateOrder", 1, 1);
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("orderId", 1001L);
        Map<String, Object> req1 = new LinkedHashMap<>();
        req1.put("query", "mutation { updateOrder }");
        req1.put("variables", variables);
        s1.setRequest(req1);
        Map<String, Object> resp1 = new LinkedHashMap<>();
        resp1.put("status", 0);
        resp1.put("data", Map.of("updateOrder", Map.of("orderId", 1001L)));
        s1.setResponse(resp1);

        RecordingBundleData data = new RecordingBundleData("session-replay", "two-step");
        List<RecordedStep> steps = new ArrayList<>();
        steps.add(s0);
        steps.add(s1);
        data.setSteps(steps);

        File bundleDir = new File(tempDir, dirName);
        new RecordingBundleExporter(provider).export(data, bundleDir,
                io.nop.devtools.recorder.export.IRecordingBundleExporter.FORMAT_DIR_REF);
        return bundleDir;
    }

    static final class CapturingAdapter extends ReplayEngineAdapter {
        final List<Map<String, Object>> received = new ArrayList<>();

        CapturingAdapter() {
            super(null, null);
        }

        @Override
        public Object executeGraphqlOrRest(Map<String, Object> request) {
            received.add(new LinkedHashMap<>(request));
            String query = String.valueOf(request.get("query"));
            if (query.contains("createOrder")) {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", 0);
                out.put("data", Map.of("createOrder", Map.of("orderId", 1001L)));
                return out;
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", 0);
            out.put("data", Map.of("updateOrder", Map.of("orderId", 1001L)));
            return out;
        }
    }

    @Test
    public void testMultiStepReplayWithDynamicVarBackfill() {
        File bundleDir = exportTwoStepBundle("replay-ok");
        CapturingAdapter adapter = new CapturingAdapter();

        RecordingBundlePlayer player = new RecordingBundlePlayer(null, null, null,
                entity -> List.of(Map.of("orderId", 1001L, "status", 1)), adapter);
        ReplayResult result = player.replay(bundleDir);

        assertEquals(2, result.stepResults().size());
        assertEquals(1001L, result.extractedVars().get("Order_orderId"));
        // 第二步请求入参按 stdDataType 还原为原生 Long
        @SuppressWarnings("unchecked")
        Map<String, Object> step1Request = adapter.received.get(1);
        @SuppressWarnings("unchecked")
        Map<String, Object> variables = (Map<String, Object>) step1Request.get("variables");
        assertEquals(1001L, variables.get("orderId"));
    }

    @Test
    public void testExpectedTableMismatchFailsExplicitly() {
        File bundleDir = exportTwoStepBundle("replay-mismatch");
        CapturingAdapter adapter = new CapturingAdapter();
        RecordingBundlePlayer player = new RecordingBundlePlayer(null, null, null,
                entity -> List.of(Map.of("orderId", 9999L)), adapter);
        NopException e = assertThrows(NopException.class, () -> player.replay(bundleDir));
        assertEquals(ERR_DEVTOOLS_RECORDER_MATCH_FAIL.getErrorCode(), e.getErrorCode());
    }

    @Test
    public void testHttpRawStepRejectedWithCaptureGap() {
        entity("io.nop.demo.Order", "orderId");
        RecordedStep s0 =
                new io.nop.devtools.recorder.lineage.RecordedStep(0, "req-0", "http-raw", "raw", 0, 0);
        s0.setRequest(new LinkedHashMap<>(Map.of("path", "/legacy")));
        s0.setResponse(new LinkedHashMap<>(Map.of("status", 200)));
        RecordingBundleData data = new RecordingBundleData("session-raw", "raw");
        data.setSteps(List.of(s0));
        File bundleDir = new File(tempDir, "replay-raw");
        new RecordingBundleExporter(provider).export(data, bundleDir,
                io.nop.devtools.recorder.export.IRecordingBundleExporter.FORMAT_DIR_REF);

        CapturingAdapter adapter = new CapturingAdapter();
        RecordingBundlePlayer player = new RecordingBundlePlayer(null, null, null, null, adapter);
        NopException e = assertThrows(NopException.class, () -> player.replay(bundleDir));
        assertEquals(ERR_DEVTOOLS_RECORDER_PROTOCOL_UNSUPPORTED.getErrorCode(), e.getErrorCode());
    }

    @Test
    public void testMissingEngineFailsExplicitly() {
        File bundleDir = exportTwoStepBundle("replay-no-engine");
        RecordingBundlePlayer player = new RecordingBundlePlayer(null, null, null, null, null);
        NopException e = assertThrows(NopException.class, () -> player.replay(bundleDir));
        assertEquals(ERR_DEVTOOLS_RECORDER_REPLAY_ENV_MISSING.getErrorCode(), e.getErrorCode());
    }

    @Test
    public void testFixtureLoadChannelInvokedWhenBackendFixtureLayerEnabled() throws Exception {
        entity("io.nop.demo.Order", "orderId");
        RecordedStep s0 =
                new io.nop.devtools.recorder.lineage.RecordedStep(0, "req-0", "graphql", "noop", 0, 0);
        s0.setRequest(new LinkedHashMap<>(Map.of("query", "query { ping }")));
        s0.setResponse(new LinkedHashMap<>(Map.of("status", 0)));
        RecordingBundleData data = new RecordingBundleData("session-fix", "fixture");
        data.setSteps(List.of(s0));
        Map<String, Object> preset = new LinkedHashMap<>();
        preset.put("orderId", 9001L);
        data.setReadSetRows(Map.of("io.nop.demo.Order", new ArrayList<>(List.of(preset))));

        File bundleDir = new File(tempDir, "replay-fixture");
        new RecordingBundleExporter(provider).export(data, bundleDir,
                io.nop.devtools.recorder.export.IRecordingBundleExporter.FORMAT_DIR_REF);

        List<String> loaded = new ArrayList<>();
        RecordingBundlePlayer player = new RecordingBundlePlayer(
                new PreservePkFixtureLoader(provider),
                (entityName, row) -> loaded.add(entityName),
                null, entity -> List.of(), new CapturingAdapter());
        ReplayResult result = player.replay(bundleDir);
        assertEquals(1, loaded.size());
        assertTrue(result.captureGaps().stream().anyMatch(g -> "fixture-loaded".equals(g.get("kind"))));
    }
}

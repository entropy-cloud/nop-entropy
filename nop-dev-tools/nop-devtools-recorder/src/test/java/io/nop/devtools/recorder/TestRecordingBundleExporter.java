package io.nop.devtools.recorder;

import io.nop.api.core.exceptions.NopException;
import io.nop.autotest.bundle.FixtureBundleValidator;
import io.nop.devtools.recorder.export.RecordingBundleData;
import io.nop.devtools.recorder.export.RecordingBundleExporter;
import io.nop.devtools.recorder.lineage.LineageEntityMeta;
import io.nop.devtools.recorder.lineage.LineageEntityMetaProvider;
import io.nop.devtools.recorder.lineage.RecordedStep;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_UNMASKED_SENSITIVE_COLUMN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class TestRecordingBundleExporter {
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

    private RecordedStep step(int index) {
        RecordedStep step = new RecordedStep(index, "req-" + index, "graphql", "op" + index, index, index);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("query", "mutation { op" + index + " }");
        step.setRequest(request);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("status", 0);
        step.setResponse(response);
        return step;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readManifest(File bundleDir) throws Exception {
        String text = Files.readString(new File(bundleDir, "manifest.json5").toPath());
        return (Map<String, Object>) io.nop.core.lang.json.JsonTool.parseNonStrict(text);
    }

    @Test
    public void testExportDirBundleShape() throws Exception {
        entity("io.nop.demo.Order", "orderId");
        RecordedStep step = step(0);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("orderId", 1001L);
        Map<String, Object> write = new LinkedHashMap<>();
        write.put("entity", "io.nop.demo.Order");
        write.put("rowKey", "Order#1");
        write.put("op", "insert");
        write.put("afterData", after);
        step.setCommittedWrites(List.of(write));

        RecordingBundleData data = new RecordingBundleData("session-1", "demo");
        data.setSteps(List.of(step));
        data.setEnvFingerprint(Map.of("dbDialect", "h2"));
        data.setClockAnchor(Map.of("originEpochMs", 1700000000000L));

        File bundleDir = new File(tempDir, "bundle");
        Map<String, Object> result = new RecordingBundleExporter(provider).export(data, bundleDir,
                IRecordingBundleExporter_FOR_DIR());

        assertEquals("bundle-dir-ref", result.get("format"));
        assertTrue(new File(bundleDir, "causality.json").exists());
        assertTrue(new File(bundleDir, "vars-lineage.json5").exists());
        assertTrue(new File(bundleDir, "backend/steps/001_op0.request.json5").exists());
        assertTrue(new File(bundleDir, "backend/steps/001_op0.response.json5").exists());
        assertTrue(new File(bundleDir, "backend/expected/tables/io.nop.demo.Order.csv").exists());
        assertFalse(new File(bundleDir, "backend/fixture").exists());

        Map<String, Object> manifest = readManifest(bundleDir);
        Map<String, Object> layers = (Map<String, Object>) manifest.get("layers");
        assertEquals(Boolean.FALSE, layers.get("backendFixture"));
        assertEquals(Boolean.TRUE, layers.get("backendSteps"));
        assertNotNull(((Map<String, Object>) manifest.get("checksums")).get("causality.json"));
        assertEquals("h2", ((Map<String, Object>) manifest.get("envFingerprint")).get("dbDialect"));
    }

    private String IRecordingBundleExporter_FOR_DIR() {
        return io.nop.devtools.recorder.export.IRecordingBundleExporter.FORMAT_DIR_REF;
    }

    @Test
    public void testEmptyReadSetSkipsFixtureDirectoryAndValidator() throws Exception {
        entity("io.nop.demo.Order", "orderId");
        RecordingBundleData data = new RecordingBundleData("session-2", "pure-insert");
        data.setSteps(List.of(step(0)));

        File bundleDir = new File(tempDir, "bundle2");
        new RecordingBundleExporter(provider).export(data, bundleDir,
                io.nop.devtools.recorder.export.IRecordingBundleExporter.FORMAT_DIR_REF);

        assertFalse(new File(bundleDir, "backend/fixture").exists());
        assertEquals(Boolean.FALSE, ((Map<String, Object>) readManifest(bundleDir).get("layers")).get("backendFixture"));
    }

    @Test
    public void testNonEmptyReadSetProducesValidatedFixture() throws Exception {
        entity("io.nop.demo.Order", "orderId");
        RecordingBundleData data = new RecordingBundleData("session-3", "with-fixture");
        data.setSteps(List.of(step(0)));
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("orderId", 9001L);
        row.put("remark", "preset");
        data.setReadSetRows(Map.of("io.nop.demo.Order", new ArrayList<>(List.of(row))));

        File bundleDir = new File(tempDir, "bundle3");
        new RecordingBundleExporter(provider).export(data, bundleDir,
                io.nop.devtools.recorder.export.IRecordingBundleExporter.FORMAT_DIR_REF);

        File fixtureDir = new File(bundleDir, "backend/fixture");
        assertTrue(new File(fixtureDir, "snapshots/init/io.nop.demo.Order.csv").exists());
        assertEquals(Boolean.TRUE,
                ((Map<String, Object>) readManifest(bundleDir).get("layers")).get("backendFixture"));
        assertEquals("preserve-pk", readManifest(bundleDir).get("backendFixtureLoadMode"));

        new FixtureBundleValidator().validate(fixtureDir);
    }

    @Test
    public void testSensitiveColumnMaskingWithPrecisionSafePlaceholder() throws Exception {
        LineageEntityMeta user = entity("io.nop.demo.User", "id");
        user.column("password", new LineageEntityMeta.ColumnMeta("password", "String", false, false, 10));

        RecordingBundleData data = new RecordingBundleData("session-4", "masked");
        data.setSteps(List.of(step(0)));
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", 1L);
        row.put("password", "plaintext-secret");
        data.setReadSetRows(Map.of("io.nop.demo.User", new ArrayList<>(List.of(row))));

        File bundleDir = new File(tempDir, "bundle4");
        new RecordingBundleExporter(provider).export(data, bundleDir,
                io.nop.devtools.recorder.export.IRecordingBundleExporter.FORMAT_DIR_REF);

        List<String> lines = Files.readAllLines(new File(bundleDir,
                "backend/fixture/snapshots/init/io.nop.demo.User.csv").toPath());
        // 短列宽（precision=10）→ 截断安全占位符，绝不写出明文
        assertTrue(lines.stream().anyMatch(l -> l.contains("MASKED-BUNDLE-SEED") || l.contains("MASK")));
        assertFalse(lines.stream().anyMatch(l -> l.contains("plaintext-secret")));
    }

    @Test
    public void testFailClosedOnTooNarrowSensitiveColumn() {
        LineageEntityMeta user = entity("io.nop.demo.User", "id");
        user.column("password", new LineageEntityMeta.ColumnMeta("password", "String", false, false, 2));

        RecordingBundleData data = new RecordingBundleData("session-5", "fail-closed");
        data.setSteps(List.of(step(0)));
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", 1L);
        row.put("password", "x");
        data.setReadSetRows(Map.of("io.nop.demo.User", new ArrayList<>(List.of(row))));

        NopException e = assertThrows(NopException.class, () -> new RecordingBundleExporter(provider)
                .export(data, new File(tempDir, "bundle5"),
                        io.nop.devtools.recorder.export.IRecordingBundleExporter.FORMAT_DIR_REF));
        assertEquals(ERR_DEVTOOLS_RECORDER_UNMASKED_SENSITIVE_COLUMN.getErrorCode(), e.getErrorCode());
    }

    @Test
    public void testZipBase64ExplicitlyUnsupported() {
        RecordingBundleData data = new RecordingBundleData("session-6", "zip");
        NopException e = assertThrows(NopException.class, () -> new RecordingBundleExporter(provider)
                .export(data, new File(tempDir, "bundle6"),
                        io.nop.devtools.recorder.export.IRecordingBundleExporter.FORMAT_ZIP_BASE64));
        assertEquals(io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_EXPORT_FORMAT_UNSUPPORTED
                .getErrorCode(), e.getErrorCode());
    }

    @Test
    public void testChecksumsDetectTampering() throws Exception {
        entity("io.nop.demo.Order", "orderId");
        RecordingBundleData data = new RecordingBundleData("session-7", "tamper");
        data.setSteps(List.of(step(0)));
        File bundleDir = new File(tempDir, "bundle7");
        new RecordingBundleExporter(provider).export(data, bundleDir,
                io.nop.devtools.recorder.export.IRecordingBundleExporter.FORMAT_DIR_REF);

        // 回放器校验和门禁：篡改 causality.json 必须快速失败
        io.nop.devtools.recorder.replay.RecordingBundlePlayer player =
                new io.nop.devtools.recorder.replay.RecordingBundlePlayer(null, null, null, null, null);
        Files.writeString(new File(bundleDir, "causality.json").toPath(), "{}");
        NopException e = assertThrows(NopException.class, () -> player.replay(bundleDir));
        assertEquals(io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_BUNDLE_CHECKSUM_MISMATCH
                .getErrorCode(), e.getErrorCode());
    }
}

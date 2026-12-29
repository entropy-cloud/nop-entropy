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

    // ==== FT6.1（plan 2607）：bundle-zip-base64 形态 ====

    /** zip 往返：解压后逐文件与 dir 形态一致 + bundleSha256 一致。 */
    @Test
    public void testExportZipBase64RoundTrip() throws Exception {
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

        RecordingBundleData data = new RecordingBundleData("session-zip", "demo-zip");
        data.setSteps(List.of(step));

        File zipDir = new File(tempDir, "bundle-zip");
        Map<String, Object> result = new RecordingBundleExporter(provider).export(data, zipDir,
                io.nop.devtools.recorder.export.IRecordingBundleExporter.FORMAT_ZIP_BASE64);

        assertEquals("bundle-zip-base64", result.get("format"));
        String base64 = (String) result.get("bundleBase64");
        assertTrue(base64 != null && !base64.isEmpty());
        assertEquals(((Number) result.get("sizeBytes")).longValue(),
                java.util.Base64.getDecoder().decode(base64).length);

        // 解压逐文件比对 dir 形态
        File roundTripDir = new File(tempDir, "roundtrip");
        unzip(java.util.Base64.getDecoder().decode(base64), roundTripDir);
        File dirRef = new File(tempDir, "bundle-dir-ref");
        new RecordingBundleExporter(provider).export(data, dirRef,
                io.nop.devtools.recorder.export.IRecordingBundleExporter.FORMAT_DIR_REF);

        List<String> zipFiles = new java.util.ArrayList<>();
        listRel(roundTripDir, "", zipFiles);
        List<String> dirFiles = new java.util.ArrayList<>();
        listRel(dirRef, "", dirFiles);
        java.util.Collections.sort(zipFiles);
        java.util.Collections.sort(dirFiles);
        assertEquals(dirFiles, zipFiles, "zip 往返文件清单必须与 dir 形态一致");
        for (String rel : dirFiles) {
            if (rel.equals("manifest.json5")) {
                // bundleId 为每次导出随机 UUID——manifest 比对剥离 bundleId 行
                String a = Files.readString(new File(dirRef, rel).toPath())
                        .replaceAll("\"bundleId\": \"[^\"]*\"", "");
                String b = Files.readString(new File(roundTripDir, rel).toPath())
                        .replaceAll("\"bundleId\": \"[^\"]*\"", "");
                assertEquals(a, b, "manifest（除 bundleId）必须一致");
                continue;
            }
            assertEquals(Files.readString(new File(dirRef, rel).toPath()),
                    Files.readString(new File(roundTripDir, rel).toPath()), "文件内容必须一致: " + rel);
        }
        // SHA-256 与解压字节一致
        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
        byte[] hash = digest.digest(java.util.Base64.getDecoder().decode(base64));
        StringBuilder sb = new StringBuilder();
        for (byte b : hash)
            sb.append(String.format("%02x", b));
        assertEquals(sb.toString(), result.get("bundleSha256"));
    }

    /** 超帧预算显式失败（不可静默截断）。 */
    @Test
    public void testExportZipFrameBudgetExceededFailsExplicitly() throws Exception {
        entity("io.nop.demo.Order", "orderId");
        RecordingBundleData data = new RecordingBundleData("session-big", "big");
        data.setSteps(List.of(step(0)));

        RecordingBundleExporter exporter = new RecordingBundleExporter(provider) {
            @Override
            protected int frameBudgetBytes() {
                return 16; // 人为压低预算
            }
        };
        NopException e = assertThrows(NopException.class,
                () -> exporter.export(data, new File(tempDir, "bundle-big"),
                        io.nop.devtools.recorder.export.IRecordingBundleExporter.FORMAT_ZIP_BASE64));
        assertEquals(io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_EXPORT_FRAME_BUDGET_EXCEEDED
                .getErrorCode(), e.getErrorCode());
    }

    private static void listRel(File dir, String prefix, List<String> out) {
        File[] children = dir.listFiles();
        if (children == null)
            return;
        for (File child : children) {
            String rel = prefix.isEmpty() ? child.getName() : prefix + "/" + child.getName();
            if (child.isDirectory())
                listRel(child, rel, out);
            else
                out.add(rel);
        }
    }

    private static void unzip(byte[] bytes, File targetDir) throws Exception {
        try (java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(
                new java.io.ByteArrayInputStream(bytes))) {
            java.util.zip.ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                File out = new File(targetDir, entry.getName());
                if (entry.isDirectory()) {
                    out.mkdirs();
                    continue;
                }
                out.getParentFile().mkdirs();
                java.nio.file.Files.copy(zis, out.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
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
    public void testFailClosedLeavesNoBundleOnDisk() {
        // R2.4（plan 2718）：fail-closed 泄漏写出修复——主 findViolation 路径（未标记脱敏的
        // password 列）抛错后 bundleDir 不得残留任何敏感明文文件
        LineageEntityMeta user = entity("io.nop.demo.User", "id");
        user.column("password", new LineageEntityMeta.ColumnMeta("password", "String", false, false, 2));

        RecordingBundleData data = new RecordingBundleData("session-5b", "fail-closed-no-leak");
        data.setSteps(List.of(step(0)));
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", 1L);
        row.put("password", "plaintext-secret-value");
        data.setReadSetRows(Map.of("io.nop.demo.User", new ArrayList<>(List.of(row))));

        File bundleDir = new File(tempDir, "bundle5b");
        NopException e = assertThrows(NopException.class, () -> new RecordingBundleExporter(provider)
                .export(data, bundleDir,
                        io.nop.devtools.recorder.export.IRecordingBundleExporter.FORMAT_DIR_REF));
        assertEquals(ERR_DEVTOOLS_RECORDER_UNMASKED_SENSITIVE_COLUMN.getErrorCode(), e.getErrorCode());
        assertFalse(bundleDir.exists() && bundleDir.listFiles() != null && bundleDir.listFiles().length > 0,
                "fail-closed 后 bundleDir 不得残留文件（泄漏写出红线）");
    }

    @Test
    public void testZipBase64ExplicitlyUnsupported() {
        // FT6.1（plan 2607）落地后 zip-base64 已受支持——2598 时代的 deferred 显式失败语义
        // 由 testExportZipBase64RoundTrip / testExportZipFrameBudgetExceededFailsExplicitly 承接
        RecordingBundleData data = new RecordingBundleData("session-6", "zip");
        Map<String, Object> result = new RecordingBundleExporter(provider)
                .export(data, new File(tempDir, "bundle6"),
                        io.nop.devtools.recorder.export.IRecordingBundleExporter.FORMAT_ZIP_BASE64);
        assertEquals("bundle-zip-base64", result.get("format"));
        assertTrue(result.get("bundleBase64") != null);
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

package io.nop.devtools.recorder;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.FileHelper;
import io.nop.devtools.recorder.export.RecordingBundleAssembler;
import io.nop.devtools.recorder.export.RecordingBundleData;
import io.nop.devtools.recorder.export.RecordingBundleExporter;
import io.nop.devtools.recorder.lineage.LineageEntityMeta;
import io.nop.devtools.recorder.lineage.LineageEntityMetaProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_EXPORT_FORMAT_UNSUPPORTED;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_EXPORT_DIR_OUTSIDE_ROOT;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_INVALID_STATE;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_SESSION_NOT_FOUND;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class TestRecordingGatewaySpiExport {
    @TempDir
    File tempDir;

    private final Map<String, LineageEntityMeta> metas = new LinkedHashMap<>();
    private final LineageEntityMetaProvider provider = metas::get;

    private LiveRecordingSession sealedSession(RecordingSessionManager manager, String gatewaySessionId) {
        LiveRecordingSession session = manager.create(gatewaySessionId, "user-1");
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("kind", "http-request-start");
        entry.put("serverSeq", session.nextServerSeq());
        entry.put("path", "/r/Order__find");
        entry.put("method", "POST");
        entry.put("headers", Map.of("authorization", "***"));
        session.append(entry, 64);

        Map<String, Object> ormChange = new LinkedHashMap<>();
        ormChange.put("kind", "orm-change");
        ormChange.put("entity", "io.nop.demo.Order");
        ormChange.put("rowKey", "io.nop.demo.Order#9001");
        ormChange.put("op", "update");
        ormChange.put("beforeImage", Map.of("orderId", 9001L, "remark", "preset"));
        ormChange.put("afterImage", Map.of("orderId", 9001L, "remark", "updated"));
        session.append(ormChange, 128);

        return manager.stop(session.recordingSessionId());
    }

    @Test
    public void testExportProducesDirBundleAndMarksExported() {
        RecordingSessionManager manager = new RecordingSessionManager();
        RecordingGatewaySpi spi = new RecordingGatewaySpi(manager,
                new RecordingBundleExporter(provider), null);
        spi.setExportRootDir(tempDir);
        LiveRecordingSession session = sealedSession(manager, "gw-1");

        File bundleDir = new File(tempDir, "gw-bundle");
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("bundleDir", bundleDir.getAbsolutePath());
        Map<String, Object> result = spi.export(session.recordingSessionId(), options);

        assertEquals("bundle-dir-ref", result.get("format"));
        assertTrue(new File(bundleDir, "manifest.json5").exists());
        assertTrue(new File(bundleDir, "causality.json").exists());
        // 导出后状态机进入 EXPORTED
        assertEquals(RecordingState.EXPORTED, session.state());

        // T-4d：EXPORTED 会话已从表移除——再次 export 显式 session-not-found（fail-closed）
        NopException again = assertThrows(NopException.class,
                () -> spi.export(session.recordingSessionId(), options));
        assertEquals(ERR_DEVTOOLS_RECORDER_SESSION_NOT_FOUND.getErrorCode(), again.getErrorCode());
    }

    @Test
    public void testExportUnsealedSessionRejected() {
        RecordingSessionManager manager = new RecordingSessionManager();
        RecordingGatewaySpi spi = new RecordingGatewaySpi(manager,
                new RecordingBundleExporter(provider), null);
        LiveRecordingSession session = manager.create("gw-2", "user-1");
        NopException e = assertThrows(NopException.class,
                () -> spi.export(session.recordingSessionId(),
                        Map.of("bundleDir", tempDir.getAbsolutePath())));
        assertEquals(ERR_DEVTOOLS_RECORDER_INVALID_STATE.getErrorCode(), e.getErrorCode());
    }

    @Test
    public void testZipBase64ExplicitlyUnsupported() {
        // FT6.1（plan 2607）落地后 zip-base64 经 SPI 受支持——2598 时代 deferred 显式失败
        // 语义翻转（zip 往返/超预算断言见 TestRecordingBundleExporter）
        RecordingSessionManager manager = new RecordingSessionManager();
        RecordingGatewaySpi spi = new RecordingGatewaySpi(manager,
                new RecordingBundleExporter(provider), null);
        spi.setExportRootDir(tempDir);
        LiveRecordingSession session = sealedSession(manager, "gw-3");
        Map<String, Object> result = spi.export(session.recordingSessionId(),
                Map.of("format", "bundle-zip-base64", "bundleDir", tempDir.getAbsolutePath()));
        assertEquals("bundle-zip-base64", result.get("format"));
        assertTrue(result.get("bundleBase64") != null);
    }

    @Test
    public void testExportFailureCleansPartialBundleDir() {
        // P2 triage F-09：导出器中途失败（如敏感列门禁）时清理残留 bundle 目录，
        // 磁盘状态与会话仍 SEALED 可重试保持一致
        RecordingSessionManager manager = new RecordingSessionManager();
        io.nop.devtools.recorder.export.IRecordingBundleExporter failing =
                (data, dir, format) -> {
                    new File(dir, "partial.txt").getParentFile().mkdirs();
                    FileHelper.writeText(new File(dir, "partial.txt"), "partial", null);
                    throw new IllegalStateException("boom");
                };
        RecordingGatewaySpi spi = new RecordingGatewaySpi(manager, failing, null);
        spi.setExportRootDir(tempDir);
        LiveRecordingSession session = sealedSession(manager, "gw-fail");

        File bundleDir = new File(tempDir, "gw-bundle-fail");
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("bundleDir", bundleDir.getAbsolutePath());
        assertThrows(IllegalStateException.class, () -> spi.export(session.recordingSessionId(), options));

        assertFalse(bundleDir.exists(), "partial bundle dir must be cleaned on export failure");
        assertEquals(RecordingState.SEALED, session.state());
    }

    @Test
    public void testExportUnknownSession() {
        RecordingSessionManager manager = new RecordingSessionManager();
        RecordingGatewaySpi spi = new RecordingGatewaySpi(manager,
                new RecordingBundleExporter(provider), null);
        NopException e = assertThrows(NopException.class,
                () -> spi.export("missing", Map.of()));
        assertEquals(ERR_DEVTOOLS_RECORDER_SESSION_NOT_FOUND.getErrorCode(), e.getErrorCode());
    }

    @Test
    public void testAssemblerRegistersMissingBodyCaptureGap() {
        RecordingSessionManager manager = new RecordingSessionManager();
        LiveRecordingSession session = sealedSession(manager, "gw-4");

        RecordingBundleData data = new RecordingBundleAssembler().assemble(session, Map.of());
        assertEquals(1, data.steps().size());
        assertEquals("rest", data.steps().get(0).protocol());
        assertTrue(data.captureGaps().stream()
                .anyMatch(g -> "request-body-not-captured".equals(g.get("kind"))));
        // beforeImage 进入 readSet
        assertTrue(data.readSetRows().containsKey("io.nop.demo.Order"));
        assertEquals(1, data.readSetRows().get("io.nop.demo.Order").size());
    }

    @Test
    public void testOldConstructorWithoutExporterFailsExplicitly() {
        RecordingSessionManager manager = new RecordingSessionManager();
        RecordingGatewaySpi spi = new RecordingGatewaySpi(manager);
        LiveRecordingSession session = sealedSession(manager, "gw-5");
        // 未装配导出器：显式 unsupported，不静默成功
        NopException e = assertThrows(NopException.class,
                () -> spi.export(session.recordingSessionId(),
                        Map.of("bundleDir", tempDir.getAbsolutePath())));
        assertEquals(ERR_DEVTOOLS_RECORDER_EXPORT_FORMAT_UNSUPPORTED.getErrorCode(), e.getErrorCode());
    }

    // ==== plan 2646 Phase 6 T-4c：导出目录白名单 ====

    /** T-4c：bundleDir 逃逸到导出根之外（绝对路径）必须 fail-closed 拒绝且不写任何文件。 */
    @Test
    public void testExportRejectsBundleDirOutsideExportRoot() throws Exception {
        RecordingSessionManager manager = new RecordingSessionManager();
        RecordingGatewaySpi spi = new RecordingGatewaySpi(manager,
                new RecordingBundleExporter(provider), null);
        LiveRecordingSession session = sealedSession(manager, "gw-t4c-a");
        File outside = new File(tempDir, "outside-root");
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("bundleDir", outside.getAbsolutePath());
        NopException e = assertThrows(NopException.class,
                () -> spi.export(session.recordingSessionId(), options));
        assertEquals(ERR_DEVTOOLS_RECORDER_EXPORT_DIR_OUTSIDE_ROOT.getErrorCode(), e.getErrorCode());
        assertFalse(outside.exists(), "被拒绝的导出路径不得写出任何文件");
    }

    /** T-4c：`..` 穿越逃逸同样拒绝。 */
    @Test
    public void testExportRejectsTraversalEscape() throws Exception {
        RecordingSessionManager manager = new RecordingSessionManager();
        File root = new File(tempDir, "bundles-root");
        RecordingGatewaySpi spi = new RecordingGatewaySpi(manager,
                new RecordingBundleExporter(provider), null);
        spi.setExportRootDir(root);
        LiveRecordingSession session = sealedSession(manager, "gw-t4c-b");
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("bundleDir", new File(root, "sub/../../escape").getPath());
        NopException e = assertThrows(NopException.class,
                () -> spi.export(session.recordingSessionId(), options));
        assertEquals(ERR_DEVTOOLS_RECORDER_EXPORT_DIR_OUTSIDE_ROOT.getErrorCode(), e.getErrorCode());
        assertFalse(new File(tempDir, "escape").exists(), "穿越逃逸不得写出到根外的文件");
    }

    /** T-4c：根内符号链接指向根外时仍须 fail-closed，且不得写出根外文件。 */
    @Test
    public void testExportRejectsSymlinkEscape() throws Exception {
        RecordingSessionManager manager = new RecordingSessionManager();
        File root = new File(tempDir, "bundles-root-symlink");
        File outside = new File(tempDir, "outside-root-symlink");
        assertTrue(root.mkdirs());
        assertTrue(outside.mkdirs());
        Files.createSymbolicLink(new File(root, "link").toPath(), outside.toPath());
        RecordingGatewaySpi spi = new RecordingGatewaySpi(manager,
                new RecordingBundleExporter(provider), null);
        spi.setExportRootDir(root);
        LiveRecordingSession session = sealedSession(manager, "gw-t4c-d");
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("bundleDir", new File(root, "link/bundle").getAbsolutePath());

        NopException e = assertThrows(NopException.class,
                () -> spi.export(session.recordingSessionId(), options));
        assertEquals(ERR_DEVTOOLS_RECORDER_EXPORT_DIR_OUTSIDE_ROOT.getErrorCode(), e.getErrorCode());
        assertFalse(new File(outside, "bundle").exists(), "符号链接逃逸不得写出到根外");
    }

    /** T-4c：根内的相对子目录导出仍正常工作。 */
    @Test
    public void testExportAllowsBundleDirInsideRoot() {
        RecordingSessionManager manager = new RecordingSessionManager();
        File root = new File(tempDir, "bundles-root-in");
        RecordingGatewaySpi spi = new RecordingGatewaySpi(manager,
                new RecordingBundleExporter(provider), null);
        spi.setExportRootDir(root);
        LiveRecordingSession session = sealedSession(manager, "gw-t4c-c");
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("bundleDir", new File(root, "sub/bundle").getPath());
        Map<String, Object> result = spi.export(session.recordingSessionId(), options);
        assertEquals("bundle-dir-ref", result.get("format"));
        assertTrue(new File(root, "sub/bundle/manifest.json5").exists());
    }

    /** T-4d：export→EXPORTED 后会话从表移除、配额为 0。 */
    @Test
    public void testExportRemovesSessionFromTableAndQuota() {
        RecordingSessionManager manager = new RecordingSessionManager();
        RecordingGatewaySpi spi = new RecordingGatewaySpi(manager,
                new RecordingBundleExporter(provider), null);
        spi.setExportRootDir(tempDir);
        LiveRecordingSession session = sealedSession(manager, "gw-t4d-a");
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("bundleDir", tempDir.getAbsolutePath());
        spi.export(session.recordingSessionId(), options);
        assertEquals(0, manager.activeSessionCount(), "EXPORTED 后配额必须回收");
        assertFalse(manager.snapshot().containsKey(session.recordingSessionId()),
                "EXPORTED 会话必须从会话表移除");
    }
}

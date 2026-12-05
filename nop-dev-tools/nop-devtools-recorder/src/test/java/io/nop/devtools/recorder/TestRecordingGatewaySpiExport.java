package io.nop.devtools.recorder;

import io.nop.api.core.exceptions.NopException;
import io.nop.devtools.recorder.export.RecordingBundleAssembler;
import io.nop.devtools.recorder.export.RecordingBundleData;
import io.nop.devtools.recorder.export.RecordingBundleExporter;
import io.nop.devtools.recorder.lineage.LineageEntityMeta;
import io.nop.devtools.recorder.lineage.LineageEntityMetaProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_EXPORT_FORMAT_UNSUPPORTED;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_INVALID_STATE;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_SESSION_NOT_FOUND;
import static org.junit.jupiter.api.Assertions.assertEquals;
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

        NopException again = assertThrows(NopException.class,
                () -> spi.export(session.recordingSessionId(), options));
        assertEquals(ERR_DEVTOOLS_RECORDER_INVALID_STATE.getErrorCode(), again.getErrorCode());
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
        LiveRecordingSession session = sealedSession(manager, "gw-3");
        Map<String, Object> result = spi.export(session.recordingSessionId(),
                Map.of("format", "bundle-zip-base64", "bundleDir", tempDir.getAbsolutePath()));
        assertEquals("bundle-zip-base64", result.get("format"));
        assertTrue(result.get("bundleBase64") != null);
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
}

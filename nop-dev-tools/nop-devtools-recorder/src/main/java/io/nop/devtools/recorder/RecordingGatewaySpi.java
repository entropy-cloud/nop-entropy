/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.exceptions.NopException;
import io.nop.devtools.gateway.spi.IRecordingGatewaySpi;
import io.nop.devtools.recorder.export.IRecordingBundleExporter;
import io.nop.devtools.recorder.export.RecordingBundleAssembler;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_EXPORT_FORMAT_UNSUPPORTED;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_INVALID_STATE;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_SESSION_NOT_FOUND;

/**
 * 网关录制 SPI 的默认实现（plan 2598 Phase 3/4）：把 {@code record.*} 控制面接到
 * {@link RecordingSessionManager}；{@code export} 经 {@link IRecordingBundleExporter}
 * 产出 bundle-dir-ref 形态（zip-base64 显式 unsupported）。
 */
public class RecordingGatewaySpi implements IRecordingGatewaySpi {
    private final RecordingSessionManager sessionManager;
    private final IRecordingBundleExporter exporter;
    private final RecordingBundleAssembler assembler;

    public RecordingGatewaySpi(RecordingSessionManager sessionManager) {
        this(sessionManager, null, null);
    }

    public RecordingGatewaySpi(RecordingSessionManager sessionManager, IRecordingBundleExporter exporter,
                               RecordingBundleAssembler assembler) {
        this.sessionManager = sessionManager;
        this.exporter = exporter;
        this.assembler = assembler == null ? new RecordingBundleAssembler() : assembler;
    }

    @Override
    public String start(String sessionId, String ownerUserId, Map<String, Object> options) {
        LiveRecordingSession session = sessionManager.create(sessionId, ownerUserId);
        if (options != null) {
            for (Map.Entry<String, Object> entry : options.entrySet())
                session.setMetadata(entry.getKey(), entry.getValue());
        }
        return session.recordingSessionId();
    }

    @Override
    public void mark(String recordingSessionId, String label, Map<String, Object> payload) {
        LiveRecordingSession session = sessionManager.require(recordingSessionId);
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("kind", "mark");
        entry.put("label", label);
        entry.put("serverSeq", session.nextServerSeq());
        if (payload != null && !payload.isEmpty())
            entry.put("payload", new LinkedHashMap<>(payload));
        session.append(entry, label.length());
    }

    @Override
    public Map<String, Object> status(String recordingSessionId) {
        return sessionManager.require(recordingSessionId).statusPayload();
    }

    @Override
    public Map<String, Object> stop(String recordingSessionId) {
        LiveRecordingSession session = sessionManager.stop(recordingSessionId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("recordingSessionId", session.recordingSessionId());
        result.put("state", session.state().name());
        result.put("currentSeq", session.currentSeq());
        result.put("droppedCount", session.droppedCount());
        return result;
    }

    @Override
    public Map<String, Object> export(String recordingSessionId, Map<String, Object> options) {
        LiveRecordingSession session = sessionManager.find(recordingSessionId);
        if (session == null)
            throw new NopException(ERR_DEVTOOLS_RECORDER_SESSION_NOT_FOUND)
                    .param("recordingSessionId", recordingSessionId);
        if (session.state() != RecordingState.SEALED)
            throw new NopException(ERR_DEVTOOLS_RECORDER_INVALID_STATE)
                    .param("recordingSessionId", recordingSessionId)
                    .param("state", session.state().name());

        String format = options == null || options.get("format") == null
                ? IRecordingBundleExporter.FORMAT_DIR_REF : String.valueOf(options.get("format"));
        if (IRecordingBundleExporter.FORMAT_ZIP_BASE64.equals(format))
            throw new NopException(ERR_DEVTOOLS_RECORDER_EXPORT_FORMAT_UNSUPPORTED).param("format", format);
        if (exporter == null)
            throw new NopException(ERR_DEVTOOLS_RECORDER_EXPORT_FORMAT_UNSUPPORTED)
                    .param("format", format).param("reason", "no exporter configured");

        io.nop.devtools.recorder.export.RecordingBundleData bundleData = assembler.assemble(session, options);
        String bundleDirPath = options == null || options.get("bundleDir") == null
                ? "target/recording-bundles/" + recordingSessionId
                : String.valueOf(options.get("bundleDir"));
        Map<String, Object> result = exporter.export(bundleData, new File(bundleDirPath), format);
        session.transitionTo(RecordingState.EXPORTED);
        return result;
    }

    @Override
    public void abort(String recordingSessionId, String reason) {
        sessionManager.abort(recordingSessionId, reason);
    }

    @Override
    public void onSessionEnded(String sessionId, String reason) {
        sessionManager.onGatewaySessionEnded(sessionId, reason);
    }

    /** 调试/测试用：列出所有会话状态。 */
    public List<Map<String, Object>> describeAll() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object id : sessionManager.snapshot().keySet()) {
            result.add(sessionManager.require(id.toString()).statusPayload());
        }
        return result;
    }
}

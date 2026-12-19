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
    // observability WI3（Plan 2636）：触达账本挂点（可选装配；未装配时 stop 不产账本
    // blob，与既有行为兼容）
    private io.nop.devtools.recorder.ledger.TouchLedgerStore touchLedgerStore;
    private io.nop.devtools.recorder.ledger.TouchLedgerBlobWriter touchLedgerBlobWriter;

    public RecordingGatewaySpi(RecordingSessionManager sessionManager) {
        this(sessionManager, null, null);
    }

    public RecordingGatewaySpi(RecordingSessionManager sessionManager, IRecordingBundleExporter exporter,
                               RecordingBundleAssembler assembler) {
        this.sessionManager = sessionManager;
        this.exporter = exporter;
        this.assembler = assembler == null ? new RecordingBundleAssembler() : assembler;
        // FT4.4：宽限到期经 runtime 反向通知（detach ws 会话 + forceDetach 推送）；
        // runtime 未装配（单测直驱）时通知面为空，中止语义不受影响
        sessionManager.setGraceExpiryCallback(gatewaySessionId -> {
            io.nop.devtools.gateway.ws.DevToolsGatewayRuntime runtime =
                    io.nop.devtools.gateway.ws.DevToolsGatewayRuntime.instance();
            if (runtime != null)
                runtime.expireDetachedSession(gatewaySessionId);
        });
    }

    @Override
    public String start(String sessionId, String ownerUserId, Map<String, Object> options) {
        LiveRecordingSession session = sessionManager.create(sessionId, ownerUserId);
        if (touchLedgerStore != null)
            touchLedgerStore.registerSession(session.recordingSessionId());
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
        if (touchLedgerStore != null && touchLedgerBlobWriter != null) {
            // 触达账本持久化：会话 SEALED 时移除内存态并落内容寻址 blob（写失败显式报错）
            io.nop.devtools.recorder.ledger.TouchLedger ledger =
                    touchLedgerStore.removeSession(session.recordingSessionId());
            if (ledger != null) {
                long captureEnd = System.currentTimeMillis();
                long captureStart = captureEnd;
                for (io.nop.devtools.recorder.ledger.TouchLedger.Entry e : ledger.query().values())
                    captureStart = Math.min(captureStart, e.firstSeen());
                String ledgerId = touchLedgerBlobWriter.write(ledger, session.recordingSessionId(),
                        captureStart, captureEnd);
                result.put("touchLedgerId", ledgerId);
            }
        }
        return result;
    }

    public void setTouchLedgerStore(io.nop.devtools.recorder.ledger.TouchLedgerStore touchLedgerStore) {
        this.touchLedgerStore = touchLedgerStore;
    }

    public void setTouchLedgerBlobWriter(
            io.nop.devtools.recorder.ledger.TouchLedgerBlobWriter touchLedgerBlobWriter) {
        this.touchLedgerBlobWriter = touchLedgerBlobWriter;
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
        // FT6.1（plan 2607）：zip-base64 形态由导出器实现（超帧预算显式失败）；
        // 无导出器时保持既有显式失败语义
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
    public Map<String, Object> resume(String recordingSessionId, String gatewaySessionId) {
        LiveRecordingSession session = sessionManager.resume(recordingSessionId, gatewaySessionId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("resumed", true);
        result.put("state", session.state().name());
        return result;
    }

    @Override
    public void abort(String recordingSessionId, String reason) {
        sessionManager.abort(recordingSessionId, reason);
    }

    @Override
    public Map<String, Object> appendClientEntries(String gatewaySessionId, String ownerUserId,
                                                   List<Map<String, Object>> entries) {
        LiveRecordingSession session = findActiveByGatewaySession(gatewaySessionId);
        if (session == null)
            throw new NopException(ERR_DEVTOOLS_RECORDER_SESSION_NOT_FOUND)
                    .param("gatewaySessionId", gatewaySessionId);
        if (session.state() != RecordingState.ACTIVE)
            throw new NopException(ERR_DEVTOOLS_RECORDER_INVALID_STATE)
                    .param("recordingSessionId", session.recordingSessionId())
                    .param("state", session.state().name());
        // FT4.3：归属 fail-closed——非 owner 需会话声明 cross-user（权限位在网关侧已校验）
        boolean ownerMatched = ownerUserId != null && ownerUserId.equals(session.ownerUserId());
        boolean crossUserAllowed = Boolean.parseBoolean(
                String.valueOf(session.metadata().get(RecordingConstants.META_ALLOW_CROSS_USER)));
        if (!ownerMatched && !crossUserAllowed)
            throw new NopException(ERR_DEVTOOLS_RECORDER_INVALID_STATE)
                    .param("gatewaySessionId", gatewaySessionId)
                    .param("ownerUserId", ownerUserId);

        if (entries == null || entries.isEmpty())
            throw new NopException(ERR_DEVTOOLS_RECORDER_INVALID_STATE).param("entries", "empty");

        int accepted = 0;
        long lastSeq = session.currentSeq();
        for (Map<String, Object> entry : entries) {
            if (entry == null || entry.isEmpty())
                continue;
            Map<String, Object> merged = new LinkedHashMap<>(entry);
            merged.put("source", "frontend");
            merged.put("serverSeq", session.nextServerSeq());
            session.append(merged, 64);
            accepted++;
            lastSeq = session.currentSeq();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("acceptedCount", accepted);
        result.put("lastServerSeq", lastSeq);
        return result;
    }

    /** FT4.3：按发起 WS 会话解析活跃录制会话（start() 时绑定 gatewaySessionId；同一 WS 会话可多次录制，取最新 ACTIVE）。 */
    private LiveRecordingSession findActiveByGatewaySession(String gatewaySessionId) {
        LiveRecordingSession latest = null;
        for (Object id : sessionManager.snapshot().keySet()) {
            LiveRecordingSession candidate = sessionManager.find(String.valueOf(id));
            if (candidate == null || !gatewaySessionId.equals(candidate.gatewaySessionId()))
                continue;
            if (candidate.state() == RecordingState.ACTIVE
                    && (latest == null || candidate.createdAt() >= latest.createdAt()))
                latest = candidate;
        }
        return latest;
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

/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.exceptions.NopException;
import io.nop.devtools.gateway.spi.IRecordingGatewaySpi;
import io.nop.devtools.recorder.export.IRecordingBundleExporter;
import io.nop.devtools.recorder.export.RecordingBundleAssembler;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_EXPORT_FORMAT_UNSUPPORTED;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_EXPORT_DIR_OUTSIDE_ROOT;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_INVALID_STATE;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_SESSION_NOT_FOUND;
import static io.nop.devtools.recorder.NopRecorderConfigs.CFG_RECORDER_EXPORT_ROOT_DIR;

/**
 * 网关录制 SPI 的默认实现（plan 2598 Phase 3/4）：把 {@code record.*} 控制面接到
 * {@link RecordingSessionManager}；{@code export} 经 {@link IRecordingBundleExporter}
 * 产出 bundle-dir-ref 形态（zip-base64 显式 unsupported）。
 */
public class RecordingGatewaySpi implements IRecordingGatewaySpi {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(RecordingGatewaySpi.class);

    private final RecordingSessionManager sessionManager;
    private final IRecordingBundleExporter exporter;
    private final RecordingBundleAssembler assembler;
    // observability WI3（Plan 2636）：触达账本挂点（可选装配；未装配时 stop 不产账本
    // blob，与既有行为兼容）
    private io.nop.devtools.recorder.ledger.TouchLedgerStore touchLedgerStore;
    private io.nop.devtools.recorder.ledger.TouchLedgerBlobWriter touchLedgerBlobWriter;
    // T-4c（plan 2646）：导出根目录覆盖（测试/嵌入装配用）；null 时走
    // CFG_RECORDER_EXPORT_ROOT_DIR 配置（默认 target/recording-bundles）
    private volatile File exportRootDir;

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
        // R2.1（plan 2715）：服务端日志面必须承载 recordingSessionId——演练/审计以
        // 「控制面 start 后日志可查 sessionId」为验收锚点。
        LOG.info("nop.devtools.recorder.session-start:gatewaySessionId={},recordingSessionId={},owner={}",
                sessionId, session.recordingSessionId(), ownerUserId);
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
        LOG.info("nop.devtools.recorder.session-stop:recordingSessionId={},state={}",
                session.recordingSessionId(), session.state().name());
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
        // T-4c：bundleDir 归一化 + 导出根边界校验（fail-closed，拒绝逃逸）
        String bundleDirPath = options == null || options.get("bundleDir") == null
                ? null : String.valueOf(options.get("bundleDir"));
        File bundleDir = resolveBundleDir(bundleDirPath, recordingSessionId);
        Map<String, Object> result;
        try {
            result = exporter.export(bundleData, bundleDir, format);
        } catch (RuntimeException e) {
            // F-09（P2 triage）：导出失败（如 UNMASKED_SENSITIVE_COLUMN）时清理残留的
            // 部分 bundle 目录，避免磁盘状态与「会话仍 SEALED 可重试」不一致
            cleanupPartialBundle(bundleDir);
            throw e;
        }
        session.transitionTo(RecordingState.EXPORTED);
        // T-4d：EXPORTED 终态从会话表移除（配额已在 stop→SEALED 时回收）
        sessionManager.discard(recordingSessionId);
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
        // T-4d：abort 终态路径同步回收触达账本内存态（与 stop 路径对称）
        if (touchLedgerStore != null)
            touchLedgerStore.removeSession(recordingSessionId);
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

    /** T-4c：测试/嵌入装配可显式覆盖导出根目录。 */
    public void setExportRootDir(File exportRootDir) {
        this.exportRootDir = exportRootDir;
    }

    /**
     * T-4c（plan 2646）：bundleDir 白名单——归一化（canonical，含 {@code ..} 与符号链接
     * 解析）后必须位于配置的导出根目录之下，fail-closed 拒绝绝对路径逃逸/越界。
     */
    private File resolveBundleDir(String bundleDirPath, String recordingSessionId) {
        File root;
        try {
            root = (exportRootDir != null ? exportRootDir
                    : new File(CFG_RECORDER_EXPORT_ROOT_DIR.get())).getCanonicalFile();
        } catch (IOException e) {
            throw new NopException(ERR_DEVTOOLS_RECORDER_EXPORT_DIR_OUTSIDE_ROOT)
                    .param("exportRootDir", String.valueOf(exportRootDir))
                    .param("reason", "export root cannot be canonicalized");
        }
        File requested = bundleDirPath == null
                ? new File(root, recordingSessionId) : new File(bundleDirPath);
        File requestedCanon;
        try {
            requestedCanon = requested.getCanonicalFile();
        } catch (IOException e) {
            throw new NopException(ERR_DEVTOOLS_RECORDER_EXPORT_DIR_OUTSIDE_ROOT)
                    .param("bundleDir", bundleDirPath)
                    .param("reason", "bundleDir cannot be canonicalized");
        }
        if (!requestedCanon.equals(root)
                && !requestedCanon.getPath().startsWith(root.getPath() + File.separator))
            throw new NopException(ERR_DEVTOOLS_RECORDER_EXPORT_DIR_OUTSIDE_ROOT)
                    .param("bundleDir", bundleDirPath)
                    .param("exportRootDir", root.getPath());
        return requestedCanon;
    }

    /** 尽力清理导出失败残留的部分 bundle 目录（清理失败不掩盖原始导出异常）。 */
    private static void cleanupPartialBundle(File bundleDir) {
        if (bundleDir == null || !bundleDir.exists())
            return;
        try (java.util.stream.Stream<Path> paths = java.nio.file.Files.walk(bundleDir.toPath())) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    java.nio.file.Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 尽力清理：删除失败不阻断原始导出异常传播
                }
            });
        } catch (IOException ignored) {
            // 尽力清理
        }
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

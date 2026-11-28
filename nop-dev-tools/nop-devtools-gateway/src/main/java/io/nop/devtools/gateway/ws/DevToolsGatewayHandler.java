/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.ws;

import io.nop.api.core.auth.IUserContext;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.json.JsonTool;
import io.nop.devtools.gateway.auth.DevToolsPermissions;
import io.nop.devtools.gateway.protocol.RpcCodec;
import io.nop.devtools.gateway.spi.IRecordingGatewaySpi;
import io.nop.devtools.gateway.store.DevToolsVfsStore;
import io.nop.graphql.core.ws.IWebSocketHandler;
import io.nop.graphql.core.ws.IWebSocketSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_METHOD_NOT_IMPLEMENTED;
import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_PROTOCOL_INVALID;
import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_SESSION_NOT_FOUND;
import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_STORE_DISABLED;
import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_UNKNOWN_METHOD;

/**
 * DevTools WS 网关核心 handler（plan 2594 Phase 2/3）：容器无关（仅依赖
 * {@code IWebSocketSession} 抽象，复刻 xlang-debug-web DebugWebSocketHandler 的
 * "每连接一 handler、runtime 共享" 模式）。连接绑定会话：session.attach 在本连接
 * 建立会话，后续 method 调用经连接会话鉴权；入站 envelope 按 M0 rpc-envelope schema
 * 校验；出站统一 {@code synchronized (wsSession)}（与 xlang-debug-web 出站锁纪律一致）。
 *
 * <p>M0 方法清单 9 方法 WI1 承载：session.attach/detach/heartbeat + log.emit +
 * intercept.register/resolve 实现；capture.upload / baseline.get/put 显式
 * ERR_DEVTOOLS_METHOD_NOT_IMPLEMENTED 快速失败（规则 #24）。
 */
public class DevToolsGatewayHandler implements IWebSocketHandler {
    static final Logger LOG = LoggerFactory.getLogger(DevToolsGatewayHandler.class);

    private final DevToolsGatewayRuntime runtime;
    private final IWebSocketSession connection;
    private DevToolsSession boundSession;

    public DevToolsGatewayHandler(DevToolsGatewayRuntime runtime, IWebSocketSession connection) {
        this.runtime = runtime;
        this.connection = connection;
    }

    public DevToolsGatewayRuntime runtime() {
        return runtime;
    }

    public DevToolsSession boundSession() {
        return boundSession;
    }

    @Override
    public void onMessage(String message) {
        runtime.sweepAndNotify(); // 惰性租约清扫 + forceDetach 推送（closure audit Major-1）
        String id = null;
        try {
            Map<String, Object> parsed = RpcCodec.parseObject(message);
            if (parsed.containsKey("method")) {
                Map<String, Object> envelope = RpcCodec.parseRequest(message);
                id = RpcCodec.requireString(envelope, "id");
                dispatch(envelope, id);
                return;
            }
            if (parsed.containsKey("event"))
                throw new NopException(ERR_DEVTOOLS_PROTOCOL_INVALID)
                        .param("detail", "inbound event frames are not accepted");
            throw new NopException(ERR_DEVTOOLS_PROTOCOL_INVALID)
                    .param("detail", "message is neither rpc request nor event");
        } catch (NopException e) {
            sendError(id, e);
        } catch (Exception e) {
            LOG.warn("nop.devtools.gateway.on-message-fail", e);
            sendError(id, new NopException(ERR_DEVTOOLS_PROTOCOL_INVALID)
                    .param("detail", "unhandled gateway error (see log)"));
        }
    }

    @Override
    public void onThrowable(Throwable throwable) {
        LOG.warn("nop.devtools.gateway.on-throwable", throwable);
    }

    @Override
    public void onClose() {
        if (boundSession != null) {
            runtime.dropSession(boundSession.sessionId());
            boundSession.markClosed();
            boundSession = null;
        }
    }

    // ---- 方法分发 ----

    private void dispatch(Map<String, Object> envelope, String id) {
        String method = RpcCodec.requireString(envelope, "method");
        switch (method) {
            case "session.attach" -> attach(id, RpcCodec.requireParams(envelope));
            case "session.detach" -> detach(id);
            case "session.heartbeat" -> heartbeat(id);
            case "log.emit" -> logEmit(id, RpcCodec.requireParams(envelope));
            case "intercept.register" -> interceptRegister(id, RpcCodec.requireParams(envelope));
            case "intercept.resolve" -> interceptResolve(id, RpcCodec.requireParams(envelope));
<<<<<<< HEAD
            case "capture.upload" -> captureUpload(id, RpcCodec.requireParams(envelope));
            case "baseline.get" -> baselineGet(id, RpcCodec.requireParams(envelope));
            case "baseline.put" -> baselinePut(id, RpcCodec.requireParams(envelope));
            case "correlate.spansQuery" -> correlateSpansQuery(id, RpcCodec.requireParams(envelope));
            case "intercept.auditQuery" -> interceptAuditQuery(id, RpcCodec.requireParams(envelope));
            case "record.start" -> recordStart(id, RpcCodec.requireParams(envelope));
            case "record.mark" -> recordMark(id, RpcCodec.requireParams(envelope));
            case "record.status" -> recordStatus(id, RpcCodec.requireParams(envelope));
            case "record.stop" -> recordStop(id, RpcCodec.requireParams(envelope));
            case "record.export" -> recordExport(id, RpcCodec.requireParams(envelope));
            case "record.abort" -> recordAbort(id, RpcCodec.requireParams(envelope));
            case "record.resume" -> recordResume(id, RpcCodec.requireParams(envelope));
=======
            case "intercept.auditQuery" -> {
                RpcCodec.requireValid(RpcCodec.requireParams(envelope), RpcCodec.METHODS,
                        "definitions/interceptAuditQueryParams");
                auditQuery(id);
            }
            case "correlate.spansQuery" -> {
                Map<String, Object> spansParams = RpcCodec.requireParams(envelope);
                RpcCodec.requireValid(spansParams, RpcCodec.METHODS, "definitions/correlateSpansQueryParams");
                spansQuery(id, spansParams);
            }
            case "capture.upload", "baseline.get", "baseline.put" ->
                    throw new NopException(ERR_DEVTOOLS_METHOD_NOT_IMPLEMENTED).param("method", method);
>>>>>>> 2eeb031da2 (feat(devtools): WI2 服务边界织入 + 全栈关联 + 改参审计环 (devtools-gateway-wi2, plan 2597))
            default -> throw new NopException(ERR_DEVTOOLS_UNKNOWN_METHOD).param("method", method);
        }
    }

    private void attach(String id, Map<String, Object> params) {
        String sessionId = RpcCodec.requireString(params, "sessionId");
        Set<String> permissions = DevToolsPermissions.parseDeclared(params.get("permissions"));
        if (permissions == null)
            permissions = Set.of(DevToolsPermissions.DEBUG);
        IUserContext userContext = runtime.extractUserContext(params);
        // fail-closed：extractor/checker 缺失或无 devtools:debug 位 → 拒绝（"无鉴权不开放"）
        DevToolsPermissions.requirePermission(runtime.authChecker(), userContext, DevToolsPermissions.DEBUG);
        if (boundSession != null && !boundSession.isClosed())
            runtime.dropSession(boundSession.sessionId());
        boundSession = runtime.createSession(sessionId, permissions, userContext, connection);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sessionId", boundSession.sessionId());
        result.put("leaseTtlMillis", runtime.leaseTtlMillis());
        // plan 2598 Phase 2：能力协商——仅在装配录制 SPI 且具备 devtools:record 时回显 recording.v1
        result.put("capabilities", negotiatedCapabilities(sessionId, userContext));
        sendResult(id, result);
    }

    private void detach(String id) {
        DevToolsSession session = requireSession();
        runtime.dropSession(session.sessionId());
        session.markClosed();
        boundSession = null;
        sendResult(id, Map.of("detached", true));
    }

    private void heartbeat(String id) {
        DevToolsSession session = requireSession();
        session.touch();
        sendResult(id, Map.of("sessionId", session.sessionId()));
    }

    private void logEmit(String id, Map<String, Object> params) {
        DevToolsSession session = requireSession();
        DevToolsPermissions.requirePermission(runtime.authChecker(),
                runtime.sessionUserContext(session), DevToolsPermissions.DEBUG);
        // DevLogEntry 按 M0 methods.schema devLogEntry 定义校验（kind/status 枚举 + refs 结构）
        RpcCodec.requireValid(params, RpcCodec.METHODS, "definitions/devLogEntry");
        session.appendLog(new LinkedHashMap<>(params));
        sendResult(id, Map.of("buffered", true,
                "droppedLogCount", session.logSnapshot().get("droppedLogCount")));
    }

    private void interceptRegister(String id, Map<String, Object> params) {
        DevToolsSession session = requireSession();
        DevToolsPermissions.requirePermission(runtime.authChecker(),
                runtime.sessionUserContext(session), DevToolsPermissions.DEBUG);
        String url = RpcCodec.requireString(params, "url");
        @SuppressWarnings("unchecked")
        Map<String, Object> matcher = params.get("matcher") instanceof Map<?, ?> m
                ? new LinkedHashMap<>((Map<String, Object>) m) : Map.of();
        boolean created = runtime.interceptRegistry().register(url, matcher);
        sendResult(id, Map.of("registered", created, "url", url));
    }

    private void interceptResolve(String id, Map<String, Object> params) {
        DevToolsSession session = requireSession();
        String eventId = RpcCodec.requireString(params, "eventId");
        String action = RpcCodec.requireString(params, "action");
        runtime.interceptEngine().resolve(session, eventId, action, params.get("patch"), params.get("response"));
        sendResult(id, Map.of("resolved", action));
    }

<<<<<<< HEAD
    /**
     * capture.upload：媒体字节按 base64 解码后落 VFS（mediaId = 内容 SHA-256，天然去重）。
     * 参数按 M0 methods.schema captureUploadParams 校验（kind/encoding 枚举 + 必填字段）。
     */
    /**
     * FT4.4（plan 2606，协议 v1.1）：record.resume——断连宽限内的录制恢复。
     */
    private void recordResume(String id, Map<String, Object> params) {
        requireSession();
        if (runtime.recordingSpi() == null)
            throw new NopException(ERR_DEVTOOLS_METHOD_NOT_IMPLEMENTED).param("method", "record.resume");
        RpcCodec.requireValid(params, RpcCodec.METHODS, "definitions/recordResumeParams");
        String recordingSessionId = RpcCodec.requireString(params, "recordingSessionId");
        Map<String, Object> result = runtime.recordingSpi()
                .resume(recordingSessionId, requireSession().sessionId());
        sendResult(id, result);
    }

    private void captureUpload(String id, Map<String, Object> params) {
        DevToolsSession session = requireSession();
        DevToolsPermissions.requirePermission(runtime.authChecker(),
                runtime.sessionUserContext(session), DevToolsPermissions.DEBUG);
        RpcCodec.requireValid(params, RpcCodec.METHODS, "definitions/captureUploadParams");
        String kind = RpcCodec.requireString(params, "kind");
        // FT4.2/FT4.3（plan 2606）：kind=session 为前端录制条目上行（bytes = base64(JSON
        // entries 数组)）——委派 recorder SPI 按 WS 会话合并（source=frontend + 会话内
        // 单调 serverSeq），与媒体存储分道
        if ("session".equals(kind)) {
            DevToolsPermissions.requirePermission(runtime.authChecker(),
                    runtime.sessionUserContext(session), DevToolsPermissions.RECORD);
            io.nop.devtools.gateway.spi.IRecordingGatewaySpi spi = runtime.recordingSpi();
            if (spi == null)
                throw new NopException(io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_METHOD_NOT_IMPLEMENTED)
                        .param("method", "capture.upload(kind=session)");
            String mime = RpcCodec.requireString(params, "mime");
            String bytes = RpcCodec.requireString(params, "bytes");
            Object parsed = io.nop.core.lang.json.JsonTool.parseNonStrict(
                    new String(java.util.Base64.getDecoder().decode(bytes),
                            java.nio.charset.StandardCharsets.UTF_8));
            if (!(parsed instanceof java.util.List) || ((java.util.List<?>) parsed).isEmpty())
                throw new NopException(io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_PROTOCOL_INVALID)
                        .param("method", "capture.upload(kind=session)").param("reason", "entries-not-array");
            java.util.List<java.util.Map<String, Object>> entries = new java.util.ArrayList<>();
            for (Object item : (java.util.List<?>) parsed) {
                if (!(item instanceof java.util.Map))
                    throw new NopException(io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_PROTOCOL_INVALID)
                            .param("method", "capture.upload(kind=session)").param("reason", "entry-not-object");
                @SuppressWarnings("unchecked")
                java.util.Map<String, Object> entry = (java.util.Map<String, Object>) item;
                entries.add(entry);
            }
            String ownerUserId = runtime.sessionUserContext(session) == null
                    ? null : runtime.sessionUserContext(session).getUserId();
            Map<String, Object> result = spi.appendClientEntries(session.sessionId(), ownerUserId, entries);
            sendResult(id, result);
            return;
        }
        DevToolsVfsStore store = requireStore();
        String mime = RpcCodec.requireString(params, "mime");
        String bytes = RpcCodec.requireString(params, "bytes");
        DevToolsVfsStore.MediaRef ref = store.putMedia(kind, mime, bytes);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("mediaId", ref.getMediaId());
        result.put("url", ref.getPath());
        sendResult(id, result);
    }

    /**
     * baseline.get：按 key 经 VFS 定位模型路径，再由 ResourceComponentManager 加载
     * （自动获得 xdef 校验与 delta 定制）。不存在时按 schema 返回 {@code baseline: null}。
     */
    private void baselineGet(String id, Map<String, Object> params) {
        DevToolsSession session = requireSession();
        DevToolsPermissions.requirePermission(runtime.authChecker(),
                runtime.sessionUserContext(session), DevToolsPermissions.DEBUG);
        RpcCodec.requireValid(params, RpcCodec.METHODS, "definitions/baselineGetParams");
        String key = RpcCodec.requireString(params, "key");
        DevToolsVfsStore store = requireStore();
        Map<String, Object> baseline = store.getBaseline(key);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("baseline", baseline);
        sendResult(id, result);
    }

    /** baseline.put：模型落 VFS 覆盖目录并失效缓存。参数按 visual-baseline v1 校验。 */
    private void baselinePut(String id, Map<String, Object> params) {
        DevToolsSession session = requireSession();
        DevToolsPermissions.requirePermission(runtime.authChecker(),
                runtime.sessionUserContext(session), DevToolsPermissions.DEBUG);
        RpcCodec.requireValid(params, RpcCodec.METHODS, "definitions/baselinePutParams");
        Object raw = params.get("baseline");
        if (!(raw instanceof Map<?, ?>))
            throw new NopException(ERR_DEVTOOLS_PROTOCOL_INVALID).param("detail", "baseline must be an object");
        @SuppressWarnings("unchecked")
        Map<String, Object> contract = (Map<String, Object>) raw;
        RpcCodec.requireValid(contract, RpcCodec.VISUAL_BASELINE, null);
        String key = (String) contract.get("key");
        DevToolsVfsStore store = requireStore();
        store.putBaseline(key, contract);
        sendResult(id, Map.of("ok", true));
    }

    /**
     * correlate.spansQuery：后端 span 与前端 interaction 的合并时间轴数据面
     * （设计 §10.3）。{@code interactionId} 缺省时返回全部已保留 span。
     */
    private void correlateSpansQuery(String id, Map<String, Object> params) {
        DevToolsSession session = requireSession();
        DevToolsPermissions.requirePermission(runtime.authChecker(),
                runtime.sessionUserContext(session), DevToolsPermissions.DEBUG);
        RpcCodec.requireValid(params, RpcCodec.METHODS, "definitions/correlateSpansQueryParams");
        Object interactionId = params.get("interactionId");
        sendResult(id, runtime.spanCorrelator().query(interactionId == null ? null : interactionId.toString(),
                MAX_SPAN_QUERY_LIMIT));
    }

    public static final int MAX_SPAN_QUERY_LIMIT = 1000;

    /**
     * 能力协商（plan 2598 Phase 2）：仅在装配 {@code IRecordingGatewaySpi} 且会话实际持有
     * {@code devtools:record} 时回显 {@code recording.v1}。未装配时返回空列表——不声称支持。
     */
    private List<String> negotiatedCapabilities(String sessionId, IUserContext userContext) {
        if (runtime.recordingSpi() == null)
            return List.of();
        try {
            DevToolsPermissions.requirePermission(runtime.authChecker(), userContext,
                    DevToolsPermissions.RECORD);
        } catch (NopException e) {
            return List.of();
        }
        return List.of(IRecordingGatewaySpi.CAPABILITY_RECORDING_V1);
    }

    private IRecordingGatewaySpi requireRecordingSpi() {
        IRecordingGatewaySpi spi = runtime.recordingSpi();
        if (spi == null)
            throw new NopException(ERR_DEVTOOLS_METHOD_NOT_IMPLEMENTED).param("method", "record.*");
        return spi;
    }

    private void requireRecordPermission() {
        DevToolsSession session = requireSession();
        DevToolsPermissions.requirePermission(runtime.authChecker(),
                runtime.sessionUserContext(session), DevToolsPermissions.RECORD);
    }

    private void recordStart(String id, Map<String, Object> params) {
        requireRecordPermission();
        IRecordingGatewaySpi spi = requireRecordingSpi();
        String sessionId = boundSession.sessionId();
        @SuppressWarnings("unchecked")
        Map<String, Object> options = params.get("options") instanceof Map<?, ?> m
                ? new LinkedHashMap<>((Map<String, Object>) m) : Map.of();
        String recordingSessionId = spi.start(sessionId, ownerUserId(), options);
        sendResult(id, Map.of("recordingSessionId", recordingSessionId,
                "currentSeq", 0,
                "limits", Map.of()));
    }

    private void recordMark(String id, Map<String, Object> params) {
        requireRecordPermission();
        IRecordingGatewaySpi spi = requireRecordingSpi();
        String recordingSessionId = RpcCodec.requireString(params, "recordingSessionId");
        String label = RpcCodec.requireString(params, "label");
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = params.get("payload") instanceof Map<?, ?> m
                ? new LinkedHashMap<>((Map<String, Object>) m) : Map.of();
        spi.mark(recordingSessionId, label, payload);
        sendResult(id, Map.of("marked", true));
    }

    private void recordStatus(String id, Map<String, Object> params) {
        requireRecordPermission();
        IRecordingGatewaySpi spi = requireRecordingSpi();
        sendResult(id, spi.status(RpcCodec.requireString(params, "recordingSessionId")));
    }

    private void recordStop(String id, Map<String, Object> params) {
        requireRecordPermission();
        IRecordingGatewaySpi spi = requireRecordingSpi();
        sendResult(id, spi.stop(RpcCodec.requireString(params, "recordingSessionId")));
    }

    private void recordExport(String id, Map<String, Object> params) {
        requireRecordPermission();
        IRecordingGatewaySpi spi = requireRecordingSpi();
        String recordingSessionId = RpcCodec.requireString(params, "recordingSessionId");
        @SuppressWarnings("unchecked")
        Map<String, Object> options = params.get("options") instanceof Map<?, ?> m
                ? new LinkedHashMap<>((Map<String, Object>) m) : Map.of();
        sendResult(id, spi.export(recordingSessionId, options));
    }

    private void recordAbort(String id, Map<String, Object> params) {
        requireRecordPermission();
        IRecordingGatewaySpi spi = requireRecordingSpi();
        String reason = params.get("reason") instanceof String s ? s : "client-abort";
        spi.abort(RpcCodec.requireString(params, "recordingSessionId"), reason);
        sendResult(id, Map.of("aborted", true));
    }

    /** 录制归属用户；无用户上下文时为空串（SPI 侧按无主会话处理）。 */
    private String ownerUserId() {
        if (boundSession == null)
            return "";
        IUserContext user = runtime.sessionUserContext(boundSession);
        return user == null || user.getUserId() == null ? "" : user.getUserId();
    }

    /** intercept.auditQuery：拦截判定审计（有界日志，超限丢弃数如实上报）。 */
    private void interceptAuditQuery(String id, Map<String, Object> params) {
        DevToolsSession session = requireSession();
        DevToolsPermissions.requirePermission(runtime.authChecker(),
                runtime.sessionUserContext(session), DevToolsPermissions.DEBUG);
        RpcCodec.requireValid(params, RpcCodec.METHODS, "definitions/interceptAuditQueryParams");
        sendResult(id, runtime.interceptEngine().auditLog().query(MAX_SPAN_QUERY_LIMIT));
    }

    private DevToolsVfsStore requireStore() {
        DevToolsVfsStore store = runtime.store();
        if (store == null)
            throw new NopException(ERR_DEVTOOLS_STORE_DISABLED);
        return store;
=======
    /** plan 2597：改参审计环查询（devtools:debug gating；会话必需——审计面仅对已 attach 会话开放）。 */
    private void auditQuery(String id) {
        DevToolsSession session = requireSession();
        DevToolsPermissions.requirePermission(runtime.authChecker(),
                runtime.sessionUserContext(session), DevToolsPermissions.DEBUG);
        sendResult(id, runtime.auditRing().snapshot());
    }

    /** plan 2597：span 关联查询（interactionId 过滤可选）。 */
    private void spansQuery(String id, Map<String, Object> params) {
        DevToolsSession session = requireSession();
        DevToolsPermissions.requirePermission(runtime.authChecker(),
                runtime.sessionUserContext(session), DevToolsPermissions.DEBUG);
        String interactionId = params.get("interactionId") instanceof String s && !s.isBlank() ? s : null;
        sendResult(id, runtime.correlator().snapshot(interactionId));
>>>>>>> 2eeb031da2 (feat(devtools): WI2 服务边界织入 + 全栈关联 + 改参审计环 (devtools-gateway-wi2, plan 2597))
    }

    private DevToolsSession requireSession() {
        DevToolsSession session = boundSession;
        if (session == null || session.isClosed())
            throw new NopException(ERR_DEVTOOLS_SESSION_NOT_FOUND);
        if (session.isExpired(System.currentTimeMillis())) {
            session.markClosed();
            runtime.dropSession(session.sessionId());
            boundSession = null;
            throw new NopException(ERR_DEVTOOLS_SESSION_NOT_FOUND);
        }
        return session;
    }

    private void sendResult(String id, Object result) {
        send(RpcCodec.responseResult(id, result));
    }

    private void sendError(String id, NopException e) {
        // 协议层错误可能发生在 id 解析前：此时 id 为 null，错误响应以 "-" 占位（schema 要求 minLength 1）
        String responseId = id == null ? "-" : id;
        send(RpcCodec.responseError(responseId, e.getErrorCode(), e.getErrorCode()));
    }

    private void send(String text) {
        synchronized (connection) {
            try {
                connection.sendMessage(text);
            } catch (java.io.IOException e) {
                LOG.warn("nop.devtools.gateway.send-fail", e);
            }
        }
    }
}

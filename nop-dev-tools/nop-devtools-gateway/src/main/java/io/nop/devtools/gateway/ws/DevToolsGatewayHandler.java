/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.ws;

import io.nop.api.core.auth.IUserContext;
import io.nop.api.core.exceptions.NopException;
import io.nop.devtools.gateway.auth.DevToolsPermissions;
import io.nop.devtools.gateway.protocol.RpcCodec;
import io.nop.graphql.core.ws.IWebSocketHandler;
import io.nop.graphql.core.ws.IWebSocketSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_METHOD_NOT_IMPLEMENTED;
import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_PROTOCOL_INVALID;
import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_SESSION_NOT_FOUND;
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
            case "capture.upload", "baseline.get", "baseline.put" ->
                    throw new NopException(ERR_DEVTOOLS_METHOD_NOT_IMPLEMENTED).param("method", method);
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
        sendResult(id, Map.of("sessionId", boundSession.sessionId(), "leaseTtlMillis", runtime.leaseTtlMillis()));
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

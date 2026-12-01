/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.ws;

import io.nop.api.core.auth.IActionAuthChecker;
import io.nop.api.core.auth.IUserContext;
import io.nop.api.core.auth.IUserContextExtractor;
import io.nop.devtools.gateway.auth.DevToolsPermissions;
import io.nop.devtools.gateway.intercept.InterceptFrameEngine;
import io.nop.devtools.gateway.intercept.InterceptRegistry;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * DevTools 网关运行时（plan 2594 Phase 2）：持有会话表 / 拦截注册表 / 帧引擎 /
 * 鉴权面，WS handler 的委托目标；静态单例供端点适配器与测试取用（复刻
 * {@code DebugGatewayRuntime} 的装配模式）。鉴权 fail-closed：extractor/checker
 * 缺失时 attach 一律拒绝。
 */
public class DevToolsGatewayRuntime {
    private static volatile DevToolsGatewayRuntime singleton;

    private final DevToolsSessionManager sessionManager;
    private final InterceptRegistry interceptRegistry = new InterceptRegistry();
    private final InterceptFrameEngine interceptEngine;
    private final IUserContextExtractor userContextExtractor;
    private final IActionAuthChecker authChecker;
    private final long leaseTtlMillis;
    private final Map<String, IUserContext> boundContexts = new ConcurrentHashMap<>();

    public DevToolsGatewayRuntime(IUserContextExtractor extractor, IActionAuthChecker authChecker,
                                  long leaseTtlMillis, int logCapacity, long interceptTimeoutMs) {
        this.userContextExtractor = extractor;
        this.authChecker = authChecker;
        this.leaseTtlMillis = leaseTtlMillis;
        this.sessionManager = new DevToolsSessionManager(leaseTtlMillis, logCapacity);
        this.interceptEngine = new InterceptFrameEngine(interceptRegistry, interceptTimeoutMs,
                session -> DevToolsPermissions.requirePermission(authChecker,
                        sessionUserContext(session), DevToolsPermissions.INTERCEPT_WRITE));
    }

    /** 端点适配器与测试取用的静态单例（装配后 install，销毁时 uninstall）。 */
    public static DevToolsGatewayRuntime instance() {
        return singleton;
    }

    public static void installSingleton(DevToolsGatewayRuntime runtime) {
        singleton = runtime;
    }

    public DevToolsSessionManager sessionManager() {
        return sessionManager;
    }

    public InterceptRegistry interceptRegistry() {
        return interceptRegistry;
    }

    public InterceptFrameEngine interceptEngine() {
        return interceptEngine;
    }

    public long leaseTtlMillis() {
        return leaseTtlMillis;
    }

    /** attach 时从连接头提取用户上下文；extractor 缺失或提取失败返回 null（fail-closed）。 */
    public IUserContext extractUserContext(Map<String, Object> headers) {
        if (userContextExtractor == null)
            return null;
        try {
            return userContextExtractor.extractFromHeaders(headers);
        } catch (Exception e) {
            return null;
        }
    }

    public IActionAuthChecker authChecker() {
        return authChecker;
    }

    /** 会话绑定的用户上下文（attach 时固定），供拦截 resolve 权限校验。 */
    public IUserContext sessionUserContext(DevToolsSession session) {
        return boundContexts.get(session.sessionId());
    }

    /** 创建会话并绑定用户上下文与连接（handler 专用；权限位集合已通过 DevToolsPermissions 校验）。 */
    public DevToolsSession createSession(String sessionId, java.util.Set<String> permissions,
                                         IUserContext userContext, io.nop.graphql.core.ws.IWebSocketSession wsSession) {
        DevToolsSession session = sessionManager.attach(sessionId, permissions, wsSession);
        if (userContext != null)
            boundContexts.put(sessionId, userContext);
        boundConnections.put(sessionId, wsSession);
        return session;
    }

    public void dropSession(String sessionId) {
        sessionManager.detach(sessionId);
        boundContexts.remove(sessionId);
        boundConnections.remove(sessionId);
    }

    private final Map<String, io.nop.graphql.core.ws.IWebSocketSession> boundConnections = new ConcurrentHashMap<>();

    /**
     * 惰性租约清扫 + `session.forceDetach` 推送（plan 2594 Phase 2，closure audit Major-1
     * 修复）：handler 每条入站消息入口调用；过期会话标记 closed、推送 forceDetach 事件、
     * 解绑。返回清扫数量。
     */
    public int sweepAndNotify() {
        java.util.List<DevToolsSession> expired = sessionManager.sweepExpired();
        for (DevToolsSession session : expired) {
            boundContexts.remove(session.sessionId());
            io.nop.graphql.core.ws.IWebSocketSession wsSession = boundConnections.remove(session.sessionId());
            if (wsSession != null) {
                Map<String, Object> payload = new java.util.LinkedHashMap<>();
                payload.put("sessionId", session.sessionId());
                payload.put("reason", "lease-expired");
                try {
                    synchronized (wsSession) {
                        wsSession.sendMessage(RpcCodecHelper.event("session.forceDetach", payload));
                    }
                } catch (Exception e) {
                    // 连接已死时推送失败是预期路径：会话已清扫，忽略（对应连接 onClose 清理）
                    org.slf4j.LoggerFactory.getLogger(DevToolsGatewayRuntime.class)
                            .debug("nop.devtools.gateway.force-detach-send-fail", e);
                }
            }
        }
        return expired.size();
    }

    /** RPC event 帧构造helper（避免 runtime 反向依赖 handler）。 */
    private static final class RpcCodecHelper {
        static String event(String event, Map<String, Object> payload) {
            return io.nop.devtools.gateway.protocol.RpcCodec.event(event, payload);
        }
    }
}

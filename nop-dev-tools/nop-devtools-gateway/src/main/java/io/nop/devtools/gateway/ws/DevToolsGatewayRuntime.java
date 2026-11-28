/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.ws;

import io.nop.api.core.auth.IActionAuthChecker;
import io.nop.api.core.auth.IUserContext;
import io.nop.api.core.auth.IUserContextExtractor;
import io.nop.devtools.gateway.auth.DevToolsPermissions;
<<<<<<< HEAD
import io.nop.devtools.gateway.correlate.SpanCorrelator;
import io.nop.devtools.gateway.intercept.InterceptAuditLog;
import io.nop.devtools.gateway.intercept.InterceptFrameEngine;
import io.nop.devtools.gateway.intercept.InterceptRegistry;
import io.nop.devtools.gateway.spi.ICaptureMediaStoreSpi;
import io.nop.devtools.gateway.spi.IRecordingGatewaySpi;
import io.nop.devtools.gateway.store.DevToolsVfsStore;
=======
import io.nop.devtools.gateway.correlate.TraceCorrelator;
import io.nop.devtools.gateway.intercept.DevToolsServiceBoundary;
import io.nop.devtools.gateway.intercept.InterceptAuditRing;
import io.nop.devtools.gateway.intercept.InterceptFrameEngine;
import io.nop.devtools.gateway.intercept.InterceptRegistry;
import io.nop.devtools.gateway.intercept.ValueSnapshotGuard;
>>>>>>> 2eeb031da2 (feat(devtools): WI2 服务边界织入 + 全栈关联 + 改参审计环 (devtools-gateway-wi2, plan 2597))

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
    private final InterceptAuditRing auditRing;
    private final TraceCorrelator correlator;
    private final DevToolsServiceBoundary serviceBoundary;
    private final IUserContextExtractor userContextExtractor;
    private final IActionAuthChecker authChecker;
    private final long leaseTtlMillis;
    private final Map<String, IUserContext> boundContexts = new ConcurrentHashMap<>();
    private final SpanCorrelator spanCorrelator;
    private final DevToolsVfsStore store;
    private IRecordingGatewaySpi recordingSpi;
    private ICaptureMediaStoreSpi mediaStoreSpi;

    public DevToolsGatewayRuntime(IUserContextExtractor extractor, IActionAuthChecker authChecker,
                                  long leaseTtlMillis, int logCapacity, long interceptTimeoutMs) {
        this(extractor, authChecker, leaseTtlMillis, logCapacity, interceptTimeoutMs,
                new SpanCorrelator(DEFAULT_MAX_SPANS_PER_INTERACTION, DEFAULT_MAX_INTERACTIONS), null);
    }

    public DevToolsGatewayRuntime(IUserContextExtractor extractor, IActionAuthChecker authChecker,
                                  long leaseTtlMillis, int logCapacity, long interceptTimeoutMs,
                                  SpanCorrelator spanCorrelator, DevToolsVfsStore store) {
        this.userContextExtractor = extractor;
        this.authChecker = authChecker;
        this.leaseTtlMillis = leaseTtlMillis;
        this.spanCorrelator = spanCorrelator != null ? spanCorrelator
                : new SpanCorrelator(DEFAULT_MAX_SPANS_PER_INTERACTION, DEFAULT_MAX_INTERACTIONS);
        this.store = store;
        this.sessionManager = new DevToolsSessionManager(leaseTtlMillis, logCapacity);
        this.interceptEngine = new InterceptFrameEngine(interceptRegistry, interceptTimeoutMs,
                session -> DevToolsPermissions.requirePermission(authChecker,
<<<<<<< HEAD
                        sessionUserContext(session), DevToolsPermissions.INTERCEPT_WRITE),
                new InterceptAuditLog(DEFAULT_MAX_AUDIT_ENTRIES));
        this.sessionManager.setExpiryListener(this::onSessionsExpired);
        this.sessionManager.startSweepTimer();
    }

    public static final int DEFAULT_MAX_SPANS_PER_INTERACTION = 256;
    public static final int DEFAULT_MAX_INTERACTIONS = 1024;
    public static final int DEFAULT_MAX_AUDIT_ENTRIES = 1024;

    /**
     * 录制控制面 SPI（plan 2598 Phase 2）。为 {@code null} 时 {@code record.*} 方法族与
     * {@code capabilities} 协商显式返回 {@code method-not-implemented}——不静默成功。
     */
    public IRecordingGatewaySpi recordingSpi() {
        return recordingSpi;
    }

    public void setRecordingSpi(IRecordingGatewaySpi recordingSpi) {
        this.recordingSpi = recordingSpi;
    }

    /** 媒体存储 SPI；为 {@code null} 时 {@code kind="session"} 上传显式失败。 */
    public ICaptureMediaStoreSpi mediaStoreSpi() {
        return mediaStoreSpi;
    }

    public void setMediaStoreSpi(ICaptureMediaStoreSpi mediaStoreSpi) {
        this.mediaStoreSpi = mediaStoreSpi;
    }

    /** 后端 span 关联表（correlate.spansQuery 的数据面）。 */
    public SpanCorrelator spanCorrelator() {
        return spanCorrelator;
    }

    /**
     * VFS 存储（capture.upload / baseline.get/put 的后端）。为 {@code null} 时这三类方法
     * 显式失败而不是静默降级——写入需要配置 {@code nop.core.resource.dir-override-vfs}。
     */
    public DevToolsVfsStore store() {
        return store;
    }

    /** 停止租约定时器（装配销毁时调用；幂等，重复调用安全）。 */
    public void shutdown() {
        sessionManager.stopSweepTimer();
=======
                        sessionUserContext(session), DevToolsPermissions.INTERCEPT_WRITE));
        this.auditRing = new InterceptAuditRing(logCapacity);
        this.correlator = new TraceCorrelator(logCapacity);
        // plan 2597 N2：织入单目标 = 最近 attach 会话；快照守卫默认 depth 8 / string 64k / entries 100
        this.serviceBoundary = new DevToolsServiceBoundary(interceptEngine,
                sessionManager::latestAttached, new ValueSnapshotGuard(8, 64_000, 100), auditRing, correlator);
>>>>>>> 2eeb031da2 (feat(devtools): WI2 服务边界织入 + 全栈关联 + 改参审计环 (devtools-gateway-wi2, plan 2597))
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

    /** 服务边界织入通道（plan 2597）：装饰器宿主接线的取用面。 */
    public DevToolsServiceBoundary serviceBoundary() {
        return serviceBoundary;
    }

    public InterceptAuditRing auditRing() {
        return auditRing;
    }

    public TraceCorrelator correlator() {
        return correlator;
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
        dropSession(sessionId, "detached");
    }

    /** 摘除会话并回调录制 SPI（plan 2598 Phase 2：孤儿录制会话自动中止）。 */
    public void dropSession(String sessionId, String reason) {
        sessionManager.detach(sessionId);
        boundContexts.remove(sessionId);
        boundConnections.remove(sessionId);
        notifySessionEnded(sessionId, reason);
    }

    /**
     * FT4.4（plan 2606）：录制宽限到期反向通知——摘除 WS 会话（租约/绑定）并向连接
     * 推送 forceDetach(grace-expired)。recorder 宽限定时器回调入口；连接已死时推送
     * 失败为预期路径（会话已清理）。
     */
    public void expireDetachedSession(String sessionId) {
        sessionManager.detach(sessionId);
        boundContexts.remove(sessionId);
        io.nop.graphql.core.ws.IWebSocketSession wsSession = boundConnections.remove(sessionId);
        notifySessionEnded(sessionId, "grace-expired");
        if (wsSession != null) {
            Map<String, Object> payload = new java.util.LinkedHashMap<>();
            payload.put("sessionId", sessionId);
            payload.put("reason", "grace-expired");
            try {
                synchronized (wsSession) {
                    wsSession.sendMessage(RpcCodecHelper.event("session.forceDetach", payload));
                }
            } catch (Exception e) {
                org.slf4j.LoggerFactory.getLogger(DevToolsGatewayRuntime.class)
                        .debug("nop.devtools.gateway.grace-detach-send-fail", e);
            }
        }
    }

    /** 连接终结通知；SPI 缺失或抛错均不影响会话清理（录制故障绝不中断业务）。 */
    private void notifySessionEnded(String sessionId, String reason) {
        IRecordingGatewaySpi spi = recordingSpi;
        if (spi == null)
            return;
        try {
            spi.onSessionEnded(sessionId, reason);
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger(DevToolsGatewayRuntime.class)
                    .warn("nop.devtools.gateway.recording-session-ended-fail", e);
        }
    }

    private final Map<String, io.nop.graphql.core.ws.IWebSocketSession> boundConnections = new ConcurrentHashMap<>();

    /**
     * 惰性租约清扫 + {@code session.forceDetach} 推送：handler 每条入站消息入口调用，
     * 租约定时器也经同一路径通知。返回清扫数量。
     *
     * <p>推送给**本次实际被摘除**的会话（由管理器透传），不在推送时二次扫描——
     * 二次扫描会因会话已被摘除而漏推（plan 2598 WI2 修复）。
     */
    public int sweepAndNotify() {
        return sessionManager.sweepExpiredAndNotify();
    }

    /** 对管理器摘除的过期会话逐个推送 forceDetach 并解绑（expiry listener 实现）。 */
    private void onSessionsExpired(java.util.List<DevToolsSession> expired) {
        for (DevToolsSession session : expired) {
            boundContexts.remove(session.sessionId());
            notifySessionEnded(session.sessionId(), "lease-expired");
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
    }

    /** RPC event 帧构造helper（避免 runtime 反向依赖 handler）。 */
    private static final class RpcCodecHelper {
        static String event(String event, Map<String, Object> payload) {
            return io.nop.devtools.gateway.protocol.RpcCodec.event(event, payload);
        }
    }
}

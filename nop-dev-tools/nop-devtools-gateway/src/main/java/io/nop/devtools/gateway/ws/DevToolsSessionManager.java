/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.ws;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 会话表（plan 2594 Phase 2）：attach/detach/heartbeat + 租约清扫。清扫在每次
 * 访问入口惰性执行（测试可控），并由可选的租约定时器周期性驱动——断连宽限到期
 * 的回调需要独立触发源，仅靠惰性清扫无法在无入站消息时触发 forceDetach
 * （plan 2598 baseline 缺口）。定时器由 {@link DevToolsGatewayRuntime} 按需启用。
 */
public class DevToolsSessionManager {
    private final long leaseTtlMillis;
    private final int logCapacity;
    private final Map<String, DevToolsSession> sessions = new ConcurrentHashMap<>();
<<<<<<< HEAD
    private volatile ScheduledExecutorService sweepTimer;
    private volatile Consumer<List<DevToolsSession>> expiryListener;
=======
    /** 最近 attach 且未关闭的会话（plan 2597 N2 裁定：织入单目标投递；volatile 单写多读）。 */
    private volatile DevToolsSession latestAttached;
>>>>>>> 2eeb031da2 (feat(devtools): WI2 服务边界织入 + 全栈关联 + 改参审计环 (devtools-gateway-wi2, plan 2597))

    public DevToolsSessionManager(long leaseTtlMillis, int logCapacity) {
        this.leaseTtlMillis = leaseTtlMillis;
        this.logCapacity = logCapacity;
    }

    /**
     * 启动周期性租约清扫（幂等）。间隔取租约 TTL 的四分之一（下限 100ms），
     * 保证过期会话最多延迟 TTL/4 被摘除；销毁时必须调用 {@link #stopSweepTimer()}。
     */
    public synchronized void startSweepTimer() {
        if (sweepTimer != null)
            return;
        long period = Math.max(100L, leaseTtlMillis / 4);
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "nop-devtools-lease-sweep");
            thread.setDaemon(true);
            return thread;
        });
        timer.scheduleWithFixedDelay(() -> {
            try {
                sweepExpiredAndNotify();
            } catch (Exception e) {
                org.slf4j.LoggerFactory.getLogger(DevToolsSessionManager.class)
                        .warn("nop.devtools.gateway.lease-sweep-fail", e);
            }
        }, period, period, TimeUnit.MILLISECONDS);
        this.sweepTimer = timer;
    }

    public synchronized void stopSweepTimer() {
        if (sweepTimer != null) {
            sweepTimer.shutdownNow();
            sweepTimer = null;
        }
    }

    /**
     * 注册过期通知回调。回调收到**本次被摘除的会话列表**——所有摘除路径（惰性
     * attach/require 与定时器）都经此处通知，否则只摘除不通知会让绑定连接收不到
     * {@code session.forceDetach}，宽限到期的回调就丢失了。
     */
    public void setExpiryListener(Consumer<List<DevToolsSession>> listener) {
        this.expiryListener = listener;
    }

    /** 清扫并通知，返回本次清扫数量。 */
    public int sweepExpiredAndNotify() {
        List<DevToolsSession> expired = sweepExpired();
        Consumer<List<DevToolsSession>> listener = expiryListener;
        if (listener != null && !expired.isEmpty()) {
            try {
                listener.accept(expired);
            } catch (Exception e) {
                org.slf4j.LoggerFactory.getLogger(DevToolsSessionManager.class)
                        .warn("nop.devtools.gateway.lease-expiry-listener-fail", e);
            }
        }
        return expired.size();
    }

    public DevToolsSession attach(String sessionId, Set<String> permissions,
                                  io.nop.graphql.core.ws.IWebSocketSession wsSession) {
        sweepExpiredAndNotify();
        DevToolsSession created = new DevToolsSession(sessionId, permissions, leaseTtlMillis, logCapacity, wsSession);
        DevToolsSession existing = sessions.putIfAbsent(sessionId, created);
        if (existing != null && !existing.isClosed()) {
            latestAttached = existing;
            return existing;
        }
        sessions.put(sessionId, created);
        latestAttached = created;
        return created;
    }

    /** 最近 attach 且未关闭的会话（无会话返回 null）；过期会话惰性清扫后不可达。 */
    public DevToolsSession latestAttached() {
        DevToolsSession session = latestAttached;
        if (session == null)
            return null;
        if (session.isClosed() || session.isExpired(System.currentTimeMillis())) {
            latestAttached = null;
            return null;
        }
        return session;
    }

    public DevToolsSession require(String sessionId) {
        sweepExpiredAndNotify();
        DevToolsSession session = sessions.get(sessionId);
        if (session == null || session.isClosed())
            return null;
        return session;
    }

    public boolean detach(String sessionId) {
        DevToolsSession session = sessions.remove(sessionId);
        if (session == null)
            return false;
        session.markClosed();
        if (latestAttached == session)
            latestAttached = null;
        return true;
    }

    /** 只清扫不通知（内部用）；对外路径请走 {@link #sweepExpiredAndNotify()} 以保证推送 forceDetach。 */
    public List<DevToolsSession> sweepExpired() {
        long now = System.currentTimeMillis();
        List<DevToolsSession> expired = new ArrayList<>();
        for (DevToolsSession session : sessions.values()) {
            if (session.isExpired(now) && !session.isClosed()) {
                session.markClosed();
                sessions.remove(session.sessionId());
                expired.add(session);
            }
        }
        return expired;
    }

    public Map<String, DevToolsSession> snapshot() {
        return new LinkedHashMap<>(sessions);
    }
}

/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.ws;

import io.nop.api.core.exceptions.NopException;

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

import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_SESSION_EXISTS;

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
    private volatile ScheduledExecutorService sweepTimer;
    private volatile Consumer<List<DevToolsSession>> expiryListener;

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

    /**
     * attach（plan 2646 Phase 5 / T-4a 裁定）：sessionId 由客户端指定，归属语义
     * fail-closed——空闲 id（无会话或已关闭）才允许创建；现存会话**原连接已断开**
     * （{@code isClosed()}）且请求者为**原身份**（ownerKey 相同）时允许重连恢复；
     * 其余（跨身份、原连接仍存活）一律抛 {@code ERR_DEVTOOLS_SESSION_EXISTS}。
     * 经 {@code compute} 原子判定，并发 attach 同一 id 不会互相覆盖。
     */
    public DevToolsSession attach(String sessionId, Set<String> permissions, String ownerKey,
                                  io.nop.graphql.core.ws.IWebSocketSession wsSession) {
        sweepExpiredAndNotify();
        DevToolsSession created = new DevToolsSession(sessionId, permissions, ownerKey,
                leaseTtlMillis, logCapacity, wsSession);
        sessions.compute(sessionId, (id, existing) -> {
            if (existing == null || existing.isClosed())
                return created;
            if (ownerKey.equals(existing.ownerKey()) && existing.wsSession().isClosed())
                return created; // 原身份重连恢复（原连接已 closed）
            throw new NopException(ERR_DEVTOOLS_SESSION_EXISTS).param("sessionId", sessionId);
        });
        return created;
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
        return true;
    }

    /** 只清扫不通知（内部用）；对外路径请走 {@link #sweepExpiredAndNotify()} 以保证推送 forceDetach。 */
    public List<DevToolsSession> sweepExpired() {
        long now = System.currentTimeMillis();
        List<DevToolsSession> expired = new ArrayList<>();
        for (DevToolsSession session : sessions.values()) {
            if (session.isExpired(now) && !session.isClosed()) {
                session.markClosed();
                sessions.remove(session.sessionId(), session);
                expired.add(session);
            }
        }
        return expired;
    }

    public Map<String, DevToolsSession> snapshot() {
        return new LinkedHashMap<>(sessions);
    }
}

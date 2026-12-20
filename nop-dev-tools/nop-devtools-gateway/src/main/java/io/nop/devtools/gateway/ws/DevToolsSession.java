/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.ws;

import io.nop.api.core.exceptions.NopException;
import io.nop.devtools.gateway.protocol.RpcCodec;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * DevTools 会话（plan 2594 Phase 2）：连接绑定的 sessionId、权限位集合、租约截止、
 * log 环形缓冲（容量上限 + 丢弃计数，对齐 flux Console 的 driver 限频语义）。
 * 线程安全：所有状态经 session 监视器互斥（与 xlang-debug-web 出站锁同款纪律）。
 */
public class DevToolsSession {
    private final String sessionId;
    private final Set<String> permissions;
    private final String ownerKey;
    private final long leaseTtlMillis;
    private final int logCapacity;
    private final io.nop.graphql.core.ws.IWebSocketSession wsSession;
    private final Deque<Map<String, Object>> logBuffer;
    private long leaseDeadline;
    private long droppedLogCount;
    private boolean closed;

    public DevToolsSession(String sessionId, Set<String> permissions, long leaseTtlMillis, int logCapacity,
                           io.nop.graphql.core.ws.IWebSocketSession wsSession) {
        this(sessionId, permissions, "", leaseTtlMillis, logCapacity, wsSession);
    }

    public DevToolsSession(String sessionId, Set<String> permissions, String ownerKey, long leaseTtlMillis,
                           int logCapacity, io.nop.graphql.core.ws.IWebSocketSession wsSession) {
        this.sessionId = sessionId;
        this.permissions = permissions;
        this.ownerKey = ownerKey;
        this.leaseTtlMillis = leaseTtlMillis;
        this.logCapacity = logCapacity;
        this.wsSession = wsSession;
        this.logBuffer = new ArrayDeque<>(logCapacity);
        this.leaseDeadline = System.currentTimeMillis() + leaseTtlMillis;
    }

    public String sessionId() {
        return sessionId;
    }

    public Set<String> permissions() {
        return permissions;
    }

    /** 会话归属身份键（attach 用户的 userId）；重连恢复与占用判定依据（plan 2646 T-4a）。 */
    public String ownerKey() {
        return ownerKey;
    }

    public io.nop.graphql.core.ws.IWebSocketSession wsSession() {
        return wsSession;
    }

    public boolean hasPermission(String permission) {
        return permissions.contains(permission);
    }

    public synchronized boolean isExpired(long now) {
        return now > leaseDeadline;
    }

    public synchronized boolean isClosed() {
        return closed;
    }

    public synchronized void touch() {
        this.leaseDeadline = System.currentTimeMillis() + leaseTtlMillis;
    }

    public synchronized void markClosed() {
        this.closed = true;
    }

    /** 入站 log.emit：环形缓冲入队；超限丢弃最早条目并累计丢弃计数（丢弃计数入出站 payload）。 */
    public synchronized void appendLog(Map<String, Object> logEntry) {
        while (logBuffer.size() >= logCapacity) {
            logBuffer.pollFirst();
            droppedLogCount++;
        }
        logBuffer.addLast(logEntry);
    }

    public synchronized Map<String, Object> logSnapshot() {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("logs", new ArrayList<>(logBuffer));
        snapshot.put("droppedLogCount", droppedLogCount);
        snapshot.put("sessionId", sessionId);
        return snapshot;
    }

    /** 出站辅助：向绑定 WS 连接推送 event 帧（schema 校验失败抛协议异常）。 */
    public void sendEvent(String event, Map<String, Object> payload) {
        String text = RpcCodec.event(event, payload);
        synchronized (wsSession) {
            try {
                wsSession.sendMessage(text);
            } catch (java.io.IOException e) {
                throw new NopException(io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_SESSION_NOT_FOUND, e);
            }
        }
    }
}

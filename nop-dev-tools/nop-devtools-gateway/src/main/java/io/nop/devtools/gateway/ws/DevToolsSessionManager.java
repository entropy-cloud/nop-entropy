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

/**
 * 会话表（plan 2594 Phase 2）：attach/detach/heartbeat + 租约清扫。清扫在每次
 * 访问入口惰性执行（测试可控，无后台线程依赖），expired 会话标记 closed 并由
 * handler 推送 {@code session.forceDetach}。
 */
public class DevToolsSessionManager {
    private final long leaseTtlMillis;
    private final int logCapacity;
    private final Map<String, DevToolsSession> sessions = new ConcurrentHashMap<>();

    public DevToolsSessionManager(long leaseTtlMillis, int logCapacity) {
        this.leaseTtlMillis = leaseTtlMillis;
        this.logCapacity = logCapacity;
    }

    public DevToolsSession attach(String sessionId, Set<String> permissions,
                                  io.nop.graphql.core.ws.IWebSocketSession wsSession) {
        sweepExpired();
        DevToolsSession created = new DevToolsSession(sessionId, permissions, leaseTtlMillis, logCapacity, wsSession);
        DevToolsSession existing = sessions.putIfAbsent(sessionId, created);
        if (existing != null && !existing.isClosed())
            return existing;
        sessions.put(sessionId, created);
        return created;
    }

    public DevToolsSession require(String sessionId) {
        sweepExpired();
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

    /** 清扫过期会话，返回被清扫的会话列表（handler 负责逐会话推送 session.forceDetach）。 */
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

/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.ws;

import io.nop.graphql.core.ws.IWebSocketSession;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * mock WS 会话（plan 2594 Phase 2：复刻 nop-xlang-debug-web MockWsSession 模式，
 * 本模块 test 树自建——先例类不导出）。记录全部出站文本并支持模拟关闭。
 */
public class MockWsSession implements IWebSocketSession {
    public final List<String> outbound = new CopyOnWriteArrayList<>();
    private volatile boolean closed;

    @Override
    public synchronized void sendMessage(String text) {
        if (closed)
            throw new IllegalStateException("session closed");
        outbound.add(text);
        notifyAll();
    }

    public synchronized boolean awaitMessageAfter(int previousCount, long timeoutMs) throws InterruptedException {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (outbound.size() <= previousCount) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0)
                return false;
            java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(this, remaining);
        }
        return true;
    }

    @Override
    public void close(short code, String reason) {
        closed = true;
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    public String lastMessage() {
        return outbound.isEmpty() ? null : outbound.get(outbound.size() - 1);
    }

    /** 出站末条转为 Map（event / response 帧）。 */
    @SuppressWarnings("unchecked")
    public java.util.Map<String, Object> lastFrame() {
        return io.nop.core.lang.json.JsonTool.parseMap(lastMessage());
    }
}

/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.quarkus.web.ws;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.security.Principal;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F-format-misc-08：DevTools 网关 WS 端点（Quarkus 宿主）行为钉——
 * ①runtime 未初始化时连接以 NORMAL_CLOSURE 关闭且不挂载 handler；
 * ②runtime 存在时挂载 String message handler，onClose 透传不抛错。
 */
public class TestDevToolsGatewayEndpointQuarkus {

    private static final String HANDLER_KEY = "nop-devtools.handler";

    private final DevToolsGatewayWebSocketEndpoint endpoint = new DevToolsGatewayWebSocketEndpoint();
    private io.nop.devtools.gateway.ws.DevToolsGatewayRuntime installed;

    @AfterEach
    public void tearDown() {
        if (installed != null)
            io.nop.devtools.gateway.ws.DevToolsGatewayRuntime.installSingleton(null);
    }

    @Test
    public void testRuntimeNotInitializedClosesWithNormalClosure() {
        assertNull(io.nop.devtools.gateway.ws.DevToolsGatewayRuntime.instance(),
                "test module must run with gateway singleton unset");
        FakeSession session = new FakeSession();
        endpoint.onOpen(session, null);
        assertEquals(1000, session.closeCode, "NORMAL_CLOSURE = 1000");
        assertTrue(session.closeReason.contains("not initialized"));
        assertFalse(session.userProperties.containsKey(HANDLER_KEY));
        assertTrue(session.messageHandlers.isEmpty(), "no message handler may be mounted");
    }

    @Test
    public void testRuntimePresentMountsHandlerAndForwardsClose() {
        io.nop.devtools.gateway.ws.DevToolsGatewayRuntime runtime =
                new io.nop.devtools.gateway.ws.DevToolsGatewayRuntime(
                        headers -> null,
                        (actionName, context) -> false,
                        60_000L, 10, 3_000L);
        installed = runtime;
        io.nop.devtools.gateway.ws.DevToolsGatewayRuntime.installSingleton(runtime);

        FakeSession session = new FakeSession();
        endpoint.onOpen(session, null);
        assertTrue(session.userProperties.containsKey(HANDLER_KEY),
                "handler must be mounted when runtime exists");
        // R2.1 plan 2715：POJO 注解式端点——消息经 @OnMessage 委派（原先 addMessageHandler
        // 在 undertow 的 @ServerEndpoint 下不会触发，消息被静默丢弃）。未知 method 触发
        // error envelope 回执，证明入站消息确实到达 handler。
        endpoint.onMessage(session, "{\"id\":\"p1\",\"method\":\"no.such.method\"}");
        assertEquals(1, session.sentMessages.size(), "@OnMessage must forward to the mounted handler");
        assertTrue(((String) session.sentMessages.get(0)).contains("p1"), "reply must echo the rpc id");

        // onClose/onError 无 handler 或有 handler 均为安全透传
        endpoint.onClose(session, new jakarta.websocket.CloseReason(
                jakarta.websocket.CloseReason.CloseCodes.NORMAL_CLOSURE, "test"));
        endpoint.onClose(new FakeSession(), null);
        endpoint.onError(new FakeSession(), new RuntimeException("boom"));
    }

    /** jakarta {@link jakarta.websocket.Session} 最小桩。 */
    static class FakeSession implements jakarta.websocket.Session {
        final Map<String, Object> userProperties = new java.util.HashMap<>();
        final List<Object> messageHandlers = new java.util.ArrayList<>();
        final List<Object> sentMessages = new java.util.ArrayList<>();
        volatile int closeCode = -1;
        volatile String closeReason;
        volatile boolean closed;

        @Override
        public jakarta.websocket.WebSocketContainer getContainer() {
            return null;
        }

        @Override
        public void addMessageHandler(jakarta.websocket.MessageHandler handler) {
            messageHandlers.add(handler);
        }

        @Override
        public <T> void addMessageHandler(Class<T> clazz, jakarta.websocket.MessageHandler.Whole<T> handler) {
            messageHandlers.add(handler);
        }

        @Override
        public <T> void addMessageHandler(Class<T> clazz, jakarta.websocket.MessageHandler.Partial<T> handler) {
            messageHandlers.add(handler);
        }

        @Override
        public Set<jakarta.websocket.MessageHandler> getMessageHandlers() {
            return Collections.emptySet();
        }

        @Override
        public void removeMessageHandler(jakarta.websocket.MessageHandler handler) {
        }

        @Override
        public String getProtocolVersion() {
            return "";
        }

        @Override
        public String getNegotiatedSubprotocol() {
            return "";
        }

        @Override
        public List<jakarta.websocket.Extension> getNegotiatedExtensions() {
            return Collections.emptyList();
        }

        @Override
        public boolean isSecure() {
            return false;
        }

        @Override
        public boolean isOpen() {
            return !closed;
        }

        @Override
        public long getMaxIdleTimeout() {
            return 0;
        }

        @Override
        public void setMaxIdleTimeout(long timeout) {
        }

        @Override
        public void setMaxBinaryMessageBufferSize(int size) {
        }

        @Override
        public int getMaxBinaryMessageBufferSize() {
            return 0;
        }

        @Override
        public void setMaxTextMessageBufferSize(int size) {
        }

        @Override
        public int getMaxTextMessageBufferSize() {
            return 0;
        }

        @Override
        public jakarta.websocket.RemoteEndpoint.Async getAsyncRemote() {
            // R2.1 plan 2715：出站走 async remote（undertow 禁 IO 线程 blocking send），
            // 桩同步转发到 sentMessages 供 @OnMessage 委派断言使用
            return new jakarta.websocket.RemoteEndpoint.Async() {
                @Override
                public java.util.concurrent.Future<java.lang.Void> sendText(String text) {
                    sentMessages.add(text);
                    return java.util.concurrent.CompletableFuture.completedFuture(null);
                }

                @Override
                public void sendText(String text, jakarta.websocket.SendHandler handler) {
                    sentMessages.add(text);
                    handler.onResult(new jakarta.websocket.SendResult());
                }

                @Override
                public java.util.concurrent.Future<java.lang.Void> sendBinary(java.nio.ByteBuffer data) {
                    return java.util.concurrent.CompletableFuture.completedFuture(null);
                }

                @Override
                public void sendBinary(java.nio.ByteBuffer data, jakarta.websocket.SendHandler handler) {
                    handler.onResult(new jakarta.websocket.SendResult());
                }

                @Override
                public java.util.concurrent.Future<java.lang.Void> sendObject(Object o) {
                    sentMessages.add(String.valueOf(o));
                    return java.util.concurrent.CompletableFuture.completedFuture(null);
                }

                @Override
                public void sendObject(Object o, jakarta.websocket.SendHandler handler) {
                    sentMessages.add(String.valueOf(o));
                    handler.onResult(new jakarta.websocket.SendResult());
                }

                @Override
                public long getSendTimeout() {
                    return 0;
                }

                @Override
                public void setSendTimeout(long timeout) {
                }

                @Override
                public void setBatchingAllowed(boolean allowed) {
                }

                @Override
                public boolean getBatchingAllowed() {
                    return false;
                }

                @Override
                public void flushBatch() {
                }

                @Override
                public void sendPing(java.nio.ByteBuffer applicationData) {
                }

                @Override
                public void sendPong(java.nio.ByteBuffer applicationData) {
                }
            };
        }

        @Override
        public jakarta.websocket.RemoteEndpoint.Basic getBasicRemote() {
            return new jakarta.websocket.RemoteEndpoint.Basic() {
                @Override
                public void sendText(String text) {
                    sentMessages.add(text);
                }

                @Override
                public void sendBinary(java.nio.ByteBuffer data) {
                }

                @Override
                public void sendObject(Object o) {
                    sentMessages.add(String.valueOf(o));
                }

                @Override
                public void sendText(String text, boolean isLast) {
                    sentMessages.add(text);
                }

                @Override
                public void sendBinary(java.nio.ByteBuffer data, boolean isLast) {
                }

                @Override
                public java.io.OutputStream getSendStream() {
                    throw new UnsupportedOperationException();
                }

                @Override
                public java.io.Writer getSendWriter() {
                    throw new UnsupportedOperationException();
                }

                @Override
                public void sendPing(java.nio.ByteBuffer applicationData) {
                }

                @Override
                public void sendPong(java.nio.ByteBuffer applicationData) {
                }

                @Override
                public void flushBatch() {
                }

                @Override
                public void setBatchingAllowed(boolean allowed) {
                }

                @Override
                public boolean getBatchingAllowed() {
                    return false;
                }
            };
        }

        @Override
        public String getId() {
            return "fake";
        }

        @Override
        public void close() {
            closed = true;
        }

        @Override
        public void close(jakarta.websocket.CloseReason reason) {
            closed = true;
            this.closeCode = reason.getCloseCode().getCode();
            this.closeReason = reason.getReasonPhrase();
        }

        @Override
        public URI getRequestURI() {
            return null;
        }

        @Override
        public Map<String, List<String>> getRequestParameterMap() {
            return Collections.emptyMap();
        }

        @Override
        public String getQueryString() {
            return "";
        }

        @Override
        public Map<String, String> getPathParameters() {
            return Collections.emptyMap();
        }

        @Override
        public Map<String, Object> getUserProperties() {
            return userProperties;
        }

        @Override
        public Principal getUserPrincipal() {
            return null;
        }

        @Override
        public Set<jakarta.websocket.Session> getOpenSessions() {
            return Collections.emptySet();
        }
    }
}

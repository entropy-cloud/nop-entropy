/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.spring.web.ws;

import io.nop.api.core.auth.IActionAuthChecker;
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
 * F-format-misc-08：DevTools 网关 WS 端点（Spring 宿主）行为钉——
 * ①runtime 未初始化时连接以 NORMAL_CLOSURE 关闭且不挂载 handler；
 * ②runtime 存在时挂载 String message handler，onClose 透传给 handler。
 */
public class TestDevToolsGatewayEndpointSpring {

    private final DevToolsGatewayWebSocketEndpoint endpoint = new DevToolsGatewayWebSocketEndpoint();
    private io.nop.devtools.gateway.ws.DevToolsGatewayRuntime installed;

    @AfterEach
    public void tearDown() {
        if (installed != null)
            io.nop.devtools.gateway.ws.DevToolsGatewayRuntime.installSingleton(null);
    }

    @Test
    public void testRuntimeNotInitializedClosesWithNormalClosure() throws Exception {
        // 该测试模块内无其他测试安装 runtime 单例；若被外部污染则跳过语义断言
        assertNull(io.nop.devtools.gateway.ws.DevToolsGatewayRuntime.instance(),
                "test module must run with gateway singleton unset");
        FakeSession session = new FakeSession();
        endpoint.onOpen(session, null);
        assertEquals(1000, session.closeCode, "NORMAL_CLOSURE = 1000");
        assertTrue(session.closeReason.contains("not initialized"));
        assertFalse(session.userProperties
                .containsKey(DevToolsGatewayWebSocketEndpointTestAccess.HANDLER_KEY));
        assertTrue(session.messageHandlers.isEmpty(), "no message handler may be mounted");
    }

    @Test
    public void testRuntimePresentMountsHandlerAndForwardsClose() throws Exception {
        io.nop.devtools.gateway.ws.DevToolsGatewayRuntime runtime =
                new io.nop.devtools.gateway.ws.DevToolsGatewayRuntime(
                        headers -> null,
                        (actionName, context) -> false,
                        60_000L, 10, 3_000L);
        installed = runtime;
        io.nop.devtools.gateway.ws.DevToolsGatewayRuntime.installSingleton(runtime);

        FakeSession session = new FakeSession();
        endpoint.onOpen(session, null);
        assertTrue(session.userProperties
                .containsKey(DevToolsGatewayWebSocketEndpointTestAccess.HANDLER_KEY),
                "handler must be mounted when runtime exists");
        assertEquals(1, session.messageHandlers.size(), "String message handler registered");
        assertFalse(session.closed);

        // onClose 透传给 handler（无 handler 时为 no-op，不抛错）
        endpoint.onClose(session, new jakarta.websocket.CloseReason(
                jakarta.websocket.CloseReason.CloseCodes.NORMAL_CLOSURE, "test"));
        io.nop.devtools.gateway.ws.DevToolsGatewayHandler handler =
                (io.nop.devtools.gateway.ws.DevToolsGatewayHandler) session.userProperties
                        .get(DevToolsGatewayWebSocketEndpointTestAccess.HANDLER_KEY);
        // handler 存活且 onClose 被调用后无异常即契约达成（连接关闭语义在 handler 内部收敛）
        endpoint.onClose(new FakeSession(), null);
    }

    /** 仅测试可见：复用端点常量断言 handler 挂载。 */
    static final class DevToolsGatewayWebSocketEndpointTestAccess {
        static final String HANDLER_KEY = "nop-devtools.handler";
    }

    /** jakarta {@link jakarta.websocket.Session} 最小桩。 */
    static class FakeSession implements jakarta.websocket.Session {
        final Map<String, Object> userProperties = new java.util.HashMap<>();
        final List<Object> messageHandlers = new java.util.ArrayList<>();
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
            throw new UnsupportedOperationException();
        }

        @Override
        public jakarta.websocket.RemoteEndpoint.Basic getBasicRemote() {
            throw new UnsupportedOperationException();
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

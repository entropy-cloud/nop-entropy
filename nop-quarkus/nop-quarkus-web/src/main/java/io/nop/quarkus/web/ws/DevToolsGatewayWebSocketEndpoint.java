/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.quarkus.web.ws;

import io.nop.devtools.gateway.ws.DevToolsGatewayHandler;
import io.nop.devtools.gateway.ws.DevToolsGatewayRuntime;
import io.nop.graphql.core.ws.IWebSocketSession;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.websocket.CloseReason;
import jakarta.websocket.Endpoint;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.Session;
import jakarta.websocket.server.ServerEndpoint;

import java.io.IOException;

/**
 * Flux DevTools 网关 WS 端点（Quarkus 宿主，plan 2598 WI4）。
 *
 * <p>Quarkus 容器扫描态端点恒注册，因此开关门在 {@code onOpen} 内判定：runtime 单例为
 * null（{@code nop.devtools.gateway.enabled=false} 或初始化未执行）即按 NORMAL_CLOSURE
 * 关闭连接，不开放调试通道。业务全在 {@link DevToolsGatewayHandler}。
 */
@ApplicationScoped
@ServerEndpoint("/ws/devtools-gateway")
public class DevToolsGatewayWebSocketEndpoint extends Endpoint {
    private static final String HANDLER_KEY = "nop-devtools.handler";

    @Override
    public void onOpen(Session session, EndpointConfig config) {
        DevToolsGatewayRuntime runtime = DevToolsGatewayRuntime.instance();
        if (runtime == null) {
            closeQuietly(session, "devtools gateway not initialized");
            return;
        }
        DevToolsGatewayHandler handler = new DevToolsGatewayHandler(runtime,
                new QuarkusDevToolsSession(session));
        session.getUserProperties().put(HANDLER_KEY, handler);
        session.addMessageHandler(String.class, handler::onMessage);
    }

    @Override
    public void onClose(Session session, CloseReason closeReason) {
        DevToolsGatewayHandler handler = handlerOf(session);
        if (handler != null)
            handler.onClose();
    }

    @Override
    public void onError(Session session, Throwable thr) {
        DevToolsGatewayHandler handler = handlerOf(session);
        if (handler != null)
            handler.onThrowable(thr);
    }

    private static DevToolsGatewayHandler handlerOf(Session session) {
        Object handler = session.getUserProperties().get(HANDLER_KEY);
        return handler instanceof DevToolsGatewayHandler h ? h : null;
    }

    private static void closeQuietly(Session session, String reason) {
        try {
            session.close(new CloseReason(CloseReason.CloseCodes.NORMAL_CLOSURE, reason));
        } catch (IOException e) {
            // 容器会话已失效：关闭失败无需处理
        }
    }

    /** jakarta {@link Session} → 平台 {@link IWebSocketSession} 适配（出站串行化）。 */
    static class QuarkusDevToolsSession implements IWebSocketSession {
        private final Session session;

        QuarkusDevToolsSession(Session session) {
            this.session = session;
        }

        @Override
        public void sendMessage(String message) throws IOException {
            synchronized (this) {
                session.getBasicRemote().sendText(message);
            }
        }

        @Override
        public void close(short statusCode, String reason) {
            try {
                session.close(new CloseReason(CloseReason.CloseCodes.getCloseCode(statusCode), reason));
            } catch (IOException e) {
                // 连接已死：忽略
            }
        }

        @Override
        public boolean isClosed() {
            return !session.isOpen();
        }
    }
}

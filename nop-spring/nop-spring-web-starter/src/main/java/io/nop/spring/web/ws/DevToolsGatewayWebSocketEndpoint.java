/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.spring.web.ws;

import io.nop.devtools.gateway.ws.DevToolsGatewayHandler;
import io.nop.devtools.gateway.ws.DevToolsGatewayRuntime;
import io.nop.graphql.core.ws.IWebSocketSession;
import jakarta.websocket.CloseReason;
import jakarta.websocket.Endpoint;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.Session;
import jakarta.websocket.server.ServerEndpoint;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * Flux DevTools 网关 WS 端点（Spring 宿主，plan 2598 WI4）。
 *
 * <p>开关门 {@code nop.devtools.gateway.enabled=true}（默认 false → 端点不注册）。
 * 复用 {@link JsonRpcWebSocketEndpoint} 的 jakarta {@link Endpoint} +
 * {@code ServerEndpointExporter} 机制；业务全部在
 * {@link DevToolsGatewayHandler}，本类只做容器会话适配与生命周期转发。
 *
 * <p>鉴权：会话 attach 时由网关 runtime 的 {@code IUserContextExtractor} 从 attach
 * 消息体显式声明的 {@code token} 字段（映射为 {@code Authorization: Bearer}，浏览器
 * WS 不能自定义握手头）提取用户上下文，缺失即 fail-closed 拒绝。端点本身不额外鉴权。
 */
@Component
@ServerEndpoint(value = "/ws/devtools-gateway")
@ConditionalOnProperty(name = "nop.devtools.gateway.enabled", havingValue = "true")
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
                new SpringDevToolsSession(session));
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
    static class SpringDevToolsSession implements IWebSocketSession {
        private final Session session;

        SpringDevToolsSession(Session session) {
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

/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.quarkus.web.ws;

import io.nop.devtools.gateway.ws.DevToolsGatewayHandler;
import io.nop.devtools.gateway.ws.DevToolsGatewayRuntime;
import io.nop.graphql.core.ws.IWebSocketSession;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.websocket.CloseReason;
import jakarta.websocket.OnClose;
import jakarta.websocket.OnError;
import jakarta.websocket.OnMessage;
import jakarta.websocket.OnOpen;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.Session;
import jakarta.websocket.server.ServerEndpoint;

import java.io.IOException;

/**
 * Flux DevTools 网关 WS 端点（Quarkus 宿主，plan 2598 WI4）。
 *
 * <p>POJO 注解式端点（R2.1 plan 2715 live defect 修复）：原先 {@code extends Endpoint}
 * 的 programmatic 写法挂在 {@code @ServerEndpoint} 上，undertow 按 POJO 端点解析——无
 * {@code @OnMessage} 即静默丢弃所有入站消息（握手 101 正常、连接不关、attach 无回音）。
 * 改为 {@code @OnOpen/@OnMessage/@OnClose/@OnError} 注解驱动。
 *
 * <p>Quarkus 容器扫描态端点恒注册，因此开关门在 {@code onOpen} 内判定：runtime 单例为
 * null（{@code nop.devtools.gateway.enabled=false} 或初始化未执行）即按 NORMAL_CLOSURE
 * 关闭连接，不开放调试通道。业务全在 {@link DevToolsGatewayHandler}。
 */
@ApplicationScoped
@ServerEndpoint("/ws/devtools-gateway")
public class DevToolsGatewayWebSocketEndpoint {
    private static final String HANDLER_KEY = "nop-devtools.handler";

    @OnOpen
    public void onOpen(Session session, EndpointConfig config) {
        DevToolsGatewayRuntime runtime = DevToolsGatewayRuntime.instance();
        if (runtime == null) {
            closeQuietly(session, "devtools gateway not initialized");
            return;
        }
        DevToolsGatewayHandler handler = new DevToolsGatewayHandler(runtime,
                new QuarkusDevToolsSession(session));
        session.getUserProperties().put(HANDLER_KEY, handler);
    }

    /** POJO 模式消息入口：@ServerEndpoint 必须用 @OnMessage（extends Endpoint 的
     * programmatic 注册在 undertow 下被当 POJO 解析，无 @OnMessage 即静默丢弃消息——
     * R2.1 plan 2715 live defect）。 */
    @OnMessage
    public void onMessage(Session session, String message) {
        DevToolsGatewayHandler handler = handlerOf(session);
        if (handler != null)
            handler.onMessage(message);
    }

    @OnClose
    public void onClose(Session session, CloseReason closeReason) {
        DevToolsGatewayHandler handler = handlerOf(session);
        if (handler != null)
            handler.onClose();
    }

    @OnError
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
                // R2.1 plan 2715 live defect 修复： undertow 禁止在 IO 线程用 blocking
                // Basic remote（"Cannot use the basic remote from an IO thread"，此前所有
                // 出站回执都被静默吞掉）——改用 async remote，回调记失败。
                session.getAsyncRemote().sendText(message, result -> {
                    if (result.getException() != null)
                        org.slf4j.LoggerFactory.getLogger(QuarkusDevToolsSession.class)
                                .warn("nop.quarkus.web.ws.send-fail", result.getException());
                });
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

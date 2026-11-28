/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway;

import io.nop.api.core.auth.IActionAuthChecker;
import io.nop.devtools.gateway.auth.DevToolsPermissions;
import io.nop.devtools.gateway.intercept.ServiceBoundaryActionDecorator;
import io.nop.devtools.gateway.ws.DevToolsGatewayHandler;
import io.nop.devtools.gateway.ws.DevToolsGatewayRuntime;
import io.nop.devtools.gateway.ws.MockWsSession;
import io.nop.devtools.gateway.ws.TestUserContext;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 端到端验证（plan 2597 Phase 2 Exit，规则 #22/#23）：mock 前端 WS 客户端从 attach →
 * intercept.register → 经装饰器发起真实 IServiceAction.invoke（before 帧阻塞）→ 客户端
 * 经 WS handler 入站 resolve(continue / modify) → after 帧与最终返回值断言 →
 * correlate.span 事件 → correlate.spansQuery / intercept.auditQuery 入站查询全链。
 * 织入接线验证：装饰器 decorate 出的 action 被 invoke 时帧确实经 handler 出站/入站
 * （运行时调用连通，非仅类型系统存在）。
 */
class TestServiceBoundaryEndToEnd {
    private static final String SERVICE = "user/query";

    @Test
    @SuppressWarnings("unchecked")
    void decoratedActionFullChainViaWsHandler() throws Exception {
        DevToolsGatewayRuntime runtime = new DevToolsGatewayRuntime(
                headers -> new TestUserContext("u1"),
                new AllowChecker(Set.of(DevToolsPermissions.DEBUG, DevToolsPermissions.INTERCEPT_WRITE)),
                30_000L, 10, 2_000L);
        MockWsSession ws = new MockWsSession();
        DevToolsGatewayHandler handler = new DevToolsGatewayHandler(runtime, ws);

        // 1. attach（含 write 权限位——modify 决议需要）
        handler.onMessage("{\"id\":\"1\",\"method\":\"session.attach\",\"params\":{\"sessionId\":\"e2e-wi2\","
                + "\"permissions\":[\"devtools:debug\",\"devtools:intercept-write\"]}}");
        assertEquals("e2e-wi2", ((Map<String, Object>) lastResult(ws)).get("sessionId"));

        // 2. intercept.register（命中织入面）
        handler.onMessage("{\"id\":\"2\",\"method\":\"intercept.register\",\"params\":{"
                + "\"url\":\"" + SERVICE + "\",\"matcher\":{}}}");
        assertEquals(true, ((Map<String, Object>) lastResult(ws)).get("registered"));

        // 3. 装饰器包裹真实 action，另一线程发起调用（before 帧阻塞等待 resolve）
        io.nop.core.context.IServiceContext context = io.nop.devtools.gateway.ws.TestTraceServiceContext.of("trace-e2e");
        AtomicReference<Object> returned = new AtomicReference<>();
        ServiceBoundaryActionDecorator decorator = new ServiceBoundaryActionDecorator(
                runtime.serviceBoundary(), action -> SERVICE);
        Thread driver = new Thread(() -> returned.set(decorator
                .decorate((request, selection, ctx) -> new LinkedHashMap<>(Map.of("status", "draft")))
                .invoke(Map.of("q", 1), null, context)));
        driver.start();
        Thread.sleep(150);

        // 4. before 帧经 handler 出站，客户端 resolve(continue)——经真实入站路由
        assertEquals("intercept.frame", ws.lastFrame().get("event"));
        assertEquals("before:handler", ((Map<String, Object>) ws.lastFrame().get("payload")).get("phase"));
        String beforeEventId = payloadEventId(ws);
        handler.onMessage("{\"id\":\"r1\",\"method\":\"intercept.resolve\",\"params\":{\"eventId\":\""
                + beforeEventId + "\",\"action\":\"continue\"}}");
        assertEquals("continue", ((Map<String, Object>) lastResult(ws)).get("resolved"));

        // 5. after 帧 → resolve(modify)：patch 命中真实对象（B1 双载荷）
        Thread.sleep(150);
        assertEquals("after:handler", ((Map<String, Object>) ws.lastFrame().get("payload")).get("phase"));
        String afterEventId = payloadEventId(ws);
        handler.onMessage("{\"id\":\"r2\",\"method\":\"intercept.resolve\",\"params\":{\"eventId\":\""
                + afterEventId + "\",\"action\":\"modify\",\"patch\":[{\"op\":\"replace\","
                + "\"path\":\"/status\",\"value\":\"approved\"}]}}");
        driver.join(5_000);

        // 6. modify 生效：业务返回值被 patch（WI1 patch 单层 Map 顶层 key 语义）
        assertEquals("approved", ((Map<String, Object>) returned.get()).get("status"));
        // span 事件增量推送（interactionId=traceId）
        assertEquals("correlate.span", ws.lastFrame().get("event"));
        assertEquals("trace-e2e",
                ((Map<String, Object>) ws.lastFrame().get("payload")).get("interactionId"));
        // modify 决议入审计
        assertEquals(1, runtime.auditRing().size());

        // 7. correlate.spansQuery（入站查询路由，规则 #23）
        handler.onMessage("{\"id\":\"7\",\"method\":\"correlate.spansQuery\",\"params\":{"
                + "\"interactionId\":\"trace-e2e\"}}");
        Map<String, Object> spansResult = (Map<String, Object>) lastResult(ws);
        assertEquals(1, ((java.util.List<?>) spansResult.get("spans")).size());
        assertEquals(0, ((Number) spansResult.get("droppedSpanCount")).intValue());

        // 8. intercept.auditQuery（入站查询路由 + 权限 gating 面）
        handler.onMessage("{\"id\":\"8\",\"method\":\"intercept.auditQuery\",\"params\":{}}");
        Map<String, Object> auditResult = (Map<String, Object>) lastResult(ws);
        assertEquals(1, ((java.util.List<?>) auditResult.get("entries")).size());

        // 9. 未知 method 仍快速失败（协议面不被新增方法破坏）
        handler.onMessage("{\"id\":\"9\",\"method\":\"correlate.bogus\"}");
        assertEquals("nop.err.devtools.unknown-method", ((Map<String, Object>) lastError(ws)).get("code"));
    }

    /** 无 write 权限位的会话：modify 决议被 fail-closed 拒绝，帧超时放行（审计见 degraded）。 */
    @Test
    @SuppressWarnings("unchecked")
    void modifyWithoutWritePermissionTimesOutDegraded() throws Exception {
        DevToolsGatewayRuntime runtime = new DevToolsGatewayRuntime(
                headers -> new TestUserContext("u1"),
                new AllowChecker(Set.of(DevToolsPermissions.DEBUG)), // 无 INTERCEPT_WRITE
                30_000L, 10, 2_000L); // 帧保持 pending 至 resolve 到达，权限错误可判别
        MockWsSession ws = new MockWsSession();
        DevToolsGatewayHandler handler = new DevToolsGatewayHandler(runtime, ws);
        handler.onMessage("{\"id\":\"1\",\"method\":\"session.attach\",\"params\":{\"sessionId\":\"e2e-ro\","
                + "\"permissions\":[\"devtools:debug\"]}}");
        handler.onMessage("{\"id\":\"2\",\"method\":\"intercept.register\",\"params\":{"
                + "\"url\":\"" + SERVICE + "\",\"matcher\":{}}}");

        AtomicReference<Object> returned = new AtomicReference<>();
        ServiceBoundaryActionDecorator decorator = new ServiceBoundaryActionDecorator(
                runtime.serviceBoundary(), action -> SERVICE);
        Thread driver = new Thread(() -> returned.set(decorator
                .decorate((request, selection, ctx) -> Map.of("status", "draft"))
                .invoke(Map.of(), null, null)));
        driver.start();
        Thread.sleep(300); // 冷启动窗（BaseContext/反射模型首初始化）> 100ms 形态
        handler.onMessage("{\"id\":\"r1\",\"method\":\"intercept.resolve\",\"params\":{\"eventId\":\""
                + payloadEventId(ws) + "\",\"action\":\"continue\"}}");
        Thread.sleep(150);
        String afterEventId = payloadEventId(ws);
        // 无 write 权限 → resolve 抛权限错误（fail-closed），future 未完成 → 超时放行
        handler.onMessage("{\"id\":\"r2\",\"method\":\"intercept.resolve\",\"params\":{\"eventId\":\""
                + afterEventId + "\",\"action\":\"modify\",\"patch\":[{\"op\":\"replace\","
                + "\"path\":\"/status\",\"value\":\"hijacked\"}]}}");
        assertEquals("nop.err.devtools.permission-denied", ((Map<String, Object>) lastError(ws)).get("code"));
        driver.join(5_000);
        assertEquals("draft", ((Map<String, Object>) returned.get()).get("status")); // 原值放行
        assertNotNull(runtime.auditRing().snapshot().get("droppedAuditCount"));
    }

    private static String payloadEventId(MockWsSession ws) {
        return (String) ((Map<String, Object>) ws.lastFrame().get("payload")).get("eventId");
    }

    private static Object lastResult(MockWsSession ws) {
        return io.nop.core.lang.json.JsonTool.parseMap(ws.lastMessage()).get("result");
    }

    private static Object lastError(MockWsSession ws) {
        return io.nop.core.lang.json.JsonTool.parseMap(ws.lastMessage()).get("error");
    }

    private record AllowChecker(Set<String> allowed) implements IActionAuthChecker {
        @Override
        public boolean isPermitted(String permission, io.nop.api.core.auth.ISecurityContext context) {
            return allowed.contains(permission);
        }
    }
}

/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.IDataFetchingEnvironment;
import io.nop.graphql.core.ast.GraphQLFieldSelection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RecordingOperationInvoker} 采集语义（plan 2598 Phase 3）：零开销短路、
 * 无录制上下文透传、spanId 子序号、同步异常路径、防御性隔离（采集器故障业务仍成功）、
 * 多会话并发隔离。
 */
class TestRecordingOperationInvoker {
    private RecordingSessionManager manager = new RecordingSessionManager();

    @AfterEach
    void tearDown() {
        manager.shutdown();
    }

    private IDataFetchingEnvironment env(GraphQLStubs stubs) {
        GraphQLFieldSelection selection = new GraphQLFieldSelection();
        selection.setName("queryUser");
        return new IDataFetchingEnvironment() {
            @Override
            public String getOperationName() {
                return "queryUser";
            }

            @Override
            public Object getRoot() {
                return null;
            }

            @Override
            public Object getSource() {
                return null;
            }

            @Override
            public Object getOpRequest() {
                return null;
            }

            @Override
            public IDataFetchingEnvironment copy() {
                return this;
            }

            @Override
            public GraphQLFieldSelection getSelection() {
                return selection;
            }

            @Override
            public io.nop.api.core.beans.FieldSelectionBean getSelectionBean() {
                return null;
            }

            @Override
            public IGraphQLExecutionContext getGraphQLExecutionContext() {
                return stubs.gqlContext;
            }

            @Override
            public boolean isAsync() {
                return false;
            }
        };
    }

    @Test
    void zeroOverheadShortCircuitWhenNoActiveSession() {
        RecordingOperationInvoker invoker = new RecordingOperationInvoker(manager);
        CompletionStage<String> ret = invoker.invokeAsync(
                r -> CompletableFuture.completedFuture("ok"), new Object());
        assertEquals("ok", ret.toCompletableFuture().join());
    }

    @Test
    void recordsOperationFramesAndPropagatesBusinessResult() {
        GraphQLStubs stubs = new GraphQLStubs();
        LiveRecordingSession session = manager.create("gw-1", "u1");
        stubs.installRecording(session);

        RecordingOperationInvoker invoker = new RecordingOperationInvoker(manager);
        CompletionStage<String> ret = invoker.invokeAsync(
                (Function<Object, CompletionStage<String>>) r -> CompletableFuture.completedFuture("biz-ok"),
                env(stubs));

        assertEquals("biz-ok", ret.toCompletableFuture().join());
        Map<String, Object> start = session.entriesSnapshot().get(0);
        assertEquals("operation-start", start.get("kind"));
        assertEquals("queryUser", start.get("operation"));
        assertNotNull(start.get("spanId"));
        Map<String, Object> end = session.entriesSnapshot().get(1);
        assertEquals("operation-end", end.get("kind"));
        assertEquals(start.get("spanId"), end.get("spanId"));
    }

    @Test
    void synchronousBusinessExceptionStillRecordsEndFrame() {
        GraphQLStubs stubs = new GraphQLStubs();
        LiveRecordingSession session = manager.create("gw-1", "u1");
        stubs.installRecording(session);

        RecordingOperationInvoker invoker = new RecordingOperationInvoker(manager);
        try {
            invoker.invokeAsync(r -> {
                throw new IllegalStateException("biz-fail");
            }, env(stubs)).toCompletableFuture().join();
        } catch (Exception e) {
            // 业务异常按原样抛出
        }

        boolean hasEnd = false;
        for (Map<String, Object> entry : session.entriesSnapshot()) {
            if ("operation-end".equals(entry.get("kind")))
                hasEnd = true;
        }
        assertTrue(hasEnd);
    }

    @Test
    void recorderFailureDoesNotBreakBusiness() {
        GraphQLStubs stubs = new GraphQLStubs();
        LiveRecordingSession session = manager.create("gw-1", "u1");
        stubs.installRecording(session);
        // 封存后 append 抛状态机异常——采集点必须隔离，业务结果不受影响
        manager.stop(session.recordingSessionId());

        RecordingOperationInvoker invoker = new RecordingOperationInvoker(manager);
        CompletionStage<String> ret = invoker.invokeAsync(
                r -> CompletableFuture.completedFuture("biz-ok"), env(stubs));
        assertEquals("biz-ok", ret.toCompletableFuture().join());
    }

    @Test
    void noRecordingContextPassesThrough() {
        GraphQLStubs stubs = new GraphQLStubs();
        manager.create("gw-1", "u1");
        RecordingOperationInvoker invoker = new RecordingOperationInvoker(manager);
        CompletionStage<String> ret = invoker.invokeAsync(
                r -> CompletableFuture.completedFuture("passthrough"), env(stubs));
        assertEquals("passthrough", ret.toCompletableFuture().join());
    }

    // ==== plan 2603 Phase 2：graphql 操作边界 before 帧（只读裁决）====

    private static final java.util.Set<String> ALL_PERMS = java.util.Set.of(
            io.nop.devtools.gateway.auth.DevToolsPermissions.DEBUG,
            io.nop.devtools.gateway.auth.DevToolsPermissions.INTERCEPT_WRITE);

    private record AllowChecker(java.util.Set<String> allowed)
            implements io.nop.api.core.auth.IActionAuthChecker {
        @Override
        public boolean isPermitted(String permission, io.nop.api.core.auth.ISecurityContext context) {
            return allowed.contains(permission);
        }
    }

    private static final class WsStub implements io.nop.graphql.core.ws.IWebSocketSession {
        final java.util.List<String> outbound = new java.util.concurrent.CopyOnWriteArrayList<>();

        @Override
        public void sendMessage(String message) {
            outbound.add(message);
        }

        @Override
        public void close(short statusCode, String reason) {
            // no-op
        }

        @Override
        public boolean isClosed() {
            return false;
        }
    }

    private static io.nop.api.core.auth.IUserContext userCtx() {
        return (io.nop.api.core.auth.IUserContext) java.lang.reflect.Proxy.newProxyInstance(
                TestRecordingOperationInvoker.class.getClassLoader(),
                new Class<?>[]{io.nop.api.core.auth.IUserContext.class},
                (p, method, args) -> method.getName().equals("getUserId") ? "u1"
                        : method.getReturnType() == boolean.class ? false : null);
    }

    @Test
    void beforeFrameDeliveredOnRegisteredOperationAndContinueRecorded() throws Exception {
        io.nop.devtools.gateway.ws.DevToolsGatewayRuntime previous =
                io.nop.devtools.gateway.ws.DevToolsGatewayRuntime.instance();
        io.nop.devtools.gateway.ws.DevToolsGatewayRuntime runtime =
                new io.nop.devtools.gateway.ws.DevToolsGatewayRuntime(h -> userCtx(),
                        new AllowChecker(ALL_PERMS), 60_000L, 256, 5_000L);
        io.nop.devtools.gateway.ws.DevToolsGatewayRuntime.installSingleton(runtime);
        try {
            WsStub ws = new WsStub();
            runtime.createSession("gw-1", ALL_PERMS, userCtx(), ws);
            runtime.interceptRegistry().register("graphql", java.util.Map.of());

            GraphQLStubs stubs = new GraphQLStubs();
            LiveRecordingSession session = manager.create("gw-1", "u1");
            stubs.installRecording(session, "it-op", "req-op");
            stubs.installParsedRequest("queryUser");

            Thread driver = new Thread(() -> {
                RecordingOperationInvoker invoker = new RecordingOperationInvoker(manager);
                Object ret = invoker.invokeAsync(
                        r -> CompletableFuture.completedFuture("biz-ok"), env(stubs));
                assertEquals("biz-ok", ((CompletionStage<?>) ret).toCompletableFuture().join());
            });
            driver.start();

            long deadline = System.currentTimeMillis() + 10_000;
            while (ws.outbound.size() < 1 && System.currentTimeMillis() < deadline)
                Thread.sleep(5);
            org.junit.jupiter.api.Assertions.assertEquals(1, ws.outbound.size(),
                    "注册命中应下发 before 帧");

            runtime.interceptEngine().resolve(runtime.sessionManager().require("gw-1"),
                    "req-op:before:handler", "continue", null, null);
            driver.join(5_000);

            boolean marked = false;
            for (Map<String, Object> entry : session.entriesSnapshot()) {
                if ("operation-start".equals(entry.get("kind")))
                    marked = Boolean.TRUE.equals(entry.get("intercepted"));
            }
            org.junit.jupiter.api.Assertions.assertTrue(marked, "before 帧裁决完成后 operation-start 应标 intercepted");
        } finally {
            io.nop.devtools.gateway.ws.DevToolsGatewayRuntime.installSingleton(previous);
            manager.shutdown();
        }
    }
}

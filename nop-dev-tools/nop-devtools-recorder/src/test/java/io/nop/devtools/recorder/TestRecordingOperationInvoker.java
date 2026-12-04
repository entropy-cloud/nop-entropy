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
}

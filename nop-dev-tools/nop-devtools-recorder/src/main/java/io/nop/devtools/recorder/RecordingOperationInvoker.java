/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.commons.functional.IAsyncFunctionInvoker;
import io.nop.graphql.core.IDataFetchingEnvironment;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

import static io.nop.devtools.recorder.RecordingConstants.ATTR_RECORDING_CONTEXT;

/**
 * GraphQL 语义操作帧采集器（plan 2598 Phase 3）。经 biz-defaults.beans.xml 的
 * {@code nopGraphQLOperationInvoker} 链表以 {@code ioc:optional} 可选槽位织入
 * （RecordingContext 此前已由 {@link RecordingHttpServerFilter} 写入 IContext 属性槽）。
 *
 * <p>防御性隔离：采集点任何故障只静默丢弃，不改变业务调用结果。
 * 与 InterceptFrameEngine 的协同限定为读取约定上下文标记位——本类不织入拦截调用点。
 */
public class RecordingOperationInvoker implements IAsyncFunctionInvoker {
    private final RecordingSessionManager sessionManager;

    public RecordingOperationInvoker(RecordingSessionManager sessionManager) {
        this.sessionManager = sessionManager;
    }

    @Override
    public <R, T> CompletionStage<T> invokeAsync(Function<R, CompletionStage<T>> task, R request) {
        if (sessionManager == null || sessionManager.activeSessionCount() == 0)
            return task.apply(request);

        if (!(request instanceof IDataFetchingEnvironment))
            return task.apply(request);

        IDataFetchingEnvironment env = (IDataFetchingEnvironment) request;
        RecordingContext recording = resolve(env);
        if (recording == null)
            return task.apply(request);

        String spanId = null;
        try {
            spanId = recording.recordingSessionId() + "-" + recording.nextChildSeq();
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("kind", "operation-start");
            entry.put("recordingSessionId", recording.recordingSessionId());
            entry.put("spanId", spanId);
            entry.put("operation", env.getSelection() == null ? null : env.getSelection().getName());
            entry.put("parent", env.getObjName());
            recording.append(entry);
        } catch (Throwable e) {
            // 防御性隔离
        }

        final String finalSpanId = spanId;
        CompletionStage<T> future;
        try {
            future = task.apply(request);
        } catch (Throwable e) {
            recordEnd(recording, finalSpanId, e);
            throw e;
        }
        return future.whenComplete((r, e) -> recordEnd(recording, finalSpanId, e));
    }

    private void recordEnd(RecordingContext recording, String spanId, Throwable error) {
        if (spanId == null)
            return;
        try {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("kind", "operation-end");
            entry.put("recordingSessionId", recording.recordingSessionId());
            entry.put("spanId", spanId);
            entry.put("error", error == null ? null : error.toString());
            recording.append(entry);
        } catch (Throwable e) {
            // 防御性隔离
        }
    }

    private RecordingContext resolve(IDataFetchingEnvironment env) {
        try {
            io.nop.api.core.context.IContext ctx = env.getGraphQLExecutionContext().getServiceContext().getContext();
            if (ctx == null)
                return null;
            Object value = ctx.getAttribute(ATTR_RECORDING_CONTEXT);
            return value instanceof RecordingContext ? (RecordingContext) value : null;
        } catch (Throwable e) {
            return null;
        }
    }
}

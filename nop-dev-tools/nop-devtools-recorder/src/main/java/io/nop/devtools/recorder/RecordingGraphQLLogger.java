/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.context.IContext;
import io.nop.api.core.json.JSON;
import io.nop.devtools.gateway.intercept.InterceptFrameEngine;
import io.nop.graphql.core.GraphQLConstants;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.IGraphQLLogger;
import io.nop.graphql.core.ast.GraphQLDocument;
import io.nop.graphql.core.ParsedGraphQLRequest;

import java.util.LinkedHashMap;
import java.util.Map;

import static io.nop.devtools.recorder.RecordingConstants.ATTR_RECORDING_CONTEXT;
import static io.nop.devtools.recorder.RecordingConstants.HEADER_NOP_SERVER_SEQ;

/**
 * GraphQL 完成语采集器（plan 2598 Phase 3）：从 {@code context.getServiceContext().getContext()}
 * 读取录制属性槽，按入口分别经 {@code IServiceContext.setResponseHeader} 或
 * {@code ApiResponse.setHeader} 写回完成序 {@code nop-server-seq}，并归档外层
 * {@code ApiResponse} / {@code GraphQLResponseBean}。
 *
 * <p><b>装配状态（deferred，诚实标注）</b>：本类当前<b>未注册为 IoC bean</b>。
 * 现网 {@code GraphQLWebService} 仅做单 Bean 查找 {@code tryGetBeanByType(IGraphQLLogger.class)}
 * （nop-graphql-core web/GraphQLWebService.java:64-66），且 nop-ioc 对同类型双 Bean
 * 无 primary 时抛 {@code ERR_IOC_MULTIPLE_BEAN_WITH_TYPE}——直接注册会与
 * nop-auth-service 的 GraphQLAuditLogger 冲突甚至破坏容器启动。多播改造属 plan 2598
 * Phase 1 未勾选项（GraphQLWebService 多 IGraphQLLogger 扇出），待 Phase 1 落地后
 * 再接线装配。类与单测先就绪（见 TestRecordingGraphQLLogger）。
 *
 * <p>防御性隔离：采集点任何故障只静默丢弃，不影响响应。
 */
public class RecordingGraphQLLogger implements IGraphQLLogger {
    private final RecordingSessionManager sessionManager;

    public RecordingGraphQLLogger(RecordingSessionManager sessionManager) {
        this.sessionManager = sessionManager;
    }

    @Override
    public void onRpcExecute(IGraphQLExecutionContext context, long beginTime,
                             ApiResponse<?> response, Throwable exception) {
        if (sessionManager == null || sessionManager.activeSessionCount() == 0)
            return;

        RecordingContext recording = resolve(context);
        if (recording == null)
            return;

        try {
            long serverSeq = recording.session().nextServerSeq();
            if (response != null)
                response.setHeader(HEADER_NOP_SERVER_SEQ, serverSeq);

            String errorMessage = exception == null ? null : exception.getMessage();

            // FT1.1 Phase 2：服务边界 after 帧拦截裁决（注册命中时同步等待 resolve；
            // 裁决在条目 append 前完成，intercepted 标记随本条目落账）
            String service = attrOrNull(context, GraphQLConstants.ATTR_RPC_SERVICE_NAME);
            String serviceMethod = attrOrNull(context, GraphQLConstants.ATTR_RPC_SERVICE_METHOD);
            String requestId = recording.requestId() != null ? recording.requestId()
                    : String.valueOf(serverSeq);
            Map<String, Object> afterPayload = RecordingServiceBoundaryCollector.afterPayloadSnapshot(
                    response == null ? null : response.getStatus(),
                    response == null ? null : response.getCode(),
                    response == null ? null : response.getData());
            InterceptFrameEngine.Outcome outcome = RecordingServiceBoundaryCollector.interceptBoundary(
                    recording, "after:handler", service, afterPayload, beginTime > 0
                            ? System.currentTimeMillis() - beginTime : null, requestId);

            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("kind", "rpc-result");
            entry.put("recordingSessionId", recording.recordingSessionId());
            entry.put("serverSeq", serverSeq);
            entry.put("beginTime", beginTime);
            entry.put("status", response == null ? null : response.getStatus());
            entry.put("code", response == null ? null : response.getCode());
            entry.put("errorMessage", errorMessage);
            if (outcome != null)
                entry.put("intercepted", true);
            putIfNotNull(entry, "interactionId", recording.interactionId());
            appendPayloads(entry, context, null, response);
            // FT2.1（plan 2604）：代理请求载荷捕获（脱敏后入条目；缺失/失败不中断条目）
            appendRpcRequestBody(entry, context);
            recording.append(entry);

            RecordingServiceBoundaryCollector.recordInterceptApplied(recording, service, outcome, requestId,
                    afterPayload);

            // FT1.1：服务边界 span 归集（service/method 取 plan 2598 写入的 ctx 属性）
            RecordingServiceBoundaryCollector.recordSpan(recording, service, serviceMethod, beginTime,
                    errorMessage, serverSeq, String.valueOf(serverSeq));
        } catch (Throwable e) {
            // 防御性隔离
        }
    }

    @Override
    public void onGraphQLExecute(IGraphQLExecutionContext context, long beginTime,
                                 io.nop.api.core.beans.graphql.GraphQLResponseBean response, Throwable exception) {
        if (sessionManager == null || sessionManager.activeSessionCount() == 0)
            return;

        RecordingContext recording = resolve(context);
        if (recording == null)
            return;

        try {
            long serverSeq = recording.session().nextServerSeq();
            IContext ctx = context.getServiceContext().getContext();
            if (ctx != null)
                context.getServiceContext().setResponseHeader(HEADER_NOP_SERVER_SEQ, serverSeq);

            String errorMessage = exception == null ? null : exception.getMessage();

            // FT1.1 Phase 2：graphql 操作边界 after 帧拦截裁决
            String operationName = resolveOperationName(context);
            String requestId = recording.requestId() != null ? recording.requestId()
                    : String.valueOf(serverSeq);
            Map<String, Object> afterPayload = RecordingServiceBoundaryCollector.afterPayloadSnapshot(
                    response == null ? null : response.getStatus(),
                    null,
                    response == null ? null : response.getData());
            InterceptFrameEngine.Outcome outcome = RecordingServiceBoundaryCollector.interceptBoundary(
                    recording, "after:handler", "graphql", afterPayload, beginTime > 0
                            ? System.currentTimeMillis() - beginTime : null, requestId);

            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("kind", "graphql-result");
            entry.put("recordingSessionId", recording.recordingSessionId());
            entry.put("serverSeq", serverSeq);
            entry.put("beginTime", beginTime);
            entry.put("status", response == null ? null : response.getStatus());
            entry.put("errorCount", response == null || response.getErrors() == null ? 0 : response.getErrors().size());
            entry.put("errorMessage", errorMessage);
            if (outcome != null)
                entry.put("intercepted", true);
            putIfNotNull(entry, "interactionId", recording.interactionId());
            appendPayloads(entry, context, response, null);
            recording.append(entry);

            RecordingServiceBoundaryCollector.recordInterceptApplied(recording, "graphql", outcome, requestId,
                    afterPayload);

            // FT1.1：graphql 操作级 span 归集
            RecordingServiceBoundaryCollector.recordSpan(recording, "graphql", operationName, beginTime,
                    errorMessage, serverSeq, String.valueOf(serverSeq));
        } catch (Throwable e) {
            // 防御性隔离
        }
    }

    /**
     * FT2.1（plan 2604）：runProxy 把原始 ApiRequest 写入 ctx 属性槽（ATTR_RPC_REQUEST），
     * 此处脱敏后取 data 载荷入条目 {@code requestBody}（Map 面直接入，供装配器合并为
     * rpc-proxy 步骤的 request.data）。属性缺失（旧引擎/非代理入口）时零动作——
     * 导出期装配器已对无载荷步骤统一登记 {@code request-body-not-captured}，不重复登记。
     */
    private static void appendRpcRequestBody(Map<String, Object> entry, IGraphQLExecutionContext context) {
        try {
            IContext ctx = context.getServiceContext().getContext();
            if (ctx == null)
                return;
            Object request = ctx.getAttribute(GraphQLConstants.ATTR_RPC_REQUEST);
            if (!(request instanceof io.nop.api.core.beans.ApiRequest<?> apiRequest))
                return;
            Object data = apiRequest.getData();
            if (data == null)
                return;
            Object masked = RecordingPayloadMask.mask(data);
            if (masked instanceof Map)
                entry.put("requestBody", masked);
        } catch (Throwable e) {
            // 防御性隔离：载荷捕获失败不影响条目本身
        }
    }

    private static void putIfNotNull(Map<String, Object> entry, String key, Object value) {
        if (value != null)
            entry.put(key, value);
    }

    private static String attrOrNull(IGraphQLExecutionContext context, String attrName) {
        try {
            IContext ctx = context.getServiceContext().getContext();
            if (ctx == null)
                return null;
            Object value = ctx.getAttribute(attrName);
            return value == null ? null : String.valueOf(value);
        } catch (Throwable e) {
            return null;
        }
    }

    private static String resolveOperationName(IGraphQLExecutionContext context) {
        try {
            ParsedGraphQLRequest request = context.getRequest();
            if (request != null && request.getOperationId() != null)
                return request.getOperationId();
        } catch (Throwable e) {
            // 防御性隔离
        }
        return null;
    }

    /**
     * plan 2598 Phase 1 载荷捕获：graphql 入口经 ParsedGraphQLRequest 拿到
     * 查询文本（document.toSource()）与 variables；rpc/graphql 双入口归档响应体
     * （JSON 序列化，供 Phase 4 装配器生成 steps/*.request|response）。
     * 任何失败只降级为缺失载荷，不影响条目本身。
     */
    private void appendPayloads(Map<String, Object> entry, IGraphQLExecutionContext context,
                                io.nop.api.core.beans.graphql.GraphQLResponseBean gqlResponse,
                                ApiResponse<?> rpcResponse) {
        try {
            if (context != null) {
                ParsedGraphQLRequest request = context.getRequest();
                if (request != null) {
                    GraphQLDocument doc = request.getDocument();
                    if (doc != null) {
                        String source = doc.toSource();
                        if (source != null && !source.isEmpty())
                            entry.put("requestQuery", source);
                    }
                    if (request.getVariables() != null && !request.getVariables().isEmpty())
                        entry.put("requestVariables", request.getVariables());
                }
            }
            if (gqlResponse != null) {
                String body = JSON.stringify(gqlResponse);
                if (body != null)
                    entry.put("responseBody", body);
            } else if (rpcResponse != null) {
                String body = JSON.stringify(rpcResponse);
                if (body != null)
                    entry.put("responseBody", body);
            }
        } catch (Throwable e) {
            // 防御性隔离：载荷捕获失败只降级
        }
    }

    private RecordingContext resolve(IGraphQLExecutionContext context) {
        try {
            IContext ctx = context.getServiceContext().getContext();
            if (ctx == null)
                return null;
            Object value = ctx.getAttribute(ATTR_RECORDING_CONTEXT);
            return value instanceof RecordingContext ? (RecordingContext) value : null;
        } catch (Throwable e) {
            return null;
        }
    }
}

/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.context.BaseContext;
import io.nop.api.core.context.IContext;
import io.nop.graphql.core.GraphQLConstants;
import io.nop.graphql.core.ParsedGraphQLRequest;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.ast.GraphQLDocument;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;

import static io.nop.devtools.recorder.RecordingConstants.ATTR_RECORDING_CONTEXT;
import static io.nop.devtools.recorder.RecordingConstants.HEADER_NOP_SERVER_SEQ;

/**
 * GraphQL 采集器测试公共桩：以 {@link Proxy} 构造最小 IGraphQLExecutionContext /
 * IServiceContext 链，读取/回写均落在内存 Map 中。
 */
class GraphQLStubs {
    final BaseContext context = new BaseContext();
    final Map<String, Object> responseHeaders = new LinkedHashMap<>();
    /** 可选：parsed request（graphql 入口 operation 语义桩）。 */
    ParsedGraphQLRequest parsedRequest;
    final IGraphQLExecutionContext gqlContext;

    GraphQLStubs() {
        Object serviceContext = Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{io.nop.core.context.IServiceContext.class},
                (p, method, args) -> {
                    switch (method.getName()) {
                        case "getContext":
                            return context;
                        case "setResponseHeaders":
                            responseHeaders.putAll((Map<String, Object>) args[0]);
                            return null;
                        case "setResponseHeader":
                            responseHeaders.put((String) args[0], args[1]);
                            return null;
                        case "getResponseHeaders":
                            return responseHeaders;
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });
        gqlContext = (IGraphQLExecutionContext) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IGraphQLExecutionContext.class},
                (p, method, args) -> {
                    if (method.getName().equals("getServiceContext"))
                        return serviceContext;
                    if (method.getName().equals("getRequest"))
                        return parsedRequest;
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    void installRecording(LiveRecordingSession session) {
        installRecording(session, null, null);
    }

    /** FT1.1：带因果键的录制上下文桩。 */
    void installRecording(LiveRecordingSession session, String interactionId, String requestId) {
        context.setAttribute(ATTR_RECORDING_CONTEXT, new RecordingContext(session, interactionId, requestId));
    }

    /** FT1.1：rpc 入口 service/method 元数据属性（plan 2598 ctx 属性键）。 */
    void installRpcMetadata(String serviceName, String serviceMethod) {
        context.setAttribute(GraphQLConstants.ATTR_RPC_SERVICE_NAME, serviceName);
        context.setAttribute(GraphQLConstants.ATTR_RPC_SERVICE_METHOD, serviceMethod);
    }

    /** FT2.1（plan 2604）：rpc 入口原始 ApiRequest 属性桩（runProxy 观测面同款）。 */
    void installRpcRequest(io.nop.api.core.beans.ApiRequest<?> request) {
        context.setAttribute(GraphQLConstants.ATTR_RPC_REQUEST, request);
    }

    void installParsedRequest(String operationId) {
        parsedRequest = new ParsedGraphQLRequest();
        parsedRequest.setDocument(new GraphQLDocument());
        parsedRequest.setOperationId(operationId);
    }

    Object serverSeqHeader() {
        return responseHeaders.get(HEADER_NOP_SERVER_SEQ);
    }

    static IContext detachContext(BaseContext ctx) {
        ctx.setAttribute(ATTR_RECORDING_CONTEXT, null);
        return ctx;
    }
}

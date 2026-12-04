/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.context.BaseContext;
import io.nop.api.core.context.IContext;
import io.nop.graphql.core.IGraphQLExecutionContext;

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
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    void installRecording(LiveRecordingSession session) {
        context.setAttribute(ATTR_RECORDING_CONTEXT, new RecordingContext(session));
    }

    Object serverSeqHeader() {
        return responseHeaders.get(HEADER_NOP_SERVER_SEQ);
    }

    static IContext detachContext(BaseContext ctx) {
        ctx.setAttribute(ATTR_RECORDING_CONTEXT, null);
        return ctx;
    }
}

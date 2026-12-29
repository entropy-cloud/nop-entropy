/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.graphql.core.web;

import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.beans.WebContentBean;
import io.nop.api.core.beans.graphql.GraphQLRequestBean;
import io.nop.api.core.beans.graphql.GraphQLResponseBean;
import io.nop.api.core.context.ContextProvider;
import io.nop.api.core.context.IContext;
import io.nop.api.core.ioc.BeanContainer;
import io.nop.api.core.ioc.IBeanContainer;
import io.nop.api.core.trace.NoopTraceFacade;
import io.nop.api.core.trace.TraceFacadeProvider;
import io.nop.api.core.trace.TraceScope;
import io.nop.auth.api.mfa.IOperationMfaChecker;
import io.nop.core.context.IServiceContext;
import io.nop.core.lang.eval.IEvalScope;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.IGraphQLLogger;
import io.nop.graphql.core.ast.GraphQLOperation;
import io.nop.graphql.core.engine.IGraphQLEngine;
import io.nop.graphql.core.engine.ICancelTokenManger;
import org.dataloader.DataLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2646 T-1：GraphQL 请求边界 span 的「开启线程 ≠ 关闭线程」缺陷复现。
 * 断言层与调用面同层（{@link GraphQLWebService#runGraphQL}）：异步在另一线程完成后，
 * 请求线程 trace 状态必须恢复到进入前状态（Noop 门面 ThreadLocal 语义）。
 */
public class TestGraphQLWebServiceTraceScope extends GraphQLWebService {

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();

    @Override
    protected Map<String, String> getParams() {
        return Collections.emptyMap();
    }

    @Override
    protected Map<String, Object> getHeaders() {
        return new HashMap<>();
    }

    static volatile Throwable syncException;

    @Override
    protected void logGraphQLResult(long beginTime, GraphQLResponseBean result, Throwable exception,
                                    IGraphQLExecutionContext context) {
        if (exception != null)
            syncException = exception;
        // no-op：测试只关注 trace scope 线程语义
    }

    @AfterEach
    void resetProviders() {
        syncException = null;
        TraceFacadeProvider.registerInstance(null);
        BeanContainer.registerInstance(null);
        StubEngine.PENDING.set(null); // 静态共享 state，防跨测试泄漏
    }

    /**
     * runRest 是独立于 runGraphQL 的真实 /r 入口，必须有 operation span 且属性能定位 operation。
     */
    @Test
    public void testRunRestCreatesOperationSpan() throws Exception {
        RecordingTraceFacade recording = new RecordingTraceFacade();
        TraceFacadeProvider.registerInstance(null);
        TraceFacadeProvider.registerInstance(recording);
        BeanContainer.registerInstance(new StubContainer());

        String ret = runRest(io.nop.graphql.core.ast.GraphQLOperationType.mutation, "MyObject__save",
                () -> new io.nop.api.core.beans.ApiRequest<>(),
                (res, ctx) -> "ok").toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals("ok", ret);
        int index = recording.names.indexOf("graphql.operation");
        assertTrue(index >= 0, "runRest must create graphql.operation span: " + recording.names);
        assertEquals("MyObject__save", recording.attributes.get(index).get("operationName"));
    }

    static final class RecordingTraceFacade implements io.nop.api.core.trace.TraceFacade {
        final List<String> names = new ArrayList<>();
        final List<Map<String, Object>> attributes = new ArrayList<>();
        private final io.nop.api.core.trace.TraceFacade delegate =
                io.nop.api.core.trace.NoopTraceFacade.INSTANCE;

        @Override
        public TraceScope startSpan(String name, Map<String, Object> attrs) {
            names.add(name);
            attributes.add(attrs == null ? Collections.emptyMap() : new HashMap<>(attrs));
            return delegate.startSpan(name, attrs);
        }

        @Override
        public String currentTraceId() {
            return delegate.currentTraceId();
        }
    }

    /**
     * 红测试（修复前失败）：runGraphQL 返回的 future 在另一线程完成后，
     * 请求线程的 ThreadLocal trace 状态必须恢复到进入前（null）。
     */
    @Test
    public void testAsyncCompletionOnOtherThreadRestoresCallerTraceState() throws Exception {
        TraceFacadeProvider.registerInstance(null); // no-op 门面（ThreadLocal 语义可断言）
        io.nop.api.core.json.JSON.registerProvider(io.nop.core.lang.json.JsonTool.instance());
        BeanContainer.registerInstance(new StubContainer());

        assertNull(NoopTraceFacade.peekTraceId(), "precondition: caller thread clean");

        // 先 attach 后完成：engine 返回未完成 future，runGraphQL 返回（链已挂）后再由
        // worker 线程完成——保证 whenComplete 回调跑在非请求线程
        CompletableFuture<GraphQLResponseBean> upstream = new CompletableFuture<>();
        StubEngine.PENDING.set(upstream);
        CompletableFuture<Object> future = runGraphQL("{\"query\":\"{ hi }\"}",
                (GraphQLResponseBean res, IGraphQLExecutionContext ctx) -> res.getData()).toCompletableFuture();
        WORKER.execute(() -> upstream.complete(stubResponse()));
        // 必须走 thenApply 正常路径（数据来自 upstream）——若走同步异常路径则 span 已在请求线程 close，测试失真
        if (syncException != null)
            throw new IllegalStateException("sync-exception path taken", syncException);
        assertEquals(stubResponse().getData(), future.get(10, TimeUnit.SECONDS));
        WORKER.shutdown();
        org.junit.jupiter.api.Assertions.assertTrue(WORKER.awaitTermination(10, TimeUnit.SECONDS));

        assertNull(NoopTraceFacade.peekTraceId(),
                "caller thread trace state must be restored after async completion; residue traceId="
                        + NoopTraceFacade.peekTraceId());
    }

    private static GraphQLResponseBean stubResponse() {
        GraphQLResponseBean res = new GraphQLResponseBean();
        res.setData(Collections.singletonMap("hi", "ok"));
        return res;
    }

    /**
     * F-nop-code-cli-biz-graphql-03（红测试语义）：执行异常路径——exceptionally 已把异常
     * 恢复为正常返回值，span 的 recordError 必须在 exceptionally 内完成（whenComplete
     * 收到的 e 为 null），否则执行失败的 span 呈现为成功。
     */
    @Test
    public void testExecutionFailureRecordsErrorOnSpan() throws Exception {
        RecordingFacade facade = new RecordingFacade();
        TraceFacadeProvider.registerInstance(facade);
        io.nop.api.core.json.JSON.registerProvider(io.nop.core.lang.json.JsonTool.instance());
        BeanContainer.registerInstance(new StubContainer());

        CompletableFuture<GraphQLResponseBean> upstream = new CompletableFuture<>();
        StubEngine.PENDING.set(upstream);
        CompletableFuture<Object> future = runGraphQL("{\"query\":\"{ hi }\"}",
                (GraphQLResponseBean res, IGraphQLExecutionContext ctx) -> res.getData()).toCompletableFuture();
        java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
        IllegalStateException failure = new IllegalStateException("exec-fail");
        worker.execute(() -> upstream.completeExceptionally(failure));
        future.get(10, TimeUnit.SECONDS); // exceptionally 恢复 → future 正常完成

        assertEquals(1, facade.errors.size(), "执行失败必须在 exceptionally 路径标注 span");
        Throwable recorded = facade.errors.get(0);
        assertTrue(recorded == failure || recorded.getCause() == failure,
                "recordError 必须收到执行异常（允许 CompletionException 包装），got: " + recorded);
        assertTrue(facade.closed, "span 必须 end");
        worker.shutdown();
        assertTrue(worker.awaitTermination(10, TimeUnit.SECONDS));
    }

    /**
     * F-nop-code-cli-biz-graphql-03：业务错误路径（res.errorCode 非空，不进 exceptionally）
     * 同样必须 recordError。
     */
    @Test
    public void testBusinessErrorPathRecordsErrorOnSpan() throws Exception {
        RecordingFacade facade = new RecordingFacade();
        TraceFacadeProvider.registerInstance(facade);
        io.nop.api.core.json.JSON.registerProvider(io.nop.core.lang.json.JsonTool.instance());
        BeanContainer.registerInstance(new StubContainer());

        GraphQLResponseBean errRes = new GraphQLResponseBean();
        errRes.setData(Collections.singletonMap("hi", "ok"));
        errRes.setErrorCode("nop.err.test.biz");

        CompletableFuture<GraphQLResponseBean> upstream = new CompletableFuture<>();
        StubEngine.PENDING.set(upstream);
        CompletableFuture<Object> future = runGraphQL("{\"query\":\"{ hi }\"}",
                (GraphQLResponseBean res, IGraphQLExecutionContext ctx) -> res.getData()).toCompletableFuture();
        java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
        worker.execute(() -> upstream.complete(errRes));
        assertEquals(errRes.getData(), future.get(10, TimeUnit.SECONDS));

        assertEquals(1, facade.errors.size(), "业务错误（errorCode 非空）必须标注 span");
        assertTrue(facade.errors.get(0).getMessage().contains("nop.err.test.biz"));
        assertTrue(facade.closed);
        worker.shutdown();
        assertTrue(worker.awaitTermination(10, TimeUnit.SECONDS));
    }

    /**
     * F-nop-code-cli-biz-graphql-04（红测试语义）：解析期失败（context 为 null）时
     * IGraphQLLogger 仍必须被下发（行为回退回归）。
     */
    @Test
    public void testNullContextStillDispatchedToLoggers() {
        RecordingLogger logger = new RecordingLogger();
        BeanContainer.registerInstance(new StubContainer() {
            @Override
            public <T> Map<String, T> getBeansOfType(Class<T> clazz) {
                if (clazz == IGraphQLLogger.class)
                    return Collections.singletonMap("capture", (T) logger);
                return super.getBeansOfType(clazz);
            }
        });

        IllegalStateException failure = new IllegalStateException("parse-fail");
        super.logGraphQLResult(0L, null, failure, null);

        assertTrue(logger.graphqlCalled, "null context 不得吞掉审计日志下发");
        assertEquals(failure, logger.lastException);
        assertNull(logger.lastContext);
    }

    // ==================== stubs ====================

    /** 记录 recordError/close 调用的门面（span 标注路径断言用）。 */
    static final class RecordingFacade implements io.nop.api.core.trace.TraceFacade {
        final java.util.List<Throwable> errors = new java.util.ArrayList<>();
        volatile boolean closed;

        @Override
        public TraceScope startSpan(String name, Map<String, Object> attributes) {
            return new TraceScope() {
                @Override
                public io.nop.api.core.trace.ITraceSpan getSpan() {
                    return new io.nop.api.core.trace.ITraceSpan() {
                        @Override
                        public String getName() {
                            return name;
                        }

                        @Override
                        public String getTraceId() {
                            return null;
                        }

                        @Override
                        public String getSpanId() {
                            return null;
                        }

                        @Override
                        public Map<String, Object> getAttributes() {
                            return attributes == null ? Map.of() : attributes;
                        }

                        @Override
                        public io.nop.api.core.trace.ITraceSpan setAttribute(String name, Object value) {
                            return this;
                        }

                        @Override
                        public void recordError(Throwable error) {
                            errors.add(error);
                        }

                        @Override
                        public void end() {
                        }
                    };
                }

                @Override
                public String getTraceId() {
                    return null;
                }

                @Override
                public void close() {
                    closed = true;
                }
            };
        }

        @Override
        public String currentTraceId() {
            return null;
        }
    }

    static final class RecordingLogger implements IGraphQLLogger {
        boolean graphqlCalled;
        boolean rpcCalled;
        IGraphQLExecutionContext lastContext;
        Throwable lastException;

        @Override
        public void onRpcExecute(IGraphQLExecutionContext context, long beginTime, ApiResponse<?> result,
                                 Throwable exception) {
            rpcCalled = true;
            lastContext = context;
            lastException = exception;
        }

        @Override
        public void onGraphQLExecute(IGraphQLExecutionContext context, long beginTime, GraphQLResponseBean result,
                                     Throwable exception) {
            graphqlCalled = true;
            lastContext = context;
            lastException = exception;
        }
    }

    static class StubContainer implements IBeanContainer {
        @Override
        public String getId() {
            return "stub";
        }

        @Override
        public void start() {
        }

        @Override
        public void stop() {
        }

        @Override
        public void restart() {
        }

        @Override
        public boolean containsBean(String name) {
            return false;
        }

        @Override
        public boolean isRunning() {
            return true;
        }

        @Override
        public Object getBean(String name) {
            return null;
        }

        @Override
        public boolean containsBeanType(Class<?> clazz) {
            return clazz == IGraphQLEngine.class;
        }

        @SuppressWarnings("unchecked")
        @Override
        public <T> T getBeanByType(Class<T> clazz) {
            if (clazz == IGraphQLEngine.class)
                return (T) new StubEngine();
            return null;
        }

        @Override
        public <T> T tryGetBeanByType(Class<T> clazz) {
            return getBeanByType(clazz);
        }

        @Override
        public <T> Map<String, T> getBeansOfType(Class<T> clazz) {
            return Collections.emptyMap();
        }

        @Override
        public Map<String, Object> getBeansWithAnnotation(Class<? extends Annotation> annClass) {
            return Collections.emptyMap();
        }

        @Override
        public String getBeanScope(String name) {
            return "singleton";
        }

        @Override
        public Class<?> getBeanClass(String name) {
            return null;
        }

        @Override
        public String findAutowireCandidate(Class<?> beanType) {
            return null;
        }
    }

    /**
     * engine stub：executeGraphQLAsync 返回 {@link #PENDING} future（由测试在链挂载后
     * 于另一线程完成，保证完成线程 ≠ 请求线程）。
     */
    static final class StubEngine implements IGraphQLEngine {
        static final java.util.concurrent.atomic.AtomicReference<CompletableFuture<GraphQLResponseBean>> PENDING =
                new java.util.concurrent.atomic.AtomicReference<>();

        @Override
        public IGraphQLExecutionContext newGraphQLContext(GraphQLRequestBean request) {
            return new StubContext();
        }

        @Override
        public CompletionStage<GraphQLResponseBean> executeGraphQLAsync(IGraphQLExecutionContext context) {
            CompletableFuture<GraphQLResponseBean> f = new CompletableFuture<>();
            CompletableFuture<GraphQLResponseBean> pending = PENDING.get();
            if (pending != null)
                return pending;
            f.complete(stubResponse());
            return f;
        }

        @Override
        public GraphQLResponseBean buildGraphQLResponse(Object result, Throwable exception,
                                                        IGraphQLExecutionContext context) {
            GraphQLResponseBean res = new GraphQLResponseBean();
            res.setData(result);
            return res;
        }

        @Override
        public ApiResponse<?> buildRpcResponse(Object result, Throwable exception,
                                               IGraphQLExecutionContext context) {
            return ApiResponse.success(result);
        }

        @Override
        public io.nop.graphql.core.schema.IGraphQLSchemaLoader getSchemaLoader() {
            throw unsupported();
        }

        @Override
        public void clearCache() {
            throw unsupported();
        }

        @Override
        public ICancelTokenManger getCancelTokenManager() {
            throw unsupported();
        }

        @Override
        public io.nop.graphql.core.ast.GraphQLDocument parseOperation(String query, boolean skipCache) {
            throw unsupported();
        }

        @Override
        public io.nop.graphql.core.ast.GraphQLTypeDefinition getTypeDefinition(String typeName) {
            throw unsupported();
        }

        @Override
        public io.nop.graphql.core.ast.GraphQLFieldDefinition getOperationDefinition(
                io.nop.graphql.core.ast.GraphQLOperationType opType, String name) {
            throw unsupported();
        }

        @Override
        public io.nop.graphql.core.ast.GraphQLDirectiveDefinition getDirective(String name) {
            throw unsupported();
        }

        @Override
        public void resolveSelection(String objName, io.nop.graphql.core.ast.GraphQLSelectionSet selectionSet,
                                     Map<String, io.nop.graphql.core.ast.GraphQLVariableDefinition> vars) {
            throw unsupported();
        }

        @Override
        public <T> T makeRpcProxy(Class<T> rpcClass) {
            throw unsupported();
        }

        @Override
        public io.nop.api.core.beans.FieldSelectionBean buildSelectionBean(String name,
                                                                           io.nop.graphql.core.ast.GraphQLSelectionSet selectionSet,
                                                                           Map<String, Object> vars) {
            throw unsupported();
        }

        @Override
        public IGraphQLExecutionContext newGraphQLContextFromContext(IServiceContext context) {
            return new StubContext();
        }

        @Override
        public void initGraphQLContext(IGraphQLExecutionContext context,
                                       io.nop.graphql.core.ParsedGraphQLRequest request) {
            throw unsupported();
        }

        @Override
        public boolean cancel(String requestId) {
            throw unsupported();
        }

        @Override
        public java.util.concurrent.Flow.Publisher<GraphQLResponseBean> subscribeGraphQL(IGraphQLExecutionContext context) {
            throw unsupported();
        }

        @Override
        public CompletionStage<ApiResponse<?>> executeRpcAsync(IGraphQLExecutionContext context) {
            return CompletableFuture.completedFuture(ApiResponse.success("ok"));
        }

        @Override
        public java.util.concurrent.Flow.Publisher<ApiResponse<?>> subscribeRpc(IGraphQLExecutionContext context) {
            throw unsupported();
        }

        @Override
        public void initRpcContext(IGraphQLExecutionContext context, io.nop.graphql.core.ast.GraphQLOperationType opType,
                                   String operationName, io.nop.api.core.beans.ApiRequest<?> request) {
            // no-op stub
        }

        private static UnsupportedOperationException unsupported() {
            return new UnsupportedOperationException("not used by this test");
        }

        @Override
        public CompletionStage<Object> fetchResultWithSelection(Object result, String typeName,
                                                               io.nop.api.core.beans.FieldSelectionBean selection,
                                                               IServiceContext serviceContext) {
            return CompletableFuture.completedFuture(result);
        }
    }

    static final class StubContext implements IGraphQLExecutionContext {
        @Override
        public IServiceContext getServiceContext() {
            throw new UnsupportedOperationException("not used by this test");
        }

        @Override
        public boolean isMakerCheckerEnabled() {
            return false;
        }

        @Override
        public void setMakerCheckerEnabled(boolean makerCheckerEnabled) {
        }

        @Override
        public IOperationMfaChecker getOperationMfaChecker() {
            return null;
        }

        @Override
        public void setOperationMfaChecker(IOperationMfaChecker operationMfaChecker) {
        }

        @Override
        public String getExecutionId() {
            return "test-exec";
        }

        @Override
        public void setExecutionId(String executionId) {
        }

        @Override
        public GraphQLOperation getOperation() {
            return null;
        }

        @Override
        public void setOperation(GraphQLOperation operation) {
        }

        @Override
        public io.nop.graphql.core.ParsedGraphQLRequest getRequest() {
            return null;
        }

        @Override
        public void setRequest(io.nop.graphql.core.ParsedGraphQLRequest request) {
        }

        @Override
        public io.nop.api.core.beans.FieldSelectionBean getFieldSelection() {
            return null;
        }

        @Override
        public Object getResponse() {
            return null;
        }

        @Override
        public void setResponse(Object response) {
        }

        @Override
        public Map<String, Object> getRequestHeaders() {
            return Collections.emptyMap();
        }

        @Override
        public void setRequestHeaders(Map<String, Object> requestHeaders) {
        }

        @Override
        public void setFieldSelection(io.nop.api.core.beans.FieldSelectionBean selection) {
        }

        @Override
        public <K, V> DataLoader<K, V> getDataLoader(String loaderName) {
            return null;
        }

        @Override
        public <K, V> void registerDataLoader(String loaderName, DataLoader<K, V> loader) {
        }

        @Override
        public CompletionStage<Void> dispatchAll() {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public IEvalScope getEvalScope() {
            throw new UnsupportedOperationException("not used by this test");
        }

        @Override
        public IContext getContext() {
            return ContextProvider.newContext();
        }
    }
}

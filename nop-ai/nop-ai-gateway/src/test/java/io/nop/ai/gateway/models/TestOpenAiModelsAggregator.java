package io.nop.ai.gateway.models;

import io.nop.ai.gateway.failover.W7GatewayTestSupport;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.exceptions.NopException;
import io.nop.gateway.core.context.GatewayContextImpl;
import io.nop.gateway.core.context.IGatewayContext;
import io.nop.gateway.impl.GatewayHandler;
import io.nop.rpc.core.utils.RpcHelper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * /v1/models 聚合测试（plan 2671 WI3 Phase 2）：model-class members 并集（去重 + 声明
 * 顺序保留）、空态显式语义（无配置文件 = 200 + 空 list，D4）、解析失败 fail-loud
 * （Minimum Rules #24）、route 运行时消费证明（Minimum Rules #23：GET /v1/models 经
 * gateway 路由 → inject 聚合组件 → wire，非仅 bean 存在）。
 */
class TestOpenAiModelsAggregator {

    private static final String FIXTURE_PATH = "/nop/test/wi3-models.model-class.xml";
    private static final String MISSING_PATH = "/nop/test/wi3-models-not-exist.model-class.xml";

    @BeforeAll
    static void init() {
        W7GatewayTestSupport.init();
    }

    @AfterAll
    static void destroy() {
        W7GatewayTestSupport.destroy();
    }

    @Test
    void membersUnionWithDedupAndDeclarationOrder() {
        OpenAiModelsAggregator aggregator = new OpenAiModelsAggregator();
        aggregator.setConfigPath(FIXTURE_PATH);
        Map<String, Object> wire = aggregator.listModels();

        assertEquals("list", wire.get("object"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) wire.get("data");
        // fixture：tier-a members "wi3-model-a,wi3-model-b,wi3-model-a"（重复成员去重）+
        // tier-b "wi3-model-c"——并集按声明顺序
        assertEquals(3, data.size());
        assertEquals("wi3-model-a", data.get(0).get("id"));
        assertEquals("wi3-model-b", data.get(1).get("id"));
        assertEquals("wi3-model-c", data.get(2).get("id"));
        for (Map<String, Object> entry : data) {
            assertEquals("model", entry.get("object"));
            assertTrue(entry.get("owned_by") instanceof String
                    && !((String) entry.get("owned_by")).isEmpty());
        }
    }

    @Test
    void missingConfigIsExplicitEmptyListNotError() {
        OpenAiModelsAggregator aggregator = new OpenAiModelsAggregator();
        aggregator.setConfigPath(MISSING_PATH);
        Map<String, Object> wire = aggregator.listModels();
        // D4 空态语义：合法空目录，非错误
        assertEquals("list", wire.get("object"));
        assertTrue(((List<?>) wire.get("data")).isEmpty());
    }

    @Test
    void nonModelClassConfigFailsLoud() {
        OpenAiModelsAggregator aggregator = new OpenAiModelsAggregator();
        // 存在的文件但不是 model-class 模型 → 解析失败路径显式失败（Minimum Rules #24）
        aggregator.setConfigPath("/nop/test/w7-failover.gateway.xml");
        NopException e = assertThrows(NopException.class, aggregator::listModels);
        assertEquals("nop.err.ai.gateway.model-class-config-invalid", e.getErrorCode());
    }

    @Test
    void modelsRouteConsumesAggregatorAtRuntime() {
        OpenAiModelsAggregator aggregator = new OpenAiModelsAggregator();
        aggregator.setConfigPath(FIXTURE_PATH);
        W7GatewayTestSupport.BEANS.clear();
        AiAuthStub auth = new AiAuthStub();
        W7GatewayTestSupport.BEANS.put("nopAiAuthGatewayInterceptor", () -> auth);
        // wi3 载体的 /v1/** 拦截器全集（loadInterceptors 解析全部匹配项，缺 bean fail-fast）
        W7GatewayTestSupport.BEANS.put("nopAiGatewayFailoverInterceptor",
                io.nop.ai.gateway.failover.TestOpenAiEntryGateway::newFailoverInterceptor);
        W7GatewayTestSupport.BEANS.put("nopAiOpenAiErrorWireInterceptor",
                io.nop.ai.gateway.failover.OpenAiErrorWireGatewayInterceptor::new);
        W7GatewayTestSupport.BEANS.put("nopBackendMessageConverter_AI_DIALECT",
                io.nop.ai.gateway.AiDialectBackendMessageConverter::new);
        W7GatewayTestSupport.BEANS.put("nopBackendMessageConverter_OPENAI_ENTRY", () -> {
            io.nop.ai.gateway.openai.OpenAiEntryBackendMessageConverter converter =
                    new io.nop.ai.gateway.openai.OpenAiEntryBackendMessageConverter();
            converter.setDelegate(new io.nop.ai.gateway.AiDialectBackendMessageConverter());
            return converter;
        });
        W7GatewayTestSupport.BEANS.put("nopAiOpenAiModelsAggregator", () -> aggregator);
        io.nop.ai.gateway.models.OpenAiModelsGatewayInterceptor modelsInterceptor =
                new io.nop.ai.gateway.models.OpenAiModelsGatewayInterceptor();
        modelsInterceptor.setAggregator(aggregator);
        W7GatewayTestSupport.BEANS.put("nopAiOpenAiModelsGatewayInterceptor", () -> modelsInterceptor);
        GatewayHandler handler = W7GatewayTestSupport.buildHandler(null,
                "/nop/test/wi3-openai.gateway.xml");

        ApiRequest<Object> request = new ApiRequest<>();
        request.setHeader("authorization", "Bearer sk-wi3-test");
        RpcHelper.setHttpMethod(request, "GET");
        GatewayContextImpl ctx = new GatewayContextImpl();
        ctx.setRequest(request);
        ctx.setRequestPath("/v1/models");
        ctx.setQueryParams(new HashMap<>());
        ctx.setHttpMethod("GET");
        ApiResponse<?> response = handler.handle(request, ctx).toCompletableFuture().join();

        assertTrue(response.isOk(), "models route should return ok: " + response.getHttpStatus());
        // route 运行时消费证明：返回 wire 与聚合组件直调结果一致（Minimum Rules #23）
        Map<String, Object> expected = aggregator.listModels();
        assertEquals(expected, response.getData());
    }

    /**
     * 最小 auth 桩：与生产 AiAuthGatewayInterceptor 同语义（Bearer 白名单 fail-closed），
     * 仅避免该测试对 nop-gateway 默认 bean 配置键的依赖。
     */
    static final class AiAuthStub implements io.nop.gateway.core.interceptor.IGatewayInterceptor {
        @Override
        public ApiRequest<?> onRequest(ApiRequest<?> request, IGatewayContext svcCtx) {
            Object auth = request.getHeaders() != null
                    ? request.getHeaders().get("authorization") : null;
            if (auth == null || !auth.toString().startsWith("Bearer sk-wi3-test")) {
                ApiResponse<?> rejected = ApiResponse.buildSuccess(null);
                rejected.setHttpStatus(401);
                throw new io.nop.gateway.GatewayRejectException(rejected);
            }
            return request;
        }
    }
}

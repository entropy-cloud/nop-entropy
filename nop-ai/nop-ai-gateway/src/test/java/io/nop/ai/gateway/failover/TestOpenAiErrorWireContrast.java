package io.nop.ai.gateway.failover;

import io.nop.ai.gateway.AiDialectBackendMessageConverter;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.config.AppConfig;
import io.nop.gateway.impl.GatewayHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;

import static io.nop.ai.gateway.failover.FailoverTestSupport.authBody;
import static io.nop.ai.gateway.failover.W7GatewayTestSupport.BEANS;
import static io.nop.ai.gateway.failover.W7GatewayTestSupport.context;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 对比回归测试（plan 2671 WI3 Phase 1 Exit Criteria / Phase 2 端到端套件可见项）：
 * 同一上游 401 下，既有 converter 路由（W8 OBS-02：AI_DIALECT → 非契约化 success 直通，
 * status=0）与 WI3 新 AI 路由（OPENAI_ENTRY → OpenAI error wire，真实 status）两种行为
 * <b>并存</b>被本测试钉住——既有路由语义零回归 + 新路由 D3 语义生效。
 */
class TestOpenAiErrorWireContrast {

    static final String W7_GATEWAY = "/nop/test/w7-failover.gateway.xml";
    static final String WI3_GATEWAY = "/nop/test/wi3-openai.gateway.xml";

    FailoverTestSupport.FakeHttpClient fake;

    @BeforeAll
    static void init() {
        W7GatewayTestSupport.init();
    }

    @BeforeEach
    void setUp() {
        BEANS.clear();
        fake = new FailoverTestSupport.FakeHttpClient();
        AiDialectBackendMessageConverter converter = new AiDialectBackendMessageConverter();
        io.nop.ai.gateway.openai.OpenAiEntryBackendMessageConverter entryConverter =
                new io.nop.ai.gateway.openai.OpenAiEntryBackendMessageConverter();
        entryConverter.setDelegate(converter);
        BEANS.put("nopAiGatewayFailoverInterceptor", () -> {
            AiGatewayFailoverInterceptor failover = new AiGatewayFailoverInterceptor();
            failover.setBreaker(new io.nop.ai.core.reliability.ThresholdBreaker(100, 0));
            failover.setRegistry(new io.nop.ai.gateway.routing.ConcurrencyRegistry());
            failover.setConverter(converter);
            failover.setRetryBudget(2);
            failover.setPrimaryProvider("test-accounts");
            return failover;
        });
        BEANS.put("nopBackendMessageConverter_AI_DIALECT", () -> converter);
        // wi3 载体挂载面（/v1/** 拦截器 + OPENAI_ENTRY converter + 错误映射 bean 全集）
        BEANS.put("nopAiAuthGatewayInterceptor", TestOpenAiEntryGateway.Wi3AuthStub::new);
        BEANS.put("nopAiOpenAiErrorWireInterceptor",
                io.nop.ai.gateway.failover.OpenAiErrorWireGatewayInterceptor::new);
        BEANS.put("nopBackendMessageConverter_OPENAI_ENTRY", () -> entryConverter);
        BEANS.put("nopGatewayErrorResponseMapper_openai-chat",
                io.nop.ai.gateway.error.OpenAiGatewayErrorResponseMapper::new);
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.test-accounts.api-key", "key-main");
        AppConfig.getConfigProvider().assignConfigValue("nop.gateway.upstream-max-retries", 0);
    }

    @AfterEach
    void tearDown() {
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.test-accounts.api-key", null);
        AppConfig.getConfigProvider().assignConfigValue("nop.gateway.upstream-max-retries", null);
        io.nop.ai.core.service.LlmConfigHelper.reset();
        BEANS.clear();
    }

    @Test
    void legacyConverterRouteStillPassesUpstream401ThroughAsSuccess() {
        // 既有行为（W8 OBS-02）：AI_DIALECT converter 路由把上游 401 归一化为 ApiResponse.success
        fake.queueResponse(response(401, authBody()));
        GatewayHandler handler = W7GatewayTestSupport.buildHandler(fake, W7_GATEWAY);
        ApiRequest<Object> request = request("/chat/nonstream", "no-routing-model");
        ApiResponse<?> response = await(handler.handle(request, context(request, "/chat/nonstream")));

        assertTrue(response.isOk(), "legacy converter route must keep success passthrough (OBS-02 zero regression)");
        assertEquals(0, response.getHttpStatus());
    }

    @Test
    void wi3AiRouteReturnsOpenAiErrorWireForSameUpstream401() {
        // 新行为（D3）：OPENAI_ENTRY converter 路由把同一上游 401 映射为 OpenAI error wire
        fake.queueResponse(response(401, authBody()));
        GatewayHandler handler = W7GatewayTestSupport.buildHandler(fake, WI3_GATEWAY);
        ApiRequest<Object> request = request("/v1/chat/completions", "no-routing-model");
        request.setHeader("authorization", TestOpenAiEntryGateway.VALID_KEY);
        ApiResponse<?> response = await(handler.handle(request, context(request, "/v1/chat/completions")));

        // 出口 wire（onResponse 转换后）：真实 HTTP status 保留 + data = 裸 OpenAI error body
        //（biz-ok 形态为 unwrapResponse=true 裸 wire 出口服务；与 legacy 路由的 status=0
        // success 直通形成并存对比）
        assertEquals(401, response.getHttpStatus());
        assertTrue(response.getData() instanceof Map
                        && ((Map<?, ?>) response.getData()).containsKey("error"),
                "WI3 AI route must carry OpenAI error body, got: " + response.getData());
    }

    // ======================= helpers =======================

    private static ApiRequest<Object> request(String path, String model) {
        ApiRequest<Object> request = new ApiRequest<>();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("model", model);
        data.put("messages", List.of(Map.of("role", "user", "content", "hello")));
        request.setData(data);
        return request;
    }

    private static Wi3StubHttpClient.Wi3StubHttpResponse response(int status, String body) {
        return new Wi3StubHttpClient.Wi3StubHttpResponse(status, body);
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().join();
    }
}

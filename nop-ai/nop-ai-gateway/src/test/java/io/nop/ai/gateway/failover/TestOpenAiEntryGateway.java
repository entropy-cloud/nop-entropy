package io.nop.ai.gateway.failover;

import io.nop.ai.core.reliability.ThresholdBreaker;
import io.nop.ai.core.service.LlmConfigHelper;
import io.nop.ai.gateway.AiDialectBackendMessageConverter;
import io.nop.ai.gateway.error.OpenAiGatewayErrorResponseMapper;
import io.nop.ai.gateway.models.OpenAiModelsAggregator;
import io.nop.ai.gateway.openai.OpenAiEntryBackendMessageConverter;
import io.nop.ai.gateway.routing.ConcurrencyRegistry;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.config.AppConfig;
import io.nop.gateway.GatewayRejectException;
import io.nop.gateway.core.context.IGatewayContext;
import io.nop.gateway.core.interceptor.IGatewayInterceptor;
import io.nop.gateway.core.streaming.StreamingResponse;
import io.nop.gateway.impl.GatewayHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;

import static io.nop.ai.gateway.failover.FailoverTestSupport.nonTransientBody;
import static io.nop.ai.gateway.failover.FailoverTestSupport.rateLimitBody;
import static io.nop.ai.gateway.failover.FailoverTestSupport.streamChunkJson;
import static io.nop.ai.gateway.failover.FailoverTestSupport.streamError;
import static io.nop.ai.gateway.failover.FailoverTestSupport.successBody;
import static io.nop.ai.gateway.failover.W7GatewayTestSupport.BEANS;
import static io.nop.ai.gateway.failover.W7GatewayTestSupport.StreamCollector;
import static io.nop.ai.gateway.failover.W7GatewayTestSupport.context;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2671 WI3 Phase 1/2 端到端测试（Minimum Rules #22/#23）：HTTP 入口语义
 * （{@code GatewayHandler.handle}，gateway.xml 路由 + 拦截器挂载）→ auth 拦截器 →
 * failover 拦截器 → AI 路由专属 converter（OPENAI_ENTRY）→ stub 后端 → 响应 wire。
 * 接线验证以错误路径特征为证据：无 auth key 得 401 OpenAI wire 且不触达后端（auth 在
 * 链上）、后端 stub 收到 backend wire body（converter 在链上）、上游 429 经错误映射
 * 扩展点得 429 OpenAI wire（mapper 在链上）。
 */
public class TestOpenAiEntryGateway {

    static final String WI3_GATEWAY = "/nop/test/wi3-openai.gateway.xml";
    static final String MODELS_FIXTURE = "/nop/test/wi3-models.model-class.xml";
    static final String VALID_KEY = "Bearer sk-wi3-test";

    FailoverTestSupport.FakeHttpClient fake;
    GatewayHandler handler;
    OpenAiModelsAggregator aggregator;

    @BeforeAll
    static void init() {
        W7GatewayTestSupport.init();
    }

    @BeforeEach
    void setUp() {
        BEANS.clear();
        fake = new FailoverTestSupport.FakeHttpClient();
        AiDialectBackendMessageConverter converter = new AiDialectBackendMessageConverter();
        OpenAiEntryBackendMessageConverter entryConverter = new OpenAiEntryBackendMessageConverter();
        entryConverter.setDelegate(converter);

        // 流式 failover 接管面：routing group 来自缺省 model-class fixture（misc-model-a 等）
        AiGatewayFailoverInterceptor failover = newFailoverInterceptor();

        aggregator = new OpenAiModelsAggregator();
        aggregator.setConfigPath(MODELS_FIXTURE);

        BEANS.put("nopAiAuthGatewayInterceptor", Wi3AuthStub::new);
        BEANS.put("nopAiGatewayFailoverInterceptor", () -> failover);
        BEANS.put("nopAiOpenAiErrorWireInterceptor", OpenAiErrorWireGatewayInterceptor::new);
        BEANS.put("nopBackendMessageConverter_AI_DIALECT", () -> converter);
        BEANS.put("nopBackendMessageConverter_OPENAI_ENTRY", () -> entryConverter);
        BEANS.put("nopGatewayErrorResponseMapper_openai-chat",
                OpenAiGatewayErrorResponseMapper::new);
        BEANS.put("nopGatewayErrorResponseMapper_openai-chat-stream",
                OpenAiGatewayErrorResponseMapper::new);
        BEANS.put("nopAiOpenAiModelsAggregator", () -> aggregator);
        io.nop.ai.gateway.models.OpenAiModelsGatewayInterceptor modelsInterceptor =
                new io.nop.ai.gateway.models.OpenAiModelsGatewayInterceptor();
        modelsInterceptor.setAggregator(aggregator);
        BEANS.put("nopAiOpenAiModelsGatewayInterceptor", () -> modelsInterceptor);

        handler = W7GatewayTestSupport.buildHandler(fake, WI3_GATEWAY);
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.test-accounts.api-key", "key-main");
        // 上游主链重试零化：429/5xx 首次响应即终态（测试不落 InvokeProcessor 退避延迟）
        AppConfig.getConfigProvider().assignConfigValue("nop.gateway.upstream-max-retries", 0);
        // 钉住 model-class 配置路径：共享 fork 内其他测试类（routing 系列）会覆写该配置键，
        // 不钉则 failover routing group 解析为空（streaming 接管面失效——非本 diff 缺陷）
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path",
                "/nop/ai/llm/_default.model-class.xml");
    }

    @AfterEach
    void tearDown() {
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.test-accounts.api-key", null);
        AppConfig.getConfigProvider().assignConfigValue("nop.gateway.upstream-max-retries", null);
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path", null);
        LlmConfigHelper.reset();
        BEANS.clear();
    }

    // ======================= 非流式 =======================

    @Test
    void nonStreamSuccessWithToolsEndToEnd() {
        fake.queueResponse(httpResponse(200, successBody()));
        ApiRequest<Object> request = aiRequest("no-routing-model", "hello", false);
        // tools 请求体（Phase 2 端到端要求）：frontend dialect parse → canonical → backend wire
        request.setData(withTools(request.getData()));

        ApiResponse<?> response = await(handler.handle(request, context(request, "/v1/chat/completions")));

        assertTrue(response.isOk(), "expected ok, got status=" + response.getHttpStatus()
                + " msg=" + response.getMsg());
        // 接线证据：后端 stub 收到 backend wire body（converter 在链上）且 tools 保留
        assertEquals(1, fake.requests.size());
        Object backendBody = fake.requests.get(0).getBody();
        assertInstanceOf(Map.class, backendBody);
        Map<?, ?> backend = (Map<?, ?>) backendBody;
        assertEquals("no-routing-model", backend.get("model"));
        assertNotNull(backend.get("messages"));
        assertNotNull(backend.get("tools"), "tools must survive conversion to backend wire");
        // 注：响应 content 断言不在本测试——InvokeProcessor.getBodyAsBean(ApiResponse.class)
        // 对裸 upstream body 的 envelope 解析（data=null）是既有 converter 路由行为
        //（W8 OBS-02 已裁定 body 解析丢失），内容 round-trip 归 WI2 dialect round-trip 测试。
    }

    @Test
    void nonStreamUpstream401BecomesOpenAiErrorWireNotSuccessPassthrough() {
        fake.queueResponse(httpResponse(401, FailoverTestSupport.authBody()));
        ApiRequest<Object> request = aiRequest("no-routing-model", "hello", false);

        ApiResponse<?> response = await(handler.handle(request, context(request, "/v1/chat/completions")));

        // D3：上游非 2xx 不再被 OBS-02 归一化为 success 直通——真实 status 保留 + error wire
        // （出口 wire 形态：biz ok + data = 裸 error body，unwrapResponse=true 下客户端收裸 JSON）
        assertEquals(401, response.getHttpStatus());
        Map<?, ?> error = errorOf(response);
        assertEquals("invalid_request_error", error.get("type"));
        assertNotNull(error.get("message"));
    }

    @Test
    void missingAuthKeyIs401OpenAiWireViaErrorMapper() {
        fake.queueResponse(httpResponse(200, successBody()));
        ApiRequest<Object> request = aiRequest("no-routing-model", "hello", false);
        request.setHeader("authorization", "Bearer wrong-key");

        ApiResponse<?> response = await(handler.handle(request, context(request, "/v1/chat/completions")));

        // 接线证据（Minimum Rules #23）：auth 拦截器在链上——无有效 key 不得触达后端 stub；
        // auth 拒绝经错误映射扩展点统一为 OpenAI wire（不区分 key 不存在/无效，防枚举 §3.6）
        assertEquals(0, fake.requests.size(), "rejected request must not reach backend stub");
        assertEquals(401, response.getHttpStatus());
        Map<?, ?> error = errorOf(response);
        assertEquals("authentication_error", error.get("type"));
        assertEquals("invalid_api_key", error.get("code"));
    }

    @Test
    void upstream429Becomes429OpenAiWireViaErrorMapper() {
        fake.queueResponse(httpResponse(429, rateLimitBody()));
        ApiRequest<Object> request = aiRequest("no-routing-model", "hello", false);

        ApiResponse<?> response = await(handler.handle(request, context(request, "/v1/chat/completions")));

        // InvokeProcessor 429 异常通道 → GatewayHandler 错误映射扩展点 → RATE_LIMITED=429 wire
        assertEquals(429, response.getHttpStatus());
        Map<?, ?> error = errorOf(response);
        assertEquals("rate_limit_error", error.get("type"));
        assertEquals("rate_limit_exceeded", error.get("code"));
    }

    // ======================= 流式 =======================

    @Test
    void streamSuccessDeliversConvertedChunks() throws Exception {
        fake.queueStream(FailoverTestSupport.StreamScenario.success(
                streamChunkJson("he"), streamChunkJson("llo")));
        ApiRequest<Object> request = aiRequest("misc-model-a", "hello", true);

        StreamCollector collector = subscribe(request);
        collector.await();

        assertTrue(collector.completed, "stream must complete normally");
        assertTrue(collector.texts.contains("he") && collector.texts.contains("llo"),
                "converted delta chunks missing: " + collector.texts);
        assertTrue(fake.requests.size() >= 1);
        Object body = fake.requests.get(0).getBody();
        assertInstanceOf(Map.class, body);
        assertEquals(Boolean.TRUE, ((Map<?, ?>) body).get("stream"),
                "backend wire body must carry stream=true (failover onRequest converter on chain)");
    }

    @Test
    void streamMidFlightNonTransientFailureEmitsTerminalErrorChunkThenDone() throws Exception {
        fake.queueStream(FailoverTestSupport.StreamScenario.failing(streamError(400, nonTransientBody())));
        ApiRequest<Object> request = aiRequest("misc-model-a", "hello", true);

        StringBuilder diag = new StringBuilder();
        StreamCollector collector = subscribeDiag(request, diag);
        collector.await();

        // D3 流式语义二分：首字节后 NON_TRANSIENT 族失败 = 终止性 SSE error chunk + [DONE]
        // 正常收尾，不携带 status/Retry-After（unwrap 后元素为裸 error JSON 字符串）
        assertTrue(collector.completed,
                "terminal error chunk must end with normal completion; diag=" + diag
                        + " error=" + collector.error
                        + " texts=" + collector.texts + " degraded=" + collector.degraded.size());
        assertNull(collector.error, "no publisher error expected: " + collector.error);
        assertTrue(collector.degraded.isEmpty(), "terminal element must be unwrapped String, not ApiResponse");
        String terminal = collector.texts.stream()
                .filter(t -> t.startsWith("{\"error\":"))
                .findFirst().orElse(null);
        assertNotNull(terminal, "terminal OpenAI error chunk missing in: " + collector.texts);
        assertTrue(terminal.endsWith("data: [DONE]"),
                "terminal chunk must end with [DONE] event: " + terminal);
    }

    // ======================= helpers =======================

    /**
     * failover 拦截器测试实例（含 routing group 接管面；跨测试类共用——/v1/** 挂载解析
     * 需要全部拦截器 bean 在场）。
     */
    public static AiGatewayFailoverInterceptor newFailoverInterceptor() {
        AiGatewayFailoverInterceptor failover = new AiGatewayFailoverInterceptor();
        failover.setBreaker(new ThresholdBreaker(100, 0));
        failover.setRegistry(new ConcurrencyRegistry());
        failover.setConverter(new AiDialectBackendMessageConverter());
        failover.setRetryBudget(2);
        failover.setPrimaryProvider("test-accounts");
        return failover;
    }

    private StreamCollector subscribe(ApiRequest<Object> request) {
        IGatewayContext ctx = context(request, "/v1/chat/completions");
        ApiResponse<?> response = await(handler.handle(request, ctx));
        assertTrue(response.isOk(), "streaming acceptance failed: " + response.getHttpStatus());
        StreamingResponse streaming =
                (StreamingResponse) ctx.getAttribute(StreamingResponse.class.getName());
        assertNotNull(streaming, "streaming response must be attached to gateway context");
        StreamCollector collector = new StreamCollector();
        streaming.getPublisher().subscribe(collector);
        return collector;
    }

    private StreamCollector subscribeDiag(ApiRequest<Object> request, StringBuilder diag) {
        IGatewayContext ctx = context(request, "/v1/chat/completions");
        ApiResponse<?> response = await(handler.handle(request, ctx));
        assertTrue(response.isOk(), "streaming acceptance failed: " + response.getHttpStatus());
        StreamingResponse streaming =
                (StreamingResponse) ctx.getAttribute(StreamingResponse.class.getName());
        assertNotNull(streaming, "streaming response must be attached to gateway context");
        StreamCollector collector = new StreamCollector();
        streaming.getPublisher().subscribe(collector);
        diag.append("streamingMode=").append(ctx.isStreamingMode())
                .append(" active=").append(request.getBooleanProperty(FailoverConstants.PROP_ACTIVE))
                .append(" provider=").append(request.getStringProperty(FailoverConstants.PROP_PROVIDER));
        return collector;
    }

    private static Wi3StubHttpClient.Wi3StubHttpResponse httpResponse(int status, String body) {
        return new Wi3StubHttpClient.Wi3StubHttpResponse(status, body);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> withTools(Object data) {
        Map<String, Object> body = new LinkedHashMap<>((Map<String, Object>) data);
        body.put("tools", List.of(Map.of(
                "type", "function",
                "function", Map.of("name", "get_weather", "parameters", Map.of("type", "object")))));
        return body;
    }

    @SuppressWarnings("unchecked")
    private static Map<?, ?> errorOf(ApiResponse<?> response) {
        assertInstanceOf(Map.class, response.getData());
        Map<?, ?> body = (Map<?, ?>) response.getData();
        return (Map<?, ?>) body.get("error");
    }

    private static String contentOf(Map<?, ?> data) {
        Object choices = data.get("choices");
        assertInstanceOf(List.class, choices);
        Map<?, ?> choice = (Map<?, ?>) ((List<?>) choices).get(0);
        Map<?, ?> message = (Map<?, ?>) choice.get("message");
        return (String) message.get("content");
    }

    private static ApiRequest<Object> aiRequest(String model, String userMsg, boolean stream) {
        ApiRequest<Object> request = new ApiRequest<>();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("model", model);
        data.put("messages", List.of(Map.of("role", "user", "content", userMsg)));
        if (stream) {
            data.put("stream", Boolean.TRUE);
        }
        request.setData(data);
        request.setHeader("authorization", VALID_KEY);
        return request;
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().join();
    }

    /**
     * 最小 auth 桩：与生产 {@code AiAuthGatewayInterceptor} 同语义（Bearer 白名单
     * fail-closed），供 wi3 载体挂载（per-test holder，不依赖 nop-gateway 配置键）。
     */
    static final class Wi3AuthStub implements IGatewayInterceptor {
        @Override
        public ApiRequest<?> onRequest(ApiRequest<?> request, IGatewayContext svcCtx) {
            Object auth = request.getHeaders() != null
                    ? request.getHeaders().get("authorization") : null;
            if (!VALID_KEY.equals(auth)) {
                ApiResponse<?> rejected = ApiResponse.buildSuccess(null);
                rejected.setHttpStatus(401);
                throw new GatewayRejectException(rejected);
            }
            return request;
        }
    }
}

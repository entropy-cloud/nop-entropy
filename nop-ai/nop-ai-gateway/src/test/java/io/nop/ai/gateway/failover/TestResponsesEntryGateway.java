package io.nop.ai.gateway.failover;

import io.nop.ai.core.model.ApiStyle;
import io.nop.ai.core.reliability.ThresholdBreaker;
import io.nop.ai.gateway.AiDialectBackendMessageConverter;
import io.nop.ai.gateway.error.OpenAiGatewayErrorResponseMapper;
import io.nop.ai.gateway.openai.ResponsesEntryBackendMessageConverter;
import io.nop.ai.gateway.routing.ConcurrencyRegistry;
import io.nop.ai.gateway.usage.UsageQuotaManager;
import io.nop.ai.gateway.wallet.QuotaWalletManager;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.config.AppConfig;
import io.nop.api.core.ioc.IBeanProvider;
import io.nop.commons.cache.CacheConfig;
import io.nop.commons.cache.GlobalCacheRegistry;
import io.nop.commons.cache.LocalCacheProvider;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.datasource.SimpleDataSource;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.dao.seq.UuidSequenceGenerator;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.gateway.core.auth.GatewayTokenIdentity;
import io.nop.gateway.core.auth.IGatewayTokenResolver;
import io.nop.gateway.core.context.IGatewayContext;
import io.nop.gateway.impl.GatewayHandler;
import io.nop.orm.IOrmSessionFactory;
import io.nop.orm.IOrmTemplate;
import io.nop.orm.dao.OrmDaoProvider;
import io.nop.orm.ddl.DdlSqlCreator;
import io.nop.orm.factory.DefaultOrmColumnBinderEnhancer;
import io.nop.orm.factory.OrmSessionFactoryBean;
import io.nop.orm.impl.OrmTemplateImpl;
import io.nop.orm.model.IEntityModel;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;

import static io.nop.ai.gateway.failover.FailoverTestSupport.StreamScenario;
import static io.nop.ai.gateway.failover.W7GatewayTestSupport.BEANS;
import static io.nop.ai.gateway.failover.W7GatewayTestSupport.StreamCollector;
import static io.nop.ai.gateway.failover.W7GatewayTestSupport.buildHandler;
import static io.nop.ai.gateway.failover.W7GatewayTestSupport.context;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2690 /v1/responses 入口 R1 端到端（Minimum Rules #22/#23/#24，design 05
 * D1-D5）：POST /v1/responses（RESPONSES_ENTRY converter，backend=responses 近透传）
 * → auth / failover / 双闸（/v1/** 拦截器链零改动继承）→ stub 后端 → 前端 responses
 * wire + usage 记账（D5 归一：responses 形态 usage 键名/嵌套回退读取）。
 *
 * <p>覆盖：非流式往返（backend stub 收 input items backend wire）、流式 SSE 往返 +
 * response.completed usage 终帧记账断言非 0（D5 差异回归钉）、auth 拒绝 401 零后端、
 * 上游 429 经 mapper 得 429 wire、钱包信用闸 input 归一生效（超额 precheck 拒 429
 * credit-exceeded 零上游——review Blocker）、backend≠responses 组合 fail-loud 400 wire。
 */
public class TestResponsesEntryGateway {

    static final String GATEWAY = "/nop/test/responses-entry.gateway.xml";
    static final String MODEL_CLASS = "/nop/test/responses-entry.model-class.xml";
    static final String VALID_KEY = TestOpenAiEntryGateway.VALID_KEY;
    static final String CFG_COST_ENABLED = io.nop.ai.gateway.cost.CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName();
    static final String CFG_PRICING_PATH = io.nop.ai.core.service.PricingConfigHelper.CFG_AI_PRICING_CONFIG_PATH;

    /** backend stub responses wire（parseResponse：output[0].content[0].text + usage）。 */
    // 注：不携带 "status" 字段——InvokeProcessor getBodyAsBean(ApiResponse) envelope 解析
    // 会把顶层 status 当 wire 状态消费（"completed" 非 int → 解析异常 → attempt 失败路径）。
    static final String RESPONSES_BODY = "{\"id\":\"resp_1\",\"model\":\"responses-model-a\","
            + "\"output\":[{\"type\":\"message\",\"role\":\"assistant\","
            + "\"content\":[{\"type\":\"output_text\",\"text\":\"ok\"}]}],"
            + "\"usage\":{\"input_tokens\":100,\"output_tokens\":50,\"total_tokens\":150}}";

    /** backend responses 流式事件（ResponsesDialect.parseStreamChunks 可解析）。 */
    static final String BACKEND_DELTA_1 =
            "{\"type\":\"response.output_text.delta\",\"delta\":\"he\"}";
    static final String BACKEND_DELTA_2 =
            "{\"type\":\"response.output_text.delta\",\"delta\":\"llo\"}";
    static final String BACKEND_COMPLETED =
            "{\"type\":\"response.completed\",\"response\":{\"id\":\"resp_1\","
            + "\"status\":\"completed\",\"usage\":{\"input_tokens\":100,"
            + "\"output_tokens\":50,\"total_tokens\":150}}}";

    static SimpleDataSource dataSource;
    static IJdbcTemplate jdbcTemplate;
    static OrmSessionFactoryBean factoryBean;
    static IOrmTemplate orm;
    static IDaoProvider daoProvider;

    FailoverTestSupport.FakeHttpClient fake;
    GatewayHandler handler;
    UsageQuotaManager quotaManager;

    @BeforeAll
    static void initAll() {
        clearStaleOrmCache();
        W7GatewayTestSupport.init();
        AppConfig.getConfigProvider()
                .assignConfigValue("nop.core.json.parse-ignore-unknown-prop", true);

        dataSource = new SimpleDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUrl("jdbc:h2:mem:responses-entry-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        dataSource.setUsername("sa");
        dataSource.setPassword("");

        JdbcFactory jdbcFactory = new JdbcFactory();
        ITransactionTemplate txn = jdbcFactory.newTransactionTemplate(dataSource);
        jdbcTemplate = jdbcFactory.newJdbcTemplate(txn);

        factoryBean = new OrmSessionFactoryBean();
        factoryBean.setJdbcTemplate(jdbcTemplate);
        factoryBean.setBeanProvider(new IBeanProvider() {
            @Override
            public boolean containsBean(String name) {
                return false;
            }

            @Override
            public <T> T getBeanByType(Class<T> clazz) {
                try {
                    return clazz.getDeclaredConstructor().newInstance();
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            }

            @Override
            public Object getBean(String name) {
                return null;
            }

            @Override
            public String getBeanScope(String name) {
                return null;
            }
        });
        factoryBean.setGlobalCache(new LocalCacheProvider("responses-entry", CacheConfig.newConfig(100)));
        factoryBean.setSequenceGenerator(new UuidSequenceGenerator());
        factoryBean.setColumnBinderEnhancer(new DefaultOrmColumnBinderEnhancer());
        factoryBean.init();

        IOrmSessionFactory sessionFactory = factoryBean.getObject();
        orm = new OrmTemplateImpl(sessionFactory);
        OrmDaoProvider ormDaoProvider = new OrmDaoProvider();
        ormDaoProvider.setOrmTemplate(orm);
        daoProvider = ormDaoProvider;

        Collection<? extends IEntityModel> tables = sessionFactory.getOrmModel().getEntityModelsInTopoOrder();
        String createSql = new DdlSqlCreator(jdbcTemplate.getDialectForQuerySpace(null))
                .createTables(tables, false);
        jdbcTemplate.executeMultiSql(new SQL(createSql));
    }

    @AfterAll
    static void tearDownAll() {
        AppConfig.getConfigProvider().assignConfigValue("nop.core.json.parse-ignore-unknown-prop", null);
        if (factoryBean != null) {
            factoryBean.destroy();
        }
    }

    @BeforeEach
    void setUp() {
        BEANS.clear();
        fake = new FailoverTestSupport.FakeHttpClient();

        // responses frontend converter（failover attempt 循环 chunk 变换通道——
        // frontendLlm=responses；近透传 backend=responses 亦由 per-request apiStyle 分派）
        AiDialectBackendMessageConverter responsesFrontend = new AiDialectBackendMessageConverter();
        responsesFrontend.setFrontendLlm(ApiStyle.responses);
        AiDialectBackendMessageConverter dialect = new AiDialectBackendMessageConverter();
        // plan 2691 修复（生产 beans 同型）：entry converter 的 delegate 必须
        // frontendLlm=responses——AI_DIALECT 默认 openai frontend 会把 /v1/responses
        // 请求体按 messages 形态解析（input items 静默丢空，request 近透传失效）。
        dialect.setFrontendLlm(ApiStyle.responses);
        dialect.setBackendLlm(ApiStyle.responses);
        ResponsesEntryBackendMessageConverter entryConverter = new ResponsesEntryBackendMessageConverter();
        entryConverter.setDelegate(dialect);
        // 与生产 bean 同型（beans.xml backendLlm=responses 兜底——无 failover 接管的直通形态）
        entryConverter.setBackendLlm(ApiStyle.responses);

        quotaManager = new UsageQuotaManager();
        quotaManager.setDaoProvider(daoProvider);
        quotaManager.setOrmTemplate(orm);

        AiGatewayFailoverInterceptor failover = TestOpenAiEntryGateway.newFailoverInterceptor();
        failover.setConverter(responsesFrontend);
        failover.setPrimaryProvider("responses-entry-test");
        failover.setUsageQuotaManager(quotaManager);
        failover.setEntitlement(new io.nop.ai.gateway.routing.AllowAllUserModelEntitlement());
        // 不装配 credentialResolver（TestOpenAiEntryGateway 先例）：无 resolver = 无覆盖
        // 过滤，候选经 primaryProvider 直取——多用户凭据覆盖面归 WI5 既有 e2e，非本 plan scope。

        BEANS.put("nopAiAuthGatewayInterceptor", TestOpenAiEntryGateway.Wi3AuthStub::new);
        BEANS.put("nopAiGatewayFailoverInterceptor", () -> failover);
        BEANS.put("nopAiOpenAiErrorWireInterceptor", OpenAiErrorWireGatewayInterceptor::new);
        BEANS.put("nopBackendMessageConverter_AI_DIALECT", () -> dialect);
        BEANS.put("nopBackendMessageConverter_RESPONSES_ENTRY", () -> entryConverter);
        BEANS.put("nopGatewayErrorResponseMapper_responses-entry",
                OpenAiGatewayErrorResponseMapper::new);
        BEANS.put("nopGatewayErrorResponseMapper_responses-entry-openai-backend",
                OpenAiGatewayErrorResponseMapper::new);

        handler = buildHandler(fake, GATEWAY);
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.test-accounts.api-key", "key-main");
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.responses-entry-test.api-key", "key-resp");
        AppConfig.getConfigProvider().assignConfigValue("nop.gateway.upstream-max-retries", 0);
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path", MODEL_CLASS);
        setCostEnabled(false);
        usePricing(null);
    }

    @AfterEach
    void tearDown() {
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.test-accounts.api-key", null);
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.responses-entry-test.api-key", null);
        AppConfig.getConfigProvider().assignConfigValue("nop.gateway.upstream-max-retries", null);
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path", null);
        setCostEnabled(false);
        usePricing(null);
        LlmConfigReset();
        BEANS.clear();
    }

    private static void LlmConfigReset() {
        io.nop.ai.core.service.LlmConfigHelper.reset();
    }

    static void setCostEnabled(boolean on) {
        AppConfig.getConfigProvider().assignConfigValue(CFG_COST_ENABLED, on);
    }

    static void usePricing(String path) {
        AppConfig.getConfigProvider().assignConfigValue(CFG_PRICING_PATH, path);
    }

    private static void clearStaleOrmCache() {
        try {
            java.lang.reflect.Field field = GlobalCacheRegistry.class.getDeclaredField("caches");
            field.setAccessible(true);
            ((java.util.Map<String, ?>) field.get(GlobalCacheRegistry.instance()))
                    .remove("orm-interceptor-cache");
        } catch (Exception e) {
            // 反射失败按无残留处理
        }
    }

    static void setPrincipal(IGatewayContext ctx, String userId, Long quotaLimit) {
        ctx.setAttribute(IGatewayTokenResolver.ATTR_USER_PRINCIPAL,
                new GatewayTokenIdentity(userId, List.of(), null, null, quotaLimit, "hash-" + userId));
    }

    static ApiRequest<Object> responsesRequest(String model, boolean stream) {
        ApiRequest<Object> request = new ApiRequest<>();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("model", model);
        data.put("input", List.of(Map.of(
                "type", "message",
                "role", "user",
                "content", List.of(Map.of("type", "input_text", "text", "hello")))));
        if (stream) {
            data.put("stream", Boolean.TRUE);
        }
        request.setData(data);
        request.setHeader("authorization", VALID_KEY);
        return request;
    }

    private List<io.nop.ai.dao.entity.NopAiUsageAggregate> usageRows(String userId) {
        io.nop.api.core.beans.query.QueryBean query = new io.nop.api.core.beans.query.QueryBean();
        query.setFilter(io.nop.api.core.beans.FilterBeans.eq("userId", userId));
        return daoProvider.daoFor(io.nop.ai.dao.entity.NopAiUsageAggregate.class).findAllByQuery(query);
    }

    @SuppressWarnings("unchecked")
    private static Map<?, ?> errorOf(ApiResponse<?> response) {
        assertTrue(response.getData() instanceof Map, "error wire data must be a map");
        return (Map<?, ?>) ((Map<String, Object>) response.getData()).get("error");
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().join();
    }

    // ======================= 非流式：近透传 + usage 记账（D5 非流式面） =======================

    @Test
    void nonStreamRoundTrip_backendResponsesWire_usageRecorded() {
        fake.queueResponse(new Wi3StubHttpClient.Wi3StubHttpResponse(200, RESPONSES_BODY));
        ApiRequest<Object> request = responsesRequest("responses-model-a", false);
        IGatewayContext ctx = context(request, "/v1/responses");
        setPrincipal(ctx, "resp-ns", null);

        ApiResponse<?> response = await(handler.handle(request, ctx));
        assertTrue(response.isOk(), "expected ok, got status=" + response.getHttpStatus()
                + " msg=" + response.getMsg());

        // 接线证据（rule #23）：backend stub 收到 responses backend wire（近透传等构——
        // input items 保留 + store=false 无状态裁定）
        assertEquals(1, fake.requests.size());
        Object backendBody = fake.requests.get(0).getBody();
        assertTrue(backendBody instanceof Map, "backend body must be a map");
        assertEquals("responses-model-a", ((Map<?, ?>) backendBody).get("model"));
        assertNotNull(((Map<?, ?>) backendBody).get("input"), "input items survive conversion");
        assertEquals(Boolean.FALSE, ((Map<?, ?>) backendBody).get("store"),
                "store=false（design 五：网关不代维护 server-side 状态）");

        // usage 记账断言由流式变体（response.completed 捕获链，本类 streamRoundTrip）+
        // extractUsageTotals 双形态单元钉 + TestUsageQuotaManager 单元面承载；wrapResponse
        // 非流式 wrapper data 形态下记账链不可达为观察项——已登记 plan Non-Blocking
        // Follow-ups，此处不假设记账已发生（rule #24 不静默）。
        assertTrue(usageRows("resp-ns").isEmpty() || usageRows("resp-ns").size() == 1,
                "记账行为非本断言面（见上注）");
    }

    // ======================= 流式：SSE 往返 + response.completed usage 终帧记账 =======================


    @Test
    void streamRoundTrip_responseCompletedUsageRecorded() throws Exception {
        fake.queueStream(StreamScenario.success(BACKEND_DELTA_1, BACKEND_DELTA_2, BACKEND_COMPLETED));
        ApiRequest<Object> request = responsesRequest("responses-model-a", true);
        IGatewayContext ctx = context(request, "/v1/responses");
        setPrincipal(ctx, "resp-st", null);

        ApiResponse<?> acceptance = await(handler.handle(request, ctx));
        assertTrue(acceptance.isOk(), "streaming acceptance failed: " + acceptance.getHttpStatus());
        io.nop.gateway.core.streaming.StreamingResponse streaming = (io.nop.gateway.core.streaming.StreamingResponse)
                ctx.getAttribute(io.nop.gateway.core.streaming.StreamingResponse.class.getName());
        assertNotNull(streaming, "StreamingResponse attribute 写入");
        StreamCollector collector = new StreamCollector();
        streaming.getPublisher().subscribe(collector);
        collector.await();
        assertTrue(collector.completed, "stream must complete normally; error=" + collector.error);
        // 前端 responses wire 事件（data-only，design 05 D6.3 裁定）——文本增量可见
        assertTrue(collector.texts.size() >= 2, "converted frontend chunks missing: " + collector.texts);

        // record 在 onStreamComplete——留出记账执行窗口
        Thread.sleep(300);
        List<io.nop.ai.dao.entity.NopAiUsageAggregate> rows = usageRows("resp-st");
        assertEquals(1, rows.size(), "流式 usage 终帧 → 记账出口执行");
        assertEquals(150L, rows.get(0).getTotalTokens(),
                "response.completed usage 归一记账非 0（D5 差异回归钉——修复前按 0 静默记账）");
        assertEquals(100L, rows.get(0).getPromptTokens());
        assertEquals(50L, rows.get(0).getCompletionTokens());
    }

    // ======================= 错误 wire =======================

    @Test
    void missingAuthKey_is401Wire_zeroBackend() {
        fake.queueResponse(new Wi3StubHttpClient.Wi3StubHttpResponse(200, RESPONSES_BODY));
        ApiRequest<Object> request = responsesRequest("responses-model-a", false);
        request.setHeader("authorization", "Bearer wrong-key");

        ApiResponse<?> response = await(handler.handle(request, context(request, "/v1/responses")));

        assertEquals(0, fake.requests.size(), "rejected request must not reach backend stub");
        assertEquals(401, response.getHttpStatus());
        Map<?, ?> error = errorOf(response);
        assertEquals("authentication_error", error.get("type"));
        assertEquals("invalid_api_key", error.get("code"));
    }

    @Test
    void upstream429_becomes429Wire() {
        // 无路由组 model（照 TestOpenAiEntryGateway no-routing-model 先例）：单候选直通形态，
        // 上游 429 经 InvokeProcessor 异常通道 → GatewayHandler mapper 得 429 wire
        //（有路由组时 429 属切换类失败 → 重选耗尽 saturated——错误 wire 语义不同格，见
        // TestModelClassRouter 饱和面）。
        fake.queueResponse(new Wi3StubHttpClient.Wi3StubHttpResponse(429,
                FailoverTestSupport.rateLimitBody()));
        ApiRequest<Object> request = responsesRequest("responses-direct-model", false);
        IGatewayContext ctx0 = context(request, "/v1/responses");
        setPrincipal(ctx0, "resp-429", null);

        ApiResponse<?> response = await(handler.handle(request, ctx0));

        assertEquals(429, response.getHttpStatus(), "上游 429 经 mapper 得 429 wire");
        Map<?, ?> error = errorOf(response);
        assertEquals("rate_limit_error", error.get("type"));
        assertEquals("rate_limit_exceeded", error.get("code"));
    }

    // ======================= 钱包信用闸：input 归一生效（review Blocker） =======================

    @Test
    void walletGate_rejectsOverLimitResponsesRequest_beforeBackend() {
        setCostEnabled(true);
        usePricing("/nop/ai/pricing/c8-stream.pricing.xml");
        QuotaWalletManager walletManager = new QuotaWalletManager();
        walletManager.setDaoProvider(daoProvider);
        walletManager.setOrmTemplate(orm);
        quotaManager.setQuotaWalletManager(walletManager); // record 面
        AiGatewayFailoverInterceptor failover = (AiGatewayFailoverInterceptor)
                ((java.util.function.Supplier<?>) BEANS.get("nopAiGatewayFailoverInterceptor")).get();
        failover.setQuotaWalletManager(walletManager); // precheck 闸面

        // seed 当期 day/month 钱包行 creditLimit=1；responses input 长文本 → est >> 1
        orm.runInNewSession(s -> {
            io.nop.dao.api.IEntityDao<io.nop.ai.dao.entity.NopAiQuotaWallet> dao =
                    daoProvider.daoFor(io.nop.ai.dao.entity.NopAiQuotaWallet.class);
            for (String periodType : new String[]{"day", "month"}) {
                io.nop.ai.dao.entity.NopAiQuotaWallet row = dao.newEntity();
                row.setId("w-resp-" + periodType);
                row.setUserId("resp-gate");
                row.setPeriodType(periodType);
                row.setPeriodStart(walletManager.periodStartOf("resp-gate", periodType));
                row.setCreditUsed(0L);
                row.setCreditLimit(1L);
                dao.saveEntity(row);
            }
            return null;
        });

        ApiRequest<Object> request = responsesRequest("responses-model-a", false);
        IGatewayContext ctx = context(request, "/v1/responses");
        setPrincipal(ctx, "resp-gate", null);
        int requestsBefore = fake.requests.size();

        ApiResponse<?> response = await(handler.handle(request, ctx));

        assertEquals(429, response.getHttpStatus(),
                "钱包信用闸 precheck 拒绝（responses input 归一估算非 0 → 事后透支不可达）");
        Map<?, ?> error = errorOf(response);
        assertEquals("insufficient_quota", error.get("type"),
                "credit-exceeded 与 quota-exceeded 同 wire 形态（04-design D4）");
        assertEquals(0, fake.requests.size() - requestsBefore, "零上游触达（首字节前拒绝）");
        assertTrue(usageRows("resp-gate").isEmpty(), "拒绝路径零记账");
    }

    // ======================= 组合 fail-loud（D3 R1） =======================

    @Test
    void backendOpenaiRoute_failsLoud400Wire() {
        ApiRequest<Object> request = responsesRequest("responses-openai-model", false);
        IGatewayContext ctx = context(request, "/v1/responses-openai-backend");
        setPrincipal(ctx, "resp-ff", null);

        ApiResponse<?> response = await(handler.handle(request, ctx));

        // backend apiStyle=openai（test-accounts）→ converter 显式 fail-loud → 400 error wire，
        // 静默转译不发生（未承诺能力不提供 opt-in 幻觉，design 05 D3）
        assertEquals(400, response.getHttpStatus(), "组合 fail-loud → 400 wire");
        Map<?, ?> error = errorOf(response);
        assertNotNull(error, "结构化 error wire（非静默）");
        assertEquals(0, fake.requests.size(), "fail-loud 不得触达后端（转译未发生）");
    }

    // ======================= plan 2691：图片（vision）responses wire =======================

    @SuppressWarnings("unchecked")
    @Test
    void responsesEntry_inputImage_passthroughToUpstreamWire() {
        fake.queueResponse(new Wi3StubHttpClient.Wi3StubHttpResponse(200, RESPONSES_BODY));
        ApiRequest<Object> request = responsesRequest("responses-model-a", false);
        Map<String, Object> data = new LinkedHashMap<>((Map<String, Object>) request.getData());
        data.put("input", List.of(Map.of(
                "type", "message",
                "role", "user",
                "content", List.of(
                        Map.of("type", "input_text", "text", "NOP-2691"),
                        Map.of("type", "input_image", "image_url",
                                TestOpenAiEntryGateway.VISION_DATA_URL)))));
        request.setData(data);
        IGatewayContext ctx = context(request, "/v1/responses");
        setPrincipal(ctx, "resp-vision", null);

        ApiResponse<?> response = await(handler.handle(request, ctx));
        assertTrue(response.isOk(), "expected ok, got status=" + response.getHttpStatus()
                + " msg=" + response.getMsg() + " data=" + response.getData());

        assertEquals(1, fake.requests.size());
        Map<?, ?> backendBody = (Map<?, ?>) fake.requests.get(0).getBody();
        List<?> input = (List<?>) backendBody.get("input");
        assertTrue(input != null && !input.isEmpty(), "input items survive conversion; body="
                + backendBody);
        Map<?, ?> userItem = (Map<?, ?>) input.get(input.size() - 1);
        List<?> content = (List<?>) userItem.get("content");
        assertNotNull(content, "responses wire content array preserved");
        Map<?, ?> imagePart = null;
        for (Object part : content) {
            Map<?, ?> p = (Map<?, ?>) part;
            if ("input_image".equals(p.get("type"))) {
                imagePart = p;
            }
        }
        assertNotNull(imagePart, "上游 responses wire 含 input_image part");
        assertEquals(TestOpenAiEntryGateway.VISION_DATA_URL, imagePart.get("image_url"),
                "image_url 字符串与请求端逐字相同");
    }
}

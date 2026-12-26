package io.nop.ai.gateway.failover;

import io.nop.ai.dao.entity.NopAiQuotaWallet;
import io.nop.ai.dao.entity.NopAiUsageAggregate;
import io.nop.ai.gateway.AiDialectBackendMessageConverter;
import io.nop.ai.gateway.credential.DbUserModelCredentialResolver;
import io.nop.ai.gateway.failover.OpenAiErrorWireGatewayInterceptor;
import io.nop.ai.gateway.error.OpenAiGatewayErrorResponseMapper;
import io.nop.ai.gateway.routing.AllowAllUserModelEntitlement;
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
import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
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
import io.nop.gateway.core.streaming.StreamingResponse;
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

import static io.nop.ai.gateway.failover.FailoverTestSupport.StreamScenario;
import static io.nop.ai.gateway.failover.FailoverTestSupport.streamChunkJson;
import static io.nop.ai.gateway.failover.W7GatewayTestSupport.BEANS;
import static io.nop.ai.gateway.failover.W7GatewayTestSupport.buildHandler;
import static io.nop.ai.gateway.failover.W7GatewayTestSupport.context;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2689 C8 Phase 1 缺口补测（rule #22/#23/#24）：on 形态流式三变体矩阵格
 * M5（on×A 无价格表）/ M7（on×B 有价格表无钱包）/ M9（on×C 全配）。
 *
 * <p>装配复用 {@link TestUsageQuotaChainE2E} 先例（W7GatewayTestSupport + wi3
 * gateway/model-class fixture + stub 后端 + 真实 ORM H2）；流式成功路径经
 * {@code onStreamElement} 终端 usage 帧捕获 → {@code onStreamComplete} 记账
 * （recordSuccess 同位出口）→ credit 折算 → 钱包 day/month 入账；precheck 钱包闸
 * 于流式请求入口生效（首字节前 429 credit-exceeded 零上游触达——review M1 分列用例）。
 *
 * <p>plan 2689 B1 Fix：record 入账以 {@code nop.ai.gateway.cost.enabled} 为前置守卫
 * ——本测试 on 变体显式 {@code setCostEnabled(true)}（off 形态由
 * TestUsageQuotaManager off 变体钉 + M1/M2/M3 off 格覆盖）。
 */
public class TestCostAwareStreamingChainE2E {

    static final String WI3_GATEWAY = TestUsageQuotaChainE2E.WI3_GATEWAY;
    static final String WI3_MODEL_CLASS = TestUsageQuotaChainE2E.WI3_MODEL_CLASS;
    static final String CFG_COST_ENABLED = io.nop.ai.gateway.cost.CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName();
    static final String CFG_PRICING_PATH = io.nop.ai.core.service.PricingConfigHelper.CFG_AI_PRICING_CONFIG_PATH;

    /** wi3-model-a 计价期望（c8-stream.pricing.xml model 级 10.0/20.0，恒 1.0 倍率）：
     *  (100×10 + 50×20)/1000 × 1_000_000 = 2_000_000。 */
    static final long EXPECTED_CREDIT = 2_000_000L;

    /** 终端 usage 帧（空 choices + usage，include_usage 形态）。 */
    static final String USAGE_FRAME =
            "{\"choices\":[],\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":50,\"total_tokens\":150}}";

    static SimpleDataSource dataSource;
    static IJdbcTemplate jdbcTemplate;
    static OrmSessionFactoryBean factoryBean;
    static IOrmTemplate orm;
    static IDaoProvider daoProvider;
    static FailoverTestSupport.FakeHttpClient fake;
    static GatewayHandler handler;
    static UsageQuotaManager quotaManager;
    static QuotaWalletManager walletManager;

    @BeforeAll
    static void initAll() {
        clearStaleOrmCache();
        W7GatewayTestSupport.init();
        AppConfig.getConfigProvider()
                .assignConfigValue("nop.core.json.parse-ignore-unknown-prop", true);

        dataSource = new SimpleDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUrl("jdbc:h2:mem:c8-stream-e2e-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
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
        factoryBean.setGlobalCache(new LocalCacheProvider("c8-stream-e2e", CacheConfig.newConfig(100)));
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
        quotaManager = new UsageQuotaManager();
        quotaManager.setDaoProvider(daoProvider);
        quotaManager.setOrmTemplate(orm);

        DbUserModelCredentialResolver dbResolver = new DbUserModelCredentialResolver();
        dbResolver.setDaoProvider(daoProvider);
        dbResolver.setOrmTemplate(orm);

        AiGatewayFailoverInterceptor failover = new AiGatewayFailoverInterceptor();
        failover.setBreaker(new io.nop.ai.core.reliability.ThresholdBreaker(100, 0));
        failover.setRegistry(new ConcurrencyRegistry());
        failover.setConverter(new AiDialectBackendMessageConverter());
        failover.setRetryBudget(2);
        failover.setPrimaryProvider("test-accounts");
        failover.setCredentialResolver(dbResolver);
        failover.setEntitlement(new AllowAllUserModelEntitlement());
        failover.setUsageQuotaManager(quotaManager);
        // B/C 变体装配钱包（M9 全配）；A/B 变体按用例显式清空（setQuotaWalletManager(null)）
        failover.setQuotaWalletManager(walletManager);

        BEANS.put("nopAiGatewayFailoverInterceptor", () -> failover);
        BEANS.put("nopAiOpenAiErrorWireInterceptor", OpenAiErrorWireGatewayInterceptor::new);
        BEANS.put("nopBackendMessageConverter_AI_DIALECT", AiDialectBackendMessageConverter::new);
        BEANS.put("nopGatewayErrorResponseMapper_openai-chat", OpenAiGatewayErrorResponseMapper::new);
        BEANS.put("nopGatewayErrorResponseMapper_openai-chat-stream", OpenAiGatewayErrorResponseMapper::new);
        BEANS.put("nopAiAuthGatewayInterceptor",
                TestMultiUserCredentialChainE2E.PassThroughAuthInterceptor::new);

        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.test-accounts.api-key", "key-main");
        AppConfig.getConfigProvider().assignConfigValue("nop.gateway.upstream-max-retries", 0);
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path", WI3_MODEL_CLASS);
        // 缺省 off（显式每个用例自设 on/off——不依赖跨用例残留）
        setCostEnabled(false);
        usePricing(null);
    }

    @AfterEach
    void tearDown() {
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.test-accounts.api-key", null);
        AppConfig.getConfigProvider().assignConfigValue("nop.gateway.upstream-max-retries", null);
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path", null);
        setCostEnabled(false);
        usePricing(null);
        BEANS.clear();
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
            // 反射失败按无残留处理（TestUsageQuotaManager 同款注释）
        }
    }

    static void insertBinding(String userId) {
        // DAO 直插（不用 TestUsageQuotaChainE2E.insertBinding——其 jdbcTemplate 属该类
        // static 域，本类 @BeforeAll 不初始化它）
        io.nop.dao.api.IEntityDao<io.nop.ai.dao.entity.NopAiUserAccount> dao =
                daoProvider.daoFor(io.nop.ai.dao.entity.NopAiUserAccount.class);
        io.nop.ai.dao.entity.NopAiUserAccount entity = dao.newEntity();
        entity.setId("b-c8-" + userId + "-" + System.nanoTime());
        entity.setUserId(userId);
        entity.setProvider("test-accounts");
        entity.setModelClass("wi3-tier-a");
        entity.setModel("wi3-model-a");
        entity.setAccountKey("cred-c8-key");
        entity.setPriority(1);
        entity.setEnabled(true);
        entity.setVersion(1);
        orm.runInSession(s -> {
            dao.saveEntity(entity);
            return null;
        });
    }

    static ApiRequest<Object> streamRequest(String model) {
        ApiRequest<Object> request = new ApiRequest<>();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("model", model);
        data.put("messages", List.of(Map.of("role", "user", "content", "hello")));
        data.put("stream", true);
        data.put("stream_options", Map.of("include_usage", true));
        request.setData(data);
        return request;
    }

    static void setPrincipal(IGatewayContext ctx, String userId, Long quotaLimit) {
        ctx.setAttribute(IGatewayTokenResolver.ATTR_USER_PRINCIPAL,
                new GatewayTokenIdentity(userId, List.of(), null, null, quotaLimit, "hash-" + userId));
    }

    private ApiResponse<?> handle(ApiRequest<Object> req, IGatewayContext ctx) {
        return buildHandler(fake, WI3_GATEWAY).handle(req, ctx).toCompletableFuture().join();
    }

    private List<NopAiUsageAggregate> usageRows(String userId) {
        io.nop.api.core.beans.query.QueryBean query = new io.nop.api.core.beans.query.QueryBean();
        query.setFilter(io.nop.api.core.beans.FilterBeans.eq("userId", userId));
        return daoProvider.daoFor(NopAiUsageAggregate.class).findAllByQuery(query);
    }

    private List<NopAiQuotaWallet> walletRows(String userId) {
        io.nop.api.core.beans.query.QueryBean query = new io.nop.api.core.beans.query.QueryBean();
        query.setFilter(io.nop.api.core.beans.FilterBeans.eq("userId", userId));
        return daoProvider.daoFor(NopAiQuotaWallet.class).findAllByQuery(query);
    }

    /** 订阅并等待流完成（onStreamComplete 记账在流正常终止时触发——需先消费）。 */
    private static void consumeStream(IGatewayContext ctx) throws Exception {
        StreamingResponse streamingResponse = (StreamingResponse)
                ctx.getAttribute(StreamingResponse.class.getName());
        assertNotNull(streamingResponse, "StreamingResponse attribute 写入（流式链路生效）");
        W7GatewayTestSupport.StreamCollector collector = new W7GatewayTestSupport.StreamCollector();
        streamingResponse.getPublisher().subscribe(collector);
        collector.await();
        assertTrue(collector.completed, "流正常完成");
        // record 在 onStreamComplete（缓冲层完成回调）——留出记账执行窗口
        Thread.sleep(200);
    }

    @SuppressWarnings("unchecked")
    private static Map<?, ?> errorOf(ApiResponse<?> response) {
        Object data = response.getData();
        if (data instanceof Map) {
            Object error = ((Map<?, ?>) data).get("error");
            if (error instanceof Map) {
                return (Map<?, ?>) error;
            }
        }
        return null;
    }

    /**
     * M5（on×A 无价格表）：流式成功 + usage 终帧记账，无成本视图 → 不写 costCredit 列、
     * 无钱包行（computeCostCredit 返 null → 不写列；token 计量照常）。
     */
    @Test
    void streamSuccess_noPricing_noCostCreditRecorded() throws Exception {
        setCostEnabled(true);
        usePricing("/nop/ai/pricing/no-such-c8.pricing.xml"); // A：无价格表
        insertBinding("c8-a-u");
        fake.queueStream(StreamScenario.success(streamChunkJson("hi"), USAGE_FRAME));

        ApiRequest<Object> req = streamRequest("wi3-model-a");
        IGatewayContext ctx = context(req, "/v1/chat/completions");
        setPrincipal(ctx, "c8-a-u", null);
        ApiResponse<?> resp = handle(req, ctx);
        assertTrue(resp.isOk(), "流式路由执行期成功，got " + resp.getHttpStatus());
        consumeStream(ctx);

        List<NopAiUsageAggregate> rows = usageRows("c8-a-u");
        assertEquals(1, rows.size(), "流式 usage 终帧 → record 记账执行（rule #23）");
        assertEquals(150L, rows.get(0).getTotalTokens(), "usage 终帧 tokens 记账");
        assertNull(rows.get(0).getCostCredit(), "无价格表 → 不写 costCredit 列（D1 缺表直通）");
        assertTrue(walletRows("c8-a-u").isEmpty(), "无价格表 → 不入钱包账");
    }

    /**
     * M7（on×B 有价格表无钱包）：流式成功 → slot 折算只入聚合 costCredit，无钱包 UPSERT。
     */
    @Test
    void streamSuccess_pricedNoWallet_aggregateCostCreditOnly() throws Exception {
        setCostEnabled(true);
        usePricing("/nop/ai/pricing/c8-stream.pricing.xml"); // B：有价格表、钱包未装配
        insertBinding("c8-b-u");
        fake.queueStream(StreamScenario.success(streamChunkJson("hi"), USAGE_FRAME));

        ApiRequest<Object> req = streamRequest("wi3-model-a");
        IGatewayContext ctx = context(req, "/v1/chat/completions");
        setPrincipal(ctx, "c8-b-u", null);
        ApiResponse<?> resp = handle(req, ctx);
        assertTrue(resp.isOk(), "流式路由执行期成功");
        consumeStream(ctx);

        List<NopAiUsageAggregate> rows = usageRows("c8-b-u");
        assertEquals(1, rows.size());
        assertEquals(EXPECTED_CREDIT, rows.get(0).getCostCredit(),
                "响应时点 slot 折算入聚合 costCredit（手算 (100×10+50×20)/1000×1e6）");
        assertTrue(walletRows("c8-b-u").isEmpty(), "钱包未装配 → 无钱包 UPSERT");
    }

    /**
     * M9 leg1（on×C 全配）：流式 usage 终帧 → credit 折算 → 钱包 day/month 结算闭环。
     */
    @Test
    void streamSuccess_fullConfig_walletSettled() throws Exception {
        setCostEnabled(true);
        usePricing("/nop/ai/pricing/c8-stream.pricing.xml"); // C：价格表 + 钱包
        walletManager = new QuotaWalletManager();
        walletManager.setDaoProvider(daoProvider);
        walletManager.setOrmTemplate(orm);
        AiGatewayFailoverInterceptor failover = (AiGatewayFailoverInterceptor)
                ((java.util.function.Supplier<?>) BEANS.get("nopAiGatewayFailoverInterceptor")).get();
        failover.setQuotaWalletManager(walletManager);   // precheck 闸消费面
        quotaManager.setQuotaWalletManager(walletManager); // record 钱包入账消费面（B1 Fix 后守卫一致）
        insertBinding("c8-c-u");
        fake.queueStream(StreamScenario.success(streamChunkJson("hi"), USAGE_FRAME));

        ApiRequest<Object> req = streamRequest("wi3-model-a");
        IGatewayContext ctx = context(req, "/v1/chat/completions");
        setPrincipal(ctx, "c8-c-u", null);
        ApiResponse<?> resp = handle(req, ctx);
        assertTrue(resp.isOk(), "流式路由执行期成功");
        consumeStream(ctx);

        assertEquals(EXPECTED_CREDIT, usageRows("c8-c-u").get(0).getCostCredit(),
                "聚合 costCredit 与钱包同源");
        List<NopAiQuotaWallet> rows = walletRows("c8-c-u");
        assertEquals(2, rows.size(), "钱包 day + month 各一行（recordCredit UPSERT）");
        for (NopAiQuotaWallet row : rows) {
            assertEquals(EXPECTED_CREDIT, row.getCreditUsed(), "钱包 creditUsed = 单笔折算 credit");
            assertNull(row.getCreditLimit());
        }
        // 流式数据真实到达客户端（usage 终帧之后流完成）
        StreamingResponse streamingResponse = (StreamingResponse)
                ctx.getAttribute(StreamingResponse.class.getName());
        assertNotNull(streamingResponse, "StreamingResponse attribute 写入（流式链路生效）");
    }

    /**
     * M9 leg2（review M1 分列）：precheck 钱包闸在流式请求入口生效——creditLimit 已超
     * → 首字节前 429 credit-exceeded wire（mapper 流式 fallback 分支），零上游触达。
     */
    @Test
    void streamRequest_overWalletLimit_rejected429BeforeFirstByte() throws Exception {
        setCostEnabled(true);
        usePricing("/nop/ai/pricing/c8-stream.pricing.xml");
        walletManager = new QuotaWalletManager();
        walletManager.setDaoProvider(daoProvider);
        walletManager.setOrmTemplate(orm);
        AiGatewayFailoverInterceptor failover = (AiGatewayFailoverInterceptor)
                ((java.util.function.Supplier<?>) BEANS.get("nopAiGatewayFailoverInterceptor")).get();
        failover.setQuotaWalletManager(walletManager);
        insertBinding("c8-c-w");
        // seed 钱包行 creditLimit=1（当期 day/month），est >> 1 → checkCredit 拒
        orm.runInSession(s -> {
            io.nop.dao.api.IEntityDao<NopAiQuotaWallet> dao = daoProvider.daoFor(NopAiQuotaWallet.class);
            for (String periodType : new String[]{"day", "month"}) {
                NopAiQuotaWallet row = dao.newEntity();
                row.setId("w-c8-" + periodType);
                row.setUserId("c8-c-w");
                row.setPeriodType(periodType);
                row.setPeriodStart(walletManager.periodStartOf("c8-c-w", periodType));
                row.setCreditUsed(0L);
                row.setCreditLimit(1L);
                dao.saveEntity(row);
            }
            return null;
        });

        ApiRequest<Object> req = streamRequest("wi3-model-a");
        IGatewayContext ctx = context(req, "/v1/chat/completions");
        setPrincipal(ctx, "c8-c-w", null);
        int requestsBefore = fake.requests.size();
        ApiResponse<?> resp = handle(req, ctx);

        assertEquals(429, resp.getHttpStatus(), "钱包信用闸 → 429（首字节前）");
        Map<?, ?> error = errorOf(resp);
        assertNotNull(error, "经 error wire 出口（流式 fallback 分支同形态）");
        assertEquals("insufficient_quota", error.get("type"),
                "credit-exceeded 与 quota-exceeded 同 wire 形态（D4）");
        assertEquals(0, fake.requests.size() - requestsBefore,
                "precheck 钱包闸在流式入口生效：零上游触达");
        assertTrue(usageRows("c8-c-w").isEmpty(), "拒绝路径零记账");
    }
}

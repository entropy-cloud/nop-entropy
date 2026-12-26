package io.nop.ai.gateway.failover;

import io.nop.ai.gateway.auth.GatewayTokenHashes;
import io.nop.ai.gateway.auth.VirtualKeyTokenResolver;

import io.nop.ai.core.reliability.ThresholdBreaker;
import io.nop.ai.gateway.failover.AiGatewayFailoverInterceptor;
import io.nop.ai.gateway.failover.FailoverTestSupport;
import io.nop.ai.gateway.failover.OpenAiErrorWireGatewayInterceptor;
import io.nop.ai.gateway.failover.W7GatewayTestSupport;
import io.nop.ai.gateway.failover.Wi3StubHttpClient;
import io.nop.ai.gateway.models.OpenAiModelsAggregator;
import io.nop.ai.gateway.openai.OpenAiEntryBackendMessageConverter;
import io.nop.ai.gateway.AiDialectBackendMessageConverter;
import io.nop.ai.gateway.error.OpenAiGatewayErrorResponseMapper;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.config.AppConfig;
import io.nop.api.core.ioc.IBeanProvider;
import io.nop.ai.gateway.routing.ConcurrencyRegistry;
import io.nop.commons.cache.CacheConfig;
import io.nop.commons.cache.LocalCacheProvider;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.datasource.SimpleDataSource;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.dao.seq.UuidSequenceGenerator;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.ai.dao.entity.NopAiGatewayToken;
import io.nop.gateway.core.auth.GatewayTokenIdentity;
import io.nop.gateway.core.auth.IGatewayTokenResolver;
import io.nop.gateway.core.context.IGatewayContext;
import io.nop.gateway.core.interceptor.AiAuthGatewayInterceptor;
import io.nop.gateway.core.interceptor.IGatewayInterceptor;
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

import java.util.LinkedHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.List;
import java.util.Map;


import static io.nop.ai.gateway.failover.FailoverTestSupport.successBody;
import static io.nop.ai.gateway.failover.W7GatewayTestSupport.BEANS;
import static io.nop.ai.gateway.failover.W7GatewayTestSupport.buildHandler;
import static io.nop.ai.gateway.failover.W7GatewayTestSupport.context;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2672 WI4 Phase 3 端到端/接线验证（Minimum Rules #22/#23）：HTTP 入口
 * （{@code GatewayHandler.handle}，wi3-openai.gateway.xml 挂载形态 auth → failover →
 * error wire）→ <b>真实</b> {@code AiAuthGatewayInterceptor} resolver 链（计数包装 +
 * VirtualKeyTokenResolver，真实 ORM 查表 H2）→ userPrincipal attribute → 路由放行 →
 * stub 后端。
 *
 * <p>接线证据：计数 resolver 的 resolve 计数 &gt; 0（拦截器运行时确实消费 resolver 链）；
 * 无效虚拟 key → 401 + AUTH_INVALID OpenAI wire（经 nopGatewayErrorResponseMapper_openai-chat
 * 扩展点）且零后端触达。</p>
 */
public class TestVirtualKeyAuthChainE2E {

    static final String WI3_GATEWAY = "/nop/test/wi3-openai.gateway.xml";
    static final String VALID_VK = "vk-e2e-valid-key";
    static final String AUTH_PREFIX = "Bearer ";

    static final AtomicInteger RESOLVE_COUNT = new AtomicInteger();

    /** 计数包装 resolver：接线证据（rule #23）——拦截器确实在运行时消费 resolver。 */
    static final class CountingResolver implements IGatewayTokenResolver {
        final IGatewayTokenResolver delegate;

        CountingResolver(IGatewayTokenResolver delegate) {
            this.delegate = delegate;
        }

        @Override
        public boolean supports(String token) {
            return delegate.supports(token);
        }

        @Override
        public GatewayTokenIdentity resolve(String token) {
            RESOLVE_COUNT.incrementAndGet();
            return delegate.resolve(token);
        }
    }

    static SimpleDataSource dataSource;
    static IJdbcTemplate jdbcTemplate;
    static OrmSessionFactoryBean factoryBean;
    static IOrmTemplate orm;
    static IDaoProvider daoProvider;

    static Wi3StubHttpClient fake;
    static GatewayHandler handler;

    @BeforeAll
    static void initAll() throws Exception {
        // W7 harness 初始化级别（VFS/config/组件注册 + 最小 bean 容器）；
        // 与 TestChannelSessionStore 同理，全量 initialize 会预注册 orm-interceptor-cache
        W7GatewayTestSupport.init();

        dataSource = new SimpleDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUrl("jdbc:h2:mem:vk-e2e-test-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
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
                    throw new IllegalStateException("cannot instantiate " + clazz.getName(), e);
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
        factoryBean.setGlobalCache(new LocalCacheProvider("vk-e2e-test", CacheConfig.newConfig(100)));
        factoryBean.setSequenceGenerator(new UuidSequenceGenerator());
        factoryBean.setColumnBinderEnhancer(new DefaultOrmColumnBinderEnhancer());
        factoryBean.init();

        IOrmSessionFactory sessionFactory = factoryBean.getObject();
        orm = new OrmTemplateImpl(sessionFactory);
        OrmDaoProvider ormDaoProvider = new OrmDaoProvider();
        ormDaoProvider.setOrmTemplate(orm);
        daoProvider = ormDaoProvider;

        java.util.Collection<? extends IEntityModel> tables =
                sessionFactory.getOrmModel().getEntityModelsInTopoOrder();
        String createSql = new DdlSqlCreator(jdbcTemplate.getDialectForQuerySpace(null)).createTables(tables, false);
        jdbcTemplate.executeMultiSql(new SQL(createSql));
    }

    @AfterAll
    static void tearDownAll() {
        if (factoryBean != null) {
            factoryBean.destroy();
        }
    }

    @BeforeEach
    void setUp() {
        RESOLVE_COUNT.set(0);
        BEANS.clear();
        fake = new Wi3StubHttpClient();

        VirtualKeyTokenResolver vkResolver = new VirtualKeyTokenResolver();
        vkResolver.setDaoProvider(daoProvider);
        vkResolver.setOrmTemplate(orm);

        AiAuthGatewayInterceptor auth = new AiAuthGatewayInterceptor();
        auth.setValidKeys(List.of());
        auth.setTokenResolvers(List.of(new CountingResolver(vkResolver)));

        AiGatewayFailoverInterceptor failover = new AiGatewayFailoverInterceptor();
        failover.setBreaker(new ThresholdBreaker(100, 0));
        failover.setRegistry(new ConcurrencyRegistry());
        failover.setConverter(new AiDialectBackendMessageConverter());
        failover.setRetryBudget(2);
        failover.setPrimaryProvider("test-accounts");

        OpenAiEntryBackendMessageConverter entryConverter = new OpenAiEntryBackendMessageConverter();
        entryConverter.setDelegate(new AiDialectBackendMessageConverter());

        OpenAiModelsAggregator aggregator = new OpenAiModelsAggregator();
        aggregator.setConfigPath("/nop/test/wi3-models.model-class.xml");

        BEANS.put("nopAiAuthGatewayInterceptor", () -> auth);
        BEANS.put("nopAiGatewayFailoverInterceptor", () -> failover);
        BEANS.put("nopAiOpenAiErrorWireInterceptor", OpenAiErrorWireGatewayInterceptor::new);
        BEANS.put("nopBackendMessageConverter_AI_DIALECT", AiDialectBackendMessageConverter::new);
        BEANS.put("nopBackendMessageConverter_OPENAI_ENTRY", () -> entryConverter);
        BEANS.put("nopGatewayErrorResponseMapper_openai-chat", OpenAiGatewayErrorResponseMapper::new);
        BEANS.put("nopGatewayErrorResponseMapper_openai-chat-stream", OpenAiGatewayErrorResponseMapper::new);
        BEANS.put("nopAiOpenAiModelsAggregator", () -> aggregator);
        io.nop.ai.gateway.models.OpenAiModelsGatewayInterceptor modelsInterceptor =
                new io.nop.ai.gateway.models.OpenAiModelsGatewayInterceptor();
        modelsInterceptor.setAggregator(aggregator);
        BEANS.put("nopAiOpenAiModelsGatewayInterceptor", () -> modelsInterceptor);

        handler = buildHandler(fake, WI3_GATEWAY);
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.test-accounts.api-key", "key-main");
        AppConfig.getConfigProvider().assignConfigValue("nop.gateway.upstream-max-retries", 0);
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path",
                "/nop/ai/llm/_default.model-class.xml");
    }

    @AfterEach
    void tearDown() {
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.test-accounts.api-key", null);
        AppConfig.getConfigProvider().assignConfigValue("nop.gateway.upstream-max-retries", null);
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path", null);
        BEANS.clear();
    }

    static void insertToken(String rawToken, String userId) {
        // 幂等：同 hash（唯一索引）重复插入前先清旧行
        jdbcTemplate.executeMultiSql(new SQL("delete from nop_ai_gateway_token where token_hash = '"
                + GatewayTokenHashes.sha256Hex(rawToken) + "'"));
        IEntityDao<NopAiGatewayToken> dao = daoProvider.daoFor(NopAiGatewayToken.class);
        NopAiGatewayToken entity = dao.newEntity();
        entity.setId("tk-" + userId + "-" + System.nanoTime());
        entity.setTokenHash(GatewayTokenHashes.sha256Hex(rawToken));
        entity.setUserId(userId);
        entity.setEnabled(true);
        entity.setScope("big-model");
        entity.setVersion(1);
        dao.saveEntity(entity);
    }

    static ApiRequest<Object> chatRequest(String bearerToken) {
        ApiRequest<Object> request = new ApiRequest<>();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("model", "no-routing-model");
        data.put("messages", List.of(Map.of("role", "user", "content", "hello")));
        request.setData(data);
        request.setHeader("authorization", AUTH_PREFIX + bearerToken);
        return request;
    }

    @SuppressWarnings("unchecked")
    private static Map<?, ?> errorOf(ApiResponse<?> response) {
        assertInstanceOf(Map.class, response.getData());
        return (Map<?, ?>) ((Map<?, ?>) response.getData()).get("error");
    }

    @Test
    void virtualKeyEndToEnd_resolverChainConsumed_identityPassed_routingAllowed() {
        insertToken(VALID_VK, "vk-e2e-user");
        fake.queueResponse(200, successBody());

        ApiRequest<Object> request = chatRequest(VALID_VK);
        IGatewayContext ctx = context(request, "/v1/chat/completions");

        ApiResponse<?> response = handler.handle(request, ctx).toCompletableFuture().join();

        // 接线证据（rule #23）：拦截器运行时确实消费了 resolver 链
        assertEquals(1, RESOLVE_COUNT.get(), "VirtualKey resolver must be consumed at runtime");
        // 端到端（rule #22）：Authorization 入口 → resolver 查表 → userPrincipal attribute → 路由放行
        Object principal = ctx.getAttribute(IGatewayTokenResolver.ATTR_USER_PRINCIPAL);
        assertInstanceOf(GatewayTokenIdentity.class, principal);
        assertEquals("vk-e2e-user", ((GatewayTokenIdentity) principal).getUserId());
        assertEquals(1, fake.requests.size(), "virtual key must reach the backend stub");
        assertTrue(response.isOk(), "expected ok, got status=" + response.getHttpStatus());
    }

    @Test
    void invalidVirtualKey_rejected401AuthInvalidWire_zeroBackendHit() {
        // 表内只有合法 key；无效 key 查表 miss → 401 AUTH_INVALID（防枚举统一文案）
        insertToken(VALID_VK, "vk-e2e-user");
        fake.queueResponse(200, successBody());

        ApiRequest<Object> request = chatRequest("vk-invalid-token");
        ApiResponse<?> response = handler.handle(request, context(request, "/v1/chat/completions"))
                .toCompletableFuture().join();

        assertEquals(0, fake.requests.size(), "rejected request must not reach backend stub");
        assertEquals(1, RESOLVE_COUNT.get(), "resolver applies but fails → still consumed");
        assertEquals(401, response.getHttpStatus());
        Map<?, ?> error = errorOf(response);
        assertEquals("authentication_error", error.get("type"));
        assertEquals("invalid_api_key", error.get("code"));
    }

    @Test
    void missingAuthHeader_rejected401_zeroBackendHit() {
        fake.queueResponse(200, successBody());
        ApiRequest<Object> request = chatRequest(VALID_VK);
        request.setHeader("authorization", null);

        ApiResponse<?> response = handler.handle(request, context(request, "/v1/chat/completions"))
                .toCompletableFuture().join();

        assertEquals(0, fake.requests.size());
        assertEquals(401, response.getHttpStatus());
        Map<?, ?> error = errorOf(response);
        assertEquals("authentication_error", error.get("type"));
    }

}

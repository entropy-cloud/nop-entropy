package io.nop.ai.gateway.failover;

import io.nop.ai.gateway.credential.DbUserModelCredentialResolver;
import io.nop.ai.gateway.credential.IUserModelCredentialResolver;
import io.nop.ai.gateway.credential.UserModelCredential;
import io.nop.ai.gateway.error.OpenAiGatewayErrorResponseMapper;
import io.nop.ai.gateway.routing.ConcurrencyRegistry;
import io.nop.ai.core.model.ModelClassCandidate;
import io.nop.ai.core.reliability.ThresholdBreaker;
import io.nop.ai.core.model.ModelClassCandidate;
import io.nop.ai.gateway.AiDialectBackendMessageConverter;
import io.nop.ai.gateway.error.OpenAiGatewayErrorResponseMapper;
import io.nop.ai.gateway.routing.ConcurrencyRegistry;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.config.AppConfig;
import io.nop.commons.cache.CacheConfig;
import io.nop.commons.cache.LocalCacheProvider;
import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.datasource.SimpleDataSource;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.dao.seq.UuidSequenceGenerator;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.ai.dao.entity.NopAiUserAccount;
import io.nop.gateway.core.auth.GatewayTokenIdentity;
import io.nop.gateway.core.auth.IGatewayTokenResolver;
import io.nop.gateway.core.context.IGatewayContext;
import io.nop.gateway.core.streaming.GatewayStreamingConstants;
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
import java.util.concurrent.atomic.AtomicInteger;

import static io.nop.ai.gateway.failover.FailoverTestSupport.successBody;
import static io.nop.ai.gateway.failover.W7GatewayTestSupport.BEANS;
import static io.nop.ai.gateway.failover.W7GatewayTestSupport.buildHandler;
import static io.nop.ai.gateway.failover.W7GatewayTestSupport.context;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2673 WI5 Phase 3 端到端/接线验证（Minimum Rules #22/#23）：带 userPrincipal 的请求 →
 * 绑定/entitlement 预检（attempt 循环前 non-switchable 快路径）→ per-attempt 动态凭据 →
 * stub 后端收到对应用户凭据的完整链（wi3-openai.gateway.xml 挂载形态，真实 ORM 绑定行 H2）。
 *
 * <p>覆盖裁定断言：双用户分账（u1/u2 不同绑定 key → 不同 Authorization）；403 反例
 * （无绑定 + multi-user=true）零后端触达 + 零 attempt 消费；无双写（PROP_ACCOUNT_KEY 恒为
 * candidate 键，credential 仅进认证头）；per-attempt 切换时 resolver 重新解析（计数 = 2）。
 */
public class TestMultiUserCredentialChainE2E {

    static final String MULTI_USER_KEY = "nop.gateway.ai-auth.multi-user";
    static final String WI3_GATEWAY = "/nop/test/wi3-openai.gateway.xml";
    static final String W7_GATEWAY = "/nop/test/w7-failover.gateway.xml";
    static final String WI3_MODEL_CLASS = "/nop/test/wi3-models.model-class.xml";
    static final String ROUTING_MODEL_CLASS = "/nop/ai/llm/routing-test/_default.model-class.xml";

    /** auth 透传桩（挂载链可解析；本测试直接写 userPrincipal attribute，绕过 token 链）。 */
    public static final class PassThroughAuthInterceptor
            implements io.nop.gateway.core.interceptor.IGatewayInterceptor {
    }

    static final AtomicInteger RESOLVE_COUNT = new AtomicInteger();
    static final AtomicInteger CHECK_COUNT = new AtomicInteger();
    static volatile UserModelCredential LAST_CREDENTIAL;
    static volatile FailoverTestSupport.CountingFailoverMetrics METRICS;

    /** 计数包装 resolver：接线证据（rule #23）——failover 链运行时确实消费 credential resolver。 */
    static final class CountingCredentialResolver implements IUserModelCredentialResolver {
        final IUserModelCredentialResolver delegate;

        CountingCredentialResolver(IUserModelCredentialResolver delegate) {
            this.delegate = delegate;
        }

        @Override
        public UserModelCredential resolve(String userId, String provider, String model, String modelClass) {
            RESOLVE_COUNT.incrementAndGet();
            UserModelCredential credential = delegate.resolve(userId, provider, model, modelClass);
            LAST_CREDENTIAL = credential;
            return credential;
        }

        @Override
        public void checkAccess(String userId) {
            CHECK_COUNT.incrementAndGet();
            delegate.checkAccess(userId);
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
        W7GatewayTestSupport.init();

        dataSource = new SimpleDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUrl("jdbc:h2:mem:multiuser-e2e-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        dataSource.setUsername("sa");
        dataSource.setPassword("");

        JdbcFactory jdbcFactory = new JdbcFactory();
        ITransactionTemplate txn = jdbcFactory.newTransactionTemplate(dataSource);
        jdbcTemplate = jdbcFactory.newJdbcTemplate(txn);

        factoryBean = new OrmSessionFactoryBean();
        factoryBean.setJdbcTemplate(jdbcTemplate);
        factoryBean.setBeanProvider(new io.nop.api.core.ioc.IBeanProvider() {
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
        factoryBean.setGlobalCache(new LocalCacheProvider("multiuser-e2e", CacheConfig.newConfig(100)));
        factoryBean.setSequenceGenerator(new UuidSequenceGenerator());
        factoryBean.setColumnBinderEnhancer(new DefaultOrmColumnBinderEnhancer());
        factoryBean.init();

        IOrmSessionFactory sessionFactory = factoryBean.getObject();
        orm = new OrmTemplateImpl(sessionFactory);
        OrmDaoProvider ormDaoProvider = new OrmDaoProvider();
        ormDaoProvider.setOrmTemplate(orm);
        daoProvider = ormDaoProvider;

        Collection<? extends IEntityModel> tables = sessionFactory.getOrmModel().getEntityModelsInTopoOrder();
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
        CHECK_COUNT.set(0);
        BEANS.clear();
        fake = new Wi3StubHttpClient();

        DbUserModelCredentialResolver dbResolver = new DbUserModelCredentialResolver();
        dbResolver.setDaoProvider(daoProvider);
        dbResolver.setOrmTemplate(orm);

        AiGatewayFailoverInterceptor failover = new AiGatewayFailoverInterceptor();
        failover.setBreaker(new ThresholdBreaker(100, 0));
        failover.setRegistry(new ConcurrencyRegistry());
        failover.setConverter(new AiDialectBackendMessageConverter());
        failover.setRetryBudget(2);
        failover.setPrimaryProvider("test-accounts");
        failover.setCredentialResolver(new CountingCredentialResolver(dbResolver));
        failover.setEntitlement(new io.nop.ai.gateway.routing.AllowAllUserModelEntitlement());
        failover.setMetrics(METRICS = new FailoverTestSupport.CountingFailoverMetrics());

        BEANS.put("nopAiGatewayFailoverInterceptor", () -> failover);
        BEANS.put("nopAiOpenAiErrorWireInterceptor", OpenAiErrorWireGatewayInterceptor::new);
        BEANS.put("nopBackendMessageConverter_AI_DIALECT", AiDialectBackendMessageConverter::new);
        BEANS.put("nopGatewayErrorResponseMapper_openai-chat", OpenAiGatewayErrorResponseMapper::new);
        BEANS.put("nopGatewayErrorResponseMapper_openai-chat-stream", OpenAiGatewayErrorResponseMapper::new);
        // wi3 gateway 挂载链含 auth 拦截器（本计划消费 userPrincipal attribute 直塞 context，
        // auth 语义属 WI4 owner）——注册透传桩保证挂载链可解析
        BEANS.put("nopAiAuthGatewayInterceptor", PassThroughAuthInterceptor::new);

        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.test-accounts.api-key", "key-main");
        AppConfig.getConfigProvider().assignConfigValue("nop.gateway.upstream-max-retries", 0);
    }

    @AfterEach
    void tearDown() {
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.test-accounts.api-key", null);
        AppConfig.getConfigProvider().assignConfigValue("nop.gateway.upstream-max-retries", null);
        AppConfig.getConfigProvider().assignConfigValue(MULTI_USER_KEY, null);
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path", null);
        BEANS.clear();
    }

    static void insertBinding(String userId, String provider, String modelClass, String model, String accountKey) {
        String id = "b-" + userId + "-" + (model == null ? "class" : model) + "-" + System.nanoTime();
        // 幂等：同 uk（userId, provider, modelClass, model）先清旧行（跨测试重复插入会撞 uk）
        jdbcTemplate.executeMultiSql(new SQL("delete from nop_ai_user_account where user_id = '" + userId
                + "' and provider = '" + provider + "' and model_class = '" + modelClass + "' and "
                + (model == null ? "model is null" : "model = '" + model + "'")));
        IEntityDao<NopAiUserAccount> dao = daoProvider.daoFor(NopAiUserAccount.class);
        NopAiUserAccount entity = dao.newEntity();
        entity.setId(id);
        entity.setUserId(userId);
        entity.setProvider(provider);
        entity.setModelClass(modelClass);
        entity.setModel(model);
        entity.setAccountKey(accountKey);
        entity.setPriority(1);
        entity.setEnabled(true);
        entity.setVersion(1);
        dao.saveEntity(entity);
    }

    static ApiRequest<Object> chatRequest(String model) {
        ApiRequest<Object> request = new ApiRequest<>();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("model", model);
        data.put("messages", List.of(Map.of("role", "user", "content", "hello")));
        request.setData(data);
        return request;
    }

    static void setPrincipal(IGatewayContext ctx, String userId) {
        ctx.setAttribute(IGatewayTokenResolver.ATTR_USER_PRINCIPAL,
                new GatewayTokenIdentity(userId, List.of(), null, null, null, "hash-" + userId));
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

    private static String authorizationOf(Wi3StubHttpClient stub, int index) {
        Object value = stub.requests.get(index).getHeaders().get("authorization");
        return value != null ? value.toString() : String.valueOf(stub.requests.get(index).getHeaders());
    }

    private static String dumpRequests() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < fake.requests.size(); i++) {
            sb.append("[").append(i).append("] url=").append(fake.requests.get(i).getUrl())
                    .append(" headers=").append(fake.requests.get(i).getHeaders()).append("; ");
        }
        sb.append("failoverMetrics: failures=").append(METRICS.requestFailures.get())
                .append(" switches=").append(METRICS.switches.get())
                .append(" successes=").append(METRICS.requestSuccesses.get()).append("; ");
        return sb.toString();
    }

    @Test
    void sinkCandidate_credentialOnlyIntoAuthHeader_noDoubleWrite() {
        // 无双写断言（动态凭据裁定）：credential 仅进认证头 + baseUrl 覆盖；
        // PROP_ACCOUNT_KEY / 记账键恒为 candidate 键。
        AiGatewayFailoverInterceptor interceptor = new AiGatewayFailoverInterceptor();
        interceptor.setBreaker(new ThresholdBreaker(100, 0));
        interceptor.setRegistry(new ConcurrencyRegistry());
        ModelClassCandidate candidate = new ModelClassCandidate("test-accounts", "wi3-model-a",
                "key-candidate", null, null);
        UserModelCredential credential = new UserModelCredential("test-accounts", "key-user",
                "https://user.example.com", System.currentTimeMillis() + 60000);
        ApiRequest<Object> request = chatRequest("wi3-model-a");

        interceptor.sinkCandidate(request, candidate, 1, credential);

        assertEquals("key-candidate", request.getStringProperty(FailoverConstants.PROP_ACCOUNT_KEY),
                "PROP_ACCOUNT_KEY 恒为 candidate 键（禁 resolver 覆写 ChatOptions/记账键裁定）");
        assertEquals("Bearer key-user", request.getHeaders().get("authorization"),
                "resolver 输出仅消费于 sinkAuthHeader 认证头");
        assertEquals("https://user.example.com",
                request.getStringProperty(GatewayStreamingConstants.PROP_BASE_URL),
                "accountBaseUrl 允许 resolver 覆盖（baseUrl 非记账键）");
    }

    @Test
    void twoUsers_routeToDifferentBackendAccounts_viaBindings() {
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path", WI3_MODEL_CLASS);
        insertBinding("u1", "test-accounts", "wi3-tier-a", "wi3-model-a", "cred-u1-key");
        insertBinding("u2", "test-accounts", "wi3-tier-a", "wi3-model-a", "cred-u2-key");

        // 单用户模式（缺省 false）也走 user 绑定优先——user 维度优先于平台默认（03-design §3.2）
        fake.queueResponse(200, successBody());
        fake.queueResponse(200, successBody());
        fake.queueResponse(200, successBody());
        ApiRequest<Object> req1 = chatRequest("wi3-model-a");
        IGatewayContext ctx1 = context(req1, "/v1/chat/completions");
        setPrincipal(ctx1, "u1");
        ApiResponse<?> resp1 = buildHandler(fake, WI3_GATEWAY).handle(req1, ctx1).toCompletableFuture().join();
        assertTrue(resp1.isOk(), "expected ok, got status=" + resp1.getHttpStatus()
                + " data=" + resp1.getData() + " msg=" + resp1.getMsg());
        assertEquals("Bearer cred-u1-key", authorizationOf(fake, 0),
                "端到端（rule #22）：u1 凭据直达 stub 后端认证头");

        fake.queueResponse(200, successBody());
        fake.queueResponse(200, successBody());
        fake.queueResponse(200, successBody());
        ApiRequest<Object> req2 = chatRequest("wi3-model-a");
        IGatewayContext ctx2 = context(req2, "/v1/chat/completions");
        setPrincipal(ctx2, "u2");
        buildHandler(fake, WI3_GATEWAY).handle(req2, ctx2).toCompletableFuture().join();
        assertEquals("cred-u2-key", LAST_CREDENTIAL == null ? null : LAST_CREDENTIAL.getAccountKey(),
                "诊断：resolver 对 u2 返回的凭据");
        assertEquals("Bearer cred-u2-key", authorizationOf(fake, 3),
                "双用户分账：u2 路由到不同 stub 后端账号; dump=" + dumpRequests());

        // 接线证据（rule #23）：resolver 在运行时确实被消费
        assertTrue(RESOLVE_COUNT.get() >= 2, "credential resolver must be consumed at runtime, got "
                + RESOLVE_COUNT.get());
    }

    @Test
    void noPrincipal_keepsLegacyChain_zeroRegression() {
        // 无 userPrincipal（本地适配器形态）：既有 candidate.accountKey → resolveApiKey 链不变。
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path", WI3_MODEL_CLASS);
        fake.queueResponse(200, successBody());
        fake.queueResponse(200, successBody());
        fake.queueResponse(200, successBody());

        ApiRequest<Object> request = chatRequest("wi3-model-a");
        ApiResponse<?> response = buildHandler(fake, WI3_GATEWAY)
                .handle(request, context(request, "/v1/chat/completions")).toCompletableFuture().join();

        assertTrue(response.isOk());
        assertEquals("Bearer key-main", authorizationOf(fake, 0),
                "零回归：无用户形态走平台默认凭据链");
        assertEquals(0, RESOLVE_COUNT.get(), "无用户形态 resolver 零调用");
    }

    @Test
    void multiUserNoBinding_rejected403Wire_zeroBackendHit_zeroAttemptConsumed() {
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path", WI3_MODEL_CLASS);
        AppConfig.getConfigProvider().assignConfigValue(MULTI_USER_KEY, true);
        insertBinding("u1", "test-accounts", "wi3-tier-a", "wi3-model-a", "cred-u1-key");

        ApiRequest<Object> request = chatRequest("wi3-model-a");
        IGatewayContext ctx = context(request, "/v1/chat/completions");
        setPrincipal(ctx, "u-nobody");
        ApiResponse<?> response = buildHandler(fake, WI3_GATEWAY).handle(request, ctx)
                .toCompletableFuture().join();

        assertEquals(403, response.getHttpStatus(), "多用户无绑定 → 403 fail-closed");
        assertNotNull(errorOf(response), "403 经 WI3 error mapper 出口直出 OpenAI error wire");
        assertEquals(0, fake.requests.size(), "零后端触达");
        assertEquals(0, RESOLVE_COUNT.get(), "403 抛出层裁定：attempt 循环前快路径，零 per-attempt 消费");
        assertEquals(1, CHECK_COUNT.get(), "绑定预检在快路径执行（rule #23 接线证据）");
    }

    @Test
    void entitlementEmpty_rejected403_zeroBackendHit() {
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path", WI3_MODEL_CLASS);
        // 覆盖 entitlement 为空授权面
        AiGatewayFailoverInterceptor failover = new AiGatewayFailoverInterceptor();
        failover.setBreaker(new ThresholdBreaker(100, 0));
        failover.setRegistry(new ConcurrencyRegistry());
        failover.setConverter(new AiDialectBackendMessageConverter());
        failover.setRetryBudget(2);
        failover.setPrimaryProvider("test-accounts");
        DbUserModelCredentialResolver dbResolver = new DbUserModelCredentialResolver();
        dbResolver.setDaoProvider(daoProvider);
        dbResolver.setOrmTemplate(orm);
        failover.setCredentialResolver(new CountingCredentialResolver(dbResolver));
        failover.setEntitlement((userId, candidates) -> List.of());
        BEANS.put("nopAiGatewayFailoverInterceptor", () -> failover);

        ApiRequest<Object> request = chatRequest("wi3-model-a");
        IGatewayContext ctx = context(request, "/v1/chat/completions");
        setPrincipal(ctx, "u1");
        ApiResponse<?> response = buildHandler(fake, WI3_GATEWAY).handle(request, ctx)
                .toCompletableFuture().join();

        assertEquals(403, response.getHttpStatus(), "entitlement 过滤为空 → 403 拒绝不静默放行");
        assertNotNull(errorOf(response));
        assertEquals(0, fake.requests.size(), "零后端触达");
        assertEquals(0, RESOLVE_COUNT.get(), "预检 403 不进入 selection/attempt 机制");
    }

    @Test
    void singleUserMode_noBinding_fallsBackToPlatformDefault_zeroRegression() {
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path", WI3_MODEL_CLASS);
        // multi-user 缺省 false；u-fresh 无绑定 → 单用户回退平台默认（G-4 零回归）
        fake.queueResponse(200, successBody());
        fake.queueResponse(200, successBody());
        fake.queueResponse(200, successBody());
        ApiRequest<Object> request = chatRequest("wi3-model-a");
        IGatewayContext ctx = context(request, "/v1/chat/completions");
        setPrincipal(ctx, "u-fresh");
        ApiResponse<?> response = buildHandler(fake, WI3_GATEWAY).handle(request, ctx)
                .toCompletableFuture().join();

        assertTrue(response.isOk());
        assertEquals("Bearer key-main", authorizationOf(fake, 0), "单用户无绑定回退平台默认凭据");
    }

    @Test
    void attemptSwitch_reResolvesCredential_perAttempt_keepsRegistryKeyOnCandidate() {
        // w7 路由 /chat/nonstream-raw（无 converter）：401 响应级分类 AUTH_INVALID → 切换候选
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path", ROUTING_MODEL_CLASS);
        insertBinding("u1", "test-accounts", "tier-v4", "deepseek-v4", "cred-exact-key");
        insertBinding("u1", "test-accounts", "tier-v4", null, "cred-class-key");

        // 429（InvokeProcessor 对 429/5xx 抛异常 → RATE_LIMITED 切换类，attempt 2 重选）
        // InvokeProcessor 对 429 内置 3 次退避重试后才抛 NopException（既有切换测试同款形态）
        fake.queueResponse(429, "{\"error\":{\"message\":\"slow down\"}}")
                .queueResponse(429, "{\"error\":{\"message\":\"slow down\"}}")
                .queueResponse(429, "{\"error\":{\"message\":\"slow down\"}}")
                .queueResponse(429, "{\"error\":{\"message\":\"slow down\"}}");
        fake.queueResponse(200, successBody());
        fake.queueResponse(200, successBody());
        fake.queueResponse(200, successBody());
        fake.queueResponse(200, successBody());
        fake.queueResponse(200, successBody());

        ApiRequest<Object> request = chatRequest("deepseek-v4");
        IGatewayContext ctx = context(request, "/chat/nonstream-raw");
        setPrincipal(ctx, "u1");
        // 预算调高（断言面 = per-attempt 凭据切换证据，非预算耗尽语义）
        AiGatewayFailoverInterceptor failover = new AiGatewayFailoverInterceptor();
        failover.setBreaker(new ThresholdBreaker(100, 0));
        failover.setRegistry(new ConcurrencyRegistry());
        failover.setConverter(new AiDialectBackendMessageConverter());
        failover.setRetryBudget(4);
        failover.setPrimaryProvider("test-accounts");
        DbUserModelCredentialResolver dbResolver2 = new DbUserModelCredentialResolver();
        dbResolver2.setDaoProvider(daoProvider);
        dbResolver2.setOrmTemplate(orm);
        failover.setCredentialResolver(new CountingCredentialResolver(dbResolver2));
        failover.setEntitlement(new io.nop.ai.gateway.routing.AllowAllUserModelEntitlement());
        BEANS.put("nopAiGatewayFailoverInterceptor", () -> failover);
        handler = buildHandler(fake, W7_GATEWAY);
        ApiResponse<?> response = handler.handle(request, ctx).toCompletableFuture().join();

        assertTrue(RESOLVE_COUNT.get() >= 2,
                "rule #23：切换候选的 attempt 2 确实重新解析凭据（非仅 attempt 1 一次），got "
                        + RESOLVE_COUNT.get());
        assertEquals("Bearer cred-exact-key", authorizationOf(fake, 0), "attempt 1 = 精确绑定凭据");
        assertEquals("Bearer cred-class-key",
                authorizationOf(fake, fake.requests.size() - 1),
                "切换后的 attempt = 类级绑定凭据（候选 2 未精确覆盖，三级回退第 2 级）");
        // 无双写断言（动态凭据裁定）：PROP_ACCOUNT_KEY 恒为 candidate 键——
        // resolver 输出（cred-*）绝不写入记账键，认证头凭据与记账键分离。
        Object registryKey = request.getStringProperty(FailoverConstants.PROP_ACCOUNT_KEY);
        assertNotNull(registryKey, "failover 接管的请求必须下沉 candidate 记账键");
        assertNotEquals("cred-exact-key", registryKey);
        assertNotEquals("cred-class-key", registryKey,
                "禁覆写裁定：PROP_ACCOUNT_KEY 恒为 candidate 键，resolver 输出不写记账键");
    }
}
